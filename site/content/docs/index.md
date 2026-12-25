---
title: Marrow docs
description: Build Minecraft mods in Blood. Start with the quickstart, follow a tutorial, or map what you know from another loader.
---

## Start

:::cards
- [Quickstart](quickstart.md)
  Install the Marrow CLI onto PATH, verify your setup, attach to vanilla Minecraft, and scaffold a tested mod in a minute.
- [Live reload on save](hot-reload.md)
  Edit code, press save, and reload mod logic live via marrow dev without closing Minecraft.
:::

## Tutorials

:::cards
- ![](/media/docs/first-mod-coords-hud.webp) [Your first mod](first-mod.md)
  Scaffold an SDK v3 HUD mod with marrow new, test it in memory with SimHost and @budget, fuse and compile it into pack.clot, and inspect every section.
- ![](/media/docs/first-block-compare-after.webp) [Your first block](first-block.md)
  Add a glowing Ember Pedestal with its texture, model, blockstate, and localization, fuse it into pack.clot, and compare day vs. night glow headlessly.
- ![](/media/docs/first-weapon-crimson-poster.webp) [Your first weapon](first-weapon.md)
  Build the Ember Blade with custom damage and a crimson slash burst, record a headless combat clip against a zombie, swap one hex color to ice blue, and compare both frame-identical videos side by side.
- ![](/media/docs/first-entity-compare-after-poster.webp) [Your first entity](first-entity.md)
  Build the Cinder Wisp, a floating companion using EntityDef, EntityWorld, GoalRunner, AStar3D, and a bobbing anim rig, then record it following you.
- ![](/media/docs/first-machine-compare-after-poster.webp) [Your first machine](first-machine.md)
  Build the Ember Forge using marrow/resource, marrow/craft, and marrow/graph, with no hardcoded machine enums.
- ![](/media/docs/first-ui-compare-after.webp) [Your first custom UI](first-ui.md)
  Compose a pixel-native Minecraft screen with marrow/layout, marrow/theme, and marrow/text, inspect its UI tree headlessly, and compare Light vs. Dark themes.
- ![](/media/docs/first-command-compare-after.webp) [Your first command](first-command.md)
  Build /ember give @p blade and /ember color #38BDF8 with marrow/cmd: typed arguments, permissions, tab completion, and headless tests.
- ![](/media/bs-v2-solstice.webp) [First shaderpack (glsl)](first-shaderpack-glsl.md)
  Compile an OptiFine or Iris style shaderpack archive into a verified CompiledPassGraph with packages/core/glsl, and understand how it differs from Bloodstream's 30 built-in UBO grading presets.
:::

## Coming from

:::cards
- [Overview & hub](coming-from.md)
  Rosetta-stone concept search and side-by-side comparison across 16 Minecraft modding loaders, libraries, and server APIs.
- [Coming from NeoForge](coming-from-neoforge.md)
  Map NeoForge DeferredRegister, event buses, capabilities, data components, payloads, screens, and Gradle reloads directly to their Marrow equivalents in Blood.
- [Coming from Fabric](coming-from-fabric.md)
  Translate Fabric entrypoints, fabric.mod.json, Registry.register, HUD and tick callbacks, 81,000-droplet Transfer API math, and networking into Marrow's 17-service capability-split SDK v3.
- [Coming from Forge 1.7.10](coming-from-forge-1710.md)
  Leave behind Forge 1.7.10, TileEntity HashMaps, OreDictionary, GuiContainer, and RetroFuturaGradle.
- [Coming from Mixin](coming-from-mixin.md)
  Replace fragile @Inject, @Redirect, @ModifyVariable, and @Accessor patches with 55 typed engine hooks, explicit capabilities, proxy classes, and per-mod trap isolation.
- [Coming from Architectury](coming-from-architectury.md)
  Collapse common/, fabric/, and neoforge/ 3-subproject Gradle splits and @ExpectPlatform stubs into one Blood package targeting Minecraft 26.4.1.
- [Coming from KubeJS & datapacks](coming-from-kubejs-datapacks.md)
  Move from KubeJS scripts, JSON datapacks, and slow /reload stalls to typed Blood recipes, tags, loot tables, fast native reload via marrow dev, and in-memory marrow test checks.
- [Coming from ModularUI2](coming-from-modularui.md)
  Map ModularUI2 panels, constraints, flows, drawables, synced values, themes, and debug mode to Marrow's flat Blood UI stack: one instanced draw call, zero CRTP generics, and an automatic semantic UI tree.
- [Coming from GeckoLib](coming-from-geckolib.md)
  Replace GeoEntity, GeoModel, AnimationController, and per-bone matrix stacks with Marrow's anim package (256 x 48 B BonePaletteUbo) and single-pass instanced gpu.MeshRenderer.
- [Coming from JEI](coming-from-jei.md)
  Map IModPlugin, recipe categories, catalysts, transfer handlers, and GUI exclusion areas to Marrow's craft.RecipeIndex, layout.ExclusionSet, atomic server-authoritative transfer, and JEIP01 bookmarks.
- [Coming from Sodium & Iris](coming-from-sodium-iris.md)
  Where the Sodium, ImmediatelyFast, FerriteCore, ModernFix, Lithium, and Iris stack maps to: Vessel for performance (its own repository, not bundled with Marrow) and Bloodstream for shaders (30 built-in native grading presets plus a clean-room OptiFine/Iris .zip GLSL compiler in active build).
- [Coming from Cloth Config](coming-from-cloth-config.md)
  Replace AutoConfig, ModConfigSpec, and ConfigBuilder with Marrow's UTF-8 BOM-safe bcfg parser, typed content.CfgSchema, BCFS server sync packets, POST /config live updates, and native UI kits.
- [Coming from Registrate & datagen](coming-from-registrate-datagen.md)
  Replace Registrate fluent chains and slow Gradle runData runs with content.ContentPackBuilder (MCNT + MSHP), pack.ClotBuilder, marrow import-assets, and sub-millisecond marrow fuse.
- [Coming from Curios & Trinkets](coming-from-curios-trinkets.md)
  Replace Curios, Trinkets, and datapack slot JSON with storage.PlayerInvMirror extra slot groups, SlotGroupRule routing, content.ItemDef, combat modifiers, and save.WorldSaveEnvelope on Minecraft 26.4.1.
- [Coming from Patchouli](coming-from-patchouli.md)
  Move from Patchouli book.json, entry JSON, and formatting macros to ui.draw_rich_text, layout.PagedState, layout.ScrollState, kit_vanilla.mc_tooltip, marrow.WorldRead multiblock checks, MLOC localization, and fast native reload via marrow dev.
- [Coming from tech mod APIs](coming-from-mekanism-enderio-apis.md)
  Replace incompatible IEnergyStorage, MekanismEnergy, IFluidHandler, IChemicalHandler, IHeatHandler, and IItemHandler wrappers with Marrow's single 16-byte ResourceStack, graph CSR networks, thermo integer heat, and StorageLedger.reserve_all.
- [Coming from Bukkit, Paper & Spigot](coming-from-bukkit-paper.md)
  Map JavaPlugin, Listener, CommandExecutor, BukkitScheduler, InventoryHolder chest menus, and PersistentDataContainer to marrow.blood, typed hooks, cmd.CmdTree, storage.PlayerInvMirror, and save.WorldSaveEnvelope, plus real custom content without CustomModelData hacks.
:::

## Content

:::cards
- [Tools & armor](first-tool-armor.md)
  Add the Ember Pickaxe and an energy-shielded Ember Chestplate with marrow/combat, inspect attribute stacks and powered durability, test mining and shield math headlessly, tweak the shield ratio, and compare.
- [Fluids & gas](first-fluid-gas.md)
  Add Molten Ember fluid and Ash Steam chemical gas using 81,000 units per Bucket, store both in a tank with zero rounding drift, fill and drain headlessly, tweak the tint color, and compare.
- [Enchants & effects](first-enchant-effect.md)
  Add the Scorching enchantment and ticking Ashen Burn status effect with marrow/combat, attack a zombie at seed 0x6D6172726F77, record a fixed-step video, bump the amplifier on save, and compare side by side.
- [Recipes & loot](first-recipe-loot.md)
  Add crafting, smelting, and #c:ingots tag recipes with marrow/craft plus a weighted LootTable with Fortune and Silk Touch, test 1,000 deterministic rolls, inspect in JEI with R and U, add a bonus drop on save, and compare.
- [Components & NBT](data-components-and-nbt.md)
  Preserve item durability, enchantments, lore, and custom NBT losslessly on Minecraft 26.4.1 using MCP1 component patches, MCD1 intern deltas, Java Modified UTF-8 in nbt, and meta_id checks in storage.
:::

## World

:::cards
- ![](/media/docs/first-worldgen-compare-after.webp) [Biomes & ores](first-worldgen.md)
  Generate an Emberite ore vein and biome height curve using Xoroshiro128pp, PerlinNoise, and DensityGraph, verify BLAKE3 determinism, and snapshot a cross-section.
- ![](/media/docs/first-structure-compare-after.webp) [Structures](first-structure.md)
  Load a ruined Ember Shrine from .schem or .nbt with marrow/schematic and marrow/worldgen, fit terrain, add a loot chest, rotate 90 degrees, and compare aerial shots at seed 0x6D6172726F77.
- ![](/media/docs/first-dimension-compare-after-poster.webp) [Dimensions & portals](first-dimension.md)
  Define the Cinder Wastes floating-isles dimension with custom sky and fog colors, match and link a portal with marrow/portal, record the transition, and compare fog tints.
- ![](/media/docs/first-animation-compare-after-poster.webp) [Animations](first-animation.md)
  Build a spinning rune ring and bobbing wing rig with marrow/anim Bedrock JSON and a marrow/expr Molang expression, record a fixed-step loop, double the speed, and compare.
- ![](/media/docs/first-effects-compare-after-poster.webp) [Particles & sound](first-effects.md)
  Emit a glowing marrow/particle burst and synthesize a metallic clang and seamless looping ambient hum with marrow/audio using zero external audio files, then tweak color and pitch.
:::

## Systems

:::cards
- [Multiblocks](first-multiblock.md)
  Turn hollow framed Ember Bricks into a 3x3x3 to 18x18x18 Ember Kiln with MultiblockSolver, report exact (x, y, z) errors, and compare broken vs. formed frames headlessly.
- [Redstone](first-redstone.md)
  Emit and read cycle-safe 16-channel signals with graph.RedstoneNet, prove a closed loop terminates with zero allocations, toggle a lever headlessly, and compare frames.
- [Keybinds & config](first-keybind-config.md)
  Register a conflict-checked hotkey with marrow/input and a typed .Client/.Server config schema with marrow/content and marrow/bcfg.
- [Advancements & quests](first-advancement.md)
  Unlock First Spark when a player crafts an Ember Blade using marrow/progress, drain the toast queue, claim rewards once, and capture the toast screenshot headlessly.
- [Saved world data](first-save-data.md)
  Persist per-world and per-player binary data with marrow/save: MTLV v1 tagged envelopes, BLAKE3 BlobFrame snapshots, torn-write WalLog replay, SchemaPlan migrations, and zero NBT chunk limits.
- [Multiplayer sync](first-multiplayer-sync.md)
  Sync a kiln counter and container clicks between server and client with BitWriter/BitReader, ChunkTracker, and ScreenTable anti-dupe checks, and reject spoofed out-of-range clicks.
- [Server pack sync](server-sync.md)
  Join modded servers without manual installs using registry-attested and data-only .clot sync, consent prompts, client-only mod retention, and live config overlays.
- [Factory X-Ray & timeline](xray-and-timeline.md)
  Inspect live PortBus flows through walls with F8, preview or simulate offline factory ticks, and rewind snapshots with /marrow timeline.
- [Multi-tier packages](multi-tier-packages.md)
  How Marrow's 68-package strict DAG (270 edges, Tier 0 prim through Tier 7 runtime), marrow check --strict-wiring, manifest v2 capability-scoped provide, and the MVT1 abi_vtable boundary keep builds acyclic and sandboxed.
:::

## Test & ship

:::cards
- [Resources & units](resources-and-units.md)
  Store items, fluids, chemicals, energy, and heat in one 16-byte stack using exact i64 base units and zero lossy conversions.
- [Scripting, video & MCP](agents.md)
  Drive a real Minecraft client headlessly with deterministic seeds, record frame-locked .mp4 or .mvid clips, diff PNGs, and connect MCP agents.
- [Conservation fuzzing](fuzzing.md)
  Catch item dupes, voids, stack-cap overflows, and lost metadata in compiled .clot mods with marrow fuzz, ddmin shrinking, cold-worker replay, and marrow prop.
- [Bundling & kits](sharing-and-kits.md)
  Author mods, reusable libraries, UI kits, and modpacks with SemVer ranges, a non-transitive capability firewall, and the source-only .marrow verification format.
- [Architecture](architecture.md)
  How Marrow keeps startup and frame overhead tiny using a thin JDK 25 FFM host agent, the 614-opcode SDK v3, 16-slot .clot images, a 4,096-byte HostFrame with 5 SPSC rings, and flat zero-allocation arrays.
:::
