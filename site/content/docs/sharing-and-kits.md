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
- `manifest.validate_marrow_archive` rejects forbidden precompiled binary extensions (`.dll`, `.so`, `.dylib`, `.exe`, `.class`, `.jar`, `.wasm`). Run `marrow pack [mod-dir]` to build a source-only `.marrow` layer (plus an assets `.zip` layer when `assets/`, `data/`, or `resourcepacks/` is present), or build directly from source folders with `marrow fuse --compile`. `marrow pack` includes root `LICENSE*`, `NOTICE*`, `COPYING*`, `THIRD_PARTY*`, and `ATTRIBUTION*` files in the `.marrow` archive (`NOTICE` and `COPYING` are included since `v0.3.7`, `#560`).
- Companion `assets` `.zip` layers allow up to 32,768 entries, 128 MiB packed, 256 MiB total unpacked, and 64 MiB unpacked per file, keeping the 25:1 whole-archive and per-entry expansion ratio cap (up to 50:1 for entries between 4 KiB and 256 KiB). They permit `.png`, `.mcmeta`, `.json`, `.ogg`, `.md`, `.txt`, `.lang`, `.fsh`, `.vsh`, `.glsl`, and license/notice files, plus `.obj`/`.mtl` under `assets/<ns>/models/`, plain data files (`.bin`, `.dat`, `.csv`, `.tsv`) under `assets/<ns>/data/`, `.bin` worldgen grids (raw or RFC 1950 zlib-compressed) under `data/<ns>/marrow_worldgen/`, `.nbt` under `data/<ns>/structure/`, and `.mcfunction` under `data/<ns>/function/` (lowercase `[a-z0-9_.-]+` namespaces for `assets/<ns>/data/`, `data/<ns>/marrow_worldgen/`, and `data/<ns>/function/`). Executables, native libraries, scripts, archives, symlinks, and traversal paths are rejected. `marrow pack` validates both layers before writing any output and names the exact offending file and rule; `marrow check` prints each mod's unpacked asset usage, and `marrow check` and `marrow fuse` warn starting at 80% of the unpacked size or entry-count limit as well as on files or sizes that `marrow pack` will refuse. By default, `marrow pack` also shrinks the `assets` layer in memory without changing source files on disk or touching the `.marrow` code layer: it strips insignificant whitespace from valid `.json` and `.mcmeta` files (keeping exact strings, escapes, numbers, key order, and UTF-8) and deterministically re-encodes `.png` files without loss (picking the smallest bit-exact color type, bit depth, and row filter at DEFLATE level 9, stripping safe metadata such as `tEXt`, `iTXt`, `zTXt`, `tIME`, `pHYs`, and `eXIf`, preserving color-space chunks and `alpha == 0` RGB bytes, and keeping the original on APNG, 16-bit, unknown-chunk, corrupt, or non-smaller files). PNG results are cached by input BLAKE3 under `$MARROW_HOME/cache/pack-shrink/v1/` (bounded per shard, written atomically, and skipped if unwritable). Pass `--no-shrink` to pack asset bytes verbatim. Because `.clot` stores `SECT_DATA_ARENA` uncompressed, registry-built `clot-*` layers (and `marrow add` / Path A server sync) remain capped at 128 MiB per `.clot`, and the host `VirtualPackV2` caps `SECT_DATA_ARENA` (assets plus path strings and metadata) at 256 MiB.
- Optional off-by-default server data packs declared in `marrow.blood` with `data_packs: ["hard"]` live under `resourcepacks/<name>/{pack.mcmeta, pack.png, data/<ns>/...}` (including `.nbt` under `data/<ns>/structure/` and UTF-8 `.mcfunction` under `data/<ns>/function/`), pack into the companion `assets` `.zip` layer, and fuse into `marrow_datapacks/<mod>/<name>/` separately from always-on `data/` and client-only `resourcepacks/<pack_id>/assets/` packs. See [Ship an optional data pack](first-recipe-loot.md#optional-data-packs).
- Only Blood source and static assets are distributed. `marrow fuse --compile` accepts a single mod directory or a parent `mods/` directory (run `marrow sdk install` once, or pass `--sdk <dir>` / set `MARROW_SDK` out-of-tree), defaults to `--release`, auto-harvests `MCNT`, supports `--assets-from` and `--merge-clot`, compiles external Blood mods into embedded `BWIN`/`BMAC`/`BLNX` (`BMOD` alias) alongside `MMET` v1 metadata and `ASSET_VFS`, and writes `pack.clot` locally.

### Data-only content.mcnt for community registry builds {#data-only-content}

Registry CI builds non-official (`official: false`) mods with `marrow fuse --compile --no-export-content` and never executes third-party mod code. To ship blocks, items, fluids, entities, sounds, creative tabs, damage types, criterion triggers, game rules, state properties, and other `MCNT` tables under `--no-export-content`, ship a pre-exported canonical `content.mcnt` (up to 16 MiB) in your `.marrow` code archive (at the root for single mods, or `mods/<dir>/content.mcnt` for multi-mod `Pack` archives):

```sh title=Terminal
marrow export-content .
marrow export-content . --check
marrow pack . -o dist
marrow inspect dist/ember-0.1.0.marrow --json
```

- **Export and freshness:** `marrow pack` runs your mod's content exporter automatically, validates and canonicalizes the resulting `MCNT` v1 bytes, and embeds `content.mcnt` uncompressed inside the `.marrow` archive without modifying your working tree (warning if an on-disk `content.mcnt` is stale). Pass `--no-export-content` to `marrow pack` to skip running mod code and pack an existing validated `content.mcnt` instead. Use `marrow export-content` to write `content.mcnt` on disk and `marrow export-content --check` in your own CI (or an isolated review environment) to verify it matches source byte-for-byte.
- **Default `marrow fuse --compile` vs. `--no-export-content`:** Default `marrow fuse --compile` regenerates `MCNT` directly from `register_content` (or `build_*_clot`), never double-counts `content.mcnt`, and warns if an on-disk `content.mcnt` is out of date. With `--no-export-content`, `marrow fuse` never runs mod code, strictly validates and merges `content.mcnt`, and prints a warning if a mod defines a content exporter with no `content.mcnt`.
- **Fail-closed validation:** Ingest rejects symlinks, wrong-case or misplaced `.mcnt` files, files over 16 MiB, bad magic/version/flags, BLAKE3-256 mismatches, trailing bytes or unparsed gaps, unknown `MEXT` FourCC chunks, non-canonical encodings, invalid UTF-8 or control characters, path traversal in resource IDs, forged `id_hash` values, non-finite or out-of-range floats, unbounded blockstate products or `MSH2` shapes, duplicate or conflicting IDs across merged packs, and hash-keyed extensions targeting another mod's content.
- **Namespaces:** Every defined ID must belong to your mod's `id` or an entry in `marrow.blood` `namespaces: [...]` (for example, if `id` differs from your resource namespace). Reserved namespaces `minecraft`, `marrow`, and `c` are rejected, except empty `TBL_CREATIVE_TAB` stubs targeting the 10 standard vanilla item tabs (and `MITD` tab placements) and `MEXT`/`MVBL` vanilla block light overrides (which intentionally target strict lowercase `minecraft:<path>` with light `0..=15` and merge with higher light winning). Identical `TBL_KEYBIND` rows deduplicate cleanly with `marrow.blood` `keybinds`; differing definitions fail closed.
- **Scope (`MCNT` only):** `register_content` emits only `MCNT` (slot 10, `SECT_CONTENT_DEFS`), including all 16 core tables, all 15 direct trailing extensions, and all 18 `MEXT` sub-tables. Custom `build_*_clot` builders can emit extra sections (`MRC2`, `MTAG`, `MMDL`, `MLOC2`, `ASSET_VFS`, `BIN_TABLES`); `content.mcnt` stores only `MCNT` and warns on extra sections. Ship recipes, tags, models, textures, and lang files under `assets/` and `data/` so `marrow fuse` compiles them statically.
- **Reviewing without execution:** Run `marrow inspect content.mcnt --json`, `marrow inspect mod.marrow --json`, or `marrow inspect pack.clot --content --json` to list namespaces, table counts, extension counts, and every defined ID statically.

## Licenses and publishing {#licenses}

Two separate license rules apply depending on where the code lives. This section states repository and registry policy, not legal advice.

### Publishing your own mod to MarrowMC/registry {#registry-licenses}

If you publish your own mod, or a permitted community port in your own repo, [MarrowMC/registry](https://github.com/MarrowMC/registry#allowed-licenses) accepts all 17 exact identifiers in `ALLOWED_LICENSES` (`scripts/validate.ts`):

| Group | Accepted `license` values |
|---|---|
| Permissive | `MIT`, `Apache-2.0`, `BSD-2-Clause`, `BSD-3-Clause`, `CC0-1.0`, `Unlicense`, `ISC`, `Zlib` |
| Copyleft | `MPL-2.0`, `LGPL-3.0-only`, `LGPL-3.0-or-later`, `GPL-3.0-only`, `GPL-3.0-or-later` |
| Non-commercial (community-only) | `CC-BY-NC-SA-4.0` |
| Combined | `MIT / CC0-1.0`, `MIT OR Apache-2.0`, `MIT AND CC0-1.0` |

- **Use the exact SPDX ID:** Bare or legacy strings fail registry validation. Write `LGPL-3.0-only` or `LGPL-3.0-or-later` (not `LGPL-3.0`), `GPL-3.0-only` or `GPL-3.0-or-later` (not `GPL-3.0`), `CC-BY-NC-SA-4.0` (not `CC BY-NC-SA 4.0`), `CC0-1.0` (not `CC0`), and `BSD-2-Clause` or `BSD-3-Clause` (not `BSD`).
- **Include license files:** Put `LICENSE` at your mod root, plus `NOTICE` or `COPYING` if applicable. `marrow pack` ships root `LICENSE*`, `NOTICE*`, `COPYING*`, `THIRD_PARTY*`, and `ATTRIBUTION*` files in the `.marrow` archive (since `v0.3.7`, `#560`).
- **Publish copyleft mods from your own repo:** Host `MPL-2.0`, `LGPL-3.0-*`, and `GPL-3.0-*` mods in your own repository on GitHub, Codeberg, or GitLab, then submit the entry at [marrowmc.com/submit](https://marrowmc.com/submit/).
- **Non-commercial (community-only):** `CC-BY-NC-SA-4.0` (`COMMUNITY_ONLY_LICENSES` in `scripts/validate.ts`) is strictly for non-official (`official: false`) entries hosted in the author's own repository outside `github.com/MarrowMC/*`. Registry validation rejects `official: true` entries, `github.com/MarrowMC/*` repos, and `official: true` packs that include a `CC-BY-NC-SA-4.0` mod. Preserve the upstream `LICENSE`, credit the original author, indicate changes (clearly label ports as unofficial), and keep the port under `CC-BY-NC-SA-4.0` (ShareAlike). It is non-commercial and cannot be used for commercial or monetized distribution; registry CI `.clot` builds are free, non-commercial, and dynamically loaded separately from `MarrowMC/marrow`. (This is registry policy, not legal advice.)
- **Source-only archives, standalone builds:** Authors submit source-only `.marrow` archives. Registry CI compiles each mod into its own standalone `.clot` layer; mods are not statically linked into Marrow itself.

### Importing upstream code or assets into MarrowMC {#upstream-import-licenses}

Importing upstream code or assets into `MarrowMC/marrow` or into a `MarrowMC`-maintained unofficial port is strictly permissive-only:

- **Allowed upstream licenses:** `MIT`, `BSD-2-Clause`, `BSD-3-Clause`, `Apache-2.0`, `CC0-1.0`, and `Unlicense`.
- **Check nested assets:** Inspect the upstream repo for nested non-permissive files (such as separate asset licenses, sounds, or fonts) before importing.
- **Keep attribution:** Preserve upstream `LICENSE` files and copyright notices, credit the original authors, and label ports clearly as unofficial Marrow ports.
- **`marrow import-assets` (`import.bcfg`):** The asset importer enforces permissive SPDX IDs (`MIT`, `BSD-2-Clause`, `BSD-3-Clause`, `Apache-2.0`, `CC0-1.0`, `Unlicense`, `ISC`, and `Zlib`). If you maintain a copyleft or `CC-BY-NC-SA-4.0` mod in your own repo, place your `assets/` and `data/` directly in your mod folder instead of using `import.bcfg`, and pack with `marrow pack`.

## Fuse, inspect the tree, and lock {#inspect-tree}

Use `marrow tree` to review the resolved dependency graph, `marrow fuse --compile` to build a single mod or a parent `mods/` directory into a BLAKE3-verified `pack.clot`, and `marrow inspect --json` to verify the digest and list `MMET` metadata, sections, and `bin_tables`.

```sh title=Terminal
marrow tree ./mods
marrow fuse --compile ./mods -o pack.clot --mc 26.4.1 --assets-from ./jars --merge-clot ./extra.clot
marrow inspect pack.clot --json
```

`marrow fuse` writes `marrow.lock` v2 (`format_version: 2`, with per-mod 64-character lowercase `blake3_hex`, `caps_mask`, and `hooks_mask`) and `generated_dispatch.blood` beside `pack.clot`. Override either path with `--lock <marrow.lock>` or `--dispatch <generated_dispatch.blood>`. To emit a standalone `.clot` for a mod whose required runtime `deps` are mounted as separate `.clot` layers (with no compile-time `package.blood` import), pass `--allow-external-deps`; it stays off by default, preserves `deps` verbatim in `MCAT` and `marrow.lock`, and still rejects missing `marrow/*` SDK dependencies, self-dependencies, cycles, invalid SemVer requirements, and version conflicts with present packages. To generate synthetic heterogeneous packs, audit legacy mod directories, or refresh baseline receipts, use `marrow gen-200-mods`, `marrow audit-mods`, and `marrow extract-baselines` (part of the **50 CLI commands**). See [Your first mod](first-mod.md) for a full walkthrough.
