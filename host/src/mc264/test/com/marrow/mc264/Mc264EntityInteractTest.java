package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

public final class Mc264EntityInteractTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264EntityInteractTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264EntityInteractTest.class.getClassLoader();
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
            System.out.println("[Mc264EntityInteractTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        BootstrapRunner.run();
        System.out.println("[Mc264EntityInteractTest] PASS (" + checks + " checks)");
    }

    private static final class BootstrapRunner {
        private static Object unsafe;
        private static long tick = 100L;

        private static final class TestServerLevel extends ServerLevel {
            TestServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public long getGameTime() {
                return tick;
            }
        }

        private static final class TestLevel extends ClientLevel {
            TestLevel() {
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

        private static MarrowEntity createEntity(boolean client) throws Exception {
            TestLevel lvl = alloc(TestLevel.class);
            setField(lvl, Level.class, "isClientSide", client);
            setField(lvl, Level.class, "random", RandomSource.create(1L));
            setField(lvl, Level.class, "dimension", Level.OVERWORLD);
            MarrowEntity entity = new MarrowEntity(EntityTypes.PIG, lvl, 3, 0L, List.of(), false);
            entity.setId(42);
            return entity;
        }

        private static ServerPlayer createPlayer(MarrowEntity dataSource) throws Exception {
            ServerPlayer player = alloc(ServerPlayer.class);
            setField(player, Entity.class, "id", 7);
            setField(player, Entity.class, "entityData", dataSource.getEntityData());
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
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            unsafe = uf.get(null);

            NativeBackend real = NativeBackend.create();
            int[] events = new int[1];
            boolean[] cancelMain = { true };
            boolean[] cancelOff = { true };
            NativeBackend mod = (NativeBackend) Proxy.newProxyInstance(
                Mc264EntityInteractTest.class.getClassLoader(),
                new Class<?>[] { NativeBackend.class },
                (p, m, a) -> {
                    if (m.getName().equals("isBound")) {
                        return true;
                    }
                    if (m.getName().equals("dispatch")) {
                        if ((Long) a[1] != HostAbi.HOOK_ITEM_ACTION) {
                            return 0;
                        }
                        events[0]++;
                        return (events[0] == 1 ? cancelMain[0] : cancelOff[0]) ? HostAbi.OUT_CANCEL_EVENT : 0;
                    }
                    try {
                        return m.invoke(real, a);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            );

            Path tmp = Files.createTempDirectory("mc264-entity-interact");
            HostCoreRuntime rt = new HostCoreRuntime(mod, tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                new Mc264Adapter(rt).install();
                setField(rt, HostCoreRuntime.class, "initialized", true);
                setField(rt, HostCoreRuntime.class, "activeHooksMask", HostAbi.HOOK_ITEM_ACTION);
                Field hf = HostCoreRuntime.class.getDeclaredField("hostFrame");
                hf.setAccessible(true);
                ((OffHeapRegion) hf.get(rt)).putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_ACTION);

                TestServerLevel serverLevel = alloc(TestServerLevel.class);
                MarrowEntity server = createEntity(false);
                MarrowEntity client = createEntity(true);
                ServerPlayer player = createPlayer(server);

                checkEq(InteractionResult.PASS, client.mobInteract(player, InteractionHand.MAIN_HAND),
                    "client main-hand prediction is PASS");

                InteractionResult mainRes = server.mobInteract(player, InteractionHand.MAIN_HAND);
                checkEq(1, events[0], "main-hand interact fires mod once");
                checkEq(InteractionResult.SUCCESS_SERVER, mainRes, "handled main-hand returns SUCCESS_SERVER");
                InteractionResult mainUse = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, player.getItemInHand(InteractionHand.MAIN_HAND), InteractionHand.MAIN_HAND);
                checkEq(InteractionResult.PASS, mainUse, "main-hand held item use suppressed after entity interact");

                InteractionResult offRes = server.mobInteract(player, InteractionHand.OFF_HAND);
                checkEq(1, events[0], "same-tick offhand interact does not fire mod a second time");
                checkEq(InteractionResult.CONSUME, offRes, "suppressed offhand returns CONSUME");
                check(offRes instanceof InteractionResult.Success s && !s.shouldSwing(),
                    "suppressed offhand does not swing arm");
                InteractionResult offUse = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, player.getItemInHand(InteractionHand.OFF_HAND), InteractionHand.OFF_HAND);
                checkEq(InteractionResult.PASS, offUse, "offhand held item use suppressed after main-hand entity interact");

                tick = 110L;
                events[0] = 0;
                cancelMain[0] = false;
                cancelOff[0] = true;
                InteractionResult passMain = server.mobInteract(player, InteractionHand.MAIN_HAND);
                checkEq(1, events[0], "unhandled main-hand still invokes mod once");
                checkEq(InteractionResult.PASS, passMain, "unhandled main-hand returns PASS");
                InteractionResult handledOff = server.mobInteract(player, InteractionHand.OFF_HAND);
                checkEq(2, events[0], "offhand runs when main-hand was not handled");
                checkEq(InteractionResult.SUCCESS_SERVER, handledOff, "handled offhand returns SUCCESS_SERVER");
                InteractionResult suppressedOffUse = Mc264Adapter.onBeforeUseItem(
                    player, serverLevel, player.getItemInHand(InteractionHand.OFF_HAND), InteractionHand.OFF_HAND);
                checkEq(InteractionResult.PASS, suppressedOffUse, "offhand held item suppressed when offhand handled");
            } finally {
                rt.shutdown();
            }
        }
    }
}
