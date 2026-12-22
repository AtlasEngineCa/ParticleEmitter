package net.worldseed.particleemitter.runtime;

import net.worldseed.particleemitter.render.ParticleBackend;

import static net.worldseed.particleemitter.molang.MolangVariables.PARTICLE_SPEED;

/** One simulated particle. Local position and velocity are in emitter space, before scale and yaw. */
final class SimParticle {
    static final int NEVER = Integer.MAX_VALUE;

    /** The particle's Molang scope. */
    final double[] vars;
    final boolean[] set;

    double lx, ly, lz, vx, vy, vz;
    double dirX, dirY, dirZ;
    double rot, rotRate;
    /** {@code simAge} is how far the motion has been integrated; it runs ahead of {@code age} while a step is drawn. */
    double age, lifetime, simAge;
    int bounces;
    /** The emitter's origin and yaw when the particle was created. */
    double fx, fy, fz, fyaw;

    /** TextDisplay only: how much larger it is drawn, to stand in for others that are not. */
    double size = 1;

    ParticleBackend backend;
    /** Ticks until the next draw, or {@link #NEVER}. */
    int nextDraw;
    /** Trail only: where the last segment drawn ends, in the world, if {@code hasLast}. */
    double lastX, lastY, lastZ;
    boolean hasLast;

    /** TextDisplay only: null before it is spawned. */
    DisplayTrack track;

    SimParticle(int scope) {
        vars = new double[scope];
        set = new boolean[scope];
    }

    void set(int slot, double v) {
        vars[slot] = v;
        set[slot] = true;
    }

    void updateSpeed() {
        set(PARTICLE_SPEED, Math.sqrt(vx * vx + vy * vy + vz * vz));
    }
}
