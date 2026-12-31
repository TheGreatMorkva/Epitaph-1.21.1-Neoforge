package net.paulem.epitaph.neoforge;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;

public final class NeoForgeCompat {
    private NeoForgeCompat() {}

    public static void destroyBlock(ServerLevel level, BlockPos pos, Entity breaker) {
        level.destroyBlock(pos, false, breaker);
    }

    public static boolean isSwinging(LivingEntity entity) {
        return entity.swinging;
    }

    public static void swing(LivingEntity entity, boolean offHand) {
        entity.swing(offHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND, true);
    }

    public static boolean hasTag(Entity entity, String tag) {
        return entity.getTags().contains(tag);
    }

    public static long chunkKey(int chunkX, int chunkZ) {
        return ChunkPos.asLong(chunkX, chunkZ);
    }
}
