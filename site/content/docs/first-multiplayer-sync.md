---
title: Multiplayer sync
description: Sync a kiln counter and container clicks between server and client with BitWriter/BitReader, ChunkTracker, and ScreenTable anti-dupe checks, and reject spoofed out-of-range clicks.
---

> [!IMPORTANT] Status
> Live in Marrow SDK v3.

**Goal:** Pack an Ember Kiln counter with `net.BitWriter` and `net.BitReader`, broadcast updates only when players watch that chunk via `net.ChunkTracker`, and guard container clicks with `net.ScreenTable` anti-dupe validation. Then verify a spoofed out-of-range click is rejected cleanly.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Add `.Net` to `caps`; hooks `.ServerTick`, `.ClientTick`, `.NetC2s`, `.NetS2c`
  - `package.blood` Add `net` and `marrow` deps (`caps: []`)
  - `sync.blood` Bit-packed packets, `ChunkTracker`, `DirtyFields`, and `ScreenTable`
  - `sync_tests.blood` `SimHost` round-trip plus out-of-range and stale-revision rejections
:::

## 2. Encode packets and validate clicks {#code}

Never trust coordinates or sender IDs inside a client packet. `net.validate_click` checks seven rules in zero allocations: open session, matching `container_id`, exact `revision`, matching dimension, in-bounds `slot_idx`, finite coordinates, and squared distance from block center `(bx + 0.5, by + 0.5, bz + 0.5)` within `max_dist_sq`.

Pair `net.ChunkTracker` with `marrow.Net.send_tracking` so empty chunks emit zero packets and every viewer receives the update in one call. For interned item component metadata sync over `marrow:component_delta` (`MCD1`), see [Data components and legacy NBT](data-components-and-nbt.md).

```blood title=ember/sync.blood
namespace ember

/// Channel name for server-to-client kiln counter updates.
pub const CHAN_KILN_SYNC: str = "ember:kiln_sync"

/// Channel name for client-to-server kiln slot clicks.
pub const CHAN_KILN_CLICK: str = "ember:kiln_click"

/// Dirty-field bit marking the kiln counter for broadcast.
pub const FIELD_COUNTER: u8 = 0u8

/// Maximum squared reach distance from kiln center (8.0 blocks).
pub const KILN_MAX_REACH_SQ: f64 = 64.0f64

/// Compact counter snapshot streamed to players watching a kiln chunk.
@derive(Copy, Eq)
pub struct KilnSyncMsg {
    /// Kiln container identifier.
    pub container_id: u32
    /// Total items smelted so far.
    pub smelted: u64
    /// Whether the kiln is currently burning fuel.
    pub lit: bool
}

/// Client request to interact with one slot in an open kiln screen.
@derive(Copy, Eq)
pub struct KilnClickMsg {
    /// Target container identifier.
    pub container_id: u32
    /// Zero-based slot index.
    pub slot_idx: u32
    /// Expected server screen revision (blocks replay and stale clicks).
    pub revision: u32
}

/// Server-side networking state for one showcase Ember Kiln at `(0, 64, 2)`.
pub struct KilnNetServer {
    /// Tracks which players are currently watching each chunk.
    pub tracker: net.ChunkTracker
    /// Tracks which fields changed since the last sync flush.
    pub dirty: net.DirtyFields
    /// Authoritative open container sessions for anti-dupe validation.
    pub screens: net.ScreenTable
    /// Reusable player ID scratch buffer for chunk viewer queries.
    pub viewers: Vec<u32>
    /// Current authoritative kiln counter.
    pub state: KilnSyncMsg
}

/// Creates a server-side `KilnNetServer` ready to accept viewers and clicks.
pub fn KilnNetServer.new() -> KilnNetServer {
    KilnNetServer {
        tracker: net.ChunkTracker.new()
        dirty: net.DirtyFields.new()
        screens: net.ScreenTable.new()
        viewers: Vec.new<u32>()
        state: KilnSyncMsg { container_id: 42u32, smelted: 0u64, lit: false }
    }
}

/// Encodes `msg` into compact varints plus 1 flag bit.
pub fn encode_kiln_sync(msg: KilnSyncMsg) -> Vec<u8> {
    let w: net.BitWriter = net.BitWriter.new()
    w.write_var_u32(msg.container_id)
    w.write_var_u64(msg.smelted)
    w.write_bit(msg.lit)
    w.finish()
}

/// Decodes a `KilnSyncMsg` produced by `encode_kiln_sync`.
pub fn decode_kiln_sync(raw: [u8]) -> KilnSyncMsg fails { net.NetError } {
    let r: net.BitReader = net.BitReader.new(raw)
    let cid: u32 = r.read_var_u32()?
    let smelted: u64 = r.read_var_u64()?
    let lit: bool = r.read_bit()?
    KilnSyncMsg { container_id: cid, smelted: smelted, lit: lit }
}

/// Encodes a client container click packet.
pub fn encode_kiln_click(msg: KilnClickMsg) -> Vec<u8> {
    let w: net.BitWriter = net.BitWriter.new()
    w.write_var_u32(msg.container_id)
    w.write_var_u32(msg.slot_idx)
    w.write_var_u32(msg.revision)
    w.finish()
}

/// Decodes a client container click packet.
pub fn decode_kiln_click(raw: [u8]) -> KilnClickMsg fails { net.NetError } {
    let r: net.BitReader = net.BitReader.new(raw)
    let cid: u32 = r.read_var_u32()?
    let slot: u32 = r.read_var_u32()?
    let rev: u32 = r.read_var_u32()?
    KilnClickMsg { container_id: cid, slot_idx: slot, revision: rev }
}

/// Opens the kiln screen for `player_id` and returns the assigned revision.
pub fn open_kiln_screen(mut srv: KilnNetServer, player_id: u32) -> u32 {
    srv.screens.open_screen(
        player_id,
        1u32,
        srv.state.container_id,
        0i32,
        0i32,
        64i32,
        2i32,
        KILN_MAX_REACH_SQ,
        3u32,
    )
}

/// Validates a client click against the server's tracked player pose and dimension.
pub fn apply_kiln_click(
    mut srv: KilnNetServer,
    player_id: u32,
    click: KilnClickMsg,
    px: f64,
    py: f64,
    pz: f64,
    pdim: i32,
) -> bool needs { marrow.Core } {
    let ok: bool = net.validate_click(
        srv.screens,
        player_id,
        click.container_id,
        click.slot_idx,
        click.revision,
        px,
        py,
        pz,
        pdim,
    )
    if !ok {
        marrow.Core.log(marrow.LogLevel.Warn, "rejected spoofed kiln click")
        return false
    }
    srv.state.smelted += 1u64
    srv.state.lit = true
    srv.dirty.mark(FIELD_COUNTER)
    let _: Option<u32> = srv.screens.bump_revision(player_id)
    true
}

/// Flushes a dirty kiln counter only when at least one player watches chunk `(0, 0)`.
pub fn flush_kiln_sync(mut srv: KilnNetServer) -> u32 needs { marrow.Net } {
    if !srv.dirty.any() {
        return 0u32
    }
    let count: u32 = srv.tracker.viewers_of_chunk(0i32, 0i32, 0i32, mut srv.viewers)
    if count == 0u32 {
        return 0u32
    }
    let pkt: Vec<u8> = encode_kiln_sync(srv.state)
    // Multicast server-to-client to players tracking chunk (0, 0) in dim 0.
    // Clients send clicks via marrow.Net.send_server(ch, bytes) and poll replies via marrow.Net.recv(ch, mut buf).
    let _: bool = marrow.Net.send_tracking(0i32, 0i32, 0i32, net.channel_hash(CHAN_KILN_SYNC), pkt.view_of())
    srv.dirty.clear()
    count
}
```

:::details Show sync_tests.blood (SimHost + spoofed click rejection)
```blood title=ember/sync_tests.blood
namespace ember

test "syncs counter to chunk viewers and rejects spoofed out-of-range clicks" {
    let srv: KilnNetServer = KilnNetServer.new()
    let entered: Vec<net.ChunkPos> = Vec.new<net.ChunkPos>()
    let left: Vec<net.ChunkPos> = Vec.new<net.ChunkPos>()

    // Player 7 watches chunk (0, 0); player 9 watches far chunk (5, 5).
    let near_chunks: [net.ChunkCoord; 1] = [net.ChunkCoord { cx: 0i32, cz: 0i32 }]
    let far_chunks: [net.ChunkCoord; 1] = [net.ChunkCoord { cx: 5i32, cz: 5i32 }]
    srv.tracker.update_player_chunks(7u32, 0i32, near_chunks, mut entered, mut left)
    srv.tracker.update_player_chunks(9u32, 0i32, far_chunks, mut entered, mut left)

    let rev1: u32 = open_kiln_screen(mut srv, 7u32)
    let raw_click: Vec<u8> = encode_kiln_click(KilnClickMsg {
        container_id: 42u32,
        slot_idx: 0u32,
        revision: rev1,
    })

    let sim = marrow.sim_new()
    provide { marrow.SimHost(sim) } {
        let parsed: Result<KilnClickMsg, net.NetError> = try decode_kiln_click(raw_click.view_of())
        match parsed {
            .Ok { value } => {
                // Valid in-range click (2.5 blocks away) succeeds and bumps revision.
                assert apply_kiln_click(mut srv, 7u32, value, 2.5f64, 64.5f64, 2.5f64, 0i32)
                assert srv.state.smelted == 1u64

                // Replaying stale rev1 is rejected.
                assert !apply_kiln_click(mut srv, 7u32, value, 2.5f64, 64.5f64, 2.5f64, 0i32)
            },
            .Err { error } => {
                let _ = error
                assert false
            },
        }

        // Spoofed click from 90 blocks away with current rev2 is rejected.
        let spoof: KilnClickMsg = KilnClickMsg {
            container_id: 42u32,
            slot_idx: 0u32,
            revision: rev1 + 1u32,
        }
        assert !apply_kiln_click(mut srv, 7u32, spoof, 90.0f64, 64.5f64, 2.5f64, 0i32)
        assert srv.state.smelted == 1u64

        // Only 1 viewer (player 7) is watching chunk (0, 0).
        assert flush_kiln_sync(mut srv) == 1u32
    }
    marrow.sim_close(move sim)
}
```
:::

## 3. Test and fuse {#build}

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Hot-reload reach distance with marrow dev {#tweak}

Run `marrow dev ember` and tighten `KILN_MAX_REACH_SQ` from `64.0f64` (8 blocks) to `25.0f64` (5 blocks). Newly opened kiln screens enforce the tighter reach right away.

```blood title=ember/sync.blood
// Before:
// pub const KILN_MAX_REACH_SQ: f64 = 64.0f64
// After:
pub const KILN_MAX_REACH_SQ: f64 = 25.0f64
```

## 5. Verify a spoofed click is rejected {#drive}

Open the kiln screen, click slot `0` in range, teleport `90` blocks away, send a spoofed `click_slot` action, and confirm `marrow drive logs` prints `rejected spoofed kiln click`.

:::tabs
```sh label=CLI
marrow drive goto 2 64 2
marrow drive interact 0 64 2
marrow drive act '{"type":"click_slot","screen_id":1,"rev":1,"region":"container","index":0,"action":"pickup"}'
marrow drive wait --frames 2
marrow drive shot --stage ui -o sync-accepted.png
marrow drive act '{"type":"teleport","pos":[90.0,64.0,2.0],"dim":0,"yaw":0,"pitch":0}'
marrow drive act '{"type":"click_slot","screen_id":1,"rev":2,"region":"container","index":0,"action":"pickup"}'
marrow drive wait --frames 2
marrow drive logs --since 0
marrow drive shot --stage ui -o sync-rejected.png
```

```json label=MCP
[
  { "tool": "mc_act", "arguments": { "type": "interact", "pos": [0, 64, 2], "face": "east", "u": 0.5, "v": 0.5, "sneak": false } },
  { "tool": "mc_act", "arguments": { "type": "teleport", "pos": [90.0, 64.0, 2.0], "dim": 0, "yaw": 0, "pitch": 0 } },
  { "tool": "mc_act", "arguments": { "type": "click_slot", "screen_id": 1, "rev": 2, "region": "container", "index": 0, "action": "pickup" } },
  { "tool": "mc_logs", "arguments": { "since": 0 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]
```
:::

:::compare
![In range](/media/docs/first-multiplayer-sync-compare-before.webp)

![Out of range](/media/docs/first-multiplayer-sync-compare-after.webp)
:::

The server increments the counter only when ScreenTable.validate_click passes every check.

## Shared C2S channels (`Net.peek` and `WorldRead.player_open_menu`) {#shared-channels}

When multiple mods share one reliable C2S channel such as `marrow:recipe_transfer` or `marrow:ghost_set`, do not blindly call `Net.recv`. `Net.recv` pops the oldest frame on the channel, which can steal another mod's packet on a multiplayer server.

- **Inspect without popping:** Call `Net.peek(channel, mut out)` for the oldest frame, or `Net.peek_at(channel, index, mut out)` (`0..NET_PEEK_MAX_SCAN`, `256`) to scan past frames meant for another mod or left unclaimed. Both copy up to `out.len()` prefix bytes and return `Option<NetPeekMeta>` (`sender_id`, `payload_len`, `copied_len`, `seq`). Both return `.None` during non-live `Forecast` and `Coalesce` ticks.
- **Check who owns the sender's open menu:** Call `WorldRead.player_open_menu(meta.sender_id)` (server-only, zero-allocation) to read `Option<PlayerOpenMenu>` (`owner_mod_hash`, `screen_id`, `is_vanilla_container`, `has_pos`, `dim`, `x`, `y`, `z`, `session_gen`). The runtime and host clear it on menu close, death, respawn, disconnect, owning-mod unload, and `HOOK_WORLD_LOAD`.
- **Consume only your frame:** Call `Net.recv_seq(channel, meta.seq, mut buf)` (pass an empty `buf` to drop a frame). Newly pushed tail frames keep `meta.seq` valid, while any pop, drop, or world reset on the same side invalidates older tokens so `recv_seq` returns `.None` instead of popping the wrong packet. When `recv_seq` returns `.Some`, keep the same `index` to inspect the frame that shifted down; otherwise increment `index` when skipping or restart from `0` after a stale token.

## Large paced transfers (`marrow:bulk`)

For multi-megabyte payloads such as distant terrain, use the bulk methods on `marrow.Net` instead of `send_player` or `send_server`. Both sides opt in per channel with `Net.bulk_subscribe(channel, true)` and check `Net.peer_has_channel(player_id, channel)` (`0` on the client means the server). Vanilla peers and peers without the mod never receive bulk frames.

- **Limits and pacing:** `Net.bulk_send_player` (server-only) accepts up to `4 MiB` and splits it into `32 KiB` frames. `Net.bulk_send_server` (client-only) accepts up to `256 KiB` and splits it into `16 KiB` frames. The host drains at tick end only while the Netty channel is writable with more than `16 KiB` before unwritable (bypassed on in-memory singleplayer links), gated by token buckets, fair round-robin across players and mods, `priority` (`0` highest to `255` lowest), and an MSPT guard (halved above `45 ms`, paused above `55 ms`).
- **Cancel and receive:** Call `Net.bulk_cancel(id)` (`0` cancels all for your mod on the active side) or pass `BULK_FLAG_CANCEL_ON_DIM` to drop transfers on dimension change. Poll completions with `Net.bulk_poll` and read completed payloads with `Net.bulk_take` (`-1` if missing, `-4` if the buffer is too small without freeing).
- **Operator policy:** `marrow.net.bulk.enabled`, `marrow.net.bulk.player_kbps` (default `2048` KiB/s), `marrow.net.bulk.server_kbps` (default `16384` KiB/s), `marrow.net.bulk.c2s_kbps` (default `256` KiB/s), `marrow.net.bulk.mod.<id>.enabled`, and `marrow.net.bulk.mod.<id>.player_kbps` are hard-enforced by the host. Spatial privacy keys (`marrow.share.enabled`, `marrow.share.max_radius_chunks`, `marrow.share.denied_dims`, `marrow.share.denied_rects`) are exposed as a cooperative server-mod check via `Net.share_allowed`. Because bulk payloads are opaque bytes, `marrow.net.bulk.mod.<id>.enabled=false` is the hard per-mod kill-switch.

## Fresh-only lossy messages (`marrow:udp`)

For small payloads that are only useful while fresh, such as voice frames, live cursors, or fast positions, use the lossy methods on `marrow.Net` (gated on the existing `.Net` capability). Messages may be dropped or reordered and stay separate from reliable `Net.recv`.

- **API and size limit:** Call `Net.send_lossy_server(channel, payload)` (client-only), `Net.send_lossy_player(player_id, channel, payload)` (server-only), and `Net.recv_lossy(channel, mut out)` (returns `.Some((sender_id, payload_len))` or `.None`). Payloads are capped at `NET_LOSSY_MAX_PAYLOAD_BYTES` (`1200` B; `1249` B on the UDP wire with the 24-byte `MUD1` header, 9-byte inner header, and 16-byte tag). Receive queues hold up to `64` frames per channel (`256` total per side) and drop the oldest frame when full.
- **Automatic fallback and transport query:** Call `Net.lossy_transport(player_id)` (`0` on the client means the server) to read `NET_TRANSPORT_NONE` (`0`), `NET_TRANSPORT_TCP` (`1`), or `NET_TRANSPORT_UDP` (`2`). When UDP is disabled, on a singleplayer or in-memory link, unreachable, or silent past the 8-second keepalive timeout, `send_lossy_*` falls back to a bounded 32-frame drop-oldest queue over `marrow:udp` on the game's TCP connection.
- **Security and operator config:** UDP is off by default (`marrow.net.udp.port=0`) and never binds in pure singleplayer. On a dedicated server or published LAN world, set `-Dmarrow.net.udp.port=<1..65535>` (optional `marrow.net.udp.bind` for the local bind address and `marrow.net.udp.host` for an advertised host/IP; rate limits `marrow.net.udp.player_pps=200`, `marrow.net.udp.player_kbps=128`, `marrow.net.udp.server_pps=10000`, `marrow.net.udp.server_kbps=8192`). After `marrow:handshake`, the server sends each remote player a fresh 64-bit session ID and 256-bit `ChaCha20-Poly1305` key over the authenticated TCP connection (never exposed to mods, wiped on disconnect/shutdown), verifies a UDP ping/pong probe before switching to `NET_TRANSPORT_UDP`, checks a 256-packet sliding replay window, and allows NAT rebinding only on a newer authenticated packet.

## Steady audio and voice ticks (`.AudioTick`) {#audio-tick}

Voice chat and streaming audio mods can add `.AudioTick` to `hooks: [...]` in `marrow.blood` and define `pub fn on_audio_tick(dt_ms: u32)`. It runs on a dedicated client timer thread every `20` ms by default (960 samples at 48 kHz; configurable to `10..=20` ms via `-Dmarrow.audio.tick_ms=<ms>`), so playback, microphone capture, and voice packets keep moving when the render thread drops below 15 fps or pauses during world loads and dimension changes.

- **Zero tax when unused:** Neither the native timer thread nor the host's 10 ms `marrow-audio-pump` daemon thread starts unless a connected client has at least one active, enabled, non-quarantined mod declaring `.AudioTick`. Both stop and join cleanly on disconnect, when the last subscriber is disabled, unloaded, or quarantined, and on shutdown. Dedicated servers never start them.
- **Strict service allowlist:** Inside `on_audio_tick`, only `marrow.Core` (read-only metadata, time, tick, config, logging, `event_context`, and `state_claim`/`state_release`), `marrow.Audio`, `marrow.Mic`, and real-time client `marrow.Net` (`send_server`, `recv`, `send_lossy_server`, `recv_lossy`, `lossy_transport`) are allowed, intersected with the mod's declared `caps`. Every other service (`WorldRead`, `WorldWrite`, `Ui`, `Gpu`, `Save`, `Admin`, and the rest), plus `Core.cancel_event`, `Core.job_*`, `Core.terrain_preview_config`, server-only `Net.send_*`, and `Net.bulk_*`, returns `SVC_ERR_DENIED`.
- **Safe state and isolation:** Calls to `on_audio_tick` are serialized against the same mod's own client and server hooks by a per-slot lock, so `marrow.state_claim` never races, while other mods' slow hooks and Minecraft's own render-thread stalls do not block it. Traps use the standard 3-in-60-second quarantine.
- **What still waits for a render frame:** While the render thread is frozen, OpenAL stream writes/progress, microphone reads, reliable C2S/S2C packets, and lossy `marrow:udp` frames (UDP and TCP fallback) all keep flowing. Capture-device enumeration (`Mic.mic_device`, refreshed every 2 s), vanilla Master/Voice slider changes, OpenAL listener position updates, and flushing buffered `Core.log` lines to the game log stay on the render thread and use the last snapshot until the next frame.
- **Offline testing:** Call `marrow.sim_audio_tick(sim, dt_ms)` in `SimHost` tests (pass `0` for the default `20` ms) to drain `dt_ms * 48` queued samples from open streams, advance `time_ns` without advancing `frame`, and set `Core.event_context().hook_id` to `marrow.AUDIO_TICK_EVENT_ID`.

## Open a screen for one player {#open-screen-for-player}

`marrow.WorldWrite.open_screen(player_id, screen_id, dim, x, y, z)` in a server hook opens your mod screen in that player's own game, in singleplayer, for LAN guests, and on a dedicated server. `close_screen(player_id)` closes it there.

- `Net` messages sent before `open_screen` arrive first, so send the data and then open the screen.
- `open_screen` returns `false` when the player is gone or plays without Marrow. In the first seconds after a join, before the player's game has answered, it returns `true`.
- Once the player closes the screen, `marrow.WorldRead.player_open_menu(player_id)` returns `.None` again.
- `screen_id` is scoped to the owning mod: `Ui.gui_screen_id()` returns `screen_id` only to the mod that opened it (and `0` to other mods), and only the owner can close it via `Ui.close_local_screen` or `WorldWrite.close_screen`. Reserved built-in screens (`0xFF00..=0xFFFF`) stay visible to all mods, and `marrow:screen` carries `xxh64(mod_id, 0)` so server and client slot indices do not need to match.

## Player mirror limit {#player-mirror-limit}

Marrow mirrors up to **1,024** simultaneous players (`world_mirror.MAX_PLAYERS` in Blood and `PlayerInvSync.MAX_PLAYERS` in Java). Both tables start at `64` slots and double on demand up to `1,024`, so small servers pay no extra heap memory, and live `MEM1` snapshots split across multiple `64 KiB` frames on the `16 MiB` `marrow.entity_mirror_ring` when more than `435` players are online.

If a server or client world has more than `1,024` players, extra players are omitted from the mirror: `WorldRead.player_list` leaves them out, `WorldRead.player_slot_get` returns an empty stack, and `WorldWrite.set_player_slot` and other mirrored player actions return `false`. Marrow emits an edge-triggered `PLAYER_MIRROR_FULL` `WARN` diagnostic when overflow starts, when a new peak count is reached, and once more with a summary when the count drops back to `1,024` or fewer (no per-tick log spam).

## Chunk mirror limit {#chunk-mirror-limit}

Marrow mirrors loaded `16x16x16` chunk sections across all dimensions in one grow-on-demand table (`world_mirror.ChunkMirror`, kept in sync with `ChunkIngestQueue`). It starts at `64` slots, so small servers pay no extra RAM.

| Host mode | Default cap | Approx. Overworld coverage |
|---|---|---|
| Client / singleplayer | `131,072` sections | Full render distance 32 (`101,400` sections) plus headroom |
| Dedicated server | `524,288` sections | About 49 spread-out players at view distance 10 (`10,584` sections each) |

- **Operator override:** Pass `-Dmarrow.chunk_mirror.max_sections=<N>` with an integer in `1024..2097152` (up to about 198 spread-out Overworld players at view distance 10). Invalid or out-of-range values are rejected with `CONFIG_BAD_CHUNK_MIRROR_MAX_SECTIONS` and leave the default cap in place.
- **Compact uniform sections:** Uniform block-state, block-light, sky-light, biome, and opacity planes use zero pooled pages (`134 B` total per slot at power-of-two capacity, including index and column tables). Real sky light (such as `0` in cave air vs `15` above terrain), block light, and 3D quart biomes are always preserved losslessly, and each section keeps a 1:1 slot so host and native accounting never drift when air is edited into blocks.
- **Eviction and `WorldRead.is_loaded`:** When the mirror reaches its cap, the host evicts and defers the columns farthest from any player, **force-loaded columns last**, and re-sends them when room opens or a player returns. Held-back columns return `false` from `WorldRead.is_loaded` (and `0` from `WorldRead.get_block`) until re-admitted; telling "loaded but not mirrored" apart from "unloaded" is deferred to a separate additive SDK query.
- **Diagnostics:** `CHUNK_MIRROR_FULL` is edge-triggered. Marrow logs one `WARN` when an eviction or deferral episode starts, stays quiet while pressure continues, and logs one recovery summary with episode totals once pressure clears.
