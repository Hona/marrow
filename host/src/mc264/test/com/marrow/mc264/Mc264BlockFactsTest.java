package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.Xxh64;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;

/** Builds block facts at the point where a dedicated server does: blocks are registered, tags are not bound. */
public final class Mc264BlockFactsTest {
    private static int checks;

    private Mc264BlockFactsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        check(BlockFactsCodec.BLOCK_OPENS_BY_HAND == (1 << 28), "BLOCK_OPENS_BY_HAND == 1<<28");
        check((BlockFactsCodec.BLOCK_OPENS_BY_HAND & 0x0FFF_FFFF) == 0,
            "BLOCK_OPENS_BY_HAND is disjoint from bits 0..27");
        if (Mc264BlockFactsTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") == null) {
            System.out.println("[Mc264BlockFactsTest] PASS (bootstrap skipped, " + checks + " checks)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        byte[] facts = testBuildBeforeTagsAreBound();
        testOpensByHandBeforeTagsAreBound(facts);
        testConnectionExceptionsMatchVanilla();
        testMbf1PropertyReplacementMatchesVanilla();
        System.out.println("[Mc264BlockFactsTest] PASS (" + checks + " checks, trapDoorAccessWoven="
            + (Blocks.OAK_TRAPDOOR instanceof TrapDoorAccess) + ")");
    }

    private static byte[] testBuildBeforeTagsAreBound() throws Exception {
        Field tags = Holder.Reference.class.getDeclaredField("tags");
        tags.setAccessible(true);
        for (Block block : BuiltInRegistries.BLOCK) {
            tags.set(BuiltInRegistries.BLOCK.wrapAsHolder(block), null);
        }
        boolean tagsBound = true;
        try {
            Block.isExceptionForConnection(Blocks.STONE.defaultBlockState());
        } catch (IllegalStateException unbound) {
            tagsBound = false;
        }
        check(!tagsBound, "tags are not bound, as before a dedicated server freezes its registries");
        byte[] facts = Mc264BlockFacts.buildMbf1(Map.of(), false);
        check(facts != null && facts.length > Block.BLOCK_STATE_REGISTRY.size(), "block facts are built without tags");
        return facts;
    }

    private static boolean hasOpensByHand(ByteBuffer buf, Block block) {
        int sid = Block.BLOCK_STATE_REGISTRY.getId(block.defaultBlockState());
        int flags = buf.getInt(BlockFactsCodec.MBF1_HEADER_BYTES + sid * 16);
        return (flags & BlockFactsCodec.BLOCK_OPENS_BY_HAND) != 0;
    }

    private static void testOpensByHandBeforeTagsAreBound(byte[] facts) {
        ByteBuffer buf = ByteBuffer.wrap(facts).order(ByteOrder.LITTLE_ENDIAN);
        check(hasOpensByHand(buf, Blocks.OAK_DOOR), "OAK_DOOR opens by hand without bound tags");
        for (Block copperDoor : Blocks.COPPER_DOOR.asList()) {
            check(hasOpensByHand(buf, copperDoor),
                BuiltInRegistries.BLOCK.getKey(copperDoor) + " opens by hand without bound tags");
        }
        check(!hasOpensByHand(buf, Blocks.IRON_DOOR), "IRON_DOOR does not open by hand");
        check(hasOpensByHand(buf, Blocks.OAK_FENCE_GATE), "OAK_FENCE_GATE opens by hand without bound tags");
        check(!hasOpensByHand(buf, Blocks.IRON_TRAPDOOR), "IRON_TRAPDOOR does not open by hand");
        check(!hasOpensByHand(buf, Blocks.STONE), "STONE does not open by hand");
        // Full -javaagent coverage (including MarrowBlockBases) runs in Mc264RegistrySwapTest;
        // also verify vanilla trapdoors here when launched with -javaagent:marrow-agent-core.jar.
        if (Blocks.OAK_TRAPDOOR instanceof TrapDoorAccess) {
            check(hasOpensByHand(buf, Blocks.OAK_TRAPDOOR), "OAK_TRAPDOOR opens by hand without bound tags");
            for (Block copperTd : Blocks.COPPER_TRAPDOOR.asList()) {
                check(hasOpensByHand(buf, copperTd),
                    BuiltInRegistries.BLOCK.getKey(copperTd) + " opens by hand without bound tags");
            }
        }
    }

    private static void testConnectionExceptionsMatchVanilla() throws Exception {
        Set<Block> shulkerBoxes = new HashSet<>();
        String tag = "/data/minecraft/tags/block/shulker_boxes.json";
        try (InputStream in = Block.class.getResourceAsStream(tag)) {
            for (JsonElement id : JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("values")) {
                shulkerBoxes.add(BuiltInRegistries.BLOCK.getValue(Identifier.parse(id.getAsString())));
            }
        }
        check(shulkerBoxes.size() == 17, "vanilla tag lists 17 shulker boxes, got " + shulkerBoxes.size());
        Set<Block> named = Set.of(
            Blocks.BARRIER, Blocks.CARVED_PUMPKIN, Blocks.JACK_O_LANTERN, Blocks.MELON, Blocks.PUMPKIN);
        for (Block block : BuiltInRegistries.BLOCK) {
            boolean vanilla = block instanceof LeavesBlock || named.contains(block) || shulkerBoxes.contains(block);
            check(Mc264BlockFacts.isExceptionForConnection(block) == vanilla,
                "connection exception of " + BuiltInRegistries.BLOCK.getKey(block) + " is " + vanilla);
        }
    }

    private static <T extends Comparable<T>> BlockState withProp(BlockState state, Property<T> prop, String value) {
        Optional<T> parsed = prop.getValue(value);
        return parsed.isPresent() ? state.setValue(prop, parsed.get()) : null;
    }

    private static <T extends Comparable<T>> void checkAllValuesInMbf1(
        Mbf1View view,
        BlockState state,
        int stateId,
        Property<T> prop
    ) {
        String propName = prop.getName();
        Property<?> lookedUp = state.getBlock().getStateDefinition().getProperty(propName);
        check(lookedUp == prop, "StateDefinition.getProperty resolves " + propName);
        for (T val : prop.getPossibleValues()) {
            String valName = prop.getName(val);
            BlockState expected = withProp(state, prop, valName);
            check(expected != null, "Property.getValue accepts canonical " + propName + "=" + valName);
            int expectedId = Block.getId(expected);
            int gotId = view.stateWith(stateId, propName, valName);
            check(gotId == expectedId,
                "MBF1 stateWith(" + stateId + ", " + propName + ", " + valName + ") expected "
                    + expectedId + " got " + gotId);
        }
    }

    private static void testMbf1PropertyReplacementMatchesVanilla() {
        byte[] raw = Mc264BlockFacts.buildMbf1(Map.of(7, Blocks.OAK_DOOR), false);
        check(raw != null, "MBF1 built with mod_map entry");
        Mbf1View view = new Mbf1View(raw);
        check(view.stateCount == Block.BLOCK_STATE_REGISTRY.size(), "MBF1 stateCount matches BLOCK_STATE_REGISTRY");

        // Every vanilla block's default state: every property and every canonical value matches setValue.
        int testedProps = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            BlockState def = block.defaultBlockState();
            int defId = Block.getId(def);
            for (Property<?> prop : def.getProperties()) {
                checkAllValuesInMbf1(view, def, defId, prop);
                testedProps++;
            }
        }
        check(testedProps > 500, "verified vanilla block-state properties: " + testedProps);

        // Non-default oak door: opening preserves facing, half, hinge, and powered.
        BlockState closedDoor = Blocks.OAK_DOOR.defaultBlockState()
            .setValue(DoorBlock.FACING, Direction.EAST)
            .setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER)
            .setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT)
            .setValue(DoorBlock.OPEN, false)
            .setValue(DoorBlock.POWERED, true);
        BlockState openDoor = closedDoor.setValue(DoorBlock.OPEN, true);
        int closedId = Block.getId(closedDoor);
        int openId = Block.getId(openDoor);
        check(view.stateWith(closedId, "open", "true") == openId, "oak_door open=true preserves other props");
        check(view.stateWith(openId, "open", "false") == closedId, "oak_door open=false preserves other props");
        check(view.stateWith(closedId, "open", "maybe") == -1, "oak_door invalid value rejected");
        check(view.stateWith(closedId, "waterlogged", "true") == -1, "oak_door missing prop rejected");

        // mod_map resolves MOD_BLOCK_STATE_BIT | 7 to oak_door default state.
        int modDoorId = 0x4000_0000 | 7;
        int defDoorOpenId = Block.getId(Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true));
        check(view.stateWith(modDoorId, "open", "true") == defDoorOpenId, "MOD_BLOCK_STATE_BIT opens default door");
        check(view.stateWith(modDoorId, "open", "false") == Block.getId(Blocks.OAK_DOOR.defaultBlockState()),
            "MOD_BLOCK_STATE_BIT same value returns resolved global ID");

        // Block.stateById returns AIR for out-of-range IDs; MBF1 rejects them strictly.
        int oor = view.stateCount + 100;
        check(Block.stateById(oor) == Blocks.AIR.defaultBlockState(), "Block.stateById falls back to AIR");
        check(view.stateWith(oor, "open", "true") == -1, "MBF1 rejects out-of-range state ID");
        check(view.stateWith(-1, "open", "true") == -1, "MBF1 rejects negative/bit-31 state ID");
        check(view.stateWith(Block.getId(Blocks.AIR.defaultBlockState()), "open", "true") == -1,
            "MBF1 rejects property on air");
        check(view.stateWith(Block.getId(Blocks.STONE.defaultBlockState()), "lit", "true") == -1,
            "MBF1 rejects property on stone");

        // Custom MBSP MarrowEnumProperty canonical name/value round-trip.
        MarrowBlock.MarrowEnumProperty mode = new MarrowBlock.MarrowEnumProperty("mode", List.of("idle", "turbo"));
        check(mode.getValue("turbo").equals(Optional.of("turbo")), "MarrowEnumProperty accepts turbo");
        check(mode.getValue("TURBO").isEmpty(), "MarrowEnumProperty rejects non-canonical case");
        check(mode.getName("idle").equals("idle"), "MarrowEnumProperty getName matches");
    }

    /** Minimal reader mirroring {@code world_mirror.get_block_state_with} against raw {@code MBF1} bytes. */
    private static final class Mbf1View {
        final byte[] raw;
        final ByteBuffer bb;
        final int stateCount;
        final int modMapCount;
        final int indexCap;
        final int factsOff;
        final int spansOff;
        final int modMapOff;
        final int indexOff;
        final int namesOff;

        Mbf1View(byte[] raw) {
            this.raw = raw;
            this.bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            this.stateCount = bb.getInt(12);
            int boxCount = bb.getInt(20);
            int defaultCount = bb.getInt(24);
            this.modMapCount = bb.getInt(28);
            this.indexCap = bb.getInt(36);
            int hdrFlags = bb.getInt(40);
            this.factsOff = BlockFactsCodec.MBF1_HEADER_BYTES;
            int blockIdsOff = factsOff + stateCount * 16;
            int boxesOff = blockIdsOff + stateCount * 4;
            this.spansOff = boxesOff + boxCount * 24;
            int defaultsOff = spansOff + stateCount * 8;
            this.modMapOff = defaultsOff + defaultCount * 12;
            this.indexOff = modMapOff + modMapCount * 8;
            int outlinesOff = indexOff + indexCap * 4;
            boolean hasOutlines = (hdrFlags & BlockFactsCodec.MBF1_FLAG_HAS_OUTLINES) != 0;
            this.namesOff = outlinesOff + (hasOutlines ? stateCount * 8 : 0);
        }

        private int resolve(int stateId) {
            if (stateId < 0) return -1;
            if ((stateId & 0x4000_0000) != 0) {
                int defIdx = stateId & 0x3FFF_FFFF;
                for (int i = 0; i < modMapCount; i++) {
                    if (bb.getInt(modMapOff + i * 8) == defIdx) {
                        return bb.getInt(modMapOff + i * 8 + 4);
                    }
                }
                return -1;
            }
            return stateId < stateCount ? stateId : -1;
        }

        int stateWith(int stateId, String propName, String value) {
            int sid = resolve(stateId);
            if (sid < 0 || (bb.getInt(factsOff + sid * 16) & BlockFactsCodec.BLOCK_KNOWN) == 0) return -1;
            int noff = bb.getInt(spansOff + sid * 8);
            int nlen = bb.getInt(spansOff + sid * 8 + 4);
            String canon = new String(raw, namesOff + noff, nlen, StandardCharsets.UTF_8);
            int open = canon.indexOf('[');
            if (open <= 0 || !canon.endsWith("]")) return -1;
            int cur = open + 1;
            int end = canon.length() - 1;
            while (cur < end) {
                int comma = canon.indexOf(',', cur);
                int segEnd = (comma < 0 || comma > end) ? end : comma;
                int eq = canon.indexOf('=', cur);
                if (eq <= cur || eq >= segEnd) return -1;
                if (canon.substring(cur, eq).equals(propName)) {
                    if (canon.substring(eq + 1, segEnd).equals(value)) return sid;
                    String next = canon.substring(0, eq + 1) + value + canon.substring(segEnd);
                    return lookupState(next.getBytes(StandardCharsets.UTF_8));
                }
                cur = segEnd + 1;
            }
            return -1;
        }

        private int lookupState(byte[] key) {
            if (indexCap == 0) return -1;
            int mask = indexCap - 1;
            int idx = (int) (Xxh64.hash(key, 0, key.length, 0L) & mask);
            for (int p = 0; p < indexCap; p++) {
                int slot = bb.getInt(indexOff + idx * 4);
                if (slot == BlockFactsCodec.MBF1_INDEX_EMPTY) return -1;
                if ((slot & BlockFactsCodec.MBF1_INDEX_DEFAULT_BIT) == 0 && slot < stateCount) {
                    int noff = bb.getInt(spansOff + slot * 8);
                    int nlen = bb.getInt(spansOff + slot * 8 + 4);
                    if (nlen == key.length
                        && Arrays.equals(raw, namesOff + noff, namesOff + noff + nlen, key, 0, key.length)) {
                        return slot;
                    }
                }
                idx = (idx + 1) & mask;
            }
            return -1;
        }
    }
}
