package net.worldseed.particleemitter;

import net.worldseed.particleemitter.effect.ParticleEffect;

/** Builds small effects inline: {@code effect("\"minecraft:emitter_rate_instant\": {\"num_particles\": 3}")}. */
final class TestEffects {
    private TestEffects() {
    }

    static ParticleEffect effect(String components) {
        return effect(components, "");
    }

    /** @param description more members for the effect's description, e.g. {@code "\"minestom\": {...}"} */
    static ParticleEffect effect(String components, String description) {
        return parse(description, "", components);
    }

    static ParticleEffect effectWithCurves(String curves, String components) {
        return parse("", "\"curves\":{" + curves + "},", components);
    }

    private static ParticleEffect parse(String description, String members, String components) {
        return ParticleEffect.parse("{\"format_version\":\"1.10.0\",\"particle_effect\":{\"description\":{\"identifier\":\"test:fx\""
                + (description.isEmpty() ? "" : "," + description) + "}," + members + "\"components\":{" + components + "}}}");
    }
}
