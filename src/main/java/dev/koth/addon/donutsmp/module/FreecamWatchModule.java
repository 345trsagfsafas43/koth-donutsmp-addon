package dev.koth.addon.donutsmp.module;

import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

/**
 * Local Camera Detach Watch (renamed scope, AUDIT P1): watches ONLY the local
 * client's camera state. A remote player's client-side freecam is not exposed
 * by normal entity state — this module cannot and does not claim to detect
 * other players freecamming. It flags when the local camera entity stops
 * tracking the local player with sustained drift. No setCameraEntity calls,
 * no movement, no input simulation. Donor seams read-only: Gooba Freecam/
 * FreecamGameRendererMixin, Purxiy CameraFreecamMixin, Anubis MixinCamera.
 */
@Environment(EnvType.CLIENT)
public final class FreecamWatchModule extends ClientModule {
    public static final String NAME = "Freecam Watch";

    private final BooleanSetting announce = this.addSetting("announce", new BooleanSetting("Announce", true));
    private final NumberSetting driftBlocks = this.addSetting("drift-blocks", new NumberSetting("Drift (blocks)", 8.0F, 2.0F, 64.0F).step(1.0F));
    private final NumberSetting driftSeconds = this.addSetting("drift-seconds", new NumberSetting("Drift Sustained (s)", 3.0F, 1.0F, 30.0F).step(1.0F));

    private Vec3d driftStartPos;
    private long driftStartNanos;

    public FreecamWatchModule() {
        super(NAME, "Local camera detach watch (local client only; never detaches).", ModuleCategory.CLIENT);
        this.usesNotifications();
    }

    @Override
    public boolean persistEnabled() {
        return false;
    }

    @Override
    protected void onEnable() {
        this.driftStartPos = null;
        this.driftStartNanos = 0L;
    }

    @Override
    protected void onDisable() {
        this.driftStartPos = null;
        this.driftStartNanos = 0L;
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.player == null || mc.gameRenderer == null) {
            return;
        }
        Camera camera = mc.gameRenderer.getCamera();
        Entity cameraEntity = camera.getFocusedEntity();
        long now = System.nanoTime();
        UUID cameraId = cameraEntity == null ? null : cameraEntity.getUuid();
        boolean detached = cameraId != null && !cameraId.equals(mc.player.getUuid())
                || cameraEntity != mc.getCameraEntity();
        if (detached) {
            Vec3d pos = camera.getCameraPos();
            if (this.driftStartPos == null) {
                this.driftStartPos = pos;
                this.driftStartNanos = now;
            }
            double drift = pos.distanceTo(this.driftStartPos);
            double seconds = (now - this.driftStartNanos) / 1_000_000_000.0;
            if (drift >= this.driftBlocks.get() && seconds >= this.driftSeconds.get()) {
                if (this.announce.get() && this.notificationsOn()) {
                    ModuleChat.send(this, ModuleChat.body()
                            .danger("camera detached ")
                            .value(String.format(Locale.ROOT, "drift %.0fb held %.0fs (camera=%s)", drift, seconds, cameraId)));
                }
                this.driftStartNanos = now;
                this.driftStartPos = pos;
            }
        } else {
            this.driftStartPos = null;
        }
    }
}
