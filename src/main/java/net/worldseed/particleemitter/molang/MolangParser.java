package net.worldseed.particleemitter.molang;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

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

    private enum TokenType {NUMBER, IDENT, STRING, OP, EOF}

    private record Token(TokenType type, String text, double number, int offset) {
    }

    private static List<Token> lex(String s) {
        List<Token> out = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            int start = i;
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                while (i < n && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')
                        && i + 1 < n && (Character.isDigit(s.charAt(i + 1)) || ((s.charAt(i + 1) == '-' || s.charAt(i + 1) == '+') && i + 2 < n && Character.isDigit(s.charAt(i + 2))))) {
                    i += 2;
                    while (i < n && Character.isDigit(s.charAt(i))) i++;
                }
                String text = s.substring(start, i);
                if (i < n && (s.charAt(i) == 'f' || s.charAt(i) == 'F')) i++;
                double value;
                try {
                    value = Double.parseDouble(text);
                } catch (NumberFormatException e) {
                    throw new MolangException("Bad number '" + text + "' at " + start + " in: " + s);
                }
                out.add(new Token(TokenType.NUMBER, text, value, start));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || s.charAt(i) == '.')) i++;
                out.add(new Token(TokenType.IDENT, s.substring(start, i).toLowerCase(Locale.ROOT), 0, start));
                continue;
            }
            if (c == '\'') {
                i++;
                while (i < n && s.charAt(i) != '\'') i++;
                if (i >= n) throw new MolangException("Unterminated string at " + start + " in: " + s);
                out.add(new Token(TokenType.STRING, s.substring(start + 1, i), 0, start));
                i++;
                continue;
            }
            String two = i + 1 < n ? s.substring(i, i + 2) : "";
            switch (two) {
                case "==", "!=", "<=", ">=", "&&", "||", "??", "->" -> {
                    out.add(new Token(TokenType.OP, two, 0, start));
                    i += 2;
                    continue;
                }
                default -> {
                }
            }
            if ("+-*/()?:,;<>!={}[]".indexOf(c) >= 0) {
                out.add(new Token(TokenType.OP, String.valueOf(c), 0, start));
                i++;
                continue;
            }
            throw new MolangException("Unexpected character '" + c + "' at " + i + " in: " + s);
        }
        out.add(new Token(TokenType.EOF, "<end>", 0, n));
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
            statements.add(statement());
            if (!acceptOp(";")) break;
        }
        if (statements.isEmpty()) return MolangExpression.ZERO;
        if (statements.size() == 1 && (!root || !usesFlowControl)) return statements.getFirst();
        MolangExpression[] body = statements.toArray(MolangExpression[]::new);
        if (root && usesFlowControl) {
            return ctx -> {
                ctx.resetFlow();
                double last = 0;
                for (MolangExpression stmt : body) {
                    last = stmt.evaluate(ctx);
                    if (ctx.returning) {
                        double rv = ctx.returnValue;
                        ctx.resetFlow();
                        return rv;
                    }
                    if (ctx.breaking || ctx.continuing) break;
                }
                ctx.resetFlow();
                return last;
            };
        }
        return ctx -> {
            double last = 0;
            for (MolangExpression stmt : body) {
                last = stmt.evaluate(ctx);
                if (ctx.returning || ctx.breaking || ctx.continuing) return last;
            }
            return last;
        };
    }

    private MolangExpression statement() {
        return expression(0);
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
    private static final class Node {
        final MolangExpression expr;
        final int slot;
        final boolean unknown;
        final String queryName;
        final MolangExpression[] queryArgs;

        Node(MolangExpression expr) {
            this(expr, -1, false, null, null);
        }

        Node(MolangExpression expr, int slot, boolean unknown) {
            this(expr, slot, unknown, null, null);
        }

        Node(MolangExpression expr, int slot, boolean unknown, String queryName, MolangExpression[] queryArgs) {
            this.expr = expr;
            this.slot = slot;
            this.unknown = unknown;
            this.queryName = queryName;
            this.queryArgs = queryArgs;
        }
    }

    private static Node fold(Node node, MolangExpression... parts) {
        for (MolangExpression p : parts) if (!p.isConstant()) return node;
        return new Node(MolangExpression.constant(node.expr.evaluate(null)));
    }

    private Node unary() {
        if (acceptOp("-")) {
            MolangExpression e = unaryExpr();
            return fold(new Node(ctx -> -e.evaluate(ctx)), e);
        }
        if (acceptOp("+")) return new Node(unaryExpr());
        if (acceptOp("!")) {
            MolangExpression e = unaryExpr();
            return fold(new Node(ctx -> e.evaluate(ctx) == 0 ? 1 : 0), e);
        }
        return primary();
    }

    private MolangExpression unaryExpr() {
        return unary().expr;
    }

    private Node primary() {
        Token t = next();
        switch (t.type) {
            case NUMBER:
                return new Node(MolangExpression.constant(t.number));
            case STRING:
                return new Node(MolangExpression.ZERO);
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
                MolangExpression bodyExpr = statement();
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
                        if (ctx.continuing) {
                            ctx.continuing = false;
                        }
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
        if (atOp("(")) {
            next();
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
                return new Node(ctx -> ctx.get(slot), slot, false);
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
                return new Node(MolangExpression.ZERO, -1, true);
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
