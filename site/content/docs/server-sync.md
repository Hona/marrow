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
| **Path B (remote source)** | Server-supplied `.marrow` source compiled locally | Would compile locally | Not enabled |

- **Path A checks:** `marrow sync --strict-remote` rejects any URL inside the server offer, refuses `--allow-pc-access`, blocks `needs_pc_access`, and denies `Host`, `Fs`, `NetRaw`, `Process`, and unknown capability bits. It always re-verifies the outer BLAKE3-256 digest (even on cache hits), checks the `.clot` header and `MMET` (`mc_code`, `bmod_abi`, and compatible `sdk_schema_hash`), and requires zero `SECT_CLASS_PATCHES`.
- **Path A.5 checks:** Data-only `.clot` entries are capped at `32 MiB` per entry and `64 MiB` total per offer. They must match their BLAKE3-256 digest, contain zero `BMOD`/`BWIN`/`BMAC`/`BLNX` payloads and zero `SECT_CLASS_PATCHES`, and pass `MMET`, content-table, and asset-header checks.
- **Registry snapshot signatures (Ed25519):** `marrow sync --strict-remote` supports offline RFC 8032 Ed25519 verification of `/registry/v1/snapshot.json` and its detached `snapshot.sig` envelope (`schema: 1`, `algorithm: "ed25519"`, `key_id`, 128-hex `signature`). The signature is checked over the exact raw bytes of `snapshot.json` before parsing, rejecting non-canonical scalars (`S >= L`), non-canonical point encodings, and small-order or mixed-order points. The signed snapshot binds `index.json` and every `mods/<id>.json` (plus `runtime.json`, `packs/<id>.json`, and `shaders/<id>.json`) by exact byte size and BLAKE3-256 digest, with a monotonic `serial`, UTC RFC 3339 `timestamp` (up to 5 minutes forward skew), `expires_at` (at most 90 days), `key_id`, and `revoked_key_ids`.
- **Rollback, freeze, and key rotation:** After verifying a snapshot, the CLI atomically saves the per-origin high-water `serial`, `timestamp`, snapshot BLAKE3-256 digest, and observed `revoked_key_ids` under `<home>/registry/trust/<origin-blake3>.json`. Older serials, different snapshots reusing the same serial, backwards timestamps, expired snapshots, and revoked `key_id` values fail closed.
- **Current rollout status:** The embedded `REGISTRY_ROOT_KEYS` table is intentionally empty until the production signing key is provisioned in `MarrowMC/registry`, `snapshot.json` and `snapshot.sig` are served on `marrowmc.com/registry/v1/`, and the real public root key is pinned. Until then, remote `marrow sync --strict-remote` warns on stderr and relies on HTTPS plus BLAKE3-256 unless you pass `--registry-pubkey <[key_id:]64-hex>`, set `MARROW_REGISTRY_PUBKEY`, or pass `--require-signature` (which fails closed when no key is configured or any signature check fails). Explicit local-directory `--registry <dir>` stays unsigned for local development unless `--require-signature` or an explicit public key is supplied. Note that Blood `0.0.22`'s `std.crypto` Ed25519 implementation is unaudited; Marrow guards it with strict canonical checks and RFC 8032 plus edge-case vectors.
- **Honest limit on untrusted code:** Compiling untrusted `.marrow` source locally is not zero-RCE on pre-alpha Blood `0.0.22`, and native libraries cannot preempt infinite loops or bound memory growth. Remote source transport stays off until a sandboxed `wasm32` runtime is in place.

## Consent screen and trusted servers {#consent}

Before downloading or swapping a pack, the client opens `MarrowPackConsentScreen` (a native Minecraft `Screen` shown before entering the world). It lists every offered mod, its size, and any sensitive capabilities.

- **Join:** Fetches, verifies, and swaps the pack for this connection.
- **Always Trust:** Saves the server decision in `TrustedServersStore` at `<gameDir>/.marrow/trusted-servers.json`. Hidden whenever the offer includes sensitive capabilities (`InputWrite`, `MenuWrite`, `Mic`, `Files`, or `Host`), unknown capabilities, or non-registry entries such as data-only `.clot`s.
- **Cancel:** Declines the offer, disconnects cleanly, and leaves your baseline pack intact.
- **Keep local client-only mods:** Checked by default. Keeps eligible `.Client`-only baseline mods (such as shaders, HUDs, or recipe viewers) mounted alongside the server pack.

For automated headless runs only, `-Dmarrow.packsync.auto` skips the click (strictly ignored unless `-Dmarrow.headless=true` is also set): `accept` accepts only offers **without** sensitive capabilities, `accept-sensitive` also accepts offers that include sensitive capabilities, and `decline` rejects the offer and disconnects.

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
```

`--server-manifest` also accepts `--require-signature`, repeatable `--registry-pubkey <[key_id:]64-hex>` (or comma-separated `MARROW_REGISTRY_PUBKEY`; omitting `key_id:` derives the first 16 lowercase hex chars of `BLAKE3-256(pubkey)`), `--home <dir>`, `--instance <dir>`, repeatable `--local-clot <path>`, and `--offline`. Key precedence is `--registry-pubkey`, then `MARROW_REGISTRY_PUBKEY`, then embedded `REGISTRY_ROOT_KEYS`. The JSON `result` line includes `registry_signature` (`verified`, `unverified_no_root_key`, `unverified_local`, or `not_applicable`), plus `registry_snapshot_serial` and `registry_key_id` when verified. `--server-manifest` cannot be combined with `--allow-pc-access` or `--verify-data-clot`.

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
