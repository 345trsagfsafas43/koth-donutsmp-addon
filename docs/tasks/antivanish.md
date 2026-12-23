# Task spec — AntiVanish

Package `dev.koth.addon.donutsmp.module`, class `AntiVanishModule extends ClientModule`,
name `"AntiVanish"`, category `CLIENT` (same as Anticheat Probe). Static `NAME` constant
for mixin session-disable + `verifyAddon`. Donor mechanism: Purxiy
`utility/antivanish/VanishTracker.java` (246 lines, Yarn) — re-implemented, never copied
(see docs/REFERENCES.md rules for this donor).

## Mechanism (detection half only)
- Every tick (client thread), snapshot the player list: name -> gamemode.
- A player whose gamemode transitions to SPECTATOR (or who appears already in spectator
  after join-settle) is a vanish suspect; a transition back out clears it.
- Settle window on join (donor: 3 s) suppresses join churn: entries seen during settle
  seed the baseline silently.
- Batch alerts (donor: 450 ms settle, 1200 ms max window) so a vanish storm prints one
  summary line, not forty.
- Repeat-alert cooldown per player (donor: 20 s).

## Host APIs (javap-verify before writing; do not guess)
- Player list enumeration + entry gamemode/name: ClientPlayNetworkHandler / PlayerListEntry
  (see Explore report). Fallback if no direct accessor: poll `mc.getNetworkHandler()`
  player-list collection each tick.
- Tick: `@EventHandlerStage.POST` TickEvent, same idiom as DonutBaseHunterModule.
- Chat: `ModuleChat.body()` with `.text(...)`/`.value(...)`; respect `notificationsOn()`
  like the other modules. Announce setting defaults on.
- No packets sent, no input simulation. Rendering: none this spec (chat only).

## Engine (pure Java, unit-tested)
`engine/VanishTracker.java` (new): fed (name, gamemodeKind, nowNanos) snapshots from the
module tick; emits alert events (vanished name, returned name) after settle/batch rules.
Gamemode is a plain enum in the engine (`UNKNOWN/SURVIVAL/CREATIVE/ADVENTURE/SPECTATOR`)
mapped from the Yarn GameMode in the module. Unit tests with fake clock: settle suppression,
spectator transition alert, batched summary, cooldown, return-to-normal clears.

## Settings
Announce (true), Settle (s, balance tuning), Alert Cooldown (s). Category CLIENT.

## Acceptance
Build + EngineTest green; no alert during join settle; works with zero players online
(no crash on empty list); module registered in KothFxVisualsMixin + verifyAddon;
session-disabled on disconnect like the other modules.
