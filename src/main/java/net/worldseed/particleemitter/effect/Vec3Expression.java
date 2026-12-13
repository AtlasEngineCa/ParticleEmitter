package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;

/** Three Molang expressions forming a vector. */
public record Vec3Expression(MolangExpression x, MolangExpression y, MolangExpression z) {
    public static final Vec3Expression ZERO = new Vec3Expression(MolangExpression.ZERO, MolangExpression.ZERO, MolangExpression.ZERO);

    public void evaluate(MolangContext ctx, double[] out) {
        out[0] = x.evaluate(ctx);
        out[1] = y.evaluate(ctx);
        out[2] = z.evaluate(ctx);
    }

    public boolean isConstantZero() {
        return isZero(x) && isZero(y) && isZero(z);
    }

    private static boolean isZero(MolangExpression e) {
        return e.isConstant() && e.evaluate(null) == 0;
    }
}
