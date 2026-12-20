package net.worldseed.particleemitter.runtime;

import net.minestom.server.coordinate.Point;

/** A playing effect. All methods are thread-safe; changes apply on the next tick. */
public interface EffectHandle {
    /** Stop now: nothing more is sent, and any TextDisplay particles are immediately destroyed on clients. */
    void stop();

    /** Stop creating particles but let live ones finish (e.g. a trail fading out). */
    void stopEmitting();

    /** Manually emit {@code count} particles on the next tick (works with {@code emitter_rate_manual} or any rate). */
    default void emit(int count) {
    }

    /** Updates {@code variable.<name>} live (e.g. {@code progress} of a telegraph). */
    void setVariable(String name, double value);

    /** Moves the emitter. For entity / supplier anchors the anchor wins on the next tick. */
    void setPosition(Point position);

    void setYaw(double degrees);

    default void setPitch(double degrees) {
    }

    /** Registers a callback invoked once when the effect finishes or is stopped. */
    default void onComplete(Runnable callback) {
    }

    boolean isAlive();

    /** Current number of live simulated particles. */
    default int aliveParticles() {
        return 0;
    }

    /** Ticks since the effect started. */
    long ageTicks();

    /** Packets sent so far (before multiplying by viewers). */
    long packetsSent();
}
