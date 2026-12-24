package net.worldseed.particleemitter.runtime;

import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.instance.Instance;
import org.jetbrains.annotations.Nullable;

import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Where an effect is. Queried once per tick on the scheduler thread; returning {@code null}
 * from {@link #position()} ends the effect (e.g. the entity was removed).
 */
public interface EffectAnchor {
    @Nullable Instance instance();

    @Nullable Point position();

    /** Yaw in degrees, or NaN to keep the play option's yaw. */
    default double yaw() {
        return Double.NaN;
    }

    /** Pitch in degrees, or NaN to keep the play option's pitch. */
    default double pitch() {
        return Double.NaN;
    }

    /** Bounding box for {@code emitter_shape_entity_aabb} as (width, height, depth), or null. */
    default @Nullable Vec extents() {
        return null;
    }

    /** Where a {@code gpu} effect's particles land, and what they fly away from; null for the position itself. */
    default @Nullable Point floor() {
        return null;
    }

    /** A named point that a {@code gpu} effect aims at, or null if there is none. */
    default @Nullable Point locator(String name) {
        return null;
    }

    /** A fixed point; {@link EffectHandle#setPosition} moves it. */
    static EffectAnchor at(Instance instance, Point position) {
        return new Fixed(instance, position instanceof Pos p ? p : new Pos(position.x(), position.y(), position.z()));
    }

    /** See {@link #at}. */
    record Fixed(Instance instance, Pos position) implements EffectAnchor {
    }

    /** A moving point, e.g. a simulated projectile. Return null from the supplier to end the effect. */
    static EffectAnchor following(Instance instance, Supplier<@Nullable Point> position) {
        return following(instance, position, () -> Double.NaN);
    }

    /** A moving point with a dynamic yaw supplier (e.g. a model bone or locator). Return null from {@code position} to end. */
    static EffectAnchor following(Instance instance, Supplier<@Nullable Point> position, DoubleSupplier yaw) {
        return new EffectAnchor() {
            @Override
            public Instance instance() {
                return instance;
            }

            @Override
            public @Nullable Point position() {
                return position.get();
            }

            @Override
            public double yaw() {
                return yaw.getAsDouble();
            }
        };
    }

    /** An entity at its origin, following its yaw. */
    static EffectAnchor entity(Entity entity) {
        return entity(entity, Vec.ZERO, true);
    }

    /**
     * An entity. {@code offset} is in the entity's frame (+Z forward, +Y up) and is rotated by its yaw,
     * e.g. {@code new Vec(-0.4, 1.4, 0.3)} for a right hand. The effect ends when the entity is removed.
     */
    static EffectAnchor entity(Entity entity, Vec offset, boolean followYaw) {
        return new EffectAnchor() {
            @Override
            public @Nullable Instance instance() {
                return entity.getInstance();
            }

            @Override
            public @Nullable Point position() {
                if (entity.isRemoved() || entity.getInstance() == null) return null;
                Pos p = entity.getPosition();
                if (offset.isZero()) return p;
                double rad = Math.toRadians(p.yaw()), c = Math.cos(rad), s = Math.sin(rad);
                return p.add(offset.x() * c - offset.z() * s, offset.y(), offset.x() * s + offset.z() * c);
            }

            @Override
            public double yaw() {
                return followYaw ? entity.getPosition().yaw() : Double.NaN;
            }

            @Override
            public double pitch() {
                return followYaw ? entity.getPosition().pitch() : Double.NaN;
            }

            @Override
            public Vec extents() {
                var bb = entity.getBoundingBox();
                return new Vec(bb.width(), bb.height(), bb.depth());
            }
        };
    }
}
