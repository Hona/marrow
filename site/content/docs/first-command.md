---
title: Your first command
description: Build /ember give @p blade and /ember color #38BDF8 with marrow/cmd: typed arguments, permissions, tab completion, and headless tests.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Register two slash commands inside one tree: `/ember give @p blade` (requires operator level `2`) and `/ember color #38BDF8` (updates the active slash color with tab-completed presets). Test both with `marrow test` and run them headlessly.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `package.blood` Add `Dep { name: "cmd", caps: [] }`
  - `commands.blood` `CmdTree`, permissions, and handler IDs
  - `commands_tests.blood` Checks parsing, denial, and tab suggestions
  - `hooks.blood` Runs the commands a player, the console, or a command block sends
:::

## 2. Build the command tree {#code}

`cmd.CmdTree` is a flat arena-backed Brigadier-style parser. Each node can be a `Literal`, `Selector` (`@p`, `@a`, `@s`, `@e`), `Enum`, `Word`, `Int`, `BlockPos`, or `Ident`, with a `min_perm` gate (`0..4`).

```blood title=ember/commands.blood
namespace ember

/// Handler ID for `/ember give <target> <item>`.
pub const CMD_GIVE: u32 = 1u32
/// Handler ID for `/ember color <hex>`.
pub const CMD_COLOR: u32 = 2u32

/// Builds the `/ember` command tree with permissions and completions.
pub fn build_commands() -> cmd.CmdTree {
    let t = cmd.CmdTree.new()
    let root = t.add_literal("ember")
    t.add_child(cmd.ROOT_NODE, root)

    // /ember give @p <blade|pedestal|forge>  (perm 2)
    let give = t.add_literal("give")
    t.set_perm(give, 2u8)
    let target = t.add_arg("target", cmd.ArgKind.Selector)
    let item = t.add_arg("item", cmd.ArgKind.Enum)
    t.set_enum(item, ["blade", "pedestal", "forge"])
    t.set_exec(item, CMD_GIVE)
    t.add_child(root, give)
    t.add_child(give, target)
    t.add_child(target, item)

    // /ember color <#DC1F3A|#38BDF8|#6BD586> (perm 0)
    let color = t.add_literal("color")
    let hex = t.add_arg("hex", cmd.ArgKind.Word)
    t.set_exec(hex, CMD_COLOR)
    t.add_child(root, color)
    t.add_child(color, hex)
    t
}
```

:::details Show unit test for parsing, permissions & tab completion
```blood title=ember/commands_tests.blood
namespace ember

test "parses /ember give, enforces perm, and suggests items" {
    let t = build_commands()

    let ok_res = cmd.parse(t, "ember give @p blade", 2u8)
    assert ok_res.ok
    assert ok_res.handler_id == CMD_GIVE

    let denied = cmd.parse(t, "ember give @p blade", 0u8)
    assert !denied.ok

    let color_res = cmd.parse(t, "ember color #38BDF8", 0u8)
    assert color_res.ok
    assert color_res.handler_id == CMD_COLOR

    let hints = cmd.suggest(t, "ember give @p ", 2u8)
    assert hints.len() == 3u64
}
```
:::

## 3. Run it when somebody types it {#hook}

Add `.CommandExec` to `hooks` and `.WorldRead` to `caps` in `marrow.blood`. The hook runs for commands from every player, operator or not, and from the console and command blocks. That includes commands of other mods and private ones such as `/msg`. `perm_level` is the sender's vanilla permission level, so pass it on and `cmd.parse` refuses `give` for players without level `2`. Call `cancel_event` only for your own command, or Minecraft answers that it does not know it.

```blood title=ember/hooks.blood
namespace ember

/// Runs `/ember ...`. A command that is refused or belongs to somebody else goes on to Minecraft.
pub fn on_command_exec() needs { marrow.Core } {
    let sent = marrow.current_command_event()
    let parsed = cmd.parse(build_commands(), sent.text, sent.perm_level)
    if !parsed.ok { return }
    marrow.Core.cancel_event()
    marrow.Core.log(.Info, "handler ${parsed.handler_id} for player ${sent.sender_id}")
}
```

## 4. Test locally and run via marrow drive {#run}

```sh title=Terminal
marrow test ember
marrow drive cmd "/ember give @p blade"
marrow drive cmd "/ember color #38BDF8"
marrow drive logs --since 0
```

:::compare
![Before · Crimson slash](/media/docs/first-command-compare-before.webp)

![After · Ice-blue slash](/media/docs/first-command-compare-after.webp)
:::

Live command feedback plate paired with crimson versus ice-blue additive slash bursts.

## 5. Client-only commands {#client-command}

To handle a command strictly on the client, including on servers without your mod, add `.ClientCommand` to `hooks` and `.Input` to `caps` in `marrow.blood`. `on_client_command` runs once before a player-typed command is signed or sent, with `marrow.Core.command_text()` holding the text without its leading `/` (a double-slash command like `//set` keeps its second `/`). Call `marrow.Core.cancel_event()` to keep the command on the client so nothing is sent to the server.

```blood title=mymod/client_cmd.blood
namespace mymod

/// Intercepts `/mymod ...` before it leaves the client.
pub fn on_client_command() needs { marrow.Core } {
    let text: str = marrow.Core.command_text()
    let parsed = cmd.parse(build_commands(), text, 0u8)
    if !parsed.ok { return }
    marrow.Core.cancel_event()
    marrow.Core.log(.Info, "handled client command ${parsed.handler_id}")
}
```

`on_client_command` is never dispatched on dedicated servers, does not fire for server-sent click-event commands (`sendUnattendedCommand`), and skips commands sent by mods via `Ui.send_chat("/...")` so forwarding cannot loop. It reads from a separate client mailbox, so it never collides with server-side `on_command_exec` in singleplayer.

## 6. Tab completion in `marrow.blood` and at runtime {#tab-completion}

Declare your command tree in `marrow.blood` under `commands` so Minecraft registers it into Brigadier (server `Commands` or client `SuggestionBox`). Each `Arg` accepts a fixed `suggestions` list (up to `128` words, `128` UTF-8 bytes each), a built-in `suggest` source (`.Items`, `.Entities`, `.Players`, or `.Blocks`), or both:

```blood title=marrow.blood
commands: [
    Command {
        name: "home"
        side: .Server
        children: [
            Arg { name: "name", kind: .Word, executable: true }
        ]
    },
    Command {
        name: "inspect"
        side: .Server
        children: [
            Arg { name: "item", kind: .Ident, suggest: .Items, executable: true }
        ]
    },
    Command {
        name: "calc"
        side: .Client
        children: [
            Literal { name: "custom", children: [
                Literal { name: "remove", children: [
                    Arg { name: "name", kind: .Word, executable: true }
                ] }
            ] }
        ]
    }
]
```

Use `kind: .Ident` (or `.String` / `.Greedy`) with `suggest: .Items`, `.Entities`, or `.Blocks` because `.Word` does not accept `:` in `namespace:path` identifiers.

For words only known while the game runs, call `marrow.Core.command_suggestions_set(command, argument, player_id, words)` with one word per line (`\n` or `\r\n`, empty lines skipped). It lives on `Core` instead of `WorldWrite` so client-only mods (with only `.Input`) and read-only server command mods (with only `.WorldRead`) can update their own completions without requesting `.WorldWrite`. The host answers Tab from its cached copy without calling your mod per key press:

```blood title=homes/hooks.blood
// Per-player server override for /home <name> (cleared automatically when the player leaves).
let _ok: bool = marrow.Core.command_suggestions_set("home", "name", player_id, "base\nmine\n")

// Shared client-only list scoped to one subcommand path (player_id must be 0 on .Client commands).
let _ok_cli: bool = marrow.Core.command_suggestions_set("calc custom remove", "name", 0u32, "tau\nphi")

// Empty string clears the override and falls back to the shared list or manifest suggestions.
let _cleared: bool = marrow.Core.command_suggestions_set("home", "name", player_id, "")
```

- **Ownership and side:** A mod may only update commands it owns in `marrow.blood`, on the matching side (`side: .Server` on server hooks when not connected to a remote server, `side: .Client` on client or lifecycle hooks with `player_id == 0`). Denied in `.AudioTick` and background `on_job` workers.
- **Precedence:** Exact parent path beats the root name, and a non-zero `player_id` override beats the shared `0` default. Aliases inherit the canonical root's completions.
- **Supported argument kinds:** `.Word`, `.String`, `.Greedy`, `.Ident`, `.Int`, `.Long`, `.Float`, `.Double`, and `.Uuid`, plus any `Arg` that declares static `suggestions` or `suggest`. Plain `.Bool`, `.BlockPos`, `.Vec3`, `.Player`, `.Players`, `.Entity`, and `.Entities` keep vanilla's client-side completions.
- **Limits and cleanup:** Up to `128` words, `128` UTF-8 bytes per word, and `16,640` raw bytes per call; control characters and invalid UTF-8 are rejected without changing the existing list. Cached entries are capped at `512` (`1 MiB`) per mod slot and `4,096` (`8 MiB`) globally. Per-player entries clear on player leave, server entries clear on server stop and world load, and all entries for a slot clear on unload, reload, disable, quarantine, pack swap, and shutdown.
