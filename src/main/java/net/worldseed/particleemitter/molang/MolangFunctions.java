package net.worldseed.particleemitter.molang;

import java.util.List;
import java.util.function.Consumer;

/** The {@code math.*} library. Angles are in degrees, as in Bedrock Molang. */
final class MolangFunctions {
    private MolangFunctions() {
    }

    private interface F1 {
        double apply(double a);
    }

    private interface F2 {
        double apply(double a, double b);
    }

    private interface F3 {
        double apply(double a, double b, double c);
    }

    static MolangExpression resolve(String name, List<MolangExpression> args, Consumer<String> warnings, String source) {
        return switch (name) {
            case "pi" -> MolangExpression.constant(Math.PI);
            case "abs" -> f1(args, Math::abs);
            case "sin" -> f1(args, a -> Math.sin(Math.toRadians(a)));
            case "cos" -> f1(args, a -> Math.cos(Math.toRadians(a)));
            case "tan" -> f1(args, a -> Math.tan(Math.toRadians(a)));
            case "asin" -> f1(args, a -> Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, a)))));
            case "acos" -> f1(args, a -> Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a)))));
            case "atan" -> f1(args, a -> Math.toDegrees(Math.atan(a)));
            case "atan2" -> f2(args, (y, x) -> Math.toDegrees(Math.atan2(y, x)));
            case "ceil" -> f1(args, Math::ceil);
            case "floor" -> f1(args, Math::floor);
            case "round" -> f1(args, a -> (double) Math.round(a));
            case "trunc" -> f1(args, a -> a < 0 ? Math.ceil(a) : Math.floor(a));
            case "sqrt" -> f1(args, a -> a < 0 ? 0 : Math.sqrt(a));
            case "exp" -> f1(args, Math::exp);
            case "ln" -> f1(args, Math::log);
            case "sign" -> f1(args, a -> a < 0 ? -1 : 1);
            case "pow" -> f2(args, Math::pow);
            case "max" -> f2(args, Math::max);
            case "min" -> f2(args, Math::min);
            case "mod" -> f2(args, (a, b) -> b == 0 ? 0 : a % b);
            case "copy_sign" -> f2(args, Math::copySign);
            case "min_angle" -> f1(args, a -> {
                double r = a % 360;
                if (r >= 180) r -= 360;
                if (r < -180) r += 360;
                return r;
            });
            case "clamp" -> f3(args, (v, lo, hi) -> Math.max(lo, Math.min(hi, v)));
            case "lerp" -> f3(args, (a, b, t) -> a + (b - a) * t);
            case "inverse_lerp" -> f3(args, (a, b, v) -> a == b ? 0 : (v - a) / (b - a));
            case "lerprotate" -> f3(args, (a, b, t) -> {
                double d = ((b - a) % 360 + 540) % 360 - 180;
                return a + d * t;
            });
            case "hermite_blend" -> f1(args, t -> 3 * t * t - 2 * t * t * t);

            // Complete Bedrock Molang easing suite (all 30 functions, signature: (start, end, t))
            case "ease_in_quad" -> f3e(args, t -> t * t);
            case "ease_out_quad" -> f3e(args, t -> 1 - (1 - t) * (1 - t));
            case "ease_in_out_quad" -> f3e(args, t -> t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2);

            case "ease_in_cubic" -> f3e(args, t -> t * t * t);
            case "ease_out_cubic" -> f3e(args, t -> 1 - Math.pow(1 - t, 3));
            case "ease_in_out_cubic" -> f3e(args, t -> t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2);

            case "ease_in_quart" -> f3e(args, t -> t * t * t * t);
            case "ease_out_quart" -> f3e(args, t -> 1 - Math.pow(1 - t, 4));
            case "ease_in_out_quart" -> f3e(args, t -> t < 0.5 ? 8 * t * t * t * t : 1 - Math.pow(-2 * t + 2, 4) / 2);

            case "ease_in_quint" -> f3e(args, t -> t * t * t * t * t);
            case "ease_out_quint" -> f3e(args, t -> 1 - Math.pow(1 - t, 5));
            case "ease_in_out_quint" -> f3e(args, t -> t < 0.5 ? 16 * t * t * t * t * t : 1 - Math.pow(-2 * t + 2, 5) / 2);

            case "ease_in_sine" -> f3e(args, t -> 1 - Math.cos((t * Math.PI) / 2));
            case "ease_out_sine" -> f3e(args, t -> Math.sin((t * Math.PI) / 2));
            case "ease_in_out_sine" -> f3e(args, t -> -(Math.cos(Math.PI * t) - 1) / 2);

            case "ease_in_expo" -> f3e(args, t -> t == 0 ? 0 : Math.pow(2, 10 * t - 10));
            case "ease_out_expo" -> f3e(args, t -> t == 1 ? 1 : 1 - Math.pow(2, -10 * t));
            case "ease_in_out_expo" -> f3e(args, t -> t == 0 ? 0 : t == 1 ? 1
                    : t < 0.5 ? Math.pow(2, 20 * t - 10) / 2 : (2 - Math.pow(2, -20 * t + 10)) / 2);

            case "ease_in_circ" -> f3e(args, t -> 1 - Math.sqrt(1 - t * t));
            case "ease_out_circ" -> f3e(args, t -> Math.sqrt(1 - Math.pow(t - 1, 2)));
            case "ease_in_out_circ" -> f3e(args, t -> t < 0.5
                    ? (1 - Math.sqrt(1 - Math.pow(2 * t, 2))) / 2
                    : (Math.sqrt(1 - Math.pow(-2 * t + 2, 2)) + 1) / 2);

            case "ease_in_back" -> f3e(args, t -> 2.70158 * t * t * t - 1.70158 * t * t);
            case "ease_out_back" -> f3e(args, t -> 1 + 2.70158 * Math.pow(t - 1, 3) + 1.70158 * Math.pow(t - 1, 2));
            case "ease_in_out_back" -> f3e(args, t -> {
                double c2 = 1.70158 * 1.525;
                return t < 0.5
                        ? (Math.pow(2 * t, 2) * ((c2 + 1) * 2 * t - c2)) / 2
                        : (Math.pow(2 * t - 2, 2) * ((c2 + 1) * (t * 2 - 2) + c2) + 2) / 2;
            });

            case "ease_in_elastic" -> f3e(args, t -> t <= 0 ? 0 : t >= 1 ? 1
                    : -Math.pow(2, 10 * t - 10) * Math.sin((t * 10 - 10.75) * (2 * Math.PI / 3)));
            case "ease_out_elastic" -> f3e(args, t -> t <= 0 ? 0 : t >= 1 ? 1
                    : Math.pow(2, -10 * t) * Math.sin((t * 10 - 0.75) * (2 * Math.PI / 3)) + 1);
            case "ease_in_out_elastic" -> f3e(args, t -> {
                if (t <= 0) return 0;
                if (t >= 1) return 1;
                double c5 = (2 * Math.PI) / 4.5;
                return t < 0.5
                        ? -(Math.pow(2, 20 * t - 10) * Math.sin((20 * t - 11.125) * c5)) / 2
                        : (Math.pow(2, -20 * t + 10) * Math.sin((20 * t - 11.125) * c5)) / 2 + 1;
            });

            case "ease_in_bounce" -> f3e(args, t -> 1 - easeOutBounce(1 - t));
            case "ease_out_bounce" -> f3e(args, MolangFunctions::easeOutBounce);
            case "ease_in_out_bounce" -> f3e(args, t -> t < 0.5
                    ? (1 - easeOutBounce(1 - 2 * t)) / 2
                    : (1 + easeOutBounce(2 * t - 1)) / 2);

            case "random" -> {
                MolangExpression lo = arg(args, 0), hi = arg(args, 1);
                yield ctx -> {
                    double a = lo.evaluate(ctx), b = hi.evaluate(ctx);
                    return a + ctx.random().nextDouble() * (b - a);
                };
            }
            case "random_integer" -> {
                MolangExpression lo = arg(args, 0), hi = arg(args, 1);
                yield ctx -> {
                    long a = Math.round(lo.evaluate(ctx)), b = Math.round(hi.evaluate(ctx));
                    if (b < a) {
                        long tmp = a;
                        a = b;
                        b = tmp;
                    }
                    return a + ctx.random().nextLong(b - a + 1);
                };
            }
            case "die_roll", "die_roll_integer" -> {
                boolean integer = name.equals("die_roll_integer");
                MolangExpression count = arg(args, 0), lo = arg(args, 1), hi = arg(args, 2);
                yield ctx -> {
                    int n = (int) Math.min(256, Math.max(0, count.evaluate(ctx)));
                    double a = lo.evaluate(ctx), b = hi.evaluate(ctx), sum = 0;
                    for (int i = 0; i < n; i++) {
                        sum += integer
                                ? Math.round(a) + ctx.random().nextLong(Math.max(1, Math.round(b) - Math.round(a) + 1))
                                : a + ctx.random().nextDouble() * (b - a);
                    }
                    return sum;
                };
            }
            default -> {
                warnings.accept("Unknown function 'math." + name + "' (evaluates to 0) in: " + source);
                yield MolangExpression.ZERO;
            }
        };
    }

    private static double easeOutBounce(double x) {
        double n1 = 7.5625, d1 = 2.75;
        if (x < 1 / d1) return n1 * x * x;
        if (x < 2 / d1) {
            x -= 1.5 / d1;
            return n1 * x * x + 0.75;
        }
        if (x < 2.5 / d1) {
            x -= 2.25 / d1;
            return n1 * x * x + 0.9375;
        }
        x -= 2.625 / d1;
        return n1 * x * x + 0.984375;
    }

    private static MolangExpression arg(List<MolangExpression> args, int i) {
        return i < args.size() ? args.get(i) : MolangExpression.ZERO;
    }

    private static MolangExpression f1(List<MolangExpression> args, F1 f) {
        MolangExpression a = arg(args, 0);
        if (a.isConstant()) return MolangExpression.constant(f.apply(a.evaluate(null)));
        return ctx -> f.apply(a.evaluate(ctx));
    }

    private static MolangExpression f2(List<MolangExpression> args, F2 f) {
        MolangExpression a = arg(args, 0), b = arg(args, 1);
        if (a.isConstant() && b.isConstant()) return MolangExpression.constant(f.apply(a.evaluate(null), b.evaluate(null)));
        return ctx -> f.apply(a.evaluate(ctx), b.evaluate(ctx));
    }

    private static MolangExpression f3(List<MolangExpression> args, F3 f) {
        MolangExpression a = arg(args, 0), b = arg(args, 1), c = arg(args, 2);
        if (a.isConstant() && b.isConstant() && c.isConstant())
            return MolangExpression.constant(f.apply(a.evaluate(null), b.evaluate(null), c.evaluate(null)));
        return ctx -> f.apply(a.evaluate(ctx), b.evaluate(ctx), c.evaluate(ctx));
    }

    /** Bedrock easing functions take (start, end, t). */
    private static MolangExpression f3e(List<MolangExpression> args, F1 ease) {
        return f3(args, (start, end, t) -> start + (end - start) * ease.apply(Math.max(0, Math.min(1, t))));
    }
}
