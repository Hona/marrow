---
title: Coming from NeoForge
description: Map NeoForge DeferredRegister, event buses, capabilities, data components, payloads, screens, and Gradle reloads directly to their Marrow equivalents in Blood.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Your NeoForge instincts carry straight over to Marrow. You still separate content registration from runtime hooks, simulate transfers before mutating storage, and use typed payloads between client and server. What disappears is the ceremony: no `IEventBus` wiring, no reflection-scanned annotations, no Gradle restarts, and no per-block ticking Java objects.

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

## At a glance

| In NeoForge | In Marrow | Key difference |
|---|---|---|
| neoforge.mods.toml | `marrow.blood` (+ `package.blood`) | Declares `caps` and `hooks` up front, checked at fuse time. |
| DeferredRegister | `content.ContentPackBuilder` | Packs 16 fixed-stride tables into an `MCNT` blob in `.clot` slot 10. |
| @SubscribeEvent / IEventBus | `hooks: [...]` + `on_*` functions | Static topological dispatch across 55 typed hooks; zero reflection. |
| RegisterMenuScreensEvent | `kit_vanilla` + `marrow.Ui` | Immediate-mode, pixel-snapped screens; open with `World.open_screen`. |
| IItemHandler / IEnergyStorage | `resource.Inventory` | One flat SoA container for items, fluids, and energy with `simulate: bool`. |
| DataComponentType | `StackHandle.aux_val` + `component.ComponentInternTable` | 64-bit inline scalar for hot fields; interned canonical `MCP1` `ComponentPatch` bytes for structured data. |
| PayloadRegistrar | `net.PacketRouter` + `net.BitWriter` / `BitReader` | Explicit direction masks, per-player rate limits, and `DirtyFields` deltas. |
| Gradle runClient restart | `marrow dev` (fast native reload) | Rebuilds one shadow-copied mod library on save and restores state. |
| GameTest / JUnit | `marrow.SimHost` (`marrow test`) | Runs all 17 SDK v3 services (640 opcodes) in memory in under 10 ms with no JVM. |

## 1. Manifest: neoforge.mods.toml to marrow.blood {#manifest}

NeoForge splits metadata into `neoforge.mods.toml` and wires permissions and events in Java. Marrow puts identity, Minecraft versions, engine capabilities, and subscribed hooks in one `marrow.blood` file.

:::compare
```toml label=NeoForge title=META-INF/neoforge.mods.toml
modLoader = "javafml"
loaderVersion = "[4,)"
license = "MIT"

[[mods]]
modId = "ember"
version = "0.1.0"
displayName = "Ember"

[[dependencies.ember]]
modId = "minecraft"
type = "required"
versionRange = "[1.21.1,1.22)"
```

```blood label=Marrow title=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Machine, .Hud, .Net]
    hooks: [.Init, .ServerTick, .Hud2d, .NetC2s]
    deps: []
}
```
:::

:::details Show matching package.blood
```blood title=ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "net", caps: [] },
    ]
}
```
:::

## 2. Registries: DeferredRegister to ContentPackBuilder {#registries}

Instead of creating separate `DeferredRegister.Blocks` and `DeferredRegister.Items` fields and calling `.register(modBus)`, feed plain records into one `content.ContentPackBuilder`. Calling `finish` emits a sorted, BLAKE3-checked `MCNT` binary blob (packed into `.clot` slot 10) with `BLK_TICKLESS` so blocks never spawn ticking Java `BlockEntity` objects.

:::compare
```java label=NeoForge
public static final DeferredRegister.Blocks BLOCKS =
    DeferredRegister.createBlocks("ember");

public static final DeferredBlock<Block> PEDESTAL =
    BLOCKS.registerSimpleBlock("pedestal",
        BlockBehaviour.Properties.of()
            .strength(3.5f, 8.0f)
            .lightLevel(s -> 12)
            .requiresCorrectToolForDrops());

public EmberMod(IEventBus modBus) {
    BLOCKS.register(modBus);
}
```

```blood label=Marrow
namespace ember

/// Builds an MCNT content blob containing ember:pedestal.
pub fn build_content() -> Vec<u8> {
    let pack: content.ContentPackBuilder = content.ContentPackBuilder.new()
    let def: content.BlockDef = content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 3.5f32
        blast_res: 8.0f32
        light_level: 12u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: content.STATE_LIT
        model_id: 1u32
        loot_table_id: 1u32
        map_color: 0xFFDC1F3Au32
    }
    content.ContentPackBuilder.add_block(mut pack, "ember", "pedestal", def)
    content.ContentPackBuilder.finish(move pack)
}
```
:::

## 3. Events: @SubscribeEvent to typed hooks {#events}

There is no `modBus` vs. `NeoForge.EVENT_BUS` split and no `@EventBusSubscriber`. List the hooks you want in `marrow.blood` and write the matching `on_*` function with its required services in `needs { ... }`. Marrow skips any hook bit with zero listeners in 0.3 ns.

:::compare
```java label=NeoForge
@EventBusSubscriber(modid = "ember", bus = EventBusSubscriber.Bus.GAME)
public final class EmberEvents {
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (event.getServer().overworld().isRaining()) {
            // Advance storm collectors.
        }
    }
}
```

```blood label=Marrow
namespace ember

/// Runs once per server tick when .ServerTick is listed in marrow.blood.
pub fn on_server_tick() needs { marrow.WorldRead, marrow.Core } {
    if marrow.WorldRead.is_loaded(0i32, 0i32, 0i32) {
        marrow.Core.log(marrow.LogLevel.Info, "overworld origin chunk is loaded")
    }
}
```
:::

## 4. Screens: RegisterMenuScreensEvent to ui and kit_vanilla {#screens}

NeoForge separates a screen into a `MenuType`, an `AbstractContainerMenu`, a `MenuScreens` binding, and a `AbstractContainerScreen` subclass. Marrow draws crisp, integer-pixel Minecraft screens in immediate mode with `kit_vanilla` and `marrow.Ui`, and opens them from the server with `marrow.WorldWrite.open_screen`.

:::compare
```java label=NeoForge
@SubscribeEvent
public static void registerScreens(RegisterMenuScreensEvent event) {
    event.register(ModMenus.FORGE.get(), ForgeScreen::new);
}
// Plus ForgeMenu (AbstractContainerMenu) and ForgeScreen (bg blit + tooltips).
```

```blood label=Marrow
namespace ember

/// Draws a classic light-stone forge screen using kit_vanilla.
pub fn draw_forge(
    mut ctx: ui.UiContext,
    input_key: u64,
    input_count: i64,
    progress01: f32,
    energy: i64,
) {
    let th: kit_vanilla.VanillaTheme = kit_vanilla.VanillaTheme.light()
    let panel: marrow.Rect = marrow.rect(0.0f32, 0.0f32, 176.0f32, 166.0f32)
    kit_vanilla.container_panel(mut ctx, th, "ember:forge", "Ember Forge", panel)
    let slot_r: marrow.Rect = marrow.rect(56.0f32, 35.0f32, 18.0f32, 18.0f32)
    let _: ui.SlotEvent = kit_vanilla.mc_slot(
        mut ctx, th, "ember:in", input_key, input_count, 1.0f32, 0.0f32, slot_r,
    )
    kit_vanilla.mc_progress_arrow(mut ctx, "ember:arrow", progress01, 79.0f32, 35.0f32)
    let bar_r: marrow.Rect = marrow.rect(10.0f32, 18.0f32, 12.0f32, 52.0f32)
    kit_vanilla.mc_energy_bar(mut ctx, th, "ember:power", energy, 100_000i64, bar_r)
}
```
:::

For simple HUD overlays and buttons, call `marrow.Ui.surface`, `marrow.Ui.glyph_run`, `marrow.Ui.slot`, and `marrow.Ui.sense` (or `kit_vanilla`'s `container_panel_sdk` and `mc_button_sdk`) directly inside `needs { marrow.Ui }`. For full machine GUIs with classic 9-slice stone bevels, slots, tank gauges, and progress arrows, use `kit_vanilla`.

## 5. Capabilities: IItemHandler and IEnergyStorage to resource.Inventory {#capabilities}

Instead of implementing `IItemHandler`, `IFluidHandler`, and `IEnergyStorage` separately and binding them in `RegisterCapabilitiesEvent`, use one `resource.Inventory`. Every slot carries a packed `resource.ResourceKey` (`Item`, `Fluid`, `Energy`, `Chemical`, `Heat`, and more) plus an exact `i64` amount. `Energy` uses 1:1 FE/RF semantics, and every `insert` and `extract` keeps the `simulate: bool` flag you already expect.

:::compare
```java label=NeoForge
ItemStack leftover = itemHandler.insertItem(0, new ItemStack(Items.IRON_INGOT, 8), true);
int accepted = 8 - leftover.getCount();
int stored = energyStorage.receiveEnergy(4000, false);
```

```blood label=Marrow
namespace ember

/// Simulates inserting ingots, then stores 4,000 E (1:1 FE) in one inventory.
pub fn stock_machine(mut inv: resource.Inventory) -> (i64, i64) {
    let iron: resource.ResourceKey = resource.key_new(resource.ResourceKind.Item, 200u32, 0u32)
    let energy: resource.ResourceKey = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)
    resource.Inventory.set_slot_limit(mut inv, 1u64, 100_000i64)
    let would_fit: i64 = resource.Inventory.insert_at(mut inv, 0u64, iron, 8i64, true)
    let stored: i64 = resource.Inventory.insert_at(mut inv, 1u64, energy, 4_000i64, false)
    (would_fit, stored)
}
```
:::

To push or pull through a world block face without owning its `Inventory`, call `marrow.WorldWrite.storage_transfer(dim, x, y, z, face, key, signed_delta, simulate)` with a positive delta to insert and a negative delta to extract.

## 6. Item data: DataComponentType to aux_val and ComponentInternTable {#data-components}

Marrow splits per-stack data into two fast layers. Single hot 64-bit numbers (stored energy, wear, charge) sit right inside `marrow.StackHandle.aux_val` with zero allocation. Structured key-value payloads live in `component.ComponentPatch`, encode into canonical sorted `MCP1` bytes, and deduplicate inside `component.ComponentInternTable` behind a 32-bit `meta_id` (`META_ID_EMPTY` is `0`).

:::compare
```java label=NeoForge
public static final Supplier<DataComponentType<Integer>> HEAT =
    COMPONENTS.registerComponentType("heat", b ->
        b.persistent(Codec.INT).networkSynchronized(ByteBufCodecs.VAR_INT));

stack.set(HEAT.get(), 1200);
int heat = stack.getOrDefault(HEAT.get(), 0);
```

```blood label=Marrow
namespace ember

/// Interns a canonical MCP1 ComponentPatch and packs its meta_id into ResourceKey.
pub fn tag_heated_core(mut table: component.ComponentInternTable, heat: i32) -> resource.ResourceKey {
    let patch: component.ComponentPatch = component.ComponentPatch.new()
    let raw: Vec<u8> = component.encode_i32_payload(heat)
    component.ComponentPatch.set_key(mut patch, "ember:heat", raw.view_of())
    let meta_id: u32 = match component.ComponentInternTable.intern_patch(mut table, patch) {
        .Some(id) => id,
        .None => component.META_ID_EMPTY,
    }
    resource.key_new(resource.ResourceKind.Item, 305u32, meta_id)
}

/// Reads the heat value back from ComponentInternTable (defaulting to 0).
pub fn read_heat(table: component.ComponentInternTable, key: resource.ResourceKey) -> i32 {
    let meta_id: u32 = resource.key_meta_hash(key)
    match component.ComponentInternTable.lookup_patch(table, meta_id) {
        .Some(patch) => match component.ComponentPatch.get_payload(patch, "ember:heat") {
            .Some(raw) => match component.decode_i32_payload(raw) {
                .Some(v) => v,
                .None => 0i32,
            },
            .None => 0i32,
        },
        .None => 0i32,
    }
}
```
:::

## 7. Networking: PayloadRegistrar to net and Net {#networking}

NeoForge registers `CustomPacketPayload` records and `StreamCodec`s on `PayloadRegistrar`. Marrow separates channel policy (`net.PacketRouter` with direction masks and per-player `RateBucket` limits), compact wire packing (`net.BitWriter` and `net.BitReader`), dirty-field masks (`net.DirtyFields`), and transport (`marrow.Net.send_server`, `send_player`, `send_tracking`, and `recv`).

:::compare
```java label=NeoForge
@SubscribeEvent
public static void registerPayloads(RegisterPayloadHandlersEvent event) {
    PayloadRegistrar reg = event.registrar("1");
    reg.playToServer(TogglePayload.TYPE, TogglePayload.STREAM_CODEC,
        (payload, ctx) -> ctx.enqueueWork(() -> handleToggle(ctx.player(), payload.id())));
}
PacketDistributor.sendToServer(new TogglePayload(7));
```

```blood label=Marrow
namespace ember

/// Registers a rate-limited client-to-server channel on PacketRouter.
pub fn init_router() -> net.PacketRouter {
    let router: net.PacketRouter = net.PacketRouter.new()
    let ch: u64 = net.channel_hash("ember:toggle")
    let _: bool = net.PacketRouter.register(mut router, ch, net.DIR_C2S, 16u32, 1u32)
    router
}

/// Sends a toggle packet with a 1-byte varint payload to the server.
pub fn send_toggle(machine_id: u32) -> bool needs { marrow.Net } {
    let w: net.BitWriter = net.BitWriter.new()
    net.BitWriter.write_var_u32(mut w, machine_id)
    let pkt: Vec<u8> = net.BitWriter.finish(move w)
    marrow.Net.send_server(net.channel_hash("ember:toggle"), pkt.view_of())
}
```
:::

> [!NOTE] Container sync and anti-dupe come built in
> Pair `net.DirtyFields` (a 256-bit mask) and `net.ChunkTracker` to send delta updates only to viewers watching a chunk. For open GUIs, track sessions in `net.ScreenTable` and verify clicks with `net.validate_click` (checks open session, container ID, revision, dimension, slot bounds, and reach).

## 8. Reload and test: Gradle vs. marrow dev and SimHost {#reload-and-test}

Run unit tests directly in memory with `marrow.SimHost` in under 10 ms with no JVM or client launch. When tuning a running world, start `marrow dev` for fast native reload (live E2E timing benchmark in progress). Adding new blocks, items, or registry entries still requires a client restart because vanilla registries freeze on startup.

```sh title=Terminal
marrow test ember
marrow dev ember --game-dir ./run
```

```blood title=ember/tests.blood
namespace ember

test "send_toggle queues payload in SimHost" {
    let sim = marrow.sim_new()
    provide { marrow.SimHost(sim) } {
        assert send_toggle(7u32)
    }
    marrow.sim_close(move sim)
}
```
