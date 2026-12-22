package dev.koth.addon.donutsmp.engine;

/** Pure ring, distance, threshold and field-weight math for Player Bypass Plus. */
public final class BypassMath {
    public static final int MIN_SENSITIVITY = 1;
    public static final int MAX_SENSITIVITY = 10;

    private BypassMath() {
    }

    public static int ringStart(int simulationDistance, int margin) {
        return Math.max(1, simulationDistance) + 2 + Math.max(0, margin);
    }

    public static int viewDistance(int optionViewDistance) {
        return Math.max(2, optionViewDistance);
    }

    /**
     * Donor threshold curve: 8 * 2^((5 - sensitivity) / 2.5). Higher sensitivity lowers the score
     * needed to promote a field peak to a reported suspect.
     */
    public static float threshold(int sensitivity) {
        int clamped = Math.max(MIN_SENSITIVITY, Math.min(MAX_SENSITIVITY, sensitivity));
        return (float) (8.0 * Math.pow(2.0, (5 - clamped) / 2.5));
    }

    /** Chebyshev chunk distance, as used by Anubis SimulationSignals.distance. */
    public static int chunkDistance(int ax, int az, int bx, int bz) {
        return Math.max(Math.abs(ax - bx), Math.abs(az - bz));
    }

    /** Radial falloff weights in the simulation square: 1.0 at the source, 0.7 at the far corner. */
    public static float radialWeight(int dx, int dz, int simulationDistance) {
        int sim = Math.max(1, simulationDistance);
        double span = sim * 1.4143 + 1.0;
        double weight = 1.0 - 0.3 * Math.sqrt((double) dx * dx + (double) dz * dz) / span;
        return (float) Math.max(0.05, weight);
    }

    public static boolean inOuterRing(int chunkX, int chunkZ, int playerChunkX, int playerChunkZ, int ringStart, int view) {
        int distance = chunkDistance(chunkX, chunkZ, playerChunkX, playerChunkZ);
        return distance >= ringStart && distance <= view;
    }
}
