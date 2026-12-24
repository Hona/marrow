---
title: Particles & sound
description: Emit a glowing marrow/particle burst and synthesize a metallic clang and seamless looping ambient hum with marrow/audio using zero external audio files, then tweak color and pitch.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Emit a glowing additive spark burst with `marrow/particle`, plus a synthesized metallic anvil clang and a seamless looping forge hum with `marrow/audio`. You need **zero** external `.ogg` or `.wav` files. Tweak spark color and pitch on save, and compare both clips at `--seed 0x6D6172726F77`.

## 1. Where every file lives {#files}

All audio renders cleanly from deterministic Blood DSP math. Only the optional particle sprite lives under `assets/ember/`:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .Render]`, `hooks: [.Init, .ClientTick]`)
  - `package.blood` Depends on `particle`, `audio`, and `content`
  - `effects.blood` Spark burst emitter, metallic clang synth, and ambient hum loop
  - `effects_tests.blood` Tests burst count, 32-byte GPU pack, WAV header, and hum length
  - `assets/ember/`
    - `textures/particle/ember_spark.png` Optional 8x8 white spark sprite (tinted at runtime)
:::

| Preset | Signature | Typical use |
|---|---|---|
| synth_ui_click | `(sr)` | Crisp button press |
| synth_wrench_click | `(sr)` | Two-stage metallic ratchet |
| synth_machine_hum | `(sr, dur_s, base_hz)` | Seamless looping ambient hum |
| synth_energy_zap | `(sr)` | High-voltage arc spark |
| synth_teleport_whoosh | `(sr)` | Portal travel sweep |

## 2. Emit sparks and synthesize both sounds {#define}

`particle.ParticlePool` stores every attribute in flat SoA arrays, and `particle.pack_instances` writes tight 32-byte camera-relative GPU records. For audio, layer three inharmonic partials with a bandpass noise click for the clang, and call `audio.synth_machine_hum` for a loop that already snaps its pitch to whole cycles.

```blood title=ember/effects.blood
namespace ember

/// Spawn tint of each forge spark (0xRRGGBBAA). Change to recolor the burst.
pub const SPARK_COLOR_START: u32 = 0xFF6B2BFFu32
/// Fade-out tint at the end of a spark's life (0xRRGGBBAA).
pub const SPARK_COLOR_END: u32 = 0xFACC1500u32
/// Fundamental pitch of the metallic anvil clang in Hz.
pub const CLANG_BASE_HZ: f32 = 620.0f32
/// Fundamental pitch of the looping forge ambient hum in Hz.
pub const HUM_BASE_HZ: f32 = 60.0f32

/// Sample count for a 0.35 s clang at 22,050 Hz.
pub const CLANG_SAMPLES: u64 = 7_718u64

/// Emits 40 fullbright additive sparks from a rising ring at (x, y, z).
pub fn spawn_forge_burst(
    mut pool: particle.ParticlePool,
    x: f64,
    y: f64,
    z: f64,
    mut rng: u64,
) -> u32 {
    let def: particle.EmitterDef = particle.EmitterDef.default()
    def.shape = particle.EmitterShape.Ring
    def.radius = 0.45f32
    def.speed_min = 1.8f32
    def.speed_max = 3.6f32
    def.vel_y = 2.2f32
    def.gravity = 9.0f32
    def.drag = 1.2f32
    def.life_min = 0.30f32
    def.life_max = 0.65f32
    def.size_start = 0.18f32
    def.size_end = 0.02f32
    def.col_start = SPARK_COLOR_START
    def.col_end = SPARK_COLOR_END
    def.blend = particle.BlendKind.Additive
    def.emissive = 255u8
    particle.emit_burst(mut pool, def, x, y, z, 40u32, mut rng)
}

/// Synthesizes a clean-room metallic anvil clang with zero audio asset files.
pub fn synth_anvil_clang(base_hz: f32, seed: u64) -> audio.AudioClip {
    let sr: u32 = audio.DEFAULT_SAMPLE_RATE
    let sr_f: f32 = sr.to_f32()
    let samples: Vec<f32> = Vec.with_capacity<f32>(CLANG_SAMPLES)
    let rng: u64 = seed
    let bp: audio.Biquad = audio.Biquad.bandpass(sr_f, base_hz * 1.6f32, 2.8f32)
    let ring_env: audio.Adsr = audio.Adsr {
        attack_s: 0.001f32
        decay_s: 0.26f32
        sustain: 0.0f32
        release_s: 0.08f32
    }
    let hit_env: audio.Adsr = audio.Adsr {
        attack_s: 0.0005f32
        decay_s: 0.012f32
        sustain: 0.0f32
        release_s: 0.006f32
    }
    let i: u64 = 0u64
    while i < CLANG_SAMPLES {
        let t: f32 = i.to_f32() / sr_f
        let p0: f32 = t * base_hz
        let p1: f32 = t * base_hz * 1.49f32
        let p2: f32 = t * base_hz * 2.71f32
        let ring: f32 = audio.osc_sample(audio.OscKind.Sine, p0, mut rng) * 0.55f32
            + audio.osc_sample(audio.OscKind.Sine, p1, mut rng) * 0.30f32
            + audio.osc_sample(audio.OscKind.Triangle, p2, mut rng) * 0.18f32
        let noise: f32 = audio.osc_sample(audio.OscKind.Noise, 0.0f32, mut rng)
        let clack: f32 = audio.Biquad.process(mut bp, noise)
        let g_ring: f32 = audio.adsr_gain(ring_env, t, 0.27f32)
        let g_hit: f32 = audio.adsr_gain(hit_env, t, 0.012f32)
        samples.push(audio.soft_clip((ring * g_ring + clack * g_hit * 0.6f32) * 1.3f32))
        i += 1u64
    }
    let view: [f32] = samples.view_of_mut()
    audio.normalize_peak(mut view, 0.85f32)
    audio.AudioClip { sample_rate: sr, channels: 1u16, samples: move samples }
}

/// Synthesizes a seamless 2.0-second ambient forge hum loop.
pub fn synth_forge_hum(base_hz: f32) -> audio.AudioClip {
    audio.synth_machine_hum(audio.DEFAULT_SAMPLE_RATE, 2.0f32, base_hz)
}
```

:::details Show ParticleDef/SoundDef registration and effects_tests.blood
```blood title=ember/effects_tests.blood
namespace ember

/// Registers the spark particle and sound event definitions into a content pack.
pub fn register_effects(mut pack: content.ContentPackBuilder) {
    let pdef: content.ParticleDef = content.ParticleDef {
        id_hash: 0u64, name_off: 0u32, name_len: 0u32
        color_rgba: SPARK_COLOR_START
        size: 0.18f32, gravity: 9.0f32
        lifetime_ticks: 13u16, tex_id: 1u32, flags: 1u32
    }
    let sdef: content.SoundDef = content.SoundDef {
        id_hash: 0u64, name_off: 0u32, name_len: 0u32
        subtitle_off: 0u32, subtitle_len: 0u32
        volume: 0.9f32, pitch: 1.0f32, range: 24.0f32, flags: 0u32
    }
    content.ContentPackBuilder.add_particle(mut pack, "ember", "forge_spark", pdef)
    content.ContentPackBuilder.add_sound(mut pack, "ember", "anvil_clang", "subtitles.ember.clang", sdef)
}

/// Auto-harvest entrypoint called by `marrow fuse --compile`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_effects(mut pack)
}

test "burst packs 40 additive instances and clang encodes valid PCM16 WAV" {
    let pool: particle.ParticlePool = particle.ParticlePool.new(64u32)
    let rng: u64 = 0x6D6172726F77u64
    let n: u32 = spawn_forge_burst(mut pool, 0.0f64, 65.0f64, 2.0f64, mut rng)
    assert n == 40u32

    particle.ParticlePool.step(mut pool, 0.05f32)
    let gpu_buf: Vec<u8> = Vec.filled<u8>(64u64 * particle.PARTICLE_INSTANCE_BYTES, 0u8)
    let dst: [u8] = gpu_buf.view_of_mut()
    let packed: u32 = particle.pack_instances(
        pool, 0.0f64, 65.0f64, 0.0f64, particle.BLEND_ADDITIVE, mut dst,
    )
    assert packed == 40u32

    let clang: audio.AudioClip = synth_anvil_clang(CLANG_BASE_HZ, 0x6D6172726F77u64)
    let wav: Vec<u8> = audio.encode_wav_pcm16(clang)
    assert wav.len() == audio.WAV_HEADER_BYTES + CLANG_SAMPLES * 2u64
    let raw: [u8] = wav.view_of()
    assert raw[0] == 0x52u8 && raw[1] == 0x49u8 && raw[2] == 0x46u8 && raw[3] == 0x46u8

    let hum: audio.AudioClip = synth_forge_hum(HUM_BASE_HZ)
    assert hum.sample_rate == audio.DEFAULT_SAMPLE_RATE
    assert hum.samples.len() == 44_100u64
}
```
:::

> [!NOTE] Custom seamless loops
> If you write your own ambient loop from oscillators instead of calling `audio.synth_machine_hum`, pass its sample slice to `audio.fade_loop_seam` to remove clicks at the wrap boundary.

## 3. Test and bundle into pack.clot {#bundle}

Run your particle and WAV encoding tests, then fuse `ember` into `pack.clot`.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Record a fixed-step burst clip {#capture}

Launch standalone vanilla Minecraft (`1.21.1` or `26.1.2`) with `--seed 0x6D6172726F77 --agent --headless`. Place the Ember Forge, trigger the burst and clang, and record 60 fixed-step frames.

:::tabs
```sh label="marrow drive"
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/time set 18000"}'
marrow drive cmd "/setblock 0 64 2 ember:forge"
marrow drive goto 0 64 0
marrow drive look 0 22
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"effects-amber.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive interact 0 64 2
marrow drive wait --frames 12
marrow drive shot --stage final -o effects-amber-f12.png
marrow drive wait --frames 48
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
```

```json label="marrow mcp (frame 12)"
[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/time set 18000" } },
  { "name": "mc_wait", "arguments": { "frames": 12 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

## 5. Tweak spark color and pitch on save {#tweak}

With `marrow dev ember` active, switch the sparks from amber to jade and raise both audio frequencies. Save and re-run at `--seed 0x6D6172726F77`.

```blood title=ember/effects.blood
// Before:
// pub const SPARK_COLOR_START: u32 = 0xFF6B2BFFu32
// pub const SPARK_COLOR_END: u32 = 0xFACC1500u32
// pub const CLANG_BASE_HZ: f32 = 620.0f32
// pub const HUM_BASE_HZ: f32 = 60.0f32

// After:
pub const SPARK_COLOR_START: u32 = 0x4ADE80FFu32
pub const SPARK_COLOR_END: u32 = 0x16A34A00u32
pub const CLANG_BASE_HZ: f32 = 980.0f32
pub const HUM_BASE_HZ: f32 = 90.0f32
```

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"effects-jade.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive interact 0 64 2
marrow drive wait --frames 12
marrow drive shot --stage final -o effects-jade-f12.png
marrow drive wait --frames 48
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
marrow diff-png effects-amber-f12.png effects-jade-f12.png --out-diff effects-diff.png
```

## 6. Compare amber vs. jade side by side {#compare}

Because both runs share `--seed 0x6D6172726F77` and `fixed_step` pacing, every spark follows the exact same arc. Only the burst palette and synthesized clang and hum pitches change.

:::compare
![Before · Amber · 620 Hz](/media/docs/first-effects-compare-before.webm)

![After · Jade · 980 Hz](/media/docs/first-effects-compare-after.webm)
:::

45 fixed-step frames (30 fps) comparing amber and jade 40-spark bursts with synthesized 620 Hz versus 980 Hz Opus audio.
