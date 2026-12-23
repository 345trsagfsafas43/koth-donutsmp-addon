package dev.koth.addon.donutsmp.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decaying per-chunk evidence store. Pure Java so scoring and pruning can be replayed in unit tests
 * without a Minecraft client. Decay is exp(-elapsed / memorySeconds), matching Anubis's
 * SimulationSignals.ChunkSignal.
 */
public final class SignalBook {
    public enum Kind {
        ZERO_LIGHT("Zeroed Sky"),
        LIGHT_PULSE("Light Storm"),
        BLOCK_CHANGE("Block Change"),
        TICK_CHANGE("Tick Change"),
        CHUNK_RESEND("Chunk Resend"),
        FROZEN_ACTIVITY("Frozen Witness"),
        TUNNEL_ENTRANCE("Tunnel Mouth"),
        MOB_MOVE("Mob Move"),
        /** Purxiy SectionLightMap UNIFORM payload crossing below the ceiling. */
        UNIFORM_LIGHT("Uniform Light"),
        /** Purxiy construction-block scan: placed material below the ceiling, veto-aware. */
        CONSTRUCTION("Construction"),
        /** KOTH stock PlayerBypass mechanism: chunk sections changed between snapshots. */
        CHUNK_TICKED("Chunk Ticked"),
        /** Geode-growth witnesses (KOTH SusChunkFinder WorldSignalType evidence). */
        GROWTH("Growth");

        public final String title;

        Kind(String title) {
            this.title = title;
        }
    }

    /** Confirmation-window freshness for cross-confirmation (AUDIT §3.1). */
    public static final long DEFAULT_CONFIRM_WINDOW_NANOS = 120_000_000_000L;

    public record View(
            long chunkKey,
            float score,
            int zeroLightHits,
            int lightPulses,
            int blockChanges,
            int tickChanges,
            int chunkResends,
            int frozenActivity,
            int tunnelEntrances,
            int mobMoves,
            int uniformLights,
            int constructions,
            int chunkTickeds,
            int growths,
            List<String> recent,
            int freshKinds
    ) {
        /** Backward-compatible constructor (freshKinds computed by caller). */
        public View(long chunkKey, float score, int zeroLightHits, int lightPulses,
                    int blockChanges, int tickChanges, int chunkResends, int frozenActivity,
                    int tunnelEntrances, int mobMoves, int uniformLights, int constructions,
                    int chunkTickeds, int growths, List<String> recent) {
            this(chunkKey, score, zeroLightHits, lightPulses, blockChanges, tickChanges,
                    chunkResends, frozenActivity, tunnelEntrances, mobMoves, uniformLights,
                    constructions, chunkTickeds, growths, recent, 0);
        }
        public String summary() {
            StringBuilder out = new StringBuilder();
            append(out, "zero-sky", this.zeroLightHits);
            append(out, "light", this.lightPulses);
            append(out, "block", this.blockChanges);
            append(out, "tick", this.tickChanges);
            append(out, "resend", this.chunkResends);
            append(out, "frozen", this.frozenActivity);
            append(out, "tunnel", this.tunnelEntrances);
            append(out, "mob", this.mobMoves);
            append(out, "uniform", this.uniformLights);
            append(out, "construct", this.constructions);
            append(out, "ticked", this.chunkTickeds);
            append(out, "growth", this.growths);
            return out.toString();
        }

        private static void append(StringBuilder out, String label, int count) {
            if (count <= 0) {
                return;
            }
            if (!out.isEmpty()) {
                out.append(", ");
            }
            out.append(label).append(" x").append(count);
        }
    }

    private static final class Signal {
        private float score;
        private long updated;
        private int kindMask;
        private final int[] counts = new int[Kind.values().length];
        // AUDIT P0 fix: per-kind last-seen nanos. Lifetime counts stay for
        // diagnostics (summary()); promotion logic (freshKinds) uses only
        // kinds seen inside the confirmation window. Sentinel is
        // Long.MIN_VALUE (not 0) so events at t=0 still stamp freshness.
        private static final long NEVER_SEEN = Long.MIN_VALUE;
        private final long[] kindLastSeen = new long[Kind.values().length];

        {
            java.util.Arrays.fill(kindLastSeen, NEVER_SEEN);
        }
        private final ArrayDeque<String> recent = new ArrayDeque<>();

        private float scoreAt(long now, double memoryNanos) {
            return this.score * decay(now - this.updated, memoryNanos);
        }

        private void add(Kind kind, float weight, long now, String detail, double memoryNanos) {
            this.score = this.scoreAt(now, memoryNanos) + Math.max(0.0F, weight);
            this.updated = now;
            // Zero-weight diagnostic events (e.g. FROZEN_ACTIVITY markers) do
            // not stamp freshness — they must not satisfy cross-confirmation.
            if (weight > 0.0F) {
                this.kindMask |= 1 << kind.ordinal();
                this.kindLastSeen[kind.ordinal()] = now;
            }
            this.counts[kind.ordinal()]++;
            if (detail != null && !detail.isBlank()) {
                this.recent.addLast(detail);
                if (this.recent.size() > 6) {
                    this.recent.removeFirst();
                }
            }
        }

        private int freshKinds(long now, long windowNanos) {
            int kinds = 0;
            for (int i = 0; i < kindLastSeen.length; i++) {
                long seen = kindLastSeen[i];
                if (seen != NEVER_SEEN && now - seen < windowNanos) {
                    kinds++;
                }
            }
            return kinds;
        }
    }

    private final Map<Long, Signal> signals = new HashMap<>();
    private double memoryNanos;
    private int maxSignals = 4096;

    public SignalBook(float memorySeconds) {
        this.setMemorySeconds(memorySeconds);
    }

    public void setMemorySeconds(float memorySeconds) {
        this.memoryNanos = Math.max(1.0F, memorySeconds) * 1_000_000_000.0;
    }

    public void setMaxSignals(int maxSignals) {
        this.maxSignals = Math.max(64, maxSignals);
    }

    public void add(long chunkKey, Kind kind, float weight, long now, String detail) {
        Signal signal = this.signals.get(chunkKey);
        if (signal == null) {
            this.evictIfNeeded(now);
            signal = new Signal();
            this.signals.put(chunkKey, signal);
        }
        signal.add(kind, weight, now, detail, this.memoryNanos);
    }

    public float score(long chunkKey, long now) {
        Signal signal = this.signals.get(chunkKey);
        return signal == null ? 0.0F : signal.scoreAt(now, this.memoryNanos);
    }

    public boolean has(long chunkKey) {
        return this.signals.containsKey(chunkKey);
    }

    public View view(long chunkKey, long now) {
        Signal signal = this.signals.get(chunkKey);
        if (signal == null) {
            return null;
        }
        float score = signal.scoreAt(now, this.memoryNanos);
        return new View(
                chunkKey,
                score,
                signal.counts[Kind.ZERO_LIGHT.ordinal()],
                signal.counts[Kind.LIGHT_PULSE.ordinal()],
                signal.counts[Kind.BLOCK_CHANGE.ordinal()],
                signal.counts[Kind.TICK_CHANGE.ordinal()],
                signal.counts[Kind.CHUNK_RESEND.ordinal()],
                signal.counts[Kind.FROZEN_ACTIVITY.ordinal()],
                signal.counts[Kind.TUNNEL_ENTRANCE.ordinal()],
                signal.counts[Kind.MOB_MOVE.ordinal()],
                signal.counts[Kind.UNIFORM_LIGHT.ordinal()],
                signal.counts[Kind.CONSTRUCTION.ordinal()],
                signal.counts[Kind.CHUNK_TICKED.ordinal()],
                signal.counts[Kind.GROWTH.ordinal()],
                List.copyOf(signal.recent),
                signal.freshKinds(now, DEFAULT_CONFIRM_WINDOW_NANOS)
        );
    }

    public List<View> snapshot(long now, float minScore, int limit) {
        List<View> out = new ArrayList<>();
        var iterator = this.signals.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Signal signal = entry.getValue();
            float score = signal.scoreAt(now, this.memoryNanos);
            if (score < 0.05F) {
                iterator.remove();
                continue;
            }
            Signal refreshed = new Signal();
            refreshed.score = score;
            refreshed.updated = now;
            refreshed.kindMask = signal.kindMask;
            System.arraycopy(signal.counts, 0, refreshed.counts, 0, signal.counts.length);
            System.arraycopy(signal.kindLastSeen, 0, refreshed.kindLastSeen, 0, signal.kindLastSeen.length);
            refreshed.recent.addAll(signal.recent);
            entry.setValue(refreshed);
            if (score >= minScore) {
                out.add(new View(
                        entry.getKey(),
                        score,
                        refreshed.counts[Kind.ZERO_LIGHT.ordinal()],
                        refreshed.counts[Kind.LIGHT_PULSE.ordinal()],
                        refreshed.counts[Kind.BLOCK_CHANGE.ordinal()],
                        refreshed.counts[Kind.TICK_CHANGE.ordinal()],
                        refreshed.counts[Kind.CHUNK_RESEND.ordinal()],
                        refreshed.counts[Kind.FROZEN_ACTIVITY.ordinal()],
                        refreshed.counts[Kind.TUNNEL_ENTRANCE.ordinal()],
                        refreshed.counts[Kind.MOB_MOVE.ordinal()],
                        refreshed.counts[Kind.UNIFORM_LIGHT.ordinal()],
                        refreshed.counts[Kind.CONSTRUCTION.ordinal()],
                        refreshed.counts[Kind.CHUNK_TICKED.ordinal()],
                        refreshed.counts[Kind.GROWTH.ordinal()],
                        List.copyOf(refreshed.recent),
                        refreshed.freshKinds(now, DEFAULT_CONFIRM_WINDOW_NANOS)
                ));
            }
        }
        out.sort(Comparator.comparingDouble(View::score).reversed());
        return out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
    }

    public void prune(long now, float floor) {
        this.signals.entrySet().removeIf(entry -> entry.getValue().scoreAt(now, this.memoryNanos) < floor);
    }

    public void remove(long chunkKey) {
        this.signals.remove(chunkKey);
    }

    public void clear() {
        this.signals.clear();
    }

    public int size() {
        return this.signals.size();
    }

    public static float decay(long elapsedNanos, float memorySeconds) {
        return decay(elapsedNanos, Math.max(1.0F, memorySeconds) * 1_000_000_000.0);
    }

    private static float decay(long elapsedNanos, double memoryNanos) {
        if (elapsedNanos <= 0L) {
            return 1.0F;
        }
        return (float) Math.exp(-(double) elapsedNanos / memoryNanos);
    }

    private void evictIfNeeded(long now) {
        if (this.signals.size() < this.maxSignals) {
            return;
        }
        this.prune(now, 0.25F);
        if (this.signals.size() < this.maxSignals) {
            return;
        }
        long oldestKey = 0L;
        long oldestTime = Long.MAX_VALUE;
        for (var entry : this.signals.entrySet()) {
            if (entry.getValue().updated < oldestTime) {
                oldestTime = entry.getValue().updated;
                oldestKey = entry.getKey();
            }
        }
        this.signals.remove(oldestKey);
    }
}
