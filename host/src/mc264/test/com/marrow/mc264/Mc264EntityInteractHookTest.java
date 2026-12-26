package com.marrow.mc264;

import com.marrow.hostcore.EntityAliasCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public final class Mc264EntityInteractHookTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264EntityInteractHookTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264EntityInteractHookTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    public static void main(String[] args) throws Exception {
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[Mc264EntityInteractHookTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        BootstrapRunner.run();
        System.out.println("[Mc264EntityInteractHookTest] PASS (" + checks + " checks)");
    }

    private static final class BootstrapRunner {
        private static Object unsafe;
        private static long tick = 100L;

        private static final class TestServerLevel extends ServerLevel {
            Map<Integer, Entity> entitiesById;

            TestServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public long getGameTime() {
                return tick;
            }

            @Override
            public Entity getEntity(int id) {
                return entitiesById != null ? entitiesById.get(id) : null;
            }
        }

        private static final class TestClientLevel extends ClientLevel {
            TestClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public long getGameTime() {
                return tick;
            }
        }

        private static <T> T alloc(Class<T> c) throws Exception {
            return c.cast(Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, c));
        }

        private static void setField(Object o, Class<?> c, String name, Object val) throws Exception {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, val);
        }

        private static Zombie makeZombie(boolean client) throws Exception {
            TestClientLevel lvl = alloc(TestClientLevel.class);
            setField(lvl, Level.class, "isClientSide", client);
            setField(lvl, Level.class, "random", RandomSource.create(1L));
            setField(lvl, Level.class, "dimension", Level.OVERWORLD);
            Zombie zombie = new Zombie(EntityTypes.ZOMBIE, lvl);
            zombie.setId(42);
            return zombie;
        }

        private static ServerPlayer makePlayer(ServerLevel serverLevel, Entity dataSource) throws Exception {
            ServerPlayer player = alloc(ServerPlayer.class);
            setField(player, Entity.class, "id", 7);
            setField(player, Entity.class, "level", serverLevel);
            setField(player, Entity.class, "entityData", dataSource.getEntityData());
            setField(player, Player.class, "abilities", new Abilities());
            ServerPlayerGameMode gm = alloc(ServerPlayerGameMode.class);
            setField(gm, ServerPlayerGameMode.class, "gameModeForPlayer", GameType.SURVIVAL);
            setField(player, ServerPlayer.class, "gameMode", gm);
            EntityEquipment eq = new EntityEquipment();
            Inventory inv = new Inventory(player, eq);
            inv.setSelectedSlot(0);
            inv.setItem(0, new ItemStack(Items.ENDER_PEARL));
            inv.setItem(Inventory.SLOT_OFFHAND, new ItemStack(Items.BREAD));
            setField(player, LivingEntity.class, "equipment", eq);
            setField(player, Player.class, "inventory", inv);
            return player;
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(BuiltInRegistries.ITEM, false);
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(BuiltInRegistries.ITEM, new IdentityHashMap<>());

            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            unsafe = uf.get(null);

            NativeBackend real = NativeBackend.create();
            int[] events = new int[1];
            boolean[] cancelNext = { true, true };
            NativeBackend mod = (NativeBackend) Proxy.newProxyInstance(
                Mc264EntityInteractHookTest.class.getClassLoader(),
                new Class<?>[] { NativeBackend.class },
                (p, m, a) -> {
                    if (m.getName().equals("isBound")) {
                        return true;
                    }
                    if (m.getName().equals("setConfig")) {
                        return 0;
                    }
                    if (m.getName().equals("dispatch")) {
                        if ((Long) a[1] != HostAbi.HOOK_ENTITY_INTERACT) {
                            return 0;
                        }
                        int idx = events[0]++;
                        boolean cancel = idx < cancelNext.length ? cancelNext[idx] : true;
                        return cancel ? HostAbi.OUT_CANCEL_EVENT : 0;
                    }
                    try {
                        return m.invoke(real, a);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            );

            Path tmp = Files.createTempDirectory("mc264-entity-interact-hook");
            HostCoreRuntime rt = new HostCoreRuntime(mod, tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                adapter.install();
                setField(rt, HostCoreRuntime.class, "initialized", true);
                setField(rt, HostCoreRuntime.class, "activeHooksMask", HostAbi.HOOK_ENTITY_INTERACT);
                Field hf = HostCoreRuntime.class.getDeclaredField("hostFrame");
                hf.setAccessible(true);
                ((OffHeapRegion) hf.get(rt)).putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ENTITY_INTERACT);

                TestServerLevel serverLevel = alloc(TestServerLevel.class);
                serverLevel.entitiesById = new HashMap<>();
                setField(serverLevel, Level.class, "isClientSide", false);
                setField(serverLevel, Level.class, "dimension", Level.OVERWORLD);

                Zombie serverMob = makeZombie(false);
                Zombie clientMob = makeZombie(true);
                ServerPlayer player = makePlayer(serverLevel, serverMob);

                checkEq(InteractionResult.PASS, clientMob.interact(player, InteractionHand.MAIN_HAND, Vec3.ZERO),
                    "vanilla zombie client interact with ender pearl returns PASS");

                InteractionResult mainRes = Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.MAIN_HAND, Vec3.ZERO);
                checkEq(1, events[0], "main-hand onPlayerInteractOn fires mod once");
                checkEq(InteractionResult.SUCCESS_SERVER, mainRes, "handled onPlayerInteractOn returns SUCCESS_SERVER");
                InteractionResult mainUse = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, player.getItemInHand(InteractionHand.MAIN_HAND), InteractionHand.MAIN_HAND);
                checkEq(InteractionResult.PASS, mainUse, "main-hand ender pearl use suppressed after HOOK_ENTITY_INTERACT");

                InteractionResult offRes = Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.OFF_HAND, Vec3.ZERO);
                checkEq(1, events[0], "same-tick offhand onPlayerInteractOn does not fire mod twice");
                checkEq(InteractionResult.PASS, offRes, "suppressed offhand onPlayerInteractOn returns PASS");
                check(!(offRes instanceof InteractionResult.Success),
                    "suppressed offhand is not Success (no swing or advancement trigger)");
                InteractionResult offUse = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, player.getItemInHand(InteractionHand.OFF_HAND), InteractionHand.OFF_HAND);
                checkEq(InteractionResult.PASS, offUse, "offhand bread use suppressed after main-hand HOOK_ENTITY_INTERACT");

                tick = 110L;
                events[0] = 0;
                cancelNext[0] = false;
                cancelNext[1] = true;
                InteractionResult passMain = Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.MAIN_HAND, Vec3.ZERO);
                checkEq(1, events[0], "unhandled main-hand fires mod once");
                checkEq(null, passMain, "unhandled main-hand returns null to run vanilla");
                InteractionResult handledOff = Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.OFF_HAND, Vec3.ZERO);
                checkEq(2, events[0], "offhand runs when main-hand was unhandled");
                checkEq(InteractionResult.SUCCESS_SERVER, handledOff, "handled offhand returns SUCCESS_SERVER");
                InteractionResult suppressedOffUse = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, player.getItemInHand(InteractionHand.OFF_HAND), InteractionHand.OFF_HAND);
                checkEq(InteractionResult.PASS, suppressedOffUse, "offhand held item suppressed when offhand handled");

                Identifier wandId = Identifier.parse("ei:wand");
                ResourceKey<Item> wandKey = ResourceKey.create(Registries.ITEM, wandId);
                MarrowItem wand = Registry.register(
                    BuiltInRegistries.ITEM, wandKey,
                    new MarrowItem(0, 0, new Item.Properties().setId(wandKey), rt)
                );
                BuiltInRegistries.ITEM.getOrThrow(wandKey).bindComponents(DataComponentMap.EMPTY);
                ItemStack wandStack = new ItemStack(wand);

                tick = 120L;
                events[0] = 0;
                cancelNext[0] = true;
                cancelNext[1] = true;
                InteractionResult itemRes = wand.interactLivingEntity(wandStack, player, serverMob, InteractionHand.MAIN_HAND);
                checkEq(1, events[0], "MarrowItem.interactLivingEntity fires mod once");
                checkEq(InteractionResult.SUCCESS_SERVER, itemRes, "handled MarrowItem.interactLivingEntity returns SUCCESS_SERVER");
                InteractionResult wandAirUse = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, wandStack, InteractionHand.MAIN_HAND);
                checkEq(InteractionResult.PASS, wandAirUse, "main-hand item use suppressed after MarrowItem.interactLivingEntity");
                InteractionResult offAfterItem = Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.OFF_HAND, Vec3.ZERO);
                checkEq(1, events[0], "same-tick offhand suppressed after MarrowItem.interactLivingEntity");
                checkEq(InteractionResult.PASS, offAfterItem, "suppressed offhand after item interact returns PASS");
                InteractionResult offUseAfterItem = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, player.getItemInHand(InteractionHand.OFF_HAND), InteractionHand.OFF_HAND);
                checkEq(InteractionResult.PASS, offUseAfterItem, "offhand held item suppressed after MarrowItem.interactLivingEntity");

                tick = 130L;
                events[0] = 0;
                rt.recordSuppressedOffhandUse(player.getId(), tick);
                InteractionResult directOffItem = wand.interactLivingEntity(
                    wandStack, player, serverMob, InteractionHand.OFF_HAND);
                checkEq(0, events[0], "suppressed direct offhand MarrowItem.interactLivingEntity skips mod");
                checkEq(InteractionResult.PASS, directOffItem,
                    "suppressed direct offhand MarrowItem.interactLivingEntity returns PASS");

                tick = 140L;
                events[0] = 0;
                setField(rt, HostCoreRuntime.class, "activeHooksMask", 0L);
                ((OffHeapRegion) hf.get(rt)).putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                rt.recordSuppressedOffhandUse(player.getId(), tick);
                InteractionResult offWithoutHook = Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.OFF_HAND, Vec3.ZERO);
                checkEq(InteractionResult.PASS, offWithoutHook,
                    "offhand suppressed at Player.interactOn head even when HOOK_ENTITY_INTERACT is inactive");
                checkEq(0, events[0], "inactive HOOK_ENTITY_INTERACT does not dispatch");
                checkEq(null, Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.OFF_HAND, Vec3.ZERO),
                    "offhand latch is consume-once when HOOK_ENTITY_INTERACT is inactive");
                checkEq(null, Mc264EntityInspect.onPlayerInteractOn(
                    player, serverMob, InteractionHand.MAIN_HAND, Vec3.ZERO),
                    "main-hand passes through when HOOK_ENTITY_INTERACT is inactive");

                // #847: ENTITY_FLAG_PLAYER is set only for real (non-synthetic) players.
                Field fh = Entity.class.getDeclaredField("fluidInteraction");
                fh.setAccessible(true);
                Object emptyFluids = fh.get(serverMob);
                setField(player, Entity.class, "fluidInteraction", emptyFluids);
                check(Mc264EntityInspect.isRealPlayer(player), "ServerPlayer is a real player");
                int pFlags = Mc264EntityInspect.extraEntityFlags(player);
                check((pFlags & Mc264EntityInspect.ENTITY_FLAG_PLAYER) != 0, "ServerPlayer sets ENTITY_FLAG_PLAYER");
                check((pFlags & Mc264EntityInspect.ENTITY_FLAG_LIVING) != 0, "ServerPlayer sets ENTITY_FLAG_LIVING");
                check((pFlags & Mc264EntityInspect.ENTITY_FLAG_MOB) == 0, "ServerPlayer clears ENTITY_FLAG_MOB");

                RemotePlayer remotePlayer = alloc(RemotePlayer.class);
                check(Mc264EntityInspect.isRealPlayer(remotePlayer), "client RemotePlayer is a real player");

                check(!Mc264EntityInspect.isRealPlayer(serverMob), "Zombie is not a real player");
                int zFlags = Mc264EntityInspect.extraEntityFlags(serverMob);
                check((zFlags & Mc264EntityInspect.ENTITY_FLAG_PLAYER) == 0, "Zombie clears ENTITY_FLAG_PLAYER");
                check((zFlags & Mc264EntityInspect.ENTITY_FLAG_LIVING) != 0, "Zombie sets ENTITY_FLAG_LIVING");
                check((zFlags & Mc264EntityInspect.ENTITY_FLAG_MOB) != 0, "Zombie sets ENTITY_FLAG_MOB");

                ArmorStand stand = new ArmorStand(EntityTypes.ARMOR_STAND, serverMob.level());
                stand.setId(43);
                check(!Mc264EntityInspect.isRealPlayer(stand), "ArmorStand is not a real player");
                int sFlags = Mc264EntityInspect.extraEntityFlags(stand);
                check((sFlags & Mc264EntityInspect.ENTITY_FLAG_PLAYER) == 0, "ArmorStand clears ENTITY_FLAG_PLAYER");
                check((sFlags & Mc264EntityInspect.ENTITY_FLAG_LIVING) != 0, "ArmorStand sets ENTITY_FLAG_LIVING");
                check((sFlags & Mc264EntityInspect.ENTITY_FLAG_MOB) == 0, "ArmorStand clears ENTITY_FLAG_MOB");

                ItemEntity itemEnt = new ItemEntity(serverMob.level(), 0.0, 64.0, 0.0, new ItemStack(Items.BREAD));
                itemEnt.setId(44);
                check(!Mc264EntityInspect.isRealPlayer(itemEnt), "ItemEntity is not a real player");
                int iFlags = Mc264EntityInspect.extraEntityFlags(itemEnt);
                check((iFlags & Mc264EntityInspect.ENTITY_FLAG_PLAYER) == 0, "ItemEntity clears ENTITY_FLAG_PLAYER");
                check((iFlags & Mc264EntityInspect.ENTITY_FLAG_LIVING) == 0, "ItemEntity clears ENTITY_FLAG_LIVING");

                Class<?> synthCls;
                try {
                    synthCls = Class.forName("com.marrow.mc264.MarrowSyntheticPlayer", false,
                        Mc264FakePlayer.class.getClassLoader());
                } catch (ClassNotFoundException e) {
                    synthCls = java.lang.invoke.MethodHandles.lookup()
                        .defineClass(Mc264FakePlayer.buildSyntheticPlayerClassBytes());
                }
                ServerPlayer synth = (ServerPlayer) alloc(synthCls);
                setField(synth, Entity.class, "id", 45);
                setField(synth, Entity.class, "level", serverLevel);
                setField(synth, Entity.class, "entityData", serverMob.getEntityData());
                setField(synth, Entity.class, "fluidInteraction", emptyFluids);
                check(Mc264FakePlayer.isSyntheticPlayer(synth), "MarrowSyntheticPlayer flagged synthetic");
                check(!Mc264EntityInspect.isRealPlayer(synth), "MarrowSyntheticPlayer is not a real player");
                int syFlags = Mc264EntityInspect.extraEntityFlags(synth);
                check((syFlags & Mc264EntityInspect.ENTITY_FLAG_PLAYER) == 0,
                    "MarrowSyntheticPlayer clears ENTITY_FLAG_PLAYER");
                check(!Mc264EntityInspect.isRealPlayer(null), "null is not a real player");

                // #1058: ENTITY_FLAG_JUMPING tracks LivingEntity.isJumping() (plus ServerPlayer jump input).
                check(!Mc264EntityInspect.isLivingJumping(null), "null is not jumping");
                check((zFlags & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0, "Zombie starts not jumping");
                check((sFlags & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0, "ArmorStand starts not jumping");
                check((iFlags & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0, "ItemEntity clears ENTITY_FLAG_JUMPING");
                check((pFlags & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0, "ServerPlayer starts not jumping");
                check((syFlags & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0,
                    "MarrowSyntheticPlayer with null input clears ENTITY_FLAG_JUMPING");

                serverMob.setJumping(true);
                check((Mc264EntityInspect.extraEntityFlags(serverMob) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) != 0,
                    "Zombie sets ENTITY_FLAG_JUMPING when isJumping()");
                serverMob.setJumping(false);
                check((Mc264EntityInspect.extraEntityFlags(serverMob) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0,
                    "Zombie clears ENTITY_FLAG_JUMPING when setJumping(false)");

                Slime slime = new Slime(EntityTypes.SLIME, serverMob.level());
                slime.setId(47);
                check((Mc264EntityInspect.extraEntityFlags(slime) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0,
                    "Slime starts not jumping");
                slime.getJumpControl().jump();
                slime.getJumpControl().tick();
                check(slime.isJumping(), "Slime JumpControl.tick sets isJumping() for the jump tick");
                check((Mc264EntityInspect.extraEntityFlags(slime) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) != 0,
                    "Slime sets ENTITY_FLAG_JUMPING after JumpControl.tick");
                slime.getJumpControl().tick();
                check(!slime.isJumping(), "Slime next JumpControl.tick clears isJumping()");
                check((Mc264EntityInspect.extraEntityFlags(slime) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0,
                    "Slime clears ENTITY_FLAG_JUMPING on the next JumpControl.tick");

                player.setJumping(true);
                check((Mc264EntityInspect.extraEntityFlags(player) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) != 0,
                    "ServerPlayer sets ENTITY_FLAG_JUMPING when isJumping()");
                player.setJumping(false);
                player.setLastClientInput(new Input(false, false, false, false, true, false, false));
                check((Mc264EntityInspect.extraEntityFlags(player) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) != 0,
                    "ServerPlayer sets ENTITY_FLAG_JUMPING when jump input is held");
                player.setLastClientInput(Input.EMPTY);
                check((Mc264EntityInspect.extraEntityFlags(player) & Mc264EntityInspect.ENTITY_FLAG_JUMPING) == 0,
                    "ServerPlayer clears ENTITY_FLAG_JUMPING when jump input is released");

                // #996: WorldWrite.entity_set_age applies AgeableMob.setAge cleanly on server entities.
                Sheep sheep = new Sheep(EntityTypes.SHEEP, serverMob.level());
                sheep.setId(46);
                sheep.setInLoveTime(600);
                check(Mc264ExplosionAnimalOps.applyEntitySetAge(sheep, 12_000), "sheep set cooldown");
                checkEq(12_000, sheep.getAge(), "sheep age 12000");
                check(!sheep.isBaby(), "sheep adult on positive age");
                check(!sheep.isInLove(), "sheep love cleared on non-zero age");
                check(Mc264ExplosionAnimalOps.applyEntitySetAge(sheep, -24_000), "sheep set baby");
                checkEq(-24_000, sheep.getAge(), "sheep age -24000");
                check(sheep.isBaby(), "sheep isBaby on negative age");
                sheep.setAgeLocked(true);
                check(Mc264ExplosionAnimalOps.applyEntitySetAge(sheep, -12_000), "sheep set age while locked");
                checkEq(-12_000, sheep.getAge(), "sheep locked age updated");
                check(sheep.isAgeLocked(), "sheep AGE_LOCKED preserved");
                check(Mc264ExplosionAnimalOps.applyEntitySetAge(sheep, 0), "sheep set adult 0");
                checkEq(0, sheep.getAge(), "sheep age 0");
                check(!sheep.isBaby(), "sheep adult after crossing 0");
                check(sheep.isAgeLocked(), "sheep AGE_LOCKED untouched on 0");
                sheep.setInLoveTime(300);
                check(Mc264ExplosionAnimalOps.applyEntitySetAge(sheep, 0), "sheep set 0 keeps love");
                checkEq(300, sheep.getInLoveTime(), "sheep inLove preserved when age == 0");

                // Dead, removed, and client-side AgeableMob are rejected.
                sheep.setHealth(0.0f);
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(sheep, 6_000), "dead sheep rejected");
                Sheep removedSheep = new Sheep(EntityTypes.SHEEP, serverMob.level());
                removedSheep.discard();
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(removedSheep, 6_000), "removed sheep rejected");
                Sheep clientSheep = new Sheep(EntityTypes.SHEEP, clientMob.level());
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(clientSheep, 6_000), "client sheep rejected");

                // AgeableMob with canBeABaby() == false accepts age >= 0 and rejects age < 0.
                Parrot parrot = new Parrot(EntityTypes.PARROT, serverMob.level());
                check(!parrot.canBeABaby(), "parrot cannot be a baby");
                check(Mc264ExplosionAnimalOps.applyEntitySetAge(parrot, 6_000), "parrot accepts positive age");
                checkEq(6_000, parrot.getAge(), "parrot age 6000");
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(parrot, -1), "parrot rejects negative age");
                checkEq(6_000, parrot.getAge(), "parrot age unchanged after reject");

                // Non-AgeableMob entities are rejected.
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(serverMob, 6_000), "zombie rejected");
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(stand, 0), "armor stand rejected");
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(itemEnt, 0), "item entity rejected");
                check(!Mc264ExplosionAnimalOps.applyEntitySetAge(player, 0), "player rejected");

                // #1031: WorldRead.entity_eye_height encodes Entity.getEyeHeight() for babies, poses, and scale,
                // and returns absent for null/removed/invalid/off-thread/non-finite/negative values.
                byte[] eyeOut = new byte[PlayerOpsCodec.ENTITY_EYE_HEIGHT_RESP_BYTES];
                byte[] eyeIn = new byte[PlayerOpsCodec.ENTITY_EYE_HEIGHT_REQ_BYTES];
                Zombie eyeZombie = new Zombie(EntityTypes.ZOMBIE, serverMob.level());
                eyeZombie.setId(101);
                float adultZombieEye = eyeZombie.getEyeHeight();
                check(adultZombieEye > 1.0f, "adult zombie eye height > 1.0");
                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(eyeZombie, eyeOut), "adult zombie encoded len");
                checkEq((byte) 1, eyeOut[0], "adult zombie present");
                checkEq(Float.floatToRawIntBits(adultZombieEye), PlayerOpsCodec.le32(eyeOut, 1), "adult zombie eye bits");

                eyeZombie.setBaby(true);
                eyeZombie.refreshDimensions();
                float babyZombieEye = eyeZombie.getEyeHeight();
                check(babyZombieEye > 0.0f && babyZombieEye < adultZombieEye, "baby zombie eye height smaller than adult");
                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(eyeZombie, eyeOut), "baby zombie encoded len");
                checkEq(Float.floatToRawIntBits(babyZombieEye), PlayerOpsCodec.le32(eyeOut, 1), "baby zombie eye bits");

                eyeZombie.setBaby(false);
                eyeZombie.setPose(Pose.SLEEPING);
                eyeZombie.refreshDimensions();
                float sleepingEye = eyeZombie.getEyeHeight();
                check(sleepingEye < babyZombieEye, "sleeping zombie eye height smaller than baby");
                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(eyeZombie, eyeOut), "sleeping zombie encoded len");
                checkEq(Float.floatToRawIntBits(sleepingEye), PlayerOpsCodec.le32(eyeOut, 1), "sleeping zombie eye bits");

                eyeZombie.setPose(Pose.STANDING);
                Objects.requireNonNull(eyeZombie.getAttribute(Attributes.SCALE)).setBaseValue(2.0);
                eyeZombie.refreshDimensions();
                float scaledEye = eyeZombie.getEyeHeight();
                check(Math.abs(scaledEye - adultZombieEye * 2.0f) < 1e-4f, "scaled zombie eye height doubles");
                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(eyeZombie, eyeOut), "scaled zombie encoded len");
                checkEq(Float.floatToRawIntBits(scaledEye), PlayerOpsCodec.le32(eyeOut, 1), "scaled zombie eye bits");

                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(stand, eyeOut), "armor stand encoded len");
                checkEq(Float.floatToRawIntBits(stand.getEyeHeight()), PlayerOpsCodec.le32(eyeOut, 1), "armor stand eye bits");
                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(itemEnt, eyeOut), "item entity encoded len");
                checkEq(Float.floatToRawIntBits(itemEnt.getEyeHeight()), PlayerOpsCodec.le32(eyeOut, 1), "item entity eye bits");

                // Removed, null, 0.0f, -0.0f, negative, and non-finite eye heights.
                checkEq(1, Mc264EntityInspect.encodeEntityEyeHeight(null, eyeOut), "null entity absent len");
                checkEq((byte) 0, eyeOut[0], "null entity absent");
                checkEq(1, Mc264EntityInspect.encodeEntityEyeHeight(removedSheep, eyeOut), "removed sheep absent len");
                checkEq((byte) 0, eyeOut[0], "removed sheep absent");
                setField(eyeZombie, Entity.class, "eyeHeight", 0.0f);
                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(eyeZombie, eyeOut), "zero eye height allowed");
                checkEq(0, PlayerOpsCodec.le32(eyeOut, 1), "zero eye height bits");
                setField(eyeZombie, Entity.class, "eyeHeight", -0.0f);
                checkEq(5, Mc264EntityInspect.encodeEntityEyeHeight(eyeZombie, eyeOut), "neg zero eye height allowed");
                checkEq(0, PlayerOpsCodec.le32(eyeOut, 1), "neg zero folded to +0.0f");
                for (float badEye : new float[] { -0.001f, -1.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
                    setField(eyeZombie, Entity.class, "eyeHeight", badEye);
                    eyeOut[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityEyeHeight(eyeZombie, eyeOut), "bad eye height absent len: " + badEye);
                    checkEq((byte) 0, eyeOut[0], "bad eye height absent: " + badEye);
                }
                setField(eyeZombie, Entity.class, "eyeHeight", adultZombieEye);

                // Server-thread vs off-thread lookup (including transient alias and invalid generations).
                serverLevel.entitiesById.put(101, eyeZombie);
                removedSheep.setId(102);
                serverLevel.entitiesById.put(102, removedSheep);
                DedicatedServer fakeSrv = alloc(DedicatedServer.class);
                setField(fakeSrv, MinecraftServer.class, "levels", Map.of(Level.OVERWORLD, serverLevel));
                setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                PlayerOpsCodec.putLe64(eyeIn, 0, Mc264Adapter.liveEntityId(101));
                checkEq(5, Mc264EntityInspect.syncEntityEyeHeight(fakeSrv, adapter, eyeIn, 8, eyeOut, 5), "server live hit");
                checkEq(Float.floatToRawIntBits(adultZombieEye), PlayerOpsCodec.le32(eyeOut, 1), "server live bits");
                long transientId = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 77L;
                adapter.bindTransientEntity(fakeSrv, transientId, 101);
                PlayerOpsCodec.putLe64(eyeIn, 0, transientId);
                checkEq(5, Mc264EntityInspect.syncEntityEyeHeight(fakeSrv, adapter, eyeIn, 8, eyeOut, 5), "server transient hit");
                checkEq(Float.floatToRawIntBits(adultZombieEye), PlayerOpsCodec.le32(eyeOut, 1), "server transient bits");
                for (long missId : new long[] {
                    0L, 101L, 1L << 32, (2L << 32) | 101L,
                    Mc264Adapter.liveEntityId(102), Mc264Adapter.liveEntityId(999),
                    (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 999L
                }) {
                    PlayerOpsCodec.putLe64(eyeIn, 0, missId);
                    eyeOut[0] = 9;
                    checkEq(1, Mc264EntityInspect.syncEntityEyeHeight(fakeSrv, adapter, eyeIn, 8, eyeOut, 5),
                        "server miss len id=" + missId);
                    checkEq((byte) 0, eyeOut[0], "server miss absent id=" + missId);
                }

                // Client-thread lookup, off-thread refusal, and dedicated-server refusal via Mc264BiomeClimate.ClientLookup.
                Field clField = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
                clField.setAccessible(true);
                Object prevCl = clField.get(null);
                boolean[] onClientThread = { true };
                int[] clientCalls = { 0 };
                clientMob.setId(201);
                Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                    @Override public boolean isClientThread() { return onClientThread[0]; }
                    @Override public Level clientLevelForDim(int dim) { return null; }
                    @Override public Entity clientEntityById(int mcId) {
                        clientCalls[0]++;
                        if (mcId == 201) return clientMob;
                        if (mcId == 102) return removedSheep;
                        return null;
                    }
                    @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                    @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                });
                Path clientTmp = Files.createDirectories(tmp.resolve("client-eye"));
                HostCoreRuntime clientRt = new HostCoreRuntime(mod, clientTmp, HostAbi.MC_26_4_1, true, false, false);
                try {
                    setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-server"));
                    // Dedicated server refuses client fallback when off server thread.
                    PlayerOpsCodec.putLe64(eyeIn, 0, Mc264Adapter.liveEntityId(201));
                    checkEq(1, Mc264EntityInspect.syncEntityEyeHeight(fakeSrv, adapter, eyeIn, 8, eyeOut, 5),
                        "dedicated server off-thread absent");
                    checkEq((byte) 0, eyeOut[0], "dedicated server off-thread byte 0");
                    checkEq(0, clientCalls[0], "dedicated server never invokes client lookup");

                    Mc264Adapter clientAd = alloc(Mc264Adapter.class);
                    setField(clientAd, Mc264Adapter.class, "runtime", clientRt);
                    Mc264PlayerOps clientOps = new Mc264PlayerOps(clientRt);
                    checkEq(5, clientOps.handleSyncCall(fakeSrv, clientAd, PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT, eyeIn, 8, eyeOut, 5),
                        "client thread hit via Mc264PlayerOps");
                    checkEq((byte) 1, eyeOut[0], "client thread present");
                    checkEq(Float.floatToRawIntBits(clientMob.getEyeHeight()), PlayerOpsCodec.le32(eyeOut, 1),
                        "client thread eye bits");
                    checkEq(1, clientCalls[0], "client lookup called once");

                    // Transient/bogus gen/zero/removed/unknown on client thread return absent.
                    for (long missId : new long[] {
                        0L, 201L, 1L << 32, (2L << 32) | 201L,
                        (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 201L,
                        Mc264Adapter.liveEntityId(102), Mc264Adapter.liveEntityId(999)
                    }) {
                        PlayerOpsCodec.putLe64(eyeIn, 0, missId);
                        eyeOut[0] = 9;
                        checkEq(1, Mc264EntityInspect.syncEntityEyeHeight(null, clientAd, eyeIn, 8, eyeOut, 5),
                            "client miss len id=" + missId);
                        checkEq((byte) 0, eyeOut[0], "client miss absent id=" + missId);
                    }

                    // Off both server and client threads: returns absent without calling clientEntityById.
                    onClientThread[0] = false;
                    int beforeOff = clientCalls[0];
                    PlayerOpsCodec.putLe64(eyeIn, 0, Mc264Adapter.liveEntityId(201));
                    checkEq(1, Mc264EntityInspect.syncEntityEyeHeight(fakeSrv, clientAd, eyeIn, 8, eyeOut, 5),
                        "off-thread absent len");
                    checkEq((byte) 0, eyeOut[0], "off-thread absent");
                    checkEq(beforeOff, clientCalls[0], "off-thread does not call clientEntityById");
                } finally {
                    clientRt.shutdown();
                    clField.set(null, prevCl);
                }
            } finally {
                rt.shutdown();
            }
        }
    }
}
