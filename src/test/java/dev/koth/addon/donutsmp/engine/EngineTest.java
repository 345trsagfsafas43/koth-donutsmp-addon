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
import java.util.Map;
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
        // Purxiy UNIFORM: all bytes equal, nibbles equal, not 0/255 (0x77).
        byte[] uniform = new byte[LightClassifier.NIBBLES_PER_SECTION];
        java.util.Arrays.fill(uniform, (byte) 0x77);
        assertEquals(LightClassifier.Payload.UNIFORM, LightClassifier.classifyPayload(uniform));
        // Same byte everywhere but nibbles differ (0x70): varied, not uniform.
        byte[] split = new byte[LightClassifier.NIBBLES_PER_SECTION];
        java.util.Arrays.fill(split, (byte) 0x70);
        assertEquals(LightClassifier.Payload.NORMAL, LightClassifier.classifyPayload(split));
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
        // UNIFORM classifier path: candidate index 7 (top Y 47 < 62) only.
        assertTrue(LightClassifier.hasUniformSky(inited, empty, List.of(uniform, zeros), -4, 24, 62));
        BitSet onlyHighUniform = new BitSet();
        onlyHighUniform.set(8);
        assertFalse(LightClassifier.hasUniformSky(onlyHighUniform, empty, List.of(uniform), -4, 24, 62));
        // Mask-consistency gate (Purxiy SectionLightMap.apply).
        assertTrue(LightClassifier.masksConsistent(inited, empty, List.of(zeros, zeros)));
        assertFalse(LightClassifier.masksConsistent(inited, empty, List.of(zeros)));
        BitSet overlap = new BitSet();
        overlap.set(7);
        assertFalse(LightClassifier.masksConsistent(inited, overlap, List.of(zeros, zeros)));
    }

    @Test
    void signalBookCountsUniformAndConstructionKinds() {
        SignalBook book = new SignalBook(45.0F);
        long key = pack(5, 5);
        book.add(key, SignalBook.Kind.UNIFORM_LIGHT, 1.0F, 0L, "uniform sky section");
        book.add(key, SignalBook.Kind.CONSTRUCTION, 6.0F, SECOND, "construction x12 @y<=31");
        SignalBook.View view = book.view(key, 2 * SECOND);
        assertNotNull(view);
        assertEquals(1, view.uniformLights());
        assertEquals(1, view.constructions());
        assertEquals(0, view.chunkTickeds());
        assertTrue(view.summary().contains("uniform x1"));
        assertTrue(view.summary().contains("construct x1"));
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
        stats.recordJoin(8, 5);
        for (int i = 0; i < 10; i++) {
            stats.recordPing(i * 50_000_000L);
        }
        stats.recordCorrection("rel=[] pos=(0.0, 64.0, 0.0)");
        stats.recordChunkData(0L);
        stats.recordLightUpdate(0L);
        stats.recordDisconnect("Flying is not enabled");
        FingerprintStats.Snapshot snapshot = stats.snapshot(1_000_000_000L);
        assertEquals("fabric", snapshot.brand());
        assertEquals(2, snapshot.channels().size());
        assertEquals(10, snapshot.pingCount());
        assertEquals(50.0, snapshot.pingMedianGapMs(), 0.001);
        assertEquals(0.0, snapshot.pingGapStdMs(), 0.001);
        assertEquals("view=8 sim=5", snapshot.serverDistances());
        assertEquals(1, snapshot.corrections());
        assertEquals("rel=[] pos=(0.0, 64.0, 0.0)", snapshot.lastCorrection());
        assertEquals(1, snapshot.chunkDataCount());
        assertEquals("Flying is not enabled", snapshot.lastDisconnect());
        assertTrue(stats.pingCadence(0L).contains("50.0"));
    }

    @Test
    void fingerprintStatsDistanceDoesNotClobberSimAndPingTotalIsUncapped() {
        FingerprintStats stats = new FingerprintStats();
        stats.recordJoin(8, 5);
        stats.recordDistance(12);
        assertEquals("view=12 sim=5", stats.snapshot(0L).serverDistances());
        // 300 pings at 50 ms: median window caps at 256, total must not.
        for (int i = 0; i < 300; i++) {
            stats.recordPing(i * 50_000_000L);
        }
        FingerprintStats.Snapshot snapshot = stats.snapshot(0L);
        assertEquals(300, snapshot.pingCount());
        assertEquals(50.0, snapshot.pingMedianGapMs(), 0.001);
    }

    @Test
    void vanishTrackerSettleSuppressesJoinChurnThenAlerts() {
        VanishTracker tracker = new VanishTracker(3L, 20L);
        Map<String, String> normal = Map.of("u1", "Alex|SURVIVAL", "u2", "Sam|SURVIVAL");
        // t=0: join snapshot. t=1s: Sam already spectator - inside settle, no alert.
        assertTrue(tracker.observe(normal, 0L).isEmpty());
        List<VanishTracker.Alert> duringSettle = tracker.observe(
                Map.of("u1", "Alex|SURVIVAL", "u2", "Sam|SPECTATOR"), SECOND);
        assertTrue(duringSettle.isEmpty());
        // t=4s: settle passed, Alex flips to spectator - queued, batched for 450 ms.
        assertTrue(tracker.observe(Map.of("u1", "Alex|SPECTATOR", "u2", "Sam|SPECTATOR"), 4 * SECOND).isEmpty());
        // t=4.6s: batch settled, one alert for Alex only (Sam's during-settle flip stayed silent).
        List<VanishTracker.Alert> alerts = tracker.observe(
                Map.of("u1", "Alex|SPECTATOR", "u2", "Sam|SPECTATOR"), 4 * SECOND + 460_000_000L);
        assertEquals(1, alerts.size());
        assertEquals("Alex", alerts.get(0).name());
        // Cooldown: Alex back to survival then spectator again at t=10s is inside 20 s - suppressed.
        tracker.observe(Map.of("u1", "Alex|SURVIVAL", "u2", "Sam|SPECTATOR"), 8 * SECOND);
        assertTrue(tracker.observe(Map.of("u1", "Alex|SPECTATOR", "u2", "Sam|SPECTATOR"), 10 * SECOND).isEmpty());
        assertTrue(tracker.isVanished("u1"));
        assertEquals(2, tracker.knownCount());
        // Empty list is legal.
        assertTrue(tracker.observe(Map.of(), 30 * SECOND).isEmpty());
        assertEquals(0, tracker.knownCount());
    }

    @Test
    void chunkSnapshotBookDiffsSectionsAndEvicts() {
        ChunkSnapshotBook book = new ChunkSnapshotBook(4);
        long keyA = pack(1, 1);
        long keyB = pack(2, 2);
        ChunkSnapshotBook.SectionSig[] first = {
                new ChunkSnapshotBook.SectionSig(111L, 0L, 4096, 0),
                ChunkSnapshotBook.SectionSig.EMPTY
        };
        assertEquals(0, book.put(keyA, first));
        // Identical re-put: no change.
        assertEquals(0, book.put(keyA, first.clone()));
        // One section changed.
        ChunkSnapshotBook.SectionSig[] changed = {
                new ChunkSnapshotBook.SectionSig(222L, 0L, 4096, 0),
                ChunkSnapshotBook.SectionSig.EMPTY
        };
        assertTrue(book.ticked(keyA, changed));
        assertFalse(book.ticked(keyA, changed.clone()));
        // LRU cap: 4 chunks max, eldest evicted.
        book.put(pack(3, 3), first);
        book.put(pack(4, 4), first);
        book.put(pack(5, 5), first);
        assertEquals(4, book.size());
        assertFalse(book.holds(keyB));
        // Construction-count rides the signature separately from the fold.
        ChunkSnapshotBook.SectionSig sig = new ChunkSnapshotBook.SectionSig(7L, 99L, 10, 12);
        assertEquals(12, sig.constructionCount());
        assertEquals(99L, sig.construction());
    }

    @Test
    void growthSignalsMatchStockEvidenceTable() {
        // WorldSignalType.<clinit> (javap): AMETHYST 6.0/min16, others 2.0/min6, BEEHIVE 16.0/min6.
        assertEquals(0.0F, GrowthSignals.evidence(GrowthSignals.Kind.AMETHYST, 15), 0.001F);
        assertEquals(6.0F, GrowthSignals.evidence(GrowthSignals.Kind.AMETHYST, 16), 0.001F);
        assertEquals(12.0F, GrowthSignals.evidence(GrowthSignals.Kind.AMETHYST, 17), 0.001F);
        assertEquals(2.0F, GrowthSignals.evidence(GrowthSignals.Kind.KELP, 6), 0.001F);
        assertEquals(0.0F, GrowthSignals.evidence(GrowthSignals.Kind.BAMBOO, 5), 0.001F);
        assertEquals(16.0F, GrowthSignals.evidence(GrowthSignals.Kind.BEEHIVE, 6), 0.001F);
        assertTrue(GrowthSignals.qualifies(GrowthSignals.Kind.DRIPSTONE, 6));
        assertFalse(GrowthSignals.qualifies(GrowthSignals.Kind.VINES, 5));
        assertEquals(6.0F + 2.0F + 16.0F, GrowthSignals.totalEvidence(16, 6, 0, 0, 0, 0, 6), 0.001F);
    }

    @Test
    void geodeJudgeMatchesDonorThresholds() {
        // MIN_BODY 12: smaller bodies never verdict.
        assertEquals(GeodeJudge.Verdict.NONE,
                GeodeJudge.judge(new GeodeJudge.Counts(11, 11, 11, 11, 11, 44, 8)));
        // GROWN: >=5 grown crystals at >=30% share.
        assertEquals(GeodeJudge.Verdict.GROWN,
                GeodeJudge.judge(new GeodeJudge.Counts(20, 20, 20, 6, 2, 80, 0)));
        // TICKING: >=10 buds at >=65% of crystals.
        assertEquals(GeodeJudge.Verdict.TICKING,
                GeodeJudge.judge(new GeodeJudge.Counts(20, 20, 14, 1, 10, 56, 0)));
        // EMPTIED: faces >=280 with budding readable share.
        GeodeJudge.Counts emptied = new GeodeJudge.Counts(300, 20, 0, 0, 0, 300, 0);
        assertEquals(GeodeJudge.Verdict.EMPTIED, GeodeJudge.judge(emptied));
        assertEquals(10.0F, GeodeJudge.weight(GeodeJudge.Verdict.TICKING), 0.001F);
        assertEquals(0.0F, GeodeJudge.weight(GeodeJudge.Verdict.NONE), 0.001F);
    }

    @Test
    void growthRunEvidenceCountsColumnsNotBlocks() {
        // Stock V2 measureRunLength: one tall column is one witness.
        assertEquals(0.0F, GrowthSignals.runEvidence(GrowthSignals.Kind.KELP, new int[] {19}), 0.001F);
        assertEquals(2.0F, GrowthSignals.runEvidence(GrowthSignals.Kind.KELP, new int[] {20}), 0.001F);
        assertEquals(4.0F, GrowthSignals.runEvidence(GrowthSignals.Kind.KELP, new int[] {21}), 0.001F);
        assertEquals(2.0F, GrowthSignals.runEvidence(GrowthSignals.Kind.BAMBOO, new int[] {12}), 0.001F);
        assertEquals(0.0F, GrowthSignals.runEvidence(GrowthSignals.Kind.BAMBOO, new int[] {11}), 0.001F);
        assertEquals(2.0F, GrowthSignals.runEvidence(GrowthSignals.Kind.VINES, new int[] {10}), 0.001F);
        assertEquals(2.0F, GrowthSignals.runEvidence(GrowthSignals.Kind.DRIPSTONE, new int[] {6}), 0.001F);
        assertEquals(20, GrowthSignals.runThreshold(GrowthSignals.Kind.KELP));
        assertEquals(12, GrowthSignals.runThreshold(GrowthSignals.Kind.BAMBOO));
        assertEquals(10, GrowthSignals.runThreshold(GrowthSignals.Kind.VINES));
        assertEquals(6, GrowthSignals.runThreshold(GrowthSignals.Kind.DRIPSTONE));
    }

    @Test
    void veinPocketScanMatchesDonorStackRules() {
        // Donor variant codes (lines 334-369): vein>=10, filler==stone(3), carries stone/deepslate.
        assertTrue(VeinPocketScan.vein(VeinPocketScan.CODE_DIORITE));
        assertFalse(VeinPocketScan.vein(VeinPocketScan.CODE_STONE));
        assertTrue(VeinPocketScan.filler(VeinPocketScan.CODE_STONE));
        assertFalse(VeinPocketScan.filler(VeinPocketScan.CODE_DEEPSLATE));
        assertTrue(VeinPocketScan.carries(VeinPocketScan.CODE_DEEPSLATE));
        assertFalse(VeinPocketScan.carries(VeinPocketScan.CODE_DIRT));

        // Synthetic dug pocket per donor isArea geometry: seed cell is filler
        // (stone 3) whose WEST and NORTH neighbors are the same-wall vein.
        // Group expands east/south to <=4 stone cells; corners must be vein.
        // Layout (x east, z south), seed (5,5) stone:
        //   vein(4,5) vein(5,4)   <- west/north of seed, same wall (diorite)
        //   vein(4,6) stone(5,6) stone(6,5) vein(6,6)+corners...
        // Simplest valid shape: seed (5,5) stone, group = {(5,5),(6,5),(5,6),(6,6)},
        // every non-group side/corner neighbor of the group is diorite vein.
        byte[] grid = new byte[VeinPocketScan.WIDTH * VeinPocketScan.WIDTH * VeinPocketScan.HEIGHT];
        java.util.Arrays.fill(grid, VeinPocketScan.CODE_STONE);
        int y0 = 10;
        int h = 6;
        for (int y = y0; y < y0 + h; y++) {
            for (int lx = 4; lx <= 7; lx++) {
                for (int lz = 4; lz <= 7; lz++) {
                    boolean groupCell = (lx >= 5 && lx <= 6 && lz >= 5 && lz <= 6);
                    put(grid, lx, y, lz, groupCell ? VeinPocketScan.CODE_STONE : VeinPocketScan.CODE_DIORITE);
                }
            }
        }
        VeinPocketScan scan = new VeinPocketScan();
        scan.load(grid);
        VeinPocketScan.Result hit = scan.scan(0, 0, 4, false);
        assertTrue(hit.hit(), "expected vein stack hit, got tallest=" + hit.tallest() + " unsure=" + hit.unsure());
        assertTrue(hit.tallest() >= 6);

        // Uniform stone world: no veins -> no hit.
        byte[] plain = new byte[grid.length];
        java.util.Arrays.fill(plain, VeinPocketScan.CODE_STONE);
        VeinPocketScan scan2 = new VeinPocketScan();
        scan2.load(plain);
        assertFalse(scan2.scan(0, 0, 4, false).hit());
    }

    private static void put(byte[] grid, int lx, int y, int lz, byte v) {
        int gy = y + 1;
        grid[(gy * VeinPocketScan.WIDTH + lz + 2) * VeinPocketScan.WIDTH + lx + 2] = v;
    }

    @Test
    void signalBookFreshKindsExpireOutsideWindow() {
        // AUDIT §3.1: cross-confirmation must be time-bounded. Kind A at t=0,
        // kind B at t=200s (window 120s): freshKinds must be 1, not 2.
        SignalBook book = new SignalBook(45.0F);
        long key = pack(7, 7);
        book.add(key, SignalBook.Kind.ZERO_LIGHT, 10.0F, 0L, "old");
        book.add(key, SignalBook.Kind.CONSTRUCTION, 6.0F, 200 * SECOND, "new");
        SignalBook.View view = book.view(key, 200 * SECOND);
        assertNotNull(view);
        assertEquals(1, view.freshKinds());
        // Lifetime counts still record both kinds for diagnostics.
        assertEquals(1, view.zeroLightHits());
        assertEquals(1, view.constructions());

        // Two kinds inside the window qualify.
        SignalBook book2 = new SignalBook(45.0F);
        book2.add(key, SignalBook.Kind.ZERO_LIGHT, 10.0F, 0L, "a");
        book2.add(key, SignalBook.Kind.CONSTRUCTION, 6.0F, 60 * SECOND, "b");
        assertEquals(2, book2.view(key, 60 * SECOND).freshKinds());

        // Repeated same-kind events stay 1 kind.
        SignalBook book3 = new SignalBook(45.0F);
        book3.add(key, SignalBook.Kind.ZERO_LIGHT, 5.0F, 0L, "a");
        book3.add(key, SignalBook.Kind.ZERO_LIGHT, 5.0F, SECOND, "b");
        assertEquals(1, book3.view(key, 2 * SECOND).freshKinds());

        // Zero-weight diagnostics never stamp freshness.
        SignalBook book4 = new SignalBook(45.0F);
        book4.add(key, SignalBook.Kind.FROZEN_ACTIVITY, 0.0F, 0L, "marker only");
        assertEquals(0, book4.view(key, SECOND).freshKinds());
    }

    @Test
    void storageCensusEvidenceScales() {
        assertEquals(0.0F, StorageEvidence.evidence(0, 0), 0.001F);
        assertEquals(3.0F, StorageEvidence.evidence(1, 0), 0.001F);
        assertEquals(6.0F, StorageEvidence.evidence(0, 1), 0.001F);
        assertEquals(12.0F, StorageEvidence.evidence(2, 1), 0.001F);
        assertEquals(24.0F, StorageEvidence.evidence(100, 100), 0.001F);
    }
}
