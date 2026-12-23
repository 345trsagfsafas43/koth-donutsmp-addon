package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.ColorSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.passive.WanderingTraderEntity;
import net.minecraft.util.math.ChunkPos;

/**
 * Port of KOTH's WanderingTraderFinder (HeatLevel): tracks wandering traders and
 * grades them by stationary heat (long-still trader near structures = likely
 * player-placed base trader). Read-only entity observation; heat feeds SignalBook
 * on the trader's chunk so trader + construction cross-confirm.
 */
@Environment(EnvType.CLIENT)
public final class TraderFinderPortModule extends ClientModule {
    public static final String NAME = "TraderFinder";

    private final BooleanSetting announce = this.addSetting("announce", new BooleanSetting("Announce", true));
    private final NumberSetting heatSeconds = this.addSetting("heat-seconds", new NumberSetting("Heat (s STILL)", 60.0F, 10.0F, 600.0F).step(10.0F));
    private final NumberSetting heatRadius = this.addSetting("heat-radius", new NumberSetting("Heat Radius (blocks)", 12.0F, 5.0F, 30.0F).step(1.0F));
    private final NumberSetting llamaRadius = this.addSetting("llama-radius", new NumberSetting("Llama Radius (blocks)", 20.0F, 5.0F, 50.0F).step(1.0F));
    private final BooleanSetting llamaEsp = this.addSetting("llama-esp", new BooleanSetting("Llama ESP", true));

    private record TraderState(double x, double y, double z, long stillSinceNanos) {
    }

    private final EnginePortSupport support = new EnginePortSupport();
    private final Map<Integer, TraderState> traders = new HashMap<>();
    private int ticks;

    public TraderFinderPortModule() {
        super(NAME, "KOTH TraderFinder port: wandering-trader heat watch.", ModuleCategory.CLIENT);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.support.clear();
        this.traders.clear();
        this.ticks = 0;
    }

    @Override
    protected void onDisable() {
        this.support.clear();
        this.traders.clear();
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        this.support.onWorldChange(mc.world);
        long now = System.nanoTime();
        // AUDIT P1: stillness uses a tiny per-sample epsilon against an ANCHOR
        // position (stationary start), not the 12-block heat radius per tick.
        // Heat Radius stays the spatial neighborhood for heat attribution.
        double stillEpsilonSq = 0.02 * 0.02;
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        // Stock llama linking: TraderLlamaEntity within Llama Radius of a trader
        // shares the trader's heat (a leashed trader llama = player-placed).
        double llamaRadiusSq = Math.pow(this.llamaRadius.get(), 2);
        java.util.Map<Integer, Boolean> traderHasLlama = new HashMap<>();
        if (this.llamaEsp.get()) {
            for (Entity entity : mc.world.getEntities()) {
                if (entity instanceof net.minecraft.entity.passive.TraderLlamaEntity llama) {
                    for (Entity other : mc.world.getEntities()) {
                        if (other instanceof WanderingTraderEntity trader
                                && llama.getEntityPos().squaredDistanceTo(trader.getEntityPos()) <= llamaRadiusSq) {
                            traderHasLlama.put(trader.getId(), true);
                        }
                    }
                }
            }
        }
        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof WanderingTraderEntity trader)) {
                continue;
            }
            int id = trader.getId();
            seen.add(id);
            TraderState previous = this.traders.get(id);
            // Anchor = position when the still timer started. Any drift beyond
            // epsilon from the anchor resets the timer AND re-anchors, so slow
            // wander (0.1-1 block/tick) never accumulates as "still".
            double dx = previous == null ? 0.0 : trader.getX() - previous.x();
            double dz = previous == null ? 0.0 : trader.getZ() - previous.z();
            double dy = previous == null ? 0.0 : trader.getY() - previous.y();
            boolean moved = previous != null
                    && dx * dx + dz * dz + dy * dy > stillEpsilonSq;
            long stillSince = previous == null || moved ? now : previous.stillSinceNanos();
            double anchorX = moved || previous == null ? trader.getX() : previous.x();
            double anchorY = moved || previous == null ? trader.getY() : previous.y();
            double anchorZ = moved || previous == null ? trader.getZ() : previous.z();
            this.traders.put(id, new TraderState(anchorX, anchorY, anchorZ, stillSince));
            double stillSeconds = (now - stillSince) / 1_000_000_000.0;
            if (stillSeconds >= this.heatSeconds.get()) {
                long key = ChunkPos.toLong(trader.getBlockPos().getX() >> 4, trader.getBlockPos().getZ() >> 4);
                boolean linkedLlama = traderHasLlama.getOrDefault(trader.getId(), false);
                this.support.signals().add(key, SignalBook.Kind.MOB_MOVE, linkedLlama ? 5.0F : 3.0F, now,
                        String.format(Locale.ROOT, "trader still %.0fs%s", stillSeconds, linkedLlama ? " +llama" : ""));
                this.support.maybeNotify(this, key,
                        this.support.signals().view(key, now), now, "trader heat");
                if (this.announce.get() && this.notificationsOn() && ++this.ticks % 2400 == 0) {
                    ModuleChat.send(this, ModuleChat.body()
                            .text(String.format(Locale.ROOT, "hot trader still %.0fs at %d,%d,%d",
                                    stillSeconds, trader.getBlockPos().getX(), trader.getBlockPos().getY(), trader.getBlockPos().getZ())));
                }
            }
        }
        this.traders.keySet().removeIf(id -> !seen.contains(id));
        if (++this.ticks % 5 == 0) {
            this.support.refreshShown(now, 6.0F);
        }
    }

    @EventHandler
    public void onRender3D(dev.koth.addon.fx.event.impl.Render3DEvent event) {
        this.support.render(event, true, false, -5766, -2516480);
    }
}
