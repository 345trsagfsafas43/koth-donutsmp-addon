package dev.koth.addon.donutsmp.engine;

/**
 * Geode-state judge — Purxiy GeodeJudge thresholds re-implemented pure-Java
 * (donor constants verified by inspection: MIN_BODY 12, MIN_GROWN_CRYSTALS 5,
 * GROWN_SHARE 0.3, TICKING_SHARE 0.65, MIN_TICKING_BUDS 10, MIN_UNGROWN_FACES 8,
 * UNGROWN_SHARE 0.12, BUDDING_SHARE 0.083, MIN_EMPTIED_BUDDING 16,
 * MIN_EMPTIED_FACES 280, EMPTIED_READABLE 0.9). The connected-component assembly
 * stays in the module (needs world positions); this engine owns the verdict math
 * so it is unit-testable without Minecraft classes.
 */
public final class GeodeJudge {
    public static final int MIN_BODY = 12;
    public static final int MIN_GROWN_CRYSTALS = 5;
    public static final double GROWN_SHARE = 0.3;
    public static final double TICKING_SHARE = 0.65;
    public static final int MIN_TICKING_BUDS = 10;
    public static final int MIN_UNGROWN_FACES = 8;
    public static final double UNGROWN_SHARE = 0.12;
    public static final double BUDDING_SHARE = 0.083;
    public static final int MIN_EMPTIED_BUDDING = 16;
    public static final int MIN_EMPTIED_FACES = 280;
    public static final double EMPTIED_READABLE = 0.9;

    public enum Verdict {
        /** Real geode, still ticking (buds growing): evidence a player loitered recently. */
        TICKING,
        /** Real geode, grown out (crystals dominant): long-loaded chunk. */
        GROWN,
        /** Mined-out geode (budding faces emptied): strip-mined approach evidence. */
        EMPTIED,
        /** Body too small / faces unreadable: no verdict. */
        NONE
    }

    /** One assembled geode group's raw counts. */
    public record Counts(int body, int budding, int crystals, int grownCrystals, int buds,
                         int exposedFaces, int ungrownFaces) {
    }

    private GeodeJudge() {
    }

    /**
     * Verdict for one assembled group, donor order (GeodeJudge.judge lines 261-272):
     * GROWN qualifies first, then EMPTIED (bare && sizeable), then ungrown/ticking.
     * Our Counts folds readable/complete/lit into exposedFaces thresholds:
     * sizeable ~= exposedFaces >= 280 with budding >= 16 (donor alternatives);
     * bare ~= no crystals and no buds.
     */
    public static Verdict judge(Counts counts) {
        if (counts == null || counts.body() < MIN_BODY) {
            return Verdict.NONE;
        }
        int crystals = Math.max(0, counts.crystals());
        int grown = Math.max(0, counts.grownCrystals());
        int buds = Math.max(0, counts.buds());
        if (crystals > 0 && grown >= MIN_GROWN_CRYSTALS
                && (double) grown / crystals >= GROWN_SHARE) {
            return Verdict.GROWN;
        }
        if (buds >= MIN_TICKING_BUDS && crystals > 0
                && (double) buds / crystals >= TICKING_SHARE) {
            return Verdict.TICKING;
        }
        boolean bare = crystals == 0 && buds == 0;
        boolean sizeable = counts.exposedFaces() >= MIN_EMPTIED_FACES
                && counts.budding() >= MIN_EMPTIED_BUDDING;
        if (bare && sizeable) {
            return Verdict.EMPTIED;
        }
        if (counts.ungrownFaces() >= MIN_UNGROWN_FACES && counts.exposedFaces() > 0
                && (double) counts.ungrownFaces() / counts.exposedFaces() >= UNGROWN_SHARE) {
            return Verdict.TICKING;
        }
        return Verdict.NONE;
    }

    /** Evidence weight for a verdict (module-side SignalBook fusion scale). */
    public static float weight(Verdict verdict) {
        return switch (verdict) {
            case TICKING -> 10.0F;
            case GROWN -> 6.0F;
            case EMPTIED -> 8.0F;
            case NONE -> 0.0F;
        };
    }
}
