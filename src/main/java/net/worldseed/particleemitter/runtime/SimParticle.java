package net.worldseed.particleemitter.runtime;

import net.minestom.server.entity.Metadata;
import net.worldseed.particleemitter.render.ParticleBackend;

import java.util.Map;
import java.util.UUID;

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

    ParticleBackend backend;
    /** Ticks until the next draw, or {@link #NEVER}. */
    int nextDraw;
    /** Where the last step drawn ends, in the world. */
    double lastX, lastY, lastZ;
    /** Trail only: {@code last} is set. */
    boolean hasLast;

    /** TextDisplay only, as is everything below: the entity's id, or -1 before it is spawned. */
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

    void updateSpeed() {
        set(PARTICLE_SPEED, Math.sqrt(vx * vx + vy * vy + vz * vz));
    }
}
