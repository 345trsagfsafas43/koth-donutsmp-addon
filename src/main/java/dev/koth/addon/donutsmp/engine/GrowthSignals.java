package dev.koth.addon.donutsmp.engine;

/**
 * Geode-growth sus signals — the WorldSignalType evidence table from KOTH's
 * SusChunkFinder (verified by javap on WorldSignalType.<clinit>), re-implemented
 * pure-Java. Each kind is "fully grown thing, only stays fully grown where a player
 * lingered": the count is how many qualifying blocks the scan found, the weight is
 * the stock evidence per qualifying hit above the kind's minimum count.
 */
public final class GrowthSignals {
    public enum Kind {
        AMETHYST(6.0F, 16, "amethyst"),
        KELP(2.0F, 6, "kelp"),
        BAMBOO(2.0F, 6, "bamboo"),
        BERRIES(2.0F, 6, "berries"),
        VINES(2.0F, 6, "vines"),
        DRIPSTONE(2.0F, 6, "dripstone"),
        BEEHIVE(16.0F, 6, "beehive");

        public final double weight;
        public final int minCount;
        public final String title;

        Kind(double weight, int minCount, String title) {
            this.weight = weight;
            this.minCount = minCount;
            this.title = title;
        }
    }

    private GrowthSignals() {
    }

    /** Evidence for {@code count} qualifying blocks of {@code kind}; 0 below the kind minimum. */
    public static float evidence(Kind kind, int count) {
        if (kind == null || count < kind.minCount) {
            return 0.0F;
        }
        return (float) (kind.weight * (count - kind.minCount + 1));
    }

    /** True when a count qualifies as a growth witness for the kind. */
    public static boolean qualifies(Kind kind, int count) {
        return kind != null && count >= kind.minCount;
    }

    /** Total stock evidence across all kinds given per-kind counts (missing kinds = 0). */
    public static float totalEvidence(int amethyst, int kelp, int bamboo, int berries, int vines, int dripstone, int beehive) {
        return evidence(Kind.AMETHYST, amethyst)
                + evidence(Kind.KELP, kelp)
                + evidence(Kind.BAMBOO, bamboo)
                + evidence(Kind.BERRIES, berries)
                + evidence(Kind.VINES, vines)
                + evidence(Kind.DRIPSTONE, dripstone)
                + evidence(Kind.BEEHIVE, beehive);
    }

    /**
     * Run-length evidence: stock SusChunkFinderV2 measures over-grown columns
     * (measureRunLength) — a tall kelp column is one witness, not N blocks.
     * {@code columns} are column lengths; a length qualifies at the kind's
     * run threshold, evidence scales per extra block above it.
     */
    public static float runEvidence(Kind kind, int[] columnLengths) {
        if (kind == null || columnLengths == null || columnLengths.length == 0) {
            return 0.0F;
        }
        int threshold = runThreshold(kind);
        float total = 0.0F;
        for (int length : columnLengths) {
            if (length >= threshold) {
                total += (float) (kind.weight * (1 + (length - threshold)));
            }
        }
        return total;
    }

    /** Minimum column length that counts as an over-grown witness, per kind. */
    public static int runThreshold(Kind kind) {
        return switch (kind) {
            case KELP -> 20;
            case BAMBOO -> 12;
            case VINES -> 10;
            case DRIPSTONE -> 6;
            case AMETHYST, BERRIES, BEEHIVE -> kind.minCount;
        };
    }
}
