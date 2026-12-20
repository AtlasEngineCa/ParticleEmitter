package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;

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
                out[0] = out[1] = out[2] = 1;
                if (out.length >= 4) out[3] = 1;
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
            int channels = Math.min(4, out.length);
            double[] a = new double[channels], b = new double[channels];
            lo.getValue().evaluate(ctx, a);
            hi.getValue().evaluate(ctx, b);
            for (int i = 0; i < channels; i++) out[i] = a[i] + (b[i] - a[i]) * f;
        }
    }

    private static double clamp(double v) {
        return Double.isNaN(v) ? 0 : Math.max(0, Math.min(1, v));
    }
}
