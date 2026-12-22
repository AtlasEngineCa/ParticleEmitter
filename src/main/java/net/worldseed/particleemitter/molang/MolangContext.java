package net.worldseed.particleemitter.molang;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

/**
 * Evaluation state: the emitter's variable scope and, while a particle is being processed,
 * that particle's own scope. Reads fall back particle -> emitter -> curve -> 0; writes go to
 * the innermost active scope (Bedrock semantics: particle expressions create particle-local
 * variables).
 * <p>
 * Not thread-safe; one context belongs to one emitter instance.
 */
public final class MolangContext {
    /** Resolves custom {@code query.*} / {@code q.*} calls. Return {@link Double#NaN} if unknown. */
    @FunctionalInterface
    public interface QueryResolver {
        double resolve(String name, double[] args);
    }

    private final MolangVariables variables;
    private double[] emitterValues;
    private boolean[] emitterSet;
    private double[] particleValues;
    private boolean[] particleSet;
    private RandomGenerator random;
    private @Nullable QueryResolver queryResolver;
    private int curveDepth;
    private boolean emitterRead;

    // control-flow flags for multi-statement programs and loop()
    boolean returning;
    double returnValue;
    boolean breaking;
    boolean continuing;

    // query state, set by whoever owns the context
    private double deltaTime = 0.05;
    private double groundSpeed;
    private double verticalSpeed;
    private boolean inWater;
    private boolean onGround;

    public MolangContext(MolangVariables variables) {
        this(variables, new SplittableRandom());
    }

    public MolangContext(MolangVariables variables, RandomGenerator random) {
        this.variables = variables;
        this.emitterValues = new double[variables.size()];
        this.emitterSet = new boolean[variables.size()];
        this.random = random;
    }

    public MolangVariables variables() {
        return variables;
    }

    public RandomGenerator random() {
        return random;
    }

    public void setRandom(RandomGenerator random) {
        this.random = random;
    }

    public void setQueryResolver(@Nullable QueryResolver resolver) {
        this.queryResolver = resolver;
    }

    public @Nullable QueryResolver queryResolver() {
        return queryResolver;
    }

    public void setDeltaTime(double deltaTime) {
        this.deltaTime = deltaTime;
    }

    public void setMotionQueries(double groundSpeed, double verticalSpeed, boolean inWater, boolean onGround) {
        this.groundSpeed = groundSpeed;
        this.verticalSpeed = verticalSpeed;
        this.inWater = inWater;
        this.onGround = onGround;
    }

    /** Evaluates a {@code query.*} / {@code q.*} name; returns {@code Double.NaN} if not resolved. */
    public double resolveQuery(String name, double[] args) {
        emitterRead = true;
        if (queryResolver != null) {
            double v = queryResolver.resolve(name, args);
            if (!Double.isNaN(v)) return v;
        }
        return switch (name) {
            case "life_time", "anim_time", "actor_life_time", "time" ->
                    inParticle() ? get(MolangVariables.PARTICLE_AGE) : get(MolangVariables.EMITTER_AGE);
            case "delta_time" -> deltaTime;
            case "ground_speed" -> groundSpeed;
            case "vertical_speed" -> verticalSpeed;
            case "is_in_water" -> inWater ? 1.0 : 0.0;
            case "is_on_ground" -> onGround ? 1.0 : 0.0;
            default -> Double.NaN;
        };
    }

    public static boolean isBuiltInQuery(String name) {
        return switch (name) {
            case "life_time", "anim_time", "actor_life_time", "time",
                 "delta_time", "ground_speed", "vertical_speed",
                 "is_in_water", "is_on_ground" -> true;
            default -> false;
        };
    }

    /** Starts noting whether what is evaluated from here on depends on anything but the particle: see {@link #emitterRead}. */
    public void watchEmitter() {
        emitterRead = false;
    }

    /** True if an expression has read an emitter variable, an unset one or a query since {@link #watchEmitter}. */
    public boolean emitterRead() {
        return emitterRead;
    }

    void resetFlow() {
        returning = false;
        breaking = false;
        continuing = false;
        returnValue = 0;
    }

    private void ensure(int slot) {
        if (slot >= emitterValues.length) {
            int n = Math.max(slot + 1, variables.size());
            emitterValues = Arrays.copyOf(emitterValues, n);
            emitterSet = Arrays.copyOf(emitterSet, n);
        }
    }

    /** Enter a particle scope. The arrays are owned by the particle and must have {@link #scopeSize()} entries. */
    public void enterParticle(double[] values, boolean[] set) {
        this.particleValues = values;
        this.particleSet = set;
    }

    public void exitParticle() {
        this.particleValues = null;
        this.particleSet = null;
    }

    public boolean inParticle() {
        return particleValues != null;
    }

    public int scopeSize() {
        return Math.max(variables.size(), emitterValues.length);
    }

    public double get(int slot) {
        if (particleSet != null && slot < particleSet.length && particleSet[slot]) return particleValues[slot];
        MolangCurve curve = variables.curve(slot);
        if (slot < emitterSet.length && emitterSet[slot]) {
            emitterRead = true;
            return emitterValues[slot];
        }
        emitterRead |= curve == null;
        if (curve != null && curveDepth < 8) {
            curveDepth++;
            try {
                return curve.evaluate(this);
            } finally {
                curveDepth--;
            }
        }
        return 0;
    }

    public boolean isSet(int slot) {
        if (particleSet != null && slot < particleSet.length && particleSet[slot]) return true;
        emitterRead = true;
        if (slot < emitterSet.length && emitterSet[slot]) return true;
        return variables.curve(slot) != null;
    }

    /** Write to the innermost scope. */
    public void set(int slot, double value) {
        if (particleSet != null && slot < particleSet.length) {
            particleValues[slot] = value;
            particleSet[slot] = true;
        } else {
            setEmitter(slot, value);
        }
    }

    /** Write to the emitter scope regardless of the active particle. */
    public void setEmitter(int slot, double value) {
        if (slot < 0) return;
        ensure(slot);
        emitterValues[slot] = value;
        emitterSet[slot] = true;
    }

    public void unsetEmitter(int slot) {
        if (slot >= 0 && slot < emitterSet.length) emitterSet[slot] = false;
    }

    /** Set a user variable by name ("radius" or "variable.radius"); ignored if no expression uses it. */
    public void setVariable(String name, double value) {
        int slot = variables.find(stripPrefix(name));
        if (slot >= 0) setEmitter(slot, value);
    }

    public double getVariable(String name) {
        int slot = variables.find(stripPrefix(name));
        return slot < 0 ? 0 : get(slot);
    }

    public static String stripPrefix(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.startsWith("variable.")) return name.substring(9);
        if (lower.startsWith("v.")) return name.substring(2);
        return name;
    }
}
