package net.worldseed.particleemitter.effect;

/** {@code particle_effect.description.basic_render_parameters}. */
public record RenderParameters(String material, String texture) {
    public static final RenderParameters DEFAULT = new RenderParameters("particles_alpha", "textures/particle/particles");
}
