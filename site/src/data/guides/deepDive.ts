import type { DocPage } from "../docsTypes";

export const DEEP_DIVE_GUIDES: DocPage[] = [
  {
    slug: "architecture",
    group: "Test & ship",
    title: "Architecture",
    short: "Architecture",
    readTime: "4 min",
    summary: "How Marrow keeps startup and frame overhead tiny using the unified multi-release host-core agent (41/41 suites, 2,996 MVMAP entries, 34 MCPT1 targets), the 136-opcode SDK v2, 16-slot .clot images, a 4,096-byte HostFrame with 5 disjoint SPSC rings, and flat zero-allocation arrays.",
    blocks: [
      {
        type: "p",
        text: "Traditional mod loaders repeat the same heavy work on every launch: unzipping hundreds of JARs, rewriting bytecode at load time, and allocating thousands of heap objects for recipes and block entities. On a real 329-JAR modpack (`ATM10: Sky`), that took **45.80 s** to reach the title screen and **79.36 s** to enter a world. Marrow moves that work to fuse time and runs simulation in flat, native Blood arrays.",
      },
      { type: "h2", id: "host", text: "Unified multi-release host-core" },
      {
        type: "p",
        text: "Marrow attaches straight to unmodified vanilla Minecraft with zero other mod loaders and zero legacy fallback shims. The unified `host-core` agent (`host/src/build-core.ps1` and `.sh`) packages `marrow-bridge-core.jar` (`--release 8`, `java.base` only) and `marrow-agent-core.jar` (`Multi-Release: true`) with a `--release 8` base and a `META-INF/versions/25` FFM overlay backed by `Arena.global()`. All host-core sources compile with `-Werror` and no artificial LOC cap. On startup, `HostCoreRuntime` checks the deterministic XXH64 ABI schema hash `0xDDF946659267068C` (`HostAbi.ABI_SCHEMA_HASH`, `QUERY_ABI_SCHEMA_HASH = 13`) against the native library. `marrow install --prism` attaches it with a single `-javaagent:` pointing at `marrow-agent-core.jar` and `-Xss8m`. Legacy `host/agent*` trees are retired, and all **41/41** registered `host-core` suites (`0` unregistered, `0` warnings, `cfc5057a`, registering `NativeShaderBridgeTest` `315` checks alongside `ProxyEntityFactoryTest` `183/183`, `VesselLightSimTest` `260/260`, `VesselServerAccelTest` `583/583`, `VesselPerfBenchTest`, `ShaderShadowPassDriverTest`, and `VanillaPortBusBridgeTest`) pass across all 3 Minecraft versions (`1.7.10`, `1.21.1`, `26.1.2`; 41 on JDK 25 FFM with **0** `sun.misc.Unsafe` warnings via `VarHandle` and `MemorySegment.ofBuffer().address()`, 3 repeated with forced `-Dmarrow.backend=jni`, 41 on JRE 8 when available), `CrossLangWireTest` passes byte-exact checks (`952/952`) across JDK 25 FFM, forced JNI, and JRE 8, and ARM64 Apple Silicon builds are verified (`14/14` JNI and `10/10` `marrow_*` exports). Compiled Blood mods never name a Minecraft class directly.",
      },
      {
        type: "table",
        headers: ["Target", "Status & bridge detail"],
        rows: [
          ["MC 26.1.2 (Java 25)", "Verified standalone vanilla client bridge (`META-INF/versions/25` FFM overlay, zero fallbacks); enters a real world live with 17 mods, `0` traps, and `0` tag/model load errors."],
          ["MC 1.21.1 (Java 25)", "Verified standalone vanilla client bridge (Java 25 + FFM overlay); enters a real world live with 17 mods, `0` traps, and `0` tag/model load errors."],
          ["MC 1.7.10 (Java 8)", "Wired into unified `host-core` on the `--release 8` JNI base; `10/10` cold-start `200 OK` captures (`fboEnable:true`, zero Forge) and live world entry with 17 mods, `0` traps, and `a1d67353` resolving all `34/34` newly added Ender IO block fallback textures data-driven in `VirtualPackV2` plus filtering `5` missing `.ogg` `sounds.json` entries (verified `34/34 ok` against `all17-v6-1.7.10.clot`; live `all18-v7` re-verification running); full mod parity continues expanding."],
          ["ARM64 Apple Silicon", "Verified macOS `arm64` `libmarrow.dylib` (**3.59 MiB** / `3,760,704 B`, measured at `d006aaf` with `blood 0.0.13`; `14/14` JNI + `10/10` `marrow_*` exports) and GL 4.1 Core `strip_layout_binding` shader path."],
          ["Dedicated Server", "Headless tick, player lifecycle, and binary mod messaging channel."],
        ],
      },
      { type: "h2", id: "clot", text: "16-slot .clot binary image" },
      {
        type: "p",
        text: "`marrow fuse --compile` accepts a single mod directory or a parent `mods/` folder, defaults to `--release`, auto-harvests `MCNT`, supports `--assets-from` and `--merge-clot`, compiles the fused `.bmod` payload, packs manifests, dependency order, hook tables, capability bitmaps, and `assets/` into one immutable, BLAKE3-verified `pack.clot`, and writes `marrow.lock` v2 (with per-mod `blake3_hex`) plus `generated_dispatch.blood`. It starts with a 64-byte `CLOTIMG1` header (including a BLAKE3-256 digest) followed by a 256-byte directory pointing to **16** 64-byte-aligned section slots:",
      },
      {
        type: "table",
        headers: ["Slot", "Section constant", "Contents"],
        rows: [
          ["0", "`SECT_MOD_TABLE`", "32-byte records for every loaded mod slot."],
          ["1", "`SECT_TOPO_ORDER`", "Pre-sorted deterministic initialization order."],
          ["2", "`SECT_HOOK_TABLES`", "64-slot lifecycle and frame dispatch tables."],
          ["3", "`SECT_CAP_BITMAP`", "Resolved deny-by-default capability masks."],
          ["4", "`SECT_ASSET_VFS`", "Sorted `xxh64` asset index (`12.26 ns` lookup)."],
          ["5", "`SECT_BIN_TABLES`", "Subtables indexed by FourCC: `MMAP` (`MVMAP` v1 symbol table, **2,996** `javap`-verified entries across `1.7.10`, `1.21.1`, and `26.1.2`, `413,273 B`) and `BWIN`/`BMAC`/`BLNX` plus `BMOD` alias. The `MMAP` header names the one Minecraft version the pack was fused for, and the host refuses to start on any other."],
          ["6", "`SECT_CLASS_PATCHES`", "Declarative `MCPT1` AOT bytecode patch table (`marrow/mcpt1`, `34` built-in Vessel targets, `7,670 B`; `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s, `c4f3765`)."],
          ["7", "`SECT_TEX_ATLAS`", "Packed texture atlas pages and UV coordinates."],
          ["8", "`SECT_SHADER_CACHE`", "Pre-validated shader program cache."],
          ["9", "`SECT_DATA_ARENA`", "Shared UTF-8 strings and packed raw payloads."],
          ["10", "`SECT_CONTENT_DEFS`", "`MCNT` 16 fixed-stride registry tables plus `MTAG` CSR tags, trailing `MSH2` multi-box shapes, and `MBSP` `TBL_STATE_PROP` index pool."],
          ["11", "`SECT_RECIPE_GRAPH`", "`MRCP` v2 (`MRC2`) compiled recipe graph with reverse-CSR lookup (**2,805/2,805** real vanilla `1.21.1` + `26.1.2` recipes compiled, `0` dropped)."],
          ["12", "`SECT_MODELS_PACK`", "`MMDL` v1 compact blockstate and model descriptors."],
          ["13", "`SECT_LOCALIZATION`", "`MLOC` v2 hash-indexed multi-locale strings."],
          ["14", "`SECT_ENTITIES_COMBAT`", "Entity stats, loot, and combat tables."],
          ["15", "`SECT_WORLDGEN_DIMS`", "Noise graphs, biomes, ores, and dimensions."],
        ],
      },
      {
        type: "p",
        text: "Readers are verified with `@budget(max_heap_allocs: 0)` and map directly into memory via `mmap`. Warm 200-mod synthetic pack load was measured at **56.1 µs** (55.6 µs mmap + 0.5 µs header; +22.1 µs BLAKE3 verification, median run in `marrow_200mod.json`).",
      },
      { type: "h2", id: "hostframe", text: "Shared 4,096-byte HostFrame & 5 SPSC rings" },
      {
        type: "p",
        text: "Rather than crossing JNI or FFM dozens of times per frame, Java populates one off-heap 4,096-byte `HostFrame` struct alongside **5 disjoint `192 B` cache-line-padded SPSC rings** (`DualRingHeader` in `packages/core/wire/abi_schema.blood`: `head` at `0`, `tail` at `64`, `cap` at `128`, `dropped` at `136`, three 64-byte cache lines = `192 B` to eliminate false sharing). The five v2 ring base addresses live at `HostFrame` `0x3D0..0x3F0`: `clientEventRingAddr` (`0x3D0`), `serverEventRingAddr` (`0x3D8`), `clientCmdRingAddr` (`0x3E0`), `serverCmdRingAddr` (`0x3E8`), and `diagRingAddr` (`0x3F0`).",
      },
      {
        type: "table",
        headers: ["Offset", "Size", "Contents"],
        rows: [
          ["0x000..0x07F", "128 B", "Control: magic `MRW1`, version ID, hook mask, `dt`, viewport, legacy ring pointers."],
          ["0x080..0x0FF", "128 B", "Optional G-buffer and shadow framebuffer handles."],
          ["0x100..0x1FF", "256 B", "World, camera, player pose, pointer, scroll, and 512-bit key bitmap."],
          ["0x200..0x3FF", "512 B", "Matrices, frustum planes, FOV, camera overrides, and v2 5-ring pointers (`0x3D0..0x3F0`)."],
          ["0x400..0x5FF", "512 B", "Timing telemetry, virtual-clock controls, and combat/loot mailbox (`0x540`)."],
          ["0x600..0xCFF", "1,792 B", "Embedded `std140` shader uniform block (`BloodUbo`)."],
          ["0xD00..0xFFF", "768 B", "UTF-8 status and overlay scratch exchange."],
        ],
      },
      { type: "h2", id: "dag", text: "Strict Tier 0..7 DAG & zero Java ticking" },
      {
        type: "list",
        items: [
          "All **68** workspace packages (**274** edges, **0** cycles, **0** upward deps, **0** refused tests, **0** strict-wiring violations) obey `Tier(dep) < Tier(pkg)` across Tiers `0..7` (verified by `marrow check`, with zero-dependency `prim` at Tier `0`). Low-level math, `resource`, `graph`, `noise`, and `wire` packages stay completely free of OS or GPU dependencies. See [Multi-tier packages](/docs/multi-tier-packages/).",
          "Custom machines, cables, and chests use `BLK_TICKLESS`, so zero Java `BlockEntity` objects tick on the JVM heap. Simulation runs in flat SoA and CSR arrays inside Blood. See [Vessel & AOT patching](/docs/vessel-and-aot-patching/) for the `34` `MCPT1` AOT bytecode targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified, `c4f3765`).",
          "The **11-service capability-split mod SDK v2** exposes **136 opcodes** across `Core`, `Input`, `Assets`, `Net`, `Admin`, `UiV2`, `GpuV2`, `WorldRead`, `WorldWrite`, `Save`, and `DataV2` (including `PortBus`, `Core.state_handle_get`/`set`, `Core.cfg_get_str`, `Core.event_context`, `Core.gui_screen_open`/`id`, `Core.camera_pose`, `WorldWrite.port_sync_state`/`close_screen`, `DataV2.read_clot_section`, and `GpuV2.mesh_upload_v32`/`unregister`), paired with **41 CLI commands** (including `marrow mvmap`, `marrow e2e`, `marrow record`, `marrow extract-baselines`, `marrow prop` across 8 suites (`800/800` property checks), `marrow sdk install`, `marrow parity`, `marrow snapshot`, `marrow audit-mods`, and `marrow gen-200-mods`).",
          "Engine and asset facts: **101** `GlDispatch` GL 3.3/4.1 Core ops (`packages/engine/gl_api`), a **4,096-slot** lazy multi-layer item icon atlas (`2048x2048` `GL_TEXTURE_2D_ARRAY` layers), zero-GL empty `HOOK_HUD_2D` frames (skipping GL state save, bind, flush, and restore when idle), **1,200/1,200** external shaderpack pass pairs (**2,400/2,400** stages) passing `glslangValidator -l` across 5 packs x 3 dimensions at GLSL 330/410 Core (`v10` live unmodified vanilla `1.21.1`, `4109d78`, passed **4/4** exit `0` with `0` GL/GLSL errors and `0` traps, fixing `MakeUp-UltraFast` upper sky dome, `BSL` frame-1 `smooth_eye_sky`, and `Bliss` cold-start; remaining visual defects stay open for `v11` while matched 3-trial idle standalone FPS receipts remain in progress), **2,996** `javap`-verified `MVMAP` entries across `1.7.10` (`650`: `128` classes, `188` fields, `334` methods, `70,626 B`), `1.21.1` (`1,129`: `273` classes, `223` fields, `633` methods, `139,593 B`), and `26.1.2` (`1,217`: `326` classes, `241` fields, `650` methods, `203,054 B`; `413,273 B` total, `0` JAR errors, `412b72bb`), **3/3** vanilla versions (`1.7.10`, `1.21.1`, `26.1.2`) entering a real world live with all **17** mods (`0` traps, `0` tag/model load errors on `1.21.1`/`26.1.2`, `1.7.10` `34/34` newly added Ender IO block fallback textures resolved and `5` missing `.ogg` `sounds.json` entries filtered in `VirtualPackV2` via `a1d67353`, verified `34/34 ok` against `all17-v6-1.7.10.clot`, with live `all18-v7` re-verification running alongside `8fb31cc9`, **176/176** JEI page-1 and page-2 icons filled in `all18-v5`), `VirtualPackV2` validating **30/31** `EnchantmentEffectComponents` while keeping `VanillaRecipeSynthesizer` restricted strictly to lossless stateless recipes (`0/428` of the 9 stateful upstream custom crafting serializers downgraded to vanilla JSON; they defer cleanly via `VirtualPackV2` `getRaw`), **2,805/2,805** vanilla `1.21.1` + `26.1.2` recipes compiled (`0` dropped), and in-game fonts loaded straight from Minecraft's active `ascii.png`, `nonlatin_european.png`, and `default.json` via the `ResourceManager` or running JAR (zero fake embedded fallback).",
          "Measured runtime artifacts (`tests/bench/receipts/bundle_sizes.json`): Windows x64 `marrow.dll` **3.70 MiB** (`3,875,840 B`), macOS ARM64 `libmarrow.dylib` **3.59 MiB** (`3,760,704 B`, measured at `d006aaf` with `blood 0.0.13`), `marrow-bridge-core.jar` `93,018 B`, `marrow-agent-core.jar` `1,994,483 B` (Windows core total **5.69 MiB** / `5,963,341 B`; Fabric + API is `1.07x` and NeoForge is `2.61x` that size), and `pack_clot` **pending**.",
          "On Windows x64, a 10,000-node flat-array tick ran in **35.56 µs** (`0 B` allocated, 7,500 edges, **5.10x** faster than OpenJDK 25 `HashMap<Long, BlockEntity>` at **181.44 µs** / `180.0 KB/tick`, and **2.25x** faster than cached direct-ref OOP at **80.03 µs**), all with the same 7,500-edge topology and bit-exact checksum `62670352`.",
        ],
      },
    ],
  },
];