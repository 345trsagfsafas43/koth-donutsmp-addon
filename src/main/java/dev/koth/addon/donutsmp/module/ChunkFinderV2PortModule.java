package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ChunkSnapshotBook;
import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.GrowthSignals;
import dev.koth.addon.donutsmp.engine.LightClassifier;
import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.donutsmp.engine.StorageCensus;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.ColorSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.Registries;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's ChunkFinderV2 (ChunkAnalysis, EntitySignals, GeodeResult, Region):
 * the v2 fused analysis — construction + geode growth + snapshot diff + nearby
 * entity activity in one budgeted pass. Upgraded: all four families land in the
 * shared SignalBook; entity signals come from the loaded mob census, read-only.
 */
@Environment(EnvType.CLIENT)
public final class ChunkFinderV2PortModule extends ClientModule {
    public static final String NAME = "ChunkFinderV2";

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 6.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final NumberSetting rescanSeconds = this.addSetting("rescan-seconds", new NumberSetting("Rescan (s)", 30.0F, 5.0F, 300.0F).step(5.0F));

    private final EnginePortSupport support = new EnginePortSupport();
    private final ChunkSnapshotBook snapshots = new ChunkSnapshotBook(1024);
    private int ticks;

    public ChunkFinderV2PortModule() {
        super(NAME, "KOTH ChunkFinderV2 port: fused v2 chunk analysis.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.support.clear();
        this.snapshots.clear();
        this.ticks = 0;
    }

    @Override
    protected void onDisable() {
        this.support.clear();
        this.snapshots.clear();
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        this.support.onWorldChange(mc.world);
        this.support.signals().setMemorySeconds(this.memorySeconds.get());
        this.support.setRescanSeconds(this.rescanSeconds.get());
        this.support.enqueueNearby(mc);
        this.support.scanBudget(mc, this.scanSpeed.getInt(), this::scanChunk);
        if (++this.ticks % 5 != 0) {
            return;
        }
        long now = System.nanoTime();
        this.support.refreshShown(now, 12.0F);
        for (SignalBook.View signal : this.support.signals().snapshot(now, 12.0F, 16)) {
            this.support.maybeNotify(this, signal.chunkKey(), signal, now, "chunkfinderv2");
        }
    }

    private void scanChunk(ClientWorld world, WorldChunk chunk, long key, EnginePortSupport.SignalSink sink) {
        ChunkSection[] sections = chunk.getSectionArray();
        ChunkSnapshotBook.SectionSig[] shot = new ChunkSnapshotBook.SectionSig[sections.length];
        int amethyst = 0;
        int bestConstruction = 0;
        String constructionDetail = null;
        for (int si = 0; si < sections.length; si++) {
            if (!EnginePortSupport.sectionBelowCeiling(world, si, LightClassifier.BASE_DETECT_CEILING_Y)) {
                shot[si] = ChunkSnapshotBook.SectionSig.EMPTY;
                continue;
            }
            int construction = ConstructionScan.countConstruction(sections[si]);
            if (construction > bestConstruction) {
                bestConstruction = construction;
                constructionDetail = "v2 construct x" + construction;
            }
            long[] general = {ChunkSnapshotBook.fold(0L, si)};
            int[] present = {0};
            int[] buds = {0};
            sections[si].getBlockStateContainer().count((state, n) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                present[0] += n;
                int rawId = Registries.BLOCK.getRawId(state.getBlock());
                general[0] = ChunkSnapshotBook.fold(general[0], ((long) rawId << 32) | (n & 0xFFFFFFFFL));
                var block = state.getBlock();
                if (block == Blocks.BUDDING_AMETHYST || block == Blocks.SMALL_AMETHYST_BUD
                        || block == Blocks.MEDIUM_AMETHYST_BUD || block == Blocks.LARGE_AMETHYST_BUD
                        || block == Blocks.AMETHYST_CLUSTER || block == Blocks.AMETHYST_BLOCK) {
                    buds[0] += n;
                }
            });
            amethyst += buds[0];
            shot[si] = new ChunkSnapshotBook.SectionSig(general[0], 0L, present[0], 0);
        }
        if (bestConstruction >= 8 && constructionDetail != null) {
            sink.add(key, SignalBook.Kind.CONSTRUCTION, 6.0F, constructionDetail);
        }
        float growth = GrowthSignals.evidence(GrowthSignals.Kind.AMETHYST, amethyst);
        if (growth > 0.0F) {
            sink.add(key, SignalBook.Kind.GROWTH, growth, "v2 geode x" + amethyst);
        }
        int changed = this.snapshots.put(key, shot);
        if (changed > 0) {
            sink.add(key, SignalBook.Kind.CHUNK_TICKED, 8.0F, "v2 sections changed x" + changed);
        }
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
            sink.add(key, SignalBook.Kind.CONSTRUCTION, census,
                    "v2 census storage x" + storage + " spawner x" + spawners);
        }
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        this.support.render(event, this.render.get(), this.tracers.get(),
                this.baseColor.argb(), this.suspectColor.argb());
    }
}
