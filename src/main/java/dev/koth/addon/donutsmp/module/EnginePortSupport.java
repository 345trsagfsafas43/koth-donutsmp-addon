package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.util.ChunkAreas;
import dev.koth.addon.fx.util.ChunkOverlay;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Shared scan/render plumbing for the DonutSMP engine-class ports (Bloodhound,
 * ChunkFinder/V2, DeepPlayerFinder, SusV2, TerrainScanner, ...). One budgeted
 * chunk-scan loop + SignalBook fusion + ChunkOverlay render, so each port stays a
 * thin mechanism file. Read-only: scanning reads loaded client chunks only.
 */
public final class EnginePortSupport {
    public static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    /** Per-chunk scan callback. Implementations inspect one loaded WorldChunk. */
    public interface ChunkScanner {
        void scan(ClientWorld world, WorldChunk chunk, long chunkKey, SignalSink sink);
    }

    /** Evidence sink handed to scanners; routes into the owner's SignalBook. */
    public interface SignalSink {
        void add(long chunkKey, SignalBook.Kind kind, float weight, String detail);

        long nowNanos();
    }

    private final SignalBook signals = new SignalBook(45.0F);
    private final ChunkOverlay overlay = new ChunkOverlay();
    private final ChunkAreas areas = new ChunkAreas();
    private final ArrayDeque<Long> scanQueue = new ArrayDeque<>();
    // Timestamped scan census: chunk -> last scan nanos. Entries expire after
    // rescanNanos (donor VelocityDetector RESCAN_TICKS=200 parity) so live
    // bases get re-examined instead of scanned exactly once per session.
    private final java.util.HashMap<Long, Long> scannedAt = new java.util.HashMap<>();
    private long rescanNanos = 30_000_000_000L;
    private final LongOpenHashSet shownBases = new LongOpenHashSet();
    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();
    // Score-graded suspect alpha (90..255), filled by refreshShown.
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap suspectAlpha = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private final Map<Long, Long> notifiedAt = new HashMap<>();
    private ClientWorld lastWorld;
    private final SignalSink sink = new SignalSink() {
        @Override
        public void add(long chunkKey, SignalBook.Kind kind, float weight, String detail) {
            EnginePortSupport.this.signals.add(chunkKey, kind, weight, System.nanoTime(), detail);
        }

        @Override
        public long nowNanos() {
            return System.nanoTime();
        }
    };

    public void clear() {
        this.signals.clear();
        this.scanQueue.clear();
        this.scannedAt.clear();
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.suspectAlpha.clear();
        this.notifiedAt.clear();
        this.lastWorld = null;
    }

    public void onWorldChange(ClientWorld world) {
        if (world != this.lastWorld) {
            this.lastWorld = world;
            this.signals.clear();
            this.scanQueue.clear();
            this.scannedAt.clear();
            this.shownBases.clear();
            this.shownSuspects.clear();
            this.suspectAlpha.clear();
            this.notifiedAt.clear();
        }
    }

    /** Rescan cadence for stale chunks (donor RESCAN_TICKS parity, in seconds). */
    public void setRescanSeconds(double seconds) {
        double clamped = Double.isFinite(seconds) ? Math.max(5.0, seconds) : 30.0;
        this.rescanNanos = (long) (clamped * 1_000_000_000L);
    }

    private boolean isScannedFresh(long key, long now) {
        Long at = this.scannedAt.get(key);
        return at != null && now - at < this.rescanNanos;
    }

    /** Enqueues unscanned loaded chunks within view distance of the player. */
    public void enqueueNearby(MinecraftClient mc) {
        if (mc.world == null || mc.player == null) {
            return;
        }
        int pcx = mc.player.getBlockPos().getX() >> 4;
        int pcz = mc.player.getBlockPos().getZ() >> 4;
        int range = Math.max(2, mc.options.getViewDistance().getValue());
        ClientChunkManager manager = mc.world.getChunkManager();
        long now = System.nanoTime();
        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                long key = ChunkPos.toLong(cx, cz);
                if (this.isScannedFresh(key, now) || this.scanQueue.contains(key)) {
                    continue;
                }
                if (manager.getWorldChunk(cx, cz) != null) {
                    this.scanQueue.addLast(key);
                }
            }
        }
        while (this.scanQueue.size() > 4096) {
            this.scanQueue.pollFirst();
        }
    }

    /** Runs up to {@code budget} queued chunk scans through {@code scanner}. */
    public void scanBudget(MinecraftClient mc, int budget, ChunkScanner scanner) {
        int done = 0;
        long now = System.nanoTime();
        if (this.scannedAt.size() > 8192) {
            long cutoff = now - this.rescanNanos * 4L;
            this.scannedAt.values().removeIf(at -> at < cutoff);
        }
        while (done < budget) {
            Long key = this.scanQueue.pollFirst();
            if (key == null) {
                return;
            }
            if (this.isScannedFresh(key, now)) {
                continue;
            }
            this.scannedAt.put(key, now);
            int cx = ChunkPos.getPackedX(key);
            int cz = ChunkPos.getPackedZ(key);
            WorldChunk chunk = mc.world.getChunkManager().getWorldChunk(cx, cz);
            if (chunk != null) {
                scanner.scan(mc.world, chunk, key, this.sink);
            }
            done++;
        }
    }

    /** Drops scan timestamps older than {@code nanos} (forces rescan on next enqueue). */
    public void expireScannedOlderThan(long nanos) {
        long cutoff = System.nanoTime() - nanos;
        this.scannedAt.values().removeIf(at -> at < cutoff);
    }

    /** Rebuilds base/suspect render sets from the signal book at {@code now}. */
    public void refreshShown(long now, float baseThreshold) {
        float suspect = baseThreshold * 0.5F;
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.suspectAlpha.clear();
        for (SignalBook.View signal : this.signals.snapshot(now, suspect, 512)) {
            if (signal.score() >= baseThreshold) {
                this.shownBases.add(signal.chunkKey());
            } else {
                this.shownSuspects.add(signal.chunkKey());
                // Grade alpha: suspect floor -> 90, base threshold -> 255.
                float fraction = suspect <= 0.0F ? 1.0F
                        : Math.max(0.0F, Math.min(1.0F, (signal.score() - suspect) / Math.max(0.5F, baseThreshold - suspect)));
                this.suspectAlpha.put(signal.chunkKey(), (int) Math.round(90.0F + fraction * 165.0F));
            }
        }
        this.signals.prune(now, 0.05F);
    }

    public SignalBook signals() {
        return this.signals;
    }

    public LongOpenHashSet shownBases() {
        return this.shownBases;
    }

    public LongOpenHashSet shownSuspects() {
        return this.shownSuspects;
    }

    /** Chat-notifies once per chunk per cooldown, when the owner's notifications are on. */
    public void maybeNotify(ClientModule owner, long key, SignalBook.View signal, long now, String label) {
        Long last = this.notifiedAt.get(key);
        if (last != null && now - last < NOTIFY_COOLDOWN_NANOS) {
            return;
        }
        this.notifiedAt.put(key, now);
        if (!owner.notificationsOn()) {
            return;
        }
        int x = (ChunkPos.getPackedX(key) << 4) + 8;
        int z = (ChunkPos.getPackedZ(key) << 4) + 8;
        ModuleChat.send(owner, ModuleChat.body()
                .text(label + " ").coords(x, 0, z)
                .text(String.format(Locale.ROOT, " score %.1f", signal.score()))
                .text(" [" + signal.summary() + "]"));
    }

    /** Common render: bases + suspects plates with optional tracers. */
    public void render(Render3DEvent event, boolean renderEnabled, boolean tracersEnabled,
                       int baseArgb, int suspectArgb) {
        if (!renderEnabled || this.shownBases.isEmpty() && this.shownSuspects.isEmpty()) {
            return;
        }
        if (!this.shownBases.isEmpty()) {
            this.overlay.draw(this.shownBases, baseArgb, event.partialTick);
            if (tracersEnabled) {
                this.areas.drawTracers(this.shownBases, ChunkOverlay.MARKER_Y, ColorHelper.fullAlpha(baseArgb));
            }
        }
        if (!this.shownSuspects.isEmpty()) {
            // Score-graded dimming (5 alpha buckets, 90..255) — parity with
            // DonutBaseHunter's suspect grading, shared by all support users.
            LongOpenHashSet[] buckets = new LongOpenHashSet[5];
            for (int i = 0; i < buckets.length; i++) {
                buckets[i] = new LongOpenHashSet();
            }
            for (long key : this.shownSuspects) {
                int alpha = this.suspectAlpha.getOrDefault(key, 179);
                int bucket = Math.max(0, Math.min(4, (alpha - 90) / 34));
                buckets[bucket].add(key);
            }
            for (int i = 0; i < buckets.length; i++) {
                if (buckets[i].isEmpty()) {
                    continue;
                }
                int alpha = 90 + i * 34;
                int fill = (alpha << 24) | (suspectArgb & 0x00FFFFFF);
                this.overlay.draw(buckets[i], fill, event.partialTick);
                if (tracersEnabled) {
                    this.areas.drawTracers(buckets[i], ChunkOverlay.MARKER_Y, ColorHelper.fullAlpha(fill));
                }
            }
        }
    }

    /** True when section {@code index} (bottom-relative) sits below the ceiling. */
    public static boolean sectionBelowCeiling(ClientWorld world, int index, int ceilingExclusive) {
        int topY = (world.getBottomSectionCoord() + index) * 16 + 15;
        return topY < ceilingExclusive;
    }
}
