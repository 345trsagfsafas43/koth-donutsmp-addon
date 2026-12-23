# Task spec — Catalog DonutSMP 24 ports

User-pinned roster (KOTH catalog.json category DonutSMP, 24 entries). Engine
classes live in `dev.koth.engine.categories.donutsmp.*` (25 classes; catalog names
map 1:1 except Auto Sell Chest/AutoSell share one class family, Relog Method ->
Relog, TraderFinder -> WanderingTraderFinder).

## Detection ports (mechanism re-implemented, SignalBook-fused)
Settings/defaults verified by javap (explore report, this session); port settings
mirror stock names/defaults, mechanism re-implemented.
- Bloodhound (Sensitivity 6, Find Underground, Show Pins/Tracers, Status Card,
  Alerts Chat+Sound, Hunt Off/RTP/Elytra) — Packet/Block/EntitySensor + SiteBook
  site ranking. Port scanner half; Hunt modes watch-only (never RTP/fly).
- ChunkFinder (Sensitivity 5, Scan Radius 8, Player Bases/Trial/Spawners/Storage/
  Farms/Redstone toggles, Tracers/Beam/Labels/Notifications, Sound Ping) — async
  evidence scan + BaseCluster. Port: budgeted classify-and-fuse, done.
- ChunkFinderV2 (Amethyst/Player Chunks on; Farms&Redstone/Deepslate variants off;
  Sensitivity 5, Render Height 64) — geode + player-activity + farm scoring. Done.
- DeepPlayerFinder (Scan Radius 16, Toast, Sound Ping, Opacity 200,
  Render Distance 8, Waypoint Line) — hasZeroedLightBelowSurface chunk flags.
  Port: light-census flags + count, NOT mob census (corrected below).
- Sus Chunk Finder (Sensitivity 3, growth toggles, Render Y 100, Opacity 90)
  + SusChunkFinderV2 (same family, zones) — over-grown evidence, measureRunLength.
- Terrain Scanner (Advanced Scanner off, Seed "", Sensitivity 2, Spread Radius 1,
  Chunk Color) — basic pattern flags; Advanced = seed vs live terrain compare.
  Port: basic pattern + visible set; seed-compare deferred (no seed knowledge).
- RegionMap (Placement Auto, Size 60, Opacity 90, Cell Numbers, Legend) — pure
  HUD region-id grid (EU-C/EU-W/NA-E/NA-W/Asia/Oce). Port: chat digest; 2D deferred.
- Activity Radar (Method Classic, Sim Distance 5, Sensitivity 6,
  Kelp/Cave Vines/Vines/Bamboo/Cocoa/Bee Nests on, Detect Mined Clusters off) —
  applied-packet growth-evidence propagation within radius. Port: growth-propagation
  radar, not raw packet counting (corrected below).
- SeedAnalyzer (Copy To Clipboard, Show Hex) — one-shot: reads world/biome seed via
  AccessorBiomeAccess.getSeed(), prints local chat, self-disables. READ-ONLY.
  Port: one-shot local print of accessible seed (accessor may need mixin; chat-print
  half ports with a settings-only module if accessor unavailable).
- Netherite Finder (View Block+Box, Exposed Only, Section Limit 8) — debris boxes
  16^3, exposed-to-air/lava filter. Port: debris census (exposed filter deferred).
- TraderFinder (Alerts, Sound Ping, Alert Cooldown 60, Heat Detection on,
  Heat Radius 12, Llama Radius 20) — trader+llama heat. Ported v1 (trader half;
  llama linking deferred).
- Staff List (DonutSMP Only off, Show Count on) — role-regex badge match
  `(?i)(?<![a-z0-9_])(owner|founder|admin|administrator|mod|moderator|helper|
  staff|support|developer|dev)(?![a-z0-9_])` + hard-coded names. Port: regex match
  on player-list entry names (corrected below; no token-substring heuristic).
- AntiVanish — DONE (VanishTracker). Note: stock AntiVanish also sends
  RequestCommandCompletions probes — bench rule forbids; port stays sensor-only.
- FakePay (Message "&fYou paid {player} &a$ &f{amount}", Play Sound, Show Over
  Hotbar, Delay 2, Block Self Pay) — LOCAL intercept of outgoing pay commands,
  nothing sent. Port: intercept-and-display helper (chat-command hook needs host
  event check; format helpers port now).
- FakeStats (Money "1m", line indices per stat, Sidebar, Balance Command,
  Deduct On Pay) — sidebar scoreboard rewrites + /bal intercept. Port: scoreboard
  line rewrite needs the sidebar render path; engine format helpers port now.

## Automation-class ports (WATCH-ONLY by bench rule)
VERIFIED AUTOMATION in host (explore javap): AutoMine (yaw/pitch lock + forward +
break packets), AutoSell/AutoSellChest (/sell menu + slot clicks + chest interact),
BoneDropper (spawner right-click + GUI paging clicks / /order), GamblingRigger
(container stack moves), SilentHome (/sethome+/rtp+/home + slot clicks),
SpecialItemBuyer (/ah searches + listing clicks), Relog (disconnect/reconnect),
Bloodhound Hunt=RTP/Elytra (commands/flight), AntiVanish probe packet.
Bench rule: read-only modules only. Ports implement state detection + chat
reporting only — no commands sent, no clicks, no input, no reconnect:
- AutoMine Watch, AutoSell Watch, Auto Sell Chest Watch, BoneDropper Watch,
  GamblingRigger Watch, SilentHome Watch, Relog Method Watch,
  SpecialItemBuyer Watch, FakePay Watch (display-format only), FakeStats Watch.
FakePay/FakeStats are READ-ONLY in stock (client-side display) — full ports
allowed once the intercept/render hooks are verified; watch-only until then.

Each port: spec'd here, engine where extractable, module on EnginePortSupport or
its own tick/packet path, registered in mixin + verifyAddon. Host classes never
vendored. No packet sending, no input simulation, no live-server automation.
