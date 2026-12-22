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
            int corrections,
            int chunkDataCount,
            int lightUpdateCount,
            String lastDisconnect
    ) {
    }

    private String brand = "unknown";
    private String serverDistances = "unknown";
    private final LinkedHashSet<String> channels = new LinkedHashSet<>();
    private final ArrayDeque<Long> pingTimes = new ArrayDeque<>();
    private int corrections;
    private int chunkDataCount;
    private int lightUpdateCount;
    private String lastDisconnect;

    public void clear() {
        this.brand = "unknown";
        this.serverDistances = "unknown";
        this.channels.clear();
        this.pingTimes.clear();
        this.corrections = 0;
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
        this.pingTimes.addLast(nowNanos);
        if (this.pingTimes.size() > 256) {
            this.pingTimes.pollFirst();
        }
    }

    public void recordCorrection(String detail) {
        this.corrections++;
    }

    public void recordJoin(String distances) {
        if (distances != null && !distances.isBlank()) {
            this.serverDistances = distances;
        }
    }

    public void recordDistance(int distance) {
        this.serverDistances = "view=" + distance;
    }

    public void recordChunkData(long nowNanos) {
        this.chunkDataCount++;
    }

    public void recordLightUpdate(long nowNanos) {
        this.lightUpdateCount++;
    }

    public Snapshot snapshot(long nowNanos) {
        double medianMs = 0.0;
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
            java.util.Arrays.sort(gaps);
            medianMs = gaps[gaps.length / 2] / 1_000_000.0;
        }
        return new Snapshot(
                this.brand,
                this.serverDistances,
                Set.copyOf(this.channels),
                this.pingTimes.size(),
                medianMs,
                this.corrections,
                this.chunkDataCount,
                this.lightUpdateCount,
                this.lastDisconnect
        );
    }

    /** Grim-like cadence: very regular transaction pings. Custom/astro tend irregular. */
    public String pingCadence(long nowNanos) {
        Snapshot snapshot = this.snapshot(nowNanos);
        if (snapshot.pingCount() < 8) {
            return "insufficient pings (" + snapshot.pingCount() + ")";
        }
        return String.format(Locale.ROOT, "%.1f ms median", snapshot.pingMedianGapMs());
    }
}
