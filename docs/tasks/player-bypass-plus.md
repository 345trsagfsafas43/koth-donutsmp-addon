# Task spec — Player Bypass Plus

Package `dev.koth.addon.donutsmp.module`, class `PlayerBypassPlusModule extends ClientModule`,
name `"Player Bypass Plus"`, category `BASE_RAID`. Static `NAME` constant. Distinct from KOTH's
built-in Player Bypass — this is the Anubis simulation-ring design, re-implemented.

## Signals (own `SignalBook`, memory from setting)
- Zeroed sky (ChunkData/LightUpdate below Y=62 via `LightClassifier`): ZERO_LIGHT 10.0.
- Chunk re-send (ChunkData for already-loaded chunk, checked on client thread): CHUNK_RESEND 5.0.
- BlockUpdate (client thread, y>=0, not noise): natural tick → TICK_CHANGE 10.0; player edit → BLOCK_CHANGE 1.6.
- Frozen witness sweep every tick (PathAwareEntity, not shulker/vehicle/passenger/sleeping; 40 s still).

## Collection (every 5th TickEvent POST, overworld only — `LevelUtil.isOverworld`)
- sim = clamp(options simulation distance, 1, view-3-margin); view = options view distance; ringStart = sim+2+margin.
- Field: for each signal in outer ring with score>=0.5, spread over (2sim+1)^2 with `BypassMath.radialWeight`;
  raw map accumulates unweighted scores.
- Frozen chunks removed from field/raw; their 8 neighbours halved.
- Peaks: field >= `BypassMath.threshold(sensitivity)` and local max in sim square (ties: lower key wins).
- Alert: peaks not within `max(4, 2*sim)` of an existing find are remembered (per-dimension, LRU cap 256)
  and chat-reported with top-4 source chunks (coords, score, signal summary, latest detail).

## Render
Found (within view+sim+2) as bases, remaining peaks as suspects: `ChunkOverlay` + `ChunkAreas` tracers at y=63.

## Settings
Render, Tracers, Base Color (-2516480), Suspect Color (-5766), Sensitivity (5, 1..10),
Memory s (45, 5..120), Ring Margin (0, 0..4), Notifications.

## Acceptance
Build + EngineTest green; no collection in nether/end; per-dimension found sets survive dimension switches;
no Netty-thread world access.
