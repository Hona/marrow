---
title: Coming from Forge 1.7.10
description: Leave behind Forge 1.7.10, TileEntity HashMaps, OreDictionary, GuiContainer, and RetroFuturaGradle. Write one Blood mod targeting Minecraft 26.4.1.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

> [!IMPORTANT] Minecraft 26.4.1 only
> Marrow no longer supports Minecraft `1.7.10`, `1.21.1`, or `26.1.2`, and it does not load Forge JARs or run existing `1.7.10` modpacks. Earlier multi-version support (Java 8, JNI, and `MVMAP`) was removed from `main` and archived on [`archive/legacy-multi-version`](https://github.com/MarrowMC/marrow/tree/archive/legacy-multi-version). Use this guide to rewrite a Forge `1.7.10` mod in Blood for Minecraft `26.4.1`.

This guide translates Forge `1.7.10` concepts to Marrow on unmodified vanilla Minecraft `26.4.1` (JDK 25 FFM, SDK v3) with zero Forge, ASM, Mixin, or LWJGL3ify.

## At a glance

| In Forge 1.7.10 | In Marrow | Key difference |
|---|---|---|
| @Mod / FMLPreInitializationEvent | `marrow.blood` + `on_init` | No reflection-scanned annotations or three-phase FML init dance. |
| GameRegistry.registerBlock | `content.ContentPackBuilder.add_block` | `Mc264Adapter` registers typed `MarrowBlock`s before registry freeze; no `TileEntity` objects. |
| TileEntity.updateEntity() | Flat SoA structs + `graph.GridManager` | Contiguous arrays instead of a `HashMap` of heap-allocated ticking objects. |
| IInventory | `resource.Inventory` | No 12-method boilerplate contract; handles items, fluids, and energy. |
| OreDictionary | `craft.TagStore` (`#c:` hashes) | Same conventional tag IDs on `26.4.1`. |
| SimpleNetworkWrapper | `net.BitWriter` / `BitReader` + `marrow.Net` | No separate `IMessage` and `IMessageHandler` class pairs. |
| GuiContainer + Container | `kit_vanilla` + `marrow.Ui` | Immediate-mode 9-slice stone or dark-slate screens; no UV sheet math. |
| LWJGL 2 / RetroFuturaGradle | `marrow` CLI + `marrow-agent-core.jar` (JDK 25 FFM) | No Gradle or LWJGL 2; `26.4.1` uses SDL3 and `marrow.Input` key/action reads. |

## 1. Targeting Minecraft 26.4.1 {#one-codebase}

Instead of `@Mod` annotations and a separate `1.7.10` fork, declare `sdk:` and `mc: ["26.4.1"]` in `marrow.blood`. Because Minecraft `26.4.1` is unobfuscated, `marrow-agent-core.jar` needs no mapping table and bridges the 10-function native C ABI over JDK 25 FFM.

:::compare
```java label="Forge 1.7.10" title="Java 8"
@Mod(modid = "ember", name = "Ember", version = "0.1.0")
public class EmberMod {
    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        GameRegistry.registerBlock(new BlockKiln(), "kiln");
        GameRegistry.registerTileEntity(TileKiln.class, "ember:kiln");
    }
}
```

```blood label=Marrow title=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Machine, .Hud, .Net]
    hooks: [.Init, .ServerTick, .Hud2d]
    deps: []
}
```
:::

## 2. Blocks, numeric IDs, and .lang files {#blocks-and-ids}

On `1.7.10`, vanilla `Block` and `Item` share numeric ID slots (items occupy `256..422` and `2256..2267`), and localization uses `en_US.lang` instead of `en_us.json`. On `26.4.1`, numeric IDs are gone: blocks and items register by namespaced ID (`ember:kiln`) via `Mc264Adapter`, and saves persist `xxh64("ns:path")` instead of raw numeric IDs. Use modern `lang/en_us.json` (served from `.clot` by `MarrowPackResources`), or convert old `en_US.lang` files with `text.parse_mc_lang_17`.

:::compare
```java label="Forge 1.7.10" title="Java 8"
public class BlockKiln extends Block {
    public BlockKiln() {
        super(Material.rock);
        setBlockName("ember.kiln");
        setBlockTextureName("ember:kiln");
        setHardness(3.5F);
        setLightLevel(0.75F);
    }
}
```

```blood label=Marrow
namespace ember

/// Defines ember:kiln once for Minecraft 26.4.1.
pub fn kiln_def() -> content.BlockDef {
    content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 3.5f32
        blast_res: 8.0f32
        light_level: 12u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: content.STATE_FACING | content.STATE_LIT
        model_id: 2u32
        loot_table_id: 2u32
        map_color: 0xFF8C3B2Bu32
    }
}
```
:::

## 3. TileEntity to flat SoA arrays {#tile-entities}

Large `1.7.10` tech bases stall because thousands of `TileEntity` objects sit scattered across the JVM heap and run `updateEntity()` one pointer chase at a time. In Marrow, custom machines store state in flat Structure-of-Arrays (SoA) vectors and link via `graph.GridManager`. On Windows x64, ticking 10,000 flat-array nodes (7,500 edges) took **35.56 µs** with `0 B` allocated (**5.10x** faster), versus **181.44 µs** (`180.0 KB/tick`) for OpenJDK 25 `HashMap<Long, BlockEntity>` on the exact same topology.

:::compare
```java label="Forge 1.7.10" title="Java 8"
public class TileKiln extends TileEntity {
    public int progress = 0;
    public int energy = 0;

    @Override
    public void updateEntity() {
        if (!worldObj.isRemote && energy >= 20) {
            energy -= 20;
            progress++;
        }
    }
}
```

```blood label=Marrow
namespace ember

/// Flat SoA pool holding every loaded kiln in contiguous memory.
pub struct KilnPool {
    /// Current smelt progress in ticks per kiln slot.
    pub progress: Vec<u32>
    /// Stored energy in canonical 1 E units per kiln slot.
    pub energy: Vec<i64>
}

/// Advances every kiln with at least 20 E in one tight loop.
pub fn tick_kilns(mut pool: KilnPool) {
    let i: u64 = 0u64
    let n: u64 = pool.energy.len()
    while i < n && i < pool.progress.len() {
        if pool.energy[i] >= 20i64 {
            pool.energy[i] = pool.energy[i] - 20i64
            pool.progress[i] = pool.progress[i] + 1u32
        }
        i += 1u64
    }
}
```
:::

## 4. IInventory and OreDictionary {#inventory-and-oredict}

Swap 12-method `IInventory` boilerplate for `resource.Inventory`, and swap `OreDictionary.registerOre("ingotCopper", ...)` for `craft.TagStore` using the shared `#c:` namespace (`content.id_hash("c", "ingots/copper")`).

:::compare
```java label="Forge 1.7.10" title="Java 8"
OreDictionary.registerOre("ingotCopper", new ItemStack(ModItems.copperIngot));
ArrayList<ItemStack> ingots = OreDictionary.getOres("ingotCopper");
```

```blood label=Marrow
namespace ember

/// Registers a copper ingot under #c:ingots/copper and nests it in #c:ingots.
pub fn build_ore_tags(copper_item_id: u32) -> craft.TagStore {
    let tags: craft.TagStore = craft.TagStore.new()
    let tag_copper: u64 = content.id_hash("c", "ingots/copper")
    let tag_all: u64 = content.id_hash("c", "ingots")
    let copper = resource.key_new(resource.ResourceKind.Item, copper_item_id, 0u32)
    craft.TagStore.add_member(mut tags, tag_copper, copper.bits)
    craft.TagStore.add_subtag(mut tags, tag_all, tag_copper)
    craft.TagStore.build(mut tags)
    tags
}
```
:::

## 5. SimpleNetworkWrapper and GuiContainer {#networking-and-gui}

Skip writing four classes for every packet (`IMessage`, `IMessageHandler`, `Container`, `GuiContainer`). Pack fields with `net.BitWriter` and `marrow.Net.send_server`, and render your machine GUI with `kit_vanilla.container_panel` and `kit_vanilla.mc_slot`.

:::compare
```java label="Forge 1.7.10" title="Java 8"
SimpleNetworkWrapper net = NetworkRegistry.INSTANCE.newSimpleChannel("ember");
net.registerMessage(ToggleMsg.Handler.class, ToggleMsg.class, 0, Side.SERVER);
net.sendToServer(new ToggleMsg(3));
```

```blood label=Marrow
namespace ember

/// Sends a compact toggle command on the ember:toggle channel.
pub fn send_kiln_toggle(slot_id: u32) -> bool needs { marrow.Net } {
    let w: net.BitWriter = net.BitWriter.new()
    net.BitWriter.write_var_u32(mut w, slot_id)
    let pkt: Vec<u8> = net.BitWriter.finish(move w)
    marrow.Net.send_server(net.channel_hash("ember:toggle"), pkt.view_of())
}
```
:::

## 6. Toolchain and CLI workflow {#toolchain-and-lwjgl2}

You never call `org.lwjgl.input.Keyboard` or maintain a RetroFuturaGradle script. On `26.4.1`, `marrow-agent-core.jar` routes SDL3 input into `marrow.Input` (both keycodes like `marrow.KEY_C` and logical action reads honoring player keybinds) and shares `HostFrame` off-heap over JDK 25 FFM.

```sh title="Terminal (Minecraft 26.4.1)"
# Build and verify marrow-agent-core.jar (18 host-core suites, JDK 25)
pwsh -NoProfile -File host/src/build-core.ps1

# Resolve JDK 25 launch plan and create a deterministic 26.4.1 arena
marrow launch-plan --version 26.4.1 --game-dir ./run --json
marrow arena-init --version 26.4.1 --game-dir ./run --write-options

# Preview single -javaagent: (-Xss8m) PrismLauncher patch for 26.4.1
marrow install --prism /path/to/instance --mc 26.4.1 --dry-run
```
