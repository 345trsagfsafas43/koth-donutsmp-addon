# Task spec — Prime Pulse Finder

Package `dev.koth.addon.donutsmp.module`, class `PrimePulseFinderModule extends ClientModule`,
name `"Prime Pulse Finder"`, category `BASE_RAID`. Static `NAME` constant.

## Mechanism (Gooba PrimeChunkFinder / "Direction Finder")
- `PacketReceiveNettyEvent`: on `LightUpdateS2CPacket`, extract chunk coords (Netty thread), `mc.execute` to record.
- Record timestamps per chunk key in a sliding window (`window-ms`, default 1000); count >= `updates-needed`
  (default 5) promotes candidate. Client-world change or `GameJoinS2CPacket` clears all state.
- `TickEvent`: candidates older than the settle window (== window-ms) are marked, unless player Y <= 30
  when `require-above-y` is on. Marking excludes a `(2r+1)^2` neighbourhood (r = `exclude-radius`, default 3),
  stores highlight (player position at mark time), caps highlights at 64, chat-notifies coords.
- `Render3DEvent`: `FoglessLines.forFrame(partialTick)` — 3x3-chunk plate box at y=63.05 and a 24-step
  quadratic-bezier arrow (lift = clamp(dist*0.22, 6, 60)) from stored player pos to chunk centre at y=64.
  Only draw within 50 chunks Chebyshev of the player.

## Settings
Render, Arrows, Require Above Y 30 (bools), Plate Color (0xFF2BFF1A),
Updates Needed (5, 1..20), Window ms (1000, 100..5000 step100), Exclude Radius (3, 0..8), Notifications.

## Acceptance
Build + tests green; no world access on Netty thread; duplicate marks inside the exclusion square impossible.
