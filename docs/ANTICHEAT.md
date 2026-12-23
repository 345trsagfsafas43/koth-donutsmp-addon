# Anticheat fingerprint — Grim vs Astro vs custom (DonutSMP)

Status: **unidentified**. Candidates reported by users: GrimAC, Astro, or a
custom DonutSMP anticheat. Second-hand clue (unverified live): the Purxiy
donor branches on server brand containing `DonutFolia`
(`world/finder/ChunkScanner.java:42,339`) — confirm with the probe below.
Purxiy also ships a full Grim-targeted bypass stack (correction epsilons
0.001/0.01), but that proves only what Purxiy targets, not what DonutSMP runs.
Everything below is a passive black-box checklist — read-only observation of
packets the server already sends. Nothing here sends extra packets or changes
movement.

## Known gates (what "good output" means here)

| Gate | Command / evidence | Proves | Does not prove |
|---|---|---|---|
| Compile | `gradlew build` (JDK 25, release 21) | Yarn signatures real, code type-checks | Runtime behaviour |
| Unit tests | `EngineTest` (fake clock, replay fixture) | Scoring/decay/classifier math matches spec | Live anticheat interaction |
| verifyAddon | jar entry + metadata check | Modules ship, no host classes leaked | In-game rendering |
| DebugBridge screenshot | client + KOTH + addon, module toggled | Renders without crashing | Signal quality vs anticheat |
| Live capture | session log: brand, channels, kicks, corrections | Anticheat identity + threshold tuning | — |

## Passive fingerprints to collect (one session)

1. **Server brand** — `minecraft:brand` payload on join (`fabric`/`vanilla`/other).
2. **Custom payload channels** — channel names registered at join (ACs often
   add their own; GrimAC is comparatively quiet here).
3. **Disconnect/kick strings** — verbatim text often names the anticheat.
4. **Transaction cadence** — ping/transaction packet frequency and regularity
   (GrimAC is notably regular, every tick batch).
5. **Position corrections** — count + size of `PlayerPositionLookS2CPacket`
   setbacks per minute while moving normally; GrimAC setbacks frequent/small.
6. **Server-clamped distances** — `GameJoinS2CPacket.viewDistance/simulationDistance`
   and every `ChunkLoadDistanceS2CPacket` vs your client options. (Addon already
   reads these into Bypass Plus.)
7. **Chunk/light behaviour** — do `ChunkData` re-sends and zeroed sky sections
   still arrive outside the ring? (Confirms/kills quirks Q2–Q4 in CONTEXT.md.)

## Classification

- Kick text or channel names containing `grim` → GrimAC (likely fork).
- Kick text/channel names containing `astro`/`astral` → Astro.
- Regular transaction cadence + frequent small setbacks + silent brand → Grim-family fork.
- Everything server-flavoured, irregular timing, custom strings → custom anticheat;
  tune thresholds from capture (see CONTEXT.md provenance table), not donor defaults.

## Probe module (shipped)

`AnticheatProbeModule` (CLIENT category, `persistEnabled=false`): passive
logger recording fingerprints 1–7. Enable it before joining, play a normal
session (move around — corrections need movement), then disable it or
disconnect: the mixin session-disables it and the one-line summary prints to
chat/log, e.g.:

```
brand=DonutFolia view/sim=[view=12 sim=8] channels=[grim:transactions, ...]
pings=920 medianGap=50.0ms gapStd=1.2ms corrections=14
lastCorrection=rel=[] pos=(...) chunkData=... light=... disconnect=none
```

Classify from that line per the table above (channel/kick names first, then
cadence regularity — median *and* gap std — then correction frequency).
`lastCorrection` keeps the last teleport's relatives + target position
verbatim; setback *size* is distance-to-target at drain time, not measured
on the Netty thread, so treat a single sample as approximate. Output decides
which donor assumptions die, then thresholds tune from a known-base vs
empty-route capture (`docs/CONTEXT.md`).
