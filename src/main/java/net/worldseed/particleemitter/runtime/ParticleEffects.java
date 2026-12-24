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
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.timer.Scheduler;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;
import net.worldseed.particleemitter.effect.GpuEffect;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleEvent;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.molang.MolangVariables;
import net.worldseed.particleemitter.render.GpuParticleAtlas;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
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
    private final Set<String> warnedGpu = ConcurrentHashMap.newKeySet();
    private final List<Running> active = new ArrayList<>();
    private final @Nullable Scheduler scheduler;
    private volatile @Nullable Task task;
    private volatile int activeCount;
    private volatile @Nullable ParticleFontAtlas fontAtlas;
    private volatile @Nullable GpuParticleAtlas gpuAtlas;
    private volatile @Nullable Predicate<Player> gpuViewers;
    private final ConcurrentLinkedQueue<GpuPlayback> pendingGpu = new ConcurrentLinkedQueue<>();
    private final List<GpuPlayback> activeGpu = new ArrayList<>();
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

    /** Lets players' graphics cards draw every effect that has a {@code gpu} section and is in this atlas. */
    public void setGpuAtlas(@Nullable GpuParticleAtlas atlas) {
        this.gpuAtlas = atlas;
    }

    /**
     * Who has the resource pack with the {@link #setGpuAtlas atlas}; null, the default, for everybody. The others get
     * the same effect from its Snowstorm components. The server simulates those only while such a player is near.
     * Asked for every player near an effect, each tick, so it must be quick.
     */
    public void setGpuViewers(@Nullable Predicate<Player> viewers) {
        this.gpuViewers = viewers;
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
        Map<String, ParticleEffect> loaded = new TreeMap<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> Files.isRegularFile(f) && f.toString().endsWith(".json")).sorted().toList()) {
                String name = file.getFileName().toString();
                if (name.equals("particle_atlas.json") || name.equals("gpu_atlas.json")) continue;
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
        Predicate<Player> have = gpuViewers, wanted = options.viewerFilter;
        GpuPlayback gpu = gpuPlayback(effect, anchor, options, have);
        if (gpu == null) return simulate(effect, anchor, options, 0, wanted, null);
        if (have == null) {
            if (options.onComplete != null) gpu.onComplete(options.onComplete);
            return gpu;
        }
        return new GpuAndCpu(gpu, simulate(effect, anchor, options, 0,
                player -> !have.test(player) && (wanted == null || wanted.test(player)), gpu));
    }

    /** Null if the effect, the pack or the options leave it to the server. */
    private @Nullable GpuPlayback gpuPlayback(ParticleEffect effect, EffectAnchor anchor, PlayOptions options, @Nullable Predicate<Player> have) {
        GpuParticleAtlas atlas = gpuAtlas;
        if (atlas == null || effect.gpu() == null || options.backend != null || options.particle != null) return null;
        var layers = effect.gpu().layers(options.palette);
        var glyphs = new ArrayList<String>();
        for (var layer : layers) {
            String glyph = atlas.character(layer);
            if (glyph == null) {
                if (warnedGpu.add(effect.identifier())) LOGGER.log(System.Logger.Level.WARNING, "Particle effect '" + effect.identifier()
                        + "' is not in the GPU atlas as it is now; build the resource pack again. The server simulates it until then");
                return null;
            }
            glyphs.add(glyph);
        }
        var playback = new GpuPlayback(layers, glyphs, atlas, anchor, Double.isNaN(options.yaw) ? 0 : options.yaw,
                options.viewDistance > 0 ? options.viewDistance : effect.render().viewDistance(), options, have);
        pendingGpu.add(playback);
        ensureTask();
        return playback;
    }

    /** Plays the effect's components, or its {@code gpu} layers one by one if it is to be simulated from those. */
    private EffectHandle simulate(ParticleEffect effect, EffectAnchor anchor, PlayOptions options, int depth,
                                  @Nullable Predicate<Player> viewerFilter, @Nullable GpuPlayback gpu) {
        List<GpuEffect.Layer> layers = effect.gpu() == null ? List.of() : effect.gpu().layers(options.palette);
        if (layers.isEmpty() || layers.getFirst().plain() == null)
            return playInternal(effect, anchor, options, depth, viewerFilter, gpu, null, options.onComplete);
        var parts = new ArrayList<EffectHandle>();
        for (var layer : layers)
            parts.add(playInternal(layer.plain(), layer.aim() == null ? anchor : aimed(anchor, layer.aim()), options, depth, viewerFilter, gpu, layer, null));
        var all = new Layers(parts);
        Runnable done = options.onComplete;
        if (done != null) all.onComplete(gpu == null ? done : () -> gpu.onComplete(done));
        return all;
    }

    /** The same place, facing one of its locators; up if there is no such locator. */
    private static EffectAnchor aimed(EffectAnchor from, String locator) {
        if (from instanceof EffectAnchor.Fixed) return from; // it has no locators, and it can be moved
        return new EffectAnchor() {
            private @Nullable Vec path() {
                Point at = from.position(), to = from.locator(locator);
                return at == null || to == null || at.distanceSquared(to) < 1e-9 ? null : to.sub(at).asVec();
            }

            @Override
            public @Nullable Instance instance() {
                return from.instance();
            }

            @Override
            public @Nullable Point position() {
                return from.position();
            }

            @Override
            public double yaw() {
                Vec path = path();
                return path == null ? from.yaw() : Math.toDegrees(Math.atan2(-path.x(), path.z()));
            }

            @Override
            public double pitch() {
                Vec path = path();
                return path == null ? -90 : -Math.toDegrees(Math.atan2(path.y(), Math.hypot(path.x(), path.z())));
            }
        };
    }

    /** @param gpu draws the effect for everybody else; the simulation then waits until someone is near who needs it */
    private Running playInternal(ParticleEffect effect, EffectAnchor anchor, PlayOptions options, int depth,
                                 @Nullable Predicate<Player> viewerFilter, @Nullable GpuPlayback gpu,
                                 @Nullable GpuEffect.Layer layer, @Nullable Runnable done) {
        RenderSettings base = effect.render();
        RenderSettings settings = new RenderSettings(base.particle(), base.segmentTicks(), base.refreshTicks(),
                options.maxPacketsPerTick > 0 ? options.maxPacketsPerTick : base.maxPacketsPerTick(),
                options.maxParticles > 0 ? options.maxParticles : base.maxAlive(),
                options.viewDistance > 0 ? options.viewDistance : base.viewDistance(), base.altParticle(), base.maxError());
        Map<String, Double> vars = new HashMap<>(options.variables);
        double yaw = !Double.isNaN(options.yaw) ? options.yaw
                : vars.containsKey("yaw") ? vars.get("yaw") : vars.getOrDefault("variable.yaw", 0.0);
        double pitch = !Double.isNaN(options.pitch) ? options.pitch : 0.0;
        if (layer != null) {
            vars.put(GpuEffect.LENGTH, options.length / options.scale);
            if (layer.aim() != null) pitch = -90; // until the anchor knows better: up
        }
        ParticleBackend backend = options.backend != null ? options.backend
                : options.particle != null ? ParticleBackend.of(options.particle) : null;
        ParticleFontAtlas atlas = options.fontAtlas != null ? options.fontAtlas : this.fontAtlas;

        EmitterInstance emitter = new EmitterInstance(effect, vars, options.scale,
                options.color == null ? null : options.color.clone(),
                backend, atlas, settings, options.force, new SplittableRandom());
        emitter.setThinBeyond(options.thinBeyond);
        if (layer == null) emitter.setLength(options.length); // a layer has it in its expressions
        if (options.queryResolver != null) emitter.setQueryResolver(options.queryResolver);

        Running running = new Running(this, emitter, anchor, yaw, pitch, options.timeoutTicks, viewerFilter,
                gpu == null || done == null ? done : () -> gpu.onComplete(done), depth, gpu);
        emitter.setEventSink(running);
        pending.add(running);
        ensureTask();
        return running;
    }

    public int activeCount() {
        return activeCount + pending.size() + pendingGpu.size();
    }

    public void stopInInstance(Instance instance) {
        for (Running r : pending) {
            if (r.anchor.instance() == instance) r.stop();
        }
        synchronized (active) {
            for (Running r : active) {
                if (r.anchor.instance() == instance || r.lastInstance == instance) r.stop();
            }
            pendingGpu.forEach(p -> { if (p.anchor.instance() == instance) p.stop(); });
            activeGpu.forEach(p -> { if (p.lastInstance == instance) p.stop(); });
        }
    }

    public void stopAll() {
        for (Running r : pending) r.stop();
        synchronized (active) {
            for (Running r : active) r.stop();
            pendingGpu.forEach(GpuPlayback::stop);
            activeGpu.forEach(GpuPlayback::stop);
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
            for (GpuPlayback gpu; (gpu = pendingGpu.poll()) != null; ) activeGpu.add(gpu);
            activeGpu.removeIf(playback -> {
                boolean keep = false;
                try {
                    keep = playback.tick();
                } catch (Throwable t) {
                    LOGGER.log(System.Logger.Level.ERROR, "GPU particle effect failed", t);
                    playback.clear();
                }
                if (!keep) playback.finish();
                return !keep;
            });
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
            activeCount = activeGpu.size() + (int) active.stream().filter(r -> !r.waiting).count();
        }
    }

    /** One effect that some players' graphics cards draw and the server simulates for the rest. It is over when both are. */
    private record GpuAndCpu(EffectHandle gpu, EffectHandle cpu) implements EffectHandle {
        @Override public void stop() { gpu.stop(); cpu.stop(); }
        @Override public void stopEmitting() { gpu.stopEmitting(); cpu.stopEmitting(); }
        @Override public void emit(int count) { cpu.emit(count); }
        @Override public void setVariable(String name, double value) { cpu.setVariable(name, value); }
        @Override public void setPosition(Point position) { gpu.setPosition(position); cpu.setPosition(position); }
        @Override public void setYaw(double degrees) { gpu.setYaw(degrees); cpu.setYaw(degrees); }
        @Override public void setPitch(double degrees) { cpu.setPitch(degrees); }
        @Override public void onComplete(Runnable callback) { cpu.onComplete(() -> gpu.onComplete(callback)); }
        @Override public boolean isAlive() { return gpu.isAlive() || cpu.isAlive(); }
        @Override public int aliveParticles() { return gpu.aliveParticles() + cpu.aliveParticles(); }
        @Override public long ageTicks() { return Math.max(gpu.ageTicks(), cpu.ageTicks()); }
        @Override public long packetsSent() { return gpu.packetsSent() + cpu.packetsSent(); }
    }

    /** An effect that is simulated from its {@code gpu} layers, each on its own. It is over when all of them are. */
    private record Layers(List<EffectHandle> parts) implements EffectHandle {
        @Override public void stop() { parts.forEach(EffectHandle::stop); }
        @Override public void stopEmitting() { parts.forEach(EffectHandle::stopEmitting); }
        @Override public void setVariable(String name, double value) { parts.forEach(p -> p.setVariable(name, value)); }
        @Override public void setPosition(Point position) { parts.forEach(p -> p.setPosition(position)); }
        @Override public void setYaw(double degrees) { parts.forEach(p -> p.setYaw(degrees)); }
        @Override public void onComplete(Runnable callback) { if (callback != null) after(0, callback); }
        @Override public boolean isAlive() { return parts.stream().anyMatch(EffectHandle::isAlive); }
        @Override public int aliveParticles() { return parts.stream().mapToInt(EffectHandle::aliveParticles).sum(); }
        @Override public long ageTicks() { return parts.stream().mapToLong(EffectHandle::ageTicks).max().orElse(0); }
        @Override public long packetsSent() { return parts.stream().mapToLong(EffectHandle::packetsSent).sum(); }

        private void after(int part, Runnable callback) {
            parts.get(part).onComplete(part + 1 == parts.size() ? callback : () -> after(part + 1, callback));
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
        final @Nullable GpuPlayback gpu;
        final Set<Player> syncedViewers = new HashSet<>();
        final List<Runnable> completionCallbacks = new ArrayList<>();
        volatile boolean stopped;
        volatile boolean completed;
        volatile long age;
        /** Everybody near sees the {@link #gpu}'s particles, so there is nothing to simulate yet. */
        boolean waiting;
        int errors;
        double yaw;
        double pitch;
        @Nullable Point manualPosition;
        @Nullable Instance lastInstance;
        @Nullable Point lastPos;

        Running(ParticleEffects runtime, EmitterInstance emitter, EffectAnchor anchor,
                double yaw, double pitch, int timeoutTicks,
                @Nullable Predicate<Player> viewerFilter, @Nullable Runnable onComplete, int depth, @Nullable GpuPlayback gpu) {
            this.runtime = runtime;
            this.emitter = emitter;
            this.anchor = anchor;
            this.yaw = yaw;
            this.pitch = pitch;
            this.timeoutTicks = timeoutTicks;
            this.viewerFilter = viewerFilter;
            this.depth = depth;
            this.gpu = gpu;
            this.waiting = gpu != null;
            if (onComplete != null) this.completionCallbacks.add(onComplete);
        }

        /** @return false when finished */
        boolean tick(List<SendablePacket> packets, List<SendablePacket> syncBuffer) {
            Consumer<Running> command;
            while ((command = commands.poll()) != null) command.accept(this);
            long missed = 0;
            if (waiting) {
                if (stopped || !gpu.isAlive()) {
                    emitter.stop();
                    return false;
                }
                if (!needed()) {
                    age++;
                    return true;
                }
                waiting = false;
                missed = age;
            }
            boolean timedOut = timeoutTicks > 0 && age >= timeoutTicks;
            if (stopped || timedOut || emitter.isFinished() || !advance(packets, syncBuffer, missed) || emitter.isFinished()) {
                cleanupViewers(syncBuffer);
                return false;
            }
            return true;
        }

        /** Whether a player near here can't see the {@link #gpu}'s particles. Hundreds ask this every tick, so the anchor comes last. */
        private boolean needed() {
            Instance instance = anchor.instance();
            if (instance == null) return false;
            Point pos = null;
            for (Player player : instance.getPlayers()) {
                if (viewerFilter != null && !viewerFilter.test(player)) continue;
                if (pos == null && (pos = position()) == null) return false;
                if (sees(player, pos)) return true;
            }
            return false;
        }

        private @Nullable Point position() {
            return anchor instanceof EffectAnchor.Fixed && manualPosition != null ? manualPosition : anchor.position();
        }

        private boolean sees(Player player, Point pos) {
            double range = emitter.settings().viewDistance();
            return player.getPosition().distanceSquared(pos) <= range * range && (viewerFilter == null || viewerFilter.test(player));
        }

        /**
         * @param missed ticks to simulate first without sending them, for a viewer who came late
         * @return false if the anchor is gone
         */
        private boolean advance(List<SendablePacket> packets, List<SendablePacket> syncBuffer, long missed) {
            Instance instance = anchor.instance();
            Point pos = position();
            if (instance == null || pos == null) return false;

            if (lastInstance != instance) {
                detachViewers(syncedViewers, syncBuffer);
                syncedViewers.clear();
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
            double range = emitter.settings().viewDistance(), nearest = range * range;
            List<Player> inRange = new ArrayList<>();
            for (Player player : instance.getPlayers()) {
                if (!sees(player, pos)) continue;
                inRange.add(player);
                nearest = Math.min(nearest, player.getPosition().distanceSquared(pos));
            }
            emitter.setViewerDistance(Math.sqrt(nearest));
            if (missed > 0) {
                emitter.setEventSink(null); // sounds and other effects from before are over
                for (; missed > 0 && !emitter.isFinished(); missed--) emitter.tickPackets(packets);
                packets.clear();
                emitter.setEventSink(this);
            }
            emitter.tickPackets(packets);
            age++;
            sendToViewers(inRange, packets, syncBuffer);
            return true;
        }

        private void sendToViewers(List<Player> inRange, List<SendablePacket> packets, List<SendablePacket> syncBuffer) {
            if (syncedViewers.size() != inRange.size() || !syncedViewers.containsAll(inRange)) {
                Set<Player> staying = new HashSet<>(inRange);
                List<Player> departed = syncedViewers.stream().filter(p -> !staying.contains(p)).toList();
                detachViewers(departed, syncBuffer);
                departed.forEach(syncedViewers::remove);
            }
            send(syncedViewers, packets);

            if (syncedViewers.size() == inRange.size()) return;
            List<Player> joined = inRange.stream().filter(p -> !syncedViewers.contains(p)).toList();
            // Live TextDisplay particles come as they are now, which includes what this tick did to them.
            syncBuffer.clear();
            emitter.writeViewerJoinPackets(syncBuffer);
            for (SendablePacket packet : packets) {
                if (packet instanceof ParticlePacket) syncBuffer.add(packet);
            }
            send(joined, syncBuffer);
            syncedViewers.addAll(joined);
        }

        private static void send(Collection<Player> players, List<SendablePacket> packets) {
            if (packets.isEmpty()) return;
            // Encoded once, however many players see it.
            List<SendablePacket> shared = players.size() < 2 ? packets : packets.stream()
                    .map(packet -> packet instanceof ServerPacket plain ? new CachedPacket(plain) : packet).toList();
            for (Player player : players) {
                if (player.isOnline()) player.sendPackets(shared);
            }
        }

        private void detachViewers(Collection<Player> viewers, List<SendablePacket> syncBuffer) {
            if (viewers.isEmpty()) return;
            syncBuffer.clear();
            emitter.writeViewerLeavePackets(syncBuffer);
            send(viewers, syncBuffer);
        }

        void cleanupViewers(List<SendablePacket> syncBuffer) {
            emitter.stop();
            syncBuffer.clear();
            emitter.flushDestroyedDisplays(syncBuffer);
            send(syncedViewers, syncBuffer);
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
            if (preEffect != null) preEffect.evaluate(sourceCtx);
            // Forward non-built-in user variables from source context if referenced by child
            for (var entry : child.variables().names().entrySet()) {
                String varName = entry.getKey();
                if (!MolangVariables.isBuiltIn(varName)) {
                    int srcSlot = sourceCtx.variables().find(varName);
                    if (srcSlot >= 0 && sourceCtx.isSet(srcSlot)) {
                        opts.variable(varName, sourceCtx.get(srcSlot));
                    }
                }
            }
            EffectAnchor childAnchor = (type == ParticleEvent.SpawnType.EMITTER_BOUND)
                    ? EffectAnchor.following(lastInstance, () -> isAlive() ? lastPos : null, emitter::yaw)
                    : EffectAnchor.at(lastInstance, new Pos(x, y, z));
            runtime.simulate(child, childAnchor, opts, depth + 1, viewerFilter, null);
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
