---
title: Headless scripting, video & MCP
description: Drive a real Minecraft client headlessly with deterministic seeds, record frame-locked .mp4 or .mvid clips, diff PNGs, and connect MCP agents.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

Every guide in these docs can be run headlessly without touching your mouse or keyboard. Create a clean flat world with `marrow arena-init` (default seed `0x6D6172726F77`, ASCII "marrow", `120265299357559`), then launch Minecraft with `--agent --headless --seed 0x6D6172726F77` to start Marrow's loopback server on `127.0.0.1` and drive it from the terminal, CI, or an MCP client.

## Physical input and injected actions {#physical-input}

An agent action can test a widget without testing the player's keyboard. On Minecraft 26.4.1 the host translates SDL scancodes, modifiers and mouse buttons into SDK input events. Logical actions still use the player's Minecraft bindings. Use character events for text, not the name of the physical key.

To test a HUD editor, focus it with the keyboard, type, then close it. The host requests native text input only for a visible, enabled field with focus in the current HUD. A vanilla screen takes precedence. Check that closing the editor restores normal game controls.

## Locked to localhost {#security}

At startup the agent generates a fresh 256-bit Bearer token and writes the bound port to `<gameDir>/.marrow/control.json`. Any request missing the Bearer token, carrying an unexpected `Host` header, or sending a browser `Origin` or `Sec-Fetch-Site` header gets rejected with `403`.

To request a fixed loopback port instead of an OS-assigned ephemeral port, pass `-Dmarrow.agent.port=<0..65535>` to the JVM (or `--agent-port <0..65535>` to `marrow mc-driver`, where `0` selects an ephemeral port). The listener always stays bound to `127.0.0.1`. If the requested port is busy, Marrow falls back to an ephemeral port, writes the actual port to `control.json`, and logs an `AGENT_PORT_FALLBACK` warning to `stderr`, `host_diag`, and `GET /logs`. Invalid port values are rejected with `CONFIG_BAD_AGENT_PORT` (or exit code `2` from `marrow mc-driver`), and unrecognized or blocked `marrow.*` system properties emit an `IGNORED_PROPERTY` warning.

Mod `Core.log` lines and host warnings also reach the game log (`logs/latest.log` via Minecraft's wrapped `stdout` and `stderr`) even when `-Dmarrow.agent=false`. Mod lines print as one sanitized line prefixed with `[Marrow/<mod_id> INFO]`, `[Marrow/<mod_id> WARN]`, or `[Marrow/<mod_id> ERROR]` (up to 1024 chars, capped at 20 lines per second per mod per severity with a suppressed-count warning when the window rolls over). Host warnings print as `[Marrow WARN] <CODE>: <msg>` (capped at 5 lines per 10 seconds per code with a suppressed-count summary). Pass `-Dmarrow.log.level=info|warn|error|off` (default `info`, case-insensitive) to filter mod log lines and host warnings; host `ERROR` and `[bloodstream-zip] ERROR` lines stay visible, and `GET /logs` keeps recording every mod log line when the agent is enabled.

## marrow drive verbs {#verbs}

Under the hood, `marrow/bot` queues structured jobs onto a `BotController` and emits `VirtualInput` frames so your real OS cursor stays free.

| Verb / endpoint | What it does |
|---|---|
| state | Reads live game, camera, clock, and loaded mod state, plus the newest host warning or error of each kind as `host_diag` (`GET /state`). Also reports `client_loaded` and `teleport_pending` (top-level, plus `client.client_loaded`, `client.dropped_world_clicks`, and `server.player.{client_loaded,teleport_pending}`); `client.ready` and `POST /wait {"idle":true}` wait for client load and teleport confirmation. When a local player is present, `client.player` includes `pos`, `eye_height` (finite, non-negative, reflecting sneaking and crawling), `yaw`, `pitch`, `selected_slot`, and `carried`. |
| tree | Reads the live semantic `UiNode` tree emitted by Marrow mods (`GET /tree`). |
| act \<json\|shorthand> | Posts any `POST /act` JSON payload (or shorthand: `key`, `click`, `slider`, `toggle`, `cmd`, `chat`, `local-msg`, `reload`). `ok` means queued: a `click`, `slider`, or `text` that no widget takes on the next frame is a warning in `logs`. |
| cmd \<text> | Submits a slash command via `POST /act` (`"type":"cmd"`). |
| local-msg \[--kind \<system\|debug\|actionbar>\] \<text> | Shows a strictly local client-only message (1 to 1024 UTF-8 bytes, default `system`) via `POST /act` (`"type":"local_msg"`). Never sent to the server, even when starting with `/`; returns HTTP `409` on dedicated servers. |
| goto \<x> \<y> \<z> | Pathfinds to an integer block coordinate using `ai.AStar3D` with stuck detection. |
| look \<yaw> \<pitch> | Turns the player to the given yaw and pitch angles in degrees (or pass `{"type":"look","at":[x,y,z]}` to `act`). Aims from `client.player` and live player view angles when available, so third person and detached cameras do not skew steering. |
| place \<x> \<y> \<z> | Places the held block onto the target integer coordinate (use `cmd "/setblock <x> <y> <z> <id>"` for a specific block). |
| interact \<x> \<y> \<z> \[face\] | Right-clicks a block or entity (opens screens, toggles switches). Optional `face`: `down\|up\|north\|south\|west\|east` or `0..5`. |
| wait --frames \<n> | Pauses wall time and advances an exact number of rendered frames (`POST /wait`). |
| shot -o \<file.png> | Captures a PNG (`--stage final\|world\|ui`, optional `--region x,y,w,h`). |
| bench / logs | Reads frame-time telemetry (`GET /bench`) or log ring entries (`GET /logs?since=<seq>`, optional `--mod <id>` and `--all` to include `runtime` `slow_frame` entries; each entry has `seq`, `level`, `mod_id`, `msg`, `trap_msg`, and `quarantined`). Pass `stream=1` on `GET /logs` for chunked NDJSON streaming. |
| GET /dev-events | Reads non-log `Core.dev_emit` events (`since`, `mod`, `tag`, `limit`, `stream=1`, `timeout_ms`) with `next_seq`, `dropped`, and base64 `data_b64` payloads. |
| POST /act (JSON) | Covers additional verbs: `dig`, `attack`, `fill_blocks`, `click_slot`, `teleport`, `give`, `spawn_entity`, `save_world`, `reload_world`, `set_time`, `set_weather`, and more. On Minecraft `26.4.1`, `teleport` waits until the server executes it and the client confirms it (optional `wait: false` and `timeout_ms`, default `5000`; returns `408` on timeout, `409` on server rejection, or `503` on ring drop or server stop), and in-world `click` presses wait for `client_loaded` and `!teleport_pending` (returning `408` on timeout or `409` if a screen opens or the client leaves the world; interactive screens and button releases are never gated). |
| GET /events | Reads structured bot events (job done, chat, damage, stuck) via loopback HTTP. |
| POST /record/start\|stop | Recording session control (`GET /record/status`). On Minecraft `26.4.1`, `POST /record/start` fails closed with HTTP `501` (`unsupported_codec` for `mp4`/`webm`/`png`, `recording_unavailable` for `mvid` until Renderpearl readback lands); use `marrow record` instead. |
| GET /trace/export | Exports a Perfetto-compatible timing trace after `POST /trace/start` and `POST /trace/stop`. |

## Dev events and NDJSON streaming {#dev-events}

Developer-tool mods (such as an in-game agent bridge or a voice-prompted editor reading `marrow.Mic`) can send structured or binary payloads to a local companion with `marrow.Core.dev_emit(tag, payload) -> bool` without polluting `logs/latest.log` or hitting `Core.log`'s 20-lines-per-second limit. `marrow.Files` stays confined to `<gameDir>/config/<mod_id>/` (reads plus UTF-8 `.json`-only writes) and allowlisted `<gameDir>/exports/<mod_id>/`, and `Core.dev_emit` adds no new capability bit.

- **Strictly behind `--agent`:** When the loopback control server is inactive, `Core.dev_emit` returns `false` immediately with zero heap allocation and zero exposure. Payloads larger than `DEV_EVENT_MAX_PAYLOAD_BYTES` (`16,384` bytes) also return `false` with zero allocation.
- **Safe in `.AudioTick`:** `Core.dev_emit` is permitted on the steady client audio-tick thread, so mods can emit encoded voice frames even while the render thread is paused.
- **Bounded, drop-oldest ring:** Events are stored in a lazily allocated ring capped at `1,024` entries and `1 MiB` of total payload bytes, with a 1-based monotonic `seq` and a `dropped` eviction counter. The ring never writes to `latest.log`, `GET /logs`, or `host_diag`, and clears on shutdown.
- **Polling `GET /dev-events`:** Requires the same Bearer token and loopback `Host` check as every other route (`401` when missing or invalid, `403` on bad `Host`, `Origin`, or `Sec-Fetch-Site`). Supports `since=<seq>` (inclusive, `seq >= since`, default `0`), `mod=<id>`, `tag=<u32>`, and `limit=<n>` (`>= 1`, clamped to `1024` in poll mode; `0` returns `400`). Returns `{"next_seq":...,"dropped":...,"entries":[...]}` where each entry has `seq`, `mod_id`, `tag`, `ts_ns`, `len`, and RFC 4648 `data_b64` so binary frames and UTF-8 JSON both round-trip losslessly. When `limit` stops before the last matching entry, `next_seq` points to the next matching `seq` so paging never skips entries.
- **Unit testing with `SimHost`:** Capture is off by default. Call `marrow.sim_set_agent_active(sim, true)` to enable it and `marrow.sim_take_dev_events(sim)` to drain recorded `SimDevEvent` items (or inspect `SimState.dev_events` and `SimState.dev_events_dropped`).

Both `GET /logs` and `GET /dev-events` accept `stream=1` (or `stream=true`) and optional `timeout_ms=<ms>` (default `30000`, clamped to `600000`; `0` flushes the current ready batch and closes at once) for non-blocking streaming:

- **Wire format:** Responds with `200 OK`, `Content-Type: application/x-ndjson`, `Transfer-Encoding: chunked`, `Cache-Control: no-store`, and `Connection: close`. Each line is one JSON entry object matching `entries[]` followed by `\n`, ending with the `0\r\n\r\n` chunk on `timeout_ms`, `limit` (on `GET /dev-events`), or graceful shutdown.
- **Bounds and cleanup:** At most `4` streams can stay open at once (`503 {"error":"stream_limit_reached"}` beyond that), keeping at least 4 of the 8 loopback client slots free for normal requests. Writes are strictly non-blocking with a `64 KiB` pending buffer per stream, idle peers are probed for disconnect, and stalled clients are closed after a `250 ms` grace window once EOF is queued. Open streams do not block `POST /wait` idle checks.

```sh title=Terminal
curl -sN "http://127.0.0.1:$PORT/logs?stream=1&mod=synapse&since=1&timeout_ms=30000" -H "Authorization: Bearer $TOKEN"
curl -sN "http://127.0.0.1:$PORT/dev-events?stream=1&mod=synapse&tag=1&since=1" -H "Authorization: Bearer $TOKEN"
```

## Realtime vs. fixed-step video {#recording}

`marrow/video` manages a zero-stall PBO ring (`PboRing`) and deterministic frame pacer (`RecordPacer`). Pick the pacing mode and container that fit your task:

- `pace: "realtime"` drops or skips frames if the GPU falls behind, matching what a live player sees.
- `pace: "fixed_step"` locks simulation time to the recording framerate (for example 60 fps = 1 frame per step) so two runs with the same `--seed` produce frame-identical video even on different machines.
- **Minecraft `26.4.1` status:** The live runtime has no in-process `ffmpeg` or image-sequence encoder, and legacy OpenGL PBO readback was retired before Renderpearl `.mvid` readback landed. `POST /record/start` therefore fails closed with HTTP `501` (`unsupported_codec` for `mp4`, `webm`, `png`, or omitted `codec`; `recording_unavailable` for `mvid`), HTTP `409` (`dedicated_server`) on dedicated servers, and HTTP `400` (`bad_record` with a `message`) when `out_path` is not a safe relative path under `.marrow/captures/`.
- Use `marrow record --scenario script.json --out clip.webm` to record live `26.4.1` gameplay clips today (it captures `GET /screenshot` PNG frames and encodes VP9 WebM with `ffmpeg`). `.mvid` is Marrow's built-in pure-Blood RLE RGBA8 container; convert existing PNG, MP4, or `.mvid` outputs to WebP or VP9 WebM with `marrow encode-web`.

## Script a capture and diff two frames {#example}

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json
marrow drive goto 0 64 0
marrow drive look 0 12
marrow drive shot --stage final -o before.png
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 30
marrow drive shot --stage final -o after.png
marrow diff-png before.png after.png --diff-out diff.png --json
marrow record --scenario script.json --out clip.webm
```

For CI and headless recording workflows, validate specs with `marrow e2e --validate`, run property suites with `marrow prop`, record headless clips with `marrow record`, check golden PNGs with `marrow snapshot`, and verify parity crops with `marrow parity`. Mark prerequisite scenario steps or assertions with `"required": true`, or pass `--fail-fast` to `marrow e2e` or `marrow mc-driver`, to skip remaining steps (except the first authenticated `POST /act` `{"type":"quit"}` step) and report `skipped` and `aborted_at` in JSON output.

## Connect an MCP client {#mcp}

Run `marrow mcp` over stdio JSON-RPC 2.0 so coding agents can inspect the semantic UI tree, click widgets, step frames, read logs (`mc_logs` accepts optional `since`, `mod`, and `all`, defaulting to `all: false` to hide `runtime` `slow_frame` entries), and capture screenshots without scraping pixels.

```json title=mcp.json
{
  "mcpServers": {
    "marrow": {
      "command": "marrow",
      "args": ["mcp", "--game-dir", "/path/to/minecraft"]
    }
  }
}
```
