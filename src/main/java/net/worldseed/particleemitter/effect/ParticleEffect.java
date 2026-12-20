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
import java.util.Map;
import java.util.Set;

/**
 * An immutable, parsed Snowstorm ({@code .particle.json}) effect. Play it with
 * {@link net.worldseed.particleemitter.runtime.ParticleEffects}; every play gets its own emitter state,
 * so one definition can run any number of times concurrently.
 */
public final class ParticleEffect {
    private final String identifier;
    private final String formatVersion;
    private final RenderParameters renderParameters;
    private final MolangVariables variables;
    private final List<String> warnings;

    private final LocalSpace localSpace;
    private final MolangExpression emitterCreation;
    private final MolangExpression emitterUpdate;
    private final EmitterRate rate;
    private final EmitterLifetime lifetime;
    private final EmitterShape shape;
    private final ParticleEvent.EmitterEvents emitterEvents;

    private final MolangExpression particleCreation;
    private final MolangExpression particleUpdate;
    private final MolangExpression particleRender;
    private final @Nullable MolangExpression particleMaxLifetime;
    private final @Nullable MolangExpression particleExpiration;
    private final ParticleEvent.ParticleEvents particleEvents;
    private final Set<String> expireIfInBlocks;
    private final Set<String> expireIfNotInBlocks;
    private final @Nullable ParticleKillPlane killPlane;
    private final ParticleMotion motion;
    private final @Nullable ParticleCollision collision;
    private final ParticleBillboard billboard;
    private final ParticleTint tint;
    private final boolean lit;
    private final Map<String, ParticleEvent.Action> events;
    private final RenderSettings render;
    private final boolean usesColorVariables;
    private final @Nullable MolangExpression altWhen;

    ParticleEffect(String identifier, String formatVersion, RenderParameters renderParameters,
                   MolangVariables variables, List<String> warnings, LocalSpace localSpace,
                   MolangExpression emitterCreation, MolangExpression emitterUpdate, EmitterRate rate,
                   EmitterLifetime lifetime, EmitterShape shape, ParticleEvent.EmitterEvents emitterEvents,
                   MolangExpression particleCreation, MolangExpression particleUpdate, MolangExpression particleRender,
                   @Nullable MolangExpression particleMaxLifetime, @Nullable MolangExpression particleExpiration,
                   ParticleEvent.ParticleEvents particleEvents, Set<String> expireIfInBlocks,
                   Set<String> expireIfNotInBlocks, @Nullable ParticleKillPlane killPlane,
                   ParticleMotion motion, @Nullable ParticleCollision collision,
                   ParticleBillboard billboard, ParticleTint tint, boolean lit,
                   Map<String, ParticleEvent.Action> events, RenderSettings render,
                   @Nullable MolangExpression altWhen) {
        this.identifier = identifier;
        this.formatVersion = formatVersion;
        this.renderParameters = renderParameters;
        this.variables = variables;
        this.warnings = List.copyOf(warnings);
        this.localSpace = localSpace;
        this.emitterCreation = emitterCreation;
        this.emitterUpdate = emitterUpdate;
        this.rate = rate;
        this.lifetime = lifetime;
        this.shape = shape;
        this.emitterEvents = emitterEvents;
        this.particleCreation = particleCreation;
        this.particleUpdate = particleUpdate;
        this.particleRender = particleRender;
        this.particleMaxLifetime = particleMaxLifetime;
        this.particleExpiration = particleExpiration;
        this.particleEvents = particleEvents;
        this.expireIfInBlocks = Set.copyOf(expireIfInBlocks);
        this.expireIfNotInBlocks = Set.copyOf(expireIfNotInBlocks);
        this.killPlane = killPlane;
        this.motion = motion;
        this.collision = collision;
        this.billboard = billboard;
        this.tint = tint;
        this.lit = lit;
        this.events = Map.copyOf(events);
        this.render = render;
        this.altWhen = altWhen;
        this.usesColorVariables = variables.find("color_r") >= 0
                || variables.find("color_g") >= 0
                || variables.find("color_b") >= 0
                || variables.find("color_a") >= 0;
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
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parse(reader);
        }
    }

    public String identifier() {
        return identifier;
    }

    public String formatVersion() {
        return formatVersion;
    }

    public RenderParameters renderParameters() {
        return renderParameters;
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

    public ParticleEvent.EmitterEvents emitterEvents() {
        return emitterEvents;
    }

    public MolangExpression particleCreation() {
        return particleCreation;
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

    public ParticleEvent.ParticleEvents particleEvents() {
        return particleEvents;
    }

    public Set<String> expireIfInBlocks() {
        return expireIfInBlocks;
    }

    public Set<String> expireIfNotInBlocks() {
        return expireIfNotInBlocks;
    }

    public @Nullable ParticleKillPlane killPlane() {
        return killPlane;
    }

    public ParticleMotion motion() {
        return motion;
    }

    public @Nullable ParticleCollision collision() {
        return collision;
    }

    public ParticleBillboard billboard() {
        return billboard;
    }

    public ParticleTint tint() {
        return tint;
    }

    /** True if {@code minecraft:particle_appearance_lighting} is present (particles use world light instead of full-bright). */
    public boolean lit() {
        return lit;
    }

    public Map<String, ParticleEvent.Action> events() {
        return events;
    }

    /** Billboard half-width (Bedrock units); maps to dust scale. */
    public MolangExpression size() {
        return billboard.sizeX();
    }

    public RenderSettings render() {
        return render;
    }

    /** Per-particle selector for {@link RenderSettings#altParticle()}; null if the effect uses one particle. */
    public @Nullable MolangExpression altWhen() {
        return altWhen;
    }

    /** True if the effect reads {@code variable.color_r/g/b/a}; colour overrides then flow through those variables. */
    public boolean usesColorVariables() {
        return usesColorVariables;
    }

    @Override
    public String toString() {
        return "ParticleEffect[" + identifier + ", rate=" + rate + ", lifetime=" + lifetime + ", shape=" + shape.getClass().getSimpleName() + "]";
    }
}
