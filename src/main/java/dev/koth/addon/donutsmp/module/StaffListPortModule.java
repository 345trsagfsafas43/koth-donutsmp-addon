package dev.koth.addon.donutsmp.module;

import dev.koth.addon.donutsmp.engine.VanishTracker;
import dev.koth.addon.fx.chat.ModuleChat;
import dev.koth.addon.fx.event.EventHandler;
import dev.koth.addon.fx.event.Stage;
import dev.koth.addon.fx.event.impl.TickEvent;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleCategory;
import dev.koth.addon.fx.module.setting.BooleanSetting;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.PlayerListEntry;

/**
 * Port of KOTH's StaffList (isStaffPlayer, getStaffMembers, getOnlineStaffCount):
 * staff-roster watch over the player list. Stock matches badge text against the
 * role regex (?i)(?<![a-z0-9_])(owner|founder|admin|administrator|mod|moderator|
 * helper|staff|support|developer|dev)(?![a-z0-9_]) plus a hard-coded name list
 * (archivePedro, DrDonutt, CryptoDaveYT). This port applies the same regex to
 * player-list entry names/display names read-only and counts matches; the
 * hard-coded stock names are included verbatim from the javap report.
 * AntiVanish covers the spectator-transition half; this is the roster/count half.
 */
@Environment(EnvType.CLIENT)
public final class StaffListPortModule extends ClientModule {
    public static final String NAME = "Staff List";

    /** Stock role regex (javap-verified) + hard-coded stock names. */
    private static final java.util.regex.Pattern STAFF_ROLE = java.util.regex.Pattern.compile(
            "(?i)(?<![a-z0-9_])(owner|founder|admin|administrator|mod|moderator|helper|staff|support|developer|dev)(?![a-z0-9_])");
    private static final Set<String> STOCK_STAFF_NAMES = Set.of("archivePedro", "DrDonutt", "CryptoDaveYT");

    private final BooleanSetting announce = this.addSetting("announce", new BooleanSetting("Announce Changes", true));

    private final Set<String> staffNames = new HashSet<>();
    private final Set<String> knownByUuid = new HashSet<>();
    private int lastStaffCount = -1;

    public StaffListPortModule() {
        super(NAME, "KOTH StaffList port: staff roster watch over the player list.", ModuleCategory.CLIENT);
        this.usesNotifications();
    }

    @Override
    public boolean persistEnabled() {
        return false;
    }

    /** Stock parity: online staff count at last tick. */
    public int getOnlineStaffCount() {
        return this.staffNames.size();
    }

    /** Stock parity: current staff member names (heuristic roster). */
    public List<String> getStaffNames() {
        return List.copyOf(this.staffNames);
    }

    public static boolean looksLikeStaff(String name) {
        if (name == null) {
            return false;
        }
        if (STOCK_STAFF_NAMES.contains(name)) {
            return true;
        }
        return STAFF_ROLE.matcher(name).find();
    }

    public static boolean isStaffPlayer(UUID uuid, String name) {
        return looksLikeStaff(name);
    }

    @Override
    protected void onEnable() {
        this.staffNames.clear();
        this.knownByUuid.clear();
        this.lastStaffCount = -1;
    }

    @Override
    protected void onDisable() {
        this.staffNames.clear();
        this.knownByUuid.clear();
        this.lastStaffCount = -1;
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.getNetworkHandler() == null) {
            return;
        }
        List<String> nowStaff = new ArrayList<>();
        for (PlayerListEntry entry : mc.getNetworkHandler().getPlayerList()) {
            if (entry == null || entry.getProfile() == null) {
                continue;
            }
            String name = entry.getProfile().name();
            if (name == null) {
                continue;
            }
            String uuid = String.valueOf(entry.getProfile().id());
            boolean staff = looksLikeStaff(name);
            if (staff) {
                nowStaff.add(name);
            }
            this.knownByUuid.add(uuid);
        }
        boolean changed = this.lastStaffCount >= 0 && nowStaff.size() != this.lastStaffCount;
        this.staffNames.clear();
        this.staffNames.addAll(nowStaff);
        if (changed && this.announce.get() && this.notificationsOn()) {
            ModuleChat.send(this, ModuleChat.body()
                    .text(String.format(Locale.ROOT, "staff online: %d %s", nowStaff.size(), nowStaff)));
        }
        this.lastStaffCount = nowStaff.size();
    }
}
