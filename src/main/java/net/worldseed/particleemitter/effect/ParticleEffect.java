package net.worldseed.particleemitter.effect;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.molang.MolangVariables;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * An immutable, parsed Snowstorm ({@code .particle.json}) effect. Play it with
 * {@link net.worldseed.particleemitter.runtime.ParticleEffects}; every play gets its own emitter state,
 * so one definition can run any number of times concurrently.
 *
 * @param warnings non-fatal problems found while parsing (unsupported queries, unknown functions...)
 * @param lit      true if {@code minecraft:particle_appearance_lighting} is present (particles use world light
 *                 instead of full-bright)
 * @param altWhen  per-particle selector for {@link RenderSettings#altParticle()}; null if the effect uses one particle
 * @param gpu      how the client's graphics card draws the effect, for players with the pack; null if it cannot
 */
public record ParticleEffect(
        String identifier, String formatVersion, RenderParameters renderParameters,
        MolangVariables variables, List<String> warnings, LocalSpace localSpace,
        MolangExpression emitterCreation, MolangExpression emitterUpdate,
        EmitterRate rate, EmitterLifetime lifetime, EmitterShape shape, ParticleEvent.EmitterEvents emitterEvents,
        MolangExpression particleCreation, MolangExpression particleUpdate, MolangExpression particleRender,
        @Nullable MolangExpression particleMaxLifetime, @Nullable MolangExpression particleExpiration,
        ParticleEvent.ParticleEvents particleEvents, Set<String> expireIfInBlocks, Set<String> expireIfNotInBlocks,
        @Nullable ParticleKillPlane killPlane, ParticleMotion motion, @Nullable ParticleCollision collision,
        ParticleBillboard billboard, ParticleTint tint, boolean lit,
        Map<String, ParticleEvent.Action> events, RenderSettings render, @Nullable MolangExpression altWhen,
        @Nullable GpuEffect gpu
) {
    public ParticleEffect {
        warnings = List.copyOf(warnings);
        expireIfInBlocks = Set.copyOf(expireIfInBlocks);
        expireIfNotInBlocks = Set.copyOf(expireIfNotInBlocks);
        events = Map.copyOf(events);
    }

    /** Parses a Snowstorm effect. Throws {@link net.worldseed.particleemitter.molang.MolangException} or {@link IllegalArgumentException} on malformed input. */
    public static ParticleEffect parse(JsonObject json) {
        return ParticleEffectParser.parse(json);
    }

    public static ParticleEffect parse(String json) {
        return parse(JsonParser.parseString(json).getAsJsonObject());
    }

    public static ParticleEffect parse(Reader reader) {
        return parse(JsonParser.parseReader(reader).getAsJsonObject());
    }

    public static ParticleEffect load(Path file) throws IOException {
        return parse(Files.readString(file));
    }

    /** Billboard half-width (Bedrock units); maps to dust scale. */
    public MolangExpression size() {
        return billboard.sizeX();
    }

    /** True if the effect reads {@code variable.color_r/g/b/a}; colour overrides then flow through those variables. */
    public boolean usesColorVariables() {
        return Stream.of("color_r", "color_g", "color_b", "color_a").anyMatch(name -> variables.find(name) >= 0);
    }

    @Override
    public String toString() {
        return "ParticleEffect[" + identifier + ", rate=" + rate + ", lifetime=" + lifetime + ", shape=" + shape.getClass().getSimpleName() + "]";
    }
}
