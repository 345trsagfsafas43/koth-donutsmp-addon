package dev.koth.addon.donutsmp.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Detects vanish-style transitions in the player list. Pure Java: the module feeds
 * (uuid, name, gamemodeKind) snapshots per tick; the donor settle/batch/cooldown rules
 * live here so they are unit-testable with a fake clock. Encodes Purxiy VanishTracker
 * timings (settle 3 s, batch 450 ms / max 1200 ms, repeat-alert 20 s) as defaults.
 */
public final class VanishTracker {
    public enum Mode {
        UNKNOWN,
        SURVIVAL,
        CREATIVE,
        ADVENTURE,
        SPECTATOR
    }

    public record Alert(String uuid, String name, long nowNanos) {
    }

    private record Entry(String name, Mode mode) {
    }

    private static final long BATCH_SETTLE_NANOS = 450_000_000L;
    private static final long BATCH_MAX_NANOS = 1_200_000_000L;

    private final long settleNanos;
    private final long cooldownNanos;
    private final Map<String, Entry> known = new HashMap<>();
    private final Map<String, Long> lastAlertAt = new HashMap<>();
    private final List<Alert> pendingBatch = new ArrayList<>();
    private final Set<String> pendingKeys = new HashSet<>();
    private long sessionStartNanos = -1L;
    private long batchStartNanos = -1L;
    private long lastPendingNanos = -1L;

    public VanishTracker(long settleSeconds, long cooldownSeconds) {
        this.settleNanos = Math.max(0L, settleSeconds) * 1_000_000_000L;
        this.cooldownNanos = Math.max(0L, cooldownSeconds) * 1_000_000_000L;
    }

    public void clear() {
        this.known.clear();
        this.lastAlertAt.clear();
        this.pendingBatch.clear();
        this.pendingKeys.clear();
        this.sessionStartNanos = -1L;
        this.batchStartNanos = -1L;
        this.lastPendingNanos = -1L;
    }

    /**
     * Feeds one tick's player-list snapshot. {@code entries} maps uuid -> "name|MODE".
     * Returns alert lines ready to print now (batch already settled, or cooldown passed).
     */
    public List<Alert> observe(Map<String, String> entries, long nowNanos) {
        if (this.sessionStartNanos < 0L) {
            this.sessionStartNanos = nowNanos;
        }
        boolean settling = nowNanos - this.sessionStartNanos < this.settleNanos;
        Map<String, Entry> current = new HashMap<>();
        for (Map.Entry<String, String> item : entries.entrySet()) {
            String uuid = item.getKey();
            String raw = item.getValue();
            if (uuid == null || raw == null) {
                continue;
            }
            int sep = raw.lastIndexOf('|');
            String name = sep >= 0 ? raw.substring(0, sep) : raw;
            Mode mode = Mode.UNKNOWN;
            if (sep >= 0) {
                try {
                    mode = Mode.valueOf(raw.substring(sep + 1));
                } catch (IllegalArgumentException ignored) {
                    mode = Mode.UNKNOWN;
                }
            }
            current.put(uuid, new Entry(name, mode));
        }
        if (!settling) {
            for (Map.Entry<String, Entry> item : current.entrySet()) {
                String uuid = item.getKey();
                Entry now = item.getValue();
                Entry before = this.known.get(uuid);
                if (before == null) {
                    // New arrival mid-session as a spectator is suspicious. Join-settle
                    // arrivals seeded silently above; only queue when already past settle.
                    if (now.mode() == Mode.SPECTATOR && this.sessionStartNanos >= 0L
                            && nowNanos - this.sessionStartNanos >= this.settleNanos) {
                        this.queue(uuid, now.name(), nowNanos);
                    }
                } else if (before.mode() != Mode.SPECTATOR && now.mode() == Mode.SPECTATOR) {
                    this.queue(uuid, now.name(), nowNanos);
                }
            }
        }
        this.known.clear();
        this.known.putAll(current);
        return this.drain(nowNanos);
    }

    private void queue(String uuid, String name, long nowNanos) {
        Long last = this.lastAlertAt.get(uuid);
        if (last != null && nowNanos - last < this.cooldownNanos) {
            return;
        }
        if (!this.pendingKeys.add(uuid)) {
            return;
        }
        if (this.batchStartNanos < 0L) {
            this.batchStartNanos = nowNanos;
        }
        this.lastPendingNanos = nowNanos;
        this.pendingBatch.add(new Alert(uuid, name, nowNanos));
    }

    private List<Alert> drain(long nowNanos) {
        if (this.pendingBatch.isEmpty()) {
            return List.of();
        }
        boolean settled = nowNanos - this.lastPendingNanos >= BATCH_SETTLE_NANOS;
        boolean maxed = this.batchStartNanos >= 0L && nowNanos - this.batchStartNanos >= BATCH_MAX_NANOS;
        if (!settled && !maxed) {
            return List.of();
        }
        List<Alert> out = new ArrayList<>(this.pendingBatch);
        for (Alert alert : out) {
            this.lastAlertAt.put(alert.uuid(), nowNanos);
        }
        this.pendingBatch.clear();
        this.pendingKeys.clear();
        this.batchStartNanos = -1L;
        this.lastPendingNanos = -1L;
        return out;
    }

    public boolean isVanished(String uuid) {
        Entry entry = this.known.get(uuid);
        return entry != null && entry.mode() == Mode.SPECTATOR;
    }

    public int knownCount() {
        return this.known.size();
    }
}
