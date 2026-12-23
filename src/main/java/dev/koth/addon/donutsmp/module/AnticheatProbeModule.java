package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.FingerprintStats;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.impl.PacketReceiveNettyEvent;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.packet.BrandCustomPayload;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.network.packet.s2c.common.CommonPingS2CPacket;
import net.minecraft.network.packet.s2c.common.CustomPayloadS2CPacket;
import net.minecraft.network.packet.s2c.common.DisconnectS2CPacket;
import net.minecraft.network.packet.s2c.play.ChunkDataS2CPacket;
import net.minecraft.network.packet.s2c.play.ChunkLoadDistanceS2CPacket;
import net.minecraft.network.packet.s2c.play.GameJoinS2CPacket;
import net.minecraft.network.packet.s2c.play.LightUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;

/**
 * Passive anticheat fingerprint probe. Sends nothing, changes no input: it only
 * records what the server already sent (brand, payload channels, disconnect text,
 * ping cadence, position corrections, chunk/light rates) and appends it to the
 * client log (and chat for the visible ones) so a session can be classified as
 * Grim / Astro / custom from evidence instead of rumour.
 */
@Environment(EnvType.CLIENT)
public final class AnticheatProbeModule extends ClientModule {
    public static final String NAME = "Anticheat Probe";

    private record Event(String kind, String detail) {
    }

    private final BooleanSetting announce = this.addSetting("announce", new BooleanSetting("Announce", true));
    private final FingerprintStats stats = new FingerprintStats();
    private final ConcurrentLinkedQueue<Event> pending = new ConcurrentLinkedQueue<>();
    private boolean announcedBrand;
    private long sessionStartNanos;

    public AnticheatProbeModule() {
        super(NAME, "Passive log of server packets for anticheat classification. Sends nothing.", ModuleCategory.CLIENT);
    }

    @Override
    public boolean persistEnabled() {
        return false;
    }

    @Override
    protected void onEnable() {
        this.stats.clear();
        this.pending.clear();
        this.announcedBrand = false;
        this.sessionStartNanos = System.nanoTime();
    }

    @Override
    protected void onDisable() {
        if (this.sessionStartNanos != 0L) {
            ModuleChat.send(this, "session " + this.summary());
        }
        this.sessionStartNanos = 0L;
    }

    @EventHandler
    public void onPacket(PacketReceiveNettyEvent event) {
        var packet = event.packet;
        long now = System.nanoTime();
        if (packet instanceof CustomPayloadS2CPacket custom) {
            CustomPayload payload = custom.payload();
            if (payload instanceof BrandCustomPayload brand) {
                this.pending.add(new Event("brand", brand.brand()));
            } else {
                this.pending.add(new Event("channel", payload.getId().id().toString()));
            }
        } else if (packet instanceof DisconnectS2CPacket disconnect) {
            this.pending.add(new Event("disconnect", disconnect.reason().getString()));
        } else if (packet instanceof CommonPingS2CPacket) {
            this.pending.add(new Event("ping", Long.toString(now)));
        } else if (packet instanceof PlayerPositionLookS2CPacket look) {
            // Immutable record components: safe to stringify on the Netty thread.
            // Relatives tell absolute teleports from relative deltas; the stats keep the last one verbatim.
            this.pending.add(new Event("correction",
                    "rel=" + look.relatives() + " pos=" + look.change().position()));
        } else if (packet instanceof GameJoinS2CPacket join) {
            this.pending.add(new Event("join", join.viewDistance() + "," + join.simulationDistance()));
        } else if (packet instanceof ChunkLoadDistanceS2CPacket distance) {
            this.pending.add(new Event("distance", Integer.toString(distance.getDistance())));
        } else if (packet instanceof ChunkDataS2CPacket) {
            this.pending.add(new Event("chunkdata", Long.toString(now)));
        } else if (packet instanceof LightUpdateS2CPacket) {
            this.pending.add(new Event("light", Long.toString(now)));
        }
    }

    @EventHandler
    public void onTick(TickEvent event) {
        Event item;
        while ((item = this.pending.poll()) != null) {
            switch (item.kind()) {
                case "brand" -> {
                    this.stats.recordBrand(item.detail());
                    if (this.announce.get() && !this.announcedBrand) {
                        this.announcedBrand = true;
                        ModuleChat.send(this, ModuleChat.body().text("server brand ").value(item.detail()));
                    }
                }
                case "channel" -> this.stats.recordChannel(item.detail());
                case "disconnect" -> {
                    this.stats.recordDisconnect(item.detail());
                    if (this.announce.get()) {
                        ModuleChat.send(this, ModuleChat.body().danger("disconnect: ").text(item.detail()));
                    }
                }
                case "ping" -> this.stats.recordPing(Long.parseLong(item.detail()));
                case "correction" -> this.stats.recordCorrection(item.detail());
                case "join" -> {
                    String[] parts = item.detail().split(",", -1);
                    this.stats.recordJoin(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
                    if (this.announce.get()) {
                        ModuleChat.send(this, ModuleChat.body().text("server distances ")
                                .value("view=" + parts[0] + " sim=" + parts[1]));
                    }
                }
                case "distance" -> this.stats.recordDistance(Integer.parseInt(item.detail()));
                case "chunkdata" -> this.stats.recordChunkData(Long.parseLong(item.detail()));
                case "light" -> this.stats.recordLightUpdate(Long.parseLong(item.detail()));
                default -> {
                }
            }
        }
    }

    public String summary() {
        FingerprintStats.Snapshot snapshot = this.stats.snapshot(System.nanoTime());
        // Everything ANTICHEAT.md classification needs, on one line: channel names (not just
        // the count), ping median *and* spread (regularity is the Grim tell), correction detail.
        return String.format(Locale.ROOT,
                "brand=%s view/sim=[%s] channels=%s pings=%d medianGap=%.1fms gapStd=%.1fms corrections=%d lastCorrection=%s chunkData=%d light=%d disconnect=%s",
                snapshot.brand(), snapshot.serverDistances(), snapshot.channels(),
                snapshot.pingCount(), snapshot.pingMedianGapMs(), snapshot.pingGapStdMs(),
                snapshot.corrections(), snapshot.lastCorrection() == null ? "none" : snapshot.lastCorrection(),
                snapshot.chunkDataCount(),
                snapshot.lightUpdateCount(), snapshot.lastDisconnect() == null ? "none" : snapshot.lastDisconnect());
    }
}
