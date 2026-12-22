package net.worldseed.particleemitter.runtime;

import net.minestom.server.entity.Metadata;
import net.worldseed.particleemitter.effect.LocalSpace;
import net.worldseed.particleemitter.effect.ParticleBillboard;
import net.worldseed.particleemitter.effect.ParticleEffect;
import net.worldseed.particleemitter.effect.RenderSettings;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import net.worldseed.particleemitter.render.TextDisplayRenderer;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

import static net.worldseed.particleemitter.molang.MolangVariables.PARTICLE_AGE;
import static net.worldseed.particleemitter.runtime.EmitterInstance.DT;

/**
 * Works out the fewest steps in which a client can be told to draw a TextDisplay particle. A window
 * of the particle's life is simulated a tick at a time and then covered with straight steps, each as
 * long as it stays within the error the settings allow. Its place and its look have steps of their
 * own, because a client interpolates them apart. The particle's Molang scope must be active.
 */
final class DisplayPlanner {
    /** Ticks simulated ahead. */
    private static final int WINDOW = 40, COLLISION_WINDOW = 10;
    /** The error allowed in a sprite's size and place, as a share of its width, where that is more than the setting. */
    private static final double SHARE_OF_SIZE = 0.05;
    /** The error allowed in opacity, and in a colour channel as it shows through that opacity; the first is out of 255. */
    private static final double OPACITY_ERROR = 12, COLOUR_ERROR = 16 / 255.0;
    /** A turn of half a circle has no shorter way round, so a step stops before it. */
    private static final double MAX_TURN = 150;
    /** Up to this distance from the nearest viewer the error is the one in the settings; from there it grows with distance. */
    private static final double NEAR = 16, MAX_DISTANCE_FACTOR = 4;

    private final ParticleEffect effect;
    private final MolangContext ctx;
    private final EmitterFrame frame;
    private final ParticleSimulator simulator;
    private final RenderSettings settings;
    private final ParticleDrawer drawer;
    /** False if what a particle does next can change while it is alive, so that only {@code segment_ticks} may be planned. */
    private final boolean foreseeable;
    private final boolean directional;
    /** How far the middle of the sprite is from the point it turns about, as a share of its height. */
    private final double offCentre;
    double viewerDistance;

    // The window, by tick from its start.
    private final double[] x = new double[WINDOW + 1], y = new double[WINDOW + 1], z = new double[WINDOW + 1];
    private final Look[] looks = new Look[WINDOW + 1];
    private double aimX, aimY, aimZ;

    /** What a particle looks like at one tick. */
    static final class Look {
        double halfWidth, halfHeight, spin, yaw;
        final double[] dir = new double[3], rgba = new double[4];
        float[] turn;
        ParticleFontAtlas.@Nullable Glyph glyph;

        boolean visible() {
            return rgba[3] > 0.02;
        }

        int opacity() {
            return Math.max(TextDisplayRenderer.MIN_VISIBLE_TEXT_OPACITY, (int) Math.round(rgba[3] * 255));
        }
    }

    DisplayPlanner(ParticleEffect effect, MolangContext ctx, EmitterFrame frame, ParticleSimulator simulator, RenderSettings settings,
                   ParticleDrawer drawer, @Nullable ParticleFontAtlas atlas) {
        this.effect = effect;
        this.ctx = ctx;
        this.frame = frame;
        this.simulator = simulator;
        this.settings = settings;
        this.drawer = drawer;
        this.directional = effect.billboard().facingMode().isDirectional();
        this.offCentre = TextDisplayRenderer.pivotOffset(atlas);
        for (int i = 0; i < looks.length; i++) looks[i] = new Look();
        LocalSpace space = effect.localSpace();
        this.foreseeable = settings.maxError() > 0 && !space.position()
                && effect.particleUpdate().isConstant() && effect.particleExpiration() == null
                && effect.particleEvents().timeline().isEmpty()
                && effect.expireIfInBlocks().isEmpty() && effect.expireIfNotInBlocks().isEmpty()
                && (effect.collision() == null || effect.collision().events().isEmpty());
    }

    /**
     * Plans the particle's next steps from {@code now}, in ticks of its life, and leaves its motion
     * integrated up to their end. Plans its first look too if it has none yet.
     */
    void plan(SimParticle p, int now, int remaining) {
        DisplayTrack track = p.track;
        boolean flipbook = effect.billboard().uv() != null && effect.billboard().uv().isFlipbook();
        boolean collides = effect.collision() != null;
        int shortest = Math.min(collides || effect.localSpace().position() ? 1 : settings.segmentTicks(), remaining);
        int fixed = flipbook ? 1 : shortest;
        int window = foreseeable ? Math.min(remaining, collides ? COLLISION_WINDOW : WINDOW) : fixed;

        x[0] = track.x;
        y[0] = track.y;
        z[0] = track.z;
        ctx.watchEmitter();
        drawer.look(p, p.age, looks[0]);
        for (int i = 1; i <= window; i++) {
            double age = p.age + i * DT;
            boolean expired = simulator.advance(p, age);
            frame.toWorld(p, p.lx, p.ly, p.lz, i, drawer.tmp);
            x[i] = drawer.tmp[0];
            y[i] = drawer.tmp[1];
            z[i] = drawer.tmp[2];
            p.set(PARTICLE_AGE, age);
            drawer.look(p, age, looks[i]);
            // It reads something of the emitter's, which may be another value by then.
            if (window > fixed && ctx.emitterRead()) window = Math.max(i, fixed);
            if (expired) {
                window = i;
                p.lifetime = age;
            }
        }
        p.set(PARTICLE_AGE, p.age);

        track.plannedTo = now + window;
        boolean spawning = track.appearance.isEmpty();
        if (spawning) track.spawn(appearance(0, 0));
        double error = settings.maxError() * Math.clamp(viewerDistance / NEAR, 1, MAX_DISTANCE_FACTOR);
        for (int from = 0, to; from < window; from = to) {
            to = longest(from, Math.min(from + shortest, window), window, error, true);
            if (!straight(from, to, error)) aim(from, to, false);
            if (Double.isFinite(aimX + aimY + aimZ)) {
                track.addMove(now + from, now + to, aimX, aimY, aimZ);
                x[to] = aimX;
                y[to] = aimY;
                z[to] = aimZ;
            }
        }
        // What a display is spawned with stays for a tick: the client only interpolates from a picture it has had.
        int start = !spawning ? 0 : foreseeable && !ctx.emitterRead() ? 1 : window;
        if (start == 1) { // so the first step begins from that picture, not from the look of its own tick
            Look held = looks[0];
            looks[0] = looks[1];
            looks[1] = held;
        }
        for (int from = start, to; from < window; from = to) {
            if (wraps(from, from + 1)) {
                to = from + 1;
                track.addLook(now + from, 0, appearance(to, to));
                continue;
            }
            int limit = from + 1;
            while (limit < window && looks[limit].glyph == looks[from].glyph && !wraps(limit, limit + 1)) limit++;
            to = longest(from, Math.min(from + shortest, limit), limit, error, false);
            track.addLook(now + from, to - from, appearance(from, to));
        }
    }

    /** The furthest tick, from {@code least} to {@code most}, that one step from {@code from} can reach within the error. */
    private int longest(int from, int least, int most, double error, boolean place) {
        if (fits(from, most, error, place)) return most;
        int good = least, bad = most;
        while (bad - good > 1) {
            int middle = (good + bad) >>> 1;
            if (fits(from, middle, error, place)) good = middle;
            else bad = middle;
        }
        return good;
    }

    private boolean fits(int from, int to, double error, boolean place) {
        return place ? straight(from, to, error) : even(from, to, error);
    }

    private double allowed(int tick, double error) {
        return Math.max(error, SHARE_OF_SIZE * 2 * Math.min(looks[tick].halfWidth, looks[tick].halfHeight));
    }

    /**
     * Chooses where a move ends. On a curve that is a little outside it: the straight line then runs
     * as far outside the curve at its ends as inside it at its middle, and can be longer.
     */
    private void aim(int from, int to, boolean outside) {
        aimX = x[to];
        aimY = y[to];
        aimZ = z[to];
        if (!outside) return;
        int middle = (from + to) >>> 1;
        double f = (middle - from) / (double) (to - from);
        aimX -= (mix(x[from], x[to], f) - x[middle]) / 2;
        aimY -= (mix(y[from], y[to], f) - y[middle]) / 2;
        aimZ -= (mix(z[from], z[to], f) - z[middle]) / 2;
    }

    /** True if one straight move stays within the error; it then ends at {@link #aimX}. */
    private boolean straight(int from, int to, double error) {
        aim(from, to, true);
        for (int i = from + 1; i <= to; i++) {
            double f = (i - from) / (double) (to - from), e = allowed(i, error);
            double dx = mix(x[from], aimX, f) - x[i], dy = mix(y[from], aimY, f) - y[i], dz = mix(z[from], aimZ, f) - z[i];
            if (!(dx * dx + dy * dy + dz * dz <= e * e)) return false;
        }
        return true;
    }

    /** True if size, turn, opacity and colour all change evenly enough over a step. */
    private boolean even(int from, int to, double error) {
        Look a = looks[from], b = looks[to];
        double turn = Math.abs(b.spin - a.spin);
        if (turn > MAX_TURN) return false;
        // The client moves the sprite's middle in a straight line while it turns the sprite along an arc.
        double angle = Math.toRadians(turn), tall = 2 * Math.max(a.halfHeight, b.halfHeight), grown = 2 * Math.abs(b.halfHeight - a.halfHeight);
        if (offCentre * (tall * angle * angle / 8 + grown * angle / 4) > Math.max(error, SHARE_OF_SIZE * tall)) return false;

        double[] low = {1, 1, 1}, high = {0, 0, 0};
        double strongest = 0;
        for (int i = from; i <= to; i++) {
            Look at = looks[i];
            double f = (i - from) / (double) (to - from), e = allowed(i, error);
            if (Math.abs(at.halfWidth - mix(a.halfWidth, b.halfWidth, f)) * 2 > e
                    || Math.abs(at.halfHeight - mix(a.halfHeight, b.halfHeight, f)) * 2 > e
                    || Math.toRadians(Math.abs(at.spin - mix(a.spin, b.spin, f))) * Math.max(at.halfWidth, at.halfHeight) > e
                    || directional && TextDisplayRenderer.angleFromStep(a.turn, b.turn, f, at.turn) * Math.max(at.halfWidth, at.halfHeight) > e
                    || Math.abs(at.opacity() - mix(a.opacity(), b.opacity(), f)) > OPACITY_ERROR) return false;
            strongest = Math.max(strongest, at.rgba[3]);
            for (int c = 0; c < 3; c++) {
                if (a.glyph == null) { // a plain quad is coloured by its background, which the client interpolates
                    if (Math.abs(at.rgba[c] - mix(a.rgba[c], b.rgba[c], f)) * at.rgba[3] > COLOUR_ERROR) return false;
                } else {
                    low[c] = Math.min(low[c], at.rgba[c]);
                    high[c] = Math.max(high[c], at.rgba[c]);
                    if ((high[c] - low[c]) / 2 * strongest > COLOUR_ERROR) return false;
                }
            }
        }
        return true;
    }

    /**
     * The client interpolates a sprite's opacity as a signed byte: on the way from 200 to 100 it
     * passes 255 and 0, and the particle blinks. A step may not cross the middle; it is jumped.
     */
    private boolean wraps(int i, int j) {
        return looks[i].glyph != null && looks[i].opacity() > 127 != looks[j].opacity() > 127;
    }

    /** How a particle looks at the end of a step, in the colour that suits the whole step best. */
    private Map<Integer, Metadata.Entry<?>> appearance(int from, int to) {
        Look end = looks[to];
        double[] rgba = end.rgba.clone();
        boolean visible = false;
        for (int i = from; i <= to; i++) visible |= looks[i].visible();
        if (end.glyph != null) {
            for (int c = 0; c < 3; c++) {
                double low = 1, high = 0;
                for (int i = from; i <= to; i++) {
                    low = Math.min(low, looks[i].rgba[c]);
                    high = Math.max(high, looks[i].rgba[c]);
                }
                rgba[c] = (low + high) / 2;
            }
        }
        // Text is not interpolated: it has to stay until the step is over.
        if (visible) rgba[3] = Math.max(rgba[3], 0.021);
        return drawer.appearance(end, rgba, looks[from].glyph);
    }

    private static double mix(double a, double b, double f) {
        return a + (b - a) * f;
    }
}
