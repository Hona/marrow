---
title: Factory X-Ray & timeline
description: Inspect live PortBus flows through walls with F8, preview or simulate offline factory ticks, and rewind snapshots with /marrow timeline.
---

Marrow includes two built-in inspection and simulation tools powered by `PortBus` telemetry and the native runtime: **Factory X-Ray** and **Timeline / Catch-Up** (`0xFF02`). Both add zero overhead while idle.

## Factory X-Ray {#xray}

Press `F8` to toggle the through-wall `PortBus` overlay, and `Shift+F8` to cycle the active resource domain (`all`, `item`, `fluid`, `energy`, `chemical`).

- **Two-pass depth rendering:** Marrow draws occluded boxes and flow chevrons through walls using the reserved `PIPE_VFX_XRAY` (`0x4000_000B`) pipeline on both Vulkan and Metal 3, then draws unoccluded geometry sharply on top.
- **Endpoint states:** Ports and edges are colored by live state: flowing, starved (extract on empty), backstuffed (insert on full), idle, and quarantined. Mirrored vanilla containers (such as chests, furnaces, and composters) are included alongside modded machines.
- **HUD plate:** Shows port counts, active domain, and targeted block details under `GET /tree` IDs `mod:marrow/xray.plate`, `mod:marrow/xray.target`, and `mod:marrow/xray.mods`. Pressing `F1` hides the X-Ray HUD.

### Commands and config keys {#xray-controls}

Type `/marrow xray` in chat or send `marrow.xray.*` keys through `POST /config`:

```text title="In-game chat"
/marrow xray [on|off|toggle|cycle|all|item|fluid|energy|chemical|radius <8..128>|allow_all <on|off>]
```

| Config key | Values | Default |
|---|---|---|
| `marrow.xray` | `on`, `off`, `toggle`, `cycle`, `all`, `item`, `fluid`, `energy`, `chemical` (or `true`/`false`/`0`/`1`) | `off` |
| `marrow.xray.domain` | `all`, `item`, `fluid`, `energy`, `chemical` | `all` |
| `marrow.xray.radius` | `8..128` blocks (clamped to `8..48` by dedicated servers) | `48` |
| `marrow.xray.key` | GLFW key code | `297` (`F8`) |
| `marrow.xray.allow_all` | `on`/`off` (`1`/`0`), server-side | `off` |

### Multiplayer sync {#xray-mp}

On dedicated servers, clients subscribe over `marrow:xray` (`MXR1`). The server broadcasts bounded snapshots at **4 Hz** (every 5 server ticks), capped at `512` ports, `512` edges (`32,792 B`), and a `48`-block radius. When nobody is subscribed, the server does zero X-Ray work.

Non-operators receive a `DENIED` frame unless an operator runs `/marrow xray allow_all on`.

## Timeline, forecast, and offline catch-up {#timeline}

Open the built-in `0xFF02` screen by typing `/marrow timeline` in chat. It has two tabs: **Catch-Up** (presets `15m`, `1h`, `4h`, `max`, an `Exact` toggle, `Simulate`, `Preview`, `Apply`, `Skip`, `Cancel`, progress, and receipt) and **Timeline** (snapshot list, new snapshot, rewind, and forecast). Like the Mod Workbench (`0xFF01`), `0xFF02` stays visible under `F1` so it never traps your cursor. While either `0xFF01` or `0xFF02` is open, Marrow suppresses dynamic mod HUD overlays and screen-mouse hooks (such as JEI) and resumes them immediately when the modal closes.

### Commands {#timeline-commands}

```text title="In-game chat"
/marrow timeline
/marrow snapshot [label]
/marrow snapshots
/marrow rewind <id|latest|label>
/marrow forecast <1..576000> [max_ms] [--exact]
/marrow ff <1..576000|cancel> [max_ms] [--exact]
/marrow catchup [1..576000|preview|skip]
```

- **Forecast (dry run):** Runs synchronously with `SimCmdSink` in forecast mode. The `/marrow forecast` command defaults to a `2,000 ms` budget, the `0xFF02` UI and runtime sidecar default to `500 ms`, and `marrow bench --sim --forecast` uses `--max-ms` (default `5,000 ms`). Outbound commands are suppressed, `0` files are written during the forecast run, and mirror mutations roll back when it ends (mods whose save hook updates an embedded tick or counter may still flush on the normal deferred autosave).
- **Fast-forward and catch-up:** Runs time-sliced (`25 ms` default slice per tick, up to `576,000` ticks = 8 hours at 20 TPS). The `/marrow ff` and `/marrow catchup` commands default to a `30,000 ms` total budget; the `0xFF02` UI, runtime sidecar, and `marrow bench --sim` default to `5,000 ms`. `SimCmdSink` coalesces outbound commands and drains at most `512` records and `48 KiB` per step in dependency order so the `64 KiB` server command ring does not overflow.
- **Early exit:** Unless you enable `Exact` or pass `--exact`, simulation stops early after `1,200` consecutive quiet ticks (60 seconds of game time) with no `PortBus` generation change, `SimCmdSink` mutation, or `Core.note_sim_activity()` pulse. Mods with internal-only work (such as a standalone machine smelting a multi-item batch with no `PortBus` neighbor) should call `Core.note_sim_activity()` on real server-tick progress (an active recipe tick or completion, never unconditionally every tick). It is zero-allocation, needs no extra capability, is a no-op on client hooks, and never bypasses the requested tick count, the `576,000`-tick cap, or the `max_ms` budget. In live play on a server hook it only latches a per-session flag so singleplayer saves mark `timeline.bcfg` eligible for offline catch-up (dry-run forecasts never set it). `Save.mark_dirty()` stays excluded so mods that mark dirty every tick still exit early when idle. Enable `Exact` / `--exact` for mods that do not yet call `Core.note_sim_activity()` or bump `PortBus` within `1,200` ticks.
- **Snapshots, rewind, and singleplayer gate:** Keeps up to `32` in-memory snapshots (`64 MiB` cap). `/marrow rewind` accepts a numeric `id`, `latest`, or an exact `label` (picking the newest snapshot ID when labels are duplicated). Rewind automatically closes open mod screens while keeping `0xFF02` open. `/marrow snapshot`, `/marrow rewind`, `/marrow ff`, `/marrow ff cancel`, `/marrow catchup`, and `/marrow forecast` are **unpublished singleplayer only** (`Mc264TimelineSidecar.isSingleplayerAllowed` rejects dedicated and LAN-published servers, including for operators).

> [!NOTE] Vanilla terrain caveat
> Rewind restores Marrow mod save blobs, tracked `MarrowBlock` deltas (up to `16,384`), copy-on-write vanilla containers (up to `1,024` per snapshot), loaded dropped `ItemEntity`s across server levels (up to `4,096`, failing closed with `ITEM_ENTITY_OVERFLOW` on overflow), and player inventories and carried stacks; it does not roll back arbitrary vanilla terrain edits, mobs, or weather.

### `timeline.bcfg` {#timeline-bcfg}

On singleplayer saves (never on dedicated servers), Marrow atomically writes `<world>/data/marrow/timeline.bcfg`:

```text title=data/marrow/timeline.bcfg
schema = 1
last_saved_unix_ms = 1766620800000
last_server_tick = 24000
last_world_time = 24000
pack_hash = "<pack-hash>"
catchup_mode = "prompt"
max_ticks = 576000
has_sim_activity = false
```

Set `catchup_mode` (or pass `-Dmarrow.catchup.mode` / `marrow.catchup.mode`) to `prompt`, `auto`, or `off`. On save, Marrow sets `has_sim_activity = true` when the world has registered `PortBus` ports or a mod called `Core.note_sim_activity()` on a server hook during that session (outside dry-run forecasts); older schema `1` files without the key default to `false`. On load, Marrow skips automatic catch-up on clock skew (`now <= last_saved_unix_ms`), gaps under `60` seconds (`1,200` ticks), worlds with no server-tick mods, or worlds with neither `has_sim_activity = true` nor `PortBus` ports already registered on load. Manual `/marrow timeline` and `/marrow catchup <ticks>` stay available in any unpublished singleplayer world. If `pack_hash` changed, Marrow warns instead of simulating automatically, while still allowing manual `/marrow catchup`.

## Headless simulation with `marrow bench --sim` {#bench-sim}

Run the same fast-forward or forecast loop from the CLI without launching Minecraft. It loads your compiled runtime library and mounts one or more `.clot` archives directly:

```sh title=Terminal
# Dry-run forecast (zero disk writes)
marrow bench --sim --clot pack.clot --world ./saves/factory --ticks 12000 --forecast --json

# Time-sliced simulation and save-back
marrow bench --sim --clot pack.clot --world ./saves/factory --ticks 72000 --max-ms 5000 --slice-ms 25 --commit --out receipt.json
```

Pass `--dll <file>` to choose a specific runtime library (otherwise `MARROW_LIB` or a sibling library is used), and `--exact` to disable the `1,200`-tick quiet-window early exit. `--commit` requires `--world` and cannot be combined with `--forecast`.
