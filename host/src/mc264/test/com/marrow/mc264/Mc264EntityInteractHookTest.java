package com.marrow.mc264;

import com.marrow.bridge.MarrowTadpoleAccess;
import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.EntityAliasCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.ServerEventCodec;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import com.google.common.collect.ImmutableList;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.core.Holder;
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
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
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
import net.minecraft.core.BlockPos;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageSources;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.armadillo.Armadillo;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.animal.equine.Llama;
import net.minecraft.world.entity.animal.fox.Fox;
import net.minecraft.world.entity.animal.frog.Frog;
import net.minecraft.world.entity.animal.frog.Tadpole;
import net.minecraft.world.entity.animal.goat.Goat;
import net.minecraft.world.entity.animal.nautilus.ZombieNautilus;
import net.minecraft.world.entity.animal.panda.Panda;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.entity.animal.polarbear.PolarBear;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.animal.sniffer.Sniffer;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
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
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;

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

        private static final class TestTadpole extends Tadpole implements MarrowTadpoleAccess {
            int ticksLeft;

            TestTadpole(Level level) {
                super(EntityTypes.TADPOLE, level);
                this.ticksLeft = Tadpole.ticksToBeFrog;
            }

            void setAgeLockedForTest(boolean locked) {
                super.setAgeLocked(locked);
            }

            @Override
            public int marrow$getTicksLeftUntilAdult() {
                return this.ticksLeft;
            }
        }

        private static final class TestZombieVillager
            extends net.minecraft.world.entity.monster.zombie.ZombieVillager
            implements com.marrow.bridge.MarrowZombieVillagerAccess {
            int conversionTicks;

            TestZombieVillager(Level level) {
                super(EntityTypes.ZOMBIE_VILLAGER, level);
            }

            @Override
            public int marrow$getVillagerConversionTime() {
                return this.conversionTicks;
            }
        }

        private static final class TestVillager extends Villager
            implements com.marrow.bridge.MarrowVillagerAccess, AbstractVillagerOffersAccess {
            int restocksToday;
            long lastRestockGameTime;
            int getOffersCalls;

            TestVillager(Level level) {
                super(EntityTypes.VILLAGER, level);
            }

            @Override
            public net.minecraft.world.item.trading.MerchantOffers getOffers() {
                this.getOffersCalls++;
                throw new AssertionError("villager_restock must never call getOffers()");
            }

            @Override
            public net.minecraft.world.item.trading.MerchantOffers marrow$getRawOffers() {
                return this.offers;
            }

            @Override
            public int marrow$getNumberOfRestocksToday() {
                return this.restocksToday;
            }

            @Override
            public long marrow$getLastRestockGameTime() {
                return this.lastRestockGameTime;
            }
        }

        private static final class TestMobEffect extends net.minecraft.world.effect.MobEffect {
            TestMobEffect(net.minecraft.world.effect.MobEffectCategory category, int color) {
                super(category, color);
            }
        }

        private static final class TestItemDisplay extends net.minecraft.world.entity.Display.ItemDisplay
            implements ItemDisplayAccess {
            ItemStack displayed = ItemStack.EMPTY;

            TestItemDisplay(Level level) {
                super(EntityTypes.ITEM_DISPLAY, level);
            }

            @Override
            public ItemStack marrow$getItemStack() {
                return this.displayed;
            }
        }

        private static final class TestBlockDisplay extends net.minecraft.world.entity.Display.BlockDisplay
            implements BlockDisplayAccess {
            net.minecraft.world.level.block.state.BlockState displayed =
                net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();

            TestBlockDisplay(Level level) {
                super(EntityTypes.BLOCK_DISPLAY, level);
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState marrow$getBlockState() {
                return this.displayed;
            }
        }

        private static final class TestMobEffectInstance extends net.minecraft.world.effect.MobEffectInstance
            implements com.marrow.bridge.MarrowMobEffectInstanceAccess {
            long appliedNanos;
            long updatedNanos;

            TestMobEffectInstance(
                Holder<net.minecraft.world.effect.MobEffect> effect,
                int duration,
                int amplifier,
                boolean ambient,
                boolean visible,
                boolean showIcon
            ) {
                super(effect, duration, amplifier, ambient, visible, showIcon);
            }

            @Override
            public long marrow$getAppliedNanos() {
                return this.appliedNanos;
            }

            @Override
            public void marrow$setAppliedNanos(long nanos) {
                this.appliedNanos = nanos;
            }

            @Override
            public long marrow$getUpdatedNanos() {
                return this.updatedNanos;
            }

            @Override
            public void marrow$setUpdatedNanos(long nanos) {
                this.updatedNanos = nanos;
            }
        }

        private static final class TestArmadillo extends Armadillo
            implements com.marrow.bridge.MarrowArmadilloAccess {
            int scuteTime;

            TestArmadillo(Level level) {
                super(EntityTypes.ARMADILLO, level);
            }

            @Override
            public int marrow$getScuteTime() {
                return this.scuteTime;
            }
        }

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static byte[] attrReq(long entityBits, long attrHash) {
            byte[] req = new byte[16];
            WearablesCodec.putLe64(req, 0, entityBits);
            WearablesCodec.putLe64(req, 8, attrHash);
            return req;
        }

        private static final class TestServerLevel extends ServerLevel {
            Map<Integer, Entity> entitiesById;
            List<SoundEvent> playedSounds;
            List<Entity> playedExcepts;
            List<SoundSource> playedSources;
            private int nextId;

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

            @Override
            public void playSeededSound(
                Entity except, double x, double y, double z,
                Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed
            ) {
                if (playedSounds != null) {
                    playedSounds.add(sound.value());
                    playedExcepts.add(except);
                    playedSources.add(source);
                }
            }

            @Override
            public int getNextEntityId() {
                return 10_000 + (++nextId);
            }

            @Override
            public boolean isRaining() {
                return false;
            }
        }

        private static final class TestClientLevel extends ClientLevel {
            Scoreboard scoreboard;

            TestClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public long getGameTime() {
                return tick;
            }

            @Override
            public Scoreboard getScoreboard() {
                return scoreboard;
            }

            @Override
            public boolean isRaining() {
                return false;
            }
        }

        private static <T> T alloc(Class<T> c) throws Exception {
            return c.cast(Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, c));
        }

        @SuppressWarnings("unchecked")
        private static <E> net.minecraft.core.Registry<E> copyLookupRegistry(
            HolderLookup.RegistryLookup<E> src
        ) {
            ResourceKey<net.minecraft.core.Registry<E>> rk =
                (ResourceKey<net.minecraft.core.Registry<E>>) (ResourceKey<?>) src.key();
            MappedRegistry<E> reg = new MappedRegistry<>(rk, com.mojang.serialization.Lifecycle.stable());
            src.listElements().forEach(h -> reg.register(h.key(), h.value(), net.minecraft.core.RegistrationInfo.BUILT_IN));
            return reg;
        }

        private static net.minecraft.core.RegistryAccess toRegistryAccess(HolderLookup.Provider lookup) {
            net.minecraft.core.RegistryAccess base =
                net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            java.util.Map<ResourceKey<?>, net.minecraft.core.Registry<?>> cache = new java.util.HashMap<>();
            return new net.minecraft.core.RegistryAccess() {
                @Override
                @SuppressWarnings("unchecked")
                public <E> java.util.Optional<net.minecraft.core.Registry<E>> lookup(
                    ResourceKey<? extends net.minecraft.core.Registry<? extends E>> key
                ) {
                    java.util.Optional<net.minecraft.core.Registry<E>> b = base.lookup(key);
                    if (b.isPresent()) return b;
                    net.minecraft.core.Registry<?> hit = cache.get(key);
                    if (hit != null) return java.util.Optional.of((net.minecraft.core.Registry<E>) hit);
                    return lookup.lookup(key).map(rl -> {
                        net.minecraft.core.Registry<E> built = copyLookupRegistry(rl);
                        cache.put(key, built);
                        return built;
                    });
                }

                @Override
                public java.util.stream.Stream<net.minecraft.core.RegistryAccess.RegistryEntry<?>> registries() {
                    return base.registries();
                }
            };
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

                // #1051: client-only ENTITY_FLAG_INVISIBLE_TO_LOCAL, ENTITY_FLAG_NAME_TAG_HIDDEN,
                // and HUD_BAR_FLAG_BELOW_NAME (DisplaySlot.BELOW_NAME).
                int clientOnlyMask = Mc264EntityInspect.ENTITY_FLAG_INVISIBLE_TO_LOCAL
                    | Mc264EntityInspect.ENTITY_FLAG_NAME_TAG_HIDDEN;
                checkEq(0, pFlags & clientOnlyMask, "extraEntityFlags never sets client-only bits on player");
                checkEq(0, zFlags & clientOnlyMask, "extraEntityFlags never sets client-only bits on zombie");
                checkEq(0, sFlags & clientOnlyMask, "extraEntityFlags never sets client-only bits on armor stand");
                checkEq(0, iFlags & clientOnlyMask, "extraEntityFlags never sets client-only bits on item");
                testIssue1051VisibilityAndBelowName(player, synth);

                // #1063: ED_FLAG_LEASHED (bit 23) and ED_FLAG_SITTING (bit 24) in EntityDetails.
                byte[] edV1 = new byte[1 + ServerEventCodec.ENTITY_DETAILS_BYTES];
                byte[] edV2 = new byte[1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES];
                int lsMask = ServerEventCodec.ED_FLAG_LEASHED | ServerEventCodec.ED_FLAG_SITTING;
                LeashFenceKnotEntity knot = new LeashFenceKnotEntity(serverMob.level(), new BlockPos(0, 64, 0));
                knot.setId(48);

                Sheep leashSheep = new Sheep(EntityTypes.SHEEP, serverMob.level());
                leashSheep.setId(49);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(leashSheep, edV2, edV2.length), "free sheep v2 len");
                checkEq(1, edV2[0] & 0xFF, "free sheep present");
                int sheepFreeFlags = PlayerOpsCodec.le32(edV2, 1);
                checkEq(0, sheepFreeFlags & lsMask, "free sheep neither leashed nor sitting");
                checkEq(0, sheepFreeFlags & ServerEventCodec.ED_FLAG_TAMABLE, "sheep is not tamable");

                // Unresolved delayed leash holder has leashHolder == null, so Leashable.isLeashed() is false.
                leashSheep.setDelayedLeashHolderId(knot.getId());
                check(!leashSheep.isLeashed(), "delayed leash not yet resolved");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(leashSheep, edV2, edV2.length), "delayed sheep v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & lsMask, "delayed sheep clears ED_FLAG_LEASHED");

                leashSheep.setLeashedTo(knot, false);
                check(leashSheep.isLeashed(), "sheep leashed to fence knot");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(leashSheep, edV1, edV1.length), "leashed sheep v1 len");
                checkEq(ServerEventCodec.ED_FLAG_LEASHED, PlayerOpsCodec.le32(edV1, 1) & lsMask,
                    "leashed sheep v1 sets ED_FLAG_LEASHED only");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(leashSheep, edV2, edV2.length), "leashed sheep v2 len");
                checkEq(sheepFreeFlags | ServerEventCodec.ED_FLAG_LEASHED, PlayerOpsCodec.le32(edV2, 1),
                    "leashed sheep v2 sets only ED_FLAG_LEASHED over free sheep");

                leashSheep.setLeashData(null);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(leashSheep, edV2, edV2.length), "unleashed sheep v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & lsMask, "unleashed sheep clears ED_FLAG_LEASHED");

                // Non-mob Leashable (Boat) also reports ED_FLAG_LEASHED.
                Boat boat = new Boat(EntityTypes.OAK_BOAT, serverMob.level(), () -> Items.OAK_BOAT);
                boat.setId(50);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(boat, edV2, edV2.length), "free boat v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & lsMask, "free boat clears ED_FLAG_LEASHED");
                boat.setLeashedTo(knot, false);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(boat, edV2, edV2.length), "leashed boat v2 len");
                int boatFlags = PlayerOpsCodec.le32(edV2, 1);
                checkEq(ServerEventCodec.ED_FLAG_LEASHED, boatFlags & lsMask, "leashed boat sets ED_FLAG_LEASHED");
                checkEq(0, boatFlags & ServerEventCodec.ED_FLAG_MOB, "leashed boat is not a mob");

                // TamableAnimal (Parrot): ED_FLAG_SITTING tracks server-authoritative isOrderedToSit().
                Parrot pet = new Parrot(EntityTypes.PARROT, serverMob.level());
                pet.setId(51);
                pet.setTame(true, false);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(pet, edV2, edV2.length), "standing pet v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & lsMask, "standing pet clears sitting/leashed");

                pet.setInSittingPose(true);
                check(!pet.isOrderedToSit() && pet.isInSittingPose(), "pet pose-only without order");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(pet, edV2, edV2.length), "pose-only pet v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & ServerEventCodec.ED_FLAG_SITTING,
                    "pose-only pet does not set ED_FLAG_SITTING");

                pet.setInSittingPose(false);
                pet.setOrderedToSit(true);
                check(pet.isOrderedToSit() && !pet.isInSittingPose(), "pet ordered to sit");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(pet, edV2, edV2.length), "sitting pet v2 len");
                int petSitFlags = PlayerOpsCodec.le32(edV2, 1);
                checkEq(ServerEventCodec.ED_FLAG_SITTING, petSitFlags & lsMask, "sitting pet sets ED_FLAG_SITTING");
                check((petSitFlags & ServerEventCodec.ED_FLAG_TAMABLE) != 0
                    && (petSitFlags & ServerEventCodec.ED_FLAG_TAMED) != 0, "sitting pet keeps tamable/tamed");

                pet.setLeashedTo(knot, false);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(pet, edV1, edV1.length), "leashed sitting pet v1 len");
                checkEq(lsMask, PlayerOpsCodec.le32(edV1, 1) & lsMask, "leashed sitting pet sets both bits");

                pet.setOrderedToSit(false);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(pet, edV2, edV2.length), "leashed standing pet v2 len");
                checkEq(ServerEventCodec.ED_FLAG_LEASHED, PlayerOpsCodec.le32(edV2, 1) & lsMask,
                    "standing leashed pet clears ED_FLAG_SITTING");

                // Non-Leashable, non-TamableAnimal entities leave both bits clear; short buffer rejected.
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(stand, edV2, edV2.length), "stand v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & lsMask, "armor stand clears both bits");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(itemEnt, edV2, edV2.length), "item v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & lsMask, "item entity clears both bits");
                checkEq(-1, Mc264EntityInspect.encodeEntityDetails(leashSheep, edV1, ServerEventCodec.ENTITY_DETAILS_BYTES),
                    "short outCap rejected");

                // #1145: ED_FLAG_AGE_LOCKED (bit 25), ED_FLAG_IN_LOVE (bit 26), Tadpole age, and entity_attr_base_value.
                int alMask = ServerEventCodec.ED_FLAG_AGE_LOCKED | ServerEventCodec.ED_FLAG_IN_LOVE;
                setField(serverMob.level(), Level.class, "registryAccess", toRegistryAccess(worldLookup));
                if (serverMob.level() instanceof ServerLevel sl1145) {
                    setField(sl1145, ServerLevel.class, "environmentAttributes",
                        net.minecraft.world.attribute.EnvironmentAttributeSystem.builder().build());
                } else if (serverMob.level() instanceof ClientLevel cl1145) {
                    setField(cl1145, ClientLevel.class, "environmentAttributes",
                        net.minecraft.world.attribute.EnvironmentAttributeSystem.builder().build());
                }
                Cow calf = new Cow(EntityTypes.COW, serverMob.level());
                calf.setId(60);
                calf.setAge(-12000);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(calf, edV2, edV2.length), "growing calf v2 len");
                int calfGrowFlags = PlayerOpsCodec.le32(edV2, 1);
                checkEq(0, calfGrowFlags & alMask, "growing calf clears age_locked/in_love");
                check((calfGrowFlags & ServerEventCodec.ED_FLAG_AGEABLE) != 0
                    && (calfGrowFlags & ServerEventCodec.ED_FLAG_BABY) != 0
                    && (calfGrowFlags & ServerEventCodec.ED_FLAG_IS_ANIMAL) != 0, "growing calf ageable/baby/animal");
                checkEq(-12000, PlayerOpsCodec.le32(edV2, 1 + 16), "growing calf age -12000");

                calf.setAgeLocked(true);
                check(calf.isAgeLocked(), "calf age locked");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(calf, edV1, edV1.length), "locked calf v1 len");
                checkEq(ServerEventCodec.ED_FLAG_AGE_LOCKED, PlayerOpsCodec.le32(edV1, 1) & alMask,
                    "locked calf v1 sets ED_FLAG_AGE_LOCKED");
                checkEq(-12000, PlayerOpsCodec.le32(edV1, 1 + 16), "locked calf keeps age -12000");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(calf, edV2, edV2.length), "locked calf v2 len");
                checkEq(calfGrowFlags | ServerEventCodec.ED_FLAG_AGE_LOCKED, PlayerOpsCodec.le32(edV2, 1),
                    "locked calf v2 sets only ED_FLAG_AGE_LOCKED over growing calf");

                calf.setAgeLocked(false);
                calf.setAge(0);
                check(!calf.isInLove(), "adult cow not in love before feeding");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(calf, edV2, edV2.length), "adult cow v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & alMask, "adult cow clears age_locked/in_love");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1 + 16), "adult cow age 0");

                calf.setInLoveTime(600);
                check(calf.isInLove(), "adult cow in love after feeding");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(calf, edV1, edV1.length), "fed cow v1 len");
                checkEq(ServerEventCodec.ED_FLAG_IN_LOVE, PlayerOpsCodec.le32(edV1, 1) & alMask,
                    "fed cow v1 sets ED_FLAG_IN_LOVE");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(calf, edV2, edV2.length), "fed cow v2 len");
                checkEq(ServerEventCodec.ED_FLAG_IN_LOVE, PlayerOpsCodec.le32(edV2, 1) & alMask,
                    "fed cow v2 sets ED_FLAG_IN_LOVE");

                calf.resetLove();
                check(!calf.isInLove(), "cow love reset");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(calf, edV2, edV2.length), "reset cow v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & alMask, "reset cow clears ED_FLAG_IN_LOVE");

                // Non-animal AgeableMob (Villager): supports ED_FLAG_AGE_LOCKED, never ED_FLAG_IN_LOVE.
                Villager babyVillager = new Villager(EntityTypes.VILLAGER, serverMob.level());
                babyVillager.setId(61);
                babyVillager.setAge(-6000);
                babyVillager.setAgeLocked(true);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(babyVillager, edV2, edV2.length), "locked villager v2 len");
                checkEq(ServerEventCodec.ED_FLAG_AGE_LOCKED, PlayerOpsCodec.le32(edV2, 1) & alMask,
                    "locked villager sets ED_FLAG_AGE_LOCKED only");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & ServerEventCodec.ED_FLAG_IS_ANIMAL,
                    "villager is not an animal");
                checkEq(-6000, PlayerOpsCodec.le32(edV2, 1 + 16), "locked villager age -6000");

                // Non-ageable entities leave both bits clear.
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(stand, edV2, edV2.length), "stand 1145 v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & alMask, "armor stand clears age_locked/in_love");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(itemEnt, edV2, edV2.length), "item 1145 v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & alMask, "item entity clears age_locked/in_love");

                // Tadpole: ED_FLAG_AGE_LOCKED and -ticksLeftUntilAdult in EntityDetails.age (ED_FLAG_AGEABLE stays clear).
                checkEq(24000, Tadpole.ticksToBeFrog, "vanilla Tadpole.ticksToBeFrog == 24000");
                TestTadpole tadpole = new TestTadpole(serverMob.level());
                tadpole.setId(62);
                check(!tadpole.isBaby(), "vanilla Tadpole.isBaby() is false");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(tadpole, edV2, edV2.length), "newborn tadpole v2 len");
                int tpFlags = PlayerOpsCodec.le32(edV2, 1);
                check((tpFlags & ServerEventCodec.ED_FLAG_LIVING) != 0
                    && (tpFlags & ServerEventCodec.ED_FLAG_MOB) != 0, "tadpole is living mob");
                checkEq(0, tpFlags & (ServerEventCodec.ED_FLAG_AGEABLE | ServerEventCodec.ED_FLAG_IS_ANIMAL | alMask),
                    "newborn tadpole clears ageable/animal/age_locked/in_love");
                checkEq(-24000, PlayerOpsCodec.le32(edV2, 1 + 16), "newborn tadpole age -24000");

                tadpole.ticksLeft = 18000;
                tadpole.setAgeLockedForTest(true);
                check(tadpole.isAgeLocked(), "tadpole age locked");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(tadpole, edV1, edV1.length), "locked tadpole v1 len");
                checkEq(ServerEventCodec.ED_FLAG_AGE_LOCKED, PlayerOpsCodec.le32(edV1, 1) & alMask,
                    "locked tadpole sets ED_FLAG_AGE_LOCKED");
                checkEq(-18000, PlayerOpsCodec.le32(edV1, 1 + 16), "locked tadpole age -18000");

                tadpole.ticksLeft = 0;
                tadpole.setAgeLockedForTest(false);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(tadpole, edV2, edV2.length), "mature tadpole v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1) & alMask, "unlocked tadpole clears ED_FLAG_AGE_LOCKED");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1 + 16), "mature tadpole age 0");

                // Unpatched Tadpole (without agent) does not throw and keeps age 0 while reading isAgeLocked().
                Tadpole rawTadpole = new Tadpole(EntityTypes.TADPOLE, serverMob.level());
                rawTadpole.setId(63);
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(rawTadpole, edV2, edV2.length), "raw tadpole v2 len");
                checkEq(0, PlayerOpsCodec.le32(edV2, 1 + 16), "unpatched tadpole age 0");

                // Real 26.4.1 Tadpole.class patched by Mc264Hooks executes marrow$getTicksLeftUntilAdult() cleanly.
                byte[] rawTpBytes;
                try (java.io.InputStream in = Tadpole.class.getClassLoader()
                    .getResourceAsStream(Mc264Hooks.CLS_TADPOLE + ".class")) {
                    check(in != null, "Tadpole.class resource present");
                    rawTpBytes = in.readAllBytes();
                }
                byte[] patchedTpBytes = Mc264Hooks.patchClass(
                    Mc264Hooks.CLS_TADPOLE,
                    rawTpBytes,
                    true,
                    ClassFileHooker.resolverFor(Tadpole.class.getClassLoader()));
                check(patchedTpBytes != null, "Mc264Hooks patches real Tadpole.class on dedicated server");
                SingleClassLoader tpLoader = new SingleClassLoader(Tadpole.class.getClassLoader());
                Class<?> patchedTpCls = tpLoader.define("net.minecraft.world.entity.animal.frog.Tadpole", patchedTpBytes);
                Object patchedTp = alloc(patchedTpCls);
                check(patchedTp instanceof MarrowTadpoleAccess, "patched Tadpole implements MarrowTadpoleAccess");
                MarrowTadpoleAccess tpAcc = (MarrowTadpoleAccess) patchedTp;
                setField(patchedTp, patchedTpCls, "age", 0);
                checkEq(24000, tpAcc.marrow$getTicksLeftUntilAdult(), "patched Tadpole age=0 -> 24000 left");
                setField(patchedTp, patchedTpCls, "age", 6000);
                checkEq(18000, tpAcc.marrow$getTicksLeftUntilAdult(), "patched Tadpole age=6000 -> 18000 left");
                setField(patchedTp, patchedTpCls, "age", 24000);
                checkEq(0, tpAcc.marrow$getTicksLeftUntilAdult(), "patched Tadpole age=24000 -> 0 left");
                setField(patchedTp, patchedTpCls, "age", 30000);
                checkEq(0, tpAcc.marrow$getTicksLeftUntilAdult(), "patched Tadpole age=30000 clamps to 0");

                // WorldRead.entity_attr_base_value (SYNC_OP_ATTR_BASE_VALUE = 316) vs effective entity_attr_value (307).
                Horse horse = new Horse(EntityTypes.HORSE, serverMob.level());
                horse.setId(64);
                AttributeInstance hSpeed = Objects.requireNonNull(horse.getAttribute(Attributes.MOVEMENT_SPEED));
                AttributeInstance hJump = Objects.requireNonNull(horse.getAttribute(Attributes.JUMP_STRENGTH));
                hSpeed.setBaseValue(0.25);
                hJump.setBaseValue(0.75);

                Map<Integer, Entity> lookupMap = new HashMap<>();
                lookupMap.put(64, horse);
                lookupMap.put(60, calf);
                lookupMap.put(65, itemEnt);
                Mc264Attributes attrs = new Mc264Attributes(rt, lookupMap::get);
                long horseBits = (1L << 32) | 64L;
                long calfBits = (1L << 32) | 60L;
                long itemBits = (1L << 32) | 65L;
                long spdHash = Xxh64.hash("minecraft:movement_speed");
                long jmpHash = Xxh64.hash("minecraft:jump_strength");
                long flyHash = Xxh64.hash("minecraft:flying_speed");
                long gravHash = Xxh64.hash("minecraft:gravity");
                long unknownHash = Xxh64.hash("marrow_test:does_not_exist");
                byte[] aOut = new byte[9];

                // Unmodified: base and effective match.
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, spdHash), 16, aOut, 9), "horse base speed len");
                checkEq(1, aOut[0] & 0xFF, "horse base speed present");
                check(Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 0.25, "horse base speed 0.25");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, jmpHash), 16, aOut, 9), "horse base jump len");
                checkEq(1, aOut[0] & 0xFF, "horse base jump present");
                check(Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 0.75, "horse base jump 0.75");

                // Add transient and permanent modifiers: base stays constant while effective and EntityDetails change.
                Identifier spdModId = Objects.requireNonNull(Identifier.tryParse("marrow_test:speed_boost"));
                Identifier spdMulId = Objects.requireNonNull(Identifier.tryParse("marrow_test:speed_mul"));
                Identifier jmpModId = Objects.requireNonNull(Identifier.tryParse("marrow_test:jump_boost"));
                hSpeed.addTransientModifier(new AttributeModifier(spdModId, 0.125, AttributeModifier.Operation.ADD_VALUE));
                hSpeed.addTransientModifier(new AttributeModifier(spdMulId, 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
                hJump.addPermanentModifier(new AttributeModifier(jmpModId, 0.25, AttributeModifier.Operation.ADD_VALUE));

                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, spdHash), 16, aOut, 9), "modified horse base speed len");
                check(aOut[0] == 1 && Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 0.25,
                    "horse base speed stays 0.25 with modifiers");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_VALUE,
                    attrReq(horseBits, spdHash), 16, aOut, 9), "modified horse eff speed len");
                check(aOut[0] == 1 && Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 0.75,
                    "horse effective speed becomes 0.75");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, jmpHash), 16, aOut, 9), "modified horse base jump len");
                check(aOut[0] == 1 && Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 0.75,
                    "horse base jump stays 0.75 with permanent modifier");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_VALUE,
                    attrReq(horseBits, jmpHash), 16, aOut, 9), "modified horse eff jump len");
                check(aOut[0] == 1 && Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 1.0,
                    "horse effective jump becomes 1.0");
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(horse, edV2, edV2.length), "horse details len");
                check(Double.longBitsToDouble(PlayerOpsCodec.le64(edV2, 1 + 32)) == 0.75,
                    "EntityDetails.attr_speed keeps effective 0.75");
                check(Double.longBitsToDouble(PlayerOpsCodec.le64(edV2, 1 + 40)) == 1.0,
                    "EntityDetails.jump_strength keeps effective 1.0");

                // Remove modifiers: base stays constant and effective returns to base.
                hSpeed.removeModifier(spdModId);
                hSpeed.removeModifier(spdMulId);
                hJump.removeModifier(jmpModId);
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, spdHash), 16, aOut, 9), "restored horse base speed len");
                check(aOut[0] == 1 && Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 0.25,
                    "horse base speed still 0.25 after remove");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_VALUE,
                    attrReq(horseBits, spdHash), 16, aOut, 9), "restored horse eff speed len");
                check(aOut[0] == 1 && Double.longBitsToDouble(WearablesCodec.le64(aOut, 1)) == 0.25,
                    "horse effective speed returns to 0.25");

                // Supplier-only (not yet materialized) attribute reads cleanly without allocating an instance.
                check(calf.getAttributes().hasAttribute(Attributes.GRAVITY), "cow has gravity in supplier");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(calfBits, gravHash), 16, aOut, 9), "cow base gravity len");
                check(aOut[0] == 1 && Double.longBitsToDouble(WearablesCodec.le64(aOut, 1))
                    == calf.getAttributeBaseValue(Attributes.GRAVITY), "cow base gravity matches supplier");

                // Absent, unregistered, zero, unknown, non-living, non-finite, and removed entities return None (no throw).
                check(!horse.getAttributes().hasAttribute(Attributes.FLYING_SPEED), "horse lacks flying_speed");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, flyHash), 16, aOut, 9), "absent attr len");
                checkEq(0, aOut[0] & 0xFF, "absent attr returns None without throwing");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, unknownHash), 16, aOut, 9), "unregistered attr len");
                checkEq(0, aOut[0] & 0xFF, "unregistered attr returns None");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, 0L), 16, aOut, 9), "zero attr hash len");
                checkEq(0, aOut[0] & 0xFF, "zero attr hash returns None");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(0L, spdHash), 16, aOut, 9), "zero entity len");
                checkEq(0, aOut[0] & 0xFF, "zero entity returns None");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq((1L << 32) | 9999L, spdHash), 16, aOut, 9), "unknown entity len");
                checkEq(0, aOut[0] & 0xFF, "unknown entity returns None");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(itemBits, spdHash), 16, aOut, 9), "non-living entity len");
                checkEq(0, aOut[0] & 0xFF, "non-living entity returns None");
                for (double bad : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
                    hSpeed.setBaseValue(bad);
                    checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                        attrReq(horseBits, spdHash), 16, aOut, 9), "non-finite base len");
                    checkEq(0, aOut[0] & 0xFF, "non-finite base returns None: " + bad);
                }
                hSpeed.setBaseValue(0.25);
                horse.setRemoved(Entity.RemovalReason.DISCARDED);
                check(horse.isRemoved(), "horse marked removed");
                checkEq(9, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(horseBits, spdHash), 16, aOut, 9), "removed horse len");
                checkEq(0, aOut[0] & 0xFF, "removed horse returns None");

                // Bad request/output lengths and dedicated-server null client lookup.
                checkEq(-1, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    new byte[15], 15, aOut, 9), "short inLen rejected");
                checkEq(-1, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    new byte[17], 17, aOut, 9), "long inLen rejected");
                checkEq(-1, attrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(calfBits, spdHash), 16, aOut, 8), "short outCap rejected");
                Mc264Attributes dedAttrs = new Mc264Attributes(rt, null);
                checkEq(9, dedAttrs.handleSyncCall(null, null, WearablesCodec.SYNC_OP_ATTR_BASE_VALUE,
                    attrReq(calfBits, spdHash), 16, aOut, 9), "ded null srv len");
                checkEq(0, aOut[0] & 0xFF, "ded null srv returns None");

                // #1154: WorldRead.villager_info (37, common) and WorldRead.villager_restock (38, server-only).
                {
                    byte[] viBuf = new byte[PlayerOpsCodec.VILLAGER_INFO_MAX_RESP_BYTES];
                    byte[] vrBuf = new byte[PlayerOpsCodec.VILLAGER_RESTOCK_RESP_BYTES];
                    byte[] vIn = new byte[8];
                    Field offersField = net.minecraft.world.entity.npc.villager.AbstractVillager.class
                        .getDeclaredField("offers");
                    offersField.setAccessible(true);

                    var profReg = net.minecraft.core.registries.BuiltInRegistries.VILLAGER_PROFESSION;
                    var typeReg = net.minecraft.core.registries.BuiltInRegistries.VILLAGER_TYPE;
                    var libHolder = profReg.getOrThrow(net.minecraft.world.entity.npc.villager.VillagerProfession.LIBRARIAN);
                    var noneHolder = profReg.getOrThrow(net.minecraft.world.entity.npc.villager.VillagerProfession.NONE);
                    var nitwitHolder = profReg.getOrThrow(net.minecraft.world.entity.npc.villager.VillagerProfession.NITWIT);
                    var desertHolder = typeReg.getOrThrow(net.minecraft.world.entity.npc.villager.VillagerType.DESERT);
                    var plainsHolder = typeReg.getOrThrow(net.minecraft.world.entity.npc.villager.VillagerType.PLAINS);

                    TestVillager tv = new TestVillager(serverMob.level());
                    tv.setId(301);
                    tv.setCustomName(net.minecraft.network.chat.Component.literal("Bob"));
                    tv.setVillagerData(new net.minecraft.world.entity.npc.villager.VillagerData(desertHolder, libHolder, 3));
                    setField(tv, Entity.class, "level", serverLevel);

                    // Named villager with a job: profession, type, level, work sound, localized name, and translation key.
                    int vn = Mc264EntityInspect.encodeVillagerInfo(tv, viBuf, viBuf.length);
                    check(vn > PlayerOpsCodec.VILLAGER_INFO_HDR_BYTES, "librarian villager_info present");
                    checkEq(1, viBuf[0] & 0xFF, "librarian present tag");
                    checkEq(Xxh64.hash("minecraft:librarian"), PlayerOpsCodec.le64(viBuf, 1), "librarian prof hash");
                    checkEq(Xxh64.hash("minecraft:desert"), PlayerOpsCodec.le64(viBuf, 9), "desert type hash");
                    checkEq(3, PlayerOpsCodec.le32(viBuf, 17), "librarian level 3");
                    checkEq(PlayerOpsCodec.VILLAGER_FLAG_HAS_WORK_SOUND, PlayerOpsCodec.le32(viBuf, 21), "librarian has work sound");
                    int nlen = (viBuf[25] & 0xFF) | ((viBuf[26] & 0xFF) << 8);
                    int klen = (viBuf[27] & 0xFF) | ((viBuf[28] & 0xFF) << 8);
                    checkEq(29 + nlen + klen, vn, "librarian exact len");
                    String vName = new String(viBuf, 29, nlen, java.nio.charset.StandardCharsets.UTF_8);
                    String vKey = new String(viBuf, 29 + nlen, klen, java.nio.charset.StandardCharsets.UTF_8);
                    checkEq("Librarian", vName, "librarian name ignores custom name Bob");
                    checkEq("entity.minecraft.villager.librarian", vKey, "librarian translation key");
                    checkEq(-1, Mc264EntityInspect.encodeVillagerInfo(tv, viBuf, vn - 1), "villager_info short outCap rejected");

                    // Unemployed (NONE) and NITWIT have has_work_sound == false.
                    int nNone = Mc264EntityInspect.encodeVillagerData(
                        new net.minecraft.world.entity.npc.villager.VillagerData(plainsHolder, noneHolder, 1),
                        viBuf, viBuf.length);
                    check(nNone >= 29, "none villager_info present");
                    checkEq(Xxh64.hash("minecraft:none"), PlayerOpsCodec.le64(viBuf, 1), "none prof hash");
                    checkEq(0, PlayerOpsCodec.le32(viBuf, 21), "none has no work sound");
                    int nNit = Mc264EntityInspect.encodeVillagerData(
                        new net.minecraft.world.entity.npc.villager.VillagerData(plainsHolder, nitwitHolder, 1),
                        viBuf, viBuf.length);
                    check(nNit >= 29, "nitwit villager_info present");
                    checkEq(Xxh64.hash("minecraft:nitwit"), PlayerOpsCodec.le64(viBuf, 1), "nitwit prof hash");
                    checkEq(0, PlayerOpsCodec.le32(viBuf, 21), "nitwit has no work sound");

                    // Custom MVPR-style direct VillagerProfession (unregistered): DefaultedRegistry must NOT return minecraft:none.
                    var customMvprProf = new net.minecraft.world.entity.npc.villager.VillagerProfession(
                        net.minecraft.network.chat.Component.translatable("entity.minecraft.villager.mymod.industrialist"),
                        h -> false, h -> false,
                        com.google.common.collect.ImmutableSet.of(),
                        com.google.common.collect.ImmutableSet.of(),
                        SoundEvents.VILLAGER_WORK_ARMORER,
                        it.unimi.dsi.fastutil.ints.Int2ObjectMaps.emptyMap());
                    int nCust = Mc264EntityInspect.encodeVillagerData(
                        new net.minecraft.world.entity.npc.villager.VillagerData(
                            Holder.direct(new net.minecraft.world.entity.npc.villager.VillagerType()),
                            Holder.direct(customMvprProf),
                            5),
                        viBuf, viBuf.length);
                    check(nCust >= 29, "custom direct villager_info present");
                    checkEq(0L, PlayerOpsCodec.le64(viBuf, 1), "unregistered direct prof hash is 0, not minecraft:none");
                    checkEq(0L, PlayerOpsCodec.le64(viBuf, 9), "unregistered direct type hash is 0, not minecraft:plains");
                    checkEq(5, PlayerOpsCodec.le32(viBuf, 17), "custom level 5");
                    checkEq(PlayerOpsCodec.VILLAGER_FLAG_HAS_WORK_SOUND, PlayerOpsCodec.le32(viBuf, 21), "custom has work sound");
                    int cnLen = (viBuf[25] & 0xFF) | ((viBuf[26] & 0xFF) << 8);
                    int ckLen = (viBuf[27] & 0xFF) | ((viBuf[28] & 0xFF) << 8);
                    checkEq("entity.minecraft.villager.mymod.industrialist",
                        new String(viBuf, 29 + cnLen, ckLen, java.nio.charset.StandardCharsets.UTF_8),
                        "custom MVPR translation key preserved");

                    // Literal Component profession name: empty profession_key and multibyte UTF-8 truncation.
                    String longLit = "x".repeat(255) + "\u00E9";
                    var litProf = new net.minecraft.world.entity.npc.villager.VillagerProfession(
                        net.minecraft.network.chat.Component.literal(longLit),
                        h -> false, h -> false,
                        com.google.common.collect.ImmutableSet.of(),
                        com.google.common.collect.ImmutableSet.of(),
                        null,
                        it.unimi.dsi.fastutil.ints.Int2ObjectMaps.emptyMap());
                    int nLit = Mc264EntityInspect.encodeVillagerData(
                        new net.minecraft.world.entity.npc.villager.VillagerData(plainsHolder, Holder.direct(litProf), 2),
                        viBuf, viBuf.length);
                    checkEq(29 + 255, nLit, "literal multibyte name clamped on code-point boundary");
                    checkEq(255, (viBuf[25] & 0xFF) | ((viBuf[26] & 0xFF) << 8), "literal clamped name len");
                    checkEq(0, (viBuf[27] & 0xFF) | ((viBuf[28] & 0xFF) << 8), "literal has empty key");

                    // ZombieVillager: villager_info returns present; villager_restock returns absent.
                    var zv = new net.minecraft.world.entity.monster.zombie.ZombieVillager(
                        EntityTypes.ZOMBIE_VILLAGER, serverMob.level());
                    zv.setId(302);
                    zv.setVillagerData(new net.minecraft.world.entity.npc.villager.VillagerData(plainsHolder, libHolder, 4));
                    setField(zv, Entity.class, "level", serverLevel);
                    int nZv = Mc264EntityInspect.encodeVillagerInfo(zv, viBuf, viBuf.length);
                    check(nZv > 29 && viBuf[0] == 1, "zombie villager has villager_info");
                    checkEq(Xxh64.hash("minecraft:librarian"), PlayerOpsCodec.le64(viBuf, 1), "zombie villager prof hash");
                    checkEq(4, PlayerOpsCodec.le32(viBuf, 17), "zombie villager level 4");
                    checkEq(1, Mc264EntityInspect.encodeVillagerRestock(zv, vrBuf, 22), "zombie villager restock absent len");
                    checkEq(0, vrBuf[0] & 0xFF, "zombie villager restock absent");

                    // WanderingTrader, Cow, ItemEntity: absent for both.
                    var wt = new net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader(
                        EntityTypes.WANDERING_TRADER, serverMob.level());
                    wt.setId(303);
                    setField(wt, Entity.class, "level", serverLevel);
                    for (Entity nonV : new Entity[] { wt, calf, itemEnt }) {
                        checkEq(1, Mc264EntityInspect.encodeVillagerInfo(nonV, viBuf, viBuf.length),
                            "non-holder villager_info absent: " + nonV.getClass().getSimpleName());
                        checkEq(0, viBuf[0] & 0xFF, "non-holder villager_info tag 0");
                        checkEq(1, Mc264EntityInspect.encodeVillagerRestock(nonV, vrBuf, 22),
                            "non-villager villager_restock absent: " + nonV.getClass().getSimpleName());
                        checkEq(0, vrBuf[0] & 0xFF, "non-villager villager_restock tag 0");
                    }

                    // Unpatched Villager fails closed (no reflection, no getOffers fallback) and leaves offers null.
                    Villager rawVil = new Villager(EntityTypes.VILLAGER, serverMob.level());
                    rawVil.setId(304);
                    setField(rawVil, Entity.class, "level", serverLevel);
                    check(offersField.get(rawVil) == null, "raw villager offers initially null");
                    checkEq(1, Mc264EntityInspect.encodeVillagerRestock(rawVil, vrBuf, 22), "unpatched villager absent len");
                    checkEq(0, vrBuf[0] & 0xFF, "unpatched villager absent");
                    check(offersField.get(rawVil) == null, "raw villager offers stays null");

                    // CRITICAL: villager_restock with offers == null NEVER calls getOffers() and leaves offers == null!
                    long prevTick = tick;
                    serverLevel.entitiesById.put(301, tv);
                    serverLevel.entitiesById.put(302, zv);
                    serverLevel.entitiesById.put(303, wt);
                    Mc264PlayerOps srvOps = new Mc264PlayerOps(rt);
                    try {
                        tick = 5_400L;
                        tv.restocksToday = 0;
                        tv.lastRestockGameTime = 1_000L;
                        check(offersField.get(tv) == null, "TestVillager offers initially null");
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        PlayerOpsCodec.putLe64(vIn, 0, Mc264Adapter.liveEntityId(301));

                        checkEq(22, srvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, vIn, 8, vrBuf, 22),
                            "restock with null offers len");
                        checkEq(1, vrBuf[0] & 0xFF, "restock present");
                        checkEq(0, vrBuf[1] & 0xFF, "null offers -> has_used_offer false");
                        checkEq(0, PlayerOpsCodec.le32(vrBuf, 2), "restocks_today 0");
                        checkEq(1_000L, PlayerOpsCodec.le64(vrBuf, 6), "last_restock_game_time 1000");
                        checkEq(5_400L, PlayerOpsCodec.le64(vrBuf, 14), "game_time 5400 (getGameTime)");
                        check(offersField.get(tv) == null, "TestVillager offers MUST stay null after villager_restock");
                        checkEq(0, tv.getOffersCalls, "getOffers() never called");

                        // Empty offers -> false; unused offer (uses == 0) -> false; used offer (uses > 0) -> true.
                        var offers = new net.minecraft.world.item.trading.MerchantOffers();
                        tv.setOffers(offers);
                        checkEq(22, Mc264EntityInspect.encodeVillagerRestock(tv, vrBuf, 22), "empty offers len");
                        checkEq(0, vrBuf[1] & 0xFF, "empty offers -> has_used_offer false");

                        var offer = new net.minecraft.world.item.trading.MerchantOffer(
                            new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 1),
                            new ItemStack(Items.BOOK, 1),
                            12, 2, 0.05f);
                        offers.add(offer);
                        checkEq(0, offer.getUses(), "fresh offer uses 0");
                        checkEq(22, Mc264EntityInspect.encodeVillagerRestock(tv, vrBuf, 22), "unused offer len");
                        checkEq(0, vrBuf[1] & 0xFF, "unused offer -> has_used_offer false");

                        offer.increaseUses();
                        tv.restocksToday = 1;
                        tv.lastRestockGameTime = 3_000L;
                        tick = 5_401L;
                        checkEq(22, Mc264EntityInspect.encodeVillagerRestock(tv, vrBuf, 22), "used offer len");
                        checkEq(1, vrBuf[1] & 0xFF, "used offer -> has_used_offer true");
                        checkEq(1, PlayerOpsCodec.le32(vrBuf, 2), "restocks_today 1");
                        checkEq(3_000L, PlayerOpsCodec.le64(vrBuf, 6), "last_restock_game_time 3000");
                        checkEq(5_401L, PlayerOpsCodec.le64(vrBuf, 14), "game_time 5401");

                        // Negative restocksToday clamps to 0.
                        tv.restocksToday = -4;
                        checkEq(22, Mc264EntityInspect.encodeVillagerRestock(tv, vrBuf, 22), "neg restocks len");
                        checkEq(0, PlayerOpsCodec.le32(vrBuf, 2), "neg restocks clamped to 0");
                        tv.restocksToday = 2;

                        // Transient alias resolves on server thread for both ops.
                        long vAlias = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 301L;
                        adapter.bindTransientEntity(fakeSrv, vAlias, 301);
                        PlayerOpsCodec.putLe64(vIn, 0, vAlias);
                        checkEq(vn, srvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, vIn, 8, viBuf, viBuf.length),
                            "villager_info transient alias hit");
                        checkEq(22, srvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, vIn, 8, vrBuf, 22),
                            "villager_restock transient alias hit");

                        // Invalid/zero/unknown IDs return absent for both.
                        for (long missId : new long[] { 0L, 301L, 1L << 32, (2L << 32) | 301L, Mc264Adapter.liveEntityId(9999) }) {
                            PlayerOpsCodec.putLe64(vIn, 0, missId);
                            checkEq(1, Mc264EntityInspect.syncVillagerInfo(fakeSrv, adapter, vIn, 8, viBuf, viBuf.length),
                                "villager_info server miss id=" + missId);
                            checkEq(0, viBuf[0] & 0xFF, "villager_info server miss tag 0");
                            checkEq(1, Mc264EntityInspect.syncVillagerRestock(fakeSrv, adapter, vIn, 8, vrBuf, 22),
                                "villager_restock server miss id=" + missId);
                            checkEq(0, vrBuf[0] & 0xFF, "villager_restock server miss tag 0");
                        }

                        // Stopping and stopped server return absent.
                        PlayerOpsCodec.putLe64(vIn, 0, Mc264Adapter.liveEntityId(301));
                        setField(adapter, Mc264Adapter.class, "serverStopping", true);
                        checkEq(1, Mc264EntityInspect.syncVillagerRestock(fakeSrv, adapter, vIn, 8, vrBuf, 22), "stopping restock absent");
                        checkEq(0, vrBuf[0] & 0xFF, "stopping restock tag 0");
                        checkEq(1, Mc264EntityInspect.syncVillagerInfo(fakeSrv, adapter, vIn, 8, viBuf, viBuf.length), "stopping info absent");
                        checkEq(0, viBuf[0] & 0xFF, "stopping info tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", true);
                        checkEq(1, Mc264EntityInspect.syncVillagerRestock(fakeSrv, adapter, vIn, 8, vrBuf, 22), "stopped restock absent");
                        checkEq(0, vrBuf[0] & 0xFF, "stopped restock tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);

                        // Client-thread villager_info via Mc264BiomeClimate.ClientLookup; dedicated-server & off-thread refused; restock refused.
                        Field clF = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
                        clF.setAccessible(true);
                        Object savedCl = clF.get(null);
                        boolean[] onCli = { true };
                        int[] cliHits = { 0 };
                        TestVillager cliVil = new TestVillager(serverMob.level());
                        cliVil.setId(401);
                        cliVil.setVillagerData(new net.minecraft.world.entity.npc.villager.VillagerData(desertHolder, libHolder, 2));
                        Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                            @Override public boolean isClientThread() { return onCli[0]; }
                            @Override public Level clientLevelForDim(int dim) { return null; }
                            @Override public Entity clientEntityById(int mcId) {
                                cliHits[0]++;
                                if (mcId == 401) return cliVil;
                                if (mcId == 302) return zv;
                                return null;
                            }
                            @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                            @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                        });
                        Path vCliTmp = Files.createDirectories(tmp.resolve("client-villager"));
                        HostCoreRuntime vCliRt = new HostCoreRuntime(mod, vCliTmp, HostAbi.MC_26_4_1, true, false, false);
                        try {
                            setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-srv-1154"));
                            PlayerOpsCodec.putLe64(vIn, 0, Mc264Adapter.liveEntityId(401));
                            // Dedicated server off-thread never touches client lookup.
                            checkEq(1, Mc264EntityInspect.syncVillagerInfo(fakeSrv, adapter, vIn, 8, viBuf, viBuf.length),
                                "ded off-thread villager_info absent");
                            checkEq(0, viBuf[0] & 0xFF, "ded off-thread villager_info tag 0");
                            checkEq(0, cliHits[0], "ded never calls clientLookup");
                            checkEq(1, Mc264EntityInspect.syncVillagerRestock(fakeSrv, adapter, vIn, 8, vrBuf, 22),
                                "off-thread villager_restock absent");
                            checkEq(0, vrBuf[0] & 0xFF, "off-thread villager_restock tag 0");

                            Mc264Adapter vCliAd = alloc(Mc264Adapter.class);
                            setField(vCliAd, Mc264Adapter.class, "runtime", vCliRt);
                            Mc264PlayerOps vCliOps = new Mc264PlayerOps(vCliRt);
                            int cLen = vCliOps.handleSyncCall(null, vCliAd, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, vIn, 8, viBuf, viBuf.length);
                            check(cLen > 29 && viBuf[0] == 1, "client-thread villager_info hit");
                            checkEq(2, PlayerOpsCodec.le32(viBuf, 17), "client-thread villager level 2");
                            checkEq(-1, vCliOps.handleSyncCall(null, vCliAd, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, vIn, 8, vrBuf, 22),
                                "client-thread villager_restock refused");
                            checkEq(1, Mc264EntityInspect.encodeVillagerRestock(cliVil, vrBuf, 22),
                                "non-ServerLevel villager_restock absent");
                            checkEq(0, vrBuf[0] & 0xFF, "non-ServerLevel villager_restock tag 0");

                            // ZombieVillager on client thread.
                            PlayerOpsCodec.putLe64(vIn, 0, Mc264Adapter.liveEntityId(302));
                            check(vCliOps.handleSyncCall(fakeSrv, vCliAd, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, vIn, 8, viBuf, viBuf.length) > 29,
                                "client-thread zombie villager_info hit");

                            // Transient gen rejected on client thread; off client thread rejected.
                            PlayerOpsCodec.putLe64(vIn, 0, (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 401L);
                            checkEq(1, Mc264EntityInspect.syncVillagerInfo(null, vCliAd, vIn, 8, viBuf, viBuf.length),
                                "client transient gen absent");
                            onCli[0] = false;
                            PlayerOpsCodec.putLe64(vIn, 0, Mc264Adapter.liveEntityId(401));
                            checkEq(1, Mc264EntityInspect.syncVillagerInfo(null, vCliAd, vIn, 8, viBuf, viBuf.length),
                                "off-client-thread villager_info absent");
                            checkEq(0, viBuf[0] & 0xFF, "off-client-thread tag 0");
                        } finally {
                            vCliRt.shutdown();
                            clF.set(null, savedCl);
                            setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        }

                        // Removed villager returns absent for both ops.
                        setField(tv, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        check(tv.isRemoved(), "villager marked removed");
                        checkEq(1, Mc264EntityInspect.encodeVillagerInfo(tv, viBuf, viBuf.length), "removed villager_info absent");
                        checkEq(0, viBuf[0] & 0xFF, "removed villager_info tag 0");
                        checkEq(1, Mc264EntityInspect.encodeVillagerRestock(tv, vrBuf, 22), "removed villager_restock absent");
                        checkEq(0, vrBuf[0] & 0xFF, "removed villager_restock tag 0");
                        checkEq(0, tv.getOffersCalls, "getOffers() still never called");
                    } finally {
                        tick = prevTick;
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        serverLevel.entitiesById.remove(301);
                        serverLevel.entitiesById.remove(302);
                        serverLevel.entitiesById.remove(303);
                    }

                    // Real 26.4.1 AbstractVillager.class + Villager.class patched by Mc264Hooks execute accessors directly.
                    ClassLoader baseCl = Villager.class.getClassLoader();
                    var resolver = ClassFileHooker.resolverFor(baseCl);
                    byte[] rawAv;
                    byte[] rawV;
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_ABSTRACT_VILLAGER + ".class")) {
                        check(in != null, "AbstractVillager.class present");
                        rawAv = in.readAllBytes();
                    }
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_VILLAGER + ".class")) {
                        check(in != null, "Villager.class present");
                        rawV = in.readAllBytes();
                    }
                    byte[] patchedAv = Mc264Hooks.patchClass(Mc264Hooks.CLS_ABSTRACT_VILLAGER, rawAv, true, resolver);
                    byte[] patchedV = Mc264Hooks.patchClass(Mc264Hooks.CLS_VILLAGER, rawV, true, resolver);
                    check(patchedAv != null && patchedV != null, "Mc264Hooks patches real AbstractVillager and Villager");
                    SingleClassLoader vLoader = new SingleClassLoader(baseCl);
                    Class<?> pAvCls = vLoader.define("net.minecraft.world.entity.npc.villager.AbstractVillager", patchedAv);
                    Class<?> pVCls = vLoader.define("net.minecraft.world.entity.npc.villager.Villager", patchedV);
                    check(pVCls.getSuperclass() == pAvCls, "patched Villager extends patched AbstractVillager");
                    Object pVil = alloc(pVCls);
                    check(pVil instanceof AbstractVillagerOffersAccess, "patched Villager implements AbstractVillagerOffersAccess");
                    check(pVil instanceof com.marrow.bridge.MarrowVillagerAccess, "patched Villager implements MarrowVillagerAccess");
                    AbstractVillagerOffersAccess oAcc = (AbstractVillagerOffersAccess) pVil;
                    com.marrow.bridge.MarrowVillagerAccess vAcc = (com.marrow.bridge.MarrowVillagerAccess) pVil;
                    Field pOffersField = pAvCls.getDeclaredField("offers");
                    pOffersField.setAccessible(true);
                    check(oAcc.marrow$getRawOffers() == null, "patched marrow$getRawOffers returns null when uninitialized");
                    check(pOffersField.get(pVil) == null, "patched AbstractVillager.offers stays null after read");
                    var pOffers = new net.minecraft.world.item.trading.MerchantOffers();
                    setField(pVil, pAvCls, "offers", pOffers);
                    setField(pVil, pVCls, "numberOfRestocksToday", 2);
                    setField(pVil, pVCls, "lastRestockGameTime", 98_765L);
                    check(oAcc.marrow$getRawOffers() == pOffers, "patched marrow$getRawOffers returns exact offers ref");
                    checkEq(2, vAcc.marrow$getNumberOfRestocksToday(), "patched marrow$getNumberOfRestocksToday == 2");
                    checkEq(98_765L, vAcc.marrow$getLastRestockGameTime(), "patched marrow$getLastRestockGameTime == 98765");
                }

                // #1159: WorldRead.entity_effects_ex (39, server-only) + exact category flags on entity_effects (8).
                {
                    checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_BENEFICIAL,
                        Mc264EntityInspect.effectCategoryCode(net.minecraft.world.effect.MobEffectCategory.BENEFICIAL), "cat BENEFICIAL");
                    checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_HARMFUL,
                        Mc264EntityInspect.effectCategoryCode(net.minecraft.world.effect.MobEffectCategory.HARMFUL), "cat HARMFUL");
                    checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL,
                        Mc264EntityInspect.effectCategoryCode(net.minecraft.world.effect.MobEffectCategory.NEUTRAL), "cat NEUTRAL");
                    checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL,
                        Mc264EntityInspect.effectCategoryCode(null), "cat null -> NEUTRAL");
                    var speed = net.minecraft.world.effect.MobEffects.SPEED;
                    var poison = net.minecraft.world.effect.MobEffects.POISON;
                    var glowing = net.minecraft.world.effect.MobEffects.GLOWING;
                    var regen = net.minecraft.world.effect.MobEffects.REGENERATION;
                    long speedHash = Xxh64.hash("minecraft:speed");
                    long poisonHash = Xxh64.hash("minecraft:poison");
                    long glowingHash = Xxh64.hash("minecraft:glowing");
                    long regenHash = Xxh64.hash("minecraft:regeneration");

                    Cow effCow = new Cow(EntityTypes.COW, serverMob.level());
                    effCow.setId(351);
                    setField(effCow, Entity.class, "level", serverLevel);
                    Cow cliCow = new Cow(EntityTypes.COW, serverMob.level());
                    cliCow.setId(352);
                    // Ensure cliCow is on a client-side level for isClientSide() gating.
                    Level cliLvl = alloc(ClientLevel.class);
                    setField(cliLvl, Level.class, "isClientSide", true);
                    setField(cliCow, Entity.class, "level", cliLvl);

                    Map<Holder<net.minecraft.world.effect.MobEffect>, net.minecraft.world.effect.MobEffectInstance> activeMap =
                        effCow.getActiveEffectsMap();

                    // Client-side LivingEntity hooks must not stamp.
                    TestMobEffectInstance cliInst = new TestMobEffectInstance(speed, 200, 0, false, true, true);
                    Mc264EntityInspect.onLivingEffectApplied(cliCow, cliInst);
                    Mc264EntityInspect.onLivingEffectUpdated(cliCow, cliInst, true);
                    checkEq(0L, cliInst.appliedNanos, "client-side onLivingEffectApplied ignored");
                    checkEq(0L, cliInst.updatedNanos, "client-side onLivingEffectUpdated ignored");

                    // Server-side apply, 600-tick sync (doRefreshAttributes=false), rejected update, accepted update, replacement.
                    long t0 = 10_000_000_000L;
                    TestMobEffectInstance spInst = new TestMobEffectInstance(speed, 400, 1, false, true, true);
                    Mc264EntityInspect.stampEffectApplied(spInst, t0);
                    checkEq(t0, spInst.appliedNanos, "speed applied stamped");
                    checkEq(t0, spInst.updatedNanos, "speed updated stamped");

                    // Periodic 600-tick sync passes doRefreshAttributes=false and MUST NOT bump updatedNanos.
                    Mc264EntityInspect.onLivingEffectUpdated(effCow, spInst, false);
                    checkEq(t0, spInst.updatedNanos, "600-tick sync (false) does not bump updatedNanos");

                    // Rejected weaker/shorter MobEffectInstance.update returns false -> caller does not stamp.
                    TestMobEffectInstance weaker = new TestMobEffectInstance(speed, 100, 0, false, true, true);
                    check(!spInst.update(weaker), "weaker/shorter update rejected by vanilla");
                    checkEq(t0, spInst.updatedNanos, "rejected update leaves updatedNanos unchanged");

                    // Accepted refresh (longer duration, same amplifier) returns true -> bumps updated only.
                    TestMobEffectInstance longer = new TestMobEffectInstance(speed, 800, 1, false, true, true);
                    check(spInst.update(longer), "longer update accepted by vanilla");
                    long t1 = t0 + 1_250_000_000L; // +1250 ms
                    Mc264EntityInspect.stampEffectUpdated(spInst, t1);
                    checkEq(t0, spInst.appliedNanos, "accepted refresh keeps appliedNanos");
                    checkEq(t1, spInst.updatedNanos, "accepted refresh bumps updatedNanos");

                    // Live onLivingEffectApplied / onLivingEffectUpdated set non-zero monotonic stamps.
                    TestMobEffectInstance liveInst = new TestMobEffectInstance(poison, -1, 0, true, true, false);
                    Mc264EntityInspect.onLivingEffectApplied(effCow, liveInst);
                    check(liveInst.appliedNanos != 0L && liveInst.appliedNanos == liveInst.updatedNanos,
                        "onLivingEffectApplied stamps equal non-zero applied/updated");
                    long savedApp = liveInst.appliedNanos;
                    liveInst.updatedNanos = savedApp - 5_000_000L;
                    Mc264EntityInspect.onLivingEffectUpdated(effCow, liveInst, true);
                    checkEq(savedApp, liveInst.appliedNanos, "onLivingEffectUpdated preserves appliedNanos");
                    check(liveInst.updatedNanos - savedApp >= 0L, "onLivingEffectUpdated advances updatedNanos");
                    // Replacement via forceAddEffect calls onLivingEffectApplied -> resets both stamps to equal instant.
                    long t2 = t0 + 1_450_000_000L; // +1450 ms
                    Mc264EntityInspect.stampEffectApplied(liveInst, t2);
                    checkEq(t2, liveInst.appliedNanos, "replacement resets appliedNanos");
                    checkEq(t2, liveInst.updatedNanos, "replacement resets updatedNanos");

                    // 0L nanoTime collision maps to 1L (never mistaken for unknown sentinel).
                    TestMobEffectInstance zeroInst = new TestMobEffectInstance(glowing, 100, 0, false, false, true);
                    Mc264EntityInspect.stampEffectApplied(zeroInst, 0L);
                    checkEq(1L, zeroInst.appliedNanos, "0L applied mapped to 1L");
                    checkEq(1L, zeroInst.updatedNanos, "0L updated mapped to 1L");

                    // NBT-loaded effect (applied=0, updated=0), then refreshed -> applied stays UNKNOWN, updated known.
                    TestMobEffectInstance glowInst = new TestMobEffectInstance(glowing, 300, 0, false, false, true);
                    long t3 = t0 + 1_480_000_000L; // +1480 ms
                    Mc264EntityInspect.stampEffectUpdated(glowInst, t3);
                    checkEq(0L, glowInst.appliedNanos, "NBT-loaded then refreshed keeps appliedNanos 0L");
                    checkEq(t3, glowInst.updatedNanos, "NBT-loaded then refreshed sets updatedNanos");

                    // Unpatched MobEffectInstance (simulating unmodified/NBT-loaded) reports both times UNKNOWN.
                    var unpatchedRegen = new net.minecraft.world.effect.MobEffectInstance(regen, 60, 2, false, true, true);

                    activeMap.put(speed, spInst);
                    activeMap.put(poison, liveInst);
                    activeMap.put(glowing, glowInst);
                    activeMap.put(regen, unpatchedRegen);

                    long now = t0 + 1_500_000_000L; // +1500 ms
                    byte[] exOut = new byte[PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES];
                    int exLen = Mc264EntityInspect.encodeEntityEffectsEx(effCow, 64, now, exOut, exOut.length);
                    checkEq(4 + 4 * 40, exLen, "4 active effects encoded (164 B)");
                    checkEq(4, PlayerOpsCodec.le32(exOut, 0), "count == 4");
                    Map<Long, Integer> byHash = new HashMap<>();
                    for (int i = 0; i < 4; i++) {
                        int at = 4 + i * 40;
                        byHash.put(PlayerOpsCodec.le64(exOut, at), at);
                        check(exOut[at + 21] == 0 && exOut[at + 22] == 0 && exOut[at + 23] == 0, "pad bytes zeroed");
                    }
                    // Speed: BENEFICIAL, amp 1, dur 800, visible+showIcon, applied 1500 ms, updated 250 ms.
                    int sAt = byHash.get(speedHash);
                    checkEq(1, PlayerOpsCodec.le32(exOut, sAt + 8), "speed amp");
                    checkEq(800, PlayerOpsCodec.le32(exOut, sAt + 12), "speed refreshed duration");
                    checkEq(ServerEventCodec.ENTITY_EFFECT_FLAG_BENEFICIAL
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_VISIBLE
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_SHOW_ICON
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME,
                        PlayerOpsCodec.le32(exOut, sAt + 16), "speed flags");
                    checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_BENEFICIAL, exOut[sAt + 20], "speed cat");
                    checkEq(1500L, PlayerOpsCodec.le64(exOut, sAt + 24), "speed applied 1500 ms");
                    checkEq(250L, PlayerOpsCodec.le64(exOut, sAt + 32), "speed updated 250 ms");

                    // Poison: HARMFUL, infinite (-1), ambient+visible (no showIcon), replaced at +1450 -> 50/50 ms.
                    int pAt = byHash.get(poisonHash);
                    checkEq(0, PlayerOpsCodec.le32(exOut, pAt + 8), "poison amp");
                    checkEq(net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION,
                        PlayerOpsCodec.le32(exOut, pAt + 12), "poison infinite duration -1");
                    checkEq(ServerEventCodec.ENTITY_EFFECT_FLAG_HARMFUL
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_AMBIENT
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_VISIBLE
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME,
                        PlayerOpsCodec.le32(exOut, pAt + 16), "poison flags");
                    checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_HARMFUL, exOut[pAt + 20], "poison cat");
                    checkEq(50L, PlayerOpsCodec.le64(exOut, pAt + 24), "poison applied 50 ms");
                    checkEq(50L, PlayerOpsCodec.le64(exOut, pAt + 32), "poison updated 50 ms");

                    // Glowing: NEUTRAL, showIcon only, applied UNKNOWN, updated 20 ms.
                    int gAt = byHash.get(glowingHash);
                    checkEq(ServerEventCodec.ENTITY_EFFECT_FLAG_NEUTRAL
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_SHOW_ICON
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME,
                        PlayerOpsCodec.le32(exOut, gAt + 16), "glowing flags");
                    checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL, exOut[gAt + 20], "glowing cat");
                    checkEq(ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN,
                        PlayerOpsCodec.le64(exOut, gAt + 24), "glowing applied UNKNOWN");
                    checkEq(20L, PlayerOpsCodec.le64(exOut, gAt + 32), "glowing updated 20 ms");

                    // Regen: unpatched -> BENEFICIAL, both UNKNOWN, HAS_*_TIME clear.
                    int rAt = byHash.get(regenHash);
                    checkEq(ServerEventCodec.ENTITY_EFFECT_FLAG_BENEFICIAL
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_VISIBLE
                        | ServerEventCodec.ENTITY_EFFECT_FLAG_SHOW_ICON,
                        PlayerOpsCodec.le32(exOut, rAt + 16), "regen flags (no HAS_*_TIME)");
                    checkEq(ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN,
                        PlayerOpsCodec.le64(exOut, rAt + 24), "regen applied UNKNOWN");
                    checkEq(ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN,
                        PlayerOpsCodec.le64(exOut, rAt + 32), "regen updated UNKNOWN");

                    // reqMax and outCap bounding.
                    checkEq(4 + 2 * 40, Mc264EntityInspect.encodeEntityEffectsEx(effCow, 2, now, exOut, exOut.length), "reqMax=2 cap");
                    checkEq(2, PlayerOpsCodec.le32(exOut, 0), "reqMax=2 count");
                    checkEq(4 + 1 * 40, Mc264EntityInspect.encodeEntityEffectsEx(effCow, 64, now, exOut, 4 + 79), "outCap=83 fits 1");
                    checkEq(1, PlayerOpsCodec.le32(exOut, 0), "outCap=83 count 1");
                    checkEq(4, Mc264EntityInspect.encodeEntityEffectsEx(effCow, 0, now, exOut, exOut.length), "reqMax=0 -> 0");
                    checkEq(4, Mc264EntityInspect.encodeEntityEffectsEx(effCow, -1, now, exOut, exOut.length), "reqMax=-1 -> 0");
                    checkEq(4, Mc264EntityInspect.encodeEntityEffectsEx(effCow, 4, now, exOut, 43), "outCap=43 -> 0");
                    checkEq(0, PlayerOpsCodec.le32(exOut, 0), "outCap=43 count 0");

                    // Non-LivingEntity and non-ServerLevel return 0.
                    checkEq(4, Mc264EntityInspect.encodeEntityEffectsEx(itemEnt, 64, now, exOut, exOut.length), "ItemEntity -> 0");
                    checkEq(0, PlayerOpsCodec.le32(exOut, 0), "ItemEntity count 0");
                    cliCow.getActiveEffectsMap().put(speed, spInst);
                    checkEq(4, Mc264EntityInspect.encodeEntityEffectsEx(cliCow, 64, now, exOut, exOut.length), "ClientLevel -> 0");
                    checkEq(0, PlayerOpsCodec.le32(exOut, 0), "ClientLevel count 0");

                    // Full sync dispatch via Mc264PlayerOps (both 39 and legacy 8), transient alias, stopping/stopped, off-thread, removed.
                    serverLevel.entitiesById.put(351, effCow);
                    serverLevel.entitiesById.put(353, itemEnt);
                    Mc264PlayerOps effOps = new Mc264PlayerOps(rt);
                    byte[] eIn = new byte[12];
                    try {
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        PlayerOpsCodec.putLe64(eIn, 0, Mc264Adapter.liveEntityId(351));
                        PlayerOpsCodec.putLe32(eIn, 8, 64);
                        checkEq(4 + 4 * 40,
                            effOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX, eIn, 12, exOut, exOut.length),
                            "handleSyncCall SYNC_OP_ENTITY_EFFECTS_EX hit");

                        // Legacy 20 B SYNC_OP_ENTITY_EFFECTS sets HARMFUL and NEUTRAL bits and never sets HAS_*_TIME.
                        byte[] legOut = new byte[4 + 64 * 20];
                        int legLen = new Mc264EntityInspect(rt).handleSyncCall(
                            fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS, eIn, 12, legOut, legOut.length);
                        checkEq(4 + 4 * 20, legLen, "legacy entity_effects 20 B layout preserved");
                        Map<Long, Integer> legFlags = new HashMap<>();
                        for (int i = 0; i < 4; i++) {
                            int at = 4 + i * 20;
                            legFlags.put(PlayerOpsCodec.le64(legOut, at), PlayerOpsCodec.le32(legOut, at + 16));
                        }
                        check((legFlags.get(speedHash) & ServerEventCodec.ENTITY_EFFECT_FLAG_CATEGORY_MASK)
                            == ServerEventCodec.ENTITY_EFFECT_FLAG_BENEFICIAL, "legacy speed BENEFICIAL");
                        check((legFlags.get(poisonHash) & ServerEventCodec.ENTITY_EFFECT_FLAG_CATEGORY_MASK)
                            == ServerEventCodec.ENTITY_EFFECT_FLAG_HARMFUL, "legacy poison HARMFUL");
                        check((legFlags.get(glowingHash) & ServerEventCodec.ENTITY_EFFECT_FLAG_CATEGORY_MASK)
                            == ServerEventCodec.ENTITY_EFFECT_FLAG_NEUTRAL, "legacy glowing NEUTRAL");
                        check((legFlags.get(speedHash) & (ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME
                            | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME)) == 0, "legacy omits HAS_*_TIME");

                        // Transient alias resolves on server thread.
                        long eAlias = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 351L;
                        adapter.bindTransientEntity(fakeSrv, eAlias, 351);
                        PlayerOpsCodec.putLe64(eIn, 0, eAlias);
                        checkEq(4 + 4 * 40,
                            effOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX, eIn, 12, exOut, exOut.length),
                            "entity_effects_ex transient alias hit");

                        // Invalid/zero/unknown/non-living IDs return count 0.
                        for (long missId : new long[] { 0L, 351L, 1L << 32, (2L << 32) | 351L, Mc264Adapter.liveEntityId(9998), Mc264Adapter.liveEntityId(353) }) {
                            PlayerOpsCodec.putLe64(eIn, 0, missId);
                            checkEq(4, Mc264EntityInspect.syncEntityEffectsEx(fakeSrv, adapter, eIn, 12, exOut, exOut.length),
                                "entity_effects_ex miss len id=" + missId);
                            checkEq(0, PlayerOpsCodec.le32(exOut, 0), "entity_effects_ex miss count 0 id=" + missId);
                        }

                        // Stopping and stopped server return count 0.
                        PlayerOpsCodec.putLe64(eIn, 0, Mc264Adapter.liveEntityId(351));
                        setField(adapter, Mc264Adapter.class, "serverStopping", true);
                        checkEq(4, Mc264EntityInspect.syncEntityEffectsEx(fakeSrv, adapter, eIn, 12, exOut, exOut.length), "stopping -> 0");
                        checkEq(0, PlayerOpsCodec.le32(exOut, 0), "stopping count 0");
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", true);
                        checkEq(4, Mc264EntityInspect.syncEntityEffectsEx(fakeSrv, adapter, eIn, 12, exOut, exOut.length), "stopped -> 0");
                        checkEq(0, PlayerOpsCodec.le32(exOut, 0), "stopped count 0");
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);

                        // Off-thread refused by handleSyncCall (-1) and returns count 0 on direct call.
                        setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-srv-1159"));
                        checkEq(-1, effOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX, eIn, 12, exOut, exOut.length),
                            "off-thread handleSyncCall refused");
                        checkEq(4, Mc264EntityInspect.syncEntityEffectsEx(fakeSrv, adapter, eIn, 12, exOut, exOut.length),
                            "off-thread direct -> 0");
                        checkEq(0, PlayerOpsCodec.le32(exOut, 0), "off-thread count 0");
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());

                        // 64-entry cap with 70 active effects (unregistered direct holders hash to 0).
                        activeMap.clear();
                        for (int k = 0; k < 70; k++) {
                            var cat = switch (k % 3) {
                                case 0 -> net.minecraft.world.effect.MobEffectCategory.BENEFICIAL;
                                case 1 -> net.minecraft.world.effect.MobEffectCategory.HARMFUL;
                                default -> net.minecraft.world.effect.MobEffectCategory.NEUTRAL;
                            };
                            var dh = Holder.<net.minecraft.world.effect.MobEffect>direct(new TestMobEffect(cat, k));
                            activeMap.put(dh, new TestMobEffectInstance(dh, 100 + k, 0, false, true, true));
                        }
                        byte[] bigOut = new byte[4096];
                        int capLen = Mc264EntityInspect.encodeEntityEffectsEx(effCow, 100, now, bigOut, bigOut.length);
                        checkEq(PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES, capLen, "70 effects capped at 64 (2564 B)");
                        checkEq(64, PlayerOpsCodec.le32(bigOut, 0), "70 effects count capped at 64");
                        checkEq(0L, PlayerOpsCodec.le64(bigOut, 4), "unregistered direct MobEffect hashes to 0");

                        // Removed LivingEntity returns count 0.
                        setField(effCow, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        checkEq(4, Mc264EntityInspect.syncEntityEffectsEx(fakeSrv, adapter, eIn, 12, exOut, exOut.length), "removed -> 0");
                        checkEq(0, PlayerOpsCodec.le32(exOut, 0), "removed count 0");
                    } finally {
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        serverLevel.entitiesById.remove(351);
                        serverLevel.entitiesById.remove(353);
                    }

                    // Real 26.4.1 MobEffectInstance.class patched by Mc264Hooks executes injected accessors directly.
                    ClassLoader baseCl = net.minecraft.world.effect.MobEffectInstance.class.getClassLoader();
                    var resolver = ClassFileHooker.resolverFor(baseCl);
                    byte[] rawMei;
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_MOB_EFFECT_INSTANCE + ".class")) {
                        check(in != null, "MobEffectInstance.class present");
                        rawMei = in.readAllBytes();
                    }
                    byte[] patchedMei = Mc264Hooks.patchClass(Mc264Hooks.CLS_MOB_EFFECT_INSTANCE, rawMei, true, resolver);
                    check(patchedMei != null, "Mc264Hooks patches real MobEffectInstance");
                    var meiVerify = ClassFileHooker.verify(patchedMei, resolver);
                    check(meiVerify.isEmpty(), "patched MobEffectInstance verifies with 0 errors on full CP: " + meiVerify);
                    byte[] rawLe;
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_LIVING_ENTITY + ".class")) {
                        check(in != null, "LivingEntity.class present");
                        rawLe = in.readAllBytes();
                    }
                    byte[] patchedLe = Mc264Hooks.patchClass(Mc264Hooks.CLS_LIVING_ENTITY, rawLe, true, resolver);
                    check(patchedLe != null, "Mc264Hooks patches real LivingEntity");
                    var leVerify = ClassFileHooker.verify(patchedLe, resolver);
                    check(leVerify.isEmpty(), "patched LivingEntity verifies with 0 errors on full CP: " + leVerify);
                    SingleClassLoader mLoader = new SingleClassLoader(baseCl);
                    for (String nest : new String[] { "Details", "BlendState" }) {
                        String res = Mc264Hooks.CLS_MOB_EFFECT_INSTANCE + "$" + nest + ".class";
                        try (java.io.InputStream in = baseCl.getResourceAsStream(res)) {
                            check(in != null, res + " present");
                            mLoader.define("net.minecraft.world.effect.MobEffectInstance$" + nest, in.readAllBytes());
                        }
                    }
                    Class<?> pMeiCls = mLoader.define("net.minecraft.world.effect.MobEffectInstance", patchedMei);
                    Object pMei = pMeiCls.getConstructor(Holder.class, int.class, int.class)
                        .newInstance(speed, 200, 1);
                    check(pMei instanceof com.marrow.bridge.MarrowMobEffectInstanceAccess,
                        "patched MobEffectInstance implements MarrowMobEffectInstanceAccess");
                    var mAcc = (com.marrow.bridge.MarrowMobEffectInstanceAccess) pMei;
                    checkEq(0L, mAcc.marrow$getAppliedNanos(), "patched MobEffectInstance default appliedNanos == 0L");
                    checkEq(0L, mAcc.marrow$getUpdatedNanos(), "patched MobEffectInstance default updatedNanos == 0L");
                    Mc264EntityInspect.stampEffectApplied(pMei, 0L);
                    checkEq(1L, mAcc.marrow$getAppliedNanos(), "patched stampEffectApplied(0L) -> 1L");
                    checkEq(1L, mAcc.marrow$getUpdatedNanos(), "patched stampEffectApplied(0L) updated -> 1L");
                    Mc264EntityInspect.stampEffectUpdated(pMei, 123_456_789L);
                    checkEq(1L, mAcc.marrow$getAppliedNanos(), "patched stampEffectUpdated keeps appliedNanos");
                    checkEq(123_456_789L, mAcc.marrow$getUpdatedNanos(), "patched stampEffectUpdated sets updatedNanos");
                }

                // #1160: WorldRead.entity_drop_timer (40, server-only): Chicken.eggTime, Armadillo.scuteTime, Sniffer SNIFF_COOLDOWN.
                {
                    byte[] dtBuf = new byte[PlayerOpsCodec.ENTITY_DROP_TIMER_RESP_BYTES];
                    byte[] dtIn = new byte[PlayerOpsCodec.ENTITY_DROP_TIMER_REQ_BYTES];

                    var chk = new net.minecraft.world.entity.animal.chicken.Chicken(EntityTypes.CHICKEN, serverMob.level());
                    chk.setId(501);
                    setField(chk, Entity.class, "level", serverLevel);

                    TestArmadillo arm = new TestArmadillo(serverMob.level());
                    arm.setId(502);
                    setField(arm, Entity.class, "level", serverLevel);

                    Armadillo rawArm = new Armadillo(EntityTypes.ARMADILLO, serverMob.level());
                    rawArm.setId(503);
                    setField(rawArm, Entity.class, "level", serverLevel);

                    Sniffer snf = new Sniffer(EntityTypes.SNIFFER, serverMob.level());
                    snf.setId(504);
                    setField(snf, Entity.class, "level", serverLevel);

                    // Chicken: raw eggTime (positive, 0, negative, baby, chicken jockey, Integer.MAX_VALUE).
                    chk.eggTime = 6_543;
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(chk, dtBuf, 10), "chicken eggTime len");
                    checkEq(1, dtBuf[0] & 0xFF, "chicken present");
                    checkEq(PlayerOpsCodec.ENTITY_DROP_TIMER_EGG, dtBuf[1] & 0xFF, "chicken kind EGG");
                    checkEq(6_543L, PlayerOpsCodec.le64(dtBuf, 2), "chicken eggTime 6543");
                    chk.eggTime = 0;
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(chk, dtBuf, 10), "chicken eggTime 0 present");
                    checkEq(1, dtBuf[0] & 0xFF, "chicken 0 present tag");
                    checkEq(0L, PlayerOpsCodec.le64(dtBuf, 2), "chicken eggTime 0 preserved");
                    chk.eggTime = -7;
                    chk.setAge(-1200);
                    chk.setChickenJockey(true);
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(chk, dtBuf, 10), "chicken raw baby/jockey/neg");
                    checkEq(-7L, PlayerOpsCodec.le64(dtBuf, 2), "chicken eggTime -7 unfiltered");
                    chk.eggTime = 4_321;
                    chk.setAge(0);
                    chk.setChickenJockey(false);

                    // Armadillo: raw scuteTime via MarrowArmadilloAccess; unpatched Armadillo fails closed.
                    arm.scuteTime = 9_876;
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(arm, dtBuf, 10), "armadillo scuteTime len");
                    checkEq(1, dtBuf[0] & 0xFF, "armadillo present");
                    checkEq(PlayerOpsCodec.ENTITY_DROP_TIMER_SCUTE, dtBuf[1] & 0xFF, "armadillo kind SCUTE");
                    checkEq(9_876L, PlayerOpsCodec.le64(dtBuf, 2), "armadillo scuteTime 9876");
                    arm.scuteTime = 0;
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(arm, dtBuf, 10), "armadillo scuteTime 0 present");
                    checkEq(0L, PlayerOpsCodec.le64(dtBuf, 2), "armadillo scuteTime 0 preserved");
                    arm.scuteTime = -15;
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(arm, dtBuf, 10), "armadillo scuteTime neg present");
                    checkEq(-15L, PlayerOpsCodec.le64(dtBuf, 2), "armadillo scuteTime -15 preserved");
                    arm.scuteTime = 8_000;
                    dtBuf[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(rawArm, dtBuf, 10), "unpatched armadillo absent len");
                    checkEq(0, dtBuf[0] & 0xFF, "unpatched armadillo absent");

                    // Sniffer: missing, vanilla 9600L, present 0L, > Integer.MAX_VALUE, Long.MAX_VALUE - 1,
                    // non-expiring (setMemory -> MemorySlot.NEVER_EXPIRE == Long.MAX_VALUE), erased, and unregistered/null brain.
                    var sniffMem = net.minecraft.world.entity.ai.memory.MemoryModuleType.SNIFF_COOLDOWN;
                    var unit = net.minecraft.util.Unit.INSTANCE;
                    check(!snf.getBrain().hasMemoryValue(sniffMem), "fresh sniffer has no SNIFF_COOLDOWN");
                    dtBuf[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer missing memory absent len");
                    checkEq(0, dtBuf[0] & 0xFF, "sniffer missing memory absent");

                    snf.getBrain().setMemoryWithExpiry(sniffMem, unit, 9_600L);
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer 9600 len");
                    checkEq(1, dtBuf[0] & 0xFF, "sniffer 9600 present");
                    checkEq(PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, dtBuf[1] & 0xFF, "sniffer kind SNIFF");
                    checkEq(9_600L, PlayerOpsCodec.le64(dtBuf, 2), "sniffer ttl 9600");

                    snf.getBrain().setMemoryWithExpiry(sniffMem, unit, 0L);
                    check(snf.getBrain().hasMemoryValue(sniffMem), "sniffer ttl 0 still VALUE_PRESENT");
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer 0 present len");
                    checkEq(1, dtBuf[0] & 0xFF, "sniffer 0 present tag");
                    checkEq(PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, dtBuf[1] & 0xFF, "sniffer 0 kind SNIFF");
                    checkEq(0L, PlayerOpsCodec.le64(dtBuf, 2), "sniffer ttl 0 distinct from absent");

                    long hugeTtl = 5_000_000_000L;
                    snf.getBrain().setMemoryWithExpiry(sniffMem, unit, hugeTtl);
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer > i32.MAX len");
                    checkEq(hugeTtl, PlayerOpsCodec.le64(dtBuf, 2), "sniffer ttl not narrowed to int");

                    snf.getBrain().setMemoryWithExpiry(sniffMem, unit, Long.MAX_VALUE - 1L);
                    checkEq(10, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer MAX-1 len");
                    checkEq(Long.MAX_VALUE - 1L, PlayerOpsCodec.le64(dtBuf, 2), "sniffer ttl MAX-1 preserved");

                    // Non-expiring memory (MemorySlot.NEVER_EXPIRE == Long.MAX_VALUE, canExpire() == false) -> absent.
                    snf.getBrain().setMemory(sniffMem, unit);
                    check(snf.getBrain().hasMemoryValue(sniffMem), "permanent SNIFF_COOLDOWN is present");
                    checkEq(Long.MAX_VALUE, snf.getBrain().getTimeUntilExpiry(sniffMem), "permanent ttl is Long.MAX_VALUE");
                    dtBuf[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer non-expiring absent len");
                    checkEq(0, dtBuf[0] & 0xFF, "sniffer non-expiring absent");

                    snf.getBrain().eraseMemory(sniffMem);
                    dtBuf[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer erased absent len");
                    checkEq(0, dtBuf[0] & 0xFF, "sniffer erased absent");

                    // Brain without SNIFF_COOLDOWN registered must return absent without throwing IllegalStateException.
                    var savedBrain = snf.getBrain();
                    var emptyBrain = net.minecraft.world.entity.ai.Brain.<Sniffer>provider(java.util.List.of())
                        .makeBrain(snf, net.minecraft.world.entity.ai.Brain.Packed.EMPTY);
                    setField(snf, LivingEntity.class, "brain", emptyBrain);
                    dtBuf[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer unregistered mem absent");
                    checkEq(0, dtBuf[0] & 0xFF, "sniffer unregistered mem tag 0");
                    setField(snf, LivingEntity.class, "brain", null);
                    dtBuf[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(snf, dtBuf, 10), "sniffer null brain absent");
                    checkEq(0, dtBuf[0] & 0xFF, "sniffer null brain tag 0");
                    setField(snf, LivingEntity.class, "brain", savedBrain);
                    snf.getBrain().setMemoryWithExpiry(sniffMem, unit, 1_234L);

                    // Unsupported entity types and non-ServerLevel entities return absent.
                    for (Entity other : new Entity[] { calf, itemEnt }) {
                        dtBuf[0] = 9;
                        checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(other, dtBuf, 10),
                            "unsupported drop timer absent: " + other.getClass().getSimpleName());
                        checkEq(0, dtBuf[0] & 0xFF, "unsupported drop timer tag 0");
                    }
                    var cliChk = new net.minecraft.world.entity.animal.chicken.Chicken(EntityTypes.CHICKEN, serverMob.level());
                    cliChk.eggTime = 100;
                    dtBuf[0] = 9;
                    checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(cliChk, dtBuf, 10), "non-ServerLevel chicken absent");
                    checkEq(0, dtBuf[0] & 0xFF, "non-ServerLevel chicken tag 0");

                    // End-to-end Mc264PlayerOps.handleSyncCall: live IDs, transient alias, misses, stopping/stopped, off-thread, removed.
                    serverLevel.entitiesById.put(501, chk);
                    serverLevel.entitiesById.put(502, arm);
                    serverLevel.entitiesById.put(504, snf);
                    Mc264PlayerOps dtOps = new Mc264PlayerOps(rt);
                    try {
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        PlayerOpsCodec.putLe64(dtIn, 0, Mc264Adapter.liveEntityId(501));
                        checkEq(10, dtOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, dtIn, 8, dtBuf, 10),
                            "handleSyncCall chicken len");
                        checkEq(PlayerOpsCodec.ENTITY_DROP_TIMER_EGG, dtBuf[1] & 0xFF, "handleSyncCall chicken kind");
                        checkEq(4_321L, PlayerOpsCodec.le64(dtBuf, 2), "handleSyncCall chicken ticks");

                        PlayerOpsCodec.putLe64(dtIn, 0, Mc264Adapter.liveEntityId(502));
                        checkEq(10, dtOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, dtIn, 8, dtBuf, 10),
                            "handleSyncCall armadillo len");
                        checkEq(PlayerOpsCodec.ENTITY_DROP_TIMER_SCUTE, dtBuf[1] & 0xFF, "handleSyncCall armadillo kind");
                        checkEq(8_000L, PlayerOpsCodec.le64(dtBuf, 2), "handleSyncCall armadillo ticks");

                        long snfAlias = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 504L;
                        adapter.bindTransientEntity(fakeSrv, snfAlias, 504);
                        PlayerOpsCodec.putLe64(dtIn, 0, snfAlias);
                        checkEq(10, dtOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, dtIn, 8, dtBuf, 10),
                            "handleSyncCall sniffer transient alias len");
                        checkEq(PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, dtBuf[1] & 0xFF, "handleSyncCall sniffer kind");
                        checkEq(1_234L, PlayerOpsCodec.le64(dtBuf, 2), "handleSyncCall sniffer ticks");

                        for (long missId : new long[] { 0L, 501L, 1L << 32, (2L << 32) | 501L, Mc264Adapter.liveEntityId(9998) }) {
                            PlayerOpsCodec.putLe64(dtIn, 0, missId);
                            dtBuf[0] = 9;
                            checkEq(1, Mc264EntityInspect.syncEntityDropTimer(fakeSrv, adapter, dtIn, 8, dtBuf, 10),
                                "drop_timer miss id=" + missId);
                            checkEq(0, dtBuf[0] & 0xFF, "drop_timer miss tag 0");
                        }

                        PlayerOpsCodec.putLe64(dtIn, 0, Mc264Adapter.liveEntityId(501));
                        setField(adapter, Mc264Adapter.class, "serverStopping", true);
                        checkEq(1, Mc264EntityInspect.syncEntityDropTimer(fakeSrv, adapter, dtIn, 8, dtBuf, 10), "stopping drop_timer absent");
                        checkEq(0, dtBuf[0] & 0xFF, "stopping drop_timer tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", true);
                        checkEq(1, Mc264EntityInspect.syncEntityDropTimer(fakeSrv, adapter, dtIn, 8, dtBuf, 10), "stopped drop_timer absent");
                        checkEq(0, dtBuf[0] & 0xFF, "stopped drop_timer tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);

                        setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-srv-1160"));
                        checkEq(-1, dtOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, dtIn, 8, dtBuf, 10),
                            "off-thread handleSyncCall drop_timer refused");
                        dtBuf[0] = 9;
                        checkEq(1, Mc264EntityInspect.syncEntityDropTimer(fakeSrv, adapter, dtIn, 8, dtBuf, 10),
                            "off-thread syncEntityDropTimer absent");
                        checkEq(0, dtBuf[0] & 0xFF, "off-thread syncEntityDropTimer tag 0");
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());

                        // Removed entity returns absent (and stale transient alias returns absent).
                        setField(snf, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        PlayerOpsCodec.putLe64(dtIn, 0, snfAlias);
                        dtBuf[0] = 9;
                        checkEq(1, Mc264EntityInspect.syncEntityDropTimer(fakeSrv, adapter, dtIn, 8, dtBuf, 10),
                            "removed sniffer stale alias absent");
                        checkEq(0, dtBuf[0] & 0xFF, "removed sniffer stale alias tag 0");
                    } finally {
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        serverLevel.entitiesById.remove(501);
                        serverLevel.entitiesById.remove(502);
                        serverLevel.entitiesById.remove(504);
                    }

                    // Real 26.4.1 Armadillo.class patched by Mc264Hooks executes marrow$getScuteTime() directly.
                    ClassLoader baseCl = Armadillo.class.getClassLoader();
                    var resolver = ClassFileHooker.resolverFor(baseCl);
                    byte[] rawArmBytes;
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_ARMADILLO + ".class")) {
                        check(in != null, "Armadillo.class present");
                        rawArmBytes = in.readAllBytes();
                    }
                    byte[] patchedArmBytes = Mc264Hooks.patchClass(Mc264Hooks.CLS_ARMADILLO, rawArmBytes, true, resolver);
                    check(patchedArmBytes != null, "Mc264Hooks patches real Armadillo");
                    SingleClassLoader aLoader = new SingleClassLoader(baseCl);
                    Class<?> pArmCls = aLoader.define("net.minecraft.world.entity.animal.armadillo.Armadillo", patchedArmBytes);
                    Object pArm = alloc(pArmCls);
                    check(pArm instanceof com.marrow.bridge.MarrowArmadilloAccess, "patched Armadillo implements MarrowArmadilloAccess");
                    com.marrow.bridge.MarrowArmadilloAccess aAcc = (com.marrow.bridge.MarrowArmadilloAccess) pArm;
                    checkEq(0, aAcc.marrow$getScuteTime(), "patched marrow$getScuteTime default 0");
                    setField(pArm, pArmCls, "scuteTime", 7_654);
                    checkEq(7_654, aAcc.marrow$getScuteTime(), "patched marrow$getScuteTime == 7654");
                    setField(pArm, pArmCls, "scuteTime", -3);
                    checkEq(-3, aAcc.marrow$getScuteTime(), "patched marrow$getScuteTime == -3");
                }

                // #1162: Display.ItemDisplay slot-0 mirroring + WorldRead.entity_block_state (41, common).
                {
                    // 1. ItemDisplay mirroring via Mc264EntityExtras.Tracker (set/unchanged/replace/clear/unload/removed).
                    com.marrow.hostcore.ComponentInternBridge bridge = rt.componentBridge();
                    int basePinned = bridge.pinnedCount();
                    com.marrow.hostcore.OffHeapRegion existingRing = rt.entityMirrorRing();
                    if (existingRing != null) {
                        com.marrow.hostcore.DualSpscRing drain = com.marrow.hostcore.DualSpscRing.attach(existingRing);
                        while (drain.tryPop() != null) {
                            // drain prior test frames
                        }
                    }
                    int itemOff = com.marrow.hostcore.EntityExtrasCodec.HEADER_BYTES
                        + com.marrow.hostcore.EntityExtrasCodec.RECORD_HEADER_BYTES
                        + com.marrow.hostcore.EntityExtrasCodec.UUID_BYTES;
                    int opOff = com.marrow.hostcore.EntityExtrasCodec.HEADER_BYTES + 8;
                    int maskOff = com.marrow.hostcore.EntityExtrasCodec.HEADER_BYTES + 9;

                    TestItemDisplay itemDisp = new TestItemDisplay(serverMob.level());
                    itemDisp.setId(511);
                    ItemStack namedSword = new ItemStack(Items.DIAMOND_SWORD);
                    namedSword.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                        net.minecraft.network.chat.Component.literal("Display Blade"));
                    itemDisp.displayed = namedSword;

                    Mc264EntityExtras.Tracker cliTracker = new Mc264EntityExtras.Tracker(false);
                    List<Entity> dispWorld = new ArrayList<>(List.of(itemDisp));
                    cliTracker.sync(dispWorld, adapter, rt, 1);
                    com.marrow.hostcore.DualSpscRing ring =
                        com.marrow.hostcore.DualSpscRing.attach(rt.entityMirrorRing());
                    byte[] rawF = ring.tryPop();
                    check(rawF != null, "i1162: ItemDisplay initial EEX1 frame published");
                    java.nio.ByteBuffer fb0 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    checkEq(itemOff + com.marrow.hostcore.EntityExtrasCodec.ITEM_BYTES, fb0.capacity(),
                        "i1162: ItemDisplay initial frame size");
                    checkEq(com.marrow.hostcore.EntityExtrasCodec.OP_SET, fb0.get(opOff), "i1162: initial OP_SET");
                    checkEq(com.marrow.hostcore.EntityExtrasCodec.HAS_UUID
                        | com.marrow.hostcore.EntityExtrasCodec.HAS_MAIN_ITEM,
                        fb0.get(maskOff) & 0xFF, "i1162: ItemDisplay slot-0 HAS_MAIN_ITEM");
                    checkEq(adapter.itemHash(Items.DIAMOND_SWORD), fb0.getLong(itemOff), "i1162: sword itemHash");
                    checkEq(1, fb0.getInt(itemOff + 8), "i1162: sword count 1");
                    int meta1 = fb0.getInt(itemOff + 16);
                    check(com.marrow.hostcore.ComponentInternBridge.isJvmMetaId(meta1), "i1162: sword metaId interned");
                    checkEq(1, bridge.refCount(meta1), "i1162: sword metaId refCount 1");
                    checkEq(basePinned + 1, bridge.pinnedCount(), "i1162: one pinned component");

                    // Unchanged tick emits zero ring traffic.
                    cliTracker.sync(dispWorld, adapter, rt, 2);
                    check(ring.tryPop() == null, "i1162: unchanged ItemDisplay emits no frame");
                    checkEq(1, bridge.refCount(meta1), "i1162: unchanged metaId stays refCount 1");

                    // Replace with a different named stack (count 3): old metaId released, new pinned.
                    ItemStack namedGem = new ItemStack(Items.EMERALD, 3);
                    namedGem.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                        net.minecraft.network.chat.Component.literal("Display Gem"));
                    itemDisp.displayed = namedGem;
                    cliTracker.sync(dispWorld, adapter, rt, 3);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: replaced ItemDisplay frame published");
                    fb0 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    checkEq(adapter.itemHash(Items.EMERALD), fb0.getLong(itemOff), "i1162: emerald itemHash");
                    checkEq(3, fb0.getInt(itemOff + 8), "i1162: emerald count 3");
                    int meta2 = fb0.getInt(itemOff + 16);
                    check(com.marrow.hostcore.ComponentInternBridge.isJvmMetaId(meta2) && meta2 != meta1,
                        "i1162: emerald distinct metaId");
                    checkEq(0, bridge.refCount(meta1), "i1162: replaced sword metaId released");
                    checkEq(1, bridge.refCount(meta2), "i1162: emerald metaId refCount 1");

                    // Replace with same item & count, different custom name (component-only change).
                    ItemStack renamedGem = new ItemStack(Items.EMERALD, 3);
                    renamedGem.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                        net.minecraft.network.chat.Component.literal("Display Gem II"));
                    itemDisp.displayed = renamedGem;
                    cliTracker.sync(dispWorld, adapter, rt, 4);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: renamed ItemDisplay frame published");
                    fb0 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    int meta3 = fb0.getInt(itemOff + 16);
                    check(com.marrow.hostcore.ComponentInternBridge.isJvmMetaId(meta3) && meta3 != meta2,
                        "i1162: renamed gem distinct metaId");
                    checkEq(0, bridge.refCount(meta2), "i1162: old gem metaId released");
                    checkEq(1, bridge.refCount(meta3), "i1162: renamed gem metaId refCount 1");

                    // Clear to EMPTY: emits UUID-only OP_SET and releases metaId.
                    itemDisp.displayed = ItemStack.EMPTY;
                    cliTracker.sync(dispWorld, adapter, rt, 5);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: cleared ItemDisplay frame published");
                    fb0 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    checkEq(itemOff, fb0.capacity(), "i1162: cleared ItemDisplay is UUID-only");
                    checkEq(com.marrow.hostcore.EntityExtrasCodec.HAS_UUID, fb0.get(maskOff) & 0xFF,
                        "i1162: cleared ItemDisplay mask HAS_UUID only");
                    checkEq(0, bridge.refCount(meta3), "i1162: cleared gem metaId released");
                    checkEq(basePinned, bridge.pinnedCount(), "i1162: pinnedCount back to baseline after clear");

                    // Null return from accessor is treated as empty with no throw.
                    itemDisp.displayed = null;
                    cliTracker.sync(dispWorld, adapter, rt, 6);
                    check(ring.tryPop() == null, "i1162: null displayed stack matches empty");

                    // Re-populate and unload (empty entity list): emits OP_REMOVE and releases metaId.
                    itemDisp.displayed = namedSword.copy();
                    cliTracker.sync(dispWorld, adapter, rt, 7);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: re-set ItemDisplay frame published");
                    int meta4 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(itemOff + 16);
                    checkEq(1, bridge.refCount(meta4), "i1162: re-set metaId pinned");
                    cliTracker.sync(List.of(), adapter, rt, 8);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: unloaded ItemDisplay OP_REMOVE published");
                    fb0 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    checkEq(com.marrow.hostcore.EntityExtrasCodec.OP_REMOVE, fb0.get(opOff), "i1162: unload OP_REMOVE");
                    checkEq(Mc264Adapter.liveEntityId(511),
                        fb0.getLong(com.marrow.hostcore.EntityExtrasCodec.HEADER_BYTES), "i1162: unload entity id");
                    checkEq(0, bridge.refCount(meta4), "i1162: unload releases metaId");
                    checkEq(basePinned, bridge.pinnedCount(), "i1162: pinnedCount back to baseline after unload");

                    // Server tracker + ItemFrame control + removed ItemDisplay cleanup + unpatched ItemDisplay.
                    Mc264EntityExtras.Tracker srvTracker = new Mc264EntityExtras.Tracker(true);
                    srvTracker.sync(dispWorld, adapter, rt, 9);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: server tracker mirrors ItemDisplay");
                    fb0 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    checkEq(com.marrow.hostcore.EntityExtrasCodec.HAS_UUID
                        | com.marrow.hostcore.EntityExtrasCodec.HAS_MAIN_ITEM,
                        fb0.get(maskOff) & 0xFF, "i1162: server tracker ItemDisplay HAS_MAIN_ITEM");
                    int meta5 = fb0.getInt(itemOff + 16);
                    setField(itemDisp, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                    srvTracker.sync(dispWorld, adapter, rt, 10);
                    rawF = ring.tryPop();
                    check(rawF != null && rawF[opOff] == com.marrow.hostcore.EntityExtrasCodec.OP_REMOVE,
                        "i1162: removed ItemDisplay pruned with OP_REMOVE");
                    checkEq(0, bridge.refCount(meta5), "i1162: removed ItemDisplay releases metaId");
                    setField(itemDisp, Entity.class, "removalReason", null);

                    ItemFrame ctrlFrame = new ItemFrame(EntityTypes.ITEM_FRAME, serverMob.level());
                    ctrlFrame.setId(512);
                    ctrlFrame.setSilent(true);
                    ctrlFrame.setItem(new ItemStack(Items.APPLE), false);
                    srvTracker.sync(List.of(ctrlFrame), adapter, rt, 11);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: ItemFrame control published");
                    fb0 = java.nio.ByteBuffer.wrap(rawF).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    checkEq(com.marrow.hostcore.EntityExtrasCodec.HAS_UUID
                        | com.marrow.hostcore.EntityExtrasCodec.HAS_MAIN_ITEM,
                        fb0.get(maskOff) & 0xFF, "i1162: ItemFrame control HAS_MAIN_ITEM");
                    checkEq(adapter.itemHash(Items.APPLE), fb0.getLong(itemOff), "i1162: ItemFrame control apple");

                    var rawItemDisp = new net.minecraft.world.entity.Display.ItemDisplay(
                        EntityTypes.ITEM_DISPLAY, serverMob.level());
                    rawItemDisp.setId(513);
                    Objects.requireNonNull(rawItemDisp.getSlot(0)).set(namedSword.copy());
                    cliTracker.sync(List.of(rawItemDisp), adapter, rt, 12);
                    rawF = ring.tryPop();
                    check(rawF != null, "i1162: unpatched ItemDisplay publishes UUID-only");
                    checkEq(com.marrow.hostcore.EntityExtrasCodec.HAS_UUID, rawF[maskOff] & 0xFF,
                        "i1162: unpatched ItemDisplay fails closed to empty slot 0");
                    cliTracker.resetLocal();
                    srvTracker.resetLocal();
                    while (ring.tryPop() != null) {
                        // keep ring clean for later assertions
                    }
                    checkEq(basePinned, bridge.pinnedCount(), "i1162: zero leaked pinned components");

                    // 2. BlockDisplay & FallingBlockEntity block state encoding (air vs stone vs change vs missing).
                    byte[] bsIn = new byte[8];
                    byte[] bsOut = new byte[5];
                    var airState = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
                    var stoneState = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
                    var oakLogX = net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS,
                            net.minecraft.core.Direction.Axis.X);
                    var sandState = net.minecraft.world.level.block.Blocks.SAND.defaultBlockState();
                    var redSandState = net.minecraft.world.level.block.Blocks.RED_SAND.defaultBlockState();
                    int airId = net.minecraft.world.level.block.Block.getId(airState);
                    int stoneId = net.minecraft.world.level.block.Block.getId(stoneState);
                    int oakLogXId = net.minecraft.world.level.block.Block.getId(oakLogX);
                    int sandId = net.minecraft.world.level.block.Block.getId(sandState);
                    int redSandId = net.minecraft.world.level.block.Block.getId(redSandState);
                    checkEq(0, airId, "i1162: minecraft:air Block.getId == 0");
                    check(stoneId > 0 && oakLogXId > 0 && oakLogXId != stoneId && sandId > 0 && redSandId > 0,
                        "i1162: non-air state IDs distinct and positive");

                    TestBlockDisplay blockDisp = new TestBlockDisplay(serverMob.level());
                    blockDisp.setId(521);
                    setField(blockDisp, Entity.class, "level", serverLevel);
                    // Air is .Some(0), NOT .None.
                    checkEq(5, Mc264EntityInspect.encodeEntityBlockState(blockDisp, bsOut), "i1162: BlockDisplay air len 5");
                    checkEq(1, bsOut[0] & 0xFF, "i1162: BlockDisplay air present tag 1");
                    checkEq(0, PlayerOpsCodec.le32(bsOut, 1), "i1162: BlockDisplay air stateId 0");

                    // Stone -> non-default OakLog[axis=x] -> back to air -> null.
                    blockDisp.displayed = stoneState;
                    checkEq(5, Mc264EntityInspect.encodeEntityBlockState(blockDisp, bsOut), "i1162: BlockDisplay stone len");
                    checkEq(1, bsOut[0] & 0xFF, "i1162: BlockDisplay stone tag");
                    checkEq(stoneId, PlayerOpsCodec.le32(bsOut, 1), "i1162: BlockDisplay stone id");

                    blockDisp.displayed = oakLogX;
                    checkEq(5, Mc264EntityInspect.encodeEntityBlockState(blockDisp, bsOut), "i1162: BlockDisplay oak_log len");
                    checkEq(oakLogXId, PlayerOpsCodec.le32(bsOut, 1), "i1162: BlockDisplay oak_log[axis=x] id");

                    blockDisp.displayed = airState;
                    checkEq(5, Mc264EntityInspect.encodeEntityBlockState(blockDisp, bsOut), "i1162: BlockDisplay back-to-air len");
                    checkEq(1, bsOut[0] & 0xFF, "i1162: BlockDisplay back-to-air tag");
                    checkEq(0, PlayerOpsCodec.le32(bsOut, 1), "i1162: BlockDisplay back-to-air id 0");

                    blockDisp.displayed = null;
                    checkEq(1, Mc264EntityInspect.encodeEntityBlockState(blockDisp, bsOut), "i1162: BlockDisplay null state len");
                    checkEq(0, bsOut[0] & 0xFF, "i1162: BlockDisplay null state absent");
                    blockDisp.displayed = stoneState;

                    // Unpatched BlockDisplay fails closed to absent.
                    var rawBlockDisp = new net.minecraft.world.entity.Display.BlockDisplay(
                        EntityTypes.BLOCK_DISPLAY, serverMob.level());
                    rawBlockDisp.setId(522);
                    checkEq(1, Mc264EntityInspect.encodeEntityBlockState(rawBlockDisp, bsOut), "i1162: unpatched BlockDisplay len");
                    checkEq(0, bsOut[0] & 0xFF, "i1162: unpatched BlockDisplay absent");

                    // FallingBlockEntity: default sand, changed red_sand, air, and null.
                    var falling = new net.minecraft.world.entity.item.FallingBlockEntity(
                        EntityTypes.FALLING_BLOCK, serverMob.level());
                    falling.setId(523);
                    setField(falling, Entity.class, "level", serverLevel);
                    checkEq(5, Mc264EntityInspect.encodeEntityBlockState(falling, bsOut), "i1162: FallingBlock sand len");
                    checkEq(1, bsOut[0] & 0xFF, "i1162: FallingBlock sand tag");
                    checkEq(sandId, PlayerOpsCodec.le32(bsOut, 1), "i1162: FallingBlock sand id");

                    setField(falling, net.minecraft.world.entity.item.FallingBlockEntity.class, "blockState", redSandState);
                    checkEq(5, Mc264EntityInspect.encodeEntityBlockState(falling, bsOut), "i1162: FallingBlock red_sand len");
                    checkEq(redSandId, PlayerOpsCodec.le32(bsOut, 1), "i1162: FallingBlock red_sand id");

                    setField(falling, net.minecraft.world.entity.item.FallingBlockEntity.class, "blockState", airState);
                    checkEq(5, Mc264EntityInspect.encodeEntityBlockState(falling, bsOut), "i1162: FallingBlock air len");
                    checkEq(1, bsOut[0] & 0xFF, "i1162: FallingBlock air tag");
                    checkEq(0, PlayerOpsCodec.le32(bsOut, 1), "i1162: FallingBlock air id 0");
                    setField(falling, net.minecraft.world.entity.item.FallingBlockEntity.class, "blockState", sandState);

                    // Unsupported entity types return absent.
                    for (Entity unsup : new Entity[] { serverMob, itemDisp, ctrlFrame }) {
                        bsOut[0] = 9;
                        checkEq(1, Mc264EntityInspect.encodeEntityBlockState(unsup, bsOut),
                            "i1162: unsupported len " + unsup.getClass().getSimpleName());
                        checkEq(0, bsOut[0] & 0xFF,
                            "i1162: unsupported absent " + unsup.getClass().getSimpleName());
                    }

                    // 3. Server-thread and client-thread routing, stopping/stopped, invalid/stale, off-thread, removed.
                    serverLevel.entitiesById.put(521, blockDisp);
                    serverLevel.entitiesById.put(523, falling);
                    serverLevel.entitiesById.put(511, itemDisp);
                    try {
                        Mc264PlayerOps bsSrvOps = new Mc264PlayerOps(rt);
                        PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(521));
                        checkEq(5, bsSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsIn, 8, bsOut, 5),
                            "i1162: server BlockDisplay hit");
                        checkEq(stoneId, PlayerOpsCodec.le32(bsOut, 1), "i1162: server BlockDisplay stone");

                        PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(523));
                        checkEq(5, bsSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsIn, 8, bsOut, 5),
                            "i1162: server FallingBlock hit");
                        checkEq(sandId, PlayerOpsCodec.le32(bsOut, 1), "i1162: server FallingBlock sand");

                        PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(511));
                        checkEq(1, bsSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsIn, 8, bsOut, 5),
                            "i1162: server ItemDisplay absent");
                        checkEq(0, bsOut[0] & 0xFF, "i1162: server ItemDisplay tag 0");

                        for (long missId : new long[] { 0L, 521L, 1L << 32, (2L << 32) | 521L, Mc264Adapter.liveEntityId(9998) }) {
                            PlayerOpsCodec.putLe64(bsIn, 0, missId);
                            checkEq(1, Mc264EntityInspect.syncEntityBlockState(fakeSrv, adapter, bsIn, 8, bsOut, 5),
                                "i1162: server miss id=" + missId);
                            checkEq(0, bsOut[0] & 0xFF, "i1162: server miss tag 0");
                        }

                        PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(521));
                        setField(adapter, Mc264Adapter.class, "serverStopping", true);
                        checkEq(1, Mc264EntityInspect.syncEntityBlockState(fakeSrv, adapter, bsIn, 8, bsOut, 5),
                            "i1162: stopping server absent");
                        checkEq(0, bsOut[0] & 0xFF, "i1162: stopping tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", true);
                        checkEq(1, Mc264EntityInspect.syncEntityBlockState(fakeSrv, adapter, bsIn, 8, bsOut, 5),
                            "i1162: stopped server absent");
                        checkEq(0, bsOut[0] & 0xFF, "i1162: stopped tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);

                        Field clF = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
                        clF.setAccessible(true);
                        Object savedCl = clF.get(null);
                        boolean[] onCli = { true };
                        int[] cliHits = { 0 };
                        TestBlockDisplay cliAirDisp = new TestBlockDisplay(serverMob.level());
                        cliAirDisp.setId(621);
                        cliAirDisp.displayed = airState;
                        Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                            @Override public boolean isClientThread() { return onCli[0]; }
                            @Override public Level clientLevelForDim(int dim) { return null; }
                            @Override public Entity clientEntityById(int mcId) {
                                cliHits[0]++;
                                if (mcId == 621) return cliAirDisp;
                                if (mcId == 523) return falling;
                                return null;
                            }
                            @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                            @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                        });
                        Path bsCliTmp = Files.createDirectories(tmp.resolve("client-block-state"));
                        HostCoreRuntime bsCliRt = new HostCoreRuntime(mod, bsCliTmp, HostAbi.MC_26_4_1, true, false, false);
                        try {
                            setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-srv-1162"));
                            PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(621));
                            checkEq(1, Mc264EntityInspect.syncEntityBlockState(fakeSrv, adapter, bsIn, 8, bsOut, 5),
                                "i1162: ded off-thread absent");
                            checkEq(0, bsOut[0] & 0xFF, "i1162: ded off-thread tag 0");
                            checkEq(0, cliHits[0], "i1162: ded never calls clientLookup");

                            Mc264Adapter bsCliAd = alloc(Mc264Adapter.class);
                            setField(bsCliAd, Mc264Adapter.class, "runtime", bsCliRt);
                            Mc264PlayerOps bsCliOps = new Mc264PlayerOps(bsCliRt);
                            checkEq(5, bsCliOps.handleSyncCall(null, bsCliAd, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsIn, 8, bsOut, 5),
                                "i1162: client-thread BlockDisplay air hit");
                            checkEq(1, bsOut[0] & 0xFF, "i1162: client-thread air tag 1");
                            checkEq(0, PlayerOpsCodec.le32(bsOut, 1), "i1162: client-thread air id 0");

                            cliAirDisp.displayed = stoneState;
                            checkEq(5, bsCliOps.handleSyncCall(fakeSrv, bsCliAd, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsIn, 8, bsOut, 5),
                                "i1162: client-thread BlockDisplay stone hit (integrated server off-thread)");
                            checkEq(stoneId, PlayerOpsCodec.le32(bsOut, 1), "i1162: client-thread stone id");

                            PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(523));
                            checkEq(5, bsCliOps.handleSyncCall(null, bsCliAd, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsIn, 8, bsOut, 5),
                                "i1162: client-thread FallingBlock hit");
                            checkEq(sandId, PlayerOpsCodec.le32(bsOut, 1), "i1162: client-thread FallingBlock sand");

                            // Transient gen and off-client-thread rejected.
                            PlayerOpsCodec.putLe64(bsIn, 0, (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 621L);
                            checkEq(1, Mc264EntityInspect.syncEntityBlockState(null, bsCliAd, bsIn, 8, bsOut, 5),
                                "i1162: client transient gen absent");
                            checkEq(0, bsOut[0] & 0xFF, "i1162: client transient gen tag 0");
                            onCli[0] = false;
                            PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(621));
                            checkEq(1, Mc264EntityInspect.syncEntityBlockState(null, bsCliAd, bsIn, 8, bsOut, 5),
                                "i1162: off-client-thread absent");
                            checkEq(0, bsOut[0] & 0xFF, "i1162: off-client-thread tag 0");
                        } finally {
                            bsCliRt.shutdown();
                            clF.set(null, savedCl);
                            setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        }

                        // Removed BlockDisplay and FallingBlockEntity return absent.
                        setField(blockDisp, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        setField(falling, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(521));
                        checkEq(1, Mc264EntityInspect.syncEntityBlockState(fakeSrv, adapter, bsIn, 8, bsOut, 5),
                            "i1162: removed BlockDisplay absent");
                        checkEq(0, bsOut[0] & 0xFF, "i1162: removed BlockDisplay tag 0");
                        PlayerOpsCodec.putLe64(bsIn, 0, Mc264Adapter.liveEntityId(523));
                        checkEq(1, Mc264EntityInspect.syncEntityBlockState(fakeSrv, adapter, bsIn, 8, bsOut, 5),
                            "i1162: removed FallingBlock absent");
                        checkEq(0, bsOut[0] & 0xFF, "i1162: removed FallingBlock tag 0");
                    } finally {
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        serverLevel.entitiesById.remove(521);
                        serverLevel.entitiesById.remove(523);
                        serverLevel.entitiesById.remove(511);
                    }

                    // 4. Real 26.4.1 Display$ItemDisplay and Display$BlockDisplay patched by Mc264Hooks execute directly.
                    ClassLoader baseCl = net.minecraft.world.entity.Display.class.getClassLoader();
                    var resolver = ClassFileHooker.resolverFor(baseCl);
                    byte[] rawIdBytes;
                    byte[] rawBdBytes;
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_ITEM_DISPLAY + ".class")) {
                        check(in != null, "i1162: Display$ItemDisplay.class present");
                        rawIdBytes = in.readAllBytes();
                    }
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_BLOCK_DISPLAY + ".class")) {
                        check(in != null, "i1162: Display$BlockDisplay.class present");
                        rawBdBytes = in.readAllBytes();
                    }
                    byte[] patchedIdBytes = Mc264Hooks.patchClass(Mc264Hooks.CLS_ITEM_DISPLAY, rawIdBytes, true, resolver);
                    byte[] patchedBdBytes = Mc264Hooks.patchClass(Mc264Hooks.CLS_BLOCK_DISPLAY, rawBdBytes, true, resolver);
                    check(patchedIdBytes != null && patchedBdBytes != null,
                        "i1162: Mc264Hooks patches real Display$ItemDisplay and Display$BlockDisplay");
                    var idVerify = ClassFileHooker.verify(patchedIdBytes, resolver);
                    var bdVerify = ClassFileHooker.verify(patchedBdBytes, resolver);
                    check(idVerify.isEmpty(), "i1162: patched ItemDisplay verifies cleanly: " + idVerify);
                    check(bdVerify.isEmpty(), "i1162: patched BlockDisplay verifies cleanly: " + bdVerify);
                    SingleClassLoader dLoader = new SingleClassLoader(baseCl);
                    Class<?> pIdCls = dLoader.define("net.minecraft.world.entity.Display$ItemDisplay", patchedIdBytes);
                    Class<?> pBdCls = dLoader.define("net.minecraft.world.entity.Display$BlockDisplay", patchedBdBytes);
                    Object pId = pIdCls.getConstructor(net.minecraft.world.entity.EntityType.class, Level.class)
                        .newInstance(EntityTypes.ITEM_DISPLAY, serverMob.level());
                    check(pId instanceof ItemDisplayAccess, "i1162: patched ItemDisplay implements ItemDisplayAccess");
                    ItemDisplayAccess idAcc = (ItemDisplayAccess) pId;
                    check(idAcc.marrow$getItemStack().isEmpty(), "i1162: patched ItemDisplay defaults empty");
                    java.lang.reflect.Method setItemM = pIdCls.getDeclaredMethod("setItemStack", ItemStack.class);
                    setItemM.setAccessible(true);
                    setItemM.invoke(pId, namedSword);
                    check(ItemStack.matches(namedSword, idAcc.marrow$getItemStack()),
                        "i1162: patched ItemDisplay.marrow$getItemStack returns set stack");
                    setItemM.invoke(pId, ItemStack.EMPTY);
                    check(idAcc.marrow$getItemStack().isEmpty(),
                        "i1162: patched ItemDisplay.marrow$getItemStack returns empty after clear");

                    Object pBd = pBdCls.getConstructor(net.minecraft.world.entity.EntityType.class, Level.class)
                        .newInstance(EntityTypes.BLOCK_DISPLAY, serverMob.level());
                    check(pBd instanceof BlockDisplayAccess, "i1162: patched BlockDisplay implements BlockDisplayAccess");
                    BlockDisplayAccess bdAcc = (BlockDisplayAccess) pBd;
                    checkEq(airState, bdAcc.marrow$getBlockState(), "i1162: patched BlockDisplay defaults air");
                    java.lang.reflect.Method setBsM = pBdCls.getDeclaredMethod(
                        "setBlockState", net.minecraft.world.level.block.state.BlockState.class);
                    setBsM.setAccessible(true);
                    setBsM.invoke(pBd, stoneState);
                    checkEq(stoneState, bdAcc.marrow$getBlockState(),
                        "i1162: patched BlockDisplay.marrow$getBlockState returns stone");
                    setBsM.invoke(pBd, oakLogX);
                    checkEq(oakLogX, bdAcc.marrow$getBlockState(),
                        "i1162: patched BlockDisplay.marrow$getBlockState returns oak_log[axis=x]");
                    setBsM.invoke(pBd, airState);
                    checkEq(airState, bdAcc.marrow$getBlockState(),
                        "i1162: patched BlockDisplay.marrow$getBlockState returns air");
                }

                // #1168: WorldRead.zombie_villager_converting (42, common) and zombie_villager_conversion_ticks (43, server-only).
                {
                    byte[] zvcBuf = new byte[PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES];
                    byte[] zvtBuf = new byte[PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES];
                    byte[] viCheck = new byte[PlayerOpsCodec.VILLAGER_INFO_MAX_RESP_BYTES];
                    byte[] zIn = new byte[8];

                    Field convIdField = net.minecraft.world.entity.monster.zombie.ZombieVillager.class
                        .getDeclaredField("DATA_CONVERTING_ID");
                    convIdField.setAccessible(true);
                    @SuppressWarnings("unchecked")
                    net.minecraft.network.syncher.EntityDataAccessor<Boolean> dataConverting =
                        (net.minecraft.network.syncher.EntityDataAccessor<Boolean>) convIdField.get(null);
                    Field starterField = net.minecraft.world.entity.monster.zombie.ZombieVillager.class
                        .getDeclaredField("conversionStarter");
                    starterField.setAccessible(true);

                    TestZombieVillager tzv = new TestZombieVillager(serverMob.level());
                    tzv.setId(501);
                    setField(tzv, Entity.class, "level", serverLevel);
                    java.util.UUID sentinelStarter = java.util.UUID.fromString("12345678-1234-5678-1234-567812345678");
                    starterField.set(tzv, sentinelStarter);

                    // Initially not converting -> .Some(false), ticks -> .None (even if stale positive ticks exist).
                    check(!tzv.isConverting(), "fresh ZombieVillager not converting");
                    checkEq(2, Mc264EntityInspect.encodeZombieVillagerConverting(tzv, zvcBuf, 2), "zv not converting len");
                    checkEq(1, zvcBuf[0] & 0xFF, "zv not converting present");
                    checkEq(0, zvcBuf[1] & 0xFF, "zv not converting false");
                    checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(tzv, zvtBuf, 5), "zv idle ticks absent len");
                    checkEq(0, zvtBuf[0] & 0xFF, "zv idle ticks absent");
                    tzv.conversionTicks = 3600;
                    checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(tzv, zvtBuf, 5), "zv stale ticks absent len");
                    checkEq(0, zvtBuf[0] & 0xFF, "zv stale ticks absent when !isConverting");

                    // Converting via real synced DATA_CONVERTING_ID: 0 and negative ticks stay absent; positive ticks returned.
                    tzv.getEntityData().set(dataConverting, Boolean.TRUE);
                    check(tzv.isConverting(), "ZombieVillager isConverting true");
                    checkEq(2, Mc264EntityInspect.encodeZombieVillagerConverting(tzv, zvcBuf, 2), "zv converting len");
                    checkEq(1, zvcBuf[0] & 0xFF, "zv converting present");
                    checkEq(1, zvcBuf[1] & 0xFF, "zv converting true");
                    // v0.3.14 VillagerInfo wire flags stay unchanged while converting (only bit 0 allowed).
                    int viLen = Mc264EntityInspect.encodeVillagerInfo(tzv, viCheck, viCheck.length);
                    check(viLen >= 29 && viCheck[0] == 1, "converting zv still has villager_info");
                    checkEq(0, PlayerOpsCodec.le32(viCheck, 21) & ~PlayerOpsCodec.VILLAGER_FLAG_HAS_WORK_SOUND,
                        "villager_info flags add zero new bits while converting");

                    for (int nonPos : new int[] { 0, -1, -100, Integer.MIN_VALUE }) {
                        tzv.conversionTicks = nonPos;
                        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(tzv, zvtBuf, 5),
                            "zv non-positive ticks absent: " + nonPos);
                        checkEq(0, zvtBuf[0] & 0xFF, "zv non-positive ticks tag 0: " + nonPos);
                    }
                    for (int posTicks : new int[] { 1, 3600, 6000, Integer.MAX_VALUE }) {
                        tzv.conversionTicks = posTicks;
                        checkEq(5, Mc264EntityInspect.encodeZombieVillagerConversionTicks(tzv, zvtBuf, 5),
                            "zv positive ticks len: " + posTicks);
                        checkEq(1, zvtBuf[0] & 0xFF, "zv positive ticks present: " + posTicks);
                        checkEq(posTicks, PlayerOpsCodec.le32(zvtBuf, 1), "zv positive ticks value: " + posTicks);
                    }
                    tzv.conversionTicks = 4200;
                    checkEq(sentinelStarter, starterField.get(tzv), "conversionStarter untouched and unexposed");

                    // Unpatched ZombieVillager: converting still works (public isConverting), ticks fails closed to absent.
                    var rawZv = new net.minecraft.world.entity.monster.zombie.ZombieVillager(
                        EntityTypes.ZOMBIE_VILLAGER, serverMob.level());
                    rawZv.setId(502);
                    setField(rawZv, Entity.class, "level", serverLevel);
                    rawZv.getEntityData().set(dataConverting, Boolean.TRUE);
                    rawZv.setVillagerConversionTime(3600);
                    checkEq(2, Mc264EntityInspect.encodeZombieVillagerConverting(rawZv, zvcBuf, 2), "raw zv conv len");
                    checkEq(1, zvcBuf[1] & 0xFF, "raw zv conv true");
                    checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(rawZv, zvtBuf, 5), "raw zv ticks absent len");
                    checkEq(0, zvtBuf[0] & 0xFF, "raw zv ticks absent");

                    // Wrong entity types: Villager, Zombie, WanderingTrader, Cow, ItemEntity -> absent for both.
                    Villager plainVil = new Villager(EntityTypes.VILLAGER, serverMob.level());
                    setField(plainVil, Entity.class, "level", serverLevel);
                    Zombie plainZombie = new Zombie(EntityTypes.ZOMBIE, serverMob.level());
                    setField(plainZombie, Entity.class, "level", serverLevel);
                    var plainWt = new net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader(
                        EntityTypes.WANDERING_TRADER, serverMob.level());
                    setField(plainWt, Entity.class, "level", serverLevel);
                    for (Entity wrong : new Entity[] { plainVil, plainZombie, plainWt, calf, itemEnt }) {
                        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConverting(wrong, zvcBuf, 2),
                            "wrong type zv_conv absent: " + wrong.getClass().getSimpleName());
                        checkEq(0, zvcBuf[0] & 0xFF, "wrong type zv_conv tag 0");
                        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(wrong, zvtBuf, 5),
                            "wrong type zv_ticks absent: " + wrong.getClass().getSimpleName());
                        checkEq(0, zvtBuf[0] & 0xFF, "wrong type zv_ticks tag 0");
                    }

                    // Server-thread live, transient alias, invalid IDs, stopping/stopped, and client-thread routing.
                    serverLevel.entitiesById.put(501, tzv);
                    Mc264PlayerOps srvOps = new Mc264PlayerOps(rt);
                    try {
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        PlayerOpsCodec.putLe64(zIn, 0, Mc264Adapter.liveEntityId(501));
                        checkEq(2, srvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, zIn, 8, zvcBuf, 2),
                            "srv zv_conv live hit");
                        checkEq(1, zvcBuf[1] & 0xFF, "srv zv_conv live true");
                        checkEq(5, srvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, zIn, 8, zvtBuf, 5),
                            "srv zv_ticks live hit");
                        checkEq(4200, PlayerOpsCodec.le32(zvtBuf, 1), "srv zv_ticks live 4200");

                        long zAlias = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 501L;
                        adapter.bindTransientEntity(fakeSrv, zAlias, 501);
                        PlayerOpsCodec.putLe64(zIn, 0, zAlias);
                        checkEq(2, srvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, zIn, 8, zvcBuf, 2),
                            "srv zv_conv transient hit");
                        checkEq(5, srvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, zIn, 8, zvtBuf, 5),
                            "srv zv_ticks transient hit");

                        for (long missId : new long[] { 0L, 501L, 1L << 32, (2L << 32) | 501L, Mc264Adapter.liveEntityId(9998) }) {
                            PlayerOpsCodec.putLe64(zIn, 0, missId);
                            checkEq(1, Mc264EntityInspect.syncZombieVillagerConverting(fakeSrv, adapter, zIn, 8, zvcBuf, 2),
                                "srv zv_conv miss id=" + missId);
                            checkEq(0, zvcBuf[0] & 0xFF, "srv zv_conv miss tag 0");
                            checkEq(1, Mc264EntityInspect.syncZombieVillagerConversionTicks(fakeSrv, adapter, zIn, 8, zvtBuf, 5),
                                "srv zv_ticks miss id=" + missId);
                            checkEq(0, zvtBuf[0] & 0xFF, "srv zv_ticks miss tag 0");
                        }

                        PlayerOpsCodec.putLe64(zIn, 0, Mc264Adapter.liveEntityId(501));
                        setField(adapter, Mc264Adapter.class, "serverStopping", true);
                        checkEq(1, Mc264EntityInspect.syncZombieVillagerConverting(fakeSrv, adapter, zIn, 8, zvcBuf, 2), "stopping zv_conv absent");
                        checkEq(0, zvcBuf[0] & 0xFF, "stopping zv_conv tag 0");
                        checkEq(1, Mc264EntityInspect.syncZombieVillagerConversionTicks(fakeSrv, adapter, zIn, 8, zvtBuf, 5), "stopping zv_ticks absent");
                        checkEq(0, zvtBuf[0] & 0xFF, "stopping zv_ticks tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", true);
                        checkEq(1, Mc264EntityInspect.syncZombieVillagerConverting(fakeSrv, adapter, zIn, 8, zvcBuf, 2), "stopped zv_conv absent");
                        checkEq(1, Mc264EntityInspect.syncZombieVillagerConversionTicks(fakeSrv, adapter, zIn, 8, zvtBuf, 5), "stopped zv_ticks absent");
                        checkEq(0, zvtBuf[0] & 0xFF, "stopped zv_ticks tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);

                        // Client-thread lookup via Mc264BiomeClimate.ClientLookup.
                        Field clF = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
                        clF.setAccessible(true);
                        Object savedCl = clF.get(null);
                        boolean[] onCli = { true };
                        int[] cliHits = { 0 };
                        TestZombieVillager cliZv = new TestZombieVillager(serverMob.level());
                        cliZv.setId(601);
                        cliZv.conversionTicks = 2500;
                        cliZv.getEntityData().set(dataConverting, Boolean.TRUE);
                        Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                            @Override public boolean isClientThread() { return onCli[0]; }
                            @Override public Level clientLevelForDim(int dim) { return null; }
                            @Override public Entity clientEntityById(int mcId) {
                                cliHits[0]++;
                                return mcId == 601 ? cliZv : null;
                            }
                            @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                            @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                        });
                        Path zCliTmp = Files.createDirectories(tmp.resolve("client-zv-1168"));
                        HostCoreRuntime zCliRt = new HostCoreRuntime(mod, zCliTmp, HostAbi.MC_26_4_1, true, false, false);
                        try {
                            setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-srv-1168"));
                            PlayerOpsCodec.putLe64(zIn, 0, Mc264Adapter.liveEntityId(601));
                            checkEq(1, Mc264EntityInspect.syncZombieVillagerConverting(fakeSrv, adapter, zIn, 8, zvcBuf, 2),
                                "ded off-thread zv_conv absent");
                            checkEq(0, zvcBuf[0] & 0xFF, "ded off-thread zv_conv tag 0");
                            checkEq(0, cliHits[0], "ded never calls clientLookup for zv_conv");
                            checkEq(1, Mc264EntityInspect.syncZombieVillagerConversionTicks(fakeSrv, adapter, zIn, 8, zvtBuf, 5),
                                "off-thread zv_ticks absent");
                            checkEq(0, zvtBuf[0] & 0xFF, "off-thread zv_ticks tag 0");

                            Mc264Adapter zCliAd = alloc(Mc264Adapter.class);
                            setField(zCliAd, Mc264Adapter.class, "runtime", zCliRt);
                            Mc264PlayerOps zCliOps = new Mc264PlayerOps(zCliRt);
                            checkEq(2, zCliOps.handleSyncCall(null, zCliAd, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, zIn, 8, zvcBuf, 2),
                                "client-thread zv_conv true hit");
                            checkEq(1, zvcBuf[1] & 0xFF, "client-thread zv_conv true");
                            checkEq(-1, zCliOps.handleSyncCall(null, zCliAd, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, zIn, 8, zvtBuf, 5),
                                "client-thread zv_ticks refused");
                            checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(cliZv, zvtBuf, 5),
                                "non-ServerLevel zv_ticks absent");
                            checkEq(0, zvtBuf[0] & 0xFF, "non-ServerLevel zv_ticks tag 0");

                            cliZv.getEntityData().set(dataConverting, Boolean.FALSE);
                            checkEq(2, zCliOps.handleSyncCall(fakeSrv, zCliAd, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, zIn, 8, zvcBuf, 2),
                                "client-thread zv_conv false hit");
                            checkEq(0, zvcBuf[1] & 0xFF, "client-thread zv_conv false");

                            PlayerOpsCodec.putLe64(zIn, 0, (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 601L);
                            checkEq(1, Mc264EntityInspect.syncZombieVillagerConverting(null, zCliAd, zIn, 8, zvcBuf, 2),
                                "client transient gen zv_conv absent");
                            onCli[0] = false;
                            PlayerOpsCodec.putLe64(zIn, 0, Mc264Adapter.liveEntityId(601));
                            checkEq(1, Mc264EntityInspect.syncZombieVillagerConverting(null, zCliAd, zIn, 8, zvcBuf, 2),
                                "off-client-thread zv_conv absent");
                            checkEq(0, zvcBuf[0] & 0xFF, "off-client-thread zv_conv tag 0");
                        } finally {
                            zCliRt.shutdown();
                            clF.set(null, savedCl);
                            setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        }

                        // Removed ZombieVillager returns absent for both ops.
                        setField(tzv, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        check(tzv.isRemoved(), "zv marked removed");
                        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConverting(tzv, zvcBuf, 2), "removed zv_conv absent");
                        checkEq(0, zvcBuf[0] & 0xFF, "removed zv_conv tag 0");
                        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(tzv, zvtBuf, 5), "removed zv_ticks absent");
                        checkEq(0, zvtBuf[0] & 0xFF, "removed zv_ticks tag 0");
                    } finally {
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        serverLevel.entitiesById.remove(501);
                    }

                    // Real 26.4.1 ZombieVillager.class patched by Mc264Hooks executes marrow$getVillagerConversionTime() directly.
                    ClassLoader baseCl = net.minecraft.world.entity.monster.zombie.ZombieVillager.class.getClassLoader();
                    byte[] rawZvBytes;
                    try (java.io.InputStream in = baseCl.getResourceAsStream(Mc264Hooks.CLS_ZOMBIE_VILLAGER + ".class")) {
                        check(in != null, "ZombieVillager.class present");
                        rawZvBytes = in.readAllBytes();
                    }
                    byte[] patchedZvBytes = Mc264Hooks.patchClass(
                        Mc264Hooks.CLS_ZOMBIE_VILLAGER, rawZvBytes, true, ClassFileHooker.resolverFor(baseCl));
                    check(patchedZvBytes != null, "Mc264Hooks patches real ZombieVillager.class");
                    SingleClassLoader zvLoader = new SingleClassLoader(baseCl);
                    Class<?> pZvCls = zvLoader.define(
                        "net.minecraft.world.entity.monster.zombie.ZombieVillager", patchedZvBytes);
                    Object pZv = alloc(pZvCls);
                    check(pZv instanceof com.marrow.bridge.MarrowZombieVillagerAccess,
                        "patched ZombieVillager implements MarrowZombieVillagerAccess");
                    com.marrow.bridge.MarrowZombieVillagerAccess zvAcc =
                        (com.marrow.bridge.MarrowZombieVillagerAccess) pZv;
                    checkEq(0, zvAcc.marrow$getVillagerConversionTime(), "patched ZombieVillager default 0");
                    setField(pZv, pZvCls, "villagerConversionTime", 5432);
                    checkEq(5432, zvAcc.marrow$getVillagerConversionTime(), "patched ZombieVillager 5432");
                    setField(pZv, pZvCls, "villagerConversionTime", -1);
                    checkEq(-1, zvAcc.marrow$getVillagerConversionTime(), "patched ZombieVillager -1");
                }

                // #1172: WorldRead.entity_pose_info (44, common: synced Pose.id() + visible posture flags).
                {
                    byte[] epBuf = new byte[PlayerOpsCodec.ENTITY_POSE_INFO_RESP_BYTES];
                    byte[] epIn = new byte[8];
                    byte[] epEd = new byte[1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES];

                    // Verify all 18 Minecraft 26.4.1 Pose.id() values match ENTITY_POSE_* (0..17).
                    Pose[] expectedPoses = new Pose[] {
                        Pose.STANDING, Pose.FALL_FLYING, Pose.SLEEPING, Pose.SWIMMING,
                        Pose.SPIN_ATTACK, Pose.CROUCHING, Pose.LONG_JUMPING, Pose.DYING,
                        Pose.CROAKING, Pose.USING_TONGUE, Pose.SITTING, Pose.ROARING,
                        Pose.SNIFFING, Pose.EMERGING, Pose.DIGGING, Pose.SLIDING,
                        Pose.SHOOTING, Pose.INHALING,
                    };
                    checkEq(expectedPoses.length, Pose.values().length, "i1172: 26.4.1 Pose count == 18");
                    for (int i = 0; i < expectedPoses.length; i++) {
                        checkEq(i, expectedPoses[i].id(), "i1172: Pose.id() for " + expectedPoses[i].name());
                    }

                    // Parrot (TamableAnimal): inSittingPose != orderedToSit in both directions; ED_FLAG_SITTING unchanged.
                    Parrot posePet = new Parrot(EntityTypes.PARROT, serverMob.level());
                    posePet.setId(511);
                    posePet.setTame(true, false);
                    setField(posePet, Entity.class, "level", serverLevel);

                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePet, epBuf, 6), "i1172: parrot default len");
                    checkEq(1, epBuf[0] & 0xFF, "i1172: parrot default present");
                    checkEq(Pose.STANDING.id(), epBuf[1] & 0xFF, "i1172: parrot default pose STANDING");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: parrot default flags 0");

                    // Direction 1: inSittingPose=true, orderedToSit=false.
                    posePet.setInSittingPose(true);
                    posePet.setOrderedToSit(false);
                    check(posePet.isInSittingPose() && !posePet.isOrderedToSit(), "i1172: parrot pose-only");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePet, epBuf, 6), "i1172: parrot pose-only len");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2),
                        "i1172: parrot pose-only sets ENTITY_POSTURE_SITTING");
                    checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                        Mc264EntityInspect.encodeEntityDetails(posePet, epEd, epEd.length), "i1172: parrot pose-only ed len");
                    checkEq(0, PlayerOpsCodec.le32(epEd, 1) & ServerEventCodec.ED_FLAG_SITTING,
                        "i1172: parrot pose-only keeps ED_FLAG_SITTING clear");
                    check(posePet.isInSittingPose() && !posePet.isOrderedToSit(), "i1172: parrot pose-only unmutated");

                    // Direction 2: inSittingPose=false, orderedToSit=true.
                    posePet.setInSittingPose(false);
                    posePet.setOrderedToSit(true);
                    check(!posePet.isInSittingPose() && posePet.isOrderedToSit(), "i1172: parrot order-only");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePet, epBuf, 6), "i1172: parrot order-only len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2),
                        "i1172: parrot order-only leaves ENTITY_POSTURE_SITTING clear");
                    checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                        Mc264EntityInspect.encodeEntityDetails(posePet, epEd, epEd.length), "i1172: parrot order-only ed len");
                    checkEq(ServerEventCodec.ED_FLAG_SITTING,
                        PlayerOpsCodec.le32(epEd, 1) & ServerEventCodec.ED_FLAG_SITTING,
                        "i1172: parrot order-only keeps ED_FLAG_SITTING set");
                    check(!posePet.isInSittingPose() && posePet.isOrderedToSit(), "i1172: parrot order-only unmutated");

                    // Both true.
                    posePet.setInSittingPose(true);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePet, epBuf, 6), "i1172: parrot both len");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2),
                        "i1172: parrot both sets ENTITY_POSTURE_SITTING");
                    posePet.setOrderedToSit(false);

                    // Cycle every Pose value on a live entity.
                    for (Pose pVal : expectedPoses) {
                        posePet.setPose(pVal);
                        checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePet, epBuf, 6),
                            "i1172: pose cycle len " + pVal.name());
                        checkEq(pVal.id(), epBuf[1] & 0xFF, "i1172: pose cycle id " + pVal.name());
                        checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2),
                            "i1172: pose cycle keeps sitting flag " + pVal.name());
                    }
                    posePet.setPose(Pose.STANDING);

                    // Panda: isSitting() sets SITTING; isRolling() does NOT set ROLLING (Armadillo-only).
                    Panda posePanda = new Panda(EntityTypes.PANDA, serverMob.level());
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePanda, epBuf, 6), "i1172: panda default len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: panda default flags 0");
                    posePanda.sit(true);
                    check(posePanda.isSitting(), "i1172: panda isSitting");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePanda, epBuf, 6), "i1172: panda sit len");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2), "i1172: panda sit flag");
                    posePanda.sit(false);
                    posePanda.roll(true);
                    check(posePanda.isRolling() && !posePanda.isSitting(), "i1172: panda rolling only");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(posePanda, epBuf, 6), "i1172: panda roll len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: panda roll does not set ENTITY_POSTURE_ROLLING");

                    // Camel: isCamelSitting() reads synced LAST_POSE_CHANGE_TICK < 0.
                    Camel poseCamel = new Camel(EntityTypes.CAMEL, serverMob.level());
                    check(!poseCamel.isCamelSitting(), "i1172: camel default standing");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseCamel, epBuf, 6), "i1172: camel default len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: camel default flags 0");
                    poseCamel.resetLastPoseChangeTick(-10L);
                    check(poseCamel.isCamelSitting(), "i1172: camel sitting");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseCamel, epBuf, 6), "i1172: camel sit len");
                    checkEq(Pose.STANDING.id(), epBuf[1] & 0xFF, "i1172: camel pose still STANDING");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2), "i1172: camel sit flag");
                    poseCamel.setPose(Pose.SITTING);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseCamel, epBuf, 6), "i1172: camel pose+sit len");
                    checkEq(Pose.SITTING.id(), epBuf[1] & 0xFF, "i1172: camel pose SITTING");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2), "i1172: camel pose+sit flag");
                    poseCamel.resetLastPoseChangeTick(0L);
                    poseCamel.setPose(Pose.STANDING);
                    check(!poseCamel.isCamelSitting(), "i1172: camel tick 0 not sitting");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseCamel, epBuf, 6), "i1172: camel stand len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: camel stand flags 0");

                    // Fox: isSitting() and overridden isSleeping() (DATA_FLAGS_ID bit 5, not SLEEPING_POS_ID).
                    Fox poseFox = new Fox(EntityTypes.FOX, serverMob.level());
                    java.lang.reflect.Method foxSetSleeping = Fox.class.getDeclaredMethod("setSleeping", boolean.class);
                    foxSetSleeping.setAccessible(true);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseFox, epBuf, 6), "i1172: fox default len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: fox default flags 0");
                    poseFox.setSitting(true);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseFox, epBuf, 6), "i1172: fox sit len");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2), "i1172: fox sit flag");
                    poseFox.setSitting(false);
                    foxSetSleeping.invoke(poseFox, Boolean.TRUE);
                    check(poseFox.isSleeping() && poseFox.getPose() == Pose.STANDING, "i1172: fox sleeping in STANDING pose");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseFox, epBuf, 6), "i1172: fox sleep len");
                    checkEq(Pose.STANDING.id(), epBuf[1] & 0xFF, "i1172: fox sleep pose STANDING");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SLEEPING, PlayerOpsCodec.le32(epBuf, 2), "i1172: fox sleep flag");
                    poseFox.setSitting(true);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseFox, epBuf, 6), "i1172: fox sit+sleep len");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING | PlayerOpsCodec.ENTITY_POSTURE_SLEEPING,
                        PlayerOpsCodec.le32(epBuf, 2), "i1172: fox reports both sitting and sleeping");
                    poseFox.setSitting(false);
                    foxSetSleeping.invoke(poseFox, Boolean.FALSE);
                    poseFox.setSleepingPos(new BlockPos(1, 64, 1));
                    check(!poseFox.isSleeping(), "i1172: fox ignores SLEEPING_POS_ID via override");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseFox, epBuf, 6), "i1172: fox sleepPos-only len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: fox sleepPos-only flags 0");

                    // Non-Fox LivingEntity (Villager): LivingEntity.isSleeping() via synced SLEEPING_POS_ID.
                    Villager poseVil = new Villager(EntityTypes.VILLAGER, serverMob.level());
                    poseVil.setSleepingPos(new BlockPos(2, 64, 2));
                    poseVil.setPose(Pose.SLEEPING);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseVil, epBuf, 6), "i1172: villager sleep len");
                    checkEq(Pose.SLEEPING.id(), epBuf[1] & 0xFF, "i1172: villager sleep pose");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_SLEEPING, PlayerOpsCodec.le32(epBuf, 2), "i1172: villager sleep flag");
                    poseVil.clearSleepingPos();
                    poseVil.setPose(Pose.STANDING);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseVil, epBuf, 6), "i1172: villager awake len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: villager awake flags 0");

                    // Axolotl: isPlayingDead().
                    Axolotl poseAxo = new Axolotl(EntityTypes.AXOLOTL, serverMob.level());
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseAxo, epBuf, 6), "i1172: axolotl default len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: axolotl default flags 0");
                    poseAxo.setPlayingDead(true);
                    check(poseAxo.isPlayingDead(), "i1172: axolotl playing dead");
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseAxo, epBuf, 6), "i1172: axolotl dead len");
                    checkEq(PlayerOpsCodec.ENTITY_POSTURE_PLAYING_DEAD, PlayerOpsCodec.le32(epBuf, 2), "i1172: axolotl dead flag");
                    poseAxo.setPlayingDead(false);
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseAxo, epBuf, 6), "i1172: axolotl alive len");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: axolotl alive flags 0");

                    // Armadillo: only ArmadilloState.ROLLING sets ENTITY_POSTURE_ROLLING (not IDLE/SCARED/UNROLLING).
                    Armadillo poseArm = new Armadillo(EntityTypes.ARMADILLO, serverMob.level());
                    for (Armadillo.ArmadilloState st : Armadillo.ArmadilloState.values()) {
                        poseArm.switchToState(st);
                        checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(poseArm, epBuf, 6),
                            "i1172: armadillo len " + st.name());
                        int want = (st == Armadillo.ArmadilloState.ROLLING) ? PlayerOpsCodec.ENTITY_POSTURE_ROLLING : 0;
                        checkEq(want, PlayerOpsCodec.le32(epBuf, 2), "i1172: armadillo flags " + st.name());
                    }

                    // Non-living entity (ItemEntity) returns its synced pose with 0 posture flags.
                    checkEq(6, Mc264EntityInspect.encodeEntityPoseInfo(itemEnt, epBuf, 6), "i1172: itemEnt len");
                    checkEq(itemEnt.getPose().id(), epBuf[1] & 0xFF, "i1172: itemEnt pose");
                    checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: itemEnt flags 0");

                    // Server-thread live, transient alias, invalid IDs, stopping/stopped, dedicated-server safety, and client-thread routing.
                    serverLevel.entitiesById.put(511, posePet);
                    Mc264PlayerOps epSrvOps = new Mc264PlayerOps(rt);
                    try {
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        PlayerOpsCodec.putLe64(epIn, 0, Mc264Adapter.liveEntityId(511));
                        checkEq(6, epSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, epIn, 8, epBuf, 6),
                            "i1172: srv live hit");
                        checkEq(1, epBuf[0] & 0xFF, "i1172: srv live present");
                        checkEq(Pose.STANDING.id(), epBuf[1] & 0xFF, "i1172: srv live pose");
                        checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2), "i1172: srv live sitting");

                        long epAlias = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 511L;
                        adapter.bindTransientEntity(fakeSrv, epAlias, 511);
                        PlayerOpsCodec.putLe64(epIn, 0, epAlias);
                        checkEq(6, epSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, epIn, 8, epBuf, 6),
                            "i1172: srv transient hit");
                        checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2), "i1172: srv transient sitting");

                        for (long missId : new long[] { 0L, 511L, 1L << 32, (2L << 32) | 511L, Mc264Adapter.liveEntityId(9997) }) {
                            PlayerOpsCodec.putLe64(epIn, 0, missId);
                            checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(fakeSrv, adapter, epIn, 8, epBuf, 6),
                                "i1172: srv miss id=" + missId);
                            checkEq(0, epBuf[0] & 0xFF, "i1172: srv miss tag 0");
                        }

                        PlayerOpsCodec.putLe64(epIn, 0, Mc264Adapter.liveEntityId(511));
                        setField(adapter, Mc264Adapter.class, "serverStopping", true);
                        checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(fakeSrv, adapter, epIn, 8, epBuf, 6), "i1172: stopping absent");
                        checkEq(0, epBuf[0] & 0xFF, "i1172: stopping tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", true);
                        checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(fakeSrv, adapter, epIn, 8, epBuf, 6), "i1172: stopped absent");
                        checkEq(0, epBuf[0] & 0xFF, "i1172: stopped tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);

                        // Client-thread lookup via Mc264BiomeClimate.ClientLookup.
                        Field clF = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
                        clF.setAccessible(true);
                        Object savedCl = clF.get(null);
                        boolean[] onCli = { true };
                        int[] cliHits = { 0 };
                        Parrot cliPet = new Parrot(EntityTypes.PARROT, serverMob.level());
                        cliPet.setId(611);
                        cliPet.setTame(true, false);
                        cliPet.setInSittingPose(true);
                        cliPet.setOrderedToSit(false);
                        cliPet.setPose(Pose.CROUCHING);
                        Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                            @Override public boolean isClientThread() { return onCli[0]; }
                            @Override public Level clientLevelForDim(int dim) { return null; }
                            @Override public Entity clientEntityById(int mcId) {
                                cliHits[0]++;
                                return mcId == 611 ? cliPet : null;
                            }
                            @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                            @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                        });
                        Path epCliTmp = Files.createDirectories(tmp.resolve("client-pose-1172"));
                        HostCoreRuntime epCliRt = new HostCoreRuntime(mod, epCliTmp, HostAbi.MC_26_4_1, true, false, false);
                        try {
                            setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-srv-1172"));
                            PlayerOpsCodec.putLe64(epIn, 0, Mc264Adapter.liveEntityId(611));
                            checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(fakeSrv, adapter, epIn, 8, epBuf, 6),
                                "i1172: ded off-thread absent");
                            checkEq(0, epBuf[0] & 0xFF, "i1172: ded off-thread tag 0");
                            checkEq(0, cliHits[0], "i1172: ded never calls clientLookup");

                            Mc264Adapter epCliAd = alloc(Mc264Adapter.class);
                            setField(epCliAd, Mc264Adapter.class, "runtime", epCliRt);
                            Mc264PlayerOps epCliOps = new Mc264PlayerOps(epCliRt);
                            checkEq(6, epCliOps.handleSyncCall(null, epCliAd, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, epIn, 8, epBuf, 6),
                                "i1172: client-thread hit (null srv)");
                            checkEq(Pose.CROUCHING.id(), epBuf[1] & 0xFF, "i1172: client-thread pose CROUCHING");
                            checkEq(PlayerOpsCodec.ENTITY_POSTURE_SITTING, PlayerOpsCodec.le32(epBuf, 2),
                                "i1172: client-thread sitting");

                            cliPet.setInSittingPose(false);
                            cliPet.setOrderedToSit(true);
                            checkEq(6, epCliOps.handleSyncCall(fakeSrv, epCliAd, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, epIn, 8, epBuf, 6),
                                "i1172: client-thread hit (integrated other-thread srv)");
                            checkEq(0, PlayerOpsCodec.le32(epBuf, 2), "i1172: client-thread order-only flags 0");

                            PlayerOpsCodec.putLe64(epIn, 0, Mc264Adapter.liveEntityId(612));
                            checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(null, epCliAd, epIn, 8, epBuf, 6),
                                "i1172: client unknown absent");
                            checkEq(0, epBuf[0] & 0xFF, "i1172: client unknown tag 0");

                            PlayerOpsCodec.putLe64(epIn, 0, (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 611L);
                            checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(null, epCliAd, epIn, 8, epBuf, 6),
                                "i1172: client transient gen absent");

                            setField(cliPet, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                            PlayerOpsCodec.putLe64(epIn, 0, Mc264Adapter.liveEntityId(611));
                            checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(null, epCliAd, epIn, 8, epBuf, 6),
                                "i1172: client removed absent");
                            checkEq(0, epBuf[0] & 0xFF, "i1172: client removed tag 0");

                            setField(cliPet, Entity.class, "removalReason", null);
                            onCli[0] = false;
                            checkEq(1, Mc264EntityInspect.syncEntityPoseInfo(null, epCliAd, epIn, 8, epBuf, 6),
                                "i1172: off-client-thread absent");
                            checkEq(0, epBuf[0] & 0xFF, "i1172: off-client-thread tag 0");
                        } finally {
                            epCliRt.shutdown();
                            clF.set(null, savedCl);
                            setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        }

                        // Removed server entity returns absent.
                        setField(posePet, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        check(posePet.isRemoved(), "i1172: parrot marked removed");
                        checkEq(1, Mc264EntityInspect.encodeEntityPoseInfo(posePet, epBuf, 6), "i1172: removed parrot absent");
                        checkEq(0, epBuf[0] & 0xFF, "i1172: removed parrot tag 0");
                    } finally {
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        serverLevel.entitiesById.remove(511);
                    }
                }

                // #1171: WorldRead.copper_golem_weather_state (45, common) and copper_golem_is_waxed (46, server-only).
                {
                    byte[] cgwBuf = new byte[PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_RESP_BYTES];
                    byte[] cgxBuf = new byte[PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_RESP_BYTES];
                    byte[] cgIn = new byte[8];

                    var cgCls = net.minecraft.world.entity.animal.golem.CopperGolem.class;
                    Field nextTickField = cgCls.getDeclaredField("nextWeatheringTick");
                    nextTickField.setAccessible(true);
                    Field ignoreField = cgCls.getDeclaredField("IGNORE_WEATHERING_TICK");
                    ignoreField.setAccessible(true);
                    long ignoreTick = ignoreField.getLong(null);
                    checkEq(-2L, ignoreTick, "CopperGolem.IGNORE_WEATHERING_TICK == -2L");

                    var cg = new net.minecraft.world.entity.animal.golem.CopperGolem(
                        EntityTypes.COPPER_GOLEM, serverMob.level());
                    cg.setId(521);
                    setField(cg, Entity.class, "level", serverLevel);

                    // Fresh CopperGolem: UNAFFECTED (0) and unwaxed (false).
                    checkEq(2, Mc264EntityInspect.encodeCopperGolemWeatherState(cg, cgwBuf, 2), "cg fresh ws len");
                    checkEq(1, cgwBuf[0] & 0xFF, "cg fresh ws present");
                    checkEq(PlayerOpsCodec.COPPER_WEATHER_UNAFFECTED, cgwBuf[1] & 0xFF, "cg fresh UNAFFECTED");
                    checkEq(2, Mc264EntityInspect.encodeCopperGolemIsWaxed(cg, cgxBuf, 2), "cg fresh wax len");
                    checkEq(1, cgxBuf[0] & 0xFF, "cg fresh wax present");
                    checkEq(0, cgxBuf[1] & 0xFF, "cg fresh unwaxed");

                    // All four synced WeatherState values map to 0..3.
                    var wsVals = net.minecraft.world.level.block.WeatheringCopper.WeatherState.values();
                    checkEq(4, wsVals.length, "WeatherState has 4 stages");
                    for (int i = 0; i < wsVals.length; i++) {
                        cg.setWeatherState(wsVals[i]);
                        checkEq(2, Mc264EntityInspect.encodeCopperGolemWeatherState(cg, cgwBuf, 2), "cg ws len " + wsVals[i]);
                        checkEq(1, cgwBuf[0] & 0xFF, "cg ws present " + wsVals[i]);
                        checkEq(i, cgwBuf[1] & 0xFF, "cg ws code " + wsVals[i]);
                    }

                    // Non-IGNORE_WEATHERING_TICK schedules stay unwaxed and untouched; -2L is waxed.
                    for (long sched : new long[] { -1L, 0L, 1L, 504_000L, Long.MAX_VALUE, -3L, Long.MIN_VALUE }) {
                        nextTickField.setLong(cg, sched);
                        checkEq(2, Mc264EntityInspect.encodeCopperGolemIsWaxed(cg, cgxBuf, 2), "cg unwaxed len " + sched);
                        checkEq(1, cgxBuf[0] & 0xFF, "cg unwaxed present " + sched);
                        checkEq(0, cgxBuf[1] & 0xFF, "cg unwaxed false " + sched);
                        checkEq(sched, nextTickField.getLong(cg), "cg nextWeatheringTick untouched " + sched);
                    }
                    cg.setWaxed(true);
                    checkEq(ignoreTick, nextTickField.getLong(cg), "cg setWaxed(true) sets IGNORE_WEATHERING_TICK");
                    checkEq(2, Mc264EntityInspect.encodeCopperGolemIsWaxed(cg, cgxBuf, 2), "cg waxed len");
                    checkEq(1, cgxBuf[0] & 0xFF, "cg waxed present");
                    checkEq(1, cgxBuf[1] & 0xFF, "cg waxed true");

                    // Wrong entity types: IronGolem, SnowGolem, Villager, Cow, ItemEntity -> absent for both.
                    var ironGolem = new net.minecraft.world.entity.animal.golem.IronGolem(
                        EntityTypes.IRON_GOLEM, serverMob.level());
                    setField(ironGolem, Entity.class, "level", serverLevel);
                    var snowGolem = new net.minecraft.world.entity.animal.golem.SnowGolem(
                        EntityTypes.SNOW_GOLEM, serverMob.level());
                    setField(snowGolem, Entity.class, "level", serverLevel);
                    Villager cgWrongVil = new Villager(EntityTypes.VILLAGER, serverMob.level());
                    setField(cgWrongVil, Entity.class, "level", serverLevel);
                    for (Entity wrong : new Entity[] { ironGolem, snowGolem, cgWrongVil, calf, itemEnt }) {
                        checkEq(1, Mc264EntityInspect.encodeCopperGolemWeatherState(wrong, cgwBuf, 2),
                            "wrong type cg_ws absent: " + wrong.getClass().getSimpleName());
                        checkEq(0, cgwBuf[0] & 0xFF, "wrong type cg_ws tag 0");
                        checkEq(1, Mc264EntityInspect.encodeCopperGolemIsWaxed(wrong, cgxBuf, 2),
                            "wrong type cg_wax absent: " + wrong.getClass().getSimpleName());
                        checkEq(0, cgxBuf[0] & 0xFF, "wrong type cg_wax tag 0");
                    }

                    // Server-thread live, transient alias, invalid IDs, stopping/stopped, and client-thread routing.
                    cg.setWeatherState(net.minecraft.world.level.block.WeatheringCopper.WeatherState.WEATHERED);
                    serverLevel.entitiesById.put(521, cg);
                    Mc264PlayerOps cgSrvOps = new Mc264PlayerOps(rt);
                    try {
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        PlayerOpsCodec.putLe64(cgIn, 0, Mc264Adapter.liveEntityId(521));
                        checkEq(2, cgSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, cgIn, 8, cgwBuf, 2),
                            "srv cg_ws live hit");
                        checkEq(PlayerOpsCodec.COPPER_WEATHER_WEATHERED, cgwBuf[1] & 0xFF, "srv cg_ws WEATHERED");
                        checkEq(2, cgSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, cgIn, 8, cgxBuf, 2),
                            "srv cg_wax live hit");
                        checkEq(1, cgxBuf[1] & 0xFF, "srv cg_wax true");

                        long cgAlias = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 521L;
                        adapter.bindTransientEntity(fakeSrv, cgAlias, 521);
                        PlayerOpsCodec.putLe64(cgIn, 0, cgAlias);
                        checkEq(2, cgSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, cgIn, 8, cgwBuf, 2),
                            "srv cg_ws transient hit");
                        checkEq(2, cgSrvOps.handleSyncCall(fakeSrv, adapter, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, cgIn, 8, cgxBuf, 2),
                            "srv cg_wax transient hit");

                        for (long missId : new long[] { 0L, 521L, 1L << 32, (2L << 32) | 521L, Mc264Adapter.liveEntityId(9996) }) {
                            PlayerOpsCodec.putLe64(cgIn, 0, missId);
                            checkEq(1, Mc264EntityInspect.syncCopperGolemWeatherState(fakeSrv, adapter, cgIn, 8, cgwBuf, 2),
                                "srv cg_ws miss id=" + missId);
                            checkEq(0, cgwBuf[0] & 0xFF, "srv cg_ws miss tag 0");
                            checkEq(1, Mc264EntityInspect.syncCopperGolemIsWaxed(fakeSrv, adapter, cgIn, 8, cgxBuf, 2),
                                "srv cg_wax miss id=" + missId);
                            checkEq(0, cgxBuf[0] & 0xFF, "srv cg_wax miss tag 0");
                        }

                        PlayerOpsCodec.putLe64(cgIn, 0, Mc264Adapter.liveEntityId(521));
                        setField(adapter, Mc264Adapter.class, "serverStopping", true);
                        checkEq(1, Mc264EntityInspect.syncCopperGolemWeatherState(fakeSrv, adapter, cgIn, 8, cgwBuf, 2), "stopping cg_ws absent");
                        checkEq(0, cgwBuf[0] & 0xFF, "stopping cg_ws tag 0");
                        checkEq(1, Mc264EntityInspect.syncCopperGolemIsWaxed(fakeSrv, adapter, cgIn, 8, cgxBuf, 2), "stopping cg_wax absent");
                        checkEq(0, cgxBuf[0] & 0xFF, "stopping cg_wax tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", true);
                        checkEq(1, Mc264EntityInspect.syncCopperGolemWeatherState(fakeSrv, adapter, cgIn, 8, cgwBuf, 2), "stopped cg_ws absent");
                        checkEq(1, Mc264EntityInspect.syncCopperGolemIsWaxed(fakeSrv, adapter, cgIn, 8, cgxBuf, 2), "stopped cg_wax absent");
                        checkEq(0, cgxBuf[0] & 0xFF, "stopped cg_wax tag 0");
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);

                        // Client-thread lookup via Mc264BiomeClimate.ClientLookup.
                        Field clF = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
                        clF.setAccessible(true);
                        Object savedCl = clF.get(null);
                        boolean[] onCli = { true };
                        int[] cliHits = { 0 };
                        var cliCg = new net.minecraft.world.entity.animal.golem.CopperGolem(
                            EntityTypes.COPPER_GOLEM, serverMob.level());
                        cliCg.setId(621);
                        cliCg.setWeatherState(net.minecraft.world.level.block.WeatheringCopper.WeatherState.EXPOSED);
                        cliCg.setWaxed(true);
                        Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                            @Override public boolean isClientThread() { return onCli[0]; }
                            @Override public Level clientLevelForDim(int dim) { return null; }
                            @Override public Entity clientEntityById(int mcId) {
                                cliHits[0]++;
                                return mcId == 621 ? cliCg : null;
                            }
                            @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                            @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                        });
                        Path cgCliTmp = Files.createDirectories(tmp.resolve("client-cg-1171"));
                        HostCoreRuntime cgCliRt = new HostCoreRuntime(mod, cgCliTmp, HostAbi.MC_26_4_1, true, false, false);
                        try {
                            setField(fakeSrv, MinecraftServer.class, "serverThread", new Thread("other-srv-1171"));
                            PlayerOpsCodec.putLe64(cgIn, 0, Mc264Adapter.liveEntityId(621));
                            checkEq(1, Mc264EntityInspect.syncCopperGolemWeatherState(fakeSrv, adapter, cgIn, 8, cgwBuf, 2),
                                "ded off-thread cg_ws absent");
                            checkEq(0, cgwBuf[0] & 0xFF, "ded off-thread cg_ws tag 0");
                            checkEq(0, cliHits[0], "ded never calls clientLookup for cg_ws");
                            checkEq(1, Mc264EntityInspect.syncCopperGolemIsWaxed(fakeSrv, adapter, cgIn, 8, cgxBuf, 2),
                                "off-thread cg_wax absent");
                            checkEq(0, cgxBuf[0] & 0xFF, "off-thread cg_wax tag 0");

                            Mc264Adapter cgCliAd = alloc(Mc264Adapter.class);
                            setField(cgCliAd, Mc264Adapter.class, "runtime", cgCliRt);
                            Mc264PlayerOps cgCliOps = new Mc264PlayerOps(cgCliRt);
                            checkEq(2, cgCliOps.handleSyncCall(null, cgCliAd, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, cgIn, 8, cgwBuf, 2),
                                "client-thread cg_ws hit");
                            checkEq(PlayerOpsCodec.COPPER_WEATHER_EXPOSED, cgwBuf[1] & 0xFF, "client-thread cg_ws EXPOSED");
                            checkEq(-1, cgCliOps.handleSyncCall(null, cgCliAd, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, cgIn, 8, cgxBuf, 2),
                                "client-thread cg_wax refused");
                            checkEq(1, Mc264EntityInspect.encodeCopperGolemIsWaxed(cliCg, cgxBuf, 2),
                                "non-ServerLevel cg_wax absent");
                            checkEq(0, cgxBuf[0] & 0xFF, "non-ServerLevel cg_wax tag 0");

                            cliCg.setWeatherState(net.minecraft.world.level.block.WeatheringCopper.WeatherState.OXIDIZED);
                            checkEq(2, cgCliOps.handleSyncCall(fakeSrv, cgCliAd, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, cgIn, 8, cgwBuf, 2),
                                "client-thread cg_ws OXIDIZED hit");
                            checkEq(PlayerOpsCodec.COPPER_WEATHER_OXIDIZED, cgwBuf[1] & 0xFF, "client-thread cg_ws OXIDIZED");

                            PlayerOpsCodec.putLe64(cgIn, 0, (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 621L);
                            checkEq(1, Mc264EntityInspect.syncCopperGolemWeatherState(null, cgCliAd, cgIn, 8, cgwBuf, 2),
                                "client transient gen cg_ws absent");
                            onCli[0] = false;
                            PlayerOpsCodec.putLe64(cgIn, 0, Mc264Adapter.liveEntityId(621));
                            checkEq(1, Mc264EntityInspect.syncCopperGolemWeatherState(null, cgCliAd, cgIn, 8, cgwBuf, 2),
                                "off-client-thread cg_ws absent");
                            checkEq(0, cgwBuf[0] & 0xFF, "off-client-thread cg_ws tag 0");
                        } finally {
                            cgCliRt.shutdown();
                            clF.set(null, savedCl);
                            setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        }

                        // Removed CopperGolem returns absent for both ops.
                        setField(cg, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
                        check(cg.isRemoved(), "cg marked removed");
                        checkEq(1, Mc264EntityInspect.encodeCopperGolemWeatherState(cg, cgwBuf, 2), "removed cg_ws absent");
                        checkEq(0, cgwBuf[0] & 0xFF, "removed cg_ws tag 0");
                        checkEq(1, Mc264EntityInspect.encodeCopperGolemIsWaxed(cg, cgxBuf, 2), "removed cg_wax absent");
                        checkEq(0, cgxBuf[0] & 0xFF, "removed cg_wax tag 0");
                    } finally {
                        setField(adapter, Mc264Adapter.class, "serverStopping", false);
                        setField(adapter, Mc264Adapter.class, "serverStopped", false);
                        setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                        serverLevel.entitiesById.remove(521);
                    }
                }

                // #1049: WorldWrite.entity_play_ambient_sound calls Mob.playAmbientSound() on live server mobs.
                TestServerLevel soundLevel = alloc(TestServerLevel.class);
                setField(soundLevel, Level.class, "isClientSide", false);
                setField(soundLevel, Level.class, "random", RandomSource.create(2L));
                setField(soundLevel, Level.class, "soundSeedGenerator", RandomSource.create(3L));
                setField(soundLevel, Level.class, "dimension", Level.OVERWORLD);
                soundLevel.playedSounds = new ArrayList<>();
                soundLevel.playedExcepts = new ArrayList<>();
                soundLevel.playedSources = new ArrayList<>();

                // Construct on serverMob.level() (avoids ServerLevel.getServer().debugSubscribers() in PathNavigation),
                // then attach to TestServerLevel so playAmbientSound() dispatches through ServerLevel.playSeededSound.
                Sheep vocalSheep = new Sheep(EntityTypes.SHEEP, serverMob.level());
                setField(vocalSheep, Entity.class, "level", soundLevel);
                vocalSheep.ambientSoundTime = 17;
                check(Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(vocalSheep), "sheep ambient ok");
                checkEq(1, soundLevel.playedSounds.size(), "sheep emitted 1 sound");
                checkEq(SoundEvents.SHEEP_AMBIENT, soundLevel.playedSounds.get(0), "sheep ambient event");
                checkEq(null, soundLevel.playedExcepts.get(0), "sheep broadcasts to all nearby players (except=null)");
                checkEq(SoundSource.NEUTRAL, soundLevel.playedSources.get(0), "sheep sound source NEUTRAL");
                checkEq(17, vocalSheep.ambientSoundTime, "ambientSoundTime untouched");

                // NoAI mob still plays its ambient sound.
                vocalSheep.setNoAi(true);
                check(Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(vocalSheep), "NoAI sheep ambient ok");
                checkEq(2, soundLevel.playedSounds.size(), "NoAI sheep emitted sound");

                // Silent mob returns true and emits no sound packet (Entity.playSound checks isSilent()).
                vocalSheep.setSilent(true);
                check(Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(vocalSheep), "silent sheep returns true");
                checkEq(2, soundLevel.playedSounds.size(), "silent sheep emits no sound");

                // Goat variant parity: normal vs screaming goat.
                Goat goat = new Goat(EntityTypes.GOAT, serverMob.level());
                setField(goat, Entity.class, "level", soundLevel);
                check(Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(goat), "normal goat ambient ok");
                checkEq(SoundEvents.GOAT_AMBIENT, soundLevel.playedSounds.get(2), "normal goat sound");
                goat.setScreamingGoat(true);
                check(Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(goat), "screaming goat ambient ok");
                checkEq(SoundEvents.GOAT_SCREAMING_AMBIENT, soundLevel.playedSounds.get(3), "screaming goat sound");

                // Non-ageable hostile mob uses its own sound and HOSTILE category.
                Zombie vocalZombie = new Zombie(EntityTypes.ZOMBIE, serverMob.level());
                setField(vocalZombie, Entity.class, "level", soundLevel);
                check(Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(vocalZombie), "zombie ambient ok");
                checkEq(SoundEvents.ZOMBIE_AMBIENT, soundLevel.playedSounds.get(4), "zombie ambient sound");
                checkEq(SoundSource.HOSTILE, soundLevel.playedSources.get(4), "zombie sound source HOSTILE");

                // Mob whose getAmbientSound() returns null returns true and emits nothing.
                Creeper creeper = new Creeper(EntityTypes.CREEPER, serverMob.level());
                setField(creeper, Entity.class, "level", soundLevel);
                int beforeCreeper = soundLevel.playedSounds.size();
                check(Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(creeper), "creeper returns true");
                checkEq(beforeCreeper, soundLevel.playedSounds.size(), "creeper emits no sound");

                // Dead, removed, client-side, null, and non-Mob entities are rejected.
                vocalSheep.setSilent(false);
                vocalSheep.setHealth(0.0f);
                check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(vocalSheep), "dead sheep rejected");
                Sheep goneSheep = new Sheep(EntityTypes.SHEEP, serverMob.level());
                goneSheep.discard();
                setField(goneSheep, Entity.class, "level", soundLevel);
                check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(goneSheep), "removed sheep rejected");
                check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(clientSheep), "client sheep rejected");
                check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(stand), "armor stand rejected");
                check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(itemEnt), "item entity rejected");
                check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(player), "player rejected");
                check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(null), "null entity rejected");
                checkEq(beforeCreeper, soundLevel.playedSounds.size(), "rejected calls emit no sound");

                // Full Mc264BlockOps -> Mc264ExplosionAnimalOps host-call dispatch chain reaches 174.
                byte[] ambReq = new byte[8];
                HostCallCodec.putLe64(ambReq, 0, (1L << 32) | 42L);
                byte[] ambOut = new byte[] { 9 };
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264BlockOps.handleHostCall(adapter, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 7, ambOut, 1),
                    "chain routes 174 bad len");
                checkEq(1,
                    Mc264BlockOps.handleHostCall(adapter, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, ambOut, 1),
                    "chain routes 174 null server -> 1 B");
                checkEq((byte) 0, ambOut[0], "chain routes 174 null server -> false");

                // #1062: WorldWrite.entity_panic triggers vanilla panic state without damage or aggro.
                {
                setField(serverLevel, Level.class, "random", RandomSource.create(2L));
                net.minecraft.server.dedicated.DedicatedServer panicSrv =
                    alloc(net.minecraft.server.dedicated.DedicatedServer.class);
                setField(panicSrv, net.minecraft.server.MinecraftServer.class, "debugSubscribers",
                    new net.minecraft.util.debug.ServerDebugSubscribers(panicSrv));
                setField(serverLevel, ServerLevel.class, "server", panicSrv);
                DamageSources ds = new DamageSources(worldLookup);
                setField(serverLevel, Level.class, "damageSources", ds);
                setField(serverLevel, Level.class, "registryAccess", toRegistryAccess(worldLookup));
                setField(serverLevel, ServerLevel.class, "environmentAttributes",
                    net.minecraft.world.attribute.EnvironmentAttributeSystem.builder().build());
                serverLevel.playedSounds = new java.util.ArrayList<>();
                serverLevel.playedExcepts = new java.util.ArrayList<>();
                serverLevel.playedSources = new java.util.ArrayList<>();
                byte[] pReq = new byte[HostCallCodec.ENTITY_PANIC_REQ_WIRE_BYTES];
                HostCallCodec.putLe64(pReq, 0, (1L << 32) | 201L);
                HostCallCodec.putLe32(pReq, 16, 100);
                byte[] pOut = new byte[] { 9 };
                checkEq(1,
                    Mc264BlockOps.handleHostCall(adapter, HostCallCodec.HC_ENTITY_PANIC, pReq, 20, pOut, 1),
                    "chain routes 176 null server -> 1 B");
                checkEq((byte) 0, pOut[0], "chain routes 176 null server -> false");
                Mc264ExplosionAnimalOps.resetPanics();
                try {
                    tick = 1_000L;
                    Zombie srvZombie = new Zombie(EntityTypes.ZOMBIE, serverLevel);
                    srvZombie.setId(200);

                    // Goal-based PanicGoal: Cow with player attacker, mob attacker, and absent attacker.
                    Cow cow = new Cow(EntityTypes.COW, serverLevel);
                    cow.setId(201);
                    float cowHp = cow.getHealth();
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(cow, player, 100), "cow panic player");
                    DamageSource cowSrc = cow.getLastDamageSource();
                    check(cowSrc != null && cowSrc.is(DamageTypes.PLAYER_ATTACK), "cow player_attack source");
                    check(cowSrc.getEntity() == player, "cow source entity is player");
                    check(cow.getHealth() == cowHp && cow.hurtTime == 0, "cow undamaged and no red flash");
                    check(cow.getLastHurtByMob() == null && cow.getTarget() == null, "cow no lastHurtByMob/target");
                    checkEq(1, Mc264ExplosionAnimalOps.activePanicCount(), "1 active panic");

                    // Sustained across vanilla's 40-tick getLastDamageSource() window, cleared on expiry.
                    tick = 1_020L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    tick = 1_040L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    tick = 1_060L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    tick = 1_080L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    tick = 1_099L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    check(cow.getLastDamageSource() == cowSrc, "cow source still active at t+99");
                    tick = 1_100L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    check(cow.getLastDamageSource() == null, "cow source cleared at expiry t+100");
                    checkEq(0, Mc264ExplosionAnimalOps.activePanicCount(), "0 active panics after expiry");

                    // Short panic (< 40 ticks) clears early; unattributed source is a fresh lightning_bolt instance.
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(cow, null, 10), "cow panic unattributed");
                    DamageSource envSrc = cow.getLastDamageSource();
                    check(envSrc != null && envSrc.is(DamageTypes.LIGHTNING_BOLT), "cow lightning_bolt source");
                    check(envSrc != ds.lightningBolt(), "cow synthetic source does not alias shared singleton");
                    check(envSrc.getEntity() == null, "cow unattributed source has null entity");
                    tick = 1_110L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    check(cow.getLastDamageSource() == null, "cow short panic cleared at t+10");

                    // Real hit during synthetic panic is preserved (never overwritten or cleared).
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(cow, srvZombie, 100), "cow panic mob");
                    check(cow.getLastDamageSource() != null && cow.getLastDamageSource().is(DamageTypes.MOB_ATTACK),
                        "cow mob_attack source");
                    DamageSource realHit = ds.lightningBolt();
                    tick = 1_115L;
                    cow.setLastDamageSource(realHit);
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    check(cow.getLastDamageSource() == realHit, "real hit preserved");
                    checkEq(0, Mc264ExplosionAnimalOps.activePanicCount(), "synthetic entry yielded to real hit");

                    // Invalid/self/dead/non-living/cross-level attackers become unattributed.
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(cow, cow, 20), "cow self attacker");
                    check(cow.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT), "self attacker unattributed");
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(cow, itemEnt, 20), "cow non-living attacker");
                    check(cow.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT), "non-living attacker unattributed");
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(cow, serverMob, 20), "cow cross-level attacker");
                    check(cow.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT), "cross-level attacker unattributed");
                    Zombie deadAtt = new Zombie(EntityTypes.ZOMBIE, serverLevel);
                    deadAtt.setId(202);
                    deadAtt.setHealth(0.0f);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(cow, deadAtt, 20), "cow dead attacker");
                    check(cow.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT), "dead attacker unattributed");

                    // Neutral / environmental-only PanicGoal mobs: no setLastHurtByMob, right damage type.
                    Sheep panicSheep = new Sheep(EntityTypes.SHEEP, serverLevel);
                    panicSheep.setId(203);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(panicSheep, player, 40), "sheep panic");
                    check(panicSheep.getLastDamageSource().is(DamageTypes.PLAYER_ATTACK), "sheep player_attack");

                    Llama llama = new Llama(EntityTypes.LLAMA, serverLevel);
                    llama.setId(204);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(llama, player, 40), "llama panic");
                    check(llama.getLastDamageSource().is(DamageTypes.PLAYER_ATTACK), "llama player_attack");
                    check(llama.getLastHurtByMob() == null && llama.getTarget() == null, "llama not angered");

                    Wolf wolf = new Wolf(EntityTypes.WOLF, serverLevel);
                    wolf.setId(205);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(wolf, player, 40), "wolf panic");
                    check(wolf.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT), "wolf uses environmental source");
                    check(wolf.getLastHurtByMob() == null && wolf.getTarget() == null && !wolf.isAngry(),
                        "wolf not angered");

                    Panda panda = new Panda(EntityTypes.PANDA, serverLevel);
                    panda.setId(206);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(panda, player, 40), "panda panic");
                    check(panda.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT), "panda uses environmental source");
                    check(panda.getLastHurtByMob() == null && panda.getTarget() == null, "panda not angered");

                    PolarBear bear = new PolarBear(EntityTypes.POLAR_BEAR, serverLevel);
                    bear.setId(207);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(bear, player, 40), "adult polar bear panic");
                    check(bear.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT), "adult polar bear env source");
                    check(bear.getLastHurtByMob() == null && !bear.isAngry(), "adult polar bear not angered");
                    bear.setAge(-24_000);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(bear, player, 40), "baby polar bear panic");
                    check(bear.getLastDamageSource().is(DamageTypes.PLAYER_ATTACK), "baby polar bear player_attack");

                    // Brain-based AnimalPanic mobs.
                    Goat panicGoat = new Goat(EntityTypes.GOAT, serverLevel);
                    panicGoat.setId(208);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(panicGoat, player, 60), "goat panic");
                    check(panicGoat.isPanicking(), "goat isPanicking via IS_PANICKING");
                    check(panicGoat.getBrain().hasMemoryValue(MemoryModuleType.HURT_BY), "goat HURT_BY set");
                    check(panicGoat.getBrain().getMemory(MemoryModuleType.HURT_BY_ENTITY).orElse(null) == player,
                        "goat HURT_BY_ENTITY set");
                    // Simulate AnimalPanic ending early while ticks remain: tickActivePanics re-arms IS_PANICKING.
                    panicGoat.getBrain().eraseMemory(MemoryModuleType.IS_PANICKING);
                    tick = 1_130L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    check(panicGoat.isPanicking(), "goat IS_PANICKING re-armed before expiry");
                    // Expiry clears goat memories and lastDamageSource.
                    tick = 1_175L;
                    Mc264ExplosionAnimalOps.tickActivePanics();
                    check(!panicGoat.isPanicking(), "goat IS_PANICKING cleared on expiry");
                    check(!panicGoat.getBrain().hasMemoryValue(MemoryModuleType.HURT_BY), "goat HURT_BY cleared on expiry");
                    check(!panicGoat.getBrain().hasMemoryValue(MemoryModuleType.HURT_BY_ENTITY),
                        "goat HURT_BY_ENTITY cleared on expiry");
                    check(panicGoat.getLastDamageSource() == null, "goat lastDamageSource cleared on expiry");

                    Frog frog = new Frog(EntityTypes.FROG, serverLevel);
                    frog.setId(209);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(frog, null, 40) && frog.isPanicking(), "frog panic");

                    Camel camel = new Camel(EntityTypes.CAMEL, serverLevel);
                    camel.setId(210);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(camel, player, 40) && camel.isPanicking(), "camel panic");

                    Sniffer sniffer = new Sniffer(EntityTypes.SNIFFER, serverLevel);
                    sniffer.setId(211);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(sniffer, null, 40) && sniffer.isPanicking(), "sniffer panic");

                    Armadillo armadillo = new Armadillo(EntityTypes.ARMADILLO, serverLevel);
                    armadillo.setId(212);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(armadillo, player, 40) && armadillo.isPanicking(),
                        "armadillo panic");
                    check(armadillo.getLastDamageSource().is(DamageTypes.LIGHTNING_BOLT),
                        "armadillo uses environmental source");

                    Allay allay = new Allay(EntityTypes.ALLAY, serverLevel);
                    allay.setId(213);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(allay, null, 40) && allay.isPanicking(), "allay panic");

                    // Villager: HURT_BY and HURT_BY_ENTITY set, no setLastHurtByMob (no reputation penalty).
                    Villager villager = new Villager(EntityTypes.VILLAGER, serverLevel);
                    villager.setId(214);
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(villager, player, 50), "villager panic");
                    check(villager.getBrain().hasMemoryValue(MemoryModuleType.HURT_BY), "villager HURT_BY set");
                    check(villager.getBrain().getMemory(MemoryModuleType.HURT_BY_ENTITY).orElse(null) == player,
                        "villager HURT_BY_ENTITY set");
                    check(villager.getLastHurtByMob() == null, "villager lastHurtByMob untouched");
                    // Replacing with unattributed panic clears the previous synthetic HURT_BY_ENTITY.
                    check(Mc264ExplosionAnimalOps.applyEntityPanic(villager, null, 30), "villager panic replace");
                    check(!villager.getBrain().hasMemoryValue(MemoryModuleType.HURT_BY_ENTITY),
                        "villager prior synthetic HURT_BY_ENTITY cleared");

                    // Rejected mobs without vanilla panic AI (must not mutate lastDamageSource or memories).
                    Axolotl axolotl = new Axolotl(EntityTypes.AXOLOTL, serverLevel);
                    axolotl.setId(215);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(axolotl, player, 40), "axolotl rejected");
                    check(!axolotl.isPanicking() && axolotl.getLastDamageSource() == null, "axolotl untouched");

                    ZombieNautilus zNaut = new ZombieNautilus(EntityTypes.ZOMBIE_NAUTILUS, serverLevel);
                    zNaut.setId(216);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(zNaut, player, 40), "zombie nautilus rejected");
                    check(!zNaut.isPanicking() && zNaut.getLastDamageSource() == null, "zombie nautilus untouched");

                    Hoglin hoglin = new Hoglin(EntityTypes.HOGLIN, serverLevel);
                    hoglin.setId(217);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(hoglin, player, 40), "hoglin rejected");
                    check(!hoglin.isPanicking() && hoglin.getLastDamageSource() == null, "hoglin untouched");

                    Piglin piglin = new Piglin(EntityTypes.PIGLIN, serverLevel);
                    piglin.setId(218);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(piglin, player, 40), "piglin rejected");
                    check(piglin.getLastDamageSource() == null, "piglin untouched");

                    Breeze breeze = new Breeze(EntityTypes.BREEZE, serverLevel);
                    breeze.setId(219);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(breeze, player, 40), "breeze rejected");
                    check(breeze.getLastDamageSource() == null, "breeze untouched");

                    Squid squid = new Squid(EntityTypes.SQUID, serverLevel);
                    squid.setId(220);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(squid, player, 40), "squid rejected");
                    check(squid.getLastHurtByMob() == null, "squid untouched");

                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(srvZombie, player, 40), "zombie panic rejected");
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(stand, player, 40), "armor stand panic rejected");
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(itemEnt, player, 40), "item panic rejected");
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(player, srvZombie, 40), "player panic rejected");

                    // Rejected states and tick bounds.
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(cow, player, 0), "ticks 0 rejected");
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(cow, player, -5), "ticks -5 rejected");
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(cow, player, 1_201), "ticks 1201 rejected");
                    cow.setNoAi(true);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(cow, player, 40), "NoAI cow rejected");
                    cow.setNoAi(false);
                    cow.setHealth(0.0f);
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(cow, player, 40), "dead cow rejected");
                    Cow removedCow = new Cow(EntityTypes.COW, serverLevel);
                    removedCow.setId(221);
                    setField(serverLevel, ServerLevel.class, "waypointManager",
                        new net.minecraft.server.waypoints.ServerWaypointManager());
                    removedCow.discard();
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(removedCow, player, 40), "removed cow rejected");
                    check(!Mc264ExplosionAnimalOps.applyEntityPanic(clientSheep, player, 40), "client sheep panic rejected");

                    // removeEntity and resetPanics cleanup.
                    int beforeEvict = Mc264ExplosionAnimalOps.activePanicCount();
                    check(beforeEvict > 0, "active panics tracked before eviction");
                    Mc264ExplosionAnimalOps.removeEntity(villager.getId());
                    checkEq(beforeEvict - 1, Mc264ExplosionAnimalOps.activePanicCount(), "removeEntity evicts one");
                    Mc264ExplosionAnimalOps.resetPanics();
                    checkEq(0, Mc264ExplosionAnimalOps.activePanicCount(), "resetPanics clears all");
                    check(serverLevel.playedSounds.isEmpty(), "entity_panic plays zero hurt or other sounds");
                } finally {
                    Mc264ExplosionAnimalOps.resetPanics();
                }
                }

                // #1070: ItemEntity age in EntityDetails (v1/v2), SYNC_OP_ENTITY_AGE_TICKS, and hidden render veto.
                checkEq(6000, ServerEventCodec.ITEM_ENTITY_LIFETIME_TICKS, "ITEM_ENTITY_LIFETIME_TICKS");
                checkEq(-32768, ServerEventCodec.ITEM_ENTITY_INFINITE_LIFETIME, "ITEM_ENTITY_INFINITE_LIFETIME");
                byte[] edOut = new byte[1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES];
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(itemEnt, edOut, edOut.length), "item EntityDetails v2 len");
                checkEq((byte) 1, edOut[0], "item EntityDetails present");
                checkEq(0, PlayerOpsCodec.le32(edOut, 1 + 16), "item default age 0");
                check((PlayerOpsCodec.le32(edOut, 1) & ServerEventCodec.ED_FLAG_AGEABLE) == 0,
                    "item EntityDetails keeps ED_FLAG_AGEABLE clear");

                itemEnt.setExtendedLifetime();
                checkEq(1 + ServerEventCodec.ENTITY_DETAILS_BYTES,
                    Mc264EntityInspect.encodeEntityDetails(itemEnt, edOut, 1 + ServerEventCodec.ENTITY_DETAILS_BYTES),
                    "item EntityDetails v1 len");
                checkEq(-6000, PlayerOpsCodec.le32(edOut, 1 + 16), "item extended age -6000");

                itemEnt.setUnlimitedLifetime();
                Mc264EntityInspect.encodeEntityDetails(itemEnt, edOut, edOut.length);
                checkEq(ServerEventCodec.ITEM_ENTITY_INFINITE_LIFETIME, PlayerOpsCodec.le32(edOut, 1 + 16),
                    "item infinite age -32768");

                itemEnt.makeFakeItem();
                Mc264EntityInspect.encodeEntityDetails(itemEnt, edOut, edOut.length);
                checkEq(5999, PlayerOpsCodec.le32(edOut, 1 + 16), "item fake age 5999");
                check((PlayerOpsCodec.le32(edOut, 1) & ServerEventCodec.ED_FLAG_PICKUP_DELAY) != 0,
                    "fake item sets ED_FLAG_PICKUP_DELAY");

                setField(itemEnt, ItemEntity.class, "age", -1);
                Mc264EntityInspect.encodeEntityDetails(itemEnt, edOut, edOut.length);
                checkEq(-1, PlayerOpsCodec.le32(edOut, 1 + 16), "item age -1");

                // SYNC_OP_ENTITY_AGE_TICKS on the server thread (live, transient alias, invalid gen, non-item).
                serverLevel.entitiesById.put(44, itemEnt);
                byte[] srvAgeIn = new byte[8];
                byte[] srvAgeOut = new byte[5];
                setField(fakeSrv, MinecraftServer.class, "serverThread", Thread.currentThread());
                PlayerOpsCodec.putLe64(srvAgeIn, 0, Mc264Adapter.liveEntityId(44));
                checkEq(5, Mc264BiomeClimate.handleSyncCall(fakeSrv, adapter, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, srvAgeIn, 8, srvAgeOut, 5), "srv age live len");
                checkEq((byte) 1, srvAgeOut[0], "srv age live present");
                checkEq(-1, PlayerOpsCodec.le32(srvAgeOut, 1), "srv age live -1");
                long itemTransient = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 78L;
                adapter.bindTransientEntity(fakeSrv, itemTransient, 44);
                PlayerOpsCodec.putLe64(srvAgeIn, 0, itemTransient);
                checkEq(5, Mc264BiomeClimate.handleSyncCall(fakeSrv, adapter, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, srvAgeIn, 8, srvAgeOut, 5), "srv age transient len");
                checkEq(-1, PlayerOpsCodec.le32(srvAgeOut, 1), "srv age transient -1");
                PlayerOpsCodec.putLe64(srvAgeIn, 0, (2L << 32) | 44L);
                checkEq(1, Mc264BiomeClimate.handleSyncCall(fakeSrv, adapter, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, srvAgeIn, 8, srvAgeOut, 5), "srv age bad gen len");
                checkEq((byte) 0, srvAgeOut[0], "srv age bad gen absent");
                PlayerOpsCodec.putLe64(srvAgeIn, 0, Mc264Adapter.liveEntityId(101));
                checkEq(1, Mc264BiomeClimate.handleSyncCall(fakeSrv, adapter, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, srvAgeIn, 8, srvAgeOut, 5), "srv age zombie len");
                checkEq((byte) 0, srvAgeOut[0], "srv age zombie absent");

                // SYNC_OP_ENTITY_AGE_TICKS via client lookup (including -1, -6000, -32768, 4800, non-item, removed, bad args).
                ItemEntity clientItem = new ItemEntity(clientMob.level(), 1.0, 64.0, 1.0, new ItemStack(Items.STONE));
                clientItem.setId(47);
                byte[] ageIn = new byte[8];
                byte[] ageOut = new byte[5];
                boolean[] onClient = { true };
                Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                    @Override public boolean isClientThread() { return onClient[0]; }
                    @Override public Level clientLevelForDim(int dim) { return null; }
                    @Override public Entity clientEntityById(int id) {
                        if (id == 47) return clientItem;
                        if (id == 43) return stand;
                        return null;
                    }
                    @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                    @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                });
                try {
                    checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 7, ageOut, 5), "age bad inLen");
                    checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, new byte[4], 8, ageOut, 5), "age short in array");
                    checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, ageOut, 4), "age short out");
                    checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, new byte[4], 5), "age short out array");

                    // Null, gen-0, lowId-0, and invalid-gen handles return absent.
                    for (long badBits : new long[] { 0L, 47L, 1L << 32, (99L << 32) | 47L }) {
                        PlayerOpsCodec.putLe64(ageIn, 0, badBits);
                        checkEq(1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, ageOut, 5), "age bad bits len " + badBits);
                        checkEq((byte) 0, ageOut[0], "age bad bits absent " + badBits);
                    }

                    // Non-ItemEntity and unknown return absent.
                    PlayerOpsCodec.putLe64(ageIn, 0, (1L << 32) | 43L);
                    checkEq(1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, ageOut, 5), "age stand len");
                    checkEq((byte) 0, ageOut[0], "age stand absent");
                    PlayerOpsCodec.putLe64(ageIn, 0, (1L << 32) | 999L);
                    checkEq(1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, ageOut, 5), "age missing len");
                    checkEq((byte) 0, ageOut[0], "age missing absent");

                    // ItemEntity default 0, 4800, -1, -6000, -32768.
                    PlayerOpsCodec.putLe64(ageIn, 0, (1L << 32) | 47L);
                    for (int expectedAge : new int[] { 0, 4800, -1, -6000, ServerEventCodec.ITEM_ENTITY_INFINITE_LIFETIME }) {
                        setField(clientItem, ItemEntity.class, "age", expectedAge);
                        checkEq(5, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, ageOut, 5), "age len " + expectedAge);
                        checkEq((byte) 1, ageOut[0], "age present " + expectedAge);
                        checkEq(expectedAge, PlayerOpsCodec.le32(ageOut, 1), "age val " + expectedAge);
                    }

                    // Off-thread returns absent.
                    onClient[0] = false;
                    checkEq(1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, ageOut, 5), "age off-thread len");
                    checkEq((byte) 0, ageOut[0], "age off-thread absent");
                    onClient[0] = true;

                    // Removed ItemEntity returns absent.
                    clientItem.discard();
                    checkEq(1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, ageIn, 8, ageOut, 5), "age removed len");
                    checkEq((byte) 0, ageOut[0], "age removed absent");
                } finally {
                    clField.set(null, prevCl);
                }

                // Mc264DetachedCamera.shouldVetoEntityRender skips a hidden ItemEntity without detached camera active.
                Mc264EntityGlow.reset();
                try {
                    check(!Mc264DetachedCamera.shouldVetoEntityRender(itemEnt), "item visible before hide");
                    byte[] hideReq = new byte[16];
                    PlayerOpsCodec.putLe32(hideReq, 0, 1);
                    PlayerOpsCodec.putLe32(hideReq, 4, 1);
                    PlayerOpsCodec.putLe64(hideReq, 8, (1L << 32) | 44L);
                    byte[] hideOut = new byte[1];
                    checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, hideReq, 16, hideOut, 1), "hide item 44");
                    check(Mc264DetachedCamera.shouldVetoEntityRender(itemEnt), "item 44 vetoed when hidden");
                    check(!Mc264DetachedCamera.shouldVetoEntityRender(stand), "stand 43 still visible");
                } finally {
                    Mc264EntityGlow.reset();
                }
            } finally {
                rt.shutdown();
            }
        }

        private static RemotePlayer makeClientPlayer(
            TestClientLevel lvl,
            int id,
            String name,
            GameType mode,
            double x,
            double y,
            double z
        ) throws Exception {
            RemotePlayer p = alloc(RemotePlayer.class);
            setField(p, Entity.class, "id", id);
            setField(p, Entity.class, "level", lvl);
            setField(p, Entity.class, "entityData", new Zombie(EntityTypes.ZOMBIE, lvl).getEntityData());
            setField(p, Entity.class, "passengers", ImmutableList.of());
            setField(p, Entity.class, "position", new Vec3(x, y, z));
            setField(p, LivingEntity.class, "attributes", new AttributeMap(Player.createAttributes().build()));
            Constructor<?> gpCtor = Class.forName("com.mojang.authlib.GameProfile")
                .getConstructor(UUID.class, String.class);
            Object profile = gpCtor.newInstance(
                UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)), name);
            setField(p, Player.class, "gameProfile", profile);
            PlayerInfo info = alloc(PlayerInfo.class);
            setField(info, PlayerInfo.class, "gameMode", mode);
            setField(p, AbstractClientPlayer.class, "playerInfo", info);
            return p;
        }

        private static void setClientPlayerMode(RemotePlayer p, GameType mode) throws Exception {
            Field f = AbstractClientPlayer.class.getDeclaredField("playerInfo");
            f.setAccessible(true);
            setField(f.get(p), PlayerInfo.class, "gameMode", mode);
        }

        private static Mc264EntityInspect.LocalViewSnapshot makeView(
            int playerId,
            int cameraId,
            boolean hasCrosshair,
            int crosshairId,
            boolean hudHidden,
            double cx,
            double cy,
            double cz
        ) {
            return new Mc264EntityInspect.LocalViewSnapshot(
                true, playerId, true, cameraId, hasCrosshair, crosshairId, 0, hudHidden, true, cx, cy, cz
            );
        }

        private static void testIssue1051VisibilityAndBelowName(
            ServerPlayer serverPlayer,
            ServerPlayer synth
        ) throws Exception {
            final int INV = Mc264EntityInspect.ENTITY_FLAG_INVISIBLE_TO_LOCAL;
            final int HID = Mc264EntityInspect.ENTITY_FLAG_NAME_TAG_HIDDEN;

            Scoreboard sb = new Scoreboard();
            TestClientLevel lvl = alloc(TestClientLevel.class);
            setField(lvl, Level.class, "isClientSide", true);
            setField(lvl, Level.class, "random", RandomSource.create(2L));
            setField(lvl, Level.class, "dimension", Level.OVERWORLD);
            lvl.scoreboard = sb;

            TestClientLevel otherLvl = alloc(TestClientLevel.class);
            setField(otherLvl, Level.class, "isClientSide", true);
            setField(otherLvl, Level.class, "random", RandomSource.create(3L));
            setField(otherLvl, Level.class, "dimension", Level.NETHER);
            otherLvl.scoreboard = sb;

            RemotePlayer viewer = makeClientPlayer(lvl, 100, "Alice", GameType.SURVIVAL, 0.0, 64.0, 0.0);
            RemotePlayer target = makeClientPlayer(lvl, 101, "Bob", GameType.SURVIVAL, 5.0, 64.0, 0.0);
            RemotePlayer otherDim = makeClientPlayer(otherLvl, 102, "Carol", GameType.SURVIVAL, 5.0, 64.0, 0.0);
            Mc264EntityInspect.LocalViewSnapshot view = makeView(100, 100, false, 0, false, 0.0, 64.0, 0.0);

            // Absent viewer/view and cross-dimension entities always return 0.
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, null, view), "null viewer -> 0");
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, Mc264EntityInspect.LocalViewSnapshot.NONE),
                "inactive view -> 0");
            otherDim.setInvisible(true);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(otherDim, viewer, view), "other level -> 0");

            // Unteamed visible player, self/camera entity, F1 hudHidden, and vehicle.
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view), "visible unteamed player");
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(viewer, viewer, view), "self as camera hidden");
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(
                viewer, viewer, makeView(100, 101, false, 0, false, 0.0, 64.0, 0.0)),
                "self shown when camera is another entity");
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(
                target, viewer, makeView(100, 101, false, 0, false, 0.0, 64.0, 0.0)),
                "target hidden when spectated as camera entity");
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(
                target, viewer, makeView(100, 100, false, 0, true, 0.0, 64.0, 0.0)),
                "unteamed target hidden when HUD is hidden");
            setField(target, Entity.class, "passengers", ImmutableList.of(viewer));
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "unteamed vehicle player hidden");
            setField(target, Entity.class, "passengers", ImmutableList.of());

            // Invisibility + spectator mode.
            target.setInvisible(true);
            checkEq(INV | HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "invisible unteamed player sets both bits");
            setClientPlayerMode(viewer, GameType.SPECTATOR);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "spectator sees invisible player and name tag");
            setClientPlayerMode(viewer, GameType.SURVIVAL);

            // Team seeFriendlyInvisibles + all four Team.Visibility modes.
            PlayerTeam red = sb.addPlayerTeam("red");
            PlayerTeam blue = sb.addPlayerTeam("blue");
            sb.addPlayerToTeam("Bob", red);
            sb.addPlayerToTeam("Alice", red);
            red.setSeeFriendlyInvisibles(false);
            checkEq(INV | HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "invisible teammate without seeFriendlyInvisibles");
            red.setSeeFriendlyInvisibles(true);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "invisible teammate with seeFriendlyInvisibles");
            sb.addPlayerToTeam("Alice", blue);
            checkEq(INV | HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "invisible enemy even when enemy team has seeFriendlyInvisibles");

            target.setInvisible(false);
            red.setNameTagVisibility(Team.Visibility.ALWAYS);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view), "team ALWAYS visible");
            // Vanilla LivingEntityRenderer.shouldShowName returns the team switch directly before F1/vehicle/camera.
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(
                target, viewer, makeView(100, 100, false, 0, true, 0.0, 64.0, 0.0)),
                "team ALWAYS matches vanilla early return with HUD hidden");

            red.setNameTagVisibility(Team.Visibility.NEVER);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view), "team NEVER enemy");
            sb.addPlayerToTeam("Alice", red);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view), "team NEVER teammate");

            red.setNameTagVisibility(Team.Visibility.HIDE_FOR_OTHER_TEAMS);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OTHER_TEAMS same team shown");
            target.setInvisible(true);
            red.setSeeFriendlyInvisibles(true);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OTHER_TEAMS invisible ally with seeFriendlyInvisibles shown");
            red.setSeeFriendlyInvisibles(false);
            checkEq(INV | HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OTHER_TEAMS invisible ally without seeFriendlyInvisibles hidden");
            target.setInvisible(false);
            sb.addPlayerToTeam("Alice", blue);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OTHER_TEAMS other team hidden");
            sb.removePlayerFromTeam("Alice", blue);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OTHER_TEAMS unteamed viewer shown (vanilla)");

            red.setNameTagVisibility(Team.Visibility.HIDE_FOR_OWN_TEAM);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OWN_TEAM unteamed viewer shown (vanilla)");
            sb.addPlayerToTeam("Alice", blue);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OWN_TEAM other team shown");
            sb.addPlayerToTeam("Alice", red);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "HIDE_FOR_OWN_TEAM same team hidden");
            sb.removePlayerFromTeam("Alice", red);
            sb.removePlayerFromTeam("Bob", red);

            // Discrete (sneaking) 32-block cutoff and Attributes.NAME_TAG_DISTANCE gate.
            target.setShiftKeyDown(true);
            setField(target, Entity.class, "position", new Vec3(31.9, 64.0, 0.0));
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "sneaking player at 31.9 blocks keeps name tag shown");
            setField(target, Entity.class, "position", new Vec3(32.0, 64.0, 0.0));
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "sneaking player at 32.0 blocks hides name tag");
            target.setShiftKeyDown(false);
            setField(target, Entity.class, "position", new Vec3(63.9, 64.0, 0.0));
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "standing player at 63.9 blocks shown");
            setField(target, Entity.class, "position", new Vec3(64.0, 64.0, 0.0));
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "standing player at 64.0 blocks hidden");
            AttributeInstance ntd = target.getAttribute(Attributes.NAME_TAG_DISTANCE);
            check(ntd != null, "Player has NAME_TAG_DISTANCE attribute");
            ntd.setBaseValue(100.0);
            setField(target, Entity.class, "position", new Vec3(80.0, 64.0, 0.0));
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "NAME_TAG_DISTANCE=100 shows player at 80 blocks");
            ntd.setBaseValue(0.0);
            setField(target, Entity.class, "position", new Vec3(1.0, 64.0, 0.0));
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(target, viewer, view),
                "NAME_TAG_DISTANCE=0 hides player at 1 block");

            // MobRenderer: unnamed, custom-named (with/without crosshair), customNameVisible, team NEVER.
            Zombie mob = new Zombie(EntityTypes.ZOMBIE, lvl);
            mob.setId(110);
            mob.setPos(3.0, 64.0, 0.0);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(mob, viewer, view), "unnamed mob hidden");
            mob.setCustomName(Component.literal("Zed"));
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(mob, viewer, view),
                "named mob without crosshair hidden");
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(
                mob, viewer, makeView(100, 100, true, 110, false, 0.0, 64.0, 0.0)),
                "named mob under crosshair shown");
            mob.setCustomNameVisible(true);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(mob, viewer, view),
                "mob with customNameVisible shown");
            red.setNameTagVisibility(Team.Visibility.NEVER);
            sb.addPlayerToTeam(mob.getScoreboardName(), red);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(mob, viewer, view),
                "mob on NEVER team hidden even with customNameVisible");

            // ArmorStandRenderer: depends solely on isCustomNameVisible() (plus NAME_TAG_DISTANCE).
            ArmorStand stand = new ArmorStand(EntityTypes.ARMOR_STAND, lvl);
            stand.setId(111);
            stand.setPos(3.0, 64.0, 0.0);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(stand, viewer, view),
                "armor stand without customNameVisible hidden");
            stand.setCustomName(Component.literal("Holo"));
            stand.setCustomNameVisible(true);
            stand.setInvisible(true);
            checkEq(INV, Mc264EntityInspect.clientVisibilityFlags(
                stand, viewer, makeView(100, 100, false, 0, true, 0.0, 64.0, 0.0)),
                "invisible hologram armor stand sets INV only, name tag shown");
            stand.setPos(64.0, 64.0, 0.0);
            checkEq(INV | HID, Mc264EntityInspect.clientVisibilityFlags(stand, viewer, view),
                "armor stand at 64 blocks hides name tag");

            // ItemFrameRenderer: !hudHidden && crosshair && item.getCustomName() != null.
            ItemFrame frame = new ItemFrame(EntityTypes.ITEM_FRAME, lvl);
            frame.setId(112);
            frame.setPos(2.0, 64.0, 0.0);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(
                frame, viewer, makeView(100, 100, true, 112, false, 0.0, 64.0, 0.0)),
                "empty item frame hidden");
            ItemStack named = new ItemStack(Items.BREAD);
            named.set(DataComponents.CUSTOM_NAME, Component.literal("Loaf"));
            frame.setSilent(true);
            frame.setItem(named, false);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(frame, viewer, view),
                "named item frame without crosshair hidden");
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(
                frame, viewer, makeView(100, 100, true, 112, false, 0.0, 64.0, 0.0)),
                "named item frame under crosshair shown");
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(
                frame, viewer, makeView(100, 100, true, 112, true, 0.0, 64.0, 0.0)),
                "named item frame hidden when HUD hidden");

            // EntityRenderer (ItemEntity and EnderDragon).
            ItemEntity drop = new ItemEntity(lvl, 2.0, 64.0, 0.0, new ItemStack(Items.BREAD));
            drop.setId(113);
            checkEq(HID, Mc264EntityInspect.clientVisibilityFlags(drop, viewer, view), "unnamed item hidden");
            drop.setCustomName(Component.literal("Drop"));
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(
                drop, viewer, makeView(100, 100, true, 113, false, 0.0, 64.0, 0.0)),
                "named item under crosshair shown");
            EnderDragon dragon = alloc(EnderDragon.class);
            setField(dragon, Entity.class, "id", 114);
            setField(dragon, Entity.class, "level", lvl);
            setField(dragon, Entity.class, "entityData", new Zombie(EntityTypes.ZOMBIE, lvl).getEntityData());
            setField(dragon, Entity.class, "position", new Vec3(4.0, 64.0, 0.0));
            setField(dragon, Entity.class, "stringUUID", UUID.randomUUID().toString());
            dragon.setCustomNameVisible(true);
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(
                dragon, viewer, makeView(100, 100, false, 0, true, 0.0, 64.0, 0.0)),
                "EnderDragon uses EntityRenderer.shouldShowName");

            // Fallback to viewer eye position when camera position is unavailable.
            setField(target, Entity.class, "position", new Vec3(5.0, 64.0, 0.0));
            ntd.setBaseValue(64.0);
            Mc264EntityInspect.LocalViewSnapshot noCamPos = new Mc264EntityInspect.LocalViewSnapshot(
                true, 100, true, 100, false, 0, 0, false, false, 0.0, 0.0, 0.0
            );
            checkEq(0, Mc264EntityInspect.clientVisibilityFlags(target, viewer, noCamPos),
                "viewer eye fallback shows nearby player");

            // Mc264HudPhases.hasBelowNameObjective matches DisplaySlot.BELOW_NAME only.
            check(!Mc264HudPhases.hasBelowNameObjective(null), "null scoreboard -> false");
            check(!Mc264HudPhases.hasBelowNameObjective(sb), "empty scoreboard -> false");
            Objective hpObj = sb.addObjective(
                "hp", ObjectiveCriteria.DUMMY, Component.literal("HP"),
                ObjectiveCriteria.RenderType.HEARTS, false, null);
            sb.setDisplayObjective(DisplaySlot.SIDEBAR, hpObj);
            sb.setDisplayObjective(DisplaySlot.LIST, hpObj);
            check(!Mc264HudPhases.hasBelowNameObjective(sb), "SIDEBAR and LIST do not set BELOW_NAME");
            sb.setDisplayObjective(DisplaySlot.BELOW_NAME, hpObj);
            check(Mc264HudPhases.hasBelowNameObjective(sb), "BELOW_NAME objective active");
            sb.setDisplayObjective(DisplaySlot.BELOW_NAME, null);
            check(!Mc264HudPhases.hasBelowNameObjective(sb), "cleared BELOW_NAME -> false");

            // Mc264Adapter.resolveServerViewPlayer matches id + dim and excludes synthetic/inactive.
            List<ServerPlayer> srvPlayers = List.of(synth, serverPlayer);
            int spDim = Mc264Adapter.dimensionId(serverPlayer.level());
            checkEq(serverPlayer, Mc264Adapter.resolveServerViewPlayer(
                srvPlayers, new Mc264EntityInspect.LocalViewSnapshot(
                    true, serverPlayer.getId(), true, serverPlayer.getId(), false, 0, spDim, false, false, 0, 0, 0)),
                "resolveServerViewPlayer matches real player in same dim");
            checkEq(null, Mc264Adapter.resolveServerViewPlayer(
                srvPlayers, new Mc264EntityInspect.LocalViewSnapshot(
                    true, serverPlayer.getId(), true, serverPlayer.getId(), false, 0, spDim + 1, false, false, 0, 0, 0)),
                "resolveServerViewPlayer skips wrong dim");
            checkEq(null, Mc264Adapter.resolveServerViewPlayer(
                srvPlayers, new Mc264EntityInspect.LocalViewSnapshot(
                    true, synth.getId(), true, synth.getId(), false, 0, spDim, false, false, 0, 0, 0)),
                "resolveServerViewPlayer skips synthetic player");
            checkEq(null, Mc264Adapter.resolveServerViewPlayer(
                srvPlayers, Mc264EntityInspect.LocalViewSnapshot.NONE),
                "resolveServerViewPlayer returns null for NONE");
        }
    }
}
