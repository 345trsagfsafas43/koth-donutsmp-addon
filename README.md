# KOTH DonutSMP Addon

Standalone Fabric addon for the KOTH client (`koth-client`, MC 1.21.11 / Yarn
`1.21.11+build.4`) that upgrades DonutSMP base hunting and adds a new
simulation-ring **Player Bypass Plus**.

Repo: private under `345trsagfsafas43`. KOTH itself is not vendored; the addon
compiles against a KOTH jar (`modCompileOnly`) and registers modules into
KOTH's Visuals catalog at runtime.

## Build

JDK 25 is used to run Gradle; compile target is Java 21.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
.\gradlew.bat build --console=plain
```

Failing that, point at your KOTH jar explicitly:

```powershell
.\gradlew.bat build -PkothJar=<path-to-koth-client.jar> --offline --console=plain
```

`build` runs unit tests plus `verifyAddon`, which checks the remapped jar
contains the four modules, its mixin config and metadata, and no host classes.

## Modules (all in KOTH's Visuals menu)

| Module | What it does |
|---|---|
| **Donut Base Hunter** | Folds zeroed sky-light sections, chunk re-sends, natural-tick vs player block changes and frozen-mob witnesses into one decaying per-chunk score. Renders bases (green) and suspects (cyan) with tracers. |
| **Prime Pulse Finder** | Counts repeated `LightUpdate` packets per chunk (Gooba "Direction Finder" pulse). After a settle window it excludes a neighbourhood, draws a 3x3 plate and an arcing arrow from the player to the source. |
| **Player Bypass Plus** | New bypass, distinct from KOTH's built-in Player Bypass. Watches the simulation ring outside your own simulation distance: ticks, re-sends and zeroed sky light build a radial field, frozen chunks mask/halve, spaced field peaks are reported as hidden-player suspects. |
| **Anticheat Probe** | Passive fingerprint logger (CLIENT category): brand, custom-payload channels, disconnect text, ping cadence (median + spread), position corrections, server view/sim distances, chunk/light rates. Sends nothing. One normal session -> `docs/ANTICHEAT.md` classification. |

## Layout

- `src/main/java/dev/koth/addon/donutsmp/module/` — the four `ClientModule`s.
- `src/main/java/dev/koth/addon/donutsmp/engine/` — pure-Java, unit-tested core:
  `SignalBook` (decaying evidence), `LightClassifier`, `BypassMath`,
  `BlockChangeFilter`, `FrozenWitness`, `FingerprintStats` (probe aggregation).
- `mixin/KothFxVisualsMixin` — registers the modules (KOTH builds its catalog
  before entrypoints run) and session-disables them on disconnect.
- `docs/` — playbook, context/quirks sheet, task specs. See below.

## Docs

- [`docs/PLAYBOOK.md`](docs/PLAYBOOK.md) — how this was built: skidding strategy, donor
  provenance, the "Java on par with Claude" workflow (best-of-N candidates,
  compiler/DebugBridge gates, replay fixtures), and how to extend it.
- [`docs/CONTEXT.md`](docs/CONTEXT.md) — DonutSMP server quirks sheet and threshold provenance.
- [`docs/tasks/`](docs/tasks/) — the short fixed specs used per module.
