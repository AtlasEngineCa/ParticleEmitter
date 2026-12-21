package net.worldseed.particleemitter.molang;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;

/** The {@code math.*} library. Angles are in degrees, as in Bedrock Molang. */
final class MolangFunctions {
    private MolangFunctions() {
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
            case "asin" -> f1(args, a -> Math.toDegrees(Math.asin(Math.clamp(a, -1, 1))));
            case "acos" -> f1(args, a -> Math.toDegrees(Math.acos(Math.clamp(a, -1, 1))));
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
                if (name.startsWith("ease_")) {
                    DoubleUnaryOperator ease = easing(name.substring(5));
                    // Bedrock easing functions take (start, end, t).
                    if (ease != null) yield f3(args, (start, end, t) -> start + (end - start) * ease.applyAsDouble(Math.clamp(t, 0, 1)));
                }
                warnings.accept("Unknown function 'math." + name + "' (evaluates to 0) in: " + source);
                yield MolangExpression.ZERO;
            }
        };
    }

    /** {@code in_<curve>}, {@code out_<curve>} (the curve reversed) or {@code in_out_<curve>} (half of each); null if unknown. */
    private static @Nullable DoubleUnaryOperator easing(String name) {
        if (name.startsWith("in_out_")) {
            DoubleUnaryOperator in = switch (name) {
                case "in_out_back" -> t -> back(t, 1.70158 * 1.525);
                case "in_out_elastic" -> t -> elastic(t, 11.125 / 10, 4.5);
                default -> easeIn(name.substring(7));
            };
            return in == null ? null : t -> t < 0.5 ? in.applyAsDouble(2 * t) / 2 : 1 - in.applyAsDouble(2 - 2 * t) / 2;
        }
        if (name.startsWith("in_")) return easeIn(name.substring(3));
        DoubleUnaryOperator in = name.startsWith("out_") ? easeIn(name.substring(4)) : null;
        return in == null ? null : t -> 1 - in.applyAsDouble(1 - t);
    }

    private static @Nullable DoubleUnaryOperator easeIn(String curve) {
        return switch (curve) {
            case "quad" -> t -> t * t;
            case "cubic" -> t -> t * t * t;
            case "quart" -> t -> t * t * t * t;
            case "quint" -> t -> t * t * t * t * t;
            case "sine" -> t -> 1 - Math.cos(t * Math.PI / 2);
            case "expo" -> t -> t == 0 ? 0 : Math.pow(2, 10 * t - 10);
            case "circ" -> t -> 1 - Math.sqrt(1 - t * t);
            case "back" -> t -> back(t, 1.70158);
            case "elastic" -> t -> elastic(t, 10.75 / 10, 3);
            case "bounce" -> t -> 1 - bounceOut(1 - t);
            default -> null;
        };
    }

    private static double back(double t, double overshoot) {
        return (overshoot + 1) * t * t * t - overshoot * t * t;
    }

    private static double elastic(double t, double shift, double period) {
        if (t <= 0 || t >= 1) return t;
        return -Math.pow(2, 10 * t - 10) * Math.sin((t - shift) * 10 * 2 * Math.PI / period);
    }

    private static double bounceOut(double t) {
        double x = t * 2.75;
        if (x < 1) return 7.5625 * t * t;
        double middle = x < 2 ? 1.5 : x < 2.5 ? 2.25 : 2.625;
        double floor = x < 2 ? 0.75 : x < 2.5 ? 0.9375 : 0.984375;
        t -= middle / 2.75;
        return 7.5625 * t * t + floor;
    }

    private static MolangExpression arg(List<MolangExpression> args, int i) {
        return i < args.size() ? args.get(i) : MolangExpression.ZERO;
    }

    private static MolangExpression f1(List<MolangExpression> args, DoubleUnaryOperator f) {
        MolangExpression a = arg(args, 0);
        if (a.isConstant()) return MolangExpression.constant(f.applyAsDouble(a.evaluate(null)));
        return ctx -> f.applyAsDouble(a.evaluate(ctx));
    }

    private static MolangExpression f2(List<MolangExpression> args, DoubleBinaryOperator f) {
        MolangExpression a = arg(args, 0), b = arg(args, 1);
        if (a.isConstant() && b.isConstant()) return MolangExpression.constant(f.applyAsDouble(a.evaluate(null), b.evaluate(null)));
        return ctx -> f.applyAsDouble(a.evaluate(ctx), b.evaluate(ctx));
    }

    private static MolangExpression f3(List<MolangExpression> args, F3 f) {
        MolangExpression a = arg(args, 0), b = arg(args, 1), c = arg(args, 2);
        if (a.isConstant() && b.isConstant() && c.isConstant())
            return MolangExpression.constant(f.apply(a.evaluate(null), b.evaluate(null), c.evaluate(null)));
        return ctx -> f.apply(a.evaluate(ctx), b.evaluate(ctx), c.evaluate(ctx));
    }
}
