---
title: Coming from Fabric
description: Translate Fabric entrypoints, fabric.mod.json, Registry.register, HUD and tick callbacks, 81,000-droplet Transfer API math, and networking into Marrow's 17-service capability-split SDK v3.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

If you like Fabric because it stays small and explicit, Marrow will feel familiar right away. Marrow even shares Fabric Transfer API's exact **81,000** fluid units per bucket. Instead of separate Fabric API modules and Loom/Mixin glue, you write against Marrow's 17-service capability-split SDK v3 (`Core`, `Input`, `Assets`, `Net`, `Admin`, `Ui`, `Gpu`, `WorldRead`, `WorldWrite`, `Save`, `Data`, `InputWrite`, `MenuWrite`, `Audio`, `Mic`, `Files`, `Cache`) and get built-in live reload without restarting Minecraft.

## At a glance

| In Fabric | In Marrow | Key difference |
|---|---|---|
| fabric.mod.json | `marrow.blood` | Lists `side`, `mc`, `caps`, and `hooks` directly in Blood literal syntax. |
| ModInitializer / ClientModInitializer | `side: .Both` / `.Client` + `on_init` | No interface or entrypoint class string; declare `.Init` in `hooks`. |
| Registry.register | `content.ContentPackBuilder` | Compiles blocks and items into a `.clot` `MCNT` table read via `marrow.Data`. |
| HudRenderCallback | `hooks: [.Hud2d]` + `marrow.Ui` | Pixel-snapped immediate-mode widgets exposed in the live UI tree. |
| ClientTickEvents.END_CLIENT_TICK | `hooks: [.ClientTick]` + `on_client_tick` | Read keys with `marrow.Input.key_just_pressed` and world state via `marrow.WorldRead`. |
| Fabric Transfer API | `resource.Inventory` + `WorldWrite.storage_transfer` | Uses the exact same **81,000** units/bucket (`1 mB = 81`, `1 bottle = 27,000`). |
| ServerPlayNetworking | `marrow.Net.send_server` / `recv` | Framed binary channels keyed by `marrow.channel_hash("ns:id")`. |
| Loom + IDE hotswap | `marrow dev` (fast native reload) | Rebuilds one shadow-copied mod library on save and restores serialized state. |

## 1. The 17-service capability-split SDK v3 {#sdk-v2-services}

Instead of hunting across dozens of Fabric API callback interfaces, every runtime capability lives in Marrow's 17-service capability-split SDK v3 (**772 opcodes** total) imported from `marrow`. Declare only the services a function calls inside `needs { ... }` so read-only queries never gain write or admin access:

- `marrow.Core` (42 ops): timing, Minecraft version, host capabilities, logging, mod metadata, RNG seed, `cfg_get_str`, `state_handle_get`/`set`, domain-scoped `state_handle_get_domain`/`set_domain`, `event_context`, `command_text`, `command_suggestions_set`, background jobs (`job_submit`, `job_cancel`, `job_poll`, `job_take`, `job_stats`, `job_state_take`, `job_state_put`), cross-mod service IPC, and server-only `terrain_preview_config` (`terrain_preview: true`, `.Gen`).
- `marrow.Input` (28 ops): keyboard, pointer, scroll, typed characters, active modifier keys, logical player action reads, local player view angles, window focus (`window_focused`), open chat box draft and caret reads (`chat_input`), and typed open-screen mouse events (`screen_mouse_event` during `.ScreenMouse`).
- `marrow.Assets` (4 ops): read-only `.clot` pack asset reads, offset-based range reads (`read_asset_range` for assets over 16 MiB), localization lookup, and asset existence probes.
- `marrow.Net` (22 ops): framed channel messaging across server, player, and chunk-tracking scopes (including non-destructive `peek`, bounded `peek_at`, and token-checked `recv_seq` for shared channels), paced, cancellable, policy-gated bulk transfers over optional `marrow:bulk` (`bulk_subscribe`, `peer_has_channel`, `bulk_send_player`, `bulk_send_server`, `bulk_cancel`, `bulk_poll`, `bulk_take`, `link_stats`, `bulk_policy`, and cooperative `share_allowed`), plus optional encrypted lossy datagrams with automatic TCP fallback over `marrow:udp` (`send_lossy_server`, `send_lossy_player`, `recv_lossy`, `lossy_transport`).
- `marrow.Admin` (6 ops): privileged host command execution, command results (`exec_cmd_req`, `exec_cmd_take`), weather, world time, and server broadcast control.
- `marrow.Ui` (134 ops): capability-safe 2D UI service with kit primitives, 3D entity previews (`entity`), plus clip, layer, tooltip, drag-and-drop, and composition helpers, `gui_screen_open`/`id`, `set_clipboard`, `send_chat`, `open_local_screen`, `close_local_screen`, read-only open-menu queries (`menu_info`, `menu_slots`, `menu_carried`, `menu_data`, `menu_offers`, `menu_item_details`, `menu_item_enchantments`, `menu_item_text`, `menu_screen_info`, `menu_slot_meta`, `menu_title`, `menu_title_key`), `MarrowScreen` cross-mod slot interop (`set_screen_menu_meta`), read-only displayed HUD queries (`client_message_next`, `boss_bar`, `sidebar_line`, `player_tab_entry`, `player_tab_text`), hovered item tooltip inspection and per-frame lines (`hovered_tooltip`, `add_tooltip_line`), read-only client recipe book queries (`recipes_revision`, `recipes`, `recipe_ingredient`), `server_address`, and open vanilla text-editor queries (`sign_editor`, `book_editor`), rotated sprites (`sprite_ex`), dynamic `Gpu` texture blits (`draw_gpu_tex`), base potion color overrides (`set_potion_color_override`), HUD phase strata/bars/suppress/insets (`hud_phase_context`, `hud_bars`, `set_hud_suppress`, `set_hud_inset`), client-side sounds and per-mod looping/stoppable voices (`play_client_sound`, `play_client_sound_voice`), component-bearing creative-tab variant stacks and dynamic icons (`creative_tab_set_stacks`), and local-only client messages (`add_client_message`, including `MSG_FLAG_JSON` text components with allowlisted click events).
- `marrow.Gpu` (92 ops): rendering, FOV and camera overrides, `camera_pose`, `camera_state`, smooth-camera/hand/block-outline controls (`set_smooth_camera_override`/`set_look_sensitivity_scale`/`set_hand_hidden`/`set_block_outline_hidden`), retained per-entity held-item tinting (`held_item_tint_set`, including special models like shields and tridents), async pre-HUD world framebuffer RGBA8 readback (`capture_world_request`/`capture_world_request_rect`/`capture_world_poll`, pre-HUD and post-GUI), first-person map-style held and vanilla `ItemFrame` dynamic canvases (`set_held_canvas`/`set_item_frame_canvas`), in-world, held-sub-item, and camera-space 3D item rendering (`world_item_draw`, `WORLD_ITEM_SPACE_CAMERA`), first-person player arm rendering (`player_arm_draw`), and 3D font text rendering (`world_text_draw`/`world_text_draw_outlined`), per-frame additive entity body-part and root pose offsets (`entity_pose_offset`, `POSE_PART_HEAD`..`POSE_PART_ROOT`), per-slot entity glow and hidden render overrides (`set_entity_glow_overrides`, `set_entity_hidden_overrides`), per-frame placed banner cloth shaping (`banner_cloth_set`), per-frame block entity pose offsets (`block_entity_pose_offset`), dynamic chunk-baked block mimics and framed materials (`set_block_mimic`/`set_block_materials`/`clear_block_mimics`, plus `marrow:retextured`, `marrow:layered_item`, and `marrow:entity_item` item models (`marrow:entity_item` is also registered as a `minecraft:special` `SpecialModelRenderer` for captured-entity 3D item icons, reading `minecraft:custom_data`/`marrow:mcp1` via `entity_key` defaulting to `marrow:entity_preview` or `minecraft:entity_data`, with optional `scale`, `offset`, `rotation`, and standalone `base`), `marrow:armor_layers` per-stack 3D worn armor, and `marrow:connected` `assets/<ns>/marrow_ctm/*.json` connected block textures), opt-in sprite-aware foliage quad subdivision (`set_terrain_subdivision`), far-clip, atmosphere, fog, and cloud controls (`set_far_plane`/`atmosphere_info`/`set_fog_override`/`set_cloud_range`), vanilla weather suppression, additive rain/snow lean, and render-only time-of-day/weather overrides (`set_weather_suppress`/`set_weather_lean`/`set_sky_override`), compiled-section seam mask (`rendered_sections`), textures and in-place streaming (`texture_upload_rgba8`/`texture_from_sprite`/`texture_write_rgba8`/`tex_destroy`), 3-frame ringed UBOs (`ubo_create`/`ubo_write`/`ubo_destroy`), fullscreen SPIR-V post passes (`post_pass`/`post_pass_ex` with `u3..u6` bindings and 256 B atmosphere `FrameUbo`), read-only cross-mod sharing (`resource_share`/`resource_lookup`), custom terrain-pass bindings (`terrain_set_bindings` for `assets/<mod>/shaders/terrain_hook.{vsh,fsh}`), instanced meshes (`mesh_upload_v32`/`mesh_unregister`/`mesh_draw_instanced`/`dropped_instances`), persistent 16-byte distant-terrain LOD regions (`lod_upsert`/`lod_remove`/`lod_set_visible`/`lod_clear`), `memory_info`, skeletal bones, particles (including `set_client_particle_wind_field`), lines, beams, and lights ([`light_draw`](first-lights.md)).
- `marrow.WorldRead` (193 ops): read-only dimension-aware world queries (`world_info`, `world_identity`, `dimension_name`, `dimension_list`, `chunk_snapshot`, `chunk_events`, `loaded_chunks`, `block_entities`, `sign_text`, `sign_is_waxed`, `block_state_prop`, `block_state_with`, `block_destroy_info`, server-only loaded-chunk `beehive_info`, `campfire_info`, `trial_spawner_cooldown_ticks`, `chunk_structure_refs`, `structures_at`, and `container_name`), server-only async saved-chunk reads, region discovery, and ephemeral terrain sampling (`saved_regions_req`, `saved_region_mask_req`, `saved_chunk_req`, `world_query_cancel`, `world_query_poll`, `world_query_take`, `terrain_sample_req`, `terrain_preview_info`), `block_changes` cursor reads, client-only `block_acks` server-confirmation sequences, client-only bounded event rings (`client_damage_events`, `client_block_events`, `client_entity_events`, `client_sound_events`), client-only baked block appearance and biome tints (`appearance_epoch`, `block_appearance`, `biome_tints`), shape-aware raycasts (`raycast`, `raycast_shapes`), lighting, entity bounds and extras (`entity_get`, `entity_eye_height`, `entity_pose_info`, `entity_block_state`, `entity_uuid`, `entity_custom_name`, `entity_item`, `entity_item_details`, `entity_age_ticks`, `entity_attr_value`, `entity_attr_base_value`, `villager_info`, `zombie_villager_converting`, `copper_golem_weather_state`, server-only `entity_target`, `entity_anger`, `bee_info`, `villager_restock`, `zombie_villager_conversion_ticks`, `copper_golem_is_waxed`, `entity_effects_ex`, `entity_drop_timer`, `entity_spawn_event`, `entity_spawn_source`), player lists, server-only stored player respawn config (`player_respawn`), inventory slot and item-detail reads (`player_item_details`, `player_item_enchantments`, `player_item_text`), `senses`, and `PortBus` neighbor/slot reads (`port_query_neighbor`, `port_slot_get`).
- `marrow.WorldWrite` (175 ops): mutating world (including batched scattered block writes via `set_blocks`), per-block biome writes (`set_biome`), plain-text sign line writes (`set_sign_text`, no `.Host` or operator NBT needed), explosions (`explode` with `EXPLODE_BLOCKS`, `EXPLODE_FIRE`, `EXPLODE_DROPS`, bounded by `EXPLODE_MAX_POWER`), entity (including `entity_set_velocity`, `entity_set_carrier`, `entity_move_to`, `entity_stop_navigation`, `entity_look_at`, `entity_set_anger`, `entity_set_age`, `entity_play_ambient_sound`, `entity_panic`), damage, sound, player game mode (`player_set_game_mode`), using blocks as a player (`player_use_block`), player inventory, storage transfer, comparator output (`comparator_set`), chest and shulker-box lid control (`block_lid_set`), vanilla hopper/dropper slots (`container_publish_slot`, `container_unpublish`, `container_drain_deltas`), chunk-section dirtying, temporary non-blocking chunk tickets (`chunk_ticket`), screens (`close_screen`), bounded player acts ([`act`](first-acts.md)), and `PortBus` endpoints (`port_register`, `port_unregister`, `port_insert`, `port_extract`, `port_transfer`, `port_sync_state`).
- `marrow.Save` (6 ops): per-world opaque blob persistence, dirty marking, and string configuration reads, writes, and immediate flushing (`cfg_flush`).
- `marrow.Data` (18 ops): read-only tag membership and enumeration (`tag_has`, `tag_ids`, `tag_name`, `entry_tags`, `tag_entries`), recipe count, definition ID lookup, canonical identifier hash lookup, `read_clot_section` (`MCNT`/`MRC2`/`MMDL`/`MLOC2`), `registry_ids` (built-in and active-world registry ID listings), `data_revision`, stacked data resources (`list_data_resources`, `read_data_resource`), `entity_type_categories`, `fluid_tint`, `fluid_info`, `fluid_texture`, and `fluid_flags`.
- `marrow.InputWrite` (17 ops, client-only): logical player action holds and clicks (`action_set_held`, `action_click`), explicit single-item or full-stack held drops (`drop_held`), local player view turning (`turn_view`), death/sleeping screen button presses (`respawn`, `leave_bed`), vanilla sign/book editor actions (`sign_set_line`, `sign_done`, `book_set_page`, `book_done`), open chat box draft editing without submitting (`chat_input_set`), input capture (`set_player_input_capture`), and bounded client-side velocity prediction (`local_player_set_velocity`), gated by `.InputWrite`.
- `marrow.MenuWrite` (8 ops, client-only): queued open container menu clicks (routed via `AbstractContainerScreen.slotClicked` or `MarrowScreen` synthetic `SlotAction` FIFO), buttons, recipe placement, merchant trade selection, anvil item renaming, quick-craft drag cancel, same-event `.ScreenMouse` continuation, and bundle item selection (`menu_click`, `menu_button`, `menu_place_recipe`, `menu_select_trade`, `menu_rename`, `menu_cancel_quick_craft`, `menu_request_continue`, `menu_select_bundle_item`), gated by `.MenuWrite`.
- `marrow.Audio` (7 ops, client-only): streamed 48 kHz mono `i16` PCM playback (`stream_open`, `stream_write`, `stream_place`, `stream_spread`, `stream_category`, `stream_queued`, `stream_close`), scaled by vanilla Master and the selected category slider (Voice/Speech by default), gated by `.Audio`.
- `marrow.Mic` (5 ops, client-only): 48 kHz mono `i16` PCM microphone capture (`mic_open`, `mic_close`, `mic_state`, `mic_read`, `mic_device`) with per-mod holds and independent read cursors, gated by `.Mic`.
- `marrow.Files` (6 ops, common): sandboxed access to `<gameDir>/config/<mod_id>/` (`list`, `read`, and UTF-8 `.json`-only `write_config_json`, 1 MiB file cap, 1,024-entry cap) plus `.png`/`.json`/`.txt`/`.csv` export write, list, and read-back under `<gameDir>/exports/<mod_id>/` (`write_export`, `list_exports`, `read_export`, 4 MiB file cap, 1,024-entry list cap; `.png` export is client-only; no symlinks or junctions), gated by `.Files`.
- `marrow.Cache` (8 ops, common): async, rebuildable, CRC-32-checked 256-shard `MCH1` per-world disk cache under `<gameDir>/.marrow/mod-cache/<mod_id>/<world_key>/` (`get`, `put`, `delete`, `poll`, `take`, `stats`, `clear`, `flush`; 4 MiB entry cap, 1 GiB per mod/world and 4 GiB total defaults, 2 GiB free-disk floor, no symlinks or junctions), gated by `.Cache`.

## 2. Manifest and entrypoints {#manifest-and-entry}

Replace `fabric.mod.json` entrypoints (`main` and `client`) with `side` and `hooks` in `marrow.blood`. Use `.Client` for a client-only HUD mod or `.Both` when your mod runs on client and server.

:::compare
```json label=Fabric title=src/main/resources/fabric.mod.json
{
  "schemaVersion": 1,
  "id": "compass",
  "version": "0.1.0",
  "environment": "client",
  "entrypoints": {
    "client": ["dev.example.CompassClient"]
  },
  "depends": {
    "fabricloader": ">=0.16.0",
    "minecraft": "~1.21.1"
  }
}
```

```blood label=Marrow title=compass/marrow.blood
Mod {
    id: "compass"
    name: "Compass HUD"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Client
    mc: ["26.4.1"]
    caps: [.Hud, .Input, .Render]
    hooks: [.Init, .ClientTick, .Hud2d]
    deps: []
}
```
:::

## 3. Registries: Registry.register to ContentPackBuilder {#registry}

Fabric calls `Registry.register(Registries.ITEM, ...)` during `onInitialize()`. Marrow records each block or item once into `content.ContentPackBuilder` and exposes the compiled read-only table through `marrow.Data`.

:::compare
```java label=Fabric
public static final Item EMBER_CHARM = Registry.register(
    Registries.ITEM,
    Identifier.of("ember", "charm"),
    new Item(new Item.Settings().maxCount(16).fireproof())
);
```

```blood label=Marrow
namespace ember

/// Adds ember:charm to a ContentPackBuilder.
pub fn register_charm(mut pack: content.ContentPackBuilder) {
    let def: content.ItemDef = content.ItemDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        max_stack: 16u16
        durability: 0u32
        rarity: content.RARITY_UNCOMMON
        category: content.ITEM_PLAIN
        attack_dmg: 0.0f32
        attack_speed: 0.0f32
        mining_speed: 0.0f32
        harvest_tier: 0u8
        enchantability: 0u16
        armor_slot: content.ARMOR_NONE
        armor_pts: 0.0f32
        toughness: 0.0f32
        knockback_res: 0.0f32
        energy_cap: 0u64
        nutrition: 0u16
        saturation: 0.0f32
        flags: content.ITEM_FIREPROOF
        block_id: 0u32
        model_id: 4u32
        tab_id: 1u32
    }
    content.ContentPackBuilder.add_item(mut pack, "ember", "charm", def)
}

/// Returns true if ember:charm exists in the fused .clot content table.
pub fn has_charm() -> bool needs { marrow.Data } {
    marrow.Data.find_def_id(content.TBL_ITEM.to_u8(), content.id_hash("ember", "charm")) is .Some(_)
}
```
:::

## 4. HUD and tick callbacks {#hud-and-ticks}

Instead of registering lambdas on `HudRenderCallback.EVENT` and `ClientTickEvents.END_CLIENT_TICK`, write `on_hud_2d` and `on_client_tick`. Here `on_client_tick` reads a key press and tweaks FOV via `marrow.Gpu.set_fov`, and `on_hud_2d` draws a compact position plate.

:::compare
```java label=Fabric
HudRenderCallback.EVENT.register((ctx, tickCounter) -> {
    var p = MinecraftClient.getInstance().player;
    if (p != null) {
        ctx.drawTextWithShadow(tr, p.getBlockX() + ", " + p.getBlockZ(), 12, 12, 0xFFFFFF);
    }
});

ClientTickEvents.END_CLIENT_TICK.register(client -> {
    while (zoomKey.wasPressed()) {
        zoomed = !zoomed;
    }
});
```

```blood label=Marrow
namespace compass

/// Draws a pixel-snapped coordinate readout in the HUD pass.
pub fn on_hud_2d() needs { marrow.Ui, marrow.WorldRead } {
    let p: marrow.Vec3d = marrow.WorldRead.player_pos(marrow.LOCAL_PLAYER_ID)
    let dim: i32 = marrow.WorldRead.player_dim(marrow.LOCAL_PLAYER_ID)
    let x: i32 = std.f64.floor(p.x).to_i32()
    let y: i32 = std.f64.floor(p.y).to_i32()
    let z: i32 = std.f64.floor(p.z).to_i32()
    let open: bool = marrow.WorldRead.sees_sky(dim, x, y, z)
    let label: str = if open {
        "${x}, ${z} (sky)"
    } else {
        "${x}, ${z}"
    }
    marrow.Ui.glyph_run("compass:xz", label, 12.0f32, 12.0f32, 0u8, 1.0f32, 0xF2F2EFFFu32, marrow.GLYPH_FLAG_SHADOW)
}

/// Toggles zoom when the player taps C and applies FOV through Gpu.
pub fn on_client_tick(zoomed: bool) -> bool needs { marrow.Input, marrow.Gpu } {
    let next: bool = if marrow.Input.key_just_pressed(marrow.KEY_C) { !zoomed } else { zoomed }
    let scale: f32 = if next { 0.35f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
    next
}
```
:::

## 5. Fluids: 81,000 units per bucket (zero conversion) {#transfer-api}

Marrow natively uses the **exact same `81,000` units per bucket** as the Fabric Transfer API (`FluidConstants.BUCKET`). Every existing bottle (`27,000`), nugget (`1,000`), ingot (`9,000`), and millibucket (`81`) constant works without a single lossy conversion.

> [!NOTE] Matching droplet constants
> `resource.FLUID_UNITS_PER_BUCKET` is `81_000i64`, `resource.FLUID_UNITS_PER_BOTTLE` is `27_000i64`, and `resource.FLUID_UNITS_PER_MB` is `81i64`. Simulation always stays in `i64` integer units and converts to `mB` or `B` only when formatting text.

:::compare
```java label=Fabric
try (Transaction tx = Transaction.openOuter()) {
    long moved = storage.insert(FluidVariant.of(Fluids.WATER), FluidConstants.BOTTLE, tx);
    if (moved == FluidConstants.BOTTLE) {
        tx.commit();
    }
}
```

```blood label=Marrow
namespace ember

/// Inserts one full bottle (27,000 units) only if the entire bottle fits.
pub fn pour_bottle(mut tank: resource.Inventory, water_id: u32) -> bool {
    let water = resource.key_new(resource.ResourceKind.Fluid, water_id, 0u32)
    let bottle: i64 = resource.FLUID_UNITS_PER_BOTTLE
    if resource.Inventory.insert(mut tank, water, bottle, true) < bottle {
        return false
    }
    let _: i64 = resource.Inventory.insert(mut tank, water, bottle, false)
    true
}
```
:::

For neighbor blocks in the world, call `marrow.WorldWrite.storage_transfer(dim, x, y, z, prim.FACE_UP, water, bottle, true)` to dry-run against a block's exposed storage port, then pass `false` to commit.

## 6. Networking: ServerPlayNetworking to Net channels {#networking}

Instead of defining a `PayloadTypeRegistry` entry and `ServerPlayNetworking.registerGlobalReceiver`, hash your channel name with `marrow.channel_hash`, pack bytes with `net.BitWriter`, and poll inbound packets inside `on_net_c2s`.

:::compare
```java label=Fabric
ServerPlayNetworking.registerGlobalReceiver(PingPayload.ID, (payload, ctx) -> {
    ctx.server().execute(() -> handlePing(ctx.player(), payload.seq()));
});
ClientPlayNetworking.send(new PingPayload(42));
```

```blood label=Marrow
namespace compass

/// Polls inbound client-to-server ping packets on the compass:ping channel.
pub fn on_net_c2s() needs { marrow.Net, marrow.Core } {
    let ch: u64 = marrow.channel_hash("compass:ping")
    let buf: [u8; 32] = [0u8; 32]
    match marrow.Net.recv(ch, mut buf) {
        .Some((sender_id, len)) => {
            marrow.Core.log(marrow.LogLevel.Info, "ping from ${sender_id} (${len} B)")
        },
        .None => {},
    }
}
```
:::

## 7. Dev loop: Fabric Loom vs. marrow dev {#dev-loop}

With Fabric Loom, standard JVM debugger hotswap only handles edits inside existing method bodies. `marrow dev` compiles only your changed mod into a shadow-copied `--dev --cdylib`, transfers its serialized state, and swaps it between frames for fast native reload via `marrow dev` (live E2E timing benchmark in progress). Adding new blocks, items, or registry entries still requires a client restart because vanilla registries freeze on startup. Pair it with `marrow.SimHost` tests for fast in-memory feedback on logic and UI.

```sh title=Terminal
marrow test compass
marrow dev compass --game-dir ./run
```
