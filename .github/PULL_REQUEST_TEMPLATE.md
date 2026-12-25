## Summary

<!-- 1-3 plain sentences focused on the user/product outcome: what changed and why it matters. -->

## Related issues

<!-- Use `Closes #123` to close on merge, or `Refs #123` for partial/related work. -->
<!-- Avoid writing "does not close #123" because GitHub still treats `close #123` as a closing keyword. -->
- Refs #

## Type and impact

- [ ] Bug fix
- [ ] Feature / SDK addition
- [ ] Performance
- [ ] Docs / site (`marrowmc.com`)
- [ ] Refactor / build / CI / chore

- **ABI / SDK schema change:** None / `SDK_SCHEMA_HASH` / `ABI_SCHEMA_HASH`
- **New capability or service:** None / `<name>`
- **Public API or CLI changed (`site/` updated?):** No / Yes (updated) / N/A

## What changed

- 

## Evidence (real output or before/after)

<!--
  - UI, visual, shader, or host-hook changes: attach before/after screenshots or video from the REAL running app (never HTML/SVG mockups).
  - CLI, backend, or perf changes: paste real command output or a measured before/after table (never fabricated numbers).
-->

## Environment and checks run

<!-- List ONLY checks you actually ran, with exact pass/fail/skipped status. Never claim a check passed if it did not run. -->
- **Base commit:**
- **OS / arch:**
- **Blood / JDK:**

| Check / command | Result |
| --- | --- |
| | |

## Checklist

- [ ] Targets standalone vanilla Minecraft `26.4.1` (no other mod loaders, no silent fallbacks, no stubs).
- [ ] Added or updated tests for the change (and `///` doc comments directly above every new `pub` item).
- [ ] No em dashes, no hardcoded local user paths, no tokens/secrets, and no AI model IDs or codenames.
- [ ] If importing upstream code or assets into `MarrowMC/marrow` or a `MarrowMC`-maintained unofficial port: verified permissive license (`MIT`, `BSD-2-Clause`, `BSD-3-Clause`, `Apache-2.0`, `CC0-1.0`, `Unlicense`), checked for nested non-permissive assets, preserved `LICENSE` and copyright notices, credited original authors, and labeled as an unofficial port. (Community mods published from their own repo to `MarrowMC/registry` follow [`ALLOWED_LICENSES`](https://github.com/MarrowMC/registry#allowed-licenses).)
