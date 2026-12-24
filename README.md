<p align="center">
  <img src="site/public/icon-512.png" width="84" alt="Marrow" />
</p>

<h1 align="center">Marrow</h1>

<p align="center"><strong>The standalone native mod loader for Minecraft.</strong></p>

<p align="center">
  Native Blood execution, compact <code>.clot</code> modpacks, and deny-by-default sandboxing.<br />
  Attaches directly to unmodified vanilla Minecraft with zero Forge, Fabric, NeoForge, ASM, or Mixin.<br />
  <code>main</code> targets latest stable Minecraft <strong>26.4.1</strong> (JDK 25); for 1.7.10 and 1.21.1, see <code>archive/legacy-multi-version</code>.
</p>

<p align="center">
  <a href="https://marrowmc.com">Website</a> ·
  <a href="https://marrowmc.com/docs">Docs</a> ·
  <a href="site/docs/specs/MARROW_ARCHITECTURE.md">Architecture</a> ·
  <a href="site/docs/specs/VERSIONING.md">Versioning</a> ·
  <a href="https://discord.gg/Pjcg2AEC5M">Discord</a> ·
  <a href="https://x.com/usemarrow">X</a> ·
  <a href="LICENSE">License</a>
</p>

<p align="center">
  <img src="site/public/media/standalone-sunset-comp.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 running standalone Marrow with Bloodstream's built-in Complementary Reimagined grading preset" />
</p>
<p align="center"><sub>Captured on standalone Marrow running on unmodified vanilla Minecraft 26.1.2 using Bloodstream's built-in Complementary Reimagined single-pass LDR grading preset.</sub></p>

<details>
<summary>Compare Vanilla vs. Bloodstream and live standalone captures (Minecraft 1.7.10 and 26.1.2)</summary>
<br />
<table>
  <tr>
    <td><img src="site/public/media/standalone-sunset-vanilla.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 with Bloodstream off" /><br /><sub><strong>Vanilla:</strong> Bloodstream off, same scene on unmodified vanilla Minecraft 26.1.2.</sub></td>
    <td><img src="site/public/media/standalone-sunset-comp.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 with Bloodstream's built-in Complementary Reimagined grading preset" /><br /><sub><strong>Bloodstream:</strong> built-in Complementary Reimagined LDR grading preset at sunset.</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/standalone-drawer.webp" alt="Bloodstream live in-game shader drawer showing Off and 30 built-in presets beside the Ember Shrine on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Bloodstream drawer:</strong> switch between Off (default) and 30 built-in LDR grading presets over a live, unblurred world.</sub></td>
    <td><img src="site/public/media/standalone-1710-factory.webp" alt="Unmodified vanilla Minecraft 1.7.10 running an 18-mod cross-mod factory in world at 305 FPS on Java 8 with zero Forge" /><br /><sub><strong>Vanilla 1.7.10 (Java 8):</strong> 18-mod cross-mod factory running live in world at 305 FPS with zero Forge.</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/standalone-showcase-dark.webp" alt="Dark-slate Ember Forge machine screen with gauges and side I/O grid beside the Marrow Inspector drawer and Probe HUD on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Minecraft-native UI kits:</strong> integer-snapped dark-slate showcase screen, Inspector, and Probe HUD.</sub></td>
    <td><img src="site/public/media/standalone-laserio-beams.webp" alt="Early LaserIO preview showing depth-occluded dual-core beams on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>LaserIO (unofficial port):</strong> depth-occluded dual-core laser beams rendered in Blood (preview capture).</sub></td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="site/public/media/standalone-laserio-gui.webp" alt="Classic stone Laser Node North screen with six-face tabs and docked Holder drawer preview on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Classic stone screens:</strong> Laser Node screen preview with six-face tabs and docked Holder drawer.</sub></td>
  </tr>
</table>
<p align="center"><sub>All stills captured directly on standalone Marrow running on unmodified vanilla Minecraft.</sub></p>
</details>

> **Media & benchmark note:** All stills and videos are captured directly on standalone Marrow running on unmodified vanilla Minecraft (`1.7.10`, `1.21.1`, and `26.1.2`) with zero Forge, Fabric, NeoForge, ASM, or Mixin. Earlier shader FPS runs captured inside NeoForge with Sodium are excluded from standalone claims.

## Why Marrow

- **Compact, memory-mapped `.clot` images.** Mod manifests, hook tables, compiled native code, and assets pack ahead of time into one immutable file verified with a BLAKE3-256 integrity hash (not an asymmetric cryptographic signature).
- **Native hot paths.** Mod logic compiles to native machine code in Blood with zero garbage-collection pauses in tight simulation loops.
- **Safe by default.** Every mod starts with `caps: []` (no filesystem, network, or renderer access unless declared) and is quarantined automatically after 3 traps in 60 seconds.
- **Thin JDK 25 FFM Java host.** `host-core` (`host/src/`) builds `marrow-agent-core.jar` and `marrow-bridge-core.jar` with `--release 25` and JDK 25 FFM only (no JNI, no ASM, no Mixin, no `MVMAP`). Hooks on unobfuscated Minecraft `26.4.1` use the standard `java.lang.classfile` API (`ClassFileHooker` + `Mc264Hooks`) and direct-compiled typed classes in `com.marrow.mc264`. Legacy `1.7.10`, `1.21.1`, `26.1.2`, Java 8, and JNI live on `archive/legacy-multi-version`.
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

SDK v3 splits host access across **11** capability-scoped services under `marrow`: `Core` (pure `Common`), `Input`, `Assets`, `Net`, `Admin`, `Ui`, `Gpu`, `WorldRead`, `WorldWrite`, `Save`, and `Data`.

## Honest status

Marrow is in **active development** and targets the latest stable Minecraft release (**`26.4.1`**, JDK 25, SDK v3, SemVer `v0.3.x`; see [`VERSIONING.md`](site/docs/specs/VERSIONING.md)). All 8 external `MarrowMC/*` mod repositories target `26.4.1` and SDK v3. The table below also retains historical pre-v3 live proofs from `archive/legacy-multi-version`, where all `3/3` earlier vanilla versions (`1.7.10`, `1.21.1`, `26.1.2`) entered a real world live with `17` mods ([Bloodstream](https://github.com/MarrowMC/bloodstream) and `5` ports, which now live in their own repositories, and `11` performance mods that now live in [Vessel](https://github.com/MarrowMC/vessel)) and `7` raw upstream JARs (`0` traps). Here is what works today and what is still pending:

| Area | Works today | Pending / in progress |
|---|---|---|
| **Unified `host-core` & 1.21.1 / 26.1.2** | Multi-release `marrow-agent-core.jar` (`--release 8` base + `META-INF/versions/25` FFM overlay, zero ASM/Mixin) builds via `host/src/build-core.sh` (`.ps1`) with `0` JDK 25 `sun.misc.Unsafe` warnings (`a0f372f`) and a zero-alloc 8 KiB JDK 25 FFM ASCII scratch buffer (`7b8c36a`). Wires all `3/3` MC versions (including `MinecraftAdapter17`, `ShaderGbufferBridge`, `ShaderShadowPassDriver`, `VanillaJeiTransferBridge` `dec5d9b`, `HostWorldActions` `6002abd`, `ProxyBlockFactory.applyClientRenderLayer` `3d694ea`, and `VesselChunkRenderDriver` `040ac3f`), includes the `VirtualPackV2` vanilla `SERVER_DATA` guard, `30/31` validated `EnchantmentEffectComponents` (`30` on `1.21.1`, `31` on `26.1.2`, `be8967f`), strictly validated pure-vanilla worldgen features (`5b24096`), soft-optional non-`minecraft:` imported tag entries (`b18ce05`, clearing the `26.1.2` `enderio:painted_sand` Safe Mode error), and `VCAT` v1. `VanillaRecipeSynthesizer` stays restricted strictly to lossless stateless recipes: all `9` upstream custom crafting serializers (`428` recipes: `refinedstorage:recoloring`, `mekanism:mek_data`, `laserio:cardclear`, `upgrade_with_enchanted_book`, storage upgrades, and `shaped_entity_storage`) are genuinely stateful or return crafting remainders, so `0/428` are downgraded to vanilla JSON and instead defer cleanly via `VirtualPackV2` `getRaw` for the Blood mod engines (`9d93d508`; `VirtualPackV2Test` checks recipe deferral and `getRaw` access). Passes `jar --validate`, `--self-test`, and **`41/41`** registered `host-core` test suites (`cfc5057a`, registering `NativeShaderBridgeTest` `315` checks, `0` warnings, `0` unregistered `*Test.java`, `CrossLangWireTest --require-real` **`952/952`** on JDK 25 FFM, forced JNI, and JRE 8; `41` on JDK 25, `3` repeated with forced JNI, `41` on JRE 8 when available). Legacy `host/agent*`, `host/bridge`, `host/test`, and `host/build.{ps1,sh}` are retired and deleted (`-14,146 LOC`, `8cb914b`; only `host/src/` and `host/probe/` remain). Ships `2,996` `MVMAP` entries (`650` `1.7.10` [`128/188/334`, `70,626 B`] + `1,129` `1.21.1` [`273/223/633`, `139,593 B`] + `1,217` `26.1.2` [`326/241/650`, `203,054 B`], `413,273 B` total, `2,996/2,996` verified against all 3 real Mojang client JARs with `0` JAR errors, `412b72bb`), `34` `MCPT1` AOT patch targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `c4f3765`), and `CMD_SYNTH_MOUSE = 36` / `QUERY_SHADER_STATE = 14` / `HF_DEPTHTEX1_FBO = 0x3CC`. Live proofs: all `3/3` unmodified vanilla versions (`1.7.10`, `1.21.1`, `26.1.2`) enter a real world live with `17` mods and `7` raw upstream JARs (`0` traps, `0` `Couldn't load tag` / `Unable to load model` on `1.21.1` and `26.1.2`, `0` live `1.7.10` `FileNotFoundException` in `all17-v4` at `34b5018`, `176/176` JEI page-1 and page-2 icons filled in `all18-v5`; `a1d67353` resolved all `34/34` newly added Ender IO `1.7.10` block fallback textures in `VirtualPackV2` and filtered `5` missing `.ogg` `sounds.json` entries, and `8fb31cc9` deferred `DefaultAttributes` bootstrap ahead of `all18-v7`), plus `v10` live unmodified vanilla `1.21.1` shader checks (`4109d78`, `4/4` exit `0`, `0` GL/GLSL errors, `0` traps) and `26.1.2` in-world shader checks (off and `BSL`). | Replacing `b.sim` (`SimState`) with live mirrored/persisted state, finishing `1.21.1` `damage_type` `BackupConfirmScreen` / Ender IO `powered` fixes, and recording `pack.clot` in `bundle_sizes.json` (Windows x64 core artifacts and macOS `libmarrow.dylib` were refreshed in `df58a56`). |
| **Standalone 1.7.10** | Verified live on unmodified vanilla `1.7.10` (Java 8 + LWJGL 2, `fboEnable:true`, zero Forge, `0` traps, clean exit `0`) running the full `18`-mod cross-mod factory in world at `305 FPS` (`6a13f406`): `Ender IO` Stirling Generator + Energy Conduit + Alloy Smelter -> `Refined Storage 2` Importer + Disk Drive + Grid (`Vibrant Alloy` imported and withdrawn), `Mekanism` Wind Generator + Universal Cable + Energy Cube + Metallurgic Infuser + Logistical Transporter, `LaserIO` wrench-linked nodes + Item Card `Extract`/`Insert`, and `JEI` recipe modal (`ENTITY_ID_ZERO_SENTINEL` `PlayerInvSync`, name-first `ITEM_BLOCK_ITEM` binding, and `consumePlacedSide17` directional placement). Backed by `650/650` JAR-verified `MVMAP` entries (`128/188/334`, `70,626 B`), `0` live `FileNotFoundException`, `34/34` Ender IO `1.7.10` fallback textures resolved in `VirtualPackV2` (`a1d67353`), `MinecraftAdapter17`, and SHA-1 verified `guava-15.0` / `commons-lang3-3.1`. Supported by `marrow install --prism --mc 1.7.10` (plus `--create`/`--create-flatworld`), `arena-init`, and `launch-plan`. | macOS `arm64` `1.7.10` live verification and remaining long-tail `CMD_*` opcodes. |
| **Dynamic mod loader, SDK & fuse** | Exposes the `11`-service capability-split SDK v2 (`136` opcodes, including `DataV2.read_clot_section`, `WorldWrite.port_sync_state`, `WorldWrite.close_screen`, `PortBus`, and `Core.state_handle_get`/`set`) alongside **41** CLI commands and **`800/800`** property checks via `marrow prop` (`0` remaining non-Blood scripts outside `site/` and `host/`). Out-of-tree `marrow new`, `marrow sdk install`, `marrow test`, `marrow build`, `marrow fuse --compile`, `marrow inspect`, and `marrow install --prism --create --create-flatworld` work cleanly. `marrow fuse --no-vessel-patches` emits an empty 24-byte `MCPT1` table (`0` patches), and `marrow extract-baselines` accepts `--dll`, `--agent-jar`, and `--bridge-jar` overrides (`5278475`). The UI/runtime layer adds a `4096`-slot lazy multi-layer item icon atlas, zero-GL empty `HOOK_HUD_2D` frames (`a3c48d3`), and tooltip left-flip past right-side exclusions (`f4a6ffb`); loopback `GET /bench` emits `frame_min_us` and `frame_max_us` alongside frame percentiles (`f4a6ffb`). `marrow dev` hot-reloads `--dev --cdylib` slots over the 256-slot runtime loader, and `marrow abi-gen --check` keeps `HostAbi.java` synced. `0` Blood strict-wiring violations and `0` CI `hygiene-gate` violations across all 9 rules remain repo-wide. | End-to-end live reload latency receipt (`marrow dev`); `BUILTIN_MOD_COUNT = 0u32` and eviction of all `9` static built-in mod dependencies from `packages/runtime` landed in `14aee4f9`. |
| **5 Ported Mods (unofficial Marrow ports)** | They live in their own repositories: [MarrowMC/laserio](https://github.com/MarrowMC/laserio), [MarrowMC/refinedstorage](https://github.com/MarrowMC/refinedstorage), [MarrowMC/enderio](https://github.com/MarrowMC/enderio), [MarrowMC/mekanism](https://github.com/MarrowMC/mekanism), and [MarrowMC/jei](https://github.com/MarrowMC/jei). All **5/5** unofficial Marrow ports (verified `MIT`/`BSD`/`Apache-2.0`/`CC0`/`Unlicense`, each with standalone `LICENSE` and `THIRD_PARTY_NOTICES.md`, `40c3f49`) reach **100% registered block and item catalog parity with live unit tests**: **JEI** (`40` keybinds, DAG recipe tree and BOM calculator `1x`/`16x`/`64x`, bookmark grouping, `^color` search, `JUT2` cheat give, `7996cc5`), **LaserIO** (`3/3` blocks, `20/20` items, inline `LIOM1` metadata, committed-break deferred drop recovery, `fcedcc2`), **Refined Storage 2** (`352/352` upstream blocks [`368` total], `423` items, lossless 64-bit inventory hashes, `6` keybinds, `c83aae5`), **Mekanism + Generators** (`228/228` registered blocks, `414/414` items, `22` fluids, `67` chemicals, `2` entities, `10` keybinds, `11` pure-vanilla ore and salt worldgen features, `03c51e9`, `a1b4c49`), and **Ender IO + Modded Conduits** (`825/825` blocks [`838` total], `939/939` real items [`982` total], `37d7a86`; Slice G `8c2a0d3` promotes `11` inert blocks to live ticking pools, completing all `6/6` parity slices). All `3/3` versions (`1.7.10`, `1.21.1`, `26.1.2`) enter a real world live with `17` mods and `7` raw upstream JARs (`0` traps, `176/176` JEI page-1 and page-2 icons filled in `all18-v5`). `11` parity cases (vanilla and LaserIO) are defined in `tests/e2e/parity_cases.json` and checked by `marrow parity`; every other mod brings its own with `--cases`. | **Live `all18-v8` cross-mod factory verified end-to-end across `1.7.10`, `1.21.1`, and `26.1.2` (`6a13f406`, `0` traps, clean exit `0`)** covering `Ender IO` -> `Refined Storage 2` Grid withdrawal, `Mekanism` generation/infusion/transport, `LaserIO` card routing, and `JEI` `[+]` transfer. Remaining: 3D icon baking (`CMD_BAKE_ICON`) and automated pixel-diff parity runs against isolated upstream references. |
| **Vanilla recipes, fonts & audio** | `2,805/2,805` real vanilla `1.21.1` + `26.1.2` JAR recipes compiled, `17/17` real fonts parsed (with `ascii.png` bit-for-bit verified live), and `8,279/8,279` real `.ogg` files verified cleanly in offline suites. | **Live in-world E2E verification is pending** across all three Minecraft versions. |
| **Bloodstream & GLSL compiler** | `packages/core/glsl` translates legacy GLSL `120` stages to `#version 330 core` / `#version 410 core` (with `strip_layout_binding` for macOS GL 4.1 Core), compiling and linking `140/140` real stages across `BSL`, `Complementary Reimagined`, `MakeUp-UltraFast`, and `Bliss` over `101` `GlDispatch` ops with `ShaderGbufferBridge` wired into `host-core` and a `992 B` `MSFU` uniform parser. The shader host in `packages/engine/gpu` defaults to `Off` and ships **30** built-in single-pass LDR grading presets (preset 1 Euclidean horizon fog fixed), and the runtime draws the instant in-game drawer (`B`); the shader mod itself lives in [MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream). Commit `5e80c8c` (`194/194`) fixed the `-2` slug recompile-every-frame regression (`100-200x` slowdown + auto-exposure reset on `MakeUp`/`Bliss`), hit `0/0/0` per-frame `QueryUniformLoc`/`Uniform1f`/`Uniform1i`, cut mipmaps by `67-75%`, wired `uniform_2iv` `eyeBrightness`, and added `colortex1` seeding. Commit `9ca2d9a` (`71/71`) landed `4/6` G-buffer wiring fixes (`PR_FLAG_*` bit alignment, sealed `bs_export_shader_state_wire`, `host_gbuffers_bound` gating with `on_world_shadow`/`on_world_gbuffer`, and live `POST /config bloodstream.gbuffers_enabled` toggling). `v10` (`4109d78`, live unmodified vanilla `1.21.1`) passed `4/4` exit `0` with `0` GL/GLSL errors and `0` traps: `MakeUp-UltraFast` upper sky dome is fixed (`26.37% -> 5.68%` black, blue sky and clouds), `BSL` frame-1 `smooth_eye_sky` is fixed (toggle MAE `30.50 -> 4.06`, `+2f` vs `+81f` `0.93`, fused vs built-in `0.824`), and `Bliss` cold-start is fixed (`6.84% -> 0.16%`, fused `Bliss` vs solo `11.97 -> 3.934`). Follow-ups for `v11` have since landed pre-water deferred + `depthtex1` copy (`057bfc8`/`6a56c03`), shadow-space `Matrix4f` reuse (`0ffc181`), and `oldLighting` flags (`1f9aa007`/`cfc5057a`). Standalone idle FPS benchmarks remain in progress. | **2026-12-24 live 4-pack G-buffer parity verified on vanilla `1.21.1`** across `BSL v10.1.1`, `Complementary Reimagined r5.9.3`, `MakeUp-UltraFast 9.6b`, and cold + hot-switched `Bliss v2.1.2` (`0.0086` cold/hot MAE, `0` GL/GLSL errors, `0` traps). Shadow-pass throughput optimization on Apple M4 OpenGL 4.1 remains in progress. |
| **Performance** | The performance mods live in their own repository, [MarrowMC/vessel](https://github.com/MarrowMC/vessel); Marrow bundles none. Marrow keeps the native terrain renderer, bootstrap `VesselRuntime`, `34` `MCPT1` AOT patch targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `c4f3765`), pure-Blood `cmd_bench_ab`/`cmd_bench_all`, and `BenchProbe` (`gl_vendor`/`gl_renderer`/`gl_version` + pure-Java `verifyPng`) pass unit tests. `air` (Apple M4) and `blade` (RTX 3080 Ti) are both staged; `renderClouds:"false"` (`clouds:false` on `1.7.10`), `marrow fuse --no-vessel-patches` (`5278475`), and `marrow bench-ab` (`--clot <path>` for any fused mods folder, `--clot-arm-b <path>`, `--hide-hud`, `--hide-hand`, `min_ms`, and opt-in `--ignore-zero-cpu-daemons` / `--ignore-idle-process <name>` with fail-closed `<= 0.5%` CPU, hard-blocked compilers and JVMs, and `ignored_processes` recorded in receipts; `--resume` verifies `hide_hud`, `hide_hand`, and Arm B's `.clot` SHA-256 digest, `ad9f77e`) are ready and waiting on a quiet idle window. | **Unified-probe 3-trial `bench-ab` receipts pending.** Earlier asymmetric-timer receipts were retracted; all arms now align on LWJGL `3.3.3` and `bench-probe.jar` (`waitChunks=true`, `10 s` window). |

## Measured numbers

All figures below come directly from recorded receipts in [`tests/bench/receipts/`](tests/bench/receipts/) (Windows x64, `--opt=2`) or exact counts of this checkout. Unmeasured items stay `pending`.

| Metric | Result | Conditions / Receipt |
|---|---:|---|
| Native `marrow` CLI (`marrow.exe`) | **8.81 MiB** | Windows x64, `--opt=2` (9,234,432 B, refreshed in `df58a56`; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| Windows runtime core (`host-core`) | **5.69 MiB** | `marrow.dll` (3,875,840 B / 3.70 MiB, `blood 0.0.12 --cdylib --opt=2`) + `marrow-bridge-core.jar` (93,018 B) + `marrow-agent-core.jar` (1,994,483 B / 1.90 MiB) = 5,963,341 B (**1.07x** smaller than Fabric 0.19.3 + API at 6.10 MiB; **2.61x** smaller than NeoForge 21.1.250 at 14.84 MiB; measured at `384b60c` in `df58a56`; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| macOS runtime library (`libmarrow.dylib`) | **3.59 MiB** | Apple M4 macOS `arm64`, `blood 0.0.13` (3,760,704 B, measured at `d006aaf` in `df58a56`; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| Fused `pack.clot` | **pending** | `status: "pending_build"` in [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json) |
| Unified Java host (`host/src/`) | **86,285 LOC** | Non-test Java: bridge (3,609) + `--release 8` base (82,171) + `java25` FFM overlay (505); zero ASM/Mixin. Legacy `host/agent*`, `host/bridge`, `host/test`, and `host/build.{ps1,sh}` deleted (`-14,146 LOC`, `8cb914b`). |
| Offline 200-mod manifest fuse (`marrow bench --mods 200`) | **0.631 ms** | Packs manifests and 200 synthetic assets into a **36.0 KiB** `.clot` image (36,864 B); does not compile Blood code or start a JVM ([`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| Warm 200-mod `.clot` `mmap` + header check | **56.1 us** | 55.6 us `mmap` + 0.5 us header; `+ 22.1 us` BLAKE3-256 verify; cold first `mmap`: **5.56 ms** (3-run median: 46.6 us warm, 4.48 ms cold) |
| Asset lookup (`.clot` VFS) | **12.26 ns/op** | 10,000 / 10,000 hits ([`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| 10,000-node SoA factory tick | **35.56 us/tick** | **0 B** allocated, 281.2M nodes/s (**7,500 edges**), vs. OpenJDK 25 `HashMap<Long, BlockEntity>` **181.44 us/tick** (180.0 KB/tick, **5.10x** faster) and cached direct-ref OOP **80.03 us/tick** (**2.25x** faster), bit-exact checksum `62670352` ([`java_blockentity_10k.json`](tests/bench/receipts/java_blockentity_10k.json)) |
| 5-mod upstream asset import (`marrow import-assets`) | **2,788/2,788 PNGs** | `jei`, `refinedstorage`, `enderio`, `mekanism`, `laserio`: **21,435** included assets (**59** sounds), **420.34 ms** under concurrent load, **28.26 MB** `.clot` vs. **56.07 MB** ZIPs, **0** failed ([`asset_import.json`](tests/bench/receipts/asset_import.json)) |
| End-to-end live reload (`marrow dev`) | **pending** | No receipt records end-to-end save-to-reload latency yet; incremental `--dev` DLL compile-only baseline is **315 ms** in [`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json) (excluding file watching, shadow copy, and HTTP dispatch). |
| Standalone `1.21.1` FPS (`RD=12`, Java 21, LWJGL `3.3.3`, 10 s unified probe) | **pending** (3-trial receipt) | Earlier asymmetric-timer receipts (`ab_adais_1080p.json`, `ab_blade_1080p.json`, `ab_air_720p.json`) were retracted after unifying all arms onto `bench-probe.jar` (`glfwSwapBuffers`) with `waitChunks=true` and a `10 s` window. Preliminary single/dual runs: RTX 3080 Ti Laptop (`1920x1080`) **482.8** med FPS vs. Vanilla **368.1** (`+31.2%`), Marrow bare **364.1** (`-1.1%`), and NeoForge + Sodium stack **1,672.5** (`-71.1%`); Apple M4 (`1280x720`) **552.0** med FPS vs. Vanilla **502.2** (`+9.9%`), Marrow bare **454.3** (`-9.5%`), and Sodium stack **724.0** (`-23.8%`). |

<sub>For future end-to-end reference, [`prism_startup.json`](tests/bench/receipts/prism_startup.json) logs full JVM + OpenGL + modpack cold launches to title screen on the same machine ranging from 15.2 s (NeoForge 1.21.1, 5 JARs) to 45.8 s (ATM10SKY 1.21.1, 329 JARs) and 96.1 s (E2E 1.12.2, 271 JARs). Those full-client timings are not comparable to Marrow's offline `.clot` fuse step.</sub>

## How it works & packages

Marrow packs manifests, `MCPT1` patch tables, hook metadata, compiled mod code, and assets into a single `.clot` image verified with BLAKE3-256 and mapped directly with `mmap`. The unified multi-release Java host (`host/src/`) bridges vanilla Minecraft over a 10-function `marrow_*` C ABI (FFM on Java 25, plus 15 JNI entrypoints on Java 8/21) with zero ASM or Mixin, 45 typed hooks (bits `0..44`), `2,996` JAR-verified `MVMAP` mapping entries (`650` `1.7.10` [`128/188/334`, `70,626 B`] + `1,129` `1.21.1` [`273/223/633`, `139,593 B`] + `1,217` `26.1.2` [`326/241/650`, `203,054 B`], `413,273 B` total, `0` JAR errors, `412b72bb`), and `34` `MCPT1` AOT patch targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `c4f3765`). Mods declare `caps: []` by default and are quarantined automatically after 3 traps in 60 seconds.

All **66** active Blood packages live in [`workspace.blood`](workspace.blood) under a strict dependency DAG (`Tier 0..7`, `259` edges, `0` cycles, `0` upward deps, `0` strict-wiring violations; `Tier(dep) < Tier(pkg)` across Tiers `0..5` and `7`, with acyclic intra-Tier-6 mod dependencies allowed):

| Tier | Count | Packages | Responsibility |
|---:|---:|---|---|
| **0** | 1 | `prim` | Zero-dependency primitives and zero-allocation helpers (`caps: []`, `deps: []`) |
| **1** | 21 | `audio`, `bcfg`, `cmd`, `expr`, `font`, `gl_api`, `graph`, `http`, `image`, `input`, `math`, `nbt`, `pack`, `resource`, `semver`, `sys`, `text`, `theme`, `thermo`, `wire`, `zip` | Wire ABI, `.clot` codec/BLAKE3, pure-Blood GL contracts, C11 OS/GL/JNI shim, math, PNG, NBT, text, commands, semver, audio, fonts, ZIP, input, expressions, themes, graphs, thermo, HTTP, config |
| **2** | 24 | `abi_vtable`, `ai`, `anim`, `chunk`, `combat`, `component`, `content`, `craft`, `datapack`, `diag`, `glsl`, `launcher`, `layout`, `manifest`, `mappings`, `mesh`, `net`, `noise`, `particle`, `patch`, `portal`, `save`, `schematic`, `video` | Manifests, `MVMAP` mappings, `MCPT1` AOT patches, `abi_vtable`, GLSL `120 -> 330/410` Core compiler, `MCP1` components, datapacks, saves, crafting, layout, meshes, content, combat, AI, net, noise, anim, schematics, particles, diag, portals, chunks, video, launcher |
| **3** | 9 | `bot`, `gpu`, `importer`, `marrow` (`packages/sdk`), `progress`, `storage`, `world_mirror`, `world_pool`, `worldgen` | Public SDK (`11`-service capability-scoped v2 with `136` opcodes, legacy v1 wrappers, and `SimHost`/`SimHostV2`), OpenGL pipeline, `world_mirror`, `world_pool`, storage, progression, worldgen, bot, upstream asset importer |
| **4** | 1 | `ui` | Immediate-mode 2D HUD and semantic UI tree (integer-snapped pixel rendering) |
| **5** | 4 | `agent`, `cli`, `kit_studio`, `kit_vanilla` | Loopback HTTP/1.1 headless driver and quarantine, dark/light Minecraft-native UI kits, 41-command native `marrow` CLI |
| **6** | 6 | `examples/*` (6): `ember`, `optic`, `probe`, `showcase`, `siphon`, `vitals` | Example mods |
| **7** | 1 | `runtime` (`packages/runtime`) | Native shared library (`marrow.dll`/`.dylib`/`.so`), `.clot` mount, 256-slot loader, 10-function `marrow_*` C ABI + 15 JNI exports |

The Java host (`host/src/` and `host/probe/`; legacy `host/agent*`, `host/bridge`, `host/test`, and `host/build.{ps1,sh}` retired in `8cb914b`) sits outside the Blood workspace DAG and binds only the `marrow_*` C ABI and JNI bridge.

The single `cli` binary exposes **41** commands (with **800/800** property checks via `marrow prop`): `new`, `check`, `test`, `prop`, `abi-gen`, `build-host`, `parity`, `mod-parity`, `snapshot`, `sdk`, `build`, `fuse`, `inspect`, `mvmap`, `import-assets`, `dev`, `install`, `drive`, `mcp`, `skill`, `bench`, `bench-ab`, `bench-all`, `audit-legacy`, `audit-mods`, `diff-png`, `docs`, `arena-init`, `launch-plan`, `capture-docs`, `capture-site`, `encode-web`, `gen-pack`, `gen-200-mods`, `extract-baselines`, `e2e`, `record`, `mc-driver`, `test-tiers`, `doctor`, `tree`.

## Quick start

Requires Git, the [Blood](https://blood-lang.org/) toolchain ([`anomalyco/blood`](https://github.com/anomalyco/blood)), a JDK, and a C11 compiler (to build the native runtime library):

- **Blood toolchain:** requires **`v0.0.19+`** from [`anomalyco/blood`](https://github.com/anomalyco/blood) (`v0.0.21+` recommended on Windows for the prebuilt `windows-x86_64` archive; prebuilt archives also cover Linux `x86_64` and macOS `arm64`; see [CI](.github/workflows/ci.yml) for the pinned version and `BLOOD_URL_WINDOWS` / `BLOOD_VERSION_WINDOWS` overrides).
- **JDK:** `host/src/build-core.sh` / `.ps1` requires **JDK 25** (`--release 25`, FFM only; set `MARROW_MC264_CP` to also compile `host/src/mc264` against unobfuscated Minecraft `26.4.1`).

You can build from a local checkout below, or use [`site/public/install.ps1`](site/public/install.ps1) (Windows) / [`site/public/install.sh`](site/public/install.sh) (macOS/Linux) to install `marrow`, the SDK workspace tree, and built runtime/agent artifacts.

```sh
# 1. Build the native CLI, runtime shared library, and unified multi-release host-core
blood --db /tmp/marrow-db build cli.main --opt=2 -o marrow
blood --db /tmp/marrow-db build runtime --cdylib --opt=2 -o packages/runtime/build/libmarrow.so
./host/src/build-core.sh                 # .\host\src\build-core.ps1 on Windows
marrow build-host                        # build standalone Java host JARs

# 2. Install the SDK (includes kit_vanilla and deps; add --full for kit_studio), scaffold, test, fuse, and watch a mod
marrow sdk install
marrow new whereami
marrow test whereami
marrow fuse whereami -o pack.clot --mc 26.4.1 --compile
marrow inspect pack.clot
marrow dev whereami --game-dir ./run

# 3. Install into PrismLauncher (26.4.1)
marrow install --prism --mc 26.4.1

# 4. Verify ABI, workspace DAG, snapshots, parity cases, and pixel diffs
marrow check .
marrow abi-gen --check --out-java host/src/main/java/com/marrow/hostcore/HostAbi.java
marrow parity --json
marrow snapshot --actual tests/e2e/snapshots --golden tests/e2e/snapshots
marrow diff-png a.png b.png --crop 0,0,128,128

# 5. Create a deterministic arena world, drive --agent, or connect MCP
marrow arena-init --version 26.4.1 --game-dir ./run
marrow drive state --game-dir ./run
marrow mcp --game-dir ./run

# 6. Import verified upstream mod assets or extract staged baseline receipts
marrow import-assets <mod-dir> ./upstream.zip -o mod.clot   # rules come from <mod-dir>/import.bcfg
marrow extract-baselines --dll ./marrow.dll --agent-jar ./marrow-agent-core.jar --bridge-jar ./marrow-bridge-core.jar
# bench-ab also supports --clot-arm-b <path>, --hide-hud, --hide-hand, --ignore-zero-cpu-daemons, and --ignore-idle-process <name>
```

### Build the site and docs

The guides are Markdown in [`site/content/docs`](site/content/docs), built by [Bloodline](https://github.com/G9Pedro/bloodline). It needs Blood `v0.0.19` and Clang 16+. From the root of this repository, build it at the commit CI pins and put it on `PATH`:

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
- [`site/docs/specs/MARROW_ARCHITECTURE.md`](site/docs/specs/MARROW_ARCHITECTURE.md) - wire ABI, `.clot` layout, and full architecture spec
- [`site/docs/ledgers/BLOCKERS.md`](site/docs/ledgers/BLOCKERS.md) - open SDK, host, and E2E gaps encountered while dogfooding
- [`site/docs/ledgers/BLOOD_FEEDBACK.md`](site/docs/ledgers/BLOOD_FEEDBACK.md) - Blood compiler, runtime, and stdlib issues logged upstream
- [`LICENSE`](LICENSE) - MIT
- The five ported mods (`LaserIO`, `JEI`, `Refined Storage 2`, `Ender IO + Modded Conduits`, `Mekanism + Generators`) are **unofficial Marrow ports** whose imported assets come strictly from verified permissive upstream licenses (`MIT`, `BSD`, `Apache-2.0`, `CC0`, or `Unlicense`), each with standalone `LICENSE` and `THIRD_PARTY_NOTICES.md` files.
