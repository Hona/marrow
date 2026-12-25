# Marrow Core Mod Icons (Generated)

Deterministic `256x256` flat-relief PNG and SVG icons for the 8 core `MarrowMC` mods, rendered with `marrow logo` on a transparent background (warm bone raised marks with recessed mineral inlays on a rounded hex badge).

Every file is byte-for-byte reproducible from the commands below. Pass `--shape tile` for a rounded square badge, `--shape none` for a freestanding mark, or `--json` for the full resolved `rerun_cmd`.

| Mod | Symbol | Palette | Shape | Files |
| --- | --- | --- | --- | --- |
| `bloodstream` | `prism` | `marrow` | `hex` | `bloodstream.png`, `bloodstream.svg` |
| `echo` | `ring` | `amethyst` | `hex` | `echo.png`, `echo.svg` |
| `enderio` | `conduit` | `moss` | `hex` | `enderio.png`, `enderio.svg` |
| `jei` | `book` | `ochre` | `hex` | `jei.png`, `jei.svg` |
| `laserio` | `beam` | `copper` | `hex` | `laserio.png`, `laserio.svg` |
| `mekanism` | `gear` | `iron` | `hex` | `mekanism.png`, `mekanism.svg` |
| `refinedstorage` | `grid` | `slate` | `hex` | `refinedstorage.png`, `refinedstorage.svg` |
| `vessel` | `turbine` | `verdigris` | `hex` | `vessel.png`, `vessel.svg` |

## Regenerate

```sh
marrow logo --name bloodstream --symbol prism --palette marrow --size 256 -o assets/brand/mods/bloodstream.png
marrow logo --name bloodstream --symbol prism --palette marrow --size 256 -o assets/brand/mods/bloodstream.svg

marrow logo --name echo --symbol ring --palette amethyst --size 256 -o assets/brand/mods/echo.png
marrow logo --name echo --symbol ring --palette amethyst --size 256 -o assets/brand/mods/echo.svg

marrow logo --name enderio --symbol conduit --palette moss --size 256 -o assets/brand/mods/enderio.png
marrow logo --name enderio --symbol conduit --palette moss --size 256 -o assets/brand/mods/enderio.svg

marrow logo --name jei --symbol book --palette ochre --size 256 -o assets/brand/mods/jei.png
marrow logo --name jei --symbol book --palette ochre --size 256 -o assets/brand/mods/jei.svg

marrow logo --name laserio --symbol beam --palette copper --size 256 -o assets/brand/mods/laserio.png
marrow logo --name laserio --symbol beam --palette copper --size 256 -o assets/brand/mods/laserio.svg

marrow logo --name mekanism --symbol gear --palette iron --size 256 -o assets/brand/mods/mekanism.png
marrow logo --name mekanism --symbol gear --palette iron --size 256 -o assets/brand/mods/mekanism.svg

marrow logo --name refinedstorage --symbol grid --palette slate --size 256 -o assets/brand/mods/refinedstorage.png
marrow logo --name refinedstorage --symbol grid --palette slate --size 256 -o assets/brand/mods/refinedstorage.svg

marrow logo --name vessel --symbol turbine --palette verdigris --size 256 -o assets/brand/mods/vessel.png
marrow logo --name vessel --symbol turbine --palette verdigris --size 256 -o assets/brand/mods/vessel.svg
```

To render a dark-canvas contact sheet with `marrow` and all 8 core mods (including `48px` and `32px` preview rows):

```sh
marrow logo --sheet marrow,bloodstream,echo,enderio,jei,laserio,mekanism,refinedstorage,vessel --size 256 -o marrow-logo-sheet.png
```
