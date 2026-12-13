package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangExpression;

/** How many particles an emitter creates. */
public sealed interface EmitterRate {
    /** {@code minecraft:emitter_rate_instant}: {@code count} particles at the start of every active period. */
    record Instant(MolangExpression count) implements EmitterRate {
    }

    /** {@code minecraft:emitter_rate_steady}: {@code rate} particles per second while at most {@code maxParticles} are alive. */
    record Steady(MolangExpression rate, MolangExpression maxParticles) implements EmitterRate {
    }

    /** {@code minecraft:emitter_rate_manual}: no automatic emission. */
    record Manual(MolangExpression maxParticles) implements EmitterRate {
    }
}
