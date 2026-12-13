package net.worldseed.particleemitter.render;

import net.minestom.server.color.AlphaColor;
import net.minestom.server.color.Color;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;

import java.util.Locale;

/**
 * How simulated particles become vanilla particles. Vanilla particles cannot be moved or recoloured
 * after they spawn, so each backend picks a strategy:
 * <ul>
 *     <li>{@link Trail} ({@code minecraft:trail}): exact colour, exact lifetime and straight-line motion
 *     to a target. Moving particles are drawn as a chain of short segments along the simulated path;
 *     still particles are re-drawn every {@code refreshTicks}. Full-bright, fixed size (~0.26).</li>
 *     <li>{@link Dust}: colour and size, but a random client-side lifetime and no motion. Moving
 *     particles are re-sampled along the path every {@code segmentTicks}.</li>
 *     <li>{@link OneShot}: any other particle, sent once with its velocity; the client simulates it.</li>
 * </ul>
 */
public sealed interface ParticleBackend {
    /** True if particles must be re-drawn to stay visible / follow their path. */
    boolean redraws();

    record Trail() implements ParticleBackend {
        @Override
        public boolean redraws() {
            return true;
        }
    }

    record Dust(boolean transition) implements ParticleBackend {
        @Override
        public boolean redraws() {
            return true;
        }
    }

    record OneShot(Particle particle) implements ParticleBackend {
        @Override
        public boolean redraws() {
            return false;
        }
    }

    static ParticleBackend of(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        if (k.startsWith("minecraft:")) k = k.substring(10);
        return switch (k) {
            case "trail" -> new Trail();
            case "dust" -> new Dust(false);
            case "dust_color_transition" -> new Dust(true);
            default -> {
                Particle p = Particle.fromKey("minecraft:" + k);
                if (p == null) throw new IllegalArgumentException("Unknown particle '" + key + "'");
                yield new OneShot(p);
            }
        };
    }

    static ParticleBackend of(Particle particle) {
        if (particle.key().equals(Particle.TRAIL.key())) return new Trail();
        if (particle.key().equals(Particle.DUST.key())) return new Dust(false);
        if (particle.key().equals(Particle.DUST_COLOR_TRANSITION.key())) return new Dust(true);
        return new OneShot(particle);
    }

    // ------------------------------------------------------------------ packet helpers

    static Color color(double r, double g, double b) {
        return new Color(channel(r), channel(g), channel(b));
    }

    private static int channel(double v) {
        return (int) Math.round(Math.max(0, Math.min(1, v)) * 255);
    }

    /** A single particle at an exact position with an exact velocity (blocks/tick). */
    static ParticlePacket exact(Particle particle, boolean force, double x, double y, double z, double vx, double vy, double vz) {
        // count == 0: the client uses (maxSpeed * dist) per axis as the velocity, with no randomness.
        return new ParticlePacket(particle, force, false, x, y, z, 1f, 1f, 1f,
                (float) vx, (float) vy, (float) vz, 0, ParticlePacket.Randomization.DEFAULT);
    }

    static ParticlePacket trail(boolean force, double x, double y, double z, Vec target, Color color, int durationTicks) {
        return exact(Particle.TRAIL.withProperties(target, color, Math.max(1, durationTicks)), force, x, y, z, 0, 0, 0);
    }

    static ParticlePacket dust(boolean force, double x, double y, double z, Color color, float scale) {
        return exact(Particle.DUST.withProperties(color, clampScale(scale)), force, x, y, z, 0, 0, 0);
    }

    static ParticlePacket dustTransition(boolean force, double x, double y, double z, Color from, Color to, float scale) {
        return exact(Particle.DUST_COLOR_TRANSITION.withProperties(from, to, clampScale(scale)), force, x, y, z, 0, 0, 0);
    }

    static ParticlePacket oneShot(Particle particle, boolean force, double x, double y, double z,
                                  double vx, double vy, double vz, double r, double g, double b) {
        Particle p = particle;
        if (p instanceof Particle.EntityEffect effect) p = effect.withColor(new AlphaColor(255, color(r, g, b)));
        else if (p instanceof Particle.Dust dust) p = dust.withColor(color(r, g, b));
        return exact(p, force, x, y, z, vx, vy, vz);
    }

    private static float clampScale(float s) {
        return Float.isFinite(s) ? Math.max(0.01f, Math.min(4f, s)) : 1f;
    }
}
