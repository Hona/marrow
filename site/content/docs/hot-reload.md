---
title: Live reload on save
description: Edit code, press save, and reload mod logic live via marrow dev without closing Minecraft. Crashing mods are quarantined automatically.
---

Neither Fabric nor NeoForge ships a built-in save-to-reload mod loader workflow: both rely on IDE debugger hotswapping for code and manual vanilla reloads for assets and data. Marrow builds it straight in. `marrow dev` watches your mod folder, rebuilds the mod, and swaps its logic live while your world stays open. In unpublished singleplayer with `-Dmarrow.dev=true`, live single-mod `.clot` loads can also append new blocks, items, entities, status effects, sounds, particles, and creative tabs in `APPEND_ONLY` mode without restarting; incompatible changes to existing registry entries (such as block `state_bits`, or status effect and particle definitions) and conflicts with vanilla entries still report `needs_restart`.

## 1. Start the watcher {#run-dev}

Launch Minecraft with `--agent` and a pack that contains your mod, then point `marrow dev` at your mod folder and game folder. It asks the game which slot the mod runs in. If the pack fuses several mods into one library, point it at the folder you fused, because they reload together. Live E2E reload timing benchmarks are pending.

```sh title=Terminal
marrow fuse --compile coords --mc 26.4.1 -o pack.clot
marrow dev coords --game-dir ./run
```

By default, `marrow dev` listens for native OS file-watch events (`ReadDirectoryChangesW` on Windows, `inotify` on Linux, and `FSEvents` on macOS) with a 25 ms debounce window (capped at 250 ms during a continuous burst). While idle, it wakes once per second only to check runtime trap logs and performs zero directory `stat` walks. Dot-prefixed entries (such as `.git`, `.marrow`, and `.blood`), plus `build` and `target` outside `assets/` and `data/`, are ignored before triggering a scan, and every change still runs the same deterministic snapshot diff.

Pass `--poll` to force directory polling every `--poll-ms` (default 200 ms, minimum 20 ms), for example on a network filesystem that does not deliver watch events. If native watching cannot start or fails at runtime (such as hitting the Linux `inotify` watch limit), `marrow dev` prints a single warning to `stderr` and falls back to polling every `--poll-ms`, keeping `--json` `stdout` strictly valid JSON. Run `marrow bench --watch` to measure local save-to-detect latency (native watch vs. 200 ms polling); live end-to-end Minecraft reload timing remains pending.

```sh title=Terminal
marrow dev coords --game-dir ./run --poll --poll-ms 200
marrow bench --watch --json
```

## 2. What happens when you save {#how-swap}

:::steps
1. **Compile the mod**

   `dev`, `build` and `fuse --compile` share one compiler path, so you reload what you will ship. A compile error is printed and the game keeps the previous build.

2. **Load it next to the running one**

   Marrow copies the library to a versioned filename, so Windows never hits a file lock, and checks it. It may use fewer services than its pack was granted, never more.

3. **Rehearse on a copy**

   The old build saves its state via `SERIALIZE`. The new one runs `INIT`, then receives those exact bytes via `DESERIALIZE`, all on a copy of everything a mod can reach. If any step up to here fails, the copy is thrown away and the old build keeps running with its ports, meshes and chunks as they were. The reason appears in the `marrow dev` output, in `GET /logs` and in the `mod_reload` reply (`409`), after `the previous module keeps running`. The copy clones only the currently allocated chunk-mirror buffers (not the full cap), so a large area makes a short pause. The mirror starts at 64 section slots and grows lazily up to 131,072 sections on clients and singleplayer (524,288 on dedicated servers, configurable in `1024..2097152` with `-Dmarrow.chunk_mirror.max_sections=<N>`), storing uniform block-state, light, biome, and opacity planes with zero page bytes and mixed block-state sections in 4-bit (up to 16 states) or 8-bit (up to 256 states) palette pages before falling back to dense `u32` pages. Before paletted storage and the 131,072 cap, copying measured about 33 ms and 66 MB for 4,096 sections and about 160 ms and 322 MB for 16,384 sections (runtime without the game, arm64 Linux); updated reload-pause timings for paletted storage and larger views are pending.

4. **Restart the mod**

   Then the old build shuts down and the new one starts for real, in the order you get when you quit the game and start it again. If the new one fails only now, the reply is `409` too, but it says `the mod is stopped`. The library of the old build stays in memory until the game exits, because unloading it would crash threads that ran it.
:::

## 3. Reload textures, models, sounds, lang, and data files {#assets}

`marrow dev` also watches `assets/` and `data/` alongside `.blood` files (skipping symlinks, dot-prefixed entries, editor temp files, and unsafe paths). Multi-file saves are briefly debounced so a batch triggers one reload.

- **Client assets (`assets/<ns>/...`):** Changed files are staged under `<game-dir>/.marrow/dev/assets/` (up to 16 MiB per file and 64 MiB total) and sent to the authenticated `POST /assets/reload` endpoint. The running client installs them as in-memory overrides on top of the mounted `.clot` (without modifying the `.clot` on disk) and triggers `Minecraft.reloadResourcePacks()` (the same reload as F3+T). Deleting a file removes its dev override, restoring the underlying `.clot` file or hiding a file that was only added during the session.
- **Server data (`data/<ns>/...`):** In an unpublished local singleplayer world launched with `-Dmarrow.dev=true`, reloadable datapack files are staged under `<game-dir>/.marrow/dev/data/` (up to 16 MiB per file and 64 MiB total) and sent to the authenticated, dev-gated `POST /data/reload` endpoint. The host installs them as in-memory overrides on top of the mounted `.clot` (without modifying the `.clot` on disk), runs `IntegratedServer.reloadResources(...)` asynchronously, and re-sends the command tree with `Commands.sendCommands`. Deleting a file removes its dev override, restoring the underlying `.clot` entry or hiding a file added during the session.
  - **Live-reloadable `data/` paths (Minecraft 26.4.1 allowlist):** `recipe/*.json`, `advancement/*.json`, `loot_table/*.json`, `predicate/*.json`, `item_modifier/*.json`, `slot_source/*.json`, `context_float_provider/*.json`, `context_int_provider/*.json`, `tags/<registry>/*.json`, `function/*.mcfunction`, and `structure/*.nbt` / `.snbt` (including nested subdirectories).
  - **Restart-only `data/` paths:** World-load registries such as `worldgen/`, `marrow_worldgen/`, `dimension/`, `dimension_type/`, `enchantment/`, and `damage_type/`, plus loader-only or unrecognized `data/` directories, fail closed with `"reloaded": false`, a clear `reason`, and their paths in `needs_restart`.
  - **Gate and mixed batches:** When `-Dmarrow.dev=true` is not set, on a remote server, on a LAN-published world, on the title screen, or on a dedicated server, `POST /data/reload` refuses with `403` and a clear `reason` (and local dev `data/` overrides are cleared when joining a remote server). When `assets/` and `data/` change together, `assets/` still reloads (`"assets_reloaded": true`) while any refused or restart-only `data/` paths are listed in `needs_restart`.
  - **Offline edits and restarts (`#503`):** Reloadable `data/` edits made while the game is closed or before a restart are tracked alongside `assets/` and replayed to the new session (restart-only `data/` paths are not replayed). If a replay arrives while the game is still on the title screen, `POST /data/reload` replies `local_singleplayer_required` and keeps the `data/` edit unsynced until the next save or session in an unpublished singleplayer world.
- **Broken assets and data (`failed`):** Before swapping an override in, the host checks `.json` and `.mcmeta` files for valid UTF-8 and strict JSON syntax (plus a root object for `.mcmeta`, `models/`, `blockstates/`, `items/`, `lang/`, `sounds.json`, `font/`, `atlases/`, `particles/`, `equipment/`, `post_effect/`, `recipe/`, `advancement/`, `loot_table/`, and `tags/`, primitive values in `lang/*.json`, and a `values` array in `tags/`), checks `.mcfunction` and `.snbt` files for valid UTF-8, checks `data/` paths for lowercase `[a-z0-9_./-]` identifier characters, and checks `.png` files for a valid PNG signature, `IHDR` dimensions, chunk framing, `IDAT`, and `IEND`. A file that fails this check is rejected without overwriting the previous good override. During reload, the host also scans the new `logs/latest.log` slice for vanilla 26.4.1 load errors naming a changed file (including `Registry loading errors:`, tag, recipe, advancement, and function errors for `data/`), ignoring unrelated mods and unchanged files. If `IntegratedServer.reloadResources(...)` fails (or `VirtualPackV2` excludes a changed `data/` entry), the host restores the previous `data/` overrides so a broken file never poisons later reloads. In a mixed batch, valid files still reload (`"assets_reloaded": true` and/or `"data_reloaded": true`), while any broken file forces `"reloaded": false` and appears sorted and deduplicated in `"failed"` with a single-line `"reason"`. Fixable errors stay out of `"needs_restart"` (`[]` when no restart-only or unreloaded valid files remain), because saving a fixed file recovers without restarting.
- **Dedicated servers and offline runs:** If no game is running, the client is not ready, a file is rejected, or the target is a dedicated server, `marrow dev` reports `"reloaded": false` with a plain `reason`.
- **Machine-readable events (`--json`):** `marrow dev --json` prints one JSON object per line, including `{"event":"watching","dir":...,"poll_ms":200,"mode":"watch","debounce_ms":25}` (or `"mode":"poll"` when polling), `{"event":"building",...}` when a code build starts, `{"event":"assets","reloaded":true,"ms":...,"files":[...]}` after a clean asset and/or data reload, `{"event":"assets","reloaded":false,"assets_reloaded":false,"ms":...,"files":[...],"failed":[...],"reason":"...","needs_restart":[...]}` when one or more changed files could not be loaded (with `"assets_reloaded":true` when valid assets reloaded, and `"data_reloaded":true|false` when the batch included reloadable `data/` files), and `{"event":"assets","reloaded":false,"files":[...],"reason":"...","needs_restart":[...]}` when changed files could not be reloaded live (such as worldgen `data/` edits, missing `-Dmarrow.dev=true`, a remote or LAN-published world, an offline game, or a dedicated server).

## 4. Preserve state across reloads {#state}

A mod starts fresh after a reload unless its `marrow.blood` says `keeps_state: true`. Then it defines `on_state_save`, which returns up to 64 KiB, and `on_state_load`, which receives those bytes in the next build. Treat them as input from another version of your mod. In the example below, `on_client_tick` replaces the earlier `on_client_tick` from `coords/lib.blood` (Step 2 of the first mod guide) so the package does not hit `duplicate_definition`. Both end up behind the entry point that every mod library exports:

```c title="Module ABI"
// The one entry exported by every mod library
int64_t bmod_entry(uint64_t op, uint64_t a0, uint64_t a1);
// 0 = ABI_VER    1 = INIT         2 = SHUTDOWN   3 = DISPATCH
// 4 = SERIALIZE  5 = DESERIALIZE  6 = HOOKS_MASK 7 = EXPORT_VTBL
```

:::details Show a tick counter that survives reloads
```blood title=coords/state.blood
namespace coords

priv fn ticks() -> u64 needs { marrow.Core } {
    let h: u64 = marrow.Core.state_handle_get()
    match std.hot.try_box_claim<u64>(h) {
        .Claimed { value } => {
            let v: u64 = value
            let _: Option<u64> = std.hot.try_box_put<u64>(h, v)
            v
        },
        _ => 0u64,
    }
}

priv fn set_ticks(v: u64) needs { marrow.Core } {
    let old: u64 = marrow.Core.state_handle_get()
    if std.hot.try_box_new_shared<u64>(v) is .Ok(h) {
        marrow.Core.state_handle_set(h)
        let _: bool = std.hot.try_box_drop<u64>(old)
    }
}

/// Counts client ticks.
/// Replaces the earlier `on_client_tick` in `coords/lib.blood` (Step 2) to avoid `duplicate_definition`.
pub fn on_client_tick() -> bool needs { marrow.Core } {
    set_ticks(ticks() + 1u64)
    true
}

/// Returns the bytes the next build starts from.
pub fn on_state_save() -> Vec<u8> needs { marrow.Core } {
    let out: std.bytes.Bytes = std.bytes.Bytes.new()
    out.push_u64_le(ticks())
    out.into_vec()
}

/// Takes over the bytes of the previous build, whatever version it was.
pub fn on_state_load(raw: [u8]) needs { marrow.Core } {
    if raw.len() == 8u64 {
        set_ticks(std.bytes.load_u64_le(raw, 0u64))
    }
}
```
:::

## 5. What a reload keeps and removes {#what-stays}

What a mod sets up in the game belongs to the mod, not to one build of it. `on_init` runs twice per reload, first in the rehearsal, and only the second run counts. The rehearsal starts without the mod's ports, and what it sends reaches nobody.

| What | After a good reload |
|---|---|
| Ports | A port that the old build leaves registered and the new one registers again in `on_init` or `on_state_load` keeps what it holds, up to its capacity, so do not fill it again. If your mod saves the contents itself, unregister the port in `on_shutdown`: it then starts empty and `on_init` can fill it. The mod's other ports are removed. |
| Meshes, textures, forced chunks | Marrow does not track which mod owns them. Release them in `on_shutdown`, or they stay until the game exits. |
| Open screen | Stays open unless `on_shutdown` closes it. |
| Saved blobs and settings | Kept. The new build reads what the old one saved in `on_shutdown`. |
| State handle | Starts at `0`. Carry memory over with `on_state_save`. |

> [!WARNING] What a failed reload cannot undo
> `on_state_save` runs in the build that keeps running, so it should only read. `on_shutdown` runs after it: do not give the player items back there that you also put in the saved state. A build that passes the rehearsal and then traps in the real `on_init` or `on_state_load` is quarantined, because the old build has already stopped. The mod is then stopped and its ports are gone. Saved blobs stay, and the state from `on_state_save` goes to the next build that starts, so save a fixed build to start the mod again. A trap in `on_shutdown` does not stop the reload: `GET /logs` gets a warning, and what the old build saves there may be missing.

## 6. The 3-in-60 trap firewall {#quarantine}

Every native call runs behind Blood's automatic trap boundary. An out-of-bounds index or failed `assert` never brings down the JVM or corrupts your world save.

> [!WARNING] 3 traps in 60 seconds pauses that mod slot
> On the first or second trap, Marrow records the report in `GET /logs` and finishes the frame normally. Three traps inside 60 seconds quarantine just that mod slot so your frame rate stays smooth. Fix the bug, hit save, and the next live reload brings the slot straight back online.

Each `GET /logs` entry includes `trap_msg` (non-empty for runtime traps) and `quarantined` (`true` when the entry moves a slot into quarantine). `marrow dev` (including `--json` `{"event":"trap",...}` output, which also includes `quarantined`) reports a trap only from those two fields, never by matching words inside `msg`.

## 7. Live `/mod` Workbench {#workbench}

Launch Minecraft with `-Dmarrow.dev=true` and type `/mod` in chat to open the native **Mod Workbench** screen (`0xFF01`, opened one tick after `ChatScreen` closes). It has two tabs: **Mods** (filter, inspect, reload, rollback, enable/disable, edit, and view the loaded-library budget) and **Build** (prompt box capped at `4,096 B` UTF-8, phase bar, and streaming log). Pressing `F1` keeps `0xFF01` visible so your cursor is never trapped. Pressing `Escape` blurs a focused text box first, then closes the screen on the second press.

`/mod` is strictly client-only and is never sent over the network. Mod-synthesized chat commands cannot invoke `/mod` or `/marrow`. Outside unpublished singleplayer with `-Dmarrow.dev=true` (including on remote servers), the Workbench is read-only and allows only `/mod`, `/mod list`, `/mod status`, and `/mod help`.

```text title="In-game chat"
/mod
/mod list | status | help
/mod allow [on|off]
/mod new <prompt>
/mod edit <id> <prompt>
/mod reload [id]
/mod load <rel.clot|id>
/mod rollback <id> [rev]
/mod unload <id>
/mod enable <id> | disable <id>
/mod cancel [job_id]
```

### Start the companion runner {#workbench-runner}

To keep process-spawning and environment access out of the runtime, builds and agent runs execute in a separate companion process that polls `<game-dir>/.marrow/control.json` over authenticated loopback HTTP:

```sh title=Terminal
marrow dev --workbench --game-dir ./run --agent opencode
```

| Flag / env | Purpose |
|---|---|
| `--agent <bin\|opencode\|none>` | Agent runner to invoke (falls back to `MARROW_MOD_AGENT`, then `opencode` on `PATH`). |
| `--agent-arg <tok>` | Extra argv token (repeatable; or set `MARROW_MOD_AGENT_ARGS` to a JSON string array). Supports whole-token `{mod_dir}`, `{prompt_file}`, `{guide_file}`, `{mode}`, and `{mod_id}`. |
| `--sdk <dir>`, `--db <dir>` | SDK root and persistent Blood store directory. |
| `--port <n>`, `--token-file <path>` | Override loopback port or token file from `control.json`. |
| `--max-retries <0..5>` | Retry count on check/compile failure (default `2`). |
| `--agent-timeout-sec <n>` | Per-run agent timeout in seconds (default `180`; alias `--timeout-s`). |
| `--verify-ticks <n>` | Ticks to watch `/logs` and `/bench` after loading (default `20`). |
| `--verify-shot` | Capture a verification screenshot after load. |
| `--allow-input-write` | Permit both `.InputWrite` and `.MenuWrite` in the sandbox check and `POST /pack/load` (`.Host`, `.Mic`, `.Files`, and OS host caps stay denied). |
| `--mock-agent <mode>`, `--mock-agent-run [mode\|dir]`, `--mock-fixture-dir <dir>` | Deterministic offline runner for local testing and E2E (no network or external agent). |
| `--once`, `--max-jobs <n>`, `--poll-ms <n>`, `--json` | Run-loop bounds, poll interval (default `500` ms), and JSON output. |

`marrow dev --workbench` spawns the configured external agent directly (argv-only, no shell interpolation, and **no OS filesystem sandbox**), with its working directory and prompt instructions scoped to `<game-dir>/.marrow/dev/<mod_id>/`. Before the first agent job in a session, click **Allow Agent** on the Build tab (or run `/mod allow on`) to give session-only consent to invoke that local agent. Marrow then validates the generated mod directory with `marrow check --sandbox` before compiling and loading it.

### Sandbox, `APPEND_ONLY` loads, and auto-rollback {#workbench-safety}

Each job moves through `queued -> scaffolding -> generating -> checking -> compiling -> loading -> verifying -> ready | failed | cancelled`:

- **Sandbox gate (`marrow check --sandbox`):** Before compiling, Marrow checks `package.blood` against a strict allowlist, always denies `.Host`, `.Mic`, and OS host capabilities (`.Fs`, `.NetRaw`, `.Process`), denies `.InputWrite` and `.MenuWrite` unless `--allow-input-write` is set, denies `.Files` by default (standalone `marrow check --sandbox` and `marrow fuse --sandbox` accept `--allow-files` to permit `.Files`, while `marrow dev --workbench` and `marrow sync --compile-source` always deny it), rejects symlinks and disallowed extensions, scans `.blood` tokens for forbidden syntax (`union`, `extern`, `@export`, `@c_fn`, `@intrinsic`, `@c_symbol`, `@indirect`, `@target_feature`, `@objc*`, `std.Unsafe`, `std.rt`, `std.ffi`, `std.os`, `std.sys`, `std.test.TrapChild`), and runs `blood` offline (`BLOOD_OFFLINE=1`, `BLOOD_TOOLCHAIN_AUTO=0`, `BLOOD_TOOLCHAIN=local`) with bounded timeouts (`60 s` check/build, `10 s` content exporter). This is defense in depth for local dev, not a substitute for a Wasm or OS sandbox on untrusted code.
- **`APPEND_ONLY` live content:** New mods and edits (such as the `examples/grapple` grappling hook example) compile to `<game-dir>/.marrow/dev/revs/<mod_id>/r<N>.clot` and load via `POST /pack/load`. Brand-new blocks, items, entities, status effects (`TBL_EFFECT`), sounds, particles (`TBL_PARTICLE`), and creative tabs append in place, while existing mods keep their in-memory `def_id`s, numeric IDs, and placed-block contents untouched.
- **Auto-rollback:** Marrow retains up to `8` revisions per mod. If an edited build traps during the `--verify-ticks` window, the companion rolls back automatically to the previous working revision. You can also roll back manually from the Mods tab or `/mod rollback`.
