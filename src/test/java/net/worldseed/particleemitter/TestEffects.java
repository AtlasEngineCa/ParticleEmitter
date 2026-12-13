package net.worldseed.particleemitter;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.worldseed.particleemitter.effect.ParticleEffect;

/** Builds small effects inline: {@code effect("\"minecraft:emitter_rate_instant\": {\"num_particles\": 3}")}. */
final class TestEffects {
    private TestEffects() {
    }

    static ParticleEffect effect(String components) {
        return effect(components, "");
    }

    static ParticleEffect effect(String components, String extra) {
        String json = "{\"format_version\":\"1.10.0\",\"particle_effect\":{\"description\":{\"identifier\":\"test:fx\""
                + (extra.isEmpty() ? "" : "," + extra) + "},\"components\":{" + components + "}}}";
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        return ParticleEffect.parse(o);
    }

    static ParticleEffect effectWithCurves(String curves, String components) {
        String json = "{\"format_version\":\"1.10.0\",\"particle_effect\":{\"description\":{\"identifier\":\"test:fx\"},"
                + "\"curves\":{" + curves + "},\"components\":{" + components + "}}}";
        return ParticleEffect.parse(JsonParser.parseString(json).getAsJsonObject());
    }
}
