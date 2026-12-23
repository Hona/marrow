import type { DocBlock, DocPage } from "../docsTypes";

const HOST_BRIDGE_STATUS: DocBlock = {
  type: "callout",
  tone: "status",
  title: "Status",
  text: "The Blood packages, `SimHostV2` tests, `marrow fuse --compile` (defaults to `--release`, auto-harvests `MCNT`, supports `--assets-from` and `--merge-clot`, single mod or parent mods folder, out-of-tree via `marrow sdk install` / `--sdk` / `MARROW_SDK`, emitting `pack.clot` + `marrow.lock` v2 with `blake3_hex`), standalone `1.7.10` live capture (`10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge), and standalone `1.21.1` / `26.1.2` host bridge work today. Full live `marrow.World` host mirroring continues expanding. Across the docs, **22/60** media files were recaptured live on standalone `26.1.2` (`Mojangles`), while **38/60** await remaining live runtime primitives.",
};

export const SYSTEMS_EXTRA_GUIDES: DocPage[] = [
  // -------------------------------------------------------------------------
  // 1. Your first multiblock
  // -------------------------------------------------------------------------
  {
    slug: "first-multiblock",
    group: "Systems",
    title: "Multiblocks",
    short: "Multiblocks",
    readTime: "5 min",
    summary:
      "Turn hollow framed Ember Bricks into a 3x3x3 to 18x18x18 Ember Kiln with MultiblockSolver, report exact (x, y, z) errors, and compare broken vs. formed frames headlessly.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Turn a hollow framed shell of **Ember Bricks** into an **Ember Kiln** sized anywhere from `3x3x3` to `18x18x18`. Then place it headlessly on vanilla Minecraft (`1.7.10` standalone live capture `10/10` cold-start `200 OK` with `fboEnable:true` and zero Forge, plus `1.21.1` and `26.1.2`), break one corner to highlight the exact `(x, y, z)` error, and put it back to watch it form.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Add the pure `graph` package to `ember/package.blood` and keep the kiln solver in its own file next to your existing `ember` sources:",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Add `.WorldRead` and `.Hud` to `caps`; hooks `.Init`, `.ServerTick`, `.Hud2d`" },
          { path: "package.blood", note: "Add `Dep { name: \"graph\", caps: [] }` and keep `unloaded: [\"examples/ember/marrow.blood\"]`" },
          { path: "kiln.blood", note: "`MbSpec`, `MultiblockSolver`, and `MbPool` registry" },
          { path: "kiln_tests.blood", note: "Validates `3x3x3`, missing corner `(x, y, z)`, and reform" },
        ],
      },
      { type: "h2", id: "solve", text: "2. Define and validate the Ember Kiln" },
      {
        type: "p",
        text: "`graph.MbSpec.hollow_framed(3u32, 18u32)` enforces a classic hollow frame: corners and edges must be `ROLE_FRAME`, faces accept `ROLE_FRAME`, `ROLE_WALL`, `ROLE_GLASS`, `ROLE_VALVE`, or `ROLE_CONTROLLER`, and the interior must be `ROLE_EMPTY`. Reuse one `MultiblockSolver` so its BFS queue and visited stamps stay allocated across checks. To store active controllers and valves across dimensions with O(1) swap-remove compaction and per-face I/O, pair `world_pool.WorldPool` (generational `WorldHandle` + `DimPos` index) with `world_pool.SidePortTable` (lockstep `[u8; 6]` transfer mode, kind mask, channel, separate `wrench_disabled` flag, and redstone mode).",
      },
      {
        type: "table",
        headers: ["Role constant", "Where the kiln allows it", "Example block"],
        rows: [
          ["ROLE_EMPTY", "Strict interior and air outside", "`minecraft:air`"],
          ["ROLE_FRAME", "All 12 edges, 8 corners, or faces", "`ember:ember_bricks`"],
          ["ROLE_GLASS", "Face centers only (never corners)", "`ember:kiln_glass`"],
          ["ROLE_VALVE", "Face centers for item or heat ports", "`ember:kiln_valve`"],
          ["ROLE_CONTROLLER", "Face center storing kiln status", "`ember:kiln_controller`"],
        ],
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/kiln.blood",
        code: `namespace ember

/// Minimum Ember Kiln edge length in blocks.
pub const KILN_MIN_SIZE: u32 = 3u32

/// Maximum Ember Kiln edge length in blocks.
pub const KILN_MAX_SIZE: u32 = 18u32

/// Minimum valve blocks required on kiln faces.
pub const KILN_MIN_VALVES: u32 = 0u32

/// Owns the reusable solver and active kiln pool.
pub struct KilnRegistry {
    /// Reusable iterative BFS multiblock solver.
    pub solver: graph.MultiblockSolver
    /// Spatial index of formed kilns across dimensions.
    pub pool: graph.MbPool
    /// Most recent validation result for HUD error display.
    pub last_result: Option<graph.MbResult>
}

/// Returns the hollow framed rule spec for an Ember Kiln.
pub fn kiln_spec() -> graph.MbSpec {
    let spec: graph.MbSpec = graph.MbSpec.hollow_framed(KILN_MIN_SIZE, KILN_MAX_SIZE)
    spec.min_valves = KILN_MIN_VALVES
    spec
}

/// Creates an empty \`KilnRegistry\` with zero active kilns.
pub fn KilnRegistry.new() -> KilnRegistry {
    KilnRegistry {
        solver: graph.MultiblockSolver.new()
        pool: graph.MbPool.new()
        last_result: .None
    }
}

/// Validates a YZX role volume starting at \`(start_x, start_y, start_z)\`.
/// Registers the formed kiln when valid, or records the exact failing coordinate.
pub fn validate_kiln(
    mut reg: KilnRegistry,
    dim: i32,
    origin_x: i32,
    origin_y: i32,
    origin_z: i32,
    size_x: u32,
    size_y: u32,
    size_z: u32,
    roles: [u8],
    start_x: i32,
    start_y: i32,
    start_z: i32,
) -> Option<u32> {
    let res: graph.MbResult = graph.MultiblockSolver.validate(
        mut reg.solver,
        kiln_spec(),
        origin_x,
        origin_y,
        origin_z,
        size_x,
        size_y,
        size_z,
        roles,
        start_x,
        start_y,
        start_z,
    )
    reg.last_result = .Some(res)
    if !res.valid {
        return .None
    }
    graph.MbPool.register(mut reg.pool, dim, res)
}

/// Unregisters any formed kiln containing \`(x, y, z)\` when that block breaks.
pub fn on_kiln_block_broken(mut reg: KilnRegistry, dim: i32, x: i32, y: i32, z: i32) -> Option<u32> {
    let packed: u64 = graph.pack_pos(x, y, z)
    graph.MbPool.on_block_broken(mut reg.pool, dim, packed)
}

/// Draws a crisp integer-aligned status line showing formed volume or exact error coords.
pub fn draw_kiln_hint(res: graph.MbResult) needs { marrow.Ui } {
    if !marrow.Ui.panel("ember:kiln", "Ember Kiln", marrow.rect(8.0f32, 8.0f32, 224.0f32, 46.0f32)) {
        return
    }
    if res.valid {
        marrow.Ui.text(
            "ember:kiln:ok",
            "Formed: \${res.volume} blocks (\${res.interior_vol} interior)",
            16.0f32,
            30.0f32,
            0x6BD586FFu32,
        )
    } else if res.err_code == graph.MB_ERR_BAD_FRAME {
        marrow.Ui.text(
            "ember:kiln:err",
            "Missing frame at (\${res.err_x}, \${res.err_y}, \${res.err_z})",
            16.0f32,
            30.0f32,
            0xFF6B6BFFu32,
        )
    }
}`,
        disclosureLabel: "Show kiln_tests.blood (valid, broken corner, reform)",
        disclosureCode: {
          lang: "blood",
          label: "ember/kiln_tests.blood",
          code: `namespace ember

priv fn fill_box_3x3x3() -> Vec<u8> {
    let roles: Vec<u8> = Vec.filled<u8>(27u64, graph.ROLE_FRAME)
    let center: u64 = graph.mb_index(1u32, 1u32, 1u32, 3u32, 3u32)
    roles[center] = graph.ROLE_EMPTY
    roles
}

test "kiln forms, pinpoints broken corner, and reforms" {
    let reg: KilnRegistry = KilnRegistry.new()
    let roles: Vec<u8> = fill_box_3x3x3()

    let id: Option<u32> = validate_kiln(
        mut reg, 0i32, 0i32, 64i32, 2i32, 3u32, 3u32, 3u32, roles.view_of(), 0i32, 64i32, 2i32,
    )
    assert id is .Some(_)
    let .Some(ok) = reg.last_result else {
        assert false
        return
    }
    assert ok.valid && ok.err_code == graph.MB_OK
    assert ok.volume == 27u32
    assert ok.interior_vol == 1u32

    // Break top corner (2, 66, 4) -> local (2, 2, 2).
    assert on_kiln_block_broken(mut reg, 0i32, 2i32, 66i32, 4i32) is .Some(_)
    roles[graph.mb_index(2u32, 2u32, 2u32, 3u32, 3u32)] = graph.ROLE_EMPTY

    let broken: Option<u32> = validate_kiln(
        mut reg, 0i32, 0i32, 64i32, 2i32, 3u32, 3u32, 3u32, roles.view_of(), 0i32, 64i32, 2i32,
    )
    assert broken is .None
    let .Some(err) = reg.last_result else {
        assert false
        return
    }
    assert err.err_code == graph.MB_ERR_BAD_FRAME
    assert err.err_x == 2i32
    assert err.err_y == 66i32
    assert err.err_z == 4i32

    // Put the corner back and confirm it reforms.
    roles[graph.mb_index(2u32, 2u32, 2u32, 3u32, 3u32)] = graph.ROLE_FRAME
    let reformed: Option<u32> = validate_kiln(
        mut reg, 0i32, 0i32, 64i32, 2i32, 3u32, 3u32, 3u32, roles.view_of(), 0i32, 64i32, 2i32,
    )
    assert reformed is .Some(_)
    assert graph.MbPool.len(reg.pool) == 1u32
}`,
        },
      },
      { type: "h2", id: "build", text: "3. Test and fuse into pack.clot" },
      {
        type: "p",
        text: "Run your unit tests with zero JVM startup, then fuse `ember` into a single `pack.clot` image.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "tweak", text: "4. Hot-reload a rule with marrow dev" },
      {
        type: "p",
        text: "Start `marrow dev ember` and require at least one valve on the shell. Save the file and re-check the kiln: the solver immediately reports `MB_ERR_MISSING_VALVE` without restarting Minecraft.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/kiln.blood",
        code: `// Before:
// pub const KILN_MIN_VALVES: u32 = 0u32
// After:
pub const KILN_MIN_VALVES: u32 = 1u32`,
      },
      { type: "h2", id: "drive", text: "5. Build, break, and reform headlessly" },
      {
        type: "p",
        text: "Launch vanilla Minecraft with `--agent --headless --seed 0x6D6172726F77`. Fill a `3x3x3` cube of `ember:ember_bricks`, hollow the center block, break corner `(2, 66, 4)` for the broken frame, then place it back for the formed frame.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `marrow drive goto -1 64 1
marrow drive look -45 12
marrow drive act '{"type":"fill_blocks","min":[0,64,2],"max":[2,66,4],"id":"ember:ember_bricks"}'
marrow drive act '{"type":"fill_blocks","min":[1,65,3],"max":[1,65,3],"id":"minecraft:air"}'
marrow drive act '{"type":"dig","pos":[2,66,4],"face":"up"}'
marrow drive wait --frames 4
marrow drive shot --stage final -o kiln-broken.png
marrow drive cmd "/setblock 2 66 4 ember:ember_bricks"
marrow drive wait --frames 4
marrow drive shot --stage final -o kiln-formed.png`,
          },
          {
            label: "MCP",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "fill_blocks", "min": [0, 64, 2], "max": [2, 66, 4], "id": "ember:ember_bricks" } },
  { "tool": "mc_act", "arguments": { "type": "fill_blocks", "min": [1, 65, 3], "max": [1, 65, 3], "id": "minecraft:air" } },
  { "tool": "mc_act", "arguments": { "type": "dig", "pos": [2, 66, 4], "face": "up" } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } },
  { "tool": "mc_act", "arguments": { "type": "place", "pos": [2, 66, 4], "face": "up", "hotbar_slot": 0 } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Kiln: broken corner vs. formed",
          badge: "seed 0x6D6172726F77 · identical camera",
          command:
            "marrow drive act '{\"type\":\"fill_blocks\",\"min\":[0,64,2],\"max\":[2,66,4],\"id\":\"ember:ember_bricks\"}' && marrow drive act '{\"type\":\"dig\",\"pos\":[2,66,4],\"face\":\"up\"}' && marrow drive shot --stage final -o kiln-broken.png",
          before: { label: "Broken corner", note: "unlit controller", src: "/media/docs/first-multiblock-compare-before.webp" },
          after: { label: "Corner restored", note: "formed · lit forge", src: "/media/docs/first-multiblock-compare-after.webp" },
          caption: "Both shots share seed 0x6D6172726F77 and the same camera pose. Only the corner brick at (2, 66, 4) changed.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 2. Your first redstone block
  // -------------------------------------------------------------------------
  {
    slug: "first-redstone",
    group: "Systems",
    title: "Redstone",
    short: "Redstone",
    readTime: "4 min",
    summary:
      "Emit and read cycle-safe 16-channel signals with graph.RedstoneNet, prove a closed loop terminates with zero allocations, toggle a lever headlessly, and compare frames.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Build an **Ember Relay** (`ember:ember_relay`) backed by `graph.RedstoneNet`. It carries 16 isolated channels (`0..15`), reduces signals per connected component with OR-max (clamped to `15`), and never recurses. A closed wire loop cannot overflow the stack.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Add `.WorldRead` and `.WorldWrite` to `caps`; hook `.ServerTick`" },
          { path: "package.blood", note: "Requires `Dep { name: \"graph\", caps: [] }`" },
          { path: "redstone.blood", note: "`CsrGraph`, `RedstoneNet`, and 16-channel relay logic" },
          { path: "redstone_tests.blood", note: "Cyclic loop, OR-max, clamp, and zero-alloc budget tests" },
        ],
      },
      { type: "h2", id: "code", text: "2. Wire a cycle-safe 16-channel loop" },
      {
        type: "p",
        text: "Vanilla redstone walks neighbor updates recursively. `graph.RedstoneNet.evaluate` skips recursion: it groups nodes into connected components on a `CsrGraph`, then takes the maximum input per channel in one linear pass. Pre-size the buffers once so every tick allocates zero bytes.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/redstone.blood",
        code: `namespace ember

/// Primary Ember signal channel inside the 16-channel bundle (0..15).
pub const RELAY_CHANNEL: u8 = 3u8

/// Secondary alarm channel isolated from \`RELAY_CHANNEL\`.
pub const ALARM_CHANNEL: u8 = 12u8

/// Set to \`true\` to invert the output signal sent to adjacent lamps.
pub const RELAY_INVERT: bool = false

/// Holds a static \`CsrGraph\` and reusable 16-channel \`RedstoneNet\`.
pub struct RelayLoop {
    /// Compressed sparse row graph of connected relay nodes.
    pub graph: graph.CsrGraph
    /// Cycle-safe 16-channel OR-max evaluator.
    pub net: graph.RedstoneNet
}

priv fn push_link(mut edges: Vec<graph.CsrEdge>, a: u32, b: u32) {
    edges.push(graph.CsrEdge { src: a, dst: b, w: 1u32, flags: 0u16 })
    edges.push(graph.CsrEdge { src: b, dst: a, w: 1u32, flags: 0u16 })
}

/// Builds a 4-node closed loop (0-1-2-3-0) plus a self-loop on node 0.
pub fn RelayLoop.new_ring() -> RelayLoop {
    let edges: Vec<graph.CsrEdge> = Vec.new<graph.CsrEdge>()
    push_link(mut edges, 0u32, 1u32)
    push_link(mut edges, 1u32, 2u32)
    push_link(mut edges, 2u32, 3u32)
    push_link(mut edges, 3u32, 0u32)
    edges.push(graph.CsrEdge { src: 0u32, dst: 0u32, w: 1u32, flags: 0u16 })

    let g: graph.CsrGraph = graph.CsrGraph.from_edges(4u32, edges.view_of())
    graph.CsrGraph.compute_components(mut g)
    let rn: graph.RedstoneNet = graph.RedstoneNet.new(4u32, g.comp_count)
    RelayLoop {
        graph: move g
        net: move rn
    }
}

/// Evaluates one tick with lever strength at node 0 and optional alarm strength at node 2.
pub fn step_relay(mut loop_net: RelayLoop, lever: u8, alarm: u8) -> u8 {
    graph.RedstoneNet.clear_inputs(mut loop_net.net)
    graph.RedstoneNet.set_input(mut loop_net.net, 0u32, RELAY_CHANNEL, lever)
    graph.RedstoneNet.set_input(mut loop_net.net, 2u32, ALARM_CHANNEL, alarm)
    graph.RedstoneNet.evaluate(mut loop_net.net, loop_net.graph)

    let raw: u8 = graph.RedstoneNet.read_node(loop_net.net, loop_net.graph, 3u32, RELAY_CHANNEL)
    if RELAY_INVERT {
        graph.REDSTONE_MAX - raw
    } else {
        raw
    }
}`,
        disclosureLabel: "Show redstone_tests.blood (cycle safety & zero-alloc budget)",
        disclosureCode: {
          lang: "blood",
          label: "ember/redstone_tests.blood",
          code: `namespace ember

@budget(max_heap_allocs: 0)
priv fn budget_step(mut rl: RelayLoop) -> u8 {
    step_relay(mut rl, 15u8, 0u8)
}

test "closed loop terminates, clamps at 15, and isolates channels" {
    let rl: RelayLoop = RelayLoop.new_ring()

    // Lever off -> 0 on every channel.
    assert step_relay(mut rl, 0u8, 0u8) == 0u8
    assert graph.RedstoneNet.node_mask(rl.net, rl.graph, 3u32) == 0u16

    // Two channels evaluated together; 99 clamps to REDSTONE_MAX (15).
    assert step_relay(mut rl, 12u8, 99u8) == 12u8
    assert graph.RedstoneNet.read_node(rl.net, rl.graph, 1u32, ALARM_CHANNEL) == 15u8
    assert graph.RedstoneNet.read_node(rl.net, rl.graph, 1u32, 0u8) == 0u8

    let expected_mask: u16 = (1u16 << 3u16) | (1u16 << 12u16)
    assert graph.RedstoneNet.node_mask(rl.net, rl.graph, 1u32) == expected_mask

    // Zero heap allocations on the hot tick path.
    assert budget_step(mut rl) == 15u8
}`,
        },
      },
      { type: "h2", id: "build", text: "3. Test and fuse" },
      {
        type: "p",
        text: "Run `marrow test ember` to confirm the `@budget(max_heap_allocs: 0)` wrapper and cyclic test pass, then fuse the pack.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "tweak", text: "4. Hot-reload a NOT gate with marrow dev" },
      {
        type: "p",
        text: "With `marrow dev ember` running, flip `RELAY_INVERT` to `true` and save. The loop now turns the output lamp off when the lever is pulled, with zero restart.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/redstone.blood",
        code: `// Before:
// pub const RELAY_INVERT: bool = false
// After:
pub const RELAY_INVERT: bool = true`,
      },
      { type: "h2", id: "drive", text: "5. Toggle the lever headlessly" },
      {
        type: "p",
        text: "Place a `2x2` ring of relays between a lever and a redstone lamp, capture the unpowered frame, flip the lever with `marrow drive interact`, and capture the lit frame.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `marrow drive act '{"type":"fill_blocks","min":[0,64,2],"max":[1,64,3],"id":"ember:ember_relay"}'
marrow drive cmd "/setblock -1 64 2 minecraft:lever"
marrow drive cmd "/setblock 2 64 3 minecraft:redstone_lamp"
marrow drive look 0 29
marrow drive wait --frames 4
marrow drive shot --stage final -o redstone-off.png
marrow drive interact -1 64 2
marrow drive wait --frames 4
marrow drive shot --stage final -o redstone-on.png`,
          },
          {
            label: "MCP",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "fill_blocks", "min": [0, 64, 2], "max": [1, 64, 3], "id": "ember:ember_relay" } },
  { "tool": "mc_act", "arguments": { "type": "interact", "pos": [-1, 64, 2], "face": "east", "u": 0.5, "v": 0.5, "sneak": false } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Relay loop: lever off vs. on",
          badge: "seed 0x6D6172726F77 · identical camera",
          command:
            "marrow drive interact -1 64 2 && marrow drive wait --frames 4 && marrow drive shot --stage final -o redstone-on.png",
          before: { label: "Lever off", note: "strength 0", src: "/media/docs/first-redstone-compare-before.webp" },
          after: { label: "Lever on", note: "strength 15 · lit", src: "/media/docs/first-redstone-compare-after.webp" },
          caption: "The 2x2 relay ring settles in one linear pass and powers the lamp without recursion.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 3. Your first keybind and config
  // -------------------------------------------------------------------------
  {
    slug: "first-keybind-config",
    group: "Systems",
    title: "Keybinds & config",
    short: "Keybinds & config",
    readTime: "5 min",
    summary:
      "Register a conflict-checked hotkey with marrow/input and a typed .Client/.Server config schema with marrow/content and marrow/bcfg. Edit values live without restarting.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Register two hotkeys (`G` to toggle the Ember HUD, `Shift+G` to ping the nearest kiln) with conflict detection, plus a typed `.Client` and `.Server` config schema backed by `.bcfg` text. Edit a value live and verify the change with `marrow drive` without restarting Minecraft.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Include `.Input` and `.Hud` in `caps`; hooks `.Init`, `.ClientTick`, `.Hud2d`" },
          { path: "package.blood", note: "Add `input`, `content`, `bcfg`, and `marrow` deps (`caps: []`)" },
          { path: "config.blood", note: "`KeybindRegistry`, `CfgSchema`, `CfgStore`, and `.bcfg` helpers" },
          { path: "config_tests.blood", note: "Checks hotkey conflicts, clamping, and `.bcfg` round-trips" },
        ],
      },
      { type: "h2", id: "code", text: "2. Register hotkeys and the typed schema" },
      {
        type: "p",
        text: "`input.KeybindRegistry` checks overlapping contexts and modifiers via `find_conflicts`, so `G` never collides with `Shift+G`. `content.CfgSchema` marks each field `.Client`, `.Common`, or `.Server`. When syncing multiplayer servers, `content.encode_sync_packet` serializes only `.Server` fields, and `content.decode_sync_packet` refuses to overwrite `.Client` preferences.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/config.blood",
        code: `namespace ember

/// Default HUD theme name written into a fresh \`ember.bcfg\`.
pub const DEFAULT_HUD_THEME: str = "Stone"

/// Host config key holding the serialized Ember config document.
pub const EMBER_CFG_KEY: str = "ember.settings"

/// Host config key holding user keybind overrides.
pub const EMBER_KEYS_KEY: str = "ember.keys"

/// Holds registered hotkeys alongside the typed config schema and store.
pub struct EmberSettings {
    /// Active keybind registry with tap and conflict tracking.
    pub keys: input.KeybindRegistry
    /// Index of the \`ember.toggle_hud\` keybind.
    pub idx_hud: u32
    /// Index of the \`ember.ping_kiln\` keybind.
    pub idx_ping: u32
    /// Declared typed schema for \`.Client\` and \`.Server\` settings.
    pub schema: content.CfgSchema
    /// Current validated values matching \`schema\`.
    pub store: content.CfgStore
}

/// Builds the typed \`.Client\` and \`.Server\` config schema for Ember.
pub fn build_config_schema() -> content.CfgSchema {
    let s: content.CfgSchema = content.CfgSchema.new()
    s.add(content.CfgField {
        key: "client.show_hud",
        label: "Show HUD",
        comment: "Display the Ember status plate",
        scope: content.CfgScope.Client,
        kind: content.CfgKind.Bool,
        min_i: 0i64,
        max_i: 0i64,
        min_f: 0.0f64,
        max_f: 0.0f64,
        def_str: "true",
        choices: Vec.new<str>(),
    })
    s.add(content.CfgField {
        key: "client.hud_theme",
        label: "HUD Theme",
        comment: "Stone or Slate panel style",
        scope: content.CfgScope.Client,
        kind: content.CfgKind.Enum,
        min_i: 0i64,
        max_i: 0i64,
        min_f: 0.0f64,
        max_f: 0.0f64,
        def_str: DEFAULT_HUD_THEME,
        choices: ["Stone", "Slate"],
    })
    s.add(content.CfgField {
        key: "server.kiln_speed",
        label: "Kiln Speed",
        comment: "Smelting multiplier (1..10)",
        scope: content.CfgScope.Server,
        kind: content.CfgKind.Int,
        min_i: 1i64,
        max_i: 10i64,
        min_f: 0.0f64,
        max_f: 0.0f64,
        def_str: "2",
        choices: Vec.new<str>(),
    })
    s
}

/// Creates default keybinds and config values for Ember.
pub fn EmberSettings.new() -> EmberSettings {
    let keys: input.KeybindRegistry = input.KeybindRegistry.new()
    let idx_hud: u32 = input.KeybindRegistry.register(
        mut keys,
        "ember.toggle_hud",
        "Ember",
        input.KeyContext.InGame,
        input.KeyChord.from_key(input.KEY_G, input.MOD_NONE),
    )
    let idx_ping: u32 = input.KeybindRegistry.register(
        mut keys,
        "ember.ping_kiln",
        "Ember",
        input.KeyContext.InGame,
        input.KeyChord.from_key(input.KEY_G, input.MOD_SHIFT),
    )
    let schema: content.CfgSchema = build_config_schema()
    let store: content.CfgStore = content.CfgStore.from_schema(schema)
    EmberSettings {
        keys: move keys
        idx_hud: idx_hud
        idx_ping: idx_ping
        schema: move schema
        store: move store
    }
}

/// Reloads \`.bcfg\` settings and keybinds from host storage at runtime.
pub fn reload_settings(mut cfg: EmberSettings) needs { marrow.Save } {
    let raw_cfg: str = marrow.Save.cfg_get(EMBER_CFG_KEY, "")
    if raw_cfg.len() > 0u64 {
        let _: u32 = content.decode_bcfg(mut cfg.store, cfg.schema, raw_cfg)
    }
    let raw_keys: str = marrow.Save.cfg_get(EMBER_KEYS_KEY, "")
    if raw_keys.len() > 0u64 {
        let _: u32 = input.decode_bcfg(mut cfg.keys, raw_keys)
    }
}

/// Reads an optional extra note directly via \`marrow/bcfg\`.
pub fn read_custom_note(raw: str) -> str {
    let doc: bcfg.BcfgDoc = bcfg.parse(raw)
    bcfg.BcfgDoc.get_or(doc, "client.note", "Ready")
}`,
        disclosureLabel: "Show config_tests.blood (conflicts, .bcfg, server sync)",
        disclosureCode: {
          lang: "blood",
          label: "ember/config_tests.blood",
          code: `namespace ember

test "keybind conflict check, config round-trip, and server-only sync" {
    let cfg: EmberSettings = EmberSettings.new()

    // G and Shift+G do not conflict.
    let hits: [u32; 4] = [0u32; 4]
    assert input.KeybindRegistry.find_conflicts(cfg.keys, cfg.idx_hud, mut hits) == 0u32

    // Rebinding ping onto G produces a conflict.
    let same: input.KeyChord = input.KeyChord.from_key(input.KEY_G, input.MOD_NONE)
    assert input.KeybindRegistry.rebind(mut cfg.keys, cfg.idx_ping, same)
    assert input.KeybindRegistry.find_conflicts(cfg.keys, cfg.idx_hud, mut hits) == 1u32
    assert hits[0u64] == cfg.idx_ping

    // Update values and serialize with .bcfg.
    assert cfg.store.set_str(cfg.schema, "client.hud_theme", "Slate")
    assert cfg.store.set_str(cfg.schema, "server.kiln_speed", "6")
    let text: str = content.encode_bcfg(cfg.schema, cfg.store)

    let fresh: EmberSettings = EmberSettings.new()
    assert content.decode_bcfg(mut fresh.store, fresh.schema, text) == 3u32
    assert fresh.store.get_str(fresh.schema, "client.hud_theme") == .Some("Slate")
    assert fresh.store.get_int(fresh.schema, "server.kiln_speed") == .Some(6i64)

    // Sync packet carries only .Server fields.
    let pkt: Vec<u8> = content.encode_sync_packet(cfg.schema, cfg.store)
    let client_store: content.CfgStore = content.CfgStore.from_schema(cfg.schema)
    let synced: Result<u32, content.ContentError> = content.decode_sync_packet(
        mut client_store, cfg.schema, pkt.view_of(),
    )
    assert synced is .Ok(1u32)
    assert client_store.get_str(cfg.schema, "client.hud_theme") == .Some("Stone")
    assert client_store.get_int(cfg.schema, "server.kiln_speed") == .Some(6i64)
}`,
        },
      },
      { type: "h2", id: "build", text: "3. Test and fuse" },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "tweak", text: "4. Edit live without restarting" },
      {
        type: "p",
        text: "Change `client.hud_theme` and `server.kiln_speed` in your `.bcfg` file (or change `DEFAULT_HUD_THEME` in `ember/config.blood` while `marrow dev ember` is running). Call `reload_settings` to swap the theme and speed live with zero reboot. [Bloodstream](https://github.com/MarrowMC/bloodstream) uses this same `.bcfg` codec to persist its active preset (default `Off` plus 30 built-in LDR grading presets; see [Your first shaderpack with glsl](/docs/first-shaderpack-glsl/) for the presets and the GLSL `120` to `330` / `410` Core upgrader).",
      },
      {
        type: "code",
        lang: "text",
        label: "config/ember.bcfg",
        code: `# Before:
# client.hud_theme = Stone
# server.kiln_speed = 2

# After:
client.hud_theme = Slate
server.kiln_speed = 6`,
      },
      { type: "h2", id: "drive", text: "5. Verify live via marrow drive and MCP" },
      {
        type: "p",
        text: "Press `G` to open the Ember HUD, capture the Stone theme, reload the edited config, check the updated node in `marrow drive tree`, and capture the Slate theme.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `marrow drive act key G
marrow drive tree
marrow drive shot --stage ui -o config-before.png
marrow drive act cmd "/ember reload"
marrow drive wait --frames 2
marrow drive shot --stage ui -o config-after.png`,
          },
          {
            label: "MCP",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "key", "key": "G" } },
  { "tool": "mc_tree", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } },
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/ember reload" } },
  { "tool": "mc_wait", "arguments": { "frames": 2 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]`,
          },
        ],
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Live keybind rebind: G vs. Shift+G",
          badge: "seed 0x6D6172726F77 · no restart",
          command:
            "marrow drive act key G && marrow drive act cmd \"/ember reload\" && marrow drive shot --stage ui -o config-after.png",
          before: { label: "Before · G", note: "Toggle HUD", src: "/media/docs/first-keybind-config-compare-before.webp" },
          after: { label: "After · Shift+G", note: "rebound live", src: "/media/docs/first-keybind-config-compare-after.webp" },
          caption: "Both HUD plates use the same G hotkey and session. Only the .bcfg values changed.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 4. Your first advancement and quest
  // -------------------------------------------------------------------------
  {
    slug: "first-advancement",
    group: "Systems",
    title: "Advancements & quests",
    short: "Advancements & quests",
    readTime: "4 min",
    summary:
      "Unlock First Spark when a player crafts an Ember Blade using marrow/progress, drain the toast queue, claim rewards once, and capture the toast screenshot headlessly.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Unlock **First Spark** when a player crafts an **Ember Blade** (`ember:blade`), reveal a follow-up quest (**Kiln Master**), show a native toast plate, and claim the XP reward at most once. Then trigger the craft headlessly with `marrow drive act` (`click_slot`).",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Include `.Hud` in `caps`; hooks `.Init`, `.ClientTick`, `.Hud2d`" },
          { path: "package.blood", note: "Add `progress`, `content`, and `marrow` deps (`caps: []`)" },
          { path: "quests.blood", note: "`AdvTree` DAG, `TriggerRule`, toast queue, and idempotent reward claim" },
          { path: "quests_tests.blood", note: "Checks DAG validity, craft trigger, toast FIFO, and single claim" },
        ],
      },
      { type: "h2", id: "code", text: "2. Build the DAG and craft trigger" },
      {
        type: "p",
        text: "`progress.AdvTree` stores every advancement as a flat struct with up to 4 parent indices. Call `validate_acyclic` once on startup so a bad parent link can never form a cycle. `PlayerProgress.claim_reward` flips the claim bit strictly once, even if an admin revokes and re-grants the criterion later.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/quests.blood",
        code: `namespace ember

/// Trigger rule kind fired when a player crafts an item.
pub const TRIG_CRAFT: u16 = 1u16

/// Node index for the root "First Spark" advancement.
pub const ADV_FIRST_SPARK: u32 = 0u32

/// Node index for the child "Kiln Master" quest.
pub const ADV_KILN_MASTER: u32 = 1u32

/// XP granted once when claiming "First Spark".
pub const FIRST_SPARK_XP: u32 = 25u32

/// Builds Ember's two-node advancement DAG.
pub fn build_quest_tree() -> progress.AdvTree {
    let tree: progress.AdvTree = progress.AdvTree.new()

    let spark: progress.AdvNode = progress.AdvNode.task(
        1u32,
        content.id_hash("ember", "first_spark"),
        1u8,
    )
    spark.xp_reward = FIRST_SPARK_XP
    spark.show_toast = true
    let _: u32 = tree.add(spark)

    let kiln: progress.AdvNode = progress.AdvNode.task(
        2u32,
        content.id_hash("ember", "kiln_master"),
        1u8,
    )
    kiln.parent_count = 1u8
    kiln.parents = [ADV_FIRST_SPARK, 0u32, 0u32, 0u32]
    kiln.frame = progress.AdvFrame.Goal
    kiln.xp_reward = 100u32
    kiln.hidden_until_parent = true
    let _: u32 = tree.add(kiln)
    tree
}

/// Returns the trigger rule table mapping crafted items to advancement criteria.
pub fn craft_rules() -> [progress.TriggerRule; 1] {
    [
        progress.TriggerRule {
            kind: TRIG_CRAFT,
            target_hash: content.id_hash("ember", "blade"),
            node_idx: ADV_FIRST_SPARK,
            crit_bit: 0u8,
        },
    ]
}

/// Dispatches a crafted item hash and returns how many criteria changed state.
pub fn on_item_crafted(
    tree: progress.AdvTree,
    mut prog: progress.PlayerProgress,
    item_hash: u64,
    tick: u64,
) -> u32 {
    let rules: [progress.TriggerRule; 1] = craft_rules()
    progress.match_triggers(tree, rules, mut prog, TRIG_CRAFT, item_hash, tick)
}

/// Draws a sharp native Minecraft toast plate for a newly unlocked node.
pub fn draw_toast(node_idx: u32) needs { marrow.Ui } {
    if node_idx != ADV_FIRST_SPARK {
        return
    }
    if !marrow.Ui.panel("ember:toast", "Advancement Made!", marrow.rect(12.0f32, 12.0f32, 196.0f32, 46.0f32)) {
        return
    }
    marrow.Ui.text("ember:toast:name", "First Spark (+\${FIRST_SPARK_XP} XP)", 20.0f32, 34.0f32, 0xFFDF6BFFu32)
}`,
        disclosureLabel: "Show quests_tests.blood (DAG, craft trigger, single claim)",
        disclosureCode: {
          lang: "blood",
          label: "ember/quests_tests.blood",
          code: `namespace ember

test "crafting Ember Blade unlocks First Spark, queues toast, and claims once" {
    let tree: progress.AdvTree = build_quest_tree()
    assert tree.validate_acyclic()

    let prog: progress.PlayerProgress = progress.PlayerProgress.new(tree.len())
    assert !progress.is_visible(tree, prog.done.view_of(), ADV_KILN_MASTER)
    assert !prog.claim_reward(ADV_FIRST_SPARK)

    // Craft an Ember Blade at tick 120.
    let blade: u64 = content.id_hash("ember", "blade")
    assert on_item_crafted(tree, mut prog, blade, 120u64) == 1u32
    assert prog.is_done(ADV_FIRST_SPARK)
    assert progress.is_visible(tree, prog.done.view_of(), ADV_KILN_MASTER)

    // Toast queue fires once in FIFO order.
    let toasts: Vec<u32> = Vec.new<u32>()
    prog.drain_toasts(mut toasts)
    assert toasts.len() == 1u64
    assert toasts[0u64] == ADV_FIRST_SPARK

    // Idempotent reward claim: first succeeds, second returns false.
    assert prog.claim_reward(ADV_FIRST_SPARK)
    assert !prog.claim_reward(ADV_FIRST_SPARK)
    assert prog.is_reward_claimed(ADV_FIRST_SPARK)
}`,
        },
      },
      { type: "h2", id: "build", text: "3. Test and fuse" },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "tweak", text: "4. Hot-reload the reward with marrow dev" },
      {
        type: "p",
        text: "Run `marrow dev ember`, raise `FIRST_SPARK_XP` from `25u32` to `100u32`, and save. The next toast shows `+100 XP` without restarting the client.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/quests.blood",
        code: `// Before:
// pub const FIRST_SPARK_XP: u32 = 25u32
// After:
pub const FIRST_SPARK_XP: u32 = 100u32`,
      },
      { type: "h2", id: "drive", text: "5. Craft headlessly and capture the toast" },
      {
        type: "p",
        text: "Grant the ingredients, take the crafted blade via `marrow drive act` (`click_slot`), inspect `marrow drive tree` for `ember:toast`, and save a UI-stage screenshot. Over MCP, send the same `give` and `click_slot` calls through `mc_act`.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `marrow drive act '{"type":"give","id":"ember:ingot","count":2}'
marrow drive act '{"type":"give","id":"minecraft:stick","count":1}'
marrow drive act '{"type":"click_slot","screen_id":1,"rev":1,"region":"result","index":0,"action":"quick_move"}'
marrow drive wait --frames 4
marrow drive tree
marrow drive shot --stage ui -o first-spark-toast.png`,
          },
          {
            label: "MCP",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "give", "id": "ember:ingot", "count": 2 } },
  { "tool": "mc_act", "arguments": { "type": "give", "id": "minecraft:stick", "count": 1 } },
  { "tool": "mc_act", "arguments": { "type": "click_slot", "screen_id": 1, "rev": 1, "region": "result", "index": 0, "action": "quick_move" } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_tree", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]`,
          },
        ],
      },
      {
        type: "demo",
        demo: {
          mode: "single",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "First Spark advancement toast",
          badge: "seed 0x6D6172726F77 · ui stage",
          command:
            "marrow drive act '{\"type\":\"click_slot\",\"screen_id\":1,\"rev\":1,\"region\":\"result\",\"index\":0,\"action\":\"quick_move\"}' && marrow drive wait --frames 4 && marrow drive shot --stage ui -o first-spark-toast.png",
          src: "/media/docs/first-advancement-toast.webp",
          caption: "Integer-aligned First Spark advancement toast rendered over vanilla 26.1.2.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 5. Your first saved world data
  // -------------------------------------------------------------------------
  {
    slug: "first-save-data",
    group: "Systems",
    title: "Saved world data",
    short: "Saved world data",
    readTime: "5 min",
    summary:
      "Persist per-world and per-player binary data with marrow/save: MTLV v1 tagged envelopes, BLAKE3 BlobFrame snapshots, torn-write WalLog replay, SchemaPlan migrations, and zero NBT chunk limits.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Save per-world kiln counters and per-player spark totals with `marrow/save`. Every snapshot carries a 72-byte `BlobFrame` header (CRC-32 + BLAKE3-256), incremental edits go through a crash-safe `WalLog`, and `SchemaPlan` upgrades older versions cleanly with zero NBT chunk limits. Send `save_world` and `reload_world` via `marrow drive act` to confirm every bit survives.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "`marrow/save` works on pure byte buffers, so your mod needs **no** `.Fs` host capability.",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Keep `caps` minimal (`[.Machine]`); no `.Fs` needed" },
          { path: "package.blood", note: "Add `save` and `wire` deps (`caps: []`)" },
          { path: "storage.blood", note: "`BlobFrame`, `WalLog`, and `SchemaMigrator` v1 to v2 upgrade" },
          { path: "storage_tests.blood", note: "Bit-for-bit round-trip, flipped-byte error, torn WAL, migration" },
        ],
      },
      { type: "h2", id: "code", text: "2. Encode snapshots, WAL entries, and migrations" },
      {
        type: "p",
        text: "`save.encode_blob` writes a 72-byte header with a CRC-32 header checksum and a 32-byte BLAKE3 digest. When `compress` is `true`, it stores raw DEFLATE only when strictly smaller. For forward- and backward-compatible structured fields without brittle positional offsets, wrap records inside an `MTLV` v1 envelope (`packages/core/save/tlv.blood`: `8 B` header `\"MTLV\"` + `version: 1` + caller `schema_ver`, tagged `(tag: u16, wire_type: u8, payload)` fields up to `TLV_MAX_DEPTH = 32`, optional `End` sentinel, and a trailing `4 B` IEEE CRC-32 footer via `save.SaveWriter` / `save.SaveReader`). On reload, `save.wal_replay` reads every valid entry and stops at `valid_bytes` if a power loss truncated the tail. In SDK v2, `marrow.Save` (`save_blob`, `load_blob`, `mark_dirty`, `cfg_get`, `cfg_set`) persists opaque bytes with zero `.Fs` capability.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/storage.blood",
        code: `namespace ember

/// Unique 64-bit schema hash for per-world Ember data ("EMBWLD01").
pub const WORLD_SCHEMA_HASH: u64 = 0x454D_4257_4C44_3031u64

/// Current binary layout version for \`WorldEmberData\`.
pub const WORLD_SCHEMA_VERSION: u32 = 2u32

/// Migration step ID upgrading layout v1 (12 bytes) to v2 (16 bytes).
pub const STEP_V1_TO_V2: u32 = 102u32

/// WAL record kind for an incremental per-world counter delta.
pub const WAL_KIND_WORLD_DELTA: u16 = 1u16

/// WAL record kind for an incremental per-player spark update.
pub const WAL_KIND_PLAYER_SPARK: u16 = 2u16

/// Enable raw DEFLATE compression on snapshots when strictly smaller.
pub const COMPRESS_SNAPSHOTS: bool = false

/// Per-world persisted Ember kiln state (16 bytes in v2).
@derive(Copy, Eq)
pub struct WorldEmberData {
    /// Total items smelted across all kilns in this world.
    pub total_smelted: u64
    /// Current aggregate kiln heat level.
    pub kiln_heat: u32
    /// Highest recorded kiln heat (added in schema v2).
    pub peak_heat: u32
}

/// Per-player persisted Ember spark total (12 bytes).
@derive(Copy, Eq)
pub struct PlayerEmberData {
    /// Server-assigned player identifier.
    pub player_id: u32
    /// Lifetime sparks earned by this player.
    pub sparks_earned: u64
}

/// Encodes \`data\` inside an authenticated \`save.BlobFrame\`.
pub fn encode_world_snapshot(data: WorldEmberData) -> Vec<u8> {
    let raw: [u8; 16] = [0u8; 16]
    wire.put_u64_le(mut raw, 0u64, data.total_smelted)
    wire.put_u32_le(mut raw, 8u64, data.kiln_heat)
    wire.put_u32_le(mut raw, 12u64, data.peak_heat)
    save.encode_blob(WORLD_SCHEMA_HASH, WORLD_SCHEMA_VERSION, raw, COMPRESS_SNAPSHOTS)
}

/// Appends a per-player spark record to a crash-safe \`save.WalLog\`.
pub fn append_player_wal(mut log: save.WalLog, seq: u64, player: PlayerEmberData) {
    let raw: [u8; 12] = [0u8; 12]
    wire.put_u32_le(mut raw, 0u64, player.player_id)
    wire.put_u64_le(mut raw, 4u64, player.sparks_earned)
    log.append(seq, WAL_KIND_PLAYER_SPARK, raw)
}

/// Builds and validates the linear migration chain up to \`WORLD_SCHEMA_VERSION\`.
pub fn world_migrator() -> save.SchemaMigrator fails { save.SaveError } {
    let m: save.SchemaMigrator = save.SchemaMigrator.new()
    m.add_step(1u32, 2u32, STEP_V1_TO_V2)
    m.validate_chain()?
    m
}

/// Decodes a world snapshot and applies any planned \`SchemaPlan\` steps.
pub fn decode_world_snapshot(blob_bytes: [u8]) -> WorldEmberData fails { save.SaveError } {
    let dec: save.DecodedBlob = save.decode_blob(blob_bytes, 4096u32)?
    if dec.schema_hash != WORLD_SCHEMA_HASH {
        fail save.SaveError.BadMagic
    }
    let m: save.SchemaMigrator = world_migrator()?
    let plan: save.SchemaPlan = m.plan(dec.schema_version, WORLD_SCHEMA_VERSION)?
    let p: [u8] = dec.payload.view_of()

    if plan.len() == 0u64 {
        if p.len() != 16u64 {
            fail save.SaveError.Truncated
        }
        return WorldEmberData {
            total_smelted: wire.get_u64_le(p, 0u64)
            kiln_heat: wire.get_u32_le(p, 8u64)
            peak_heat: wire.get_u32_le(p, 12u64)
        }
    }

    // Apply v1 -> v2: seed peak_heat from kiln_heat.
    if p.len() != 12u64 {
        fail save.SaveError.Truncated
    }
    let heat: u32 = wire.get_u32_le(p, 8u64)
    WorldEmberData {
        total_smelted: wire.get_u64_le(p, 0u64)
        kiln_heat: heat
        peak_heat: heat
    }
}`,
        disclosureLabel: "Show storage_tests.blood (BLAKE3, torn WAL, v1 -> v2 migration)",
        disclosureCode: {
          lang: "blood",
          label: "ember/storage_tests.blood",
          code: `namespace ember

test "blob round-trip, tamper rejection, torn WAL recovery, and v1 migration" {
    let state: WorldEmberData = WorldEmberData {
        total_smelted: 12u64
        kiln_heat: 900u32
        peak_heat: 1400u32
    }
    let bytes: Vec<u8> = encode_world_snapshot(state)
    let hdr_res: Result<save.BlobFrame, save.SaveError> = try save.inspect_blob(bytes.view_of())
    assert hdr_res is .Ok(_)

    let ok_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(bytes.view_of())
    match ok_res {
        .Ok { value } => assert value == state,
        .Err { error } => {
            let _ = error
            assert false
        },
    }

    // Flip one payload byte -> BLAKE3 mismatch fails BadChecksum.
    let bad: Vec<u8> = encode_world_snapshot(state)
    bad[save.BLOB_HEADER_BYTES] = bad[save.BLOB_HEADER_BYTES] ^ 0x01u8
    let bad_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(bad.view_of())
    match bad_res {
        .Ok { value } => {
            let _ = value
            assert false
        },
        .Err { error } => assert error == save.SaveError.BadChecksum,
    }

    // Torn WAL tail drops only the unfinished record.
    let wal: save.WalLog = save.WalLog.new()
    append_player_wal(mut wal, 1u64, PlayerEmberData { player_id: 7u32, sparks_earned: 50u64 })
    let good_len: u64 = wal.len()
    append_player_wal(mut wal, 2u64, PlayerEmberData { player_id: 7u32, sparks_earned: 99u64 })
    let raw_wal: [u8] = wal.as_bytes()
    let replay: save.WalReplay = save.wal_replay(raw_wal[0u64..(raw_wal.len() - 5u64)])
    assert replay.entries.len() == 1u64
    assert replay.valid_bytes == good_len
    assert replay.truncated_tail

    // Migrate a legacy v1 blob (12 bytes) to v2.
    let v1_raw: [u8; 12] = [0u8; 12]
    wire.put_u64_le(mut v1_raw, 0u64, 4u64)
    wire.put_u32_le(mut v1_raw, 8u64, 650u32)
    let v1_blob: Vec<u8> = save.encode_blob(WORLD_SCHEMA_HASH, 1u32, v1_raw, false)
    let mig_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(v1_blob.view_of())
    match mig_res {
        .Ok { value } => {
            assert value.total_smelted == 4u64
            assert value.peak_heat == 650u32
        },
        .Err { error } => {
            let _ = error
            assert false
        },
    }
}`,
        },
      },
      { type: "h2", id: "build", text: "3. Test and fuse" },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "tweak", text: "4. Hot-reload compression with marrow dev" },
      {
        type: "p",
        text: "With `marrow dev ember` running, toggle `COMPRESS_SNAPSHOTS` to `true` and save. Large snapshots shrink automatically while tiny ones stay uncompressed.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/storage.blood",
        code: `// Before:
// pub const COMPRESS_SNAPSHOTS: bool = false
// After:
pub const COMPRESS_SNAPSHOTS: bool = true`,
      },
      { type: "h2", id: "drive", text: "5. Save and reload the world headlessly" },
      {
        type: "p",
        text: "Update the kiln counter, dump state, send `save_world` and `reload_world` via `marrow drive act`, and assert the reloaded counter and HUD match bit-for-bit.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `marrow drive act cmd "/ember smelt 12"
marrow drive state --json | tee state-before.json
marrow drive shot --stage final -o save-before.png
marrow drive act '{"type":"save_world","flush":true}'
marrow drive act '{"type":"reload_world"}'
marrow drive wait --frames 10
marrow drive state --json | tee state-after.json
marrow drive shot --stage final -o save-after.png`,
          },
          {
            label: "MCP",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/ember smelt 12" } },
  { "tool": "mc_act", "arguments": { "type": "save_world", "flush": true } },
  { "tool": "mc_act", "arguments": { "type": "reload_world" } },
  { "tool": "mc_wait", "arguments": { "frames": 10 } },
  { "tool": "mc_state", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "World save and reload: bit-for-bit match",
          badge: "seed 0x6D6172726F77 · BLAKE3 verified",
          command:
            "marrow drive act '{\"type\":\"save_world\",\"flush\":true}' && marrow drive act '{\"type\":\"reload_world\"}' && marrow drive shot --stage final -o save-after.png",
          before: { label: "Schema v1", note: "before migration", src: "/media/docs/first-save-data-compare-before.webp" },
          after: { label: "Schema v2", note: "migrated · ok", src: "/media/docs/first-save-data-compare-after.webp" },
          caption: "Both frames show identical world and player counters after a full save and reload cycle.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 6. Your first multiplayer sync
  // -------------------------------------------------------------------------
  {
    slug: "first-multiplayer-sync",
    group: "Systems",
    title: "Multiplayer sync",
    short: "Multiplayer sync",
    readTime: "5 min",
    summary:
      "Sync a kiln counter and container clicks between server and client with BitWriter/BitReader, ChunkTracker, and ScreenTable anti-dupe checks, and reject spoofed out-of-range clicks.",
    blocks: [
      {
        type: "callout",
        tone: "status",
        title: "Status",
        text: "`marrow/net`, `SimHostV2` packet tests, and `marrow.Net.send_tracking` chunk multicast all work in SDK v2.",
      },
      {
        type: "p",
        text: "**Goal:** Pack an Ember Kiln counter with `net.BitWriter` and `net.BitReader`, broadcast updates only when players watch that chunk via `net.ChunkTracker`, and guard container clicks with `net.ScreenTable` anti-dupe validation. Then verify a spoofed out-of-range click is rejected cleanly.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Add `.Net` to `caps`; hooks `.ServerTick`, `.ClientTick`, `.NetC2s`, `.NetS2c`" },
          { path: "package.blood", note: "Add `net` and `marrow` deps (`caps: []`)" },
          { path: "sync.blood", note: "Bit-packed packets, `ChunkTracker`, `DirtyFields`, and `ScreenTable`" },
          { path: "sync_tests.blood", note: "`SimHostV2` round-trip plus out-of-range and stale-revision rejections" },
        ],
      },
      { type: "h2", id: "code", text: "2. Encode packets and validate clicks" },
      {
        type: "p",
        text: "Never trust coordinates or sender IDs inside a client packet. `net.validate_click` checks seven rules in zero allocations: open session, matching `container_id`, exact `revision`, matching dimension, in-bounds `slot_idx`, finite coordinates, and squared distance from block center `(bx + 0.5, by + 0.5, bz + 0.5)` within `max_dist_sq`.",
      },
      {
        type: "p",
        text: "Pair `net.ChunkTracker` with `marrow.Net.send_tracking` so empty chunks emit zero packets and every viewer receives the update in one call. For interned item component metadata sync over `marrow:component_delta` (`MCD1`), see [Data components and legacy NBT](/docs/data-components-and-nbt/).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/sync.blood",
        code: `namespace ember

/// Channel name for server-to-client kiln counter updates.
pub const CHAN_KILN_SYNC: str = "ember:kiln_sync"

/// Channel name for client-to-server kiln slot clicks.
pub const CHAN_KILN_CLICK: str = "ember:kiln_click"

/// Dirty-field bit marking the kiln counter for broadcast.
pub const FIELD_COUNTER: u8 = 0u8

/// Maximum squared reach distance from kiln center (8.0 blocks).
pub const KILN_MAX_REACH_SQ: f64 = 64.0f64

/// Compact counter snapshot streamed to players watching a kiln chunk.
@derive(Copy, Eq)
pub struct KilnSyncMsg {
    /// Kiln container identifier.
    pub container_id: u32
    /// Total items smelted so far.
    pub smelted: u64
    /// Whether the kiln is currently burning fuel.
    pub lit: bool
}

/// Client request to interact with one slot in an open kiln screen.
@derive(Copy, Eq)
pub struct KilnClickMsg {
    /// Target container identifier.
    pub container_id: u32
    /// Zero-based slot index.
    pub slot_idx: u32
    /// Expected server screen revision (blocks replay and stale clicks).
    pub revision: u32
}

/// Server-side networking state for one showcase Ember Kiln at \`(0, 64, 2)\`.
pub struct KilnNetServer {
    /// Tracks which players are currently watching each chunk.
    pub tracker: net.ChunkTracker
    /// Tracks which fields changed since the last sync flush.
    pub dirty: net.DirtyFields
    /// Authoritative open container sessions for anti-dupe validation.
    pub screens: net.ScreenTable
    /// Reusable player ID scratch buffer for chunk viewer queries.
    pub viewers: Vec<u32>
    /// Current authoritative kiln counter.
    pub state: KilnSyncMsg
}

/// Creates a server-side \`KilnNetServer\` ready to accept viewers and clicks.
pub fn KilnNetServer.new() -> KilnNetServer {
    KilnNetServer {
        tracker: net.ChunkTracker.new()
        dirty: net.DirtyFields.new()
        screens: net.ScreenTable.new()
        viewers: Vec.new<u32>()
        state: KilnSyncMsg { container_id: 42u32, smelted: 0u64, lit: false }
    }
}

/// Encodes \`msg\` into compact varints plus 1 flag bit.
pub fn encode_kiln_sync(msg: KilnSyncMsg) -> Vec<u8> {
    let w: net.BitWriter = net.BitWriter.new()
    w.write_var_u32(msg.container_id)
    w.write_var_u64(msg.smelted)
    w.write_bit(msg.lit)
    w.finish()
}

/// Decodes a \`KilnSyncMsg\` produced by \`encode_kiln_sync\`.
pub fn decode_kiln_sync(raw: [u8]) -> KilnSyncMsg fails { net.NetError } {
    let r: net.BitReader = net.BitReader.new(raw)
    let cid: u32 = r.read_var_u32()?
    let smelted: u64 = r.read_var_u64()?
    let lit: bool = r.read_bit()?
    KilnSyncMsg { container_id: cid, smelted: smelted, lit: lit }
}

/// Encodes a client container click packet.
pub fn encode_kiln_click(msg: KilnClickMsg) -> Vec<u8> {
    let w: net.BitWriter = net.BitWriter.new()
    w.write_var_u32(msg.container_id)
    w.write_var_u32(msg.slot_idx)
    w.write_var_u32(msg.revision)
    w.finish()
}

/// Decodes a client container click packet.
pub fn decode_kiln_click(raw: [u8]) -> KilnClickMsg fails { net.NetError } {
    let r: net.BitReader = net.BitReader.new(raw)
    let cid: u32 = r.read_var_u32()?
    let slot: u32 = r.read_var_u32()?
    let rev: u32 = r.read_var_u32()?
    KilnClickMsg { container_id: cid, slot_idx: slot, revision: rev }
}

/// Opens the kiln screen for \`player_id\` and returns the assigned revision.
pub fn open_kiln_screen(mut srv: KilnNetServer, player_id: u32) -> u32 {
    srv.screens.open_screen(
        player_id,
        1u32,
        srv.state.container_id,
        0i32,
        0i32,
        64i32,
        2i32,
        KILN_MAX_REACH_SQ,
        3u32,
    )
}

/// Validates a client click against the server's tracked player pose and dimension.
pub fn apply_kiln_click(
    mut srv: KilnNetServer,
    player_id: u32,
    click: KilnClickMsg,
    px: f64,
    py: f64,
    pz: f64,
    pdim: i32,
) -> bool needs { marrow.Core } {
    let ok: bool = net.validate_click(
        srv.screens,
        player_id,
        click.container_id,
        click.slot_idx,
        click.revision,
        px,
        py,
        pz,
        pdim,
    )
    if !ok {
        marrow.Core.log(marrow.LogLevel.Warn, "rejected spoofed kiln click")
        return false
    }
    srv.state.smelted += 1u64
    srv.state.lit = true
    srv.dirty.mark(FIELD_COUNTER)
    let _: Option<u32> = srv.screens.bump_revision(player_id)
    true
}

/// Flushes a dirty kiln counter only when at least one player watches chunk \`(0, 0)\`.
pub fn flush_kiln_sync(mut srv: KilnNetServer) -> u32 needs { marrow.Net } {
    if !srv.dirty.any() {
        return 0u32
    }
    let count: u32 = srv.tracker.viewers_of_chunk(0i32, 0i32, 0i32, mut srv.viewers)
    if count == 0u32 {
        return 0u32
    }
    let pkt: Vec<u8> = encode_kiln_sync(srv.state)
    // Multicast server-to-client to players tracking chunk (0, 0) in dim 0.
    // Clients send clicks via marrow.Net.send_server(ch, bytes) and poll replies via marrow.Net.recv(ch, mut buf).
    let _: bool = marrow.Net.send_tracking(0i32, 0i32, 0i32, net.channel_hash(CHAN_KILN_SYNC), pkt.view_of())
    srv.dirty.clear()
    count
}`,
        disclosureLabel: "Show sync_tests.blood (SimHostV2 + spoofed click rejection)",
        disclosureCode: {
          lang: "blood",
          label: "ember/sync_tests.blood",
          code: `namespace ember

test "syncs counter to chunk viewers and rejects spoofed out-of-range clicks" {
    let srv: KilnNetServer = KilnNetServer.new()
    let entered: Vec<net.ChunkPos> = Vec.new<net.ChunkPos>()
    let left: Vec<net.ChunkPos> = Vec.new<net.ChunkPos>()

    // Player 7 watches chunk (0, 0); player 9 watches far chunk (5, 5).
    let near_chunks: [net.ChunkCoord; 1] = [net.ChunkCoord { cx: 0i32, cz: 0i32 }]
    let far_chunks: [net.ChunkCoord; 1] = [net.ChunkCoord { cx: 5i32, cz: 5i32 }]
    srv.tracker.update_player_chunks(7u32, 0i32, near_chunks, mut entered, mut left)
    srv.tracker.update_player_chunks(9u32, 0i32, far_chunks, mut entered, mut left)

    let rev1: u32 = open_kiln_screen(mut srv, 7u32)
    let raw_click: Vec<u8> = encode_kiln_click(KilnClickMsg {
        container_id: 42u32,
        slot_idx: 0u32,
        revision: rev1,
    })

    let sim = marrow.sim_new()
    provide { marrow.SimHostV2(sim) } {
        let parsed: Result<KilnClickMsg, net.NetError> = try decode_kiln_click(raw_click.view_of())
        match parsed {
            .Ok { value } => {
                // Valid in-range click (2.5 blocks away) succeeds and bumps revision.
                assert apply_kiln_click(mut srv, 7u32, value, 2.5f64, 64.5f64, 2.5f64, 0i32)
                assert srv.state.smelted == 1u64

                // Replaying stale rev1 is rejected.
                assert !apply_kiln_click(mut srv, 7u32, value, 2.5f64, 64.5f64, 2.5f64, 0i32)
            },
            .Err { error } => {
                let _ = error
                assert false
            },
        }

        // Spoofed click from 90 blocks away with current rev2 is rejected.
        let spoof: KilnClickMsg = KilnClickMsg {
            container_id: 42u32,
            slot_idx: 0u32,
            revision: rev1 + 1u32,
        }
        assert !apply_kiln_click(mut srv, 7u32, spoof, 90.0f64, 64.5f64, 2.5f64, 0i32)
        assert srv.state.smelted == 1u64

        // Only 1 viewer (player 7) is watching chunk (0, 0).
        assert flush_kiln_sync(mut srv) == 1u32
    }
    marrow.sim_close(move sim)
}`,
        },
      },
      { type: "h2", id: "build", text: "3. Test and fuse" },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "tweak", text: "4. Hot-reload reach distance with marrow dev" },
      {
        type: "p",
        text: "Run `marrow dev ember` and tighten `KILN_MAX_REACH_SQ` from `64.0f64` (8 blocks) to `25.0f64` (5 blocks). Newly opened kiln screens enforce the tighter reach right away.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/sync.blood",
        code: `// Before:
// pub const KILN_MAX_REACH_SQ: f64 = 64.0f64
// After:
pub const KILN_MAX_REACH_SQ: f64 = 25.0f64`,
      },
      { type: "h2", id: "drive", text: "5. Verify a spoofed click is rejected" },
      {
        type: "p",
        text: "Open the kiln screen, click slot `0` in range, teleport `90` blocks away, send a spoofed `click_slot` action, and confirm `marrow drive logs` prints `rejected spoofed kiln click`.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `marrow drive goto 2 64 2
marrow drive interact 0 64 2
marrow drive act '{"type":"click_slot","screen_id":1,"rev":1,"region":"container","index":0,"action":"pickup"}'
marrow drive wait --frames 2
marrow drive shot --stage ui -o sync-accepted.png
marrow drive act '{"type":"teleport","pos":[90.0,64.0,2.0],"dim":0,"yaw":0,"pitch":0}'
marrow drive act '{"type":"click_slot","screen_id":1,"rev":2,"region":"container","index":0,"action":"pickup"}'
marrow drive wait --frames 2
marrow drive logs --since 0
marrow drive shot --stage ui -o sync-rejected.png`,
          },
          {
            label: "MCP",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "interact", "pos": [0, 64, 2], "face": "east", "u": 0.5, "v": 0.5, "sneak": false } },
  { "tool": "mc_act", "arguments": { "type": "teleport", "pos": [90.0, 64.0, 2.0], "dim": 0, "yaw": 0, "pitch": 0 } },
  { "tool": "mc_act", "arguments": { "type": "click_slot", "screen_id": 1, "rev": 2, "region": "container", "index": 0, "action": "pickup" } },
  { "tool": "mc_logs", "arguments": { "since": 0 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]`,
          },
        ],
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Anti-dupe click check: in-range vs. spoofed",
          badge: "seed 0x6D6172726F77 · server authoritative",
          command:
            "marrow drive act '{\"type\":\"teleport\",\"pos\":[90.0,64.0,2.0],\"dim\":0,\"yaw\":0,\"pitch\":0}' && marrow drive logs --since 0",
          before: { label: "In range", note: "accepted", src: "/media/docs/first-multiplayer-sync-compare-before.webp" },
          after: { label: "Out of range", note: "rejected (403)", src: "/media/docs/first-multiplayer-sync-compare-after.webp" },
          caption: "The server increments the counter only when ScreenTable.validate_click passes every check.",
        },
      },
    ],
  },
];
