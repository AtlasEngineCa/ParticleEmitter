package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangContext;
import net.worldseed.particleemitter.molang.MolangExpression;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * {@code minecraft:particle_appearance_billboard}: 2D billboard size, camera-facing / orientation mode,
 * optional directional basis, and static or flipbook UV animation.
 */
public record ParticleBillboard(
        MolangExpression sizeX,
        MolangExpression sizeY,
        FacingMode facingMode,
        DirectionSpec direction,
        @Nullable UvSpec uv
) {
    public static final ParticleBillboard DEFAULT = new ParticleBillboard(
            MolangExpression.constant(0.1),
            MolangExpression.constant(0.1),
            FacingMode.ROTATE_XYZ,
            DirectionSpec.DEFAULT,
            null
    );

    public enum FacingMode {
        ROTATE_XYZ,
        ROTATE_Y,
        LOOKAT_XYZ,
        LOOKAT_Y,
        LOOKAT_DIRECTION,
        DIRECTION_X,
        DIRECTION_Y,
        DIRECTION_Z,
        EMITTER_TRANSFORM_XY,
        EMITTER_TRANSFORM_XZ,
        EMITTER_TRANSFORM_YZ;

        public static FacingMode of(@Nullable String raw) {
            if (raw == null || raw.isBlank()) return ROTATE_XYZ;
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "rotate_y" -> ROTATE_Y;
                case "lookat_xyz" -> LOOKAT_XYZ;
                case "lookat_y" -> LOOKAT_Y;
                case "lookat_direction" -> LOOKAT_DIRECTION;
                case "direction_x" -> DIRECTION_X;
                case "direction_y" -> DIRECTION_Y;
                case "direction_z" -> DIRECTION_Z;
                case "emitter_transform_xy" -> EMITTER_TRANSFORM_XY;
                case "emitter_transform_xz" -> EMITTER_TRANSFORM_XZ;
                case "emitter_transform_yz" -> EMITTER_TRANSFORM_YZ;
                default -> ROTATE_XYZ;
            };
        }

        public boolean isDirectional() {
            return this == DIRECTION_X || this == DIRECTION_Y || this == DIRECTION_Z || this == LOOKAT_DIRECTION;
        }
    }

    public enum DirectionMode {DERIVE_FROM_VELOCITY, CUSTOM_DIRECTION}

    public record DirectionSpec(DirectionMode mode, double minSpeedThreshold, @Nullable Vec3Expression customDirection) {
        public static final DirectionSpec DEFAULT = new DirectionSpec(DirectionMode.DERIVE_FROM_VELOCITY, 0.01, null);
    }

    public record StaticUv(MolangExpression u, MolangExpression v, MolangExpression sizeU, MolangExpression sizeV) {
    }

    /**
     * Snowstorm flipbook animation: starts at {@code (baseU, baseV)}, each frame has pixel size
     * {@code (sizeU, sizeV)} and steps by {@code (stepU, stepV)}.
     */
    public record FlipbookUv(
            MolangExpression baseU,
            MolangExpression baseV,
            double sizeU,
            double sizeV,
            double stepU,
            double stepV,
            double framesPerSecond,
            MolangExpression maxFrame,
            boolean stretchToLifetime,
            boolean loop
    ) {
        /** Computes the 0-based frame index for a particle at the given age/lifetime. */
        public int frameIndex(MolangContext ctx, double age, double lifetime) {
            int max = Math.max(1, (int) Math.round(maxFrame.evaluate(ctx)));
            if (max <= 1) return 0;
            int frame;
            if (stretchToLifetime) {
                double frac = lifetime <= 0 ? 0 : Math.max(0, Math.min(0.999999, age / lifetime));
                frame = (int) Math.floor(frac * max);
            } else {
                double fps = Math.max(0, framesPerSecond);
                frame = (int) Math.floor(Math.max(0, age) * fps);
            }
            if (loop) return Math.floorMod(frame, max);
            return Math.max(0, Math.min(max - 1, frame));
        }

        /** Maximum static frame count if {@code maxFrame} is constant, else 1. */
        public int staticFrameCount() {
            return maxFrame.isConstant() ? Math.max(1, (int) Math.round(maxFrame.evaluate(null))) : 1;
        }
    }

    public record UvSpec(int textureWidth, int textureHeight, @Nullable StaticUv staticUv, @Nullable FlipbookUv flipbook) {
        public boolean isFlipbook() {
            return flipbook != null;
        }
    }
}
