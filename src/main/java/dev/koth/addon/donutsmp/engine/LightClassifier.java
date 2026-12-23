package dev.koth.addon.donutsmp.engine;

import java.util.BitSet;
import java.util.List;
import net.minecraft.network.packet.s2c.play.LightData;

/**
 * Classifies sky-light section payloads from chunk and light packets.
 *
 * <p>Adapted from Anubis LightDataClassifier + ChunkLightSnapshot (Mojang mappings), with the
 * Purxiy SectionLightMap states added: a payload whose every byte is the same non-extreme value is
 * {@code UNIFORM} (both nibbles equal, e.g. 0x77) — normal for a sealed surface in open air, a
 * different shape from varied light. A section whose sky nibble array was explicitly sent as 2,048
 * zero bytes below the base ceiling is the classic base signal; per Purxiy reference findings it
 * is a legacy encoding anomaly, weaker alone than this repo originally weighted it (see
 * CONTEXT.md Q3/Q7), so modules weight UNIFORM crossings separately and cross-confirm.</p>
 */
public final class LightClassifier {
    public static final int NIBBLES_PER_SECTION = 2048;
    public static final int BASE_DETECT_CEILING_Y = 62;

    public enum Payload {
        UNKNOWN,
        ZEROED_PRESENT,
        UNIFORM_MAX,
        /** Every byte identical, nibbles equal, value not 0 or 255 (e.g. 0x77). Purxiy UNIFORM. */
        UNIFORM,
        NORMAL
    }

    private LightClassifier() {
    }

    public static Payload classifyPayload(byte[] payload) {
        if (payload == null || payload.length != NIBBLES_PER_SECTION) {
            return Payload.UNKNOWN;
        }
        int first = payload[0] & 0xFF;
        for (byte value : payload) {
            if ((value & 0xFF) != first) {
                return Payload.NORMAL;
            }
        }
        if (first == 0) {
            return Payload.ZEROED_PRESENT;
        }
        if (first == 0xFF) {
            return Payload.UNIFORM_MAX;
        }
        return (first & 0x0F) == (first >>> 4) ? Payload.UNIFORM : Payload.NORMAL;
    }

    /** Purxiy SectionLightMap.apply validation: masks disjoint, payload counts match inited bits. */
    public static boolean masksConsistent(BitSet initedSky, BitSet emptySky, List<byte[]> nibbles) {
        if (initedSky == null || nibbles == null) {
            return false;
        }
        if (emptySky != null) {
            BitSet overlap = (BitSet) initedSky.clone();
            overlap.and(emptySky);
            if (!overlap.isEmpty()) {
                return false;
            }
        }
        if (initedSky.cardinality() != nibbles.size()) {
            return false;
        }
        for (byte[] payload : nibbles) {
            if (payload == null || payload.length != NIBBLES_PER_SECTION) {
                return false;
            }
        }
        return true;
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

    /** True when any ceiling-candidate inited section is Purxiy-UNIFORM (all bytes equal, not 0/255). */
    public static boolean hasUniformSky(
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
            if (classifyPayload(payload) == Payload.UNIFORM) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasUniformSky(LightData data, int bottomSectionY, int sectionCount, int ceilingExclusive) {
        if (data == null) {
            return false;
        }
        return hasUniformSky(
                data.getInitedSky(),
                data.getUninitedSky(),
                data.getSkyNibbles(),
                bottomSectionY,
                sectionCount,
                ceilingExclusive
        );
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
