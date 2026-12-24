# Marrow Core Mod Icons (Generated)

Temporary, deterministic `256x256` PNG and SVG icons for the 8 core `MarrowMC` mods, generated with `marrow logo` in the Marrow beveled 3D hexagon family.

Every file is byte-for-byte reproducible from the commands below. Tweak any single flag (or pass `--json` for the full resolved `rerun_cmd`) to iterate.

| Mod | Symbol | Palette | Plate | Pattern | Files |
| --- | --- | --- | --- | --- | --- |
| `bloodstream` | `drop` | `crimson-laser` | `facet` | `radial` | `bloodstream.png`, `bloodstream.svg` |
| `echo` | `wave` | `violet-prism` | `recessed` | `scanlines` | `echo.png`, `echo.svg` |
| `enderio` | `conduit` | `emerald-ender` | `riveted` | `grid` | `enderio.png`, `enderio.svg` |
| `jei` | `book` | `amber-forge` | `recessed` | `dots` | `jei.png`, `jei.svg` |
| `laserio` | `laser` | `copper-ember` | `double` | `grid` | `laserio.png`, `laserio.svg` |
| `mekanism` | `gear` | `slate-steel` | `riveted` | `stripes` | `mekanism.png`, `mekanism.svg` |
| `refinedstorage` | `grid` | `cobalt-grid` | `double` | `grid` | `refinedstorage.png`, `refinedstorage.svg` |
| `vessel` | `bolt` | `obsidian-cyan` | `bevel` | `chevron` | `vessel.png`, `vessel.svg` |

## Regenerate

```sh
marrow logo --name bloodstream --symbol drop --palette crimson-laser --plate facet --pattern radial --tilt 0 --depth 72 --size 256 -o assets/brand/mods/bloodstream.png
marrow logo --name bloodstream --symbol drop --palette crimson-laser --plate facet --pattern radial --tilt 0 --depth 72 --size 256 -o assets/brand/mods/bloodstream.svg

marrow logo --name echo --symbol wave --palette violet-prism --plate recessed --pattern scanlines --tilt 0 --depth 70 --size 256 -o assets/brand/mods/echo.png
marrow logo --name echo --symbol wave --palette violet-prism --plate recessed --pattern scanlines --tilt 0 --depth 70 --size 256 -o assets/brand/mods/echo.svg

marrow logo --name enderio --symbol conduit --palette emerald-ender --plate riveted --pattern grid --tilt 0 --depth 72 --size 256 -o assets/brand/mods/enderio.png
marrow logo --name enderio --symbol conduit --palette emerald-ender --plate riveted --pattern grid --tilt 0 --depth 72 --size 256 -o assets/brand/mods/enderio.svg

marrow logo --name jei --symbol book --palette amber-forge --plate recessed --pattern dots --tilt -5 --depth 70 --size 256 -o assets/brand/mods/jei.png
marrow logo --name jei --symbol book --palette amber-forge --plate recessed --pattern dots --tilt -5 --depth 70 --size 256 -o assets/brand/mods/jei.svg

marrow logo --name laserio --symbol laser --palette copper-ember --plate double --pattern grid --tilt 0 --depth 72 --size 256 -o assets/brand/mods/laserio.png
marrow logo --name laserio --symbol laser --palette copper-ember --plate double --pattern grid --tilt 0 --depth 72 --size 256 -o assets/brand/mods/laserio.svg

marrow logo --name mekanism --symbol gear --palette slate-steel --plate riveted --pattern stripes --tilt 8 --depth 78 --size 256 -o assets/brand/mods/mekanism.png
marrow logo --name mekanism --symbol gear --palette slate-steel --plate riveted --pattern stripes --tilt 8 --depth 78 --size 256 -o assets/brand/mods/mekanism.svg

marrow logo --name refinedstorage --symbol grid --palette cobalt-grid --plate double --pattern grid --tilt -4 --depth 70 --size 256 -o assets/brand/mods/refinedstorage.png
marrow logo --name refinedstorage --symbol grid --palette cobalt-grid --plate double --pattern grid --tilt -4 --depth 70 --size 256 -o assets/brand/mods/refinedstorage.svg

marrow logo --name vessel --symbol bolt --palette obsidian-cyan --plate bevel --pattern chevron --tilt 4 --depth 76 --size 256 -o assets/brand/mods/vessel.png
marrow logo --name vessel --symbol bolt --palette obsidian-cyan --plate bevel --pattern chevron --tilt 4 --depth 76 --size 256 -o assets/brand/mods/vessel.svg
```

To render a labeled contact sheet with `marrow` and all 8 core mods (including a `48x48` launcher-scale strip):

```sh
marrow logo --sheet-core --size 256 -o marrow-logo-sheet.png
```