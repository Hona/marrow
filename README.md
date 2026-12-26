<p align="center">
  <img src="site/public/icon-512.png" width="84" alt="Marrow" />
</p>

<h1 align="center">Marrow</h1>

<p align="center"><strong>The standalone native mod loader for Minecraft.</strong></p>

<p align="center">
  Native Blood execution, compact <code>.clot</code> modpacks, and deny-by-default sandboxing.<br />
  Attaches directly to unmodified vanilla Minecraft with zero Forge, Fabric, NeoForge, ASM, or Mixin.<br />
  <code>main</code> targets latest stable Minecraft <strong>26.4.1</strong> only (JDK 25), with one LTS track planned starting at 27.1.<br />
  Earlier 1.7.10, 1.21.1, and 26.1.2 multi-version support (Java 8, JNI, MVMAP) is no longer supported and is archived on <a href="https://github.com/MarrowMC/marrow/tree/archive/legacy-multi-version"><code>archive/legacy-multi-version</code></a>.
</p>

<p align="center">
  <a href="https://marrowmc.com">Website</a> ·
  <a href="https://marrowmc.com/download/">Download</a> ·
  <a href="https://marrowmc.com/changelog/">Changelog</a> ·
  <a href="https://marrowmc.com/docs">Docs</a> ·
  <a href="site/docs/specs/MARROW_ARCHITECTURE.md">Architecture</a> ·
  <a href="site/docs/specs/VERSIONING.md">Versioning</a> ·
  <a href="https://discord.gg/Pjcg2AEC5M">Discord</a> ·
  <a href="https://x.com/usemarrow">X</a> ·
  <a href="LICENSE">License</a>
</p>

<p align="center">
  <img src="site/public/media/bs-v2-solstice.webp" alt="Unmodified vanilla Minecraft 26.4.1 on Vulkan running standalone Marrow with Bloodstream v2 Solstice Crimson native HDR shader" />
</p>
<p align="center"><sub>Captured on standalone Marrow running on unmodified vanilla Minecraft 26.4.1 (Vulkan, <code>Renderpearl</code>, seed <code>2641</code>) with Bloodstream v2's built-in <code>Solstice</code> (<code>Crimson</code>) native 11-pass HDR shader.</sub></p>

<details>
<summary>Compare Vanilla vs. Bloodstream v2 (Minecraft 26.4.1) and earlier UI/port captures</summary>
<br />
<table>
  <tr>
    <td><img src="site/public/media/bs-v2-van-s1-day.webp" alt="Unmodified vanilla Minecraft 26.4.1 S1_water scene on Vulkan with Bloodstream off" /><br /><sub><strong>Vanilla (26.4.1):</strong> Bloodstream off, same scene on unmodified vanilla Minecraft 26.4.1.</sub></td>
    <td><img src="site/public/media/bs-v2-solstice.webp" alt="Bloodstream v2 Solstice Crimson on unmodified vanilla Minecraft 26.4.1 Vulkan" /><br /><sub><strong>Bloodstream v2 (26.4.1):</strong> built-in <code>Solstice</code> (<code>Crimson</code>) native HDR shader with shadows, volumetric clouds, and water SSR.</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/bs-264-compr-marrow.webp" alt="Complementary Reimagined r5.10.1 zip shaderpack running live on standalone Marrow in Minecraft 26.4.1 Vulkan" /><br /><sub><strong>Live <code>.zip</code> shaderpack (26.4.1):</strong> unmodified Complementary Reimagined <code>r5.10.1</code> compiled to SPIR-V by Marrow's <code>BSZP</code> v1 runner.</sub></td>
    <td><img src="site/public/media/bs-v2-drawer-zip.webp" alt="Bloodstream v2 live 5-tab B drawer over an unpaused Minecraft 26.4.1 world" /><br /><sub><strong>Bloodstream <code>B</code> drawer (26.4.1):</strong> 5-tab unpaused drawer (<code>Packs</code>, <code>Tune</code>, <code>FX</code>, <code>Photo</code>, <code>Perf</code>) for 14 Signature Shaders, 30 classic presets, and <code>.zip</code> packs.</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/standalone-laserio-gui.webp" alt="Classic stone Laser Node North screen with six-face tabs and docked Holder drawer preview on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Classic stone screens (26.1.2):</strong> Laser Node screen preview with six-face tabs and docked Holder drawer.</sub></td>
    <td><img src="site/public/media/standalone-showcase-dark.webp" alt="Dark-slate Ember Forge machine screen with gauges and side I/O grid beside the Marrow Inspector drawer and Probe HUD on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Minecraft-native UI kits (26.1.2):</strong> integer-snapped dark-slate showcase screen, Inspector, and Probe HUD.</sub></td>
  </tr>
  <tr>
    <td colspan="2"><img src="site/public/media/standalone-laserio-beams.webp" alt="Early LaserIO preview showing depth-occluded dual-core beams on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>LaserIO unofficial port (26.1.2):</strong> depth-occluded dual-core laser beams rendered in Blood (earlier preview capture).</sub></td>
  </tr>
</table>
<p align="center"><sub>Bloodstream stills are captured on standalone Marrow on unmodified vanilla Minecraft 26.4.1 (Vulkan). The three UI/LaserIO stills are from earlier standalone 26.1.2 builds (26.4.1 recaptures in progress).</sub></p>
</details>

> **Version & media note:** Marrow targets Minecraft `26.4.1` only and does not load Forge, Fabric, or NeoForge JARs. Earlier multi-version support (`1.7.10`, `1.21.1`, and `26.1.2`, plus Java 8, JNI, and `MVMAP`) was removed from `main` and archived on [`archive/legacy-multi-version`](https://github.com/MarrowMC/marrow/tree/archive/legacy-multi-version). Bloodstream stills above were captured on standalone Marrow on unmodified vanilla Minecraft `26.4.1` (Vulkan); the three UI and LaserIO stills in the collapsed table are from earlier `26.1.2` builds.

## Why Marrow

- **Compact, memory-mapped `.clot` images.** Mod manifests, hook tables, compiled native code, and assets pack ahead of time into one immutable file verified with a BLAKE3-256 integrity hash (not an asymmetric cryptographic signature).
- **Native hot paths.** Mod logic compiles to native machine code in Blood with zero garbage-collection pauses in tight simulation loops.
- **Safe by default.** Every mod starts with `caps: []` (no filesystem, network, or renderer access unless declared) and is quarantined automatically after 3 traps in 60 seconds.
- **Thin JDK 25 FFM Java host.** `host-core` (`host/src/`) builds `marrow-agent-core.jar` and `marrow-bridge-core.jar` with `--release 25` and JDK 25 FFM only (no JNI, no ASM, no Mixin). Hooks on unobfuscated Minecraft `26.4.1` use the standard `java.lang.classfile` API (`ClassFileHooker` + `Mc264Hooks`) and direct-compiled typed classes in `com.marrow.mc264`.
- **Live code reload workflow.** `marrow dev` watches, rebuilds `--dev --cdylib` mod logic, and swaps running slots without Gradle or an IDE debugger. Adding new blocks, items, or `.clot` content still requires a restart because vanilla registries freeze during startup.
- **Built-in headless testing.** Unit-test mod logic without a JVM using `marrow.SimHost`, drive a real client over loopback HTTP with `marrow drive` and `marrow mcp`, and verify screenshots with `marrow parity`, `marrow snapshot`, and `marrow diff-png --crop`.

## A mod in 12 lines

Marrow mods are written in **Blood**, where every required service is declared directly on the function signature. This mod sends your coordinates to chat when you press `F6`, asking only for `marrow.Input`, `marrow.Ui`, and `marrow.WorldRead`:

```blood
namespace whereami

pub fn on_client_tick() needs { marrow.Input, marrow.Ui, marrow.WorldRead } {
    if !marrow.Input.key_just_pressed(marrow.KEY_F6) {
        return
    }
    let pos: marrow.Vec3d = marrow.WorldRead.player_pos(marrow.LOCAL_PLAYER_ID)
    let x: i64 = std.f64.floor(pos.x).to_i64()
    let y: i64 = std.f64.floor(pos.y).to_i64()
    let z: i64 = std.f64.floor(pos.z).to_i64()
    let _: bool = marrow.Ui.send_chat("At ${x}, ${y}, ${z}")
}
```

SDK v3 splits host access across **17** capability-scoped, side-scoped services under `marrow` (**743** schema-generated opcodes): `Core` (pure `Common`), `Input`, `Assets`, `Net`, `Admin`, `Ui`, `Gpu`, `WorldRead`, `WorldWrite`, `Save`, `Data`, `InputWrite` (client-only), `MenuWrite` (client-only), `Audio` (client-only), `Mic` (client-only), `Files` (common), and `Cache` (common).

## Honest status

Marrow is in **active development** (latest release [`v0.3.12`](https://github.com/MarrowMC/marrow/releases/latest)). Core and SDK use SemVer (`0.3.x`, patch-only releases while early, with `stable`, `beta`, and opt-in `nightly` channels), decoupled from Minecraft's version number; see [`VERSIONING.md`](site/docs/specs/VERSIONING.md) and [`CHANGELOG.md`](CHANGELOG.md). `main` targets the `latest` stable Minecraft release (**`26.4.1`**, JDK 25 FFM, plus one `lts` track for fixes starting when `27.1` lands). Instances and worlds pin exact versions and never auto-upgrade.

| Area | Works today (`main` / `26.4.1`) | Pending / in progress |
|---|---|---|
| **Host (`host-core` + `com.marrow.mc264`)** | Builds `marrow-agent-core.jar` and `marrow-bridge-core.jar` with JDK 25 (`--release 25`, FFM only, zero JNI/ASM/Mixin) and **18** registered `*Test.java` suites (`Mc264HooksTest` runs `ClassFile.verify` against real `26.4.1` classes). Direct-compiled `MarrowBlock`, `MarrowItem`, `MarrowBlockItem`, `MarrowEntity`, `MarrowPayload`, and `MarrowPackResources` (`VirtualPackV2`, `pack.mcmeta` format `129`). Registers custom `BlockState`s and `Item.BY_BLOCK` before registry freeze, wires live player locomotion, `MEM1` entity mirror, `ChunkIngestBridge`, `MSH2` block shapes, `MBLB` block bases, custom sounds and creative tabs, SDL3 headless mode, and typed `ServerCommandListener`. | Remaining `Mc264Adapter` `CMD_*` handlers and full `PlayerInvSync`; splitting `com.marrow.mc264` into standalone `marrow-host-<mc>.jar` when `27.1` ships. |
| **Versioning & compatibility** | Prebuilt SHA-256-verified GitHub Releases for Windows `x86_64`, macOS `arm64`, and Linux `x86_64` installed side by side under `runtimes/<version>/`. Enforces `sdk:` SemVer ranges (`MOD_SDK_MISMATCH`), `.clot` `MMET` v1 metadata (`CLOT_MC_MISMATCH`, `CLOT_ABI_MISMATCH`), atomic `<world>/.marrow/pack.lock.json` downgrade refusal (`WORLD_DOWNGRADE_REFUSED`), and `marrow:handshake` (`MHS1`, ignoring `.Client`-only mods, with `200`-tick `NET_HANDSHAKE_TIMEOUT`). | Standalone Marrow Launcher (coming soon; use the CLI with PrismLauncher today). |
| **SDK v3, loader & CLI** | **17** capability-split, side-scoped services (**743** opcodes generated from `sdk_schema.blood`, `SDK_SCHEMA_HASH = 0xC881BFB81E650B1E`), append-only `.bmod` vtable **ABI v4** (`200 B`, `SDK1` prefix compatibility), fail-loud denied calls, open `u64` `PortBus` domains, 1024-slot `.clot`/`.bmod` loader (fail-closed on overflow) with 3-in-60 trap quarantine, and **50** native CLI commands (including `fuzz`, `export-content`, `pack`, `add`, `play`, `sync`, `update`, `gc`, `cache`, `logo`). | Splitting `RuntimeCore` into separate `Client` and `Server` instances (deferred behind a shared `ContainerSession` C2S/S2C protocol); end-to-end `marrow dev` reload-latency receipt. |
| **Renderer (`Renderpearl` / `MRHI`)** | Zero-allocation `MRHI` v1 command stream over Mojang's `Renderpearl` (Vulkan on Windows/Linux, native Metal 3 `libmarrow_metal.dylib` on macOS), built-in SPIR-V pipelines, chunked 3D, VFX, `PIPE_UI48` 2D UI, `Bloodstream` v2 native 11-pass HDR engine (14 Signature Shaders, 30 classic presets, 5 profiles), live `BSZP` v1 `.zip` shaderpack runner (pure-Blood GLSL 450 lowering + `shaderc` SPIR-V cache; 4/7 staged packs live on Vulkan and Apple M4 native Metal 3, unsupported packs fail closed to vanilla), and native `GET /screenshot` PNG readback. Backed by a 3-frame `12 MiB` shared-memory `MRHI` arena with zero raw pointers and no OpenGL linking. | `BSZP` v1 entity shadows, behind-camera shadow section compilation, and remaining `.zip` pack features (`sampler3D`, struct varyings, `highp` overloads); 3D icon baking. |
| **External mods & ports** | All 8 `MarrowMC/*` repos live separately and target `26.4.1` with `sdk: "^0.3.1"`: [bloodstream](https://github.com/MarrowMC/bloodstream), [vessel](https://github.com/MarrowMC/vessel), [echo](https://github.com/MarrowMC/echo), and 5 unofficial ports ([laserio](https://github.com/MarrowMC/laserio), [refinedstorage](https://github.com/MarrowMC/refinedstorage), [enderio](https://github.com/MarrowMC/enderio), [mekanism](https://github.com/MarrowMC/mekanism), [jei](https://github.com/MarrowMC/jei); verified `MIT`/`BSD-2-Clause`/`BSD-3-Clause`/`Apache-2.0`/`CC0-1.0`/`Unlicense`). | Full `26.4.1` live gameplay parity and `marrow test` cleanup across the ported mod repos (`vessel` `0.0.2` is now live and benchmarked on `26.4.1` across 4 devices; remaining `65/94` RTX 5070 Ti `d3f39e78` trials await an idle window). |

## Measured numbers

All figures below come directly from recorded receipts in [`tests/bench/receipts/`](tests/bench/receipts/) or exact counts of this checkout. Unmeasured items stay `pending`.

| Metric | Result | Conditions / Receipt |
|---|---:|---|
| JDK 25 Java host (`host/src/`) | **55,043 LOC** | Non-test Java (`--release 25`, FFM only): `main` (41,608) + `mc264` (9,858) + `bridge` (3,577); zero JNI/ASM/Mixin. |
| Offline 200-mod manifest fuse (`marrow bench --mods 200`) | **0.631 ms** | Packs manifests and 200 synthetic assets into a **36.0 KiB** `.clot` image (36,864 B); does not compile Blood code or start a JVM ([`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| Warm 200-mod `.clot` `mmap` + header check | **56.1 us** | 55.6 us `mmap` + 0.5 us header; `+ 22.1 us` BLAKE3-256 verify; cold first `mmap`: **5.56 ms** (3-run median: 46.6 us warm, 4.48 ms cold) |
| Asset lookup (`.clot` VFS) | **12.26 ns/op** | 10,000 / 10,000 hits ([`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| 10,000-node SoA factory tick | **35.56 us/tick** | **0 B** allocated, 281.2M nodes/s (**7,500 edges**), vs. OpenJDK 25 `HashMap<Long, BlockEntity>` **181.44 us/tick** (180.0 KB/tick, **5.10x** faster) and cached direct-ref OOP **80.03 us/tick** (**2.25x** faster), bit-exact checksum `62670352` ([`java_blockentity_10k.json`](tests/bench/receipts/java_blockentity_10k.json)) |
| 5-mod upstream asset import (`marrow import-assets`) | **2,788/2,788 PNGs** | `jei`, `refinedstorage`, `enderio`, `mekanism`, `laserio`: **21,435** included assets (**59** sounds), **420.34 ms** under concurrent load, **28.26 MB** `.clot` vs. **56.07 MB** ZIPs, **0** failed ([`asset_import.json`](tests/bench/receipts/asset_import.json)) |
| End-to-end live reload (`marrow dev`) | **pending** | No receipt records end-to-end save-to-reload latency yet; incremental `--dev` DLL compile-only baseline is **315 ms** in [`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json) (excluding file watching, shadow copy, and HTTP dispatch). |
| Minecraft `26.4.1` unshaded, RTX 5070 Ti (`1080p`, `RD=12`, Vulkan, `d3f39e78`) | **2,117.8 avg FPS** | Ryzen 9 9950X3D, NVIDIA `617.42`, `bench264` (seed `2641`), `vessel` `2a18606`, **partial `29/94` clean** (zero dirty runs): `S1` default VK (`13/15`) `2,117.8` (`3/3`) vs. Sodium `0.9.4` `1,538.9` (`+37.6%`), stack `1,563.5`, Vanilla `1,495.0` (`2/3`), `265` vs. `457 MiB` WDDM VRAM; `S2` DXGI flip (`14/15`) `3,451.6` (`2/3`) vs. Sodium `2,418.9` (`+42.7%`, P1 `-3.3%` vs. stack) ([`mc264_adais_1080p.json`](tests/bench/receipts/mc264_adais_1080p.json)). Complete prior `df001cf7` (`97/97`, `12/13` VK suites): `10,210.9` offscreen, `9,299.4` RD 24 offscreen, `3,418.3` `3440x1440` DXGI; `fly_dxgi` trailed `1,986.3` vs. `2,593.7` pre-`#355` ([`mc264_adais_1080p_df001cf7.json`](tests/bench/receipts/mc264_adais_1080p_df001cf7.json)). |
| Minecraft `26.4.1` unshaded, RTX 3080 Ti Laptop (`1080p`, `RD=12`, Vulkan, `d3f39e78`) | **807.6 / 2,302.3 avg FPS** | i7-12800H, NVIDIA `621.47`, `99/99` clean timed (`11/11` sweep vs. Sodium `0.9.4` on avg, med, P1, and private memory): default VK `807.6` vs. `637.9` (`+26.6%`, `275` vs. `595 MiB` app VRAM, MAE `0.0209/255`), DXGI flip `2,302.3` vs. `1,664.3` (`+38.3%`), offscreen `5,772.7` vs. `3,296.1` (`+75.1%`), flight `1,929.3` vs. `1,290.4` (`+49.5%`), RD 24 DXGI `2,061.5` vs. `1,402.0` (`+47.0%`) ([`mc264_blade_1080p.json`](tests/bench/receipts/mc264_blade_1080p.json)). |
| Minecraft `26.4.1` unshaded, Apple M4 (`720p` / `1080p`, `RD=12`, Metal 3, `d3f39e78`) | **2,653.5 / 2,138.0 avg FPS** | Fanless MacBook Air (10-core GPU, 24 GiB, macOS `27.0.1`), `71/71` clean timed (`8/8` uncapped suites won on avg/med/P1 vs. Sodium `0.9.4` MoltenVK): `720p` `2,653.5` vs. `1,592.8` (`+66.6%`, `-620.7 MiB` peak footprint), `1080p` `2,138.0` vs. `1,272.0` (`+68.1%`), RD 20 `1,268.5` vs. `1,110.6` (`+14.2%`), flight `1,647.0` vs. `1,282.2` (`+28.5%`); `CAMetalLayer` swapchain capped at `120 Hz` by macOS (`120.0` to `120.1` across all arms) ([`mc264_air_720p.json`](tests/bench/receipts/mc264_air_720p.json)). |
| Minecraft `26.4.1` unshaded, 2-vCPU Linux VPS (`360p`, `RD=6`, **software rendering**, `d3f39e78`) | **46.8 avg FPS** | AMD EPYC-Rome (1C/2T, 3.82 GiB, no hardware GPU), Debian 13, Mesa `25.0.7` Lavapipe/llvmpipe, `52/52` clean timed (`5/5` sweep over both Sodium Vulkan and OpenGL): `46.8` vs. `36.5` Lavapipe (`+28.2%`), `37.3` llvmpipe GL (`+25.5%`), Vanilla `24.9`; `854x480` `36.6` vs. `27.7` VK / `29.3` GL ([`mc264_vps_360p.json`](tests/bench/receipts/mc264_vps_360p.json)). |
| Minecraft `26.4.1` Vulkan shaders, same-pack `.zip` (`S1_water`, `RD=12`, 3/3 interleaved) | **+23.6% to +41.8%** | RTX 5070 Ti (NVIDIA `617.42`), Ryzen 9 9950X3D, `1920x1080`, Marrow + Vessel + Bloodstream `BSZP` v1 vs. Iris `1.12.5` + Sodium `0.9.4`: Comp. Reimagined `409.5` vs `306.5`, Comp. Unbound `408.9` vs `292.2`, BSL `405.8` vs `328.2`, MakeUp `638.0` vs `450.0` avg FPS (`+7.0%` to `+30.7%` at `3440x1440`, `42/42` valid). `BSZP` v1 omits entity shadows and behind-camera shadow compilation ([`1080p`](tests/bench/receipts/mc264_adais_1080p_bloodstream_v2.json), [`3440x1440`](tests/bench/receipts/mc264_adais_1440p_uw_bloodstream_v2.json)). |
| Minecraft `26.4.1` Vulkan native HDR (`S1_water`, `RD=12`, 3/3 interleaved) | **502.3 avg FPS** | Same RTX 5070 Ti suite, `1920x1080`, `Solstice Crimson` + Vessel (`419.7` 1% low, `597 MiB` peak VRAM; `450.4` no shadow cache; `365.4` no Vessel; `Flashline Flash` `818.2`; `247.1` at `3440x1440`). Unshaded `Marrow + Vessel`: `2,350.9` avg vs. Sodium `1,502.7` and Vanilla `1,338.9` ([`mc264_adais_1080p_bloodstream_v2.json`](tests/bench/receipts/mc264_adais_1080p_bloodstream_v2.json)). |
| Minecraft `26.4.1` Metal 3 shaders, Apple M4 (`S1_water`, `RD=12`, 3/3 interleaved, `89f8c2e3`) | **+1.1% to +45.4%** | Fanless MacBook Air (10-core GPU, 24 GiB, macOS `27.0.1`, `1920x1080` physical, offscreen `inFlight=2`, `30/30` valid, `bloodstream` `0.0.3` + `vessel` `0.0.2`), native Metal 3 vs. Iris `1.12.5` + Sodium `0.9.4` (MoltenVK `1.4.2`): Comp. Reimagined `62.7` vs `48.3` (`+29.8%`, MAE `0.0058`), Comp. Unbound `64.8` vs `44.5` (`+45.4%`), BSL `60.0` vs `59.3` (`+1.1%`), MakeUp `118.6` vs `82.3` (`+44.1%`) avg FPS; native `Solstice Crimson` `68.4`, `Flashline Flash` `129.5` ([`mc264_air_1080p_bloodstream_v2.json`](tests/bench/receipts/mc264_air_1080p_bloodstream_v2.json)). |

<sub>For future end-to-end reference, [`prism_startup.json`](tests/bench/receipts/prism_startup.json) logs full JVM + OpenGL + modpack cold launches to title screen on the same machine ranging from 15.2 s (NeoForge 1.21.1, 5 JARs) to 45.8 s (ATM10SKY 1.21.1, 329 JARs) and 96.1 s (E2E 1.12.2, 271 JARs). Those full-client timings are not comparable to Marrow's offline `.clot` fuse step.</sub>

## How it works & packages

Marrow packs manifests, `MMET` v1 version metadata, hook tables, compiled mod code, and assets into a single `.clot` image verified with BLAKE3-256 and mapped directly with `mmap`. The JDK 25 Java host (`host/src/`) bridges unobfuscated vanilla Minecraft `26.4.1` over the 17-function `marrow_*` C ABI via FFM (`Arena.global()`, zero JNI, ASM, or Mixin), using `java.lang.classfile` (`ClassFileHooker` + `Mc264Hooks`) and 56 typed hooks (bits `0..55`). Mods declare `caps: []` by default and are quarantined automatically after 3 traps in 60 seconds.

All **67** active Blood packages live in [`workspace.blood`](workspace.blood) under a strict dependency DAG (`Tier 0..7`, **258** edges, `0` cycles, `0` upward deps, `0` strict-wiring violations; `Tier(dep) < Tier(pkg)` across Tiers `0..5` and `7`, with acyclic intra-Tier-6 mod dependencies allowed):

| Tier | Count | Packages | Responsibility |
|---:|---:|---|---|
| **0** | 1 | `prim` | Zero-dependency primitives, `FACE_*` constants, and zero-allocation helpers (`caps: []`, `deps: []`) |
| **1** | 22 | `audio`, `bcfg`, `cmd`, `expr`, `font`, `gl_api`, `graph`, `http`, `image`, `input`, `math`, `nbt`, `pack`, `resource`, `rhi`, `semver`, `sys`, `text`, `theme`, `thermo`, `wire`, `zip` | Wire ABI, `.clot` codec/BLAKE3, `MRHI` v1 RHI contract, C11/ObjC OS & Metal shim, math, PNG/logo renderer, NBT, text, commands, semver, audio, fonts, ZIP, input, expressions, themes, graphs, thermo, HTTP, config |
| **2** | 23 | `abi_vtable`, `ai`, `anim`, `chunk`, `collide`, `combat`, `component`, `content`, `craft`, `datapack`, `diag`, `glsl`, `launcher`, `layout`, `manifest`, `mesh`, `net`, `noise`, `particle`, `portal`, `save`, `schematic`, `video` | Manifests & `sdk:` solver, append-only `abi_vtable` v4, GLSL compiler, `MCP1` components, datapacks, saves, crafting, layout, meshes (`.bbmodel`/`.glb`), content, combat, AI, net, noise, anim, schematics, particles, diag, portals, chunks, video, launcher |
| **3** | 9 | `bot`, `gpu`, `importer`, `marrow` (`packages/sdk`), `progress`, `storage`, `world_mirror`, `world_pool`, `worldgen` | Public SDK v3 (`17` capability-scoped services, `743` opcodes, and `SimHost`), GPU/shader helpers, `world_mirror`, `world_pool`, storage, progression, worldgen, bot, upstream asset importer |
| **4** | 1 | `ui` | Immediate-mode 2D HUD and semantic UI tree (integer-snapped pixel rendering, pure Blood) |
| **5** | 4 | `agent`, `cli`, `kit_studio`, `kit_vanilla` | Loopback HTTP/1.1 headless driver and quarantine, dark/light Minecraft-native UI kits, 50-command native `marrow` CLI |
| **6** | 6 | `examples/*` (6): `ember`, `optic`, `probe`, `showcase`, `siphon`, `vitals` | Example mods targeting `26.4.1` and SDK v3 |
| **7** | 1 | `runtime` (`packages/runtime`) | Native shared library (`marrow.dll`/`.dylib`/`.so`), `.clot` mount, 1024-slot loader, `MRHI` emitter, 17-function `marrow_*` C ABI |

The Java host (`host/src/` and `host/probe/`) sits outside the Blood workspace DAG and binds only the `marrow_*` C ABI over JDK 25 FFM.

The single `cli` binary exposes **50** commands: `new`, `check`, `test`, `prop`, `fuzz`, `abi-gen`, `build-host`, `parity`, `mod-parity`, `snapshot`, `sdk`, `build`, `fuse`, `export-content`, `inspect`, `import-assets`, `dev`, `install`, `drive`, `mcp`, `skill`, `bench`, `bench-ab`, `bench-all`, `audit-legacy`, `audit-mods`, `diff-png`, `docs`, `arena-init`, `launch-plan`, `capture-docs`, `capture-site`, `encode-web`, `gen-pack`, `gen-200-mods`, `extract-baselines`, `e2e`, `record`, `mc-driver`, `test-tiers`, `doctor`, `pack`, `add`, `play`, `sync`, `update`, `gc`, `cache`, `tree`, `logo`.

## Quick start

### Install a prebuilt release (players & mod authors)

Players only need **JDK 25** and PrismLauncher. See [marrowmc.com/download](https://marrowmc.com/download/) for all versions and release notes.

```sh
# macOS / Linux (latest SHA-256-verified stable release)
curl -fsSL https://marrowmc.com/install.sh | sh

# Windows (PowerShell)
irm https://marrowmc.com/install.ps1 | iex

# Attach to a vanilla Minecraft 26.4.1 PrismLauncher instance
marrow install --prism <instance-dir> --mc 26.4.1
```

Pin a version with `MARROW_VERSION=v0.3.12`, skip changing your default with `MARROW_NO_DEFAULT=1`, or build `main` from source with `MARROW_CHANNEL=nightly`.

### Build from source (contributors & mod authors)

- **Blood toolchain:** **`v0.0.23`** from [`anomalyco/blood`](https://github.com/anomalyco/blood) (official prebuilt archives for Windows `x86_64`, macOS `arm64`, Linux `x86_64`, and Linux `arm64`; see [CI](.github/workflows/ci.yml)).
- **JDK:** **JDK 25** (`--release 25`, FFM only; set `MARROW_MC264_CP` and `MARROW_MC264_JAR` to also compile `host/src/mc264` against unobfuscated Minecraft `26.4.1`).
- **C11 / ObjC compiler:** Clang (for the thin `packages/engine/sys/c/` OS and macOS Metal shim).

```sh
# 1. Build the native CLI, runtime shared library, and JDK 25 host-core
blood --db /tmp/marrow-db build cli.main --opt=2 -o marrow
blood --db /tmp/marrow-db build runtime --cdylib --opt=2 -o packages/runtime/build/libmarrow.so
./host/src/build-core.sh                 # .\host\src\build-core.ps1 on Windows

# 2. Install the SDK (includes kit_vanilla and deps; add --full for kit_studio), scaffold, test, fuse, and watch a mod
marrow sdk install
marrow new whereami
marrow test whereami
marrow fuse whereami -o pack.clot --mc 26.4.1 --compile
marrow inspect pack.clot
marrow dev whereami --game-dir ./run

# 3. Verify ABI, workspace DAG, snapshots, parity cases, and pixel diffs
marrow check . --strict-wiring
marrow abi-gen --check --out-java host/src/main/java/com/marrow/hostcore/HostAbi.java
marrow parity --json
marrow snapshot --actual tests/e2e/snapshots --golden tests/e2e/snapshots
marrow diff-png a.png b.png --crop 0,0,128,128

# 4. Create a deterministic arena world, drive --agent, or connect MCP
marrow arena-init --version 26.4.1 --game-dir ./run
marrow drive state --game-dir ./run
marrow mcp --game-dir ./run

# 5. Import verified upstream mod assets or extract staged baseline receipts
marrow import-assets <mod-dir> ./upstream.zip -o mod.clot   # rules come from <mod-dir>/import.bcfg
marrow extract-baselines --dll ./marrow.dll --agent-jar ./marrow-agent-core.jar --bridge-jar ./marrow-bridge-core.jar
```

### Build the site and docs

The guides are Markdown in [`site/content/docs`](site/content/docs), built by [Bloodline](https://github.com/G9Pedro/bloodline). The pinned Bloodline commit currently builds with Blood `v0.0.19` and Clang 16+ (while Marrow itself builds with Blood `v0.0.23`). From the root of this repository, build it at the commit CI pins and put it on `PATH`:

```sh
ref=$(sed -n 's/.*BLOODLINE_REF: //p' .github/actions/build-bloodline/action.yml)
git clone https://github.com/G9Pedro/bloodline ../bloodline
(cd ../bloodline && git checkout "$ref" && blood pkg fetch && blood build --opt=2 -o bloodline)
export PATH="$PWD/../bloodline:$PATH"

cd site && bun install
bun run dev:docs                         # the guides, with live reload
bun run build                            # the whole site (also needs marrow on PATH)
```

## Docs & license

- [`AGENTS.md`](AGENTS.md) - repository rules, portability contract, and Definition of Done
- [`CHANGELOG.md`](CHANGELOG.md) - release notes (also at [marrowmc.com/changelog](https://marrowmc.com/changelog/))
- [`site/docs/specs/VERSIONING.md`](site/docs/specs/VERSIONING.md) - SemVer, release channels, `latest` + `lts` tracks, `MMET`, `pack.lock.json`, and `MHS1`
- [`site/docs/specs/MARROW_ARCHITECTURE.md`](site/docs/specs/MARROW_ARCHITECTURE.md) - wire ABI, `.clot` layout, and full architecture spec
- [`site/docs/specs/RENDERPEARL_RHI.md`](site/docs/specs/RENDERPEARL_RHI.md) - `26.4.1` `Renderpearl` / `MRHI` Vulkan and native Metal contract
- [`site/docs/ledgers/BLOCKERS.md`](site/docs/ledgers/BLOCKERS.md) - open SDK, host, and E2E gaps encountered while dogfooding
- [`site/docs/ledgers/BLOOD_FEEDBACK.md`](site/docs/ledgers/BLOOD_FEEDBACK.md) - Blood compiler, runtime, and stdlib issues logged upstream
- [`LICENSE`](LICENSE) - MIT
- Upstream imports into `MarrowMC/marrow` and `MarrowMC`-maintained unofficial ports are strictly permissive-only (`MIT`, `BSD-2-Clause`, `BSD-3-Clause`, `Apache-2.0`, `CC0-1.0`, or `Unlicense`), checked for nested non-permissive assets, with preserved `LICENSE` files and copyright notices and credit to the original authors. The five ported mods (`LaserIO`, `JEI`, `Refined Storage 2`, `Ender IO + Modded Conduits`, `Mekanism + Generators`) are **unofficial Marrow ports**, each with standalone `LICENSE` and `THIRD_PARTY_NOTICES.md` files.
- Publishing your own mod (or a permitted community port in your own repo) to [`MarrowMC/registry`](https://github.com/MarrowMC/registry#allowed-licenses) accepts all 17 exact identifiers in `ALLOWED_LICENSES`, including `ISC`, `Zlib`, `MPL-2.0`, `LGPL-3.0-only`, `LGPL-3.0-or-later`, `GPL-3.0-only`, `GPL-3.0-or-later`, and community-only non-commercial `CC-BY-NC-SA-4.0` (use the exact SPDX ID, not bare `LGPL-3.0`, `GPL-3.0`, or `CC BY-NC-SA 4.0`). Publish copyleft and `CC-BY-NC-SA-4.0` mods from your own repo and include `LICENSE` (plus `NOTICE` or `COPYING` if applicable). `CC-BY-NC-SA-4.0` is rejected for `official: true` entries, `github.com/MarrowMC/*` repos, and `official: true` packs, cannot be used for commercial or monetized distribution, and requires preserving `LICENSE`, attribution, a change notice (label ports as unofficial), and ShareAlike. Submissions are source-only `.marrow` archives compiled by registry CI into their own standalone `.clot`, not statically linked into Marrow itself. See [Licenses and publishing](https://marrowmc.com/docs/sharing-and-kits/#licenses) (policy summary, not legal advice).
