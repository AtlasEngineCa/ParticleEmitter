package net.worldseed.particleemitter.runtime;

import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Metadata;
import net.minestom.server.network.packet.server.SendablePacket;
import net.worldseed.particleemitter.effect.LocalSpace;
import net.worldseed.particleemitter.effect.ParticleBillboard;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.ParticleMotion;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import net.worldseed.particleemitter.render.TextDisplayRenderer;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.worldseed.particleemitter.molang.MolangVariables.PARTICLE_AGE;
import static net.worldseed.particleemitter.runtime.EmitterInstance.DT;
import static net.worldseed.particleemitter.runtime.SimParticle.NEVER;

/** Turns particles into packets, within the emitter's packet budget. The particle's Molang scope must be active. */
final class ParticleDrawer {
    private final ParticleEffect effect;
    private final MolangContext ctx;
    private final EmitterFrame frame;
    private final ParticleSimulator simulator;
    private final RenderSettings settings;
    private final LocalSpace localSpace;
    private final ParticleMotion motion;
    private final ParticleBillboard billboard;
    private final @Nullable ParticleFontAtlas fontAtlas;
    private final @Nullable ParticleFontAtlas.SpriteEntry sprite;
    /** Replaces the tint; null if the effect takes the colour override through its variables. */
    private final double @Nullable [] colorOverride;
    private final boolean force;

    private int packetsThisTick;
    private long totalPackets;

    private final double[] tmpA = new double[3], tmpB = new double[3], rgba = new double[4];

    ParticleDrawer(ParticleEffect effect, MolangContext ctx, EmitterFrame frame, ParticleSimulator simulator,
                   RenderSettings settings, @Nullable ParticleFontAtlas fontAtlas, double @Nullable [] colorOverride, boolean force) {
        this.effect = effect;
        this.ctx = ctx;
        this.frame = frame;
        this.simulator = simulator;
        this.settings = settings;
        this.localSpace = effect.localSpace();
        this.motion = effect.motion();
        this.billboard = effect.billboard();
        this.fontAtlas = fontAtlas;
        this.sprite = fontAtlas == null ? null : fontAtlas.resolve(effect);
        this.colorOverride = effect.usesColorVariables() ? null : colorOverride;
        this.force = force;
    }

    /** {@code auto} becomes TextDisplay if the atlas has the effect's sprite, else trail. */
    ParticleBackend resolve(ParticleBackend backend) {
        if (!(backend instanceof ParticleBackend.Auto)) return backend;
        return sprite != null ? ParticleBackend.TextDisplay.DEFAULT : new ParticleBackend.Trail();
    }

    void beginTick() {
        packetsThisTick = 0;
    }

    boolean overBudget() {
        return packetsThisTick >= settings.maxPacketsPerTick();
    }

    long totalPackets() {
        return totalPackets;
    }

    void draw(SimParticle p, List<SendablePacket> out) {
        if (overBudget()) {
            p.nextDraw = 1; // try again next tick
            return;
        }
        int remaining = (int) Math.ceil((p.lifetime - p.age) / DT - 1e-6);
        if (remaining <= 0) {
            p.nextDraw = NEVER;
            return;
        }
        switch (p.backend) {
            case ParticleBackend.Dust dust -> drawDust(p, remaining, dust.transition(), out);
            case ParticleBackend.OneShot oneShot -> drawOneShot(p, oneShot, out);
            case ParticleBackend.TextDisplay display when sprite != null || display.solidQuadFallback() -> drawTextDisplay(p, remaining, out);
            case ParticleBackend.TextDisplay _, ParticleBackend.Trail _, ParticleBackend.Auto _ -> drawTrail(p, remaining, out);
        }
    }

    /** Ticks a particle can travel in one straight step. */
    private int stepTicks(int remaining) {
        return Math.min(effect.collision() != null ? 1 : settings.segmentTicks(), remaining);
    }

    private void drawTrail(SimParticle p, int remaining, List<SendablePacket> out) {
        double[] start = tmpA, end = tmpB;
        if (p.hasLast && !localSpace.position()) {
            start[0] = p.lastX;
            start[1] = p.lastY;
            start[2] = p.lastZ;
        } else {
            frame.toWorld(p, start);
        }
        int k = stepTicks(remaining);
        boolean expiredDuringStep = simulator.advance(p, p.age + k * DT);
        frame.toWorld(p, p.lx, p.ly, p.lz, k, end);
        double dx = end[0] - start[0], dy = end[1] - start[1], dz = end[2] - start[2];
        if (dx * dx + dy * dy + dz * dz < 1e-8) {
            boolean canRest = !localSpace.position() && motion.relativePosition() == null && effect.collision() == null;
            if (canRest) k = Math.min(Math.max(k, settings.refreshTicks()), remaining);
            System.arraycopy(start, 0, end, 0, 3);
        }
        if (!finite(start) || !finite(end)) {
            p.nextDraw = k;
            return;
        }
        colour();
        emit(out, ParticleBackend.trail(force, start[0], start[1], start[2], new Vec(end[0], end[1], end[2]),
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
        frame.toWorld(p, pos);
        boolean moves = p.vx != 0 || p.vy != 0 || p.vz != 0 || motion.dynamic() || motion.relativePosition() != null
                || (localSpace.position() && frame.moving());
        p.nextDraw = moves ? settings.segmentTicks() : remaining > settings.refreshTicks() ? settings.refreshTicks() : NEVER;
        if (!finite(pos)) return;
        colour();
        float dustScale = (float) (effect.size().evaluate(ctx) * 10);
        var color = ParticleBackend.color(rgba[0], rgba[1], rgba[2]);
        if (transition) {
            p.set(PARTICLE_AGE, p.lifetime);
            colour();
            p.set(PARTICLE_AGE, p.age);
            emit(out, ParticleBackend.dustTransition(force, pos[0], pos[1], pos[2],
                    color, ParticleBackend.color(rgba[0], rgba[1], rgba[2]), dustScale));
        } else {
            emit(out, ParticleBackend.dust(force, pos[0], pos[1], pos[2], color, dustScale));
        }
    }

    private void drawOneShot(SimParticle p, ParticleBackend.OneShot backend, List<SendablePacket> out) {
        p.nextDraw = NEVER;
        double[] pos = tmpA, vel = tmpB;
        frame.toWorld(p, pos);
        frame.velocityToWorld(p, vel);
        if (!finite(pos) || !finite(vel)) return;
        colour();
        emit(out, ParticleBackend.oneShot(backend.particle(), force, pos[0], pos[1], pos[2],
                vel[0], vel[1], vel[2], rgba[0], rgba[1], rgba[2]));
    }

    private void drawTextDisplay(SimParticle p, int remaining, List<SendablePacket> out) {
        double[] pos = tmpA;
        boolean spawning = p.displayId < 0;
        if (spawning) {
            frame.toWorld(p, pos);
            if (!finite(pos)) {
                p.nextDraw = 1;
                return;
            }
            p.lastX = pos[0];
            p.lastY = pos[1];
            p.lastZ = pos[2];
        }
        // Aim at where the particle will be when the step ends, so the client's picture runs with
        // the simulation instead of one step behind it.
        boolean flipbook = billboard.uv() != null && billboard.uv().isFlipbook();
        int step = flipbook || localSpace.position() ? 1 : stepTicks(remaining);
        TextDisplayRenderer.ParticleVisual now = spawning ? visual(p) : null;
        boolean expiredDuringStep = simulator.advance(p, p.age + step * DT);
        frame.toWorld(p, p.lx, p.ly, p.lz, step, pos);
        if (!finite(pos)) {
            p.nextDraw = 1;
            return;
        }
        double dx = pos[0] - p.lastX, dy = pos[1] - p.lastY, dz = pos[2] - p.lastZ;
        boolean moved = dx * dx + dy * dy + dz * dz > 1e-8;
        p.fromX = p.lastX;
        p.fromY = p.lastY;
        p.fromZ = p.lastZ;
        if (moved) {
            p.lastX = pos[0];
            p.lastY = pos[1];
            p.lastZ = pos[2];
        }
        if (spawning) {
            p.displayId = Entity.generateId();
            p.displayUuid = UUID.randomUUID();
            emit(out, TextDisplayRenderer.spawnPacket(p.displayId, p.displayUuid, p.fromX, p.fromY, p.fromZ));
            p.appearance = TextDisplayRenderer.appearance(now);
            emit(out, TextDisplayRenderer.fullMetaPacket(p.displayId, now, p.appearance, step));
        } else {
            p.set(PARTICLE_AGE, p.age + step * DT);
            Map<Integer, Metadata.Entry<?>> next = TextDisplayRenderer.appearance(visual(p));
            p.set(PARTICLE_AGE, p.age);
            SendablePacket update = TextDisplayRenderer.updatePacket(p.displayId, next, p.appearance, step, p.stepTicks);
            if (update != null) emitUncounted(out, update);
            p.appearance = next;
            packetsThisTick++; // a step is one unit of budget however many packets it takes
        }
        if (moved) emitUncounted(out, TextDisplayRenderer.movePacket(p.displayId, p.lastX, p.lastY, p.lastZ));
        p.stepAge = p.age;
        p.stepTicks = step;
        if (expiredDuringStep) p.lifetime = p.age + step * DT;
        p.nextDraw = expiredDuringStep || step >= remaining ? NEVER : step;
    }

    /** What a viewer who arrives now needs to see a TextDisplay particle as the others do. */
    void writeJoin(SimParticle p, List<SendablePacket> out) {
        p.set(PARTICLE_AGE, p.age);
        // Where the step under way has got to, then the rest of it. Every viewer comes
        // through here on an effect's first tick, so this is also the normal spawn.
        int left = Math.max(0, p.stepTicks - (int) Math.round((p.age - p.stepAge) / DT));
        double done = p.stepTicks == 0 ? 1 : 1 - (double) left / p.stepTicks;
        out.add(TextDisplayRenderer.spawnPacket(p.displayId, p.displayUuid,
                p.fromX + (p.lastX - p.fromX) * done, p.fromY + (p.lastY - p.fromY) * done, p.fromZ + (p.lastZ - p.fromZ) * done));
        // Exactly what the other viewers hold: later steps send only what changes from it.
        out.add(TextDisplayRenderer.fullMetaPacket(p.displayId, visual(p), p.appearance, p.stepTicks));
        if (left > 0) out.add(TextDisplayRenderer.movePacket(p.displayId, p.lastX, p.lastY, p.lastZ));
    }

    private TextDisplayRenderer.ParticleVisual visual(SimParticle p) {
        colour();
        double halfW = Math.max(0, billboard.sizeX().evaluate(ctx)) * frame.scale;
        double halfH = Math.max(0, billboard.sizeY().evaluate(ctx)) * frame.scale;
        double[] dir = direction(p);
        double yaw = frame.yawOf(p);
        EmitterFrame.rotate(dir, yaw);

        ParticleFontAtlas.Glyph glyph = null;
        if (sprite != null) {
            var uv = billboard.uv();
            glyph = sprite.frame(uv != null && uv.isFlipbook() ? uv.flipbook().frameIndex(ctx, p.age, p.lifetime) : 0);
        }
        return new TextDisplayRenderer.ParticleVisual(0, 0, 0, halfW, halfH, p.rot,
                billboard.facingMode(), dir[0], dir[1], dir[2], yaw,
                rgba[0], rgba[1], rgba[2], rgba[3],
                fontAtlas, glyph, effect.lit(), settings.viewDistance());
    }

    /** The local direction that the directional facing modes align to. */
    private double[] direction(SimParticle p) {
        double[] dir = {p.dirX, p.dirY, p.dirZ};
        var spec = billboard.direction();
        if (motion.parametricDirection() != null) {
            motion.parametricDirection().evaluate(ctx, dir);
        } else if (spec.mode() == ParticleBillboard.DirectionMode.CUSTOM_DIRECTION && spec.customDirection() != null) {
            spec.customDirection().evaluate(ctx, dir);
        } else {
            double speed = Math.sqrt(p.vx * p.vx + p.vy * p.vy + p.vz * p.vz);
            if (speed >= spec.minSpeedThreshold()) {
                dir[0] = p.vx / speed;
                dir[1] = p.vy / speed;
                dir[2] = p.vz / speed;
            }
        }
        return dir;
    }

    /** Evaluates the active particle's colour into {@link #rgba}. */
    private void colour() {
        effect.particleRender().evaluate(ctx);
        if (colorOverride != null) {
            System.arraycopy(colorOverride, 0, rgba, 0, 3);
            rgba[3] = colorOverride.length >= 4 ? colorOverride[3] : 1.0;
        } else {
            effect.tint().evaluate(ctx, rgba);
        }
    }

    private void emit(List<SendablePacket> out, SendablePacket packet) {
        emitUncounted(out, packet);
        packetsThisTick++;
    }

    /** A packet the budget does not count: part of a draw that has already been charged for. */
    private void emitUncounted(List<SendablePacket> out, SendablePacket packet) {
        out.add(packet);
        totalPackets++;
    }

    private static boolean finite(double[] v) {
        return Double.isFinite(v[0]) && Double.isFinite(v[1]) && Double.isFinite(v[2]);
    }
}
