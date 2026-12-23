# DonutSMP Context â€” server quirks & threshold provenance

Everything below is a hypothesis to re-verify against a live DonutSMP session
before trusting a threshold. Numbers are config, not constants: change them in
the module settings and log what changed.

## Server quirks sheet

| # | Quirk | Why it matters | Confidence |
|---|---|---|---|
| Q1 | Chunks outside your simulation distance are not ticked for you, but a base's redstone/hoppers still tick server-side. Random-tick block changes (crops, grass spread, fluid flow) therefore leak simulation activity into `BlockUpdate`/section packets. | Basis of the tick-change signal. | High â€” vanilla server behaviour. |
| Q2 | When a chunk is evicted server-side and later needed again, DonutSMP re-sends a full `ChunkData`. A `ChunkData` for a chunk your client already has loaded means eviction + re-push happened under you. | Basis of the chunk re-send signal. | Medium â€” verify `isChunkLoaded` timing against live traffic. |
| Q3 | Underground bases suppress sky light in sections below Yâ‰ˆ62; the server sends those sections as present-but-zeroed nibble arrays instead of empty-mask skips. | Basis of the zeroed-sky signal (`LightClassifier`, ceiling Y=62). | Medium â€” Anubis ships this; re-verify section indices on 1.21.11. |
| Q4 | Repeated `LightUpdate` bursts for one chunk correlate with lighting-affecting activity (torches, lava, redstone lamps) being simulated on the server. | Basis of Prime Pulse Finder. | Medium â€” Gooba ships 5-updates/1s; both numbers are settings. |
| Q5 | Mobs freeze when their chunk stops being simulated; a path-aware mob that has not moved in 40s is inside a chunk nobody is simulating right now. | Frozen witnesses mask/halve field contributions instead of being treated as bases. | High â€” vanilla ticking regions. |
| Q6 | Nether/end have different simulation behaviour; Anubis skips collection there. Player Bypass Plus collects only in the overworld. | Prevents nonsense suspects in other dimensions. | High (donor behaviour). |

## Threshold provenance

| Setting | Default | Source | Tune direction |
|---|---|---|---|
| Memory (SignalBook decay) | 45 s | Anubis `SimulationSignals.configure(..., memorySeconds=45)` â†’ `exp(-elapsed/memory)` | Longer memory = older evidence still counts; more false suspects when flying fast. |
| Bypass sensitivity threshold | `8 * 2^((5 - sensitivity)/2.5)` | Anubis PlayerBypassModule curve, sensitivity 5 â†’ 8.0 | Raise sensitivity to lower the bar and report more, weaker suspects. |
| Signal floor in field | 0.5 | Anubis `collect()` ignores chunk scores `< 0.5` | Lower = noisier field. |
| Peak spacing | `max(4, 2 * sim)` chunks | Anubis `alert()` | Prevents reporting the same hidden player 10 times. |
| Max found per dimension | 256 | Anubis `remember()` cap | Raise only if you actually track more. |
| Zero-light ceiling | top Y < 62 | Anubis `ChunkLightSnapshot.BASE_DETECT_CEILING_Y` | Lower it if surface structures false-positive. |
| Frozen after | 40 s still | Anubis `FROZEN_AFTER = 40s` | Shorter = more chunks masked. |
| Pulse updates / window | 5 updates / 1000 ms | Gooba PrimeChunkFinder (`UPDATES_NEEDED = 5`, 1000 ms settle) | More updates or a shorter window = fewer, stronger pulses. |
| Pulse exclude radius | 3 chunks | Gooba clears a 7x7 neighbourhood after a mark | Bigger = fewer duplicate marks near one base. |
| Base Hunter min score | 8.0 (suspect â‰¥ 4.0) | New; roughly one zero-light hit (10) or a resend + tick combo | Raise for fewer base renders while relog-flying. |

## Recording a live replay

1. Enable the modules, fly a known route past a known base and a known empty area.
2. Note chunk coords + which signal fired first (module chat prints the summary).
3. Add rows to `src/test/resources/fixtures/replay.txt` (format documented in the file)
   and assert the expected peak in `EngineTest`. A threshold change that breaks the
   fixture is a regression, not a tune.

## Anticheat robustness (added after first build)

Donor mechanisms predate the current server anticheat. Unknowns until a live capture says otherwise:

- Which signals the anticheat filters, delays, batches or spoofs is **unverified**. Treat Q2/Q3/Q4 as hypotheses.
- Mitigations shipped: (1) server view/sim distances read from `GameJoin` + `ChunkLoadDistance` packets instead of client options; (2) `MOB_MOVE` signal from local entity state (moving mob in the outer ring = server is simulating that chunk) — this survives light/resend packet filtering; (3) Base Hunter `Min Signal Kinds` cross-confirmation so one spoofed/filtered signal kind cannot alone render a base.
- Still read-only: none of these modules send packets. Their anticheat surface is the KOTH jar loading inside the client, not addon traffic.

Next evidence needed: name of the anticheat + one live session capture (which chunk lit up, which signal fired) so Q2-Q4 can be confirmed or killed.

## Purxiy reference findings (2026-12-22)

| # | Finding | Effect on this addon |
|---|---|---|
| Q7 | Purxiy's bypass scans raw packets for construction blocks below a ceiling, vetoing uniform-deepslate sections. Its sky signal is labelled a legacy encoding anomaly, not proof of a base. | **Implemented**: `ConstructionScan` (veto-aware, min 8 blocks/section, weight 6 Hunter / 8 BypassPlus); zero-sky weights cut 10→5 (Hunter) / 10→3 (BypassPlus). |
| Q8 | Purxiy's SectionLightMap has a UNIFORM state (all nibbles equal, non-zero/full) that our LightClassifier lacks. | **Implemented**: `LightClassifier.Payload.UNIFORM` + `hasUniformSky` + `masksConsistent` gate; `UNIFORM_LIGHT` kind, weight 1.5 Hunter / 1.0 BypassPlus. |
| Q9 | Purxiy is Grim-targeted (entity flight, fast mine, 40-tick correction pause). | Transferable only as correction-pause/suppression ideas; our modules are read-only. Probe decides if Grim actually runs here. |
