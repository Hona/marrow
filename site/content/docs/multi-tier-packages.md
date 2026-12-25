---
title: Multi-tier packages (Tier 0 to 7)
description: How Marrow's 67-package strict DAG (258 edges, Tier 0 prim through Tier 7 runtime), marrow check --strict-wiring, manifest v2 capability-scoped provide, and the MVT1 abi_vtable boundary keep builds acyclic and sandboxed.
---

Marrow organizes all **67** workspace members declared in `workspace.blood` (**258** dependency edges, **0** cycles, **0** upward deps, **0** strict-wiring violations) into **8** numbered tiers (`0` through `7`), enforced by `package_tier` and `find_workspace_dag_violation` in `cli/cmd_new_check.blood`. A strict upward-only graph stops circular imports, keeps OS and GPU symbols out of pure game math, and prevents every package from reinventing endian or hashing helpers.

## 1. The 67-package tier map (Tier 0 to 7) {#tiers-map}

| Tier | Count | Role | Packages |
|---|---|---|---|
| Tier 0 | `1` | Zero-dependency bedrock (`caps: []`, `deps: []`) | `prim` (`bytes`, `json`, `math`, `mutf8`, `path`, `rng`, `sort`, `text`, `voxel`) |
| Tier 1 | `22` | Core codecs, formats, RHI, and OS/Metal leaf shims | `wire`, `pack`, `math`, `image`, `sys`, `resource`, `graph`, `thermo`, `nbt`, `text`, `cmd`, `semver`, `audio`, `font`, `zip`, `input`, `expr`, `theme`, `http`, `bcfg`, `gl_api`, `rhi` |
| Tier 2 | `23` | Higher-level engines, compilers, and ABI contracts | `manifest`, `save`, `craft`, `layout`, `mesh`, `content`, `combat`, `collide`, `ai`, `net`, `noise`, `anim`, `schematic`, `particle`, `diag`, `portal`, `chunk`, `video`, `launcher`, `abi_vtable`, `glsl`, `component`, `datapack` |
| Tier 3 | `9` | Mod SDK, storage, GPU renderer, and world runtime | `marrow` (17-service capability-split mod SDK v3, 345 schema-generated opcodes across `Core`, `Input`, `Assets`, `Net`, `Admin`, `Ui`, `Gpu`, `WorldRead`, `WorldWrite`, `Save`, `Data`, `InputWrite`, `MenuWrite`, `Audio`, `Mic`, `Files`, `Cache`, with open `u64` `PortBus` domains, fail-loud `SdkError`, `state_claim`/`state_release`/`state_drop`, pure-`Common` `Core`, `Ui.gui_screen_open/id`/`set_clipboard`/`send_chat`, `Gpu.camera_pose`, and explicit `player_id` on `player_pos`/`player_dim`/`close_screen`), `storage`, `progress`, `worldgen`, `bot`, `importer`, `gpu`, `world_mirror`, `world_pool` |
| Tier 4 | `1` | Immediate-mode 2D pixel UI toolkit | `ui` |
| Tier 5 | `4` | Kits, headless test agent, and native CLI | `agent`, `kit_studio`, `kit_vanilla`, `cli` (49 CLI commands) |
| Tier 6 | `6` | Examples (`6`), plus all external mods | Examples `vitals`, `optic`, `probe`, `siphon`, `ember`, `showcase` |
| Tier 7 | `1` | Fused native `--cdylib` entrypoint | `runtime` |

## 2. Strict DAG rules and the Tier 6 mod rule {#tiers-dag-rules}

- **Strict inequality `Tier(dep) < Tier(pkg)`:** Applies to every dependency edge originating in Tiers `0..5` and `7`, and to every cross-tier edge out of Tier `6`. A Tier 2 package cannot depend on another Tier 2 package, and nothing in Tiers `0..6` may depend on `runtime`.
- **Intra-Tier-6 mod dependencies:** When both endpoints are Tier 6 mods (`is_mod == true`), `find_workspace_dag_violation` permits `Tier 6 -> Tier 6` edges (for example an addon mod depending on a library mod) and runs an iterative 3-color DFS (`0` unvisited, `1` visiting, `2` done) to reject self-loops and cycles with `DagViolation { pkg, dep, is_cycle: true }`.
- **Default tier for external mods:** Any unrecognized package with `is_mod == true` is assigned Tier `6` by `package_tier`; unrecognized workspace packages (`is_mod == false`) return `.None` and fail `marrow check`.

## 3. Running marrow check --strict-wiring {#tiers-strict-wiring}

`marrow check` always verifies the 8-tier DAG. Passing `--strict-wiring` runs `scan_strict_wiring` across the workspace and emits deterministic `WiringViolation` diagnostics for six repository-wide hygiene rules (add `--json` for CI scripts or `--blood` to include compiler checks). The workspace has **0** strict-wiring violations after moving all remaining harness scripts under `tests/` (`bench-ab`, `bench-all`, `mod-parity`, `capture-site`, `mc-driver`, and `test-tiers`, alongside mod auditing, 200-mod generation, baseline extraction, snapshot diffing, property suites, E2E runs, and recording) into the native `marrow` CLI.

```sh title="Verify DAG and wiring rules"
marrow check --strict-wiring
marrow check --strict-wiring --json
```

| Rule key | What it catches | Allowed exception |
|---|---|---|
| endian_helper | Duplicate local little-endian read/write helpers in `.blood` files | Only `packages/core/prim/` and `packages/core/wire/` |
| hex_nibble | Duplicate local hex-nibble helpers in `.blood` files | Only `packages/core/prim/` and `packages/core/wire/` |
| clot_magic | Manual quoted `CLOT` magic literals in `.blood` files | Only `packages/core/pack/` |
| non_blood_script | Stray `.ts`, `.js`, `.mjs`, `.ps1`, `.sh`, or `.py` tooling scripts | Browser frontend under `site/` and JVM scripts under `host/` |
| hardcoded_user_path | Hardcoded Windows user-profile paths in `.blood` source | None |
| em_dash | Forbidden Unicode em dash (`U+2014`) in source | None |

| Area | Summary |
|---|---|
| Workspace DAG | `67` packages (`Tier 0..7`), `258` edges, `0` cycles, `0` upward deps |
| Single native CLI | `49` CLI commands covering scaffolding, tests, fusion, registry, driving, MCP, logos, and benchmarks |
| Rendering & shaders | `MRHI` v1 over `Renderpearl` (Vulkan and native Metal 3) plus `glsl` shaderpack compiler |
| Bytecode hooks | Direct-compiled `com.marrow.mc264` and JDK 25 `java.lang.classfile` (`ClassFileHooker`) on unobfuscated `26.4.1` |
| Host bridge | JDK 25 FFM `marrow-agent-core.jar` (`--release 25`, zero JNI, Mixin, or ASM) |

## 4. Two capability firewalls and manifest v2 provide {#tiers-firewalls}

Every mod crosses **two** independent capability firewalls. First, `package.blood` sets `caps: []` and lists `marrow.blood` under `unloaded`, so the Blood compiler blocks ambient OS access (filesystem, sockets, processes) at compile time. Second, `marrow.blood` declares the engine capabilities and hooks the mod requests at fuse time.

:::tabs
```blood label="package.blood (compiler firewall)"
Package {
    name: "siphon"
    caps: []
    test_caps: [.Fs]
    unloaded: ["examples/siphon/marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "wire", caps: [] },
        Dep { name: "graph", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "ui", caps: [] },
    ]
}
```

```blood label="marrow.blood (engine firewall)"
Mod {
    id: "siphon"
    name: "Siphon"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Gen, .Machine, .Hud, .Net]
    hooks: [.ServerTick, .ClientTick, .ChunkGen, .Hud2d, .NetS2c]
    deps: []
}
```

```blood label="Generated v2 provide sandbox"
// Emitted by manifest.emit_fused_dispatch_v2 for a mod with caps: [.Hud].
// Only the services granted by that mod's own caps_mask are in scope (non-transitive).
provide { marrow.Core = marrow.BmodCoreLayer(ctx), marrow.Ui = marrow.BmodUiLayer(ctx) } {
    vitals.on_hud_2d()
}
```
:::

In `packages/core/manifest` v2, manifests can also declare `provides` virtual aliases (for example `"logistics.energy@1"`), `optional_deps`, `breaks`, and `exports`. If two compatible mods advertise the same virtual alias, the solver fails with `SolveError.AmbiguousProvides`. For privileged host capabilities (`CAP_FS`, `CAP_NET_RAW`, `CAP_PROCESS`), `solve_topo_with_allow_caps` ignores each manifest's own `allow_caps` field so neither a mod nor a pack can approve itself; only the caller's `root_allow_caps` grants them.

When generating dispatch code, `manifest.emit_fused_dispatch_v2` (and `manifest.emit_bmod_entry_shim` for dynamic `.bmod` mods) wraps each 0-argument hook invocation inside a strict lexical `provide { ... }` block that binds only the `marrow.*` layers unlocked by that mod's own `caps_mask`. Before codegen or `SimHost` runs, `marrow test`, `marrow check`, and `marrow build` preflight every subscribed hook's `needs` list against `marrow.blood` so missing grants report the hook's own source line rather than the generated dispatch shim. If a manifest subscribes to a hook that its target Minecraft host does not dispatch yet (for example `.ChunkDecorate`, `.EffectTick`, `.LootModify`, or `.PortalIgnite` on `26.4.1`), `marrow check` and `marrow fuse` emit a non-fatal warning so offline `SimHost` testing still succeeds without silent runtime surprises. A helper dependency cannot silently widen its caller's grant: calling `marrow.Admin` without holding it fails compilation with `rejected service_wiring: this call needs marrow.Admin`. See [Your first mod](first-mod.md#cap-service-map) and [Architecture](architecture.md) (which covers the JDK 25 FFM `host-core` agent, `0x91BB175C2DA2780D` ABI schema hash, and 5 disjoint `192 B` SPSC rings).

| SDK v3 service | marrow.blood capability | Generated binding |
|---|---|---|
| `marrow.Core` | Always granted | `marrow.BmodCoreLayer(ctx)` |
| `marrow.Input` | `.Input` | `marrow.BmodInputLayer(ctx)` |
| `marrow.Assets` | `.Assets` | `marrow.BmodAssetsLayer(ctx)` |
| `marrow.Net` | `.Net` | `marrow.BmodNetLayer(ctx)` |
| `marrow.Admin` | `.Host` | `marrow.BmodAdminLayer(ctx)` |
| `marrow.Ui` | `.Hud` | `marrow.BmodUiLayer(ctx)` |
| `marrow.Gpu` | `.Render` | `marrow.BmodGpuLayer(ctx)` |
| `marrow.WorldRead` | `.WorldRead` | `marrow.BmodWorldReadLayer(ctx)` |
| `marrow.WorldWrite` | `.WorldWrite` | `marrow.BmodWorldWriteLayer(ctx)` |
| `marrow.Save` | `.Save` (or `.WorldWrite`) | `marrow.BmodSaveLayer(ctx)` |
| `marrow.Data` | Any of `.WorldRead`, `.Assets`, `.Gen`, `.Machine` | `marrow.BmodDataLayer(ctx)` |
| `marrow.InputWrite` | `.InputWrite` (client-only) | `marrow.BmodInputWriteLayer(ctx)` |
| `marrow.MenuWrite` | `.MenuWrite` (client-only) | `marrow.BmodMenuWriteLayer(ctx)` |
| `marrow.Audio` | `.Audio` (client-only) | `marrow.BmodAudioLayer(ctx)` |
| `marrow.Mic` | `.Mic` (client-only) | `marrow.BmodMicLayer(ctx)` |
| `marrow.Files` | `.Files` (client-only) | `marrow.BmodFilesLayer(ctx)` |
| `marrow.Cache` | `.Cache` | `marrow.BmodCacheLayer(ctx)` |

## 5. The dynamic .bmod boundary (MVT1 abi_vtable) {#tiers-abi-vtable}

External user-compiled `.bmod` libraries cannot link directly against Tier 7 `runtime` internals. Instead, `packages/core/abi_vtable` (Tier 2, depending only on `wire`) fixes a versioned `@repr(C)` C-ABI tagged with `ABI_VTABLE_MAGIC` (`0x4D56_5431u32`, `"MVT1"`) and `ABI_VTABLE_VERSION` (`4u32`). Every `.bmod` exports a single symbol named `BMOD_ENTRY_SYMBOL` (`"bmod_entry"`).

| Struct | Size and align | Key fields | Validation helpers |
|---|---|---|---|
| BmodHeader | `88 B` (`BMOD_HEADER_BYTES`), 8-byte aligned, zero implicit pad | `magic`, `abi_version`, `struct_size`, `reserved`, `hooks_mask`, `caps_required`, `mod_id_hash`, plus `fn_init`, `fn_dispatch` (required non-zero), `fn_shutdown`, `fn_query`, `fn_save`, `fn_load` | `check_bmod_load`, `bmod_header_encode`, `bmod_header_decode`, `bmod_header_validate_bytes` |
| MarrowServiceVtable | `200 B` (`VTABLE_BYTES`), 8-byte aligned, zero implicit pad | `magic`, `abi_version`, `struct_size`, `mod_slot` (`0..255`), `granted_caps`, `host_ctx`, `host_caps_mask`, `mc_code`, `reserved`, plus `VTABLE_FN_SLOT_COUNT` (`19`) `u64` trampolines (`SVC_COUNT = 17` services `SVC_CORE..=SVC_CACHE`, `fn_log_call`, `fn_alloc_scratch`) | `check_service_vtable`, `vtable_caps_check`, `vtable_checked_fn`, `vtable_validate_bytes` |

Every service trampoline shares one signature (`SVC_TRAMPOLINE_SIG`: `(host_ctx: u64, mod_slot: u32, op: u32, in_ptr: u64, in_len: u32, out_ptr: u64, out_cap: u32) -> i32`) and returns `SVC_ERR_OK` (`0`) or a negative code (`SVC_ERR_DENIED`, `SVC_ERR_UNKNOWN_OP`, `SVC_ERR_BAD_ARG`, `SVC_ERR_TOO_SMALL`, `SVC_ERR_UNSUPPORTED`, `SVC_ERR_TRAP`). Because methods dispatch by `op` code over typed buffers, Marrow can add new SDK operations without shifting existing vtable offsets; in ABI v4, `fn_log_call` and `fn_alloc_scratch` sit in the fixed 64-byte header and new services append at `64 + 8 * svc_id` (`200 B` for 17 services, with `SDK1` prefix compatibility).

```blood title=check_bmod.blood
namespace my_loader

/// Validates an external .bmod header against an approved capability and hook policy.
pub fn verify_hud_bmod(mod_id_hash: u64, fn_dispatch: u64) -> abi_vtable.VtableErr {
    let hdr: abi_vtable.BmodHeader = abi_vtable.BmodHeader {
        magic: abi_vtable.ABI_VTABLE_MAGIC
        abi_version: abi_vtable.ABI_VTABLE_VERSION
        struct_size: abi_vtable.BMOD_HEADER_BYTES.to_u32()
        reserved: 0u32
        hooks_mask: 1u64 << 2u32
        caps_required: abi_vtable.SVC_BIT_CORE | abi_vtable.SVC_BIT_UI
        mod_id_hash: mod_id_hash
        fn_init: 0u64
        fn_dispatch: fn_dispatch
        fn_shutdown: 0u64
        fn_query: 0u64
        fn_save: 0u64
        fn_load: 0u64
    }

    let allowed: u64 = abi_vtable.SVC_BIT_CORE | abi_vtable.SVC_BIT_UI
    let policy: abi_vtable.VtableCapsCheck = abi_vtable.vtable_caps_check(
        allowed,
        abi_vtable.VALID_HOOKS_MASK,
        allowed,
    )
    let _ = wire.MC_26_1_2
    abi_vtable.VtableCapsCheck.check_load(policy, hdr)
}
```

## 6. Picking the right tier for a new package {#tiers-picking}

:::steps
1. **Start at the lowest tier that fits your dependencies**

   List every workspace package your new package must import. Its tier must be strictly greater than `max(Tier(dep))` (unless it is a Tier 6 mod depending on another Tier 6 mod).

2. **Extend prim instead of adding another Tier 0**

   Tier 0 contains only `prim`. Put pure, zero-allocation, zero-dependency helpers (endian reads, varints, hex, MUTF-8, math, sorting) in `prim` so every tier can share them.

3. **Keep pure formats in Tier 1 and compilers or rules in Tier 2**

   Use Tier 1 for standalone codecs and leaf shims (`nbt`, `zip`, `bcfg`, `gl_api`). Use Tier 2 when you compose Tier 1 formats (`glsl` uses `zip` + `text`; `component` uses `wire` + `nbt`; `patch` uses `wire`).

4. **Place playable mods and examples in Tier 6**

   Put every mod under `mods/<name>` (with `caps: []` and `unloaded: ["mods/<name>/marrow.blood"]`), then register the new workspace member in `workspace.blood` and `package_tier` in `cli/cmd_new_check.blood`, and run `marrow check --strict-wiring`.
:::
