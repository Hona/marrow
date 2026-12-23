/** Category tabs shown on the Coming from hub matrix. */
export type ComingFromCategory =
  | "Loaders"
  | "UI & Content"
  | "Rendering & Perf"
  | "Servers & APIs";

/** Filter tab value including the unfiltered All view. */
export type ComingFromTab = "All" | ComingFromCategory;

/** Single ecosystem row in the 16-guide migration comparison matrix. */
export interface ComingFromEcosystem {
  slug: string;
  name: string;
  category: ComingFromCategory;
  tagline: string;
  replaces: string;
  marrowEquivalent: string;
  mcEras: string;
  readMinutes: number;
  status: string;
}

/** Single concept-to-concept lookup entry in the Rosetta search index. */
export interface RosettaConcept {
  from: string;
  ecosystem: string;
  to: string;
  pkg: string;
  slug: string;
}

/** Ordered flat inline tabs for the Coming from comparison matrix. */
export const COMING_FROM_CATEGORIES: readonly ComingFromTab[] = [
  "All",
  "Loaders",
  "UI & Content",
  "Rendering & Perf",
  "Servers & APIs",
];

/** Quick-pick concept queries shown under the empty Rosetta input. */
export const ROSETTA_EXAMPLES: readonly string[] = [
  "DeferredRegister",
  "@Mixin",
  "BlockEntity",
  "OreDictionary",
  "ModularPanel",
  "shaderpacks/*.zip",
  "JavaPlugin",
];

/** All 16 migration guides mapped to their canonical Marrow equivalents. */
export const COMING_FROM_ECOSYSTEMS: readonly ComingFromEcosystem[] = [
  {
    slug: "coming-from-neoforge",
    name: "NeoForge",
    category: "Loaders",
    tagline: "Modern 1.21+ loader",
    replaces: "DeferredRegister, IEventBus, DataComponentType, PayloadRegistrar",
    marrowEquivalent: "ContentPackBuilder, typed hooks, ComponentPatch, net",
    mcEras: "1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "SDK live",
  },
  {
    slug: "coming-from-fabric",
    name: "Fabric",
    category: "Loaders",
    tagline: "Lightweight 1.21+ loader",
    replaces: "fabric.mod.json, ModInitializer, 81,000-droplet Transfer API",
    marrowEquivalent: "marrow.blood, on_init, resource.Inventory (81,000/bucket)",
    mcEras: "1.21.1 · 26.1.2",
    readMinutes: 5,
    status: "SDK live",
  },
  {
    slug: "coming-from-forge-1710",
    name: "Forge 1.7.10",
    category: "Loaders",
    tagline: "Legacy Java 8 loader",
    replaces: "TileEntity, OreDictionary, GuiContainer, SimpleNetworkWrapper",
    marrowEquivalent: "WorldPool, datapack MTAG CSR, kit_vanilla, net",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "10/10 captures live",
  },
  {
    slug: "coming-from-mixin",
    name: "Mixin",
    category: "Loaders",
    tagline: "Bytecode injection",
    replaces: "@Mixin, @Inject, @Redirect, @Accessor, refmap.json",
    marrowEquivalent: "wire (45 hooks), patch (MCPT1), mappings (MVMAP)",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 5,
    status: "MCPT1 + hooks",
  },
  {
    slug: "coming-from-architectury",
    name: "Architectury",
    category: "Loaders",
    tagline: "Multi-loader Gradle",
    replaces: "common/ + fabric/ + neoforge/ split, @ExpectPlatform",
    marrowEquivalent: "Single package.blood + marrow.blood (mc: [...])",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 4,
    status: "SDK live",
  },
  {
    slug: "coming-from-modularui",
    name: "ModularUI2",
    category: "UI & Content",
    tagline: "Machine screens & UI",
    replaces: "ModularPanel, CRTP widgets, GuiTextures, string sync keys",
    marrowEquivalent: "layout.LayoutScope, kit_vanilla, theme, net.SyncSchema",
    mcEras: "1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "SDK live",
  },
  {
    slug: "coming-from-cloth-config",
    name: "Cloth Config",
    category: "UI & Content",
    tagline: "Typed mod settings",
    replaces: "@Config, ModConfigSpec, TOML/JSON5, ConfigBuilder",
    marrowEquivalent: "bcfg, content.CfgSchema, BCFS sync, kit_studio",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 5,
    status: "Core live",
  },
  {
    slug: "coming-from-patchouli",
    name: "Patchouli",
    category: "UI & Content",
    tagline: "In-game guidebooks",
    replaces: "book.json, entry JSON macros, multiblock pattern JSON",
    marrowEquivalent: "ui.draw_rich_text, layout.PagedState, MultiblockSolver",
    mcEras: "1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "Core live",
  },
  {
    slug: "coming-from-kubejs-datapacks",
    name: "KubeJS & datapacks",
    category: "UI & Content",
    tagline: "Scripts, recipes & tags",
    replaces: "Rhino JS scripts, JSON recipes/loot, /reload stalls",
    marrowEquivalent: "craft.RecipeIndex, datapack, content.LootTable, marrow dev",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 5,
    status: "SDK live",
  },
  {
    slug: "coming-from-registrate-datagen",
    name: "Registrate & datagen",
    category: "UI & Content",
    tagline: "Fluent asset generation",
    replaces: "Fluent Java chains, Gradle runData, generated JSON trees",
    marrowEquivalent: "ContentPackBuilder, pack.ClotBuilder, marrow fuse",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 5,
    status: "Core live",
  },
  {
    slug: "coming-from-sodium-iris",
    name: "Sodium & Iris",
    category: "Rendering & Perf",
    tagline: "Performance & shaders",
    replaces: "Sodium, Iris, FerriteCore, Lithium, ModernFix, shaderpacks",
    marrowEquivalent: "bloodstream (30 presets), glsl, Vessel (separate repository)",
    mcEras: "1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "Presets + BSL comp.",
  },
  {
    slug: "coming-from-geckolib",
    name: "GeckoLib",
    category: "Rendering & Perf",
    tagline: "Skeletal animation",
    replaces: "GeoEntity, GeoModel, AnimationController, PoseStack",
    marrowEquivalent: "anim.AnimPlayer, BonePaletteUbo, mesh.Vertex32Builder",
    mcEras: "1.21.1 · 26.1.2",
    readMinutes: 5,
    status: "Core live",
  },
  {
    slug: "coming-from-jei",
    name: "JEI",
    category: "Servers & APIs",
    tagline: "Recipe & item viewer",
    replaces: "@JeiPlugin, IRecipeCategory, IGuiContainerHandler",
    marrowEquivalent: "craft.RecipeIndex, layout.ExclusionSet, JEI port (separate repository)",
    mcEras: "1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "In active build",
  },
  {
    slug: "coming-from-curios-trinkets",
    name: "Curios & Trinkets",
    category: "Servers & APIs",
    tagline: "Accessory slot APIs",
    replaces: "Curios/Trinkets slot JSON, ICurioItem, loader-split APIs",
    marrowEquivalent: "storage.PlayerInvMirror, SlotGroupRule, combat, save",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "Core live",
  },
  {
    slug: "coming-from-mekanism-enderio-apis",
    name: "Tech mod APIs",
    category: "Servers & APIs",
    tagline: "Energy, fluid & gas",
    replaces: "IEnergyStorage, IFluidHandler, IChemicalHandler, IHeatHandler",
    marrowEquivalent: "resource.ResourceStack (16 B), graph.GridManager, thermo",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "Core live",
  },
  {
    slug: "coming-from-bukkit-paper",
    name: "Bukkit / Paper",
    category: "Servers & APIs",
    tagline: "Server plugins",
    replaces: "JavaPlugin, @EventHandler, chest-GUI hacks, PDC",
    marrowEquivalent: "marrow.blood (.Server/.Both), cmd.CmdTree, save",
    mcEras: "1.7.10 · 1.21.1 · 26.1.2",
    readMinutes: 6,
    status: "Core live",
  },
];

/** High-frequency API and concept translations across all 16 ecosystems. */
export const ROSETTA_CONCEPTS: readonly RosettaConcept[] = [
  // NeoForge
  {
    from: "DeferredRegister",
    ecosystem: "NeoForge",
    to: "ContentPackBuilder (MCNT)",
    pkg: "content",
    slug: "coming-from-neoforge",
  },
  {
    from: "@SubscribeEvent / IEventBus",
    ecosystem: "NeoForge",
    to: "hooks: [...] + on_* functions",
    pkg: "wire",
    slug: "coming-from-neoforge",
  },
  {
    from: "BlockEntity",
    ecosystem: "NeoForge",
    to: "world_pool.WorldPool",
    pkg: "world_pool",
    slug: "coming-from-neoforge",
  },
  {
    from: "IItemHandler",
    ecosystem: "NeoForge",
    to: "resource.Inventory + ContainerScreen",
    pkg: "resource / storage",
    slug: "coming-from-neoforge",
  },
  {
    from: "DataComponentType",
    ecosystem: "NeoForge",
    to: "component.ComponentPatch",
    pkg: "component",
    slug: "coming-from-neoforge",
  },
  {
    from: "PayloadRegistrar",
    ecosystem: "NeoForge",
    to: "net.PacketRouter + DirtyFields",
    pkg: "net",
    slug: "coming-from-neoforge",
  },
  // Fabric
  {
    from: "ModInitializer / ClientModInitializer",
    ecosystem: "Fabric",
    to: "side: .Both / .Client + on_init",
    pkg: "marrow",
    slug: "coming-from-fabric",
  },
  {
    from: "HudRenderCallback",
    ecosystem: "Fabric",
    to: "hooks: [.Hud2d] + marrow.Ui",
    pkg: "ui",
    slug: "coming-from-fabric",
  },
  {
    from: "Transfer API (81,000 droplets)",
    ecosystem: "Fabric",
    to: "resource.Inventory (81,000/bucket)",
    pkg: "resource",
    slug: "coming-from-fabric",
  },
  {
    from: "ServerPlayNetworking",
    ecosystem: "Fabric",
    to: "marrow.Host.send_server / recv",
    pkg: "marrow",
    slug: "coming-from-fabric",
  },
  // Forge 1.7.10
  {
    from: "TileEntity.updateEntity()",
    ecosystem: "Forge 1.7.10",
    to: "world_pool.WorldPool + GridManager",
    pkg: "world_pool / graph",
    slug: "coming-from-forge-1710",
  },
  {
    from: "OreDictionary",
    ecosystem: "Forge 1.7.10",
    to: "datapack MTAG CSR",
    pkg: "datapack",
    slug: "coming-from-forge-1710",
  },
  {
    from: "SimpleNetworkWrapper",
    ecosystem: "Forge 1.7.10",
    to: "net.ScreenSession + BitWriter",
    pkg: "net",
    slug: "coming-from-forge-1710",
  },
  // Mixin
  {
    from: "@Mixin",
    ecosystem: "Mixin",
    to: "Typed hook (0..44) / MCPT1",
    pkg: "wire / patch",
    slug: "coming-from-mixin",
  },
  {
    from: "@Inject (cancellable)",
    ecosystem: "Mixin",
    to: "OUT_CANCEL_EVENT on veto hooks",
    pkg: "wire",
    slug: "coming-from-mixin",
  },
  {
    from: "@Accessor / @Invoker",
    ecosystem: "Mixin",
    to: "needs { ... } + caps: [...]",
    pkg: "marrow",
    slug: "coming-from-mixin",
  },
  {
    from: "refmap.json",
    ecosystem: "Mixin",
    to: "MVMAP v1 mapping table",
    pkg: "mappings",
    slug: "coming-from-mixin",
  },
  // Architectury
  {
    from: "@ExpectPlatform",
    ecosystem: "Architectury",
    to: "Direct marrow.* SDK call",
    pkg: "marrow",
    slug: "coming-from-architectury",
  },
  {
    from: "common/ + fabric/ + neoforge/",
    ecosystem: "Architectury",
    to: "Single package.blood + marrow.blood",
    pkg: "marrow",
    slug: "coming-from-architectury",
  },
  // KubeJS & datapacks
  {
    from: "ServerEvents.recipes",
    ecosystem: "KubeJS & datapacks",
    to: "craft.RecipeIndex.add_recipe",
    pkg: "craft",
    slug: "coming-from-kubejs-datapacks",
  },
  {
    from: "data/<ns>/loot_table/*.json",
    ecosystem: "KubeJS & datapacks",
    to: "content.LootTable + LootEntry",
    pkg: "content",
    slug: "coming-from-kubejs-datapacks",
  },
  // ModularUI2
  {
    from: "ModularPanel",
    ecosystem: "ModularUI2",
    to: "layout.LayoutScope + kit_vanilla",
    pkg: "layout / kit_vanilla",
    slug: "coming-from-modularui",
  },
  {
    from: "IntSyncValue / SlotGroup",
    ecosystem: "ModularUI2",
    to: "net.SyncSchema + SlotGroupRule",
    pkg: "net / storage",
    slug: "coming-from-modularui",
  },
  {
    from: "resizer() / Flow.row()",
    ecosystem: "ModularUI2",
    to: "layout.Constraint + FlexSpec",
    pkg: "layout",
    slug: "coming-from-modularui",
  },
  // GeckoLib
  {
    from: "GeoEntity",
    ecosystem: "GeckoLib",
    to: "anim.AnimPlayer + mesh.Vertex32Builder",
    pkg: "anim / mesh",
    slug: "coming-from-geckolib",
  },
  {
    from: "*.animation.json / Molang",
    ecosystem: "GeckoLib",
    to: "anim.parse_bedrock_animations + expr",
    pkg: "anim / expr",
    slug: "coming-from-geckolib",
  },
  // JEI
  {
    from: "@JeiPlugin / IModPlugin",
    ecosystem: "JEI",
    to: "jei.JeiCatalog + craft.RecipeIndex",
    pkg: "jei / craft",
    slug: "coming-from-jei",
  },
  {
    from: "IRecipeTransferHandler",
    ecosystem: "JEI",
    to: "net.JeiTransferC2sV2 / JeiTransferResultS2c",
    pkg: "net / jei",
    slug: "coming-from-jei",
  },
  {
    from: "IGuiContainerHandler",
    ecosystem: "JEI",
    to: "layout.ExclusionSet (64 rects)",
    pkg: "layout",
    slug: "coming-from-jei",
  },
  // Sodium & Iris
  {
    from: "shaderpacks/*.zip",
    ecosystem: "Sodium & Iris",
    to: "glsl.CompiledPassGraph",
    pkg: "glsl",
    slug: "coming-from-sodium-iris",
  },
  {
    from: "Sodium / FerriteCore / Lithium",
    ecosystem: "Sodium & Iris",
    to: "Vessel (github.com/MarrowMC/vessel)",
    pkg: "separate repository",
    slug: "coming-from-sodium-iris",
  },
  // Cloth Config
  {
    from: "@Config / ModConfigSpec",
    ecosystem: "Cloth Config",
    to: "content.CfgSchema + bcfg",
    pkg: "content / bcfg",
    slug: "coming-from-cloth-config",
  },
  {
    from: "ConfigBuilder / sync packet",
    ecosystem: "Cloth Config",
    to: "kit_studio + BCFS sync packet",
    pkg: "kit_studio / content",
    slug: "coming-from-cloth-config",
  },
  // Registrate & datagen
  {
    from: "./gradlew runData",
    ecosystem: "Registrate & datagen",
    to: "marrow fuse + pack.ClotBuilder",
    pkg: "pack",
    slug: "coming-from-registrate-datagen",
  },
  // Curios & Trinkets
  {
    from: "ICurioItem / slot JSON",
    ecosystem: "Curios & Trinkets",
    to: "storage.PlayerInvMirror extra_slots",
    pkg: "storage",
    slug: "coming-from-curios-trinkets",
  },
  // Patchouli
  {
    from: "book.json / entry macros",
    ecosystem: "Patchouli",
    to: "ui.draw_rich_text + layout.PagedState",
    pkg: "ui / layout",
    slug: "coming-from-patchouli",
  },
  // Tech mod APIs
  {
    from: "IEnergyStorage / IFluidHandler",
    ecosystem: "Tech mod APIs",
    to: "resource.ResourceStack (16 B)",
    pkg: "resource",
    slug: "coming-from-mekanism-enderio-apis",
  },
  {
    from: "DynamicNetwork / ConduitBundle",
    ecosystem: "Tech mod APIs",
    to: "graph.GridManager + CsrGraph",
    pkg: "graph",
    slug: "coming-from-mekanism-enderio-apis",
  },
  // Bukkit / Paper
  {
    from: "JavaPlugin",
    ecosystem: "Bukkit / Paper",
    to: "marrow.blood (side: .Server)",
    pkg: "marrow",
    slug: "coming-from-bukkit-paper",
  },
  {
    from: "CommandExecutor / PDC",
    ecosystem: "Bukkit / Paper",
    to: "cmd.CmdTree + save.WorldSaveEnvelope",
    pkg: "cmd / save",
    slug: "coming-from-bukkit-paper",
  },
];
