package net.worldseed.particleemitter.molang;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Maps Molang variable names ({@code variable.x}, {@code v.x}, {@code temp.x}) to dense slots so
 * evaluation is an array lookup. One registry is shared by every expression of an effect.
 * <p>
 * The first slots are the built-in Snowstorm/Bedrock variables, which the runtime writes.
 */
public final class MolangVariables {
    public static final int EMITTER_AGE = 0;
    public static final int EMITTER_LIFETIME = 1;
    public static final int EMITTER_RANDOM_1 = 2;
    public static final int EMITTER_RANDOM_2 = 3;
    public static final int EMITTER_RANDOM_3 = 4;
    public static final int EMITTER_RANDOM_4 = 5;
    public static final int PARTICLE_AGE = 6;
    public static final int PARTICLE_LIFETIME = 7;
    public static final int PARTICLE_RANDOM_1 = 8;
    public static final int PARTICLE_RANDOM_2 = 9;
    public static final int PARTICLE_RANDOM_3 = 10;
    public static final int PARTICLE_RANDOM_4 = 11;
    public static final int PARTICLE_COUNT = 12;
    public static final int PARTICLE_BOUNCES = 13;
    public static final int PARTICLE_SPEED = 14;

    private static final String[] BUILT_INS = {
            "emitter_age", "emitter_lifetime",
            "emitter_random_1", "emitter_random_2", "emitter_random_3", "emitter_random_4",
            "particle_age", "particle_lifetime",
            "particle_random_1", "particle_random_2", "particle_random_3", "particle_random_4",
            "particle_count", "particle_bounces", "particle_speed"
    };

    private final Map<String, Integer> slots = new LinkedHashMap<>();
    private MolangCurve[] curves = new MolangCurve[0];

    public MolangVariables() {
        for (String name : BUILT_INS) slot(name);
    }

    /** Returns the slot for a name, creating it if needed. Names are case-insensitive. */
    public int slot(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        Integer existing = slots.get(key);
        if (existing != null) return existing;
        int id = slots.size();
        slots.put(key, id);
        return id;
    }

    /** Returns the slot for a name or -1 if no expression of this effect references it. */
    public int find(String name) {
        Integer id = slots.get(name.toLowerCase(Locale.ROOT));
        return id == null ? -1 : id;
    }

    public int size() {
        return slots.size();
    }

    public Map<String, Integer> names() {
        return Collections.unmodifiableMap(slots);
    }

    public void bindCurve(String name, MolangCurve curve) {
        int id = slot(name);
        if (curves.length <= id) curves = java.util.Arrays.copyOf(curves, Math.max(id + 1, size()));
        curves[id] = curve;
    }

    MolangCurve curve(int slot) {
        return slot < curves.length ? curves[slot] : null;
    }

    public static boolean isBuiltIn(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        for (String b : BUILT_INS) if (b.equals(key)) return true;
        return false;
    }
}
