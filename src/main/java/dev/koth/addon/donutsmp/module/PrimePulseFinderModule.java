package dev.koth.addon.donutsmp.module;

import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.impl.PacketReceiveNettyEvent;
import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.ColorSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import dev.koth.addon.fx.util.FoglessLines;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.network.packet.s2c.play.LightUpdateS2CPacket;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;

/**
 * Direction Finder pulse counter (Gooba PrimeChunkFinder): a chunk receiving repeated light updates
 * in a short window means the server is recomputing lighting for simulated activity there. After a
 * settle delay we exclude a neighbourhood, draw a 3x3 plate and an arcing arrow from the player.
 */
@Environment(EnvType.CLIENT)
public final class PrimePulseFinderModule extends ClientModule {
    public static final String NAME = "Prime Pulse Finder";

    private record Highlight(Vec3d from, long markedAtMs) {
    }

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting arrows = this.addSetting("arrows", new BooleanSetting("Arrows", true));
    private final BooleanSetting requireAboveY = this.addSetting("require-above-y", new BooleanSetting("Require Above Y 30", true));
    private final ColorSetting plateColor = this.addSetting("plate-color", new ColorSetting("Plate Color", 0xFF2BFF1A));
    private final NumberSetting updatesNeeded = this.addSetting("updates-needed", new NumberSetting("Updates Needed", 5.0F, 1.0F, 20.0F).step(1.0F));
    private final NumberSetting windowMs = this.addSetting("window-ms", new NumberSetting("Window (ms)", 1000.0F, 100.0F, 5000.0F).step(100.0F));
    private final NumberSetting excludeRadius = this.addSetting("exclude-radius", new NumberSetting("Exclude Radius", 3.0F, 0.0F, 8.0F).step(1.0F));

    // Client-thread only: packets are marshalled with mc.execute before touching these maps.
    private final Map<Long, ArrayDeque<Long>> hits = new LinkedHashMap<>();
    private final Map<Long, Long> candidates = new LinkedHashMap<>();
    private final LongOpenHashSet excluded = new LongOpenHashSet();
    private final Map<Long, Highlight> highlights = new LinkedHashMap<>();
    private ClientWorld lastWorld;

    public PrimePulseFinderModule() {
        super(NAME, "Counts repeated light-update pulses per chunk and points at the source.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.clear();
        this.lastWorld = MinecraftClient.getInstance().world;
    }

    @Override
    protected void onDisable() {
        this.clear();
        this.lastWorld = null;
    }

    private void clear() {
        this.hits.clear();
        this.candidates.clear();
        this.excluded.clear();
        this.highlights.clear();
    }

    @EventHandler
    public void onPacket(PacketReceiveNettyEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (event.packet instanceof GameJoinS2CPacket) {
            mc.execute(() -> {
                if (this.isEnabled()) {
                    this.clear();
                }
            });
        } else if (event.packet instanceof LightUpdateS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            mc.execute(() -> this.record(ChunkPos.toLong(chunkX, chunkZ)));
        }
    }

    private void record(long key) {
        if (this.excluded.contains(key)) {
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
            this.candidates.putIfAbsent(key, now);
        }
        // Bound the map: a flying session touches thousands of one-hit chunks.
        if (this.hits.size() > 4096) {
            long cutoff = now - window;
            this.hits.entrySet().removeIf(entry -> entry.getValue().isEmpty()
                    || entry.getValue().peekLast() < cutoff);
        }
    }

    @EventHandler
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null) {
            return;
        }
        if (mc.world != this.lastWorld) {
            this.lastWorld = mc.world;
            this.clear();
        }
        if (mc.player == null || this.candidates.isEmpty()) {
            return;
        }
        if (this.requireAboveY.get() && mc.player.getY() <= 30.0) {
            return;
        }
        long now = System.currentTimeMillis();
        long settle = (long) this.windowMs.get();
        var iterator = this.candidates.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, Long> entry = iterator.next();
            if (now - entry.getValue() < settle) {
                continue;
            }
            iterator.remove();
            // Honest count: hits still inside the window at mark time.
            int observed = this.hits.getOrDefault(entry.getKey(), new ArrayDeque<>()).size();
            this.mark(entry.getKey(), now, observed);
        }
    }

    private void mark(long key, long now, int observedUpdates) {
        if (!this.excluded.add(key)) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        int cx = ChunkPos.getPackedX(key);
        int cz = ChunkPos.getPackedZ(key);
        int radius = this.excludeRadius.getInt();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                long near = ChunkPos.toLong(cx + dx, cz + dz);
                this.excluded.add(near);
                this.candidates.remove(near);
            }
        }
        Vec3d from = mc.player == null ? Vec3d.ZERO : mc.player.getEntityPos().add(0.0, 1.0, 0.0);
        this.highlights.put(key, new Highlight(from, now));
        while (this.highlights.size() > 64) {
            Long first = this.highlights.keySet().iterator().next();
            this.highlights.remove(first);
        }
        if (this.notificationsOn()) {
            int x = (cx << 4) + 8;
            int z = (cz << 4) + 8;
            ModuleChat.send(this, ModuleChat.body()
                    .text("light pulse source ").coords(x, 64, z)
                    .text(String.format(Locale.ROOT, " after %d updates (needed %d)",
                            observedUpdates, this.updatesNeeded.getInt())));
        }
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        if (!this.render.get() || this.highlights.isEmpty()) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        FoglessLines lines = FoglessLines.forFrame(event.partialTick);
        int pcx = mc.player.getBlockPos().getX() >> 4;
        int pcz = mc.player.getBlockPos().getZ() >> 4;
        int color = this.plateColor.argb();
        for (Map.Entry<Long, Highlight> entry : this.highlights.entrySet()) {
            long key = entry.getKey();
            int cx = ChunkPos.getPackedX(key);
            int cz = ChunkPos.getPackedZ(key);
            if (Math.abs(cx - pcx) > 50 || Math.abs(cz - pcz) > 50) {
                continue;
            }
            double x0 = (cx - 1) * 16.0;
            double z0 = (cz - 1) * 16.0;
            lines.box(new net.minecraft.util.math.Box(x0, 63.05, z0, x0 + 48.0, 63.1, z0 + 48.0), color, 1.5F);
            if (this.arrows.get()) {
                this.arrow(lines, entry.getValue().from(), new Vec3d(cx * 16.0 + 8.0, 64.0, cz * 16.0 + 8.0), color);
            }
        }
    }

    private void arrow(FoglessLines lines, Vec3d from, Vec3d to, int color) {
        double dist = from.distanceTo(to);
        if (dist < 2.0) {
            return;
        }
        double lift = Math.max(6.0, Math.min(60.0, dist * 0.22));
        Vec3d control = from.add(to).multiply(0.5).add(0.0, lift, 0.0);
        int steps = 24;
        Vec3d previous = null;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double u = 1.0 - t;
            Vec3d point = from.multiply(u * u).add(control.multiply(2.0 * u * t)).add(to.multiply(t * t));
            if (previous != null) {
                lines.line(previous, point, color, 2.0F);
            }
            previous = point;
        }
    }
}
