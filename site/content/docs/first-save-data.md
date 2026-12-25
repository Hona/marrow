---
title: Saved world data
description: Persist per-world and per-player binary data with marrow/save: MTLV v1 tagged envelopes, BLAKE3 BlobFrame snapshots, torn-write WalLog replay, SchemaPlan migrations, and zero NBT chunk limits.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Save per-world kiln counters and per-player spark totals with `marrow/save`. Every snapshot carries a 72-byte `BlobFrame` header (CRC-32 + BLAKE3-256), incremental edits go through a crash-safe `WalLog`, and `SchemaPlan` upgrades older versions cleanly with zero NBT chunk limits. Send `save_world` and `reload_world` via `marrow drive act` to confirm every bit survives.

## 1. Where every file lives {#files}

`marrow/save` works on pure byte buffers, so your mod needs **no** `.Fs` host capability.

:::files
- `ember/`
  - `marrow.blood` Keep `caps` minimal (`[.Machine]`); no `.Fs` needed
  - `package.blood` Add `save` and `wire` deps (`caps: []`)
  - `storage.blood` `BlobFrame`, `WalLog`, and `SchemaMigrator` v1 to v2 upgrade
  - `storage_tests.blood` Bit-for-bit round-trip, flipped-byte error, torn WAL, migration
:::

## 2. Encode snapshots, WAL entries, and migrations {#code}

`save.encode_blob` writes a 72-byte header with a CRC-32 header checksum and a 32-byte BLAKE3 digest. When `compress` is `true`, it stores raw DEFLATE only when strictly smaller. For forward- and backward-compatible structured fields without brittle positional offsets, wrap records inside an `MTLV` v1 envelope (`packages/core/save/tlv.blood`: `8 B` header `"MTLV"` + `version: 1` + caller `schema_ver`, tagged `(tag: u16, wire_type: u8, payload)` fields up to `TLV_MAX_DEPTH = 32`, optional `End` sentinel, and a trailing `4 B` IEEE CRC-32 footer via `save.SaveWriter` / `save.SaveReader`). On reload, `save.wal_replay` reads every valid entry and stops at `valid_bytes` if a power loss truncated the tail. In SDK v3, `marrow.Save` (`save_blob`, `load_blob`, `mark_dirty`, `cfg_get`, `cfg_set`, `cfg_flush`) persists opaque bytes with zero `.Fs` capability.

```blood title=ember/storage.blood
namespace ember

/// Unique 64-bit schema hash for per-world Ember data ("EMBWLD01").
pub const WORLD_SCHEMA_HASH: u64 = 0x454D_4257_4C44_3031u64

/// Current binary layout version for `WorldEmberData`.
pub const WORLD_SCHEMA_VERSION: u32 = 2u32

/// Migration step ID upgrading layout v1 (12 bytes) to v2 (16 bytes).
pub const STEP_V1_TO_V2: u32 = 102u32

/// WAL record kind for an incremental per-world counter delta.
pub const WAL_KIND_WORLD_DELTA: u16 = 1u16

/// WAL record kind for an incremental per-player spark update.
pub const WAL_KIND_PLAYER_SPARK: u16 = 2u16

/// Enable raw DEFLATE compression on snapshots when strictly smaller.
pub const COMPRESS_SNAPSHOTS: bool = false

/// Per-world persisted Ember kiln state (16 bytes in v2).
@derive(Copy, Eq)
pub struct WorldEmberData {
    /// Total items smelted across all kilns in this world.
    pub total_smelted: u64
    /// Current aggregate kiln heat level.
    pub kiln_heat: u32
    /// Highest recorded kiln heat (added in schema v2).
    pub peak_heat: u32
}

/// Per-player persisted Ember spark total (12 bytes).
@derive(Copy, Eq)
pub struct PlayerEmberData {
    /// Server-assigned player identifier.
    pub player_id: u32
    /// Lifetime sparks earned by this player.
    pub sparks_earned: u64
}

/// Encodes `data` inside an authenticated `save.BlobFrame`.
pub fn encode_world_snapshot(data: WorldEmberData) -> Vec<u8> {
    let raw: [u8; 16] = [0u8; 16]
    wire.put_u64_le(mut raw, 0u64, data.total_smelted)
    wire.put_u32_le(mut raw, 8u64, data.kiln_heat)
    wire.put_u32_le(mut raw, 12u64, data.peak_heat)
    save.encode_blob(WORLD_SCHEMA_HASH, WORLD_SCHEMA_VERSION, raw, COMPRESS_SNAPSHOTS)
}

/// Appends a per-player spark record to a crash-safe `save.WalLog`.
pub fn append_player_wal(mut log: save.WalLog, seq: u64, player: PlayerEmberData) {
    let raw: [u8; 12] = [0u8; 12]
    wire.put_u32_le(mut raw, 0u64, player.player_id)
    wire.put_u64_le(mut raw, 4u64, player.sparks_earned)
    log.append(seq, WAL_KIND_PLAYER_SPARK, raw)
}

/// Builds and validates the linear migration chain up to `WORLD_SCHEMA_VERSION`.
pub fn world_migrator() -> save.SchemaMigrator fails { save.SaveError } {
    let m: save.SchemaMigrator = save.SchemaMigrator.new()
    m.add_step(1u32, 2u32, STEP_V1_TO_V2)
    m.validate_chain()?
    m
}

/// Decodes a world snapshot and applies any planned `SchemaPlan` steps.
pub fn decode_world_snapshot(blob_bytes: [u8]) -> WorldEmberData fails { save.SaveError } {
    let dec: save.DecodedBlob = save.decode_blob(blob_bytes, 4096u32)?
    if dec.schema_hash != WORLD_SCHEMA_HASH {
        fail save.SaveError.BadMagic
    }
    let m: save.SchemaMigrator = world_migrator()?
    let plan: save.SchemaPlan = m.plan(dec.schema_version, WORLD_SCHEMA_VERSION)?
    let p: [u8] = dec.payload.view_of()

    if plan.len() == 0u64 {
        if p.len() != 16u64 {
            fail save.SaveError.Truncated
        }
        return WorldEmberData {
            total_smelted: wire.get_u64_le(p, 0u64)
            kiln_heat: wire.get_u32_le(p, 8u64)
            peak_heat: wire.get_u32_le(p, 12u64)
        }
    }

    // Apply v1 -> v2: seed peak_heat from kiln_heat.
    if p.len() != 12u64 {
        fail save.SaveError.Truncated
    }
    let heat: u32 = wire.get_u32_le(p, 8u64)
    WorldEmberData {
        total_smelted: wire.get_u64_le(p, 0u64)
        kiln_heat: heat
        peak_heat: heat
    }
}
```

:::details Show storage_tests.blood (BLAKE3, torn WAL, v1 -> v2 migration)
```blood title=ember/storage_tests.blood
namespace ember

test "blob round-trip, tamper rejection, torn WAL recovery, and v1 migration" {
    let state: WorldEmberData = WorldEmberData {
        total_smelted: 12u64
        kiln_heat: 900u32
        peak_heat: 1400u32
    }
    let bytes: Vec<u8> = encode_world_snapshot(state)
    let hdr_res: Result<save.BlobFrame, save.SaveError> = try save.inspect_blob(bytes.view_of())
    assert hdr_res is .Ok(_)

    let ok_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(bytes.view_of())
    match ok_res {
        .Ok { value } => assert value == state,
        .Err { error } => {
            let _ = error
            assert false
        },
    }

    // Flip one payload byte -> BLAKE3 mismatch fails BadChecksum.
    let bad: Vec<u8> = encode_world_snapshot(state)
    bad[save.BLOB_HEADER_BYTES] = bad[save.BLOB_HEADER_BYTES] ^ 0x01u8
    let bad_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(bad.view_of())
    match bad_res {
        .Ok { value } => {
            let _ = value
            assert false
        },
        .Err { error } => assert error == save.SaveError.BadChecksum,
    }

    // Torn WAL tail drops only the unfinished record.
    let wal: save.WalLog = save.WalLog.new()
    append_player_wal(mut wal, 1u64, PlayerEmberData { player_id: 7u32, sparks_earned: 50u64 })
    let good_len: u64 = wal.len()
    append_player_wal(mut wal, 2u64, PlayerEmberData { player_id: 7u32, sparks_earned: 99u64 })
    let raw_wal: [u8] = wal.as_bytes()
    let replay: save.WalReplay = save.wal_replay(raw_wal[0u64..(raw_wal.len() - 5u64)])
    assert replay.entries.len() == 1u64
    assert replay.valid_bytes == good_len
    assert replay.truncated_tail

    // Migrate a legacy v1 blob (12 bytes) to v2.
    let v1_raw: [u8; 12] = [0u8; 12]
    wire.put_u64_le(mut v1_raw, 0u64, 4u64)
    wire.put_u32_le(mut v1_raw, 8u64, 650u32)
    let v1_blob: Vec<u8> = save.encode_blob(WORLD_SCHEMA_HASH, 1u32, v1_raw, false)
    let mig_res: Result<WorldEmberData, save.SaveError> = try decode_world_snapshot(v1_blob.view_of())
    match mig_res {
        .Ok { value } => {
            assert value.total_smelted == 4u64
            assert value.peak_heat == 650u32
        },
        .Err { error } => {
            let _ = error
            assert false
        },
    }
}
```
:::

## 3. Test and fuse {#build}

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Hot-reload compression with marrow dev {#tweak}

With `marrow dev ember` running, toggle `COMPRESS_SNAPSHOTS` to `true` and save. Large snapshots shrink automatically while tiny ones stay uncompressed.

```blood title=ember/storage.blood
// Before:
// pub const COMPRESS_SNAPSHOTS: bool = false
// After:
pub const COMPRESS_SNAPSHOTS: bool = true
```

## 5. Save and reload the world headlessly {#drive}

Update the kiln counter, dump state, send `save_world` and `reload_world` via `marrow drive act`, and assert the reloaded counter and HUD match bit-for-bit.

:::tabs
```sh label=CLI
marrow drive act cmd "/ember smelt 12"
marrow drive state --json | tee state-before.json
marrow drive shot --stage final -o save-before.png
marrow drive act '{"type":"save_world","flush":true}'
marrow drive act '{"type":"reload_world"}'
marrow drive wait --frames 10
marrow drive state --json | tee state-after.json
marrow drive shot --stage final -o save-after.png
```

```json label=MCP
[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/ember smelt 12" } },
  { "tool": "mc_act", "arguments": { "type": "save_world", "flush": true } },
  { "tool": "mc_act", "arguments": { "type": "reload_world" } },
  { "tool": "mc_wait", "arguments": { "frames": 10 } },
  { "tool": "mc_state", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

:::compare
![Schema v1](/media/docs/first-save-data-compare-before.webp)

![Schema v2](/media/docs/first-save-data-compare-after.webp)
:::

Both frames show identical world and player counters after a full save and reload cycle.
