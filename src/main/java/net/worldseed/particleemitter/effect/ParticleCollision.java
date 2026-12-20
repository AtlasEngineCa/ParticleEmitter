package net.worldseed.particleemitter.effect;

import net.worldseed.particleemitter.molang.MolangExpression;

import java.util.List;

/**
 * {@code minecraft:particle_motion_collision}: voxel collision with bounce, surface drag,
 * expire-on-contact, and speed-gated collision events.
 */
public record ParticleCollision(
        MolangExpression enabled,
        double collisionDrag,
        double restitution,
        double radius,
        boolean expireOnContact,
        List<CollisionEvent> events
) {
    public record CollisionEvent(String eventName, double minSpeed) {
    }

    public ParticleCollision {
        radius = Math.max(0, radius);
        restitution = Math.max(0, restitution);
        events = List.copyOf(events);
    }
}
