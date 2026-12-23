package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.FrozenWitness;
import dev.koth.addon.donutsmp.engine.LightClassifier;
import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.donutsmp.engine.VeinPocketScan;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.ColorSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.mob.ShulkerEntity;
import net.minecraft.util.math.ChunkPos;

/**
 * Port of KOTH's DeepPlayerFinder (getFlaggedChunkCount): flags chunks where
 * hasZeroedLightBelowSurface holds (zeroed sky-light sections below surface =
 * hidden underground activity). Upgraded: flagged chunks fuse as ZERO_LIGHT
 * evidence; the moving-mob witness layer (MOB_MOVE) rides along as a secondary
 * census, clearly labelled — the stock flag itself is the light test.
 * Skid upgrade (Gooba VelocityDetector, full fidelity): donor 20x20x45 grid
 * (3x3 neighbor chunks, code table, mayHaveVeins prefilter), isArea grouping,
 * vertical shape stacks, keep/goesOn cap checks, optional No-Holes shaft veto.
 * Executor pool replaced by budgeted client-thread scans; results fuse as
 * CHUNK_TICKED. Sensitivity maps donor-style: need = round(sensitivity) + 1.
 */
@Environment(EnvType.CLIENT)
public final class DeepPlayerPortModule extends ClientModule {
    public static final String NAME = "Deep Player Finder";

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -5766));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -2516480));
    // Stock VelocityDetector parity: Sensitivity 1..10 (need = sensitivity+1),
    // No Holes veto (open-shaft check), rescan cadence replaces the executor pool.
    private final NumberSetting sensitivity = this.addSetting("sensitivity", new NumberSetting("Sensitivity", 3.0F, 1.0F, 10.0F).step(1.0F));
    private final BooleanSetting noHoles = this.addSetting("no-holes", new BooleanSetting("No Holes", false));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 4.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final VeinPocketScan veinScan = new VeinPocketScan();

    private final EnginePortSupport support = new EnginePortSupport();
    private final FrozenWitness frozenWitness = new FrozenWitness();
    private final IntOpenHashSet seenEntities = new IntOpenHashSet();
    private final Map<Long, Long> lastMoveSignalAt = new HashMap<>();
    private int ticks;

    public DeepPlayerPortModule() {
        super(NAME, "KOTH Deep Player Finder port: ring entity-activity census.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    /** Stock parity: how many chunks are currently flagged by activity evidence. */
    public int flaggedChunkCount(long now) {
        return this.support.signals().snapshot(now, 2.5F, 512).size();
    }

    @Override
    protected void onEnable() {
        this.support.clear();
        this.frozenWitness.clear();
        this.lastMoveSignalAt.clear();
        this.ticks = 0;
    }

    @Override
    protected void onDisable() {
        this.support.clear();
        this.frozenWitness.clear();
        this.lastMoveSignalAt.clear();
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        this.support.onWorldChange(mc.world);
        this.support.signals().setMemorySeconds(this.memorySeconds.get());
        this.support.enqueueNearby(mc);
        this.support.scanBudget(mc, this.scanSpeed.getInt(), this::scanVeins);
        this.sweepFrozen(mc);
        if (++this.ticks % 5 != 0) {
            return;
        }
        long now = System.nanoTime();
        this.support.refreshShown(now, 10.0F);
        for (SignalBook.View signal : this.support.signals().snapshot(now, 10.0F, 16)) {
            this.support.maybeNotify(this, signal.chunkKey(), signal, now, "deep player");
        }
    }

    @EventHandler
    public void onPacket(dev.koth.addon.fx.event.impl.PacketReceiveNettyEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (event.packet instanceof net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket packet) {
            int cx = packet.getChunkX();
            int cz = packet.getChunkZ();
            boolean zeroed = LightClassifier.hasZeroedSky(packet.getLightData(), -4, 24,
                    LightClassifier.BASE_DETECT_CEILING_Y);
            mc.execute(() -> {
                if (this.isEnabled() && zeroed) {
                    this.support.signals().add(ChunkPos.toLong(cx, cz), SignalBook.Kind.ZERO_LIGHT, 5.0F,
                            System.nanoTime(), "zeroed below surface");
                }
            });
        } else if (event.packet instanceof net.minecraft.network.packet.s2c.play.LightUpdateS2CPacket packet) {
            int cx = packet.getChunkX();
            int cz = packet.getChunkZ();
            boolean zeroed = LightClassifier.hasZeroedSky(packet.getData(), -4, 24,
                    LightClassifier.BASE_DETECT_CEILING_Y);
            mc.execute(() -> {
                if (this.isEnabled() && zeroed) {
                    this.support.signals().add(ChunkPos.toLong(cx, cz), SignalBook.Kind.ZERO_LIGHT, 5.0F,
                            System.nanoTime(), "zeroed below surface");
                }
            });
        }
    }

    /**
     * Gooba vein-stack pocket scan, full fidelity (donor VelocityDetector.Scan):
     * 3x3 neighbor grid fill (out-of-range = missing code 2), mayHaveVeins
     * prefilter on Y 0..42 sections, isArea grouping, shape stacks, keep/goesOn
     * end-cap checks, optional No-Holes shaft veto. Runs on the client thread
     * under the scan budget (donor executor replaced — no off-thread world reads).
     */
    private void scanVeins(net.minecraft.client.world.ClientWorld world, net.minecraft.world.chunk.WorldChunk chunk, long key,
                           EnginePortSupport.SignalSink sink) {
        if (!mayHaveVeins(chunk)) {
            return;
        }
        byte[] grid = new byte[VeinPocketScan.WIDTH * VeinPocketScan.WIDTH * VeinPocketScan.HEIGHT];
        ChunkPos center = chunk.getPos();
        net.minecraft.world.chunk.WorldChunk[] around = new net.minecraft.world.chunk.WorldChunk[9];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                around[(dz + 1) * 3 + dx + 1] = dx == 0 && dz == 0
                        ? chunk
                        : world.getChunkManager().getWorldChunk(center.x + dx, center.z + dz, false);
            }
        }
        analyzeAround(world, around, grid);
        this.veinScan.load(grid);
        int need = Math.round(this.sensitivity.get()) + 1;
        VeinPocketScan.Result result = this.veinScan.scan(
                center.getStartX(), center.getStartZ(), need, this.noHoles.get());
        if (result.hit()) {
            sink.add(key, SignalBook.Kind.CHUNK_TICKED,
                    5.0F + Math.min(10.0F, result.tallest()),
                    "vein stack x" + result.tallest() + " @" + result.bottomX() + ","
                            + result.bottomY() + "," + result.bottomZ() + " (pocket?)");
        } else if (result.unsure()) {
            sink.add(key, SignalBook.Kind.CHUNK_TICKED, 2.0F,
                    "vein stack unsure (missing chunk data)");
        }
    }

    private static boolean mayHaveVeins(net.minecraft.world.chunk.WorldChunk chunk) {
        net.minecraft.world.chunk.ChunkSection[] sections = chunk.getSectionArray();
        int bottomY = chunk.getBottomY();
        for (int si = Math.floorDiv(0 - bottomY, 16); si <= Math.floorDiv(42 - bottomY, 16); si++) {
            if (si >= 0 && si < sections.length) {
                var section = sections[si];
                if (section != null && !section.isEmpty() && section.hasAny(state -> VeinPocketScan.vein(codeOf(state.getBlock())))) {
                    return true;
                }
            }
        }
        return false;
    }

    private void analyzeAround(net.minecraft.client.world.ClientWorld world,
                               net.minecraft.world.chunk.WorldChunk[] around, byte[] grid) {
        int bottomY = around[4].getBottomY();
        for (int gy = 0; gy < VeinPocketScan.HEIGHT; gy++) {
            int y = gy - 1;
            int si = Math.floorDiv(y - bottomY, 16);
            for (int lz = -2; lz < 18; lz++) {
                int cz = lz < 0 ? 0 : (lz > 15 ? 2 : 1);
                for (int lx = -2; lx < 18; lx++) {
                    int cx = lx < 0 ? 0 : (lx > 15 ? 2 : 1);
                    net.minecraft.world.chunk.WorldChunk c = around[cz * 3 + cx];
                    byte v;
                    if (c == null) {
                        v = VeinPocketScan.CODE_MISSING;
                    } else if (si >= 0 && si < c.getSectionArray().length) {
                        var section = c.getSectionArray()[si];
                        v = section != null && !section.isEmpty()
                                ? codeOf(section.getBlockState(lx & 15, y & 15, lz & 15).getBlock())
                                : VeinPocketScan.CODE_AIR;
                    } else {
                        v = VeinPocketScan.CODE_OTHER;
                    }
                    grid[(gy * VeinPocketScan.WIDTH + lz + 2) * VeinPocketScan.WIDTH + lx + 2] = v;
                }
            }
        }
    }

    /** Donor code() mapping for live block states. */
    private static byte codeOf(net.minecraft.block.Block block) {
        if (block == net.minecraft.block.Blocks.STONE) return VeinPocketScan.CODE_STONE;
        if (block == net.minecraft.block.Blocks.DEEPSLATE) return VeinPocketScan.CODE_DEEPSLATE;
        if (block == net.minecraft.block.Blocks.DIORITE) return VeinPocketScan.CODE_DIORITE;
        if (block == net.minecraft.block.Blocks.ANDESITE) return VeinPocketScan.CODE_ANDESITE;
        if (block == net.minecraft.block.Blocks.GRANITE) return VeinPocketScan.CODE_GRANITE;
        if (block == net.minecraft.block.Blocks.DIRT) return VeinPocketScan.CODE_DIRT;
        if (block == net.minecraft.block.Blocks.CLAY) return VeinPocketScan.CODE_CLAY;
        if (block == net.minecraft.block.Blocks.GRAVEL) return VeinPocketScan.CODE_GRAVEL;
        return VeinPocketScan.CODE_OTHER;
    }

    private void sweepFrozen(MinecraftClient mc) {
        this.seenEntities.clear();
        for (Entity entity : mc.world.getEntities()) {
            if (entity instanceof PathAwareEntity && !(entity instanceof ShulkerEntity)
                    && !entity.hasVehicle() && !entity.hasPassengers()
                    && !(entity instanceof LivingEntity living && living.isSleeping())) {
                this.seenEntities.add(entity.getId());
                long key = ChunkPos.toLong(entity.getBlockPos().getX() >> 4, entity.getBlockPos().getZ() >> 4);
                this.frozenWitness.observe(entity.getId(), key, entity.getX(), entity.getY(), entity.getZ(),
                        System.nanoTime());
            }
        }
        long now = System.nanoTime();
        this.frozenWitness.sweep(this.seenEntities, now);
        for (long key : this.frozenWitness.activeChunks(now, 2_000_000_000L)) {
            Long last = this.lastMoveSignalAt.get(key);
            if (last == null || now - last >= 5_000_000_000L) {
                this.lastMoveSignalAt.put(key, now);
                this.support.signals().add(key, SignalBook.Kind.MOB_MOVE, 2.5F, now, "deep ring mob moving");
            }
        }
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        this.support.render(event, this.render.get(), this.tracers.get(),
                this.baseColor.argb(), this.suspectColor.argb());
    }
}
