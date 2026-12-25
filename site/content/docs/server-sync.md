---
title: Server pack sync
description: Join modded Marrow servers without installing packs by hand, using registry-attested and data-only .clot sync, consent prompts, and live config overlays.
---

When a Marrow client connects to a Marrow `26.4.1` server, `marrow:pack_sync` (`MPS1`) negotiates and swaps the required `.clot` pack during Minecraft's `CONFIGURATION` phase. Players do not need to download a modpack beforehand or restart the JVM. Disconnecting restores the client's original baseline pack.

## Trust model {#trust-model}

Marrow keeps remote pack sync strict and layered. A server can never send a download URL for native code or push an unverified binary.

| Path | Source | Native code | Status |
|---|---|---|---|
| **Path A (registry-attested)** | Allowlisted HTTPS registry (or explicit local `-Dmarrow.registry`) | Yes (`.bmod` in `BWIN`/`BMAC`/`BLNX`) | Default |
| **Path A.5 (data-only)** | Streamed from the server in `512 KiB` chunks | None (rejected if present) | Supported |
| **Path B (remote source)** | Server-supplied `.marrow` (+ optional `assets.zip`) in `512 KiB` chunks | Yes (compiled locally) | Off by default (opt-in) |

- **Path A checks:** `marrow sync --strict-remote` rejects any URL inside the server offer, refuses `--allow-pc-access`, blocks `needs_pc_access`, and denies `Host`, `Fs`, `NetRaw`, `Process`, and unknown capability bits. It always re-verifies the outer BLAKE3-256 digest (even on cache hits), checks the `.clot` header and `MMET` (`mc_code`, `bmod_abi`, and compatible `sdk_schema_hash`), and requires zero `SECT_CLASS_PATCHES`.
- **Path A.5 checks:** Data-only `.clot` entries are capped at `32 MiB` per entry and `64 MiB` total per offer (shared with Path B). They must match their BLAKE3-256 digest, contain zero `BMOD`/`BWIN`/`BMAC`/`BLNX` payloads and zero `SECT_CLASS_PATCHES`, and pass `MMET`, content-table, and asset-header checks.
- **Path B (opt-in remote source, `-Dmarrow.allow-source-mods=true`):** Disabled by default. A client only advertises `HELLO_FLAG_ALLOW_SOURCE_MODS` and accepts `"kind": "source"` entries when `-Dmarrow.allow-source-mods=true` is set at JVM startup **and** a local `blood` toolchain is found (via `MARROW_BLOOD`, `BLOOD_BIN`, absolute `PATH` entries, or standard user install directories; never inside `gameDir`). Each `.marrow` and optional `assets.zip` is capped at `32 MiB` compressed (`64 MiB` combined with `data_only` per offer) and `64 MiB` uncompressed, and its outer BLAKE3-256 digest is verified before any ZIP parsing, extraction, or compilation.
- **Path B archive and sandbox checks:** `marrow sync --compile-source` enforces strict archive allowlists (rejecting symlinks, `..`/traversal, absolute paths, ZIP bombs, overlapping or duplicate entries, Unix executable or setuid/setgid/sticky bits, and unexpected files such as `.c`, `.sh`, or binaries), runs `marrow check --sandbox` checks, rejects `needs_pc_access`, `Host`, `Fs`, `NetRaw`, `Process`, `Mic`, `Files`, unknown capabilities, non-empty `package.blood` `caps`/`test_caps`, and forbidden keys such as `src:`, and always rewrites `package.blood` from a clean synthesized allowlist. It compiles in an isolated temp directory with a unique `--db`, `MARROW_TOKEN` / `MARROW_*_TOKEN` stripped, `BLOOD_OFFLINE=1`, `BLOOD_TOOLCHAIN_AUTO=0`, `BLOOD_TOOLCHAIN=local`, `ALSOFT_DRIVERS=null`, a `60 s` build timeout, and a `10 s` `content_exporter` timeout, then requires zero `SECT_CLASS_PATCHES`, zero `SECT_SHADER_CACHE`, and exact `SDK_SCHEMA_HASH`. Compiled `.clot`s are cached under `<MARROW_HOME>/store/v1/source/<aa>/<key>.clot` (keyed by `blake3` of source digest, optional assets digest, `blood --version`, `SDK_SCHEMA_HASH`, and host target) and re-verified on every cache hit.
- **Path B config isolation:** Server-sent source mods are strictly excluded from `local_mod_ids` (both in the host swap planner and in the native runtime via `is_source: true`), even if a compiled `.clot` matches a local baseline `.clot` byte-for-byte. They can never read or write local `config/<mod_id>.bcfg`, and offers with source entries never take the same-pack skip.
- **Registry snapshot signatures (Ed25519):** `marrow sync --strict-remote` supports offline RFC 8032 Ed25519 verification of `/registry/v1/snapshot.json` and its detached `snapshot.sig` envelope (`schema: 1`, `algorithm: "ed25519"`, `key_id`, 128-hex `signature`). The signature is checked over the exact raw bytes of `snapshot.json` before parsing, rejecting non-canonical scalars (`S >= L`), non-canonical point encodings, and small-order or mixed-order points. The signed snapshot binds `index.json` and every `mods/<id>.json` (plus `runtime.json`, `packs/<id>.json`, and `shaders/<id>.json`) by exact byte size and BLAKE3-256 digest, with a monotonic `serial`, UTC RFC 3339 `timestamp` (up to 5 minutes forward skew), `expires_at` (at most 90 days), `key_id`, and `revoked_key_ids`.
- **Rollback, freeze, and key rotation:** After verifying a snapshot, the CLI atomically saves the per-origin high-water `serial`, `timestamp`, snapshot BLAKE3-256 digest, and observed `revoked_key_ids` under `<home>/registry/trust/<origin-blake3>.json`. Older serials, different snapshots reusing the same serial, backwards timestamps, expired snapshots, and revoked `key_id` values fail closed.
- **Current rollout status:** The embedded `REGISTRY_ROOT_KEYS` table is intentionally empty until the production signing key is provisioned in `MarrowMC/registry`, `snapshot.json` and `snapshot.sig` are served on `marrowmc.com/registry/v1/`, and the real public root key is pinned. Until then, remote `marrow sync --strict-remote` warns on stderr and relies on HTTPS plus BLAKE3-256 unless you pass `--registry-pubkey <[key_id:]64-hex>`, set `MARROW_REGISTRY_PUBKEY`, or pass `--require-signature` (which fails closed when no key is configured or any signature check fails). Explicit local-directory `--registry <dir>` stays unsigned for local development unless `--require-signature` or an explicit public key is supplied. Note that Blood `0.0.22`'s `std.crypto` Ed25519 implementation is unaudited; Marrow guards it with strict canonical checks and RFC 8032 plus edge-case vectors.
- **Honest limit on untrusted code:** Local compilation of remote `.marrow` source on pre-alpha Blood `0.0.22` is **not** a hard security sandbox or zero-RCE boundary, and loaded native libraries run on your PC without preemption for infinite loops or bounded memory growth. Only pass `-Dmarrow.allow-source-mods=true` for private SMPs or dev servers you explicitly trust. Default-on remote source transport waits for a sandboxed `wasm32` runtime.

## Consent screen and trusted servers {#consent}

Before downloading or swapping a pack, the client opens `MarrowPackConsentScreen` (a native Minecraft `Screen` shown before entering the world). It lists every offered mod, its size, and any sensitive capabilities.

- **Join:** Fetches, verifies, and swaps the pack for this connection.
- **Always Trust:** Saves the server decision in `TrustedServersStore` at `<gameDir>/.marrow/trusted-servers.json`. Permanently hidden and disabled whenever the offer includes sensitive capabilities (`InputWrite`, `MenuWrite`, `Mic`, `Files`, or `Host`), unknown capabilities, data-only `.clot`s, or remote `source` mods.
- **Remote source warning:** When an offer includes a `source` entry, `MarrowPackConsentScreen` displays a prominent warning that compiling and loading server-sent source runs native code on your PC and is not a hard sandbox. You must tick the explicit per-join consent checkbox (off by default) before **Compile & Join** unlocks, plus the separate sensitive-permissions checkbox if the entry declares `InputWrite` or `MenuWrite`.
- **Cancel:** Declines the offer, disconnects cleanly, and leaves your baseline pack intact.
- **Keep local client-only mods:** Checked by default. Keeps eligible `.Client`-only baseline mods (such as shaders, HUDs, or recipe viewers) mounted alongside the server pack.

For automated headless runs only, `-Dmarrow.packsync.auto` skips the click (strictly ignored unless `-Dmarrow.headless=true` is also set): `accept` accepts only offers **without** sensitive capabilities, `accept-sensitive` also accepts offers that include sensitive capabilities, and `decline` rejects the offer and disconnects. Offers containing remote `source` mods are **never** auto-accepted under `accept`, `accept-sensitive`, or any other auto-accept value; the client refuses them cleanly and requires explicit interactive consent on `MarrowPackConsentScreen`.

> [!NOTE] Loaded library budget
> Blood native libraries stay mapped in memory until the JVM exits. Marrow tracks the cumulative count and checks a per-OS hard limit before tearing down the current pack (macOS: warn `192` / cap `320`; Linux: warn `384` / cap `640`; Windows: warn `1024` / cap `2048`). Rejoining a server with the same active pack skips the swap.

## CLI verification and sync {#cli}

The host calls `marrow sync` to plan, fetch, and verify remote packs. It resolves the trusted `marrow` binary from `-Dmarrow.cli=<path>` (must be an absolute, valid path; fails closed if set and unusable), then `<dllDir>/marrow(.exe)`, then `<dllDir>/../bin/marrow(.exe)`, never searching `gameDir` or `PATH`. On the server, the offer is built from `<serverDir>/marrow.lock.json` and mounted `.clot`s, or from an explicit `-Dmarrow.server.manifest=<path>` override (URLs are never emitted). You can also run both `marrow sync` modes directly from a terminal or CI.

```sh title=Terminal
# Plan or apply a server manifest under strict remote policy
marrow sync --server-manifest offer.json --plan --strict-remote --json
marrow sync --server-manifest offer.json --apply --strict-remote --registry ./local-registry --json

# Verify (and optionally store) a data-only .clot
marrow sync --verify-data-clot smp-decor.clot --blake3 <64-hex> --store --json

# Opt in to planning or compiling a remote .marrow source archive (trusted servers only)
marrow sync --server-manifest offer.json --plan --strict-remote --allow-source-mods --json
marrow sync --compile-source my-mod-0.1.0.marrow --blake3 <64-hex> --allow-source-mods \
  --id my-mod --version 0.1.0 --assets my-mod-assets.zip --assets-blake3 <64-hex> --store --json
```

To offer an unlisted single-mod `.clot` as Path B source on a server, place `<id>-<version>.marrow` (and optional `<id>-<version>-assets.zip`, `<id>-assets.zip`, or `<id>-assets-<8hex>.zip` from `marrow pack`) in `<serverDir>/marrow-sources/`, or declare a `"kind": "source"` entry (`id`, `version`, `blake3`, `size`, optional `assets_blake3`/`assets_size`, optional `caps`) in `-Dmarrow.server.manifest=<path>`. Companion `assets.zip` payloads transfer over `DATA_REQ`/`DATA_CHUNK` at `entry_idx = manifest_index + 256`.

`--server-manifest` also accepts `--allow-source-mods`, `--require-signature`, repeatable `--registry-pubkey <[key_id:]64-hex>` (or comma-separated `MARROW_REGISTRY_PUBKEY`; omitting `key_id:` derives the first 16 lowercase hex chars of `BLAKE3-256(pubkey)`), `--home <dir>`, `--instance <dir>`, repeatable `--local-clot <path>`, and `--offline`. Key precedence is `--registry-pubkey`, then `MARROW_REGISTRY_PUBKEY`, then embedded `REGISTRY_ROOT_KEYS`. The JSON `result` line includes `registry_signature` (`verified`, `unverified_no_root_key`, `unverified_local`, or `not_applicable`), plus `registry_snapshot_serial` and `registry_key_id` when verified. `--compile-source` requires `--allow-source-mods` and `--blake3`, and also accepts `--declared-caps <0xHEX>`, `--allow-input-write`, `--sdk <dir>`, `--store`, `--home <dir>`, and `--json`. Neither mode can be combined with `--allow-pc-access` or with the other `marrow sync` modes, and `--compile-source` does not accept `--allow-files` (`.Files` stays denied for remote source mods).

## Live server config overlay {#config-sync}

After the client reports `READY`, the server sends a config-overlay `SNAPSHOT` (up to `1 MiB`) on `marrow:cfg_sync` (`MCS1`). The client applies those values in memory only. Your local `config/<mod>.bcfg` files are never modified, and remote writes stay isolated to a per-server scope.

By default, the server shares non-secret keys from `config/<mod_id>.bcfg` for mounted server mods. Add an optional `<serverDir>/config/marrow-server-sync.bcfg` to enforce an explicit allowlist:

```text title=config/marrow-server-sync.bcfg
enabled = true
allow = "enderio.machine_speed, laserio.*"

[mekanism]
energy_scale = true
debug_trace = deny
```

- **Strict key firewall:** Both server and client reject reserved or client-owned namespaces (`marrow`, `ui`, `shader`, `hud`, `agent`, `bloodstream`, `vessel`, `dev`, `fuzz`, `runtime`, `host`, `game_dir`, `world_dir`, `clot_path` and `clot_path*`), host-only keys, and shared/ephemeral UI keys, and require `<server_mod_id>.<subkey>` to name a mounted server mod (`marrow-server-sync` is excluded when building `server_mod_ids`, and the server also blocks Windows reserved names). Secret-like subkey filtering (`isSecretSubkey`, matching tokens such as `token`, `password`, `secret`, `apikey`, `privatekey`, `webhook`, `rcon`, and `seed`) runs **server-side only** on default and wildcard (`<mod>.*`) rules; an explicit exact allowlist entry permits that key, and the client does not run a secret-name filter.
- **Live reload:** Run `/marrow config reload` as a server operator to re-read `config/<mod_id>.bcfg` and broadcast incremental `DELTA` frames (up to `256 KiB` each) to connected players without disconnecting them. The final frame triggers `HOOK_CONFIG_RELOAD`.

For custom mod packets and anti-dupe container sync, see [Multiplayer sync](first-multiplayer-sync.md).
