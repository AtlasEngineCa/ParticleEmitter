package net.worldseed.particleemitter.molang;

/**
 * A compiled Molang expression. Evaluation never throws for well-formed input:
 * unknown variables read as 0, division by zero follows IEEE rules and the
 * runtime sanitises non-finite results before they reach the network.
 */
@FunctionalInterface
public interface MolangExpression {
    MolangExpression ZERO = constant(0);
    MolangExpression ONE = constant(1);

    double evaluate(MolangContext context);

    /** True if this expression always returns the same value (no variables, no randomness). */
    default boolean isConstant() {
        return false;
    }

    static MolangExpression constant(double value) {
        return new Constant(value);
    }

    record Constant(double value) implements MolangExpression {
        @Override
        public double evaluate(MolangContext context) {
            return value;
        }

        @Override
        public boolean isConstant() {
            return true;
        }
    }
}
