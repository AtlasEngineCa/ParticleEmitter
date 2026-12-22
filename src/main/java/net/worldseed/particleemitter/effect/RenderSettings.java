package net.worldseed.particleemitter.effect;

import org.jetbrains.annotations.Nullable;

/**
 * Minestom-specific rendering settings, read from the optional
 * {@code particle_effect.description.minestom} object of a {@code .particle.json} (Snowstorm ignores it).
 *
 * @param particle          renderer used to draw: {@code "trail"} (default: exact colour, lifetime and
 *                          straight-line motion), {@code "dust"}, {@code "dust_color_transition"},
 *                          {@code "text_display"} (custom sprite / flipbook / RGBA / spin via TextDisplay),
 *                          {@code "auto"} (TextDisplay when a font atlas has the effect's texture, else trail),
 *                          or any vanilla particle key (sent once with its velocity)
 * @param segmentTicks      ticks per straight segment for moving particles (trail) / resample interval (dust) / update step (text_display)
 * @param refreshTicks      ticks between redraws of a particle that does not move
 * @param maxPacketsPerTick per-emitter network budget; spawns beyond it are dropped, redraws are deferred
 * @param maxAlive          hard cap on simulated particles of one emitter
 * @param viewDistance      players further than this from the emitter receive nothing
 * @param altParticle       optional second particle; a particle uses it when {@code alt_when} (Molang, evaluated
 *                          in the particle's scope at spawn) is non-zero.
 * @param maxError          text_display: a step may be longer than {@code segmentTicks} for as long as what the client
 *                          draws stays within this many blocks of the simulation, or a twentieth of the particle's
 *                          size if that is more. 0 keeps every step at {@code segmentTicks}.
 */
public record RenderSettings(String particle, int segmentTicks, int refreshTicks,
                             int maxPacketsPerTick, int maxAlive, double viewDistance,
                             @Nullable String altParticle, double maxError) {
    public static final double DEFAULT_MAX_ERROR = 0.03;
    public static final RenderSettings DEFAULT = new RenderSettings("trail", 3, 10, 96, 512, 64, null);

    public RenderSettings(String particle, int segmentTicks, int refreshTicks, int maxPacketsPerTick, int maxAlive, double viewDistance,
                          @Nullable String altParticle) {
        this(particle, segmentTicks, refreshTicks, maxPacketsPerTick, maxAlive, viewDistance, altParticle, DEFAULT_MAX_ERROR);
    }

    public RenderSettings(String particle, int segmentTicks, int refreshTicks, int maxPacketsPerTick, int maxAlive, double viewDistance) {
        this(particle, segmentTicks, refreshTicks, maxPacketsPerTick, maxAlive, viewDistance, null);
    }

    public RenderSettings {
        segmentTicks = Math.max(1, segmentTicks);
        refreshTicks = Math.max(1, refreshTicks);
        maxPacketsPerTick = Math.max(1, maxPacketsPerTick);
        maxAlive = Math.max(1, maxAlive);
        maxError = Math.max(0, maxError);
    }

    public RenderSettings withMaxError(double blocks) {
        return new RenderSettings(particle, segmentTicks, refreshTicks, maxPacketsPerTick, maxAlive, viewDistance, altParticle, blocks);
    }
}
