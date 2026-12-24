# Unified Native Renderer Specification: Angelica, Sodium, and Iris Reference

> **Status:** Architecture & Wiring Spec (standalone vanilla `1.7.10`, `1.21.1`, `26.1.2`; inventory snapshot predates the `Tier 0..7` package DAG and unified `host-core` cutover - see `MARROW_ARCHITECTURE.md` and live code for current package tiers, host layout, and `HOOK_*` `40..44` assignments).
> **Scope:** License audit, ranked rendering techniques, clean-room Blood architecture, GL 3.3 Core to 4.6 backend tiers, unified hook surface (`host-core`, superseding legacy `host/agent` and `host/agent17`), and Phase 1 to Phase 3 parity gates.
> **Marrow License:** `MIT` (`LICENSE`). Every non-permissive upstream project listed below is reference-only; Marrow implements its public rendering algorithms from scratch in Blood with zero copied source.
> **Performance mods:** `mods/perf_terrain`, `mods/perf_batch`, `mods/hudcache`, and `mods/entitycull` below live in [MarrowMC/vessel](https://github.com/MarrowMC/vessel), not in this repository.
> **Related Blockers:** `BLK-009` (pure vanilla `1.7.10` standalone host), `BLK-010` (standalone media and benchmarks), `BLK-020` (native performance parity suite and `blood_bench` receipts).
> **Verified Upstream Date:** `2026-12-22` (strictly read-only static inspection via GitHub API and public docs; zero external code executed).

---

## 0. Current Codebase Baseline & Hard Invariants

Marrow runs unmodified vanilla Minecraft with **zero** Forge, NeoForge, Fabric, Quilt, Sodium, Iris, Mixin, ASM, or LWJGL3ify hooks or fallbacks.

### 0.1 Existing vs. Planned Packages

| Path | Status in Repo | Role |
|---|---|---|
| `packages/core/wire` | Exists (Tier 0) | `HostFrame` (`4,096 B`), `ChunkBuf` (`256 KiB`), `EventRing`, `CmdRing`, `HOOK_*` (`0..39` active, `64` slots), `OUT_*`, `MC_1_7_10 = 10710`, `MC_1_21_1 = 12101`, `MC_26_1_2 = 260102`. |
| `packages/engine/sys` | Exists (Tier 2) | `c/gl_dispatch.c` (`2,080` LOC), `c/jni_bridge.c` (Java 8/21 JNI stubs), `c/dynload.c`, `c/mmap_file.c`, `c/ipc_win_posix.c`, `lib.blood`. |
| `packages/engine/chunk` | Exists (Tier 2) | `section.blood` (`ChunkSection`, `PaddedSection` `18x18x18 = 5,832`), `mesher.blood` (`16 B` `ChunkQuad`, culled + greedy), `cull.blood` (frustum-only `cull_sections`), `ctm.blood` (47-tile LUT). |
| `packages/engine/gpu` | Exists (Tier 3) | `lib.blood` (`GpuPipeline`, 6-mip Kawase bloom, program binary cache, `ChunkRenderer` per-section VBO/VAO), `batch3d.blood` (`MeshRenderer`, `BeamRenderer`, `ParticleRenderer`), `shaders3d.blood` (`VSH_CHUNK_QUAD`). |
| `packages/engine/font` | Exists (Tier 3) | Pixel, SDF, and TTF font helpers. |
| [MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream) | Exists in its own repository | First-party shader mod (`Off` plus `30` built-in post-process grading presets with no built-in shadow-map pass, `B` drawer, plus `packages/core/glsl` `.zip` shaderpack runner). |
| `host/src` (`host-core`) | Exists (canonical) | Unified multi-release host: `marrow-bridge-core.jar` (`--release 8`, `java.base` only) + `marrow-agent-core.jar` (`Multi-Release: true`, `--release 8` base + `META-INF/versions/25` FFM overlay), `2,990` JAR-verified `MVMAP` entries (`650` `1.7.10` [`128/188/334`, `70,626 B`] + `1,123` `1.21.1` [`271/221/631`, `138,830 B`] + `1,217` `26.1.2` [`326/241/650`, `203,054 B`], `412,510 B` total, `2,990/2,990` verified against all 3 real Mojang client JARs with `0` JAR errors, `4a361d74`), `34` `MCPT1` targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `c4f3765`), no LOC cap. Supersedes legacy standalone `host/agent` and `host/agent17`. |
| `host/agent` / `host/agent17` | Retired (deleted in `8cb914b`) | Earlier standalone Java 25 (`1.21.1`/`26.1.2`) and Java 8 (`1.7.10`) hosts retired and deleted alongside `host/bridge`, `host/test`, and `host/build.{ps1,sh}` after cutting over to `host-core` (`BLK-023`). Historical `1.7.10` cold-start `10/10` PNG captures passed (`6.16 s`); remaining world-join parity tracked under `BLK-009`. |
| `mods/perf_terrain` | In Vessel | Native terrain renderer mod: section store, async meshing, Tomcc + fog + vertical-clip culling, `8x4x8` region arenas, 7-facing-bucket multi-draw, translucent index sorting. |
| `mods/perf_batch` | In Vessel | GL state elision policy, immediate/Tessellator/entity/BE/item batching, and retained font VBO batching (especially `1.7.10`). |
| `mods/hudcache` | In Vessel | Dirty-tracked offscreen FBO HUD cache with timer + instant state invalidation and open-screen bypass. |
| `mods/entitycull` | In Vessel | Entity, block-entity, item-frame, and leaf culling backed by frustum, fog distance, and the terrain visibility graph. |

### 0.2 Hard Technical Constraints

1. **macOS `GL 4.1 Core` ceiling:** Every mandatory shader compiles as `#version 330 core`. No `layout(binding = N)`, no SSBOs, no compute shaders, no `glClipControl`, and no `glLineWidth(> 1.0)` on the baseline path. `glMultiDrawElementsBaseVertex` is GL 3.2 Core and runs everywhere. `glBufferStorage` (GL 4.4 / `ARB_buffer_storage`) and `glMultiDraw*Indirect` (GL 4.3 / `ARB_multi_draw_indirect`) are optional probed fast paths.
2. **Core VAO ownership:** `GL_ELEMENT_ARRAY_BUFFER_BINDING` lives inside the bound VAO in Core profiles. Always bind a Marrow-owned VAO before binding an EBO.
3. **UBO slot isolation:** Keep Minecraft `1.21.1`/`26.1.2` UBO slots `0..5` untouched. Use `BONE_PALETTE_UBO_SLOT = 6` and `BLOOD_UBO_ALT_SLOT = 7`.
4. **`cdylib` safety:** Never unload a Blood `--cdylib` module (`BLD-001`). Bind with `Arena.global()` (FFM) or process-lifetime JNI load.
5. **Blood hot-path rules:** Zero-allocation hot paths guarded by `@budget(max_heap_allocs: 0)`. No `let mut`, no `/* */`, no `as` casts, no `@derive(Clone)`, explicit `pub`/`priv`, `.len()`, strict DAG `Tier(dep) < Tier(pkg)`.
6. **Current `gl_dispatch.c` gaps:** `gl_dispatch.c` already loads `DrawArraysInstanced`, `DrawElementsInstanced`, `VertexAttribIPointer`, `VertexAttribDivisor`, `DrawBuffers`, `BlitFramebuffer`, and `BindBufferRange`. It does **not** yet load `MultiDrawElementsBaseVertex`, `MultiDrawElementsIndirect`, `MultiDrawArraysIndirect`, `BufferStorage`, `MapBufferRange`, `UnmapBuffer`, `FlushMappedBufferRange`, `CopyBufferSubData`, `FenceSync`, `ClientWaitSync`, `DeleteSync`, or `TexBuffer`.
7. **No Java host LOC cap (updated):** The earlier `host/build.ps1` source LOC guard was removed (replaced by an informational printout). Measure `@budget(max_heap_allocs: 0)`, compiled binary size, and p99 frame time instead, and keep declarative patch targets in `MCPT1` (`packages/core/patch`) executed by unified `host-core`.

---

## 1. Verified Upstream License Table

All licenses below were verified directly against each repository's license files on `2026-12-22`. Root `LGPL-3.0` / `GPL-3.0` files without an explicit "or any later version" clause are recorded as `-only`.

| Project | Upstream Repository / Ref | Verified SPDX / License | Class | Marrow Policy | Nested / Notable Exceptions |
|---|---|---|---|---|---|
| **Angelica** | `GTNewHorizons/Angelica` (`master`, tag `2.2.60`) | `LGPL-3.0-only` | Weak copyleft | Clean-room Blood only. No source copy. | Mixed repo: embeds `Celeritas` (`LGPL-3.0`), `HUDCaching` (`CC-BY-NC-SA-4.0`), Forge `1.12+` snippets (`LGPL-2.1`), `MCPatcher` textures (`CC-BY-SA`). Also credits permissive `MIT` parts (Mesa `util_idalloc`/FFP refs, `Blur`, `LambDynamicLights`, `Reese's Sodium Options`, `defold-sharp-sprite`) and `Apache-2.0` (FRAPI/Indigo). |
| **Celeritas** | `git.taumc.org/embeddedt/celeritas` (`stonecutter`); pinned in Angelica as `2.6.4-GTNH` | `LGPL-3.0-only` | Weak copyleft | Clean-room Blood only. No source copy. | Fork of Embeddium (Sodium `<= 0.5.11`) and Oculus/Iris. Options UI snippets from `Reese's Sodium Options` are `MIT`. |
| **Sodium** | `CaffeineMC/sodium` (`1.21.1/stable`, `26.1.2/stable`, `dev`, `1.20.1/stable-0.5`, latest `mc26.4-0.9.4`) | `PolyForm-Shield-1.0.0` | Source-available (non-OSI, noncompete) | Clean-room Blood only. Never copy or derive from source. | Explicit noncompete clause forbids competing products (even free). Older `1.20.1/stable` (`<= 0.5.11`) is `LGPL-3.0-only` (`COPYING.LESSER`), still copyleft and clean-room only for Marrow. |
| **Iris** | `IrisShaders/Iris` (`1.21.1`, `26.1`, `26.3-new`) | `LGPL-3.0-only` | Weak copyleft | Clean-room Blood only. No source copy. | `LICENSE-DEPENDENCIES` on both `1.21.1` and `26.1` warns that `glsl-transformer` is `AGPL-3.0`. Marrow must write its own clean-room GLSL patcher in Blood. |
| **ArchaicFix** | `embeddedt/ArchaicFix` (`main`) | `LGPL-3.0-only` (`COPYING`) | Weak copyleft | Clean-room Blood only. No source copy. | `LICENSE.md` states the occlusion module (from CoFHTweaks / MC `1.8`) is **not** under `LGPL-3.0`; `zone.rong.loliasm` and `ca.fxco` classes are `LGPL-2.1`. |
| **NotFine** | `jss2a98aj/NotFine` (`master`) | `LGPL-3.0-only` (`LICENSE.txt`) | Weak copyleft | Clean-room Blood only. No source copy. | Wraps original MCPatcher (`MIT`) with `LGPL-3.0` changes by `mist475`, plus `CC-BY-SA-4.0` under `assets/minecraft/mcpatcher/`. |
| **HUDCaching** | `Moulberry/MCHUDCaching` (`LICENSE`); Angelica backport (`LICENSE-HUDCaching.md`, from `Sk1erLLC/Patcher`) | `CC-BY-NC-3.0` (Moulberry) / `CC-BY-NC-SA-4.0` (Angelica backport) | Non-commercial CC (non-OSI) | Clean-room Blood only. Never copy source. | Both prohibit commercial use; Angelica's copy also requires ShareAlike. |
| **FerriteCore** | `malte0811/FerriteCore` (`26.1`) | `MIT` | Permissive | **Direct 1:1 port allowed.** Keep license + copyright (`malte0811`). | Clean single `MIT` `LICENSE`. |
| **BadOptimizations** | `imthosea/BadOptimizations` (`main`) | `ISC` | Permissive | **Direct 1:1 port allowed.** Keep license + copyright (`Thosea`). | Clean single `ISC` `LICENSE`. |
| **Dynamic FPS** | `LostLuma/Dynamic-FPS` (`main`) | `MIT` | Permissive | **Direct 1:1 port allowed.** Keep license + copyright (`Julian Dunskus`). | Clean single `MIT` `LICENSE`. |
| **MoreCulling** | `FxMorin/MoreCulling` (`master`) | `GPL-3.0-only` (`LICENSE`, `gradle.properties`) | Strong copyleft | Clean-room Blood only. No source copy. | Strong copyleft incompatible with `MIT` inclusion. |
| **C2ME** | `RelativityMC/C2ME-fabric` (`dev/26.4.1`, default) | `LGPL-3.0-only` + `All Rights Reserved` (`LICENSE.md`) | Weak copyleft + proprietary | Clean-room Blood only for current code. | Relicensed `2026-11-11` (`LGPL-3.0-only`), and `c2me-opts-accel-opencl/` is proprietary `All Rights Reserved`. Older `dev/26.1.0` `LICENSE` was `MIT`. `RelativityMC/C2ME-neoforge` root `LICENSE` is `MIT` only for its patch wrapper; it pulls `C2ME-fabric` as a submodule. Never use current `C2ME-fabric` source; if porting pre-relicense `MIT` pieces, pin strictly to a verified commit before `2026-11-11` and exclude `c2me-opts-accel-opencl/`. |

### 1.1 Clean-Room Engineering Rule

- **Permissive (`MIT`, `ISC`, `Apache-2.0`, `BSD`, `CC0`, `Unlicense`):** Direct 1:1 port is allowed after checking every file header for nested non-permissive code. Retain upstream `LICENSE` and copyright notice, and label the port as an unofficial Marrow port.
- **Copyleft, source-available, non-commercial, or ARR:** Only public high-level algorithms, math, OpenGL/GLSL contracts, and benchmark behavior may be specified here. Never paste, translate line-by-line, or read non-permissive source while writing Blood implementations.

---

## 2. Ranked Rendering Techniques (by Expected Real FPS Gain)

Ranks reflect real-world frame-time impact on vanilla Minecraft at `rd = 12` to `24` (CPU-bound main thread and GPU bandwidth). **All gain ranges are expected architectural ranges, not measured Marrow receipts.** Measured numbers remain `pending` until captured in `tests/bench/receipts/`.

### 2.1 Summary Ranking

| Rank | Subsystem | Target Modules | Expected Gain (`1.7.10`) | Expected Gain (`1.21.1` / `26.1.2`) | Primary Bottleneck Removed |
|---|---|---|---|---|---|
| 1 | Chunk meshing, `8x4x8` arenas, 7-facing buckets, compact vertices, MDEBV/MDI, async `PaddedSection` pool | `packages/engine/chunk`, `packages/engine/gpu`, `mods/perf_terrain` | Very high (`3x-8x` vs vanilla `1.7.10`) | Very high (`2.5x-5x` vs vanilla `1.21.1`/`26.1.2`) | Per-section draw calls, display lists, fat `32 B` vertices, 50% back-facing quads, main-thread meshing stalls, translucent re-mesh on look. |
| 2 | Tomcc BFS visibility graph + fog + vertical-clip culling | `packages/engine/chunk/cull.blood`, `mods/perf_terrain` | Very high (`1.5x-3x`, huge underground) | High (`1.3x-2.2x`, faster native traversal vs Java) | Occluded sections behind hills/caves, beyond fog cutoff, or above/below occupied Y bounds. |
| 3 | Iris-style shader pipeline (shadow frustum culling, packed `colortex`, lazy ping-pong, unified pass graph, LOD hook) | `packages/engine/gpu` | High with shaders (`2x-4x` vs naive shaders) | High with shaders (`2x-4x` vs naive shaders) | Full-scene shadow pass, redundant MRT clears/bandwidth, idle ping-pong VRAM, unpruned empty passes. |
| 4 | GL state elision (`GLStateManager`) + CoW stacks + lazy commit | `packages/engine/sys/c/gl_dispatch.c`, `packages/engine/gpu`, `mods/perf_batch` | Very high (`1.4x-2.5x` vs vanilla `1.7.10`) | Moderate (`1.05x-1.25x`) | Redundant `glBind*`/`glEnable*`, `glGet*` pipeline stalls in `msys_gl_save_state`, legacy GL 1.x/2.x matrix/attrib churn. |
| 5 | DirectTessellator, immediate batching & retained FontRenderer VBO | `packages/engine/gpu`, `packages/engine/font`, `mods/perf_batch` | High (`1.3x-2.0x` on text/entities/GUIs) | Moderate (`1.1x-1.4x` in entity/text-heavy scenes) | `glCallList` stalls, per-frame Java `int[]` `Tessellator` churn, 1-draw-per-glyph/entity/BE calls. |
| 6 | HUDCaching dirty offscreen FBO | `packages/engine/gpu`, `mods/hudcache` | Moderate to high (`1.1x-1.8x` in heavy modded HUDs; `1.02x-1.15x` vanilla) | Low to moderate (`1.02x-1.2x`, higher with F3/mod overlays) | Re-tessellating static HUD widgets and text every frame. |
| 7 | Entity, block-entity, item-frame & leaf culling | `mods/entitycull` | Moderate (`1.1x-1.6x` near bases/forests) | Moderate (`1.1x-1.5x` near bases/forests) | Hidden mobs, chests/signs, item frames, and interior leaf faces in occluded sections. |

---

### 2.2 Rank 1: Chunk Meshing, `8x4x8` Region Arenas & 7-Facing-Bucket Culling

**Reference design:** Sodium (`CompactChunkVertex` `20 B` stride, `RenderRegion` `8x4x8 = 256` sections, `ModelQuadFacing` 7 buckets, `GL32C.nglMultiDrawElementsBaseVertex`, persistent-mapped staging ring, split translucent index sorting) and Angelica/Celeritas (threaded chunk building, `MultiDrawMode` auto-selection of indirect on AMD Mesa).

**Current Marrow gap:** `ChunkRenderer` (`packages/engine/gpu/batch3d.blood`) allocates **one VBO and one VAO per section** and calls `msys_gl_draw_chunk_quads` per section on the main thread. There is no region arena, no 7-facing bucketing, no multi-draw, no translucent index-only sorting, and no async worker pool.

#### A. Compact Quantized Vertex & Quad Formats

Vanilla Minecraft emits `32 B`/vertex (`128 B`/quad). Sodium `1.21.1` and `26.1.2` emit `20 B`/vertex (`80 B`/quad). Marrow uses a tiered layout keyed by geometry and shader complexity:

| Format | Size / Vertex | Size / Quad | Use Case | Exact Bit Layout (LSB to MSB) |
|---|---|---|---|---|
| `ChunkQuad` (existing) | `4 B` | `16 B` | Axis-aligned cubic terrain drawn as 4-vertex `GL_TRIANGLE_STRIP` instances or vertex-pulled (Tier 2 indirect / GPU-culled path). | `w0`: `[x:5 \| y:5 \| z:5 \| face:3 \| w:5 \| h:5 \| flip_ao:1 \| layer:2 \| emissive:1]`; `tex_id: u16`; `ao_bits: u8`; `light_sky: u8`; `light_blk: u32`; `tint_rgba: u32`. |
| `ChunkVert8` (new) | `8 B` | `32 B` | Indexed opaque/cutout axis-aligned terrain in `8x4x8` regions (`<= 4,096` sprites). Zero per-section uniform. Supports greedy quads by projecting `(x, y, z)` onto `FACE_U`/`FACE_V`. | `w0`: `[rx:8 \| ry:7 \| rz:8 \| face:3 \| ao:2 \| sky:4]` (`32 b`, region-local `0..=128`, `0..=64`, `0..=128`). `w1`: `[tex_id:12 \| blk:4 \| tint_rgb565:16]` (`32 b`). |
| `ChunkVert12` (new) | `12 B` | `48 B` | General non-cubic `UNASSIGNED` quads (stairs, slabs, fences, foliage, rotated JSON models) and modpacks exceeding `4,096` sprites. | `w0`: `[xq:10 \| yq:10 \| zq:10 \| ao:2]` (`32 b`, `q = round((p + 8.0) * 32.0)`, exact `1/32` block over `[-8.0, 23.96875]`, so every `1/16` MC texel is exact). `w1`: `[u:16 \| v:16]` (`32 b`, `unorm16` atlas UV, supports up to `16384x16384` atlases). `w2`: `[section_idx:8 \| sky:4 \| blk:4 \| tint_rgb565:16]` (`32 b`, directional shade baked into tint). |
| `ChunkVert16` (new, shader tier) | `16 B` | `64 B` | Active only when a PBR/OptiFine shaderpack needs per-vertex material IDs and explicit normals. | `ChunkVert12` (`w0..w2`) + `w3`: `[mat_hint_id:12 \| oct_norm:16 \| flags:4]` (`32 b`, tangent sign + `mc_midTexCoord` offset flag). |

Notes:
- Pack `ChunkVert8` and `ChunkVert12` as `@repr(C) @derive(Copy, Eq)` in `packages/engine/chunk`.
- Compute region origin relative to `HostFrame.cam_pos` in `f64` on CPU (`rel = region_origin - cam_pos`), pass as one `vec3` uniform per region draw, preventing `f32` jitter past `100,000` blocks.
- Keep `ChunkVert8` directional face shade in a shader constant array `FACE_SHADE[6] = {0.6, 1.0, 0.8, 0.8, 0.6, 0.6}`.
- Rotate a quad's 4 emitted vertices by 1 slot (`c1, c2, c3, c0`) whenever `should_flip_ao` is true so the shared static quad index buffer needs no `flip_ao` bit in `ChunkVert8`/`ChunkVert12`.
- Modpacks with `> 4,096` terrain sprites (such as GTNH) route overflow `tex_id >= 4096` straight to `ChunkVert12` automatically.

#### B. `8x4x8` Region Arenas & Free-List Suballocator

- Group sections into `8 x 4 x 8 = 256` section regions (`region_x = sx >> 3`, `region_y = sy >> 2`, `region_z = sz >> 3`, `section_idx = ((sy & 3) << 6) | ((sz & 7) << 3) | (sx & 7)`).
- Each active region owns one GPU vertex buffer arena per active format/pass (`opaque_vbo`, `translucent_vbo`) plus one translucent index arena (`translucent_ebo`).
- Track allocations with a sorted coalescing free-list of `(offset_quads: u32, count_quads: u32)` segments on CPU (grow by doubling with a minimum chunk of `64 KiB` and copy via `glCopyBufferSubData`; compact when fragmentation exceeds `35%`).
- Drop a region's arenas immediately when its resident section count reaches `0`.
- At `rd = 12` (`~25 x 24 x 25` sections), most visible terrain fits into `~12-28` regions, cutting steady-state terrain draw calls from `~1,500-4,000` down to **`~12-60` multi-draw calls per frame**.

#### C. 7-Facing-Bucket Culling

- Every `(section, pass)` stores 7 contiguous quad slices: `POS_X (0)`, `NEG_X (1)`, `POS_Y (2)`, `NEG_Y (3)`, `POS_Z (4)`, `NEG_Z (5)`, and `UNASSIGNED (6)`.
- Store `bucket_offset: [u32; 7]` and `bucket_count: [u16; 7]` per `(section, pass)` inside a flat SoA `SectionDrawMeta` array (`@budget(max_heap_allocs: 0)` traversal).
- During frame draw-list assembly, compute the 7-bit mask from camera position `(cx, cy, cz)` against the section AABB `[x0, x0 + 16] x [y0, y0 + 16] x [z0, z0 + 16]`:
  - `bit 0 (POS_X)` if `cx > x0`, `bit 1 (NEG_X)` if `cx < x0 + 16`
  - `bit 2 (POS_Y)` if `cy > y0`, `bit 3 (NEG_Y)` if `cy < y0 + 16`
  - `bit 4 (POS_Z)` if `cz > z0`, `bit 5 (NEG_Z)` if `cz < z0 + 16`
  - `bit 6 (UNASSIGNED)` always `1` (if non-empty)
- Coalesce adjacent non-empty visible buckets into a single `(count, base_vertex)` range before pushing to the multi-draw batch. Order the 7 buckets `[POS_X, POS_Y, POS_Z, UNASSIGNED, NEG_X, NEG_Y, NEG_Z]` or emit in fixed order; whenever two consecutive visible buckets touch, merge their counts to cut draw-command count.
- **Shadow pass:** Replace the point-camera AABB test with the directional light vector (`dot(normal, shadow_light_dir) > 0` plus `UNASSIGNED`) so only light-facing (or back-facing, matching pack front/back bias) buckets submit.

#### D. Three-Tier Upload & Multi-Draw Backend (`packages/engine/sys` + `gpu`)

Solid and cutout passes share **one global immutable static quad index buffer** (`[0, 1, 2, 2, 3, 0, 4, 5, 6, ...]` for up to `16,384` quads per draw slice using `u16` indices = `192 KiB` total, or `u32` fallback if a merged slice exceeds `16,384` quads). Because `baseVertex` offsets every section slice, solid/cutout uploads pay **`0 B`** of index bandwidth.

| Tier | Required GL Capability | Staging Upload Path | Draw Call | Primary Platforms |
|---|---|---|---|---|
| **Tier 0 (Baseline)** | `GL 3.2/3.3 Core` | 3-frame ring of mutable staging buffers (`glMapBufferRange` with `WRITE \| UNSYNCHRONIZED \| INVALIDATE_RANGE`, fallback `glBufferSubData`) -> `glCopyBufferSubData` into arena + `glFenceSync`. | `glMultiDrawElementsBaseVertex` | macOS `GL 4.1 Core`, older Intel/OpenGL 3.3 GPUs, RenderDoc fallback. |
| **Tier 1 (Persistent)** | `GL 4.4` or `GL_ARB_buffer_storage` | `16 MiB` persistent mapped staging ring (`glBufferStorage` with `MAP_WRITE \| MAP_PERSISTENT`, flushed via `glFlushMappedBufferRange`, `GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT` only if non-coherent) -> `glCopyBufferSubData` + non-blocking `glClientWaitSync(..., 0)` fence reclamation. | `glMultiDrawElementsBaseVertex` | Windows/Linux NVIDIA and Intel GPUs. |
| **Tier 2 (Indirect)** | `GL 4.3` or `GL_ARB_multi_draw_indirect` | Same as Tier 1 (plus small per-frame `DrawElementsIndirectCommand` / `DrawArraysIndirectCommand` ring). | `glMultiDrawElementsIndirect` (or `glMultiDrawArraysIndirect` for `ChunkQuad` vertex-pulling). | Auto-enabled on AMD Mesa (where indirect beats client-pointer multi-draw) and future GPU-driven culling. |

Always clamp `glMultiDrawElementsBaseVertex` upload and copy work to a per-frame budget (`2.0 ms` default, measured via `msys_gl_timer` or monotonic CPU clock; at least `1` high-priority player-adjacent section per frame to avoid pop-in on block break).

#### E. Translucent Index-Only Camera-Sector Re-Sorting (Zero Re-Mesh on Look)

- During meshing, emit translucent quads (water, ice, stained glass) into `translucent_vbo` **once** and store a compact CPU-side `TranslucentSortData` record per section:
  - `mode: SortMode`:
    - `None` (`0` or `1` translucent quad).
    - `StaticNormal` (all translucent quads share a single normal direction, e.g. a flat ocean sheet, and do not interleave): emit a static order once at mesh time; never re-sort.
    - `DynamicSector` (multi-normal or layered stained glass/water): keep `center_q: [i16; 3]` (section-local `1/16` block units) per quad and `last_sector: [i8; 3]`.
- Quantize `(cam_pos - section_origin)` into discrete **camera sectors** (e.g. `1`-block grid inside `radius <= 2` sections, `2`-block grid inside `3..4`, `4`-block grid beyond `4`).
- **Zero re-sort and zero re-mesh on camera look:** Quads sort by squared distance from camera **position**, independent of yaw/pitch. Rotating the mouse never triggers sorting.
- When `current_sector != last_sector`, queue an index-only sort task (radix sort on `u32` quantized squared distance using `16`-bit local vertex indices, `12 B`/quad, since a single `16x16x16` section has at most `12,288` interior faces = `49,152 <= 65,535` vertices; fall back to `u32` indices only if modded geometry exceeds `16,383` translucent quads). Upload **only** the sorted index bytes into `translucent_ebo` via the staging ring.
- Sort visible regions back-to-front, and sections within each region back-to-front, before issuing the translucent multi-draw.

#### F. Lock-Free Async Native Worker Pool & `PaddedSection` Snapshot

- **Main thread only touches OpenGL and Minecraft objects.**
- On chunk load (`HOOK_CHUNK_LOAD`) or block/light edit (`HOOK_CHUNK_DIRTY`), `host` copies raw section block states and 4-bit block/sky light nibbles into `ChunkBuf` (`HF_MAIN_CHUNK_BUF_ADDR`, `256 KiB` per batch).
- `mods/perf_terrain` builds an immutable `18x18x18` `PaddedSection` snapshot (already defined in `packages/engine/chunk/section.blood`: `5,832` `u16` states + `5,832` block light + `5,832` sky light = `23,328 B` per snapshot) from a pre-allocated slab pool (`0` heap allocations after warmup). Attach a monotonic `generation: u32` per section coordinate so stale results are dropped on arrival.
- **Worker pool (`packages/engine/sys`):** Spawn `clamp(cpu_cores - 2, 1, 8)` native OS threads (`_beginthreadex` / `pthread_create`). Each worker calls `blood_thread_enter()` once at start and `blood_thread_leave()` on shutdown (per `MARROW_ARCHITECTURE.md` Section 2.3).
- **Queues:**
  - Two-priority work-stealing or MPSC job queues: `High` (player block edits, sections within `<= 2` chunks of camera, urgent translucent re-sort) and `Normal` (newly streamed chunks, distant re-sorts).
  - Per-worker lock-free SPSC completed-result ring back to the main thread (`MeshResult`: packed `ChunkVert8`/`ChunkVert12` bytes, bucket counts, `u64` 6x6 visibility matrix, `TranslucentSortData`, `generation`).
- **Pre-cached `BlockRenderInfo` table:** Populate a flat dense array indexed by `u16` block state ID (`16 B` each; built once on `HOOK_INIT` / `HOOK_RESOURCE_RELOAD`) so workers read opacity, full-cube, cull-self, render layer, CTM group, and base `tex_id` with zero Java calls and zero locking.
- **Immediate edit option:** For the section containing a player-broken or player-placed block, run a fast synchronous rebuild (or pin to highest-priority slot drained same frame with a `0.8 ms` wait) so the player never sees a 1-frame hole when breaking blocks.

---

### 2.3 Rank 2: Tomcc BFS Visibility Graph + Fog + Vertical-Clip Culling

**Reference design:** Tommaso Checchi's public 2014 chunk visibility graph algorithm (MCPE / Tomcc), as refined in Sodium (`OcclusionCuller`, `VisibilityEncoding`, `GraphDirectionSet`) and Angelica (`Celeritas`).

- **Per-section visibility matrix (`u64`, 64 bits):** During async meshing of each `PaddedSection`, run a fast 3D flood-fill (`4,096` bits = `64 x u64` visited bitset, fixed stack on worker scratch, `0` heap allocs) across non-opaque voxels. If a connected component touches faces `A` and `B` (`A, B in 0..6`), set bit `(A * 6 + B)` and `(B * 6 + A)` in `vis_mask: u64`. All-air sections store `0xFFFFFFFFF` (`36` bits set); all-opaque sections store `0`.
- **Single-frame BFS (`packages/engine/chunk/cull.blood`, `@budget(max_heap_allocs: 0)`):**
  - Start at the camera's section `(cam_sx, cam_sy, cam_sz)` (or clamp to the nearest `[min_sy, max_sy]` slice if the camera is above the build height or below the void, seeding all valid frustum-visible boundary sections).
  - Track `visited` in a flat wrapped grid bitset sized to `(2 * rd + 3)^2 * section_height` (fits inside `~4 KiB` of L1 cache).
  - Carry two 6-bit direction masks per queued node:
    - `entered_from: u8` (direction we stepped in from, so we never step backward along an axis).
    - `allowed_dirs: u8` (restricts traversal to monotonic directions away from the origin section, preventing U-turns around occluding walls).
  - When stepping from node `u` across face `d` into neighbor `v`:
    1. **Outward monotonicity:** Require `(u.allowed_dirs & (1 << d)) != 0` (and once traversal moves outward on an axis, clear the opposite axis bit).
    2. **Vertical clip:** Skip `v` immediately if `v.sy < column.min_non_empty_sy` or `v.sy > column.max_non_empty_sy` (tracked per `(cx, cz)` chunk column on load/edit) **and** no path above/below can re-enter non-empty terrain toward the frustum. For completely empty columns above max height, traverse using the empty-section fast path or clip directly to `[world_min_sy, world_max_non_empty_sy]`.
    3. **Fog distance cull:** Reject `v` if `max_horiz_dist^2(v, cam) > (fog_end + 16.0)^2` (cylindrical fog, matching vanilla `1.18+` / `26.1.2`) or spherical `dist^2 > (fog_end + 24.0)^2` (matching `1.7.10` and Nether/blindness fog). Always use the smaller of `render_distance * 16` and `fog_end` when opaque fog is active.
    4. **Frustum test:** Run `section_in_frustum` (existing `f64`-offset AABB vs 6-plane test in `cull.blood`, reading `OFF_FRUSTUM_PLANES` at `0x300`).
    5. **Graph edge check:** Require `(u.vis_mask >> (opposite(u.entered_from) * 6 + d)) & 1 != 0`.
  - **Dirty-camera caching:** Skip the entire BFS and reuse the previous frame's `VisibleSectionList` when `cam_pos`, `cam_yaw`, `cam_pitch`, `fov`, `fog_end`, and the loaded-section revision are all unchanged (cuts idle traversal to `0 ns`).
  - **BFS order reuse:** Because BFS visits sections in roughly front-to-back Manhattan order, emit solid/cutout commands directly in BFS order (maximizing GPU early-Z rejection) and emit translucent sections in **reverse** BFS order (then exact distance-squared tie-break per region).

---

### 2.4 Rank 3: Iris-Style Shader-Pipeline Wins (`packages/engine/gpu`)

**Reference design:** Iris (`1.21.1` and `26.1` `pipeline/`, `shadows/frustum/`, `targets/`, `compat/dh/`, `IrisLimits`) and Angelica's Iris backport.

Note on license safety: Iris `LICENSE-DEPENDENCIES` flags `glsl-transformer` as `AGPL-3.0`. Marrow implements a **small, clean-room GLSL preprocessor and directive/patcher in Blood** (handling `#include`, `#define`, `const int colortexNFormat`, `RENDERTARGETS:`, `DRAWBUFFERS:`, and `gl_ModelViewMatrix` -> `BloodUbo` remapping) rather than depending on `glsl-transformer`.

#### A. Shadow-Caster Frustum Culling

Naive shader mods render every loaded chunk inside `shadowDistance` into the shadow map (`4x` more geometry than the main view). Marrow exposes four clean-room cull modes (matching OptiFine/Iris shaderpack semantics):

| Mode | Algorithm | When Used |
|---|---|---|
| `Distance` | Axis-aligned box / sphere around camera of radius `shadowDistance`. | Fallback when a pack explicitly requests `shadowFrustumCulling = false`. |
| `Advanced` (default) | Build a **convex shadow-caster hull** from the camera frustum's 6 outward-facing planes `n_i` and the unit vector `L = shadowLightDirWorld` pointing toward the sun/moon: drop planes facing toward the light (`dot(n_i, L) > 0`, since casters sit upstream on the `+L` side), keep planes facing away (`dot(n_i, L) <= 0`), and extrude silhouette edges (shared by one kept and one dropped plane) along `+L` to form outward-facing side planes. Intersect with the `shadowDistance` box. Only a section whose AABB passes all hull planes can cast a shadow into the camera view. | Default for all standard shaderpacks. Cuts shadow draw geometry by `50%-75%` when looking away from or perpendicular to the sun. |
| `SafeZone` | `Advanced` hull unioned with a small player-centered box (`shadowDistance * 0.25` or `16-32` blocks) so nearby shadows on off-screen specular/SSR surfaces do not pop. | Packs declaring `shadowCulling = safe_zone` or SSR reflections. |
| `Disabled` (`CullEverything`) | Skip the shadow pass entirely when the active pack has no `shadow.vsh`/`shadow.fsh`, `shadowMapResolution == 0`, or the dimension disables shadows (e.g. Nether without `shadowNether`). (Iris `ShadowCullState.DEFAULT` maps to `Advanced` here unless a pack overrides it.) | Zero shadow-pass cost when unused. |

Use the exact same `8x4x8` region arenas and 7-facing buckets for the shadow pass, testing against the shadow-caster hull and light-facing bucket mask (no duplicate vertex buffers!). Maintain a separate `ShadowVisibleList` cached while camera, sun direction (quantized to `0.001` rad), and section revision stay unchanged.

#### B. Packed Deferred `colortex` Layout

- Default Marrow Tier B `Bloodstream` G-buffer uses **only 3 color attachments + 2 depth textures** (well inside `GL 3.3 Core`'s guaranteed `GL_MAX_DRAW_BUFFERS >= 8`):
  - `colortex0` (`GL_R11F_G11F_B10F` or `GL_RGBA16F`): albedo (or lit HDR color for forward/translucent).
  - `colortex1` (`GL_RGBA8` or `GL_RGB10_A2`): octahedral world normal (`10+10` or `8+8`), `ao`, material flags.
  - `colortex2` (`GL_RGBA8`): `block_light`, `sky_light`, `roughness`, `metallic` (unpacked from `uMatLut` `16 B` `MaterialHint` per `WAVE5_RENDER_AUDIO.md` Section 5).
  - `depthtex0` (`GL_DEPTH_COMPONENT24` / `32F`): all geometry (including translucent).
  - `depthtex1`: copied from `depthtex0` once right before the translucent pass (only if read by the active pack).
  - `depthtex2`: copied before hand pass (only if read by the active pack).
- For third-party OptiFine-format shaderpacks, support up to **`16`** logical `colortex` slots on `1.21.1`/`1.7.10` (`GL_MAX_COLOR_ATTACHMENTS` permitting; note `GL 3.3` guarantees `8` simultaneous MRT writes per pass via `RENDERTARGETS:` / `DRAWBUFFERS:`) and **`32`** logical slots for `26.1.2` packs (matching `IrisLimits.MAX_COLOR_BUFFERS` = `16` on `1.21.1`, `32` on `26.1`).

#### C. Lazy Ping-Pong Buffer Allocation

Every logical `colortexN` has a `main` texture and an optional `alt` (flip) texture. Never allocate all `16 x 2 = 32` (or `32 x 2 = 64`) full-resolution textures upfront:

1. **Static pass-graph scan** at shaderpack load/compile time: collect `read_mask: u32`, `write_mask: u32`, and `flip_mask: u32` across all active programs.
2. **Allocate `main[N]`** only if bit `N` is in `read_mask | write_mask` (except `colortex0`, always allocated).
3. **Allocate `alt[N]`** only if `colortexN` is written by pass `P` while pass `P` (or a later pass before `P` flips) also reads the previous contents of `colortexN`, **and** `flip_mask` has bit `N` set (respecting `colortexN.flip = false` directives).
4. **Alias `ClearPass`es:** Skip `glClearBufferfv` on any target with `colortexN.clear = false` or completely overwritten by a fullscreen pass with no blending.
5. **Compute exact VRAM savings:** At `3440x1440` `RGBA16F` (`37.8 MiB` per texture), keeping 3 active textures instead of eager `16 x 2` (`29` skipped) saves **`1.07 GiB`**, and vs eager `32 x 2` (`61` skipped) saves **`2.25 GiB`**.

#### D. Unified OptiFine Shaderpack Pass Graph

Compile the active pack's stage list once at load into a flat linear array of `PassNode` entries (`0` per-frame graph traversal or allocation):

1. `begin` compute/prep (Tier 2 GL 4.3+ only; skipped on GL 3.3/4.1).
2. `shadow` (if present) -> `shadowcomp`..`shadowcomp15`.
3. `prepare`..`prepare15` (pre-gbuffer fullscreen passes).
4. `gbuffers_skybasic`, `gbuffers_skytextured`, `gbuffers_clouds`, `gbuffers_terrain`, `gbuffers_textured`, `gbuffers_damagedblock`, `gbuffers_block`, `gbuffers_beaconbeam`, `gbuffers_entities`, `gbuffers_armor_glint`, `gbuffers_weather` (fall back along the canonical OptiFine inheritance chain when omitted; skip FBO rebind if `RENDERTARGETS` equals the previous pass).
5. `depthtex1` blit (only if referenced).
6. `deferred`..`deferred99` (opaque screen-space lighting, SSAO, sky).
7. `gbuffers_water` (translucent terrain) + `gbuffers_textured_lit` / particles.
8. `depthtex2` blit (only if referenced) -> `gbuffers_hand` / `gbuffers_hand_water`.
9. `composite`..`composite99` (volumetrics, SSR, bloom, TAA).
10. `final` (tonemap + dither -> host `main_fbo_id` or `gpu.wrap_fbo`).

Each `PassNode` caches: compiled `program: u32`, cached `fbo: u32` (keyed by exact `(color_tex_ids[0..8], depth_tex_id)`), `flip_after_mask: u32`, `clear_mask: u32`, `mipmap_mask: u32` (generate mipmaps only on textures whose sampler uses mip filtering), and `size_scale: [f32; 2]` (supports `size.compositeN = 0.5 0.5` half-res passes).

#### E. Distant-LOD Integration Hook

Expose one loader-free, mod-agnostic distant-LOD contract (compatible with native Marrow LOD mods without coupling to Distant Horizons or Iris):

- Reserve optional `HostFrame` handles for `lod_depth_tex0: u32` (all LOD), `lod_depth_tex1: u32` (opaque LOD), and `lod_far_plane: f32` (stored in unused `HostFrame` padding `0x0D8..0x0E7`).
- Dispatch `HOOK_WORLD_LOD_OPAQUE` (after `gbuffers_terrain`, before `deferred`, with a dedicated LOD projection matrix starting at `near = max(16.0, fog_near * 0.5)` and `far = lod_far_plane` to preserve 24-bit depth precision).
- Dispatch `HOOK_WORLD_LOD_TRANSLUCENT` (after `deferred`, before `gbuffers_water`).
- When no LOD mod claims those hooks (`active_hooks_mask` bit is `0`), `MarrowBridge` skips them in 1 branch (`0` extra FBOs, `0` extra depth clears).

---

### 2.5 Rank 4: `GLStateManager` (Full GL State Elision)

**Reference design:** Angelica's `glsm` module (`GLStateManager`, `GLSMBlend`, `GLSMDepthStencilAlpha`, `GLSMFramebuffer`, `GLSMMatrices`, `GLSMPrograms`, `GLSMTextures`, `GLSMLighting`, `GLSMFog`, `GLSMTexEnvGen`, `CowStateStack`, and `glsm/ffp` fixed-function emulation).

**Current Marrow problem:** `msys_gl_save_state()` in `packages/engine/sys/c/gl_dispatch.c` calls `glGetIntegerv`, `glGetIntegeri_v`, `glGetInteger64i_v`, `glIsEnabled`, and `glGetBooleanv` roughly `50+` times per hook entry to protect Minecraft's state. On NVIDIA/AMD drivers, `glGet*` forces pipeline/thread synchronization on the driver worker thread, especially inside `1.7.10` where `HOOK_WORLD_RENDER_INSTANCED`, `HOOK_WORLD_POST`, and `HOOK_HUD_2D` fire every frame.

#### Design (`MsysGlCache` in `packages/engine/sys/c/gl_dispatch.c`)

1. **Core GL 3.3+ shadow state (`1.7.10`, `1.21.1`, `26.1.2`):**
   - `program: u32`, `vao: u32`, `draw_fbo: u32`, `read_fbo: u32`, `array_buf: u32`, `pixel_unpack_buf: u32`
   - `active_unit: u8`, `tex2d: [u32; 32]`, `sampler: [u32; 32]`, `tex_dirty: u32`
   - `ubo_buf: [u32; 8]`, `ubo_off: [u64; 8]`, `ubo_size: [u64; 8]`, `ubo_dirty: u8`
   - `viewport: [i32; 4]`, `scissor: [i32; 4]`, `enable_bits: u32` (`DEPTH_TEST`, `CULL_FACE`, `BLEND`, `SCISSOR_TEST`, `FRAMEBUFFER_SRGB`, `STENCIL_TEST`, `POLYGON_OFFSET_FILL`, `ALPHA_TEST` compat)
   - `blend_src_rgb`, `blend_dst_rgb`, `blend_src_a`, `blend_dst_a`, `blend_eq_rgb`, `blend_eq_a`
   - `depth_func`, `depth_mask`, `cull_mode`, `color_mask: u8`, `polygon_offset: [f32; 2]`
   - `dirty_mask: u32`: bit per state group.
2. **Legacy GL 1.x/2.x shadow state (`1.7.10` only, gated by `!HOST_FLAG_CORE_GL`):**
   - Matrix stacks (`MODELVIEW` depth `32`, `PROJECTION` depth `8`, `TEXTURE` depth `4` per unit `0..1`, `COLOR` depth `2`) as flat `[f32; 16]` arrays with **lazy upload** (`glLoadMatrixf` only when a draw occurs with `matrix_dirty != 0`, collapsing sequences of `glPushMatrix`/`glTranslatef`/`glPopMatrix` with zero driver calls).
   - Alpha test (`alpha_func`, `alpha_ref`), fog (`fog_mode`, `fog_density`, `fog_start`, `fog_end`, `fog_color[4]`), shade model, lighting enable + 2 directional light vectors + `color_material`, `tex_env` mode on units `0..1`, current color `[f32; 4]`.
   - **Copy-on-write (CoW) attribute stacks** for `glPushAttrib` / `glPopAttrib` (increment generation counter on push; copy only the state slot mutated before pop, matching Angelica's `CowStateStack` concept).
3. **Cache coherency at the vanilla boundary:**
   - **When Marrow intercepts `GlStateManager` (`1.21.1`/`26.1.2`) or `GL11`/`GL13` (`1.7.10`):** Mark `cache_valid = 1`. Every state setter checks equality first and skips the driver call on hit. `msys_gl_save_state()` becomes a pure `memcpy` of `MsysGlCache` (`~1 KiB`, `< 50 ns`, **zero `glGet*` calls**).
   - **When running alongside unintercepted vanilla calls (Phase 1 default):** Call `msys_gl_invalidate_cache()` on entry to each top-level hook (sync once via `glGet*`), then elide 100% of redundant calls *inside* Marrow's multi-pass frame (`perf_terrain` + `bloodstream` + `perf_batch` + `ui`).
   - **Optional `1.7.10` GL 3.3 Core FFP emulation (Phase 3+):** Hash `(vertex_attribs, tex_units_enabled, fog_mode, alpha_test, lighting)` into a `u64` key backed by a generated `#version 330 core` program cache (required only when running `1.7.10` on macOS or a strict Core profile where Compatibility `GL11` is absent).

---

### 2.6 Rank 5: DirectTessellator & FontRenderer VBO Batching (`1.7.10` + `1.21+`)

**Reference design:** Angelica's `DeferredBatchTessellator`, `DeferredDrawBatcher`, `DisplayListManager`, `BatchingFontRenderer`, and `RetainedTextStore`.

#### A. DirectTessellator & Display-List Elimination (`1.7.10`)

- Vanilla `1.7.10` `Tessellator` packs vertices into a heap `int[] rawBuffer`, copies into a `ByteBuffer`, and submits via client-side vertex arrays (`glVertexPointer` + `glDrawArrays`) or compiles into `glCallList` display lists (illegal in Core GL; forces driver shader/command re-compilation on every chunk or GUI change).
- **Marrow `DirectTessellator`:**
  - Back the scratch vertex buffer with a persistent off-heap direct buffer (`4 MiB` ring, mapped straight to `packages/engine/sys` via JNI address, zero Java `int[]` allocation).
  - Flush via a single streaming VBO (`glMapBufferRange` `UNSYNCHRONIZED` / `glBufferStorage` persistent ring) + static shared quad EBO (`glDrawElementsBaseVertex` for `GL_QUADS` converted cleanly to triangles, since `GL_QUADS` is removed in Core GL 3.2+).
  - **Deferred draw batching:** For consecutive immediate draws sharing the same `(texture0, texture1, blend_mode, depth_write, alpha_test, program)` (such as particle batches, dropped items, and `TileEntitySpecialRenderer` chests), append into the same `DirectTessellator` slice and flush once on state change or end-of-scope (cuts hundreds of 6-vertex draws into 1 draw).
  - **Display list replacement (`1.7.10`):** Record `glNewList`..`glEndList` into a compact native `DisplayListCmd` buffer (uploaded static VBO slice + recorded `MsysGlCache` state deltas). `glCallList` replays the VBO slice and updates `MsysGlCache` with zero driver display-list state.

#### B. Retained FontRenderer VBO Batching (`packages/engine/font` + `mods/perf_batch`)

- Vanilla renders text by emitting one `Tessellator` draw per string (or per formatting run in `1.7.10`).
- **Marrow `RetainedTextStore`:**
  - Hash `(utf8_bytes, font_id, color_rgba, shadow_flag, max_width)` with `xxh64`.
  - On cache hit, skip glyph lookup, bidi/formatting parse, and kerning; emit a single `TextInstance` `(x, y, z, scale, color_rgba, glyph_slice_offset, glyph_count)` into a pooled glyph VBO (LRU capacity `2,048` strings, evicted when untouched for `300` frames).
  - On cache miss, pack `16 B` `GlyphQuad` records (`[dx:i16, dy:i16, w:u16, h:u16, u0:u16, v0:u16, du:u8, dv:u8, color_idx:u8, flags:u8]`) into a bump/ring glyph VBO backed by the single font atlas page.
  - Batch all queued text strings sharing a font atlas into **1 instanced/indexed draw call** per overlay/world-text pass (also speeds up F3 debug screen, nametags, and signs on `1.21.1`/`26.1.2`).

---

### 2.7 Rank 6: HUDCaching Dirty Offscreen FBO (`mods/hudcache`)

**Reference design:** Offscreen dirty-cached HUD framebuffer (public 2D UI compositing technique; clean-room Blood implementation with zero code from `Moulberry/MCHUDCaching` `CC-BY-NC-3.0` or Angelica's `CC-BY-NC-SA-4.0` backport).

- **Resources (allocated lazily on first frame with `hudcache` enabled, resized on `HOOK_RESIZE`):**
  - `hud_color_tex` (`GL_RGBA8`, exact framebuffer `fb_width x fb_height`).
  - `hud_depth_stencil_rbo` (`GL_DEPTH24_STENCIL8`, attached to `hud_fbo` so 3D hotbar item icons and stencil-clipped minimaps render accurately without corrupting the world depth buffer).
- **Refresh policy:**
  - **Timer ceiling:** Default `20 Hz` (`50 ms` interval, configurable `1..60 Hz` in `marrow.bcfg`).
  - **Instant invalidation (`dirty = true`):** Trigger whenever any tracked HUD input changes compared to the previous snapshot: `player_health`, `player_food`, `held_slot`, `held_stack`, `mc_screen_open`, `fb_width`, `fb_height`, `gui_scale`, `EV_INVENTORY_DELTA`, or host-set `hud_dirty_mask` bits (`HostFrame` `0x0F4`) for status effects, chat line, scoreboard, boss bar, action bar, subtitles, F3 toggle, or resource reload.
  - **Open-screen bypass:** When `mc_screen_open == 1`, bypass the cache and let vanilla render directly so cursor hover states, tooltips, and dragged items run at full frame rate (and mark `dirty = true` when the screen closes).
  - **Uncached exclusion list:** Always draw latency-sensitive overlays directly onto the main FBO *after* blitting `hud_color_tex`: crosshair (including dynamic invert blend and `1.9+` attack cooldown indicator), fullscreen vignette/portal/nausea/damage tint, open chat input bar, and Marrow's own `HOOK_HUD_2D` UI pass (already 1 instanced draw).
- **Exact premultiplied-alpha compositing (no dark halos):**
  1. On dirty frame: bind `hud_fbo`, clear color to `(0.0, 0.0, 0.0, 0.0)` and depth/stencil to `(1.0, 0)`. Override blend during HUD capture to `glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA)` so `hud_color_tex` stores exact Porter-Duff premultiplied `source-over`.
  2. Restore main FBO and blit `hud_color_tex` via a single fullscreen triangle with `glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)`, `GL_DEPTH_TEST` off, `glDepthMask(GL_FALSE)`.
  3. On clean frame: skip step 1 (return `OUT_CANCEL_EVENT` from the HUD-begin hook so vanilla skips `Gui.render` / `GuiIngame.renderGameOverlay`) and run only step 2 (`1` triangle draw, `< 0.03 ms`).
- **Note on `26.1.2` `GlCommandEncoder`:** Because `main_fbo_id == 0`, bind `gpu.wrap_fbo` (wrapping `main_color_tex`) for step 2, or blit directly onto `FBO 0` right before `HOOK_HUD_2D` if running post-`blitToScreen`.

---

### 2.8 Rank 7: Entity, Block-Entity & Leaf Culling (`mods/entitycull`)

**Reference design:** Clean-room equivalent of `MoreCulling` (`GPL-3.0-only`), `NotFine` (`LGPL-3.0-only`) leaf modes, and Angelica's `EntityRenderScope` / `TileEntityRenderBoundsRegistry`.

- **Section-visibility cull (fastest):** Convert entity/block-entity AABB to section coordinates `(sx0..sx1, sy0..sy1, sz0..sz1)`. If every overlapped section has bit `0` in `mods/perf_terrain`'s current-frame `VisibleSectionBitset`, skip rendering immediately (`O(1)` bit test).
- **Distance & frustum cull:** Reject against `OFF_FRUSTUM_PLANES` and `(fog_end + entity_radius)^2` (respecting `noCulling` flag for beacons, dragons, and global block entities).
- **Smart leaf culling (inside `packages/engine/chunk` mesher):** Configurable `Off` (fancy), `CheckSurrounding` (cull leaf face when adjacent block is the same leaf and depth `>= 2` from air), or `Solid` (fast). Cuts leaf quad count by `40%-60%` in forests while keeping outer silhouettes transparent.
- **Item-frame & painting backface cull:** Skip item-frame rendering when `dot(frame_facing, cam_pos - frame_pos) < 0` or the back face is occluded by an opaque block.
- **Sign/block-entity distance fade:** Skip sign text rendering past `32` blocks (configurable) and cull chests/beds/banners via their true AABB rather than infinite chunk bounds.

### 2.9 Supporting Permissive 1:1 Ports (Out of Core Renderer Scope, Part of `BLK-020`)

- **`FerriteCore` (`MIT`):** 1:1 port of deduplicated `BlockState` neighbor tables, `BakedQuad` vertex-array sharing, and `ResourceLocation` string interning (cuts JVM RAM and GC pause spikes).
- **`BadOptimizations` (`ISC`):** 1:1 port of dirty-cached lightmap updates, sky color caching, biome-blend skipping when stationary, and debug telemetry elision.
- **`Dynamic FPS` (`MIT`):** 1:1 port of frame-rate throttling and optional volume attenuation when the window is unfocused, hovered, or minimized (gated off when `HOST_FLAG_HEADLESS` or `HOST_FLAG_AGENT` is set!).

---

## 3. Unified Hook Surface: `1.7.10` vs. `1.21.1` vs. `26.1.2`

**Zero Forge, Fabric, Quilt, Mixin, ASM, or LWJGL3ify.**

### 3.1 How Each Host Injects Hooks

| Version | Host JAR | JVM & Native ABI | Bytecode Injection Mechanism |
|---|---|---|---|
| **`1.7.10`** (`MC_1_7_10 = 10710`) | `host-core` (`marrow-agent-core.jar` `--release 8` base + `marrow-bridge-core.jar`; supersedes legacy `host/agent17`) | Java 8 (`--release 8`), LWJGL 2 (`Display`, `Keyboard`, `Mouse`, `GLContext`), JNI via `packages/engine/sys/c/jni_bridge.c` (`MarrowNative`). | `MinecraftAdapter17` resolves `650` JAR-verified `1.7.10` `MVMAP` entries (`128/188/334`, `70,626 B`, out of `2,990/2,990` [`412,510 B`] verified with `0` JAR errors, `4a361d74`) and lowers `MCPT1` patches through pure Java 8 `ClassFilePatcherV2` (plus `.marrow/class-cache/`). Zero ASM, zero Mixin, zero Forge, zero LWJGL3ify. |
| **`1.21.1`** (`MC_1_21_1 = 12101`) | `host-core` (`marrow-agent-core.jar` `META-INF/versions/25` overlay + `marrow-bridge-core.jar`) | Java 25 (`--release 25`), LWJGL `3.4.1` (per `BLK-008`), FFM `Linker.Option.critical(false)` + `Arena.global()`. | JDK built-in `java.lang.classfile.ClassFile` + `ClassFile.verify()` + `.marrow/class-cache` AOT disk cache (plus `QUERY_CLASS_PATCH` override). |
| **`26.1.2`** (`MC_26_1_2 = 260102`) | `host-core` (`marrow-agent-core.jar` `META-INF/versions/25` overlay + `marrow-bridge-core.jar`) | Java 25 (`--release 25`), LWJGL `3.4.x`, FFM `Linker.Option.critical(false)` + `Arena.global()`. | JDK built-in `java.lang.classfile.ClassFile` + `ClassFile.verify()` + `.marrow/class-cache` AOT disk cache. Unobfuscated Mojang mappings. |

### 3.2 New `HOOK_*` Bits (Slots `40..46` of Existing 64-Slot `SECT_HOOK_TABLES`)

> **Historical draft:** This table predates the current hook map and renderer contract. See `packages/core/wire/lib.blood` (bits `40..44`) for the authoritative hook definitions and `site/docs/specs/RENDERPEARL_RHI.md` for the authoritative renderer specification.

Existing `HOOK_INIT` (`0`) through `HOOK_COMMAND_EXEC` (`39`) stay unchanged. Adding `7` bits (`40..46`) requires **zero** `.clot` header or section directory changes (`HOOK_SLOT_COUNT = 64`). When a bit is `0` in `MarrowBridge.activeHooksMask`, the hook exits in one `long` mask test. Returning `OUT_CANCEL_EVENT` (`1 << 0`) from a replacement hook skips the vanilla method body.

| Bit | Constant | Purpose | `OUT_CANCEL_EVENT` Semantics |
|---|---|---|---|
| `40` | `HOOK_CHUNK_DIRTY` | Section block/light change pushed via `ChunkBuf` | None (notification) |
| `41` | `HOOK_WORLD_TERRAIN_PREP` | Setup/cull terrain visibility & shadow hull once per frame | Skip vanilla `SectionOcclusionGraph` / `ChunkVisibility` |
| `42` | `HOOK_WORLD_TERRAIN_PASS` | Render one terrain layer (`solid`/`cutout`/`translucent`, `layer` in `HostFrame`) | Skip vanilla layer draw (`renderSectionLayer` / `sortAndRender`) |
| `43` | `HOOK_WORLD_LOD_OPAQUE` | Distant-LOD opaque pass (before `deferred`) | None |
| `44` | `HOOK_WORLD_LOD_TRANSLUCENT` | Distant-LOD translucent pass (before `gbuffers_water`) | None |
| `45` | `HOOK_HUD_PRE` | Start of HUD render (`mods/hudcache` binds `hud_fbo` or blits cached FBO) | Skip vanilla HUD draw body (clean frame blit) |
| `46` | `HOOK_ENTITY_CULL` | Batch visibility check for entity/BE lists (bitmask in `PacketArena` / `ChunkBuf`) | Skip individual entity/BE when bit is `0` |

Minimal `HostFrame` field additions (inside existing reserved padding `0x0D8..0x0FF`, `40 B` free, `0` size change to `4,096 B` `HostFrame`):
- `0x0D8`: `lod_depth_tex0: u32`
- `0x0DC`: `lod_depth_tex1: u32`
- `0x0E0`: `lod_far_plane: f32`
- `0x0E4`: `fog_start: f32`
- `0x0E8`: `fog_end: f32`
- `0x0EC`: `fog_shape: u32` (`0` = sphere, `1` = cylinder)
- `0x0F0`: `render_pass_arg: u32` (pass layer `0..3` or shadow flag for `HOOK_WORLD_TERRAIN_PASS`)
- `0x0F4`: `hud_dirty_mask: u32` (host-set bits for chat/scoreboard/bossbar/F3/reload)
- `0x0F8`: `render_distance: u16`, `shadow_pass_active: u8`, `reserved: u8`
- `0x0FC`: `hud_fbo_id: u32` (exposed to `host` so uncached overlays know when capture is active)

### 3.3 Exact Single-Hook Matrix per Subsystem

For `1.21.1` hooks **already in `MarrowAgent.java`**, the exact verified obfuscated symbol is listed. For **new** `1.21.1` and `1.7.10` hooks, canonical Mojang/MCP names are listed; builders must confirm the exact obfuscated notch symbol from the official `1.21.1` `client.txt` / `1.7.10` mapping before emitting the patch (never guess obfuscated names).

| Subsystem | Marrow Hook / Bridge Call | `1.7.10` (`host-core`, pure vanilla) | `1.21.1` (`host-core`, pure vanilla) | `26.1.2` (`host-core`, pure vanilla) |
|---|---|---|---|---|
| **Init / Tick / Shutdown** | `HOOK_INIT` (`0`), `HOOK_CLIENT_TICK` (`2`), `HOOK_SHUTDOWN` (`1`) | `Minecraft.startGame` (`atRet`), `runTick` (`atRet`), `shutdownMinecraftApplet` (`atHead`). *(Resolve notch names.)* | **Wired:** `fgo.<init>(Lfua;)V`, `fgo.t()V`, `fgo.close()V`. | **Wired:** `Minecraft.<init>`, `tick()V`, `close()V`. |
| **Frame Begin / End** | `HOOK_FRAME_BEGIN` (`4`), `HOOK_FRAME_END` (`7`) | `Minecraft.runGameLoop` (`atHead` / `atRet`). | **Wired:** `fgo.c(Z)V` (`frame121`). | **Wired:** `Minecraft.runTick(Z)V` (`atBoth`). |
| **Resize** | `HOOK_RESIZE` (`9`) | `Framebuffer.createBindFramebuffer(II)V` (`atRet`). | **Wired:** `ezv.a(IIZ)V` (`atRet`). | **Wired:** `GameRenderer.resize(II)V`, `RenderTarget.resize(II)V`. |
| **Chunk Load / Unload** | `HOOK_CHUNK_LOAD` (`23`), `HOOK_CHUNK_UNLOAD` (`24`) | `ChunkProviderClient.loadChunk` (`atRet`), `unloadChunk` (`atHead`). Copy `ExtendedBlockStorage` LSB/MSB/meta/light arrays into `ChunkBuf`. | **Wired (coords):** `fzf.a(Ldcd;)V`, `fzf.a(Ldvi;)V`. Extend `onChunkEvent` to copy `LevelChunkSection` palette + `BitStorage` + `LightEngine` nibbles into `ChunkBuf`. | **Wired (coords):** `ClientLevel.onChunkLoaded`, `unload`. Extend `onChunkEvent` to copy `LevelChunkSection` + `LevelLightEngine` nibbles into `ChunkBuf`. |
| **Section Dirty / Edit** | `HOOK_CHUNK_DIRTY` (`40`) | `RenderGlobal.markBlocksForUpdate(IIIIII)V` (`atHead`). | `LevelRenderer.setSectionDirty(IIIZ)V` (`gex`, verify notch method in `1.21.1` `client.txt`). | `LevelRenderer.setSectionDirty(IIIZ)V` (and `SectionRenderDispatcher` dirty flag). |
| **Terrain Cull & Shadow Prep** | `HOOK_WORLD_TERRAIN_PREP` (`41`), `HOOK_WORLD_SHADOW` (`15`) | `EntityRenderer.renderWorld` (`atHead` after camera/frustum setup, before `RenderGlobal.clipRenderersByFrustum`). | `gex.a(...)` (`LevelRenderer.renderLevel`, before `setupRender` / `applyFrustum`; verify notch method). | `LevelRenderer.renderLevel` before `cullTerrain` / `prepareChunkRenders`. |
| **Terrain Pass (Solid / Cutout / Translucent)** | `HOOK_WORLD_TERRAIN_PASS` (`42`) | `RenderGlobal.sortAndRender(EntityLivingBase, int pass, double pt)I` (`atHead`; `OUT_CANCEL_EVENT` returns `0`). | `LevelRenderer.renderSectionLayer` (`gex`, verify notch method; `OUT_CANCEL_EVENT` returns early). | `ChunkSectionsToRender.renderGroup` (or `LevelRenderer.renderSectionLayer` / `prepareChunkRenders` in `26.1.2`; `OUT_CANCEL_EVENT` returns early). |
| **G-Buffer / Deferred / Translucent / LOD** | `HOOK_WORLD_GBUFFER` (`16`), `HOOK_WORLD_DEFERRED` (`17`), `HOOK_WORLD_TRANSLUCENT` (`18`), `HOOK_WORLD_LOD_*` (`43`, `44`) | `EntityRenderer.renderWorld`: around `sortAndRender(pass=0)` and `sortAndRender(pass=1)` and before `ldc "hand"`. Note `depth_is_rbo = 1` (blit `main_fbo_id` depth RBO -> `gpu.depth_fbo` once before reading depth). | `gex.a(...)` (`LevelRenderer.renderLevel`): before/after solid/cutout (`16`, `43`, `17`), around translucent (`44`, `18`). `main_fbo_id != 0`, `depth_is_rbo = 0`. | `LevelRenderer.renderLevel` (`FrameGraphBuilder` passes): wrap `(main_color_tex, main_depth_tex)` into `gpu.wrap_fbo` when `main_fbo_id == 0`. |
| **Instanced 3D & WorldPost** | `HOOK_WORLD_RENDER_INSTANCED` (`27`), `HOOK_WORLD_POST` (`5`) | `EntityRenderer.renderWorld` immediately before `ldc "hand"` (before vanilla clears depth for the held hand). | **Wired:** `gex.a(...)` (`atRet`). | **Wired:** `GameRenderer.renderLevel` immediately after `LevelRenderer.renderLevel`. |
| **Fog Parameters & Color** | `HostFrame` `0x0E4..0x0EC` + `FogOverride` | `EntityRenderer.setupFog` (`atRet`, reads `GL_FOG_START`/`END` or `farPlaneDistance`). | **Wired (color):** `ger.a(Lffy;FLfzf;IF)V`. Also capture `RenderSystem.getShaderFogStart/End/Shape`. | **Wired (color):** `FogRenderer.computeFogColor`. Also capture `FogData` `renderDistanceStart/End` (in `FogRenderer.setupFog`). |
| **GL State Elision** | `MsysGlCache` JNI/FFM bridge | Replace `GL11`/`GL13`/`GL14`/`OpenGlHelper` call sites in `SECT_CLASS_PATCHES` (Phase 3) with `MarrowBridge.gl*` forwarders, or invalidate on hook entry (Phase 1-2). | `GlStateManager._*` (`com/mojang/blaze3d/platform/GlStateManager`, verify notch name). Phase 1-2 uses hook-boundary invalidation; Phase 3 mirrors state mutations. | `com/mojang/blaze3d/opengl/GlStateManager` (`_bindTexture`, `_glBindFramebuffer`, `_glUseProgram`, `_enableBlend`, `_enableDepthTest`, etc.) + `GlCommandEncoder` pass boundary. |
| **Tessellator / Font Batching** | `MarrowBridge.tess*` / `font*` | `Tessellator` (`draw`, `addVertex`) and `FontRenderer` (`renderStringAtPos`, `drawString`). | `Font.drawInBatch` / `BufferUploader.drawWithShader` (Phase 3; verify notch names). | `Font.prepareText` / `GuiRenderer` (Phase 3, `26.1.2` already batches `GuiRenderer` text; focus on world text & signs). |
| **HUDCaching & HUD 2D** | `HOOK_HUD_PRE` (`45`), `HOOK_HUD_2D` (`6`) | `EntityRenderer.updateCameraAndRender` wrapping `GuiIngame.renderGameOverlay(FZII)V` (`45` before, `6` after). | `Gui.render` (`45` at head; verify notch name). **Wired (`6`):** `fgo.c` before `fam.f()V` (`Window.updateDisplay`). | `Gui.render` (`45` at head). **Wired (`6`):** `Minecraft.renderFrame` before `RenderSystem.flipFrame`. |
| **Entity / BE Culling** | `HOOK_ENTITY_CULL` (`46`) | `RenderManager.renderEntityStatic` and `TileEntityRendererDispatcher.renderTileEntity` (plus batch pre-pass in `RenderGlobal.renderEntities`). | `EntityRenderDispatcher.shouldRender` / `LevelRenderer.renderLevel` entity loop (verify notch names). | `LevelRenderer.extractVisibleEntities` and `BlockEntityRenderDispatcher.tryExtractRenderState`. |

---

## 4. Phase 1 -> Phase 2 -> Phase 3 Wiring Checklist & Parity Gates

### 4.1 Canonical Benchmark Protocol

All parity runs follow `tests/bench/receipts/` conventions (`BLK-020`) and write JSON receipts with `schema_version: "marrow.receipt/1"`. Launch headless runs with `ALSOFT_DRIVERS=null` (plus `tutorialStep:none`, `narrator:0`, `soundCategory_master:0.0` in the temp `--gameDir/options.txt`). Never modify PrismLauncher profiles.

| Profile | World / Camera | Render Distance | Resolution | Warmup / Sample | Baselines |
|---|---|---|---|---|---|
| **`B-121-RTX`** (Windows `adais`, RTX 5070 Ti, GL 4.6) | `blood_bench`, `(16.5, 84.0, -95.5)`, `yaw=-88.0, pitch=5.0`, `time=4500` | `rd = 12` (and `rd = 24` stress) | `1920x1080` and `3440x1421` (native windowed) | `25` warmup + `240` sampled frames (median + `1% low`) | 1. Vanilla `1.21.1`<br>2. `NeoForge 1.21.1 + Sodium 0.6.13 + Iris 1.8.12` (shaders off & on)<br>3. Vanilla `26.1.2` |
| **`B-121-M4`** (macOS `air`, Apple M4, GL 4.1 Core) | `blood_bench`, same camera/time | `rd = 12` | `1920x1080` | `25` warmup + `240` sampled frames | 1. Vanilla `1.21.1`<br>2. `NeoForge 1.21.1 + Sodium 0.6.13 + Iris 1.8.12` (shaders off & on) |
| **`B-17-RTX`** (Windows `adais`, RTX 5070 Ti) | `blood_bench_17` (locked `1.7.10` flat+hills+forest+water+HUD scene, fixed camera/time) | `rd = 12` (and `rd = 16` stress) | `1920x1080` | `25` warmup + `240` sampled frames | 1. Vanilla `1.7.10`<br>2. `GTNH 1.7.10 + Angelica 2.2.x` (shaders off & on) |
| **`B-STRESS-TURN`** (all machines) | Same world, smooth `360 deg` yaw sweep in `120` frames (`0` translation) | `rd = 12` | `1920x1080` | `120` frames | Verifies **`0` translucent re-meshes** and **`0` translucent re-sorts** on look. |

*Note: Existing `tests/bench/receipts/rtx5070ti_fps.json` and `m4_air_fps.json` ran inside NeoForge + Sodium + Iris with `nativeActive = false` (`BLK-020`). They cannot be cited as standalone Marrow results.*

---

### 4.2 Phase 1: Core Terrain & Occlusion Foundation (`1.21.1` + `26.1.2`, Shaders Off)

**Goal:** Replace vanilla chunk rendering on `1.21.1` and `26.1.2` with Marrow's native terrain pipeline on `GL 3.2/3.3 Core` (Tier 0) + persistent staging (Tier 1), beating vanilla dramatically and hitting `>= 85%` of `NeoForge 1.21.1 + Sodium 0.6.13` (shaders off).

#### Checklist
- [ ] **`packages/core/wire` & `manifest` & `HostAbi.java`:** Add all 7 new hooks `HOOK_CHUNK_DIRTY` (`40`), `HOOK_WORLD_TERRAIN_PREP` (`41`), `HOOK_WORLD_TERRAIN_PASS` (`42`), `HOOK_WORLD_LOD_OPAQUE` (`43`), `HOOK_WORLD_LOD_TRANSLUCENT` (`44`), `HOOK_HUD_PRE` (`45`), and `HOOK_ENTITY_CULL` (`46`), plus `HostFrame` offsets `0x0D8..0x0FF` (`fog_start`, `fog_end`, `fog_shape`, `render_pass_arg`, `hud_dirty_mask`, `render_distance`, `shadow_pass_active`, `hud_fbo_id`). Sync `diag.hook_name` and `marrow check .`.
- [ ] **`packages/engine/sys/c/gl_dispatch.c` + `lib.blood`:** Load `glMultiDrawElementsBaseVertex`, `glBufferStorage`, `glMapBufferRange`, `glUnmapBuffer`, `glFlushMappedBufferRange`, `glCopyBufferSubData`, `glFenceSync`, `glClientWaitSync`, `glDeleteSync`. Expose capability query `msys_gl_caps() -> u32` (`CAP_BUFFER_STORAGE`, `CAP_MDI`, `CAP_CORE_PROFILE`).
- [ ] **`packages/engine/sys` (native worker pool):** Add minimal C11 thread spawn/join + SPSC/MPSC ring helper wrapping `blood_thread_enter()` / `blood_thread_leave()` (no GL calls from workers).
- [ ] **`packages/engine/chunk`:**
  - Add `ChunkVert8` (`8 B`) and `ChunkVert12` (`12 B`) `@repr(C)` structs + 7-facing-bucket mesher (`POS_X..NEG_Z, UNASSIGNED`) operating on pooled `PaddedSection` snapshots (`@budget(max_heap_allocs: 0)`).
  - Add `compute_section_visibility(sec: PaddedSection) -> u64` 3D flood-fill (`6x6` bitmask).
  - Add `cull_sections_tomcc` in `cull.blood` (monotonic BFS + fog distance + vertical-clip + frustum + dirty-camera skip).
  - Add `blood test` unit + property tests for vertex quantization bounds (`[-8.0, 23.96875]`, exact `1/16` texels), 6x6 visibility symmetry, Tomcc tunnel/wall occlusion, and 7-facing-bucket masks.
- [ ] **`packages/engine/gpu`:**
  - Replace per-section VBO/VAO draw in `ChunkRenderer` with `8x4x8` `RegionArena` + coalescing free-list + shared static quad `u16` EBO + Tier 0/1 staging ring + `2.0 ms` per-frame upload budget.
  - Add `#version 330 core` shaders `VSH_CHUNK_V8` and `VSH_CHUNK_V12` (zero `layout(binding)`, verified on macOS `GL 4.1 Core`).
  - Add internal-pass `MsysGlCache` elision (invalidate once per top-level hook, elide redundant calls inside Marrow passes).
- [ ] **`mods/perf_terrain`:** Wire section cache, `PaddedSection` snapshot pool, async worker pool, `ChunkBuf` section ingestion, Tomcc BFS prep (`HOOK_WORLD_TERRAIN_PREP`), and solid/cutout/translucent 7-bucket multi-draw (`HOOK_WORLD_TERRAIN_PASS`, returning `OUT_CANCEL_EVENT`). Implement translucent **index-only** camera-sector sorting (`None` / `StaticNormal` / `DynamicSector`).
- [ ] **`host-core` (`host/src/`) & version adapters:**
  - Keep hooks inside unified `host-core` (`host/src/`, no Java LOC cap) while staying strictly zero-ASM/zero-Mixin.
  - Extend `onChunkEvent` to copy `LevelChunkSection` + light nibbles into `ChunkBuf`; wire `HOOK_CHUNK_DIRTY`, `HOOK_WORLD_TERRAIN_PREP`, `HOOK_WORLD_TERRAIN_PASS`, and fog range extraction on `1.21.1` (verify notch symbols in `1.21.1` `client.txt`) and `26.1.2`.
- [ ] **Verification:** `blood test` passes; `HostSelfTest` passes; headless `tests/e2e` captures on `1.21.1` and `26.1.2` pass `<= 0.002` full-frame MAE vs vanilla terrain (`0` GL errors, `0` traps, exit `0`); `B-STRESS-TURN` reports `0` translucent re-meshes and `0` re-sorts.

#### Phase 1 Exit Gates

| Gate | Target | Measured |
|---|---|---|
| `B-121-RTX` `1080p` shaders off vs Vanilla `1.21.1` | `>= 2.0x` median FPS | `pending` |
| `B-121-RTX` `1080p` shaders off vs `NeoForge 1.21.1 + Sodium 0.6.13` | `>= 85%` median FPS, `>= 85%` `1% low` | `pending` |
| `B-121-M4` `1080p` shaders off vs `NeoForge 1.21.1 + Sodium 0.6.13` | `>= 80%` median FPS (Tier 0 GL 4.1 Core, `0` GL errors) | `pending` |
| Steady-state terrain draw calls (`rd = 12`) | `<= 80` calls/frame (all passes combined) | `pending` |
| `B-STRESS-TURN` translucent re-mesh / re-sort count | `0` re-meshes, `0` re-sorts | `pending` |
| Single-block break-to-visible latency | `<= 1` frame (synchronous local section rebuild) | `pending` |
| Hot-path heap allocations (`cull_sections_tomcc`, `draw_list_build`, `mesh_section`) | `0` (`@budget(max_heap_allocs: 0)`) | `pending` |

---

### 4.3 Phase 2: Full Parity on `1.21.1`/`26.1.2` + Shader Pipeline + `1.7.10` Standalone Terrain

**Goal:** Match or beat `NeoForge 1.21.1 + Sodium 0.6.13 + Iris 1.8.12` (both shaders off and shaders on), ship `mods/hudcache` and `mods/entitycull`, and finish pure vanilla `1.7.10` live rendering parity on unified `host-core` (superseding legacy `host/agent17`; `BLK-009`).

#### Checklist
- [ ] **`mods/hudcache`:** Implement dirty-tracked offscreen `RGBA8` + `DEPTH24_STENCIL8` FBO cache, `20 Hz` default timer, instant dirty invalidation on `HostFrame`/`EventRing` state deltas, `mc_screen_open == 1` bypass, exclusion list, and premultiplied-alpha blit. Wire `HOOK_HUD_PRE` on `1.21.1` and `26.1.2`.
- [ ] **`mods/entitycull`:** Implement section-visibility bitset + frustum + fog-distance + backface culling (`HOOK_ENTITY_CULL`) and smart leaf culling modes in `packages/engine/chunk`.
- [ ] **`packages/engine/gpu` (Iris-style pipeline):**
  - Add `ChunkVert16` (`16 B`) PBR/shader vertex format (`mat_hint_id`, octahedral normal, tangent sign).
  - Implement `Advanced` and `SafeZone` shadow-caster convex hull culling sharing `mods/perf_terrain`'s `8x4x8` arenas and 7-facing buckets.
  - Implement lazy `colortex` `main`/`alt` ping-pong allocator (`16` slots `1.7.10`/`1.21.1`, `32` slots `26.1.2`), `depthtex1`/`depthtex2` lazy blit, and `ClearPass` elision.
  - Implement clean-room Blood GLSL preprocessor/patcher (zero `glsl-transformer` / AGPL) and flat compiled `PassNode` graph (`shadow` -> `gbuffers_*` -> `deferred*` -> `gbuffers_water` -> `composite*` -> `final`).
  - Wire `HOOK_WORLD_SHADOW` (`15`), `HOOK_WORLD_GBUFFER` (`16`), `HOOK_WORLD_DEFERRED` (`17`), `HOOK_WORLD_TRANSLUCENT` (`18`), and distant-LOD hooks `HOOK_WORLD_LOD_OPAQUE` (`43`) / `HOOK_WORLD_LOD_TRANSLUCENT` (`44`).
- [ ] **Tier 2 Indirect draw (`gl_dispatch.c` + `gpu`):** Load `glMultiDrawElementsIndirect` and `glMultiDrawArraysIndirect`; auto-select on AMD Mesa (keep `glMultiDrawElementsBaseVertex` default elsewhere, override via `marrow.bcfg`).
- [ ] **Permissive `BLK-020` ports (`MIT`/`ISC`):** Port `FerriteCore` (`MIT`), `BadOptimizations` (`ISC`), and `Dynamic FPS` (`MIT`, disabled under `HOST_FLAG_HEADLESS`/`HOST_FLAG_AGENT`) with preserved upstream licenses and notices.
- [ ] **Pure vanilla `1.7.10` (unified `host-core`, `BLK-009`):**
  - Ship `--release 8` `1.7.10` support via unified `host-core` (`marrow-agent-core.jar` `MinecraftAdapter17`, superseding legacy `host/agent17`), loading `MVMAP` + `MCPT1` patches from `SECT_CLASS_PATCHES`.
  - Bind `marrow-bridge-core.jar` -> `MarrowNative` JNI (`packages/engine/sys/c/jni_bridge.c`) with LWJGL 2 `GLContext` proc loader and `Display`/`Keyboard`/`Mouse` input polling (zero Forge, zero LWJGL3ify).
  - Wire `HOOK_INIT`, `HOOK_CLIENT_TICK`, `HOOK_FRAME_BEGIN`/`END`, `HOOK_RESIZE`, `HOOK_CHUNK_LOAD`/`UNLOAD`/`DIRTY`, `HOOK_WORLD_TERRAIN_PREP`/`PASS`, `HOOK_WORLD_POST` (before `ldc "hand"`, `depth_is_rbo = 1`), `HOOK_HUD_PRE`, and `HOOK_HUD_2D`.
- [ ] **Verification:** Capture golden PNG keyframes across all three versions (`1.7.10`, `1.21.1`, `26.1.2`) via `tests/e2e` (`/screenshot`) with shaders off and shaders on; inspect `5x` diffs; verify `<= 0.002` full-frame MAE / `<= 0.001` crop MAE against references (`0` traps, exit `0`). Verify lazy `colortex` allocates `0` unused `alt` buffers in unit test + GL debug log.

#### Phase 2 Exit Gates

| Gate | Target | Measured |
|---|---|---|
| `B-121-RTX` `1080p` shaders off vs `NeoForge 1.21.1 + Sodium 0.6.13` | `>= 100%` median FPS, `>= 98%` `1% low` | `pending` |
| `B-121-RTX` `3440x1421` shaders off vs `NeoForge 1.21.1 + Sodium 0.6.13` | `>= 100%` median FPS | `pending` |
| `B-121-RTX` `1080p` shaders on vs `NeoForge 1.21.1 + Sodium 0.6.13 + Iris 1.8.12` | `>= 100%` median FPS, `>= 95%` `1% low` | `pending` |
| `B-121-M4` `1080p` shaders off & on vs `NeoForge 1.21.1 + Sodium 0.6.13 + Iris 1.8.12` | `>= 95%` median FPS (off), `>= 95%` (on) | `pending` |
| `B-17-RTX` `1080p` shaders off vs Vanilla `1.7.10` | `>= 3.0x` median FPS | `pending` |
| `B-17-RTX` `1080p` shaders off vs `GTNH 1.7.10 + Angelica 2.2.x` | `>= 85%` median FPS | `pending` |
| Shadow pass culled section ratio (`Advanced` vs `Distance`) | `>= 50%` fewer submitted shadow sections | `pending` |
| Unused `colortex` VRAM allocated on default 3-target `Bloodstream` pack | `0 B` (only `colortex0..2` `main` + `alt` if flipped) | `pending` |
| `mods/hudcache` clean-frame HUD draw cost | `1` draw call, `<= 0.05 ms` GPU | `pending` |

---

### 4.4 Phase 3: `1.7.10` Angelica Parity & Full Batching / State Elision (`>= 100%` Everywhere)

**Goal:** Eliminate remaining `1.7.10` legacy GL 1.x/2.x bottlenecks (`GLStateManager` interception, `DirectTessellator`, display-list replacement, retained `FontRenderer`), beat both `NeoForge 1.21.1 + Sodium + Iris` and `GTNH 1.7.10 + Angelica` on steady-state and heavy-scene workloads, and verify zero-regression `26.1.2` + macOS `GL 4.1 Core` compliance.

#### Checklist
- [ ] **`mods/perf_batch` + `packages/engine/sys` (`GLStateManager` full interception):**
  - Mirror all `GL11`/`GL13`/`GL14`/`OpenGlHelper` state calls on `1.7.10` (and `GlStateManager._*` on `1.21.1`/`26.1.2`) through `MsysGlCache` with CoW matrix/attrib stacks and lazy pre-draw commit.
  - Eliminate per-hook `glGet*` calls from `msys_gl_save_state()` when `cache_valid == 1` (verify via GL trace / counter: `0` `glGet*` calls per steady-state frame).
- [ ] **`mods/perf_batch` (`DirectTessellator` & display lists on `1.7.10`):**
  - Replace `Tessellator` `int[]` buffer with off-heap persistent `4 MiB` ring + streaming VBO + shared quad EBO (triangulating `GL_QUADS`).
  - Add deferred draw batching for consecutive compatible immediate draws (particles, dropped items, TESRs).
  - Replace `glNewList`/`glCallList` with native `DisplayListCmd` VBO slices + state deltas.
- [ ] **`packages/engine/font` + `mods/perf_batch` (`RetainedTextStore`):**
  - Implement `xxh64`-keyed `2,048`-entry LRU glyph-mesh cache and single-draw batched text flush across `1.7.10`, `1.21.1`, and `26.1.2` (F3, nametags, signs, HUD).
- [ ] **Optional `1.7.10` GL 3.3 Core FFP emulation:**
  - Add hash-keyed `#version 330 core` FFP shader generator in `packages/engine/gpu` when running `1.7.10` on strict Core profiles (macOS `GL 4.1 Core`).
- [ ] **Optional GPU-driven culling (Tier 2 GL 4.3+):**
  - Keep behind an opt-in config flag (`gpu_cull = false` default) using `ChunkQuad` (`16 B`) + `glMultiDrawArraysIndirect` for extreme render distances (`rd >= 24`).
- [ ] **Receipts & docs:** Commit verified `tests/bench/receipts/*.json` for `B-121-RTX`, `B-121-M4`, `B-17-RTX`, and `B-STRESS-TURN`, update `site/` (`marrowmc.com`) via `marrow bench --json`, re-deploy `https://marrowmc.com`, and close `BLK-009` and `BLK-020`.

#### Phase 3 Exit Gates

| Gate | Target | Measured |
|---|---|---|
| `B-121-RTX` `1080p` & `3440x1421` shaders off vs `NeoForge 1.21.1 + Sodium 0.6.13` | `>= 110%` median FPS, `>= 105%` `1% low` | `pending` |
| `B-121-RTX` `1080p` & `3440x1421` shaders on vs `NeoForge 1.21.1 + Sodium 0.6.13 + Iris 1.8.12` | `>= 105%` median FPS, `>= 100%` `1% low` | `pending` |
| `B-121-M4` `1080p` shaders off & on vs `NeoForge 1.21.1 + Sodium 0.6.13 + Iris 1.8.12` | `>= 100%` median FPS (off & on) | `pending` |
| `B-17-RTX` `1080p` shaders off vs `GTNH 1.7.10 + Angelica 2.2.x` | `>= 100%` median FPS, `>= 100%` `1% low` | `pending` |
| `B-17-RTX` `1080p` shaders on vs `GTNH 1.7.10 + Angelica 2.2.x` | `>= 100%` median FPS, `>= 95%` `1% low` | `pending` |
| Steady-state `glGet*` calls per frame (all 3 versions, `MsysGlCache` active) | `0` | `pending` |
| `1.7.10` `glCallList` calls per frame (terrain + HUD + batching active) | `0` | `pending` |
| Steady-state terrain `DirectTessellator` Java `int[]` allocations per frame | `0 B` | `pending` |
| Terrain VRAM (`rd = 12`) vs Vanilla `1.21.1` / `1.7.10` | `<= 40%` of vanilla vertex memory | `pending` |
| `GL_NO_ERROR` & clean exit across `1.7.10`, `1.21.1`, `26.1.2` | `0` GL errors, `0` traps, exit `0` | `pending` |