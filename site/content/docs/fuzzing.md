---
title: Conservation fuzzing
description: Catch item dupes, voids, stack-cap overflows, and lost metadata in compiled .clot mods using marrow fuzz and marrow prop.
---

`marrow fuzz` tests compiled `.clot` archives for item conservation bugs without launching Minecraft. It loads the real Marrow runtime library inside isolated worker subprocesses, auto-discovers GUI blocks from `MCNT`, executes seeded container and block-break sequences with optional fault injection, shrinks any failure with 3-pass `ddmin`, and re-verifies every `repro.json` in a fresh cold worker.

## Quick start {#quick-start}

```sh title=Terminal
# Verify the fuzzer itself against synthetic buggy fixtures
marrow fuzz --self-test --json

# Fuzz one compiled .clot with fault injection and save minimized repros
marrow fuzz --clot pack.clot --runs 200 --steps 100 --fault-rate 0.1 --out-repro ./repros --json

# Fuzz two mods together (for example a recipe viewer and a machine mod)
marrow fuzz --clot jei.clot --clot machines.clot --runs 100 --steps 60

# Replay a saved .clot repro in a fresh cold worker (--clot is required)
marrow fuzz --replay ./repros/repro.json --clot pack.clot --json
```

## Flags {#flags}

| Flag | Default | Purpose |
|---|---|---|
| `--clot <path>` | required (except `--self-test` and `self-test:*` repros) | Compiled `.clot` archive to mount (repeatable). Required for all `.clot` `--replay` runs. |
| `--dll <path>` | auto-resolved | Runtime shared library (`MARROW_LIB`, `MARROW_DLL`, sibling/`lib`, or cwd). |
| `--seed <N\|0xHEX>` | `0x6D6172726F77` | 64-bit SplitMix64 root seed. |
| `--runs <N>` | `100` | Number of episodes to run. |
| `--steps <N>` | `60` | Actions per episode. |
| `--fault-rate <0.0..1.0>` | `0.0` | Per-step probability of ring-headroom and `marrow.ctl.fuzz_fault` injection. |
| `--blocks <id1,id2,...>` | all GUI blocks | Restrict to specific block IDs (alias: `--block`, repeatable). |
| `--oracle <auto\|strict\|no-dupe>` | `auto` | Conservation oracle strictness mode. |
| `--no-shrink` | off | Skip 3-pass `ddmin` shrinking on violations. |
| `--replay <repro.json>` | none | Replay a saved repro in a fresh cold worker. |
| `--out-repro <dir\|file.json>` | none | Write minimized `repro.json` files (alias: `--out-dir`). |
| `--max-episodes-per-proc <N>` | `500` | Recycle the worker subprocess every `N` episodes. |
| `--timeout-ms <N>` | `60000` | Per-worker timeout in ms (or `--timeout-sec <N>`). |
| `--self-test` | off | Run synthetic buggy-mod detection, shrink, and replay checks. |
| `--json` | off | Emit a compact RFC 8259 JSON report. |

## Oracle modes and violations {#oracles}

| Mode | Behavior |
|---|---|
| `auto` | Strict equality on spill-on-break blocks. Unrecovered stateful container drops are recorded as non-failing `retained_unrecovered`. Credits verified once-per-player first-join grants (1x mod-owned `TBL_ITEM`, 0x on empty-inventory rejoin and save/reload). |
| `strict` | Strict equality on every block and join. Unrecovered stateful container drops fail as `void`, and first-join starter grants fail as `dupe`. |
| `no-dupe` | Fails only on `dupe`, `over_max_stack`, surplus `self_drop_mismatch`, `trap`, or `timeout` (excluding verified once-per-player first-join grants). |

Reported violation `kind` values are `dupe`, `void`, `meta_loss`, `over_max_stack`, `self_drop_mismatch`, `retained_unrecovered`, `trap`, and `timeout`.

## Reproducing failures (`repro.json`) {#replay}

When a run finds a violation, `marrow fuzz` shrinks the action list across 3 `ddmin` passes and writes a deterministic `repro.json` containing `schema`, `clot_blake3`, `mc`, `blocks`, `initial_inv`, `steps` (including each step's injected `fault`), and `expected_violation`.

Replay it against the original or fixed `.clot` with `--replay` (pass at least one `--clot` for every `.clot` repro; only synthetic `self-test:*` repros omit `--clot`):

```sh title=Terminal
marrow fuzz --replay repro.json --clot fixed.clot --json
```

Between episodes, the worker resets state with `HOOK_WORLD_LOAD` on a fresh empty world directory, which also catches cross-world state leaks. Because Blood native libraries stay mapped until process exit, the supervisor recycles the worker every `--max-episodes-per-proc` episodes, and immediately after any trap, quarantine, crash, or timeout.

## Pure-Blood `storage` property suite {#prop-storage}

For fast checks without compiling a `.clot` or loading the runtime library, run `marrow prop`. It runs all 9 deterministic property suites (`pack`, `manifest`, `image`, `video`, `launcher`, `zip`, `wire`, `text`, and `storage`), totaling `900` checks at the default `100` cases per suite:

```sh title=Terminal
marrow prop --seed 0x6D6172726F77 --cases 100 --json
```

The `storage` suite exercises `storage.fuzz_container_session` directly in memory to verify container click math, stack caps, and `meta_id` preservation. For live Minecraft scenario assertions, see [Scripting, video & MCP](agents.md).
