import type { DocGroup, DocPage } from "../docsTypes";

const COMING_FROM_GROUP: DocGroup = "Coming from";

export const COMING_FROM_LOADERS: DocPage[] = [
  // -------------------------------------------------------------------------
  // 1. Coming from NeoForge
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-neoforge",
    group: COMING_FROM_GROUP,
    title: "Coming from NeoForge",
    short: "Coming from NeoForge",
    readTime: "6 min",
    summary:
      "Map NeoForge DeferredRegister, event buses, capabilities, data components, payloads, screens, and Gradle reloads directly to their Marrow equivalents in Blood.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Your NeoForge instincts carry straight over to Marrow. You still separate content registration from runtime hooks, simulate transfers before mutating storage, and use typed payloads between client and server. What disappears is the ceremony: no `IEventBus` wiring, no reflection-scanned annotations, no Gradle restarts, and no per-block ticking Java objects.",
      },
      {
        type: "callout",
        tone: "status",
        title: "Shipping today vs. actively finishing",
        text: "The 11-service capability-split SDK v2 (**136 opcodes**), `marrow.SimHostV2` in-memory tests, `content.ContentPackBuilder`, `resource.Inventory`, `net`, `kit_vanilla`, `marrow fuse --compile` (defaulting to `--release`, auto-harvesting `MCNT`, with `--assets-from` and `--merge-clot`), and the unified multi-release `host-core` agent (`marrow-agent-core.jar`) across `1.7.10`, `1.21.1`, and `26.1.2` ship today. All 3 versions enter a real world live with 17 mods and `0` traps; full live `marrow.World` host mirroring and mod parity continue expanding.",
      },
      { type: "h2", id: "at-a-glance", text: "At a glance" },
      {
        type: "table",
        headers: ["In NeoForge", "In Marrow", "Key difference"],
        rows: [
          ["neoforge.mods.toml", "`marrow.blood` (+ `package.blood`)", "Declares `caps` and `hooks` up front, checked at fuse time."],
          ["DeferredRegister", "`content.ContentPackBuilder`", "Packs 16 fixed-stride tables into an `MCNT` blob in `.clot` slot 10."],
          ["@SubscribeEvent / IEventBus", "`hooks: [...]` + `on_*` functions", "Static topological dispatch across 45 typed hooks; zero reflection."],
          ["RegisterMenuScreensEvent", "`kit_vanilla` + `marrow.Ui`", "Immediate-mode, pixel-snapped screens; open with `World.open_screen`."],
          ["IItemHandler / IEnergyStorage", "`resource.Inventory`", "One flat SoA container for items, fluids, and energy with `simulate: bool`."],
          ["DataComponentType", "`StackHandle.aux_val` + `component.ComponentInternTable`", "64-bit inline scalar for hot fields; interned canonical `MCP1` `ComponentPatch` bytes for structured data."],
          ["PayloadRegistrar", "`net.PacketRouter` + `net.BitWriter` / `BitReader`", "Explicit direction masks, per-player rate limits, and `DirtyFields` deltas."],
          ["Gradle runClient restart", "`marrow dev` (fast native reload)", "Rebuilds one shadow-copied mod library on save and restores state."],
          ["GameTest / JUnit", "`marrow.SimHostV2` (`marrow test`)", "Runs all 11 SDK v2 services (136 opcodes) in memory in under 10 ms with no JVM."],
        ],
      },
      { type: "h2", id: "manifest", text: "1. Manifest: neoforge.mods.toml to marrow.blood" },
      {
        type: "p",
        text: "NeoForge splits metadata into `neoforge.mods.toml` and wires permissions and events in Java. Marrow puts identity, Minecraft versions, engine capabilities, and subscribed hooks in one `marrow.blood` file.",
      },
      {
        type: "code-compare",
        left: {
          label: "NeoForge",
          filename: "META-INF/neoforge.mods.toml",
          lang: "toml",
          code: `modLoader = "javafml"
loaderVersion = "[4,)"
license = "MIT"

[[mods]]
modId = "ember"
version = "0.1.0"
displayName = "Ember"

[[dependencies.ember]]
modId = "minecraft"
type = "required"
versionRange = "[1.21.1,1.22)"`,
        },
        right: {
          label: "Marrow",
          filename: "ember/marrow.blood",
          lang: "blood",
          code: `Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Assets, .Machine, .Hud, .Net]
    hooks: [.Init, .ServerTick, .Hud2d, .NetC2s]
    deps: []
}`,
        },
        disclosureLabel: "Show matching package.blood",
        disclosureCode: {
          lang: "blood",
          label: "ember/package.blood",
          code: `Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "net", caps: [] },
    ]
}`,
        },
      },
      { type: "h2", id: "registries", text: "2. Registries: DeferredRegister to ContentPackBuilder" },
      {
        type: "p",
        text: "Instead of creating separate `DeferredRegister.Blocks` and `DeferredRegister.Items` fields and calling `.register(modBus)`, feed plain records into one `content.ContentPackBuilder`. Calling `finish` emits a sorted, BLAKE3-checked `MCNT` binary blob (packed into `.clot` slot 10) with `BLK_TICKLESS` so blocks never spawn ticking Java `BlockEntity` objects.",
      },
      {
        kind: "code-compare",
        left: {
          label: "NeoForge",
          filename: "Java",
          lang: "java",
          code: `public static final DeferredRegister.Blocks BLOCKS =
    DeferredRegister.createBlocks("ember");

public static final DeferredBlock<Block> PEDESTAL =
    BLOCKS.registerSimpleBlock("pedestal",
        BlockBehaviour.Properties.of()
            .strength(3.5f, 8.0f)
            .lightLevel(s -> 12)
            .requiresCorrectToolForDrops());

public EmberMod(IEventBus modBus) {
    BLOCKS.register(modBus);
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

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
}`,
        },
      },
      { type: "h2", id: "events", text: "3. Events: @SubscribeEvent to typed hooks" },
      {
        type: "p",
        text: "There is no `modBus` vs. `NeoForge.EVENT_BUS` split and no `@EventBusSubscriber`. List the hooks you want in `marrow.blood` and write the matching `on_*` function with its required services in `needs { ... }`. Marrow skips any hook bit with zero listeners in 0.3 ns.",
      },
      {
        kind: "code-compare",
        left: {
          label: "NeoForge",
          filename: "Java",
          lang: "java",
          code: `@EventBusSubscriber(modid = "ember", bus = EventBusSubscriber.Bus.GAME)
public final class EmberEvents {
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (event.getServer().overworld().isRaining()) {
            // Advance storm collectors.
        }
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Runs once per server tick when .ServerTick is listed in marrow.blood.
pub fn on_server_tick() needs { marrow.World, marrow.Host } {
    if marrow.World.rain(0i32) > 0.0f32 {
        marrow.Host.log(marrow.LogLevel.Info, "storm active in overworld")
    }
}`,
        },
      },
      { type: "h2", id: "screens", text: "4. Screens: RegisterMenuScreensEvent to ui and kit_vanilla" },
      {
        type: "p",
        text: "NeoForge separates a screen into a `MenuType`, an `AbstractContainerMenu`, a `MenuScreens` binding, and a `AbstractContainerScreen` subclass. Marrow draws crisp, integer-pixel Minecraft screens in immediate mode with `kit_vanilla` and `marrow.Ui`, and opens them from the server with `marrow.World.open_screen`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "NeoForge",
          filename: "Java",
          lang: "java",
          code: `@SubscribeEvent
public static void registerScreens(RegisterMenuScreensEvent event) {
    event.register(ModMenus.FORGE.get(), ForgeScreen::new);
}
// Plus ForgeMenu (AbstractContainerMenu) and ForgeScreen (bg blit + tooltips).`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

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
}`,
        },
      },
      {
        type: "p",
        text: "For simple HUD overlays and buttons, call `marrow.Ui.panel`, `marrow.Ui.button`, `marrow.Ui.slot`, and `marrow.Ui.text` directly inside `needs { marrow.Ui }`. For full machine GUIs with classic 9-slice stone bevels, slots, tank gauges, and progress arrows, use `kit_vanilla`.",
      },
      { type: "h2", id: "capabilities", text: "5. Capabilities: IItemHandler and IEnergyStorage to resource.Inventory" },
      {
        type: "p",
        text: "Instead of implementing `IItemHandler`, `IFluidHandler`, and `IEnergyStorage` separately and binding them in `RegisterCapabilitiesEvent`, use one `resource.Inventory`. Every slot carries a packed `resource.ResourceKey` (`Item`, `Fluid`, `Energy`, `Chemical`, `Heat`, and more) plus an exact `i64` amount. `Energy` uses 1:1 FE/RF semantics, and every `insert` and `extract` keeps the `simulate: bool` flag you already expect.",
      },
      {
        kind: "code-compare",
        left: {
          label: "NeoForge",
          filename: "Java",
          lang: "java",
          code: `ItemStack leftover = itemHandler.insertItem(0, new ItemStack(Items.IRON_INGOT, 8), true);
int accepted = 8 - leftover.getCount();
int stored = energyStorage.receiveEnergy(4000, false);`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Simulates inserting ingots, then stores 4,000 E (1:1 FE) in one inventory.
pub fn stock_machine(mut inv: resource.Inventory) -> (i64, i64) {
    let iron: resource.ResourceKey = resource.key_new(resource.ResourceKind.Item, 200u32, 0u32)
    let energy: resource.ResourceKey = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)
    resource.Inventory.set_slot_limit(mut inv, 1u64, 100_000i64)
    let would_fit: i64 = resource.Inventory.insert_at(mut inv, 0u64, iron, 8i64, true)
    let stored: i64 = resource.Inventory.insert_at(mut inv, 1u64, energy, 4_000i64, false)
    (would_fit, stored)
}`,
        },
      },
      {
        type: "p",
        text: "To push or pull through a world block face without owning its `Inventory`, call `marrow.World.storage_transfer(dim, x, y, z, face, key, signed_delta, simulate)` with a positive delta to insert and a negative delta to extract.",
      },
      { type: "h2", id: "data-components", text: "6. Item data: DataComponentType to aux_val and ComponentInternTable" },
      {
        type: "p",
        text: "Marrow splits per-stack data into two fast layers. Single hot 64-bit numbers (stored energy, wear, charge) sit right inside `marrow.StackHandle.aux_val` with zero allocation. Structured key-value payloads live in `component.ComponentPatch`, encode into canonical sorted `MCP1` bytes, and deduplicate inside `component.ComponentInternTable` behind a 32-bit `meta_id` (`META_ID_EMPTY` is `0`).",
      },
      {
        kind: "code-compare",
        left: {
          label: "NeoForge",
          filename: "Java",
          lang: "java",
          code: `public static final Supplier<DataComponentType<Integer>> HEAT =
    COMPONENTS.registerComponentType("heat", b ->
        b.persistent(Codec.INT).networkSynchronized(ByteBufCodecs.VAR_INT));

stack.set(HEAT.get(), 1200);
int heat = stack.getOrDefault(HEAT.get(), 0);`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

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
}`,
        },
      },
      { type: "h2", id: "networking", text: "7. Networking: PayloadRegistrar to net and Host" },
      {
        type: "p",
        text: "NeoForge registers `CustomPacketPayload` records and `StreamCodec`s on `PayloadRegistrar`. Marrow separates channel policy (`net.PacketRouter` with direction masks and per-player `RateBucket` limits), compact wire packing (`net.BitWriter` and `net.BitReader`), dirty-field masks (`net.DirtyFields`), and transport (`marrow.Host.send_server`, `send_to`, `send_tracking`, and `recv`).",
      },
      {
        kind: "code-compare",
        left: {
          label: "NeoForge",
          filename: "Java",
          lang: "java",
          code: `@SubscribeEvent
public static void registerPayloads(RegisterPayloadHandlersEvent event) {
    PayloadRegistrar reg = event.registrar("1");
    reg.playToServer(TogglePayload.TYPE, TogglePayload.STREAM_CODEC,
        (payload, ctx) -> ctx.enqueueWork(() -> handleToggle(ctx.player(), payload.id())));
}
PacketDistributor.sendToServer(new TogglePayload(7));`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Registers a rate-limited client-to-server channel on PacketRouter.
pub fn init_router() -> net.PacketRouter {
    let router: net.PacketRouter = net.PacketRouter.new()
    let ch: u64 = net.channel_hash("ember:toggle")
    let _: bool = net.PacketRouter.register(mut router, ch, net.DIR_C2S, 16u32, 1u32)
    router
}

/// Sends a toggle packet with a 1-byte varint payload to the server.
pub fn send_toggle(machine_id: u32) -> bool needs { marrow.Host } {
    let w: net.BitWriter = net.BitWriter.new()
    net.BitWriter.write_var_u32(mut w, machine_id)
    let pkt: Vec<u8> = net.BitWriter.finish(move w)
    marrow.Host.send_server(net.channel_hash("ember:toggle"), pkt.view_of())
}`,
        },
      },
      {
        type: "callout",
        tone: "info",
        title: "Container sync and anti-dupe come built in",
        text: "Pair `net.DirtyFields` (a 256-bit mask) and `net.ChunkTracker` to send delta updates only to viewers watching a chunk. For open GUIs, track sessions in `net.ScreenTable` and verify clicks with `net.validate_click` (checks open session, container ID, revision, dimension, slot bounds, and reach).",
      },
      { type: "h2", id: "reload-and-test", text: "8. Reload and test: Gradle vs. marrow dev and SimHostV2" },
      {
        type: "p",
        text: "Run unit tests directly in memory with `marrow.SimHostV2` (or legacy `marrow.SimHost` for v1 `marrow.Host` helpers) in under 10 ms with no JVM or client launch. When tuning a running world, start `marrow dev` for fast native reload (live E2E timing benchmark in progress). Adding new blocks, items, or registry entries still requires a client restart because vanilla registries freeze on startup.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow dev ember --game-dir ./run --slot 0`,
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/tests.blood",
        code: `namespace ember

test "send_toggle queues payload in SimHost" {
    let sim = marrow.sim_new()
    provide { marrow.SimHost(sim) } {
        assert send_toggle(7u32)
    }
    marrow.sim_close(move sim)
}`,
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 2. Coming from Fabric
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-fabric",
    group: COMING_FROM_GROUP,
    title: "Coming from Fabric",
    short: "Coming from Fabric",
    readTime: "5 min",
    summary:
      "Translate Fabric entrypoints, fabric.mod.json, Registry.register, HUD and tick callbacks, 81,000-droplet Transfer API math, and networking into Marrow's 11-service capability-split SDK v2.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "If you like Fabric because it stays small and explicit, Marrow will feel familiar right away. Marrow even shares Fabric Transfer API's exact **81,000** fluid units per bucket. Instead of separate Fabric API modules and Loom/Mixin glue, you write against Marrow's 11-service capability-split SDK v2 (`Core`, `Input`, `Assets`, `Net`, `Admin`, `UiV2`, `GpuV2`, `WorldRead`, `WorldWrite`, `Save`, `DataV2`) and get built-in live reload without restarting Minecraft.",
      },
      { type: "h2", id: "at-a-glance", text: "At a glance" },
      {
        type: "table",
        headers: ["In Fabric", "In Marrow", "Key difference"],
        rows: [
          ["fabric.mod.json", "`marrow.blood`", "Lists `side`, `mc`, `caps`, and `hooks` directly in Blood literal syntax."],
          ["ModInitializer / ClientModInitializer", "`side: .Both` / `.Client` + `on_init`", "No interface or entrypoint class string; declare `.Init` in `hooks`."],
          ["Registry.register", "`content.ContentPackBuilder`", "Compiles blocks and items into a `.clot` `MCNT` table read via `marrow.Data`."],
          ["HudRenderCallback", "`hooks: [.Hud2d]` + `marrow.Ui`", "Pixel-snapped immediate-mode widgets exposed in the live UI tree."],
          ["ClientTickEvents.END_CLIENT_TICK", "`hooks: [.ClientTick]` + `on_client_tick`", "Read keys with `marrow.Host.tapped` and world state via `marrow.World`."],
          ["Fabric Transfer API", "`resource.Inventory` + `World.storage_transfer`", "Uses the exact same **81,000** units/bucket (`1 mB = 81`, `1 bottle = 27,000`)."],
          ["ServerPlayNetworking", "`marrow.Host.send_server` / `recv`", "Framed binary channels keyed by `marrow.channel_hash(\"ns:id\")`."],
          ["Loom + IDE hotswap", "`marrow dev` (fast native reload)", "Rebuilds one shadow-copied mod library on save and restores serialized state."],
        ],
      },
      { type: "h2", id: "sdk-v2-services", text: "1. The 11-service capability-split SDK v2" },
      {
        type: "p",
        text: "Instead of hunting across dozens of Fabric API callback interfaces, every runtime capability lives in Marrow's 11-service capability-split SDK v2 (**136 opcodes** total) imported from `marrow`. Declare only the services a function calls inside `needs { ... }` so read-only queries never gain write or admin access (legacy `Host`, `Ui`, `World`, `Data`, and `Gpu` aliases remain in `marrow` for older examples; new mods should use these 11 split services):",
      },
      {
        type: "list",
        items: [
          "`marrow.Core` (21 ops): timing, Minecraft version, host capabilities, logging, mod metadata, RNG seed, `cfg_get_str`, `state_handle_get`/`set`, `event_context`, `gui_screen_open`/`id`, and `camera_pose`.",
          "`marrow.Input` (8 ops): keyboard, pointer, scroll, typed characters, and active modifier key queries.",
          "`marrow.Assets` (3 ops): read-only `.clot` pack asset reads, localization lookup, and asset existence probes.",
          "`marrow.Net` (4 ops): framed channel messaging across server, player, and chunk-tracking scopes.",
          "`marrow.Admin` (4 ops): privileged host command execution, weather, world time, and server broadcast control.",
          "`marrow.UiV2` (33 ops): capability-safe 2D UI service with kit primitives plus clip, layer, tooltip, drag-and-drop, and composition helpers.",
          "`marrow.GpuV2` (16 ops): rendering, viewport, FOV and camera overrides, textures, instanced meshes (`mesh_upload_v32`/`mesh_unregister`), skeletal bones, particles, lines, and beams.",
          "`marrow.WorldRead` (15 ops): read-only dimension-aware world queries, raycasts, lighting, entity bounds, player lists, inventory slot reads, and `PortBus` neighbor/slot reads (`port_query_neighbor`, `port_slot_get`).",
          "`marrow.WorldWrite` (22 ops): mutating world, entity, damage, sound, player inventory, storage transfer, chunk-section dirtying, screens (`close_screen`), and `PortBus` endpoints (`port_register`, `port_unregister`, `port_insert`, `port_extract`, `port_transfer`, `port_sync_state`).",
          "`marrow.Save` (5 ops): per-world opaque blob persistence, dirty marking, and string configuration reads and writes.",
          "`marrow.DataV2` (5 ops): read-only tag membership, recipe count, definition ID lookup, canonical identifier hash lookup, and `read_clot_section` (`MCNT`/`MRC2`/`MMDL`/`MLOC2`).",
        ],
      },
      { type: "h2", id: "manifest-and-entry", text: "2. Manifest and entrypoints" },
      {
        type: "p",
        text: "Replace `fabric.mod.json` entrypoints (`main` and `client`) with `side` and `hooks` in `marrow.blood`. Use `.Client` for a client-only HUD mod or `.Both` when your mod runs on client and server.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Fabric",
          filename: "src/main/resources/fabric.mod.json",
          lang: "json",
          code: `{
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
}`,
        },
        right: {
          label: "Marrow",
          filename: "compass/marrow.blood",
          lang: "blood",
          code: `Mod {
    id: "compass"
    name: "Compass HUD"
    version: "0.1.0"
    side: .Client
    mc: ["1.21.1", "26.1.2"]
    caps: [.Hud, .Input, .Render]
    hooks: [.Init, .ClientTick, .Hud2d]
    deps: []
}`,
        },
      },
      { type: "h2", id: "registry", text: "3. Registries: Registry.register to ContentPackBuilder" },
      {
        type: "p",
        text: "Fabric calls `Registry.register(Registries.ITEM, ...)` during `onInitialize()`. Marrow records each block or item once into `content.ContentPackBuilder` and exposes the compiled read-only table through `marrow.Data`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Fabric",
          filename: "Java",
          lang: "java",
          code: `public static final Item EMBER_CHARM = Registry.register(
    Registries.ITEM,
    Identifier.of("ember", "charm"),
    new Item(new Item.Settings().maxCount(16).fireproof())
);`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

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
    marrow.Data.find_item(content.id_hash("ember", "charm")) is .Some(_)
}`,
        },
      },
      { type: "h2", id: "hud-and-ticks", text: "4. HUD and tick callbacks" },
      {
        type: "p",
        text: "Instead of registering lambdas on `HudRenderCallback.EVENT` and `ClientTickEvents.END_CLIENT_TICK`, write `on_hud_2d` and `on_client_tick`. Here `on_client_tick` reads a key press and tweaks FOV via `marrow.Gpu.set_fov`, and `on_hud_2d` draws a compact position plate.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Fabric",
          filename: "Java",
          lang: "java",
          code: `HudRenderCallback.EVENT.register((ctx, tickCounter) -> {
    var p = MinecraftClient.getInstance().player;
    if (p != null) {
        ctx.drawTextWithShadow(tr, p.getBlockX() + ", " + p.getBlockZ(), 12, 12, 0xFFFFFF);
    }
});

ClientTickEvents.END_CLIENT_TICK.register(client -> {
    while (zoomKey.wasPressed()) {
        zoomed = !zoomed;
    }
});`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace compass

/// Draws a pixel-snapped coordinate readout in the HUD pass.
pub fn on_hud_2d() needs { marrow.Host, marrow.Ui, marrow.World } {
    let p: marrow.Vec3d = marrow.Host.pos()
    let dim: i32 = marrow.Host.dim()
    let wet: bool = marrow.World.rain(dim) > 0.2f32
    let label: str = if wet {
        "\${p.x.to_i64()}, \${p.z.to_i64()} (rain)"
    } else {
        "\${p.x.to_i64()}, \${p.z.to_i64()}"
    }
    marrow.Ui.text("compass:xz", label, 12.0f32, 12.0f32, 0xF2F2EFFFu32)
}

/// Toggles zoom when the player taps C and applies FOV through Gpu.
pub fn on_client_tick(zoomed: bool) -> bool needs { marrow.Host, marrow.Gpu } {
    let next: bool = if marrow.Host.tapped(marrow.KEY_C) { !zoomed } else { zoomed }
    let scale: f32 = if next { 0.35f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
    next
}`,
        },
      },
      { type: "h2", id: "transfer-api", text: "5. Fluids: 81,000 units per bucket (zero conversion)" },
      {
        type: "p",
        text: "Marrow natively uses the **exact same `81,000` units per bucket** as the Fabric Transfer API (`FluidConstants.BUCKET`). Every existing bottle (`27,000`), nugget (`1,000`), ingot (`9,000`), and millibucket (`81`) constant works without a single lossy conversion.",
      },
      {
        type: "callout",
        tone: "info",
        title: "Matching droplet constants",
        text: "`resource.FLUID_UNITS_PER_BUCKET` is `81_000i64`, `resource.FLUID_UNITS_PER_BOTTLE` is `27_000i64`, and `resource.FLUID_UNITS_PER_MB` is `81i64`. Simulation always stays in `i64` integer units and converts to `mB` or `B` only when formatting text.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Fabric",
          filename: "Java",
          lang: "java",
          code: `try (Transaction tx = Transaction.openOuter()) {
    long moved = storage.insert(FluidVariant.of(Fluids.WATER), FluidConstants.BOTTLE, tx);
    if (moved == FluidConstants.BOTTLE) {
        tx.commit();
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Inserts one full bottle (27,000 units) only if the entire bottle fits.
pub fn pour_bottle(mut tank: resource.Inventory, water_id: u32) -> bool {
    let water = resource.key_new(resource.ResourceKind.Fluid, water_id, 0u32)
    let bottle: i64 = resource.FLUID_UNITS_PER_BOTTLE
    if resource.Inventory.insert(mut tank, water, bottle, true) < bottle {
        return false
    }
    let _: i64 = resource.Inventory.insert(mut tank, water, bottle, false)
    true
}`,
        },
      },
      {
        type: "p",
        text: "For neighbor blocks in the world, call `marrow.World.storage_transfer(dim, x, y, z, mesh.FACE_UP, water, bottle, true)` to dry-run against a block's exposed storage port, then pass `false` to commit.",
      },
      { type: "h2", id: "networking", text: "6. Networking: ServerPlayNetworking to Host channels" },
      {
        type: "p",
        text: "Instead of defining a `PayloadTypeRegistry` entry and `ServerPlayNetworking.registerGlobalReceiver`, hash your channel name with `marrow.channel_hash`, pack bytes with `net.BitWriter`, and poll inbound packets inside `on_net_c2s`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Fabric",
          filename: "Java",
          lang: "java",
          code: `ServerPlayNetworking.registerGlobalReceiver(PingPayload.ID, (payload, ctx) -> {
    ctx.server().execute(() -> handlePing(ctx.player(), payload.seq()));
});
ClientPlayNetworking.send(new PingPayload(42));`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace compass

/// Polls inbound client-to-server ping packets on the compass:ping channel.
pub fn on_net_c2s() needs { marrow.Host } {
    let ch: u64 = marrow.channel_hash("compass:ping")
    let buf: [u8; 32] = [0u8; 32]
    match marrow.Host.recv(ch, mut buf) {
        .Some((sender_id, len)) => {
            marrow.Host.log(marrow.LogLevel.Info, "ping from \${sender_id} (\${len} B)")
        },
        .None => {},
    }
}`,
        },
      },
      { type: "h2", id: "dev-loop", text: "7. Dev loop: Fabric Loom vs. marrow dev" },
      {
        type: "p",
        text: "With Fabric Loom, standard JVM debugger hotswap only handles edits inside existing method bodies. `marrow dev` compiles only your changed mod into a shadow-copied `--dev --cdylib`, transfers its serialized state, and swaps it between frames for fast native reload via `marrow dev` (live E2E timing benchmark in progress). Adding new blocks, items, or registry entries still requires a client restart because vanilla registries freeze on startup. Pair it with `marrow.SimHostV2` tests for fast in-memory feedback on logic and UI.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test compass
marrow dev compass --game-dir ./run --slot 0`,
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 3. Coming from Forge 1.7.10
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-forge-1710",
    group: COMING_FROM_GROUP,
    title: "Coming from Forge 1.7.10",
    short: "Coming from Forge 1.7.10",
    readTime: "6 min",
    summary:
      "Leave behind Forge 1.7.10, TileEntity HashMaps, OreDictionary, GuiContainer, and RetroFuturaGradle. Write one Blood mod targeting 1.7.10, 1.21.1, and 26.1.2.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Marrow attaches to unmodified vanilla `1.7.10` through the unified multi-release `host-core` agent (`marrow-agent-core.jar`, `--release 8` base) with zero Forge, zero ASM, zero Mixin, and zero LWJGL3ify. Standalone `1.7.10` passes live capture (`10/10` cold-start `200 OK`, `fboEnable:true`, clean exit `0`) and enters a real world live with 17 mods, `0` traps, and missing-texture `FileNotFoundException` counts cut `666 -> 26` in `all17-v3`, with all `26/26` lookups resolved in `e0a219b` and `all17-v4` (`34b5018`) confirming `0` live `FileNotFoundException`, `0` `WARN` entries, `0` `ERROR` entries, and `25` total log lines; after the Ender IO block expansion, `a1d67353` resolved all `34/34` newly added fallback textures in `VirtualPackV2` and filtered `5` missing `.ogg` `sounds.json` entries (verified `34/34 ok` against `all17-v6-1.7.10.clot`; live `all18-v7` re-verification running). One Blood codebase targets `1.7.10`, `1.21.1`, and `26.1.2` without maintaining separate Java 8 and Java 25 branches.",
      },
      {
        type: "callout",
        tone: "status",
        title: "1.7.10 standalone host status",
        text: "The unified multi-release `host-core` build (`host/src/`) compiles `marrow-bridge-core.jar` (`--release 8`) and `marrow-agent-core.jar` (`--release 8` base for Java 8 JNI + LWJGL 2, plus `META-INF/versions/25` FFM overlay) and passes **41/41** registered `host-core` suites (`0` unregistered, `0` warnings, `cfc5057a`, registering `NativeShaderBridgeTest` `315` checks alongside `ProxyEntityFactoryTest` `183/183`, `VesselLightSimTest` `260/260`, `VesselServerAccelTest` `583/583`, and `CrossLangWireTest` `952/952` on JDK 25 FFM, forced JNI, and JRE 8; 41 on JDK 25 with `0` `sun.misc.Unsafe` warnings, 3 repeated with forced JNI, 41 on JRE 8 when available). **Standalone `1.7.10` host is live (`10/10` cold-start `200 OK`, `fboEnable:true`) and enters a real world with 17 mods, `0` traps, and `FileNotFoundException` counts cut `666 -> 26` in `all17-v3`, all `26/26` lookups resolved in `e0a219b`, `all17-v4` (`34b5018`) confirming `0` live `FileNotFoundException`, and `a1d67353` resolving all `34/34` newly added Ender IO block fallback textures plus filtering `5` missing `.ogg` `sounds.json` entries in `VirtualPackV2` (verified `34/34 ok` against `all17-v6-1.7.10.clot`; live `all18-v7` re-verification running).** Attach it with a single `-javaagent:` and `-Xss8m` via `marrow install --prism <dir> --mc 1.7.10`.",
      },
      { type: "h2", id: "at-a-glance", text: "At a glance" },
      {
        type: "table",
        headers: ["In Forge 1.7.10", "In Marrow", "Key difference"],
        rows: [
          ["@Mod / FMLPreInitializationEvent", "`marrow.blood` + `on_init`", "No reflection-scanned annotations or three-phase FML init dance."],
          ["GameRegistry.registerBlock", "`content.ContentPackBuilder.add_block`", "`ContentBridge17` assigns safe numeric IDs and skips `TileEntity` objects."],
          ["TileEntity.updateEntity()", "Flat SoA structs + `graph.GridManager`", "Contiguous arrays instead of a `HashMap` of heap-allocated ticking objects."],
          ["IInventory", "`resource.Inventory`", "No 12-method boilerplate contract; handles items, fluids, and energy."],
          ["OreDictionary", "`craft.TagStore` (`#c:` hashes)", "Same conventional tag IDs on `1.7.10`, `1.21.1`, and `26.1.2`."],
          ["SimpleNetworkWrapper", "`net.BitWriter` / `BitReader` + `marrow.Host`", "No separate `IMessage` and `IMessageHandler` class pairs."],
          ["GuiContainer + Container", "`kit_vanilla` + `marrow.Ui`", "Immediate-mode 9-slice stone or dark-slate screens; no UV sheet math."],
          ["LWJGL 2 / RetroFuturaGradle", "`host-core` (`marrow-agent-core.jar`, `--release 8`)", "Java 8 JNI bridge translates LWJGL 2 DIK keys and flips mouse Y automatically."],
        ],
      },
      { type: "h2", id: "one-codebase", text: "1. One codebase for 1.7.10, 1.21.1, and 26.1.2" },
      {
        type: "p",
        text: "Instead of `@Mod` annotations and a separate `1.7.10` fork, list all three versions in `marrow.blood`. `marrow-agent-core.jar` resolves obfuscated `1.7.10` names via `MVMAP` and bridges the same 10-function native C ABI over JNI.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Forge 1.7.10",
          filename: "Java 8",
          lang: "java",
          code: `@Mod(modid = "ember", name = "Ember", version = "0.1.0")
public class EmberMod {
    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        GameRegistry.registerBlock(new BlockKiln(), "kiln");
        GameRegistry.registerTileEntity(TileKiln.class, "ember:kiln");
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "ember/marrow.blood",
          lang: "blood",
          code: `Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Assets, .Machine, .Hud, .Net]
    hooks: [.Init, .ServerTick, .Hud2d]
    deps: []
}`,
        },
      },
      { type: "h2", id: "blocks-and-ids", text: "2. Blocks, numeric IDs, and .lang files" },
      {
        type: "p",
        text: "On `1.7.10`, vanilla `Block` and `Item` share numeric ID slots (items occupy `256..422` and `2256..2267`), and localization uses `en_US.lang` instead of `en_us.json`. Marrow handles both inside `host-core` (`marrow-agent-core.jar`): the `1.7.10` content bridge picks free numeric IDs (`176..255`, `423..2255`, `2268..4095` for blocks; `4096..31999` for standalone items), and `VirtualPack17` automatically translates modern `lang/*.json` keys (`block.*`, `item.*`) into `tile.*.name` and `item.*.name`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Forge 1.7.10",
          filename: "Java 8",
          lang: "java",
          code: `public class BlockKiln extends Block {
    public BlockKiln() {
        super(Material.rock);
        setBlockName("ember.kiln");
        setBlockTextureName("ember:kiln");
        setHardness(3.5F);
        setLightLevel(0.75F);
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Defines ember:kiln once for 1.7.10, 1.21.1, and 26.1.2.
pub fn kiln_def() -> content.BlockDef {
    content.BlockDef {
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
        state_bits: content.STATE_FACING | content.STATE_LIT
        model_id: 2u32
        loot_table_id: 2u32
        map_color: 0xFF8C3B2Bu32
    }
}`,
        },
      },
      { type: "h2", id: "tile-entities", text: "3. TileEntity to flat SoA arrays" },
      {
        type: "p",
        text: "Large `1.7.10` tech bases stall because thousands of `TileEntity` objects sit scattered across the JVM heap and run `updateEntity()` one pointer chase at a time. In Marrow, custom machines store state in flat Structure-of-Arrays (SoA) vectors and link via `graph.GridManager`. On Windows x64, ticking 10,000 flat-array nodes (7,500 edges) took **35.56 µs** with `0 B` allocated (**5.10x** faster), versus **181.44 µs** (`180.0 KB/tick`) for OpenJDK 25 `HashMap<Long, BlockEntity>` on the exact same topology.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Forge 1.7.10",
          filename: "Java 8",
          lang: "java",
          code: `public class TileKiln extends TileEntity {
    public int progress = 0;
    public int energy = 0;

    @Override
    public void updateEntity() {
        if (!worldObj.isRemote && energy >= 20) {
            energy -= 20;
            progress++;
        }
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Flat SoA pool holding every loaded kiln in contiguous memory.
pub struct KilnPool {
    /// Current smelt progress in ticks per kiln slot.
    pub progress: Vec<u32>
    /// Stored energy in canonical 1 E units per kiln slot.
    pub energy: Vec<i64>
}

/// Advances every kiln with at least 20 E in one tight loop.
pub fn tick_kilns(mut pool: KilnPool) {
    let i: u64 = 0u64
    let n: u64 = pool.energy.len()
    while i < n && i < pool.progress.len() {
        if pool.energy[i] >= 20i64 {
            pool.energy[i] = pool.energy[i] - 20i64
            pool.progress[i] = pool.progress[i] + 1u32
        }
        i += 1u64
    }
}`,
        },
      },
      { type: "h2", id: "inventory-and-oredict", text: "4. IInventory and OreDictionary" },
      {
        type: "p",
        text: "Swap 12-method `IInventory` boilerplate for `resource.Inventory`, and swap `OreDictionary.registerOre(\"ingotCopper\", ...)` for `craft.TagStore` using the shared `#c:` namespace (`content.id_hash(\"c\", \"ingots/copper\")`).",
      },
      {
        kind: "code-compare",
        left: {
          label: "Forge 1.7.10",
          filename: "Java 8",
          lang: "java",
          code: `OreDictionary.registerOre("ingotCopper", new ItemStack(ModItems.copperIngot));
ArrayList<ItemStack> ingots = OreDictionary.getOres("ingotCopper");`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Registers a copper ingot under #c:ingots/copper and nests it in #c:ingots.
pub fn build_ore_tags(copper_item_id: u32) -> craft.TagStore {
    let tags: craft.TagStore = craft.TagStore.new()
    let tag_copper: u64 = content.id_hash("c", "ingots/copper")
    let tag_all: u64 = content.id_hash("c", "ingots")
    let copper = resource.key_new(resource.ResourceKind.Item, copper_item_id, 0u32)
    craft.TagStore.add_member(mut tags, tag_copper, copper.bits)
    craft.TagStore.add_subtag(mut tags, tag_all, tag_copper)
    craft.TagStore.build(mut tags)
    tags
}`,
        },
      },
      { type: "h2", id: "networking-and-gui", text: "5. SimpleNetworkWrapper and GuiContainer" },
      {
        type: "p",
        text: "Skip writing four classes for every packet (`IMessage`, `IMessageHandler`, `Container`, `GuiContainer`). Pack fields with `net.BitWriter` and `marrow.Host.send_server`, and render your machine GUI with `kit_vanilla.container_panel` and `kit_vanilla.mc_slot`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Forge 1.7.10",
          filename: "Java 8",
          lang: "java",
          code: `SimpleNetworkWrapper net = NetworkRegistry.INSTANCE.newSimpleChannel("ember");
net.registerMessage(ToggleMsg.Handler.class, ToggleMsg.class, 0, Side.SERVER);
net.sendToServer(new ToggleMsg(3));`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Sends a compact toggle command on the ember:toggle channel.
pub fn send_kiln_toggle(slot_id: u32) -> bool needs { marrow.Host } {
    let w: net.BitWriter = net.BitWriter.new()
    net.BitWriter.write_var_u32(mut w, slot_id)
    let pkt: Vec<u8> = net.BitWriter.finish(move w)
    marrow.Host.send_server(net.channel_hash("ember:toggle"), pkt.view_of())
}`,
        },
      },
      { type: "h2", id: "toolchain-and-lwjgl2", text: "6. LWJGL 2, Java 8, and CLI workflow" },
      {
        type: "p",
        text: "You never call `org.lwjgl.input.Keyboard` or maintain a RetroFuturaGradle script. The `1.7.10` adapter inside `host-core` (`marrow-agent-core.jar`) converts LWJGL 2 DIK scan codes into standard GLFW keycodes (`marrow.KEY_C`, `marrow.KEY_F7`), flips bottom-up `Mouse.getY()` to top-down coordinates, and maps `HostFrame` via direct `ByteBuffer`s over JNI.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal (current 1.7.10 commands)",
        code: `# Build and verify unified marrow-agent-core.jar (41 host-core suites)
pwsh -NoProfile -File host/src/build-core.ps1

# Resolve Java 8 + LWJGL 2.9.4 launch plan and create a deterministic arena
marrow launch-plan --version 1.7.10 --game-dir ./run17 --json
marrow arena-init --version 1.7.10 --game-dir ./run17 --write-options

# Preview single -javaagent: (-Xss8m) PrismLauncher patch for 1.7.10:
marrow install --prism /path/to/instance --mc 1.7.10 --dry-run`,
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 4. Coming from Mixin
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-mixin",
    group: COMING_FROM_GROUP,
    title: "Coming from Mixin",
    short: "Coming from Mixin",
    readTime: "5 min",
    summary:
      "Replace fragile @Inject, @Redirect, @ModifyVariable, and @Accessor patches with 45 typed engine hooks, explicit capabilities, proxy classes, and per-mod trap isolation.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Mixin lets any mod rewrite any Minecraft method at launch. That power comes with a steep tax: `refmap.json` drift, `InjectionPoint` breakage on minor Minecraft releases, and two mods in a 300-mod pack fighting over the same `@Redirect`. In Marrow, **mods never patch bytecode**. One tiny host agent (`host/`) exposes 45 typed hooks, proxy classes, and a virtual pack backed by explicit, deny-by-default capabilities.",
      },
      { type: "h2", id: "at-a-glance", text: "At a glance" },
      {
        type: "table",
        headers: ["In Mixin", "In Marrow", "Key difference"],
        rows: [
          ["@Mixin + @Inject", "45 typed engine hooks (`hooks: [...]`)", "Shared contract across all mods; `0.3 ns` skip when unused."],
          ["@Inject(..., cancellable = true)", "`OUT_CANCEL_EVENT` on vetoable hooks", "Supported on `BlockPlace`, `BlockBreak`, and `BlockInteract`."],
          ["@Redirect / @ModifyVariable", "Typed overrides & runtime config", "Use `Gpu.set_fov`, `Gpu.set_camera`, `World.player_set_move`, or `fog.rgba`."],
          ["@Accessor / @Invoker", "`needs { ... }` + `caps: [...]`", "Explicit, audited access through the 11 SDK v2 services (136 opcodes)."],
          ["refmap.json", "None", "Mods never name an obfuscated or Mojang-mapped JVM class."],
          ["Custom Block/Item subclass", "`MarrowProxyBlock` / `MarrowProxyItem`", "Generated once at boot from your `MCNT` content table."],
          ["PackRepository injection", "`VirtualPack` (`SECT_ASSET_VFS`)", "Serves `assets/<ns>/...` and `data/<ns>/...` straight from `.clot`."],
          ["Crash taking down the JVM", "3-in-60 trap firewall", "Quarantines only the failing mod slot; reload brings it back."],
        ],
      },
      { type: "h2", id: "typed-hooks", text: "1. The 45 typed engine hooks" },
      {
        type: "p",
        text: "Marrow reserves a 64-bit `active_hooks_mask` in the shared 4,096-byte `HostFrame`, with **45 canonical hooks** assigned today (bits `0..44`) and 19 slots open for future canonical hooks. When no mod subscribes to a bit, Java does not even cross the native boundary.",
      },
      {
        type: "table",
        headers: ["Category", "Manifest hook variants (marrow.blood)"],
        rows: [
          ["Lifecycle & ticks", "`.Init`, `.Shutdown`, `.ClientTick`, `.ServerTick`, `.PlayerJoin`, `.PlayerLeave`"],
          ["Frame & rendering", "`.FrameBegin`, `.WorldPost`, `.Hud2d`, `.FrameEnd`, `.Input`, `.Resize`, `.WorldRenderInstanced`"],
          ["Shader passes", "`.WorldShadow`, `.WorldGbuffer`, `.WorldDeferred`, `.WorldTranslucent`"],
          ["World & blocks", "`.RegisterContent`, `.BlockPlace`, `.BlockBreak`, `.BlockInteract`, `.ChunkLoad`, `.ChunkUnload`, `.WorldLoad`, `.WorldSave`"],
          ["Worldgen & portals", "`.ChunkGen`, `.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, `.ChunkDecorate`, `.PortalIgnite`"],
          ["Gameplay & I/O", "`.EntityTick`, `.CombatDamage`, `.ItemAction`, `.EffectTick`, `.LootModify`, `.NetC2s`, `.NetS2c`, `.ConfigReload`, `.CommandExec`"],
          ["Performance", "`.VesselTerrainRebuild`, `.VesselTerrainDraw`, `.VesselEntityCull`, `.VesselHudCache`, `.VesselStateDedup`"],
        ],
      },
      { type: "h2", id: "inject-and-cancel", text: "2. @Inject and cancellation" },
      {
        type: "p",
        text: "Subscribe to `.BlockBreak`, `.BlockPlace`, or `.BlockInteract` in `marrow.blood` instead of targeting `ServerPlayerGameMode.destroyBlock` with a fragile `CallbackInfoReturnable`. Every mod subscribed to the hook runs in deterministic topological order with zero `MixinApplyError` risk.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Mixin",
          filename: "Java",
          lang: "java",
          code: `@Mixin(ServerPlayerGameMode.class)
public class ProtectMixin {
    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void onBreak(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (pos.getY() < 0 && pos.getX() == 0 && pos.getZ() == 0) {
            cir.setReturnValue(false);
        }
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace protect

/// Returns true when the block coordinate is protected from breaking.
pub fn should_cancel_break(x: i32, y: i32, z: i32) -> bool {
    y < 0i32 && x == 0i32 && z == 0i32
}

/// Logs protected breaks in the .BlockBreak hook; host honors OUT_CANCEL_EVENT.
pub fn on_block_break(x: i32, y: i32, z: i32) -> u32 needs { marrow.Host } {
    if should_cancel_break(x, y, z) {
        marrow.Host.log(marrow.LogLevel.Warn, "blocked break at (\${x}, \${y}, \${z})")
        return wire.OUT_CANCEL_EVENT
    }
    0u32
}`,
        },
      },
      { type: "h2", id: "fog-and-overrides", text: "3. @ModifyVariable and @Redirect: fog tint and camera" },
      {
        type: "p",
        text: "Common render tweaks do not need a `@Redirect`. For fog color, Marrow's host hooks `FogRenderer.computeFogColor` (on `26.1.2`, obfuscated `ger.a` on `1.21.1`, and `EntityRenderer.updateFogColor` on `1.7.10`) once and blends the runtime `fog.rgba` override (`0` leaves vanilla fog untouched). For camera zoom or freecam, call `marrow.Gpu.set_fov` and `marrow.Gpu.set_camera`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Mixin",
          filename: "Java",
          lang: "java",
          code: `@Mixin(FogRenderer.class)
public class FogMixin {
    @Inject(method = "computeFogColor", at = @At("RETURN"))
    private static void tintFog(CallbackInfo ci) {
        RenderSystem.setShaderFogColor(0.56f, 0.18f, 0.10f);
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "POST /config",
          lang: "shell",
          code: `# Set a deep ember fog tint via the loopback agent (or marrow_set_config).
# Pass "0" to restore vanilla fog; FogRenderer fast-paths when alpha is 0.
curl -X POST http://127.0.0.1:<port>/config \\
  -H "Authorization: Bearer <token>" \\
  -H "Content-Type: application/json" \\
  -d '{"key":"fog.rgba","value":"0x8F2D1AFF"}'`,
        },
      },
      {
        type: "code",
        lang: "blood",
        label: "In Marrow (Blood): read fog.rgba and adjust FOV without Mixin",
        code: `namespace optic

/// Reads the active fog override and sets a 2.5x zoom FOV scale.
pub fn apply_optics(zooming: bool) -> str needs { marrow.Host, marrow.Gpu } {
    let scale: f32 = if zooming { 0.4f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
    marrow.Host.cfg("fog.rgba", "0")
}`,
      },
      { type: "h2", id: "accessors-and-caps", text: "4. @Accessor to explicit capabilities" },
      {
        type: "p",
        text: "A Mixin `@Accessor` lets any mod silently poke private fields in `Minecraft` or `Player`. In Marrow, every function declares the exact services it reads or mutates in `needs { ... }`, and `marrow.blood` declares the matching engine `caps` (`.Render`, `.WorldRead`, `.WorldWrite`, `.Input`, `.Hud`, `.Assets`, `.Net`, `.Gen`, `.Machine`, `.Host`). Privileged OS capabilities (`.Fs`, `.NetRaw`, `.Process`) are never inherited through dependencies; only a user's root pack can grant them.",
      },
      { type: "h2", id: "proxies-and-virtualpack", text: "5. Proxy classes and VirtualPack" },
      {
        type: "p",
        text: "You do not need bytecode mixins to inject custom blocks, items, or assets into vanilla registries:",
      },
      {
        type: "list",
        items: [
          "`MarrowProxyBlock`, `MarrowProxyItem`, and `MarrowProxyBlockItem` are generated at boot by `ContentBridge` using Java 25's built-in `java.lang.classfile.ClassFile` (and by `ClassFilePatcher` on `1.7.10`) from your `MCNT` table. Multi-state blocks (`STATE_FACING`, `STATE_LIT`) register cleanly without a `BlockEntity`.",
          "`VirtualPack` attaches to vanilla's `PackRepository` and serves `assets/<ns>/...` and `data/<ns>/...` straight out of `SECT_ASSET_VFS` in your memory-mapped `.clot` image (`12.26 ns` lookup) with path-traversal guards.",
        ],
      },
      { type: "h2", id: "trap-isolation", text: "6. Per-mod trap isolation" },
      {
        type: "p",
        text: "When a Mixin throws inside a tick or render loop, the whole JVM crashes and stack traces tangle multiple mods together. Every Marrow mod call runs behind Blood's automatic trap boundary. One or two traps log a structured report to `GET /logs` and finish the frame. **Three traps inside 60 frames** quarantine just that mod slot so the rest of the pack keeps running smoothly. Fix the bug, save, and `marrow dev` brings the slot right back online.",
      },
      { type: "h2", id: "missing-hook", text: "7. What if the hook you need does not exist yet?" },
      {
        type: "callout",
        tone: "warn",
        title: "Add one canonical hook instead of monkey-patching",
        text: "If your mod genuinely needs a Minecraft touchpoint outside the 45 existing hooks, do not bolt on an ad-hoc bytecode patch or third-party Mixin loader. Add **one** canonical hook to unified `host-core` under `host/src/` (`marrow-agent-core.jar`), assign the next free bit (`45..63`) in `packages/core/wire` and `packages/core/manifest`, and expose any payload through the 11-service capability-split SDK v2 (136 opcodes). Every mod gets the same conflict-free contract, and `host/` absorbs future Minecraft update churn once for everyone.",
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 5. Coming from Architectury
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-architectury",
    group: COMING_FROM_GROUP,
    title: "Coming from Architectury",
    short: "Coming from Architectury",
    readTime: "4 min",
    summary:
      "Collapse common/, fabric/, and neoforge/ 3-subproject Gradle splits and @ExpectPlatform stubs into one Blood package targeting 1.7.10, 1.21.1, and 26.1.2.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Architectury exists to bridge Fabric and NeoForge when you want one codebase. Because Marrow is a single standalone loader across unmodified vanilla `1.7.10`, `1.21.1`, and `26.1.2` (all 3 enter a real world live with 17 mods and `0` traps; full mod parity continues expanding), the entire multiloader split goes away: one folder, one manifest, one build command, and zero `@ExpectPlatform` stubs.",
      },
      { type: "h2", id: "at-a-glance", text: "At a glance" },
      {
        type: "table",
        headers: ["In Architectury", "In Marrow", "Key difference"],
        rows: [
          ["common/ + fabric/ + neoforge/", "One Blood package folder", "No subproject Gradle split or duplicate manifests."],
          ["@ExpectPlatform", "Direct SDK call (`marrow.*`)", "Call `Host`, `Ui`, `World`, `Data`, or `Gpu` directly; no stub class."],
          ["DeferredRegister wrapper", "`content.ContentPackBuilder`", "One builder; no per-loader bootstrap or `register()` shim."],
          ["Platform.isFabric() / isNeoForge()", "Not needed", "Marrow is the only loader; there are no sibling loader branches."],
          ["Platform.getEnvironment()", "`side: .Client` / `.Server` / `.Both`", "Declared statically in `marrow.blood`."],
          ["Per-MC-version git branches", "`marrow.Host.mc_version()`", "One codebase targeting `1.7.10`, `1.21.1`, and `26.1.2`."],
        ],
      },
      { type: "h2", id: "folder-layout", text: "1. Folder layout: 3 subprojects to 1 package" },
      {
        type: "p",
        text: "Compare a minimal Architectury repository with the exact same mod in Marrow:",
      },
      {
        type: "files",
        filesTitle: "In Architectury (3 Gradle subprojects)",
        files: [
          { path: "settings.gradle", note: "Includes common, fabric, and neoforge" },
          { path: "build.gradle", note: "Root Loom / Architectury plugin wiring" },
          { path: "gradle.properties", note: "Pinned mappings, loader, and API versions" },
          { path: "common/", dir: true, note: "Shared code + @ExpectPlatform stubs" },
          { path: "src/main/java/.../EmberMod.java", depth: 1 },
          { path: "fabric/", dir: true, note: "Fabric entrypoint + fabric.mod.json + build.gradle" },
          { path: "src/main/java/.../EmberFabric.java", depth: 1 },
          { path: "src/main/resources/fabric.mod.json", depth: 1 },
          { path: "neoforge/", dir: true, note: "NeoForge entrypoint + neoforge.mods.toml + build.gradle" },
          { path: "src/main/java/.../EmberNeoForge.java", depth: 1 },
          { path: "src/main/resources/META-INF/neoforge.mods.toml", depth: 1 },
        ],
      },
      {
        type: "files",
        filesTitle: "In Marrow (1 Blood package)",
        files: [
          { path: "marrow.blood", note: "One manifest targeting 1.7.10, 1.21.1, and 26.1.2" },
          { path: "package.blood", note: "Blood package name and dependencies" },
          { path: "lib.blood", note: "All mod logic and content definitions" },
          { path: "tests.blood", note: "Deterministic in-memory SimHost tests" },
          { path: "assets/ember/", dir: true, note: "Textures, models, blockstates, lang JSON" },
        ],
      },
      { type: "h2", id: "expect-platform", text: "2. @ExpectPlatform to direct calls" },
      {
        type: "p",
        text: "Instead of throwing `AssertionError` in a `common/` stub and duplicating the method in `fabric/` and `neoforge/`, call `marrow.Host` or `marrow.World` directly. The host agent handles version differences under the hood.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Architectury",
          filename: "Java (3 files)",
          lang: "java",
          code: `// common/.../EmberExpectPlatform.java
public class EmberExpectPlatform {
    @ExpectPlatform
    public static String readThemeConfig() {
        throw new AssertionError();
    }
}
// Plus EmberExpectPlatformImpl in fabric/ and EmberExpectPlatformImpl in neoforge/.`,
        },
        right: {
          label: "Marrow",
          filename: "Blood (1 file)",
          lang: "blood",
          code: `namespace ember

/// Reads the mod theme directly with no per-loader wrapper.
pub fn read_theme_config() -> str needs { marrow.Host } {
    marrow.Host.cfg("ember.theme", "light")
}`,
        },
      },
      { type: "h2", id: "deferred-register", text: "3. DeferredRegister wrapper to ContentPackBuilder" },
      {
        type: "p",
        text: "Architectury wraps Fabric and NeoForge registries in `DeferredRegister.create(...)` and `RegistrySupplier<T>`. Marrow replaces both with one `content.ContentPackBuilder` call that compiles into `.clot` slot 10.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Architectury",
          filename: "Java",
          lang: "java",
          code: `public static final DeferredRegister<Block> BLOCKS =
    DeferredRegister.create("ember", Registries.BLOCK);

public static final RegistrySupplier<Block> BRICKS = BLOCKS.register(
    "ember_bricks",
    () -> new Block(BlockBehaviour.Properties.of().strength(2.0f))
);

public static void init() {
    BLOCKS.register();
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Registers ember:ember_bricks into the fused MCNT content table.
pub fn register_bricks(mut pack: content.ContentPackBuilder) {
    let def: content.BlockDef = content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 2.0f32
        blast_res: 6.0f32
        light_level: 0u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: 0u16
        model_id: 3u32
        loot_table_id: 3u32
        map_color: 0xFF7A2E22u32
    }
    content.ContentPackBuilder.add_block(mut pack, "ember", "ember_bricks", def)
}`,
        },
      },
      { type: "h2", id: "platform-checks", text: "4. Platform.isFabric() and version checks" },
      {
        type: "p",
        text: "Delete every `Platform.isFabric()` and `Platform.isNeoForge()` check. For client vs. server separation, use `side` in `marrow.blood` (`.Client`, `.Server`, or `.Both`). In the rare case you need different Minecraft version behavior, such as minimum Overworld build height on `1.7.10` (`0`) vs. `1.21.1`/`26.1.2` (`-64`), compare `marrow.Host.mc_version()` against `wire.MC_*` constants.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Architectury",
          filename: "Java",
          lang: "java",
          code: `if (Platform.isFabric()) {
    // Fabric-specific hook
} else if (Platform.isNeoForge()) {
    // NeoForge-specific hook
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Returns the minimum Overworld build Y for the running Minecraft version.
pub fn overworld_min_y() -> i32 needs { marrow.Host } {
    if marrow.Host.mc_version() == wire.MC_1_7_10 {
        return 0i32
    }
    -64i32
}

test "overworld_min_y handles 1.7.10 and modern versions" {
    let sim = marrow.sim_new()
    let _: u32 = std.sync.Shared.with_mutex<marrow.SimState, u32>(
        sim,
        |mut st: marrow.SimState| -> u32 {
            st.mc_version = wire.MC_1_7_10
            st.mc_version
        },
    )
    provide { marrow.SimHost(sim) } {
        assert overworld_min_y() == 0i32
    }
    marrow.sim_close(move sim)
}`,
        },
      },
      { type: "h2", id: "one-manifest", text: "5. One manifest for all three versions" },
      {
        type: "p",
        text: "List every target Minecraft version in `marrow.blood` and fuse once. All three versions share the unified `host-core` agent (`marrow-agent-core.jar`): `1.21.1` and `26.1.2` run on the Java 25 FFM overlay, and `1.7.10` runs on the `--release 8` JNI base with `10/10` cold-start `200 OK` captures and live world entry with 17 mods and `0` traps (`FileNotFoundException` `666 -> 26` in `all17-v3`, `26/26` lookups resolved in `e0a219b`, `0` live `FileNotFoundException` in `all17-v4` at `34b5018`, and `a1d67353` resolving all `34/34` newly added Ender IO block fallback textures plus filtering `5` missing `.ogg` `sounds.json` entries in `VirtualPackV2` [verified `34/34 ok` against `all17-v6-1.7.10.clot`; live `all18-v7` re-verification running]; remaining mod parity continues expanding).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/marrow.blood",
        code: `Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Assets, .Hud]
    hooks: [.Init, .Hud2d]
    deps: []
}`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
# Pass a single mod or parent mods folder (defaults to --release, auto-harvests MCNT)
marrow fuse --compile ./mods -o pack.clot --mc 26.1.2`,
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 6. Coming from KubeJS & datapacks
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-kubejs-datapacks",
    group: COMING_FROM_GROUP,
    title: "Coming from KubeJS & datapacks",
    short: "Coming from KubeJS & datapacks",
    readTime: "5 min",
    summary:
      "Move from KubeJS scripts, JSON datapacks, and slow /reload stalls to typed Blood recipes, tags, loot tables, fast native reload via marrow dev, and in-memory marrow test checks.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from/).",
      },
      {
        type: "p",
        text: "Modpack authors reach for KubeJS and datapacks because they want fast edits without setting up Gradle. Marrow gives you that same speed with compile-time checking and zero `/reload` freezes: edit a Blood recipe, tag, or loot table, hit save, use fast native reload via `marrow dev` (live E2E timing benchmark in progress), and verify 1,000 loot rolls or reverse recipe lookups with `marrow test` in milliseconds.",
      },
      { type: "h2", id: "at-a-glance", text: "At a glance" },
      {
        type: "table",
        headers: ["In KubeJS / datapacks", "In Marrow", "Key difference"],
        rows: [
          ["ServerEvents.recipes", "`craft.RecipeIndex`", "Type-checked; compiled with reverse lookups (`R`/`U`) and trigram search."],
          ["StartupEvents.registry", "`content.ContentPackBuilder`", "Packed into `MCNT` in `.clot` slot 10; no JS startup restart."],
          ["data/<ns>/recipes/*.json", "`RecipeIndex.add_simple` / `add_recipe`", "Supports shaped, shapeless, smelting, processing, smithing, and brewing."],
          ["data/<ns>/tags/ & data/c/tags/", "`craft.TagStore` + `content.id_hash`", "Cycle-safe nested subtags using the `#c:` convention; JSON also supported in `VirtualPack`."],
          ["data/<ns>/loot_table/*.json", "`content.LootTable` + `LootEntry`", "Deterministic SplitMix64 rolls with Fortune, Silk Touch, and basis-point chances."],
          ["/reload stalls", "`marrow dev` (fast native reload)", "Rebuilds and swaps only the changed mod without freezing the server."],
          ["Manual testing in-game", "`marrow test`", "Assert tags, recipes, and 1,000 deterministic loot rolls before launching."],
        ],
      },
      { type: "h2", id: "recipes", text: "1. Recipes: ServerEvents.recipes and JSON to RecipeIndex" },
      {
        type: "p",
        text: "With KubeJS or JSON datapacks, a typo in an item key or field name only fails when you run `/reload`. In Marrow, `craft.RecipeIndex` builds an indexed table of recipes that compiles cleanly and powers instant reverse lookups (for example, `R` and `U` in Marrow's unofficial JEI port).",
      },
      {
        type: "code-compare",
        left: {
          label: "KubeJS",
          filename: "server_scripts/recipes.js",
          lang: "text",
          code: `ServerEvents.recipes(event => {
  event.shaped("ember:ember_frame", [
    " I ",
    "IDI",
    " I "
  ], {
    I: "#c:ingots",
    D: "ember:ember_dust"
  });
  event.smelting("ember:ingot", "ember:emberite_ore");
});`,
        },
        right: {
          label: "Marrow",
          filename: "pack/recipes.blood",
          lang: "blood",
          code: `namespace mypack

/// Builds indexed smelting and #c:ingots crafting recipes.
pub fn build_pack_recipes() -> craft.RecipeIndex {
    let ore: u64 = resource.key_new(resource.ResourceKind.Item, 1u32, 0u32).bits
    let ingot: u64 = resource.key_new(resource.ResourceKind.Item, 2u32, 0u32).bits
    let dust: u64 = resource.key_new(resource.ResourceKind.Item, 3u32, 0u32).bits
    let frame: u64 = resource.key_new(resource.ResourceKind.Item, 14u32, 0u32).bits
    let tag_ingots: u64 = content.id_hash("c", "ingots")

    let idx: craft.RecipeIndex = craft.RecipeIndex.new()
    let _: u32 = craft.RecipeIndex.add_recipe(
        mut idx,
        1u32,
        craft.RecipeKind.Smelting,
        0u32,
        200u32,
        0i64,
        0i16,
        [craft.Ingredient.item(ore, 1i64)],
        [craft.Output.guaranteed(ingot, 1i64)],
        "Ember Ingot",
    )
    let _: u32 = craft.RecipeIndex.add_simple(
        mut idx,
        2u32,
        craft.RecipeKind.Shaped,
        [craft.Ingredient.tag(tag_ingots, 4i64), craft.Ingredient.item(dust, 1i64)],
        [craft.Output.guaranteed(frame, 1i64)],
        "Ember Frame",
    )
    craft.RecipeIndex.build(mut idx)
    idx
}`,
        },
        disclosureLabel: "Show equivalent datapack JSON",
        disclosureCode: {
          lang: "json",
          label: "In a datapack: data/ember/recipe/ingot_from_smelting.json",
          code: `{
  "type": "minecraft:smelting",
  "ingredient": { "item": "ember:emberite_ore" },
  "result": { "id": "ember:ingot" },
  "cookingtime": 200
}`,
        },
      },
      { type: "h2", id: "registry", text: "2. Custom items: StartupEvents.registry to ContentPackBuilder" },
      {
        type: "p",
        text: "Need a glue item for a progression quest, like `mypack:alloy_plate`? Define an `ItemDef` in `content.ContentPackBuilder` instead of registering inside `startup_scripts/`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "KubeJS",
          filename: "startup_scripts/items.js",
          lang: "text",
          code: `StartupEvents.registry("item", event => {
  event.create("mypack:alloy_plate").maxStackSize(64);
});`,
        },
        right: {
          label: "Marrow",
          filename: "pack/items.blood",
          lang: "blood",
          code: `namespace mypack

/// Registers a simple progression glue item into ContentPackBuilder.
pub fn register_pack_items(mut pack: content.ContentPackBuilder) {
    let plate: content.ItemDef = content.ItemDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        max_stack: 64u16
        durability: 0u32
        rarity: content.RARITY_COMMON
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
        flags: 0u32
        block_id: 0u32
        model_id: 1u32
        tab_id: 0u32
    }
    content.ContentPackBuilder.add_item(mut pack, "mypack", "alloy_plate", plate)
}`,
        },
      },
      { type: "h2", id: "tags", text: "3. Tags and conventional data/c/tags/*.json" },
      {
        type: "p",
        text: "Marrow adopts the community `#c:` conventional tag namespace (`#c:ingots`, `#c:ingots/ember`, `#c:dusts`). `craft.TagStore` flattens nested subtags into sorted CSR arrays and safely ignores cycles.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Datapack",
          filename: "data/c/tags/item/ingots.json",
          lang: "json",
          code: `{
  "replace": false,
  "values": [
    "minecraft:iron_ingot",
    "#c:ingots/ember"
  ]
}`,
        },
        right: {
          label: "Marrow",
          filename: "pack/tags.blood",
          lang: "blood",
          code: `namespace mypack

/// Builds the #c:ingots tag graph with a nested #c:ingots/ember subtag.
pub fn build_pack_tags() -> craft.TagStore {
    let tags: craft.TagStore = craft.TagStore.new()
    let ingots: u64 = content.id_hash("c", "ingots")
    let ember_ingots: u64 = content.id_hash("c", "ingots/ember")
    let iron: u64 = resource.key_new(resource.ResourceKind.Item, 100u32, 0u32).bits
    let ember: u64 = resource.key_new(resource.ResourceKind.Item, 2u32, 0u32).bits

    craft.TagStore.add_member(mut tags, ember_ingots, ember)
    craft.TagStore.add_subtag(mut tags, ingots, ember_ingots)
    craft.TagStore.add_member(mut tags, ingots, iron)
    craft.TagStore.build(mut tags)
    tags
}`,
        },
      },
      {
        type: "callout",
        tone: "info",
        title: "Using data/c/tags/*.json with VirtualPack",
        text: "`VirtualPack` inside the Marrow host serves both `assets/<ns>/...` and `data/<ns>/...` entries when present in `.clot` `SECT_ASSET_VFS`, so vanilla and datapack tag lookups follow standard `data/c/tags/*.json` paths. Today `marrow fuse` scans `assets/` automatically; declaring pack tags in `craft.TagStore` ensures `marrow test` and `RecipeIndex` verify them directly.",
      },
      { type: "h2", id: "loot-tables", text: "4. Loot tables: JSON to content.LootTable" },
      {
        type: "p",
        text: "Instead of deeply nested JSON conditions and functions, build a flat `content.LootTable`. Chances use integer basis points (`10000` = 100%, `2500` = 25%), and flags handle Fortune and Silk Touch cleanly with zero heap allocation during rolls.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Datapack",
          filename: "data/ember/loot_table/blocks/emberite_ore.json",
          lang: "json",
          code: `{
  "type": "minecraft:block",
  "pools": [
    {
      "rolls": 1,
      "entries": [
        { "type": "minecraft:item", "name": "ember:raw_emberite", "weight": 80 },
        { "type": "minecraft:item", "name": "ember:ember_dust", "weight": 20 }
      ]
    }
  ]
}`,
        },
        right: {
          label: "Marrow",
          filename: "pack/loot.blood",
          lang: "blood",
          code: `namespace mypack

/// Builds a weighted ore loot table supporting Fortune and Silk Touch.
pub fn build_ore_loot() -> content.LootTable {
    let table: content.LootTable = content.LootTable.new()
    let normal: u32 = content.LOOT_FLAG_NO_SILK | content.LOOT_FLAG_FORTUNE_ORE
    let main_pool: [content.LootEntry; 2] = [
        content.LootEntry {
            item_id: 4u32
            weight: 80u32
            min_count: 1u32
            max_count: 1u32
            flags: normal
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
        content.LootEntry {
            item_id: 3u32
            weight: 20u32
            min_count: 1u32
            max_count: 2u32
            flags: normal
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    let silk_pool: [content.LootEntry; 1] = [
        content.LootEntry {
            item_id: 1u32
            weight: 1u32
            min_count: 1u32
            max_count: 1u32
            flags: content.LOOT_FLAG_SILK_ONLY
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, main_pool)
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, silk_pool)
    table
}`,
        },
      },
      { type: "h2", id: "reload-and-test", text: "5. Skip /reload stalls with marrow dev and marrow test" },
      {
        type: "p",
        text: "On a large modpack, `/reload` can freeze the server for several seconds while re-parsing thousands of JSON files and JS scripts. In Marrow, `marrow dev` provides fast native reload on save (live E2E timing benchmark in progress), and `marrow test` checks your tags, recipes, and deterministic loot tables in memory before you ever open Minecraft. Pass `--include-c-tags` to `marrow fuse` to embed the built-in `#c:` conventional tags (`284` block and item tags via `content`; `datapack` also provides `296` conventional tags across block, item, entity type, fluid, and biome registries).",
      },
      {
        type: "code",
        lang: "blood",
        label: "In Marrow: pack/tests.blood",
        code: `namespace mypack

test "tags, recipes, and Silk Touch loot match pack rules" {
    let tags: craft.TagStore = build_pack_tags()
    let idx: craft.RecipeIndex = build_pack_recipes()
    let ember: u64 = resource.key_new(resource.ResourceKind.Item, 2u32, 0u32).bits
    assert craft.TagStore.has(tags, content.id_hash("c", "ingots"), ember)

    let uses: Vec<u32> = Vec.new<u32>()
    assert craft.RecipeIndex.recipes_using(idx, ember, tags, mut uses) == 1u32

    let table: content.LootTable = build_ore_loot()
    let ids: [u32; 4] = [0u32; 4]
    let cnts: [u32; 4] = [0u32; 4]
    let seed: u64 = 0x6D6172726F77u64
    let n: u32 = content.roll_loot(table, seed, 0u8, true, 0.0f32, 0.0f32, mut ids, mut cnts)
    assert n == 1u32
    assert ids[0u64] == 1u32
}`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test pack
marrow dev pack --game-dir ./run --slot 0`,
      },
      {
        type: "files",
        filesTitle: "pack/ (self-contained modpack tuning mod)",
        files: [
          { path: "marrow.blood", note: "Declares id, side (.Both), versions, and caps ([.Assets])" },
          { path: "package.blood", note: "Depends on marrow, content, resource, and craft" },
          { path: "items.blood", note: "Custom progression glue items" },
          { path: "tags.blood", note: "Conventional #c: tags and nested subtags" },
          { path: "recipes.blood", note: "Indexed crafting, smelting, and machine recipes" },
          { path: "loot.blood", note: "Weighted loot tables with Fortune and Silk Touch" },
          { path: "tests.blood", note: "Fast in-memory assertions run via marrow test" },
        ],
      },
    ],
  },
];