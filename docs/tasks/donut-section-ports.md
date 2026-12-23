# Task spec — Donut section ports (batch)

Goal: every named module in KOTH's DonutSMP section, ported into this addon and
upgraded. Host classes are `modCompileOnly` (compile-time API only; verifyAddon
forbids host classes in the jar). Two families need different treatment:

- `dev.koth.donut.module.*` (ModuleManager.INSTANCE public finals): SusChunkFinder,
  BlockESP, DeepscanChunkFinder, AntiEspEsp. Their public fields (settings objects,
  scanners) are the integration seam — wrap via public API, no reflection into
  privates.
- `dev.koth.donut.finder.*` (PortModule singletons): PlayerBypass (DONE v1),
  AmethystBypass, AntiEspBypass, MeiMei.
- fx render family already has our equivalents (PrimePulseFinder ≈ fx PrimeChunkFinder;
  SusChunkPort ≈ fx SusChunkFinder v1). fx wrappers deferred until core set lands.

## Mechanism per module (javap-verified this session)
1. **Sus Chunk Scanner** — DONE (`SusChunkPortModule`, GrowthSignals).
2. **Player Bypass (Stock)** — DONE (`PlayerBypassStockModule`, ChunkSnapshotBook).
3. **Amethyst Bypass** — AmethystScanner: geode-center find, enqueueFullScan/chunk
   budget, unload; GeodeFinder.isBud/isGeode/scatter. Port: budgeted geode scan
   feeding SignalBook GROWTH upgrade (cluster center = strong witness).
4. **AntiEsp Bypass** — palette anti-ESP: Shulkers/EnderChests/etc. rendered
   through the server's palette masking. Port: block-entity palette scan feeding
   CONSTRUCTION kind (storage through walls = base evidence).
5. **Anti ESP ESP** — AntiEspScanner.flagged() chunks "the server sent without its
   anti-ESP". Port: wrapper module mirroring host toggle + our own flagged-chunk
   fusion (light-section cache diff) — detection half re-implemented.
6. **Deepscan Chunk Finder** — DeepscanWorker (executor + route tracker +
   ChunkLightCandidateScanner). Port: budgeted deep section scan (construction +
   growth + snapshot in one pass) feeding fused SignalBook.
7. **Block ESP** — BlockEntityScanner.scanSection with target list, range extra,
   max Y. Port: budgeted block-entity/storage scan, CONSTRUCTION kind, render
   via ChunkOverlay.
8. **MeiMei** — packet-driven marks (MeiMei.packet) + drawPictures (image marks).
   Port: packet-light-mark detection half (light-update burst marks like
   PrimePulse but per-block-position), render deferred (needs host picture assets).

## Upgrade rule (all ports)
Every port feeds the shared SignalBook fusion (construction/uniform/frozen/
snapshot/growth kinds) instead of standing alone — that is the upgrade over stock.

## Acceptance
Build + EngineTest green per batch; host classes absent from jar; each module
spec'd in docs/tasks/ before code; session-disable on disconnect.
