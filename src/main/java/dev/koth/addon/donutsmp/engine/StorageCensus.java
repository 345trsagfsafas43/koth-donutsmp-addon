package dev.koth.addon.donutsmp.engine;

import java.util.Set;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.BlockEntityType;
import net.minecraft.registry.Registries;

/**
 * Storage/spawner block-entity census — Anubis BlockEntityLeakTracker +
 * StorageEspModule and Gooba SpawnerNotifier mechanisms, pure classification.
 * A block-entity the server placed and synced is stronger evidence than
 * palette material: the server vouches the block exists and is active.
 */
public final class StorageCensus {
    /** Pure evidence math lives in {@link StorageEvidence} (unit-testable). */
    public static float evidence(int storage, int spawners) {
        return StorageEvidence.evidence(storage, spawners);
    }

    public static final Set<BlockEntityType<?>> STORAGE_TYPES = Set.of(
            BlockEntityType.CHEST,
            BlockEntityType.TRAPPED_CHEST,
            BlockEntityType.ENDER_CHEST,
            BlockEntityType.BARREL,
            BlockEntityType.SHULKER_BOX,
            BlockEntityType.FURNACE,
            BlockEntityType.BLAST_FURNACE,
            BlockEntityType.HOPPER,
            BlockEntityType.DISPENSER,
            BlockEntityType.DROPPER
    );

    public static final Set<BlockEntityType<?>> SPAWNER_TYPES = Set.of(
            BlockEntityType.MOB_SPAWNER,
            BlockEntityType.TRIAL_SPAWNER
    );

    private StorageCensus() {
    }

    public static boolean isStorage(BlockEntity entity) {
        return entity != null && STORAGE_TYPES.contains(entity.getType());
    }

    public static boolean isSpawner(BlockEntity entity) {
        return entity != null && SPAWNER_TYPES.contains(entity.getType());
    }

    public static boolean isWitness(BlockEntity entity) {
        return isStorage(entity) || isSpawner(entity);
    }

    public static String typeId(BlockEntity entity) {
        if (entity == null || entity.getType() == null) {
            return "unknown";
        }
        return String.valueOf(Registries.BLOCK_ENTITY_TYPE.getId(entity.getType()));
    }
}
