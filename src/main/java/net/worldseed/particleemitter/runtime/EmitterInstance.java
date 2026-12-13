package net.worldseed.particleemitter.runtime;

import net.minestom.server.coordinate.Vec;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.worldseed.particleemitter.effect.EmitterLifetime;
import net.worldseed.particleemitter.effect.EmitterRate;
import net.worldseed.particleemitter.effect.LocalSpace;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleMotion;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.render.ParticleBackend;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

import static net.worldseed.particleemitter.molang.MolangVariables.*;

/**
 * One running copy of a {@link ParticleEffect}: the Snowstorm emitter/particle model simulated at
 * 20 Hz, turned into vanilla particle packets by a {@link ParticleBackend}.
 * <p>
 * This class does no networking or scheduling; {@link ParticleEffects} drives it. It is not
 * thread-safe. Call {@link #setFrame} (optional), then {@link #tick} once per game tick.
 */
public final class EmitterInstance {
    /** Seconds per tick. Clients always simulate particles at 20 Hz. */
    public static final double DT = 0.05;
    private static final double MAX_PARTICLE_LIFETIME = 600;
    private static final int NEVER = Integer.MAX_VALUE;

    private final ParticleEffect effect;
    private final MolangContext ctx;
    private final ParticleBackend backend;
    private final @Nullable ParticleBackend altBackend;
    private final RenderSettings settings;
    private final LocalSpace localSpace;
    private final ParticleMotion motion;
    private final double scale;
    private final double @Nullable [] colorOverride;
    private final boolean force;
    private final double[] entityHalf = {0.3, 0.9, 0.3};
    private final int yawSlot;

    private final List<SimParticle> particles = new ArrayList<>();

    // emitter frame (world)
    private double ox, oy, oz, yaw;
    private double evx, evy, evz;
    private boolean framed;

    // lifetime
    private double age;
    private int ageTicks;
    private boolean started, active, emittingDone, sleeping, finished;
    private double steadyAccumulator;

    // stats
    private int packetsThisTick;
    private long totalPackets;
    private long droppedSpawns;
    private long spawned;

    // scratch
    private final double[] tmpA = new double[3], tmpB = new double[3], tmpC = new double[3], rgb = new double[3];

    /**
     * @param variables     initial values for {@code variable.*} (names with or without the {@code variable.} prefix)
     * @param scale         geometric scale applied to positions and velocities
     * @param colorOverride r, g, b in 0..1, or null
     * @param backend       how to draw; null uses the effect's {@code description.minestom.particle}
     * @param settings      effective render settings (budgets, segment/refresh ticks)
     * @param force         send with overrideLimiter (visible regardless of client particle setting / distance)
     */
    public EmitterInstance(ParticleEffect effect, Map<String, Double> variables, double scale,
                           double @Nullable [] colorOverride, @Nullable ParticleBackend backend,
                           RenderSettings settings, boolean force, RandomGenerator random) {
        this.effect = effect;
        this.ctx = new MolangContext(effect.variables(), random);
        this.backend = backend != null ? backend : ParticleBackend.of(effect.render().particle());
        this.altBackend = effect.render().altParticle() != null && effect.altWhen() != null
                ? ParticleBackend.of(effect.render().altParticle()) : null;
        this.settings = settings;
        this.localSpace = effect.localSpace();
        this.motion = effect.motion();
        this.scale = scale;
        this.colorOverride = colorOverride;
        this.force = force;
        this.yawSlot = effect.variables().find("yaw");
        variables.forEach(ctx::setVariable);
        if (colorOverride != null) {
            ctx.setVariable("color_r", colorOverride[0]);
            ctx.setVariable("color_g", colorOverride[1]);
            ctx.setVariable("color_b", colorOverride[2]);
        }
    }

    public EmitterInstance(ParticleEffect effect) {
        this(effect, Map.of(), 1, null, null, effect.render(), true, new java.util.SplittableRandom());
    }

    // ------------------------------------------------------------------ control

    /** Moves the emitter. {@code yawDegrees} uses Minecraft's convention (0 = +Z, 90 = -X). */
    public void setFrame(double x, double y, double z, double yawDegrees) {
        if (framed) {
            evx = x - ox;
            evy = y - oy;
            evz = z - oz;
        }
        ox = x;
        oy = y;
        oz = z;
        yaw = yawDegrees;
        framed = true;
        if (yawSlot >= 0) ctx.setEmitter(yawSlot, yawDegrees);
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

    /** Stop creating particles; live particles finish their lifetime. */
    public void stopEmitting() {
        emittingDone = true;
        active = false;
    }

    /** Stop immediately: nothing else is sent. Particles already on clients fade within one segment/refresh. */
    public void stop() {
        finished = true;
        particles.clear();
    }

    public boolean isFinished() {
        return finished;
    }

    public int aliveParticles() {
        return particles.size();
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

    // ------------------------------------------------------------------ tick

    /** Advances one tick and appends the packets to send to {@code out}. */
    public void tick(List<ParticlePacket> out) {
        if (finished) return;
        packetsThisTick = 0;
        if (!started) start();

        ctx.setEmitter(EMITTER_AGE, age);
        ctx.setEmitter(PARTICLE_COUNT, particles.size());
        eval(effect.emitterUpdate());

        boolean activated = updateLifetime();
        updateParticles(out);
        if (active && !emittingDone) spawn(activated, out);

        if (emittingDone && particles.isEmpty()) finished = true;
        ageTicks++;
        age = ageTicks * DT;
    }

    public List<ParticlePacket> tick() {
        List<ParticlePacket> out = new ArrayList<>();
        tick(out);
        return out;
    }

    private void start() {
        started = true;
        RandomGenerator r = ctx.random();
        ctx.setEmitter(EMITTER_RANDOM_1, r.nextDouble());
        ctx.setEmitter(EMITTER_RANDOM_2, r.nextDouble());
        ctx.setEmitter(EMITTER_RANDOM_3, r.nextDouble());
        ctx.setEmitter(EMITTER_RANDOM_4, r.nextDouble());
        ctx.setEmitter(EMITTER_AGE, 0);
        if (yawSlot >= 0 && framed) ctx.setEmitter(yawSlot, yaw);
        eval(effect.emitterCreation());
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
        steadyAccumulator = 0;
        return true;
    }

    private void resetAge() {
        ageTicks = 0;
        age = 0;
        ctx.setEmitter(EMITTER_AGE, 0);
    }

    private void spawn(boolean activated, List<ParticlePacket> out) {
        int want = 0;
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
        want = Math.min(want, settings.maxAlive() - particles.size());
        for (int i = 0; i < want; i++) {
            if (packetsThisTick >= settings.maxPacketsPerTick()) {
                droppedSpawns += want - i;
                return;
            }
            spawnOne(out);
        }
    }

    private void spawnOne(List<ParticlePacket> out) {
        SimParticle p = new SimParticle(ctx.scopeSize());
        RandomGenerator r = ctx.random();
        p.set(PARTICLE_RANDOM_1, r.nextDouble());
        p.set(PARTICLE_RANDOM_2, r.nextDouble());
        p.set(PARTICLE_RANDOM_3, r.nextDouble());
        p.set(PARTICLE_RANDOM_4, r.nextDouble());
        p.set(PARTICLE_AGE, 0);
        ctx.enterParticle(p.vars, p.set);
        try {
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
            if (motion.relativePosition() != null) {
                motion.relativePosition().evaluate(ctx, tmpA);
                p.lx = tmpA[0];
                p.ly = tmpA[1];
                p.lz = tmpA[2];
            }
            p.fx = ox;
            p.fy = oy;
            p.fz = oz;
            p.fyaw = yaw;
            particles.add(p);
            spawned++;
            draw(p, out);
        } finally {
            ctx.exitParticle();
        }
    }

    private void updateParticles(List<ParticlePacket> out) {
        MolangExpression expiration = effect.particleExpiration();
        for (int i = 0; i < particles.size(); i++) {
            SimParticle p = particles.get(i);
            p.age += DT;
            ctx.enterParticle(p.vars, p.set);
            try {
                p.set(PARTICLE_AGE, p.age);
                eval(effect.particleUpdate());
                boolean dead = p.age >= p.lifetime - 1e-9 || (expiration != null && expiration.evaluate(ctx) != 0);
                if (dead) {
                    int last = particles.size() - 1;
                    particles.set(i, particles.get(last));
                    particles.remove(last);
                    i--;
                    continue;
                }
                if (!(p.backend instanceof ParticleBackend.Trail)) advanceMotion(p, p.age);
                if (p.nextDraw != NEVER && --p.nextDraw <= 0) draw(p, out);
            } finally {
                ctx.exitParticle();
            }
        }
    }

    // ------------------------------------------------------------------ motion

    /** Integrates the particle's local position up to {@code targetAge} (particle scope must be active). */
    private void advanceMotion(SimParticle p, double targetAge) {
        if (targetAge <= p.simAge + 1e-9) return;
        if (motion.relativePosition() != null) {
            p.set(PARTICLE_AGE, targetAge);
            motion.relativePosition().evaluate(ctx, tmpC);
            p.set(PARTICLE_AGE, p.age);
            p.lx = tmpC[0];
            p.ly = tmpC[1];
            p.lz = tmpC[2];
            p.simAge = targetAge;
            return;
        }
        if (!motion.dynamic()) {
            double dt = targetAge - p.simAge;
            p.lx += p.vx * dt;
            p.ly += p.vy * dt;
            p.lz += p.vz * dt;
            p.simAge = targetAge;
            return;
        }
        while (p.simAge + 1e-9 < targetAge) {
            double stepAge = p.simAge + DT;
            p.set(PARTICLE_AGE, stepAge);
            motion.acceleration().evaluate(ctx, tmpC);
            double drag = motion.drag().evaluate(ctx);
            double ax = tmpC[0] - drag * p.vx, ay = tmpC[1] - drag * p.vy, az = tmpC[2] - drag * p.vz;
            p.vx += ax * DT;
            p.vy += ay * DT;
            p.vz += az * DT;
            p.lx += p.vx * DT;
            p.ly += p.vy * DT;
            p.lz += p.vz * DT;
            p.simAge = stepAge;
        }
        p.set(PARTICLE_AGE, p.age);
    }

    private boolean canRest() {
        return !localSpace.position() && motion.relativePosition() == null;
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

    private void draw(SimParticle p, List<ParticlePacket> out) {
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
        }
    }

    private void drawTrail(SimParticle p, int remaining, List<ParticlePacket> out) {
        double[] start = tmpA, end = tmpB;
        // Attached particles start from where the emitter actually is (it may not have moved as extrapolated).
        if (p.hasLast && !localSpace.position()) {
            start[0] = p.lastX;
            start[1] = p.lastY;
            start[2] = p.lastZ;
        } else {
            toWorld(p, 0, start);
        }
        int k = Math.min(settings.segmentTicks(), remaining);
        advanceMotion(p, p.age + k * DT);
        toWorld(p, k, end);
        double dx = end[0] - start[0], dy = end[1] - start[1], dz = end[2] - start[2];
        if (dx * dx + dy * dy + dz * dz < 1e-8) {
            // Not moving: one long-lived particle instead of a chain of segments. Attached and parametric
            // particles can start moving at any time (their motion depends on live state), so they keep
            // short segments; a long-lived vanilla particle cannot be recalled.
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
        // The client reaches the target after (duration - 1) ticks; the next segment starts there.
        emit(out, ParticleBackend.trail(force, start[0], start[1], start[2], new Vec(end[0], end[1], end[2]),
                ParticleBackend.color(rgb[0], rgb[1], rgb[2]), k + 1));
        p.lastX = end[0];
        p.lastY = end[1];
        p.lastZ = end[2];
        p.hasLast = true;
        p.nextDraw = k;
    }

    private void drawDust(SimParticle p, int remaining, boolean transition, List<ParticlePacket> out) {
        double[] pos = tmpA;
        toWorld(p, 0, pos);
        boolean moving = moves(p);
        p.nextDraw = moving ? settings.segmentTicks() : (remaining > settings.refreshTicks() ? settings.refreshTicks() : NEVER);
        if (!finite(pos)) return;
        colour(p);
        float dustScale = (float) (effect.size().evaluate(ctx) * 10);
        if (transition) {
            double r = rgb[0], g = rgb[1], b = rgb[2];
            p.set(PARTICLE_AGE, p.lifetime);
            colour(p);
            p.set(PARTICLE_AGE, p.age);
            emit(out, ParticleBackend.dustTransition(force, pos[0], pos[1], pos[2],
                    ParticleBackend.color(r, g, b), ParticleBackend.color(rgb[0], rgb[1], rgb[2]), dustScale));
        } else {
            emit(out, ParticleBackend.dust(force, pos[0], pos[1], pos[2], ParticleBackend.color(rgb[0], rgb[1], rgb[2]), dustScale));
        }
    }

    private void drawOneShot(SimParticle p, ParticleBackend.OneShot backend, List<ParticlePacket> out) {
        p.nextDraw = NEVER;
        double[] pos = tmpA, vel = tmpB;
        toWorld(p, 0, pos);
        velocityToWorld(p, vel);
        if (!finite(pos) || !finite(vel)) return;
        colour(p);
        emit(out, ParticleBackend.oneShot(backend.particle(), force, pos[0], pos[1], pos[2], vel[0], vel[1], vel[2], rgb[0], rgb[1], rgb[2]));
    }

    private void colour(SimParticle p) {
        eval(effect.particleRender());
        if (colorOverride != null && !effect.usesColorVariables()) {
            rgb[0] = colorOverride[0];
            rgb[1] = colorOverride[1];
            rgb[2] = colorOverride[2];
        } else {
            effect.tint().evaluate(ctx, rgb);
        }
    }

    private void emit(List<ParticlePacket> out, ParticlePacket packet) {
        out.add(packet);
        packetsThisTick++;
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
        double age, lifetime, simAge;
        double fx, fy, fz, fyaw;
        double lastX, lastY, lastZ;
        boolean hasLast;
        int nextDraw;
        ParticleBackend backend;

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
