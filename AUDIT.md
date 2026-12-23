# Repository-Wide Engineering Audit

**Repository:** [345trsagfsafas43/koth-donutsmp-addon](https://github.com/345trsagfsafas43/koth-donutsmp-addon)  
**Audit date:** 2026-12-22  
**Audited ref:** `main` tree `31789faa3860980650b3d16480db3a81adc601a4`  
**Scope:** Static source/configuration/documentation review of the repository tree.  
**Execution status:** No local checkout or game runtime was available in this review. Gradle build, unit tests, live packet capture, and in-game rendering were therefore **not executed**.

> This document is a prioritized engineering review, not a claim that every item is a confirmed defect. Each item is marked as a confirmed code/design issue, a likely issue, or a validation task. Do not blindly change detection thresholds without replay fixtures and live evidence.

---

## 1. Executive summary

The project has a useful foundation: a small Fabric client addon, a clear separation between signal-processing helpers and client modules, explicit Netty-to-client-thread marshalling in packet handlers, a small JUnit suite, and documentation that records assumptions and donor provenance.

The biggest risks are not basic Java style. They are **signal correctness, long-session state management, runtime integration, and lack of end-to-end verification**.

### Highest-priority findings

| Priority | Area | Finding | Status |
|---|---|---|---|
| P0 | Detection correctness | Base Hunter's `Min Signal Kinds` uses lifetime counters, not time-bounded evidence. Old signal types can continue satisfying cross-confirmation after their score has decayed. | Confirmed from code |
| P1 | Memory/state | Prime Pulse Finder retains per-chunk hit queues and exclusion entries until world reset; old hit-map keys are not globally expired. | Confirmed from code |
| P1 | Memory/state | Base Hunter and Player Bypass Plus keep movement-signal timestamp maps that are not cleared with session/world state and have no explicit cap. | Confirmed from code |
| P1 | Session isolation | Player Bypass Plus does not reset all server-distance and movement-throttle state in every lifecycle path. | Confirmed lifecycle gap |
| P1 | Dimension handling | Player Bypass Plus returns early outside the Overworld without explicitly clearing every displayed peak/highlight collection. Old visuals may survive a dimension transition. | Likely; verify render lifecycle |
| P1 | Runtime validation | The addon relies on a KOTH jar that is not included and is loaded via a local `modCompileOnly` file. A clean checkout cannot build without obtaining the exact host jar. | Confirmed |
| P1 | CI/testing | No CI workflow is present in the audited tree; the repository has no automated proof that build/tests/verification pass on pushes. | Confirmed from tree |
| P1 | Detection validity | Several server-specific signals are documented as hypotheses, while some carry high weights. Live DonutSMP evidence is still required before treating them as reliable. | Documented uncertainty |
| P2 | Probe accuracy | Anticheat Probe records only a limited summary; correction details are discarded and ping count is a rolling capped sample rather than a session total. | Confirmed |
| P2 | Data quality | Block-change classification treats any fluid-state transition as natural, which can misclassify player-caused fluid edits. | Confirmed heuristic weakness |
| P2 | Build verification | `verifyAddon` checks selected jar entries but does not comprehensively validate metadata, mixin application, dependency compatibility, or runtime registration. | Confirmed scope gap |
| P2 | Documentation | README says the repository is private, but GitHub repository metadata reports it as public. Donor documentation also contains machine-specific absolute paths. | Confirmed |

### Recommended order

1. Fix signal-kind freshness and lifecycle cleanup.
2. Add bounded retention/expiry to all per-chunk maps and sets.
3. Add deterministic tests for signal fusion, dimension changes, session changes, and pulse expiry.
4. Add a reproducible build/CI path that handles the external KOTH dependency explicitly.
5. Validate mixin registration and packet timing in a real client.
6. Recalibrate server-specific detection using recorded sessions rather than donor defaults.
7. Improve the probe, telemetry, documentation, and module UX.

---

## 2. Severity and confidence definitions

- **P0 — correctness blocker:** Can invalidate a primary advertised feature or make a safety gate misleading.
- **P1 — high:** Can create stale state, memory growth, incorrect detections, or unreliable operation during normal use.
- **P2 — medium:** Reliability, maintainability, observability, or performance weakness.
- **P3 — low:** Polish, cleanup, documentation, or optional enhancement.

Confidence:
- **Confirmed:** Directly follows from the reviewed code/configuration.
- **Likely:** Strongly suggested by code, but runtime ordering or host behavior must be reproduced.
- **Validate:** A meaningful hypothesis or missing test; not a proven bug.

---

## 3. Cross-cutting correctness issues

### 3.1 P0 — Cross-confirmation uses historical signal counts

**File:** `src/main/java/dev/koth/addon/donutsmp/module/DonutBaseHunterModule.java`  
**Related:** `engine/SignalBook.java`

`distinctKinds(signal)` counts a kind whenever its cumulative count is greater than zero. `SignalBook.Signal.counts` is never decayed or aged out independently of the signal record. The score decays, but the counts remain until the entire record is removed.

**Why it matters:** With `Min Signal Kinds > 1`, a chunk can receive one signal of kind A, then much later one signal of kind B. Even after A's contribution has become negligible, the record still reports both kinds. This is not genuine contemporaneous cross-confirmation.

**Recommended fix:**
- Store per-kind last-seen timestamps, or time-bucketed counts.
- Define a configurable confirmation window.
- Count only kinds with evidence inside that window.
- Keep lifetime totals separately for diagnostics, not for promotion logic.
- Add tests where kinds arrive far apart and the old kind expires.

**Acceptance tests:**
- Two kinds inside the window qualify.
- Two kinds outside the window do not qualify.
- A repeated event of one kind does not count as two kinds.
- Score decay and kind expiry behave independently and predictably.

### 3.2 P1 — Unbounded or weakly bounded per-chunk state

The modules contain maps/sets that can grow with the number of chunks encountered in a long session.

**Prime Pulse Finder**
- `hits` is a `LinkedHashMap<Long, ArrayDeque<Long>>`. Old timestamps are removed only when that same chunk receives another packet. A chunk that is never seen again keeps its deque and map entry indefinitely.
- `excluded` accumulates every excluded chunk and has no TTL/cap until `clear()`.
- `candidates` has no independent cap or age limit.
- `highlights` is capped at 64, which is good, but stale entries have no time-to-live.

**Donut Base Hunter**
- `lastMoveSignalAt` is not cleared in `onEnable()`, `onDisable()`, or world-change handling, and has no explicit cap.
- `notifiedAt` is cleared on enable but not explicitly on world change. It can retain entries from previous worlds until the module is re-enabled.

**Player Bypass Plus**
- `lastMoveSignalAt` is not cleared with signal/frozen state and has no cap.
- `foundByDimension` is bounded to 256 entries per dimension, but the number of dimension keys is not explicitly capped. Usually small, but lifecycle cleanup should still be deliberate.

**Recommended fix:**
- Add expiry timestamps and periodic sweeps.
- Use access-ordered/LRU bounded maps where appropriate.
- Clear session-specific maps on enable, disable, join, disconnect, and world replacement.
- Give pulse hits, candidates, exclusions, and highlights explicit TTLs.
- Add counters for current map sizes and eviction totals.

**Acceptance tests:** Simulate thousands of unique chunk keys and verify state remains below documented limits after expiry/sweep.

### 3.3 P1 — Player Bypass Plus lifecycle reset is incomplete

**File:** `module/PlayerBypassPlusModule.java`

The module resets signals, witnesses, found sets, peaks, and shown sets in lifecycle methods, but does not consistently reset:
- `serverView`
- `serverSim`
- `lastMoveSignalAt`
- `ticks`

The next GameJoin normally refreshes server distances, but stale values can be used during reconnect transitions or unusual enable/disable ordering. The movement throttle map can suppress a new session's first movement evidence for a chunk.

**Recommended fix:**
- Add one `resetSessionState()` method and call it from enable/disable, GameJoin, disconnect, and world replacement.
- Reset server distance values to their sentinel values before new join data arrives.
- Reset movement throttles and tick counters.
- Keep long-lived user preferences separate from session-derived state.

### 3.4 P1 — Player Bypass Plus may render stale state outside the Overworld

**File:** `module/PlayerBypassPlusModule.java`

The tick handler clears signals and frozen witnesses when the world object changes, then returns early for non-Overworld dimensions. Peak and shown collections are rebuilt only during the Overworld collection cycle. Confirm whether the renderer can still consume old `shownBases`, `shownSuspects`, or `peaks` after dimension changes.

**Recommended fix:**
- On any world/dimension transition, clear dimension-specific transient render collections before the dimension gate.
- Explicitly clear visuals when the player/world is unavailable.
- Keep historical found locations only if that is intentional and label them as historical, not active evidence.

**Test:** Enter Nether/End after a populated Overworld session and verify no old active overlays or alerts remain.

### 3.5 P1 — Packet-time versus apply-time chunk resend detection is unverified

**Files:** Both signal modules' `onPacket` and `onChunkData`.

The Netty callback extracts coordinates, then schedules `onChunkData` with `mc.execute`. The loaded-state check happens later on the client thread. Depending on packet application and task scheduling order, `isChunkLoaded` may describe state before or after the incoming chunk is applied.

**Why it matters:** The feature assumes “chunk was already loaded before this packet” means resend/eviction evidence. If the check runs after application, first loads may look like resends; if it runs before, timing may vary by host event order.

**Recommended fix:**
- Capture the pre-application loaded state at a verified event point, if safe and supported.
- Or track known loaded/unloaded transitions explicitly on the client thread.
- Add a debug counter for first-load versus repeated-load observations.
- Verify using packet traces and KOTH's actual event/mixin order.

Do not increase or decrease resend weights until this is settled.

### 3.6 P2 — `BlockChangeFilter` over-classifies fluid transitions as natural

**File:** `engine/BlockChangeFilter.java`

`naturalTick()` returns true whenever either old or new state has a non-empty fluid state. This is broad: player bucket placement/removal, waterlogging, and some player-caused fluid edits can be treated as natural simulation evidence.

**Recommended fix:**
- Replace the blanket fluid rule with explicit transition categories.
- Distinguish flowing-fluid propagation from source placement/removal and waterlogged-state changes.
- If event context cannot distinguish player actions, lower the confidence/weight rather than treating every fluid transition as natural.
- Add tests for water source placement, water removal, waterlogging, and ordinary flow.

### 3.7 P2 — Same-block property changes need explicit semantics

**File:** `engine/BlockChangeFilter.java`

`sameChange()` returns true when the block object is the same, even if block-state properties differ. This is currently interpreted as a natural/tick change. Redstone power, door state, lever state, repeater delay, and other property changes can be player-caused or simulation-caused.

**Recommended fix:**
- Compare full block states and inspect property deltas.
- Separate “same block, property changed” from “no meaningful change.”
- Assign a distinct low-confidence category or classify known property changes explicitly.
- Add regression tests for redstone and interactive blocks.

### 3.8 P2 — Null block states are silently considered natural

**File:** `engine/BlockChangeFilter.java`

`naturalTick(previous, next)` returns true when either state is null. If the host can emit partial/missing state events, those events become tick evidence despite containing no proof of natural activity.

**Recommended fix:** Treat missing states as unknown/ignore, or record a separate unknown category. Add tests and document the event contract.

---

## 4. Engine review

### 4.1 `SignalBook.java`

**Strengths**
- Exponential decay is isolated and testable.
- A configurable maximum number of signals exists.
- Recent details are capped at six per chunk.
- Snapshot output is immutable.

**Improvements**
1. Fix time-bounded kind confirmation (see §3.1).
2. Document whether counts are lifetime, rolling-window, or decayed counts.
3. Remove or use `kindMask`; it is written but not read.
4. Add tests for negative/overflow-like elapsed times, zero/negative memory settings, same-timestamp events, max-signal eviction, and pruning.
5. Define behavior for `snapshot(..., limit)` when limit is zero or negative. Current sublist behavior can be surprising for negative values.
6. Make eviction deterministic under equal timestamps, or explicitly accept nondeterministic HashMap iteration.
7. Consider using a monotonic injected clock abstraction in module-level tests.
8. Consider storing per-kind timestamps rather than cumulative counts for active-evidence decisions.
9. Track eviction/prune counts for diagnostics.
10. Avoid rebuilding a new `Signal` for every entry on every snapshot if profiling shows allocation pressure. The current approach deliberately rebases decay; benchmark before changing it.

### 4.2 `FrozenWitness.java`

**Strengths**
- Uses a movement epsilon.
- Removes unseen entity IDs during sweep.
- Exposes frozen and active chunk sets for the caller.

**Improvements**
1. `frozen()` returns the mutable internal `LongOpenHashSet`. Callers can mutate internal state accidentally. Return a read-only view/copy or expose query methods/iteration.
2. `activeChunks()` allocates a new set on each call. Consider caller-provided scratch storage if profiling shows meaningful allocation.
3. Track the last observation time separately from last movement. A stale entity that remains in the entity list but is not updated could be mistaken for a frozen witness.
4. Define behavior for entity ID reuse after despawn/rejoin.
5. Validate that entities used as witnesses are actually relevant to the server's simulation model; path-aware mobs are not universal witnesses.
6. Add tests for chunk transitions, ID reuse, entity disappearance, exact epsilon boundary, negative elapsed values, and multiple entities in one chunk.
7. Document whether a mob frozen by AI conditions, collision, leash, water, or pathfinding failure should count as a witness.

### 4.3 `LightClassifier.java`

**Strengths**
- Validates payload length.
- Distinguishes zero, full, normal, and unknown payloads.
- Uses masks and section indices rather than assuming every section contains data.

**Improvements / validation**
1. Add a table-driven test covering every combination of initialized/empty masks and payload ordering.
2. Verify mask-to-nibble ordering against the exact 1.21.11 Yarn implementation, not only a donor implementation.
3. Test negative world bottom-section values and non-standard dimension heights.
4. Test section boundaries around the configured ceiling, including sections whose bottom is below the ceiling but whose top is above it.
5. Add a uniform non-zero payload classification if it provides value, but do not treat it as a base signal without evidence.
6. Consider returning a richer classification result: section index, world Y range, mask state, and payload class. This would make false-positive debugging much easier.
7. Document that a zeroed sky payload is an anomaly/heuristic, not proof of a player or base.
8. Revisit the fixed ceiling Y=62 as a setting or dimension/server profile value only after collecting real data.

### 4.4 `BypassMath.java`

**Improvements**
1. Add boundary tests for negative coordinates and integer extremes.
2. Confirm that the Chebyshev distance is intentional for every use; radial field weights use Euclidean distance, while ring inclusion uses Chebyshev distance.
3. Validate `simulation()` behavior when view distance is smaller than the configured margin. The current minimum of one can produce a simulation radius that does not fit the available outer ring.
4. Test `ringStart` and `inOuterRing` as a pair for small view distances and high margins.
5. Document sensitivity direction in the setting UI: larger sensitivity lowers the threshold and produces more candidates.
6. Avoid integer overflow in coordinate differences for adversarial/extreme values if these helpers are generalized beyond normal Minecraft coordinates.

### 4.5 `FingerprintStats.java`

**Confirmed limitations**
- Ping timestamps are capped at 256, so `pingCount` is a rolling sample size, not total session pings.
- `recordCorrection(String detail)` ignores its detail argument; correction positions are not available in the snapshot.
- `recordChunkData` and `recordLightUpdate` increment integer counters but do not retain rates or time windows.
- `snapshot(long nowNanos)` does not use `nowNanos`.

**Recommended fix**
- Rename `pingCount` to `samplePingCount` or add a lifetime counter.
- Store rolling correction magnitudes and counts by time window.
- Store packet-rate windows (for example, per 10-second and 60-second buckets).
- Keep bounded samples and summarize median/p95 rather than storing every event.
- Add tests for rolling-window eviction, even-sized median behavior, and session reset.
- Avoid claiming that cadence or packet counts identify a specific anticheat; report observed behavior and confidence only.

---

## 5. Module-by-module audit

### 5.1 Donut Base Hunter

**File:** `module/DonutBaseHunterModule.java`

**Bugs / risks**
- P1: `lastMoveSignalAt` has no lifecycle reset or cap.
- P1: Min Signal Kinds is not time-bounded because SignalBook counts never expire independently.
- P1: chunk resend pre/post-apply timing must be verified.
- P2: the module's `ticks` counter is not reset on enable/world change. This is probably harmless for a five-tick cadence, but resetting it makes lifecycle behavior deterministic.
- P2: `notifiedAt` can retain old-world keys until enable; clear it on world replacement.
- P2: a notification timestamp is written before checking `notificationsOn()`. This means a notification-disabled period can consume the cooldown and suppress a notification after notifications are re-enabled.
- P2: frozen witness evidence adds a zero-weight `FROZEN_ACTIVITY` event. Because counts are cumulative, this may affect kind-count logic despite adding no score. Decide whether a zero-weight diagnostic event should count as a signal kind.
- P2: `dropPassed()` uses client simulation distance and view distance, while Player Bypass Plus also tracks server-clamped values. Verify that Base Hunter's “passed” region reflects the server's actual simulation region.
- P2: `dropPassed()` snapshots every signal and removes passed chunks; test boundary behavior while moving quickly and while server distances change.
- P3: settings and detection thresholds are not grouped into named presets or explained in the UI.

**Upgrades**
- Add per-signal evidence age and a “why this chunk is shown” inspection view.
- Add separate weights for strong/weak block changes.
- Add a confidence state (low/medium/high) instead of only base/suspect colors.
- Add configurable Y ceiling and dimension behavior only if server captures justify it.
- Add a command/export function for a bounded diagnostic snapshot.
- Keep “known base”, “active evidence”, and “historical candidate” as distinct states.

### 5.2 Player Bypass Plus

**File:** `module/PlayerBypassPlusModule.java`

**Bugs / risks**
- P1: reset server distance fields, movement throttles, and tick counter during session reset.
- P1: clear stale display state when entering non-Overworld dimensions.
- P1: `lastMoveSignalAt` grows without a cap/expiry.
- P1: movement signal generation relies on local entity state and assumes a moving mob in an outer-ring chunk indicates server simulation. Validate that the entity is not client interpolation, stale tracking, or another server behavior.
- P2: `foundByDimension` keeps dimension-specific history but only the current dimension's set is selected for rendering. Define whether found markers should persist across sessions and dimensions.
- P2: server view distance and client option distance are combined with a minimum; verify the effective distance under server clamps and option changes.
- P2: the simulation calculation clamps to at least one even if there is no usable outer ring. Disable collection with a clear status if the geometry is impossible.
- P2: `collect()` spreads every qualifying signal over a square of `(2*sim+1)^2` cells. Cost grows quadratically with simulation distance and linearly with qualifying signals. Profile worst-case settings and add a cap or optimized kernel if needed.
- P2: `isPeak()` compares each field key against a square neighborhood. Worst-case cost can become large; benchmark under dense signals.
- P2: `near()` scans all remembered found keys for each peak. With 256 entries this is bounded, but it is still a repeated linear scan.
- P2: raw score threshold and field score threshold are separate concepts but are not clearly surfaced in the settings/diagnostics.
- P3: chat output uses “hidden player suspect” language. Use “simulation activity candidate” or similar wording unless a player is actually confirmed; these signals are indirect.

**Upgrades**
- Add a diagnostic panel showing effective server view/simulation distances, ring start, current signal count, field cell count, and candidate threshold.
- Add a “no valid ring” state.
- Add a candidate confidence and source list with distances/ages.
- Add a debug heatmap toggle, separate from production rendering.
- Add a configurable maximum signal count and explicit expiry.
- Add deterministic field/peak tests using a pure-Java engine class.
- Separate “activity detected” from “player inferred”; the latter is a hypothesis.

### 5.3 Prime Pulse Finder

**File:** `module/PrimePulseFinderModule.java`

**Bugs / risks**
- P1: stale per-chunk `hits` queues remain in `hits` forever if no new packet arrives for that chunk.
- P1: `excluded` can grow for the entire world/session. Add expiry and a cap.
- P1: `candidates` have no maximum age or count cap.
- P1: highlights have a size cap but no age expiry. Old locations can remain visible until evicted by newer marks or world reset.
- P2: a candidate is timestamped at the first moment it reaches the threshold. If its hits have expired by the time settle delay ends, it can still be marked. Decide whether this is intended; otherwise re-check the hit window before marking.
- P2: `System.currentTimeMillis()` is used here while the rest of the engine uses monotonic `System.nanoTime()`. Wall-clock adjustments can distort pulse windows. Use monotonic time.
- P2: packet callback schedules one client task per light update. Under packet bursts this can flood the client task queue. Consider batching primitive events into a bounded concurrent queue and draining per tick.
- P2: the module does not explicitly restrict itself to the Overworld. Validate whether pulse detection and fixed Y=64 rendering make sense in Nether/End.
- P2: fixed Y coordinates (plate at ~63 and arrow target at 64) may be hidden, misplaced, or misleading in worlds with different terrain/dimensions.
- P2: `requireAboveY` checks the player's Y, not the candidate chunk or source section. Clarify the intended semantics in the setting name/help.
- P2: the arrow origin is captured at mark time. If the player moves before viewing, the line still starts at an old location. This may be intentional as a bearing snapshot; label it or compute a live origin.
- P3: no candidate expiry or “why this pulse qualified” details are shown.

**Upgrades**
- Replace wall-clock milliseconds with monotonic nanoseconds.
- Use a bounded event queue and batch processing.
- Expire hits, candidates, exclusions, and highlights.
- Re-check threshold at settle time.
- Add an option for square versus circular exclusion.
- Show actual update count and time span in the notification.
- Add tests for bursts, exact window boundary, duplicate pulses, expiry, and candidate cancellation.
- Add a render height mode (surface, fixed Y, or configurable) after dimension handling is clarified.

### 5.4 Anticheat Probe

**File:** `module/AnticheatProbeModule.java`

The module is passive, which is good. Its output should be treated as telemetry, not anticheat identification.

**Bugs / risks**
- P1: `ConcurrentLinkedQueue` is unbounded. A large packet burst or stalled tick loop can accumulate events. Add a bounded queue/drop counter or aggregate counters on the producer side.
- P2: correction detail is discarded by `FingerprintStats.recordCorrection`.
- P2: ping count is the current rolling 256-sample size, not lifetime total.
- P2: chunk/light packet counts are lifetime totals only; there is no rate or time window.
- P2: the `nowNanos` argument to `snapshot` is unused.
- P2: the probe does not expose a confidence-rated classification; documentation's classification rules could encourage overconfident conclusions from weak signals.
- P2: channel collection can grow without a cap if a server sends many unique channel identifiers. Add a maximum and report overflow.
- P2: disconnect event handling should be tested against the exact client disconnect lifecycle; the pending queue may not be drained before the module is disabled and its summary is emitted.
- P3: `sessionStartNanos` is recorded but not used to calculate session duration or rates.
- P3: summary output omits correction detail and packet rates, which are among the most useful observations.

**Upgrades**
- Add session duration, pings/minute, corrections/minute, chunk-data/minute, and light-updates/minute.
- Track correction deltas/magnitudes in a bounded sample.
- Keep a short ring buffer of timestamped events for export.
- Add a “copy diagnostic report” command or file export with sensitive server text optionally redacted.
- Explicitly label any inferred server/anticheat identity as low/medium/high confidence and list the evidence.
- Add a maximum queue size and dropped-event counter.
- Add tests for disconnect ordering, queue saturation, and summary consistency.

---

## 6. Mixin and KOTH integration

### 6.1 `KothFxVisualsMixin.java`

**Risks**
1. The mixin injects into a specific method descriptor: `modules()Ljava/util/List;`. This is intentionally precise but must be tested against every supported KOTH build.
2. The registration flag is set after iterating modules. If registration partially fails, the flag may remain false and later attempts may duplicate entries unless the registry check fully protects all cases.
3. The code assumes the returned module list is mutable.
4. The registration path depends on internal KOTH classes and names. A host update can break the mixin even if the addon compiles against an older jar.
5. Session disable logic runs at `tickHead` and checks `world == null`. Validate whether it can disable modules during initial startup/loading before a session has begun.
6. The mixin does not visibly log a registration success/failure diagnostic.
7. `DonutAddon.onInitializeClient()` is empty. This is valid if mixin registration is the sole entry point, but it can confuse future maintainers.

**Recommended changes**
- Add a runtime integration test or automated smoke test that launches the host and verifies all four modules appear exactly once.
- Add clear logging for registration success and missing registry entries.
- Verify list mutability against each supported KOTH version.
- Define a supported KOTH version range in metadata/docs.
- Test initial menu construction, reconnect, disconnect, and repeated catalog access.
- Consider a dedicated compatibility adapter rather than spreading direct KOTH internal references through modules.

### 6.2 Mixin configuration

**File:** `src/main/resources/koth-donutsmp.mixins.json`

- Keep `required: true` only if the addon should fail hard when the KOTH target changes. This may be appropriate for a tightly coupled addon, but document the intended failure behavior.
- Add a mixin application smoke test against the exact supported host jar.
- Consider a refmap policy explicitly. With `remap: false` on the target, verify whether the current Loom setup correctly handles the injection in the remapped addon jar.
- Verify injector count and target method existence on every host release.

---

## 7. Build, dependency, and release engineering

### 7.1 External KOTH jar makes clean builds non-reproducible

**File:** `build.gradle`

The build requires a local KOTH jar at a default relative path or via `-PkothJar`. The host jar is not in the repository. This is reasonable for a proprietary host API, but a fresh contributor/CI worker cannot build without a documented, lawful way to obtain the exact compatible jar.

**Recommended fix**
- Document the exact supported KOTH artifact/version and its SHA-256.
- Add a CI secret/artifact input or a documented local setup step.
- Fail with a detailed message that includes the expected version and property.
- Do not commit proprietary jars or credentials.
- Add a small compile-time API stub only if legally and technically appropriate; do not ship host implementation classes.

### 7.2 No CI workflow

No `.github/workflows/` files were present in the audited tree.

**Add CI that runs**
1. Checkout.
2. Set up the required JDK.
3. Obtain/provide the compatible KOTH jar through a controlled mechanism.
4. Run `./gradlew clean build --no-daemon`.
5. Archive the remapped jar and test reports.
6. Run metadata/jar verification.
7. Optionally run static analysis and dependency checks.

If the host jar cannot be made available to public CI, add a clearly separated public check for pure engine tests and a maintainer-only integration workflow.

### 7.3 `verifyAddon` should validate more

**File:** `build.gradle`

Current checks verify selected module classes, metadata ID/dependency, mixin config presence, and absence of selected host classes.

**Add checks for**
- Metadata JSON parses and has required fields.
- Every declared entrypoint class exists.
- Every mixin class exists.
- Mixin config JSON parses and package/client entries resolve.
- Required module classes are present exactly once.
- No unexpected KOTH API implementation packages are bundled.
- Jar has expected version and artifact name.
- No empty/missing zip entries.
- Host jar version/hash matches the documented compatibility target.
- Optional dependency/license notices are included where required.

Also improve error messages: avoid a null dereference if a required zip entry is missing.

### 7.4 Dependency and toolchain management

- Add dependency locking or verification for reproducible dependency resolution.
- Document why Gradle runs on JDK 25 while source release is Java 21.
- Verify the selected Loom, loader, Fabric API, mappings, Minecraft, and KOTH combinations as a tested matrix.
- Consider pinning transitive dependency verification checksums.
- Add a wrapper checksum validation policy.
- Keep the wrapper jar exception in `.gitignore`; it is intentional.
- Review Gradle heap/workers against CI memory; current 1.5 GiB heap and three workers may be excessive or insufficient depending on environment.

### 7.5 Repository metadata and release readiness

- README says “Repo: private” while repository metadata reports public. Correct one of them.
- No license file is present. Add a license only after confirming rights to all original code and third-party/donor-derived implementations.
- Add a security/contact policy if the project expects outside users.
- Add versioned releases and a changelog.
- Add a supported-client matrix.
- Document installation/removal and recovery if the host client fails to launch.
- Provide hashes for published addon jars.
- Add a clear statement that this is a client-side addon and requires the compatible KOTH client.

---

## 8. Documentation audit

### README.md
- Correct public/private statement.
- Add install instructions, supported KOTH version, and exact Minecraft/Fabric versions.
- Add troubleshooting for missing KOTH jar, mixin failure, and module registration.
- Explain that detection outputs are heuristics and may produce false positives.
- State which modules are passive and whether any feature sends packets or simulates input.
- Add a tested build status rather than implying the build is verified if no CI exists.
- Clarify why the Anticheat Probe module exists if the primary README module table does not list it.
- Document known limitations and how to capture a useful diagnostic report.

### docs/CONTEXT.md
- Keep hypotheses clearly separated from confirmed observations.
- Add date, server build, client version, region, and capture conditions for each live observation.
- Add a confidence column and sample count.
- Revisit Q2/Q3/Q4 only with actual packet captures.
- Q7/Q8 are donor-derived leads, not proof that the same encoding behavior occurs on the target server.
- Add a “retired hypotheses” section so disproven assumptions are not accidentally reused.
- Add a change log for threshold changes.

### docs/ANTICHEAT.md
- Current classifications are heuristics, not definitive identification.
- Remove or soften rules that infer an anticheat solely from regular ping cadence or small corrections.
- Add sample size and false-positive caveats.
- Align the “next build/on request” language with the fact that the probe module already exists in source.
- Document what exact output the current probe can and cannot provide.

### docs/PLAYBOOK.md
- Avoid framing “skidding” as a project strategy in public-facing docs. Prefer “reference implementation study” or “mechanism porting” and document licenses/permission.
- Remove personal absolute Windows paths and machine-specific usernames.
- Keep a repeatable contributor workflow that does not depend on private local donor folders.
- Add current build/test status and runtime validation status.
- Make clear that replay fixtures currently feed SignalBook, not the full packet-to-module pipeline.

### docs/REFERENCES.md
- Remove machine-specific local paths from public docs.
- Verify that each donor source can legally be used as a reference; do not assume that “re-implemented” automatically resolves licensing or provenance obligations.
- Record exact source revision/hash and license where known.
- Mark unverified donor claims as unverified.
- Avoid documenting anticheat bypass behavior as a recommendation for this addon; this project's modules should remain observational unless scope changes explicitly.

### docs/tasks/*
- Add explicit non-goals and failure behavior.
- Include lifecycle reset behavior.
- Include time source requirements (monotonic vs wall clock).
- Include memory caps/expiry.
- Include dimension and reconnect behavior.
- Include acceptance tests for false positives and stale state.
- Include performance budgets for worst-case packet bursts.

---

## 9. Test strategy: what is missing

The current `EngineTest` covers core decay, replay parsing, light classification basics, bypass math, frozen witnesses, and basic fingerprint aggregation. That is a good start, but it does not exercise the modules' lifecycle, packet scheduling, rendering, or integration behavior.

### 9.1 Engine tests to add

**SignalBook**
- Time-bounded signal-kind confirmation.
- Max capacity and deterministic eviction.
- Snapshot limit 0 and invalid limits.
- Prune threshold boundaries.
- Repeated events at same timestamp.
- Memory setting changes mid-session.
- Large elapsed time and monotonic clock assumptions.

**BlockChangeFilter**
- Player bucket placement/removal.
- Fluid propagation.
- Waterlogged property change.
- Same-block property changes.
- Leaves/log/sapling/crop transitions.
- Null states.
- Noise block transitions.

**FrozenWitness**
- Entity ID reuse.
- Chunk movement.
- Despawn and reappearance.
- Exact 40-second boundary.
- Multiple mobs in one chunk.
- Movement just below/above epsilon.

**LightClassifier**
- Full mask/payload ordering matrix.
- All edge section indices.
- Negative bottom section.
- Alternate world heights.
- Empty masks and missing payloads.
- Uniform nonzero arrays.
- Inconsistent masks/payload list sizes.

**BypassMath**
- Small view distances.
- High ring margins.
- Negative coordinates.
- Field bounds.
- Peak ties.
- No-valid-ring condition.

### 9.2 Module-level tests to add

Use a thin adapter around Minecraft/KOTH APIs so pure logic can be tested with fake clocks and synthetic events.

- Enable -> join -> disconnect -> enable again.
- World object changes without a normal disconnect.
- Overworld -> Nether -> Overworld.
- Server view/simulation distance changes mid-session.
- Module disabled while packet tasks are queued.
- Packet burst while client tick is delayed.
- First chunk load versus repeated chunk load.
- Pulse candidate crosses threshold then ages out before settle.
- Notifications disabled and later re-enabled.
- Long-session state caps.

### 9.3 Runtime smoke tests

A release should not be called verified until all are done:

- Addon loads with the exact supported KOTH jar.
- Four modules appear exactly once.
- All four can be enabled and disabled.
- Disconnect disables session-bound modules without crashing.
- Reconnect works without stale detections.
- Each module works in the intended dimension.
- Render overlays do not persist after disable/world change.
- Packet bursts do not freeze or flood the client task queue.
- No unexpected packets or input automation are introduced.
- Capture a known-positive and known-negative route and compare outputs.

---

## 10. Performance and memory roadmap

### Immediate limits to implement

| State | Suggested initial policy | Notes |
|---|---|---|
| SignalBook entries | Keep existing cap; expose eviction metric | Validate whether 4096 is appropriate |
| Pulse hit map | TTL slightly longer than pulse window; hard cap | Remove keys even when they receive no new events |
| Pulse candidates | TTL and hard cap | Expire before mark |
| Pulse exclusions | TTL and hard cap | Exclusion is spatial memory, not permanent truth |
| Pulse highlights | Existing cap plus age expiry | Avoid permanent old plates |
| Movement timestamp maps | TTL plus hard cap | Clear on session reset |
| Anticheat event queue | Bounded queue plus dropped counter | Prevent burst-driven unbounded growth |
| Custom channel set | Maximum number of unique IDs | Report truncation |

### Profiling targets

Measure on a real client rather than guessing:
- Main-thread time per tick for each module.
- Packet-to-client-task queue delay.
- Number of active signal chunks.
- Number of field cells and peak candidates.
- Render time with 64/256/512 overlays.
- Allocation rate during `collect()` and `snapshot()`.
- Memory after 30-minute and 2-hour sessions.

Do not optimize the radial field or map structures until profiling identifies a bottleneck. Correctness and bounded state come first.

---

## 11. Architecture upgrades

### 11.1 Introduce a shared session lifecycle abstraction

The modules duplicate world tracking, session clearing, packet handling, and tick gating.

Create a small internal lifecycle helper with explicit hooks:
- `onSessionStart`
- `onSessionEnd`
- `onWorldChanged`
- `onDimensionChanged`
- `onServerDistanceChanged`
- `clearTransientState`

Do not over-generalize the modules. The helper should centralize lifecycle correctness, not hide module-specific behavior.

### 11.2 Separate packet capture from detection

Current modules inspect packet types, extract data, schedule client tasks, and update detection state.

Consider:
1. Netty-side immutable event extraction.
2. Bounded event queue.
3. Client-thread event drain.
4. Pure engine state update.
5. Immutable render/diagnostic snapshot.

This creates a testable seam and prevents Minecraft world access on Netty.

### 11.3 Extract pure detection engines

Candidate extractions:
- `PrimePulseEngine`: pulse windows, candidates, exclusion, expiry.
- `PlayerBypassField`: field accumulation, raw threshold, local maxima.
- `BaseEvidenceEngine`: score promotion, evidence freshness, confidence.
- `SessionFingerprintEngine`: rolling rates and bounded event history.

Keep Minecraft-specific packet/entity/render APIs in module adapters.

### 11.4 Standardize time

- Use `System.nanoTime()` for durations and TTLs.
- Never use wall-clock time for pulse windows, decay, cooldowns, or expiry.
- Inject a clock into pure engines for deterministic tests.
- Convert to wall-clock timestamps only when displaying/exporting logs.

### 11.5 Make evidence explainable

Each candidate should be explainable with:
- Signal type.
- Source chunk.
- Event timestamp/age.
- Weight and decayed contribution.
- Whether the signal is inside the configured ring.
- Which rule promoted or demoted it.
- Why it is currently shown or hidden.

This is more valuable than simply increasing the number of signals.

---

## 12. Detection-quality upgrades

### 12.1 Recalibrate zero-sky evidence

The docs already note that zero-sky can be an encoding anomaly rather than proof of a base. Treat it as one feature, not a verdict.

Actions:
- Collect positive and negative samples.
- Record section index and payload class.
- Compare with construction-block evidence and chunk resend evidence.
- Test whether the same pattern occurs in naturally generated terrain.
- Lower its confidence if it is common in empty areas.
- Keep the threshold configurable and provenance documented.

### 12.2 Construction-block evidence

A packet-level construction scan is a possible future feature, but it needs a carefully maintained block classification set and a clear privacy/performance budget.

Before implementation:
- Define which blocks count as construction evidence.
- Exclude natural structures and common terrain.
- Distinguish block entities from ordinary blocks.
- Bound retained chunk data.
- Add synthetic fixtures and known-natural/known-player-built samples.
- Do not copy donor code; independently implement only if permitted.

### 12.3 Pulse detection needs validation

Repeated light updates may indicate activity, but they may also result from lighting engine behavior, chunk loading, server batching, or other updates.

Actions:
- Track exact time span and inter-arrival distribution.
- Distinguish chunk-load initial lighting from subsequent updates.
- Cancel candidates if the pulse window expires before settle.
- Compare known-positive and known-negative routes.
- Keep the feature name descriptive rather than implying certainty.

### 12.4 Frozen mob witnesses need confidence levels

A stationary path-aware mob does not prove that a chunk is not simulated. AI state, collision, leash, pathfinding, sleeping, server throttling, and entity update behavior can all affect movement.

Actions:
- Require a meaningful observation history.
- Track entity type and relevant state.
- Exclude mobs in vehicles/passengers/sleeping (already partially done).
- Consider multiple witnesses and recent movement history.
- Treat frozen state as a weak modifier, not a hard veto, until validated.

### 12.5 Player inference should remain probabilistic

A simulation activity candidate is not necessarily a hidden player. It may be another server process, farm, mob behavior, lighting update, chunk resend, or server implementation detail.

Recommended UI language:
- “Activity candidate”
- “Possible simulated area”
- “Evidence strength”
- “Unconfirmed”

Avoid declaring a hidden player unless independent evidence confirms one.

---

## 13. User experience and module controls

- Add setting descriptions that explain trade-offs and sensitivity direction.
- Add a one-click “reset current session evidence” action.
- Add a pause/collect toggle separate from rendering.
- Make render-off behavior explicit: does detection continue?
- Add per-module status text for missing world, wrong dimension, invalid ring, or insufficient data.
- Add a bounded diagnostics screen.
- Add colors that remain distinguishable for common color-vision deficiencies.
- Add separate toggles for fills, outlines, tracers, labels, and debug sources.
- Add candidate age and score labels with distance.
- Add notification throttling per candidate and a global rate limit.
- Avoid chat spam during packet bursts.
- Add a safe default profile and an advanced profile.
- Persist user preferences, but never persist stale session evidence unless explicitly requested.

---

## 14. Security, privacy, and provenance

- Keep the addon read-only unless a separate, explicit design review approves otherwise.
- Do not add packet spoofing, movement automation, or input simulation as an incidental “upgrade.”
- Bound all server-controlled strings and collections.
- Sanitize disconnect text and custom channel IDs before writing logs.
- Make diagnostic export opt-in and explain what server details it includes.
- Do not log account identifiers, tokens, or unrelated local files.
- Remove machine-specific paths and personal usernames from documentation.
- Verify the legal provenance/license of donor references and all shipped code.
- Add a license only when the project's rights are clear.
- Do not ship proprietary KOTH classes or jars.
- Keep dependency versions pinned and review updates.

---

## 15. Concrete implementation roadmap

### Phase 0 — Correctness and state safety (do first)

- [ ] Implement time-bounded per-kind evidence in SignalBook.
- [ ] Ensure zero-weight diagnostic events do not count as independent evidence.
- [ ] Add one lifecycle reset path per module.
- [ ] Clear Base Hunter movement and notification maps on world/session reset.
- [ ] Clear Player Bypass Plus server distances, movement throttles, peaks, and render state on reset.
- [ ] Clear non-Overworld visual state.
- [ ] Add TTL/caps to Prime Pulse Finder maps and sets.
- [ ] Switch Prime Pulse Finder to monotonic time.
- [ ] Re-check pulse candidate validity at settle time.
- [ ] Bound Anticheat Probe's pending queue and channel set.

### Phase 1 — Detection correctness

- [ ] Rework fluid transition classification.
- [ ] Define same-block property-change semantics.
- [ ] Treat null block states as unknown.
- [ ] Verify chunk resend timing against actual packet application.
- [ ] Validate LightClassifier mask ordering on exact 1.21.11.
- [ ] Add no-valid-ring handling to Player Bypass Plus.
- [ ] Revisit frozen witness confidence.
- [ ] Replace “hidden player” certainty language with candidate language.

### Phase 2 — Automated tests

- [ ] Expand SignalBook tests.
- [ ] Add BlockChangeFilter transition tests.
- [ ] Add FrozenWitness lifecycle tests.
- [ ] Add full LightClassifier mask tests.
- [ ] Add PrimePulseEngine tests.
- [ ] Extract/test field and peak math.
- [ ] Add lifecycle and dimension transition tests.
- [ ] Add queue saturation and burst tests.
- [ ] Add known-positive/known-negative replay fixtures.

### Phase 3 — Build and integration

- [ ] Document exact KOTH jar version and hash.
- [ ] Add a reproducible CI dependency handoff.
- [ ] Add GitHub Actions build/test workflow.
- [ ] Strengthen `verifyAddon`.
- [ ] Add runtime module-registration smoke test.
- [ ] Test reconnect and disconnect in the host client.
- [ ] Test all modules in intended dimensions.
- [ ] Test rendering with overlays and tracers enabled.
- [ ] Publish a tested compatibility matrix.

### Phase 4 — Observability and UX

- [ ] Add evidence inspection output.
- [ ] Add diagnostic export.
- [ ] Add packet-rate and correction statistics to Anticheat Probe.
- [ ] Add status reasons and confidence labels.
- [ ] Add visual controls and notification rate limits.
- [ ] Add performance counters and debug heatmap.
- [ ] Add user-facing troubleshooting documentation.

### Phase 5 — Advanced detection (only after evidence)

- [ ] Evaluate construction-block evidence.
- [ ] Evaluate uniform-light payload classification.
- [ ] Evaluate geode/growth or block-entity signals.
- [ ] Evaluate additional server-specific signals from real captures.
- [ ] Re-tune weights from labelled samples.
- [ ] Keep every new signal behind a test and provenance entry.

---

## 16. Suggested acceptance criteria for a stable release

A release is ready only when:

1. A clean supported environment can build the addon using documented steps.
2. All unit tests pass.
3. Jar verification passes.
4. The addon loads against the documented KOTH version.
5. Each module registers exactly once.
6. Enable/disable, disconnect/reconnect, and dimension transitions leave no stale state.
7. Per-session collections remain within documented memory limits.
8. Packet bursts do not create unbounded client-thread work.
9. Detection candidates can be explained from recent evidence.
10. Positive and negative replay fixtures pass.
11. Live testing has been performed on the target server version.
12. Documentation accurately distinguishes verified behavior from hypotheses.

---

## 17. File-by-file checklist

| File | Main work |
|---|---|
| `build.gradle` | Stronger verification, dependency reproducibility, CI integration |
| `README.md` | Correct visibility, install steps, supported versions, caveats |
| `DonutAddon.java` | Clarify entrypoint role or add initialization diagnostics |
| `KothFxVisualsMixin.java` | Registration smoke test, lifecycle and compatibility validation |
| `BlockChangeFilter.java` | Fluid/property/null-state classification |
| `BypassMath.java` | Small-distance and boundary handling |
| `FingerprintStats.java` | Rolling metrics, correction detail, accurate counters |
| `FrozenWitness.java` | Encapsulation, lifecycle and witness confidence |
| `LightClassifier.java` | Mask matrix tests and richer diagnostics |
| `SignalBook.java` | Time-bounded kind evidence, deterministic eviction, API boundaries |
| `AnticheatProbeModule.java` | Bounded queue, rates, summary accuracy, disconnect ordering |
| `DonutBaseHunterModule.java` | Reset maps, fresh cross-confirmation, notification cooldown |
| `PlayerBypassPlusModule.java` | Session reset, dimension visuals, bounded movement state, ring validation |
| `PrimePulseFinderModule.java` | TTL/caps, monotonic time, settle re-check, batched events |
| `EngineTest.java` | Expand edge cases and add pure engine tests |
| `fabric.mod.json` | Supported dependency/version constraints |
| `koth-donutsmp.mixins.json` | Validate target and mixin application |
| `docs/CONTEXT.md` | Evidence provenance, confidence, live observations |
| `docs/ANTICHEAT.md` | Align claims with current probe output |
| `docs/PLAYBOOK.md` | Reproducible and legally clear workflow |
| `docs/REFERENCES.md` | Remove local paths; record provenance and licensing |
| `docs/tasks/*.md` | Add lifecycle, memory, time, dimension, and acceptance requirements |

---

## 18. Final assessment

This repository is a promising prototype with a sensible pure-engine direction, but it is not yet possible to call it production-verified from the source tree alone. The most important work is to make the evidence model temporally correct, make every long-lived collection bounded, and prove the packet/mixin lifecycle against the actual KOTH client.

**Do not start by adding more detection signals.** First make the current signals trustworthy, explainable, bounded, and testable. More noisy signals will make the addon appear more capable while making its output less reliable.

**Audit limitations:** This review did not execute Gradle, inspect a live DonutSMP session, run the KOTH client, validate the private host jar, or reproduce packet timing. Items involving runtime order, server behavior, rendering, or anticheat fingerprints remain validation tasks until those tests are performed.
