package dev.koth.addon.donutsmp.module;

import dev.koth.addon.fx.event.impl.Render3DEvent;
import dev.koth.addon.fx.util.FoglessLines;
import java.util.Locale;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * Shared in-world overlay helper for the Donut engine ports: colored chunk
 * columns ("beacons") + ground plates rendered with KOTH's FoglessLines.
 * Mirrors the stock render calls (Bloodhound pins/tracers, Sus beam flags)
 * on our own SignalBook — render-only, no state changes.
 */
public final class StatusBeacon {
    private StatusBeacon() {
    }

    /** Vertical beacon column over a chunk with an optional top ring. */
    public static void beacon(FoglessLines lines, int chunkX, int chunkZ, int color, int topY) {
        double x0 = chunkX * 16.0;
        double z0 = chunkZ * 16.0;
        double x1 = x0 + 16.0;
        double z1 = z0 + 16.0;
        lines.box(new Box(x0, -64.0, z0, x1, topY, z1), color, 1.5F);
    }

    /** Flat ground plate at YMARKER over a chunk (Classic flag style). */
    public static void plate(FoglessLines lines, int chunkX, int chunkZ, int color) {
        double x0 = chunkX * 16.0;
        double z0 = chunkZ * 16.0;
        lines.box(new Box(x0, 63.05, z0, x0 + 16.0, 63.1, z0 + 16.0), color, 1.5F);
    }

    /** Arcing arrow from the player to a chunk center (Prime-style). */
    public static void arrow(FoglessLines lines, Vec3d from, int chunkX, int chunkZ, int color) {
        Vec3d to = new Vec3d(chunkX * 16.0 + 8.0, 64.0, chunkZ * 16.0 + 8.0);
        double dist = from.distanceTo(to);
        if (dist < 2.0) {
            return;
        }
        double lift = Math.max(6.0, Math.min(60.0, dist * 0.22));
        Vec3d control = from.add(to).multiply(0.5).add(0.0, lift, 0.0);
        int steps = 24;
        Vec3d previous = null;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double u = 1.0 - t;
            Vec3d point = from.multiply(u * u).add(control.multiply(2.0 * u * t)).add(to.multiply(t * t));
            if (previous != null) {
                lines.line(previous, point, color, 2.0F);
            }
            previous = point;
        }
    }

    /** Top-site card text (Bloodhound Status Card parity, chat fallback included). */
    public static String siteCardLine(String label, int x, int y, int z, double score) {
        return String.format(Locale.ROOT, "%s %d,%d,%d score %.1f", label, x, y, z, score);
    }

    public static Vec3d playerEye(MinecraftClient mc) {
        if (mc.player == null) {
            return Vec3d.ZERO;
        }
        return mc.player.getEntityPos().add(0.0, 1.0, 0.0);
    }

    public static BlockPos chunkCenter(int chunkX, int chunkZ, int y) {
        return new BlockPos((chunkX << 4) + 8, y, (chunkZ << 4) + 8);
    }
}
