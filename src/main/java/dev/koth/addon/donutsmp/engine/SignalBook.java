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
        MOB_MOVE("Mob Move");

        public final String title;

        Kind(String title) {
            this.title = title;
        }
    }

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
            List<String> recent
    ) {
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
        private final ArrayDeque<String> recent = new ArrayDeque<>();

        private float scoreAt(long now, double memoryNanos) {
            return this.score * decay(now - this.updated, memoryNanos);
        }

        private void add(Kind kind, float weight, long now, String detail, double memoryNanos) {
            this.score = this.scoreAt(now, memoryNanos) + Math.max(0.0F, weight);
            this.updated = now;
            this.kindMask |= 1 << kind.ordinal();
            this.counts[kind.ordinal()]++;
            if (detail != null && !detail.isBlank()) {
                this.recent.addLast(detail);
                if (this.recent.size() > 6) {
                    this.recent.removeFirst();
                }
            }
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
                List.copyOf(signal.recent)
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
                        List.copyOf(refreshed.recent)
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
