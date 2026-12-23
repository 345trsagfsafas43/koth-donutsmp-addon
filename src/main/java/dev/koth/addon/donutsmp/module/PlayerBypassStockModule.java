package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ChunkSnapshotBook;
import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.PacketReceiveNettyEvent;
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
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's stock Player Bypass mechanism (dev.koth.donut.finder.PlayerBypass):
 * photograph each loaded chunk's sections, diff on re-arrival. A re-sent chunk whose
 * sections actually changed was simulated while out of view. Upgraded: feeds the fused
 * SignalBook (CHUNK_TICKED is strong evidence, and construction scan rides along),
 * so stock diff + resend + tick + frozen cross-confirm instead of standing alone.
 * Stock internals stay untouched; optional mirror toggle drives the host singleton
 * through its public API only.
 */
@Environment(EnvType.CLIENT)
public final class PlayerBypassStockModule extends ClientModule {
    public static final String NAME = "Player Bypass (Stock)";

    private static final float TICKED_WEIGHT = 8.0F;
    private static final float CONSTRUCTION_WEIGHT = 6.0F;
    private static final int MAX_SNAPSHOTS = 1024;
    private static final int MIN_CONSTRUCTION_BLOCKS = 8;
    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting minChanged = this.addSetting("min-changed-sections", new NumberSetting("Min Changed Sections", 1.0F, 1.0F, 12.0F).step(1.0F));
    private final NumberSetting minScore = this.addSetting("min-score", new NumberSetting("Min Score", 8.0F, 1.0F, 40.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));

    private final ChunkSnapshotBook snapshots = new ChunkSnapshotBook(MAX_SNAPSHOTS);
    private final SignalBook signals = new SignalBook(45.0F);
    private final ChunkOverlay overlay = new ChunkOverlay();
    private final ChunkAreas areas = new ChunkAreas();
    private final LongOpenHashSet shownBases = new LongOpenHashSet();
    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();
    private final java.util.HashMap<Long, Long> notifiedAt = new java.util.HashMap<>();
    private ClientWorld lastWorld;
    private int ticks;

    public PlayerBypassStockModule() {
        super(NAME, "KOTH stock Player Bypass port: chunk-section snapshot diff fused into SignalBook.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.snapshots.clear();
        this.signals.clear();
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.notifiedAt.clear();
        this.ticks = 0;
        this.lastWorld = MinecraftClient.getInstance().world;
    }

    @Override
    protected void onDisable() {
        this.snapshots.clear();
        this.signals.clear();
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.lastWorld = null;
    }

    @EventHandler
    public void onPacket(PacketReceiveNettyEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (event.packet instanceof GameJoinS2CPacket) {
            mc.execute(() -> {
                if (this.isEnabled()) {
                    this.snapshots.clear();
                    this.signals.clear();
                    this.lastWorld = mc.world;
                }
            });
        } else if (event.packet instanceof ChunkDataS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            mc.execute(() -> this.onChunkData(mc, chunkX, chunkZ));
        }
    }

    private void onChunkData(MinecraftClient mc, int chunkX, int chunkZ) {
        if (!this.isEnabled() || mc.world == null) {
            return;
        }
        WorldChunk chunk = mc.world.getChunkManager().getWorldChunk(chunkX, chunkZ);
        if (chunk == null) {
            return;
        }
        long key = ChunkPos.toLong(chunkX, chunkZ);
        long now = System.nanoTime();
        ChunkSnapshotBook.SectionSig[] shot = this.photograph(mc.world, chunk);
        int changed = this.snapshots.put(key, shot);
        if (changed >= this.minChanged.getInt()) {
            this.signals.add(key, SignalBook.Kind.CHUNK_TICKED, TICKED_WEIGHT, now,
                    "sections changed x" + changed);
        }
        int construction = 0;
        String detail = null;
        for (ChunkSnapshotBook.SectionSig sig : shot) {
            if (sig != null && sig.constructionCount() > construction) {
                construction = sig.constructionCount();
                detail = "construction x" + construction;
            }
        }
        if (construction >= MIN_CONSTRUCTION_BLOCKS && detail != null) {
            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, CONSTRUCTION_WEIGHT, now, detail);
        }
    }

    /** Per-section signatures below the base ceiling: general fold, construction fold, present count. */
    private ChunkSnapshotBook.SectionSig[] photograph(ClientWorld world, WorldChunk chunk) {
        ChunkSection[] sections = chunk.getSectionArray();
        int bottom = world.getBottomSectionCoord();
        ChunkSnapshotBook.SectionSig[] out = new ChunkSnapshotBook.SectionSig[sections.length];
        for (int i = 0; i < sections.length; i++) {
            int topY = (bottom + i) * 16 + 15;
            if (topY >= 62) {
                out[i] = ChunkSnapshotBook.SectionSig.EMPTY;
                continue;
            }
            long[] general = {ChunkSnapshotBook.fold(0L, i)};
            long[] construction = {0L};
            int[] present = {0};
            int[] constructionCount = {0};
            sections[i].getBlockStateContainer().count((state, count) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                present[0] += count;
                int rawId = Registries.BLOCK.getRawId(state.getBlock());
                general[0] = ChunkSnapshotBook.fold(general[0], ((long) rawId << 32) | (count & 0xFFFFFFFFL));
                if (ConstructionScan.isConstruction(state)) {
                    constructionCount[0] += count;
                    construction[0] = ChunkSnapshotBook.fold(construction[0], ((long) rawId << 32) | (count & 0xFFFFFFFFL));
                }
            });
            out[i] = new ChunkSnapshotBook.SectionSig(general[0], construction[0], present[0], constructionCount[0]);
        }
        return out;
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        if (mc.world != this.lastWorld) {
            this.lastWorld = mc.world;
            this.snapshots.clear();
            this.signals.clear();
            this.shownBases.clear();
            this.shownSuspects.clear();
        }
        this.signals.setMemorySeconds(this.memorySeconds.get());
        if (++this.ticks % 5 != 0) {
            return;
        }
        long now = System.nanoTime();
        this.shownBases.clear();
        this.shownSuspects.clear();
        float base = this.minScore.get();
        float suspect = base * 0.5F;
        for (SignalBook.View signal : this.signals.snapshot(now, suspect, 512)) {
            long key = signal.chunkKey();
            if (signal.score() >= base) {
                this.shownBases.add(key);
                this.maybeNotify(key, signal, now);
            } else {
                this.shownSuspects.add(key);
            }
        }
        this.signals.prune(now, 0.05F);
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
                .text("stock bypass candidate ").coords(x, 0, z)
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
}
