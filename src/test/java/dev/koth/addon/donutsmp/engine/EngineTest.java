package dev.koth.addon.donutsmp.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class EngineTest {
    // Same bit layout as ChunkPos.toLong, without loading Minecraft classes in plain JUnit.
    private static long pack(int x, int z) { return ((long) x & 0xFFFFFFFFL) << 32 | ((long) z & 0xFFFFFFFFL); }
    private static final long SECOND = 1_000_000_000L;

    @Test
    void signalBookDecaysExponentially() {
        SignalBook book = new SignalBook(45.0F);
        long key = pack(3, -2);
        book.add(key, SignalBook.Kind.ZERO_LIGHT, 10.0F, 10 * SECOND, "zeroed sky section");
        assertEquals(10.0F, book.score(key, 10 * SECOND), 0.001F);
        assertEquals(10.0F * Math.exp(-1.0), book.score(key, 55 * SECOND), 0.01F);
        SignalBook.View view = book.view(key, 55 * SECOND);
        assertNotNull(view);
        assertEquals(1, view.zeroLightHits());
        assertEquals("zero-sky x1", view.summary());
    }

    @Test
    void replayFixtureProducesExpectedPeaks() throws Exception {
        SignalBook book = new SignalBook(45.0F);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                EngineTest.class.getResourceAsStream("/fixtures/replay.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\\s+", 6);
                int chunkX = Integer.parseInt(parts[0]);
                int chunkZ = Integer.parseInt(parts[1]);
                SignalBook.Kind kind = SignalBook.Kind.valueOf(parts[2]);
                float weight = Float.parseFloat(parts[3]);
                long now = Long.parseLong(parts[4]);
                String detail = parts.length > 5 ? parts[5] : "";
                book.add(pack(chunkX, chunkZ), kind, weight, now, detail);
            }
        }
        long now = 4 * SECOND;
        double expected = (10.0 * Math.exp(-1.0 / 45.0) + 10.0) * Math.exp(-2.0 / 45.0);
        assertEquals((float) expected, book.score(pack(10, 20), now), 0.05F);
        List<SignalBook.View> top = book.snapshot(now, 1.0F, 10);
        assertTrue(top.size() >= 2);
        assertEquals(pack(10, 20), top.get(0).chunkKey());
        assertEquals(1, top.get(0).zeroLightHits());
        assertEquals(1, top.get(0).tickChanges());
    }

    @Test
    void lightClassifierFlagsZeroedCandidatesOnly() {
        byte[] zeros = new byte[LightClassifier.NIBBLES_PER_SECTION];
        byte[] maxed = new byte[LightClassifier.NIBBLES_PER_SECTION];
        java.util.Arrays.fill(maxed, (byte) -1);
        byte[] normal = new byte[LightClassifier.NIBBLES_PER_SECTION];
        normal[7] = 3;
        assertEquals(LightClassifier.Payload.ZEROED_PRESENT, LightClassifier.classifyPayload(zeros));
        assertEquals(LightClassifier.Payload.UNIFORM_MAX, LightClassifier.classifyPayload(maxed));
        assertEquals(LightClassifier.Payload.NORMAL, LightClassifier.classifyPayload(normal));
        assertEquals(LightClassifier.Payload.UNKNOWN, LightClassifier.classifyPayload(new byte[12]));

        // Overworld bottom section is -4. Index 8 => top Y = ( -4+8-1)*16+15 = 63, above ceiling 62? candidate uses < ceilingExclusive(62): 63<62 false.
        // Index 7 => top Y = 47 < 62 true.
        BitSet inited = new BitSet();
        inited.set(7);
        inited.set(8);
        BitSet empty = new BitSet();
        assertTrue(LightClassifier.hasZeroedSky(inited, empty, List.of(zeros, zeros), -4, 24, 62));
        // Only the above-ceiling zeroed section sent: not a base signal.
        BitSet onlyHigh = new BitSet();
        onlyHigh.set(8);
        assertFalse(LightClassifier.hasZeroedSky(onlyHigh, empty, List.of(zeros), -4, 24, 62));
        // Empty-mask sections are not zeroed-present signals.
        BitSet emptyOnly = new BitSet();
        emptyOnly.set(7);
        assertFalse(LightClassifier.hasZeroedSky(new BitSet(), emptyOnly, List.of(), -4, 24, 62));
    }

    @Test
    void bypassMathRingAndThreshold() {
        assertEquals(7, BypassMath.ringStart(5, 0));
        assertEquals(9, BypassMath.ringStart(5, 2));
        assertEquals(8.0F, BypassMath.threshold(5), 0.001F);
        assertTrue(BypassMath.threshold(10) < BypassMath.threshold(5));
        assertTrue(BypassMath.threshold(1) > BypassMath.threshold(5));
        assertEquals(7, BypassMath.chunkDistance(0, 0, 7, -3));
        assertTrue(BypassMath.inOuterRing(7, 0, 0, 0, 7, 12));
        assertFalse(BypassMath.inOuterRing(6, 0, 0, 0, 7, 12));
        assertFalse(BypassMath.inOuterRing(13, 0, 0, 0, 7, 12));
        assertEquals(1.0F, BypassMath.radialWeight(0, 0, 5), 0.001F);
        assertTrue(BypassMath.radialWeight(5, 5, 5) < 1.0F);
    }

    @Test
    void frozenWitnessMarksStaticMobsAfterFortySeconds() {
        FrozenWitness witness = new FrozenWitness();
        IntOpenHashSet seen = new IntOpenHashSet();
        seen.add(42);
        long key = pack(9, 9);
        witness.observe(42, key, 100.0, 64.0, 100.0, 0L);
        witness.observe(42, key, 100.0, 64.0, 100.0, 10 * SECOND);
        witness.sweep(seen, 39 * SECOND);
        assertTrue(witness.frozen().isEmpty());
        witness.sweep(seen, 41 * SECOND);
        assertTrue(witness.frozen().contains(key));
        // Moving again clears it on the next sweep.
        witness.observe(42, key, 101.0, 64.0, 100.0, 42 * SECOND);
        witness.sweep(seen, 43 * SECOND);
        assertTrue(witness.frozen().isEmpty());
    }

    @Test
    void fingerprintStatsAggregateSession() {
        FingerprintStats stats = new FingerprintStats();
        stats.recordBrand("fabric");
        stats.recordChannel("grim:transactions");
        stats.recordChannel("minecraft:brand");
        stats.recordJoin("view=8 sim=5");
        for (int i = 0; i < 10; i++) {
            stats.recordPing(i * 50_000_000L);
        }
        stats.recordCorrection("0,64,0");
        stats.recordChunkData(0L);
        stats.recordLightUpdate(0L);
        stats.recordDisconnect("Flying is not enabled");
        FingerprintStats.Snapshot snapshot = stats.snapshot(1_000_000_000L);
        assertEquals("fabric", snapshot.brand());
        assertEquals(2, snapshot.channels().size());
        assertEquals(10, snapshot.pingCount());
        assertEquals(50.0, snapshot.pingMedianGapMs(), 0.001);
        assertEquals(1, snapshot.corrections());
        assertEquals(1, snapshot.chunkDataCount());
        assertEquals("Flying is not enabled", snapshot.lastDisconnect());
        assertTrue(stats.pingCadence(0L).contains("50.0"));
    }
}
