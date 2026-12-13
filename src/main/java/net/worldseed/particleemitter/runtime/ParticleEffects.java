package net.worldseed.particleemitter.runtime;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.timer.Scheduler;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.render.ParticleBackend;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Registry of effects plus the runtime that plays them. One scheduler task ticks every playing
 * effect once per server tick and sends each effect's packets to the players within its view
 * distance. Exceptions are caught per effect (an effect that keeps failing is stopped and logged);
 * they never escape into, or cancel, the scheduler task.
 * <pre>{@code
 * ParticleEffects fx = new ParticleEffects();
 * fx.loadDirectory(Path.of("assets/particles"));
 * EffectHandle ring = fx.play("telegraph_ring", instance, center,
 *         PlayOptions.create().variable("radius", 4).variable("duration", 1.0).color(0xFF4422));
 * EffectHandle trail = fx.play("projectile_trail", EffectAnchor.following(instance, projectile::position),
 *         PlayOptions.create().variable("radius", 0.4));
 * trail.stopEmitting();   // or ring.stop()
 * }</pre>
 */
public final class ParticleEffects implements AutoCloseable {
    private static final System.Logger LOGGER = System.getLogger(ParticleEffects.class.getName());
    private static final int MAX_CONSECUTIVE_ERRORS = 5;

    private final Map<String, ParticleEffect> registry = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Running> pending = new ConcurrentLinkedQueue<>();
    private final List<Running> active = new ArrayList<>();
    private final @Nullable Scheduler scheduler;
    private volatile @Nullable Task task;
    private volatile int activeCount;
    private final List<ParticlePacket> packetBuffer = new ArrayList<>();

    /** Uses the server's scheduler ({@link MinecraftServer#getSchedulerManager()}). */
    public ParticleEffects() {
        this(MinecraftServer.getSchedulerManager());
    }

    /**
     * @param scheduler scheduler to tick on, or null to drive {@link #tick()} yourself
     */
    public ParticleEffects(@Nullable Scheduler scheduler) {
        this.scheduler = scheduler;
    }

    // ------------------------------------------------------------------ registry

    public ParticleEffect register(String id, ParticleEffect effect) {
        registry.put(id, effect);
        return effect;
    }

    public ParticleEffect load(String id, Path file) throws IOException {
        return register(id, ParticleEffect.load(file));
    }

    /** Loads every {@code *.particle.json} (or {@code *.json}) in a directory; the id is the file name without extension. */
    public Map<String, ParticleEffect> loadDirectory(Path directory) throws IOException {
        Map<String, ParticleEffect> loaded = new java.util.TreeMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                String name = file.getFileName().toString();
                String id = name.endsWith(".particle.json") ? name.substring(0, name.length() - 14) : name.substring(0, name.length() - 5);
                loaded.put(id, load(id, file));
            }
        }
        return loaded;
    }

    public @Nullable ParticleEffect get(String id) {
        return registry.get(id);
    }

    public Collection<String> ids() {
        return registry.keySet();
    }

    private ParticleEffect require(String id) {
        ParticleEffect effect = registry.get(id);
        if (effect == null) throw new IllegalArgumentException("Unknown particle effect '" + id + "'");
        return effect;
    }

    // ------------------------------------------------------------------ playing

    public EffectHandle play(String id, Instance instance, Point position, PlayOptions options) {
        return play(require(id), EffectAnchor.at(instance, position), options);
    }

    public EffectHandle play(ParticleEffect effect, Instance instance, Point position, PlayOptions options) {
        return play(effect, EffectAnchor.at(instance, position), options);
    }

    public EffectHandle play(String id, EffectAnchor anchor, PlayOptions options) {
        return play(require(id), anchor, options);
    }

    /** Attached to an entity; {@code offset} is in the entity's frame (+Z forward) and follows its yaw. */
    public EffectHandle playOn(String id, Entity entity, Vec offset, PlayOptions options) {
        return play(require(id), EffectAnchor.entity(entity, offset, true), options);
    }

    public EffectHandle play(ParticleEffect effect, EffectAnchor anchor, PlayOptions options) {
        RenderSettings base = effect.render();
        RenderSettings settings = new RenderSettings(base.particle(), base.segmentTicks(), base.refreshTicks(),
                options.maxPacketsPerTick > 0 ? options.maxPacketsPerTick : base.maxPacketsPerTick(),
                options.maxParticles > 0 ? options.maxParticles : base.maxAlive(),
                options.viewDistance > 0 ? options.viewDistance : base.viewDistance(), base.altParticle());
        Map<String, Double> vars = new java.util.HashMap<>(options.variables);
        double yaw = !Double.isNaN(options.yaw) ? options.yaw
                : vars.containsKey("yaw") ? vars.get("yaw") : vars.getOrDefault("variable.yaw", 0.0);
        EmitterInstance emitter = new EmitterInstance(effect, vars, options.scale,
                options.color == null ? null : options.color.clone(),
                options.particle == null ? null : ParticleBackend.of(options.particle),
                settings, options.force, new SplittableRandom());
        Running running = new Running(emitter, anchor, yaw, options.timeoutTicks);
        pending.add(running);
        ensureTask();
        return running;
    }

    public int activeCount() {
        return activeCount + pending.size();
    }

    public void stopAll() {
        for (Running r : pending) r.stop();
        synchronized (active) {
            for (Running r : active) r.stop();
        }
    }

    @Override
    public void close() {
        stopAll();
        Task t = task;
        if (t != null) t.cancel();
        task = null;
    }

    private synchronized void ensureTask() {
        if (scheduler == null || task != null) return;
        task = scheduler.submitTask(() -> {
            try {
                tick();
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR, "Particle tick failed", t);
            }
            return TaskSchedule.nextTick();
        });
    }

    /** Advances every playing effect by one tick. Called by the scheduler task; call it yourself if you passed a null scheduler. */
    public void tick() {
        synchronized (active) {
            Running added;
            while ((added = pending.poll()) != null) active.add(added);
            for (int i = 0; i < active.size(); i++) {
                Running r = active.get(i);
                boolean keep;
                try {
                    keep = r.tick(packetBuffer);
                    r.errors = 0;
                } catch (Throwable t) {
                    r.errors++;
                    LOGGER.log(System.Logger.Level.ERROR, "Particle effect '" + r.emitter.effect().identifier()
                            + "' failed (" + r.errors + "/" + MAX_CONSECUTIVE_ERRORS + ")", t);
                    keep = r.errors < MAX_CONSECUTIVE_ERRORS;
                    if (!keep) r.stop();
                } finally {
                    packetBuffer.clear();
                }
                if (!keep) {
                    active.set(i, active.getLast());
                    active.removeLast();
                    i--;
                }
            }
            activeCount = active.size();
        }
    }

    // ------------------------------------------------------------------ running effect

    private static final class Running implements EffectHandle {
        final EmitterInstance emitter;
        final EffectAnchor anchor;
        final ConcurrentLinkedQueue<Consumer<Running>> commands = new ConcurrentLinkedQueue<>();
        final int timeoutTicks;
        volatile boolean stopped;
        volatile long age;
        int errors;
        double yaw;
        @Nullable Point manualPosition;

        Running(EmitterInstance emitter, EffectAnchor anchor, double yaw, int timeoutTicks) {
            this.emitter = emitter;
            this.anchor = anchor;
            this.yaw = yaw;
            this.timeoutTicks = timeoutTicks;
        }

        /** @return false when finished */
        boolean tick(List<ParticlePacket> packets) {
            Consumer<Running> command;
            while ((command = commands.poll()) != null) command.accept(this);
            if (stopped || emitter.isFinished()) return false;
            if (timeoutTicks > 0 && age >= timeoutTicks) {
                emitter.stop();
                return false;
            }

            Instance instance = anchor.instance();
            Point pos = anchor instanceof EffectAnchor.Fixed && manualPosition != null ? manualPosition : anchor.position();
            if (instance == null || pos == null) {
                emitter.stop();
                return false;
            }
            double anchorYaw = anchor.yaw();
            Vec extents = anchor.extents();
            if (extents != null) emitter.setEntityExtents(extents.x(), extents.y(), extents.z());
            emitter.setFrame(pos.x(), pos.y(), pos.z(), Double.isNaN(anchorYaw) ? yaw : anchorYaw);
            emitter.tick(packets);
            age++;

            if (!packets.isEmpty()) {
                double range = emitter.settings().viewDistance();
                double range2 = range * range;
                for (Player player : instance.getPlayers()) {
                    if (player.getPosition().distanceSquared(pos) <= range2) player.sendPackets(packets);
                }
            }
            return !emitter.isFinished();
        }

        @Override
        public void stop() {
            stopped = true;
            commands.add(r -> r.emitter.stop());
        }

        @Override
        public void stopEmitting() {
            commands.add(r -> r.emitter.stopEmitting());
        }

        @Override
        public void setVariable(String name, double value) {
            commands.add(r -> r.emitter.setVariable(name, value));
        }

        @Override
        public void setPosition(Point position) {
            commands.add(r -> r.manualPosition = position);
        }

        @Override
        public void setYaw(double degrees) {
            commands.add(r -> r.yaw = degrees);
        }

        @Override
        public boolean isAlive() {
            return !stopped && !emitter.isFinished();
        }

        @Override
        public long ageTicks() {
            return age;
        }

        @Override
        public long packetsSent() {
            return emitter.totalPackets();
        }
    }
}
