package net.worldseed.particleemitter.runtime;

import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.worldseed.particleemitter.effect.EmitterLifetime;
import net.worldseed.particleemitter.effect.EmitterRate;
import net.worldseed.particleemitter.effect.LocalSpace;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleEvent;
import net.worldseed.particleemitter.effect.ParticleMotion;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import net.worldseed.particleemitter.render.TextDisplayRenderer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

import static net.worldseed.particleemitter.molang.MolangVariables.*;

/**
 * One running copy of a {@link ParticleEffect}: the full Snowstorm emitter/particle model simulated at
 * 20 Hz, rendered either as vanilla particle packets ({@link ParticleBackend.Trail}, {@link ParticleBackend.Dust},
 * {@link ParticleBackend.OneShot}) or as packet-based custom {@code TextDisplay} entities
 * ({@link ParticleBackend.TextDisplay}).
 * <p>
 * This class does no networking or scheduling; {@link ParticleEffects} drives it. It is not
 * thread-safe. Call {@link #setFrame} (optional), then {@link #tickPackets} (or {@link #tick}) once per game tick.
 */
public final class EmitterInstance {
    /** Seconds per tick. Clients always simulate particles at 20 Hz. */
    public static final double DT = 0.05;
    private static final double MAX_PARTICLE_LIFETIME = 600;

    /** Callback sink for Snowstorm {@code events} (sub-emitters and sounds). */
    public interface EventSink {
        EventSink NO_OP = new EventSink() {
            @Override
            public void onSpawnParticle(String effectId, ParticleEvent.SpawnType type,
                                        double x, double y, double z, double vx, double vy, double vz,
                                        double yaw, @Nullable MolangExpression preEffect, MolangContext sourceCtx) {
            }

            @Override
            public void onPlaySound(String soundEvent, double x, double y, double z) {
            }
        };

        void onSpawnParticle(String effectId, ParticleEvent.SpawnType type,
                             double x, double y, double z, double vx, double vy, double vz,
                             double yaw, @Nullable MolangExpression preEffect, MolangContext sourceCtx);

        void onPlaySound(String soundEvent, double x, double y, double z);
    }

    private final ParticleEffect effect;
    private final MolangContext ctx;
    private final ParticleBackend backend;
    private final @Nullable ParticleBackend altBackend;
    private final RenderSettings settings;
    private final EmitterFrame frame;
    private final EmitterEvents events;
    private final ParticleSimulator simulator;
    private final ParticleDrawer drawer;
    private final double[] entityHalf = {0.3, 0.9, 0.3};
    private final int yawSlot;
    private final int pitchSlot;

    private final List<SimParticle> particles = new ArrayList<>();
    private final List<Integer> pendingDestroyIds = new ArrayList<>();
    private boolean framed;

    // lifetime
    private double age;
    private double prevAge;
    private int ageTicks;
    private boolean started, active, emittingDone, sleeping, finished, expirationFired;
    private double steadyAccumulator;
    private int manualQueued;
    private double viewerDistance, thinBeyond = Double.POSITIVE_INFINITY;
    /** Reaches 1 for each particle that is drawn; the first always is. */
    private double thinning = 1;

    // stats
    private long droppedSpawns;
    private long spawned;

    private final double[] tmpA = new double[3], tmpB = new double[3];

    public EmitterInstance(ParticleEffect effect, Map<String, Double> variables, double scale,
                           double @Nullable [] colorOverride, @Nullable ParticleBackend backend,
                           RenderSettings settings, boolean force, RandomGenerator random) {
        this(effect, variables, scale, colorOverride, backend, null, settings, force, random);
    }

    public EmitterInstance(ParticleEffect effect, Map<String, Double> variables, double scale,
                           double @Nullable [] colorOverride, @Nullable ParticleBackend backend,
                           @Nullable ParticleFontAtlas fontAtlas,
                           RenderSettings settings, boolean force, RandomGenerator random) {
        this.effect = effect;
        this.ctx = new MolangContext(effect.variables(), random);
        this.settings = settings;
        this.frame = new EmitterFrame(effect.localSpace(), scale);
        this.events = new EmitterEvents(effect, ctx, frame);
        this.simulator = new ParticleSimulator(effect, ctx, frame, events);
        this.drawer = new ParticleDrawer(effect, ctx, frame, simulator, settings, fontAtlas, colorOverride, force);
        this.backend = drawer.resolve(backend != null ? backend : ParticleBackend.of(effect.render().particle()));
        String alt = effect.altWhen() == null ? null : effect.render().altParticle();
        this.altBackend = alt == null ? null : drawer.resolve(ParticleBackend.of(alt));
        this.yawSlot = effect.variables().find("yaw");
        this.pitchSlot = effect.variables().find("pitch");
        variables.forEach(ctx::setVariable);
        if (colorOverride != null) {
            ctx.setVariable("color_r", colorOverride[0]);
            ctx.setVariable("color_g", colorOverride[1]);
            ctx.setVariable("color_b", colorOverride[2]);
            ctx.setVariable("color_a", colorOverride.length >= 4 ? colorOverride[3] : 1.0);
        }
    }

    public EmitterInstance(ParticleEffect effect) {
        this(effect, Map.of(), 1, null, null, null, effect.render(), true, new SplittableRandom());
    }

    // ------------------------------------------------------------------ configuration & control

    public void setCollisionWorld(CollisionWorld world) {
        simulator.world = world == null ? CollisionWorld.EMPTY : world;
    }

    public void setEventSink(EventSink sink) {
        events.sink = sink == null ? EventSink.NO_OP : sink;
    }

    public void setQueryResolver(@Nullable MolangContext.QueryResolver resolver) {
        ctx.setQueryResolver(resolver);
    }

    public MolangContext context() {
        return ctx;
    }

    public ParticleBackend backend() {
        return backend;
    }

    /** Moves the emitter. {@code yawDegrees} uses Minecraft's convention (0 = +Z, 90 = -X). */
    public void setFrame(double x, double y, double z, double yawDegrees) {
        setFrame(x, y, z, yawDegrees, frame.pitch);
    }

    public void setFrame(double x, double y, double z, double yawDegrees, double pitchDegrees) {
        if (framed) {
            frame.vx = x - frame.x;
            frame.vy = y - frame.y;
            frame.vz = z - frame.z;
            double dist = Math.sqrt(frame.vx * frame.vx + frame.vy * frame.vy + frame.vz * frame.vz);
            if (dist > 0 && Double.isFinite(dist)) events.travelled(dist);
        }
        frame.x = x;
        frame.y = y;
        frame.z = z;
        frame.yaw = yawDegrees;
        frame.pitch = pitchDegrees;
        framed = true;
        ctx.setEmitter(yawSlot, yawDegrees);
        ctx.setEmitter(pitchSlot, pitchDegrees);
    }

    /** Bounding box used by {@code emitter_shape_entity_aabb}. */
    public void setEntityExtents(double width, double height, double depth) {
        entityHalf[0] = width / 2;
        entityHalf[1] = height / 2;
        entityHalf[2] = depth / 2;
    }

    /** Distance to the nearest viewer, in blocks. Far away, TextDisplay particles are drawn in fewer steps. */
    public void setViewerDistance(double blocks) {
        viewerDistance = blocks;
        drawer.setViewerDistance(blocks);
    }

    /** See {@link PlayOptions#thinBeyond}. */
    public void setThinBeyond(double blocks) {
        thinBeyond = blocks;
    }

    /** The scale along the yaw, if it is not the same as across. See {@link PlayOptions#scale(double, double)}. */
    public void setLength(double scale) {
        frame.length = scale;
    }

    public void setVariable(String name, double value) {
        ctx.setVariable(name, value);
    }

    public double getVariable(String name) {
        return ctx.getVariable(name);
    }

    /** Queues {@code count} particles for manual emission on the next tick. */
    public void emit(int count) {
        if (count > 0) manualQueued += count;
    }

    /** Stop creating particles; live particles finish their lifetime. */
    public void stopEmitting() {
        emittingDone = true;
        active = false;
    }

    /** Stop immediately: nothing else is sent. Live TextDisplay IDs are queued for destruction. */
    public void stop() {
        if (!finished && started && !expirationFired) {
            fireEmitterExpiration();
        }
        finished = true;
        for (SimParticle p : particles) {
            if (p.track != null) pendingDestroyIds.add(p.track.id);
        }
        particles.clear();
    }

    public boolean isFinished() {
        return finished;
    }

    public int aliveParticles() {
        return particles.size();
    }

    public boolean hasTextDisplayParticles() {
        for (SimParticle p : particles) {
            if (p.track != null) return true;
        }
        return false;
    }

    public long totalPackets() {
        return drawer.totalPackets();
    }

    public long spawnedParticles() {
        return spawned;
    }

    public long droppedSpawns() {
        return droppedSpawns;
    }

    public double age() {
        return age;
    }

    public ParticleEffect effect() {
        return effect;
    }

    public RenderSettings settings() {
        return settings;
    }

    public double originX() {
        return frame.x;
    }

    public double originY() {
        return frame.y;
    }

    public double originZ() {
        return frame.z;
    }

    public double yaw() {
        return frame.yaw;
    }

    // ------------------------------------------------------------------ viewer sync (TextDisplay)

    /** Appends spawn + full metadata packets for every currently alive TextDisplay particle (for a joining viewer). */
    public void writeViewerJoinPackets(List<SendablePacket> out) {
        for (SimParticle p : particles) {
            if (p.track == null) continue;
            drawer.writeJoin(p, out);
        }
    }

    /** Appends a single DestroyEntitiesPacket for all currently alive TextDisplay particles (for a departing viewer). */
    public void writeViewerLeavePackets(List<SendablePacket> out) {
        List<Integer> ids = new ArrayList<>();
        for (SimParticle p : particles) {
            if (p.track != null) ids.add(p.track.id);
        }
        if (!ids.isEmpty()) out.add(TextDisplayRenderer.destroyPacket(ids));
    }

    /** Flushes any queued TextDisplay destroy packets (e.g. immediately after {@link #stop()}). */
    public void flushDestroyedDisplays(List<SendablePacket> out) {
        if (!pendingDestroyIds.isEmpty()) {
            out.add(TextDisplayRenderer.destroyPacket(List.copyOf(pendingDestroyIds)));
            pendingDestroyIds.clear();
        }
    }

    // ------------------------------------------------------------------ tick

    /** Advances one tick and appends only {@link ParticlePacket}s to {@code out} (backwards-compatible API). */
    public void tick(List<ParticlePacket> out) {
        List<SendablePacket> all = new ArrayList<>();
        tickPackets(all);
        for (SendablePacket pkt : all) {
            if (pkt instanceof ParticlePacket pp) out.add(pp);
        }
    }

    public List<ParticlePacket> tick() {
        List<ParticlePacket> out = new ArrayList<>();
        tick(out);
        return out;
    }

    /** Advances one tick and appends all packets ({@link ParticlePacket} and/or {@code TextDisplay} packets) to {@code out}. */
    public void tickPackets(List<SendablePacket> out) {
        if (finished) {
            flushDestroyedDisplays(out);
            return;
        }
        drawer.beginTick();
        if (!started) start();

        ctx.setEmitter(EMITTER_AGE, age);
        ctx.setEmitter(PARTICLE_COUNT, particles.size());
        effect.emitterUpdate().evaluate(ctx);
        events.fireTimeline(prevAge, age);

        boolean activated = updateLifetime();
        updateParticles(out);
        if ((active && !emittingDone) || manualQueued > 0) spawn(activated, out);

        if (emittingDone && particles.isEmpty()) {
            fireEmitterExpiration();
            finished = true;
        }
        flushDestroyedDisplays(out);
        prevAge = age;
        ageTicks++;
        age = ageTicks * DT;
    }

    public List<SendablePacket> tickPackets() {
        List<SendablePacket> out = new ArrayList<>();
        tickPackets(out);
        return out;
    }

    private void start() {
        started = true;
        prevAge = -1;
        rollEmitterRandoms();
        ctx.setEmitter(EMITTER_AGE, 0);
        if (framed) {
            ctx.setEmitter(yawSlot, frame.yaw);
            ctx.setEmitter(pitchSlot, frame.pitch);
        }
        effect.emitterCreation().evaluate(ctx);
        events.fire(effect.emitterEvents().creationEvents());
    }

    private void rollEmitterRandoms() {
        for (int slot = EMITTER_RANDOM_1; slot <= EMITTER_RANDOM_4; slot++) ctx.setEmitter(slot, ctx.random().nextDouble());
    }

    private void fireEmitterExpiration() {
        if (expirationFired) return;
        expirationFired = true;
        events.fire(effect.emitterEvents().expirationEvents());
    }

    /** @return true on the first tick of an active period (instant rates fire then). */
    private boolean updateLifetime() {
        if (emittingDone) return false;
        if (effect.lifetime() instanceof EmitterLifetime.Expression expr) {
            if (expr.expiration().evaluate(ctx) != 0) {
                stopEmitting();
                return false;
            }
            boolean wasActive = active;
            active = expr.activation().evaluate(ctx) != 0;
            return active && !wasActive;
        }

        EmitterLifetime.Looping loop = effect.lifetime() instanceof EmitterLifetime.Looping l ? l : null;
        double activeTime = loop != null ? Math.max(DT, loop.activeTime().evaluate(ctx))
                : ((EmitterLifetime.Once) effect.lifetime()).activeTime().evaluate(ctx);
        ctx.setEmitter(EMITTER_LIFETIME, activeTime);
        if (!active && !sleeping && age == 0) return active = true;
        if (sleeping) return age >= loop.sleepTime().evaluate(ctx) - 1e-9 && restartLoop();
        if (age < activeTime - 1e-9) return false;
        if (loop == null) {
            stopEmitting();
            return false;
        }
        if (loop.sleepTime().evaluate(ctx) > 0) {
            sleeping = true;
            active = false;
            resetAge();
            return false;
        }
        return restartLoop();
    }

    private boolean restartLoop() {
        sleeping = false;
        active = true;
        resetAge();
        prevAge = -1;
        steadyAccumulator = 0;
        rollEmitterRandoms();
        return true;
    }

    private void resetAge() {
        ageTicks = 0;
        age = 0;
        ctx.setEmitter(EMITTER_AGE, 0);
    }

    private void spawn(boolean activated, List<SendablePacket> out) {
        int want = 0;
        if (active && !emittingDone) {
            switch (effect.rate()) {
                case EmitterRate.Instant instant -> {
                    if (activated) want = (int) Math.round(instant.count().evaluate(ctx));
                }
                case EmitterRate.Steady steady -> {
                    steadyAccumulator += Math.max(0, steady.rate().evaluate(ctx)) * DT;
                    int n = (int) steadyAccumulator;
                    steadyAccumulator -= n;
                    int max = (int) steady.maxParticles().evaluate(ctx);
                    want = Math.max(0, Math.min(n, max - particles.size()));
                }
                case EmitterRate.Manual ignored -> {
                }
            }
        }
        if (manualQueued > 0) {
            int max = effect.rate() instanceof EmitterRate.Manual m
                    ? (int) Math.max(0, m.maxParticles().evaluate(ctx))
                    : settings.maxAlive();
            want += Math.min(manualQueued, Math.max(0, max - particles.size() - want));
            manualQueued = 0;
        }
        want = Math.min(want, settings.maxAlive() - particles.size());
        double share = effect.particleEvents().isEmpty() && viewerDistance > thinBeyond ? thinBeyond / viewerDistance : 1;
        for (int i = 0; i < want; i++) {
            if (backend instanceof ParticleBackend.TextDisplay && share < 1) {
                boolean drawn = thinning >= 1;
                thinning += share - (drawn ? 1 : 0);
                if (!drawn) continue;
            }
            if (drawer.overBudget()) {
                droppedSpawns += want - i;
                return;
            }
            spawnOne(share, out);
        }
    }

    private void spawnOne(double share, List<SendablePacket> out) {
        SimParticle p = new SimParticle(ctx.scopeSize());
        p.size = Math.sqrt(1 / share);
        for (int slot = PARTICLE_RANDOM_1; slot <= PARTICLE_RANDOM_4; slot++) p.set(slot, ctx.random().nextDouble());
        p.set(PARTICLE_AGE, 0);
        p.set(PARTICLE_BOUNCES, 0);
        p.fx = frame.x;
        p.fy = frame.y;
        p.fz = frame.z;
        p.fyaw = frame.yaw;
        ctx.enterParticle(p.vars, p.set);
        try {
            effect.particleCreation().evaluate(ctx);

            MolangExpression maxLife = effect.particleMaxLifetime();
            double life = maxLife == null ? MAX_PARTICLE_LIFETIME : maxLife.evaluate(ctx);
            if (!Double.isFinite(life)) life = MAX_PARTICLE_LIFETIME;
            p.lifetime = Math.clamp(life, DT, MAX_PARTICLE_LIFETIME);
            p.set(PARTICLE_LIFETIME, p.lifetime);
            p.backend = altBackend != null && effect.altWhen().evaluate(ctx) != 0 ? altBackend : backend;

            startMotion(p);
            particles.add(p);
            spawned++;

            events.fire(effect.particleEvents().creationEvents(), p);
            events.fireTimeline(-1, 0, p);
            drawer.draw(p, out);
        } finally {
            ctx.exitParticle();
        }
    }

    private void startMotion(SimParticle p) {
        ParticleMotion motion = effect.motion();
        double[] pos = tmpA, v = tmpB;
        effect.shape().sample(ctx, entityHalf, pos, v);
        p.dirX = v[0];
        p.dirY = v[1];
        p.dirZ = v[2];
        if (motion.initialVelocity() != null) {
            motion.initialVelocity().evaluate(ctx, v);
        } else {
            double speed = motion.initialSpeed().evaluate(ctx);
            for (int i = 0; i < 3; i++) v[i] *= speed;
        }
        p.vx = v[0];
        p.vy = v[1];
        p.vz = v[2];

        LocalSpace space = effect.localSpace();
        if (space.velocity() && !space.position() && frame.scale > 0 && frame.length > 0) {
            // The emitter's own movement, from blocks a tick in the world to local blocks a second.
            double perSecond = DT * frame.scale;
            v[0] = frame.vx / perSecond;
            v[1] = frame.vy / perSecond;
            v[2] = frame.vz / perSecond;
            EmitterFrame.rotate(v, -frame.yawOf(p));
            frame.unstretch(p, v);
            p.vx += v[0];
            p.vy += v[1];
            p.vz += v[2];
        }
        if (motion.relativePosition() != null) motion.relativePosition().evaluate(ctx, pos);
        p.lx = pos[0];
        p.ly = pos[1];
        p.lz = pos[2];
        p.rot = motion.initialRotation().evaluate(ctx);
        p.rotRate = motion.initialRotationRate().evaluate(ctx);
        if (motion.parametricRotation() != null) p.rot = motion.parametricRotation().evaluate(ctx);
        p.updateSpeed();
    }

    private void updateParticles(List<SendablePacket> out) {
        for (int i = 0; i < particles.size(); i++) {
            SimParticle p = particles.get(i);
            ctx.enterParticle(p.vars, p.set);
            try {
                if (update(p)) {
                    if (p.nextDraw != SimParticle.NEVER && --p.nextDraw <= 0) drawer.draw(p, out);
                    continue;
                }
                events.fire(effect.particleEvents().expirationEvents(), p);
                if (p.track != null) pendingDestroyIds.add(p.track.id);
                SimParticle last = particles.removeLast();
                if (last != p) particles.set(i, last);
                i--;
            } finally {
                ctx.exitParticle();
            }
        }
    }

    /** @return false if the particle has expired */
    private boolean update(SimParticle p) {
        double prevAge = p.age;
        p.age += DT;
        p.set(PARTICLE_AGE, p.age);
        effect.particleUpdate().evaluate(ctx);
        if (p.age >= p.lifetime - 1e-9) return false;
        if (effect.particleExpiration() != null && effect.particleExpiration().evaluate(ctx) != 0) return false;
        // Trails and displays aim ahead: they integrate the motion when they draw a step.
        boolean aimsAhead = p.backend instanceof ParticleBackend.Trail || p.backend instanceof ParticleBackend.TextDisplay;
        if (!aimsAhead && simulator.advance(p, p.age)) return false;
        if (simulator.expiresInBlock(p)) return false;
        events.fireTimeline(prevAge, p.age, p);
        return true;
    }
}
