---
title: Architecture
description: How Marrow keeps startup and frame overhead tiny using a thin JDK 25 FFM host agent, the 167-opcode SDK v3, 16-slot .clot images, a 4,096-byte HostFrame with 5 SPSC rings, and flat zero-allocation arrays.
---

Traditional mod loaders repeat the same heavy work on every launch: unzipping hundreds of JARs, rewriting bytecode at load time, and allocating thousands of heap objects for recipes and block entities. On a real 329-JAR modpack (`ATM10: Sky`), that took **45.80 s** to reach the title screen and **79.36 s** to enter a world. Marrow moves that work to fuse time and runs simulation in flat, native Blood arrays.

## Thin JDK 25 FFM host-core {#host}

Marrow attaches straight to unmodified, unobfuscated vanilla Minecraft `26.4.1` with zero other mod loaders, zero JNI, zero ASM, and zero Mixin. The `host-core` agent packages `marrow-bridge-core.jar` and `marrow-agent-core.jar` with `--release 25` and JDK 25 FFM backed by `Arena.global()`, using the standard `java.lang.classfile` API (`ClassFileHooker` + `Mc264Hooks`) and direct-compiled typed classes in `com.marrow.mc264`. On startup, `HostCoreRuntime` verifies `HostAbi.ABI_SCHEMA_HASH` against the native library, and the loader verifies `BMOD_ABI_VERSION` (`3`) and `SDK_SCHEMA_HASH` on every `.bmod`. `marrow install --prism` attaches it with a single `-javaagent:` flag. (Legacy `1.7.10`, `1.21.1`, `26.1.2`, Java 8, and JNI live on `archive/legacy-multi-version`.)

| Target | Bridge |
|---|---|
| MC 26.4.1 (JDK 25) | Direct-compiled `com.marrow.mc264` client and integrated server adapter (JDK 25 FFM, `java.lang.classfile`, `Renderpearl` / `MRHI`). |
| ARM64 Apple Silicon | Native macOS `arm64` `libmarrow.dylib` with native Metal `Renderpearl` backend. |
| Dedicated Server | Headless tick, player lifecycle, and binary mod messaging channel (strict compile-time and runtime side scoping). |

## 16-slot .clot binary image {#clot}

`marrow fuse --compile` accepts a single mod directory or a parent `mods/` folder, defaults to `--release`, auto-harvests `MCNT`, supports `--assets-from` and `--merge-clot`, compiles the fused `.bmod` payload, packs manifests, dependency order, hook tables, capability bitmaps, and `assets/` into one immutable, BLAKE3-verified `pack.clot`, and writes `marrow.lock` v2 (with per-mod `blake3_hex`) plus `generated_dispatch.blood`. It starts with a 64-byte `CLOTIMG1` header (including a BLAKE3-256 digest) followed by a 256-byte directory pointing to **16** 64-byte-aligned section slots:

| Slot | Section constant | Contents |
|---|---|---|
| 0 | `SECT_MOD_TABLE` | 32-byte records for every loaded mod slot. |
| 1 | `SECT_TOPO_ORDER` | Pre-sorted deterministic initialization order. |
| 2 | `SECT_HOOK_TABLES` | 64-slot lifecycle and frame dispatch tables. |
| 3 | `SECT_CAP_BITMAP` | Resolved deny-by-default capability masks. |
| 4 | `SECT_ASSET_VFS` | Sorted `xxh64` asset index (`12.26 ns` lookup). |
| 5 | `SECT_BIN_TABLES` | Subtables indexed by FourCC: `BWIN`/`BMAC`/`BLNX` compiled native `.bmod` payload plus `BMOD` alias. |
| 6 | `SECT_CLASS_PATCHES` | Reserved legacy slot (empty on unobfuscated `26.4.1`; hooks are declared in `Mc264Hooks` via `java.lang.classfile`). |
| 7 | `SECT_TEX_ATLAS` | Packed texture atlas pages and UV coordinates. |
| 8 | `SECT_SHADER_CACHE` | Pre-validated shader program cache. |
| 9 | `SECT_DATA_ARENA` | Shared UTF-8 strings and packed raw payloads. |
| 10 | `SECT_CONTENT_DEFS` | `MCNT` 16 fixed-stride registry tables plus `MTAG` CSR tags, trailing `MSH2` multi-box shapes, and `MBSP` `TBL_STATE_PROP` index pool. |
| 11 | `SECT_RECIPE_GRAPH` | `MRCP` v2 (`MRC2`) compiled recipe graph with reverse-CSR lookup (**2,805/2,805** real vanilla `1.21.1` + `26.1.2` recipes compiled, `0` dropped). |
| 12 | `SECT_MODELS_PACK` | `MMDL` v1 compact blockstate and model descriptors. |
| 13 | `SECT_LOCALIZATION` | `MLOC` v2 hash-indexed multi-locale strings. |
| 14 | `SECT_ENTITIES_COMBAT` | Entity stats, loot, and combat tables. |
| 15 | `SECT_WORLDGEN_DIMS` | Noise graphs, biomes, ores, and dimensions. |

Readers are verified with `@budget(max_heap_allocs: 0)` and map directly into memory via `mmap`. Warm 200-mod synthetic pack load was measured at **56.1 µs** (55.6 µs mmap + 0.5 µs header; +22.1 µs BLAKE3 verification, median run in `marrow_200mod.json`).

## Shared 4,096-byte HostFrame & 5 SPSC rings {#hostframe}

Rather than crossing JNI or FFM dozens of times per frame, Java populates one off-heap 4,096-byte `HostFrame` struct alongside **5 disjoint `192 B` cache-line-padded SPSC rings** (`DualRingHeader` in `packages/core/wire/abi_schema.blood`: `head` at `0`, `tail` at `64`, `cap` at `128`, `dropped` at `136`, three 64-byte cache lines = `192 B` to eliminate false sharing). The five v2 ring base addresses live at `HostFrame` `0x3D0..0x3F0`: `clientEventRingAddr` (`0x3D0`), `serverEventRingAddr` (`0x3D8`), `clientCmdRingAddr` (`0x3E0`), `serverCmdRingAddr` (`0x3E8`), and `diagRingAddr` (`0x3F0`).

| Offset | Size | Contents |
|---|---|---|
| 0x000..0x07F | 128 B | Control: magic `MRW1`, version ID, hook mask, `dt`, viewport, legacy ring pointers. |
| 0x080..0x0FF | 128 B | Optional G-buffer and shadow framebuffer handles. |
| 0x100..0x1FF | 256 B | World, camera, player pose, pointer, scroll, and 512-bit key bitmap. |
| 0x200..0x3FF | 512 B | Matrices, frustum planes, FOV, camera overrides, and v2 5-ring pointers (`0x3D0..0x3F0`). |
| 0x400..0x5FF | 512 B | Timing telemetry, virtual-clock controls, and combat/loot mailbox (`0x540`). |
| 0x600..0xCFF | 1,792 B | Embedded `std140` shader uniform block (`BloodUbo`). |
| 0xD00..0xFFF | 768 B | UTF-8 status and overlay scratch exchange. |

## Strict Tier 0..7 DAG & zero Java ticking {#dag}

- All **66** workspace packages (**259** edges, **0** cycles, **0** upward deps, **0** refused tests, **0** strict-wiring violations) obey `Tier(dep) < Tier(pkg)` across Tiers `0..7` (verified by `marrow check`, with zero-dependency `prim` at Tier `0`). Low-level math, `resource`, `graph`, `noise`, and `wire` packages stay completely free of OS or GPU dependencies. See [Multi-tier packages](multi-tier-packages.md).
- Custom machines, cables, and chests use `BLK_TICKLESS`, so zero Java `BlockEntity` objects tick on the JVM heap. Simulation runs in flat SoA and CSR arrays inside Blood. See [Vessel & AOT patching](vessel-and-aot-patching.md).
- The **13-service capability-split mod SDK v3** exposes **167 opcodes** across `Core`, `Input`, `Assets`, `Net`, `Admin`, `Ui`, `Gpu`, `WorldRead`, `WorldWrite`, `Save`, `Data`, `InputWrite`, and `MenuWrite`, paired with **46 CLI commands**.
- Graphics and assets run through `101` `GlDispatch` Core ops, a `4,096`-slot lazy item icon atlas, `VirtualPackV2` resource and datapack serving, and Minecraft's native fonts.
- On Windows x64, a 10,000-node flat-array tick ran in **35.56 µs** (`0 B` allocated, 7,500 edges, **5.10x** faster than OpenJDK 25 `HashMap<Long, BlockEntity>` at **181.44 µs** / `180.0 KB/tick`, and **2.25x** faster than cached direct-ref OOP at **80.03 µs**), all with the same 7,500-edge topology and bit-exact checksum `62670352`.
