package net.worldseed.particleemitter.runtime;

import net.worldseed.particleemitter.effect.LocalSpace;

/** Where the emitter is in the world, and the transform from its local space. */
final class EmitterFrame {
    private final LocalSpace space;
    final double scale;
    /** The scale along the yaw. */
    double length;

    double x, y, z, yaw, pitch;
    /** Movement over the last tick, in blocks. */
    double vx, vy, vz;

    EmitterFrame(LocalSpace space, double scale) {
        this.space = space;
        this.scale = length = scale;
    }

    boolean moving() {
        return vx != 0 || vy != 0 || vz != 0;
    }

    void toWorld(SimParticle p, double[] out) {
        toWorld(p, p.lx, p.ly, p.lz, 0, out);
    }

    /** Local -> world for a point of {@code p}, with the emitter {@code ticksAhead} ticks in the future. */
    void toWorld(SimParticle p, double lx, double ly, double lz, int ticksAhead, double[] out) {
        scaled(p, lx, ly, lz, out);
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
        scaled(p, p.vx, p.vy, p.vz, out);
        for (int i = 0; i < 3; i++) out[i] *= EmitterInstance.DT;
        rotate(out, yawOf(p));
    }

    /** Local space in blocks, before the yaw. */
    void scaled(SimParticle p, double lx, double ly, double lz, double[] out) {
        out[0] = lx * scale;
        out[1] = ly * scale;
        out[2] = lz * scale;
        if (length != scale) stretch(p, (length - scale) / scale, out);
    }

    /** Takes the {@link #length} off again, from what is already in local space by the scale and the yaw. */
    void unstretch(SimParticle p, double[] v) {
        if (length != scale) stretch(p, scale / length - 1, v);
    }

    /** Adds {@code by} times the part of {@code v} that points forward. */
    private void stretch(SimParticle p, double by, double[] v) {
        // Without rotation, local space is the world's and forward is wherever the yaw points.
        double rad = space.rotation() ? 0 : Math.toRadians(space.position() ? yaw : p.fyaw), x = -Math.sin(rad), z = Math.cos(rad);
        double add = (v[0] * x + v[2] * z) * by;
        v[0] += x * add;
        v[2] += z * add;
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
