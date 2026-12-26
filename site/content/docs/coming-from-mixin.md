---
title: Coming from Mixin
description: Replace fragile @Inject, @Redirect, @ModifyVariable, and @Accessor patches with 55 typed engine hooks, explicit capabilities, proxy classes, and per-mod trap isolation.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Mixin lets any mod rewrite any Minecraft method at launch. That power comes with a steep tax: `refmap.json` drift, `InjectionPoint` breakage on minor Minecraft releases, and two mods in a 300-mod pack fighting over the same `@Redirect`. In Marrow, **mods never patch bytecode**. One tiny host agent (`host/`) exposes 55 typed hooks, proxy classes, and a virtual pack backed by explicit, deny-by-default capabilities.

## At a glance

| In Mixin | In Marrow | Key difference |
|---|---|---|
| @Mixin + @Inject | 55 typed engine hooks (`hooks: [...]`) | Shared contract across all mods; `0.3 ns` skip when unused. |
| @Inject(..., cancellable = true) | `marrow.Core.cancel_event()` on vetoable hooks | Supported on `Input`, `BlockPlace`, `BlockBreak`, `BlockInteract`, `CommandExec`, `ClientCommand`, and `ScreenMouse`. |
| @Redirect / @ModifyVariable | Typed overrides & runtime config | Use `Gpu.set_fov`, `Gpu.set_camera`, `WorldWrite.player_set_move`, or `fog.rgba`. |
| @Accessor / @Invoker | `needs { ... }` + `caps: [...]` | Explicit, audited access through the 17 SDK v3 services (764 opcodes). |
| refmap.json | None | Mods never name an obfuscated or Mojang-mapped JVM class. |
| Custom Block/Item subclass | `MarrowBlock` / `MarrowItem` / `MarrowEntity` | Direct-compiled in `com.marrow.mc264`, registered from `MCNT` before freeze. |
| PackRepository injection | `VirtualPackV2` / `MarrowPackResources` | Serves `assets/<ns>/...` and `data/<ns>/...` straight from `.clot`. |
| Crash taking down the JVM | 3-in-60 trap firewall | Quarantines only the failing mod slot; reload brings it back. |

## 1. The 55 typed engine hooks {#typed-hooks}

Marrow reserves a 64-bit `active_hooks_mask` in the shared 4,096-byte `HostFrame`, with **56 canonical hooks** assigned today (bits `0..55`) and 8 slots open for future canonical hooks. When no mod subscribes to a bit, Java does not even cross the native boundary. Hooks not yet wired on the live `26.4.1` host run in `SimHost` only; `marrow check` and `marrow fuse` warn when a manifest declares an unwired hook.

| Category | Manifest hook variants (marrow.blood) | Live host status |
|---|---|---|
| Lifecycle & ticks | `.Init`, `.Shutdown`, `.ClientTick`, `.ServerTick`, `.PlayerJoin`, `.PlayerLeave` | All 6 dispatched |
| Frame & rendering | `.FrameBegin`, `.WorldPost`, `.Hud2d`, `.FrameEnd`, `.Input`, `.Resize`, `.WorldRenderInstanced` | All 7 dispatched (cancelling `.Input` keeps the press from vanilla Minecraft, while `Input.action_raw_down` still sees the physical hold in-world with no screen open) |
| Shader passes | `.WorldShadow`, `.WorldGbuffer`, `.WorldDeferred`, `.WorldTranslucent` | All 4 `SimHost`-only today |
| World & blocks | `.RegisterContent`, `.BlockPlace`, `.BlockBreak`, `.BlockInteract`, `.ChunkLoad`, `.ChunkUnload`, `.WorldLoad`, `.WorldSave` | `.BlockPlace` (Marrow and vanilla `BlockItem.place`, post-`setPlacedBy`; for Marrow blocks also `/setblock`, `/fill`, `/clone`, structures, pistons, and `WorldWrite.set_block`), `.BlockBreak`, `.BlockInteract`, `.ChunkLoad`, `.ChunkUnload`, `.WorldLoad`, `.WorldSave` dispatched; `.RegisterContent` is `SimHost`-only today |
| Worldgen & portals | `.ChunkGen`, `.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, `.ChunkDecorate`, `.PortalIgnite` | `.ChunkGen` and `.ChunkDecorate` dispatched; `.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, `.PortalIgnite` are `SimHost`-only today |
| Gameplay & I/O | `.EntityTick`, `.CombatDamage`, `.ItemAction`, `.EffectTick`, `.LootModify`, `.NetC2s`, `.NetS2c`, `.ConfigReload`, `.CommandExec`, `.ClientCommand`, `.ScreenMouse`, `.HudPhase`, `.XpOrb`, `.BlockAttack`, `.ItemTooltip`, `.LivingDeath`, `.EntityInteract`, `.DebugKey` | `.EntityTick`, `.CombatDamage`, `.ItemAction`, `.NetC2s`, `.NetS2c`, `.ConfigReload`, `.CommandExec`, `.ClientCommand`, `.ScreenMouse`, `.HudPhase`, `.XpOrb`, `.BlockAttack`, `.ItemTooltip`, `.LivingDeath`, `.EntityInteract`, `.DebugKey` dispatched; `.EffectTick`, `.LootModify` are `SimHost`-only today |
| Performance | `.TerrainRebuild`, `.TerrainDraw`, `.EntityCull`, `.HudCache`, `.StateDedup` (legacy `.Vessel*` aliases supported) | All 5 dispatched (activate 26.4.1 Renderpearl accelerators when subscribed) |
| Extended player lifecycle | `.PlayerDeath`, `.PlayerRespawn` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Both dispatched on `26.4.1` (server-only, require `.WorldRead`) |
| Extended entity lifecycle | `.EntityEvent` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, requires `.WorldWrite`) |
| Extended block lifecycle | `.BlockEvent` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, requires `.WorldWrite`; read `WorldWrite.block_event()` for `BEV_*`, including `BEV_OPEN_CHANGED` for non-click door, trapdoor, and fence gate open/close transitions) |
| Extended block interaction | `.BlockInteractCommitted` (dispatched via `BMOD_OP_EXT_HOOK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (server-only, post-accept, non-cancellable, requires `.WorldRead`) |
| Steady audio tick | `.AudioTick` (dispatched via `BMOD_OP_AUDIO_TICK`, 0 canonical `HOOK_*` bits) | Dispatched on `26.4.1` (client-only, own timer thread, default 20 ms) |

`.PlayerDeath` and `.PlayerRespawn` go in the same `hooks: [...]` list in `marrow.blood` and require `.WorldRead`. Unlike the 48 zero-argument canonical hooks, they receive a typed event directly: `pub fn on_player_death(ev: marrow.PlayerDeathEvent)` and `pub fn on_player_respawn(ev: marrow.PlayerRespawnEvent)`. `on_player_death` runs at the start of `ServerPlayer.die` before `dropAllDeathLoot` (so gravestone mods can inspect the full inventory) and exposes `player_id`, `dim`, `pos`, `damage_type_hash` (compare with `marrow.damage_type_hash("minecraft:...")`), `attacker`, `direct`, `is_direct`, `is_projectile`, and `keep_inventory`. `on_player_respawn` runs right before `PlayerList.respawn` returns and exposes `player_id`, `old_player_id`, `dim`, `from_dim`, `pos`, `alive` (`true` on End portal return, `false` after death), and `keep_inventory`. Test both offline with `marrow.sim_player_death` and `marrow.sim_player_respawn`.

`.EntityEvent` goes in the same `hooks: [...]` list in `marrow.blood`, requires `.WorldWrite`, and calls `pub fn on_entity_event()` on the server for `MarrowEntity` lifecycle events (vanilla entities are not hooked). Read `marrow.entity_event_kind(ev)` (`ENTITY_EVENT_HURT = 1`, `ENTITY_EVENT_DEATH = 2`, `ENTITY_EVENT_REMOVED = 3`, `ENTITY_EVENT_LOADED = 4`), `entity_event_entity(ev)`, and `entity_event_def_id(ev)` from `Core.event_context()`. On hurt and death, `Core.combat_info()` carries the full attacker and damage type hash; on hurt, it fires for every attempted hit (including hits during vanilla damage cooldown that vanilla ignores), `WorldWrite.set_damage_out` rewrites the amount, and `Core.cancel_event` cancels (zero damage still passes through vanilla hit and knockback). `EventContext.player_id` is the lower 32-bit ID of a real player attacker or `0` (never a local-player fallback, mob, or projectile ID). Totem-like saves skip death; `/kill` sends hurt, death, and removed once each; chunk unload and dimension change do not send removed; `/summon` with NBT, `/data merge`, and dimension travel do not send loaded. Damage queued by a handler runs after the current hit in the enclosing server command drain, capped at 16 per drain (excess dropped with `ENTITY_EVENT_DAMAGE_LIMIT`). Test offline with `entity_event_context` and `sim_raise_entity_event`.

`.BlockInteractCommitted` goes in the same `hooks: [...]` list in `marrow.blood`, requires `.WorldRead`, and calls `pub fn on_block_interact_committed()` on the server. It fires only after every `.BlockInteract` pre-hook allowed the click and the block's `useItemOn` or `useWithoutItem` accepted it (`InteractionResult.consumesAction() == true`), such as opening a wooden door, trapdoor, or fence gate, using a chest, or using an item on a flower pot or cauldron. It does not fire when a mod cancels `.BlockInteract`, when vanilla refuses the click (for example an iron door or plain stone), in Spectator mode, or on sneak-clicks that skip the block and only run `ItemStack.useOn` (such as placing a block). Existing `.BlockInteract` mods are never called a second time. Note that in vanilla `26.4.1`, `ChestBlock.useWithoutItem` returns `SUCCESS` even when a chest is blocked, and plain `MarrowBlock` only returns `SUCCESS_SERVER` when a `.BlockInteract` handler cancels or consumes the click (while `MarrowBlockBases` doors, trapdoors, fence gates, buttons, and flower pots run their vanilla base and do fire when uncancelled). Before calling handlers, Marrow marks a changed section dirty and flushes the server chunk mirror so `WorldRead.get_block` sees the post-click state (for example `open=true`). `Core.event_context()` carries `hook_id == HOOK_ID_BLOCK_INTERACT_COMMITTED` (`1019`), `EV_FLAG_COMMITTED`, the clicked `block_hash`, and the pre-click held `item_hash`/`meta_id`; `Core.event_hit()` returns the sub-block hit; and `Core.cancel_event()` is a no-op. Test offline with `marrow.block_interact_committed_event_context` and `marrow.sim_raise_block_interact_committed`.

`.ItemAction` is sent on the server when a player uses an item that a mod registered, or uses a mod entity. Vanilla items, such as a snowball, do not trigger it. A use on a block that no mod handles is sent a second time as a use in the air, with `face` `255`, `block_state_id` `0`, and the block position of the player.

> [!WARNING] SimHost-only hooks on 26.4.1
> When a manifest declares a hook that its target host does not dispatch yet, `marrow fuse` and `marrow check` emit a non-fatal warning naming the mod, hook list, and Minecraft version. Offline `SimHost` tests keep working, and all new live host-hook wiring targets the `latest` track (`26.4.1`).

## 2. @Inject and cancellation {#inject-and-cancel}

Subscribe to `.BlockBreak`, `.BlockPlace`, or `.BlockInteract` in `marrow.blood` instead of targeting `ServerPlayerGameMode.destroyBlock` with a fragile `CallbackInfoReturnable`. Every mod subscribed to the hook runs in deterministic topological order with zero `MixinApplyError` risk. To react to a block click only after every `.BlockInteract` mod allowed it and vanilla accepted it (for example opening the other half of a double door), subscribe to `.BlockInteractCommitted` instead.

:::compare
```java label=Mixin
@Mixin(ServerPlayerGameMode.class)
public class ProtectMixin {
    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void onBreak(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (pos.getY() < 0 && pos.getX() == 0 && pos.getZ() == 0) {
            cir.setReturnValue(false);
        }
    }
}
```

```blood label=Marrow
namespace protect

/// Returns true when the block coordinate is protected from breaking.
pub fn should_cancel_break(x: i32, y: i32, z: i32) -> bool {
    y < 0i32 && x == 0i32 && z == 0i32
}

/// Cancels protected breaks in the zero-argument .BlockBreak hook.
pub fn on_block_break() needs { marrow.Core } {
    let ev: marrow.EventContext = marrow.Core.event_context()
    if should_cancel_break(ev.x, ev.y, ev.z) {
        marrow.Core.log(marrow.LogLevel.Warn, "blocked break at (${ev.x}, ${ev.y}, ${ev.z})")
        marrow.Core.cancel_event()
    }
}
```
:::

## 3. @ModifyVariable and @Redirect: fog tint and camera {#fog-and-overrides}

Common render tweaks do not need a `@Redirect`. For fog color, Marrow exposes the runtime `fog.rgba` override (`0` leaves vanilla fog untouched) without mods naming any `FogRenderer` method. For camera zoom or freecam, call `marrow.Gpu.set_fov` and `marrow.Gpu.set_camera`.

:::compare
```java label=Mixin
@Mixin(FogRenderer.class)
public class FogMixin {
    @Inject(method = "computeFogColor", at = @At("RETURN"))
    private static void tintFog(CallbackInfo ci) {
        RenderSystem.setShaderFogColor(0.56f, 0.18f, 0.10f);
    }
}
```

```sh label=Marrow title="POST /config"
# Set a deep ember fog tint via the loopback agent (or marrow_set_config).
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod).
# Pass "0" to restore vanilla fog; FogRenderer fast-paths when alpha is 0.
curl -sf -X POST "http://127.0.0.1:$PORT/config" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"key":"fog.rgba","value":"0x8F2D1AFF"}'
```
:::

```blood title="In Marrow (Blood): read fog.rgba and adjust FOV without Mixin"
namespace optic

/// Reads the active fog override and sets a 2.5x zoom FOV scale.
pub fn apply_optics(zooming: bool) -> str needs { marrow.Core, marrow.Gpu } {
    let scale: f32 = if zooming { 0.4f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
    marrow.Core.cfg_get_str("fog.rgba", "0")
}
```

## 4. @Accessor to explicit capabilities {#accessors-and-caps}

A Mixin `@Accessor` lets any mod silently poke private fields in `Minecraft` or `Player`. In Marrow, every function declares the exact services it reads or mutates in `needs { ... }`, and `marrow.blood` declares the matching engine `caps` (`.Render`, `.WorldRead`, `.WorldWrite`, `.Input`, `.Hud`, `.Assets`, `.Net`, `.Gen`, `.Machine`, `.Host`, `.InputWrite`, `.MenuWrite`, `.Save`, `.Audio`, `.Mic`, `.Files`, `.Cache`). Privileged OS capabilities (`.Fs`, `.NetRaw`, `.Process`) are never inherited through dependencies; only a user's root pack can grant them.

## 5. Proxy classes and VirtualPack {#proxies-and-virtualpack}

You do not need bytecode mixins to inject custom blocks, items, or assets into vanilla registries:

- `MarrowBlock`, `MarrowItem`, `MarrowBlockItem`, and `MarrowEntity` are direct-compiled typed classes in `com.marrow.mc264`, registered before registry freeze from your `MCNT` table (including `Block.BLOCK_STATE_REGISTRY` and `Item.BY_BLOCK`) without a `BlockEntity`.
- `VirtualPackV2` (wrapped by `MarrowPackResources`) attaches to vanilla's `PackRepository` and serves `assets/<ns>/...` and `data/<ns>/...` straight out of `SECT_ASSET_VFS` in your memory-mapped `.clot` image (`12.26 ns` lookup) with path-traversal guards.

## 6. Per-mod trap isolation {#trap-isolation}

When a Mixin throws inside a tick or render loop, the whole JVM crashes and stack traces tangle multiple mods together. Every Marrow mod call runs behind Blood's automatic trap boundary. One or two traps log a structured report to `GET /logs` and finish the frame. **Three traps inside 60 seconds** quarantine just that mod slot so the rest of the pack keeps running smoothly. Fix the bug, save, and `marrow dev` brings the slot right back online.

## 7. What if the hook you need does not exist yet? {#missing-hook}

> [!WARNING] Add one canonical hook instead of monkey-patching
> If your mod genuinely needs a Minecraft touchpoint outside the 56 existing hooks, do not bolt on an ad-hoc bytecode patch or third-party Mixin loader. Add **one** canonical hook to unified `host-core` under `host/src/` (`marrow-agent-core.jar`), assign the next free bit (`56..63`) in `packages/core/wire` and `packages/core/manifest`, and expose any payload through the 17-service capability-split SDK v3 (764 opcodes). Every mod gets the same conflict-free contract, and `host/` absorbs future Minecraft update churn once for everyone.
