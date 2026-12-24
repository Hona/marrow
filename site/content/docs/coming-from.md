---
title: Coming from another ecosystem
description: Rosetta-stone concept search and side-by-side comparison across 16 Minecraft modding loaders, libraries, and server APIs.
---

## Ecosystems

:::filter Filter ecosystems
| Coming from | Kind | Replaces | In Marrow | Minecraft |
|---|---|---|---|---|
| [NeoForge](coming-from-neoforge.md) | Loaders | DeferredRegister, IEventBus, DataComponentType, PayloadRegistrar | ContentPackBuilder, typed hooks, ComponentPatch, net | 1.21.1 · 26.1.2 |
| [Fabric](coming-from-fabric.md) | Loaders | fabric.mod.json, ModInitializer, 81,000-droplet Transfer API | marrow.blood, on_init, resource.Inventory (81,000/bucket) | 1.21.1 · 26.1.2 |
| [Forge 1.7.10](coming-from-forge-1710.md) | Loaders | TileEntity, OreDictionary, GuiContainer, SimpleNetworkWrapper | WorldPool, datapack MTAG CSR, kit_vanilla, net | 1.7.10 · 1.21.1 · 26.1.2 |
| [Mixin](coming-from-mixin.md) | Loaders | @Mixin, @Inject, @Redirect, @Accessor, refmap.json | wire (45 hooks), patch (MCPT1), mappings (MVMAP) | 1.7.10 · 1.21.1 · 26.1.2 |
| [Architectury](coming-from-architectury.md) | Loaders | common/ + fabric/ + neoforge/ split, @ExpectPlatform | Single package.blood + marrow.blood (mc: \[...\]) | 1.7.10 · 1.21.1 · 26.1.2 |
| [ModularUI2](coming-from-modularui.md) | UI & Content | ModularPanel, CRTP widgets, GuiTextures, string sync keys | layout.LayoutScope, kit_vanilla, theme, net.SyncSchema | 1.21.1 · 26.1.2 |
| [Cloth Config](coming-from-cloth-config.md) | UI & Content | @Config, ModConfigSpec, TOML/JSON5, ConfigBuilder | bcfg, content.CfgSchema, BCFS sync, kit_studio | 1.7.10 · 1.21.1 · 26.1.2 |
| [Patchouli](coming-from-patchouli.md) | UI & Content | book.json, entry JSON macros, multiblock pattern JSON | ui.draw_rich_text, layout.PagedState, MultiblockSolver | 1.21.1 · 26.1.2 |
| [KubeJS & datapacks](coming-from-kubejs-datapacks.md) | UI & Content | Rhino JS scripts, JSON recipes/loot, /reload stalls | craft.RecipeIndex, datapack, content.LootTable, marrow dev | 1.7.10 · 1.21.1 · 26.1.2 |
| [Registrate & datagen](coming-from-registrate-datagen.md) | UI & Content | Fluent Java chains, Gradle runData, generated JSON trees | ContentPackBuilder, pack.ClotBuilder, marrow fuse | 1.7.10 · 1.21.1 · 26.1.2 |
| [Sodium & Iris](coming-from-sodium-iris.md) | Rendering & Perf | Sodium, Iris, FerriteCore, Lithium, ModernFix, shaderpacks | bloodstream (30 presets), glsl, Vessel (separate repository) | 1.21.1 · 26.1.2 |
| [GeckoLib](coming-from-geckolib.md) | Rendering & Perf | GeoEntity, GeoModel, AnimationController, PoseStack | anim.AnimPlayer, BonePaletteUbo, mesh.Vertex32Builder | 1.21.1 · 26.1.2 |
| [JEI](coming-from-jei.md) | Servers & APIs | @JeiPlugin, IRecipeCategory, IGuiContainerHandler | craft.RecipeIndex, layout.ExclusionSet, JEI port (separate repository) | 1.21.1 · 26.1.2 |
| [Curios & Trinkets](coming-from-curios-trinkets.md) | Servers & APIs | Curios/Trinkets slot JSON, ICurioItem, loader-split APIs | storage.PlayerInvMirror, SlotGroupRule, combat, save | 1.7.10 · 1.21.1 · 26.1.2 |
| [Tech mod APIs](coming-from-mekanism-enderio-apis.md) | Servers & APIs | IEnergyStorage, IFluidHandler, IChemicalHandler, IHeatHandler | resource.ResourceStack (16 B), graph.GridManager, thermo | 1.7.10 · 1.21.1 · 26.1.2 |
| [Bukkit / Paper](coming-from-bukkit-paper.md) | Servers & APIs | JavaPlugin, @EventHandler, chest-GUI hacks, PDC | marrow.blood (.Server/.Both), cmd.CmdTree, save | 1.7.10 · 1.21.1 · 26.1.2 |
:::

## Concepts

Search a class, annotation or API you know to find its Marrow equivalent.

:::filter Find a concept, like DeferredRegister or @Mixin
| You know | From | In Marrow | Package |
|---|---|---|---|
| `DeferredRegister` | NeoForge | [ContentPackBuilder (MCNT)](coming-from-neoforge.md) | `content` |
| `@SubscribeEvent / IEventBus` | NeoForge | [hooks: \[...\] + on\_\* functions](coming-from-neoforge.md) | `wire` |
| `BlockEntity` | NeoForge | [world_pool.WorldPool](coming-from-neoforge.md) | `world_pool` |
| `IItemHandler` | NeoForge | [resource.Inventory + ContainerScreen](coming-from-neoforge.md) | `resource / storage` |
| `DataComponentType` | NeoForge | [component.ComponentPatch](coming-from-neoforge.md) | `component` |
| `PayloadRegistrar` | NeoForge | [net.PacketRouter + DirtyFields](coming-from-neoforge.md) | `net` |
| `ModInitializer / ClientModInitializer` | Fabric | [side: .Both / .Client + on_init](coming-from-fabric.md) | `marrow` |
| `HudRenderCallback` | Fabric | [hooks: \[.Hud2d\] + marrow.Ui](coming-from-fabric.md) | `ui` |
| `Transfer API (81,000 droplets)` | Fabric | [resource.Inventory (81,000/bucket)](coming-from-fabric.md) | `resource` |
| `ServerPlayNetworking` | Fabric | [marrow.Host.send_server / recv](coming-from-fabric.md) | `marrow` |
| `TileEntity.updateEntity()` | Forge 1.7.10 | [world_pool.WorldPool + GridManager](coming-from-forge-1710.md) | `world_pool / graph` |
| `OreDictionary` | Forge 1.7.10 | [datapack MTAG CSR](coming-from-forge-1710.md) | `datapack` |
| `SimpleNetworkWrapper` | Forge 1.7.10 | [net.ScreenSession + BitWriter](coming-from-forge-1710.md) | `net` |
| `@Mixin` | Mixin | [Typed hook (0..44) / MCPT1](coming-from-mixin.md) | `wire / patch` |
| `@Inject (cancellable)` | Mixin | [OUT_CANCEL_EVENT on veto hooks](coming-from-mixin.md) | `wire` |
| `@Accessor / @Invoker` | Mixin | [needs { ... } + caps: \[...\]](coming-from-mixin.md) | `marrow` |
| `refmap.json` | Mixin | [MVMAP v1 mapping table](coming-from-mixin.md) | `mappings` |
| `@ExpectPlatform` | Architectury | [Direct marrow.\* SDK call](coming-from-architectury.md) | `marrow` |
| `common/ + fabric/ + neoforge/` | Architectury | [Single package.blood + marrow.blood](coming-from-architectury.md) | `marrow` |
| `ServerEvents.recipes` | KubeJS & datapacks | [craft.RecipeIndex.add_recipe](coming-from-kubejs-datapacks.md) | `craft` |
| `data/<ns>/loot_table/*.json` | KubeJS & datapacks | [content.LootTable + LootEntry](coming-from-kubejs-datapacks.md) | `content` |
| `ModularPanel` | ModularUI2 | [layout.LayoutScope + kit_vanilla](coming-from-modularui.md) | `layout / kit_vanilla` |
| `IntSyncValue / SlotGroup` | ModularUI2 | [net.SyncSchema + SlotGroupRule](coming-from-modularui.md) | `net / storage` |
| `resizer() / Flow.row()` | ModularUI2 | [layout.Constraint + FlexSpec](coming-from-modularui.md) | `layout` |
| `GeoEntity` | GeckoLib | [anim.AnimPlayer + mesh.Vertex32Builder](coming-from-geckolib.md) | `anim / mesh` |
| `*.animation.json / Molang` | GeckoLib | [anim.parse_bedrock_animations + expr](coming-from-geckolib.md) | `anim / expr` |
| `@JeiPlugin / IModPlugin` | JEI | [jei.JeiCatalog + craft.RecipeIndex](coming-from-jei.md) | `jei / craft` |
| `IRecipeTransferHandler` | JEI | [net.JeiTransferC2sV2 / JeiTransferResultS2c](coming-from-jei.md) | `net / jei` |
| `IGuiContainerHandler` | JEI | [layout.ExclusionSet (64 rects)](coming-from-jei.md) | `layout` |
| `shaderpacks/*.zip` | Sodium & Iris | [glsl.CompiledPassGraph](coming-from-sodium-iris.md) | `glsl` |
| `Sodium / FerriteCore / Lithium` | Sodium & Iris | [Vessel (github.com/MarrowMC/vessel)](coming-from-sodium-iris.md) | `separate repository` |
| `@Config / ModConfigSpec` | Cloth Config | [content.CfgSchema + bcfg](coming-from-cloth-config.md) | `content / bcfg` |
| `ConfigBuilder / sync packet` | Cloth Config | [kit_studio + BCFS sync packet](coming-from-cloth-config.md) | `kit_studio / content` |
| `./gradlew runData` | Registrate & datagen | [marrow fuse + pack.ClotBuilder](coming-from-registrate-datagen.md) | `pack` |
| `ICurioItem / slot JSON` | Curios & Trinkets | [storage.PlayerInvMirror extra_slots](coming-from-curios-trinkets.md) | `storage` |
| `book.json / entry macros` | Patchouli | [ui.draw_rich_text + layout.PagedState](coming-from-patchouli.md) | `ui / layout` |
| `IEnergyStorage / IFluidHandler` | Tech mod APIs | [resource.ResourceStack (16 B)](coming-from-mekanism-enderio-apis.md) | `resource` |
| `DynamicNetwork / ConduitBundle` | Tech mod APIs | [graph.GridManager + CsrGraph](coming-from-mekanism-enderio-apis.md) | `graph` |
| `JavaPlugin` | Bukkit / Paper | [marrow.blood (side: .Server)](coming-from-bukkit-paper.md) | `marrow` |
| `CommandExecutor / PDC` | Bukkit / Paper | [cmd.CmdTree + save.WorldSaveEnvelope](coming-from-bukkit-paper.md) | `cmd / save` |
:::
