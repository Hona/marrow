---
title: Biomes & ores
description: Generate an Emberite ore vein and biome height curve using Xoroshiro128pp, PerlinNoise, and DensityGraph, verify BLAKE3 determinism, and snapshot a cross-section.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

> [!WARNING] Staged worldgen hooks are SimHost-only on 26.4.1
> The live `26.4.1` host dispatches `.ChunkGen` once per newly generated chunk and exposes the server world seed through `marrow.Core.rng_seed()`. The staged worker hooks (`.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, and `.ChunkDecorate`) still run in `SimHost` only, so `marrow fuse` and `marrow check` emit a non-fatal warning when a mod declares them for `26.4.1`.

**Goal:** Add the **Emberite** ore vein and a rolling **Cinder Flats** biome height curve using `marrow/noise`. Every generator in `marrow/noise` is strictly deterministic and iterative (zero recursion), so the same seed produces the exact same blocks bit-for-bit on Windows, macOS, and Linux.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Add `.Gen` to `caps` and `.ChunkGen` to `hooks` (plus `.WorldRead` / `.WorldWrite` to read and place blocks on `26.4.1`)
  - `package.blood` Add `Dep { name: "noise", caps: [] }`
  - `worldgen.blood` Height curve, `DensityGraph`, and Emberite placement
:::

## 2. Write the height curve and ore check {#code}

Seed `noise.Xoroshiro128pp` from `marrow.Core.rng_seed()` (or a fixed `u64` seed in offline tests) for terrain. Evaluate a flat `DensityGraph` with a caller-owned scratch array for 3D ore pockets, with zero heap allocations per chunk. On the live `26.4.1` host, `.ChunkGen` runs on the server thread once each newly generated chunk is promoted, with `marrow.Core.rng_seed()` set to the level seed.

```blood title=ember/worldgen.blood
namespace ember

/// Numeric block ID used for Emberite ore in offline `noise` and `SimHost` tests.
pub const BLOCK_EMBERITE_ORE: u16 = 401u16
/// Density threshold (lower = larger, more frequent veins).
pub const VEIN_THRESHOLD: f64 = 0.62f64

/// Computes a deterministic surface height using `Xoroshiro128pp` + `PerlinNoise`.
pub fn cinder_height(seed: u64, wx: i32, wz: i32) -> i32 {
    let rng = noise.Xoroshiro128pp.from_seed(seed)
    let perlin = noise.PerlinNoise.new(mut rng)
    let n = perlin.sample2(wx.to_f64() * 0.008f64, wz.to_f64() * 0.008f64)
    66i32 + (n * 18.0f64).to_i32()
}

/// Builds a flat iterative 3D `DensityGraph` for Emberite ore veins (y = -48..24).
pub fn make_vein_graph(seed: u64) -> noise.DensityGraph {
    let g = noise.DensityGraph.new()
    let field = noise.NormalNoise.from_seed(seed ^ 0x454D_4252u64, -5i32, [1.0f64, 0.5f64])
    let nid = g.add_noise(move field)
    let n3 = g.op_noise3d(nid, 1.0f64, 1.0f64)
    let band = g.op_y_grad(-48.0f64, 24.0f64, 0.25f64, -0.25f64)
    let root = g.op_add(n3, band)
    g.set_root(root)
    g
}

/// Returns `true` when world block `(x, y, z)` should contain Emberite ore.
pub fn is_emberite(g: noise.DensityGraph, x: i32, y: i32, z: i32) -> bool {
    if y < -48i32 || y > 24i32 {
        return false
    }
    let scratch: [f64; 8] = [0.0f64; 8]
    g.eval_point(x.to_f64(), y.to_f64(), z.to_f64(), mut scratch) > VEIN_THRESHOLD
}
```

:::details Show 6D BiomeIndex registration & determinism test
```blood title=ember/worldgen_tests.blood
namespace ember

/// Registers the warm, dry Cinder Flats biome in a 6D `noise.BiomeIndex`.
pub fn register_biome() -> noise.BiomeIndex {
    let idx = noise.BiomeIndex.new(0u16)
    let span = noise.ClimateSpan.from_f64(-1.0f64, 1.0f64)
    let range = noise.ClimateRange {
        temp: noise.ClimateSpan.from_f64(0.55f64, 1.0f64)
        humid: noise.ClimateSpan.from_f64(-1.0f64, -0.2f64)
        cont: span, erosion: span, depth: span, weird: span
        offset: 0i32
    }
    idx.add(range, 77u16)
    idx
}

test "vein graph matches bit-for-bit across two independent runs" {
    let a = make_vein_graph(0x6D6172726F77u64)
    let b = make_vein_graph(0x6D6172726F77u64)
    let x: i32 = 0i32
    while x < 16i32 {
        assert is_emberite(a, x, -12i32, x) == is_emberite(b, x, -12i32, x)
        x += 1i32
    }
}
```
:::

## 3. Verify bit-for-bit determinism and slice a chunk {#verify}

Run your determinism test, verify the fused pack's BLAKE3-256 digest matches across two clean `marrow fuse` runs, then carve a headless cross-section at `y = -48..24` and compare `VEIN_THRESHOLD = 0.62` against a richer `0.48`.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o run1.clot && marrow fuse --compile ember -o run2.clot
marrow inspect run1.clot --json
marrow inspect run2.clot --json

# Carve a clean slice headlessly and snapshot it
marrow drive act '{"type":"cmd","text":"/fill 0 -48 0 15 24 0 minecraft:air"}'
marrow drive look 0 0
marrow drive shot --stage final -o ore-slice-062.png
```

:::compare
![Before · threshold 0.62](/media/docs/first-worldgen-compare-before.webp)

![After · threshold 0.48](/media/docs/first-worldgen-compare-after.webp)
:::

Same chunk seed and slice. Lowering VEIN_THRESHOLD grows the same ore pockets.
