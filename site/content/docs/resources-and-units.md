---
title: Resources & canonical units
description: Store items, fluids, chemicals, energy, and heat in one 16-byte stack using exact i64 base units and zero lossy conversions.
---

Instead of inventing separate incompatible slot APIs for items, liquids, gases, and power, Marrow gives every mod one 16-byte `resource.ResourceStack`: an 8-byte packed `ResourceKey` (domain + ID + metadata hash) paired with an exact `i64` `amount`.

## Canonical base units {#units}

Simulation math always runs in integer base units so nothing ever drifts or loses rounding residue between mods. Conversion to player-facing units happens **only at display time** inside `marrow/text`.

| Quantity | Internal base unit (i64) | Display options (marrow/text) |
|---|---|---|
| Items | 1 item (no 2.1B `i32` cap) | Exact or compact `K / M / B / T` |
| Fluids & chemicals | 81,000 units = 1 Bucket (`1 mB = 81`) | `mB`, `B`, compact `K B` |
| Energy | 1 E (1:1 FE / RF semantics) | `E`, `FE`, `RF`, `J` (2.5x display) |
| Heat | 1 mK (milli-Kelvin, zero NaN) | `K`, `°C`, `°F` |
| Redstone, mana, XP | 1 canonical unit | Compact integer badges |

> [!NOTE] Why 81,000 units per bucket?
> `81,000` divides evenly by `1,000` (1 mB = 81), `9` (ingots to nuggets = 9,000 / 1,000), `3` (bottles = 27,000), and `2`, so melting nuggets or splitting potions never drops a fraction of a millibucket.

## Create keys and stacks {#keys}

`resource.ResourceKind` covers all eight domains (`Item`, `Fluid`, `Chemical`, `Energy`, `Heat`, `Redstone`, `Mana`, `Experience`). For cross-mod string identity, use `content.CanonicalKey` (`(kind: u8, id_hash: u64)` where `id_hash = xxh64("namespace:path", 0)` and bare names normalize to `minecraft:<path>`), and pair non-empty item metadata with `component.ComponentInternTable` (`MCP1` lossless patches, `!removed` tombstones, and the legacy `1.7.10` NBT import converter). See [Data components and legacy NBT](data-components-and-nbt.md). Use `checked_add_i64` and `sat_sub_i64` whenever adding or draining stacks so overflow is impossible.

```blood title=ember/units.blood
namespace ember

/// Builds canonical resource stacks for one ember ingot, one bucket, and 4,000 E.
pub fn sample_stacks() -> (resource.ResourceStack, resource.ResourceStack, resource.ResourceStack) {
    let ingot_key = resource.key_new(resource.ResourceKind.Item, 101u32, 0u32)
    let lava_key = resource.key_new(resource.ResourceKind.Fluid, 10u32, 0u32)
    let energy_key = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)

    let ingots = resource.stack_new(ingot_key, 16i64)
    let one_bucket = resource.stack_new(lava_key, 81_000i64)
    let charge = resource.stack_new(energy_key, 4_000i64)
    (ingots, one_bucket, charge)
}
```

:::details Show Inventory, StorageLedger & display formatting
```blood title=ember/storage_demo.blood
namespace ember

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
}
```
:::

## Check live stacks and tags {#live-stacks}

Stacks returned from a live game as `marrow.StackHandle` (`WorldRead.player_slot_get`, `WorldRead.entity_item`, `WorldRead.port_slot_get`, `Ui.menu_slots`, and `Ui.menu_carried`) do **not** use the packed `kind:4 | id:28 | meta_hash:32` layout from `resource.key_new`. Their `key.bits` holds the full 64-bit `prim.id_hash_full("namespace:path")` (`xxh64` with seed `0`), so `resource.key_id`, `resource.key_kind`, and `resource.key_meta_hash` do not decode meaningful fields on them.

Use `marrow.stack_is` to match an item ID, `marrow.stack_has_tag` to check a tag through `marrow.Data.tag_has`, and `marrow.stack_handle_is_empty` to check for an empty slot:

```blood title=check_stack.blood
namespace my_mod

/// Returns `true` when `item` is a goat horn or belongs to `minecraft:music_discs`.
pub fn is_instrument(item: marrow.StackHandle) -> bool needs { marrow.Data } {
    marrow.stack_is(item, "minecraft:goat_horn")
        || marrow.stack_has_tag(item, "minecraft:music_discs")
}
```

- **Normalization:** both helpers accept `"namespace:path"` and normalize bare names like `"goat_horn"` to `"minecraft:goat_horn"`. `stack_has_tag` also strips a single leading `#`. Both return `false` for empty stacks (including `amount <= 0`).
- **Tag lookup:** `stack_has_tag` delegates to `Data.tag_has` (`Data` is unlocked by `.WorldRead`, `.Assets`, `.Gen`, or `.Machine`). On a live `26.4.1` host it reads mounted `.clot` `MTAG` tables and the host-published vanilla `MTAG` table. Because `Data.tag_has` takes no registry-kind parameter, raw 64-bit keys match across all five standard `MTAG` registries (block, item, fluid, entity type, and biome) when both the tag ID and entry ID match.
- **Tests:** build live-shaped `StackHandle` values with `resource.key_from_bits(prim.id_hash_full("minecraft:goat_horn"))` and register tags on `SimHost` with `marrow.sim_add_tag(sim, prim.id_hash_full("minecraft:music_discs"), key)`.

## Inventory vs. StorageLedger {#ledger}

- Use `resource.Inventory` for fixed-slot chests, hoppers, and machine input/output slots. It tracks dirty slots with a bitset and supports binary `serialize_bin` / `deserialize_bin`.
- Use `resource.StorageLedger` for large bulk networks and autocrafting systems. It supports atomic `reserve`, `reserve_all`, `commit_reserved`, and `drain_deltas` so concurrent jobs never double-spend an ingredient.
