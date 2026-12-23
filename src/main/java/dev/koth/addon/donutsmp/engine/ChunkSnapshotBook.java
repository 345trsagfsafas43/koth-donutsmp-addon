package dev.koth.addon.donutsmp.engine;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Chunk-section snapshot diff book — the KOTH stock PlayerBypass mechanism
 * (ShotStore.photograph/ticked), re-implemented pure-Java. Each loaded chunk is
 * fingerprinted per section as a COMPOSITION histogram (per-type counts folded
 * in palette iteration order — NOT a positional fingerprint: same-histogram
 * rearrangements and same-block property changes can be missed, AUDIT P1).
 * Callers must label diffs as composition changes, not exact block changes.
 * When a chunk re-arrives (re-send) or is re-scanned, changed sections mark the
 * chunk "ticked". Storage capped (LRU); in-memory only, session-scoped.
 */
public final class ChunkSnapshotBook {
    /**
     * Per-section signature: general contents fold, construction contents fold, and
     * counts. {@code construction} is a fold (diff identity), {@code constructionCount}
     * is the number of construction blocks (threshold checks use the count, never the fold).
     */
    public record SectionSig(long general, long construction, int present, int constructionCount) {
        public static final SectionSig EMPTY = new SectionSig(0L, 0L, 0, 0);

        /**
         * True when two COMPOSITION signatures match. Includes the construction
         * fold/count (AUDIT §3.4.1): a construction-only change (material swap
         * at equal general composition) must count as changed.
         */
        public boolean sameContents(SectionSig other) {
            return other != null
                    && this.general == other.general
                    && this.present == other.present
                    && this.construction == other.construction
                    && this.constructionCount == other.constructionCount;
        }
    }

    private final int maxChunks;
    private final LinkedHashMap<Long, SectionSig[]> shots = new LinkedHashMap<>(64, 0.75F, true);

    public ChunkSnapshotBook(int maxChunks) {
        this.maxChunks = Math.max(16, maxChunks);
    }

    public synchronized void clear() {
        this.shots.clear();
    }

    public synchronized int size() {
        return this.shots.size();
    }

    public synchronized boolean holds(long chunkKey) {
        return this.shots.containsKey(chunkKey);
    }

    public synchronized Set<Long> covered() {
        return Set.copyOf(this.shots.keySet());
    }

    /**
     * Stores (or replaces) the snapshot for a chunk. Returns the number of sections
     * whose contents changed vs the previous snapshot (0 on first sight).
     */
    public synchronized int put(long chunkKey, SectionSig[] sections) {
        SectionSig[] previous = this.shots.get(chunkKey);
        int changed = 0;
        if (previous != null && sections != null) {
            int limit = Math.min(previous.length, sections.length);
            for (int i = 0; i < limit; i++) {
                SectionSig before = previous[i] == null ? SectionSig.EMPTY : previous[i];
                SectionSig now = sections[i] == null ? SectionSig.EMPTY : sections[i];
                if (!before.sameContents(now)) {
                    changed++;
                }
            }
            changed += Math.abs(previous.length - sections.length);
        }
        SectionSig[] copy = sections == null ? new SectionSig[0] : sections.clone();
        this.shots.put(chunkKey, copy);
        while (this.shots.size() > this.maxChunks) {
            Long eldest = this.shots.keySet().iterator().next();
            this.shots.remove(eldest);
        }
        return changed;
    }

    /** True when this chunk was already snapshotted and any section changed. */
    public synchronized boolean ticked(long chunkKey, SectionSig[] sections) {
        return this.put(chunkKey, sections) > 0;
    }

    public synchronized void drop(long chunkKey) {
        this.shots.remove(chunkKey);
    }

    /**
     * FNV-1a style fold used by the module to build section signatures from block-state
     * ids. Pure so the diff logic is testable without Minecraft classes.
     */
    public static long fold(long hash, long value) {
        long h = hash ^ value;
        h *= 0x100000001B3L;
        h ^= h >>> 29;
        return h;
    }
}
