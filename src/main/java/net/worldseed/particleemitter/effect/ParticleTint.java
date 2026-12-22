package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/** {@code minecraft:particle_appearance_tinting}. Channels are 0..1 (RGBA). */
public sealed interface ParticleTint {
    ParticleTint WHITE = new Solid(MolangExpression.ONE, MolangExpression.ONE, MolangExpression.ONE, MolangExpression.ONE);

    /**
     * Writes r, g, b (and a if {@code out.length >= 4}), clamped to 0..1, into {@code out}.
     */
    void evaluate(MolangContext ctx, double[] out);

    record Solid(MolangExpression r, MolangExpression g, MolangExpression b, MolangExpression a) implements ParticleTint {
        public Solid(MolangExpression r, MolangExpression g, MolangExpression b) {
            this(r, g, b, MolangExpression.ONE);
        }

        @Override
        public void evaluate(MolangContext ctx, double[] out) {
            out[0] = clamp(r.evaluate(ctx));
            out[1] = clamp(g.evaluate(ctx));
            out[2] = clamp(b.evaluate(ctx));
            if (out.length >= 4) out[3] = clamp(a.evaluate(ctx));
        }
    }

    /** A gradient sampled at {@code interpolant}; keys are gradient positions. */
    record Gradient(MolangExpression interpolant, TreeMap<Double, Solid> stops) implements ParticleTint {
        @Override
        public void evaluate(MolangContext ctx, double[] out) {
            if (stops.isEmpty()) {
                Arrays.fill(out, 1);
                return;
            }
            double t = interpolant.evaluate(ctx);
            Map.Entry<Double, Solid> lo = stops.floorEntry(t), hi = stops.ceilingEntry(t);
            if (lo == null) {
                hi.getValue().evaluate(ctx, out);
                return;
            }
            if (hi == null || hi.getKey().equals(lo.getKey())) {
                lo.getValue().evaluate(ctx, out);
                return;
            }
            double f = (t - lo.getKey()) / (hi.getKey() - lo.getKey());
            Solid a = lo.getValue(), b = hi.getValue();
            out[0] = mix(a.r, b.r, f, ctx);
            out[1] = mix(a.g, b.g, f, ctx);
            out[2] = mix(a.b, b.b, f, ctx);
            if (out.length >= 4) out[3] = mix(a.a, b.a, f, ctx);
        }
    }

    private static double mix(MolangExpression a, MolangExpression b, double f, MolangContext ctx) {
        double from = clamp(a.evaluate(ctx));
        return from + (clamp(b.evaluate(ctx)) - from) * f;
    }

    private static double clamp(double v) {
        return Double.isNaN(v) ? 0 : Math.max(0, Math.min(1, v));
    }
}
