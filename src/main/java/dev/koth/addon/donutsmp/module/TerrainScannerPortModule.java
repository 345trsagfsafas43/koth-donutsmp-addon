package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.SignalBook;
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
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Set;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's TerrainScanner (getVisibleChunks, onAppliedPacket): terrain
 * visibility census. Upgraded: chunks whose terrain hash changed between visits
 * (applied packet path) feed CHUNK_TICKED; the visible-chunk set is the stock
 * parity surface (getVisibleChunks). Read-only.
 */
@Environment(EnvType.CLIENT)
public final class TerrainScannerPortModule extends ClientModule {
    public static final String NAME = "Terrain Scanner";

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 8.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final NumberSetting rescanSeconds = this.addSetting("rescan-seconds", new NumberSetting("Rescan (s)", 30.0F, 5.0F, 300.0F).step(5.0F));

    private final EnginePortSupport support = new EnginePortSupport();
    private final LongOpenHashSet visibleChunks = new LongOpenHashSet();
    private final java.util.HashMap<Long, Long> terrainHashes = new java.util.HashMap<>();
    private int ticks;

    public TerrainScannerPortModule() {
        super(NAME, "KOTH Terrain Scanner port: visible-chunk terrain census.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    /** Stock parity: chunks currently in the visible/loaded set. */
    public Set<Long> getVisibleChunks() {
        return Set.copyOf(this.visibleChunks);
    }

    @Override
    protected void onEnable() {
        this.support.clear();
        this.visibleChunks.clear();
        this.terrainHashes.clear();
        this.ticks = 0;
    }

    @Override
    protected void onDisable() {
        this.support.clear();
        this.visibleChunks.clear();
        this.terrainHashes.clear();
    }

    @EventHandler
    public void onPacket(PacketReceiveNettyEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (event.packet instanceof GameJoinS2CPacket) {
            mc.execute(() -> {
                if (this.isEnabled()) {
                    this.support.clear();
                    this.visibleChunks.clear();
                    this.terrainHashes.clear();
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
        long key = ChunkPos.toLong(chunkX, chunkZ);
        this.visibleChunks.add(key);
        WorldChunk chunk = mc.world.getChunkManager().getWorldChunk(chunkX, chunkZ);
        if (chunk == null) {
            return;
        }
        long hash = hashTerrain(mc.world, chunk);
        Long previous = this.terrainHashes.put(key, hash);
        if (previous != null && previous != hash) {
            this.support.signals().add(key, SignalBook.Kind.CHUNK_TICKED, 6.0F, System.nanoTime(),
                    "terrain changed");
        }
    }

    private static long hashTerrain(ClientWorld world, WorldChunk chunk) {
        long hash = 0xcbf29ce484222325L;
        ChunkSection[] sections = chunk.getSectionArray();
        for (int si = 0; si < sections.length; si++) {
            if (!EnginePortSupport.sectionBelowCeiling(world, si, 62)) {
                continue;
            }
            int[] count = {0};
            sections[si].getBlockStateContainer().count((state, n) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                count[0] += n * (state.getBlock().hashCode() + 31);
            });
            hash ^= count[0] & 0xFFFFFFFFL;
            hash *= 0x100000001B3L;
        }
        return hash;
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
        this.support.scanBudget(mc, this.scanSpeed.getInt(), (world, chunk, key, sink) -> {
            this.visibleChunks.add(key);
            long hash = hashTerrain(world, chunk);
            Long previous = this.terrainHashes.put(key, hash);
            if (previous != null && previous != hash) {
                sink.add(key, SignalBook.Kind.CHUNK_TICKED, 6.0F, "terrain changed (scan)");
            }
            int best = 0;
            ChunkSection[] sections = chunk.getSectionArray();
            for (int si = 0; si < sections.length; si++) {
                if (EnginePortSupport.sectionBelowCeiling(world, si, 62)) {
                    best = Math.max(best, ConstructionScan.countConstruction(sections[si]));
                }
            }
            if (best >= 8) {
                sink.add(key, SignalBook.Kind.CONSTRUCTION, 5.0F, "terrain construct x" + best);
            }
        });
        if (++this.ticks % 5 != 0) {
            return;
        }
        long now = System.nanoTime();
        this.support.refreshShown(now, 10.0F);
        for (SignalBook.View signal : this.support.signals().snapshot(now, 10.0F, 16)) {
            this.support.maybeNotify(this, signal.chunkKey(), signal, now, "terrain");
        }
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        this.support.render(event, this.render.get(), this.tracers.get(),
                this.baseColor.argb(), this.suspectColor.argb());
    }
}
