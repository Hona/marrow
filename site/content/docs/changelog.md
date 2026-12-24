---
title: Changelog
description: What changed in Marrow, newest first.
layout: changelog
---

## 2026-12-24 v0.3.3

### Highlights

- **Working End-to-End Minecraft 26.4.1 Boot and Content**: Fixes the boot, join, HUD, and block-registration bugs in `v0.3.2`. Real fused Blood mods (`vitals`, `showcase`, `ember`) now boot, pass the `MHS1` handshake, mount `marrow:virtual` assets, place custom blocks, and render live `PIPE_UI48` HUDs on both macOS native Metal 3 and Windows Vulkan `1.4.357`. ([#117](https://github.com/MarrowMC/marrow/pull/117), [#127](https://github.com/MarrowMC/marrow/pull/127))
- **Native Renderpearl `GET /screenshot`**: The headless agent HTTP API now captures full and cropped PNG screenshots directly from `Renderpearl` on Vulkan and native Metal 3 using a zero-AWT, zero-OpenGL encoder, with atomic file handoff and strict `400`/`401` guards. ([#119](https://github.com/MarrowMC/marrow/pull/119))
- **Live Player Locomotion, Entity Mirror, and Custom Entities**: Wires live player locomotion, the `MEM1` entity mirror, and custom `26.4.1` entity registration across SDK, runtime, and `Mc264Adapter`. ([#111](https://github.com/MarrowMC/marrow/pull/111))

### Host and Minecraft 26.4.1

#### Improvements

- Bundle `lib/libmarrow_metal.dylib` inside `macos-arm64` release archives. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Add `MHS1` handshake timeout enforcement and mandatory release changelog validation in CI. ([`76347e5`](https://github.com/MarrowMC/marrow/commit/76347e50))
- Bump CI and release toolchain to Blood `0.0.22` for Windows build compatibility. ([`2d2f5de`](https://github.com/MarrowMC/marrow/commit/2d2f5de9))

#### Bug fixes

- Fix re-entrant `LinkageError` on `Mc264Hooks` by skipping `com/marrow/`, `java/`, `jdk/`, and `sun/` in `tx264` and initializing `Mc264Hooks` and `ClassFileHooker` before `addTransformer`. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Register `26.4.1` classfile transformers and `MetalBackendAgent` before loading `Mc264Adapter` so `ClientboundCustomPayloadPacket` is patched before `MHS1` join packets encode. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Initialize the native runtime in `Mc264Adapter.onClientInit`, sync viewport/DPI and mouse position into `InputDpiNormalizer`, and write clamped `HF_DT_SEC` in `HostCoreRuntime.onFrameBegin`. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Fix the inverted third argument (`renderGui`) on `Gui.extractRenderState` and gate mod HUDs on `renderLevel && !hudHidden` (or an open Marrow screen) so HUDs render in-world and stay hidden on `Loading terrain` and menu screens. ([#117](https://github.com/MarrowMC/marrow/pull/117), [#124](https://github.com/MarrowMC/marrow/pull/124))
- Register custom `BlockState`s in `Block.BLOCK_STATE_REGISTRY`, register block items in `Item.BY_BLOCK`, and call `runtime.installIntoBridge()` so `marrow:virtual` loads into `PackRepository` and placing custom blocks no longer disconnects players on `block_update`. ([#127](https://github.com/MarrowMC/marrow/pull/127))

### Runtime, Rendering, and Agent

#### Improvements

- Add async `Renderpearl` `GET /screenshot` readback (`RES_CAPTURE_SCREENSHOT`) with `?region=x,y,w,h` cropping, 5-second timeout, and pure-Java `Deflater`/`CRC32` PNG encoding. ([#119](https://github.com/MarrowMC/marrow/pull/119))
- Check `clientCmd` free space with `4 KiB` headroom before pushing resumable `MRHI` upload chunks so normal backpressure no longer increments `dropped_commands`. ([#119](https://github.com/MarrowMC/marrow/pull/119))
- Reuse a persistent `60 KiB` `mrhi_scratch` buffer on `HostBridge` across world, post-pass, and UI `MRHI` flushes instead of allocating every frame. ([#124](https://github.com/MarrowMC/marrow/pull/124))

#### Bug fixes

- Apply pending Minecraft `ascii.png` font uploads in `maybe_init_gl` when running on `26.4.1` without legacy OpenGL. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Map `Gpu.particles_draw` `blend == 1` to additive and keep `blend == 0` (alpha) and `blend == 2` (cutout) on `GPU_MAT_VFX_ALPHA`. ([#119](https://github.com/MarrowMC/marrow/pull/119), [#124](https://github.com/MarrowMC/marrow/pull/124))

### CLI, Docs, and Site

#### Improvements

- Add `marrow logo` with a deterministic 3D isometric ray-traced icon renderer. ([#113](https://github.com/MarrowMC/marrow/pull/113), [#125](https://github.com/MarrowMC/marrow/pull/125))
- Align `/docs`, `/api`, scrollbars, and the shared `TopNav` header with the Marrow Design Bible, and add structured GitHub issue forms, PR template, and `CONTRIBUTING.md`. ([#110](https://github.com/MarrowMC/marrow/pull/110), [#112](https://github.com/MarrowMC/marrow/pull/112), [#114](https://github.com/MarrowMC/marrow/pull/114), [#118](https://github.com/MarrowMC/marrow/pull/118), [#120](https://github.com/MarrowMC/marrow/pull/120), [#121](https://github.com/MarrowMC/marrow/pull/121))

## 2026-12-24 v0.3.2

### Highlights

- **Minecraft 26.4.1 on JDK 25 FFM**: Marrow now targets unobfuscated Minecraft `26.4.1` using JDK 25 FFM and `java.lang.classfile` hooks, with no JNI, reflection, or mapping files. Legacy `1.7.10`, `1.21.1`, and `26.1.2` stay preserved on the `archive/legacy-multi-version` branch. ([`27dafb0`](https://github.com/MarrowMC/marrow/commit/27dafb0b), [`3f2a0a4`](https://github.com/MarrowMC/marrow/commit/3f2a0a45), [`cda1732`](https://github.com/MarrowMC/marrow/commit/cda17328))
- **Prebuilt Stable Releases and Side-by-Side Runtimes**: Run `install.sh` or `install.ps1` to download a SHA-256-verified `stable` release into `runtimes/<version>/` with `26.4.1` host hooks already bundled, so players only need JDK 25. Pin a release with `MARROW_VERSION`, keep your current default with `MARROW_NO_DEFAULT=1`, or build `main` from source with `MARROW_CHANNEL=nightly`. ([`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- **Strict Versioning, World Protection, and Server Handshake**: Mods declare `sdk: "^0.3.1"` in `marrow.blood`, and fused `.clot` packs carry `MMET` v1 metadata so mismatched Minecraft, SDK, or ABI versions fail fast with clear fix messages. Worlds record `.marrow/pack.lock.json` to block accidental downgrades, and `marrow:handshake` checks required `.Both` mods while letting players keep their own client-only mods. ([`440f0d2`](https://github.com/MarrowMC/marrow/commit/440f0d25), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28), [`ec34a3f`](https://github.com/MarrowMC/marrow/commit/ec34a3f6), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- **Unified, Side-Scoped SDK v3**: One capability-split `namespace marrow` surface (153 ops, `.bmod` ABI v3) replaces SDK v1 and the `*V2` suffixes, with generated opcodes and `SDK_SCHEMA_HASH` checks on load. Client and server hook boundaries are enforced at both compile time and runtime, and denied calls fail loudly instead of returning silent defaults. ([`2f68072`](https://github.com/MarrowMC/marrow/commit/2f680728), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0), [#104](https://github.com/MarrowMC/marrow/pull/104))
- **Renderpearl MRHI and Native macOS Metal**: Mods can draw 3D geometry, VFX, and 2D UI on `26.4.1` through the zero-allocation MRHI command stream, built-in SPIR-V pipelines, and `RenderpearlWorldBridge`, plus a native macOS Metal 3 backend on Apple silicon. ([#66](https://github.com/MarrowMC/marrow/pull/66), [#97](https://github.com/MarrowMC/marrow/pull/97), [#100](https://github.com/MarrowMC/marrow/pull/100), [#108](https://github.com/MarrowMC/marrow/pull/108), [#109](https://github.com/MarrowMC/marrow/pull/109))

### Breaking changes

- **Minecraft `26.4.1` and JDK 25 only**: Removed `1.7.10`, `1.21.1`, and `26.1.2` adapters, Java 8, JNI, `MVMAP`, `MCPT`, `SymbolTable`, reflective `Proxy*Factory` bridges, and `marrow mvmap`. Use `archive/legacy-multi-version` (`9b5f0c51`) for older versions. ([`27dafb0`](https://github.com/MarrowMC/marrow/commit/27dafb0b), [`227e494`](https://github.com/MarrowMC/marrow/commit/227e494c), [`4587d49`](https://github.com/MarrowMC/marrow/commit/4587d49b), [`6dca18b`](https://github.com/MarrowMC/marrow/commit/6dca18b8), [`cf29a22`](https://github.com/MarrowMC/marrow/commit/cf29a22b), [`cda1732`](https://github.com/MarrowMC/marrow/commit/cda17328))
- **SDK v3 and `.bmod` ABI v3**: Deleted SDK v1, dropped `V2` suffixes (`Ui`, `Gpu`, `Data`, `SimHost`), merged `Gpu.texture_delete` into `Gpu.tex_destroy`, and bumped `ABI_VTABLE_VERSION` and `BMOD_ABI_VERSION` to `3` with exact `SDK_SCHEMA_HASH` verification during `0.x`. Rebuild all `.bmod` and `.clot` packs against `0.3.2`. ([`890e072`](https://github.com/MarrowMC/marrow/commit/890e0728), [`2f68072`](https://github.com/MarrowMC/marrow/commit/2f680728), [`99155d7`](https://github.com/MarrowMC/marrow/commit/99155d79), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0))
- **Pure-common `Core` and explicit `player_id`**: Moved client-only ops out of `Core` into `Ui` and `Gpu`, required explicit `player_id: u32` (`LOCAL_PLAYER_ID = 0`) on `player_pos`, `player_dim`, and `close_screen`, and added `Ui.close_local_screen()` for closing the local client GUI. ([`236b143`](https://github.com/MarrowMC/marrow/commit/236b143d), [`673c138`](https://github.com/MarrowMC/marrow/commit/673c1386), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508))
- **Mod-neutral core and open `PortBus`**: Removed hardcoded mod-specific rules and embedded bridges (Ender IO, Mekanism, JEI, Vessel, Bloodstream shader drawer) in favor of generic `ContainerTransfer` and namespaced `u64` `PortBus` domains. Moved `FACE_*` to `prim` and dropped `math` and `mesh` from `packages/sdk`. ([`1b8c1d3`](https://github.com/MarrowMC/marrow/commit/1b8c1d34), [`6d3a431`](https://github.com/MarrowMC/marrow/commit/6d3a4315), [`4d5bfd9`](https://github.com/MarrowMC/marrow/commit/4d5bfd9b), [`f24a3e3`](https://github.com/MarrowMC/marrow/commit/f24a3e36), [`c5e6b12`](https://github.com/MarrowMC/marrow/commit/c5e6b12e), [`76de9c9`](https://github.com/MarrowMC/marrow/commit/76de9c9e))

### Core & Runtime

#### Improvements

- Establish the permanent three-layer versioning policy in `site/docs/specs/VERSIONING.md` and unify `wire.MARROW_VERSION`, `cli.CLI_VERSION`, and `VersionPolicy.MARROW_VERSION` at `0.3.2`. ([`440f0d2`](https://github.com/MarrowMC/marrow/commit/440f0d25), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- Add `sdk:` SemVer requirement parsing and `MOD_SDK_MISMATCH` validation in `packages/core/manifest`, plus `26.4.1` support in `common_mc_versions`. ([`7b341c1`](https://github.com/MarrowMC/marrow/commit/7b341c1c), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28))
- Enforce `Client` and `Server` hook side scoping at compile time and runtime, bind `RuntimeWorldRead` directly in fused dispatch, and add `chunk_force` and `component_intern` on `RuntimeWorldWrite`. ([`4a0d189`](https://github.com/MarrowMC/marrow/commit/4a0d1896), [`2d4d97d`](https://github.com/MarrowMC/marrow/commit/2d4d97d2), [`956254f`](https://github.com/MarrowMC/marrow/commit/956254fc), [`5d0341e`](https://github.com/MarrowMC/marrow/commit/5d0341e1))
- Switch runtime scratch buffers to thread-local storage with per-side domain locks and zero-allocation fused calls. ([`a3766e1`](https://github.com/MarrowMC/marrow/commit/a3766e1f))
- Add `.bbmodel` and `.glb` mesh importers, SPIR-V material descriptors, springs, IK, camera rig, bone palette arena, and VFX primitives. ([#88](https://github.com/MarrowMC/marrow/pull/88), [#89](https://github.com/MarrowMC/marrow/pull/89))
- Derive `Eq` on `math.V3` and load custom shader looks in the runtime. ([`59cb703`](https://github.com/MarrowMC/marrow/commit/59cb7038), [#96](https://github.com/MarrowMC/marrow/pull/96))

#### Bug fixes

- Encode `BMOD_ABI_VERSION` (`3`) at offset `4` of `BMOD_HEADER_BYTES` instead of a stale `1`. ([`05d1cfc`](https://github.com/MarrowMC/marrow/commit/05d1cfc2))
- Fix `PacketArena` and `CmdRing` wrap deadlock for payloads larger than 64 KiB. ([#47](https://github.com/MarrowMC/marrow/pull/47))
- Fix storage disk limits, item stack sizes, and missing slot counts. Thanks [@AdityaVG13](https://github.com/AdityaVG13). ([#46](https://github.com/MarrowMC/marrow/pull/46))
- Keep saved mod state across trap quarantine on reload, isolate trapping fused pack slots, and sync `quarantined_count`. ([#78](https://github.com/MarrowMC/marrow/pull/78), [#83](https://github.com/MarrowMC/marrow/pull/83))
- Autosave dirty world save blobs within 2 seconds and scope `Save.cfg` keys per mod. ([#70](https://github.com/MarrowMC/marrow/pull/70), [#82](https://github.com/MarrowMC/marrow/pull/82))
- Route live `OP_WW_APPLY_DAMAGE` through `world_mirror` and warn when the entity mirror is empty. ([#69](https://github.com/MarrowMC/marrow/pull/69))

### SDK

#### Improvements

- Generate all 153 SDK v3 opcodes and `SDK_SCHEMA_HASH` (`0x8609CD4896C848AF`) from `packages/core/wire/sdk_schema.blood`, and reject mismatched `.bmod` binaries on load. ([`a8d1860`](https://github.com/MarrowMC/marrow/commit/a8d1860c), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0), [#104](https://github.com/MarrowMC/marrow/pull/104))
- Fail loudly on denied or broken `.bmod` vtable calls and remove silent default bodies from SDK service traits. ([`7064dc1`](https://github.com/MarrowMC/marrow/commit/7064dc16), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0))
- Add `Core.monotonic_ns`, typed `StateLease`, `EventOutcome`/`DamageOutcome`, typed events, `CraftInput`/`CraftOutput`, `Ui.close_local_screen`, 8 world ops (`player_pose`, `player_uuid`, `player_xp`, `player_add_xp`, `player_teleport`, `player_set_move`, `entity_despawn`, `redstone_set`), and 8 `Gpu` VFX and palette ops. ([#44](https://github.com/MarrowMC/marrow/pull/44), [`b0e57a6`](https://github.com/MarrowMC/marrow/commit/b0e57a67), [`ab9adb4`](https://github.com/MarrowMC/marrow/commit/ab9adb47), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508), [#104](https://github.com/MarrowMC/marrow/pull/104))
- Migrate all 6 `examples/*` mods onto `marrow.state_*`, `mc: ["26.4.1"]`, and `sdk: "^0.3.1"`. ([`b813555`](https://github.com/MarrowMC/marrow/commit/b8135551), [`7b341c1`](https://github.com/MarrowMC/marrow/commit/7b341c1c), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28))

### Host

#### Improvements

- Add `ClassFileHooker` and direct-compiled `com.marrow.mc264` (`Mc264Hooks`, `Mc264Adapter`) targeting Minecraft `26.4.1` (`DataVersion` `5141`) with JDK 25 `java.lang.classfile`, defaulting `parseMcVersion` to `26.4.1`. ([`f26e9ac`](https://github.com/MarrowMC/marrow/commit/f26e9ac0), [`3f2a0a4`](https://github.com/MarrowMC/marrow/commit/3f2a0a45), [`76de9c9`](https://github.com/MarrowMC/marrow/commit/76de9c9e))
- Wire typed `ServerCommandListener` (commands, chat, `set_block`, damage, chunk force, teleport, entity despawn), live block-state lookup, and automatic `MCNT` block, item, and block-item registration before registry freeze. ([`da2d063`](https://github.com/MarrowMC/marrow/commit/da2d0636), [`9f8ac47`](https://github.com/MarrowMC/marrow/commit/9f8ac473))
- Serve `VirtualPackV2` through typed `MarrowPackResources` with canonical `26.4.1` `pack.mcmeta` (`max_format: 129`). ([`b20acd9`](https://github.com/MarrowMC/marrow/commit/b20acd9f), [`d0acd4c`](https://github.com/MarrowMC/marrow/commit/d0acd4c5))
- Enforce `MMET` v1 compatibility on `.clot` mount (`CLOT_MC_MISMATCH`, `CLOT_ABI_MISMATCH`) and write atomic `<world>/.marrow/pack.lock.json` snapshots on save, refusing downgrades (`WORLD_DOWNGRADE_REFUSED`, override `-Dmarrow.allowWorldDowngrade=true`) and warning on upgrades or pack changes. ([`ec34a3f`](https://github.com/MarrowMC/marrow/commit/ec34a3f6))
- Register `MarrowPayload` codecs on `ClientboundCustomPayloadPacket` and `ServerboundCustomPayloadPacket`, send `marrow:handshake` (`MHS1`) on player join, and disconnect mismatched clients with `NET_HANDSHAKE_MC`, `NET_HANDSHAKE_ABI`, or `NET_HANDSHAKE_PACK`. ([`ec34a3f`](https://github.com/MarrowMC/marrow/commit/ec34a3f6), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))

#### Bug fixes

- Close mod screens on Escape and populate player join and leave events on `26.4.1`. ([#79](https://github.com/MarrowMC/marrow/pull/79))
- Deduplicate passive anonymous follow-ups in `WorldEventGate`. ([#74](https://github.com/MarrowMC/marrow/pull/74))
- Synthesize missing `26.x` client item definitions for imported assets. ([#77](https://github.com/MarrowMC/marrow/pull/77))

### Renderer

#### Improvements

- Add the zero-allocation MRHI v1 command-stream encoder/replayer, `RenderpearlWorldBridge`, inline `CMD_MRHI_SUBMIT` and `CMD_MRHI_RESOURCE`, built-in SPIR-V pipelines, reverse-Z, and pre-hand hook for `26.4.1`. ([#48](https://github.com/MarrowMC/marrow/pull/48), [#50](https://github.com/MarrowMC/marrow/pull/50), [#63](https://github.com/MarrowMC/marrow/pull/63), [#97](https://github.com/MarrowMC/marrow/pull/97), [#98](https://github.com/MarrowMC/marrow/pull/98), [#100](https://github.com/MarrowMC/marrow/pull/100), [#104](https://github.com/MarrowMC/marrow/pull/104))
- Migrate chunked 3D drawing and 2D UI (`PIPE_UI48`) onto MRHI with cached post-pass scene copies, resumable uploads, and frame-begin camera rig stepping. ([#108](https://github.com/MarrowMC/marrow/pull/108), [#109](https://github.com/MarrowMC/marrow/pull/109))
- Add a native macOS Metal 3 backend (`MetalBackend`) via FFM and `lwjgl-spvc` with `MTLVertexDescriptor`, full blending, texel buffers, slab ring, mipmaps, MRT, `depthBias`, stencil test and clear, and GPU fault checks. ([#52](https://github.com/MarrowMC/marrow/pull/52), [#53](https://github.com/MarrowMC/marrow/pull/53), [#66](https://github.com/MarrowMC/marrow/pull/66), [#73](https://github.com/MarrowMC/marrow/pull/73), [#85](https://github.com/MarrowMC/marrow/pull/85), [#86](https://github.com/MarrowMC/marrow/pull/86), [#94](https://github.com/MarrowMC/marrow/pull/94), [#95](https://github.com/MarrowMC/marrow/pull/95))

#### Bug fixes

- Reset leaked GL depth, blend, and color state and skip legacy GL calls on `26.4.1` so world rendering stays intact when holding enchanted items. ([#107](https://github.com/MarrowMC/marrow/pull/107))
- Expand `TRIANGLE_FAN` topology on native `MetalBackend`. ([#87](https://github.com/MarrowMC/marrow/pull/87))

### CLI & Installers

#### Improvements

- Switch `install.sh` and `install.ps1` to SHA-256-verified `stable` GitHub Release downloads under `runtimes/<version>/`, with `MARROW_VERSION`, `MARROW_NO_DEFAULT=1`, and opt-in `MARROW_CHANNEL=nightly` source builds. ([`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba))
- Emit `MMET` v1 in `marrow fuse`, print `mc`, `marrow`, `bmod_abi`, `sdk_schema_hash`, and `required_pack_hash` in `marrow inspect` (text and `--json`), and check `sdk:` compatibility before compiling in `marrow build`, `marrow dev`, `marrow fuse`, and `mod_preflight`. ([`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- Add Minecraft `26.4.1` support to `marrow install --prism` (LWJGL `3.4.3-mojang`), `marrow arena-init` (`DataVersion` `5141`), `marrow new`, and `marrow skill`, and update `marrow doctor` to check JDK 25 only. ([`0c44b29`](https://github.com/MarrowMC/marrow/commit/0c44b294), [`59cb703`](https://github.com/MarrowMC/marrow/commit/59cb7038), [`091024f`](https://github.com/MarrowMC/marrow/commit/091024f0))
- Add the v1 registry feed, shared BLAKE3 layer store, native Bloodstream shader sync, and `26.4.1` `bench-probe` hooks (SDL3 hidden windows, `Renderpearl` `copyTextureToBuffer`). ([#49](https://github.com/MarrowMC/marrow/pull/49), [#68](https://github.com/MarrowMC/marrow/pull/68), [#84](https://github.com/MarrowMC/marrow/pull/84), [#90](https://github.com/MarrowMC/marrow/pull/90), [#93](https://github.com/MarrowMC/marrow/pull/93))

#### Bug fixes

- Name the offending field or hook in `marrow.blood` parse errors, warn on unwired host hooks in `fuse` and `check`, and tighten `drive`, `dev`, and `mcp` ergonomics. ([#43](https://github.com/MarrowMC/marrow/pull/43), [#76](https://github.com/MarrowMC/marrow/pull/76), [#81](https://github.com/MarrowMC/marrow/pull/81))

### Site & Docs

#### Improvements

- Build `marrowmc.com/docs` from Markdown with Bloodline, and update all setup guides, quickstart, and `llms.txt` for Minecraft `26.4.1`, SDK v3, and `stable` releases. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#92](https://github.com/MarrowMC/marrow/pull/92), [`091024f`](https://github.com/MarrowMC/marrow/commit/091024f0), [`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- Launch the v1 mod, pack, and shader catalog with a unified Minecraft pixel-art UI, `DESIGN_BIBLE.md`, launch trailer, and honest CLI-first install modal copy while the standalone launcher is in progress. ([#67](https://github.com/MarrowMC/marrow/pull/67), [#72](https://github.com/MarrowMC/marrow/pull/72), [#90](https://github.com/MarrowMC/marrow/pull/90), [#99](https://github.com/MarrowMC/marrow/pull/99), [#102](https://github.com/MarrowMC/marrow/pull/102), [#103](https://github.com/MarrowMC/marrow/pull/103), [#106](https://github.com/MarrowMC/marrow/pull/106), [`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba))

#### Bug fixes

- Inject `DocsPage` CSS and preloads on `/docs` SSR routes, and fix stale guide snippets verified by `marrow docs --verify`. ([#75](https://github.com/MarrowMC/marrow/pull/75), [#105](https://github.com/MarrowMC/marrow/pull/105))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/9b5f0c51...v0.3.2

## 2026-12-23 Closer to vanilla, faster to join

Terrain keeps its vanilla shading, 1.21.1 worlds load sooner, and the SDK gains focus, clipboard and chat.

### Added

- `marrow mvmap` dumps the version map and verifies it. [566241a](https://github.com/MarrowMC/marrow/commit/566241ab)
- SDK v2 calls for keyboard focus, key edges, the clipboard and chat. [3c1cbd1](https://github.com/MarrowMC/marrow/commit/3c1cbd1e)
- Custom RGBA textures on 3D batches, bound per mesh. [5861d5b](https://github.com/MarrowMC/marrow/commit/5861d5be)
- Mod keybinds show up in the vanilla Controls screen on 1.7.10, 1.21.1 and 26.1.2. [ffb5dbb](https://github.com/MarrowMC/marrow/commit/ffb5dbb6)
- The Ender IO port registers the full upstream block and item catalog on 1.21.1. [37d7a86](https://github.com/MarrowMC/marrow/commit/37d7a86e)

### Changed

- Singleplayer worlds on 1.21.1 put off work they do not need yet, so they open sooner. [3f7c27a](https://github.com/MarrowMC/marrow/commit/3f7c27af)

### Fixed

- Terrain has vanilla smooth lighting and shade again. [271eadd](https://github.com/MarrowMC/marrow/commit/271eadd7)
- World data that fails to save is kept and tried again, through config changes and reloads. [411ca43](https://github.com/MarrowMC/marrow/commit/411ca43d)
- Prism installs of 1.21.1 stay on LWJGL 3.3.3 and no longer repeat JVM arguments. [956996d](https://github.com/MarrowMC/marrow/commit/956996d8)

## 2026-12-22 Marrow

The shader loader grows into a mod loader: a CLI, an SDK, a host for vanilla Minecraft, and mods to prove them.

### Added

- The core packages, the SDK, the `marrow` CLI, the Java host and the first sample mods. [00fa157](https://github.com/MarrowMC/marrow/commit/00fa157e)
- An HTTP driver for agents, and Bloodstream as a Marrow mod. [6e3c6ce](https://github.com/MarrowMC/marrow/commit/6e3c6ce8)
- A terrain pipeline that builds and draws chunks natively. [90c62b2](https://github.com/MarrowMC/marrow/commit/90c62b24)
- CLI commands for benchmarks, site captures, parity checks and the test tiers. [a784c37](https://github.com/MarrowMC/marrow/commit/a784c37f)

### Removed

- The old Java hosts. One host core now covers every supported version. [8cb914b](https://github.com/MarrowMC/marrow/commit/8cb914b3)

## 2026-12-21 Bloodstream in HDR

HDR lighting with bloom, 3D clouds and cached shadows. [36e1139](https://github.com/MarrowMC/marrow/commit/36e11397)

## 2026-12-20 Bloodstream

The first commit: a shader mod loader and compiler for Minecraft 1.21.1, written in Blood. [b596b94](https://github.com/MarrowMC/marrow/commit/b596b947)
