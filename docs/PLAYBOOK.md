# Playbook — skidding, base hunting, and the "Java on par with Claude" workflow

## 1. What this addon is

Four KOTH `ClientModule`s (registered into KOTH's catalog at runtime; the
probe is CLIENT-category), built from
donor-client mechanisms ported onto KOTH's event/render APIs:

1. **Donut Base Hunter** — signal fusion for DonutSMP base hunting.
2. **Prime Pulse Finder** — light-update pulse counting with direction arrow.
3. **Player Bypass Plus** — a new simulation-ring hidden-player detector,
   separate from KOTH's built-in Player Bypass (`dev.koth.donut.finder.PlayerBypass`,
   which diffs chunk snapshots). This one never looks at blocks you can see; it
   infers a simulated player from server-side activity in the ring outside your
   own simulation distance.
4. **Anticheat Probe** — passive fingerprint logger (brand, channels, ping
   cadence, corrections, server distances; see `docs/ANTICHEAT.md`).

## 2. Skidding strategy (legal/ethical frame + mechanics)

Donor sources live read-only under `C:\Users\Daniel\Downloads\` (full registry
in `docs/REFERENCES.md`: Anubis, GoobaClient V3, Purxiy). Nothing is copied
verbatim into the jar: each mechanism is re-implemented against KOTH's APIs,
in this repo's packages, with provenance noted per file. The older donor
inventory is `koth-donor-clients\SKID-PLAN.md`.

| Mechanism | Donor | KOTH landing spot |
|---|---|---|
| Simulation-ring signal book (decaying chunk scores, kinds, recent evidence) | Anubis `util/playerbypass2/SimulationSignals.java` (Mojang mappings) | `engine/SignalBook.java` — pure Java, same `exp(-elapsed/memory)` decay |
| Radial field + peak picking + frozen masking | Anubis `PlayerBypassModule.collect/isPeak/alert` | `PlayerBypassPlusModule.collect/isPeak/alert`, `engine/BypassMath.java` |
| Zeroed sky-light section classification | Anubis `LightDataClassifier` + `ChunkLightSnapshot` (ceiling Y=62) | `engine/LightClassifier.java` over Yarn `LightData` |
| Tick vs player block-change separation | Anubis `SimulationSignals.ticked/ignored` | `engine/BlockChangeFilter.java` (tags: `LEAVES`, `SAPLINGS`, `CROPS`, `LOGS`) |
| Frozen-mob witness (40 s still ⇒ chunk not simulated) | Anubis `tick()` frozen sweep | `engine/FrozenWitness.java` + module tick sweeps |
| Light-pulse direction finder (5 updates ⇒ mark, 3-chunk exclusion) | Gooba `PrimeChunkFinder.java` ("Direction Finder") | `PrimePulseFinderModule` — pulse counting + FoglessLines plate/arrow instead of Gooba's vertex renderer |
| Chunk re-send detection | New (no donor): `ChunkData` arriving for an already-loaded chunk | `onChunkData` in both signal modules |
| Tunnel digging (Gooba `TunnelBaseFinder`, 1111 lines) | — | **Not ported.** It is an automated digger (input/key simulation, shop buying, webhook). Out of scope for a visual addon; steal only its *detect* idea (storage/spawner scan) later if wanted. |
| Host rendering | KOTH `ChunkOverlay`, `ChunkAreas`, `FoglessLines`, `ModuleChat` | Reused as-is; no renderer is vendored. |

Mapping translation rule: Anubis uses Mojang mappings, everything else Yarn.
Class + method names were verified with `javap` against the 1.21.11 Yarn jar
in the Loom cache (e.g. `ClientboundLevelChunkWithLightPacket` →
`ChunkDataS2CPacket`, `blocksForRendering` → `world.getEntities()`,
`getEffectiveRenderDistance` → `options.getViewDistance().getValue()`),
never guessed.

Event rules learned the hard way (verified in KOTH source):
- `PacketReceiveNettyEvent` fires on the **Netty thread** (`MixinFxPackets`
  at `channelRead0` HEAD). Extract primitives there, then `mc.execute(...)`;
  never touch world state on Netty.
- `PacketAppliedEvent` has no dispatch sites in KOTH — do not subscribe to it.
- `BlockUpdateEvent` fires from `ClientWorld.updateListeners` (client thread) — safe.
- Addon modules are `ClientModule`s; `@EventHandler` methods are registered by
  `ClientModule.setEnabled`, independent of `on(...)` listeners.
- Registration must happen in a mixin on `KothFxVisuals.modules()` RETURN,
  because KOTH builds its catalog before client entrypoints finish.

## 3. How base hunting gets better

KOTH's stock finders each use one signal. This addon fuses weak signals that
are each cheap and noisy alone:

- **Zeroed sky light** — a present-but-zero 2048-byte sky nibble section below
  Y=62 is the server telling you "lighting changed here underground": a base.
  Weight 10, the strongest single signal.
- **Chunk re-send** — server evicted and re-pushed a loaded chunk ⇒ it was
  simulated while out of your view. Weight 5.
- **Tick change** — crops growing, grass spreading, fluids flowing in a chunk
  you cannot be ticking ⇒ somebody's simulation radius covers it. Natural
  changes are separated from player edits by `BlockChangeFilter`
  (tick weight 10 in Bypass Plus as a *strong* kind, 2.0 in Base Hunter).
- **Frozen witness** — a mob that has not moved in 40 s proves its chunk is
  *not* being simulated right now, so activity centred there is demoted, and in
  Bypass Plus the radial field masks it and halves its neighbours.
- **Passed chunks** — chunks inside your own simulation ring are deleted from
  the book: you simulate them yourself, so their ticks explain nothing.
- **Pulse counting** (Prime Pulse Finder) — repeated light updates per chunk
  are the relog-flying "direction finder" signal, rendered with an arrow so you
  can fly the bearing instead of wandering.

Scores decay (`exp(-t/45s)`), so old evidence fades while you fly. Bases render
green, suspects cyan, both with area tracers; chat lines print
`score + [zero-sky x1, light x2, ...]` so you can see *why* a chunk lit up.

## 4. Player Bypass Plus (the new bypass)

Distinct from KOTH's built-in Player Bypass (chunk-section snapshot diffing +
disk journal). Bypass Plus is the Anubis design:

1. Signals only count in the **outer ring**: Chebyshev distance from your chunk
   between `ringStart = simulation + 2 + margin` and your view distance.
2. Every 5 ticks, `collect()` spreads each signal over a `(2·sim+1)²` square
   with radial falloff `1 - 0.3·dist/span` (raw score must also pass the
   sensitivity threshold `8·2^((5-s)/2.5)`).
3. Frozen chunks are removed from the field; their 8 neighbours are halved.
4. Local maxima (`isPeak`) at least `max(4, 2·sim)` chunks from any previous
   find are reported with their top source chunks and signal kinds, and kept
   (max 256 per dimension, LRU) as rendered bases.

## 5. The workflow: "Java on par with Claude"

The point is not vibes; it is gates. LLMs write plausible Minecraft code that
does not compile. So spend tokens where compile rate actually comes from:

1. **Retrieve real source first.** Read the donor mechanism and the host API
   (`ClientModule`, events, `ChunkOverlay`, …) before writing a line. Verify
   every Yarn name with `javap` on the exact jar. Most compile errors are
   mapping hallucinations; this kills them at the source.
2. **Short, fixed specs.** One module = one file in `docs/tasks/`: inputs,
   events, thread rules, settings, acceptance criteria. Modules are generated
   from specs, not free-styled. (See `docs/tasks/*.md`.)
3. **Best-of-N fresh-context candidates.** For a new module, draft N candidates
   in fresh contexts from the same spec, then pick by gate results — compile
   first, then unit tests, then DebugBridge screenshot. The model does not
   grade its own homework; the compiler does.
4. **Compiler gate.** `gradlew build` + `verifyAddon` must be green before any
   claim of "done". `options.release = 21`, JDK 25 runs Gradle.
5. **DebugBridge gate.** For render changes, launch the client with KOTH +
   this addon, toggle the module, screenshot. A render bug that compiles is
   still a bug; the screenshot is the evidence.
6. **Replay fixtures.** Record packet/block events as text fixtures
   (`src/test/resources/fixtures/replay.txt`), replay them through the pure
   engine in JUnit with a fake clock. Threshold tunes must keep fixtures
   passing — changes are regressions until proven otherwise.
7. **Measure first-try compile rate.** Track per-module: did candidate #k
   compile first try? If a class of error repeats (e.g. Mojang→Yarn names),
   fix the spec/context, not the output. The spec sheet-fed context is the
   product; the code is a by-product.
8. **Thresholds live in config with provenance** (`docs/CONTEXT.md`), so a
   human can tune against a live server without recompiling the reasoning.

Template prompt shape per candidate:

```
Spec: docs/tasks/<module>.md  (read it fully first)
Host APIs verified in: <file list>  (signatures in the spec; javap anything else)
Thread rules: Netty event => mc.execute before world access; BlockUpdate/Tick are client-thread.
Output: one file, package dev.koth.addon.donutsmp.module, ClientModule subclass.
Gate: gradlew build green + EngineTest green. No new dependencies.
```

## 6. Extending

- New signal kind: add to `SignalBook.Kind`, weight it at the call site,
  add a fixture row, update `docs/CONTEXT.md` provenance.
- New module: copy a `docs/tasks/` spec, run best-of-N, gate on build + tests
  + screenshot, register in `KothFxVisualsMixin` and in `verifyAddon`'s
  expected entries (build.gradle).
- Tunnel/storage scanning (Gooba `TunnelBaseFinder.scan`, Anubis media finder):
  next donor candidate; port the *detection* half onto `ChunkScanner`-style
  consumers, skip the automated digging/shop/webhook half.
