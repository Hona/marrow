---
title: Your first command
description: Build /ember give @p blade and /ember color #38BDF8 with marrow/cmd: typed arguments, permissions, tab completion, and headless tests.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Register two slash commands inside one tree: `/ember give @p blade` (requires operator level `2`) and `/ember color #38BDF8` (updates the active slash color with tab-completed presets). Test both with `marrow test` and run them headlessly.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `package.blood` Add `Dep { name: "cmd", caps: [] }`
  - `commands.blood` `CmdTree`, permissions, and handler IDs
  - `commands_tests.blood` Checks parsing, denial, and tab suggestions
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

## 3. Test locally and run via marrow drive {#run}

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
