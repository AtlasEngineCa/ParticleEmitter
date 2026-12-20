package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangExpression;
import org.jetbrains.annotations.Nullable;

/**
 * Particle movement and 2D spin. Speeds are blocks/second, accelerations blocks/second^2,
 * rotations degrees and degrees/second (Bedrock units).
 *
 * @param initialSpeed         scalar speed along the shape's direction (ignored if {@code initialVelocity} is set)
 * @param initialVelocity      explicit velocity vector (array form of {@code particle_initial_speed})
 * @param acceleration         {@code particle_motion_dynamic.linear_acceleration}
 * @param drag                 {@code particle_motion_dynamic.linear_drag_coefficient}
 * @param relativePosition     {@code particle_motion_parametric.relative_position}: position relative to the emitter, overriding simulation
 * @param initialRotation      {@code particle_initial_spin.rotation} (degrees)
 * @param initialRotationRate  {@code particle_initial_spin.rotation_rate} (degrees/second)
 * @param rotationAcceleration {@code particle_motion_dynamic.rotation_acceleration} (degrees/second^2)
 * @param rotationDrag         {@code particle_motion_dynamic.rotation_drag_coefficient}
 * @param parametricDirection  {@code particle_motion_parametric.direction}: explicit direction vector
 * @param parametricRotation   {@code particle_motion_parametric.rotation}: explicit spin angle (degrees)
 */
public record ParticleMotion(
        MolangExpression initialSpeed,
        @Nullable Vec3Expression initialVelocity,
        Vec3Expression acceleration,
        MolangExpression drag,
        @Nullable Vec3Expression relativePosition,
        MolangExpression initialRotation,
        MolangExpression initialRotationRate,
        MolangExpression rotationAcceleration,
        MolangExpression rotationDrag,
        @Nullable Vec3Expression parametricDirection,
        @Nullable MolangExpression parametricRotation
) {
    public static final ParticleMotion NONE = new ParticleMotion(
            MolangExpression.ZERO, null, Vec3Expression.ZERO, MolangExpression.ZERO, null,
            MolangExpression.ZERO, MolangExpression.ZERO, MolangExpression.ZERO, MolangExpression.ZERO, null, null);

    public ParticleMotion(MolangExpression initialSpeed,
                          @Nullable Vec3Expression initialVelocity,
                          Vec3Expression acceleration,
                          MolangExpression drag,
                          @Nullable Vec3Expression relativePosition) {
        this(initialSpeed, initialVelocity, acceleration, drag, relativePosition,
                MolangExpression.ZERO, MolangExpression.ZERO, MolangExpression.ZERO, MolangExpression.ZERO, null, null);
    }

    public boolean dynamic() {
        return !acceleration.isConstantZero() || !(drag.isConstant() && drag.evaluate(null) == 0);
    }

    public boolean dynamicRotation() {
        return !(rotationAcceleration.isConstant() && rotationAcceleration.evaluate(null) == 0)
                || !(rotationDrag.isConstant() && rotationDrag.evaluate(null) == 0);
    }

    public boolean hasSpin() {
        return parametricRotation != null
                || !(initialRotation.isConstant() && initialRotation.evaluate(null) == 0)
                || !(initialRotationRate.isConstant() && initialRotationRate.evaluate(null) == 0)
                || dynamicRotation();
    }
}
