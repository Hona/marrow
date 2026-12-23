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
        text: "Marrow attaches straight to vanilla Minecraft `1.7.10`, `1.21.1`, and `26.1.2` (no other mod loader, Gradle wrapper, or mapping cache). All 3 versions enter a real world live with 17 mods and `0` traps (including `1.7.10` on Java 8 with `10/10` cold-start `200 OK` captures, `fboEnable:true`, zero Forge, and `34/34` newly added Ender IO block fallback textures resolved in `VirtualPackV2` via `a1d67353`; live `all18-v7` re-verification running), while full mod parity continues expanding. You need Git, Java 25 (plus Java 8 for `1.7.10`), and Blood (`0.0.12` or `0.0.13`).",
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
        text: "Create a starter mod with `marrow new`, test it directly in memory with `SimHostV2` and `@budget(max_heap_allocs: 0)` (no Minecraft launch required), and compile it into a BLAKE3-verified `.clot` image. Both `marrow test` and `marrow fuse --compile` work out-of-tree by passing `--sdk <dir>` or setting `MARROW_SDK` (they also check `$LOCALAPPDATA\\marrow\\sdk` on Windows, `$HOME/.local/share/marrow/sdk` on macOS/Linux, or an enclosing workspace checkout).",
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
          { path: "tests.blood", note: "In-memory `SimHostV2` test with `@budget(max_heap_allocs: 0)`" },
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
          ["marrow build-host", "Builds unified `host-core` Java host JARs (`--out-dir`, `--root`; verified by `41/41` registered `build-core` suites (`cfc5057a`) with `0` unregistered `*Test.java` and `0` warnings, including `NativeShaderBridgeTest` (`315` checks), `ProxyEntityFactoryTest` `183/183`, `VesselLightSimTest` `260/260`, `VesselServerAccelTest` `583/583`, and `CrossLangWireTest --require-real` `952/952` on JDK 25 FFM, forced JNI, and JRE 8)."],
          ["marrow build <dir>", "Compiles one mod into a hot-reloadable `--cdylib` `.bmod` (`--dev|--release`, `-o`, `--rt-prefix`)."],
          ["marrow fuse <dir>", "Packs or `--compile`s a single mod or parent mods folder into `.clot` plus `marrow.lock` v2 and `generated_dispatch.blood`. Defaults to `--release`, auto-harvests `MCNT` (`--no-export-content` to skip), supports `--no-vessel-patches` (emit an empty 24-byte `MCPT1` table with `0` Vessel patches; reports `vessel_patches_embedded` in `--json`), and accepts `--assets-from`, `--merge-clot`, `--mc`, `--sdk`, `--dev|--release`, `--opt=0|2`, `--allow-host-caps`, `--include-c-tags`, `--json`."],
          ["marrow inspect <file>", "Maps a `.clot` file, verifies BLAKE3-256, and prints sections, `bin_tables`, `class_patches`, and mods (`--json`)."],
          ["marrow mvmap <dump|verify>", "Dumps verified built-in `MVMAP` v1 mapping tables (`dump --mc <1.7.10|1.21.1|26.1.2|all>`, `-o <path>`, `--out-dir <dir>`) or verifies an `.mvmap` file (`verify <path>`, `--json`)."],
          ["marrow import-assets <mod-dir> <zip>", "Imports what the mod's `import.bcfg` allows into `.clot` (`-o`, `--policy <import.bcfg>` instead of the folder, repeatable `--extra-jar`, `--compile-sections` / `--no-compile-sections` for `MTAG`/`MRC2`/`MMDL`/`MLOC2`, `--mc`, `--inspect`, `--json`)."],
          ["marrow dev <dir>", "Watches files, rebuilds on save, and hot-reloads via `/act` (`--game-dir`, `--slot`, `--once`, `--poll-ms`)."],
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
    summary: "Scaffold an SDK v2 HUD mod with marrow new, test it in memory with SimHostV2 and @budget, fuse and compile it into pack.clot, and inspect every section.",
    blocks: [
      {
        type: "callout",
        tone: "status",
        title: "Shipping today",
        text: "**Shipping today:** `marrow new`, `marrow test` (`SimHostV2` with auto-staged SDK via `--sdk` / `MARROW_SDK`), `marrow fuse --compile` (defaults to `--release`, auto-harvests `MCNT`, supports `--assets-from` and `--merge-clot`, emits `.clot` with `BWIN`/`BMAC`/`BLNX` + `BMOD`, `MMAP`, `MCPT`, `ASSET_VFS`, plus `marrow.lock` v2 and `generated_dispatch.blood`), `marrow inspect --json`, `marrow check`, `marrow build`, `marrow dev`, `marrow drive`, `marrow e2e`, `marrow record`, and standalone `1.7.10`, `1.21.1`, and `26.1.2` via `marrow-agent-core.jar`. Full live `marrow.World` host mirroring continues expanding.",
      },
      {
        type: "p",
        text: "**Goal:** Scaffold a sharp pixel-native HUD mod, verify its zero-allocation tick path in memory, compile it into `pack.clot` (including out-of-tree via `--sdk` or `MARROW_SDK`), and inspect the packed sections.",
      },
      { type: "h2", id: "layout", text: "1. Scaffold with marrow new" },
      {
        type: "p",
        text: "A Marrow mod needs four files. Run `marrow new coords --ui` anywhere on disk (add `--gpu` for `marrow.GpuV2` or `--world` for `marrow.WorldRead` / `marrow.WorldWrite`):",
      },
      {
        type: "files",
        filesTitle: "coords/",
        files: [
          { path: "marrow.blood", note: "Declares id, Minecraft versions, caps, and hooks" },
          { path: "package.blood", note: "Lists dependencies (`caps: []`, `unloaded: [\"marrow.blood\"]`)" },
          { path: "lib.blood", note: "SDK v2 0-arg `needs { marrow.Core, ... }` hooks" },
          { path: "tests.blood", note: "In-memory `SimHostV2` test with `@budget(max_heap_allocs: 0)`" },
        ],
      },
      { type: "h2", id: "code", text: "2. Inspect lib.blood (SDK v2 hooks)" },
      {
        type: "p",
        text: "SDK v2 hooks take **zero arguments** and declare only the split services they touch inside `needs { ... }`. The compiler provides those services inside a strict lexical `provide { ... }` sandbox derived from `marrow.blood`. Here `on_client_tick` needs only `marrow.Core`, and `on_hud_2d` draws a crisp `radius_px: 0` HUD plate with `marrow.UiV2`.",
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
pub fn on_hud_2d() needs { marrow.Core, marrow.UiV2 } {
    let _tick: u64 = marrow.Core.tick()
    let panel: marrow.Rect = marrow.rect(16.0f32, 16.0f32, 160.0f32, 32.0f32)
    marrow.UiV2.surface(panel, marrow.SurfaceStyle {
        mode: marrow.SURF_SOLID_RECT
        rgba0: 0x100A12D8u32
        rgba1: 0x100A12D8u32
        radius_px: 0u8
        border_half_px: 2u8
        uv: (0u16, 0u16, 0u16, 0u16)
        aux: (0u8, 0u8, 0u8, 0u8)
        flags: marrow.SURF_FLAG_BORDER
    })
    marrow.UiV2.glyph_run("coords.lbl", "ready", 24.0f32, 26.0f32, 0u8, 1.0f32, 0xFAFAFAFFu32, marrow.GLYPH_FLAG_SHADOW)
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
        text: "Capabilities are checked before a single byte ships. If `on_client_tick` calls `marrow.Admin.exec_cmd(\"/op @a\")` without `marrow.Admin` declared and granted by the generated `provide` sandbox, the Blood compiler stops with `rejected service_wiring: this call needs marrow.Admin` (and notes that the enclosing definition does not hold it). See [Multi-tier packages](/docs/multi-tier-packages) for how `emit_fused_dispatch_v2` isolates each mod.",
      },
      { type: "h2", id: "test", text: "3. Test in memory with SimHostV2" },
      {
        type: "p",
        text: "`marrow.SimHostV2` implements all 136 opcodes across the 11 capability-split SDK v2 services in memory (`Core`, `Input`, `Assets`, `Net`, `Admin`, `UiV2`, `GpuV2`, `WorldRead`, `WorldWrite`, `Save`, `DataV2`, including `PortBus`) with no JVM or window needed. Wrapping the idle tick check in `@budget(max_heap_allocs: 0)` proves it allocates zero heap bytes.",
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
    provide { marrow.SimHostV2(s) } {
        assert !idle_tick_zero_alloc()
    }
    std.sync.Shared.with_mutex<marrow.SimState, ()>(s, |mut st: marrow.SimState| {
        st.frame = 1u64
    })
    provide { marrow.SimHostV2(s) } {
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
        text: "Neither Fabric nor NeoForge ships a built-in save-to-reload mod loader workflow: both rely on IDE debugger hotswapping for code and manual vanilla reloads for assets and data. Marrow builds it straight in. `marrow dev` watches your mod folder, rebuilds only the changed dynamic `--dev --cdylib` mod, and swaps its logic live while your world stays open. Adding new blocks, items, or registry entries still requires a client restart because vanilla registries freeze on startup.",
      },
      { type: "h2", id: "run-dev", text: "1. Start the watcher" },
      {
        type: "p",
        text: "Launch Minecraft with `--agent`, then point `marrow dev` at your mod directory and game directory (optional `--once` or `--poll-ms 200`). Live E2E reload timing benchmarks are pending.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow dev coords --game-dir ./run --slot 0`,
      },
      { type: "h2", id: "how-swap", text: "2. What happens when you save" },
      {
        type: "steps",
        steps: [
          {
            title: "Compile one isolated library",
            text: "Only the changed mod compiles with `--dev --cdylib --rt-prefix bmod`. The rest of your modpack stays untouched.",
          },
          {
            title: "Copy to a shadow path",
            text: "Marrow writes the new library to a versioned filename so the running process never hits a file lock on Windows.",
          },
          {
            title: "Save and restore state",
            text: "The old instance encodes its live state via `SERIALIZE`; the new instance receives those exact bytes via `DESERIALIZE`.",
          },
          {
            title: "Swap atomically",
            text: "Marrow flips the active slot pointer between frames and resumes. Retired handles on Windows are never unloaded with `FreeLibrary`; old shadow files are cleaned up on the next launch.",
          },
        ],
      },
      { type: "h2", id: "state", text: "3. Preserve state across reloads" },
      {
        type: "p",
        text: "Keep stateful counters, toggle flags, or cached animation timers inside a small struct and serialize them as plain bytes. Every dev-mode shared library exposes one compact 7-opcode entry point:",
      },
      {
        type: "code",
        lang: "c",
        label: "Dev-mode module ABI",
        code: `// Single 7-opcode entry exported by every --dev --cdylib mod
int64_t bmod_entry(uint64_t op, uint64_t a0, uint64_t a1);
// 0 = ABI_VER    1 = INIT         2 = SHUTDOWN   3 = DISPATCH
// 4 = SERIALIZE  5 = DESERIALIZE  6 = HOOKS_MASK`,
        disclosureLabel: "Show example serialize / deserialize helpers",
        disclosureCode: {
          lang: "blood",
          label: "coords/state.blood",
          code: `namespace coords

/// Persisted UI toggle state carried across live reloads.
pub struct HudState {
    pub visible: bool
    pub accent_rgba: u32
}

/// Encodes \`HudState\` into a compact 5-byte little-endian buffer.
pub fn serialize(st: HudState) -> Vec<u8> {
    let out = std.bytes.Bytes.with_capacity(5u64)
    out.push_byte(if st.visible { 1u8 } else { 0u8 })
    out.push_byte((st.accent_rgba & 0xFFu32).to_u8())
    out.push_byte(((st.accent_rgba >> 8u32) & 0xFFu32).to_u8())
    out.push_byte(((st.accent_rgba >> 16u32) & 0xFFu32).to_u8())
    out.push_byte(((st.accent_rgba >> 24u32) & 0xFFu32).to_u8())
    out.into_vec()
}

/// Decodes \`HudState\`, falling back to defaults on a short buffer.
pub fn deserialize(raw: [u8]) -> HudState {
    if raw.len() < 5u64 {
        return HudState { visible: true, accent_rgba: 0xF2F2EFFFu32 }
    }
    let rgba = raw[1u64].to_u32()
        | (raw[2u64].to_u32() << 8u32)
        | (raw[3u64].to_u32() << 16u32)
        | (raw[4u64].to_u32() << 24u32)
    HudState { visible: raw[0u64] != 0u8, accent_rgba: rgba }
}`,
        },
      },
      { type: "h2", id: "quarantine", text: "4. The 3-in-60 trap firewall" },
      {
        type: "p",
        text: "Every native call runs behind Blood's automatic trap boundary. An out-of-bounds index or failed `assert` never brings down the JVM or corrupts your world save.",
      },
      {
        type: "callout",
        tone: "warn",
        title: "3 traps in 60 frames pauses that mod slot",
        text: "On the first or second trap, Marrow records the report in `GET /logs` and finishes the frame normally. Three traps inside 60 frames quarantine just that mod slot so your frame rate stays smooth. Fix the bug, hit save, and the next live reload brings the slot straight back online.",
      },
    ],
  },
];