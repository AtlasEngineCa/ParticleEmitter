package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangExpression;

/** When an emitter is active. Times are seconds. */
public sealed interface EmitterLifetime {
    /** Active for {@code activeTime}, then finishes once its particles have died. */
    record Once(MolangExpression activeTime) implements EmitterLifetime {
    }

    /** Active for {@code activeTime}, asleep for {@code sleepTime}, repeat until stopped. */
    record Looping(MolangExpression activeTime, MolangExpression sleepTime) implements EmitterLifetime {
    }

    /** Active while {@code activation != 0}; finishes when {@code expiration != 0}. */
    record Expression(MolangExpression activation, MolangExpression expiration) implements EmitterLifetime {
    }
}
