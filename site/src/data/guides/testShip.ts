import type { DocPage } from "../docsTypes";

export const TEST_SHIP_GUIDES: DocPage[] = [
  {
    slug: "resources-and-units",
    group: "Test & ship",
    title: "Resources & canonical units",
    short: "Resources & units",
    readTime: "3 min",
    summary: "Store items, fluids, chemicals, energy, and heat in one 16-byte stack using exact i64 base units and zero lossy conversions.",
    blocks: [
      {
        type: "p",
        text: "Instead of inventing separate incompatible slot APIs for items, liquids, gases, and power, Marrow gives every mod one 16-byte `resource.ResourceStack`: an 8-byte packed `ResourceKey` (domain + ID + metadata hash) paired with an exact `i64` `amount`.",
      },
      { type: "h2", id: "units", text: "Canonical base units" },
      {
        type: "p",
        text: "Simulation math always runs in integer base units so nothing ever drifts or loses rounding residue between mods. Conversion to player-facing units happens **only at display time** inside `marrow/text`.",
      },
      {
        type: "table",
        headers: ["Quantity", "Internal base unit (i64)", "Display options (marrow/text)"],
        rows: [
          ["Items", "1 item (no 2.1B `i32` cap)", "Exact or compact `K / M / B / T`"],
          ["Fluids & chemicals", "81,000 units = 1 Bucket (`1 mB = 81`)", "`mB`, `B`, compact `K B`"],
          ["Energy", "1 E (1:1 FE / RF semantics)", "`E`, `FE`, `RF`, `J` (2.5x display)"],
          ["Heat", "1 mK (milli-Kelvin, zero NaN)", "`K`, `°C`, `°F`"],
          ["Redstone, mana, XP", "1 canonical unit", "Compact integer badges"],
        ],
      },
      {
        type: "callout",
        tone: "info",
        title: "Why 81,000 units per bucket?",
        text: "`81,000` divides evenly by `1,000` (1 mB = 81), `9` (ingots to nuggets = 9,000 / 1,000), `3` (bottles = 27,000), and `2`, so melting nuggets or splitting potions never drops a fraction of a millibucket.",
      },
      { type: "h2", id: "keys", text: "Create keys and stacks" },
      {
        type: "p",
        text: "`resource.ResourceKind` covers all eight domains (`Item`, `Fluid`, `Chemical`, `Energy`, `Heat`, `Redstone`, `Mana`, `Experience`). For cross-mod string identity, use `content.CanonicalKey` (`(kind: u8, id_hash: u64)` where `id_hash = xxh64(\"namespace:path\", 0)` and bare names normalize to `minecraft:<path>`), and pair non-empty item metadata with `component.ComponentInternTable` (`MCP1` lossless patches, `!removed` tombstones, and the `1.7.10` NBT bridge). See [Data components and legacy NBT](/docs/data-components-and-nbt/). Use `checked_add_i64` and `sat_sub_i64` whenever adding or draining stacks so overflow is impossible.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/units.blood",
        code: `namespace ember

/// Builds canonical resource stacks for one ember ingot, one bucket, and 4,000 E.
pub fn sample_stacks() -> (resource.ResourceStack, resource.ResourceStack, resource.ResourceStack) {
    let ingot_key = resource.key_new(resource.ResourceKind.Item, 101u32, 0u32)
    let lava_key = resource.key_new(resource.ResourceKind.Fluid, 10u32, 0u32)
    let energy_key = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)

    let ingots = resource.stack_new(ingot_key, 16i64)
    let one_bucket = resource.stack_new(lava_key, 81_000i64)
    let charge = resource.stack_new(energy_key, 4_000i64)
    (ingots, one_bucket, charge)
}`,
        disclosureLabel: "Show Inventory, StorageLedger & display formatting",
        disclosureCode: {
          lang: "blood",
          label: "ember/storage_demo.blood",
          code: `namespace ember

/// Inserts items into a slot inventory and formats display strings with zero drift.
pub fn format_summary() -> (str, str, str) {
    let inv = resource.Inventory.new(4u64, 64i64)
    let ingot = resource.key_new(resource.ResourceKind.Item, 101u32, 0u32)
    let _accepted = inv.insert(ingot, 12i64, false)

    let ledger = resource.StorageLedger.new()
    let energy = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)
    let _stored = ledger.insert(energy, 15_500i64)

    let a = text.format_compact_count(inv.count_of(ingot, false))
    let b = text.format_energy_fe(ledger.available(energy))
    let c = text.format_fluid_mb(81_000i64 / 81i64)
    (a, b, c)
}`,
        },
      },
      { type: "h2", id: "ledger", text: "Inventory vs. StorageLedger" },
      {
        type: "list",
        items: [
          "Use `resource.Inventory` for fixed-slot chests, hoppers, and machine input/output slots. It tracks dirty slots with a bitset and supports binary `serialize_bin` / `deserialize_bin`.",
          "Use `resource.StorageLedger` for large bulk networks and autocrafting systems. It supports atomic `reserve`, `reserve_all`, `commit_reserved`, and `drain_deltas` so concurrent jobs never double-spend an ingredient.",
        ],
      },
    ],
  },
  {
    slug: "agents",
    group: "Test & ship",
    title: "Headless scripting, video & MCP",
    short: "Scripting, video & MCP",
    readTime: "4 min",
    summary: "Drive a real Minecraft client headlessly with deterministic seeds, record frame-locked .mp4 or .mvid clips, diff PNGs, and connect MCP agents.",
    blocks: [
      {
        type: "callout",
        tone: "status",
        title: "Status",
        text: "The single native CLI exposes **41 CLI commands**. Headless loopback HTTP control (`/state`, `/tree`, `/act`, `/wait`, `/screenshot`, `/bench`, `/logs`, `/record/*`), pure-Blood scenario validation and execution (`marrow e2e --validate`), headless VP9 WebM recording with contact sheets (`marrow record`), baseline receipt extraction (`marrow extract-baselines`), 8 deterministic property suites (`marrow prop`, `800/800` checks), PNG diffing (`marrow diff-png`), batch golden checks (`marrow snapshot`), parity validation (`marrow parity`), `marrow mcp`, and standalone live world entry (17 mods, `0` traps) plus capture on `1.7.10` (`10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge), `1.21.1`, and `26.1.2` all work today. Use `marrow launch-plan` to emit `options.txt` (including `fboEnable:true` on `1.7.10`) and `ALSOFT_DRIVERS=null` for silent headless runs.",
      },
      {
        type: "p",
        text: "Every guide in these docs can be run headlessly without touching your mouse or keyboard. Create a clean flat world with `marrow arena-init` (default seed `0x6D6172726F77`, ASCII \"marrow\", `120265299357559`), then launch Minecraft with `--agent --headless --seed 0x6D6172726F77` to start Marrow's loopback server on `127.0.0.1` and drive it from the terminal, CI, or an MCP client.",
      },
      { type: "h2", id: "security", text: "Locked to localhost" },
      {
        type: "p",
        text: "At startup the agent generates a fresh 256-bit Bearer token and writes the bound port to `<gameDir>/.marrow/control.json`. Any request missing the Bearer token, carrying an unexpected `Host` header, or sending a browser `Origin` or `Sec-Fetch-Site` header gets rejected with `403`.",
      },
      { type: "h2", id: "verbs", text: "marrow drive verbs" },
      {
        type: "p",
        text: "Under the hood, `marrow/bot` queues structured jobs onto a `BotController` and emits `VirtualInput` frames so your real OS cursor stays free.",
      },
      {
        type: "table",
        headers: ["Verb / endpoint", "What it does"],
        rows: [
          ["state", "Reads live game, camera, clock, and loaded mod state, plus the newest host warning or error of each kind as `host_diag` (`GET /state`)."],
          ["tree", "Reads the live semantic `UiNode` tree emitted by Marrow mods (`GET /tree`)."],
          ["act <json|shorthand>", "Posts any `POST /act` JSON payload (or shorthand: `key`, `click`, `slider`, `toggle`, `cmd`, `reload`). `ok` means queued: a `click`, `slider`, or `text` that no widget takes on the next frame is a warning in `logs`."],
          ["cmd <text>", "Submits a slash command or chat message via `POST /act` (`\"type\":\"cmd\"`)."],
          ["goto <x> <y> <z>", "Pathfinds to an integer block coordinate using `ai.AStar3D` with stuck detection."],
          ["look <yaw> <pitch>", "Turns the camera to the given yaw and pitch angles in degrees (or pass `{\"type\":\"look\",\"at\":[x,y,z]}` to `act`)."],
          ["place <x> <y> <z>", "Places the held block onto the target integer coordinate (use `cmd \"/setblock <x> <y> <z> <id>\"` for a specific block)."],
          ["interact <x> <y> <z> [face]", "Right-clicks a block or entity (opens screens, toggles switches). Optional `face`: `down|up|north|south|west|east` or `0..5`."],
          ["wait --frames <n>", "Pauses wall time and advances an exact number of rendered frames (`POST /wait`)."],
          ["shot -o <file.png>", "Captures a PNG (`--stage final|world|ui`, optional `--region x,y,w,h`)."],
          ["bench / logs", "Reads frame-time telemetry (`GET /bench`) or log ring entries (`GET /logs?since=<seq>`)."],
          ["POST /act (JSON)", "Covers additional verbs: `dig`, `attack`, `fill_blocks`, `click_slot`, `teleport`, `give`, `spawn_entity`, `save_world`, `reload_world`, `set_time`, `set_weather`, and more."],
          ["GET /events", "Reads structured bot events (job done, chat, damage, stuck) via loopback HTTP."],
          ["POST /record/start|stop", "Records `.mp4`, `.webm`, or lossless `.mvid` in `realtime` or `fixed_step` pacing (`GET /record/status`)."],
          ["GET /trace/export", "Exports a Perfetto-compatible timing trace after `POST /trace/start` and `POST /trace/stop`."],
        ],
      },
      { type: "h2", id: "recording", text: "Realtime vs. fixed-step video" },
      {
        type: "p",
        text: "`marrow/video` manages a zero-stall PBO ring (`PboRing`) and deterministic frame pacer (`RecordPacer`). Pick the pacing mode and container that fit your task:",
      },
      {
        type: "list",
        items: [
          "`pace: \"realtime\"` drops or skips frames if the GPU falls behind, matching what a live player sees.",
          "`pace: \"fixed_step\"` locks simulation time to the recording framerate (for example 60 fps = 1 frame per step) so two runs with the same `--seed` produce frame-identical video even on different machines.",
          "`.mp4` streams to `ffmpeg` for compact shareable clips; `.mvid` is Marrow's built-in pure-Blood RLE RGBA8 container with zero external encoder dependency. Convert PNG, MP4, or `.mvid` outputs to WebP or VP9 WebM with `marrow encode-web`, or run the full docs manifest with `marrow capture-docs`.",
        ],
      },
      { type: "h2", id: "example", text: "Script a capture and diff two frames" },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# Read PORT and TOKEN from <gameDir>/.marrow/control.json
marrow drive goto 0 64 0
marrow drive look 0 12
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"clip.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 30
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"
marrow drive shot --stage final -o after.png
marrow diff-png before.png after.png --diff-out diff.png --json`,
      },
      {
        type: "p",
        text: "For pure-Blood CI and recording workflows, validate specs with `marrow e2e --validate --dir tests/e2e/scenarios`, run property tests across all 8 suites with `marrow prop` (`800/800` checks), record a headless clip plus contact sheet with `marrow record --scenario tests/e2e/scenarios/shaders_showcase_record.json --out clip.webm --contact-sheet sheet.png`, check golden PNGs with `marrow snapshot --actual <dir> --golden <dir>` (`--update` to refresh intentional changes), and verify parity crops with `marrow parity --cases <path> --strict`. For scale, legacy-JAR audits, and baseline receipts, use native `marrow audit-mods`, `marrow gen-200-mods`, and `marrow extract-baselines`. The workspace holds **73** packages (`Tier 0..7`, **387** edges, **0** cycles, **0** refused tests, **0** strict-wiring violations) and **41/41** registered `host-core` suites (`marrow-agent-core.jar`, `cfc5057a`, `0` warnings, `0` unregistered, `NativeShaderBridgeTest` `315` checks, `CrossLangWireTest` `952/952` on JDK 25 FFM, forced JNI, and JRE 8; 41 on JDK 25 with `0` `sun.misc.Unsafe` warnings, 3 repeated with forced JNI, 41 on JRE 8 when available) across `1.7.10`, `1.21.1`, and `26.1.2`.",
      },
      { type: "h2", id: "mcp", text: "Connect an MCP client" },
      {
        type: "p",
        text: "Run `marrow mcp` over stdio JSON-RPC 2.0 so coding agents can inspect the semantic UI tree, click widgets, step frames, read logs, and capture screenshots without scraping pixels.",
      },
      {
        type: "code",
        lang: "json",
        label: "mcp.json",
        code: `{
  "mcpServers": {
    "marrow": {
      "command": "marrow",
      "args": ["mcp", "--game-dir", "/path/to/minecraft"]
    }
  }
}`,
      },
    ],
  },
  {
    slug: "sharing-and-kits",
    group: "Test & ship",
    title: "Bundling & sharing UI kits",
    short: "Bundling & kits",
    readTime: "3 min",
    summary: "Publish mods, reusable libraries, UI kits, and modpacks as source-only .marrow archives with SemVer ranges and a non-transitive capability firewall.",
    blocks: [
      {
        type: "p",
        text: "Every shareable package uses one `marrow.blood` manifest tagged with a `manifest.PkgKind`. Packs never ship precompiled binaries; they distribute source-only `.marrow` archives alongside a BLAKE3-verified `.clot` pack image.",
      },
      { type: "h2", id: "kinds", text: "Four package kinds" },
      {
        type: "table",
        headers: ["Kind", "Manifest header", "When to use it"],
        rows: [
          [".Mod", "`Mod { ... }`", "Stateful runtime mod with its own slot in the fused mod table."],
          [".Library", "`Library { ... }`", "Reusable logic, math, or codecs with zero hook-slot overhead."],
          [".Kit", "`Kit { ... }`", "Composable UI, network, or gameplay kit consumed by other mods."],
          [".Pack", "`Pack { ... }`", "Root modpack pinning dependency versions and explicit capability grants."],
        ],
      },
      { type: "h2", id: "manifests", text: "Authoring a Kit and a Pack" },
      {
        type: "p",
        text: "Dependencies use standard SemVer ranges (`^0.1.0`, `>=0.1.0, <0.3.0`, or bare strings for `*`) resolved by `marrow/semver`. You can also declare virtual `provides` tokens, `optional_deps`, and `breaks` constraints.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "Kit manifest",
            lang: "blood",
            code: `Kit {
    id: "ember-kit"
    name: "Ember UI Kit"
    version: "0.2.0"
    license: "MIT"
    authors: ["Your Name"]
    provides: ["ui.forge-theme@1"]
    exports: ["ember_kit.panel", "ember_kit.gauge"]
    deps: []
}`,
          },
          {
            label: "Pack manifest",
            lang: "blood",
            code: `Pack {
    id: "ember-pack"
    name: "Ember Pack"
    version: "1.0.0"
    license: "MIT"
    mc: ["26.1.2"]
    deps: [
        Dep { id: "ember", req: "^0.2.0" },
        Dep { id: "ember-kit", req: ">=0.2.0, <0.4.0" },
    ]
    optional_deps: ["coords"]
    breaks: [Dep { id: "legacy-ember", req: "<1.0.0" }]
    // Only the root Pack can approve privileged host caps.
    allow_caps: []
}`,
          },
        ],
      },
      { type: "h2", id: "firewall", text: "Non-transitive capability firewall" },
      {
        type: "p",
        text: "Capabilities never leak across dependencies. If a library asks for `.Fs`, `.NetRaw`, or `.Process`, a downstream mod cannot silently inherit or approve it. Only the user's root `.Pack` can grant privileged caps via `allow_caps`. Nested `Pack` entries are rejected.",
      },
      { type: "h2", id: "archives", text: "Source-only .marrow archives" },
      {
        type: "list",
        items: [
          "Every archive begins with the `MRWPKG01` magic header and is bounded to 4,096 entries, 64 MiB uncompressed, and a 100:1 expansion ratio (rejecting zip bombs and path traversal).",
          "`manifest.validate_marrow_archive` rejects forbidden precompiled binary extensions (`.dll`, `.so`, `.dylib`, `.exe`, `.class`, `.jar`, `.wasm`).",
          "Only Blood source and static assets are distributed. `marrow fuse --compile` accepts a single mod directory or a parent `mods/` directory (run `marrow sdk install` once, or pass `--sdk <dir>` / set `MARROW_SDK` out-of-tree), defaults to `--release`, auto-harvests `MCNT`, supports `--assets-from` and `--merge-clot`, compiles external Blood mods into embedded `BWIN`/`BMAC`/`BLNX` (`BMOD` alias) alongside `MMAP`, `MCPT`, and `ASSET_VFS`, and writes `pack.clot` locally.",
        ],
      },
      { type: "h2", id: "inspect-tree", text: "Fuse, inspect the tree, and lock" },
      {
        type: "p",
        text: "Use `marrow tree` to review the resolved dependency graph, `marrow fuse --compile` to build a single mod or a parent `mods/` directory into a BLAKE3-verified `pack.clot`, and `marrow inspect --json` to verify the digest and list sections, `bin_tables`, and `class_patches`.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow tree ./mods
marrow fuse --compile ./mods -o pack.clot --mc 26.1.2 --assets-from ./jars --merge-clot ./extra.clot
marrow inspect pack.clot --json`,
      },
      {
        type: "p",
        text: "`marrow fuse` writes `marrow.lock` v2 (`format_version: 2`, with per-mod 64-character lowercase `blake3_hex`, `caps_mask`, and `hooks_mask`) and `generated_dispatch.blood` beside `pack.clot`. Override either path with `--lock <marrow.lock>` or `--dispatch <generated_dispatch.blood>`. To generate synthetic heterogeneous packs, audit legacy mod directories, or refresh baseline receipts, use `marrow gen-200-mods`, `marrow audit-mods`, and `marrow extract-baselines` (part of the **41 CLI commands**). See [Your first mod](/docs/first-mod/) for a full walkthrough.",
      },
    ],
  },
];