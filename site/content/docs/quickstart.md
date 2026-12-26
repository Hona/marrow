---
title: Quickstart
description: Install the Marrow CLI onto PATH, verify your setup, attach to vanilla Minecraft, and scaffold a tested mod in a minute.
---

Marrow targets the latest stable Minecraft Java Edition release: unmodified vanilla **Minecraft `26.4.1`** (JDK 25, FFM only), with no other mod loader, Gradle wrapper, or mapping cache. Players only need **JDK 25** (and PrismLauncher); mod authors building from source also need Blood `0.0.23` and Git. Marrow follows a two-track policy (`latest` plus one `lts` drop for fixes starting at `27.1`; see [VERSIONING.md](https://github.com/MarrowMC/marrow/blob/main/site/docs/specs/VERSIONING.md)). Earlier multi-version support for `1.7.10`, `1.21.1`, and `26.1.2` (Java 8, JNI, and `MVMAP`) is no longer supported and is archived on [`archive/legacy-multi-version`](https://github.com/MarrowMC/marrow/tree/archive/legacy-multi-version).

## 1. Install the CLI {#install-cli}

Run the installer for your platform. By default it downloads the latest SHA-256-verified `stable` GitHub Release (CLI, native runtime, `marrow-agent-core.jar` with `26.4.1` hooks bundled, and SDK) into a side-by-side `runtimes/<version>/` directory and updates your default `marrow` in `~/.local/bin`. Pin a version with `MARROW_VERSION=v0.3.14` (or `--version`), skip changing the default with `MARROW_NO_DEFAULT=1`, or opt into building `main` from source with `MARROW_CHANNEL=nightly`.

:::tabs
```sh label=Windows
irm https://marrowmc.com/install.ps1 | iex
```

```sh label="macOS / Linux"
curl -fsSL https://marrowmc.com/install.sh | sh
```
:::

:::details Build manually from source
```sh title=Terminal
git clone https://github.com/MarrowMC/marrow.git
cd marrow
blood build cli.main -o ~/.local/bin/marrow --opt=2
```
:::

## 2. Verify your environment {#doctor}

Run `marrow doctor` to confirm that `blood`, JDK 25, compiled host artifacts, and any running `--agent` instance are healthy. Add `--json` when scripting checks in CI.

```sh title=Terminal
marrow doctor
```

## 3. Attach to standalone vanilla Minecraft {#attach}

Point `marrow install --prism` at a vanilla Minecraft `26.4.1` PrismLauncher instance directory (or pass `--prism 26.4.1 --create` to create one with LWJGL `3.4.3-mojang`). It wires a single `-javaagent:` pointing at `marrow-agent-core.jar` with `-Xss8m` (and on macOS stages `libmarrow_metal.dylib` with `-Dmarrow.metal.dylib=`, overridable via `--metal-dylib`), leaving your game JARs and saves untouched. Pass `--build-pack`, `--assets-from`, and `--shaderpacks` to fuse mods, import upstream assets, and stage shaderpacks in one step (add `--dry-run` to preview first).

```sh title="MC 26.4.1"
marrow install --prism /path/to/instance --mc 26.4.1 --dry-run
marrow install --prism /path/to/instance --mc 26.4.1 --build-pack ./mods --assets-from ./jars --shaderpacks ./shaderpacks
```

### On a dedicated server {#dedicated-server}

Add the agent to the usual command. The server jar stays as Mojang ships it. Joining Marrow clients can sync registry-attested and data-only `.clot` packs automatically during login without restarting (see [Server pack sync](server-sync.md)). Use `marrow.dll` on Windows or `libmarrow.dylib` on macOS for `-Dmarrow.dll`.

```sh title=Terminal
java -Xss8m --enable-native-access=ALL-UNNAMED -javaagent:marrow-agent-core.jar \
  -Dmarrow.server=true -Dmarrow.mc=26.4.1 -Dmarrow.dll=libmarrow.so -Dmarrow.clot=pack.clot \
  -jar server.jar nogui
```

In a server folder (one with `mods/`, `server.jar`, `server.properties`, or `eula.txt`), `marrow play <pack> --instance .`, `marrow add`, `marrow sync`, and `marrow update --apply` atomically stage verified `<id>.clot` files into `mods/` (keeping other locked and unmanaged files on `add`, `sync`, and `update --apply`) and print the full `-Dmarrow.clot=` line to pass when you restart.

Dedicated servers default to a grow-on-demand chunk mirror cap of `524,288` sections (about 49 spread-out Overworld players at view distance 10). Large servers can raise or lower it with `-Dmarrow.chunk_mirror.max_sections=<1024..2097152>`.

## 4. Scaffold, test, and fuse a mod {#scaffold}

Create a starter mod with `marrow new`, test it directly in memory with `SimHost` and `@budget(max_heap_allocs: 0)` (no Minecraft launch required), and compile it into a BLAKE3-verified `.clot` image. Both `marrow test` and `marrow fuse --compile` work out-of-tree by passing `--sdk <dir>` or setting `MARROW_SDK` (they also check `$LOCALAPPDATA\marrow\sdk` on Windows, `$HOME/.local/share/marrow/sdk` on macOS/Linux, or an enclosing workspace checkout).

```sh title=Terminal
marrow new compass-hud --ui
marrow test compass-hud --sdk /path/to/marrow
marrow fuse --compile compass-hud -o pack.clot --mc 26.4.1 --sdk /path/to/marrow
marrow inspect pack.clot --json
```

Without `--db` (or `BLOOD_DB` / `BLOOD_SLOT`), `marrow test`, `marrow build`, `marrow check --blood`, and `marrow fuse --compile` keep one Blood store per mod folder under `<MARROW_HOME>/cache/blood-db/<hash>` so repeat runs skip recompiling the SDK. Each store is keyed by the canonical mod path, `blood --version`, Marrow version, `SDK_SCHEMA_HASH`, and SDK root, and locked for the run; a concurrent run falls back to a temporary store cleaned up on exit. Unlocked stores unused for more than 14 days, and the oldest unlocked stores above 4 GiB, are pruned automatically. Pass `--clean` to reset that mod's cached store before running (refused with `--db`, `--slot`, `BLOOD_DB`, `BLOOD_SLOT`, or while locked).

:::files
- `compass-hud/`
  - `marrow.blood` Mod manifest (id, side, Minecraft versions, caps, hooks)
  - `package.blood` Blood package descriptor (`caps: []`, `unloaded: ["marrow.blood"]`)
  - `lib.blood` SDK v3 0-arg `needs { marrow.Core, ... }` entry hooks
  - `tests.blood` In-memory `SimHost` test with `@budget(max_heap_allocs: 0)`
:::

## 5. Capture a first frame headlessly {#verify-headless}

When you launch Minecraft with `--agent --headless`, `marrow drive` can open your HUD, advance an exact number of frames, and save a PNG without stealing focus from your editor.


## All 50 CLI commands {#commands}

Everything ships in one native binary. Pass `-h` or `--help` to view flags, or `-V` for the version.

| Command | What it does |
|---|---|
| marrow new \<mod-id> | Scaffolds a starter Blood mod (`--dir`, `--ui`, `--gpu`, `--world` or `--sim`, `--json`). |
| marrow check \[root\] | Verifies the strict `Tier 0..7` DAG, mod manifests, hook capabilities, and own-namespace `assets/` and `data/` references (blockstates, `items/`, models, `#name` texture variables, `sounds.json`, recipes, loot tables, tags, and `lang/en_us.json`, plus `asset_refs.unreferenced` in `--json`). Supports `--assets-dir` (repeatable), `--blood` (with `--db`, `--clean`), `--strict-wiring`, `--sandbox`, `--allow-input-write`, `--allow-files`, and `--json`. |
| marrow test \[dir\] | Runs `blood test` using a cached, locked per-mod Blood store under `<MARROW_HOME>/cache/blood-db/` (temp fallback when locked; override with `--db`, `--slot`, `BLOOD_DB`, or `BLOOD_SLOT`; reset with `--clean`) and auto-stages the SDK (`--sdk` / `MARROW_SDK`). Does not copy `assets/` or `data/` into the staged workspace; use `marrow check` to validate those files. |
| marrow prop | Runs all 9 deterministic property-based test suites (`900/900` checks across `pack`, `manifest`, `image`, `video`, `launcher`, `zip`, `wire`, `text`, `storage`; `--seed`, `--cases`, `--json`). |
| marrow fuzz | Black-box `.clot` item conservation and dupe fuzzer over a headless in-process host with fault injection, 3-pass `ddmin` shrinking, and cold-worker replay (`--clot`, `--dll`, `--seed`, `--runs`, `--steps`, `--fault-rate`, `--blocks`, `--oracle`, `--no-shrink`, `--replay`, `--out-repro`, `--max-episodes-per-proc`, `--timeout-ms`, `--self-test`, `--json`). |
| marrow abi-gen | Emits or `--check`s Blood, Java, and SDK v3 opcode ABI files from `wire` schema (`--out-blood`, `--out-java`, `--out-manifest`, `--out-sdk-opcodes`). |
| marrow build-host | Builds the JDK 25 FFM-only `host-core` Java host JARs (`marrow-agent-core.jar` and `marrow-bridge-core.jar`; `--out-dir`, `--root`). |
| marrow build \<dir> | Compiles one mod, or a folder of mods, into the same `.bmod` library that `fuse --compile` packs (`--dev\|--release`, `-o`, `--sdk`, `--db`, `--clean`, `--allow-host-caps`, `--json`). |
| marrow fuse \<dir> | Packs or `--compile`s a single mod or parent mods folder into `.clot` plus `marrow.lock` v2 and `generated_dispatch.blood`. A pack is for one Minecraft version: `--mc`, or the newest one every mod lists in `mc:` when you leave it out (printed as `mc:`, and `mc` in `--json`). Defaults to `--release`, auto-harvests `MCNT` (`--no-export-content` never runs mod content exporters; it strictly validates and merges each mod's pre-exported data-only `content.mcnt` plus static `marrow.blood` `keybinds`, and warns if a mod defines an exporter with no `content.mcnt`), merges overlapping `data/<ns>/tags/**/*.json` files, auto-embeds the built-in `c:*` tags when `marrow.blood` sets `include_c_tags: true`, `import.bcfg` sets `include_c_tags = true`, or staged `data/` uses them, and accepts `--assets-dir`, `--assets-from`, `--merge-clot`, `--mc`, `--sdk`, `--db`, `--clean`, `--dev\|--release`, `--opt=0\|2`, `--sandbox`, `--allow-input-write`, `--allow-files`, `--allow-host-caps`, `--allow-external-deps` (off by default; allows missing non-`marrow/*`, non-self required `deps` for standalone `.clot` builds while preserving `deps` verbatim in `MCAT` and `marrow.lock`), `--include-c-tags`, `--timings`, `--json`. Unchanged compile/export phases are reused from the cache; set `MARROW_CACHE_DIR` to choose its folder, `MARROW_FUSE_CACHE=0` to disable it, or `MARROW_FUSE_CACHE_MAX_BYTES` to change the 1 GiB LRU cap. |
| marrow export-content \[mod-dir\] | Runs a mod's `register_content` (or `build_*_clot`) locally and writes a deterministic, canonical, strictly validated data-only `content.mcnt` file for `--no-export-content` builds, or verifies an existing one with `--check` (`-o`, `--check`, `--sdk`, `--db`, `--sandbox`, `--allow-input-write`, `--allow-files`, `--json`). |
| marrow inspect \<file> | Verifies BLAKE3-256 and inspects a `.clot` (add `--content` for `MCNT` table counts, extensions, and IDs), a standalone `content.mcnt`, or a `.marrow` archive (including embedded `content.mcnt` validation, table counts, and IDs) without running mod code (`--content`, `--json`). |
| marrow import-assets \<mod-dir> \<zip> | Imports what the mod's `import.bcfg` allows into `.clot` (`-o`, `--policy <import.bcfg>` instead of the folder, repeatable `--extra-jar`, `--compile-sections` / `--no-compile-sections` for `MTAG`/`MRC2`/`MMDL`/`MLOC2`, `--mc`, `--inspect`, `--json`). |
| marrow dev \<dir> | Watches files via native OS events (25 ms debounce; `--poll` for polling fallback), rebuilds on save, and reloads the mod in the running game (`--game-dir`, `--sdk`, `--db`, `--once`, `--poll`, `--poll-ms`, `--slot`, `--json`), or runs the live `/mod` Workbench companion with `--workbench` (`--agent`, `--agent-arg`, `--max-retries`, `--agent-timeout-sec`, `--verify-ticks`, `--verify-shot`, `--allow-input-write`, `--mock-agent`, `--mock-agent-run`, `--max-jobs`). |
| marrow install --prism \<dir\|ver> | Writes a standalone single-`-javaagent:` (`marrow-agent-core.jar`, `-Xss8m`) PrismLauncher patch (`--mc 26.4.1`, `--metal-dylib`, `--build-pack`, `--assets-from`, `--merge-clot`, `--shaderpacks`, `--sdk`, `--dry-run`). |
| marrow drive \<verb> | Controls a running `--agent` instance over loopback HTTP (`state`, `tree`, `act`, `wait`, `shot`, `bench` \[`GET /bench` emits `frame_min_us` and `frame_max_us` alongside percentiles\], `logs`, `cmd`, `look`, `goto`, `place`, `interact`). |
| marrow mcp | Starts the stdio JSON-RPC 2.0 MCP server (7 tools) for coding agents (`--game-dir`). |
| marrow skill | Prints the self-contained `SKILL.md` guide for agents. |
| marrow bench | Runs native fuse, mmap, SoA, trigram, and optional runtime dispatch benchmarks (`--mods`, `--nodes`, `--ticks`, `--warmup`, `--seed`, `--pack-dir`, `--runtime`, `--dispatch-iters`), `--watch` save-to-detect watcher latency (`--watch-iters`), or `--sim` offline headless `.clot` simulation (`--clot`, `--dll`, `--world`, `--ticks`, `--max-ms`, `--slice-ms`, `--exact`, `--forecast\|--commit`), with `--out` and `--json`. |
| marrow bench-ab | Runs the 3-machine A/B performance parity suite (`--list-arms`, `--dry-run`, `--check-idle`, `--summarize`, `--init-receipt`, `--run`, `--arms`, `--machine`, `--runs`, `--out`, `--json`). |
| marrow bench-all | Runs the full cross-platform benchmark harness (`--dry-run`, `--skip-java`, `--skip-fps`, `--skip-gen`, `--skip-marrow`, `--all-prism`, `--mods`, `--runs`, `--machine`, `--out-dir`, `--json`). |
| marrow audit-legacy \<dir> | Pure-Blood ZIP Central Directory scan of a legacy `mods/` folder (`--json`, `--verbose`). |
| marrow audit-mods --dir \<l>=\<p> | Audits mod JAR directories for loaders, Mixins, and jar-in-jar entries (`--out`, `--json`). |
| marrow diff-png \<a> \<b> | Compares two PNGs (MAE %, RMSE, 5x crimson diff) or prints `--info` (`--out-diff`, `--always-diff`, `--threshold`, `--threshold-pct`, `--json`). |
| marrow parity | Validates visual parity cases and diffs reference vs. actual PNGs (`--cases`, `--mod`, `--strict`, `--ref-dir`, `--actual-dir`, `--diff-dir`, `--max-mae-full`, `--max-mae-crop`, `--json`). |
| marrow mod-parity | Compares mod parity frames and packs against golden references (`--list`, `--compare`, `--check-missing`, `--prepare-capture`, `--compare-pack`, `--self-test`, `--mod`, `--strict`, `--json`). |
| marrow snapshot | Compares or updates a golden PNG snapshot directory (`--actual`, `--golden`, `--diff-dir`, `--update`, `--max-mae`, `--json`). |
| marrow sdk \<install\|path> | Installs transitive Marrow SDK packages (plus `sdk_manifest.json`) or prints the resolved SDK path (`--dest`, `--from`, `--json`). |
| marrow docs | Extracts `///` API docs (`--root`, `--symbol`, `--pkg`, `--out`, `--json`, `--site-schema`) or verifies snippets with `--verify`. |
| marrow arena-init | Creates a deterministic superflat arena world for `26.4.1` (default seed `0x6D6172726F77`). |
| marrow launch-plan | Resolves the PrismLauncher, LWJGL, `options.txt`, and silent audio launch plan for a version. |
| marrow capture-docs | Captures docs demo frames and clips and encodes them for the web (`--slug`, `--out`, `--list`). |
| marrow capture-site | Captures and encodes site media plan assets (`--all`, `--only`, `--list`, `--verify-plan`, `--dry-run`, `--agent-core`, `--record-audio`, `--out-dir`, `--plan`, `--self-test`, `--json`). |
| marrow encode-web \<in> -o \<out> | Encodes PNG, MP4, or `.mvid` captures into WebP or VP9 WebM (`--audio`, `--frame`, `--json`). |
| marrow gen-pack | Generates a deterministic 4-layer acyclic test pack (`--count`, `-o`, `--seed`, `--json`). |
| marrow gen-200-mods | Generates a deterministic heterogeneous 4-layer benchmark pack (`--out`, `--count`, `--seed`, `--dep-format`, `--clean`, `--json`). |
| marrow extract-baselines | Extracts read-only benchmark baseline receipts (`--out`, `--prism`, `--root`, `--dll <path>`, `--agent-jar <path>`, `--bridge-jar <path>`, `--preserve-marrow`). The artifact flags override `bundle_sizes.json` lookup paths for staged builds. |
| marrow e2e | Runs or validates pure-Blood live end-to-end scenario specs (`--scenario`, `--dir`, `--validate`, `--dry-run`, `--fail-fast`, `--control`, `--gamedir`, `--out-dir`, `--timeout-ms`, `--json`). |
| marrow record | Records headless VP9 WebM gameplay video from a scenario (`--scenario`, `--out`, `--contact-sheet`, `--audio`, `--fps`, `--crf`, `--max-bytes`, `--validate`, `--json`). |
| marrow mc-driver | Launches and drives headless vanilla Minecraft for versioned test runs (`--mc`, `--versions`, `--scenario`, `--prism`, `--world`, `--clot`, `--agent-jar`, `--agent-port`, `--fail-fast`, `--headless\|--no-headless`, `--dry-run`, `--json`). |
| marrow test-tiers | Runs the multi-tier verification test suite (`--tier <0\|1\|2\|3\|all>`, `--update-snapshots`, `--filter`, `--report`, `--versions`, `--mc`, `--seed`, `--cases`, `--dry-run`, `--json`). |
| marrow doctor | Checks `blood`, Java, compiled host artifacts, and agent health (`--game-dir`, `--json`). |
| marrow pack \[mod-dir\] | Packs a mod into a source `.marrow` layer (including root `LICENSE`, `NOTICE`, and `COPYING` files, plus a freshly exported canonical `content.mcnt` when the mod defines a content exporter) and an assets `.zip` layer, losslessly shrinking `.png`, `.json`, and `.mcmeta` asset entries by default without modifying source files (`-o`, `--no-shrink`, `--no-export-content`, `--sdk`, `--db`, `--json`). |
| marrow add \<id> | Plans or installs mods, such as `id` or `id@version`, plus required transitive `versions[].deps` (skipping `marrow/*` SDK packages, keeping compatible already-locked versions, and rejecting cycles or version conflicts), into the shared store. Unpinned installs pick the newest non-yanked release with a compatible `clot-<target>` layer for this host and Marrow, and report any skipped newer release; fails before writing `marrow.lock.json` when no compatible layer exists (source-only mods stay installable). When `--instance` is a PrismLauncher instance made by `marrow install`, also stages `<id>.clot` files and adds them to its launch settings; when `--instance` is a standalone directory with an existing `mods/` folder or a dedicated-server file (`server.jar`, `server.properties`, or `eula.txt`), atomically stages verified `<id>.clot` files into `mods/` (refusing symlinks and junctions) and prints the full `-Dmarrow.clot=` line. `sync` and `update --apply` do the same (`--instance`, `--plan`). |
| marrow play \<pack> | Plans or installs a pack's compatible prebuilt `.clot` layers (including any missing required transitive `versions[].deps`, ordered dependencies-first in `-Dmarrow.clot`, rejecting cycles or conflicts) into the shared store, stages `<id>.clot` files, and with `--prism` creates or updates a PrismLauncher `26.4.1` instance (`--instance`, `--prism`, `--prism-dir`, `--name`, `--agent-jar`, `--bridge-jar`, `--dll`, `--metal-dylib`, `--plan`). |
| marrow sync | Fetches missing layers pinned in `marrow.lock.json`, plans/applies a server pack offer with `--server-manifest <file> --strict-remote` (`--plan\|--apply`, `--require-signature`, `--registry-pubkey`, `--registry`, `--local-clot`, `--offline`), or verifies a data-only `.clot` with `--verify-data-clot <file> --blake3 <64-hex>` (`--store`, `--home`, `--json`). |
| marrow update \[id\] | Checks for newer compatible mod updates and same-version missing or incompatible `clot-<target>` layers (skipping and reporting newer releases without a compatible `clot-<target>` layer, never downgrading), and installs them only with `--apply`. Also reports locked mods that still lack a compatible `.clot` layer (source-only or incompatible) and detects or re-stages out-of-sync `mods/<id>.clot` files in standalone and dedicated-server directories before updating `marrow.lock.json` (`--instance`, `--apply`, `--allow-pc-access`, `--json`). |
| marrow gc | Lists unused layers in the shared store, or removes them with `--apply` (`--instance`, `--json`). |
| marrow cache \<list\|clear> | Lists or clears rebuildable per-world `MCH1` mod caches strictly inside `<gameDir>/.marrow/mod-cache`, refusing symlinks and traversal (`--game-dir`, `--mod`, `--world`, `--json`). |
| marrow tree \[dir\] | Prints the resolved mod dependency tree (`--json`). |
| marrow logo | Generates a deterministic mod logo PNG or SVG (`--name`, `--seed`, `--symbol`, `--palette`, `--shape`, `--bg`, `--size`, `--format`, `--sheet`, `--cols`, `--list-traits`, `--json`, `-o`). |

Continue with [Your first mod](first-mod.md) for the full SDK v3 walkthrough, [Live reload on save](hot-reload.md) for `marrow dev` and `/mod`, [Server pack sync](server-sync.md), [Factory X-Ray & timeline](xray-and-timeline.md), [Conservation fuzzing](fuzzing.md), [Architecture](architecture.md) for runtime internals, or browse the [API reference](/api).
