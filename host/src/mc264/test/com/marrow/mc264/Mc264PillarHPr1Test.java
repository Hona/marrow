package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Unit tests for Pillar H PR 1: {@code MGRL} custom game rules, {@code MTAG_FLAG_CUSTOM}
 * enchantment tags, {@code VirtualPackV2} + {@code MarrowPackResources} multi-mod {@code data/}
 * stacking, {@code Mc264DataResources} chunked queries, {@code ItemDetailsCodec} additive flags,
 * and {@code MCP1} persistence across {@link ComponentInternBridge#clear()}.
 */
public final class Mc264PillarHPr1Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarHPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        testMgrlParse();
        testMtagCustomEnchantments();
        testMtagCustomStructures();
        testVirtualPackDataLayers();
        testDataResourcesValidation();
        testItemDetailsFlagsConstants();

        ClassLoader cl = Mc264PillarHPr1Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                hasRuntime = false;
                break;
            }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
            testStructureTagCollectionBootstrapped(worldLookup);
            testStackedResourceManagerAndQueries();
            testMcp1ReloadRoundTripAndItemFlags();
            System.out.println("[Mc264PillarHPr1Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarHPr1Test] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static void testMgrlParse() {
        String id1 = "accessories:keep_accessory_inventory";
        String id2 = "decorative_blocks:disable_thatch";
        String id3 = "demo:max_rings";
        record R(String id, long h, int kind, int cat, int def, int min, int max) {}
        List<R> rules = new ArrayList<>(List.of(
            new R(id1, Xxh64.hash(id1), McntDefs.GAME_RULE_KIND_BOOL, McntDefs.GAME_RULE_CAT_PLAYER, 0, 0, 1),
            new R(id2, Xxh64.hash(id2), McntDefs.GAME_RULE_KIND_BOOL, McntDefs.GAME_RULE_CAT_MISC, 0, 0, 1),
            new R(id3, Xxh64.hash(id3), McntDefs.GAME_RULE_KIND_INT, McntDefs.GAME_RULE_CAT_PLAYER, 4, -1, 16)
        ));
        rules.sort((a, b) -> Long.compareUnsigned(a.h, b.h));

        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[rules.size()];
        int[] lens = new int[rules.size()];
        for (int i = 0; i < rules.size(); i++) {
            byte[] b = rules.get(i).id.getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.writeBytes(b);
        }
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = pool.size();
        int mgrlOff = (poolOff + poolLen + 7) & ~7;
        int total = mgrlOff + McntDefs.MGRL_HEADER_BYTES + rules.size() * McntDefs.STRIDE_GAME_RULE;
        byte[] mcnt = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(mcnt).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntDefs.MCNT_FLAG_GAME_RULES);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        bb.putInt(McntDefs.MCNT_MGRL_DIR_EXT_OFF, mgrlOff);
        System.arraycopy(pool.toByteArray(), 0, mcnt, poolOff, poolLen);
        bb.putInt(mgrlOff, McntDefs.MGRL_MAGIC);
        bb.putInt(mgrlOff + 4, rules.size());
        bb.putInt(mgrlOff + 8, McntDefs.STRIDE_GAME_RULE);
        bb.putInt(mgrlOff + 12, McntDefs.MGRL_VERSION);
        for (int i = 0; i < rules.size(); i++) {
            R r = rules.get(i);
            int at = mgrlOff + McntDefs.MGRL_HEADER_BYTES + i * McntDefs.STRIDE_GAME_RULE;
            bb.putLong(at, r.h);
            bb.putInt(at + 8, offs[i]);
            bb.putInt(at + 12, lens[i]);
            bb.put(at + 16, (byte) r.kind);
            bb.put(at + 17, (byte) r.cat);
            bb.putShort(at + 18, (short) 0);
            bb.putInt(at + 20, r.def);
            bb.putInt(at + 24, r.min);
            bb.putInt(at + 28, r.max);
        }
        McntDefs.GameRuleDef[] parsed = McntDefs.parseGameRules(mcnt);
        check(parsed.length == 3, "MGRL parsed 3 rules");
        check(McntDefs.MCNT_MGRL_DIR_EXT_OFF == 0x0FC, "MGRL dir ext off == 0x0FC");
        boolean sawInt = false;
        for (McntDefs.GameRuleDef d : parsed) {
            if (id3.equals(d.id())) {
                check(d.kind() == McntDefs.GAME_RULE_KIND_INT && d.defaultValue() == 4 && d.minValue() == -1 && d.maxValue() == 16,
                    "MGRL int bounds preserved");
                sawInt = true;
            }
        }
        check(sawInt, "MGRL int rule present");

        // Corrupt category rejected.
        byte[] bad = mcnt.clone();
        bad[mgrlOff + McntDefs.MGRL_HEADER_BYTES + 17] = 99;
        boolean threw = false;
        try {
            McntDefs.parseGameRules(bad);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "MGRL rejects invalid category");
    }

    private static void testMtagCustomEnchantments() {
        long reg = Xxh64.hash("minecraft:enchantment");
        long tag = Xxh64.hash("accessories:valid_for_redirection");
        long mend = Xxh64.hash("minecraft:mending");
        long unbr = Xxh64.hash("minecraft:unbreaking");
        byte[] mtag = HostCoreRuntime.encodeMtagV1(
            null, null, null, null, null,
            Map.of(reg, Map.of(tag, new long[] { mend, unbr, mend }))
        );
        ByteBuffer bb = ByteBuffer.wrap(mtag).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == 0x4741544D, "MTAG magic");
        check(bb.getInt(8) == 1, "MTAG tagN=1");
        check(bb.getInt(12) == 2, "MTAG memN=2 deduped");
        check(bb.getInt(36) == 0, "MTAG kindOffs[5]=0");
        check(bb.getInt(40) == 4, "MTAG_FLAG_CUSTOM set");
        check(bb.getInt(44) == 1, "MTAG customEnd=1");
        check(bb.getLong(48) == HostCoreRuntime.mtagCustomTagKey(reg, tag), "MTAG custom key matches");
    }

    private static void testMtagCustomStructures() {
        check("minecraft:worldgen/structure".equals(Mc264BlockOps.MTAG_REG_STRUCTURE),
            "MTAG_REG_STRUCTURE canonical id");
        check("minecraft:enchantment".equals(Mc264BlockOps.MTAG_REG_ENCHANTMENT),
            "MTAG_REG_ENCHANTMENT canonical id");
        check(!Mc264BlockOps.hasBoundTags(null), "hasBoundTags(null) == false");
        Map<Long, String> names = new java.util.HashMap<>();
        Map<Long, long[]> nullReg = Mc264BlockOps.collectRegistryTags(null, names);
        check(nullReg != null && nullReg.isEmpty() && names.isEmpty(), "collectRegistryTags(null) empty");
        Map<Long, Map<Long, long[]>> nullAccess = Mc264BlockOps.collectCustomRegistryTags(null, names);
        check(nullAccess != null && nullAccess.isEmpty() && names.isEmpty(), "collectCustomRegistryTags(null) empty");

        // Shared tag name in minecraft:worldgen/structure and minecraft:enchantment encodes distinct keys,
        // with the MTAG_FLAG_NAMES trailer attached only to the named structure tag.
        long structReg = Xxh64.hash(Mc264BlockOps.MTAG_REG_STRUCTURE);
        long enchReg = Xxh64.hash(Mc264BlockOps.MTAG_REG_ENCHANTMENT);
        long sharedTag = Xxh64.hash("demo:shared");
        long structCkey = HostCoreRuntime.mtagCustomTagKey(structReg, sharedTag);
        long enchCkey = HostCoreRuntime.mtagCustomTagKey(enchReg, sharedTag);
        check(structCkey != enchCkey, "structure and enchantment custom keys are distinct");
        long plains = Xxh64.hash("minecraft:village_plains");
        long desert = Xxh64.hash("minecraft:village_desert");
        long mend = Xxh64.hash("minecraft:mending");
        byte[] mtag = HostCoreRuntime.encodeMtagV1Named(
            null, null, null, null, null,
            Map.of(Long.valueOf(structCkey), "demo:shared"),
            Map.of(
                Long.valueOf(structReg), Map.of(Long.valueOf(sharedTag), new long[] { plains, desert, plains }),
                Long.valueOf(enchReg), Map.of(Long.valueOf(sharedTag), new long[] { mend })
            )
        );
        check(HostCoreRuntime.isValidMtagV1(mtag), "structure+enchantment named MTAG passes isValidMtagV1");
        ByteBuffer bb = ByteBuffer.wrap(mtag).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(8) == 2 && bb.getInt(12) == 3, "tagN=2 memN=3");
        check(bb.getInt(40) == ((1 << 2) | HostCoreRuntime.MTAG_FLAG_NAMES), "CUSTOM | NAMES flags");
        int spansBase = 48 + 2 * 16 + 3 * 8;
        int poolBase = spansBase + 2 * 8;
        boolean sawStructName = false;
        boolean sawEnchUnnamed = false;
        for (int i = 0; i < 2; i++) {
            long k = bb.getLong(48 + i * 16);
            int noff = bb.getInt(spansBase + i * 8);
            int nlen = bb.getInt(spansBase + i * 8 + 4);
            if (k == structCkey) {
                String nm = new String(mtag, poolBase + noff, nlen, StandardCharsets.UTF_8);
                sawStructName = "demo:shared".equals(nm);
            } else if (k == enchCkey) {
                sawEnchUnnamed = (nlen == 0);
            }
        }
        check(sawStructName && sawEnchUnnamed, "only structure custom tag carries name in trailer");
    }

    private static void testStructureTagCollectionBootstrapped(
        net.minecraft.core.HolderLookup.Provider worldLookup
    ) {
        var structLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
        var plainsKey = net.minecraft.resources.ResourceKey.create(
            net.minecraft.core.registries.Registries.STRUCTURE, Identifier.parse("minecraft:village_plains"));
        var desertKey = net.minecraft.resources.ResourceKey.create(
            net.minecraft.core.registries.Registries.STRUCTURE, Identifier.parse("minecraft:village_desert"));
        var plainsVal = structLookup.getOrThrow(plainsKey).value();
        var desertVal = structLookup.getOrThrow(desertKey).value();

        // 1. Remote-client-shaped RegistryAccess (no Registries.STRUCTURE): non-null empty map.
        var remoteAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of());
        Map<Long, String> remoteNames = new java.util.HashMap<>();
        Map<Long, Map<Long, long[]>> remoteCustom = Mc264BlockOps.collectCustomRegistryTags(remoteAccess, remoteNames);
        check(remoteCustom != null && remoteCustom.isEmpty() && remoteNames.isEmpty(),
            "absent Registries.STRUCTURE skipped cleanly on remote-client RegistryAccess");

        // 2. Unbound MappedRegistry<Structure> (before freeze()/bindTags()): fails closed with null so caller retries.
        var structReg = new net.minecraft.core.MappedRegistry<>(
            net.minecraft.core.registries.Registries.STRUCTURE, com.mojang.serialization.Lifecycle.stable());
        var plainsHolder = structReg.register(plainsKey, plainsVal, net.minecraft.core.RegistrationInfo.BUILT_IN);
        var desertHolder = structReg.register(desertKey, desertVal, net.minecraft.core.RegistrationInfo.BUILT_IN);
        var serverAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(structReg));
        Map<Long, String> unboundNames = new java.util.HashMap<>();
        check(!Mc264BlockOps.hasBoundTags(structReg), "unbound structure registry hasBoundTags == false");
        check(Mc264BlockOps.collectRegistryTags(structReg, unboundNames) == null && unboundNames.isEmpty(),
            "unbound structure registry collectRegistryTags returns null without mutating names");
        check(Mc264BlockOps.collectCustomRegistryTags(serverAccess, unboundNames) == null && unboundNames.isEmpty(),
            "unbound structure registry collectCustomRegistryTags returns null to defer publish");

        // 3. Frozen (empty TagSet) before PendingTags.apply(), then populated after apply():
        //    exact Xxh64 hashes matching chunk_structure_refs + custom-keyed names.
        structReg.freeze();
        var villageTag = net.minecraft.tags.TagKey.create(
            net.minecraft.core.registries.Registries.STRUCTURE, Identifier.parse("minecraft:village"));
        var emptyTag = net.minecraft.tags.TagKey.create(
            net.minecraft.core.registries.Registries.STRUCTURE, Identifier.parse("demo:empty_struct"));
        var pending = structReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
            net.minecraft.core.registries.Registries.STRUCTURE,
            Map.of(villageTag, List.of(plainsHolder, desertHolder), emptyTag, List.of())
        ));
        check(!Mc264BlockOps.hasBoundTags(structReg), "frozen-empty structure registry hasBoundTags == false");
        Map<Long, Map<Long, long[]>> preApply = Mc264BlockOps.collectCustomRegistryTags(serverAccess, unboundNames);
        check(preApply != null && preApply.isEmpty() && unboundNames.isEmpty(),
            "frozen-empty structure registry yields empty map before PendingTags.apply()");
        pending.apply();

        check(Mc264BlockOps.hasBoundTags(structReg), "bound structure registry hasBoundTags == true");
        Map<Long, String> tagNames = new java.util.HashMap<>();
        Map<Long, Map<Long, long[]>> custom = Mc264BlockOps.collectCustomRegistryTags(serverAccess, tagNames);
        long structRegHash = Xxh64.hash(Mc264BlockOps.MTAG_REG_STRUCTURE);
        long villageHash = Xxh64.hash("minecraft:village");
        long emptyHash = Xxh64.hash("demo:empty_struct");
        check(custom != null && custom.containsKey(Long.valueOf(structRegHash)),
            "bound structure tags collected under minecraft:worldgen/structure");
        Map<Long, long[]> smap = custom.get(Long.valueOf(structRegHash));
        check(smap.containsKey(Long.valueOf(villageHash)) && smap.get(Long.valueOf(villageHash)).length == 2,
            "minecraft:village has 2 members");
        long[] vm = smap.get(Long.valueOf(villageHash)).clone();
        Arrays.sort(vm);
        long[] expected = new long[] {
            Xxh64.hash(structReg.getKey(plainsVal).toString()),
            Xxh64.hash(structReg.getKey(desertVal).toString())
        };
        Arrays.sort(expected);
        check(Arrays.equals(vm, expected), "structure member hashes match reg.getKey Xxh64 (chunk_structure_refs)");
        check(smap.containsKey(Long.valueOf(emptyHash)) && smap.get(Long.valueOf(emptyHash)).length == 0,
            "empty structure tag preserved");
        long villageCkey = HostCoreRuntime.mtagCustomTagKey(structRegHash, villageHash);
        check("minecraft:village".equals(tagNames.get(Long.valueOf(villageCkey))),
            "structure tag name keyed by mtagCustomTagKey");
        check(!tagNames.containsKey(Long.valueOf(villageHash)),
            "structure tag name does not pollute bare tagHash slot");
        byte[] encoded = HostCoreRuntime.encodeMtagV1Named(null, null, null, null, null, tagNames, custom);
        check(HostCoreRuntime.isValidMtagV1(encoded), "encoded bound structure MTAG passes isValidMtagV1");
    }

    private static VirtualPackV2 buildLayeredVpack() {
        record E(String path, long h, byte[] data) {}
        List<E> entries = new ArrayList<>(List.of(
            new E("data/accessories/accessories/slot/ring.json",
                Xxh64.hash("data/accessories/accessories/slot/ring.json"),
                "{\"amount\":2}".getBytes(StandardCharsets.UTF_8)),
            new E("marrow_layers/1/data/accessories/accessories/slot/ring.json",
                Xxh64.hash("marrow_layers/1/data/accessories/accessories/slot/ring.json"),
                "{\"operation\":\"add\",\"amount\":1}".getBytes(StandardCharsets.UTF_8)),
            new E("marrow_layers/2/data/accessories/accessories/slot/ring.json",
                Xxh64.hash("marrow_layers/2/data/accessories/accessories/slot/ring.json"),
                "{\"operation\":\"add\",\"amount\":3}".getBytes(StandardCharsets.UTF_8)),
            new E("marrow_layers/1/data/neoforge/data_maps/bad.json",
                Xxh64.hash("marrow_layers/1/data/neoforge/data_maps/bad.json"),
                "{}".getBytes(StandardCharsets.UTF_8))
        ));
        entries.sort(Comparator.comparingLong(E::h));
        entries.sort((a, b) -> Long.compareUnsigned(a.h, b.h));
        int n = entries.size();
        byte[] vfs = new byte[n * 32];
        ByteBuffer vb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
        ByteArrayOutputStream arena = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            E e = entries.get(i);
            byte[] pb = e.path.getBytes(StandardCharsets.UTF_8);
            int pOff = arena.size();
            arena.writeBytes(pb);
            int dOff = arena.size();
            arena.writeBytes(e.data);
            vb.putLong(i * 8, e.h);
            vb.putInt(8 * n + i * 4, pOff);
            vb.putInt(12 * n + i * 4, pb.length);
            vb.putLong(16 * n + i * 8, dOff);
            vb.putInt(24 * n + i * 4, e.data.length);
            vb.putInt(28 * n + i * 4, 0);
        }
        VirtualPackV2 vp = new VirtualPackV2();
        vp.mountSlot(0, vfs, arena.toByteArray());
        return vp;
    }

    private static void testVirtualPackDataLayers() {
        VirtualPackV2 vp = buildLayeredVpack();
        check(vp.extraDataLayerCount() == 2, "extraDataLayerCount == 2");
        check(vp.getExtraDataLayerNamespaces(1).contains("accessories"), "layer 1 has accessories ns");
        check(!vp.getExtraDataLayerNamespaces(1).contains("neoforge"), "layer 1 excludes neoforge");
        check(new String(vp.getResource(true, "accessories", "accessories/slot/ring.json"), StandardCharsets.UTF_8)
            .equals("{\"amount\":2}"), "base layer 0 preserved");
        check(new String(vp.getExtraDataLayerResource(1, "accessories", "accessories/slot/ring.json"), StandardCharsets.UTF_8)
            .equals("{\"operation\":\"add\",\"amount\":1}"), "layer 1 readable");
        check(new String(vp.getExtraDataLayerResource(2, "accessories", "accessories/slot/ring.json"), StandardCharsets.UTF_8)
            .equals("{\"operation\":\"add\",\"amount\":3}"), "layer 2 readable");
        check(vp.getExtraDataLayerResource(1, "neoforge", "data_maps/bad.json") == null, "unsafe layer entry blocked");
    }

    private static void testDataResourcesValidation() {
        check(Mc264DataResources.isValidPrefix("accessories/slot"), "valid prefix");
        check(!Mc264DataResources.isValidPrefix("../etc"), "reject ..");
        check(!Mc264DataResources.isValidPrefix("a/../b"), "reject mid ..");
        check(!Mc264DataResources.isValidPrefix("/a"), "reject leading slash");
        check(!Mc264DataResources.isValidPrefix("a/"), "reject trailing slash");
        check(!Mc264DataResources.isValidPrefix("a\\b"), "reject backslash");
    }

    private static void testItemDetailsFlagsConstants() {
        check(ItemDetailsCodec.FLAG_GLIDER == (1 << 17), "FLAG_GLIDER");
        check(ItemDetailsCodec.FLAG_DEATH_PROTECTION == (1 << 18), "FLAG_DEATH_PROTECTION");
        check(ItemDetailsCodec.FLAG_PREVENT_ARMOR_CHANGE == (1 << 19), "FLAG_PREVENT_ARMOR_CHANGE");
        check(ItemDetailsCodec.FLAG_PREVENT_EQUIPMENT_DROP == (1 << 20), "FLAG_PREVENT_EQUIPMENT_DROP");
        check(ItemDetailsCodec.FLAG_MASK == 0x003F_FFFF, "FLAG_MASK");
    }

    private static void testStackedResourceManagerAndQueries() {
        VirtualPackV2 vp = buildLayeredVpack();
        PackLocationInfo loc = new PackLocationInfo(
            MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
        List<PackResources> packs = List.of(
            new MarrowPackResources(loc, vp, 0),
            new MarrowPackResources(loc, vp, 1),
            new MarrowPackResources(loc, vp, 2)
        );
        try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, packs)) {
            Mc264DataResources dr = new Mc264DataResources(() -> rm, null);
            check(dr.bumpServerRevision() == 1L, "revision bumped to 1");
            byte[] pfx = "accessories/slot".getBytes(StandardCharsets.UTF_8);
            byte[] sfx = ".json".getBytes(StandardCharsets.UTF_8);
            byte[] req = new byte[16 + pfx.length + sfx.length];
            ByteBuffer rb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
            rb.put(0, (byte) 0);
            rb.putInt(4, 0);
            rb.putInt(8, 1024);
            rb.putShort(12, (short) pfx.length);
            rb.putShort(14, (short) sfx.length);
            System.arraycopy(pfx, 0, req, 16, pfx.length);
            System.arraycopy(sfx, 0, req, 16 + pfx.length, sfx.length);
            byte[] out = new byte[256];
            long rc = dr.handle(HostQueryCodec.OP_DATA_LIST_RESOURCES, req, out);
            check(rc > 20, "list returned data");
            String line = new String(out, 20, (int) (rc - 20), StandardCharsets.UTF_8);
            check(line.equals("accessories:accessories/slot/ring.json\t3\n"), "stack depth 3: " + line);

            byte[] idb = "accessories:accessories/slot/ring.json".getBytes(StandardCharsets.UTF_8);
            byte[] rreq = new byte[16 + idb.length];
            ByteBuffer rrb = ByteBuffer.wrap(rreq).order(ByteOrder.LITTLE_ENDIAN);
            rrb.put(0, (byte) 0);
            rrb.putShort(2, (short) idb.length);
            rrb.putInt(4, 2); // top layer
            rrb.putInt(8, 0);
            rrb.putInt(12, 1024);
            System.arraycopy(idb, 0, rreq, 16, idb.length);
            long rrc = dr.handle(HostQueryCodec.OP_DATA_READ_RESOURCE, rreq, out);
            check(rrc > 20, "read layer 2 ok");
            String body = new String(out, 20, (int) (rrc - 20), StandardCharsets.UTF_8);
            check(body.equals("{\"operation\":\"add\",\"amount\":3}"), "layer 2 body: " + body);
        }
    }

    private static void testMcp1ReloadRoundTripAndItemFlags() {
        // Verify GLIDER and DEATH_PROTECTION on real 26.4.1 Elytra and Totem of Undying.
        ItemStack elytra = new ItemStack(Items.ELYTRA);
        check(elytra.has(DataComponents.GLIDER), "elytra has GLIDER");
        ItemStack totem = new ItemStack(Items.TOTEM_OF_UNDYING);
        check(totem.has(DataComponents.DEATH_PROTECTION), "totem has DEATH_PROTECTION");

        // Verify MCP1 export -> ComponentInternBridge.clear() (world reload / JVM restart) -> re-intern round-trip.
        Mc264StackSerializer ser = new Mc264StackSerializer(
            () -> null,
            h -> h == Xxh64.hash("minecraft:elytra") ? Items.ELYTRA : null,
            null
        );
        elytra.set(DataComponents.DAMAGE, 42);
        elytra.set(DataComponents.CUSTOM_NAME, Component.literal("Sky Wings"));
        byte[] mcp1 = ser.encodePatch(elytra.getComponentsPatch());
        check(mcp1 != null && mcp1.length > ComponentInternBridge.PATCH_HEADER_BYTES, "MCP1 encoded");
        ComponentInternBridge bridge = new ComponentInternBridge(1024, 1024 * 1024);
        int jvmId = bridge.internCanonicalTransient(mcp1);
        check(jvmId > 0, "interned before reload");
        byte[] exported = bridge.lookupBytes(jvmId);
        check(Arrays.equals(mcp1, exported), "exported bytes match");
        bridge.clear();
        check(bridge.lookupBytes(jvmId) == null, "cleared on reload");
        int bloodId = 0x8000_0042;
        check(bridge.insertWithId(bloodId, exported, 0, exported.length), "re-interned pinned Blood ID");
        byte[] reloaded = bridge.lookupBytes(bloodId);
        check(Arrays.equals(mcp1, reloaded), "reloaded bytes identical");
        var decoded = ser.decodePatch(reloaded);
        check(decoded != null, "decoded patch after reload");
        ItemStack rebuilt = new ItemStack(BuiltInRegistries.ITEM.wrapAsHolder(Items.ELYTRA), 1, decoded);
        check(rebuilt.getDamageValue() == 42, "damage preserved across reload");
        check("Sky Wings".equals(rebuilt.getHoverName().getString()), "custom name preserved across reload");
    }
}