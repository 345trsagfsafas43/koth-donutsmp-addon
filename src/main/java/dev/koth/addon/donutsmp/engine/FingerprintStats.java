package dev.koth.addon.donutsmp.engine;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java counters for the anticheat probe. No Minecraft types: the module feeds it
 * primitives extracted on the Netty thread, the stats just aggregate. Unit-tested.
 */
public final class FingerprintStats {
    public record Snapshot(
            String brand,
            String serverDistances,
            Set<String> channels,
            int pingCount,
            double pingMedianGapMs,
            double pingGapStdMs,
            int corrections,
            String lastCorrection,
            int chunkDataCount,
            int lightUpdateCount,
            String lastDisconnect
    ) {
    }

    private String brand = "unknown";
    private int viewDistance = -1;
    private int simulationDistance = -1;
    private final LinkedHashSet<String> channels = new LinkedHashSet<>();
    // Median/spread window only; pingCount below is the uncapped total.
    private final ArrayDeque<Long> pingTimes = new ArrayDeque<>();
    private int pingCount;
    private int corrections;
    private String lastCorrection;
    private int chunkDataCount;
    private int lightUpdateCount;
    private String lastDisconnect;

    public void clear() {
        this.brand = "unknown";
        this.viewDistance = -1;
        this.simulationDistance = -1;
        this.channels.clear();
        this.pingTimes.clear();
        this.pingCount = 0;
        this.corrections = 0;
        this.lastCorrection = null;
        this.chunkDataCount = 0;
        this.lightUpdateCount = 0;
        this.lastDisconnect = null;
    }

    public void recordBrand(String value) {
        if (value != null && !value.isBlank()) {
            this.brand = value;
        }
    }

    public void recordChannel(String channel) {
        if (channel != null && !channel.isBlank()) {
            this.channels.add(channel);
        }
    }

    public void recordDisconnect(String text) {
        this.lastDisconnect = text;
    }

    public void recordPing(long nowNanos) {
        this.pingCount++;
        this.pingTimes.addLast(nowNanos);
        if (this.pingTimes.size() > 256) {
            this.pingTimes.pollFirst();
        }
    }

    public void recordCorrection(String detail) {
        this.corrections++;
        this.lastCorrection = detail;
    }

    public void recordJoin(int view, int simulation) {
        this.viewDistance = view;
        this.simulationDistance = simulation;
    }

    // A later ChunkLoadDistance must not erase the sim distance learned at join.
    public void recordDistance(int distance) {
        this.viewDistance = distance;
    }

    public void recordChunkData(long nowNanos) {
        this.chunkDataCount++;
    }

    public void recordLightUpdate(long nowNanos) {
        this.lightUpdateCount++;
    }

    public Snapshot snapshot(long nowNanos) {
        double medianMs = 0.0;
        double stdMs = 0.0;
        if (this.pingTimes.size() >= 2) {
            Long previous = null;
            long[] gaps = new long[this.pingTimes.size() - 1];
            int index = 0;
            for (long time : this.pingTimes) {
                if (previous != null) {
                    gaps[index++] = time - previous;
                }
                previous = time;
            }
            long[] sorted = gaps.clone();
            java.util.Arrays.sort(sorted);
            medianMs = sorted[sorted.length / 2] / 1_000_000.0;
            double mean = 0.0;
            for (long gap : gaps) {
                mean += gap;
            }
            mean /= gaps.length;
            double variance = 0.0;
            for (long gap : gaps) {
                double delta = gap - mean;
                variance += delta * delta;
            }
            stdMs = Math.sqrt(variance / gaps.length) / 1_000_000.0;
        }
        String distances = this.viewDistance < 0 && this.simulationDistance < 0
                ? "unknown"
                : String.format(Locale.ROOT, "view=%d sim=%d", this.viewDistance, this.simulationDistance);
        return new Snapshot(
                this.brand,
                distances,
                Set.copyOf(this.channels),
                this.pingCount,
                medianMs,
                stdMs,
                this.corrections,
                this.lastCorrection,
                this.chunkDataCount,
                this.lightUpdateCount,
                this.lastDisconnect
        );
    }

    /** Grim-like cadence: very regular transaction pings (low gap spread). Custom/astro tend irregular. */
    public String pingCadence(long nowNanos) {
        Snapshot snapshot = this.snapshot(nowNanos);
        if (snapshot.pingCount() < 8) {
            return "insufficient pings (" + snapshot.pingCount() + ")";
        }
        return String.format(Locale.ROOT, "%.1f ms median, %.1f ms std", snapshot.pingMedianGapMs(), snapshot.pingGapStdMs());
    }
}
