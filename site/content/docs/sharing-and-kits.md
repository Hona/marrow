---
title: Bundling & sharing UI kits
description: Author mods, reusable libraries, UI kits, and modpacks with SemVer ranges, a non-transitive capability firewall, and the source-only .marrow verification format.
---

Every shareable package uses one `marrow.blood` manifest tagged with a `manifest.PkgKind`. Packs never ship precompiled binaries. `.marrow` (`MRWPKG01`) is currently the source-archive verification format (`manifest.validate_marrow_archive`); local and CI workflows build directly from folders into a BLAKE3-verified `.clot` pack image via `marrow fuse --compile`.

## Four package kinds {#kinds}

| Kind | Manifest header | When to use it |
|---|---|---|
| .Mod | `Mod { ... }` | Stateful runtime mod with its own slot in the fused mod table. |
| .Library | `Library { ... }` | Reusable logic, math, or codecs with zero hook-slot overhead. |
| .Kit | `Kit { ... }` | Composable UI, network, or gameplay kit consumed by other mods. |
| .Pack | `Pack { ... }` | Root modpack pinning dependency versions and explicit capability grants. |

## Authoring a Kit and a Pack {#manifests}

Dependencies use standard SemVer ranges (`^0.1.0`, `>=0.1.0, <0.3.0`, or bare strings for `*`) resolved by `marrow/semver`. You can also declare virtual `provides` tokens, `optional_deps`, and `breaks` constraints.

:::tabs
```blood label="Kit manifest"
Kit {
    id: "ember-kit"
    name: "Ember UI Kit"
    version: "0.2.0"
    license: "MIT"
    authors: ["Your Name"]
    provides: ["ui.forge-theme.v1"]
    exports: ["ember_kit.panel", "ember_kit.gauge"]
    deps: []
}
```

```blood label="Pack manifest"
Pack {
    id: "ember-pack"
    name: "Ember Pack"
    version: "1.0.0"
    license: "MIT"
    mc: ["26.4.1"]
    deps: [
        Dep { id: "ember", req: "^0.2.0" },
        Dep { id: "ember-kit", req: ">=0.2.0, <0.4.0" },
    ]
    optional_deps: ["coords"]
    breaks: [Dep { id: "legacy-ember", req: "<1.0.0" }]
    // Read but not used: only --allow-host-caps approves host caps.
    allow_caps: []
}
```
:::

## Non-transitive capability firewall {#firewall}

Capabilities never leak across dependencies. If a library asks for `.Fs`, `.NetRaw`, or `.Process`, a downstream mod cannot silently inherit or approve it. No manifest can approve one either, not even the `allow_caps` of the root `Pack`: the person who fuses the pack passes `--allow-host-caps` to `marrow fuse`. Nested `Pack` entries are rejected.

## Source-only .marrow archives {#archives}

- Every archive begins with the `MRWPKG01` magic header and is bounded to 4,096 entries, 64 MiB uncompressed, and a 25:1 expansion ratio for files over 4 KiB (rejecting zip bombs and path traversal).
- `manifest.validate_marrow_archive` rejects forbidden precompiled binary extensions (`.dll`, `.so`, `.dylib`, `.exe`, `.class`, `.jar`, `.wasm`). Run `marrow pack [mod-dir]` to build a source-only `.marrow` layer (plus an assets `.zip` layer when `assets/` or `data/` is present), or build directly from source folders with `marrow fuse --compile`.
- Only Blood source and static assets are distributed. `marrow fuse --compile` accepts a single mod directory or a parent `mods/` directory (run `marrow sdk install` once, or pass `--sdk <dir>` / set `MARROW_SDK` out-of-tree), defaults to `--release`, auto-harvests `MCNT`, supports `--assets-from` and `--merge-clot`, compiles external Blood mods into embedded `BWIN`/`BMAC`/`BLNX` (`BMOD` alias) alongside `MMET` v1 metadata and `ASSET_VFS`, and writes `pack.clot` locally.

## Fuse, inspect the tree, and lock {#inspect-tree}

Use `marrow tree` to review the resolved dependency graph, `marrow fuse --compile` to build a single mod or a parent `mods/` directory into a BLAKE3-verified `pack.clot`, and `marrow inspect --json` to verify the digest and list `MMET` metadata, sections, and `bin_tables`.

```sh title=Terminal
marrow tree ./mods
marrow fuse --compile ./mods -o pack.clot --mc 26.4.1 --assets-from ./jars --merge-clot ./extra.clot
marrow inspect pack.clot --json
```

`marrow fuse` writes `marrow.lock` v2 (`format_version: 2`, with per-mod 64-character lowercase `blake3_hex`, `caps_mask`, and `hooks_mask`) and `generated_dispatch.blood` beside `pack.clot`. Override either path with `--lock <marrow.lock>` or `--dispatch <generated_dispatch.blood>`. To generate synthetic heterogeneous packs, audit legacy mod directories, or refresh baseline receipts, use `marrow gen-200-mods`, `marrow audit-mods`, and `marrow extract-baselines` (part of the **49 CLI commands**). See [Your first mod](first-mod.md) for a full walkthrough.
