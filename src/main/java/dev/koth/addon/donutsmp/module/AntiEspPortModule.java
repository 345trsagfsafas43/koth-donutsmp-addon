package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.LightClassifier;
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
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.network.packet.s2c.play.LightData;
import net.minecraft.network.packet.s2c.play.LightUpdateS2CPacket;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's Anti ESP pair (AntiEspEspModule "Shows chunks the server sent
 * without its anti-ESP" + AntiEspBypass palette method): chunks whose light
 * payloads arrive unmasked (zero/uniform present below the ceiling) plus storage
 * visible through the palette both flag. Upgraded: both evidence families fuse
 * into the shared SignalBook (UNIFORM_LIGHT/ZERO_LIGHT + CONSTRUCTION), so an
 * unmasked chunk with storage cross-confirms instead of rendering alone.
 */
@Environment(EnvType.CLIENT)
public final class AntiEspPortModule extends ClientModule {
    public static final String NAME = "Anti ESP ESP";

    private static final float UNMASKED_WEIGHT = 4.0F;
    private static final float STORAGE_WEIGHT = 6.0F;
    private static final int MIN_STORAGE_BLOCKS = 4;
    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -8399617));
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
    private final java.util.HashMap<Long, Long> notifiedAt = new java.util.HashMap<>();
    private ClientWorld lastWorld;
    private int ticks;

    public AntiEspPortModule() {
        super(NAME, "KOTH Anti ESP port: unmasked light + palette storage fused.", ModuleCategory.BASE_RAID);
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

    @EventHandler
    public void onPacket(PacketReceiveNettyEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (event.packet instanceof GameJoinS2CPacket) {
            mc.execute(() -> {
                if (this.isEnabled()) {
                    this.signals.clear();
                    this.scanQueue.clear();
                    this.scannedAt.clear();
                    this.lastWorld = mc.world;
                }
            });
        } else if (event.packet instanceof ChunkDataS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            boolean[] light = this.classifyLight(packet.getLightData());
            mc.execute(() -> this.onChunkData(mc, chunkX, chunkZ, light));
        } else if (event.packet instanceof LightUpdateS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            boolean[] light = this.classifyLight(packet.getData());
            mc.execute(() -> {
                if (!this.isEnabled()) {
                    return;
                }
                long key = ChunkPos.toLong(chunkX, chunkZ);
                long now = System.nanoTime();
                if (light[0]) {
                    this.signals.add(key, SignalBook.Kind.ZERO_LIGHT, 3.0F, now, "unmasked zero sky");
                }
                if (light[1]) {
                    this.signals.add(key, SignalBook.Kind.UNIFORM_LIGHT, UNMASKED_WEIGHT, now, "unmasked uniform sky");
                }
            });
        }
    }

    private boolean[] classifyLight(LightData data) {
        if (data == null) {
            return new boolean[] {false, false};
        }
        return new boolean[] {
                LightClassifier.hasZeroedSky(data, -4, 24, LightClassifier.BASE_DETECT_CEILING_Y),
                LightClassifier.hasUniformSky(data, -4, 24, LightClassifier.BASE_DETECT_CEILING_Y)
        };
    }

    private void onChunkData(MinecraftClient mc, int chunkX, int chunkZ, boolean[] light) {
        if (!this.isEnabled() || mc.world == null) {
            return;
        }
        long key = ChunkPos.toLong(chunkX, chunkZ);
        long now = System.nanoTime();
        if (light[0]) {
            this.signals.add(key, SignalBook.Kind.ZERO_LIGHT, 3.0F, now, "unmasked zero sky");
        }
        if (light[1]) {
            this.signals.add(key, SignalBook.Kind.UNIFORM_LIGHT, UNMASKED_WEIGHT, now, "unmasked uniform sky");
        }
        if (!this.isScannedFresh(key) && !this.scanQueue.contains(key)) {
            this.scanQueue.addLast(key);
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
            if (signal.score() >= 10.0F) {
                this.shownBases.add(key);
                this.maybeNotify(key, signal, now);
            } else {
                this.shownSuspects.add(key);
            }
        }
        this.signals.prune(now, 0.05F);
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
        int best = 0;
        String detail = null;
        for (int si = 0; si < sections.length; si++) {
            int topY = (bottom + si) * 16 + 15;
            if (topY >= LightClassifier.BASE_DETECT_CEILING_Y) {
                continue;
            }
            int count = ConstructionScan.countConstruction(sections[si]);
            if (count > best) {
                best = count;
                detail = "palette storage x" + count + " @y<=" + topY;
            }
        }
        if (best >= MIN_STORAGE_BLOCKS && detail != null) {
            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, STORAGE_WEIGHT, System.nanoTime(), detail);
        }
        // Census upgrade: synced storage/spawner block-entities in an unmasked
        // chunk cross-confirm (palette storage alone can be terrain lookalikes).
        int storage = 0;
        int spawners = 0;
        try {
            var entities = chunk.getBlockEntities();
            if (entities != null) {
                for (var blockEntity : entities.values()) {
                    if (blockEntity == null || blockEntity.getPos() == null) {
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
            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, census, System.nanoTime(),
                    "census storage x" + storage + " spawner x" + spawners);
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
                .text("anti-esp candidate ").coords(x, 0, z)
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
