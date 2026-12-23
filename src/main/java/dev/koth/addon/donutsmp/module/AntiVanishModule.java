package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.VanishTracker;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import dev.koth.addon.fx.module.setting.NumberSetting;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.world.GameMode;

/**
 * AntiVanish detector (Purxiy VanishTracker mechanism, re-implemented): polls the
 * client player list each tick; a player transitioning to SPECTATOR (or appearing as a
 * brand-new spectator after join-settle) is a vanish suspect. Read-only: sends nothing,
 * renders nothing. The tracker engine is pure Java and unit-tested.
 */
@Environment(EnvType.CLIENT)
public final class AntiVanishModule extends ClientModule {
    public static final String NAME = "AntiVanish";

    private final BooleanSetting announce = this.addSetting("announce", new BooleanSetting("Announce", true));
    private final NumberSetting settleSeconds = this.addSetting("settle-seconds", new NumberSetting("Join Settle (s)", 3.0F, 0.0F, 15.0F).step(1.0F));
    private final NumberSetting cooldownSeconds = this.addSetting("cooldown-seconds", new NumberSetting("Alert Cooldown (s)", 20.0F, 0.0F, 120.0F).step(5.0F));

    private VanishTracker tracker = new VanishTracker(3L, 20L);
    private MinecraftClient client;

    public AntiVanishModule() {
        super(NAME, "Watches the player list for spectator transitions (vanish suspects). Sends nothing.", ModuleCategory.CLIENT);
    }

    @Override
    public boolean persistEnabled() {
        return false;
    }

    @Override
    protected void onEnable() {
        this.tracker = new VanishTracker(this.settleSeconds.getInt(), this.cooldownSeconds.getInt());
        this.client = MinecraftClient.getInstance();
    }

    @Override
    protected void onDisable() {
        this.tracker.clear();
        this.client = null;
    }

    /**
     * Skid upgrade (stock AntiVanish sensors, javap-verified packet shapes):
     * unexplained interactable sounds (chest/barrel/shulker open/close) and
     * player-like particle bursts near no visible entity are vanish witnesses.
     * Read-only packet observation; no command-completion probes are sent
     * (bench rule — stock sends RequestCommandCompletions, we do not).
     */
    @EventHandler
    public void onPacket(dev.koth.addon.fx.event.impl.PacketReceiveNettyEvent event) {
        if (event.packet instanceof net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket sound) {
            String id = String.valueOf(sound.getSound().value().id());
            if (id.contains("chest") || id.contains("barrel") || id.contains("shulker")
                    || id.contains(".open") || id.contains(".close")) {
                long key = net.minecraft.util.math.ChunkPos.toLong(
                        ((int) sound.getX()) >> 4, ((int) sound.getZ()) >> 4);
                this.sensorEvents.add(new SensorEvent("sound " + id, key,
                        (int) sound.getX(), (int) sound.getY(), (int) sound.getZ()));
            }
        } else if (event.packet instanceof net.minecraft.network.packet.s2c.play.ParticleS2CPacket particle) {
            if (particle.getCount() >= 20) {
                long key = net.minecraft.util.math.ChunkPos.toLong(
                        ((int) particle.getX()) >> 4, ((int) particle.getZ()) >> 4);
                this.sensorEvents.add(new SensorEvent("particles x" + particle.getCount(), key,
                        (int) particle.getX(), (int) particle.getY(), (int) particle.getZ()));
            }
        }
    }

    private record SensorEvent(String detail, long chunkKey, int x, int y, int z) {
    }

    private final java.util.concurrent.ConcurrentLinkedQueue<SensorEvent> sensorEvents =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = this.client != null ? this.client : MinecraftClient.getInstance();
        if (mc == null || mc.world == null || mc.getNetworkHandler() == null) {
            return;
        }
        ClientPlayNetworkHandler handler = mc.getNetworkHandler();
        Map<String, String> snapshot = new HashMap<>();
        for (PlayerListEntry entry : handler.getPlayerList()) {
            if (entry == null || entry.getProfile() == null) {
                continue;
            }
            String uuid = String.valueOf(entry.getProfile().id());
            String name = entry.getProfile().name();
            if (name == null || name.isBlank()) {
                name = uuid;
            }
            snapshot.put(uuid, name + "|" + modeKind(entry.getGameMode()));
        }
        List<VanishTracker.Alert> alerts = this.tracker.observe(snapshot, System.nanoTime());
        SensorEvent sensor;
        while ((sensor = this.sensorEvents.poll()) != null) {
            boolean nearVisible = false;
            for (net.minecraft.entity.Entity entity : mc.world.getEntities()) {
                double d = entity.getEntityPos().distanceTo(new net.minecraft.util.math.Vec3d(sensor.x(), sensor.y(), sensor.z()));
                if (d < 3.0) {
                    nearVisible = true;
                    break;
                }
            }
            boolean invisibleNearby = false;
            for (net.minecraft.entity.Entity entity : mc.world.getEntities()) {
                if (entity.isInvisible() && entity.getEntityPos().distanceTo(
                        new net.minecraft.util.math.Vec3d(sensor.x(), sensor.y(), sensor.z())) < 6.0) {
                    invisibleNearby = true;
                    break;
                }
            }
            if ((invisibleNearby || !nearVisible) && this.announce.get() && this.notificationsOn()) {
                ModuleChat.send(this, ModuleChat.body()
                        .danger("vanish sensor ").value(sensor.detail())
                        .text(" at " + sensor.x() + "," + sensor.y() + "," + sensor.z()
                                + (invisibleNearby ? " (invisible entity nearby)" : " (no visible entity)")));
            }
        }
        if (alerts.isEmpty() || !this.announce.get()) {
            return;
        }
        if (this.notificationsOn()) {
            for (VanishTracker.Alert alert : alerts) {
                ModuleChat.send(this, ModuleChat.body()
                        .danger("vanish suspect ").value(alert.name())
                        .text(" switched to spectator"));
            }
        }
    }

    private static String modeKind(GameMode mode) {
        if (mode == null) {
            return VanishTracker.Mode.UNKNOWN.name();
        }
        return switch (mode) {
            case SURVIVAL -> VanishTracker.Mode.SURVIVAL.name();
            case CREATIVE -> VanishTracker.Mode.CREATIVE.name();
            case ADVENTURE -> VanishTracker.Mode.ADVENTURE.name();
            case SPECTATOR -> VanishTracker.Mode.SPECTATOR.name();
            default -> VanishTracker.Mode.UNKNOWN.name();
        };
    }
}
