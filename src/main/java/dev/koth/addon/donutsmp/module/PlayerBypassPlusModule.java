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

import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;

import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import it.unimi.dsi.fastutil.longs.LongIterator;

import java.util.ArrayList;

import java.util.HashMap;

import java.util.List;

import java.util.Locale;

import java.util.Map;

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

import net.minecraft.network.packet.s2c.play.ChunkLoadDistanceS2CPacket;

import net.minecraft.network.packet.s2c.play.LightUpdateS2CPacket;

import net.minecraft.registry.RegistryKey;

import net.minecraft.util.math.ChunkPos;

import net.minecraft.util.math.ColorHelper;

import net.minecraft.world.World;

import net.minecraft.world.chunk.ChunkSection;

import net.minecraft.world.chunk.WorldChunk;



/**

 * New Player Bypass, distinct from KOTH's built-in Player Bypass: it watches the simulation ring

 * outside the player's own simulation distance. Block ticks, chunk re-sends and zeroed sky-light

 * sections accumulate in a decaying SignalBook; a radial field over the simulation square is

 * peak-picked, frozen chunks mask their centre and halve neighbours, and spaced peaks are reported

 * as hidden-player suspects. Ported mechanism: Anubis PlayerBypassModule + SimulationSignals.

 */

@Environment(EnvType.CLIENT)

public final class PlayerBypassPlusModule extends ClientModule {

    public static final String NAME = "Player Bypass Plus";



    private static final int MAX_FOUND = 256;

    // Purxiy reference (CONTEXT.md Q3/Q7): zero-payload sky alone is weak/legacy.

    // Construction scan and mob-move carry the ring; zero/uniform are supporting kinds.

    private static final float ZERO_LIGHT_WEIGHT = 3.0F;

    private static final float UNIFORM_LIGHT_WEIGHT = 1.0F;

    private static final float CONSTRUCTION_WEIGHT = 8.0F;

    private static final int MIN_CONSTRUCTION_BLOCKS = 8;



    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));

    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));

    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));

    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));

    private final NumberSetting sensitivity = this.addSetting("sensitivity", new NumberSetting("Sensitivity", 5.0F, 1.0F, 10.0F).step(1.0F));

    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));

    private final NumberSetting ringMargin = this.addSetting("ring-margin", new NumberSetting("Ring Margin", 0.0F, 0.0F, 4.0F).step(1.0F));



    private final SignalBook signals = new SignalBook(45.0F);

    private final FrozenWitness frozenWitness = new FrozenWitness();

    private final ChunkOverlay overlay = new ChunkOverlay();

    private final ChunkAreas areas = new ChunkAreas();



    private final Map<RegistryKey<World>, LongLinkedOpenHashSet> foundByDimension = new HashMap<>();

    private LongLinkedOpenHashSet found = new LongLinkedOpenHashSet();

    private final LongOpenHashSet peaks = new LongOpenHashSet();

    private final LongOpenHashSet shownBases = new LongOpenHashSet();

    private final LongOpenHashSet shownSuspects = new LongOpenHashSet();

    private final Long2FloatOpenHashMap field = new Long2FloatOpenHashMap();

    private final Long2FloatOpenHashMap raw = new Long2FloatOpenHashMap();

    private final IntOpenHashSet seenEntities = new IntOpenHashSet();

    private ClientWorld lastWorld;

    private int serverView = -1;

    private int serverSim = -1;

    private final java.util.HashMap<Long, Long> lastMoveSignalAt = new java.util.HashMap<>();

    private final java.util.HashMap<Long, Long> constructScannedAt = new java.util.HashMap<>();

    private static final long CONSTRUCT_RESCAN_NANOS = 30_000_000_000L;

    private int ticks;



    public PlayerBypassPlusModule() {

        super(NAME, "Simulation-ring hidden-player detector: ticks, re-sends and zeroed sky light become suspects.", ModuleCategory.BASE_RAID);

        this.usesNotifications();

    }



    @Override

    protected void onEnable() {

        this.signals.clear();

        this.frozenWitness.clear();

        this.constructScannedAt.clear();

        this.foundByDimension.clear();

        this.found = new LongLinkedOpenHashSet();

        this.peaks.clear();

        this.shownBases.clear();

        this.shownSuspects.clear();

        this.lastWorld = MinecraftClient.getInstance().world;

    }



    @Override

    protected void onDisable() {

        this.signals.clear();

        this.frozenWitness.clear();

        this.foundByDimension.clear();

        this.found = new LongLinkedOpenHashSet();

        this.peaks.clear();

        this.shownBases.clear();

        this.shownSuspects.clear();

        this.lastWorld = null;

    }



    @EventHandler

    public void onPacket(PacketReceiveNettyEvent event) {

        MinecraftClient mc = MinecraftClient.getInstance();

        if (event.packet instanceof GameJoinS2CPacket join) {

            int sim = join.simulationDistance();

            int view = join.viewDistance();

            mc.execute(() -> {

                if (this.isEnabled()) {

                    this.serverSim = sim;

                    this.serverView = view;

                    this.signals.clear();

                }

            });

        } else if (event.packet instanceof ChunkLoadDistanceS2CPacket distance) {

            int view = distance.getDistance();

            mc.execute(() -> {

                if (this.isEnabled()) {

                    this.serverView = view;

                }

            });

        } else if (event.packet instanceof ChunkDataS2CPacket packet) {

            int chunkX = packet.getChunkX();

            int chunkZ = packet.getChunkZ();

            boolean[] light = this.classifyLight(packet.getLightData());

            // Purxiy BypassTracker packet upgrade: copy section bytes + entity

            // census primitives on Netty (no world/palette access here);

            // section DECODE runs client-side in onChunkData via mc.execute.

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

                    this.signals.add(key, SignalBook.Kind.ZERO_LIGHT, ZERO_LIGHT_WEIGHT, now, "zeroed sky section");

                }

                if (light[1]) {

                    this.signals.add(key, SignalBook.Kind.UNIFORM_LIGHT, UNIFORM_LIGHT_WEIGHT, now, "uniform sky section");

                }

            });

        }

    }



    /** Packet primitives only on the Netty thread; returns {zeroedPresent, uniformPresent}. */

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

        if (mc.world.getChunkManager().isChunkLoaded(chunkX, chunkZ)) {

            this.signals.add(key, SignalBook.Kind.CHUNK_RESEND, 5.0F, now, "chunk re-sent while loaded");

        }

        if (light[0]) {

            this.signals.add(key, SignalBook.Kind.ZERO_LIGHT, ZERO_LIGHT_WEIGHT, now, "zeroed sky section");

        }

        if (light[1]) {

            this.signals.add(key, SignalBook.Kind.UNIFORM_LIGHT, UNIFORM_LIGHT_WEIGHT, now, "uniform sky section");

        }

        // Raw-packet construction (Purxiy): decode copied bytes client-side;

        // counts from the wire beat the post-integration world scan.

        int[] packetStats = this.decodePacketConstruction(mc, sectionBytes, entityStats);

        if (packetStats != null && packetStats.length >= 2 && packetStats[0] >= MIN_CONSTRUCTION_BLOCKS) {

            this.signals.add(key, SignalBook.Kind.CONSTRUCTION, CONSTRUCTION_WEIGHT, now,

                    "packet construct x" + packetStats[0] + " entities x" + packetStats[1]);

        }

        this.scanConstruction(mc, key, chunkX, chunkZ, now);

    }



    /**

     * Packet primitives copied on the Netty thread: section bytes only.

     * Palettes/world are client state and must not be touched here (PLAYBOOK

     * thread rules) â€” decoding happens in decodePacketConstruction.

     */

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



    /**

     * Client-thread section decode (Purxiy BypassTracker.readBlocks): copied

     * bytes -> PacketByteBuf -> ChunkSection.readDataPacket with the world

     * palette factory; uniform-deepslate sections veto to zero (donor rule).

     * Returns {constructionBlocks, storageEntities} or {0,0} on any failure.

     */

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

        ChunkSection[] array = chunk.getSectionArray();

        int best = 0;

        String bestDetail = null;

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

        // AUDIT P1: no blanket negative-Y rejection (dims go to -64). Gate on
        // the live world's actual bounds + detection ceiling instead.
        if (mc.world == null || mc.player == null || event.pos == null
                || event.pos.getY() < mc.world.getBottomY()
                || event.pos.getY() > LightClassifier.BASE_DETECT_CEILING_Y) {

            return;

        }

        if (BlockChangeFilter.isNoise(event.newState) || BlockChangeFilter.isNoise(event.oldState)) {

            return;

        }

        long key = ChunkPos.toLong(event.pos.getX() >> 4, event.pos.getZ() >> 4);

        boolean natural = BlockChangeFilter.naturalTick(event.oldState, event.newState);

        if (natural) {

            this.signals.add(key, SignalBook.Kind.TICK_CHANGE, 10.0F, System.nanoTime(),

                    "tick " + BlockChangeFilter.describe(event.oldState) + " -> " + BlockChangeFilter.describe(event.newState));

        } else {

            this.signals.add(key, SignalBook.Kind.BLOCK_CHANGE, 1.6F, System.nanoTime(),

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

        }

        RegistryKey<World> dimension = mc.world.getRegistryKey();

        this.found = this.foundByDimension.computeIfAbsent(dimension, ignored -> new LongLinkedOpenHashSet());

        this.signals.setMemorySeconds(this.memorySeconds.get());

        if (!LevelUtil.isOverworld(mc.world)) {
            // AUDIT P1: clear transient visuals before the dimension gate so
            // Overworld plates/peaks never render in Nether/End.
            this.peaks.clear();
            this.field.clear();
            this.raw.clear();
            this.shownBases.clear();
            this.shownSuspects.clear();

            return;

        }

        this.sweepFrozen(mc);

        if (++this.ticks % 5 != 0) {

            return;

        }

        this.collect(mc);

        this.alert(mc);

        this.refreshShown(mc);

        this.signals.prune(System.nanoTime(), 0.05F);

    }



    private int simulation(MinecraftClient mc) {

        int view = this.view(mc);

        int base = this.serverSim > 0 ? this.serverSim : mc.options.getSimulationDistance().getValue();

        int sim = Math.max(1, base);

        return Math.max(1, Math.min(sim, view - 3 - this.ringMargin.getInt()));

    }



    private int view(MinecraftClient mc) {

        int option = BypassMath.viewDistance(mc.options.getViewDistance().getValue());

        return this.serverView > 0 ? Math.max(2, Math.min(this.serverView, option)) : option;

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

        // Anticheat packet filtering can drop light/resend evidence. Moving mobs are local entity

        // state: a mob moving in the outer ring means something is simulating that chunk.

        for (long key : this.frozenWitness.activeChunks(now, 2_000_000_000L)) {

            Long last = this.lastMoveSignalAt.get(key);

            if (last == null || now - last >= 5_000_000_000L) {

                this.lastMoveSignalAt.put(key, now);

                this.signals.add(key, SignalBook.Kind.MOB_MOVE, 2.5F, now, "mob moving in ring");

            }

        }

    }



    /** Rebuilds the radial field from signals inside the ring, exactly like Anubis collect(). */

    private void collect(MinecraftClient mc) {

        this.peaks.clear();

        this.field.clear();

        this.raw.clear();

        long now = System.nanoTime();

        int sim = this.simulation(mc);

        int view = this.view(mc);

        int start = BypassMath.ringStart(sim, this.ringMargin.getInt());

        int pcx = mc.player.getBlockPos().getX() >> 4;

        int pcz = mc.player.getBlockPos().getZ() >> 4;

        int side = sim * 2 + 1;

        float[] weights = new float[side * side];

        for (int dx = -sim; dx <= sim; dx++) {

            for (int dz = -sim; dz <= sim; dz++) {

                weights[(dx + sim) * side + dz + sim] = BypassMath.radialWeight(dx, dz, sim);

            }

        }

        for (SignalBook.View signal : this.signals.snapshot(now, 0.5F, Integer.MAX_VALUE)) {

            long key = signal.chunkKey();

            int cx = ChunkPos.getPackedX(key);

            int cz = ChunkPos.getPackedZ(key);

            if (!BypassMath.inOuterRing(cx, cz, pcx, pcz, start, view)) {

                continue;

            }

            for (int dx = -sim; dx <= sim; dx++) {

                for (int dz = -sim; dz <= sim; dz++) {

                    long area = ChunkPos.toLong(cx + dx, cz + dz);

                    this.field.addTo(area, signal.score() * weights[(dx + sim) * side + dz + sim]);

                    this.raw.addTo(area, signal.score());

                }

            }

        }

        for (long frozenKey : this.frozenWitness.frozen()) {

            this.field.remove(frozenKey);

            this.raw.remove(frozenKey);

            int fx = ChunkPos.getPackedX(frozenKey);

            int fz = ChunkPos.getPackedZ(frozenKey);

            for (int dx = -1; dx <= 1; dx++) {

                for (int dz = -1; dz <= 1; dz++) {

                    long near = ChunkPos.toLong(fx + dx, fz + dz);

                    if (this.field.containsKey(near)) {

                        this.field.put(near, this.field.get(near) * 0.5F);

                        this.raw.put(near, this.raw.get(near) * 0.5F);

                    }

                }

            }

        }

        float threshold = BypassMath.threshold(this.sensitivity.getInt());

        for (var entry : this.field.long2FloatEntrySet()) {

            long key = entry.getLongKey();

            if (!(this.raw.get(key) < threshold) && this.isPeak(key, entry.getFloatValue(), sim)) {

                this.peaks.add(key);

            }

        }

    }



    private boolean isPeak(long key, float value, int reach) {

        int cx = ChunkPos.getPackedX(key);

        int cz = ChunkPos.getPackedZ(key);

        for (int dx = -reach; dx <= reach; dx++) {

            for (int dz = -reach; dz <= reach; dz++) {

                if (dx == 0 && dz == 0) {

                    continue;

                }

                long other = ChunkPos.toLong(cx + dx, cz + dz);

                float near = this.field.get(other);

                if (near > value || near == value && other < key) {

                    return false;

                }

            }

        }

        return true;

    }



    private void alert(MinecraftClient mc) {

        int sim = this.simulation(mc);

        int spacing = Math.max(4, 2 * sim);

        LongIterator iterator = this.peaks.iterator();

        while (iterator.hasNext()) {

            long key = iterator.nextLong();

            if (this.near(key, spacing)) {

                continue;

            }

            this.remember(key);

            if (this.notificationsOn()) {

                int x = (ChunkPos.getPackedX(key) << 4) + 8;

                int z = (ChunkPos.getPackedZ(key) << 4) + 8;

                this.report(mc, key, x, z);

            }

        }

    }



    private boolean near(long key, int spacing) {

        int cx = ChunkPos.getPackedX(key);

        int cz = ChunkPos.getPackedZ(key);

        for (long old : this.found) {

            if (BypassMath.chunkDistance(cx, cz, ChunkPos.getPackedX(old), ChunkPos.getPackedZ(old)) <= spacing) {

                return true;

            }

        }

        return false;

    }



    private void remember(long key) {

        this.found.add(key);

        while (this.found.size() > MAX_FOUND) {

            this.found.removeFirstLong();

        }

    }



    private void report(MinecraftClient mc, long foundKey, int x, int z) {

        int sim = this.simulation(mc);

        int start = BypassMath.ringStart(sim, this.ringMargin.getInt());

        int fx = ChunkPos.getPackedX(foundKey);

        int fz = ChunkPos.getPackedZ(foundKey);

        long now = System.nanoTime();

        List<SignalBook.View> sources = new ArrayList<>();

        for (SignalBook.View signal : this.signals.snapshot(now, 0.5F, Integer.MAX_VALUE)) {

            long key = signal.chunkKey();

            int distance = BypassMath.chunkDistance(ChunkPos.getPackedX(key), ChunkPos.getPackedZ(key), fx, fz);

            if (distance <= sim) {

                sources.add(signal);

            }

        }

        sources.sort((a, b) -> Float.compare(b.score(), a.score()));

        StringBuilder out = new StringBuilder();

        out.append(String.format(Locale.ROOT, "hidden player suspect %d, %d from %d chunks (sim %d, ring %d-%d)",

                x, z, sources.size(), sim, start, this.view(mc)));

        ModuleChat.send(this, out.toString());

        int shown = Math.min(4, sources.size());

        for (int i = 0; i < shown; i++) {

            SignalBook.View signal = sources.get(i);

            long key = signal.chunkKey();

            int sx = (ChunkPos.getPackedX(key) << 4) + 8;

            int sz = (ChunkPos.getPackedZ(key) << 4) + 8;

            ModuleChat.send(this, String.format(Locale.ROOT, "  chunk %d, %d score %.1f [%s] %s",

                    sx, sz, signal.score(), signal.summary(),

                    signal.recent().isEmpty() ? "" : signal.recent().get(signal.recent().size() - 1)));

        }

    }



    private void refreshShown(MinecraftClient mc) {

        this.shownBases.clear();

        this.shownSuspects.clear();

        int pcx = mc.player.getBlockPos().getX() >> 4;

        int pcz = mc.player.getBlockPos().getZ() >> 4;

        int reach = this.view(mc) + this.simulation(mc) + 2;

        for (long key : this.found) {

            if (BypassMath.chunkDistance(ChunkPos.getPackedX(key), ChunkPos.getPackedZ(key), pcx, pcz) <= reach) {

                this.shownBases.add(key);

            }

        }

        for (long key : this.peaks) {

            if (!this.found.contains(key)

                    && BypassMath.chunkDistance(ChunkPos.getPackedX(key), ChunkPos.getPackedZ(key), pcx, pcz) <= reach) {

                this.shownSuspects.add(key);

            }

        }

    }



    @EventHandler

    public void onRender3D(Render3DEvent event) {

        if (!this.render.get()) {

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

