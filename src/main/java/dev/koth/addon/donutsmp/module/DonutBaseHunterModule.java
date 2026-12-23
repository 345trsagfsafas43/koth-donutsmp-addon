package dev.koth.addon.donutsmp.module;



import dev.koth.addon.donutsmp.engine.BlockChangeFilter;

import dev.koth.addon.donutsmp.engine.BypassMath;

import dev.koth.addon.donutsmp.engine.ConstructionScan;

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

import net.minecraft.world.chunk.ChunkSection;

import net.minecraft.world.chunk.WorldChunk;



/**

 * Upgraded base hunting: folds zeroed sky-light sections (Anubis), chunk re-sends (server eviction

 * re-push), natural-tick vs player block changes, and frozen-mob witnesses into one decaying

 * SignalBook, then renders bases and suspects with KOTH's ChunkOverlay/ChunkAreas.

 */

@Environment(EnvType.CLIENT)

public final class DonutBaseHunterModule extends ClientModule {

    public static final String NAME = "Donut Base Hunter";



    // Purxiy reference (CONTEXT.md Q3/Q7): zero-payload sky alone is a legacy encoding

    // anomaly, not proof of a base. Construction scan and cross-confirmation carry the weight now.

    private static final float ZERO_LIGHT_WEIGHT = 5.0F;

    private static final float UNIFORM_LIGHT_WEIGHT = 1.5F;

    private static final float CONSTRUCTION_WEIGHT = 6.0F;

    private static final float RESEND_WEIGHT = 5.0F;

    private static final float TICK_WEIGHT = 2.0F;

    private static final float BLOCK_WEIGHT = 1.6F;

    private static final long NOTIFY_COOLDOWN_NANOS = 60_000_000_000L;

    private static final int MIN_CONSTRUCTION_BLOCKS = 8;



    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));

    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));

    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));

    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));

    private final NumberSetting minScore = this.addSetting("min-score", new NumberSetting("Min Score", 8.0F, 1.0F, 40.0F).step(1.0F));

    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));

    private final NumberSetting minKinds = this.addSetting("min-kinds", new NumberSetting("Min Signal Kinds", 1.0F, 1.0F, 3.0F).step(1.0F));

    private final java.util.HashMap<Long, Long> lastMoveSignalAt = new java.util.HashMap<>();

    // Chunks whose construction scan already fired this session; avoids re-adding per packet.

    private final java.util.HashMap<Long, Long> constructScannedAt = new java.util.HashMap<>();

    private static final long CONSTRUCT_RESCAN_NANOS = 30_000_000_000L;



    private final SignalBook signals = new SignalBook(45.0F);

    private final FrozenWitness frozenWitness = new FrozenWitness();

    private final ChunkOverlay overlay = new ChunkOverlay();

    private final ChunkAreas areas = new ChunkAreas();

    private final LongOpenHashSet shownBases = new LongOpenHashSet();

    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();

    // Score-graded suspect alpha: weak suspects render dimmer than strong ones

    // (key -> 0..255 alpha at last rebuild; stale keys pruned on rebuild).

    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap suspectAlpha = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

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

        this.constructScannedAt.clear();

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

            boolean[] light = this.classifyLight(packet.getLightData());

            // Purxiy packet upgrade (parity with BypassPlus): copy bytes +

            // entity census on Netty; decode client-side in onChunkData.

            byte[] sectionBytes = this.copySectionBytes(packet);

            int[] entityStats = this.readPacketEntities(packet);

            mc.execute(() -> this.onChunkData(mc, chunkX, chunkZ, light, sectionBytes, entityStats));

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

                    this.signals.add(key, SignalBook.Kind.ZERO_LIGHT,

                            ZERO_LIGHT_WEIGHT, now, "zeroed sky section");

                }

                if (light[1]) {

                    this.signals.add(key, SignalBook.Kind.UNIFORM_LIGHT,

                            UNIFORM_LIGHT_WEIGHT, now, "uniform sky section");

                }

            });

        }

    }



    /**

     * Classifies on the Netty thread from packet primitives only (world geometry is dimension-fixed:

     * bottom -4, 24 sections in the overworld; the client-thread scan re-checks against live world).

     * Returns {zeroedPresent, uniformPresent}.

     */

    private boolean[] classifyLight(LightData data) {

        if (data == null) {

            return new boolean[] {false, false};

        }

        return new boolean[] {

                LightClassifier.hasZeroedSky(data, -4, 24, LightClassifier.BASE_DETECT_CEILING_Y),

                LightClassifier.hasUniformSky(data, -4, 24, LightClassifier.BASE_DETECT_CEILING_Y)

        };

    }



    private void onChunkData(MinecraftClient mc, int chunkX, int chunkZ, boolean[] light,

                             byte[] sectionBytes, int[] entityStats) {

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

        if (light[0]) {

            this.signals.add(key, SignalBook.Kind.ZERO_LIGHT, ZERO_LIGHT_WEIGHT, now, "zeroed sky section");

        }

        if (light[1]) {

            this.signals.add(key, SignalBook.Kind.UNIFORM_LIGHT, UNIFORM_LIGHT_WEIGHT, now, "uniform sky section");

        }

        int[] packetStats = this.decodePacketConstruction(mc, sectionBytes, entityStats);

        if (packetStats != null && packetStats.length >= 2 && packetStats[0] >= MIN_CONSTRUCTION_BLOCKS) {

            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, CONSTRUCTION_WEIGHT, now,

                    "packet construct x" + packetStats[0] + " entities x" + packetStats[1]);

        }

        this.scanConstruction(mc, key, chunkX, chunkZ, now);

    }



    /** Netty-safe: section bytes only (decode client-side, see BypassPlus). */

    private byte[] copySectionBytes(ChunkDataS2CPacket packet) {

        try {

            var buf = packet.getChunkData().getSectionsDataBuf();

            if (buf == null) {

                return null;

            }

            // duplicate() shares content with its own reader index — the

            // packet's buffer position is never mutated (vanilla still

            // needs to decode this packet after our event fires).

            var copy = buf.duplicate();

            byte[] bytes = new byte[copy.readableBytes()];

            copy.getBytes(copy.readerIndex(), bytes);

            return bytes;

        } catch (RuntimeException ignored) {

            return null;

        }

    }



    /** Block-entity census primitives from the packet visitor (Netty-safe). */

    private int[] readPacketEntities(ChunkDataS2CPacket packet) {

        try {

            int ceiling = LightClassifier.BASE_DETECT_CEILING_Y;

            int bottomY = MinecraftClient.getInstance().world == null

                    ? -64 : MinecraftClient.getInstance().world.getBottomY();

            int[] entityCount = {0};

            packet.getChunkData().getBlockEntities(packet.getChunkX(), packet.getChunkZ())

                    .accept((pos, type, nbt) -> {

                        if (pos.getY() < ceiling && pos.getY() >= bottomY) {

                            String typeId = String.valueOf(net.minecraft.registry.Registries.BLOCK_ENTITY_TYPE.getId(type));

                            if (typeId.contains("chest") || typeId.contains("barrel") || typeId.contains("shulker")

                                    || typeId.contains("furnace") || typeId.contains("hopper")

                                    || typeId.contains("spawner")) {

                                entityCount[0]++;

                            }

                        }

                    });

            return new int[] {0, entityCount[0]};

        } catch (RuntimeException ignored) {

            return new int[] {0, 0};

        }

    }



    /** Client-thread decode of copied packet bytes (Purxiy readBlocks parity). */

    private int[] decodePacketConstruction(MinecraftClient mc, byte[] sectionBytes, int[] entityStats) {

        try {

            if (sectionBytes == null || mc.world == null) {

                return entityStats;

            }

            int ceiling = LightClassifier.BASE_DETECT_CEILING_Y;

            int bottomY = mc.world.getBottomY();

            int topY = mc.world.getTopYInclusive() + 1;

            var sectionsData = new net.minecraft.network.PacketByteBuf(

                    io.netty.buffer.Unpooled.wrappedBuffer(sectionBytes));

            int construction = 0;

            for (int sectionY = bottomY; sectionY < Math.min(ceiling, topY); sectionY += 16) {

                var section = new net.minecraft.world.chunk.ChunkSection(mc.world.getPalettesFactory());

                section.readDataPacket(sectionsData);

                construction += ConstructionScan.countConstruction(section);

            }

            int entities = entityStats != null && entityStats.length >= 2 ? entityStats[1] : 0;

            return new int[] {construction, entities};

        } catch (RuntimeException ignored) {

            return entityStats != null ? entityStats : new int[] {0, 0};

        }

    }



    /** Purxiy detection half: placed material below the ceiling, once per chunk per session. */

    private void scanConstruction(MinecraftClient mc, long key, int chunkX, int chunkZ, long now) {

        if (mc.world == null) { return; }

        Long scannedAt = this.constructScannedAt.get(key);

        if (scannedAt != null && now - scannedAt < CONSTRUCT_RESCAN_NANOS) { return; }

        this.constructScannedAt.put(key, now);

        if (this.constructScannedAt.size() > 8192) {

            long cutoff = now - CONSTRUCT_RESCAN_NANOS * 4L;

            this.constructScannedAt.values().removeIf(at -> at < cutoff);

        }

        WorldChunk chunk = mc.world.getChunkManager().getWorldChunk(chunkX, chunkZ);

        if (chunk == null) {

            return;

        }

        int bottom = mc.world.getBottomSectionCoord();

        int sections = mc.world.countVerticalSections();

        int best = 0;

        String bestDetail = null;

        ChunkSection[] array = chunk.getSectionArray();

        for (int i = 0; i < array.length; i++) {

            int topY = (bottom + i) * 16 + 15;

            if (topY >= LightClassifier.BASE_DETECT_CEILING_Y) {

                continue;

            }

            int count = ConstructionScan.countConstruction(array[i]);

            if (count > best) {

                best = count;

                bestDetail = "construction x" + count + " @y<=" + topY;

            }

        }

        if (best >= MIN_CONSTRUCTION_BLOCKS && bestDetail != null) {

            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, CONSTRUCTION_WEIGHT, now, bestDetail);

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

        this.suspectAlpha.clear();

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

            // Cross-confirmation (AUDIT §3.1): only kinds seen inside the
            // confirmation window count — lifetime counts stay diagnostic.
            // Zero-weight FROZEN_ACTIVITY markers never stamp freshness.

            if (signal.score() >= base && this.minKinds.getInt() > 1 && signal.freshKinds() < this.minKinds.getInt()) {

                demoted = true;

            }

            if (signal.score() >= base && !demoted) {

                this.shownBases.add(key);

                this.maybeNotify(key, signal, now);

            } else {

                this.shownSuspects.add(key);

                // Grade alpha: suspect threshold -> 90 alpha, base threshold -> 255.

                float fraction = suspect <= 0.0F ? 1.0F

                        : Math.max(0.0F, Math.min(1.0F, (signal.score() - suspect) / Math.max(0.5F, base - suspect)));

                if (demoted && fraction > 0.6F) {

                    fraction *= 0.6F;

                }

                this.suspectAlpha.put(key, (int) Math.round(90.0F + fraction * 165.0F));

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

        if (signal.uniformLights() > 0) kinds++;

        if (signal.constructions() > 0) kinds++;

        if (signal.chunkTickeds() > 0) kinds++;

        if (signal.growths() > 0) kinds++;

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

            int baseFill = this.suspectColor.argb();

            // Score-graded dimming: group suspects by alpha bucket (90..255

            // in 5 steps) so weak suspects read dimmer than strong ones.

            it.unimi.dsi.fastutil.longs.LongOpenHashSet[] buckets = new it.unimi.dsi.fastutil.longs.LongOpenHashSet[5];

            for (int i = 0; i < buckets.length; i++) {

                buckets[i] = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

            }

            for (long key : this.shownSuspects) {

                int alpha = this.suspectAlpha.getOrDefault(key, 179);

                int bucket = Math.max(0, Math.min(4, (alpha - 90) / 34));

                buckets[bucket].add(key);

            }

            for (int i = 0; i < buckets.length; i++) {

                if (buckets[i].isEmpty()) {

                    continue;

                }

                int alpha = 90 + i * 34;

                int fill = (alpha << 24) | (baseFill & 0x00FFFFFF);

                this.overlay.draw(buckets[i], fill, event.partialTick);

                if (this.tracers.get()) {

                    this.areas.drawTracers(buckets[i], ChunkOverlay.MARKER_Y, ColorHelper.fullAlpha(fill));

                }

            }

        }

    }

}

