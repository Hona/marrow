---
title: Advancements & quests
description: Unlock First Spark when a player crafts an Ember Blade using marrow/progress, drain the toast queue, claim rewards once, and capture the toast screenshot headlessly.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Unlock **First Spark** when a player crafts an **Ember Blade** (`ember:blade`), reveal a follow-up quest (**Kiln Master**), show a native toast plate, and claim the XP reward at most once. Then trigger the craft headlessly with `marrow drive act` (`click_slot`).

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Include `.Hud` in `caps`; hooks `.Init`, `.ClientTick`, `.Hud2d`
  - `package.blood` Add `progress`, `content`, and `marrow` deps (`caps: []`)
  - `quests.blood` `AdvTree` DAG, `TriggerRule`, toast queue, and idempotent reward claim
  - `quests_tests.blood` Checks DAG validity, craft trigger, toast FIFO, and single claim
:::

## 2. Build the DAG and craft trigger {#code}

`progress.AdvTree` stores every advancement as a flat struct with up to 4 parent indices. Call `validate_acyclic` once on startup so a bad parent link can never form a cycle. `PlayerProgress.claim_reward` flips the claim bit strictly once, even if an admin revokes and re-grants the criterion later.

```blood title=ember/quests.blood
namespace ember

/// Trigger rule kind fired when a player crafts an item.
pub const TRIG_CRAFT: u16 = 1u16

/// Node index for the root "First Spark" advancement.
pub const ADV_FIRST_SPARK: u32 = 0u32

/// Node index for the child "Kiln Master" quest.
pub const ADV_KILN_MASTER: u32 = 1u32

/// XP granted once when claiming "First Spark".
pub const FIRST_SPARK_XP: u32 = 25u32

/// Builds Ember's two-node advancement DAG.
pub fn build_quest_tree() -> progress.AdvTree {
    let tree: progress.AdvTree = progress.AdvTree.new()

    let spark: progress.AdvNode = progress.AdvNode.task(
        1u32,
        content.id_hash("ember", "first_spark"),
        1u8,
    )
    spark.xp_reward = FIRST_SPARK_XP
    spark.show_toast = true
    let _: u32 = tree.add(spark)

    let kiln: progress.AdvNode = progress.AdvNode.task(
        2u32,
        content.id_hash("ember", "kiln_master"),
        1u8,
    )
    kiln.parent_count = 1u8
    kiln.parents = [ADV_FIRST_SPARK, 0u32, 0u32, 0u32]
    kiln.frame = progress.AdvFrame.Goal
    kiln.xp_reward = 100u32
    kiln.hidden_until_parent = true
    let _: u32 = tree.add(kiln)
    tree
}

/// Returns the trigger rule table mapping crafted items to advancement criteria.
pub fn craft_rules() -> [progress.TriggerRule; 1] {
    [
        progress.TriggerRule {
            kind: TRIG_CRAFT,
            target_hash: content.id_hash("ember", "blade"),
            node_idx: ADV_FIRST_SPARK,
            crit_bit: 0u8,
        },
    ]
}

/// Dispatches a crafted item hash and returns how many criteria changed state.
pub fn on_item_crafted(
    tree: progress.AdvTree,
    mut prog: progress.PlayerProgress,
    item_hash: u64,
    tick: u64,
) -> u32 {
    let rules: [progress.TriggerRule; 1] = craft_rules()
    progress.match_triggers(tree, rules, mut prog, TRIG_CRAFT, item_hash, tick)
}

/// Draws a sharp native Minecraft toast plate for a newly unlocked node.
pub fn draw_toast(node_idx: u32) needs { marrow.Ui } {
    if node_idx != ADV_FIRST_SPARK {
        return
    }
    let th = kit_vanilla.VanillaTheme.dark()
    kit_vanilla.container_panel_sdk(th, "ember:toast", "Advancement Made!", marrow.rect(12.0f32, 12.0f32, 196.0f32, 46.0f32))
    marrow.Ui.glyph_run("ember:toast:name", "First Spark (+${FIRST_SPARK_XP} XP)", 20.0f32, 34.0f32, 0u8, 1.0f32, 0xFFDF6BFFu32, marrow.GLYPH_FLAG_SHADOW)
}
```

:::details Show quests_tests.blood (DAG, craft trigger, single claim)
```blood title=ember/quests_tests.blood
namespace ember

test "crafting Ember Blade unlocks First Spark, queues toast, and claims once" {
    let tree: progress.AdvTree = build_quest_tree()
    assert tree.validate_acyclic()

    let prog: progress.PlayerProgress = progress.PlayerProgress.new(tree.len())
    assert !progress.is_visible(tree, prog.done.view_of(), ADV_KILN_MASTER)
    assert !prog.claim_reward(ADV_FIRST_SPARK)

    // Craft an Ember Blade at tick 120.
    let blade: u64 = content.id_hash("ember", "blade")
    assert on_item_crafted(tree, mut prog, blade, 120u64) == 1u32
    assert prog.is_done(ADV_FIRST_SPARK)
    assert progress.is_visible(tree, prog.done.view_of(), ADV_KILN_MASTER)

    // Toast queue fires once in FIFO order.
    let toasts: Vec<u32> = Vec.new<u32>()
    prog.drain_toasts(mut toasts)
    assert toasts.len() == 1u64
    assert toasts[0u64] == ADV_FIRST_SPARK

    // Idempotent reward claim: first succeeds, second returns false.
    assert prog.claim_reward(ADV_FIRST_SPARK)
    assert !prog.claim_reward(ADV_FIRST_SPARK)
    assert prog.is_reward_claimed(ADV_FIRST_SPARK)
}
```
:::

## 3. Test and fuse {#build}

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Hot-reload the reward with marrow dev {#tweak}

Run `marrow dev ember`, raise `FIRST_SPARK_XP` from `25u32` to `100u32`, and save. The next toast shows `+100 XP` without restarting the client.

```blood title=ember/quests.blood
// Before:
// pub const FIRST_SPARK_XP: u32 = 25u32
// After:
pub const FIRST_SPARK_XP: u32 = 100u32
```

## 5. Craft headlessly and capture the toast {#drive}

Grant the ingredients, take the crafted blade via `marrow drive act` (`click_slot`), inspect `marrow drive tree` for `ember:toast`, and save a UI-stage screenshot. Over MCP, send the same `give` and `click_slot` calls through `mc_act`.

:::tabs
```sh label=CLI
marrow drive act '{"type":"give","id":"ember:ingot","count":2}'
marrow drive act '{"type":"give","id":"minecraft:stick","count":1}'
marrow drive act '{"type":"click_slot","screen_id":1,"rev":1,"region":"result","index":0,"action":"quick_move"}'
marrow drive wait --frames 4
marrow drive tree
marrow drive shot --stage ui -o first-spark-toast.png
```

```json label=MCP
[
  { "tool": "mc_act", "arguments": { "type": "give", "id": "ember:ingot", "count": 2 } },
  { "tool": "mc_act", "arguments": { "type": "give", "id": "minecraft:stick", "count": 1 } },
  { "tool": "mc_act", "arguments": { "type": "click_slot", "screen_id": 1, "rev": 1, "region": "result", "index": 0, "action": "quick_move" } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_tree", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]
```
:::

![First Spark advancement toast](/media/docs/first-advancement-toast.webp)

Integer-aligned First Spark advancement toast rendered on an earlier Marrow build (Minecraft 26.1.2; 26.4.1 recapture pending).
