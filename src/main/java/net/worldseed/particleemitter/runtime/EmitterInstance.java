package net.worldseed.particleemitter.runtime;

import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Metadata;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.worldseed.particleemitter.effect.EmitterLifetime;
import net.worldseed.particleemitter.effect.EmitterRate;
import net.worldseed.particleemitter.effect.LocalSpace;
import net.worldseed.particleemitter.effect.ParticleBillboard;
import net.worldseed.particleemitter.effect.ParticleCollision;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleEvent;
import net.worldseed.particleemitter.effect.ParticleKillPlane;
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
import java.util.NavigableMap;
import java.util.Set;
import java.util.UUID;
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
    private static final int NEVER = Integer.MAX_VALUE;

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
    private final @Nullable ParticleFontAtlas fontAtlas;
    private final @Nullable ParticleFontAtlas.SpriteEntry spriteEntry;
    private final RenderSettings settings;
    private final LocalSpace localSpace;
    private final ParticleMotion motion;
    private final @Nullable ParticleCollision collision;
    private final ParticleBillboard billboard;
    private final @Nullable ParticleKillPlane killPlane;
    private final Set<String> expireInBlocks;
    private final Set<String> expireNotInBlocks;
    private final double scale;
    private final double @Nullable [] colorOverride;
    private final boolean force;
    private final double[] entityHalf = {0.3, 0.9, 0.3};
    private final int yawSlot;
    private final int pitchSlot;

    private CollisionWorld collisionWorld = CollisionWorld.EMPTY;
    private EventSink eventSink = EventSink.NO_OP;

    private final List<SimParticle> particles = new ArrayList<>();
    private final List<Integer> pendingDestroyIds = new ArrayList<>();

    // emitter frame (world)
    private double ox, oy, oz, yaw, pitch;
    private double evx, evy, evz;
    private double travelDistance;
    private final double[] loopingTravelNext;
    private boolean framed;

    // lifetime
    private double age;
    private double prevAge;
    private int ageTicks;
    private boolean started, active, emittingDone, sleeping, finished, expirationFired;
    private double steadyAccumulator;
    private int manualQueued;

    // stats
    private int packetsThisTick;
    private long totalPackets;
    private long droppedSpawns;
    private long spawned;

    // scratch
    private final double[] tmpA = new double[3], tmpB = new double[3], tmpC = new double[3], rgba = new double[4];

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
        this.fontAtlas = fontAtlas;
        this.spriteEntry = fontAtlas == null ? null : fontAtlas.resolve(effect);
        ParticleBackend rawBackend = backend != null ? backend : ParticleBackend.of(effect.render().particle());
        this.backend = resolveBackend(rawBackend, spriteEntry);
        ParticleBackend rawAlt = effect.render().altParticle() != null && effect.altWhen() != null
                ? ParticleBackend.of(effect.render().altParticle()) : null;
        this.altBackend = rawAlt == null ? null : resolveBackend(rawAlt, spriteEntry);
        this.settings = settings;
        this.localSpace = effect.localSpace();
        this.motion = effect.motion();
        this.collision = effect.collision();
        this.billboard = effect.billboard();
        this.killPlane = effect.killPlane();
        this.expireInBlocks = effect.expireIfInBlocks();
        this.expireNotInBlocks = effect.expireIfNotInBlocks();
        this.scale = scale;
        this.colorOverride = colorOverride;
        this.force = force;
        this.yawSlot = effect.variables().find("yaw");
        this.pitchSlot = effect.variables().find("pitch");
        variables.forEach(ctx::setVariable);
        if (colorOverride != null) {
            ctx.setVariable("color_r", colorOverride[0]);
            ctx.setVariable("color_g", colorOverride[1]);
            ctx.setVariable("color_b", colorOverride[2]);
            ctx.setVariable("color_a", colorOverride.length >= 4 ? colorOverride[3] : 1.0);
        }
        var loopEvents = effect.emitterEvents().loopingTravelDistanceEvents();
        this.loopingTravelNext = new double[loopEvents.size()];
        for (int i = 0; i < loopEvents.size(); i++) {
            this.loopingTravelNext[i] = loopEvents.get(i).distance();
        }
    }

    public EmitterInstance(ParticleEffect effect) {
        this(effect, Map.of(), 1, null, null, null, effect.render(), true, new java.util.SplittableRandom());
    }

    private static ParticleBackend resolveBackend(ParticleBackend raw, @Nullable ParticleFontAtlas.SpriteEntry sprite) {
        if (raw instanceof ParticleBackend.Auto) {
            return sprite != null ? ParticleBackend.TextDisplay.DEFAULT : new ParticleBackend.Trail();
        }
        return raw;
    }

    // ------------------------------------------------------------------ configuration & control

    public void setCollisionWorld(CollisionWorld world) {
        this.collisionWorld = world == null ? CollisionWorld.EMPTY : world;
    }

    public void setEventSink(EventSink sink) {
        this.eventSink = sink == null ? EventSink.NO_OP : sink;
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
        setFrame(x, y, z, yawDegrees, pitch);
    }

    public void setFrame(double x, double y, double z, double yawDegrees, double pitchDegrees) {
        if (framed) {
            evx = x - ox;
            evy = y - oy;
            evz = z - oz;
            double dist = Math.sqrt(evx * evx + evy * evy + evz * evz);
            if (dist > 0 && Double.isFinite(dist)) {
                double prevDist = travelDistance;
                travelDistance += dist;
                fireTravelEvents(prevDist, travelDistance);
            }
        }
        ox = x;
        oy = y;
        oz = z;
        yaw = yawDegrees;
        pitch = pitchDegrees;
        framed = true;
        if (yawSlot >= 0) ctx.setEmitter(yawSlot, yawDegrees);
        if (pitchSlot >= 0) ctx.setEmitter(pitchSlot, pitchDegrees);
    }

    /** Bounding box used by {@code emitter_shape_entity_aabb}. */
    public void setEntityExtents(double width, double height, double depth) {
        entityHalf[0] = width / 2;
        entityHalf[1] = height / 2;
        entityHalf[2] = depth / 2;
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
            if (p.displayId >= 0) pendingDestroyIds.add(p.displayId);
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
            if (p.displayId >= 0) return true;
        }
        return false;
    }

    public long totalPackets() {
        return totalPackets;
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
        return ox;
    }

    public double originY() {
        return oy;
    }

    public double originZ() {
        return oz;
    }

    public double yaw() {
        return yaw;
    }

    // ------------------------------------------------------------------ viewer sync (TextDisplay)

    /** Appends spawn + full metadata packets for every currently alive TextDisplay particle (for a joining viewer). */
    public void writeViewerJoinPackets(List<SendablePacket> out) {
        for (SimParticle p : particles) {
            if (p.displayId < 0) continue;
            ctx.enterParticle(p.vars, p.set);
            try {
                p.set(PARTICLE_AGE, p.age);
                // Where the step under way has got to, then the rest of it. Every viewer comes
                // through here on an effect's first tick, so this is also the normal spawn.
                int left = Math.max(0, p.stepTicks - (int) Math.round((p.age - p.stepAge) / DT));
                double done = p.stepTicks == 0 ? 1 : 1 - (double) left / p.stepTicks;
                out.add(TextDisplayRenderer.spawnPacket(p.displayId, p.displayUuid,
                        p.fromX + (p.lastX - p.fromX) * done, p.fromY + (p.lastY - p.fromY) * done, p.fromZ + (p.lastZ - p.fromZ) * done));
                // Exactly what the other viewers hold: later steps send only what changes from it.
                out.add(TextDisplayRenderer.fullMetaPacket(p.displayId, buildVisual(p), p.appearance, p.stepTicks));
                if (left > 0) out.add(TextDisplayRenderer.movePacket(p.displayId, p.lastX, p.lastY, p.lastZ));
            } finally {
                ctx.exitParticle();
            }
        }
    }

    /** Appends a single DestroyEntitiesPacket for all currently alive TextDisplay particles (for a departing viewer). */
    public void writeViewerLeavePackets(List<SendablePacket> out) {
        List<Integer> ids = new ArrayList<>();
        for (SimParticle p : particles) {
            if (p.displayId >= 0) ids.add(p.displayId);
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
        packetsThisTick = 0;
        if (!started) start();

        ctx.setEmitter(EMITTER_AGE, age);
        ctx.setEmitter(PARTICLE_COUNT, particles.size());
        eval(effect.emitterUpdate());
        fireTimeline(effect.emitterEvents().timeline(), prevAge, age, false, ox, oy, oz, 0, 0, 0);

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
        if (yawSlot >= 0 && framed) ctx.setEmitter(yawSlot, yaw);
        if (pitchSlot >= 0 && framed) ctx.setEmitter(pitchSlot, pitch);
        eval(effect.emitterCreation());
        fireEventNames(effect.emitterEvents().creationEvents(), false, ox, oy, oz, 0, 0, 0);
    }

    private void rollEmitterRandoms() {
        RandomGenerator r = ctx.random();
        ctx.setEmitter(EMITTER_RANDOM_1, r.nextDouble());
        ctx.setEmitter(EMITTER_RANDOM_2, r.nextDouble());
        ctx.setEmitter(EMITTER_RANDOM_3, r.nextDouble());
        ctx.setEmitter(EMITTER_RANDOM_4, r.nextDouble());
    }

    private void fireEmitterExpiration() {
        if (expirationFired) return;
        expirationFired = true;
        fireEventNames(effect.emitterEvents().expirationEvents(), false, ox, oy, oz, 0, 0, 0);
    }

    /** @return true on the first tick of an active period (instant rates fire then). */
    private boolean updateLifetime() {
        if (emittingDone) return false;
        boolean first = !active && !sleeping && age == 0;
        switch (effect.lifetime()) {
            case EmitterLifetime.Once once -> {
                double activeTime = once.activeTime().evaluate(ctx);
                ctx.setEmitter(EMITTER_LIFETIME, activeTime);
                if (first) {
                    active = true;
                    return true;
                }
                if (age >= activeTime - 1e-9) stopEmitting();
                return false;
            }
            case EmitterLifetime.Looping loop -> {
                double activeTime = Math.max(DT, loop.activeTime().evaluate(ctx));
                ctx.setEmitter(EMITTER_LIFETIME, activeTime);
                if (first) {
                    active = true;
                    return true;
                }
                if (sleeping) {
                    if (age >= loop.sleepTime().evaluate(ctx) - 1e-9) return restartLoop();
                    return false;
                }
                if (age >= activeTime - 1e-9) {
                    if (loop.sleepTime().evaluate(ctx) > 0) {
                        sleeping = true;
                        active = false;
                        resetAge();
                        return false;
                    }
                    return restartLoop();
                }
                return false;
            }
            case EmitterLifetime.Expression expr -> {
                if (expr.expiration().evaluate(ctx) != 0) {
                    stopEmitting();
                    return false;
                }
                boolean wasActive = active;
                active = expr.activation().evaluate(ctx) != 0;
                return active && !wasActive;
            }
        }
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
            int room = Math.max(0, max - particles.size() - want);
            int add = Math.min(manualQueued, room);
            want += add;
            manualQueued = 0;
        }
        want = Math.min(want, settings.maxAlive() - particles.size());
        for (int i = 0; i < want; i++) {
            if (packetsThisTick >= settings.maxPacketsPerTick()) {
                droppedSpawns += want - i;
                return;
            }
            spawnOne(out);
        }
    }

    private void spawnOne(List<SendablePacket> out) {
        SimParticle p = new SimParticle(ctx.scopeSize());
        RandomGenerator r = ctx.random();
        p.set(PARTICLE_RANDOM_1, r.nextDouble());
        p.set(PARTICLE_RANDOM_2, r.nextDouble());
        p.set(PARTICLE_RANDOM_3, r.nextDouble());
        p.set(PARTICLE_RANDOM_4, r.nextDouble());
        p.set(PARTICLE_AGE, 0);
        p.set(PARTICLE_BOUNCES, 0);
        ctx.enterParticle(p.vars, p.set);
        try {
            eval(effect.particleCreation());

            MolangExpression maxLife = effect.particleMaxLifetime();
            double life = maxLife == null ? MAX_PARTICLE_LIFETIME : maxLife.evaluate(ctx);
            if (!Double.isFinite(life)) life = MAX_PARTICLE_LIFETIME;
            p.lifetime = Math.max(DT, Math.min(MAX_PARTICLE_LIFETIME, life));
            p.set(PARTICLE_LIFETIME, p.lifetime);
            p.backend = altBackend != null && effect.altWhen().evaluate(ctx) != 0 ? altBackend : backend;

            effect.shape().sample(ctx, entityHalf, tmpA, tmpB);
            p.lx = tmpA[0];
            p.ly = tmpA[1];
            p.lz = tmpA[2];
            p.dirX = tmpB[0];
            p.dirY = tmpB[1];
            p.dirZ = tmpB[2];

            if (motion.initialVelocity() != null) {
                motion.initialVelocity().evaluate(ctx, tmpC);
                p.vx = tmpC[0];
                p.vy = tmpC[1];
                p.vz = tmpC[2];
            } else {
                double speed = motion.initialSpeed().evaluate(ctx);
                p.vx = tmpB[0] * speed;
                p.vy = tmpB[1] * speed;
                p.vz = tmpB[2] * speed;
            }
            if (localSpace.velocity() && !localSpace.position() && scale > 0) {
                // Add emitter velocity (world blocks/sec -> local blocks/sec)
                double wvx = evx / (DT * scale), wvy = evy / (DT * scale), wvz = evz / (DT * scale);
                if (localSpace.rotation() && yaw != 0) {
                    double rad = Math.toRadians(-yaw), c = Math.cos(rad), s = Math.sin(rad);
                    double rx = wvx * c - wvz * s;
                    wvz = wvx * s + wvz * c;
                    wvx = rx;
                }
                p.vx += wvx;
                p.vy += wvy;
                p.vz += wvz;
            }
            if (motion.relativePosition() != null) {
                motion.relativePosition().evaluate(ctx, tmpA);
                p.lx = tmpA[0];
                p.ly = tmpA[1];
                p.lz = tmpA[2];
            }
            p.rot = motion.initialRotation().evaluate(ctx);
            p.rotRate = motion.initialRotationRate().evaluate(ctx);
            if (motion.parametricRotation() != null) p.rot = motion.parametricRotation().evaluate(ctx);
            p.set(PARTICLE_SPEED, Math.sqrt(p.vx * p.vx + p.vy * p.vy + p.vz * p.vz));

            p.fx = ox;
            p.fy = oy;
            p.fz = oz;
            p.fyaw = yaw;
            p.prevAge = -1;
            particles.add(p);
            spawned++;

            toWorld(p, 0, tmpA);
            fireEventNames(effect.particleEvents().creationEvents(), true, tmpA[0], tmpA[1], tmpA[2], p.vx, p.vy, p.vz);
            fireTimeline(effect.particleEvents().timeline(), -1, 0, true, tmpA[0], tmpA[1], tmpA[2], p.vx, p.vy, p.vz);

            draw(p, out);
        } finally {
            ctx.exitParticle();
        }
    }

    private void updateParticles(List<SendablePacket> out) {
        MolangExpression expiration = effect.particleExpiration();
        for (int i = 0; i < particles.size(); i++) {
            SimParticle p = particles.get(i);
            p.prevAge = p.age;
            p.age += DT;
            ctx.enterParticle(p.vars, p.set);
            try {
                p.set(PARTICLE_AGE, p.age);
                eval(effect.particleUpdate());

                boolean expired = p.age >= p.lifetime - 1e-9 || (expiration != null && expiration.evaluate(ctx) != 0);
                // These two aim ahead: they integrate the motion when they draw a step.
                if (!expired && !(p.backend instanceof ParticleBackend.Trail) && !(p.backend instanceof ParticleBackend.TextDisplay)) {
                    expired = advanceMotion(p, p.age);
                }

                // Block-based expiration checks
                if (!expired && (!expireInBlocks.isEmpty() || !expireNotInBlocks.isEmpty())) {
                    toWorld(p, 0, tmpA);
                    String blockId = collisionWorld.blockId(
                            (int) Math.floor(tmpA[0]), (int) Math.floor(tmpA[1]), (int) Math.floor(tmpA[2]));
                    if (blockId != null) {
                        if (!expireInBlocks.isEmpty() && expireInBlocks.contains(blockId)) expired = true;
                        if (!expireNotInBlocks.isEmpty() && !expireNotInBlocks.contains(blockId)) expired = true;
                    }
                }

                if (!expired) {
                    toWorld(p, 0, tmpA);
                    fireTimeline(effect.particleEvents().timeline(), p.prevAge, p.age, true, tmpA[0], tmpA[1], tmpA[2], p.vx, p.vy, p.vz);
                }

                if (expired) {
                    expireParticle(i, p);
                    i--;
                    continue;
                }
                if (p.nextDraw != NEVER && --p.nextDraw <= 0) draw(p, out);
            } finally {
                ctx.exitParticle();
            }
        }
    }

    private void expireParticle(int index, SimParticle p) {
        if (!effect.particleEvents().expirationEvents().isEmpty()) {
            toWorld(p, 0, tmpA);
            fireEventNames(effect.particleEvents().expirationEvents(), true, tmpA[0], tmpA[1], tmpA[2], p.vx, p.vy, p.vz);
        }
        if (p.displayId >= 0) pendingDestroyIds.add(p.displayId);
        int last = particles.size() - 1;
        particles.set(index, particles.get(last));
        particles.remove(last);
    }

    // ------------------------------------------------------------------ motion & collision

    /**
     * Integrates the particle's local position and spin up to {@code targetAge} (particle scope must be active).
     *
     * @return true if the particle expired during motion (kill plane or expire_on_contact collision)
     */
    private boolean advanceMotion(SimParticle p, double targetAge) {
        if (targetAge <= p.simAge + 1e-9) return false;
        if (motion.relativePosition() != null) {
            double prevLx = p.lx, prevLy = p.ly, prevLz = p.lz;
            p.set(PARTICLE_AGE, targetAge);
            motion.relativePosition().evaluate(ctx, tmpC);
            updateRotationStep(p, targetAge - p.simAge);
            p.set(PARTICLE_AGE, p.age);
            p.lx = tmpC[0];
            p.ly = tmpC[1];
            p.lz = tmpC[2];
            p.simAge = targetAge;
            return killPlane != null && killPlane.crossed(prevLx * scale, prevLy * scale, prevLz * scale,
                    p.lx * scale, p.ly * scale, p.lz * scale);
        }

        boolean hasCollision = collision != null && collision.enabled().evaluate(ctx) != 0;
        if (!motion.dynamic() && !motion.dynamicRotation() && !hasCollision && killPlane == null) {
            double dt = targetAge - p.simAge;
            p.lx += p.vx * dt;
            p.ly += p.vy * dt;
            p.lz += p.vz * dt;
            updateRotationStep(p, dt);
            p.simAge = targetAge;
            return false;
        }

        boolean expired = false;
        while (p.simAge + 1e-9 < targetAge) {
            double stepAge = p.simAge + DT;
            p.set(PARTICLE_AGE, stepAge);

            double prevLx = p.lx, prevLy = p.ly, prevLz = p.lz;
            if (motion.dynamic()) {
                motion.acceleration().evaluate(ctx, tmpC);
                double drag = motion.drag().evaluate(ctx);
                double ax = tmpC[0] - drag * p.vx, ay = tmpC[1] - drag * p.vy, az = tmpC[2] - drag * p.vz;
                p.vx += ax * DT;
                p.vy += ay * DT;
                p.vz += az * DT;
            }
            updateRotationStep(p, DT);

            double nextLx = p.lx + p.vx * DT;
            double nextLy = p.ly + p.vy * DT;
            double nextLz = p.lz + p.vz * DT;

            if (hasCollision) {
                expired = resolveCollisionStep(p, prevLx, prevLy, prevLz, nextLx, nextLy, nextLz);
            } else {
                p.lx = nextLx;
                p.ly = nextLy;
                p.lz = nextLz;
            }

            p.set(PARTICLE_SPEED, Math.sqrt(p.vx * p.vx + p.vy * p.vy + p.vz * p.vz));
            p.simAge = stepAge;

            if (!expired && killPlane != null
                    && killPlane.crossed(prevLx * scale, prevLy * scale, prevLz * scale, p.lx * scale, p.ly * scale, p.lz * scale)) {
                expired = true;
            }
            if (expired) break;
        }
        p.set(PARTICLE_AGE, p.age);
        return expired;
    }

    private void updateRotationStep(SimParticle p, double dt) {
        if (motion.parametricRotation() != null) {
            p.rot = motion.parametricRotation().evaluate(ctx);
            return;
        }
        if (motion.dynamicRotation()) {
            double rAccel = motion.rotationAcceleration().evaluate(ctx) - motion.rotationDrag().evaluate(ctx) * p.rotRate;
            p.rotRate += rAccel * dt;
        }
        p.rot += p.rotRate * dt;
    }

    private boolean resolveCollisionStep(SimParticle p, double px, double py, double pz, double nx, double ny, double nz) {
        double radius = collision.radius();
        double restitution = collision.restitution();
        double colDrag = collision.collisionDrag();
        boolean hit = false;
        double impactSpeed = 0;

        // X axis
        double candX = nx;
        if (collidesAt(p, candX, py, pz, radius)) {
            hit = true;
            impactSpeed = Math.max(impactSpeed, Math.abs(p.vx));
            p.vx = -p.vx * restitution;
            candX = px;
            if (colDrag > 0) {
                double f = Math.max(0, 1.0 - colDrag * DT);
                p.vy *= f;
                p.vz *= f;
            }
        }
        // Y axis
        double candY = ny;
        if (collidesAt(p, candX, candY, pz, radius)) {
            hit = true;
            impactSpeed = Math.max(impactSpeed, Math.abs(p.vy));
            p.vy = -p.vy * restitution;
            candY = py;
            if (colDrag > 0) {
                double f = Math.max(0, 1.0 - colDrag * DT);
                p.vx *= f;
                p.vz *= f;
            }
        }
        // Z axis
        double candZ = nz;
        if (collidesAt(p, candX, candY, candZ, radius)) {
            hit = true;
            impactSpeed = Math.max(impactSpeed, Math.abs(p.vz));
            p.vz = -p.vz * restitution;
            candZ = pz;
            if (colDrag > 0) {
                double f = Math.max(0, 1.0 - colDrag * DT);
                p.vx *= f;
                p.vy *= f;
            }
        }

        p.lx = candX;
        p.ly = candY;
        p.lz = candZ;

        if (hit) {
            p.bounces++;
            p.set(PARTICLE_BOUNCES, p.bounces);
            if (!collision.events().isEmpty()) {
                toWorld(p, 0, tmpA);
                for (ParticleCollision.CollisionEvent ev : collision.events()) {
                    if (impactSpeed >= ev.minSpeed()) {
                        fireEventName(ev.eventName(), true, tmpA[0], tmpA[1], tmpA[2], p.vx, p.vy, p.vz);
                    }
                }
            }
            return collision.expireOnContact();
        }
        return false;
    }

    private boolean collidesAt(SimParticle p, double lx, double ly, double lz, double r) {
        double savedX = p.lx, savedY = p.ly, savedZ = p.lz;
        p.lx = lx;
        p.ly = ly;
        p.lz = lz;
        toWorld(p, 0, tmpA);
        p.lx = savedX;
        p.ly = savedY;
        p.lz = savedZ;
        double wx = tmpA[0], wy = tmpA[1], wz = tmpA[2];
        int minX = (int) Math.floor(wx - r), maxX = (int) Math.floor(wx + r);
        int minY = (int) Math.floor(wy - r), maxY = (int) Math.floor(wy + r);
        int minZ = (int) Math.floor(wz - r), maxZ = (int) Math.floor(wz + r);
        for (int bx = minX; bx <= maxX; bx++) {
            for (int by = minY; by <= maxY; by++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    if (collisionWorld.isSolid(bx, by, bz)) return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ events

    private void fireTravelEvents(double prevDist, double curDist) {
        var travel = effect.emitterEvents().travelDistanceEvents();
        if (!travel.isEmpty()) {
            for (var e : travel.subMap(prevDist, false, curDist, true).entrySet()) {
                fireEventNames(e.getValue(), false, ox, oy, oz, 0, 0, 0);
            }
        }
        var looping = effect.emitterEvents().loopingTravelDistanceEvents();
        for (int i = 0; i < looping.size(); i++) {
            var le = looping.get(i);
            int guard = 0;
            while (curDist >= loopingTravelNext[i] - 1e-9 && guard++ < 64) {
                loopingTravelNext[i] += le.distance();
                fireEventNames(le.events(), false, ox, oy, oz, 0, 0, 0);
            }
        }
    }

    private void fireTimeline(NavigableMap<Double, List<String>> timeline, double prev, double cur,
                              boolean inParticle, double wx, double wy, double wz, double vx, double vy, double vz) {
        if (timeline.isEmpty()) return;
        for (var e : timeline.subMap(prev, false, cur + 1e-9, true).entrySet()) {
            fireEventNames(e.getValue(), inParticle, wx, wy, wz, vx, vy, vz);
        }
    }

    private void fireEventNames(List<String> names, boolean inParticle,
                                double wx, double wy, double wz, double vx, double vy, double vz) {
        for (String name : names) fireEventName(name, inParticle, wx, wy, wz, vx, vy, vz);
    }

    private void fireEventName(String name, boolean inParticle,
                               double wx, double wy, double wz, double vx, double vy, double vz) {
        ParticleEvent.Action action = effect.events().get(name);
        if (action != null) executeAction(action, inParticle, wx, wy, wz, vx, vy, vz);
    }

    private void executeAction(ParticleEvent.Action action, boolean inParticle,
                               double wx, double wy, double wz, double vx, double vy, double vz) {
        switch (action) {
            case ParticleEvent.Action.RunExpression expr -> expr.expression().evaluate(ctx);
            case ParticleEvent.Action.PlaySound sound -> eventSink.onPlaySound(sound.soundEvent(), wx, wy, wz);
            case ParticleEvent.Action.SpawnParticle spawn ->
                    eventSink.onSpawnParticle(spawn.effect(), spawn.type(), wx, wy, wz, vx, vy, vz, yaw, spawn.preEffectExpression(), ctx);
            case ParticleEvent.Action.Sequence seq -> {
                for (ParticleEvent.Action child : seq.actions()) {
                    executeAction(child, inParticle, wx, wy, wz, vx, vy, vz);
                }
            }
            case ParticleEvent.Action.Randomize rand -> {
                double total = 0;
                for (var o : rand.options()) total += o.weight();
                if (total <= 0) return;
                double pick = ctx.random().nextDouble() * total;
                double acc = 0;
                for (var o : rand.options()) {
                    acc += o.weight();
                    if (pick <= acc) {
                        executeAction(o.action(), inParticle, wx, wy, wz, vx, vy, vz);
                        return;
                    }
                }
                if (!rand.options().isEmpty()) {
                    executeAction(rand.options().getLast().action(), inParticle, wx, wy, wz, vx, vy, vz);
                }
            }
        }
    }

    // ------------------------------------------------------------------ coordinate transforms

    private boolean canRest() {
        return !localSpace.position() && motion.relativePosition() == null && collision == null;
    }

    private boolean moves(SimParticle p) {
        return p.vx != 0 || p.vy != 0 || p.vz != 0 || motion.dynamic() || motion.relativePosition() != null
                || (localSpace.position() && (evx != 0 || evy != 0 || evz != 0));
    }

    /** Local -> world using the emitter frame {@code ticksAhead} ticks in the future. */
    private void toWorld(SimParticle p, int ticksAhead, double[] out) {
        double fx, fy, fz, fyaw;
        if (localSpace.position()) {
            fx = ox + evx * ticksAhead;
            fy = oy + evy * ticksAhead;
            fz = oz + evz * ticksAhead;
            fyaw = yaw;
        } else {
            fx = p.fx;
            fy = p.fy;
            fz = p.fz;
            fyaw = p.fyaw;
        }
        double x = p.lx * scale, y = p.ly * scale, z = p.lz * scale;
        if (localSpace.rotation() && fyaw != 0) {
            double rad = Math.toRadians(fyaw), c = Math.cos(rad), s = Math.sin(rad);
            double rx = x * c - z * s;
            z = x * s + z * c;
            x = rx;
        }
        out[0] = fx + x;
        out[1] = fy + y;
        out[2] = fz + z;
    }

    private void velocityToWorld(SimParticle p, double[] out) {
        double x = p.vx * scale * DT, y = p.vy * scale * DT, z = p.vz * scale * DT;
        double fyaw = localSpace.position() ? yaw : p.fyaw;
        if (localSpace.rotation() && fyaw != 0) {
            double rad = Math.toRadians(fyaw), c = Math.cos(rad), s = Math.sin(rad);
            double rx = x * c - z * s;
            z = x * s + z * c;
            x = rx;
        }
        out[0] = x;
        out[1] = y;
        out[2] = z;
    }

    // ------------------------------------------------------------------ drawing

    private int remainingTicks(SimParticle p) {
        return (int) Math.ceil((p.lifetime - p.age) / DT - 1e-6);
    }

    private void draw(SimParticle p, List<SendablePacket> out) {
        if (packetsThisTick >= settings.maxPacketsPerTick()) {
            p.nextDraw = 1; // over budget: try again next tick
            return;
        }
        int remaining = remainingTicks(p);
        if (remaining <= 0) {
            p.nextDraw = NEVER;
            return;
        }
        switch (p.backend) {
            case ParticleBackend.Trail ignored -> drawTrail(p, remaining, out);
            case ParticleBackend.Dust dust -> drawDust(p, remaining, dust.transition(), out);
            case ParticleBackend.OneShot oneShot -> drawOneShot(p, oneShot, out);
            case ParticleBackend.TextDisplay td -> drawTextDisplay(p, remaining, td, out);
            case ParticleBackend.Auto ignored -> drawTrail(p, remaining, out);
        }
    }

    private void drawTrail(SimParticle p, int remaining, List<SendablePacket> out) {
        double[] start = new double[3], end = tmpB; // not tmpA: advancing a particle that collides uses it
        if (p.hasLast && !localSpace.position()) {
            start[0] = p.lastX;
            start[1] = p.lastY;
            start[2] = p.lastZ;
        } else {
            toWorld(p, 0, start);
        }
        int k = Math.min(collision != null ? 1 : settings.segmentTicks(), remaining);
        boolean expiredDuringStep = advanceMotion(p, p.age + k * DT);
        toWorld(p, k, end);
        double dx = end[0] - start[0], dy = end[1] - start[1], dz = end[2] - start[2];
        if (dx * dx + dy * dy + dz * dz < 1e-8) {
            if (canRest()) k = Math.min(Math.max(k, settings.refreshTicks()), remaining);
            end[0] = start[0];
            end[1] = start[1];
            end[2] = start[2];
        }
        if (!finite(start) || !finite(end)) {
            p.nextDraw = k;
            return;
        }
        colour(p);
        emitPacket(out, ParticleBackend.trail(force, start[0], start[1], start[2], new Vec(end[0], end[1], end[2]),
                ParticleBackend.color(rgba[0], rgba[1], rgba[2]), k + 1));
        p.lastX = end[0];
        p.lastY = end[1];
        p.lastZ = end[2];
        p.hasLast = true;
        p.nextDraw = expiredDuringStep ? NEVER : k;
        if (expiredDuringStep) p.lifetime = p.age;
    }

    private void drawDust(SimParticle p, int remaining, boolean transition, List<SendablePacket> out) {
        double[] pos = tmpA;
        toWorld(p, 0, pos);
        boolean moving = moves(p);
        p.nextDraw = moving ? settings.segmentTicks() : (remaining > settings.refreshTicks() ? settings.refreshTicks() : NEVER);
        if (!finite(pos)) return;
        colour(p);
        float dustScale = (float) (effect.size().evaluate(ctx) * 10);
        if (transition) {
            double r = rgba[0], g = rgba[1], b = rgba[2];
            p.set(PARTICLE_AGE, p.lifetime);
            colour(p);
            p.set(PARTICLE_AGE, p.age);
            emitPacket(out, ParticleBackend.dustTransition(force, pos[0], pos[1], pos[2],
                    ParticleBackend.color(r, g, b), ParticleBackend.color(rgba[0], rgba[1], rgba[2]), dustScale));
        } else {
            emitPacket(out, ParticleBackend.dust(force, pos[0], pos[1], pos[2], ParticleBackend.color(rgba[0], rgba[1], rgba[2]), dustScale));
        }
    }

    private void drawOneShot(SimParticle p, ParticleBackend.OneShot backend, List<SendablePacket> out) {
        p.nextDraw = NEVER;
        double[] pos = tmpA, vel = tmpB;
        toWorld(p, 0, pos);
        velocityToWorld(p, vel);
        if (!finite(pos) || !finite(vel)) return;
        colour(p);
        emitPacket(out, ParticleBackend.oneShot(backend.particle(), force, pos[0], pos[1], pos[2],
                vel[0], vel[1], vel[2], rgba[0], rgba[1], rgba[2]));
    }

    private void drawTextDisplay(SimParticle p, int remaining, ParticleBackend.TextDisplay td, List<SendablePacket> out) {
        if (spriteEntry == null && !td.solidQuadFallback()) {
            drawTrail(p, remaining, out);
            return;
        }
        boolean spawning = p.displayId < 0;
        if (spawning) {
            toWorld(p, 0, tmpA);
            if (!finite(tmpA)) {
                p.nextDraw = 1;
                return;
            }
            p.lastX = tmpA[0];
            p.lastY = tmpA[1];
            p.lastZ = tmpA[2];
            p.hasLast = true;
        }
        // Aim at where the particle will be when the step ends, so the client's picture runs with
        // the simulation instead of one step behind it.
        boolean flipbook = billboard.uv() != null && billboard.uv().isFlipbook();
        int step = Math.min(collision != null || flipbook || localSpace.position() ? 1 : settings.segmentTicks(), remaining);
        TextDisplayRenderer.ParticleVisual now = spawning ? buildVisual(p) : null;
        boolean expiredDuringStep = advanceMotion(p, p.age + step * DT);
        toWorld(p, step, tmpA);
        if (!finite(tmpA)) {
            p.nextDraw = 1;
            return;
        }
        double dx = tmpA[0] - p.lastX, dy = tmpA[1] - p.lastY, dz = tmpA[2] - p.lastZ;
        boolean moved = dx * dx + dy * dy + dz * dz > 1e-8;
        p.fromX = p.lastX;
        p.fromY = p.lastY;
        p.fromZ = p.lastZ;
        if (moved) {
            p.lastX = tmpA[0];
            p.lastY = tmpA[1];
            p.lastZ = tmpA[2];
        }
        if (spawning) {
            p.displayId = Entity.generateId();
            p.displayUuid = UUID.randomUUID();
            emitPacket(out, TextDisplayRenderer.spawnPacket(p.displayId, p.displayUuid, p.fromX, p.fromY, p.fromZ));
            p.appearance = TextDisplayRenderer.appearance(now);
            emitPacket(out, TextDisplayRenderer.fullMetaPacket(p.displayId, now, p.appearance, step));
        } else {
            p.set(PARTICLE_AGE, p.age + step * DT);
            Map<Integer, Metadata.Entry<?>> next = TextDisplayRenderer.appearance(buildVisual(p));
            p.set(PARTICLE_AGE, p.age);
            SendablePacket update = TextDisplayRenderer.updatePacket(p.displayId, next, p.appearance, step, p.stepTicks);
            if (update != null) emitExtraPacket(out, update);
            p.appearance = next;
            packetsThisTick++; // a step is one unit of budget however many packets it takes
        }
        if (moved) emitExtraPacket(out, TextDisplayRenderer.movePacket(p.displayId, p.lastX, p.lastY, p.lastZ));
        p.stepAge = p.age;
        p.stepTicks = step;
        if (expiredDuringStep) p.lifetime = p.age + step * DT;
        p.nextDraw = expiredDuringStep || step >= remaining ? NEVER : step;
    }

    private TextDisplayRenderer.ParticleVisual buildVisual(SimParticle p) {
        colour(p);
        double halfW = Math.max(0, billboard.sizeX().evaluate(ctx)) * scale;
        double halfH = Math.max(0, billboard.sizeY().evaluate(ctx)) * scale;

        // Resolve directional basis if facing mode uses direction
        double dx = p.dirX, dy = p.dirY, dz = p.dirZ;
        if (motion.parametricDirection() != null) {
            motion.parametricDirection().evaluate(ctx, tmpC);
            dx = tmpC[0];
            dy = tmpC[1];
            dz = tmpC[2];
        } else if (billboard.direction().mode() == ParticleBillboard.DirectionMode.CUSTOM_DIRECTION
                && billboard.direction().customDirection() != null) {
            billboard.direction().customDirection().evaluate(ctx, tmpC);
            dx = tmpC[0];
            dy = tmpC[1];
            dz = tmpC[2];
        } else {
            double spd = Math.sqrt(p.vx * p.vx + p.vy * p.vy + p.vz * p.vz);
            if (spd >= billboard.direction().minSpeedThreshold()) {
                dx = p.vx / spd;
                dy = p.vy / spd;
                dz = p.vz / spd;
            }
        }
        double fyaw = localSpace.position() ? yaw : p.fyaw;
        if (localSpace.rotation() && fyaw != 0) {
            double rad = Math.toRadians(fyaw), c = Math.cos(rad), s = Math.sin(rad);
            double rx = dx * c - dz * s;
            dz = dx * s + dz * c;
            dx = rx;
        }

        ParticleFontAtlas.Glyph glyph = null;
        if (spriteEntry != null) {
            int frame = 0;
            ParticleBillboard.UvSpec uv = billboard.uv();
            if (uv != null && uv.flipbook() != null) {
                frame = uv.flipbook().frameIndex(ctx, p.age, p.lifetime);
            }
            glyph = spriteEntry.frame(frame);
        }

        return new TextDisplayRenderer.ParticleVisual(
                0, 0, 0,
                halfW, halfH,
                p.rot,
                billboard.facingMode(),
                dx, dy, dz,
                localSpace.rotation() ? fyaw : 0,
                rgba[0], rgba[1], rgba[2], rgba[3],
                fontAtlas, glyph,
                effect.lit(),
                settings.viewDistance()
        );
    }

    private void colour(SimParticle p) {
        eval(effect.particleRender());
        if (colorOverride != null && !effect.usesColorVariables()) {
            rgba[0] = colorOverride[0];
            rgba[1] = colorOverride[1];
            rgba[2] = colorOverride[2];
            rgba[3] = colorOverride.length >= 4 ? colorOverride[3] : 1.0;
        } else {
            rgba[3] = 1.0;
            effect.tint().evaluate(ctx, rgba);
        }
    }

    private void emitPacket(List<SendablePacket> out, SendablePacket packet) {
        out.add(packet);
        packetsThisTick++;
        totalPackets++;
    }

    /** A packet the budget does not count: part of a draw that has already been charged for. */
    private void emitExtraPacket(List<SendablePacket> out, SendablePacket packet) {
        out.add(packet);
        totalPackets++;
    }

    private void eval(MolangExpression e) {
        if (e != MolangExpression.ZERO) e.evaluate(ctx);
    }

    private static boolean finite(double[] v) {
        return Double.isFinite(v[0]) && Double.isFinite(v[1]) && Double.isFinite(v[2]);
    }

    /** Simulated particle state. Local position/velocity are in emitter space, before scale and yaw. */
    static final class SimParticle {
        final double[] vars;
        final boolean[] set;
        double lx, ly, lz, vx, vy, vz;
        double dirX, dirY, dirZ;
        double rot, rotRate;
        double age, prevAge, lifetime, simAge;
        double fx, fy, fz, fyaw;
        double lastX, lastY, lastZ;
        boolean hasLast;
        int bounces;
        int nextDraw;
        ParticleBackend backend;

        // TextDisplay entity tracking (-1 when not a TextDisplay particle)
        int displayId = -1;
        UUID displayUuid;
        /** The step under way: from here to last, starting at stepAge and taking stepTicks. */
        double fromX, fromY, fromZ, stepAge;
        int stepTicks;
        /** The appearance the clients hold, so a step sends only what changed. */
        Map<Integer, Metadata.Entry<?>> appearance;

        SimParticle(int scope) {
            vars = new double[scope];
            set = new boolean[scope];
        }

        void set(int slot, double v) {
            vars[slot] = v;
            set[slot] = true;
        }
    }
}
