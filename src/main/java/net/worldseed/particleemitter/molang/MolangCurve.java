package net.worldseed.particleemitter.molang;

import java.util.List;
import java.util.Locale;

/**
 * A Snowstorm/Bedrock curve ({@code particle_effect.curves}). Reading {@code variable.<name>}
 * evaluates the curve at {@code input / horizontal_range}.
 */
public final class MolangCurve {
    public enum Type {
        LINEAR, CATMULL_ROM, BEZIER, BEZIER_CHAIN;

        public static Type of(String s) {
            return switch (s.toLowerCase(Locale.ROOT)) {
                case "catmull_rom" -> CATMULL_ROM;
                case "bezier" -> BEZIER;
                case "bezier_chain" -> BEZIER_CHAIN;
                default -> LINEAR;
            };
        }
    }

    /** One key of a bezier_chain curve. */
    public record ChainKey(double time, MolangExpression leftValue, MolangExpression rightValue,
                           MolangExpression leftSlope, MolangExpression rightSlope) {
    }

    private final Type type;
    private final MolangExpression input;
    private final MolangExpression range;
    private final List<MolangExpression> nodes;
    private final List<ChainKey> chain;

    public MolangCurve(Type type, MolangExpression input, MolangExpression range,
                       List<MolangExpression> nodes, List<ChainKey> chain) {
        this.type = type;
        this.input = input;
        this.range = range;
        this.nodes = List.copyOf(nodes);
        this.chain = List.copyOf(chain);
    }

    public Type type() {
        return type;
    }

    public double evaluate(MolangContext ctx) {
        double r = range.evaluate(ctx);
        double x = input.evaluate(ctx);
        double t = r == 0 ? x : x / r;
        return switch (type) {
            case LINEAR -> linear(ctx, t);
            case CATMULL_ROM -> catmullRom(ctx, t);
            case BEZIER -> bezier(ctx, t);
            case BEZIER_CHAIN -> bezierChain(ctx, t);
        };
    }

    private double node(MolangContext ctx, int i) {
        return nodes.get(i).evaluate(ctx);
    }

    private double linear(MolangContext ctx, double t) {
        int n = nodes.size();
        if (n == 0) return 0;
        if (n == 1) return node(ctx, 0);
        t = clamp01(t) * (n - 1);
        int i = Math.min((int) Math.floor(t), n - 2);
        double f = t - i;
        return lerp(node(ctx, i), node(ctx, i + 1), f);
    }

    private double catmullRom(MolangContext ctx, double t) {
        int n = nodes.size();
        if (n < 4) return linear(ctx, t);
        int segments = n - 3;
        t = clamp01(t) * segments;
        int i = Math.min((int) Math.floor(t), segments - 1);
        double f = t - i;
        double p0 = node(ctx, i), p1 = node(ctx, i + 1), p2 = node(ctx, i + 2), p3 = node(ctx, i + 3);
        double f2 = f * f, f3 = f2 * f;
        return 0.5 * ((2 * p1) + (-p0 + p2) * f + (2 * p0 - 5 * p1 + 4 * p2 - p3) * f2 + (-p0 + 3 * p1 - 3 * p2 + p3) * f3);
    }

    private double bezier(MolangContext ctx, double t) {
        if (nodes.size() < 4) return linear(ctx, t);
        t = clamp01(t);
        return cubic(node(ctx, 0), node(ctx, 1), node(ctx, 2), node(ctx, 3), t);
    }

    private double bezierChain(MolangContext ctx, double t) {
        int n = chain.size();
        if (n == 0) return 0;
        ChainKey first = chain.getFirst();
        if (n == 1 || t <= first.time()) return first.rightValue().evaluate(ctx);
        ChainKey last = chain.getLast();
        if (t >= last.time()) return last.leftValue().evaluate(ctx);
        for (int i = 0; i < n - 1; i++) {
            ChainKey a = chain.get(i), b = chain.get(i + 1);
            if (t >= a.time() && t <= b.time()) {
                double dt = b.time() - a.time();
                double f = dt == 0 ? 0 : (t - a.time()) / dt;
                double v0 = a.rightValue().evaluate(ctx);
                double v3 = b.leftValue().evaluate(ctx);
                double v1 = v0 + a.rightSlope().evaluate(ctx) * dt / 3;
                double v2 = v3 - b.leftSlope().evaluate(ctx) * dt / 3;
                return cubic(v0, v1, v2, v3, f);
            }
        }
        return last.leftValue().evaluate(ctx);
    }

    private static double cubic(double p0, double p1, double p2, double p3, double t) {
        double u = 1 - t;
        return u * u * u * p0 + 3 * u * u * t * p1 + 3 * u * t * t * p2 + t * t * t * p3;
    }

    private static double clamp01(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
