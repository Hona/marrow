---
title: Coming from Bukkit, Paper & Spigot
description: Map JavaPlugin, Listener, CommandExecutor, BukkitScheduler, InventoryHolder chest menus, and PersistentDataContainer to marrow.blood, typed hooks, cmd.CmdTree, storage.PlayerInvMirror, and save.WorldSaveEnvelope, plus real custom content without CustomModelData hacks.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Bukkit, Spigot, and Paper trained a generation of Minecraft developers on a simple loop: extend `JavaPlugin`, register a `Listener` with `@EventHandler`, parse `String[] args` in a `CommandExecutor`, schedule repeating ticks with `BukkitScheduler`, cancel clicks inside fake `InventoryHolder` chests to build menus, and stash custom data in `PersistentDataContainer`.

Marrow preserves that crisp, server-friendly workflow with `side: .Server` in `marrow.blood`, minus the reflection, unsafe `/reload confirm` leaks, and chest-GUI workarounds. And whenever you flip a mod to `side: .Both`, you leave vanilla protocol hacks behind completely.

> [!NOTE] Real custom content without CustomModelData hacks
> Bukkit and Paper plugins are trapped inside the vanilla client protocol, forcing you to fake custom items with `CustomModelData` overrides, invisible armor stands, note-block state hijacking, and forced server resource packs. Flip `side: .Server` to `side: .Both` in `marrow.blood` and ship **real custom blocks** (`content.BlockDef`), **real custom items** (`content.ItemDef`), **real 3D models** (`.clot` section 12), and **native `Mojangles`-style UIs** (`kit_vanilla` and `marrow.Ui`) inside one verified `pack.clot`.

## At a glance {#bukkit-map}

| In Bukkit / Paper / Spigot | In Marrow | Key difference |
|---|---|---|
| plugin.yml / paper-plugin.yml | `marrow.blood` (`side: .Server` or `.Both`) | Declares explicit `caps` and `hooks`; validated before launch. |
| JavaPlugin (onEnable / onDisable) | Plain `on_init` / `on_shutdown` functions | No base class inheritance or reflection plugin loader. |
| Listener + @EventHandler | `hooks: [...]` (`HOOK_BLOCK_INTERACT`, etc.) | Static dispatch across 55 typed hooks; crashing mods are quarantined. |
| CommandExecutor + TabCompleter | `cmd.CmdTree` + `HOOK_COMMAND_EXEC` | Brigadier-style typed parser with selectors, ranges, `min_perm`, and `cmd.suggest`. |
| BukkitScheduler.runTaskTimer | `HOOK_SERVER_TICK` (`on_server_tick`) | Deterministic 20 Hz tick counter with no hidden thread races. |
| InventoryHolder + InventoryClickEvent | `storage.PlayerInvMirror` + `apply_container_click` | Exact `doClick` solver emitting `InvDelta` (or native `marrow.WorldWrite.open_screen` UI on `.Both`). |
| PersistentDataContainer (PDC) | `save.WorldSaveEnvelope` + `marrow.Save.save_blob` | Authenticated binary `data/marrow/<mod_id>.msav` with `.msav.bak` fallback; no `.Fs`. |
| CustomModelData + chest-GUI hacks | `content.BlockDef` / `ItemDef` + `kit_vanilla` (`side: .Both`) | True custom blocks, items, 3D models, and pixel-native `Mojangles` UIs. |
| /reload confirm (leaks classloaders) | `marrow dev` (fast native reload on save) | Shadow-copied native reload with state preserved and crash isolation. |

## 1. Manifest and lifecycle: JavaPlugin to marrow.blood {#bukkit-manifest}

Start with `side: .Server` when porting pure server-side features like warps, claims, economy ledgers, or moderation commands. Switch to `side: .Both` when you also want custom blocks, items, 3D models, or native client screens. Every capability (`caps`) and hook (`hooks`) is listed up front so server owners can audit what a mod touches before loading it.

:::compare
```text label=Paper title=paper-plugin.yml
name: Waystones
version: 0.1.0
main: com.example.waystones.WaystonesPlugin
api-version: "1.21"
commands:
  warp:
    description: Teleport to a saved warp
    permission: waystones.warp
```

```blood label=Marrow title=marrow.blood
Mod {
    id: "waystones"
    name: "Waystones"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Server
    mc: ["26.4.1"]
    caps: [.WorldRead, .WorldWrite, .Net]
    hooks: [.Init, .Shutdown, .ServerTick, .BlockInteract, .CommandExec, .WorldSave]
    deps: []
}
```
:::

## 2. Typed hooks and tick scheduling {#bukkit-events}

Paper scans `@EventHandler` annotations at startup and allocates event objects on every interaction. Marrow dispatches statically using a 64-bit hook mask (`HOOK_BLOCK_INTERACT`, `HOOK_SERVER_TICK`, `HOOK_COMMAND_EXEC`, `HOOK_PLAYER_JOIN`, `HOOK_BLOCK_BREAK`, and 43 more) plus extended hooks such as `.PlayerDeath` (`on_player_death(ev: marrow.PlayerDeathEvent)`), `.PlayerRespawn` (`on_player_respawn(ev: marrow.PlayerRespawnEvent)`), and `.BlockInteractCommitted` (`on_block_interact_committed()`, the post-accept, non-cancellable block-click hook for reactions that should run only after protection mods and vanilla allow the click). Instead of `BukkitScheduler.runTaskTimer(plugin, task, 0L, 100L)`, keep a `u64` counter in your mod state and step every `N` server ticks inside `on_server_tick` (20 ticks per second). Because ticks are explicit, your mod is deterministic and trivial to test with `marrow test`.

:::compare
```java label=Paper
public final class WaystonesPlugin extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tickCooldowns, 20L, 20L);
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
            getLogger().info("Clicked " + event.getClickedBlock().getType());
        }
    }

    private void tickCooldowns() { /* runs once per second */ }
}
```

```blood label=Marrow
namespace waystones

/// Minimal server state for the Waystones mod.
@derive(Copy, Eq)
pub struct WaystoneState {
    /// Total server ticks processed since load (20 ticks = 1 second).
    pub ticks: u64
    /// Total right-click block interactions observed.
    pub interacts: u64
}

/// Hook mask for lifecycle, ticks, block clicks, and commands.
pub const REQUIRED_HOOKS: u64 = wire.HOOK_SERVER_TICK | wire.HOOK_BLOCK_INTERACT | wire.HOOK_COMMAND_EXEC

/// Called on every server tick (20 Hz). Replaces BukkitScheduler.runTaskTimer.
pub fn on_server_tick(mut st: WaystoneState) needs { marrow.Core } {
    st.ticks += 1u64
    if st.ticks % 20u64 == 0u64 {
        // Runs once per second with zero scheduler allocations.
        let _now: u64 = marrow.Core.tick()
    }
}

/// Called on HOOK_BLOCK_INTERACT with a compact 16-byte WorldEvent.
pub fn on_block_interact(mut st: WaystoneState, _ev: marrow.WorldEvent) needs { marrow.Core } {
    st.interacts += 1u64
    marrow.Core.log(marrow.LogLevel.Info, "Waystone clicked")
}
```
:::

## 3. Commands and tab completion with cmd.CmdTree {#bukkit-commands}

Skip writing manual `if (args.length < 2)` ladders in `CommandExecutor` and a separate `TabCompleter`. `cmd.CmdTree` is a flat arena-backed Brigadier-style tree supporting `Literal`, `Selector` (`@p`, `@a`, `@s`, `@e`), `Enum`, `Word`, `Quoted`, `Greedy`, `Ident`, `Int`, `Long`, `Float`, `Double`, `BlockPos`, and `Vec3`. Set permission levels (`0..4`) with `set_perm`, numeric bounds with `set_range`, and get both `cmd.parse` and `cmd.suggest` tab completions from the same tree.

:::compare
```java label=Paper
public final class WarpCommand implements CommandExecutor, TabCompleter {
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1) return false;
        if (!sender.hasPermission("waystones.warp")) return true;
        if (args[0].equals("spawn") || args[0].equals("hub")) {
            p.sendMessage("Warping to " + args[0]);
            return true;
        }
        return false;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] args) {
        return args.length == 1 ? List.of("spawn", "hub") : List.of();
    }
}
```

```blood label=Marrow
namespace waystones

/// Handler ID for /warp <name>.
pub const CMD_WARP_GO: u32 = 1u32
/// Handler ID for /warp set <name> (operator level 2).
pub const CMD_WARP_SET: u32 = 2u32

/// Builds the /warp command tree for both parsing and tab completion.
pub fn build_commands() -> cmd.CmdTree {
    let t: cmd.CmdTree = cmd.CmdTree.new()
    let root: u32 = cmd.CmdTree.add_literal(mut t, "warp")
    cmd.CmdTree.add_child(mut t, cmd.ROOT_NODE, root)

    // /warp <spawn|hub>
    let dest: u32 = cmd.CmdTree.add_arg(mut t, "name", cmd.ArgKind.Enum)
    let presets: [str; 2] = ["spawn", "hub"]
    cmd.CmdTree.set_enum(mut t, dest, presets)
    cmd.CmdTree.set_exec(mut t, dest, CMD_WARP_GO)
    cmd.CmdTree.add_child(mut t, root, dest)

    // /warp set <name> (perm 2)
    let set_lit: u32 = cmd.CmdTree.add_literal(mut t, "set")
    cmd.CmdTree.set_perm(mut t, set_lit, 2u8)
    let set_name: u32 = cmd.CmdTree.add_arg(mut t, "name", cmd.ArgKind.Word)
    cmd.CmdTree.set_exec(mut t, set_name, CMD_WARP_SET)
    cmd.CmdTree.add_child(mut t, set_lit, set_name)
    cmd.CmdTree.add_child(mut t, root, set_lit)
    t
}

/// Parses an incoming command string inside HOOK_COMMAND_EXEC.
pub fn dispatch_command(tree: cmd.CmdTree, input: str, perm_level: u8) -> cmd.ParseResult {
    cmd.parse(tree, input, perm_level)
}
```
:::

## 4. Inventories and GUIs without chest-menu hacks {#bukkit-menus}

On Bukkit and Paper, building a menu means opening a fake 54-slot chest via `InventoryHolder` and defensively cancelling `InventoryClickEvent` (plus `InventoryDragEvent`, shift-clicks, and hotbar number keys) so players cannot steal button items. In Marrow, `storage.PlayerInvMirror` and `storage.apply_container_click` implement the complete `AbstractContainerMenu.doClick` matrix (`PickupLeft`, `PickupRight`, `QuickMoveShift`, `SwapHotbar`, `ThrowOne`, `ThrowAll`, `PickupAllDouble`, `CloneCreative`, `DragEndEven`, `DragEndOne`) with zero heap allocations and mass-conserving `InvDelta` output. On `side: .Both`, skip chest menus entirely for non-inventory screens and open a real `kit_vanilla` UI with `marrow.WorldWrite.open_screen`.

:::compare
```java label=Paper
@EventHandler
public void onMenuClick(InventoryClickEvent event) {
    if (!(event.getInventory().getHolder() instanceof WarpMenuHolder)) return;
    event.setCancelled(true);
    if (event.getRawSlot() == 13 && event.getWhoClicked() instanceof Player p) {
        p.closeInventory();
        p.performCommand("warp spawn");
    }
}
```

```blood label=Marrow
namespace waystones

/// Runs a real slot-container click with zero heap allocations and deduplicated deltas.
pub fn handle_vault_click(
    mut inv: storage.PlayerInvMirror,
    mut vault_slots: [storage.MirrorSlot],
    slot_idx: i32,
    kind: storage.ContainerClickKind,
    button: u8,
    rules: [storage.SlotGroupRule],
    mut out_deltas: [storage.InvDelta],
) -> storage.ClickOutcome {
    let empty_drag: [i32; 0] = []
    storage.apply_container_click(
        mut inv,
        mut vault_slots,
        slot_idx,
        kind,
        button,
        empty_drag,
        rules,
        mut out_deltas,
    )
}

/// On side: .Both, open a native screen instead of a fake chest inventory.
pub fn open_warp_screen(player_id: u32, dim: i32, x: i32, y: i32, z: i32) -> bool needs { marrow.WorldWrite } {
    marrow.WorldWrite.open_screen(player_id, 1u16, dim, x, y, z)
}
```
:::

## 5. Persistence: PersistentDataContainer to WorldSaveEnvelope {#bukkit-pdc}

Paper's `PersistentDataContainer` attaches string-keyed tags onto individual chunks, items, or entities, which works for tiny flags but scatters global server state across chunk files. Marrow gives every mod an authenticated `save.WorldSaveEnvelope` stored under `data/marrow/<mod_id>.msav` with atomic `.msav.tmp` writes, automatic `.msav.bak` recovery on corruption, and explicit `schema_version` upgrades via `save.SchemaMigrator`. Track dirty mods with `save.DirtySaveTracker` and persist through `marrow.Save.save_blob` without needing `.Fs`.

:::compare
```java label=Paper
NamespacedKey key = new NamespacedKey(plugin, "warp_blob");
PersistentDataContainer pdc = world.getPersistentDataContainer();
pdc.set(key, PersistentDataType.BYTE_ARRAY, encodedBytes);

byte[] loaded = pdc.get(key, PersistentDataType.BYTE_ARRAY);
```

```blood label=Marrow
namespace waystones

/// World-save blob identifier for the warp table.
pub const WARP_BLOB_KEY: u64 = 0x5741_5953_0000_0001u64

/// Wraps encoded warp bytes in a WorldSaveEnvelope and saves via the Save service.
pub fn save_warps(world_tick: u64, payload: [u8]) -> bool needs { marrow.Save } fails { save.SaveError } {
    let envelope_bytes: Vec<u8> = save.encode_world_save_envelope(
        "waystones",
        1u32,
        world_tick,
        payload,
        true,
    )?
    marrow.Save.save_blob(WARP_BLOB_KEY, envelope_bytes)
}

/// Loads the primary warp envelope and recovers automatically from backup bytes if damaged.
pub fn load_warps(primary: [u8], backup: [u8]) -> save.WorldSaveLoadResult {
    save.decode_world_save_with_fallback(primary, backup, "waystones", 4_194_304u64)
}
```
:::

## 6. Migration checklist {#bukkit-checklist}

:::steps
1. **Choose side: .Server or side: .Both**

   Replace `plugin.yml` or `paper-plugin.yml` with `marrow.blood`. Keep `.Server` for server-only rules, or pick `.Both` to add custom blocks, items, 3D models, and native `Mojangles` UIs.

2. **Replace @EventHandler and BukkitScheduler with hooks**

   Declare `.ServerTick`, `.BlockInteract`, `.CommandExec`, and `.WorldSave` in `marrow.blood`. Move repeating tasks into explicit tick counters inside `on_server_tick`.

3. **Port CommandExecutor strings to cmd.CmdTree**

   Define one flat command tree with `ArgKind`, `set_perm`, and `set_enum` so parsing (`cmd.parse`) and tab completion (`cmd.suggest`) stay in sync.

4. **Replace chest-GUI hacks and PDC blobs**

   Use `storage.PlayerInvMirror` + `storage.apply_container_click` for real container slots (or `marrow.WorldWrite.open_screen` for native screens), and `save.WorldSaveEnvelope` for crash-safe persistence.
:::
