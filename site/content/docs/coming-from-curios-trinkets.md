---
title: Coming from Curios & Trinkets
description: Replace Curios, Trinkets, and datapack slot JSON with storage.PlayerInvMirror extra slot groups, SlotGroupRule routing, content.ItemDef, combat modifiers, and save.WorldSaveEnvelope across 1.7.10, 1.21.1, and 26.1.2.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

In the Java ecosystem, one ring mod often ships two or three loader bridges: Baubles on `1.7.10`, Curios on Forge and NeoForge, and Trinkets on Fabric. Each one splits slot layout into datapack JSON, item eligibility into tags, passive effects into `ICurioItem` or `Trinket` callbacks, and persistence into loader-specific capability or component NBT.

In Marrow, you write **one** Blood implementation targeting `1.7.10`, `1.21.1`, and `26.1.2` (`1.7.10` is wired into unified `host-core` with standalone live capture verified at `10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge; full mod parity continues expanding). Extra accessory slots live in a flat `storage.MirrorSlot` slice indexed right after the 41 vanilla player slots in `storage.PlayerInvMirror`. Shift-click routing is a plain `storage.SlotGroupRule` slice, passive stats live in `combat.AttributeMap` and `combat.EffectMap`, and saves serialize into a single authenticated `save.WorldSaveEnvelope`.

> [!NOTE] One API across 1.7.10, 1.21.1, and 26.1.2
> Marrow attaches straight to unmodified vanilla Minecraft on `1.7.10`, `1.21.1`, and `26.1.2` with no Baubles, Curios, or Trinkets wrapper layer (`1.7.10` standalone live capture verified `10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge; full mod parity continues expanding). Declare target versions in `marrow.blood` (`mc: ["1.7.10", "1.21.1", "26.1.2"]`) and branch on `marrow.Core.mc_code()` (`10710`, `12101`, or `260102`) in the 11-service capability-split mod SDK v2 (**136 opcodes**). `marrow fuse --compile` defaults to `--release`, auto-harvests `MCNT`, and embeds compiled `.bmod` payloads today (use `marrow sdk install` or `--sdk` / `MARROW_SDK` out-of-tree); full live `marrow.World` host mirroring continues expanding.

## At a glance {#curios-map}

| In Curios / Trinkets | In Marrow | Key difference |
|---|---|---|
| data/curios/slots/ring.json | `storage.PlayerInvMirror` + `extra_slots: [storage.MirrorSlot]` | Typed slot indices starting at `41` (`41 + i`). No datapack merge races. |
| data/curios/entities/player.json | Per-player `extra_slots` state in your mod | Fixed flat array per player; zero runtime entity-type JSON lookups. |
| Shift-click transfer handlers | `storage.SlotGroupRule` + `storage.apply_container_click` | Zero-allocation `doClick` solver emitting deduplicated `InvDelta` entries. |
| Item + data/curios/tags/item/\*.json | `content.ItemDef` (`ContentPackBuilder.add_item`) | 88-byte fixed-stride record packed into `.clot` slot 10 (`MCNT`). |
| SlotContext (entity, id, index, cosmetic) | Integer `(player_id: u32, slot_idx: i32)` | No per-tick heap allocation or string identifier hashing. |
| CuriosApi.getCuriosInventory(player) | Direct slice lookup on your player table | No `Optional` capability probe or `LazyOptional` invalidation. |
| ICurioItem.curioTick / getAttributeModifiers | `HOOK_SERVER_TICK` + `combat.AttributeMap` / `World.player_effect` | Scans a contiguous `[MirrorSlot]` array at 20 Hz with fixed modifier IDs. |
| Capability NBT + sync packets | `save.WorldSaveEnvelope` + `marrow.Save.save_blob` + `marrow.Net.send_player` | Authenticated `data/marrow/<mod_id>.msav` with `.msav.tmp` and `.msav.bak` recovery. |
| Separate Forge and Fabric jars | One `pack.clot` targeting `1.7.10`, `1.21.1`, `26.1.2` | No Architectury expect-platform shims or Curios-to-Trinkets adapters. |

## 1. Slot registration and shift-click routing {#curios-slots}

Curios and Trinkets define slot counts and icons in datapack JSON, then bind them to players in a second JSON file. In Marrow, `storage.PlayerInvMirror` always holds the 41 vanilla slots (`0..9` hotbar, `9..36` main inventory, `36..40` armor, `40` offhand). Any slice you pass as `extra_slots` to `storage.apply_container_click` starts at slot index `41` (`storage.PLAYER_INV_SLOT_COUNT`), and `storage.SlotGroupRule` controls shift-click movement in both directions.

:::tabs
```json label="In Curios: slots/ring.json"
{
  "size": 2,
  "order": 160,
  "icon": "curios:slot/empty_ring_slot"
}
```

```json label="In Curios: entities/player.json"
{
  "entities": ["minecraft:player"],
  "slots": ["ring", "necklace", "charm"]
}
```

```json label="In Trinkets: entities/charms.json"
{
  "entities": ["player"],
  "slots": ["hand/ring", "offhand/ring", "chest/necklace", "chest/back"]
}
```

```blood label="In Marrow (Blood)"
namespace charms

/// Number of custom accessory slots per player (2 rings, 1 necklace, 1 charm).
pub const ACCESSORY_COUNT: i32 = 4i32

/// Inclusive start index for accessory slots in container click coordinates.
pub const ACC_START: i32 = storage.PLAYER_INV_SLOT_COUNT

/// Exclusive end index for accessory slots (45).
pub const ACC_END: i32 = storage.PLAYER_INV_SLOT_COUNT + ACCESSORY_COUNT

/// Shift-click routing between vanilla player slots (0..36) and accessories (41..45).
pub fn accessory_shift_rules() -> [storage.SlotGroupRule; 3] {
    [
        storage.SlotGroupRule {
            src_start: ACC_START
            src_end: ACC_END
            dst_start: storage.PLAYER_MAIN_START
            dst_end: storage.PLAYER_MAIN_END
            reverse: false
        },
        storage.SlotGroupRule {
            src_start: ACC_START
            src_end: ACC_END
            dst_start: storage.PLAYER_HOTBAR_START
            dst_end: storage.PLAYER_HOTBAR_END
            reverse: true
        },
        storage.SlotGroupRule {
            src_start: storage.PLAYER_HOTBAR_START
            src_end: storage.PLAYER_MAIN_END
            dst_start: ACC_START
            dst_end: ACC_END
            reverse: false
        },
    ]
}
```
:::

When handling a click in your screen or server packet handler, pass `out_deltas` with length at least `42 + extra_slots.len()` (41 player slots, 1 cursor slot, plus your accessory count) so `ClickOutcome.deltas_truncated` stays `false`. Slot ID `-1` (`storage.INV_DELTA_CARRIED_SLOT`) represents the cursor stack, and `-999` (`storage.CONTAINER_SLOT_OUTSIDE`) drops from the cursor.

## 2. Defining an accessory item {#curios-item}

Instead of subclassing `Item`, implementing `ICurioItem`, and registering a matching `curios:ring` item tag, declare a single 88-byte `content.ItemDef` and add it with `content.ContentPackBuilder.add_item`. Check allowed slot kinds directly with your item hash (`content.id_hash`) before calling `storage.apply_container_click`.

:::compare
```java label=Curios
public final class EmberRingItem extends Item implements ICurioItem {
    public EmberRingItem() {
        super(new Item.Properties().stacksTo(1).fireResistant().rarity(Rarity.RARE));
    }

    @Override
    public boolean canEquip(SlotContext ctx, ItemStack stack) {
        return "ring".equals(ctx.identifier())
            && CuriosApi.getCuriosInventory(ctx.entity())
                .map(inv -> inv.findFirstCurio(this).isEmpty())
                .orElse(true);
    }
}
```

```blood label=Marrow
namespace charms

/// Deterministic content key for the Ember Ring item.
pub fn ember_ring_key() -> u64 {
    content.id_hash("charms", "ember_ring")
}

/// Registers the Ember Ring into the pack content builder.
pub fn register_items(mut pack: content.ContentPackBuilder) {
    let def: content.ItemDef = content.ItemDef {
        id_hash: 0u64, name_off: 0u32, name_len: 0u32
        max_stack: 1u16, durability: 0u32
        rarity: content.RARITY_RARE
        category: content.ITEM_UPGRADE
        attack_dmg: 0.0f32, attack_speed: 0.0f32
        mining_speed: 1.0f32, harvest_tier: 0u8
        enchantability: 0u16
        armor_slot: content.ARMOR_NONE
        armor_pts: 0.0f32, toughness: 0.0f32, knockback_res: 0.0f32
        energy_cap: 0u64, nutrition: 0u16, saturation: 0.0f32
        flags: content.ITEM_FIREPROOF | content.ITEM_GLINT
        block_id: 0u32, model_id: 1u32, tab_id: 1u32
    }
    content.ContentPackBuilder.add_item(mut pack, "charms", "ember_ring", def)
}

/// Returns true if the item fits in a ring slot (local indices 0 or 1) without duplicates.
pub fn can_equip_ring(extra_slots: [storage.MirrorSlot], local_idx: u64, item_key: u64) -> bool {
    if local_idx > 1u64 || item_key != ember_ring_key() {
        return false
    }
    for i in 0..2 {
        if !storage.mirror_slot_is_empty(extra_slots[i]) && extra_slots[i].item_key == item_key {
            return false
        }
    }
    true
}
```
:::

## 3. Passive ticks and attribute modifiers {#curios-effects}

Curios invokes `curioTick` and rebuilds an `ImmutableMultimap<Holder<Attribute>, AttributeModifier>` keyed by a `ResourceLocation` and `SlotContext`. Marrow subscribes to `HOOK_SERVER_TICK` (`.ServerTick` in `marrow.blood`), loops over each player's flat 4-slot accessory array, and toggles keyed modifiers inside `combat.AttributeMap` (which evaluates Minecraft's exact 3-stage `Add`, `MultiplyBase`, and `MultiplyTotal` formula) or refreshes `World.player_effect`.

:::compare
```java label=Curios
@Override
public void curioTick(SlotContext ctx, ItemStack stack) {
    LivingEntity entity = ctx.entity();
    if (!entity.level().isClientSide() && entity.tickCount % 20 == 0) {
        entity.addEffect(new MobEffectInstance(
            MobEffects.FIRE_RESISTANCE, 40, 0, true, false
        ));
    }
}

@Override
public Multimap<Holder<Attribute>, AttributeModifier> getAttributeModifiers(
    SlotContext ctx, ResourceLocation id, ItemStack stack
) {
    Multimap<Holder<Attribute>, AttributeModifier> map = HashMultimap.create();
    map.put(Attributes.MOVEMENT_SPEED,
        new AttributeModifier(id, 0.10, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
    return map;
}
```

```blood label=Marrow
namespace charms

/// Stable modifier ID for the Ember Ring movement speed bonus.
pub const MOD_EMBER_RING_SPEED: u32 = 1001u32

/// Server tick hook applying passive modifiers from equipped accessory slots.
pub fn sync_player_passives(
    player_id: u32,
    tick: u64,
    extra_slots: [storage.MirrorSlot],
    mut attrs: combat.AttributeMap,
) needs { marrow.World } {
    let ring_key: u64 = ember_ring_key()
    let has_ring: bool = false
    for i in 0..2 {
        let slot: storage.MirrorSlot = extra_slots[i]
        if !storage.mirror_slot_is_empty(slot) && slot.item_key == ring_key {
            has_ring = true
        }
    }

    if has_ring {
        let _ok = combat.AttributeMap.add_modifier(
            mut attrs,
            combat.ATTR_MOVEMENT_SPEED,
            MOD_EMBER_RING_SPEED,
            combat.AttrOp.MultiplyTotal,
            0.10f64,
        )
        if tick % 20u64 == 0u64 {
            let _eff = marrow.World.player_effect(
                player_id,
                combat.EFFECT_FIRE_RESISTANCE,
                0u8,
                40i32,
            )
        }
    } else {
        let _rm = combat.AttributeMap.remove_modifier(
            mut attrs,
            combat.ATTR_MOVEMENT_SPEED,
            MOD_EMBER_RING_SPEED,
        )
    }
}
```
:::

:::details Show marrow.blood manifest for charms
```blood title=charms/marrow.blood
Mod {
    id: "charms"
    name: "Charms"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Assets, .WorldRead, .WorldWrite, .Net, .Hud]
    hooks: [.Init, .ServerTick, .PlayerJoin, .PlayerLeave, .WorldSave, .Hud2d]
    // Kit manifest id from kits/vanilla/marrow.blood; in package.blood use Dep { name: "kit_vanilla", caps: [] }.
    deps: ["marrow/kits/vanilla"]
}
```
:::

## 4. Persistence with WorldSaveEnvelope {#curios-save}

Curios stores accessory stacks inside the player's NBT tree via an attachment or capability and leaves schema drift to `DataFixerUpper`. Marrow wraps your serialized accessory bytes in `save.WorldSaveEnvelope`, stored under `data/marrow/<mod_id>.msav` with atomic `.msav.tmp` writes and automatic `.msav.bak` fallback on corruption. Your mod calls `marrow.Save.save_blob` and `marrow.Save.load_blob` without requesting `.Fs`.

:::compare
```java label=Curios
// Handled implicitly by Curios ICuriosItemHandler capability NBT,
// or by registering a custom AttachmentType<CompoundTag> per player:
CompoundTag tag = new CompoundTag();
ListTag list = new ListTag();
for (int i = 0; i < slots.size(); i++) {
    if (!slots.get(i).isEmpty()) {
        list.add(slots.get(i).save(provider));
    }
}
tag.put("Accessories", list);
```

```blood label=Marrow
namespace charms

/// Mod identifier used for the per-mod world save envelope path.
pub const MOD_ID: str = "charms"

/// Current binary layout version for equipped accessory slots.
pub const SAVE_SCHEMA_VERSION: u32 = 1u32

/// Maximum accepted save payload size in bytes during world load.
pub const MAX_SAVE_BYTES: u64 = 1_048_576u64

/// Blob key for the primary accessory save record.
pub const BLOB_KEY_PRIMARY: u64 = 0x4348_524D_0000_0001u64

/// Encodes accessory bytes inside an authenticated WorldSaveEnvelope.
pub fn save_accessories(world_tick: u64, payload: [u8]) -> bool needs { marrow.Save } fails { save.SaveError } {
    let encoded: Vec<u8> = save.encode_world_save_envelope(
        MOD_ID,
        SAVE_SCHEMA_VERSION,
        world_tick,
        payload,
        true,
    )?
    marrow.Save.save_blob(BLOB_KEY_PRIMARY, encoded)
}

/// Decodes primary save bytes, falling back to backup bytes on corruption.
pub fn load_accessories(primary: [u8], backup: [u8]) -> save.WorldSaveLoadResult {
    save.decode_world_save_with_fallback(primary, backup, MOD_ID, MAX_SAVE_BYTES)
}
```
:::

## 5. Migration checklist {#curios-checklist}

:::steps
1. **Replace slot JSON with fixed constants**

   Assign each accessory category a contiguous range starting at `storage.PLAYER_INV_SLOT_COUNT` (`41`), and delete `data/curios/` and `data/trinkets/`.

2. **Move eligibility checks into Blood**

   Define each accessory with `content.ItemDef` (`max_stack: 1u16`, `armor_slot: content.ARMOR_NONE`) and validate slot rules before calling `storage.apply_container_click`.

3. **Replace SlotContext callbacks with tick scans**

   Enable `.ServerTick` (`HOOK_SERVER_TICK`) in `marrow.blood` and apply deterministic modifiers via `combat.AttributeMap` and `marrow.World.player_effect`.

4. **Persist with WorldSaveEnvelope and track dirty players**

   Pair `save.DirtySaveTracker` with `save.encode_world_save_envelope` and `save.decode_world_save_with_fallback`, and broadcast visual changes with `marrow.Net.send_tracking`.
:::
