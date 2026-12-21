package net.worldseed.particleemitter.runtime;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.event.EventListener;
import net.minestom.server.event.instance.InstanceUnregisterEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.CachedPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.timer.Scheduler;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleEvent;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Registry of effects plus the runtime that plays them. One scheduler task ticks every playing
 * effect once per server tick and sends each effect's packets to the players within its view
 * distance. Supports both vanilla particle backends and custom {@code TextDisplay} particles
 * (with automatic viewer join/leave/stop/instance-unregister entity cleanup), Snowstorm
 * sub-emitter events, and sound events.
 */
public final class ParticleEffects implements AutoCloseable {
    private static final System.Logger LOGGER = System.getLogger(ParticleEffects.class.getName());
    private static final int MAX_CONSECUTIVE_ERRORS = 5;
    private static final int MAX_SUB_EMITTER_DEPTH = 4;

    /** Callback for Snowstorm {@code sound_effect} events. */
    @FunctionalInterface
    public interface SoundHandler {
        void play(Instance instance, String soundEvent, double x, double y, double z, double viewDistance);
    }

    public static final SoundHandler DEFAULT_SOUND_HANDLER = (instance, soundEvent, x, y, z, viewDistance) -> {
        Key key;
        try {
            key = soundEvent.contains(":") ? Key.key(soundEvent) : Key.key("minecraft", soundEvent);
        } catch (Exception ignored) {
            return;
        }
        Sound sound = Sound.sound(key, Sound.Source.AMBIENT, 1f, 1f);
        double r2 = viewDistance * viewDistance;
        for (Player player : instance.getPlayers()) {
            if (player.getPosition().distanceSquared(x, y, z) <= r2) {
                player.playSound(sound, x, y, z);
            }
        }
    };

    private final Map<String, ParticleEffect> registry = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Running> pending = new ConcurrentLinkedQueue<>();
    /** Effects already reported for losing particles to their packet budget. */
    private final Set<String> warnedDrops = ConcurrentHashMap.newKeySet();
    private final List<Running> active = new ArrayList<>();
    private final @Nullable Scheduler scheduler;
    private volatile @Nullable Task task;
    private volatile int activeCount;
    private volatile @Nullable ParticleFontAtlas fontAtlas;
    private volatile @Nullable SoundHandler soundHandler = DEFAULT_SOUND_HANDLER;
    private @Nullable EventListener<InstanceUnregisterEvent> instanceUnregisterListener;
    private final List<SendablePacket> packetBuffer = new ArrayList<>();
    private final List<SendablePacket> viewerSyncBuffer = new ArrayList<>();

    /** Uses the server's scheduler ({@link MinecraftServer#getSchedulerManager()}). */
    public ParticleEffects() {
        this(MinecraftServer.getSchedulerManager());
    }

    /**
     * @param scheduler scheduler to tick on, or null to drive {@link #tick()} yourself
     */
    public ParticleEffects(@Nullable Scheduler scheduler) {
        this.scheduler = scheduler;
        if (scheduler != null && MinecraftServer.process() != null) {
            EventListener<InstanceUnregisterEvent> listener = EventListener.of(InstanceUnregisterEvent.class, e -> stopInInstance(e.getInstance()));
            MinecraftServer.getGlobalEventHandler().addListener(listener);
            this.instanceUnregisterListener = listener;
        }
    }

    // ------------------------------------------------------------------ configuration

    /** Sets the default {@link ParticleFontAtlas} used by {@code TextDisplay} and {@code auto} effects. */
    public void setFontAtlas(@Nullable ParticleFontAtlas atlas) {
        this.fontAtlas = atlas;
    }

    public @Nullable ParticleFontAtlas fontAtlas() {
        return fontAtlas;
    }

    /** Sets how Snowstorm {@code sound_effect} events are played (null disables sound events). */
    public void setSoundHandler(@Nullable SoundHandler handler) {
        this.soundHandler = handler;
    }

    // ------------------------------------------------------------------ registry

    public ParticleEffect register(ParticleEffect effect) {
        registry.put(effect.identifier(), effect);
        int colon = effect.identifier().indexOf(':');
        if (colon >= 0 && colon + 1 < effect.identifier().length()) {
            registry.putIfAbsent(effect.identifier().substring(colon + 1), effect);
        }
        return effect;
    }

    public ParticleEffect register(String id, ParticleEffect effect) {
        registry.put(id, effect);
        if (!effect.identifier().equals("unnamed")) {
            registry.putIfAbsent(effect.identifier(), effect);
        }
        return effect;
    }

    public ParticleEffect load(String id, Path file) throws IOException {
        return register(id, ParticleEffect.load(file));
    }

    /** Loads every {@code *.particle.json} (or {@code *.json}) in a directory; registers by filename stem and identifier. */
    public Map<String, ParticleEffect> loadDirectory(Path directory) throws IOException {
        Map<String, ParticleEffect> loaded = new java.util.TreeMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(".json")).sorted().toList()) {
                String name = file.getFileName().toString();
                if (name.equals("particle_atlas.json")) continue;
                String id = name.endsWith(".particle.json") ? name.substring(0, name.length() - 14) : name.substring(0, name.length() - 5);
                loaded.put(id, load(id, file));
            }
        }
        return loaded;
    }

    public @Nullable ParticleEffect get(String id) {
        ParticleEffect direct = registry.get(id);
        if (direct != null) return direct;
        int colon = id.indexOf(':');
        if (colon >= 0 && colon + 1 < id.length()) {
            return registry.get(id.substring(colon + 1));
        }
        return null;
    }

    public Collection<String> ids() {
        return registry.keySet();
    }

    private ParticleEffect require(String id) {
        ParticleEffect effect = get(id);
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
        return playInternal(effect, anchor, options, 0);
    }

    private EffectHandle playInternal(ParticleEffect effect, EffectAnchor anchor, PlayOptions options, int depth) {
        RenderSettings base = effect.render();
        RenderSettings settings = new RenderSettings(base.particle(), base.segmentTicks(), base.refreshTicks(),
                options.maxPacketsPerTick > 0 ? options.maxPacketsPerTick : base.maxPacketsPerTick(),
                options.maxParticles > 0 ? options.maxParticles : base.maxAlive(),
                options.viewDistance > 0 ? options.viewDistance : base.viewDistance(), base.altParticle());
        Map<String, Double> vars = new java.util.HashMap<>(options.variables);
        double yaw = !Double.isNaN(options.yaw) ? options.yaw
                : vars.containsKey("yaw") ? vars.get("yaw") : vars.getOrDefault("variable.yaw", 0.0);
        double pitch = !Double.isNaN(options.pitch) ? options.pitch : 0.0;
        ParticleBackend backend = options.backend != null ? options.backend
                : options.particle != null ? ParticleBackend.of(options.particle) : null;
        ParticleFontAtlas atlas = options.fontAtlas != null ? options.fontAtlas : this.fontAtlas;

        EmitterInstance emitter = new EmitterInstance(effect, vars, options.scale,
                options.color == null ? null : options.color.clone(),
                backend, atlas, settings, options.force, new SplittableRandom());
        if (options.queryResolver != null) emitter.setQueryResolver(options.queryResolver);

        Running running = new Running(this, emitter, anchor, yaw, pitch, options.timeoutTicks,
                options.viewerFilter, options.onComplete, depth);
        emitter.setEventSink(running);
        pending.add(running);
        ensureTask();
        return running;
    }

    public int activeCount() {
        return activeCount + pending.size();
    }

    public void stopInInstance(Instance instance) {
        for (Running r : pending) {
            if (r.anchor.instance() == instance) r.stop();
        }
        synchronized (active) {
            for (Running r : active) {
                if (r.anchor.instance() == instance || r.lastInstance == instance) r.stop();
            }
        }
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
        tick(); // flush destroy packets for any TextDisplay entities
        Task t = task;
        if (t != null) t.cancel();
        task = null;
        EventListener<InstanceUnregisterEvent> listener = instanceUnregisterListener;
        if (listener != null && MinecraftServer.process() != null) {
            MinecraftServer.getGlobalEventHandler().removeListener(listener);
            instanceUnregisterListener = null;
        }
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
                    keep = r.tick(packetBuffer, viewerSyncBuffer);
                    r.errors = 0;
                } catch (Throwable t) {
                    r.errors++;
                    LOGGER.log(System.Logger.Level.ERROR, "Particle effect '" + r.emitter.effect().identifier()
                            + "' failed (" + r.errors + "/" + MAX_CONSECUTIVE_ERRORS + ")", t);
                    keep = r.errors < MAX_CONSECUTIVE_ERRORS;
                    if (!keep) r.cleanupViewers(viewerSyncBuffer);
                } finally {
                    packetBuffer.clear();
                    viewerSyncBuffer.clear();
                }
                if (!keep) {
                    r.notifyComplete();
                    active.set(i, active.getLast());
                    active.removeLast();
                    i--;
                }
            }
            activeCount = active.size();
        }
    }

    // ------------------------------------------------------------------ running effect

    private static final class Running implements EffectHandle, EmitterInstance.EventSink {
        final ParticleEffects runtime;
        final EmitterInstance emitter;
        final EffectAnchor anchor;
        final ConcurrentLinkedQueue<Consumer<Running>> commands = new ConcurrentLinkedQueue<>();
        final int timeoutTicks;
        final @Nullable Predicate<Player> viewerFilter;
        final int depth;
        final Set<Player> syncedViewers = new HashSet<>();
        final List<Runnable> completionCallbacks = new ArrayList<>();
        volatile boolean stopped;
        volatile boolean completed;
        volatile long age;
        int errors;
        double yaw;
        double pitch;
        @Nullable Point manualPosition;
        @Nullable Instance lastInstance;
        @Nullable Point lastPos;

        Running(ParticleEffects runtime, EmitterInstance emitter, EffectAnchor anchor,
                double yaw, double pitch, int timeoutTicks,
                @Nullable Predicate<Player> viewerFilter, @Nullable Runnable onComplete, int depth) {
            this.runtime = runtime;
            this.emitter = emitter;
            this.anchor = anchor;
            this.yaw = yaw;
            this.pitch = pitch;
            this.timeoutTicks = timeoutTicks;
            this.viewerFilter = viewerFilter;
            this.depth = depth;
            if (onComplete != null) this.completionCallbacks.add(onComplete);
        }

        /** @return false when finished */
        boolean tick(List<SendablePacket> packets, List<SendablePacket> syncBuffer) {
            Consumer<Running> command;
            while ((command = commands.poll()) != null) command.accept(this);
            if (stopped || emitter.isFinished()) {
                cleanupViewers(syncBuffer);
                return false;
            }
            if (timeoutTicks > 0 && age >= timeoutTicks) {
                emitter.stop();
                cleanupViewers(syncBuffer);
                return false;
            }

            Instance instance = anchor.instance();
            Point pos = anchor instanceof EffectAnchor.Fixed && manualPosition != null ? manualPosition : anchor.position();
            if (instance == null || pos == null) {
                emitter.stop();
                cleanupViewers(syncBuffer);
                return false;
            }

            if (lastInstance != instance) {
                if (lastInstance != null) detachViewers(syncBuffer);
                lastInstance = instance;
                emitter.setCollisionWorld(CollisionWorld.of(instance));
            }
            lastPos = pos;

            double anchorYaw = anchor.yaw();
            double anchorPitch = anchor.pitch();
            Vec extents = anchor.extents();
            if (extents != null) emitter.setEntityExtents(extents.x(), extents.y(), extents.z());
            emitter.setFrame(pos.x(), pos.y(), pos.z(),
                    Double.isNaN(anchorYaw) ? yaw : anchorYaw,
                    Double.isNaN(anchorPitch) ? pitch : anchorPitch);
            emitter.tickPackets(packets);
            age++;

            // Reconcile viewers in range (handles late-joiners and out-of-range cleanup for TextDisplay particles)
            double range = emitter.settings().viewDistance();
            double range2 = range * range;
            Set<Player> inRange = new HashSet<>();
            for (Player player : instance.getPlayers()) {
                if (player.getPosition().distanceSquared(pos) <= range2
                        && (viewerFilter == null || viewerFilter.test(player))) {
                    inRange.add(player);
                }
            }

            // Remove viewers that left range or disconnected
            if (!syncedViewers.isEmpty()) {
                List<Player> departed = null;
                for (Player prev : syncedViewers) {
                    if (!inRange.contains(prev)) {
                        if (departed == null) departed = new ArrayList<>();
                        departed.add(prev);
                    }
                }
                if (departed != null) {
                    syncBuffer.clear();
                    emitter.writeViewerLeavePackets(syncBuffer);
                    for (Player p : departed) {
                        syncedViewers.remove(p);
                        if (!syncBuffer.isEmpty() && p.isOnline()) p.sendPackets(syncBuffer);
                    }
                }
            }

            // Deliver tick packets to continuing viewers, and full join state to newly entered viewers
            List<Player> joined = null;
            // Encoded once, however many players see it.
            List<SendablePacket> shared = syncedViewers.size() > 1 ? shared(packets) : packets;
            for (Player p : inRange) {
                if (syncedViewers.contains(p)) {
                    if (!packets.isEmpty()) p.sendPackets(shared);
                } else {
                    if (joined == null) joined = new ArrayList<>();
                    joined.add(p);
                }
            }
            if (joined != null) {
                syncBuffer.clear();
                emitter.writeViewerJoinPackets(syncBuffer);
                for (SendablePacket pkt : packets) {
                    if (pkt instanceof net.minestom.server.network.packet.server.play.ParticlePacket) {
                        syncBuffer.add(pkt);
                    }
                }
                List<SendablePacket> join = joined.size() > 1 ? shared(syncBuffer) : syncBuffer;
                for (Player p : joined) {
                    syncedViewers.add(p);
                    if (!join.isEmpty()) p.sendPackets(join);
                }
            }

            if (emitter.isFinished()) {
                cleanupViewers(syncBuffer);
                return false;
            }
            return true;
        }

        private static List<SendablePacket> shared(List<SendablePacket> packets) {
            List<SendablePacket> out = new ArrayList<>(packets.size());
            for (SendablePacket packet : packets) out.add(packet instanceof ServerPacket plain ? new CachedPacket(plain) : packet);
            return out;
        }

        void detachViewers(List<SendablePacket> syncBuffer) {
            if (!syncedViewers.isEmpty()) {
                syncBuffer.clear();
                emitter.writeViewerLeavePackets(syncBuffer);
                if (!syncBuffer.isEmpty()) {
                    for (Player p : syncedViewers) {
                        if (p.isOnline()) p.sendPackets(syncBuffer);
                    }
                }
                syncedViewers.clear();
            }
        }

        void cleanupViewers(List<SendablePacket> syncBuffer) {
            emitter.stop();
            syncBuffer.clear();
            emitter.flushDestroyedDisplays(syncBuffer);
            if (!syncBuffer.isEmpty() && !syncedViewers.isEmpty()) {
                for (Player p : syncedViewers) {
                    if (p.isOnline()) p.sendPackets(syncBuffer);
                }
            }
            syncedViewers.clear();
        }

        void notifyComplete() {
            if (completed) return;
            completed = true;
            if (emitter.droppedSpawns() > 0 && runtime.warnedDrops.add(emitter.effect().identifier())) {
                LOGGER.log(System.Logger.Level.WARNING, "Particle effect '" + emitter.effect().identifier() + "' lost "
                        + emitter.droppedSpawns() + " particles to its limit of " + emitter.settings().maxPacketsPerTick()
                        + " packets a tick; raise max_packets_per_tick or PlayOptions.maxPacketsPerTick to see them all");
            }
            for (Runnable cb : completionCallbacks) {
                try {
                    cb.run();
                } catch (Throwable t) {
                    LOGGER.log(System.Logger.Level.ERROR, "Particle onComplete callback failed", t);
                }
            }
            completionCallbacks.clear();
        }

        // ------------------------------------------------------------------ EventSink

        @Override
        public void onSpawnParticle(String effectId, ParticleEvent.SpawnType type,
                                    double x, double y, double z, double vx, double vy, double vz,
                                    double yawDeg, @Nullable MolangExpression preEffect, MolangContext sourceCtx) {
            if (depth >= MAX_SUB_EMITTER_DEPTH || lastInstance == null) return;
            ParticleEffect child = runtime.get(effectId);
            if (child == null) return;
            PlayOptions opts = PlayOptions.create().yaw(yawDeg).viewerFilter(viewerFilter);
            if (preEffect != null) {
                preEffect.evaluate(sourceCtx);
            }
            // Forward non-built-in user variables from source context if referenced by child
            for (var entry : child.variables().names().entrySet()) {
                String varName = entry.getKey();
                if (!net.worldseed.particleemitter.molang.MolangVariables.isBuiltIn(varName)) {
                    int srcSlot = sourceCtx.variables().find(varName);
                    if (srcSlot >= 0 && sourceCtx.isSet(srcSlot)) {
                        opts.variable(varName, sourceCtx.get(srcSlot));
                    }
                }
            }
            EffectAnchor childAnchor = (type == ParticleEvent.SpawnType.EMITTER_BOUND)
                    ? EffectAnchor.following(lastInstance, () -> isAlive() ? lastPos : null, () -> this.yaw)
                    : EffectAnchor.at(lastInstance, new Pos(x, y, z));
            runtime.playInternal(child, childAnchor, opts, depth + 1);
        }

        @Override
        public void onPlaySound(String soundEvent, double x, double y, double z) {
            SoundHandler handler = runtime.soundHandler;
            if (handler != null && lastInstance != null) {
                handler.play(lastInstance, soundEvent, x, y, z, emitter.settings().viewDistance());
            }
        }

        // ------------------------------------------------------------------ EffectHandle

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
        public void emit(int count) {
            commands.add(r -> r.emitter.emit(count));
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
        public void setPitch(double degrees) {
            commands.add(r -> r.pitch = degrees);
        }

        @Override
        public void onComplete(Runnable callback) {
            if (callback == null) return;
            if (completed) callback.run();
            else commands.add(r -> {
                if (r.completed) callback.run();
                else r.completionCallbacks.add(callback);
            });
        }

        @Override
        public boolean isAlive() {
            return !stopped && !emitter.isFinished();
        }

        @Override
        public int aliveParticles() {
            return emitter.aliveParticles();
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
