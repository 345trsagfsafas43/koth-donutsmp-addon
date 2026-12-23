package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.GrowthSignals;
import dev.koth.addon.donutsmp.engine.SignalBook;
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
import java.util.HashMap;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of the fx render-family SusChunkFinderModule (javap: ClientModule,
 * onPacketApplied/onTick/onRender3D, GeodeSlice/GeodeCluster/ChunkScore):
 * geode-slice growth scoring. Upgraded: slice evidence feeds the shared
 * SignalBook GROWTH kind with the stock WorldSignalType table, budgeted scan.
 * Note: PLAYBOOK warns PacketAppliedEvent has no dispatch sites in KOTH —
 * this port polls on tick instead of subscribing to it.
 */
@Environment(EnvType.CLIENT)
public final class FxSusPortModule extends ClientModule {
    public static final String NAME = "Sus Chunk Finder (fx)";

    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -65409));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 8.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));

    private final SignalBook signals = new SignalBook(45.0F);
    private final ChunkOverlay overlay = new ChunkOverlay();
    private final ChunkAreas areas = new ChunkAreas();
    private final ArrayDeque<Long> scanQueue = new ArrayDeque<>();
    private final java.util.HashMap<Long, Long> scannedAt = new java.util.HashMap<>();
    private static final long RESCAN_NANOS = 30_000_000_000L;
    private final LongOpenHashSet shownBases = new LongOpenHashSet();
    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();
    private final HashMap<Long, Long> notifiedAt = new HashMap<>();
    private ClientWorld lastWorld;
    private int ticks;

    public FxSusPortModule() {
        super(NAME, "KOTH fx Sus Chunk Finder port: geode-slice growth fused.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.signals.clear();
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
        for (SignalBook.View signal : this.signals.snapshot(now, 3.0F, 512)) {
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
        int bottom = world.getBottomSectionCoord();
        ChunkSection[] sections = chunk.getSectionArray();
        int amethyst = 0;
        for (int si = 0; si < sections.length; si++) {
            int topY = (bottom + si) * 16 + 15;
            if (topY >= 62) {
                continue;
            }
            int[] count = {0};
            sections[si].getBlockStateContainer().count((state, n) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                var block = state.getBlock();
                if (block == Blocks.BUDDING_AMETHYST || block == Blocks.SMALL_AMETHYST_BUD
                        || block == Blocks.MEDIUM_AMETHYST_BUD || block == Blocks.LARGE_AMETHYST_BUD
                        || block == Blocks.AMETHYST_CLUSTER) {
                    count[0] += n;
                }
            });
            amethyst += count[0];
        }
        float evidence = GrowthSignals.evidence(GrowthSignals.Kind.AMETHYST, amethyst);
        if (evidence > 0.0F) {
            this.signals.add(key, SignalBook.Kind.GROWTH, evidence, System.nanoTime(),
                    "fx geode slice amethyst x" + amethyst);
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
                .text("fx sus candidate ").coords(x, 0, z)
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
