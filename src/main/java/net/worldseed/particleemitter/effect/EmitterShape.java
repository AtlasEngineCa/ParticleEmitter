package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import org.jetbrains.annotations.Nullable;

import java.util.random.RandomGenerator;

/**
 * Where new particles appear (emitter-local, before rotation/scale) and their initial direction.
 * Shape expressions are evaluated in the new particle's scope, so they can use
 * {@code variable.particle_random_*} as well as emitter variables.
 */
public sealed interface EmitterShape {
    /** Direction mode; {@code custom} is used when {@code direction} is a vector. */
    enum DirectionMode {OUTWARDS, INWARDS, CUSTOM}

    record Direction(DirectionMode mode, @Nullable Vec3Expression custom) {
        public static final Direction OUTWARDS = new Direction(DirectionMode.OUTWARDS, null);
    }

    /**
     * @param entityHalfExtents half width/height/depth of the attached entity's bounding box (for entity_aabb)
     * @param outPosition       receives the local position
     * @param outDirection      receives the unit direction
     */
    void sample(MolangContext ctx, double[] entityHalfExtents, double[] outPosition, double[] outDirection);

    record Point(Vec3Expression offset, @Nullable Vec3Expression direction) implements EmitterShape {
        @Override
        public void sample(MolangContext ctx, double[] entity, double[] pos, double[] dir) {
            offset.evaluate(ctx, pos);
            if (direction == null) randomUnit(ctx.random(), dir);
            else {
                direction.evaluate(ctx, dir);
                normalizeOrRandom(ctx.random(), dir);
            }
        }
    }

    record Sphere(Vec3Expression offset, MolangExpression radius, boolean surfaceOnly, Direction direction) implements EmitterShape {
        @Override
        public void sample(MolangContext ctx, double[] entity, double[] pos, double[] dir) {
            double[] center = new double[3];
            offset.evaluate(ctx, center);
            double r = radius.evaluate(ctx);
            RandomGenerator rng = ctx.random();
            randomUnit(rng, dir);
            double d = surfaceOnly ? r : r * Math.cbrt(rng.nextDouble());
            for (int i = 0; i < 3; i++) pos[i] = center[i] + dir[i] * d;
            applyDirection(ctx, direction, dir, dir.clone());
        }
    }

    record Box(Vec3Expression offset, Vec3Expression halfDimensions, boolean surfaceOnly, Direction direction) implements EmitterShape {
        @Override
        public void sample(MolangContext ctx, double[] entity, double[] pos, double[] dir) {
            double[] center = new double[3], half = new double[3];
            offset.evaluate(ctx, center);
            halfDimensions.evaluate(ctx, half);
            sampleBox(ctx.random(), center, half, surfaceOnly, pos);
            double[] out = {pos[0] - center[0], pos[1] - center[1], pos[2] - center[2]};
            normalizeOrRandom(ctx.random(), out);
            applyDirection(ctx, direction, dir, out);
        }
    }

    record EntityAabb(boolean surfaceOnly, Direction direction) implements EmitterShape {
        @Override
        public void sample(MolangContext ctx, double[] entity, double[] pos, double[] dir) {
            double[] center = {0, entity[1], 0};
            sampleBox(ctx.random(), center, entity, surfaceOnly, pos);
            double[] out = {pos[0] - center[0], pos[1] - center[1], pos[2] - center[2]};
            normalizeOrRandom(ctx.random(), out);
            applyDirection(ctx, direction, dir, out);
        }
    }

    /**
     * @param planeNormal null means the Y axis
     */
    record Disc(Vec3Expression offset, MolangExpression radius, @Nullable Vec3Expression planeNormal,
                boolean surfaceOnly, Direction direction) implements EmitterShape {
        @Override
        public void sample(MolangContext ctx, double[] entity, double[] pos, double[] dir) {
            double[] center = new double[3];
            offset.evaluate(ctx, center);
            double[] n = {0, 1, 0};
            if (planeNormal != null) {
                planeNormal.evaluate(ctx, n);
                if (!normalize(n)) {
                    n[0] = 0;
                    n[1] = 1;
                    n[2] = 0;
                }
            }
            // Orthonormal basis (u, w) of the plane.
            double[] helper = Math.abs(n[1]) < 0.99 ? new double[]{0, 1, 0} : new double[]{1, 0, 0};
            double[] u = cross(helper, n);
            normalize(u);
            double[] w = cross(n, u);
            RandomGenerator rng = ctx.random();
            double r = radius.evaluate(ctx);
            double angle = rng.nextDouble() * Math.PI * 2;
            double d = surfaceOnly ? r : r * Math.sqrt(rng.nextDouble());
            double cu = Math.cos(angle), cw = Math.sin(angle);
            double[] out = new double[3];
            for (int i = 0; i < 3; i++) {
                out[i] = u[i] * cu + w[i] * cw;
                pos[i] = center[i] + out[i] * d;
            }
            applyDirection(ctx, direction, dir, out);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void sampleBox(RandomGenerator rng, double[] center, double[] half, boolean surfaceOnly, double[] pos) {
        for (int i = 0; i < 3; i++) pos[i] = center[i] + (rng.nextDouble() * 2 - 1) * half[i];
        if (surfaceOnly) {
            int face = rng.nextInt(6);
            int axis = face / 2;
            pos[axis] = center[axis] + (face % 2 == 0 ? -half[axis] : half[axis]);
        }
    }

    private static void applyDirection(MolangContext ctx, Direction direction, double[] dir, double[] outwards) {
        switch (direction.mode()) {
            case OUTWARDS -> System.arraycopy(outwards, 0, dir, 0, 3);
            case INWARDS -> {
                dir[0] = -outwards[0];
                dir[1] = -outwards[1];
                dir[2] = -outwards[2];
            }
            case CUSTOM -> {
                direction.custom().evaluate(ctx, dir);
                normalizeOrRandom(ctx.random(), dir);
            }
        }
    }

    static void randomUnit(RandomGenerator rng, double[] out) {
        double z = rng.nextDouble() * 2 - 1;
        double a = rng.nextDouble() * Math.PI * 2;
        double r = Math.sqrt(1 - z * z);
        out[0] = r * Math.cos(a);
        out[1] = z;
        out[2] = r * Math.sin(a);
    }

    static boolean normalize(double[] v) {
        double len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len < 1e-9 || !Double.isFinite(len)) return false;
        v[0] /= len;
        v[1] /= len;
        v[2] /= len;
        return true;
    }

    static void normalizeOrRandom(RandomGenerator rng, double[] v) {
        if (!normalize(v)) randomUnit(rng, v);
    }

    static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
}
