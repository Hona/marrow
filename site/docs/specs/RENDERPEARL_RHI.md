# Renderpearl RHI Contract (Minecraft 26.4.1, Vulkan and Native Metal)

Status: **Live on Minecraft `26.4.1` (Vulkan on Windows/Linux, native Metal 3 on macOS, `MRHI` v1 3D/VFX/UI, `GET /screenshot`, Bloodstream v2 native HDR, and the `BSZP` v1 `.zip` shaderpack runner on Vulkan; Metal 3 `UNORM16`/`SNORM` compiled on Apple M4, live macOS capture pending). Native OpenGL (`gl_dispatch.c`, OS GL linking, and `gl_api` in `agent`, `ui`, and `runtime`) is retired; legacy pure-Blood `gl_api` remains frozen pending removal.**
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

## Cutover Sequence (Aligned with `plan.md`)

1. **After M1.3 (`com.marrow.mc264`):** Wire a live `RenderpearlGpuDispatch` layer backed by `RenderSystem.getDevice()` for Vulkan (Windows/Linux) and add `FrontendGpuSurface.present()` timing to `BenchProbeAgent.java`.
2. **macOS native Metal backend (done):** `MetalBackend` (`host/src/mc264/java/com/marrow/mc264/metal/`) and `packages/engine/sys/c/metal_dispatch.{h,m}` run unmodified Minecraft `26.4.1` on Apple M4 with `0` `MTL_DEBUG_LAYER=1` errors, `0..8` MRT, depth-only passes, `depthBias`, front/back `StencilTest`, `TRIANGLE_FAN` expansion, fence-gated 4 MiB transient slabs, and `HostCoreAgent` wiring (no silent fallback).
3. **World-render bridge & `CMD_MRHI_SUBMIT` (done):** `RenderpearlWorldBridge` exposes reserved `MRHI` handles `1` (`MAIN_COLOR`), `2` (`MAIN_DEPTH`), `3` (`FRAME_UBO`, 128 B `std140`), `4` (`SAMPLER_NEAREST`), and `5` (`SAMPLER_LINEAR`) for clamp-to-edge sampling, plus built-in repeat samplers `MRHI_HANDLE_SAMPLER_NEAREST_REPEAT` (`0x4000_0007`) and `MRHI_HANDLE_SAMPLER_LINEAR_REPEAT` (`0x4000_0008`) selected from each uploaded texture's `TEX_FLAG_LINEAR` and `TEX_FLAG_REPEAT` bits in `mesh_draw_instanced` and `vfx_draw`, and built-in `Vertex32` pipelines `MRHI_HANDLE_PIPE_V32_CUTOUT` (`0x4000_0009`, `albedo.a < 0.1` discard) and `MRHI_HANDLE_PIPE_V32_TRANSLUCENT` (`0x4000_000A`, `BlendFunction.TRANSLUCENT`, depth write off) alongside `MRHI_HANDLE_PIPE_V32_OPAQUE` (`8`, zero discard, 112 B push constants), and `MRHI_HANDLE_PIPE_VFX_DASH_ALPHA` (`0x4000_000C`) and `MRHI_HANDLE_PIPE_VFX_DASH_ADDITIVE` (`0x4000_000D`) for the hidden, dashed parts of `BEAM_XRAY_DASH` segments (reversed-Z `LESS_THAN`, depth write off), with user handles starting at `16`. Blood submits inline `MRHI` v1 streams over the client command ring via `CMD_MRHI_SUBMIT` (opcode `38`, `16..=CMD_MAX_PAYLOAD_BYTES`, zero raw pointers), drained and replayed on the same frame in `Mc264Adapter.onWorldPost()`. Built-in fullscreen Look grading uses `MRHI_HANDLE_PIPE_LOOK_GRADE` (`0x4000_0005`, `look_grade.frag`, 32 B push constants, `MRHI_SUBMIT_FLAG_COPY_SCENE_COLOR`) on `HOOK_WORLD_POST` when a Look or built-in preset is active, and emits nothing when disabled.
4. **OpenGL retirement (core done, `gpu`/`bloodstream` remaining):** `packages/agent/agent`, `packages/engine/ui` (now zero-FFI pure Blood), and `packages/runtime` no longer depend on `gl_api`. `packages/engine/sys/c/gl_dispatch.c`, `mrt_gl_*`, and OS OpenGL linking (`opengl32`, `OpenGL.framework`, `libGL`, `libgl-dev`) are deleted. Bloodstream's native HDR engine and `BSZP` v1 `.zip` shaderpack runner now execute on `Renderpearl` / SPIR-V (items 7 and 8); legacy pure-Blood `packages/engine/gl_api` remains frozen pending final removal, while `packages/engine/gpu` provides pure-Blood shader state, `BSV2`/`BSZN` packing, and pure-CPU beam/mesh layout helpers.
5. **Shared-memory 3-frame `MRHI` arena (done):** `RenderpearlWorldBridge` allocates a `64 B` header plus `3 x 4 MiB` (`12 MiB`) `Arena.global()` `MemorySegment` registered via `mrhi.arena_region`. The header holds per-slab `u64 host_drained_count[3]` watermarks (offsets `0`, `8`, `16`), and the runtime rotates slabs on `frame_index` changes (independent of `marrow.agent`) only after the target slab is drained, counting and logging any dropped submit. `CMD_MRHI_SUBMIT` and `CMD_MRHI_RESOURCE` (including custom SPIR-V `RES_CREATE_MATERIAL_VFX` and `RES_CREATE_POST_PASS`) with `MRHI_SUBMIT_FLAG_ARENA = 4` pass only a 16-byte `(slot, offset, len, reserved=0)` descriptor on `clientCmd` (zero raw pointers, zero `ByteBuffer.allocateDirect`), lifting world streams from `60 KiB` to `1 MiB`, UI batches from `1,000` to `16,384` instances, and upload chunks from `16 KiB` up to the full remaining usable slab (`3 MiB` per `4 MiB` slab after the `1 MiB` reserve). Post-GUI UI uses its own 3-frame `uiDynVboRing` so combined 3D and UI frames keep full 3-frame buffering.
6. **Tiled `ui48` mega-atlases and vanilla item-icon baking (done):** Because vanilla `26.4.1` `VulkanGpuTextureView` only emits `VK_IMAGE_VIEW_TYPE_2D` (`1`) or `VK_IMAGE_VIEW_TYPE_CUBE` (`3`), never `VK_IMAGE_VIEW_TYPE_2D_ARRAY` (`5`), `PIPE_UI48` uses `texelFetch`-clamped tiled `sampler2D` mega-atlases updated via `RES_WRITE_TEXTURE_SUBRECT` (sub-op `12`): `u1` (`TEX_UI_FONT`) switches between single-page ASCII and a `4096x2048` (`8x4` of `512x512`, all 32 pages) Unicode atlas via `pc.viewport.w`; `u4` (`MRHI_HANDLE_TEX_UI_SPRITE = 0x4000_0006`) holds a lazily created `4096x4096` (`2x2` of `2048x2048`, layers `0..3`) custom 2D sprite atlas; and `u3` (`TEX_UI_ITEM`) is a lazily created `4096x4096` (`64x64` grid of `64x64` cells, `4,096` slots) atlas filled on demand via `RES_BAKE_ITEM_ICON` (sub-op `13`) by `RenderpearlItemIconBaker` using vanilla's `ItemModelResolver`, `Lighting`, and `FeatureRenderDispatcher` (up to 64 bakes/frame, 32 KiB `64x64` scratch color+depth, zero CPU readback, skipping the legacy `client.jar` PNG scan).
7. **Bloodstream v2 native HDR shader engine (done):** `com.marrow.mc264.bloodstream` runs a standalone 11-pass deferred/forward-hybrid HDR pipeline directly on `Renderpearl` (Vulkan on Windows/Linux, native Metal 3 via SPIRV-Cross on macOS; 37 precompiled GLSL 450 SPIR-V modules in `host/src/mc264/shaders/bs/`, built by `host/src/compile-bs-shaders.ps1`, single subpass, `<= 4` MRT, `set = 0` bindings `0..15`, `D32_FLOAT` depth, `RG11B10_FLOAT` HDR/bloom targets, `RGBA16_FLOAT` TAA history). Control flows from Blood via a zero-allocation 512-byte `BSV2` (`0x3256_5342`) packet on `CMD_MRHI_RESOURCE` sub-op `MRHI_RES_BLOODSTREAM_STATE = 20` (`MRHI_HANDLE_BLOODSTREAM_STATE = 0x4000_0100`), preserving `ABI_SCHEMA_HASH` and `SDK_SCHEMA_HASH`. When `bloodstream.v2_host=1` is set, legacy `PIPE_LOOK_GRADE` is bypassed; when disabled or set to `Off` or vanilla peek, every hook short-circuits to unmodified vanilla rendering. Includes zero-remesh `UberGpuBuffer` reversed-Z CSM shadows (1/2/4 cascades, `drawIndexedIndirect` on Vulkan / `drawIndexed` on Metal, optional `1024x1024` colored translucent shadows, entity/block-entity shadows, and toggleable far-cascade caching), 4-MRT G-buffer with `TextureAtlas` Auto-PBR/glowing-ore LUT and waving foliage, cached `192x108` Hillaire sky-view LUT, half-res 32-bit VBSSGI + GTAO, fused half-res volumetric clouds (blocky 3D voxel, Nubis cumulus, painterly, storm) and shadow-sampled god rays, wall-occluded `64x32x64` (`512x256` tiled 2D) colored voxel blocklight + handheld/mod lights, forward HDR water (refraction, Beer-Lambert absorption, caustics, foam, SSR with `0` steps on `Flash`, Snell's window) and stained glass, Halton(2,3) TAA + RCAS, 5-level separate-texture bloom (`2` levels on `Flash`) + `1x1` auto-exposure, optional stylized post (Kuwahara, tilt-shift/bokeh DoF, heat haze, motion blur), 6 tonemappers, 6 live transitions, `V` split-screen wipe, and 4-frame ring-buffered `GpuQueryPool` per-pass telemetry published to `bloodstream.gpu_stats`.
8. **Bloodstream `BSZP` v1 `.zip` shaderpack runner (live on Vulkan; Metal 3 compiled, live capture pending):** `com.marrow.mc264.bloodstream.zip` (`BloodstreamZipRunner`, `BloodstreamShaderc`, `BloodstreamZipUniforms`, `BloodstreamZipTargets`) and `com.marrow.hostcore.BszpBundle` (verified by `BszpBundleTest`) execute external OptiFine/Iris `.zip` shaderpacks directly on `Renderpearl` with zero OpenGL and unchanged `ABI_SCHEMA_HASH` / `SDK_SCHEMA_HASH`. Selecting a pack in the `B` drawer (`Zip` filter) or via `bloodstream.zip_pack` lowers paired stages to Vulkan GLSL 450, writes an atomically cached `.bszp` bundle under `<gameDir>/.marrow/shader-cache/bszp/`, and sends an inline `BSZN` v1 notification over `CMD_MRHI_RESOURCE` sub-op `MRHI_RES_BLOODSTREAM_ZIP = 21` (`MRHI_HANDLE_BLOODSTREAM_ZIP = 0x4000_0101`). The host reads bundles with strict `NOFOLLOW_LINKS` and `toRealPath` containment, compiles GLSL 450 to SPIR-V in parallel via bundled `lwjgl-shaderc` with SHA-256 atomic disk caching, manages ping-pong `colortex0..15` with lazy per-pass mipmap generation and a block-ID LUT, and evaluates zero-alloc `std140` and custom-uniform expressions. Four packs are verified live on `26.4.1` Vulkan: Complementary Reimagined `r5.10.1` (`28/29` at 4-MRT, MAE `0.0111`, PSNR `33.1 dB`), Complementary Unbound `r5.10.1` (`28/29` at 4-MRT, MAE `0.0405`), BSL `v10.1.10` (`28/28`, SSIM `0.923`, MAE `0.0408`), and MakeUp-UltraFast `9.6b` (`25/25`, MAE `0.0344`, PSNR `25.0 dB`). Missing `gbuffers_terrain` or any failing core pass (`gbuffers_terrain`, `deferred*`, `composite*`, `final`) fails closed cleanly to vanilla and reports the diagnostic via `bloodstream.zip_status` and `bloodstream.zip_error` (verified on Mellow `3.5.1`: `sampler3D`; Bliss `2.1.2`: `highp` builtin overload; photon `v1.4`: struct varyings). Metal 3 `UNORM16`/`SNORM` pixel formats (plus `RG8_UINT`, `RG8_SINT`, and `RGB10A2_UINT`, IDs `34..45`) are supported via `#317` and reused by `#316`; live macOS Bloodstream capture is pending.
9. **Benchmarks (recorded):** Initial 3-trial pinned-camera `26.4.1` receipts live in `tests/bench/receipts/mc264_blade_1080p.json` and `tests/bench/receipts/mc264_air_720p.json`. Verified Bloodstream v2 and `BSZP` v1 RTX 5070 Ti Vulkan receipts (`1080p` RD 12 `66/66`, `3440x1440` RD 12 `42/42`, `1080p` RD 24 `18/18`, Iris `1.12.5` swap `6/6`, and `S2`/`S3`/`S4` scenes `75/81`) live in `tests/bench/receipts/mc264_adais_*.json`.