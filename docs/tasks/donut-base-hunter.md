# Task spec — Donut Base Hunter

Package `dev.koth.addon.donutsmp.module`, class `DonutBaseHunterModule extends ClientModule`,
name `"Donut Base Hunter"`, category `BASE_RAID`. Static `NAME` constant (mixin + verifyAddon use it).

## Events / threads
- `PacketReceiveNettyEvent` (`@EventHandler`): Netty thread. Extract chunk coords + zeroed-sky bool from
  `ChunkDataS2CPacket`/`LightUpdateS2CPacket` via `LightClassifier`, then `mc.execute(...)`.
  `GameJoinS2CPacket` ⇒ clear signals on client thread.
- `BlockUpdateEvent`: client thread. Skip y>=62 and `BlockChangeFilter.isNoise`. Natural → TICK_CHANGE (2.0),
  else BLOCK_CHANGE (1.6) into `SignalBook`.
- `TickEvent` POST, every 5th tick: frozen sweep (`PathAwareEntity`, not shulker/vehicle/passenger/sleeping),
  drop passed chunks (Chebyshev <= ringStart(sim,0)-1), rebuild shown sets, prune <0.05.
- `Render3DEvent`: `ChunkOverlay.draw(bases, baseColor, partialTick)` + `ChunkAreas.drawTracers(..., 63.0, fullAlpha)`;
  suspects identically with suspect color. Frozen chunks demote base→suspect.

## Settings
Render, Tracers (bools), Base Color (-2516480), Suspect Color (-5766),
Min Score (8, 1..40 step1; suspect >= min*0.5), Memory s (45, 5..120 step5), Notifications (usesNotifications).

## Acceptance
`gradlew build` green; EngineTest green; module chat names coords + score + signal summary on new bases (60 s cooldown);
bases only render for loaded chunks (`LevelUtil.isLoaded`).
