---
title: Data components and legacy NBT
description: Preserve item durability, enchantments, lore, and custom NBT losslessly on Minecraft 26.4.1 using MCP1 component patches, MCD1 intern deltas, Java Modified UTF-8 in nbt, and meta_id checks in storage.
---

Modern Minecraft (`26.4.1`, and `1.21.1+`) stores item metadata as typed `DataComponentPatch` maps with explicit `!minecraft:...` removals, while legacy `1.7.10` saves and assets used numeric `(damage, NBTTagCompound)` pairs. Marrow represents both through one canonical format in `packages/game/component` (Tier 2, depending on `wire` and `nbt`), keeping hot inventory structs fixed-size and allocation-free and retaining the `1.7.10` NBT converter for importing legacy data.

## 1. One compact item model {#comp-model}

Plain items never allocate metadata. For cross-mod resource identity, `packages/game/content/reskey.blood` defines `content.CanonicalKey { kind: u8, id_hash: u64 }` where `id_hash = xxh64("namespace:path", 0)` and bare names like `"iron_ingot"` normalize to `"minecraft:iron_ingot"` (`canonical_item_hash`, `canonical_parse_hash`). In `packages/game/resource`, an 8-byte `ResourceKey` packs a 4-bit `ResourceKind`, a 28-bit registry ID, and a 32-bit metadata identifier in bits `0..31` (`key_with_meta`, `key_meta_hash`, `key_base`), paired with `amount: i64` inside a 16-byte `ResourceStack`. Inside container transactions (`packages/game/storage/container_screen.blood`), `storage.SlotStack` carries `item_hash: u64`, `count: i32`, `max_stack: i32`, and `meta_id: u32`. See [Resources & canonical units](resources-and-units.md).

In `packages/game/component`, `META_ID_EMPTY` (`0u32`) permanently maps to the canonical 12-byte empty `MCP1` patch and consumes zero arena bytes. Only items with non-empty component patches receive a non-zero `meta_id: u32` from `ComponentInternTable`.

## 2. Deterministic MCP1 component patches {#comp-mcp1}

`ComponentPatch` stores `ComponentEntry` records sorted ascending by `(key_hash, key_id)` where `key_hash = xxh64(key_id, 0)` (`component_key_hash`). Two patches with the same components added in different orders serialize to identical bytes, produce identical `patch_xxh64` and `patch_blake3` hashes, and always merge when stacked.

| Constant | Value | Meaning |
|---|---|---|
| PATCH_MAGIC | `0x3150434Du32` (`"MCP1"`) | Little-endian binary header magic for canonical patches |
| PATCH_VERSION | `1u16` | Current `MCP1` wire version |
| PATCH_HEADER_BYTES | `12u64` | Fixed patch header byte length (also the size of `empty_patch_bytes()`) |
| PATCH_ENTRY_HEADER_BYTES | `16u64` | Fixed per-entry header length preceding each key and payload |
| ENTRY_FLAG_REMOVED | `1u8` | Marks a `1.21+` `!minecraft:...` removal tombstone (payload must be empty) |
| MAX_PATCH_BYTES | `1,048,576u64` (`1 MiB`) | Maximum total encoded patch size (`MAX_PATCH_ENTRIES = 1024`, `MAX_KEY_BYTES = 1024`) |
| LEGACY_NBT_MAX_DEPTH | `32u32` | Maximum compound/list nesting accepted by `from_legacy_1710` |
| LEGACY_NBT_MAX_NODES | `4096u32` | Maximum NBT nodes accepted by `from_legacy_1710` |

Built-in constants cover standard and Marrow components: `KEY_DAMAGE`, `KEY_MAX_DAMAGE`, `KEY_UNBREAKABLE`, `KEY_CUSTOM_NAME`, `KEY_ITEM_NAME`, `KEY_LORE`, `KEY_ENCHANTMENTS`, `KEY_STORED_ENCHANTMENTS`, `KEY_DYED_COLOR`, `KEY_TRIM`, `KEY_CUSTOM_DATA`, `KEY_BLOCK_ENTITY_DATA`, `KEY_CONTAINER`, `KEY_ENERGY` (`"marrow:energy"`), `KEY_FLUID` (`"marrow:fluid"`), `KEY_CUSTOM_MODEL_DATA`, `KEY_POTION_CONTENTS`, and `KEY_ATTRIBUTE_MODIFIERS`. Custom components use `ComponentId.RawNamed(str)` or `ComponentPatch.set_key`. Use `ComponentPatch.remove_key` or `ComponentPatch.remove` to emit an `ENTRY_FLAG_REMOVED` tombstone.

```blood title=build_patch.blood
namespace my_items

/// Builds a canonical MCP1 patch for a damaged, enchanted blade regardless of insert order.
pub fn make_blade_patch() -> component.ComponentPatch {
    let p: component.ComponentPatch = component.ComponentPatch.new()

    let dmg: Vec<u8> = component.encode_i32_payload(42i32)
    component.ComponentPatch.set_key(mut p, component.KEY_DAMAGE, dmg.view_of())

    let lore_lines: [str] = ["Forged in Marrow"]
    let lore: Vec<u8> = component.encode_lore_payload(lore_lines)
    component.ComponentPatch.set_key(mut p, component.KEY_LORE, lore.view_of())

    let ench: Vec<component.EnchantmentEntry> = Vec.new<component.EnchantmentEntry>()
    ench.push(component.EnchantmentEntry {
        id: .Named("minecraft:sharpness")
        level: 5i32
    })
    let ench_bytes: Vec<u8> = component.encode_enchantments_payload(ench.view_of())
    component.ComponentPatch.set_key(mut p, component.KEY_ENCHANTMENTS, ench_bytes.view_of())

    // Explicit 1.21+ removal tombstone (!minecraft:attribute_modifiers).
    component.ComponentPatch.remove_key(mut p, component.KEY_ATTRIBUTE_MODIFIERS)
    p
}
```

### Payload encoding for `minecraft:` keys {#comp-payload-formats}

`WorldWrite.component_merge`, `Ui.component_intern_client`, and `WorldWrite.component_intern_snbt` (including `SimHost` and offline runtime mode) decode every present `minecraft:*` entry in the merged patch and reject the whole patch with `META_ID_INVALID` if any entry is malformed, truncated, has trailing bytes, or exceeds NBT nesting depth `64`. A generic `TAG_Compound` requires a **named** root header (`[0x0A, name_len_be_u16, name..., ..., 0x00]`, such as `[0x0A, 0x00, 0x00, 0x00]` from `nbt.encode_nbt`), not a rootless `[0x0A, 0x00]`.

| Key | Accepted payload form |
|---|---|
| `minecraft:damage`, `minecraft:max_damage`, `minecraft:dyed_color` | Exact 4-byte little-endian `i32` (`component.encode_i32_payload`) |
| `minecraft:unbreakable` | Empty `[]`, 1 non-zero byte (`[0x01]`; `[0x00]` is rejected), or an empty named-root `TAG_Compound` |
| `minecraft:custom_name`, `minecraft:item_name` | Plain UTF-8 text (not starting with `0x00`), or `0x00` followed by an **unnamed** NBT tag (`NbtIo.readAnyTag`, tag `1..=12`) |
| `minecraft:lore` | `component.encode_lore_payload` (`count: u32` LE `<= 1024`, then `(len: u32 LE, utf8)` lines), or `[0xFF, 0xFF, 0xFF, 0xFF]` followed by an **unnamed** `TAG_List` (`0x09`) |
| `minecraft:enchantments`, `minecraft:stored_enchantments` | `component.encode_enchantments_payload` with named IDs only (`kind = 1`, `count <= 256`; legacy numeric `kind = 0` is rejected), or `[0xFF, 0xFF, 0xFF, 0xFF]` followed by a **named-root** `TAG_Compound` |
| `minecraft:custom_data` | **Named-root** `TAG_Compound`; top-level key `marrow:mcp1` is reserved and rejected |
| `minecraft:block_entity_data` | **Named-root** `TAG_Compound` (depth `> 64` is rejected); non-NBT bytes are wrapped as an unwrapped mod entry |
| Any other `minecraft:*` (for example `minecraft:tool`) | If byte 0 is `0x0A`: **named-root** `TAG_Compound` (`NbtIo.read`). Otherwise: **unnamed** NBT tag (`NbtIo.readAnyTag`, tag `1..=12`; empty and `TAG_End` are rejected) |
| Any non-`minecraft:*` key (for example `marrow:*`, `mymod:*`) | Arbitrary bytes, stored as an unwrapped mod entry; cannot be combined with a `!minecraft:custom_data` removal tombstone |

Removal tombstones (`ENTRY_FLAG_REMOVED = 1`) must always have an empty payload. `SimHost` validates these wire formats and depth `<= 64` without allocating; registry-backed `DataComponentPatch.CODEC` schemas and JVM `NbtAccounter` heap-byte quotas run on the live host.

## 3. Reference-counted interning and MCD1 network deltas {#comp-intern-mcd1}

`component.ComponentInternTable` (`packages/game/component/intern.blood`) maps validated canonical `MCP1` bytes to `meta_id: u32` inside a bounded arena with OOM DoS guards: `DEFAULT_MAX_ENTRIES` (`65,536`) and `DEFAULT_MAX_BYTES` (`16,777,216` B, `16 MiB`), customizable via `ComponentInternTable.with_limits`. Call `intern_patch` or `intern_canonical` to deduplicate and increment refcounts, `retain` and `release` as stacks are copied or destroyed, `compact` to reclaim dead arena bytes, and `can_stack` / `can_stack_items` for `O(1)` equality checks.

To sync newly interned patches across multiplayer without shipping full NBT on every slot update, `component` encodes zero-allocation `MCD1` frames (`DELTA_MAGIC = 0x3144434Du32`, `DELTA_VERSION = 1u16`, `DELTA_HEADER_BYTES = 24u64`) onto `INTERN_DELTA_CHANNEL` (`"marrow:component_delta"`) using `encode_intern_delta`, `decode_intern_delta`, and `ComponentInternTable.apply_intern_delta`. When the host evicts a JVM-originated entry, it emits a 24-byte `MCD1` eviction tombstone (`DELTA_FLAG_EVICT = 1u16`, `encode_evict_delta`, `decode_evict_delta`, zero payload and zero hash) before inserting the replacement, and `ComponentInternTable.apply_intern_delta` removes the evicted ID idempotently.

### Host meta_id lifetime and eviction {#comp-meta-lifetime}

The JVM host's `ComponentInternBridge` holds at most `65,536` non-empty entries and `16 MiB` of canonical `MCP1` bytes per world session. `META_ID_EMPTY` (`0`) is permanent and consumes no entry or byte budget.

- **Mirror-owned handles (`1..=0x7FFF_FFFF`):** Host mirrors retain one reference per live mirrored slot (player inventories, mirrored container ports, mirrored entity held or dropped items, and open container-screen hovered, focused, or `Ui.menu_item_meta`-queried slots). When a slot changes or clears, a player disconnects, a menu closes, a container port is removed, or an entity is removed, the mirror releases its reference.
- **Transient handles:** One-shot event and query handles (such as `EventContext.meta_id`, `WorldRead.item_container_slots`, `WorldRead.player_ender_chest_slots`, and `WorldWrite.component_merge`) do not add a persistent reference. They start inside the grace window and become pinned only if placed into a mirrored slot or claimed by a mod.
- **Deferred grace window and lazy eviction:** Once an entry's reference count reaches `0`, it stays valid for at least `2` completed ticks whose command ring has drained to empty (`DEFAULT_GRACE_EPOCHS = 2`), so commands queued before or during that tick still resolve. After the grace window, entries stay cached and are evicted oldest-first (LRU) only when a new entry needs slot or byte capacity. If a single tick overflows capacity while every unreferenced entry is still in grace, new inserts fail closed with `META_ID_INVALID` (`0xFFFF_FFFF`) and stay retryable on later ticks.
- **No silent ID aliasing:** JVM-originated IDs are allocated monotonically in `1..=0x7FFF_FFFF` without reusing evicted IDs within the same world session (failing closed if exhausted). An evicted `meta_id` never resolves to a different item; reads return `COMPONENT_READ_ERR_NOT_FOUND` (`-1`) and writes such as `set_player_slot`, `set_carried`, `drop_item`, and `drop_item_ex` reject it.
- **Keeping item data across ticks or saves:** Do not store raw mirror-owned or transient `meta_id`s long-term or in save files. Export the canonical `MCP1` bytes with `WorldRead.component_export` (or `WorldRead.component_read`) to persist them, or pin them on the server under a Blood-range ID (`0x8000_0000..=0xFFFF_FFFE`) with `WorldWrite.component_intern` (or on the client with `Ui.component_intern_client`). Mod-interned entries remain pinned until world unload or disconnect.

```blood title=intern_and_sync.blood
namespace my_sync

test "intern deduplicates patches and roundtrips MCD1 delta" {
    let server: component.ComponentInternTable = component.ComponentInternTable.new()
    let client: component.ComponentInternTable = component.ComponentInternTable.new()

    let p: component.ComponentPatch = component.ComponentPatch.new()
    let dmg: Vec<u8> = component.encode_i32_payload(12i32)
    component.ComponentPatch.set_key(mut p, component.KEY_DAMAGE, dmg.view_of())

    let raw: Vec<u8> = component.encode_patch(p)
    let .Some(id1) = component.ComponentInternTable.intern_patch(mut server, p) else {
        assert false
        return
    }
    assert id1 != component.META_ID_EMPTY
    assert component.ComponentInternTable.refcount(server, id1) == 1u32

    let buf: Vec<u8> = Vec.filled<u8>(component.DELTA_HEADER_BYTES + raw.len(), 0u8)
    let written: u64 = component.encode_intern_delta(id1, raw.view_of(), mut buf.view_of_mut())
    assert written == component.DELTA_HEADER_BYTES + raw.len()

    let .Some(synced_id) = component.ComponentInternTable.apply_intern_delta(mut client, buf.view_of()) else {
        assert false
        return
    }
    assert synced_id == id1
    assert component.can_stack(id1, synced_id)
}
```

## 4. Lossless 1.7.10 NBT bridge and flat-arena NbtDoc {#comp-legacy-1710}

`component.from_legacy_1710(damage, tag_nbt)` converts a `1.7.10` `ItemStack` (pass an empty slice when `stackTagCompound` is absent) into a canonical `ComponentPatch`. It maps `damage`, `Unbreakable`, `display.Name`, `display.Lore`, `display.color`, `ench`, `StoredEnchantments` (both numeric `EnchantId.Numeric` and string `EnchantId.Named`), `Energy`, `Fluid`, and `BlockEntityTag`. Every unrecognized key, including extra `display` sub-keys, is preserved verbatim inside canonically sorted `minecraft:custom_data`. `component.to_legacy_1710(patch)` reverses the conversion into `(damage, Vec<u8>)`.

For direct binary NBT, gzip/zlib streams, SNBT, and Anvil `.mca` region files, use `packages/core/nbt` (Tier 1, `caps: []`). `nbt.NbtDoc` stores tags (`TAG_END` through `TAG_LONG_ARRAY`) in flat `NbtNode` and `NbtChild` vectors with contiguous payload pools and iterative decoding (`decode_nbt`, `decode_nbt_rootless`, `decode_nbt_auto`, `encode_nbt`, `parse_snbt`, `to_snbt`, `mca_locate_chunk`, `mca_extract_chunk_nbt`).

:::tabs
```blood label="1.7.10 round-trip (component)"
namespace my_bridge

test "legacy 1.7.10 NBT roundtrips through ComponentPatch" {
    let doc: nbt.NbtDoc = nbt.NbtDoc.new()
    let _ = nbt.NbtDoc.put_byte(mut doc, doc.root, "Unbreakable", 1i8)
    let _ = nbt.NbtDoc.put_int(mut doc, doc.root, "CustomModFlag", 7i32)

    let raw_nbt: Vec<u8> = nbt.encode_nbt(doc)
    let .Some(patch) = component.from_legacy_1710(137i32, raw_nbt.view_of()) else {
        assert false
        return
    }
    assert component.ComponentPatch.has_key(patch, component.KEY_DAMAGE)
    assert component.ComponentPatch.has_key(patch, component.KEY_UNBREAKABLE)
    assert component.ComponentPatch.has_key(patch, component.KEY_CUSTOM_DATA)

    let back: (i32, Vec<u8>) = component.to_legacy_1710(patch)
    assert back.0 == 137i32
    assert back.1.len() > 0u64
}
```

```blood label="Direct bounded NbtDoc (nbt)"
namespace my_nbt

/// Decodes raw, gzip, or zlib NBT with explicit size, depth, and node limits.
pub fn read_bounded(raw: [u8]) -> nbt.NbtDoc fails { nbt.NbtError } {
    nbt.decode_nbt_auto(raw, 1_048_576u64, 32u32, 4096u32)
}

/// Converts a single NBT document root into canonical SNBT text for diagnostics.
pub fn format_root(doc: nbt.NbtDoc) -> str {
    nbt.to_snbt(doc, doc.root)
}
```
:::

## 5. Java Modified UTF-8 in nbt {#comp-mutf8}

Minecraft's binary NBT strings use Java's `DataInput`/`DataOutput` Modified UTF-8 rather than standard UTF-8. `packages/core/nbt/codec.blood` enforces strict Modified UTF-8 validation (matching `packages/core/prim/mutf8.blood` helpers `mutf8_validate`, `mutf8_decode_to_utf8`, and `utf8_encode_to_mutf8`) so names containing embedded NUL bytes or emoji outside the BMP round-trip cleanly across JVM saves instead of failing or corrupting bytes.

| Byte sequence | Code point range | Handled by nbt codec |
|---|---|---|
| 0x01..=0x7F | `U+0001..=U+007F` (ASCII) | Accepted directly as 1 byte |
| 0xC0 0x80 | `U+0000` (embedded NUL) | Accepted and decoded to `0x00`; raw `0x00` on the wire fails with `NbtError.BadUtf8` |
| 2-byte / 3-byte BMP | `U+0080..=U+FFFF` (excluding surrogates) | Accepted only in minimal (non-overlong) form |
| 6-byte CESU-8 pair | `U+10000..=U+10FFFF` (supplementary, e.g. emoji) | Accepted as paired high (`0xED 0xA0..0xAF 0x80..0xBF`) plus low (`0xED 0xB0..0xBF 0x80..0xBF`) surrogates; decoded to 4-byte UTF-8 inside `NbtDoc.strings` |
| 0xF0..=0xF4 or lone surrogates | Invalid in Modified UTF-8 | Rejected with `NbtError.BadUtf8` (along with overlongs, reversed pairs, and truncated trails) |

## 6. ContainerScreen meta_id preservation in storage {#comp-storage-screen}

Interning alone is not enough if a click handler merges two stacks by item ID alone. The authoritative `ContainerScreen` and `SlotGroup` transaction engine in `packages/game/storage/container_screen.blood` (`storage.ContainerSession`, `storage.SlotStack`, `storage.apply_click`, `storage.route_quick_move`, and `storage.apply_jei_recipe_transfer`) preserves `meta_id: u32` across every slot movement, drag-split, quick-move, and recipe transfer.

- **Strict merge guard:** `storage.SlotStack.can_merge(a, b)` returns `true` only when both stacks are non-empty and match on **both** `item_hash` and `meta_id`. Shift-clicking a Sharpness V sword or damaged pickaxe never merges it into a plain stack.
- **Exact mass accounting:** `storage.compute_total_mass(session)` returns sorted `(item_hash, meta_id, total_count)` tuples across all real slots, and `storage.mass_of(totals, item_hash, meta_id)` / `storage.mass_totals_equal` let tests prove zero duplication and zero metadata wipe.
- **Ghost slots stay zero-mass:** `SlotKind.GhostFilter` holds virtual filter templates without creating or destroying real items, and `SlotKind.MachineOutput` blocks inserting or swapping items back in.

```blood title=meta_id_guard.blood
namespace my_storage_tests

test "distinct meta_id prevents enchantment or durability merge" {
    let sword_hash: u64 = 0x1122_3344_5566_7788u64
    let plain: storage.SlotStack = storage.SlotStack.new(sword_hash, 1i32, 64i32, 0u32)
    let enchanted: storage.SlotStack = storage.SlotStack.new(sword_hash, 1i32, 64i32, 7u32)
    let same_enchant: storage.SlotStack = storage.SlotStack.new(sword_hash, 1i32, 64i32, 7u32)

    assert !storage.SlotStack.can_merge(plain, enchanted)
    assert storage.SlotStack.can_merge(enchanted, same_enchant)

    let s: storage.ContainerSession = storage.ContainerSession.new(1u64, 1u32, 0i32, 0i32, 64i32, 0i32)
    let s0: u16 = storage.ContainerSession.add_slot(mut s, .PlayerMain, 0u8, 8i16, 84i16, 0i32, 0u64)
    let s1: u16 = storage.ContainerSession.add_slot(mut s, .PlayerMain, 0u8, 26i16, 84i16, 0i32, 0u64)
    let _ = storage.ContainerSession.set_slot(mut s, s0, plain)
    let _ = storage.ContainerSession.set_slot(mut s, s1, enchanted)

    let mass: Vec<(u64, u32, i64)> = storage.compute_total_mass(s)
    assert storage.mass_of(mass.view_of(), sword_hash, 0u32) == 1i64
    assert storage.mass_of(mass.view_of(), sword_hash, 7u32) == 1i64
}
```

```sh title="Run component, nbt, and storage tests"
marrow test packages/game/component
marrow test packages/core/nbt
marrow test packages/game/storage
```

## 7. Read a server's custom_data from a client mod {#comp-read-custom-data}

Servers often keep the real identity of an item (a custom item id, a unique id, upgrade levels) in `minecraft:custom_data` and send it to every client. Read it as SNBT with `marrow.ITEM_TEXT_CUSTOM_DATA` through `marrow.WorldRead.player_item_text` for an inventory slot, or `marrow.Ui.menu_item_text` for a slot of the open menu.

```blood title=server_item_id.blood
namespace my_hud

/// Returns the `id` a server keeps in the custom data of the local player's inventory slot `slot`.
pub fn server_item_id(slot: u16) -> Option<str> needs { marrow.WorldRead } {
    let buf: Vec<u8> = Vec.filled<u8>(marrow.ITEM_MAX_TOTAL_TEXT_BYTES.to_u64(), 0u8)
    let n: u64 = marrow.WorldRead.player_item_text(
        marrow.LOCAL_PLAYER_ID, slot, marrow.ITEM_TEXT_CUSTOM_DATA, 0u32, mut buf.view_of_mut(),
    ).to_u64()
    if n == 0u64 || n > buf.len() || n > marrow.ITEM_MAX_TOTAL_TEXT_BYTES.to_u64() {
        return .None // No custom data, or too much of it.
    }
    try {
        let doc: nbt.NbtDoc = nbt.parse_snbt(std.text.from_utf8_slice(buf.view_of()[0u64..n])?)?
        let .Some(node) = nbt.NbtDoc.get_field(doc, doc.root, "id") else { return .None }
        nbt.NbtDoc.as_str(doc, node)
    } catch {
        _ => .None,
    }
}
```

- **Never cut:** Marrow keeps up to `ITEM_MAX_TOTAL_TEXT_BYTES` (32 KiB) of text per stack and up to 64 nested containers. Custom data that exceeds either limit (after the name, lore, and book pages) returns a length above `ITEM_MAX_TOTAL_TEXT_BYTES` and no text.
- **Only the server's data:** the entries Marrow keeps in `custom_data` for its own item components are left out.
- **Read on change:** cache the parsed result. `ITEM_FLAG_HAS_OTHER` in `ItemDetails.flags` is always set on a stack with custom data, so skip the read when it is clear.
- **Tests:** give a `SimHost` item custom data with `marrow.sim_item_set_custom_data`.

## 8. Add static and dynamic item tooltips {#comp-item-tooltips}

Do not write `minecraft:lore` to describe an item. Lore only reaches stacks your mod creates, and it stops those stacks from stacking with freshly crafted ones. Use static `MTTP` tooltip keys for fixed descriptions, and `marrow.Ui.hovered_tooltip` plus `marrow.Ui.add_tooltip_line` for lines that depend on the stack or on Shift.

- **Static lines (zero per-frame cost):** call `content.ContentPackBuilder.set_item_tooltips`, `add_item_tooltip`, or `add_item_tooltip_styled` on an added item (up to `MAX_ITEM_TOOLTIP_LINES` = `16` UTF-8 translation keys, at most `256` bytes each, no ISO control characters). They pack into the optional trailing `MTTP` `MCNT` subtable and render right below the item name with `Component.translatable(key)` in vanilla gray by default. Pass a 24-bit `0x00RRGGBB` color and `ITEM_TOOLTIP_FLAG_*` bits (`ITALIC`, `BOLD`, `UNDERLINED`, `STRIKETHROUGH`, `HAS_COLOR` for explicit `0x000000` black) to style a line.
- **Dynamic lines (`.Hud`, client-only, no new hook bit):** in your `.Hud2d` handler, call `marrow.Ui.hovered_tooltip()` to inspect the item currently under the cursor (or keyboard-focused slot). Filter with `ns_hash` or `item_hash` for your own items, or skip the filter to annotate every item including vanilla ones. Read `TOOLTIP_CTX_SHIFT`, `TOOLTIP_CTX_CTRL`, `TOOLTIP_CTX_ALT`, `TOOLTIP_CTX_ADVANCED`, `TOOLTIP_CTX_CREATIVE`, and `TOOLTIP_CTX_HAS_CUSTOM_DATA` from `flags`. When `slot >= 0`, read full stack details or `ITEM_TEXT_CUSTOM_DATA` with `marrow.Ui.menu_item_details` and `marrow.Ui.menu_item_text`.
- **Append and bounds:** call `marrow.Ui.add_tooltip_line(text, color_rgb, flags)` (or the helpers `marrow.tooltip_line`, `tooltip_line_colored`, `tooltip_key`, and `tooltip_key_colored`). Lines clear every frame, accumulate across mods in dispatch order, and appear just before `F3+H` advanced lines only while the same item, components, and count stay hovered. Limits are `32` lines total per frame (`16` per live mod slot), `256` UTF-8 bytes per line, and `4,096` UTF-8 bytes total. Pass `""` without `TOOLTIP_LINE_TRANSLATABLE` for a blank spacer line.
- **Tests:** drive dynamic tooltips in `SimHost` with `marrow.sim_set_hovered_tooltip`, `marrow.sim_tooltip_lines`, `marrow.sim_clear_tooltip_lines`, and `marrow.sim_clear_hovered_tooltip`.
