---
title: Coming from JEI
description: Map IModPlugin, recipe categories, catalysts, transfer handlers, and GUI exclusion areas to Marrow's craft.RecipeIndex, layout.ExclusionSet, atomic server-authoritative transfer, and JEIP01 bookmarks.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

In Java modding, JEI scans your classpath for `@JeiPlugin`, registers mutable category classes, and delegates `[+]` grid filling to per-mod `IRecipeTransferHandler` callbacks. In Marrow, [MarrowMC/jei](https://github.com/MarrowMC/jei) (an unofficial clean-room port inspired by `mezz/JustEnoughItems`, MIT) reads flat CSR data from `craft.RecipeIndex` and `jei.JeiCatalog`, avoids your screen via `layout.ExclusionSet`, and executes `[+]` transfers atomically on the server.

## 1. Concept and API map {#jei-map}

| In JEI | In Marrow | Key difference |
|---|---|---|
| IModPlugin (@JeiPlugin) | `jei.JeiCatalog` + `craft.RecipeIndex` registration | No classpath annotation scanning or reflection. Populate and call `build()` once. |
| IRecipeCategory\<T> | `craft.RecipeKind` + `machine_type: u32` | Covers `Shaped`, `Shapeless`, `Smelting`, `Processing`, `Smithing`, `Brewing`, and `Custom`. |
| IRecipeLayoutBuilder | `craft.Ingredient` + `craft.Output` | Supports `.item`, `.tag`, `.catalyst`, `.tag_catalyst`, `.with_slot(slot)` (entries sharing a `slot` are OR alternatives; default `INGREDIENT_SLOT_AUTO` gets its own slot), `.guaranteed`, and `.chance(key, count, chance_bps)`. |
| IRecipeRegistration | `craft.RecipeIndex.add_recipe` / `add_simple` + `build()` | Compiles flat CSR postings for `R` (`recipes_producing`) and `U` (`recipes_using`) lookups. |
| IRecipeCatalystRegistration | `craft.Ingredient.catalyst` / `tag_catalyst` + `recipes_for_machine` | Catalysts are non-consumed inputs indexed right alongside the recipe graph. |
| IRecipeTransferHandler | `net.JeiTransferC2sV2` / `net.JeiTransferResultS2c` (`"marrow:recipe_transfer"`) | Client sends a fixed `30 B` `net.JeiTransferC2sV2` (`PKT_JEI_TRANSFER_V2_C2S`) carrying player, `screen_id`, `screen_rev`, `recipe_id`, `category_hash`, `mode`, and `allow_partial_ghost`. Server validates reach and revision atomically and replies with a `48 B` `net.JeiTransferResultS2c` (`missing_mask`, `ghost_mask`, and `JeiTransferStatus`). |
| IGuiContainerHandler (exclusion areas) | `marrow.Ui.r#region(id, r, true)` + `layout.ExclusionSet` | Zero-alloc fixed set of `64` rects. `layout.carve_right_panel` and `carve_left_panel` resize JEI around your open screen. |
| IIngredientFilter / search | `text.TrigramIndex` + `jei.ExtQuery.parse` + `jei.ExtRegex` | Case-insensitive 24-bit trigram index plus `@mod`, `#tag`, `$tooltip`, `^color`, `\|`, `-`, quotes, and non-backtracking Thompson NFA `r/.../` regex (capped at `256` states, zero ReDoS). |
| jei-bookmarks.ini | `jei.JeiProfile` (`JEIP01` binary bundle) | Packs named collapsible bookmark groups (`JEIBMK02`), hidden subsets (`JEICFG01`), and inventory saves (`JEISAV01`) up to `4 MiB`, authenticated via `save.encode_blob`. |

## 2. Registering recipes and catalysts {#jei-recipes}

Insert items, tags, catalysts, and outputs into `craft.RecipeIndex` (storing each definition as `craft.RecipeDef`), then call `build()`. The same index drives JEI's `R` (recipes) and `U` (uses) hotkeys and `craft.AutocraftSolver`.

:::compare
```java label=JEI
@JeiPlugin
public class MyJeiPlugin implements IModPlugin {
    @Override
    public void registerCategories(IRecipeCategoryRegistration reg) {
        reg.addRecipeCategories(new CrusherCategory(reg.getJeiHelpers().getGuiHelper()));
    }
    @Override
    public void registerRecipes(IRecipeRegistration reg) {
        reg.addRecipes(CRUSHER_TYPE, List.of(oreToDustRecipe));
    }
    @Override
    public void registerRecipeCatalysts(IRecipeCatalystRegistration reg) {
        reg.addRecipeCatalyst(new ItemStack(CRUSHER_BLOCK), CRUSHER_TYPE);
    }
}
```

```blood label=Marrow
namespace my_mod

pub const MACHINE_CRUSHER: u32 = 1u32
pub const RECIPE_CRUSH_ORE: u32 = 100u32

/// Populates and freezes the CSR recipe index shared by JEI and autocrafting.
pub fn build_recipes(ore: u64, blade: u64, dust: u64) -> craft.RecipeIndex {
    let idx: craft.RecipeIndex = craft.RecipeIndex.new()

    // Non-consumed catalyst alongside the ore input.
    let ins: [craft.Ingredient; 2] = [
        craft.Ingredient.item(ore, 1i64),
        craft.Ingredient.catalyst(blade, 1i64),
    ]
    let outs: [craft.Output; 1] = [
        craft.Output.guaranteed(dust, 2i64),
    ]
    let _: u32 = craft.RecipeIndex.add_recipe(
        mut idx,
        RECIPE_CRUSH_ORE,
        craft.RecipeKind.Processing,
        MACHINE_CRUSHER,
        100u32,
        400i64,
        0i16,
        ins,
        outs,
        "Crushed Ore Dust",
    )
    idx.build()
    idx
}
```
:::

## 3. GUI exclusion areas {#jei-exclusions}

Call `marrow.Ui.r#region(id, r, true)` for any screen or side tab you want JEI to avoid (`r#region` uses a raw identifier because `region` is a keyword in Blood). `kit_vanilla.container_panel` calls `ui.register_exclusion` for you automatically.

:::compare
```java label=JEI
reg.addGuiContainerHandler(CrusherScreen.class, new IGuiContainerHandler<>() {
    @Override
    public List<Rect2i> getGuiExtraAreas(CrusherScreen screen) {
        return List.of(new Rect2i(screen.left + 176, screen.top + 8, 28, 84));
    }
});
```

```blood label=Marrow
namespace my_mod

/// Registers a side-tab strip so JEI carves its ingredient list around it.
pub fn mark_side_tabs(left: f32, top: f32) needs { marrow.Ui } {
    let tab_strip: marrow.Rect = marrow.rect(left + 176.0f32, top + 8.0f32, 28.0f32, 84.0f32)
    marrow.Ui.r#region("crusher.side_tabs", tab_strip, true)
}
```
:::

## 4. Atomic recipe transfer and JEIP01 search/bookmarks {#jei-transfer}

Never trust client-computed slot move lists. On `[+]` click, the client sends a fixed `30 B` `net.JeiTransferC2sV2` (`net.PKT_JEI_TRANSFER_V2_C2S`) on `"marrow:recipe_transfer"` (`jei.RECIPE_TRANSFER_CHANNEL`). The server validates player reach, `screen_id`, and monotonic `screen_rev` (using `jei.plan_and_apply_recipe_transfer` for inventory and optional linked `StorageLedger` moves), leaves the grid untouched on failure, bumps `screen_rev` on `net.JeiTransferStatus.Ok` so replays return `StaleRevision`, and replies with a fixed `48 B` `net.JeiTransferResultS2c` (`net.PKT_JEI_TRANSFER_RESULT_S2C`) carrying `missing_mask` and `ghost_mask` bitfields. On shared channels (`"marrow:recipe_transfer"` and `"marrow:ghost_set"`), scan with `marrow.Net.peek` / `marrow.Net.peek_at`, verify the sender's active menu with `marrow.WorldRead.player_open_menu(meta.sender_id)`, and consume only matching frames with `marrow.Net.recv_seq(ch, meta.seq, mut buf)` so concurrent players and mods never steal each other's packets.

:::tabs
```java label="In JEI you wrote"
@Override
public IRecipeTransferError transferRecipe(
    CrusherMenu menu, Recipe r, IRecipeSlotsView slots,
    Player player, boolean maxTransfer, boolean doTransfer
) {
    // Manually scan player slots, validate counts, send custom packet.
    return null;
}
```

```blood label="In Marrow you write"
namespace my_mod

/// Validates a canonical 30-byte net.JeiTransferC2sV2 packet on "marrow:recipe_transfer"
/// and encodes the 48-byte net.JeiTransferResultS2c reply for the sender.
pub fn on_transfer_req(
    raw: [u8],
    expected_screen: u32,
    mut screen_rev: u32,
    can_reach: bool,
) -> Option<Vec<u8>> {
    let .Some(req) = jei.decode_jei_transfer_v2_packet(raw) else {
        return .None
    }
    let status: net.JeiTransferStatus = if !can_reach {
        .OutOfReach
    } else if req.screen_id != expected_screen {
        .InvalidTarget
    } else if req.screen_rev != screen_rev {
        .StaleRevision
    } else {
        screen_rev += 1u32
        .Ok
    }
    let reply: net.JeiTransferResultS2c = net.JeiTransferResultS2c {
        player_entity_id: req.player_entity_id
        screen_id: req.screen_id
        screen_rev: screen_rev
        recipe_id: req.recipe_id
        status: status
        mode: req.mode
        changed: status == .Ok
        craft_count: if status == .Ok { 1u32 } else { 0u32 }
        dirty_count: 0u32
        missing_mask: 0u64
        ghost_mask: 0u64
        missing_count: 0u8
    }
    .Some(jei.encode_jei_transfer_result_packet(reply))
}
```

```blood label="Search & JEIP01 bookmarks"
namespace my_mod

/// Parses an extended query with a linear-time Thompson NFA regex,
/// and encodes bookmarks into the authenticated JEIP01 profile bundle.
pub fn search_and_save_profile(
    cat: jei.JeiCatalog,
    colors: [str],
    mut hits: Vec<u32>,
    item_key: u64,
) -> Vec<u8> {
    // r/.../ compiles to a bounded Thompson NFA (max 256 states, zero ReDoS).
    let q: jei.ExtQuery = jei.ExtQuery.parse("@ember #ingots r/dust|ingot/")
    q.filter_catalog(cat, colors, mut hits)

    let profile: jei.JeiProfile = jei.JeiProfile.new()
    let _: bool = profile.bookmarks.add_entry(
        0u32,
        jei.BookmarkEntry.item(item_key, 1i64),
    )
    profile.encode()
}
```
:::

> [!NOTE] Adding the jei package
> `jei` lives in [MarrowMC/jei](https://github.com/MarrowMC/jei) and is not bundled in `marrow sdk install`. Place it alongside your mod folder, add `Dep { name: "jei", caps: [] }` in `package.blood`, and add `deps: ["jei"]` in `marrow.blood`.

:::tabs
```blood label=package.blood
// Place MarrowMC/jei alongside my_mod/ in the same parent folder.
deps: [
    Dep { name: "marrow", caps: [] },
    Dep { name: "jei", caps: [] },
]
```

```blood label=marrow.blood
deps: ["jei"]
```
:::

## 5. Migration steps {#jei-steps}

:::steps
1. **Drop @JeiPlugin and populate RecipeIndex**

   Add recipes with `craft.RecipeIndex.add_recipe` or `add_simple` and register items with `jei.JeiCatalog.add`. Call `build()` once on both client and server.

2. **Tag custom UI panels with r#region**

   Pass `exclude_hud: true` to `marrow.Ui.r#region` for extra side bars or popups. `kit_vanilla.container_panel` already registers itself.

3. **Handle marrow:recipe_transfer with JeiTransferC2sV2**

   Receive canonical `net.JeiTransferC2sV2` packets on `"marrow:recipe_transfer"` (`jei.RECIPE_TRANSFER_CHANNEL`), apply moves with `jei.plan_and_apply_recipe_transfer`, and send back `net.JeiTransferResultS2c` (with `missing_mask` and `ghost_mask`) instead of writing bespoke slot-shuffling packets.

4. **Persist JEIP01 profiles through save**

   Encode and decode user bookmarks, hidden subsets, and inventory saves with `jei.JeiProfile.encode` and `jei.decode_jei_profile`.
:::
