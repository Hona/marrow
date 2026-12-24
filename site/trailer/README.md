# Marrow Scriptable Launch Trailer

Every shot is a declarative `marrow record` scenario JSON under `shots/`.
`manifest.json` defines shot order, chapters, synced captions, and the web encoding ladder.

See `site/docs/specs/LANDING_PAGE_AND_TRAILER_PLAN.md` for the full plan, shot list, and VO draft.

## Commands

Run from the repo root (or drop `--cwd site` inside `site/`):

```powershell
bun run --cwd site trailer:validate
bun run --cwd site trailer -- --dry-run
bun run --cwd site trailer -- --control <path-to-control.json>
bun run --cwd site trailer -- --control <path-to-control.json> --only 03-laserio-closeup --force
bun run --cwd site trailer:edit
bun run --cwd site trailer:social
```

## Rules

- Always shaders on (`shaders_on: true` is enforced by `--validate`).
- Never commit `.cache/` or third-party shaderpack `.zip` files.
- Use `minecraft:barrel` or mod storage blocks instead of `minecraft:chest` (vanilla renders gift boxes Dec 24 to Dec 26).
- Launch headless Minecraft silently (`ALSOFT_DRIVERS=null`, or `wave` + `ALSOFT_WAVE_OUT` for SFX) with `javaw.exe` and `-Dmarrow.headless=true`.
- Keep all copy free of em dashes.
