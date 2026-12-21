package net.worldseed.particleemitter.molang;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Molang source into a {@link MolangExpression} tree of small closures.
 * <p>
 * Supported: numbers, {@code true/false}, arithmetic, comparisons, {@code && || !},
 * ternary {@code a ? b : c} and binary conditional {@code a ? b}, null coalescing {@code ??},
 * assignment to {@code variable./v./temp./t.} names, multi-statement programs with {@code ;},
 * {@code return}, {@code loop(count, body)}, {@code break}, {@code continue}, {@code {...}} blocks,
 * {@code query./q.} queries, and the {@code math.*} library (trig in degrees, all 30 Bedrock easings).
 * Identifiers are case-insensitive. Unknown queries, namespaces and functions evaluate to 0
 * and are reported through the warning sink instead of failing the whole effect.
 */
public final class MolangParser {
    private static final int MAX_LOOP_ITERATIONS = 1024;
    private static final Pattern TOKEN = Pattern.compile("(?<number>\\.?\\d[\\d.]*(?:[eE][+-]?\\d+)?)[fF]?"
            + "|(?<name>[\\p{L}_][\\p{L}\\p{Nd}_.]*)"
            + "|(?<string>'[^']*')"
            + "|(?<op>[=!<>]=|&&|\\|\\||\\?\\?|->|[-+*/()?:,;<>!={}\\[\\]])");
    private static final double[] EMPTY_ARGS = new double[0];

    private final String source;
    private final MolangVariables variables;
    private final Consumer<String> warnings;
    private final List<Token> tokens;
    private int pos;
    private boolean usesFlowControl;

    private MolangParser(String source, MolangVariables variables, Consumer<String> warnings) {
        this.source = source;
        this.variables = variables;
        this.warnings = warnings;
        this.tokens = lex(source);
    }

    public static MolangExpression parse(String source, MolangVariables variables) {
        return parse(source, variables, w -> {
        });
    }

    public static MolangExpression parse(String source, MolangVariables variables, Consumer<String> warnings) {
        if (source == null || source.isBlank()) return MolangExpression.ZERO;
        MolangParser parser = new MolangParser(source, variables, warnings);
        MolangExpression program = parser.program(true);
        if (!parser.at(TokenType.EOF)) throw parser.error("unexpected '" + parser.peek().text + "'");
        return program;
    }

    // ------------------------------------------------------------------ lexer

    private enum TokenType {NUMBER, IDENT, OP, EOF}

    private record Token(TokenType type, String text, double number, int offset) {
    }

    private static List<Token> lex(String s) {
        List<Token> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(s);
        for (int i = 0; i < s.length(); ) {
            if (Character.isWhitespace(s.charAt(i))) {
                i++;
                continue;
            }
            if (!m.region(i, s.length()).lookingAt()) {
                throw new MolangException("Unexpected character '" + s.charAt(i) + "' at " + i + " in: " + s);
            }
            if (m.group("number") != null) {
                String text = m.group("number");
                try {
                    out.add(new Token(TokenType.NUMBER, text, Double.parseDouble(text), i));
                } catch (NumberFormatException e) {
                    throw new MolangException("Bad number '" + text + "' at " + i + " in: " + s);
                }
            } else if (m.group("name") != null) {
                out.add(new Token(TokenType.IDENT, m.group().toLowerCase(Locale.ROOT), 0, i));
            } else if (m.group("string") != null) {
                out.add(new Token(TokenType.NUMBER, m.group(), 0, i)); // there are no string operations; it reads as 0
            } else {
                out.add(new Token(TokenType.OP, m.group(), 0, i));
            }
            i = m.end();
        }
        out.add(new Token(TokenType.EOF, "<end>", 0, s.length()));
        return out;
    }

    // ------------------------------------------------------------------ token helpers

    private Token peek() {
        return tokens.get(pos);
    }

    private Token next() {
        return tokens.get(pos++);
    }

    private boolean at(TokenType type) {
        return peek().type == type;
    }

    private boolean atOp(String op) {
        Token t = peek();
        return t.type == TokenType.OP && t.text.equals(op);
    }

    private boolean acceptOp(String op) {
        if (atOp(op)) {
            pos++;
            return true;
        }
        return false;
    }

    private void expectOp(String op) {
        if (!acceptOp(op)) throw error("expected '" + op + "' but found '" + peek().text + "'");
    }

    private MolangException error(String message) {
        return new MolangException("Molang error at " + peek().offset + ": " + message + " in: " + source);
    }

    // ------------------------------------------------------------------ grammar

    private MolangExpression program(boolean root) {
        List<MolangExpression> statements = new ArrayList<>();
        while (!at(TokenType.EOF) && !atOp("}")) {
            if (acceptOp(";")) continue;
            statements.add(expression(0));
            if (!acceptOp(";")) break;
        }
        if (statements.isEmpty()) return MolangExpression.ZERO;
        if (statements.size() == 1 && (!root || !usesFlowControl)) return statements.getFirst();
        MolangExpression[] body = statements.toArray(MolangExpression[]::new);
        boolean flow = root && usesFlowControl;
        return ctx -> {
            if (flow) ctx.resetFlow();
            double last = 0;
            for (MolangExpression stmt : body) {
                last = stmt.evaluate(ctx);
                if (ctx.returning || ctx.breaking || ctx.continuing) break;
            }
            if (flow) {
                if (ctx.returning) last = ctx.returnValue;
                ctx.resetFlow();
            }
            return last;
        };
    }

    private static final int PREC_ASSIGN = 1, PREC_TERNARY = 2, PREC_COALESCE = 3, PREC_OR = 4, PREC_AND = 5,
            PREC_EQUALITY = 6, PREC_COMPARE = 7, PREC_ADD = 8, PREC_MUL = 9;

    private static int precedence(Token t) {
        if (t.type != TokenType.OP) return -1;
        return switch (t.text) {
            case "=" -> PREC_ASSIGN;
            case "?" -> PREC_TERNARY;
            case "??" -> PREC_COALESCE;
            case "||" -> PREC_OR;
            case "&&" -> PREC_AND;
            case "==", "!=" -> PREC_EQUALITY;
            case "<", "<=", ">", ">=" -> PREC_COMPARE;
            case "+", "-" -> PREC_ADD;
            case "*", "/" -> PREC_MUL;
            default -> -1;
        };
    }

    private MolangExpression expression(int minPrec) {
        Node left = unary();
        while (true) {
            Token op = peek();
            int prec = precedence(op);
            if (prec < 0 || prec < minPrec) break;
            next();
            switch (op.text) {
                case "=" -> {
                    if (left.slot < 0) throw error("left side of '=' must be a variable");
                    MolangExpression value = expression(PREC_ASSIGN); // right associative
                    int slot = left.slot;
                    left = new Node(ctx -> {
                        double v = value.evaluate(ctx);
                        ctx.set(slot, v);
                        return v;
                    });
                }
                case "?" -> {
                    MolangExpression cond = left.expr;
                    MolangExpression then = expression(PREC_TERNARY);
                    if (acceptOp(":")) {
                        MolangExpression otherwise = expression(PREC_TERNARY);
                        left = fold(new Node(ctx -> cond.evaluate(ctx) != 0 ? then.evaluate(ctx) : otherwise.evaluate(ctx)), cond, then, otherwise);
                    } else {
                        left = fold(new Node(ctx -> cond.evaluate(ctx) != 0 ? then.evaluate(ctx) : 0), cond, then);
                    }
                }
                case "??" -> {
                    MolangExpression fallback = expression(prec); // right associative: a ?? b ?? c
                    if (left.slot >= 0) {
                        int slot = left.slot;
                        left = new Node(ctx -> ctx.isSet(slot) ? ctx.get(slot) : fallback.evaluate(ctx));
                    } else if (left.queryName != null) {
                        String qn = left.queryName;
                        MolangExpression[] qa = left.queryArgs;
                        left = new Node(ctx -> {
                            double v = evalQueryRaw(ctx, qn, qa);
                            return Double.isNaN(v) ? fallback.evaluate(ctx) : v;
                        });
                    } else if (left.unknown) {
                        left = new Node(fallback);
                    }
                    // any other value is never "null": keep left
                }
                default -> {
                    MolangExpression a = left.expr;
                    MolangExpression b = expression(prec + 1);
                    MolangExpression combined = switch (op.text) {
                        case "+" -> ctx -> a.evaluate(ctx) + b.evaluate(ctx);
                        case "-" -> ctx -> a.evaluate(ctx) - b.evaluate(ctx);
                        case "*" -> ctx -> a.evaluate(ctx) * b.evaluate(ctx);
                        case "/" -> ctx -> {
                            double d = b.evaluate(ctx);
                            return d == 0 ? 0 : a.evaluate(ctx) / d;
                        };
                        case "<" -> ctx -> a.evaluate(ctx) < b.evaluate(ctx) ? 1 : 0;
                        case "<=" -> ctx -> a.evaluate(ctx) <= b.evaluate(ctx) ? 1 : 0;
                        case ">" -> ctx -> a.evaluate(ctx) > b.evaluate(ctx) ? 1 : 0;
                        case ">=" -> ctx -> a.evaluate(ctx) >= b.evaluate(ctx) ? 1 : 0;
                        case "==" -> ctx -> a.evaluate(ctx) == b.evaluate(ctx) ? 1 : 0;
                        case "!=" -> ctx -> a.evaluate(ctx) != b.evaluate(ctx) ? 1 : 0;
                        case "&&" -> ctx -> a.evaluate(ctx) != 0 && b.evaluate(ctx) != 0 ? 1 : 0;
                        case "||" -> ctx -> a.evaluate(ctx) != 0 || b.evaluate(ctx) != 0 ? 1 : 0;
                        default -> throw error("unknown operator " + op.text);
                    };
                    left = fold(new Node(combined), a, b);
                }
            }
        }
        return left.expr;
    }

    /** Wraps an expression and records whether it can be a variable target / null-coalesce source. */
    private record Node(MolangExpression expr, int slot, boolean unknown, @Nullable String queryName,
                        MolangExpression @Nullable [] queryArgs) {
        Node(MolangExpression expr) {
            this(expr, -1, false, null, null);
        }
    }

    private static Node fold(Node node, MolangExpression... parts) {
        for (MolangExpression p : parts) if (!p.isConstant()) return node;
        return new Node(MolangExpression.constant(node.expr.evaluate(null)));
    }

    private Node unary() {
        if (acceptOp("-")) {
            MolangExpression e = unary().expr;
            return fold(new Node(ctx -> -e.evaluate(ctx)), e);
        }
        if (acceptOp("+")) return new Node(unary().expr);
        if (acceptOp("!")) {
            MolangExpression e = unary().expr;
            return fold(new Node(ctx -> e.evaluate(ctx) == 0 ? 1 : 0), e);
        }
        return primary();
    }

    private Node primary() {
        Token t = next();
        switch (t.type) {
            case NUMBER:
                return new Node(MolangExpression.constant(t.number));
            case OP:
                if (t.text.equals("(")) {
                    MolangExpression inner = expression(0);
                    expectOp(")");
                    return new Node(inner);
                }
                if (t.text.equals("{")) {
                    MolangExpression block = program(false);
                    expectOp("}");
                    return new Node(block);
                }
                pos--;
                throw error("unexpected '" + t.text + "'");
            case IDENT:
                return identifier(t.text);
            default:
                pos--;
                throw error("unexpected end of expression");
        }
    }

    private Node identifier(String name) {
        switch (name) {
            case "true":
                return new Node(MolangExpression.ONE);
            case "false":
                return new Node(MolangExpression.ZERO);
            case "return": {
                usesFlowControl = true;
                MolangExpression val = expression(0);
                return new Node(ctx -> {
                    double v = val.evaluate(ctx);
                    ctx.returning = true;
                    ctx.returnValue = v;
                    return v;
                });
            }
            case "break": {
                usesFlowControl = true;
                return new Node(ctx -> {
                    ctx.breaking = true;
                    return 0;
                });
            }
            case "continue": {
                usesFlowControl = true;
                return new Node(ctx -> {
                    ctx.continuing = true;
                    return 0;
                });
            }
            case "loop": {
                usesFlowControl = true;
                expectOp("(");
                MolangExpression countExpr = expression(0);
                expectOp(",");
                MolangExpression bodyExpr = expression(0);
                expectOp(")");
                return new Node(ctx -> {
                    int n = (int) Math.min(MAX_LOOP_ITERATIONS, Math.max(0, Math.floor(countExpr.evaluate(ctx))));
                    double last = 0;
                    for (int i = 0; i < n; i++) {
                        last = bodyExpr.evaluate(ctx);
                        if (ctx.returning) return ctx.returnValue;
                        if (ctx.breaking) {
                            ctx.breaking = false;
                            break;
                        }
                        ctx.continuing = false;
                    }
                    return last;
                });
            }
            default:
                break;
        }
        int dot = name.indexOf('.');
        String ns = dot < 0 ? "" : name.substring(0, dot);
        String member = dot < 0 ? name : name.substring(dot + 1);

        List<MolangExpression> args = null;
        if (acceptOp("(")) {
            args = new ArrayList<>();
            if (!acceptOp(")")) {
                do {
                    args.add(expression(0));
                } while (acceptOp(","));
                expectOp(")");
            }
        }

        switch (ns) {
            case "variable", "v", "temp", "t", "context", "c" -> {
                if (args != null) throw error("variables cannot be called: " + name);
                int slot = variables.slot(member);
                return new Node(ctx -> ctx.get(slot), slot, false, null, null);
            }
            case "math" -> {
                MolangExpression fn = MolangFunctions.resolve(member, args == null ? List.of() : args, warnings, source);
                return new Node(fn);
            }
            case "query", "q" -> {
                boolean builtIn = MolangContext.isBuiltInQuery(member);
                if (!builtIn) {
                    warnings.accept("Unsupported query '" + name + "' (evaluates to 0) in: " + source);
                }
                MolangExpression[] argArr = args == null || args.isEmpty() ? null : args.toArray(MolangExpression[]::new);
                MolangExpression expr = ctx -> {
                    double v = evalQueryRaw(ctx, member, argArr);
                    return Double.isNaN(v) ? 0 : v;
                };
                return new Node(expr, -1, !builtIn, member, argArr);
            }
            default -> {
                warnings.accept("Unknown identifier '" + name + "' (evaluates to 0) in: " + source);
                return new Node(MolangExpression.ZERO, -1, true, null, null);
            }
        }
    }

    private static double evalQueryRaw(MolangContext ctx, String name, MolangExpression[] args) {
        if (args == null) return ctx.resolveQuery(name, EMPTY_ARGS);
        double[] evaluated = new double[args.length];
        for (int i = 0; i < args.length; i++) evaluated[i] = args[i].evaluate(ctx);
        return ctx.resolveQuery(name, evaluated);
    }
}
