---
title: Biomes & ores
description: Generate an Emberite ore vein and biome height curve using Xoroshiro128pp, PerlinNoise, and DensityGraph, verify BLAKE3 determinism, and snapshot a cross-section.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

> [!WARNING] Noise, surface, and carve hooks are SimHost-only on 26.4.1
> The live `26.4.1` host dispatches `.ChunkGen` once per newly generated chunk and exposes the server world seed through `marrow.Core.rng_seed()`. `.ChunkDecorate` is dispatched too, usually on a worldgen worker thread, twice per chunk: before and after vanilla decoration (`marrow.chunk_gen_stage` returns `CHUNK_STAGE_RAW_GEN` or `CHUNK_STAGE_TOP_LAYER`). The staged hooks `.ChunkNoise`, `.ChunkSurface`, and `.ChunkCarve` still run in `SimHost` only, so `marrow fuse` and `marrow check` emit a non-fatal warning when a mod declares them for `26.4.1`.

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

## 4. Fixed height and biome grids (`marrow:grid`) {#grid}

For a hand-made world with fixed heights or biomes, use the data-only `marrow:grid` density function instead of nested `minecraft:interval_select` JSON. Put the binary grid (raw or zlib-compressed) under `data/<ns>/marrow_worldgen/<path>` (ending in `.bin`) and reference it from `data/<ns>/worldgen/density_function/*.json` or inline inside `worldgen/noise_settings/`, `worldgen/material_rule/`, `dimension/`, or `worldgen/world_preset/`.

```json title="data/mymod/worldgen/density_function/heights.json"
{
  "type": "marrow:grid",
  "file": "mymod:world/heights.bin",
  "width": 2048,
  "height": 2048,
  "format": "i16_le",
  "compression": "deflate",
  "cell": 4,
  "origin": [-4096, -4096],
  "outside": 0,
  "scale": 1.0,
  "offset": 0.0
}
```

| Field | Required | Default | Rules |
|---|---|---|---|
| `file` | Yes | None | Identifier `<ns>:<path>` ending in `.bin`. Resolves strictly from the mounted pack at `data/<ns>/marrow_worldgen/<path>` (lowercase `[a-z0-9_.-]+` namespace, no `..`, no hidden dot-prefixed segments, no filesystem paths). |
| `width`, `height` | Yes | None | Grid size in cells along X and Z (`1..65536`). Total inflated size `width * height * bytes_per_cell` (and stored file size) must be at most `64 MiB` (`67108864` bytes). |
| `format` | No | `"u8"` | `"u8"` (unsigned 8-bit, `0..255`, 1 byte/cell) or `"i16_le"` (signed little-endian 16-bit, `-32768..32767`, 2 bytes/cell). Unknown values fail closed. |
| `compression` | No | `"none"` | `"none"` (raw bytes) or `"deflate"` (zlib-wrapped DEFLATE, RFC 1950, with Adler-32 checksum and no preset dictionary). Unknown values fail closed. |
| `cell` | No | `1` | Cell side length in blocks (`1..65536`). |
| `origin` | No | `[0, 0]` | Two-integer `[x0, z0]` block coordinate of cell `(0, 0)`. |
| `outside` | No | `0.0` | Finite value returned outside `[x0, x0 + width * cell)` by `[z0, z0 + height * cell)`. Must fit in a finite `float`. |
| `scale`, `offset` | No | `1.0`, `0.0` | Finite doubles applied to in-bounds cells as `(float) (raw * scale + offset)`. Handy for mapping `u8` or `i16_le` values into `multi_noise` `[-1, 1]` parameters or fractional heights. |

- **Layout and sampling:** Cells are stored row by row along Z then X (`z * width + x`). Coordinate lookup uses 64-bit subtraction and floor division, so negative origins and negative block coordinates have no off-by-one at `-1` and cannot overflow `int`.
- **Thread safety and caching:** Each grid is read once when the density function decodes and stored as an immutable byte array, with no mod code and no heap allocations per sample. It declares `AXIS_X | AXIS_Z` (ignores `y`) and precomputes its exact `Interval` range (including `outside`, `scale`, and `offset`), so Minecraft `26.4.1` slices out `y` automatically and caches it cleanly with `minecraft:cache`.
- **Compressed grids (`"compression": "deflate"`):** Use RFC 1950 zlib-wrapped DEFLATE (for example Python `zlib.compress`, Java `new Deflater()`, or Node/Bun `zlib.deflateSync`), keeping the `.bin` extension under `data/<ns>/marrow_worldgen/`. Raw RFC 1951 streams, gzip (RFC 1952), and preset dictionaries are rejected. Because the file is already compressed, it counts only its compressed size toward the 64 MiB per-file and 256 MiB total unpacked `marrow pack` assets limits (128 MiB packed) and will not trigger the `25:1` ZIP DEFLATE ratio cap on large, repetitive maps.
- **Fail-closed loading:** A missing file or a file whose raw (or inflated) byte length does not equal `width * height * bytes_per_cell` fails decoding with an error naming the file, resolved VFS path, expected byte count, and actual byte count or reason. For `"deflate"`, Marrow allocates only the bounded `expected` buffer, rejects truncated streams, streams with even 1 extra inflated byte, trailing bytes after stream end, and bad Adler-32 checksums.
- **Server-only and restart-only:** `DENSITY_FUNCTION_TYPE` is not synced to clients and registers with a stable lifecycle (no extra experimental warning, no new capability, and no ABI/SDK schema change). Like other `data/<ns>/marrow_worldgen/` files, `.bin` grids are restart-only in `marrow dev`.
- **Why raw cells instead of PNG:** Raw `u8` and `i16_le` buffers avoid gamma, color-space, and bit-depth conversion surprises, store signed heights directly (such as `y = -64`), and let Marrow check exact byte size before reading.

## Composable biome regions and surface rules {#biome-regions}

Multiple biome mods can inject Overworld, cave, Nether, or custom-dimension biomes and surface rules without overwriting `data/minecraft/dimension/*.json` or `data/minecraft/worldgen/material_rule/*.json`. Both files are zero-ABI, restart-only, and run on both integrated and dedicated servers before `MinecraftServer.createLevels()`.

### `data/<ns>/marrow_worldgen/biome_regions.json`

- **`add_parameters`:** Appends 6D `Climate.ParameterPoint` entries (`temperature`, `humidity`, `continentalness`, `erosion`, `depth`, `weirdness`, optional `offset` defaulting to `0.0`) to the target dimension's `MultiNoiseBiomeSource`.
- **`regions` and `replacements`:** Composes weighted biome replacements across all loaded mods into a shared per-target-biome pool (alongside `vanilla_weight`, default `100`). A deterministic, world-seed-salted, domain-warped 2D/3D jittered Voronoi cell hash picks vanilla or a winning region (default `cell_size: 512`, `jitter: 0.75`, `warp: 0.35`, optional `cell_height` for 3D cells and `salt`). Targets accept biome IDs, `#ns:tag` biome tags, or `"*"`. Replacements support optional 6D `climate` ranges, `depth`, `y_range`, and `cell_range` (`[min, max]` in `0..1`).
- **Standalone `cell_range` overlays:** A replacement with `cell_range` and no `region` acts as a deterministic cellular mask (for example rare deep-cave biomes at `cell_range: [0.9, 1.0]` and `y_range: [-64, -1]`).
- **Config gating:** Optional `config_key` (`"<mod_id>.<subkey>"`, read from `<gameDir>/config/<mod_id>.bcfg`), `config_default` (default `true`), `invert` (default `false`), `config_weight_key`, `weight_multiplier`, `config_multiplier_key`, `config_multiplier_scale`, and `config_vanilla_weight_key`. Setting an effective weight to `0` disables the entry and omits it from `BiomeSource.possibleBiomes()`.

```json title="data/mymod/marrow_worldgen/biome_regions.json"
{
  "regions": [
    {
      "id": "mymod:forests",
      "dimension": "minecraft:overworld",
      "weight": 100,
      "targets": ["minecraft:forest"],
      "config_weight_key": "mymod.forests_weight"
    }
  ],
  "replacements": [
    {
      "biome": "mymod:amber_forest",
      "region": "mymod:forests",
      "weight": 10,
      "climate": { "temperature": [-0.45, 0.25] },
      "config_key": "mymod.enable_amber_forest"
    }
  ]
}
```

### `data/<ns>/marrow_worldgen/material_rule_additions.json`

Injects `MaterialRule` entries (either a `worldgen/material_rule` registry ID string or an inline rule JSON object) into any `minecraft:worldgen/material_rule` target, including `SequenceRule` targets (`minecraft:overworld/surface`, `minecraft:nether`) and single-rule targets (`minecraft:end`). Entries are sorted deterministically by `(priority ASC, namespace ASC, entry_index ASC)` (default `priority: 100`) and support `position` values `"prepend"` (default), `"after_bedrock"` (after leading `minecraft:bedrock_floor` / `minecraft:bedrock_roof` rules), and `"append"`, plus optional `config_key`, `config_default`, `invert`, and `optional`.

```json title="data/mymod/marrow_worldgen/material_rule_additions.json"
{
  "additions": [
    {
      "target": "minecraft:overworld/surface",
      "position": "prepend",
      "priority": 100,
      "config_key": "mymod.custom_dirts",
      "rule": "mymod:overworld/amber_soil"
    }
  ]
}
```

For headless E2E verification of natural biome and surface-rule generation, set `"world": { "name": "wg", "preset": "normal", "seed": 12345 }` in a `marrow mc-driver` scenario and query `/locate biome`.

## Procedural HSB block tints {#hsb-block-tints}

For worldgen blocks whose color shifts smoothly by block position (such as rainbow crystals, bark, or waving autumn leaves), register zero-upcall, chunk-worker-safe procedural tints in `MEXT`/`MBTP` v1 via `ContentPackBuilder.set_block_tint_hsb_linear` (`BLOCK_TINT_HSB_LINEAR = 6`) or `set_block_tint_hsb_sine` (`BLOCK_TINT_HSB_SINE = 7`), or their `*_layer` variants for `tintindex` `0..=7`. Static biome and constant tints remain in `MEXT`/`MBTN` v1 (`1..=5`), and both tables compose per layer on the same block.

## Biome modifiers, aquifer exclusions, repalettes, and data overlays {#biome-modifiers}

- **`data/<ns>/marrow_worldgen/biome_modifiers.json`:** Supports `add_features` (`biomes`, `step`, `features`, optional `priority`), `replace_features` (`biomes`, optional `step`, `from`, `to` string or array), `add_spawns` (additive mob spawn injection, detailed below), and `aquifer_exclusions` (wraps `NoiseGeneratorSettings.aquifers().exclusion` with `DensityFunctions.max` using either an inline/referenced `density_function` or a `cell_range` + `cell_size` + `jitter` + `warp` + `salt` + `y_range` mask). Every entry accepts `config_key`, `config_default`, `invert`, and `optional`. Files are read across layer 0 and stacked `marrow_layers/<k>/data/<ns>/` in deterministic `(priority, layer, namespace, entry)` order.
- **Additive mob spawns (`add_spawns` / `marrow:add_spawns`):** Appends weighted `MobSpawnSettings.SpawnerData` entries to each matching biome's `minecraft:gameplay/natural_mob_spawns` attribute before levels are created, without overriding vanilla biome JSON files or changing registry lifecycle. Both ambient spawning (`ChunkGenerator.getMobsAt`, `WorldRead.biome_mobs_at`) and chunk-generation `creature` spawning see the merged list, while structure spawn overrides and Nether fortress bounds stay exclusive and `MEXT`/`MSPN` `SpawnPlacements` remain the spawn-position check. Each entry takes `biomes` (ID, `#tag`, `"*"`, or array), optional `exclude_biomes` (ID, `#tag`, or array), `category` (any `MobCategory` except `misc`), `spawners` (`[{ "type", "weight", "min_count", "max_count" }]`, `1..256` per entry), optional `type` (must be `"marrow:add_spawns"` when present), and optional `priority` (default `100`). Entries fail closed with a `HostDiagRing` warning on unknown or loader-namespaced IDs/keys, unknown fields, non-integer or out-of-range numbers (`weight` in `1..1000000`, `min_count` in `1..64`, `max_count` in `min_count..64`), `misc`/player/non-summonable entity types, or missing `exclude_biomes` targets (even when `optional: true`, so exclusions never silently widen spawns). Exact duplicate `(type, weight, count)` entries are deduplicated, and each `(biome, category)` list is capped at `512` entries and `Integer.MAX_VALUE` total weight. `spawn_cost` and `remove_spawns` are not part of v1.

```json
{
  "add_spawns": [
    {
      "biomes": "#minecraft:is_overworld",
      "exclude_biomes": ["minecraft:mushroom_fields", "minecraft:deep_dark"],
      "category": "monster",
      "spawners": [
        { "type": "mymod:moss_slime", "weight": 100, "min_count": 2, "max_count": 4 }
      ]
    }
  ]
}
```
- **`marrow:cellular` density function:** Registered in `DENSITY_FUNCTION_TYPE` with `cell_size`, `cell_height`, `jitter`, `warp`, `salt`, optional `cell_range`, and optional `y_range`. Uses the exact same Voronoi math as `biome_regions.json` so cave-biome masks and aquifer exclusions align bit-for-bit.
- **Structure repalettes and `marrow:biome_block_swap`:** `pool_additions.json` and `processor_additions.json` now accept `config_key` / `config_default` / `invert`. The built-in `marrow:biome_block_swap` structure processor swaps blocks (preserving matching `BlockState` properties such as stair `facing` and `half`) with optional `biomes` and `config_key` gating, usable in `worldgen/processor_list/*.json`, `processor_additions.json`, and `data/<ns>/marrow_worldgen/structure_repalettes.json` (which attaches `processor_list` or inline `replacements` to `TemplateStructurePiece` templates such as `minecraft:shipwreck/` and `minecraft:woodland_mansion/`).
- **Config-gated `data/` overlays (`data/<ns>/marrow_worldgen/data_overlays.json`):** Declares `overlays: [{ "id", "config_key", "config_default", "invert", "priority" }]`. Enabled overlays mount `data/<ns>/marrow_worldgen/overlays/<id>/<target_ns>/<rel_path>.json` as `SERVER_DATA` layers on top of the base pack (each JSON is still checked by `VirtualPackV2.isSafeVanillaServerData`).

## Custom Blood features and placement filters {#custom-features}

Register a data-driven feature with `"type": "marrow:feature"` (`id`, optional integer `variant`, optional string or JSON `params`) and subscribe to the `.FeaturePlace` extended hook (`pub fn on_feature_place(ev: marrow.FeaturePlaceEvent)`, requires `.WorldWrite`, zero primary `HOOK_*` bits). While `on_feature_place` runs, `WorldRead.get_block`, `WorldWrite.set_block`, `WorldWrite.set_blocks`, `WorldWrite.fill_box`, and `WorldWrite.set_block_flags` bind directly to the active `WorldGenLevel` (bounded to `32,768` writes and checked against `WorldGenRegion`'s write zone).

Two zero-upcall placement filters are also built in:
- **`marrow:noise_slope`:** `{ "type": "marrow:noise_slope", "heightmap": "MOTION_BLOCKING_NO_LEAVES", "min_slope": 0, "max_slope": 3, "offset": 1 }` (checks `max - min` height across center and the 4 cardinal offsets, `offset` in `1..16`).
- **`marrow:config_condition`:** `{ "type": "marrow:config_condition", "config_key": "mymod.flag", "config_default": true, "invert": false }`.

To invoke any registered `worldgen/feature` (vanilla or `marrow:feature`) from a sapling, bonemeal, or command hook, call `WorldWrite.place_feature(dim, x, y, z, xxh64("ns:path", 0)) -> bool`.

To change a biome in a loaded chunk (or on the promoting chunk during `HOOK_CHUNK_GEN`), call `WorldWrite.set_biome(dim, x, y, z, xxh64("ns:path", 0)) -> bool` (server-only, requires `.WorldWrite`). On Minecraft `26.4.1`, `LevelChunkSection` stores biomes per block (`16x16x16`), so each call changes the single block `(x, y, z)` to match `/fillbiome`, not a `4x4x4` quart cell. It never loads chunks synchronously, fails closed on unknown biomes or out-of-bounds coordinates (no `minecraft:plains` fallback), marks changed chunks unsaved, and coalesces dirty chunks per dimension to resend once at the end of the server tick via `ChunkMap.resendBiomesForChunks` (never mid-`HOOK_CHUNK_GEN`). Use `WorldRead.biome_climate_at` for exact per-block reads; `WorldRead.biome_at` mirrors each `4x4x4` quart cell from its `(x & ~3, y & ~3, z & ~3)` corner and updates immediately when you write that corner.

To write plain text onto a placed standing, wall, or hanging sign without `.Admin` or `BE_NBT_ALLOW_OPERATOR`, call `WorldWrite.set_sign_text(dim, x, y, z, front, line, text) -> bool` (server-only, requires `.WorldWrite`). It accepts `line` in `0..SIGN_LINES` (`0..4`) and valid UTF-8 up to `SIGN_LINE_MAX_BYTES` (`512`) bytes with only allowed chat characters (no control characters, line breaks, or `U+00A7` section signs), writes strictly literal `Component.literal` text (no click events, hover events, JSON, or selectors) into both the unfiltered and filtered message for that line, and preserves the other lines, dye color, glowing state, and waxed state (overwriting waxed signs while keeping them waxed). It works in the same hook right after `WorldWrite.set_block`, in `.ChunkGen` (promoting chunk or loaded neighbor, without calling `setChanged()` or `sendBlockUpdated()`), and in `.ChunkDecorate` (active `ProtoChunk` or writable `WorldGenRegion` neighbor after `write_chunk_sections`), and returns `false` on invalid input, missing signs, unloaded chunks, client hooks, off-thread calls outside `.ChunkDecorate`, or a stopping/stopped server. `WorldRead.sign_text` reads it back immediately on loaded chunks, in `.ChunkGen`, and in `SimHost` (and after the chunk loads for `.ChunkDecorate`).

## Hidden biomes, legacy aliases, boats, zombies, and block extras v2 {#worldgen-polish}

- **Hidden buffet biomes:** List retired biomes in `data/<ns>/marrow_worldgen/hidden_biomes.json` (`{ "biomes": ["ns:old_biome"] }`) or tag them `#marrow:hidden_from_buffet` to hide them from the single-biome world screen while keeping existing saves readable.
- **Legacy registry aliases:** Map renamed mod IDs in `data/<ns>/marrow_worldgen/registry_aliases.json` (`{ "block": { "ns:old": "ns:new" }, "item": { ... }, "entity_type": { ... }, "biome": { ... } }`). Lookups resolve strictly on miss, flatten multi-hop chains, drop cycles, and never alias `minecraft:` IDs.
- **3-band swamp grass & modded nylium:** Biomes that set both `grass_color_modifier: "swamp"` and an explicit `grass_color` override get a 3-band swamp grass tint (`#4C763C`, the override color, and `#6A7039`). Bonemealing `minecraft:netherrack` spreads adjacent modded `#minecraft:nylium` blocks alongside vanilla crimson and warped nylium.
- **Custom boats, zombies, spawn placements, and colored particles (zero-ABI):** Use `ContentPackBuilder.set_entity_boat` (`ENT_BASE_BOAT = 5`), `set_entity_chest_boat` (`ENT_BASE_CHEST_BOAT = 6`), `set_entity_zombie` (`ENT_BASE_ZOMBIE = 7` + `MEXT`/`MZMB` v1), `set_spawn_placement` (`MEXT`/`MSPN` v1), and `PART_FLAG_COLORED` (`1 << 11`, `ParticleType<ColorParticleOption>`).
- **Block extras v2 (`MEXT`/`MBX2` v1):** Composable per-block setters `set_block_sound_set` (points at `data/<ns>/block_sound_set/<name>.json`), `set_block_speed_factor`, `set_block_stuck_speed`, `set_block_graze_revert` (sheep `EatBlockGoal`), `set_block_beacon_beam_rainbow`, and `set_block_beacon_beam_color`.
- **Ambient block particles (`MEXT`/`MBAP` v1/v2):** Register zero-upcall client `animateTick` particles with `ContentPackBuilder.set_block_anim_particle(ns, path, particle_id, chance, flags)` (`MBAP` v1, 24 B), or gate them on a live boolean config option with `set_block_anim_particle_if(..., cfg_key)` (`MBAP` v2, 32 B). `cfg_key` is prefixed with `<ns>.` unless it already starts with `<ns>.` (matching `Save.cfg_get`/`Save.cfg_set` and `config/<ns>.bcfg`), accepts `bcfg` booleans (`true`/`1`/`yes`/`on` or `false`/`0`/`no`/`off`), defaults to `true` when unset or invalid, and refreshes its cached per-block flag on load, config reload, `marrow:cfg_sync`, and `Save.cfg_set` with no restart or per-tick mod call.
