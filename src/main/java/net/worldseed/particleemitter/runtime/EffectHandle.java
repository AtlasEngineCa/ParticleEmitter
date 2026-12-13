package net.worldseed.particleemitter.runtime;

import net.minestom.server.coordinate.Point;

/** A playing effect. All methods are thread-safe; changes apply on the next tick. */
public interface EffectHandle {
    /** Stop now: nothing more is sent. */
    void stop();

    /** Stop creating particles but let live ones finish (e.g. a trail fading out). */
    void stopEmitting();

    /** Updates {@code variable.<name>} live (e.g. {@code progress} of a telegraph). */
    void setVariable(String name, double value);

    /** Moves the emitter. For entity / supplier anchors the anchor wins on the next tick. */
    void setPosition(Point position);

    void setYaw(double degrees);

    boolean isAlive();

    /** Ticks since the effect started. */
    long ageTicks();

    /** Packets sent so far (before multiplying by viewers). */
    long packetsSent();
}
