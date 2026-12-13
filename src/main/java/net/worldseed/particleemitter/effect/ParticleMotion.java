package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangExpression;
import org.jetbrains.annotations.Nullable;

/**
 * Particle movement. Speeds are blocks/second, accelerations blocks/second^2 (Bedrock units).
 *
 * @param initialSpeed       scalar speed along the shape's direction (ignored if {@code initialVelocity} is set)
 * @param initialVelocity    explicit velocity vector (array form of {@code particle_initial_speed})
 * @param acceleration       {@code particle_motion_dynamic.linear_acceleration}
 * @param drag               {@code particle_motion_dynamic.linear_drag_coefficient}
 * @param relativePosition   {@code particle_motion_parametric.relative_position}: position relative to the emitter, overriding simulation
 */
public record ParticleMotion(MolangExpression initialSpeed,
                             @Nullable Vec3Expression initialVelocity,
                             Vec3Expression acceleration,
                             MolangExpression drag,
                             @Nullable Vec3Expression relativePosition) {
    public static final ParticleMotion NONE = new ParticleMotion(MolangExpression.ZERO, null, Vec3Expression.ZERO, MolangExpression.ZERO, null);

    public boolean dynamic() {
        return !acceleration.isConstantZero() || !(drag.isConstant() && drag.evaluate(null) == 0);
    }
}
