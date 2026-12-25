# Contributing to Marrow

Thanks for helping build Marrow. **Filing a clear issue is the best way to contribute** (we triage and fix valid issues quickly). Pull requests are welcome too. This guide covers both humans using the GitHub web UI and coding agents using the `gh` CLI.

Not sure which repository owns a bug, PR, or shared helper? Check the [MarrowMC ecosystem and repository boundaries guide](https://github.com/MarrowMC/.github/blob/main/profile/README.md) (also shown on [github.com/MarrowMC](https://github.com/MarrowMC)).

## Scope and rules

- **Standalone vanilla only:** Marrow targets unmodified vanilla **Minecraft `26.4.1`** (JDK 25, FFM). Do not add hooks or shims for Forge, NeoForge, Fabric, Quilt, Sodium, Iris, Mixin, or ASM.
- **Blood-first:** Tooling, tests, and CLI features live in Blood (`marrow` CLI and workspace packages). Keep JS/TS inside `site/`.
- **No silent fallbacks or stubs:** Fail loudly on unsupported or denied paths.
- **Upstream imports into `MarrowMC` (permissive only):** When importing upstream code or assets into `MarrowMC/marrow` or a `MarrowMC`-maintained unofficial port, use only verified `MIT`, `BSD-2-Clause`, `BSD-3-Clause`, `Apache-2.0`, `CC0-1.0`, or `Unlicense` repos after checking for nested non-permissive assets. Keep `LICENSE` files and copyright notices, credit the original authors, and label ports as unofficial.
- **Publishing your own mod to `MarrowMC/registry`:** Your own mod (or a permitted community port in your own repo) may use any of the 17 exact identifiers in `ALLOWED_LICENSES` in [`MarrowMC/registry/scripts/validate.ts`](https://github.com/MarrowMC/registry/blob/main/scripts/validate.ts): `MIT`, `Apache-2.0`, `BSD-2-Clause`, `BSD-3-Clause`, `CC0-1.0`, `Unlicense`, `ISC`, `Zlib`, `MPL-2.0`, `LGPL-3.0-only`, `LGPL-3.0-or-later`, `GPL-3.0-only`, `GPL-3.0-or-later`, `CC-BY-NC-SA-4.0`, `MIT / CC0-1.0`, `MIT OR Apache-2.0`, or `MIT AND CC0-1.0`. Use the exact SPDX ID (for example `LGPL-3.0-only` or `LGPL-3.0-or-later`, not bare `LGPL-3.0`, and `CC-BY-NC-SA-4.0`, not `CC BY-NC-SA 4.0`), and include `LICENSE` (plus `NOTICE` or `COPYING` if applicable; `marrow pack` ships them since `v0.3.7`, `#560`). Publish copyleft (`MPL-2.0`, `LGPL-3.0-*`, `GPL-3.0-*`) and `CC-BY-NC-SA-4.0` mods from your own repo. `CC-BY-NC-SA-4.0` is strictly community-only and non-commercial (`official: false`, outside `github.com/MarrowMC/*`, excluded from `official: true` packs, no commercial or monetized distribution); preserve `LICENSE`, credit the original author, indicate changes (label ports as unofficial), and keep ShareAlike `CC-BY-NC-SA-4.0`. Mods are submitted as source-only `.marrow` archives and compiled by registry CI into their own standalone `.clot`, not statically linked into Marrow itself. This states repository policy, not legal advice.
- **Public-text hygiene:** Plain, short prose. No em dashes (U+2014), no hardcoded local user paths, no tokens or secrets (never paste `.marrow/control.json`), and no AI model IDs or codenames.
- **Security bugs:** Report privately at https://github.com/MarrowMC/marrow/security/advisories/new instead of opening a public issue.

## Collect environment and hardware info

Run the snippet for your OS and paste the result into bug or performance reports. **Redact your username, private paths, and any tokens before posting.**

### Windows (PowerShell)

```powershell
"marrow: $(marrow --version 2>&1)"
"git:    $(git rev-parse --short HEAD 2>$null)"
"blood:  $(blood --version 2>&1)"
"java:   $((java -version 2>&1 | Select-Object -First 1))"
"os:     $((Get-CimInstance Win32_OperatingSystem).Caption) $((Get-CimInstance Win32_OperatingSystem).Version) $env:PROCESSOR_ARCHITECTURE"
"cpu:    $((Get-CimInstance Win32_Processor | Select-Object -First 1).Name)"
"gpu:    $((Get-CimInstance Win32_VideoController | ForEach-Object { "$($_.Name) (driver $($_.DriverVersion))" }) -join '; ')"
"ram:    $([math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB, 1)) GiB"
marrow doctor --json
```

### macOS

```sh
echo "marrow: $(marrow --version 2>&1)"
echo "git:    $(git rev-parse --short HEAD 2>/dev/null)"
echo "blood:  $(blood --version 2>&1)"
echo "java:   $(java -version 2>&1 | head -n1)"
echo "os:     $(sw_vers -productName) $(sw_vers -productVersion) $(uname -m)"
echo "cpu:    $(sysctl -n machdep.cpu.brand_string)"
system_profiler SPDisplaysDataType | grep -E "Chipset Model|Metal Support|Resolution"
echo "ram:    $(( $(sysctl -n hw.memsize) / 1073741824 )) GiB"
marrow doctor --json
```

### Linux

```sh
echo "marrow: $(marrow --version 2>&1)"
echo "git:    $(git rev-parse --short HEAD 2>/dev/null)"
echo "blood:  $(blood --version 2>&1)"
echo "java:   $(java -version 2>&1 | head -n1)"
echo "os:     $(. /etc/os-release && echo "$PRETTY_NAME") $(uname -r) $(uname -m) session=${XDG_SESSION_TYPE:-unknown}"
echo "cpu:    $(lscpu | awk -F: '/Model name/{gsub(/^ +/,"",$2); print $2; exit}')"
echo "gpu:    $(lspci 2>/dev/null | grep -iE 'vga|3d|display' | tr '\n' ';')"
echo "ram:    $(free -h | awk '/^Mem:/{print $2}')"
marrow doctor --json
```

## Filing issues and PRs with `gh` (and coding agents)

`gh issue create` and `gh pr create` bypass GitHub's web-UI form validation. When submitting from the CLI or an agent, follow the templates directly so every report stays consistent:

1. **Pick the matching template** in `.github/ISSUE_TEMPLATE/`:
   - `01-bug-report.yml` -> labels `bug,needs-triage`, title prefix `[bug] `
   - `02-feature-request.yml` -> labels `enhancement,needs-triage`, title prefix `[feat] `
   - `03-performance.yml` -> labels `performance,needs-triage`, title prefix `[perf] `
   - `04-docs.yml` -> labels `documentation,needs-triage`, title prefix `[docs] `
   - `05-other.yml` -> label `needs-triage`, title prefix `[other] `
2. **Copy every field's `label` as a `### <label>` heading** in the same order, and fill in every required field (write `N/A` with a brief reason if something truly cannot be collected).
3. **Be honest about verification:** Set `Verification status` accurately (`Reproduced live on Minecraft 26.4.1`, `Reproduced via CLI or unit test`, or `Found by reading source or bytecode only`). Never fabricate logs, command output, benchmark numbers, or test results.
4. **Always pass `--body-file`** (not inline `--body`) so shells like PowerShell do not strip backticks or expand `$variables`:

```sh
gh issue create --repo MarrowMC/marrow \
  --title "[bug] Short summary" \
  --label "bug,needs-triage" \
  --body-file issue.md
```

5. **For pull requests**, follow `.github/PULL_REQUEST_TEMPLATE.md`:
   - Lead with the user-facing outcome, not internal plumbing.
   - Include real before/after screenshots or video for UI, visual, shader, or host-hook changes (never mockups), or real CLI output / measured tables for backend and perf work.
   - Use `Closes #N` to close an issue or `Refs #N` for partial work (avoid `does not close #N`, which still triggers GitHub auto-close).
   - List only checks you actually ran, with their real result.

```sh
gh pr create --repo MarrowMC/marrow \
  --base main \
  --title "fix(scope): short summary" \
  --body-file pr.md
```

## Common local checks

- `marrow check . --strict-wiring` (package DAG and wiring)
- `marrow docs --verify` (doc code blocks and links)
- `marrow abi-gen --check` (when touching `packages/core/wire/sdk_schema.blood` or `abi_schema.blood`)
- `blood test <pkg>` (pass a unique `--db <temp-path>` on concurrent runs)
- `host/src/build-core.ps1` or `host/src/build-core.sh` (JDK 25 host JARs and tests)

For full repository architecture and coding rules, read [AGENTS.md](AGENTS.md).
