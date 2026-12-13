package net.worldseed.particleemitter.runtime;

import net.kyori.adventure.util.RGBLike;
import net.minestom.server.particle.Particle;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * Per-play parameters. Mutable builder; {@link ParticleEffects#play} copies what it needs.
 * <pre>{@code
 * PlayOptions.create().variable("radius", 4).variable("duration", 1.2).yaw(mob.getPosition().yaw()).color(0xFF5533)
 * }</pre>
 */
public final class PlayOptions {
    final Map<String, Double> variables = new HashMap<>();
    double yaw = Double.NaN;
    double scale = 1;
    double @Nullable [] color;
    @Nullable Particle particle;
    int maxPacketsPerTick = -1;
    int maxParticles = -1;
    double viewDistance = -1;
    int timeoutTicks = 20 * 60 * 5;
    boolean force = true;

    public static PlayOptions create() {
        return new PlayOptions();
    }

    /** Sets {@code variable.<name>} before the emitter's creation expression runs. */
    public PlayOptions variable(String name, double value) {
        variables.put(name, value);
        return this;
    }

    public PlayOptions variables(Map<String, ? extends Number> values) {
        values.forEach((k, v) -> variables.put(k, v.doubleValue()));
        return this;
    }

    /**
     * Emitter yaw in degrees (Minecraft convention: 0 faces +Z, 90 faces -X). Exposed as {@code variable.yaw};
     * effects with {@code emitter_local_space.rotation = true} are also rotated by it.
     * Entity anchors override it with the entity's yaw unless {@code followYaw} is false.
     */
    public PlayOptions yaw(double degrees) {
        this.yaw = degrees;
        return this;
    }

    /** Geometric scale of positions and velocities (not of variable-driven sizes). */
    public PlayOptions scale(double scale) {
        this.scale = scale;
        return this;
    }

    /**
     * Colour override. Exposed as {@code variable.color_r/g/b} (0..1); effects that do not read those
     * variables have their tint replaced outright.
     */
    public PlayOptions color(RGBLike rgb) {
        this.color = new double[]{rgb.red() / 255.0, rgb.green() / 255.0, rgb.blue() / 255.0};
        return this;
    }

    public PlayOptions color(int rgb) {
        this.color = new double[]{((rgb >> 16) & 0xFF) / 255.0, ((rgb >> 8) & 0xFF) / 255.0, (rgb & 0xFF) / 255.0};
        return this;
    }

    /** Draw with this vanilla particle instead of the effect's {@code description.minestom.particle}. */
    public PlayOptions particle(Particle particle) {
        this.particle = particle;
        return this;
    }

    /** Per-effect network budget (packets per tick, before multiplying by viewers). */
    public PlayOptions maxPacketsPerTick(int max) {
        this.maxPacketsPerTick = max;
        return this;
    }

    /** Hard cap on simultaneously simulated particles. */
    public PlayOptions maxParticles(int max) {
        this.maxParticles = max;
        return this;
    }

    public PlayOptions viewDistance(double blocks) {
        this.viewDistance = blocks;
        return this;
    }

    /** Safety net: the effect is stopped after this many ticks (default 5 minutes, 0 = never). */
    public PlayOptions timeoutTicks(int ticks) {
        this.timeoutTicks = ticks;
        return this;
    }

    /** Send with overrideLimiter (default true): visible at any distance and particle setting. */
    public PlayOptions force(boolean force) {
        this.force = force;
        return this;
    }
}
