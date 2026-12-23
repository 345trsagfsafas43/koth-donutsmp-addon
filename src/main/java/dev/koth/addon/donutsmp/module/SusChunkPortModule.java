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
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.BeehiveBlock;
import net.minecraft.block.SweetBerryBushBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's Sus Chunk Scanner (dev.koth.donut.module.SusChunkFinderModule,
 * "Finds long-loaded chunks — bases — via amethyst light & growth"). Upgraded:
 * stock growth evidence (GrowthSignals table, javap-verified from WorldSignalType)
 * feeds the fused SignalBook as GROWTH, so growth + construction + snapshot-diff
 * cross-confirm in one score instead of standing alone. Budgeted scanning
 * (Scan Speed chunks/tick), Classic flat rendering. Run-length upgrade (stock
 * V2 measureRunLength): tall columns count as witnesses, not raw block counts.
 */
@Environment(EnvType.CLIENT)
public final class SusChunkPortModule extends ClientModule {
    public static final String NAME = "Sus Chunk Scanner";

    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting sensitivity = this.addSetting("sensitivity", new NumberSetting("Sensitivity", 3.0F, 1.0F, 10.0F).step(1.0F));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 10.0F, 2.0F, 24.0F).step(2.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final NumberSetting mergeRadius = this.addSetting("merge-radius", new NumberSetting("Merge Radius", 3.0F, 1.0F, 8.0F).step(1.0F));
    private final BooleanSetting smartMode = this.addSetting("smart-mode", new BooleanSetting("Smart Mode", true));
    private final BooleanSetting useAmethyst = this.addSetting("amethyst", new BooleanSetting("Amethyst", true));
    private final BooleanSetting useKelp = this.addSetting("kelp", new BooleanSetting("Kelp", true));
    private final BooleanSetting useBamboo = this.addSetting("bamboo", new BooleanSetting("Bamboo", true));
    private final BooleanSetting useBerries = this.addSetting("berries", new BooleanSetting("Berries", true));
    private final BooleanSetting useVines = this.addSetting("vines", new BooleanSetting("Vines", true));
    private final BooleanSetting useDripstone = this.addSetting("dripstone", new BooleanSetting("Dripstone", true));
    private final BooleanSetting useBeehive = this.addSetting("beehives", new BooleanSetting("Beehives", true));
    private final NumberSetting ceilingY = this.addSetting("ceiling-y", new NumberSetting("Ceiling Y", 62.0F, 0.0F, 62.0F).step(1.0F));
    // Stock Flag Style parity (Beam/Classic): Beam = beacon column + arrow;
    // Classic = flat plates (default, matches prior behavior).
    private final BooleanSetting beamStyle = this.addSetting("beam-style", new BooleanSetting("Beam Style", true));

    private final SignalBook signals = new SignalBook(45.0F);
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

    public SusChunkPortModule() {
        super(NAME, "KOTH Sus Chunk Scanner port: geode-growth witnesses fused into SignalBook.", ModuleCategory.BASE_RAID);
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
        // Stock sensitivity: higher = stricter. Map 1..10 -> min evidence 4..40.
        float base = 4.0F + (this.sensitivity.get() - 1.0F) * 4.0F;
        float suspect = base * 0.5F;
        this.shownBases.clear();
        this.shownSuspects.clear();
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

    private void enqueueNearby(MinecraftClient mc) {
        int pcx = mc.player.getBlockPos().getX() >> 4;
        int pcz = mc.player.getBlockPos().getZ() >> 4;
        int view = Math.max(2, mc.options.getViewDistance().getValue());
        ClientChunkManager manager = mc.world.getChunkManager();
        for (int dx = -view; dx <= view; dx++) {
            for (int dz = -view; dz <= view; dz++) {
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
        if (this.scanQueue.size() > 4096) {
            while (this.scanQueue.size() > 4096) {
                this.scanQueue.pollFirst();
            }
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
        int kelp = 0;
        int bamboo = 0;
        int berries = 0;
        int vines = 0;
        int dripstone = 0;
        int beehive = 0;
        for (int si = 0; si < sections.length; si++) {
            int topY = (bottom + si) * 16 + 15;
            if (topY >= this.ceilingY.getInt()) {
                continue;
            }
            int[] counts = new int[7];
            sections[si].getBlockStateContainer().count((state, count) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                Block block = state.getBlock();
                if (this.useAmethyst.get() && (block == Blocks.BUDDING_AMETHYST || block == Blocks.AMETHYST_BLOCK
                        || block == Blocks.SMALL_AMETHYST_BUD || block == Blocks.MEDIUM_AMETHYST_BUD
                        || block == Blocks.LARGE_AMETHYST_BUD || block == Blocks.AMETHYST_CLUSTER)) {
                    counts[0] += count;
                } else if (this.useKelp.get() && (block == Blocks.KELP || block == Blocks.KELP_PLANT)) {
                    counts[1] += count;
                } else if (this.useBamboo.get() && block == Blocks.BAMBOO) {
                    counts[2] += count;
                } else if (this.useBerries.get() && block == Blocks.SWEET_BERRY_BUSH
                        && state.get(SweetBerryBushBlock.AGE) >= SweetBerryBushBlock.MAX_AGE) {
                    counts[3] += count;
                } else if (this.useVines.get() && (block == Blocks.VINE || block == Blocks.WEEPING_VINES
                        || block == Blocks.WEEPING_VINES_PLANT || block == Blocks.TWISTING_VINES
                        || block == Blocks.TWISTING_VINES_PLANT)) {
                    counts[4] += count;
                } else if (this.useDripstone.get() && block == Blocks.POINTED_DRIPSTONE) {
                    counts[5] += count;
                } else if (this.useBeehive.get() && (block == Blocks.BEEHIVE || block == Blocks.BEE_NEST)) {
                    try {
                        if (state.get(BeehiveBlock.HONEY_LEVEL) >= BeehiveBlock.FULL_HONEY_LEVEL) {
                            counts[6] += count;
                        }
                    } catch (IllegalArgumentException ignored) {
                        counts[6] += count;
                    }
                }
            });
            amethyst += counts[0];
            kelp += counts[1];
            bamboo += counts[2];
            berries += counts[3];
            vines += counts[4];
            dripstone += counts[5];
            beehive += counts[6];
        }
        // Run-length upgrade: measure over-grown columns in one world pass
        // (stock V2 measureRunLength parity). Raw kelp/bamboo/vine/dripstone
        // block counts no longer count — only tall columns are witnesses.
        java.util.Map<GrowthSignals.Kind, java.util.List<Integer>> runs = this.measureRuns(world, chunk);
        float evidence = GrowthSignals.totalEvidence(amethyst, 0, 0, berries, 0, 0, beehive)
                + GrowthSignals.runEvidence(GrowthSignals.Kind.KELP,
                        runs.getOrDefault(GrowthSignals.Kind.KELP, java.util.List.of()).stream().mapToInt(Integer::intValue).toArray())
                + GrowthSignals.runEvidence(GrowthSignals.Kind.BAMBOO,
                        runs.getOrDefault(GrowthSignals.Kind.BAMBOO, java.util.List.of()).stream().mapToInt(Integer::intValue).toArray())
                + GrowthSignals.runEvidence(GrowthSignals.Kind.VINES,
                        runs.getOrDefault(GrowthSignals.Kind.VINES, java.util.List.of()).stream().mapToInt(Integer::intValue).toArray())
                + GrowthSignals.runEvidence(GrowthSignals.Kind.DRIPSTONE,
                        runs.getOrDefault(GrowthSignals.Kind.DRIPSTONE, java.util.List.of()).stream().mapToInt(Integer::intValue).toArray());
        if (evidence <= 0.0F) {
            return;
        }
        StringBuilder detail = new StringBuilder("growth:");
        if (amethyst > 0) detail.append(" amethyst x").append(amethyst);
        if (kelp > 0) detail.append(" kelp x").append(kelp);
        if (bamboo > 0) detail.append(" bamboo x").append(bamboo);
        if (berries > 0) detail.append(" berries x").append(berries);
        if (vines > 0) detail.append(" vines x").append(vines);
        if (dripstone > 0) detail.append(" dripstone x").append(dripstone);
        if (beehive > 0) detail.append(" beehive x").append(beehive);
        this.signals.add(key, SignalBook.Kind.GROWTH, evidence, System.nanoTime(), detail.toString());
    }

    /**
     * One-pass column measurement: for each (x,z) column in the chunk, walk Y
     * below the ceiling counting consecutive blocks of each growable kind.
     * Kelp/bamboo grow upward (count whole column height); vines/dripstone
     * hang downward from a support (count downward runs from a ceiling block).
     * Returns qualifying run lengths per kind (threshold applied in engine).
     */
    private java.util.Map<GrowthSignals.Kind, java.util.List<Integer>> measureRuns(ClientWorld world, WorldChunk chunk) {
        java.util.Map<GrowthSignals.Kind, java.util.List<Integer>> out = new java.util.HashMap<>();
        int baseX = chunk.getPos().getStartX();
        int baseZ = chunk.getPos().getStartZ();
        int ceiling = this.ceilingY.getInt();
        int bottomY = world.getBottomSectionCoord() * 16;
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int x = baseX + lx;
                int z = baseZ + lz;
                // Upward kinds: longest consecutive run scanning up from bottom.
                int kelpRun = 0;
                int bambooRun = 0;
                int kelpBest = 0;
                int bambooBest = 0;
                for (int y = bottomY; y < ceiling; y++) {
                    Block block = world.getBlockState(new BlockPos(x, y, z)).getBlock();
                    if (this.useKelp.get() && (block == Blocks.KELP || block == Blocks.KELP_PLANT)) {
                        kelpRun++;
                        kelpBest = Math.max(kelpBest, kelpRun);
                    } else {
                        kelpRun = 0;
                    }
                    if (this.useBamboo.get() && block == Blocks.BAMBOO) {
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
                // Hanging kinds: runs hanging from any solid support above.
                if (this.useVines.get() || this.useDripstone.get()) {
                    int vineRun = 0;
                    int dripRun = 0;
                    for (int y = ceiling - 1; y >= bottomY; y--) {
                        Block block = world.getBlockState(new BlockPos(x, y, z)).getBlock();
                        boolean vine = this.useVines.get() && (block == Blocks.VINE
                                || block == Blocks.WEEPING_VINES || block == Blocks.WEEPING_VINES_PLANT
                                || block == Blocks.TWISTING_VINES || block == Blocks.TWISTING_VINES_PLANT);
                        boolean drip = this.useDripstone.get() && block == Blocks.POINTED_DRIPSTONE;
                        vineRun = vine ? vineRun + 1 : 0;
                        dripRun = drip ? dripRun + 1 : 0;
                        if (vineRun >= GrowthSignals.runThreshold(GrowthSignals.Kind.VINES)
                                && (y == bottomY || !isHangingBlock(world.getBlockState(new BlockPos(x, y - 1, z)).getBlock(), true))) {
                            out.computeIfAbsent(GrowthSignals.Kind.VINES, ignored -> new java.util.ArrayList<>()).add(vineRun);
                        }
                        if (dripRun >= GrowthSignals.runThreshold(GrowthSignals.Kind.DRIPSTONE)
                                && (y == bottomY || !isHangingBlock(world.getBlockState(new BlockPos(x, y - 1, z)).getBlock(), false))) {
                            out.computeIfAbsent(GrowthSignals.Kind.DRIPSTONE, ignored -> new java.util.ArrayList<>()).add(dripRun);
                        }
                    }
                }
            }
        }
        return out;
    }

    private boolean isHangingBlock(Block block, boolean vine) {
        if (vine) {
            return block == Blocks.VINE || block == Blocks.WEEPING_VINES || block == Blocks.WEEPING_VINES_PLANT
                    || block == Blocks.TWISTING_VINES || block == Blocks.TWISTING_VINES_PLANT;
        }
        return block == Blocks.POINTED_DRIPSTONE;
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
        String zone = "";
        if (this.smartMode.get()) {
            zone = " (merge r=" + this.mergeRadius.getInt() + ")";
        }
        ModuleChat.send(this, ModuleChat.body()
                .text("sus zone ").coords(x, 0, z)
                .text(String.format(Locale.ROOT, " score %.1f", signal.score()))
                .text(" [" + signal.summary() + "]" + zone));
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
        // Beam style (stock Flag Style = Beam): beacon columns over sure
        // zones plus an arrow to the strongest one. Classic = plates above.
        if (this.beamStyle.get() && !this.shownBases.isEmpty()) {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.player != null) {
                dev.koth.addon.fx.util.FoglessLines lines =
                        dev.koth.addon.fx.util.FoglessLines.forFrame(event.partialTick);
                for (long key : this.shownBases) {
                    StatusBeacon.beacon(lines, ChunkPos.getPackedX(key), ChunkPos.getPackedZ(key),
                            this.baseColor.argb(), 120);
                }
                if (this.tracers.get()) {
                    long bestKey = this.shownBases.iterator().nextLong();
                    StatusBeacon.arrow(lines, StatusBeacon.playerEye(mc),
                            ChunkPos.getPackedX(bestKey), ChunkPos.getPackedZ(bestKey),
                            this.baseColor.argb());
                }
            }
        }
    }
    private boolean isScannedFresh(long key) {
        Long at = this.scannedAt.get(key);
        return at != null && System.nanoTime() - at < RESCAN_NANOS;
    }

}
