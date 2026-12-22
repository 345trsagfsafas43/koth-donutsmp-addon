package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.BlockChangeFilter;
import dev.koth.addon.donutsmp.engine.BypassMath;
import dev.koth.addon.donutsmp.engine.FrozenWitness;
import dev.koth.addon.donutsmp.engine.LightClassifier;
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
import dev.koth.addon.fx.util.LevelUtil;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.mob.ShulkerEntity;
import net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.network.packet.s2c.play.LightData;
import net.minecraft.network.packet.s2c.play.LightUpdateS2CPacket;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ColorHelper;

/**
 * Upgraded base hunting: folds zeroed sky-light sections (Anubis), chunk re-sends (server eviction
 * re-push), natural-tick vs player block changes, and frozen-mob witnesses into one decaying
 * SignalBook, then renders bases and suspects with KOTH's ChunkOverlay/ChunkAreas.
 */
@Environment(EnvType.CLIENT)
public final class DonutBaseHunterModule extends ClientModule {
    public static final String NAME = "Donut Base Hunter";

    private static final float ZERO_LIGHT_WEIGHT = 10.0F;
    private static final float RESEND_WEIGHT = 5.0F;
    private static final float TICK_WEIGHT = 2.0F;
    private static final float BLOCK_WEIGHT = 1.6F;
    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting minScore = this.addSetting("min-score", new NumberSetting("Min Score", 8.0F, 1.0F, 40.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final NumberSetting minKinds = this.addSetting("min-kinds", new NumberSetting("Min Signal Kinds", 1.0F, 1.0F, 3.0F).step(1.0F));
    private final java.util.HashMap<Long, Long> lastMoveSignalAt = new java.util.HashMap<>();

    private final SignalBook signals = new SignalBook(45.0F);
    private final FrozenWitness frozenWitness = new FrozenWitness();
    private final ChunkOverlay overlay = new ChunkOverlay();
    private final ChunkAreas areas = new ChunkAreas();
    private final LongOpenHashSet shownBases = new LongOpenHashSet();
    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();
    private final java.util.HashMap<Long, Long> notifiedAt = new java.util.HashMap<>();
    private final IntOpenHashSet seenEntities = new IntOpenHashSet();
    private ClientWorld lastWorld;
    private int ticks;

    public DonutBaseHunterModule() {
        super(NAME, "Folds zeroed sky light, chunk re-sends and block ticks into decaying base suspects.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.signals.clear();
        this.frozenWitness.clear();
        this.shownBases.clear();
        this.shownSuspects.clear();
        this.notifiedAt.clear();
        this.lastWorld = MinecraftClient.getInstance().world;
    }

    @Override
    protected void onDisable() {
        this.signals.clear();
        this.frozenWitness.clear();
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
                    this.lastWorld = mc.world;
                }
            });
        } else if (event.packet instanceof ChunkDataS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            boolean zeroed = this.hasZeroed(packet.getLightData());
            mc.execute(() -> this.onChunkData(mc, chunkX, chunkZ, zeroed));
        } else if (event.packet instanceof LightUpdateS2CPacket packet) {
            int chunkX = packet.getChunkX();
            int chunkZ = packet.getChunkZ();
            boolean zeroed = this.hasZeroed(packet.getData());
            mc.execute(() -> {
                if (this.isEnabled() && zeroed) {
                    this.signals.add(ChunkPos.toLong(chunkX, chunkZ), SignalBook.Kind.ZERO_LIGHT,
                            ZERO_LIGHT_WEIGHT, System.nanoTime(), "zeroed sky section");
                }
            });
        }
    }

    private boolean hasZeroed(LightData data) {
        ClientWorld world = MinecraftClient.getInstance().world;
        if (world == null) {
            return false;
        }
        return LightClassifier.hasZeroedSky(data, world.getBottomSectionCoord(), world.countVerticalSections(),
                LightClassifier.BASE_DETECT_CEILING_Y);
    }

    private void onChunkData(MinecraftClient mc, int chunkX, int chunkZ, boolean zeroed) {
        if (!this.isEnabled() || mc.world == null) {
            return;
        }
        long key = ChunkPos.toLong(chunkX, chunkZ);
        long now = System.nanoTime();
        // A chunk that was already loaded and is sent again means the server evicted/re-pushed it:
        // someone simulated inside it while it was out of our view.
        if (mc.world.getChunkManager().isChunkLoaded(chunkX, chunkZ)) {
            this.signals.add(key, SignalBook.Kind.CHUNK_RESEND, RESEND_WEIGHT, now, "chunk re-sent while loaded");
        }
        if (zeroed) {
            this.signals.add(key, SignalBook.Kind.ZERO_LIGHT, ZERO_LIGHT_WEIGHT, now, "zeroed sky section");
        }
    }

    @EventHandler
    public void onBlockUpdate(BlockUpdateEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null || event.pos == null) {
            return;
        }
        if (event.pos.getY() >= 62 || BlockChangeFilter.isNoise(event.newState)) {
            return;
        }
        int chunkX = event.pos.getX() >> 4;
        int chunkZ = event.pos.getZ() >> 4;
        boolean natural = BlockChangeFilter.naturalTick(event.oldState, event.newState);
        long key = ChunkPos.toLong(chunkX, chunkZ);
        if (natural) {
            this.signals.add(key, SignalBook.Kind.TICK_CHANGE, TICK_WEIGHT, System.nanoTime(),
                    "tick " + BlockChangeFilter.describe(event.oldState) + " -> " + BlockChangeFilter.describe(event.newState));
        } else {
            this.signals.add(key, SignalBook.Kind.BLOCK_CHANGE, BLOCK_WEIGHT, System.nanoTime(),
                    "block " + BlockChangeFilter.describe(event.oldState) + " -> " + BlockChangeFilter.describe(event.newState));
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
            this.frozenWitness.clear();
            this.shownBases.clear();
            this.shownSuspects.clear();
        }
        this.signals.setMemorySeconds(this.memorySeconds.get());
        if (++this.ticks % 5 != 0) {
            return;
        }
        long now = System.nanoTime();
        this.sweepFrozen(mc);
        this.dropPassed(mc);
        this.rebuildShown(mc, now);
        this.signals.prune(now, 0.05F);
    }

    private void sweepFrozen(MinecraftClient mc) {
        this.seenEntities.clear();
        for (Entity entity : mc.world.getEntities()) {
            if (entity instanceof PathAwareEntity && !(entity instanceof ShulkerEntity)
                    && !entity.hasVehicle() && !entity.hasPassengers()
                    && !(entity instanceof LivingEntity living && living.isSleeping())) {
                this.seenEntities.add(entity.getId());
                long key = ChunkPos.toLong(entity.getBlockPos().getX() >> 4, entity.getBlockPos().getZ() >> 4);
                this.frozenWitness.observe(entity.getId(), key, entity.getX(), entity.getY(), entity.getZ(), System.nanoTime());
            }
        }
        long now = System.nanoTime();
        this.frozenWitness.sweep(this.seenEntities, now);
        for (long key : this.frozenWitness.activeChunks(now, 2_000_000_000L)) {
            Long last = this.lastMoveSignalAt.get(key);
            if (last == null || now - last >= 5_000_000_000L) {
                this.lastMoveSignalAt.put(key, now);
                this.signals.add(key, SignalBook.Kind.MOB_MOVE, 1.0F, now, "mob moving");
            }
        }
    }

    /** Chunks the player has walked through are simulated by us, so their signals are explained away. */
    private void dropPassed(MinecraftClient mc) {
        int pcx = mc.player.getBlockPos().getX() >> 4;
        int pcz = mc.player.getBlockPos().getZ() >> 4;
        int view = BypassMath.viewDistance(mc.options.getViewDistance().getValue());
        int sim = Math.max(1, Math.min(mc.options.getSimulationDistance().getValue(), view - 3));
        int passedRadius = BypassMath.ringStart(sim, 0) - 1;
        for (SignalBook.View viewSignal : this.signals.snapshot(System.nanoTime(), 0.0F, Integer.MAX_VALUE)) {
            int cx = ChunkPos.getPackedX(viewSignal.chunkKey());
            int cz = ChunkPos.getPackedZ(viewSignal.chunkKey());
            if (BypassMath.chunkDistance(cx, cz, pcx, pcz) <= passedRadius) {
                this.signals.remove(viewSignal.chunkKey());
            }
        }
    }

    private void rebuildShown(MinecraftClient mc, long now) {
        this.shownBases.clear();
        this.shownSuspects.clear();
        float base = this.minScore.get();
        float suspect = base * 0.5F;
        for (SignalBook.View signal : this.signals.snapshot(now, suspect, 512)) {
            long key = signal.chunkKey();
            int cx = ChunkPos.getPackedX(key);
            int cz = ChunkPos.getPackedZ(key);
            if (!LevelUtil.isLoaded(mc.world, cx, cz)) {
                continue;
            }
            // A frozen mob "explains" activity better than a base does: demote, never delete.
            boolean demoted = this.frozenWitness.frozen().contains(key);
            // Cross-confirmation: one signal kind alone can be spoofed/filtered by the anticheat.
            if (signal.score() >= base && this.minKinds.getInt() > 1 && distinctKinds(signal) < this.minKinds.getInt()) {
                demoted = true;
            }
            if (signal.score() >= base && !demoted) {
                this.shownBases.add(key);
                this.maybeNotify(key, signal, now);
            } else {
                this.shownSuspects.add(key);
                if (demoted) {
                    this.signals.add(key, SignalBook.Kind.FROZEN_ACTIVITY, 0.0F, now, "frozen mob witness");
                }
            }
        }
    }

    private static int distinctKinds(SignalBook.View signal) {
        int kinds = 0;
        if (signal.zeroLightHits() > 0) kinds++;
        if (signal.lightPulses() > 0) kinds++;
        if (signal.blockChanges() > 0) kinds++;
        if (signal.tickChanges() > 0) kinds++;
        if (signal.chunkResends() > 0) kinds++;
        if (signal.frozenActivity() > 0) kinds++;
        if (signal.tunnelEntrances() > 0) kinds++;
        if (signal.mobMoves() > 0) kinds++;
        return kinds;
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
                .text("base candidate ").coords(x, 0, z)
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
