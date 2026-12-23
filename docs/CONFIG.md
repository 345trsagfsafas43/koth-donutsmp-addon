# Config support — AI-authored configs

Yes. Every keeper module registers typed settings on KOTH's `ClientModule`
(`addSetting(id, setting)`), and KOTH persists them via Gson (`Setting.serialize()`
/ `deserialize()` / `kothRow()`). An AI can author a config by writing the same
JSON shape KOTH saves — per module id, per setting id.

## How it works (verified by javap this session)
- Setting types in use: `BooleanSetting(name, default)`, `NumberSetting(name, default, min, max).step(n)`,
  `ColorSetting(name, argbInt)`. All expose `get()/getInt()/argb()`, `set(...)`,
  `serialize()`/`deserialize(JsonElement)`.
- `ClientModule.inConfigs()` + `persistEnabled()` gate whether a module's settings
  land in saved configs; `settingsVersion()`/`migrateSettings(int)` handle schema
  versioning. Modules that must not persist returns `false` from `persistEnabled()`
  (AnticheatProbe, AntiVanish, FreecamWatch, StaffList).
- Setting ids are the kebab strings in `addSetting("...")` calls (e.g.
  `memory-seconds`, `scan-speed`, `rescan-seconds`, `ceiling-y`, `min-score`).

## Authoring a config (for AI use)
1. Copy a saved KOTH config profile (whatever KOTH writes for `Donut Base Hunter` etc.)
   as the template — do not hand-invent the envelope; match its module-id keys.
2. Set values within each setting's declared min/max/step; colors as ARGB ints
   (e.g. base `-2516480`, suspect `-5766`).
3. Load it through KOTH's config UI/import; `deserialize()` validates per type.
Defaults are the constructor defaults in each module (e.g. Memory 45 s, Scan Speed
8–10 chunks/tick, Rescan 30 s, Ceiling Y 62) — an AI config is just a different
starting point, not a code change.

## Example (values only, envelope per your KOTH profile)
```json
{
  "Donut Base Hunter": {
    "min-score": 8.0,
    "memory-seconds": 45.0,
    "min-kinds": 1.0,
    "render": true,
    "tracers": true
  }
}
```
