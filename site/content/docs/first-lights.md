---
title: Lights
description: Light the vanilla world from a mod with marrow.Gpu.light_draw. Orbs, beams, strokes and rings that throw colored light with shadows, and lenses that bend the air.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Hang a glowing orb in the world. It lights the blocks around it in its own color, casts shadows, and makes the air glow, with one call and no texture, mesh or shader.

## 1. Declare the hook and the capability {#files}

Lights are drawn for one frame, so draw them every frame from `on_world_render_instanced`. They need the `.Render` capability and nothing else.

```blood title=lamp/marrow.blood
Mod {
    id: "lamp"
    name: "Lamp"
    version: "0.1.0"
    side: .Client
    sdk: "^0.3.1"
    mc: ["26.4.1"]
    caps: [.Render]
    hooks: [.WorldRenderInstanced]
    deps: []
}
```

## 2. Draw a light {#draw}

Start from one of the shapes and change the fields that matter. Colors are linear, not sRGB.

```blood title=lamp/lib.blood
namespace lamp

/// Draws an orange orb that floats above the ground.
pub fn on_world_render_instanced() -> u32 needs { marrow.Gpu } {
    let orb: marrow.Light = marrow.Light.orb([0.5, 72.0, 0.5], 0.2f32, [1.0f32, 0.45f32, 0.12f32])
    orb.power = 8.0f32
    orb.reach = 14.0f32
    marrow.Gpu.light_draw([orb])
    0u32
}
```

| Shape | Looks like |
|---|---|
| `Light.orb(pos, width, color)` | A ball |
| `Light.beam(from, to, width, color)` | A rod through the air |
| `Light.stroke(pos, right, normal, a, b, width, color)` | A line painted on a plane |
| `Light.ring(pos, right, normal, radius, start, sweep, width, color)` | A circle, or a part of one, on a plane |
| `Light.lens(pos, radius, thick, bend)` | No light: a shell of air that bends what is behind it |

| Field | Meaning |
|---|---|
| `power` | Light on surfaces and in the air. Below zero it takes light away |
| `reach` | How far that light gets, in blocks |
| `glow` | How bright the shape itself looks |
| `width` | Half of its thickness. `0` hides the shape and keeps its light |
| `haze` | How much the air around it glows |
| `soft` | Size of the source for its shadows. Bigger is softer |
| `fade` | How much of the shape is gone, from `0` to `1` (pixel by pixel, or evenly with `LIGHT_EVEN_FADE`) |
| `flags` | Bitmask of `LIGHT_*` flags below (defaults to `LIGHT_PIXEL`) |

### Flags and taper {#flags}

All new shape flags are off by default, and `LIGHT_PIXEL` works with each of them.

| Flag or helper | Effect |
|---|---|
| `LIGHT_PIXEL` | Draws the shape on a 1/16 block pixel grid (on by default) |
| `LIGHT_NO_SHADOW` | Lets the light pass through blocks |
| `LIGHT_EVEN_FADE` | Makes `fade` dim the whole shape evenly instead of dissolving and flaring pixel by pixel |
| `LIGHT_CALM` | Turns off boiling on wide orbs and beams, pixel grain, and the near-eye width jump, with round and stable beam ends |
| `LIGHT_SOFT_EDGE` | Uses a smooth brightness falloff from center to edge instead of three hard steps |
| `LIGHT_CONTACT` | Softens where a shape meets terrain using the existing depth read; marks lying flat on a surface keep their brightness |
| `LIGHT_JOIN` | Continues the previous light from the same mod as one shape, with round bends and no double-counted overlaps |
| `LIGHT_NATURAL` | Preset for `LIGHT_EVEN_FADE \| LIGHT_CALM \| LIGHT_CONTACT` |
| `Light.tapered(l, end)` | Narrows a beam, stroke, or ring linearly to `end` times `width` at its far end (`0.0` to `1.0`, `NaN` treated as `1.0`, stored in `flags` bits `16..23` via `LIGHT_TAPER_SHIFT` and `LIGHT_TAPER_MASK`) |

`LIGHT_JOIN` never joins across two different mods, across a `Lens`, or onto a missing light.

## 3. Test it without the game {#test}

`marrow.SimHost` keeps the lights of the frame in `light_draws`.

```blood title=lamp/tests.blood
namespace lamp

test "the lamp draws one orb" {
    let s: std.sync.Shared<std.sync.Mutex<marrow.SimState>> = marrow.sim_new()
    defer marrow.sim_close(move s)
    provide { marrow.SimHost(s) } {
        assert on_world_render_instanced() == 0u32
    }
    let n: u64 = std.sync.Shared.with_mutex<marrow.SimState, u64>(s, |mut st: marrow.SimState| -> u64 { st.light_draws.len() })
    assert n == 1u64
}
```

## 4. Keep it cheap {#cost}

- A frame without lights draws nothing, and a mod that never calls `light_draw` loads no shader and no texture.
- The cost follows the pixels a light can reach, so keep `reach` as small as it looks right.
- One frame draws at most `LIGHTS_MAX` (256) lights, of which four can be lenses. More are dropped.
- Give small lights next to a shadowed one `LIGHT_NO_SHADOW`.
- Blocks further than about 32 blocks from the camera cast no shadow, and a changed block shows in the shadows within 16 frames.

> [!NOTE] Which call for what
> `Gpu.light_draw` lights the vanilla world. `Gpu.light_emit` is smaller: up to 16 point lights that light only the meshes mods draw with `Gpu.mesh_draw_instanced`.
