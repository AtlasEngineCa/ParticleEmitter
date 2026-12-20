package net.worldseed.particleemitter.runtime;

import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import org.jetbrains.annotations.Nullable;

/**
 * Minimal block-lookup abstraction used by {@code particle_motion_collision},
 * {@code particle_expire_if_in_blocks} and {@code particle_expire_if_not_in_blocks}.
 * Safe across unloaded chunks and trivially mockable in unit tests.
 */
public interface CollisionWorld {
    CollisionWorld EMPTY = new CollisionWorld() {
        @Override
        public boolean isSolid(int blockX, int blockY, int blockZ) {
            return false;
        }

        @Override
        public @Nullable String blockId(int blockX, int blockY, int blockZ) {
            return "minecraft:air";
        }
    };

    boolean isSolid(int blockX, int blockY, int blockZ);

    /** Returns the namespaced block key (e.g. {@code "minecraft:water"}), or null if unloaded. */
    @Nullable String blockId(int blockX, int blockY, int blockZ);

    static CollisionWorld of(@Nullable Instance instance) {
        if (instance == null) return EMPTY;
        return new CollisionWorld() {
            @Override
            public boolean isSolid(int blockX, int blockY, int blockZ) {
                if (!instance.isChunkLoaded(blockX >> 4, blockZ >> 4)) return false;
                Block b = instance.getBlock(blockX, blockY, blockZ, Block.Getter.Condition.NONE);
                return b != null && b.solid();
            }

            @Override
            public @Nullable String blockId(int blockX, int blockY, int blockZ) {
                if (!instance.isChunkLoaded(blockX >> 4, blockZ >> 4)) return null;
                Block b = instance.getBlock(blockX, blockY, blockZ, Block.Getter.Condition.NONE);
                return b == null ? null : b.name();
            }
        };
    }
}
