# Renderpearl RHI Contract (Minecraft 26.4.1, Vulkan and Native Metal)

Status: **Live on Minecraft `26.4.1` (Vulkan on Windows/Linux, native Metal 3 on macOS, `MRHI` v1 3D/VFX/UI, `GET /screenshot`, Bloodstream v2 native HDR, and the `BSZP` v1 `.zip` shaderpack runner on both Vulkan and Apple M4 native Metal 3). Native OpenGL (`gl_dispatch.c`, OS GL linking, and `gl_api` in `agent`, `ui`, and `runtime`) is retired; legacy pure-Blood `gl_api` remains frozen pending removal.**
Target: Minecraft Java Edition `26.4.1` (official `client.jar` SHA-1 `c51ee711a01fe08367403248f57ab6be85b372ac`, `42,629,497` bytes, JDK 25 `java-runtime-epsilon`).

## Verified 26.4.1 Platform Facts

All class names, signatures, and constants below were verified directly with `javap -public -constants` against the official `26.4.1` `client.jar` and Mojang's `26.4.1.json` manifest.

- **SDL3 replaces GLFW:** `26.4.1` ships `org.lwjgl:lwjgl-sdl:3.4.3-mojang` (`SdlDebug`, `SDLEventHandler`) and does not include `lwjgl-glfw`.
- **Bundled Vulkan and SPIR-V toolchain:** `26.4.1` ships `lwjgl-vulkan`, `lwjgl-vma`, `lwjgl-shaderc`, `lwjgl-spvc` (SPIRV-Cross), and `lwjgl-opengl` at `3.4.3-mojang`.
- **SPIR-V is the shader IR:** `GpuDevice.createSpvModule` accepts SPIR-V bytecode (`SpvModule`) for `ShaderType.VERTEX` and `ShaderType.FRAGMENT`, not raw GLSL strings.
- **Windows DXGI presentation:** `com.mojang.renderpearl.backend.vulkan.D3D12GpuSurface` pairs Vulkan rendering with a D3D12/DXGI swapchain (`DXGISwapchain3`).
- **Vanilla vertex pulling:** `com.mojang.blaze3d.vertex` already includes `UberGpuBuffer`, `TlsfAllocator`, `StagingBuffer`, `PulledFormats`, and `QuadInstance`.
- **Benchmark probe impact:** Because GLFW is gone, `host/probe/BenchProbeAgent.java` must hook `GpuSurface.present()` (specifically `FrontendGpuSurface.present()`) instead of `glfwSwapBuffers` for `26.4.1` frame timing.

## Renderpearl Backend SPI

Mojang splits `com.mojang.renderpearl` into a validating frontend (`FrontendGpuDevice(GpuDeviceBackend, GpuDebugOptions)`) and five backend interfaces under `com.mojang.renderpearl.backend.api`:

| Interface | Role |
|---|---|
| `GpuBackend` (`api.device`) | `getName()`, `loadLibrary()`, `unloadLibrary()`, `createWindow(title, w, h, flags)`, `createDevice(name, version, debugOpts)` |
| `GpuDeviceBackend` | Creates surfaces, command encoders, samplers, textures, texture views, buffers, async `BackendRenderPipeline.Pending`, and timestamp query pools |
| `GpuSurfaceBackend` | `configure`, `acquireNextTexture`, `blitFromTexture`, `present`, `supportedPresentModes`, `isDXGI`, `isSuboptimal` |
| `CommandEncoderBackend` | `transientMemory`, `createRenderPass`, `submitRenderPass`, clears, buffer/texture writes and copies, `createFence`, `writeTimestamp`, `submit` |
| `RenderPassBackend` | `nextSubpass`, `setPipeline`, `setUniform(int, Object)`, `pushConstants`, viewport/scissor, vertex/index buffers, direct/multi/indirect draws |
| `BackendRenderPipeline` | Closeable handle for a compiled immutable pipeline (`isClosed()`) |

`RenderSystem.initRenderer(GpuDevice)` installs the active device, and `RenderSystem.trackBackendLibraryForShutdown(GpuBackend)` registers backend teardown.

## Two-Backend Architecture

- **Windows and Linux (Vulkan):** Reuse Mojang's `VulkanBackend` and `GpuDevice` directly. Marrow's `rhi.GpuDispatch` submits through `CommandEncoder` and `RenderPass` (or an FFM-exposed `VkCommandBuffer` fast path inside the active render pass once profiled).
- **macOS (native Metal):** Implement `MetalBackend` as a `GpuBackend` returning `new FrontendGpuDevice(new MetalDeviceBackend(...), debugOpts)`. It bypasses both deprecated OpenGL 4.1 and MoltenVK, translates `SpvModule` SPIR-V to MSL at `compilePipeline` time using the already-bundled `lwjgl-spvc`, creates the surface with SDL3 `SDL_Metal_CreateView` / `CAMetalLayer`, and executes through a thin Objective-C/Metal shim in `packages/engine/sys/`.
- **No OpenGL 4.1 investment:** `packages/engine/gl_api` stays frozen until `M3.4` completes the cutover and removes it from core.

## Pure-Blood Contract (`packages/engine/rhi`)

`rhi` is a Tier 1 package (`caps: []`, `deps: []`) exposing `pub shareable service GpuDispatch` and a strict validating `MockGpuDispatch` layer for headless tests.

### Exact 26.4.1 Bitmasks and Sizes

| Renderpearl symbol | Value | `rhi` constant |
|---|---:|---|
| `GpuBuffer.USAGE_MAP_READ` | `1` | `BUF_USAGE_MAP_READ` |
| `GpuBuffer.USAGE_MAP_WRITE` | `2` | `BUF_USAGE_MAP_WRITE` |
| `GpuBuffer.USAGE_HINT_CLIENT_STORAGE` | `4` | `BUF_USAGE_HINT_CLIENT_STORAGE` |
| `GpuBuffer.USAGE_COPY_DST` | `8` | `BUF_USAGE_COPY_DST` |
| `GpuBuffer.USAGE_COPY_SRC` | `16` | `BUF_USAGE_COPY_SRC` |
| `GpuBuffer.USAGE_VERTEX` | `32` | `BUF_USAGE_VERTEX` |
| `GpuBuffer.USAGE_INDEX` | `64` | `BUF_USAGE_INDEX` |
| `GpuBuffer.USAGE_UNIFORM` | `128` | `BUF_USAGE_UNIFORM` |
| `GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER` | `256` | `BUF_USAGE_UNIFORM_TEXEL_BUFFER` |
| `GpuBuffer.USAGE_INDIRECT_PARAMETERS` | `512` | `BUF_USAGE_INDIRECT_PARAMETERS` |
| `GpuTexture.USAGE_COPY_DST` | `1` | `TEX_USAGE_COPY_DST` |
| `GpuTexture.USAGE_COPY_SRC` | `2` | `TEX_USAGE_COPY_SRC` |
| `GpuTexture.USAGE_TEXTURE_BINDING` | `4` | `TEX_USAGE_TEXTURE_BINDING` |
| `GpuTexture.USAGE_RENDER_ATTACHMENT` | `8` | `TEX_USAGE_RENDER_ATTACHMENT` |
| `GpuTexture.USAGE_CUBEMAP_COMPATIBLE` | `16` | `TEX_USAGE_CUBEMAP_COMPATIBLE` |
| `RenderPass.INDIRECT_DRAW_SIZE` | `16` | `INDIRECT_DRAW_BYTES` |
| `RenderPass.INDIRECT_INDEXED_DRAW_SIZE` | `20` | `INDIRECT_INDEXED_DRAW_BYTES` |

### Key Contract Rules

- **Fail-loud errors:** Every fallible `GpuDispatch` method returns `Result<T, RhiError>` (`NotReady`, `InvalidHandle`, `InvalidArgument`, `OutOfBounds`, `OverlappingCopy`, `UnsupportedFeature`, `MissingUsage`, `PassActive`, `NoActivePass`, `InvalidSpirv`, `OutOfMemory`, `DeviceLost`).
- **Explicit pass scoping:** Transfers (`write_buffer`, `copy_buffer`, `write_texture`), `create_fence`, and `submit` are rejected with `PassActive` inside a render pass. Draws and bindings are rejected with `NoActivePass` outside one.
- **No CPU VBO shadows:** Buffer growth and compaction use `copy_buffer` directly on the GPU. Same-buffer overlapping copies fail with `OverlappingCopy`.
- **Feature-gated indirect draws:** `DeviceFeatures` mirrors all 9 `Renderpearl` flags. `draw_indexed_indirect` with `draw_count > 1` requires `multi_draw_indirect` (enabled on desktop Vulkan; disabled on baseline Metal, where callers encode single-draw indirect or Metal indirect command buffers).
- **All 56 `GpuFormat` variants:** `rhi.GpuFormat` mirrors every `26.4.1` format with `@budget(max_heap_allocs: 0)` `format_block_size`, `format_has_color`, `format_has_depth`, and `format_has_stencil`.
- **Zero-allocation codecs:** `encode_draw_indirect` / `decode_draw_indirect` (16 B), `encode_draw_indexed_indirect` / `decode_draw_indexed_indirect` (20 B), and `validate_spirv_header` (20 B, magic `0x07230203`) are all guarded by `@budget(max_heap_allocs: 0)`.

### Batched Command Stream (`MRHI` v1, `packages/engine/rhi/cmd_buf.blood`)

To avoid one FFM upcall per draw into Java `Renderpearl`, `CmdWriter` records a full frame of 19 per-frame opcodes (`CMD_WRITE_BUFFER = 1` through `CMD_SUBMIT = 19`) into a caller-owned, 8-byte-aligned little-endian byte slice:

- **16-byte stream header:** magic `0x4948524D` (`"MRHI"`), version `1`, reserved flags `0`, `cmd_count: u32`, `byte_len: u32`.
- **8-byte record header:** `opcode: u16`, reserved flags `0`, `payload_len: u32`, followed by payload and zero-filled padding to an 8-byte boundary.
- **Zero-allocation and transactional:** Every `CmdWriter.*` method is `@budget(max_heap_allocs: 0)` and leaves the cursor and header unchanged on overflow.
- **Fail-loud replay:** `replay_cmd_stream` checks header, alignment, count, payload lengths, and enum values, and propagates `RhiError` via `CmdStreamError.Dispatch`.

## Terrain Per-Face Material Metadata (`packedData2.z`, v1)

In vanilla Minecraft `26.4.1`, `TerrainRenderPipelineVariant` sets `vertexFaceSize = 32` bytes (two `RGBA32_UINT` texels in `TerrainVertexBuffer`, `PER_FACE_INCREMENT = 2`) and `vertexBakedFaceSize = 128` bytes for all three `ChunkSectionLayer` values (`SOLID`, `CUTOUT`, `TRANSLUCENT`). `SectionBufferBuilder.addQuad` only writes offsets `+0..+23`:

| Byte offset | `core/terrain.vsh` | Owner / contents |
|---|---|---|
| `+0..+3` | `packedData1.x` | Packed block-local offset (bytes `0..2`); byte `3` holds low byte of 16-bit `bakedQuadIndex` when `TerrainShaderAccel.compactQuadActive` is set |
| `+4..+7` | `packedData1.y` | Byte `4` holds high byte of 16-bit `bakedQuadIndex` when compact quads are active; bytes `5..7` hold ABGR tint RGB (`.yzw`) |
| `+8..+11` | `packedData1.z` | Four per-corner `u8` brightness values |
| `+12..+19` | `packedData1.w`, `packedData2.x` | Four per-corner `u16` lightmap coordinates |
| `+20..+23` | `packedData2.y` | Full 32-bit `bakedQuadIndex` |
| `+24..+27` | `packedData2.z` | Marrow per-face material metadata word (v1, unused by vanilla `26.4.1`) |
| `+28..+31` | `packedData2.w` | Opt-in Marrow per-strand subdivision metadata word (v1, `TerrainStrandSubdivider`; untouched when disabled, `0` on non-subdivided/rigid/fluid faces while enabled) |

`Mc264Hooks` and `com.marrow.mc264.TerrainMaterialClassifier` stamp `packedData2.z` unconditionally on the client during chunk compilation (zero `ABI_SCHEMA_HASH`/`SDK_SCHEMA_HASH` change, zero new `HOOK_*` bits, zero per-quad heap allocations, and zero classes loaded on dedicated servers). Always-on stamping costs one `MemoryUtil.memPutInt` per quad and avoids chunk-rebuild races when a shader or mod toggles.

- **Scoping:** `ModelBlockRenderer.tesselateBlock` is wrapped in a `try/finally` scope calling `beginBlock` and `endBlock(prev)` on a mutable thread-local slot (re-entrant safe, cleared on early return and exceptions). `SectionBufferBuilder.addQuad` stamps `facePtr + 24` right after `ByteBufferBuilder.reserve(int)`. `SectionBufferBuilder.addFluidQuad` scopes to `TAG_RIGID` (`FLAG_HAS_TAG | MAT_RIGID`, `0x80000000`), and any direct non-block `addQuad` call outside `tesselateBlock` also writes `TAG_RIGID` so stale buffer memory never leaks.
- **Compact-quad and bucket compatibility:** `RenderpearlTerrainAccel` keeps the 32-byte per-face stride when `compactQuadActive` is set (only the `BakedQuad` table shrinks from 128 B to 64 B), writes compact quad indices only to bytes `+3` and `+4`, and copies all 32 bytes (including `+24..+31`) in `scatterFaces` during 7-bucket partitioning. Both `packedData2.z` and `packedData2.w` stay intact.
- **Modded blocks:** Classification uses vanilla block classes, collision shape, and standard vanilla `BlockTags` (`LEAVES`, `SAPLINGS`, `CROPS`, `SMALL_FLOWERS`, `FLOWERS`, `CORALS`, `WALL_CORALS`) with zero reflection. `MCNT` `BlockDef` is unchanged; modded blocks gain automatic classification by declaring standard `BlockTags`.

### `packedData2.z` Bit Layout (v1, `FORMAT_VERSION = 1`)

| Bits | Width | Mask | Field | Meaning |
|---|---:|---|---|---|
| `0..4` | 5 | `0x0000001F` | `material` | Material class (`0..10` defined, `11..31` reserved) |
| `5` | 1 | `0x00000020` | `FLAG_WALKTHROUGH` | `1` when the block's collision shape is empty |
| `6` | 1 | `0x00000040` | `FLAG_TOP_ANCHORED` | `1` when anchored from above (hanging plants, vines, ceiling-only lichen/sculk vein) |
| `7` | 1 | `0x00000080` | `FLAG_WALL_ATTACHED` | `1` when attached to at least one supporting face in bits `25..29` |
| `8..11` | 4 | `0x00000F00` | `colIdx` | `0..14` index from anchor in a vertical chain (`0` at bottom for grounded, `0` at top for hanging); for `MAT_LEAVES`, `DISTANCE` (`1..7`, or `0` if absent) |
| `12..15` | 4 | `0x0000F000` | `colHeight` | `1..15` contiguous chain length (clamped to `15`, always `colIdx < colHeight`); `0` for `MAT_RIGID`; `7` for `MAT_LEAVES` with `DISTANCE` (`0` if absent) |
| `16..20` | 5 | `0x001F0000` | `baseY16` | Anchor Y in sixteenths of a block (`0..16`): `0` grounded/default, `6` for `MAT_POTTED_PLANT` (pot rim), `16` for `FLAG_TOP_ANCHORED` |
| `21..24` | 4 | `0x01E00000` | `growthScale` | `0` for `MAT_RIGID`; `1..15` normalized growth (`1 + (age * 14 + maxAge / 2) / maxAge`, `15` for mature or non-aged plants) |
| `25` | 1 | `0x02000000` | `FLAG_WALL_NORTH` | Attached to `-Z` supporting neighbor |
| `26` | 1 | `0x04000000` | `FLAG_WALL_SOUTH` | Attached to `+Z` supporting neighbor |
| `27` | 1 | `0x08000000` | `FLAG_WALL_WEST` | Attached to `-X` supporting neighbor |
| `28` | 1 | `0x10000000` | `FLAG_WALL_EAST` | Attached to `+X` supporting neighbor |
| `29` | 1 | `0x20000000` | `FLAG_WALL_UP` | Attached to `+Y` supporting neighbor |
| `30` | 1 | `0x40000000` | `FLAG_WATERLOGGED` | `1` when `WATERLOGGED` is true or the block's fluid state is water |
| `31` | 1 | `0x80000000` | `FLAG_HAS_TAG` | Sentinel (`1u << 31u`) marking a Marrow-tagged face |

### Material Classes (`bits 0..4`)

| Value | Constant | Covers |
|---:|---|---|
| `0` | `MAT_RIGID` | Solid/rigid blocks, torches, lanterns, chains, glass, iron bars, rails, doors, fences, signs, cactus, chorus flower/plant, dead corals, empty/cactus flower pots, pot walls/dirt, fluids |
| `1` | `MAT_GRASS_FOLIAGE` | Short grass, fern, dead bush, bush, firefly bush, short/tall dry grass, nether roots/sprouts, mushrooms, nether fungi, other `VegetationBlock` |
| `2` | `MAT_FLOWER` | Single-block flowers, eyeblossoms, cactus flower, `SMALL_FLOWERS`, single-block `FLOWERS` |
| `3` | `MAT_TALL_PLANT` | Double plants (tall grass, large fern, tall flowers, small dripleaf), sugar cane, bamboo, twisting vines, big dripleaf (stem + head) |
| `4` | `MAT_CROP` | `CropBlock`, pitcher crop (1-tall for age `0..2`, 2-tall for age `3..4`), stems, attached stems, nether wart, sweet berry bush, cocoa (wall-attached toward `FACING`), `CROPS` |
| `5` | `MAT_SAPLING` | Saplings, bamboo sapling, grounded mangrove propagule, azalea, flowering azalea, `SAPLINGS` |
| `6` | `MAT_POTTED_PLANT` | Plant quads inside a non-empty `FlowerPotBlock` (excluding cactus); quads using `minecraft:block/flower_pot` or `minecraft:block/dirt` or with `maxY <= 6/16` are stamped `TAG_RIGID` |
| `7` | `MAT_LEAVES` | All `LeavesBlock` (including untinted cherry, azalea, flowering azalea, pale oak, and poplar) and `LEAVES` |
| `8` | `MAT_HANGING` | Cave vines, weeping vines, pale hanging moss, hanging roots, spore blossom, hanging mangrove propagule, and `VineBlock` (wall bits set only for faces backed by a supporting neighbor via `VineBlock.isAcceptableNeighbour`) |
| `9` | `MAT_GROUND_COVER` | Pink petals, wildflowers, leaf litter, lily pad, moss carpet, pale moss carpet (with side wall bits), glow lichen, sculk vein |
| `10` | `MAT_UNDERWATER` | Kelp, seagrass, tall seagrass, sea pickle, live coral plants/fans, live coral wall fans (wall-attached on `FACING.getOpposite()`), `CORALS`, `WALL_CORALS` |
| `11..31` | Reserved | Future material classes (for example emissives or fluids) |

Vertical chain scans step at most 14 blocks from `pos`, staying inside `RenderSectionRegion`'s `3x3x3` section window and clamped to world height. Shaders reading `packedData2.z` should check `FLAG_HAS_TAG` first:

```glsl
uint meta = texelFetch(TerrainVertexBuffer, startOffset + 1).z;
if ((meta & 0x80000000u) != 0u) {
    uint mat = meta & 0x1Fu;
    uint colIdx = (meta >> 8u) & 0xFu;
    uint colHeight = (meta >> 12u) & 0xFu;
    float baseY = float((meta >> 16u) & 0x1Fu) * (1.0 / 16.0);
    float growth = float((meta >> 21u) & 0xFu) * (1.0 / 15.0);
}
```

## Opt-In Terrain Quad Subdivision (`packedData2.w`, v1)

Client mods holding `.Render` can opt into cached, sprite-aware `BakedQuad` subdivision during Minecraft `26.4.1` chunk baking via `Gpu.set_terrain_subdivision(class_mask: u32) -> bool` (`OP_GPU_SET_TERRAIN_SUBDIVISION`, `0x0639`). Zero new capabilities, zero new `HOOK_*` bits, zero `HostAbi` / `ABI_SCHEMA_HASH` change, and zero server involvement.

- **Opt-in toggle & lifecycle:** `class_mask` is a bitmask of `1u32 << MAT_*` (`TERRAIN_SUBDIV_NONE = 0`, `TERRAIN_SUBDIV_FOLIAGE = 0x057E`, `TERRAIN_SUBDIV_MULTI_BLADE`, `TERRAIN_SUBDIV_SINGLE_STEM`, and per-class `TERRAIN_SUBDIV_*` constants in `packages/sdk/terrain_subdiv.blood`). `MAT_RIGID` (`0`), `MAT_LEAVES` (`7`), `MAT_GROUND_COVER` (`9`), and reserved bits (`11..31`) are rejected (`false`). The runtime tracks each live mod slot independently, OR-composes the effective mask, and sends a 16-byte `CMD_MRHI_RESOURCE` `MRHI_RES_TERRAIN_SUBDIV` (`33`) packet (`[subop=33, class_mask, 0, 0]`) only when the effective mask changes. When the effective mask changes on the client, `TerrainStrandSubdivider` triggers a clean chunk-section rebuild via `mc.levelExtractor.allChanged()` (the `26.4.1` equivalent of `F3+A`). Per-mod masks are auto-cleared on mod disable, reload, unload, quarantine, pack swap, and runtime shutdown, and persist across world and dimension changes. Server-side calls and callers without `.Render` fail closed (`false`).
- **Disabled fast path & stale-memory safety:** When `effectiveMask == 0`, both `TerrainStrandSubdivider.tryAddSubdivided` (head of `public SectionBufferBuilder.addQuad`) and `TerrainStrandSubdivider.stampAux` (right after `TerrainMaterialClassifier.stampFace` in `private SectionBufferBuilder.addQuad`) return immediately after a single `volatile int` read, leaving `packedData2.w` untouched. While `effectiveMask != 0`, `stampAux` writes `0` to `facePtr + 28` on every non-subdivided, rigid, and fluid face so stale `auxBits` never leak from reused `ByteBufferBuilder` memory, and writes `auxBits` on every emitted sub-quad (also preserving the validated parent `packedData2.z` tag on potted-plant sub-quads whose bottom tier stays at or below `y = 6/16`).
- **Sprite-aware splitting & caching:** Each unique `SpriteContents` alpha mask (unioned across all unique animation frames up to `64`, up to `256x256`) is conservatively projected onto a canonical `16x16` bitmask via `SpriteContents.isTransparent` (zero reflection). Null, missing (`minecraft:missingno`), closed, non-RGBA, oversized, 90-degree-rotated-UV, or all-transparent inputs fail closed to the original unsubdivided quad. Horizontal quads (`UP`/`DOWN` or `|ny| >= hypot(|nx|, |nz|)`), fluids, and `MAT_POTTED_PLANT` terracotta/dirt quads are always skipped.
  - **Multi-blade classes** (`MAT_GRASS_FOLIAGE`, `MAT_TALL_PLANT`, `MAT_CROP`, `MAT_HANGING`, `MAT_UNDERWATER`, excluding single-stem sprites): split horizontally on 100% transparent columns, zero-adjacency pixel seams, and deep local-minimum valleys in the free (non-root) 75% row band (capped at `MAX_STRANDS = 8`), and vertically into `1..3` row-aligned bend tiers (`3` for `>= 10` opaque rows, `2` for `4..9`, `1` for `< 4`), culling 100% transparent cells.
  - **Single-stem classes** (`MAT_FLOWER`, `MAT_SAPLING`, `MAT_POTTED_PLANT`, plus ferns and vanilla single-stem sprites such as tall flowers, mushrooms/fungi, `dead_bush`, bamboo, dripleaf, `spore_blossom`, `mangrove_propagule`, cocoa, `sea_pickle`, stems, and corals): subdivided vertically only across the full horizontal quad extent so blossoms, trunks, and fronds are never split down the middle.
  - **Interpolation & winding:** Sub-quads are bilinearly interpolated in the parent quad's cyclic `(0, 1, 2, 3)` parameter space with positive Jacobian, preserving exact winding, normal, `direction`, `materialInfo` (biome tint, `shadeDirectionOverride`, `lightEmission`, animated sprite tracking), and UVs. Non-uniform per-corner `QuadInstance` brightness (AO) and block/sky lightmap coordinates are bilinearly interpolated into a reusable thread-local `QuadInstance` (uniform quads reuse the caller's instance directly).
  - **Bounded cache:** Identity-keyed `(BakedQuad, mode)` cache capped at `4,096` entries (plus a `1,024`-entry `SpriteContents` mask cache), lock-free and zero-allocation on cache hit, FIFO-evicted under a miss-only lock, and cleared on `ModelManager.apply`, `Minecraft.onResourceLoadFinished`, disable (`mask -> 0`), and shutdown.
- **`RenderpearlTerrainAccel` compatibility:** Cached `BakedQuad` sub-quad instances reuse the parent's non-null `materialInfo`, so `tryGetOrRegisterBakedQuad` deduplicates them by reference identity in `Reference2IntOpenHashMap`. Axis-aligned and diagonal sub-quads keep their parent's winding for 7-bucket partitioning, `scatterFaces` copies all 32 bytes (preserving `+24` and `+28`), `partitionFacesIntoBuckets` cleanly disables 16-bit slab offsets when `faceCount > 65,535`, and `stuffOneCompactIndex` / `stuffCompactQuadIndices` write the `0xFFFF` sentinel to bytes `+3/+4` if a section ever reaches `>= 65,535` unique quads so `TerrainShaderAccel` falls back to the full 32-bit `packedData2.y` (`+20`).

### `packedData2.w` Bit Layout (v1, `AUX_FORMAT_VERSION = 1`)

| Bits | Width | Mask | Field | Meaning |
|---|---:|---|---|---|
| `0..4` | 5 | `0x0000001F` | `centerX` | Strand block-local X center (`0..31`, decode `float(centerX) / 31.0`) |
| `5..9` | 5 | `0x000003E0` | `centerZ` | Strand block-local Z center (`0..31`, decode `float(centerZ) / 31.0`) |
| `10..12` | 3 | `0x00001C00` | `tangentIdx` | Canonical undirected horizontal tangent in `[0, pi)` (`0..7`, `angle = idx * pi / 8`: `0=+X`, `2=+X+Z`, `4=+Z`, `6=-X+Z`) |
| `13..15` | 3 | `0x0000E000` | `strandIdx` | Stable strand index (`0..7`) sorted along the canonical horizontal tangent (identical on front and back faces) |
| `16..19` | 4 | `0x000F0000` | `uMin` | Inclusive strand start column in canonical `16x16` sprite-pixel space (`0..15`) |
| `20..23` | 4 | `0x00F00000` | `uMaxMinus1` | Exclusive strand end column minus `1` in canonical `16x16` sprite-pixel space (`0..15`; decode `uMax = uMaxMinus1 + 1`, range `1..16`) |
| `24..27` | 4 | `0x0F000000` | `topRow` | Topmost opaque row of the strand in canonical `16x16` sprite-pixel space (`0..15`, `0` = top of sprite) |
| `28` | 1 | `0x10000000` | `FLAG_SUBDIVIDED_VERT` | `1` when this strand emitted at least two vertical bend tiers |
| `29` | 1 | `0x20000000` | `FLAG_OPEN_EDGES` | `1` when both the left and right edges of the strand are bounded by transparent sprite columns |
| `30` | 1 | `0x40000000` | `FLAG_MULTI_STRAND` | `1` when the parent quad was split into at least two horizontal strands |
| `31` | 1 | `0x80000000` | `FLAG_HAS_STRAND` | Sentinel (`1u << 31u`) marking a valid Marrow strand metadata word |

```glsl
uint aux = texelFetch(TerrainVertexBuffer, startOffset + 1).w;
if ((aux & 0x80000000u) != 0u) {
    vec2 strandCenterXZ = vec2(float(aux & 0x1Fu), float((aux >> 5u) & 0x1Fu)) * (1.0 / 31.0);
    uint tangentIdx = (aux >> 10u) & 0x7u;
    float angle = float(tangentIdx) * 0.39269908169872414; // pi / 8
    vec2 tangentXZ = vec2(cos(angle), sin(angle));
    uint strandIdx = (aux >> 13u) & 0x7u;
    uint uMin = (aux >> 16u) & 0xFu;
    uint uMax = ((aux >> 20u) & 0xFu) + 1u; // [uMin, uMax) in 0..16
    uint topRow = (aux >> 24u) & 0xFu;
    bool subdividedVert = (aux & 0x10000000u) != 0u;
    bool openEdges = (aux & 0x20000000u) != 0u;
    bool multiStrand = (aux & 0x40000000u) != 0u;
}
```

## Cutover Sequence (Aligned with `plan.md`)

1. **After M1.3 (`com.marrow.mc264`):** Wire a live `RenderpearlGpuDispatch` layer backed by `RenderSystem.getDevice()` for Vulkan (Windows/Linux) and add `FrontendGpuSurface.present()` timing to `BenchProbeAgent.java`.
2. **macOS native Metal backend (done):** `MetalBackend` (`host/src/mc264/java/com/marrow/mc264/metal/`) and `packages/engine/sys/c/metal_dispatch.{h,m}` run unmodified Minecraft `26.4.1` on Apple M4 with `0` `MTL_DEBUG_LAYER=1` errors, `0..8` MRT, depth-only passes, `depthBias`, front/back `StencilTest`, `TRIANGLE_FAN` expansion, fence-gated 4 MiB transient slabs, and `HostCoreAgent` wiring (no silent fallback).
3. **World-render bridge & `CMD_MRHI_SUBMIT` (done):** `RenderpearlWorldBridge` exposes reserved `MRHI` handles `1` (`MAIN_COLOR`), `2` (`MAIN_DEPTH`), `3` (`FRAME_UBO`, 256 B `std140`: 128 B backwards-compatible base prefix plus 128 B additive unmodified vanilla atmosphere snapshot matching `Gpu.atmosphere_info()`), `4` (`SAMPLER_NEAREST`), and `5` (`SAMPLER_LINEAR`) for clamp-to-edge sampling, plus built-in repeat samplers `MRHI_HANDLE_SAMPLER_NEAREST_REPEAT` (`0x4000_0007`) and `MRHI_HANDLE_SAMPLER_LINEAR_REPEAT` (`0x4000_0008`) selected from each uploaded texture's `TEX_FLAG_LINEAR` and `TEX_FLAG_REPEAT` bits in `mesh_draw_instanced` and `vfx_draw`, and built-in `Vertex32` pipelines `MRHI_HANDLE_PIPE_V32_CUTOUT` (`0x4000_0009`, `albedo.a < 0.1` discard) and `MRHI_HANDLE_PIPE_V32_TRANSLUCENT` (`0x4000_000A`, `BlendFunction.TRANSLUCENT`, depth write off) alongside `MRHI_HANDLE_PIPE_V32_OPAQUE` (`8`, zero discard; all three read 112 B per-instance records from slot 1 backed by the 3-frame ringed `MRHI_HANDLE_DYN_INST_VBO` = `0x4000_000E` with 0 push constants, and bind the 3-frame ringed 32 B `std140` active world fog UBO `MRHI_HANDLE_FOG_UBO` = `0x4000_0010` at `u4` for opt-in `MESH_FLAG_FOG`), and `MRHI_HANDLE_PIPE_VFX_DASH_ALPHA` (`0x4000_000C`) and `MRHI_HANDLE_PIPE_VFX_DASH_ADDITIVE` (`0x4000_000D`) for the hidden, dashed parts of `BEAM_XRAY_DASH` segments (reversed-Z `LESS_THAN`, depth write off), with user handles starting at `16`. Blood submits inline `MRHI` v1 streams over the client command ring via `CMD_MRHI_SUBMIT` (opcode `38`, `16..=CMD_MAX_PAYLOAD_BYTES`, zero raw pointers), drained and replayed on the same frame in `Mc264Adapter.onWorldPost()`. Built-in fullscreen Look grading uses `MRHI_HANDLE_PIPE_LOOK_GRADE` (`0x4000_0005`, `look_grade.frag`, 32 B push constants, `MRHI_SUBMIT_FLAG_COPY_SCENE_COLOR`) on `HOOK_WORLD_POST` when a Look or built-in preset is active, and emits nothing when disabled.
4. **OpenGL retirement (core done, `gpu`/`bloodstream` remaining):** `packages/agent/agent`, `packages/engine/ui` (now zero-FFI pure Blood), and `packages/runtime` no longer depend on `gl_api`. `packages/engine/sys/c/gl_dispatch.c`, `mrt_gl_*`, and OS OpenGL linking (`opengl32`, `OpenGL.framework`, `libGL`, `libgl-dev`) are deleted. Bloodstream's native HDR engine and `BSZP` v1 `.zip` shaderpack runner now execute on `Renderpearl` / SPIR-V (items 7 and 8); legacy pure-Blood `packages/engine/gl_api` remains frozen pending final removal, while `packages/engine/gpu` provides pure-Blood shader state, `BSV2`/`BSZN` packing, and pure-CPU beam/mesh layout helpers.
5. **Shared-memory 3-frame `MRHI` arena (done):** `RenderpearlWorldBridge` allocates a `64 B` header plus `3 x 4 MiB` (`12 MiB`) `Arena.global()` `MemorySegment` registered via `mrhi.arena_region`. The header holds per-slab `u64 host_drained_count[3]` watermarks (offsets `0`, `8`, `16`), and the runtime rotates slabs on `frame_index` changes (independent of `marrow.agent`) only after the target slab is drained, counting and logging any dropped submit. `CMD_MRHI_SUBMIT` and `CMD_MRHI_RESOURCE` (including custom SPIR-V `RES_CREATE_MATERIAL_VFX` and `RES_CREATE_POST_PASS`) with `MRHI_SUBMIT_FLAG_ARENA = 4` pass only a 16-byte `(slot, offset, len, reserved=0)` descriptor on `clientCmd` (zero raw pointers, zero `ByteBuffer.allocateDirect`), lifting world streams from `60 KiB` to `1 MiB`, UI batches from `1,000` to `16,384` instances, and upload chunks from `16 KiB` up to the full remaining usable slab (`3 MiB` per `4 MiB` slab after the `1 MiB` reserve). Post-GUI UI uses its own 3-frame `uiDynVboRing` so combined 3D and UI frames keep full 3-frame buffering.
6. **Tiled `ui48` mega-atlases and vanilla item-icon baking (done):** Because vanilla `26.4.1` `VulkanGpuTextureView` only emits `VK_IMAGE_VIEW_TYPE_2D` (`1`) or `VK_IMAGE_VIEW_TYPE_CUBE` (`3`), never `VK_IMAGE_VIEW_TYPE_2D_ARRAY` (`5`), `PIPE_UI48` uses `texelFetch`-clamped tiled `sampler2D` mega-atlases updated via `RES_WRITE_TEXTURE_SUBRECT` (sub-op `12`): `u1` (`TEX_UI_FONT`) switches between single-page ASCII and a `4096x2048` (`8x4` of `512x512`, all 32 pages) Unicode atlas via `pc.viewport.w`; `u4` (`MRHI_HANDLE_TEX_UI_SPRITE = 0x4000_0006`) holds a lazily created `4096x4096` (`2x2` of `2048x2048`, layers `0..3`) custom 2D sprite atlas; and `u3` (`TEX_UI_ITEM`) is a lazily created `4096x4096` (`64x64` grid of `64x64` cells, `4,096` slots) atlas filled on demand via `RES_BAKE_ITEM_ICON` (sub-op `13`) by `RenderpearlItemIconBaker` using vanilla's `ItemModelResolver`, `Lighting`, and `FeatureRenderDispatcher` (up to 64 bakes/frame, 32 KiB `64x64` scratch color+depth, zero CPU readback, skipping the legacy `client.jar` PNG scan).
7. **Bloodstream v2 native HDR shader engine (done):** `com.marrow.mc264.bloodstream` runs a standalone 11-pass deferred/forward-hybrid HDR pipeline directly on `Renderpearl` (Vulkan on Windows/Linux, native Metal 3 via SPIRV-Cross on macOS; 37 precompiled GLSL 450 SPIR-V modules in `host/src/mc264/shaders/bs/`, built by `host/src/compile-bs-shaders.ps1`, single subpass, `<= 4` MRT, `set = 0` bindings `0..15`, `D32_FLOAT` depth, `RG11B10_FLOAT` HDR/bloom targets, `RGBA16_FLOAT` TAA history). Control flows from Blood via a zero-allocation 512-byte `BSV2` (`0x3256_5342`) packet on `CMD_MRHI_RESOURCE` sub-op `MRHI_RES_BLOODSTREAM_STATE = 20` (`MRHI_HANDLE_BLOODSTREAM_STATE = 0x4000_0100`), preserving `ABI_SCHEMA_HASH` and `SDK_SCHEMA_HASH`. When `bloodstream.v2_host=1` is set, legacy `PIPE_LOOK_GRADE` is bypassed; when disabled or set to `Off` or vanilla peek, every hook short-circuits to unmodified vanilla rendering. Includes zero-remesh `UberGpuBuffer` reversed-Z CSM shadows (1/2/4 cascades, `drawIndexedIndirect` on Vulkan / `drawIndexed` on Metal, optional `1024x1024` colored translucent shadows, entity/block-entity shadows, and toggleable far-cascade caching), 4-MRT G-buffer with `TextureAtlas` Auto-PBR/glowing-ore LUT and waving foliage, cached `192x108` Hillaire sky-view LUT, half-res 32-bit VBSSGI + GTAO, fused half-res volumetric clouds (blocky 3D voxel, Nubis cumulus, painterly, storm) and shadow-sampled god rays, wall-occluded `64x32x64` (`512x256` tiled 2D) colored voxel blocklight + handheld/mod lights, forward HDR water (refraction, Beer-Lambert absorption, caustics, foam, SSR with `0` steps on `Flash`, Snell's window) and stained glass, Halton(2,3) TAA + RCAS, 5-level separate-texture bloom (`2` levels on `Flash`) + `1x1` auto-exposure, optional stylized post (Kuwahara, tilt-shift/bokeh DoF, heat haze, motion blur), 6 tonemappers, 6 live transitions, `V` split-screen wipe, and 4-frame ring-buffered `GpuQueryPool` per-pass telemetry published to `bloodstream.gpu_stats`.
8. **Bloodstream `BSZP` v1 `.zip` shaderpack runner (live on Vulkan and Apple M4 native Metal 3):** `com.marrow.mc264.bloodstream.zip` (`BloodstreamZipRunner`, `BloodstreamShaderc`, `BloodstreamZipUniforms`, `BloodstreamZipTargets`) and `com.marrow.hostcore.BszpBundle` (verified by `BszpBundleTest`) execute external OptiFine/Iris `.zip` shaderpacks directly on `Renderpearl` with zero OpenGL and unchanged `ABI_SCHEMA_HASH` / `SDK_SCHEMA_HASH`. Selecting a pack in the `B` drawer (`Zip` filter) or via `bloodstream.zip_pack` lowers paired stages to Vulkan GLSL 450, writes an atomically cached `.bszp` bundle under `<gameDir>/.marrow/shader-cache/bszp/`, and sends an inline `BSZN` v1 notification over `CMD_MRHI_RESOURCE` sub-op `MRHI_RES_BLOODSTREAM_ZIP = 21` (`MRHI_HANDLE_BLOODSTREAM_ZIP = 0x4000_0101`). The host reads bundles with strict `NOFOLLOW_LINKS` and `toRealPath` containment, compiles GLSL 450 to SPIR-V in parallel via bundled `lwjgl-shaderc` with SHA-256 atomic disk caching, manages ping-pong `colortex0..15` with lazy per-pass mipmap generation and a block-ID LUT, and evaluates zero-alloc `std140` and custom-uniform expressions. Four packs are verified live on `26.4.1` Vulkan: Complementary Reimagined `r5.10.1` (`28/29` at 4-MRT, MAE `0.0111`, PSNR `33.1 dB`), Complementary Unbound `r5.10.1` (`28/29` at 4-MRT, MAE `0.0405`), BSL `v10.1.10` (`28/28`, SSIM `0.923`, MAE `0.0408`), and MakeUp-UltraFast `9.6b` (`25/25`, MAE `0.0344`, PSNR `25.0 dB`). Missing `gbuffers_terrain` or any failing core pass (`gbuffers_terrain`, `deferred*`, `composite*`, `final`) fails closed cleanly to vanilla and reports the diagnostic via `bloodstream.zip_status` and `bloodstream.zip_error` (verified on Mellow `3.5.1`: `sampler3D`; Bliss `2.1.2`: `highp` builtin overload; photon `v1.4`: struct varyings). Metal 3 `UNORM16`/`SNORM` pixel formats (plus `RG8_UINT`, `RG8_SINT`, and `RGB10A2_UINT`, IDs `34..45`) are supported via `#317` and reused by `#316`. PR `#464` (`89f8c2e3`) added hardware Metal mipmaps (`msys_mtl_generate_mipmaps` in `libmarrow_metal.dylib` with lazy `ctScratchTex`), lazy on-tile `LoadOp.CLEAR` folding, merged `SOLID`+`CUTOUT` (and `skybasic`/`skytextured`) render passes, unused `depthtex1`/`shadowtex1` copy skipping, and `meshUploadEpoch`-keyed shadow batch caching. All four `.zip` packs plus native `Solstice` and `Flashline` are verified live on Apple M4 native Metal 3 (Comp. Reimagined MAE `0.0058` / PSNR `39.48 dB` / SSIM `0.9597`, Comp. Unbound MAE `0.0400`, BSL MAE `0.0426` / SSIM `0.9207`, MakeUp MAE `0.0340` vs Iris `1.12.5` MoltenVK `1.4.2`; `0` `MTL_DEBUG_LAYER=1` errors on `BSL`).
9. **Benchmarks (recorded):** Four-device unshaded `26.4.1` `marrow.mc264_receipt/2` receipts (`marrow` `d3f39e78`, `vessel` `2a18606`, `bench264` seed `2641`) live in `tests/bench/receipts/mc264_adais_1080p.json` (RTX 5070 Ti Vulkan, `partial_host_contention`, `29/94` clean: `S1` `13/15`, `S2` `14/15`, `S3` `2/12`), `tests/bench/receipts/mc264_blade_1080p.json` (RTX 3080 Ti Laptop Vulkan, `complete`, `99/99` timed / `110` kept, `11/11` suites), `tests/bench/receipts/mc264_air_720p.json` (Apple M4 native Metal 3 vs MoltenVK, `complete`, `71/71` timed / `78` kept, `9` suites incl. `120 Hz` `CAMetalLayer` cap), and `tests/bench/receipts/mc264_vps_360p.json` (2-vCPU Linux VPS, Mesa `25.0.7` Lavapipe/llvmpipe software rendering, no hardware GPU, `complete`, `52/52` timed / `54` kept, `5/5` suites), alongside the complete prior RTX 5070 Ti receipt `tests/bench/receipts/mc264_adais_1080p_df001cf7.json` (`df001cf7`, `97/97` clean across `14` suites + `1/1` opt-in `async_present` ablation, `12/13` Vulkan suites won, `fly_dxgi` pre-`#355`). Verified Bloodstream v2 and `BSZP` v1 RTX 5070 Ti Vulkan receipts (`1080p` RD 12 `66/66`, `3440x1440` RD 12 `42/42`, `1080p` RD 24 `18/18`, Iris `1.12.5` swap `6/6`, and `S2`/`S3`/`S4` scenes `75/81`) live in `tests/bench/receipts/mc264_adais_*_bloodstream_v2.json` and `tests/bench/receipts/mc264_adais_1080p_iris_swap.json`, and the verified Apple M4 native Metal 3 shader receipt (`1080p` physical RD 12, `30/30` valid, `3/3` per arm, `89f8c2e3`, `bloodstream@0.0.3` + `vessel@0.0.2`) lives in `tests/bench/receipts/mc264_air_1080p_bloodstream_v2.json`.
10. **Streaming GPU texture/UBO updates, `Gpu.post_pass_ex`, read-only sharing, and terrain-pass bindings (`#638`, done):**
    - **In-place texture writes:** `Gpu.texture_write_rgba8(tex_id, x, y, width, height, rgba)` (`.Render`, client-only, owner-only, overflow-safe bounds) emits `RES_WRITE_TEXTURE_SUBRECT` (`12`) into `MRHI_NS_TEXTURE | tex_id`. Both `VulkanCommandEncoder.writeToTexture` and `MetalBackend.writeToTexture` stage pixels through fence-gated transient memory onto the GPU command stream. Ready textures with no earlier queued upload push straight into the shared `MRHI` arena.
    - **3-frame host-ringed UBOs:** `Gpu.ubo_create(size_bytes)`, `Gpu.ubo_write(ubo_id, offset, data)`, and `Gpu.ubo_destroy(ubo_id)` allocate handles in `MRHI_NS_UBO` (`0x5000_0000`) via `RES_CREATE_BUFFER` (`4`), `RES_WRITE_BUFFER` (`5`), and `RES_DESTROY_BUFFER` (`6`). Logical sizes are `1..=65,536` B (`64 KiB`), capped at `32` live per mod and `128` globally. Backing buffers are zero-initialized, rounded up to `16` B (`std140`), and bound at offset `0` (satisfying 256 B Vulkan/Metal `minUniformOffsetAlignment`). `RenderpearlWorldBridge` keeps a 3-frame `GpuBuffer[3]` ring plus a direct `ByteBuffer` shadow per UBO, coalesces writes per drain into one 4-byte-aligned (16-byte-aligned on rotation) upload, rotates at most once per frame to prevent WAR hazards while preserving untouched bytes on partial writes, and auto-frees on mod unload, reload, quarantine, pack swap, or shutdown.
    - **Pre-`LevelRenderer.render` drain:** At the end of `HOOK_FRAME_BEGIN`, `rt_flush_mrhi_resources` drains queued texture/UBO/mesh resource commands onto `clientCmd`. `Mc264Adapter.onFrameBegin` calls `RenderpearlWorldBridge.beginFrame()` before `runtime.onFrameBegin(...)` and `flushPendingResources(...)` right after `drainClientCommands()` (before `LevelRenderer.render`, deferring `encoder.submit()` to `Minecraft.renderFrame()`).
    - **Extended `Gpu.post_pass_ex` (`u3..u6`):** `Gpu.post_pass` is unchanged. `Gpu.post_pass_ex` adds up to `4` `GpuBinding` entries at `set = 0`, bindings `3..=6` (`GPU_BIND_TEXTURE = 1`, `GPU_BIND_UBO = 2`, and `GPU_BIND_OPAQUE_DEPTH = 3`), packed as 2 bits per slot into `RES_CREATE_POST_PASS` `flags` bits `16..23`. `RenderpearlBuiltinPipelines.compilePostPass` validates `u0..u6` and push constants against `SpvModule.reflect()` (rejecting `set != 0`, undeclared or missing extra bindings, type mismatches, non-2D sampled images, descriptor arrays, and oversized/unaligned push constants). `build_mrhi_post_stream_ex` skips passes whose bound resources are not yet ready or were destroyed, and `RenderpearlMrhiReplayer` rejects closed, non-`USAGE_UNIFORM`, or out-of-bounds uniform bindings with `MrhiException`.
    - **Pre-translucent opaque depth (`gpu_bind_opaque_depth`, `#789`):** `marrow.gpu_bind_opaque_depth(binding)` creates a `GpuBinding` with `kind = GPU_BIND_OPAQUE_DEPTH` (`3`), `flags = 0`, and `handle = 0` for `Gpu.post_pass_ex` slots `u3..u6` only (rejected by `Gpu.terrain_set_bindings`, `Gpu.resource_share`, and `Gpu.resource_lookup`; zero `SDK_SCHEMA_HASH` or `ABI_SCHEMA_HASH` change, zero new capability or `HOOK_*` bit, keeping `v0.3.8` `.clot`s wire-compatible). `build_mrhi_post_stream_ex` binds built-in handle `MRHI_HANDLE_OPAQUE_DEPTH_COPY` (`0x4000_000F`) with `MRHI_HANDLE_SAMPLER_NEAREST` (clamp-to-edge, same size, `D32_FLOAT` format, and reverse-Z convention as `u2` `MAIN_DEPTH`). Nothing is allocated or copied when unused. Passes queued in `on_frame_begin` emit a 16-byte `CMD_MRHI_RESOURCE` sub-op `MRHI_RES_REQUEST_OPAQUE_DEPTH = 15` during `rt_flush_mrhi_resources` so capture runs on the same frame; passes queued later in `on_world_render_instanced` (after `LevelRenderer.render`) fall back to `MAIN_DEPTH` on the first uncaptured vanilla frame and latch capture for subsequent frames, disarming and freeing `marrow_opaque_depth_copy` after a frame with no use and on resize, disconnect, world change, `resetUserResources()`, or `close()`. In `LevelRenderer.lambda$addMainPass$0`, capture runs after `executeSolid` (solid/cutout terrain, solid entities/block entities, opaque quad particles, and opaque LOD) and `blitSky`, and before translucent terrain, translucent features, and translucent particles (such as campfire smoke, which uses `SingleQuadParticle.Layer.TRANSLUCENT`): classic transparency closes the main `RenderPass`, runs `copyTextureToTexture` outside any render pass (with `RenderAccelState.opaqueDepthCaptureArmed` keeping depth `STORE` in `RenderpearlFrameAccel.createMainRenderPass`), reopens with `LOAD`, and re-binds `RenderSystem.bindDefaultUniforms` plus `WaterMaskSampler`; OIT (Improved Transparency) copies directly before `executeOit` after the main pass has already closed. On both Vulkan and native Metal 3, `MainTarget`'s `D32_FLOAT` depth carries `USAGE_COPY_SRC` (`15`) and `marrow_opaque_depth_copy` uses `USAGE_TEXTURE_BINDING | USAGE_COPY_DST` (stencil-bearing formats are skipped and fall back to `MAIN_DEPTH`). The first-person hand and held items render after `LevelRenderer.render` and `onWorldPost` inside `GameRenderer.render3dHud`, so they are excluded from both `u2` and the opaque-depth copy. When a native Bloodstream v2 Look renders the frame, `RenderpearlWorldBridge` borrows `BloodstreamTargets.opaqueDepthView` directly with zero extra allocation or copy (when live and matching size/format); external `BSZP` `.zip` packs (whose `depthtex1` is forward-Z and optionally skipped) and any unavailable/failed copy fall back to `MAIN_DEPTH`.
    - **Extended `FrameUbo` (`u0`, `256` B `std140`):** Bytes `0..128` stay identical (`viewProj@0`, `camPosFov@64`, `viewportTimePt@80`, `camRotRd@96`, `lightEnv@112`) so existing 128 B shaders stay compatible on Vulkan and Metal 3 without recompiling. Bytes `128..256` append unmodified vanilla atmosphere state captured by `Mc264Atmosphere` before fog overrides apply: `fogColor@128` (`vec4`), `skyColorSun@144` (`vec4`: RGB + `sunAngle` rad), `sunriseColor@160` (`vec4`), `fogRanges@176` (`vec4`: `envStart, envEnd, rdStart, rdEnd`), `skyCloudRain@192` (`vec4`: `skyEnd, cloudEnd, cloudHeight, rainBrightness`), `depthFarTime@208` (`vec4`: `vanillaDepthFar, activeDepthFar, dayTime01, starBrightness`), `sunDirMoon@224` (`vec4`: vanilla `(-sin(sunAngle), cos(sunAngle), 0)` + `moonAngle` rad), and `atmoMeta@240` (`uvec4`: `cloudColorArgb`, `renderDist | (cloudRange << 16)`, `fogType`, `atmoFlags`).
    - **Read-only cross-mod sharing:** `Gpu.resource_share(key, kind, handle)` and `Gpu.resource_lookup(key, kind)` publish and resolve live textures or UBOs by `u64` key (`marrow.gpu_resource_key("mod:name")`, `xxh64`, matching `marrow.service_hash`; cap `256`). Only the owning mod may replace or unpublish (`handle == 0`); entries clear automatically on destroy, unload, reload, or quarantine. Consumers may bind shared handles in `Gpu.post_pass_ex` and cannot write, destroy (including `Gpu.tex_destroy`), or re-share them.
    - **Terrain-pass bindings (`Gpu.terrain_set_bindings`, `OP_GPU_TERRAIN_SET_BINDINGS = 0x063A`):** Client-only, `.Render`-gated, zero-allocation (4..36 B stack request), atomic per-mod replacement of up to `GPU_TERRAIN_MAX_BINDINGS = 4` mod-local slots (`0..=3`, pass `[]` to clear) accepting owned or `Gpu.resource_share`-published `tex_id` / `ubo_id` handles (`GPU_TERRAIN_MAX_MODS = 32` concurrent mods). Drains after resource creates/writes in `rt_flush_mrhi_resources` (before `LevelRenderer.render`) as a fixed 48-byte `CMD_MRHI_RESOURCE` sub-op `MRHI_RES_TERRAIN_BINDINGS = 14` (`subop: u32, flags: u32, mod_key: u64 = xxh64(mod_id, 0)`, plus `4 x 8 B` `(kind: u8, tex_flags: u8, reserved: u16, mrhi_handle: u32)`; `flags = 1` clears all). Auto-clears on resource destroy, `Gpu.resource_share` unpublish/replace (for non-owning consumers), mod unload, reload, quarantine, pack swap, or shutdown, with full `SimHost` parity (`sim_gpu_terrain_bindings`). Zero overhead and zero dummy GPU allocations when no active terrain hook declares bindings.

## Composable Terrain Shader Hooks (`#641`, `#762`)

Mods extend Minecraft `26.4.1` terrain shading without replacing `assets/minecraft/shaders/core/terrain.{vsh,fsh}` by shipping either or both self-contained GLSL snippets in `ASSET_VFS` (or a resource pack):

- `assets/<mod_id>/shaders/terrain_hook.vsh` defining `void marrow_terrain_vertex(inout MarrowTerrainVertex v)`
- `assets/<mod_id>/shaders/terrain_hook.fsh` defining `void marrow_terrain_uv(inout MarrowTerrainUv u)` (optional, pre-sample), `void marrow_terrain_fragment(inout MarrowTerrainFrag f)` (optional, post-sample), or both in the same file

`com.marrow.mc264.TerrainShaderHooks` discovers snippets at the start of `ShaderManager.loadConfigs` (ignoring the `minecraft` namespace; `131,072` char cap per snippet). When zero hooks are present, every hook point exits on a single volatile read: vanilla `core/terrain.{vsh,fsh}`, `TerrainShaderAccel`, and Bloodstream v2's precompiled `BloodstreamSpirv` pipelines remain untouched and byte-identical. When no mod defines `marrow_terrain_uv`, the UV-hook path is omitted completely and composed shaders stay byte-identical to the non-UV path.

### Execution Paths and Ordering

- **Deterministic order:** Snippets are sorted by `HostCoreRuntime.mountedModIdsInOrder()` (`SECT_MOD_TABLE` topological order across mounted `.clot` slots `0..1023`), followed lexicographically by any extra resource-pack namespaces.
- **Vanilla and `TerrainShaderAccel`:** `TerrainShaderAccel.transformShaderSource` applies compact 64-byte quad decode, pre-multiplied MVP, fast fog, and fast sampling first, then `TerrainShaderHooks` composes the hooks around `decodeVertex` (vertex), before the `Sampler0` lookup (`marrow_terrain_uv`, preserving both vanilla `sampleNearest`/`sampleRGSS` and `MARROW_FAST_TEXTURE_SAMPLING`), and before `#ifdef ALPHA_CUTOUT` (`marrow_terrain_fragment`). Extra VS-to-FS varyings (`location = 5..10`) are emitted only when at least one `terrain_hook.fsh` snippet is active; `location = 11` (`flat vec4 marrowThUvBounds`) and the 4-corner UV-bounds helper (standard and compact 64-byte quad variants) are emitted only when at least one `marrow_terrain_uv` hook is active; the 4-corner geometric normal helper is emitted only when a hook references `normal`.
- **Pre-sample UV derivatives and clamping (`marrow_terrain_uv`):** Before calling `marrow_terrain_uv`, the host computes `dFdx` and `dFdy` in uniform control flow from the untouched `texCoord0` (or Bloodstream `vUv`) and passes them to `sampleNearest` / RGSS / `textureGrad` so a 1-texel step never selects a blurry mip level. Between composed UV hooks, read-only fields of `MarrowTerrainUv` are restored so only `uv0` carries forward. After all UV hooks run, each modified axis of `uv0` is sanitized against `NaN`/`Inf` (falling back to the original coordinate) and clamped to the host's `uvBounds` inset by `0.5 / atlasSize` (collapsed to the midpoint when a span is narrower than 1 texel) to prevent bleeding into neighboring atlas sprites; untouched axes stay exact. The resulting clamped `uv0` is also passed to `marrow_terrain_fragment` (`f.uv0`) and Bloodstream's `bsEncodeTerrainGbuf` (so Auto-PBR micro-normals stay locked to the shifted texels).
- **Subdivided foliage `uvBounds` (`#640`):** `uvBounds` is the `min`/`max` of the 4 corner UVs of the emitted `BakedQuad` (matching Bloodstream's `vUvBounds`, with zero extra vertex-buffer data). When `TerrainStrandSubdivider` splits a quad, `uvBounds` covers that sub-quad (the strand's `[uMin, uMax)` columns for `FLAG_MULTI_STRAND` faces and the vertical tier's `[r0, r1)` rows), not the whole parent sprite: `TerrainVertexBuffer` does not store the parent sprite rect, all 32 bits of `packedData2.w` (`auxBits` v1) are used without storing tier `[r0, r1)`, extrapolating `U` from `uMin`/`uMax` is unsafe for partial-UV parent quads, and strands split on zero-adjacency seams or valleys (`FLAG_OPEN_EDGES == 0`) can border another opaque strand.
- **Bloodstream v2 (lazy recompilation):** `marrow-agent-core.jar` bundles the 8 Bloodstream terrain GLSL sources under `META-INF/marrow/shaders/bs/` (including `shadow_cutout.frag`). When `TerrainShaderHooks.activePlan().generation()` changes and is non-empty, `BloodstreamPipelines` lazily recompiles `bs:terrain_gbuf_solid`, `bs:terrain_gbuf_cutout`, `bs:shadow_terrain_solid`, and `bs:shadow_terrain_cutout` via `BloodstreamShaderc` (Vulkan 1.0 SPIR-V, cached under `<gameDir>/.marrow/shader-cache/terrain-hooks/`). Vertex-only plans keep precompiled G-buffer and shadow fragment SPIR-V; post-sample fragment-only plans keep precompiled shadow pipelines; plans with `marrow_terrain_uv` also recompile `bs:shadow_terrain_cutout` (`shadow_terrain.vert` with extra varyings at `location = 3..7` and `shadow_cutout.frag` using `textureGrad` and `bsTime()` from `BsFrame`, splicing only UV-bearing snippets) so cutout shadows match shifted alpha, while keeping precompiled `bs:shadow_terrain_solid` when no vertex hook is active. Extra G-buffer varyings use `location = 8..11` (reusing existing `vUvBounds` at `location = 6`). When all hooks are removed, the precompiled base pipelines are restored. (Translucent `bs:water` and `bs:shadow_color` and external `BSZP` `.zip` shaderpacks are not rewritten.)
- **Early-Z safety:** Fragment-stage snippets that reference `discard` or `discardFrag` emit `// MARROW_TERRAIN_NO_EARLY_Z` (skipping `TerrainShaderAccel` early-Z injection) and strip `layout(early_fragment_tests) in;` from `terrain_gbuf_solid.frag`. Non-discarding UV and fragment hooks keep hardware early-Z.

### Shared GLSL Structs

```glsl
struct MarrowTerrainVertex {
    vec3 blockOffsetPos; // block origin inside 16^3 section (includes vanilla random offset)
    vec3 localPos;       // vertex position inside 16^3 section (mutate to displace; bakedPos = localPos - blockOffsetPos)
    ivec3 chunkPos;      // section origin in world block coordinates
    ivec3 cameraBlockPos;// floor of camera world block coordinates
    vec3 cameraOffset;   // -fract(cameraPos)
    vec2 uv0;            // block atlas UV (mutable)
    vec2 uv2;            // raw lightmap UV in [0, 1] (0..240/255, mutable)
    vec4 color;          // vanilla: tint * brightness; Bloodstream: vec4(tint, 1.0) (mutable)
    vec3 normal;         // outward geometric unit normal (mutable; populated when referenced)
    uint matBits;        // packedData2.z (TerrainMaterialClassifier, FLAG_HAS_TAG = 1u << 31u)
    uint auxBits;        // packedData2.w (TerrainStrandSubdivider v1 or 0)
    int cornerId;        // gl_VertexIndex & 3
    float gameTime;      // seconds (vanilla GameTime * 1200.0; Bloodstream bs.camOffset.w)
    bool isShadow;       // true in Bloodstream shadow_terrain_solid / shadow_terrain_cutout
    bool replaceWave;    // set true to skip Bloodstream's built-in bsEvalTerrainWave for this vertex
};

struct MarrowTerrainUv {
    vec2 uv0;            // block atlas UV before sampling (mutable; clamped to uvBounds by host)
    vec4 uvBounds;       // flat vec4(min.xy, max.xy) of this BakedQuad face in the atlas (read-only)
    vec2 atlasSize;      // block atlas size in texels via max(vec2(textureSize(..., 0)), vec2(1.0)) (read-only)
    vec3 localPos;       // interpolated post-vertex-hook position inside 16^3 section (read-only)
    vec3 blockOffsetPos; // flat block origin inside 16^3 section (read-only)
    ivec3 chunkPos;      // flat section origin in world block coordinates (read-only)
    uint matBits;        // flat packedData2.z (read-only)
    uint auxBits;        // flat packedData2.w (read-only)
    float gameTime;      // seconds (vanilla GameTime * 1200.0; Bloodstream bs.camOffset.w) (read-only)
    bool isCutout;       // true on alpha-cutout terrain variants and bs:shadow_terrain_cutout (read-only)
};

struct MarrowTerrainFrag {
    vec4 color;          // vanilla: atlas * vertexColor (pre-fog); Bloodstream: vec4(atlas.rgb * tint, atlas.a) (mutable)
    vec2 uv0;            // sampled block atlas UV (post-marrow_terrain_uv and clamped when active)
    vec2 uv2;            // interpolated raw lightmap UV in [0, 1] (0..240/255)
    vec3 localPos;       // interpolated post-hook position inside 16^3 section
    vec3 blockOffsetPos; // flat block origin inside 16^3 section
    ivec3 chunkPos;      // flat section origin in world block coordinates
    ivec3 cameraBlockPos;// floor of camera world block coordinates
    vec3 normal;         // flat outward geometric unit normal (mutable in Bloodstream G-buffer)
    uint matBits;        // flat packedData2.z
    uint auxBits;        // flat packedData2.w
    float gameTime;      // seconds
    bool isCutout;       // true on alpha-cutout terrain variants
    bool discardFrag;    // set true to discard this fragment
};
```

### Custom Bindings, Isolation, and Fail-Closed Rules

Declare mod-local bindings (`0..3`, matching `Gpu.terrain_set_bindings`) at top level (outside `#if`) immediately before a `std140` UBO with an instance name or a `sampler2D` (use `textureLod` or `texelFetch` in vertex hooks):

```glsl
// @marrow bind 0 ubo
layout(std140) uniform VentoParams {
    vec4 windDirSpeed;
} vento;

// @marrow bind 1 sampler2D
uniform sampler2D uWindField;
```

- **Slot assignment (`set = 0`):** Each mod's `(mod_id, local_slot)` maps deterministically in topological order to `MarrowTerrainB<g>` (shared when a mod's `.vsh` and `.fsh` declare the same slot with the same kind; mismatched kinds reject the conflicting snippet). Vanilla `PipelineBuilder.generateBackendCreateInfo` receives an extended `BindGroupLayout` only when a `core/terrain` plan declares bindings, and assigns sequential `set = 0` indices to reflected descriptors. Bloodstream v2 binds `MarrowTerrainB<g>` at explicit `set = 0, binding = 4 + g`.
- **Global budget:** Up to `8` composed custom bindings on Vulkan (`MAX_GLOBAL_BINDINGS`, Bloodstream `4..11`) and `4` on Metal 3 (`MAX_METAL_GLOBAL_BINDINGS`) so vanilla `core/terrain` (up to 12 descriptors without OIT) stays inside `0..15`, below `MetalNative.VBO_SLOT_BASE = 16` and Metal's 16-sampler limit. Later snippets exceeding the budget are dropped with `TERRAIN_HOOK_REJECTED`.
- **Safe fallbacks:** Unbound, unready, kind-mismatched, or closed handles bind a lazily allocated zeroed `64 KiB` UBO or `1x1` zeroed `RGBA8_UNORM` texture (created outside any `RenderPass` during `flushPendingResources`, `onShaderConfigsApplied`, or before Bloodstream's shadow pass). Textures use the sampler matching their `TEX_FLAG_LINEAR` and `TEX_FLAG_REPEAT` upload flags.
- **Symbol isolation and restrictions:** All top-level functions, structs, globals, `const`s, and UBO instance names are prefixed with `marrow_th_<idx>_` (member accesses after `.` and struct/UBO field names stay untouched), and snippet-local `#define` macros are `#undef`'d at the end of each snippet. Snippets must be valid in both GLSL 330 and GLSL 450 and may not use `#version`, `#extension`, `#include`, `#pragma`, `#line`, `#undef` of external macros, `main`, `gl_Position`, `gl_FragDepth`, undeclared `uniform`/`layout`, top-level `in`/`out`, `buffer`, `shared`, `subpassInput`, images, or non-2D samplers.
- **Fail-closed compilation:** Each snippet is validated incrementally with `lwjgl-shaderc` against both a standalone GLSL 330 (Vulkan 1.2, auto-bind) and GLSL 450 (Vulkan 1.0, `SPV`-validated) harness containing only the shared struct and declared bindings, catching accidental references to vanilla-only or Bloodstream-only globals. Failing snippets are dropped individually with `TERRAIN_HOOK_REJECTED` (and `BS_TERRAIN_HOOK_REJECTED` in Bloodstream). If a specific vanilla `core/terrain` pipeline variant still returns `CompiledRenderPipeline.Pending.NULL`, `TerrainShaderHooks.retryIfFailed` logs `TERRAIN_HOOK_FALLBACK` and retries once with the unhooked base `core/terrain.{vsh,fsh}`.