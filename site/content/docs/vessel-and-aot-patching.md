---
title: Vessel and AOT bytecode patching
description: Why JVM-heap optimizations stay on the JVM via declarative AOT MCPT1 patches and MVMAP tables instead of per-call FFM bridges, while terrain meshing runs natively off-heap.
---

When optimizing Minecraft, the fastest path depends on **where the data lives**. Objects on the managed Java heap move under the garbage collector and are read millions of times per second by JIT-compiled vanilla bytecode. Crossing an FFM or JNI boundary on every call would copy or pin objects and block JIT inlining. Marrow splits the work along that exact memory boundary.

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

## 1. Where each optimization runs: JVM AOT vs. native off-heap {#vessel-boundary}

Instead of running load-time Mixin and ASM bytecode weaving across hundreds of JARs, Marrow compiles declarative, mapping-neutral patch targets at fuse time into `.clot` section slot 6 (`pack.SECT_CLASS_PATCHES = 6u64`, key `marrow/mcpt1`). On cold launch, the unified multi-release `host-core` agent (`marrow-agent-core.jar`, `--release 8` base plus `META-INF/versions/25` FFM overlay, zero LOC cap) reads `MCPT1` plus `MVMAP`, injects minimal instructions using Java 25's built-in `java.lang.classfile.ClassFile` on `1.21.1` and `26.1.2` (or the zero-dependency `ClassFilePatcher` on Java 8 `1.7.10`), and saves transformed `.class` bytes to `.marrow/class-cache/` so warm boots skip rewriting. See [Architecture](architecture.md) for the `host-core` and SPSC ring layout.

| Workload | Where data lives | Marrow mechanism | Why |
|---|---|---|---|
| StateHolder neighbor tables (2 targets) | JVM heap (`StateHolder`) | `PatchKind.ReplaceFieldTable` into `VesselRuntime` (`populateNeighbours` `1.21.1`, `initializeNeighbors` `26.1.2`) | Avoids copying GC-managed `BlockState` references across FFM on every `setValue` lookup |
| BakedQuad, VoxelShape & reload purge (6 targets) | JVM heap (model reload) | `PatchKind.DeduplicateReturn` on `FaceBakery.bakeQuad` (`1.21.1` and `26.1.2`), `Shapes.create`, and `VoxelShape.optimize`, plus `PatchKind.TailHook` on `ModelManager.apply` (`1.21.1` and `26.1.2` -> `VesselRuntime.endReload`) | Canonicalizes identical Java instances once during reload (`PATCH_FLAG_RELOAD_SCOPED`) and purges reload pools when `ModelManager.apply` returns |
| DataFixers lazy init & optimize (3 targets) | JVM heap (bootstrap) | `PatchKind.LazyFieldInit` on `DataFixers.createFixerUpper` (`1.21.1`) and `DataFixers.DATA_FIXER` (`26.1.2`), plus `PatchKind.RedirectInvoke` on `DataFixers.optimize` (`1.21.1` and `26.1.2` -> `deferDataFixerOptimize`) | Defers DFU graph construction and optimization until first access directly inside JVM bytecode |
| Entity & block-entity renderer cache (4 targets) | JVM heap (render loop) | `PatchKind.InjectCachedField` adding `marrow$cachedRenderer` on `EntityType` and `BlockEntityType`, plus `PatchKind.ReplaceFieldTable` on `EntityRenderDispatcher.getRenderer` and `BlockEntityRenderDispatcher.getRenderer` (`1.21.1` and `26.1.2` -> `getEntityRendererCached` / `getBlockEntityRendererCached`) | Turns repeated hash-map lookups into a single JIT-inlined cached field read |
| Terrain meshing and batching (2 targets) | Off-heap native memory | Single `PatchKind.HeadVeto` per render layer (`LevelRenderer.renderSectionLayer` `1.21.1` / `ChunkSectionsToRender.renderGroup` `26.1.2`) into `MarrowBridge.onTerrainDraw`, backed by `chunk.BakedModelChunkMesher` + `TerrainRegionArena` | Bulk flat-array meshing and `glMultiDrawElementsBaseVertex` submission amortize one boundary crossing over thousands of quads |
| Lightmap & entity render gating (3 targets) | JVM heap (render loop) | `PatchKind.HeadVeto` on `LightTexture.updateLightTexture` (`1.21.1`), `Lightmap.render` (`26.1.2`), and `EntityRenderDispatcher.shouldRender` (`1.21.1` and `26.1.2`) into `VesselRuntime` (`shouldSkipLightmapUpdate`, `shouldSkipLightmapRender`, `shouldSkipEntityRender`) | Skips redundant lightmap updates and culled entity renders at method entry with zero-alloc fast paths |

## 2. Building declarative MCPT1 patch tables {#vessel-mcpt1}

`packages/core/patch` (Tier 2, depending only on `wire`) defines the `MCPT1` binary IR: `MCPT_MAGIC` (`0x4D43_5054u32`), `MCPT_VERSION` (`1u32`), a `24 B` `MCPT_HEADER_BYTES` header, and fixed `64 B` `MCPT_ENTRY_BYTES` records pointing into a UTF-8 string pool. `PatchSetBuilder.finish` validates every field, sorts entries canonically by `(owner, member, desc, priority)`, rejects conflicting exclusive targets whose `[mc_min, mc_max]` version ranges overlap at the same priority (`PatchError.Conflict`), and seals the table with an IEEE CRC-32 checksum verified by `patch.mcpt_verify`.

| PatchKind | Exclusive? | Effect on target method or class |
|---|---|---|
| HeadHook | No | Invoke helper at method entry before original bytecode runs |
| HeadVeto | No | Invoke helper at method entry and return early when it vetoes execution |
| TailHook | No | Invoke helper immediately before every normal return |
| DeduplicateReturn | No | Canonicalize a non-null return value through the helper |
| ReplaceFieldTable | Yes | Replace a field-backed lookup table inside the target with a compact shared table |
| LazyFieldInit | Yes | Defer eager field initialization until first access via the helper |
| InjectCachedField | Yes | Inject a synthetic cached reference field declared by `member_mojang` and `desc_mojang` |
| RedirectInvoke | Yes | Redirect matching invoke instructions inside the target to the helper |

`patch.vessel_aot_patch_set()` supplies the `34` built-in `MCPT1` targets for `1.21.1` and `26.1.2`. Auxiliary flags such as `PATCH_FLAG_OPTIONAL`, `PATCH_FLAG_STATIC_TARGET`, `PATCH_FLAG_CLIENT_ONLY`, `PATCH_FLAG_SERVER_ONLY`, `PATCH_FLAG_PASS_THIS`, `PATCH_FLAG_PASS_ARGS`, and `PATCH_FLAG_RELOAD_SCOPED` are preserved verbatim in each 64-byte entry.

```blood title=build_mcpt.blood
namespace my_patch_tool

/// Packs Vessel's 34 built-in AOT targets plus one optional custom hook into MCPT1 bytes.
pub fn build_patch_table() -> Vec<u8> fails { patch.PatchError } {
    let b: patch.PatchSetBuilder = patch.PatchSetBuilder.new()
    let builtin: Vec<patch.PatchTarget> = patch.vessel_aot_patch_set()
    patch.PatchSetBuilder.add_all(mut b, builtin.view_of())

    patch.PatchSetBuilder.add(mut b, patch.PatchTarget {
        owner_mojang: "net/minecraft/world/entity/EntityType",
        member_mojang: "marrow_custom_tag",
        desc_mojang: "Ljava/lang/Object;",
        mc_min: wire.MC_1_21_1,
        mc_max: wire.MC_26_1_2,
        priority: 200i16,
        kind: .InjectCachedField,
        helper_class: "com/marrow/bridge/VesselRuntime",
        helper_method: "resolveEntityRenderer",
        helper_desc: "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
        flags: patch.PATCH_FLAG_CLIENT_ONLY | patch.PATCH_FLAG_OPTIONAL,
    })

    let raw: Vec<u8> = patch.PatchSetBuilder.finish(move b)?
    assert patch.mcpt_verify(raw.view_of())
    assert patch.mcpt_count(raw.view_of()) == 35u32
    raw
}
```

## 3. Mapping resolution with MVMAP v1 {#vessel-mvmap}

`MCPT1` always records Mojang internal names (slash-separated, never `.`-separated). At launch, `host-core` translates those canonical names against the embedded `MVMAP` symbol table for the target Minecraft version (`1.7.10`, `1.21.1`, or `26.1.2`) without shipping third-party mapping caches.

Canonical keys separate segments with ASCII TAB (`0x09`), which cannot appear in JVM names or descriptors: `C\t<class>`, `F\t<owner>\t<field>`, and `M\t<owner>\t<method>\t<desc>`. On unobfuscated `26.1.2`, identity flags or direct names keep lookup trivial; on obfuscated `1.21.1` and `1.7.10`, the host resolves both the renamed symbol and its obfuscated descriptor with zero allocation.

```blood title=build_mvmap.blood
namespace my_mapping_tool

/// Builds and verifies a tiny MVMAP v1 lookup table for Minecraft 1.21.1.
pub fn demo_mvmap() -> Vec<u8> fails { mappings.MvmapError } {
    let b: mappings.MvmapBuilder = mappings.MvmapBuilder.new(wire.MC_1_21_1)
    let _ = mappings.MvmapBuilder.add_class(
        mut b,
        "net/minecraft/world/level/block/state/StateHolder",
        "dte",
    )
    let _ = mappings.MvmapBuilder.add_method(
        mut b,
        "net/minecraft/world/level/block/state/StateHolder",
        "populateNeighbours",
        "(Ljava/util/Map;)V",
        "a",
        "(Ljava/util/Map;)V",
    )

    let raw: Vec<u8> = mappings.MvmapBuilder.finish_checked(move b)?
    assert mappings.mvmap_verify(raw.view_of())
    assert mappings.mvmap_find_class(raw.view_of(), "net/minecraft/world/level/block/state/StateHolder") is .Some(_)
    raw
}
```

## 4. Native off-heap terrain meshing {#vessel-terrain}

Once `HeadVeto` on `LevelRenderer.renderSectionLayer` (`1.21.1`) or `ChunkSectionsToRender.renderGroup` (`26.1.2`) hands a frame layer to `MarrowBridge.onTerrainDraw`, everything moves off the Java heap:

:::steps
1. **Mesh snapshots off-heap with BakedModelChunkMesher**

   `chunk.BakedModelChunkMesher` (`chunk.baked_mesher_new` and `BakedModelChunkMesher.mesh_section` in `packages/engine/chunk/baked_mesher.blood`) reads an `18x18x18` `PaddedSection` against a flat CSR `BakedModelTable` and stitched `SpriteRect` table, writing packed vertices and indices into a reusable `BakedSectionMesh`.

2. **Pack 8x4x8 regions into shared VBO/EBO arenas**

   `chunk.RegionOriginTable` and `gpu.TerrainRegionArena` group `256` chunk sections (`8x4x8`) into one contiguous region arena with `3 passes x 7 facing buckets = 21` `RegionBucketDraw` slices per slot. The `TerrainRegionArena` `#version 330 core` vertex shader (`packages/engine/gpu/shaders3d.blood`) pulls each section's origin by slot index instead of issuing per-section uniform updates.

3. **Submit via glMultiDrawElementsBaseVertex or MDI**

   `chunk.MultiDrawBatch` (`counts`, `byte_offsets`, `base_vertices`) feeds `gpu.MdiTerrainPipeline` directly. `MdiBackend.Auto` picks `Indirect43` (`glMultiDrawArraysIndirect` with a triple-buffered `GL_DRAW_INDIRECT_BUFFER`) on GL 4.3+ or `ElementsBaseVertex32` (`sys.SysC.msys_gl_multi_draw_elements_base_vertex`) on GL 3.2 Core and macOS GL 4.1.
:::

## 5. The performance mods {#vessel-mods}

Marrow bundles no performance mods. They live in their own repository, [MarrowMC/vessel](https://github.com/MarrowMC/vessel). To measure any mods folder against vanilla or another loader, fuse it with `marrow fuse --compile <mods-dir> -o perf.clot` and pass it to `marrow bench-ab --run --arms A,B --clot perf.clot --out perf-ab.json`.
