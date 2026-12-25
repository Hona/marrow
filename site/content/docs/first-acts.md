---
title: Acts
description: Let a player strike, dig, blink or raise a guard from a server hook with marrow.WorldWrite.act, and hear how it went from marrow.WorldRead.senses.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** A key that hurts and pushes back every hostile creature in front of the player. It works in singleplayer, for guests of a LAN world, and on a dedicated server that has the mod.

An **act** is one deed of a player with an area. The mod says what it wants. The host does the work, spreads it over ticks, and leaves alone what that player may not touch.

## 1. Declare the hooks and capabilities {#files}

Only server hooks may change the world. So the client hook sends a message, and the server hook acts for whoever sent it.

```blood title=shove/marrow.blood
Mod {
    id: "shove"
    name: "Shove"
    version: "0.1.0"
    side: .Both
    sdk: "^0.3.1"
    mc: ["26.4.1"]
    caps: [.Input, .Net, .WorldRead, .WorldWrite]
    hooks: [.ClientTick, .NetC2s]
    deps: []
}
```

## 2. Ask, check, act {#act}

```blood title=shove/lib.blood
namespace shove

priv fn channel() -> u64 {
    marrow.channel_hash("shove:cast")
}

/// Asks the server for a shove when G goes down.
pub fn on_client_tick() needs { marrow.Input, marrow.Net } {
    if marrow.Input.key_just_pressed(marrow.KEY_G) {
        let _sent: bool = marrow.Net.send_server(channel(), [1u8])
    }
}

/// Shoves for each player who asked and is not hungry.
pub fn on_net_c2s() needs { marrow.Net, marrow.WorldRead, marrow.WorldWrite } {
    let buf: [u8; 1] = [0u8; 1]
    while marrow.Net.recv(channel(), mut buf) is .Some((sender, _len)) {
        let .Some(v) = marrow.WorldRead.player_vitals(sender) else { continue }
        if v.food < 6u32 { continue }
        let p: marrow.Vec3d = marrow.WorldRead.player_pos(sender)
        let _reply: marrow.ActReply = marrow.WorldWrite.act(sender, marrow.Act.strike(marrow.Strike {
            id: 1u32
            at: [p.x, p.y + 1.0, p.z]
            radius: 5.0f32
            hurt: 4.0f32
            push: 16.0f32
            lift: 6.0f32
            flags: marrow.STRIKE_FOES
        }))
    }
}
```

> [!WARNING] A client can send anything
> The engine keeps an act within its limits and the rules of the world. Whether this player may cast this spell now (mana, cooldown, the item in the hand) is for your mod to check, in the server hook.

| Act | Does |
|---|---|
| `Act.strike(Strike { ... })` | Hurts, pushes, heals, burns or holds what is in a ball, a beam or a cone |
| `Act.dig(Dig { ... })` | Takes a ball or a beam out of the ground, or burns a cone of its surface; optional `only`, `never` and `drops` block-tag filters |
| `Act.bolt(at)` | Lightning that only shows and thunders |
| `Act.guard(amount, seconds)` | Keeps that much damage off the player |
| `Act.nudge(add, keep, soft)` | Changes the player's speed; with `soft` the next landing does not hurt |
| `Act.blink(id, to)` | Puts the player at a place, or at the nearest one before it with room |
| `Act.take(id, item, count)` | Takes items out of the player's hands |
| `Act.slow(id, rate, seconds)` | Slows time for up to 3 seconds, when nobody else is online |
| `Act.noise(Noise { ... })` | Lets creatures hear something: monsters come to look, animals run, sculk and wardens feel it |

`act` answers at once: `.Queued`, `.NoPlayer`, `.Invalid` (a number that is not finite), `.Full` (no room for more commands now) or `.Denied` (called from a client hook).

## 3. Hear how it went {#news}

Give an act an `id`, and its news comes with the next ticks. Each piece has a `number` that counts up, so remember the highest you have seen.

```blood
pub fn on_server_tick() needs { marrow.Core, marrow.WorldRead } {
    let ids: [u32; 64] = [0u32; 64]
    let n: u32 = marrow.WorldRead.player_list(mut ids)
    for i in 0u64..n.to_u64() {
        let .Some(s) = marrow.WorldRead.senses(ids[i]) else { continue }
        for news in s.news {
            if news.kind == .Hit { marrow.Core.log(.Info, "act ${news.id} hit ${news.hits}") }
        }
    }
}
```

To read a player's bounding box, held item, or UUID from a `player_list` entry, convert the `u32` ID with `marrow.player_entity(ids[i])` and pass the `ai.EntityId` to `WorldRead.entity_get`, `entity_item`, or `entity_uuid` (`LOCAL_PLAYER_ID` (`0`) maps to `ai.ENTITY_NULL`). Use `marrow.entity_player_id(id)` (`needs { WorldRead }`) to convert a live `ai.EntityId` back to `Option<u32>`; it returns `.Some(player_id)` only for a mirrored real player and `.None` for mobs, items, synthetic players, and unknown IDs. If you already hold an `EntityInfo`, check `(info.flags & marrow.ENTITY_FLAG_PLAYER) != 0u32`; to unpack a raw generation-1 network ID without `WorldRead`, use `marrow.entity_network_id(id)`.

An act that the host does not do gives news of the kind `.Refused` with the reason in `refusal`: `.Dead`, `.TooFar`, `.Protected`, `.Busy`, `.NotAlone`, `.Missing`, `.NoRoom` or `.UnknownTag`. An act without an `id` has no news, so its refusal goes to the log as `ACT_REFUSED`.

`senses` also has the brightness of the day, the rain, and what is left of the guard. News and the guard are only in it in server hooks, in singleplayer too. Send the client what it has to show.

## What the engine makes sure of {#limits}

- An act starts at most 256 blocks from its player and inside the world border. A player who is dead or a spectator does nothing.
- A dig leaves spawn protection, chests and everything else that holds something, and bedrock. In adventure mode it is refused. Drops follow the game rule for block drops.
- `Dig` takes three optional block-tag hashes (`prim.id_hash_full("ns:path")`, no leading `#`, `0` for none): `only`, `never` and `drops`. A block is affected only when it is in `only` (if set) and not in `never` (if set). This applies to dug blocks, crust, flung blocks, scheduled falling blocks, and detached plants or torches cleared by the dig. If the block supporting a spared torch or plant is dug, a later vanilla neighbor update (or an adjacent flung block) can still break it normally.
- Blocks matching `drops` (including detached dependents and cone-cleared non-solid blocks swept by the dig) are gathered into stacks like `DIG_ORES`. `drops` combines with `DIG_ORES` and `DIG_DROPS`, keeps its own 96-kind bucket, and spawns first under the 48-stack cap in encounter order.
- If any non-zero `only`, `never` or `drops` hash is not a bound block tag, the dig does nothing and reports `.Refused` with `.UnknownTag`.
- A strike hurts other players only where the pvp rule and their teams allow it, and never the pets of the one who strikes.
- All digs of a server together stop for the tick after 9 ms and go on in the next one. At most 12 digs and 64 strikes run at once, and at most 256 acts start in a tick.
