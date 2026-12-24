---
title: Coming from tech mod APIs
description: Replace incompatible IEnergyStorage, MekanismEnergy, IFluidHandler, IChemicalHandler, IHeatHandler, and IItemHandler wrappers with Marrow's single 16-byte ResourceStack, graph CSR networks, thermo integer heat, and StorageLedger.reserve_all.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Building a conduit, pipe, or machine in modded Java means wrapping five separate APIs with five different unit systems. ForgeEnergy stores `int` FE. Mekanism stores `FloatingLong` Joules (`2.5 J = 1 FE`). Forge `IFluidHandler` uses `1,000 mB` per bucket while Fabric Transfer API uses `81,000` droplets. Chemicals split into four handlers (`Gas`, `InfuseType`, `Pigment`, `Slurry`). Heat uses `double` Kelvin that drifts or turns into `NaN`. Every pipe mod ends up maintaining hundreds of lines of conversion adapters just to talk to neighboring machines.

Marrow replaces all of them with **one** 16-byte value type: `resource.ResourceStack` (an 8-byte `ResourceKey` plus an exact `i64` `amount`). Every mod simulates in the same integer base units, exchanges items, fluids, chemicals, and energy across mod boundaries through `PortBus` (`WorldRead.port_query_neighbor` / `port_slot_get` and `WorldWrite.port_register` / `port_unregister` / `port_insert` / `port_extract` / `port_transfer`, plus `WorldWrite.storage_transfer` for vanilla blocks), runs cable topology on flat `graph.CsrGraph` arrays, solves heat in integer milli-Kelvin (`thermo.HeatGrid`), and reserves multi-resource recipes atomically with `resource.StorageLedger.reserve_all`.

## At a glance {#tech-map}

| In Java tech mod APIs | In Marrow | Key difference |
|---|---|---|
| IItemHandler | `resource.ResourceStack` (`ResourceKind.Item`) | Exact `i64` count (no 2.1B `i32` cap); zero `ItemStack` copies on simulate. |
| IFluidHandler (1,000 mB) | `resource.ResourceStack` (`ResourceKind.Fluid`) | `81,000` units/bucket (`1 mB = 81`); divides cleanly by 2, 3, 9, and 1,000. |
| IChemicalHandler (4 sub-types) | `resource.ResourceStack` (`ResourceKind.Chemical`) | Gas, infuse, pigment, and slurry share one stack and `81,000` bucket scale. |
| IEnergyStorage / MekanismEnergy | `resource.ResourceStack` (`ResourceKind.Energy`) | `1 E` = `1 FE/RF` integer. Joules (`J`, `2.5x`) are **display-only**. |
| IHeatHandler (double Kelvin) | `thermo.HeatGrid` + `ResourceKind.Heat` | `1 mK` integer milli-Kelvin (`i64`). Zero floats, zero `NaN`. |
| Redstone conduit channels | `graph.RedstoneNet` + `ResourceKind.Redstone` | 16 channels (`0..15`), evaluated per connected CSR component. |
| DynamicNetwork / ConduitBundle | `graph.GridManager` + `graph.CsrGraph` | Flat SoA/CSR arrays with explicit `set_chunk_loaded` tracking. |
| Manual simulate-then-extract loop | `resource.StorageLedger.reserve_all` | All-or-nothing atomic reservation across mixed items, fluids, and energy. |

## 1. One 16-byte ResourceStack and canonical units {#tech-units}

`resource.ResourceKey` packs a 3-bit `ResourceKind` (`Item`, `Fluid`, `Chemical`, `Energy`, `Heat`, `Redstone`, `Mana`, `Experience`), a 28-bit ID (`0..0x0FFF_FFFF`), and a 32-bit `meta_hash` into one `u64`. Pairing it with an `i64` `amount` gives a 16-byte `Copy` struct (`@derive(Copy, Eq)`). Use `checked_add_i64`, `checked_sub_i64`, `sat_add_i64`, and `sat_sub_i64` so overflow is impossible.

| Domain | Canonical base unit (i64) | Constants and notes |
|---|---|---|
| Items | `1` unit = `1` item | Use `text.format_compact_count` for UI badges. |
| Fluids & chemicals | `81,000` units = `1` bucket | `FLUID_UNITS_PER_BUCKET = 81_000`, `FLUID_UNITS_PER_BOTTLE = 27_000`, `FLUID_UNITS_PER_MB = 81`. One ingot = `9,000`, one nugget = `1,000`. |
| Energy | `1 E` = `1 FE` / `1 RF` | Joules (`J`) multiply by `2.5x` **only when formatting text**. Simulation never stores `J` or floats, so FE-to-J-to-FE round-trips lose zero energy. |
| Heat | `1 mK` (milli-Kelvin) | `TEMP_ZERO_MK = 0`, `TEMP_FREEZE_WATER_MK = 273_150`, `TEMP_AMBIENT_MK = 300_000`, `TEMP_BOIL_WATER_MK = 373_150`, `TEMP_MAX_MK = 1_000_000_000`. |
| Redstone | 16 channels (`0..15`) | `graph.CHANNEL_COUNT = 16`, signal power `0..15` (`graph.REDSTONE_MAX = 15`). |
| Mana & XP | `1` canonical unit | Exact `i64` counters for magic or experience mods. |

:::compare
```java label="Forge + Mekanism"
// Separate capability probe and unit conversion per handler type:
IEnergyStorage fe = level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, face);
if (fe != null) {
    fe.receiveEnergy(1000, false);
}
IStrictEnergyHandler mek = level.getCapability(MekanismCaps.STRICT_ENERGY, pos, face);
if (mek != null) {
    // 1 FE = 2.5 J -> rounding residue possible on non-integer splits
    mek.insertEnergy(FloatingLong.create(2500.0), Action.EXECUTE);
}
IFluidHandler fluid = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, face);
if (fluid != null) {
    fluid.fill(new FluidStack(Fluids.WATER, 1000), IFluidHandler.FluidAction.EXECUTE);
}
```

```blood label=Marrow
namespace conduit

/// Pushes 1,000 E (2,500 J display) and 1 bucket of water through the same API.
pub fn push_utilities(dim: i32, x: i32, y: i32, z: i32) -> (i64, i64) needs { marrow.WorldWrite } {
    let energy_key: resource.ResourceKey = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)
    let water_key: resource.ResourceKey = resource.key_new(resource.ResourceKind.Fluid, 1u32, 0u32)

    // Positive signed_delta inserts; negative extracts; last arg is simulate.
    let e_res: marrow.TransferResult = marrow.WorldWrite.storage_transfer(
        dim, x, y, z, mesh.FACE_UP, energy_key, 1_000i64, false,
    )
    let w_res: marrow.TransferResult = marrow.WorldWrite.storage_transfer(
        dim, x, y, z, mesh.FACE_UP, water_key, resource.FLUID_UNITS_PER_BUCKET, false,
    )
    (e_res.moved, w_res.moved)
}

/// Formats stored canonical units strictly at the UI boundary.
pub fn format_readout(energy_e: i64, fluid_units: i64) -> (str, str) {
    let fe_label: str = text.format_energy_fe(energy_e)
    let mb_label: str = text.format_fluid_mb(resource.units_to_mb(fluid_units))
    (fe_label, mb_label)
}
```
:::

## 2. Flat CSR networks instead of pointer graphs {#tech-graph}

Java cable networks typically keep `HashMap<BlockPos, BlockEntity>` lookups and `Set<Transmitter>` object graphs that chase pointers and allocate per tick. Marrow's `graph.GridManager` stores nodes in flat SoA vectors and rebuilds a compressed sparse row (`graph.CsrGraph`) index only when topology changes (`rebuild_if_dirty`). On Marrow's measured 10,000-node SoA tick benchmark (7,500 edges), a full tick takes **35.56 us** with **0 B** allocated, compared to **181.44 us** (180.0 KB/tick, **5.10x** slower) for an OpenJDK 25 `HashMap<Long, BlockEntity>` baseline.

:::compare
```java label=Java title="Conduit / Network"
// Typical per-conduit pointer graph rebuild:
Set<ConduitNode> visited = new HashSet<>();
Queue<BlockPos> queue = new ArrayDeque<>();
queue.add(origin);
while (!queue.isEmpty()) {
    BlockPos p = queue.poll();
    BlockEntity be = level.getBlockEntity(p);
    if (be instanceof ConduitBundleEntity bundle && visited.add(bundle.node())) {
        for (Direction d : Direction.values()) queue.add(p.relative(d));
    }
}
```

```blood label=Marrow
namespace conduit

/// Links two adjacent cable nodes, rebuilds CSR components, and checks redstone channel 3.
pub fn build_cable_pair(dim: i32) -> (bool, u8) {
    let gm: graph.GridManager = graph.GridManager.new(16u64)
    let a: u32 = graph.GridManager.add_node(mut gm, dim, graph.pack_pos(0i32, 64i32, 0i32), 0u32)
    let b: u32 = graph.GridManager.add_node(mut gm, dim, graph.pack_pos(1i32, 64i32, 0i32), 0u32)
    let _links_a: u32 = graph.GridManager.link_neighbors_6(mut gm, a, 1u32, 0u16)
    let _links_b: u32 = graph.GridManager.link_neighbors_6(mut gm, b, 1u32, 0u16)
    let _rebuilt: bool = graph.GridManager.rebuild_if_dirty(mut gm)

    let connected: bool = graph.GridManager.same_component(gm, a, b)
    let rs: graph.RedstoneNet = graph.RedstoneNet.new(
        graph.GridManager.node_count(gm),
        graph.GridManager.component_count(gm),
    )
    graph.RedstoneNet.set_input(mut rs, a, 3u8, 12u8)
    graph.RedstoneNet.evaluate(mut rs, gm.csr)
    let comp: u32 = graph.GridManager.component_of(gm, b)
    let power: u8 = graph.RedstoneNet.read_component(rs, comp, 3u8)
    (connected, power)
}
```
:::

## 3. Integer milli-Kelvin heat with zero floats {#tech-thermo}

Mekanism's `IHeatHandler` passes `double` heat capacities and inverse conduction across machines, which can accumulate floating-point drift across save/load cycles or explode to `Infinity`/`NaN` on tiny heat capacities. `thermo.HeatGrid` stores every temperature in integer milli-Kelvin (`i64`) and steps coupled nodes using exact integer math, clamping temperatures between `0 mK` and `1,000,000,000 mK`.

:::compare
```java label=Mekanism title="IHeatHandler (Java)"
double tempK = boiler.getTemperature(0);
double delta = (heater.getTemperature(0) - tempK) / (heater.getInverseConduction(0) + boiler.getInverseConduction(0));
heater.handleHeat(-delta);
boiler.handleHeat(delta);
```

```blood label=Marrow
namespace conduit

/// Couples a heater and boiler in integer milli-Kelvin and steps 20 ticks (1 second).
pub fn step_boiler() -> (i64, i64) {
    let grid: thermo.HeatGrid = thermo.HeatGrid.new()
    let heater: u32 = thermo.HeatGrid.add_node(
        mut grid,
        thermo.celsius_to_mk(400i64),
        1_000i64,
        10i64,
        thermo.INSULATION_PERFECT,
        thermo.TEMP_AMBIENT_MK,
    )
    let boiler: u32 = thermo.HeatGrid.add_node(
        mut grid,
        thermo.TEMP_AMBIENT_MK,
        2_000i64,
        10i64,
        thermo.INSULATION_PERFECT,
        thermo.TEMP_AMBIENT_MK,
    )
    thermo.HeatGrid.add_link(mut grid, heater, boiler, 50i64)
    thermo.HeatGrid.inject_heat_j(mut grid, heater, 5_000i64)
    thermo.HeatGrid.step(mut grid, 20u32)
    (thermo.mk_to_celsius(grid.temp_mk[boiler.to_u64()]), thermo.HeatGrid.total_energy_j(grid))
}
```
:::

## 4. Atomic bulk reserves with StorageLedger {#tech-ledger}

A classic autocrafting bug is running `extractItem(..., true)` for three ingredients, seeing all three pass, and then crashing or losing a race on the third real extract (duping or voiding items). Marrow separates fixed-slot containers (`resource.Inventory`, for chests and machine slots) from bulk storage networks (`resource.StorageLedger`). Call `StorageLedger.reserve_all` to lock every required item, fluid, chemical, and energy stack in **one all-or-nothing transaction**. If any single ingredient is short, nothing is reserved. When the craft finishes, call `commit_reserved` (or `unreserve` to cancel cleanly).

:::compare
```java label=Java title="Simulate loop"
// Must manually roll back if the second or third real extract fails:
if (items.extract(iron, 4, true) < 4) return false;
if (energy.extractEnergy(2000, true) < 2000) return false;
items.extract(iron, 4, false);
energy.extractEnergy(2000, false);
```

```blood label=Marrow
namespace conduit

/// Atomically reserves iron, energy, and oxygen before starting a craft job.
pub fn try_start_alloy_job(mut ledger: resource.StorageLedger) -> bool {
    let iron: resource.ResourceKey = resource.key_new(resource.ResourceKind.Item, 265u32, 0u32)
    let energy: resource.ResourceKey = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)
    let oxygen: resource.ResourceKey = resource.key_new(resource.ResourceKind.Chemical, 4u32, 0u32)

    let cost: [resource.ResourceStack; 3] = [
        resource.stack_new(iron, 4i64),
        resource.stack_new(energy, 2_000i64),
        resource.stack_new(oxygen, 200i64 * resource.FLUID_UNITS_PER_MB),
    ]
    resource.StorageLedger.reserve_all(mut ledger, cost)
}
```
:::

## 5. Migration checklist {#tech-checklist}

:::steps
1. **Delete per-domain capability wrappers**

   Route items, fluids, chemicals, energy, and heat through `resource.ResourceStack` and `marrow.WorldWrite.storage_transfer`.

2. **Convert stored Joules and millibuckets to base units**

   Store `1 E` (`1 FE/RF`) for energy (render `J` at `2.5x` only in UI), multiply `mB` by `81` (`81,000` per bucket), and convert Kelvin doubles to integer `1 mK`.

3. **Move cable graphs into graph.GridManager**

   Register block nodes with `graph.pack_pos`, forward chunk load/unload to `set_chunk_loaded`, and call `rebuild_if_dirty` before stepping `ChannelRouter` or `RedstoneNet`.

4. **Use StorageLedger.reserve_all for crafting jobs**

   Keep fixed slots in `resource.Inventory` and bulk network stock in `resource.StorageLedger` with atomic `reserve_all`, `commit_reserved`, and `unreserve`.
:::
