package net.worldseed.particleemitter.effect;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.molang.MolangVariables;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * An immutable, parsed Snowstorm ({@code .particle.json}) effect. Play it with
 * {@link net.worldseed.particleemitter.runtime.ParticleEffects}; every play gets its own emitter state,
 * so one definition can run any number of times concurrently.
 */
public final class ParticleEffect {
    private final String identifier;
    private final MolangVariables variables;
    private final List<String> warnings;

    private final LocalSpace localSpace;
    private final MolangExpression emitterCreation;
    private final MolangExpression emitterUpdate;
    private final EmitterRate rate;
    private final EmitterLifetime lifetime;
    private final EmitterShape shape;

    private final MolangExpression particleUpdate;
    private final MolangExpression particleRender;
    private final @Nullable MolangExpression particleMaxLifetime;
    private final @Nullable MolangExpression particleExpiration;
    private final ParticleMotion motion;
    private final ParticleTint tint;
    private final MolangExpression size;
    private final RenderSettings render;
    private final boolean usesColorVariables;
    private final @Nullable MolangExpression altWhen;

    ParticleEffect(String identifier, MolangVariables variables, List<String> warnings, LocalSpace localSpace,
                   MolangExpression emitterCreation, MolangExpression emitterUpdate, EmitterRate rate,
                   EmitterLifetime lifetime, EmitterShape shape, MolangExpression particleUpdate,
                   MolangExpression particleRender, @Nullable MolangExpression particleMaxLifetime,
                   @Nullable MolangExpression particleExpiration, ParticleMotion motion, ParticleTint tint,
                   MolangExpression size, RenderSettings render, @Nullable MolangExpression altWhen) {
        this.altWhen = altWhen;
        this.identifier = identifier;
        this.variables = variables;
        this.warnings = List.copyOf(warnings);
        this.localSpace = localSpace;
        this.emitterCreation = emitterCreation;
        this.emitterUpdate = emitterUpdate;
        this.rate = rate;
        this.lifetime = lifetime;
        this.shape = shape;
        this.particleUpdate = particleUpdate;
        this.particleRender = particleRender;
        this.particleMaxLifetime = particleMaxLifetime;
        this.particleExpiration = particleExpiration;
        this.motion = motion;
        this.tint = tint;
        this.size = size;
        this.render = render;
        this.usesColorVariables = variables.find("color_r") >= 0 || variables.find("color_g") >= 0 || variables.find("color_b") >= 0;
    }

    /** Parses a Snowstorm effect. Throws {@link net.worldseed.particleemitter.molang.MolangException} or {@link IllegalArgumentException} on malformed input. */
    public static ParticleEffect parse(JsonObject json) {
        return ParticleEffectParser.parse(json);
    }

    public static ParticleEffect parse(Reader reader) {
        return parse(JsonParser.parseReader(reader).getAsJsonObject());
    }

    public static ParticleEffect load(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parse(reader);
        }
    }

    public String identifier() {
        return identifier;
    }

    public MolangVariables variables() {
        return variables;
    }

    /** Non-fatal problems found while parsing (unsupported queries, unknown functions...). */
    public List<String> warnings() {
        return warnings;
    }

    public LocalSpace localSpace() {
        return localSpace;
    }

    public MolangExpression emitterCreation() {
        return emitterCreation;
    }

    public MolangExpression emitterUpdate() {
        return emitterUpdate;
    }

    public EmitterRate rate() {
        return rate;
    }

    public EmitterLifetime lifetime() {
        return lifetime;
    }

    public EmitterShape shape() {
        return shape;
    }

    public MolangExpression particleUpdate() {
        return particleUpdate;
    }

    public MolangExpression particleRender() {
        return particleRender;
    }

    public @Nullable MolangExpression particleMaxLifetime() {
        return particleMaxLifetime;
    }

    public @Nullable MolangExpression particleExpiration() {
        return particleExpiration;
    }

    public ParticleMotion motion() {
        return motion;
    }

    public ParticleTint tint() {
        return tint;
    }

    /** Billboard width (Bedrock units); maps to dust scale. */
    public MolangExpression size() {
        return size;
    }

    public RenderSettings render() {
        return render;
    }

    /** Per-particle selector for {@link RenderSettings#altParticle()}; null if the effect uses one particle. */
    public @Nullable MolangExpression altWhen() {
        return altWhen;
    }

    /** True if the effect reads {@code variable.color_r/g/b}; colour overrides then flow through those variables. */
    public boolean usesColorVariables() {
        return usesColorVariables;
    }

    @Override
    public String toString() {
        return "ParticleEffect[" + identifier + ", rate=" + rate + ", lifetime=" + lifetime + ", shape=" + shape.getClass().getSimpleName() + "]";
    }
}
