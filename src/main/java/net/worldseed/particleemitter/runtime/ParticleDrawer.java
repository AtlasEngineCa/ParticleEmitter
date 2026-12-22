package net.worldseed.particleemitter.runtime;

import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    final double[] tmp = new double[3];
    private final DisplayPlanner planner;
    /** Holds what never changes about the effect's TextDisplays. */
    private final TextDisplayRenderer.ParticleVisual constant;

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
        this.planner = new DisplayPlanner(effect, ctx, frame, simulator, settings, this, sprite == null ? null : fontAtlas);
        this.constant = new TextDisplayRenderer.ParticleVisual(0, 0, 0, 0, 0, 0, billboard.facingMode(), 0, 0, 0, 0, 1, 1, 1, 1,
                fontAtlas, null, effect.lit(), settings.viewDistance());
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
        boolean spawning = p.track == null;
        if (spawning) {
            frame.toWorld(p, tmp);
            if (!finite(tmp)) {
                p.nextDraw = 1;
                return;
            }
            p.track = new DisplayTrack(tmp[0], tmp[1], tmp[2]);
        }
        DisplayTrack track = p.track;
        int now = tick(p.age), life = now + remaining;
        if (spawning) emit(out, TextDisplayRenderer.spawnPacket(track.id, track.uuid, track.x, track.y, track.z));
        if (spawning || now >= track.plannedTo) {
            planner.plan(p, now, remaining);
            life = Math.min(life, tick(p.lifetime));
        }

        DisplayTrack.Move move = null;
        while (!track.moves.isEmpty() && track.moves.peek().start() <= now) move = track.moves.poll();
        DisplayTrack.Look look = null;
        Map<Integer, Metadata.Entry<?>> entries = null;
        while (!track.looks.isEmpty() && track.looks.peek().start() <= now) {
            look = track.looks.poll();
            if (entries == null) entries = look.changes();
            else entries.putAll(look.changes());
        }
        // The time the next move will take can go with any metadata sent before it.
        DisplayTrack.Move next = move != null ? move : track.moves.peek();
        int moveTicks = next == null ? track.moveTicks : Math.max(1, next.end() - Math.max(now, next.start()));
        if (move != null) track.begin(move, now);

        if (spawning) {
            track.moveTicks = moveTicks;
            track.lookTicks = track.looks.isEmpty() ? 0 : track.looks.peek().ticks();
            emit(out, TextDisplayRenderer.fullMetaPacket(track.id, constant, track.appearance, track.lookTicks, moveTicks));
        } else {
            if (look != null) {
                // The client restarts its interpolation each time it receives the delay.
                entries.put(MetadataDef.Display.INTERPOLATION_DELAY.index(), Metadata.VarInt(0));
                if (look.ticks() != track.lookTicks) {
                    entries.put(MetadataDef.Display.TRANSFORMATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(look.ticks()));
                }
                track.appearance = look.appearance();
                track.lookTicks = look.ticks();
            }
            if (moveTicks != track.moveTicks && (move != null || entries != null)) {
                if (entries == null) entries = new HashMap<>();
                entries.put(MetadataDef.Display.POSITION_ROTATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(moveTicks));
                track.moveTicks = moveTicks;
            }
            if (entries != null) emitUncounted(out, new EntityMetaDataPacket(track.id, entries));
            packetsThisTick++; // a step is one unit of budget however many packets it takes
        }
        if (move != null) emitUncounted(out, TextDisplayRenderer.movePacket(track.id, move.x(), move.y(), move.z()));
        int due = track.next(life);
        p.nextDraw = due == NEVER ? NEVER : Math.max(1, due - now);
    }

    private static int tick(double seconds) {
        return (int) Math.ceil(seconds / DT - 1e-6);
    }

    /** What a viewer who arrives now needs to see a TextDisplay particle as the others do. */
    void writeJoin(SimParticle p, List<SendablePacket> out) {
        // Where the move under way has got to, then the rest of it. Every viewer comes
        // through here on an effect's first tick, so this is also the normal spawn.
        DisplayTrack track = p.track;
        DisplayTrack.Move move = track.move;
        int left = Math.max(0, move.end() - tick(p.age));
        double done = left == 0 ? 1 : 1 - (double) left / (move.end() - move.start());
        out.add(TextDisplayRenderer.spawnPacket(track.id, track.uuid, track.fromX + (move.x() - track.fromX) * done,
                track.fromY + (move.y() - track.fromY) * done, track.fromZ + (move.z() - track.fromZ) * done));
        // Exactly what the other viewers hold: later steps send only what changes from it.
        int moveTicks = left > 0 ? left : track.moveTicks;
        out.add(TextDisplayRenderer.fullMetaPacket(track.id, constant, track.appearance, track.lookTicks, moveTicks));
        if (left > 0) out.add(TextDisplayRenderer.movePacket(track.id, move.x(), move.y(), move.z()));
        if (moveTicks != track.moveTicks) {
            out.add(new EntityMetaDataPacket(track.id, Map.of(
                    MetadataDef.Display.POSITION_ROTATION_INTERPOLATION_DURATION.index(), Metadata.VarInt(track.moveTicks))));
        }
    }

    void setViewerDistance(double blocks) {
        planner.viewerDistance = blocks;
    }

    /** Works out how a TextDisplay particle looks at an age, which its scope and its motion must already be at. */
    void look(SimParticle p, double age, DisplayPlanner.Look out) {
        colour();
        System.arraycopy(rgba, 0, out.rgba, 0, 4);
        if (!Double.isFinite(out.rgba[3])) out.rgba[3] = 0;
        out.halfWidth = Math.max(0, billboard.sizeX().evaluate(ctx)) * frame.scale * p.size;
        out.halfHeight = Math.max(0, billboard.sizeY().evaluate(ctx)) * frame.scale * p.size;
        out.spin = p.rot;
        out.yaw = frame.yawOf(p);
        if (billboard.facingMode().isDirectional()) {
            direction(p, out.dir);
            EmitterFrame.rotate(out.dir, out.yaw);
            out.turn = TextDisplayRenderer.computeRotation(billboard.facingMode(), p.rot, out.dir[0], out.dir[1], out.dir[2], out.yaw);
        }
        if (sprite != null) {
            var uv = billboard.uv();
            out.glyph = sprite.frame(uv != null && uv.isFlipbook() ? uv.flipbook().frameIndex(ctx, age, p.lifetime) : 0);
        }
    }

    /** The metadata for a look, in another colour and with another flipbook frame. */
    Map<Integer, Metadata.Entry<?>> appearance(DisplayPlanner.Look look, double[] rgba, ParticleFontAtlas.@Nullable Glyph glyph) {
        return TextDisplayRenderer.appearance(new TextDisplayRenderer.ParticleVisual(0, 0, 0, look.halfWidth, look.halfHeight, look.spin,
                billboard.facingMode(), look.dir[0], look.dir[1], look.dir[2], look.yaw, rgba[0], rgba[1], rgba[2], rgba[3],
                fontAtlas, glyph, effect.lit(), settings.viewDistance()));
    }

    /** The local direction that the directional facing modes align to. */
    private void direction(SimParticle p, double[] dir) {
        dir[0] = p.dirX;
        dir[1] = p.dirY;
        dir[2] = p.dirZ;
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
