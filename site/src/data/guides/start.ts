import type { DocPage } from "../docsTypes";

export const START_GUIDES: DocPage[] = [
  {
    slug: "quickstart",
    group: "Start",
    title: "Quickstart",
    short: "Quickstart",
    readTime: "3 min",
    summary: "Install the Marrow CLI onto PATH, verify your setup, attach to vanilla Minecraft, and scaffold a tested mod in a minute.",
    blocks: [
      {
        type: "p",
        text: "Marrow attaches straight to unmodified vanilla Minecraft `1.7.10`, `1.21.1`, and `26.1.2` with no other mod loader, Gradle wrapper, or mapping cache. You need Git, a JDK (Java 25 or 21, plus Java 8 for `1.7.10`), and Blood `0.0.19`.",
      },
      { type: "h2", id: "install-cli", text: "1. Install the CLI" },
      {
        type: "p",
        text: "Run the installer for your platform. It builds `marrow` from source with `blood build cli.main --opt=2` and places it in `~/.local/bin` on your `PATH` so you can run plain `marrow` from any folder.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "Windows",
            lang: "shell",
            code: `irm https://marrowmc.com/install.ps1 | iex`,
          },
          {
            label: "macOS / Linux",
            lang: "shell",
            code: `curl -fsSL https://marrowmc.com/install.sh | sh`,
          },
        ],
        disclosureLabel: "Build manually from source",
        disclosureCode: {
          lang: "shell",
          label: "Terminal",
          code: `git clone https://github.com/MarrowMC/marrow.git
cd marrow
blood build cli.main -o ~/.local/bin/marrow --opt=2`,
        },
      },
      { type: "h2", id: "doctor", text: "2. Verify your environment" },
      {
        type: "p",
        text: "Run `marrow doctor` to confirm that `blood`, Java 25 (and Java 8 when targeting `1.7.10`), compiled host artifacts, and any running `--agent` instance are healthy. Add `--json` when scripting checks in CI.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow doctor`,
      },
      { type: "h2", id: "attach", text: "3. Attach to standalone vanilla Minecraft" },
      {
        type: "p",
        text: "Point `marrow install --prism` at a vanilla PrismLauncher instance directory for `1.7.10`, `1.21.1`, or `26.1.2`. It wires a single `-javaagent:` pointing at `marrow-agent-core.jar` with `-Xss8m`, leaving your game JARs and saves untouched. Pass `--build-pack`, `--assets-from`, and `--shaderpacks` to fuse mods, import upstream assets, and stage shaderpacks in one step (add `--dry-run` to preview first).",
      },
      {
        type: "code",
        tabs: [
          {
            label: "MC 1.7.10",
            lang: "shell",
            code: `marrow install --prism /path/to/instance --mc 1.7.10 --dry-run
marrow install --prism /path/to/instance --mc 1.7.10 --build-pack ./mods --assets-from ./jars --shaderpacks ./shaderpacks`,
          },
          {
            label: "MC 1.21.1",
            lang: "shell",
            code: `marrow install --prism /path/to/instance --mc 1.21.1 --dry-run
marrow install --prism /path/to/instance --mc 1.21.1 --build-pack ./mods --assets-from ./jars --shaderpacks ./shaderpacks`,
          },
          {
            label: "MC 26.1.2",
            lang: "shell",
            code: `marrow install --prism /path/to/instance --mc 26.1.2 --dry-run
marrow install --prism /path/to/instance --mc 26.1.2 --build-pack ./mods --assets-from ./jars --shaderpacks ./shaderpacks`,
          },
        ],
      },
      { type: "h2", id: "scaffold", text: "4. Scaffold, test, and fuse a mod" },
      {
        type: "p",
        text: "Create a starter mod with `marrow new`, test it directly in memory with `SimHost` and `@budget(max_heap_allocs: 0)` (no Minecraft launch required), and compile it into a BLAKE3-verified `.clot` image. Both `marrow test` and `marrow fuse --compile` work out-of-tree by passing `--sdk <dir>` or setting `MARROW_SDK` (they also check `$LOCALAPPDATA\\marrow\\sdk` on Windows, `$HOME/.local/share/marrow/sdk` on macOS/Linux, or an enclosing workspace checkout).",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow new compass-hud --ui
marrow test compass-hud --sdk /path/to/marrow
marrow fuse --compile compass-hud -o pack.clot --sdk /path/to/marrow
marrow inspect pack.clot --json`,
      },
      {
        type: "files",
        filesTitle: "compass-hud/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (id, side, Minecraft versions, caps, hooks)" },
          { path: "package.blood", note: "Blood package descriptor (`caps: []`, `unloaded: [\"marrow.blood\"]`)" },
          { path: "lib.blood", note: "SDK v2 0-arg `needs { marrow.Core, ... }` entry hooks" },
          { path: "tests.blood", note: "In-memory `SimHost` test with `@budget(max_heap_allocs: 0)`" },
        ],
      },
      { type: "h2", id: "verify-headless", text: "5. Capture a first frame headlessly" },
      {
        type: "p",
        text: "When you launch Minecraft with `--agent --headless`, `marrow drive` can open your HUD, advance an exact number of frames, and save a PNG without stealing focus from your editor.",
      },
      {
        type: "demo",
        demo: {
          mode: "single",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          src: "/media/docs/quickstart-title.webp",
          label: "Standalone vanilla 26.1.2 with Marrow agent attached",
          badge: "seed 0x6D6172726F77 · MC 26.1.2",
          command: "marrow drive wait --frames 20 && marrow drive shot --stage final -o title.png",
          caption: "Unmodified vanilla Minecraft 26.1.2 title screen with the standalone Marrow overlay.",
        },
      },
      { type: "h2", id: "commands", text: "All 41 CLI commands" },
      {
        type: "p",
        text: "Everything ships in one native binary. Pass `-h` or `--help` to view flags, or `-V` for the version.",
      },
      {
        type: "table",
        headers: ["Command", "What it does"],
        rows: [
          ["marrow new <mod-id>", "Scaffolds a starter Blood mod (`--dir`, `--ui`, `--gpu`, `--world` or `--sim`, `--json`)."],
          ["marrow check [root]", "Verifies the strict `Tier 0..7` DAG and optional `--blood`, `--strict-wiring`, `--json` checks."],
          ["marrow test [dir]", "Runs `blood test` with an isolated `--db` and auto-stages the SDK (`--sdk` / `MARROW_SDK`)."],
          ["marrow prop", "Runs all 8 deterministic property-based test suites (`800/800` checks across `pack`, `manifest`, `image`, `video`, `launcher`, `zip`, `wire`, `text`; `--seed`, `--cases`, `--json`)."],
          ["marrow abi-gen", "Emits or `--check`s Blood and Java ABI files from `wire` schema (`--out-blood`, `--out-java`, `--out-manifest`)."],
          ["marrow build-host", "Builds the unified multi-release `host-core` Java host JARs (`marrow-agent-core.jar` and `marrow-bridge-core.jar`; `--out-dir`, `--root`)."],
          ["marrow build <dir>", "Compiles one mod, or a folder of mods, into the same `.bmod` library that `fuse --compile` packs (`--dev|--release`, `-o`, `--sdk`, `--json`)."],
          ["marrow fuse <dir>", "Packs or `--compile`s a single mod or parent mods folder into `.clot` plus `marrow.lock` v2 and `generated_dispatch.blood`. A pack is for one Minecraft version: `--mc`, or the newest one every mod lists in `mc:` when you leave it out (printed as `mc:`, and `mc` in `--json`). Defaults to `--release`, auto-harvests `MCNT` (`--no-export-content` to skip), supports `--no-vessel-patches` (emit an empty 24-byte `MCPT1` table with `0` Vessel patches; reports `vessel_patches_embedded` in `--json`), and accepts `--assets-from`, `--merge-clot`, `--mc`, `--sdk`, `--dev|--release`, `--opt=0|2`, `--allow-host-caps`, `--include-c-tags`, `--json`."],
          ["marrow inspect <file>", "Maps a `.clot` file, verifies BLAKE3-256, and prints the Minecraft version it was fused for, sections, `bin_tables`, `class_patches`, and mods (`--json`)."],
          ["marrow mvmap <dump|verify>", "Dumps verified built-in `MVMAP` v1 mapping tables (`dump --mc <1.7.10|1.21.1|26.1.2|all>`, `-o <path>`, `--out-dir <dir>`) or verifies an `.mvmap` file (`verify <path>`, `--json`)."],
          ["marrow import-assets <mod-dir> <zip>", "Imports what the mod's `import.bcfg` allows into `.clot` (`-o`, `--policy <import.bcfg>` instead of the folder, repeatable `--extra-jar`, `--compile-sections` / `--no-compile-sections` for `MTAG`/`MRC2`/`MMDL`/`MLOC2`, `--mc`, `--inspect`, `--json`)."],
          ["marrow dev <dir>", "Watches files, rebuilds on save, and reloads the mod in the running game (`--game-dir`, `--sdk`, `--once`, `--poll-ms`, `--slot`)."],
          ["marrow install --prism <dir|ver>", "Writes a standalone single-`-javaagent:` (`marrow-agent-core.jar`, `-Xss8m`) PrismLauncher patch (`--mc <1.7.10|1.21.1|26.1.2>`, `--build-pack`, `--assets-from`, `--merge-clot`, `--shaderpacks`, `--sdk`, `--dry-run`)."],
          ["marrow drive <verb>", "Controls a running `--agent` instance over loopback HTTP (`state`, `tree`, `act`, `wait`, `shot`, `bench` [`GET /bench` emits `frame_min_us` and `frame_max_us` alongside percentiles], `logs`, `cmd`, `look`, `goto`, `place`, `interact`)."],
          ["marrow mcp", "Starts the stdio JSON-RPC 2.0 MCP server (7 tools) for coding agents (`--game-dir`)."],
          ["marrow skill", "Prints the self-contained `SKILL.md` guide for agents."],
          ["marrow bench", "Runs native fuse, mmap, SoA, and trigram benchmarks (`--mods`, `--nodes`, `--ticks`, `--warmup`, `--seed`, `--pack-dir`, `--out`, `--json`)."],
          ["marrow bench-ab", "Runs the 3-machine A/B performance parity suite (`--list-arms`, `--dry-run`, `--check-idle`, `--summarize`, `--init-receipt`, `--run`, `--arms`, `--machine`, `--runs`, `--out`, `--json`)."],
          ["marrow bench-all", "Runs the full cross-platform benchmark harness (`--dry-run`, `--skip-java`, `--skip-fps`, `--skip-gen`, `--skip-marrow`, `--all-prism`, `--mods`, `--runs`, `--machine`, `--out-dir`, `--json`)."],
          ["marrow audit-legacy <dir>", "Pure-Blood ZIP Central Directory scan of a legacy `mods/` folder (`--json`, `--verbose`)."],
          ["marrow audit-mods --dir <l>=<p>", "Audits mod JAR directories for loaders, Mixins, and jar-in-jar entries (`--out`, `--json`)."],
          ["marrow diff-png <a> <b>", "Compares two PNGs (MAE %, RMSE, 5x crimson diff) or prints `--info` (`--out-diff`, `--always-diff`, `--threshold`, `--threshold-pct`, `--json`)."],
          ["marrow parity", "Validates visual parity cases and diffs reference vs. actual PNGs (`--cases`, `--mod`, `--strict`, `--ref-dir`, `--actual-dir`, `--diff-dir`, `--max-mae-full`, `--max-mae-crop`, `--json`)."],
          ["marrow mod-parity", "Compares mod parity frames and packs against golden references (`--list`, `--compare`, `--check-missing`, `--prepare-capture`, `--compare-pack`, `--self-test`, `--mod`, `--strict`, `--json`)."],
          ["marrow snapshot", "Compares or updates a golden PNG snapshot directory (`--actual`, `--golden`, `--diff-dir`, `--update`, `--max-mae`, `--json`)."],
          ["marrow sdk <install|path>", "Installs transitive Marrow SDK packages (plus `sdk_manifest.json`) or prints the resolved SDK path (`--dest`, `--from`, `--json`)."],
          ["marrow docs", "Extracts `///` API docs (`--root`, `--symbol`, `--pkg`, `--out`, `--json`, `--site-schema`) or verifies snippets with `--verify`."],
          ["marrow arena-init", "Creates a deterministic superflat arena world for `1.7.10`, `1.21.1`, or `26.1.2` (default seed `0x6D6172726F77`)."],
          ["marrow launch-plan", "Resolves the PrismLauncher, LWJGL, `options.txt`, and silent audio launch plan for a version."],
          ["marrow capture-docs", "Captures docs demo frames and clips and encodes them for the web (`--slug`, `--out`, `--list`)."],
          ["marrow capture-site", "Captures and encodes site media plan assets (`--all`, `--only`, `--list`, `--verify-plan`, `--dry-run`, `--agent-core`, `--record-audio`, `--out-dir`, `--plan`, `--self-test`, `--json`)."],
          ["marrow encode-web <in> -o <out>", "Encodes PNG, MP4, or `.mvid` captures into WebP or VP9 WebM (`--audio`, `--frame`, `--json`)."],
          ["marrow gen-pack", "Generates a deterministic 4-layer acyclic test pack (`--count`, `-o`, `--seed`, `--json`)."],
          ["marrow gen-200-mods", "Generates a deterministic heterogeneous 4-layer benchmark pack (`--out`, `--count`, `--seed`, `--dep-format`, `--clean`, `--json`)."],
          ["marrow extract-baselines", "Extracts read-only benchmark baseline receipts (`--out`, `--prism`, `--root`, `--dll <path>`, `--agent-jar <path>`, `--bridge-jar <path>`, `--preserve-marrow`). The artifact flags override `bundle_sizes.json` lookup paths for staged builds."],
          ["marrow e2e", "Runs or validates pure-Blood live end-to-end scenario specs (`--scenario`, `--dir`, `--validate`, `--dry-run`, `--control`, `--gamedir`, `--out-dir`, `--timeout-ms`, `--json`)."],
          ["marrow record", "Records headless VP9 WebM gameplay video from a scenario (`--scenario`, `--out`, `--contact-sheet`, `--audio`, `--fps`, `--crf`, `--max-bytes`, `--validate`, `--json`)."],
          ["marrow mc-driver", "Launches and drives headless vanilla Minecraft for versioned test runs (`--mc`, `--versions`, `--scenario`, `--prism`, `--world`, `--clot`, `--agent-jar`, `--headless|--no-headless`, `--dry-run`, `--json`)."],
          ["marrow test-tiers", "Runs the multi-tier verification test suite (`--tier <0|1|2|3|all>`, `--update-snapshots`, `--filter`, `--report`, `--versions`, `--mc`, `--seed`, `--cases`, `--dry-run`, `--json`)."],
          ["marrow doctor", "Checks `blood`, Java, compiled host artifacts, and agent health (`--game-dir`, `--json`)."],
          ["marrow tree [dir]", "Prints the resolved mod dependency tree (`--json`)."],
        ],
      },
      {
        type: "p",
        text: "Continue with [Your first mod](/docs/first-mod) for the full SDK v2 walkthrough, [Live reload on save](/docs/hot-reload) for `marrow dev`, [Architecture](/docs/architecture) for runtime internals, or browse the [API reference](/api).",
      },
    ],
  },
  {
    slug: "first-mod",
    group: "Start",
    title: "Your first mod",
    short: "Your first mod",
    readTime: "4 min",
    summary: "Scaffold an SDK v2 HUD mod with marrow new, test it in memory with SimHost and @budget, fuse and compile it into pack.clot, and inspect every section.",
    blocks: [
      {
        type: "callout",
        tone: "status",
        title: "Status",
        text: "Live on 1.7.10, 1.21.1, 26.1.2.",
      },
      {
        type: "p",
        text: "**Goal:** Scaffold a sharp pixel-native HUD mod, verify its zero-allocation tick path in memory, compile it into `pack.clot` (including out-of-tree via `--sdk` or `MARROW_SDK`), and inspect the packed sections.",
      },
      { type: "h2", id: "layout", text: "1. Scaffold with marrow new" },
      {
        type: "p",
        text: "A Marrow mod needs four files. Run `marrow new coords --ui` anywhere on disk (add `--gpu` for `marrow.Gpu` or `--world` for `marrow.WorldRead` / `marrow.WorldWrite`):",
      },
      {
        type: "files",
        filesTitle: "coords/",
        files: [
          { path: "marrow.blood", note: "Declares id, Minecraft versions, caps, and hooks" },
          { path: "package.blood", note: "Lists dependencies (`caps: []`, `unloaded: [\"marrow.blood\"]`)" },
          { path: "lib.blood", note: "SDK v2 0-arg `needs { marrow.Core, ... }` hooks" },
          { path: "tests.blood", note: "In-memory `SimHost` test with `@budget(max_heap_allocs: 0)`" },
        ],
      },
      { type: "h2", id: "code", text: "2. Inspect lib.blood (SDK v2 hooks)" },
      {
        type: "p",
        text: "SDK v2 hooks take **zero arguments** and declare only the split services they touch inside `needs { ... }`. The compiler provides those services inside a strict lexical `provide { ... }` sandbox derived from `marrow.blood`. Here `on_client_tick` needs only `marrow.Core`, and `on_hud_2d` draws a crisp `radius_px: 0` HUD plate with `marrow.Ui`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "coords/lib.blood",
        code: `namespace coords

/// Runs once per client tick.
pub fn on_client_tick() -> bool needs { marrow.Core } {
    let tick: u64 = marrow.Core.tick()
    if tick == 0u64 {
        return false
    }
    marrow.Core.log(marrow.LogLevel.Info, "coords: tick")
    true
}

/// Draws a sharp Minecraft-style HUD plate and label.
pub fn on_hud_2d() needs { marrow.Core, marrow.Ui } {
    let _tick: u64 = marrow.Core.tick()
    let panel: marrow.Rect = marrow.rect(16.0f32, 16.0f32, 160.0f32, 32.0f32)
    marrow.Ui.surface(panel, marrow.SurfaceStyle {
        mode: marrow.SURF_SOLID_RECT
        rgba0: 0x100A12D8u32
        rgba1: 0x100A12D8u32
        radius_px: 0u8
        border_half_px: 2u8
        uv: (0u16, 0u16, 0u16, 0u16)
        aux: (0u8, 0u8, 0u8, 0u8)
        flags: marrow.SURF_FLAG_BORDER
    })
    marrow.Ui.glyph_run("coords.lbl", "ready", 24.0f32, 26.0f32, 0u8, 1.0f32, 0xFAFAFAFFu32, marrow.GLYPH_FLAG_SHADOW)
}`,
        disclosureLabel: "Show marrow.blood and package.blood",
        disclosureCode: {
          lang: "blood",
          label: "coords/marrow.blood & coords/package.blood",
          code: `// coords/marrow.blood
Mod {
    id: "coords"
    name: "coords"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud]
    hooks: [.ClientTick, .Hud2d]
    deps: []
}

// coords/package.blood
Package {
    name: "coords"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
    ]
}`,
        },
      },
      {
        type: "callout",
        tone: "info",
        title: "Four quick Blood syntax habits",
        text: "`let` bindings are mutable by default (never write `let mut`), comments use `//`, numeric casts are methods like `.to_i64()`, and every top-level item starts with `pub` or `priv`.",
      },
      {
        type: "callout",
        tone: "warn",
        title: "Compile-time capability rejection",
        text: "Capabilities are checked before a single byte ships. `marrow test`, `marrow check`, and `marrow build` all verify every subscribed hook's `needs` clause against `marrow.blood` before running tests or generating dispatch code, pointing straight at your hook's file and line with the exact capability to add (and a migration hint if a hook still names a legacy SDK v1 service such as `marrow.Host`). If a call still slips past, the generated `provide` sandbox fails compilation with `rejected service_wiring`. See [Multi-tier packages](/docs/multi-tier-packages) for how `emit_fused_dispatch_v2` isolates each mod.",
      },
      { type: "h3", id: "cap-service-map", text: "Capability to SDK v2 service" },
      {
        type: "p",
        text: "Every mod receives `marrow.Core` automatically. Each of the other 10 SDK v2 services requires the matching capability in `marrow.blood` (`.Host` unlocks `marrow.Admin`, `.WorldWrite` unlocks both `marrow.WorldWrite` and `marrow.Save`, and any one of four capabilities unlocks `marrow.Data`):",
      },
      {
        type: "table",
        headers: ["SDK v2 service", "marrow.blood capability", "What it unlocks"],
        rows: [
          ["`marrow.Core`", "Always granted", "Tick/dt, version, logging, config reads, event context, camera pose, `send_chat`"],
          ["`marrow.Input`", "`.Input`", "Keys (`key_down`, `key_just_pressed`), pointer position, buttons, scroll, typed chars"],
          ["`marrow.Assets`", "`.Assets`", "Read-only packaged asset slices, localization lookups, existence probes"],
          ["`marrow.Net`", "`.Net`", "Framed custom channel packets (`send_server`, `send_player`, `send_tracking`, `recv`)"],
          ["`marrow.Admin`", "`.Host`", "Server commands (`exec_cmd`), weather, time, broadcast chat"],
          ["`marrow.Ui`", "`.Hud`", "2D HUD surfaces, glyph runs, 9-slice sprites, slots, inputs, tooltips, semantic UI tree"],
          ["`marrow.Gpu`", "`.Render`", "FOV, camera override, meshes, instanced draws, lines, beams, particles, textures"],
          ["`marrow.WorldRead`", "`.WorldRead`", "Read blocks, raycasts, light, biomes, redstone, entities, players, storage ports"],
          ["`marrow.WorldWrite`", "`.WorldWrite`", "Mutate blocks, spawn entities, damage, sound, drops, inventories, storage ports"],
          ["`marrow.Save`", "`.WorldWrite`", "Per-world binary blobs (`save_blob`, `load_blob`), dirty mark, config writes"],
          ["`marrow.Data`", "Any of `.WorldRead`, `.Assets`, `.Gen`, `.Machine`", "Tags, recipe counts, definition IDs, canonical hashes, packed `.clot` sections"],
        ],
      },
      { type: "h2", id: "test", text: "3. Test in memory with SimHost" },
      {
        type: "p",
        text: "`marrow.SimHost` implements all 136 opcodes across the 11 capability-split SDK v2 services in memory (`Core`, `Input`, `Assets`, `Net`, `Admin`, `Ui`, `Gpu`, `WorldRead`, `WorldWrite`, `Save`, `Data`, including `PortBus`) with no JVM or window needed. Wrapping the idle tick check in `@budget(max_heap_allocs: 0)` proves it allocates zero heap bytes.",
      },
      {
        type: "code",
        lang: "blood",
        label: "coords/tests.blood",
        code: `namespace coords

@budget(max_heap_allocs: 0)
priv fn idle_tick_zero_alloc() -> bool needs { marrow.Core } {
    on_client_tick()
}

test "coords_smoke" {
    let s: std.sync.Shared<std.sync.Mutex<marrow.SimState>> = marrow.sim_new()
    provide { marrow.SimHost(s) } {
        assert !idle_tick_zero_alloc()
    }
    std.sync.Shared.with_mutex<marrow.SimState, ()>(s, |mut st: marrow.SimState| {
        st.frame = 1u64
    })
    provide { marrow.SimHost(s) } {
        assert on_client_tick()
        on_hud_2d()
    }
    let ui_ok: bool = std.sync.Shared.with_mutex<marrow.SimState, bool>(s, |mut st: marrow.SimState| -> bool {
        st.surfaces.len() >= 1u64 && st.tree.len() >= 1u64
    })
    assert ui_ok
    marrow.sim_close(move s)
}`,
      },
      { type: "h2", id: "bundle", text: "4. Test, fuse --compile, and inspect" },
      {
        type: "p",
        text: "Run the unit test, compile and fuse `coords` (or a parent `mods/` folder containing multiple mods) into a BLAKE3-verified `pack.clot`, and inspect the output JSON. Outside a Marrow checkout, pass `--sdk <dir>` or export `MARROW_SDK` pointing at a folder containing `packages/sdk/package.blood`.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `export MARROW_SDK=/path/to/marrow
marrow test coords
marrow fuse --compile coords -o pack.clot --mc 26.1.2
marrow inspect pack.clot --json`,
      },
      {
        type: "list",
        items: [
          "**`pack.clot`:** Inspecting with `--json` lists `sections` (including `ASSET_VFS`), `bin_tables` containing `MMAP` (the `MVMAP` v1 symbol table) and the compiled host library (`BWIN` on Windows, `BMAC` on macOS, `BLNX` on Linux, plus the `BMOD` alias), and `class_patches` containing `MCPT` (`marrow/mcpt1`; pass `--no-vessel-patches` to emit an empty 24-byte table with `0` Vessel patches).",
          "**`marrow.lock` (v2):** Written beside `pack.clot` (override with `--lock`). Contains `format_version: 2`, `union_hooks_mask`, `union_caps_mask`, and each `LockedMod` entry's 64-character lowercase `blake3_hex` digest, `caps_mask`, `hooks_mask`, and `deps`.",
          "**`generated_dispatch.blood`:** Written beside `pack.clot` (override with `--dispatch`). Wraps each 0-arg hook call inside its capability-scoped `provide { ... }` block. `marrow fuse --compile` defaults to `--release` (pass `--dev` for faster unoptimized builds), auto-harvests `MCNT`, and supports `--assets-from` and `--merge-clot`; omit `--compile` to pack manifests and `assets/` only.",
        ],
      },
      { type: "h2", id: "capture", text: "5. Capture a screenshot headlessly" },
      {
        type: "p",
        text: "Start Minecraft with `--agent --headless` using your `pack.clot`, verify the `coords` node appears in `/tree`, and capture the final frame. See [Headless scripting, video & MCP](/docs/agents) for all drive verbs and [Live reload on save](/docs/hot-reload) for `marrow dev`.",
      },
      {
        type: "demo",
        demo: {
          mode: "single",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          src: "/media/docs/first-mod-coords-hud.webp",
          label: "Coordinates HUD panel (top-left)",
          badge: "seed 0x6D6172726F77 · final frame",
          command: "marrow drive tree && marrow drive shot --stage final -o coords-hud.png",
          caption: "Live Position HUD panel rendered over unmodified vanilla Minecraft 1.21.1.",
        },
      },
    ],
  },
  {
    slug: "hot-reload",
    group: "Start",
    title: "Live reload on save",
    short: "Live reload on save",
    readTime: "3 min",
    summary: "Edit code, press save, and reload mod logic live via marrow dev without closing Minecraft. Crashing mods are quarantined automatically.",
    blocks: [
      {
        type: "p",
        text: "Neither Fabric nor NeoForge ships a built-in save-to-reload mod loader workflow: both rely on IDE debugger hotswapping for code and manual vanilla reloads for assets and data. Marrow builds it straight in. `marrow dev` watches your mod folder, rebuilds the mod, and swaps its logic live while your world stays open. Adding new blocks, items, or registry entries still requires a client restart because vanilla registries freeze on startup.",
      },
      { type: "h2", id: "run-dev", text: "1. Start the watcher" },
      {
        type: "p",
        text: "Launch Minecraft with `--agent` and a pack that contains your mod, then point `marrow dev` at your mod folder and game folder. It asks the game which slot the mod runs in. If the pack fuses several mods into one library, point it at the folder you fused, because they reload together. Live E2E reload timing benchmarks are pending.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow fuse --compile coords --mc 26.1.2 -o pack.clot
marrow dev coords --game-dir ./run`,
      },
      { type: "h2", id: "how-swap", text: "2. What happens when you save" },
      {
        type: "steps",
        steps: [
          {
            title: "Compile the mod",
            text: "`dev`, `build` and `fuse --compile` share one compiler path, so you reload what you will ship. A compile error is printed and the game keeps the previous build.",
          },
          {
            title: "Load it next to the running one",
            text: "Marrow copies the library to a versioned filename, so Windows never hits a file lock, and checks it. It may use fewer services than its pack was granted, never more.",
          },
          {
            title: "Rehearse on a copy",
            text: "The old build saves its state via `SERIALIZE`. The new one runs `INIT`, then receives those exact bytes via `DESERIALIZE`, all on a copy of everything a mod can reach. If any step up to here fails, the copy is thrown away and the old build keeps running with its ports, meshes and chunks as they were. The reason appears in the `marrow dev` output, in `GET /logs` and in the `mod_reload` reply (`409`), after `the previous module keeps running`. The copy includes every loaded chunk section, so a large area makes a short pause: about 33 ms and 66 MB for 4,096 sections, about 160 ms and 322 MB for 16,384, the most Marrow keeps (runtime without the game, arm64 Linux).",
          },
          {
            title: "Restart the mod",
            text: "Then the old build shuts down and the new one starts for real, in the order you get when you quit the game and start it again. If the new one fails only now, the reply is `409` too, but it says `the mod is stopped`. The library of the old build stays in memory until the game exits, because unloading it would crash threads that ran it.",
          },
        ],
      },
      { type: "h2", id: "state", text: "3. Preserve state across reloads" },
      {
        type: "p",
        text: "A mod starts fresh after a reload unless its `marrow.blood` says `keeps_state: true`. Then it defines `on_state_save`, which returns up to 64 KiB, and `on_state_load`, which receives those bytes in the next build. Treat them as input from another version of your mod. In the example below, `on_client_tick` replaces the earlier `on_client_tick` from `coords/lib.blood` (Step 2 of the first mod guide) so the package does not hit `duplicate_definition`. Both end up behind the entry point that every mod library exports:",
      },
      {
        type: "code",
        lang: "c",
        label: "Module ABI",
        code: `// The one entry exported by every mod library
int64_t bmod_entry(uint64_t op, uint64_t a0, uint64_t a1);
// 0 = ABI_VER    1 = INIT         2 = SHUTDOWN   3 = DISPATCH
// 4 = SERIALIZE  5 = DESERIALIZE  6 = HOOKS_MASK 7 = EXPORT_VTBL`,
        disclosureLabel: "Show a tick counter that survives reloads",
        disclosureCode: {
          lang: "blood",
          label: "coords/state.blood",
          code: `namespace coords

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
/// Replaces the earlier \`on_client_tick\` in \`coords/lib.blood\` (Step 2) to avoid \`duplicate_definition\`.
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
}`,
        },
      },
      { type: "h2", id: "what-stays", text: "4. What a reload keeps and removes" },
      {
        type: "p",
        text: "What a mod sets up in the game belongs to the mod, not to one build of it. `on_init` runs twice per reload, first in the rehearsal, and only the second run counts. The rehearsal starts without the mod's ports, and what it sends reaches nobody.",
      },
      {
        type: "table",
        headers: ["What", "After a good reload"],
        rows: [
          ["Ports", "A port that the old build leaves registered and the new one registers again in `on_init` or `on_state_load` keeps what it holds, up to its capacity, so do not fill it again. If your mod saves the contents itself, unregister the port in `on_shutdown`: it then starts empty and `on_init` can fill it. The mod's other ports are removed."],
          ["Meshes, textures, forced chunks", "Marrow does not track which mod owns them. Release them in `on_shutdown`, or they stay until the game exits."],
          ["Open screen", "Stays open unless `on_shutdown` closes it."],
          ["Saved blobs and settings", "Kept. The new build reads what the old one saved in `on_shutdown`."],
          ["State handle", "Starts at `0`. Carry memory over with `on_state_save`."],
        ],
      },
      {
        type: "callout",
        tone: "warn",
        title: "What a failed reload cannot undo",
        text: "`on_state_save` runs in the build that keeps running, so it should only read. `on_shutdown` runs after it: do not give the player items back there that you also put in the saved state. A build that passes the rehearsal and then traps in the real `on_init` or `on_state_load` is quarantined, because the old build has already stopped. The mod is then stopped and its ports are gone. Saved blobs stay, and the state from `on_state_save` goes to the next build that starts, so save a fixed build to start the mod again. A trap in `on_shutdown` does not stop the reload: `GET /logs` gets a warning, and what the old build saves there may be missing.",
      },
      { type: "h2", id: "quarantine", text: "5. The 3-in-60 trap firewall" },
      {
        type: "p",
        text: "Every native call runs behind Blood's automatic trap boundary. An out-of-bounds index or failed `assert` never brings down the JVM or corrupts your world save.",
      },
      {
        type: "callout",
        tone: "warn",
        title: "3 traps in 60 seconds pauses that mod slot",
        text: "On the first or second trap, Marrow records the report in `GET /logs` and finishes the frame normally. Three traps inside 60 seconds quarantine just that mod slot so your frame rate stays smooth. Fix the bug, hit save, and the next live reload brings the slot straight back online.",
      },
    ],
  },
];