package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure Java 8 verification suite for {@link VirtualPackV2} and
 * {@link ChunkIngestBridge}. Runs on JDK 25 (FFM and forced JNI) and JRE 8.
 */
public final class VirtualPackV2Test {
    private static int checksPassed;

    private VirtualPackV2Test() {}

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors();
        int feature = NativeBackend.javaFeatureVersion();
        String forced = System.getProperty(NativeBackend.BACKEND_PROPERTY, "").trim();
        NativeBackend backend = NativeBackend.create();
        System.out.println(
            "[VirtualPackV2Test] java=" + feature
                + " forced='" + forced + "'"
                + " backend=" + backend.backendName()
        );

        try {
            testMultiSlotPrecedence();
            testAssetsVsDataNamespacesAndListing();
            testLegacy17PluralFallbackAndMcmeta();
            testLegacy17ExtendedNestedTextureFallback();
            testTraversalRejection();
            testPackMcmetaSynthesisAndOverride();
            testBinarySearchScaleAndHashCollision();
            testOffHeapSlotAndClotFileMount(backend);
            testVanillaServerDataCompatibilityGuard();
            testClientModelNormalizationAndFallbacks();
            testMc26UvAtlasParticleAndOverrides();
            testMc26VanillaRenameAliases();
            testLegacy17VanillaClasspathFallback();
            testLegacy17BlockFallbackVanillaMapAndSoundsFilter();
            testLegacy17FluidPrecedenceAndSoundCycleAndDomainParsing();
            testServerDataRecipeAdvancementLootDeferral();
            testMc26UnresolvedTexturesBuiltinEntityAndPrefilters();
            testModelOverridesParentsAndOpaqueServerData();
            testModelCyclesAndEscapedSkull();
                    testEnchantmentSynthesisAndExplicitAllowlist();
            testWorldgenFeatureValidationAndTags();
            testPlacedFeatureVanillaTargetResolution();
            testVanillaRecipeSynthesisIntegration();
            testCrossNamespaceSoundCyclesAndPruning();
            testFabricAndQuiltConditionalRecipeDeferral();
            testLegacy17TextureListingMcmetaIsolation();
            testMc26ClientItemDefSynthesis();
            testMc26BlockBaseSynthesis();
            testMc26SignGuiTextureAliasing();
            testMc26ObjectFormModelTextures();
            testUnloadedServerDataReasonsAndReport();
            testMultiSlotTagMerge();
            testMultiSlotLangMerge();
            testMultiSlotAtlasMerge();
            testMc264BlockToolTagSynthesis();
            testMc264AdvancementNormalizationAndDeferral();
            testMc264LootTableNormalization();
            testMc264MarrowLootTablePromotion();
            testMc264CraftingTransmuteAndUnloadedItemNamespace();
            testGenericEmptyParentModelFallback();
            testMc264CookingTimeDefaults();
            testMc264BlockstateAdaptation();
            testMc264EmptyAnimationFrames();
            testMc26CustomLoaderModelParentUnwrap();
            testDevAssetOverrides();
            testIssue341DevAssetValidation();
            testIssue684DevDataOverrides();
            testMc264WorldgenAndDatapackSupport();
            testMc264ExtraDataLayerWorldgenFiltering();
            testMc264ExtraDataLayerAdvancementCascades();
            testBuiltinResourcePacks();
            testBuiltinDataPacks();
            testIssue410ZeroCopyMountCompactSlotsAndCloseSafety();
            testIssue725MtagSlot10AndMalformedMcntSourceLabels();
            testIssue815BiomeAmbientParticles();
            testIssue897InlineMarrowPlacementModifiers();
            testIssue914BiomeModifiersAndLoaderNamespaces();
            testIssue945MarrowRecipeConditions();
            testIssue984McrtTriggerValidationAndAdvancementDiagnostics();

            testChunkIngestHeaderAndLayout(backend);
            testChunkIngestRoundTripAllModes(backend);
            testChunkIngestWrapAndOverflow(backend);
            testChunkIngestValidationAndCorruption(backend);
        } finally {
            backend.shutdown();
        }

        System.out.println(
            "[VirtualPackV2Test] ALL PASS (" + checksPassed + " checks, backend=" + backend.backendName() + ")"
        );
    }

    private static void testMultiSlotPrecedence() {
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_1_21_1);
        checkEq(0, vp.mountedSlotCount(), "initial mountedSlotCount");

        VfsSection s0 = buildVfs(
            entry("assets/ember/textures/block/a.png", "slot0-a"),
            entry("data/ember/recipes/smelt.json", "{\"slot\":0}"),
            entry("assets/ember/empty.bin", "")
        );
        VfsSection s1 = buildVfs(
            entry("assets/ember/textures/block/a.png", "slot1-a"),
            entry("assets/ember/textures/block/b.png", "slot1-b"),
            entry("data/ember/recipes/smelt.json", "{\"slot\":1}"),
            entry("data/ember/recipes/only1.json", "{\"only\":1}")
        );
        VfsSection s15 = buildVfs(
            entry("assets/ember/textures/block/a.png", "slot15-a"),
            entry("assets/ember/textures/block/b.png", "slot15-b"),
            entry("assets/ember/textures/block/c.png", "slot15-c")
        );

        vp.mountSlot(0, s0.vfs, s0.arena);
        vp.mountSlot(1, s1.vfs, s1.arena);
        vp.mountSlot(15, s15.vfs, s15.arena);
        checkEq(3, vp.mountedSlotCount(), "mountedSlotCount after 3 mounts");
        check(vp.isSlotMounted(0) && vp.isSlotMounted(1) && vp.isSlotMounted(15), "slots mounted");
        check(!vp.isSlotMounted(2), "slot 2 unmounted");
        checkEq(3, vp.slotEntryCount(0), "slot 0 entry count");

        checkStr("slot0-a", vp.getResource(false, "ember", "textures/block/a.png"), "slot 0 wins over 1 and 15");
        checkStr("slot1-b", vp.getResource(false, "ember", "textures/block/b.png"), "slot 1 wins over 15");
        checkStr("slot15-c", vp.getResource(false, "ember", "textures/block/c.png"), "slot 15 fallback");
        checkStr("{\"slot\":0}", vp.getResource(true, "ember", "recipes/smelt.json"), "slot 0 data wins");
        checkStr("{\"only\":1}", vp.getResource(true, "ember", "recipes/only1.json"), "slot 1 data fallback");

        byte[] empty = vp.getResource(false, "ember", "empty.bin");
        check(empty != null && empty.length == 0, "0-byte asset returns non-null empty array");
        check(vp.resourceExists(false, "ember", "empty.bin"), "resourceExists true for 0-byte asset");
        check(!vp.resourceExists(false, "ember", "missing.bin"), "resourceExists false for missing");

        // Unmounting slot 0 reveals slot 1 immediately.
        vp.unmountSlot(0);
        checkEq(2, vp.mountedSlotCount(), "mountedSlotCount after unmount 0");
        checkStr("slot1-a", vp.getResource(false, "ember", "textures/block/a.png"), "slot 1 revealed after unmount 0");
        checkStr("{\"slot\":1}", vp.getResource(true, "ember", "recipes/smelt.json"), "slot 1 data revealed");

        // Replacing slot 15 updates data.
        VfsSection s15New = buildVfs(entry("assets/ember/textures/block/c.png", "slot15-new"));
        vp.mountSlot(15, s15New.vfs, s15New.arena);
        checkStr("slot15-new", vp.getResource(false, "ember", "textures/block/c.png"), "slot 15 replaced");

        // Slots 16, 255, 300, and 1023 (beyond the old 16- and 256-slot caps) are valid.
        vp.mountSlot(16, s0.vfs, s0.arena);
        vp.mountSlot(255, s15New.vfs, s15New.arena);
        vp.mountSlot(300, s0.vfs, s0.arena);
        vp.mountSlot(1023, s15New.vfs, s15New.arena);
        check(vp.isSlotMounted(16) && vp.isSlotMounted(255) && vp.isSlotMounted(300) && vp.isSlotMounted(1023),
            "slots 16, 255, 300, and 1023 mounted");
        vp.unmountSlot(16);
        vp.unmountSlot(255);
        vp.unmountSlot(300);
        vp.unmountSlot(1023);

        // Invalid slot bounds throw IllegalArgumentException.
        expectIae(new Runnable() {
            @Override public void run() { vp.mountSlot(-1, s0.vfs, s0.arena); }
        }, "slot -1");
        expectIae(new Runnable() {
            @Override public void run() { vp.mountSlot(1024, s0.vfs, s0.arena); }
        }, "slot 1024");
        expectIae(new Runnable() {
            @Override public void run() { vp.unmountSlot(1024); }
        }, "unmount 1024");

        vp.clear();
        checkEq(0, vp.mountedSlotCount(), "clear empties all slots");
        check(vp.getResource(false, "ember", "textures/block/b.png") == null, "cleared pack returns null");
    }

    private static void testAssetsVsDataNamespacesAndListing() {
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_1_7_10);
        VfsSection s0 = buildVfs(
            entry("assets/ember/equipment", "exact-file"),
            entry("assets/ember/equipment-dash", "dash-sibling"),
            entry("assets/ember/equipment.json", "dot-sibling"),
            entry("assets/ember/equipment/a.json", "slot0-eq-a"),
            entry("assets/ember/equipment_extra/x.json", "extra-sibling"),
            entry("assets/alpha/lang/en_us.json", "{}"),
            entry("legacyns:textures/icon.png", "legacy-icon"),
            entry("data/c/tags/item/ingots.json", "{\"values\":[]}"),
            entry("data/ember/recipes/alloy.json", "{\"r\":0}"),
            entry("pack.mcmeta", "{\"pack\":{\"pack_format\":1,\"description\":\"custom\"}}")
        );
        VfsSection s1 = buildVfs(
            entry("assets/ember/equipment/a.json", "slot1-eq-a-shadowed"),
            entry("assets/ember/equipment/z.json", "slot1-eq-z"),
            entry("data/minecraft/tags/block/mineable.json", "{\"values\":[]}"),
            entry("data/ember/recipes/alloy.json", "{\"r\":1}"),
            entry("data/ember/loot_table/chest.json", "{\"pools\":[]}"),
            // Malformed/unsafe entries that must be filtered out of namespaces and listings.
            entry("assets/../evil/x.png", "bad"),
            entry("assets/ember/../../secret.png", "bad"),
            entry("data/bad:ns/x.json", "bad"),
            entry("assets/ember//dup.png", "bad"),
            entry("assets/ember/", "bad"),
            entry(":missingns.png", "bad"),
            entry("ember:/lead.png", "bad"),
            entryRaw(new byte[] { 'a','s','s','e','t','s','/', (byte) 0xFF, '/', 'x' }, "bad-utf8".getBytes(StandardCharsets.UTF_8)),
            entryRaw(new byte[] { 'd','a','t','a','/', 'e','m','b','e','r','/', (byte) 0xC0, (byte) 0xAF }, "overlong".getBytes(StandardCharsets.UTF_8))
        );

        vp.mountSlot(0, s0.vfs, s0.arena);
        vp.mountSlot(1, s1.vfs, s1.arena);
        vp.setExtraNamespaces(false, Arrays.asList("zeta", "", "..", "a/b", "a:b", "a\0b"));
        vp.setExtraNamespaces(true, Arrays.asList("server_extra", "../nope"));

        // Verify data/* is preserved even on 1.7.10 (fixing VirtualPack17 dropping data/*).
        checkEq(
            setOf("alpha", "ember", "legacyns", "zeta"),
            vp.getNamespaces(false),
            "client namespaces sorted and filtered"
        );
        checkEq(
            setOf("c", "ember", "minecraft", "server_extra"),
            vp.getNamespaces(true),
            "server data namespaces sorted and preserved"
        );
        check(vp.skippedInvalidEntryCount() >= 9, "skipped malformed/unsafe VFS entries: " + vp.skippedInvalidEntryCount());

        // Prefix without trailing slash matches exact + directory descendants, excluding '-' / '.' / '_' siblings.
        final Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources("ember", "equipment", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String path, byte[] data) {
                listed.put(path, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq(
            Arrays.asList("equipment", "equipment/a.json", "equipment/z.json"),
            new ArrayList<String>(listed.keySet()),
            "listResources exact + children in sorted order"
        );
        checkEq("exact-file", listed.get("equipment"), "listResources exact payload");
        checkEq("slot0-eq-a", listed.get("equipment/a.json"), "listResources slot 0 wins");
        checkEq("slot1-eq-z", listed.get("equipment/z.json"), "listResources includes slot 1");

        // Prefix with trailing slash excludes exact file.
        checkEq(
            Arrays.asList("equipment/a.json", "equipment/z.json"),
            vp.listPaths(false, "ember", "equipment/"),
            "listPaths trailing slash excludes exact file"
        );

        // Data domain listing.
        final Map<String, String> dataListed = new LinkedHashMap<String, String>();
        vp.listResources(true, "ember", "", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String path, byte[] data) {
                dataListed.put(path, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq(
            Arrays.asList("loot_table/chest.json", "recipes/alloy.json"),
            new ArrayList<String>(dataListed.keySet()),
            "listResources data domain sorted"
        );
        checkEq("{\"r\":0}", dataListed.get("recipes/alloy.json"), "listResources data slot 0 wins");
        checkStr("{\"values\":[]}", vp.getResource(true, "c", "tags/item/ingots.json"), "data tag lookup on 1.7.10");

        // Legacy ns:path works only in assets domain, not data domain.
        checkStr("legacy-icon", vp.getResource(false, "legacyns", "textures/icon.png"), "legacy colon asset");
        check(vp.getResource(true, "legacyns", "textures/icon.png") == null, "legacy colon not served in data");
        checkEq(
            Collections.singletonList("textures/icon.png"),
            vp.listPaths(false, "legacyns", "textures"),
            "legacy colon listed"
        );

        // Returned namespace sets are unmodifiable.
        boolean threw = false;
        try {
            vp.getNamespaces(true).add("mutate");
        } catch (UnsupportedOperationException expected) {
            threw = true;
        }
        check(threw, "getNamespaces returns unmodifiable set");
    }

    private static void testLegacy17PluralFallbackAndMcmeta() throws IOException {
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        check(vp17.isLegacyPluralFallbackEnabled(), "1.7.10 enables plural fallback");

        VfsSection s0 = buildVfs(
            entry("assets/ember/textures/item/ingot.png", "ingot-png"),
            entry("assets/ember/textures/item/ingot.png.mcmeta", "{\"animation\":{\"frametime\":2}}"),
            entry("assets/ember/textures/block/sub/ore.png", "ore-png"),
            entry("assets/ember/textures/block/sub/ore.png.mcmeta", "{\"animation\":{\"frametime\":4}}"),
            entry("assets/ember/textures/items/exact.png", "exact-plural"),
            entry("assets/ember/textures/item/exact.png", "exact-singular"),
            entry("assets/ember/textures/item/shared.png", "slot0-singular"),
            entry("data/ember/textures/item/ingot.png", "data-singular")
        );
        VfsSection s1 = buildVfs(
            entry("assets/ember/textures/items/shared.png", "slot1-plural")
        );
        vp17.mountSlot(0, s0.vfs, s0.arena);
        vp17.mountSlot(1, s1.vfs, s1.arena);

        checkStr("ingot-png", vp17.getResource(false, "ember", "textures/items/ingot.png"), "items->item .png");
        checkStr(
            "{\"animation\":{\"frametime\":2}}",
            vp17.getResource(false, "ember", "textures/items/ingot.png.mcmeta"),
            "items->item .png.mcmeta"
        );
        checkStr("ore-png", vp17.getResource(false, "ember", "textures/blocks/sub/ore.png"), "blocks->block nested .png");
        checkStr(
            "{\"animation\":{\"frametime\":4}}",
            vp17.getResource(false, "ember", "textures/blocks/sub/ore.png.mcmeta"),
            "blocks->block nested .png.mcmeta"
        );
        check(vp17.resourceExists(false, "ember", "textures/blocks/sub/ore.png.mcmeta"), "resourceExists via plural fallback");
        checkStr("exact-plural", vp17.getResource(false, "ember", "textures/items/exact.png"), "exact plural wins in slot");
        checkStr("slot0-singular", vp17.getResource(false, "ember", "textures/items/shared.png"), "slot 0 beats slot 1 plural");
        check(vp17.getResource(true, "ember", "textures/items/ingot.png") == null, "no plural fallback in data/");

        // openResource stream check.
        try (InputStream in = vp17.openResource(false, "ember", "textures/items/ingot.png")) {
            check(in != null, "openResource non-null");
            byte[] buf = new byte[9];
            checkEq(9, in.read(buf), "openResource read len");
            checkStr("ingot-png", buf, "openResource content");
        }
        check(vp17.openResource(false, "ember", "textures/items/nope.png") == null, "openResource missing null");

        // Disabled by default on 1.21.1 and 26.1.2.
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp21.mountSlot(0, s0.vfs, s0.arena);
        vp26.mountSlot(0, s0.vfs, s0.arena);
        check(!vp21.isLegacyPluralFallbackEnabled() && !vp26.isLegacyPluralFallbackEnabled(), "modern disables plural fallback");
        check(vp21.getResource(false, "ember", "textures/items/ingot.png") == null, "1.21.1 no plural fallback");
        check(vp26.getResource(false, "ember", "textures/blocks/sub/ore.png") == null, "26.1.2 no plural fallback");
        checkStr("ingot-png", vp21.getResource(false, "ember", "textures/item/ingot.png"), "1.21.1 direct singular");

        // Winning-slot isolation for 1.7.10 .png.mcmeta: a static PNG in slot 0 must never inherit
        // animation metadata from slot 1 (direct plural, flat singular, extended nested, or orphan mcmeta).
        VirtualPackV2 vp17Iso = new VirtualPackV2(HostAbi.MC_1_7_10);
        VfsSection iso0 = buildVfs(
            entry("assets/ember/textures/item/static_flat.png", "s0-flat"),
            entry("assets/ember/textures/items/static_exact.png", "s0-exact"),
            entry("assets/ember/textures/block/static_nest/front.png", "s0-nest"),
            entry("assets/ember/textures/item/both_anim.png", "s0-anim"),
            entry("assets/ember/textures/item/both_anim.png.mcmeta", "s0-meta"),
            entry("assets/ember/textures/item/orphan_meta.png.mcmeta", "s0-orphan-meta")
        );
        VfsSection iso1 = buildVfs(
            entry("assets/ember/textures/item/static_flat.png", "s1-flat"),
            entry("assets/ember/textures/item/static_flat.png.mcmeta", "s1-flat-meta"),
            entry("assets/ember/textures/items/static_exact.png", "s1-exact"),
            entry("assets/ember/textures/items/static_exact.png.mcmeta", "s1-exact-meta"),
            entry("assets/ember/textures/block/static_nest/front.png", "s1-nest"),
            entry("assets/ember/textures/block/static_nest/front.png.mcmeta", "s1-nest-meta"),
            entry("assets/ember/textures/item/both_anim.png", "s1-anim"),
            entry("assets/ember/textures/item/both_anim.png.mcmeta", "s1-meta"),
            entry("assets/ember/textures/item/orphan_meta.png", "s1-orphan-png"),
            entry("assets/ember/textures/item/slot1_only.png", "s1-only-png"),
            entry("assets/ember/textures/item/slot1_only.png.mcmeta", "s1-only-meta")
        );
        vp17Iso.mountSlot(0, iso0.vfs, iso0.arena);
        vp17Iso.mountSlot(1, iso1.vfs, iso1.arena);
        checkStr("s0-flat", vp17Iso.getResource(false, "ember", "textures/items/static_flat.png"), "slot0 flat png wins");
        check(vp17Iso.getResource(false, "ember", "textures/items/static_flat.png.mcmeta") == null, "slot0 static flat does not inherit slot1 mcmeta");
        check(!vp17Iso.resourceExists(false, "ember", "textures/items/static_flat.png.mcmeta"), "slot0 static flat resourceExists false for slot1 mcmeta");
        checkStr("s0-exact", vp17Iso.getResource(false, "ember", "textures/items/static_exact.png"), "slot0 exact png wins");
        check(vp17Iso.getResource(false, "ember", "textures/items/static_exact.png.mcmeta") == null, "slot0 static exact does not inherit slot1 mcmeta");
        check(!vp17Iso.resourceExists(false, "ember", "textures/items/static_exact.png.mcmeta"), "slot0 static exact resourceExists false for slot1 mcmeta");
        checkStr("s0-nest", vp17Iso.getResource(false, "ember", "textures/blocks/static_nest.png"), "slot0 extended nested png wins");
        check(vp17Iso.getResource(false, "ember", "textures/blocks/static_nest.png.mcmeta") == null, "slot0 static nested does not inherit slot1 mcmeta");
        check(!vp17Iso.resourceExists(false, "ember", "textures/blocks/static_nest.png.mcmeta"), "slot0 static nested resourceExists false for slot1 mcmeta");
        checkStr("s0-meta", vp17Iso.getResource(false, "ember", "textures/items/both_anim.png.mcmeta"), "slot0 mcmeta returned when both png and mcmeta in slot0");
        check(vp17Iso.resourceExists(false, "ember", "textures/items/both_anim.png.mcmeta"), "slot0 mcmeta resourceExists true");
        checkStr("s1-orphan-png", vp17Iso.getResource(false, "ember", "textures/items/orphan_meta.png"), "slot1 png wins when slot0 only has mcmeta");
        check(vp17Iso.getResource(false, "ember", "textures/items/orphan_meta.png.mcmeta") == null, "slot1 static png does not inherit slot0 orphan mcmeta");
        check(!vp17Iso.resourceExists(false, "ember", "textures/items/orphan_meta.png.mcmeta"), "slot1 static png resourceExists false for slot0 orphan mcmeta");
        checkStr("s1-only-png", vp17Iso.getResource(false, "ember", "textures/items/slot1_only.png"), "slot1-only png returned");
        checkStr("s1-only-meta", vp17Iso.getResource(false, "ember", "textures/items/slot1_only.png.mcmeta"), "slot1-only mcmeta returned from same slot1");
        check(vp17Iso.resourceExists(false, "ember", "textures/items/slot1_only.png.mcmeta"), "slot1-only mcmeta resourceExists true");
    }

    private static void testLegacy17ExtendedNestedTextureFallback() throws IOException {
        List<RawEntry> entries = new ArrayList<RawEntry>();

        // Step 1: priority order (front > layer0 > all > ...), #var alias (multi-hop + parent),
        // skipping higher-priority texture absent from VFS, custom key fallback, minecraft: in VFS.
        entries.add(entry("assets/demo/models/block/prio_front.json",
            "{\"parent\":\"minecraft:block/cube\",\"textures\":{\"0\":\"demo:block/t0\",\"particle\":\"demo:block/tp\",\"front\":\"demo:block/tf\",\"all\":\"demo:block/ta\"}}"));
        entries.add(entry("assets/demo/textures/block/t0.png", "t0"));
        entries.add(entry("assets/demo/textures/block/tp.png", "tp"));
        entries.add(entry("assets/demo/textures/block/tf.png", "tf"));
        entries.add(entry("assets/demo/textures/block/ta.png", "ta"));

        entries.add(entry("assets/demo/models/block/prio_skip_missing.json",
            "{\"textures\":{\"front\":\"demo:block/nope\",\"layer0\":\"demo:block/tl0\",\"all\":\"demo:block/ta\"}}"));
        entries.add(entry("assets/demo/textures/block/tl0.png", "tl0"));

        entries.add(entry("assets/demo/models/block/prio_custom.json",
            "{\"textures\":{\"custom_slot\":\"demo:block/tcustom\"}}"));
        entries.add(entry("assets/demo/textures/block/tcustom.png", "tcustom"));

        entries.add(entry("assets/demo/models/block/alias_chain.json",
            "{\"parent\":\"demo:block/alias_parent\",\"textures\":{\"front\":\"#mid\",\"mid\":\"#from_parent\"}}"));
        entries.add(entry("assets/demo/models/block/alias_parent.json",
            "{\"textures\":{\"from_parent\":\"demo:block/talias\",\"all\":\"demo:block/ta\"}}"));
        entries.add(entry("assets/demo/textures/block/talias.png", "talias"));

        entries.add(entry("assets/demo/models/block/alias_cycle.json",
            "{\"textures\":{\"front\":\"#a\",\"a\":\"#b\",\"b\":\"#front\"}}"));

        // Child overrides parent texture key.
        entries.add(entry("assets/demo/models/block/child_override.json",
            "{\"parent\":\"demo:block/parent_base\",\"textures\":{\"front\":\"demo:block/tchild\"}}"));
        entries.add(entry("assets/demo/models/block/parent_base.json",
            "{\"textures\":{\"front\":\"demo:block/tparent\"}}"));
        entries.add(entry("assets/demo/textures/block/tchild.png", "tchild"));
        entries.add(entry("assets/demo/textures/block/tparent.png", "tparent"));

        // Parent chain exact depth 16 (ok) vs depth 17 (rejected) vs cycle (safe null).
        entries.add(entry("assets/demo/textures/block/depth16_ok.png", "d16"));
        entries.add(entry("assets/demo/textures/block/depth17_no.png", "d17"));
        for (int i = 0; i < 16; i++) {
            entries.add(entry("assets/demo/models/block/chain16_" + i + ".json",
                "{\"parent\":\"demo:block/chain16_" + (i + 1) + "\"}"));
        }
        entries.add(entry("assets/demo/models/block/chain16_16.json",
            "{\"textures\":{\"all\":\"demo:block/depth16_ok\"}}"));
        for (int i = 0; i < 17; i++) {
            entries.add(entry("assets/demo/models/block/chain17_" + i + ".json",
                "{\"parent\":\"demo:block/chain17_" + (i + 1) + "\"}"));
        }
        entries.add(entry("assets/demo/models/block/chain17_17.json",
            "{\"textures\":{\"all\":\"demo:block/depth17_no\"}}"));
        entries.add(entry("assets/demo/models/block/pcyc_a.json", "{\"parent\":\"demo:block/pcyc_b\"}"));
        entries.add(entry("assets/demo/models/block/pcyc_b.json", "{\"parent\":\"demo:block/pcyc_a\"}"));

        // Cross-namespace minecraft: texture present in VFS (and unqualified default namespace) vs absent.
        entries.add(entry("assets/demo/models/block/mc_present.json",
            "{\"textures\":{\"all\":\"minecraft:block/custom_stone\"}}"));
        entries.add(entry("assets/demo/models/block/mc_unqual.json",
            "{\"textures\":{\"all\":\"block/custom_stone\"}}"));
        entries.add(entry("assets/demo/models/block/mc_absent.json",
            "{\"textures\":{\"all\":\"minecraft:block/not_in_vfs\"}}"));
        entries.add(entry("assets/minecraft/textures/block/custom_stone.png", "mc-stone"));

        // Unsafe texture reference in model JSON rejected.
        entries.add(entry("assets/demo/models/block/unsafe_ref.json",
            "{\"textures\":{\"all\":\"demo:../../secret\"}}"));

        // marrow_fallback model variant (both standalone and overriding custom loader).
        entries.add(entry("assets/demo/models/marrow_fallback/block/fb_only.json",
            "{\"textures\":{\"all\":\"demo:block/tfb_only\"}}"));
        entries.add(entry("assets/demo/textures/block/tfb_only.png", "fb-only"));
        entries.add(entry("assets/demo/models/block/fb_custom.json",
            "{\"loader\":\"demo:special\"}"));
        entries.add(entry("assets/demo/models/marrow_fallback/block/fb_custom.json",
            "{\"textures\":{\"front\":\"demo:block/tfb_custom\"}}"));
        entries.add(entry("assets/demo/textures/block/tfb_custom.png", "fb-custom"));

        // Composite children and modloaded else/model/if (reusing normalized model helper).
        entries.add(entry("assets/demo/models/block/modloaded_blk.json",
            "{\"loader\":\"endercore:modloaded\",\"if\":{\"textures\":{\"all\":\"demo:block/tparent\"}},\"else\":{\"textures\":{\"all\":\"demo:block/telse\"}}}"));
        entries.add(entry("assets/demo/textures/block/telse.png", "telse"));
        entries.add(entry("assets/demo/models/block/plain_children.json",
            "{\"parent\":\"minecraft:block/block\",\"children\":{\"face\":{\"textures\":{\"front\":\"demo:block/tch\"}}}}"));
        entries.add(entry("assets/demo/textures/block/tch.png", "tch"));

        // Item model with layer0 and with vanilla overrides.
        entries.add(entry("assets/demo/models/item/wand.json",
            "{\"parent\":\"item/generated\",\"textures\":{\"layer0\":\"demo:item/tools/wand_tex\"}}"));
        entries.add(entry("assets/demo/textures/item/tools/wand_tex.png", "wand-png"));
        entries.add(entry("assets/demo/models/item/scanner.json",
            "{\"parent\":\"item/generated\",\"overrides\":[{\"predicate\":{\"demo:on\":0},\"model\":\"demo:item/scanner_off\"}]}"));
        entries.add(entry("assets/demo/models/item/scanner_off.json",
            "{\"textures\":{\"layer0\":\"demo:item/scanner/off\"}}"));
        entries.add(entry("assets/demo/textures/item/scanner/off.png", "scan-off"));

        // Step 2: blockstate variants (first variant, weighted array, skip missing) and multipart.
        entries.add(entry("assets/demo/blockstates/bs_var.json",
            "{\"variants\":{\"facing=north\":{\"model\":\"demo:block/bs_first\"},\"facing=south\":{\"model\":\"demo:block/bs_second\"}}}"));
        entries.add(entry("assets/demo/models/block/bs_first.json",
            "{\"textures\":{\"all\":\"demo:block/bs1\"}}"));
        entries.add(entry("assets/demo/models/block/bs_second.json",
            "{\"textures\":{\"all\":\"demo:block/bs2\"}}"));
        entries.add(entry("assets/demo/textures/block/bs1.png", "bs1"));
        entries.add(entry("assets/demo/textures/block/bs2.png", "bs2"));

        entries.add(entry("assets/demo/blockstates/bs_skip_and_arr.json",
            "{\"variants\":{\"a\":{\"model\":\"demo:block/does_not_exist\"},\"b\":[{\"model\":\"demo:block/bs_second\"}]}}"));

        entries.add(entry("assets/demo/blockstates/bs_multi.json",
            "{\"multipart\":[{\"apply\":{\"model\":\"demo:block/bs_second\"}},{\"apply\":[{\"model\":\"demo:block/bs_first\"}]}]}"));

        // Step 3: nested directory probes and 16 canonical dyed <color>_<family> prefixes.
        entries.add(entry("assets/demo/textures/block/nest_prio/front.png", "np-front"));
        entries.add(entry("assets/demo/textures/block/nest_prio/front_active.png", "np-fa"));
        entries.add(entry("assets/demo/textures/block/nest_prio/0.png", "np-0"));
        entries.add(entry("assets/demo/textures/block/nest_zero/0.png", "nz-0"));

        String[] dyes = {
            "white", "orange", "magenta", "light_blue",
            "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue",
            "brown", "green", "red", "black"
        };
        for (int i = 0; i < dyes.length; i++) {
            entries.add(entry("assets/demo/textures/block/grid/" + dyes[i] + ".png", "grid-" + dyes[i]));
        }
        entries.add(entry("assets/demo/textures/block/lamp/base.png", "lamp-base"));
        entries.add(entry("assets/demo/textures/block/lamp/front.png", "lamp-front"));
        entries.add(entry("assets/demo/textures/block/case/all.png", "case-all"));
        entries.add(entry("assets/demo/textures/block/grid/octarine.png", "grid-octarine"));

        // Step 4: cross-folder fallback for block-items (flat block, model, blockstate, nested, dyed).
        entries.add(entry("assets/demo/textures/block/flat_blk.png", "flat-blk"));
        entries.add(entry("assets/demo/models/item/prio_front.json",
            "{\"textures\":{\"layer0\":\"demo:item/prio_front_icon\"}}"));
        entries.add(entry("assets/demo/textures/item/prio_front_icon.png", "prio-item-icon"));

        // Block with empty/deferred block model or blockstate-only custom loader uses models/item/<id>.json;
        // missing block (neither block model nor blockstate) does not.
        entries.add(entry("assets/demo/models/block/ber_chest.json",
            "{\"parent\":\"builtin/entity\"}"));
        entries.add(entry("assets/demo/models/item/ber_chest.json",
            "{\"textures\":{\"all\":\"demo:block/models/ber_chest\"}}"));
        entries.add(entry("assets/demo/textures/block/models/ber_chest.png", "ber-chest"));
        entries.add(entry("assets/demo/blockstates/bs_custom_blk.json",
            "{\"variants\":{\"\":{\"model\":\"demo:block/custom_loader_only\"}}}"));
        entries.add(entry("assets/demo/models/block/custom_loader_only.json",
            "{\"loader\":\"demo:dynamic\"}"));
        entries.add(entry("assets/demo/models/item/bs_custom_blk.json",
            "{\"textures\":{\"cable\":\"demo:block/custom_blk_tex\"}}"));
        entries.add(entry("assets/demo/textures/block/custom_blk_tex.png", "custom-blk-tex"));

        // .png.mcmeta pairing with resolved target ONLY (no orphan/mismatched mcmeta).
        entries.add(entry("assets/demo/textures/block/anim_blk/front.png", "anim-front"));
        entries.add(entry("assets/demo/textures/block/anim_blk/front.png.mcmeta", "anim-front-meta"));
        entries.add(entry("assets/demo/textures/block/static_blk/front.png", "static-front"));
        entries.add(entry("assets/demo/textures/block/static_blk.png.mcmeta", "orphan-flat-meta"));
        entries.add(entry("assets/demo/textures/blocks/static_blk.png.mcmeta", "orphan-plural-meta"));
        entries.add(entry("assets/demo/textures/block/static_blk/active.png", "active-png"));
        entries.add(entry("assets/demo/textures/block/static_blk/active.png.mcmeta", "active-meta"));
        entries.add(entry("assets/demo/textures/blocks/exact_static.png", "exact-static"));
        entries.add(entry("assets/demo/textures/block/exact_static.png", "sing-anim"));
        entries.add(entry("assets/demo/textures/block/exact_static.png.mcmeta", "sing-anim-meta"));
        entries.add(entry("assets/demo/models/block/cross_anim.json",
            "{\"textures\":{\"all\":\"other:liquid/glow\"}}"));
        entries.add(entry("assets/other/textures/liquid/glow.png", "glow-png"));
        entries.add(entry("assets/other/textures/liquid/glow.png.mcmeta", "glow-meta"));

        // Malformed JSON model falls through safely to nested probe.
        entries.add(entry("assets/demo/models/block/bad_json.json", "{not valid json"));
        entries.add(entry("assets/demo/textures/block/bad_json/base.png", "bad-json-base"));

        VfsSection sec = buildVfsList(entries);
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17.mountSlot(0, sec.vfs, sec.arena);

        // Step 1 assertions.
        checkStr("tf", vp17.getResource(false, "demo", "textures/blocks/prio_front.png"), "priority front wins");
        check(vp17.resourceExists(false, "demo", "textures/blocks/prio_front.png"), "resourceExists via model");
        checkStr("tl0", vp17.getResource(false, "demo", "textures/blocks/prio_skip_missing.png"), "skip missing front, pick layer0");
        checkStr("tcustom", vp17.getResource(false, "demo", "textures/blocks/prio_custom.png"), "fallback to first valid custom key");
        checkStr("talias", vp17.getResource(false, "demo", "textures/blocks/alias_chain.png"), "#var alias resolved across parent");
        check(vp17.getResource(false, "demo", "textures/blocks/alias_cycle.png") == null, "#var alias cycle returns null");
        checkStr("tchild", vp17.getResource(false, "demo", "textures/blocks/child_override.png"), "child overrides parent texture");
        checkStr("d16", vp17.getResource(false, "demo", "textures/blocks/chain16_0.png"), "parent chain depth 16 succeeds");
        check(vp17.getResource(false, "demo", "textures/blocks/chain17_0.png") == null, "parent chain depth 17 stopped");
        check(vp17.getResource(false, "demo", "textures/blocks/pcyc_a.png") == null, "parent cycle returns null");
        checkStr("mc-stone", vp17.getResource(false, "demo", "textures/blocks/mc_present.png"), "minecraft: texture in VFS");
        checkStr("mc-stone", vp17.getResource(false, "demo", "textures/blocks/mc_unqual.png"), "unqualified texture defaults to minecraft:");
        check(vp17.getResource(false, "demo", "textures/blocks/mc_absent.png") == null, "minecraft: texture absent from VFS returns null");
        check(vp17.getResource(false, "demo", "textures/blocks/unsafe_ref.png") == null, "unsafe traversal texture ref rejected");
        checkStr("fb-only", vp17.getResource(false, "demo", "textures/blocks/fb_only.png"), "standalone marrow_fallback model");
        checkStr("fb-custom", vp17.getResource(false, "demo", "textures/blocks/fb_custom.png"), "custom loader marrow_fallback model");
        checkStr("telse", vp17.getResource(false, "demo", "textures/blocks/modloaded_blk.png"), "modloaded prefers else branch");
        checkStr("tch", vp17.getResource(false, "demo", "textures/blocks/plain_children.png"), "children sub-model texture");
        checkStr("wand-png", vp17.getResource(false, "demo", "textures/items/wand.png"), "item model layer0");
        checkStr("scan-off", vp17.getResource(false, "demo", "textures/items/scanner.png"), "item model overrides");
        checkStr("bad-json-base", vp17.getResource(false, "demo", "textures/blocks/bad_json.png"), "malformed JSON falls through to Step 3");
        checkStr("ber-chest", vp17.getResource(false, "demo", "textures/blocks/ber_chest.png"), "empty builtin/entity block model uses item model");
        checkStr("custom-blk-tex", vp17.getResource(false, "demo", "textures/blocks/bs_custom_blk.png"), "blockstate-only custom loader block uses item model");
        check(vp17.getResource(false, "demo", "textures/blocks/wand.png") == null, "missing block does not resolve to item-only model");

        // Step 2 assertions.
        checkStr("bs1", vp17.getResource(false, "demo", "textures/blocks/bs_var.png"), "blockstate first variant wins");
        checkStr("bs2", vp17.getResource(false, "demo", "textures/blocks/bs_skip_and_arr.png"), "blockstate skips missing model and reads array");
        checkStr("bs2", vp17.getResource(false, "demo", "textures/blocks/bs_multi.png"), "blockstate multipart apply model");

        // Step 3 assertions.
        checkStr("np-front", vp17.getResource(false, "demo", "textures/blocks/nest_prio.png"), "nested probe front beats front_active and 0");
        checkStr("nz-0", vp17.getResource(false, "demo", "textures/blocks/nest_zero.png"), "nested probe 0");
        for (int i = 0; i < dyes.length; i++) {
            checkStr("grid-" + dyes[i], vp17.getResource(false, "demo", "textures/blocks/" + dyes[i] + "_grid.png"),
                "dyed 16-prefix probe: " + dyes[i]);
        }
        checkStr("lamp-base", vp17.getResource(false, "demo", "textures/blocks/red_lamp.png"), "dyed family base fallback beats front");
        checkStr("case-all", vp17.getResource(false, "demo", "textures/blocks/light_blue_case.png"), "dyed family all fallback");
        check(vp17.getResource(false, "demo", "textures/blocks/octarine_grid.png") == null, "non-dye prefix does not match family probe");
        check(vp17.getResource(false, "demo", "textures/blocks/red_../x.png") == null, "traversal after stripping dye prefix rejected");

        // Step 4 assertions.
        checkStr("flat-blk", vp17.getResource(false, "demo", "textures/items/flat_blk.png"), "item->block flat texture fallback");
        checkStr("talias", vp17.getResource(false, "demo", "textures/items/alias_chain.png"), "item->block Step 1 model fallback");
        checkStr("bs1", vp17.getResource(false, "demo", "textures/items/bs_var.png"), "item->block Step 2 blockstate fallback");
        checkStr("np-front", vp17.getResource(false, "demo", "textures/items/nest_prio.png"), "item->block Step 3 nested fallback");
        checkStr("grid-red", vp17.getResource(false, "demo", "textures/items/red_grid.png"), "item->block Step 3 dyed fallback");
        checkStr("prio-item-icon", vp17.getResource(false, "demo", "textures/items/prio_front.png"), "item model takes precedence over block fallback");

        // .png.mcmeta pairing assertions.
        checkStr("anim-front-meta", vp17.getResource(false, "demo", "textures/blocks/anim_blk.png.mcmeta"), "mcmeta paired with resolved nested PNG");
        check(vp17.resourceExists(false, "demo", "textures/blocks/anim_blk.png.mcmeta"), "resourceExists true for paired mcmeta");
        checkStr("static-front", vp17.getResource(false, "demo", "textures/blocks/static_blk.png"), "static nested PNG resolved");
        check(vp17.getResource(false, "demo", "textures/blocks/static_blk.png.mcmeta") == null, "static fallback never inherits orphan/mismatched mcmeta");
        check(!vp17.resourceExists(false, "demo", "textures/blocks/static_blk.png.mcmeta"), "resourceExists false for mismatched mcmeta");
        checkStr("exact-static", vp17.getResource(false, "demo", "textures/blocks/exact_static.png"), "exact plural PNG wins");
        check(vp17.getResource(false, "demo", "textures/blocks/exact_static.png.mcmeta") == null, "exact plural PNG does not inherit singular mcmeta");
        checkStr("glow-meta", vp17.getResource(false, "demo", "textures/blocks/cross_anim.png.mcmeta"), "cross-namespace resolved mcmeta paired");
        checkStr("anim-front-meta", vp17.getResource(false, "demo", "textures/items/anim_blk.png.mcmeta"), "item->block resolved mcmeta paired");

        // openResource parity check.
        try (InputStream in = vp17.openResource(false, "demo", "textures/blocks/red_grid.png")) {
            check(in != null, "openResource extended hit non-null");
            byte[] buf = new byte[8];
            checkEq(8, in.read(buf), "openResource extended hit len");
            checkStr("grid-red", buf, "openResource extended hit content");
        }

        // Negative & positive cache O(1) reuse + invalidation + bound.
        vp17.invalidateIndex();
        checkEq(0, vp17.legacyTextureCacheSize(), "cache cleared on invalidateIndex");
        checkEq(0, vp17.legacyTextureResolveCount(), "resolve count cleared on invalidateIndex");

        check(vp17.getResource(false, "demo", "textures/blocks/totally_missing.png") == null, "first miss null");
        checkEq(1, vp17.legacyTextureResolveCount(), "first miss executes resolver once");
        checkEq(1, vp17.legacyTextureCacheSize(), "first miss stored in cache");
        check(vp17.getResource(false, "demo", "textures/blocks/totally_missing.png") == null, "repeat getResource miss null");
        check(!vp17.resourceExists(false, "demo", "textures/blocks/totally_missing.png"), "repeat resourceExists miss false");
        check(vp17.getResource(false, "demo", "textures/blocks/totally_missing.png.mcmeta") == null, "mcmeta on cached miss null");
        check(!vp17.resourceExists(false, "demo", "textures/blocks/totally_missing.png.mcmeta"), "resourceExists mcmeta on cached miss false");
        checkEq(1, vp17.legacyTextureResolveCount(), "negative cache prevents re-resolution");

        checkStr("anim-front", vp17.getResource(false, "demo", "textures/blocks/anim_blk.png"), "first hit resolves");
        checkEq(2, vp17.legacyTextureResolveCount(), "first hit increments resolver once");
        checkStr("anim-front", vp17.getResource(false, "demo", "textures/blocks/anim_blk.png"), "repeat hit cached");
        check(vp17.resourceExists(false, "demo", "textures/blocks/anim_blk.png"), "repeat exists hit cached");
        checkStr("anim-front-meta", vp17.getResource(false, "demo", "textures/blocks/anim_blk.png.mcmeta"), "mcmeta reuses cached hit");
        checkEq(2, vp17.legacyTextureResolveCount(), "positive cache prevents re-resolution");

        VfsSection added = buildVfs(entry("assets/demo/textures/block/totally_missing/front.png", "now-present"));
        vp17.mountSlot(1, added.vfs, added.arena);
        checkEq(0, vp17.legacyTextureCacheSize(), "mountSlot invalidates legacy texture cache");
        checkStr("now-present", vp17.getResource(false, "demo", "textures/blocks/totally_missing.png"), "newly mounted texture resolved");

        // Cache size is bounded at 16384 entries.
        VirtualPackV2 vpBound = new VirtualPackV2(HostAbi.MC_1_7_10);
        for (int i = 0; i < 16448; i++) {
            vpBound.resourceExists(false, "demo", "textures/blocks/m_" + i + ".png");
        }
        checkEq(16384, vpBound.legacyTextureCacheSize(), "legacy texture cache bounded at 16384");

        // Strict isolation: mcVersion != MC_1_7_10 (even with legacyPluralFallback=true),
        // MC_1_7_10 with legacyPluralFallback=false, isServerData=true, and getRaw.
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        VirtualPackV2 vp21Forced = new VirtualPackV2(HostAbi.MC_1_21_1, "forced", true);
        VirtualPackV2 vp26Forced = new VirtualPackV2(HostAbi.MC_26_1_2, "forced", true);
        VirtualPackV2 vp17Off = new VirtualPackV2(HostAbi.MC_1_7_10, "off", false);
        VirtualPackV2[] isolated = { vp21, vp26, vp21Forced, vp26Forced, vp17Off };
        String[] samplePaths = {
            "textures/blocks/prio_front.png",
            "textures/blocks/bs_var.png",
            "textures/blocks/nest_prio.png",
            "textures/blocks/red_grid.png",
            "textures/items/flat_blk.png",
            "textures/items/wand.png",
            "textures/blocks/anim_blk.png.mcmeta"
        };
        for (int i = 0; i < isolated.length; i++) {
            isolated[i].mountSlot(0, sec.vfs, sec.arena);
            for (int j = 0; j < samplePaths.length; j++) {
                check(isolated[i].getResource(false, "demo", samplePaths[j]) == null,
                    "isolated pack " + i + " getResource null for " + samplePaths[j]);
                check(!isolated[i].resourceExists(false, "demo", samplePaths[j]),
                    "isolated pack " + i + " resourceExists false for " + samplePaths[j]);
            }
        }
        check(vp17.getResource(true, "demo", "textures/blocks/prio_front.png") == null, "no extended fallback for data/");
        check(vp17.getRaw("assets/demo/textures/blocks/prio_front.png") == null, "no extended fallback for getRaw");
    }
    private static void testTraversalRejection() {
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_1_21_1);
        VfsSection sec = buildVfs(
            entry("assets/secret/x.png", "secret"),
            entry("assets/ember/a..b/c.png", "dotdot-in-name-ok"),
            entry("sub/ok.txt", "root-ok"),
            entry("assets/ember/../secret/x.png", "poison")
        );
        vp.mountSlot(0, sec.vfs, sec.arena);

        String[] badPaths = {
            null, "", "/", "/a.png", "a/", ".", "..", "../secret", "../secret/x.png",
            "a/../secret", "a/..", "a/./b", "a//b", "a\\b", "a/b\0.png", "a:b", "a/\uD800.png"
        };
        for (int i = 0; i < badPaths.length; i++) {
            String p = badPaths[i];
            check(!VirtualPackV2.isSafePath(p), "isSafePath rejects index " + i);
            check(vp.getResource(false, "ember", p) == null, "getResource rejects bad path index " + i);
            check(!vp.resourceExists(false, "ember", p), "resourceExists rejects bad path index " + i);
            check(vp.getRaw(p) == null, "getRaw rejects bad path index " + i);
        }

        String[] badNs = { null, "", ".", "..", "a/b", "a\\b", "a:b", "a\0b", "\uD800" };
        for (int i = 0; i < badNs.length; i++) {
            String ns = badNs[i];
            check(!VirtualPackV2.isSafeNamespace(ns), "isSafeNamespace rejects index " + i);
            check(vp.getResource(false, ns, "a.png") == null, "getResource rejects bad ns index " + i);
            check(vp.listPaths(false, ns, null).isEmpty(), "listPaths rejects bad ns index " + i);
        }

        String[] badPrefixes = { "/", "/eq", "eq//", ".", "..", "../secret", "eq/../secret", "eq\\a", "eq\0", "eq/\uD800" };
        for (int i = 0; i < badPrefixes.length; i++) {
            check(vp.listPaths(false, "ember", badPrefixes[i]).isEmpty(), "listPaths rejects bad prefix index " + i);
        }

        check(vp.getRootResource((String[]) null) == null, "getRootResource null");
        check(vp.getRootResource() == null, "getRootResource empty");
        for (int i = 0; i < badNs.length; i++) {
            String seg = badNs[i];
            if (seg != null && seg.contains(":")) {
                continue;
            }
            check(vp.getRootResource(seg) == null, "getRootResource rejects bad seg index " + i);
            check(vp.getRootResource("ok", seg) == null, "getRootResource rejects nested bad seg index " + i);
        }
        check(vp.getRootResource("/pack.mcmeta") == null, "getRootResource rejects leading slash");
        check(vp.getRootResource("pack.mcmeta\0") == null, "getRootResource rejects NUL");
        checkStr("root-ok", vp.getRootResource("sub", "ok.txt"), "getRootResource valid multi-segment");
        checkStr("dotdot-in-name-ok", vp.getResource(false, "ember", "a..b/c.png"), "dotdot inside segment allowed");
        checkStr("root-ok", vp.getRaw("sub/ok.txt"), "getRaw valid key");
        check(vp.getRaw("ember:../secret") == null, "getRaw rejects colon traversal");
        check(vp.getRaw("../secret") == null, "getRaw rejects relative traversal");
    }

    private static void testPackMcmetaSynthesisAndOverride() {
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10, "Marrow 1.7.10");
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2, "Marrow 26.1.2");

        checkEq(1, vp17.packFormat(), "1.7.10 pack_format");
        checkEq(34, vp21.packFormat(), "1.21.1 pack_format");
        checkEq(84, vp26.packFormat(), "26.1.2 pack_format");

        checkStr(
            "{\"pack\":{\"pack_format\":1,\"description\":\"Marrow 1.7.10\"}}",
            vp17.getPackMcmeta(),
            "1.7.10 canonical pack.mcmeta"
        );
        checkStr(
            "{\"pack\":{\"pack_format\":34,\"supported_formats\":{\"min_inclusive\":15,\"max_inclusive\":99},\"min_format\":15,\"max_format\":99,\"description\":\"Marrow\"}}",
            vp21.getPackMcmeta(),
            "1.21.1 canonical pack.mcmeta"
        );
        checkStr(
            "{\"pack\":{\"pack_format\":84,\"supported_formats\":{\"min_inclusive\":15,\"max_inclusive\":99},\"min_format\":15,\"max_format\":99,\"description\":\"Marrow 26.1.2\"}}",
            vp26.getPackMcmeta(),
            "26.1.2 canonical pack.mcmeta"
        );

        // JSON escaping in description.
        checkEq(
            "{\"pack\":{\"pack_format\":1,\"description\":\"a\\\"b\\\\c\\nd\\te\\u0007\"}}",
            VirtualPackV2.synthesizePackMcmetaJson(HostAbi.MC_1_7_10, "a\"b\\c\nd\te\u0007"),
            "pack.mcmeta JSON escaping"
        );

        // Defensive copy of synthesized metadata.
        byte[] metaA = vp21.getPackMcmeta();
        metaA[0] = 'X';
        check(vp21.getPackMcmeta()[0] == '{', "synthesized pack.mcmeta is defensively copied");

        // Slot override + empty pack.mcmeta fallback.
        VfsSection emptyMeta = buildVfs(entry("pack.mcmeta", ""));
        VfsSection customMeta = buildVfs(entry("pack.mcmeta", "{\"pack\":{\"pack_format\":34,\"description\":\"s1\"}}"));
        vp21.mountSlot(0, emptyMeta.vfs, emptyMeta.arena);
        checkStr(
            "{\"pack\":{\"pack_format\":34,\"supported_formats\":{\"min_inclusive\":15,\"max_inclusive\":99},\"min_format\":15,\"max_format\":99,\"description\":\"Marrow\"}}",
            vp21.getPackMcmeta(),
            "empty pack.mcmeta falls back to synthesized"
        );
        vp21.mountSlot(1, customMeta.vfs, customMeta.arena);
        checkStr(
            "{\"pack\":{\"pack_format\":34,\"description\":\"s1\"}}",
            vp21.getPackMcmeta(),
            "non-empty slot 1 pack.mcmeta used when slot 0 is empty"
        );
        VfsSection slot0Meta = buildVfs(entry("pack.mcmeta", "{\"pack\":{\"pack_format\":34,\"description\":\"s0\"}}"));
        vp21.mountSlot(0, slot0Meta.vfs, slot0Meta.arena);
        checkStr(
            "{\"pack\":{\"pack_format\":34,\"description\":\"s0\"}}",
            vp21.getPackMcmeta(),
            "slot 0 pack.mcmeta overrides slot 1"
        );

        // Unsupported MC version throws.
        expectIae(new Runnable() {
            @Override public void run() { VirtualPackV2.packFormatForMc(999999); }
        }, "unsupported mcVersion");
    }

    private static void testBinarySearchScaleAndHashCollision() {
        // 1,200 entries ensure unsigned 64-bit ordering across sign bit (high-bit hashes).
        int count = 1200;
        List<RawEntry> items = new ArrayList<RawEntry>(count);
        for (int i = 0; i < count; i++) {
            String k = "assets/big/textures/block/tile_" + i + ".png";
            String v = "payload-" + i;
            items.add(entry(k, v));
        }
        VfsSection big = buildVfsList(items);
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp.mountSlot(0, big.vfs, big.arena);
        checkEq(count, vp.slotEntryCount(0), "1200 entries mounted");

        boolean sawNegativeSignedHash = false;
        boolean sawPositiveSignedHash = false;
        for (int i = 0; i < count; i++) {
            String rel = "textures/block/tile_" + i + ".png";
            long h = Xxh64.hash("assets/big/" + rel, 0L);
            if (h < 0L) {
                sawNegativeSignedHash = true;
            } else {
                sawPositiveSignedHash = true;
            }
            checkStr("payload-" + i, vp.getResource(false, "big", rel), "scale lookup " + i);
        }
        check(sawNegativeSignedHash && sawPositiveSignedHash, "hashes span unsigned 64-bit sign boundary");
        check(vp.getResource(false, "big", "textures/block/tile_1200.png") == null, "scale miss");

        // Synthetic hash collision: two entries sharing the same xxh64 hash.
        long targetHash = Xxh64.hash("assets/col/real.bin", 0L);
        long missHash = Xxh64.hash("assets/col/miss.bin", 0L);
        List<RawEntry> colItems = new ArrayList<RawEntry>();
        colItems.add(entryWithHash("assets/col/decoy.bin", "decoy", targetHash));
        colItems.add(entryWithHash("assets/col/real.bin", "real-value", targetHash));
        colItems.add(entryWithHash("assets/col/other.bin", "other-value", missHash));
        VfsSection colSec = buildVfsList(colItems);

        VirtualPackV2 vpCol = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpCol.mountSlot(0, colSec.vfs, colSec.arena);
        checkStr("real-value", vpCol.getResource(false, "col", "real.bin"), "collision resolved by exact UTF-8 path");
        check(vpCol.getResource(false, "col", "miss.bin") == null, "collision-only decoy does not false-match");

        // Unsorted SECT_ASSET_VFS is rejected fail-closed at mount time.
        final byte[] unsorted = new byte[64];
        HostCoreRuntime.putLe64(unsorted, 0, 100L);
        HostCoreRuntime.putLe64(unsorted, 8, 50L);
        expectIae(new Runnable() {
            @Override public void run() { new VirtualPackV2().mountSlot(0, unsorted, new byte[16]); }
        }, "unsorted VFS rejected");

        // Unaligned VFS length is rejected.
        expectIae(new Runnable() {
            @Override public void run() { new VirtualPackV2().mountSlot(0, new byte[31], new byte[16]); }
        }, "unaligned VFS rejected");

        // Unsigned ordering check: 0x0000...1 < 0xFFFF...F (negative as signed long).
        final byte[] unsignedBad = new byte[64];
        HostCoreRuntime.putLe64(unsignedBad, 0, -1L);
        HostCoreRuntime.putLe64(unsignedBad, 8, 1L);
        expectIae(new Runnable() {
            @Override public void run() { new VirtualPackV2().mountSlot(0, unsignedBad, new byte[16]); }
        }, "signed-order VFS rejected");
    }

    private static void testOffHeapSlotAndClotFileMount(NativeBackend backend) throws IOException {
        VfsSection sec = buildVfs(
            entry("assets/off/models/item/gem.json", "{\"parent\":\"item/generated\",\"textures\":{\"layer0\":\"off:item/gem\"}}"),
            entry("data/off/recipes/gem.json", "{\"type\":\"crafting_shapeless\"}")
        );
        OffHeapRegion vfsReg = backend.allocAligned(sec.vfs.length, 64L);
        OffHeapRegion arenaReg = backend.allocAligned(sec.arena.length, 64L);
        vfsReg.putBytes(0L, sec.vfs, 0, sec.vfs.length);
        arenaReg.putBytes(0L, sec.arena, 0, sec.arena.length);

        VirtualPackV2 vpOff = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpOff.mountSlot(0, vfsReg, arenaReg);
        checkStr("{\"parent\":\"item/generated\",\"textures\":{\"layer0\":\"off:item/gem\"}}", vpOff.getResource(false, "off", "models/item/gem.json"), "off-heap asset");
        checkStr("{\"type\":\"crafting_shapeless\"}", vpOff.getResource(true, "off", "recipes/gem.json"), "off-heap data");
        checkEq(setOf("off"), vpOff.getNamespaces(false), "off-heap client ns");
        checkEq(setOf("off"), vpOff.getNamespaces(true), "off-heap server ns");

        // Full CLOTIMG1 BLAKE3-verified file mount + tamper detection.
        byte[] clot = buildClotImage(sec.vfs, sec.count, sec.arena);
        VirtualPackV2 vpImg = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpImg.mountClotImage(0, clot, true);
        checkStr("{\"parent\":\"item/generated\",\"textures\":{\"layer0\":\"off:item/gem\"}}", vpImg.getResource(false, "off", "models/item/gem.json"), "clot image asset");

        Path tmpDir = Files.createTempDirectory("marrow-vpack-v2-test-");
        Path clotFile = tmpDir.resolve("pack.clot");
        Path badFile = tmpDir.resolve("bad.clot");
        try {
            Files.write(clotFile, clot);
            VirtualPackV2 vpFile = new VirtualPackV2(HostAbi.MC_1_21_1);
            vpFile.mountClotFile(2, clotFile);
            checkStr("{\"type\":\"crafting_shapeless\"}", vpFile.getResource(true, "off", "recipes/gem.json"), "clot file data");

            byte[] tampered = clot.clone();
            tampered[tampered.length - 1] ^= 0x01;
            Files.write(badFile, tampered);
            expectIae(new Runnable() {
                @Override
                public void run() {
                    try {
                        new VirtualPackV2().mountClotFile(0, badFile);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            }, "tampered clot BLAKE3 rejected");
        } finally {
            Files.deleteIfExists(clotFile);
            Files.deleteIfExists(badFile);
            Files.deleteIfExists(tmpDir);
        }
    }

    private static void testVanillaServerDataCompatibilityGuard() {
        String mekConfiguredLead = "{\"type\":\"mekanism:ore\",\"config\":{\"ore_type\":{\"type\":\"lead\",\"index\":0},"
            + "\"targets\":[{\"state\":{\"Name\":\"mekanism:lead_ore\"},"
            + "\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"}}]}}";
        String mekPlacedLead = "{\"feature\":\"mekanism:ore_lead_normal\",\"placement\":["
            + "{\"type\":\"mekanism:disableable\",\"ore_type\":{\"type\":\"lead\",\"index\":0},\"retro_gen\":false},"
            + "{\"type\":\"minecraft:count\",\"count\":{\"type\":\"mekanism:configurable_constant\"}},"
            + "{\"type\":\"minecraft:in_square\"},"
            + "{\"type\":\"minecraft:height_range\",\"height\":{\"type\":\"mekanism:configurable\"}},"
            + "{\"type\":\"minecraft:biome\"}]}";
        // Pure-vanilla placed_feature referencing an excluded configured_feature must be skipped transitively.
        String danglingPlacedLead = "{\"feature\":\"mekanism:ore_lead_normal\",\"placement\":["
            + "{\"type\":\"minecraft:count\",\"count\":4},{\"type\":\"minecraft:in_square\"}]}";
        String crossNsDanglingPlaced = "{\"feature\":\"mekanism:ore_lead_normal\",\"placement\":["
            + "{\"type\":\"minecraft:in_square\"}]}";

        // Pure vanilla-schema ore worldgen targeting a modded block state stays intact.
        String vanillaConfiguredTin = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":8,"
            + "\"discard_chance_on_air_exposure\":0.0,\"targets\":[{\"state\":{\"Name\":\"mekanism:tin_ore\"},"
            + "\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"}}]}}";
        String vanillaPlacedTin = "{\"feature\":\"mekanism:ore_tin_vanilla\",\"placement\":["
            + "{\"type\":\"minecraft:count\",\"count\":6},"
            + "{\"type\":\"minecraft:in_square\"},"
            + "{\"type\":\"minecraft:height_range\",\"height\":{\"type\":\"minecraft:uniform\","
            + "\"min_inclusive\":{\"absolute\":-16},\"max_inclusive\":{\"absolute\":64}}},"
            + "{\"type\":\"minecraft:biome\"}]}";

        // Processor list / rule test / enchantment / damage type samples.
        String customProcList = "{\"processors\":[{\"processor_type\":\"mymod:custom_proc\"}]}";
        String customRuleTest = "{\"type\":\"minecraft:ore\",\"config\":{\"targets\":[{\"target\":{\"predicate_type\":\"mymod:bad_rule\"}}]}}";
        String escapedCustomCodec = "{\"type\":\"mekanism\\u003aore\"}";
        String vanillaDamage = "{\"exhaustion\":0.0,\"message_id\":\"mekanism.radiation\",\"scaling\":\"when_caused_by_living_non_player\"}";
        String customDamage = "{\"type\":\"mymod:custom_damage\",\"exhaustion\":0.0,\"message_id\":\"mymod.zap\",\"scaling\":\"always\"}";
        String enchantCore = "\"anvil_cost\":1,\"description\":{\"translate\":\"enchantment.mymod.sharp\"},"
            + "\"max_cost\":{\"base\":21,\"per_level_above_first\":11},\"max_level\":5,"
            + "\"min_cost\":{\"base\":1,\"per_level_above_first\":11},\"slots\":[\"mainhand\"],"
            + "\"supported_items\":\"#minecraft:enchantable/sword\",\"weight\":10,";
        String vanillaEnchant = "{" + enchantCore + "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1.0}}]}}";
        String customEnchantKey = "{" + enchantCore + "\"effects\":{\"mymod:lifesteal\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1.0}}]}}";
        String customEnchantCodec = "{" + enchantCore + "\"effects\":{\"minecraft:post_attack\":[{\"effect\":{\"type\":\"mymod:zap\"}}]}}";
        String marrowRecipe = "{\"type\":\"mekanism:enriching\",\"input\":{\"item\":\"mekanism:raw_lead\"},\"output\":{\"id\":\"mekanism:dust_lead\"}}";
        String vanillaRecipe = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[{\"item\":\"mekanism:block_lead\"}],\"result\":{\"id\":\"mekanism:ingot_lead\",\"count\":9}}";
        String tagJson = "{\"values\":[\"mekanism:ingot_lead\"]}";
        String lootJson = "{\"type\":\"minecraft:block\",\"pools\":[]}";
        String biomeMod = "{\"type\":\"neoforge:add_features\",\"biomes\":\"#mekanism:spawn_ores\",\"features\":[\"mekanism:ore_lead_normal\"]}";
        String nfLootMod = "{\"entries\":[\"enderio:alloy_loot\"],\"replace\":false}";
        String cDataMap = "{\"values\":{\"mekanism:bio_fuel\":{\"burn_time\":100}}}";
        String clientModel = "{\"parent\":\"minecraft:block/cube_all\",\"loader\":\"neoforge:obj\",\"type\":\"mekanism:custom\"}";

        // Direct unit checks on isSafeVanillaServerData.
        check(!VirtualPackV2.isSafeVanillaServerData(null, null), "null path rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("", null), "empty path rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/neoforge/loot_modifiers/global_loot_modifiers.json", nfLootMod.getBytes(StandardCharsets.UTF_8)), "data/neoforge rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/forge/tags/item/ingots.json", tagJson.getBytes(StandardCharsets.UTF_8)), "data/forge rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/c/data_maps/item/furnace_fuels.json", cDataMap.getBytes(StandardCharsets.UTF_8)), "data/c/data_maps rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/neoforge/biome_modifier/lead.json", biomeMod.getBytes(StandardCharsets.UTF_8)), "data/<ns>/neoforge rejected");
        check(VirtualPackV2.isSafeVanillaServerData("data/c/tags/item/ingots.json", tagJson.getBytes(StandardCharsets.UTF_8)), "data/c/tags kept");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/ore_lead_normal.json", mekConfiguredLead.getBytes(StandardCharsets.UTF_8)), "mekanism:ore rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/placed_feature/ore_lead_normal.json", mekPlacedLead.getBytes(StandardCharsets.UTF_8)), "mekanism placed_feature rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/esc.json", escapedCustomCodec.getBytes(StandardCharsets.UTF_8)), "unicode-escaped colon custom codec rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/processor_list/p.json", customProcList.getBytes(StandardCharsets.UTF_8)), "custom processor_type rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/r.json", customRuleTest.getBytes(StandardCharsets.UTF_8)), "custom predicate_type rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/broken.json", "{not-json".getBytes(StandardCharsets.UTF_8)), "malformed registry json rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/null.json", null), "null registry json bytes rejected");
        // Non-minecraft: dynamic RegistryDataLoader entries are ALL deferred (avoid Lifecycle.experimental()).
        check(VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/ore_tin_vanilla.json", vanillaConfiguredTin.getBytes(StandardCharsets.UTF_8)), "non-mc vanilla worldgen configured allowed");
        check(VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/placed_feature/ore_tin_vanilla.json", vanillaPlacedTin.getBytes(StandardCharsets.UTF_8)), "non-mc vanilla worldgen placed allowed");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/damage_type/radiation.json", vanillaDamage.getBytes(StandardCharsets.UTF_8)), "non-mc damage_type radiation deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/damage_type/flamethrower.json", vanillaDamage.getBytes(StandardCharsets.UTF_8)), "non-mc damage_type flamethrower deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/damage_type/laser.json", vanillaDamage.getBytes(StandardCharsets.UTF_8)), "non-mc damage_type laser deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/damage_type/sps.json", vanillaDamage.getBytes(StandardCharsets.UTF_8)), "non-mc damage_type sps deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanismgenerators/damage_type/fusion.json", vanillaDamage.getBytes(StandardCharsets.UTF_8)), "non-mc damage_type fusion deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/dimension/mars.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc dimension deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/dimension_type/mars.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc dimension_type deferred");
        check(VirtualPackV2.isSafeVanillaServerData("data/mymod/enchantment/sharp.json", vanillaEnchant.getBytes(StandardCharsets.UTF_8)), "non-mc vanilla enchantment allowed");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/enchantment_provider/p.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc enchantment_provider deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/trim_material/osmium.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc trim_material deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/trim_pattern/spire.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc trim_pattern deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/painting_variant/art.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc painting_variant deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/wolf_variant/frost.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc wolf_variant deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/jukebox_song/chime.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc jukebox_song deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/banner_pattern/gear.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc banner_pattern deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/chat_type/radio.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc chat_type deferred");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/damage_type/zap.json", customDamage.getBytes(StandardCharsets.UTF_8)), "custom damage_type codec rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/enchantment/leech.json", customEnchantKey.getBytes(StandardCharsets.UTF_8)), "custom enchantment effect map key rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/enchantment/zap.json", customEnchantCodec.getBytes(StandardCharsets.UTF_8)), "custom enchantment effect codec rejected");
        // minecraft: namespace dynamic registry overrides stay allowed when pure vanilla schema.
        check(VirtualPackV2.isSafeVanillaServerData("data/minecraft/damage_type/on_fire.json", vanillaDamage.getBytes(StandardCharsets.UTF_8)), "mc vanilla damage_type kept");
        check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/damage_type/on_fire.json", customDamage.getBytes(StandardCharsets.UTF_8)), "mc custom damage_type rejected");
        check(VirtualPackV2.isSafeVanillaServerData("data/minecraft/enchantment/sharpness.json", vanillaEnchant.getBytes(StandardCharsets.UTF_8)), "mc vanilla enchantment kept");
        check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/enchantment/sharpness.json", customEnchantKey.getBytes(StandardCharsets.UTF_8)), "mc custom enchantment key rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/worldgen/configured_feature/bad.json", "{not-json".getBytes(StandardCharsets.UTF_8)), "mc malformed registry json rejected");
        check(VirtualPackV2.isSafeVanillaServerData("data/mekanism/marrow_recipe/enriching/lead.json", marrowRecipe.getBytes(StandardCharsets.UTF_8)), "marrow_recipe untouched by RegistryDataLoader guard");
        check(VirtualPackV2.isSafeVanillaServerData("assets/mekanism/models/block/cube.json", clientModel.getBytes(StandardCharsets.UTF_8)), "assets/ never filtered");

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_1_21_1);
        String mcPlacedVanilla = "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}";
        VfsSection slot0 = buildVfs(
            entry("assets/mekanism/models/block/cube.json", clientModel),
            entry("assets/neoforge/textures/icon.png", "nf-client-icon"),
            entry("data/mekanism/worldgen/configured_feature/ore_lead_normal.json", mekConfiguredLead),
            entry("data/mekanism/worldgen/placed_feature/ore_lead_normal.json", mekPlacedLead),
            entry("data/mekanism/worldgen/placed_feature/ore_lead_dangling.json", danglingPlacedLead),
            entry("data/other/worldgen/placed_feature/ore_lead_ref.json", crossNsDanglingPlaced),
            entry("data/mekanism/worldgen/configured_feature/ore_tin_vanilla.json", vanillaConfiguredTin),
            entry("data/mekanism/worldgen/placed_feature/ore_tin_vanilla.json", vanillaPlacedTin),
            entry("data/mekanism/damage_type/radiation.json", vanillaDamage),
            entry("data/mekanismgenerators/damage_type/fusion.json", vanillaDamage),
            entry("data/mekanism/enchantment/sharp.json", vanillaEnchant),
            entry("data/minecraft/damage_type/on_fire.json", vanillaDamage),
            entry("data/minecraft/worldgen/placed_feature/ore_iron.json", mcPlacedVanilla),
            entry("data/minecraft/worldgen/placed_feature/dangling_mek.json", danglingPlacedLead),
            entry("data/minecraft/enchantment/bad.json", customEnchantKey),
            entry("data/mekanism/neoforge/biome_modifier/lead.json", biomeMod),
            entry("data/mekanism/marrow_recipe/enriching/lead.json", marrowRecipe),
            entry("data/mekanism/recipe/ingot_lead.json", vanillaRecipe),
            entry("data/mekanism/tags/item/ingots.json", tagJson),
            entry("data/mekanism/loot_table/blocks/lead_ore.json", lootJson),
            entry("data/neoforge/loot_modifiers/global_loot_modifiers.json", nfLootMod),
            entry("data/forge/tags/item/ingots.json", tagJson),
            entry("data/c/data_maps/item/furnace_fuels.json", cDataMap),
            entry("data/c/tags/item/ingots.json", tagJson)
        );
        vp.mountSlot(0, slot0.vfs, slot0.arena);

        // (a) Non-minecraft dynamic registry entries stay excluded except strictly validated vanilla enchantment and worldgen feature JSONs on modern versions.
        check(vp.getResource(true, "mekanism", "worldgen/configured_feature/ore_lead_normal.json") == null, "ore_lead_normal configured excluded");
        check(!vp.resourceExists(true, "mekanism", "worldgen/configured_feature/ore_lead_normal.json"), "ore_lead_normal configured resourceExists false");
        check(vp.getResource(true, "mekanism", "worldgen/placed_feature/ore_lead_dangling.json") == null, "ore_lead_dangling placed transitively excluded");
        checkStr(vanillaConfiguredTin, vp.getResource(true, "mekanism", "worldgen/configured_feature/ore_tin_vanilla.json"), "non-mc vanilla-schema worldgen configured allowed");
        checkStr(vanillaPlacedTin, vp.getResource(true, "mekanism", "worldgen/placed_feature/ore_tin_vanilla.json"), "non-mc vanilla-schema worldgen placed allowed");
        check(vp.getResource(true, "mekanism", "damage_type/radiation.json") == null, "mekanism damage_type radiation deferred");
        check(vp.getResource(true, "mekanismgenerators", "damage_type/fusion.json") == null, "mekanismgenerators damage_type fusion deferred");
        checkStr(vanillaEnchant, vp.getResource(true, "mekanism", "enchantment/sharp.json"), "non-mc vanilla enchantment allowed");
        check(vp.getResource(true, "minecraft", "worldgen/placed_feature/dangling_mek.json") == null, "mc placed_feature referencing deferred non-mc configured_feature excluded");
        check(vp.getResource(true, "minecraft", "enchantment/bad.json") == null, "mc custom enchantment excluded");
        checkEq(
            Arrays.asList("worldgen/configured_feature/ore_tin_vanilla.json", "worldgen/placed_feature/ore_tin_vanilla.json"),
            vp.listPaths(true, "mekanism", "worldgen"),
            "mekanism worldgen listing keeps only valid vanilla ore pair"
        );
        checkEq(Collections.emptyList(), vp.listPaths(true, "mekanism", "damage_type"), "mekanism damage_type listing empty");
        checkEq(Collections.emptyList(), vp.listPaths(true, "mekanismgenerators", "damage_type"), "mekanismgenerators damage_type listing empty");
        checkEq(Collections.emptyList(), vp.listPaths(true, "other", "worldgen"), "cross-ns listPaths empty");

        // (b) Pure vanilla-schema minecraft: overrides + tags, loot_table, recipe kept.
        checkStr(vanillaDamage, vp.getResource(true, "minecraft", "damage_type/on_fire.json"), "mc vanilla damage_type served");
        checkStr(mcPlacedVanilla, vp.getResource(true, "minecraft", "worldgen/placed_feature/ore_iron.json"), "mc vanilla placed_feature served");
        checkStr(tagJson, vp.getResource(true, "mekanism", "tags/item/ingots.json"), "tags served");
        checkStr(tagJson, vp.getResource(true, "c", "tags/item/ingots.json"), "c tags served");
        checkStr(lootJson, vp.getResource(true, "mekanism", "loot_table/blocks/lead_ore.json"), "loot_table served");
        checkStr(vanillaRecipe, vp.getResource(true, "mekanism", "recipe/ingot_lead.json"), "vanilla recipe served");

        // (c) CLIENT_RESOURCES assets/* untouched when non-custom geometry parent (and neoforge namespace preserved).
        checkStr(clientModel, vp.getResource(false, "mekanism", "models/block/cube.json"), "client model with geometry parent untouched");
        checkStr("nf-client-icon", vp.getResource(false, "neoforge", "textures/icon.png"), "client neoforge asset untouched");
        check(vp.getNamespaces(false).contains("neoforge"), "client namespaces keep neoforge");

        // (d) data/neoforge/**, data/forge/**, data/c/data_maps/**, data/<ns>/neoforge/** excluded from SERVER_DATA.
        check(vp.getResource(true, "neoforge", "loot_modifiers/global_loot_modifiers.json") == null, "data/neoforge excluded");
        check(vp.getResource(true, "forge", "tags/item/ingots.json") == null, "data/forge excluded");
        check(vp.getResource(true, "c", "data_maps/item/furnace_fuels.json") == null, "data/c/data_maps excluded");
        check(vp.getResource(true, "mekanism", "neoforge/biome_modifier/lead.json") == null, "data/mekanism/neoforge excluded");
        checkEq(Collections.emptyList(), vp.listPaths(true, "neoforge", ""), "neoforge server listing empty");
        checkEq(setOf("c", "mekanism", "minecraft"), vp.getNamespaces(true), "server namespaces drop neoforge, forge, mekanismgenerators, and emptied other");
        checkEq(12, vp.deferredServerDataCount(), "deferred count = 4 loader + 2 non-mc registry + 3 custom codec + 3 transitive");

        // (e) getRaw() stays completely untouched for Blood hooks.
        checkStr(marrowRecipe, vp.getRaw("data/mekanism/marrow_recipe/enriching/lead.json"), "marrow_recipe accessible via getRaw");
        checkStr(marrowRecipe, vp.getResource(true, "mekanism", "marrow_recipe/enriching/lead.json"), "marrow_recipe accessible via explicit prefix");
        checkStr(mekConfiguredLead, vp.getRaw("data/mekanism/worldgen/configured_feature/ore_lead_normal.json"), "raw VFS keeps deferred worldgen");
        checkStr(vanillaDamage, vp.getRaw("data/mekanism/damage_type/radiation.json"), "raw VFS keeps deferred damage_type");
        checkStr(nfLootMod, vp.getRaw("data/neoforge/loot_modifiers/global_loot_modifiers.json"), "raw VFS keeps neoforge data");
        checkEq(
            Collections.singletonList("recipe/ingot_lead.json"),
            vp.listPaths(true, "mekanism", "recipe"),
            "recipe prefix excludes marrow_recipe"
        );

        // Slot-0 precedence for minecraft: namespace: overriding an unsafe configured_feature with a valid vanilla one re-enables both it and its placed_feature.
        String mcDangling = "{\"feature\":\"minecraft:ore_iron_custom\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}";
        VirtualPackV2 vpPrec = new VirtualPackV2(HostAbi.MC_1_21_1);
        VfsSection low = buildVfs(
            entry("data/minecraft/worldgen/configured_feature/ore_iron_custom.json", mekConfiguredLead),
            entry("data/minecraft/worldgen/placed_feature/ore_iron_custom.json", mcDangling)
        );
        VfsSection high = buildVfs(
            entry("data/minecraft/worldgen/configured_feature/ore_iron_custom.json", vanillaConfiguredTin)
        );
        vpPrec.mountSlot(1, low.vfs, low.arena);
        check(vpPrec.getResource(true, "minecraft", "worldgen/placed_feature/ore_iron_custom.json") == null, "low slot dangling excluded");
        vpPrec.mountSlot(0, high.vfs, high.arena);
        checkStr(vanillaConfiguredTin, vpPrec.getResource(true, "minecraft", "worldgen/configured_feature/ore_iron_custom.json"), "slot 0 override restores configured_feature");
        checkStr(mcDangling, vpPrec.getResource(true, "minecraft", "worldgen/placed_feature/ore_iron_custom.json"), "slot 0 override restores dependent placed_feature");
        checkEq(0, vpPrec.deferredServerDataCount(), "deferred count drops to 0 after override");
    }

    private static void testClientModelNormalizationAndFallbacks() throws IOException {
        String plainModel = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"mymod:block/stone\"}}";
        String rsDriveRaw = "{\"__comment\":\"Forge-only\",\"loader\":\"refinedstorage:disk_drive\"}";
        String rsDriveFb = "{\"parent\":\"minecraft:block/cube\",\"textures\":{\"north\":\"refinedstorage:block/disk_drive/front\"}}";
        String nothingRaw = "{\"parent\":\"mekanism:block/nothing\"}";
        String nothingFb = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"mekanism:block/chest\"}}";
        String builtinRaw = "{\"parent\":\"builtin/entity\",\"textures\":{\"particle\":\"enderio:block/fluid_tank\"}}";
        String builtinFb = "{\"parent\":\"enderio:block/fluid_tank_body\"}";
        String childrenNoParent = "{\"children\":{\"a\":{\"parent\":\"minecraft:block/stone\"}}}";
        String childrenFb = "{\"parent\":\"minecraft:block/stone\"}";
        String ioOverlay = "{\"loader\":\"enderio:io_overlay\"}";
        String capPart = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"enderio:block/basic_capacitor_bank\"}}";
        String capComposite = "{\"parent\":\"minecraft:block/block\",\"loader\":\"neoforge:composite\",\"children\":{"
            + "\"overlay\":{\"parent\":\"enderio:block/io_overlay\"},"
            + "\"block\":{\"loader\":\"endercore:modloaded\",\"mod\":\"athena\","
            + "\"if\":{\"parent\":\"enderio:block/athena/basic\"},"
            + "\"else\":{\"parent\":\"enderio:block/basic_capacitor_bank_part\"}}},"
            + "\"textures\":{\"particle\":\"enderio:block/basic_capacitor_bank\"}}";
        String partA = "{\"textures\":{\"t\":\"mekanism:block/base\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"north\":{\"texture\":\"#t\"}}}]}";
        String partB = "{\"textures\":{\"t\":\"mekanism:block/led\"},\"elements\":[{\"from\":[4,14,0],\"to\":[12,16,1],\"faces\":{\"north\":{\"texture\":\"#t\"}}}]}";
        String multiComposite = "{\"parent\":\"block/block\",\"loader\":\"neoforge:composite\",\"textures\":{\"particle\":\"mekanism:block/p\"},"
            + "\"children\":{\"a\":{\"parent\":\"mekanism:block/part_a\"},\"b\":{\"parent\":\"mekanism:block/part_b\"}}}";
        String energyCube = "{\"parent\":\"block/block\",\"loader\":\"mekanism:energy_cube\","
            + "\"textures\":{\"1\":\"mekanism:block/ec\",\"particle\":\"mekanism:block/ec_particle\"}}";
        String customItem = "{\"loader\":\"mymod:special_item\",\"textures\":{\"all\":\"#alias\",\"alias\":\"mymod:item/wand\"}}";
        String cycleA = "{\"loader\":\"endercore:modloaded\",\"model\":{\"parent\":\"mymod:block/cycle_b\"}}";
        String cycleB = "{\"loader\":\"endercore:modloaded\",\"model\":{\"parent\":\"mymod:block/cycle_a\"}}";
        String modLoadedModel = "{\"loader\":\"endercore:modloaded\",\"model\":{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"mymod:block/ok\"}}}";

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_1_21_1);
        VfsSection slot0 = buildVfs(
            entry("assets/mymod/models/block/plain.json", plainModel),
            entry("assets/refinedstorage/models/block/disk_drive.json", rsDriveRaw),
            entry("assets/refinedstorage/models/marrow_fallback/block/disk_drive.json", rsDriveFb),
            entry("assets/mekanism/models/block/personal_chest.json", nothingRaw),
            entry("assets/mekanism/models/marrow_fallback/block/personal_chest.json", nothingFb),
            entry("assets/enderio/models/item/fluid_tank.json", builtinRaw),
            entry("assets/enderio/models/marrow_fallback/item/fluid_tank.json", builtinFb),
            entry("assets/mymod/models/block/children_only.json", childrenNoParent),
            entry("assets/mymod/models/marrow_fallback/block/children_only.json", childrenFb),
            entry("assets/enderio/models/block/io_overlay.json", ioOverlay),
            entry("assets/enderio/models/block/basic_capacitor_bank_part.json", capPart),
            entry("assets/enderio/models/block/basic_capacitor_bank.json", capComposite),
            entry("assets/mekanism/models/block/part_a.json", partA),
            entry("assets/mekanism/models/block/part_b.json", partB),
            entry("assets/mekanism/models/block/factory.json", multiComposite),
            entry("assets/mekanism/models/block/energy_cube/base.json", energyCube),
            entry("assets/mymod/models/item/wand.json", customItem),
            entry("assets/mymod/models/block/cycle_a.json", cycleA),
            entry("assets/mymod/models/block/cycle_b.json", cycleB),
            entry("assets/mymod/models/block/modloaded.json", modLoadedModel)
        );
        vp.mountSlot(0, slot0.vfs, slot0.arena);

        // Plain vanilla model untouched.
        checkStr(plainModel, vp.getResource(false, "mymod", "models/block/plain.json"), "plain model untouched");
        // marrow_fallback wins verbatim over custom loader, nothing, builtin/entity, and children-only.
        checkStr(rsDriveFb, vp.getResource(false, "refinedstorage", "models/block/disk_drive.json"), "disk_drive marrow_fallback via getResource");
        checkStr(rsDriveRaw, vp.getRaw("assets/refinedstorage/models/block/disk_drive.json"), "getRaw keeps original disk_drive");
        checkStr(builtinFb, vp.getResource(false, "enderio", "models/item/fluid_tank.json"), "builtin/entity marrow_fallback");
        checkStr(childrenFb, vp.getResource(false, "mymod", "models/block/children_only.json"), "children-only marrow_fallback");

        // Also verified through listResources (used by vanilla ModelManager) and openResource.
        final Map<String, String> rsListed = new LinkedHashMap<String, String>();
        vp.listResources(false, "refinedstorage", "models/block", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String rel, byte[] data) {
                rsListed.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq(rsDriveFb, rsListed.get("models/block/disk_drive.json"), "disk_drive marrow_fallback via listResources");
        try (InputStream in = vp.openResource(false, "refinedstorage", "models/block/disk_drive.json")) {
            check(in != null, "openResource disk_drive non-null");
            byte[] buf = new byte[rsDriveFb.length()];
            int got = in.read(buf);
            checkEq(rsDriveFb.length(), got, "openResource disk_drive len");
            checkStr(rsDriveFb, buf, "openResource disk_drive content");
        }

        // Multi-child composite namespaces conflicting #t texture keys and merges elements.
        String facOut = new String(vp.getResource(false, "mekanism", "models/block/factory.json"), StandardCharsets.UTF_8);
        check(!facOut.contains("\"loader\""), "multi composite stripped loader: " + facOut);
        check(facOut.contains("#c0_t") && facOut.contains("#c1_t"), "multi composite prefixed conflicting textures: " + facOut);
        check(facOut.contains("mekanism:block/base") && facOut.contains("mekanism:block/led"), "multi composite merged textures: " + facOut);
        check(facOut.contains("\"particle\":\"mekanism:block/p\""), "multi composite kept particle: " + facOut);

        // Remaining custom loaders synthesize cube_all (block) / generated (item) with alias resolution.
        String ecOut = new String(vp.getResource(false, "mekanism", "models/block/energy_cube/base.json"), StandardCharsets.UTF_8);
        checkEq("{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"mekanism:block/ec_particle\"}}", ecOut, "energy_cube synthesized cube_all");
        String wandOut = new String(vp.getResource(false, "mymod", "models/item/wand.json"), StandardCharsets.UTF_8);
        checkEq("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/wand\"}}", wandOut, "custom item synthesized generated");

        // Cycle terminates safely without stack overflow and cache invalidates on remount.
        String cycOut = new String(vp.getResource(false, "mymod", "models/block/cycle_a.json"), StandardCharsets.UTF_8);
        checkEq(cycleA, cycOut, "cycle returns raw safely");
        byte[] cachedCopy = vp.getResource(false, "mekanism", "models/item/wand.json");
        check(cachedCopy == null, "wrong namespace still null");
        VfsSection override = buildVfs(entry("assets/mymod/models/block/plain.json", "{\"parent\":\"minecraft:block/dirt\"}"));
        vp.mountSlot(0, override.vfs, override.arena);
        checkStr("{\"parent\":\"minecraft:block/dirt\"}", vp.getResource(false, "mymod", "models/block/plain.json"), "remount invalidates cache");

        // neoforge:fluid_container, neoforge:item/bucket, neoforge:separate_transforms, enderio:facades_item.
        String fcPlain = "{\"parent\":\"neoforge:item/bucket\",\"fluid\":\"mekanism:brine\",\"loader\":\"neoforge:fluid_container\"}";
        String fcVfsBucket = "{\"parent\":\"neoforge:item/bucket\",\"fluid\":\"mymod:oil\",\"loader\":\"neoforge:fluid_container\"}";
        String fcTexBase = "{\"loader\":\"neoforge:fluid_container\",\"fluid\":\"mymod:tar\",\"textures\":{\"base\":\"mymod:item/tar_base\",\"layer0\":\"mymod:item/tar_l0\"}}";
        String fcTexLayer0 = "{\"loader\":\"neoforge:fluid_container\",\"fluid\":\"mymod:tar\",\"textures\":{\"layer0\":\"mymod:item/tar_l0\"}}";
        String fcFallback = "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:item/bucket\",\"layer1\":\"mekanism:item/bucket_drip\"}}";
        String fcLegacyEio = "{\"parent\":\"neoforge:item/bucket\",\"fluid\":\"enderio:fluid_fire_water_still\",\"loader\":\"neoforge:fluid_container\"}";
        String fcLegacyLiq = "{\"parent\":\"neoforge:item/bucket\",\"fluid\":\"mymod:slurry\",\"loader\":\"neoforge:fluid_container\"}";
        String fcLegacyStill = "{\"parent\":\"neoforge:item/bucket\",\"fluid\":\"mymod:coolant\",\"loader\":\"neoforge:fluid_container\"}";
        String parentBucketBare = "{\"parent\":\"neoforge:item/bucket\"}";
        String parentBucketLayered = "{\"parent\":\"neoforge:item/bucket\",\"textures\":{\"layer0\":\"minecraft:item/bucket\",\"layer1\":\"mymod:item/drip\"}}";
        String stBaseWins = "{\"loader\":\"neoforge:separate_transforms\","
            + "\"base\":{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/base_icon\"}},"
            + "\"perspectives\":{\"gui\":{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/gui_icon\"}}}}";
        String stGuiWhenBaseObj = "{\"loader\":\"neoforge:separate_transforms\","
            + "\"base\":{\"loader\":\"neoforge:obj\",\"model\":\"mymod:models/entity/x.obj\"},"
            + "\"perspectives\":{\"fixed\":{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/fixed_icon\"}},"
            + "\"gui\":{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/gui_icon\"}}}}";
        String stFirstPerspective = "{\"loader\":\"neoforge:separate_transforms\","
            + "\"perspectives\":{\"firstperson_righthand\":{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/fp_icon\"}},"
            + "\"fixed\":{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/fixed_icon\"}}}}";
        String stFirstChild = "{\"loader\":\"neoforge:separate_transforms\","
            + "\"children\":{\"first\":{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/child_icon\"}}}}";
        String stFallback = "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/st_fb\"}}";
        String facModel = "{\"loader\":\"enderio:facades_item\",\"model\":{\"parent\":\"enderio:block/conduit_facade\"}}";
        String facBlock = "{\"parent\":\"block/cube_all\",\"textures\":{\"all\":\"enderio:item/conduit_facade\",\"particle\":\"enderio:item/conduit_facade\"}}";
        String facBase = "{\"loader\":\"enderio:facades_item\",\"base\":{\"parent\":\"minecraft:block/stone\"}}";
        String facParticle = "{\"loader\":\"enderio:facades_item\",\"textures\":{\"particle\":\"enderio:block/custom_facade\"}}";
        String facBare = "{\"loader\":\"enderio:facades_item\"}";

        VfsSection fcSlot = buildVfs(
            entry("assets/mekanism/models/item/brine_bucket.json", fcPlain),
            entry("assets/mekanism/models/item/override_bucket.json", fcPlain),
            entry("assets/mekanism/models/marrow_fallback/item/override_bucket.json", fcFallback),
            entry("assets/mymod/models/item/oil_bucket.json", fcVfsBucket),
            entry("assets/mymod/textures/item/oil_bucket.png", "oil-bucket-png"),
            entry("assets/mymod/models/item/tar_base_bucket.json", fcTexBase),
            entry("assets/mymod/models/item/tar_l0_bucket.json", fcTexLayer0),
            entry("assets/enderio/models/item/fire_water_bucket.json", fcLegacyEio),
            entry("assets/enderio/textures/block/fire_water_still.png", "fw-still-png"),
            entry("assets/mymod/models/item/slurry_bucket.json", fcLegacyLiq),
            entry("assets/mymod/textures/liquid/slurry.png", "slurry-liq-png"),
            entry("assets/mymod/textures/block/slurry_still.png", "slurry-still-png"),
            entry("assets/mymod/models/item/coolant_bucket.json", fcLegacyStill),
            entry("assets/mymod/textures/block/coolant_still.png", "coolant-still-png"),
            entry("assets/mymod/models/item/bare_bucket.json", parentBucketBare),
            entry("assets/mymod/models/item/layered_bucket.json", parentBucketLayered),
            entry("assets/mymod/models/item/st_base.json", stBaseWins),
            entry("assets/mymod/models/item/st_gui.json", stGuiWhenBaseObj),
            entry("assets/mymod/models/item/st_first.json", stFirstPerspective),
            entry("assets/mymod/models/item/st_child.json", stFirstChild),
            entry("assets/mymod/models/item/st_fb_test.json", stBaseWins),
            entry("assets/mymod/models/marrow_fallback/item/st_fb_test.json", stFallback),
            entry("assets/enderio/models/item/conduit_facade.json", facModel),
            entry("assets/enderio/models/block/conduit_facade.json", facBlock),
            entry("assets/enderio/models/item/fac_base.json", facBase),
            entry("assets/enderio/models/item/fac_particle.json", facParticle),
            entry("assets/enderio/models/item/fac_bare.json", facBare)
        );
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountSlot(0, fcSlot.vfs, fcSlot.arena);

        String wantVanillaBucket = "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:item/bucket\"}}";
        checkStr(wantVanillaBucket, vp21.getResource(false, "mekanism", "models/item/brine_bucket.json"), "fluid_container defaults to minecraft:item/bucket");
        checkStr(fcFallback, vp21.getResource(false, "mekanism", "models/item/override_bucket.json"), "fluid_container marrow_fallback wins verbatim");
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/oil_bucket\"}}",
            vp21.getResource(false, "mymod", "models/item/oil_bucket.json"), "fluid_container picks VFS item/<id>_bucket.png");
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/tar_base\"}}",
            vp21.getResource(false, "mymod", "models/item/tar_base_bucket.json"), "fluid_container prefers textures.base over layer0");
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/tar_l0\"}}",
            vp21.getResource(false, "mymod", "models/item/tar_l0_bucket.json"), "fluid_container uses textures.layer0");
        // On 1.21.1, raw liquid/ and block/*_still are not substituted for bucket models.
        checkStr(wantVanillaBucket, vp21.getResource(false, "mymod", "models/item/slurry_bucket.json"), "1.21.1 fluid_container keeps vanilla bucket over liquid/");
        checkStr(wantVanillaBucket, vp21.getResource(false, "enderio", "models/item/fire_water_bucket.json"), "1.21.1 fluid_container keeps vanilla bucket over _still");

        // Direct neoforge:item/bucket lookup and parent rewrite.
        check(vp21.resourceExists(false, "neoforge", "models/item/bucket.json"), "neoforge:item/bucket exists on client");
        check(!vp21.resourceExists(true, "neoforge", "models/item/bucket.json"), "neoforge:item/bucket absent on server data");
        checkStr(wantVanillaBucket, vp21.getResource(false, "neoforge", "models/item/bucket.json"), "neoforge:item/bucket synthesized");
        check(vp21.getResource(true, "neoforge", "models/item/bucket.json") == null, "neoforge:item/bucket null on server data");
        check(vp21.getRaw("assets/neoforge/models/item/bucket.json") == null, "neoforge:item/bucket raw remains null");
        checkStr(wantVanillaBucket, vp21.getResource(false, "mymod", "models/item/bare_bucket.json"), "bare neoforge:item/bucket parent rewritten");
        String layeredOut = new String(vp21.getResource(false, "mymod", "models/item/layered_bucket.json"), StandardCharsets.UTF_8);
        check(!layeredOut.contains("neoforge:item/bucket"), "layered parent rewrite removes neoforge ref: " + layeredOut);
        check(layeredOut.contains("minecraft:item/generated") && layeredOut.contains("mymod:item/drip"), "layered parent rewrite preserves layer1: " + layeredOut);

        // On 1.7.10, fluid_container prefers textures/liquid/<id>.png then textures/block/<id>_still.png (and fluid_*_still).
        VirtualPackV2 vp17Fc = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17Fc.mountSlot(0, fcSlot.vfs, fcSlot.arena);
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:item/oil_bucket\"}}",
            vp17Fc.getResource(false, "mymod", "models/item/oil_bucket.json"), "1.7.10 fluid_container prefers item/<id>_bucket.png");
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:liquid/slurry\"}}",
            vp17Fc.getResource(false, "mymod", "models/item/slurry_bucket.json"), "1.7.10 fluid_container prefers liquid/<id>.png over _still");
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"mymod:block/coolant_still\"}}",
            vp17Fc.getResource(false, "mymod", "models/item/coolant_bucket.json"), "1.7.10 fluid_container uses block/<id>_still.png");
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"enderio:block/fire_water_still\"}}",
            vp17Fc.getResource(false, "enderio", "models/item/fire_water_bucket.json"), "1.7.10 fluid_container resolves fluid_<id>_still");
        checkStr("fw-still-png", vp17Fc.getResource(false, "enderio", "textures/items/fire_water_bucket.png"), "1.7.10 legacy plural resolves fluid_container texture");

        // neoforge:separate_transforms precedence: marrow_fallback > base > perspectives.gui > first perspective > first child.
        checkStr(stFallback, vp21.getResource(false, "mymod", "models/item/st_fb_test.json"), "separate_transforms marrow_fallback wins");
        String stBaseOut = new String(vp21.getResource(false, "mymod", "models/item/st_base.json"), StandardCharsets.UTF_8);
        check(!stBaseOut.contains("\"loader\"") && stBaseOut.contains("mymod:item/base_icon"), "separate_transforms prefers base: " + stBaseOut);
        String stGuiOut = new String(vp21.getResource(false, "mymod", "models/item/st_gui.json"), StandardCharsets.UTF_8);
        check(!stGuiOut.contains("\"loader\"") && stGuiOut.contains("mymod:item/gui_icon"), "separate_transforms falls back from obj base to perspectives.gui: " + stGuiOut);
        String stFirstOut = new String(vp21.getResource(false, "mymod", "models/item/st_first.json"), StandardCharsets.UTF_8);
        check(!stFirstOut.contains("\"loader\"") && stFirstOut.contains("mymod:item/fp_icon"), "separate_transforms picks first perspective: " + stFirstOut);
        String stChildOut = new String(vp21.getResource(false, "mymod", "models/item/st_child.json"), StandardCharsets.UTF_8);
        check(!stChildOut.contains("\"loader\"") && stChildOut.contains("mymod:item/child_icon"), "separate_transforms picks first child: " + stChildOut);

    }

    private static void testMc26UvAtlasParticleAndOverrides() {
        // 1. Out-of-range UVs without texture_size clamp strictly to [0, 16] on 26.1.2 only.
        String chemOxLike = "{"
            + "\"parent\":\"block/cube_all\","
            + "\"textures\":{\"particle\":\"demo:block/co\",\"all\":\"demo:block/co\"},"
            + "\"elements\":[{"
            + "\"name\":\"bridge\",\"from\":[9,6,6],\"to\":[13,15,7],"
            + "\"faces\":{"
            + "\"up\":{\"uv\":[3.75,0.25,2.75,0],\"texture\":\"#all\"},"
            + "\"down\":{\"uv\":[19.75,0,14.75,1],\"texture\":\"#all\"}"
            + "}}]}";
        String uv29 = "{"
            + "\"textures\":{\"particle\":\"demo:block/a\",\"all\":\"demo:block/a\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{\"north\":{\"uv\":[29,0,40,2],\"texture\":\"#all\"}}}]}";
        String uvNegAndInf = "{"
            + "\"textures\":{\"particle\":\"demo:block/a\",\"all\":\"demo:block/a\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{\"north\":{\"uv\":[-4,18,1e400,-1e400],\"texture\":\"#all\"}}}]}";
        String uvTexSize64 = "{"
            + "\"texture_size\":[64,64],"
            + "\"textures\":{\"particle\":\"demo:block/a\",\"all\":\"demo:block/a\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{"
            + "\"north\":{\"uv\":[29,0,40,2],\"texture\":\"#all\"},"
            + "\"south\":{\"uv\":[0,0,16,16],\"texture\":\"#all\"}"
            + "}}]}";
        String uvTexSize32Overshoot = "{"
            + "\"texture_size\":[32,32],"
            + "\"textures\":{\"particle\":\"demo:block/a\",\"all\":\"demo:block/a\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{\"north\":{\"uv\":[29,0,40,2],\"texture\":\"#all\"}}}]}";
        String uvTexSize32NegOnly = "{"
            + "\"texture_size\":[32,32],"
            + "\"textures\":{\"particle\":\"demo:block/a\",\"all\":\"demo:block/a\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{\"north\":{\"uv\":[-2,0,16,16],\"texture\":\"#all\"}}}]}";
        // Extra whitespace verifies byte-for-byte preservation when already valid in [0, 16].
        String uvAlreadyValid = "{  \"texture_size\" : [32, 32], "
            + "\"textures\": {\"particle\": \"demo:block/a\", \"all\": \"demo:block/a\"}, "
            + "\"elements\": [{\"from\": [0, 0, 0], \"to\": [16, 16, 16], "
            + "\"faces\": {\"north\": {\"uv\": [0, 0, 16, 16], \"texture\": \"#all\"}}}] }";

        // 2. Block model referencing vanilla item/book and a mounted mod item texture + missing mod item texture.
        String blockWithItemTex = "{"
            + "\"textures\":{\"particle\":\"demo:block/frame\",\"book\":\"item/book\","
            + "\"present\":\"demo:item/facade\",\"absent\":\"demo:item/nope\"}}";
        String compositeBlock = "{"
            + "\"parent\":\"minecraft:block/block\",\"loader\":\"neoforge:composite\","
            + "\"children\":{\"a\":{\"parent\":\"demo:block/book_part\"}}}";
        String bookPart = "{"
            + "\"textures\":{\"book\":\"minecraft:item/book\",\"page\":\"demo:block/page\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{\"up\":{\"uv\":[0,0,16,16],\"texture\":\"#book\"}}}]}";
        // Pure item model using only item/ stays untouched (single items.png atlas).
        String pureItem = "{ \"parent\": \"minecraft:item/generated\", \"textures\": {\"layer0\": \"demo:item/facade\"} }";
        // Mixed item model referencing both block/ and item/ aliases item/ onto blocks.png.
        String mixedItem = "{"
            + "\"textures\":{\"particle\":\"demo:block/frame\",\"base\":\"demo:block/frame\",\"icon\":\"item/book\"}}";
        // 3. Missing particle on particleless parent chain vs vanilla cube_all parent.
        String parentBaseNoParticle = "{"
            + "\"parent\":\"block/block\",\"textures\":{\"border\":\"demo:block/border\"}}";
        String childNoParticle = "{"
            + "\"parent\":\"demo:item/base_part\",\"textures\":{\"cable\":\"demo:block/red\"}}";
        String parentWithParticle = "{"
            + "\"parent\":\"block/block\",\"textures\":{\"particle\":\"#cable\"}}";
        String childInheritsParticle = "{"
            + "\"parent\":\"demo:item/base_with_p\",\"textures\":{\"cable\":\"demo:block/blue\"}}";
        String cubeAllNoParticle = "{ \"parent\": \"minecraft:block/cube_all\", \"textures\": {\"all\": \"demo:block/a\"} }";
        // 4. Legacy overrides-only item/generated model.
        String overridesOnly = "{"
            + "\"parent\":\"minecraft:item/generated\","
            + "\"overrides\":["
            + "{\"predicate\":{\"demo:state\":0},\"model\":\"demo:block/ctrl_off\"},"
            + "{\"predicate\":{\"demo:state\":1},\"model\":\"demo:block/ctrl_on\"}"
            + "]}";

        String existingBlocksAtlas = "{"
            + "\"sources\":["
            + "{\"type\":\"minecraft:single\",\"resource\":\"demo:liquid/oil\"},"
            + "{\"type\":\"minecraft:single\",\"resource\":\"minecraft:item/book\",\"sprite\":\"minecraft:block/marrow_item_alias/book\"}"
            + "]}";

        VfsSection slot = buildVfs(
            entry("assets/demo/models/block/chem_ox.json", chemOxLike),
            entry("assets/demo/models/block/uv29.json", uv29),
            entry("assets/demo/models/block/uv_neg_inf.json", uvNegAndInf),
            entry("assets/demo/models/block/uv_ts64.json", uvTexSize64),
            entry("assets/demo/models/block/uv_ts32_over.json", uvTexSize32Overshoot),
            entry("assets/demo/models/block/uv_ts32_neg.json", uvTexSize32NegOnly),
            entry("assets/demo/models/block/uv_valid.json", uvAlreadyValid),
            entry("assets/demo/models/block/book_block.json", blockWithItemTex),
            entry("assets/demo/models/block/book_part.json", bookPart),
            entry("assets/demo/models/block/composite_book.json", compositeBlock),
            entry("assets/demo/textures/item/facade.png", "facade-png"),
            entry("assets/demo/models/item/pure.json", pureItem),
            entry("assets/demo/models/item/mixed.json", mixedItem),
            entry("assets/demo/models/item/base_part.json", parentBaseNoParticle),
            entry("assets/demo/models/item/red_part.json", childNoParticle),
            entry("assets/demo/models/item/base_with_p.json", parentWithParticle),
            entry("assets/demo/models/item/blue_part.json", childInheritsParticle),
            entry("assets/demo/models/block/cube_all.json", cubeAllNoParticle),
            entry("assets/demo/models/block/ctrl_off.json", cubeAllNoParticle),
            entry("assets/demo/models/item/ctrl.json", overridesOnly),
            entry("assets/minecraft/atlases/blocks.json", existingBlocksAtlas)
        );

        // On 1.21.1 and 1.7.10, UV, atlas, particle, and overrides stay completely untouched.
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountSlot(0, slot.vfs, slot.arena);
        checkStr(chemOxLike, vp21.getResource(false, "demo", "models/block/chem_ox.json"), "1.21.1 chem_ox untouched");
        checkStr(uv29, vp21.getResource(false, "demo", "models/block/uv29.json"), "1.21.1 uv29 untouched");
        checkStr(uvTexSize64, vp21.getResource(false, "demo", "models/block/uv_ts64.json"), "1.21.1 uv_ts64 untouched");
        checkStr(blockWithItemTex, vp21.getResource(false, "demo", "models/block/book_block.json"), "1.21.1 block item tex untouched");
        checkStr(childNoParticle, vp21.getResource(false, "demo", "models/item/red_part.json"), "1.21.1 particle untouched");
        checkStr(overridesOnly, vp21.getResource(false, "demo", "models/item/ctrl.json"), "1.21.1 overrides untouched");
        checkStr(existingBlocksAtlas, vp21.getResource(false, "minecraft", "atlases/blocks.json"), "1.21.1 blocks atlas untouched");

        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17.mountSlot(0, slot.vfs, slot.arena);
        checkStr(chemOxLike, vp17.getResource(false, "demo", "models/block/chem_ox.json"), "1.7.10 chem_ox untouched");

        // On 26.1.2, verify UV sanitization, atlas merging, particle fallback, and overrides rewrite.
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp26.mountSlot(0, slot.vfs, slot.arena);

        String chemOut = new String(vp26.getResource(false, "demo", "models/block/chem_ox.json"), StandardCharsets.UTF_8);
        check(chemOut.contains("\"uv\":[3.75,0.25,2.75,0]"), "26.1.2 valid face UV kept exact: " + chemOut);
        check(chemOut.contains("\"uv\":[16,0,14.75,1]"), "26.1.2 out-of-range 19.75 clamped to 16: " + chemOut);

        String uv29Out = new String(vp26.getResource(false, "demo", "models/block/uv29.json"), StandardCharsets.UTF_8);
        check(uv29Out.contains("\"uv\":[16,0,16,2]"), "26.1.2 [29,0,40,2] clamped to [16,0,16,2]: " + uv29Out);

        String uvNegOut = new String(vp26.getResource(false, "demo", "models/block/uv_neg_inf.json"), StandardCharsets.UTF_8);
        check(uvNegOut.contains("\"uv\":[0,16,16,0]"), "26.1.2 neg/inf clamped to [0,16,16,0]: " + uvNegOut);

        String uv64Out = new String(vp26.getResource(false, "demo", "models/block/uv_ts64.json"), StandardCharsets.UTF_8);
        check(uv64Out.contains("\"uv\":[7.25,0,10,0.5]"), "26.1.2 texture_size [64,64] scales [29,0,40,2]: " + uv64Out);
        check(uv64Out.contains("\"uv\":[0,0,4,4]"), "26.1.2 texture_size [64,64] scales sibling face [0,0,16,16]: " + uv64Out);

        String uv32OverOut = new String(vp26.getResource(false, "demo", "models/block/uv_ts32_over.json"), StandardCharsets.UTF_8);
        check(uv32OverOut.contains("\"uv\":[14.5,0,16,1]"), "26.1.2 texture_size [32,32] scales then clamps [29,0,40,2]: " + uv32OverOut);

        String uv32NegOut = new String(vp26.getResource(false, "demo", "models/block/uv_ts32_neg.json"), StandardCharsets.UTF_8);
        check(uv32NegOut.contains("\"uv\":[0,0,16,16]"), "26.1.2 negative-only UV with texture_size clamps without shrinking: " + uv32NegOut);

        checkStr(uvAlreadyValid, vp26.getResource(false, "demo", "models/block/uv_valid.json"), "26.1.2 valid UV model untouched byte-for-byte");

        // Block atlas item sprite aliasing (vanilla item/book + present mod item/facade; absent mod item untouched).
        String bookBlockOut = new String(vp26.getResource(false, "demo", "models/block/book_block.json"), StandardCharsets.UTF_8);
        check(bookBlockOut.contains("\"book\":\"minecraft:block/marrow_item_alias/book\""), "26.1.2 vanilla item/book aliased: " + bookBlockOut);
        check(bookBlockOut.contains("\"present\":\"demo:block/marrow_item_alias/facade\""), "26.1.2 present mod item aliased: " + bookBlockOut);
        check(bookBlockOut.contains("\"absent\":\"demo:item/nope\""), "26.1.2 absent mod item not aliased: " + bookBlockOut);

        String compOut = new String(vp26.getResource(false, "demo", "models/block/composite_book.json"), StandardCharsets.UTF_8);
        check(compOut.contains("minecraft:block/marrow_item_alias/book"), "26.1.2 flattened composite aliases item/book: " + compOut);
        check(compOut.contains("\"particle\":"), "26.1.2 flattened composite has particle: " + compOut);

        checkStr(pureItem, vp26.getResource(false, "demo", "models/item/pure.json"), "26.1.2 pure item/ model untouched byte-for-byte");
        String mixedOut = new String(vp26.getResource(false, "demo", "models/item/mixed.json"), StandardCharsets.UTF_8);
        check(mixedOut.contains("\"icon\":\"minecraft:block/marrow_item_alias/book\""), "26.1.2 mixed item model aliases item/book: " + mixedOut);

        // Merged assets/minecraft/atlases/blocks.json preserves existing entries, deduplicates book, appends facade.
        check(vp26.resourceExists(false, "minecraft", "atlases/blocks.json"), "26.1.2 blocks.json exists");
        String atlasOut = new String(vp26.getResource(false, "minecraft", "atlases/blocks.json"), StandardCharsets.UTF_8);
        check(atlasOut.contains("\"resource\":\"demo:liquid/oil\""), "26.1.2 blocks.json preserves existing source: " + atlasOut);
        check(atlasOut.contains("\"resource\":\"demo:item/facade\",\"sprite\":\"demo:block/marrow_item_alias/facade\""), "26.1.2 blocks.json appends facade alias: " + atlasOut);
        check(!atlasOut.contains("demo:item/nope"), "26.1.2 blocks.json omits absent item sprite: " + atlasOut);
        int firstBook = atlasOut.indexOf("minecraft:block/marrow_item_alias/book");
        int lastBook = atlasOut.lastIndexOf("minecraft:block/marrow_item_alias/book");
        check(firstBook > 0 && firstBook == lastBook, "26.1.2 blocks.json deduplicates existing book alias: " + atlasOut);
        checkStr(existingBlocksAtlas, vp26.getRaw("assets/minecraft/atlases/blocks.json"), "26.1.2 getRaw returns unmerged blocks.json");

        // Particle injection on particleless parent chains only.
        String redOut = new String(vp26.getResource(false, "demo", "models/item/red_part.json"), StandardCharsets.UTF_8);
        check(redOut.contains("\"particle\":\"demo:block/red\""), "26.1.2 missing particle injected on particleless chain: " + redOut);
        checkStr(childInheritsParticle, vp26.getResource(false, "demo", "models/item/blue_part.json"), "26.1.2 child inheriting parent particle untouched");
        checkStr(cubeAllNoParticle, vp26.getResource(false, "demo", "models/block/cube_all.json"), "26.1.2 vanilla cube_all parent untouched");

        // Legacy overrides-only item/generated rewritten to first override model.
        String ctrlOut = new String(vp26.getResource(false, "demo", "models/item/ctrl.json"), StandardCharsets.UTF_8);
        check(ctrlOut.contains("\"parent\":\"demo:block/ctrl_off\""), "26.1.2 overrides-only parent rewritten: " + ctrlOut);
        check(!ctrlOut.contains("\"overrides\""), "26.1.2 overrides removed: " + ctrlOut);

        // Synthesized assets/minecraft/atlases/blocks.json when pack has no minecraft namespace yet.
        VfsSection noMcSlot = buildVfs(
            entry("assets/solo/models/block/b.json", "{\"textures\":{\"particle\":\"solo:block/a\",\"t\":\"item/book\"}}")
        );
        VirtualPackV2 vp26Synth = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp26Synth.mountSlot(0, noMcSlot.vfs, noMcSlot.arena);
        check(vp26Synth.getNamespaces(false).contains("minecraft"), "26.1.2 synthesizes minecraft ns when atlas emitted");
        check(vp26Synth.resourceExists(false, "minecraft", "atlases/blocks.json"), "26.1.2 synthesized blocks.json exists");
        check(vp26Synth.listPaths(false, "minecraft", "atlases").contains("atlases/blocks.json"), "26.1.2 synthesized blocks.json listed");
        String synthAtlas = new String(vp26Synth.getResource(false, "minecraft", "atlases/blocks.json"), StandardCharsets.UTF_8);
        checkStr(
            "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"minecraft:item/book\",\"sprite\":\"minecraft:block/marrow_item_alias/book\"}]}",
            synthAtlas.getBytes(StandardCharsets.UTF_8),
            "26.1.2 synthesized blocks.json exact content"
        );
        final Map<String, String> listedAtlas = new LinkedHashMap<String, String>();
        vp26Synth.listResources(false, "minecraft", "atlases", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String rel, byte[] data) {
                listedAtlas.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq(synthAtlas, listedAtlas.get("atlases/blocks.json"), "26.1.2 listResources emits synthesized blocks.json");
        check(vp26Synth.getRaw("assets/minecraft/atlases/blocks.json") == null, "26.1.2 getRaw stays null when synthesized");
    }

    private static void testMc26VanillaRenameAliases() {
        String soulChain = "{\n"
            + "  \"parent\": \"minecraft:block/chain\",\n"
            + "  \"render_type\": \"minecraft:cutout_mipped\",\n"
            + "  \"textures\": {\n"
            + "    \"all\": \"enderio:block/soul_chain\",\n"
            + "    \"particle\": \"enderio:block/soul_chain\"\n"
            + "  }\n"
            + "}";
        String implicitBlockChain = "{  \"parent\": \"block/chain\", \"textures\": {\"all\": \"block/chain\", \"particle\": \"minecraft:block/chain\"}  }";
        String itemChainParent = "{\"parent\":\"minecraft:item/chain\",\"textures\":{\"layer0\":\"minecraft:item/chain\"}}";
        String implicitItemChain = "{\"parent\":\"item/chain\",\"textures\":{\"layer0\":\"item/chain\"}}";
        String blockWithItemChainTex = "{\"textures\":{\"particle\":\"demo:block/p\",\"link\":\"item/chain\"}}";
        String objSpriteChain = "{\"textures\":{\"particle\":\"demo:block/p\",\"link\":{\"sprite\":\"minecraft:block/chain\"}}}";
        String modChainUntouched = "{  \"parent\": \"enderio:block/chain\", \"textures\": {\"all\": \"mymod:item/chain\", \"particle\": \"demo:block/p\"}  }";
        String chainCmdBlockUntouched = "{  \"parent\": \"minecraft:block/chain_command_block\", \"textures\": {\"particle\": \"minecraft:block/chain_command_block_front\"}  }";
        String ppTexNotRemapped = "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:item/oak_pressure_plate\"}}";

        String[] plateKinds = new String[] {
            "acacia", "birch", "crimson", "dark_oak", "heavy_weighted", "jungle",
            "light_weighted", "oak", "polished_blackstone", "spruce", "stone", "warped"
        };
        List<RawEntry> entries = new ArrayList<RawEntry>();
        entries.add(entry("assets/enderio/models/block/soul_chain.json", soulChain));
        entries.add(entry("assets/demo/models/block/imp_chain.json", implicitBlockChain));
        entries.add(entry("assets/demo/models/item/chain_ref.json", itemChainParent));
        entries.add(entry("assets/demo/models/item/imp_item_chain.json", implicitItemChain));
        entries.add(entry("assets/demo/models/block/blk_item_chain.json", blockWithItemChainTex));
        entries.add(entry("assets/demo/models/block/obj_sprite_chain.json", objSpriteChain));
        entries.add(entry("assets/demo/models/item/mod_chain.json", modChainUntouched));
        entries.add(entry("assets/demo/models/block/chain_cmd.json", chainCmdBlockUntouched));
        entries.add(entry("assets/demo/models/item/pp_tex.json", ppTexNotRemapped));
        entries.add(entry("assets/demo/models/item/imp_oak_pp.json", "{\"parent\":\"item/oak_pressure_plate\"}"));
        for (int i = 0; i < plateKinds.length; i++) {
            String k = plateKinds[i];
            entries.add(entry(
                "assets/enderio/models/item/silent_" + k + "_pressure_plate.json",
                "{\n  \"parent\": \"minecraft:item/" + k + "_pressure_plate\"\n}"
            ));
        }

        VfsSection vfs = buildVfsList(entries);
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp17.mountSlot(0, vfs.vfs, vfs.arena);
        vp21.mountSlot(0, vfs.vfs, vfs.arena);
        vp26.mountSlot(0, vfs.vfs, vfs.arena);

        // 26.1.2 rewrites soul_chain and preserves its custom enderio:block/soul_chain textures.
        checkStr(
            "{\"parent\":\"minecraft:block/iron_chain\",\"render_type\":\"minecraft:cutout_mipped\","
                + "\"textures\":{\"all\":\"enderio:block/soul_chain\",\"particle\":\"enderio:block/soul_chain\"}}",
            vp26.getResource(false, "enderio", "models/block/soul_chain.json"),
            "26.1.2 soul_chain parent remapped to minecraft:block/iron_chain"
        );
        // 1.21.1 and 1.7.10 remain byte-for-byte untouched.
        checkStr(soulChain, vp21.getResource(false, "enderio", "models/block/soul_chain.json"), "1.21.1 soul_chain untouched");
        checkStr(soulChain, vp17.getResource(false, "enderio", "models/block/soul_chain.json"), "1.7.10 soul_chain untouched");

        // Implicit and explicit chain model/texture refs.
        checkStr(
            "{\"parent\":\"minecraft:block/iron_chain\",\"textures\":{\"all\":\"minecraft:block/iron_chain\",\"particle\":\"minecraft:block/iron_chain\"}}",
            vp26.getResource(false, "demo", "models/block/imp_chain.json"),
            "26.1.2 implicit block/chain parent and textures remapped"
        );
        checkStr(implicitBlockChain, vp21.getResource(false, "demo", "models/block/imp_chain.json"), "1.21.1 implicit block/chain untouched");
        checkStr(implicitBlockChain, vp17.getResource(false, "demo", "models/block/imp_chain.json"), "1.7.10 implicit block/chain untouched");

        checkStr(
            "{\"parent\":\"minecraft:item/iron_chain\",\"textures\":{\"layer0\":\"minecraft:item/iron_chain\"}}",
            vp26.getResource(false, "demo", "models/item/chain_ref.json"),
            "26.1.2 minecraft:item/chain remapped to minecraft:item/iron_chain"
        );
        checkStr(itemChainParent, vp21.getResource(false, "demo", "models/item/chain_ref.json"), "1.21.1 item/chain untouched");
        checkStr(
            "{\"parent\":\"minecraft:item/iron_chain\",\"textures\":{\"layer0\":\"minecraft:item/iron_chain\"}}",
            vp26.getResource(false, "demo", "models/item/imp_item_chain.json"),
            "26.1.2 implicit item/chain remapped to minecraft:item/iron_chain"
        );

        // Block model referencing item/chain remaps before block-atlas aliasing and points blocks.json at iron_chain.
        checkStr(
            "{\"textures\":{\"particle\":\"demo:block/p\",\"link\":\"minecraft:block/marrow_item_alias/iron_chain\"}}",
            vp26.getResource(false, "demo", "models/block/blk_item_chain.json"),
            "26.1.2 block model item/chain texture remapped then atlas-aliased"
        );
        byte[] atlasBytes = vp26.getResource(false, "minecraft", "atlases/blocks.json");
        check(atlasBytes != null, "26.1.2 blocks.json synthesized for aliased item/iron_chain");
        String atlasStr = new String(atlasBytes, StandardCharsets.UTF_8);
        check(
            atlasStr.contains("\"resource\":\"minecraft:item/iron_chain\"")
                && atlasStr.contains("\"sprite\":\"minecraft:block/marrow_item_alias/iron_chain\"")
                && !atlasStr.contains("\"minecraft:item/chain\""),
            "26.1.2 blocks.json references minecraft:item/iron_chain instead of removed chain: " + atlasStr
        );

        // Object texture {"sprite": "minecraft:block/chain"} remapped cleanly.
        checkStr(
            "{\"textures\":{\"particle\":\"demo:block/p\",\"link\":{\"sprite\":\"minecraft:block/iron_chain\"}}}",
            vp26.getResource(false, "demo", "models/block/obj_sprite_chain.json"),
            "26.1.2 object sprite minecraft:block/chain remapped"
        );

        // Non-vanilla namespaces and unrelated vanilla prefix names remain untouched.
        checkStr(modChainUntouched, vp26.getResource(false, "demo", "models/item/mod_chain.json"), "26.1.2 mod chain untouched");
        checkStr(chainCmdBlockUntouched, vp26.getResource(false, "demo", "models/block/chain_cmd.json"), "26.1.2 chain_command_block untouched");

        // All 12 removed 1.21.1 pressure plate item-model parents remap to minecraft:block/* on 26.1.2 only.
        for (int i = 0; i < plateKinds.length; i++) {
            String k = plateKinds[i];
            String rel = "models/item/silent_" + k + "_pressure_plate.json";
            String raw = "{\n  \"parent\": \"minecraft:item/" + k + "_pressure_plate\"\n}";
            checkStr(
                "{\"parent\":\"minecraft:block/" + k + "_pressure_plate\"}",
                vp26.getResource(false, "enderio", rel),
                "26.1.2 pressure plate parent remapped: " + k
            );
            checkStr(raw, vp21.getResource(false, "enderio", rel), "1.21.1 pressure plate untouched: " + k);
            checkStr(raw, vp17.getResource(false, "enderio", rel), "1.7.10 pressure plate untouched: " + k);
        }
        checkStr(
            "{\"parent\":\"minecraft:block/oak_pressure_plate\"}",
            vp26.getResource(false, "demo", "models/item/imp_oak_pp.json"),
            "26.1.2 implicit item/oak_pressure_plate parent remapped"
        );
        checkStr(ppTexNotRemapped, vp26.getResource(false, "demo", "models/item/pp_tex.json"), "26.1.2 pressure plate texture ref is not remapped");

        // Direct lookup of assets/minecraft/models/{block,item}/chain.json on 26.1.2+ only.
        VirtualPackV2 empty26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        VirtualPackV2 empty21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 empty17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        check(empty26.getNamespaces(false).isEmpty(), "26.1.2 empty pack namespaces stay empty");
        check(empty26.resourceExists(false, "minecraft", "models/block/chain.json"), "26.1.2 direct block/chain exists");
        checkStr("{\"parent\":\"minecraft:block/iron_chain\"}", empty26.getResource(false, "minecraft", "models/block/chain.json"), "26.1.2 direct block/chain redirect");
        check(empty26.resourceExists(false, "minecraft", "models/item/chain.json"), "26.1.2 direct item/chain exists");
        checkStr("{\"parent\":\"minecraft:item/iron_chain\"}", empty26.getResource(false, "minecraft", "models/item/chain.json"), "26.1.2 direct item/chain redirect");
        check(!empty26.resourceExists(true, "minecraft", "models/block/chain.json"), "26.1.2 server data block/chain absent");
        check(empty26.getResource(true, "minecraft", "models/block/chain.json") == null, "26.1.2 server data block/chain null");
        check(!empty21.resourceExists(false, "minecraft", "models/block/chain.json"), "1.21.1 direct block/chain absent");
        check(empty21.getResource(false, "minecraft", "models/block/chain.json") == null, "1.21.1 direct block/chain null");
        check(!empty21.resourceExists(false, "minecraft", "models/item/chain.json"), "1.21.1 direct item/chain absent");
        check(!empty17.resourceExists(false, "minecraft", "models/block/chain.json"), "1.7.10 direct block/chain absent");

        // Explicit slot-mounted minecraft:models/block/chain.json overrides the synthesized redirect.
        String customChain = "{\"parent\":\"demo:block/custom_chain\",\"textures\":{\"particle\":\"demo:block/custom_chain\"}}";
        VfsSection overrideVfs = buildVfs(entry("assets/minecraft/models/block/chain.json", customChain));
        empty26.mountSlot(0, overrideVfs.vfs, overrideVfs.arena);
        checkStr(customChain, empty26.getResource(false, "minecraft", "models/block/chain.json"), "26.1.2 explicit block/chain override wins");
    }

    private static void testLegacy17VanillaClasspathFallback() throws Exception {
        Path tmpDir = Files.createTempDirectory("vp2-mc17-cp-");
        Path bucketFile = tmpDir.resolve("assets/minecraft/textures/items/bucket_empty.png");
        Path stickFile = tmpDir.resolve("assets/minecraft/textures/items/stick.png");
        Path waterFile = tmpDir.resolve("assets/minecraft/textures/blocks/water_still.png");
        Path waterMeta = tmpDir.resolve("assets/minecraft/textures/blocks/water_still.png.mcmeta");
        Path fireFile = tmpDir.resolve("assets/minecraft/textures/blocks/fire_layer_0.png");
        Path fireMeta = tmpDir.resolve("assets/minecraft/textures/blocks/fire_layer_0.png.mcmeta");
        Path soulSandFile = tmpDir.resolve("assets/minecraft/textures/blocks/soul_sand.png");
        Files.createDirectories(bucketFile.getParent());
        Files.createDirectories(waterFile.getParent());
        Files.write(bucketFile, "cp-bucket-empty".getBytes(StandardCharsets.UTF_8));
        Files.write(stickFile, "cp-stick".getBytes(StandardCharsets.UTF_8));
        Files.write(waterFile, "cp-water-still".getBytes(StandardCharsets.UTF_8));
        Files.write(waterMeta, "cp-water-meta".getBytes(StandardCharsets.UTF_8));
        Files.write(fireFile, "cp-fire-0".getBytes(StandardCharsets.UTF_8));
        Files.write(fireMeta, "cp-fire-meta".getBytes(StandardCharsets.UTF_8));
        Files.write(soulSandFile, "cp-soul-sand".getBytes(StandardCharsets.UTF_8));

        VfsSection modSlot = buildVfs(
            entry("assets/mek/models/item/brine_bucket.json", "{\"parent\":\"neoforge:item/bucket\",\"fluid\":\"mek:brine\",\"loader\":\"neoforge:fluid_container\"}"),
            entry("assets/mek/models/block/heavy_water.json", "{\"textures\":{\"particle\":\"minecraft:block/water_still\"}}"),
            entry("assets/rs/models/item/debug_stick.json", "{\"parent\":\"item/generated\",\"textures\":{\"layer0\":\"minecraft:item/stick\"}}"),
            entry("assets/eio/blockstates/cold_fire.json", "{\"multipart\":[{\"apply\":[{\"model\":\"eio:block/fire_floor0\"}]}]}"),
            entry("assets/eio/models/block/fire_floor0.json", "{\"parent\":\"minecraft:block/fire_floor0\"}"),
            entry("assets/eio/blockstates/enderman_head.json", "{\"variants\":{\"\":{\"model\":\"minecraft:block/skull\"}}}"),
            entry("assets/eio/blockstates/wall_enderman_head.json", "{\"variants\":{\"\":{\"model\":\"minecraft:block/skull\"}}}"),
            entry("assets/eio/textures/items/brine_bucket.png.mcmeta", "orphan-mod-meta"),
            entry("assets/mek/textures/items/brine_bucket.png.mcmeta", "orphan-mek-bucket-meta"),
            entry("assets/mek/textures/fluid/oil.png", "mod-fluid-oil")
        );

        ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
        try (java.net.URLClassLoader cpLoader = new java.net.URLClassLoader(
            new java.net.URL[] { tmpDir.toUri().toURL() },
            prevTccl
        )) {
            Thread.currentThread().setContextClassLoader(cpLoader);
            VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
            vp17.mountSlot(0, modSlot.vfs, modSlot.arena);

            checkStr("cp-bucket-empty", vp17.getResource(false, "mek", "textures/items/brine_bucket.png"), "1.7.10 fluid_container bucket -> classpath bucket_empty");
            check(vp17.resourceExists(false, "mek", "textures/items/brine_bucket.png"), "1.7.10 bucket exists via classpath");
            check(vp17.getResource(false, "mek", "textures/items/brine_bucket.png.mcmeta") == null, "1.7.10 classpath bucket never inherits orphan clot mcmeta");
            check(!vp17.resourceExists(false, "mek", "textures/items/brine_bucket.png.mcmeta"), "1.7.10 classpath bucket mcmeta resourceExists false");

            // Model-less *_bucket.png checks textures/fluid/<stem>.png first, then bucket_empty.png.
            checkStr("mod-fluid-oil", vp17.getResource(false, "mek", "textures/items/oil_bucket.png"), "1.7.10 model-less bucket uses textures/fluid/<stem>.png");
            checkStr("cp-bucket-empty", vp17.getResource(false, "mek", "textures/items/unknown_bucket.png"), "1.7.10 model-less bucket falls back to bucket_empty");

            // Animated vanilla water_still and fire_layer_0 carry their matching classpath .png.mcmeta.
            checkStr("cp-water-still", vp17.getResource(false, "mek", "textures/blocks/heavy_water.png"), "1.7.10 heavy_water -> water_still");
            checkStr("cp-water-meta", vp17.getResource(false, "mek", "textures/blocks/heavy_water.png.mcmeta"), "1.7.10 heavy_water mcmeta paired from classpath");
            check(vp17.resourceExists(false, "mek", "textures/blocks/heavy_water.png.mcmeta"), "1.7.10 heavy_water mcmeta exists");
            checkStr("cp-fire-0", vp17.getResource(false, "eio", "textures/blocks/cold_fire.png"), "1.7.10 cold_fire -> fire_layer_0");
            checkStr("cp-fire-meta", vp17.getResource(false, "eio", "textures/blocks/cold_fire.png.mcmeta"), "1.7.10 cold_fire mcmeta paired from classpath");

            checkStr("cp-stick", vp17.getResource(false, "rs", "textures/items/debug_stick.png"), "1.7.10 debug_stick -> stick");
            check(vp17.getResource(false, "rs", "textures/items/debug_stick.png.mcmeta") == null, "1.7.10 debug_stick has no mcmeta");
            checkStr("cp-soul-sand", vp17.getResource(false, "eio", "textures/blocks/enderman_head.png"), "1.7.10 enderman_head -> soul_sand");
            checkStr("cp-soul-sand", vp17.getResource(false, "eio", "textures/blocks/wall_enderman_head.png"), "1.7.10 wall_enderman_head -> soul_sand");

            // Direct minecraft: lookups are never proxied onto classpath.
            check(vp17.getResource(false, "minecraft", "textures/items/bucket_empty.png") == null, "1.7.10 minecraft namespace not proxied to classpath");
            // getRaw() and modern MC versions remain untouched.
            check(vp17.getRaw("assets/mek/textures/items/brine_bucket.png") == null, "1.7.10 getRaw untouched");
            VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
            vp21.mountSlot(0, modSlot.vfs, modSlot.arena);
            check(vp21.getResource(false, "mek", "textures/items/brine_bucket.png") == null, "1.21.1 ignores legacy classpath fallback");

            // Explicit clot minecraft: texture overrides classpath and stays isolated from classpath mcmeta.
            VfsSection mcOverride = buildVfs(
                entry("assets/minecraft/textures/blocks/water_still.png", "clot-water-static")
            );
            vp17.mountSlot(1, mcOverride.vfs, mcOverride.arena);
            checkStr("clot-water-static", vp17.getResource(false, "mek", "textures/blocks/heavy_water.png"), "clot minecraft texture overrides classpath");
            check(vp17.getResource(false, "mek", "textures/blocks/heavy_water.png.mcmeta") == null, "clot static minecraft texture does not inherit classpath mcmeta");
        } finally {
            Thread.currentThread().setContextClassLoader(prevTccl);
            Files.deleteIfExists(soulSandFile);
            Files.deleteIfExists(fireMeta);
            Files.deleteIfExists(fireFile);
            Files.deleteIfExists(waterMeta);
            Files.deleteIfExists(waterFile);
            Files.deleteIfExists(stickFile);
            Files.deleteIfExists(bucketFile);
            Files.deleteIfExists(bucketFile.getParent());
            Files.deleteIfExists(waterFile.getParent());
            Files.deleteIfExists(tmpDir.resolve("assets/minecraft/textures"));
            Files.deleteIfExists(tmpDir.resolve("assets/minecraft"));
            Files.deleteIfExists(tmpDir.resolve("assets"));
            Files.deleteIfExists(tmpDir);
        }
    }



    private static void testLegacy17BlockFallbackVanillaMapAndSoundsFilter() throws Exception {
        // 1. Direct 1.21.1 -> 1.7.10 vanilla block icon mapping (plus rejection of templates and bad IDs).
        VirtualPackV2 empty17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        String[][] directCases = {
            { "minecraft:block/oak_planks", "planks_oak" },
            { "minecraft:spruce_planks", "planks_spruce" },
            { "birch_planks", "planks_birch" },
            { "block/jungle_planks", "planks_jungle" },
            { "minecraft:block/acacia_planks", "planks_acacia" },
            { "minecraft:block/dark_oak_planks", "planks_big_oak" },
            { "minecraft:block/mangrove_planks", "planks_acacia" },
            { "minecraft:block/cherry_planks", "planks_jungle" },
            { "minecraft:block/bamboo_planks", "planks_birch" },
            { "minecraft:block/crimson_planks", "planks_big_oak" },
            { "minecraft:block/warped_planks", "planks_spruce" },
            { "minecraft:block/stone", "stone" },
            { "minecraft:block/cobblestone", "cobblestone" },
            { "minecraft:block/lever", "lever" },
            { "minecraft:block/lever_on", "lever" },
            { "minecraft:block/polished_blackstone", "stone" },
            { "minecraft:block/crafting_table", "crafting_table_front" },
            { "minecraft:block/oak_trapdoor", "trapdoor" },
            { "minecraft:block/oak_trapdoor_bottom", "trapdoor" },
            { "minecraft:block/iron_trapdoor", "iron_block" },
            { "minecraft:block/heavy_weighted_pressure_plate", "iron_block" },
            { "minecraft:block/light_weighted_pressure_plate", "gold_block" },
            { "minecraft:block/stone_bricks", "stonebrick" },
            { "minecraft:block/stone_brick_stairs_inner", "stonebrick" },
            { "minecraft:block/light_gray_wool", "wool_colored_silver" },
            { "minecraft:block/fire_0", "fire_layer_0" },
            { "minecraft:block/fire_floor1", "fire_layer_1" },
            { "minecraft:block/skull", "soul_sand" }
        };
        for (int i = 0; i < directCases.length; i++) {
            checkEq(directCases[i][1], empty17.resolveLegacy17VanillaTextureName(directCases[i][0]),
                "direct 1.7.10 vanilla icon for " + directCases[i][0]);
        }
        String[] nullDirectCases = {
            null, "", ":stone", "minecraft:block/cube_all", "minecraft:block/block",
            "minecraft:block/orientable", "minecraft:block/template_pressure_plate_up",
            "minecraft:block/not_a_real_block", "minecraft:../escape", "../bad:stone", "demo:../x"
        };
        for (int i = 0; i < nullDirectCases.length; i++) {
            check(empty17.resolveLegacy17VanillaTextureName(nullDirectCases[i]) == null,
                "null 1.7.10 vanilla icon for " + nullDirectCases[i]);
        }

        // 2. Deterministic blockstate/model/painted_block resolution covering all 34 1.7.10 log cases,
        //    plus blockstate -> model -> parent -> #ref chains, priority (lever/up/bottom), depth-16 bound,
        //    cycles, and painted_block mounted parent cycle safety.
        String[][] paintedCases = {
            { "painted_crafting_table", "minecraft:crafting_table", "crafting_table_front" },
            { "painted_fence", "minecraft:oak_fence", "planks_oak" },
            { "painted_fence_gate", "minecraft:oak_fence_gate", "planks_oak" },
            { "painted_glowstone", "minecraft:glowstone", "glowstone" },
            { "painted_redstone_block", "minecraft:redstone_block", "redstone_block" },
            { "painted_sand", "minecraft:sand", "sand" },
            { "painted_slab", "minecraft:oak_slab", "planks_oak" },
            { "painted_stairs", "minecraft:oak_stairs", "planks_oak" },
            { "painted_trapdoor", "minecraft:oak_trapdoor", "trapdoor" },
            { "painted_travel_anchor", "minecraft:dirt", "dirt" },
            { "painted_wall", "minecraft:cobblestone_wall", "cobblestone" },
            { "painted_wooden_pressure_plate", "minecraft:oak_pressure_plate", "planks_oak" }
        };
        String[] leverNames = {
            "resetting_lever_five", "resetting_lever_five_inv",
            "resetting_lever_sixty", "resetting_lever_sixty_inv",
            "resetting_lever_ten", "resetting_lever_ten_inv",
            "resetting_lever_thirty", "resetting_lever_thirty_inv",
            "resetting_lever_three_hundred", "resetting_lever_three_hundred_inv"
        };
        String[][] plateCases = {
            { "silent_acacia_pressure_plate", "minecraft:block/acacia_pressure_plate", "planks_acacia" },
            { "silent_birch_pressure_plate", "minecraft:block/birch_pressure_plate", "planks_birch" },
            { "silent_crimson_pressure_plate", "minecraft:block/crimson_pressure_plate", "planks_big_oak" },
            { "silent_dark_oak_pressure_plate", "minecraft:block/dark_oak_pressure_plate", "planks_big_oak" },
            { "silent_heavy_weighted_pressure_plate", "minecraft:block/heavy_weighted_pressure_plate", "iron_block" },
            { "silent_jungle_pressure_plate", "minecraft:block/jungle_pressure_plate", "planks_jungle" },
            { "silent_light_weighted_pressure_plate", "minecraft:block/light_weighted_pressure_plate", "gold_block" },
            { "silent_oak_pressure_plate", "minecraft:block/oak_pressure_plate", "planks_oak" },
            { "silent_polished_blackstone_pressure_plate", "minecraft:block/polished_blackstone_pressure_plate", "stone" },
            { "silent_spruce_pressure_plate", "minecraft:block/spruce_pressure_plate", "planks_spruce" },
            { "silent_stone_pressure_plate", "minecraft:block/stone_pressure_plate", "stone" },
            { "silent_warped_pressure_plate", "minecraft:block/warped_pressure_plate", "planks_spruce" }
        };

        List<RawEntry> entries = new ArrayList<RawEntry>();
        for (int i = 0; i < paintedCases.length; i++) {
            String name = paintedCases[i][0];
            entries.add(entry("assets/enderio/blockstates/" + name + ".json",
                "{\"variants\":{\"\":{\"model\":\"enderio:block/" + name + "\"}}}"));
            entries.add(entry("assets/enderio/models/block/" + name + ".json",
                "{\"loader\":\"enderio:painted_block\",\"reference\":\"" + paintedCases[i][1] + "\"}"));
        }
        for (int i = 0; i < leverNames.length; i++) {
            entries.add(entry("assets/enderio/blockstates/" + leverNames[i] + ".json",
                "{\"variants\":{\"powered=false\":{\"model\":\"minecraft:block/lever\"},\"powered=true\":{\"model\":\"minecraft:block/lever_on\"}}}"));
        }
        for (int i = 0; i < plateCases.length; i++) {
            entries.add(entry("assets/enderio/blockstates/" + plateCases[i][0] + ".json",
                "{\"variants\":{\"powered=false\":{\"model\":\"" + plateCases[i][1] + "\"},\"powered=true\":{\"model\":\"" + plateCases[i][1] + "_down\"}}}"));
        }

        // Cross-namespace VFS texture via blockstate -> model -> parent -> #ref (16-hop #ref + 16-hop parent).
        entries.add(entry("assets/demo/blockstates/ref_deep.json",
            "{\"variants\":{\"\":{\"model\":\"demo:block/vp16_0\"}}}"));
        for (int i = 0; i < 16; i++) {
            entries.add(entry("assets/demo/models/block/vp16_" + i + ".json",
                "{\"parent\":\"demo:block/vp16_" + (i + 1) + "\"}"));
        }
        StringBuilder refTex = new StringBuilder("{\"textures\":{\"all\":\"#r0\"");
        for (int i = 0; i < 15; i++) {
            refTex.append(",\"r").append(i).append("\":\"#r").append(i + 1).append("\"");
        }
        refTex.append(",\"r15\":\"othermod:block/shared\"}}");
        entries.add(entry("assets/demo/models/block/vp16_16.json", refTex.toString()));
        entries.add(entry("assets/othermod/textures/block/shared.png", "cross-ns-shared"));

        // Depth-16 vs depth-17 vanilla model resolution + 2-node parent cycle + painted_block cycle.
        for (int i = 0; i < 16; i++) {
            entries.add(entry("assets/demo/models/block/van16_" + i + ".json",
                "{\"parent\":\"demo:block/van16_" + (i + 1) + "\"}"));
        }
        entries.add(entry("assets/demo/models/block/van16_16.json",
            "{\"parent\":\"minecraft:block/dark_oak_pressure_plate\"}"));
        for (int i = 0; i < 17; i++) {
            entries.add(entry("assets/demo/models/block/van17_" + i + ".json",
                "{\"parent\":\"demo:block/van17_" + (i + 1) + "\"}"));
        }
        entries.add(entry("assets/demo/models/block/van17_17.json",
            "{\"parent\":\"minecraft:block/dark_oak_pressure_plate\"}"));
        entries.add(entry("assets/demo/models/block/vcyc_a.json", "{\"parent\":\"demo:block/vcyc_b\"}"));
        entries.add(entry("assets/demo/models/block/vcyc_b.json", "{\"parent\":\"demo:block/vcyc_a\"}"));

        // Lever key beats particle; painted_block with explicit textures keeps mod texture;
        // painted_block referencing mounted cyclic minecraft model stays safe.
        entries.add(entry("assets/demo/models/block/lever_prio.json",
            "{\"textures\":{\"particle\":\"minecraft:block/cobblestone\",\"lever\":\"minecraft:block/lever\"}}"));
        entries.add(entry("assets/demo/models/block/painted_textured.json",
            "{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:sand\",\"textures\":{\"all\":\"demo:block/own\"}}"));
        entries.add(entry("assets/demo/textures/block/own.png", "own-mod-tex"));
        entries.add(entry("assets/demo/textures/block/direct_own.png", "direct-own-tex"));
        entries.add(entry("assets/demo/models/block/painted_cyc.json",
            "{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:gravel\"}"));
        entries.add(entry("assets/minecraft/models/block/gravel.json",
            "{\"parent\":\"demo:block/painted_cyc\"}"));

        // sounds.json fixtures (5 missing oggs with .wav siblings, mixed event, event refs, valid-only, malformed).
        String eioSoundsRaw = "{"
            + "\"item.wrench_click\":{\"subtitle\":\"sub.wc\",\"sounds\":[{\"name\":\"enderio:item/wrench_click\",\"volume\":0.8,\"pitch\":1.0,\"stream\":false}]},"
            + "\"machine.alloy_smelter\":{\"subtitle\":\"sub.as\",\"sounds\":[{\"name\":\"enderio:machine/alloy_smelter\",\"volume\":0.55,\"pitch\":1.0,\"stream\":false}]},"
            + "\"machine.generator\":{\"subtitle\":\"sub.gen\",\"sounds\":[{\"name\":\"enderio:machine/generator\",\"volume\":0.65,\"pitch\":1.0,\"stream\":false}]},"
            + "\"machine.sag_mill\":{\"subtitle\":\"sub.sm\",\"sounds\":[{\"name\":\"enderio:machine/sag_mill\",\"volume\":0.6,\"pitch\":1.0,\"stream\":false}]},"
            + "\"machine.zlogic_zap\":{\"subtitle\":\"sub.zz\",\"sounds\":[{\"name\":\"enderio:machine/zlogic_zap\",\"volume\":0.7,\"pitch\":1.0,\"stream\":false}]}"
            + "}";
        entries.add(entry("assets/enderio/sounds.json", eioSoundsRaw));
        entries.add(entry("assets/enderio/sounds/item/wrench_click.wav", "RIFF-wc"));
        entries.add(entry("assets/enderio/sounds/machine/alloy_smelter.wav", "RIFF-as"));
        entries.add(entry("assets/enderio/sounds/machine/generator.wav", "RIFF-gen"));
        entries.add(entry("assets/enderio/sounds/machine/sag_mill.wav", "RIFF-sm"));
        entries.add(entry("assets/enderio/sounds/machine/zlogic_zap.wav", "RIFF-zz"));

        String mixSoundsRaw = "{"
            + "\"ev.fwd_alias\":{\"sounds\":[{\"name\":\"ev.only_missing\",\"type\":\"event\"}]},"
            + "\"ev.only_missing\":{\"sounds\":[\"demo:missing_a\",\"missing_unqual\"]},"
            + "\"ev.empty\":{\"sounds\":[]},"
            + "\"ev.mixed\":{\"subtitle\":\"sub.m\",\"sounds\":["
            + "\"demo:missing_b\","
            + "\"minecraft:../escape\","
            + "\"minecraft:random/click\","
            + "{\"name\":\":random/pop\",\"volume\":0.5},"
            + "\"present_unqual\","
            + "{\"name\":\"demo:present_qual\",\"pitch\":1.25},"
            + "{\"name\":\"demo:cross_slot\",\"stream\":true}"
            + "]},"
            + "\"ev.valid_alias\":{\"sounds\":[{\"name\":\"demo:ev.mixed\",\"type\":\"event\"},{\"name\":\"minecraft:ui.button.click\",\"type\":\"event\"}]},"
            + "\"ev.late\":{\"sounds\":[\"demo:added_later\"]}"
            + "}";
        entries.add(entry("assets/demo/sounds.json", mixSoundsRaw));
        entries.add(entry("assets/demo/sounds/present_unqual.ogg", "OggS-1"));
        entries.add(entry("assets/demo/sounds/present_qual.ogg", "OggS-2"));
        String okOnlySoundsRaw = "{  \"ev.ok\": { \"sounds\": [\"okmod:hum\"] }  }";
        entries.add(entry("assets/okmod/sounds.json", okOnlySoundsRaw));
        entries.add(entry("assets/okmod/sounds/hum.ogg", "OggS-ok"));
        String badSoundsRaw = "{not-json";
        entries.add(entry("assets/badmod/sounds.json", badSoundsRaw));

        VfsSection slot0 = buildVfsList(entries);
        VfsSection slot1 = buildVfs(entry("assets/demo/sounds/cross_slot.ogg", "OggS-3"));
        VfsSection slot2 = buildVfs(entry("assets/demo/sounds/added_later.ogg", "OggS-4"));

        // Prepare temp classpath directory with all referenced 1.7.10 vanilla block textures.
        Path tmpDir = Files.createTempDirectory("vp2-mc17-34-");
        Path blocksDir = tmpDir.resolve("assets/minecraft/textures/blocks");
        Files.createDirectories(blocksDir);
        Set<String> cpIcons = new LinkedHashSet<String>(Arrays.asList(
            "crafting_table_front", "planks_oak", "glowstone", "redstone_block", "sand",
            "trapdoor", "dirt", "cobblestone", "lever", "planks_acacia", "planks_birch",
            "planks_big_oak", "iron_block", "planks_jungle", "gold_block", "stone",
            "planks_spruce", "gravel"
        ));
        for (String icon : cpIcons) {
            Files.write(blocksDir.resolve(icon + ".png"), ("cp-" + icon).getBytes(StandardCharsets.UTF_8));
        }

        ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
        try (java.net.URLClassLoader cpLoader = new java.net.URLClassLoader(
            new java.net.URL[] { tmpDir.toUri().toURL() }, prevTccl
        )) {
            Thread.currentThread().setContextClassLoader(cpLoader);
            VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
            VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
            VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
            vp17.mountSlot(0, slot0.vfs, slot0.arena);
            vp17.mountSlot(1, slot1.vfs, slot1.arena);
            vp21.mountSlot(0, slot0.vfs, slot0.arena);
            vp26.mountSlot(0, slot0.vfs, slot0.arena);

            // Verify all 34/34 block textures via both helper and getResource/resourceExists.
            for (int i = 0; i < leverNames.length; i++) {
                String name = leverNames[i];
                checkEq("lever", vp17.resolveLegacy17VanillaTextureName("enderio:" + name), "helper lever " + name);
                checkStr("cp-lever", vp17.getResource(false, "enderio", "textures/blocks/" + name + ".png"), "bytes lever " + name);
            }
            for (int i = 0; i < plateCases.length; i++) {
                String name = plateCases[i][0];
                String want = plateCases[i][2];
                checkEq(want, vp17.resolveLegacy17VanillaTextureName("enderio:" + name), "helper plate " + name);
                checkStr("cp-" + want, vp17.getResource(false, "enderio", "textures/blocks/" + name + ".png"), "bytes plate " + name);
            }

            // Cross-namespace VFS hit, depth-16 vs depth-17, cycles, priority, mod-owned texture suppression.
            checkStr("cross-ns-shared", vp17.getResource(false, "demo", "textures/blocks/ref_deep.png"),
                "16-hop parent + 16-hop #ref resolves cross-namespace VFS PNG");
            check(vp17.resolveLegacy17VanillaTextureName("demo:ref_deep") == null,
                "block with cross-namespace VFS PNG returns null vanilla name");
            checkEq("planks_big_oak", vp17.resolveLegacy17VanillaTextureName("demo:van16_0"), "depth-16 vanilla parent succeeds");
            checkStr("cp-planks_big_oak", vp17.getResource(false, "demo", "textures/blocks/van16_0.png"), "depth-16 vanilla bytes");
            check(vp17.resolveLegacy17VanillaTextureName("demo:van17_0") == null, "depth-17 vanilla parent stopped");
            check(vp17.getResource(false, "demo", "textures/blocks/van17_0.png") == null, "depth-17 vanilla bytes stopped");
            check(vp17.resolveLegacy17VanillaTextureName("demo:vcyc_a") == null, "parent cycle safe null");
            check(vp17.getResource(false, "demo", "textures/blocks/vcyc_a.png") == null, "parent cycle bytes safe null");
            checkEq("lever", vp17.resolveLegacy17VanillaTextureName("demo:lever_prio"), "lever texture key beats particle");
            checkStr("own-mod-tex", vp17.getResource(false, "demo", "textures/blocks/painted_textured.png"), "textured painted_block keeps mod tex");
            check(vp17.resolveLegacy17VanillaTextureName("demo:painted_textured") == null, "textured painted_block helper null");
            check(vp17.resolveLegacy17VanillaTextureName("demo:direct_own") == null, "direct mod texture helper null");
            checkStr("{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:sand\"}",
                vp17.getResource(false, "enderio", "models/block/painted_sand.json"),
                "1.7.10 served painted_sand model JSON stays untouched");
            checkStr("{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:sand\"}",
                vp21.getResource(false, "enderio", "models/block/painted_sand.json"),
                "1.21.1 served painted_sand model JSON stays untouched");

            // 3. sounds.json filtering on 1.7.10.
            check(vp17.resourceExists(false, "enderio", "sounds.json"), "1.7.10 enderio sounds.json still exists");
            checkStr("{}", vp17.getResource(false, "enderio", "sounds.json"), "1.7.10 strips all 5 wav-only enderio sounds");
            checkStr(eioSoundsRaw, vp17.getRaw("assets/enderio/sounds.json"), "1.7.10 getRaw keeps original enderio sounds.json");
            checkStr(eioSoundsRaw, vp21.getResource(false, "enderio", "sounds.json"), "1.21.1 sounds.json untouched");
            checkStr(eioSoundsRaw, vp26.getResource(false, "enderio", "sounds.json"), "26.1.2 sounds.json untouched");
            final Map<String, String> listedEio = new LinkedHashMap<String, String>();
            vp17.listResources(false, "enderio", "sounds.json", new BiConsumer<String, byte[]>() {
                @Override
                public void accept(String rel, byte[] data) {
                    listedEio.put(rel, new String(data, StandardCharsets.UTF_8));
                }
            });
            checkEq("{}", listedEio.get("sounds.json"), "1.7.10 listResources filters sounds.json");

            String mixOut = new String(vp17.getResource(false, "demo", "sounds.json"), StandardCharsets.UTF_8);
            check(!mixOut.contains("ev.fwd_alias"), "dropped forward event alias: " + mixOut);
            check(!mixOut.contains("ev.only_missing"), "dropped all-missing event: " + mixOut);
            check(!mixOut.contains("ev.empty"), "dropped empty event: " + mixOut);
            check(!mixOut.contains("ev.late"), "dropped late-mounted missing event: " + mixOut);
            check(!mixOut.contains("missing_b"), "dropped missing_b: " + mixOut);
            check(!mixOut.contains("escape"), "dropped unsafe minecraft traversal: " + mixOut);
            check(mixOut.contains("\"subtitle\":\"sub.m\""), "kept subtitle: " + mixOut);
            check(mixOut.contains("\"minecraft:random/click\""), "kept minecraft sound string: " + mixOut);
            check(mixOut.contains("\":random/pop\""), "kept leading-colon minecraft sound: " + mixOut);
            check(mixOut.contains("\"present_unqual\""), "kept unqualified same-namespace ogg: " + mixOut);
            check(mixOut.contains("\"demo:present_qual\""), "kept qualified ogg: " + mixOut);
            check(mixOut.contains("\"demo:cross_slot\""), "kept cross-slot ogg: " + mixOut);
            check(mixOut.contains("ev.valid_alias"), "kept valid event alias: " + mixOut);
            check(mixOut.contains("minecraft:ui.button.click"), "kept minecraft event alias: " + mixOut);
            checkStr(okOnlySoundsRaw, vp17.getResource(false, "okmod", "sounds.json"), "valid-only sounds.json preserved byte-for-byte");
            checkStr(badSoundsRaw, vp17.getResource(false, "badmod", "sounds.json"), "malformed sounds.json preserved byte-for-byte");

            // Mounting a slot that supplies added_later.ogg invalidates the sounds.json filter cache.
            vp17.mountSlot(2, slot2.vfs, slot2.arena);
            String mixAfter = new String(vp17.getResource(false, "demo", "sounds.json"), StandardCharsets.UTF_8);
            check(mixAfter.contains("ev.late"), "mountSlot invalidates legacy sounds.json cache: " + mixAfter);
        } finally {
            Thread.currentThread().setContextClassLoader(prevTccl);
            for (String icon : cpIcons) {
                Files.deleteIfExists(blocksDir.resolve(icon + ".png"));
            }
            Files.deleteIfExists(blocksDir);
            Files.deleteIfExists(tmpDir.resolve("assets/minecraft/textures"));
            Files.deleteIfExists(tmpDir.resolve("assets/minecraft"));
            Files.deleteIfExists(tmpDir.resolve("assets"));
            Files.deleteIfExists(tmpDir);
        }

        // 4. Optional read-only probe against enderio-8.2.12-beta.jar and vanilla 1.7.10 client JAR (no hardcoded user paths).
    }

    private static void testLegacy17FluidPrecedenceAndSoundCycleAndDomainParsing() throws Exception {
        List<RawEntry> entries = new ArrayList<RawEntry>();

        // 1. Mounted fluid textures beat vanilla parent/texture fallbacks for PNG and .png.mcmeta.
        entries.add(entry("assets/demo/models/block/oil.json", "{\"parent\":\"minecraft:block/oak_planks\"}"));
        entries.add(entry("assets/demo/textures/fluid/oil.png", "mod-oil-fluid"));
        entries.add(entry("assets/demo/textures/fluid/oil.png.mcmeta", "mod-oil-meta"));
        entries.add(entry("assets/demo/models/block/tar.json", "{\"textures\":{\"particle\":\"minecraft:block/water_still\"}}"));
        entries.add(entry("assets/demo/textures/fluid/tar.png", "mod-tar-fluid"));
        entries.add(entry("assets/demo/models/block/brine.json", "{\"parent\":\"minecraft:block/oak_planks\"}"));
        entries.add(entry("assets/demo/textures/block/brine_still.png", "mod-brine-still"));
        entries.add(entry("assets/demo/models/block/sludge.json", "{\"parent\":\"minecraft:block/oak_planks\"}"));
        entries.add(entry("assets/demo/textures/liquid/sludge.png", "mod-sludge-liquid"));

        // 2. Cyclic type="event" sound aliases on 1.7.10.
        entries.add(entry("assets/cyc1/sounds.json", "{"
            + "\"a\":{\"sounds\":[{\"name\":\"b\",\"type\":\"event\"},\"missing_file\"]},"
            + "\"b\":{\"sounds\":[{\"name\":\"a\",\"type\":\"event\"}]}"
            + "}"));
        String pureCycleRaw = "{"
            + "\"a\":{\"sounds\":[{\"name\":\"b\",\"type\":\"event\"}]},"
            + "\"b\":{\"sounds\":[{\"name\":\"a\",\"type\":\"event\"}]}"
            + "}";
        entries.add(entry("assets/cycpure/sounds.json", pureCycleRaw));
        entries.add(entry("assets/cycself/sounds.json", "{"
            + "\"self\":{\"sounds\":[{\"name\":\"self\",\"type\":\"event\"}]},"
            + "\"self_ok\":{\"sounds\":[{\"name\":\"self_ok\",\"type\":\"event\"},\"ok\"]}"
            + "}"));
        entries.add(entry("assets/cycself/sounds/ok.ogg", "OggS-self"));
        entries.add(entry("assets/cyctail/sounds.json", "{"
            + "\"entry\":{\"sounds\":[{\"name\":\"c1\",\"type\":\"event\"}]},"
            + "\"c1\":{\"sounds\":[{\"name\":\"c2\",\"type\":\"event\"}]},"
            + "\"c2\":{\"sounds\":[{\"name\":\"c3\",\"type\":\"event\"}]},"
            + "\"c3\":{\"sounds\":[{\"name\":\"c1\",\"type\":\"event\"}]}"
            + "}"));
        entries.add(entry("assets/cycmix1/sounds.json", "{"
            + "\"a\":{\"sounds\":[{\"name\":\"b\",\"type\":\"event\"},\"ok\"]},"
            + "\"b\":{\"sounds\":[{\"name\":\"a\",\"type\":\"event\"}]}"
            + "}"));
        entries.add(entry("assets/cycmix1/sounds/ok.ogg", "OggS-m1"));
        entries.add(entry("assets/cycmix2/sounds.json", "{"
            + "\"b\":{\"sounds\":[{\"name\":\"a\",\"type\":\"event\"}]},"
            + "\"a\":{\"sounds\":[{\"name\":\"b\",\"type\":\"event\"},\"ok\"]}"
            + "}"));
        entries.add(entry("assets/cycmix2/sounds/ok.ogg", "OggS-m2"));
        entries.add(entry("assets/cycqual/sounds.json", "{"
            + "\"qa\":{\"sounds\":[{\"name\":\"cycqual:qb\",\"type\":\"event\"}]},"
            + "\"qb\":{\"sounds\":[{\"name\":\"CYCQUAL:qa\",\"type\":\"event\"}]}"
            + "}"));
        entries.add(entry("assets/cycdup/sounds.json", "{"
            + "\"da\":{\"sounds\":[{\"name\":\"db\",\"type\":\"event\"},{\"name\":\"db\",\"type\":\"event\"}]},"
            + "\"db\":{\"sounds\":[{\"name\":\"da\",\"type\":\"event\"},{\"name\":\"da\",\"type\":\"event\"}]}"
            + "}"));
        String dagRaw = "{  \"top\":{\"sounds\":[{\"name\":\"left\",\"type\":\"event\"},{\"name\":\"right\",\"type\":\"event\"}]},"
            + "\"left\":{\"sounds\":[{\"name\":\"leaf\",\"type\":\"event\"}]},"
            + "\"right\":{\"sounds\":[{\"name\":\"leaf\",\"type\":\"event\"}]},"
            + "\"leaf\":{\"sounds\":[\"ok\"]}  }";
        entries.add(entry("assets/dag/sounds.json", dagRaw));
        entries.add(entry("assets/dag/sounds/ok.ogg", "OggS-dag"));

        // 5000-node cycle verifies iterative DFS avoids stack overflow.
        StringBuilder deep = new StringBuilder(5000 * 52);
        deep.append('{');
        for (int i = 0; i < 5000; i++) {
            if (i > 0) {
                deep.append(',');
            }
            int next = (i + 1) % 5000;
            deep.append("\"e").append(i).append("\":{\"sounds\":[{\"name\":\"e").append(next).append("\",\"type\":\"event\"}]}");
        }
        deep.append('}');
        entries.add(entry("assets/cycdeep/sounds.json", deep.toString()));

        // 3. Qualified sound file domain parsing (1.7.10 single-arg ResourceLocation rules).
        entries.add(entry("assets/dom/sounds.json", "{"
            + "\"ev.upper_ok\":{\"sounds\":[\"DOM:hum\"]},"
            + "\"ev.mixed_ok\":{\"sounds\":[{\"name\":\"DoM:hum\"}]},"
            + "\"ev.upper_missing\":{\"sounds\":[\"DOM:missing\"]},"
            + "\"ev.upper_only_vfs\":{\"sounds\":[\"OTHER:only_up\"]},"
            + "\"ev.colon0\":{\"sounds\":[\":random/pop\"]},"
            + "\"ev.colon1\":{\"sounds\":[\"a:random/click\"]},"
            + "\"ev.colon1_unsafe\":{\"sounds\":[\"a:../escape\"]},"
            + "\"ev.colon2_missing\":{\"sounds\":[\"aa:missing\"]},"
            + "\"ev.colon2_ok\":{\"sounds\":[\"AA:hit\"]},"
            + "\"ev.unqual\":{\"sounds\":[\"hum\"]}"
            + "}"));
        entries.add(entry("assets/dom/sounds/hum.ogg", "OggS-hum"));
        entries.add(entry("assets/aa/sounds/hit.ogg", "OggS-hit"));
        entries.add(entry("assets/OTHER/sounds/only_up.ogg", "OggS-up"));
        String upperOwnRaw = "{  \"ev.own\":{\"sounds\":[\"tone\"]}  }";
        entries.add(entry("assets/UPPEROWN/sounds.json", upperOwnRaw));
        entries.add(entry("assets/UPPEROWN/sounds/tone.ogg", "OggS-tone"));
        String domExactRaw = "{  \"ev.ok\":{\"sounds\":[\"DOMEXACT:hum\",\"x:random/pop\"]}  }";
        entries.add(entry("assets/domexact/sounds.json", domExactRaw));
        entries.add(entry("assets/domexact/sounds/hum.ogg", "OggS-ex"));

        VfsSection slot0 = buildVfsList(entries);

        Path tmpDir = Files.createTempDirectory("vp2-mc17-fluid-snd-");
        Path blocksDir = tmpDir.resolve("assets/minecraft/textures/blocks");
        Files.createDirectories(blocksDir);
        Files.write(blocksDir.resolve("planks_oak.png"), "cp-planks".getBytes(StandardCharsets.UTF_8));
        Files.write(blocksDir.resolve("planks_oak.png.mcmeta"), "cp-planks-meta".getBytes(StandardCharsets.UTF_8));
        Files.write(blocksDir.resolve("water_still.png"), "cp-water".getBytes(StandardCharsets.UTF_8));
        Files.write(blocksDir.resolve("water_still.png.mcmeta"), "cp-water-meta".getBytes(StandardCharsets.UTF_8));

        ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
        try (java.net.URLClassLoader cpLoader = new java.net.URLClassLoader(
            new java.net.URL[] { tmpDir.toUri().toURL() }, prevTccl
        )) {
            Thread.currentThread().setContextClassLoader(cpLoader);
            VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
            VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
            VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
            vp17.mountSlot(0, slot0.vfs, slot0.arena);
            vp21.mountSlot(0, slot0.vfs, slot0.arena);
            vp26.mountSlot(0, slot0.vfs, slot0.arena);

            // Fluid precedence checks.
            check(vp17.resolveLegacy17VanillaTextureName("demo:oil") == null, "oil helper null for mounted fluid");
            checkStr("mod-oil-fluid", vp17.getResource(false, "demo", "textures/blocks/oil.png"), "oil serves mounted fluid PNG");
            checkStr("mod-oil-meta", vp17.getResource(false, "demo", "textures/blocks/oil.png.mcmeta"), "oil serves mounted fluid mcmeta");
            check(vp17.resolveLegacy17VanillaTextureName("demo:tar") == null, "tar helper null for mounted fluid");
            checkStr("mod-tar-fluid", vp17.getResource(false, "demo", "textures/blocks/tar.png"), "tar serves mounted fluid PNG");
            check(vp17.getResource(false, "demo", "textures/blocks/tar.png.mcmeta") == null, "tar never inherits vanilla water_still mcmeta");
            check(!vp17.resourceExists(false, "demo", "textures/blocks/tar.png.mcmeta"), "tar mcmeta resourceExists false");
            check(vp17.resolveLegacy17VanillaTextureName("demo:brine") == null, "brine helper null for mounted _still");
            checkStr("mod-brine-still", vp17.getResource(false, "demo", "textures/blocks/brine.png"), "brine serves mounted _still PNG");
            check(vp17.resolveLegacy17VanillaTextureName("demo:sludge") == null, "sludge helper null for mounted liquid");
            checkStr("mod-sludge-liquid", vp17.getResource(false, "demo", "textures/blocks/sludge.png"), "sludge serves mounted liquid PNG");
            check(vp21.getResource(false, "demo", "textures/blocks/oil.png") == null, "1.21.1 ignores legacy fluid fallback");

            // Cyclic event alias checks.
            checkStr("{}", vp17.getResource(false, "cyc1", "sounds.json"), "2-cycle plus missing file drops both events");
            checkStr("{}", vp17.getResource(false, "cycpure", "sounds.json"), "pure 2-cycle drops both events without missing files");
            checkStr(pureCycleRaw, vp17.getRaw("assets/cycpure/sounds.json"), "getRaw leaves pure cycle untouched");
            checkStr(pureCycleRaw, vp21.getResource(false, "cycpure", "sounds.json"), "1.21.1 leaves pure cycle untouched");
            checkStr(pureCycleRaw, vp26.getResource(false, "cycpure", "sounds.json"), "26.1.2 leaves pure cycle untouched");
            String selfOut = new String(vp17.getResource(false, "cycself", "sounds.json"), StandardCharsets.UTF_8);
            check(!selfOut.contains("\"self\""), "pure self-loop dropped: " + selfOut);
            check(selfOut.contains("\"self_ok\"") && selfOut.contains("\"ok\"") && !selfOut.contains("\"event\""),
                "self-loop edge stripped while keeping valid file: " + selfOut);
            checkStr("{}", vp17.getResource(false, "cyctail", "sounds.json"), "3-cycle and incoming tail all dropped");
            String mix1Out = new String(vp17.getResource(false, "cycmix1", "sounds.json"), StandardCharsets.UTF_8);
            check(!mix1Out.contains("\"b\"") && mix1Out.contains("\"a\"") && mix1Out.contains("\"ok\"")
                && !mix1Out.contains("\"event\""), "cycle with valid file on first node drops empty peer and keeps valid: " + mix1Out);
            String mix2Out = new String(vp17.getResource(false, "cycmix2", "sounds.json"), StandardCharsets.UTF_8);
            check(mix2Out.contains("\"b\"") && mix2Out.contains("\"a\"") && mix2Out.contains("\"ok\"")
                && !mix2Out.contains("\"name\":\"b\""), "cycle with valid file on second node breaks back edge: " + mix2Out);
            checkStr("{}", vp17.getResource(false, "cycqual", "sounds.json"), "qualified same-file cycle drops both events");
            checkStr("{}", vp17.getResource(false, "cycdup", "sounds.json"), "duplicate cyclic edges drop both events");
            checkStr(dagRaw, vp17.getResource(false, "dag", "sounds.json"), "acyclic diamond DAG preserved byte-for-byte");
            checkStr("{}", vp17.getResource(false, "cycdeep", "sounds.json"), "5000-node cycle handled iteratively");

            // Domain parsing checks.
            String domOut = new String(vp17.getResource(false, "dom", "sounds.json"), StandardCharsets.UTF_8);
            check(domOut.contains("ev.upper_ok"), "uppercase explicit domain lowercased to match mounted ogg: " + domOut);
            check(domOut.contains("ev.mixed_ok"), "mixed-case explicit domain lowercased to match mounted ogg: " + domOut);
            check(!domOut.contains("ev.upper_missing"), "uppercase explicit domain still drops missing ogg: " + domOut);
            check(!domOut.contains("ev.upper_only_vfs"), "uppercase explicit domain does not match uppercase-only VFS dir: " + domOut);
            check(domOut.contains("ev.colon0"), "colon at index 0 treated as minecraft: " + domOut);
            check(domOut.contains("ev.colon1\""), "colon at index 1 treated as minecraft: " + domOut);
            check(!domOut.contains("ev.colon1_unsafe"), "colon at index 1 still rejects traversal: " + domOut);
            check(!domOut.contains("ev.colon2_missing"), "colon at index 2 checks explicit 2-char domain: " + domOut);
            check(domOut.contains("ev.colon2_ok"), "colon at index 2 lowercases explicit 2-char domain: " + domOut);
            check(domOut.contains("ev.unqual"), "unqualified name kept in owning domain: " + domOut);
            checkStr(upperOwnRaw, vp17.getResource(false, "UPPEROWN", "sounds.json"),
                "unqualified file retains uppercase owning domain");
            checkStr(domExactRaw, vp17.getResource(false, "domexact", "sounds.json"),
                "all-valid normalized domain sounds.json preserved byte-for-byte");
        } finally {
            Thread.currentThread().setContextClassLoader(prevTccl);
            Files.deleteIfExists(blocksDir.resolve("planks_oak.png"));
            Files.deleteIfExists(blocksDir.resolve("planks_oak.png.mcmeta"));
            Files.deleteIfExists(blocksDir.resolve("water_still.png"));
            Files.deleteIfExists(blocksDir.resolve("water_still.png.mcmeta"));
            Files.deleteIfExists(blocksDir);
            Files.deleteIfExists(tmpDir.resolve("assets/minecraft/textures"));
            Files.deleteIfExists(tmpDir.resolve("assets/minecraft"));
            Files.deleteIfExists(tmpDir.resolve("assets"));
            Files.deleteIfExists(tmpDir);
        }
    }


    private static byte[] readZipEntryBounded(ZipFile zf, ZipEntry ze, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        try (InputStream in = zf.getInputStream(ze)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > maxBytes - total) {
                    throw new IOException("zip entry exceeds limit: " + ze.getName());
                }
                out.write(buf, 0, n);
                total += n;
            }
        }
        return out.toByteArray();
    }

    private static byte[] buildMcntWithEnchantments(McntDefs.EnchantmentDef... defs) {
        final int[] strides = {
            48, 88, 56, 48, 56, 40, 32, 32, 40, 40, 64, 48, 32, 32, 56, 32
        };
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[defs.length];
        int[] lens = new int[defs.length];
        for (int i = 0; i < defs.length; i++) {
            String id = defs[i].id;
            if (id != null && !id.isEmpty()) {
                byte[] b = id.getBytes(StandardCharsets.UTF_8);
                offs[i] = pool.size();
                lens[i] = b.length;
                pool.write(b, 0, b.length);
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int cursor = McntDefs.MCNT_HEADER_AND_DIR_BYTES;
        int enchOff = defs.length == 0 ? 0 : cursor;
        cursor += defs.length * McntDefs.STRIDE_ENCHANTMENT;
        int poolOff = poolBytes.length == 0 ? 0 : cursor;
        cursor += poolBytes.length;

        byte[] mcnt = new byte[cursor];
        Xxh64.putLe32(mcnt, 0, McntDefs.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, McntDefs.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 8, 0);
        Xxh64.putLe32(mcnt, 12, McntDefs.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, cursor);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        for (int t = 0; t < McntDefs.MCNT_TABLE_COUNT; t++) {
            Xxh64.putLe32(mcnt, McntDefs.MCNT_HEADER_BYTES + t * 16 + 8, strides[t]);
        }
        int enchDir = McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_ENCHANTMENT * 16;
        Xxh64.putLe32(mcnt, enchDir, enchOff);
        Xxh64.putLe32(mcnt, enchDir + 4, defs.length);
        for (int i = 0; i < defs.length; i++) {
            McntDefs.EnchantmentDef d = defs[i];
            int rec = enchOff + i * McntDefs.STRIDE_ENCHANTMENT;
            HostCoreRuntime.putLe64(mcnt, rec, Xxh64.hash(d.id));
            Xxh64.putLe32(mcnt, rec + 8, offs[i]);
            Xxh64.putLe32(mcnt, rec + 12, lens[i]);
            mcnt[rec + 16] = (byte) d.minLevel;
            mcnt[rec + 17] = (byte) d.maxLevel;
            mcnt[rec + 18] = (byte) (d.weight & 0xFF);
            mcnt[rec + 19] = (byte) ((d.weight >>> 8) & 0xFF);
            mcnt[rec + 20] = (byte) (d.minCostBase & 0xFF);
            mcnt[rec + 21] = (byte) ((d.minCostBase >>> 8) & 0xFF);
            mcnt[rec + 22] = (byte) (d.minCostPerLvl & 0xFF);
            mcnt[rec + 23] = (byte) ((d.minCostPerLvl >>> 8) & 0xFF);
            mcnt[rec + 24] = (byte) (d.maxCostBase & 0xFF);
            mcnt[rec + 25] = (byte) ((d.maxCostBase >>> 8) & 0xFF);
            mcnt[rec + 26] = (byte) (d.maxCostPerLvl & 0xFF);
            mcnt[rec + 27] = (byte) ((d.maxCostPerLvl >>> 8) & 0xFF);
            mcnt[rec + 28] = (byte) (d.anvilCost & 0xFF);
            mcnt[rec + 29] = (byte) ((d.anvilCost >>> 8) & 0xFF);
            mcnt[rec + 30] = (byte) (d.targetMask & 0xFF);
            mcnt[rec + 31] = (byte) ((d.targetMask >>> 8) & 0xFF);
            Xxh64.putLe32(mcnt, rec + 32, d.flags);
            Xxh64.putLe32(mcnt, rec + 36, d.exclusiveGroup);
        }
        if (poolBytes.length > 0) {
            System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        }
        return mcnt;
    }

    private static McntDefs.EnchantmentDef makeEnchantDef(String id, int weight, int targetMask) {
        return new McntDefs.EnchantmentDef(
            0, id, 0L, 0, 0, 1, 3, weight, 12, 10, 32, 15, 4, targetMask, 0, 1
        );
    }

    private static byte[] buildMcntOnlyClotImage(byte[] mcnt) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES];
        out.write(header, 0, header.length);
        int[] offGran = new int[16];
        int[] elems = new int[16];
        long[] lens = new long[16];
        pad64(out);
        offGran[HostCoreRuntime.SECT_CONTENT_DEFS] = out.size() >>> 6;
        elems[HostCoreRuntime.SECT_CONTENT_DEFS] = 1;
        lens[HostCoreRuntime.SECT_CONTENT_DEFS] = mcnt.length;
        out.write(mcnt, 0, mcnt.length);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.SECT_CONTENT_DEFS + 1);
        for (int i = 0; i < 16; i++) {
            int base = HostCoreRuntime.CLOT_HEADER_BYTES + i * 16;
            Xxh64.putLe32(img, base, offGran[i]);
            Xxh64.putLe32(img, base + 4, elems[i]);
            HostCoreRuntime.putLe64(img, base + 8, lens[i]);
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static byte[] readAllStream(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[256];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String repeatChar(char c, int count) {
        char[] buf = new char[count];
        Arrays.fill(buf, c);
        return new String(buf);
    }

    private static String buildEnchantJson(
        String description,
        String supportedItems,
        String weight,
        String maxLevel,
        String minCost,
        String maxCost,
        String anvilCost,
        String slots,
        String extraFields
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        String[][] fields = {
            {"description", description},
            {"supported_items", supportedItems},
            {"weight", weight},
            {"max_level", maxLevel},
            {"min_cost", minCost},
            {"max_cost", maxCost},
            {"anvil_cost", anvilCost},
            {"slots", slots}
        };
        for (int i = 0; i < fields.length; i++) {
            if (fields[i][1] != null) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append('"').append(fields[i][0]).append("\":").append(fields[i][1]);
            }
        }
        if (extraFields != null && !extraFields.isEmpty()) {
            if (!first) {
                sb.append(',');
            }
            sb.append(extraFields);
        }
        sb.append('}');
        return sb.toString();
    }

    private static void testEnchantmentSynthesisAndExplicitAllowlist() throws IOException {
        // 1. Direct isSafeVanillaServerData checks for explicit enchantment JSONs (complete schema + loader-only keys).
        String baseDesc = "{\"translate\":\"enchantment.ember.scorching\"}";
        String baseItems = "\"#minecraft:enchantable/sword\"";
        String baseMinCost = "{\"base\":12,\"per_level_above_first\":10}";
        String baseMaxCost = "{\"base\":32,\"per_level_above_first\":15}";
        String baseSlots = "[\"mainhand\"]";
        String validEnch = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{}");
        String nfCondEnch = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"neoforge:conditions\":[],\"effects\":{}");
        String nfNestedEnch = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"neoforge:scale\":2}}]}");
        String forgeCondEnch = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"forge:conditions\":[],\"effects\":{}");
        String customKeyEnch = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"ember:burn\":[]}");
        String customCodecEnch = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:post_attack\":[{\"effect\":{\"type\":\"ember:zap\"}}]}");
        String partialNoDescOrCosts = "{\"anvil_cost\":2,\"effects\":{},\"max_level\":2,\"slots\":[\"mainhand\"],\"supported_items\":\"#minecraft:enchantable/sword\",\"weight\":5}";
        String effectsOnly = "{\"effects\":{}}";
        String validNoEffects = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null);
        String validWithOptionals = buildEnchantJson(
            "[\"Scorching\",{\"text\":\"!\",\"extra\":[\"+\"]}]",
            "[\"minecraft:diamond_sword\",\"iron_sword\"]",
            "1024",
            "255",
            "{\"base\":-5,\"per_level_above_first\":0}",
            "{\"base\":0,\"per_level_above_first\":20}",
            "0",
            "[\"any\",\"mainhand\",\"offhand\",\"hand\",\"feet\",\"legs\",\"chest\",\"head\",\"armor\",\"body\"]",
            "\"primary_items\":\"#minecraft:enchantable/sword\",\"exclusive_set\":\"#minecraft:exclusive_set/damage\",\"effects\":{}"
        );
        String validStringDesc = buildEnchantJson("\"Scorching\"", "\"diamond_sword\"", "1", "1", baseMinCost, baseMaxCost, "2147483647", "[]", null);
        String validObjectDesc = buildEnchantJson("{\"type\":\"object\",\"sprite\":\"minecraft:item/diamond\"}", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null);
        String saddleEnch = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", "[\"saddle\"]", "\"effects\":{}");

        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/scorching.json", validEnch.getBytes(StandardCharsets.UTF_8)), "valid complete enchantment json allowed");
        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/no_effects.json", validNoEffects.getBytes(StandardCharsets.UTF_8)), "enchantment without optional effects allowed");
        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/optionals.json", validWithOptionals.getBytes(StandardCharsets.UTF_8)), "enchantment with optional fields and array description allowed");
        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/str_desc.json", validStringDesc.getBytes(StandardCharsets.UTF_8)), "enchantment with plain string description and boundary ints allowed");
        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/obj_desc.json", validObjectDesc.getBytes(StandardCharsets.UTF_8)), "enchantment with object sprite description allowed");
        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/saddle.json", saddleEnch.getBytes(StandardCharsets.UTF_8)), "saddle slot allowed in version-agnostic check");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/empty.json", "{}".getBytes(StandardCharsets.UTF_8)), "empty object enchantment rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/enchantment/empty.json", "{}".getBytes(StandardCharsets.UTF_8)), "empty object minecraft enchantment rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/partial.json", partialNoDescOrCosts.getBytes(StandardCharsets.UTF_8)), "partial enchantment missing description/costs rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/effects_only.json", effectsOnly.getBytes(StandardCharsets.UTF_8)), "effects-only enchantment rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/nf.json", nfCondEnch.getBytes(StandardCharsets.UTF_8)), "neoforge:conditions enchantment rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/nf_nested.json", nfNestedEnch.getBytes(StandardCharsets.UTF_8)), "nested neoforge key enchantment rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/forge.json", forgeCondEnch.getBytes(StandardCharsets.UTF_8)), "forge:conditions enchantment rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/custom_key.json", customKeyEnch.getBytes(StandardCharsets.UTF_8)), "custom effect map key rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/custom_codec.json", customCodecEnch.getBytes(StandardCharsets.UTF_8)), "custom effect codec rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/arr.json", "[]".getBytes(StandardCharsets.UTF_8)), "non-object enchantment json rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/.json", validEnch.getBytes(StandardCharsets.UTF_8)), "empty-stem enchantment json rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/note.txt", validEnch.getBytes(StandardCharsets.UTF_8)), "non-json enchantment entry rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/neoforge/enchantment/nf_ns.json", validEnch.getBytes(StandardCharsets.UTF_8)), "neoforge namespace enchantment rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/forge/enchantment/f_ns.json", validEnch.getBytes(StandardCharsets.UTF_8)), "forge namespace enchantment rejected");

        // Missing required fields and malformed field shapes/ranges.
        String[][] invalidSchemas = {
            {"missing description", buildEnchantJson(null, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"missing supported_items", buildEnchantJson(baseDesc, null, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"missing weight", buildEnchantJson(baseDesc, baseItems, null, "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"missing max_level", buildEnchantJson(baseDesc, baseItems, "5", null, baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"missing min_cost", buildEnchantJson(baseDesc, baseItems, "5", "2", null, baseMaxCost, "2", baseSlots, null)},
            {"missing max_cost", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, null, "2", baseSlots, null)},
            {"missing anvil_cost", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, null, baseSlots, null)},
            {"missing slots", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", null, null)},
            {"null description", buildEnchantJson("null", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"empty object description", buildEnchantJson("{}", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"empty array description", buildEnchantJson("[]", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"numeric description", buildEnchantJson("42", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"boolean description", buildEnchantJson("true", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"style-only description", buildEnchantJson("{\"color\":\"red\"}", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"non-string translate", buildEnchantJson("{\"translate\":123}", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"empty extra array", buildEnchantJson("{\"text\":\"hi\",\"extra\":[]}", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"non-array extra", buildEnchantJson("{\"text\":\"hi\",\"extra\":\"bad\"}", baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"empty supported_items", buildEnchantJson(baseDesc, "\"\"", "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"bare hash supported_items", buildEnchantJson(baseDesc, "\"#\"", "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"uppercase tag supported_items", buildEnchantJson(baseDesc, "\"#Bad:tag\"", "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"uppercase item supported_items", buildEnchantJson(baseDesc, "\"Bad:sword\"", "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"tag inside supported_items array", buildEnchantJson(baseDesc, "[\"#minecraft:enchantable/sword\"]", "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"traversal supported_items", buildEnchantJson(baseDesc, "\"minecraft:../evil\"", "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"numeric supported_items", buildEnchantJson(baseDesc, "123", "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"null primary_items", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"primary_items\":null")},
            {"bad primary_items", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"primary_items\":\"#\"")},
            {"weight zero", buildEnchantJson(baseDesc, baseItems, "0", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"weight negative", buildEnchantJson(baseDesc, baseItems, "-1", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"weight too high", buildEnchantJson(baseDesc, baseItems, "1025", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"weight float", buildEnchantJson(baseDesc, baseItems, "1.5", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"weight string", buildEnchantJson(baseDesc, baseItems, "\"5\"", "2", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"weight duplicate invalid", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"weight\":0")},
            {"max_level zero", buildEnchantJson(baseDesc, baseItems, "5", "0", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"max_level too high", buildEnchantJson(baseDesc, baseItems, "5", "256", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"max_level float", buildEnchantJson(baseDesc, baseItems, "5", "2.0", baseMinCost, baseMaxCost, "2", baseSlots, null)},
            {"min_cost missing base", buildEnchantJson(baseDesc, baseItems, "5", "2", "{\"per_level_above_first\":5}", baseMaxCost, "2", baseSlots, null)},
            {"min_cost missing per_level", buildEnchantJson(baseDesc, baseItems, "5", "2", "{\"base\":5}", baseMaxCost, "2", baseSlots, null)},
            {"min_cost float base", buildEnchantJson(baseDesc, baseItems, "5", "2", "{\"base\":1.5,\"per_level_above_first\":5}", baseMaxCost, "2", baseSlots, null)},
            {"max_cost scalar", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, "10", "2", baseSlots, null)},
            {"anvil_cost negative", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "-1", baseSlots, null)},
            {"anvil_cost overflow", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2147483648", baseSlots, null)},
            {"anvil_cost float", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "1.5", baseSlots, null)},
            {"slots string", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", "\"mainhand\"", null)},
            {"slots unknown value", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", "[\"bogus\"]", null)},
            {"slots numeric element", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", "[123]", null)},
            {"null exclusive_set", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"exclusive_set\":null")},
            {"tag in exclusive_set array", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"exclusive_set\":[\"#minecraft:exclusive_set/damage\"]")},
            {"null effects", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":null")},
            {"array effects", buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":[]")}
        };
        for (int i = 0; i < invalidSchemas.length; i++) {
            check(
                !VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/bad_" + i + ".json", invalidSchemas[i][1].getBytes(StandardCharsets.UTF_8)),
                "invalid enchantment rejected: " + invalidSchemas[i][0]
            );
        }

        // 2. MCNT synthesis across 1.21.1, 26.1.2, and 1.7.10 no-op (including MCNT-only clot without SECT_ASSET_VFS).
        McntDefs.EnchantmentDef scorching = makeEnchantDef("ember:scorching", 4, McntDefs.TOOL_SWORD);
        McntDefs.EnchantmentDef nested = makeEnchantDef("ember:sub/cinder", 7, McntDefs.TOOL_PICKAXE);
        byte[] mcntBasic = buildMcntWithEnchantments(scorching, nested);
        byte[] mcntOnlyClot = buildMcntOnlyClotImage(mcntBasic);

        String expected21 = McntDefs.synthesizeEnchantmentJson(scorching, HostAbi.MC_1_21_1, "ember:scorching");
        String expected26 = McntDefs.synthesizeEnchantmentJson(scorching, HostAbi.MC_26_1_2, "ember:scorching");
        check(expected21.contains("#minecraft:swords"), "1.21.1 expected json uses swords tag");
        check(expected26.contains("#minecraft:swords"), "26.1.2 expected json uses swords tag");

        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountClotImage(0, mcntOnlyClot, true);
        checkEq(setOf("ember"), vp21.getNamespaces(true), "1.21.1 server namespaces include synthesized enchantment namespace");
        checkEq(Collections.emptySet(), vp21.getNamespaces(false), "1.21.1 client namespaces untouched by enchantment synthesis");
        check(vp21.resourceExists(true, "ember", "enchantment/scorching.json"), "1.21.1 resourceExists true for synthesized");
        check(!vp21.resourceExists(false, "ember", "enchantment/scorching.json"), "1.21.1 client resourceExists false");
        check(vp21.getResource(false, "ember", "enchantment/scorching.json") == null, "1.21.1 client getResource null");
        byte[] got21 = vp21.getResource(true, "ember", "enchantment/scorching.json");
        checkStr(expected21, got21, "1.21.1 synthesized enchantment matches ProxyEntityFactory");
        // Mutating returned buffer must not corrupt cached snapshot bytes.
        got21[0] = 'X';
        checkStr(expected21, vp21.getResource(true, "ember", "enchantment/scorching.json"), "1.21.1 getResource returns defensive copy");
        try (InputStream in = vp21.openResource(true, "ember", "enchantment/scorching.json")) {
            check(in != null, "1.21.1 openResource non-null");
            checkStr(expected21, readAllStream(in), "1.21.1 openResource matches");
        }
        checkEq(
            Arrays.asList("enchantment/scorching.json", "enchantment/sub/cinder.json"),
            vp21.listPaths(true, "ember", "enchantment"),
            "1.21.1 listPaths discovers synthesized enchantments"
        );
        final Map<String, String> listed21 = new LinkedHashMap<String, String>();
        vp21.listResources(true, "ember", "enchantment", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String rel, byte[] bytes) {
                listed21.put(rel, new String(bytes, StandardCharsets.UTF_8));
                if (bytes.length > 0) {
                    bytes[0] = 'Y';
                }
            }
        });
        checkEq(2, listed21.size(), "1.21.1 listResources emits both synthesized enchantments");
        checkEq(expected21, listed21.get("enchantment/scorching.json"), "1.21.1 listResources scorching payload");
        check(listed21.get("enchantment/sub/cinder.json").contains("\"enchantment.ember.sub.cinder\""), "1.21.1 nested translate key");
        checkStr(expected21, vp21.getResource(true, "ember", "enchantment/scorching.json"), "1.21.1 listResources returns defensive copy");
        check(vp21.getRaw("data/ember/enchantment/scorching.json") == null, "1.21.1 getRaw returns null for synthesized-only entry");

        // 26.1.2 mountClotFile (BLAKE3-verified) emits #minecraft:swords.
        Path tmpClot = Files.createTempFile("vp2-ench-", ".clot");
        try {
            Files.write(tmpClot, mcntOnlyClot);
            VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
            vp26.mountClotFile(0, tmpClot);
            checkStr(expected26, vp26.getResource(true, "ember", "enchantment/scorching.json"), "26.1.2 mountClotFile synthesizes swords tag");
            checkEq(setOf("ember"), vp26.getNamespaces(true), "26.1.2 server namespaces");
            check(vp26.getRaw("data/ember/enchantment/scorching.json") == null, "26.1.2 getRaw untouched");
        } finally {
            Files.deleteIfExists(tmpClot);
        }

        // 1.7.10 no-op: neither MCNT synthesis nor explicit non-mc enchantment exposure.
        VfsSection vfsWithExplicit = buildVfs(
            entry("data/ember/enchantment/explicit_only.json", validEnch)
        );
        byte[] clotWithExplicit = buildClotImageWithMcnt(vfsWithExplicit.vfs, vfsWithExplicit.count, vfsWithExplicit.arena, mcntBasic);
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17.mountClotImage(0, clotWithExplicit, true);
        check(vp17.getResource(true, "ember", "enchantment/scorching.json") == null, "1.7.10 does not synthesize MCNT enchantment");
        check(!vp17.resourceExists(true, "ember", "enchantment/scorching.json"), "1.7.10 resourceExists false for MCNT enchantment");
        check(vp17.getResource(true, "ember", "enchantment/explicit_only.json") == null, "1.7.10 leaves explicit non-mc enchantment deferred");
        checkEq(Collections.emptySet(), vp17.getNamespaces(true), "1.7.10 server namespaces untouched");
        checkStr(validEnch, vp17.getRaw("data/ember/enchantment/explicit_only.json"), "1.7.10 getRaw keeps explicit enchantment");
        check(vp17.getRaw("data/ember/enchantment/scorching.json") == null, "1.7.10 getRaw has no synthesized entry");

        // 3. Explicit non-deferred precedence vs deferred fallback + getRaw invariance.
        VfsSection vfsPrec = buildVfs(
            entry("data/ember/enchantment/scorching.json", validEnch),
            entry("data/ember/enchantment/deferred_fallback.json", nfCondEnch),
            entry("data/ember/enchantment/deferred_only.json", forgeCondEnch),
            entry("data/ember/enchantment/explicit_extra.json", validEnch),
            entry("data/minecraft/enchantment/sharpness.json", validEnch)
        );
        byte[] mcntPrec = buildMcntWithEnchantments(
            scorching,
            makeEnchantDef("ember:deferred_fallback", 6, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:synth_only", 2, McntDefs.TOOL_SWORD),
            makeEnchantDef("minecraft:sharpness", 99, McntDefs.TOOL_SWORD),
            makeEnchantDef("minecraft:custom_blocked", 99, McntDefs.TOOL_SWORD),
            makeEnchantDef("neoforge:blocked_ns", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("forge:blocked_ns", 5, McntDefs.TOOL_SWORD)
        );
        byte[] clotPrec = buildClotImageWithMcnt(vfsPrec.vfs, vfsPrec.count, vfsPrec.arena, mcntPrec);
        VirtualPackV2 vpPrec = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpPrec.mountClotImage(0, clotPrec, true);
        checkStr(validEnch, vpPrec.getResource(true, "ember", "enchantment/scorching.json"), "explicit valid enchantment beats synthesis");
        checkStr(validEnch, vpPrec.getResource(true, "ember", "enchantment/explicit_extra.json"), "explicit-only valid enchantment served");
        byte[] fbBytes = vpPrec.getResource(true, "ember", "enchantment/deferred_fallback.json");
        check(fbBytes != null, "deferred explicit enchantment falls back to MCNT synthesis");
        String fbStr = new String(fbBytes, StandardCharsets.UTF_8);
        check(fbStr.contains("\"enchantment.ember.deferred_fallback\""), "fallback payload is synthesized");
        check(!fbStr.contains("neoforge:conditions"), "fallback payload does not leak deferred neoforge:conditions");
        checkStr(nfCondEnch, vpPrec.getRaw("data/ember/enchantment/deferred_fallback.json"), "getRaw keeps raw deferred bytes byte-for-byte");
        check(vpPrec.getResource(true, "ember", "enchantment/deferred_only.json") == null, "deferred enchantment without MCNT stays hidden");
        checkStr(forgeCondEnch, vpPrec.getRaw("data/ember/enchantment/deferred_only.json"), "getRaw keeps deferred-only entry");
        check(vpPrec.getResource(true, "ember", "enchantment/synth_only.json") != null, "synth-only enchantment present");
        check(vpPrec.getRaw("data/ember/enchantment/synth_only.json") == null, "getRaw null for synth-only");
        // minecraft: overrides skipped cleanly (explicit minecraft:sharpness preserved; minecraft:custom_blocked absent).
        checkStr(validEnch, vpPrec.getResource(true, "minecraft", "enchantment/sharpness.json"), "explicit minecraft enchantment preserved");
        check(vpPrec.getResource(true, "minecraft", "enchantment/custom_blocked.json") == null, "MCNT minecraft: override skipped");
        check(!vpPrec.resourceExists(true, "minecraft", "enchantment/custom_blocked.json"), "MCNT minecraft: resourceExists false");
        check(vpPrec.getResource(true, "neoforge", "enchantment/blocked_ns.json") == null, "MCNT neoforge: skipped");
        check(vpPrec.getResource(true, "forge", "enchantment/blocked_ns.json") == null, "MCNT forge: skipped");
        checkEq(setOf("ember", "minecraft"), vpPrec.getNamespaces(true), "server namespaces exclude blocked loader namespaces");
        checkEq(
            Arrays.asList(
                "enchantment/deferred_fallback.json",
                "enchantment/explicit_extra.json",
                "enchantment/scorching.json",
                "enchantment/synth_only.json"
            ),
            vpPrec.listPaths(true, "ember", "enchantment"),
            "listPaths merges explicit, synthesized, and fallback entries in sorted order"
        );
        final Map<String, String> listedPrec = new LinkedHashMap<String, String>();
        vpPrec.listResources(true, "ember", "enchantment/", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String rel, byte[] bytes) {
                listedPrec.put(rel, new String(bytes, StandardCharsets.UTF_8));
            }
        });
        checkEq(validEnch, listedPrec.get("enchantment/scorching.json"), "listResources emits explicit bytes");
        checkEq(fbStr, listedPrec.get("enchantment/deferred_fallback.json"), "listResources emits synthesized fallback instead of deferred raw");
        checkEq(0, vpPrec.skippedInvalidEntryCount(), "skipping minecraft:/neoforge:/forge: does not count as invalid");

        // 4. Slot-0 precedence for synthesized enchantments and unmount fallback.
        VirtualPackV2 vpSlots = new VirtualPackV2(HostAbi.MC_1_21_1);
        byte[] slot1Clot = buildMcntOnlyClotImage(buildMcntWithEnchantments(makeEnchantDef("ember:blaze", 2, McntDefs.TOOL_SWORD)));
        byte[] slot0Clot = buildMcntOnlyClotImage(buildMcntWithEnchantments(makeEnchantDef("ember:blaze", 9, McntDefs.TOOL_SWORD)));
        vpSlots.mountClotImage(1, slot1Clot, true);
        vpSlots.mountClotImage(0, slot0Clot, true);
        check(new String(vpSlots.getResource(true, "ember", "enchantment/blaze.json"), StandardCharsets.UTF_8).contains("\"weight\": 9"), "slot 0 MCNT wins over slot 1");
        vpSlots.unmountSlot(0);
        check(new String(vpSlots.getResource(true, "ember", "enchantment/blaze.json"), StandardCharsets.UTF_8).contains("\"weight\": 2"), "unmounting slot 0 reveals slot 1 MCNT");

        // 5. Invalid ID rejection (traversal, slashes, bad chars, missing colon, empty, uppercase, dot namespaces).
        String[] badIds = {
            "",
            "plain",
            ":foo",
            "ember:",
            "a:b:c",
            "..:foo",
            ".:foo",
            "a/b:foo",
            "a\\b:foo",
            "Ember:foo",
            "ember:Foo",
            "ember:../evil",
            "ember:..",
            "ember:.",
            "ember:a/../b",
            "ember:/evil",
            "ember:evil/",
            "ember:a//b",
            "ember:a\\b",
            "ember:a b",
            "ember:a\"b",
            "ember:a\u0000b",
            "ember:caf\u00e9"
        };
        McntDefs.EnchantmentDef[] mixed = new McntDefs.EnchantmentDef[badIds.length + 1];
        for (int i = 0; i < badIds.length; i++) {
            mixed[i] = makeEnchantDef(badIds[i], 3, McntDefs.TOOL_SWORD);
        }
        mixed[badIds.length] = makeEnchantDef("ember:valid_survivor", 3, McntDefs.TOOL_SWORD);
        VirtualPackV2 vpBad = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpBad.mountClotImage(0, buildMcntOnlyClotImage(buildMcntWithEnchantments(mixed)), true);
        checkEq(setOf("ember"), vpBad.getNamespaces(true), "invalid IDs do not pollute server namespaces");
        checkEq(
            Collections.singletonList("enchantment/valid_survivor.json"),
            vpBad.listPaths(true, "ember", "enchantment"),
            "only valid enchantment survives alongside invalid IDs"
        );
        checkEq(badIds.length, vpBad.skippedInvalidEntryCount(), "all invalid enchantment IDs counted as skipped");
        check(vpBad.getResource(true, "..", "enchantment/foo.json") == null, "dot-dot namespace rejected");
        check(vpBad.getResource(true, "ember", "enchantment/../evil.json") == null, "traversal path rejected");

        // 6. Malformed MCNT enchantment table (bad stride) fails closed without crashing mount.
        byte[] badStrideMcnt = buildMcntWithEnchantments(scorching);
        Xxh64.putLe32(badStrideMcnt, McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_ENCHANTMENT * 16 + 8, 44);
        VirtualPackV2 vpMalformed = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpMalformed.mountClotImage(0, buildMcntOnlyClotImage(badStrideMcnt), true);
        checkEq(Collections.emptySet(), vpMalformed.getNamespaces(true), "malformed MCNT enchantment table ignored cleanly");
        check(vpMalformed.getResource(true, "ember", "enchantment/scorching.json") == null, "malformed MCNT produces no synthesized enchantment");

        // 7. Incomplete/invalid explicit enchantment JSON falls back to MCNT synthesis instead of suppressing it.
        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/scorching.json", expected21.getBytes(StandardCharsets.UTF_8)), "synthesized 1.21.1 enchantment passes schema check");
        check(VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/scorching.json", expected26.getBytes(StandardCharsets.UTF_8)), "synthesized 26.1.2 enchantment passes schema check");

        McntDefs.EnchantmentDef blaze = makeEnchantDef("ember:blaze", 5, McntDefs.TOOL_SWORD);
        McntDefs.EnchantmentDef spark = makeEnchantDef("ember:spark", 6, McntDefs.TOOL_SWORD);
        McntDefs.EnchantmentDef rider = makeEnchantDef("ember:rider", 3, McntDefs.TOOL_SWORD);
        String expectedBlaze21 = McntDefs.synthesizeEnchantmentJson(blaze, HostAbi.MC_1_21_1, "ember:blaze");
        String expectedSpark21 = McntDefs.synthesizeEnchantmentJson(spark, HostAbi.MC_1_21_1, "ember:spark");
        String expectedRider21 = McntDefs.synthesizeEnchantmentJson(rider, HostAbi.MC_1_21_1, "ember:rider");
        String expectedBlaze26 = McntDefs.synthesizeEnchantmentJson(blaze, HostAbi.MC_26_1_2, "ember:blaze");
        VfsSection vfsIncomplete = buildVfs(
            entry("data/ember/enchantment/blaze.json", "{}"),
            entry("data/ember/enchantment/spark.json", partialNoDescOrCosts),
            entry("data/ember/enchantment/rider.json", saddleEnch),
            entry("data/ember/enchantment/orphan_empty.json", "{}")
        );
        byte[] mcntIncomplete = buildMcntWithEnchantments(blaze, spark, rider);
        byte[] clotIncomplete = buildClotImageWithMcnt(vfsIncomplete.vfs, vfsIncomplete.count, vfsIncomplete.arena, mcntIncomplete);

        VirtualPackV2 vpInc21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpInc21.mountClotImage(0, clotIncomplete, true);
        checkStr(expectedBlaze21, vpInc21.getResource(true, "ember", "enchantment/blaze.json"), "1.21.1 empty explicit enchantment falls back to MCNT synthesis");
        checkStr(expectedSpark21, vpInc21.getResource(true, "ember", "enchantment/spark.json"), "1.21.1 partial explicit enchantment falls back to MCNT synthesis");
        checkStr(expectedRider21, vpInc21.getResource(true, "ember", "enchantment/rider.json"), "1.21.1 saddle slot enchantment deferred to MCNT synthesis");
        check(vpInc21.getResource(true, "ember", "enchantment/orphan_empty.json") == null, "1.21.1 empty explicit enchantment without MCNT hidden");
        check(!vpInc21.resourceExists(true, "ember", "enchantment/orphan_empty.json"), "1.21.1 empty explicit enchantment resourceExists false");
        checkStr("{}", vpInc21.getRaw("data/ember/enchantment/blaze.json"), "1.21.1 getRaw retains empty explicit enchantment");
        checkEq(
            Arrays.asList("enchantment/blaze.json", "enchantment/rider.json", "enchantment/spark.json"),
            vpInc21.listPaths(true, "ember", "enchantment"),
            "1.21.1 listPaths exposes synthesized fallbacks and omits orphan invalid entry"
        );

        VirtualPackV2 vpInc26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpInc26.mountClotImage(0, clotIncomplete, true);
        checkStr(expectedBlaze26, vpInc26.getResource(true, "ember", "enchantment/blaze.json"), "26.1.2 empty explicit enchantment falls back to MCNT synthesis");
        checkStr(saddleEnch, vpInc26.getResource(true, "ember", "enchantment/rider.json"), "26.1.2 saddle slot explicit enchantment accepted");

        // Slot-0 invalid explicit winner yields to MCNT synthesis even when slot-1 has a valid explicit entry.
        VfsSection vfsBadSlot0 = buildVfs(entry("data/ember/enchantment/blaze.json", "{}"));
        VfsSection vfsGoodSlot1 = buildVfs(entry("data/ember/enchantment/blaze.json", validEnch));
        VirtualPackV2 vpSlotFallback = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpSlotFallback.mountClotImage(1, buildClotImageWithMcnt(vfsGoodSlot1.vfs, vfsGoodSlot1.count, vfsGoodSlot1.arena, buildMcntWithEnchantments(blaze)), true);
        vpSlotFallback.mountSlot(0, vfsBadSlot0.vfs, vfsBadSlot0.arena);
        checkStr(expectedBlaze21, vpSlotFallback.getResource(true, "ember", "enchantment/blaze.json"), "deferred slot-0 explicit winner permits MCNT synthesis");

        // 8. Oversized or index-skipped filtered server entries must not leak through direct lookups; getRaw stays unchanged.
        String hugeStem = repeatChar('a', VirtualPackV2.MAX_PATH_BYTES);
        String hugeEnchRel = "enchantment/" + hugeStem + ".json";
        String hugeEnchKey = "data/ember/" + hugeEnchRel;
        String hugeMcEnchRel = "enchantment/" + hugeStem + ".json";
        String hugeMcEnchKey = "data/minecraft/" + hugeMcEnchRel;
        String hugeDamageRel = "damage_type/" + hugeStem + ".json";
        String hugeDamageKey = "data/minecraft/" + hugeDamageRel;
        String hugeRecipeRel = "recipe/" + hugeStem + ".json";
        String hugeRecipeKey = "data/ember/" + hugeRecipeRel;
        int boundaryOverhead = "data/ember/enchantment/".length() + ".json".length();
        String exactMaxStem = repeatChar('b', VirtualPackV2.MAX_PATH_BYTES - boundaryOverhead);
        String overMaxStem = repeatChar('c', VirtualPackV2.MAX_PATH_BYTES - boundaryOverhead + 1);
        String exactMaxRel = "enchantment/" + exactMaxStem + ".json";
        String overMaxRel = "enchantment/" + overMaxStem + ".json";
        String exactMaxKey = "data/ember/" + exactMaxRel;
        String overMaxKey = "data/ember/" + overMaxRel;
        checkEq(VirtualPackV2.MAX_PATH_BYTES, exactMaxKey.length(), "boundary exact key is MAX_PATH_BYTES");
        checkEq(VirtualPackV2.MAX_PATH_BYTES + 1, overMaxKey.length(), "boundary over key is MAX_PATH_BYTES + 1");
        check(VirtualPackV2.isSafeVanillaServerData(exactMaxKey, validEnch.getBytes(StandardCharsets.UTF_8)), "exact MAX_PATH_BYTES enchantment path allowed");
        check(!VirtualPackV2.isSafeVanillaServerData(overMaxKey, validEnch.getBytes(StandardCharsets.UTF_8)), "MAX_PATH_BYTES + 1 enchantment path rejected");
        check(!VirtualPackV2.isSafeVanillaServerData(hugeEnchKey, "[]".getBytes(StandardCharsets.UTF_8)), "oversized enchantment path rejected");

        VfsSection vfsOversized = buildVfs(
            entry(hugeEnchKey, "[]"),
            entry(hugeMcEnchKey, "[]"),
            entry(hugeDamageKey, "{}"),
            entry(hugeRecipeKey, "[]"),
            entry(exactMaxKey, validEnch),
            entry(overMaxKey, validEnch)
        );
        VirtualPackV2 vpOversized = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpOversized.mountSlot(0, vfsOversized.vfs, vfsOversized.arena);
        checkEq(Collections.singletonList(exactMaxRel), vpOversized.listPaths(true, "ember", "enchantment"), "listPaths includes only exact-MAX_PATH_BYTES enchantment");
        checkStr(validEnch, vpOversized.getResource(true, "ember", exactMaxRel), "getResource returns exact-MAX_PATH_BYTES enchantment");
        check(vpOversized.resourceExists(true, "ember", exactMaxRel), "resourceExists true for exact-MAX_PATH_BYTES enchantment");
        check(vpOversized.getResource(true, "ember", hugeEnchRel) == null, "getResource hides oversized enchantment");
        check(!vpOversized.resourceExists(true, "ember", hugeEnchRel), "resourceExists false for oversized enchantment");
        check(vpOversized.openResource(true, "ember", hugeEnchRel) == null, "openResource null for oversized enchantment");
        check(vpOversized.getResource(true, "ember", overMaxRel) == null, "getResource hides MAX_PATH_BYTES + 1 enchantment");
        check(!vpOversized.resourceExists(true, "ember", overMaxRel), "resourceExists false for MAX_PATH_BYTES + 1 enchantment");
        check(vpOversized.getResource(true, "minecraft", hugeMcEnchRel) == null, "getResource hides oversized minecraft enchantment");
        check(!vpOversized.resourceExists(true, "minecraft", hugeMcEnchRel), "resourceExists false for oversized minecraft enchantment");
        check(vpOversized.getResource(true, "minecraft", hugeDamageRel) == null, "getResource hides oversized filtered damage_type");
        check(!vpOversized.resourceExists(true, "minecraft", hugeDamageRel), "resourceExists false for oversized filtered damage_type");
        check(vpOversized.getResource(true, "ember", hugeRecipeRel) == null, "getResource hides oversized filtered recipe");
        check(!vpOversized.resourceExists(true, "ember", hugeRecipeRel), "resourceExists false for oversized filtered recipe");
        checkStr("[]", vpOversized.getRaw(hugeEnchKey), "getRaw unchanged for oversized enchantment");
        checkStr("{}", vpOversized.getRaw(hugeDamageKey), "getRaw unchanged for oversized damage_type");
        checkStr("[]", vpOversized.getRaw(hugeRecipeKey), "getRaw unchanged for oversized recipe");
        checkStr(validEnch, vpOversized.getRaw(overMaxKey), "getRaw unchanged for MAX_PATH_BYTES + 1 enchantment");

        // MCNT synthesis enforces the same MAX_PATH_BYTES key boundary.
        VirtualPackV2 vpSynthBoundary = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpSynthBoundary.mountClotImage(0, buildMcntOnlyClotImage(buildMcntWithEnchantments(
            makeEnchantDef("ember:" + exactMaxStem, 2, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:" + overMaxStem, 2, McntDefs.TOOL_SWORD)
        )), true);
        checkEq(Collections.singletonList(exactMaxRel), vpSynthBoundary.listPaths(true, "ember", "enchantment"), "synthesis keeps exact-MAX_PATH_BYTES id and skips over-limit id");
        checkEq(1, vpSynthBoundary.skippedInvalidEntryCount(), "over-limit synthesized id counted as skipped");

        // 9. Explicit enchantment identifiers share the same strict resource ID rules as synthesis.
        String[][] badExplicitIds = {
            {"Bad", "enchantment/Fire Bolt.json"},
            {"Bad", "enchantment/fire.json"},
            {"ember", "enchantment/Fire.json"},
            {"ember", "enchantment/fire bolt.json"},
            {"ember", "enchantment/caf\u00e9.json"},
            {"ember", "enchantment/..json"},
            {"ember", "enchantment/...json"},
            {"ember", "enchantment/sub/..json"},
            {"ember", "enchantment/sub/...json"},
            {"minecraft", "enchantment/Fire Bolt.json"},
            {"minecraft", "enchantment/..json"}
        };
        RawEntry[] badExplicitEntries = new RawEntry[badExplicitIds.length + 2];
        for (int i = 0; i < badExplicitIds.length; i++) {
            String full = "data/" + badExplicitIds[i][0] + "/" + badExplicitIds[i][1];
            check(!VirtualPackV2.isSafeVanillaServerData(full, validEnch.getBytes(StandardCharsets.UTF_8)), "invalid explicit enchantment id rejected: " + full);
            badExplicitEntries[i] = entry(full, validEnch);
        }
        badExplicitEntries[badExplicitIds.length] = entry("data/ember/enchantment/good.json", validEnch);
        badExplicitEntries[badExplicitIds.length + 1] = entry("data/ember/enchantment/sub/a.b-1_2.json", validEnch);
        VfsSection vfsBadIds = buildVfs(badExplicitEntries);
        VirtualPackV2 vpBadExplicit = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpBadExplicit.mountSlot(0, vfsBadIds.vfs, vfsBadIds.arena);
        checkEq(setOf("ember"), vpBadExplicit.getNamespaces(true), "invalid explicit enchantment namespaces not advertised");
        checkEq(Collections.emptyList(), vpBadExplicit.listPaths(true, "Bad", "enchantment"), "invalid namespace enchantment listing empty");
        checkEq(Collections.emptyList(), vpBadExplicit.listPaths(true, "minecraft", "enchantment"), "invalid minecraft enchantment listing empty");
        checkEq(
            Arrays.asList("enchantment/good.json", "enchantment/sub/a.b-1_2.json"),
            vpBadExplicit.listPaths(true, "ember", "enchantment"),
            "only valid explicit enchantment ids survive"
        );
        for (int i = 0; i < badExplicitIds.length; i++) {
            String ns = badExplicitIds[i][0];
            String rel = badExplicitIds[i][1];
            check(vpBadExplicit.getResource(true, ns, rel) == null, "getResource rejects invalid explicit enchantment id: " + ns + ":" + rel);
            check(!vpBadExplicit.resourceExists(true, ns, rel), "resourceExists false for invalid explicit enchantment id: " + ns + ":" + rel);
            check(vpBadExplicit.openResource(true, ns, rel) == null, "openResource null for invalid explicit enchantment id: " + ns + ":" + rel);
        }
        checkStr(validEnch, vpBadExplicit.getRaw("data/Bad/enchantment/Fire Bolt.json"), "getRaw unchanged for invalid explicit enchantment id");
        checkStr(validEnch, vpBadExplicit.getRaw("data/minecraft/enchantment/Fire Bolt.json"), "getRaw unchanged for invalid minecraft enchantment id");

        // 10. Synthesize #marrow:enchantable/mask_XX item tags for mixed-mask synthesized MCNT enchantments.
        McntDefs.EnchantmentDef combo = makeEnchantDef(
            "ember:combo", 3, McntDefs.TOOL_SWORD | McntDefs.TOOL_PICKAXE
        );
        McntDefs.EnchantmentDef cleave = makeEnchantDef(
            "ember:cleave", 3, McntDefs.TOOL_SWORD | McntDefs.TOOL_AXE
        );
        McntDefs.EnchantmentDef shadowed = makeEnchantDef(
            "ember:combo", 9, McntDefs.TOOL_SWORD | McntDefs.TOOL_SHOVEL
        );
        String comboTagRel = "tags/item/enchantable/mask_21.json";
        String cleaveTagRel = "tags/item/enchantable/mask_22.json";
        String expectedComboTag21 = McntDefs.synthesizeSupportedItemsTagJson(combo.targetMask, HostAbi.MC_1_21_1).get();
        String expectedCleaveTag26 = McntDefs.synthesizeSupportedItemsTagJson(cleave.targetMask, HostAbi.MC_26_1_2).get();
        byte[] mcntMixed0 = buildMcntOnlyClotImage(buildMcntWithEnchantments(combo, cleave));
        byte[] mcntMixed1 = buildMcntOnlyClotImage(buildMcntWithEnchantments(shadowed));

        VirtualPackV2 vpTag21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpTag21.mountClotImage(0, mcntMixed0, true);
        vpTag21.mountClotImage(1, mcntMixed1, true);
        checkEq(setOf("ember", "marrow"), vpTag21.getNamespaces(true), "1.21.1 server namespaces include marrow for mixed-mask tag");
        checkEq(Collections.singletonList(comboTagRel), vpTag21.listPaths(true, "marrow", "tags/item"), "1.21.1 synthesizes only mask_21 (cleave uses sharp_weapon, slot-1 shadowed skipped)");
        check(vpTag21.resourceExists(true, "marrow", comboTagRel), "1.21.1 resourceExists true for mask_21 tag");
        check(!vpTag21.resourceExists(true, "marrow", cleaveTagRel), "1.21.1 resourceExists false for mask_22 tag");
        check(!vpTag21.resourceExists(false, "marrow", comboTagRel), "1.21.1 client resourceExists false for mask_21 tag");
        check(vpTag21.getRaw("data/marrow/" + comboTagRel) == null, "1.21.1 getRaw null for synthesized mask_21 tag");
        byte[] gotTag21 = vpTag21.getResource(true, "marrow", comboTagRel);
        checkStr(expectedComboTag21, gotTag21, "1.21.1 synthesized mask_21 tag matches ProxyEntityFactory");
        gotTag21[0] = 'Z';
        checkStr(expectedComboTag21, vpTag21.getResource(true, "marrow", comboTagRel), "1.21.1 synthesized mask_21 tag returns defensive copy");
        final Map<String, String> listedTags21 = new LinkedHashMap<String, String>();
        vpTag21.listResources(true, "marrow", "tags/item", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String rel, byte[] bytes) {
                listedTags21.put(rel, new String(bytes, StandardCharsets.UTF_8));
            }
        });
        checkEq(expectedComboTag21, listedTags21.get(comboTagRel), "1.21.1 listResources emits synthesized mask_21 tag");

        // 26.1.2 synthesizes both mask_21 and mask_22 (sword|axe cannot use sharp_weapon on 26.1.2).
        VirtualPackV2 vpTag26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpTag26.mountClotImage(0, mcntMixed0, true);
        checkEq(
            Arrays.asList(comboTagRel, cleaveTagRel),
            vpTag26.listPaths(true, "marrow", "tags/item"),
            "26.1.2 synthesizes both mask_21 and mask_22 tags"
        );
        checkStr(expectedCleaveTag26, vpTag26.getResource(true, "marrow", cleaveTagRel), "26.1.2 mask_22 tag matches ProxyEntityFactory");

        // Explicit tag at the same path takes precedence over synthesized mask tag.
        String customMaskTag = "{\"replace\":false,\"values\":[\"minecraft:diamond_sword\"]}";
        VfsSection vfsExplicitTag = buildVfs(entry("data/marrow/" + comboTagRel, customMaskTag));
        VirtualPackV2 vpTagOverride = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpTagOverride.mountClotImage(0, buildClotImageWithMcnt(vfsExplicitTag.vfs, vfsExplicitTag.count, vfsExplicitTag.arena, buildMcntWithEnchantments(combo)), true);
        checkStr(customMaskTag, vpTagOverride.getResource(true, "marrow", comboTagRel), "explicit mask_21 tag beats synthesis");
        checkStr(customMaskTag, vpTagOverride.getRaw("data/marrow/" + comboTagRel), "getRaw retains explicit mask_21 tag");

        // 1.7.10 never synthesizes mask tags; explicit valid enchantment without synthesis does not emit unused mask tag.
        VirtualPackV2 vpTag17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vpTag17.mountClotImage(0, mcntMixed0, true);
        check(vpTag17.getResource(true, "marrow", comboTagRel) == null, "1.7.10 does not synthesize mask_21 tag");
        checkEq(Collections.emptySet(), vpTag17.getNamespaces(true), "1.7.10 server namespaces stay empty");

        VfsSection vfsExplicitCombo = buildVfs(entry("data/ember/enchantment/combo.json", validEnch));
        VirtualPackV2 vpNoUnusedTag = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpNoUnusedTag.mountClotImage(0, buildClotImageWithMcnt(vfsExplicitCombo.vfs, vfsExplicitCombo.count, vfsExplicitCombo.arena, buildMcntWithEnchantments(combo)), true);
        checkEq(setOf("ember"), vpNoUnusedTag.getNamespaces(true), "explicit valid enchantment does not synthesize unused marrow mask tag");
        check(!vpNoUnusedTag.resourceExists(true, "marrow", comboTagRel), "unused mask_21 tag absent when explicit enchantment won");

        // 11. Enchantment effect component codec validation and version gating (invalid overrides defer to synthesis).
        String badDamageScalar = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:damage\":42}");
        String postPiercing = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:post_piercing_attack\":[{\"effect\":{\"type\":\"minecraft:ignite\",\"duration\":2}}]}");
        String damageItem = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:post_attack\":[{\"enchanted\":\"attacker\",\"affected\":\"victim\",\"effect\":{\"type\":\"minecraft:damage_item\",\"amount\":1}}]}");
        String changeItemDamage = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:post_attack\":[{\"enchanted\":\"attacker\",\"affected\":\"victim\",\"effect\":{\"type\":\"minecraft:change_item_damage\",\"amount\":1}}]}");
        String applyImpulse = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:apply_impulse\",\"direction\":[0,0,1],\"coordinate_scale\":[1,0,1],\"magnitude\":0.5}}]}");
        String applyExhaustion = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:apply_exhaustion\",\"amount\":1}}]}");
        String exponentialFx = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:exponential\",\"base\":2,\"exponent\":1}}]}");
        String exponentLbv = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":{\"type\":\"minecraft:exponent\",\"base\":2,\"power\":1}}}]}");
        String playSoundList = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":[\"minecraft:entity.experience_orb.pickup\"],\"volume\":1,\"pitch\":1}}]}");
        String envAttrCond = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:environment_attribute_check\"}}]}");
        String ruleStateProv = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:rule_based_state_provider\",\"fallback\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:stone\"}},\"rules\":[]}}}]}");
        String explodeBadBlockParticles = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:explode\",\"radius\":2,\"block_interaction\":\"none\","
                + "\"small_particle\":{\"type\":\"minecraft:cloud\"},\"large_particle\":{\"type\":\"minecraft:cloud\"},"
                + "\"sound\":\"minecraft:entity.generic.explode\",\"block_particles\":[{\"weight\":-1,\"particle\":{\"type\":\"minecraft:cloud\"}}]}}]}");
        String explodeGoodBlockParticles = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:explode\",\"radius\":2,\"block_interaction\":\"none\","
                + "\"small_particle\":{\"type\":\"minecraft:cloud\"},\"large_particle\":{\"type\":\"minecraft:cloud\"},"
                + "\"sound\":\"minecraft:entity.generic.explode\",\"block_particles\":[{\"weight\":1,\"particle\":{\"type\":\"minecraft:cloud\"},\"scaling\":1.0,\"speed\":0.5}]}}]}");

        String[][] validEffects = {
            {"unprefixed component and type", "{\"damage\":[{\"effect\":{\"type\":\"add\",\"value\":1.5}}]}"},
            {"single crossbow_charge_time", "{\"minecraft:crossbow_charge_time\":{\"type\":\"minecraft:add\",\"value\":{\"type\":\"minecraft:linear\",\"base\":-0.25,\"per_level_above_first\":-0.25}}}"},
            {"single trident_spin_attack_strength", "{\"minecraft:trident_spin_attack_strength\":{\"type\":\"minecraft:set\",\"value\":2}}"},
            {"charging sounds empty and inline", "{\"minecraft:crossbow_charging_sounds\":[{},{\"start\":{\"sound_id\":\"minecraft:item.crossbow.loading_start\",\"range\":16.0}}]}"},
            {"trident_sound list", "{\"minecraft:trident_sound\":[\"minecraft:item.trident.riptide_1\",{\"sound_id\":\"ember:custom_spin\"}]}"},
            {"unit effects", "{\"minecraft:prevent_equipment_drop\":{},\"minecraft:prevent_armor_change\":{}}"},
            {"damage_immunity unit", "{\"minecraft:damage_immunity\":[{\"effect\":{}}]}"},
            {"location_changed attribute", "{\"minecraft:location_changed\":[{\"effect\":{\"type\":\"minecraft:attribute\",\"id\":\"ember:speed\",\"attribute\":\"minecraft:movement_speed\",\"amount\":0.1,\"operation\":\"add_value\"}}]}"},
            {"attributes list", "{\"minecraft:attributes\":[{\"id\":\"ember:armor\",\"attribute\":\"minecraft:armor\",\"amount\":{\"type\":\"minecraft:clamped\",\"value\":{\"type\":\"minecraft:levels_squared\",\"added\":1},\"min\":0,\"max\":10},\"operation\":\"add_multiplied_base\"}]}"},
            {"equipment_drops attacker", "{\"minecraft:equipment_drops\":[{\"enchanted\":\"attacker\",\"effect\":{\"type\":\"minecraft:multiply\",\"factor\":{\"type\":\"minecraft:fraction\",\"numerator\":1,\"denominator\":2}}}]}"},
            {"inline array requirements", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:remove_binomial\",\"chance\":{\"type\":\"minecraft:lookup\",\"values\":[0.2,0.4],\"fallback\":0.5}},\"requirements\":[{\"condition\":\"minecraft:inverted\",\"term\":{\"condition\":\"minecraft:enchantment_active_check\",\"active\":true}}]}]}"},
            {"play_sound uniform provider", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":\"minecraft:particle.soul_escape\",\"volume\":{\"type\":\"minecraft:constant\",\"value\":1},\"pitch\":{\"type\":\"minecraft:uniform\",\"min_inclusive\":0.6,\"max_exclusive\":1.0}}}]}"},
            {"play_sound clamped_normal and trapezoid", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":\"minecraft:particle.soul_escape\",\"volume\":{\"type\":\"minecraft:clamped_normal\",\"mean\":1,\"deviation\":0.2,\"min\":0.5,\"max\":1.5},\"pitch\":{\"type\":\"minecraft:trapezoid\",\"min\":0.5,\"max\":1.5,\"plateau\":0.5}}}]}"},
            {"spawn_particles valid", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:spawn_particles\",\"particle\":{\"type\":\"minecraft:soul\"},\"horizontal_position\":{\"type\":\"in_bounding_box\",\"scale\":0.5},\"vertical_position\":{\"type\":\"entity_position\",\"offset\":0.1,\"scale\":1},\"horizontal_velocity\":{\"movement_scale\":-0.2},\"vertical_velocity\":{\"base\":0.1},\"speed\":1}}]}"},
            {"set_block_properties and run_function", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:all_of\",\"effects\":[{\"type\":\"minecraft:set_block_properties\",\"properties\":{\"lit\":\"true\"},\"offset\":[0,1,0]},{\"type\":\"minecraft:run_function\",\"function\":\"minecraft:ignite_hook\"}]}}]}"}
        };
        for (int i = 0; i < validEffects.length; i++) {
            String json = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":" + validEffects[i][1]);
            check(
                VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/good_fx_" + i + ".json", json.getBytes(StandardCharsets.UTF_8)),
                "valid enchantment effects accepted: " + validEffects[i][0]
            );
        }

        StringBuilder tooManySounds = new StringBuilder("[");
        for (int i = 0; i < 256; i++) {
            if (i > 0) {
                tooManySounds.append(',');
            }
            tooManySounds.append("\"minecraft:entity.experience_orb.pickup\"");
        }
        tooManySounds.append(']');

        String[][] invalidEffects = {
            {"scalar damage", "{\"minecraft:damage\":42}"},
            {"object damage", "{\"minecraft:damage\":{}}"},
            {"unknown vanilla component", "{\"minecraft:bogus_component\":[]}"},
            {"unknown unprefixed component", "{\"bogus_component\":[]}"},
            {"list for crossbow_charge_time", "{\"minecraft:crossbow_charge_time\":[]}"},
            {"list for trident_spin_attack_strength", "{\"minecraft:trident_spin_attack_strength\":[]}"},
            {"bool for prevent_equipment_drop", "{\"minecraft:prevent_equipment_drop\":true}"},
            {"array for prevent_armor_change", "{\"minecraft:prevent_armor_change\":[]}"},
            {"scalar damage_immunity effect", "{\"minecraft:damage_immunity\":[{\"effect\":42}]}"},
            {"missing effect field", "{\"minecraft:damage\":[{}]}"},
            {"add missing value", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\"}}]}"},
            {"multiply missing factor", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:multiply\",\"value\":2}}]}"},
            {"set string value", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:set\",\"value\":\"bad\"}}]}"},
            {"remove_binomial missing chance", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:remove_binomial\"}}]}"},
            {"entity effect in value slot", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:ignite\",\"duration\":4}}]}"},
            {"value effect in entity slot", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1}}]}"},
            {"attribute in post_attack", "{\"minecraft:post_attack\":[{\"enchanted\":\"attacker\",\"affected\":\"victim\",\"effect\":{\"type\":\"minecraft:attribute\",\"id\":\"ember:a\",\"attribute\":\"minecraft:armor\",\"amount\":1,\"operation\":\"add_value\"}}]}"},
            {"post_attack missing targets", "{\"minecraft:post_attack\":[{\"effect\":{\"type\":\"minecraft:ignite\",\"duration\":4}}]}"},
            {"post_attack bad affected", "{\"minecraft:post_attack\":[{\"enchanted\":\"attacker\",\"affected\":\"bogus\",\"effect\":{\"type\":\"minecraft:ignite\",\"duration\":4}}]}"},
            {"equipment_drops damaging_entity", "{\"minecraft:equipment_drops\":[{\"enchanted\":\"damaging_entity\",\"effect\":{\"type\":\"minecraft:add\",\"value\":0.1}}]}"},
            {"lbv constant object", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":{\"type\":\"minecraft:constant\",\"value\":1}}}]}"},
            {"lbv clamped min equals max", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":{\"type\":\"minecraft:clamped\",\"value\":1,\"min\":2,\"max\":2}}}]}"},
            {"lbv linear missing per_level", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":{\"type\":\"minecraft:linear\",\"base\":1}}}]}"},
            {"lbv lookup bad element", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":{\"type\":\"minecraft:lookup\",\"values\":[\"x\"],\"fallback\":1}}}]}"},
            {"attributes non-array", "{\"minecraft:attributes\":{}}"},
            {"attributes bad operation", "{\"minecraft:attributes\":[{\"id\":\"ember:a\",\"attribute\":\"minecraft:armor\",\"amount\":1,\"operation\":\"addition\"}]}"},
            {"charging sounds non-array", "{\"minecraft:crossbow_charging_sounds\":{}}"},
            {"charging sounds numeric start", "{\"minecraft:crossbow_charging_sounds\":[{\"start\":123}]}"},
            {"trident_sound string", "{\"minecraft:trident_sound\":\"minecraft:item.trident.riptide_1\"}"},
            {"trident_sound missing sound_id", "{\"minecraft:trident_sound\":[{\"range\":16}]}"},
            {"play_sound volume zero", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":\"minecraft:particle.soul_escape\",\"volume\":0,\"pitch\":1}}]}"},
            {"play_sound pitch over max", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":\"minecraft:particle.soul_escape\",\"volume\":1,\"pitch\":2.5}}]}"},
            {"play_sound uniform inverted", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":\"minecraft:particle.soul_escape\",\"volume\":1,\"pitch\":{\"type\":\"minecraft:uniform\",\"min_inclusive\":1,\"max_exclusive\":1}}}]}"},
            {"play_sound trapezoid plateau too wide", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":\"minecraft:particle.soul_escape\",\"volume\":1,\"pitch\":{\"type\":\"minecraft:trapezoid\",\"min\":0.5,\"max\":1.0,\"plateau\":0.6}}}]}"},
            {"play_sound over 255 entries", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:play_sound\",\"sound\":" + tooManySounds + ",\"volume\":1,\"pitch\":1}}]}"},
            {"explode bad block_interaction", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:explode\",\"radius\":1,\"block_interaction\":\"bogus\",\"small_particle\":{\"type\":\"minecraft:cloud\"},\"large_particle\":{\"type\":\"minecraft:cloud\"},\"sound\":\"minecraft:entity.generic.explode\"}}]}"},
            {"explode bad offset len", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:explode\",\"offset\":[0,1],\"radius\":1,\"block_interaction\":\"none\",\"small_particle\":{\"type\":\"minecraft:cloud\"},\"large_particle\":{\"type\":\"minecraft:cloud\"},\"sound\":\"minecraft:entity.generic.explode\"}}]}"},
            {"spawn_particles entity scale not 1", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:spawn_particles\",\"particle\":{\"type\":\"minecraft:soul\"},\"horizontal_position\":{\"type\":\"entity_position\",\"scale\":2},\"vertical_position\":{\"type\":\"entity_position\"},\"horizontal_velocity\":{},\"vertical_velocity\":{}}}]}"},
            {"spawn_particles zero scale", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:spawn_particles\",\"particle\":{\"type\":\"minecraft:soul\"},\"horizontal_position\":{\"type\":\"in_bounding_box\",\"scale\":0},\"vertical_position\":{\"type\":\"entity_position\"},\"horizontal_velocity\":{},\"vertical_velocity\":{}}}]}"},
            {"replace_disk float offset", "{\"minecraft:location_changed\":[{\"effect\":{\"type\":\"minecraft:replace_disk\",\"radius\":1,\"height\":1,\"offset\":[0,0.5,0],\"block_state\":{\"type\":\"minecraft:simple_state_provider\"}}}]}"},
            {"replace_block unknown provider", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:bogus\"}}}]}"},
            {"replace_block unknown predicate", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"predicate\":{\"type\":\"minecraft:bogus\"},\"block_state\":{\"type\":\"minecraft:simple_state_provider\"}}}]}"},
            {"set_block_properties non-string", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:set_block_properties\",\"properties\":{\"lit\":true}}}]}"},
            {"requirements scalar", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":42}]}"},
            {"requirements unknown condition", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:bogus\"}}]}"},
            {"requirements inverted missing term", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:inverted\"}}]}"},
            {"requirements active check non-bool", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:enchantment_active_check\",\"active\":\"yes\"}}]}"},
            {"requirements reference bad name", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:reference\",\"name\":\"Bad:Id\"}}]}"}
        };
        for (int i = 0; i < invalidEffects.length; i++) {
            String json = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":" + invalidEffects[i][1]);
            check(
                !VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/bad_fx_" + i + ".json", json.getBytes(StandardCharsets.UTF_8)),
                "invalid enchantment effects rejected: " + invalidEffects[i][0]
            );
        }

        // Version-agnostic isSafeVanillaServerData accepts both 1.21.1-only and 26.1.2-only valid effect codecs.
        String[] versionedValid = {
            postPiercing, damageItem, changeItemDamage, applyImpulse, applyExhaustion,
            exponentialFx, exponentLbv, playSoundList, envAttrCond, ruleStateProv, explodeGoodBlockParticles
        };
        for (int i = 0; i < versionedValid.length; i++) {
            check(
                VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/ver_fx_" + i + ".json", versionedValid[i].getBytes(StandardCharsets.UTF_8)),
                "version-agnostic check accepts valid versioned effect #" + i
            );
        }
        check(
            !VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/bad_bp.json", explodeBadBlockParticles.getBytes(StandardCharsets.UTF_8)),
            "version-agnostic check rejects negative explode block_particles weight"
        );

        // Mounted fallback: invalid explicit effects defer and fall back to MCNT synthesis across 1.21.1 and 26.1.2.
        McntDefs.EnchantmentDef[] fxDefs = {
            makeEnchantDef("ember:fx_scalar", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_pierce", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_dmg_item", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_chg_dmg", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_impulse", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_exhaust", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_exp", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_exp_lbv", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_snd_list", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_env_cond", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_rule_prov", 5, McntDefs.TOOL_SWORD),
            makeEnchantDef("ember:fx_bad_bp", 5, McntDefs.TOOL_SWORD)
        };
        String[] fxOverrides = {
            badDamageScalar, postPiercing, damageItem, changeItemDamage, applyImpulse,
            applyExhaustion, exponentialFx, exponentLbv, playSoundList, envAttrCond,
            ruleStateProv, explodeBadBlockParticles
        };
        boolean[] expectKeep21 = { false, false, true, false, false, false, false, false, false, false, false, true };
        boolean[] expectKeep26 = { false, true, false, true, true, true, true, true, true, true, true, false };
        RawEntry[] fxEntries = new RawEntry[fxDefs.length + 1];
        for (int i = 0; i < fxDefs.length; i++) {
            fxEntries[i] = entry("data/ember/enchantment/" + fxDefs[i].id.substring("ember:".length()) + ".json", fxOverrides[i]);
        }
        fxEntries[fxDefs.length] = entry("data/ember/enchantment/fx_orphan_bad.json", badDamageScalar);
        VfsSection vfsFx = buildVfs(fxEntries);
        byte[] clotFx = buildClotImageWithMcnt(vfsFx.vfs, vfsFx.count, vfsFx.arena, buildMcntWithEnchantments(fxDefs));
        VirtualPackV2 vpFx21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpFx21.mountClotImage(0, clotFx, true);
        VirtualPackV2 vpFx26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpFx26.mountClotImage(0, clotFx, true);
        for (int i = 0; i < fxDefs.length; i++) {
            String stem = fxDefs[i].id.substring("ember:".length());
            String rel = "enchantment/" + stem + ".json";
            String exp21 = expectKeep21[i] ? fxOverrides[i] : McntDefs.synthesizeEnchantmentJson(fxDefs[i], HostAbi.MC_1_21_1, fxDefs[i].id);
            String exp26 = expectKeep26[i] ? fxOverrides[i] : McntDefs.synthesizeEnchantmentJson(fxDefs[i], HostAbi.MC_26_1_2, fxDefs[i].id);
            checkStr(exp21, vpFx21.getResource(true, "ember", rel), "1.21.1 effect override check for " + stem);
            checkStr(exp26, vpFx26.getResource(true, "ember", rel), "26.1.2 effect override check for " + stem);
        }
        checkStr(badDamageScalar, vpFx21.getRaw("data/ember/enchantment/fx_scalar.json"), "1.21.1 getRaw retains invalid effect override");
        checkStr(badDamageScalar, vpFx26.getRaw("data/ember/enchantment/fx_scalar.json"), "26.1.2 getRaw retains invalid effect override");
        check(vpFx26.getResource(true, "ember", "enchantment/fx_orphan_bad.json") == null, "26.1.2 orphan invalid effect override hidden");
        check(!vpFx26.resourceExists(true, "ember", "enchantment/fx_orphan_bad.json"), "26.1.2 orphan invalid effect resourceExists false");

        // 12. Real vanilla 1.21.1 (42/42) and 26.1.2 (43/43) enchantment JSON corpus verification when JARs exist.
        verifyVanillaEnchantmentCorpus("1.21.1", HostAbi.MC_1_21_1, 42, HostAbi.MC_26_1_2, "thorns.json");
        verifyVanillaEnchantmentCorpus("26.1.2", HostAbi.MC_26_1_2, 43, HostAbi.MC_1_21_1, "lunge.json");

        // 13. On 26.1.2, recipes and advancements referencing synthesized #marrow:enchantable/mask_XX tags stay visible.
        String maskRecipe = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"#marrow:enchantable/mask_21\"],\"result\":{\"id\":\"minecraft:iron_ingot\",\"count\":1}}";
        String missingMaskRecipe = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"#marrow:enchantable/mask_99\"],\"result\":{\"id\":\"minecraft:iron_ingot\",\"count\":1}}";
        String maskAdv = "{\"criteria\":{\"got\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"#marrow:enchantable/mask_21\"}]}}}}";
        VfsSection vfsMaskUsers = buildVfs(
            entry("data/ember/recipe/test.json", maskRecipe),
            entry("data/ember/recipe/missing_mask.json", missingMaskRecipe),
            entry("data/ember/advancement/got_combo.json", maskAdv)
        );
        byte[] mcntCombo = buildMcntWithEnchantments(combo);
        VirtualPackV2 vpMaskRecipe26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpMaskRecipe26.mountClotImage(0, buildClotImageWithMcnt(vfsMaskUsers.vfs, vfsMaskUsers.count, vfsMaskUsers.arena, mcntCombo), true);
        check(vpMaskRecipe26.resourceExists(true, "marrow", comboTagRel), "26.1.2 synthesized mask_21 tag visible");
        checkStr(maskRecipe, vpMaskRecipe26.getResource(true, "ember", "recipe/test.json"), "26.1.2 recipe using synthesized #marrow:enchantable/mask_21 stays visible");
        check(vpMaskRecipe26.resourceExists(true, "ember", "recipe/test.json"), "26.1.2 recipe resourceExists true");
        checkStr(maskAdv, vpMaskRecipe26.getResource(true, "ember", "advancement/got_combo.json"), "26.1.2 advancement using synthesized #marrow:enchantable/mask_21 stays visible");
        check(vpMaskRecipe26.getResource(true, "ember", "recipe/missing_mask.json") == null, "26.1.2 recipe using unsynthesized mask_99 still deferred");
        checkEq(Collections.singletonList("recipe/test.json"), vpMaskRecipe26.listPaths(true, "ember", "recipe"), "26.1.2 recipe listPaths keeps mask_21 recipe only");

        // Invalid explicit override defers to MCNT synthesis, emits mask_21, and keeps the dependent recipe visible.
        VfsSection vfsBadOverrideRecipe = buildVfs(
            entry("data/ember/enchantment/combo.json", badDamageScalar),
            entry("data/ember/recipe/test.json", maskRecipe)
        );
        VirtualPackV2 vpMaskFallback26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpMaskFallback26.mountClotImage(0, buildClotImageWithMcnt(vfsBadOverrideRecipe.vfs, vfsBadOverrideRecipe.count, vfsBadOverrideRecipe.arena, mcntCombo), true);
        checkStr(
            McntDefs.synthesizeEnchantmentJson(combo, HostAbi.MC_26_1_2, "ember:combo"),
            vpMaskFallback26.getResource(true, "ember", "enchantment/combo.json"),
            "26.1.2 invalid override falls back to synthesized combo enchantment"
        );
        check(vpMaskFallback26.resourceExists(true, "marrow", comboTagRel), "26.1.2 fallback synthesis emits mask_21 tag");
        checkStr(maskRecipe, vpMaskFallback26.getResource(true, "ember", "recipe/test.json"), "26.1.2 fallback synthesis keeps mask_21 recipe visible");

        // Valid explicit override suppresses synthesis, omits mask_21, and defers the dependent recipe.
        VfsSection vfsValidOverrideRecipe = buildVfs(
            entry("data/ember/enchantment/combo.json", validEnch),
            entry("data/ember/recipe/test.json", maskRecipe)
        );
        VirtualPackV2 vpMaskSuppressed26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpMaskSuppressed26.mountClotImage(0, buildClotImageWithMcnt(vfsValidOverrideRecipe.vfs, vfsValidOverrideRecipe.count, vfsValidOverrideRecipe.arena, mcntCombo), true);
        check(!vpMaskSuppressed26.resourceExists(true, "marrow", comboTagRel), "26.1.2 valid explicit override suppresses unused mask_21 tag");
        check(vpMaskSuppressed26.getResource(true, "ember", "recipe/test.json") == null, "26.1.2 recipe using unsynthesized mask_21 deferred when explicit override won");

        // 14. random_chance requires a valid chance number provider; BlockStateProvider requires valid payload;
        //     run_function permits namespaced function IDs independent of JSON key order.
        String bareRandomChance = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\"}}]}");
        String bareSimpleState = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:simple_state_provider\"}}}]}");
        String runFnCustom = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:run_function\",\"function\":\"ember:pulse\"}}]}");
        String runFnReversed = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:tick\":[{\"effect\":{\"function\":\"ember:pulse\",\"type\":\"minecraft:run_function\"}}]}");
        String runFnUnprefixed = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:all_of\",\"effects\":[{\"function\":\"ember:pulse\",\"type\":\"run_function\"}]}}]}");
        String synthCombo26 = McntDefs.synthesizeEnchantmentJson(combo, HostAbi.MC_26_1_2, "ember:combo");
        String synthCombo21 = McntDefs.synthesizeEnchantmentJson(combo, HostAbi.MC_1_21_1, "ember:combo");

        VfsSection vfsBareRc = buildVfs(entry("data/ember/enchantment/combo.json", bareRandomChance));
        VirtualPackV2 vpBareRc26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpBareRc26.mountClotImage(0, buildClotImageWithMcnt(vfsBareRc.vfs, vfsBareRc.count, vfsBareRc.arena, mcntCombo), true);
        checkStr(synthCombo26, vpBareRc26.getResource(true, "ember", "enchantment/combo.json"), "26.1.2 bare random_chance defers to MCNT synthesis");
        VirtualPackV2 vpBareRc21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpBareRc21.mountClotImage(0, buildClotImageWithMcnt(vfsBareRc.vfs, vfsBareRc.count, vfsBareRc.arena, mcntCombo), true);
        checkStr(synthCombo21, vpBareRc21.getResource(true, "ember", "enchantment/combo.json"), "1.21.1 bare random_chance defers to MCNT synthesis");

        VfsSection vfsBareSp = buildVfs(entry("data/ember/enchantment/combo.json", bareSimpleState));
        VirtualPackV2 vpBareSp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpBareSp26.mountClotImage(0, buildClotImageWithMcnt(vfsBareSp.vfs, vfsBareSp.count, vfsBareSp.arena, mcntCombo), true);
        checkStr(synthCombo26, vpBareSp26.getResource(true, "ember", "enchantment/combo.json"), "26.1.2 bare simple_state_provider defers to MCNT synthesis");

        String[] validRunFns = { runFnCustom, runFnReversed, runFnUnprefixed };
        for (int i = 0; i < validRunFns.length; i++) {
            VfsSection vfsRf = buildVfs(
                entry("data/ember/enchantment/combo.json", validRunFns[i]),
                entry("data/ember/function/pulse.mcfunction", "say pulse")
            );
            VirtualPackV2 vpRf26 = new VirtualPackV2(HostAbi.MC_26_1_2);
            vpRf26.mountClotImage(0, buildClotImageWithMcnt(vfsRf.vfs, vfsRf.count, vfsRf.arena, mcntCombo), true);
            checkStr(validRunFns[i], vpRf26.getResource(true, "ember", "enchantment/combo.json"), "26.1.2 run_function override retained variant " + i);
            checkStr("say pulse", vpRf26.getResource(true, "ember", "function/pulse.mcfunction"), "mcfunction retained variant " + i);
            VirtualPackV2 vpRf21 = new VirtualPackV2(HostAbi.MC_1_21_1);
            vpRf21.mountSlot(0, vfsRf.vfs, vfsRf.arena);
            checkStr(validRunFns[i], vpRf21.getResource(true, "ember", "enchantment/combo.json"), "1.21.1 run_function without MCNT retained variant " + i);
        }

        String[][] extraValidFx = {
            {"random_chance float", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":0.35}}]}"},
            {"random_chance constant", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:constant\",\"value\":0.5}}}]}"},
            {"random_chance shorthand uniform", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"min\":0.1,\"max\":0.5}}}]}"},
            {"random_chance typed uniform", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:uniform\",\"min\":0.0,\"max\":1.0}}}]}"},
            {"random_chance binomial", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:binomial\",\"n\":1,\"p\":0.25}}}]}"},
            {"random_chance score inline", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:score\",\"target\":\"this\",\"score\":\"luck\"}}}]}"},
            {"random_chance score fixed", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:score\",\"target\":{\"type\":\"minecraft:fixed\",\"name\":\"#cfg\"},\"score\":\"luck\",\"scale\":0.01}}}]}"},
            {"random_chance storage", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:storage\",\"storage\":\"ember:cfg\",\"path\":\"proc\"}}}]}"},
            {"random_chance enchantment_level", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:enchantment_level\",\"amount\":{\"type\":\"minecraft:linear\",\"base\":0.1,\"per_level_above_first\":0.1}}}}]}"},
            {"random_chance sum", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:sum\",\"summands\":[0.1,0.2]}}}]}"},
            {"random_chance env_attr", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:environment_attribute\",\"attribute\":\"minecraft:gameplay/snow_golem_melts\"}}}]}"},
            {"simple_state_provider full", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:frosted_ice\",\"Properties\":{\"age\":\"0\"}}}}}]}"},
            {"rotated_block_provider", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:rotated_block_provider\",\"state\":{\"Name\":\"minecraft:oak_log\"}}}}]}"},
            {"weighted_state_provider", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:weighted_state_provider\",\"entries\":[{\"data\":{\"Name\":\"minecraft:stone\"},\"weight\":3}]}}}]}"},
            {"randomized_int_state_provider", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:randomized_int_state_provider\",\"property\":\"age\",\"source\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:wheat\"}},\"values\":{\"type\":\"minecraft:uniform\",\"min_inclusive\":0,\"max_inclusive\":3}}}}]}"},
            {"noise_provider", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:noise_provider\",\"seed\":2345,\"noise\":{\"firstOctave\":0,\"amplitudes\":[1.0]},\"scale\":0.02,\"states\":[{\"Name\":\"minecraft:dandelion\"}]}}}]}"},
            {"dual_noise_provider", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:dual_noise_provider\",\"seed\":2345,\"noise\":{\"firstOctave\":0,\"amplitudes\":[1.0]},\"scale\":0.02,\"variety\":[1,3],\"slow_noise\":{\"firstOctave\":-4,\"amplitudes\":[1.0]},\"slow_scale\":0.01,\"states\":[{\"Name\":\"minecraft:poppy\"}]}}}]}"},
            {"noise_threshold_provider", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:noise_threshold_provider\",\"seed\":2345,\"noise\":{\"firstOctave\":0,\"amplitudes\":[1.0]},\"scale\":0.02,\"threshold\":-0.5,\"high_chance\":0.3,\"default_state\":{\"Name\":\"minecraft:dandelion\"},\"low_states\":[{\"Name\":\"minecraft:poppy\"}],\"high_states\":[{\"Name\":\"minecraft:oxeye_daisy\"}]}}}]}"}
        };
        for (int i = 0; i < extraValidFx.length; i++) {
            String json = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":" + extraValidFx[i][1]);
            check(
                VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/extra_ok_" + i + ".json", json.getBytes(StandardCharsets.UTF_8)),
                "extra valid enchantment accepted: " + extraValidFx[i][0]
            );
        }

        String[][] extraInvalidFx = {
            {"random_chance missing chance", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\"}}]}"},
            {"random_chance string chance", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":\"0.5\"}}]}"},
            {"random_chance empty object", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{}}}]}"},
            {"random_chance incomplete uniform", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:uniform\",\"min\":0.1}}}]}"},
            {"random_chance bogus provider", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:bogus\"}}}]}"},
            {"random_chance score bad target", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:score\",\"target\":\"bogus\",\"score\":\"s\"}}}]}"},
            {"simple_state_provider missing state", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:simple_state_provider\"}}}]}"},
            {"simple_state_provider missing Name", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{}}}}]}"},
            {"simple_state_provider bad Properties", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:stone\",\"Properties\":{\"age\":0}}}}}]}"},
            {"replace_disk missing state", "{\"minecraft:location_changed\":[{\"effect\":{\"type\":\"minecraft:replace_disk\",\"radius\":1,\"height\":1,\"block_state\":{\"type\":\"minecraft:simple_state_provider\"}}}]}"},
            {"rotated_block_provider missing state", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:rotated_block_provider\"}}}]}"},
            {"weighted_state_provider empty", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:weighted_state_provider\",\"entries\":[]}}}]}"},
            {"weighted_state_provider zero weight", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:weighted_state_provider\",\"entries\":[{\"data\":{\"Name\":\"minecraft:stone\"},\"weight\":0}]}}}]}"},
            {"randomized_int_state_provider missing prop", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:randomized_int_state_provider\",\"source\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:stone\"}},\"values\":1}}}]}"},
            {"noise_provider empty states", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:noise_provider\",\"seed\":1,\"noise\":{\"firstOctave\":0,\"amplitudes\":[1]},\"scale\":0.1,\"states\":[]}}}]}"},
            {"noise_provider non-positive scale", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:noise_provider\",\"seed\":1,\"noise\":{\"firstOctave\":0,\"amplitudes\":[1]},\"scale\":0,\"states\":[{\"Name\":\"minecraft:stone\"}]}}}]}"},
            {"dual_noise_provider missing variety", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:dual_noise_provider\",\"seed\":1,\"noise\":{\"firstOctave\":0,\"amplitudes\":[1]},\"scale\":0.1,\"slow_noise\":{\"firstOctave\":0,\"amplitudes\":[1]},\"slow_scale\":0.1,\"states\":[{\"Name\":\"minecraft:stone\"}]}}}]}"},
            {"noise_threshold_provider bad threshold", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:noise_threshold_provider\",\"seed\":1,\"noise\":{\"firstOctave\":0,\"amplitudes\":[1]},\"scale\":0.1,\"threshold\":1.5,\"high_chance\":0.2,\"default_state\":{\"Name\":\"minecraft:stone\"},\"low_states\":[{\"Name\":\"minecraft:stone\"}],\"high_states\":[{\"Name\":\"minecraft:stone\"}]}}}]}"},
            {"rule_based_state_provider missing fallback", "{\"minecraft:hit_block\":[{\"effect\":{\"type\":\"minecraft:replace_block\",\"block_state\":{\"type\":\"minecraft:rule_based_state_provider\"}}}]}"},
            {"function without run_function type", "{\"minecraft:tick\":[{\"effect\":{\"function\":\"ember:pulse\"}}]}"},
            {"function on ignite effect", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:ignite\",\"duration\":2,\"function\":\"ember:pulse\"}}]}"},
            {"function with duplicate overriding type", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:run_function\",\"function\":\"ember:pulse\",\"type\":\"minecraft:ignite\",\"duration\":2}}]}"},
            {"function on loot condition masquerading as run_function", "{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:killed_by_player\",\"type\":\"minecraft:run_function\",\"function\":\"ember:pulse\"}}]}"},
            {"nested custom function inside run_function", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:run_function\",\"function\":\"ember:pulse\",\"extra\":{\"function\":\"ember:evil\"}}}]}"},
            {"run_function bad identifier", "{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:run_function\",\"function\":\"Ember:Pulse\"}}]}"}
        };
        for (int i = 0; i < extraInvalidFx.length; i++) {
            String json = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots, "\"effects\":" + extraInvalidFx[i][1]);
            check(
                !VirtualPackV2.isSafeVanillaServerData("data/ember/enchantment/extra_bad_" + i + ".json", json.getBytes(StandardCharsets.UTF_8)),
                "extra invalid enchantment rejected: " + extraInvalidFx[i][0]
            );
        }
        check(
            !VirtualPackV2.isSafeVanillaServerData("data/minecraft/damage_type/fn.json", "{\"type\":\"minecraft:run_function\",\"function\":\"ember:pulse\"}".getBytes(StandardCharsets.UTF_8)),
            "run_function exemption does not apply outside enchantment JSON"
        );

        // Version-gated NumberProviders (sum, environment_attribute) pass on 26.1.2 and reject on 1.21.1.
        String rcSum = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:sum\",\"summands\":[0.1,0.2]}}}]}");
        String rcEnv = buildEnchantJson(baseDesc, baseItems, "5", "2", baseMinCost, baseMaxCost, "2", baseSlots,
            "\"effects\":{\"minecraft:damage\":[{\"effect\":{\"type\":\"minecraft:add\",\"value\":1},\"requirements\":{\"condition\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:environment_attribute\",\"attribute\":\"minecraft:gameplay/snow_golem_melts\"}}}]}");
        VfsSection vfsNp = buildVfs(
            entry("data/ember/enchantment/rc_sum.json", rcSum),
            entry("data/ember/enchantment/rc_env.json", rcEnv)
        );
        VirtualPackV2 vpNp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpNp21.mountSlot(0, vfsNp.vfs, vfsNp.arena);
        check(!vpNp21.resourceExists(true, "ember", "enchantment/rc_sum.json"), "1.21.1 rejects sum number provider");
        check(!vpNp21.resourceExists(true, "ember", "enchantment/rc_env.json"), "1.21.1 rejects environment_attribute number provider");
        VirtualPackV2 vpNp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpNp26.mountSlot(0, vfsNp.vfs, vfsNp.arena);
        check(vpNp26.resourceExists(true, "ember", "enchantment/rc_sum.json"), "26.1.2 accepts sum number provider");
        check(vpNp26.resourceExists(true, "ember", "enchantment/rc_env.json"), "26.1.2 accepts environment_attribute number provider");
    }

    private static byte[] buildMcntWithBlocks(String... blockIds) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[blockIds.length];
        int[] lens = new int[blockIds.length];
        for (int i = 0; i < blockIds.length; i++) {
            byte[] b = blockIds[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int blkBytes = blockIds.length * McntDefs.STRIDE_BLOCK;
        int poolOff = blkOff + blkBytes;
        int total = poolOff + poolBytes.length;
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int blkDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, blkDir, blockIds.length == 0 ? 0 : blkOff);
        Xxh64.putLe32(mcnt, blkDir + 4, blockIds.length);
        Xxh64.putLe32(mcnt, blkDir + 8, McntDefs.STRIDE_BLOCK);
        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, itemDir + 8, ItemDef88.STRIDE);
        for (int i = 0; i < blockIds.length; i++) {
            int rec = blkOff + i * McntDefs.STRIDE_BLOCK;
            HostCoreRuntime.putLe64(mcnt, rec, Xxh64.hash(blockIds[i]));
            Xxh64.putLe32(mcnt, rec + 8, offs[i]);
            Xxh64.putLe32(mcnt, rec + 12, lens[i]);
        }
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        return mcnt;
    }

    private static void testWorldgenFeatureValidationAndTags() throws IOException {
        String oreTin = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":9,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"},"
            + "\"state\":{\"Name\":\"mekanism:tin_ore\"}},"
            + "{\"target\":{\"predicate_type\":\"minecraft:block_match\",\"block\":\"minecraft:deepslate\"},"
            + "\"state\":{\"Name\":\"mekanism:deepslate_tin_ore\"}}]}}";
        String oreScattered = "{\"type\":\"minecraft:scattered_ore\",\"config\":{\"size\":3,\"discard_chance_on_air_exposure\":1.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:base_stone_nether\"},"
            + "\"state\":{\"Name\":\"minecraft:ancient_debris\"}}]}}";
        String oreMissingBlock = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:always_true\"},"
            + "\"state\":{\"Name\":\"mekanism:unmounted_ore\"}}]}}";
        String oreOtherMod = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:always_true\"},"
            + "\"state\":{\"Name\":\"othermod:ghost_ore\"}}]}}";
        String disk21 = "{\"type\":\"minecraft:disk\",\"config\":{\"half_height\":1,"
            + "\"radius\":{\"type\":\"minecraft:uniform\",\"min_inclusive\":2,\"max_inclusive\":3},"
            + "\"state_provider\":{\"fallback\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"mekanism:block_salt\"}},\"rules\":[]},"
            + "\"target\":{\"type\":\"minecraft:matching_blocks\",\"blocks\":[\"minecraft:dirt\",\"minecraft:clay\"]}}}";
        String disk26 = "{\"type\":\"minecraft:disk\",\"config\":{\"half_height\":1,"
            + "\"radius\":{\"type\":\"minecraft:uniform\",\"min_inclusive\":2,\"max_inclusive\":3},"
            + "\"state_provider\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"mekanism:block_salt\"}},"
            + "\"target\":{\"type\":\"minecraft:matching_blocks\",\"blocks\":[\"minecraft:dirt\",\"minecraft:clay\"]}}}";
        String replaceSingle = "{\"type\":\"minecraft:replace_single_block\",\"config\":{\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:random_block_match\",\"block\":\"minecraft:stone\",\"probability\":0.25},\"state\":{\"Name\":\"mekanism:tin_ore\"}}]}}";
        String replaceBlobs = "{\"type\":\"minecraft:netherrack_replace_blobs\",\"config\":{\"target\":{\"Name\":\"minecraft:netherrack\"},\"state\":{\"Name\":\"minecraft:magma_block\"},\"radius\":{\"type\":\"minecraft:uniform\",\"min_inclusive\":3,\"max_inclusive\":7}}}";
        String simpleBlock = "{\"type\":\"minecraft:simple_block\",\"config\":{\"to_place\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:iron_ore\"}},\"schedule_tick\":false}}";

        String placedTin = "{\"feature\":\"mekanism:overworld/ore_tin\",\"placement\":["
            + "{\"type\":\"minecraft:count\",\"count\":14},"
            + "{\"type\":\"minecraft:in_square\"},"
            + "{\"type\":\"minecraft:height_range\",\"height\":{\"type\":\"minecraft:trapezoid\",\"min_inclusive\":{\"absolute\":-20},\"max_inclusive\":{\"absolute\":94},\"plateau\":10}},"
            + "{\"type\":\"minecraft:rarity_filter\",\"chance\":2},"
            + "{\"type\":\"minecraft:biome\"}]}";
        String placedSalt = "{\"feature\":\"mekanism:salt\",\"placement\":["
            + "{\"type\":\"minecraft:count\",\"count\":2},"
            + "{\"type\":\"minecraft:in_square\"},"
            + "{\"type\":\"minecraft:heightmap\",\"heightmap\":\"OCEAN_FLOOR_WG\"},"
            + "{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{\"type\":\"minecraft:matching_fluids\",\"fluids\":\"minecraft:water\"}},"
            + "{\"type\":\"minecraft:biome\"}]}";
        String placedMissing = "{\"feature\":\"mekanism:ore_missing\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}";
        String placedOrphan = "{\"feature\":\"mekanism:never_defined\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}";
        String placedMcRef = "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:count\",\"count\":4},{\"type\":\"minecraft:in_square\"}]}";
        String placedCarving21 = "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:carving_mask\",\"step\":\"liquid\"}]}";
        String placedHighCount26 = "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:count\",\"count\":512}]}";
        String placedTrapezoid26 = "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:random_offset\",\"xz_spread\":{\"type\":\"minecraft:trapezoid\",\"min\":-4,\"max\":4,\"plateau\":0},\"y_spread\":0}]}";

        String customOre = "{\"type\":\"mekanism:custom_ore\",\"config\":{}}";
        String nfCondOre = "{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"mekanism\"}]," + oreScattered.substring(1);
        String forgeCondOre = "{\"forge:conditions\":[]," + oreScattered.substring(1);

        // 1. Direct static schema checks (version-agnostic, no MCNT catalog).
        String[] goodCfs = { oreTin, oreScattered, disk21, disk26, replaceSingle, replaceBlobs, simpleBlock };
        for (int i = 0; i < goodCfs.length; i++) {
            check(
                VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/ok_" + i + ".json", goodCfs[i].getBytes(StandardCharsets.UTF_8)),
                "valid configured_feature accepted #" + i
            );
        }
        String[][] badCfs = {
            {"custom ore", customOre},
            {"neoforge conditions", nfCondOre},
            {"forge conditions", forgeCondOre},
            {"unallowlisted vanilla tree", "{\"type\":\"minecraft:tree\",\"config\":{}}"},
            {"empty object", "{}"},
            {"array root", "[]"},
            {"malformed json", "{bad"},
            {"ore missing size", "{\"type\":\"minecraft:ore\",\"config\":{\"discard_chance_on_air_exposure\":0.0,\"targets\":[]}}"},
            {"ore size 65", "{\"type\":\"minecraft:ore\",\"config\":{\"size\":65,\"discard_chance_on_air_exposure\":0.0,\"targets\":[]}}"},
            {"ore size -1", "{\"type\":\"minecraft:ore\",\"config\":{\"size\":-1,\"discard_chance_on_air_exposure\":0.0,\"targets\":[]}}"},
            {"ore discard 1.5", "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":1.5,\"targets\":[]}}"},
            {"ore missing targets", "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":0.0}}"},
            {"ore bad rule test", "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":0.0,\"targets\":[{\"target\":{\"predicate_type\":\"unknown_rule\"},\"state\":{\"Name\":\"minecraft:stone\"}}]}}"},
            {"ore loader block", "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":0.0,\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:always_true\"},\"state\":{\"Name\":\"neoforge:ore\"}}]}}"},
            {"ore missing state Name", "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":0.0,\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:always_true\"},\"state\":{}}]}}"},
            {"disk half_height 5", "{\"type\":\"minecraft:disk\",\"config\":{\"half_height\":5,\"radius\":2,\"state_provider\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:clay\"}},\"target\":{\"type\":\"minecraft:true\"}}}"},
            {"disk radius 9", "{\"type\":\"minecraft:disk\",\"config\":{\"half_height\":1,\"radius\":9,\"state_provider\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:clay\"}},\"target\":{\"type\":\"minecraft:true\"}}}"},
            {"disk missing target", "{\"type\":\"minecraft:disk\",\"config\":{\"half_height\":1,\"radius\":2,\"state_provider\":{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:clay\"}}}}"}
        };
        for (int i = 0; i < badCfs.length; i++) {
            check(
                !VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/bad_" + i + ".json", badCfs[i][1].getBytes(StandardCharsets.UTF_8)),
                "invalid configured_feature rejected: " + badCfs[i][0]
            );
        }
        String[][] badPfs = {
            {"missing feature", "{\"placement\":[]}"},
            {"tag feature", "{\"feature\":\"#minecraft:ore_iron\",\"placement\":[]}"},
            {"neoforge feature", "{\"feature\":\"neoforge:ore\",\"placement\":[]}"},
            {"missing placement", "{\"feature\":\"minecraft:ore_iron\"}"},
            {"neoforge condition", "{\"neoforge:conditions\":[],\"feature\":\"minecraft:ore_iron\",\"placement\":[]}"},
            {"unknown modifier", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:bogus\"}]}"},
            {"rarity zero", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:rarity_filter\",\"chance\":0}]}"},
            {"anchor two keys", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:height_range\",\"height\":{\"absolute\":0,\"above_bottom\":0}}]}"},
            {"anchor out of range", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:height_range\",\"height\":{\"absolute\":2032}}]}"},
            {"custom fluid id", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{\"type\":\"minecraft:matching_fluids\",\"fluids\":\"mekanism:brine\"}}]}"},
            {"bad direction", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{\"type\":\"minecraft:has_sturdy_face\",\"direction\":\"sideways\"}}]}"},
            {"offset out of range", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{\"type\":\"minecraft:solid\",\"offset\":[17,0,0]}}]}"},
            {"env scan horizontal", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:environment_scan\",\"direction_of_search\":\"north\",\"max_steps\":4,\"target_condition\":{\"type\":\"minecraft:true\"}}]}"},
            {"env scan max_steps 33", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:environment_scan\",\"direction_of_search\":\"up\",\"max_steps\":33,\"target_condition\":{\"type\":\"minecraft:true\"}}]}"},
            {"bad carving step", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:carving_mask\",\"step\":\"lava\"}]}"}
        };
        for (int i = 0; i < badPfs.length; i++) {
            check(
                !VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/placed_feature/bad_" + i + ".json", badPfs[i][1].getBytes(StandardCharsets.UTF_8)),
                "invalid placed_feature rejected: " + badPfs[i][0]
            );
        }
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/.json", oreScattered.getBytes(StandardCharsets.UTF_8)), "empty stem configured_feature rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/note.txt", oreScattered.getBytes(StandardCharsets.UTF_8)), "non-json configured_feature rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/Bad.json", oreScattered.getBytes(StandardCharsets.UTF_8)), "uppercase configured_feature rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/biome/bad.json", "{}".getBytes(StandardCharsets.UTF_8)), "non-mc worldgen/biome stays rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/neoforge/worldgen/configured_feature/ore.json", oreScattered.getBytes(StandardCharsets.UTF_8)), "neoforge namespace worldgen rejected");
        check(!VirtualPackV2.isSafeVanillaServerData("data/forge/worldgen/configured_feature/ore.json", oreScattered.getBytes(StandardCharsets.UTF_8)), "forge namespace worldgen rejected");
        check(VirtualPackV2.isSafeVanillaServerData("data/minecraft/worldgen/configured_feature/oak.json", "{\"type\":\"minecraft:tree\",\"config\":{}}".getBytes(StandardCharsets.UTF_8)), "minecraft namespace tree override kept");
        StringBuilder longStem = new StringBuilder();
        for (int i = 0; i < VirtualPackV2.MAX_PATH_BYTES; i++) {
            longStem.append('a');
        }
        check(!VirtualPackV2.isSafeVanillaServerData("data/mekanism/worldgen/configured_feature/" + longStem + ".json", oreScattered.getBytes(StandardCharsets.UTF_8)), "oversized worldgen path rejected");

        // 2. MCNT TBL_BLOCK filtering, version gating, transitive exclusion, and tags passthrough (1.21.1 + 26.1.2).
        String cItemTag = "{\"values\":[\"mekanism:ingot_tin\"]}";
        String cBlockTag = "{\"values\":[\"mekanism:tin_ore\"]}";
        String mcMineableTag = "{\"values\":[\"mekanism:tin_ore\",\"mekanism:deepslate_tin_ore\"]}";
        String biomeTag = "{\"values\":[\"#minecraft:is_overworld\",\"#c:is_overworld\"]}";
        VfsSection wgVfs = buildVfs(
            entry("data/mekanism/worldgen/configured_feature/overworld/ore_tin.json", oreTin),
            entry("data/mekanism/worldgen/configured_feature/ore_missing.json", oreMissingBlock),
            entry("data/mekanism/worldgen/configured_feature/ore_other.json", oreOtherMod),
            entry("data/mekanism/worldgen/configured_feature/salt.json", disk21),
            entry("data/mekanism/worldgen/configured_feature/salt_26.json", disk26),
            entry("data/mekanism/worldgen/configured_feature/custom.json", customOre),
            entry("data/mekanism/worldgen/placed_feature/ore_tin.json", placedTin),
            entry("data/mekanism/worldgen/placed_feature/salt.json", placedSalt),
            entry("data/mekanism/worldgen/placed_feature/ore_missing.json", placedMissing),
            entry("data/mekanism/worldgen/placed_feature/orphan.json", placedOrphan),
            entry("data/mekanism/worldgen/placed_feature/extra_iron.json", placedMcRef),
            entry("data/mekanism/worldgen/placed_feature/carving.json", placedCarving21),
            entry("data/mekanism/worldgen/placed_feature/high_count.json", placedHighCount26),
            entry("data/mekanism/worldgen/placed_feature/trapezoid.json", placedTrapezoid26),
            entry("data/c/tags/item/ingots/tin.json", cItemTag),
            entry("data/c/tags/block/ores/tin.json", cBlockTag),
            entry("data/minecraft/tags/block/mineable/pickaxe.json", mcMineableTag),
            entry("data/mekanism/tags/worldgen/biome/spawn_ores.json", biomeTag)
        );
        byte[] mcntMek = buildMcntWithBlocks("mekanism:tin_ore", "mekanism:deepslate_tin_ore", "mekanism:block_salt");
        byte[] clotMek = buildClotImageWithMcnt(wgVfs.vfs, wgVfs.count, wgVfs.arena, mcntMek);

        Path tmpClot = Files.createTempFile("vp_wg_", ".clot");
        try {
            Files.write(tmpClot, clotMek);
            VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
            vp21.mountClotFile(0, tmpClot);
            checkStr(oreTin, vp21.getResource(true, "mekanism", "worldgen/configured_feature/overworld/ore_tin.json"), "1.21.1 mounted MCNT ore_tin accepted");
            checkStr(placedTin, vp21.getResource(true, "mekanism", "worldgen/placed_feature/ore_tin.json"), "1.21.1 mounted placed ore_tin accepted");
            checkStr(disk21, vp21.getResource(true, "mekanism", "worldgen/configured_feature/salt.json"), "1.21.1 disk21 accepted");
            checkStr(placedSalt, vp21.getResource(true, "mekanism", "worldgen/placed_feature/salt.json"), "1.21.1 placed salt accepted");
            check(vp21.getResource(true, "mekanism", "worldgen/configured_feature/salt_26.json") == null, "1.21.1 rejects 26.1.2 typed disk");
            check(vp21.getResource(true, "mekanism", "worldgen/configured_feature/ore_missing.json") == null, "1.21.1 rejects unmounted MCNT block");
            check(vp21.getResource(true, "mekanism", "worldgen/placed_feature/ore_missing.json") == null, "1.21.1 transitively excludes placed_feature for unmounted block");
            check(vp21.getResource(true, "mekanism", "worldgen/configured_feature/ore_other.json") == null, "1.21.1 rejects unmounted other-mod block");
            check(vp21.getResource(true, "mekanism", "worldgen/placed_feature/orphan.json") == null, "1.21.1 excludes orphan non-mc placed_feature");
            checkStr(placedMcRef, vp21.getResource(true, "mekanism", "worldgen/placed_feature/extra_iron.json"), "1.21.1 accepts placed_feature referencing built-in minecraft feature");
            checkStr(placedCarving21, vp21.getResource(true, "mekanism", "worldgen/placed_feature/carving.json"), "1.21.1 accepts carving_mask");
            check(vp21.getResource(true, "mekanism", "worldgen/placed_feature/high_count.json") == null, "1.21.1 rejects count > 256");
            check(vp21.getResource(true, "mekanism", "worldgen/placed_feature/trapezoid.json") == null, "1.21.1 rejects trapezoid int provider");
            checkStr(customOre, vp21.getRaw("data/mekanism/worldgen/configured_feature/custom.json"), "getRaw keeps deferred custom ore");
            // Tag passthrough checks.
            checkStr(cItemTag, vp21.getResource(true, "c", "tags/item/ingots/tin.json"), "data/c/tags/item passes through");
            checkStr(cBlockTag, vp21.getResource(true, "c", "tags/block/ores/tin.json"), "data/c/tags/block passes through");
            checkStr(mcMineableTag, vp21.getResource(true, "minecraft", "tags/block/mineable/pickaxe.json"), "data/minecraft/tags/block/mineable passes through");
            checkStr(biomeTag, vp21.getResource(true, "mekanism", "tags/worldgen/biome/spawn_ores.json"), "biome tag passes through");
            check(VirtualPackV2.isSafeVanillaServerData("data/c/tags/block/ores/tin.json", cBlockTag.getBytes(StandardCharsets.UTF_8)), "isSafeVanillaServerData keeps c block tags");
            check(VirtualPackV2.isSafeVanillaServerData("data/minecraft/tags/block/mineable/pickaxe.json", mcMineableTag.getBytes(StandardCharsets.UTF_8)), "isSafeVanillaServerData keeps mineable tags");

            // Mounting a second clot with othermod:ghost_ore unlocks ore_other.
            vp21.mountClotImage(1, buildMcntOnlyClotImage(buildMcntWithBlocks("othermod:ghost_ore")), true);
            checkStr(oreOtherMod, vp21.getResource(true, "mekanism", "worldgen/configured_feature/ore_other.json"), "cross-slot MCNT block unlocks configured_feature");

            VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
            vp26.mountClotFile(0, tmpClot);
            checkStr(oreTin, vp26.getResource(true, "mekanism", "worldgen/configured_feature/overworld/ore_tin.json"), "26.1.2 mounted MCNT ore_tin accepted");
            check(vp26.getResource(true, "mekanism", "worldgen/configured_feature/salt.json") == null, "26.1.2 rejects 1.21.1 untyped disk");
            check(vp26.getResource(true, "mekanism", "worldgen/placed_feature/salt.json") == null, "26.1.2 transitively excludes placed salt when untyped disk rejected");
            checkStr(disk26, vp26.getResource(true, "mekanism", "worldgen/configured_feature/salt_26.json"), "26.1.2 accepts typed disk");
            check(vp26.getResource(true, "mekanism", "worldgen/placed_feature/carving.json") == null, "26.1.2 rejects carving_mask");
            checkStr(placedHighCount26, vp26.getResource(true, "mekanism", "worldgen/placed_feature/high_count.json"), "26.1.2 accepts count 512");
            checkStr(placedTrapezoid26, vp26.getResource(true, "mekanism", "worldgen/placed_feature/trapezoid.json"), "26.1.2 accepts trapezoid int provider");

            // 3. 1.7.10 no-op: non-minecraft worldgen features remain excluded while getRaw keeps them.
            VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
            vp17.mountClotFile(0, tmpClot);
            check(vp17.getResource(true, "mekanism", "worldgen/configured_feature/overworld/ore_tin.json") == null, "1.7.10 excludes non-mc configured_feature");
            check(!vp17.resourceExists(true, "mekanism", "worldgen/configured_feature/overworld/ore_tin.json"), "1.7.10 resourceExists false for configured_feature");
            check(vp17.getResource(true, "mekanism", "worldgen/placed_feature/ore_tin.json") == null, "1.7.10 excludes non-mc placed_feature");
            checkEq(Collections.emptyList(), vp17.listPaths(true, "mekanism", "worldgen"), "1.7.10 worldgen listing empty");
            checkStr(oreTin, vp17.getRaw("data/mekanism/worldgen/configured_feature/overworld/ore_tin.json"), "1.7.10 getRaw retains configured_feature");
        } finally {
            Files.deleteIfExists(tmpClot);
        }

        // Empty-block MCNT and malformed MCNT block table fail closed for modded blocks while allowing minecraft: blocks.
        VfsSection mixVfs = buildVfs(
            entry("data/mekanism/worldgen/configured_feature/overworld/ore_tin.json", oreTin),
            entry("data/mekanism/worldgen/configured_feature/ore_mc.json", oreScattered)
        );
        VirtualPackV2 vpEmpty = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpEmpty.mountClotImage(0, buildClotImageWithMcnt(mixVfs.vfs, mixVfs.count, mixVfs.arena, buildMcntWithBlocks()), true);
        check(vpEmpty.getResource(true, "mekanism", "worldgen/configured_feature/overworld/ore_tin.json") == null, "empty-block MCNT rejects modded block");
        checkStr(oreScattered, vpEmpty.getResource(true, "mekanism", "worldgen/configured_feature/ore_mc.json"), "empty-block MCNT allows minecraft block");

        byte[] badMcnt = buildMcntWithBlocks("mekanism:tin_ore");
        Xxh64.putLe32(badMcnt, ItemDef88.MCNT_HEADER_BYTES + 8, 999);
        VirtualPackV2 vpBadMcnt = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpBadMcnt.mountClotImage(0, buildClotImageWithMcnt(mixVfs.vfs, mixVfs.count, mixVfs.arena, badMcnt), true);
        check(vpBadMcnt.getResource(true, "mekanism", "worldgen/configured_feature/overworld/ore_tin.json") == null, "malformed MCNT block table fails closed for modded block");
        checkStr(oreScattered, vpBadMcnt.getResource(true, "mekanism", "worldgen/configured_feature/ore_mc.json"), "malformed MCNT block table still allows minecraft block");

        // Slot-0 precedence for non-minecraft worldgen.
        VfsSection lowSlot = buildVfs(
            entry("data/mekanism/worldgen/configured_feature/overworld/ore_tin.json", customOre),
            entry("data/mekanism/worldgen/placed_feature/ore_tin.json", placedTin)
        );
        VfsSection highSlot = buildVfs(
            entry("data/mekanism/worldgen/configured_feature/overworld/ore_tin.json", oreTin)
        );
        VirtualPackV2 vpPrec = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpPrec.mountSlot(1, lowSlot.vfs, lowSlot.arena);
        check(vpPrec.getResource(true, "mekanism", "worldgen/placed_feature/ore_tin.json") == null, "low slot custom ore transitively excludes placed_feature");
        vpPrec.mountSlot(0, highSlot.vfs, highSlot.arena);
        checkStr(oreTin, vpPrec.getResource(true, "mekanism", "worldgen/configured_feature/overworld/ore_tin.json"), "slot 0 valid ore overrides custom ore");
        checkStr(placedTin, vpPrec.getResource(true, "mekanism", "worldgen/placed_feature/ore_tin.json"), "slot 0 valid ore restores dependent placed_feature");
        checkEq(0, vpPrec.deferredServerDataCount(), "slot 0 override drops deferred count to 0");

        // 4. Real vanilla 1.21.1 and 26.1.2 worldgen configured_feature and placed_feature corpus checks when JARs exist.
        verifyVanillaWorldgenCorpus("1.21.1", HostAbi.MC_1_21_1, 196, 233, HostAbi.MC_26_1_2, "configured_feature/disk_clay.json", "placed_feature/seagrass_simple.json");
        verifyVanillaWorldgenCorpus("26.1.2", HostAbi.MC_26_1_2, 221, 258, HostAbi.MC_1_21_1, "configured_feature/disk_clay.json", "placed_feature/ore_iron_small.json");
    }

    private static void verifyVanillaWorldgenCorpus(
        String mcLabel,
        int targetVersion,
        int expectedCf,
        int expectedPf,
        int otherVersion,
        String expectedRejectedCfOnOther,
        String probePfOnOther
    ) throws IOException {
        Path prismDir = locatePrismDir();
        if (prismDir == null) {
            return;
        }
        Path jarPath = prismDir.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
            .resolve(mcLabel).resolve("minecraft-" + mcLabel + "-client.jar");
        if (!Files.isRegularFile(jarPath)) {
            return;
        }
        List<RawEntry> entries = new ArrayList<RawEntry>();
        List<String> cfRels = new ArrayList<String>();
        List<String> pfRels = new ArrayList<String>();
        List<String> demoOreRels = new ArrayList<String>();
        try (ZipFile zip = new ZipFile(jarPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String name = ze.getName();
                if (ze.isDirectory() || !name.endsWith(".json")) {
                    continue;
                }
                boolean isCf = name.startsWith("data/minecraft/worldgen/configured_feature/");
                boolean isPf = name.startsWith("data/minecraft/worldgen/placed_feature/");
                if (!isCf && !isPf) {
                    continue;
                }
                byte[] raw;
                try (InputStream in = zip.getInputStream(ze)) {
                    raw = readAllStream(in);
                }
                String text = new String(raw, StandardCharsets.UTF_8);
                String rel = name.substring("data/minecraft/".length());
                check(
                    VirtualPackV2.isSafeVanillaServerData(name, raw),
                    "version-agnostic check accepts vanilla " + mcLabel + " " + rel
                );
                entries.add(entry(name, text));
                if (isCf) {
                    cfRels.add(rel);
                    if (text.contains("\"minecraft:ore\"") || text.contains("\"minecraft:scattered_ore\"") || text.contains("\"minecraft:disk\"")) {
                        entries.add(entry("data/demo/" + rel, text));
                        demoOreRels.add(rel);
                    }
                } else {
                    pfRels.add(rel);
                }
            }
        }
        checkEq(expectedCf, cfRels.size(), "vanilla " + mcLabel + " configured_feature count");
        checkEq(expectedPf, pfRels.size(), "vanilla " + mcLabel + " placed_feature count");
        Set<String> builtins = VirtualPackV2.builtinVanillaConfiguredFeatures(targetVersion);
        checkEq(expectedCf, builtins.size(), "built-in " + mcLabel + " configured_feature table size");
        for (int i = 0; i < cfRels.size(); i++) {
            String rel = cfRels.get(i);
            String stem = rel.substring("worldgen/configured_feature/".length(), rel.length() - ".json".length());
            check(builtins.contains(stem), "built-in " + mcLabel + " table contains " + stem);
            check(
                VirtualPackV2.isBuiltinVanillaConfiguredFeature(targetVersion, "minecraft:" + stem),
                "isBuiltinVanillaConfiguredFeature accepts minecraft:" + stem + " on " + mcLabel
            );
        }
        VfsSection vfs = buildVfs(entries.toArray(new RawEntry[0]));
        VirtualPackV2 vpTarget = new VirtualPackV2(targetVersion);
        vpTarget.mountSlot(0, vfs.vfs, vfs.arena);
        VirtualPackV2 vpOther = new VirtualPackV2(otherVersion);
        vpOther.mountSlot(0, vfs.vfs, vfs.arena);
        for (int i = 0; i < cfRels.size(); i++) {
            String rel = cfRels.get(i);
            check(vpTarget.resourceExists(true, "minecraft", rel), "target " + mcLabel + " accepts " + rel);
        }
        for (int i = 0; i < pfRels.size(); i++) {
            String rel = pfRels.get(i);
            check(vpTarget.resourceExists(true, "minecraft", rel), "target " + mcLabel + " accepts " + rel);
        }
        for (int i = 0; i < demoOreRels.size(); i++) {
            String rel = demoOreRels.get(i);
            check(vpTarget.resourceExists(true, "demo", rel), "target " + mcLabel + " accepts non-mc demo " + rel);
        }
        check(!vpOther.resourceExists(true, "demo", "worldgen/" + expectedRejectedCfOnOther), "other version rejects " + mcLabel + " demo " + expectedRejectedCfOnOther);
        if ("placed_feature/seagrass_simple.json".equals(probePfOnOther)) {
            check(!vpOther.resourceExists(true, "minecraft", "worldgen/" + probePfOnOther), "26.1.2 rejects 1.21.1 seagrass_simple carving_mask");
        }
        System.out.println("[VirtualPackV2Test] vanilla " + mcLabel + " worldgen: cf=" + cfRels.size() + "/" + expectedCf + " pf=" + pfRels.size() + "/" + expectedPf + " demo_ore_disk=" + demoOreRels.size());
    }

    private static void testPlacedFeatureVanillaTargetResolution() {
        String missingMc = "{\"feature\":\"minecraft:no_such_feature\",\"placement\":[]}";
        String missingUnqual = "{\"feature\":\"no_such_feature\",\"placement\":[]}";
        String ironMc = "{\"feature\":\"minecraft:ore_iron\",\"placement\":[]}";
        String ironUnqual = "{\"feature\":\"ore_iron\",\"placement\":[]}";
        String only26 = "{\"feature\":\"minecraft:pale_oak\",\"placement\":[]}";
        String only21 = "{\"feature\":\"minecraft:seagrass_simple\",\"placement\":[]}";
        String validOreCf = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,"
            + "\"discard_chance_on_air_exposure\":0.0,\"targets\":[{\"state\":{\"Name\":\"minecraft:stone\"},"
            + "\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"}}]}}";
        String badOreCf = "{\"type\":\"mekanism:custom_ore\",\"config\":{}}";

        // Missing minecraft: configured_feature is omitted from server index while getRaw keeps it.
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VfsSection orphanOnly = buildVfs(
            entry("data/demo/worldgen/placed_feature/test.json", missingMc)
        );
        vp21.mountSlot(0, orphanOnly.vfs, orphanOnly.arena);
        check(vp21.getResource(true, "demo", "worldgen/placed_feature/test.json") == null, "1.21.1 omits missing minecraft: feature target");
        check(!vp21.resourceExists(true, "demo", "worldgen/placed_feature/test.json"), "1.21.1 resourceExists false for missing minecraft: target");
        checkEq(Collections.emptyList(), vp21.listPaths(true, "demo", "worldgen"), "1.21.1 demo worldgen listing empty");
        check(!vp21.getNamespaces(true).contains("demo"), "1.21.1 omits emptied demo server namespace");
        checkEq(1, vp21.deferredServerDataCount(), "1.21.1 counts missing minecraft: placed_feature as deferred");
        checkStr(missingMc, vp21.getRaw("data/demo/worldgen/placed_feature/test.json"), "1.21.1 getRaw retains orphan placed_feature");

        // Mixed version-gated built-ins, unqualified targets, and minecraft: namespace orphans.
        VfsSection mixed = buildVfs(
            entry("data/demo/worldgen/placed_feature/missing.json", missingMc),
            entry("data/demo/worldgen/placed_feature/missing_unqual.json", missingUnqual),
            entry("data/minecraft/worldgen/placed_feature/missing_mc_ns.json", missingMc),
            entry("data/demo/worldgen/placed_feature/iron.json", ironMc),
            entry("data/demo/worldgen/placed_feature/iron_unqual.json", ironUnqual),
            entry("data/demo/worldgen/placed_feature/only26.json", only26),
            entry("data/demo/worldgen/placed_feature/only21.json", only21)
        );
        VirtualPackV2 vpMix21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpMix21.mountSlot(0, mixed.vfs, mixed.arena);
        check(vpMix21.getResource(true, "demo", "worldgen/placed_feature/missing.json") == null, "1.21.1 omits missing qualified");
        check(vpMix21.getResource(true, "demo", "worldgen/placed_feature/missing_unqual.json") == null, "1.21.1 omits missing unqualified");
        check(vpMix21.getResource(true, "minecraft", "worldgen/placed_feature/missing_mc_ns.json") == null, "1.21.1 omits missing in minecraft ns");
        checkStr(ironMc, vpMix21.getResource(true, "demo", "worldgen/placed_feature/iron.json"), "1.21.1 accepts built-in ore_iron");
        checkStr(ironUnqual, vpMix21.getResource(true, "demo", "worldgen/placed_feature/iron_unqual.json"), "1.21.1 accepts unqualified ore_iron");
        check(vpMix21.getResource(true, "demo", "worldgen/placed_feature/only26.json") == null, "1.21.1 rejects 26.1.2-only pale_oak");
        checkStr(only21, vpMix21.getResource(true, "demo", "worldgen/placed_feature/only21.json"), "1.21.1 accepts 1.21.1-only seagrass_simple");
        checkStr(only26, vpMix21.getRaw("data/demo/worldgen/placed_feature/only26.json"), "1.21.1 getRaw keeps 26.1.2-only placed_feature");

        VirtualPackV2 vpMix26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vpMix26.mountSlot(0, mixed.vfs, mixed.arena);
        check(vpMix26.getResource(true, "demo", "worldgen/placed_feature/missing.json") == null, "26.1.2 omits missing qualified");
        checkStr(ironMc, vpMix26.getResource(true, "demo", "worldgen/placed_feature/iron.json"), "26.1.2 accepts built-in ore_iron");
        checkStr(only26, vpMix26.getResource(true, "demo", "worldgen/placed_feature/only26.json"), "26.1.2 accepts 26.1.2-only pale_oak");
        check(vpMix26.getResource(true, "demo", "worldgen/placed_feature/only21.json") == null, "26.1.2 rejects removed 1.21.1 seagrass_simple");
        checkStr(only21, vpMix26.getRaw("data/demo/worldgen/placed_feature/only21.json"), "26.1.2 getRaw keeps 1.21.1-only placed_feature");

        // Supplying a valid minecraft: configured_feature in the pack unlocks the placed_feature.
        VirtualPackV2 vpProvided = new VirtualPackV2(HostAbi.MC_1_21_1);
        VfsSection provided = buildVfs(
            entry("data/demo/worldgen/placed_feature/test.json", missingMc),
            entry("data/minecraft/worldgen/configured_feature/no_such_feature.json", validOreCf)
        );
        vpProvided.mountSlot(0, provided.vfs, provided.arena);
        checkStr(missingMc, vpProvided.getResource(true, "demo", "worldgen/placed_feature/test.json"), "pack-supplied minecraft: configured_feature unlocks placed_feature");
        checkEq(0, vpProvided.deferredServerDataCount(), "zero deferred when pack supplies target");

        // An excluded minecraft: override blocks dependent placed_feature even for a built-in ID until overridden validly in slot 0.
        VirtualPackV2 vpOverride = new VirtualPackV2(HostAbi.MC_1_21_1);
        VfsSection badLow = buildVfs(
            entry("data/minecraft/worldgen/configured_feature/ore_iron.json", badOreCf),
            entry("data/demo/worldgen/placed_feature/iron.json", ironMc)
        );
        VfsSection goodHigh = buildVfs(
            entry("data/minecraft/worldgen/configured_feature/ore_iron.json", validOreCf)
        );
        vpOverride.mountSlot(1, badLow.vfs, badLow.arena);
        check(vpOverride.getResource(true, "demo", "worldgen/placed_feature/iron.json") == null, "excluded minecraft: override blocks placed_feature");
        vpOverride.mountSlot(0, goodHigh.vfs, goodHigh.arena);
        checkStr(ironMc, vpOverride.getResource(true, "demo", "worldgen/placed_feature/iron.json"), "valid slot-0 override restores placed_feature");

        // 1.7.10 has no built-in worldgen configured_feature registry.
        check(!VirtualPackV2.isBuiltinVanillaConfiguredFeature(HostAbi.MC_1_7_10, "minecraft:ore_iron"), "1.7.10 has no built-in configured_feature");
        checkEq(0, VirtualPackV2.builtinVanillaConfiguredFeatures(HostAbi.MC_1_7_10).size(), "1.7.10 built-in set empty");
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17.mountSlot(0, mixed.vfs, mixed.arena);
        check(vp17.getResource(true, "demo", "worldgen/placed_feature/iron.json") == null, "1.7.10 omits placed_feature");
        checkStr(ironMc, vp17.getRaw("data/demo/worldgen/placed_feature/iron.json"), "1.7.10 getRaw retains placed_feature");
    }

    private static void testVanillaRecipeSynthesisIntegration() {
        String mekShaped = "{\"type\":\"mekanism:mek_data\",\"category\":\"misc\","
            + "\"key\":{\"S\":{\"tag\":\"c:ingots/steel\"},\"C\":{\"item\":\"mekanism:steel_casing\"}},"
            + "\"pattern\":[\"SSS\",\"SCS\",\"SSS\"],"
            + "\"result\":{\"count\":1,\"id\":\"mekanism:basic_energy_cube\"}}";
        String mekMissingItem = "{\"type\":\"mekanism:mek_data\",\"category\":\"misc\","
            + "\"key\":{\"A\":{\"item\":\"mekanism:unregistered_part\"}},"
            + "\"pattern\":[\"A\"],"
            + "\"result\":{\"count\":1,\"id\":\"mekanism:basic_energy_cube\"}}";
        String mekMissingTag = "{\"type\":\"mekanism:mek_data\",\"category\":\"misc\","
            + "\"key\":{\"A\":{\"tag\":\"c:ingots/missing_tag\"}},"
            + "\"pattern\":[\"A\"],"
            + "\"result\":{\"count\":1,\"id\":\"mekanism:basic_energy_cube\"}}";
        String laserClear = "{\"type\":\"laserio:cardclear\",\"category\":\"misc\","
            + "\"ingredients\":[{\"item\":\"laserio:card_item\"}],"
            + "\"result\":{\"count\":1,\"id\":\"laserio:card_item\"}}";
        String mekCrushing = "{\"type\":\"mekanism:crushing\",\"input\":{\"item\":\"mekanism:steel_casing\"},"
            + "\"output\":{\"count\":1,\"id\":\"mekanism:basic_energy_cube\"}}";
        String steelTag = "{\"values\":[\"mekanism:steel_casing\"]}";

        VfsSection vfs = buildVfs(
            entry("data/c/tags/item/ingots/steel.json", steelTag),
            entry("data/mekanism/recipe/basic_energy_cube.json", mekShaped),
            entry("data/mekanism/recipe/missing_item.json", mekMissingItem),
            entry("data/mekanism/recipe/missing_tag.json", mekMissingTag),
            entry("data/laserio/recipe/card_item_clear.json", laserClear),
            entry("data/mekanism/recipe/crushing.json", mekCrushing)
        );
        byte[] mcnt = buildMinimalMcnt("mekanism:steel_casing", "mekanism:basic_energy_cube", "laserio:card_item");
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);

        // 1.21.1: stateful/remainder serializers (mek_data, cardclear) and crushing stay deferred; getRaw stays intact.
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountClotImage(0, clot, true);
        check(vp21.getResource(true, "mekanism", "recipe/basic_energy_cube.json") == null, "1.21.1 defers stateful mekanism:mek_data recipe");
        check(!vp21.resourceExists(true, "mekanism", "recipe/basic_energy_cube.json"), "1.21.1 hides deferred mek_data from resourceExists");
        check(vp21.getResource(true, "mekanism", "recipe/missing_item.json") == null, "1.21.1 defers mek_data recipe with unknown MCNT item");
        check(vp21.getResource(true, "mekanism", "recipe/missing_tag.json") == null, "1.21.1 defers mek_data recipe with missing tag");
        check(vp21.getResource(true, "laserio", "recipe/card_item_clear.json") == null, "1.21.1 defers remainder laserio:cardclear recipe");
        check(!vp21.resourceExists(true, "laserio", "recipe/card_item_clear.json"), "1.21.1 hides deferred cardclear from resourceExists");
        check(vp21.getResource(true, "mekanism", "recipe/crushing.json") == null, "1.21.1 defers unsupported crushing recipe");
        checkStr(mekShaped, vp21.getRaw("data/mekanism/recipe/basic_energy_cube.json"), "1.21.1 getRaw retains original mek_data recipe");
        checkStr(laserClear, vp21.getRaw("data/laserio/recipe/card_item_clear.json"), "1.21.1 getRaw retains original cardclear recipe");
        checkEq(5, vp21.deferredServerDataCount(), "1.21.1 deferred count = all 5 stateful/unsupported recipes");

        // 26.1.2: stateful/remainder serializers (mek_data, cardclear) and crushing stay deferred; getRaw stays intact.
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp26.mountClotImage(0, clot, true);
        check(vp26.getResource(true, "mekanism", "recipe/basic_energy_cube.json") == null, "26.1.2 defers stateful mekanism:mek_data recipe");
        check(!vp26.resourceExists(true, "mekanism", "recipe/basic_energy_cube.json"), "26.1.2 hides deferred mek_data from resourceExists");
        check(vp26.getResource(true, "mekanism", "recipe/missing_tag.json") == null, "26.1.2 defers mek_data recipe with missing tag");
        check(vp26.getResource(true, "mekanism", "recipe/missing_item.json") == null, "26.1.2 defers mek_data recipe with unknown MCNT item");
        check(vp26.getResource(true, "laserio", "recipe/card_item_clear.json") == null, "26.1.2 defers remainder laserio:cardclear recipe");
        check(!vp26.resourceExists(true, "laserio", "recipe/card_item_clear.json"), "26.1.2 hides deferred cardclear from resourceExists");
        check(vp26.getResource(true, "mekanism", "recipe/crushing.json") == null, "26.1.2 defers unsupported crushing recipe");
        checkStr(mekShaped, vp26.getRaw("data/mekanism/recipe/basic_energy_cube.json"), "26.1.2 getRaw retains original mek_data recipe");
        checkStr(laserClear, vp26.getRaw("data/laserio/recipe/card_item_clear.json"), "26.1.2 getRaw retains original cardclear recipe");
        checkEq(5, vp26.deferredServerDataCount(), "26.1.2 deferred count = all 5 stateful/unsupported recipes");

        // 1.7.10: no synthesis; custom recipe stays deferred and getRaw stays untouched.
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17.mountClotImage(0, clot, true);
        check(vp17.getResource(true, "mekanism", "recipe/basic_energy_cube.json") == null, "1.7.10 does not synthesize mek_data recipe");
        check(vp17.getResource(true, "laserio", "recipe/card_item_clear.json") == null, "1.7.10 does not synthesize cardclear recipe");
        checkStr(mekShaped, vp17.getRaw("data/mekanism/recipe/basic_energy_cube.json"), "1.7.10 getRaw retains original mek_data recipe");
    }

    private static void verifyVanillaEnchantmentCorpus(
        String mcLabel,
        int targetVersion,
        int expectedCount,
        int otherVersion,
        String expectedRejectedOnOther
    ) throws IOException {
        Path prismDir = locatePrismDir();
        if (prismDir == null) {
            return;
        }
        Path jarPath = prismDir.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
            .resolve(mcLabel).resolve("minecraft-" + mcLabel + "-client.jar");
        if (!Files.isRegularFile(jarPath)) {
            return;
        }
        List<RawEntry> entries = new ArrayList<RawEntry>();
        List<String> names = new ArrayList<String>();
        try (ZipFile zip = new ZipFile(jarPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String name = ze.getName();
                if (!ze.isDirectory() && name.startsWith("data/minecraft/enchantment/") && name.endsWith(".json")) {
                    byte[] raw;
                    try (InputStream in = zip.getInputStream(ze)) {
                        raw = readAllStream(in);
                    }
                    String text = new String(raw, StandardCharsets.UTF_8);
                    String fileName = name.substring("data/minecraft/enchantment/".length());
                    check(
                        VirtualPackV2.isSafeVanillaServerData(name, raw),
                        "version-agnostic check accepts vanilla " + mcLabel + " enchantment: " + fileName
                    );
                    entries.add(entry(name, text));
                    names.add(fileName);
                }
            }
        }
        checkEq(expectedCount, entries.size(), "vanilla " + mcLabel + " enchantment count");
        VfsSection vfs = buildVfs(entries.toArray(new RawEntry[0]));
        VirtualPackV2 vpTarget = new VirtualPackV2(targetVersion);
        vpTarget.mountSlot(0, vfs.vfs, vfs.arena);
        VirtualPackV2 vpOther = new VirtualPackV2(otherVersion);
        vpOther.mountSlot(0, vfs.vfs, vfs.arena);
        for (int i = 0; i < names.size(); i++) {
            String fileName = names.get(i);
            check(
                vpTarget.resourceExists(true, "minecraft", "enchantment/" + fileName),
                "target " + mcLabel + " accepts vanilla enchantment: " + fileName
            );
        }
        check(
            !vpOther.resourceExists(true, "minecraft", "enchantment/" + expectedRejectedOnOther),
            "other version rejects incompatible vanilla " + mcLabel + " enchantment: " + expectedRejectedOnOther
        );
        System.out.println("[VirtualPackV2Test] vanilla " + mcLabel + " enchantments: " + names.size() + "/" + expectedCount + " accepted");
    }

    private static Path locatePrismDir() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.trim().isEmpty()) {
            Path p = Paths.get(env.trim());
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            Path p = Paths.get(appData.trim(), "PrismLauncher");
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        String home = System.getenv("HOME");
        if (home != null && !home.trim().isEmpty()) {
            Path h = Paths.get(home.trim());
            Path linux = h.resolve(".local").resolve("share").resolve("PrismLauncher");
            if (Files.isDirectory(linux)) {
                return linux;
            }
            Path mac = h.resolve("Library").resolve("Application Support").resolve("PrismLauncher");
            if (Files.isDirectory(mac)) {
                return mac;
            }
        }
        return null;
    }

    private static byte[] buildMinimalMcnt(String... itemIds) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[itemIds.length];
        int[] lens = new int[itemIds.length];
        for (int i = 0; i < itemIds.length; i++) {
            byte[] b = itemIds[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int itemOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemBytes = itemIds.length * ItemDef88.STRIDE;
        int poolOff = itemOff + itemBytes;
        int total = poolOff + poolBytes.length;
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, dirBase, itemOff);
        Xxh64.putLe32(mcnt, dirBase + 4, itemIds.length);
        Xxh64.putLe32(mcnt, dirBase + 8, ItemDef88.STRIDE);
        for (int i = 0; i < itemIds.length; i++) {
            int rec = itemOff + i * ItemDef88.STRIDE;
            HostCoreRuntime.putLe64(mcnt, rec + ItemDef88.OFF_ID_HASH, Xxh64.hash(itemIds[i]));
            Xxh64.putLe32(mcnt, rec + ItemDef88.OFF_NAME_OFF, offs[i]);
            Xxh64.putLe32(mcnt, rec + ItemDef88.OFF_NAME_LEN, lens[i]);
            mcnt[rec + ItemDef88.OFF_MAX_STACK] = 64;
        }
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        return mcnt;
    }

    private static byte[] buildClotImageWithMcnt(byte[] vfs, int vfsCount, byte[] arena, byte[] mcnt) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES];
        out.write(header, 0, header.length);
        int[] offGran = new int[16];
        int[] elems = new int[16];
        long[] lens = new long[16];
        pad64(out);
        offGran[VirtualPackV2.SECT_ASSET_VFS] = out.size() >>> 6;
        elems[VirtualPackV2.SECT_ASSET_VFS] = vfsCount;
        lens[VirtualPackV2.SECT_ASSET_VFS] = vfs.length;
        out.write(vfs, 0, vfs.length);
        pad64(out);
        offGran[VirtualPackV2.SECT_DATA_ARENA] = out.size() >>> 6;
        elems[VirtualPackV2.SECT_DATA_ARENA] = arena.length;
        lens[VirtualPackV2.SECT_DATA_ARENA] = arena.length;
        out.write(arena, 0, arena.length);
        pad64(out);
        offGran[HostCoreRuntime.SECT_CONTENT_DEFS] = out.size() >>> 6;
        elems[HostCoreRuntime.SECT_CONTENT_DEFS] = 1;
        lens[HostCoreRuntime.SECT_CONTENT_DEFS] = mcnt.length;
        out.write(mcnt, 0, mcnt.length);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.SECT_CONTENT_DEFS + 1);
        for (int i = 0; i < 16; i++) {
            int base = HostCoreRuntime.CLOT_HEADER_BYTES + i * 16;
            Xxh64.putLe32(img, base, offGran[i]);
            Xxh64.putLe32(img, base + 4, elems[i]);
            HostCoreRuntime.putLe64(img, base + 8, lens[i]);
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static void testServerDataRecipeAdvancementLootDeferral() {
        String rObjValid = "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:iron_ingot\"}},\"result\":{\"id\":\"mymod:gear\",\"count\":1}}";
        String rStrValid = "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],\"key\":{\"A\":\"#c:ingots/steel\"},\"result\":{\"id\":\"mymod:gear\",\"count\":1}}";
        String rStrMissTag = "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],\"key\":{\"A\":\"#c:ingots/missing\"},\"result\":{\"id\":\"mymod:gear\",\"count\":1}}";
        String rCustomType = "{\"type\":\"mymod:crushing\",\"ingredient\":{\"item\":\"minecraft:iron_ingot\"},\"result\":{\"id\":\"mymod:gear\"}}";
        String rUnkItem = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"mymod:unregistered_item\"],\"result\":{\"id\":\"mymod:gear\"}}";
        String rNfCond = "{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"ae2\"}],\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[{\"item\":\"minecraft:iron_ingot\"}],\"result\":{\"id\":\"mymod:gear\"}}";
        String rMcNs = "{\"type\":\"mymod:custom_override\"}";
        String aValid = "{\"parent\":\"mymod:root\",\"criteria\":{\"got\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"mymod:gear\"}]}}}}";
        String aCustomTrig = "{\"criteria\":{\"auto\":{\"trigger\":\"mymod:logged_in\"}}}";
        String aCustomPred = "{\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"predicates\":{\"mymod:full\":{}}}]}}}}";
        String aUnkItem = "{\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"mymod:unregistered_item\"}]}}}}";
        String aMissTag = "{\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"#c:ingots/missing\"}]}}}}";
        String lValid = "{\"type\":\"minecraft:block\",\"pools\":[{\"rolls\":1.0,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"mymod:gear\"}]}]}";
        String lUnkItem = "{\"type\":\"minecraft:block\",\"pools\":[{\"rolls\":1.0,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"mymod:unregistered_item\"}]}]}";
        String lCustomFn = "{\"type\":\"minecraft:block\",\"pools\":[{\"rolls\":1.0,\"functions\":[{\"function\":\"mymod:copy_nbt\"}]}]}";
        String tagSteel = "{\"values\":[\"mymod:gear\"]}";

        VfsSection vfs = buildVfs(
            entry("data/c/tags/item/ingots/steel.json", tagSteel),
            entry("data/mymod/recipe/obj_valid.json", rObjValid),
            entry("data/mymod/recipe/str_valid.json", rStrValid),
            entry("data/mymod/recipe/str_miss_tag.json", rStrMissTag),
            entry("data/mymod/recipe/custom_type.json", rCustomType),
            entry("data/mymod/recipe/unk_item.json", rUnkItem),
            entry("data/mymod/recipe/nf_cond.json", rNfCond),
            entry("data/minecraft/recipe/mc_override.json", rMcNs),
            entry("data/mymod/advancement/valid.json", aValid),
            entry("data/mymod/advancement/custom_trig.json", aCustomTrig),
            entry("data/mymod/advancement/custom_pred.json", aCustomPred),
            entry("data/mymod/advancement/unk_item.json", aUnkItem),
            entry("data/mymod/advancement/miss_tag.json", aMissTag),
            entry("data/mymod/loot_table/valid.json", lValid),
            entry("data/mymod/loot_table/unk_item.json", lUnkItem),
            entry("data/mymod/loot_table/custom_fn.json", lCustomFn)
        );
        byte[] mcnt = buildMinimalMcnt("mymod:gear");
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);

        // 1.21.1 keeps object-ingredient recipe, defers string-ingredient recipes + custom/unknown entries.
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountClotImage(0, clot, true);
        checkStr(rObjValid, vp21.getResource(true, "mymod", "recipe/obj_valid.json"), "1.21.1 valid object recipe kept");
        check(vp21.getResource(true, "mymod", "recipe/str_valid.json") == null, "1.21.1 string-ingredient recipe deferred");
        check(vp21.getResource(true, "mymod", "recipe/str_miss_tag.json") == null, "1.21.1 string-ingredient missing-tag deferred");
        check(vp21.getResource(true, "mymod", "recipe/custom_type.json") == null, "1.21.1 custom recipe type deferred");
        check(vp21.getResource(true, "mymod", "recipe/unk_item.json") == null, "1.21.1 unknown-item recipe deferred");
        check(vp21.getResource(true, "mymod", "recipe/nf_cond.json") == null, "1.21.1 neoforge:conditions recipe deferred");
        checkStr(rMcNs, vp21.getResource(true, "minecraft", "recipe/mc_override.json"), "minecraft namespace recipe not deferred");
        checkStr(aValid, vp21.getResource(true, "mymod", "advancement/valid.json"), "1.21.1 valid advancement kept");
        check(vp21.getResource(true, "mymod", "advancement/custom_trig.json") == null, "1.21.1 custom trigger advancement deferred");
        check(vp21.getResource(true, "mymod", "advancement/custom_pred.json") == null, "1.21.1 custom predicate advancement deferred");
        check(vp21.getResource(true, "mymod", "advancement/unk_item.json") == null, "1.21.1 unknown-item advancement deferred");
        checkStr(aMissTag, vp21.getResource(true, "mymod", "advancement/miss_tag.json"), "1.21.1 missing tag advancement kept");
        checkStr(lValid, vp21.getResource(true, "mymod", "loot_table/valid.json"), "1.21.1 valid loot_table kept");
        check(vp21.getResource(true, "mymod", "loot_table/unk_item.json") == null, "1.21.1 unknown-item loot_table deferred");
        check(vp21.getResource(true, "mymod", "loot_table/custom_fn.json") == null, "1.21.1 custom function loot_table deferred");
        checkEq(10, vp21.deferredServerDataCount(), "1.21.1 deferred count = 5 recipe + 3 adv + 2 loot");
        // getRaw() stays 100% untouched.
        checkStr(rCustomType, vp21.getRaw("data/mymod/recipe/custom_type.json"), "getRaw keeps deferred recipe");
        checkStr(lUnkItem, vp21.getRaw("data/mymod/loot_table/unk_item.json"), "getRaw keeps deferred loot_table");
        checkStr(aCustomTrig, vp21.getRaw("data/mymod/advancement/custom_trig.json"), "getRaw keeps deferred advancement");

        // 26.1.2 keeps string-ingredient recipe with present tag, defers legacy object-ingredient + missing-tag.
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp26.mountClotImage(0, clot, true);
        checkStr(rStrValid, vp26.getResource(true, "mymod", "recipe/str_valid.json"), "26.1.2 valid string recipe kept");
        check(vp26.getResource(true, "mymod", "recipe/obj_valid.json") == null, "26.1.2 legacy object recipe deferred");
        check(vp26.getResource(true, "mymod", "recipe/str_miss_tag.json") == null, "26.1.2 missing-tag recipe deferred");
        check(vp26.getResource(true, "mymod", "advancement/miss_tag.json") == null, "26.1.2 missing-tag advancement deferred");
        checkStr(aValid, vp26.getResource(true, "mymod", "advancement/valid.json"), "26.1.2 valid advancement kept");
        checkStr(lValid, vp26.getResource(true, "mymod", "loot_table/valid.json"), "26.1.2 valid loot_table kept");
        checkEq(11, vp26.deferredServerDataCount(), "26.1.2 deferred count = 5 recipe + 4 adv + 2 loot");
    }

    private static void testMc26UnresolvedTexturesBuiltinEntityAndPrefilters() {
        String cubeAllWithEl = "{\"parent\":\"block/cube_all\",\"textures\":{\"particle\":\"demo:block/p\",\"0\":\"demo:block/a\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"north\":{\"texture\":\"#0\"}}}]}";
        String laserConn = "{\"textures\":{\"0\":\"demo:block/lc\",\"particle\":\"demo:block/lc\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"north\":{\"texture\":\"#0\"},\"up\":{\"texture\":\"#missing\"}}}]}";
        String pvCell = "{\"parent\":\"block/block\",\"textures\":{\"particle\":\"#panel\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,1,16],\"faces\":{\"up\":{\"texture\":\"#panel\"},\"north\":{\"texture\":\"#side\"}}}]}";
        String cableBase = "{\"parent\":\"block/block\","
            + "\"elements\":[{\"from\":[6,6,6],\"to\":[10,10,10],\"faces\":{\"north\":{\"texture\":\"#cable\"}}}]}";
        String itemProxy = "{\"parent\":\"minecraft:item/generated\"}";
        String paintedSand = "{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:sand\"}";
        String paintedTrap = "{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:oak_trapdoor\"}";
        String paintedFence = "{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:oak_fence\"}";
        String dataBased = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:block/qio_unlit\"}";
        String qioUnlit = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/p\"}}";
        String objLeft = "{\"loader\":\"neoforge:obj\",\"model\":\"demo:models/entity/tool_left.obj\"}";
        String toolFb = "{\"textures\":{\"particle\":\"demo:block/p\"}}";
        // Bonus: texture path containing "particle" must still trigger particle injection.
        String particleDust = "{\"parent\":\"block/block\",\"textures\":{\"all\":\"demo:block/particle_dust\"}}";
        // Bonus: mutual overrides-only cycle a -> b -> a, and a2 -> b2 (cycle) + valid c.
        String ovA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":[{\"predicate\":{\"s\":0},\"model\":\"demo:item/ov_b\"}]}";
        String ovB = "{\"parent\":\"minecraft:item/generated\",\"overrides\":[{\"predicate\":{\"s\":0},\"model\":\"demo:item/ov_a\"}]}";
        String ovSkip = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/missing_model\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/ov_a\"},"
            + "{\"predicate\":{\"s\":2},\"model\":\"demo:block/qio_unlit\"}]}";
        // Bonus: escaped slashes in parent-only pressure plate and block texture item\/chain.
        String escParent = "{\"parent\":\"minecraft:item\\/oak_pressure_plate\"}";
        String escBlockTex = "{\"textures\":{\"particle\":\"demo:block/p\",\"link\":\"item\\/chain\"}}";

        VfsSection vfs = buildVfs(
            entry("assets/demo/textures/block/cable/part_border.png", "border-png"),
            entry("assets/demo/models/block/chargepad.json", cubeAllWithEl),
            entry("assets/demo/models/block/laser_conn.json", laserConn),
            entry("assets/demo/models/item/pv_cell.json", pvCell),
            entry("assets/demo/models/item/cable/base.json", cableBase),
            entry("assets/demo/models/item/item_proxy.json", itemProxy),
            entry("assets/demo/models/block/painted_sand.json", paintedSand),
            entry("assets/demo/models/block/painted_trap.json", paintedTrap),
            entry("assets/demo/models/block/painted_fence.json", paintedFence),
            entry("assets/demo/models/block/qio.json", dataBased),
            entry("assets/demo/models/block/qio_unlit.json", qioUnlit),
            entry("assets/demo/models/item/tool_left.json", objLeft),
            entry("assets/demo/models/marrow_fallback/item/tool.json", toolFb),
            entry("assets/demo/models/block/particle_dust.json", particleDust),
            entry("assets/demo/models/item/ov_a.json", ovA),
            entry("assets/demo/models/item/ov_b.json", ovB),
            entry("assets/demo/models/item/ov_skip.json", ovSkip),
            entry("assets/demo/models/item/esc_pp.json", escParent),
            entry("assets/demo/models/block/esc_chain.json", escBlockTex)
        );
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp26.mountSlot(0, vfs.vfs, vfs.arena);
        vp21.mountSlot(0, vfs.vfs, vfs.arena);
        vp17.mountSlot(0, vfs.vfs, vfs.arena);

        // 1.21.1 and 1.7.10 remain untouched byte-for-byte.
        checkStr(cubeAllWithEl, vp21.getResource(false, "demo", "models/block/chargepad.json"), "1.21.1 chargepad untouched");
        checkStr(cubeAllWithEl, vp17.getResource(false, "demo", "models/block/chargepad.json"), "1.7.10 chargepad untouched");
        checkStr(paintedSand, vp21.getResource(false, "demo", "models/block/painted_sand.json"), "1.21.1 painted_sand untouched");
        checkStr(escParent, vp21.getResource(false, "demo", "models/item/esc_pp.json"), "1.21.1 esc_pp untouched");
        checkStr(particleDust, vp21.getResource(false, "demo", "models/block/particle_dust.json"), "1.21.1 particle_dust untouched");

        // 26.1.2 checks.
        String cpOut = new String(vp26.getResource(false, "demo", "models/block/chargepad.json"), StandardCharsets.UTF_8);
        check(cpOut.contains("\"parent\":\"minecraft:block/block\""), "26.1.2 cube_all with elements reparented to block/block: " + cpOut);
        String lcOut = new String(vp26.getResource(false, "demo", "models/block/laser_conn.json"), StandardCharsets.UTF_8);
        check(lcOut.contains("\"missing\":\"demo:block/lc\""), "26.1.2 #missing resolved from pickBestTexture: " + lcOut);
        String pvOut = new String(vp26.getResource(false, "demo", "models/item/pv_cell.json"), StandardCharsets.UTF_8);
        check(pvOut.contains("\"particle\":\"#panel\"") && pvOut.contains("\"panel\":\"minecraft:block/stone\"") && pvOut.contains("\"side\":\"minecraft:block/stone\""),
            "26.1.2 pv_cell defines missing #panel/#side while keeping particle alias: " + pvOut);
        String cbOut = new String(vp26.getResource(false, "demo", "models/item/cable/base.json"), StandardCharsets.UTF_8);
        check(cbOut.contains("\"cable\":\"demo:block/cable/part_border\"") && cbOut.contains("\"particle\":\"demo:block/cable/part_border\""),
            "26.1.2 cable/base defines #cable and particle from VFS probe: " + cbOut);
        checkStr("{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:item/stick\"}}",
            vp26.getResource(false, "demo", "models/item/item_proxy.json"), "26.1.2 bare item/generated gets layer0");
        checkStr("{\"parent\":\"demo:block/qio_unlit\"}", vp26.getResource(false, "demo", "models/block/qio.json"), "26.1.2 data_based -> no_data parent");
        checkStr(toolFb, vp26.getResource(false, "demo", "models/item/tool_left.json"), "26.1.2 _left obj uses base marrow_fallback");

        // Particle prefilter with "particle_dust" path.
        String pdOut = new String(vp26.getResource(false, "demo", "models/block/particle_dust.json"), StandardCharsets.UTF_8);
        check(pdOut.contains("\"particle\":\"demo:block/particle_dust\""), "26.1.2 particle_dust path does not suppress particle injection: " + pdOut);

        // Overrides cycle safety.
        checkStr(ovA, vp26.getResource(false, "demo", "models/item/ov_a.json"), "26.1.2 mutual overrides cycle ov_a skipped");
        checkStr(ovB, vp26.getResource(false, "demo", "models/item/ov_b.json"), "26.1.2 mutual overrides cycle ov_b skipped");
        String skipOut = new String(vp26.getResource(false, "demo", "models/item/ov_skip.json"), StandardCharsets.UTF_8);
        check(skipOut.contains("\"parent\":\"demo:block/qio_unlit\""), "26.1.2 overrides skips missing & cyclic candidate to pick valid target: " + skipOut);

        // Escaped slashes in parent and block texture (plus blocks.json atlas).
        checkStr("{\"parent\":\"minecraft:block/oak_pressure_plate\"}",
            vp26.getResource(false, "demo", "models/item/esc_pp.json"), "26.1.2 escaped slash item\\/oak_pressure_plate remapped");
        checkStr("{\"textures\":{\"particle\":\"demo:block/p\",\"link\":\"minecraft:block/marrow_item_alias/iron_chain\"}}",
            vp26.getResource(false, "demo", "models/block/esc_chain.json"), "26.1.2 escaped slash item\\/chain remapped and aliased");
        byte[] atlasBytes = vp26.getResource(false, "minecraft", "atlases/blocks.json");
        check(atlasBytes != null && new String(atlasBytes, StandardCharsets.UTF_8).contains("minecraft:block/marrow_item_alias/iron_chain"),
            "26.1.2 collectBlockAtlasItemAliases catches escaped slash item\\/chain");

        // Direct minecraft:models/builtin/entity.json synthesis on 26.1.2+ without adding minecraft namespace.
        VirtualPackV2 empty26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        VirtualPackV2 empty21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        check(empty26.getNamespaces(false).isEmpty(), "26.1.2 builtin/entity does not add minecraft namespace");
        check(empty26.resourceExists(false, "minecraft", "models/builtin/entity.json"), "26.1.2 builtin/entity exists");
        checkStr("{\"textures\":{\"particle\":\"minecraft:block/stone\"}}",
            empty26.getResource(false, "minecraft", "models/builtin/entity.json"), "26.1.2 builtin/entity synthesized");
        check(!empty26.resourceExists(true, "minecraft", "models/builtin/entity.json"), "26.1.2 builtin/entity absent on server data");
        check(empty26.getRaw("assets/minecraft/models/builtin/entity.json") == null, "26.1.2 builtin/entity getRaw null");
        check(!empty21.resourceExists(false, "minecraft", "models/builtin/entity.json"), "1.21.1 builtin/entity absent");
        check(empty21.getResource(false, "minecraft", "models/builtin/entity.json") == null, "1.21.1 builtin/entity null");
    }

    private static void writeZipJar(Path jarPath, Map<String, byte[]> entries) throws IOException {
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(jarPath))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                java.util.zip.ZipEntry ze = new java.util.zip.ZipEntry(e.getKey());
                zos.putNextEntry(ze);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    private static void testModelOverridesParentsAndOpaqueServerData() throws Exception {
        // --- 1. Overrides terminal resolution & no_data cycle/self-parent checks ---
        String validC = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/c\"}}";
        String validD = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/d\"}}";
        String mutA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/mut_b\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:block/valid_c\"}]}";
        String mutB = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/mut_a\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:block/valid_c\"}]}";
        String mutA2 = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/mut_b2\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:block/valid_c\"}]}";
        String mutB2 = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/mut_a2\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:block/valid_d\"}]}";
        String cliX = "{\"parent\":\"minecraft:item/generated\",\"overrides\":[{\"predicate\":{},\"model\":\"demo:item/cli_y\"}]}";
        String cliY = "{\"parent\":\"minecraft:item/generated\",\"overrides\":[{\"predicate\":{},\"model\":\"demo:item/cli_z\"}]}";
        String cliZ = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{},\"model\":\"demo:item/cli_x\"},"
            + "{\"predicate\":{},\"model\":\"demo:block/valid_c\"}]}";
        String ndSelf = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:block/nd_self\"}";
        String ndCycA = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:block/nd_cyc_b\"}";
        String ndCycB = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:block/nd_cyc_a\"}";
        String ndParA = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:block/nd_par_b\"}";
        String ndParB = "{\"parent\":\"demo:block/nd_par_a\",\"textures\":{\"all\":\"demo:block/c\"}}";
        String ndViaOv = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:item/mut_a\"}";
        String ndChainA = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:block/nd_chain_b\"}";
        String ndChainB = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:block/valid_c\"}";

        // --- 5. cube_all directional aliases, 9-parent walk, post-parse particle, invariance ---
        String caDirBase = "{\"parent\":\"block/cube_all\","
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
            + "\"north\":{\"texture\":\"#north\"},\"up\":{\"texture\":\"#up\"}}}]}";
        String caPartialBase = "{\"parent\":\"block/cube_all\",\"textures\":{\"north\":\"demo:block/custom_n\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
            + "\"north\":{\"texture\":\"#north\"},\"south\":{\"texture\":\"#south\"}}}]}";
        String deep9Child = "{\"parent\":\"demo:block/d9_1\",\"textures\":{\"particle\":\"demo:block/p\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"north\":{\"texture\":\"#north\"}}}]}";
        String deep8Child = "{\"parent\":\"demo:block/d8_1\",\"textures\":{\"particle\":\"demo:block/p\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"north\":{\"texture\":\"#north\"}}}]}";
        String pValCredit = "{\"parent\":\"block/block\",\"textures\":{\"all\":\"demo:block/a\"},\"credit\":\"particle\"}";
        String pOtherKey = "{\"parent\":\"block/block\",\"textures\":{\"all\":\"demo:block/a\"},\"other\":{\"particle\":\"demo:block/x\"}}";
        String pEscTail = "{\"parent\":\"block/block\",\"textures\":{\"all\":\"demo:block/a\"},\"note\":\"say \\\"particle\"}";
        String pPresentRaw = "{  \"parent\": \"block/block\", \"textures\": {\"all\": \"demo:block/a\", \"particle\": \"demo:block/p\"}  }";

        // --- Addition B: 26.1.2 builtin/entity & minecraft:builtin/entity rewrite ---
        String beBare = "{\"parent\":\"builtin/entity\",\"display\":{\"gui\":{\"scale\":[0.625,0.625,0.625]}}}";
        String beMcTex = "{\"parent\":\"minecraft:builtin/entity\",\"textures\":{\"particle\":\"demo:block/tank\"}}";
        String beElems = "{\"parent\":\"builtin/entity\",\"textures\":{\"0\":\"demo:block/a\"},"
            + "\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"north\":{\"texture\":\"#0\"}}}]}";
        String beMcWithFb = "{\"parent\":\"minecraft:builtin/entity\"}";
        String beMcFb = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/fb\"}}";

        // --- Addition C: item/template_skull & minecraft:item/template_skull fallback ---
        String skullMc = "{\"parent\":\"minecraft:item/template_skull\"}";
        String skullBare = "{\"parent\":\"item/template_skull\"}";
        String skullFb = "{\"parent\":\"minecraft:block/block\",\"textures\":{\"particle\":\"demo:block/head\"}}";

        List<RawEntry> mEntries = new ArrayList<RawEntry>();
        mEntries.add(entry("assets/demo/models/block/valid_c.json", validC));
        mEntries.add(entry("assets/demo/models/block/valid_d.json", validD));
        mEntries.add(entry("assets/demo/models/item/mut_a.json", mutA));
        mEntries.add(entry("assets/demo/models/item/mut_b.json", mutB));
        mEntries.add(entry("assets/demo/models/item/mut_a2.json", mutA2));
        mEntries.add(entry("assets/demo/models/item/mut_b2.json", mutB2));
        mEntries.add(entry("assets/demo/models/item/cli_x.json", cliX));
        mEntries.add(entry("assets/demo/models/item/cli_y.json", cliY));
        mEntries.add(entry("assets/demo/models/item/cli_z.json", cliZ));
        mEntries.add(entry("assets/demo/models/block/nd_self.json", ndSelf));
        mEntries.add(entry("assets/demo/models/block/nd_cyc_a.json", ndCycA));
        mEntries.add(entry("assets/demo/models/block/nd_cyc_b.json", ndCycB));
        mEntries.add(entry("assets/demo/models/block/nd_par_a.json", ndParA));
        mEntries.add(entry("assets/demo/models/block/nd_par_b.json", ndParB));
        mEntries.add(entry("assets/demo/models/block/nd_via_ov.json", ndViaOv));
        mEntries.add(entry("assets/demo/models/block/nd_chain_a.json", ndChainA));
        mEntries.add(entry("assets/demo/models/block/nd_chain_b.json", ndChainB));
        mEntries.add(entry("assets/demo/models/block/ca_dir_base.json", caDirBase));
        mEntries.add(entry("assets/demo/models/block/ca_partial_base.json", caPartialBase));
        mEntries.add(entry("assets/demo/models/block/deep9_child.json", deep9Child));
        mEntries.add(entry("assets/demo/models/block/deep8_child.json", deep8Child));
        for (int i = 1; i <= 8; i++) {
            mEntries.add(entry("assets/demo/models/block/d9_" + i + ".json", "{\"parent\":\"demo:block/d9_" + (i + 1) + "\"}"));
        }
        mEntries.add(entry("assets/demo/models/block/d9_9.json", "{\"textures\":{\"north\":\"demo:block/real\"}}"));
        for (int i = 1; i <= 7; i++) {
            mEntries.add(entry("assets/demo/models/block/d8_" + i + ".json", "{\"parent\":\"demo:block/d8_" + (i + 1) + "\"}"));
        }
        mEntries.add(entry("assets/demo/models/block/d8_8.json", "{\"textures\":{\"other\":\"demo:block/x\"}}"));
        mEntries.add(entry("assets/demo/models/block/p_val_credit.json", pValCredit));
        mEntries.add(entry("assets/demo/models/block/p_other_key.json", pOtherKey));
        mEntries.add(entry("assets/demo/models/block/p_esc_tail.json", pEscTail));
        mEntries.add(entry("assets/demo/models/block/p_present_raw.json", pPresentRaw));
        mEntries.add(entry("assets/demo/models/item/be_bare.json", beBare));
        mEntries.add(entry("assets/demo/models/item/be_mc_tex.json", beMcTex));
        mEntries.add(entry("assets/demo/models/block/be_elems.json", beElems));
        mEntries.add(entry("assets/demo/models/item/be_mc_fb.json", beMcWithFb));
        mEntries.add(entry("assets/demo/models/marrow_fallback/item/be_mc_fb.json", beMcFb));
        mEntries.add(entry("assets/enderio/models/item/enderman_head.json", skullMc));
        mEntries.add(entry("assets/enderio/models/marrow_fallback/item/enderman_head.json", skullFb));
        mEntries.add(entry("assets/demo/models/item/skull_bare.json", skullBare));
        mEntries.add(entry("assets/demo/models/marrow_fallback/item/skull_bare.json", skullFb));
        mEntries.add(entry("assets/demo/models/item/skull_no_fb.json", skullMc));

        VfsSection mVfs = buildVfsList(mEntries);
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp26.mountSlot(0, mVfs.vfs, mVfs.arena);
        vp21.mountSlot(0, mVfs.vfs, mVfs.arena);
        vp17.mountSlot(0, mVfs.vfs, mVfs.arena);

        // #1 assertions on 26.1.2.
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/item/mut_a.json"), "26.1.2 mut_a resolves directly to terminal valid_c");
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/item/mut_b.json"), "26.1.2 mut_b resolves directly to terminal valid_c");
        checkStr("{\"parent\":\"demo:block/valid_d\"}", vp26.getResource(false, "demo", "models/item/mut_a2.json"), "26.1.2 mut_a2 resolves directly to terminal valid_d");
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/item/mut_b2.json"), "26.1.2 mut_b2 resolves directly to terminal valid_c");
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/item/cli_x.json"), "26.1.2 3-way clique cli_x -> valid_c");
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/item/cli_y.json"), "26.1.2 3-way clique cli_y -> valid_c");
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/item/cli_z.json"), "26.1.2 3-way clique cli_z -> valid_c");
        checkStr(ndSelf, vp26.getResource(false, "demo", "models/block/nd_self.json"), "26.1.2 no_data self-parent rejected");
        checkStr(ndCycA, vp26.getResource(false, "demo", "models/block/nd_cyc_a.json"), "26.1.2 no_data mutual cycle A rejected");
        checkStr(ndCycB, vp26.getResource(false, "demo", "models/block/nd_cyc_b.json"), "26.1.2 no_data mutual cycle B rejected");
        checkStr(ndParA, vp26.getResource(false, "demo", "models/block/nd_par_a.json"), "26.1.2 no_data parent cycle rejected");
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/block/nd_via_ov.json"), "26.1.2 no_data via overrides resolves to terminal valid_c");
        checkStr("{\"parent\":\"demo:block/valid_c\"}", vp26.getResource(false, "demo", "models/block/nd_chain_a.json"), "26.1.2 no_data chain resolves to terminal valid_c");

        // #5a assertions on 26.1.2.
        String caDirOut = new String(vp26.getResource(false, "demo", "models/block/ca_dir_base.json"), StandardCharsets.UTF_8);
        check(caDirOut.contains("\"parent\":\"minecraft:block/block\""), "26.1.2 ca_dir_base reparented: " + caDirOut);
        check(caDirOut.contains("\"north\":\"#all\""), "26.1.2 ca_dir_base preserves north -> #all: " + caDirOut);
        check(caDirOut.contains("\"up\":\"#all\""), "26.1.2 ca_dir_base preserves up -> #all: " + caDirOut);
        check(!caDirOut.contains("\"east\":"), "26.1.2 ca_dir_base omits unreferenced east: " + caDirOut);
        check(caDirOut.contains("\"all\":\"minecraft:block/stone\""), "26.1.2 ca_dir_base fills fallback all: " + caDirOut);
        String caPartOut = new String(vp26.getResource(false, "demo", "models/block/ca_partial_base.json"), StandardCharsets.UTF_8);
        check(caPartOut.contains("\"north\":\"demo:block/custom_n\""), "26.1.2 ca_partial_base keeps explicit north: " + caPartOut);
        check(caPartOut.contains("\"south\":\"#all\""), "26.1.2 ca_partial_base preserves south -> #all: " + caPartOut);
        check(caPartOut.contains("\"all\":\"demo:block/custom_n\""), "26.1.2 ca_partial_base fills all from best texture: " + caPartOut);

        // #5b assertions on 26.1.2.
        checkStr(deep9Child, vp26.getResource(false, "demo", "models/block/deep9_child.json"), "26.1.2 unfinished 8-parent walk treated as unknown (no stone shadow)");
        String d8Out = new String(vp26.getResource(false, "demo", "models/block/deep8_child.json"), StandardCharsets.UTF_8);
        check(d8Out.contains("\"north\":\"demo:block/p\""), "26.1.2 finished 8-parent walk fills unresolved north: " + d8Out);

        // #5c assertions on 26.1.2.
        String pcOut = new String(vp26.getResource(false, "demo", "models/block/p_val_credit.json"), StandardCharsets.UTF_8);
        check(pcOut.contains("\"particle\":\"demo:block/a\""), "26.1.2 value 'particle' does not suppress particle injection: " + pcOut);
        String poOut = new String(vp26.getResource(false, "demo", "models/block/p_other_key.json"), StandardCharsets.UTF_8);
        check(poOut.contains("\"all\":\"demo:block/a\",\"particle\":\"demo:block/a\""), "26.1.2 nested other.particle does not suppress textures.particle injection: " + poOut);
        String peOut = new String(vp26.getResource(false, "demo", "models/block/p_esc_tail.json"), StandardCharsets.UTF_8);
        check(peOut.contains("\"particle\":\"demo:block/a\""), "26.1.2 escaped quote particle tail does not suppress injection: " + peOut);
        checkStr(pPresentRaw, vp26.getResource(false, "demo", "models/block/p_present_raw.json"), "26.1.2 model with textures.particle stays byte-for-byte unchanged");

        // Addition B assertions on 26.1.2.
        String beBareOut = new String(vp26.getResource(false, "demo", "models/item/be_bare.json"), StandardCharsets.UTF_8);
        check(beBareOut.contains("\"parent\":\"minecraft:block/cube_all\"") && beBareOut.contains("\"all\":\"minecraft:block/stone\""),
            "26.1.2 bare builtin/entity rewritten to cube_all + stone: " + beBareOut);
        String beMcTexOut = new String(vp26.getResource(false, "demo", "models/item/be_mc_tex.json"), StandardCharsets.UTF_8);
        check(beMcTexOut.contains("\"parent\":\"minecraft:block/cube_all\"") && beMcTexOut.contains("\"all\":\"demo:block/tank\""),
            "26.1.2 minecraft:builtin/entity reuses existing particle texture: " + beMcTexOut);
        String beElemsOut = new String(vp26.getResource(false, "demo", "models/block/be_elems.json"), StandardCharsets.UTF_8);
        check(!beElemsOut.contains("\"parent\":"), "26.1.2 builtin/entity with elements omits parent: " + beElemsOut);
        checkStr(beMcFb, vp26.getResource(false, "demo", "models/item/be_mc_fb.json"), "26.1.2 minecraft:builtin/entity uses marrow_fallback");

        // Addition C assertions (1.21.1 + 26.1.2 + getRaw).
        checkStr(skullFb, vp21.getResource(false, "enderio", "models/item/enderman_head.json"), "1.21.1 minecraft:item/template_skull uses marrow_fallback");
        checkStr(skullFb, vp26.getResource(false, "enderio", "models/item/enderman_head.json"), "26.1.2 minecraft:item/template_skull uses marrow_fallback");
        checkStr(skullMc, vp21.getRaw("assets/enderio/models/item/enderman_head.json"), "getRaw keeps original enderman_head");
        checkStr(skullFb, vp21.getResource(false, "demo", "models/item/skull_bare.json"), "1.21.1 item/template_skull uses marrow_fallback");
        checkStr(skullFb, vp26.getResource(false, "demo", "models/item/skull_bare.json"), "26.1.2 item/template_skull uses marrow_fallback");
        checkStr(skullMc, vp21.getResource(false, "demo", "models/item/skull_no_fb.json"), "1.21.1 template_skull without fallback untouched");
        checkStr(skullMc, vp26.getResource(false, "demo", "models/item/skull_no_fb.json"), "26.1.2 template_skull without fallback untouched");

        // 1.21.1 and 1.7.10 byte-for-byte invariance for 26-only rewrites.
        checkStr(mutA, vp21.getResource(false, "demo", "models/item/mut_a.json"), "1.21.1 mut_a untouched");
        checkStr(mutA, vp17.getResource(false, "demo", "models/item/mut_a.json"), "1.7.10 mut_a untouched");
        checkStr(ndSelf, vp21.getResource(false, "demo", "models/block/nd_self.json"), "1.21.1 nd_self untouched");
        checkStr(ndSelf, vp17.getResource(false, "demo", "models/block/nd_self.json"), "1.7.10 nd_self untouched");
        checkStr(caDirBase, vp21.getResource(false, "demo", "models/block/ca_dir_base.json"), "1.21.1 ca_dir_base untouched");
        checkStr(caDirBase, vp17.getResource(false, "demo", "models/block/ca_dir_base.json"), "1.7.10 ca_dir_base untouched");
        checkStr(deep8Child, vp21.getResource(false, "demo", "models/block/deep8_child.json"), "1.21.1 deep8_child untouched");
        checkStr(deep8Child, vp17.getResource(false, "demo", "models/block/deep8_child.json"), "1.7.10 deep8_child untouched");
        checkStr(pValCredit, vp21.getResource(false, "demo", "models/block/p_val_credit.json"), "1.21.1 p_val_credit untouched");
        checkStr(pValCredit, vp17.getResource(false, "demo", "models/block/p_val_credit.json"), "1.7.10 p_val_credit untouched");
        checkStr(beBare, vp21.getResource(false, "demo", "models/item/be_bare.json"), "1.21.1 be_bare untouched");
        checkStr(beBare, vp17.getResource(false, "demo", "models/item/be_bare.json"), "1.7.10 be_bare untouched");
        checkStr(beMcTex, vp21.getResource(false, "demo", "models/item/be_mc_tex.json"), "1.21.1 be_mc_tex untouched");
        checkStr(beMcTex, vp17.getResource(false, "demo", "models/item/be_mc_tex.json"), "1.7.10 be_mc_tex untouched");
        checkStr(beElems, vp21.getResource(false, "demo", "models/block/be_elems.json"), "1.21.1 be_elems untouched");
        checkStr(beMcWithFb, vp21.getResource(false, "demo", "models/item/be_mc_fb.json"), "1.21.1 minecraft:builtin/entity untouched");

        // --- 4. Opaque custom_data in SERVER_DATA + Addition A: cascade-defer orphaned advancements ---
        String rCustomDataMc = "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],"
            + "\"key\":{\"A\":{\"item\":\"minecraft:iron_ingot\"}},"
            + "\"result\":{\"id\":\"mymod:gear\",\"count\":1,\"components\":{\"minecraft:custom_data\":{\"forge:note\":1}}}}";
        String rCustomDataBare = "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],"
            + "\"key\":{\"A\":{\"item\":\"minecraft:iron_ingot\"}},"
            + "\"result\":{\"id\":\"mymod:gear\",\"count\":1,\"components\":{\"custom_data\":{\"neoforge:nested\":{\"forge:x\":2}}}}}";
        String rRealLoaderComp = "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],"
            + "\"key\":{\"A\":{\"item\":\"minecraft:iron_ingot\"}},"
            + "\"result\":{\"id\":\"mymod:gear\",\"count\":1,\"components\":{\"neoforge:real_comp\":{}}}}";
        String rTopCustomData = "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],"
            + "\"key\":{\"A\":{\"item\":\"minecraft:iron_ingot\"}},"
            + "\"custom_data\":{\"forge:note\":1},\"result\":{\"id\":\"mymod:gear\",\"count\":1}}";
        String lCustomData = "{\"type\":\"minecraft:block\",\"pools\":[{\"rolls\":1.0,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"mymod:gear\","
            + "\"functions\":[{\"function\":\"minecraft:set_components\",\"components\":{\"minecraft:custom_data\":{\"forge:note\":1,\"type\":\"mymod:opaque\"}}}]}]}]}";
        String aCustomData = "{\"parent\":\"minecraft:story/root\",\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\","
            + "\"conditions\":{\"items\":[{\"items\":\"mymod:gear\",\"predicates\":{\"minecraft:custom_data\":{\"forge:note\":1,\"items\":\"mymod:missing_item\"}}}]}}}}";
        String aMekRoot = "{\"criteria\":{\"auto\":{\"trigger\":\"mekanism:logged_in\"}}}";
        String aMekMat = "{\"parent\":\"mekanism:root\",\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"mymod:gear\"}]}}}}";
        String aMekSaw = "{\"parent\":\"mekanism:materials\",\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"mymod:gear\"}]}}}}";
        String aGenHeat = "{\"parent\":\"mekanism:root\",\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"mymod:gear\"}]}}}}";
        String aGenSolar = "{\"parent\":\"mekanismgenerators:heat_generator\",\"criteria\":{\"x\":{\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"mymod:gear\"}]}}}}";
        String aMcChild = "{\"parent\":\"mekanism:root\",\"criteria\":{\"x\":{\"trigger\":\"minecraft:tick\"}}}";
        String aExtParent = "{\"parent\":\"other:not_present\",\"criteria\":{\"x\":{\"trigger\":\"minecraft:tick\"}}}";

        VfsSection sdVfs = buildVfs(
            entry("data/mymod/recipe/cd_mc.json", rCustomDataMc),
            entry("data/mymod/recipe/cd_bare.json", rCustomDataBare),
            entry("data/mymod/recipe/real_loader_comp.json", rRealLoaderComp),
            entry("data/mymod/recipe/top_cd.json", rTopCustomData),
            entry("data/mymod/loot_table/cd_loot.json", lCustomData),
            entry("data/mymod/advancement/cd_adv.json", aCustomData),
            entry("data/mekanism/advancement/root.json", aMekRoot),
            entry("data/mekanism/advancement/materials.json", aMekMat),
            entry("data/mekanism/advancement/sawmill.json", aMekSaw),
            entry("data/mekanismgenerators/advancement/heat_generator.json", aGenHeat),
            entry("data/mekanismgenerators/advancement/solar_generator.json", aGenSolar),
            entry("data/minecraft/advancement/mc_child.json", aMcChild),
            entry("data/mymod/advancement/ext_parent.json", aExtParent)
        );
        byte[] sdClot = buildClotImageWithMcnt(sdVfs.vfs, sdVfs.count, sdVfs.arena, buildMinimalMcnt("mymod:gear"));
        VirtualPackV2 sd21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 sd26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        sd21.mountClotImage(0, sdClot, true);
        sd26.mountClotImage(0, sdClot, true);

        checkStr(rCustomDataMc, sd21.getResource(true, "mymod", "recipe/cd_mc.json"), "1.21.1 minecraft:custom_data forge: key kept");
        checkStr(rCustomDataBare, sd21.getResource(true, "mymod", "recipe/cd_bare.json"), "1.21.1 bare custom_data neoforge: key kept");
        check(sd21.getResource(true, "mymod", "recipe/real_loader_comp.json") == null, "1.21.1 neoforge: component key still deferred");
        check(sd21.getResource(true, "mymod", "recipe/top_cd.json") == null, "1.21.1 top-level custom_data with forge: key still deferred");
        checkStr(lCustomData, sd21.getResource(true, "mymod", "loot_table/cd_loot.json"), "1.21.1 loot set_components custom_data kept");
        checkStr(aCustomData, sd21.getResource(true, "mymod", "advancement/cd_adv.json"), "1.21.1 advancement predicates custom_data kept");
        checkStr(aCustomData, sd26.getResource(true, "mymod", "advancement/cd_adv.json"), "26.1.2 advancement predicates custom_data kept");

        // Cascade-deferral checks on both 1.21.1 and 26.1.2.
        VirtualPackV2[] sdPacks = new VirtualPackV2[] { sd21, sd26 };
        for (int pi = 0; pi < sdPacks.length; pi++) {
            VirtualPackV2 p = sdPacks[pi];
            String tag = pi == 0 ? "1.21.1" : "26.1.2";
            check(p.getResource(true, "mekanism", "advancement/root.json") == null, tag + " mekanism:root deferred");
            check(p.getResource(true, "mekanism", "advancement/materials.json") == null, tag + " mekanism:materials cascade-deferred");
            check(p.getResource(true, "mekanism", "advancement/sawmill.json") == null, tag + " mekanism:sawmill cascade-deferred");
            check(p.getResource(true, "mekanismgenerators", "advancement/heat_generator.json") == null, tag + " cross-ns heat_generator cascade-deferred");
            check(p.getResource(true, "mekanismgenerators", "advancement/solar_generator.json") == null, tag + " cross-ns solar_generator cascade-deferred");
            check(!p.resourceExists(true, "mekanism", "advancement/sawmill.json"), tag + " sawmill resourceExists false");
            check(!p.getNamespaces(true).contains("mekanism"), tag + " empty deferred mekanism namespace removed");
            check(!p.getNamespaces(true).contains("mekanismgenerators"), tag + " empty deferred mekanismgenerators namespace removed");
            checkStr(aMekSaw, p.getRaw("data/mekanism/advancement/sawmill.json"), tag + " getRaw keeps cascade-deferred sawmill");
            checkStr(aMcChild, p.getResource(true, "minecraft", "advancement/mc_child.json"), tag + " minecraft namespace advancement never deferred");
            checkStr(aExtParent, p.getResource(true, "mymod", "advancement/ext_parent.json"), tag + " advancement with non-deferred parent kept");
        }
        checkEq(7, sd21.deferredServerDataCount(), "1.21.1 deferred = 2 recipes + 5 cascaded advancements");

        // --- 2 & 3. 1.7.10 classpath ClassLoader cache isolation, URL root pinning, and 4 MiB cap ---
        Path base = Files.createTempDirectory("vp2-mc17-v22-");
        ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
        try {
            Path rootA = base.resolve("rootA");
            Path rootB = base.resolve("rootB");
            Path rootCap = base.resolve("rootCap");
            Path rootEmpty = base.resolve("rootEmpty");
            Files.createDirectories(rootA.resolve("assets/minecraft/textures/items"));
            Files.createDirectories(rootA.resolve("assets/minecraft/textures/blocks"));
            Files.createDirectories(rootB.resolve("assets/minecraft/textures/items"));
            Files.createDirectories(rootB.resolve("assets/minecraft/textures/blocks"));
            Files.createDirectories(rootCap.resolve("assets/minecraft/textures/items"));
            Files.createDirectories(rootCap.resolve("assets/minecraft/textures/blocks"));
            Files.createDirectories(rootEmpty);

            Files.write(rootA.resolve("assets/minecraft/textures/items/bucket_empty.png"), "bucket-A".getBytes(StandardCharsets.UTF_8));
            Files.write(rootB.resolve("assets/minecraft/textures/items/bucket_empty.png"), "bucket-B".getBytes(StandardCharsets.UTF_8));
            // PNG only in rootA, mcmeta only in rootB -> must NOT mix!
            Files.write(rootA.resolve("assets/minecraft/textures/blocks/water_still.png"), "water-A".getBytes(StandardCharsets.UTF_8));
            Files.write(rootB.resolve("assets/minecraft/textures/blocks/water_still.png.mcmeta"), "water-meta-B".getBytes(StandardCharsets.UTF_8));
            // PNG only in rootB, mcmeta in BOTH rootA and rootB -> must pick rootB's mcmeta!
            Files.write(rootA.resolve("assets/minecraft/textures/blocks/fire_layer_0.png.mcmeta"), "fire-meta-A".getBytes(StandardCharsets.UTF_8));
            Files.write(rootB.resolve("assets/minecraft/textures/blocks/fire_layer_0.png"), "fire-B".getBytes(StandardCharsets.UTF_8));
            Files.write(rootB.resolve("assets/minecraft/textures/blocks/fire_layer_0.png.mcmeta"), "fire-meta-B".getBytes(StandardCharsets.UTF_8));

            // 4 MiB boundary files.
            int fourMiB = 4 * 1024 * 1024;
            byte[] exact4M = new byte[fourMiB];
            exact4M[0] = 0x55;
            exact4M[fourMiB - 1] = 0x2A;
            byte[] over4M = new byte[fourMiB + 1];
            over4M[0] = 0x11;
            Files.write(rootCap.resolve("assets/minecraft/textures/blocks/soul_sand.png"), exact4M);
            Files.write(rootCap.resolve("assets/minecraft/textures/items/stick.png"), over4M);
            Files.write(rootCap.resolve("assets/minecraft/textures/items/stick.png.mcmeta"), "small-meta".getBytes(StandardCharsets.UTF_8));
            Files.write(rootCap.resolve("assets/minecraft/textures/blocks/fire_layer_0.png"), "tiny-fire".getBytes(StandardCharsets.UTF_8));
            Files.write(rootCap.resolve("assets/minecraft/textures/blocks/fire_layer_0.png.mcmeta"), over4M);

            // JAR roots: jarA has water_still.png + fire_layer_0.png + fire_layer_0.png.mcmeta; jarB has water_still.png.mcmeta.
            Path jarA = base.resolve("packA.jar");
            Path jarB = base.resolve("packB.jar");
            Map<String, byte[]> jarAMap = new LinkedHashMap<String, byte[]>();
            jarAMap.put("assets/minecraft/textures/blocks/water_still.png", "jar-water-A".getBytes(StandardCharsets.UTF_8));
            jarAMap.put("assets/minecraft/textures/blocks/fire_layer_0.png", "jar-fire-A".getBytes(StandardCharsets.UTF_8));
            jarAMap.put("assets/minecraft/textures/blocks/fire_layer_0.png.mcmeta", "jar-fire-meta-A".getBytes(StandardCharsets.UTF_8));
            writeZipJar(jarA, jarAMap);
            Map<String, byte[]> jarBMap = new LinkedHashMap<String, byte[]>();
            jarBMap.put("assets/minecraft/textures/blocks/water_still.png.mcmeta", "jar-water-meta-B".getBytes(StandardCharsets.UTF_8));
            writeZipJar(jarB, jarBMap);

            VfsSection cpSlot = buildVfs(
                entry("assets/x/models/block/heavy_water.json", "{\"textures\":{\"particle\":\"minecraft:block/water_still\"}}"),
                entry("assets/x/models/block/cold_fire.json", "{\"textures\":{\"particle\":\"minecraft:block/fire_0\"}}"),
                entry("assets/x/models/item/debug_stick.json", "{\"textures\":{\"layer0\":\"minecraft:item/stick\"}}"),
                entry("assets/x/blockstates/head.json", "{\"variants\":{\"\":{\"model\":\"minecraft:block/skull\"}}}")
            );
            VirtualPackV2 cpVp = new VirtualPackV2(HostAbi.MC_1_7_10);
            cpVp.mountSlot(0, cpSlot.vfs, cpSlot.arena);

            try (java.net.URLClassLoader loaderA = new java.net.URLClassLoader(new java.net.URL[] { rootA.toUri().toURL() }, null);
                 java.net.URLClassLoader loaderB = new java.net.URLClassLoader(new java.net.URL[] { rootB.toUri().toURL() }, null);
                 java.net.URLClassLoader loaderEmpty = new java.net.URLClassLoader(new java.net.URL[] { rootEmpty.toUri().toURL() }, null);
                 java.net.URLClassLoader loaderDual = new java.net.URLClassLoader(
                     new java.net.URL[] { rootA.toUri().toURL(), rootB.toUri().toURL() }, null);
                 java.net.URLClassLoader loaderJars = new java.net.URLClassLoader(
                     new java.net.URL[] { jarA.toUri().toURL(), jarB.toUri().toURL() }, null);
                 java.net.URLClassLoader loaderCap = new java.net.URLClassLoader(new java.net.URL[] { rootCap.toUri().toURL() }, null)) {

                // #2: Positive & negative cache isolation across context loaders in the same snapshot.
                Thread.currentThread().setContextClassLoader(loaderEmpty);
                check(cpVp.getResource(false, "x", "textures/items/oil_bucket.png") == null, "loaderEmpty misses oil_bucket");
                int afterEmptyMiss = cpVp.legacyTextureResolveCount();
                check(cpVp.getResource(false, "x", "textures/items/oil_bucket.png") == null, "loaderEmpty cached miss");
                checkEq(afterEmptyMiss, cpVp.legacyTextureResolveCount(), "loaderEmpty miss hit cache");

                Thread.currentThread().setContextClassLoader(loaderA);
                checkStr("bucket-A", cpVp.getResource(false, "x", "textures/items/oil_bucket.png"), "loaderA does not receive loaderEmpty cached miss");
                int afterAHit = cpVp.legacyTextureResolveCount();
                checkStr("bucket-A", cpVp.getResource(false, "x", "textures/items/oil_bucket.png"), "loaderA cached hit");
                checkEq(afterAHit, cpVp.legacyTextureResolveCount(), "loaderA hit cached");

                Thread.currentThread().setContextClassLoader(loaderB);
                checkStr("bucket-B", cpVp.getResource(false, "x", "textures/items/oil_bucket.png"), "loaderB does not receive loaderA cached bytes");

                Thread.currentThread().setContextClassLoader(loaderEmpty);
                check(cpVp.getResource(false, "x", "textures/items/oil_bucket.png") == null, "loaderEmpty still misses after loaderA/B");

                Thread.currentThread().setContextClassLoader(null);
                check(cpVp.getResource(false, "x", "textures/items/oil_bucket.png") == null, "null TCCL does not receive loaderA/B bytes");

                // #3a: Same-URLClassLoader multi-root isolation (directories).
                Thread.currentThread().setContextClassLoader(loaderDual);
                checkStr("water-A", cpVp.getResource(false, "x", "textures/blocks/heavy_water.png"), "dual-root water PNG from rootA");
                check(cpVp.getResource(false, "x", "textures/blocks/heavy_water.png.mcmeta") == null, "dual-root water mcmeta in rootB rejected");
                check(!cpVp.resourceExists(false, "x", "textures/blocks/heavy_water.png.mcmeta"), "dual-root water mcmeta exists false");
                checkStr("fire-B", cpVp.getResource(false, "x", "textures/blocks/cold_fire.png"), "dual-root fire PNG from rootB");
                checkStr("fire-meta-B", cpVp.getResource(false, "x", "textures/blocks/cold_fire.png.mcmeta"), "dual-root fire mcmeta pinned to rootB (not rootA)");
                check(cpVp.resourceExists(false, "x", "textures/blocks/cold_fire.png.mcmeta"), "dual-root fire mcmeta exists true");

                // #3b: Same-URLClassLoader multi-root isolation (JARs).
                Thread.currentThread().setContextClassLoader(loaderJars);
                checkStr("jar-water-A", cpVp.getResource(false, "x", "textures/blocks/heavy_water.png"), "jar-root water PNG from jarA");
                check(cpVp.getResource(false, "x", "textures/blocks/heavy_water.png.mcmeta") == null, "jar-root water mcmeta in jarB rejected");
                checkStr("jar-fire-A", cpVp.getResource(false, "x", "textures/blocks/cold_fire.png"), "jar-root fire PNG from jarA");
                checkStr("jar-fire-meta-A", cpVp.getResource(false, "x", "textures/blocks/cold_fire.png.mcmeta"), "jar-root fire mcmeta from jarA paired");

                // #3c: 4 MiB cap parity in exists and read.
                Thread.currentThread().setContextClassLoader(loaderCap);
                check(cpVp.resourceExists(false, "x", "textures/blocks/head.png"), "exact 4 MiB PNG exists true");
                byte[] got4M = cpVp.getResource(false, "x", "textures/blocks/head.png");
                check(got4M != null && got4M.length == fourMiB && got4M[0] == 0x55 && got4M[fourMiB - 1] == 0x2A, "exact 4 MiB PNG read intact");
                check(!cpVp.resourceExists(false, "x", "textures/items/debug_stick.png"), "4 MiB + 1 PNG exists false");
                check(cpVp.getResource(false, "x", "textures/items/debug_stick.png") == null, "4 MiB + 1 PNG read null");
                check(!cpVp.resourceExists(false, "x", "textures/items/debug_stick.png.mcmeta"), "oversized PNG mcmeta exists false");
                check(cpVp.getResource(false, "x", "textures/items/debug_stick.png.mcmeta") == null, "oversized PNG mcmeta read null");
                check(cpVp.resourceExists(false, "x", "textures/blocks/cold_fire.png"), "small PNG with oversized mcmeta exists true");
                checkStr("tiny-fire", cpVp.getResource(false, "x", "textures/blocks/cold_fire.png"), "small PNG with oversized mcmeta reads");
                check(!cpVp.resourceExists(false, "x", "textures/blocks/cold_fire.png.mcmeta"), "4 MiB + 1 mcmeta exists false");
                check(cpVp.getResource(false, "x", "textures/blocks/cold_fire.png.mcmeta") == null, "4 MiB + 1 mcmeta read null");

                // #3d: Unknown contentLength (-1) stream exceeding 4 MiB.
                final byte[] streamOver = over4M;
                ClassLoader streamLoader = new ClassLoader(null) {
                    @Override
                    public java.net.URL getResource(String name) {
                        if (!"assets/minecraft/textures/items/stick.png".equals(name)) {
                            return null;
                        }
                        try {
                            return java.net.URL.of(java.net.URI.create("mem://local/root/" + name), new java.net.URLStreamHandler() {
                                @Override
                                protected java.net.URLConnection openConnection(java.net.URL u) {
                                    return new java.net.URLConnection(u) {
                                        @Override public void connect() {}
                                        @Override public long getContentLengthLong() { return -1L; }
                                        @Override public int getContentLength() { return -1; }
                                        @Override public InputStream getInputStream() {
                                            return new java.io.ByteArrayInputStream(streamOver);
                                        }
                                    };
                                }
                            });
                        } catch (java.net.MalformedURLException e) {
                            throw new RuntimeException(e);
                        }
                    }
                };
                Thread.currentThread().setContextClassLoader(streamLoader);
                check(!cpVp.resourceExists(false, "x", "textures/items/debug_stick.png"), "unknown-length 4 MiB + 1 stream exists false");
                check(cpVp.getResource(false, "x", "textures/items/debug_stick.png") == null, "unknown-length 4 MiB + 1 stream read null");
            }
        } finally {
            Thread.currentThread().setContextClassLoader(prevTccl);
            HostSuite.deleteTree(base);
        }
    }

    public static class TestOccProps {
        public boolean canOcclude = true;
        public TestOccProps noOcclusion() {
            this.canOcclude = false;
            return this;
        }
    }

    public static class TestOccBlock {
        public final TestOccProps props;
        public TestOccBlock(TestOccProps props) {
            this.props = props;
        }
    }

    public interface TestWch {}

    public static class TestState {}
    public static class TestPos {}
    public static class TestGetter {}
    public static class TestAccessor {}
    public static class TestLevel {}
    public static class TestServerLevel {}
    public static class TestColCtx {}
    public static class TestShape {}
    public static class TestStateBuilder {}
    public static class TestPlaceCtx {}
    public static class TestFluidState {}
    public static class TestContainer {}
    public static class TestDir {}
    public static class TestPlayer {}
    public static class TestLiving {}
    public static class TestStack {}
    public static class TestHand {}
    public static class TestHit {}
    public static class TestResult {}

    private static void testModelCyclesAndEscapedSkull() {
        String validC = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/c\"}}";

        // 1. painted_block with non-vanilla reference falls through to no_data; reject reciprocal cycle.
        String pbCycA = "{\"loader\":\"enderio:painted_block\",\"reference\":\"demo:stone\",\"no_data\":\"demo:item/pb_cyc_b\"}";
        String pbCycB = "{\"loader\":\"enderio:painted_block\",\"reference\":\"demo:stone\",\"no_data\":\"demo:item/pb_cyc_a\"}";
        String pbVanillaRef = "{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:stone\",\"no_data\":\"demo:item/pb_van_a\"}";
        String pbOvSkip = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/pb_cyc_ov\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String pbCycOv = "{\"loader\":\"enderio:painted_block\",\"reference\":\"demo:stone\",\"no_data\":\"demo:item/pb_ov_skip\"}";
        String pbChainA = "{\"loader\":\"enderio:painted_block\",\"reference\":\"demo:stone\",\"no_data\":\"demo:item/pb_chain_b\"}";
        String pbChainB = "{\"loader\":\"enderio:painted_block\",\"reference\":\"demo:stone\",\"no_data\":\"demo:item/valid_c\"}";
        String pbOvVan = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/pb_van_b\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String pbVanB = "{\"loader\":\"enderio:painted_block\",\"reference\":\"minecraft:stone\",\"no_data\":\"demo:item/pb_ov_van\"}";

        // 2. item/template_skull and builtin/entity fallback effective source during override cycle validation.
        String skOvA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/sk_b\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String skB = "{\"parent\":\"item/template_skull\"}";
        String skBFb = "{\"parent\":\"demo:item/sk_ov_a\"}";
        String beOvA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/be_b\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String beB = "{\"parent\":\"minecraft:builtin/entity\"}";
        String beBFb = "{\"parent\":\"demo:item/be_ov_a\"}";
        String skSelfA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/sk_self\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String skSelf = "{\"parent\":\"minecraft:item/template_skull\"}";
        String skSelfFb = "{\"parent\":\"demo:item/sk_self\"}";

        // 3. Mutual indirect override cycle: A=[X,C], B=[Y,C], X -> B, Y -> A.
        String indA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/ind_x\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String indB = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/ind_y\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String indX = "{\"parent\":\"demo:item/ind_b\",\"textures\":{\"all\":\"demo:block/x\"}}";
        String indY = "{\"parent\":\"demo:item/ind_a\",\"textures\":{\"all\":\"demo:block/y\"}}";

        // 3b. Three-way indirect override cycle: A=[X,C], B=[Y,C], Z=[W,C], X->B, Y->Z, W->A.
        String triA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/tri_x\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String triB = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/tri_y\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String triZ = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/tri_w\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String triX = "{\"parent\":\"demo:item/tri_b\",\"textures\":{\"all\":\"demo:block/x\"}}";
        String triY = "{\"parent\":\"demo:item/tri_z\",\"textures\":{\"all\":\"demo:block/y\"}}";
        String triW = "{\"parent\":\"demo:item/tri_a\",\"textures\":{\"all\":\"demo:block/w\"}}";

        // 3c. Mixed no_data + indirect override cycle: A=[X,C], X->B, B=no_data(Y), Y->A.
        String mixA = "{\"parent\":\"minecraft:item/generated\",\"overrides\":["
            + "{\"predicate\":{\"s\":0},\"model\":\"demo:item/mix_x\"},"
            + "{\"predicate\":{\"s\":1},\"model\":\"demo:item/valid_c\"}]}";
        String mixX = "{\"parent\":\"demo:item/mix_b\",\"textures\":{\"all\":\"demo:block/x\"}}";
        String mixB = "{\"loader\":\"mekanism:data_based\",\"no_data\":\"demo:item/mix_y\"}";
        String mixY = "{\"parent\":\"demo:item/mix_a\",\"textures\":{\"all\":\"demo:block/y\"}}";

        // 5. Escaped JSON slash in minecraft:item\/template_skull on 1.21.1 and 26.1.2.
        String escSkullMc = "{\"parent\":\"minecraft:item\\/template_skull\"}";
        String escSkullBare = "{\"parent\":\"item\\/template_skull\"}";
        String escSkullFb = "{\"parent\":\"minecraft:block/block\",\"textures\":{\"particle\":\"demo:block/head\"}}";

        VfsSection vfs = buildVfs(
            entry("assets/demo/models/item/valid_c.json", validC),
            entry("assets/demo/models/item/pb_cyc_a.json", pbCycA),
            entry("assets/demo/models/item/pb_cyc_b.json", pbCycB),
            entry("assets/demo/models/item/pb_van_a.json", pbVanillaRef),
            entry("assets/demo/models/item/pb_ov_skip.json", pbOvSkip),
            entry("assets/demo/models/item/pb_cyc_ov.json", pbCycOv),
            entry("assets/demo/models/item/pb_chain_a.json", pbChainA),
            entry("assets/demo/models/item/pb_chain_b.json", pbChainB),
            entry("assets/demo/models/item/pb_ov_van.json", pbOvVan),
            entry("assets/demo/models/item/pb_van_b.json", pbVanB),
            entry("assets/demo/models/item/sk_ov_a.json", skOvA),
            entry("assets/demo/models/item/sk_b.json", skB),
            entry("assets/demo/models/marrow_fallback/item/sk_b.json", skBFb),
            entry("assets/demo/models/item/be_ov_a.json", beOvA),
            entry("assets/demo/models/item/be_b.json", beB),
            entry("assets/demo/models/marrow_fallback/item/be_b.json", beBFb),
            entry("assets/demo/models/item/sk_self_a.json", skSelfA),
            entry("assets/demo/models/item/sk_self.json", skSelf),
            entry("assets/demo/models/marrow_fallback/item/sk_self.json", skSelfFb),
            entry("assets/demo/models/item/ind_a.json", indA),
            entry("assets/demo/models/item/ind_b.json", indB),
            entry("assets/demo/models/item/ind_x.json", indX),
            entry("assets/demo/models/item/ind_y.json", indY),
            entry("assets/demo/models/item/tri_a.json", triA),
            entry("assets/demo/models/item/tri_b.json", triB),
            entry("assets/demo/models/item/tri_z.json", triZ),
            entry("assets/demo/models/item/tri_x.json", triX),
            entry("assets/demo/models/item/tri_y.json", triY),
            entry("assets/demo/models/item/tri_w.json", triW),
            entry("assets/demo/models/item/mix_a.json", mixA),
            entry("assets/demo/models/item/mix_x.json", mixX),
            entry("assets/demo/models/item/mix_b.json", mixB),
            entry("assets/demo/models/item/mix_y.json", mixY),
            entry("assets/demo/models/item/esc_skull_mc.json", escSkullMc),
            entry("assets/demo/models/marrow_fallback/item/esc_skull_mc.json", escSkullFb),
            entry("assets/demo/models/item/esc_skull_bare.json", escSkullBare),
            entry("assets/demo/models/marrow_fallback/item/esc_skull_bare.json", escSkullFb),
            entry("assets/demo/models/item/esc_skull_no_fb.json", escSkullMc)
        );

        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp26.mountSlot(0, vfs.vfs, vfs.arena);
        vp21.mountSlot(0, vfs.vfs, vfs.arena);

        // #1 assertions.
        checkStr(pbCycA, vp26.getResource(false, "demo", "models/item/pb_cyc_a.json"),
            "26.1.2 painted_block non-vanilla ref reciprocal no_data cycle A rejected");
        checkStr(pbCycB, vp26.getResource(false, "demo", "models/item/pb_cyc_b.json"),
            "26.1.2 painted_block non-vanilla ref reciprocal no_data cycle B rejected");
        checkStr("{\"parent\":\"demo:item/valid_c\"}", vp26.getResource(false, "demo", "models/item/pb_ov_skip.json"),
            "26.1.2 override skips painted_block non-vanilla ref cyclic no_data");
        checkStr("{\"parent\":\"demo:item/valid_c\"}", vp26.getResource(false, "demo", "models/item/pb_chain_a.json"),
            "26.1.2 painted_block non-vanilla ref acyclic no_data chain resolves to valid_c");
        checkStr(pbCycA, vp21.getResource(false, "demo", "models/item/pb_cyc_a.json"),
            "1.21.1 painted_block untouched");

        // #2 assertions.
        checkStr("{\"parent\":\"demo:item/valid_c\"}", vp26.getResource(false, "demo", "models/item/sk_ov_a.json"),
            "26.1.2 override skips template_skull whose marrow_fallback cycles back to A");
        checkStr("{\"parent\":\"demo:item/valid_c\"}", vp26.getResource(false, "demo", "models/item/be_ov_a.json"),
            "26.1.2 override skips builtin/entity whose marrow_fallback cycles back to A");
        checkStr("{\"parent\":\"demo:item/valid_c\"}", vp26.getResource(false, "demo", "models/item/sk_self_a.json"),
            "26.1.2 override skips template_skull whose marrow_fallback self-cycles");

        // #3 assertions (A then B, and fresh snapshot B then A).
        String aOut = new String(vp26.getResource(false, "demo", "models/item/ind_a.json"), StandardCharsets.UTF_8);
        String bOut = new String(vp26.getResource(false, "demo", "models/item/ind_b.json"), StandardCharsets.UTF_8);
        checkEq("{\"parent\":\"demo:item/ind_x\"}", aOut, "26.1.2 indirect cycle A-first commits ind_a -> ind_x");
        checkEq("{\"parent\":\"demo:item/valid_c\"}", bOut, "26.1.2 indirect cycle A-first breaks via ind_b -> valid_c");
        // Repeated read stays consistent.
        checkStr(aOut, vp26.getResource(false, "demo", "models/item/ind_a.json"), "26.1.2 ind_a stable");
        checkStr(bOut, vp26.getResource(false, "demo", "models/item/ind_b.json"), "26.1.2 ind_b stable");

        // Reverse order on fresh snapshot (B then A).
        vp26.invalidateIndex();
        String bRev = new String(vp26.getResource(false, "demo", "models/item/ind_b.json"), StandardCharsets.UTF_8);
        String aRev = new String(vp26.getResource(false, "demo", "models/item/ind_a.json"), StandardCharsets.UTF_8);
        checkEq("{\"parent\":\"demo:item/ind_y\"}", bRev, "26.1.2 indirect cycle B-first commits ind_b -> ind_y");
        checkEq("{\"parent\":\"demo:item/valid_c\"}", aRev, "26.1.2 indirect cycle B-first breaks via ind_a -> valid_c");

        // Fresh snapshot: ensureIndex() before reads shares committed edges (no cycle emitted).
        vp26.invalidateIndex();
        final Map<String, String> listedInd = new LinkedHashMap<String, String>();
        vp26.listResources(false, "demo", "models/item", new BiConsumer<String, byte[]>() {
            @Override
            public void accept(String rel, byte[] data) {
                listedInd.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq("{\"parent\":\"demo:item/ind_x\"}", listedInd.get("models/item/ind_a.json"),
            "26.1.2 listResources ind_a -> ind_x");
        checkEq("{\"parent\":\"demo:item/valid_c\"}", listedInd.get("models/item/ind_b.json"),
            "26.1.2 listResources ind_b -> valid_c");
        checkStr(listedInd.get("models/item/ind_b.json"), vp26.getResource(false, "demo", "models/item/ind_b.json"),
            "26.1.2 getResource matches listResources committed edge for ind_b");

        // 3-way indirect cycle: at least one breaks to valid_c.
        String tA = new String(vp26.getResource(false, "demo", "models/item/tri_a.json"), StandardCharsets.UTF_8);
        String tB = new String(vp26.getResource(false, "demo", "models/item/tri_b.json"), StandardCharsets.UTF_8);
        String tZ = new String(vp26.getResource(false, "demo", "models/item/tri_z.json"), StandardCharsets.UTF_8);
        checkEq("{\"parent\":\"demo:item/tri_x\"}", tA, "26.1.2 3-way indirect tri_a -> tri_x");
        checkEq("{\"parent\":\"demo:item/tri_y\"}", tB, "26.1.2 3-way indirect tri_b -> tri_y");
        checkEq("{\"parent\":\"demo:item/valid_c\"}", tZ, "26.1.2 3-way indirect tri_z -> valid_c");

        // Mixed no_data + indirect override cycle (both orders).
        checkStr("{\"parent\":\"demo:item/mix_y\"}", vp26.getResource(false, "demo", "models/item/mix_b.json"),
            "26.1.2 mixed no_data B-first commits mix_b -> mix_y");
        checkStr("{\"parent\":\"demo:item/valid_c\"}", vp26.getResource(false, "demo", "models/item/mix_a.json"),
            "26.1.2 mixed no_data B-first breaks via mix_a -> valid_c");
        vp26.invalidateIndex();
        checkStr("{\"parent\":\"demo:item/valid_c\"}", vp26.getResource(false, "demo", "models/item/mix_a.json"),
            "26.1.2 mixed no_data A-first chooses mix_a -> valid_c");
        checkStr("{\"parent\":\"demo:item/mix_y\"}", vp26.getResource(false, "demo", "models/item/mix_b.json"),
            "26.1.2 mixed no_data A-first allows mix_b -> mix_y");

        // #5 assertions.
        checkStr(escSkullFb, vp21.getResource(false, "demo", "models/item/esc_skull_mc.json"),
            "1.21.1 escaped minecraft:item\\/template_skull uses marrow_fallback");
        checkStr(escSkullFb, vp21.getResource(false, "demo", "models/item/esc_skull_bare.json"),
            "1.21.1 escaped item\\/template_skull uses marrow_fallback");
        checkStr(escSkullFb, vp26.getResource(false, "demo", "models/item/esc_skull_mc.json"),
            "26.1.2 escaped minecraft:item\\/template_skull uses marrow_fallback");
        checkStr(escSkullMc, vp21.getResource(false, "demo", "models/item/esc_skull_no_fb.json"),
            "1.21.1 escaped template_skull without fallback untouched");
        checkStr(escSkullMc, vp21.getRaw("assets/demo/models/item/esc_skull_mc.json"),
            "getRaw preserves original escaped template_skull bytes");
    }


    private static void testChunkIngestHeaderAndLayout(NativeBackend backend) {
        checkEq(0L, ChunkIngestBridge.RING_OFF_HEAD, "RING_OFF_HEAD");
        checkEq(64L, ChunkIngestBridge.RING_OFF_TAIL, "RING_OFF_TAIL");
        checkEq(128L, ChunkIngestBridge.RING_OFF_CAP, "RING_OFF_CAP");
        checkEq(136L, ChunkIngestBridge.RING_OFF_DROPPED, "RING_OFF_DROPPED");
        checkEq(192L, ChunkIngestBridge.RING_HEADER_BYTES, "RING_HEADER_BYTES");
        checkEq(8L * 1024L * 1024L, ChunkIngestBridge.DEFAULT_RING_CAPACITY, "8 MiB ring capacity");
        checkEq(192L + 8L * 1024L * 1024L, ChunkIngestBridge.DEFAULT_RING_TOTAL_BYTES, "total ring bytes");
        checkEq(32, ChunkIngestBridge.RECORD_HEADER_BYTES, "RECORD_HEADER_BYTES");
        checkEq(0xFFFFFFFF, ChunkIngestBridge.WRAP_MARKER, "WRAP_MARKER");
        checkEq(0x0008, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, "FLAG_LEGACY_HAS_MSB");
        checkEq(0xFFFF, ChunkIngestBridge.VALID_FLAGS_MASK, "VALID_FLAGS_MASK");
        checkEq(1 << 13, ChunkIngestBridge.FLAG_REASON_LIGHT_ONLY, "FLAG_REASON_LIGHT_ONLY");
        checkEq(1 << 14, ChunkIngestBridge.FLAG_REASON_BIOME_ONLY, "FLAG_REASON_BIOME_ONLY");
        checkEq(1 << 15, ChunkIngestBridge.FLAG_COLUMN_END, "FLAG_COLUMN_END");
        checkEq(4, ChunkIngestBridge.OP_UNIFORM_U32, "OP_UNIFORM_U32");
        checkEq(5, ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, "OP_INDIRECT_PALETTED_U32");
        checkEq(9, ChunkIngestBridge.MIN_DIRECT_BPE, "MIN_DIRECT_BPE");
        checkEq(32, ChunkIngestBridge.MAX_DIRECT_BPE, "MAX_DIRECT_BPE");
        checkEq(2048, ChunkIngestBridge.MAX_DIRECT_LONG_COUNT, "MAX_DIRECT_LONG_COUNT");
        checkEq(20768, ChunkIngestBridge.MAX_RECORD_BYTES, "MAX_RECORD_BYTES");
        checkEq(40, ChunkIngestBridge.computeRecordBytes(ChunkIngestBridge.OP_UNIFORM_U32, 1, 0, 0), "uniform u32 bytes");
        checkEq(32 + 24 + 2048, ChunkIngestBridge.computeRecordBytes(ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, 5, 256, 0), "indirect u32 odd pal bytes");
        checkEq(4096, ChunkIngestBridge.LEGACY_LSB_BYTES, "LEGACY_LSB_BYTES");
        checkEq(2048, ChunkIngestBridge.LEGACY_MSB_BYTES, "LEGACY_MSB_BYTES");
        checkEq(2048, ChunkIngestBridge.LEGACY_META_BYTES, "LEGACY_META_BYTES");
        checkEq(6176, ChunkIngestBridge.computeRecordBytes(ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, 0, 0), "legacy record bytes no MSB");
        checkEq(8224, ChunkIngestBridge.computeRecordBytes(ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, 0, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB), "legacy record bytes with MSB");

        // Verify exact byte-level layout for an odd paletteLen (3) with sky, block, and biomes.
        OffHeapRegion ring = backend.allocAligned(ChunkIngestBridge.totalBytesForCapacity(16384L), HostAbi.ALIGNMENT);
        ring.fillZero(0L, ring.byteSize());
        // Poison data region with 0xAA to prove palette padding bytes are explicitly zeroed.
        byte[] poison = new byte[16384];
        Arrays.fill(poison, (byte) 0xAA);
        ring.putBytes(ChunkIngestBridge.RING_HEADER_BYTES, poison, 0, poison.length);
        ChunkIngestBridge.initRing(ring, 16384L);

        checkEq(16384L, ChunkIngestBridge.capacity(ring), "init cap");
        checkEq(0L, ChunkIngestBridge.head(ring), "init head");
        checkEq(0L, ChunkIngestBridge.tail(ring), "init tail");
        checkEq(0L, ChunkIngestBridge.dropped(ring), "init dropped");
        check(ChunkIngestBridge.isEmpty(ring), "init empty");

        short[] pal = new short[] { 0, 123, (short) 0xBEEF };
        long[] longs = new long[256];
        for (int i = 0; i < longs.length; i++) {
            longs[i] = 0x1122334455667700L + i;
        }
        byte[] sky = patternBytes(2048, 0x31);
        byte[] block = patternBytes(2048, 0xA7);
        int[] biomes = new int[64];
        for (int i = 0; i < 64; i++) {
            biomes[i] = 0x80000100 + i;
        }

        int flags = ChunkIngestBridge.packFlags(true, true, true, 12, 5, true);
        checkEq(
            (1 << 0) | (1 << 1) | (1 << 2) | (12 << 4) | (5 << 8) | (1 << 12),
            flags,
            "packFlags exact bitmask"
        );
        int expectedTotal = 32 + 8 + (256 * 8) + 2048 + 2048 + 256;
        checkEq(expectedTotal, ChunkIngestBridge.computeRecordBytes(3, 256, flags), "computeRecordBytes");

        boolean ok = ChunkIngestBridge.writeSection(
            ring,
            ChunkIngestBridge.OP_INDIRECT_PALETTED,
            4,
            flags,
            -1,
            -12,
            3,
            45,
            0x9ABCDEF0,
            pal,
            longs,
            sky,
            block,
            biomes
        );
        check(ok, "writeSection ok");
        checkEq(expectedTotal, ChunkIngestBridge.head(ring), "head advanced by exact total_bytes");
        checkEq(expectedTotal, ChunkIngestBridge.usedBytes(ring), "usedBytes");

        long b = ChunkIngestBridge.RING_HEADER_BYTES;
        checkEq(expectedTotal, ring.getInt(b + 0x00L), "wire 0x00 total_bytes");
        checkEq(ChunkIngestBridge.OP_INDIRECT_PALETTED, ring.getByte(b + 0x04L) & 0xFF, "wire 0x04 op_mode");
        checkEq(4, ring.getByte(b + 0x05L) & 0xFF, "wire 0x05 bpe");
        checkEq(flags, ring.getShort(b + 0x06L) & 0xFFFF, "wire 0x06 flags");
        checkEq(-1, ring.getInt(b + 0x08L), "wire 0x08 dim");
        checkEq(-12, ring.getInt(b + 0x0CL), "wire 0x0C sx");
        checkEq(3, ring.getInt(b + 0x10L), "wire 0x10 sy");
        checkEq(45, ring.getInt(b + 0x14L), "wire 0x14 sz");
        checkEq(3, ring.getShort(b + 0x18L) & 0xFFFF, "wire 0x18 palette_len");
        checkEq(256, ring.getShort(b + 0x1AL) & 0xFFFF, "wire 0x1A long_count");
        checkEq(0x9ABCDEF0, ring.getInt(b + 0x1CL), "wire 0x1C generation");

        // Palette at 0x20 (3 x u16 + 2 zero pad bytes = 8 B).
        checkEq(0, ring.getShort(b + 0x20L) & 0xFFFF, "wire palette[0]");
        checkEq(123, ring.getShort(b + 0x22L) & 0xFFFF, "wire palette[1]");
        checkEq(0xBEEF, ring.getShort(b + 0x24L) & 0xFFFF, "wire palette[2]");
        checkEq(0, ring.getShort(b + 0x26L) & 0xFFFF, "wire palette pad zeroed");

        // Longs at 0x28.
        checkEq(0x1122334455667700L, ring.getLong(b + 0x28L), "wire longs[0]");
        checkEq(0x11223344556677FFL, ring.getLong(b + 0x28L + 255L * 8L), "wire longs[255]");

        // Sky light at 0x28 + 2048, block light at +2048, biomes at +2048.
        long skyOff = b + 0x28L + 2048L;
        long blkOff = skyOff + 2048L;
        long bioOff = blkOff + 2048L;
        checkEq(sky[0] & 0xFF, ring.getByte(skyOff) & 0xFF, "wire sky[0]");
        checkEq(block[0] & 0xFF, ring.getByte(blkOff) & 0xFF, "wire block[0]");
        checkEq(0x80000100, ring.getInt(bioOff), "wire biomes[0]");
        checkEq(0x8000013F, ring.getInt(bioOff + 63L * 4L), "wire biomes[63]");

        ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.readSection(ring);
        check(rec != null, "readSection decoded");
        checkEq(expectedTotal, rec.totalBytes, "rec totalBytes");
        checkEq(12, rec.skyFill(), "rec skyFill");
        checkEq(5, rec.blockFill(), "rec blockFill");
        check(rec.isPlayerEdit() && rec.hasSkyArray() && rec.hasBlockArray() && rec.hasBiomes64(), "rec flags");
        check(Arrays.equals(pal, rec.palette), "rec palette");
        check(Arrays.equals(longs, rec.longs), "rec longs");
        check(Arrays.equals(sky, rec.skyLight), "rec skyLight");
        check(Arrays.equals(block, rec.blockLight), "rec blockLight");
        check(Arrays.equals(biomes, rec.biomes), "rec biomes");
        check(ChunkIngestBridge.readSection(ring) == null, "ring empty after read");
    }

    private static void testChunkIngestRoundTripAllModes(NativeBackend backend) {
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, 65536L);
        ChunkIngestBridge.SectionRecord out = ChunkIngestBridge.SectionRecord.preallocated();
        byte[] sky = patternBytes(2048, 0x55);
        byte[] blk = patternBytes(2048, 0xC3);

        // Verify requiredLongCount and opModeForBpe across all valid bpe values (0..32, matches ingest.blood).
        int[] expectedLongs = {
            0, 64, 128, 196, 256, 342, 410, 456, 512,
            586, 683, 820, 820, 1024, 1024, 1024, 1024,
            1366, 1366, 1366, 1366, 1366,
            2048, 2048, 2048, 2048, 2048, 2048, 2048, 2048, 2048, 2048, 2048
        };
        for (int bpe = 0; bpe <= 32; bpe++) {
            checkEq(expectedLongs[bpe], ChunkIngestBridge.requiredLongCount(bpe), "requiredLongCount bpe=" + bpe);
            int expectedOp = bpe == 0
                ? ChunkIngestBridge.OP_UNIFORM
                : (bpe <= 8 ? ChunkIngestBridge.OP_INDIRECT_PALETTED : ChunkIngestBridge.OP_DIRECT_GLOBAL);
            checkEq(expectedOp, ChunkIngestBridge.opModeForBpe(bpe), "opModeForBpe bpe=" + bpe);
        }

        // bpe = 0 single-valued (palette_len = 1 with unsigned u16 > 32767) and air (palette_len = 1, state 0).
        check(ChunkIngestBridge.writeUniform(ring, 0, 1, 2, 3, 7, false, 0xFEDC, 15, 0, sky, null, null), "writeUniform");
        check(ChunkIngestBridge.readSection(ring, out), "read uniform");
        checkEq(ChunkIngestBridge.OP_UNIFORM, out.opMode, "uniform op");
        checkEq(0, out.bpe, "uniform bpe");
        checkEq(1, out.paletteLen, "uniform palLen");
        checkEq(0xFEDC, out.palette[0] & 0xFFFF, "uniform state u16");
        check(out.hasSkyArray() && !out.hasBlockArray() && !out.hasBiomes64(), "uniform light flags");
        check(Arrays.equals(sky, out.skyLight), "uniform skyLight");

        int emptyAirFlags = ChunkIngestBridge.packFlags(false, false, true, 0, 7, false);
        check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, emptyAirFlags, 0, 4, 5, 6, 8, new short[] { 0 }, null, null, blk, null), "write empty air");
        check(ChunkIngestBridge.readSection(ring, out), "read empty air");
        checkEq(1, out.paletteLen, "empty air palLen");
        checkEq(0, out.palette[0] & 0xFFFF, "empty air state");
        checkEq(0, out.longCount, "empty air longCount");
        check(!out.hasSkyArray() && out.hasBlockArray(), "empty air block-only");
        check(Arrays.equals(blk, out.blockLight), "empty air blockLight");

        // Indirect bpe = 1..8 (including 4 and 8) and odd palette padding sizes (1, 2, 3, 5).
        int[] oddPalSizes = { 1, 2, 3, 5 };
        for (int bpe = 1; bpe <= 8; bpe++) {
            int maxPal = 1 << bpe;
            int palLen = (bpe <= 4) ? Math.min(maxPal, oddPalSizes[bpe - 1]) : maxPal;
            short[] pal = new short[palLen];
            for (int i = 0; i < palLen; i++) {
                pal[i] = (short) ((i * 257 + bpe * 13) & 0xFFFF);
            }
            int lc = ChunkIngestBridge.requiredLongCount(bpe);
            long[] longs = new long[lc];
            for (int i = 0; i < lc; i++) {
                longs[i] = ((long) bpe << 56) ^ ((long) i * 0x9E3779B97F4A7C15L);
            }
            boolean withSky = (bpe & 1) == 0;
            boolean withBlk = (bpe & 2) == 0;
            int flags = ChunkIngestBridge.packFlags(bpe == 4, withSky, withBlk, bpe, 15 - bpe, false);
            check(
                ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, bpe, flags, 0, bpe, -bpe, bpe * 3, 100 + bpe, pal, longs, withSky ? sky : null, withBlk ? blk : null, null),
                "write indirect bpe=" + bpe
            );
            check(ChunkIngestBridge.readSection(ring, out), "read indirect bpe=" + bpe);
            checkEq(bpe, out.bpe, "indirect bpe");
            checkEq(palLen, out.paletteLen, "indirect palLen");
            checkEq(lc, out.longCount, "indirect longCount");
            for (int i = 0; i < palLen; i++) {
                if (out.palette[i] != pal[i]) {
                    throw new AssertionError("palette mismatch at bpe=" + bpe + " i=" + i);
                }
            }
            for (int i = 0; i < lc; i++) {
                if (out.longs[i] != longs[i]) {
                    throw new AssertionError("longs mismatch at bpe=" + bpe + " i=" + i);
                }
            }
        }

        // Wide u32 uniform (OP_UNIFORM_U32) and indirect palette (OP_INDIRECT_PALETTED_U32, odd/even padding).
        int[] wideUniforms = { 65536, 67088, 70000, 131072, Integer.MAX_VALUE, 0xFFFF_FFFE };
        int[] unpacked32 = new int[ChunkIngestBridge.SECTION_VOLUME];
        for (int st : wideUniforms) {
            ChunkIngestBridge.resetRing(ring);
            ring.putInt(ChunkIngestBridge.RING_HEADER_BYTES + 36L, 0xDEADBEEF);
            check(ChunkIngestBridge.writeUniform(ring, 0, 1, 2, 3, 77, true, st, 15, 0, null, null, null), "writeUniform u32 " + st);
            checkEq(40L, ChunkIngestBridge.head(ring), "uniform u32 stays 40 B");
            checkEq(0, ring.getInt(ChunkIngestBridge.RING_HEADER_BYTES + 36L), "uniform u32 zero-pads trailing 4 B");
            check(ChunkIngestBridge.readSection(ring, out), "read uniform u32");
            checkEq(ChunkIngestBridge.OP_UNIFORM_U32, out.opMode, "uniform u32 op");
            check(out.isUniform() && out.hasU32Palette(), "uniform u32 accessors");
            checkEq(st, out.paletteU32[0], "uniform u32 state");
            checkEq(ChunkIngestBridge.SECTION_VOLUME, ChunkIngestBridge.unpackStatesU32(out, unpacked32), "uniform u32 nonAir");
            checkEq(st, unpacked32[4095], "uniform u32 unpacked");
        }
        ChunkIngestBridge.resetRing(ring);
        ring.putInt(ChunkIngestBridge.RING_HEADER_BYTES + 32L + 12L, 0xCAFEBABE);
        int[] pal3 = { 0, 65536, 131072 };
        long[] longs2 = new long[ChunkIngestBridge.requiredLongCount(2)];
        longs2[0] = (1L << 2) | (2L << 4) | (3L << 6); // idx 3 OOB -> 0
        int[] bio64 = new int[ChunkIngestBridge.BIOME_COUNT];
        bio64[63] = 0x12345678;
        int wFlags = ChunkIngestBridge.packFlags(false, true, true, 0, 0, true);
        check(ChunkIngestBridge.writeSectionU32(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, 2, wFlags, 0, -1, 4, 2, 88, pal3, longs2, sky, blk, bio64), "write indirect u32 odd");
        checkEq(0, ring.getInt(ChunkIngestBridge.RING_HEADER_BYTES + 32L + 12L), "indirect u32 odd palette zero-padded");
        check(ChunkIngestBridge.readSection(ring, out), "read indirect u32 odd");
        checkEq(ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, out.opMode, "indirect u32 op");
        check(out.hasU32Palette() && !out.isUniform(), "indirect u32 accessors");
        checkEq(2, ChunkIngestBridge.unpackStatesU32(out, unpacked32), "indirect u32 nonAir");
        checkEq(0, unpacked32[0], "indirect u32 v0");
        checkEq(65536, unpacked32[1], "indirect u32 v1");
        checkEq(131072, unpacked32[2], "indirect u32 v2");
        checkEq(0, unpacked32[3], "indirect u32 oob -> 0");
        checkEq(0x12345678, out.biomes[63], "indirect u32 biome");

        // Direct bpe = 9..32 with sky + block light nibbles (and biomes at bpe = 32 for exact MAX_RECORD_BYTES).
        for (int bpe = 9; bpe <= 32; bpe++) {
            int lc = ChunkIngestBridge.requiredLongCount(bpe);
            long[] longs = new long[lc];
            for (int i = 0; i < lc; i++) {
                longs[i] = 0x7FFF00017FFF0000L ^ ((long) i * 31L) ^ bpe;
            }
            boolean withBio = bpe == 32;
            int flags = ChunkIngestBridge.packFlags(false, true, true, 15, 15, withBio);
            check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, bpe, flags, 1, 9, -2, -9, 200 + bpe, null, longs, sky, blk, withBio ? bio64 : null), "write direct bpe=" + bpe);
            check(ChunkIngestBridge.readSection(ring, out), "read direct bpe=" + bpe);
            checkEq(ChunkIngestBridge.OP_DIRECT_GLOBAL, out.opMode, "direct op");
            checkEq(bpe, out.bpe, "direct bpe");
            checkEq(0, out.paletteLen, "direct palLen");
            checkEq(lc, out.longCount, "direct longCount");
            if (withBio) {
                checkEq(ChunkIngestBridge.MAX_RECORD_BYTES, out.totalBytes, "direct bpe=32 max record bytes");
            }
            for (int i = 0; i < lc; i++) {
                if (out.longs[i] != longs[i]) {
                    throw new AssertionError("direct longs mismatch at bpe=" + bpe + " i=" + i);
                }
            }
        }

        // Legacy 1.7.10 split without MSB (6144 B body) and with MSB (8192 B body), verifying zero-alloc buffer reuse.
        byte[] legLsb = patternBytes(4096, 0x19);
        byte[] legMsb = patternBytes(2048, 0x6B);
        byte[] legMeta = patternBytes(2048, 0xE2);
        int[] legBiomes = new int[64];
        for (int i = 0; i < 64; i++) {
            legBiomes[i] = 0x33000000 | i;
        }
        byte[] preLsb = out.legacyLsb;
        byte[] preMsb = out.legacyMsb;
        byte[] preMeta = out.legacyMeta;

        check(ChunkIngestBridge.writeLegacy1710Section(ring, 0, 1, 0, 1, 300, false, legLsb, null, legMeta, 15, 0, sky, blk, null), "write legacy 1710 no MSB");
        check(ChunkIngestBridge.readSection(ring, out), "read legacy 1710 no MSB");
        checkEq(ChunkIngestBridge.OP_LEGACY_1710_SPLIT, out.opMode, "legacy op");
        checkEq(0, out.bpe, "legacy bpe");
        checkEq(0, out.paletteLen, "legacy palLen");
        checkEq(0, out.longCount, "legacy longCount");
        checkEq(6176 + 2048 + 2048, out.totalBytes, "legacy totalBytes no MSB");
        check(!out.hasLegacyMsb(), "legacy hasLegacyMsb false");
        check(out.legacyLsb == preLsb && out.legacyMsb == preMsb && out.legacyMeta == preMeta, "legacy preallocated buffers reused");
        check(Arrays.equals(legLsb, out.legacyLsb), "legacy lsb");
        check(Arrays.equals(legMeta, out.legacyMeta), "legacy meta");
        check(Arrays.equals(sky, out.skyLight), "legacy sky");
        check(Arrays.equals(blk, out.blockLight), "legacy blk");

        check(ChunkIngestBridge.writeLegacy1710Section(ring, -1, 2, 3, -4, 301, true, legLsb, legMsb, legMeta, 0, 0, sky, blk, legBiomes), "write legacy 1710 with MSB");
        check(ChunkIngestBridge.readSection(ring, out), "read legacy 1710 with MSB");
        checkEq(ChunkIngestBridge.OP_LEGACY_1710_SPLIT, out.opMode, "legacy msb op");
        checkEq(8224 + 2048 + 2048 + 256, out.totalBytes, "legacy totalBytes with MSB");
        check(out.hasLegacyMsb() && out.isPlayerEdit() && out.hasBiomes64(), "legacy msb flags");
        check(out.legacyLsb == preLsb && out.legacyMsb == preMsb && out.legacyMeta == preMeta, "legacy msb buffers reused");
        check(Arrays.equals(legLsb, out.legacyLsb), "legacy msb lsb");
        check(Arrays.equals(legMsb, out.legacyMsb), "legacy msb array");
        check(Arrays.equals(legMeta, out.legacyMeta), "legacy msb meta");
        check(Arrays.equals(legBiomes, out.biomes), "legacy msb biomes");

        // writeSection for LEGACY_1710_SPLIT emits zero-filled canonical 6176 B / 8224 B records.
        check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, 0, 0, 5, 6, 7, 302, null, null, null, null, null), "writeSection legacy zero no MSB");
        ChunkIngestBridge.SectionRecord freshLeg = ChunkIngestBridge.readSection(ring);
        check(freshLeg != null && freshLeg.totalBytes == 6176 && !freshLeg.hasLegacyMsb() && freshLeg.legacyMsb == null, "readSection fresh legacy no MSB");
        check(Arrays.equals(new byte[4096], freshLeg.legacyLsb), "legacy zero lsb");
        check(Arrays.equals(new byte[2048], freshLeg.legacyMeta), "legacy zero meta");

        check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, 0, 5, 6, 8, 303, null, null, null, null, null), "writeSection legacy zero with MSB");
        ChunkIngestBridge.SectionRecord freshLegMsb = ChunkIngestBridge.readSection(ring);
        check(freshLegMsb != null && freshLegMsb.totalBytes == 8224 && freshLegMsb.hasLegacyMsb(), "readSection fresh legacy with MSB");
        check(Arrays.equals(new byte[2048], freshLegMsb.legacyMsb), "legacy zero msb");

        // Unload section and column (32 B each).
        check(ChunkIngestBridge.writeUnloadSection(ring, 0, 10, 2, -5, 401), "write unload section");
        check(ChunkIngestBridge.writeUnloadColumn(ring, -1, 10, -5, 402), "write unload column");
        check(ChunkIngestBridge.readSection(ring, out), "read unload section");
        checkEq(ChunkIngestBridge.OP_UNLOAD_SECTION, out.opMode, "unload section op");
        checkEq(32, out.totalBytes, "unload section bytes");
        checkEq(2, out.sy, "unload section sy");
        check(ChunkIngestBridge.readSection(ring, out), "read unload column");
        checkEq(ChunkIngestBridge.OP_UNLOAD_COLUMN, out.opMode, "unload column op");
        checkEq(32, out.totalBytes, "unload column bytes");
        checkEq(0, out.sy, "unload column sy=0");
        check(ChunkIngestBridge.isEmpty(ring), "empty at end of round-trip");
    }

    private static void testChunkIngestWrapAndOverflow(NativeBackend backend) {
        long cap = 128L;
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, cap);

        // Wrap marker with tailRem = 8, 16, 24, 32 (push 40-byte uniform record so 32 also wraps).
        for (int tailRem : new int[] { 8, 16, 24, 32 }) {
            ChunkIngestBridge.resetRing(ring);
            long pos = cap - tailRem;
            ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, pos);
            ring.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, pos);

            check(ChunkIngestBridge.writeUniform(ring, 0, tailRem, 1, 2, 50 + tailRem, false, 99, 0, 0, null, null, null), "wrap push tailRem=" + tailRem);
            checkEq(ChunkIngestBridge.WRAP_MARKER, ring.getInt(ChunkIngestBridge.RING_HEADER_BYTES + pos), "WRAP_MARKER written at tailRem=" + tailRem);
            checkEq(cap + 40L, ChunkIngestBridge.head(ring), "head after wrap tailRem=" + tailRem);

            ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.readSection(ring);
            check(rec != null, "wrap read tailRem=" + tailRem);
            checkEq(tailRem, rec.sx, "wrap sx tailRem=" + tailRem);
            checkEq(99, rec.palette[0] & 0xFFFF, "wrap state tailRem=" + tailRem);
            checkEq(cap + 40L, ChunkIngestBridge.tail(ring), "tail after wrap tailRem=" + tailRem);
        }

        // Exact fit at end (tailRem == 32, push 32-byte unload): NO wrap marker.
        ChunkIngestBridge.resetRing(ring);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 96L);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, 96L);
        check(ChunkIngestBridge.writeUnloadSection(ring, 0, 7, 8, 9, 11), "exact end fit");
        checkEq(32, ring.getInt(ChunkIngestBridge.RING_HEADER_BYTES + 96L), "no wrap marker on exact fit");
        checkEq(128L, ChunkIngestBridge.head(ring), "head at exact cap");
        ChunkIngestBridge.SectionRecord exact = ChunkIngestBridge.readSection(ring);
        check(exact != null && exact.generation == 11, "exact fit read");

        // Wrap-path overflow must NOT write WRAP_MARKER or mutate head.
        ChunkIngestBridge.resetRing(ring);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, 32L);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 104L); // tailRem = 24, free = 56
        ring.putInt(ChunkIngestBridge.RING_HEADER_BYTES + 104L, 0x12345678);
        // 40-byte record requires advance = 24 + 40 = 64 > free (56).
        check(!ChunkIngestBridge.writeUniform(ring, 0, 1, 2, 3, 1, false, 1, 0, 0, null, null, null), "wrap overflow rejected");
        checkEq(0x12345678, ring.getInt(ChunkIngestBridge.RING_HEADER_BYTES + 104L), "tail sentinel untouched on wrap overflow");
        checkEq(104L, ChunkIngestBridge.head(ring), "head untouched on wrap overflow");
        checkEq(1L, ChunkIngestBridge.dropped(ring), "dropped incremented");

        // 32-byte record requires advance = 24 + 32 = 56 <= free (56): fits!
        check(ChunkIngestBridge.writeUnloadSection(ring, 0, 1, 2, 3, 2), "exact wrap fit");
        checkEq(ChunkIngestBridge.WRAP_MARKER, ring.getInt(ChunkIngestBridge.RING_HEADER_BYTES + 104L), "wrap marker on fit");
        checkEq(160L, ChunkIngestBridge.head(ring), "head at 160 (used == cap)");

        // Oversized record (total_bytes > cap) returns false and increments dropped.
        ChunkIngestBridge.resetRing(ring);
        long[] big = new long[64];
        check(!ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 1, 0, 0, 0, 0, 0, 1, new short[] { 1 }, big, null, null, null), "oversized rejected");
        checkEq(1L, ChunkIngestBridge.dropped(ring), "oversized dropped");
    }

    private static void testChunkIngestValidationAndCorruption(NativeBackend backend) {
        final OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, 16384L);
        final byte[] shortLight = new byte[2047];
        final int[] shortBiomes = new int[63];
        final short[] onePal = new short[] { 0 };
        final byte[] validLsb = new byte[4096];
        final byte[] validMeta = new byte[2048];

        // Validation errors on write.
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.allocateRing(backend, 100L); }
        }, "non-power-of-two capacity");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.requiredLongCount(33); }
        }, "bpe 33 unsupported");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.requiredLongCount(-1); }
        }, "bpe -1 unsupported");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.opModeForBpe(33); }
        }, "opModeForBpe 33 unsupported");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSectionU32(ring, ChunkIngestBridge.OP_UNIFORM_U32, 0, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, 0, 0, 0, 0, 1, new int[] { 65536 }, null, null, null, null); }
        }, "FLAG_LEGACY_HAS_MSB on uniform u32");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSectionU32(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, 4, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, 0, 0, 0, 0, 1, new int[] { 65536 }, new long[256], null, null, null); }
        }, "FLAG_LEGACY_HAS_MSB on indirect u32");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM_U32, 0, 0, 0, 0, 0, 0, 1, onePal, null, null, null, null); }
        }, "short[] writeSection rejects OP_UNIFORM_U32");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSectionU32(ring, ChunkIngestBridge.OP_UNIFORM, 0, 0, 0, 0, 0, 0, 1, new int[] { 65536 }, null, null, null, null); }
        }, "writeSectionU32 rejects >65535 on OP_UNIFORM");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSectionU32(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 1, 0, 0, 0, 0, 0, 1, new int[] { 0, 70000 }, new long[64], null, null, null); }
        }, "writeSectionU32 rejects >65535 on OP_INDIRECT_PALETTED");
        final ChunkIngestBridge.SectionRecord wideRec = ChunkIngestBridge.SectionRecord.preallocated();
        check(ChunkIngestBridge.writeUniform(ring, 0, 0, 0, 0, 1, false, 65536, 0, 0, null, null, null), "write wide for u16 unpack guard");
        check(ChunkIngestBridge.readSection(ring, wideRec), "read wide for u16 unpack guard");
        final short[] sentinel16 = new short[ChunkIngestBridge.SECTION_VOLUME];
        Arrays.fill(sentinel16, (short) 0x5A5A);
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.unpackStates(wideRec, sentinel16); }
        }, "unpackStates short[] rejects >65535");
        checkEq(0x5A5A, sentinel16[0] & 0xFFFF, "unpackStates short[] leaves buffer untouched on overflow");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.packFlags(false, false, false, 16, 0, false); }
        }, "skyFill 16");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, 0, 0, 0, 0, 1, onePal, null, null, null, null); }
        }, "FLAG_LEGACY_HAS_MSB on uniform");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 4, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, 0, 0, 0, 0, 1, onePal, new long[256], null, null, null); }
        }, "FLAG_LEGACY_HAS_MSB on indirect");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 12, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, 0, 0, 0, 0, 1, null, new long[820], null, null, null); }
        }, "FLAG_LEGACY_HAS_MSB on direct");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNLOAD_SECTION, 0, ChunkIngestBridge.FLAG_LEGACY_HAS_MSB, 0, 0, 0, 0, 1, null, null, null, null, null); }
        }, "FLAG_LEGACY_HAS_MSB on unload");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, 1 << 16, 0, 0, 0, 0, 1, onePal, null, null, null, null); }
        }, "out-of-range flag bit 16 on uniform");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNLOAD_SECTION, 0, ChunkIngestBridge.FLAG_REASON_LIGHT_ONLY, 0, 0, 0, 0, 1, null, null, null, null, null); }
        }, "FLAG_REASON_LIGHT_ONLY on unload section");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNLOAD_COLUMN, 0, ChunkIngestBridge.FLAG_COLUMN_END, 0, 0, 0, 0, 1, null, null, null, null, null); }
        }, "FLAG_COLUMN_END on unload column");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, ChunkIngestBridge.FLAG_HAS_SKY_ARRAY, 0, 0, 0, 0, 1, onePal, null, shortLight, null, null); }
        }, "short sky light");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, ChunkIngestBridge.FLAG_HAS_BIOMES_64, 0, 0, 0, 0, 1, onePal, null, null, null, shortBiomes); }
        }, "short biomes");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, 0, 0, 0, 0, 0, 1, null, null, null, null, null); }
        }, "uniform paletteLen == 0 (null)");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, 0, 0, 0, 0, 0, 1, new short[0], null, null, null, null); }
        }, "uniform paletteLen == 0 (empty)");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, 0, 0, 0, 0, 0, 1, new short[] { 1, 2 }, null, null, null, null); }
        }, "uniform paletteLen > 1");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 4, 0, 0, 0, 0, 0, 1, null, new long[256], null, null, null); }
        }, "indirect paletteLen == 0 (null)");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 4, 0, 0, 0, 0, 0, 1, new short[0], new long[256], null, null, null); }
        }, "indirect paletteLen == 0 (empty)");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 15, 0, 0, 0, 0, 0, 1, new short[] { 1 }, new long[1024], null, null, null); }
        }, "direct with non-empty palette");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 12, 0, 0, 0, 0, 0, 1, null, new long[1024], null, null, null); }
        }, "direct bpe 12 wrong longCount");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNLOAD_SECTION, 0, ChunkIngestBridge.FLAG_HAS_SKY_ARRAY, 0, 0, 0, 0, 1, null, null, new byte[2048], null, null); }
        }, "unload with sky light");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 4, 0, 0, 0, 0, 0, 1, new short[17], new long[256], null, null, null); }
        }, "indirect paletteLen > 1<<bpe");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 12, 0, 0, 0, 0, 0, 1, null, new long[768], null, null, null); }
        }, "legacy bpe 12 longCount 768");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, 0, 0, 0, 0, 0, 1, null, new long[768], null, null, null); }
        }, "legacy bpe 0 longCount 768");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, 0, 0, 0, 0, 0, 1, onePal, null, null, null, null); }
        }, "legacy paletteLen 1");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeLegacy1710Section(ring, 0, 0, 0, 0, 1, false, new byte[4095], null, validMeta, 0, 0, null, null, null); }
        }, "writeLegacy1710Section short lsb");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeLegacy1710Section(ring, 0, 0, 0, 0, 1, false, validLsb, new byte[2047], validMeta, 0, 0, null, null, null); }
        }, "writeLegacy1710Section short msb");
        expectIae(new Runnable() {
            @Override public void run() { ChunkIngestBridge.writeLegacy1710Section(ring, 0, 0, 0, 0, 1, false, validLsb, null, new byte[2047], 0, 0, null, null, null); }
        }, "writeLegacy1710Section short meta");

        // Corrupt wrap marker at offset 0 throws IllegalStateException without advancing tail.
        ChunkIngestBridge.resetRing(ring);
        ring.putInt(ChunkIngestBridge.RING_HEADER_BYTES, ChunkIngestBridge.WRAP_MARKER);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 64L);
        expectIse(new Runnable() {
            @Override public void run() { ChunkIngestBridge.readSection(ring); }
        }, "wrap marker at pos 0");
        checkEq(0L, ChunkIngestBridge.tail(ring), "tail unchanged after corrupt wrap marker");

        // Corrupt total_bytes mismatch throws IllegalStateException without advancing tail.
        ChunkIngestBridge.resetRing(ring);
        check(ChunkIngestBridge.writeUnloadSection(ring, 0, 1, 2, 3, 4), "seed valid unload");
        ring.putInt(ChunkIngestBridge.RING_HEADER_BYTES, 40);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 40L);
        expectIse(new Runnable() {
            @Override public void run() { ChunkIngestBridge.readSection(ring); }
        }, "mismatched total_bytes");
        checkEq(0L, ChunkIngestBridge.tail(ring), "tail unchanged after mismatched total_bytes");

        // Legacy record missing its 6144 B body throws IllegalStateException without advancing tail.
        ChunkIngestBridge.resetRing(ring);
        long rBase = ChunkIngestBridge.RING_HEADER_BYTES;
        ring.fillZero(rBase, 32L);
        ring.putInt(rBase + ChunkIngestBridge.REC_OFF_TOTAL_BYTES, 32);
        ring.putByte(rBase + ChunkIngestBridge.REC_OFF_OP_MODE, (byte) ChunkIngestBridge.OP_LEGACY_1710_SPLIT);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 32L);
        expectIse(new Runnable() {
            @Override public void run() { ChunkIngestBridge.readSection(ring); }
        }, "legacy total_bytes missing body");
        checkEq(0L, ChunkIngestBridge.tail(ring), "tail unchanged after short legacy total_bytes");

        // Meta flag bit 13 on OP_UNLOAD_COLUMN rejected on read without advancing tail.
        ChunkIngestBridge.resetRing(ring);
        ring.fillZero(rBase, 32L);
        ring.putInt(rBase + ChunkIngestBridge.REC_OFF_TOTAL_BYTES, 32);
        ring.putByte(rBase + ChunkIngestBridge.REC_OFF_OP_MODE, (byte) ChunkIngestBridge.OP_UNLOAD_COLUMN);
        ring.putShort(rBase + ChunkIngestBridge.REC_OFF_FLAGS, (short) ChunkIngestBridge.FLAG_REASON_LIGHT_ONLY);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 32L);
        expectIse(new Runnable() {
            @Override public void run() { ChunkIngestBridge.readSection(ring); }
        }, "meta flag bit 13 on unload column read");
        checkEq(0L, ChunkIngestBridge.tail(ring), "tail unchanged after forbidden unload meta flag");

        // Uniform record with paletteLen == 0 rejected on read without advancing tail.
        ChunkIngestBridge.resetRing(ring);
        ring.fillZero(rBase, 32L);
        ring.putInt(rBase + ChunkIngestBridge.REC_OFF_TOTAL_BYTES, 32);
        ring.putByte(rBase + ChunkIngestBridge.REC_OFF_OP_MODE, (byte) ChunkIngestBridge.OP_UNIFORM);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 32L);
        expectIse(new Runnable() {
            @Override public void run() { ChunkIngestBridge.readSection(ring); }
        }, "uniform paletteLen 0 on read");
        checkEq(0L, ChunkIngestBridge.tail(ring), "tail unchanged after empty uniform palette");

        // Unaligned cursor throws IllegalStateException.
        ChunkIngestBridge.resetRing(ring);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 12L);
        expectIse(new Runnable() {
            @Override public void run() { ChunkIngestBridge.readSection(ring); }
        }, "unaligned head");
    }

    // --- Test VFS / CLOTIMG1 builders ---

    private static final class RawEntry {
        final byte[] path;
        final byte[] data;
        final long hash;
        final int seq;

        RawEntry(byte[] path, byte[] data, long hash, int seq) {
            this.path = path;
            this.data = data;
            this.hash = hash;
            this.seq = seq;
        }
    }

    private static final class VfsSection {
        final byte[] vfs;
        final byte[] arena;
        final int count;

        VfsSection(byte[] vfs, byte[] arena, int count) {
            this.vfs = vfs;
            this.arena = arena;
            this.count = count;
        }
    }

    private static int nextSeq;

    private static RawEntry entry(String path, String data) {
        byte[] p = path.getBytes(StandardCharsets.UTF_8);
        byte[] d = data.getBytes(StandardCharsets.UTF_8);
        return new RawEntry(p, d, Xxh64.hash(p, 0, p.length, 0L), nextSeq++);
    }

    private static RawEntry entryRaw(byte[] path, byte[] data) {
        return new RawEntry(path, data, Xxh64.hash(path, 0, path.length, 0L), nextSeq++);
    }

    private static RawEntry entryWithHash(String path, String data, long forcedHash) {
        return new RawEntry(
            path.getBytes(StandardCharsets.UTF_8),
            data.getBytes(StandardCharsets.UTF_8),
            forcedHash,
            nextSeq++
        );
    }

    private static VfsSection buildVfs(RawEntry... entries) {
        return buildVfsList(Arrays.asList(entries));
    }

    private static VfsSection buildVfsList(List<RawEntry> entries) {
        int n = entries.size();
        List<RawEntry> sorted = new ArrayList<RawEntry>(entries);
        Collections.sort(sorted, new Comparator<RawEntry>() {
            @Override
            public int compare(RawEntry a, RawEntry b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : Integer.compare(a.seq, b.seq);
            }
        });
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        int[] pathOffs = new int[n];
        long[] dataOffs = new long[n];
        for (int i = 0; i < n; i++) {
            RawEntry e = sorted.get(i);
            pathOffs[i] = arenaOut.size();
            arenaOut.write(e.path, 0, e.path.length);
            dataOffs[i] = arenaOut.size();
            arenaOut.write(e.data, 0, e.data.length);
        }
        pad64(arenaOut);
        byte[] arena = arenaOut.toByteArray();
        byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
        for (int i = 0; i < n; i++) {
            RawEntry e = sorted.get(i);
            HostCoreRuntime.putLe64(vfs, i * 8, e.hash);
            Xxh64.putLe32(vfs, 8 * n + i * 4, pathOffs[i]);
            Xxh64.putLe32(vfs, 12 * n + i * 4, e.path.length);
            HostCoreRuntime.putLe64(vfs, 16 * n + i * 8, dataOffs[i]);
            Xxh64.putLe32(vfs, 24 * n + i * 4, e.data.length);
            Xxh64.putLe32(vfs, 28 * n + i * 4, 0);
        }
        return new VfsSection(vfs, arena, n);
    }

    private static byte[] buildClotImage(byte[] vfs, int vfsCount, byte[] arena) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES];
        out.write(header, 0, header.length);
        int[] offGran = new int[16];
        int[] elems = new int[16];
        long[] lens = new long[16];

        pad64(out);
        offGran[VirtualPackV2.SECT_ASSET_VFS] = out.size() >>> 6;
        elems[VirtualPackV2.SECT_ASSET_VFS] = vfsCount;
        lens[VirtualPackV2.SECT_ASSET_VFS] = vfs.length;
        out.write(vfs, 0, vfs.length);

        pad64(out);
        offGran[VirtualPackV2.SECT_DATA_ARENA] = out.size() >>> 6;
        elems[VirtualPackV2.SECT_DATA_ARENA] = arena.length;
        lens[VirtualPackV2.SECT_DATA_ARENA] = arena.length;
        out.write(arena, 0, arena.length);

        pad64(out);
        byte[] img = out.toByteArray();
        byte[] magic = "CLOTIMG1".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.CLOT_MIN_SECTIONS);
        for (int i = 0; i < 16; i++) {
            int base = HostCoreRuntime.CLOT_HEADER_BYTES + i * 16;
            Xxh64.putLe32(img, base, offGran[i]);
            Xxh64.putLe32(img, base + 4, elems[i]);
            HostCoreRuntime.putLe64(img, base + 8, lens[i]);
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        byte[] digest = h.digest();
        System.arraycopy(digest, 0, img, 32, 32);
        return img;
    }

    private static void pad64(ByteArrayOutputStream out) {
        int rem = out.size() & 63;
        if (rem != 0) {
            byte[] zeros = new byte[64 - rem];
            out.write(zeros, 0, zeros.length);
        }
    }

    private static byte[] patternBytes(int len, int seed) {
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) ((i * 73 + seed) & 0xFF);
        }
        return out;
    }

    private static Set<String> setOf(String... items) {
        return new LinkedHashSet<String>(Arrays.asList(items));
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        checksPassed++;
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        checksPassed++;
    }

    private static void testCrossNamespaceSoundCyclesAndPruning() {
        String alphaRaw = "{\"ping\":{\"sounds\":[{\"name\":\"beta:pong\",\"type\":\"event\"}]}}";
        String betaRaw = "{\"pong\":{\"sounds\":[{\"name\":\"alpha:ping\",\"type\":\"event\"}]}}";
        String extOnlyRaw = "{  \"ext\":{\"sounds\":[{\"name\":\"minecraft:random.pop\",\"type\":\"event\"}]}  }";
        String keep1Raw = "{  \"a\":{\"sounds\":[{\"name\":\"keep2:b\",\"type\":\"event\"}]}  }";
        String dag1Raw = "{  \"top\":{\"sounds\":[{\"name\":\"dag2:l\",\"type\":\"event\"},{\"name\":\"dag3:r\",\"type\":\"event\"}]}  }";
        String dag2Raw = "{  \"l\":{\"sounds\":[{\"name\":\"dag4:leaf\",\"type\":\"event\"}]}  }";
        String dag3Raw = "{  \"r\":{\"sounds\":[{\"name\":\"dag4:leaf\",\"type\":\"event\"}]}  }";
        String dag4Raw = "{  \"leaf\":{\"sounds\":[\"ok\"]}  }";
        String shadWinRaw = "{  \"b\":{\"sounds\":[\"ok\"]}  }";
        String shadRefRaw = "{  \"a\":{\"sounds\":[{\"name\":\"shad:b\",\"type\":\"event\"}]}  }";

        VfsSection slot0 = buildVfs(
            entry("assets/alpha/sounds.json", alphaRaw),
            entry("assets/beta/sounds.json", betaRaw),
            entry("assets/c1/sounds.json", "{\"a\":{\"sounds\":[{\"name\":\"c2:b\",\"type\":\"event\"}]}}"),
            entry("assets/c2/sounds.json", "{\"b\":{\"sounds\":[{\"name\":\"c3:c\",\"type\":\"event\"}]}}"),
            entry("assets/c3/sounds.json", "{\"c\":{\"sounds\":[{\"name\":\"c1:a\",\"type\":\"event\"}]}}"),
            entry("assets/tail/sounds.json", "{\"t\":{\"sounds\":[{\"name\":\"c1:a\",\"type\":\"event\"}]}}"),
            entry("assets/m1/sounds.json", "{\"a\":{\"sounds\":[{\"name\":\"M2:b\",\"type\":\"event\"}]}}"),
            entry("assets/m2/sounds.json", "{\"b\":{\"sounds\":[{\"name\":\"M1:a\",\"type\":\"event\"}]}}"),
            entry("k1:sounds.json", "{\"a\":{\"sounds\":[{\"name\":\"k2:b\",\"type\":\"event\"}]}}"),
            entry("assets/keep1/sounds.json", keep1Raw),
            entry("assets/keep2/sounds.json", "{\"b\":{\"sounds\":[{\"name\":\"keep1:a\",\"type\":\"event\"},\"ok\"]}}"),
            entry("assets/keep2/sounds/ok.ogg", "OggS-k2"),
            entry("assets/keepa/sounds.json", "{\"a\":{\"sounds\":[{\"name\":\"keepb:b\",\"type\":\"event\"},\"ok\"]}}"),
            entry("assets/keepa/sounds/ok.ogg", "OggS-ka"),
            entry("assets/keepb/sounds.json", "{\"b\":{\"sounds\":[{\"name\":\"keepa:a\",\"type\":\"event\"}]}}"),
            entry("assets/ref1/sounds.json", "{\"a\":{\"sounds\":[{\"name\":\"ref2:b\",\"type\":\"event\"}]}}"),
            entry("assets/ref2/sounds.json", "{\"b\":{\"sounds\":[\"missing\"]}}"),
            entry("assets/refp1/sounds.json", "{\"a\":{\"sounds\":[{\"name\":\"refp2:dead\",\"type\":\"event\"},\"ok\"]}}"),
            entry("assets/refp1/sounds/ok.ogg", "OggS-rp1"),
            entry("assets/refp2/sounds.json", "{\"dead\":{\"sounds\":[\"missing\"]}}"),
            entry("assets/ext1/sounds.json", "{\"a\":{\"sounds\":[{\"name\":\"ext2:b\",\"type\":\"event\"},"
                + "{\"name\":\"minecraft:random.pop\",\"type\":\"event\"},"
                + "{\"name\":\"unmounted:chirp\",\"type\":\"event\"}]}}"),
            entry("assets/ext2/sounds.json", "{\"b\":{\"sounds\":[{\"name\":\"ext1:a\",\"type\":\"event\"}]}}"),
            entry("assets/extonly/sounds.json", extOnlyRaw),
            entry("assets/dag1/sounds.json", dag1Raw),
            entry("assets/dag2/sounds.json", dag2Raw),
            entry("assets/dag3/sounds.json", dag3Raw),
            entry("assets/dag4/sounds.json", dag4Raw),
            entry("assets/dag4/sounds/ok.ogg", "OggS-dag4"),
            entry("assets/shad/sounds.json", shadWinRaw),
            entry("assets/shad/sounds/ok.ogg", "OggS-shad"),
            entry("assets/shad2/sounds.json", shadRefRaw)
        );
        VfsSection slot1 = buildVfs(
            entry("assets/k2/sounds.json", "{\"b\":{\"sounds\":[{\"name\":\"k1:a\",\"type\":\"event\"}]}}"),
            entry("assets/shad/sounds.json", "{\"b\":{\"sounds\":[{\"name\":\"shad2:a\",\"type\":\"event\"}]}}")
        );

        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        VirtualPackV2 vp17Rev = new VirtualPackV2(HostAbi.MC_1_7_10);
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp17.mountSlot(0, slot0.vfs, slot0.arena);
        vp17.mountSlot(1, slot1.vfs, slot1.arena);
        vp17Rev.mountSlot(0, slot0.vfs, slot0.arena);
        vp17Rev.mountSlot(1, slot1.vfs, slot1.arena);
        vp21.mountSlot(0, slot0.vfs, slot0.arena);
        vp21.mountSlot(1, slot1.vfs, slot1.arena);
        vp26.mountSlot(0, slot0.vfs, slot0.arena);
        vp26.mountSlot(1, slot1.vfs, slot1.arena);

        checkStr("{}", vp17.getResource(false, "alpha", "sounds.json"), "1.7.10 strips alpha side of cross-ns cycle");
        checkStr("{}", vp17.getResource(false, "beta", "sounds.json"), "1.7.10 strips beta side of cross-ns cycle");
        checkStr("{}", vp17Rev.getResource(false, "beta", "sounds.json"), "querying beta first still strips beta");
        checkStr("{}", vp17Rev.getResource(false, "alpha", "sounds.json"), "querying beta first still strips alpha");
        checkStr(alphaRaw, vp17.getRaw("assets/alpha/sounds.json"), "getRaw keeps alpha untouched");
        checkStr(betaRaw, vp17.getRaw("assets/beta/sounds.json"), "getRaw keeps beta untouched");
        checkStr(alphaRaw, vp21.getResource(false, "alpha", "sounds.json"), "1.21.1 keeps alpha untouched");
        checkStr(betaRaw, vp26.getResource(false, "beta", "sounds.json"), "26.1.2 keeps beta untouched");

        final Map<String, String> listedAlpha = new LinkedHashMap<String, String>();
        vp17.listResources(false, "alpha", "sounds.json", new BiConsumer<String, byte[]>() {
            @Override public void accept(String rel, byte[] data) {
                listedAlpha.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq("{}", listedAlpha.get("sounds.json"), "listResources filters cross-ns sound cycle");

        checkStr("{}", vp17.getResource(false, "c1", "sounds.json"), "3-ns cycle c1 dropped");
        checkStr("{}", vp17.getResource(false, "c2", "sounds.json"), "3-ns cycle c2 dropped");
        checkStr("{}", vp17.getResource(false, "c3", "sounds.json"), "3-ns cycle c3 dropped");
        checkStr("{}", vp17.getResource(false, "tail", "sounds.json"), "incoming tail into 3-ns cycle dropped");

        checkStr("{}", vp17.getResource(false, "m1", "sounds.json"), "mixed-case cross-ns cycle m1 dropped");
        checkStr("{}", vp17.getResource(false, "m2", "sounds.json"), "mixed-case cross-ns cycle m2 dropped");

        checkStr("{}", vp17.getResource(false, "k1", "sounds.json"), "colon-form cross-slot cycle k1 dropped");
        checkStr("{}", vp17.getResource(false, "k2", "sounds.json"), "assets-form cross-slot cycle k2 dropped");

        checkStr(keep1Raw, vp17.getResource(false, "keep1", "sounds.json"), "keep1 preserved when keep2 keeps valid file");
        String keep2Out = new String(vp17.getResource(false, "keep2", "sounds.json"), StandardCharsets.UTF_8);
        check(keep2Out.contains("\"b\"") && keep2Out.contains("\"ok\"") && !keep2Out.contains("keep1:a"),
            "keep2 drops back-edge and retains ok: " + keep2Out);

        String keepaOut = new String(vp17.getResource(false, "keepa", "sounds.json"), StandardCharsets.UTF_8);
        check(keepaOut.contains("\"a\"") && keepaOut.contains("\"ok\"") && !keepaOut.contains("keepb:b"),
            "keepa drops pruned peer keepb:b and retains ok: " + keepaOut);
        checkStr("{}", vp17.getResource(false, "keepb", "sounds.json"), "keepb becomes empty and is dropped");

        checkStr("{}", vp17.getResource(false, "ref1", "sounds.json"), "cross-ns alias to emptied later ns pruned");
        checkStr("{}", vp17.getResource(false, "ref2", "sounds.json"), "emptied target ns dropped");

        String refp1Out = new String(vp17.getResource(false, "refp1", "sounds.json"), StandardCharsets.UTF_8);
        check(refp1Out.contains("\"a\"") && refp1Out.contains("\"ok\"") && !refp1Out.contains("refp2:dead"),
            "refp1 removes dead cross-ns alias and retains ok: " + refp1Out);
        checkStr("{}", vp17.getResource(false, "refp2", "sounds.json"), "refp2 dropped");

        String ext1Out = new String(vp17.getResource(false, "ext1", "sounds.json"), StandardCharsets.UTF_8);
        check(!ext1Out.contains("ext2:b")
            && ext1Out.contains("minecraft:random.pop")
            && ext1Out.contains("unmounted:chirp"),
            "ext1 drops cycle peer while keeping external targets: " + ext1Out);
        checkStr("{}", vp17.getResource(false, "ext2", "sounds.json"), "ext2 dropped");
        checkStr(extOnlyRaw, vp17.getResource(false, "extonly", "sounds.json"), "external-only target kept byte-for-byte");

        checkStr(dag1Raw, vp17.getResource(false, "dag1", "sounds.json"), "cross-ns DAG dag1 preserved");
        checkStr(dag2Raw, vp17.getResource(false, "dag2", "sounds.json"), "cross-ns DAG dag2 preserved");
        checkStr(dag3Raw, vp17.getResource(false, "dag3", "sounds.json"), "cross-ns DAG dag3 preserved");
        checkStr(dag4Raw, vp17.getResource(false, "dag4", "sounds.json"), "cross-ns DAG dag4 preserved");

        checkStr(shadWinRaw, vp17.getResource(false, "shad", "sounds.json"), "winning slot0 shad suppresses slot1 cycle");
        checkStr(shadRefRaw, vp17.getResource(false, "shad2", "sounds.json"), "shad2 preserved when winning shad is acyclic");

        // Unmounting slot0's valid shad exposes slot1's cycling shad on the new snapshot.
        VirtualPackV2 vpShadow = new VirtualPackV2(HostAbi.MC_1_7_10);
        VfsSection shadOnly = buildVfs(entry("assets/shad2/sounds.json", shadRefRaw));
        vpShadow.mountSlot(0, shadOnly.vfs, shadOnly.arena);
        vpShadow.mountSlot(1, slot1.vfs, slot1.arena);
        checkStr("{}", vpShadow.getResource(false, "shad", "sounds.json"), "exposed slot1 shad cycles with shad2");
        checkStr("{}", vpShadow.getResource(false, "shad2", "sounds.json"), "shad2 cycles with exposed slot1 shad");
    }

    private static void testFabricAndQuiltConditionalRecipeDeferral() {
        String fabRecipe = "{"
            + "\"fabric:load_conditions\":[{\"condition\":\"fabric:all_mods_loaded\",\"values\":[\"absent_mod\"]}],"
            + "\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[{\"item\":\"minecraft:stick\"}],"
            + "\"result\":{\"id\":\"minecraft:torch\",\"count\":1}"
            + "}";
        String quiltRecipe = "{"
            + "\"quilt:load_conditions\":[{\"id\":\"quilt:any_mod_loaded\",\"values\":[\"absent_mod\"]}],"
            + "\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[{\"item\":\"minecraft:stick\"}],"
            + "\"result\":{\"id\":\"minecraft:torch\",\"count\":1}"
            + "}";
        String fabPlural = "{"
            + "\"fabric:load_conditions\":[],"
            + "\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[{\"item\":\"minecraft:stick\"}],"
            + "\"result\":{\"id\":\"minecraft:torch\",\"count\":1}"
            + "}";
        String quiltNull = "{"
            + "\"quilt:load_conditions\":null,"
            + "\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[{\"item\":\"minecraft:stick\"}],"
            + "\"result\":{\"id\":\"minecraft:torch\",\"count\":1}"
            + "}";
        String plainRecipe = "{"
            + "\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[{\"item\":\"minecraft:stick\"}],"
            + "\"result\":{\"id\":\"minecraft:torch\",\"count\":1}"
            + "}";
        String nestedCustomData = "{"
            + "\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[{\"item\":\"minecraft:stick\"}],"
            + "\"result\":{\"id\":\"minecraft:torch\",\"count\":1,"
            + "\"components\":{\"minecraft:custom_data\":{\"fabric:load_conditions\":\"opaque\"}}}"
            + "}";

        VfsSection slot0 = buildVfs(
            entry("data/demo/recipe/fab.json", fabRecipe),
            entry("data/demo/recipe/quilt.json", quiltRecipe),
            entry("data/demo/recipes/fab_old.json", fabPlural),
            entry("data/demo/recipe/quilt_null.json", quiltNull),
            entry("data/demo/recipe/plain.json", plainRecipe),
            entry("data/demo/recipe/nested.json", nestedCustomData)
        );
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountSlot(0, slot0.vfs, slot0.arena);

        String[] deferred = { "recipe/fab.json", "recipe/quilt.json", "recipes/fab_old.json", "recipe/quilt_null.json" };
        for (String rel : deferred) {
            check(vp21.getResource(true, "demo", rel) == null, "conditional recipe deferred: " + rel);
            check(!vp21.resourceExists(true, "demo", rel), "conditional recipe hidden from resourceExists: " + rel);
            check(vp21.getRaw("data/demo/" + rel) != null, "conditional recipe preserved in getRaw: " + rel);
        }
        checkStr(fabRecipe, vp21.getRaw("data/demo/recipe/fab.json"), "fabric recipe raw bytes intact");
        checkStr(quiltRecipe, vp21.getRaw("data/demo/recipe/quilt.json"), "quilt recipe raw bytes intact");
        checkStr(plainRecipe, vp21.getResource(true, "demo", "recipe/plain.json"), "plain recipe served");
        checkStr(nestedCustomData, vp21.getResource(true, "demo", "recipe/nested.json"), "nested custom_data key allowed");
        checkEq(4, vp21.deferredServerDataCount(), "4 conditional recipes deferred");

        List<String> paths = vp21.listPaths(true, "demo", "recipe/");
        checkEq(Arrays.asList("recipe/nested.json", "recipe/plain.json"), paths, "listPaths omits deferred recipes");
        final List<String> listed = new ArrayList<String>();
        vp21.listResources(true, "demo", "recipe/", new BiConsumer<String, byte[]>() {
            @Override public void accept(String rel, byte[] data) {
                listed.add(rel);
            }
        });
        checkEq(Arrays.asList("recipe/nested.json", "recipe/plain.json"), listed, "listResources omits deferred recipes");

        check(!VirtualPackV2.isSafeVanillaServerData("data/demo/recipe/fab.json", fabRecipe.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData rejects fabric:load_conditions");
        check(!VirtualPackV2.isSafeVanillaServerData("data/demo/recipe/quilt.json", quiltRecipe.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData rejects quilt:load_conditions");
        check(VirtualPackV2.isSafeVanillaServerData("data/demo/recipe/plain.json", plainRecipe.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData accepts plain recipe");

        // Conditional vanilla (minecraft:) recipe overrides defer only on root load conditions,
        // preserving ordinary custom overrides and keeping raw bytes in getRaw().
        String mcCustomOverride = "{\"type\":\"demo:custom_override\",\"ingredients\":[\"demo:unregistered\"]}";
        VfsSection mcSlot = buildVfs(
            entry("data/minecraft/recipe/fab_override.json", fabRecipe),
            entry("data/minecraft/recipe/quilt_override.json", quiltRecipe),
            entry("data/minecraft/recipes/fab_old_override.json", fabPlural),
            entry("data/minecraft/recipe/plain_override.json", plainRecipe),
            entry("data/minecraft/recipe/custom_override.json", mcCustomOverride),
            entry("data/minecraft/recipe/nested_override.json", nestedCustomData)
        );
        VirtualPackV2 vpMc = new VirtualPackV2(HostAbi.MC_1_21_1);
        vpMc.mountSlot(0, mcSlot.vfs, mcSlot.arena);

        String[] mcDeferred = {
            "recipe/fab_override.json",
            "recipe/quilt_override.json",
            "recipes/fab_old_override.json"
        };
        for (String rel : mcDeferred) {
            check(vpMc.getResource(true, "minecraft", rel) == null, "minecraft conditional recipe deferred: " + rel);
            check(!vpMc.resourceExists(true, "minecraft", rel), "minecraft conditional recipe hidden: " + rel);
            check(vpMc.getRaw("data/minecraft/" + rel) != null, "minecraft conditional recipe kept in getRaw: " + rel);
        }
        checkStr(fabRecipe, vpMc.getRaw("data/minecraft/recipe/fab_override.json"), "minecraft fabric raw bytes intact");
        checkStr(quiltRecipe, vpMc.getRaw("data/minecraft/recipe/quilt_override.json"), "minecraft quilt raw bytes intact");
        checkStr(plainRecipe, vpMc.getResource(true, "minecraft", "recipe/plain_override.json"), "minecraft plain override served");
        checkStr(mcCustomOverride, vpMc.getResource(true, "minecraft", "recipe/custom_override.json"), "minecraft custom override stays exempt");
        checkStr(nestedCustomData, vpMc.getResource(true, "minecraft", "recipe/nested_override.json"), "minecraft nested custom_data allowed");
        checkEq(3, vpMc.deferredServerDataCount(), "3 minecraft conditional recipes deferred");
        checkEq(
            Arrays.asList("recipe/custom_override.json", "recipe/nested_override.json", "recipe/plain_override.json"),
            vpMc.listPaths(true, "minecraft", "recipe/"),
            "minecraft listPaths omits deferred conditional overrides"
        );
        check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/recipe/fab_override.json", fabRecipe.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData rejects minecraft fabric:load_conditions");
        check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/recipe/quilt_override.json", quiltRecipe.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData rejects minecraft quilt:load_conditions");
        check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/recipes/fab_old_override.json", fabPlural.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData rejects minecraft plural fabric:load_conditions");
        check(VirtualPackV2.isSafeVanillaServerData("data/minecraft/recipe/custom_override.json", mcCustomOverride.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData preserves minecraft custom override");
        check(VirtualPackV2.isSafeVanillaServerData("data/minecraft/recipe/nested_override.json", nestedCustomData.getBytes(StandardCharsets.UTF_8)),
            "isSafeVanillaServerData preserves minecraft nested custom_data");
    }

    private static void testLegacy17TextureListingMcmetaIsolation() {
        VfsSection slot0 = buildVfs(
            entry("assets/demo/textures/items/a.png", "s0-a"),
            entry("assets/demo/textures/blocks/b.png", "s0-b"),
            entry("assets/demo/textures/items/both.png", "s0-both-png"),
            entry("assets/demo/textures/items/both.png.mcmeta", "s0-both-meta"),
            entry("assets/demo/textures/items/orphan_s0.png.mcmeta", "s0-orphan-meta"),
            entry("assets/demo/textures/items/flat.png.mcmeta", "stale-plural-meta"),
            entry("assets/demo/textures/item/flat.png", "flat-png"),
            entry("assets/demo/textures/item/flat.png.mcmeta", "flat-meta"),
            entry("assets/demo/textures/items/flat_static.png.mcmeta", "stale-flat-static-meta"),
            entry("assets/demo/textures/item/flat_static.png", "flat-static-png")
        );
        VfsSection slot1 = buildVfs(
            entry("assets/demo/textures/items/a.png", "s1-a"),
            entry("assets/demo/textures/items/a.png.mcmeta", "s1-a-meta"),
            entry("assets/demo/textures/blocks/b.png", "s1-b"),
            entry("assets/demo/textures/blocks/b.png.mcmeta", "s1-b-meta"),
            entry("assets/demo/textures/items/both.png", "s1-both-png"),
            entry("assets/demo/textures/items/both.png.mcmeta", "s1-both-meta"),
            entry("assets/demo/textures/items/s1_anim.png", "s1-anim-png"),
            entry("assets/demo/textures/items/s1_anim.png.mcmeta", "s1-anim-meta"),
            entry("assets/demo/textures/items/orphan_s0.png", "s1-orphan-png"),
            entry("assets/demo/textures/items/ghost.png.mcmeta", "ghost-meta")
        );

        VirtualPackV2 vp17 = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17.mountSlot(0, slot0.vfs, slot0.arena);
        vp17.mountSlot(1, slot1.vfs, slot1.arena);

        final Map<String, String> listed = new LinkedHashMap<String, String>();
        vp17.listResources(false, "demo", "textures/", new BiConsumer<String, byte[]>() {
            @Override public void accept(String rel, byte[] data) {
                listed.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq("s0-a", listed.get("textures/items/a.png"), "1.7.10 listResources emits slot0 a.png");
        check(!listed.containsKey("textures/items/a.png.mcmeta"), "1.7.10 listResources omits slot1 a.png.mcmeta");
        checkEq("s0-b", listed.get("textures/blocks/b.png"), "1.7.10 listResources emits slot0 b.png");
        check(!listed.containsKey("textures/blocks/b.png.mcmeta"), "1.7.10 listResources omits slot1 b.png.mcmeta");
        checkEq("s0-both-meta", listed.get("textures/items/both.png.mcmeta"), "1.7.10 listResources emits slot0 both.png.mcmeta");
        checkEq("s1-anim-meta", listed.get("textures/items/s1_anim.png.mcmeta"), "1.7.10 listResources emits slot1 s1_anim.png.mcmeta");
        checkEq("s1-orphan-png", listed.get("textures/items/orphan_s0.png"), "1.7.10 listResources emits slot1 orphan_s0.png");
        check(!listed.containsKey("textures/items/orphan_s0.png.mcmeta"), "1.7.10 listResources omits slot0 orphan mcmeta");
        check(!listed.containsKey("textures/items/ghost.png.mcmeta"), "1.7.10 listResources omits ghost mcmeta");
        checkEq("flat-meta", listed.get("textures/items/flat.png.mcmeta"), "1.7.10 listResources emits winning singular PNG sidecar");
        check(!listed.containsKey("textures/items/flat_static.png.mcmeta"), "1.7.10 listResources omits orphan plural mcmeta for static singular PNG");

        List<String> paths = vp17.listPaths(false, "demo", "textures/");
        checkEq(new ArrayList<String>(listed.keySet()), paths, "1.7.10 listPaths matches listResources keys");
        check(vp17.listPaths(false, "demo", "textures/items/a.png.mcmeta").isEmpty(),
            "1.7.10 exact listPaths omits orphaned slot1 mcmeta");
        checkEq(Collections.singletonList("textures/items/both.png.mcmeta"),
            vp17.listPaths(false, "demo", "textures/items/both.png.mcmeta"),
            "1.7.10 exact listPaths retains matched slot0 mcmeta");

        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountSlot(0, slot0.vfs, slot0.arena);
        vp21.mountSlot(1, slot1.vfs, slot1.arena);
        check(vp21.listPaths(false, "demo", "textures/items/").contains("textures/items/a.png.mcmeta"),
            "1.21.1 listPaths keeps independent slot1 mcmeta");

        // 1.7.10 listResources must resolve plural PNGs through the same winning-slot target as
        // direct lookup and .png.mcmeta when slot 0 provides the singular texture and slot 1 the plural.
        VfsSection singSlot0 = buildVfs(
            entry("assets/demo/textures/item/gem.png", "s0-gem-png"),
            entry("assets/demo/textures/item/gem.png.mcmeta", "s0-gem-meta"),
            entry("assets/demo/textures/block/ore.png", "s0-ore-png")
        );
        VfsSection plurSlot1 = buildVfs(
            entry("assets/demo/textures/items/gem.png", "s1-gem-png"),
            entry("assets/demo/textures/items/gem.png.mcmeta", "s1-gem-meta"),
            entry("assets/demo/textures/blocks/ore.png", "s1-ore-png"),
            entry("assets/demo/textures/blocks/ore.png.mcmeta", "s1-ore-meta")
        );
        VirtualPackV2 vp17Cross = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17Cross.mountSlot(0, singSlot0.vfs, singSlot0.arena);
        vp17Cross.mountSlot(1, plurSlot1.vfs, plurSlot1.arena);

        checkStr("s0-gem-png", vp17Cross.getResource(false, "demo", "textures/items/gem.png"), "direct plural gem png picks slot0 singular");
        checkStr("s0-gem-meta", vp17Cross.getResource(false, "demo", "textures/items/gem.png.mcmeta"), "direct plural gem meta picks slot0 singular");
        checkStr("s0-ore-png", vp17Cross.getResource(false, "demo", "textures/blocks/ore.png"), "direct plural ore png picks slot0 singular");
        check(vp17Cross.getResource(false, "demo", "textures/blocks/ore.png.mcmeta") == null, "direct plural ore meta omits slot1 sidecar");

        final Map<String, String> crossListed = new LinkedHashMap<String, String>();
        vp17Cross.listResources(false, "demo", "textures/", new BiConsumer<String, byte[]>() {
            @Override public void accept(String rel, byte[] data) {
                crossListed.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq("s0-gem-png", crossListed.get("textures/items/gem.png"), "listResources emits slot0 singular gem png for plural path");
        checkEq("s0-gem-meta", crossListed.get("textures/items/gem.png.mcmeta"), "listResources emits slot0 singular gem meta for plural path");
        checkEq("s0-ore-png", crossListed.get("textures/blocks/ore.png"), "listResources emits slot0 singular ore png for plural path");
        check(!crossListed.containsKey("textures/blocks/ore.png.mcmeta"), "listResources omits slot1 ore meta when slot0 singular is static");
        checkEq(new ArrayList<String>(crossListed.keySet()), vp17Cross.listPaths(false, "demo", "textures/"),
            "1.7.10 cross-slot listPaths matches listResources keys");

        VirtualPackV2 vp21Cross = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21Cross.mountSlot(0, singSlot0.vfs, singSlot0.arena);
        vp21Cross.mountSlot(1, plurSlot1.vfs, plurSlot1.arena);
        final Map<String, String> crossListed21 = new LinkedHashMap<String, String>();
        vp21Cross.listResources(false, "demo", "textures/items/", new BiConsumer<String, byte[]>() {
            @Override public void accept(String rel, byte[] data) {
                crossListed21.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq("s1-gem-png", crossListed21.get("textures/items/gem.png"), "1.21.1 listResources keeps slot1 plural gem png");
        checkEq("s1-gem-meta", crossListed21.get("textures/items/gem.png.mcmeta"), "1.21.1 listResources keeps slot1 plural gem meta");

        // When slot 1 has only the plural PNG (no plural .mcmeta) and slot 0 supplies the
        // winning singular PNG plus .mcmeta, 1.7.10 listings include the plural sidecar key.
        VfsSection singMetaSlot0 = buildVfs(
            entry("assets/demo/textures/item/gem.png", "s0-gem-png"),
            entry("assets/demo/textures/item/gem.png.mcmeta", "s0-gem-meta"),
            entry("assets/demo/textures/block/ore.png", "s0-ore-png"),
            entry("assets/demo/textures/block/ore.png.mcmeta", "s0-ore-meta"),
            entry("assets/demo/textures/item/only_sing.png", "s0-only-png"),
            entry("assets/demo/textures/item/only_sing.png.mcmeta", "s0-only-meta"),
            entry("assets/demo/textures/items/gem_static.png", "s0-static-png"),
            entry("assets/demo/textures/item/gem_static.png", "s0-static-sing-png"),
            entry("assets/demo/textures/item/gem_static.png.mcmeta", "s0-static-sing-meta"),
            entry("demo:textures/item/colon.png", "s0-colon-png"),
            entry("demo:textures/item/colon.png.mcmeta", "s0-colon-meta")
        );
        VfsSection plurOnlySlot1 = buildVfs(
            entry("assets/demo/textures/items/gem.png", "s1-gem-png"),
            entry("assets/demo/textures/blocks/ore.png", "s1-ore-png"),
            entry("assets/demo/textures/items/colon.png", "s1-colon-png")
        );
        VirtualPackV2 vp17Sidecar = new VirtualPackV2(HostAbi.MC_1_7_10);
        vp17Sidecar.mountSlot(0, singMetaSlot0.vfs, singMetaSlot0.arena);
        vp17Sidecar.mountSlot(1, plurOnlySlot1.vfs, plurOnlySlot1.arena);

        final Map<String, String> itemsListed17 = new LinkedHashMap<String, String>();
        vp17Sidecar.listResources(false, "demo", "textures/items/", new BiConsumer<String, byte[]>() {
            @Override public void accept(String rel, byte[] data) {
                itemsListed17.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq("s0-gem-png", itemsListed17.get("textures/items/gem.png"), "1.7.10 plural-only listing emits slot0 gem png");
        checkEq("s0-gem-meta", itemsListed17.get("textures/items/gem.png.mcmeta"), "1.7.10 plural-only listing emits slot0 gem meta");
        checkEq("s0-colon-png", itemsListed17.get("textures/items/colon.png"), "1.7.10 plural-only listing emits slot0 colon png");
        checkEq("s0-colon-meta", itemsListed17.get("textures/items/colon.png.mcmeta"), "1.7.10 plural-only listing emits slot0 colon meta");
        checkEq("s0-static-png", itemsListed17.get("textures/items/gem_static.png"), "1.7.10 plural in slot0 wins over singular");
        check(!itemsListed17.containsKey("textures/items/gem_static.png.mcmeta"), "1.7.10 static plural in slot0 does not expose singular meta");
        check(!itemsListed17.containsKey("textures/items/only_sing.png.mcmeta"), "1.7.10 unindexed singular PNG does not synthesize plural meta");
        checkEq(new ArrayList<String>(itemsListed17.keySet()), vp17Sidecar.listPaths(false, "demo", "textures/items/"),
            "1.7.10 plural-only items listPaths matches listResources keys");
        checkEq(Collections.singletonList("textures/items/gem.png.mcmeta"),
            vp17Sidecar.listPaths(false, "demo", "textures/items/gem.png.mcmeta"),
            "1.7.10 exact listPaths finds winning singular sidecar under plural key");

        final Map<String, String> blocksListed17 = new LinkedHashMap<String, String>();
        vp17Sidecar.listResources(false, "demo", "textures/blocks/", new BiConsumer<String, byte[]>() {
            @Override public void accept(String rel, byte[] data) {
                blocksListed17.put(rel, new String(data, StandardCharsets.UTF_8));
            }
        });
        checkEq("s0-ore-png", blocksListed17.get("textures/blocks/ore.png"), "1.7.10 plural-only listing emits slot0 ore png");
        checkEq("s0-ore-meta", blocksListed17.get("textures/blocks/ore.png.mcmeta"), "1.7.10 plural-only listing emits slot0 ore meta");
        checkEq(new ArrayList<String>(blocksListed17.keySet()), vp17Sidecar.listPaths(false, "demo", "textures/blocks/"),
            "1.7.10 plural-only blocks listPaths matches listResources keys");

        VirtualPackV2 vp17NoFallback = new VirtualPackV2(HostAbi.MC_1_7_10, "test", false);
        vp17NoFallback.mountSlot(0, singMetaSlot0.vfs, singMetaSlot0.arena);
        vp17NoFallback.mountSlot(1, plurOnlySlot1.vfs, plurOnlySlot1.arena);
        check(!vp17NoFallback.listPaths(false, "demo", "textures/items/").contains("textures/items/gem.png.mcmeta"),
            "1.7.10 with legacyPluralFallback disabled does not add plural sidecar");

        VirtualPackV2 vp21Sidecar = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21Sidecar.mountSlot(0, singMetaSlot0.vfs, singMetaSlot0.arena);
        vp21Sidecar.mountSlot(1, plurOnlySlot1.vfs, plurOnlySlot1.arena);
        check(!vp21Sidecar.listPaths(false, "demo", "textures/items/").contains("textures/items/gem.png.mcmeta"),
            "1.21.1 does not add plural sidecar for slot1 plural PNG");
    }

    private static void testMc26ClientItemDefSynthesis() {
        checkEq(104, VirtualPackV2.packFormatForMc(HostAbi.MC_26_4_1), "26.4.1 pack_format");
        VirtualPackV2 vp264Meta = new VirtualPackV2(HostAbi.MC_26_4_1, "Marrow 26.4.1");
        checkStr(
            "{\"pack\":{\"pack_format\":104,\"supported_formats\":{\"min_inclusive\":15,\"max_inclusive\":129},\"min_format\":15,\"max_format\":129,\"description\":\"Marrow 26.4.1\"}}",
            vp264Meta.getPackMcmeta(),
            "26.4.1 canonical pack.mcmeta"
        );

        int[] versions = new int[] { HostAbi.MC_26_1_2, HostAbi.MC_26_4_1 };
        String[] labels = new String[] { "26.1.2", "26.4.1" };
        String explicitCustom = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/custom\",\"tints\":[{\"type\":\"minecraft:constant\",\"value\":42}]}}";
        String explicitColon = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/colon_custom\",\"tints\":[{\"type\":\"minecraft:constant\",\"value\":77}]}}";
        String explicitLater = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/later_explicit\",\"tints\":[{\"type\":\"minecraft:constant\",\"value\":99}]}}";
        String explicitOverride = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/wand\",\"tints\":[{\"type\":\"minecraft:constant\",\"value\":123}]}}";

        VfsSection slot0Vfs = buildVfs(
            entry("assets/vat/models/item/wand.json", "{\"parent\":\"minecraft:item/handheld\"}"),
            entry("assets/vat/models/item/sub/orb.json", "{\"parent\":\"minecraft:item/generated\"}"),
            entry("vat:models/item/colon_model.json", "{\"parent\":\"minecraft:item/generated\"}"),
            entry("assets/vat/models/item/custom.json", "{\"parent\":\"minecraft:item/generated\"}"),
            entry("assets/vat/items/custom.json", explicitCustom),
            entry("assets/vat/models/item/colon_custom.json", "{\"parent\":\"minecraft:item/generated\"}"),
            entry("vat:items/colon_custom.json", explicitColon),
            entry("assets/vat/models/item/later_explicit.json", "{\"parent\":\"minecraft:item/generated\"}"),
            entry("assets/vat/models/item/both.json", "{\"parent\":\"minecraft:item/generated\"}"),
            entry("assets/vat/models/block/both.json", "{\"parent\":\"minecraft:block/cube_all\"}"),
            entry("assets/vat/models/block/vat.json", "{\"parent\":\"minecraft:block/cube_all\"}"),
            entry("assets/vat/models/block/cross_block.json", "{\"parent\":\"minecraft:block/cube_all\"}"),
            entry("assets/vat/models/block/block_only_no_item.json", "{\"parent\":\"minecraft:block/cube_all\"}"),
            entry("assets/minecraft/models/item/bow.json", "{\"parent\":\"minecraft:item/generated\"}")
        );
        byte[] mcntItemsSlot0 = buildMinimalMcnt("vat:vat", "vat:both", "vat:ghost");
        byte[] clotSlot0 = buildClotImageWithMcnt(slot0Vfs.vfs, slot0Vfs.count, slot0Vfs.arena, mcntItemsSlot0);
        VfsSection slot1Vfs = buildVfs(
            entry("assets/vat/items/later_explicit.json", explicitLater)
        );
        byte[] clotSlot2Cross = buildMcntOnlyClotImage(buildMinimalMcnt("vat:cross_block"));
        byte[] clotSlot3BlockOnly = buildMcntOnlyClotImage(buildMcntWithBlocks("vat:block_only_no_item"));
        VfsSection overrideVfs = buildVfs(entry("assets/vat/items/wand.json", explicitOverride));

        for (int vi = 0; vi < versions.length; vi++) {
            int ver = versions[vi];
            String tag = labels[vi] + " ";
            VirtualPackV2 vp = new VirtualPackV2(ver);
            vp.mountClotImage(0, clotSlot0, true);
            vp.mountSlot(1, slot1Vfs.vfs, slot1Vfs.arena);
            vp.mountClotImage(2, clotSlot2Cross, true);
            vp.mountClotImage(3, clotSlot3BlockOnly, true);

            String wantWand = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/wand\"}}";
            String wantOrb = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/sub/orb\"}}";
            String wantColonModel = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/colon_model\"}}";
            String wantBoth = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:item/both\"}}";
            String wantVatBlock = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:block/vat\"}}";
            String wantCrossBlock = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"vat:block/cross_block\"}}";

            check(vp.resourceExists(false, "vat", "items/wand.json"), tag + "wand exists");
            byte[] wandBytes = vp.getResource(false, "vat", "items/wand.json");
            checkStr(wantWand, wandBytes, tag + "wand synthesized");
            wandBytes[0] = 'X';
            checkStr(wantWand, vp.getResource(false, "vat", "items/wand.json"), tag + "synthesized getResource is defensively copied");
            check(vp.getRaw("assets/vat/items/wand.json") == null, tag + "getRaw stays null for synthesized item def");

            checkStr(wantOrb, vp.getResource(false, "vat", "items/sub/orb.json"), tag + "nested item def synthesized");
            checkStr(wantColonModel, vp.getResource(false, "vat", "items/colon_model.json"), tag + "colon-form model synthesized");
            checkStr(wantBoth, vp.getResource(false, "vat", "items/both.json"), tag + "item model wins over block model");
            check(vp.resourceExists(false, "vat", "items/vat.json"), tag + "MCNT block-item fallback exists");
            checkStr(wantVatBlock, vp.getResource(false, "vat", "items/vat.json"), tag + "MCNT block-item fallback points to block model");
            checkStr(wantCrossBlock, vp.getResource(false, "vat", "items/cross_block.json"), tag + "cross-slot MCNT block-item fallback");

            checkStr(explicitCustom, vp.getResource(false, "vat", "items/custom.json"), tag + "explicit assets/ item def wins");
            checkStr(explicitColon, vp.getResource(false, "vat", "items/colon_custom.json"), tag + "explicit colon item def wins");
            checkStr(explicitLater, vp.getResource(false, "vat", "items/later_explicit.json"), tag + "explicit lower-slot item def beats synthesis");

            check(!vp.resourceExists(false, "vat", "items/ghost.json"), tag + "MCNT item without model not synthesized");
            check(vp.getResource(false, "vat", "items/ghost.json") == null, tag + "MCNT item without model returns null");
            check(!vp.resourceExists(false, "vat", "items/block_only_no_item.json"), tag + "TBL_BLOCK without TBL_ITEM not synthesized");
            check(!vp.resourceExists(false, "minecraft", "items/bow.json"), tag + "minecraft namespace override not synthesized");

            List<String> expectedPaths = Arrays.asList(
                "items/both.json",
                "items/colon_custom.json",
                "items/colon_model.json",
                "items/cross_block.json",
                "items/custom.json",
                "items/later_explicit.json",
                "items/sub/orb.json",
                "items/vat.json",
                "items/wand.json"
            );
            checkEq(expectedPaths, vp.listPaths(false, "vat", "items/"), tag + "listPaths(items/)");
            checkEq(expectedPaths, vp.listPaths(false, "vat", "items"), tag + "listPaths(items)");

            final Map<String, byte[]> listed = new LinkedHashMap<String, byte[]>();
            vp.listResources(false, "vat", "items", new BiConsumer<String, byte[]>() {
                @Override
                public void accept(String rel, byte[] data) {
                    listed.put(rel, data);
                }
            });
            checkEq(expectedPaths, new ArrayList<String>(listed.keySet()), tag + "listResources(items) keys");
            checkStr(wantWand, listed.get("items/wand.json"), tag + "listResources wand");
            checkStr(wantVatBlock, listed.get("items/vat.json"), tag + "listResources vat block fallback");
            checkStr(explicitCustom, listed.get("items/custom.json"), tag + "listResources explicit custom");
            checkStr(explicitColon, listed.get("items/colon_custom.json"), tag + "listResources explicit colon");
            checkStr(explicitLater, listed.get("items/later_explicit.json"), tag + "listResources explicit later");
            listed.get("items/wand.json")[0] = 'Z';
            checkStr(wantWand, vp.getResource(false, "vat", "items/wand.json"), tag + "listResources defensively copied");

            // Explicit mount overrides previously synthesized wand; unmount restores it.
            vp.mountSlot(4, overrideVfs.vfs, overrideVfs.arena);
            checkStr(explicitOverride, vp.getResource(false, "vat", "items/wand.json"), tag + "mounted override replaces synthesized wand");
            vp.unmountSlot(4);
            checkStr(wantWand, vp.getResource(false, "vat", "items/wand.json"), tag + "unmount restores synthesized wand");
        }

        // 1.21.1 does not synthesize items/*.json.
        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountClotImage(0, clotSlot0, true);
        check(!vp21.resourceExists(false, "vat", "items/wand.json"), "1.21.1 does not synthesize wand");
        check(vp21.getResource(false, "vat", "items/wand.json") == null, "1.21.1 getResource wand null");
        check(!vp21.resourceExists(false, "vat", "items/vat.json"), "1.21.1 does not synthesize block-item fallback");
        checkEq(Arrays.asList("items/colon_custom.json", "items/custom.json"), vp21.listPaths(false, "vat", "items/"), "1.21.1 lists only explicit items");
    }

    private static void testMc26BlockBaseSynthesis() {
        String[] blockIds = {
            "arch:marble",
            "arch:marble_stairs",
            "arch:marble_slab",
            "arch:marble_wall",
            "arch:oak_fence",
            "arch:oak_gate",
            "arch:glass_pane",
            "arch:oak_door",
            "arch:oak_trapdoor",
            "arch:marble_button",
            "arch:marble_plate",
            "arch:marble_pillar",
            "arch:quiet_slab",
        };
        int[] tools = {
            McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE,
            McntDefs.TOOL_AXE, McntDefs.TOOL_AXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_AXE,
            McntDefs.TOOL_AXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE,
            McntDefs.TOOL_PICKAXE,
        };
        int[] layers = {
            0, 0, 0, 0, 0, 0, McntDefs.RENDER_TRANSLUCENT, 0, 0, 0, 0, 0, 0,
        };
        int[][] bases = {
            { 1, McntDefs.BLOCK_BASE_STAIRS, 0, 0 },
            { 2, McntDefs.BLOCK_BASE_SLAB, 0, -1 },
            { 3, McntDefs.BLOCK_BASE_WALL, 0, -1 },
            { 4, McntDefs.BLOCK_BASE_FENCE, 0, -1 },
            { 5, McntDefs.BLOCK_BASE_FENCE_GATE, 0, -1 },
            { 6, McntDefs.BLOCK_BASE_PANE, 0, -1 },
            { 7, McntDefs.BLOCK_BASE_DOOR, 0, -1 },
            { 8, McntDefs.BLOCK_BASE_TRAPDOOR, 0, -1 },
            { 9, McntDefs.BLOCK_BASE_BUTTON, 0, -1 },
            { 10, McntDefs.BLOCK_BASE_PRESSURE_PLATE, 0, -1 },
            { 11, McntDefs.BLOCK_BASE_PILLAR, 0, -1 },
            { 12, McntDefs.BLOCK_BASE_SLAB, McntDefs.BLOCK_BASE_FLAG_NO_DEFAULT_TAGS, -1 },
        };
        // Register items for marble_stairs and oak_fence only (to test item-tag gating).
        int[] itemBlockIdx = { 1, 4 };
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] nOff = new int[blockIds.length];
        int[] nLen = new int[blockIds.length];
        for (int i = 0; i < blockIds.length; i++) {
            byte[] b = blockIds[i].getBytes(StandardCharsets.UTF_8);
            nOff[i] = pool.size();
            nLen[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = blkOff + blockIds.length * McntDefs.STRIDE_BLOCK;
        int poolOff = itemOff + itemBlockIdx.length * ItemDef88.STRIDE;
        int mblbOff = (poolOff + poolBytes.length + 7) & ~7;
        int total = mblbOff + McntDefs.MBLB_HEADER_BYTES + bases.length * McntDefs.STRIDE_BLOCK_BASE;
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 8, McntDefs.MCNT_FLAG_BLOCK_BASES);
        Xxh64.putLe32(mcnt, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int bDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * 16;
        Xxh64.putLe32(mcnt, bDir, blkOff);
        Xxh64.putLe32(mcnt, bDir + 4, blockIds.length);
        Xxh64.putLe32(mcnt, bDir + 8, McntDefs.STRIDE_BLOCK);
        int iDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * 16;
        Xxh64.putLe32(mcnt, iDir, itemOff);
        Xxh64.putLe32(mcnt, iDir + 4, itemBlockIdx.length);
        Xxh64.putLe32(mcnt, iDir + 8, ItemDef88.STRIDE);
        Xxh64.putLe32(mcnt, McntDefs.MCNT_MBLB_DIR_EXT_OFF, mblbOff);
        for (int i = 0; i < blockIds.length; i++) {
            int at = blkOff + i * McntDefs.STRIDE_BLOCK;
            HostCoreRuntime.putLe64(mcnt, at, i + 1L);
            Xxh64.putLe32(mcnt, at + 8, nOff[i]);
            Xxh64.putLe32(mcnt, at + 12, nLen[i]);
            mcnt[at + 26] = (byte) layers[i];
            mcnt[at + 28] = (byte) tools[i];
        }
        for (int i = 0; i < itemBlockIdx.length; i++) {
            int bi = itemBlockIdx[i];
            int at = itemOff + i * ItemDef88.STRIDE;
            HostCoreRuntime.putLe64(mcnt, at, bi + 100L);
            Xxh64.putLe32(mcnt, at + 8, nOff[bi]);
            Xxh64.putLe32(mcnt, at + 12, nLen[bi]);
            mcnt[at + 16] = 64;
        }
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        Xxh64.putLe32(mcnt, mblbOff, McntDefs.MBLB_MAGIC);
        Xxh64.putLe32(mcnt, mblbOff + 4, bases.length);
        Xxh64.putLe32(mcnt, mblbOff + 8, McntDefs.STRIDE_BLOCK_BASE);
        Xxh64.putLe32(mcnt, mblbOff + 12, McntDefs.MBLB_VERSION);
        for (int i = 0; i < bases.length; i++) {
            int rec = mblbOff + McntDefs.MBLB_HEADER_BYTES + i * McntDefs.STRIDE_BLOCK_BASE;
            Xxh64.putLe32(mcnt, rec, bases[i][0]);
            mcnt[rec + 4] = (byte) bases[i][1];
            mcnt[rec + 5] = (byte) bases[i][2];
            if (bases[i][3] >= 0) {
                Xxh64.putLe32(mcnt, rec + 8, nOff[bases[i][3]]);
                Xxh64.putLe32(mcnt, rec + 12, nLen[bases[i][3]]);
            }
        }

        String customSlabBs = "{\"variants\":{\"type=bottom\":{\"model\":\"arch:block/custom\"}}}";
        String customWallsTag = "{\"replace\":false,\"values\":[\"arch:custom_wall\"]}";
        VfsSection vfs = buildVfs(
            entry("assets/arch/textures/block/marble.png", "png"),
            entry("assets/arch/blockstates/marble_slab.json", customSlabBs),
            entry("data/minecraft/tags/block/walls.json", customWallsTag)
        );
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, clot, true);

        // Default tags (including wood vs stone, item-tag gating, opt-out, and merge with mod-supplied tags).
        checkStr("{\"replace\":false,\"values\":[\"arch:marble_stairs\"]}",
            vp.getResource(true, "minecraft", "tags/block/stairs.json"), "block stairs tag");
        checkStr("{\"replace\":false,\"values\":[\"arch:marble_stairs\"]}",
            vp.getResource(true, "minecraft", "tags/item/stairs.json"), "item stairs tag");
        checkStr("{\"replace\":false,\"values\":[\"arch:marble_slab\"]}",
            vp.getResource(true, "minecraft", "tags/block/slabs.json"), "block slabs tag excludes quiet_slab");
        check(!vp.resourceExists(true, "minecraft", "tags/item/slabs.json"), "no item slabs tag without ItemDef");
        checkStr("{\"replace\":false,\"values\":[\"arch:marble_wall\",\"arch:custom_wall\"]}",
            vp.getResource(true, "minecraft", "tags/block/walls.json"), "mod-supplied walls tag merged with synthesized default");
        checkStr("{\"replace\":false,\"values\":[\"arch:oak_fence\"]}",
            vp.getResource(true, "minecraft", "tags/block/wooden_fences.json"), "wooden_fences block tag");
        checkStr("{\"replace\":false,\"values\":[\"arch:oak_fence\"]}",
            vp.getResource(true, "minecraft", "tags/item/wooden_fences.json"), "wooden_fences item tag");
        checkStr("{\"replace\":false,\"values\":[\"arch:marble_button\"]}",
            vp.getResource(true, "minecraft", "tags/block/stone_buttons.json"), "stone_buttons block tag");
        checkStr("{\"replace\":false,\"values\":[\"arch:marble_plate\"]}",
            vp.getResource(true, "minecraft", "tags/block/pressure_plates.json"), "pressure_plates block tag");
        check(!vp.resourceExists(true, "minecraft", "tags/item/pressure_plates.json"), "no item pressure_plates tag in 26.4.1");
        check(vp.getNamespaces(true).contains("minecraft"), "minecraft in server namespaces");
        check(vp.listPaths(true, "minecraft", "tags/block/").contains("tags/block/stairs.json"), "stairs tag listed");

        // Client blockstates, models, and items/*.json for all 11 bases.
        checkStr(customSlabBs, vp.getResource(false, "arch", "blockstates/marble_slab.json"), "mod-supplied blockstate preserved");
        check(vp.resourceExists(false, "arch", "models/block/marble_slab_top.json"), "missing slab_top still synthesized");
        String stairsModel = new String(vp.getResource(false, "arch", "models/block/marble_stairs.json"), StandardCharsets.UTF_8);
        check(stairsModel.contains("\"arch:block/marble\""), "stairs model falls back to of block texture");
        String stairsBs = new String(vp.getResource(false, "arch", "blockstates/marble_stairs.json"), StandardCharsets.UTF_8);
        check(stairsBs.contains("facing=east,half=bottom,shape=inner_left")
            && stairsBs.contains("facing=north,half=top,shape=outer_right"), "stairs blockstate variants");
        checkStr("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"arch:block/marble_wall_inventory\"}}",
            vp.getResource(false, "arch", "items/marble_wall.json"), "wall item def uses _inventory");
        checkStr("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"arch:block/oak_fence_inventory\"}}",
            vp.getResource(false, "arch", "items/oak_fence.json"), "fence item def uses _inventory");
        checkStr("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"arch:block/oak_trapdoor_bottom\"}}",
            vp.getResource(false, "arch", "items/oak_trapdoor.json"), "trapdoor item def uses _bottom");
        checkStr("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"arch:block/marble_button_inventory\"}}",
            vp.getResource(false, "arch", "items/marble_button.json"), "button item def uses _inventory");
        String panePost = new String(vp.getResource(false, "arch", "models/block/glass_pane_post.json"), StandardCharsets.UTF_8);
        check(panePost.contains("\"force_translucent\":true"), "translucent pane uses 26.4.1 force_translucent");
        check(vp.resourceExists(false, "arch", "models/item/glass_pane.json"), "pane item model synthesized");
        check(vp.resourceExists(false, "arch", "models/block/oak_door_top_right_open.json"), "door 8th model synthesized");
        check(vp.resourceExists(false, "arch", "models/item/oak_door.json"), "door item model synthesized");
        check(vp.resourceExists(false, "arch", "blockstates/oak_gate.json"), "fence gate blockstate synthesized");
        check(vp.resourceExists(false, "arch", "blockstates/marble_plate.json"), "pressure plate blockstate synthesized");
        check(vp.resourceExists(false, "arch", "models/block/marble_pillar_horizontal.json"), "pillar horizontal model synthesized");
        check(vp.listPaths(false, "arch", "blockstates/").contains("blockstates/marble_stairs.json"), "synthesized blockstate listed");
    }

    private static void testMc26SignGuiTextureAliasing() {
        String[] strings = {
            "signmod:red_canvas_sign",
            "signmod:red_hanging_canvas_sign",
            "signmod:canvas_red",
        };
        int[][] bases = {
            { 0, McntDefs.BLOCK_BASE_STANDING_SIGN, 0, 0x80, 2 },
            { 1, McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN, 0, 0x80, 2 },
        };
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sOff = new int[strings.length];
        int[] sLen = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            byte[] b = strings[i].getBytes(StandardCharsets.UTF_8);
            sOff[i] = pool.size();
            sLen[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int blockCount = 2;
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = blkOff + blockCount * McntDefs.STRIDE_BLOCK;
        int mblbOff = (poolOff + poolBytes.length + 7) & ~7;
        int total = mblbOff + McntDefs.MBLB_HEADER_BYTES + bases.length * McntDefs.STRIDE_BLOCK_BASE;
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 8, McntDefs.MCNT_FLAG_BLOCK_BASES);
        Xxh64.putLe32(mcnt, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int bDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * 16;
        Xxh64.putLe32(mcnt, bDir, blkOff);
        Xxh64.putLe32(mcnt, bDir + 4, blockCount);
        Xxh64.putLe32(mcnt, bDir + 8, McntDefs.STRIDE_BLOCK);
        Xxh64.putLe32(mcnt, McntDefs.MCNT_MBLB_DIR_EXT_OFF, mblbOff);
        for (int i = 0; i < blockCount; i++) {
            int at = blkOff + i * McntDefs.STRIDE_BLOCK;
            HostCoreRuntime.putLe64(mcnt, at, i + 1L);
            Xxh64.putLe32(mcnt, at + 8, sOff[i]);
            Xxh64.putLe32(mcnt, at + 12, sLen[i]);
            mcnt[at + 28] = (byte) McntDefs.TOOL_AXE;
        }
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        Xxh64.putLe32(mcnt, mblbOff, McntDefs.MBLB_MAGIC);
        Xxh64.putLe32(mcnt, mblbOff + 4, bases.length);
        Xxh64.putLe32(mcnt, mblbOff + 8, McntDefs.STRIDE_BLOCK_BASE);
        Xxh64.putLe32(mcnt, mblbOff + 12, McntDefs.MBLB_VERSION);
        for (int i = 0; i < bases.length; i++) {
            int rec = mblbOff + McntDefs.MBLB_HEADER_BYTES + i * McntDefs.STRIDE_BLOCK_BASE;
            Xxh64.putLe32(mcnt, rec, bases[i][0]);
            mcnt[rec + 4] = (byte) bases[i][1];
            mcnt[rec + 5] = (byte) bases[i][2];
            mcnt[rec + 6] = (byte) bases[i][3];
            Xxh64.putLe32(mcnt, rec + 8, sOff[bases[i][4]]);
            Xxh64.putLe32(mcnt, rec + 12, sLen[bases[i][4]]);
        }

        VfsSection vfs = buildVfs(
            entry("assets/signmod/textures/gui/signs/canvas_red.png", "SIGN_PNG_24X26"),
            entry("assets/signmod/textures/gui/hanging_signs/canvas_red.png", "HANGING_PNG_16X16"),
            entry("assets/signmod/textures/gui/other/canvas_red.png", "OTHER_PNG")
        );
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, clot, true);

        String signAlias = "textures/gui/signs/signmod/canvas_red.png";
        String hangingAlias = "textures/gui/hanging_signs/signmod/canvas_red.png";
        check(vp.getNamespaces(false).contains("minecraft"), "sign GUI alias adds minecraft client namespace");
        check(vp.resourceExists(false, "minecraft", signAlias), "standing sign GUI alias exists");
        checkStr("SIGN_PNG_24X26", vp.getResource(false, "minecraft", signAlias), "standing sign GUI alias bytes");
        check(vp.resourceExists(false, "minecraft", hangingAlias), "hanging sign GUI alias exists");
        checkStr("HANGING_PNG_16X16", vp.getResource(false, "minecraft", hangingAlias), "hanging sign GUI alias bytes");
        check(!vp.resourceExists(false, "minecraft", "textures/gui/other/signmod/canvas_red.png"), "unrelated GUI PNG not aliased");
        check(vp.getResource(false, "minecraft", "textures/gui/signs/.png") == null, "empty sign GUI PNG name rejected");
        check(vp.listPaths(false, "minecraft", "textures/gui/signs/").contains(signAlias), "standing sign GUI alias listed");
        check(vp.listPaths(false, "minecraft", "textures/gui/hanging_signs/").contains(hangingAlias), "hanging sign GUI alias listed");
        Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources(false, "minecraft", "textures/gui/", (p, b) -> listed.put(p, new String(b, StandardCharsets.UTF_8)));
        checkEq("SIGN_PNG_24X26", listed.get(signAlias), "listResources serves standing sign GUI alias");
        checkEq("HANGING_PNG_16X16", listed.get(hangingAlias), "listResources serves hanging sign GUI alias");
        check(!vp.resourceExists(true, "minecraft", signAlias), "sign GUI alias not exposed as server data");
    }

    private static void testMc26ObjectFormModelTextures() {
        String model = "{"
            + "\"textures\":{"
            + "\"particle\":\"drawers:block/oak_side\","
            + "\"overlay\":{\"sprite\":\"drawers:block/status_shade\",\"force_translucent\":true},"
            + "\"alias\":\"#overlay\""
            + "},"
            + "\"elements\":[{"
            + "\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{"
            + "\"north\":{\"texture\":\"#overlay\"},"
            + "\"south\":{\"texture\":\"#alias\"}"
            + "}"
            + "}]"
            + "}";
        String parentModel = "{"
            + "\"textures\":{"
            + "\"particle\":\"drawers:block/oak_side\","
            + "\"trim\":{\"sprite\":\"drawers:block/oak_trim\",\"force_translucent\":true}"
            + "}"
            + "}";
        String childModel = "{"
            + "\"parent\":\"drawers:block/base_drawer\","
            + "\"elements\":[{"
            + "\"from\":[0,0,0],\"to\":[16,16,16],"
            + "\"faces\":{\"north\":{\"texture\":\"#trim\"}}"
            + "}]"
            + "}";
        VfsSection vfs = buildVfs(
            entry("assets/drawers/models/block/drawer.json", model),
            entry("assets/drawers/models/block/base_drawer.json", parentModel),
            entry("assets/drawers/models/block/child_drawer.json", childModel)
        );
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, vfs.vfs, vfs.arena);

        String out = new String(vp.getResource(false, "drawers", "models/block/drawer.json"), StandardCharsets.UTF_8);
        check(out.contains("\"sprite\":\"drawers:block/status_shade\""), "object-form texture sprite preserved: " + out);
        check(out.contains("\"force_translucent\":true"), "object-form force_translucent preserved: " + out);
        check(!out.contains("\"overlay\":\"drawers:block/oak_side\""), "object-form texture not overwritten with particle: " + out);

        String childOut = new String(vp.getResource(false, "drawers", "models/block/child_drawer.json"), StandardCharsets.UTF_8);
        check(!childOut.contains("\"trim\":\"drawers:block/oak_side\""), "inherited object-form texture not overwritten with particle: " + childOut);
    }

    private static void testUnloadedServerDataReasonsAndReport() throws IOException {
        Path tmpDir = Files.createTempDirectory("marrow-vp-unloaded-");
        Path emptyDir = Files.createTempDirectory("marrow-vp-clean-");
        java.io.PrintStream prevOut = System.out;
        try {
            // 1. Clean pack with gameDir set must NOT create .marrow/unloaded-server-data.txt.
            VirtualPackV2 clean = new VirtualPackV2(HostAbi.MC_26_4_1);
            clean.setGameDir(emptyDir);
            VfsSection cleanVfs = buildVfs(
                entry(
                    "data/demo/recipe/ok.json",
                    "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stone\"],\"result\":{\"id\":\"minecraft:cobblestone\",\"count\":1}}"
                )
            );
            clean.mountSlot(0, cleanVfs.vfs, cleanVfs.arena);
            checkEq(0, clean.deferredServerDataCount(), "clean pack has 0 unloaded entries");
            check(clean.unloadedServerData().isEmpty(), "clean pack unloaded map is empty");
            check(!Files.exists(emptyDir.resolve(".marrow").resolve("unloaded-server-data.txt")),
                "clean pack does not write unloaded-server-data.txt");

            // 2. Pack with > MAX_INLINE_UNLOADED_LOG skipped entries logs "not loaded" (bounded) and writes full report.
            List<RawEntry> entries = new ArrayList<RawEntry>();
            entries.add(entry(
                "data/demo/recipe/legacy_item.json",
                "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"#\"],\"key\":{\"#\":{\"item\":\"minecraft:stone\"}},\"result\":{\"id\":\"minecraft:cobblestone\"}}"
            ));
            entries.add(entry(
                "data/demo/recipe/legacy_tag.json",
                "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[{\"tag\":\"minecraft:planks\"}],\"result\":{\"id\":\"minecraft:stick\"}}"
            ));
            entries.add(entry(
                "data/demo/recipe/custom_type.json",
                "{\"type\":\"mekanism:crushing\",\"input\":{\"item\":\"minecraft:stone\"}}"
            ));
            entries.add(entry("data/demo/recipe/broken.json", "{not valid json"));
            entries.add(entry("data/neoforge/data_maps/item/furnace_fuels.json", "{}"));
            for (int i = 0; i < 8; i++) {
                entries.add(entry(
                    "data/demo/recipe/extra_" + i + ".json",
                    "{\"type\":\"demo:custom_" + i + "\"}"
                ));
            }
            VfsSection badVfs = buildVfs(entries.toArray(new RawEntry[0]));

            ByteArrayOutputStream cap = new ByteArrayOutputStream();
            java.io.PrintStream capOut = new java.io.PrintStream(cap, true, StandardCharsets.UTF_8.name());
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            vp.setGameDir(tmpDir);
            vp.mountSlot(0, badVfs.vfs, badVfs.arena);
            Map<String, String> reasons;
            System.setOut(capOut);
            try {
                reasons = vp.unloadedServerData();
            } finally {
                System.setOut(prevOut);
            }
            String log = new String(cap.toByteArray(), StandardCharsets.UTF_8);
            checkEq(13, reasons.size(), "13 unloaded entries recorded");
            check(log.contains("13 SERVER_DATA entries not loaded"), "summary says not loaded");
            check(!log.contains("deferred"), "summary drops misleading deferred wording");
            check(!log.contains("native Marrow hooks"), "summary drops native Marrow hooks wording");
            check(log.contains("... and 3 more not loaded"), "inline log is bounded to MAX_INLINE_UNLOADED_LOG");

            String itemReason = reasons.get("data/demo/recipe/legacy_item.json");
            check(itemReason != null && itemReason.contains("key.#: use \"minecraft:stone\" instead of {\"item\": ...}"),
                "legacy item ingredient reason: " + itemReason);
            String tagReason = reasons.get("data/demo/recipe/legacy_tag.json");
            check(tagReason != null && tagReason.contains("ingredients[0]: use \"#minecraft:planks\" instead of {\"tag\": ...}"),
                "legacy tag ingredient reason: " + tagReason);
            String customReason = reasons.get("data/demo/recipe/custom_type.json");
            check(customReason != null && customReason.contains("unsupported recipe type 'mekanism:crushing'"),
                "custom recipe type reason: " + customReason);
            String brokenReason = reasons.get("data/demo/recipe/broken.json");
            check(brokenReason != null && brokenReason.contains("invalid JSON"),
                "invalid JSON reason: " + brokenReason);
            String loaderReason = reasons.get("data/neoforge/data_maps/item/furnace_fuels.json");
            check(loaderReason != null && loaderReason.contains("loader-only namespace 'neoforge'"),
                "loader namespace reason: " + loaderReason);

            Path report = tmpDir.resolve(".marrow").resolve("unloaded-server-data.txt");
            check(Files.isRegularFile(report), "unloaded-server-data.txt written when gameDir set and N > 0");
            String reportText = new String(Files.readAllBytes(report), StandardCharsets.UTF_8);
            check(reportText.contains("data/demo/recipe/legacy_item.json: key.#: use \"minecraft:stone\" instead of {\"item\": ...}"),
                "report lists legacy_item.json with reason");
            check(reportText.contains("data/demo/recipe/extra_7.json: unsupported recipe type 'demo:custom_7'"),
                "report includes entries beyond inline cap");
            check(reportText.contains("data/neoforge/data_maps/item/furnace_fuels.json: loader-only namespace 'neoforge'"),
                "report includes loader-only entry");

            boolean unmodifiable = false;
            try {
                reasons.put("data/demo/recipe/x.json", "x");
            } catch (UnsupportedOperationException expected) {
                unmodifiable = true;
            }
            check(unmodifiable, "unloadedServerData() map is unmodifiable");
        } finally {
            System.setOut(prevOut);
            deleteTreeQuiet(tmpDir);
            deleteTreeQuiet(emptyDir);
        }
    }

    private static void deleteTreeQuiet(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }
    private static byte[] buildMcntWithBlockStates(String[] blockIds, int[] stateBits) {
        byte[] mcnt = buildMcntWithBlocks(blockIds);
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        for (int i = 0; i < blockIds.length; i++) {
            int rec = blkOff + i * McntDefs.STRIDE_BLOCK;
            int bits = stateBits[i];
            mcnt[rec + 30] = (byte) (bits & 0xFF);
            mcnt[rec + 31] = (byte) ((bits >>> 8) & 0xFF);
        }
        return mcnt;
    }

    private static void testMc264CookingTimeDefaults() {
        String head = "{\"type\":\"minecraft:";
        String body = "\",\"ingredient\":\"minecraft:stone\",\"result\":{\"id\":\"minecraft:glass\"}";
        String timed = head + "smelting" + body + ",\"cookingtime\":40}";
        String crafting = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stone\"],\"result\":{\"id\":\"minecraft:glass\"}}";
        VfsSection vfs = buildVfs(
            entry("data/demo/recipe/smelting.json", head + "smelting" + body + "}"),
            entry("data/demo/recipe/blasting.json", head + "blasting" + body + "}"),
            entry("data/demo/recipe/smoking.json", head + "smoking" + body + "}"),
            entry("data/demo/recipe/campfire.json", head + "campfire_cooking" + body + "}"),
            entry("data/demo/recipe/timed.json", timed),
            entry("data/demo/recipe/crafting.json", crafting)
        );
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, buildMinimalMcnt("demo:item"));

        VirtualPackV2 vp264 = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp264.mountClotImage(0, clot, true);
        checkStr(head + "smelting" + body + ",\"cookingtime\":200}",
            vp264.getResource(true, "demo", "recipe/smelting.json"), "26.4.1 smelting defaults to 200 ticks");
        checkStr(head + "blasting" + body + ",\"cookingtime\":100}",
            vp264.getResource(true, "demo", "recipe/blasting.json"), "26.4.1 blasting defaults to 100 ticks");
        checkStr(head + "smoking" + body + ",\"cookingtime\":100}",
            vp264.getResource(true, "demo", "recipe/smoking.json"), "26.4.1 smoking defaults to 100 ticks");
        checkStr(head + "campfire_cooking" + body + ",\"cookingtime\":100}",
            vp264.getResource(true, "demo", "recipe/campfire.json"), "26.4.1 campfire defaults to 100 ticks");
        checkStr(timed, vp264.getResource(true, "demo", "recipe/timed.json"), "26.4.1 explicit cookingtime kept");
        checkStr(crafting, vp264.getResource(true, "demo", "recipe/crafting.json"), "26.4.1 crafting recipe untouched");
        checkStr(head + "smelting" + body + "}", vp264.getRaw("data/demo/recipe/smelting.json"), "getRaw keeps the original recipe");
        checkEq(0, vp264.deferredServerDataCount(), "26.4.1 keeps every recipe");

        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp26.mountClotImage(0, clot, true);
        checkStr(head + "smelting" + body + "}", vp26.getResource(true, "demo", "recipe/smelting.json"), "26.1.2 recipe untouched");
    }

    private static void testMc264AdvancementNormalizationAndDeferral() {
        String okRecipe = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stone\"],"
            + "\"result\":{\"id\":\"minecraft:cobblestone\",\"count\":1}}";
        String badRecipe = "{\"type\":\"demo:custom_machine\",\"input\":\"minecraft:stone\"}";
        String advOk = "{\"parent\":\"minecraft:recipes/root\",\"criteria\":{\"has_the_recipe\":{"
            + "\"trigger\":\"minecraft:recipe_unlocked\",\"conditions\":{\"recipe\":\"demo:wrench\"}}},"
            + "\"requirements\":[[\"has_the_recipe\"]],\"rewards\":{\"recipes\":[\"demo:wrench\"]}}";
        String advVanilla = "{\"parent\":\"minecraft:recipes/root\",\"criteria\":{\"has_the_recipe\":{"
            + "\"trigger\":\"minecraft:recipe_unlocked\",\"conditions\":{\"recipe\":\"minecraft:stick\"}}}}";
        String advMissingRec = "{\"parent\":\"minecraft:recipes/root\",\"criteria\":{\"has_the_recipe\":{"
            + "\"trigger\":\"minecraft:recipe_unlocked\",\"conditions\":{\"recipe\":\"demo:deferred_rec\"}}}}";
        String advChildOfMissing = "{\"parent\":\"demo:recipes/missing\",\"criteria\":{\"c\":{"
            + "\"trigger\":\"minecraft:inventory_changed\",\"conditions\":{\"items\":[{\"items\":\"minecraft:stone\"}]}}}}";
        String advPlaced = "{\"parent\":\"minecraft:adventure/root\",\"criteria\":{\"place\":{"
            + "\"trigger\":\"minecraft:placed_block\",\"conditions\":{\"location\":[{"
            + "\"condition\":\"minecraft:any_of\",\"terms\":["
            + "{\"condition\":\"minecraft:block_state_property\",\"block\":\"demo:bank_a\"},"
            + "{\"condition\":\"minecraft:block_state_property\",\"block\":\"demo:bank_b\",\"properties\":{\"lit\":\"true\"}}"
            + "]}]}}}}";
        String advMultiLoc = "{\"criteria\":{\"place\":{\"trigger\":\"minecraft:placed_block\",\"conditions\":{"
            + "\"location\":["
            + "{\"condition\":\"minecraft:block_state_property\",\"block\":\"demo:bank_a\"},"
            + "{\"condition\":\"minecraft:weather_check\",\"raining\":true}"
            + "]}}}}";
        String advSummonGolem = "{\"criteria\":{\"summon\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":[{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"type\":\"minecraft:iron_golem\"}}]}}}}";
        String advUntranslatable = "{\"criteria\":{\"summon\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":[{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"type_specific\":{\"type\":\"minecraft:player\"}}}]}}}}";
        String advUntranslatableScore = "{\"criteria\":{\"c\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":[{\"condition\":\"minecraft:entity_scores\",\"entity\":\"this\","
            + "\"scores\":{\"kills\":1}}]}}}}";
        String advEmptyLoc = "{\"criteria\":{\"place\":{\"trigger\":\"minecraft:placed_block\","
            + "\"conditions\":{\"location\":[]}}}}";
        String advBgMod = "{\"display\":{\"icon\":{\"id\":\"minecraft:stone\"},"
            + "\"background\":\"demo:textures/block/panel.png\","
            + "\"title\":{\"text\":\"T\"},\"description\":{\"text\":\"D\"}},"
            + "\"criteria\":{\"c\":{\"trigger\":\"minecraft:impossible\"}}}";
        String advBgVanilla = "{\"display\":{\"icon\":{\"id\":\"minecraft:stone\"},"
            + "\"background\":\"minecraft:textures/gui/advancements/backgrounds/stone.png\","
            + "\"title\":{\"text\":\"T\"},\"description\":{\"text\":\"D\"}},"
            + "\"criteria\":{\"c\":{\"trigger\":\"minecraft:impossible\"}}}";
        String advBgBare = "{\"display\":{\"icon\":{\"id\":\"minecraft:stone\"},"
            + "\"background\":\"textures/block/bar.png\","
            + "\"title\":{\"text\":\"T\"},\"description\":{\"text\":\"D\"}},"
            + "\"criteria\":{\"c\":{\"trigger\":\"minecraft:impossible\"}}}";
        String advBgAlready = "{\n  \"display\": { \"icon\": { \"id\": \"minecraft:stone\" },"
            + " \"background\": \"demo:gui/advancements\" },\n"
            + "  \"criteria\": { \"c\": { \"trigger\": \"minecraft:impossible\" } }\n}\n";

        VfsSection vfs = buildVfs(
            entry("data/demo/recipe/wrench.json", okRecipe),
            entry("data/demo/recipe/deferred_rec.json", badRecipe),
            entry("data/demo/advancement/recipes/wrench.json", advOk),
            entry("data/demo/advancement/recipes/stick.json", advVanilla),
            entry("data/demo/advancement/recipes/missing.json", advMissingRec),
            entry("data/demo/advancement/recipes/missing_child.json", advChildOfMissing),
            entry("data/demo/advancement/place_bank.json", advPlaced),
            entry("data/demo/advancement/place_multi.json", advMultiLoc),
            entry("data/demo/advancement/summon_golem.json", advSummonGolem),
            entry("data/demo/advancement/summon_bad.json", advUntranslatable),
            entry("data/demo/advancement/score_bad.json", advUntranslatableScore),
            entry("data/demo/advancement/empty_loc.json", advEmptyLoc),
            entry("data/demo/advancement/bg_mod.json", advBgMod),
            entry("data/demo/advancement/bg_vanilla.json", advBgVanilla),
            entry("data/demo/advancement/bg_bare.json", advBgBare),
            entry("data/demo/advancement/bg_already.json", advBgAlready)
        );
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, vfs.vfs, vfs.arena);

        String gotWrench = new String(vp.getResource(true, "demo", "advancement/recipes/wrench.json"), StandardCharsets.UTF_8);
        check(gotWrench.contains("\"recipes\":\"demo:wrench\""), "26.4 rewrites recipe -> recipes: " + gotWrench);
        check(!gotWrench.contains("\"recipe\":"), "26.4 removes legacy recipe key: " + gotWrench);

        String gotStick = new String(vp.getResource(true, "demo", "advancement/recipes/stick.json"), StandardCharsets.UTF_8);
        check(gotStick.contains("\"recipes\":\"minecraft:stick\""), "26.4 keeps vanilla recipe_unlocked: " + gotStick);

        String gotPlaced = new String(vp.getResource(true, "demo", "advancement/place_bank.json"), StandardCharsets.UTF_8);
        check(gotPlaced.contains("\"location\":{\"type\":\"minecraft:any_of\""), "26.4 unwraps single location list: " + gotPlaced);
        check(gotPlaced.contains("\"type\":\"minecraft:match_block\",\"blocks\":\"demo:bank_a\""), "26.4 maps block_state_property -> match_block: " + gotPlaced);
        check(gotPlaced.contains("\"state\":{\"lit\":\"true\"}"), "26.4 maps properties -> state: " + gotPlaced);
        check(!gotPlaced.contains("\"condition\":"), "26.4 removes legacy condition key: " + gotPlaced);

        String gotMulti = new String(vp.getResource(true, "demo", "advancement/place_multi.json"), StandardCharsets.UTF_8);
        check(gotMulti.contains("\"location\":{\"type\":\"minecraft:all_of\",\"terms\":["), "26.4 wraps multi location in all_of: " + gotMulti);

        String gotGolem = new String(vp.getResource(true, "demo", "advancement/summon_golem.json"), StandardCharsets.UTF_8);
        check(gotGolem.contains("\"entity\":{\"type\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"minecraft:entity_type\":\"minecraft:iron_golem\"}}"),
            "26.4 rewrites entity_properties predicate.type -> minecraft:entity_type: " + gotGolem);

        String gotBgMod = new String(vp.getResource(true, "demo", "advancement/bg_mod.json"), StandardCharsets.UTF_8);
        check(gotBgMod.contains("\"background\":\"demo:block/panel\""), "26.4 strips mod display.background: " + gotBgMod);
        String gotBgVan = new String(vp.getResource(true, "demo", "advancement/bg_vanilla.json"), StandardCharsets.UTF_8);
        check(gotBgVan.contains("\"background\":\"minecraft:gui/advancements/backgrounds/stone\""),
            "26.4 strips vanilla display.background: " + gotBgVan);
        String gotBgBare = new String(vp.getResource(true, "demo", "advancement/bg_bare.json"), StandardCharsets.UTF_8);
        check(gotBgBare.contains("\"background\":\"block/bar\""), "26.4 strips unnamespaced display.background: " + gotBgBare);
        checkStr(advBgAlready, vp.getResource(true, "demo", "advancement/bg_already.json"),
            "26.4 already-normalized display.background stays byte-identical");

        // 26.1.2 leaves display.background untouched.
        VirtualPackV2 vp261 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp261.mountSlot(0, vfs.vfs, vfs.arena);
        checkStr(advBgMod, vp261.getResource(true, "demo", "advancement/bg_mod.json"), "26.1.2 display.background untouched");

        // Verify listResources serves rewritten bytes too.
        Map<String, String> listed = new java.util.HashMap<String, String>();
        vp.listResources(true, "demo", "advancement", (rel, bytes) -> listed.put(rel, new String(bytes, StandardCharsets.UTF_8)));
        checkEq(9, listed.size(), "26.4 lists only 9 valid advancements");
        check(listed.get("advancement/recipes/wrench.json").contains("\"recipes\":\"demo:wrench\""),
            "listResources serves rewritten advancement");

        // Deferred advancements must be absent and recorded with exact reasons.
        check(vp.getResource(true, "demo", "advancement/recipes/missing.json") == null, "missing recipe adv excluded");
        check(vp.getResource(true, "demo", "advancement/recipes/missing_child.json") == null, "child of missing recipe adv excluded");
        check(vp.getResource(true, "demo", "advancement/summon_bad.json") == null, "untranslatable entity adv excluded");
        check(vp.getResource(true, "demo", "advancement/score_bad.json") == null, "untranslatable entity_scores adv excluded");
        check(vp.getResource(true, "demo", "advancement/empty_loc.json") == null, "empty location adv excluded");
        Map<String, String> unloaded = vp.unloadedServerData();
        check(unloaded.get("data/demo/advancement/recipes/missing.json").contains("demo:deferred_rec"),
            "unloaded reason names deferred recipe");
        check(unloaded.get("data/demo/advancement/recipes/missing_child.json").contains("parent advancement"),
            "unloaded reason records cascade parent");
        check(unloaded.get("data/demo/advancement/summon_bad.json").contains("untranslatable"),
            "unloaded reason records untranslatable entity_properties predicate");
        check(unloaded.get("data/demo/advancement/score_bad.json").contains("untranslatable"),
            "unloaded reason records untranslatable condition");
        check(unloaded.get("data/demo/advancement/empty_loc.json").contains("untranslatable"),
            "unloaded reason records empty location list");

        // MCNT TBL_ENTITY: registered mod entity IDs allowed inside entity_properties, unknown rejected.
        String advBotLegacy = "{\"criteria\":{\"summon\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":[{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"type\":\"demo:bot\"}}]}}}}";
        String advGhostLegacy = "{\"criteria\":{\"summon\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":[{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"type\":\"demo:ghost\"}}]}}}}";
        String advBot264 = "{\n  \"criteria\": {\"summon\": {\"trigger\": \"minecraft:summoned_entity\","
            + "\"conditions\": {\"entity\": {\"type\": \"minecraft:entity_properties\", \"entity\": \"this\","
            + "\"predicate\": {\"minecraft:entity_type\": \"demo:bot\"}}}}}\n}";
        String advGhost264 = "{\"criteria\":{\"summon\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":{\"type\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"minecraft:entity_type\":\"demo:ghost\"}}}}}}";
        String advListOk = "{\"criteria\":{\"summon\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":[{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"type\":[\"demo:bot\",\"minecraft:iron_golem\"]}}]}}}}";
        String advListBad = "{\"criteria\":{\"summon\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":[{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\","
            + "\"predicate\":{\"type\":[\"demo:bot\",\"demo:ghost\"]}}]}}}}";
        String advNonEntityCond = "{\"criteria\":{\"c\":{\"trigger\":\"minecraft:summoned_entity\","
            + "\"conditions\":{\"entity\":{\"type\":\"demo:bot\"}}}}}";
        VfsSection entVfs = buildVfs(
            entry("data/demo/advancement/bot_legacy.json", advBotLegacy),
            entry("data/demo/advancement/ghost_legacy.json", advGhostLegacy),
            entry("data/demo/advancement/bot_264.json", advBot264),
            entry("data/demo/advancement/ghost_264.json", advGhost264),
            entry("data/demo/advancement/list_ok.json", advListOk),
            entry("data/demo/advancement/list_bad.json", advListBad),
            entry("data/demo/advancement/non_entity_cond.json", advNonEntityCond)
        );
        byte[] entClot = buildClotImageWithMcnt(entVfs.vfs, entVfs.count, entVfs.arena, buildMcntWithEntities("demo:bot"));
        VirtualPackV2 vpEnt = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpEnt.mountClotImage(0, entClot, true);

        String gotBot = new String(vpEnt.getResource(true, "demo", "advancement/bot_legacy.json"), StandardCharsets.UTF_8);
        check(gotBot.contains("\"predicate\":{\"minecraft:entity_type\":\"demo:bot\"}"),
            "registered MCNT entity accepted and rewritten: " + gotBot);
        checkStr(advBot264, vpEnt.getResource(true, "demo", "advancement/bot_264.json"),
            "registered MCNT entity in 26.4.1 form kept byte-identical");
        String gotListOk = new String(vpEnt.getResource(true, "demo", "advancement/list_ok.json"), StandardCharsets.UTF_8);
        check(gotListOk.contains("\"minecraft:entity_type\":[\"demo:bot\",\"minecraft:iron_golem\"]"),
            "registered MCNT entity list accepted and rewritten: " + gotListOk);
        check(vpEnt.getResource(true, "demo", "advancement/ghost_legacy.json") == null, "unknown legacy entity rejected");
        check(vpEnt.getResource(true, "demo", "advancement/ghost_264.json") == null, "unknown 26.4.1 entity rejected");
        check(vpEnt.getResource(true, "demo", "advancement/list_bad.json") == null, "entity list with unknown ID rejected");
        check(vpEnt.getResource(true, "demo", "advancement/non_entity_cond.json") == null, "entity ID rejected as condition type");
        Map<String, String> entUnloaded = vpEnt.unloadedServerData();
        check(entUnloaded.get("data/demo/advancement/ghost_legacy.json").contains("demo:ghost"),
            "unloaded reason names unregistered legacy entity");
        check(entUnloaded.get("data/demo/advancement/ghost_264.json").contains("demo:ghost"),
            "unloaded reason names unregistered 26.4.1 entity");

        // Also verify mountClotFile loads TBL_ENTITY identically.
        try {
            Path tmpClot = Files.createTempFile("marrow-vpack-ent-", ".clot");
            try {
                Files.write(tmpClot, entClot);
                VirtualPackV2 vpFile = new VirtualPackV2(HostAbi.MC_26_4_1);
                vpFile.mountClotFile(0, tmpClot);
                check(vpFile.getResource(true, "demo", "advancement/bot_legacy.json") != null, "mountClotFile accepts MCNT entity");
                check(vpFile.getResource(true, "demo", "advancement/ghost_legacy.json") == null, "mountClotFile rejects unknown entity");
            } finally {
                Files.deleteIfExists(tmpClot);
            }
        } catch (IOException e) {
            throw new AssertionError("temp clot IO failed", e);
        }
    }

    private static void testDevAssetOverrides() {
        // 1. Strict path validation matrix.
        check(VirtualPackV2.isSafeDevAssetPath("assets/ember/textures/block/ember.png"), "valid texture path");
        check(VirtualPackV2.isSafeDevAssetPath("assets/my-mod_1.0/lang/en_us.json"), "valid ns with - _ .");
        check(VirtualPackV2.isSafeDevAssetPath("assets/ember/textures/block/a..b.png"), "literal .. inside segment");
        check(VirtualPackV2.isSafeDevAssetPath("assets/ember/sounds.json"), "valid single-segment rel");
        String[] badPaths = {
            null,
            "",
            "assets/",
            "assets/ember",
            "assets/ember/",
            "data/ember/recipe/x.json",
            "pack.mcmeta",
            "/assets/ember/a.png",
            "assets/ember/a.png/",
            "assets/Ember/a.png",
            "assets/em ber/a.png",
            "assets/.ember/a.png",
            "assets/ember./a.png",
            "assets/../ember/a.png",
            "assets/ember/../other/a.png",
            "assets/ember/./a.png",
            "assets/ember/.hidden.png",
            "assets/ember/sub/.git/config",
            "assets/ember//a.png",
            "assets/ember\\a.png",
            "assets/ember/C:/a.png",
            "assets/ember/a:b.png",
            "assets/ember/a\nb.png",
            "assets/ember/a\0b.png",
            "assets/ember/a\u007fb.png",
            "assets/ember/a*.png",
            "assets/ember/a?.png",
            "assets/ember/a<b.png",
            "assets/ember/a|b.png",
            "assets/ember/a\"b.png",
            "assets/ember/a ",
            "assets/ember/a.",
            "assets/ember/CON.png",
            "assets/ember/nul",
            "assets/ember/com1/a.png",
            "assets/ember/LPT9.json",
            "assets/ember/conin$.png",
            "assets/ember/conout$.png",
            "assets/ember/clock$.png",
            "assets/aux/a.png",
            "assets/ember/bad\uD800.png",
            "assets/ember/" + "a".repeat(VirtualPackV2.MAX_PATH_BYTES)
        };
        for (String bad : badPaths) {
            check(!VirtualPackV2.isSafeDevAssetPath(bad), "reject unsafe dev asset path: " + bad);
        }

        // 2. Add, update, transform routing (#236 empty frames + #220 blockstate cache invalidation), and delete.
        String origBs = "{\"variants\":{\"facing=east\":{\"model\":\"demo:block/orig_e\"},\"facing=north\":{\"model\":\"demo:block/orig_n\"}}}";
        String overBs = "{\"variants\":{\"facing=east\":{\"model\":\"demo:block/new_e\"},\"facing=north\":{\"model\":\"demo:block/new_n\"}}}";
        VfsSection vfs = buildVfs(
            entry("assets/demo/textures/block/a.png", "clot-a"),
            entry("assets/demo/blockstates/plain_box.json", origBs),
            entry("data/demo/tags/item/x.json", "{\"values\":[]}")
        );
        byte[] mcnt = buildMcntWithBlockStates(new String[] { "demo:plain_box" }, new int[] { 0 });
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, clot, true);
        // Warm blockstate cache and index before applying overrides.
        String warmedBs = new String(vp.getResource(false, "demo", "blockstates/plain_box.json"), StandardCharsets.UTF_8);
        check(warmedBs.contains("demo:block/orig_n") && !warmedBs.contains("facing="), "initial blockstate adapted");
        checkStr("clot-a", vp.getResource(false, "demo", "textures/block/a.png"), "initial clot texture");

        byte[] inBuf = "dev-v1".getBytes(StandardCharsets.UTF_8);
        vp.putDevAssetOverride("assets/demo/textures/block/a.png", inBuf);
        inBuf[0] = 'X'; // defensive copy check
        byte[] got1 = vp.getResource(false, "demo", "textures/block/a.png");
        checkStr("dev-v1", got1, "override replaces clot asset with defensive input copy");
        got1[0] = 'Y'; // defensive output copy check
        checkStr("dev-v1", vp.getResource(false, "demo", "textures/block/a.png"), "override output is defensively copied");
        checkStr("clot-a", vp.getRaw("assets/demo/textures/block/a.png"), "getRaw keeps underlying clot untouched");
        checkEq(1, vp.devAssetOverrideCount(), "override count 1");
        checkEq(6L, vp.devAssetOverrideBytes(), "override bytes 6");

        // Update existing override + add dev-only namespace + #236 mcmeta + #220 blockstate in one batch.
        Map<String, byte[]> batch = new LinkedHashMap<String, byte[]>();
        batch.put("assets/demo/textures/block/a.png", "dev-v2-longer".getBytes(StandardCharsets.UTF_8));
        batch.put("assets/demo/textures/item/anim.png.mcmeta",
            "{\"animation\":{\"frametime\":4,\"frames\":[]}}".getBytes(StandardCharsets.UTF_8));
        batch.put("assets/demo/blockstates/plain_box.json", overBs.getBytes(StandardCharsets.UTF_8));
        batch.put("assets/freshns/lang/en_us.json", "{\"item.freshns.gem\":\"Gem\"}".getBytes(StandardCharsets.UTF_8));
        vp.applyDevAssetOverrides(batch, null);

        checkEq(4, vp.devAssetOverrideCount(), "override count 4");
        checkStr("dev-v2-longer", vp.getResource(false, "demo", "textures/block/a.png"), "updated override v2");
        checkStr("{\"animation\":{\"frametime\":4}}",
            vp.getResource(false, "demo", "textures/item/anim.png.mcmeta"),
            "override mcmeta drops empty frames in getResource");
        String adaptedOver = new String(vp.getResource(false, "demo", "blockstates/plain_box.json"), StandardCharsets.UTF_8);
        check(adaptedOver.contains("demo:block/new_n") && !adaptedOver.contains("facing="),
            "override blockstate re-adapted with invalidated cache");

        // listResources & listPaths & getNamespaces & resourceExists reflect overrides and transforms.
        Map<String, String> listedDemo = new LinkedHashMap<String, String>();
        vp.listResources(false, "demo", "", (rel, data) -> listedDemo.put(rel, new String(data, StandardCharsets.UTF_8)));
        checkEq("dev-v2-longer", listedDemo.get("textures/block/a.png"), "listResources serves override texture");
        checkEq("{\"animation\":{\"frametime\":4}}", listedDemo.get("textures/item/anim.png.mcmeta"),
            "listResources transforms override mcmeta");
        check(listedDemo.get("blockstates/plain_box.json").contains("demo:block/new_n"),
            "listResources transforms override blockstate");
        check(vp.listPaths(false, "demo", "textures/item").contains("textures/item/anim.png.mcmeta"),
            "listPaths includes dev-only file");
        check(vp.getNamespaces(false).contains("freshns"), "getNamespaces(false) includes dev-only ns");
        check(!vp.getNamespaces(true).contains("freshns"), "getNamespaces(true) excludes client dev-only ns");
        check(vp.resourceExists(false, "freshns", "lang/en_us.json"), "resourceExists true for dev-only file");
        checkStr("{\"item.freshns.gem\":\"Gem\"}", vp.getResource(false, "freshns", "lang/en_us.json"), "dev-only read");

        // Atomic rejection on invalid path inside batch.
        Map<String, byte[]> badBatch = new LinkedHashMap<String, byte[]>();
        badBatch.put("assets/demo/textures/block/a.png", "should-not-apply".getBytes(StandardCharsets.UTF_8));
        badBatch.put("assets/demo/../evil.png", "nope".getBytes(StandardCharsets.UTF_8));
        expectIae(() -> vp.applyDevAssetOverrides(badBatch, null), "batch with traversal rejected");
        checkStr("dev-v2-longer", vp.getResource(false, "demo", "textures/block/a.png"), "failed batch leaves prior override");
        expectIae(() -> vp.putDevAssetOverride("assets/demo/textures/block/a.png", null), "null payload rejected");
        expectIae(() -> vp.removeDevAssetOverride("data/demo/x.json"), "remove rejects data/ path");

        // Removing overrides restores underlying .clot files and hides dev-only files/namespaces.
        check(vp.removeDevAssetOverride("assets/demo/textures/block/a.png"), "remove existing override");
        check(!vp.removeDevAssetOverride("assets/demo/textures/block/a.png"), "remove absent override returns false");
        checkStr("clot-a", vp.getResource(false, "demo", "textures/block/a.png"), "clot texture restored");
        vp.applyDevAssetOverrides(null, Arrays.asList(
            "assets/demo/blockstates/plain_box.json",
            "assets/freshns/lang/en_us.json"
        ));
        String restoredBs = new String(vp.getResource(false, "demo", "blockstates/plain_box.json"), StandardCharsets.UTF_8);
        check(restoredBs.contains("demo:block/orig_n"), "clot blockstate restored after override removal");
        check(vp.getResource(false, "freshns", "lang/en_us.json") == null, "dev-only file hidden after removal");
        check(!vp.resourceExists(false, "freshns", "lang/en_us.json"), "resourceExists false after removal");
        check(vp.listPaths(false, "freshns", "").isEmpty(), "listPaths empty for removed dev-only ns");
        check(!vp.getNamespaces(false).contains("freshns"), "dev-only ns dropped after last file removed");

        // 3. Per-file (16 MiB) and total (64 MiB) caps.
        vp.clearDevAssetOverrides();
        checkEq(0, vp.devAssetOverrideCount(), "cleared count 0");
        checkEq(0L, vp.devAssetOverrideBytes(), "cleared bytes 0");

        boolean caughtFileCap = false;
        try {
            vp.putDevAssetOverride("assets/demo/sounds/too_big.ogg", new byte[VirtualPackV2.MAX_DEV_OVERRIDE_FILE_BYTES + 1]);
        } catch (VirtualPackV2.DevAssetLimitException expected) {
            caughtFileCap = true;
        }
        check(caughtFileCap, "per-file 16 MiB cap throws DevAssetLimitException");
        checkEq(0, vp.devAssetOverrideCount(), "rejected oversized file not stored");

        byte[] chunk16 = new byte[VirtualPackV2.MAX_DEV_OVERRIDE_FILE_BYTES];
        for (int i = 0; i < 4; i++) {
            vp.putDevAssetOverride("assets/demo/sounds/s" + i + ".ogg", chunk16);
        }
        checkEq(VirtualPackV2.MAX_DEV_OVERRIDE_TOTAL_BYTES, vp.devAssetOverrideBytes(), "exact 64 MiB allowed");
        boolean caughtTotalCap = false;
        try {
            vp.putDevAssetOverride("assets/demo/sounds/s4.ogg", new byte[1]);
        } catch (VirtualPackV2.DevAssetLimitException expected) {
            caughtTotalCap = true;
        }
        check(caughtTotalCap, "total 64 MiB cap throws DevAssetLimitException");
        checkEq(4, vp.devAssetOverrideCount(), "rejected 5th file not stored");
        // Replacing an existing 16 MiB override stays within 64 MiB.
        vp.putDevAssetOverride("assets/demo/sounds/s0.ogg", chunk16);
        checkEq(VirtualPackV2.MAX_DEV_OVERRIDE_TOTAL_BYTES, vp.devAssetOverrideBytes(), "replace at 64 MiB stays valid");
        vp.clear();
        checkEq(0, vp.devAssetOverrideCount(), "clear() drops dev overrides");
        checkEq(0L, vp.devAssetOverrideBytes(), "clear() resets dev override bytes");
    }

    private static byte[] minimalValid1x1Png() {
        // Real 1x1 transparent RGBA PNG (8-byte signature + IHDR + IDAT + IEND).
        return java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBASc4220AAAAASUVORK5CYII="
        );
    }

    private static void testIssue684DevDataOverrides() {
        // 1. Strict path safety and Minecraft 26.4.1 live-reloadable data/ allowlist.
        String[] reloadable = {
            "data/ember/recipe/torch.json",
            "data/ember/recipe/sub/torch.json",
            "data/ember/advancement/root.json",
            "data/ember/loot_table/blocks/ember_ore.json",
            "data/ember/predicate/is_raining.json",
            "data/ember/item_modifier/set_count.json",
            "data/ember/slot_source/main.json",
            "data/ember/context_float_provider/f.json",
            "data/ember/context_int_provider/i.json",
            "data/ember/tags/item/fuel.json",
            "data/minecraft/tags/block/mineable/pickaxe.json",
            "data/ember/tags/worldgen/biome/is_ash.json",
            "data/ember/tags/function/tick.json",
            "data/ember/function/init.mcfunction",
            "data/ember/function/sub/loop.mcfunction",
            "data/ember/structure/shrine.nbt",
            "data/ember/structure/shrine.snbt",
            "data/my-mod_1.0/recipe/a..b.json"
        };
        for (String ok : reloadable) {
            check(VirtualPackV2.isSafeDevDataPath(ok), "i684 safe dev data path: " + ok);
            check(VirtualPackV2.isReloadableDevDataPath(ok), "i684 reloadable dev data path: " + ok);
            check(VirtualPackV2.nonReloadableDevDataReason(ok) == null, "i684 null reason: " + ok);
            check(!VirtualPackV2.isSafeDevAssetPath(ok), "i684 asset validator still rejects data/: " + ok);
        }
        String[] unsafe = {
            null, "", "data/", "data/ember", "data/ember/",
            "assets/ember/lang/en_us.json", "pack.mcmeta", "/data/ember/recipe/a.json",
            "data/ember/recipe/a.json/", "data/Ember/recipe/a.json", "data/.ember/recipe/a.json",
            "data/ember./recipe/a.json", "data/../ember/recipe/a.json", "data/ember/../x/recipe/a.json",
            "data/ember/recipe/.hidden.json", "data/ember//recipe/a.json", "data/ember\\recipe\\a.json",
            "data/ember/C:/recipe/a.json", "data/ember/recipe/a:b.json", "data/ember/recipe/a\nb.json",
            "data/ember/recipe/a\0b.json", "data/ember/recipe/a*.json", "data/ember/recipe/a ",
            "data/ember/recipe/a.", "data/ember/recipe/CON.json", "data/ember/recipe/nul",
            "data/ember/recipe/com1/a.json", "data/ember/recipe/LPT9.json", "data/ember/recipe/conin$.json",
            "data/aux/recipe/a.json", "data/ember/recipe/bad\uD800.json",
            "data/ember/recipe/" + "a".repeat(VirtualPackV2.MAX_PATH_BYTES)
        };
        for (String bad : unsafe) {
            check(!VirtualPackV2.isSafeDevDataPath(bad), "i684 reject unsafe data path: " + bad);
            check(!VirtualPackV2.isReloadableDevDataPath(bad), "i684 reject unsafe reloadable: " + bad);
        }
        String[] nonReloadable = {
            "data/ember/worldgen/biome/ash.json",
            "data/ember/worldgen/feature/ore.json",
            "data/ember/worldgen/placed_feature/ore.json",
            "data/ember/marrow_worldgen/pool_additions.json",
            "data/ember/marrow_worldgen/world/heights.bin",
            "data/ember/dimension/ashlands.json",
            "data/ember/dimension_type/ashlands.json",
            "data/ember/enchantment/spark.json",
            "data/ember/damage_type/burn.json",
            "data/ember/dialog/welcome.json",
            "data/ember/recipes/legacy.json",
            "data/ember/loot_tables/blocks/legacy.json",
            "data/ember/advancements/legacy.json",
            "data/ember/tags/flat.json",
            "data/ember/recipe/note.txt",
            "data/ember/function/bad.json",
            "data/ember/structure/bad.json",
            "data/ember/custom/anything.json",
            "data/forge/tags/item/ingots.json",
            "data/neoforge/recipe/x.json",
            "data/c/data_maps/item/furnace_fuels.json",
            "data/ember/neoforge/biome_modifier/x.json"
        };
        for (String nr : nonReloadable) {
            check(VirtualPackV2.isSafeDevDataPath(nr), "i684 syntactically safe non-reloadable: " + nr);
            check(!VirtualPackV2.isReloadableDevDataPath(nr), "i684 fail-closed non-reloadable: " + nr);
            check(VirtualPackV2.nonReloadableDevDataReason(nr) != null, "i684 non-null reason: " + nr);
        }
        check(VirtualPackV2.nonReloadableDevDataReason("data/ember/worldgen/biome/ash.json").contains("worldgen"),
            "i684 worldgen reason");
        check(VirtualPackV2.nonReloadableDevDataReason("data/ember/dimension/ashlands.json").contains("dimension"),
            "i684 dimension reason");
        check(VirtualPackV2.nonReloadableDevDataReason("data/ember/enchantment/spark.json").contains("world-load registry"),
            "i684 world-load registry reason");

        // 2. Pre-apply payload validation.
        String recV1 = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:torch\",\"count\":1}}";
        String recV2 = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:torch\",\"count\":4}}";
        check(VirtualPackV2.validateDevDataBytes("data/ember/recipe/torch.json", recV1.getBytes(StandardCharsets.UTF_8)) == null,
            "i684 valid recipe json");
        check(VirtualPackV2.validateDevDataBytes("data/ember/tags/item/fuel.json", "{\"values\":[\"minecraft:coal\"]}".getBytes(StandardCharsets.UTF_8)) == null,
            "i684 valid tag json");
        check(VirtualPackV2.validateDevDataBytes("data/ember/predicate/p.json", "[]".getBytes(StandardCharsets.UTF_8)) == null,
            "i684 predicate array allowed");
        check(VirtualPackV2.validateDevDataBytes("data/ember/context_int_provider/c.json", "5".getBytes(StandardCharsets.UTF_8)) == null,
            "i684 context_int_provider number allowed");
        check(VirtualPackV2.validateDevDataBytes("data/ember/function/a.mcfunction", "say hi\n".getBytes(StandardCharsets.UTF_8)) == null,
            "i684 valid mcfunction");
        check(VirtualPackV2.validateDevDataBytes("data/ember/structure/s.nbt", new byte[] { 0x1F, (byte) 0x8B }) == null,
            "i684 non-empty nbt");
        check(VirtualPackV2.validateDevDataBytes("data/ember/recipe/BadCase.json", recV1.getBytes(StandardCharsets.UTF_8)) != null,
            "i684 uppercase identifier rejected");
        check(VirtualPackV2.validateDevDataBytes("data/ember/recipe/empty.json", new byte[0]) != null,
            "i684 empty json rejected");
        check(VirtualPackV2.validateDevDataBytes("data/ember/recipe/utf8.json", new byte[] { (byte) 0xFF }) != null,
            "i684 invalid utf8 json rejected");
        check(VirtualPackV2.validateDevDataBytes("data/ember/recipe/arr.json", "[]".getBytes(StandardCharsets.UTF_8)) != null,
            "i684 non-object recipe rejected");
        check(VirtualPackV2.validateDevDataBytes("data/ember/tags/item/bad.json", "{\"replace\":false}".getBytes(StandardCharsets.UTF_8)) != null,
            "i684 tag missing values array rejected");
        check(VirtualPackV2.validateDevDataBytes("data/ember/function/bad.mcfunction", new byte[] { (byte) 0xFF }) != null,
            "i684 invalid utf8 mcfunction rejected");
        check(VirtualPackV2.validateDevDataBytes("data/ember/structure/empty.nbt", new byte[0]) != null,
            "i684 empty nbt rejected");

        // 3. Overlay semantics: replace, add dev-only ns, tag item removal, multi-slot tag merge,
        //    digest change, snapshot/restore, remove, and isolation from client dev overrides.
        String tagOrig = "{\"values\":[\"minecraft:coal\",\"minecraft:charcoal\"]}";
        String tagEdit = "{\"values\":[\"minecraft:coal\"]}";
        String shared0 = "{\"values\":[\"minecraft:iron_ingot\",\"minecraft:gold_ingot\"]}";
        String shared1 = "{\"values\":[\"minecraft:copper_ingot\"]}";
        VfsSection vfs0 = buildVfs(
            entry("data/demo/recipe/torch.json", recV1),
            entry("data/demo/tags/item/fuel.json", tagOrig),
            entry("data/c/tags/item/ingots.json", shared0)
        );
        VfsSection vfs1 = buildVfs(
            entry("data/c/tags/item/ingots.json", shared1)
        );
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, buildClotImage(vfs0.vfs, vfs0.count, vfs0.arena), true);
        vp.mountClotImage(1, buildClotImage(vfs1.vfs, vfs1.count, vfs1.arena), true);
        String baseDigest = vp.serverDataDigestHex();
        checkStr(recV1, vp.getResource(true, "demo", "recipe/torch.json"), "i684 base recipe");

        byte[] inBuf = recV2.getBytes(StandardCharsets.UTF_8);
        vp.putDevDataOverride("data/demo/recipe/torch.json", inBuf);
        inBuf[0] = 'X';
        byte[] got = vp.getResource(true, "demo", "recipe/torch.json");
        checkStr(recV2, got, "i684 recipe override with defensive input copy");
        got[0] = 'Y';
        checkStr(recV2, vp.getResource(true, "demo", "recipe/torch.json"), "i684 defensive output copy");
        checkStr(recV1, vp.getRaw("data/demo/recipe/torch.json"), "i684 underlying clot untouched");
        check(!baseDigest.equals(vp.serverDataDigestHex()), "i684 serverDataDigestHex changes on override");

        Map<String, byte[]> batch = new LinkedHashMap<String, byte[]>();
        batch.put("data/demo/tags/item/fuel.json", tagEdit.getBytes(StandardCharsets.UTF_8));
        batch.put("data/c/tags/item/ingots.json", "{\"values\":[\"minecraft:iron_ingot\"]}".getBytes(StandardCharsets.UTF_8));
        batch.put("data/freshdata/function/ping.mcfunction", "say pong".getBytes(StandardCharsets.UTF_8));
        batch.put("data/freshdata/tags/item/custom_fuel.json", "{\"values\":[\"minecraft:stick\"]}".getBytes(StandardCharsets.UTF_8));
        batch.put("data/freshdata/recipe/from_tag.json",
            "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"#freshdata:custom_fuel\"],\"result\":{\"id\":\"minecraft:torch\",\"count\":2}}".getBytes(StandardCharsets.UTF_8));
        vp.applyDevDataOverrides(batch, null);

        checkStr(tagEdit, vp.getResource(true, "demo", "tags/item/fuel.json"),
            "i684 single-slot tag override replaces old entries (charcoal removed)");
        String mergedIngots = new String(vp.getResource(true, "c", "tags/item/ingots.json"), StandardCharsets.UTF_8);
        check(mergedIngots.contains("minecraft:iron_ingot") && mergedIngots.contains("minecraft:copper_ingot")
            && !mergedIngots.contains("minecraft:gold_ingot"),
            "i684 multi-slot tag override replaces winning slot 0 while keeping slot 1: " + mergedIngots);
        checkStr("say pong", vp.getResource(true, "freshdata", "function/ping.mcfunction"), "i684 dev-only function");
        check(vp.resourceExists(true, "freshdata", "function/ping.mcfunction"), "i684 resourceExists function");
        check(vp.resourceExists(true, "freshdata", "recipe/from_tag.json"), "i684 recipe referencing new dev tag kept");
        check(vp.getNamespaces(true).contains("freshdata"), "i684 server ns includes dev-only ns");
        check(!vp.getNamespaces(false).contains("freshdata"), "i684 client ns excludes data dev-only ns");
        check(vp.listPaths(true, "freshdata", "function").contains("function/ping.mcfunction"), "i684 listPaths includes dev fn");
        Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources(true, "demo", "recipe", (rel, data) -> listed.put(rel, new String(data, StandardCharsets.UTF_8)));
        checkEq(recV2, listed.get("recipe/torch.json"), "i684 listResources returns dev override");

        // Snapshot and restore.
        Map<String, byte[]> snap = vp.snapshotDevDataOverrides(Arrays.asList(
            "data/demo/recipe/torch.json", "data/freshdata/function/extra.mcfunction"));
        vp.putDevDataOverride("data/freshdata/function/extra.mcfunction", "say extra".getBytes(StandardCharsets.UTF_8));
        vp.removeDevDataOverride("data/demo/recipe/torch.json");
        checkStr(recV1, vp.getResource(true, "demo", "recipe/torch.json"), "i684 removed restores clot");
        vp.restoreDevDataOverrides(snap);
        checkStr(recV2, vp.getResource(true, "demo", "recipe/torch.json"), "i684 restore brings back prior override");
        check(vp.getResource(true, "freshdata", "function/extra.mcfunction") == null, "i684 restore removes added key");

        // Atomic rejection on non-reloadable path in batch.
        Map<String, byte[]> badBatch = new LinkedHashMap<String, byte[]>();
        badBatch.put("data/demo/recipe/torch.json", recV1.getBytes(StandardCharsets.UTF_8));
        badBatch.put("data/demo/worldgen/biome/ash.json", "{}".getBytes(StandardCharsets.UTF_8));
        expectIae(() -> vp.applyDevDataOverrides(badBatch, null), "i684 batch with worldgen rejected");
        checkStr(recV2, vp.getResource(true, "demo", "recipe/torch.json"), "i684 failed batch leaves prior override");
        expectIae(() -> vp.removeDevDataOverride("assets/demo/a.png"), "i684 removeDevDataOverride rejects assets/");

        // clearDevDataOverrides preserves client asset overrides and restores base digest.
        vp.putDevAssetOverride("assets/demo/lang/en_us.json", "{}".getBytes(StandardCharsets.UTF_8));
        vp.clearDevDataOverrides();
        checkEq(0, vp.devDataOverrideCount(), "i684 cleared data count 0");
        checkEq(0L, vp.devDataOverrideBytes(), "i684 cleared data bytes 0");
        checkEq(1, vp.devAssetOverrideCount(), "i684 client asset override preserved");
        check(!vp.getNamespaces(true).contains("freshdata"), "i684 dev-only ns dropped");
        checkEq(baseDigest, vp.serverDataDigestHex(), "i684 digest restored after clear");

        // 4. Per-file (16 MiB) and total (64 MiB) caps + clear() drops both.
        boolean fileCap = false;
        try {
            vp.putDevDataOverride("data/demo/structure/big.nbt", new byte[VirtualPackV2.MAX_DEV_OVERRIDE_FILE_BYTES + 1]);
        } catch (VirtualPackV2.DevAssetLimitException expected) {
            fileCap = true;
        }
        check(fileCap && vp.devDataOverrideCount() == 0, "i684 per-file 16 MiB cap");
        byte[] chunk16 = new byte[VirtualPackV2.MAX_DEV_OVERRIDE_FILE_BYTES];
        for (int i = 0; i < 4; i++) {
            vp.putDevDataOverride("data/demo/structure/s" + i + ".nbt", chunk16);
        }
        boolean totalCap = false;
        try {
            vp.putDevDataOverride("data/demo/structure/s4.nbt", new byte[1]);
        } catch (VirtualPackV2.DevAssetLimitException expected) {
            totalCap = true;
        }
        check(totalCap && vp.devDataOverrideCount() == 4, "i684 total 64 MiB cap");
        vp.clear();
        checkEq(0, vp.devDataOverrideCount(), "i684 clear() drops data overrides");
        checkEq(0L, vp.devDataOverrideBytes(), "i684 clear() resets data bytes");
        checkEq(0, vp.devAssetOverrideCount(), "i684 clear() drops asset overrides");
    }

    private static void testIssue341DevAssetValidation() {
        // Valid JSON objects across structured Minecraft asset paths.
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/models/block/cube.json",
            "{\"parent\":\"minecraft:block/cube_all\"}".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid model json");
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/blockstates/cube.json",
            "{\"variants\":{\"\":{\"model\":\"devprobe:block/cube\"}}}".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid blockstate json");
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/items/cube.json",
            "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"devprobe:block/cube\"}}".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid item json");
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/lang/en_us.json",
            "{\"block.devprobe.cube\":\"Cube\"}".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid lang json");
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/sounds.json",
            "{\"ping\":{\"sounds\":[\"devprobe:ping\"]}}".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid sounds.json");
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/textures/block/cube.png.mcmeta",
            "{\"animation\":{\"frametime\":2}}".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid mcmeta");
        // Non-object JSON is allowed for unstructured paths such as texts/credits.json.
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/minecraft/texts/credits.json",
            "[{\"section\":\"Thanks\"}]".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid credits.json array");
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/custom/list.json",
            "[1, 2, 3]".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 valid custom json array");

        // #906: marrow:entity_item item definitions (minecraft:special and standalone with/without base).
        VirtualPackV2.DevAssetInspection eiSpecial = VirtualPackV2.inspectDevAsset(
            "assets/demo/items/catcher_special.json",
            ("{\"model\":{\"type\":\"minecraft:special\",\"base\":\"demo:item/catcher\","
                + "\"model\":{\"type\":\"marrow:entity_item\",\"entity_key\":\"marrow:entity_preview\","
                + "\"scale\":0.6,\"offset\":[0,0,0.2],\"rotation\":[15,-35,0]}}}")
                .getBytes(StandardCharsets.UTF_8));
        check(eiSpecial.error == null && eiSpecial.referencedModels.contains("demo:item/catcher"),
            "i906 minecraft:special marrow:entity_item extracts base ref: err=" + eiSpecial.error
                + " refs=" + eiSpecial.referencedModels);
        VirtualPackV2.DevAssetInspection eiStandalone = VirtualPackV2.inspectDevAsset(
            "assets/demo/items/catcher_standalone.json",
            "{\"model\":{\"type\":\"marrow:entity_item\",\"base\":\"demo:item/vial\",\"scale\":0.5}}"
                .getBytes(StandardCharsets.UTF_8));
        check(eiStandalone.error == null && eiStandalone.referencedModels.contains("demo:item/vial"),
            "i906 standalone marrow:entity_item extracts base ref: err=" + eiStandalone.error
                + " refs=" + eiStandalone.referencedModels);
        VirtualPackV2.DevAssetInspection eiNoBase = VirtualPackV2.inspectDevAsset(
            "assets/demo/items/catcher_bare.json",
            "{\"model\":{\"type\":\"marrow:entity_item\"}}".getBytes(StandardCharsets.UTF_8));
        check(eiNoBase.error == null && eiNoBase.referencedModels.isEmpty(),
            "i906 bare marrow:entity_item valid with no model refs: err=" + eiNoBase.error
                + " refs=" + eiNoBase.referencedModels);

        // Half-saved JSON from #341 repro: {"parent":
        String halfErr = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/models/block/cube.json",
            "{\"parent\":".getBytes(StandardCharsets.UTF_8));
        check(halfErr != null
            && halfErr.startsWith("invalid JSON in assets/devprobe/models/block/cube.json:")
            && halfErr.contains("line 1 column 11"),
            "i341 half-saved model rejected with line/col: " + halfErr);

        // Trailing garbage, trailing comma, empty/whitespace, invalid UTF-8, multiline error line/col.
        String trailErr = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/models/block/cube.json",
            "{\"a\":1} trailing".getBytes(StandardCharsets.UTF_8));
        check(trailErr != null && trailErr.contains("trailing content") && trailErr.contains("line 1 column 9"),
            "i341 trailing garbage rejected: " + trailErr);
        String commaErr = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/models/block/cube.json",
            "{\n  \"a\": 1,\n}".getBytes(StandardCharsets.UTF_8));
        check(commaErr != null && commaErr.contains("line 3 column 1"),
            "i341 trailing comma rejected: " + commaErr);
        String emptyErr = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/models/block/cube.json", new byte[0]);
        check(emptyErr != null && emptyErr.contains("empty file"), "i341 empty json rejected: " + emptyErr);
        String wsErr = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/models/block/cube.json", "  \r\n\t ".getBytes(StandardCharsets.UTF_8));
        check(wsErr != null && wsErr.contains("empty file"), "i341 whitespace json rejected: " + wsErr);
        String utf8Err = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/lang/en_us.json", new byte[] { '{', '"', 'a', '"', ':', '"', (byte) 0xFF, '"', '}' });
        check(utf8Err != null && utf8Err.contains("invalid UTF-8"), "i341 invalid UTF-8 rejected: " + utf8Err);

        // Invalid .mcmeta and non-object roots for structured asset JSONs.
        String badMcmeta = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/textures/block/cube.png.mcmeta",
            "{\"animation\":".getBytes(StandardCharsets.UTF_8));
        check(badMcmeta != null && badMcmeta.contains("invalid JSON in assets/devprobe/textures/block/cube.png.mcmeta"),
            "i341 truncated mcmeta rejected: " + badMcmeta);
        String arrMcmeta = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/textures/block/cube.png.mcmeta",
            "[]".getBytes(StandardCharsets.UTF_8));
        check(arrMcmeta != null && arrMcmeta.contains("expected a JSON object"),
            "i341 array mcmeta rejected: " + arrMcmeta);
        for (String objPath : new String[] {
            "assets/devprobe/models/block/cube.json",
            "assets/devprobe/blockstates/cube.json",
            "assets/devprobe/items/cube.json",
            "assets/devprobe/lang/en_us.json",
            "assets/devprobe/sounds.json",
            "assets/devprobe/font/default.json",
            "assets/devprobe/atlases/blocks.json",
            "assets/devprobe/particles/spark.json"
        }) {
            String err = VirtualPackV2.validateDevAssetBytes(objPath, "[]".getBytes(StandardCharsets.UTF_8));
            check(err != null && err.contains("expected a JSON object"),
                "i341 non-object rejected for " + objPath + ": " + err);
        }

        // lang/*.json rejects object/array/null translation values (which crash Language.loadFromJson).
        String badLangObj = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/lang/en_us.json",
            "{\"k\":{\"nested\":1}}".getBytes(StandardCharsets.UTF_8));
        check(badLangObj != null && badLangObj.contains("must be a string"),
            "i341 lang object value rejected: " + badLangObj);
        String badLangNull = VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/lang/en_us.json",
            "{\"k\":null}".getBytes(StandardCharsets.UTF_8));
        check(badLangNull != null && badLangNull.contains("must be a string"),
            "i341 lang null value rejected: " + badLangNull);

        // Model reference extraction normalizes implicit minecraft: namespace.
        VirtualPackV2.DevAssetInspection mi = VirtualPackV2.inspectDevAsset(
            "assets/devprobe/models/block/cube.json",
            "{\"parent\":\"block/nope\"}".getBytes(StandardCharsets.UTF_8));
        check(mi.error == null && mi.referencedModels.equals(List.of("minecraft:block/nope")),
            "i341 model parent ref normalized: " + mi.referencedModels);

        // PNG validation: valid 1x1, empty, bad sig, truncated IHDR, zero dims, missing IDAT, truncated/missing IEND.
        byte[] goodPng = minimalValid1x1Png();
        String pngPath = "assets/devprobe/textures/block/cube.png";
        check(VirtualPackV2.validateDevAssetBytes(pngPath, goodPng) == null, "i341 valid 1x1 png accepted");
        check(VirtualPackV2.validateDevAssetBytes(pngPath, new byte[0]) != null, "i341 empty png rejected");
        check(VirtualPackV2.validateDevAssetBytes(pngPath, "not-a-png-file".getBytes(StandardCharsets.UTF_8)) != null,
            "i341 bad png signature rejected");
        check(VirtualPackV2.validateDevAssetBytes(pngPath, Arrays.copyOf(goodPng, 20)) != null,
            "i341 truncated IHDR rejected");
        check(VirtualPackV2.validateDevAssetBytes(pngPath, Arrays.copyOf(goodPng, 33)) != null,
            "i341 IHDR-only png rejected");
        check(VirtualPackV2.validateDevAssetBytes(pngPath, Arrays.copyOf(goodPng, goodPng.length - 12)) != null,
            "i341 missing IEND png rejected");
        check(VirtualPackV2.validateDevAssetBytes(pngPath, Arrays.copyOf(goodPng, goodPng.length - 3)) != null,
            "i341 truncated IEND png rejected");
        byte[] zeroW = goodPng.clone();
        zeroW[16] = 0; zeroW[17] = 0; zeroW[18] = 0; zeroW[19] = 0;
        String zwErr = VirtualPackV2.validateDevAssetBytes(pngPath, zeroW);
        check(zwErr != null && zwErr.contains("invalid dimensions"), "i341 zero-width png rejected: " + zwErr);
        byte[] zeroH = goodPng.clone();
        zeroH[20] = 0; zeroH[21] = 0; zeroH[22] = 0; zeroH[23] = 0;
        String zhErr = VirtualPackV2.validateDevAssetBytes(pngPath, zeroH);
        check(zhErr != null && zhErr.contains("invalid dimensions"), "i341 zero-height png rejected: " + zhErr);
        byte[] noIdat = new byte[33 + 12];
        System.arraycopy(goodPng, 0, noIdat, 0, 33);
        System.arraycopy(goodPng, goodPng.length - 12, noIdat, 33, 12);
        String niErr = VirtualPackV2.validateDevAssetBytes(pngPath, noIdat);
        check(niErr != null && niErr.contains("missing IDAT"), "i341 png without IDAT rejected: " + niErr);
        // Corrupt IDAT payload with intact chunk framing passes header validation (caught at reload time).
        byte[] corruptIdat = goodPng.clone();
        corruptIdat[42] ^= (byte) 0xFF;
        check(VirtualPackV2.validateDevAssetBytes(pngPath, corruptIdat) == null,
            "i341 corrupt-IDAT framed png proceeds to reload-time check");

        // Non-JSON/PNG assets (e.g. .txt) pass pre-validation cleanly.
        check(VirtualPackV2.validateDevAssetBytes(
            "assets/devprobe/texts/splashes.txt", "Hello!\n".getBytes(StandardCharsets.UTF_8)) == null,
            "i341 txt asset allowed");
    }

    private static void testMc264EmptyAnimationFrames() {
        String empty = "{\"animation\":{\"interpolate\":true,\"frametime\":6,\"frames\":[]}}";
        String listed = "{\"animation\":{\"frames\":[1,0]}}";
        String plain = "{\"animation\":{\"frametime\":2}}";
        VfsSection vfs = buildVfs(
            entry("assets/demo/textures/item/empty.png.mcmeta", empty),
            entry("assets/demo/textures/item/listed.png.mcmeta", listed),
            entry("assets/demo/textures/item/plain.png.mcmeta", plain)
        );
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, buildMinimalMcnt("demo:item"));

        VirtualPackV2 vp264 = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp264.mountClotImage(0, clot, true);
        checkStr("{\"animation\":{\"interpolate\":true,\"frametime\":6}}",
            vp264.getResource(false, "demo", "textures/item/empty.png.mcmeta"), "26.4.1 empty frames dropped");
        checkStr(listed, vp264.getResource(false, "demo", "textures/item/listed.png.mcmeta"), "26.4.1 listed frames kept");
        checkStr(plain, vp264.getResource(false, "demo", "textures/item/plain.png.mcmeta"), "26.4.1 mcmeta without frames kept");
        checkStr(empty, vp264.getRaw("assets/demo/textures/item/empty.png.mcmeta"), "getRaw keeps the original mcmeta");

        VirtualPackV2 vp26 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp26.mountClotImage(0, clot, true);
        checkStr(empty, vp26.getResource(false, "demo", "textures/item/empty.png.mcmeta"), "26.1.2 mcmeta untouched");
    }

    private static void testMc264BlockstateAdaptation() {
        String[] ids = {
            "demo:plain_box",
            "demo:monitor",
            "demo:horiz_detector",
            "demo:connector6",
            "demo:bars",
            "demo:controller"
        };
        int[] bits = {
            0,
            McntDefs.STATE_ACTIVE,
            McntDefs.STATE_FACING | McntDefs.STATE_LIT,
            McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING,
            0,
            0
        };
        byte[] mcnt = buildMcntWithBlockStates(ids, bits);

        String plainBs = "{\"variants\":{"
            + "\"facing=east,powered=true\":{\"model\":\"demo:block/box_on\",\"y\":90},"
            + "\"facing=north,powered=false\":{\"model\":\"demo:block/box_off\"},"
            + "\"facing=south,powered=false\":{\"model\":\"demo:block/box_off\",\"y\":180}}}";
        String monitorBs = "{\"variants\":{"
            + "\"active=false,direction=east\":{\"model\":\"demo:block/mon_off\",\"y\":90},"
            + "\"active=false,direction=north\":{\"model\":\"demo:block/mon_off\"},"
            + "\"active=true,direction=east\":{\"model\":\"demo:block/mon_on\",\"y\":90},"
            + "\"active=true,direction=north\":{\"model\":\"demo:block/mon_on\"}}}";
        String horizBs = "{\"variants\":{"
            + "\"facing=up,powered=false\":{\"model\":\"demo:block/det_up\"},"
            + "\"facing=north,powered=false\":{\"model\":\"demo:block/det_n\"},"
            + "\"facing=north,powered=true\":{\"model\":\"demo:block/det_n_on\"},"
            + "\"facing=south,powered=false\":{\"model\":\"demo:block/det_s\",\"y\":180}}}";
        String conn6Bs = "{\"variants\":{"
            + "\"facing=down\":{\"model\":\"demo:block/conn\"},"
            + "\"facing=up\":{\"model\":\"demo:block/conn\",\"x\":180},"
            + "\"facing=north\":{\"model\":\"demo:block/conn\",\"x\":-90}}}";
        String barsBs = "{\"multipart\":["
            + "{\"apply\":{\"model\":\"demo:block/bars_post\"}},"
            + "{\"when\":{\"north\":\"true\"},\"apply\":{\"model\":\"demo:block/bars_side\"}},"
            + "{\"when\":{\"north\":\"false\"},\"apply\":{\"model\":\"demo:block/bars_noside\"}}]}";
        String ctrlBs = "{\"multipart\":["
            + "{\"when\":{\"energy_type\":\"off\"},\"apply\":{\"model\":\"demo:block/ctrl_off\"}},"
            + "{\"when\":{\"energy_type\":\"on\"},\"apply\":{\"model\":\"demo:block/ctrl_on\"}}]}";

        VfsSection vfs = buildVfs(
            entry("assets/demo/blockstates/plain_box.json", plainBs),
            entry("assets/demo/blockstates/monitor.json", monitorBs),
            entry("assets/demo/blockstates/horiz_detector.json", horizBs),
            entry("assets/demo/blockstates/connector6.json", conn6Bs),
            entry("assets/demo/blockstates/bars.json", barsBs),
            entry("assets/demo/blockstates/controller.json", ctrlBs)
        );
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, clot, true);

        checkStr(
            "{\"variants\":{\"\":{\"model\":\"demo:block/box_off\"}}}",
            vp.getResource(false, "demo", "blockstates/plain_box.json"),
            "0-bit block projects to north/false default variant"
        );
        checkStr(
            "{\"variants\":{\"active=false\":{\"model\":\"demo:block/mon_off\"},\"active=true\":{\"model\":\"demo:block/mon_on\"}}}",
            vp.getResource(false, "demo", "blockstates/monitor.json"),
            "STATE_ACTIVE block keeps active and drops unknown direction (preferring north)"
        );
        String gotHoriz = new String(vp.getResource(false, "demo", "blockstates/horiz_detector.json"), StandardCharsets.UTF_8);
        check(!gotHoriz.contains("facing=up"), "horizontal facing drops facing=up: " + gotHoriz);
        check(gotHoriz.contains("\"facing=north\":{\"model\":\"demo:block/det_n\"}"), "horizontal facing keeps north/false: " + gotHoriz);
        check(gotHoriz.contains("\"facing=south\":{\"model\":\"demo:block/det_s\",\"y\":180}"), "horizontal facing keeps south: " + gotHoriz);

        checkStr(
            conn6Bs,
            vp.getResource(false, "demo", "blockstates/connector6.json"),
            "STATE_FACING_6 blockstate passes through unchanged"
        );
        checkStr(
            "{\"multipart\":[{\"apply\":{\"model\":\"demo:block/bars_post\"}},{\"apply\":{\"model\":\"demo:block/bars_noside\"}}]}",
            vp.getResource(false, "demo", "blockstates/bars.json"),
            "multipart drops north=true and unwraps north=false on 0-bit block"
        );
        checkStr(
            "{\"multipart\":[{\"apply\":{\"model\":\"demo:block/ctrl_off\"}}]}",
            vp.getResource(false, "demo", "blockstates/controller.json"),
            "multipart keeps energy_type=off default on 0-bit block"
        );

        // Flattened single-variant / unoriented blockstates expand to match registered facing or axis.
        String[] expIds = {
            "demo:smelter",
            "demo:lit_smelter",
            "demo:barrel6",
            "demo:laser6",
            "demo:observer6",
            "demo:pillar",
            "demo:weighted"
        };
        int[] expBits = {
            McntDefs.STATE_FACING | McntDefs.STATE_LIT,
            McntDefs.STATE_FACING | McntDefs.STATE_LIT,
            McntDefs.STATE_FACING_6 | McntDefs.STATE_OPEN,
            McntDefs.STATE_FACING_6,
            McntDefs.STATE_FACING_6,
            McntDefs.STATE_AXIS,
            McntDefs.STATE_FACING
        };
        byte[] expMcnt = buildMcntWithBlockStates(expIds, expBits);
        VfsSection expVfs = buildVfs(
            entry("assets/demo/blockstates/smelter.json",
                "{\"variants\":{\"\":{\"model\":\"demo:block/smelter\"}}}"),
            entry("assets/demo/blockstates/lit_smelter.json",
                "{\"variants\":{\"lit=false\":{\"model\":\"demo:block/s_off\"},\"lit=true\":{\"model\":\"demo:block/s_on\"}}}"),
            entry("assets/demo/blockstates/barrel6.json",
                "{\"variants\":{\"\":{\"model\":\"demo:block/barrel\",\"x\":90}}}"),
            entry("assets/demo/blockstates/laser6.json",
                "{\"variants\":{\"\":{\"model\":\"demo:block/laser\",\"x\":-90,\"y\":180}}}"),
            entry("assets/demo/blockstates/observer6.json",
                "{\"variants\":{\"\":{\"model\":\"demo:block/obs\"}}}"),
            entry("assets/demo/blockstates/pillar.json",
                "{\"variants\":{\"\":{\"model\":\"demo:block/pillar\"}}}"),
            entry("assets/demo/blockstates/weighted.json",
                "{\"variants\":{\"\":[{\"model\":\"demo:block/a\",\"weight\":2},{\"model\":\"demo:block/b\"}]}}")
        );
        VirtualPackV2 expVp = new VirtualPackV2(HostAbi.MC_26_4_1);
        expVp.mountClotImage(0, buildClotImageWithMcnt(expVfs.vfs, expVfs.count, expVfs.arena, expMcnt), true);

        checkStr(
            "{\"variants\":{"
                + "\"facing=north\":{\"model\":\"demo:block/smelter\"},"
                + "\"facing=east\":{\"model\":\"demo:block/smelter\",\"y\":90},"
                + "\"facing=south\":{\"model\":\"demo:block/smelter\",\"y\":180},"
                + "\"facing=west\":{\"model\":\"demo:block/smelter\",\"y\":270}}}",
            expVp.getResource(false, "demo", "blockstates/smelter.json"),
            "STATE_FACING expands empty variant to 4 cardinal rotations"
        );
        String gotLit = new String(expVp.getResource(false, "demo", "blockstates/lit_smelter.json"), StandardCharsets.UTF_8);
        check(gotLit.contains("\"facing=south,lit=false\":{\"model\":\"demo:block/s_off\",\"y\":180}"), "lit=false south: " + gotLit);
        check(gotLit.contains("\"facing=west,lit=true\":{\"model\":\"demo:block/s_on\",\"y\":270}"), "lit=true west: " + gotLit);
        checkStr(
            "{\"variants\":{"
                + "\"facing=north\":{\"model\":\"demo:block/barrel\",\"x\":90},"
                + "\"facing=east\":{\"model\":\"demo:block/barrel\",\"x\":90,\"y\":90},"
                + "\"facing=south\":{\"model\":\"demo:block/barrel\",\"x\":90,\"y\":180},"
                + "\"facing=west\":{\"model\":\"demo:block/barrel\",\"x\":90,\"y\":270},"
                + "\"facing=up\":{\"model\":\"demo:block/barrel\"},"
                + "\"facing=down\":{\"model\":\"demo:block/barrel\",\"x\":180}}}",
            expVp.getResource(false, "demo", "blockstates/barrel6.json"),
            "STATE_FACING_6 composes base x=90 like vanilla barrel"
        );
        String gotLaser = new String(expVp.getResource(false, "demo", "blockstates/laser6.json"), StandardCharsets.UTF_8);
        check(gotLaser.contains("\"facing=north\":{\"model\":\"demo:block/laser\",\"x\":270,\"y\":180}"), "laser north: " + gotLaser);
        check(gotLaser.contains("\"facing=south\":{\"model\":\"demo:block/laser\",\"x\":270}"), "laser south: " + gotLaser);
        check(gotLaser.contains("\"facing=up\":{\"model\":\"demo:block/laser\",\"y\":180}"), "laser up: " + gotLaser);
        check(gotLaser.contains("\"facing=down\":{\"model\":\"demo:block/laser\",\"x\":180,\"y\":180}"), "laser down: " + gotLaser);
        String gotObs = new String(expVp.getResource(false, "demo", "blockstates/observer6.json"), StandardCharsets.UTF_8);
        check(gotObs.contains("\"facing=up\":{\"model\":\"demo:block/obs\",\"x\":270}"), "observer up: " + gotObs);
        check(gotObs.contains("\"facing=down\":{\"model\":\"demo:block/obs\",\"x\":90}"), "observer down: " + gotObs);
        checkStr(
            "{\"variants\":{"
                + "\"axis=y\":{\"model\":\"demo:block/pillar\"},"
                + "\"axis=z\":{\"model\":\"demo:block/pillar\",\"x\":90},"
                + "\"axis=x\":{\"model\":\"demo:block/pillar\",\"x\":90,\"y\":90}}}",
            expVp.getResource(false, "demo", "blockstates/pillar.json"),
            "STATE_AXIS expands empty variant to y/z/x"
        );
        String gotWeighted = new String(expVp.getResource(false, "demo", "blockstates/weighted.json"), StandardCharsets.UTF_8);
        check(gotWeighted.contains("\"facing=east\":[{\"model\":\"demo:block/a\",\"weight\":2,\"y\":90},{\"model\":\"demo:block/b\",\"y\":90}]"), "weighted east: " + gotWeighted);
    }

    private static byte[] buildMcntWithEntities(String... entityIds) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[entityIds.length];
        int[] lens = new int[entityIds.length];
        for (int i = 0; i < entityIds.length; i++) {
            byte[] b = entityIds[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int entOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = entOff + entityIds.length * McntDefs.STRIDE_ENTITY;
        int total = poolOff + poolBytes.length;
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, McntDefs.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, McntDefs.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 12, McntDefs.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int entDir = McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * McntDefs.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, entDir, entityIds.length == 0 ? 0 : entOff);
        Xxh64.putLe32(mcnt, entDir + 4, entityIds.length);
        Xxh64.putLe32(mcnt, entDir + 8, McntDefs.STRIDE_ENTITY);
        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, itemDir + 8, ItemDef88.STRIDE);
        for (int i = 0; i < entityIds.length; i++) {
            int rec = entOff + i * McntDefs.STRIDE_ENTITY;
            HostCoreRuntime.putLe64(mcnt, rec, Xxh64.hash(entityIds[i]));
            Xxh64.putLe32(mcnt, rec + 8, offs[i]);
            Xxh64.putLe32(mcnt, rec + 12, lens[i]);
            Xxh64.putLe32(mcnt, rec + 16, Float.floatToRawIntBits(0.6f));
            Xxh64.putLe32(mcnt, rec + 20, Float.floatToRawIntBits(1.0f));
            Xxh64.putLe32(mcnt, rec + 28, Float.floatToRawIntBits(20.0f));
        }
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        return mcnt;
    }

    private static byte[] buildMcntWithBlockBases(String[] blockIds, int[] stateBits, int[] baseKinds) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[blockIds.length];
        int[] lens = new int[blockIds.length];
        int baseCount = 0;
        for (int i = 0; i < blockIds.length; i++) {
            byte[] b = blockIds[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
            if (baseKinds[i] != 0) {
                baseCount++;
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = blkOff + blockIds.length * McntDefs.STRIDE_BLOCK;
        int mblbOff = (poolOff + poolBytes.length + 7) & ~7;
        int total = baseCount == 0
            ? (poolOff + poolBytes.length)
            : (mblbOff + McntDefs.MBLB_HEADER_BYTES + baseCount * McntDefs.STRIDE_BLOCK_BASE);
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, ItemDef88.MCNT_VERSION);
        if (baseCount > 0) {
            Xxh64.putLe32(mcnt, 8, McntDefs.MCNT_FLAG_BLOCK_BASES);
        }
        Xxh64.putLe32(mcnt, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int blkDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, blkDir, blkOff);
        Xxh64.putLe32(mcnt, blkDir + 4, blockIds.length);
        Xxh64.putLe32(mcnt, blkDir + 8, McntDefs.STRIDE_BLOCK);
        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, itemDir + 8, ItemDef88.STRIDE);
        for (int i = 0; i < blockIds.length; i++) {
            int rec = blkOff + i * McntDefs.STRIDE_BLOCK;
            HostCoreRuntime.putLe64(mcnt, rec, Xxh64.hash(blockIds[i]));
            Xxh64.putLe32(mcnt, rec + 8, offs[i]);
            Xxh64.putLe32(mcnt, rec + 12, lens[i]);
            mcnt[rec + 28] = (byte) McntDefs.TOOL_PICKAXE;
            mcnt[rec + 30] = (byte) (stateBits[i] & 0xFF);
            mcnt[rec + 31] = (byte) ((stateBits[i] >>> 8) & 0xFF);
        }
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        if (baseCount > 0) {
            Xxh64.putLe32(mcnt, McntDefs.MCNT_MBLB_DIR_EXT_OFF, mblbOff);
            Xxh64.putLe32(mcnt, mblbOff, McntDefs.MBLB_MAGIC);
            Xxh64.putLe32(mcnt, mblbOff + 4, baseCount);
            Xxh64.putLe32(mcnt, mblbOff + 8, McntDefs.STRIDE_BLOCK_BASE);
            Xxh64.putLe32(mcnt, mblbOff + 12, McntDefs.MBLB_VERSION);
            int bi = 0;
            for (int i = 0; i < blockIds.length; i++) {
                if (baseKinds[i] == 0) {
                    continue;
                }
                int rec = mblbOff + McntDefs.MBLB_HEADER_BYTES + bi * McntDefs.STRIDE_BLOCK_BASE;
                Xxh64.putLe32(mcnt, rec, i);
                mcnt[rec + 4] = (byte) baseKinds[i];
                bi++;
            }
        }
        return mcnt;
    }

    private static void testMultiSlotAtlasMerge() throws IOException {
        String soloPretty = "{\n  \"sources\": [\n    {\"type\": \"minecraft:single\", \"resource\": \"alpha:p/spark\"}\n  ]\n}\n";
        String blocks0 = "{\"sources\":["
            + "{\"type\":\"marrow:concentric_rings\",\"source\":\"minecraft:block/oak_log_top\",\"sprite\":\"dt:block/oak\",\"scale\":3,\"border\":0},"
            + "{\"type\":\"minecraft:directory\",\"source\":\"slots\",\"prefix\":\"slots/\"}"
            + "]}";
        String blocks1 = "{\"sources\":["
            + "{\"prefix\":\"slots/\",\"source\":\"slots\",\"type\":\"minecraft:directory\"},"
            + "{\"type\":\"minecraft:single\",\"resource\":\"sw:block/extra\"}"
            + "]}";
        String items0 = "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"a:entity/chest\"}]}";
        String items1 = "{\"sources\":[{\"type\":\"minecraft:directory\",\"source\":\"entity/wearable\",\"prefix\":\"entity/wearable/\"}]}";
        String gui0 = "{\"sources\":[{\"type\":\"minecraft:directory\",\"source\":\"hud\",\"prefix\":\"hud/\"}]}";
        String gui1 = "{\"sources\":[{\"type\":\"minecraft:filter\",\"pattern\":{\"path\":\"hud/old\"}}]}";
        String gui255 = "{\"sources\":[{\"prefix\":\"hud/\",\"type\":\"minecraft:directory\",\"source\":\"hud\"}]}";
        String sounds0 = "{\n  \"s.a\": {\"sounds\": []}\n}";
        String sounds1 = "{\"s.b\": {\"sounds\": []}}";

        // 1-slot fast path: byte-identical and uncached.
        VirtualPackV2 vpSingle = new VirtualPackV2(HostAbi.MC_26_4_1);
        VfsSection only = buildVfs(entry("assets/minecraft/atlases/particles.json", soloPretty));
        vpSingle.mountSlot(0, only.vfs, only.arena);
        checkStr(soloPretty, vpSingle.getResource(false, "minecraft", "atlases/particles.json"), "1-slot atlas byte-identical");
        checkEq(0, vpSingle.mergedAtlasCacheSize(), "1-slot atlas not cached");

        // Multi-slot setup (slots 0, 1, 255), including legacy colon key in slot 255.
        VfsSection s0 = buildVfs(
            entry("assets/minecraft/atlases/blocks.json", blocks0),
            entry("assets/minecraft/atlases/items.json", items0),
            entry("assets/minecraft/atlases/gui.json", gui0),
            entry("assets/minecraft/atlases/chests.json", "{not-json"),
            entry("assets/minecraft/atlases/paintings.json", "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"leak:x\"},42]}"),
            entry("assets/minecraft/atlases/shulker_boxes.json", "{}"),
            entry("assets/minecraft/atlases/banner_patterns.json", "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"\\uD800\"}]}"),
            entry("assets/minecraft/atlases/shield_patterns.json", "{bad0"),
            entry("assets/demo/atlases/sub/custom.json", "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"demo:sub/a\"}]}"),
            entry("assets/minecraft/sounds.json", sounds0)
        );
        VfsSection s1 = buildVfs(
            entry("assets/minecraft/atlases/blocks.json", blocks1),
            entry("assets/minecraft/atlases/items.json", items1),
            entry("assets/minecraft/atlases/gui.json", gui1),
            entry("assets/minecraft/atlases/particles.json", soloPretty),
            entry("assets/minecraft/atlases/chests.json", "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"ok:chest\"}]}"),
            entry("assets/minecraft/atlases/paintings.json", "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"ok:paint\"}]}"),
            entry("assets/minecraft/atlases/shulker_boxes.json", "{\"sources\":[]}"),
            entry("assets/minecraft/atlases/banner_patterns.json", "{\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"ok:banner\"}]}"),
            entry("assets/minecraft/atlases/shield_patterns.json", "{bad1"),
            entry("assets/demo/atlases/sub/custom.json", "{\"replace\":true,\"sources\":[{\"type\":\"minecraft:single\",\"resource\":\"demo:sub/b\"}]}"),
            entry("assets/minecraft/sounds.json", sounds1)
        );
        VfsSection s255 = buildVfs(
            entry("minecraft:atlases/gui.json", gui255)
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, s0.vfs, s0.arena);
        vp.mountSlot(1, s1.vfs, s1.arena);
        vp.mountSlot(255, s255.vfs, s255.arena);

        String expectedBlocks = "{\"sources\":["
            + "{\"border\":0,\"scale\":3,\"source\":\"minecraft:block/oak_log_top\",\"sprite\":\"dt:block/oak\",\"type\":\"marrow:concentric_rings\"},"
            + "{\"prefix\":\"slots/\",\"source\":\"slots\",\"type\":\"minecraft:directory\"},"
            + "{\"resource\":\"sw:block/extra\",\"type\":\"minecraft:single\"}"
            + "]}";
        String expectedItems = "{\"sources\":["
            + "{\"resource\":\"a:entity/chest\",\"type\":\"minecraft:single\"},"
            + "{\"prefix\":\"entity/wearable/\",\"source\":\"entity/wearable\",\"type\":\"minecraft:directory\"}"
            + "]}";
        String expectedGui = "{\"sources\":["
            + "{\"pattern\":{\"path\":\"hud/old\"},\"type\":\"minecraft:filter\"},"
            + "{\"prefix\":\"hud/\",\"source\":\"hud\",\"type\":\"minecraft:directory\"}"
            + "]}";
        String expectedSub = "{\"sources\":["
            + "{\"resource\":\"demo:sub/a\",\"type\":\"minecraft:single\"},"
            + "{\"resource\":\"demo:sub/b\",\"type\":\"minecraft:single\"}"
            + "]}";

        checkStr(expectedBlocks, vp.getResource(false, "minecraft", "atlases/blocks.json"), "multi-slot blocks.json merged & deduped");
        checkStr(blocks0, vp.getRaw("assets/minecraft/atlases/blocks.json"), "getRaw keeps slot 0 blocks.json");
        checkStr(expectedItems, vp.getResource(false, "minecraft", "atlases/items.json"), "multi-slot items.json merged");
        checkStr(expectedGui, vp.getResource(false, "minecraft", "atlases/gui.json"), "multi-slot gui.json last-seen dedup across filter + colon key");
        checkStr(soloPretty, vp.getResource(false, "minecraft", "atlases/particles.json"), "single-hit atlas stays byte-identical");
        checkStr(expectedSub, vp.getResource(false, "demo", "atlases/sub/custom.json"), "nested custom atlas merged and replace ignored");

        // Malformed inputs skipped atomically; all-malformed returns slot 0 raw without caching.
        checkStr("{\"sources\":[{\"resource\":\"ok:chest\",\"type\":\"minecraft:single\"}]}",
            vp.getResource(false, "minecraft", "atlases/chests.json"), "syntax error atlas skipped");
        checkStr("{\"sources\":[{\"resource\":\"ok:paint\",\"type\":\"minecraft:single\"}]}",
            vp.getResource(false, "minecraft", "atlases/paintings.json"), "non-object source entry skipped atomically");
        checkStr("{\"sources\":[]}",
            vp.getResource(false, "minecraft", "atlases/shulker_boxes.json"), "missing sources skipped, empty valid kept");
        checkStr("{\"sources\":[{\"resource\":\"ok:banner\",\"type\":\"minecraft:single\"}]}",
            vp.getResource(false, "minecraft", "atlases/banner_patterns.json"), "unpaired surrogate atlas skipped");
        int cacheBeforeBad = vp.mergedAtlasCacheSize();
        checkStr("{bad0", vp.getResource(false, "minecraft", "atlases/shield_patterns.json"), "all-malformed atlas returns slot 0 raw");
        checkEq(cacheBeforeBad, vp.mergedAtlasCacheSize(), "all-malformed atlas not cached");
        checkStr(sounds0, vp.getResource(false, "minecraft", "sounds.json"), "non-atlas sounds.json stays first-wins");

        // listResources returns merged atlas bytes.
        Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources(false, "minecraft", "atlases", (rel, bytes) ->
            listed.put(rel, new String(bytes, StandardCharsets.UTF_8)));
        checkEq(expectedBlocks, listed.get("atlases/blocks.json"), "listResources merged blocks.json");
        checkEq(expectedItems, listed.get("atlases/items.json"), "listResources merged items.json");
        checkEq(expectedGui, listed.get("atlases/gui.json"), "listResources merged gui.json");
        checkEq(soloPretty, listed.get("atlases/particles.json"), "listResources single-hit particles.json");

        // Cache invalidation on invalidateIndex and unmountSlot.
        vp.invalidateIndex();
        checkEq(0, vp.mergedAtlasCacheSize(), "invalidateIndex clears mergedAtlasCache");
        checkStr(expectedItems, vp.getResource(false, "minecraft", "atlases/items.json"), "re-merged after invalidateIndex");
        vp.unmountSlot(0);
        checkEq(0, vp.mergedAtlasCacheSize(), "unmountSlot clears mergedAtlasCache");
        checkStr(items1, vp.getResource(false, "minecraft", "atlases/items.json"), "down to 1 slot returns raw items1");

        // Multi-slot blocks.json combined with synthesized marrow_item_alias entry and a malformed slot.
        VirtualPackV2 vpAlias = new VirtualPackV2(HostAbi.MC_26_4_1);
        VfsSection a0 = buildVfs(
            entry("assets/minecraft/atlases/blocks.json", blocks0),
            entry("assets/demo/models/block/b.json", "{\"textures\":{\"particle\":\"demo:block/p\",\"t\":\"item/book\"}}")
        );
        VfsSection a1 = buildVfs(entry("assets/minecraft/atlases/blocks.json", blocks1));
        VfsSection a2 = buildVfs(entry("assets/minecraft/atlases/blocks.json", "{broken"));
        vpAlias.mountSlot(0, a0.vfs, a0.arena);
        vpAlias.mountSlot(1, a1.vfs, a1.arena);
        vpAlias.mountSlot(2, a2.vfs, a2.arena);
        String aliasOut = new String(vpAlias.getResource(false, "minecraft", "atlases/blocks.json"), StandardCharsets.UTF_8);
        check(aliasOut.contains("dt:block/oak"), "alias blocks.json keeps slot 0 ring source: " + aliasOut);
        check(aliasOut.contains("sw:block/extra"), "alias blocks.json keeps slot 1 extra source: " + aliasOut);
        check(aliasOut.contains("minecraft:block/marrow_item_alias/book"), "alias blocks.json appends book alias: " + aliasOut);
        int firstSlots = aliasOut.indexOf("\"slots/\"");
        int lastSlots = aliasOut.lastIndexOf("\"slots/\"");
        check(firstSlots > 0 && firstSlots == lastSlots, "alias blocks.json deduplicates slots/ directory: " + aliasOut);
    }

    private static void testMultiSlotLangMerge() throws IOException {
        String singlePretty = "{\n  \"item.enderio.only_fr\": \"Seul\"\n}\n";
        String en0 = "{\"z.only0\":\"Z0\",\"shared.all\":\"From0\",\"shared.01\":\"From0\",\"dup.in0\":\"old\",\"dup.in0\":\"new\"}";
        String en1 = "{\"m.only1\":\"M1\",\"shared.all\":\"From1\",\"shared.01\":\"From1\",\"shared.12\":\"From1\",\"dup.in0\":\"From1\"}";
        String en255 = "{\"a.only255\":\"A255\",\"shared.all\":\"From255\",\"shared.12\":\"From255\"}";

        // UTF-8 BOM, escapes, control chars, Unicode, and code-point order (U+E000 < U+1F525).
        String de0 = "\uFEFF{\"k.esc\":\"q=\\\" b=\\\\ n=\\n r=\\r t=\\t bs=\\b ff=\\f c=\\u0001\\u001f\","
            + "\"k.uni\":\"caf\\u00e9 \u65e5\u672c\u8a9e \\uD83D\\uDD25\","
            + "\"\uD83D\uDD25\":\"fire\"}";
        String de1 = "{\"\uE000\":\"pua\",\"k.uni\":\"shadowed\"}";

        String sounds0 = "{\n  \"s.a\": {\"sounds\": []}\n}";
        String sounds1 = "{\"s.b\": {\"sounds\": []}}";
        String nested0 = "{\"n.a\":\"0\"}";
        String nested1 = "{\"n.b\":\"1\"}";
        String dep0 = "{\"removed\":[\"old.a\"],\"renamed\":{}}";
        String dep1 = "{\"removed\":[\"old.b\"],\"renamed\":{}}";

        // 1-slot-mounted fast path: byte-identical, zero cache entries.
        VirtualPackV2 vpSingle = new VirtualPackV2(HostAbi.MC_26_4_1);
        VfsSection only = buildVfs(entry("assets/enderio/lang/fr_fr.json", singlePretty));
        vpSingle.mountSlot(0, only.vfs, only.arena);
        check(vpSingle.getResource(false, "enderio", "lang/missing.json") == null, "1-slot missing lang is null");
        checkStr(singlePretty, vpSingle.getResource(false, "enderio", "lang/fr_fr.json"), "1-slot lang byte-identical");
        checkEq(0, vpSingle.mergedLangCacheSize(), "1-slot lang not cached");

        // Multi-slot setup (slots 0, 1, 255), including legacy colon key in slot 255.
        VfsSection s0 = buildVfs(
            entry("assets/enderio/lang/en_us.json", en0),
            entry("assets/enderio/lang/de_de.json", de0),
            entry("assets/enderio/lang/es_es.json", " { } "),
            entry("assets/enderio/lang/it_it.json", "{not-json"),
            entry("assets/enderio/lang/pt_br.json", "{\"leak\":\"no\",\"num\":42}"),
            entry("assets/enderio/lang/pl_pl.json", "[\"not-obj\"]"),
            entry("assets/enderio/lang/nl_nl.json", "{\"leak\":\"no\"} trailing"),
            entry("assets/enderio/lang/sv_se.json", "{\"leak\":\"no\",\"s\":\"\\uD800\"}"),
            entryRaw("assets/enderio/lang/ko_kr.json".getBytes(StandardCharsets.UTF_8),
                new byte[] { '{', '"', 'a', '"', ':', '"', (byte) 0xFF, '"', '}' }),
            entry("assets/enderio/lang/ru_ru.json", "{bad0"),
            entry("assets/enderio/sounds.json", sounds0),
            entry("assets/enderio/lang/sub/en_us.json", nested0),
            entry("assets/enderio/lang/deprecated.json", dep0)
        );
        VfsSection s1 = buildVfs(
            entry("assets/enderio/lang/en_us.json", en1),
            entry("assets/enderio/lang/de_de.json", de1),
            entry("assets/enderio/lang/fr_fr.json", singlePretty),
            entry("assets/enderio/lang/es_es.json", "{\"k.es\":\"Hola\"}"),
            entry("assets/enderio/lang/it_it.json", "{\"k.it\":\"Ciao\"}"),
            entry("assets/enderio/lang/pt_br.json", "{\"k.pt\":\"Ola\"}"),
            entry("assets/enderio/lang/pl_pl.json", "{\"k.pl\":\"Czesc\"}"),
            entry("assets/enderio/lang/nl_nl.json", "{\"k.nl\":\"Hoi\"}"),
            entry("assets/enderio/lang/sv_se.json", "{\"k.sv\":\"Hej\"}"),
            entry("assets/enderio/lang/ko_kr.json", "{\"k.ko\":\"Annyeong\"}"),
            entry("assets/enderio/lang/ru_ru.json", "{bad1"),
            entry("assets/enderio/sounds.json", sounds1),
            entry("assets/enderio/lang/sub/en_us.json", nested1),
            entry("assets/enderio/lang/deprecated.json", dep1)
        );
        VfsSection s255 = buildVfs(
            entry("enderio:lang/en_us.json", en255)
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, s0.vfs, s0.arena);
        vp.mountSlot(1, s1.vfs, s1.arena);
        vp.mountSlot(255, s255.vfs, s255.arena);

        // 0-slot miss and 1-slot hit when 3 slots are mounted: byte-identical, zero cache entry.
        check(vp.getResource(false, "enderio", "lang/ja_jp.json") == null, "3-slot missing lang is null");
        checkStr(singlePretty, vp.getResource(false, "enderio", "lang/fr_fr.json"),
            "single-source lang among 3 slots stays byte-identical");
        checkEq(0, vp.mergedLangCacheSize(), "0/1-slot hits do not populate mergedLangCache");

        // 3-slot merge: slot 0 > slot 1 > slot 255 (including legacy colon key), sorted keys.
        String expectedEn = "{\"a.only255\":\"A255\",\"dup.in0\":\"new\",\"m.only1\":\"M1\","
            + "\"shared.01\":\"From0\",\"shared.12\":\"From1\",\"shared.all\":\"From0\",\"z.only0\":\"Z0\"}";
        check(vp.resourceExists(false, "enderio", "lang/en_us.json"), "merged en_us exists");
        byte[] gotEn = vp.getResource(false, "enderio", "lang/en_us.json");
        checkStr(expectedEn, gotEn, "3-slot en_us merged with slot-0 precedence");
        checkEq(1, vp.mergedLangCacheSize(), "merged en_us cached");
        checkStr(en0, vp.getRaw("assets/enderio/lang/en_us.json"), "getRaw keeps slot 0 raw lang");

        // Mutating returned array must not corrupt the cached merged payload.
        gotEn[0] = 'X';
        checkStr(expectedEn, vp.getResource(false, "enderio", "lang/en_us.json"), "cached lang is defensively cloned");
        try (InputStream in = vp.openResource(false, "enderio", "lang/en_us.json")) {
            check(in != null, "openResource returns stream for merged lang");
            checkStr(expectedEn, in.readAllBytes(), "openResource returns merged lang");
        }

        // 2-slot merge: UTF-8 BOM, escapes, control chars, Unicode, and UTF-8 code-point key ordering.
        String expectedDe = "{\"k.esc\":\"q=\\\" b=\\\\ n=\\n r=\\r t=\\t bs=\\b ff=\\f c=\\u0001\\u001f\","
            + "\"k.uni\":\"caf\u00e9 \u65e5\u672c\u8a9e \uD83D\uDD25\","
            + "\"\uE000\":\"pua\",\"\uD83D\uDD25\":\"fire\"}";
        checkStr(expectedDe, vp.getResource(false, "enderio", "lang/de_de.json"), "2-slot de_de UTF-8 + escapes + order");

        // Empty {} map + valid map.
        checkStr("{\"k.es\":\"Hola\"}", vp.getResource(false, "enderio", "lang/es_es.json"), "empty {} merges cleanly");

        // Malformed sources skipped atomically; all-malformed returns slot 0 raw bytes without caching.
        checkStr("{\"k.it\":\"Ciao\"}", vp.getResource(false, "enderio", "lang/it_it.json"), "syntax error skipped");
        checkStr("{\"k.pt\":\"Ola\"}", vp.getResource(false, "enderio", "lang/pt_br.json"), "non-string value skipped atomically");
        checkStr("{\"k.pl\":\"Czesc\"}", vp.getResource(false, "enderio", "lang/pl_pl.json"), "non-object root skipped");
        checkStr("{\"k.nl\":\"Hoi\"}", vp.getResource(false, "enderio", "lang/nl_nl.json"), "trailing token skipped atomically");
        checkStr("{\"k.sv\":\"Hej\"}", vp.getResource(false, "enderio", "lang/sv_se.json"), "unpaired surrogate skipped atomically");
        checkStr("{\"k.ko\":\"Annyeong\"}", vp.getResource(false, "enderio", "lang/ko_kr.json"), "invalid UTF-8 skipped");
        int cacheBeforeAllBad = vp.mergedLangCacheSize();
        checkStr("{bad0", vp.getResource(false, "enderio", "lang/ru_ru.json"), "all-malformed returns slot 0 raw");
        checkEq(cacheBeforeAllBad, vp.mergedLangCacheSize(), "all-malformed not cached");

        // Non-lang JSON, nested lang JSON, and lang/deprecated.json remain strict first-wins.
        checkStr(sounds0, vp.getResource(false, "enderio", "sounds.json"), "sounds.json stays first-wins");
        checkStr(nested0, vp.getResource(false, "enderio", "lang/sub/en_us.json"), "nested lang json stays first-wins");
        checkStr(dep0, vp.getResource(false, "enderio", "lang/deprecated.json"), "deprecated.json stays first-wins");

        // listResources returns the merged lang bytes (and keeps nested/deprecated first-wins).
        Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources(false, "enderio", "lang", (rel, bytes) ->
            listed.put(rel, new String(bytes, StandardCharsets.UTF_8)));
        checkEq(expectedEn, listed.get("lang/en_us.json"), "listResources returns merged en_us");
        checkEq(expectedDe, listed.get("lang/de_de.json"), "listResources returns merged de_de");
        checkEq(singlePretty, listed.get("lang/fr_fr.json"), "listResources keeps single-slot fr_fr byte-identical");
        checkEq(nested0, listed.get("lang/sub/en_us.json"), "listResources keeps nested first-wins");
        checkEq(dep0, listed.get("lang/deprecated.json"), "listResources keeps deprecated.json first-wins");

        // Cache invalidation: invalidateIndex, unmountSlot, remount/replace, and clear.
        vp.invalidateIndex();
        checkEq(0, vp.mergedLangCacheSize(), "invalidateIndex clears mergedLangCache");
        checkStr(expectedEn, vp.getResource(false, "enderio", "lang/en_us.json"), "re-merged after invalidateIndex");

        vp.unmountSlot(0);
        checkEq(0, vp.mergedLangCacheSize(), "unmountSlot clears mergedLangCache");
        String expectedEn12 = "{\"a.only255\":\"A255\",\"dup.in0\":\"From1\",\"m.only1\":\"M1\","
            + "\"shared.01\":\"From1\",\"shared.12\":\"From1\",\"shared.all\":\"From1\"}";
        checkStr(expectedEn12, vp.getResource(false, "enderio", "lang/en_us.json"), "unmount slot 0 promotes slot 1");

        // Unmounting slot 255 drops en_us back to 1 slot -> byte-identical raw en1, not cached.
        vp.unmountSlot(255);
        checkEq(0, vp.mergedLangCacheSize(), "unmountSlot 255 clears mergedLangCache");
        checkStr(en1, vp.getResource(false, "enderio", "lang/en_us.json"), "down to 1 slot returns raw en1");
        checkEq(0, vp.mergedLangCacheSize(), "down to 1 slot stays uncached");

        // Remount slot 0 with a new override.
        VfsSection s0New = buildVfs(entry("assets/enderio/lang/en_us.json", "{\"shared.all\":\"Remounted\",\"fresh\":\"Yes\"}"));
        vp.mountSlot(0, s0New.vfs, s0New.arena);
        String expectedRemount = "{\"dup.in0\":\"From1\",\"fresh\":\"Yes\",\"m.only1\":\"M1\","
            + "\"shared.01\":\"From1\",\"shared.12\":\"From1\",\"shared.all\":\"Remounted\"}";
        checkStr(expectedRemount, vp.getResource(false, "enderio", "lang/en_us.json"), "remount slot 0 updates merge");
        checkEq(1, vp.mergedLangCacheSize(), "remounted merge cached");

        vp.clear();
        checkEq(0, vp.mergedLangCacheSize(), "clear resets mergedLangCache");
        check(vp.getResource(false, "enderio", "lang/en_us.json") == null, "clear removes lang");
    }
    private static void testMultiSlotTagMerge() {
        String singlePretty = "{\n  \"values\": [\n    \"alpha:only\"\n  ]\n}\n";
        String pick0 = "{\"replace\":false,\"values\":[\"alpha:ore\",\"shared:block\","
            + "{\"id\":\"shared:opt_to_req\",\"required\":true},"
            + "{\"id\":\"shared:req_to_opt\",\"required\":false},"
            + "{\"id\":\"shared:both_opt\",\"required\":false},"
            + "\"#alpha:sub\",\"stone\"]}";
        String pick1 = "{\"values\":[\"beta:ore\",\"shared:block\","
            + "{\"id\":\"shared:opt_to_req\",\"required\":false},"
            + "\"shared:req_to_opt\","
            + "{\"id\":\"shared:both_opt\",\"required\":false},"
            + "\"alpha:sub\",\"minecraft:stone\"]}";
        String pick255 = "{\"replace\":false,\"values\":[\"gamma:ore\"]}";

        String repTop0 = "{\"replace\":true,\"values\":[\"alpha:winner\"]}";
        String repTop1 = "{\"replace\":false,\"values\":[\"beta:dropped\"]}";

        String repMid0 = "{\"replace\":false,\"values\":[\"alpha:added\"]}";
        String repMid1 = "{\"replace\":true,\"values\":[\"beta:reset\"]}";
        String repMid255 = "{\"replace\":false,\"values\":[\"gamma:dropped\"]}";

        String twoSlot0 = "{\"values\":[\"alpha:ingot\"]}";
        String twoSlot1 = "{\"values\":[\"beta:ingot\"]}";

        String badSlot0 = "{not-json";
        String goodSlot1 = "{\"values\":[\"beta:ok\"]}";

        VfsSection s0 = buildVfs(
            entry("data/minecraft/tags/block/mineable/pickaxe.json", pick0),
            entry("data/minecraft/tags/block/rep_top.json", repTop0),
            entry("data/minecraft/tags/block/rep_mid.json", repMid0),
            entry("data/alpha/tags/item/two.json", twoSlot0),
            entry("data/alpha/tags/item/bad.json", badSlot0)
        );
        VfsSection s1 = buildVfs(
            entry("data/minecraft/tags/block/mineable/pickaxe.json", pick1),
            entry("data/minecraft/tags/block/rep_top.json", repTop1),
            entry("data/minecraft/tags/block/rep_mid.json", repMid1),
            entry("data/alpha/tags/item/two.json", twoSlot1),
            entry("data/alpha/tags/item/single.json", singlePretty),
            entry("data/alpha/tags/item/bad.json", goodSlot1)
        );
        VfsSection s255 = buildVfs(
            entry("data/minecraft/tags/block/mineable/pickaxe.json", pick255),
            entry("data/minecraft/tags/block/rep_mid.json", repMid255)
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, s0.vfs, s0.arena);
        vp.mountSlot(1, s1.vfs, s1.arena);
        vp.mountSlot(255, s255.vfs, s255.arena);

        // No c: tag mounted -> getNamespaces stays free of c.
        checkEq(setOf("alpha", "minecraft"), vp.getNamespaces(true), "no spurious c namespace added");

        // Single-source tag stays byte-identical.
        checkStr(singlePretty, vp.getResource(true, "alpha", "tags/item/single.json"), "single-slot tag byte-identical");

        // 2-slot merge (lowest to highest: slot 1 then slot 0).
        String expectedTwo = "{\"replace\":false,\"values\":[\"beta:ingot\",\"alpha:ingot\"]}";
        check(vp.resourceExists(true, "alpha", "tags/item/two.json"), "merged 2-slot tag exists");
        checkStr(expectedTwo, vp.getResource(true, "alpha", "tags/item/two.json"), "2-slot tag merged");
        checkStr(twoSlot0, vp.getRaw("data/alpha/tags/item/two.json"), "getRaw keeps slot 0 raw tag");

        // 3-slot merge with dedup, required:true winning over required:false, #tag vs element distinct, and namespace dedup.
        String expectedPick = "{\"replace\":false,\"values\":["
            + "\"gamma:ore\",\"beta:ore\",\"shared:block\","
            + "\"shared:opt_to_req\",\"shared:req_to_opt\","
            + "{\"id\":\"shared:both_opt\",\"required\":false},"
            + "\"alpha:sub\",\"minecraft:stone\",\"alpha:ore\",\"#alpha:sub\"]}";
        byte[] gotPick = vp.getResource(true, "minecraft", "tags/block/mineable/pickaxe.json");
        checkStr(expectedPick, gotPick, "3-slot pickaxe tag merged and deduplicated");
        gotPick[0] = 'X';
        checkStr(expectedPick, vp.getResource(true, "minecraft", "tags/block/mineable/pickaxe.json"),
            "merged tag returns defensive copy");

        // replace:true in highest-precedence slot 0 clears lower slots.
        checkStr("{\"replace\":true,\"values\":[\"alpha:winner\"]}",
            vp.getResource(true, "minecraft", "tags/block/rep_top.json"), "slot 0 replace:true clears slot 1");

        // replace:true in middle slot 1 clears slot 255, slot 0 appends on top with replace:true preserved.
        checkStr("{\"replace\":true,\"values\":[\"beta:reset\",\"alpha:added\"]}",
            vp.getResource(true, "minecraft", "tags/block/rep_mid.json"), "slot 1 replace:true keeps slot 0 append");

        // Malformed colliding source is skipped while valid source survives.
        checkStr("{\"replace\":false,\"values\":[\"beta:ok\"]}",
            vp.getResource(true, "alpha", "tags/item/bad.json"), "malformed tag source skipped during merge");

        // listResources serves merged payloads.
        Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources(true, "minecraft", "tags/block/", (rel, bytes) -> listed.put(rel, new String(bytes, StandardCharsets.UTF_8)));
        checkEq(expectedPick, listed.get("tags/block/mineable/pickaxe.json"), "listResources serves merged pickaxe tag");
        checkEq("{\"replace\":true,\"values\":[\"alpha:winner\"]}", listed.get("tags/block/rep_top.json"),
            "listResources serves replace:true merged tag");

        // Unmounting slot 0 leaves two.json single-source and byte-identical to slot 1.
        vp.unmountSlot(0);
        checkStr(twoSlot1, vp.getResource(true, "alpha", "tags/item/two.json"),
            "unmount slot 0 reverts tag to byte-identical slot 1");

        // BlockBaseAssets collision across 2 slots (replace:false merges, replace:true overrides).
        byte[] wallMcnt = buildMcntWithBlockBases(
            new String[] { "beta:stone_wall" }, new int[] { 0 }, new int[] { McntDefs.BLOCK_BASE_WALL }
        );
        byte[] wallClot = buildMcntOnlyClotImage(wallMcnt);
        VfsSection wallModAppend = buildVfs(
            entry("data/minecraft/tags/block/walls.json", "{\"replace\":false,\"values\":[\"alpha:brick_wall\"]}")
        );
        VirtualPackV2 vpWall = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpWall.mountSlot(0, wallModAppend.vfs, wallModAppend.arena);
        vpWall.mountClotImage(1, wallClot, true);
        checkStr("{\"replace\":false,\"values\":[\"beta:stone_wall\",\"alpha:brick_wall\"]}",
            vpWall.getResource(true, "minecraft", "tags/block/walls.json"),
            "BlockBaseAssets wall tag merges with slot 0 mod tag");

        VfsSection wallModReplace = buildVfs(
            entry("data/minecraft/tags/block/walls.json", "{\"replace\":true,\"values\":[\"alpha:only_wall\"]}")
        );
        vpWall.mountSlot(0, wallModReplace.vfs, wallModReplace.arena);
        checkStr("{\"replace\":true,\"values\":[\"alpha:only_wall\"]}",
            vpWall.getResource(true, "minecraft", "tags/block/walls.json"),
            "slot 0 replace:true overrides synthesized BlockBaseAssets wall tag");
    }

    private static void testMc264LootTableNormalization() {
        String ore = "{\"type\":\"minecraft:block\",\"pools\":[{\"bonus_rolls\":0.0,\"entries\":[{"
            + "\"type\":\"minecraft:alternatives\",\"children\":["
            + "{\"type\":\"minecraft:item\",\"conditions\":[{\"condition\":\"minecraft:match_tool\","
            + "\"predicate\":{\"predicates\":{\"minecraft:enchantments\":[{\"enchantments\":\"minecraft:silk_touch\","
            + "\"levels\":{\"min\":1}}]}}}],\"name\":\"demo:ore\"},"
            + "{\"type\":\"minecraft:item\",\"functions\":["
            + "{\"add\":false,\"count\":{\"type\":\"minecraft:uniform\",\"max\":4.0,\"min\":2.0},\"function\":\"minecraft:set_count\"},"
            + "{\"enchantment\":\"minecraft:fortune\",\"formula\":\"minecraft:ore_drops\",\"function\":\"minecraft:apply_bonus\"},"
            + "{\"function\":\"minecraft:explosion_decay\"}"
            + "],\"name\":\"demo:gem\"}"
            + "]}],\"rolls\":1.0}],\"random_sequence\":\"demo:blocks/ore\"}";

        String rootCopy = "{\"type\":\"minecraft:block\",\"functions\":["
            + "{\"function\":\"minecraft:copy_components\",\"include\":[\"minecraft:custom_name\",\"demo:energy\"],\"source\":\"block_entity\"}"
            + "],\"pools\":[{\"conditions\":[{\"condition\":\"minecraft:survives_explosion\"}],"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:machine\"}],\"rolls\":1.0}]}";

        String copyAllMod = "{\"type\":\"minecraft:block\",\"functions\":["
            + "{\"function\":\"minecraft:copy_components\",\"include\":[\"demo:energy\",\"other:cfg\"],\"source\":\"block_entity\"}"
            + "],\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\",\"functions\":["
            + "{\"function\":\"minecraft:copy_components\",\"include\":[\"demo:only\"],\"source\":\"block_entity\"},"
            + "{\"function\":\"minecraft:explosion_decay\"}"
            + "],\"name\":\"demo:machine\"}],\"rolls\":1.0}]}";

        String copyNoInclude = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"functions\":[{\"function\":\"minecraft:copy_components\",\"source\":\"block_entity\","
            + "\"exclude\":[\"demo:secret\",\"minecraft:lock\"]}],\"name\":\"demo:machine\"}],\"rolls\":1.0}]}";

        String copyExcludeOnlyMod = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"functions\":[{\"function\":\"minecraft:copy_components\",\"source\":\"block_entity\","
            + "\"exclude\":[\"demo:secret\"]}],\"name\":\"demo:machine\"}],\"rolls\":1.0}]}";

        String multiAndEmpty = "{\"type\":\"minecraft:chest\",\"functions\":[],\"pools\":[{"
            + "\"conditions\":[{\"condition\":\"minecraft:survives_explosion\"},{\"condition\":\"minecraft:random_chance\",\"chance\":0.25}],"
            + "\"functions\":[{\"function\":\"minecraft:set_count\",\"count\":2,\"add\":false}],"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"conditions\":[],\"functions\":[],\"name\":\"demo:gem\"},"
            + "{\"type\":\"minecraft:item\",\"conditions\":[{\"condition\":\"minecraft:table_bonus\","
            + "\"enchantment\":\"minecraft:fortune\",\"chances\":[0.1,0.2]}],\"name\":\"demo:ore\"}],\"rolls\":1}]}";

        String seqFn = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"functions\":[{\"function\":\"minecraft:sequence\",\"functions\":["
            + "{\"function\":\"minecraft:set_count\",\"count\":3},{\"function\":\"minecraft:explosion_decay\"}"
            + "]}],\"name\":\"demo:gem\"}],\"rolls\":1}]}";

        String plainDoor = "{\"type\":\"minecraft:block\",\"pools\":[{\"conditions\":[{\"condition\":\"minecraft:survives_explosion\"}],"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"conditions\":[{\"condition\":\"minecraft:block_state_property\","
            + "\"block\":\"demo:plain_door\",\"properties\":{\"half\":\"lower\"}}],\"name\":\"demo:plain_door\"}],\"rolls\":1.0}]}";

        String realDoor = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"conditions\":[{\"condition\":\"minecraft:block_state_property\","
            + "\"block\":\"demo:real_door\",\"properties\":{\"half\":\"lower\"}}],\"name\":\"demo:real_door\"}],\"rolls\":1.0}]}";

        String litMixed = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"conditions\":[{\"condition\":\"minecraft:block_state_property\","
            + "\"block\":\"demo:lamp\",\"properties\":{\"lit\":\"true\",\"half\":\"lower\"}}],\"name\":\"demo:lamp\"}],\"rolls\":1.0}]}";

        String plainSlab = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"functions\":[{\"function\":\"minecraft:set_count\",\"count\":2,"
            + "\"conditions\":[{\"condition\":\"minecraft:block_state_property\",\"block\":\"demo:plain_slab\","
            + "\"properties\":{\"type\":\"double\"}}]},{\"function\":\"minecraft:explosion_decay\"}],"
            + "\"name\":\"demo:plain_slab\"}],\"rolls\":1.0}]}";

        String realSlab = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"functions\":[{\"function\":\"minecraft:set_count\",\"count\":2,"
            + "\"conditions\":[{\"condition\":\"minecraft:block_state_property\",\"block\":\"demo:real_slab\","
            + "\"properties\":{\"type\":\"double\"}}]},{\"function\":\"minecraft:explosion_decay\"}],"
            + "\"name\":\"demo:real_slab\"}],\"rolls\":1.0}]}";

        String invertedDoor = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":[{\"type\":\"minecraft:item\","
            + "\"conditions\":[{\"condition\":\"minecraft:inverted\",\"term\":{\"condition\":\"minecraft:block_state_property\","
            + "\"block\":\"demo:plain_door\",\"properties\":{\"half\":\"upper\"}}}],\"name\":\"demo:plain_door\"}],\"rolls\":1.0}]}";

        String already264 = "{\n  \"type\": \"minecraft:block\",\n  \"pools\": [\n    {\n"
            + "      \"condition\": \"minecraft:tool/can_silk_touch\",\n"
            + "      \"entries\": [ { \"type\": \"minecraft:item\", \"name\": \"demo:ore\","
            + " \"modifier\": { \"type\": \"minecraft:explosion_decay\" } } ],\n"
            + "      \"rolls\": 1\n    }\n  ]\n}\n";

        String badCond = "{\"type\":\"minecraft:block\",\"pools\":[{\"conditions\":["
            + "{\"condition\":\"minecraft:entity_scores\",\"entity\":\"this\",\"scores\":{\"x\":1}}],"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:ore\"}],\"rolls\":1}]}";

        String objectConditions = "{\"type\":\"minecraft:chest\",\"pools\":[{\"conditions\":{"
            + "\"type\":\"minecraft:random_chance\",\"chance\":0.4},\"entries\":[{"
            + "\"type\":\"minecraft:item\",\"name\":\"minecraft:chicken\"}],\"rolls\":1}]}";

        VfsSection vfs = buildVfs(
            entry("data/demo/loot_table/blocks/ore.json", ore),
            entry("data/demo/loot_table/blocks/root_copy.json", rootCopy),
            entry("data/demo/loot_table/blocks/copy_all_mod.json", copyAllMod),
            entry("data/demo/loot_table/blocks/copy_no_include.json", copyNoInclude),
            entry("data/demo/loot_table/blocks/copy_exclude_only_mod.json", copyExcludeOnlyMod),
            entry("data/demo/loot_table/chests/multi.json", multiAndEmpty),
            entry("data/demo/loot_table/blocks/seq.json", seqFn),
            entry("data/demo/loot_table/blocks/plain_door.json", plainDoor),
            entry("data/demo/loot_table/blocks/real_door.json", realDoor),
            entry("data/demo/loot_table/blocks/lit_mixed.json", litMixed),
            entry("data/demo/loot_table/blocks/plain_slab.json", plainSlab),
            entry("data/demo/loot_table/blocks/real_slab.json", realSlab),
            entry("data/demo/loot_table/blocks/inverted_door.json", invertedDoor),
            entry("data/demo/loot_table/blocks/already_264.json", already264),
            entry("data/demo/loot_table/chests/object_conditions.json", objectConditions),
            entry("data/demo/loot_table/blocks/bad_cond.json", badCond)
        );
        byte[] mcnt = buildMcntWithBlockBases(
            new String[] { "demo:plain_door", "demo:real_door", "demo:lamp", "demo:plain_slab", "demo:real_slab" },
            new int[] { 0, 0, McntDefs.STATE_LIT, 0, 0 },
            new int[] { 0, McntDefs.BLOCK_BASE_DOOR, 0, 0, McntDefs.BLOCK_BASE_SLAB }
        );
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, clot, true);

        String gotOre = new String(vp.getResource(true, "demo", "loot_table/blocks/ore.json"), StandardCharsets.UTF_8);
        check(!gotOre.contains("\"conditions\"") && !gotOre.contains("\"functions\"") && !gotOre.contains("\"function\""),
            "ore drops legacy keys: " + gotOre);
        check(gotOre.contains("\"condition\":{\"type\":\"minecraft:match_tool\",\"predicate\":{\"predicates\":{\"minecraft:enchantments\":"),
            "ore translates match_tool: " + gotOre);
        check(gotOre.contains("\"modifier\":[{\"type\":\"minecraft:set_count\""), "ore uses modifier array: " + gotOre);
        check(gotOre.contains("\"type\":\"minecraft:apply_bonus\",\"enchantment\":\"minecraft:fortune\",\"formula\":\"minecraft:ore_drops\""),
            "ore keeps apply_bonus: " + gotOre);
        check(gotOre.contains("{\"type\":\"minecraft:explosion_decay\"}"), "ore keeps explosion_decay: " + gotOre);
        checkStr(ore, vp.getRaw("data/demo/loot_table/blocks/ore.json"), "getRaw keeps original loot table");

        String gotRoot = new String(vp.getResource(true, "demo", "loot_table/blocks/root_copy.json"), StandardCharsets.UTF_8);
        check(gotRoot.contains("\"modifier\":{\"type\":\"minecraft:copy_components\",\"include\":[\"minecraft:custom_name\"],\"source\":\"block_entity\"}"),
            "root copy_components filters mod component and becomes single modifier: " + gotRoot);
        check(!gotRoot.contains("demo:energy"), "root copy_components drops unregistered component: " + gotRoot);
        check(gotRoot.contains("\"condition\":{\"type\":\"minecraft:survives_explosion\"}"),
            "pool survives_explosion translated: " + gotRoot);

        String gotAllMod = new String(vp.getResource(true, "demo", "loot_table/blocks/copy_all_mod.json"), StandardCharsets.UTF_8);
        check(!gotAllMod.contains("copy_components"), "empty-after-filter copy_components dropped: " + gotAllMod);
        check(gotAllMod.contains("\"modifier\":{\"type\":\"minecraft:explosion_decay\"}"),
            "sibling function collapses to single modifier object: " + gotAllMod);

        String gotNoInc = new String(vp.getResource(true, "demo", "loot_table/blocks/copy_no_include.json"), StandardCharsets.UTF_8);
        check(gotNoInc.contains("\"modifier\":{\"type\":\"minecraft:copy_components\",\"source\":\"block_entity\",\"exclude\":[\"minecraft:lock\"]}"),
            "copy_components without include keeps vanilla exclude: " + gotNoInc);

        String gotExcMod = new String(vp.getResource(true, "demo", "loot_table/blocks/copy_exclude_only_mod.json"), StandardCharsets.UTF_8);
        check(gotExcMod.contains("\"modifier\":{\"type\":\"minecraft:copy_components\",\"source\":\"block_entity\"}"),
            "copy_components omits empty exclude without dropping modifier: " + gotExcMod);

        String gotMulti = new String(vp.getResource(true, "demo", "loot_table/chests/multi.json"), StandardCharsets.UTF_8);
        check(gotMulti.contains("\"condition\":{\"type\":\"minecraft:all_of\",\"terms\":[{\"type\":\"minecraft:survives_explosion\"},"
            + "{\"type\":\"minecraft:random_chance\",\"chance\":0.25}]}"), "multi conditions wrapped in all_of: " + gotMulti);
        check(gotMulti.contains("\"modifier\":{\"type\":\"minecraft:set_count\",\"count\":2,\"add\":false}"),
            "pool-level functions rewritten: " + gotMulti);
        check(gotMulti.contains("\"type\":\"minecraft:table_bonus\""), "table_bonus rewritten: " + gotMulti);
        check(!gotMulti.contains("\"conditions\"") && !gotMulti.contains("\"functions\""),
            "empty conditions/functions omitted: " + gotMulti);

        String gotSeq = new String(vp.getResource(true, "demo", "loot_table/blocks/seq.json"), StandardCharsets.UTF_8);
        check(gotSeq.contains("\"modifier\":{\"type\":\"minecraft:sequence\",\"functions\":["
            + "{\"type\":\"minecraft:set_count\",\"count\":3},{\"type\":\"minecraft:explosion_decay\"}]}"),
            "sequence keeps inner functions key with type-tagged items: " + gotSeq);

        String gotPlainDoor = new String(vp.getResource(true, "demo", "loot_table/blocks/plain_door.json"), StandardCharsets.UTF_8);
        check(gotPlainDoor.contains("\"condition\":{\"type\":\"minecraft:match_block\",\"blocks\":\"demo:plain_door\"}"),
            "plain_door drops unregistered half property: " + gotPlainDoor);
        check(!gotPlainDoor.contains("\"state\""), "plain_door omits empty state: " + gotPlainDoor);

        String gotRealDoor = new String(vp.getResource(true, "demo", "loot_table/blocks/real_door.json"), StandardCharsets.UTF_8);
        check(gotRealDoor.contains("\"state\":{\"half\":\"lower\"}"), "real_door keeps registered half property: " + gotRealDoor);

        String gotLit = new String(vp.getResource(true, "demo", "loot_table/blocks/lit_mixed.json"), StandardCharsets.UTF_8);
        check(gotLit.contains("\"state\":{\"lit\":\"true\"}"), "lamp keeps lit and drops half: " + gotLit);

        String gotPlainSlab = new String(vp.getResource(true, "demo", "loot_table/blocks/plain_slab.json"), StandardCharsets.UTF_8);
        check(!gotPlainSlab.contains("set_count"), "plain_slab drops conditional set_count on missing type property: " + gotPlainSlab);
        check(gotPlainSlab.contains("\"modifier\":{\"type\":\"minecraft:explosion_decay\"}"),
            "plain_slab keeps explosion_decay: " + gotPlainSlab);

        String gotRealSlab = new String(vp.getResource(true, "demo", "loot_table/blocks/real_slab.json"), StandardCharsets.UTF_8);
        check(gotRealSlab.contains("\"type\":\"minecraft:set_count\",\"count\":2,\"condition\":{\"type\":\"minecraft:match_block\","
            + "\"blocks\":\"demo:real_slab\",\"state\":{\"type\":\"double\"}}"),
            "real_slab keeps conditional set_count: " + gotRealSlab);

        String gotInv = new String(vp.getResource(true, "demo", "loot_table/blocks/inverted_door.json"), StandardCharsets.UTF_8);
        check(gotInv.contains("\"state\":{\"half\":\"upper\"}"), "inverted condition preserves missing property: " + gotInv);

        checkStr(already264, vp.getResource(true, "demo", "loot_table/blocks/already_264.json"),
            "already-26.4.1 loot table stays byte-identical");
        checkStr(objectConditions, vp.getResource(true, "demo", "loot_table/chests/object_conditions.json"),
            "26.4.1 pool with non-array conditions object stays byte-identical");

        check(vp.getResource(true, "demo", "loot_table/blocks/bad_cond.json") == null, "untranslatable loot condition deferred");
        check(vp.unloadedServerData().get("data/demo/loot_table/blocks/bad_cond.json").contains("untranslatable"),
            "unloaded reason records untranslatable loot condition");

        // listResources serves rewritten bytes.
        Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources(true, "demo", "loot_table/blocks/", (rel, bytes) -> listed.put(rel, new String(bytes, StandardCharsets.UTF_8)));
        checkEq(gotOre, listed.get("loot_table/blocks/ore.json"), "listResources serves rewritten loot table");
        checkEq(already264, listed.get("loot_table/blocks/already_264.json"), "listResources keeps 26.4.1 loot table verbatim");

        // 26.1.2 leaves legacy loot tables untouched byte-for-byte.
        VirtualPackV2 vp261 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp261.mountClotImage(0, clot, true);
        checkStr(ore, vp261.getResource(true, "demo", "loot_table/blocks/ore.json"), "26.1.2 loot table untouched");
        checkStr(rootCopy, vp261.getResource(true, "demo", "loot_table/blocks/root_copy.json"), "26.1.2 root functions untouched");
    }

    private static void testMc26CustomLoaderModelParentUnwrap() {
        String target = "{\"parent\":\"block/cube_all\",\"textures\":{\"all\":\"demo:block/t\",\"particle\":\"demo:block/t\"}}";
        String wrapped = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:block/target\"}}";
        String missing = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:block/missing\"}}";
        String unsafe = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:block/../target\"}}";
        String self = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:item/self\"}}";
        String cycA = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:item/cyc_b\"}}";
        String cycB = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:item/cyc_a\"}}";
        String chainA = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:item/chain_b\"}}";
        String chainB = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:block/target\"}}";
        String strModel = "{\"loader\":\"demo:obj\",\"model\":\"demo:models/block/x.obj\"}";
        String noDataWins = "{\"loader\":\"demo:wrapper\",\"no_data\":\"demo:block/other\",\"model\":{\"parent\":\"demo:block/target\"}}";
        String fbWrapped = "{\"loader\":\"demo:wrapper\",\"model\":{\"parent\":\"demo:block/target\"}}";
        String fbModel = "{\"parent\":\"minecraft:block/stone\"}";

        VfsSection vfs = buildVfs(
            entry("assets/demo/models/block/target.json", target),
            entry("assets/demo/models/block/other.json", target),
            entry("assets/demo/models/item/wrapped.json", wrapped),
            entry("assets/demo/models/item/missing.json", missing),
            entry("assets/demo/models/item/unsafe.json", unsafe),
            entry("assets/demo/models/item/self.json", self),
            entry("assets/demo/models/item/cyc_a.json", cycA),
            entry("assets/demo/models/item/cyc_b.json", cycB),
            entry("assets/demo/models/item/chain_a.json", chainA),
            entry("assets/demo/models/item/chain_b.json", chainB),
            entry("assets/demo/models/item/str_model.json", strModel),
            entry("assets/demo/models/item/no_data_wins.json", noDataWins),
            entry("assets/demo/models/item/with_fb.json", fbWrapped),
            entry("assets/demo/models/marrow_fallback/item/with_fb.json", fbModel)
        );

        for (int ver : new int[] { HostAbi.MC_26_1_2, HostAbi.MC_26_4_1 }) {
            VirtualPackV2 vp = new VirtualPackV2(ver);
            vp.mountSlot(0, vfs.vfs, vfs.arena);
            checkStr("{\"parent\":\"demo:block/target\"}", vp.getResource(false, "demo", "models/item/wrapped.json"),
                ver + " model.parent unwrapped");
            checkStr(missing, vp.getResource(false, "demo", "models/item/missing.json"), ver + " missing model.parent untouched");
            checkStr(unsafe, vp.getResource(false, "demo", "models/item/unsafe.json"), ver + " unsafe model.parent untouched");
            checkStr(self, vp.getResource(false, "demo", "models/item/self.json"), ver + " self model.parent rejected");
            checkStr(cycA, vp.getResource(false, "demo", "models/item/cyc_a.json"), ver + " mutual cycle A rejected");
            checkStr(cycB, vp.getResource(false, "demo", "models/item/cyc_b.json"), ver + " mutual cycle B rejected");
            checkStr("{\"parent\":\"demo:block/target\"}", vp.getResource(false, "demo", "models/item/chain_a.json"),
                ver + " acyclic model.parent chain resolves to terminal");
            checkStr(strModel, vp.getResource(false, "demo", "models/item/str_model.json"), ver + " string model untouched");
            checkStr("{\"parent\":\"demo:block/other\"}", vp.getResource(false, "demo", "models/item/no_data_wins.json"),
                ver + " no_data preferred over model.parent");
            checkStr(fbModel, vp.getResource(false, "demo", "models/item/with_fb.json"), ver + " marrow_fallback wins");
        }

        VirtualPackV2 vp21 = new VirtualPackV2(HostAbi.MC_1_21_1);
        vp21.mountSlot(0, vfs.vfs, vfs.arena);
        checkStr(wrapped, vp21.getResource(false, "demo", "models/item/wrapped.json"), "1.21.1 model.parent untouched");
    }

    private static byte[] buildMcntWithBlockTools(String[] blockIds, int[] toolMasks, int[] minTiers) {
        byte[] mcnt = buildMcntWithBlocks(blockIds);
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        for (int i = 0; i < blockIds.length; i++) {
            int rec = blkOff + i * McntDefs.STRIDE_BLOCK;
            mcnt[rec + 25] = (byte) (minTiers[i] & 0xFF);
            mcnt[rec + 28] = (byte) (toolMasks[i] & 0xFF);
            mcnt[rec + 29] = (byte) ((toolMasks[i] >>> 8) & 0xFF);
        }
        return mcnt;
    }

    private static void testMc264BlockToolTagSynthesis() {
        // BlockDef.minToolTier: 0 hand, 1 wood, 2 stone, 3 iron, 4+ diamond.
        byte[] mcnt0 = buildMcntWithBlockTools(
            new String[] {
                "demo:cable", "demo:wood_pick", "demo:stone_ore", "demo:iron_ore",
                "demo:diamond_blk", "demo:crate", "demo:salt", "demo:moss",
                "demo:multi", "demo:fluid_like"
            },
            new int[] {
                McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE,
                McntDefs.TOOL_PICKAXE, McntDefs.TOOL_AXE, McntDefs.TOOL_SHOVEL, McntDefs.TOOL_HOE,
                McntDefs.TOOL_PICKAXE | McntDefs.TOOL_AXE, 0
            },
            new int[] { 0, 1, 2, 3, 4, 0, 0, 0, 5, 0 }
        );
        // Slot 1 supplies an explicit mineable/pickaxe.json (with optional duplicate + extra block)
        // and a duplicate demo:cable with TOOL_SHOVEL that slot 0's BlockDef must shadow.
        byte[] mcnt1 = buildMcntWithBlockTools(
            new String[] { "demo:cable", "other:pipe" },
            new int[] { McntDefs.TOOL_SHOVEL, McntDefs.TOOL_PICKAXE },
            new int[] { 4, 0 }
        );
        VfsSection modTags = buildVfs(
            entry("data/minecraft/tags/block/mineable/pickaxe.json",
                "{\"replace\":false,\"values\":[{\"id\":\"demo:stone_ore\",\"required\":false},\"other:explicit\"]}"),
            entry("data/minecraft/tags/block/needs_stone_tool.json",
                "{\"replace\":false,\"values\":[\"other:stone_req\"]}")
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, buildMcntOnlyClotImage(mcnt0), true);
        vp.mountClotImage(1, buildClotImageWithMcnt(modTags.vfs, modTags.count, modTags.arena, mcnt1), true);

        checkStr(
            "{\"replace\":false,\"values\":[\"demo:cable\",\"demo:diamond_blk\",\"demo:iron_ore\","
                + "\"demo:multi\",\"demo:stone_ore\",\"demo:wood_pick\",\"other:pipe\",\"other:explicit\"]}",
            vp.getResource(true, "minecraft", "tags/block/mineable/pickaxe.json"),
            "mineable/pickaxe synthesized sorted and merged with mod tag"
        );
        checkStr("{\"replace\":false,\"values\":[\"demo:crate\",\"demo:multi\"]}",
            vp.getResource(true, "minecraft", "tags/block/mineable/axe.json"), "mineable/axe synthesized");
        checkStr("{\"replace\":false,\"values\":[\"demo:salt\"]}",
            vp.getResource(true, "minecraft", "tags/block/mineable/shovel.json"),
            "mineable/shovel excludes slot-1 shadowed demo:cable");
        checkStr("{\"replace\":false,\"values\":[\"demo:moss\"]}",
            vp.getResource(true, "minecraft", "tags/block/mineable/hoe.json"), "mineable/hoe synthesized");
        checkStr("{\"replace\":false,\"values\":[\"demo:stone_ore\",\"other:stone_req\"]}",
            vp.getResource(true, "minecraft", "tags/block/needs_stone_tool.json"),
            "needs_stone_tool (tier 2) merged with mod tag");
        checkStr("{\"replace\":false,\"values\":[\"demo:iron_ore\"]}",
            vp.getResource(true, "minecraft", "tags/block/needs_iron_tool.json"),
            "needs_iron_tool (tier 3) synthesized");
        checkStr("{\"replace\":false,\"values\":[\"demo:diamond_blk\",\"demo:multi\"]}",
            vp.getResource(true, "minecraft", "tags/block/needs_diamond_tool.json"),
            "needs_diamond_tool (tier 4+) synthesized");
        check(vp.resourceExists(true, "minecraft", "tags/block/mineable/hoe.json"), "resourceExists true for hoe tag");
        check(vp.listPaths(true, "minecraft", "tags/block/mineable/").contains("tags/block/mineable/pickaxe.json"),
            "listPaths lists synthesized mineable/pickaxe");

        // Zero-tool, zero-tier blocks emit no tags and do not add the minecraft namespace.
        byte[] mcntEmpty = buildMcntWithBlockTools(new String[] { "demo:plain" }, new int[] { 0 }, new int[] { 1 });
        VirtualPackV2 vpEmpty = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpEmpty.mountClotImage(0, buildMcntOnlyClotImage(mcntEmpty), true);
        checkEq(Collections.emptySet(), vpEmpty.getNamespaces(true), "no empty tool tags synthesized");

        // replace:true in a mod tag overrides synthesized tool tag.
        VfsSection repVfs = buildVfs(
            entry("data/minecraft/tags/block/mineable/axe.json", "{\"replace\":true,\"values\":[\"other:only\"]}")
        );
        VirtualPackV2 vpRep = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpRep.mountSlot(0, repVfs.vfs, repVfs.arena);
        vpRep.mountClotImage(1, buildMcntOnlyClotImage(mcnt0), true);
        checkStr("{\"replace\":true,\"values\":[\"other:only\"]}",
            vpRep.getResource(true, "minecraft", "tags/block/mineable/axe.json"),
            "replace:true overrides synthesized mineable/axe");

        // Canonical TOOL_TIER_* constants match BlockDef.min_tool_tier (0..=5).
        checkEq(0, McntDefs.TOOL_TIER_HAND, "TOOL_TIER_HAND");
        checkEq(1, McntDefs.TOOL_TIER_WOOD, "TOOL_TIER_WOOD");
        checkEq(2, McntDefs.TOOL_TIER_STONE, "TOOL_TIER_STONE");
        checkEq(3, McntDefs.TOOL_TIER_IRON, "TOOL_TIER_IRON");
        checkEq(4, McntDefs.TOOL_TIER_DIAMOND, "TOOL_TIER_DIAMOND");
        checkEq(5, McntDefs.TOOL_TIER_NETHERITE, "TOOL_TIER_NETHERITE");
        checkEq(5, McntDefs.TOOL_TIER_MAX, "TOOL_TIER_MAX");

        // Issue #939: explicit minecraft:needs_*_tool entries suppress conflicting synthesized
        // needs_*_tool defaults while keeping mineable/* synthesis and unrelated blocks intact.
        byte[] mcntConflict = buildMcntWithBlockTools(
            new String[] { "demo:controller", "demo:downgraded", "demo:netherite_blk", "demo:plain_stone" },
            new int[] { McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE, McntDefs.TOOL_PICKAXE },
            new int[] {
                McntDefs.TOOL_TIER_STONE,
                McntDefs.TOOL_TIER_IRON,
                McntDefs.TOOL_TIER_NETHERITE,
                McntDefs.TOOL_TIER_STONE
            }
        );
        VfsSection explicitTierTags = buildVfs(
            entry("data/minecraft/tags/block/needs_iron_tool.json",
                "{\"replace\":false,\"values\":[\"demo:controller\"]}"),
            entry("data/minecraft/tags/block/needs_stone_tool.json",
                "{\"replace\":false,\"values\":[{\"id\":\"demo:downgraded\",\"required\":false}]}")
        );
        VirtualPackV2 vpConflict = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpConflict.mountClotImage(0,
            buildClotImageWithMcnt(explicitTierTags.vfs, explicitTierTags.count, explicitTierTags.arena, mcntConflict),
            true);
        checkStr("{\"replace\":false,\"values\":[\"demo:plain_stone\",{\"id\":\"demo:downgraded\",\"required\":false}]}",
            vpConflict.getResource(true, "minecraft", "tags/block/needs_stone_tool.json"),
            "explicit needs_iron_tool prevents conflicting synthesized needs_stone_tool");
        checkStr("{\"replace\":false,\"values\":[\"demo:controller\"]}",
            vpConflict.getResource(true, "minecraft", "tags/block/needs_iron_tool.json"),
            "explicit needs_stone_tool prevents conflicting synthesized needs_iron_tool");
        checkStr("{\"replace\":false,\"values\":[\"demo:netherite_blk\"]}",
            vpConflict.getResource(true, "minecraft", "tags/block/needs_diamond_tool.json"),
            "TOOL_TIER_NETHERITE synthesizes needs_diamond_tool");
        checkStr("{\"replace\":false,\"values\":[\"demo:controller\",\"demo:downgraded\",\"demo:netherite_blk\",\"demo:plain_stone\"]}",
            vpConflict.getResource(true, "minecraft", "tags/block/mineable/pickaxe.json"),
            "mineable/pickaxe still synthesized for blocks with explicit needs_*_tool");

        // When a higher-precedence slot clears an explicit needs_iron_tool entry with replace:true,
        // the block's BlockDef.minToolTier default is synthesized again.
        VfsSection clearIron = buildVfs(
            entry("data/minecraft/tags/block/needs_iron_tool.json",
                "{\"replace\":true,\"values\":[\"other:only\"]}")
        );
        VirtualPackV2 vpCleared = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpCleared.mountSlot(0, clearIron.vfs, clearIron.arena);
        vpCleared.mountClotImage(1,
            buildClotImageWithMcnt(explicitTierTags.vfs, explicitTierTags.count, explicitTierTags.arena, mcntConflict),
            true);
        checkStr("{\"replace\":false,\"values\":[\"demo:controller\",\"demo:plain_stone\",{\"id\":\"demo:downgraded\",\"required\":false}]}",
            vpCleared.getResource(true, "minecraft", "tags/block/needs_stone_tool.json"),
            "replace:true clearing explicit needs_iron_tool restores synthesized needs_stone_tool");

        // 26.1.2 does not synthesize block tool tags.
        VirtualPackV2 vp261 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp261.mountClotImage(0, buildMcntOnlyClotImage(mcnt0), true);
        check(!vp261.resourceExists(true, "minecraft", "tags/block/mineable/pickaxe.json"),
            "26.1.2 does not synthesize tool tags");
    }

    private static void testMc264MarrowLootTablePromotion() {
        String infuser = "{\"type\":\"minecraft:block\",\"pools\":[{\"bonus_rolls\":0.0,\"entries\":[{"
            + "\"type\":\"minecraft:item\",\"functions\":["
            + "{\"function\":\"minecraft:copy_name\",\"source\":\"block_entity\"},"
            + "{\"function\":\"minecraft:copy_components\",\"include\":[\"demo:energy\",\"demo:items\"],\"source\":\"block_entity\"}"
            + "],\"name\":\"demo:infuser\"}],\"rolls\":1.0}]}";
        String controller = "{\"type\":\"minecraft:block\",\"functions\":["
            + "{\"function\":\"demo:energy_fn\"},"
            + "{\"function\":\"minecraft:copy_components\",\"include\":[\"minecraft:custom_name\",\"demo:cfg\"],\"source\":\"block_entity\"}"
            + "],\"pools\":[{\"conditions\":[{\"condition\":\"minecraft:survives_explosion\"},{\"condition\":\"demo:custom_cond\"}],"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:controller\"}],\"rolls\":1.0}]}";
        String painted = "{\"type\":\"minecraft:block\",\"pools\":[{\"conditions\":[{\"condition\":\"minecraft:survives_explosion\"}],"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"functions\":["
            + "{\"function\":\"demo:copy_paint\",\"primary\":true},"
            + "{\"function\":\"minecraft:set_count\",\"count\":5,\"conditions\":[{\"condition\":\"demo:only_when\"}]}"
            + "],\"name\":\"demo:painted\"}],\"rolls\":1.0}]}";
        String explicitExisting = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":["
            + "{\"type\":\"minecraft:item\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String shadowedQuarantined = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":["
            + "{\"type\":\"minecraft:item\",\"name\":\"demo:painted\"}],\"rolls\":1}]}";
        String badEntry = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":["
            + "{\"type\":\"demo:custom_entry\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String badSetComp = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":["
            + "{\"type\":\"minecraft:item\",\"functions\":[{\"function\":\"minecraft:set_components\","
            + "\"components\":{\"demo:x\":1}}],\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String badUnkItem = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":["
            + "{\"type\":\"minecraft:item\",\"name\":\"demo:missing_item\"}],\"rolls\":1}]}";
        String bad264Copy = "{\"type\":\"minecraft:block\",\"pools\":[{\"entries\":["
            + "{\"type\":\"minecraft:item\",\"modifier\":{\"type\":\"minecraft:copy_components\","
            + "\"source\":\"block_entity\",\"include\":[\"demo:secret\"]},\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String chest = "{\"type\":\"minecraft:chest\",\"pools\":[{\"entries\":["
            + "{\"type\":\"minecraft:item\",\"functions\":[{\"function\":\"demo:roll\"}],\"name\":\"demo:infuser\"}],\"rolls\":1}]}";

        VfsSection vfs = buildVfs(
            entry("data/demo/marrow_loot_table/blocks/infuser.json", infuser),
            entry("data/demo/marrow_loot_table/blocks/controller.json", controller),
            entry("data/demo/marrow_loot_table/blocks/painted.json", painted),
            entry("data/demo/loot_table/blocks/existing.json", explicitExisting),
            entry("data/demo/marrow_loot_table/blocks/existing.json", shadowedQuarantined),
            entry("data/demo/marrow_loot_table/blocks/bad_entry.json", badEntry),
            entry("data/demo/marrow_loot_table/blocks/bad_set_comp.json", badSetComp),
            entry("data/demo/marrow_loot_table/blocks/bad_unk_item.json", badUnkItem),
            entry("data/demo/marrow_loot_table/blocks/bad_264_copy.json", bad264Copy),
            entry("data/demo/marrow_loot_table/chests/common.json", chest)
        );
        byte[] mcnt = buildMinimalMcnt("demo:infuser", "demo:controller", "demo:painted");
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, mcnt);

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountClotImage(0, clot, true);

        check(vp.resourceExists(true, "demo", "loot_table/blocks/infuser.json"), "promoted infuser exists");
        String gotInf = new String(vp.getResource(true, "demo", "loot_table/blocks/infuser.json"), StandardCharsets.UTF_8);
        check(gotInf.contains("\"modifier\":{\"type\":\"minecraft:copy_name\",\"source\":\"block_entity\"}"),
            "infuser keeps copy_name and drops mod-only copy_components: " + gotInf);
        check(!gotInf.contains("copy_components") && !gotInf.contains("demo:energy"),
            "infuser stripped mod components: " + gotInf);
        checkStr(infuser, vp.getRaw("data/demo/marrow_loot_table/blocks/infuser.json"),
            "raw marrow_loot_table kept intact");
        check(vp.getRaw("data/demo/loot_table/blocks/infuser.json") == null,
            "getRaw stays null for promoted loot_table");

        String gotCtrl = new String(vp.getResource(true, "demo", "loot_table/blocks/controller.json"), StandardCharsets.UTF_8);
        check(!gotCtrl.contains("demo:energy_fn") && !gotCtrl.contains("demo:custom_cond") && !gotCtrl.contains("demo:cfg"),
            "controller strips non-vanilla fn, cond, and component: " + gotCtrl);
        check(gotCtrl.contains("\"modifier\":{\"type\":\"minecraft:copy_components\",\"include\":[\"minecraft:custom_name\"],\"source\":\"block_entity\"}"),
            "controller keeps vanilla custom_name copy_components: " + gotCtrl);
        check(gotCtrl.contains("\"condition\":{\"type\":\"minecraft:survives_explosion\"}"),
            "controller keeps survives_explosion: " + gotCtrl);

        String gotPainted = new String(vp.getResource(true, "demo", "loot_table/blocks/painted.json"), StandardCharsets.UTF_8);
        check(!gotPainted.contains("modifier") && !gotPainted.contains("set_count") && !gotPainted.contains("copy_paint"),
            "painted drops custom fn and custom-condition-gated set_count: " + gotPainted);

        // Explicit loot_table wins; invalid candidates and non-block tables are not promoted.
        checkStr(explicitExisting, vp.getResource(true, "demo", "loot_table/blocks/existing.json"),
            "explicit loot_table not overwritten by marrow_loot_table");
        check(!vp.resourceExists(true, "demo", "loot_table/blocks/bad_entry.json"), "non-vanilla entry not promoted");
        check(!vp.resourceExists(true, "demo", "loot_table/blocks/bad_set_comp.json"), "non-vanilla set_components not promoted");
        check(!vp.resourceExists(true, "demo", "loot_table/blocks/bad_unk_item.json"), "unregistered item not promoted");
        check(!vp.resourceExists(true, "demo", "loot_table/blocks/bad_264_copy.json"), "unstripped 26.4 copy_components not promoted");
        check(!vp.resourceExists(true, "demo", "loot_table/chests/common.json"), "non-block chest table not promoted");

        checkEq(
            Arrays.asList(
                "loot_table/blocks/controller.json",
                "loot_table/blocks/existing.json",
                "loot_table/blocks/infuser.json",
                "loot_table/blocks/painted.json"
            ),
            vp.listPaths(true, "demo", "loot_table/"),
            "listPaths exposes promoted block loot tables"
        );
        Map<String, String> listed = new LinkedHashMap<String, String>();
        vp.listResources(true, "demo", "loot_table/blocks/", (rel, bytes) -> listed.put(rel, new String(bytes, StandardCharsets.UTF_8)));
        checkEq(gotInf, listed.get("loot_table/blocks/infuser.json"), "listResources serves promoted infuser");

        // 26.1.2 does not promote marrow_loot_table.
        VirtualPackV2 vp261 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp261.mountClotImage(0, clot, true);
        check(!vp261.resourceExists(true, "demo", "loot_table/blocks/infuser.json"), "26.1.2 does not promote");

        // Promoted marrow_loot_table checks entity_properties.predicate entity_type against MCNT TBL_ENTITY.
        String entOkLegacy = "{\"type\":\"minecraft:block\",\"pools\":[{\"conditions\":["
            + "{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\",\"predicate\":{\"type\":\"demo:bot\"}}"
            + "],\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String entBadLegacy = "{\"type\":\"minecraft:block\",\"pools\":[{\"conditions\":["
            + "{\"condition\":\"minecraft:entity_properties\",\"entity\":\"this\",\"predicate\":{\"type\":\"demo:ghost\"}}"
            + "],\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String entBad264 = "{\"type\":\"minecraft:block\",\"pools\":[{\"condition\":"
            + "{\"type\":\"minecraft:entity_properties\",\"entity\":\"this\",\"predicate\":{\"minecraft:entity_type\":\"demo:ghost\"}},"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String entBadList = "{\"type\":\"minecraft:block\",\"pools\":[{\"condition\":"
            + "{\"type\":\"minecraft:entity_properties\",\"entity\":\"this\",\"predicate\":{\"minecraft:entity_type\":[\"demo:bot\",\"demo:ghost\"]}},"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String entVanilla = "{\"type\":\"minecraft:block\",\"pools\":[{\"condition\":"
            + "{\"type\":\"minecraft:entity_properties\",\"entity\":\"this\",\"predicate\":{\"minecraft:entity_type\":\"minecraft:player\"}},"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        String entItemPred = "{\"type\":\"minecraft:block\",\"pools\":[{\"condition\":"
            + "{\"type\":\"minecraft:entity_properties\",\"entity\":\"this\",\"predicate\":{\"minecraft:entity_type\":\"minecraft:item\"}},"
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"demo:infuser\"}],\"rolls\":1}]}";
        VfsSection entVfs = buildVfs(
            entry("data/demo/marrow_loot_table/blocks/ent_ok.json", entOkLegacy),
            entry("data/demo/marrow_loot_table/blocks/ent_bad_legacy.json", entBadLegacy),
            entry("data/demo/marrow_loot_table/blocks/ent_bad_264.json", entBad264),
            entry("data/demo/marrow_loot_table/blocks/ent_bad_list.json", entBadList),
            entry("data/demo/marrow_loot_table/blocks/ent_vanilla.json", entVanilla),
            entry("data/demo/marrow_loot_table/blocks/ent_item.json", entItemPred),
            entry("data/demo/loot_table/blocks/direct_bad_ent.json", entBad264)
        );
        VirtualPackV2 vpEnt = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpEnt.mountClotImage(0, buildClotImageWithMcnt(entVfs.vfs, entVfs.count, entVfs.arena, buildMinimalMcnt("demo:infuser")), true);
        vpEnt.mountClotImage(1, buildMcntOnlyClotImage(buildMcntWithEntities("demo:bot")), true);
        check(vpEnt.resourceExists(true, "demo", "loot_table/blocks/ent_ok.json"), "promoted loot keeps registered mod entity");
        check(!vpEnt.resourceExists(true, "demo", "loot_table/blocks/ent_bad_legacy.json"), "promoted loot rejects unregistered legacy entity");
        check(!vpEnt.resourceExists(true, "demo", "loot_table/blocks/ent_bad_264.json"), "promoted loot rejects unregistered 26.4.1 entity_type");
        check(!vpEnt.resourceExists(true, "demo", "loot_table/blocks/ent_bad_list.json"), "promoted loot rejects list containing unregistered entity");
        check(vpEnt.resourceExists(true, "demo", "loot_table/blocks/ent_vanilla.json"), "promoted loot keeps vanilla entity_type");
        check(vpEnt.resourceExists(true, "demo", "loot_table/blocks/ent_item.json"), "promoted loot keeps minecraft:item entity_type");
        check(!vpEnt.resourceExists(true, "demo", "loot_table/blocks/direct_bad_ent.json"), "direct loot_table rejects unregistered 26.4.1 entity_type");
    }

    private static void testMc264CraftingTransmuteAndUnloadedItemNamespace() {
        String txValid = "{\"type\":\"minecraft:crafting_transmute\",\"group\":\"box_dye\","
            + "\"input\":\"#demo:boxes\",\"material\":\"#c:dyes/black\",\"result\":{\"id\":\"demo:black_box\"}}";
        String txVanilla = "{\"type\":\"minecraft:crafting_transmute\",\"group\":\"shulker_box_dye\","
            + "\"input\":\"#minecraft:shulker_boxes\",\"material\":\"minecraft:black_dye\","
            + "\"result\":{\"id\":\"minecraft:black_shulker_box\"}}";
        String txMissInputTag = "{\"type\":\"minecraft:crafting_transmute\","
            + "\"input\":\"#demo:missing_boxes\",\"material\":\"minecraft:black_dye\",\"result\":{\"id\":\"demo:black_box\"}}";
        String txMissMatTag = "{\"type\":\"minecraft:crafting_transmute\","
            + "\"input\":\"#demo:boxes\",\"material\":\"#c:dyes/missing\",\"result\":{\"id\":\"demo:black_box\"}}";
        String txLegacyObj = "{\"type\":\"minecraft:crafting_transmute\","
            + "\"input\":{\"tag\":\"demo:boxes\"},\"material\":{\"item\":\"minecraft:black_dye\"},\"result\":{\"id\":\"demo:black_box\"}}";
        String txUnloadedMat = "{\"type\":\"minecraft:crafting_transmute\","
            + "\"input\":\"#demo:boxes\",\"material\":\"absentmod:dye\",\"result\":{\"id\":\"demo:black_box\"}}";
        String crossModRecipe = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[\"demo:box\",\"absentmod:tube\"],\"result\":{\"id\":\"demo:black_box\"}}";
        String crossModResult = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[\"demo:box\"],\"result\":{\"id\":\"absentmod:tube\"}}";
        String brewValid = "{\"type\":\"minecraft:brewing\","
            + "\"input\":{\"item\":\"minecraft:lingering_potion\",\"potion_contents\":{\"potions\":\"minecraft:awkward\"}},"
            + "\"reagent\":{\"item\":\"minecraft:blaze_powder\"},\"output\":{\"id\":\"minecraft:lingering_potion\"}}";

        VfsSection vfs = buildVfs(
            entry("data/demo/tags/item/boxes.json", "{\"values\":[\"demo:box\"]}"),
            entry("data/c/tags/item/dyes/black.json", "{\"values\":[\"minecraft:black_dye\"]}"),
            entry("data/demo/recipe/tx_valid.json", txValid),
            entry("data/demo/recipe/tx_vanilla.json", txVanilla),
            entry("data/demo/recipe/tx_miss_input.json", txMissInputTag),
            entry("data/demo/recipe/tx_miss_mat.json", txMissMatTag),
            entry("data/demo/recipe/tx_legacy.json", txLegacyObj),
            entry("data/demo/recipe/tx_unloaded_mat.json", txUnloadedMat),
            entry("data/demo/recipe/cross_mod.json", crossModRecipe),
            entry("data/demo/recipe/cross_mod_result.json", crossModResult),
            entry("data/demo/recipe/brew_valid.json", brewValid)
        );
        byte[] clot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, buildMinimalMcnt("demo:box", "demo:black_box"));

        // 26.4.1 with MCNT present: valid transmute & brewing pass; missing tags, legacy objects, and unloaded namespaces skipped.
        VirtualPackV2 vp264 = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp264.mountClotImage(0, clot, true);
        checkStr(txValid, vp264.getResource(true, "demo", "recipe/tx_valid.json"), "26.4.1 valid crafting_transmute kept");
        checkStr(txVanilla, vp264.getResource(true, "demo", "recipe/tx_vanilla.json"), "26.4.1 vanilla-style crafting_transmute kept");
        checkStr(brewValid, vp264.getResource(true, "demo", "recipe/brew_valid.json"), "26.4.1 minecraft:brewing object input kept");
        check(vp264.getResource(true, "demo", "recipe/tx_miss_input.json") == null, "26.4.1 transmute missing input tag skipped");
        check(vp264.getResource(true, "demo", "recipe/tx_miss_mat.json") == null, "26.4.1 transmute missing material tag skipped");
        check(vp264.getResource(true, "demo", "recipe/tx_legacy.json") == null, "26.4.1 transmute legacy object input skipped");
        check(vp264.getResource(true, "demo", "recipe/tx_unloaded_mat.json") == null, "26.4.1 transmute unloaded-ns material skipped");
        check(vp264.getResource(true, "demo", "recipe/cross_mod.json") == null, "26.4.1 cross-mod recipe with unloaded ns skipped");
        check(vp264.getResource(true, "demo", "recipe/cross_mod_result.json") == null, "26.4.1 cross-mod result with unloaded ns skipped");
        Map<String, String> reasons = vp264.unloadedServerData();
        check(reasons.get("data/demo/recipe/tx_miss_input.json").contains("input:"), "missing input tag reason names field");
        check(reasons.get("data/demo/recipe/tx_miss_mat.json").contains("material:"), "missing material tag reason names field");
        check(reasons.get("data/demo/recipe/cross_mod.json").contains("absentmod:tube"), "unloaded ns reason names item");

        // Mounting the companion mod's MCNT enables the cross-mod recipes.
        vp264.mountClotImage(1, buildMcntOnlyClotImage(buildMinimalMcnt("absentmod:tube", "absentmod:dye")), true);
        checkStr(crossModRecipe, vp264.getResource(true, "demo", "recipe/cross_mod.json"), "cross-mod recipe kept once ns mounted");
        checkStr(txUnloadedMat, vp264.getResource(true, "demo", "recipe/tx_unloaded_mat.json"), "transmute kept once material ns mounted");

        // Assets-only mount without MCNT items keeps cross-mod recipe (knownItemNamespaces is empty).
        VirtualPackV2 vpNoMcnt = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpNoMcnt.mountSlot(0, vfs.vfs, vfs.arena);
        checkStr(crossModRecipe, vpNoMcnt.getResource(true, "demo", "recipe/cross_mod.json"), "no-MCNT mount keeps cross-mod recipe");
        check(vpNoMcnt.getResource(true, "demo", "recipe/tx_miss_input.json") == null, "no-MCNT mount still skips missing tag");
    }

    private static void testGenericEmptyParentModelFallback() {
        String emptyLeaf = "{\"textures\":{\"particle\":\"demo:block/casing\"}}";
        String emptyElemsLeaf = "{\"parent\":\"\",\"elements\":[]}";
        String solidLeaf = "{\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"north\":{\"texture\":\"#all\"}}}]}";
        String loaderLeaf = "{\"loader\":\"demo:custom_loader\"}";
        String chestRaw = "{\"parent\":\"demo:block/empty\"}";
        String chestFb = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/chest\"}}";
        String crateRaw = "{\"parent\":\"demo:block/empty_elems\"}";
        String crateFb = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/crate\"}}";
        String noFbRaw = "{\"parent\":\"demo:block/empty\"}";
        String withElemsRaw = "{\"parent\":\"demo:block/empty\",\"elements\":[{\"from\":[0,0,0],\"to\":[8,8,8],\"faces\":{}}]}";
        String solidChildRaw = "{\"parent\":\"demo:block/solid\"}";
        String loaderChildRaw = "{\"parent\":\"demo:block/loader_leaf\"}";
        String missingChildRaw = "{\"parent\":\"demo:block/does_not_exist\"}";
        String vanillaChildRaw = "{\"parent\":\"minecraft:block/cube_all\"}";
        String chain1 = "{\"parent\":\"demo:block/empty\"}";
        String chain2 = "{\"parent\":\"demo:block/chain1\"}";
        String chain3 = "{\"parent\":\"demo:block/chain2\"}";
        String chain4 = "{\"parent\":\"demo:block/chain3\"}";
        String chain5 = "{\"parent\":\"demo:block/chain4\"}";
        String cycA = "{\"parent\":\"demo:block/cyc_b\"}";
        String cycB = "{\"parent\":\"demo:block/cyc_a\"}";
        String cycSelf = "{\"parent\":\"demo:block/cyc_self\"}";
        String genericFb = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"demo:block/fb\"}}";

        VfsSection vfs = buildVfs(
            entry("assets/demo/models/block/empty.json", emptyLeaf),
            entry("assets/demo/models/block/empty_elems.json", emptyElemsLeaf),
            entry("assets/demo/models/block/solid.json", solidLeaf),
            entry("assets/demo/models/block/loader_leaf.json", loaderLeaf),
            entry("assets/demo/models/block/chest.json", chestRaw),
            entry("assets/demo/models/marrow_fallback/block/chest.json", chestFb),
            entry("assets/demo/models/block/crate.json", crateRaw),
            entry("assets/demo/models/marrow_fallback/block/crate.json", crateFb),
            entry("assets/demo/models/block/no_fb.json", noFbRaw),
            entry("assets/demo/models/block/with_elems.json", withElemsRaw),
            entry("assets/demo/models/marrow_fallback/block/with_elems.json", genericFb),
            entry("assets/demo/models/block/solid_child.json", solidChildRaw),
            entry("assets/demo/models/marrow_fallback/block/solid_child.json", genericFb),
            entry("assets/demo/models/block/loader_child.json", loaderChildRaw),
            entry("assets/demo/models/marrow_fallback/block/loader_child.json", genericFb),
            entry("assets/demo/models/block/missing_child.json", missingChildRaw),
            entry("assets/demo/models/marrow_fallback/block/missing_child.json", genericFb),
            entry("assets/demo/models/block/vanilla_child.json", vanillaChildRaw),
            entry("assets/demo/models/marrow_fallback/block/vanilla_child.json", genericFb),
            entry("assets/demo/models/block/chain1.json", chain1),
            entry("assets/demo/models/block/chain2.json", chain2),
            entry("assets/demo/models/block/chain3.json", chain3),
            entry("assets/demo/models/block/chain4.json", chain4),
            entry("assets/demo/models/marrow_fallback/block/chain4.json", genericFb),
            entry("assets/demo/models/block/chain5.json", chain5),
            entry("assets/demo/models/marrow_fallback/block/chain5.json", genericFb),
            entry("assets/demo/models/block/cyc_a.json", cycA),
            entry("assets/demo/models/block/cyc_b.json", cycB),
            entry("assets/demo/models/marrow_fallback/block/cyc_a.json", genericFb),
            entry("assets/demo/models/block/cyc_self.json", cycSelf),
            entry("assets/demo/models/marrow_fallback/block/cyc_self.json", genericFb)
        );

        int[] versions = { HostAbi.MC_1_21_1, HostAbi.MC_26_4_1 };
        for (int ver : versions) {
            VirtualPackV2 vp = new VirtualPackV2(ver);
            vp.mountSlot(0, vfs.vfs, vfs.arena);
            // Query before ensureIndex() to exercise the unindexed hasModelFallback fast path.
            checkStr(chestFb, vp.getResource(false, "demo", "models/block/chest.json"), ver + " empty parent uses fallback");
            checkStr(chestRaw, vp.getRaw("assets/demo/models/block/chest.json"), ver + " getRaw preserves original chest");
            checkStr(crateFb, vp.getResource(false, "demo", "models/block/crate.json"), ver + " empty elements parent uses fallback");
            checkStr(noFbRaw, vp.getResource(false, "demo", "models/block/no_fb.json"), ver + " empty parent without fallback untouched");
            checkStr(withElemsRaw, vp.getResource(false, "demo", "models/block/with_elems.json"), ver + " child with elements untouched");
            checkStr(solidChildRaw, vp.getResource(false, "demo", "models/block/solid_child.json"), ver + " solid parent untouched");
            checkStr(loaderChildRaw, vp.getResource(false, "demo", "models/block/loader_child.json"), ver + " loader parent untouched");
            checkStr(missingChildRaw, vp.getResource(false, "demo", "models/block/missing_child.json"), ver + " missing parent untouched");
            checkStr(vanillaChildRaw, vp.getResource(false, "demo", "models/block/vanilla_child.json"), ver + " vanilla parent untouched");
            // chain4 -> chain3 -> chain2 -> chain1 -> empty (4 hops, within MAX_EMPTY_PARENT_DEPTH = 4).
            checkStr(genericFb, vp.getResource(false, "demo", "models/block/chain4.json"), ver + " depth-4 empty parent uses fallback");
            // chain5 requires 5 hops to reach empty, exceeding MAX_EMPTY_PARENT_DEPTH = 4.
            checkStr(chain5, vp.getResource(false, "demo", "models/block/chain5.json"), ver + " depth-5 parent stops safely");
            // Cycles terminate without activating fallback.
            checkStr(cycA, vp.getResource(false, "demo", "models/block/cyc_a.json"), ver + " 2-node parent cycle safe");
            checkStr(cycSelf, vp.getResource(false, "demo", "models/block/cyc_self.json"), ver + " self parent cycle safe");

            // Also verify via listResources (builds index and populates hasModelFallbacks = 1).
            Map<String, String> listed = new LinkedHashMap<String, String>();
            vp.listResources(false, "demo", "models/block/", (rel, bytes) -> listed.put(rel, new String(bytes, StandardCharsets.UTF_8)));
            checkEq(chestFb, listed.get("models/block/chest.json"), ver + " listResources serves chest fallback");
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        checksPassed++;
    }

    private static void testMc264WorldgenAndDatapackSupport() throws IOException {
        // 1. Clean-room synthetic 26.4.1 worldgen datapack (issue #405).
        StringBuilder deepDf = new StringBuilder();
        int okDepth = 180;
        for (int i = 0; i < okDepth; i++) {
            deepDf.append("{\"type\":\"minecraft:abs\",\"input\":");
        }
        deepDf.append("0.5");
        for (int i = 0; i < okDepth; i++) {
            deepDf.append('}');
        }
        StringBuilder tooDeepDf = new StringBuilder();
        int badDepth = 265;
        for (int i = 0; i < badDepth; i++) {
            tooDeepDf.append("{\"type\":\"minecraft:abs\",\"input\":");
        }
        tooDeepDf.append("0.5");
        for (int i = 0; i < badDepth; i++) {
            tooDeepDf.append('}');
        }

        String biome = "{\"carvers\":[],\"downfall\":0.5,\"effects\":{\"water_color\":\"#3f76e4\"},"
            + "\"features\":[[],[],[],[],[],[],[],[],[],[],[\"testgen:marker_placed\",\"testgen:inline_placed\"]],"
            + "\"has_precipitation\":false,\"temperature\":0.6}";
        String nativeFeat = "{\"type\":\"minecraft:no_op\"}";
        String legacyOre = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":6,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"},"
            + "\"state\":{\"Name\":\"minecraft:iron_ore\"}}]}}";
        String matCond = "{\"type\":\"minecraft:stone_depth\",\"add_surface_depth\":true,\"offset\":0,"
            + "\"secondary_depth_range\":0,\"surface_type\":\"floor\"}";
        String matRule = "{\"type\":\"minecraft:condition\",\"if_true\":\"testgen:is_floor\","
            + "\"then_run\":{\"type\":\"minecraft:block\",\"result_state\":\"minecraft:stone\"}}";
        String bsp = "{\"type\":\"minecraft:weighted\",\"entries\":[{\"data\":\"minecraft:stone\",\"weight\":1}]}";
        String carver = "{\"type\":\"minecraft:canyon\",\"probability\":0.01,\"y\":{\"absolute\":32},"
            + "\"yScale\":1.0,\"vertical_rotation\":0.0}";
        String noise = "{\"firstOctave\":-7,\"amplitudes\":[1.0,1.0]}";
        String placedDiskClay = "{\"feature\":\"minecraft:disk_clay\",\"placement\":["
            + "{\"type\":\"minecraft:in_square\"},"
            + "{\"type\":\"minecraft:heightmap\",\"heightmap\":\"OCEAN_FLOOR_WG\"},"
            + "{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{"
            + "\"type\":\"minecraft:matching_fluids\",\"fluids\":\"minecraft:water\",\"state\":{\"source\":\"true\"}}},"
            + "{\"type\":\"minecraft:biome\"}]}";
        String placedGeode = "{\"feature\":\"minecraft:amethyst_geode\",\"placement\":["
            + "{\"type\":\"minecraft:random_chance\",\"chance\":0.05},"
            + "{\"type\":\"minecraft:height_range\",\"height\":{\"type\":\"minecraft:uniform\","
            + "\"min_inclusive\":{\"above_bottom\":6},\"max_inclusive\":{\"relative_to_sea_level\":-20}}},"
            + "{\"type\":\"minecraft:offset\",\"x\":{\"type\":\"minecraft:very_biased_to_bottom\",\"min_inclusive\":-4,\"max_inclusive\":4},"
            + "\"y\":0,\"z\":{\"type\":\"minecraft:trapezoid\",\"min\":-3,\"max\":3,\"plateau\":1}},"
            + "{\"type\":\"minecraft:cuboid\",\"xz_size\":2,\"y_size\":3,\"include_edges\":false,\"include_interior\":true},"
            + "{\"type\":\"minecraft:randomly_selected\",\"placements\":[{\"type\":\"minecraft:in_square\"},{\"type\":\"minecraft:biome\"}]},"
            + "{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{\"type\":\"minecraft:all_of\",\"predicates\":["
            + "{\"type\":\"minecraft:below_heightmap\",\"heightmap\":\"MOTION_BLOCKING\"},"
            + "{\"type\":\"minecraft:height_range\",\"min_inclusive\":{\"above_bottom\":0},\"max_inclusive\":{\"relative_to_sea_level\":10}},"
            + "{\"type\":\"minecraft:matching_biomes\",\"biomes\":[\"testgen:skylands\",\"minecraft:plains\"]},"
            + "{\"type\":\"minecraft:volume_match\",\"min\":[-1,-1,-1],\"max\":[1,2,1],\"match\":{\"type\":\"minecraft:true\"}},"
            + "{\"type\":\"minecraft:would_survive\",\"state\":\"minecraft:oak_sapling\"},"
            + "{\"type\":\"minecraft:would_survive\",\"state\":{\"id\":\"minecraft:oak_sapling\",\"properties\":{\"stage\":\"0\"}}}"
            + "]}}]}";
        String placedMarker = "{\"feature\":\"testgen:marker\",\"placement\":[]}";
        String placedLegacy = "{\"feature\":\"testgen:legacy_ore\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}";
        String placedInline = "{\"feature\":{\"type\":\"minecraft:no_op\"},\"placement\":[]}";
        String placedShadow = "{\"feature\":\"testgen:shadowed\",\"placement\":[]}";
        String noiseSettings = "{\"default_fluid\":\"minecraft:water\",\"disable_mob_generation\":false,"
            + "\"legacy_random_source\":false,\"sea_level\":63,\"noise\":{\"min_y\":-64,\"height\":384},"
            + "\"material_rule\":\"testgen:surface\","
            + "\"debug_functions\":[{\"function\":\"testgen:overworld/base_erosion\",\"label\":\"Erosion\"},"
            + "{\"function\":{\"type\":\"minecraft:abs\",\"input\":\"testgen:overworld/base_erosion\"},\"label\":\"Abs\"}],"
            + "\"noise_router\":{\"final_density\":\"testgen:overworld/base_erosion\"},"
            + "\"spawn_target\":[{\"testgen:overworld/base_erosion\":[-0.5,0.5]}]}";
        String procListDataFirst = "{\"processors\":[{\"processor_type\":\"minecraft:rule\",\"rules\":[{"
            + "\"input_predicate\":{\"predicate_type\":\"minecraft:always_true\"},"
            + "\"location_predicate\":{\"predicate_type\":\"minecraft:always_true\"},"
            + "\"output_state\":\"minecraft:chest\","
            + "\"block_entity_modifier\":{\"data\":{\"type\":\"testgen:custom_nbt\",\"neoforge:tag\":1,\"extra\":2},"
            + "\"type\":\"minecraft:append_static\"}}]}]}";
        String procListArrayRoot = "[{\"processor_type\":\"minecraft:block_rot\",\"integrity\":0.9}]";
        String templatePool = "{\"fallback\":\"minecraft:empty\",\"elements\":[{\"weight\":1,"
            + "\"element\":{\"element_type\":\"minecraft:single_pool_element\",\"location\":\"testgen:camp\","
            + "\"processors\":\"testgen:camp_proc\",\"projection\":\"rigid\"}}]}";
        String structure = "{\"type\":\"minecraft:jigsaw\",\"biomes\":\"#testgen:has_camp\",\"step\":\"surface_structures\","
            + "\"spawn_overrides\":{},\"start_pool\":\"testgen:camp_pool\",\"size\":1,\"start_height\":{\"absolute\":0},"
            + "\"max_distance_from_center\":64,\"use_expansion_hack\":false}";
        String structureSet = "{\"structures\":[{\"structure\":\"testgen:camp\",\"weight\":1}],"
            + "\"placement\":{\"type\":\"minecraft:random_spread\",\"salt\":12345,\"spacing\":24,\"separation\":8}}";
        String dimType = "{\"ambient_light\":0.0,\"coordinate_scale\":1.0,\"has_ceiling\":false,\"has_skylight\":true,"
            + "\"height\":384,\"logical_height\":384,\"min_y\":-64,\"infiniburn\":\"#minecraft:infiniburn_overworld\","
            + "\"monster_spawn_block_light_limit\":0,\"monster_spawn_light_level\":0}";
        String dimension = "{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"minecraft:noise\","
            + "\"biome_source\":{\"type\":\"minecraft:fixed\",\"biome\":\"testgen:skylands\"},"
            + "\"settings\":{\"debug_functions\":[{\"function\":\"testgen:overworld/base_erosion\",\"label\":\"E\"}]}}}";
        String worldPreset = "{\"dimensions\":{\"minecraft:overworld\":{\"type\":\"testgen:sky_type\","
            + "\"generator\":{\"type\":\"minecraft:noise\",\"biome_source\":{\"type\":\"minecraft:fixed\","
            + "\"biome\":\"testgen:skylands\"},\"settings\":\"minecraft:overworld\"}}}}";
        String flatPreset = "{\"display\":\"minecraft:grass_block\",\"settings\":{\"biome\":\"testgen:skylands\","
            + "\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1}]}}";
        String multiNoise = "{\"preset\":\"minecraft:overworld\"}";
        String predicate = "{\"type\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:conditional\","
            + "\"condition\":\"testgen:helper\",\"if_true\":1.0,\"if_false\":0.0}}";
        String itemMod = "{\"tag\":{\"type\":\"testgen:relic\",\"neoforge:meta\":1},"
            + "\"type\":\"minecraft:set_custom_data\",\"condition\":\"testgen:always_ok\"}";
        String lootTable = "{\"type\":\"minecraft:chest\",\"pools\":[{\"rolls\":1,\"condition\":\"testgen:always_ok\","
            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"minecraft:shield\",\"condition\":\"testgen:always_ok\","
            + "\"modifier\":[{\"type\":\"minecraft:set_custom_data\",\"tag\":{\"type\":\"testgen:relic\",\"forge:k\":1}},"
            + "{\"type\":\"minecraft:set_components\",\"components\":{"
            + "\"minecraft:custom_data\":{\"type\":\"testgen:cd\"},"
            + "\"minecraft:entity_data\":{\"id\":\"minecraft:pig\",\"type\":\"testgen:nbt\"},"
            + "\"minecraft:block_entity_data\":{\"id\":\"minecraft:chest\",\"type\":\"testgen:nbt\"},"
            + "\"minecraft:blocks_attacks\":{\"damage_reductions\":[{\"type\":\"testgen:arcane\",\"base\":1.0,\"factor\":0.5}]}"
            + "}}]}]}]}";
        String damageType = "{\"exhaustion\":0.1,\"message_id\":\"testgen.arcane\",\"scaling\":\"never\"}";
        String enchant264 = "{\"anvil_cost\":2,\"description\":{\"translate\":\"enchantment.testgen.frost\"},"
            + "\"max_cost\":{\"base\":20,\"per_level_above_first\":5},\"max_level\":2,"
            + "\"min_cost\":{\"base\":5,\"per_level_above_first\":5},\"slots\":[\"feet\"],"
            + "\"supported_items\":\"#minecraft:enchantable/foot_armor\",\"weight\":2,"
            + "\"effects\":{\"minecraft:post_attack\":[{\"enchanted\":\"victim\",\"affected\":\"attacker\","
            + "\"effect\":{\"type\":\"minecraft:damage_entity\",\"damage_type\":\"testgen:arcane\","
            + "\"min_damage\":1.0,\"max_damage\":2.0},"
            + "\"requirements\":{\"type\":\"minecraft:random_chance\",\"chance\":{\"type\":\"minecraft:conditional\","
            + "\"condition\":\"testgen:always_ok\",\"if_true\":0.5,\"if_false\":0.1}}}],"
            + "\"minecraft:location_changed\":[{\"effect\":{\"type\":\"minecraft:replace_disk\","
            + "\"radius\":2.0,\"height\":1.0,\"block_state\":{\"id\":\"minecraft:frosted_ice\",\"properties\":{\"age\":\"0\"}},"
            + "\"predicate\":{\"type\":\"minecraft:below_heightmap\",\"heightmap\":\"MOTION_BLOCKING\"}},"
            + "\"requirements\":\"testgen:always_ok\"}]}}";
        String biomeColors = "{\"testgen:skylands\":{\"color\":\"#88ccff\",\"type\":\"testgen:meta\"}}";
        String structureIcons = "{\"testgen:camp\":\"testgen:icon\"}";
        String cTag = "{\"values\":[\"testgen:skylands\"]}";
        String gridDf = "{\"type\":\"marrow:grid\",\"file\":\"testgen:world/heights.bin\",\"width\":2,\"height\":2,\"format\":\"u8\"}";
        String gridNestedDf = "{\"type\":\"minecraft:cache\",\"input\":" + gridDf + "}";
        String gridNoiseSettings = "{\"noise_router\":{\"final_density\":" + gridDf + "}}";
        String gridMatRule = "{\"type\":\"minecraft:ore_vein\",\"density\":" + gridDf + "}";
        String gridDim = "{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"minecraft:noise\",\"settings\":{\"noise_router\":{\"final_density\":" + gridDf + "}}}}";
        String gridPreset = "{\"dimensions\":{\"minecraft:overworld\":" + gridDim + "}}";
        byte[] gridBin = new byte[] { 0x00, (byte) 0xFF, (byte) 0x80, 0x7F };

        List<RawEntry> good = Arrays.asList(
            entry("data/testgen/worldgen/biome/skylands.json", biome),
            entry("data/testgen/worldgen/density_function/overworld/base_erosion.json", deepDf.toString()),
            entry("data/testgen/worldgen/density_function/zero.json", "0.0"),
            entry("data/testgen/worldgen/density_function/alias.json", "\"testgen:overworld/base_erosion\""),
            entry("data/testgen/worldgen/density_function/grid_heights.json", gridDf),
            entry("data/testgen/worldgen/density_function/grid_cached.json", gridNestedDf),
            entry("data/testgen/worldgen/noise_settings/grid_world.json", gridNoiseSettings),
            entry("data/testgen/worldgen/material_rule/grid_vein.json", gridMatRule),
            entry("data/testgen/dimension/grid_dim.json", gridDim),
            entry("data/testgen/worldgen/world_preset/grid_preset.json", gridPreset),
            entryRaw("data/testgen/marrow_worldgen/world/heights.bin".getBytes(StandardCharsets.UTF_8), gridBin),
            entry("data/testgen/worldgen/feature/marker.json", nativeFeat),
            entry("data/testgen/worldgen/configured_feature/legacy_ore.json", legacyOre),
            entry("data/testgen/worldgen/material_condition/is_floor.json", matCond),
            entry("data/testgen/worldgen/material_rule/surface.json", matRule),
            entry("data/testgen/worldgen/block_state_provider/stone.json", bsp),
            entry("data/testgen/worldgen/carver/canyon.json", carver),
            entry("data/testgen/worldgen/noise/base.json", noise),
            entry("data/minecraft/worldgen/placed_feature/disk_clay.json", placedDiskClay),
            entry("data/minecraft/worldgen/placed_feature/amethyst_geode.json", placedGeode),
            entry("data/testgen/worldgen/placed_feature/marker_placed.json", placedMarker),
            entry("data/testgen/worldgen/placed_feature/legacy_placed.json", placedLegacy),
            entry("data/testgen/worldgen/placed_feature/inline_placed.json", placedInline),
            entry("data/minecraft/worldgen/noise_settings/overworld.json", noiseSettings),
            entry("data/testgen/worldgen/processor_list/camp_proc.json", procListDataFirst),
            entry("data/testgen/worldgen/processor_list/rot.json", procListArrayRoot),
            entry("data/testgen/worldgen/template_pool/camp_pool.json", templatePool),
            entry("data/testgen/worldgen/structure/camp.json", structure),
            entry("data/testgen/worldgen/structure_set/camps.json", structureSet),
            entry("data/testgen/dimension_type/sky_type.json", dimType),
            entry("data/testgen/dimension/sky_dim.json", dimension),
            entry("data/testgen/worldgen/world_preset/all_skylands.json", worldPreset),
            entry("data/testgen/worldgen/flat_level_generator_preset/sky_flat.json", flatPreset),
            entry("data/testgen/worldgen/multi_noise_biome_source_parameter_list/sky.json", multiNoise),
            entry("data/testgen/predicate/always_ok.json", predicate),
            entry("data/testgen/item_modifier/relic.json", itemMod),
            entry("data/testgen/loot_table/chests/camp.json", lootTable),
            entry("data/testgen/damage_type/arcane.json", damageType),
            entry("data/testgen/enchantment/frost.json", enchant264),
            entry("data/testgen/world_clock/sky.json", "{}"),
            entryRaw("data/testgen/structure/camp.nbt".getBytes(StandardCharsets.UTF_8), new byte[] { 0x1f, (byte) 0x8b, 0x08, 0x00 }),
            entry("data/testgen/function/init.mcfunction", "say hello\n"),
            entry("data/testgen/tags/worldgen/biome/has_camp.json", cTag),
            entry("data/c/tags/worldgen/biome/is_sky.json", cTag),
            entry("data/c/worldgen/biome_colors.json", biomeColors),
            entry("data/c/worldgen/structure_icons.json", structureIcons)
        );
        VfsSection goodVfs = buildVfsList(good);
        VirtualPackV2 vpGood = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpGood.mountSlot(0, goodVfs.vfs, goodVfs.arena);
        check(vpGood.unloadedServerData().isEmpty(),
            "26.4.1 synthetic datapack has 0 unloaded entries, got: " + vpGood.unloadedServerData());
        checkEq(0, vpGood.deferredServerDataCount(), "26.4.1 synthetic datapack deferred count 0");
        checkStr(noiseSettings, vpGood.getResource(true, "minecraft", "worldgen/noise_settings/overworld.json"),
            "26.4.1 noise_settings override served");
        checkStr(placedDiskClay, vpGood.getResource(true, "minecraft", "worldgen/placed_feature/disk_clay.json"),
            "26.4.1 placed_feature referencing built-in minecraft:disk_clay served");
        checkStr(placedGeode, vpGood.getResource(true, "minecraft", "worldgen/placed_feature/amethyst_geode.json"),
            "26.4.1 placed_feature with new modifiers/predicates/relative_to_sea_level served");
        checkStr(placedInline, vpGood.getResource(true, "testgen", "worldgen/placed_feature/inline_placed.json"),
            "26.4.1 placed_feature with inline feature served");
        checkStr(lootTable, vpGood.getResource(true, "testgen", "loot_table/chests/camp.json"),
            "26.4.1 loot_table with predicate ref and opaque NBT served untouched");
        check(vpGood.resourceExists(true, "testgen", "structure/camp.nbt"), "26.4.1 structure nbt kept");
        check(Arrays.equals(gridBin, vpGood.getResource(true, "testgen", "marrow_worldgen/world/heights.bin")),
            "26.4.1 marrow_worldgen .bin served verbatim without JSON parsing");
        check(!vpGood.listPaths(true, "testgen", "worldgen").contains("marrow_worldgen/world/heights.bin"),
            "marrow_worldgen .bin is not listed under worldgen/");
        checkStr(gridDf, vpGood.getResource(true, "testgen", "worldgen/density_function/grid_heights.json"),
            "26.4.1 marrow:grid density_function served");
        check(VirtualPackV2.isSafeVanillaServerData(
            "data/testgen/marrow_worldgen/world/heights.bin", gridBin, HostAbi.MC_26_4_1),
            "26.4.1 isSafeVanillaServerData accepts raw marrow_worldgen .bin");
        check(VirtualPackV2.isSafeVanillaServerData(
            "data/testgen/worldgen/density_function/grid_heights.json",
            gridDf.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "26.4.1 isSafeVanillaServerData accepts marrow:grid density_function");
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/minecraft/worldgen/density_function/grid_heights.json",
            gridDf.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_1_2),
            "26.1.2 rejects marrow:grid density_function");
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/minecraft/worldgen/density_function/grid_heights.json",
            gridDf.getBytes(StandardCharsets.UTF_8)),
            "legacy 2-arg isSafeVanillaServerData rejects marrow:grid density_function");
        check(vpGood.resourceExists(true, "testgen", "function/init.mcfunction"), "26.4.1 mcfunction kept");
        check(vpGood.resourceExists(true, "c", "tags/worldgen/biome/is_sky.json"), "26.4.1 c biome tag kept");
        checkEq(Collections.emptyList(), vpGood.listPaths(true, "c", "worldgen/biome"),
            "biome_colors.json does not appear under worldgen/biome");
        checkEq(Collections.emptyList(), vpGood.listPaths(true, "c", "worldgen/structure"),
            "structure_icons.json does not appear under worldgen/structure");
        check(VirtualPackV2.isSafeVanillaServerData(
            "data/testgen/worldgen/biome/skylands.json", biome.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "version-aware isSafeVanillaServerData accepts 26.4.1 custom biome");
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/testgen/worldgen/biome/skylands.json", biome.getBytes(StandardCharsets.UTF_8)),
            "legacy 2-arg isSafeVanillaServerData keeps pre-26.4 contract");
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/minecraft/worldgen/placed_feature/sea.json",
            "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:height_range\",\"height\":{\"relative_to_sea_level\":0}}]}"
                .getBytes(StandardCharsets.UTF_8),
            HostAbi.MC_26_1_2),
            "26.1.2 rejects 26.4.1-only relative_to_sea_level anchor");

        // 2. Native 26.4.1 worldgen/feature shadows a rejected legacy worldgen/configured_feature.
        VfsSection shadowVfs = buildVfs(
            entry("data/testgen/worldgen/feature/shadowed.json", nativeFeat),
            entry("data/testgen/worldgen/configured_feature/shadowed.json", "{\"type\":\"mekanism:ore\",\"config\":{}}"),
            entry("data/testgen/worldgen/placed_feature/shadowed.json", placedShadow)
        );
        VirtualPackV2 vpShadow = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpShadow.mountSlot(0, shadowVfs.vfs, shadowVfs.arena);
        check(vpShadow.resourceExists(true, "testgen", "worldgen/feature/shadowed.json"), "native feature kept");
        check(!vpShadow.resourceExists(true, "testgen", "worldgen/configured_feature/shadowed.json"), "bad legacy cf excluded");
        check(vpShadow.resourceExists(true, "testgen", "worldgen/placed_feature/shadowed.json"),
            "placed_feature stays resolved when valid native feature shadows bad legacy cf");

        // 3. Negative checks: loader-only keys/codecs, unregistered mod codecs, removed 26.4 modifiers, depth > 256.
        String[][] badEntries = {
            {"data/mekanism/worldgen/feature/bad_ore.json", "{\"type\":\"mekanism:ore\"}"},
            {"data/mekanism/worldgen/placed_feature/bad_ore_ref.json", "{\"feature\":\"mekanism:bad_ore\",\"placement\":[]}"},
            {"data/mekanism/worldgen/placed_feature/bad_mod.json", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"mekanism:disableable\"}]}"},
            {"data/testgen/worldgen/feature/bogus_mc.json", "{\"type\":\"minecraft:not_a_real_feature\"}"},
            {"data/testgen/worldgen/feature/nf_cond.json", "{\"neoforge:conditions\":[],\"type\":\"minecraft:no_op\"}"},
            {"data/testgen/worldgen/feature/forge_cond.json", "{\"forge:conditions\":[],\"type\":\"minecraft:no_op\"}"},
            {"data/testgen/worldgen/feature/fabric_cond.json", "{\"fabric:load_conditions\":[],\"type\":\"minecraft:no_op\"}"},
            {"data/testgen/worldgen/feature/quilt_cond.json", "{\"quilt:load_conditions\":[],\"type\":\"minecraft:no_op\"}"},
            {"data/testgen/worldgen/feature/fabric_codec.json", "{\"type\":\"fabric:custom_feature\"}"},
            {"data/testgen/worldgen/placed_feature/inline_bad.json", "{\"feature\":{\"type\":\"mekanism:ore\"},\"placement\":[]}"},
            {"data/testgen/worldgen/placed_feature/inline_bogus.json", "{\"feature\":{\"type\":\"minecraft:bogus\"},\"placement\":[]}"},
            {"data/testgen/worldgen/placed_feature/missing_mc.json", "{\"feature\":\"minecraft:no_such_feature\",\"placement\":[]}"},
            {"data/testgen/worldgen/placed_feature/old_random_offset.json", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:random_offset\",\"xz_spread\":1,\"y_spread\":1}]}"},
            {"data/testgen/worldgen/placed_feature/old_carving.json", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:carving_mask\",\"step\":\"air\"}]}"},
            {"data/testgen/worldgen/placed_feature/bad_vol.json", "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{\"type\":\"minecraft:volume_match\",\"min\":[2,0,0],\"max\":[1,0,0],\"match\":{\"type\":\"minecraft:true\"}}}]}"},
            {"data/testgen/worldgen/density_function/too_deep.json", tooDeepDf.toString()},
            {"data/testgen/worldgen/density_function/bad_marrow_type.json", "{\"type\":\"marrow:unknown\"}"},
            {"data/testgen/worldgen/density_function/bad_mod_grid.json", "{\"type\":\"testgen:grid\"}"},
            {"data/testgen/worldgen/feature/grid_as_feature.json", gridDf},
            {"data/testgen/worldgen/material_rule/grid_as_root.json", gridDf},
            {"data/testgen/dimension/grid_as_gen.json", "{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"marrow:grid\"}}"},
            {"data/testgen/dimension/grid_as_biome_src.json", "{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"minecraft:noise\",\"biome_source\":{\"type\":\"marrow:grid\"}}}"},
            {"data/testgen/worldgen/world_preset/grid_as_gen.json", "{\"dimensions\":{\"minecraft:overworld\":{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"marrow:grid\"}}}}"},
            {"data/testgen/predicate/grid_as_pred.json", gridDf},
            {"data/testgen/worldgen/world_preset/bad_gen.json", "{\"dimensions\":{\"minecraft:overworld\":{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"testgen:custom_gen\"}}}}"},
            {"data/testgen/dimension/bad_loader_type.json", "{\"type\":\"neoforge:dim\",\"generator\":{\"type\":\"minecraft:debug\"}}"},
            {"data/testgen/dimension/bad_gen.json", "{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"testgen:custom_gen\"}}"},
            {"data/testgen/worldgen/processor_list/bad_data.json", "{\"processors\":[{\"data\":{\"type\":\"testgen:bad\"},\"type\":\"minecraft:not_append_static\"}]}"},
            {"data/testgen/worldgen/noise_settings/bad_fn.json", "{\"function\":\"mekanism:bad\"}"},
            {"data/testgen/item_modifier/legacy_fn.json", "{\"function\":\"mekanism:copy_data\"}"},
            {"data/testgen/predicate/legacy_root.json", "{\"condition\":\"mekanism:custom\"}"},
            {"data/testgen/loot_table/legacy_cond.json", "{\"type\":\"minecraft:chest\",\"pools\":[{\"rolls\":1,\"conditions\":[{\"condition\":\"demo:custom_cond\"}],\"entries\":[]}]}"},
            {"data/testgen/loot_table/loader_cond.json", "{\"type\":\"minecraft:chest\",\"pools\":[{\"rolls\":1,\"condition\":\"neoforge:can_do\",\"entries\":[]}]}"},
            {"data/testgen/loot_table/inline_legacy_cond.json", "{\"type\":\"minecraft:chest\",\"pools\":[{\"rolls\":1,\"condition\":{\"condition\":\"demo:custom_cond\"},\"entries\":[]}]}"},
            {"data/testgen/worldgen/biome/BadUpper.json", biome},
            {"data/testgen/worldgen/biome/note.txt", "ignored"}
        };
        List<RawEntry> badList = new ArrayList<RawEntry>(badEntries.length);
        for (String[] be : badEntries) {
            badList.add(entry(be[0], be[1]));
        }
        VfsSection badVfs = buildVfsList(badList);
        VirtualPackV2 vpBad = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpBad.mountSlot(0, badVfs.vfs, badVfs.arena);
        Map<String, String> badReasons = vpBad.unloadedServerData();
        for (String[] be : badEntries) {
            check(badReasons.containsKey(be[0]), "26.4.1 rejects " + be[0]);
            String rest = be[0].substring("data/".length());
            int slash = rest.indexOf('/');
            check(!vpBad.resourceExists(true, rest.substring(0, slash), rest.substring(slash + 1)),
                "26.4.1 resourceExists false for " + be[0]);
            check(vpBad.getRaw(be[0]) != null, "26.4.1 getRaw retains " + be[0]);
        }
        String mekReason = badReasons.get("data/mekanism/worldgen/feature/bad_ore.json");
        check(mekReason != null && mekReason.contains("type='mekanism:ore'"),
            "custom codec reason includes offending key and value: " + mekReason);

        // 4. Full stock Minecraft 26.4.1 client.jar data/minecraft/** corpus when available.
        verifyVanilla264FullServerDataCorpus();
    }

    private static void testMc264ExtraDataLayerWorldgenFiltering() {
        String validOre = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":9,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"},"
            + "\"state\":{\"Name\":\"minecraft:iron_ore\"}}]}}";
        String badOre = "{\"type\":\"mekanism:ore\",\"config\":{}}";
        String badPlaced = "{\"feature\":\"mekanism:ore_fluorite_buried\","
            + "\"placement\":[{\"type\":\"mekanism:disableable\"}]}";
        String validRootAdv = "{\"criteria\":{\"auto\":{\"trigger\":\"minecraft:tick\"}}}";
        String validChildAdv = "{\"parent\":\"mekanism:root\",\"criteria\":{\"auto\":{\"trigger\":\"minecraft:tick\"}}}";
        String badRootAdv = "{\"criteria\":{\"auto\":{\"trigger\":\"mekanism:logged_in\"}}}";

        VfsSection vfs = buildVfs(
            // Layer 0: upstream custom-codec worldgen rejected, plus valid base entries that layer 1 must not poison.
            entry("data/mekanism/worldgen/configured_feature/ore_fluorite_buried.json", badOre),
            entry("data/mekanism/worldgen/placed_feature/ore_fluorite_buried.json", badPlaced),
            entry("data/mekanism/worldgen/configured_feature/ore_retrogen.json", badOre),
            entry("data/mekanism/worldgen/placed_feature/from_layer0_to_layer1.json",
                "{\"feature\":\"mekanism:ore_fluorite_buried\",\"placement\":[]}"),
            entry("data/mekanism/worldgen/configured_feature/keep_base.json", validOre),
            entry("data/mekanism/worldgen/placed_feature/keep_base.json",
                "{\"feature\":\"mekanism:keep_base\",\"placement\":[]}"),
            entry("data/mekanism/advancement/root.json", validRootAdv),
            entry("data/mekanism/advancement/child.json", validChildAdv),
            // Layer 1: pure-vanilla replacement pair, valid vanilla ref, plus invalid and dangling entries.
            entry("marrow_layers/1/data/mekanism/worldgen/configured_feature/ore_fluorite_buried.json", validOre),
            entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/ore_fluorite_buried.json",
                "{\"feature\":\"mekanism:ore_fluorite_buried\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}"),
            entry("marrow_layers/1/data/mekanism/worldgen/configured_feature/bad_custom.json", badOre),
            entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/bad_custom_ref.json",
                "{\"feature\":\"mekanism:bad_custom\",\"placement\":[]}"),
            entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/dangling_retrogen.json",
                "{\"feature\":\"mekanism:ore_retrogen\",\"placement\":[]}"),
            entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/dangling_missing.json",
                "{\"feature\":\"mekanism:no_such_feature\",\"placement\":[]}"),
            entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/bad_modifier.json",
                "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"mekanism:disableable\"}]}"),
            entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/vanilla_ok.json",
                "{\"feature\":\"minecraft:ore_iron\",\"placement\":[]}"),
            entry("marrow_layers/1/data/mekanism/worldgen/configured_feature/keep_base.json", badOre),
            entry("marrow_layers/1/data/mekanism/advancement/root.json", badRootAdv),
            // Layer 2: only a dangling placed_feature; trailing empty layer must be trimmed.
            entry("marrow_layers/2/data/mekanism/worldgen/placed_feature/only_dangling.json",
                "{\"feature\":\"mekanism:no_such_feature\",\"placement\":[]}")
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, vfs.vfs, vfs.arena);

        checkEq(1, vp.extraDataLayerCount(), "trailing empty layer 2 trimmed after filtering");
        check(!vp.resourceExists(true, "mekanism", "worldgen/configured_feature/ore_fluorite_buried.json"),
            "layer 0 custom-codec configured_feature excluded");
        check(!vp.resourceExists(true, "mekanism", "worldgen/placed_feature/ore_fluorite_buried.json"),
            "layer 0 custom-codec placed_feature excluded");
        check(vp.resourceExists(true, "mekanism", "worldgen/placed_feature/from_layer0_to_layer1.json"),
            "layer 0 placed_feature resolves against accepted layer 1 configured_feature");
        check(vp.resourceExists(true, "mekanism", "worldgen/configured_feature/keep_base.json"),
            "layer 0 valid configured_feature preserved when layer 1 override is rejected");
        check(vp.resourceExists(true, "mekanism", "worldgen/placed_feature/keep_base.json"),
            "layer 0 placed_feature not poisoned by rejected layer 1 configured_feature");
        check(vp.resourceExists(true, "mekanism", "advancement/root.json"),
            "layer 0 valid root advancement preserved");
        check(vp.resourceExists(true, "mekanism", "advancement/child.json"),
            "layer 0 child advancement not poisoned by rejected layer 1 root advancement");

        checkEq(
            Collections.singletonList("worldgen/configured_feature/ore_fluorite_buried.json"),
            vp.listExtraDataLayerPaths(1, "mekanism", "worldgen/configured_feature"),
            "layer 1 lists only accepted configured_feature"
        );
        checkEq(
            Arrays.asList(
                "worldgen/placed_feature/ore_fluorite_buried.json",
                "worldgen/placed_feature/vanilla_ok.json"
            ),
            vp.listExtraDataLayerPaths(1, "mekanism", "worldgen/placed_feature"),
            "layer 1 lists only resolved, vanilla-codec placed_features"
        );
        checkStr(validOre,
            vp.getExtraDataLayerResource(1, "mekanism", "worldgen/configured_feature/ore_fluorite_buried.json"),
            "layer 1 valid configured_feature served");
        check(vp.getExtraDataLayerResource(1, "mekanism", "worldgen/placed_feature/ore_fluorite_buried.json") != null,
            "layer 1 valid placed_feature served");
        check(vp.getExtraDataLayerResource(1, "mekanism", "worldgen/configured_feature/bad_custom.json") == null,
            "layer 1 custom-codec configured_feature blocked on direct read");
        check(vp.getExtraDataLayerResource(1, "mekanism", "worldgen/placed_feature/bad_custom_ref.json") == null,
            "layer 1 placed_feature referencing rejected layer 1 feature blocked");
        check(vp.getExtraDataLayerResource(1, "mekanism", "worldgen/placed_feature/dangling_retrogen.json") == null,
            "layer 1 placed_feature referencing rejected layer 0 feature blocked");
        check(vp.getExtraDataLayerResource(1, "mekanism", "worldgen/placed_feature/dangling_missing.json") == null,
            "layer 1 placed_feature referencing missing feature blocked");
        check(vp.getExtraDataLayerResource(1, "mekanism", "worldgen/placed_feature/bad_modifier.json") == null,
            "layer 1 placed_feature with custom placement modifier blocked");
        check(vp.getExtraDataLayerResource(1, "mekanism", "advancement/root.json") == null,
            "layer 1 advancement with unsupported trigger blocked");
        checkEq(Collections.emptyList(), vp.listExtraDataLayerPaths(1, "mekanism", "advancement"),
            "layer 1 rejected advancement omitted from listing");
        check(vp.getExtraDataLayerResource(2, "mekanism", "worldgen/placed_feature/only_dangling.json") == null,
            "layer 2 dangling placed_feature blocked");

        Map<String, String> unloaded = vp.unloadedServerData();
        check(unloaded.containsKey("marrow_layers/1/data/mekanism/worldgen/configured_feature/bad_custom.json"),
            "unloadedServerData records rejected layer 1 configured_feature");
        check(unloaded.containsKey("marrow_layers/1/data/mekanism/worldgen/placed_feature/dangling_retrogen.json"),
            "unloadedServerData records dangling layer 1 placed_feature (unloaded target)");
        check(unloaded.containsKey("marrow_layers/1/data/mekanism/worldgen/placed_feature/dangling_missing.json"),
            "unloadedServerData records dangling layer 1 placed_feature (missing target)");
        check(unloaded.containsKey("marrow_layers/1/data/mekanism/advancement/root.json"),
            "unloadedServerData records rejected layer 1 advancement");
        check(unloaded.containsKey("marrow_layers/2/data/mekanism/worldgen/placed_feature/only_dangling.json"),
            "unloadedServerData records dangling layer 2 placed_feature");
    }

    private static void testMc264ExtraDataLayerAdvancementCascades() {
        String okRecipe = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stone\"],"
            + "\"result\":{\"id\":\"minecraft:cobblestone\",\"count\":1}}";
        String badRecipe = "{\"type\":\"demo:custom_machine\",\"input\":\"minecraft:stone\"}";
        String tickRoot = "{\"criteria\":{\"c\":{\"trigger\":\"minecraft:tick\"}}}";
        String badRoot = "{\"criteria\":{\"c\":{\"trigger\":\"demo:custom_trigger\"}}}";
        String tickChildFmt = "{\"parent\":\"%s\",\"criteria\":{\"c\":{\"trigger\":\"minecraft:tick\"}}}";
        String recAdvFmt = "{\"parent\":\"%s\",\"criteria\":{\"r\":{\"trigger\":\"minecraft:recipe_unlocked\","
            + "\"conditions\":{\"recipe\":\"%s\"}}}}";
        String recArrBad = "{\"parent\":\"minecraft:recipes/root\",\"criteria\":{\"r\":{"
            + "\"trigger\":\"minecraft:recipe_unlocked\","
            + "\"conditions\":{\"recipes\":[\"demo:ok_l0_rec\",\"demo:bad_l1_rec\"]}}}}";
        String l1ChildOfL0 = String.format(tickChildFmt, "demo:bad_l0_root");

        VfsSection vfs = buildVfs(
            // Recipes across layers 0, 1, and 2.
            entry("data/demo/recipe/ok_l0_rec.json", okRecipe),
            entry("data/demo/recipe/bad_l0_rec.json", badRecipe),
            entry("data/demo/recipe/replaced_rec.json", badRecipe),
            entry("marrow_layers/1/data/demo/recipe/ok_l0_rec.json", badRecipe),
            entry("marrow_layers/1/data/demo/recipe/ok_l1_rec.json", okRecipe),
            entry("marrow_layers/1/data/demo/recipe/bad_l1_rec.json", badRecipe),
            entry("marrow_layers/1/data/demo/recipe/replaced_rec.json", okRecipe),
            entry("marrow_layers/2/data/demo/recipe/ok_l2_rec.json", okRecipe),

            // 1. Excluded layer-0 parent -> layer 1 -> layer 2 (cross-namespace).
            entry("data/demo/advancement/bad_l0_root.json", badRoot),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_l0.json", l1ChildOfL0),
            entry("marrow_layers/2/data/other/advancement/l2_grandchild_of_l0.json",
                String.format(tickChildFmt, "demo:l1_child_of_l0")),

            // 2. Excluded layer-1 parent -> layer 1 -> layer 2 -> layer 0 (and layer 3 trimmed).
            entry("marrow_layers/1/data/demo/advancement/bad_l1_root.json", badRoot),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_l1.json",
                String.format(tickChildFmt, "demo:bad_l1_root")),
            entry("marrow_layers/2/data/demo/advancement/l2_grandchild_of_l1.json",
                String.format(tickChildFmt, "demo:l1_child_of_l1")),
            entry("data/demo/advancement/l0_child_of_l2.json",
                String.format(tickChildFmt, "demo:l2_grandchild_of_l1")),
            entry("data/other_dead/advancement/l0_only_child.json",
                String.format(tickChildFmt, "demo:bad_l1_root")),
            entry("marrow_layers/3/data/demo/advancement/l3_only_cascaded.json",
                String.format(tickChildFmt, "demo:l2_grandchild_of_l1")),

            // 3. Unconditionally excluded loader-namespace parent on layer 1.
            entry("marrow_layers/1/data/neoforge/advancement/loader_root.json", tickRoot),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_loader.json",
                String.format(tickChildFmt, "neoforge:loader_root")),

            // 4. Extra-layer recipe_unlocked deferrals and cascades (plus valid references).
            entry("marrow_layers/1/data/demo/advancement/l1_rec_bad_l0.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:bad_l0_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_bad_l1.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:bad_l1_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_missing.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:no_such_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_arr_bad.json", recArrBad),
            entry("marrow_layers/2/data/demo/advancement/l2_child_of_bad_rec.json",
                String.format(tickChildFmt, "demo:l1_rec_bad_l1")),
            entry("data/demo/advancement/l0_child_of_bad_rec.json",
                String.format(tickChildFmt, "demo:l1_rec_missing")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_ok_l0.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:ok_l0_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_ok_l1.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:ok_l1_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_ok_l2.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:ok_l2_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_replaced.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:replaced_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_rec_vanilla.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "minecraft:stick")),

            // 5. Rejected layer-1 overrides must not poison valid layer-0 advancements (including
            // an override failing both recipe_unlocked and parent cascade to guard against double-decrement).
            entry("data/demo/advancement/keep_rec_root.json", tickRoot),
            entry("marrow_layers/1/data/demo/advancement/keep_rec_root.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:bad_l1_rec")),
            entry("data/demo/advancement/l0_child_of_keep_rec.json",
                String.format(tickChildFmt, "demo:keep_rec_root")),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_keep_rec.json",
                String.format(tickChildFmt, "demo:keep_rec_root")),

            entry("data/demo/advancement/keep_parent_root.json", tickRoot),
            entry("marrow_layers/1/data/demo/advancement/keep_parent_root.json",
                String.format(tickChildFmt, "demo:bad_l0_root")),
            entry("data/demo/advancement/l0_child_of_keep_parent.json",
                String.format(tickChildFmt, "demo:keep_parent_root")),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_keep_parent.json",
                String.format(tickChildFmt, "demo:keep_parent_root")),

            entry("data/demo/advancement/keep_both_root.json", tickRoot),
            entry("marrow_layers/1/data/demo/advancement/keep_both_root.json",
                String.format(recAdvFmt, "demo:bad_l0_root", "demo:bad_l1_rec")),
            entry("data/demo/advancement/l0_child_of_keep_both.json",
                String.format(tickChildFmt, "demo:keep_both_root")),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_keep_both.json",
                String.format(tickChildFmt, "demo:keep_both_root")),

            // 6. Valid layer-1 overrides rescue rejected layer-0 entries; all-bad copies still cascade.
            entry("data/demo/advancement/rescued_root.json", badRoot),
            entry("marrow_layers/1/data/demo/advancement/rescued_root.json", tickRoot),
            entry("data/demo/advancement/l0_child_of_rescued.json",
                String.format(tickChildFmt, "demo:rescued_root")),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_rescued.json",
                String.format(tickChildFmt, "demo:rescued_root")),

            entry("data/demo/advancement/rescued_rec_root.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:bad_l0_rec")),
            entry("marrow_layers/1/data/demo/advancement/rescued_rec_root.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:ok_l1_rec")),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_rescued_rec.json",
                String.format(tickChildFmt, "demo:rescued_rec_root")),

            entry("data/demo/advancement/rescued_parent_root.json",
                String.format(tickChildFmt, "demo:bad_l0_root")),
            entry("marrow_layers/1/data/demo/advancement/rescued_parent_root.json",
                String.format(tickChildFmt, "minecraft:story/root")),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_rescued_parent.json",
                String.format(tickChildFmt, "demo:rescued_parent_root")),

            entry("data/demo/advancement/both_bad_root.json",
                String.format(tickChildFmt, "demo:bad_l0_root")),
            entry("marrow_layers/1/data/demo/advancement/both_bad_root.json",
                String.format(tickChildFmt, "demo:bad_l1_root")),
            entry("marrow_layers/1/data/demo/advancement/l1_child_of_both_bad.json",
                String.format(tickChildFmt, "demo:both_bad_root")),

            entry("data/demo/advancement/rescued_then_rec_bad.json", badRoot),
            entry("marrow_layers/1/data/demo/advancement/rescued_then_rec_bad.json",
                String.format(recAdvFmt, "minecraft:recipes/root", "demo:no_such_rec")),
            entry("data/demo/advancement/l0_child_of_rescued_then_bad.json",
                String.format(tickChildFmt, "demo:rescued_then_rec_bad")),

            // 7. Non-deferred external parent and minecraft-namespace advancement stay kept.
            entry("marrow_layers/1/data/demo/advancement/l1_ext_parent.json",
                String.format(tickChildFmt, "extmod:unknown_root")),
            entry("marrow_layers/1/data/minecraft/advancement/mc_child.json",
                String.format(tickChildFmt, "demo:bad_l0_root"))
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, vfs.vfs, vfs.arena);

        // Trailing layer 3 trimmed; layer 2 keeps only demo:ok_l2_rec and drops empty 'other' namespace.
        checkEq(2, vp.extraDataLayerCount(), "trailing empty layer 3 trimmed after advancement cascade");
        check(!vp.getExtraDataLayerNamespaces(2).contains("other"),
            "layer 2 empty 'other' namespace removed after cascade");
        check(vp.getExtraDataLayerNamespaces(2).contains("demo"),
            "layer 2 keeps 'demo' namespace for valid recipe");
        checkEq(Collections.emptyList(), vp.listExtraDataLayerPaths(2, "demo", "advancement"),
            "layer 2 cascaded advancements omitted from listing");
        check(!vp.getNamespaces(true).contains("other_dead"),
            "layer 0 empty 'other_dead' namespace removed after cross-layer cascade");

        // Parent cascades (upward, same-layer, downward, and loader-namespace).
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_l0.json") == null,
            "layer 1 child of excluded layer 0 parent excluded");
        check(vp.getExtraDataLayerResource(2, "other", "advancement/l2_grandchild_of_l0.json") == null,
            "layer 2 cross-ns grandchild of excluded layer 0 parent excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/bad_l1_root.json") == null,
            "layer 1 invalid root excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_l1.json") == null,
            "layer 1 child of excluded layer 1 parent excluded");
        check(vp.getExtraDataLayerResource(2, "demo", "advancement/l2_grandchild_of_l1.json") == null,
            "layer 2 grandchild of excluded layer 1 parent excluded");
        check(vp.getResource(true, "demo", "advancement/l0_child_of_l2.json") == null,
            "layer 0 child of cascaded layer 2 parent excluded");
        check(vp.getResource(true, "other_dead", "advancement/l0_only_child.json") == null,
            "layer 0 child of excluded layer 1 parent excluded");
        check(vp.getExtraDataLayerResource(3, "demo", "advancement/l3_only_cascaded.json") == null,
            "layer 3 cascaded advancement blocked");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_loader.json") == null,
            "layer 1 child of unconditionally excluded loader-ns parent excluded");
        checkStr(l1ChildOfL0, vp.getRaw("marrow_layers/1/data/demo/advancement/l1_child_of_l0.json"),
            "getRaw preserves cascade-excluded extra-layer advancement");

        // recipe_unlocked cascades and valid rewrites.
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_rec_bad_l0.json") == null,
            "layer 1 adv referencing deferred layer 0 recipe excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_rec_bad_l1.json") == null,
            "layer 1 adv referencing deferred layer 1 recipe excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_rec_missing.json") == null,
            "layer 1 adv referencing missing mod recipe excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_rec_arr_bad.json") == null,
            "layer 1 adv referencing recipe array with deferred entry excluded");
        check(vp.getExtraDataLayerResource(2, "demo", "advancement/l2_child_of_bad_rec.json") == null,
            "layer 2 child of recipe-deferred layer 1 adv excluded");
        check(vp.getResource(true, "demo", "advancement/l0_child_of_bad_rec.json") == null,
            "layer 0 child of recipe-deferred layer 1 adv excluded");

        String[][] expectedKeptRec = new String[][] {
            { "l1_rec_ok_l0", "demo:ok_l0_rec" },
            { "l1_rec_ok_l1", "demo:ok_l1_rec" },
            { "l1_rec_ok_l2", "demo:ok_l2_rec" },
            { "l1_rec_replaced", "demo:replaced_rec" },
            { "l1_rec_vanilla", "minecraft:stick" }
        };
        for (String[] pair : expectedKeptRec) {
            byte[] got = vp.getExtraDataLayerResource(1, "demo", "advancement/" + pair[0] + ".json");
            check(got != null, "layer 1 valid recipe_unlocked adv kept: " + pair[0]);
            String text = new String(got, StandardCharsets.UTF_8);
            check(text.contains("\"recipes\":\"" + pair[1] + "\""),
                "layer 1 recipe_unlocked rewritten for " + pair[0] + ": " + text);
        }

        // Layer-0 entries not poisoned by rejected layer-1 overrides (including double-decrement case).
        for (String stem : new String[] { "keep_rec", "keep_parent", "keep_both" }) {
            check(vp.getExtraDataLayerResource(1, "demo", "advancement/" + stem + "_root.json") == null,
                "layer 1 invalid override excluded: " + stem);
            checkStr(tickRoot, vp.getResource(true, "demo", "advancement/" + stem + "_root.json"),
                "layer 0 valid root preserved: " + stem);
            check(vp.resourceExists(true, "demo", "advancement/l0_child_of_" + stem + ".json"),
                "layer 0 child not poisoned: " + stem);
            check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_" + stem + ".json") != null,
                "layer 1 child not poisoned: " + stem);
        }

        // Valid layer-1 overrides rescue rejected layer-0 entries; all-bad copies cascade.
        check(!vp.resourceExists(true, "demo", "advancement/rescued_root.json"),
            "layer 0 invalid rescued_root excluded");
        checkStr(tickRoot, vp.getExtraDataLayerResource(1, "demo", "advancement/rescued_root.json"),
            "layer 1 valid rescued_root kept");
        check(vp.resourceExists(true, "demo", "advancement/l0_child_of_rescued.json"),
            "layer 0 child of rescued_root kept");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_rescued.json") != null,
            "layer 1 child of rescued_root kept");

        check(!vp.resourceExists(true, "demo", "advancement/rescued_rec_root.json"),
            "layer 0 recipe-deferred rescued_rec_root excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/rescued_rec_root.json") != null,
            "layer 1 valid rescued_rec_root kept");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_rescued_rec.json") != null,
            "layer 1 child of rescued_rec_root kept");

        check(!vp.resourceExists(true, "demo", "advancement/rescued_parent_root.json"),
            "layer 0 parent-deferred rescued_parent_root excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/rescued_parent_root.json") != null,
            "layer 1 valid rescued_parent_root kept");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_rescued_parent.json") != null,
            "layer 1 child of rescued_parent_root kept");

        check(!vp.resourceExists(true, "demo", "advancement/both_bad_root.json"),
            "layer 0 both_bad_root excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/both_bad_root.json") == null,
            "layer 1 both_bad_root excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_both_bad.json") == null,
            "layer 1 child of both_bad_root cascade-excluded once all copies fail");

        check(!vp.resourceExists(true, "demo", "advancement/rescued_then_rec_bad.json"),
            "layer 0 rescued_then_rec_bad excluded");
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/rescued_then_rec_bad.json") == null,
            "layer 1 rescued_then_rec_bad excluded for missing recipe");
        check(!vp.resourceExists(true, "demo", "advancement/l0_child_of_rescued_then_bad.json"),
            "layer 0 child of rescued_then_rec_bad cascade-excluded");

        // External non-deferred parent and minecraft-namespace advancement stay kept.
        check(vp.getExtraDataLayerResource(1, "demo", "advancement/l1_ext_parent.json") != null,
            "layer 1 adv with non-deferred external parent kept");
        check(vp.getExtraDataLayerResource(1, "minecraft", "advancement/mc_child.json") != null,
            "layer 1 minecraft-namespace adv never deferred");

        // Exact layer-1 listing and unloadedServerData reasons (no double-counting).
        checkEq(
            Arrays.asList(
                "advancement/l1_child_of_keep_both.json",
                "advancement/l1_child_of_keep_parent.json",
                "advancement/l1_child_of_keep_rec.json",
                "advancement/l1_child_of_rescued.json",
                "advancement/l1_child_of_rescued_parent.json",
                "advancement/l1_child_of_rescued_rec.json",
                "advancement/l1_ext_parent.json",
                "advancement/l1_rec_ok_l0.json",
                "advancement/l1_rec_ok_l1.json",
                "advancement/l1_rec_ok_l2.json",
                "advancement/l1_rec_replaced.json",
                "advancement/l1_rec_vanilla.json",
                "advancement/rescued_parent_root.json",
                "advancement/rescued_rec_root.json",
                "advancement/rescued_root.json"
            ),
            vp.listExtraDataLayerPaths(1, "demo", "advancement"),
            "layer 1 lists only surviving demo advancements"
        );
        Map<String, String> unloaded = vp.unloadedServerData();
        checkEq(unloaded.size(), vp.deferredServerDataCount(),
            "deferredServerDataCount matches unloadedServerData size with no double-counting");
        check(unloaded.get("marrow_layers/1/data/demo/advancement/l1_child_of_l0.json")
                .contains("parent advancement 'demo:bad_l0_root'"),
            "unloaded reason records layer 0 parent");
        check(unloaded.get("marrow_layers/2/data/other/advancement/l2_grandchild_of_l0.json")
                .contains("parent advancement 'demo:l1_child_of_l0'"),
            "unloaded reason records layer 1 parent");
        check(unloaded.get("data/demo/advancement/l0_child_of_l2.json")
                .contains("parent advancement 'demo:l2_grandchild_of_l1'"),
            "unloaded reason records layer 2 parent");
        check(unloaded.get("marrow_layers/1/data/demo/advancement/l1_rec_bad_l0.json")
                .contains("demo:bad_l0_rec"),
            "unloaded reason records deferred layer 0 recipe");
        check(unloaded.get("marrow_layers/1/data/demo/advancement/l1_rec_bad_l1.json")
                .contains("demo:bad_l1_rec"),
            "unloaded reason records deferred layer 1 recipe");
        check(unloaded.get("marrow_layers/1/data/demo/advancement/l1_rec_missing.json")
                .contains("demo:no_such_rec"),
            "unloaded reason records missing mod recipe");
        check(unloaded.get("marrow_layers/1/data/demo/advancement/l1_rec_arr_bad.json")
                .contains("demo:bad_l1_rec"),
            "unloaded reason records deferred recipe in array");
        check(unloaded.get("marrow_layers/1/data/demo/advancement/keep_both_root.json")
                .contains("demo:bad_l1_rec"),
            "keep_both_root override keeps its recipe deferral reason without overwrite");
        check(unloaded.get("marrow_layers/2/data/demo/advancement/l2_child_of_bad_rec.json")
                .contains("parent advancement 'demo:l1_rec_bad_l1'"),
            "unloaded reason records recipe-deferred parent");

        // Pre-26.4 still runs extra-layer parent cascade while keeping recipe_unlocked untouched.
        VirtualPackV2 vp261 = new VirtualPackV2(HostAbi.MC_26_1_2);
        vp261.mountSlot(0, vfs.vfs, vfs.arena);
        check(vp261.getExtraDataLayerResource(1, "demo", "advancement/l1_child_of_l0.json") == null,
            "26.1.2 cascades excluded layer 0 parent onto layer 1");
        check(vp261.getExtraDataLayerResource(2, "demo", "advancement/l2_grandchild_of_l1.json") == null,
            "26.1.2 cascades excluded layer 1 parent onto layer 2");
        check(vp261.getExtraDataLayerResource(1, "demo", "advancement/l1_rec_missing.json") != null,
            "26.1.2 does not run 26.4+ recipe_unlocked deferral on extra layers");
        check(vp261.getExtraDataLayerResource(1, "demo", "advancement/keep_both_root.json") == null,
            "26.1.2 cascades keep_both_root layer 1 override via parent");
        check(vp261.resourceExists(true, "demo", "advancement/l0_child_of_keep_both.json"),
            "26.1.2 keeps layer 0 child of keep_both_root");
    }

    private static Path locateMc264Jar() {
        String env = System.getenv("MARROW_MC264_JAR");
        if (env != null && !env.trim().isEmpty()) {
            Path p = Paths.get(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        Path prismDir = locatePrismDir();
        if (prismDir != null) {
            Path p = prismDir.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("26.4.1").resolve("minecraft-26.4.1-client.jar");
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    private static void verifyVanilla264FullServerDataCorpus() throws IOException {
        Path jarPath = locateMc264Jar();
        if (jarPath == null) {
            return;
        }
        List<RawEntry> mcEntries = new ArrayList<RawEntry>();
        List<RawEntry> tgEntries = new ArrayList<RawEntry>();
        List<RawEntry> pfOnlyEntries = new ArrayList<RawEntry>();
        List<RawEntry> optPackEntries = new ArrayList<RawEntry>();
        Set<String> featureStems = new java.util.HashSet<String>();
        int jsonCount = 0;
        try (ZipFile zip = new ZipFile(jarPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String name = ze.getName();
                if (ze.isDirectory() || !name.startsWith("data/minecraft/")) {
                    continue;
                }
                byte[] raw;
                try (InputStream in = zip.getInputStream(ze)) {
                    raw = readAllStream(in);
                }
                if (name.endsWith(".json")) {
                    jsonCount++;
                }
                mcEntries.add(entryRaw(name.getBytes(StandardCharsets.UTF_8), raw));
                String rel = name.substring("data/minecraft/".length());
                if (rel.startsWith("datapacks/")) {
                    int marker = rel.indexOf("/data/minecraft/");
                    if (marker > 0) {
                        String sub = rel.substring(marker + "/data/minecraft/".length());
                        optPackEntries.add(entryRaw(("data/testgen/" + sub).getBytes(StandardCharsets.UTF_8), raw));
                    }
                    continue;
                }
                tgEntries.add(entryRaw(("data/testgen/" + rel).getBytes(StandardCharsets.UTF_8), raw));
                if (rel.startsWith("worldgen/feature/") && rel.endsWith(".json")) {
                    featureStems.add(rel.substring("worldgen/feature/".length(), rel.length() - ".json".length()));
                } else if (rel.startsWith("worldgen/placed_feature/") && rel.endsWith(".json")) {
                    pfOnlyEntries.add(entryRaw(("data/testgen/" + rel).getBytes(StandardCharsets.UTF_8), raw));
                }
            }
        }
        Set<String> builtins = VirtualPackV2.builtinVanillaConfiguredFeatures(HostAbi.MC_26_4_1);
        checkEq(featureStems.size(), builtins.size(), "26.4.1 built-in feature table size matches client.jar");
        check(builtins.equals(featureStems), "26.4.1 built-in feature table matches client.jar stems exactly");

        VfsSection mcVfs = buildVfsList(mcEntries);
        VirtualPackV2 vpMc = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpMc.mountSlot(0, mcVfs.vfs, mcVfs.arena);
        check(vpMc.unloadedServerData().isEmpty(),
            "26.4.1 data/minecraft/** has 0 unloaded, got " + vpMc.unloadedServerData().size()
                + ": " + vpMc.unloadedServerData().entrySet().stream().limit(5).toList());
        checkEq(0, vpMc.skippedInvalidEntryCount(), "26.4.1 data/minecraft/** has 0 skipped");

        VfsSection tgVfs = buildVfsList(tgEntries);
        VirtualPackV2 vpTg = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpTg.mountSlot(0, tgVfs.vfs, tgVfs.arena);
        check(vpTg.unloadedServerData().isEmpty(),
            "26.4.1 mirrored data/testgen/** has 0 unloaded, got " + vpTg.unloadedServerData().size()
                + ": " + vpTg.unloadedServerData().entrySet().stream().limit(5).toList());
        checkEq(0, vpTg.skippedInvalidEntryCount(), "26.4.1 mirrored data/testgen/** has 0 skipped");

        VfsSection pfVfs = buildVfsList(pfOnlyEntries);
        VirtualPackV2 vpPf = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpPf.mountSlot(0, pfVfs.vfs, pfVfs.arena);
        check(vpPf.unloadedServerData().isEmpty(),
            "26.4.1 standalone placed_feature/** resolves against built-in vanilla features, got: "
                + vpPf.unloadedServerData().entrySet().stream().limit(5).toList());

        if (!optPackEntries.isEmpty()) {
            VfsSection optVfs = buildVfsList(optPackEntries);
            VirtualPackV2 vpOpt = new VirtualPackV2(HostAbi.MC_26_4_1);
            vpOpt.mountSlot(0, optVfs.vfs, optVfs.arena);
            check(vpOpt.unloadedServerData().isEmpty(),
                "26.4.1 optional datapacks mirrored to testgen have 0 unloaded, got: "
                    + vpOpt.unloadedServerData().entrySet().stream().limit(5).toList());
        }

        System.out.println("[VirtualPackV2Test] vanilla 26.4.1 full corpus: mc=" + mcEntries.size()
            + " (json=" + jsonCount + ") testgen=" + tgEntries.size()
            + " features=" + featureStems.size() + " placed_standalone=" + pfOnlyEntries.size()
            + " opt_datapacks=" + optPackEntries.size() + " unloaded=0");
    }

    private static void checkStr(String expected, byte[] actual, String msg) {
        if (actual == null) {
            throw new AssertionError("FAIL: " + msg + " expected='" + expected + "' actual=null");
        }
        String got = new String(actual, StandardCharsets.UTF_8);
        if (!expected.equals(got)) {
            throw new AssertionError("FAIL: " + msg + " expected='" + expected + "' actual='" + got + "'");
        }
        checksPassed++;
    }

    private static void testIssue410ZeroCopyMountCompactSlotsAndCloseSafety() throws Exception {
        // 1. Zero-copy mountSlot parity with mountClotFile on MC 26.4.1 (CLIENT_RESOURCES,
        //    SERVER_DATA including #421 worldgen validation, MCNT, non-ASCII, and >512 B keys).
        String longSeg = "a".repeat(260);
        String longRel = "textures/block/" + longSeg + "/" + longSeg + ".png";
        String nonAsciiRel = "textures/block/caf\u00E9.png";
        String biome = "{\"carvers\":[],\"downfall\":0.5,\"effects\":{\"water_color\":\"#3f76e4\"},"
            + "\"features\":[[],[],[],[],[],[],[],[],[],[],[\"zc:marker_placed\"]],"
            + "\"has_precipitation\":false,\"temperature\":0.6}";
        String nativeFeat = "{\"type\":\"minecraft:no_op\"}";
        String placedMarker = "{\"feature\":\"zc:marker\",\"placement\":[]}";
        String noise = "{\"firstOctave\":-7,\"amplitudes\":[1.0,1.0]}";
        String badFeat = "{\"type\":\"zc:unknown_custom_feature\"}";
        String badNoise = "{not valid json";
        String tagJson = "{\"values\":[\"zc:gem\"]}";
        String animMcmeta = "{\"animation\":{\"frametime\":2,\"frames\":[]}}";
        String gemModel = "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"zc:item/gem\"}}";
        String crossBlockModel = "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"zc:block/cross\"}}";

        VfsSection sec = buildVfs(
            entry("assets/zc/textures/block/ore.png", "ore-png-bytes"),
            entry("assets/zc/textures/block/anim.png.mcmeta", animMcmeta),
            entry("assets/zc/models/item/gem.json", gemModel),
            entry("assets/zc/models/block/cross.json", crossBlockModel),
            entry("assets/zc/lang/en_us.json", "{\"item.zc.gem\":\"Gem\"}"),
            entry("assets/zc/" + nonAsciiRel, "utf8-png"),
            entry("assets/zc/" + longRel, "long-key-png"),
            entry("data/zc/worldgen/biome/skylands.json", biome),
            entry("data/zc/worldgen/feature/marker.json", nativeFeat),
            entry("data/zc/worldgen/placed_feature/marker_placed.json", placedMarker),
            entry("data/zc/worldgen/noise/ridge.json", noise),
            entry("data/zc/worldgen/feature/bad_custom.json", badFeat),
            entry("data/zc/worldgen/noise/bad_json.json", badNoise),
            entry("data/zc/tags/item/gems.json", tagJson)
        );
        byte[] mcnt0 = buildMinimalMcnt("zc:gem");
        byte[] clot0 = buildClotImageWithMcnt(sec.vfs, sec.count, sec.arena, mcnt0);
        byte[] mcnt1 = buildMinimalMcnt("zc:cross");
        byte[] clot1 = buildMcntOnlyClotImage(mcnt1);

        Path tmpDir = Files.createTempDirectory("marrow-vpack-410-");
        Path clotFile0 = tmpDir.resolve("pack0.clot");
        Path clotFile1 = tmpDir.resolve("pack1.clot");
        Path tamperedFile = tmpDir.resolve("tampered.clot");
        try {
            Files.write(clotFile0, clot0);
            Files.write(clotFile1, clot1);
            byte[] tampered = clot0.clone();
            tampered[tampered.length - 1] ^= 0x40;
            Files.write(tamperedFile, tampered);

            VirtualPackV2 vpFile = new VirtualPackV2(HostAbi.MC_26_4_1);
            vpFile.mountClotFile(0, clotFile0);
            vpFile.mountClotFile(1, clotFile1);
            check(!vpFile.isSlotOffHeap(0), "i410: mountClotFile uses heap slot");

            // Standalone mountClotFile still verifies BLAKE3-256 and rejects tampered images.
            expectIae(() -> {
                try {
                    new VirtualPackV2(HostAbi.MC_26_4_1).mountClotFile(0, tamperedFile);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }, "i410: mountClotFile rejects tampered .clot");

            try (java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared()) {
                java.lang.foreign.MemorySegment vfsSeg = backing.allocate(sec.vfs.length, 64L);
                java.lang.foreign.MemorySegment arenaSeg = backing.allocate(sec.arena.length, 64L);
                java.lang.foreign.MemorySegment mcnt0Seg = backing.allocate(mcnt0.length, 64L);
                java.lang.foreign.MemorySegment mcnt1Seg = backing.allocate(mcnt1.length, 64L);
                java.lang.foreign.MemorySegment.copy(sec.vfs, 0, vfsSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, sec.vfs.length);
                java.lang.foreign.MemorySegment.copy(sec.arena, 0, arenaSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, sec.arena.length);
                java.lang.foreign.MemorySegment.copy(mcnt0, 0, mcnt0Seg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, mcnt0.length);
                java.lang.foreign.MemorySegment.copy(mcnt1, 0, mcnt1Seg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, mcnt1.length);

                java.lang.foreign.Arena view0 = java.lang.foreign.Arena.ofShared();
                OffHeapRegion vfsReg = FfmNativeBackend.wrapReadOnly(vfsSeg.address(), sec.vfs.length, view0);
                OffHeapRegion arenaReg = FfmNativeBackend.wrapReadOnly(arenaSeg.address(), sec.arena.length, view0);
                OffHeapRegion mcnt0Reg = FfmNativeBackend.wrapReadOnly(mcnt0Seg.address(), mcnt0.length, view0);
                expectIae(() -> vfsReg.putByte(0L, (byte) 1), "i410: wrapReadOnly rejects writes");

                java.lang.foreign.Arena view1 = java.lang.foreign.Arena.ofShared();
                OffHeapRegion mcnt1Reg = FfmNativeBackend.wrapReadOnly(mcnt1Seg.address(), mcnt1.length, view1);
                java.util.concurrent.atomic.AtomicInteger close0 = new java.util.concurrent.atomic.AtomicInteger();
                java.util.concurrent.atomic.AtomicInteger close1 = new java.util.concurrent.atomic.AtomicInteger();

                VirtualPackV2 vpOff = new VirtualPackV2(HostAbi.MC_26_4_1);
                vpOff.mountSlot(0, vfsReg, arenaReg, mcnt0Reg, () -> {
                    close0.incrementAndGet();
                    view0.close();
                });
                // MCNT-only slot retains no off-heap view, so onClose runs immediately.
                vpOff.mountSlot(1, null, null, mcnt1Reg, () -> {
                    close1.incrementAndGet();
                    view1.close();
                });
                check(vpOff.isSlotOffHeap(0), "i410: mountSlot installs OffHeapSlot");
                check(vpOff.isSlotMounted(1) && !vpOff.isSlotOffHeap(1), "i410: MCNT-only slot mounted without off-heap retain");
                checkEq(1, close1.get(), "i410: MCNT-only slot closes view immediately");
                check(!view1.scope().isAlive(), "i410: MCNT-only view arena closed");
                checkEq(0, close0.get(), "i410: active slot 0 view stays open");

                checkEq(vpFile.getNamespaces(false), vpOff.getNamespaces(false), "i410: client namespaces parity");
                checkEq(vpFile.getNamespaces(true), vpOff.getNamespaces(true), "i410: server namespaces parity");
                checkEq(vpFile.listPaths(false, "zc", ""), vpOff.listPaths(false, "zc", ""), "i410: client listPaths parity");
                checkEq(vpFile.listPaths(true, "zc", ""), vpOff.listPaths(true, "zc", ""), "i410: server listPaths parity");
                checkEq(vpFile.serverDataDigestHex(), vpOff.serverDataDigestHex(), "i410: serverDataDigestHex parity");
                check(Arrays.equals(vpFile.getRootResource("pack.mcmeta"), vpOff.getRootResource("pack.mcmeta")),
                    "i410: pack.mcmeta parity");

                String[] clientKeys = {
                    "textures/block/ore.png", "textures/block/anim.png.mcmeta", "models/item/gem.json",
                    "items/gem.json", "items/cross.json", "lang/en_us.json", nonAsciiRel, longRel,
                    "textures/block/missing.png"
                };
                for (String k : clientKeys) {
                    checkEq(vpFile.resourceExists(false, "zc", k), vpOff.resourceExists(false, "zc", k), "i410: client exists " + k);
                    check(Arrays.equals(vpFile.getResource(false, "zc", k), vpOff.getResource(false, "zc", k)), "i410: client bytes " + k);
                }
                check(vpOff.getResource(false, "zc", "items/cross.json") != null, "i410: MCNT-only slot synthesizes cross item def");
                checkStr("utf8-png", vpOff.getResource(false, "zc", nonAsciiRel), "i410: non-ASCII key lookup");
                checkStr("long-key-png", vpOff.getResource(false, "zc", longRel), "i410: >512 B key lookup");

                String[] serverKeys = {
                    "worldgen/biome/skylands.json", "worldgen/feature/marker.json",
                    "worldgen/placed_feature/marker_placed.json", "worldgen/noise/ridge.json",
                    "worldgen/feature/bad_custom.json", "worldgen/noise/bad_json.json",
                    "tags/item/gems.json", "worldgen/noise/missing.json"
                };
                for (String k : serverKeys) {
                    checkEq(vpFile.resourceExists(true, "zc", k), vpOff.resourceExists(true, "zc", k), "i410: server exists " + k);
                    check(Arrays.equals(vpFile.getResource(true, "zc", k), vpOff.getResource(true, "zc", k)), "i410: server bytes " + k);
                }
                check(vpOff.getResource(true, "zc", "worldgen/biome/skylands.json") != null, "i410: #421 valid biome accepted");
                check(vpOff.getResource(true, "zc", "worldgen/feature/bad_custom.json") == null, "i410: #421 invalid feature rejected");
                check(vpOff.getResource(true, "zc", "worldgen/noise/bad_json.json") == null, "i410: #421 invalid JSON rejected");

                Map<String, String> fileListed = new LinkedHashMap<>();
                Map<String, String> offListed = new LinkedHashMap<>();
                vpFile.listResources(false, "zc", "", (p, b) -> fileListed.put(p, new String(b, StandardCharsets.UTF_8)));
                vpOff.listResources(false, "zc", "", (p, b) -> offListed.put(p, new String(b, StandardCharsets.UTF_8)));
                checkEq(fileListed, offListed, "i410: client listResources parity");
                fileListed.clear();
                offListed.clear();
                vpFile.listResources(true, "zc", "", (p, b) -> fileListed.put(p, new String(b, StandardCharsets.UTF_8)));
                vpOff.listResources(true, "zc", "", (p, b) -> offListed.put(p, new String(b, StandardCharsets.UTF_8)));
                checkEq(fileListed, offListed, "i410: server listResources parity");

                // Unsorted VFS throws without invoking onClose (caller keeps ownership).
                java.lang.foreign.MemorySegment badVfsSeg = backing.allocate(64L, 64L);
                badVfsSeg.set(java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED.withOrder(java.nio.ByteOrder.LITTLE_ENDIAN), 0L, 10L);
                badVfsSeg.set(java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED.withOrder(java.nio.ByteOrder.LITTLE_ENDIAN), 8L, 2L);
                OffHeapRegion badVfs = FfmNativeBackend.wrapReadOnly(badVfsSeg.address(), 64L, view0);
                java.util.concurrent.atomic.AtomicInteger badClose = new java.util.concurrent.atomic.AtomicInteger();
                expectIae(() -> vpOff.mountSlot(3, badVfs, arenaReg, null, badClose::incrementAndGet),
                    "i410: unsorted off-heap VFS rejected");
                checkEq(0, badClose.get(), "i410: failed mountSlot does not invoke onClose");

                vpOff.close();
                vpOff.close();
                checkEq(1, close0.get(), "i410: close invokes onClose exactly once");
                check(!view0.scope().isAlive() && vfsReg.isClosed(), "i410: view0 closed after vp.close()");
                expectIse(() -> vfsReg.getByte(0L), "i410: closed OffHeapRegion throws ISE instead of UAF");
                check(vpOff.getResource(false, "zc", "textures/block/ore.png") == null, "i410: getResource null after close");
                check(!vpOff.resourceExists(false, "zc", "textures/block/ore.png"), "i410: resourceExists false after close");
            }
        } finally {
            Files.deleteIfExists(clotFile0);
            Files.deleteIfExists(clotFile1);
            Files.deleteIfExists(tamperedFile);
            Files.deleteIfExists(tmpDir);
        }

        // 2. Compact mountedSlots precedence, sparse unmount/remount, and lazy legacy colon keys on 26.4.1.
        VfsSection s0 = buildVfs(entry("assets/sp/a.txt", "s0"), entry("root.txt", "r0"));
        VfsSection s5 = buildVfs(entry("assets/sp/a.txt", "s5"), entry("assets/sp/b.txt", "s5b"), entry("root.txt", "r5"));
        VfsSection s5New = buildVfs(entry("assets/sp/a.txt", "s5-new"));
        VfsSection s17 = buildVfs(entry("sp:legacy.txt", "s17-colon"), entry("assets/sp/c.txt", "s17c"));
        VfsSection s255 = buildVfs(entry("assets/sp/a.txt", "s255"), entry("assets/sp/d.txt", "s255d"));
        try (java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared()) {
            java.util.concurrent.atomic.AtomicInteger c0 = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger c5 = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger c5n = new java.util.concurrent.atomic.AtomicInteger();
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            check(Arrays.equals(new int[0], vp.mountedSlotsSnapshot()), "i410: initial mountedSlots empty");
            vp.mountSlot(255, s255.vfs, s255.arena);
            mountOffHeapCopy(vp, 0, s0, backing, c0::incrementAndGet);
            vp.mountSlot(17, s17.vfs, s17.arena);
            mountOffHeapCopy(vp, 5, s5, backing, c5::incrementAndGet);
            check(Arrays.equals(new int[] { 0, 5, 17, 255 }, vp.mountedSlotsSnapshot()), "i410: mountedSlots sorted ascending");
            checkEq(4, vp.mountedSlotCount(), "i410: mountedSlotCount 4");
            checkStr("s0", vp.getResource(false, "sp", "a.txt"), "i410: slot 0 wins");
            checkStr("r0", vp.getRootResource("root.txt"), "i410: root slot 0 wins");
            checkStr("s0", vp.getRaw("assets/sp/a.txt"), "i410: getRaw slot 0 wins");
            // Legacy colon key in slot 17 still resolves on 26.4.1 even before ensureIndex().
            checkStr("s17-colon", vp.getResource(false, "sp", "legacy.txt"), "i410: legacy colon key resolves lazily");
            check(vp.resourceExists(false, "sp", "legacy.txt"), "i410: legacy colon key exists");

            vp.unmountSlot(0);
            checkEq(1, c0.get(), "i410: unmountSlot closes slot 0");
            check(Arrays.equals(new int[] { 5, 17, 255 }, vp.mountedSlotsSnapshot()), "i410: mountedSlots after unmount 0");
            checkStr("s5", vp.getResource(false, "sp", "a.txt"), "i410: slot 5 wins after unmount 0");
            checkStr("r5", vp.getRootResource("root.txt"), "i410: root slot 5 wins after unmount 0");

            mountOffHeapCopy(vp, 5, s5New, backing, c5n::incrementAndGet);
            checkEq(1, c5.get(), "i410: remount closes replaced slot 5");
            checkEq(0, c5n.get(), "i410: new slot 5 stays open");
            check(Arrays.equals(new int[] { 5, 17, 255 }, vp.mountedSlotsSnapshot()), "i410: mountedSlots unchanged on remount");
            checkStr("s5-new", vp.getResource(false, "sp", "a.txt"), "i410: remounted slot 5 wins");
            check(vp.getResource(false, "sp", "b.txt") == null, "i410: replaced slot 5 old key gone");

            vp.unmountSlot(17);
            check(Arrays.equals(new int[] { 5, 255 }, vp.mountedSlotsSnapshot()), "i410: mountedSlots after unmount 17");
            check(vp.getResource(false, "sp", "legacy.txt") == null, "i410: legacy colon key gone after unmount 17");
            checkStr("s255d", vp.getResource(false, "sp", "d.txt"), "i410: slot 255 still readable");

            vp.close();
            checkEq(1, c5n.get(), "i410: close releases remounted slot 5");
            check(Arrays.equals(new int[0], vp.mountedSlotsSnapshot()), "i410: mountedSlots empty after close");
            checkEq(0, vp.mountedSlotCount(), "i410: mountedSlotCount 0 after close");
        }

        // 3. Concurrent reader threads racing vp.close() + immediate backing free (no UAF, no leaked ISE).
        VfsSection raceSec = buildVfs(
            entry("assets/rc/textures/a.png", "payload-a-0123456789abcdef"),
            entry("assets/rc/textures/b.png", "payload-b-0123456789abcdef"),
            entry("root.txt", "root-payload")
        );
        for (int round = 0; round < 6; round++) {
            java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared();
            java.lang.foreign.MemorySegment vSeg = backing.allocate(raceSec.vfs.length, 64L);
            java.lang.foreign.MemorySegment aSeg = backing.allocate(raceSec.arena.length, 64L);
            java.lang.foreign.MemorySegment.copy(raceSec.vfs, 0, vSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, raceSec.vfs.length);
            java.lang.foreign.MemorySegment.copy(raceSec.arena, 0, aSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, raceSec.arena.length);
            java.lang.foreign.Arena view = java.lang.foreign.Arena.ofShared();
            OffHeapRegion vReg = FfmNativeBackend.wrapReadOnly(vSeg.address(), raceSec.vfs.length, view);
            OffHeapRegion aReg = FfmNativeBackend.wrapReadOnly(aSeg.address(), raceSec.arena.length, view);
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            vp.mountSlot(0, vReg, aReg, null, view::close);
            vp.getNamespaces(false);

            java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(4);
            java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            Thread[] readers = new Thread[4];
            for (int t = 0; t < readers.length; t++) {
                readers[t] = new Thread(() -> {
                    started.countDown();
                    try {
                        int iter = 0;
                        while (!stop.get()) {
                            byte[] got = vp.getResource(false, "rc", (iter & 1) == 0 ? "textures/a.png" : "textures/miss.png");
                            if (got != null && got.length != 26) {
                                throw new AssertionError("corrupt payload len=" + got.length);
                            }
                            vp.resourceExists(false, "rc", "textures/b.png");
                            vp.getRootResource("root.txt");
                            if ((iter & 15) == 0) {
                                vp.listResources(false, "rc", "textures", (p, b) -> {});
                            }
                            iter++;
                        }
                    } catch (Throwable ex) {
                        failure.compareAndSet(null, ex);
                    }
                }, "vpack-410-reader-" + t);
                readers[t].start();
            }
            check(started.await(5, java.util.concurrent.TimeUnit.SECONDS), "i410: readers started round " + round);
            Thread.sleep(2L);
            if ((round & 1) == 0) {
                vp.close();
            } else {
                // Simulate direct backend shutdown closing the view Arena before vp.close().
                view.close();
            }
            check(!view.scope().isAlive(), "i410: view scope dead before backing free round " + round);
            backing.close();
            Thread.sleep(2L);
            stop.set(true);
            for (Thread r : readers) {
                r.join(5000L);
                check(!r.isAlive(), "i410: reader exited cleanly round " + round);
            }
            if (failure.get() != null) {
                throw new AssertionError("i410: concurrent reader failed in round " + round, failure.get());
            }
            check(vp.getResource(false, "rc", "textures/a.png") == null, "i410: post-close getResource null round " + round);
            check(!vp.resourceExists(false, "rc", "textures/b.png"), "i410: post-close resourceExists false round " + round);
            if ((round & 1) == 1) {
                vp.invalidateIndex();
                check(vp.getNamespaces(false).isEmpty(), "i410: ensureIndex skips externally closed slot");
                // view is already closed; avoid double-close in test helper by not calling vp.close() here.
            }
        }
    }

    private static void mountOffHeapCopy(
        VirtualPackV2 vp,
        int slot,
        VfsSection sec,
        java.lang.foreign.Arena backing,
        Runnable onClose
    ) {
        java.lang.foreign.MemorySegment vSeg = backing.allocate(sec.vfs.length, 64L);
        java.lang.foreign.MemorySegment aSeg = backing.allocate(sec.arena.length, 64L);
        java.lang.foreign.MemorySegment.copy(sec.vfs, 0, vSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, sec.vfs.length);
        java.lang.foreign.MemorySegment.copy(sec.arena, 0, aSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, sec.arena.length);
        java.lang.foreign.Arena view = java.lang.foreign.Arena.ofShared();
        OffHeapRegion vReg = FfmNativeBackend.wrapReadOnly(vSeg.address(), sec.vfs.length, view);
        OffHeapRegion aReg = FfmNativeBackend.wrapReadOnly(aSeg.address(), sec.arena.length, view);
        vp.mountSlot(slot, vReg, aReg, null, () -> {
            view.close();
            if (onClose != null) {
                onClose.run();
            }
        });
    }

    private static void testBuiltinResourcePacks() {
        check(VirtualPackV2.isSafeBuiltinPackId("supporteatinganimation"), "bp id: simple");
        check(VirtualPackV2.isSafeBuiltinPackId("clientsort-dark-mode_1.0"), "bp id: dash/underscore/dot");
        check(!VirtualPackV2.isSafeBuiltinPackId(""), "bp id: empty rejected");
        check(!VirtualPackV2.isSafeBuiltinPackId("."), "bp id: dot rejected");
        check(!VirtualPackV2.isSafeBuiltinPackId(".."), "bp id: dotdot rejected");
        check(!VirtualPackV2.isSafeBuiltinPackId(".lead"), "bp id: leading dot rejected");
        check(!VirtualPackV2.isSafeBuiltinPackId("trail."), "bp id: trailing dot rejected");
        check(!VirtualPackV2.isSafeBuiltinPackId("a..b"), "bp id: double dot rejected");
        check(!VirtualPackV2.isSafeBuiltinPackId("BadCase"), "bp id: uppercase rejected");
        check(!VirtualPackV2.isSafeBuiltinPackId("a:b"), "bp id: colon rejected");

        // Baseline digest without marrow_packs/.
        VfsSection baseOnly = buildVfs(
            entry("assets/eatinganimationid/textures/item/apple_0.png", "BASEPNG"),
            entry("data/eatinganimation/tags/item/demo.json", "{\"values\":[\"minecraft:apple\"]}")
        );
        VirtualPackV2 vpBase = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpBase.mountSlot(0, baseOnly.vfs, baseOnly.arena);
        String baseDigest = vpBase.serverDataDigestHex();

        String eaMeta = "{\"pack\":{\"min_format\":104,\"max_format\":104,\"description\":\"\\u00a7c\\u00a7lEating Animation\"},"
            + "\"marrow\":{\"title\":\"Eating Animation: Mod Support\",\"activation\":\"default_enabled\",\"only_loaded_namespaces\":true}}";
        String csMeta = "{\"pack\":{\"min_format\":84,\"max_format\":999,\"description\":\"Dark-mode\"}}";
        String reqMeta = "{\"pack\":{\"min_format\":104,\"max_format\":104,\"description\":\"Req\"},"
            + "\"marrow\":{\"activation\":\"always_enabled\"}}";
        String fooMeta = "{\"pack\":{\"min_format\":104,\"max_format\":104,\"description\":\"Foo\"}}";

        VfsSection withPacks = buildVfs(
            entry("assets/eatinganimationid/textures/item/apple_0.png", "BASEPNG"),
            entry("data/eatinganimation/tags/item/demo.json", "{\"values\":[\"minecraft:apple\"]}"),
            // Valid default_enabled + only_loaded_namespaces pack.
            entry("marrow_packs/eatinganimation/supporteatinganimation/pack.mcmeta", eaMeta),
            entry("marrow_packs/eatinganimation/supporteatinganimation/pack.png", "EAICON"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/assets/minecraft/items/apple.json", "{\"mc\":1}"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/assets/eatinganimation/items/own.json", "{\"own\":1}"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/assets/eatinganimationid/textures/item/x.png", "X"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/assets/farmersdelight/items/hamburger.json", "{\"fd\":1}"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/assets/farmersdelight/models/item/hamburger_eating_0.json", "{\"m\":0}"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/assets/adorn/items/mug.json", "{\"ad\":1}"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/assets/winterly/items/tea.json", "{\"wi\":1}"),
            // Valid optional pack (no marrow section, no pack.png).
            entry("marrow_packs/clientsort/clientsort-dark-mode/pack.mcmeta", csMeta),
            entry("marrow_packs/clientsort/clientsort-dark-mode/assets/unloadedns/textures/gui/sprites/widget/sort.png", "DARK"),
            // Valid always_enabled pack + (modId, packId) sort check: "foo" < "foo-bar" even though '-' < ':'.
            entry("marrow_packs/foo-bar/a/pack.mcmeta", fooMeta),
            entry("marrow_packs/foo/z/pack.mcmeta", reqMeta),
            // Disallowed / malformed packs that must be skipped (fail-closed).
            entry("marrow_packs/marrow/virtual/pack.mcmeta", fooMeta),
            entry("marrow_packs/Bad/pack/pack.mcmeta", fooMeta),
            entry("marrow_packs/eatinganimation/supporteatinganimation/data/farmersdelight/recipe/bad.json", "{}"),
            entry("marrow_packs/eatinganimation/supporteatinganimation/stray.json", "{}"),
            entry("marrow_packs/bad/nometa/assets/minecraft/items/x.json", "{}"),
            entry("marrow_packs/bad/badjson/pack.mcmeta", "{not json"),
            entry("marrow_packs/bad/badmarrow/pack.mcmeta", "{\"pack\":{},\"marrow\":\"nope\"}"),
            entry("marrow_packs/bad/badact/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"activation\":\"maybe\"}}"),
            entry("marrow_packs/bad/badtitle/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"title\":\"  \"}}"),
            entry("marrow_packs/bad/ctrltitle/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"title\":\"a\\nb\"}}"),
            entry("marrow_packs/bad/badbool/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"only_loaded_namespaces\":1}}"),
            entry("marrow_packs/bad/unknown/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"typo\":true}}")
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, withPacks.vfs, withPacks.arena);

        // Complete isolation from marrow:virtual base namespaces, resources, root, and serverDataDigestHex.
        check(vp.getNamespaces(false).equals(Set.of("eatinganimationid")),
            "bp: base clientNamespaces isolated: " + vp.getNamespaces(false));
        check(!vp.resourceExists(false, "farmersdelight", "items/hamburger.json"), "bp: base hides fd item");
        check(!vp.resourceExists(false, "farmersdelight", "items/hamburger_eating_0.json"), "bp: no spurious item synth");
        check(vp.getRootResource("marrow_packs", "eatinganimation", "supporteatinganimation", "pack.mcmeta") == null,
            "bp: base getRootResource blocks marrow_packs");
        check(baseDigest.equals(vp.serverDataDigestHex()), "bp: serverDataDigestHex unchanged");
        check(vp.skippedInvalidEntryCount() >= 4, "bp: unsafe/data/reserved entries counted as skipped");

        // Deterministic (modId, packId) order and malformed packs excluded.
        List<VirtualPackV2.BuiltinPack> packs = vp.getBuiltinPacks();
        List<String> ids = new ArrayList<>();
        for (VirtualPackV2.BuiltinPack p : packs) {
            ids.add(p.id());
        }
        check(ids.equals(List.of(
            "clientsort:clientsort-dark-mode",
            "eatinganimation:supporteatinganimation",
            "foo:z",
            "foo-bar:a"
        )), "bp: sorted by (modId, packId), got " + ids);

        VirtualPackV2.BuiltinPack cs = vp.getBuiltinPack("clientsort:clientsort-dark-mode");
        check(cs != null && "clientsort-dark-mode".equals(cs.title()), "bp: default title is packId");
        check(cs.activation() == VirtualPackV2.BuiltinPackActivation.OPTIONAL, "bp: default activation OPTIONAL");
        check(!cs.onlyLoadedNamespaces() && !cs.hasIcon(), "bp: default onlyLoaded=false, hasIcon=false");
        check(vp.getBuiltinPackNamespaces(cs.id()).equals(Set.of("unloadedns")), "bp: unfiltered exposes unloadedns");
        check(vp.getBuiltinPackRootResource(cs.id(), "pack.png") == null, "bp: missing pack.png returns null");

        VirtualPackV2.BuiltinPack fz = vp.getBuiltinPack("foo:z");
        check(fz != null && fz.activation() == VirtualPackV2.BuiltinPackActivation.ALWAYS_ENABLED, "bp: ALWAYS_ENABLED");

        String eaId = "eatinganimation:supporteatinganimation";
        VirtualPackV2.BuiltinPack ea = vp.getBuiltinPack(eaId);
        check(ea != null && "Eating Animation: Mod Support".equals(ea.title()), "bp: custom title");
        check(ea.activation() == VirtualPackV2.BuiltinPackActivation.DEFAULT_ENABLED, "bp: DEFAULT_ENABLED");
        check(ea.onlyLoadedNamespaces() && ea.hasIcon(), "bp: onlyLoaded=true, hasIcon=true");
        check(Arrays.equals(eaMeta.getBytes(StandardCharsets.UTF_8), vp.getBuiltinPackRootResource(eaId, "pack.mcmeta")),
            "bp: root pack.mcmeta");
        check(Arrays.equals("EAICON".getBytes(StandardCharsets.UTF_8), vp.getBuiltinPackRootResource(eaId, "pack.png")),
            "bp: root pack.png");
        check(vp.getBuiltinPackRootResource(eaId, "stray.json") == null, "bp: root rejects stray");
        check(vp.getBuiltinPackRootResource(eaId, "assets", "minecraft", "items", "apple.json") == null,
            "bp: root rejects nested path");

        // Standalone: only minecraft, owning modId, and base clientNamespaces (eatinganimationid) visible.
        check(vp.getBuiltinPackNamespaces(eaId).equals(Set.of("eatinganimation", "eatinganimationid", "minecraft")),
            "bp: standalone filtered namespaces: " + vp.getBuiltinPackNamespaces(eaId));
        check(vp.getBuiltinPackResource(eaId, "farmersdelight", "items/hamburger.json") == null,
            "bp: standalone hides farmersdelight resource");
        check(vp.listBuiltinPackPaths(eaId, "farmersdelight", "items").isEmpty(),
            "bp: standalone hides farmersdelight listing");
        check(vp.getBuiltinPackResource(eaId, "minecraft", "items/apple.json") != null,
            "bp: standalone exposes minecraft");

        // Extra loaded namespace (e.g. BuiltInRegistries.ITEM) exposes adorn only.
        check(vp.getBuiltinPackNamespaces(eaId, Set.of("adorn"))
                .equals(Set.of("adorn", "eatinganimation", "eatinganimationid", "minecraft")),
            "bp: extraLoaded exposes adorn");
        check(vp.getBuiltinPackResource(eaId, "adorn", "items/mug.json", Set.of("adorn")) != null,
            "bp: extraLoaded reads adorn");

        // Mounting farmersdelight in slot 1 exposes farmersdelight while keeping winterly hidden.
        VfsSection fdSec = buildVfs(entry("assets/farmersdelight/items/hamburger.json", "{\"base_fd\":true}"));
        vp.mountSlot(1, fdSec.vfs, fdSec.arena);
        check(vp.getBuiltinPackNamespaces(eaId)
                .equals(Set.of("eatinganimation", "eatinganimationid", "farmersdelight", "minecraft")),
            "bp: co-load exposes farmersdelight");
        check(Arrays.equals("{\"fd\":1}".getBytes(StandardCharsets.UTF_8),
                vp.getBuiltinPackResource(eaId, "farmersdelight", "items/hamburger.json")),
            "bp: co-load reads fd override");
        check(vp.listBuiltinPackPaths(eaId, "farmersdelight", "models/item")
                .equals(List.of("models/item/hamburger_eating_0.json")),
            "bp: co-load lists fd models/item");
        check(vp.getBuiltinPackResource(eaId, "winterly", "items/tea.json") == null,
            "bp: co-load still hides winterly");
        check(Arrays.equals("{\"base_fd\":true}".getBytes(StandardCharsets.UTF_8),
                vp.getResource(false, "farmersdelight", "items/hamburger.json")),
            "bp: base marrow:virtual keeps fd original");

        // clear() resets built-in packs.
        vp.clear();
        check(vp.getBuiltinPacks().isEmpty(), "bp: clear empties builtinPacks");
    }

    private static void testBuiltinDataPacks() {
        // Name and owning mod ID validators mirror archive.blood.
        check(VirtualPackV2.isValidDataPackName("hard"), "dp name: simple");
        check(VirtualPackV2.isValidDataPackName("alt_recipes-2.0"), "dp name: dash/underscore/dot");
        check(VirtualPackV2.isValidDataPackName("a".repeat(64)), "dp name: 64 ok");
        check(!VirtualPackV2.isValidDataPackName("a".repeat(65)), "dp name: 65 rejected");
        check(!VirtualPackV2.isValidDataPackName(""), "dp name: empty rejected");
        check(!VirtualPackV2.isValidDataPackName("."), "dp name: dot rejected");
        check(!VirtualPackV2.isValidDataPackName(".."), "dp name: dotdot rejected");
        check(!VirtualPackV2.isValidDataPackName(".lead"), "dp name: leading dot rejected");
        check(!VirtualPackV2.isValidDataPackName("trail."), "dp name: trailing dot rejected");
        check(!VirtualPackV2.isValidDataPackName("a..b"), "dp name: double dot rejected");
        check(!VirtualPackV2.isValidDataPackName("a/b"), "dp name: slash rejected");
        check(!VirtualPackV2.isValidDataPackName("a\\b"), "dp name: backslash rejected");
        check(!VirtualPackV2.isValidDataPackName("Hard"), "dp name: uppercase rejected");
        check(!VirtualPackV2.isValidDataPackName("con"), "dp name: con rejected");
        check(!VirtualPackV2.isValidDataPackName("nul.1"), "dp name: nul.1 rejected");
        check(!VirtualPackV2.isValidDataPackName("com9"), "dp name: com9 rejected");
        check(!VirtualPackV2.isValidDataPackName("lpt1"), "dp name: lpt1 rejected");
        check(VirtualPackV2.isValidDataPackName("console"), "dp name: console ok");
        check(VirtualPackV2.isValidDataPackName("com0"), "dp name: com0 ok");
        check(VirtualPackV2.isValidDataPackModId("xpstorage"), "dp mod: simple");
        check(!VirtualPackV2.isValidDataPackModId("file"), "dp mod: file reserved");
        check(!VirtualPackV2.isValidDataPackModId("marrow"), "dp mod: marrow reserved");
        check(!VirtualPackV2.isValidDataPackModId("minecraft"), "dp mod: minecraft reserved");
        check(!VirtualPackV2.isValidDataPackModId("BadMod"), "dp mod: uppercase rejected");

        String baseRecipe = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:book\"],\"result\":{\"id\":\"minecraft:paper\"}}";
        String hardRecipe = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:diamond\"],\"result\":{\"id\":\"minecraft:paper\"}}";
        String smeltNoTime = "{\"type\":\"minecraft:smelting\",\"ingredient\":\"minecraft:iron_ore\",\"result\":{\"id\":\"minecraft:iron_ingot\"},\"experience\":0.7}";
        String baseAdv = "{\"criteria\":{\"ok\":{\"trigger\":\"minecraft:tick\"}}}";
        String badAdv = "{\"criteria\":{\"u\":{\"trigger\":\"xpstorage:unregistered_trigger\"}}}";
        String childOfBadAdv = "{\"parent\":\"xpstorage:bad_root\",\"criteria\":{\"ok\":{\"trigger\":\"minecraft:tick\"}}}";
        String childOfBaseAdv = "{\"parent\":\"xpstorage:base_root\",\"criteria\":{\"ok\":{\"trigger\":\"minecraft:tick\"}}}";
        String badCfgFeat = "{\"type\":\"xpstorage:custom_ore\",\"config\":{}}";
        String badPlacedFeat = "{\"feature\":\"xpstorage:custom_ore\",\"placement\":[]}";
        String badLoot = "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"minecraft:stick\",\"functions\":[{\"function\":\"xpstorage:custom_fn\"}]}]}]}";
        String badRecipe = "{\"type\":\"xpstorage:custom_machine\",\"result\":{\"id\":\"minecraft:stick\"}}";
        String metaA = "{\"pack\":{\"min_format\":129,\"max_format\":129,\"description\":\"Hard recipes\"},\"marrow\":{\"title\":\"XP Storage: Hard\",\"activation\":\"optional\"}}";
        String metaB = "{\"pack\":{\"min_format\":129,\"max_format\":129,\"description\":\"Other hard\"}}";

        // Baseline digest without marrow_datapacks/.
        VirtualPackV2 baseVp = new VirtualPackV2(HostAbi.MC_26_4_1);
        VfsSection baseSec = buildVfs(
            entry("data/xpstorage/recipe/book.json", baseRecipe),
            entry("data/xpstorage/advancement/base_root.json", baseAdv)
        );
        baseVp.mountSlot(0, baseSec.vfs, baseSec.arena);
        String baseDigest = baseVp.serverDataDigestHex();

        VfsSection withDps = buildVfs(
            entry("data/xpstorage/recipe/book.json", baseRecipe),
            entry("data/xpstorage/advancement/base_root.json", baseAdv),
            // Two distinct mods both shipping "hard" without colliding.
            entry("marrow_datapacks/xpstorage/hard/pack.mcmeta", metaA),
            entry("marrow_datapacks/xpstorage/hard/pack.png", "DPICON"),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/recipe/book.json", hardRecipe),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/recipe/smelt.json", smeltNoTime),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/recipe/hard_only.json", hardRecipe),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/tags/item/books.json", "{\"values\":[\"minecraft:diamond\"]}"),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/function/init.mcfunction", "say hi\n"),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/advancement/child_ok.json", childOfBaseAdv),
            // SERVER_DATA restrictions must NOT be bypassable via optional data packs.
            entry("marrow_datapacks/xpstorage/hard/data/neoforge/loot_modifiers/x.json", "{}"),
            entry("marrow_datapacks/xpstorage/hard/data/forge/tags/item/x.json", "{\"values\":[]}"),
            entry("marrow_datapacks/xpstorage/hard/data/c/data_maps/item/fuels.json", "{}"),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/neoforge/biome_modifier/ore.json", "{}"),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/worldgen/configured_feature/custom_ore.json", badCfgFeat),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/worldgen/placed_feature/custom_ore.json", badPlacedFeat),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/recipe/bad_custom.json", badRecipe),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/advancement/bad_root.json", badAdv),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/advancement/bad_child.json", childOfBadAdv),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/advancement/base_root.json", badAdv),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/loot_table/bad.json", badLoot),
            entry("marrow_datapacks/xpstorage/hard/data/xpstorage/functions/legacy.mcfunction", "say no\n"),
            entryRaw("marrow_datapacks/xpstorage/hard/data/xpstorage/function/bad_utf8.mcfunction".getBytes(StandardCharsets.UTF_8), new byte[] { (byte) 0xFF, (byte) 0xFE }),
            // Disallowed layout entries inside marrow_datapacks/.
            entry("marrow_datapacks/xpstorage/hard/assets/xpstorage/items/x.json", "{}"),
            entry("marrow_datapacks/xpstorage/hard/stray.json", "{}"),
            entry("marrow_datapacks/file/hard/pack.mcmeta", metaB),
            entry("marrow_datapacks/marrow/virtual/pack.mcmeta", metaB),
            entry("marrow_datapacks/minecraft/hard/pack.mcmeta", metaB),
            entry("marrow_datapacks/Bad/hard/pack.mcmeta", metaB),
            // Second mod with the same pack name "hard".
            entry("marrow_datapacks/alpha/hard/pack.mcmeta", metaB),
            entry("marrow_datapacks/alpha/hard/data/alpha/recipe/alt.json", baseRecipe),
            // Malformed pack.mcmeta / missing pack.mcmeta / non-optional activation skipped.
            entry("marrow_datapacks/bad/nometa/data/bad/recipe/x.json", baseRecipe),
            entry("marrow_datapacks/bad/nopack/pack.mcmeta", "{}"),
            entry("marrow_datapacks/bad/badjson/pack.mcmeta", "{nope"),
            entry("marrow_datapacks/bad/auto/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"activation\":\"default_enabled\"}}"),
            entry("marrow_datapacks/bad/always/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"activation\":\"always_enabled\"}}"),
            entry("marrow_datapacks/bad/onlyns/pack.mcmeta", "{\"pack\":{},\"marrow\":{\"only_loaded_namespaces\":true}}")
        );

        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, withDps.vfs, withDps.arena);

        // Complete isolation from marrow:virtual and client built-in resource packs.
        check(vp.getBuiltinPacks().isEmpty(), "dp: does not appear in client builtinPacks");
        check(vp.getNamespaces(true).equals(Set.of("xpstorage")), "dp: base serverNamespaces isolated");
        check(Arrays.equals(baseRecipe.getBytes(StandardCharsets.UTF_8),
            vp.getResource(true, "xpstorage", "recipe/book.json")), "dp: base recipe untouched");
        check(!vp.resourceExists(true, "xpstorage", "recipe/hard_only.json"), "dp: hard_only not in base");
        check(vp.resourceExists(true, "xpstorage", "advancement/base_root.json"),
            "dp: bad override in optional pack does not poison base advancement");
        check(vp.getRootResource("marrow_datapacks", "xpstorage", "hard", "pack.mcmeta") == null,
            "dp: base getRootResource blocks marrow_datapacks");
        check(baseDigest.equals(vp.serverDataDigestHex()), "dp: serverDataDigestHex unchanged");
        check(vp.skippedInvalidEntryCount() >= 6, "dp: disallowed/reserved entries counted as skipped");

        // Deterministic (modId, packId) ordering and <mod>/<name> IDs.
        List<String> ids = new ArrayList<>();
        for (VirtualPackV2.BuiltinDataPack dp : vp.getBuiltinDataPacks()) {
            ids.add(dp.id());
        }
        check(ids.equals(List.of("alpha/hard", "xpstorage/hard")), "dp: sorted <mod>/<name> IDs: " + ids);

        VirtualPackV2.BuiltinDataPack alpha = vp.getBuiltinDataPack("alpha/hard");
        check(alpha != null && "alpha/hard".equals(alpha.title()) && !alpha.hasIcon(), "dp: alpha defaults");
        check(vp.getBuiltinDataPackResource("alpha/hard", "alpha", "recipe/alt.json") != null, "dp: alpha recipe");
        check(vp.getBuiltinDataPackResource("alpha/hard", "xpstorage", "recipe/book.json") == null, "dp: alpha isolated from xpstorage");

        VirtualPackV2.BuiltinDataPack xp = vp.getBuiltinDataPack("xpstorage/hard");
        check(xp != null && "XP Storage: Hard".equals(xp.title()) && xp.hasIcon(), "dp: xpstorage custom title and icon");
        check(Arrays.equals(metaA.getBytes(StandardCharsets.UTF_8),
            vp.getBuiltinDataPackRootResource("xpstorage/hard", "pack.mcmeta")), "dp: root pack.mcmeta");
        check(Arrays.equals("DPICON".getBytes(StandardCharsets.UTF_8),
            vp.getBuiltinDataPackRootResource("xpstorage/hard", "pack.png")), "dp: root pack.png");
        check(vp.getBuiltinDataPackRootResource("xpstorage/hard", "stray.json") == null, "dp: root rejects stray");
        check(vp.getBuiltinDataPackRootResource("xpstorage/hard", "data", "xpstorage", "recipe", "book.json") == null,
            "dp: root rejects nested path");

        // Valid entries kept (including 26.4 cookingtime rewrite and child of valid base advancement).
        check(vp.getBuiltinDataPackNamespaces("xpstorage/hard").equals(Set.of("xpstorage")),
            "dp: loader-only namespaces stripped: " + vp.getBuiltinDataPackNamespaces("xpstorage/hard"));
        check(Arrays.equals(hardRecipe.getBytes(StandardCharsets.UTF_8),
            vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "recipe/book.json")), "dp: hard recipe");
        byte[] smeltOut = vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "recipe/smelt.json");
        check(smeltOut != null && new String(smeltOut, StandardCharsets.UTF_8).contains("cookingtime"),
            "dp: 26.4 smelting cookingtime rewritten");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "function/init.mcfunction") != null,
            "dp: valid function kept");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "advancement/child_ok.json") != null,
            "dp: child of valid base advancement kept");

        // Every disallowed SERVER_DATA entry is rejected and recorded in unloadedServerDataReasons.
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "neoforge", "loot_modifiers/x.json") == null, "dp: neoforge blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "forge", "tags/item/x.json") == null, "dp: forge blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "c", "data_maps/item/fuels.json") == null, "dp: c/data_maps blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "neoforge/biome_modifier/ore.json") == null, "dp: <ns>/neoforge blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "worldgen/configured_feature/custom_ore.json") == null, "dp: custom worldgen blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "worldgen/placed_feature/custom_ore.json") == null, "dp: transitive placed_feature blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "recipe/bad_custom.json") == null, "dp: custom recipe blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "advancement/bad_root.json") == null, "dp: unregistered trigger blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "advancement/bad_child.json") == null, "dp: cascaded child advancement blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "advancement/base_root.json") == null, "dp: bad override advancement blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "loot_table/bad.json") == null, "dp: custom loot function blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "functions/legacy.mcfunction") == null, "dp: legacy functions/ blocked");
        check(vp.getBuiltinDataPackResource("xpstorage/hard", "xpstorage", "function/bad_utf8.mcfunction") == null, "dp: invalid UTF-8 mcfunction blocked");
        Map<String, String> unloaded = vp.unloadedServerData();
        check(unloaded.containsKey("marrow_datapacks/xpstorage/hard/data/xpstorage/advancement/bad_root.json"),
            "dp: unloaded reasons includes bad_root");
        check(unloaded.containsKey("marrow_datapacks/xpstorage/hard/data/xpstorage/worldgen/placed_feature/custom_ore.json"),
            "dp: unloaded reasons includes transitive placed_feature");

        // Per-mod cap of 32 optional data packs enforced in VirtualPackV2 for crafted .clot images.
        List<RawEntry> many = new ArrayList<>();
        for (int i = 0; i < 35; i++) {
            String nm = String.format("p%02d", i);
            many.add(entry("marrow_datapacks/capmod/" + nm + "/pack.mcmeta", metaB));
        }
        VfsSection manySec = buildVfsList(many);
        VirtualPackV2 capVp = new VirtualPackV2(HostAbi.MC_26_4_1);
        capVp.mountSlot(0, manySec.vfs, manySec.arena);
        check(capVp.getBuiltinDataPacks().size() == VirtualPackV2.MAX_DATA_PACKS_PER_MOD,
            "dp: capped at 32 per mod, got " + capVp.getBuiltinDataPacks().size());

        // clear() resets optional data packs.
        vp.clear();
        check(vp.getBuiltinDataPacks().isEmpty(), "dp: clear empties builtinDataPacks");
    }

    private static void testIssue725MtagSlot10AndMalformedMcntSourceLabels() throws Exception {
        // 1. Build a small valid MTAG v1 (48 < len < 320) and a large valid named MTAG v1 (> 320 B,
        //    6 tags, > 1 KiB) so it clears readMcntFrom*'s MCNT_HEADER_AND_DIR_BYTES (320 B) cutoff
        //    and reaches extractContentBlockIds directly.
        Map<Long, long[]> smallTags = new LinkedHashMap<>();
        Map<Long, String> smallNames = new LinkedHashMap<>();
        long smallHash = Xxh64.hash("tagonly:small");
        smallTags.put(smallHash, new long[] { Xxh64.hash("minecraft:wheat"), Xxh64.hash("minecraft:carrots") });
        smallNames.put(smallHash, "tagonly:small");
        byte[] smallMtag = HostCoreRuntime.encodeMtagV1Named(smallTags, null, null, null, null, smallNames);
        check(smallMtag.length > 48 && smallMtag.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES,
            "i725: small MTAG sits between 48 B and 320 B (" + smallMtag.length + ")");
        check(HostCoreRuntime.isValidMtagV1(smallMtag), "i725: small MTAG is valid v1");

        Map<Long, long[]> largeTags = new LinkedHashMap<>();
        Map<Long, String> largeNames = new LinkedHashMap<>();
        for (int t = 0; t < 6; t++) {
            String name = "rightclickharvest:tag_" + t;
            long th = Xxh64.hash(name);
            long[] members = new long[18];
            for (int m = 0; m < members.length; m++) {
                members[m] = Xxh64.hash("minecraft:crop_" + t + "_" + m);
            }
            largeTags.put(th, members);
            largeNames.put(th, name);
        }
        byte[] largeMtag = HostCoreRuntime.encodeMtagV1Named(largeTags, null, null, null, null, largeNames);
        // Also verify MTAG_FLAG_OPTIONAL (1 << 1) stays accepted cleanly.
        Xxh64.putLe32(largeMtag, 40, Xxh64.le32(largeMtag, 40) | (1 << 1));
        check(largeMtag.length > ItemDef88.MCNT_HEADER_AND_DIR_BYTES,
            "i725: large MTAG exceeds 320 B (" + largeMtag.length + ")");
        check(HostCoreRuntime.isValidMtagV1(largeMtag), "i725: large MTAG is valid v1");

        String oreTin = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":8,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"},"
            + "\"state\":{\"Name\":\"mekanism:tin_ore\"}}]}}";
        String oreMissing = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:always_true\"},"
            + "\"state\":{\"Name\":\"mekanism:unmounted_ore\"}}]}}";
        String oreMc = "{\"type\":\"minecraft:scattered_ore\",\"config\":{\"size\":3,\"discard_chance_on_air_exposure\":1.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:base_stone_nether\"},"
            + "\"state\":{\"Name\":\"minecraft:ancient_debris\"}}]}}";
        VfsSection wgVfs = buildVfs(
            entry("data/mekanism/worldgen/configured_feature/ore_tin.json", oreTin),
            entry("data/mekanism/worldgen/configured_feature/ore_missing.json", oreMissing),
            entry("data/mekanism/worldgen/configured_feature/ore_mc.json", oreMc)
        );

        Path tmpDir = Files.createTempDirectory("marrow-vpack-i725-");
        try {
            // 2. Valid MTAG v1 produces zero warnings across mountClotImage, mountClotFile, and
            //    off-heap mountSlot (the HostCoreRuntime native-view path) on MC 26.4.1.
            Path rchFile = tmpDir.resolve("rightclickharvest-0.0.1.clot");
            byte[] rchImg = buildClotImageWithModsAndContent(new String[] { "rightclickharvest" }, largeMtag);
            Files.write(rchFile, rchImg);
            byte[] smallImg = buildClotImageWithModsAndContent(new String[] { "tagonly" }, smallMtag);

            try (java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared()) {
                java.lang.foreign.MemorySegment mtagSeg = backing.allocate(largeMtag.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    largeMtag, 0, mtagSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, largeMtag.length
                );
                java.lang.foreign.Arena view = java.lang.foreign.Arena.ofShared();
                OffHeapRegion mtagReg = FfmNativeBackend.wrapReadOnly(mtagSeg.address(), largeMtag.length, view);
                VirtualPackV2 vp264 = new VirtualPackV2(HostAbi.MC_26_4_1);
                String validLog = captureStdout(() -> {
                    vp264.mountClotImage(0, smallImg, true);
                    vp264.mountClotImage(1, rchImg, true);
                    vp264.mountClotFile(2, rchFile);
                    vp264.mountSlot(3, null, null, mtagReg, view::close, rchFile);
                });
                checkEq("", validLog, "i725: valid MTAG v1 emits no warning on any mount path");
                checkEq(4, vp264.mountedSlotCount(), "i725: all 4 valid MTAG slots mounted");
                vp264.close();
            }

            // 3. knownBlockIds semantics: valid MTAG returns null (unknown, matching < 320 B MTAG
            //    and absent slot 10), not an empty set, while still composing with real MCNT slots.
            VirtualPackV2 vpMtagOnly = new VirtualPackV2(HostAbi.MC_1_21_1);
            String mtagOnlyLog = captureStdout(() -> {
                vpMtagOnly.mountClotImage(0, rchImg, true);
                vpMtagOnly.mountSlot(1, wgVfs.vfs, wgVfs.arena);
            });
            checkEq("", mtagOnlyLog, "i725: MTAG-only mount with worldgen slot emits no warning");
            checkStr(oreTin, vpMtagOnly.getResource(true, "mekanism", "worldgen/configured_feature/ore_tin.json"),
                "i725: MTAG-only slot leaves knownBlockIds null (does not drop modded block feature)");
            checkStr(oreMc, vpMtagOnly.getResource(true, "mekanism", "worldgen/configured_feature/ore_mc.json"),
                "i725: MTAG-only slot keeps minecraft block feature");

            // Alongside a real MCNT declaring mekanism:tin_ore: tin_ore kept, unmounted_ore rejected.
            VirtualPackV2 vpWithMcnt = new VirtualPackV2(HostAbi.MC_1_21_1);
            String withMcntLog = captureStdout(() -> {
                vpWithMcnt.mountClotImage(0, rchImg, true);
                vpWithMcnt.mountClotImage(
                    1,
                    buildClotImageWithMcnt(wgVfs.vfs, wgVfs.count, wgVfs.arena, buildMcntWithBlocks("mekanism:tin_ore")),
                    true
                );
            });
            checkEq("", withMcntLog, "i725: MTAG alongside valid MCNT emits no warning");
            checkStr(oreTin, vpWithMcnt.getResource(true, "mekanism", "worldgen/configured_feature/ore_tin.json"),
                "i725: MTAG + MCNT keeps declared modded block");
            check(vpWithMcnt.getResource(true, "mekanism", "worldgen/configured_feature/ore_missing.json") == null,
                "i725: MTAG + MCNT rejects undeclared modded block");
            checkStr(oreMc, vpWithMcnt.getResource(true, "mekanism", "worldgen/configured_feature/ore_mc.json"),
                "i725: MTAG + MCNT keeps minecraft block");

            // Alongside an empty-block MCNT: empty MCNT still enforces zero modded blocks.
            VirtualPackV2 vpWithEmptyMcnt = new VirtualPackV2(HostAbi.MC_1_21_1);
            vpWithEmptyMcnt.mountClotImage(0, rchImg, true);
            vpWithEmptyMcnt.mountClotImage(
                1,
                buildClotImageWithMcnt(wgVfs.vfs, wgVfs.count, wgVfs.arena, buildMcntWithBlocks()),
                true
            );
            check(vpWithEmptyMcnt.getResource(true, "mekanism", "worldgen/configured_feature/ore_tin.json") == null,
                "i725: MTAG + empty-block MCNT still rejects modded block");
            checkStr(oreMc, vpWithEmptyMcnt.getResource(true, "mekanism", "worldgen/configured_feature/ore_mc.json"),
                "i725: MTAG + empty-block MCNT keeps minecraft block");

            // 4. Unknown magic (>= 320 B) warns with slot, mod ID, and filename, and fails closed.
            byte[] unknownMagic = new byte[ItemDef88.MCNT_HEADER_AND_DIR_BYTES];
            Xxh64.putLe32(unknownMagic, 0, 0xDEADBEEF);
            Path brokenFile = tmpDir.resolve("brokenmod-0.1.0.clot");
            Files.write(brokenFile, buildClotImageWithModsAndContent(new String[] { "brokenmod" }, unknownMagic));
            VirtualPackV2 vpUnknown = new VirtualPackV2(HostAbi.MC_1_21_1);
            String unknownLog = captureStdout(() -> {
                vpUnknown.mountClotFile(7, brokenFile);
                vpUnknown.mountSlot(8, wgVfs.vfs, wgVfs.arena);
            });
            check(
                unknownLog.contains(
                    "[Marrow] [WARN] VirtualPackV2: ignoring malformed MCNT block table "
                        + "(slot 7, mod brokenmod, brokenmod-0.1.0.clot): invalid header"
                ),
                "i725: unknown magic warns with slot, mod ID, and filename: " + unknownLog
            );
            check(!unknownLog.contains(tmpDir.toString()),
                "i725: warning logs basename only, not full parent path: " + unknownLog);
            check(vpUnknown.getResource(true, "mekanism", "worldgen/configured_feature/ore_tin.json") == null,
                "i725: unknown magic fails closed for modded block");
            checkStr(oreMc, vpUnknown.getResource(true, "mekanism", "worldgen/configured_feature/ore_mc.json"),
                "i725: unknown magic still allows minecraft block");

            // 5. Corrupt MTAG (bad version and unknown flag bit) via off-heap mountSlot warns and fails closed.
            byte[] badVerMtag = Arrays.copyOf(largeMtag, largeMtag.length);
            Xxh64.putLe32(badVerMtag, 4, 2);
            check(!HostCoreRuntime.isValidMtagV1(badVerMtag), "i725: bad-version MTAG rejected by validator");
            byte[] badFlagMtag = Arrays.copyOf(largeMtag, largeMtag.length);
            Xxh64.putLe32(badFlagMtag, 40, Xxh64.le32(badFlagMtag, 40) | (1 << 7));
            check(!HostCoreRuntime.isValidMtagV1(badFlagMtag), "i725: bad-flag MTAG rejected by validator");
            Path badTagsFile = tmpDir.resolve("badtags-0.2.0.clot");
            Files.write(badTagsFile, buildClotImageWithModsAndContent(new String[] { "badtags" }, badVerMtag));

            try (java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared()) {
                java.lang.foreign.MemorySegment verSeg = backing.allocate(badVerMtag.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    badVerMtag, 0, verSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, badVerMtag.length
                );
                java.lang.foreign.MemorySegment flagSeg = backing.allocate(badFlagMtag.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    badFlagMtag, 0, flagSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, badFlagMtag.length
                );
                OffHeapRegion verReg = FfmNativeBackend.wrapReadOnly(verSeg.address(), badVerMtag.length, backing);
                OffHeapRegion flagReg = FfmNativeBackend.wrapReadOnly(flagSeg.address(), badFlagMtag.length, backing);

                VirtualPackV2 vpBadMtag = new VirtualPackV2(HostAbi.MC_1_21_1);
                String badVerLog = captureStdout(() -> {
                    vpBadMtag.mountSlot(4, null, null, verReg, null, badTagsFile);
                    vpBadMtag.mountSlot(9, wgVfs.vfs, wgVfs.arena);
                });
                check(
                    badVerLog.contains("ignoring malformed MCNT block table (slot 4, mod badtags, badtags-0.2.0.clot): invalid header"),
                    "i725: corrupt MTAG via off-heap mountSlot names slot/mod/file: " + badVerLog
                );
                check(vpBadMtag.getResource(true, "mekanism", "worldgen/configured_feature/ore_tin.json") == null,
                    "i725: corrupt MTAG fails closed for modded block");

                VirtualPackV2 vpNoPath = new VirtualPackV2(HostAbi.MC_26_4_1);
                String noPathLog = captureStdout(() -> {
                    vpNoPath.mountSlot(2, null, null, flagReg, null);
                    vpNoPath.mountSlot(6, null, null, flagReg, null, tmpDir.resolve("missing-on-disk.clot"));
                });
                check(noPathLog.contains("ignoring malformed MCNT block table (slot 2): invalid header"),
                    "i725: mountSlot without path names slot: " + noPathLog);
                check(noPathLog.contains("ignoring malformed MCNT block table (slot 6, missing-on-disk.clot): invalid header"),
                    "i725: mountSlot with unreadable path still names slot and filename: " + noPathLog);
            }

            // 6. Remaining malformed MCNT table warnings (block defs, item, entity, enchantment),
            //    in-memory fused mod lists, missing SECT_MOD_TABLE, and control-char sanitization.
            byte[] badAll = buildMcntWithBlocks("mekanism:tin_ore");
            Xxh64.putLe32(badAll, ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * 16 + 8, 999);
            Xxh64.putLe32(badAll, ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * 16 + 4, 1);
            Xxh64.putLe32(badAll, ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * 16 + 8, 999);
            byte[] badEnt = buildMcntWithEntities("ember:wisp");
            Xxh64.putLe32(badEnt, McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * 16 + 8, 999);
            byte[] badEnch = buildMcntWithEnchantments(makeEnchantDef("ember:scorching", 3, McntDefs.TOOL_SWORD));
            Xxh64.putLe32(badEnch, McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_ENCHANTMENT * 16 + 8, 44);
            byte[] badHeader = buildMcntWithBlocks();
            Xxh64.putLe32(badHeader, 4, 99);

            VirtualPackV2 vpTables = new VirtualPackV2(HostAbi.MC_26_4_1);
            String tablesLog = captureStdout(() -> {
                vpTables.mountClotImage(3, buildClotImageWithModsAndContent(new String[] { "alpha", "beta" }, badAll), true);
                vpTables.mountClotImage(5, buildMcntOnlyClotImage(badHeader), true);
                vpTables.mountClotImage(
                    8,
                    buildClotImageWithModsAndContent(new String[] { "m1", "m2", "m3", "m4", "m5" }, badEnt),
                    true
                );
                vpTables.mountClotImage(
                    10,
                    buildClotImageWithModsAndContent(new String[] { "evil\n[Marrow] fake" }, badEnch),
                    true
                );
            });
            check(tablesLog.contains("ignoring malformed MCNT item table (slot 3, mods [alpha, beta]):"),
                "i725: item table warning names fused mods: " + tablesLog);
            check(tablesLog.contains("ignoring malformed MCNT block table (slot 3, mods [alpha, beta]):"),
                "i725: block table warning names fused mods: " + tablesLog);
            check(tablesLog.contains("ignoring malformed MCNT block defs (slot 3, mods [alpha, beta]):"),
                "i725: block defs warning names fused mods: " + tablesLog);
            check(tablesLog.contains("ignoring malformed MCNT block table (slot 5): invalid header"),
                "i725: image without SECT_MOD_TABLE names slot only: " + tablesLog);
            check(tablesLog.contains("ignoring malformed MCNT entity table (slot 8, mods [m1, m2, m3, m4, +1 more]):"),
                "i725: entity table warning caps fused mod list: " + tablesLog);
            check(tablesLog.contains("ignoring malformed MCNT enchantment table (slot 10, mod evil?[Marrow] fake):"),
                "i725: enchantment table warning sanitizes control chars in mod ID: " + tablesLog);
            check(!tablesLog.contains("\n[Marrow] fake"),
                "i725: control char in mod ID cannot forge a new log line: " + tablesLog);
        } finally {
            deleteTreeQuiet(tmpDir);
        }
    }

    private static void testIssue815BiomeAmbientParticles() throws Exception {
        String spore = "regions_unexplored:mycotoxic_spore";
        String sparkle = "regions_unexplored:prismarite_sparkle";
        String chip = "regions_unexplored:prismarite_chip";
        String biomeTail = ",\"carvers\":[],\"downfall\":0.4,\"effects\":{\"water_color\":\"#3f76e4\"},"
            + "\"features\":[],\"has_precipitation\":true,\"temperature\":0.8}";

        String directBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.01}]}" + biomeTail;
        String appendBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":{\"modifier\":\"append\","
            + "\"argument\":[{\"particle\":{\"type\":\"" + sparkle + "\"},\"probability\":0.005}]}}" + biomeTail;
        String overrideBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":{\"modifier\":\"override\","
            + "\"argument\":[{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.02},"
            + "{\"particle\":{\"type\":\"minecraft:white_ash\"},\"probability\":0.01}]}}" + biomeTail;
        String unprefixedAttrBiome = "{\"attributes\":{\"visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.01}]}" + biomeTail;
        String unprefixedAppendBiome = "{\"attributes\":{\"visual/ambient_particles\":{\"modifier\":\"append\","
            + "\"argument\":[{\"particle\":{\"type\":\"" + sparkle + "\"},\"probability\":0.01}]}}" + biomeTail;
        String blockStateBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"" + chip + "\",\"block_state\":\"minecraft:stone\"},\"probability\":0.01}]}"
            + biomeTail;
        String vanillaBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"minecraft:white_ash\"},\"probability\":0.05},"
            + "{\"particle\":{\"type\":\"ash\"},\"probability\":0.01}]}" + biomeTail;
        String dimTypeOk = "{\"ambient_light\":0.0,\"coordinate_scale\":1.0,\"has_ceiling\":true,"
            + "\"has_skylight\":false,\"height\":256,\"logical_height\":256,\"min_y\":0,"
            + "\"infiniburn\":\"#minecraft:infiniburn_overworld\",\"monster_spawn_block_light_limit\":0,"
            + "\"monster_spawn_light_level\":0,\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.01}]}}";
        String nbtDeferredOk = "{\"tag\":{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"BadNs:nbt\"}}]}},\"type\":\"minecraft:set_custom_data\"}";

        String unregBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"regions_unexplored:unknown_spore\"},\"probability\":0.01}]}" + biomeTail;
        String unregAppendBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":{\"modifier\":\"append\","
            + "\"argument\":[{\"particle\":{\"type\":\"regions_unexplored:unknown_spore\"},\"probability\":0.01}]}}"
            + biomeTail;
        String mixedBadBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.01},"
            + "{\"particle\":{\"type\":\"regions_unexplored:unknown_spore\"},\"probability\":0.01}]}" + biomeTail;
        String badUpperPathBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"regions_unexplored:BadUpper\"},\"probability\":0.01}]}" + biomeTail;
        String badColonBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"regions_unexplored:a:b\"},\"probability\":0.01}]}" + biomeTail;
        String badEmptyPathBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"regions_unexplored:\"},\"probability\":0.01}]}" + biomeTail;
        String badUpperNsBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"BadNs:spore\"},\"probability\":0.01}]}" + biomeTail;
        String badLeadColonBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\":spore\"},\"probability\":0.01}]}" + biomeTail;
        String badEmptyBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"\"},\"probability\":0.01}]}" + biomeTail;
        String badMcUpperBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"minecraft:BadUpper\"},\"probability\":0.01}]}" + biomeTail;
        String loaderNsBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"neoforge:spore\"},\"probability\":0.01}]}" + biomeTail;
        String particleArrayBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":[{\"type\":\"" + spore + "\"}],\"probability\":0.01}]}" + biomeTail;
        String nonListAttrBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":"
            + "{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.01}}" + biomeTail;
        String nonListArgBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":{\"modifier\":\"append\","
            + "\"argument\":{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.01}}}" + biomeTail;
        String nestedArgBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"argument\":[{\"particle\":{\"type\":\"" + spore + "\"}}]}]}}";
        String missingWrapperBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"type\":\"" + spore + "\",\"probability\":0.01}]}" + biomeTail;
        String nestedParticleBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"" + spore + "\",\"particle\":{\"type\":\"" + spore + "\"}},"
            + "\"probability\":0.01}]}" + biomeTail;
        String wrongAttrBiome = "{\"attributes\":{\"minecraft:visual/other\":{\"modifier\":\"append\","
            + "\"argument\":[{\"particle\":{\"type\":\"" + spore + "\"},\"probability\":0.01}]}}" + biomeTail;
        String legacyEffectsBiome = "{\"effects\":{\"water_color\":\"#3f76e4\","
            + "\"particle\":{\"type\":\"" + spore + "\"}}}";
        String particleAsEntityBiome = "{\"attributes\":{\"minecraft:gameplay/natural_mob_spawns\":{\"argument\":{"
            + "\"spawn_costs\":{},\"spawns_by_category\":{\"monster\":[{\"type\":\"" + spore
            + "\",\"count\":1,\"weight\":10}]}},\"modifier\":\"overlay\"}}" + biomeTail;
        String entityAsParticleBiome = "{\"attributes\":{\"minecraft:visual/ambient_particles\":["
            + "{\"particle\":{\"type\":\"regions_unexplored:wisp\"},\"probability\":0.01}]}" + biomeTail;
        String enchWithParticle = "{\"anvil_cost\":1,\"description\":{\"translate\":\"enchantment.ru.spore\"},"
            + "\"max_cost\":{\"base\":10,\"per_level_above_first\":5},\"max_level\":1,"
            + "\"min_cost\":{\"base\":1,\"per_level_above_first\":5},\"slots\":[\"feet\"],"
            + "\"supported_items\":\"#minecraft:enchantable/foot_armor\",\"weight\":1,"
            + "\"effects\":{\"minecraft:tick\":[{\"effect\":{\"type\":\"minecraft:spawn_particles\","
            + "\"particle\":{\"type\":\"" + spore + "\"},\"horizontal_position\":{\"type\":\"in_bounding_box\"},"
            + "\"vertical_position\":{\"type\":\"in_bounding_box\"},\"horizontal_velocity\":{},"
            + "\"vertical_velocity\":{},\"speed\":0.0}}]}}";
        String dimTypeBad = dimTypeOk.replace(spore, "regions_unexplored:unknown_spore");

        // 1. Static isSafeVanillaServerData has no MCNT context: rejects modded, keeps vanilla.
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/regions_unexplored/worldgen/biome/mycotoxic_undergrowth.json",
            directBiome.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i815: static isSafeVanillaServerData rejects modded ambient_particles without MCNT");
        check(VirtualPackV2.isSafeVanillaServerData(
            "data/regions_unexplored/worldgen/biome/vanilla.json",
            vanillaBiome.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i815: static isSafeVanillaServerData accepts vanilla ambient_particles");

        // 2. Include invalid and loader-namespaced IDs in TBL_PARTICLE to prove they are still rejected.
        byte[] partMcnt = buildMcntWithParticles(
            new String[] {
                spore, sparkle, chip,
                "regions_unexplored:BadUpper",
                "regions_unexplored:a:b",
                "regions_unexplored:",
                "BadNs:spore",
                "neoforge:spore"
            },
            new int[] { 0, 0, McntDefs.PART_FLAG_BLOCK_STATE, 0, 0, 0, 0, 0 }
        );
        byte[] entMcnt = buildMcntWithEntities("regions_unexplored:wisp");

        String[][] goodLayer0 = new String[][] {
            { "data/regions_unexplored/worldgen/biome/mycotoxic_undergrowth.json", directBiome },
            { "data/regions_unexplored/worldgen/biome/prismachasm.json", appendBiome },
            { "data/regions_unexplored/worldgen/biome/override_mix.json", overrideBiome },
            { "data/regions_unexplored/worldgen/biome/unprefixed_direct.json", unprefixedAttrBiome },
            { "data/regions_unexplored/worldgen/biome/unprefixed_append.json", unprefixedAppendBiome },
            { "data/regions_unexplored/worldgen/biome/block_state_part.json", blockStateBiome },
            { "data/regions_unexplored/worldgen/biome/vanilla_part.json", vanillaBiome },
            { "data/minecraft/worldgen/biome/basalt_deltas.json", appendBiome },
            { "data/regions_unexplored/dimension_type/caverns.json", dimTypeOk },
            { "data/regions_unexplored/item_modifier/nbt_tag.json", nbtDeferredOk }
        };
        String[][] badLayer0 = new String[][] {
            { "data/regions_unexplored/worldgen/biome/unreg.json", unregBiome },
            { "data/regions_unexplored/worldgen/biome/unreg_append.json", unregAppendBiome },
            { "data/regions_unexplored/worldgen/biome/mixed_bad.json", mixedBadBiome },
            { "data/regions_unexplored/worldgen/biome/bad_upper_path.json", badUpperPathBiome },
            { "data/regions_unexplored/worldgen/biome/bad_colon.json", badColonBiome },
            { "data/regions_unexplored/worldgen/biome/bad_empty_path.json", badEmptyPathBiome },
            { "data/regions_unexplored/worldgen/biome/bad_upper_ns.json", badUpperNsBiome },
            { "data/regions_unexplored/worldgen/biome/bad_lead_colon.json", badLeadColonBiome },
            { "data/regions_unexplored/worldgen/biome/bad_empty.json", badEmptyBiome },
            { "data/regions_unexplored/worldgen/biome/bad_mc_upper.json", badMcUpperBiome },
            { "data/regions_unexplored/worldgen/biome/loader_ns.json", loaderNsBiome },
            { "data/regions_unexplored/worldgen/biome/particle_array.json", particleArrayBiome },
            { "data/regions_unexplored/worldgen/biome/non_list_attr.json", nonListAttrBiome },
            { "data/regions_unexplored/worldgen/biome/non_list_arg.json", nonListArgBiome },
            { "data/regions_unexplored/worldgen/biome/nested_arg.json", nestedArgBiome },
            { "data/regions_unexplored/worldgen/biome/missing_wrapper.json", missingWrapperBiome },
            { "data/regions_unexplored/worldgen/biome/nested_particle.json", nestedParticleBiome },
            { "data/regions_unexplored/worldgen/biome/wrong_attr.json", wrongAttrBiome },
            { "data/regions_unexplored/worldgen/biome/legacy_effects.json", legacyEffectsBiome },
            { "data/regions_unexplored/worldgen/biome/particle_as_entity.json", particleAsEntityBiome },
            { "data/regions_unexplored/worldgen/biome/entity_as_particle.json", entityAsParticleBiome },
            { "data/minecraft/worldgen/biome/crimson_forest.json", unregBiome },
            { "data/regions_unexplored/dimension_type/caverns_bad.json", dimTypeBad },
            { "data/regions_unexplored/enchantment/spore_walk.json", enchWithParticle }
        };

        List<RawEntry> allEntries = new ArrayList<RawEntry>();
        for (String[] e : goodLayer0) {
            allEntries.add(entry(e[0], e[1]));
        }
        for (String[] e : badLayer0) {
            allEntries.add(entry(e[0], e[1]));
        }
        // Stacked marrow_layers/<k> entries (accepted, rejected, bad override of valid layer 0, trimmed layer 2).
        allEntries.add(entry("marrow_layers/1/data/regions_unexplored/worldgen/biome/layer_direct.json", directBiome));
        allEntries.add(entry("marrow_layers/1/data/regions_unexplored/worldgen/biome/layer_append.json", appendBiome));
        allEntries.add(entry("marrow_layers/1/data/regions_unexplored/worldgen/biome/layer_unreg.json", unregBiome));
        allEntries.add(entry("marrow_layers/1/data/regions_unexplored/worldgen/biome/layer_bad_id.json", badUpperNsBiome));
        allEntries.add(entry("marrow_layers/1/data/regions_unexplored/worldgen/biome/mycotoxic_undergrowth.json", unregBiome));
        allEntries.add(entry("marrow_layers/2/data/regions_unexplored/worldgen/biome/only_unreg.json", unregAppendBiome));
        VfsSection vfs = buildVfsList(allEntries);

        byte[] sameSlotClot = buildClotImageWithMcnt(vfs.vfs, vfs.count, vfs.arena, partMcnt);
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        String mountLog = captureStdout(() -> {
            vp.mountClotImage(0, sameSlotClot, true);
            vp.mountClotImage(1, buildMcntOnlyClotImage(entMcnt), true);
        });
        check(!mountLog.contains("particle table"), "i815: valid TBL_PARTICLE emits no warning: " + mountLog);

        Map<String, String> unloaded = vp.unloadedServerData();
        for (String[] e : goodLayer0) {
            String rest = e[0].substring("data/".length());
            int slash = rest.indexOf('/');
            checkStr(e[1], vp.getResource(true, rest.substring(0, slash), rest.substring(slash + 1)),
                "i815: accepts " + e[0] + " (unloaded=" + unloaded.get(e[0]) + ")");
            check(!unloaded.containsKey(e[0]), "i815: not in unloadedServerData: " + e[0]);
        }
        for (String[] e : badLayer0) {
            String rest = e[0].substring("data/".length());
            int slash = rest.indexOf('/');
            check(!vp.resourceExists(true, rest.substring(0, slash), rest.substring(slash + 1)),
                "i815: rejects " + e[0]);
            check(unloaded.containsKey(e[0]), "i815: records unloaded reason for " + e[0]);
            check(vp.getRaw(e[0]) != null, "i815: getRaw retains " + e[0]);
        }
        check(unloaded.get("data/regions_unexplored/worldgen/biome/unreg.json")
            .contains("type='regions_unexplored:unknown_spore'"),
            "i815: unregistered particle reports codec detail");
        check(unloaded.get("data/regions_unexplored/enchantment/spore_walk.json")
            .contains("uses custom non-vanilla codec"),
            "i815: enchantment spawn_particles keeps custom-codec rejection");
        checkEq("invalid JSON or unsupported registry schema",
            unloaded.get("data/regions_unexplored/worldgen/biome/bad_upper_ns.json"),
            "i815: invalid particle identifier reports invalid schema");

        // Verify stacked marrow_layers/<k>.
        checkEq(1, vp.extraDataLayerCount(), "i815: trailing empty layer 2 trimmed");
        checkEq(
            Arrays.asList("worldgen/biome/layer_append.json", "worldgen/biome/layer_direct.json"),
            vp.listExtraDataLayerPaths(1, "regions_unexplored", "worldgen/biome"),
            "i815: layer 1 lists only accepted ambient_particles biomes"
        );
        checkStr(directBiome,
            vp.getExtraDataLayerResource(1, "regions_unexplored", "worldgen/biome/layer_direct.json"),
            "i815: layer 1 serves direct-list biome");
        checkStr(appendBiome,
            vp.getExtraDataLayerResource(1, "regions_unexplored", "worldgen/biome/layer_append.json"),
            "i815: layer 1 serves modifier-append biome");
        check(vp.getExtraDataLayerResource(1, "regions_unexplored", "worldgen/biome/layer_unreg.json") == null,
            "i815: layer 1 blocks unregistered particle biome");
        check(vp.getExtraDataLayerResource(1, "regions_unexplored", "worldgen/biome/layer_bad_id.json") == null,
            "i815: layer 1 blocks invalid particle ID biome");
        check(vp.getExtraDataLayerResource(1, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json") == null,
            "i815: layer 1 blocks bad override while layer 0 stays valid");
        check(vp.getExtraDataLayerResource(2, "regions_unexplored", "worldgen/biome/only_unreg.json") == null,
            "i815: layer 2 blocks unregistered particle biome");
        check(unloaded.containsKey("marrow_layers/1/data/regions_unexplored/worldgen/biome/layer_unreg.json"),
            "i815: unloadedServerData records rejected layer 1 biome");
        check(unloaded.containsKey("marrow_layers/2/data/regions_unexplored/worldgen/biome/only_unreg.json"),
            "i815: unloadedServerData records rejected layer 2 biome");

        // 3. Cross-slot MCNT-only mount, mountClotFile, off-heap mountSlot, unmountSlot, MTAG v1,
        //    empty TBL_PARTICLE (including non-zero dir+12 MCRT slot), and malformed warnings.
        VfsSection biomeOnlyVfs = buildVfs(
            entry("data/regions_unexplored/worldgen/biome/mycotoxic_undergrowth.json", directBiome),
            entry("data/minecraft/worldgen/biome/basalt_deltas.json", directBiome),
            entry("marrow_layers/1/data/regions_unexplored/worldgen/biome/prismachasm.json", appendBiome)
        );
        byte[] cleanPartMcnt = buildMcntWithParticles(spore, sparkle);
        byte[] emptyPartMcnt = buildMcntWithParticles();
        byte[] mcrtReservedOnlyMcnt = buildMcntWithBlocks();
        int prtDir = McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_PARTICLE * McntDefs.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcrtReservedOnlyMcnt, prtDir + 12, 0x1234);

        Map<Long, long[]> largeTags = new LinkedHashMap<>();
        Map<Long, String> largeNames = new LinkedHashMap<>();
        for (int t = 0; t < 6; t++) {
            String name = "tagonly:part_" + t;
            long th = Xxh64.hash(name);
            long[] members = new long[18];
            for (int m = 0; m < members.length; m++) {
                members[m] = Xxh64.hash("minecraft:stone_" + t + "_" + m);
            }
            largeTags.put(th, members);
            largeNames.put(th, name);
        }
        byte[] largeMtag = HostCoreRuntime.encodeMtagV1Named(largeTags, null, null, null, null, largeNames);
        check(largeMtag.length > McntDefs.MCNT_HEADER_AND_DIR_BYTES && HostCoreRuntime.isValidMtagV1(largeMtag),
            "i815: large MTAG v1 exceeds 320 B");

        Path tmpDir = Files.createTempDirectory("marrow-vpack-i815-");
        try {
            byte[] partOnlyImg = buildClotImageWithModsAndContent(new String[] { "regionsunexplored" }, cleanPartMcnt);
            Path partOnlyFile = tmpDir.resolve("regionsunexplored-0.0.1.clot");
            Files.write(partOnlyFile, partOnlyImg);
            Path partWithVfsFile = tmpDir.resolve("regionsunexplored-full.clot");
            Files.write(partWithVfsFile, buildClotImageWithMcnt(
                biomeOnlyVfs.vfs, biomeOnlyVfs.count, biomeOnlyVfs.arena, cleanPartMcnt));

            // mountClotImage cross-slot + MTAG v1 + empty TBL_PARTICLE + unmountSlot invalidation.
            VirtualPackV2 vpCross = new VirtualPackV2(HostAbi.MC_26_4_1);
            String cleanLog = captureStdout(() -> {
                vpCross.mountSlot(0, biomeOnlyVfs.vfs, biomeOnlyVfs.arena);
                vpCross.mountClotImage(1, buildClotImageWithModsAndContent(new String[] { "tagonly" }, largeMtag), true);
                vpCross.mountClotImage(2, buildMcntOnlyClotImage(emptyPartMcnt), true);
                vpCross.mountClotImage(3, buildMcntOnlyClotImage(mcrtReservedOnlyMcnt), true);
            });
            checkEq("", cleanLog, "i815: MTAG v1 and empty TBL_PARTICLE emit zero warnings");
            check(vpCross.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json") == null,
                "i815: MTAG-only and empty TBL_PARTICLE reject modded particle");
            String addLog = captureStdout(() -> vpCross.mountClotImage(4, partOnlyImg, true));
            checkEq("", addLog, "i815: clean particle-only MCNT emits zero warnings");
            checkStr(directBiome,
                vpCross.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json"),
                "i815: cross-slot mountClotImage unlocks layer 0 biome alongside MTAG v1");
            checkStr(appendBiome,
                vpCross.getExtraDataLayerResource(1, "regions_unexplored", "worldgen/biome/prismachasm.json"),
                "i815: cross-slot mountClotImage unlocks layer 1 biome");
            vpCross.unmountSlot(4);
            check(vpCross.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json") == null,
                "i815: unmounting particle slot rejects biome again");
            check(vpCross.getExtraDataLayerResource(1, "regions_unexplored", "worldgen/biome/prismachasm.json") == null,
                "i815: unmounting particle slot rejects layer 1 biome again");

            // mountClotFile (MCNT-only and combined with VFS).
            VirtualPackV2 vpFileOnly = new VirtualPackV2(HostAbi.MC_26_4_1);
            vpFileOnly.mountClotFile(0, partOnlyFile);
            vpFileOnly.mountSlot(1, biomeOnlyVfs.vfs, biomeOnlyVfs.arena);
            checkStr(directBiome,
                vpFileOnly.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json"),
                "i815: mountClotFile MCNT-only registers particles");
            VirtualPackV2 vpFileFull = new VirtualPackV2(HostAbi.MC_26_4_1);
            vpFileFull.mountClotFile(0, partWithVfsFile);
            checkStr(directBiome,
                vpFileFull.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json"),
                "i815: mountClotFile with VFS registers particles");

            // Off-heap mountSlot (MCNT-only and combined with VFS).
            try (java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared()) {
                java.lang.foreign.MemorySegment mcntSeg = backing.allocate(cleanPartMcnt.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    cleanPartMcnt, 0, mcntSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, cleanPartMcnt.length);
                java.lang.foreign.MemorySegment vfsSeg = backing.allocate(biomeOnlyVfs.vfs.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    biomeOnlyVfs.vfs, 0, vfsSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, biomeOnlyVfs.vfs.length);
                java.lang.foreign.MemorySegment arenaSeg = backing.allocate(biomeOnlyVfs.arena.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    biomeOnlyVfs.arena, 0, arenaSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L,
                    biomeOnlyVfs.arena.length);
                OffHeapRegion mcntReg = FfmNativeBackend.wrapReadOnly(mcntSeg.address(), cleanPartMcnt.length, backing);
                OffHeapRegion vfsReg = FfmNativeBackend.wrapReadOnly(vfsSeg.address(), biomeOnlyVfs.vfs.length, backing);
                OffHeapRegion arenaReg = FfmNativeBackend.wrapReadOnly(
                    arenaSeg.address(), biomeOnlyVfs.arena.length, backing);

                VirtualPackV2 vpOffOnly = new VirtualPackV2(HostAbi.MC_26_4_1);
                vpOffOnly.mountSlot(0, null, null, mcntReg, null, partOnlyFile);
                vpOffOnly.mountSlot(1, biomeOnlyVfs.vfs, biomeOnlyVfs.arena);
                checkStr(directBiome,
                    vpOffOnly.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json"),
                    "i815: off-heap mountSlot MCNT-only registers particles");
                vpOffOnly.close();

                VirtualPackV2 vpOffFull = new VirtualPackV2(HostAbi.MC_26_4_1);
                vpOffFull.mountSlot(0, vfsReg, arenaReg, mcntReg, null, partOnlyFile);
                checkStr(directBiome,
                    vpOffFull.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json"),
                    "i815: off-heap mountSlot with VFS registers particles");
                vpOffFull.close();

                // Malformed TBL_PARTICLE warnings follow #736 slot/mod/file label convention and fail closed.
                byte[] badStride = buildMcntWithParticles(spore);
                Xxh64.putLe32(badStride, prtDir + 8, 999);
                byte[] badSize = buildMcntWithParticles(spore);
                Xxh64.putLe32(badSize, McntDefs.MCNT_HEADER_AND_DIR_BYTES + 20, Float.floatToRawIntBits(-0.5f));
                byte[] badGrav = buildMcntWithParticles(spore);
                Xxh64.putLe32(badGrav, McntDefs.MCNT_HEADER_AND_DIR_BYTES + 24, Float.floatToRawIntBits(Float.NaN));

                Path badFile = tmpDir.resolve("badpart-0.1.0.clot");
                Files.write(badFile, buildClotImageWithModsAndContent(new String[] { "badpart" }, badSize));
                java.lang.foreign.MemorySegment badGravSeg = backing.allocate(badGrav.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    badGrav, 0, badGravSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, badGrav.length);
                OffHeapRegion badGravReg = FfmNativeBackend.wrapReadOnly(badGravSeg.address(), badGrav.length, backing);

                VirtualPackV2 vpBad = new VirtualPackV2(HostAbi.MC_26_4_1);
                String badLog = captureStdout(() -> {
                    vpBad.mountClotImage(
                        3, buildClotImageWithModsAndContent(new String[] { "alpha", "beta" }, badStride), true);
                    vpBad.mountClotFile(5, badFile);
                    vpBad.mountSlot(7, null, null, badGravReg, null, badFile);
                    vpBad.mountSlot(9, biomeOnlyVfs.vfs, biomeOnlyVfs.arena);
                });
                check(badLog.contains("ignoring malformed MCNT particle table (slot 3, mods [alpha, beta]):"),
                    "i815: bad stride warning names slot and fused mods: " + badLog);
                check(badLog.contains("ignoring malformed MCNT particle table (slot 5, mod badpart, badpart-0.1.0.clot):"),
                    "i815: bad size warning names slot, mod, and file: " + badLog);
                check(badLog.contains("ignoring malformed MCNT particle table (slot 7, mod badpart, badpart-0.1.0.clot):"),
                    "i815: off-heap NaN gravity warning names slot, mod, and file: " + badLog);
                check(!badLog.contains(tmpDir.toString()),
                    "i815: warning logs basename only, not parent path: " + badLog);
                check(vpBad.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json") == null,
                    "i815: malformed TBL_PARTICLE fails closed");
                vpBad.close();
            }

            // 4. Pre-26.4.1 versions still reject custom ambient_particles even with TBL_PARTICLE mounted.
            for (int oldVer : new int[] { HostAbi.MC_1_21_1, HostAbi.MC_26_1_2 }) {
                VirtualPackV2 vpOld = new VirtualPackV2(oldVer);
                vpOld.mountClotImage(0, partOnlyImg, true);
                vpOld.mountSlot(1, biomeOnlyVfs.vfs, biomeOnlyVfs.arena);
                check(vpOld.getResource(true, "regions_unexplored", "worldgen/biome/mycotoxic_undergrowth.json") == null,
                    "i815: pre-26.4.1 (" + oldVer + ") rejects modded biome");
                check(vpOld.getResource(true, "minecraft", "worldgen/biome/basalt_deltas.json") == null,
                    "i815: pre-26.4.1 (" + oldVer + ") rejects minecraft biome with custom particle");
            }
        } finally {
            deleteTreeQuiet(tmpDir);
        }
    }

    private static byte[] buildMcntWithParticles(String... particleIds) {
        return buildMcntWithParticles(particleIds, null);
    }

    private static byte[] buildMcntWithParticles(String[] particleIds, int[] flags) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[particleIds.length];
        int[] lens = new int[particleIds.length];
        for (int i = 0; i < particleIds.length; i++) {
            byte[] b = particleIds[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int prtOff = McntDefs.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = prtOff + particleIds.length * McntDefs.STRIDE_PARTICLE;
        int total = poolOff + poolBytes.length;
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, McntDefs.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, McntDefs.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 12, McntDefs.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int blkDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, blkDir + 8, McntDefs.STRIDE_BLOCK);
        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, itemDir + 8, ItemDef88.STRIDE);
        int prtDir = McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_PARTICLE * McntDefs.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, prtDir, particleIds.length == 0 ? 0 : prtOff);
        Xxh64.putLe32(mcnt, prtDir + 4, particleIds.length);
        Xxh64.putLe32(mcnt, prtDir + 8, McntDefs.STRIDE_PARTICLE);
        for (int i = 0; i < particleIds.length; i++) {
            int rec = prtOff + i * McntDefs.STRIDE_PARTICLE;
            HostCoreRuntime.putLe64(mcnt, rec, Xxh64.hash(particleIds[i]));
            Xxh64.putLe32(mcnt, rec + 8, offs[i]);
            Xxh64.putLe32(mcnt, rec + 12, lens[i]);
            Xxh64.putLe32(mcnt, rec + 16, 0xFFFFFFFF);
            Xxh64.putLe32(mcnt, rec + 20, Float.floatToRawIntBits(0.2f));
            Xxh64.putLe32(mcnt, rec + 24, Float.floatToRawIntBits(-0.01f));
            mcnt[rec + 28] = 40;
            mcnt[rec + 29] = 0;
            Xxh64.putLe32(mcnt, rec + 32, 0);
            Xxh64.putLe32(mcnt, rec + 36, flags != null ? flags[i] : 0);
        }
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        return mcnt;
    }

    private static void testIssue897InlineMarrowPlacementModifiers() {
        String cfgCond = "{\"type\":\"marrow:config_condition\",\"config_key\":\"testgen.swamp_trees\","
            + "\"config_default\":true,\"invert\":false}";
        String cfgCondMin = "{\"type\":\"marrow:config_condition\",\"config_key\":\"testgen.flag\"}";
        String noiseSlope = "{\"type\":\"marrow:noise_slope\",\"heightmap\":\"MOTION_BLOCKING_NO_LEAVES\","
            + "\"min_slope\":0,\"max_slope\":3,\"offset\":2}";
        String noiseSlopeMin = "{\"type\":\"marrow:noise_slope\"}";
        String randSel = "{\"type\":\"minecraft:randomly_selected\",\"placements\":[" + cfgCond + "," + noiseSlope + "]}";
        String nestedRandSel = "{\"type\":\"minecraft:randomly_selected\",\"placements\":[" + randSel + "]}";

        // Valid 26.4.1 inline PlacedFeature placement lists across worldgen/feature, placed_feature, and biome.
        String seqFeat = "{\"type\":\"minecraft:sequence\",\"features\":["
            + "{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond + "," + noiseSlope + "]}]}";
        String seqCompactFeat = "{\"type\":\"minecraft:sequence\",\"features\":"
            + "{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCondMin + "]}}";
        String simpleRandFeat = "{\"type\":\"minecraft:simple_random_selector\",\"features\":["
            + "{\"feature\":{\"type\":\"marrow:feature\",\"id\":\"testgen:willow\",\"variant\":1},"
            + "\"placement\":[" + cfgCond + ",{\"type\":\"minecraft:biome\"}]}]}";
        String randSelFeat = "{\"type\":\"minecraft:random_selector\","
            + "\"default\":{\"feature\":\"minecraft:oak\",\"placement\":[" + noiseSlopeMin + "]},"
            + "\"features\":[{\"chance\":0.25,\"feature\":{\"feature\":\"minecraft:birch\","
            + "\"placement\":[" + cfgCond + "]}}]}";
        String weightedFeat = "{\"type\":\"minecraft:weighted_random_selector\",\"features\":["
            + "{\"weight\":3,\"data\":{\"feature\":{\"type\":\"minecraft:no_op\"},"
            + "\"placement\":[" + cfgCond + "," + noiseSlope + "]}}]}";
        String randBoolFeat = "{\"type\":\"minecraft:random_boolean_selector\","
            + "\"feature_true\":{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond + "]},"
            + "\"feature_false\":{\"feature\":\"minecraft:birch\",\"placement\":[" + noiseSlope + "]}}";
        String overlayNestedFeat = "{\"type\":\"minecraft:overlay\",\"features\":["
            + "{\"feature\":{\"type\":\"minecraft:sequence\",\"features\":["
            + "{\"feature\":\"minecraft:oak\",\"placement\":[" + nestedRandSel + "]}]},"
            + "\"placement\":[" + randSel + "]}]}";
        String vegPatchFeat = "{\"type\":\"minecraft:vegetation_patch\",\"depth\":1,"
            + "\"extra_bottom_block_chance\":0.0,\"extra_edge_column_chance\":0.3,"
            + "\"ground_state\":{\"id\":\"minecraft:moss_block\"},\"replaceable\":\"#minecraft:moss_replaceable\","
            + "\"surface\":\"floor\",\"vegetation_chance\":0.8,\"vertical_range\":5,\"xz_radius\":4,"
            + "\"vegetation_feature\":{\"feature\":\"minecraft:oak\",\"placement\":[" + noiseSlope + "]}}";
        String rootSysFeat = "{\"type\":\"minecraft:root_system\","
            + "\"feature\":{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond + "]}}";
        String pillarFeat = "{\"type\":\"minecraft:single_block_pillar\","
            + "\"cap_feature\":{\"feature\":\"minecraft:oak\",\"placement\":[" + noiseSlope + "]}}";
        String templateOpaqueNbt = "{\"type\":\"minecraft:template\",\"processors\":{\"processors\":["
            + "{\"processor_type\":\"minecraft:rule\",\"rules\":[{\"block_entity_modifier\":{"
            + "\"data\":{\"placement\":[{\"type\":\"marrow:noise_slope\",\"offset\":99}]},"
            + "\"type\":\"minecraft:append_static\"}}]}]},"
            + "\"templates\":[{\"data\":{\"id\":\"minecraft:desert_well/well\"},\"weight\":1}]}";

        String pfRefSeq = "{\"feature\":\"testgen:vanilla_changes/swamp_trees\","
            + "\"placement\":[{\"type\":\"minecraft:biome\"}]}";
        String pfTopLevel = "{\"feature\":\"minecraft:ore_iron\","
            + "\"placement\":[" + cfgCond + "," + noiseSlope + "," + randSel + "]}";
        String pfInlineSeq = "{\"feature\":" + seqFeat + ",\"placement\":[" + noiseSlopeMin + "]}";
        String pfInlineWeighted = "{\"feature\":" + weightedFeat + ",\"placement\":[]}";
        String pfRefLayer1 = "{\"feature\":\"testgen:layer_seq\",\"placement\":[]}";

        String biomeTail = ",\"carvers\":[],\"downfall\":0.5,\"effects\":{\"water_color\":\"#3f76e4\"},"
            + "\"has_precipitation\":true,\"temperature\":0.8}";
        String biomeInline = "{\"features\":[[],[{\"feature\":\"minecraft:oak\",\"placement\":["
            + cfgCond + "," + noiseSlope + "," + randSel + "]}]]" + biomeTail;
        String biomeInlineNested = "{\"features\":[[{\"feature\":" + seqFeat + ",\"placement\":[]}]]" + biomeTail;

        String[][] goodLayer0 = new String[][] {
            { "data/testgen/worldgen/feature/vanilla_changes/swamp_trees.json", seqFeat },
            { "data/testgen/worldgen/feature/seq_compact.json", seqCompactFeat },
            { "data/testgen/worldgen/feature/simple_rand.json", simpleRandFeat },
            { "data/testgen/worldgen/feature/rand_sel.json", randSelFeat },
            { "data/testgen/worldgen/feature/weighted.json", weightedFeat },
            { "data/testgen/worldgen/feature/rand_bool.json", randBoolFeat },
            { "data/testgen/worldgen/feature/overlay_nested.json", overlayNestedFeat },
            { "data/testgen/worldgen/feature/veg_patch.json", vegPatchFeat },
            { "data/testgen/worldgen/feature/root_sys.json", rootSysFeat },
            { "data/testgen/worldgen/feature/pillar.json", pillarFeat },
            { "data/testgen/worldgen/feature/template_nbt.json", templateOpaqueNbt },
            { "data/minecraft/worldgen/feature/trees_plains.json", randSelFeat },
            { "data/testgen/worldgen/placed_feature/vanilla_changes/swamp_trees.json", pfRefSeq },
            { "data/testgen/worldgen/placed_feature/top_level.json", pfTopLevel },
            { "data/testgen/worldgen/placed_feature/inline_seq.json", pfInlineSeq },
            { "data/testgen/worldgen/placed_feature/inline_weighted.json", pfInlineWeighted },
            { "data/testgen/worldgen/placed_feature/ref_layer1.json", pfRefLayer1 },
            { "data/testgen/worldgen/biome/inline_ok.json", biomeInline },
            { "data/testgen/worldgen/biome/inline_nested_ok.json", biomeInlineNested }
        };

        // Invalid, misplaced, unknown, loader-namespaced, and legacy configured_feature cases.
        String legacyCfgSeq = "{\"type\":\"minecraft:sequence\",\"config\":{\"features\":["
            + "{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond + "]}]}}";
        String legacyCfgOre = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":4,"
            + "\"discard_chance_on_air_exposure\":0.0,\"targets\":[],"
            + "\"extra\":{\"feature\":\"minecraft:oak\",\"placement\":[" + noiseSlope + "]}}}";
        String[][] badLayer0 = new String[][] {
            // Misplaced inside worldgen/feature.
            { "data/testgen/worldgen/feature/root_cfg.json", cfgCond },
            { "data/testgen/worldgen/feature/root_slope.json", noiseSlope },
            { "data/testgen/worldgen/feature/root_placement_arr.json",
                "{\"type\":\"minecraft:no_op\",\"placement\":[" + cfgCond + "]}" },
            { "data/testgen/worldgen/feature/root_sys_bogus_placement.json",
                "{\"type\":\"minecraft:root_system\",\"feature\":\"minecraft:oak\",\"placement\":[" + noiseSlope + "]}" },
            { "data/testgen/worldgen/feature/nested_root_sys_bogus.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":{\"type\":\"minecraft:root_system\","
                    + "\"feature\":\"minecraft:oak\",\"placement\":[" + noiseSlope + "]},\"placement\":[]}]}" },
            { "data/testgen/worldgen/feature/as_inline_feature.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":" + cfgCond + ",\"placement\":[]}]}" },
            { "data/testgen/worldgen/feature/in_features_arr.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[" + noiseSlope + "]}" },
            { "data/testgen/worldgen/feature/non_array_placement.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\",\"placement\":" + cfgCond + "}]}" },
            { "data/testgen/worldgen/feature/missing_feature_key.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"placement\":[" + cfgCond + "]}]}" },
            { "data/testgen/worldgen/feature/null_feature_key.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":null,\"placement\":[" + cfgCond + "]}]}" },
            { "data/testgen/worldgen/feature/nested_arr_placement.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\",\"placement\":[[" + cfgCond + "]]}]}" },
            { "data/testgen/worldgen/feature/as_predicate.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\",\"placement\":["
                    + "{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":" + cfgCond + "}]}]}" },
            { "data/testgen/worldgen/feature/inside_predicate_pf.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\",\"placement\":["
                    + "{\"type\":\"minecraft:block_predicate_filter\",\"predicate\":{\"type\":\"minecraft:true\","
                    + "\"sub\":{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond + "]}}}]}]}" },
            { "data/testgen/worldgen/feature/as_int_provider.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\",\"placement\":["
                    + "{\"type\":\"minecraft:count\",\"count\":" + noiseSlope + "}]}]}" },
            { "data/testgen/worldgen/feature/placements_wrong_parent.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\",\"placement\":["
                    + "{\"type\":\"minecraft:count\",\"count\":1,\"placements\":[" + noiseSlope + "]}]}]}" },
            { "data/testgen/worldgen/feature/placements_outside_placement.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placements\":[" + cfgCond + "]}]}" },
            // Invalid codec fields on inline and top-level marrow placement modifiers.
            { "data/testgen/worldgen/feature/bad_slope_offset_hi.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:noise_slope\",\"offset\":99}]}]}" },
            { "data/testgen/worldgen/feature/bad_slope_offset_lo.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:noise_slope\",\"offset\":0}]}]}" },
            { "data/testgen/worldgen/feature/bad_slope_range.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:noise_slope\",\"min_slope\":5,\"max_slope\":2}]}]}" },
            { "data/testgen/worldgen/feature/bad_slope_hm.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:noise_slope\",\"heightmap\":\"BOGUS\"}]}]}" },
            { "data/testgen/worldgen/feature/bad_slope_hm_null.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:noise_slope\",\"heightmap\":null}]}]}" },
            { "data/testgen/worldgen/feature/bad_cfg_missing_key.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:config_condition\"}]}]}" },
            { "data/testgen/worldgen/feature/bad_cfg_empty_key.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:config_condition\",\"config_key\":\"\"}]}]}" },
            { "data/testgen/worldgen/feature/bad_cfg_invert_type.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:config_condition\",\"config_key\":\"a.b\",\"invert\":\"yes\"}]}]}" },
            { "data/testgen/worldgen/feature/bad_cfg_default_type.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:config_condition\",\"config_key\":\"a.b\",\"config_default\":1}]}]}" },
            // Unknown and loader-namespaced placement modifiers in inline lists.
            { "data/testgen/worldgen/feature/unknown_marrow_pm.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:unknown_filter\"}]}]}" },
            { "data/testgen/worldgen/feature/unknown_mod_pm.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"testgen:custom_filter\"}]}]}" },
            { "data/testgen/worldgen/feature/weighted_unknown_pm.json",
                "{\"type\":\"minecraft:weighted_random_selector\",\"features\":[{\"weight\":1,"
                    + "\"data\":{\"feature\":\"minecraft:oak\",\"placement\":[{\"type\":\"testgen:custom_filter\"}]}}]}" },
            { "data/testgen/worldgen/feature/neoforge_pm.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"neoforge:biome_filter\"}]}]}" },
            { "data/testgen/worldgen/feature/forge_pm.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"forge:biome_filter\"}]}]}" },
            { "data/testgen/worldgen/feature/fabric_pm.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"fabric:biome_filter\"}]}]}" },
            { "data/testgen/worldgen/feature/quilt_pm.json",
                "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"quilt:biome_filter\"}]}]}" },
            // Misplaced / invalid inside worldgen/placed_feature (including transitive drop).
            { "data/testgen/worldgen/placed_feature/as_feature.json",
                "{\"feature\":" + cfgCond + ",\"placement\":[]}" },
            { "data/testgen/worldgen/placed_feature/nested_as_feature.json",
                "{\"feature\":{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":" + noiseSlope
                    + ",\"placement\":[]}]},\"placement\":[]}" },
            { "data/testgen/worldgen/placed_feature/inline_bad_slope.json",
                "{\"feature\":{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                    + "\"placement\":[{\"type\":\"marrow:noise_slope\",\"offset\":99}]}]},\"placement\":[]}" },
            { "data/testgen/worldgen/placed_feature/top_bad_slope_range.json",
                "{\"feature\":\"minecraft:ore_iron\",\"placement\":[{\"type\":\"marrow:noise_slope\","
                    + "\"min_slope\":10,\"max_slope\":3}]}" },
            { "data/testgen/worldgen/placed_feature/top_placements_key.json",
                "{\"feature\":\"minecraft:ore_iron\",\"placement\":[],\"placements\":[" + cfgCond + "]}" },
            { "data/testgen/worldgen/placed_feature/ref_bad_feat.json",
                "{\"feature\":\"testgen:bad_slope_offset_hi\",\"placement\":[]}" },
            // Legacy worldgen/configured_feature remains excluded for 26.4.1-only marrow placement codecs.
            { "data/testgen/worldgen/configured_feature/seq.json", legacyCfgSeq },
            { "data/minecraft/worldgen/configured_feature/seq.json", legacyCfgSeq },
            { "data/testgen/worldgen/configured_feature/ore_extra.json", legacyCfgOre },
            // Misplaced / invalid inside worldgen/biome and unrelated registries.
            { "data/testgen/worldgen/biome/root_cfg.json", cfgCond },
            { "data/testgen/worldgen/biome/root_placement.json",
                "{\"placement\":[" + cfgCond + "],\"features\":[]" + biomeTail },
            { "data/testgen/worldgen/biome/in_attributes.json",
                "{\"attributes\":{\"a\":{\"b\":{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond
                    + "]}}},\"features\":[]" + biomeTail },
            { "data/testgen/worldgen/biome/triple_nested_features.json",
                "{\"features\":[[[{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond + "]}]]]" + biomeTail },
            { "data/testgen/worldgen/biome/inline_bad_slope.json",
                "{\"features\":[[{\"feature\":\"minecraft:oak\",\"placement\":["
                    + "{\"type\":\"marrow:noise_slope\",\"offset\":99}]}]]" + biomeTail },
            { "data/testgen/worldgen/biome/inline_unknown_pm.json",
                "{\"features\":[[{\"feature\":\"minecraft:oak\",\"placement\":["
                    + "{\"type\":\"testgen:custom_filter\"}]}]]" + biomeTail },
            { "data/testgen/worldgen/structure_set/bad_obj.json",
                "{\"structures\":[],\"placement\":" + cfgCond + "}" },
            { "data/testgen/worldgen/structure_set/bad_arr.json",
                "{\"structures\":[],\"placement\":[" + noiseSlope + "]}" },
            { "data/testgen/worldgen/density_function/bad.json",
                "{\"type\":\"minecraft:abs\",\"input\":{\"feature\":\"minecraft:oak\",\"placement\":[" + cfgCond + "]}}" },
            { "data/testgen/predicate/bad.json", cfgCond }
        };

        // 1. Static isSafeVanillaServerData checks (also used by Mc264BiomeModifiers data_overlays.json).
        for (String[] e : goodLayer0) {
            check(VirtualPackV2.isSafeVanillaServerData(
                e[0], e[1].getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
                "i897: isSafeVanillaServerData accepts " + e[0]);
        }
        for (String[] e : badLayer0) {
            if (e[0].endsWith("/ref_bad_feat.json")) {
                continue; // Transitive target check runs during VirtualPackV2 indexing.
            }
            check(!VirtualPackV2.isSafeVanillaServerData(
                e[0], e[1].getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
                "i897: isSafeVanillaServerData rejects " + e[0]);
        }

        // 2. Mounted VirtualPackV2 on MC 26.4.1 (layer 0 + stacked marrow_layers/<k>).
        List<RawEntry> entries = new ArrayList<RawEntry>();
        for (String[] e : goodLayer0) {
            entries.add(entry(e[0], e[1]));
        }
        for (String[] e : badLayer0) {
            entries.add(entry(e[0], e[1]));
        }
        entries.add(entry("marrow_layers/1/data/testgen/worldgen/feature/layer_seq.json", seqFeat));
        entries.add(entry("marrow_layers/1/data/testgen/worldgen/feature/layer_bad.json",
            "{\"type\":\"minecraft:sequence\",\"features\":[{\"feature\":\"minecraft:oak\","
                + "\"placement\":[{\"type\":\"marrow:config_condition\"}]}]}"));
        entries.add(entry("marrow_layers/1/data/testgen/worldgen/placed_feature/layer_pf.json", pfRefLayer1));
        entries.add(entry("marrow_layers/1/data/testgen/worldgen/biome/layer_biome.json", biomeInline));
        entries.add(entry("marrow_layers/2/data/testgen/worldgen/feature/only_bad.json", cfgCond));

        VfsSection vfs = buildVfsList(entries);
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, vfs.vfs, vfs.arena);
        Map<String, String> unloaded = vp.unloadedServerData();

        for (String[] e : goodLayer0) {
            String rest = e[0].substring("data/".length());
            int slash = rest.indexOf('/');
            checkStr(e[1], vp.getResource(true, rest.substring(0, slash), rest.substring(slash + 1)),
                "i897: mounted 26.4.1 accepts " + e[0] + " (unloaded=" + unloaded.get(e[0]) + ")");
            check(!unloaded.containsKey(e[0]), "i897: not unloaded: " + e[0]);
        }
        for (String[] e : badLayer0) {
            String rest = e[0].substring("data/".length());
            int slash = rest.indexOf('/');
            check(!vp.resourceExists(true, rest.substring(0, slash), rest.substring(slash + 1)),
                "i897: mounted 26.4.1 rejects " + e[0]);
            check(unloaded.containsKey(e[0]), "i897: unloaded reason recorded for " + e[0]);
            check(vp.getRaw(e[0]) != null, "i897: getRaw retains " + e[0]);
        }
        check(unloaded.get("data/testgen/worldgen/placed_feature/ref_bad_feat.json")
            .contains("references unloaded configured_feature 'testgen:bad_slope_offset_hi'"),
            "i897: placed_feature referencing rejected inline-placement feature is transitively dropped");
        checkEq(1, vp.extraDataLayerCount(), "i897: trailing empty layer 2 trimmed");
        checkEq(Collections.singletonList("worldgen/feature/layer_seq.json"),
            vp.listExtraDataLayerPaths(1, "testgen", "worldgen/feature"),
            "i897: layer 1 lists only accepted feature");
        checkStr(seqFeat, vp.getExtraDataLayerResource(1, "testgen", "worldgen/feature/layer_seq.json"),
            "i897: layer 1 serves inline-placement feature");
        checkStr(pfRefLayer1, vp.getExtraDataLayerResource(1, "testgen", "worldgen/placed_feature/layer_pf.json"),
            "i897: layer 1 serves referencing placed_feature");
        checkStr(biomeInline, vp.getExtraDataLayerResource(1, "testgen", "worldgen/biome/layer_biome.json"),
            "i897: layer 1 serves inline-placement biome");
        check(vp.getExtraDataLayerResource(1, "testgen", "worldgen/feature/layer_bad.json") == null,
            "i897: layer 1 blocks invalid inline config_condition");
        check(unloaded.containsKey("marrow_layers/1/data/testgen/worldgen/feature/layer_bad.json"),
            "i897: unloadedServerData records rejected layer 1 feature");
        check(unloaded.containsKey("marrow_layers/2/data/testgen/worldgen/feature/only_bad.json"),
            "i897: unloadedServerData records rejected layer 2 feature");

        // 3. Pre-26.4.1 (and legacy 2-arg isSafeVanillaServerData) reject marrow placement codecs everywhere.
        String[][] pre264Cases = new String[][] {
            { "data/minecraft/worldgen/feature/trees_plains.json", seqFeat },
            { "data/minecraft/worldgen/placed_feature/top.json", pfTopLevel },
            { "data/minecraft/worldgen/configured_feature/seq.json", legacyCfgSeq },
            { "data/minecraft/worldgen/biome/plains.json", biomeInline },
            { "data/testgen/worldgen/feature/seq.json", seqFeat },
            { "data/testgen/worldgen/placed_feature/top.json", pfTopLevel }
        };
        for (String[] e : pre264Cases) {
            byte[] raw = e[1].getBytes(StandardCharsets.UTF_8);
            check(!VirtualPackV2.isSafeVanillaServerData(e[0], raw),
                "i897: legacy 2-arg rejects " + e[0]);
            for (int oldVer : new int[] { HostAbi.MC_1_21_1, HostAbi.MC_26_1_2 }) {
                check(!VirtualPackV2.isSafeVanillaServerData(e[0], raw, oldVer),
                    "i897: pre-26.4.1 (" + oldVer + ") rejects " + e[0]);
            }
        }
        List<RawEntry> oldEntries = new ArrayList<RawEntry>();
        for (String[] e : pre264Cases) {
            oldEntries.add(entry(e[0], e[1]));
        }
        VfsSection oldVfs = buildVfsList(oldEntries);
        for (int oldVer : new int[] { HostAbi.MC_1_21_1, HostAbi.MC_26_1_2 }) {
            VirtualPackV2 vpOld = new VirtualPackV2(oldVer);
            vpOld.mountSlot(0, oldVfs.vfs, oldVfs.arena);
            for (String[] e : pre264Cases) {
                String rest = e[0].substring("data/".length());
                int slash = rest.indexOf('/');
                check(!vpOld.resourceExists(true, rest.substring(0, slash), rest.substring(slash + 1)),
                    "i897: mounted pre-26.4.1 (" + oldVer + ") rejects " + e[0]);
            }
        }
    }

    private static void testIssue914BiomeModifiersAndLoaderNamespaces() {
        for (String loader : new String[] { "neoforge", "forge", "fabric", "quilt" }) {
            check(VirtualPackV2.isLoaderNamespace(loader), "i914: isLoaderNamespace(" + loader + ")");
            check(VirtualPackV2.isLoaderNamespaced(loader + ":add_spawns"),
                "i914: isLoaderNamespaced(" + loader + ":add_spawns)");
            check(VirtualPackV2.isLoaderNamespaced(loader + ":"),
                "i914: isLoaderNamespaced(" + loader + ":)");
            check(!VirtualPackV2.isLoaderNamespaced(loader),
                "i914: bare " + loader + " has no colon prefix");
        }
        for (String ok : new String[] { "minecraft", "marrow", "c", "mymod", "forged", "fabricate", "", null }) {
            check(!VirtualPackV2.isLoaderNamespace(ok), "i914: !isLoaderNamespace(" + ok + ")");
        }
        for (String ok : new String[] { "minecraft:zombie", "marrow:add_spawns", "c:is_overworld",
            "forged:mob", "fabricate:mob", "", null }) {
            check(!VirtualPackV2.isLoaderNamespaced(ok), "i914: !isLoaderNamespaced(" + ok + ")");
        }

        String rel = "marrow_worldgen/biome_modifiers.json";
        String modJson = "{\"add_spawns\":[{\"type\":\"marrow:add_spawns\",\"biomes\":\"#minecraft:is_overworld\","
            + "\"exclude_biomes\":[\"minecraft:mushroom_fields\"],\"category\":\"monster\","
            + "\"spawners\":[{\"type\":\"minecraft:slime\",\"weight\":10,\"min_count\":1,\"max_count\":2}]}]}";
        String layer1Json = "{\"add_spawns\":[{\"biomes\":\"minecraft:plains\",\"category\":\"monster\","
            + "\"spawners\":[{\"type\":\"minecraft:witch\",\"weight\":5,\"min_count\":1,\"max_count\":1}]}]}";
        String layer2Json = "{\"add_spawns\":[{\"biomes\":\"#minecraft:is_end\",\"category\":\"monster\","
            + "\"spawners\":[{\"type\":\"minecraft:endermite\",\"weight\":4,\"min_count\":1,\"max_count\":2}]}]}";
        byte[] modBytes = modJson.getBytes(StandardCharsets.UTF_8);

        check(VirtualPackV2.isSafeVanillaServerData("data/mymod/" + rel, modBytes, HostAbi.MC_26_4_1),
            "i914: data/mymod/marrow_worldgen/biome_modifiers.json accepted");
        check(!VirtualPackV2.isReloadableDevDataPath("data/mymod/" + rel),
            "i914: biome_modifiers.json is restart-only");
        for (String loader : new String[] { "neoforge", "forge", "fabric", "quilt" }) {
            check(!VirtualPackV2.isSafeVanillaServerData("data/" + loader + "/" + rel, modBytes, HostAbi.MC_26_4_1),
                "i914: data/" + loader + "/" + rel + " rejected");
        }
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/mymod/neoforge/biome_modifier/spawns.json", modBytes, HostAbi.MC_26_4_1),
            "i914: data/mymod/neoforge/biome_modifier rejected");
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/mymod/forge/biome_modifier/spawns.json", modBytes, HostAbi.MC_26_4_1),
            "i914: data/mymod/forge/biome_modifier rejected");

        List<RawEntry> entries = new ArrayList<RawEntry>();
        entries.add(entry("data/mymod/" + rel, modJson));
        entries.add(entry("marrow_layers/1/data/mymod/" + rel, layer1Json));
        entries.add(entry("marrow_layers/2/data/other/" + rel, layer2Json));
        for (String loader : new String[] { "neoforge", "forge", "fabric", "quilt" }) {
            entries.add(entry("data/" + loader + "/" + rel, modJson));
            entries.add(entry("marrow_layers/1/data/" + loader + "/" + rel, layer1Json));
        }
        entries.add(entry("marrow_layers/3/data/fabric/" + rel, layer1Json));
        entries.add(entry("marrow_layers/3/data/quilt/" + rel, layer1Json));

        VfsSection sec = buildVfsList(entries);
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        vp.mountSlot(0, sec.vfs, sec.arena);

        checkStr(modJson, vp.getResource(true, "mymod", rel), "i914: layer 0 serves mymod biome_modifiers.json");
        checkStr(layer1Json, vp.getExtraDataLayerResource(1, "mymod", rel),
            "i914: layer 1 serves stacked mymod biome_modifiers.json");
        checkStr(layer2Json, vp.getExtraDataLayerResource(2, "other", rel),
            "i914: layer 2 serves other biome_modifiers.json");
        checkEq(2, vp.extraDataLayerCount(), "i914: trailing loader-only layer 3 trimmed");
        for (String loader : new String[] { "neoforge", "forge", "fabric", "quilt" }) {
            check(vp.getResource(true, loader, rel) == null,
                "i914: layer 0 excludes " + loader + " biome_modifiers.json");
            check(vp.getExtraDataLayerResource(1, loader, rel) == null,
                "i914: layer 1 excludes " + loader + " biome_modifiers.json");
        }
    }

    private static void testIssue945MarrowRecipeConditions() {
        // 1. normalizeConditionTagId: explicit lowercase ns:path, at most one leading '#', no loader ns.
        checkEq("c:ingots/constantan", VirtualPackV2.normalizeConditionTagId("c:ingots/constantan"), "i945: norm bare");
        checkEq("c:ingots/constantan", VirtualPackV2.normalizeConditionTagId("#c:ingots/constantan"), "i945: norm hash");
        checkEq("minecraft:planks", VirtualPackV2.normalizeConditionTagId("#minecraft:planks"), "i945: norm mc");
        checkEq("mymod:ingots/a_b-c.d", VirtualPackV2.normalizeConditionTagId("mymod:ingots/a_b-c.d"), "i945: norm chars");
        checkEq("forged:ingots/tin", VirtualPackV2.normalizeConditionTagId("forged:ingots/tin"), "i945: norm forged ok");
        checkEq("fabricate:ingots/tin", VirtualPackV2.normalizeConditionTagId("fabricate:ingots/tin"), "i945: norm fabricate ok");
        for (String bad : new String[] {
            null, "", "#", "##c:ingots/tin", "planks", "#planks", ":planks", "c:", "c:a:b",
            "c:Ingots/tin", "C:ingots/tin", "c:ingots/ tin", "c:/tin", "c:tin/", "c:ingots//tin",
            "c:ingots/../tin", "c:ingots/./tin", ".:tin", "..:tin",
            "forge:ingots/tin", "#forge:ingots/tin", "neoforge:ingots/tin", "#neoforge:ingots/tin",
            "fabric:ingots/tin", "#fabric:ingots/tin", "quilt:ingots/tin", "#quilt:ingots/tin"
        }) {
            check(VirtualPackV2.normalizeConditionTagId(bad) == null, "i945: reject tag '" + bad + "'");
        }

        // 2. Static isSafeVanillaServerData checks (26.4.1 vs pre-26.4.1, boundary 64 vs 65, malformed).
        String okShaped = "{\"type\":\"minecraft:crafting_shaped\","
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/constantan\"}],"
            + "\"category\":\"equipment\",\"pattern\":[\"#\",\"|\"],"
            + "\"key\":{\"#\":\"#c:ingots/constantan\",\"|\":\"minecraft:stick\"},"
            + "\"result\":{\"id\":\"minecraft:iron_sword\"}}";
        String okHash = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"#c:ingots/constantan\"}],"
            + "\"ingredients\":[\"#c:ingots/constantan\"],"
            + "\"result\":{\"id\":\"minecraft:iron_nugget\"}}";
        String okSmeltNoTime = "{\"type\":\"minecraft:smelting\","
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:dusts/constantan\"}],"
            + "\"ingredient\":\"#c:dusts/constantan\","
            + "\"result\":{\"id\":\"minecraft:copper_ingot\"}}";
        String okOpaqueCustomData = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[\"minecraft:stick\"],"
            + "\"result\":{\"id\":\"minecraft:stick\",\"components\":{\"minecraft:custom_data\":{\"marrow:conditions\":\"opaque\"}}}}";

        StringBuilder sb64 = new StringBuilder("[");
        StringBuilder sb65 = new StringBuilder("[");
        for (int i = 0; i < 65; i++) {
            String item = "{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/m" + i + "\"}";
            if (i < 64) {
                if (i > 0) sb64.append(',');
                sb64.append(item);
            }
            if (i > 0) sb65.append(',');
            sb65.append(item);
        }
        sb64.append(']');
        sb65.append(']');
        String ok64 = "{\"type\":\"minecraft:crafting_shapeless\",\"marrow:conditions\":" + sb64
            + ",\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:stick\"}}";
        String bad65 = "{\"type\":\"minecraft:crafting_shapeless\",\"marrow:conditions\":" + sb65
            + ",\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:stick\"}}";

        for (String ok : new String[] { okShaped, okHash, okSmeltNoTime, okOpaqueCustomData, ok64 }) {
            check(VirtualPackV2.isSafeVanillaServerData(
                "data/mymod/recipe/ok.json", ok.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
                "i945: 26.4.1 accepts valid recipe");
        }
        check(VirtualPackV2.isSafeVanillaServerData(
            "data/minecraft/recipe/ok.json", okShaped.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i945: 26.4.1 accepts valid minecraft-ns recipe override");
        for (int oldVer : new int[] { 0, HostAbi.MC_1_21_1, HostAbi.MC_26_1_2 }) {
            check(!VirtualPackV2.isSafeVanillaServerData(
                "data/mymod/recipe/ok.json", okShaped.getBytes(StandardCharsets.UTF_8), oldVer),
                "i945: pre-26.4.1 (" + oldVer + ") rejects marrow:conditions");
            check(!VirtualPackV2.isSafeVanillaServerData(
                "data/minecraft/recipe/ok.json", okShaped.getBytes(StandardCharsets.UTF_8), oldVer),
                "i945: pre-26.4.1 (" + oldVer + ") rejects minecraft-ns marrow:conditions");
        }

        String[] badConds = new String[] {
            "null",
            "[]",
            "{}",
            "\"marrow:tag_not_empty\"",
            "true",
            "42",
            "[\"c:ingots/tin\"]",
            "[null]",
            "[{}]",
            "[{\"type\":123,\"tag\":\"c:ingots/tin\"}]",
            "[{\"type\":\"marrow:mod_loaded\",\"tag\":\"c:ingots/tin\"}]",
            "[{\"type\":\"marrow:tag_empty\",\"tag\":\"c:ingots/tin\"}]",
            "[{\"type\":\"neoforge:tag_empty\",\"tag\":\"c:ingots/tin\"}]",
            "[{\"type\":\"forge:tag_empty\",\"tag\":\"c:ingots/tin\"}]",
            "[{\"type\":\"fabric:tags_populated\",\"tag\":\"c:ingots/tin\"}]",
            "[{\"type\":\"quilt:tags_populated\",\"tag\":\"c:ingots/tin\"}]",
            "[{\"type\":\"marrow:tag_not_empty\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":true}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"planks\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"##c:ingots/tin\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/../tin\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"forge:ingots/tin\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"#neoforge:ingots/tin\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"fabric:ingots/tin\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"quilt:ingots/tin\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/tin\",\"invert\":true}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/tin\",\"registry\":\"minecraft:block\"}]",
            "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/tin\"},{\"type\":\"marrow:nope\",\"tag\":\"c:ingots/tin\"}]"
        };
        for (String bc : badConds) {
            String json = "{\"type\":\"minecraft:crafting_shapeless\",\"marrow:conditions\":" + bc
                + ",\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:stick\"}}";
            byte[] jb = json.getBytes(StandardCharsets.UTF_8);
            check(!VirtualPackV2.isSafeVanillaServerData("data/mymod/recipe/bad.json", jb, HostAbi.MC_26_4_1),
                "i945: rejects malformed marrow:conditions " + bc);
            check(!VirtualPackV2.isSafeVanillaServerData("data/minecraft/recipe/bad.json", jb, HostAbi.MC_26_4_1),
                "i945: rejects minecraft-ns malformed marrow:conditions " + bc);
        }
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/mymod/recipe/bad65.json", bad65.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i945: rejects 65 marrow:conditions entries");

        // Combined with third-party loader condition keys is still rejected.
        String mixedFabric = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"fabric:load_conditions\":[],"
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/tin\"}],"
            + "\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:stick\"}}";
        String mixedNf = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"neoforge:conditions\":[],"
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/tin\"}],"
            + "\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:stick\"}}";
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/mymod/recipe/mf.json", mixedFabric.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i945: rejects mixed fabric:load_conditions + marrow:conditions");
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/mymod/recipe/mnf.json", mixedNf.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i945: rejects mixed neoforge:conditions + marrow:conditions");

        // Non-recipe advancement/loot_table with root marrow:conditions fails closed.
        String badAdv = "{\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/tin\"}],"
            + "\"criteria\":{\"imp\":{\"trigger\":\"minecraft:impossible\"}}}";
        String badLoot = "{\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/tin\"}],"
            + "\"type\":\"minecraft:empty\"}";
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/mymod/advancement/bad_cond.json", badAdv.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i945: rejects marrow:conditions on advancement");
        check(!VirtualPackV2.isSafeVanillaServerData(
            "data/mymod/loot_table/bad_cond.json", badLoot.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1),
            "i945: rejects marrow:conditions on loot_table");

        // 3. Mounted VirtualPackV2 (layer 0 + marrow_layers/<k>): guarded missing tags incur zero
        // unloaded_server_data, unguarded missing tags still fail closed, layer tags join vfsItemTags,
        // and cookingtime injection preserves marrow:conditions.
        String unguardedMissing = "{\"type\":\"minecraft:crafting_shaped\","
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"#c:ingots/constantan\"}],"
            + "\"pattern\":[\"#|\"],"
            + "\"key\":{\"#\":\"#c:ingots/constantan\",\"|\":\"#c:ingots/unguarded\"},"
            + "\"result\":{\"id\":\"minecraft:iron_sword\"}}";
        String usesLayerTag = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"ingredients\":[\"#c:ingots/layer_only\"],"
            + "\"result\":{\"id\":\"minecraft:iron_nugget\"}}";
        String okWithStub = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/stub_empty\"}],"
            + "\"ingredients\":[\"#c:ingots/stub_empty\"],"
            + "\"result\":{\"id\":\"minecraft:iron_nugget\"}}";
        String unlockAdv = "{\"parent\":\"minecraft:recipes/root\","
            + "\"criteria\":{\"has_the_recipe\":{\"trigger\":\"minecraft:recipe_unlocked\","
            + "\"conditions\":{\"recipes\":[\"mymod:stub_rec\"]}}},"
            + "\"requirements\":[[\"has_the_recipe\"]],"
            + "\"rewards\":{\"recipes\":[\"mymod:stub_rec\"]}}";
        String badLayerRec = "{\"type\":\"minecraft:crafting_shapeless\","
            + "\"marrow:conditions\":[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"forge:ingots/tin\"}],"
            + "\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:stick\"}}";

        List<RawEntry> cleanEntries = new ArrayList<RawEntry>();
        cleanEntries.add(entry("data/c/tags/item/ingots/stub_empty.json", "{\"values\":[]}"));
        cleanEntries.add(entry("data/mymod/recipe/missing_guarded.json", okShaped));
        cleanEntries.add(entry("data/mymod/recipe/missing_guarded_hash.json", okHash));
        cleanEntries.add(entry("data/mymod/recipe/smelt_guarded.json", okSmeltNoTime));
        cleanEntries.add(entry("data/mymod/recipe/stub_rec.json", okWithStub));
        cleanEntries.add(entry("data/mymod/recipe/uses_layer_tag.json", usesLayerTag));
        cleanEntries.add(entry("data/mymod/recipe/opaque_cd.json", okOpaqueCustomData));
        cleanEntries.add(entry("data/mymod/advancement/recipes/stub_rec.json", unlockAdv));
        cleanEntries.add(entry("data/minecraft/recipe/override_ok.json", okShaped));
        cleanEntries.add(entry("marrow_layers/1/data/c/tags/item/ingots/layer_only.json", "{\"values\":[\"minecraft:iron_ingot\"]}"));
        cleanEntries.add(entry("marrow_layers/1/data/mymod/recipe/layer_smelt.json", okSmeltNoTime));
        VfsSection cleanVfs = buildVfsList(cleanEntries);
        VirtualPackV2 cleanVp = new VirtualPackV2(HostAbi.MC_26_4_1);
        cleanVp.mountSlot(0, cleanVfs.vfs, cleanVfs.arena);
        check(cleanVp.unloadedServerData().isEmpty(),
            "i945: valid conditional recipes (including missing guarded tags) produce 0 unloaded_server_data, got: "
                + cleanVp.unloadedServerData());
        checkStr(okShaped, cleanVp.getResource(true, "mymod", "recipe/missing_guarded.json"),
            "i945: guarded missing-tag recipe served");
        checkStr(okShaped, cleanVp.getResource(true, "minecraft", "recipe/override_ok.json"),
            "i945: minecraft-ns conditional recipe served");
        check(cleanVp.resourceExists(true, "mymod", "advancement/recipes/stub_rec.json"),
            "i945: recipe_unlocked advancement referencing conditional recipe kept");
        String smeltOut = new String(cleanVp.getResource(true, "mymod", "recipe/smelt_guarded.json"), StandardCharsets.UTF_8);
        check(smeltOut.contains("\"cookingtime\":200") && smeltOut.contains("\"marrow:conditions\""),
            "i945: layer 0 smelting cookingtime rewrite preserves marrow:conditions");
        String layerSmeltOut = new String(
            cleanVp.getExtraDataLayerResource(1, "mymod", "recipe/layer_smelt.json"), StandardCharsets.UTF_8);
        check(layerSmeltOut.contains("\"cookingtime\":200") && layerSmeltOut.contains("\"marrow:conditions\""),
            "i945: layer 1 smelting cookingtime rewrite preserves marrow:conditions");

        // Mixed valid + invalid across layer 0 and marrow_layers/{1,2}.
        List<RawEntry> mixedEntries = new ArrayList<RawEntry>();
        mixedEntries.add(entry("data/mymod/recipe/override.json", okShaped));
        mixedEntries.add(entry("data/mymod/recipe/unguarded.json", unguardedMissing));
        mixedEntries.add(entry("data/mymod/advancement/bad_cond.json", badAdv));
        mixedEntries.add(entry("data/mymod/loot_table/bad_cond.json", badLoot));
        mixedEntries.add(entry("data/minecraft/recipe/override_bad.json", badLayerRec));
        mixedEntries.add(entry("marrow_layers/1/data/mymod/recipe/override.json", badLayerRec));
        mixedEntries.add(entry("marrow_layers/1/data/mymod/recipe/layer_ok.json", okHash));
        mixedEntries.add(entry("marrow_layers/2/data/mymod/recipe/only_bad.json", badLayerRec));
        VfsSection mixedVfs = buildVfsList(mixedEntries);
        VirtualPackV2 mixedVp = new VirtualPackV2(HostAbi.MC_26_4_1);
        mixedVp.mountSlot(0, mixedVfs.vfs, mixedVfs.arena);
        Map<String, String> unloaded = mixedVp.unloadedServerData();
        checkStr(okShaped, mixedVp.getResource(true, "mymod", "recipe/override.json"),
            "i945: layer 0 valid override survives rejected layer 1 override");
        check(mixedVp.getExtraDataLayerResource(1, "mymod", "recipe/override.json") == null,
            "i945: layer 1 malformed override rejected");
        check(unloaded.containsKey("marrow_layers/1/data/mymod/recipe/override.json"),
            "i945: layer 1 malformed override recorded in unloadedServerData");
        checkStr(okHash, mixedVp.getExtraDataLayerResource(1, "mymod", "recipe/layer_ok.json"),
            "i945: layer 1 valid conditional recipe served");
        checkEq(1, mixedVp.extraDataLayerCount(), "i945: trailing empty layer 2 trimmed");
        check(unloaded.get("data/mymod/recipe/unguarded.json").contains("#c:ingots/unguarded"),
            "i945: unguarded missing tag still rejected");
        check(unloaded.containsKey("data/mymod/advancement/bad_cond.json"), "i945: bad advancement recorded");
        check(unloaded.containsKey("data/mymod/loot_table/bad_cond.json"), "i945: bad loot_table recorded");
        check(unloaded.containsKey("data/minecraft/recipe/override_bad.json"), "i945: bad minecraft recipe recorded");
    }

    private static void testIssue984McrtTriggerValidationAndAdvancementDiagnostics() throws Exception {
        String alloyAdv = "{\"criteria\":{\"upgrade\":{\"trigger\":\"mekanism:alloy_upgrade\"}}}";
        String teleporterAdv = "{\"criteria\":{\"teleporter\":{\"trigger\":\"minecraft:inventory_changed\","
            + "\"conditions\":{\"items\":[{\"items\":\"mekanism:teleporter\"}]}},"
            + "\"teleport\":{\"trigger\":\"mekanism:teleport\"}},"
            + "\"requirements\":[[\"teleporter\"],[\"teleport\"]]}";
        String portableTpAdv = "{\"parent\":\"mekanism:teleporter\",\"criteria\":{\"portable_teleporter\":{"
            + "\"trigger\":\"minecraft:inventory_changed\","
            + "\"conditions\":{\"items\":[{\"items\":\"mekanism:portable_teleporter\"}]}}}}";
        String taggedCfgAdv = "{\"criteria\":{\"copy\":{\"trigger\":\"mekanism:configuration_card\","
            + "\"conditions\":{\"tag\":\"copy\"}},\"paste\":{\"trigger\":\"mekanism:configuration_card\","
            + "\"conditions\":{\"tag\":\"paste\"}}},\"requirements\":[[\"copy\"],[\"paste\"]]}";
        String fullValidMcrtAdv = "{\"criteria\":{\"equip\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"player\":{\"type\":\"minecraft:random_chance\",\"chance\":1.0},"
            + "\"item\":{\"items\":\"minecraft:elytra\"},\"slot\":\"cape\",\"tag\":\"v1\"}}}}";
        String playerRefMcrtAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"player\":\"mekanism:is_ready\"}}}}";
        String playerLegacyMcrtAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"player\":[{\"condition\":\"minecraft:entity_properties\","
            + "\"entity\":\"this\",\"predicate\":{\"type\":\"minecraft:player\"}}]}}}}";
        String emptyCondMcrtAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\",\"conditions\":{}}}}";
        String robitCleanAdv = "{\"display\":{\"icon\":{\"id\":\"mekanism:robit\",\"count\":1},"
            + "\"title\":{\"translate\":\"t\"},\"description\":{\"translate\":\"d\"}},"
            + "\"criteria\":{\"change_skin\":{\"trigger\":\"mekanism:change_robit_skin\"}}}";

        // Upstream Mekanism shapes with unsupported MCRT condition fields or non-vanilla components/predicates.
        String rawCfgAdv = "{\"criteria\":{\"copy\":{\"trigger\":\"mekanism:configuration_card\","
            + "\"conditions\":{\"copy\":true}}}}";
        String rawDamageAdv = "{\"criteria\":{\"death\":{\"trigger\":\"mekanism:damage\","
            + "\"conditions\":{\"damage\":\"mekanism:laser\",\"killed\":true}}}}";
        String rawSpsAdv = "{\"criteria\":{\"experiment\":{\"trigger\":\"mekanism:sps_experiment\","
            + "\"conditions\":{\"type\":\"#c:creepers\"}}}}";
        String rawGaugeAdv = "{\"criteria\":{\"use_dropper\":{\"trigger\":\"mekanism:use_gauge_dropper\","
            + "\"conditions\":{\"action\":\"any\"}}}}";
        String badSlotTypeAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"slot\":1}}}}";
        String badTagTypeAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"tag\":true}}}}";
        String badItemTypeAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"item\":\"minecraft:stick\"}}}}";
        String badPlayerRefAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"player\":\"BadNs:x\"}}}}";
        String badCondArrAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":[]}}}";
        String badItemPredMcrtAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:alloy_upgrade\","
            + "\"conditions\":{\"item\":{\"predicates\":{\"mekanism:full_canteen\":{}}}}}}}";
        String robitSkinAdv = "{\"display\":{\"icon\":{\"id\":\"mekanism:robit\",\"count\":1,"
            + "\"components\":{\"mekanism:robit_skin\":\"mekanism:trans\"}},"
            + "\"title\":{\"translate\":\"t\"},\"description\":{\"translate\":\"d\"}},"
            + "\"criteria\":{\"change_skin\":{\"trigger\":\"mekanism:change_robit_skin\"}}}";
        String fullCanteenAdv = "{\"criteria\":{\"full_canteen\":{\"trigger\":\"minecraft:inventory_changed\","
            + "\"conditions\":{\"items\":[{\"predicates\":{\"mekanism:full_canteen\":{}}}]}}}}";
        String maxedSuitAdv = "{\"criteria\":{\"maxed_gear\":{\"trigger\":\"minecraft:inventory_changed\","
            + "\"conditions\":{\"items\":[{\"predicates\":{\"mekanism:maxed_module_container\":"
            + "{\"item\":\"mekanism:mekasuit_helmet\"}}}]}}}}";
        String compKeyAdv = "{\"criteria\":{\"c\":{\"trigger\":\"minecraft:inventory_changed\","
            + "\"conditions\":{\"items\":[{\"components\":{\"mekanism:energy\":10}}]}}}}";
        String badUpperTrigAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:BadUpper\"}}}";
        String badColonTrigAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:a:b\"}}}";
        String loaderTrigAdv = "{\"criteria\":{\"c\":{\"trigger\":\"neoforge:custom_trigger\"}}}";
        String unregTrigAdv = "{\"criteria\":{\"c\":{\"trigger\":\"mekanism:unregistered\"}}}";
        String nfBiomeMod = "{\"type\":\"neoforge:add_features\",\"biomes\":\"#mekanism:spawn_ores\","
            + "\"features\":\"mekanism:salt\",\"step\":\"underground_ores\"}";
        String mekOreCf = "{\"type\":\"mekanism:ore\",\"config\":{\"ore_type\":{\"type\":\"osmium\",\"index\":1},"
            + "\"targets\":[]}}";
        String mekDisablePf = "{\"feature\":\"mekanism:ore_osmium_middle\",\"placement\":["
            + "{\"type\":\"mekanism:disableable\",\"retro_gen\":false}]}";

        VfsSection vfs = buildVfs(
            entry("data/mekanism/advancement/alloy_upgrading.json", alloyAdv),
            entry("data/mekanism/advancement/teleporter.json", teleporterAdv),
            entry("data/mekanism/advancement/portable_teleporter.json", portableTpAdv),
            entry("data/mekanism/advancement/cfg_tagged.json", taggedCfgAdv),
            entry("data/mekanism/advancement/mcrt_full.json", fullValidMcrtAdv),
            entry("data/mekanism/advancement/mcrt_player_ref.json", playerRefMcrtAdv),
            entry("data/mekanism/advancement/mcrt_player_legacy.json", playerLegacyMcrtAdv),
            entry("data/mekanism/advancement/mcrt_empty_cond.json", emptyCondMcrtAdv),
            entry("data/mekanism/advancement/robit_clean.json", robitCleanAdv),
            entry("data/mekanism/advancement/configuration_copying.json", rawCfgAdv),
            entry("data/mekanism/advancement/laser_death.json", rawDamageAdv),
            entry("data/mekanism/advancement/sps_experiment_creeper.json", rawSpsAdv),
            entry("data/mekanism/advancement/cleaning_gauges.json", rawGaugeAdv),
            entry("data/mekanism/advancement/bad_slot.json", badSlotTypeAdv),
            entry("data/mekanism/advancement/bad_tag.json", badTagTypeAdv),
            entry("data/mekanism/advancement/bad_item.json", badItemTypeAdv),
            entry("data/mekanism/advancement/bad_player_ref.json", badPlayerRefAdv),
            entry("data/mekanism/advancement/bad_cond_arr.json", badCondArrAdv),
            entry("data/mekanism/advancement/bad_item_pred.json", badItemPredMcrtAdv),
            entry("data/mekanism/advancement/robit_aesthetics.json", robitSkinAdv),
            entry("data/mekanism/advancement/full_canteen.json", fullCanteenAdv),
            entry("data/mekanism/advancement/upgraded_mekasuit.json", maxedSuitAdv),
            entry("data/mekanism/advancement/comp_key.json", compKeyAdv),
            entry("data/mekanism/advancement/bad_upper_trig.json", badUpperTrigAdv),
            entry("data/mekanism/advancement/bad_colon_trig.json", badColonTrigAdv),
            entry("data/mekanism/advancement/loader_trig.json", loaderTrigAdv),
            entry("data/mekanism/advancement/unreg_trig.json", unregTrigAdv),
            entry("data/mekanism/neoforge/biome_modifier/salt.json", nfBiomeMod),
            entry("data/mekanism/worldgen/configured_feature/ore_osmium_middle.json", mekOreCf),
            entry("data/mekanism/worldgen/placed_feature/ore_osmium_middle.json", mekDisablePf),
            entry("marrow_layers/1/data/mekanism/advancement/layer_ok.json", alloyAdv),
            entry("marrow_layers/1/data/mekanism/advancement/layer_bad_cond.json", rawDamageAdv)
        );

        // 1. Without MCRT: unregistered triggers clarify missing MCNT MCRT registration, component/predicate
        //    keys are named, portable_teleporter cascades, and NeoForge/custom-codec entries stay rejected.
        VirtualPackV2 vpNoMcrt = new VirtualPackV2(HostAbi.MC_26_4_1);
        vpNoMcrt.mountSlot(0, vfs.vfs, vfs.arena);
        Map<String, String> u0 = vpNoMcrt.unloadedServerData();
        checkEq("criteria.upgrade: unsupported trigger 'mekanism:alloy_upgrade' (not registered in MCNT MCRT)",
            u0.get("data/mekanism/advancement/alloy_upgrading.json"),
            "i984: unregistered trigger notes missing MCNT MCRT");
        checkEq("criteria.c: unsupported trigger 'neoforge:custom_trigger'",
            u0.get("data/mekanism/advancement/loader_trig.json"),
            "i984: loader-namespaced trigger does not suggest MCRT");
        checkEq("parent advancement 'mekanism:teleporter' was not loaded",
            u0.get("data/mekanism/advancement/portable_teleporter.json"),
            "i984: portable_teleporter cascades when teleporter is unloaded");
        checkEq("display.icon.components: uses non-vanilla component key 'mekanism:robit_skin'",
            u0.get("data/mekanism/advancement/robit_aesthetics.json"),
            "i984: display.icon.components names offending key");
        checkEq("criteria.full_canteen: uses non-vanilla component or predicate key 'mekanism:full_canteen'",
            u0.get("data/mekanism/advancement/full_canteen.json"),
            "i984: predicates names mekanism:full_canteen");
        checkEq("criteria.maxed_gear: uses non-vanilla component or predicate key 'mekanism:maxed_module_container'",
            u0.get("data/mekanism/advancement/upgraded_mekasuit.json"),
            "i984: predicates names mekanism:maxed_module_container");
        checkEq("criteria.c: uses non-vanilla component or predicate key 'mekanism:energy'",
            u0.get("data/mekanism/advancement/comp_key.json"),
            "i984: condition components names offending key");
        check(u0.containsKey("data/mekanism/neoforge/biome_modifier/salt.json"),
            "i984: neoforge biome_modifier stays rejected");
        check(u0.containsKey("data/mekanism/worldgen/configured_feature/ore_osmium_middle.json"),
            "i984: mekanism:ore stays rejected");
        check(u0.containsKey("data/mekanism/worldgen/placed_feature/ore_osmium_middle.json"),
            "i984: mekanism:disableable stays rejected");

        // 2. With MCRT (including invalid & loader-namespaced IDs to prove filtering): valid triggers load
        //    and unlock portable_teleporter; unsupported condition fields fail closed instead of dropping filters.
        byte[] mcrtMcnt = buildMcntWithTriggers(
            "mekanism:alloy_upgrade",
            "mekanism:teleport",
            "mekanism:configuration_card",
            "mekanism:damage",
            "mekanism:sps_experiment",
            "mekanism:use_gauge_dropper",
            "mekanism:change_robit_skin",
            "mekanism:BadUpper",
            "mekanism:a:b",
            "neoforge:custom_trigger"
        );
        byte[] mcrtOnlyImg = buildClotImageWithModsAndContent(new String[] { "mekanism" }, mcrtMcnt);

        String mountLog = captureStdout(() -> vpNoMcrt.mountClotImage(1, mcrtOnlyImg, true));
        checkEq("", mountLog, "i984: valid MCRT (with zero TBL_PARTICLE) emits zero warnings");
        Map<String, String> u1 = vpNoMcrt.unloadedServerData();
        for (String ok : new String[] {
            "alloy_upgrading", "teleporter", "portable_teleporter", "cfg_tagged",
            "mcrt_full", "mcrt_player_ref", "mcrt_player_legacy", "mcrt_empty_cond", "robit_clean"
        }) {
            check(vpNoMcrt.getResource(true, "mekanism", "advancement/" + ok + ".json") != null,
                "i984: MCRT accepts " + ok + " (unloaded=" + u1.get("data/mekanism/advancement/" + ok + ".json") + ")");
        }
        String legacyRewritten = new String(
            vpNoMcrt.getResource(true, "mekanism", "advancement/mcrt_player_legacy.json"), StandardCharsets.UTF_8);
        check(legacyRewritten.contains("\"type\":\"minecraft:entity_properties\""),
            "i984: MCRT legacy player condition list is normalized for 26.4.1");
        checkStr(alloyAdv, vpNoMcrt.getExtraDataLayerResource(1, "mekanism", "advancement/layer_ok.json"),
            "i984: layer 1 MCRT advancement accepted");
        check(vpNoMcrt.getExtraDataLayerResource(1, "mekanism", "advancement/layer_bad_cond.json") == null,
            "i984: layer 1 MCRT advancement with unsupported condition field rejected");

        check(u1.get("data/mekanism/advancement/configuration_copying.json")
            .contains("does not support condition field 'copy'"),
            "i984: MCRT rejects copy field: " + u1.get("data/mekanism/advancement/configuration_copying.json"));
        check(u1.get("data/mekanism/advancement/laser_death.json")
            .contains("does not support condition field 'damage'"),
            "i984: MCRT rejects damage field");
        check(u1.get("data/mekanism/advancement/sps_experiment_creeper.json")
            .contains("does not support condition field 'type'"),
            "i984: MCRT rejects type field");
        check(u1.get("data/mekanism/advancement/cleaning_gauges.json")
            .contains("does not support condition field 'action'"),
            "i984: MCRT rejects action field");
        for (String bad : new String[] {
            "bad_slot", "bad_tag", "bad_item", "bad_player_ref", "bad_cond_arr", "bad_item_pred",
            "robit_aesthetics", "full_canteen", "upgraded_mekasuit", "comp_key",
            "bad_upper_trig", "bad_colon_trig", "loader_trig", "unreg_trig"
        }) {
            check(!vpNoMcrt.resourceExists(true, "mekanism", "advancement/" + bad + ".json"),
                "i984: rejects " + bad);
        }
        check(u1.get("data/mekanism/advancement/robit_aesthetics.json").contains("'mekanism:robit_skin'"),
            "i984: robit_aesthetics still rejected for icon component even when trigger is registered");
        check(u1.get("data/mekanism/advancement/bad_item_pred.json").contains("'mekanism:full_canteen'"),
            "i984: MCRT item predicate still rejects non-vanilla predicate key");

        // Unmounting MCRT slot re-rejects teleporter and cascades portable_teleporter again.
        vpNoMcrt.unmountSlot(1);
        check(vpNoMcrt.getResource(true, "mekanism", "advancement/teleporter.json") == null,
            "i984: unmounting MCRT slot rejects teleporter");
        check(vpNoMcrt.getResource(true, "mekanism", "advancement/portable_teleporter.json") == null,
            "i984: unmounting MCRT slot cascades portable_teleporter");

        // 3. mountClotFile, off-heap mountSlot, valid MTAG v1, malformed MCRT warnings (#736), and pre-26.4.1.
        VfsSection miniVfs = buildVfs(entry("data/mekanism/advancement/alloy_upgrading.json", alloyAdv));
        Map<Long, long[]> largeTags = new LinkedHashMap<>();
        Map<Long, String> largeNames = new LinkedHashMap<>();
        for (int t = 0; t < 6; t++) {
            String name = "tagonly:trig_" + t;
            long th = Xxh64.hash(name);
            long[] members = new long[18];
            for (int m = 0; m < members.length; m++) {
                members[m] = Xxh64.hash("minecraft:stone_" + t + "_" + m);
            }
            largeTags.put(th, members);
            largeNames.put(th, name);
        }
        byte[] largeMtag = HostCoreRuntime.encodeMtagV1Named(largeTags, null, null, null, null, largeNames);

        Path tmpDir = Files.createTempDirectory("marrow-vpack-i984-");
        try {
            Path mcrtFile = tmpDir.resolve("mekanism-0.0.7.clot");
            Files.write(mcrtFile, mcrtOnlyImg);
            Path mcrtFullFile = tmpDir.resolve("mekanism-full.clot");
            Files.write(mcrtFullFile, buildClotImageWithMcnt(miniVfs.vfs, miniVfs.count, miniVfs.arena, mcrtMcnt));

            VirtualPackV2 vpFile = new VirtualPackV2(HostAbi.MC_26_4_1);
            vpFile.mountClotFile(0, mcrtFile);
            vpFile.mountSlot(1, miniVfs.vfs, miniVfs.arena);
            checkStr(alloyAdv, vpFile.getResource(true, "mekanism", "advancement/alloy_upgrading.json"),
                "i984: mountClotFile MCNT-only registers MCRT triggers");

            VirtualPackV2 vpFileFull = new VirtualPackV2(HostAbi.MC_26_4_1);
            vpFileFull.mountClotFile(0, mcrtFullFile);
            checkStr(alloyAdv, vpFileFull.getResource(true, "mekanism", "advancement/alloy_upgrading.json"),
                "i984: mountClotFile with VFS registers MCRT triggers");

            byte[] badFlags = buildMcntWithTriggers("mekanism:alloy_upgrade");
            int badFlagsOff = Xxh64.le32(badFlags, McntDefs.MCNT_MCRT_DIR_EXT_OFF);
            Xxh64.putLe32(badFlags, badFlagsOff + McntDefs.MCRT_HEADER_BYTES + 16, 1);
            byte[] badMagic = buildMcntWithTriggers("mekanism:alloy_upgrade");
            int badMagicOff = Xxh64.le32(badMagic, McntDefs.MCNT_MCRT_DIR_EXT_OFF);
            Xxh64.putLe32(badMagic, badMagicOff, 0x44414221);
            Path badFile = tmpDir.resolve("badtrig-0.1.0.clot");
            Files.write(badFile, buildClotImageWithModsAndContent(new String[] { "badtrig" }, badMagic));

            try (java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared()) {
                java.lang.foreign.MemorySegment okSeg = backing.allocate(mcrtMcnt.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    mcrtMcnt, 0, okSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, mcrtMcnt.length);
                java.lang.foreign.MemorySegment vfsSeg = backing.allocate(miniVfs.vfs.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    miniVfs.vfs, 0, vfsSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, miniVfs.vfs.length);
                java.lang.foreign.MemorySegment arenaSeg = backing.allocate(miniVfs.arena.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    miniVfs.arena, 0, arenaSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, miniVfs.arena.length);
                java.lang.foreign.MemorySegment badSeg = backing.allocate(badFlags.length, 64L);
                java.lang.foreign.MemorySegment.copy(
                    badFlags, 0, badSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, badFlags.length);
                OffHeapRegion okReg = FfmNativeBackend.wrapReadOnly(okSeg.address(), mcrtMcnt.length, backing);
                OffHeapRegion vfsReg = FfmNativeBackend.wrapReadOnly(vfsSeg.address(), miniVfs.vfs.length, backing);
                OffHeapRegion arenaReg = FfmNativeBackend.wrapReadOnly(arenaSeg.address(), miniVfs.arena.length, backing);
                OffHeapRegion badReg = FfmNativeBackend.wrapReadOnly(badSeg.address(), badFlags.length, backing);

                VirtualPackV2 vpOff = new VirtualPackV2(HostAbi.MC_26_4_1);
                String mtagLog = captureStdout(() -> {
                    vpOff.mountClotImage(0, buildClotImageWithModsAndContent(new String[] { "tagonly" }, largeMtag), true);
                    vpOff.mountSlot(1, vfsReg, arenaReg, okReg, null, mcrtFile);
                });
                checkEq("", mtagLog, "i984: MTAG v1 + off-heap MCRT emit zero warnings");
                checkStr(alloyAdv, vpOff.getResource(true, "mekanism", "advancement/alloy_upgrading.json"),
                    "i984: off-heap mountSlot with VFS registers MCRT triggers");
                vpOff.close();

                VirtualPackV2 vpBad = new VirtualPackV2(HostAbi.MC_26_4_1);
                String badLog = captureStdout(() -> {
                    vpBad.mountClotImage(
                        2, buildClotImageWithModsAndContent(new String[] { "alpha", "beta" }, badFlags), true);
                    vpBad.mountClotFile(4, badFile);
                    vpBad.mountSlot(6, null, null, badReg, null, badFile);
                    vpBad.mountSlot(8, miniVfs.vfs, miniVfs.arena);
                });
                check(badLog.contains("ignoring malformed MCNT criterion trigger table (slot 2, mods [alpha, beta]):"),
                    "i984: malformed MCRT image warning names slot and mods: " + badLog);
                check(badLog.contains("ignoring malformed MCNT criterion trigger table (slot 4, mod badtrig, badtrig-0.1.0.clot):"),
                    "i984: malformed MCRT file warning names slot, mod, and file: " + badLog);
                check(badLog.contains("ignoring malformed MCNT criterion trigger table (slot 6, mod badtrig, badtrig-0.1.0.clot):"),
                    "i984: malformed MCRT off-heap warning names slot, mod, and file: " + badLog);
                check(!badLog.contains(tmpDir.toString()),
                    "i984: malformed MCRT warning omits parent path: " + badLog);
                check(vpBad.getResource(true, "mekanism", "advancement/alloy_upgrading.json") == null,
                    "i984: malformed MCRT fails closed");
                vpBad.close();
            }

            for (int oldVer : new int[] { HostAbi.MC_1_21_1, HostAbi.MC_26_1_2 }) {
                VirtualPackV2 vpOld = new VirtualPackV2(oldVer);
                vpOld.mountClotImage(0, mcrtOnlyImg, true);
                vpOld.mountSlot(1, miniVfs.vfs, miniVfs.arena);
                check(vpOld.getResource(true, "mekanism", "advancement/alloy_upgrading.json") == null,
                    "i984: pre-26.4.1 (" + oldVer + ") rejects MCRT trigger");
                checkEq("criteria.upgrade: unsupported trigger 'mekanism:alloy_upgrade'",
                    vpOld.unloadedServerData().get("data/mekanism/advancement/alloy_upgrading.json"),
                    "i984: pre-26.4.1 (" + oldVer + ") keeps plain unsupported trigger reason");
            }
        } finally {
            deleteTreeQuiet(tmpDir);
        }
    }

    private static byte[] buildMcntWithTriggers(String... triggerIds) {
        String[] sorted = triggerIds.clone();
        Arrays.sort(sorted, (a, b) -> Long.compareUnsigned(Xxh64.hash(a), Xxh64.hash(b)));
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[sorted.length];
        int[] lens = new int[sorted.length];
        for (int i = 0; i < sorted.length; i++) {
            byte[] b = sorted[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = McntDefs.MCNT_HEADER_AND_DIR_BYTES;
        int mcrtOff = (poolOff + poolBytes.length + 7) & ~7;
        int total = mcrtOff + McntDefs.MCRT_HEADER_BYTES + sorted.length * McntDefs.STRIDE_CRITERION_TRIGGER;
        byte[] mcnt = new byte[total];
        Xxh64.putLe32(mcnt, 0, McntDefs.MCNT_MAGIC);
        Xxh64.putLe32(mcnt, 4, McntDefs.MCNT_VERSION);
        Xxh64.putLe32(mcnt, 8, McntDefs.MCNT_FLAG_CRITERION_TRIGGERS);
        Xxh64.putLe32(mcnt, 12, McntDefs.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(mcnt, 16, total);
        Xxh64.putLe32(mcnt, 24, poolOff);
        Xxh64.putLe32(mcnt, 28, poolBytes.length);
        int blkDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, blkDir + 8, McntDefs.STRIDE_BLOCK);
        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(mcnt, itemDir + 8, ItemDef88.STRIDE);
        Xxh64.putLe32(mcnt, McntDefs.MCNT_MCRT_DIR_EXT_OFF, mcrtOff);
        System.arraycopy(poolBytes, 0, mcnt, poolOff, poolBytes.length);
        Xxh64.putLe32(mcnt, mcrtOff, McntDefs.MCRT_MAGIC);
        Xxh64.putLe32(mcnt, mcrtOff + 4, sorted.length);
        Xxh64.putLe32(mcnt, mcrtOff + 8, McntDefs.STRIDE_CRITERION_TRIGGER);
        Xxh64.putLe32(mcnt, mcrtOff + 12, McntDefs.MCRT_VERSION);
        for (int i = 0; i < sorted.length; i++) {
            int rec = mcrtOff + McntDefs.MCRT_HEADER_BYTES + i * McntDefs.STRIDE_CRITERION_TRIGGER;
            HostCoreRuntime.putLe64(mcnt, rec, Xxh64.hash(sorted[i]));
            Xxh64.putLe32(mcnt, rec + 8, offs[i]);
            Xxh64.putLe32(mcnt, rec + 12, lens[i]);
        }
        return mcnt;
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static String captureStdout(ThrowingRunnable action) throws Exception {
        java.io.PrintStream prevOut = System.out;
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        java.io.PrintStream capOut = new java.io.PrintStream(cap, true, StandardCharsets.UTF_8);
        System.setOut(capOut);
        try {
            action.run();
        } finally {
            System.setOut(prevOut);
            capOut.flush();
        }
        return new String(cap.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] buildClotImageWithModsAndContent(String[] modIds, byte[] contentDefs) {
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        byte[] modTable = new byte[modIds.length * 32];
        for (int i = 0; i < modIds.length; i++) {
            byte[] idBytes = modIds[i].getBytes(StandardCharsets.UTF_8);
            int base = i * 32;
            Xxh64.putLe32(modTable, base, arenaOut.size());
            modTable[base + 4] = (byte) (idBytes.length & 0xFF);
            modTable[base + 5] = (byte) ((idBytes.length >>> 8) & 0xFF);
            arenaOut.write(idBytes, 0, idBytes.length);
        }
        byte[] arena = arenaOut.toByteArray();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES], 0, HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES);
        int[] offGran = new int[16];
        int[] elems = new int[16];
        long[] lens = new long[16];
        if (modTable.length > 0) {
            pad64(out);
            offGran[0] = out.size() >>> 6;
            elems[0] = modIds.length;
            lens[0] = modTable.length;
            out.write(modTable, 0, modTable.length);
        }
        if (arena.length > 0) {
            pad64(out);
            offGran[VirtualPackV2.SECT_DATA_ARENA] = out.size() >>> 6;
            elems[VirtualPackV2.SECT_DATA_ARENA] = arena.length;
            lens[VirtualPackV2.SECT_DATA_ARENA] = arena.length;
            out.write(arena, 0, arena.length);
        }
        pad64(out);
        offGran[HostCoreRuntime.SECT_CONTENT_DEFS] = out.size() >>> 6;
        elems[HostCoreRuntime.SECT_CONTENT_DEFS] = 1;
        lens[HostCoreRuntime.SECT_CONTENT_DEFS] = contentDefs.length;
        out.write(contentDefs, 0, contentDefs.length);
        pad64(out);

        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.SECT_CONTENT_DEFS + 1);
        for (int i = 0; i < 16; i++) {
            int base = HostCoreRuntime.CLOT_HEADER_BYTES + i * 16;
            Xxh64.putLe32(img, base, offGran[i]);
            Xxh64.putLe32(img, base + 4, elems[i]);
            HostCoreRuntime.putLe64(img, base + 8, lens[i]);
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static void expectIae(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            checksPassed++;
            return;
        }
        throw new AssertionError("FAIL: expected IllegalArgumentException for " + msg);
    }

    private static void expectIse(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalStateException expected) {
            checksPassed++;
            return;
        }
        throw new AssertionError("FAIL: expected IllegalStateException for " + msg);
    }
}
