import type { StatusTone } from "../components/StatusTag";
import type { CodeLang } from "../lib/highlight";

export interface CompareLook {
  id: string;
  name: string;
  short: string;
  src: string;
}

export const VANILLA_LOOK: CompareLook = {
  id: "vanilla",
  name: "Vanilla",
  short: "Vanilla",
  src: "/media/bs-v2-van-s1-day.webp",
};

// Featured Bloodstream v2 Signature Shaders captured from the same Minecraft 26.4.1 Vulkan camera (S1_water, time=1200).
export const COMPARE_LOOKS: CompareLook[] = [
  { id: "solstice", name: "Solstice", short: "Solstice", src: "/media/bs-v2-solstice.webp" },
  { id: "aetherblock", name: "Aetherblock", short: "Aetherblock", src: "/media/bs-v2-aetherblock.webp" },
  { id: "sumi-e", name: "Sumi-e", short: "Sumi-e", src: "/media/bs-v2-sumi-e.webp" },
  { id: "ashen-hollow", name: "Ashen Hollow", short: "Ashen Hollow", src: "/media/bs-v2-ashen-hollow.webp" },
  { id: "prism", name: "Prism", short: "Prism", src: "/media/bs-v2-prism.webp" },
];

export const LOOK_BY_ID = Object.fromEntries(
  COMPARE_LOOKS.map((l) => [l.id, l])
) as Record<string, CompareLook>;

export interface ZipComparePack {
  id: string;
  name: string;
  short: string;
  irisSrc: string;
  marrowSrc: string;
  passes: string;
  parity: string;
}

// Live Minecraft 26.4.1 Vulkan .zip shaderpack captures on the same S1_water camera:
// Iris 1.12.5 + Sodium 0.9.4 (left) vs Marrow + Vessel + Bloodstream BSZP v1 (right).
export const ZIP_COMPARE_PACKS: readonly ZipComparePack[] = [
  {
    id: "compr",
    name: "Complementary Reimagined r5.10.1",
    short: "Comp. Reimagined",
    irisSrc: "/media/bs-264-compr-iris.webp",
    marrowSrc: "/media/bs-264-compr-marrow.webp",
    passes: "28/29 (4-MRT)",
    parity: "MAE 0.0111, PSNR 33.1 dB",
  },
  {
    id: "compu",
    name: "Complementary Unbound r5.10.1",
    short: "Comp. Unbound",
    irisSrc: "/media/bs-264-compu-iris.webp",
    marrowSrc: "/media/bs-264-compu-marrow.webp",
    passes: "28/29 (4-MRT)",
    parity: "MAE 0.0405",
  },
  {
    id: "bsl",
    name: "BSL v10.1.10",
    short: "BSL 10.1.10",
    irisSrc: "/media/bs-264-bsl-iris.webp",
    marrowSrc: "/media/bs-264-bsl-marrow.webp",
    passes: "28/28",
    parity: "SSIM 0.923, MAE 0.0408",
  },
  {
    id: "makeup",
    name: "MakeUp-UltraFast 9.6b",
    short: "MakeUp 9.6b",
    irisSrc: "/media/bs-264-makeup-iris.webp",
    marrowSrc: "/media/bs-264-makeup-marrow.webp",
    passes: "25/25",
    parity: "MAE 0.0344, PSNR 25.0 dB",
  },
];

// Counts verified against cli/main.blood (registered_cli_subcommands), cli/cmd_new_check.blood (package_tier),
// packages/core/wire/lib.blood (HOOK_ACTIVE_COUNT), packages/sdk (17-service SDK v3 opcodes),
// host/src/build-core.ps1 (host-core suites), CrossLangWireTest.java (wire checks),
// packages/core/pack/lib.blood (MAX_SECTIONS), and packages/game/datapack/c_tags.blood (C_TAG_COUNT).
export const SITE_COUNTS = {
  cliCommands: 50,
  workspacePackages: 67,
  workspaceEdges: 258,
  hooks: 56,
  sdkV2Opcodes: 748,
  hostCoreSuites: 21,
  crossLangWireChecks: 952,
  clotSections: 16,
  signatureShaders: 14,
  gradingPresets: 30,
  builtinShaders: 44,
  modPorts: 5,
  conventionalTags: 320,
} as const;

export interface ComingFromLink {
  label: string;
  slug: string;
}

export const COMING_FROM_LINKS: readonly ComingFromLink[] = [
  { label: "NeoForge", slug: "coming-from-neoforge" },
  { label: "Fabric", slug: "coming-from-fabric" },
  { label: "Forge 1.7.10", slug: "coming-from-forge-1710" },
  { label: "Mixin", slug: "coming-from-mixin" },
  { label: "Sodium & Iris", slug: "coming-from-sodium-iris" },
  { label: "ModularUI2", slug: "coming-from-modularui" },
  { label: "GeckoLib", slug: "coming-from-geckolib" },
];

export type OsId = "win" | "mac" | "linux";


// Metadata consumed by /playground
export interface CapDef {
  id: string;
  bit: number;
  group: "engine" | "host";
  service: string;
  desc: string;
}

export const CAP_DEFS: CapDef[] = [
  { id: "Render", bit: 0, group: "engine", service: "marrow.Gpu", desc: "FOV, camera override, textures, instanced meshes, and lines." },
  { id: "WorldRead", bit: 1, group: "engine", service: "marrow.WorldRead, marrow.Data", desc: "Read block state IDs, entities, and packed data tables." },
  { id: "WorldWrite", bit: 2, group: "engine", service: "marrow.WorldWrite, marrow.Save", desc: "Mutate blocks, entities, inventories, and per-world save blobs." },
  { id: "Input", bit: 3, group: "engine", service: "marrow.Input", desc: "Read keys, logical player actions, view angles, pointer, scroll, and typed chars." },
  { id: "Hud", bit: 4, group: "engine", service: "marrow.Ui", desc: "Emit 2D HUD surfaces, glyph runs, controls, semantic UI tree nodes, and read the open client menu." },
  { id: "Assets", bit: 5, group: "engine", service: "marrow.Assets, marrow.Data", desc: "Read packaged mod assets, localization, and packed data tables." },
  { id: "Net", bit: 6, group: "engine", service: "marrow.Net", desc: "Send and receive framed packets over marrow:raw." },
  { id: "Gen", bit: 7, group: "engine", service: "marrow.Data", desc: "Emit chunk column heights, biomes, and ores during generation." },
  { id: "Machine", bit: 8, group: "engine", service: "marrow.Data", desc: "Register data-driven machine pools, storage ports, and transport graphs." },
  { id: "Host", bit: 9, group: "engine", service: "marrow.Admin", desc: "Run server commands, broadcast chat, and adjust weather or time." },
  { id: "InputWrite", bit: 10, group: "engine", service: "marrow.InputWrite", desc: "Hold or click logical player actions, turn the local player view, and press Respawn or Leave Bed (client-only)." },
  { id: "MenuWrite", bit: 11, group: "engine", service: "marrow.MenuWrite", desc: "Click slots, buttons, recipes, and merchant trades in the open client container menu (client-only)." },
  { id: "Save", bit: 12, group: "engine", service: "marrow.Save", desc: "Read and write mod config values and per-world save blobs without world mutation." },
  { id: "Audio", bit: 13, group: "engine", service: "marrow.Audio", desc: "Stream 48 kHz mono 16-bit PCM audio playback through OpenAL (client-only)." },
  { id: "Mic", bit: 14, group: "engine", service: "marrow.Mic", desc: "Capture 48 kHz mono 16-bit PCM audio from the microphone (client-only)." },
  { id: "Files", bit: 15, group: "engine", service: "marrow.Files", desc: "Read config/<mod_id>/ (plus UTF-8 .json-only writes) and write, list, or read allowlisted exports under exports/<mod_id>/ without following symlinks (common; .png export is client-only)." },
  { id: "Fs", bit: 16, group: "host", service: "std.sys.Fs", desc: "Direct filesystem access outside config/marrow.bcfg." },
  { id: "NetRaw", bit: 17, group: "host", service: "std.sys.Net", desc: "Arbitrary TCP/UDP sockets outside the game channel." },
  { id: "Process", bit: 18, group: "host", service: "std.sys.Process", desc: "Spawn external operating-system processes." },
  { id: "Cache", bit: 19, group: "engine", service: "marrow.Cache", desc: "Store async, rebuildable per-world cache data under .marrow/mod-cache/<mod_id>/<world_key>/ outside saves/." },
];

// Core hook subset displayed in /playground (56 active hooks total in packages/core/wire).
export const HOOK_DEFS = [
  { id: "HOOK_INIT", bit: 0, fn: "on_init", label: "Init" },
  { id: "HOOK_SHUTDOWN", bit: 1, fn: "on_shutdown", label: "Shutdown" },
  { id: "HOOK_CLIENT_TICK", bit: 2, fn: "on_client_tick", label: "Client tick" },
  { id: "HOOK_SERVER_TICK", bit: 3, fn: "on_server_tick", label: "Server tick" },
  { id: "HOOK_FRAME_BEGIN", bit: 4, fn: "on_frame_begin", label: "Frame begin" },
  { id: "HOOK_WORLD_POST", bit: 5, fn: "on_world_post", label: "World post" },
  { id: "HOOK_HUD_2D", bit: 6, fn: "on_hud_2d", label: "HUD 2D" },
  { id: "HOOK_INPUT", bit: 8, fn: "on_input", label: "Input" },
  { id: "HOOK_CHUNK_GEN", bit: 10, fn: "on_chunk_gen", label: "Chunk gen" },
  { id: "HOOK_NET_S2C", bit: 14, fn: "on_net_s2c", label: "Net S2C" },
];

export interface ClotSection {
  id: number;
  name: string;
  magic?: string;
  group: "core" | "content";
  lookup: string;
  offsetHex: string;
  bytes: number;
  elems: string;
  desc: string;
  record: string;
}

// All 16 aligned CLOTIMG1 sections from packages/core/pack/lib.blood (example 64-byte-aligned layout).
export const CLOT_SECTIONS: ClotSection[] = [
  {
    id: 0,
    name: "MOD_TABLE",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x000140",
    bytes: 6400,
    elems: "200 mods",
    desc: "Fixed 32-byte records storing ID span, side, version span, caps_mask, and hooks_mask.",
    record: "id_off: u32, id_len: u16, side: u8, tier_flags: u8, ver_off: u32, ver_len: u32, caps_mask: u64, hooks_mask: u64",
  },
  {
    id: 1,
    name: "TOPO_ORDER",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x001A40",
    bytes: 448,
    elems: "200 u16",
    desc: "Deterministic Kahn topological execution order computed once during marrow fuse.",
    record: "[u16; mod_count] padded to 64 B",
  },
  {
    id: 2,
    name: "HOOK_TABLES",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x001C00",
    bytes: 2048,
    elems: "64 hooks",
    desc: "Per-hook compact mod-index arrays so dispatch touches only subscribed slots.",
    record: "64 x (offset_bytes: u32, count: u32) + [u16] index lists",
  },
  {
    id: 3,
    name: "CAP_BITMAP",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x002400",
    bytes: 1600,
    elems: "200 u64",
    desc: "Engine (bits 0..12) and host (bits 16..18) capability masks per mod slot.",
    record: "[u64; mod_count]",
  },
  {
    id: 4,
    name: "ASSET_VFS",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x002A40",
    bytes: 48128,
    elems: "1,718 files",
    desc: "SoA table sorted by xxh64(ns:path). Binary search returns a zero-alloc [u8] slice.",
    record: "hashes[N], path_offs[N], path_lens[N], data_offs[N], data_lens[N], flags[N]",
  },
  {
    id: 5,
    name: "BIN_TABLES",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x00E640",
    bytes: 184320,
    elems: "MMET + .bmod",
    desc: "FourCC-indexed subtables holding MMET v1 version metadata and compiled BWIN/BMAC/BLNX .bmod payloads.",
    record: "FourCC directory: MMET (48 B + version), BWIN / BMAC / BLNX",
  },
  {
    id: 6,
    name: "CLASS_PATCHES",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x03B640",
    bytes: 0,
    elems: "0 (reserved)",
    desc: "Reserved slot (empty on unobfuscated Minecraft 26.4.1).",
    record: "Empty (hooks apply via java.lang.classfile in Mc264Hooks)",
  },
  {
    id: 7,
    name: "TEX_ATLAS",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x04A640",
    bytes: 262144,
    elems: "12 atlases",
    desc: "Packed 16-byte texture headers followed by u64 name hashes for direct GPU upload.",
    record: "TexHeader { w: u32, h: u32, channels: u32, data_off: u32 } + hashes[N]",
  },
  {
    id: 8,
    name: "SHADER_CACHE",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x08A640",
    bytes: 98304,
    elems: "44 shaders",
    desc: "SoA shader blob table sorted by xxh64(id) holding compiled shader blobs and Bloodstream preset data.",
    record: "hashes[N] + 28-byte entries + blob slices",
  },
  {
    id: 9,
    name: "DATA_ARENA",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x0A2640",
    bytes: 383488,
    elems: "Byte pool",
    desc: "Immutable 64-byte-padded byte pool referenced directly by offsets across sections 0..15.",
    record: "Raw immutable [u8] slice (0 heap copies)",
  },
  {
    id: 10,
    name: "CONTENT_DEFS",
    magic: "MCNT",
    group: "content",
    lookup: "O(1)",
    offsetHex: "0x100040",
    bytes: 49152,
    elems: "16 tables",
    desc: "Declarative blocks, items, tools, armor, fluids, and tags packed into fixed-stride tables.",
    record: "MCNT v1 header (0x4D434E54) + 16 fixed-stride tables + optional MSH2 / MBSP / MBLB",
  },
  {
    id: 11,
    name: "RECIPE_GRAPH",
    magic: "MRCP",
    group: "content",
    lookup: "O(1) trigram",
    offsetHex: "0x10C040",
    bytes: 131072,
    elems: "52,042 recipes",
    desc: "Recipe graph v2 (shaped, shapeless, and machine inputs) paired with a frozen trigram search index.",
    record: "MRC2 header (0x3243524D) + SoA recipes + inverted trigram postings",
  },
  {
    id: 12,
    name: "MODELS_PACK",
    magic: "MMDL",
    group: "content",
    lookup: "O(log N)",
    offsetHex: "0x12C040",
    bytes: 163840,
    elems: "3,651 models",
    desc: "Baked static block quads, 47-tile connected-texture rules, and multi-part skeletal rigs.",
    record: "MMDL header (0x4C444D4D) + Vertex32 quads + CTM masks + rig bones",
  },
  {
    id: 13,
    name: "LOCALIZATION",
    magic: "MLOC",
    group: "content",
    lookup: "O(log N)",
    offsetHex: "0x154040",
    bytes: 71232,
    elems: "384 langs",
    desc: "Per-locale sorted UTF-8 localization tables returning zero-copy string slices by xxh64 key.",
    record: "MLOC header (0x434F4C4D) + locale directory + sorted (hash: u64, off, len)",
  },
  {
    id: 14,
    name: "ENTITIES_COMBAT",
    magic: "MECB",
    group: "content",
    lookup: "O(1)",
    offsetHex: "0x165680",
    bytes: 40960,
    elems: "5 sub-tables",
    desc: "Entity archetypes, gear attributes, combat damage types, loot tables, and advancement nodes.",
    record: "MECB header (0x4243454D) + entity, gear, combat, loot, advancement slices",
  },
  {
    id: 15,
    name: "WORLDGEN_DIMS",
    magic: "MWGN",
    group: "content",
    lookup: "O(1)",
    offsetHex: "0x16F680",
    bytes: 65536,
    elems: "4 sub-tables",
    desc: "Density functions, biome palettes, structure pools, and custom dimension sky/fog descriptors.",
    record: "MWGN header (0x4E47574D) + density, biome, structure, dimension tables",
  },
];

// External OptiFine/Iris .zip shaderpacks tested on the Minecraft 26.4.1 Vulkan BSZP v1 runner.
export interface GlslVerifiedPack {
  id: string;
  name: string;
  passes: string;
  parity: string;
  status: string;
}

export const GLSL_VERIFIED_PACKS: readonly GlslVerifiedPack[] = [
  {
    id: "comp-reimagined",
    name: "Complementary Reimagined r5.10.1",
    passes: "28/29 (4-MRT)",
    parity: "MAE 0.0111, PSNR 33.1 dB",
    status: "Live on 26.4.1 Vulkan",
  },
  {
    id: "comp-unbound",
    name: "Complementary Unbound r5.10.1",
    passes: "28/29 (4-MRT)",
    parity: "MAE 0.0405",
    status: "Live on 26.4.1 Vulkan",
  },
  {
    id: "bsl",
    name: "BSL v10.1.10",
    passes: "28/28",
    parity: "SSIM 0.923, MAE 0.0408",
    status: "Live on 26.4.1 Vulkan",
  },
  {
    id: "makeup-ultrafast",
    name: "MakeUp-UltraFast 9.6b",
    passes: "25/25",
    parity: "MAE 0.0344, PSNR 25.0 dB",
    status: "Live on 26.4.1 Vulkan",
  },
  {
    id: "mellow",
    name: "Mellow 3.5.1",
    passes: "Fail closed",
    parity: "n/a",
    status: "Vanilla fallback (sampler3D)",
  },
  {
    id: "bliss",
    name: "Bliss 2.1.2",
    passes: "Fail closed",
    parity: "n/a",
    status: "Vanilla fallback (highp builtin overload)",
  },
  {
    id: "photon",
    name: "photon v1.4",
    passes: "Fail closed",
    parity: "n/a",
    status: "Vanilla fallback (struct varyings)",
  },
];

export interface ComingFromDiff {
  id: string;
  label: string;
  legacyTitle: string;
  legacyLang: CodeLang;
  legacyCode: string;
  bloodTitle: string;
  bloodCode: string;
  delta: string;
  summary: string;
  guideSlug: string;
}

export const COMING_FROM_DIFFS: readonly ComingFromDiff[] = [
  {
    id: "neoforge",
    label: "NeoForge",
    legacyTitle: "NeoForge (Java + TOML)",
    legacyLang: "c",
    legacyCode: `// neoforge.mods.toml + EmberMod.java + BlockEntity
@Mod("ember")
public class EmberMod {
    public static final DeferredRegister.Blocks BLOCKS =
        DeferredRegister.createBlocks("ember");
    public static final DeferredBlock<KilnBlock> KILN =
        BLOCKS.register("kiln", () -> new KilnBlock(props));

    public EmberMod(IEventBus bus) {
        BLOCKS.register(bus);
        bus.addListener(this::registerCaps);
    }

    private void registerCaps(RegisterCapabilitiesEvent e) {
        e.registerBlockEntity(Capabilities.ItemHandler.BLOCK,
            KILN_BE.get(), (be, side) -> be.items);
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `// marrow.blood + lib.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Machine, .Hud]
    hooks: [.Init, .ServerTick, .Hud2d]
}

pub fn register_kiln(mut b: content.ContentPackBuilder, def: content.BlockDef) {
    b.add_block("ember", "kiln", def)
}`,
    delta: "Declarative manifest",
    summary: "Register blocks and items in a plain manifest and content builder instead of wiring DeferredRegister and an event bus.",
    guideSlug: "coming-from-neoforge",
  },
  {
    id: "fabric",
    label: "Fabric",
    legacyTitle: "Fabric (Java + JSON)",
    legacyLang: "c",
    legacyCode: `// fabric.mod.json + CompassClient.java
{
  "schemaVersion": 1,
  "id": "compass",
  "environment": "client",
  "entrypoints": { "client": ["dev.example.CompassClient"] }
}

public class CompassClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        HudRenderCallback.EVENT.register((ctx, delta) -> {
            ctx.drawText(client.textRenderer, "Compass", 16, 16, -1, true);
        });
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace compass

/// Draws the compass header directly in the Hud2d hook.
pub fn on_hud_2d() needs { marrow.Ui } {
    marrow.Ui.glyph_run("compass.title", "Compass", 16.0f32, 16.0f32, 0u8, 1.0f32, 0xF2F2EFFFu32, marrow.GLYPH_FLAG_SHADOW)
}

Mod {
    id: "compass"
    name: "Compass HUD"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Client
    mc: ["26.4.1"]
    caps: [.Hud]
    hooks: [.Hud2d]
}`,
    delta: "Direct typed hook",
    summary: "Export a plain HUD function with explicit capabilities in marrow.blood.",
    guideSlug: "coming-from-fabric",
  },
  {
    id: "forge-1710",
    label: "Forge 1.7.10",
    legacyTitle: "Forge 1.7.10 (Java 8)",
    legacyLang: "c",
    legacyCode: `@Mod(modid = "ember", name = "Ember", version = "0.1.0")
public class EmberMod {
    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        GameRegistry.registerBlock(new BlockKiln(), "kiln");
        GameRegistry.registerTileEntity(TileKiln.class, "ember:kiln");
    }
}

public class BlockKiln extends Block {
    public BlockKiln() {
        super(Material.rock);
        setBlockName("ember.kiln");
        setHardness(3.5F);
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace ember

Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Machine]
    hooks: []
}

/// Registers the kiln block into a ContentPackBuilder.
pub fn register_kiln(mut b: content.ContentPackBuilder) {
    let def: content.BlockDef = content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 3.5f32
        blast_res: 6.0f32
        light_level: 0u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: 0u16
        model_id: 1u32
        loot_table_id: 1u32
        map_color: 0xFF707070u32
    }
    b.add_block("ember", "kiln", def)
}

/// Build-time exporter called by marrow fuse --compile to pack MCNT defs.
pub fn build_ember_mcnt_clot() -> Vec<u8> {
    let b: content.ContentPackBuilder = content.ContentPackBuilder.new()
    register_kiln(mut b)
    let mcnt: Vec<u8> = content.ContentPackBuilder.finish(move b)
    let clot: pack.ClotBuilder = pack.ClotBuilder.new()
    clot.set_section_bytes(pack.SECT_CONTENT_DEFS, 1u32, mcnt.view_of())
    pack.ClotBuilder.finish(move clot)
}`,
    delta: "Flat machine defs",
    summary: "Porting to 26.4.1: define blocks and machine state as plain data instead of subclassing Block and TileEntity.",
    guideSlug: "coming-from-forge-1710",
  },
  {
    id: "mixin",
    label: "Mixin",
    legacyTitle: "Mixin (Bytecode @Inject)",
    legacyLang: "c",
    legacyCode: `@Mixin(ServerPlayerGameMode.class)
public class ProtectMixin {
    @Inject(
        method = "destroyBlock(Lnet/minecraft/core/BlockPos;)Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private void onBreak(BlockPos pos,
                         CallbackInfoReturnable<Boolean> cir) {
        if (pos.getY() < 0 && pos.getX() == 0 && pos.getZ() == 0) {
            cir.setReturnValue(false);
        }
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace protect

/// Returns true when the block coordinate is protected from breaking.
pub fn should_cancel_break(x: i32, y: i32, z: i32) -> bool {
    y < 0i32 && x == 0i32 && z == 0i32
}

/// Cancels protected breaks via the zero-arg BlockBreak hook.
pub fn on_block_break() needs { marrow.Core } {
    let ev: marrow.EventContext = marrow.Core.event_context()
    if should_cancel_break(ev.x, ev.y, ev.z) {
        marrow.Core.log(marrow.LogLevel.Warn, "blocked break")
        marrow.Core.cancel_event()
    }
}`,
    delta: "Typed, ordered hooks",
    summary: "Cancel an event with marrow.Core.cancel_event() inside a typed hook, ordered by each mod's declared dependencies.",
    guideSlug: "coming-from-mixin",
  },
  {
    id: "modularui",
    label: "ModularUI2",
    legacyTitle: "ModularUI2 (Widget Tree)",
    legacyLang: "c",
    legacyCode: `public ModularPanel buildUI(PlayerGuiData data, PanelSyncManager mgr) {
    ModularPanel panel = ModularPanel.defaultPanel("forge", 216, 192);
    panel.child(new TextWidget<>("Ember Forge").pos(8, 6))
        .child(new ButtonWidget<>()
            .pos(166, 6).size(42, 14)
            .overlay(IKey.dynamic(() -> dark ? "Dark" : "Light"))
            .onMousePressed(btn -> {
                dark = !dark;
                return true;
            }))
        .bindPlayerInventory();
    return panel;
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace forge

/// Draws the Ember Forge panel on the integer pixel grid (called from on_hud_2d).
pub fn draw_forge_panel(dark: bool) -> bool needs { marrow.Ui } {
    let th = if dark { kit_vanilla.VanillaTheme.dark() } else { kit_vanilla.VanillaTheme.light() }
    let r: marrow.Rect = marrow.rect(90.0f32, 108.0f32, 216.0f32, 192.0f32)
    kit_vanilla.container_panel_sdk(th, "machine_panel", "Ember Forge", r)
    let lbl: str = if dark { "Dark" } else { "Light" }
    let btn: marrow.Rect = marrow.rect(256.0f32, 114.0f32, 42.0f32, 14.0f32)
    if kit_vanilla.mc_button_sdk(th, "theme_toggle", lbl, true, btn) {
        return !dark
    }
    dark
}`,
    delta: "Immediate-mode UI",
    summary: "Draw pixel-snapped panels directly in your render hook. Every control automatically shows up in the CLI and MCP UI tree.",
    guideSlug: "coming-from-modularui",
  },
];

export interface AgentUiTreeNode {
  id: string;
  role: "panel" | "tab" | "button" | "gauge" | "slot" | "input" | "sparkline" | "overlay";
  label: string;
  value?: string;
  /** Physical pixel rect on the 1280x720 standalone-showcase-dark.webp capture (640x360 logical at 2x GUI scale). */
  rect: { x: number; y: number; w: number; h: number };
  /** Exact percentage rect relative to 1280x720 for responsive vector highlight boxes. */
  pct: { left: number; top: number; width: number; height: number };
  command: string;
}

// Computed from examples/showcase/lib.blood layout constants at 640x360 logical (2x scale = 1280x720).
export const AGENT_UI_TREE_NODES: readonly AgentUiTreeNode[] = [
  {
    id: "showcase.hover",
    role: "overlay",
    label: "Ember Forge probe",
    value: "1,280 / 1,600 E",
    rect: { x: 524, y: 12, w: 232, h: 96 },
    pct: { left: 40.94, top: 1.67, width: 18.13, height: 13.33 },
    command: "marrow drive tree --json",
  },
  {
    id: "machine_panel",
    role: "panel",
    label: "Ember Forge",
    rect: { x: 180, y: 216, w: 432, h: 384 },
    pct: { left: 14.06, top: 30.0, width: 33.75, height: 53.33 },
    command: "marrow drive tree --json",
  },
  {
    id: "tab_smelt",
    role: "tab",
    label: "Smelt",
    value: "active",
    rect: { x: 196, y: 178, w: 96, h: 42 },
    pct: { left: 15.31, top: 24.72, width: 7.5, height: 5.83 },
    command: "marrow drive act click tab_smelt",
  },
  {
    id: "theme_toggle",
    role: "button",
    label: "Dark",
    value: "theme=Dark",
    rect: { x: 512, y: 228, w: 84, h: 28 },
    pct: { left: 40.0, top: 31.67, width: 6.56, height: 3.89 },
    command: "marrow drive act click theme_toggle",
  },
  {
    id: "energy_bar",
    role: "gauge",
    label: "Energy",
    value: "1,280 / 1,600 E",
    rect: { x: 196, y: 264, w: 24, h: 128 },
    pct: { left: 15.31, top: 36.67, width: 1.88, height: 17.78 },
    command: "marrow drive tree --json",
  },
  {
    id: "slot_output",
    role: "slot",
    label: "ember:ember_ingot",
    value: "count=12",
    rect: { x: 378, y: 298, w: 52, h: 52 },
    pct: { left: 29.53, top: 41.39, width: 4.06, height: 7.22 },
    command: "marrow drive act click slot_output",
  },
  {
    id: "redstone_btn",
    role: "button",
    label: "Redstone mode",
    rect: { x: 556, y: 432, w: 40, h: 40 },
    pct: { left: 43.44, top: 60.0, width: 3.13, height: 5.56 },
    command: "marrow drive act click redstone_btn",
  },
  {
    id: "studio.drawer",
    role: "panel",
    label: "Marrow Inspector",
    rect: { x: 651, y: 152, w: 456, h: 512 },
    pct: { left: 50.31, top: 21.11, width: 35.63, height: 71.11 },
    command: "marrow drive tree --json",
  },
  {
    id: "studio.search",
    role: "input",
    label: "Filter mods...",
    rect: { x: 656, y: 278, w: 432, h: 36 },
    pct: { left: 51.25, top: 38.61, width: 33.75, height: 5.0 },
    command: "marrow drive act click studio.search",
  },
  {
    id: "studio.spark",
    role: "sparkline",
    label: "Frame time (ms)",
    value: "20 samples",
    rect: { x: 656, y: 548, w: 432, h: 56 },
    pct: { left: 51.25, top: 76.11, width: 33.75, height: 7.78 },
    command: "marrow drive tree --json",
  },
];

// Measured directly from `marrow diff-png` comparing standalone-showcase-dark.webp vs standalone-showcase-light.webp.
export const SHOWCASE_DIFF_RECEIPT = {
  baselineSrc: "/media/standalone-showcase-dark.webp",
  diffSrc: "/media/diff-showcase-5x.webp",
  width: 1280,
  height: 720,
  maePct: 6.80541,
  rmse: 48.349464,
  maxChannelDelta: 204,
  changedPixels: 701147,
  totalPixels: 921600,
  changedPixelPct: 76.079319,
  thresholdPct: 1.5,
} as const;
