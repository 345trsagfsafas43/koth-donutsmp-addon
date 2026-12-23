package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.BlockUpdateEvent;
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
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.network.packet.s2c.play.LightUpdateS2CPacket;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;

/**
 * Port of KOTH's MeiMei (dev.koth.donut.finder.MeiMei: packet-driven marks +
 * drawPictures). Detection half ported: per-chunk light-update burst marks
 * (packet path, Netty -> mc.execute) + block-change dirtiness fuse into the
 * shared SignalBook as LIGHT_PULSE evidence. The picture-mark renderer
 * (drawPictures with host picture assets) is not ported — assets are host-
 * internal and vendoring them would break verifyAddon; marks render as
 * chunk plates + beacons. Documented limit, not a silent gap.
 */
@Environment(EnvType.CLIENT)
public final class MeiMeiPortModule extends ClientModule {
    public static final String NAME = "MeiMei";

    private static final float PULSE_WEIGHT = 5.0F;
    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -65281));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting updatesNeeded = this.addSetting("updates-needed", new NumberSetting("Updates Needed", 5.0F, 1.0F, 20.0F).step(1.0F));
    private final NumberSetting windowMs = this.addSetting("window-ms", new NumberSetting("Window (ms)", 1000.0F, 100.0F, 5000.0F).step(100.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));

    private final SignalBook signals = new SignalBook(45.0F);
    private final ChunkOverlay overlay = new ChunkOverlay();
    private final ChunkAreas areas = new ChunkAreas();
    // Client-thread only (marshalled via mc.execute / client-thread events).
    private final Map<Long, ArrayDeque<Long>> hits = new HashMap<>();
    private final LongOpenHashSet shownBases = new LongOpenHashSet();
    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();
    private final HashMap<Long, Long> notifiedAt = new HashMap<>();
    private ClientWorld lastWorld;
    private int ticks;

    public MeiMeiPortModule() {
        super(NAME, "KOTH MeiMei port: packet light-burst marks fused into SignalBook.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.signals.clear();
        this.hits.clear();
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.notifiedAt.clear();
        this.ticks = 0;
        this.lastWorld = MinecraftClient.getInstance().world;
    }

    @Override
    protected void onDisable() {
        this.signals.clear();
        this.hits.clear();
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
                    this.hits.clear();
                    this.lastWorld = mc.world;
                }
            });
        } else if (event.packet instanceof ChunkDataS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            mc.execute(() -> this.record(ChunkPos.toLong(chunkX, chunkZ)));
        } else if (event.packet instanceof LightUpdateS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            mc.execute(() -> this.record(ChunkPos.toLong(chunkX, chunkZ)));
        }
    }

    private void record(long key) {
        if (!this.isEnabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        ArrayDeque<Long> deque = this.hits.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        deque.addLast(now);
        long window = (long) this.windowMs.get();
        while (!deque.isEmpty() && now - deque.peekFirst() > window) {
            deque.pollFirst();
        }
        if (deque.size() >= this.updatesNeeded.getInt()) {
            this.signals.add(key, SignalBook.Kind.LIGHT_PULSE, PULSE_WEIGHT, System.nanoTime(),
                    "mei-mei burst x" + deque.size());
        }
        if (this.hits.size() > 4096) {
            long cutoff = now - window;
            this.hits.entrySet().removeIf(entry -> entry.getValue().isEmpty()
                    || entry.getValue().peekLast() < cutoff);
        }
    }

    @EventHandler
    public void onBlockUpdate(BlockUpdateEvent event) {
        if (event.pos == null) {
            return;
        }
        long key = ChunkPos.toLong(event.pos.getX() >> 4, event.pos.getZ() >> 4);
        this.record(key);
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
            this.hits.clear();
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
        for (SignalBook.View signal : this.signals.snapshot(now, 2.5F, 512)) {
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
                .text("mei-mei mark ").coords(x, 0, z)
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
        // Picture-mark replacement (host drawPictures needs internal assets):
        // sure marks get beacon columns + an arrow to the strongest mark.
        if (!this.shownBases.isEmpty()) {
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
}
