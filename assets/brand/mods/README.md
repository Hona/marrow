# Marrow Core Mod Icons (Generated)

Deterministic, freestanding `256x256` 3D isometric PNG and SVG icons for the 8 core `MarrowMC` mods, rendered with `marrow logo` on a transparent background with a grounded directional shadow (`--backdrop none`).

Every file is byte-for-byte reproducible from the commands below. Add `--backdrop gradient` to any command for a Modrinth-style OKLab gradient tile with `0px` corners and a `2px` pixel bevel (or pass `--json` for the full resolved `rerun_cmd`).

| Mod | Symbol | Palette | Backdrop | Files |
| --- | --- | --- | --- | --- |
| `bloodstream` | `prism` | `crimson-laser` | `none` | `bloodstream.png`, `bloodstream.svg` |
| `echo` | `lectern` | `violet-prism` | `none` | `echo.png`, `echo.svg` |
| `enderio` | `conduit` | `emerald-ender` | `none` | `enderio.png`, `enderio.svg` |
| `jei` | `book` | `amber-forge` | `none` | `jei.png`, `jei.svg` |
| `laserio` | `laser` | `copper-ember` | `none` | `laserio.png`, `laserio.svg` |
| `mekanism` | `gear` | `slate-steel` | `none` | `mekanism.png`, `mekanism.svg` |
| `refinedstorage` | `grid` | `azure-grid` | `none` | `refinedstorage.png`, `refinedstorage.svg` |
| `vessel` | `turbine` | `obsidian-cyan` | `none` | `vessel.png`, `vessel.svg` |

## Regenerate

```sh
marrow logo --name bloodstream --symbol prism --palette crimson-laser --size 256 -o assets/brand/mods/bloodstream.png
marrow logo --name bloodstream --symbol prism --palette crimson-laser --size 256 -o assets/brand/mods/bloodstream.svg

marrow logo --name echo --symbol lectern --palette violet-prism --size 256 -o assets/brand/mods/echo.png
marrow logo --name echo --symbol lectern --palette violet-prism --size 256 -o assets/brand/mods/echo.svg

marrow logo --name enderio --symbol conduit --palette emerald-ender --size 256 -o assets/brand/mods/enderio.png
marrow logo --name enderio --symbol conduit --palette emerald-ender --size 256 -o assets/brand/mods/enderio.svg

marrow logo --name jei --symbol book --palette amber-forge --size 256 -o assets/brand/mods/jei.png
marrow logo --name jei --symbol book --palette amber-forge --size 256 -o assets/brand/mods/jei.svg

marrow logo --name laserio --symbol laser --palette copper-ember --size 256 -o assets/brand/mods/laserio.png
marrow logo --name laserio --symbol laser --palette copper-ember --size 256 -o assets/brand/mods/laserio.svg

marrow logo --name mekanism --symbol gear --palette slate-steel --size 256 -o assets/brand/mods/mekanism.png
marrow logo --name mekanism --symbol gear --palette slate-steel --size 256 -o assets/brand/mods/mekanism.svg

marrow logo --name refinedstorage --symbol grid --palette azure-grid --size 256 -o assets/brand/mods/refinedstorage.png
marrow logo --name refinedstorage --symbol grid --palette azure-grid --size 256 -o assets/brand/mods/refinedstorage.svg

marrow logo --name vessel --symbol turbine --palette obsidian-cyan --size 256 -o assets/brand/mods/vessel.png
marrow logo --name vessel --symbol turbine --palette obsidian-cyan --size 256 -o assets/brand/mods/vessel.svg
```

To render a clean, box-free contact sheet with `marrow` and all 8 core mods (including `48x48` and `32x32` launcher-scale rows):

```sh
marrow logo --sheet-core --size 256 -o marrow-logo-sheet.png
marrow logo --sheet-core --backdrop gradient --size 256 -o marrow-logo-tiles.png
```