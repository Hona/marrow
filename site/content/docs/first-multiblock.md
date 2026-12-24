---
title: Multiblocks
description: Turn hollow framed Ember Bricks into a 3x3x3 to 18x18x18 Ember Kiln with MultiblockSolver, report exact (x, y, z) errors, and compare broken vs. formed frames headlessly.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Turn a hollow framed shell of **Ember Bricks** into an **Ember Kiln** sized anywhere from `3x3x3` to `18x18x18`. Then place it headlessly on vanilla Minecraft (`1.7.10` standalone live capture `10/10` cold-start `200 OK` with `fboEnable:true` and zero Forge, plus `1.21.1` and `26.1.2`), break one corner to highlight the exact `(x, y, z)` error, and put it back to watch it form.

## 1. Where every file lives {#files}

Add the pure `graph` package to `ember/package.blood` and keep the kiln solver in its own file next to your existing `ember` sources:

:::files
- `ember/`
  - `marrow.blood` Add `.WorldRead` and `.Hud` to `caps`; hooks `.Init`, `.ServerTick`, `.Hud2d`
  - `package.blood` Add `Dep { name: "graph", caps: [] }` and keep `unloaded: ["examples/ember/marrow.blood"]`
  - `kiln.blood` `MbSpec`, `MultiblockSolver`, and `MbPool` registry
  - `kiln_tests.blood` Validates `3x3x3`, missing corner `(x, y, z)`, and reform
:::

## 2. Define and validate the Ember Kiln {#solve}

`graph.MbSpec.hollow_framed(3u32, 18u32)` enforces a classic hollow frame: corners and edges must be `ROLE_FRAME`, faces accept `ROLE_FRAME`, `ROLE_WALL`, `ROLE_GLASS`, `ROLE_VALVE`, or `ROLE_CONTROLLER`, and the interior must be `ROLE_EMPTY`. Reuse one `MultiblockSolver` so its BFS queue and visited stamps stay allocated across checks. To store active controllers and valves across dimensions with O(1) swap-remove compaction and per-face I/O, pair `world_pool.WorldPool` (generational `WorldHandle` + `DimPos` index) with `world_pool.SidePortTable` (lockstep `[u8; 6]` transfer mode, kind mask, channel, separate `wrench_disabled` flag, and redstone mode).

| Role constant | Where the kiln allows it | Example block |
|---|---|---|
| ROLE_EMPTY | Strict interior and air outside | `minecraft:air` |
| ROLE_FRAME | All 12 edges, 8 corners, or faces | `ember:ember_bricks` |
| ROLE_GLASS | Face centers only (never corners) | `ember:kiln_glass` |
| ROLE_VALVE | Face centers for item or heat ports | `ember:kiln_valve` |
| ROLE_CONTROLLER | Face center storing kiln status | `ember:kiln_controller` |

```blood title=ember/kiln.blood
namespace ember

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

/// Creates an empty `KilnRegistry` with zero active kilns.
pub fn KilnRegistry.new() -> KilnRegistry {
    KilnRegistry {
        solver: graph.MultiblockSolver.new()
        pool: graph.MbPool.new()
        last_result: .None
    }
}

/// Validates a YZX role volume starting at `(start_x, start_y, start_z)`.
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

/// Unregisters any formed kiln containing `(x, y, z)` when that block breaks.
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
            "Formed: ${res.volume} blocks (${res.interior_vol} interior)",
            16.0f32,
            30.0f32,
            0x6BD586FFu32,
        )
    } else if res.err_code == graph.MB_ERR_BAD_FRAME {
        marrow.Ui.text(
            "ember:kiln:err",
            "Missing frame at (${res.err_x}, ${res.err_y}, ${res.err_z})",
            16.0f32,
            30.0f32,
            0xFF6B6BFFu32,
        )
    }
}
```

:::details Show kiln_tests.blood (valid, broken corner, reform)
```blood title=ember/kiln_tests.blood
namespace ember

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
}
```
:::

## 3. Test and fuse into pack.clot {#build}

Run your unit tests with zero JVM startup, then fuse `ember` into a single `pack.clot` image.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Hot-reload a rule with marrow dev {#tweak}

Start `marrow dev ember` and require at least one valve on the shell. Save the file and re-check the kiln: the solver immediately reports `MB_ERR_MISSING_VALVE` without restarting Minecraft.

```blood title=ember/kiln.blood
// Before:
// pub const KILN_MIN_VALVES: u32 = 0u32
// After:
pub const KILN_MIN_VALVES: u32 = 1u32
```

## 5. Build, break, and reform headlessly {#drive}

Launch vanilla Minecraft with `--agent --headless --seed 0x6D6172726F77`. Fill a `3x3x3` cube of `ember:ember_bricks`, hollow the center block, break corner `(2, 66, 4)` for the broken frame, then place it back for the formed frame.

:::tabs
```sh label=CLI
marrow drive goto -1 64 1
marrow drive look -45 12
marrow drive act '{"type":"fill_blocks","min":[0,64,2],"max":[2,66,4],"id":"ember:ember_bricks"}'
marrow drive act '{"type":"fill_blocks","min":[1,65,3],"max":[1,65,3],"id":"minecraft:air"}'
marrow drive act '{"type":"dig","pos":[2,66,4],"face":"up"}'
marrow drive wait --frames 4
marrow drive shot --stage final -o kiln-broken.png
marrow drive cmd "/setblock 2 66 4 ember:ember_bricks"
marrow drive wait --frames 4
marrow drive shot --stage final -o kiln-formed.png
```

```json label=MCP
[
  { "tool": "mc_act", "arguments": { "type": "fill_blocks", "min": [0, 64, 2], "max": [2, 66, 4], "id": "ember:ember_bricks" } },
  { "tool": "mc_act", "arguments": { "type": "fill_blocks", "min": [1, 65, 3], "max": [1, 65, 3], "id": "minecraft:air" } },
  { "tool": "mc_act", "arguments": { "type": "dig", "pos": [2, 66, 4], "face": "up" } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } },
  { "tool": "mc_act", "arguments": { "type": "place", "pos": [2, 66, 4], "face": "up", "hotbar_slot": 0 } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

:::compare
![Broken corner](/media/docs/first-multiblock-compare-before.webp)

![Corner restored](/media/docs/first-multiblock-compare-after.webp)
:::

Both shots share seed 0x6D6172726F77 and the same camera pose. Only the corner brick at (2, 66, 4) changed.
