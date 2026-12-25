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

Mod `Core.log` lines and host warnings also reach the game log (`logs/latest.log` via Minecraft's wrapped `stdout` and `stderr`) even when `-Dmarrow.agent=false`. Mod lines print as one sanitized line prefixed with `[Marrow/<mod_id> INFO]`, `[Marrow/<mod_id> WARN]`, or `[Marrow/<mod_id> ERROR]` (up to 1024 chars, capped at 20 lines per second per mod with a suppressed-count warning when the window rolls over). Host warnings print as `[Marrow WARN] <CODE>: <msg>` (capped at 5 lines per 10 seconds per code with a suppressed-count summary). Pass `-Dmarrow.log.level=info|warn|error|off` (default `info`, case-insensitive) to filter mod log lines and host warnings; host `ERROR` and `[bloodstream-zip] ERROR` lines stay visible, and `GET /logs` keeps recording every mod log line when the agent is enabled.

## marrow drive verbs {#verbs}

Under the hood, `marrow/bot` queues structured jobs onto a `BotController` and emits `VirtualInput` frames so your real OS cursor stays free.

| Verb / endpoint | What it does |
|---|---|
| state | Reads live game, camera, clock, and loaded mod state, plus the newest host warning or error of each kind as `host_diag` (`GET /state`). |
| tree | Reads the live semantic `UiNode` tree emitted by Marrow mods (`GET /tree`). |
| act \<json\|shorthand> | Posts any `POST /act` JSON payload (or shorthand: `key`, `click`, `slider`, `toggle`, `cmd`, `chat`, `local-msg`, `reload`). `ok` means queued: a `click`, `slider`, or `text` that no widget takes on the next frame is a warning in `logs`. |
| cmd \<text> | Submits a slash command via `POST /act` (`"type":"cmd"`). |
| local-msg \[--kind \<system\|debug\|actionbar>\] \<text> | Shows a strictly local client-only message (1 to 1024 UTF-8 bytes, default `system`) via `POST /act` (`"type":"local_msg"`). Never sent to the server, even when starting with `/`; returns HTTP `409` on dedicated servers. |
| goto \<x> \<y> \<z> | Pathfinds to an integer block coordinate using `ai.AStar3D` with stuck detection. |
| look \<yaw> \<pitch> | Turns the camera to the given yaw and pitch angles in degrees (or pass `{"type":"look","at":[x,y,z]}` to `act`). |
| place \<x> \<y> \<z> | Places the held block onto the target integer coordinate (use `cmd "/setblock <x> <y> <z> <id>"` for a specific block). |
| interact \<x> \<y> \<z> \[face\] | Right-clicks a block or entity (opens screens, toggles switches). Optional `face`: `down\|up\|north\|south\|west\|east` or `0..5`. |
| wait --frames \<n> | Pauses wall time and advances an exact number of rendered frames (`POST /wait`). |
| shot -o \<file.png> | Captures a PNG (`--stage final\|world\|ui`, optional `--region x,y,w,h`). |
| bench / logs | Reads frame-time telemetry (`GET /bench`) or log ring entries (`GET /logs?since=<seq>`, optional `--mod <id>` and `--all` to include `runtime` `slow_frame` entries; each entry has `seq`, `level`, `mod_id`, `msg`, `trap_msg`, and `quarantined`). |
| POST /act (JSON) | Covers additional verbs: `dig`, `attack`, `fill_blocks`, `click_slot`, `teleport`, `give`, `spawn_entity`, `save_world`, `reload_world`, `set_time`, `set_weather`, and more. |
| GET /events | Reads structured bot events (job done, chat, damage, stuck) via loopback HTTP. |
| POST /record/start\|stop | Records `.mp4`, `.webm`, or lossless `.mvid` in `realtime` or `fixed_step` pacing (`GET /record/status`). |
| GET /trace/export | Exports a Perfetto-compatible timing trace after `POST /trace/start` and `POST /trace/stop`. |

## Realtime vs. fixed-step video {#recording}

`marrow/video` manages a zero-stall PBO ring (`PboRing`) and deterministic frame pacer (`RecordPacer`). Pick the pacing mode and container that fit your task:

- `pace: "realtime"` drops or skips frames if the GPU falls behind, matching what a live player sees.
- `pace: "fixed_step"` locks simulation time to the recording framerate (for example 60 fps = 1 frame per step) so two runs with the same `--seed` produce frame-identical video even on different machines.
- `.mp4` streams to `ffmpeg` for compact shareable clips; `.mvid` is Marrow's built-in pure-Blood RLE RGBA8 container with zero external encoder dependency. Convert PNG, MP4, or `.mvid` outputs to WebP or VP9 WebM with `marrow encode-web`, or run the full docs manifest with `marrow capture-docs`.

## Script a capture and diff two frames {#example}

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive goto 0 64 0
marrow drive look 0 12
marrow drive shot --stage final -o before.png
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"clip.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 30
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
marrow drive shot --stage final -o after.png
marrow diff-png before.png after.png --diff-out diff.png --json
```

For CI and headless recording workflows, validate specs with `marrow e2e --validate`, run property suites with `marrow prop`, record headless clips with `marrow record`, check golden PNGs with `marrow snapshot`, and verify parity crops with `marrow parity`.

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
