package net.worldseed.particleemitter.runtime;

import net.kyori.adventure.util.RGBLike;
import net.minestom.server.entity.Player;
import net.minestom.server.particle.Particle;
import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.render.ParticleBackend;
import net.worldseed.particleemitter.render.ParticleFontAtlas;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Per-play parameters. Mutable builder; {@link ParticleEffects#play} copies what it needs.
 * <pre>{@code
 * PlayOptions.create().variable("radius", 4).variable("duration", 1.2).yaw(mob.getPosition().yaw()).color(0xFF5533)
 * }</pre>
 */
public final class PlayOptions {
    final Map<String, Double> variables = new HashMap<>();
    double yaw = Double.NaN;
    double pitch = Double.NaN;
    double scale = 1, length = 1;
    double @Nullable [] color;
    @Nullable Particle particle;
    @Nullable ParticleBackend backend;
    @Nullable ParticleFontAtlas fontAtlas;
    @Nullable String palette;
    int gpuDelay;
    @Nullable MolangContext.QueryResolver queryResolver;
    @Nullable Predicate<Player> viewerFilter;
    @Nullable Runnable onComplete;
    int maxPacketsPerTick = -1;
    int maxParticles = -1;
    double viewDistance = -1;
    double thinBeyond = Double.POSITIVE_INFINITY;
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

    public PlayOptions pitch(double degrees) {
        this.pitch = degrees;
        return this;
    }

    /**
     * Draws fewer TextDisplay particles when every viewer is further away than this: half of them at
     * twice the distance, a third at three times, each larger so that together they cover as much.
     * Every particle is an entity for the client to draw, so this helps where many effects are far off.
     * Effects with particle events are left alone. Off by default.
     */
    public PlayOptions thinBeyond(double blocks) {
        this.thinBeyond = Math.max(1, blocks);
        return this;
    }

    /** Geometric scale of positions and velocities (not of variable-driven sizes). */
    public PlayOptions scale(double scale) {
        return scale(scale, scale);
    }

    /**
     * Scales what points forward by {@code length} and everything else by {@code width}: across, up, and the particles
     * themselves, which stay square. Of a {@code gpu} effect that is every {@code offset} and a {@code ribbon}'s path
     * along +Z, and how far the particles of a layer with {@code "stretch": true} fly along its direction; other layers
     * only have a width. A simulated effect is stretched as a whole along its yaw.
     */
    public PlayOptions scale(double length, double width) {
        if (length != width && !(length > 0 && width > 0)) throw new IllegalArgumentException("Length and width must be above 0, not " + length + " and " + width);
        this.length = length;
        this.scale = width;
        return this;
    }

    /**
     * Colour override. Exposed as {@code variable.color_r/g/b/a} (0..1); effects that do not read those
     * variables have their tint replaced outright.
     */
    public PlayOptions color(RGBLike rgb) {
        this.color = new double[]{rgb.red() / 255.0, rgb.green() / 255.0, rgb.blue() / 255.0, 1.0};
        return this;
    }

    public PlayOptions color(int rgb) {
        return color(rgb, 1.0);
    }

    public PlayOptions color(int rgb, double alpha) {
        this.color = new double[]{((rgb >> 16) & 0xFF) / 255.0, ((rgb >> 8) & 0xFF) / 255.0, (rgb & 0xFF) / 255.0, alpha};
        return this;
    }

    /** Draw with this vanilla particle instead of the effect's {@code description.minestom.particle}. */
    public PlayOptions particle(Particle particle) {
        this.particle = particle;
        this.backend = null;
        return this;
    }

    /** Draw with an explicit rendering backend (e.g. {@link ParticleBackend.TextDisplay#DEFAULT}). */
    public PlayOptions backend(ParticleBackend backend) {
        this.backend = backend;
        this.particle = null;
        return this;
    }

    /** Render this play using custom {@code TextDisplay} entities. */
    public PlayOptions textDisplay() {
        return backend(ParticleBackend.TextDisplay.DEFAULT);
    }

    /** Custom font atlas override for this play (otherwise uses {@link ParticleEffects#fontAtlas()}). */
    public PlayOptions fontAtlas(@Nullable ParticleFontAtlas atlas) {
        this.fontAtlas = atlas;
        return this;
    }

    /** One of the effect's {@code gpu.palettes}. Effects without it, and other backends, keep their own colours. */
    public PlayOptions palette(@Nullable String name) {
        this.palette = name;
        return this;
    }

    /**
     * Ticks to wait before the client's graphics card starts to draw. A simulated particle is seen a tick after it is
     * sent, because the client glides into every step; use 1 to match that when an effect is timed to an animation.
     */
    public PlayOptions gpuDelay(int ticks) {
        this.gpuDelay = Math.max(0, ticks);
        return this;
    }

    /** Custom Molang {@code query.*} resolver for this play. */
    public PlayOptions queryResolver(@Nullable MolangContext.QueryResolver resolver) {
        this.queryResolver = resolver;
        return this;
    }

    /** Restricts which players in range receive this effect. */
    public PlayOptions viewerFilter(@Nullable Predicate<Player> filter) {
        this.viewerFilter = filter;
        return this;
    }

    /** Callback invoked when this effect finishes or is stopped. */
    public PlayOptions onComplete(@Nullable Runnable callback) {
        this.onComplete = callback;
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
