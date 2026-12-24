---
title: Coming from Mixin
description: Replace fragile @Inject, @Redirect, @ModifyVariable, and @Accessor patches with 45 typed engine hooks, explicit capabilities, proxy classes, and per-mod trap isolation.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Mixin lets any mod rewrite any Minecraft method at launch. That power comes with a steep tax: `refmap.json` drift, `InjectionPoint` breakage on minor Minecraft releases, and two mods in a 300-mod pack fighting over the same `@Redirect`. In Marrow, **mods never patch bytecode**. One tiny host agent (`host/`) exposes 45 typed hooks, proxy classes, and a virtual pack backed by explicit, deny-by-default capabilities.

## At a glance

| In Mixin | In Marrow | Key difference |
|---|---|---|
| @Mixin + @Inject | 45 typed engine hooks (`hooks: [...]`) | Shared contract across all mods; `0.3 ns` skip when unused. |
| @Inject(..., cancellable = true) | `OUT_CANCEL_EVENT` on vetoable hooks | Supported on `BlockPlace`, `BlockBreak`, and `BlockInteract`. |
| @Redirect / @ModifyVariable | Typed overrides & runtime config | Use `Gpu.set_fov`, `Gpu.set_camera`, `World.player_set_move`, or `fog.rgba`. |
| @Accessor / @Invoker | `needs { ... }` + `caps: [...]` | Explicit, audited access through the 11 SDK v2 services (136 opcodes). |
| refmap.json | None | Mods never name an obfuscated or Mojang-mapped JVM class. |
| Custom Block/Item subclass | `MarrowProxyBlock` / `MarrowProxyItem` | Generated once at boot from your `MCNT` content table. |
| PackRepository injection | `VirtualPack` (`SECT_ASSET_VFS`) | Serves `assets/<ns>/...` and `data/<ns>/...` straight from `.clot`. |
| Crash taking down the JVM | 3-in-60 trap firewall | Quarantines only the failing mod slot; reload brings it back. |

## 1. The 45 typed engine hooks {#typed-hooks}

Marrow reserves a 64-bit `active_hooks_mask` in the shared 4,096-byte `HostFrame`, with **45 canonical hooks** assigned today (bits `0..44`) and 19 slots open for future canonical hooks. When no mod subscribes to a bit, Java does not even cross the native boundary. On `1.21.1` and `26.1.2`, **31 of 45** hooks are dispatched by the live host today (**33 of 45** on `1.7.10`); the remaining hooks run in `SimHost` only and are planned for `VLatest`.

| Category | Manifest hook variants (marrow.blood) | Live host status (1.21.1 / 26.1.2) |
|---|---|---|
| Lifecycle & ticks | `.Init`, `.Shutdown`, `.ClientTick`, `.ServerTick`, `.PlayerJoin`, `.PlayerLeave` | All 6 dispatched |
| Frame & rendering | `.FrameBegin`, `.WorldPost`, `.Hud2d`, `.FrameEnd`, `.Input`, `.Resize`, `.WorldRenderInstanced` | All 7 dispatched |
| Shader passes | `.WorldShadow`, `.WorldGbuffer`, `.WorldDeferred`, `.WorldTranslucent` | `.WorldGbuffer`, `.WorldDeferred` dispatched; `.WorldShadow`, `.WorldTranslucent` are `SimHost`-only today |
| World & blocks | `.RegisterContent`, `.BlockPlace`, `.BlockBreak`, `.BlockInteract`, `.ChunkLoad`, `.ChunkUnload`, `.WorldLoad`, `.WorldSave` | All 8 dispatched |
| Worldgen & portals | `.ChunkGen`, `.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, `.ChunkDecorate`, `.PortalIgnite` | All 6 `SimHost`-only on `1.21.1` / `26.1.2` (planned for `VLatest`; `.ChunkDecorate` is mapped on `1.7.10`) |
| Gameplay & I/O | `.EntityTick`, `.CombatDamage`, `.ItemAction`, `.EffectTick`, `.LootModify`, `.NetC2s`, `.NetS2c`, `.ConfigReload`, `.CommandExec` | `.CombatDamage`, `.ItemAction`, `.NetC2s`, `.NetS2c`, `.ConfigReload`, `.CommandExec` dispatched; `.EntityTick`, `.EffectTick`, `.LootModify` are `SimHost`-only today |
| Performance | `.VesselTerrainRebuild`, `.VesselTerrainDraw`, `.VesselEntityCull`, `.VesselHudCache`, `.VesselStateDedup` | `.VesselTerrainDraw`, `.VesselHudCache` dispatched; `.VesselTerrainRebuild`, `.VesselEntityCull`, `.VesselStateDedup` are `SimHost`-only on `1.21.1` / `26.1.2` (`.VesselTerrainRebuild` is mapped on `1.7.10`) |

> [!WARNING] SimHost-only hooks on 1.21.1 and 26.1.2
> When a manifest declares a hook that its target host does not dispatch yet, `marrow fuse` and `marrow check` emit a non-fatal warning naming the mod, hook list, and Minecraft version. Offline `SimHost` tests keep working, and new live host-hook wiring is directed to `VLatest` rather than `1.21.1` or `26.1.2`.

## 2. @Inject and cancellation {#inject-and-cancel}

Subscribe to `.BlockBreak`, `.BlockPlace`, or `.BlockInteract` in `marrow.blood` instead of targeting `ServerPlayerGameMode.destroyBlock` with a fragile `CallbackInfoReturnable`. Every mod subscribed to the hook runs in deterministic topological order with zero `MixinApplyError` risk.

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

/// Logs protected breaks in the .BlockBreak hook; host honors OUT_CANCEL_EVENT.
pub fn on_block_break(x: i32, y: i32, z: i32) -> u32 needs { marrow.Host } {
    if should_cancel_break(x, y, z) {
        marrow.Host.log(marrow.LogLevel.Warn, "blocked break at (${x}, ${y}, ${z})")
        return wire.OUT_CANCEL_EVENT
    }
    0u32
}
```
:::

## 3. @ModifyVariable and @Redirect: fog tint and camera {#fog-and-overrides}

Common render tweaks do not need a `@Redirect`. For fog color, Marrow's host hooks `FogRenderer.computeFogColor` (on `26.1.2`, obfuscated `ger.a` on `1.21.1`, and `EntityRenderer.updateFogColor` on `1.7.10`) once and blends the runtime `fog.rgba` override (`0` leaves vanilla fog untouched). For camera zoom or freecam, call `marrow.Gpu.set_fov` and `marrow.Gpu.set_camera`.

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
pub fn apply_optics(zooming: bool) -> str needs { marrow.Host, marrow.Gpu } {
    let scale: f32 = if zooming { 0.4f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
    marrow.Host.cfg("fog.rgba", "0")
}
```

## 4. @Accessor to explicit capabilities {#accessors-and-caps}

A Mixin `@Accessor` lets any mod silently poke private fields in `Minecraft` or `Player`. In Marrow, every function declares the exact services it reads or mutates in `needs { ... }`, and `marrow.blood` declares the matching engine `caps` (`.Render`, `.WorldRead`, `.WorldWrite`, `.Input`, `.Hud`, `.Assets`, `.Net`, `.Gen`, `.Machine`, `.Host`). Privileged OS capabilities (`.Fs`, `.NetRaw`, `.Process`) are never inherited through dependencies; only a user's root pack can grant them.

## 5. Proxy classes and VirtualPack {#proxies-and-virtualpack}

You do not need bytecode mixins to inject custom blocks, items, or assets into vanilla registries:

- `MarrowProxyBlock`, `MarrowProxyItem`, and `MarrowProxyBlockItem` are generated at boot by `ContentBridge` using Java 25's built-in `java.lang.classfile.ClassFile` (and by `ClassFilePatcher` on `1.7.10`) from your `MCNT` table. Multi-state blocks (`STATE_FACING`, `STATE_LIT`) register cleanly without a `BlockEntity`.
- `VirtualPack` attaches to vanilla's `PackRepository` and serves `assets/<ns>/...` and `data/<ns>/...` straight out of `SECT_ASSET_VFS` in your memory-mapped `.clot` image (`12.26 ns` lookup) with path-traversal guards.

## 6. Per-mod trap isolation {#trap-isolation}

When a Mixin throws inside a tick or render loop, the whole JVM crashes and stack traces tangle multiple mods together. Every Marrow mod call runs behind Blood's automatic trap boundary. One or two traps log a structured report to `GET /logs` and finish the frame. **Three traps inside 60 seconds** quarantine just that mod slot so the rest of the pack keeps running smoothly. Fix the bug, save, and `marrow dev` brings the slot right back online.

## 7. What if the hook you need does not exist yet? {#missing-hook}

> [!WARNING] Add one canonical hook instead of monkey-patching
> If your mod genuinely needs a Minecraft touchpoint outside the 45 existing hooks, do not bolt on an ad-hoc bytecode patch or third-party Mixin loader. Add **one** canonical hook to unified `host-core` under `host/src/` (`marrow-agent-core.jar`), assign the next free bit (`45..63`) in `packages/core/wire` and `packages/core/manifest`, and expose any payload through the 11-service capability-split SDK v2 (136 opcodes). Every mod gets the same conflict-free contract, and `host/` absorbs future Minecraft update churn once for everyone.
