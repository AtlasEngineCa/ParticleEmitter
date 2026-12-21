package net.worldseed.particleemitter.runtime;

import net.worldseed.particleemitter.effect.LocalSpace;

/** Where the emitter is in the world, and the transform from its local space. */
final class EmitterFrame {
    private final LocalSpace space;
    final double scale;

    double x, y, z, yaw, pitch;
    /** Movement over the last tick, in blocks. */
    double vx, vy, vz;

    EmitterFrame(LocalSpace space, double scale) {
        this.space = space;
        this.scale = scale;
    }

    boolean moving() {
        return vx != 0 || vy != 0 || vz != 0;
    }

    void toWorld(SimParticle p, double[] out) {
        toWorld(p, p.lx, p.ly, p.lz, 0, out);
    }

    /** Local -> world for a point of {@code p}, with the emitter {@code ticksAhead} ticks in the future. */
    void toWorld(SimParticle p, double lx, double ly, double lz, int ticksAhead, double[] out) {
        out[0] = lx * scale;
        out[1] = ly * scale;
        out[2] = lz * scale;
        rotate(out, yawOf(p));
        if (space.position()) {
            out[0] += x + vx * ticksAhead;
            out[1] += y + vy * ticksAhead;
            out[2] += z + vz * ticksAhead;
        } else {
            out[0] += p.fx;
            out[1] += p.fy;
            out[2] += p.fz;
        }
    }

    /** The particle's velocity in the world, in blocks per tick. */
    void velocityToWorld(SimParticle p, double[] out) {
        out[0] = p.vx * scale * EmitterInstance.DT;
        out[1] = p.vy * scale * EmitterInstance.DT;
        out[2] = p.vz * scale * EmitterInstance.DT;
        rotate(out, yawOf(p));
    }

    /** The yaw a particle is turned by; 0 unless the effect rotates with its emitter. */
    double yawOf(SimParticle p) {
        if (!space.rotation()) return 0;
        return space.position() ? yaw : p.fyaw;
    }

    static void rotate(double[] v, double yawDegrees) {
        if (yawDegrees == 0) return;
        double rad = Math.toRadians(yawDegrees), c = Math.cos(rad), s = Math.sin(rad);
        double x = v[0] * c - v[2] * s;
        v[2] = v[0] * s + v[2] * c;
        v[0] = x;
    }
}
