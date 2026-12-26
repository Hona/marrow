package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.WorldEventGate;
import com.marrow.hostcore.Xxh64;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongToIntFunction;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundOpenSignEditorPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerEquipment;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerSynchronizer;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.RemoteSlot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemCooldowns;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.core.Registry;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class Mc264DoubleHighItemTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264DoubleHighItemTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264DoubleHighItemTest.class.getClassLoader();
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
            System.out.println("[Mc264DoubleHighItemTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        BootstrapRunner.run();
        System.out.println("[Mc264DoubleHighItemTest] PASS (" + checks + " checks)");
    }

    private static final class BootstrapRunner {
        private static final class RecordingLevel extends ClientLevel {
            boolean waterAbove;
            final List<BlockPos> placedPos = new ArrayList<>();
            final List<BlockState> placedState = new ArrayList<>();
            final List<Integer> placedFlags = new ArrayList<>();

            RecordingLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return Blocks.AIR.defaultBlockState();
            }

            @Override
            public boolean isWaterAt(BlockPos pos) {
                return waterAbove;
            }

            @Override
            public boolean setBlock(BlockPos pos, BlockState state, int flags) {
                placedPos.add(pos);
                placedState.add(state);
                placedFlags.add(flags);
                return true;
            }
        }

        private static class TestPlaceContext extends BlockPlaceContext {
            private final BlockPos exactPos;

            TestPlaceContext(Level level, BlockPos pos, ItemStack stack) {
                this(level, null, pos, Direction.UP, stack);
            }

            TestPlaceContext(Level level, Player player, BlockPos pos, Direction face, ItemStack stack) {
                super(level, player, InteractionHand.MAIN_HAND, stack,
                    new BlockHitResult(Vec3.atCenterOf(pos), face, pos, false));
                this.exactPos = pos;
            }

            @Override
            public BlockPos getClickedPos() {
                return exactPos != null ? exactPos : super.getClickedPos();
            }
        }

        private static void unfreeze(Object reg) throws Exception {
            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(reg, false);
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(reg, new IdentityHashMap<>());
        }

        private static BlockBehaviour.Properties props(String name) {
            return BlockBehaviour.Properties.of().setId(ResourceKey.create(Registries.BLOCK, Identifier.parse("dh:" + name)));
        }

        private static ItemDef88 def(int id, String name, int mitxFlags) {
            ItemDef88 base = new ItemDef88(
                id, name, Xxh64.hash(name), 0, 0, 1, 0, 0, 0, ItemDef88.ITEM_BLOCK_ITEM, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f,
                ItemDef88.ITEM_NO_ANVIL | ItemDef88.ITEM_NO_CONTAINER_NEST, 0L, id, 0,
                McntDefs.CREATIVE_TAB_UNASSIGNED, 0
            );
            ItemExtras ex = new ItemExtras(
                mitxFlags, 0f, 0, 40, 0, ItemExtras.USE_ANIM_BOW, 0, 0, 0,
                "", "", "", "", "", "", "", "", "", List.of(), List.of()
            );
            return base.withExtras(ex).withDisplay(new ItemDisplay(
                new ItemDisplay.BarDef(
                    ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_FIXED_RGB, 0, 100L, 0x336699, "m:v", "", ""
                ),
                List.of()
            ));
        }

        private static void bindEmpty(Identifier id) {
            BuiltInRegistries.ITEM.getOrThrow(ResourceKey.create(Registries.ITEM, id))
                .bindComponents(DataComponentMap.EMPTY);
        }

        private static void verifyItem(String label, Item it) {
            ItemStack stack = new ItemStack(it);
            check(it instanceof MarrowBlockItem, label + " is MarrowBlockItem (got " + it.getClass().getSimpleName() + ")");
            check(Mc264ItemDisplay.isNoAnvil(stack), label + " honors ITEM_NO_ANVIL");
            check(!it.canFitInsideContainerItems(), label + " honors ITEM_NO_CONTAINER_NEST");
            check(it.isBarVisible(stack), label + " honors custom bar");
            checkEq(40, it.getUseDuration(stack, null), label + " honors continuous use duration");
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            unfreeze(BuiltInRegistries.BLOCK);
            unfreeze(BuiltInRegistries.ITEM);

            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), Files.createTempDirectory("mc264-double-high"),
                HostAbi.MC_26_4_1, true, false, true
            );
            try {
                Map<String, Block> byId = new LinkedHashMap<>();
                Block cube = new MarrowBlock(0, props("cube"), true, null, null, rt);
                Block door = new MarrowBlockBases.MarrowDoorBlock(1, BlockSetType.STONE, props("door"), rt, null);
                Block tall = new MarrowBlock(2, props("tall"), true, null, null, rt);
                MarrowBlock axisClicked = new MarrowBlock(
                    5, McntDefs.STATE_AXIS, false, props("axis_clicked"), false, null, null, null, rt);
                MarrowBlock axisLook = new MarrowBlock(
                    6, McntDefs.STATE_AXIS, false, props("axis_look"), false, null, null, null, rt);
                axisClicked.configureExtras(1L, 0, null);
                axisLook.configureExtras(2L, McntDefs.BLK_AXIS_FROM_LOOK, null);
                byId.put("dh:cube", cube);
                byId.put("dh:door", door);
                byId.put("dh:tall", tall);

                Item cubeItem = Mc264ItemProps.registerModItem(def(0, "dh:cube", 0), Identifier.parse("dh:cube"), byId, Map.of(), rt);
                Item doorItem = Mc264ItemProps.registerModItem(def(1, "dh:door", 0), Identifier.parse("dh:door"), byId, Map.of(), rt);
                Item tallItem = Mc264ItemProps.registerModItem(def(2, "dh:tall", ItemExtras.FLAG_DOUBLE_HIGH), Identifier.parse("dh:tall"), byId, Map.of(), rt);
                bindEmpty(Identifier.parse("dh:cube"));
                bindEmpty(Identifier.parse("dh:door"));
                bindEmpty(Identifier.parse("dh:tall"));

                verifyItem("registerModItem cube", cubeItem);
                verifyItem("registerModItem door", doorItem);
                verifyItem("registerModItem double_high", tallItem);

                Mc264Adapter adapter = new Mc264Adapter(rt);
                Item joinDoor = adapter.registerItemDef(def(3, "dh:join_door", 0), Identifier.parse("dh:join_door"), door, null);
                Item joinTall = adapter.registerItemDef(def(4, "dh:join_tall", ItemExtras.FLAG_DOUBLE_HIGH), Identifier.parse("dh:join_tall"), tall, null);
                bindEmpty(Identifier.parse("dh:join_door"));
                bindEmpty(Identifier.parse("dh:join_tall"));

                verifyItem("registerItemDef door", joinDoor);
                verifyItem("registerItemDef double_high", joinTall);

                Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                RecordingLevel lvl = (RecordingLevel) Class.forName("sun.misc.Unsafe")
                    .getMethod("allocateInstance", Class.class).invoke(unsafe, RecordingLevel.class);
                Field placedPosF = RecordingLevel.class.getDeclaredField("placedPos");
                placedPosF.setAccessible(true);
                placedPosF.set(lvl, new ArrayList<BlockPos>());
                Field placedStateF = RecordingLevel.class.getDeclaredField("placedState");
                placedStateF.setAccessible(true);
                placedStateF.set(lvl, new ArrayList<BlockState>());
                Field placedFlagsF = RecordingLevel.class.getDeclaredField("placedFlags");
                placedFlagsF.setAccessible(true);
                placedFlagsF.set(lvl, new ArrayList<Integer>());

                Method placeBlock = BlockItem.class.getDeclaredMethod("placeBlock", BlockPlaceContext.class, BlockState.class);
                placeBlock.setAccessible(true);

                BlockPos origin = new BlockPos(10, 64, 10);
                for (Direction face : Direction.values()) {
                    for (Direction look : Direction.values()) {
                        BlockPlaceContext ctx = new TestPlaceContext(lvl, null, origin, face, new ItemStack(cubeItem)) {
                            @Override
                            public Direction getNearestLookingDirection() {
                                return look;
                            }

                            @Override
                            public Direction getHorizontalDirection() {
                                return Direction.NORTH;
                            }
                        };
                        checkEq(face.getAxis(), axisClicked.getStateForPlacement(ctx).getValue(BlockStateProperties.AXIS),
                            "STATE_AXIS follows the clicked face by default");
                        checkEq(look.getAxis(), axisLook.getStateForPlacement(ctx).getValue(BlockStateProperties.AXIS),
                            "BLK_AXIS_FROM_LOOK follows the looking direction");
                    }
                }
                lvl.waterAbove = false;
                TestPlaceContext ctxAir = new TestPlaceContext(lvl, origin, new ItemStack(doorItem));
                check(Boolean.TRUE.equals(placeBlock.invoke(doorItem, ctxAir, door.defaultBlockState())), "placeBlock air succeeds");
                checkEq(2, lvl.placedPos.size(), "placeBlock writes above and target block");
                checkEq(origin.above(), lvl.placedPos.get(0), "first setBlock clears above");
                checkEq(Blocks.AIR.defaultBlockState(), lvl.placedState.get(0), "above cleared to AIR when dry");
                checkEq(27, lvl.placedFlags.get(0), "above cleared with vanilla flag 27");
                checkEq(origin, lvl.placedPos.get(1), "second setBlock places lower state");
                checkEq(door.defaultBlockState(), lvl.placedState.get(1), "lower state placed");

                lvl.placedPos.clear();
                lvl.placedState.clear();
                lvl.placedFlags.clear();
                lvl.waterAbove = true;
                TestPlaceContext ctxWater = new TestPlaceContext(lvl, origin, new ItemStack(doorItem));
                check(Boolean.TRUE.equals(placeBlock.invoke(doorItem, ctxWater, door.defaultBlockState())), "placeBlock water succeeds");
                checkEq(Blocks.WATER.defaultBlockState(), lvl.placedState.get(0), "above cleared to WATER when submerged");
                checkEq(27, lvl.placedFlags.get(0), "water clear uses vanilla flag 27");
            } finally {
                rt.shutdown();
            }
            testIssue954BlockPlaceCancelRollback();
            testIssue1089BevOpenChanged();
            testIssue1091BlockInteractCommitted();
        }

        private static final class StubPlaceBackend implements NativeBackend {
            private final NativeBackend delegate;
            final Map<Long, OffHeapRegion> allocs = new HashMap<>();
            OffHeapRegion blockEventRegion;
            LongToIntFunction onDispatch = hb -> 0;

            StubPlaceBackend(NativeBackend delegate) {
                this.delegate = delegate;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public OffHeapRegion allocAligned(long bytes, long align) {
                OffHeapRegion r = delegate.allocAligned(bytes, align);
                if (r != null && r.address() != 0L) {
                    allocs.put(r.address(), r);
                }
                return r;
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) { return onDispatch.applyAsInt(hookBit); }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) {
                if (HostCoreRuntime.CFG_BLOCK_EVENT_REGION.equals(key) && val != null) {
                    int colon = val.indexOf(':');
                    if (colon > 0) {
                        long addr = Long.parseUnsignedLong(val.substring(0, colon));
                        blockEventRegion = allocs.get(addr);
                    }
                }
                return 0;
            }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                    delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                    return 8L;
                }
                return -1L;
            }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() { delegate.releaseFence(); }
            @Override public void acquireFence() { delegate.acquireFence(); }
            @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
            @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
        }

        private static final class MapServerLevel extends ServerLevel {
            MinecraftServer srv;
            Map<BlockPos, BlockState> blocks;
            Map<BlockPos, BlockEntity> bes;
            List<Integer> setFlags;
            List<BlockPos> setPositions;
            StubChunk chunk;
            boolean fireChunkHooks;
            int signal;
            long gameTime;
            Map<BlockPos, Integer> signals;

            MapServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public MinecraftServer getServer() { return srv; }
            @Override public boolean isClientSide() { return false; }
            @Override public ResourceKey<Level> dimension() { return Level.OVERWORLD; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() {
                return net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            }
            @Override public boolean isInValidBounds(BlockPos pos) { return pos.getY() >= -64 && pos.getY() <= 319; }
            @Override public BlockState getBlockState(BlockPos pos) {
                return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }
            @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
            @Override public boolean isWaterAt(BlockPos pos) { return getBlockState(pos).is(Blocks.WATER); }
            @Override public BlockEntity getBlockEntity(BlockPos pos) { return bes.get(pos); }
            @Override public int getBestOwnOrNeighbourSignal(BlockPos pos) { return signal; }
            @Override public int getBestNeighborSignal(BlockPos pos) {
                return signals != null ? signals.getOrDefault(pos, signal) : signal;
            }
            @Override public long getGameTime() { return gameTime; }
            @Override public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {}
            @Override public void blockEntityChanged(BlockPos pos) {}
            @Override public void updateNeighbourForOutputSignal(BlockPos pos, Block block) {}
            @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() { return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS; }
            @Override public void playSound(Entity source, BlockPos pos, net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource category, float volume, float pitch) {}
            @Override public void gameEvent(net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event, Vec3 pos, net.minecraft.world.level.gameevent.GameEvent.Context ctx) {}
            @Override public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
                BlockPos imm = pos.immutable();
                BlockState prev = getBlockState(imm);
                if (fireChunkHooks && chunk != null) {
                    Mc264Adapter.onBeforeLevelChunkSetBlock(chunk, pos, state);
                }
                if (prev == state) {
                    return false;
                }
                if (!prev.is(state.getBlock()) && bes.containsKey(imm)) {
                    if (fireChunkHooks && chunk != null) {
                        Mc264BlockOps.onBeforeRemoveBlockEntity(chunk, imm);
                    }
                    bes.remove(imm);
                }
                blocks.put(imm, state);
                setPositions.add(imm);
                setFlags.add(flags);
                if ((flags & Block.UPDATE_SKIP_ON_PLACE) == 0 && state.getBlock() instanceof MarrowBlock mb) {
                    mb.onPlace(state, this, imm, prev, false);
                }
                return true;
            }
            @Override public boolean setBlock(BlockPos pos, BlockState state, int flags) {
                return setBlock(pos, state, flags, 512);
            }
            @Override public boolean setBlockAndUpdate(BlockPos pos, BlockState state) {
                return setBlock(pos, state, Block.UPDATE_ALL, 512);
            }
        }

        private static final class StubChunk extends LevelChunk {
            MapServerLevel owner;
            StubChunk() { super(null, (ChunkPos) null); }
            @Override public boolean isEmpty() { return false; }
            @Override public Level getLevel() { return owner; }
            @Override public BlockState getBlockState(BlockPos pos) { return owner.getBlockState(pos); }
            @Override public BlockEntity getBlockEntity(BlockPos pos, EntityCreationType type) { return owner.bes.get(pos); }
        }

        private static final class RecordingConnection extends ServerGamePacketListenerImpl {
            List<Packet<?>> sent;
            RecordingConnection() { super(null, null, null, null); }
            @Override public void send(Packet<?> packet) { sent.add(packet); }
        }

        private static final class RecordingSync implements ContainerSynchronizer {
            int initialCount;
            @Override public void sendInitialData(AbstractContainerMenu m, List<ItemStack> items, ItemStack carried, int[] data) {
                initialCount++;
            }
            @Override public void sendSlotChange(AbstractContainerMenu m, int slot, ItemStack stack) {}
            @Override public void sendCarriedChange(AbstractContainerMenu m, ItemStack stack) {}
            @Override public void sendDataChange(AbstractContainerMenu m, int id, int value) {}
            @Override public RemoteSlot createSlot() { return RemoteSlot.PLACEHOLDER; }
        }

        private static <T> T allocUnsafe(Object unsafe, Class<T> type) throws Exception {
            return type.cast(Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, type));
        }

        private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        }

        private static BlockPlaceContext makeCtx(Level lvl, Player player, BlockPos pos, Direction face, ItemStack stack) {
            return new TestPlaceContext(lvl, player, pos, face, stack);
        }

        /** Simulates the exact hook sequence of patched 26.4.1 BlockItem.place(BlockPlaceContext). */
        private static boolean simulatePatchedPlace(
            BlockItem item,
            Method placeBlockMethod,
            MapServerLevel sl,
            BlockPlaceContext origCtx,
            BlockPlaceContext placeCtx,
            BlockState placementState,
            LivingEntity placer,
            ItemStack stack,
            Runnable afterPlaceBlock
        ) throws Exception {
            Mc264Adapter.onEnterBlockItemPlace();
            try {
                Mc264Adapter.onBeforeBlockItemPlaceBlock(item, placeCtx, placementState);
                boolean ok = Boolean.TRUE.equals(placeBlockMethod.invoke(item, placeCtx, placementState));
                if (!ok) {
                    return false;
                }
                if (afterPlaceBlock != null) {
                    afterPlaceBlock.run();
                }
                BlockPos pos = placeCtx.getClickedPos();
                BlockState placed = sl.getBlockState(pos);
                if (placed.is(placementState.getBlock())) {
                    Mc264Adapter.onBlockItemSetPlacedBy(placed.getBlock(), sl, pos, placed, placer, stack, origCtx);
                    if (Mc264Adapter.isCurrentBlockItemPlaceCancelled()) {
                        return false;
                    }
                }
                stack.consume(1, placer);
                return true;
            } finally {
                Mc264Adapter.onExitBlockItemPlace();
            }
        }

        private static Map<BlockPos, BlockState> blockUpdatePackets(List<Packet<?>> sent) {
            Map<BlockPos, BlockState> out = new LinkedHashMap<>();
            for (Packet<?> pkt : sent) {
                if (pkt instanceof ClientboundBlockUpdatePacket bu) {
                    out.put(bu.getPos(), bu.getBlockState());
                }
            }
            return out;
        }

        private static boolean hasSignEditorPacket(List<Packet<?>> sent) {
            for (Packet<?> pkt : sent) {
                if (pkt instanceof ClientboundOpenSignEditorPacket) {
                    return true;
                }
            }
            return false;
        }

        private static void testIssue954BlockPlaceCancelRollback() throws Exception {
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            StubPlaceBackend be = new StubPlaceBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createTempDirectory("mc264-i954"),
                HostAbi.MC_26_4_1, true, false, true
            );
            Mc264Adapter adapter = new Mc264Adapter(rt);
            adapter.install();
            try {
                check(rt.init(0L), "i954: runtime init");
                long hooks = HostAbi.HOOK_BLOCK_PLACE | HostAbi.HOOK_BLOCK_BREAK | HostAbi.HOOK_SERVER_TICK;
                OffHeapRegion frame = rt.hostFrame();
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooks);
                Field capsOffF = HostCoreRuntime.class.getDeclaredField("HF_ACTIVE_CAPS_MASK");
                capsOffF.setAccessible(true);
                frame.putInt(((Number) capsOffF.get(null)).longValue(), (int) HostAbi.CAP_WORLD_READ);
                rt.syncHooksMask();

                Field ciqField = Mc264Adapter.class.getDeclaredField("chunkIngestQueue");
                ciqField.setAccessible(true);
                ChunkIngestQueue ciq = (ChunkIngestQueue) ciqField.get(adapter);
                OffHeapRegion ciqRing = rt.initChunkIngestRing(65536L);
                Runnable resetLoadedCol = () -> {
                    ciq.reset();
                    ciq.enqueueColumnLoad(0, 0, 0, 0, 8);
                    ciq.drainFlagged(ciqRing, 16, 32, List.of(),
                        (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.WRITTEN);
                };
                resetLoadedCol.run();

                DedicatedServer srv = allocUnsafe(unsafe, DedicatedServer.class);
                setField(srv, MinecraftServer.class, "serverThread", Thread.currentThread());

                MapServerLevel sl = allocUnsafe(unsafe, MapServerLevel.class);
                setField(sl, Level.class, "isClientSide", false);
                setField(sl, Level.class, "random", RandomSource.create(954L));
                setField(sl, Level.class, "dimension", Level.OVERWORLD);
                sl.srv = srv;
                sl.blocks = new HashMap<>();
                sl.bes = new HashMap<>();
                sl.setFlags = new ArrayList<>();
                sl.setPositions = new ArrayList<>();
                StubChunk chunk = allocUnsafe(unsafe, StubChunk.class);
                chunk.owner = sl;
                sl.chunk = chunk;
                sl.fireChunkHooks = true;

                ClientLevel dummyClient = allocUnsafe(unsafe, RecordingLevel.class);
                setField(dummyClient, Level.class, "isClientSide", true);
                setField(dummyClient, Level.class, "random", RandomSource.create(1L));
                setField(dummyClient, Level.class, "dimension", Level.OVERWORLD);
                MarrowEntity dataSrc = new MarrowEntity(EntityTypes.PIG, dummyClient, 954, 0L, List.of(), false);

                ServerPlayer sp = allocUnsafe(unsafe, ServerPlayer.class);
                EntityEquipment eq = new PlayerEquipment(sp);
                Inventory inv = new Inventory(sp, eq);
                inv.setSelectedSlot(0);
                InventoryMenu invMenu = new InventoryMenu(inv, false, sp);
                setField(sp, Entity.class, "id", 42);
                setField(sp, Entity.class, "uuid", new UUID(0L, 42L));
                setField(sp, Entity.class, "type", EntityTypes.PLAYER);
                setField(sp, Entity.class, "level", sl);
                setField(sp, Entity.class, "blockPosition", new BlockPos(0, 64, 0));
                setField(sp, Entity.class, "entityData", dataSrc.getEntityData());
                setField(sp, Entity.class, "firstTick", true);
                setField(sp, LivingEntity.class, "equipment", eq);
                setField(sp, LivingEntity.class, "useItem", ItemStack.EMPTY);
                setField(sp, Player.class, "inventory", inv);
                setField(sp, Player.class, "cooldowns", new ItemCooldowns());
                Abilities abilities = new Abilities();
                setField(sp, Player.class, "abilities", abilities);
                setField(sp, Player.class, "inventoryMenu", invMenu);
                setField(sp, Player.class, "containerMenu", invMenu);
                ServerPlayerGameMode gm = new ServerPlayerGameMode(sp);
                setField(gm, ServerPlayerGameMode.class, "gameModeForPlayer", GameType.SURVIVAL);
                setField(sp, ServerPlayer.class, "gameMode", gm);
                RecordingConnection conn = allocUnsafe(unsafe, RecordingConnection.class);
                conn.sent = new ArrayList<>();
                sp.connection = conn;
                RecordingSync invSync = new RecordingSync();
                invMenu.setSynchronizer(invSync);
                invSync.initialCount = 0;

                // Register mod blocks/items bound to this test's runtime.
                MarrowBlock modCube = new MarrowBlock(10, props("i954_cube"), true, null, null, rt);
                MarrowBlockBases.MarrowDoorBlock modDoor =
                    new MarrowBlockBases.MarrowDoorBlock(11, BlockSetType.STONE, props("i954_door"), rt, null);
                MarrowBlockBases.MarrowSlabBlock modSlab =
                    new MarrowBlockBases.MarrowSlabBlock(12, props("i954_slab"), rt);
                MarrowBlockBases.MarrowStandingSignBlock modSign =
                    new MarrowBlockBases.MarrowStandingSignBlock(13, WoodType.OAK, DyeColor.WHITE, props("i954_sign"), rt);
                Map<String, Block> byId = new LinkedHashMap<>();
                byId.put("dh:i954_cube", modCube);
                byId.put("dh:i954_door", modDoor);
                byId.put("dh:i954_slab", modSlab);
                byId.put("dh:i954_sign", modSign);
                BlockItem modCubeItem = (BlockItem) Mc264ItemProps.registerModItem(
                    def(10, "dh:i954_cube", 0), Identifier.parse("dh:i954_cube"), byId, Map.of(), rt);
                BlockItem modDoorItem = (BlockItem) Mc264ItemProps.registerModItem(
                    def(11, "dh:i954_door", 0), Identifier.parse("dh:i954_door"), byId, Map.of(), rt);
                BlockItem modSlabItem = (BlockItem) Mc264ItemProps.registerModItem(
                    def(12, "dh:i954_slab", 0), Identifier.parse("dh:i954_slab"), byId, Map.of(), rt);
                BlockItem modSignItem = (BlockItem) Mc264ItemProps.registerModItem(
                    def(13, "dh:i954_sign", 0), Identifier.parse("dh:i954_sign"), byId, Map.of(), rt);
                for (String n : List.of(
                    "dh:i954_cube", "dh:i954_door", "dh:i954_slab", "dh:i954_sign",
                    "minecraft:cobblestone", "minecraft:oak_slab", "minecraft:oak_door",
                    "minecraft:sunflower", "minecraft:red_bed", "minecraft:chest", "minecraft:oak_sign"
                )) {
                    bindEmpty(Identifier.parse(n));
                }

                Method placeBlock = BlockItem.class.getDeclaredMethod("placeBlock", BlockPlaceContext.class, BlockState.class);
                placeBlock.setAccessible(true);

                final int[] placeCount = new int[1];
                final int[] breakCount = new int[1];
                final int[] placeRc = { HostAbi.OUT_CANCEL_EVENT };
                final int[] lastFlags = new int[1];
                final Runnable[] inHook = new Runnable[1];
                be.onDispatch = hb -> {
                    if (hb == HostAbi.HOOK_BLOCK_PLACE) {
                        placeCount[0]++;
                        lastFlags[0] = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                        if (inHook[0] != null) {
                            inHook[0].run();
                        }
                        return placeRc[0];
                    }
                    if (hb == HostAbi.HOOK_BLOCK_BREAK) {
                        breakCount[0]++;
                    }
                    return 0;
                };

                BlockItem cobbleItem = (BlockItem) Items.COBBLESTONE;
                BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
                int expectedFlags = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;
                checkEq(818, Mc264Adapter.BLOCK_PLACE_ROLLBACK_FLAGS, "i954: rollback flags == 818");

                // 1. Vanilla cobblestone over air, snow, short_grass, water source, flowing water (Survival).
                BlockState[] prevStates = {
                    Blocks.AIR.defaultBlockState(),
                    Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1),
                    Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2),
                    Blocks.SHORT_GRASS.defaultBlockState(),
                    Blocks.WATER.defaultBlockState(),
                    Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3),
                };
                for (int i = 0; i < prevStates.length; i++) {
                    BlockPos p = new BlockPos(i, 64, 0);
                    sl.blocks.put(p, prevStates[i]);
                    sl.setFlags.clear();
                    conn.sent.clear();
                    invSync.initialCount = 0;
                    resetLoadedCol.run();
                    ItemStack stack = new ItemStack(cobbleItem, i == 0 ? 5 : 1);
                    BlockPlaceContext ctx = makeCtx(sl, sp, p, Direction.UP, stack);
                    boolean placed = simulatePatchedPlace(cobbleItem, placeBlock, sl, ctx, ctx, cobble, sp, stack, null);
                    check(!placed, "i954: vanilla cancel #" + i + " returns false");
                    checkEq(prevStates[i], sl.getBlockState(p), "i954: vanilla cancel #" + i + " restores prevState");
                    checkEq(expectedFlags, sl.setFlags.get(sl.setFlags.size() - 1),
                        "i954: vanilla cancel #" + i + " uses rollback flags 818");
                    checkEq(i == 0 ? 5 : 1, stack.getCount(), "i954: vanilla cancel #" + i + " preserves stack count");
                    checkEq(prevStates[i], blockUpdatePackets(conn.sent).get(p),
                        "i954: vanilla cancel #" + i + " resends restored block");
                    checkEq(1, invSync.initialCount, "i954: vanilla cancel #" + i + " resyncs inventoryMenu");
                    check(ciq.hasPendingSectionOrPriority(0, p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4),
                        "i954: vanilla cancel #" + i + " marks restored section dirty (#948)");
                    check(!Mc264Adapter.isCapturingBlockItemPlace(), "i954: capture closed #" + i);
                }

                // 2. Same-tick retry at the exact same position is re-dispatched and vetoed again.
                {
                    BlockPos p = new BlockPos(0, 64, 0);
                    int before = placeCount[0];
                    ItemStack stack = new ItemStack(cobbleItem, 5);
                    BlockPlaceContext ctx = makeCtx(sl, sp, p, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, ctx, ctx, cobble, sp, stack, null),
                        "i954: same-tick retry vetoed");
                    checkEq(before + 1, placeCount[0], "i954: same-tick retry re-dispatched");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(p), "i954: same-tick retry stays air");
                    checkEq(5, stack.getCount(), "i954: same-tick retry keeps 5");
                }

                // 3. Creative mode: EV_FLAG_CREATIVE set, no dupe, stack stays 5.
                {
                    setField(gm, ServerPlayerGameMode.class, "gameModeForPlayer", GameType.CREATIVE);
                    abilities.instabuild = true;
                    BlockPos p = new BlockPos(0, 64, 1);
                    ItemStack stack = new ItemStack(cobbleItem, 5);
                    BlockPlaceContext ctx = makeCtx(sl, sp, p, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, ctx, ctx, cobble, sp, stack, null),
                        "i954: creative cancel returns false");
                    check((lastFlags[0] & WorldEventGate.EV_FLAG_CREATIVE) != 0, "i954: creative flag set");
                    checkEq(5, stack.getCount(), "i954: creative cancel does not dupe");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(p), "i954: creative cancel restores air");
                    abilities.instabuild = false;
                    setField(gm, ServerPlayerGameMode.class, "gameModeForPlayer", GameType.SURVIVAL);
                }

                // 4. Slab combining (vanilla waterlogged bottom -> double, and MarrowSlabBlock bottom -> double).
                {
                    BlockPos p = new BlockPos(1, 64, 1);
                    BlockState bottomWl = Blocks.OAK_SLAB.defaultBlockState()
                        .setValue(SlabBlock.TYPE, SlabType.BOTTOM).setValue(SlabBlock.WATERLOGGED, true);
                    BlockState dbl = Blocks.OAK_SLAB.defaultBlockState()
                        .setValue(SlabBlock.TYPE, SlabType.DOUBLE).setValue(SlabBlock.WATERLOGGED, false);
                    sl.blocks.put(p, bottomWl);
                    ItemStack stack = new ItemStack(Items.OAK_SLAB, 3);
                    BlockPlaceContext ctx = makeCtx(sl, sp, p, Direction.UP, stack);
                    check(!simulatePatchedPlace((BlockItem) Items.OAK_SLAB, placeBlock, sl, ctx, ctx, dbl, sp, stack, null),
                        "i954: vanilla slab combine cancelled");
                    checkEq(bottomWl, sl.getBlockState(p), "i954: vanilla waterlogged bottom slab restored");
                    checkEq(3, stack.getCount(), "i954: vanilla slab stack preserved");

                    BlockPos mp = new BlockPos(2, 64, 1);
                    BlockState mBottom = modSlab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                    BlockState mDbl = modSlab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE);
                    sl.blocks.put(mp, mBottom);
                    ItemStack mStack = new ItemStack(modSlabItem, 2);
                    BlockPlaceContext mCtx = makeCtx(sl, sp, mp, Direction.UP, mStack);
                    check(!simulatePatchedPlace(modSlabItem, placeBlock, sl, mCtx, mCtx, mDbl, sp, mStack, null),
                        "i954: mod slab combine cancelled");
                    checkEq(mBottom, sl.getBlockState(mp), "i954: mod bottom slab restored");
                    checkEq(2, mStack.getCount(), "i954: mod slab stack preserved");
                }

                // 5. Multi-block: vanilla DoorBlock (across section boundary y=63/64, upper over short_grass),
                //    DoublePlantBlock (sunflower), BedBlock (facing EAST), and MarrowDoorBlock (submerged upper).
                {
                    BlockPos dp = new BlockPos(3, 63, 1);
                    BlockState prevLow = Blocks.SNOW.defaultBlockState();
                    BlockState prevUp = Blocks.SHORT_GRASS.defaultBlockState();
                    sl.blocks.put(dp, prevLow);
                    sl.blocks.put(dp.above(), prevUp);
                    conn.sent.clear();
                    resetLoadedCol.run();
                    ItemStack dStack = new ItemStack(Items.OAK_DOOR, 1);
                    BlockPlaceContext dCtx = makeCtx(sl, sp, dp, Direction.UP, dStack);
                    BlockState doorLow = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
                    check(!simulatePatchedPlace((BlockItem) Items.OAK_DOOR, placeBlock, sl, dCtx, dCtx, doorLow, sp, dStack, null),
                        "i954: oak door cancelled");
                    checkEq(prevLow, sl.getBlockState(dp), "i954: oak door lower restored to snow");
                    checkEq(prevUp, sl.getBlockState(dp.above()), "i954: oak door upper restored to short_grass");
                    Map<BlockPos, BlockState> pkts = blockUpdatePackets(conn.sent);
                    checkEq(prevLow, pkts.get(dp), "i954: oak door lower packet sent");
                    checkEq(prevUp, pkts.get(dp.above()), "i954: oak door upper packet sent");
                    check(ciq.pendingSectionCount() == 2, "i954: both y=63 and y=64 sections marked dirty");
                    checkEq(1, dStack.getCount(), "i954: oak door stack preserved");

                    BlockPos fp = new BlockPos(4, 64, 1);
                    sl.blocks.put(fp, Blocks.AIR.defaultBlockState());
                    sl.blocks.put(fp.above(), Blocks.AIR.defaultBlockState());
                    ItemStack fStack = new ItemStack(Items.SUNFLOWER, 4);
                    BlockPlaceContext fCtx = makeCtx(sl, sp, fp, Direction.UP, fStack);
                    BlockState sunLow = Blocks.SUNFLOWER.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER);
                    check(!simulatePatchedPlace((BlockItem) Items.SUNFLOWER, placeBlock, sl, fCtx, fCtx, sunLow, sp, fStack, null),
                        "i954: sunflower cancelled");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(fp), "i954: sunflower lower restored");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(fp.above()), "i954: sunflower upper restored");

                    BlockPos bp = new BlockPos(5, 64, 1);
                    BlockPos head = bp.east();
                    sl.blocks.put(bp, Blocks.AIR.defaultBlockState());
                    sl.blocks.put(head, Blocks.SHORT_GRASS.defaultBlockState());
                    conn.sent.clear();
                    Block redBed = BuiltInRegistries.BLOCK.getValue(Identifier.parse("minecraft:red_bed"));
                    Item redBedItem = BuiltInRegistries.ITEM.getValue(Identifier.parse("minecraft:red_bed"));
                    check(redBed instanceof AbstractBedBlock && redBedItem instanceof BlockItem,
                        "i954: red_bed is AbstractBedBlock + BlockItem");
                    ItemStack bStack = new ItemStack(redBedItem, 1);
                    BlockPlaceContext bCtx = makeCtx(sl, sp, bp, Direction.UP, bStack);
                    BlockState bedFoot = redBed.defaultBlockState()
                        .setValue(AbstractBedBlock.FACING, Direction.EAST)
                        .setValue(AbstractBedBlock.PART, BedPart.FOOT);
                    check(!simulatePatchedPlace((BlockItem) redBedItem, placeBlock, sl, bCtx, bCtx, bedFoot, sp, bStack, null),
                        "i954: bed cancelled");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(bp), "i954: bed foot restored");
                    checkEq(Blocks.SHORT_GRASS.defaultBlockState(), sl.getBlockState(head), "i954: bed head restored");
                    checkEq(Blocks.SHORT_GRASS.defaultBlockState(), blockUpdatePackets(conn.sent).get(head),
                        "i954: bed head packet sent");

                    BlockPos mdp = new BlockPos(7, 64, 1);
                    BlockState flowWater = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 2);
                    sl.blocks.put(mdp, Blocks.AIR.defaultBlockState());
                    sl.blocks.put(mdp.above(), flowWater);
                    ItemStack mdStack = new ItemStack(modDoorItem, 2);
                    BlockPlaceContext mdCtx = makeCtx(sl, sp, mdp, Direction.UP, mdStack);
                    check(!simulatePatchedPlace(modDoorItem, placeBlock, sl, mdCtx, mdCtx, modDoor.defaultBlockState(), sp, mdStack, null),
                        "i954: mod door cancelled");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(mdp), "i954: mod door lower restored");
                    checkEq(flowWater, sl.getBlockState(mdp.above()), "i954: mod door upper keeps original flowing water");
                    checkEq(2, mdStack.getCount(), "i954: mod door stack preserved");
                }

                // 6. Neighbor shape update via onBeforeLevelChunkSetBlock (MutableBlockPos + double chest)
                //    and vanilla BE removal (chest) without firing EV_BLOCK_BREAK.
                {
                    BlockPos cp = new BlockPos(10, 64, 2);
                    BlockPos nb = cp.east();
                    BlockState singleChest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.SINGLE);
                    BlockState leftChest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.LEFT);
                    BlockState rightChest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.RIGHT);
                    sl.blocks.put(cp, Blocks.AIR.defaultBlockState());
                    sl.blocks.put(nb, singleChest);
                    ChestBlockEntity nbBe = new ChestBlockEntity(nb, singleChest);
                    sl.bes.put(nb, nbBe);
                    int breaksBefore = breakCount[0];
                    conn.sent.clear();
                    ItemStack cStack = new ItemStack(Items.CHEST, 1);
                    BlockPlaceContext cCtx = makeCtx(sl, sp, cp, Direction.UP, cStack);
                    check(!simulatePatchedPlace((BlockItem) Items.CHEST, placeBlock, sl, cCtx, cCtx, rightChest, sp, cStack, () -> {
                        sl.bes.put(cp, new ChestBlockEntity(cp, rightChest));
                        BlockPos.MutableBlockPos mut = new BlockPos.MutableBlockPos(nb.getX(), nb.getY(), nb.getZ());
                        sl.setBlock(mut, leftChest, 2);
                        // Mutate after recording to prove scope copies pos.immutable().
                        mut.set(999, 64, 999);
                        // Second write at nb must not overwrite the original SINGLE snapshot.
                        sl.setBlock(nb, rightChest, 2);
                    }), "i954: chest cancelled");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(cp), "i954: placed chest restored to air");
                    check(!sl.bes.containsKey(cp), "i954: placed chest BE removed");
                    checkEq(singleChest, sl.getBlockState(nb), "i954: neighbor chest restored to SINGLE");
                    check(sl.bes.get(nb) == nbBe, "i954: neighbor chest BE preserved");
                    checkEq(singleChest, blockUpdatePackets(conn.sent).get(nb), "i954: neighbor chest packet sent");
                    checkEq(breaksBefore, breakCount[0], "i954: rollback chest BE removal fired no EV_BLOCK_BREAK");
                }

                // 7. MarrowBlock: onPlace does not double-fire, rollback clears host state, no EV_BLOCK_BREAK.
                {
                    BlockPos mp = new BlockPos(12, 64, 2);
                    sl.blocks.put(mp, Blocks.SHORT_GRASS.defaultBlockState());
                    int placesBefore = placeCount[0];
                    int breaksBefore = breakCount[0];
                    inHook[0] = () -> {
                        rt.setEmittedComparator(0, mp.getX(), mp.getY(), mp.getZ(), 9);
                        rt.setEmittedRedstoneSided(0, mp.getX(), mp.getY(), mp.getZ(), 0x0FL);
                    };
                    ItemStack mStack = new ItemStack(modCubeItem, 5);
                    BlockPlaceContext mCtx = makeCtx(sl, sp, mp, Direction.UP, mStack);
                    check(!simulatePatchedPlace(modCubeItem, placeBlock, sl, mCtx, mCtx, modCube.defaultBlockState(), sp, mStack, null),
                        "i954: MarrowBlock cancelled");
                    inHook[0] = null;
                    checkEq(placesBefore + 1, placeCount[0], "i954: MarrowBlock fired EV_BLOCK_PLACE once (no onPlace dup)");
                    checkEq(breaksBefore, breakCount[0], "i954: MarrowBlock rollback fired no EV_BLOCK_BREAK");
                    checkEq(Blocks.SHORT_GRASS.defaultBlockState(), sl.getBlockState(mp),
                        "i954: MarrowBlock restored to short_grass");
                    checkEq(0, rt.getEmittedComparator(0, mp.getX(), mp.getY(), mp.getZ()),
                        "i954: MarrowBlock rollback clears emitted comparator");
                    checkEq(0L, rt.setEmittedRedstoneSided(0, mp.getX(), mp.getY(), mp.getZ(), 0L),
                        "i954: MarrowBlock rollback clears emitted redstone");
                    checkEq(5, mStack.getCount(), "i954: MarrowBlock stack stays 5");
                }

                // 8. Explicit mod overwrite during on_block_place is preserved and unrelated mod write is not captured.
                {
                    BlockPos p = new BlockPos(14, 64, 2);
                    BlockPos other = new BlockPos(15, 64, 2);
                    sl.blocks.put(p, Blocks.AIR.defaultBlockState());
                    sl.blocks.put(other, Blocks.AIR.defaultBlockState());
                    inHook[0] = () -> {
                        sl.setBlock(p, Blocks.STONE.defaultBlockState(), 3);
                        sl.setBlock(other, Blocks.DIRT.defaultBlockState(), 3);
                    };
                    ItemStack stack = new ItemStack(cobbleItem, 2);
                    BlockPlaceContext ctx = makeCtx(sl, sp, p, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, ctx, ctx, cobble, sp, stack, null),
                        "i954: overwrite+cancel returns false");
                    inHook[0] = null;
                    checkEq(Blocks.STONE.defaultBlockState(), sl.getBlockState(p),
                        "i954: hook's explicit replacement at pos is preserved");
                    checkEq(Blocks.DIRT.defaultBlockState(), sl.getBlockState(other),
                        "i954: hook's write at other pos is not rolled back");
                    checkEq(2, stack.getCount(), "i954: overwrite+cancel preserves stack");
                }

                // 9. Vanilla SignBlock & MarrowStandingSignBlock: skip openTextEdit on cancel, open on allow.
                {
                    BlockPos sp1 = new BlockPos(0, 64, 3);
                    BlockState oakSign = Blocks.OAK_SIGN.defaultBlockState();
                    sl.blocks.put(sp1, Blocks.AIR.defaultBlockState());
                    conn.sent.clear();
                    ItemStack sStack = new ItemStack(Items.OAK_SIGN, 1);
                    BlockPlaceContext sCtx = makeCtx(sl, sp, sp1, Direction.UP, sStack);
                    java.util.function.Consumer<BlockPos> putSignBe = bp -> {
                        SignBlockEntity sbe = new SignBlockEntity(bp, oakSign);
                        sbe.setLevel(sl);
                        sl.bes.put(bp, sbe);
                    };
                    check(!simulatePatchedPlace((BlockItem) Items.OAK_SIGN, placeBlock, sl, sCtx, sCtx, oakSign, sp, sStack,
                        () -> putSignBe.accept(sp1)), "i954: vanilla sign cancelled");
                    check(!hasSignEditorPacket(conn.sent), "i954: cancelled vanilla sign skips openTextEdit");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(sp1), "i954: vanilla sign restored to air");

                    BlockPos sp2 = new BlockPos(1, 64, 3);
                    BlockState mSign = modSign.defaultBlockState();
                    sl.blocks.put(sp2, Blocks.AIR.defaultBlockState());
                    conn.sent.clear();
                    ItemStack msStack = new ItemStack(modSignItem, 1);
                    BlockPlaceContext msCtx = makeCtx(sl, sp, sp2, Direction.UP, msStack);
                    check(!simulatePatchedPlace(modSignItem, placeBlock, sl, msCtx, msCtx, mSign, sp, msStack,
                        () -> putSignBe.accept(sp2)), "i954: mod sign cancelled");
                    check(!hasSignEditorPacket(conn.sent), "i954: cancelled mod sign skips openTextEdit");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(sp2), "i954: mod sign restored to air");

                    placeRc[0] = 0;
                    conn.sent.clear();
                    check(simulatePatchedPlace((BlockItem) Items.OAK_SIGN, placeBlock, sl, sCtx, sCtx, oakSign, sp, sStack,
                        () -> putSignBe.accept(sp1)), "i954: allowed vanilla sign succeeds");
                    check(hasSignEditorPacket(conn.sent), "i954: allowed vanilla sign opens editor");
                    checkEq(0, sStack.getCount(), "i954: allowed vanilla sign consumes stack");

                    conn.sent.clear();
                    check(simulatePatchedPlace(modSignItem, placeBlock, sl, msCtx, msCtx, mSign, sp, msStack,
                        () -> putSignBe.accept(sp2)), "i954: allowed mod sign succeeds");
                    check(hasSignEditorPacket(conn.sent), "i954: allowed mod sign opens editor");
                    checkEq(0, msStack.getCount(), "i954: allowed mod sign consumes stack");
                    placeRc[0] = HostAbi.OUT_CANCEL_EVENT;
                }

                // 10. Shifted placeCtx (scaffolding-style), distinct open containerMenu, null connection, null placer.
                {
                    BlockPos clicked = new BlockPos(0, 64, 4);
                    BlockPos shifted = new BlockPos(0, 70, 4);
                    sl.blocks.put(clicked, Blocks.SCAFFOLDING.defaultBlockState());
                    sl.blocks.put(shifted, Blocks.AIR.defaultBlockState());
                    InventoryMenu otherMenu = new InventoryMenu(inv, false, sp);
                    RecordingSync otherSync = new RecordingSync();
                    otherMenu.setSynchronizer(otherSync);
                    otherSync.initialCount = 0;
                    sp.containerMenu = otherMenu;
                    invSync.initialCount = 0;
                    conn.sent.clear();
                    ItemStack stack = new ItemStack(cobbleItem, 3);
                    BlockPlaceContext origCtx = makeCtx(sl, sp, clicked, Direction.UP, stack);
                    BlockPlaceContext updCtx = makeCtx(sl, sp, shifted, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, origCtx, updCtx, cobble, sp, stack, null),
                        "i954: shifted place cancelled");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(shifted), "i954: shifted pos restored");
                    Map<BlockPos, BlockState> pkts = blockUpdatePackets(conn.sent);
                    checkEq(Blocks.AIR.defaultBlockState(), pkts.get(shifted), "i954: shifted pos packet sent");
                    checkEq(Blocks.SCAFFOLDING.defaultBlockState(), pkts.get(clicked), "i954: clicked pos packet sent");
                    checkEq(1, invSync.initialCount, "i954: inventoryMenu resynced");
                    checkEq(1, otherSync.initialCount, "i954: distinct containerMenu resynced");
                    sp.containerMenu = invMenu;

                    sp.connection = null;
                    invSync.initialCount = 0;
                    BlockPos ncPos = new BlockPos(1, 64, 4);
                    BlockPlaceContext ncCtx = makeCtx(sl, sp, ncPos, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, ncCtx, ncCtx, cobble, sp, stack, null),
                        "i954: null connection cancels safely");
                    checkEq(0, invSync.initialCount, "i954: null connection skips sendAllDataToRemote");
                    sp.connection = conn;

                    BlockPos npPos = new BlockPos(2, 64, 4);
                    BlockPlaceContext npCtx = makeCtx(sl, null, npPos, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, npCtx, npCtx, cobble, null, stack, null),
                        "i954: null placer (dispenser) cancels safely");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(npPos), "i954: dispenser pos restored");
                    checkEq(3, stack.getCount(), "i954: dispenser stack preserved");
                }

                // 11. Negative native trap code (-1) and allowed (0) do NOT cancel; nested early return preserves outer scope.
                {
                    placeRc[0] = -1;
                    BlockPos tp = new BlockPos(3, 64, 4);
                    ItemStack stack = new ItemStack(cobbleItem, 5);
                    BlockPlaceContext ctx = makeCtx(sl, sp, tp, Direction.UP, stack);
                    check(simulatePatchedPlace(cobbleItem, placeBlock, sl, ctx, ctx, cobble, sp, stack, null),
                        "i954: negative trap -1 does not cancel placement");
                    checkEq(cobble, sl.getBlockState(tp), "i954: block stays on trap -1");
                    checkEq(4, stack.getCount(), "i954: stack consumed on trap -1");

                    placeRc[0] = HostAbi.OUT_CANCEL_EVENT;
                    BlockPos op = new BlockPos(4, 64, 4);
                    BlockPlaceContext oCtx = makeCtx(sl, sp, op, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, oCtx, oCtx, cobble, sp, stack, () -> {
                        // Nested early return (enter + exit without beforePlaceBlock) must keep outer scope alive.
                        Mc264Adapter.onEnterBlockItemPlace();
                        Mc264Adapter.onExitBlockItemPlace();
                        check(Mc264Adapter.isCapturingBlockItemPlace(), "i954: nested early return keeps outer capture");
                    }), "i954: outer placement still cancelled after nested early return");
                    checkEq(Blocks.AIR.defaultBlockState(), sl.getBlockState(op), "i954: outer pos restored");
                    check(!Mc264Adapter.isCapturingBlockItemPlace(), "i954: outer capture closed");
                    check(!Mc264Adapter.isCurrentBlockItemPlaceCancelled(), "i954: no stale cancel latch");
                }

                // 12. placeBlock returning false (identical state) and direct setPlacedBy leave no leaked state.
                {
                    BlockPos same = new BlockPos(5, 64, 4);
                    sl.blocks.put(same, cobble);
                    ItemStack stack = new ItemStack(cobbleItem, 2);
                    BlockPlaceContext ctx = makeCtx(sl, sp, same, Direction.UP, stack);
                    check(!simulatePatchedPlace(cobbleItem, placeBlock, sl, ctx, ctx, cobble, sp, stack, null),
                        "i954: placeBlock=false returns false");
                    check(!Mc264Adapter.isCapturingBlockItemPlace(), "i954: placeBlock=false closes capture");

                    // Direct setPlacedBy outside BlockItem.place does not leak a cancel latch.
                    modCube.setPlacedBy(sl, new BlockPos(6, 64, 4), modCube.defaultBlockState(), sp, stack);
                    check(!Mc264Adapter.isCurrentBlockItemPlaceCancelled(), "i954: direct setPlacedBy leaves no latch");
                }

                checkEq(0, breakCount[0], "i954: zero spurious EV_BLOCK_BREAK across all rollbacks");
            } finally {
                adapter.uninstall();
                rt.shutdown();
            }
        }

        private record CapturedBev(
            int kind, int face, int slot, int aux, int flags,
            int dim, int x, int y, int z,
            int defId, int stateId, long blockHash, long entityId
        ) {}

        private static Explosion stubExplosion(ServerLevel sl, Entity direct, LivingEntity indirect) {
            return new Explosion() {
                @Override public ServerLevel level() { return sl; }
                @Override public BlockInteraction getBlockInteraction() { return BlockInteraction.TRIGGER_BLOCK; }
                @Override public LivingEntity getIndirectSourceEntity() { return indirect; }
                @Override public Entity getDirectSourceEntity() { return direct; }
                @Override public float radius() { return 1.2f; }
                @Override public Vec3 center() { return Vec3.ZERO; }
                @Override public boolean canTriggerBlocks() { return true; }
                @Override public boolean shouldAffectBlocklikeEntities() { return false; }
            };
        }

        private static final class HookedDoorBlock extends DoorBlock {
            HookedDoorBlock(BlockSetType setType, BlockBehaviour.Properties props) {
                super(setType, props);
            }

            @Override
            public void setOpen(Entity entity, Level level, BlockState state, BlockPos pos, boolean open) {
                if (!state.is(this) || state.getValue(OPEN).booleanValue() == open) {
                    return;
                }
                level.setBlock(pos, state.setValue(OPEN, open), 10);
                Mc264BlockLifecycle.onDoorSetOpen(entity, level, state, pos);
            }
        }

        private static void testIssue1089BevOpenChanged() throws Exception {
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            Mc264BlockLifecycle.reset();
            StubPlaceBackend be = new StubPlaceBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createTempDirectory("mc264-i1089"),
                HostAbi.MC_26_4_1, true, false, true
            );
            Mc264Adapter adapter = new Mc264Adapter(rt);
            adapter.install();
            try {
                check(rt.init(0L), "i1089: runtime init");
                OffHeapRegion frame = rt.hostFrame();
                Field capsOffF = HostCoreRuntime.class.getDeclaredField("HF_ACTIVE_CAPS_MASK");
                capsOffF.setAccessible(true);
                long capsOff = ((Number) capsOffF.get(null)).longValue();
                frame.putInt(capsOff, (int) HostAbi.CAP_WORLD_READ);

                Field ciqField = Mc264Adapter.class.getDeclaredField("chunkIngestQueue");
                ciqField.setAccessible(true);
                ChunkIngestQueue ciq = (ChunkIngestQueue) ciqField.get(adapter);
                OffHeapRegion ciqRing = rt.initChunkIngestRing(65536L);
                Runnable resetLoadedCol = () -> {
                    ciq.reset();
                    ciq.enqueueColumnLoad(0, 0, 0, 0, 8);
                    ciq.drainFlagged(ciqRing, 16, 32, List.of(),
                        (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.WRITTEN);
                };
                resetLoadedCol.run();

                DedicatedServer srv = allocUnsafe(unsafe, DedicatedServer.class);
                setField(srv, MinecraftServer.class, "serverThread", Thread.currentThread());

                MapServerLevel sl = allocUnsafe(unsafe, MapServerLevel.class);
                setField(sl, Level.class, "isClientSide", false);
                setField(sl, Level.class, "random", RandomSource.create(1089L));
                setField(sl, Level.class, "dimension", Level.OVERWORLD);
                sl.srv = srv;
                sl.blocks = new HashMap<>();
                sl.bes = new HashMap<>();
                sl.setFlags = new ArrayList<>();
                sl.setPositions = new ArrayList<>();
                sl.signals = new HashMap<>();
                sl.gameTime = 100L;

                RecordingLevel clientLvl = allocUnsafe(unsafe, RecordingLevel.class);
                setField(clientLvl, Level.class, "isClientSide", true);
                setField(clientLvl, Level.class, "random", RandomSource.create(2L));
                setField(clientLvl, Level.class, "dimension", Level.OVERWORLD);
                setField(clientLvl, RecordingLevel.class, "placedPos", new ArrayList<>());
                setField(clientLvl, RecordingLevel.class, "placedState", new ArrayList<>());
                setField(clientLvl, RecordingLevel.class, "placedFlags", new ArrayList<>());

                MarrowEntity mob = new MarrowEntity(EntityTypes.PIG, clientLvl, 1089, 0L, List.of(), false);
                setField(mob, Entity.class, "id", 77);
                setField(mob, Entity.class, "level", sl);
                MarrowEntity proj = new MarrowEntity(EntityTypes.PIG, clientLvl, 1090, 0L, List.of(), false);
                setField(proj, Entity.class, "id", 88);
                setField(proj, Entity.class, "level", sl);

                List<CapturedBev> events = new ArrayList<>();
                List<String> order = new ArrayList<>();
                List<Integer> flushedSections = new ArrayList<>();
                Runnable[] insideDispatch = new Runnable[1];
                rt.setBlockEventMirrorFlusher((kind, dim, pos64) -> {
                    order.add("flush:" + kind);
                    int sx = WorldEventGate.unpackX(pos64) >> 4;
                    int sy = WorldEventGate.unpackY(pos64) >> 4;
                    int sz = WorldEventGate.unpackZ(pos64) >> 4;
                    ciq.flushSectionAndPriorityNow(ciqRing, dim, sx, sy, sz, 16,
                        (r, d, rx, ry, rz, gen, pe, extra) -> {
                            flushedSections.add(ry);
                            return ChunkIngestQueue.WriteOutcome.WRITTEN;
                        });
                });
                final long bevHook = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_BLOCK_EVENT;
                be.onDispatch = hb -> {
                    if (hb == bevHook) {
                        order.add("dispatch");
                        OffHeapRegion reg = be.blockEventRegion;
                        check(reg != null, "i1089: BEV1 mailbox published");
                        long b = 8L;
                        events.add(new CapturedBev(
                            reg.getByte(b) & 0xFF,
                            reg.getByte(b + 1L) & 0xFF,
                            reg.getByte(b + 2L) & 0xFF,
                            reg.getByte(b + 3L) & 0xFF,
                            reg.getIntLE(b + 4L),
                            reg.getIntLE(b + 8L),
                            reg.getIntLE(b + 12L),
                            reg.getIntLE(b + 16L),
                            reg.getIntLE(b + 20L),
                            reg.getIntLE(b + 36L),
                            reg.getIntLE(b + 40L),
                            reg.getLongLE(b + 48L),
                            reg.getLongLE(b + 56L)
                        ));
                        if (insideDispatch[0] != null) {
                            insideDispatch[0].run();
                        }
                    }
                    return 0;
                };

                BlockState oakLowClosed = Blocks.OAK_DOOR.defaultBlockState()
                    .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                    .setValue(DoorBlock.FACING, Direction.EAST)
                    .setValue(DoorBlock.OPEN, false)
                    .setValue(DoorBlock.POWERED, false);
                BlockState oakLowOpenPow = oakLowClosed.setValue(DoorBlock.OPEN, true).setValue(DoorBlock.POWERED, true);
                BlockState oakUpClosed = oakLowClosed.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
                BlockState oakUpOpenPow = oakLowOpenPow.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
                BlockPos dLow = new BlockPos(2, 63, 3);
                BlockPos dUp = new BlockPos(2, 64, 3);

                // 1. Unsubscribed (0, then EXT_HOOK_ACTIVE_BIT only): setBlock succeeds, zero events/dirty.
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                rt.syncHooksMask();
                sl.blocks.put(dLow, oakLowClosed);
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dLow, oakLowOpenPow, 2), "i1089: unsub setBlock");
                checkEq(0, events.size(), "i1089: zero events when mask=0");
                check(!ciq.hasPendingSectionOrPriority(0, 0, 3, 0), "i1089: no dirty section when mask=0");

                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dLow, oakLowClosed, 2), "i1089: ext-only setBlock");
                checkEq(0, events.size(), "i1089: zero events without BLOCK_EVENT_ACTIVE_BIT");
                check(!ciq.hasPendingSectionOrPriority(0, 0, 3, 0), "i1089: no dirty section without BLOCK_EVENT_ACTIVE_BIT");

                // Subscribe to .BlockEvent.
                long subMask = HostCoreRuntime.EXT_HOOK_ACTIVE_BIT | HostCoreRuntime.BLOCK_EVENT_ACTIVE_BIT;
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, subMask);
                rt.syncHooksMask();

                // 2. Client-side level is a no-op for BEV_OPEN_CHANGED.
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(clientLvl, dLow, oakLowOpenPow, 2), "i1089: client setBlock");
                Mc264BlockLifecycle.onDoorSetOpen(mob, clientLvl, oakLowClosed, dLow);
                checkEq(0, events.size(), "i1089: zero events on client level");

                // 3. DoorBlock redstone open across y=63/64 section boundary; signal is max of both halves.
                sl.blocks.put(dLow, oakLowClosed);
                sl.blocks.put(dUp, oakUpClosed);
                sl.signals.put(dLow, 0);
                sl.signals.put(dUp, 11);
                resetLoadedCol.run();
                order.clear();
                flushedSections.clear();
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dLow, oakLowOpenPow, 2), "i1089: door lower open");
                checkEq(1, events.size(), "i1089: one event for door lower open");
                checkEq(List.of("flush:14", "dispatch"), order, "i1089: flush before dispatch");
                check(flushedSections.contains(3) && flushedSections.contains(4),
                    "i1089: both y=63 (sy=3) and y=64 (sy=4) sections flushed, got " + flushedSections);
                CapturedBev e0 = events.get(0);
                checkEq(HostCallCodec.BEV_OPEN_CHANGED, e0.kind(), "i1089: kind");
                checkEq(Direction.EAST.get3DDataValue(), e0.face(), "i1089: face");
                checkEq(11, e0.slot(), "i1089: signal max of both halves");
                checkEq(HostCallCodec.OPEN_CAUSE_REDSTONE, e0.aux(), "i1089: cause redstone");
                checkEq(HostCallCodec.BEV_FLAG_OPEN, e0.flags(), "i1089: BEV_FLAG_OPEN set");
                checkEq(2, e0.x(), "i1089: x");
                checkEq(63, e0.y(), "i1089: y");
                checkEq(3, e0.z(), "i1089: z");
                checkEq(0, e0.defId(), "i1089: vanilla defId=0");
                checkEq(Block.getId(oakLowOpenPow), e0.stateId(), "i1089: new stateId");
                checkEq(Xxh64.hash("minecraft:oak_door"), e0.blockHash(), "i1089: oak_door hash");
                checkEq(0L, e0.entityId(), "i1089: redstone entityId=0");

                // 4. Same-tick upper half redstone transition is deduplicated; 0-tick close emits; next tick upper emits.
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dUp, oakUpOpenPow, 2), "i1089: door upper setBlock");
                checkEq(1, events.size(), "i1089: upper half duplicate suppressed in same tick");

                sl.signals.put(dUp, 0);
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dLow, oakLowClosed, 2), "i1089: 0-tick close");
                checkEq(2, events.size(), "i1089: 0-tick close emits");
                checkEq(0, events.get(1).slot(), "i1089: close signal=0");
                checkEq(0, events.get(1).flags() & HostCallCodec.BEV_FLAG_OPEN, "i1089: BEV_FLAG_OPEN clear on close");

                sl.gameTime = 101L;
                sl.blocks.put(dUp, oakUpClosed);
                sl.signals.put(dUp, 7);
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dUp, oakUpOpenPow, 2), "i1089: next tick upper open");
                checkEq(3, events.size(), "i1089: next tick upper open emits");
                checkEq(64, events.get(2).y(), "i1089: upper pos reported");
                checkEq(7, events.get(2).slot(), "i1089: upper signal=7");

                // reset() clears dedup ring.
                Mc264BlockLifecycle.reset();
                sl.blocks.put(dLow, oakLowClosed);
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dLow, oakLowOpenPow, 2), "i1089: post-reset lower open");
                checkEq(4, events.size(), "i1089: reset clears door dedup ring");

                // 5. POWERED-only change (OPEN unchanged) emits nothing.
                BlockState oakLowOpenUnpow = oakLowClosed.setValue(DoorBlock.OPEN, true).setValue(DoorBlock.POWERED, false);
                sl.blocks.put(dLow, oakLowOpenUnpow);
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, dLow, oakLowOpenPow, 2), "i1089: powered-only setBlock");
                checkEq(4, events.size(), "i1089: powered-only change does not emit");

                // 6. TrapDoorBlock & FenceGateBlock redstone open/close.
                BlockPos tdPos = new BlockPos(4, 64, 3);
                BlockState tdClosed = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, false);
                BlockState tdOpen = tdClosed.setValue(TrapDoorBlock.OPEN, true).setValue(TrapDoorBlock.POWERED, true);
                sl.blocks.put(tdPos, tdClosed);
                sl.signals.put(tdPos, 15);
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, tdPos, tdOpen, 2), "i1089: trapdoor open");
                checkEq(5, events.size(), "i1089: trapdoor open event");
                checkEq(Xxh64.hash("minecraft:oak_trapdoor"), events.get(4).blockHash(), "i1089: trapdoor hash");
                checkEq(15, events.get(4).slot(), "i1089: trapdoor signal=15");
                // Trapdoor already open, only POWERED flips -> no event.
                sl.blocks.put(tdPos, tdClosed.setValue(TrapDoorBlock.OPEN, true));
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, tdPos, tdOpen, 2), "i1089: trapdoor pow-only");
                checkEq(5, events.size(), "i1089: trapdoor pow-only skipped");

                BlockPos fgPos = new BlockPos(5, 64, 3);
                BlockState fgClosed = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false);
                BlockState fgOpen = fgClosed.setValue(FenceGateBlock.OPEN, true).setValue(FenceGateBlock.POWERED, true);
                sl.blocks.put(fgPos, fgClosed);
                sl.signals.put(fgPos, 3);
                check(Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, fgPos, fgOpen, 2), "i1089: fence gate open");
                checkEq(6, events.size(), "i1089: fence gate open event");
                checkEq(Xxh64.hash("minecraft:oak_fence_gate"), events.get(5).blockHash(), "i1089: fence gate hash");
                checkEq(3, events.get(5).slot(), "i1089: fence gate signal=3");

                // 7. DoorBlock.setOpen by entity (mob) and null entity.
                sl.blocks.put(dLow, oakLowOpenUnpow);
                Mc264BlockLifecycle.onDoorSetOpen(mob, sl, oakLowClosed, dLow);
                checkEq(7, events.size(), "i1089: entity open event");
                CapturedBev eMob = events.get(6);
                checkEq(HostCallCodec.OPEN_CAUSE_ENTITY, eMob.aux(), "i1089: cause entity");
                checkEq(0, eMob.slot(), "i1089: entity signal=0");
                checkEq(Mc264Adapter.liveEntityId(77), eMob.entityId(), "i1089: mob entityId");
                check((eMob.flags() & (HostCallCodec.BEV_FLAG_LIVING | HostCallCodec.BEV_FLAG_OPEN))
                        == (HostCallCodec.BEV_FLAG_LIVING | HostCallCodec.BEV_FLAG_OPEN),
                    "i1089: mob flags include LIVING|OPEN");

                sl.blocks.put(dLow, oakLowClosed);
                Mc264BlockLifecycle.onDoorSetOpen(null, sl, oakLowOpenUnpow, dLow);
                checkEq(8, events.size(), "i1089: null-entity close event");
                checkEq(HostCallCodec.OPEN_CAUSE_ENTITY, events.get(7).aux(), "i1089: null-entity cause");
                checkEq(0L, events.get(7).entityId(), "i1089: null-entity id=0");

                // 8. Explosion (wind charge) on DoorBlock, TrapDoorBlock, and FenceGateBlock.
                HookedDoorBlock hookedDoor = new HookedDoorBlock(BlockSetType.STONE, props("i1089_hooked_door"));
                Registry.register(BuiltInRegistries.BLOCK, Identifier.parse("dh:i1089_hooked_door"), hookedDoor);
                BlockPos hdPos = new BlockPos(6, 64, 3);
                BlockState hdClosed = hookedDoor.defaultBlockState().setValue(DoorBlock.OPEN, false);
                sl.blocks.put(hdPos, hdClosed);
                Mc264BlockLifecycle.onDoorExplosionSetOpen(
                    hookedDoor, null, sl, hdClosed, hdPos, true, stubExplosion(sl, proj, mob));
                checkEq(9, events.size(), "i1089: door explosion emits once");
                checkEq(HostCallCodec.OPEN_CAUSE_EXPLOSION, events.get(8).aux(), "i1089: door explosion cause");
                checkEq(Mc264Adapter.liveEntityId(77), events.get(8).entityId(), "i1089: prefers indirect entity");

                // Direct entity fallback when indirect is null; no leaked explosion on subsequent setOpen.
                sl.blocks.put(tdPos, tdClosed);
                Mc264BlockLifecycle.onExplosionOpenChanged(tdOpen, sl, tdPos, stubExplosion(sl, proj, null));
                checkEq(10, events.size(), "i1089: trapdoor explosion emits");
                checkEq(HostCallCodec.OPEN_CAUSE_EXPLOSION, events.get(9).aux(), "i1089: trapdoor explosion cause");
                checkEq(Mc264Adapter.liveEntityId(88), events.get(9).entityId(), "i1089: direct entity fallback");

                sl.blocks.put(fgPos, fgClosed);
                Mc264BlockLifecycle.onExplosionOpenChanged(fgOpen, sl, fgPos, stubExplosion(sl, null, null));
                checkEq(11, events.size(), "i1089: fence gate explosion emits");
                checkEq(0L, events.get(10).entityId(), "i1089: null explosion entity=0");

                sl.blocks.put(dLow, oakLowOpenUnpow);
                Mc264BlockLifecycle.onDoorSetOpen(null, sl, oakLowClosed, dLow);
                checkEq(12, events.size(), "i1089: post-explosion setOpen emits");
                checkEq(HostCallCodec.OPEN_CAUSE_ENTITY, events.get(11).aux(), "i1089: no leaked explosion scope");

                // 9. MarrowBlockBases subclasses report their 0-based defId and registered block hash.
                MarrowBlockBases.MarrowDoorBlock mDoor =
                    new MarrowBlockBases.MarrowDoorBlock(21, BlockSetType.STONE, props("i1089_door"), rt, null);
                MarrowBlockBases.MarrowTrapDoorBlock mTrap =
                    new MarrowBlockBases.MarrowTrapDoorBlock(22, BlockSetType.STONE, props("i1089_trap"), rt, null);
                MarrowBlockBases.MarrowFenceGateBlock mGate =
                    new MarrowBlockBases.MarrowFenceGateBlock(23, WoodType.OAK, props("i1089_gate"), rt, null);
                Registry.register(BuiltInRegistries.BLOCK, Identifier.parse("dh:i1089_door"), mDoor);
                Registry.register(BuiltInRegistries.BLOCK, Identifier.parse("dh:i1089_trap"), mTrap);
                Registry.register(BuiltInRegistries.BLOCK, Identifier.parse("dh:i1089_gate"), mGate);
                for (BlockState st : mDoor.getStateDefinition().getPossibleStates()) Block.BLOCK_STATE_REGISTRY.add(st);
                for (BlockState st : mTrap.getStateDefinition().getPossibleStates()) Block.BLOCK_STATE_REGISTRY.add(st);
                for (BlockState st : mGate.getStateDefinition().getPossibleStates()) Block.BLOCK_STATE_REGISTRY.add(st);

                BlockPos mp = new BlockPos(7, 64, 3);
                sl.blocks.put(mp, mDoor.defaultBlockState().setValue(DoorBlock.OPEN, false));
                Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, mp, mDoor.defaultBlockState().setValue(DoorBlock.OPEN, true), 2);
                checkEq(21, events.get(12).defId(), "i1089: MarrowDoorBlock defId");
                checkEq(Xxh64.hash("dh:i1089_door"), events.get(12).blockHash(), "i1089: MarrowDoorBlock hash");

                sl.blocks.put(mp, mTrap.defaultBlockState().setValue(TrapDoorBlock.OPEN, false));
                Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, mp, mTrap.defaultBlockState().setValue(TrapDoorBlock.OPEN, true), 2);
                checkEq(22, events.get(13).defId(), "i1089: MarrowTrapDoorBlock defId");
                checkEq(Xxh64.hash("dh:i1089_trap"), events.get(13).blockHash(), "i1089: MarrowTrapDoorBlock hash");

                sl.blocks.put(mp, mGate.defaultBlockState().setValue(FenceGateBlock.OPEN, false));
                Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, mp, mGate.defaultBlockState().setValue(FenceGateBlock.OPEN, true), 2);
                checkEq(23, events.get(14).defId(), "i1089: MarrowFenceGateBlock defId");
                checkEq(Xxh64.hash("dh:i1089_gate"), events.get(14).blockHash(), "i1089: MarrowFenceGateBlock hash");

                // 10. Re-entrant deferred chain inside on_block_event is capped cleanly and resets afterward.
                events.clear();
                BlockPos loopPos = new BlockPos(8, 64, 3);
                sl.blocks.put(loopPos, tdClosed);
                boolean[] nextOpen = new boolean[] { false };
                insideDispatch[0] = () -> {
                    BlockState target = nextOpen[0] ? tdOpen : tdClosed;
                    nextOpen[0] = !nextOpen[0];
                    Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, loopPos, target, 2);
                };
                Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, loopPos, tdOpen, 2);
                insideDispatch[0] = null;
                checkEq(1 + Mc264BlockLifecycle.MAX_OPEN_CHANGED_CHAIN, events.size(),
                    "i1089: re-entrant chain capped at 1 + MAX_OPEN_CHANGED_CHAIN");

                // Subsequent normal transition still emits after guard resets.
                events.clear();
                sl.blocks.put(loopPos, tdClosed);
                Mc264BlockLifecycle.onRedstoneOpenSetBlock(sl, loopPos, tdOpen, 2);
                checkEq(1, events.size(), "i1089: guard resets after capped chain");
            } finally {
                Mc264BlockLifecycle.reset();
                adapter.uninstall();
                rt.shutdown();
            }
        }

        private static net.minecraft.world.InteractionResult simulatePatchedUseItemOn(
            ServerPlayer sp,
            ServerLevel sl,
            ItemStack stack,
            InteractionHand hand,
            BlockHitResult hit,
            GameType gameType
        ) {
            net.minecraft.world.InteractionResult head = Mc264Adapter.onBeforeUseItemOn(sp, sl, stack, hand, hit, gameType);
            if (head != null) {
                return head;
            }
            try {
                BlockState state = sl.getBlockState(hit.getBlockPos());
                if (gameType == GameType.SPECTATOR) {
                    return net.minecraft.world.InteractionResult.PASS;
                }
                boolean hasItem = !sp.getMainHandItem().isEmpty() || !sp.getOffhandItem().isEmpty();
                if (!(sp.isSecondaryUseActive() && hasItem)) {
                    net.minecraft.world.InteractionResult r1 = Mc264Adapter.onBlockStateUseItemOn(
                        state, sp.getItemInHand(hand), sl, sp, hand, hit
                    );
                    if (r1.consumesAction()) {
                        return r1;
                    }
                    if (r1 instanceof net.minecraft.world.InteractionResult.TryEmptyHandInteraction
                        && hand == InteractionHand.MAIN_HAND) {
                        net.minecraft.world.InteractionResult r2 = Mc264Adapter.onBlockStateUseWithoutItem(
                            state, sl, sp, hit, stack
                        );
                        if (r2.consumesAction()) {
                            return r2;
                        }
                    }
                }
                return net.minecraft.world.InteractionResult.PASS;
            } finally {
                Mc264Adapter.onAfterUseItemOn();
            }
        }

        private static void testIssue1091BlockInteractCommitted() throws Exception {
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            StubPlaceBackend be = new StubPlaceBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createTempDirectory("mc264-i1091"),
                HostAbi.MC_26_4_1, true, false, true
            );
            Mc264Adapter adapter = new Mc264Adapter(rt);
            adapter.install();
            try {
                check(rt.init(0L), "i1091: runtime init");
                OffHeapRegion frame = rt.hostFrame();
                Field capsOffF = HostCoreRuntime.class.getDeclaredField("HF_ACTIVE_CAPS_MASK");
                capsOffF.setAccessible(true);
                long capsOff = ((Number) capsOffF.get(null)).longValue();
                final long bicWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG
                    | HostCoreRuntime.EXT_HOOK_ID_BLOCK_INTERACT_COMMITTED;

                Field ciqField = Mc264Adapter.class.getDeclaredField("chunkIngestQueue");
                ciqField.setAccessible(true);
                ChunkIngestQueue ciq = (ChunkIngestQueue) ciqField.get(adapter);
                OffHeapRegion ciqRing = rt.initChunkIngestRing(65536L);
                Runnable resetLoadedCol = () -> {
                    ciq.reset();
                    ciq.enqueueColumnLoad(0, 0, 0, 0, 8);
                    ciq.drainFlagged(ciqRing, 16, 32, List.of(),
                        (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.WRITTEN);
                };
                resetLoadedCol.run();

                DedicatedServer srv = allocUnsafe(unsafe, DedicatedServer.class);
                setField(srv, MinecraftServer.class, "serverThread", Thread.currentThread());

                MapServerLevel sl = allocUnsafe(unsafe, MapServerLevel.class);
                setField(sl, Level.class, "isClientSide", false);
                setField(sl, Level.class, "random", RandomSource.create(1091L));
                setField(sl, Level.class, "dimension", Level.OVERWORLD);
                sl.srv = srv;
                sl.blocks = new HashMap<>();
                sl.bes = new HashMap<>();
                sl.setFlags = new ArrayList<>();
                sl.setPositions = new ArrayList<>();
                sl.gameTime = 100L;

                ClientLevel dummyClient = allocUnsafe(unsafe, RecordingLevel.class);
                setField(dummyClient, Level.class, "isClientSide", true);
                setField(dummyClient, Level.class, "random", RandomSource.create(2L));
                setField(dummyClient, Level.class, "dimension", Level.OVERWORLD);
                MarrowEntity dataSrc = new MarrowEntity(EntityTypes.PIG, dummyClient, 1091, 0L, List.of(), false);

                Class<?> synthCls;
                try {
                    synthCls = Class.forName("com.marrow.mc264.MarrowSyntheticPlayer", false,
                        Mc264FakePlayer.class.getClassLoader());
                } catch (ClassNotFoundException e) {
                    synthCls = java.lang.invoke.MethodHandles.lookup()
                        .defineClass(Mc264FakePlayer.buildSyntheticPlayerClassBytes());
                }
                ServerPlayer sp = (ServerPlayer) allocUnsafe(unsafe, synthCls);
                EntityEquipment eq = new PlayerEquipment(sp);
                Inventory inv = new Inventory(sp, eq);
                inv.setSelectedSlot(0);
                InventoryMenu invMenu = new InventoryMenu(inv, false, sp);
                setField(sp, Entity.class, "id", 77);
                setField(sp, Entity.class, "uuid", new UUID(0L, 77L));
                setField(sp, Entity.class, "type", EntityTypes.PLAYER);
                setField(sp, Entity.class, "level", sl);
                setField(sp, Entity.class, "position", new Vec3(0.5, 64.0, 0.5));
                setField(sp, Entity.class, "blockPosition", new BlockPos(0, 64, 0));
                setField(sp, Entity.class, "entityData", dataSrc.getEntityData());
                setField(sp, Entity.class, "firstTick", true);
                setField(sp, LivingEntity.class, "equipment", eq);
                setField(sp, LivingEntity.class, "useItem", ItemStack.EMPTY);
                setField(sp, Player.class, "inventory", inv);
                setField(sp, Player.class, "cooldowns", new ItemCooldowns());
                Abilities abilities = new Abilities();
                setField(sp, Player.class, "abilities", abilities);
                setField(sp, Player.class, "inventoryMenu", invMenu);
                setField(sp, Player.class, "containerMenu", invMenu);
                ServerPlayerGameMode gm = new ServerPlayerGameMode(sp);
                setField(gm, ServerPlayerGameMode.class, "gameModeForPlayer", GameType.SURVIVAL);
                setField(sp, ServerPlayer.class, "gameMode", gm);
                RecordingConnection conn = allocUnsafe(unsafe, RecordingConnection.class);
                conn.sent = new ArrayList<>();
                sp.connection = conn;

                // Track mirror flush and whether the clicked section was already marked dirty.
                final int[] flushCalls = new int[1];
                final boolean[] dirtyAtFlush = new boolean[1];
                rt.setBlockEventMirrorFlusher((kind, dim, pos64) -> {
                    flushCalls[0]++;
                    dirtyAtFlush[0] = ciq.hasPendingSectionOrPriority(
                        dim,
                        WorldEventGate.unpackX(pos64) >> 4,
                        WorldEventGate.unpackY(pos64) >> 4,
                        WorldEventGate.unpackZ(pos64) >> 4
                    );
                });

                final boolean[] cancelPre = new boolean[1];
                final int[] preCount = new int[1];
                final int[] bicCount = new int[1];
                final int[] lastBicFlags = new int[1];
                final int[] lastBicDefId = new int[1];
                final long[] lastBicBlockHash = new long[1];
                final long[] lastBicItemHash = new long[1];
                final BlockState[] stateAtBic = new BlockState[1];
                final BlockPos[] watchPos = new BlockPos[1];
                long base = HostAbi.HF_COMBAT_LOOT_MAILBOX;

                be.onDispatch = hb -> {
                    if (hb == HostAbi.HOOK_BLOCK_INTERACT) {
                        preCount[0]++;
                        return cancelPre[0] ? HostAbi.OUT_CANCEL_EVENT : 0;
                    }
                    if (hb == bicWord) {
                        bicCount[0]++;
                        checkEq(HostCoreRuntime.BLOCK_INTERACT_COMMITTED_MAGIC, frame.getInt(base), "i1091: MBI1 magic");
                        lastBicFlags[0] = frame.getInt(base + 8L);
                        lastBicDefId[0] = frame.getInt(base + 32L);
                        lastBicBlockHash[0] = frame.getLong(base + 40L);
                        lastBicItemHash[0] = frame.getLong(base + 48L);
                        if (watchPos[0] != null) {
                            stateAtBic[0] = sl.getBlockState(watchPos[0]);
                        }
                        // Return cancel bits to verify they are ignored on committed dispatch.
                        return HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT;
                    }
                    return 0;
                };

                // 1. Unsubscribed (no EXT_HOOK_ACTIVE_BIT): door opens, zero committed dispatch, zero dirty mark.
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_BLOCK_INTERACT);
                frame.putInt(capsOff, (int) HostAbi.CAP_WORLD_READ);
                rt.syncHooksMask();
                BlockPos pDoor = new BlockPos(1, 64, 1);
                BlockHitResult hDoor = new BlockHitResult(new Vec3(1.5, 64.5, 1.0), Direction.NORTH, pDoor, false);
                sl.blocks.put(pDoor, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false));
                resetLoadedCol.run();
                check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hDoor, GameType.SURVIVAL).consumesAction(),
                    "i1091: unsubscribed oak door opens");
                check(sl.getBlockState(pDoor).getValue(DoorBlock.OPEN), "i1091: oak door is open");
                checkEq(1, preCount[0], "i1091: pre-hook ran once");
                checkEq(0, bicCount[0], "i1091: unsubscribed committed hook skipped");
                checkEq(0, ciq.pendingSectionCount(), "i1091: unsubscribed does not mark section dirty");

                // Enable EXT_HOOK_ACTIVE_BIT for remaining cases.
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_BLOCK_INTERACT | HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();

                // 2. Vanilla oak door cancelled by .BlockInteract: stays closed, committed does NOT fire.
                sl.gameTime++; rt.onServerTick();
                sl.blocks.put(pDoor, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false));
                cancelPre[0] = true;
                preCount[0] = 0; bicCount[0] = 0;
                check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hDoor, GameType.SURVIVAL).consumesAction(),
                    "i1091: cancelled door returns SUCCESS_SERVER");
                check(!sl.getBlockState(pDoor).getValue(DoorBlock.OPEN), "i1091: cancelled door stays closed");
                checkEq(1, preCount[0], "i1091: cancelled door ran pre-hook once");
                checkEq(0, bicCount[0], "i1091: cancelled door skips committed hook");

                // 3. Vanilla oak door allowed: opens, marks section dirty BEFORE flush, committed sees open=true.
                sl.gameTime++; rt.onServerTick();
                cancelPre[0] = false;
                preCount[0] = 0; bicCount[0] = 0; flushCalls[0] = 0; dirtyAtFlush[0] = false;
                watchPos[0] = pDoor;
                resetLoadedCol.run();
                check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hDoor, GameType.SURVIVAL).consumesAction(),
                    "i1091: allowed oak door opens");
                checkEq(1, preCount[0], "i1091: pre-hook not double-fired");
                checkEq(1, bicCount[0], "i1091: allowed oak door fires committed once");
                check(dirtyAtFlush[0], "i1091: changed door section marked dirty before mirror flush");
                check(stateAtBic[0] != null && stateAtBic[0].getValue(DoorBlock.OPEN), "i1091: committed sees door open=true");
                check((lastBicFlags[0] & WorldEventGate.EV_FLAG_COMMITTED) != 0, "i1091: EV_FLAG_COMMITTED set");
                checkEq(0, lastBicDefId[0], "i1091: vanilla block wireDefId=0");
                checkEq(Xxh64.hash("minecraft:oak_door"), lastBicBlockHash[0], "i1091: oak_door block_hash");
                checkEq(0L, lastBicItemHash[0], "i1091: empty hand item_hash=0");

                // 4. Iron door (canOpenByHand=false) and stone: PASS -> committed does NOT fire.
                for (Block refused : List.of(Blocks.IRON_DOOR, Blocks.IRON_TRAPDOOR, Blocks.STONE)) {
                    sl.gameTime++; rt.onServerTick();
                    BlockPos pr = new BlockPos(2, 64, 1);
                    sl.blocks.put(pr, refused.defaultBlockState());
                    BlockHitResult hr = new BlockHitResult(new Vec3(2.5, 64.5, 1.0), Direction.NORTH, pr, false);
                    bicCount[0] = 0;
                    check(!simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hr, GameType.SURVIVAL).consumesAction(),
                        "i1091: refused block passes: " + refused);
                    checkEq(0, bicCount[0], "i1091: refused block skips committed: " + refused);
                }

                // 5. Oak trapdoor, oak fence gate, and chest (vanilla 26.4.1 returns SUCCESS).
                {
                    sl.gameTime++; rt.onServerTick();
                    BlockPos pt = new BlockPos(3, 64, 1);
                    sl.blocks.put(pt, Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(BlockStateProperties.OPEN, false));
                    BlockHitResult ht = new BlockHitResult(new Vec3(3.5, 64.5, 1.0), Direction.NORTH, pt, false);
                    bicCount[0] = 0; watchPos[0] = pt;
                    check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, ht, GameType.SURVIVAL).consumesAction(),
                        "i1091: oak trapdoor accepted");
                    checkEq(1, bicCount[0], "i1091: oak trapdoor fires committed");
                    check(stateAtBic[0].getValue(BlockStateProperties.OPEN), "i1091: trapdoor open=true");

                    sl.gameTime++; rt.onServerTick();
                    BlockPos pg = new BlockPos(4, 64, 1);
                    sl.blocks.put(pg, Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(BlockStateProperties.OPEN, false));
                    BlockHitResult hg = new BlockHitResult(new Vec3(4.5, 64.5, 1.0), Direction.NORTH, pg, false);
                    bicCount[0] = 0; watchPos[0] = pg;
                    check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hg, GameType.SURVIVAL).consumesAction(),
                        "i1091: oak fence gate accepted");
                    checkEq(1, bicCount[0], "i1091: oak fence gate fires committed");
                    check(stateAtBic[0].getValue(BlockStateProperties.OPEN), "i1091: fence gate open=true");

                    sl.gameTime++; rt.onServerTick();
                    BlockPos pc = new BlockPos(5, 64, 1);
                    sl.blocks.put(pc, Blocks.CHEST.defaultBlockState());
                    // Block above chest avoids calling ServerPlayer.openMenu on Unsafe-allocated player
                    // while still verifying ChestBlock.useWithoutItem's SUCCESS return in 26.4.1.
                    sl.blocks.put(pc.above(), Blocks.STONE.defaultBlockState());
                    BlockHitResult hc = new BlockHitResult(new Vec3(5.5, 64.5, 1.0), Direction.NORTH, pc, false);
                    bicCount[0] = 0; watchPos[0] = pc;
                    resetLoadedCol.run();
                    check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hc, GameType.SURVIVAL).consumesAction(),
                        "i1091: chest returns SUCCESS");
                    checkEq(1, bicCount[0], "i1091: chest fires committed");
                    checkEq(0, ciq.pendingSectionCount(), "i1091: unchanged chest does not dirty section");
                }

                // 6. MarrowDoorBlock (OAK): allowed fires with wireDefId; cancelled by .BlockInteract does NOT fire.
                MarrowBlockBases.MarrowDoorBlock modOakDoor =
                    new MarrowBlockBases.MarrowDoorBlock(21, BlockSetType.DEFAULT_WOOD, props("i1091_oak_door"), rt, null);
                BlockPos pmd = new BlockPos(6, 64, 1);
                BlockHitResult hmd = new BlockHitResult(new Vec3(6.5, 64.5, 1.0), Direction.NORTH, pmd, false);
                sl.blocks.put(pmd, modOakDoor.defaultBlockState().setValue(DoorBlock.OPEN, false));
                sl.gameTime++; rt.onServerTick();
                cancelPre[0] = true; bicCount[0] = 0;
                check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hmd, GameType.SURVIVAL).consumesAction(),
                    "i1091: cancelled MarrowDoorBlock returns SUCCESS_SERVER");
                check(!sl.getBlockState(pmd).getValue(DoorBlock.OPEN), "i1091: cancelled MarrowDoorBlock stays closed");
                checkEq(0, bicCount[0], "i1091: cancelled MarrowDoorBlock does NOT fire committed");

                sl.gameTime++; rt.onServerTick();
                cancelPre[0] = false; bicCount[0] = 0; watchPos[0] = pmd;
                check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hmd, GameType.SURVIVAL).consumesAction(),
                    "i1091: allowed MarrowDoorBlock opens");
                checkEq(1, bicCount[0], "i1091: allowed MarrowDoorBlock fires committed");
                checkEq(22, lastBicDefId[0], "i1091: MarrowDoorBlock wireDefId = defId + 1");
                checkEq(0L, lastBicBlockHash[0], "i1091: unregistered MarrowDoorBlock avoids minecraft:air hash");
                check(stateAtBic[0].getValue(DoorBlock.OPEN), "i1091: MarrowDoorBlock open=true at committed");

                // 7. Plain MarrowBlock: neither cancelled/consumed nor uncancelled PASS fires committed.
                MarrowBlock modCube = new MarrowBlock(22, props("i1091_cube"), true, null, null, rt);
                BlockPos pmc = new BlockPos(7, 64, 1);
                BlockHitResult hmc = new BlockHitResult(new Vec3(7.5, 64.5, 1.0), Direction.NORTH, pmc, false);
                sl.blocks.put(pmc, modCube.defaultBlockState());
                sl.gameTime++; rt.onServerTick();
                cancelPre[0] = true; bicCount[0] = 0;
                check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hmc, GameType.SURVIVAL).consumesAction(),
                    "i1091: cancelled MarrowBlock returns SUCCESS_SERVER");
                checkEq(0, bicCount[0], "i1091: cancelled MarrowBlock skips committed");
                sl.gameTime++; rt.onServerTick();
                cancelPre[0] = false; bicCount[0] = 0;
                check(!simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hmc, GameType.SURVIVAL).consumesAction(),
                    "i1091: uncancelled MarrowBlock returns PASS");
                checkEq(0, bicCount[0], "i1091: uncancelled MarrowBlock skips committed");

                // 8. Nested scope isolation + holding item in MAIN_HAND on useWithoutItem.
                bindEmpty(Identifier.parse("minecraft:stick"));
                ItemStack stick = new ItemStack(Items.STICK, 1);
                inv.setItem(0, stick);
                sl.gameTime++; rt.onServerTick();
                sl.blocks.put(pDoor, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false));
                cancelPre[0] = false; bicCount[0] = 0; watchPos[0] = pDoor;
                check(simulatePatchedUseItemOn(sp, sl, stick, InteractionHand.MAIN_HAND, hDoor, GameType.SURVIVAL).consumesAction(),
                    "i1091: oak door opens while holding stick");
                checkEq(1, bicCount[0], "i1091: oak door with stick fires committed");
                checkEq(Xxh64.hash("minecraft:stick"), lastBicItemHash[0], "i1091: held stick item_hash preserved");
                inv.setItem(0, ItemStack.EMPTY);

                // Calling noteBlockInteractCancelled outside any scope is a harmless no-op.
                Mc264Adapter.noteBlockInteractCancelled();
                sl.gameTime++; rt.onServerTick();
                sl.blocks.put(pDoor, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false));
                bicCount[0] = 0;
                check(simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hDoor, GameType.SURVIVAL).consumesAction(),
                    "i1091: stray cancel note does not leak");
                checkEq(1, bicCount[0], "i1091: next click still fires committed");

                // 9. BlockState.useItemOn consuming a 1-count stack (flower pot + poppy) keeps
                //    pre-click block_hash and item_hash while observing post-click potted_poppy.
                {
                    bindEmpty(Identifier.parse("minecraft:poppy"));
                    BlockPos pp = new BlockPos(8, 64, 1);
                    sl.blocks.put(pp, Blocks.FLOWER_POT.defaultBlockState());
                    ItemStack poppy = new ItemStack(Items.POPPY, 1);
                    inv.setItem(0, poppy);
                    BlockHitResult hp = new BlockHitResult(new Vec3(8.5, 64.5, 1.0), Direction.UP, pp, false);
                    sl.gameTime++; rt.onServerTick();
                    cancelPre[0] = false; bicCount[0] = 0; watchPos[0] = pp;
                    resetLoadedCol.run();
                    check(simulatePatchedUseItemOn(sp, sl, poppy, InteractionHand.MAIN_HAND, hp, GameType.SURVIVAL).consumesAction(),
                        "i1091: flower pot accepts poppy");
                    check(poppy.isEmpty(), "i1091: poppy stack consumed");
                    checkEq(1, bicCount[0], "i1091: flower pot fires committed");
                    checkEq(Xxh64.hash("minecraft:flower_pot"), lastBicBlockHash[0], "i1091: clicked flower_pot block_hash");
                    checkEq(Xxh64.hash("minecraft:poppy"), lastBicItemHash[0], "i1091: consumed poppy item_hash preserved");
                    check(stateAtBic[0].is(Blocks.POTTED_POPPY), "i1091: committed sees potted_poppy");
                    inv.setItem(0, ItemStack.EMPTY);
                }

                // 10. Nested scope isolation: outer cancelled does not suppress inner allowed,
                //     and inner allowed does not clear outer cancelled.
                {
                    BlockPos pInner = new BlockPos(9, 64, 1);
                    BlockPos pOuter = new BlockPos(10, 64, 1);
                    sl.blocks.put(pInner, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false));
                    BlockHitResult hInner = new BlockHitResult(new Vec3(9.5, 64.5, 1.0), Direction.NORTH, pInner, false);
                    Block outerBlock = new Block(props("i1091_outer")) {
                        @Override
                        protected net.minecraft.world.InteractionResult useWithoutItem(
                            BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h
                        ) {
                            Mc264Adapter.noteBlockInteractCancelled();
                            Mc264Adapter.onBlockStateUseWithoutItem(
                                l.getBlockState(pInner), l, pl, hInner, ItemStack.EMPTY
                            );
                            return net.minecraft.world.InteractionResult.SUCCESS_SERVER;
                        }
                    };
                    sl.blocks.put(pOuter, outerBlock.defaultBlockState());
                    BlockHitResult hOuter = new BlockHitResult(new Vec3(10.5, 64.5, 1.0), Direction.NORTH, pOuter, false);
                    sl.gameTime++; rt.onServerTick();
                    bicCount[0] = 0; watchPos[0] = pInner;
                    check(Mc264Adapter.onBlockStateUseWithoutItem(
                        outerBlock.defaultBlockState(), sl, sp, hOuter, ItemStack.EMPTY
                    ).consumesAction(), "i1091: outer returns SUCCESS_SERVER");
                    checkEq(1, bicCount[0], "i1091: only inner allowed click fired committed");
                    checkEq(Xxh64.hash("minecraft:oak_door"), lastBicBlockHash[0], "i1091: committed was inner oak_door");
                    check(stateAtBic[0].getValue(DoorBlock.OPEN), "i1091: inner oak_door open=true");
                }

                // 11. Spectator mode does not fire committed.
                sl.gameTime++; rt.onServerTick();
                bicCount[0] = 0;
                simulatePatchedUseItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hDoor, GameType.SPECTATOR);
                checkEq(0, bicCount[0], "i1091: spectator skips committed");
            } finally {
                adapter.uninstall();
                rt.shutdown();
            }
        }
    }
}
