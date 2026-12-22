package dev.koth.addon.donutsmp.engine;

import java.util.BitSet;
import java.util.List;
import net.minecraft.network.packet.s2c.play.LightData;

/**
 * Classifies sky-light section payloads from chunk and light packets.
 *
 * <p>Adapted from Anubis LightDataClassifier + ChunkLightSnapshot (Mojang mappings). A section whose
 * sky nibble array was explicitly sent as 2,048 zero bytes below the base ceiling is a base signal:
 * the server pushed a lighting update for a chunk that should have plain sky light there.</p>
 */
public final class LightClassifier {
    public static final int NIBBLES_PER_SECTION = 2048;
    public static final int BASE_DETECT_CEILING_Y = 62;

    public enum Payload {
        UNKNOWN,
        ZEROED_PRESENT,
        UNIFORM_MAX,
        NORMAL
    }

    private LightClassifier() {
    }

    public static Payload classifyPayload(byte[] payload) {
        if (payload == null || payload.length != NIBBLES_PER_SECTION) {
            return Payload.UNKNOWN;
        }
        boolean allZero = true;
        boolean allMax = true;
        for (byte value : payload) {
            if (value != 0) {
                allZero = false;
            }
            if (value != -1) {
                allMax = false;
            }
        }
        if (allZero) {
            return Payload.ZEROED_PRESENT;
        }
        return allMax ? Payload.UNIFORM_MAX : Payload.NORMAL;
    }

    /**
     * Mirrors Anubis LightDataClassifier.sentNotDark / ChunkLightSnapshot.candidate over raw masks.
     * Section index i is 1-based in the packet; index 0 and sectionCount + 1 are edge padding.
     */
    public static boolean hasZeroedSky(
            BitSet initedSky,
            BitSet emptySky,
            List<byte[]> nibbles,
            int bottomSectionY,
            int sectionCount,
            int ceilingExclusive
    ) {
        if (initedSky == null || nibbles == null || sectionCount <= 0) {
            return false;
        }
        int nextPayload = 0;
        int limit = sectionCount + 2;
        for (int i = 0; i < limit; i++) {
            boolean inited = initedSky.get(i);
            byte[] payload = null;
            if (inited) {
                payload = nextPayload < nibbles.size() ? nibbles.get(nextPayload) : null;
                nextPayload++;
            } else if (emptySky != null && emptySky.get(i)) {
                continue;
            }
            if (!inited || i < 1 || i > sectionCount) {
                continue;
            }
            if (!isCandidate(i, bottomSectionY, ceilingExclusive)) {
                continue;
            }
            if (classifyPayload(payload) == Payload.ZEROED_PRESENT) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasZeroedSky(LightData data, int bottomSectionY, int sectionCount, int ceilingExclusive) {
        if (data == null) {
            return false;
        }
        return hasZeroedSky(
                data.getInitedSky(),
                data.getUninitedSky(),
                data.getSkyNibbles(),
                bottomSectionY,
                sectionCount,
                ceilingExclusive
        );
    }

    public static boolean isCandidate(int sectionIndex, int bottomSectionY, int ceilingExclusive) {
        int topY = (bottomSectionY + sectionIndex - 1) * 16 + 15;
        return topY < ceilingExclusive;
    }
}
