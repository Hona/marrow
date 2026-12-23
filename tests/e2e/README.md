# Marrow E2E Suite

Unified unit, property-based, native FFI, and headless Minecraft verification built on `packages/agent/agent`'s loopback HTTP/1.1 API (no duplicate automation stack). All test, capture, parity, and benchmark harnesses live inside the native `marrow` CLI (`cli/`).

## Quick Start

```sh
marrow test-tiers
```

By default this runs `--tier all` and writes `tests/e2e/report.json` alongside a Markdown summary table (skipped on `--dry-run`). When `marrow.dll` or `marrow.exe` is not yet built, those checks report `pending_runtime` / `pending_cli` and exit `0` unless `--require-runtime` is passed.

## Flags (`marrow test-tiers`)

| Flag | Default | Purpose |
|---|---|---|
| `--tier <tier>` | `all` | `0` (check, docs, prop, abi-gen), `1` (workspace `blood test`, host-core, probe), `2` (`NativeE2eTest.java`, scenario validation, snapshot self-check), `3` (live headless Minecraft), or `all` |
| `--versions <list>` / `--mc <ver>` | `26.1.2,1.21.1` | Comma-separated vanilla Minecraft versions (`1.7.10` reports `pending_standalone_1_7_10`, `BLK-009`) |
| `--headless` / `--no-headless` | `--headless` | Pass `-Dmarrow.headless=true` (`GLFW_VISIBLE=GLFW_FALSE`, zero focus steal) |
| `--update-snapshots` | off | Record new golden PNGs into `tests/e2e/snapshots/<mc-ver>/<keyframe>.png` |
| `--filter <pat>` | none | Filter rows by substring or glob pattern |
| `--report <path>` | `tests/e2e/report.json` | Destination path for the JSON summary report |
| `--threshold <mae>` | `0.015` | Maximum normalized RGBA MAE (`0.015` = `1.5%`) before a snapshot fails |
| `--seed <N\|0xHEX>` / `--cases <n>` | `0x6D6172726F77` / `100` | PRNG/world seed (`120265299357559`) and property test cases per suite (`1..1000000`) passed to `marrow prop` |
| `--require-runtime` | off | Fail instead of reporting `pending_runtime` |
| `--prism <dir>` / `--dll <path>` / `--marrow-exe <path>` / `--clot <path>` | auto | Override discovered PrismLauncher root, native runtime, CLI binary, or fused pack image |
| `--dry-run` | off | Resolve checks and launch plans without running suites or writing the report |
| `--keep-gamedir` / `--json` | off | Retain isolated temp folders (`--keep-temp` alias) or print JSON output |

## Snapshot Workflow

1. Capture real golden frames from a built runtime:
   ```sh
   marrow test-tiers --tier 3 --versions 26.1.2 --headless --update-snapshots
   ```
2. Verify subsequent runs against `tests/e2e/snapshots/<mc-ver>/<keyframe>.png`:
   ```sh
   marrow test-tiers --tier 3 --versions 26.1.2,1.21.1,1.7.10 --headless --threshold 0.015
   ```
3. On mismatch, inspect the 5x amplified diff PNG written to `%TEMP%\opencode\marrow-e2e-diffs\` (or run `marrow snapshot --actual <dir> --golden <dir>` for a directory or `marrow diff-png <actual.png> <expected.png> --diff-out <diff.png>` for two files).

## Standalone Entry Points

- `marrow snapshot --actual <dir> --golden <dir> [--diff-dir <dir>] [--update] [--max-mae <f64>] [--json]`: verifies captured PNG frames against golden baselines and writes 5x diff PNGs on mismatch.
- `marrow prop [--seed <N|0xHEX>] [--cases <N>] [--json]`: runs the seeded native Blood property-based suites (pair with `marrow check .` for workspace DAG checks).
- `java --enable-native-access=ALL-UNNAMED tests/e2e/NativeE2eTest.java --dll <marrow.dll>`: exercises the Java 25 FFM ABI, rings, hot-reload (`v1` -> `v2`), 3-in-60 trap quarantine (`crashy`), and live `packages/agent/agent` HTTP firewall.
- `marrow mc-driver --versions 26.1.2 --dry-run`: resolves PrismLauncher classpath and mod staging read-only without launching.

## Native CLI Subcommands

The native `marrow` CLI (`cli/`) exposes the following Blood-first testing, capture, and benchmark commands:

- `marrow test-tiers [--tier <0|1|2|3|all>] [opts]`: runs the multi-tier verification suite and emits `tests/e2e/report.json`.
- `marrow mc-driver [--mc <V>] [--versions <list>] [--scenario <f>] [opts]`: launches and drives headless vanilla Minecraft against `packages/agent/agent`.
- `marrow mod-parity --list|--compare|--check-missing|--prepare-capture|--compare-pack|--self-test`: runs 1:1 upstream pixel-diff parity checks against `tests/e2e/parity_cases.json`, or against a mod's own case file with `--cases <file>`.
- `marrow capture-site [--all|--only <ids>|--list|--verify-plan|--dry-run|--self-test]`: captures and encodes site media plan assets from `tests/e2e/site_media_plan.json`.
- `marrow bench-ab [--run|--dry-run|--list-arms|--check-idle|--summarize|--init-receipt] [opts]`: runs the 3-machine A/B performance parity suite.
- `marrow bench-all [--dry-run] [--out-dir <d>] [opts]`: runs the cross-platform benchmark harness and validates `tests/bench/receipts/`.
- `marrow prop [--seed <N|0xHEX>] [--cases <N>] [--json]`: runs deterministic SplitMix64 property-based suites across pure-Blood packages (default seed `0x6D6172726F77`, default `100` cases per suite).
- `marrow snapshot --actual <dir> --golden <dir> [--diff-dir <dir>] [--update] [--max-mae <f64>] [--json]`: compares captured PNG directories against golden baselines and emits 5x diff PNGs on mismatch.
- `marrow diff-png <a.png> <b.png> [--crop x,y,w,h] [--diff-out <diff.png>] [--max-mae <0..1>] [--json]`: compares two PNG files directly with optional integer crop.
- `marrow check [workspace-root] [--blood] [--strict-wiring] [--json]`: verifies the strict package dependency DAG and optional strict-wiring rules.
- `marrow arena-init --version <V> --game-dir <d>`: creates a deterministic superflat arena world for headless runs.
- `marrow capture-docs [--slug <s>] [--out <d>] [--list]`: captures docs DemoStage media and encodes web assets.
- `marrow encode-web <in> -o <out.webp|out.webm>`: encodes PNG/MP4/MVID inputs with Pareto WebP/VP9 flags.

## 1:1 Upstream Pixel-Diff Parity (`marrow mod-parity`)

`marrow mod-parity` checks Marrow frames against upstream NeoForge (`1.21.1`) or vanilla golden baselines listed in `tests/e2e/parity_cases.json` (seed `0x6D6172726F77`, `1280x720`, `guiScale: 2`, `time: 6000`, `weather: clear`, `ALSOFT_DRIVERS=null`).

Default tolerances are strict:

- Full frame: `max_mae_full = 0.002` (normalized RGBA MAE, `0.2%`)
- Exact GUI/model crop: `max_mae_crop = 0.001` (`0.1%`; `0.002` for 3D `laser_node_3d` angles)
- Changed pixels: `max_changed_pixel_pct = 0.5%`

Common commands:

```sh
marrow mod-parity --list
marrow mod-parity --self-test
marrow mod-parity --check-missing %TEMP%\opencode\parity-ref
marrow mod-parity --compare %TEMP%\opencode\parity-ref %TEMP%\opencode\parity-marrow --out-report %TEMP%\opencode\parity-report.json --strict
marrow diff-png ref.png actual.png --crop 272,140,544,404 --json
```

`marrow mod-parity` runs full-frame and cropped PNG diffing natively in pure Blood using the same `marrow` image diff engine as `marrow diff-png --crop x,y,w,h --json` (use `marrow snapshot` for directory-level golden checks). Exit code is `0` only when every selected case is `PASS`, `1` on `FAIL` (or missing frames without `--strict`), and `2` on invalid arguments or missing frames under `--strict`.

### Capturing Upstream Reference Frames

Capture upstream NeoForge screenshots into an isolated, untracked temp folder (for example `%TEMP%\opencode\parity-ref\<id>.png`). Never commit upstream reference PNGs to the repository, and keep PrismLauncher profiles read-only. Match `parity_cases.json` `defaults.options` (`1280x720`, `guiScale:2`, `renderClouds:false`, `bobView:false`, `fov:70`, `soundCategory_master:0.0`), launch with `ALSOFT_DRIVERS=null`, teleport to each case's `(x, y, z, yaw, pitch)` in player-feet coordinates, and save `<id>.png` (or `<mod>/<id>.png`).

## Safety & Isolation

- `PrismLauncher` is strictly read-only; each Minecraft version boots inside an isolated temp `--gameDir` under `%TEMP%\opencode\marrow-e2e-<ver>\`.
- Every `blood test` run uses a private `--db` path under temp.
- `NativeE2eTest.java` loads `marrow.dll` inside `Arena.global()` and never unloads it on Windows.
