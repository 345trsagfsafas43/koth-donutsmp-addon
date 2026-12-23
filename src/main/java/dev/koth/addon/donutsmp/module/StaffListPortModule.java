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
 * (archivePedro, DrDonutt, CryptoDaveYT). This port applies the regex to profile
 * names read-only (display-name/team-prefix parsing is not verified — not
 * claimed). Heuristic only: a regex/list hit is a candidate, not proof of staff
 * status. Roster diffs compare UUID sets, so simultaneous leave+join is caught.
 * AntiVanish covers the spectator-transition half; this is the roster half.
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
    // UUID -> name roster (identity persists across renames; diff joins/leaves).
    private final java.util.Map<String, String> staffByUuid = new java.util.HashMap<>();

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
        this.staffByUuid.clear();
    }

    @Override
    protected void onDisable() {
        this.staffNames.clear();
        this.staffByUuid.clear();
    }

    @EventHandler(stage = Stage.POST)
    public void onTick(TickEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.getNetworkHandler() == null) {
            return;
        }
        java.util.Map<String, String> nowStaffByUuid = new java.util.HashMap<>();
        for (PlayerListEntry entry : mc.getNetworkHandler().getPlayerList()) {
            if (entry == null || entry.getProfile() == null) {
                continue;
            }
            String name = entry.getProfile().name();
            if (name == null) {
                continue;
            }
            if (looksLikeStaff(name)) {
                nowStaffByUuid.put(String.valueOf(entry.getProfile().id()), name);
            }
        }
        // Roster diff by UUID (not count): A leaves + B joins same poll catches.
        java.util.Set<String> joined = new java.util.HashSet<>(nowStaffByUuid.keySet());
        joined.removeAll(this.staffByUuid.keySet());
        java.util.Set<String> left = new java.util.HashSet<>(this.staffByUuid.keySet());
        left.removeAll(nowStaffByUuid.keySet());
        boolean firstPoll = this.staffByUuid.isEmpty() && this.staffNames.isEmpty();
        this.staffNames.clear();
        this.staffNames.addAll(nowStaffByUuid.values());
        this.staffByUuid.clear();
        this.staffByUuid.putAll(nowStaffByUuid);
        if (!firstPoll && (!joined.isEmpty() || !left.isEmpty())
                && this.announce.get() && this.notificationsOn()) {
            java.util.List<String> joinNames = new ArrayList<>();
            for (String uuid : joined) {
                joinNames.add(nowStaffByUuid.get(uuid));
            }
            ModuleChat.send(this, ModuleChat.body()
                    .text(String.format(Locale.ROOT, "staff roster: +%s -%s (online %d, heuristic candidates)",
                            joinNames, left.size(), nowStaffByUuid.size())));
        }
    }
}
