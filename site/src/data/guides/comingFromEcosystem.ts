import type { DocGroup, DocPage } from "../docsTypes";

const COMING_FROM_GROUP: DocGroup = "Coming from";

export const COMING_FROM_ECOSYSTEM: DocPage[] = [
  // -------------------------------------------------------------------------
  // 1. Coming from Curios & Trinkets
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-curios-trinkets",
    group: COMING_FROM_GROUP,
    title: "Coming from Curios & Trinkets",
    short: "Coming from Curios & Trinkets",
    readTime: "6 min",
    summary:
      "Replace Curios, Trinkets, and datapack slot JSON with storage.PlayerInvMirror extra slot groups, SlotGroupRule routing, content.ItemDef, combat modifiers, and save.WorldSaveEnvelope across 1.7.10, 1.21.1, and 26.1.2.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "In the Java ecosystem, one ring mod often ships two or three loader bridges: Baubles on `1.7.10`, Curios on Forge and NeoForge, and Trinkets on Fabric. Each one splits slot layout into datapack JSON, item eligibility into tags, passive effects into `ICurioItem` or `Trinket` callbacks, and persistence into loader-specific capability or component NBT.",
      },
      {
        type: "p",
        text: "In Marrow, you write **one** Blood implementation targeting `1.7.10`, `1.21.1`, and `26.1.2` (`1.7.10` is wired into unified `host-core` with standalone live capture verified at `10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge; full mod parity continues expanding). Extra accessory slots live in a flat `storage.MirrorSlot` slice indexed right after the 41 vanilla player slots in `storage.PlayerInvMirror`. Shift-click routing is a plain `storage.SlotGroupRule` slice, passive stats live in `combat.AttributeMap` and `combat.EffectMap`, and saves serialize into a single authenticated `save.WorldSaveEnvelope`.",
      },
      {
        type: "callout",
        tone: "info",
        title: "One API across 1.7.10, 1.21.1, and 26.1.2",
        text: "Marrow attaches straight to unmodified vanilla Minecraft on `1.7.10`, `1.21.1`, and `26.1.2` with no Baubles, Curios, or Trinkets wrapper layer (`1.7.10` standalone live capture verified `10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge; full mod parity continues expanding). Declare target versions in `marrow.blood` (`mc: [\"1.7.10\", \"1.21.1\", \"26.1.2\"]`) and branch on `marrow.Core.mc_code()` (`10710`, `12101`, or `260102`) in the 11-service capability-split mod SDK v2 (**136 opcodes**). `marrow fuse --compile` defaults to `--release`, auto-harvests `MCNT`, and embeds compiled `.bmod` payloads today (use `marrow sdk install` or `--sdk` / `MARROW_SDK` out-of-tree); full live `marrow.World` host mirroring continues expanding.",
      },
      { type: "h2", id: "curios-map", text: "At a glance" },
      {
        type: "table",
        headers: ["In Curios / Trinkets", "In Marrow", "Key difference"],
        rows: [
          [
            "data/curios/slots/ring.json",
            "`storage.PlayerInvMirror` + `extra_slots: [storage.MirrorSlot]`",
            "Typed slot indices starting at `41` (`41 + i`). No datapack merge races.",
          ],
          [
            "data/curios/entities/player.json",
            "Per-player `extra_slots` state in your mod",
            "Fixed flat array per player; zero runtime entity-type JSON lookups.",
          ],
          [
            "Shift-click transfer handlers",
            "`storage.SlotGroupRule` + `storage.apply_container_click`",
            "Zero-allocation `doClick` solver emitting deduplicated `InvDelta` entries.",
          ],
          [
            "Item + data/curios/tags/item/*.json",
            "`content.ItemDef` (`ContentPackBuilder.add_item`)",
            "88-byte fixed-stride record packed into `.clot` slot 10 (`MCNT`).",
          ],
          [
            "SlotContext (entity, id, index, cosmetic)",
            "Integer `(player_id: u32, slot_idx: i32)`",
            "No per-tick heap allocation or string identifier hashing.",
          ],
          [
            "CuriosApi.getCuriosInventory(player)",
            "Direct slice lookup on your player table",
            "No `Optional` capability probe or `LazyOptional` invalidation.",
          ],
          [
            "ICurioItem.curioTick / getAttributeModifiers",
            "`HOOK_SERVER_TICK` + `combat.AttributeMap` / `World.player_effect`",
            "Scans a contiguous `[MirrorSlot]` array at 20 Hz with fixed modifier IDs.",
          ],
          [
            "Capability NBT + sync packets",
            "`save.WorldSaveEnvelope` + `marrow.Save.save_blob` + `marrow.Net.send_player`",
            "Authenticated `data/marrow/<mod_id>.msav` with `.msav.tmp` and `.msav.bak` recovery.",
          ],
          [
            "Separate Forge and Fabric jars",
            "One `pack.clot` targeting `1.7.10`, `1.21.1`, `26.1.2`",
            "No Architectury expect-platform shims or Curios-to-Trinkets adapters.",
          ],
        ],
      },
      { type: "h2", id: "curios-slots", text: "1. Slot registration and shift-click routing" },
      {
        type: "p",
        text: "Curios and Trinkets define slot counts and icons in datapack JSON, then bind them to players in a second JSON file. In Marrow, `storage.PlayerInvMirror` always holds the 41 vanilla slots (`0..9` hotbar, `9..36` main inventory, `36..40` armor, `40` offhand). Any slice you pass as `extra_slots` to `storage.apply_container_click` starts at slot index `41` (`storage.PLAYER_INV_SLOT_COUNT`), and `storage.SlotGroupRule` controls shift-click movement in both directions.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "In Curios: slots/ring.json",
            lang: "json",
            code: `{
  "size": 2,
  "order": 160,
  "icon": "curios:slot/empty_ring_slot"
}`,
          },
          {
            label: "In Curios: entities/player.json",
            lang: "json",
            code: `{
  "entities": ["minecraft:player"],
  "slots": ["ring", "necklace", "charm"]
}`,
          },
          {
            label: "In Trinkets: entities/charms.json",
            lang: "json",
            code: `{
  "entities": ["player"],
  "slots": ["hand/ring", "offhand/ring", "chest/necklace", "chest/back"]
}`,
          },
          {
            label: "In Marrow (Blood)",
            lang: "blood",
            code: `namespace charms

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
}`,
          },
        ],
      },
      {
        type: "p",
        text: "When handling a click in your screen or server packet handler, pass `out_deltas` with length at least `42 + extra_slots.len()` (41 player slots, 1 cursor slot, plus your accessory count) so `ClickOutcome.deltas_truncated` stays `false`. Slot ID `-1` (`storage.INV_DELTA_CARRIED_SLOT`) represents the cursor stack, and `-999` (`storage.CONTAINER_SLOT_OUTSIDE`) drops from the cursor.",
      },
      { type: "h2", id: "curios-item", text: "2. Defining an accessory item" },
      {
        type: "p",
        text: "Instead of subclassing `Item`, implementing `ICurioItem`, and registering a matching `curios:ring` item tag, declare a single 88-byte `content.ItemDef` and add it with `content.ContentPackBuilder.add_item`. Check allowed slot kinds directly with your item hash (`content.id_hash`) before calling `storage.apply_container_click`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Curios",
          filename: "Java",
          lang: "java",
          code: `public final class EmberRingItem extends Item implements ICurioItem {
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
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace charms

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
}`,
        },
      },
      { type: "h2", id: "curios-effects", text: "3. Passive ticks and attribute modifiers" },
      {
        type: "p",
        text: "Curios invokes `curioTick` and rebuilds an `ImmutableMultimap<Holder<Attribute>, AttributeModifier>` keyed by a `ResourceLocation` and `SlotContext`. Marrow subscribes to `HOOK_SERVER_TICK` (`.ServerTick` in `marrow.blood`), loops over each player's flat 4-slot accessory array, and toggles keyed modifiers inside `combat.AttributeMap` (which evaluates Minecraft's exact 3-stage `Add`, `MultiplyBase`, and `MultiplyTotal` formula) or refreshes `World.player_effect`.",
      },
      {
        type: "code-compare",
        left: {
          label: "Curios",
          filename: "Java",
          lang: "java",
          code: `@Override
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
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace charms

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
}`,
        },
        disclosureLabel: "Show marrow.blood manifest for charms",
        disclosureCode: {
          lang: "blood",
          label: "charms/marrow.blood",
          code: `Mod {
    id: "charms"
    name: "Charms"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Assets, .WorldRead, .WorldWrite, .Net, .Hud]
    hooks: [.Init, .ServerTick, .PlayerJoin, .PlayerLeave, .WorldSave, .Hud2d]
    // Kit manifest id from kits/vanilla/marrow.blood; in package.blood use Dep { name: "kit_vanilla", caps: [] }.
    deps: ["marrow/kits/vanilla"]
}`,
        },
      },
      { type: "h2", id: "curios-save", text: "4. Persistence with WorldSaveEnvelope" },
      {
        type: "p",
        text: "Curios stores accessory stacks inside the player's NBT tree via an attachment or capability and leaves schema drift to `DataFixerUpper`. Marrow wraps your serialized accessory bytes in `save.WorldSaveEnvelope`, stored under `data/marrow/<mod_id>.msav` with atomic `.msav.tmp` writes and automatic `.msav.bak` fallback on corruption. Your mod calls `marrow.Save.save_blob` and `marrow.Save.load_blob` without requesting `.Fs`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Curios",
          filename: "Java",
          lang: "java",
          code: `// Handled implicitly by Curios ICuriosItemHandler capability NBT,
// or by registering a custom AttachmentType<CompoundTag> per player:
CompoundTag tag = new CompoundTag();
ListTag list = new ListTag();
for (int i = 0; i < slots.size(); i++) {
    if (!slots.get(i).isEmpty()) {
        list.add(slots.get(i).save(provider));
    }
}
tag.put("Accessories", list);`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace charms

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
}`,
        },
      },
      { type: "h2", id: "curios-checklist", text: "5. Migration checklist" },
      {
        type: "steps",
        steps: [
          {
            title: "Replace slot JSON with fixed constants",
            text: "Assign each accessory category a contiguous range starting at `storage.PLAYER_INV_SLOT_COUNT` (`41`), and delete `data/curios/` and `data/trinkets/`.",
          },
          {
            title: "Move eligibility checks into Blood",
            text: "Define each accessory with `content.ItemDef` (`max_stack: 1u16`, `armor_slot: content.ARMOR_NONE`) and validate slot rules before calling `storage.apply_container_click`.",
          },
          {
            title: "Replace SlotContext callbacks with tick scans",
            text: "Enable `.ServerTick` (`HOOK_SERVER_TICK`) in `marrow.blood` and apply deterministic modifiers via `combat.AttributeMap` and `marrow.World.player_effect`.",
          },
          {
            title: "Persist with WorldSaveEnvelope and track dirty players",
            text: "Pair `save.DirtySaveTracker` with `save.encode_world_save_envelope` and `save.decode_world_save_with_fallback`, and broadcast visual changes with `marrow.Net.send_tracking`.",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 2. Coming from Patchouli
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-patchouli",
    group: COMING_FROM_GROUP,
    title: "Coming from Patchouli",
    short: "Coming from Patchouli",
    readTime: "6 min",
    summary:
      "Move from Patchouli book.json, entry JSON, and formatting macros to ui.draw_rich_text, layout.PagedState, layout.ScrollState, kit_vanilla.mc_tooltip, marrow.WorldRead multiblock checks, MLOC localization, and fast native reload via marrow dev.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Patchouli solves a real problem: players need in-game manuals, multiblock diagrams, and item references without leaving Minecraft. Its trade-off is a parallel JSON language (`book.json`, category folders, entry JSONs, custom `$(...)` macros, and hand-duplicated multiblock pattern arrays) that can silently drift away from your actual Java machine code or break when you rename an entry ID.",
      },
      {
        type: "p",
        text: "In Marrow, your guidebook is a normal pixel-native screen built from `ui.draw_rich_text`, `layout.PagedState`, `layout.ScrollState`, and `kit_vanilla.mc_tooltip`. Prose lives in standard `lang/en_us.json` compiled into `.clot` `MLOC` tables, multiblock validation runs against the **exact same** `marrow.WorldRead` + `graph.MultiblockSolver` code your machine uses, and `marrow docs` keeps your external API reference generated from `///` comments. Best of all, `marrow dev` reloads your edits quickly on save (fast native reload via `marrow dev`; live E2E timing benchmark in progress) instead of forcing a full client restart.",
      },
      {
        type: "callout",
        tone: "info",
        title: "Keep guide screens crisp and Minecraft-native",
        text: "`kit_vanilla` renders every panel, tab, scrollbar, and tooltip on the integer pixel grid (`GL_NEAREST`, `radius_px = 0`) with 9-slice stone or slate bevels and hard 1px drop shadows. Avoid smooth rounded web cards inside the game.",
      },
      { type: "h2", id: "patchouli-map", text: "At a glance" },
      {
        type: "table",
        headers: ["In Patchouli", "In Marrow", "Key difference"],
        rows: [
          [
            "book.json (name, landing_text, macros)",
            "Screen struct + `marrow.blood` + `en_us.json` (`MLOC`)",
            "No `book.json` schema version drift or custom macro tables.",
          ],
          [
            "categories/*.json and entries/*.json",
            "Typed Blood structs + `layout.PagedState`",
            "Entry IDs and page counts are integers checked at compile time.",
          ],
          [
            "Overflowing page splits by hand",
            "`layout.ScrollState` + `ui.push_clip` + `kit_vanilla.mc_scrollbar`",
            "Pure zero-allocation scroll state clamped against `NaN` and `Inf`.",
          ],
          [
            "Formatting macros ($(item), $(br), $(#HEX))",
            "`ui.draw_rich_text` (`§` and `§x§R§R§G§G§B§B`)",
            "Parsed via `text.parse_legacy`; wrapped with `text.wrap_mono` / `wrap_widths`.",
          ],
          [
            "Internal links ($(l:category/entry))",
            "`kit_vanilla.mc_button` calling `layout.PagedState.set`",
            "Broken links become compile errors instead of runtime red error text.",
          ],
          [
            "Hover text and recipe tooltips",
            "`kit_vanilla.mc_tooltip` / `mc_tooltip_themed`",
            "Automatically clamps inside all four viewport edges.",
          ],
          [
            "multiblock pattern JSON (mapping + pattern)",
            "`marrow.WorldRead` + `graph.MultiblockSolver`",
            "One validator drives both the live machine and the guide check.",
          ],
          [
            "Localized book copies + external wiki",
            "`.clot` `MLOC` (section 13) + `marrow docs --json`",
            "Sorted binary locale table (`marrow.Assets.localize`) plus extracted `///` docs.",
          ],
          [
            "/reload or full client restart",
            "`marrow dev` (fast native reload on save)",
            "Tweak layout, text, or colors and view them live without closing Minecraft.",
          ],
        ],
      },
      { type: "h2", id: "patchouli-files", text: "1. From nested JSON trees to Blood and MLOC" },
      {
        type: "p",
        text: "Instead of mirroring every category and locale across `data/<mod>/patchouli_books/<book>/en_us/...`, put your screen code in one Blood file and keep every translatable string inside `assets/<mod>/lang/en_us.json` (which fuses into the sorted binary `MLOC` table in `.clot` section 13, `SECT_LOCALIZATION`).",
      },
      {
        type: "files",
        filesTitle: "ember_guide/",
        files: [
          { path: "marrow.blood", note: "`side: .Client` (or `.Both`), `caps: [.Hud, .Input, .Assets, .WorldRead]`" },
          { path: "package.blood", note: "Depends on `marrow`, `ui`, `layout`, `text`, `graph`, and `kit_vanilla`" },
          { path: "guide.blood", note: "`GuideState` (`PagedState`, `ScrollState`), `draw_rich_text`, tooltips" },
          { path: "assets/ember/lang/en_us.json", note: "Standard Minecraft lang JSON compiled into `MLOC`" },
        ],
      },
      {
        kind: "code-compare",
        left: {
          label: "Patchouli",
          filename: "book.json",
          lang: "json",
          code: `{
  "name": "item.ember.guide_book",
  "landing_text": "Learn how to smelt alloys and build the $(thing)Ember Kiln$().",
  "version": 1,
  "use_resource_pack": true,
  "show_progress": false,
  "macros": {
    "$(heat)": "$(#FF7A2F)"
  }
}`,
        },
        right: {
          label: "Marrow",
          filename: "en_us.json",
          lang: "json",
          code: `{
  "guide.ember.title": "§6§lEmber Field Manual",
  "guide.ember.intro.heading": "§eGetting Started",
  "guide.ember.intro.body": "Build the §x§F§F§7§A§2§FEmber Kiln§r to smelt alloys with zero ticking block entities.",
  "guide.ember.kiln.heading": "§eEmber Kiln Frame",
  "guide.ember.kiln.tip": "3x3x3 to 18x18x18 hollow frame"
}`,
        },
      },
      { type: "h2", id: "patchouli-pages", text: "2. Rich text, paging, scrolling, and tooltips" },
      {
        type: "p",
        text: "Patchouli forces you to split long prose manually across separate `patchouli:text` page objects and wire `$(l:...)` link strings. In Marrow, `layout.PagedState` tracks the active chapter page (`new`, `set`, `next`, `prev`, `clamp`), while `layout.ScrollState` scrolls arbitrarily long entries inside a clipped `ui.push_clip` / `ui.pop_clip` region with `kit_vanilla.mc_scrollbar`. Render colored, bold, and shadowed glyphs with `ui.draw_rich_text`, and anchor hover notes with `kit_vanilla.mc_tooltip`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Patchouli",
          filename: "entry JSON",
          lang: "json",
          code: `{
  "name": "Getting Started",
  "icon": "ember:ember_brick",
  "category": "ember:basics",
  "pages": [
    {
      "type": "patchouli:text",
      "text": "Start by crafting $(item)Ember Bricks$().$(br2)See $(l:ember:basics/kiln)Ember Kiln$() for the frame layout."
    },
    {
      "type": "patchouli:text",
      "text": "Keep a valve on any wall face to transfer fluids and heat."
    }
  ]
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember_guide

/// Page index constants checked at compile time.
pub const PAGE_INTRO: u32 = 0u32
/// Page index for the Ember Kiln entry.
pub const PAGE_KILN: u32 = 1u32
/// Total pages in the Ember Field Manual.
pub const PAGE_COUNT: u32 = 2u32

/// Mutable view state kept across frames for the open guide screen.
@derive(Copy)
pub struct GuideState {
    /// Current page and total page count.
    pub pager: layout.PagedState
    /// Vertical scroll state for the active page body.
    pub scroll: layout.ScrollState
}

/// Creates initial guide state positioned on the intro page.
pub fn GuideState.new(content_h: f32, view_h: f32) -> GuideState {
    GuideState {
        pager: layout.PagedState.new(PAGE_COUNT)
        scroll: layout.ScrollState.new(content_h, view_h, 12.0f32)
    }
}

/// Draws the scrolled guide body, cross-link button, and hover tooltip.
pub fn draw_guide_page(
    mut ctx: ui.UiContext,
    mut st: GuideState,
    body_rect: marrow.Rect,
    heading: str,
    body_rich: str,
    hover_kiln: bool,
) needs { marrow.Input } {
    let th: kit_vanilla.VanillaTheme = kit_vanilla.VanillaTheme.light()
    let wheel_delta: f32 = marrow.Input.scroll_delta()
    if wheel_delta != 0.0f32 {
        layout.ScrollState.wheel(mut st.scroll, -wheel_delta)
    }

    let inner: marrow.Rect = kit_vanilla.mc_list_well(mut ctx, th, "guide_body", body_rect)
    let _depth: u8 = ui.push_clip(mut ctx, inner)
    let y0: f32 = inner.y + 6.0f32 - st.scroll.offset_y
    ui.draw_rich_text(mut ctx, heading, inner.x + 6.0f32, y0, 1.0f32, text.COLOR_BLACK, false)
    ui.draw_rich_text(mut ctx, body_rich, inner.x + 6.0f32, y0 + 14.0f32, 1.0f32, text.COLOR_BLACK, false)
    ui.pop_clip(mut ctx)

    let track: marrow.Rect = marrow.rect(body_rect.x + body_rect.w - 6.0f32, body_rect.y + 2.0f32, 4.0f32, body_rect.h - 4.0f32)
    kit_vanilla.mc_scrollbar(mut ctx, th, track, st.scroll.viewport_h, st.scroll.content_h, st.scroll.offset_y)

    let link_r: marrow.Rect = marrow.rect(body_rect.x, body_rect.y + body_rect.h + 6.0f32, 96.0f32, 20.0f32)
    if kit_vanilla.mc_button(mut ctx, th, "goto_kiln", "Ember Kiln", st.pager.page != PAGE_KILN, link_r) {
        layout.PagedState.set(mut st.pager, PAGE_KILN)
        st.scroll.offset_y = 0.0f32
    }

    if hover_kiln {
        let lines: [str; 2] = [
            "§73x3x3 to 18x18x18 hollow frame",
            "§8Click to open kiln checklist",
        ]
        kit_vanilla.mc_tooltip(mut ctx, "§6Ember Kiln", lines)
    }
}`,
        },
      },
      { type: "h2", id: "patchouli-multiblock", text: "3. Multiblock validation without duplicated JSON" },
      {
        type: "p",
        text: "A Patchouli `multiblock` page stores an ASCII pattern array that only exists inside the book. When you change a machine's valid frame or valve rule in Java, the book quietly shows the wrong diagram until someone edits the JSON by hand. In Marrow, call the same `graph.MbSpec` and `graph.MultiblockSolver` backed by `marrow.WorldRead.get_block`. When a block is missing or misplaced, `graph.MbResult` returns the exact `err_code` and `(err_x, err_y, err_z)` coordinates to display right inside your guide or highlight in-world.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Patchouli",
          filename: "multiblock JSON",
          lang: "json",
          code: `{
  "type": "patchouli:multiblock",
  "name": "Ember Kiln",
  "multiblock": {
    "mapping": {
      "B": "ember:ember_brick",
      "0": "ember:kiln_controller"
    },
    "pattern": [
      ["BBB", "BBB", "BBB"],
      ["BBB", "B B", "B0B"],
      ["BBB", "BBB", "BBB"]
    ]
  }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember_guide

/// Validates a 3x3x3 hollow kiln frame directly from the live world.
pub fn check_kiln_in_world(
    dim: i32,
    ox: i32,
    oy: i32,
    oz: i32,
    brick_id: u32,
    controller_id: u32,
) -> graph.MbResult needs { marrow.WorldRead } {
    let roles: [u8; 27] = [graph.ROLE_EMPTY; 27]
    let ly: u32 = 0u32
    while ly < 3u32 {
        let lz: u32 = 0u32
        while lz < 3u32 {
            let lx: u32 = 0u32
            while lx < 3u32 {
                let state_id: u32 = marrow.WorldRead.get_block(
                    dim,
                    ox + lx.to_i32(),
                    oy + ly.to_i32(),
                    oz + lz.to_i32(),
                )
                let idx: u64 = graph.mb_index(lx, ly, lz, 3u32, 3u32)
                if state_id == controller_id {
                    roles[idx] = graph.ROLE_CONTROLLER
                } else if state_id == brick_id {
                    roles[idx] = graph.ROLE_FRAME
                }
                lx += 1u32
            }
            lz += 1u32
        }
        ly += 1u32
    }

    let spec: graph.MbSpec = graph.MbSpec.hollow_framed(3u32, 18u32)
    let solver: graph.MultiblockSolver = graph.MultiblockSolver.new()
    graph.MultiblockSolver.validate(
        mut solver,
        spec,
        ox, oy, oz,
        3u32, 3u32, 3u32,
        roles,
        ox, oy, oz,
    )
}`,
        },
      },
      { type: "h2", id: "patchouli-l10n-reload", text: "4. MLOC localization, marrow docs, and live reload" },
      {
        type: "p",
        text: "Use `text.parse_mc_lang_json` (for `en_us.json`) and `text.parse_mc_lang_17` (for `1.7.10` `en_US.lang`) with `pack.ClotBuilder` to compile translations into a deterministic, sorted binary `MLOC` table in `.clot` section 13 (today `marrow fuse` copies raw `assets/` into section 4; automated `MLOC` emission during `marrow fuse` is in progress). At runtime, read entries with `marrow.Assets.localize(key_hash, mut out)` or inspect raw `MLOC` blobs with `text.locale_get` and `text.format_template`. For external API docs, run `marrow docs` to extract `///` comments straight into plain text or JSON. While editing your guide UI or copy, keep `marrow dev` running for fast native reload on save (live E2E timing benchmark in progress).",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# Live-reload your guide UI and copy on save (fast native reload via marrow dev)
marrow dev ./ember_guide --game-dir ./run

# Extract /// API docs for your website or wiki as plain text or JSON
marrow docs --root ./ember_guide --json --out guide-api.json
marrow docs --root packages --symbol layout.PagedState`,
      },
      { type: "h2", id: "patchouli-checklist", text: "5. Migration checklist" },
      {
        type: "steps",
        steps: [
          {
            title: "Move prose into standard lang JSON",
            text: "Extract text from Patchouli entry JSONs into `assets/<mod>/lang/en_us.json` so `text.parse_mc_lang_json` (or `marrow fuse` once wired) compiles a sorted `MLOC` table. Swap `$(l)`/`$(#HEX)` macros for `§` and `§x§R§R§G§G§B§B` codes.",
          },
          {
            title: "Replace page files with PagedState and ScrollState",
            text: "Use `layout.PagedState` for integer page indices and `layout.ScrollState` with `ui.push_clip` / `ui.pop_clip` and `kit_vanilla.mc_scrollbar` for long entries.",
          },
          {
            title: "Delete duplicated multiblock JSON patterns",
            text: "Share one `graph.MbSpec` and `graph.MultiblockSolver` between your machine and your guide, reading live blocks with `marrow.WorldRead.get_block`.",
          },
          {
            title: "Iterate live with marrow dev and generate web docs",
            text: "Run `marrow dev` for fast native reloads on save instead of restarting Minecraft, and run `marrow docs --json` to publish matching API docs.",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 3. Coming from tech mod APIs
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-mekanism-enderio-apis",
    group: COMING_FROM_GROUP,
    title: "Coming from tech mod APIs",
    short: "Coming from tech mod APIs",
    readTime: "6 min",
    summary:
      "Replace incompatible IEnergyStorage, MekanismEnergy, IFluidHandler, IChemicalHandler, IHeatHandler, and IItemHandler wrappers with Marrow's single 16-byte ResourceStack, graph CSR networks, thermo integer heat, and StorageLedger.reserve_all.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Building a conduit, pipe, or machine in modded Java means wrapping five separate APIs with five different unit systems. ForgeEnergy stores `int` FE. Mekanism stores `FloatingLong` Joules (`2.5 J = 1 FE`). Forge `IFluidHandler` uses `1,000 mB` per bucket while Fabric Transfer API uses `81,000` droplets. Chemicals split into four handlers (`Gas`, `InfuseType`, `Pigment`, `Slurry`). Heat uses `double` Kelvin that drifts or turns into `NaN`. Every pipe mod ends up maintaining hundreds of lines of conversion adapters just to talk to neighboring machines.",
      },
      {
        type: "p",
        text: "Marrow replaces all of them with **one** 16-byte value type: `resource.ResourceStack` (an 8-byte `ResourceKey` plus an exact `i64` `amount`). Every mod simulates in the same integer base units, exchanges items, fluids, chemicals, and energy across mod boundaries through `PortBus` (`WorldRead.port_query_neighbor` / `port_slot_get` and `WorldWrite.port_register` / `port_unregister` / `port_insert` / `port_extract` / `port_transfer`, plus `WorldWrite.storage_transfer` for vanilla blocks), runs cable topology on flat `graph.CsrGraph` arrays, solves heat in integer milli-Kelvin (`thermo.HeatGrid`), and reserves multi-resource recipes atomically with `resource.StorageLedger.reserve_all`.",
      },
      { type: "h2", id: "tech-map", text: "At a glance" },
      {
        type: "table",
        headers: ["In Java tech mod APIs", "In Marrow", "Key difference"],
        rows: [
          [
            "IItemHandler",
            "`resource.ResourceStack` (`ResourceKind.Item`)",
            "Exact `i64` count (no 2.1B `i32` cap); zero `ItemStack` copies on simulate.",
          ],
          [
            "IFluidHandler (1,000 mB)",
            "`resource.ResourceStack` (`ResourceKind.Fluid`)",
            "`81,000` units/bucket (`1 mB = 81`); divides cleanly by 2, 3, 9, and 1,000.",
          ],
          [
            "IChemicalHandler (4 sub-types)",
            "`resource.ResourceStack` (`ResourceKind.Chemical`)",
            "Gas, infuse, pigment, and slurry share one stack and `81,000` bucket scale.",
          ],
          [
            "IEnergyStorage / MekanismEnergy",
            "`resource.ResourceStack` (`ResourceKind.Energy`)",
            "`1 E` = `1 FE/RF` integer. Joules (`J`, `2.5x`) are **display-only**.",
          ],
          [
            "IHeatHandler (double Kelvin)",
            "`thermo.HeatGrid` + `ResourceKind.Heat`",
            "`1 mK` integer milli-Kelvin (`i64`). Zero floats, zero `NaN`.",
          ],
          [
            "Redstone conduit channels",
            "`graph.RedstoneNet` + `ResourceKind.Redstone`",
            "16 channels (`0..15`), evaluated per connected CSR component.",
          ],
          [
            "DynamicNetwork / ConduitBundle",
            "`graph.GridManager` + `graph.CsrGraph`",
            "Flat SoA/CSR arrays with explicit `set_chunk_loaded` tracking.",
          ],
          [
            "Manual simulate-then-extract loop",
            "`resource.StorageLedger.reserve_all`",
            "All-or-nothing atomic reservation across mixed items, fluids, and energy.",
          ],
        ],
      },
      { type: "h2", id: "tech-units", text: "1. One 16-byte ResourceStack and canonical units" },
      {
        type: "p",
        text: "`resource.ResourceKey` packs a 3-bit `ResourceKind` (`Item`, `Fluid`, `Chemical`, `Energy`, `Heat`, `Redstone`, `Mana`, `Experience`), a 28-bit ID (`0..0x0FFF_FFFF`), and a 32-bit `meta_hash` into one `u64`. Pairing it with an `i64` `amount` gives a 16-byte `Copy` struct (`@derive(Copy, Eq)`). Use `checked_add_i64`, `checked_sub_i64`, `sat_add_i64`, and `sat_sub_i64` so overflow is impossible.",
      },
      {
        type: "table",
        headers: ["Domain", "Canonical base unit (i64)", "Constants and notes"],
        rows: [
          ["Items", "`1` unit = `1` item", "Use `text.format_compact_count` for UI badges."],
          [
            "Fluids & chemicals",
            "`81,000` units = `1` bucket",
            "`FLUID_UNITS_PER_BUCKET = 81_000`, `FLUID_UNITS_PER_BOTTLE = 27_000`, `FLUID_UNITS_PER_MB = 81`. One ingot = `9,000`, one nugget = `1,000`.",
          ],
          [
            "Energy",
            "`1 E` = `1 FE` / `1 RF`",
            "Joules (`J`) multiply by `2.5x` **only when formatting text**. Simulation never stores `J` or floats, so FE-to-J-to-FE round-trips lose zero energy.",
          ],
          [
            "Heat",
            "`1 mK` (milli-Kelvin)",
            "`TEMP_ZERO_MK = 0`, `TEMP_FREEZE_WATER_MK = 273_150`, `TEMP_AMBIENT_MK = 300_000`, `TEMP_BOIL_WATER_MK = 373_150`, `TEMP_MAX_MK = 1_000_000_000`.",
          ],
          ["Redstone", "16 channels (`0..15`)", "`graph.CHANNEL_COUNT = 16`, signal power `0..15` (`graph.REDSTONE_MAX = 15`)."],
          ["Mana & XP", "`1` canonical unit", "Exact `i64` counters for magic or experience mods."],
        ],
      },
      {
        kind: "code-compare",
        left: {
          label: "Forge + Mekanism",
          filename: "Java",
          lang: "java",
          code: `// Separate capability probe and unit conversion per handler type:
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
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace conduit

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
}`,
        },
      },
      { type: "h2", id: "tech-graph", text: "2. Flat CSR networks instead of pointer graphs" },
      {
        type: "p",
        text: "Java cable networks typically keep `HashMap<BlockPos, BlockEntity>` lookups and `Set<Transmitter>` object graphs that chase pointers and allocate per tick. Marrow's `graph.GridManager` stores nodes in flat SoA vectors and rebuilds a compressed sparse row (`graph.CsrGraph`) index only when topology changes (`rebuild_if_dirty`). On Marrow's measured 10,000-node SoA tick benchmark (7,500 edges), a full tick takes **35.56 us** with **0 B** allocated, compared to **181.44 us** (180.0 KB/tick, **5.10x** slower) for an OpenJDK 25 `HashMap<Long, BlockEntity>` baseline.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Java",
          filename: "Conduit / Network",
          lang: "java",
          code: `// Typical per-conduit pointer graph rebuild:
Set<ConduitNode> visited = new HashSet<>();
Queue<BlockPos> queue = new ArrayDeque<>();
queue.add(origin);
while (!queue.isEmpty()) {
    BlockPos p = queue.poll();
    BlockEntity be = level.getBlockEntity(p);
    if (be instanceof ConduitBundleEntity bundle && visited.add(bundle.node())) {
        for (Direction d : Direction.values()) queue.add(p.relative(d));
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace conduit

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
}`,
        },
      },
      { type: "h2", id: "tech-thermo", text: "3. Integer milli-Kelvin heat with zero floats" },
      {
        type: "p",
        text: "Mekanism's `IHeatHandler` passes `double` heat capacities and inverse conduction across machines, which can accumulate floating-point drift across save/load cycles or explode to `Infinity`/`NaN` on tiny heat capacities. `thermo.HeatGrid` stores every temperature in integer milli-Kelvin (`i64`) and steps coupled nodes using exact integer math, clamping temperatures between `0 mK` and `1,000,000,000 mK`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Mekanism",
          filename: "IHeatHandler (Java)",
          lang: "java",
          code: `double tempK = boiler.getTemperature(0);
double delta = (heater.getTemperature(0) - tempK) / (heater.getInverseConduction(0) + boiler.getInverseConduction(0));
heater.handleHeat(-delta);
boiler.handleHeat(delta);`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace conduit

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
}`,
        },
      },
      { type: "h2", id: "tech-ledger", text: "4. Atomic bulk reserves with StorageLedger" },
      {
        type: "p",
        text: "A classic autocrafting bug is running `extractItem(..., true)` for three ingredients, seeing all three pass, and then crashing or losing a race on the third real extract (duping or voiding items). Marrow separates fixed-slot containers (`resource.Inventory`, for chests and machine slots) from bulk storage networks (`resource.StorageLedger`). Call `StorageLedger.reserve_all` to lock every required item, fluid, chemical, and energy stack in **one all-or-nothing transaction**. If any single ingredient is short, nothing is reserved. When the craft finishes, call `commit_reserved` (or `unreserve` to cancel cleanly).",
      },
      {
        kind: "code-compare",
        left: {
          label: "Java",
          filename: "Simulate loop",
          lang: "java",
          code: `// Must manually roll back if the second or third real extract fails:
if (items.extract(iron, 4, true) < 4) return false;
if (energy.extractEnergy(2000, true) < 2000) return false;
items.extract(iron, 4, false);
energy.extractEnergy(2000, false);`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace conduit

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
}`,
        },
      },
      { type: "h2", id: "tech-checklist", text: "5. Migration checklist" },
      {
        type: "steps",
        steps: [
          {
            title: "Delete per-domain capability wrappers",
            text: "Route items, fluids, chemicals, energy, and heat through `resource.ResourceStack` and `marrow.WorldWrite.storage_transfer`.",
          },
          {
            title: "Convert stored Joules and millibuckets to base units",
            text: "Store `1 E` (`1 FE/RF`) for energy (render `J` at `2.5x` only in UI), multiply `mB` by `81` (`81,000` per bucket), and convert Kelvin doubles to integer `1 mK`.",
          },
          {
            title: "Move cable graphs into graph.GridManager",
            text: "Register block nodes with `graph.pack_pos`, forward chunk load/unload to `set_chunk_loaded`, and call `rebuild_if_dirty` before stepping `ChannelRouter` or `RedstoneNet`.",
          },
          {
            title: "Use StorageLedger.reserve_all for crafting jobs",
            text: "Keep fixed slots in `resource.Inventory` and bulk network stock in `resource.StorageLedger` with atomic `reserve_all`, `commit_reserved`, and `unreserve`.",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 4. Coming from Bukkit, Paper & Spigot
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-bukkit-paper",
    group: COMING_FROM_GROUP,
    title: "Coming from Bukkit, Paper & Spigot",
    short: "Coming from Bukkit, Paper & Spigot",
    readTime: "6 min",
    summary:
      "Map JavaPlugin, Listener, CommandExecutor, BukkitScheduler, InventoryHolder chest menus, and PersistentDataContainer to marrow.blood, typed hooks, cmd.CmdTree, storage.PlayerInvMirror, and save.WorldSaveEnvelope, plus real custom content without CustomModelData hacks.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Bukkit, Spigot, and Paper trained a generation of Minecraft developers on a simple loop: extend `JavaPlugin`, register a `Listener` with `@EventHandler`, parse `String[] args` in a `CommandExecutor`, schedule repeating ticks with `BukkitScheduler`, cancel clicks inside fake `InventoryHolder` chests to build menus, and stash custom data in `PersistentDataContainer`.",
      },
      {
        type: "p",
        text: "Marrow preserves that crisp, server-friendly workflow with `side: .Server` in `marrow.blood`, minus the reflection, unsafe `/reload confirm` leaks, and chest-GUI workarounds. And whenever you flip a mod to `side: .Both`, you leave vanilla protocol hacks behind completely.",
      },
      {
        type: "callout",
        tone: "info",
        title: "Real custom content without CustomModelData hacks",
        text: "Bukkit and Paper plugins are trapped inside the vanilla client protocol, forcing you to fake custom items with `CustomModelData` overrides, invisible armor stands, note-block state hijacking, and forced server resource packs. Flip `side: .Server` to `side: .Both` in `marrow.blood` and ship **real custom blocks** (`content.BlockDef`), **real custom items** (`content.ItemDef`), **real 3D models** (`.clot` section 12), and **native `Mojangles`-style UIs** (`kit_vanilla` and `marrow.Ui`) inside one verified `pack.clot`.",
      },
      { type: "h2", id: "bukkit-map", text: "At a glance" },
      {
        type: "table",
        headers: ["In Bukkit / Paper / Spigot", "In Marrow", "Key difference"],
        rows: [
          [
            "plugin.yml / paper-plugin.yml",
            "`marrow.blood` (`side: .Server` or `.Both`)",
            "Declares explicit `caps` and `hooks`; validated before launch.",
          ],
          [
            "JavaPlugin (onEnable / onDisable)",
            "Plain `on_init` / `on_shutdown` functions",
            "No base class inheritance or reflection plugin loader.",
          ],
          [
            "Listener + @EventHandler",
            "`hooks: [...]` (`HOOK_BLOCK_INTERACT`, etc.)",
            "Static dispatch across 45 typed hooks; crashing mods are quarantined.",
          ],
          [
            "CommandExecutor + TabCompleter",
            "`cmd.CmdTree` + `HOOK_COMMAND_EXEC`",
            "Brigadier-style typed parser with selectors, ranges, `min_perm`, and `cmd.suggest`.",
          ],
          [
            "BukkitScheduler.runTaskTimer",
            "`HOOK_SERVER_TICK` (`on_server_tick`)",
            "Deterministic 20 Hz tick counter with no hidden thread races.",
          ],
          [
            "InventoryHolder + InventoryClickEvent",
            "`storage.PlayerInvMirror` + `apply_container_click`",
            "Exact `doClick` solver emitting `InvDelta` (or native `marrow.WorldWrite.open_screen` UI on `.Both`).",
          ],
          [
            "PersistentDataContainer (PDC)",
            "`save.WorldSaveEnvelope` + `marrow.Save.save_blob`",
            "Authenticated binary `data/marrow/<mod_id>.msav` with `.msav.bak` fallback; no `.Fs`.",
          ],
          [
            "CustomModelData + chest-GUI hacks",
            "`content.BlockDef` / `ItemDef` + `kit_vanilla` (`side: .Both`)",
            "True custom blocks, items, 3D models, and pixel-native `Mojangles` UIs.",
          ],
          [
            "/reload confirm (leaks classloaders)",
            "`marrow dev` (fast native reload on save)",
            "Shadow-copied native reload with state preserved and crash isolation.",
          ],
        ],
      },
      { type: "h2", id: "bukkit-manifest", text: "1. Manifest and lifecycle: JavaPlugin to marrow.blood" },
      {
        type: "p",
        text: "Start with `side: .Server` when porting pure server-side features like warps, claims, economy ledgers, or moderation commands. Switch to `side: .Both` when you also want custom blocks, items, 3D models, or native client screens. Every capability (`caps`) and hook (`hooks`) is listed up front so server owners can audit what a mod touches before loading it.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Paper",
          filename: "paper-plugin.yml",
          lang: "text",
          code: `name: Waystones
version: 0.1.0
main: com.example.waystones.WaystonesPlugin
api-version: "1.21"
commands:
  warp:
    description: Teleport to a saved warp
    permission: waystones.warp`,
        },
        right: {
          label: "Marrow",
          filename: "marrow.blood",
          lang: "blood",
          code: `Mod {
    id: "waystones"
    name: "Waystones"
    version: "0.1.0"
    side: .Server
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.WorldRead, .WorldWrite, .Net]
    hooks: [.Init, .Shutdown, .ServerTick, .BlockInteract, .CommandExec, .WorldSave]
    deps: []
}`,
        },
      },
      { type: "h2", id: "bukkit-events", text: "2. Typed hooks and tick scheduling" },
      {
        type: "p",
        text: "Paper scans `@EventHandler` annotations at startup and allocates event objects on every interaction. Marrow dispatches statically using a 64-bit hook mask (`HOOK_BLOCK_INTERACT`, `HOOK_SERVER_TICK`, `HOOK_COMMAND_EXEC`, `HOOK_PLAYER_JOIN`, `HOOK_BLOCK_BREAK`, and 35 more). Instead of `BukkitScheduler.runTaskTimer(plugin, task, 0L, 100L)`, keep a `u64` counter in your mod state and step every `N` server ticks inside `on_server_tick` (20 ticks per second). Because ticks are explicit, your mod is deterministic and trivial to test with `marrow test`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Paper",
          filename: "Java",
          lang: "java",
          code: `public final class WaystonesPlugin extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tickCooldowns, 20L, 20L);
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
            getLogger().info("Clicked " + event.getClickedBlock().getType());
        }
    }

    private void tickCooldowns() { /* runs once per second */ }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace waystones

/// Minimal server state for the Waystones mod.
@derive(Copy, Eq)
pub struct WaystoneState {
    /// Total server ticks processed since load (20 ticks = 1 second).
    pub ticks: u64
    /// Total right-click block interactions observed.
    pub interacts: u64
}

/// Hook mask for lifecycle, ticks, block clicks, and commands.
pub const REQUIRED_HOOKS: u64 = wire.HOOK_SERVER_TICK | wire.HOOK_BLOCK_INTERACT | wire.HOOK_COMMAND_EXEC

/// Called on every server tick (20 Hz). Replaces BukkitScheduler.runTaskTimer.
pub fn on_server_tick(mut st: WaystoneState) needs { marrow.Core } {
    st.ticks += 1u64
    if st.ticks % 20u64 == 0u64 {
        // Runs once per second with zero scheduler allocations.
        let _now: u64 = marrow.Core.tick()
    }
}

/// Called on HOOK_BLOCK_INTERACT with a compact 16-byte WorldEvent.
pub fn on_block_interact(mut st: WaystoneState, _ev: marrow.WorldEvent) needs { marrow.Core } {
    st.interacts += 1u64
    marrow.Core.log(marrow.LogLevel.Info, "Waystone clicked")
}`,
        },
      },
      { type: "h2", id: "bukkit-commands", text: "3. Commands and tab completion with cmd.CmdTree" },
      {
        type: "p",
        text: "Skip writing manual `if (args.length < 2)` ladders in `CommandExecutor` and a separate `TabCompleter`. `cmd.CmdTree` is a flat arena-backed Brigadier-style tree supporting `Literal`, `Selector` (`@p`, `@a`, `@s`, `@e`), `Enum`, `Word`, `Quoted`, `Greedy`, `Ident`, `Int`, `Long`, `Float`, `Double`, `BlockPos`, and `Vec3`. Set permission levels (`0..4`) with `set_perm`, numeric bounds with `set_range`, and get both `cmd.parse` and `cmd.suggest` tab completions from the same tree.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Paper",
          filename: "Java",
          lang: "java",
          code: `public final class WarpCommand implements CommandExecutor, TabCompleter {
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1) return false;
        if (!sender.hasPermission("waystones.warp")) return true;
        if (args[0].equals("spawn") || args[0].equals("hub")) {
            p.sendMessage("Warping to " + args[0]);
            return true;
        }
        return false;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] args) {
        return args.length == 1 ? List.of("spawn", "hub") : List.of();
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace waystones

/// Handler ID for /warp <name>.
pub const CMD_WARP_GO: u32 = 1u32
/// Handler ID for /warp set <name> (operator level 2).
pub const CMD_WARP_SET: u32 = 2u32

/// Builds the /warp command tree for both parsing and tab completion.
pub fn build_commands() -> cmd.CmdTree {
    let t: cmd.CmdTree = cmd.CmdTree.new()
    let root: u32 = cmd.CmdTree.add_literal(mut t, "warp")
    cmd.CmdTree.add_child(mut t, cmd.ROOT_NODE, root)

    // /warp <spawn|hub>
    let dest: u32 = cmd.CmdTree.add_arg(mut t, "name", cmd.ArgKind.Enum)
    let presets: [str; 2] = ["spawn", "hub"]
    cmd.CmdTree.set_enum(mut t, dest, presets)
    cmd.CmdTree.set_exec(mut t, dest, CMD_WARP_GO)
    cmd.CmdTree.add_child(mut t, root, dest)

    // /warp set <name> (perm 2)
    let set_lit: u32 = cmd.CmdTree.add_literal(mut t, "set")
    cmd.CmdTree.set_perm(mut t, set_lit, 2u8)
    let set_name: u32 = cmd.CmdTree.add_arg(mut t, "name", cmd.ArgKind.Word)
    cmd.CmdTree.set_exec(mut t, set_name, CMD_WARP_SET)
    cmd.CmdTree.add_child(mut t, set_lit, set_name)
    cmd.CmdTree.add_child(mut t, root, set_lit)
    t
}

/// Parses an incoming command string inside HOOK_COMMAND_EXEC.
pub fn dispatch_command(tree: cmd.CmdTree, input: str, perm_level: u8) -> cmd.ParseResult {
    cmd.parse(tree, input, perm_level)
}`,
        },
      },
      { type: "h2", id: "bukkit-menus", text: "4. Inventories and GUIs without chest-menu hacks" },
      {
        type: "p",
        text: "On Bukkit and Paper, building a menu means opening a fake 54-slot chest via `InventoryHolder` and defensively cancelling `InventoryClickEvent` (plus `InventoryDragEvent`, shift-clicks, and hotbar number keys) so players cannot steal button items. In Marrow, `storage.PlayerInvMirror` and `storage.apply_container_click` implement the complete `AbstractContainerMenu.doClick` matrix (`PickupLeft`, `PickupRight`, `QuickMoveShift`, `SwapHotbar`, `ThrowOne`, `ThrowAll`, `PickupAllDouble`, `CloneCreative`, `DragEndEven`, `DragEndOne`) with zero heap allocations and mass-conserving `InvDelta` output. On `side: .Both`, skip chest menus entirely for non-inventory screens and open a real `kit_vanilla` UI with `marrow.WorldWrite.open_screen`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Paper",
          filename: "Java",
          lang: "java",
          code: `@EventHandler
public void onMenuClick(InventoryClickEvent event) {
    if (!(event.getInventory().getHolder() instanceof WarpMenuHolder)) return;
    event.setCancelled(true);
    if (event.getRawSlot() == 13 && event.getWhoClicked() instanceof Player p) {
        p.closeInventory();
        p.performCommand("warp spawn");
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace waystones

/// Runs a real slot-container click with zero heap allocations and deduplicated deltas.
pub fn handle_vault_click(
    mut inv: storage.PlayerInvMirror,
    mut vault_slots: [storage.MirrorSlot],
    slot_idx: i32,
    kind: storage.ContainerClickKind,
    button: u8,
    rules: [storage.SlotGroupRule],
    mut out_deltas: [storage.InvDelta],
) -> storage.ClickOutcome {
    let empty_drag: [i32; 0] = []
    storage.apply_container_click(
        mut inv,
        mut vault_slots,
        slot_idx,
        kind,
        button,
        empty_drag,
        rules,
        mut out_deltas,
    )
}

/// On side: .Both, open a native screen instead of a fake chest inventory.
pub fn open_warp_screen(player_id: u32, dim: i32, x: i32, y: i32, z: i32) -> bool needs { marrow.WorldWrite } {
    marrow.WorldWrite.open_screen(player_id, 1u16, dim, x, y, z)
}`,
        },
      },
      { type: "h2", id: "bukkit-pdc", text: "5. Persistence: PersistentDataContainer to WorldSaveEnvelope" },
      {
        type: "p",
        text: "Paper's `PersistentDataContainer` attaches string-keyed tags onto individual chunks, items, or entities, which works for tiny flags but scatters global server state across chunk files. Marrow gives every mod an authenticated `save.WorldSaveEnvelope` stored under `data/marrow/<mod_id>.msav` with atomic `.msav.tmp` writes, automatic `.msav.bak` recovery on corruption, and explicit `schema_version` upgrades via `save.SchemaMigrator`. Track dirty mods with `save.DirtySaveTracker` and persist through `marrow.Save.save_blob` without needing `.Fs`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Paper",
          filename: "Java",
          lang: "java",
          code: `NamespacedKey key = new NamespacedKey(plugin, "warp_blob");
PersistentDataContainer pdc = world.getPersistentDataContainer();
pdc.set(key, PersistentDataType.BYTE_ARRAY, encodedBytes);

byte[] loaded = pdc.get(key, PersistentDataType.BYTE_ARRAY);`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace waystones

/// World-save blob identifier for the warp table.
pub const WARP_BLOB_KEY: u64 = 0x5741_5953_0000_0001u64

/// Wraps encoded warp bytes in a WorldSaveEnvelope and saves via the Save service.
pub fn save_warps(world_tick: u64, payload: [u8]) -> bool needs { marrow.Save } fails { save.SaveError } {
    let envelope_bytes: Vec<u8> = save.encode_world_save_envelope(
        "waystones",
        1u32,
        world_tick,
        payload,
        true,
    )?
    marrow.Save.save_blob(WARP_BLOB_KEY, envelope_bytes)
}

/// Loads the primary warp envelope and recovers automatically from backup bytes if damaged.
pub fn load_warps(primary: [u8], backup: [u8]) -> save.WorldSaveLoadResult {
    save.decode_world_save_with_fallback(primary, backup, "waystones", 4_194_304u64)
}`,
        },
      },
      { type: "h2", id: "bukkit-checklist", text: "6. Migration checklist" },
      {
        type: "steps",
        steps: [
          {
            title: "Choose side: .Server or side: .Both",
            text: "Replace `plugin.yml` or `paper-plugin.yml` with `marrow.blood`. Keep `.Server` for server-only rules, or pick `.Both` to add custom blocks, items, 3D models, and native `Mojangles` UIs.",
          },
          {
            title: "Replace @EventHandler and BukkitScheduler with hooks",
            text: "Declare `.ServerTick`, `.BlockInteract`, `.CommandExec`, and `.WorldSave` in `marrow.blood`. Move repeating tasks into explicit tick counters inside `on_server_tick`.",
          },
          {
            title: "Port CommandExecutor strings to cmd.CmdTree",
            text: "Define one flat command tree with `ArgKind`, `set_perm`, and `set_enum` so parsing (`cmd.parse`) and tab completion (`cmd.suggest`) stay in sync.",
          },
          {
            title: "Replace chest-GUI hacks and PDC blobs",
            text: "Use `storage.PlayerInvMirror` + `storage.apply_container_click` for real container slots (or `marrow.WorldWrite.open_screen` for native screens), and `save.WorldSaveEnvelope` for crash-safe persistence.",
          },
        ],
      },
    ],
  },
];
