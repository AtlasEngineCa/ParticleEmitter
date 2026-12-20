package net.worldseed.particleemitter;

import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangException;
import net.worldseed.particleemitter.molang.MolangExpression;
import net.worldseed.particleemitter.molang.MolangParser;
import net.worldseed.particleemitter.molang.MolangVariables;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class MolangTest {
    private final MolangVariables vars = new MolangVariables();
    private final List<String> warnings = new ArrayList<>();

    private double eval(String src, MolangContext ctx) {
        return MolangParser.parse(src, vars, warnings::add).evaluate(ctx);
    }

    private double eval(String src) {
        MolangExpression e = MolangParser.parse(src, vars, warnings::add);
        return e.evaluate(new MolangContext(vars, new SplittableRandom(1)));
    }

    @Test
    void arithmeticAndPrecedence() {
        assertEquals(7, eval("1 + 2 * 3"));
        assertEquals(9, eval("(1 + 2) * 3"));
        assertEquals(-5, eval("-2 - 3"));
        assertEquals(2.5, eval("5 / 2"));
        assertEquals(0, eval("5 / 0"), "division by zero is 0, not NaN/inf");
        assertEquals(0.5, eval(".5"));
        assertEquals(1500, eval("1.5e3"));
        assertEquals(1, eval("1 < 2 && 2 <= 2 && 3 > 2 && 3 >= 3 && 1 == 1 && 1 != 2"));
        assertEquals(1, eval("0 || 2"));
        assertEquals(0, eval("!5"));
    }

    @Test
    void conditionals() {
        assertEquals(3, eval("1 ? 3 : 4"));
        assertEquals(4, eval("0 ? 3 : 4"));
        assertEquals(0, eval("0 ? 3"), "binary conditional yields 0 when false");
        assertEquals(6, eval("1 ? 0 ? 5 : 6 : 7"), "nested ternary is right-associative");
        assertEquals(5, eval("2 > 1 ? 5 : 2 + 3 * 9"));
    }

    @Test
    void constantFolding() {
        assertTrue(MolangParser.parse("math.sin(90) * 2 + (1 ? 3 : 4)", vars).isConstant());
        assertFalse(MolangParser.parse("math.random(0, 1)", vars).isConstant());
        assertFalse(MolangParser.parse("v.x + 1", vars).isConstant());
    }

    @Test
    void variablesAssignmentAndReturn() {
        MolangContext ctx = new MolangContext(vars);
        assertEquals(8, eval("v.a = 3; variable.b = v.a + 1; return v.b * 2;", ctx));
        assertEquals(3, eval("VARIABLE.A", ctx), "names are case-insensitive");
        assertEquals(0, eval("v.never_set", ctx), "unknown variables read as 0");
        assertEquals(4, eval("t.tmp = 4; temp.tmp", ctx));
        assertEquals(2, eval("v.x = v.y = 2; v.x", ctx), "assignment is right-associative");
    }

    @Test
    void nullCoalescing() {
        MolangContext ctx = new MolangContext(vars);
        assertEquals(5, eval("v.radius ?? 5", ctx));
        ctx.setVariable("radius", 2);
        assertEquals(2, eval("v.radius ?? 5", ctx));
        assertEquals(2, eval("variable.radius ?? 1 + 1", ctx));
        assertEquals(7, eval("v.unset_a ?? v.unset_b ?? 7", ctx));
        assertEquals(9, eval("q.something_unknown ?? 9", ctx));
    }

    @Test
    void particleScopeFallsBackToEmitter() {
        MolangContext ctx = new MolangContext(vars);
        int slot = vars.slot("shared");
        int size = ctx.scopeSize();
        ctx.setVariable("shared", 1);
        double[] pv = new double[size];
        boolean[] ps = new boolean[size];
        ctx.enterParticle(pv, ps);
        assertEquals(1, ctx.get(slot));
        eval("v.shared = 5", ctx);
        assertEquals(5, ctx.get(slot));
        ctx.exitParticle();
        assertEquals(1, ctx.get(slot), "particle writes must not leak into the emitter scope");
    }

    @Test
    void mathLibrary() {
        assertEquals(1, eval("math.sin(90)"), 1e-12);
        assertEquals(-1, eval("Math.cos(180)"), 1e-12);
        assertEquals(45, eval("math.atan2(1, 1)"), 1e-12);
        assertEquals(2, eval("math.clamp(5, 0, 2)"));
        assertEquals(3, eval("math.sqrt(9)"));
        assertEquals(8, eval("math.pow(2, 3)"));
        assertEquals(1, eval("math.mod(7, 3)"));
        assertEquals(2.5, eval("math.lerp(0, 10, 0.25)"));
        assertEquals(Math.PI, eval("math.pi"), 1e-12);
        assertEquals(-3, eval("math.trunc(-3.7)"));
        assertEquals(0.5, eval("math.hermite_blend(0.5)"), 1e-12);
        assertEquals(-170, eval("math.min_angle(190)"), 1e-9);
        assertEquals(5, eval("math.ease_in_quad(0, 20, 0.5)"), 1e-12);
        for (int i = 0; i < 200; i++) {
            double r = eval("math.random(2, 3)");
            assertTrue(r >= 2 && r < 3);
            double n = eval("math.random_integer(1, 3)");
            assertTrue(n == 1 || n == 2 || n == 3);
        }
    }

    @Test
    void unknownIdentifiersWarnInsteadOfFailing() {
        assertEquals(0, eval("Mth.random(1, 1.4)"));
        assertEquals(0, eval("math.not_a_function(1)"));
        assertEquals(0, eval("query.not_a_real_query"));
        assertEquals(3, warnings.size(), warnings.toString());
    }

    @Test
    void builtInAndCustomQueries() {
        MolangContext ctx = new MolangContext(vars);
        ctx.setEmitter(MolangVariables.EMITTER_AGE, 2.5);
        ctx.setDeltaTime(0.05);
        ctx.setMotionQueries(3.0, -1.5, true, false);
        assertEquals(2.5, eval("query.anim_time", ctx), 1e-9);
        assertEquals(2.5, eval("q.life_time", ctx), 1e-9);
        assertEquals(0.05, eval("q.delta_time", ctx), 1e-9);
        assertEquals(3.0, eval("q.ground_speed", ctx), 1e-9);
        assertEquals(-1.5, eval("q.vertical_speed", ctx), 1e-9);
        assertEquals(1.0, eval("q.is_in_water", ctx), 1e-9);
        assertEquals(0.0, eval("q.is_on_ground", ctx), 1e-9);
        assertTrue(warnings.isEmpty(), "built-in queries must not warn: " + warnings);

        ctx.setQueryResolver((name, args) -> name.equals("custom_power") ? (args.length > 0 ? args[0] * 10 : 42) : Double.NaN);
        assertEquals(42, eval("q.custom_power", ctx), 1e-9);
        assertEquals(70, eval("q.custom_power(7)", ctx), 1e-9);
        assertEquals(99, eval("q.missing_query ?? 99", ctx), 1e-9);
    }

    @Test
    void loopsBreakContinueAndReturn() {
        MolangContext ctx = new MolangContext(vars);
        assertEquals(15, eval("t.sum = 0; t.i = 0; loop(5, { t.i = t.i + 1; t.sum = t.sum + t.i; }); return t.sum;", ctx), 1e-9);
        assertEquals(6, eval("t.sum = 0; t.i = 0; loop(10, { t.i = t.i + 1; t.i > 3 ? break; t.sum = t.sum + t.i; }); return t.sum;", ctx), 1e-9);
        assertEquals(12, eval("t.sum = 0; t.i = 0; loop(5, { t.i = t.i + 1; t.i == 3 ? continue; t.sum = t.sum + t.i; }); return t.sum;", ctx), 1e-9);
        assertEquals(42, eval("t.i = 0; loop(5, { t.i = t.i + 1; t.i == 2 ? return 42; }); return 0;", ctx), 1e-9);
    }

    @Test
    void allBedrockEasingsAndTan() {
        assertEquals(1.0, eval("math.tan(45)"), 1e-9);
        String[] families = {"quad", "cubic", "quart", "quint", "sine", "expo", "circ", "back", "elastic", "bounce"};
        String[] modes = {"in", "out", "in_out"};
        for (String fam : families) {
            for (String mode : modes) {
                String fn = "math.ease_" + mode + "_" + fam;
                assertEquals(10.0, eval(fn + "(10, 20, 0)"), 1e-6, fn + " at t=0");
                assertEquals(20.0, eval(fn + "(10, 20, 1)"), 1e-6, fn + " at t=1");
                double mid = eval(fn + "(10, 20, 0.5)");
                assertTrue(Double.isFinite(mid), fn + " at t=0.5 finite");
            }
        }
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void syntaxErrorsThrow() {
        assertThrows(MolangException.class, () -> MolangParser.parse("1 +", vars));
        assertThrows(MolangException.class, () -> MolangParser.parse("(1 + 2", vars));
        assertThrows(MolangException.class, () -> MolangParser.parse("3 = 4", vars));
        assertThrows(MolangException.class, () -> MolangParser.parse("1 $ 2", vars));
    }
}
