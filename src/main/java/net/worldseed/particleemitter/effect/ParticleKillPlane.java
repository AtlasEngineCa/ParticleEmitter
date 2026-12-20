package net.worldseed.particleemitter.effect;

/**
 * {@code minecraft:particle_kill_plane}: plane {@code a*x + b*y + c*z + d = 0} relative to the
 * emitter origin. Particles that cross the plane expire immediately.
 */
public record ParticleKillPlane(double a, double b, double c, double d) {
    public double signedDistance(double x, double y, double z) {
        return a * x + b * y + c * z + d;
    }

    public boolean crossed(double prevX, double prevY, double prevZ, double x, double y, double z) {
        double d0 = signedDistance(prevX, prevY, prevZ);
        double d1 = signedDistance(x, y, z);
        if (d0 == 0 && d1 == 0) return false;
        return (d0 < 0 && d1 >= 0) || (d0 > 0 && d1 <= 0) || (d0 == 0 && d1 != 0);
    }
}
