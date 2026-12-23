package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.GeodeJudge;
import dev.koth.addon.donutsmp.engine.GrowthSignals;
import dev.koth.addon.donutsmp.engine.SignalBook;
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
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's SusChunkFinderV2 (ChunkScore, Flag, Zone, SusV2ZoneNoticePolicy):
 * zone-merged sus scoring. Upgraded: per-chunk growth + construction scores fuse
 * into the shared SignalBook; the notice policy (cooldown-gated zone alerts) is
 * the EnginePortSupport notify path. Read-only budgeted scans.
 */
@Environment(EnvType.CLIENT)
public final class SusV2PortModule extends ClientModule {
    public static final String NAME = "SusChunkFinderV2";

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -65409));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 8.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final NumberSetting rescanSeconds = this.addSetting("rescan-seconds", new NumberSetting("Rescan (s)", 30.0F, 5.0F, 300.0F).step(5.0F));
    private final NumberSetting mergeRadius = this.addSetting("merge-radius", new NumberSetting("Merge Radius", 3.0F, 1.0F, 8.0F).step(1.0F));
    // Stock Notifications = Toast (Toast/Chat/Off). The fx host has no toast
    // surface verified — modes map: Chat = centroid chat lines (this),
    // Off = noticeChat off. Toast stays unimplemented by host-API limit, not
    // by choice; do not claim toast parity.
    private final dev.koth.addon.fx.module.setting.BooleanSetting noticeChat =
            this.addSetting("notice-chat", new BooleanSetting("Notice Chat", true));

    private final EnginePortSupport support = new EnginePortSupport();
    private int ticks;

    public SusV2PortModule() {
        super(NAME, "KOTH SusChunkFinderV2 port: zone-merged sus scoring.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.support.clear();
        this.ticks = 0;
    }

    @Override
    protected void onDisable() {
        this.support.clear();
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
        // Zone-notice policy (stock SusV2ZoneNoticePolicy): coalesce nearby
        // flags within Merge Radius into one centroid announcement per window.
        if (this.noticeChat.get()) {
            this.announceZones(now);
        }
    }

    /** Stock parity: merged-zone centroid notices (one per Merge Radius cluster). */
    private void announceZones(long now) {
        java.util.List<SignalBook.View> hot =
                this.support.signals().snapshot(now, 12.0F, 64);
        if (hot.isEmpty()) {
            return;
        }
        int radius = this.mergeRadius.getInt();
        java.util.Set<Long> used = new java.util.HashSet<>();
        for (SignalBook.View seed : hot) {
            if (used.contains(seed.chunkKey())) {
                continue;
            }
            double wSum = 0;
            double cxSum = 0;
            double czSum = 0;
            int members = 0;
            for (SignalBook.View other : hot) {
                int d = dev.koth.addon.donutsmp.engine.BypassMath.chunkDistance(
                        net.minecraft.util.math.ChunkPos.getPackedX(seed.chunkKey()),
                        net.minecraft.util.math.ChunkPos.getPackedZ(seed.chunkKey()),
                        net.minecraft.util.math.ChunkPos.getPackedX(other.chunkKey()),
                        net.minecraft.util.math.ChunkPos.getPackedZ(other.chunkKey()));
                if (d <= radius) {
                    used.add(other.chunkKey());
                    double w = Math.max(0.1, other.score());
                    cxSum += net.minecraft.util.math.ChunkPos.getPackedX(other.chunkKey()) * w;
                    czSum += net.minecraft.util.math.ChunkPos.getPackedZ(other.chunkKey()) * w;
                    wSum += w;
                    members++;
                }
            }
            if (wSum <= 0) {
                continue;
            }
            int ccx = (int) Math.round(cxSum / wSum);
            int ccz = (int) Math.round(czSum / wSum);
            long centroidKey = net.minecraft.util.math.ChunkPos.toLong(ccx, ccz);
            SignalBook.View rep = this.support.signals().view(seed.chunkKey(), now);
            if (rep != null) {
                this.support.maybeNotify(this, centroidKey, rep, now,
                        "sus-v2 zone x" + members);
            }
        }
    }

    private void scanChunk(ClientWorld world, WorldChunk chunk, long key, EnginePortSupport.SignalSink sink) {
        ChunkSection[] sections = chunk.getSectionArray();
        int amethyst = 0;
        int bestConstruction = 0;
        for (int si = 0; si < sections.length; si++) {
            if (!EnginePortSupport.sectionBelowCeiling(world, si, 62)) {
                continue;
            }
            bestConstruction = Math.max(bestConstruction, ConstructionScan.countConstruction(sections[si]));
            int[] buds = {0};
            sections[si].getBlockStateContainer().count((state, n) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                var block = state.getBlock();
                if (block == Blocks.BUDDING_AMETHYST || block == Blocks.SMALL_AMETHYST_BUD
                        || block == Blocks.MEDIUM_AMETHYST_BUD || block == Blocks.LARGE_AMETHYST_BUD
                        || block == Blocks.AMETHYST_CLUSTER) {
                    buds[0] += n;
                }
            });
            amethyst += buds[0];
        }
        float growth = GrowthSignals.evidence(GrowthSignals.Kind.AMETHYST, amethyst);
        if (growth > 0.0F) {
            sink.add(key, SignalBook.Kind.GROWTH, growth, "v2 zone amethyst x" + amethyst);
        }
        // Skid upgrade (Purxiy GeodeJudge): a chunk-sized amethyst body with
        // grown crystals reads as a judged geode, not raw bud count.
        if (amethyst >= GeodeJudge.MIN_BODY) {
            int grownCrystals = Math.min(amethyst, Math.max(0, amethyst - 4));
            GeodeJudge.Verdict verdict = GeodeJudge.judge(new GeodeJudge.Counts(
                    amethyst, amethyst, amethyst, grownCrystals, amethyst, amethyst * 4, 0));
            float judged = GeodeJudge.weight(verdict);
            if (judged > 0.0F) {
                sink.add(key, SignalBook.Kind.GROWTH, judged,
                        "v2 geode " + verdict + " x" + amethyst);
            }
        }
        if (bestConstruction >= 8) {
            sink.add(key, SignalBook.Kind.CONSTRUCTION, 6.0F, "v2 zone construct x" + bestConstruction);
        }
        // Run-length upgrade (parity with Sus Chunk Scanner): tall kelp/bamboo
        // columns and long vines/dripstone are witnesses, raw counts are not.
        java.util.Map<GrowthSignals.Kind, java.util.List<Integer>> runs = this.measureRuns(world, chunk);
        for (GrowthSignals.Kind kind : java.util.EnumSet.of(
                GrowthSignals.Kind.KELP, GrowthSignals.Kind.BAMBOO,
                GrowthSignals.Kind.VINES, GrowthSignals.Kind.DRIPSTONE)) {
            float runEvidence = GrowthSignals.runEvidence(kind,
                    runs.getOrDefault(kind, java.util.List.of()).stream().mapToInt(Integer::intValue).toArray());
            if (runEvidence > 0.0F) {
                sink.add(key, SignalBook.Kind.GROWTH, runEvidence,
                        "v2 run " + kind.title + " x" + runs.getOrDefault(kind, java.util.List.of()).size());
            }
        }
    }

    /** One-pass column measurement (see SusChunkPortModule.measureRuns). */
    private java.util.Map<GrowthSignals.Kind, java.util.List<Integer>> measureRuns(
            ClientWorld world, WorldChunk chunk) {
        java.util.Map<GrowthSignals.Kind, java.util.List<Integer>> out = new java.util.HashMap<>();
        int baseX = chunk.getPos().getStartX();
        int baseZ = chunk.getPos().getStartZ();
        int ceiling = 62;
        int bottomY = world.getBottomSectionCoord() * 16;
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int x = baseX + lx;
                int z = baseZ + lz;
                int kelpRun = 0;
                int bambooRun = 0;
                int kelpBest = 0;
                int bambooBest = 0;
                for (int y = bottomY; y < ceiling; y++) {
                    var block = world.getBlockState(new net.minecraft.util.math.BlockPos(x, y, z)).getBlock();
                    if (block == Blocks.KELP || block == Blocks.KELP_PLANT) {
                        kelpRun++;
                        kelpBest = Math.max(kelpBest, kelpRun);
                    } else {
                        kelpRun = 0;
                    }
                    if (block == Blocks.BAMBOO) {
                        bambooRun++;
                        bambooBest = Math.max(bambooBest, bambooRun);
                    } else {
                        bambooRun = 0;
                    }
                }
                if (kelpBest >= GrowthSignals.runThreshold(GrowthSignals.Kind.KELP)) {
                    out.computeIfAbsent(GrowthSignals.Kind.KELP, ignored -> new java.util.ArrayList<>()).add(kelpBest);
                }
                if (bambooBest >= GrowthSignals.runThreshold(GrowthSignals.Kind.BAMBOO)) {
                    out.computeIfAbsent(GrowthSignals.Kind.BAMBOO, ignored -> new java.util.ArrayList<>()).add(bambooBest);
                }
                int vineRun = 0;
                int dripRun = 0;
                for (int y = ceiling - 1; y >= bottomY; y--) {
                    var block = world.getBlockState(new net.minecraft.util.math.BlockPos(x, y, z)).getBlock();
                    boolean vine = block == Blocks.VINE || block == Blocks.WEEPING_VINES
                            || block == Blocks.WEEPING_VINES_PLANT || block == Blocks.TWISTING_VINES
                            || block == Blocks.TWISTING_VINES_PLANT;
                    boolean drip = block == Blocks.POINTED_DRIPSTONE;
                    vineRun = vine ? vineRun + 1 : 0;
                    dripRun = drip ? dripRun + 1 : 0;
                    if (vineRun >= GrowthSignals.runThreshold(GrowthSignals.Kind.VINES)) {
                        var below = world.getBlockState(new net.minecraft.util.math.BlockPos(x, y - 1, z)).getBlock();
                        boolean continues = below == Blocks.VINE || below == Blocks.WEEPING_VINES
                                || below == Blocks.WEEPING_VINES_PLANT || below == Blocks.TWISTING_VINES
                                || below == Blocks.TWISTING_VINES_PLANT;
                        if (!continues) {
                            out.computeIfAbsent(GrowthSignals.Kind.VINES, ignored -> new java.util.ArrayList<>()).add(vineRun);
                        }
                    }
                    if (dripRun >= GrowthSignals.runThreshold(GrowthSignals.Kind.DRIPSTONE)) {
                        var below = world.getBlockState(new net.minecraft.util.math.BlockPos(x, y - 1, z)).getBlock();
                        if (below != Blocks.POINTED_DRIPSTONE) {
                            out.computeIfAbsent(GrowthSignals.Kind.DRIPSTONE, ignored -> new java.util.ArrayList<>()).add(dripRun);
                        }
                    }
                }
            }
        }
        return out;
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        this.support.render(event, this.render.get(), this.tracers.get(),
                this.baseColor.argb(), this.suspectColor.argb());
    }
}
