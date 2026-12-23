# Task spec — Sus Chunk Scanner (port)

Package `dev.koth.addon.donutsmp.module`, class `SusChunkPortModule extends ClientModule`,
name `"Sus Chunk Scanner"`, category `BASE_RAID`. Static `NAME` constant.
Host mechanism: `dev.koth.donut.module.SusChunkFinderModule` ("Finds long-loaded
chunks — bases — via amethyst light & growth", ModuleCategory DONUTSMP, bridged by
`DonutModules$Bridge`) + `dev.koth.donut.SuspiciousChunkScanner` +
`dev.koth.donut.finder.GeodeFinder` + `WorldSignalType`. Verified by javap this
session: settings surface (Sensitivity 3..10 dflt scaling, Amethyst/Kelp/Bamboo/
Berries/Vines/Dripstone/Beehives toggles, Scan Speed 2..24 dflt 10 chunks/tick,
Render Y, Fill Opacity, Smart Mode + Merge Radius + Centroid Marker, Show on Radar,
Notifications Toast/Chat/Off, sound, Flag Style Beam/Classic, colors);
`WorldSignalType` evidence: AMETHYST w=6.0 min16, KELP/BAMBOO/BERRIES/VINES/DRIPSTONE
w=2.0 min6, BEEHIVE w=16.0 min6 (javap <clinit>).

## Port scope (v1)
- Wrap-vs-reimplement: host scanner internals are opaque (SuspiciousChunkScanner
  fields package-visible but its tick path is internal). Re-implement the detection
  half in our engine; render via KOTH fx `ChunkOverlay` (Classic flat squares).
  Beam style + radar pulse deferred (explicit non-goals v1).
- Engine `GrowthSignals`: stock weight/count table above, pure Java, tested.
- Module: budgeted chunk scan (Scan Speed setting) over loaded chunks within view:
  count grown qualifying blocks per kind below ceiling:
  - AMETHYST: budding amethyst / amethyst cluster (index>=3) / amethyst block count.
  - KELP: kelp/kyp plant column height >= 20 (fully grown) — count blocks in tall columns.
  - BAMBOO: bamboo at max height columns.
  - BERRIES: sweet berry bush AGE=3.
  - VINES: vine/weeing/twisting length >= 10 from top.
  - DRIPSTONE: pointed dripstone length >= 6.
  - BEEHIVE: beehive/bee nest with honey level full (blocks are the witness).
- Evidence feeds `SignalBook` kind `CHUNK_TICKED`? No — new kind set lives in
  GrowthSignals; module sums stock evidence, adds to SignalBook as TICK_CHANGE
  is wrong too: add `GROWTH` kind (cleaner attribution in chat summaries).
- Smart Mode v1: merge flags within Merge Radius chunks into one zone print;
  centroid = weighted centre printed in chat (render marker deferred).

## Thread rules
Netty: nothing (no packet subscription needed v1; host's packet path is internal).
All scanning on client thread in TickEvent POST, budgeted per tick.

## Settings (mirror stock names/defaults)
Sensitivity (stock curve inverted: higher = stricter), per-kind toggles (all on),
Scan Speed 10, Render Y (overlay fixed 63 — setting kept for parity, render deferred),
Smart Mode on, Merge Radius 3, Notifications via ModuleChat.

## Acceptance
Build + EngineTest green (GrowthSignals table + evidence math); no host classes in
jar; scan budget respected (no full-world scan in one tick); session-disable clears.
