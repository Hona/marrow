---
title: Redstone
description: Emit and read cycle-safe 16-channel signals with graph.RedstoneNet, prove a closed loop terminates with zero allocations, toggle a lever headlessly, and compare frames.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Build an **Ember Relay** (`ember:ember_relay`) backed by `graph.RedstoneNet`. It carries 16 isolated channels (`0..15`), reduces signals per connected component with OR-max (clamped to `15`), and never recurses. A closed wire loop cannot overflow the stack.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Add `.WorldRead` and `.WorldWrite` to `caps`; hook `.ServerTick`
  - `package.blood` Requires `Dep { name: "graph", caps: [] }`
  - `redstone.blood` `CsrGraph`, `RedstoneNet`, and 16-channel relay logic
  - `redstone_tests.blood` Cyclic loop, OR-max, clamp, and zero-alloc budget tests
:::

## 2. Wire a cycle-safe 16-channel loop {#code}

Vanilla redstone walks neighbor updates recursively. `graph.RedstoneNet.evaluate` skips recursion: it groups nodes into connected components on a `CsrGraph`, then takes the maximum input per channel in one linear pass. Pre-size the buffers once so every tick allocates zero bytes.

```blood title=ember/redstone.blood
namespace ember

/// Primary Ember signal channel inside the 16-channel bundle (0..15).
pub const RELAY_CHANNEL: u8 = 3u8

/// Secondary alarm channel isolated from `RELAY_CHANNEL`.
pub const ALARM_CHANNEL: u8 = 12u8

/// Set to `true` to invert the output signal sent to adjacent lamps.
pub const RELAY_INVERT: bool = false

/// Holds a static `CsrGraph` and reusable 16-channel `RedstoneNet`.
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
}
```

:::details Show redstone_tests.blood (cycle safety & zero-alloc budget)
```blood title=ember/redstone_tests.blood
namespace ember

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
}
```
:::

## 3. Test and fuse {#build}

Run `marrow test ember` to confirm the `@budget(max_heap_allocs: 0)` wrapper and cyclic test pass, then fuse the pack.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Hot-reload a NOT gate with marrow dev {#tweak}

With `marrow dev ember` running, flip `RELAY_INVERT` to `true` and save. The loop now turns the output lamp off when the lever is pulled, with zero restart.

```blood title=ember/redstone.blood
// Before:
// pub const RELAY_INVERT: bool = false
// After:
pub const RELAY_INVERT: bool = true
```

## 5. Toggle the lever headlessly {#drive}

Place a `2x2` ring of relays between a lever and a redstone lamp, capture the unpowered frame, flip the lever with `marrow drive interact`, and capture the lit frame.

:::tabs
```sh label=CLI
marrow drive act '{"type":"fill_blocks","min":[0,64,2],"max":[1,64,3],"id":"ember:ember_relay"}'
marrow drive cmd "/setblock -1 64 2 minecraft:lever"
marrow drive cmd "/setblock 2 64 3 minecraft:redstone_lamp"
marrow drive look 0 29
marrow drive wait --frames 4
marrow drive shot --stage final -o redstone-off.png
marrow drive interact -1 64 2
marrow drive wait --frames 4
marrow drive shot --stage final -o redstone-on.png
```

```json label=MCP
[
  { "tool": "mc_act", "arguments": { "type": "fill_blocks", "min": [0, 64, 2], "max": [1, 64, 3], "id": "ember:ember_relay" } },
  { "tool": "mc_act", "arguments": { "type": "interact", "pos": [-1, 64, 2], "face": "east", "u": 0.5, "v": 0.5, "sneak": false } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

:::compare
![Lever off](/media/docs/first-redstone-compare-before.webp)

![Lever on](/media/docs/first-redstone-compare-after.webp)
:::

The 2x2 relay ring settles in one linear pass and powers the lamp without recursion.

## 6. Comparators, hoppers, and droppers {#vanilla-interop}

Vanilla blocks can also read comparator output from a `MarrowBlock` and move items in or out through `WorldlyContainer`. All four calls are server-only and require `.WorldWrite`:

- **Comparator output:** Call `marrow.WorldWrite.comparator_set(dim, x, y, z, level)` with `0..=15` (clamped). The host marks that block type as an analog output source and calls `updateNeighbourForOutputSignal` so adjacent comparators (and comparators reading through one solid block) update. Decorative blocks that never call `comparator_set` stay transparent to comparators reading through them. Stored levels clear on `0`, block break or replace, chunk unload, and world reset.
- **Publish hopper/dropper slots:** Call `marrow.WorldWrite.container_publish_slot(dim, x, y, z, spec)` with a `marrow.PublishedSlotSpec` (up to `128` slots per block, `16,384` active positions, `65,536` total slots, count and limit `0..=99`, per-face `insert_mask` and `extract_mask` using `1 << face`). Pass `expected_seq: 0` for a fresh bind, and the latest `seq` for updates.
- **Drain ordered changes:** Between server ticks the host holds the published slot table as the truth. Call `marrow.WorldWrite.container_drain_deltas(mut out)` at the start of your server tick (and before saving or dropping items on break) to apply every vanilla insert or extract in strict `seq` order. If a slot has undrained deltas, `container_publish_slot` returns `PUBLISHED_SLOT_PENDING_DELTAS`. If `expected_seq` is stale, it returns `PUBLISHED_SLOT_STALE_SEQ`.
- **Components and filters:** Slots are plain-only by default and reject stacks with non-empty data component patches so enchanted or custom-data items are never stripped. Set `PUBLISHED_SLOT_ALLOW_COMPONENTS` to accept and preserve interned `MCP1` `meta_id` values, and `PUBLISHED_SLOT_FILTERED` (optionally with `PUBLISHED_SLOT_FILTER_MATCH_META`) to restrict inserts.
- **Unpublish and reload:** Call `marrow.WorldWrite.container_unpublish(dim, x, y, z, slot)` (or `PUBLISHED_SLOT_ALL` for the whole block). Unpublishing, block removal, chunk unload, and mod unload stop hopper I/O immediately while keeping undrained deltas queued for the owning `mod_id` so nothing is lost or doubled across a reload.
