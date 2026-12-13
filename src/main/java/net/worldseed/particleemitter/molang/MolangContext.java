package net.worldseed.particleemitter.molang;

import java.util.Arrays;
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
    private final MolangVariables variables;
    private double[] emitterValues;
    private boolean[] emitterSet;
    private double[] particleValues;
    private boolean[] particleSet;
    private RandomGenerator random;
    private int curveDepth;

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
        if (slot < emitterSet.length && emitterSet[slot]) return emitterValues[slot];
        MolangCurve curve = variables.curve(slot);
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
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("variable.")) return name.substring(9);
        if (lower.startsWith("v.")) return name.substring(2);
        return name;
    }
}
