package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.donutsmp.engine.StorageCensus;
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
import java.util.ArrayDeque;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientChunkManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's Block ESP (dev.koth.donut.module.BlockESPModule +
 * BlockEntityScanner.scanSection): budgeted storage/placed-block scan by chunk.
 * Upgraded: hits feed the fused SignalBook as CONSTRUCTION, so storage evidence
 * cross-confirms with snapshot/growth/light signals instead of rendering alone.
 * Settings mirror stock (range extra chunks drops to view distance; max Y = ceiling).
 */
@Environment(EnvType.CLIENT)
public final class BlockEspPortModule extends ClientModule {
    public static final String NAME = "Block ESP";

    private static final float STORAGE_WEIGHT = 7.0F;
    private static final int MIN_BLOCKS = 8;
    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -8399617));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 8.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final NumberSetting maxY = this.addSetting("max-y", new NumberSetting("Max Y", 62.0F, 0.0F, 62.0F).step(1.0F));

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

    public BlockEspPortModule() {
        super(NAME, "KOTH Block ESP port: storage scan fused into SignalBook.", ModuleCategory.BASE_RAID);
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

    /**
     * Skid upgrade (Anubis BlockEntityLeakTracker + Purxiy BlockEntityPackets):
     * block-entity update packets are a census channel the server can't mask the
     * same way — every storage block-entity update is a placed-storage witness
     * at an exact position, even beyond render distance. Netty primitives only;
     * mc.execute before any world/signal work.
     */
    @EventHandler
    public void onPacket(PacketReceiveNettyEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (event.packet instanceof net.minecraft.network.packet.s2c.play.BlockEntityUpdateS2CPacket packet) {
            var pos = packet.getPos();
            if (pos == null) {
                return;
            }
            int x = pos.getX();
            int y = pos.getY();
            int z = pos.getZ();
            String typeId = packet.getBlockEntityType() == null
                    ? "unknown"
                    : String.valueOf(net.minecraft.registry.Registries.BLOCK_ENTITY_TYPE.getId(packet.getBlockEntityType()));
            mc.execute(() -> {
                if (!this.isEnabled()) {
                    return;
                }
                long key = ChunkPos.toLong(x >> 4, z >> 4);
                boolean storage = typeId.contains("chest") || typeId.contains("barrel")
                        || typeId.contains("shulker") || typeId.contains("ender_chest")
                        || typeId.contains("furnace") || typeId.contains("hopper")
                        || typeId.contains("dispenser") || typeId.contains("dropper")
                        || typeId.contains("spawner");
                if (storage) {
                    this.signals.add(key, SignalBook.Kind.CONSTRUCTION, 5.0F, System.nanoTime(),
                            "leak " + typeId + " @" + x + "," + y + "," + z);
                }
            });
        } else if (event.packet instanceof net.minecraft.network.packet.s2c.play.BlockEventS2CPacket packet) {
            var pos = packet.getPos();
            if (pos == null || packet.getBlock() == null) {
                return;
            }
            int x = pos.getX();
            String blockId = String.valueOf(net.minecraft.registry.Registries.BLOCK.getId(packet.getBlock()));
            mc.execute(() -> {
                if (!this.isEnabled()) {
                    return;
                }
                long key = ChunkPos.toLong(x >> 4, pos.getZ() >> 4);
                if (blockId.contains("chest") || blockId.contains("barrel") || blockId.contains("shulker")) {
                    this.signals.add(key, SignalBook.Kind.CONSTRUCTION, 4.0F, System.nanoTime(),
                            "block-event " + blockId + " @" + x + "," + pos.getY() + "," + pos.getZ());
                }
            });
        }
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
        for (SignalBook.View signal : this.signals.snapshot(now, 3.5F, 512)) {
            long key = signal.chunkKey();
            if (signal.score() >= 7.0F) {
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
        int ceiling = this.maxY.getInt();
        ChunkSection[] sections = chunk.getSectionArray();
        int best = 0;
        String detail = null;
        for (int si = 0; si < sections.length; si++) {
            int topY = (bottom + si) * 16 + 15;
            if (topY >= ceiling) {
                continue;
            }
            int count = ConstructionScan.countConstruction(sections[si]);
            if (count > best) {
                best = count;
                detail = "block-esp x" + count + " @y<=" + topY;
            }
        }
        if (best >= MIN_BLOCKS && detail != null) {
            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, STORAGE_WEIGHT, System.nanoTime(), detail);
        }
        // Skid upgrade (Anubis leak tracker + StorageEsp census): block entities
        // are authoritative storage — enhances beyond palette material alone.
        int storage = 0;
        int spawners = 0;
        String entityDetail = null;
        try {
            var blockEntities = chunk.getBlockEntities();
            if (blockEntities != null) {
                for (var blockEntity : blockEntities.values()) {
                    if (blockEntity == null || blockEntity.getPos() == null
                            || blockEntity.getPos().getY() >= ceiling) {
                        continue;
                    }
                    if (StorageCensus.isSpawner(blockEntity)) {
                        spawners++;
                        entityDetail = "spawner " + StorageCensus.typeId(blockEntity) + " @" + blockEntity.getPos();
                    } else if (StorageCensus.isStorage(blockEntity)) {
                        storage++;
                        if (entityDetail == null) {
                            entityDetail = "storage " + StorageCensus.typeId(blockEntity) + " @" + blockEntity.getPos();
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            storage = 0;
            spawners = 0;
        }
        float census = StorageCensus.evidence(storage, spawners);
        if (census > 0.0F && entityDetail != null) {
            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, census, System.nanoTime(),
                    entityDetail + " storage x" + storage + " spawner x" + spawners);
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
                .text("block esp candidate ").coords(x, 0, z)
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
