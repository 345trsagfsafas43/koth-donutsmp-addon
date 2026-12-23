# Task spec — Player Bypass (stock port)

Package `dev.koth.addon.donutsmp.module`, class `PlayerBypassStockModule extends ClientModule`,
name `"Player Bypass (Stock)"`, category `BASE_RAID`. Static `NAME` constant.
Mechanism: KOTH's built-in `dev.koth.donut.finder.PlayerBypass` (PortModule) —
chunk-section snapshot photography + diff, `ShotStore.ticked(chunk)`. Verified by
javap on the KOTH jar: `PlayerBypass` fields `archive:ShotStore`, `inside/inFlight/
hitChunks`, `suspects`, `diskOps` journal queue; `ShotStore.put/drop/covered/
ticked/holds/wipe`; `JournalEntry(PUT|DELETE, key, shot)`.

## Port scope (v1)
- **Wrap, don't duplicate, where the host API allows**: KOTH's `PlayerBypass.get()`
  is a public singleton `PortModule`. The addon reads its enabled state and toggles
  it from the menu — integration, not reimplementation of its internals. Internal
  fields (archive, suspects) are package-private; not touchable via API. Documented
  non-goal: no reflection into privates.
- **Engine**: `engine/ChunkSnapshotBook` re-implements the ShotStore diff (pure Java,
  LRU-capped, snapshot per section via raw block ids folded with `fold`).
- **Own module logic**: on ChunkDataS2CPacket (client thread), snapshot the loaded
  `WorldChunk` sections below Y=62; a changed section feeding `SignalBook` kind
  `CHUNK_TICKED` (new) — this upgrades the resend signal: resend + actual content
  change is far stronger evidence than resend alone.
- Disk journal deferred: in-memory LRU only (explicit non-goal for v1; host module
  keeps its own journal untouched).

## Thread rules
- Netty: extract chunk coords only. `mc.execute`: world access, snapshotting, signals.
- Build section signatures on client thread from `chunk.getSectionArray()`;
  block ids via `Registries.BLOCK.getRawId(block)` (javap-verified).

## Settings
Render (true), Tracers (true), Min Changed Sections (1), Memory via SignalBook (45 s).
Sync toggle: "Mirror to stock Player Bypass" (false) — when on, toggling this module
also toggles `PlayerBypass.get()` via its public `toggle()`.

## Acceptance
Build + EngineTest green (snapshot diff changed-count, LRU cap, first-sight zero);
no host classes in jar (verifyAddon); session-disable on disconnect; chunk unload
drops its snapshot (`ChunkUnload` via tick world-diff or packet path if available).
