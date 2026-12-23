package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ChunkSnapshotBook;
import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.GrowthSignals;
import dev.koth.addon.donutsmp.engine.LightClassifier;
import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.donutsmp.engine.StorageCensus;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.ColorSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import dev.koth.addon.fx.util.ChunkAreas;
import dev.koth.addon.fx.util.ChunkOverlay;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's Deepscan Chunk Finder (dev.koth.donut.module.DeepscanChunkFinderModule
 * + DeepscanWorker + ChunkLightCandidateScanner): one deep pass per chunk fusing
 * every evidence family — construction, growth, snapshot-diff, uniform light.
 * Upgraded: single budgeted pass on the client thread (stock runs an executor);
 * all four signals land in the shared SignalBook instead of a separate renderer.
 */
@Environment(EnvType.CLIENT)
public final class DeepscanPortModule extends ClientModule {
    public static final String NAME = "Deepscan Chunk Finder";

    private static final int MIN_CONSTRUCTION_BLOCKS = 8;
    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -13669377));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 6.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));

    private final SignalBook signals = new SignalBook(45.0F);
    private final ChunkSnapshotBook snapshots = new ChunkSnapshotBook(1024);
    private final ChunkOverlay overlay = new ChunkOverlay();
    private final ChunkAreas areas = new ChunkAreas();
    private final ArrayDeque<Long> scanQueue = new ArrayDeque<>();
    private final java.util.HashMap<Long, Long> scannedAt = new java.util.HashMap<>();
    private static final long RESCAN_NANOS = 30_000_000_000L;
    private final LongOpenHashSet shownBases = new LongOpenHashSet();
    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();
    private final java.util.HashMap<Long, Long> notifiedAt = new java.util.HashMap<>();
    private ClientWorld lastWorld;
    private int ticks;

    public DeepscanPortModule() {
        super(NAME, "KOTH Deepscan port: one deep fused pass per chunk.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.signals.clear();
        this.snapshots.clear();
        this.scanQueue.clear();
        this.scannedAt.clear();
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.notifiedAt.clear();
        this.ticks = 0;
        this.lastWorld = MinecraftClient.getInstance().world;
    }

    @Override
    protected void onDisable() {
        this.signals.clear();
        this.snapshots.clear();
        this.scanQueue.clear();
        this.scannedAt.clear();
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.lastWorld = null;
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        if (mc.world != this.lastWorld) {
            this.lastWorld = mc.world;
            this.signals.clear();
            this.snapshots.clear();
            this.scanQueue.clear();
            this.scannedAt.clear();
            this.shownBases.clear();
            this.shownSuspects.clear();
        }
        this.enqueueNearby(mc);
        this.signals.setMemorySeconds(this.memorySeconds.get());
        this.scanBudget(mc, this.scanSpeed.getInt());
        if (++this.ticks % 5 != 0) {
            return;
        }
        long now = System.nanoTime();
        this.shownBases.clear();
        this.shownSuspects.clear();
        for (SignalBook.View signal : this.signals.snapshot(now, 4.0F, 512)) {
            long key = signal.chunkKey();
            if (signal.score() >= 12.0F) {
                this.shownBases.add(key);
                this.maybeNotify(key, signal, now);
            } else {
                this.shownSuspects.add(key);
            }
        }
        this.signals.prune(now, 0.05F);
    }

    private void enqueueNearby(MinecraftClient mc) {
        int pcx = mc.player.getBlockPos().getX() >> 4;
        int pcz = mc.player.getBlockPos().getZ() >> 4;
        int range = Math.max(2, mc.options.getViewDistance().getValue());
        ClientChunkManager manager = mc.world.getChunkManager();
        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                long key = ChunkPos.toLong(cx, cz);
                if (this.isScannedFresh(key) || this.scanQueue.contains(key)) {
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

    private void scanBudget(MinecraftClient mc, int budget) {
        int done = 0;
        while (done < budget) {
            Long key = this.scanQueue.pollFirst();
            if (key == null) {
                return;
            }
            if (this.isScannedFresh(key)) {
                continue;
            }
            this.scannedAt.put(key, System.nanoTime());
            if (this.scannedAt.size() > 8192) {
                long cutoff = System.nanoTime() - RESCAN_NANOS * 4L;
                this.scannedAt.values().removeIf(at -> at < cutoff);
            }
            int cx = ChunkPos.getPackedX(key);
            int cz = ChunkPos.getPackedZ(key);
            WorldChunk chunk = mc.world.getChunkManager().getWorldChunk(cx, cz);
            if (chunk != null) {
                this.scanChunk(mc.world, chunk, key);
            }
            done++;
        }
    }

    private void scanChunk(ClientWorld world, WorldChunk chunk, long key) {
        long now = System.nanoTime();
        int bottom = world.getBottomSectionCoord();
        ChunkSection[] sections = chunk.getSectionArray();
        ChunkSnapshotBook.SectionSig[] shot = new ChunkSnapshotBook.SectionSig[sections.length];
        int amethyst = 0;
        int bestConstruction = 0;
        String constructionDetail = null;
        for (int si = 0; si < sections.length; si++) {
            int topY = (bottom + si) * 16 + 15;
            if (topY >= LightClassifier.BASE_DETECT_CEILING_Y) {
                shot[si] = ChunkSnapshotBook.SectionSig.EMPTY;
                continue;
            }
            long[] general = {ChunkSnapshotBook.fold(0L, si)};
            int[] present = {0};
            int[] constructionCount = {0};
            int construction = ConstructionScan.countConstruction(sections[si]);
            if (construction > bestConstruction) {
                bestConstruction = construction;
                constructionDetail = "deepscan construct x" + construction + " @y<=" + topY;
            }
            sections[si].getBlockStateContainer().count((state, count) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                present[0] += count;
                int rawId = Registries.BLOCK.getRawId(state.getBlock());
                general[0] = ChunkSnapshotBook.fold(general[0], ((long) rawId << 32) | (count & 0xFFFFFFFFL));
                if (ConstructionScan.isConstruction(state)) {
                    constructionCount[0] += count;
                }
            });
            int[] buds = {0};
            sections[si].getBlockStateContainer().count((state, count) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                var block = state.getBlock();
                if (block == Blocks.BUDDING_AMETHYST || block == Blocks.SMALL_AMETHYST_BUD
                        || block == Blocks.MEDIUM_AMETHYST_BUD || block == Blocks.LARGE_AMETHYST_BUD
                        || block == Blocks.AMETHYST_CLUSTER || block == Blocks.AMETHYST_BLOCK) {
                    buds[0] += count;
                }
            });
            amethyst += buds[0];
            shot[si] = new ChunkSnapshotBook.SectionSig(general[0], 0L, present[0], constructionCount[0]);
        }
        if (bestConstruction >= MIN_CONSTRUCTION_BLOCKS && constructionDetail != null) {
            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, 6.0F, now, constructionDetail);
        }
        float growth = GrowthSignals.evidence(GrowthSignals.Kind.AMETHYST, amethyst);
        if (growth > 0.0F) {
            this.signals.add(key, SignalBook.Kind.GROWTH, growth, now, "deepscan amethyst x" + amethyst);
        }
        int changed = this.snapshots.put(key, shot);
        if (changed > 0) {
            this.signals.add(key, SignalBook.Kind.CHUNK_TICKED, 8.0F, now, "deepscan sections changed x" + changed);
        }
        // Storage census parity (BlockESP/AntiESP): synced storage/spawner
        // block-entities are stronger than palette material alone.
        int storage = 0;
        int spawners = 0;
        try {
            var entities = chunk.getBlockEntities();
            if (entities != null) {
                for (var blockEntity : entities.values()) {
                    if (blockEntity == null || blockEntity.getPos() == null
                            || blockEntity.getPos().getY() >= LightClassifier.BASE_DETECT_CEILING_Y) {
                        continue;
                    }
                    if (StorageCensus.isSpawner(blockEntity)) {
                        spawners++;
                    } else if (StorageCensus.isStorage(blockEntity)) {
                        storage++;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            storage = 0;
            spawners = 0;
        }
        float census = StorageCensus.evidence(storage, spawners);
        if (census > 0.0F) {
            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, census, now,
                    "deepscan census storage x" + storage + " spawner x" + spawners);
        }
    }

    private void maybeNotify(long key, SignalBook.View signal, long now) {
        Long last = this.notifiedAt.get(key);
        if (last != null && now - last < NOTIFY_COOLDOWN_NANOS) {
            return;
        }
        this.notifiedAt.put(key, now);
        if (!this.notificationsOn()) {
            return;
        }
        int x = (ChunkPos.getPackedX(key) << 4) + 8;
        int z = (ChunkPos.getPackedZ(key) << 4) + 8;
        ModuleChat.send(this, ModuleChat.body()
                .text("deepscan candidate ").coords(x, 0, z)
                .text(String.format(Locale.ROOT, " score %.1f", signal.score()))
                .text(" [" + signal.summary() + "]"));
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        if (!this.render.get() || this.shownBases.isEmpty() && this.shownSuspects.isEmpty()) {
            return;
        }
        if (!this.shownBases.isEmpty()) {
            int fill = this.baseColor.argb();
            this.overlay.draw(this.shownBases, fill, event.partialTick);
            if (this.tracers.get()) {
                this.areas.drawTracers(this.shownBases, ChunkOverlay.MARKER_Y, ColorHelper.fullAlpha(fill));
            }
        }
        if (!this.shownSuspects.isEmpty()) {
            int fill = this.suspectColor.argb();
            this.overlay.draw(this.shownSuspects, fill, event.partialTick);
            if (this.tracers.get()) {
                this.areas.drawTracers(this.shownSuspects, ChunkOverlay.MARKER_Y, ColorHelper.fullAlpha(fill));
            }
        }
    }
    private boolean isScannedFresh(long key) {
        Long at = this.scannedAt.get(key);
        return at != null && System.nanoTime() - at < RESCAN_NANOS;
    }

}
