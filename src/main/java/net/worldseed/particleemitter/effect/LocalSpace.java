package net.worldseed.particleemitter.effect;

/**
 * {@code minecraft:emitter_local_space}. {@code position}: live particles follow the emitter.
 * {@code rotation}: the emitter's yaw ({@code variable.yaw}) rotates the effect.
 */
public record LocalSpace(boolean position, boolean rotation, boolean velocity) {
    public static final LocalSpace WORLD = new LocalSpace(false, false, false);
}
