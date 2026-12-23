package dev.koth.addon.donutsmp.engine;

/** Pure storage-census evidence math (split from StorageCensus for unit tests). */
public final class StorageEvidence {
    private StorageEvidence() {
    }

    /** Each storage witness counts 3, each spawner counts 6, capped at 24. */
    public static float evidence(int storage, int spawners) {
        if (storage <= 0 && spawners <= 0) {
            return 0.0F;
        }
        return Math.min(24.0F, storage * 3.0F + spawners * 6.0F);
    }
}
