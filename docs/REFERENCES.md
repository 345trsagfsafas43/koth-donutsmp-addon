# References — donor sources

Read-only donor registry. Mechanisms are re-implemented against KOTH APIs in
this repo's packages with provenance per file; donor code is never vendored
into the jar. Verify every Yarn name with `javap` before porting (see PLAYBOOK §2).

| Donor | Local path | Target | Size | Role in this addon |
|---|---|---|---|---|
| Anubis 1.0 | `C:\Users\Daniel\Downloads\koth-donor-clients\anubis-1.0-src\` | MC 1.21.11, **Mojang** mappings | ~740 files | Primary: simulation-ring signals, light classifier, frozen witnesses → Bypass Plus / Base Hunter |
| GoobaClient V3 | `C:\Users\Daniel\Downloads\koth-donor-clients\goobaclient-v3-src\` | MC 1.21.11, Yarn | ~654 files | Prime pulse ("Direction Finder") → Prime Pulse Finder; tunnel digger reviewed, not ported |
| **Purxiy (SourcedByLorex)** | `C:\Users\Daniel\Downloads\Purxiy-SourcedByLorex\Purxiy-SourcedByLorex\` | MC 1.21.11, Yarn `1.21.11+build.6:v2`, Loom `1.14.10`, loader `0.18.4`, Java 21 | **1,479 `.java`** | Reference donor (added 2026-12-22): Grim bypass machinery, construction-block bypass scan, geode-growth sus finder, AntiVanish, auto base automation |

## Purxiy inventory (verified by inspection, not assumed)

### Anticheat machinery — Grim-targeted, conditional
- `module/impl/movement/GrimBypasses.java` (157 lines) — settings surface:
  entity flight (boats/shulkers/happy ghasts), elytra hop, permitted flight,
  fast-mine/multi-break, and **correction pause** (default 40 ticks: pause
  movement after an actual server position correction).
- `movement/grim/MovementBypass.java` (366) + `MiningBypass.java` (392) —
  the mechanisms. Flight only activates near a collidable entity or when the
  server already allows flight; mining early-completion is flagged by the
  donor itself as "Grim may reject it".
- `packages/client/grim/GrimController.java` (331) — correction detection:
  position epsilon `0.001`, rotation epsilon `0.01`; counts
  position/rotation corrections. **This is Purxiy tuned for GrimAC-class
  servers. It does not prove DonutSMP runs Grim** — run the Anticheat Probe
  (`docs/ANTICHEAT.md`) before assuming.
- KOTH-addon relevance: our modules are read-only (no input/packet sending),
  so the exposure model differs. The transferable lesson is the
  correction-pause idea: if a future module ever moves the player, pause on
  `PlayerPositionLook` corrections instead of fighting the setback.

### DonutSMP-specific evidence
- `world/finder/ChunkScanner.java:42,339` — `DONUT_BRAND = "DonutFolia"`;
  `onDonut()` checks `networkHandler.getBrand().contains("DonutFolia")` and
  the scan behaves differently on DonutSMP (light-occlusion analysis
  `hidesBehindBlocks`, `LightAnalyzer`). First hard data point for the brand
  fingerprint: the server brand payload contains `DonutFolia`.
  Our Anticheat Probe records the same field — confirm live.

### Player bypass (construction scan) — different mechanism from ours
- `player/bypass/BypassTracker.java` (467) + `SectionLightMap.java` (73) +
  `module/impl/player/BypassModule.java` (40).
- Reads **raw packets** (`ChunkDataS2CPacket` sections decoded directly,
  `BlockEntityUpdate`, delta updates), not the loaded world: counts
  construction blocks below a ceiling (default Y<0, range 16 chunks),
  vetoes uniform-deepslate sections (4096 deepslate = natural),
  tracks block entities. Max 2048 chunks / 64 marks per chunk.
- Sky signal: `SectionLightMap` classifies sections as
  `UNKNOWN/EMPTY/ZERO_PAYLOAD/FULL/UNIFORM/VARIED` with mask-consistency
  validation, and labels zero-payload **"Peace Debug's exact zero skylight
  payload; an encoding anomaly, not proof of a base"** (legacy toggle).
  **Downgrades our Q3 confidence**: zero-sky alone is a weak/legacy signal.
  Our `LightClassifier` lacks Purxiy's `UNIFORM` state (all nibbles equal,
  non-zero/non-255) — candidate upgrade.
- Portable candidates (in priority order):
  1. `UNIFORM` payload state in `LightClassifier` (small, testable).
  2. Construction-block packet scan as a new `SignalBook.Kind`
     (needs a `ClientBridge.blockCategoriesConstruction` equivalent — a
     local block-id set; design decision, see CONTEXT.md Q7).

### Sus chunk / base finding
- `world/finder/SusChunkFinder.java` (976) + `ChunkScanner` (387) +
  `LightAnalyzer` (284) + `GrowthCounter/GrowthMap/GeodeReader` — geode-growth
  method (crystals/plants only fully grow where a player stayed), methods
  `Classic` / `Light scan` / `Smart`, strong matches when independent signs
  agree (same cross-confirmation idea as Base Hunter's Min Kinds).
- `module/impl/world/AutoBaseFinder.java` + `world/basefinder/` (~90 files;
  `FinderRoutine` alone is 3,258 lines) — automated RTP → dig/fly → base check
  → photo/price handling. **Not portable wholesale** (input automation, shop
  buying, Discord posting, voice). Detection-only candidates for later specs:
  `BaseCheck`, `SiteModel`, `SpawnerWatch`, `Eyes`, `CaveMap`.
- `world/chunkfinder/` (Find, Survey, TunnelFinder, PortalLinkStore,
  WitherTriangulator) — chunk-diff survey + triangulation; reference only.

### AntiVanish / staff
- `utility/antivanish/VanishTracker.java` (246) — player-list game-mode diff:
  spectator transitions alert (settle 3 s on join-, batch 450 ms/max 1200 ms,
  repeat-alert 20 s). Clean mechanism, portable onto KOTH via Fabric tick +
  network-handler player list. Candidate spec: `docs/tasks/antivanish.md`.
- `utility/staff/StaffWatcher.java`, `StaffRanks.java`, `hud/StaffList.java`.

## Rules for this donor

- Reference only until a mechanism is specced in `docs/tasks/` and gated
  (compile + tests + screenshot) like everything else.
- Re-implement; do not copy donor code into this repo. ("SourcedByLorex"
  dumps circulate leaked/paid sources — treat provenance as untrusted,
  mechanisms as ideas.)
- Mappings: Purxiy is Yarn like us, but build.6 vs our build.4 — still
  `javap`-verify names before porting.
