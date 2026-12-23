package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.BlockChangeFilter;
import dev.koth.addon.donutsmp.engine.SignalBook;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.BlockUpdateEvent;
import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.ColorSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import java.util.List;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.ChunkPos;

/**
 * Port of KOTH's Bloodhound (engine class, getTopSites/SiteBook/onBlockStateChanged):
 * site-ranked base hunting from sustained block-change activity. Upgraded: every
 * site feeds the shared SignalBook fusion (tick vs player edits separated by
 * BlockChangeFilter); own interactions (onOwnBlockInteraction in stock) are
 * excluded by the passed-chunk decay in refresh — sites near the player fade.
 * Read-only: observes BlockUpdateEvent, sends nothing.
 */
@Environment(EnvType.CLIENT)
public final class BloodhoundPortModule extends ClientModule {
    public static final String NAME = "Bloodhound";

    private final BooleanSetting render = this.addSetting("render", new BooleanSetting("Render", true));
    private final BooleanSetting tracers = this.addSetting("tracers", new BooleanSetting("Tracers", true));
    private final ColorSetting baseColor = this.addSetting("base-color", new ColorSetting("Base Color", -65281));
    private final ColorSetting suspectColor = this.addSetting("suspect-color", new ColorSetting("Suspect Color", -5766));
    private final NumberSetting sureThreshold = this.addSetting("sure-threshold", new NumberSetting("Sure Base Threshold", 14.0F, 4.0F, 40.0F).step(1.0F));
    // Stock Hunt modes (Off/RTP/Elytra) are AUTOMATION — watch-only here:
    // when a sure site appears we summarize it; we never RTP or fly.
    private final BooleanSetting huntSummary = this.addSetting("hunt-summary", new BooleanSetting("Hunt Summary (watch-only)", true));

    private final EnginePortSupport support = new EnginePortSupport();
    // Stock parity (BloodhoundOwnBases + isMarkedOwnBaseAt): chunks near the
    // player's own recent block interactions are excluded from site ranking,
    // so your own base never flags itself. Persistence ("bases4" JSON) is
    // host-config-bound; exclusion radius here is session-local by design.
    private final java.util.HashMap<Long, Long> ownInteractionNanos = new java.util.HashMap<>();
    private static final int OWN_EXCLUSION_RADIUS = 2;

    public BloodhoundPortModule() {
        super(NAME, "KOTH Bloodhound port: site-ranked base hunter.", ModuleCategory.BASE_RAID);
        this.usesNotifications();
    }

    @Override
    protected void onEnable() {
        this.support.clear();
        this.ownInteractionNanos.clear();
    }

    @Override
    protected void onDisable() {
        this.support.clear();
        this.ownInteractionNanos.clear();
    }

    /** Stock parity: record our own interaction chunk (excluded from sites). */
    public void onOwnBlockInteraction(net.minecraft.util.math.ChunkPos chunk) {
        if (chunk != null) {
            this.ownInteractionNanos.put(chunk.toLong(), System.nanoTime());
        }
    }

    private boolean isOwnBase(long key) {
        int cx = ChunkPos.getPackedX(key);
        int cz = ChunkPos.getPackedZ(key);
        for (Long own : this.ownInteractionNanos.keySet()) {
            int d = dev.koth.addon.donutsmp.engine.BypassMath.chunkDistance(
                    cx, cz, ChunkPos.getPackedX(own), ChunkPos.getPackedZ(own));
            if (d <= OWN_EXCLUSION_RADIUS) {
                return true;
            }
        }
        return false;
    }

    @EventHandler
    public void onBlockUpdate(BlockUpdateEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null || event.pos == null || event.pos.getY() >= 62) {
            return;
        }
        if (BlockChangeFilter.isNoise(event.newState)) {
            return;
        }
        long key = ChunkPos.toLong(event.pos.getX() >> 4, event.pos.getZ() >> 4);
        if (this.isOwnBase(key)) {
            return;
        }
        long now = System.nanoTime();
        boolean natural = BlockChangeFilter.naturalTick(event.oldState, event.newState);
        if (natural) {
            this.support.signals().add(key, SignalBook.Kind.TICK_CHANGE, 2.0F, now,
                    "bloodhound tick " + BlockChangeFilter.describe(event.oldState));
        } else {
            this.support.signals().add(key, SignalBook.Kind.BLOCK_CHANGE, 3.0F, now,
                    "bloodhound edit " + BlockChangeFilter.describe(event.newState));
        }
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        this.support.onWorldChange(mc.world);
        long now = System.nanoTime();
        this.support.refreshShown(now, this.sureThreshold.get());
        for (SignalBook.View signal : this.support.signals().snapshot(now, this.sureThreshold.get(), 16)) {
            this.support.maybeNotify(this, signal.chunkKey(), signal, now, "bloodhound site");
        }
        if (this.huntSummary.get() && this.notificationsOn()) {
            java.util.List<SignalBook.View> sure = this.topSites(now);
            if (!sure.isEmpty()) {
                SignalBook.View best = sure.get(0);
                dev.koth.addon.fx.chat.ModuleChat.send(this, dev.koth.addon.fx.chat.ModuleChat.body()
                        .text("hunt summary (watch-only): best site ")
                        .coords((net.minecraft.util.math.ChunkPos.getPackedX(best.chunkKey()) << 4) + 8, 0,
                                (net.minecraft.util.math.ChunkPos.getPackedZ(best.chunkKey()) << 4) + 8)
                        .text(String.format(java.util.Locale.ROOT, " score %.1f [%s] — stock Hunt modes (RTP/Elytra) are never driven here",
                                best.score(), best.summary())));
            }
        }
    }

    /** Stock parity: ranked sites (score-desc), own-base chunks excluded. */
    public List<SignalBook.View> topSites(long now) {
        return this.support.signals().snapshot(now, this.sureThreshold.get() * 0.5F, 256)
                .stream().filter(view -> !this.isOwnBase(view.chunkKey())).limit(16).toList();
    }

    public int sureBaseThreshold() {
        return this.sureThreshold.getInt();
    }

    @EventHandler
    public void onRender3D(Render3DEvent event) {
        this.support.render(event, this.render.get(), this.tracers.get(),
                this.baseColor.argb(), this.suspectColor.argb());
        // Stock parity pins: sure sites get beacon columns + an arrow to the best.
        if (!this.render.get()) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null) {
            return;
        }
        long now = System.nanoTime();
        java.util.List<SignalBook.View> sites = this.topSites(now);
        if (sites.isEmpty()) {
            return;
        }
        dev.koth.addon.fx.util.FoglessLines lines = dev.koth.addon.fx.util.FoglessLines.forFrame(event.partialTick);
        int topY = 120;
        for (SignalBook.View site : sites) {
            int cx = net.minecraft.util.math.ChunkPos.getPackedX(site.chunkKey());
            int cz = net.minecraft.util.math.ChunkPos.getPackedZ(site.chunkKey());
            StatusBeacon.beacon(lines, cx, cz, this.baseColor.argb(), topY);
        }
        if (this.tracers.get()) {
            SignalBook.View best = sites.get(0);
            int bx = net.minecraft.util.math.ChunkPos.getPackedX(best.chunkKey());
            int bz = net.minecraft.util.math.ChunkPos.getPackedZ(best.chunkKey());
            StatusBeacon.arrow(lines, StatusBeacon.playerEye(mc), bx, bz, this.baseColor.argb());
        }
    }
}
