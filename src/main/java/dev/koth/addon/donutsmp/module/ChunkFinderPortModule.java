package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.ConstructionScan;
import dev.koth.addon.donutsmp.engine.LightClassifier;
import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.donutsmp.engine.StorageCensus;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.ColorSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Port of KOTH's ChunkFinder (engine class: CachedChunk, ChunkScanResult,
 * classifyBaseKind, onBlockStateChanged). One budgeted pass classifies each chunk
 * by dominant evidence (construction-dominant, light-dominant, growth-dominant,
 * mixed) and fuses it into SignalBook. Read-only loaded-chunk scans only.
 */
@Environment(EnvType.CLIENT)
public final class ChunkFinderPortModule extends ClientModule {
    public static final String NAME = "ChunkFinder";

    public enum BaseKind {
        NONE,
        CONSTRUCTION,
        LIGHT,
        GROWTH,
        MIXED
    }

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -2516480));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting scanSpeed = this.addSetting("scan-speed", new NumberSetting("Scan Speed", 8.0F, 1.0F, 24.0F).step(1.0F));
    private final NumberSetting memorySeconds = this.addSetting("memory-seconds", new NumberSetting("Memory (s)", 45.0F, 5.0F, 120.0F).step(5.0F));
    private final NumberSetting rescanSeconds = this.addSetting("rescan-seconds", new NumberSetting("Rescan (s)", 30.0F, 5.0F, 300.0F).step(5.0F));
    private final NumberSetting ceilingY = this.addSetting("ceiling-y", new NumberSetting("Ceiling Y", 62.0F, 0.0F, 62.0F).step(1.0F));

    private final EnginePortSupport support = new EnginePortSupport();
    private int ticks;

    public ChunkFinderPortModule() {
        super(NAME, "KOTH ChunkFinder port: per-chunk classify + fused evidence.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    /** Stock parity: classify by counts (construction blocks, uniform sections, growth blocks). */
    public static BaseKind classifyBaseKind(int construction, int uniformSections, int growthBlocks) {
        boolean c = construction >= 8;
        boolean l = uniformSections >= 1;
        boolean g = growthBlocks >= 6;
        int kinds = (c ? 1 : 0) + (l ? 1 : 0) + (g ? 1 : 0);
        if (kinds == 0) {
            return BaseKind.NONE;
        }
        if (kinds > 1) {
            return BaseKind.MIXED;
        }
        return c ? BaseKind.CONSTRUCTION : l ? BaseKind.LIGHT : BaseKind.GROWTH;
    }

    @Override
    protected void onEnable() {
        this.support.clear();
        this.ticks = 0;
    }

    @Override
    protected void onDisable() {
        this.support.clear();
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
        this.support.scanBudget(mc, this.scanSpeed.getInt(), this::scanChunk);
        if (++this.ticks % 5 != 0) {
            return;
        }
        long now = System.nanoTime();
        this.support.refreshShown(now, 10.0F);
        for (SignalBook.View signal : this.support.signals().snapshot(now, 10.0F, 16)) {
            this.support.maybeNotify(this, signal.chunkKey(), signal, now, "chunkfinder");
        }
    }

    private void scanChunk(ClientWorld world, WorldChunk chunk, long key, EnginePortSupport.SignalSink sink) {
        int bottom = world.getBottomSectionCoord();
        ChunkSection[] sections = chunk.getSectionArray();
        int construction = 0;
        int growth = 0;
        int bestConstruction = 0;
        String detail = null;
        for (int si = 0; si < sections.length; si++) {
            if (!EnginePortSupport.sectionBelowCeiling(world, si, this.ceilingY.getInt())) {
                continue;
            }
            int count = ConstructionScan.countConstruction(sections[si]);
            if (count > bestConstruction) {
                bestConstruction = count;
                detail = "chunkfinder construct x" + count;
            }
            construction += count;
            int[] g = {0};
            sections[si].getBlockStateContainer().count((state, n) -> {
                if (state == null || state.isAir()) {
                    return;
                }
                var block = state.getBlock();
                String key2 = block.getTranslationKey();
                if (key2.contains("amethyst") || key2.contains("kelp") || key2.contains("bamboo")
                        || key2.contains("sweet_berry") || key2.contains("vine") || key2.contains("pointed_dripstone")) {
                    g[0] += n;
                }
            });
            growth += g[0];
        }
        BaseKind kind = classifyBaseKind(construction, 0, growth);
        if (kind == BaseKind.NONE) {
            return;
        }
        float weight = switch (kind) {
            case CONSTRUCTION -> bestConstruction >= 8 ? 6.0F : 0.0F;
            case GROWTH -> 3.0F;
            case MIXED -> 9.0F;
            default -> 0.0F;
        };
        if (weight <= 0.0F) {
            return;
        }
        sink.add(key, SignalBook.Kind.CONSTRUCTION, weight,
                (detail == null ? "chunkfinder " + kind : detail + " " + kind));
        int storage = 0;
        int spawners = 0;
        try {
            var entities = chunk.getBlockEntities();
            if (entities != null) {
                for (var blockEntity : entities.values()) {
                    if (blockEntity == null || blockEntity.getPos() == null
                            || blockEntity.getPos().getY() >= this.ceilingY.getInt()) {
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
            sink.add(key, SignalBook.Kind.CONSTRUCTION, census,
                    "chunkfinder census storage x" + storage + " spawner x" + spawners);
        }
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        this.support.render(event, this.render.get(), this.tracers.get(),
                this.baseColor.argb(), this.suspectColor.argb());
    }
}
