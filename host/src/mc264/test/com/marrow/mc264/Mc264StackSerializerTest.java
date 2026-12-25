package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.ComponentInternBridge.EnchantmentEntry;
import com.marrow.hostcore.DualSpscRing;
import com.marrow.hostcore.EntityExtrasCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.JavaNbtMutf8;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.network.Filterable;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.Consumables;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.component.Weapon;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.enchantment.Enchantable;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for {@link Mc264StackSerializer},
 * {@link Mc264ItemProps}, and {@link Mc264Adapter} inventory/drop item-safety paths.
 *
 * <p>Skips cleanly when {@code MARROW_MC264_CP} is a compile-only classpath without Minecraft's
 * runtime dependencies (such as {@code slf4j} and {@code com.mojang.logging}). Pass the full
 * runtime library classpath via {@code MARROW_MC264_RUNTIME_CP} to execute {@link Bootstrap}.
 */
public final class Mc264StackSerializerTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private Mc264StackSerializerTest() {
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264StackSerializerTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println(
                "[Mc264StackSerializerTest] SKIPPED: compile-only MARROW_MC264_CP (set MARROW_MC264_RUNTIME_CP for Bootstrap)"
            );
            return;
        }
        int passed = Runner.runAll();
        System.out.println("[Mc264StackSerializerTest] PASS (" + passed + " checks)");
    }

    /** Isolated holder so {@code main} can skip before verifying/initializing Minecraft classes. */
    private static final class Runner {
        private static int checks;

        private Runner() {
        }

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        private static void checkEq(Object expected, Object actual, String msg) {
            checks++;
            if (!java.util.Objects.equals(expected, actual)) {
                throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
            }
        }

        private static void checkNear(double expected, double actual, String msg) {
            checks++;
            if (Math.abs(expected - actual) > 1.0e-4d) {
                throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
            }
        }

        static int runAll() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            // Apply vanilla delayed item component initializers if not already bound by Bootstrap.
            HolderLookup.Provider reloadableLookup = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> pending
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadableLookup)) {
                pending.apply();
            }

            Map<Long, Item> byHash = new HashMap<>();
            for (Item item : BuiltInRegistries.ITEM) {
                Identifier key = BuiltInRegistries.ITEM.getKey(item);
                if (key != null) {
                    byHash.put(Xxh64.hash(key.toString()), item);
                }
            }

            testSerializerRoundTrips(worldLookup, byHash);
            testSerializerFailClosed(worldLookup, byHash);
            testItemProperties(reloadableLookup);
            testItemDetailsGlint(worldLookup);
            testAdapterLifecycleMirrorDropsAndMaxStack();
            testRefusedMountIsNotUnhandled();
            testIssue786EntitySyncRemovedIsNoOp();
            testIssue489PlayerSlotChurnAndMirrorOwnership();
            testItemTooltipsStaticAndDynamic();
            testEntityArmorTrackingAndOwnership();
            testIssue549FilteredPortSlots();
            testIssue681ServerStateItemComponents(worldLookup);
            return checks;
        }

        private static long hashOf(Item item) {
            return Xxh64.hash(BuiltInRegistries.ITEM.getKey(item).toString());
        }

        private static ItemStack saveReloadViaCodec(ItemStack stack, HolderLookup.Provider lookup) {
            RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, lookup);
            DataResult<Tag> enc = ItemStack.CODEC.encodeStart(ops, stack);
            Tag tag = enc.result().orElseThrow(() -> new AssertionError("ItemStack.CODEC encode failed: " + enc));
            DataResult<ItemStack> dec = ItemStack.CODEC.parse(ops, tag);
            return dec.result().orElseThrow(() -> new AssertionError("ItemStack.CODEC parse failed: " + dec));
        }

        private static void testSerializerRoundTrips(HolderLookup.Provider lookup, Map<Long, Item> byHash)
            throws Exception {
            HostDiagRing diag = new HostDiagRing(128, 0L);
            ComponentInternBridge bridge = new ComponentInternBridge();
            Mc264StackSerializer ser = new Mc264StackSerializer(() -> lookup, byHash::get, diag);

            // 1. Null, empty, and unpatched stacks map to META_ID_EMPTY.
            checkEq(ComponentInternBridge.META_ID_EMPTY, bridge.internStack(null, ser), "null -> EMPTY");
            checkEq(ComponentInternBridge.META_ID_EMPTY, bridge.internStack(ItemStack.EMPTY, ser), "EMPTY -> EMPTY");
            ItemStack freshPick = new ItemStack(Items.DIAMOND_PICKAXE);
            check(freshPick.getComponentsPatch().isEmpty(), "fresh pickaxe patch is empty");
            checkEq(ComponentInternBridge.META_ID_EMPTY, bridge.internStack(freshPick, ser), "unpatched -> EMPTY");
            check(Arrays.equals(ComponentInternBridge.emptyPatchBytes(), ser.encodeComponents(freshPick)),
                "unpatched encodes to canonical 12-byte empty MCP1");
            checkEq(DataComponentPatch.EMPTY, ser.decodePatch(ComponentInternBridge.emptyPatchBytes()),
                "empty MCP1 decodes to DataComponentPatch.EMPTY");

            // 2. Damaged pickaxe (1 damage and 1234 damage) matches KEY_DAMAGE i32 LE and round-trips.
            long pickHash = hashOf(Items.DIAMOND_PICKAXE);
            for (int dmg : new int[] { 1, 1234 }) {
                ItemStack pick = new ItemStack(Items.DIAMOND_PICKAXE);
                pick.setDamageValue(dmg);
                byte[] mcp1 = ser.encodeComponents(pick);
                List<ComponentEntry> entries = ComponentInternBridge.decodePatch(mcp1, 0, mcp1.length);
                check(entries != null && entries.size() == 1, "damaged pickaxe single MCP1 entry");
                checkEq(ComponentInternBridge.KEY_DAMAGE, entries.get(0).keyId(), "KEY_DAMAGE key");
                checkEq(dmg, ComponentInternBridge.decodeI32Payload(entries.get(0).payload()), "KEY_DAMAGE value");
                int mid = bridge.internStack(pick, ser);
                check(ComponentInternBridge.isJvmMetaId(mid), "damaged pickaxe gets JVM metaId");
                ItemStack out = bridge.decodeStack(pickHash, 1, mid, ser);
                check(out != null && out.getDamageValue() == dmg, "damaged pickaxe damage preserved=" + dmg);
                check(ItemStack.isSameItemSameComponents(pick, out), "damaged pickaxe exact components");
                ItemStack reloaded = saveReloadViaCodec(out, lookup);
                checkEq(mid, bridge.internStack(reloaded, ser), "damaged pickaxe survives save/reload with same metaId");
            }

            // 3. Plain custom name encodes as raw UTF-8 (matching Blood mod contract).
            ItemStack named = new ItemStack(Items.DIAMOND_PICKAXE);
            named.set(DataComponents.CUSTOM_NAME, Component.literal("MyDisk"));
            byte[] namedMcp1 = ser.encodeComponents(named);
            List<ComponentEntry> namedEntries = ComponentInternBridge.decodePatch(namedMcp1, 0, namedMcp1.length);
            check(namedEntries != null && namedEntries.size() == 1, "plain custom name single entry");
            check(Arrays.equals("MyDisk".getBytes(StandardCharsets.UTF_8), namedEntries.get(0).payload()),
                "plain custom name stored as raw UTF-8");
            int namedMid = bridge.internStack(named, ser);
            ItemStack namedOut = bridge.decodeStack(pickHash, 1, namedMid, ser);
            check(namedOut != null && ItemStack.isSameItemSameComponents(named, namedOut),
                "plain custom name round-trips");

            // 4. Styled custom name and plain + styled lore round-trip losslessly.
            ItemStack styled = new ItemStack(Items.DIAMOND_SWORD);
            styled.set(DataComponents.CUSTOM_NAME,
                Component.literal("Excalibur").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
            styled.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Plain line"),
                Component.literal("Glowing").withStyle(ChatFormatting.AQUA)
            )));
            int styledMid = bridge.internStack(styled, ser);
            ItemStack styledOut = bridge.decodeStack(hashOf(Items.DIAMOND_SWORD), 1, styledMid, ser);
            check(styledOut != null && ItemStack.isSameItemSameComponents(styled, styledOut),
                "styled name + mixed lore round-trips");

            ItemStack plainLore = new ItemStack(Items.PAPER);
            plainLore.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Line 1"),
                Component.literal("Line 2")
            )));
            byte[] loreMcp1 = ser.encodeComponents(plainLore);
            List<ComponentEntry> loreEntries = ComponentInternBridge.decodePatch(loreMcp1, 0, loreMcp1.length);
            checkEq(List.of("Line 1", "Line 2"),
                ComponentInternBridge.decodeLorePayload(loreEntries.get(0).payload()),
                "plain lore uses canonical encodeLorePayload");
            ItemStack plainLoreOut = bridge.decodeStack(hashOf(Items.PAPER), 3, bridge.internStack(plainLore, ser), ser);
            check(plainLoreOut != null && plainLoreOut.getCount() == 3
                && ItemStack.isSameItemSameComponents(plainLore, plainLoreOut), "plain lore round-trips");

            // 5. Enchantments (datapack registry) round-trip via encodeEnchantmentsPayload.
            Holder<Enchantment> eff = lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.EFFICIENCY);
            Holder<Enchantment> unb = lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING);
            ItemStack enchPick = new ItemStack(Items.DIAMOND_PICKAXE);
            enchPick.setDamageValue(42);
            enchPick.enchant(eff, 5);
            enchPick.enchant(unb, 3);
            int enchMid = bridge.internStack(enchPick, ser);
            check(ComponentInternBridge.isJvmMetaId(enchMid), "enchanted pickaxe interned");
            ItemStack enchOut = bridge.decodeStack(pickHash, 1, enchMid, ser);
            check(enchOut != null && ItemStack.isSameItemSameComponents(enchPick, enchOut),
                "enchanted + damaged pickaxe round-trips");
            checkEq(enchMid, bridge.internStack(saveReloadViaCodec(enchOut, lookup), ser),
                "enchanted pickaxe keeps metaId across save/reload");

            // 6. Unbreakable, dyed leather, potion, shulker box container, and removal tombstone.
            ItemStack tunic = new ItemStack(Items.LEATHER_CHESTPLATE);
            tunic.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
            tunic.set(DataComponents.DYED_COLOR, new DyedItemColor(0x336699));
            ItemStack tunicOut = bridge.decodeStack(
                hashOf(Items.LEATHER_CHESTPLATE), 1, bridge.internStack(tunic, ser), ser);
            check(tunicOut != null && ItemStack.isSameItemSameComponents(tunic, tunicOut),
                "unbreakable + dyed leather round-trips");

            ItemStack potion = PotionContents.createItemStack(Items.POTION, Potions.HEALING);
            ItemStack potionOut = bridge.decodeStack(
                hashOf(Items.POTION), 1, bridge.internStack(potion, ser), ser);
            check(potionOut != null && ItemStack.isSameItemSameComponents(potion, potionOut),
                "potion contents round-trips");

            ItemStack shulker = new ItemStack(Items.SHULKER_BOX);
            shulker.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(enchPick, named, potion)));
            int shulkerMid = bridge.internStack(shulker, ser);
            ItemStack shulkerOut = bridge.decodeStack(hashOf(Items.SHULKER_BOX), 1, shulkerMid, ser);
            check(shulkerOut != null && ItemStack.isSameItemSameComponents(shulker, shulkerOut),
                "shulker box container round-trips");

            ItemStack book = new ItemStack(Items.WRITTEN_BOOK);
            book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(
                Filterable.passThrough("Field Notes"),
                "Marrow",
                1,
                List.of(
                    Filterable.passThrough(Component.literal("Page one")),
                    Filterable.passThrough(Component.literal("Page two").withStyle(ChatFormatting.DARK_GREEN))
                ),
                true
            ));
            int bookMid = bridge.internStack(book, ser);
            ItemStack bookOut = bridge.decodeStack(hashOf(Items.WRITTEN_BOOK), 1, bookMid, ser);
            check(bookOut != null && ItemStack.isSameItemSameComponents(book, bookOut),
                "written book content round-trips");
            checkEq(bookMid, bridge.internStack(saveReloadViaCodec(bookOut, lookup), ser),
                "written book keeps metaId across save/reload");

            ItemStack stripped = new ItemStack(Items.DIAMOND_PICKAXE);
            stripped.remove(DataComponents.ENCHANTABLE);
            check(!stripped.getComponentsPatch().isEmpty(), "removal creates non-empty patch");
            int strippedMid = bridge.internStack(stripped, ser);
            ItemStack strippedOut = bridge.decodeStack(pickHash, 1, strippedMid, ser);
            check(strippedOut != null && !strippedOut.has(DataComponents.ENCHANTABLE)
                && ItemStack.isSameItemSameComponents(stripped, strippedOut),
                "component removal tombstone round-trips");

            // 7. Null registryAccessSupplier falls back to BuiltInRegistries without crashing.
            Mc264StackSerializer fallbackSer = new Mc264StackSerializer(() -> null, byHash::get, diag);
            ItemStack dmgOnly = new ItemStack(Items.IRON_PICKAXE);
            dmgOnly.setDamageValue(7);
            byte[] fbBytes = fallbackSer.encodeComponents(dmgOnly);
            ItemStack fbOut = fallbackSer.decodeStack(hashOf(Items.IRON_PICKAXE), 1, 1, fbBytes);
            check(fbOut != null && fbOut.getDamageValue() == 7, "null registry supplier fallback works");

            // 8. Pre-wrapped mod MCP1 (marrow_mcp1 and legacy marrow_mek_mcp1) preserves exact Blood metaId!
            byte[] innerMod = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present("mekanism:energy_cube", new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }),
                ComponentEntry.present(ComponentInternBridge.KEY_ENERGY, new byte[] { 4, 16, 0, 0, 0, 0, 0, 0, 0 })
            ));
            for (String wrapperKey : new String[] { "marrow_mcp1", "marrow_mek_mcp1" }) {
                JavaNbtMutf8.CompoundTag jct = new JavaNbtMutf8.CompoundTag();
                jct.putByteArray(wrapperKey, innerMod);
                byte[] cdNbt = JavaNbtMutf8.writeNamedCompoundCanonical(jct);
                byte[] wireMcp1 = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, cdNbt),
                    ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME,
                        "Charged Cube".getBytes(StandardCharsets.UTF_8))
                ));
                int bloodId = "marrow_mcp1".equals(wrapperKey) ? 0x8000_0042 : 0x8000_0043;
                check(bridge.insertWithId(bloodId, wireMcp1, 0, wireMcp1.length), "insert Blood metaId " + wrapperKey);
                ItemStack cube = bridge.decodeStack(hashOf(Items.CHEST), 1, bloodId, ser);
                check(cube != null && !cube.isEmpty(), "decode pre-wrapped " + wrapperKey);
                CustomData cd = cube.get(DataComponents.CUSTOM_DATA);
                check(cd != null && cd.copyTag().contains(wrapperKey), "CustomData holds " + wrapperKey);
                check(!cd.copyTag().contains(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG),
                    "pre-wrapped " + wrapperKey + " does not add marrow:mcp1");
                ItemStack cubeReloaded = saveReloadViaCodec(cube, lookup);
                check(Arrays.equals(wireMcp1, ser.encodeComponents(cubeReloaded)),
                    "pre-wrapped " + wrapperKey + " encodes byte-for-byte identically");
                checkEq(bloodId, bridge.internStack(cubeReloaded, ser),
                    "pre-wrapped " + wrapperKey + " preserves exact Blood metaId");
            }

            // 9. Raw unwrapped mod MCP1 stored under CustomData "marrow:mcp1" and preserves exact Blood metaId.
            byte[] rawModMcp1 = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present("enderio:capacitor_bank", new byte[] { 9, 8, 7, 6 }),
                ComponentEntry.present(ComponentInternBridge.KEY_ENERGY, new byte[] { 4, 99, 0, 0, 0, 0, 0, 0, 0 })
            ));
            int rawBloodId = 0x8000_0077;
            check(bridge.insertWithId(rawBloodId, rawModMcp1, 0, rawModMcp1.length), "insert raw Blood metaId");
            ItemStack cap = bridge.decodeStack(hashOf(Items.IRON_BLOCK), 1, rawBloodId, ser);
            check(cap != null && cap.get(DataComponents.CUSTOM_DATA).copyTag()
                .contains(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG), "raw MCP1 stored in marrow:mcp1");
            ItemStack capReloaded = saveReloadViaCodec(cap, lookup);
            check(Arrays.equals(rawModMcp1, ser.encodeComponents(capReloaded)),
                "raw MCP1 round-trips byte-for-byte");
            checkEq(rawBloodId, bridge.internStack(capReloaded, ser), "raw MCP1 preserves exact Blood metaId");

            // 10. Combined vanilla + raw MCP1 + sibling custom_data (and explicit empty custom_data).
            JavaNbtMutf8.CompoundTag sibling = new JavaNbtMutf8.CompoundTag();
            sibling.putString("probe", "keep-me");
            byte[] comboMcp1 = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(15)),
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME,
                    "Hybrid".getBytes(StandardCharsets.UTF_8)),
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA,
                    JavaNbtMutf8.writeNamedCompoundCanonical(sibling)),
                ComponentEntry.present("laserio:card_cfg", new byte[] { 0x11, 0x22, 0x33 })
            ));
            int comboId = 0x8000_0088;
            check(bridge.insertWithId(comboId, comboMcp1, 0, comboMcp1.length), "insert combo Blood metaId");
            ItemStack combo = bridge.decodeStack(pickHash, 1, comboId, ser);
            check(combo != null && combo.getDamageValue() == 15, "combo keeps damage");
            check(Arrays.equals(comboMcp1, ser.encodeComponents(saveReloadViaCodec(combo, lookup))),
                "combo vanilla + raw MCP1 + sibling custom_data round-trips byte-for-byte");

            byte[] emptyCdCombo = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, new byte[] { 0x0A, 0, 0, 0 }),
                ComponentEntry.present("marrow:rs_storage_disk", new byte[] { 0x55 })
            ));
            ItemStack emptyCdStack = ser.decodeStack(Items.PAPER, 1, 0x8000_0089, emptyCdCombo);
            check(emptyCdStack != null && Arrays.equals(emptyCdCombo, ser.encodeComponents(emptyCdStack)),
                "explicit empty custom_data + raw MCP1 stays distinct and round-trips");

            // 11. Non-NBT minecraft:block_entity_data wraps and round-trips byte-for-byte.
            byte[] rawBe = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_BLOCK_ENTITY_DATA, new byte[] { 0x01, 0x02, 0x03 })
            ));
            ItemStack rawBeStack = ser.decodeStack(Items.CHEST, 1, 0x8000_0090, rawBe);
            check(rawBeStack != null && Arrays.equals(rawBe, ser.encodeComponents(rawBeStack)),
                "non-NBT block_entity_data round-trips");

            // 12. Deterministic canonical NBT key ordering regardless of insertion order.
            CompoundTag a = new CompoundTag();
            a.putString("zeta", "1");
            a.putString("alpha", "2");
            a.putString("mid", "3");
            CompoundTag b = new CompoundTag();
            b.putString("alpha", "2");
            b.putString("mid", "3");
            b.putString("zeta", "1");
            ItemStack sa = new ItemStack(Items.STICK);
            sa.set(DataComponents.CUSTOM_DATA, CustomData.of(a));
            ItemStack sb = new ItemStack(Items.STICK);
            sb.set(DataComponents.CUSTOM_DATA, CustomData.of(b));
            check(Arrays.equals(ser.encodeComponents(sa), ser.encodeComponents(sb)),
                "canonical encoding is independent of CompoundTag insertion order");
            checkEq(bridge.internStack(sa, ser), bridge.internStack(sb, ser),
                "identical custom_data gets identical metaId");
        }

        private static void testSerializerFailClosed(HolderLookup.Provider lookup, Map<Long, Item> byHash)
            throws Exception {
            HostDiagRing diag = new HostDiagRing(128, 0L);
            Mc264StackSerializer ser = new Mc264StackSerializer(() -> lookup, byHash::get, diag);

            // Oversized payload throws IllegalArgumentException (never returns null / META_ID_EMPTY).
            CompoundTag huge = new CompoundTag();
            huge.putByteArray("blob", new byte[ComponentInternBridge.MAX_PATCH_BYTES + 16]);
            ItemStack hugeStack = new ItemStack(Items.PAPER);
            hugeStack.set(DataComponents.CUSTOM_DATA, CustomData.of(huge));
            boolean threw = false;
            try {
                ser.encodeComponents(hugeStack);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check(threw, "oversized stack throws IllegalArgumentException on encode");

            // Oversized and malformed MCP1 rejected on decode.
            check(ser.decodePatch(new byte[ComponentInternBridge.MAX_PATCH_BYTES + 1]) == null,
                "oversized MCP1 rejected on decode");
            check(ser.decodePatch(null) == null, "null MCP1 rejected on decode");
            check(ser.decodePatch(new byte[] { 1, 2, 3, 4 }) == null, "garbage MCP1 rejected on decode");

            // Enchantment decode fails closed when only BuiltInRegistries (no ENCHANTMENT registry) is available.
            Mc264StackSerializer builtInOnly = new Mc264StackSerializer(
                () -> RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY), byHash::get, diag);
            byte[] enchPatch = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                    ComponentInternBridge.encodeEnchantmentsPayload(List.of(
                        EnchantmentEntry.named("minecraft:efficiency", 5))))
            ));
            check(builtInOnly.decodeStack(Items.DIAMOND_PICKAXE, 1, 99, enchPatch) == null,
                "missing enchantment registry fails closed instead of stripping");

            // Legacy numeric enchantment ID rejected on 26.4.1.
            byte[] numEnchPatch = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                    ComponentInternBridge.encodeEnchantmentsPayload(List.of(
                        EnchantmentEntry.numeric(32, 5))))
            ));
            check(ser.decodePatch(numEnchPatch) == null, "numeric enchantment ID rejected");

            // Smuggled reserved marrow:mcp1 inside minecraft:custom_data rejected on decode.
            JavaNbtMutf8.CompoundTag smuggle = new JavaNbtMutf8.CompoundTag();
            smuggle.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, new byte[] { 1 });
            byte[] smugglePatch = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA,
                    JavaNbtMutf8.writeNamedCompoundCanonical(smuggle))
            ));
            check(ser.decodePatch(smugglePatch) == null, "smuggled marrow:mcp1 rejected on decode");

            // Smuggled vanilla key inside marrow:mcp1 rejected on encode.
            byte[] vanillaInner = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(5))
            ));
            CompoundTag badCd = new CompoundTag();
            badCd.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, vanillaInner);
            ItemStack badStack = new ItemStack(Items.DIAMOND_PICKAXE);
            badStack.set(DataComponents.CUSTOM_DATA, CustomData.of(badCd));
            boolean smuggleThrew = false;
            try {
                ser.encodeComponents(badStack);
            } catch (IllegalArgumentException expected) {
                smuggleThrew = true;
            }
            check(smuggleThrew, "smuggled vanilla key inside marrow:mcp1 rejected on encode");

            // !minecraft:custom_data combined with unwrapped mod entry rejected.
            byte[] conflict = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.removed(ComponentInternBridge.KEY_CUSTOM_DATA),
                ComponentEntry.present("marrow:energy", new byte[] { 4, 1, 0, 0, 0, 0, 0, 0, 0 })
            ));
            check(ser.decodePatch(conflict) == null, "removed custom_data + raw mod entry rejected");

            // UNBREAKABLE = false rejected.
            byte[] unbFalse = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_UNBREAKABLE,
                    ComponentInternBridge.encodeBoolPayload(false))
            ));
            check(ser.decodePatch(unbFalse) == null, "unbreakable=false rejected");

            // Trailing bytes after NBT compound rejected.
            byte[] trailing = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, new byte[] { 0x0A, 0, 0, 0, 0x7F })
            ));
            check(ser.decodePatch(trailing) == null, "trailing NBT byte rejected");

            // Invalid stack invariant (max_damage on stackable item with max_stack_size=64) rejected.
            byte[] badMaxDmg = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_MAX_DAMAGE,
                    ComponentInternBridge.encodeI32Payload(100))
            ));
            check(ser.decodeStack(Items.STONE, 1, 100, badMaxDmg) == null,
                "max_damage on stackable stone rejected by validateStrict");

            // Negative-length NBT arrays (ByteArray=7, IntArray=11, LongArray=12) return null, never throw.
            for (byte arrayTagId : new byte[] { Tag.TAG_BYTE_ARRAY, Tag.TAG_INT_ARRAY, Tag.TAG_LONG_ARRAY }) {
                byte[] negCompound = new byte[] {
                    Tag.TAG_COMPOUND, 0, 0,
                    arrayTagId, 0, 1, 'a',
                    (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                    Tag.TAG_END
                };
                byte[] negCdPatch = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, negCompound)
                ));
                check(ser.decodePatch(negCdPatch) == null,
                    "negative-length array tag=" + arrayTagId + " rejected in named compound");

                byte[] negAny = new byte[] {
                    0x00, arrayTagId, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF
                };
                byte[] negAnyPatch = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME, negAny)
                ));
                check(ser.decodePatch(negAnyPatch) == null,
                    "negative-length array tag=" + arrayTagId + " rejected in readAnyTag");
            }

            // Strings > 65,535 MUTF-8 bytes fail closed (never silently truncated to "").
            for (String longStr : new String[] { "x".repeat(65_536), "\u20AC".repeat(22_000) }) {
                CompoundTag longTag = new CompoundTag();
                longTag.putString("s", longStr);
                ItemStack longStack = new ItemStack(Items.PAPER);
                longStack.set(DataComponents.CUSTOM_DATA, CustomData.of(longTag));
                boolean longThrew = false;
                try {
                    ser.encodeComponents(longStack);
                } catch (IllegalArgumentException expected) {
                    longThrew = true;
                }
                check(longThrew, "string > 65535 MUTF-8 bytes (chars=" + longStr.length() + ") throws on encode");
            }

            // encodeComponents / decodeStack validateStrict symmetry (broken items, MAX_DAMAGE on stackable).
            for (int badDmg : new int[] { 59, 100 }) {
                ItemStack brokenWood = new ItemStack(Items.WOODEN_PICKAXE);
                brokenWood.setDamageValue(badDmg);
                boolean brokenThrew = false;
                try {
                    ser.encodeComponents(brokenWood);
                } catch (IllegalArgumentException expected) {
                    brokenThrew = true;
                }
                check(brokenThrew, "broken wooden pickaxe damage=" + badDmg + " rejected on encode");
            }
            ItemStack dmgStone = new ItemStack(Items.STONE);
            dmgStone.set(DataComponents.MAX_DAMAGE, 100);
            boolean stoneThrew = false;
            try {
                ser.encodeComponents(dmgStone);
            } catch (IllegalArgumentException expected) {
                stoneThrew = true;
            }
            check(stoneThrew, "MAX_DAMAGE on stackable stone rejected on encode");

            // Over-count stack with valid components passes count-1 encode validation.
            ItemStack overNamedPearl = new ItemStack(Items.ENDER_PEARL, 20);
            overNamedPearl.set(DataComponents.CUSTOM_NAME, Component.literal("Shiny"));
            byte[] overPearlMcp1 = ser.encodeComponents(overNamedPearl);
            check(overPearlMcp1.length > ComponentInternBridge.PATCH_HEADER_BYTES,
                "count-1 validateStrict allows encoding valid components on count=20 pearl");

            // Shared NbtAccounter across decodePatch: each 50,000-empty-compound list is ~50 KiB on
            // the wire and ~2.4 MiB accounted (fits under 4 MiB alone; two together exceed 4 MiB).
            int emptyCount = 50_000;
            byte[] heavyCompound = new byte[3 + 1 + 2 + 1 + 1 + 4 + emptyCount + 1];
            ByteBuffer hcb = ByteBuffer.wrap(heavyCompound).order(ByteOrder.BIG_ENDIAN);
            hcb.put(Tag.TAG_COMPOUND).putShort((short) 0);
            hcb.put(Tag.TAG_LIST).putShort((short) 1).put((byte) 'l');
            hcb.put(Tag.TAG_COMPOUND).putInt(emptyCount);
            // Remaining emptyCount bytes are 0x00 (TAG_END for each empty compound) + 0x00 root END.
            byte[] singleHeavy = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, heavyCompound)
            ));
            check(ser.decodePatch(singleHeavy) != null, "single ~2.4 MiB accounted entry fits 4 MiB quota");

            byte[] heavyAny = new byte[1 + 1 + 1 + 4 + emptyCount];
            ByteBuffer hab = ByteBuffer.wrap(heavyAny).order(ByteOrder.BIG_ENDIAN);
            hab.put((byte) 0x00).put(Tag.TAG_LIST).put(Tag.TAG_COMPOUND).putInt(emptyCount);
            diag.clear();
            byte[] doubleHeavy = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, heavyCompound),
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME, heavyAny)
            ));
            check(ser.decodePatch(doubleHeavy) == null,
                "two ~2.4 MiB accounted entries exceed shared 4 MiB NbtAccounter quota");
            check((hasDiagCode(diag, "MCP1_DECODE_ENTRY") || hasDiagCode(diag, "MCP1_DECODE_CUSTOM_DATA"))
                && !hasDiagCode(diag, "MCP1_DECODE_CODEC"),
                "shared NbtAccounter rejected before DataComponentPatch.CODEC");

            // Same check with block_entity_data: quota overflow fails closed instead of wrapping as raw.
            diag.clear();
            byte[] doubleHeavyBe = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, heavyCompound),
                ComponentEntry.present(ComponentInternBridge.KEY_BLOCK_ENTITY_DATA, heavyCompound)
            ));
            check(ser.decodePatch(doubleHeavyBe) == null,
                "custom_data + block_entity_data exceeding shared NbtAccounter quota fails closed");
            check(hasDiagCode(diag, "MCP1_DECODE_BOUNDS") || hasDiagCode(diag, "MCP1_DECODE_CUSTOM_DATA"),
                "block_entity_data quota overflow reported as bounds/custom_data failure");
        }

        private static final class RecordingProperties extends Item.Properties {
            final DataComponentMap.Builder mapBuilder = DataComponentMap.builder();
            final Map<DataComponentType<?>, DataComponentInitializers.SingleComponentInitializer<?>> delayed =
                new LinkedHashMap<>();
            ItemStackTemplate remainder;

            @Override
            public <T> Item.Properties component(DataComponentType<T> type, T value) {
                mapBuilder.set(type, value);
                return super.component(type, value);
            }

            @Override
            public <T> Item.Properties delayedComponent(
                DataComponentType<T> type,
                DataComponentInitializers.SingleComponentInitializer<T> initializer
            ) {
                delayed.put(type, initializer);
                return super.delayedComponent(type, initializer);
            }

            @Override
            public Item.Properties craftRemainder(ItemStackTemplate template) {
                this.remainder = template;
                return super.craftRemainder(template);
            }

            DataComponentMap buildImmediate() {
                return mapBuilder.build();
            }

            @SuppressWarnings("unchecked")
            <T> T resolveDelayed(DataComponentType<T> type, HolderLookup.Provider registries) {
                DataComponentInitializers.SingleComponentInitializer<T> init =
                    (DataComponentInitializers.SingleComponentInitializer<T>) delayed.get(type);
                return init != null ? init.create(registries) : null;
            }
        }

        private static ItemDef88 itemDef(
            String id, int maxStack, int ench, int dur, int rarity, int cat,
            int tier, int armorSlot, float dmg, float spd, float mine,
            float arm, float tough, float kb, int nut, float sat, int flags
        ) {
            return new ItemDef88(
                0, id, Xxh64.hash(id), 0, 0,
                maxStack, ench, dur, rarity, cat, tier, armorSlot,
                dmg, spd, mine, arm, tough, kb, nut, 0, sat, flags,
                0L, 0, 0, 0, 0
            );
        }

        private static boolean hasRuleTag(Tool tool, TagKey<Block> tag) {
            for (Tool.Rule rule : tool.rules()) {
                if (rule.blocks() instanceof HolderSet.Named<Block> named && named.key().equals(tag)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean hasDiagCode(HostDiagRing diag, String code) {
            for (HostDiagRing.Entry e : diag.snapshot()) {
                if (code.equals(e.code())) {
                    return true;
                }
            }
            return false;
        }

        private static void testItemProperties(HolderLookup.Provider registries) {
            HostDiagRing diag = new HostDiagRing(128, 0L);

            // 1. Pickaxe (dark_steel_pickaxe stats).
            RecordingProperties pick = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(pick, itemDef(
                "enderio:dark_steel_pickaxe", 1, 15, 1561, ItemDef88.RARITY_UNCOMMON, ItemDef88.ITEM_TOOL,
                3, ItemDef88.ARMOR_NONE, 5.0f, -2.8f, 8.0f, 0, 0, 0, 0, 0, ItemDef88.ITEM_FIREPROOF
            ), diag);
            DataComponentMap pm = pick.buildImmediate();
            checkEq(1561, pm.get(DataComponents.MAX_DAMAGE), "pickaxe MAX_DAMAGE");
            checkEq(1, pm.get(DataComponents.MAX_STACK_SIZE), "pickaxe MAX_STACK_SIZE");
            checkEq(Rarity.UNCOMMON, pm.get(DataComponents.RARITY), "pickaxe RARITY");
            check(pm.has(DataComponents.DAMAGE_RESISTANT)
                || pick.resolveDelayed(DataComponents.DAMAGE_RESISTANT, registries) != null,
                "pickaxe fireproof");
            Enchantable pe = pm.get(DataComponents.ENCHANTABLE);
            check(pe != null && pe.value() == 15, "pickaxe enchantable=15");
            ItemAttributeModifiers pa = pm.get(DataComponents.ATTRIBUTE_MODIFIERS);
            check(pa != null, "pickaxe has attributes");
            checkNear(5.0d, pa.compute(Attributes.ATTACK_DAMAGE, 1.0d, EquipmentSlot.MAINHAND), "pickaxe total dmg=5");
            checkNear(1.2d, pa.compute(Attributes.ATTACK_SPEED, 4.0d, EquipmentSlot.MAINHAND), "pickaxe total spd=1.2");
            Weapon pw = pm.get(DataComponents.WEAPON);
            check(pw != null && pw.itemDamagePerAttack() == 2 && pw.disableBlockingForSeconds() == 0.0f,
                "pickaxe WEAPON(2, 0)");
            Tool pt = pick.resolveDelayed(DataComponents.TOOL, registries);
            check(pt != null && pt.rules().size() == 2, "pickaxe TOOL has 2 rules");
            check(hasRuleTag(pt, BlockTags.INCORRECT_FOR_DIAMOND_TOOL), "pickaxe denies diamond-incorrect");
            check(hasRuleTag(pt, BlockTags.MINEABLE_WITH_PICKAXE), "pickaxe mines pickaxe blocks");
            checkNear(8.0d, pt.rules().get(1).speed().orElse(0.0f), "pickaxe mining speed=8");
            check(pt.canDestroyBlocksInCreative(), "pickaxe destroys in creative");

            // 2. Axe disables shield blocking and mines axe blocks.
            RecordingProperties axe = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(axe, itemDef(
                "enderio:dark_steel_axe", 1, 15, 1561, ItemDef88.RARITY_UNCOMMON, ItemDef88.ITEM_TOOL,
                3, ItemDef88.ARMOR_NONE, 9.0f, -3.0f, 8.0f, 0, 0, 0, 0, 0, ItemDef88.ITEM_FIREPROOF
            ), diag);
            DataComponentMap am = axe.buildImmediate();
            checkNear(9.0d, am.get(DataComponents.ATTRIBUTE_MODIFIERS)
                .compute(Attributes.ATTACK_DAMAGE, 1.0d, EquipmentSlot.MAINHAND), "axe total dmg=9");
            checkNear(Weapon.AXE_DISABLES_BLOCKING_FOR_SECONDS,
                am.get(DataComponents.WEAPON).disableBlockingForSeconds(), "axe disables blocking");
            Tool at = axe.resolveDelayed(DataComponents.TOOL, registries);
            check(at != null && at.rules().size() == 2 && hasRuleTag(at, BlockTags.MINEABLE_WITH_AXE),
                "axe mines axe blocks only");

            // 3. Multi-tool (atomic_disassembler) gets all 4 mineable/* tags and netherite tier, no MAX_DAMAGE.
            RecordingProperties multi = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(multi, itemDef(
                "mekanism:atomic_disassembler", 1, 0, 0, ItemDef88.RARITY_RARE, ItemDef88.ITEM_TOOL,
                4, ItemDef88.ARMOR_NONE, 20.0f, -2.4f, 20.0f, 0, 0, 0, 0, 0, 0
            ), diag);
            DataComponentMap mm = multi.buildImmediate();
            check(!mm.has(DataComponents.MAX_DAMAGE), "multi-tool has no MAX_DAMAGE");
            checkEq(1, mm.get(DataComponents.MAX_STACK_SIZE), "multi-tool MAX_STACK_SIZE=1");
            checkNear(20.0d, mm.get(DataComponents.ATTRIBUTE_MODIFIERS)
                .compute(Attributes.ATTACK_DAMAGE, 1.0d, EquipmentSlot.MAINHAND), "multi-tool total dmg=20");
            Tool mt = multi.resolveDelayed(DataComponents.TOOL, registries);
            check(mt != null && mt.rules().size() == 5, "multi-tool has 1 deny + 4 mineable rules");
            check(hasRuleTag(mt, BlockTags.INCORRECT_FOR_NETHERITE_TOOL), "multi-tool netherite tier");
            check(hasRuleTag(mt, BlockTags.MINEABLE_WITH_PICKAXE)
                && hasRuleTag(mt, BlockTags.MINEABLE_WITH_AXE)
                && hasRuleTag(mt, BlockTags.MINEABLE_WITH_SHOVEL)
                && hasRuleTag(mt, BlockTags.MINEABLE_WITH_HOE), "multi-tool covers all 4 mineable tags");

            // 4. Shears get vanilla shears tool rules (not pickaxe).
            RecordingProperties shears = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(shears, itemDef(
                "enderio:dark_steel_shears", 1, 15, 1561, ItemDef88.RARITY_UNCOMMON, ItemDef88.ITEM_TOOL,
                3, ItemDef88.ARMOR_NONE, 1.0f, -2.0f, 5.0f, 0, 0, 0, 0, 0, ItemDef88.ITEM_FIREPROOF
            ), diag);
            Tool st = shears.resolveDelayed(DataComponents.TOOL, registries);
            check(st != null && !hasRuleTag(st, BlockTags.MINEABLE_WITH_PICKAXE), "shears do not mine pickaxe blocks");
            checkNear(1.0d, shears.buildImmediate().get(DataComponents.ATTRIBUTE_MODIFIERS)
                .compute(Attributes.ATTACK_DAMAGE, 1.0d, EquipmentSlot.MAINHAND), "shears total dmg=1");

            // 5. Non-mining utility tool (configurator) gets no TOOL, WEAPON, or ATTRIBUTE_MODIFIERS.
            RecordingProperties cfg = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(cfg, itemDef(
                "mekanism:configurator", 1, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL,
                0, ItemDef88.ARMOR_NONE, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ), diag);
            DataComponentMap cm = cfg.buildImmediate();
            check(!cm.has(DataComponents.WEAPON) && !cm.has(DataComponents.ATTRIBUTE_MODIFIERS)
                && !cfg.delayed.containsKey(DataComponents.TOOL), "utility tool has no combat/mining components");

            // 6. Weapon (dark_steel_sword).
            RecordingProperties sword = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(sword, itemDef(
                "enderio:dark_steel_sword", 1, 15, 1561, ItemDef88.RARITY_RARE, ItemDef88.ITEM_WEAPON,
                3, ItemDef88.ARMOR_NONE, 7.0f, -2.4f, 1.5f, 0, 0, 0, 0, 0, ItemDef88.ITEM_FIREPROOF
            ), diag);
            DataComponentMap sm = sword.buildImmediate();
            checkNear(7.0d, sm.get(DataComponents.ATTRIBUTE_MODIFIERS)
                .compute(Attributes.ATTACK_DAMAGE, 1.0d, EquipmentSlot.MAINHAND), "sword total dmg=7");
            checkNear(1.6d, sm.get(DataComponents.ATTRIBUTE_MODIFIERS)
                .compute(Attributes.ATTACK_SPEED, 4.0d, EquipmentSlot.MAINHAND), "sword total spd=1.6");
            checkEq(1, sm.get(DataComponents.WEAPON).itemDamagePerAttack(), "sword WEAPON(1)");
            Tool swt = sword.resolveDelayed(DataComponents.TOOL, registries);
            check(swt != null && !swt.canDestroyBlocksInCreative() && swt.damagePerBlock() == 2,
                "sword TOOL matches vanilla creative/damagePerBlock");

            // 7. Armor (mekasuit_bodyarmor + hazmat_mask + slot mapping + missing slot warning).
            RecordingProperties chest = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(chest, itemDef(
                "mekanism:mekasuit_bodyarmor", 1, 0, 0, ItemDef88.RARITY_EPIC, ItemDef88.ITEM_ARMOR,
                0, ItemDef88.ARMOR_CHEST, 0, 0, 0, 8.0f, 3.0f, 0.1f, 0, 0, ItemDef88.ITEM_FIREPROOF
            ), diag);
            DataComponentMap chm = chest.buildImmediate();
            Equippable eq = chm.get(DataComponents.EQUIPPABLE);
            check(eq != null && eq.slot() == EquipmentSlot.CHEST && eq.swappable(), "chest equippable & swappable");
            ItemAttributeModifiers cha = chm.get(DataComponents.ATTRIBUTE_MODIFIERS);
            checkNear(8.0d, cha.compute(Attributes.ARMOR, 0.0d, EquipmentSlot.CHEST), "chest armor=8");
            checkNear(3.0d, cha.compute(Attributes.ARMOR_TOUGHNESS, 0.0d, EquipmentSlot.CHEST), "chest tough=3");
            checkNear(0.1d, cha.compute(Attributes.KNOCKBACK_RESISTANCE, 0.0d, EquipmentSlot.CHEST), "chest kb=0.1");
            Identifier wantArmorId = Identifier.fromNamespaceAndPath("marrow", "armor.chest");
            check(cha.modifiers().stream().allMatch(
                e -> e.modifier().id().equals(wantArmorId) && e.slot() == EquipmentSlotGroup.CHEST),
                "chest modifier ID is marrow:armor.chest");

            RecordingProperties hazmat = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(hazmat, itemDef(
                "mekanism:hazmat_mask", 1, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_ARMOR,
                0, ItemDef88.ARMOR_HEAD, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ), diag);
            DataComponentMap hm = hazmat.buildImmediate();
            check(hm.get(DataComponents.EQUIPPABLE).slot() == EquipmentSlot.HEAD
                && !hm.has(DataComponents.ATTRIBUTE_MODIFIERS), "hazmat mask equippable with no zero-stat modifiers");
            checkEq(EquipmentSlot.LEGS, Mc264ItemProps.resolveArmorSlot(ItemDef88.ARMOR_LEGS), "ARMOR_LEGS");
            checkEq(EquipmentSlot.FEET, Mc264ItemProps.resolveArmorSlot(ItemDef88.ARMOR_FEET), "ARMOR_FEET");

            Mc264ItemProps.buildItemProperties(itemDef(
                "test:bad_armor", 1, 0, 0, 0, ItemDef88.ITEM_ARMOR,
                0, ItemDef88.ARMOR_NONE, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ), diag);
            check(hasDiagCode(diag, "MCNT_ITEM_ARMOR_SLOT"), "ARMOR_NONE on ITEM_ARMOR warns");

            // 8. Food attaches both FOOD and CONSUMABLE.
            RecordingProperties food = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(food, itemDef(
                "test:ration", 64, 0, 0, 0, ItemDef88.ITEM_FOOD,
                0, 0, 0, 0, 0, 0, 0, 0, 6, 0.8f, 0
            ), diag);
            DataComponentMap fm = food.buildImmediate();
            FoodProperties fp = fm.get(DataComponents.FOOD);
            check(fp != null && fp.nutrition() == 6, "food nutrition=6");
            checkNear(6 * 0.8f * 2.0f, fp.saturation(), "food saturation=9.6");
            checkEq(Consumables.DEFAULT_FOOD, fm.get(DataComponents.CONSUMABLE), "food attaches DEFAULT_FOOD");

            // 9. Bucket craftRemainder (only when maxStack <= 1).
            RecordingProperties bucket = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(bucket, itemDef(
                "enderio:hootch_bucket", 1, 0, 0, 0, ItemDef88.ITEM_BUCKET,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ), diag);
            check(bucket.remainder != null && bucket.remainder.create().is(Items.BUCKET),
                "filled bucket craftRemainder is Items.BUCKET");

            RecordingProperties emptyBucket = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(emptyBucket, itemDef(
                "test:empty_bucket", 16, 0, 0, 0, ItemDef88.ITEM_BUCKET,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ), diag);
            check(emptyBucket.remainder == null, "stackable bucket has no craftRemainder");

            RecordingProperties defaultStackBucket = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(defaultStackBucket, itemDef(
                "test:default_stack_bucket", 0, 0, 0, 0, ItemDef88.ITEM_BUCKET,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ), diag);
            checkEq(64, defaultStackBucket.buildImmediate().get(DataComponents.MAX_STACK_SIZE),
                "bucket maxStack=0 defaults to 64");
            check(defaultStackBucket.remainder == null, "bucket maxStack=0 (clamped 64) has no craftRemainder");

            // 10. Glint flag.
            RecordingProperties glint = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(glint, itemDef(
                "refinedstorage:debug_stick", 1, 0, 0, 0, ItemDef88.ITEM_TOOL,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, ItemDef88.ITEM_GLINT
            ), diag);
            checkEq(Boolean.TRUE, glint.buildImmediate().get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE),
                "ITEM_GLINT sets ENCHANTMENT_GLINT_OVERRIDE");

            // 11. Stackable item with durability > 0 (grinding ball) stays stackable and warns.
            RecordingProperties ball = new RecordingProperties();
            Mc264ItemProps.applyItemProperties(ball, itemDef(
                "enderio:flint_grinding_ball", 64, 0, 24000, 0, ItemDef88.ITEM_PLAIN,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ), diag);
            DataComponentMap bm = ball.buildImmediate();
            checkEq(64, bm.get(DataComponents.MAX_STACK_SIZE), "grinding ball stays stackable to 64");
            check(!bm.has(DataComponents.MAX_DAMAGE) && !bm.has(DataComponents.DAMAGE),
                "grinding ball omits MAX_DAMAGE/DAMAGE");
            check(hasDiagCode(diag, "MCNT_ITEM_STACKABLE_DURABILITY"), "grinding ball emits warning");

            // 12. Harvest tier mapping 0..4+.
            checkEq(BlockTags.INCORRECT_FOR_WOODEN_TOOL, Mc264ItemProps.incorrectForHarvestTier(0), "tier 0");
            checkEq(BlockTags.INCORRECT_FOR_STONE_TOOL, Mc264ItemProps.incorrectForHarvestTier(1), "tier 1");
            checkEq(BlockTags.INCORRECT_FOR_IRON_TOOL, Mc264ItemProps.incorrectForHarvestTier(2), "tier 2");
            checkEq(BlockTags.INCORRECT_FOR_DIAMOND_TOOL, Mc264ItemProps.incorrectForHarvestTier(3), "tier 3");
            checkEq(BlockTags.INCORRECT_FOR_NETHERITE_TOOL, Mc264ItemProps.incorrectForHarvestTier(4), "tier 4");
            checkEq(BlockTags.INCORRECT_FOR_NETHERITE_TOOL, Mc264ItemProps.incorrectForHarvestTier(9), "tier 9");
        }

        private static int detailFlags(ItemStack stack) {
            byte[] sum = new byte[ItemDetailsCodec.SUMMARY_BYTES];
            check(Mc264ItemDetails.encodeSummary(new Mc264ItemDetails.EncodeScratch(), stack, sum, 0),
                "glint: summary encodes");
            return ByteBuffer.wrap(sum).order(ByteOrder.LITTLE_ENDIAN).getInt(12);
        }

        /** {@code FLAG_GLINT} follows {@link ItemStack#hasFoil()}, and a change of only the glow is noticed. */
        private static void testItemDetailsGlint(HolderLookup.Provider lookup) {
            ItemStack plain = new ItemStack(Items.IRON_SWORD);
            checkEq(0, detailFlags(plain), "glint: plain sword");

            ItemStack enchanted = plain.copy();
            enchanted.enchant(
                lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 1);
            checkEq(ItemDetailsCodec.FLAG_GLINT, detailFlags(enchanted), "glint: enchanted sword");

            ItemStack forcedOn = plain.copy();
            forcedOn.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
            checkEq(ItemDetailsCodec.FLAG_GLINT, detailFlags(forcedOn), "glint: override true, no enchantment");
            check(!Mc264ItemDetails.sameStackDetails(plain, forcedOn), "glint: switching on is a change");

            ItemStack forcedOff = enchanted.copy();
            forcedOff.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.FALSE);
            checkEq(0, detailFlags(forcedOff), "glint: override false, enchanted");
            check(!Mc264ItemDetails.sameStackDetails(enchanted, forcedOff), "glint: switching off is a change");

            // Glow from the item type itself: a default override, and CompassItem.isFoil.
            checkEq(ItemDetailsCodec.FLAG_GLINT, detailFlags(new ItemStack(Items.ENCHANTED_GOLDEN_APPLE)),
                "glint: enchanted golden apple");
            ItemStack lodestone = new ItemStack(Items.COMPASS);
            lodestone.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.empty(), false));
            checkEq(ItemDetailsCodec.FLAG_GLINT | ItemDetailsCodec.FLAG_HAS_OTHER, detailFlags(lodestone),
                "glint: lodestone compass");
        }

        /** A mount the host understood but refused says why, and is not called an unhandled command. */
        private static void testRefusedMountIsNotUnhandled() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-mount-test-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                Class<?> unsafe = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field unsafeField = unsafe.getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                // A server without worlds: enough to look for entities and find none.
                Object server = unsafe.getMethod("allocateInstance", Class.class)
                    .invoke(unsafeField.get(null), net.minecraft.server.dedicated.DedicatedServer.class);
                java.lang.reflect.Field levels = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
                levels.setAccessible(true);
                levels.set(server, new LinkedHashMap<>());
                java.lang.reflect.Field serverField = Mc264Adapter.class.getDeclaredField("server");
                serverField.setAccessible(true);
                serverField.set(adapter, server);
                rt.setServerCommandListener(adapter);

                byte[] missing = mountPayload(7L, 8L, 0);
                byte[][] refusals = {
                    missing,
                    mountPayload(7L, 8L, -1),
                    mountPayload(7L, 8L, McntDefs.MAX_ENTITY_SEATS),
                    mountPayload(0L, 8L, 0),
                    mountPayload(7L, 7L, 0),
                };
                for (byte[] refusal : refusals) {
                    pushEntitySync(rt, refusal);
                }
                rt.drainServerCommands();
                int refused = 0;
                for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                    if ("ENTITY_MOUNT_FAIL".equals(e.code())) {
                        refused++;
                    }
                }
                checkEq(refusals.length, refused, "every refused mount says why");
                check(!hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"), "refused mount is not unhandled");

                // A command the host cannot read is still reported.
                pushEntitySync(rt, Arrays.copyOf(missing, 27));
                rt.drainServerCommands();
                check(hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"), "cut off mount is unhandled");
                serverField.set(adapter, null);
            } finally {
                rt.setServerCommandListener(null);
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }

        private static byte[] mountPayload(long rider, long vehicle, int seat) {
            ByteBuffer b = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
            b.putShort(4, (short) 0x0100);  // SYNC_ENTITY_MOUNT
            b.putLong(8, rider);
            b.putLong(16, vehicle);
            b.putInt(24, seat);
            return b.array();
        }

        private static final class EntityLookupServerLevel extends net.minecraft.server.level.ServerLevel {
            Map<Integer, Entity> entities;

            EntityLookupServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public Entity getEntity(int id) {
                return entities != null ? entities.get(id) : null;
            }
        }

        /**
         * Issue #786: valid {@code CMD_ENTITY_SYNC} records targeting an absent or already-removed
         * entity are handled no-ops (no {@code CMD_SERVER_UNHANDLED}), while malformed payloads,
         * unknown sub-ops, and {@code ServerPlayer} velocity targets still fail closed.
         */
        private static void testIssue786EntitySyncRemovedIsNoOp() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-sync-removed-test-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field unsafeField = unsafeCls.getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                Object unsafe = unsafeField.get(null);
                java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                net.minecraft.server.MinecraftServer server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                EntityLookupServerLevel srvLevel = (EntityLookupServerLevel)
                    alloc.invoke(unsafe, EntityLookupServerLevel.class);
                Map<Integer, Entity> byId = new HashMap<>();
                srvLevel.entities = byId;

                Level bare = bareLevel();
                ArmorStand live = armorStand(bare, 101);
                live.setPos(1.0, 64.0, 2.0);
                live.needsSync = false;
                live.syncVelocity = false;

                ArmorStand removed = armorStand(bare, 102);
                removed.setPos(3.0, 65.0, 4.0);
                removed.setYRot(15.0f);
                removed.setXRot(-5.0f);
                removed.setRemoved(Entity.RemovalReason.KILLED);
                removed.needsSync = false;
                removed.syncVelocity = false;

                net.minecraft.server.level.ServerPlayer player = (net.minecraft.server.level.ServerPlayer)
                    alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);

                byId.put(101, live);
                byId.put(102, removed);
                byId.put(103, player);

                Map<Object, Object> levelMap = new LinkedHashMap<>();
                levelMap.put(Level.OVERWORLD, srvLevel);
                java.lang.reflect.Field levelsField =
                    net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
                levelsField.setAccessible(true);
                levelsField.set(server, levelMap);

                java.lang.reflect.Field serverField = Mc264Adapter.class.getDeclaredField("server");
                serverField.setAccessible(true);
                serverField.set(adapter, server);
                rt.setServerCommandListener(adapter);

                long liveId = Mc264Adapter.liveEntityId(101);
                long removedId = Mc264Adapter.liveEntityId(102);
                long playerId = Mc264Adapter.liveEntityId(103);
                long absentId = Mc264Adapter.liveEntityId(999);
                long transientRemovedId = (0x8000_0000L << 32) | 77L;
                adapter.bindTransientEntity(server, transientRemovedId, 102);

                // Valid absent/removed targets drain as silent no-ops without CMD_SERVER_UNHANDLED.
                pushEntitySync(rt, velocityPayload(absentId, 0.5f, 0.25f, -0.5f));
                pushEntitySync(rt, velocityPayload(removedId, 0.5f, 0.25f, -0.5f));
                pushEntitySync(rt, velocityPayload(transientRemovedId, 0.5f, 0.25f, -0.5f));
                pushEntitySync(rt, dismountPayload(absentId));
                pushEntitySync(rt, dismountPayload(removedId));
                pushEntitySync(rt, dismountPayload(liveId)); // not a passenger
                pushEntitySync(rt, posePayload(absentId, 10.0, 70.0, 20.0, 90.0f, 10.0f));
                pushEntitySync(rt, posePayload(removedId, 10.0, 70.0, 20.0, 90.0f, 10.0f));
                pushEntitySync(rt, locomotionPayload(999));
                pushEntitySync(rt, locomotionPayload(102));
                rt.drainServerCommands();

                check(!hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"),
                    "i786: absent/removed CMD_ENTITY_SYNC is not unhandled");
                checkEq(0, rt.diagnostics().snapshot().size(),
                    "i786: absent/removed CMD_ENTITY_SYNC emits no diagnostics");
                checkNear(0.0, removed.getDeltaMovement().x, "i786: removed vx untouched");
                checkNear(0.0, removed.getDeltaMovement().y, "i786: removed vy untouched");
                checkNear(0.0, removed.getDeltaMovement().z, "i786: removed vz untouched");
                check(!removed.needsSync && !removed.syncVelocity, "i786: removed sync flags untouched");
                checkNear(3.0, removed.getX(), "i786: removed x untouched");
                checkNear(65.0, removed.getY(), "i786: removed y untouched");
                checkNear(4.0, removed.getZ(), "i786: removed z untouched");
                checkNear(15.0, removed.getYRot(), "i786: removed yaw untouched");
                checkNear(-5.0, removed.getXRot(), "i786: removed pitch untouched");

                // Live non-player target still receives velocity and pose updates.
                pushEntitySync(rt, velocityPayload(liveId, 0.25f, -0.5f, 0.75f));
                rt.drainServerCommands();
                check(!hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"),
                    "i786: live velocity sync is handled");
                checkNear(0.25, live.getDeltaMovement().x, "i786: live vx updated");
                checkNear(-0.5, live.getDeltaMovement().y, "i786: live vy updated");
                checkNear(0.75, live.getDeltaMovement().z, "i786: live vz updated");
                check(live.needsSync && live.syncVelocity, "i786: live sync flags set");

                pushEntitySync(rt, posePayload(liveId, 12.5, 66.0, -3.25, 45.0f, -10.0f));
                rt.drainServerCommands();
                check(!hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"),
                    "i786: live pose sync is handled");
                checkNear(12.5, live.getX(), "i786: live x updated");
                checkNear(66.0, live.getY(), "i786: live y updated");
                checkNear(-3.25, live.getZ(), "i786: live z updated");
                checkNear(45.0, live.getYRot(), "i786: live yaw updated");
                checkNear(-10.0, live.getXRot(), "i786: live pitch updated");

                // Malformed payloads, unknown sub-ops, and ServerPlayer velocity still fail closed.
                byte[] validVel = velocityPayload(liveId, 1.0f, 0.0f, 0.0f);
                byte[] unknownMask = new byte[48];
                ByteBuffer.wrap(unknownMask).order(ByteOrder.LITTLE_ENDIAN).putShort(4, (short) 0x1000);
                byte[] zeroMask = new byte[48];
                byte[][] invalid = {
                    new byte[5],
                    zeroMask,
                    unknownMask,
                    Arrays.copyOf(validVel, 27),
                    velocityPayload(0L, 1.0f, 0.0f, 0.0f),
                    velocityPayload(liveId, Float.NaN, 0.0f, 0.0f),
                    velocityPayload(liveId, 0.0f, Float.POSITIVE_INFINITY, 0.0f),
                    velocityPayload(liveId, 0.0f, 0.0f, Float.NEGATIVE_INFINITY),
                    velocityPayload(playerId, 1.0f, 0.0f, 0.0f),
                    Arrays.copyOf(dismountPayload(liveId), 15),
                    dismountPayload(0L),
                    Arrays.copyOf(posePayload(liveId, 0.0, 64.0, 0.0, 0.0f, 0.0f), 47),
                    posePayload(0L, 0.0, 64.0, 0.0, 0.0f, 0.0f),
                    posePayload(liveId, Double.NaN, 64.0, 0.0, 0.0f, 0.0f),
                    posePayload(liveId, 0.0, 64.0, 0.0, Float.POSITIVE_INFINITY, 0.0f),
                    Arrays.copyOf(locomotionPayload(101), 33),
                    locomotionPayload(0),
                };
                for (int i = 0; i < invalid.length; i++) {
                    byte[] bad = invalid[i];
                    check(!adapter.onServerCommand(HostAbi.CMD_ENTITY_SYNC, 0, bad, 0, bad.length),
                        "i786: invalid CMD_ENTITY_SYNC case " + i + " fails closed");
                }
                check(!player.needsSync && !player.syncVelocity, "i786: player sync flags untouched");

                // Draining a malformed velocity payload still emits CMD_SERVER_UNHANDLED.
                pushEntitySync(rt, Arrays.copyOf(validVel, 27));
                rt.drainServerCommands();
                check(hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"),
                    "i786: truncated velocity sync emits CMD_SERVER_UNHANDLED");

                serverField.set(adapter, null);
            } finally {
                rt.setServerCommandListener(null);
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }

        private static byte[] velocityPayload(long entityBits, float vx, float vy, float vz) {
            ByteBuffer b = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(0, (int) entityBits);
            b.putShort(4, (short) 0x0800);  // SYNC_ENTITY_VELOCITY
            b.putLong(8, entityBits);
            b.putFloat(16, vx);
            b.putFloat(20, vy);
            b.putFloat(24, vz);
            return b.array();
        }

        private static byte[] dismountPayload(long riderBits) {
            ByteBuffer b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(0, (int) riderBits);
            b.putShort(4, (short) 0x0200);  // SYNC_ENTITY_DISMOUNT
            b.putLong(8, riderBits);
            return b.array();
        }

        private static byte[] posePayload(long entityBits, double x, double y, double z, float yaw, float pitch) {
            ByteBuffer b = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(0, (int) entityBits);
            b.putShort(4, (short) 0x0400);  // SYNC_ENTITY_POSE
            b.putLong(8, entityBits);
            b.putDouble(16, x);
            b.putDouble(24, y);
            b.putDouble(32, z);
            b.putFloat(40, yaw);
            b.putFloat(44, pitch);
            return b.array();
        }

        private static byte[] locomotionPayload(int mcId) {
            ByteBuffer b = ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(0, mcId);
            b.putShort(4, (short) 0x4000);  // SYNC_PLAYER_LOCOMOTION
            return b.array();
        }

        private static void pushEntitySync(HostCoreRuntime rt, byte[] payload) {
            byte[] rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_ENTITY_SYNC, 0, payload, 0, payload.length);
            check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "push CMD_ENTITY_SYNC");
        }

        private static void testAdapterLifecycleMirrorDropsAndMaxStack() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-stack-test-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                check(rt.componentSerializer() == null, "serializer null before install");
                check(!rt.hasModernComponentPatchBridge(), "patch bridge false before install");
                adapter.install();
                check(rt.componentSerializer() instanceof Mc264StackSerializer, "serializer installed");
                check(rt.hasModernComponentPatchBridge(), "patch bridge true after install");

                // putMirrorStack interns damaged pickaxe and caches without churning refCount.
                ItemStack dmgPick = new ItemStack(Items.DIAMOND_PICKAXE);
                dmgPick.setDamageValue(1);
                byte[] slotBuf = new byte[PlayerInvSync.PLAYER_SLOT_BYTES];
                adapter.putMirrorStack(slotBuf, 0, dmgPick);
                ByteBuffer slotView = ByteBuffer.wrap(slotBuf).order(ByteOrder.LITTLE_ENDIAN);
                int mid = slotView.getInt(16);
                check(ComponentInternBridge.isJvmMetaId(mid), "putMirrorStack interns damaged pickaxe");
                int refAfterFirst = rt.componentBridge().refCount(mid);
                adapter.putMirrorStack(slotBuf, 0, dmgPick);
                checkEq(mid, slotView.getInt(16), "putMirrorStack returns cached metaId");
                checkEq(refAfterFirst, rt.componentBridge().refCount(mid), "cache hit does not bump refCount");

                // Oversized stack fails closed to META_ID_INVALID in putMirrorStack.
                CompoundTag huge = new CompoundTag();
                huge.putByteArray("blob", new byte[ComponentInternBridge.MAX_PATCH_BYTES + 16]);
                ItemStack hugeStack = new ItemStack(Items.PAPER);
                hugeStack.set(DataComponents.CUSTOM_DATA, CustomData.of(huge));
                adapter.putMirrorStack(slotBuf, 0, hugeStack);
                checkEq(ComponentInternBridge.META_ID_INVALID, slotView.getInt(16),
                    "oversized stack mirrors as META_ID_INVALID");

                // resolveInventoryCommandStack: rejects count > maxStack instead of silently clamping.
                long pearlHash = hashOf(Items.ENDER_PEARL);
                long pickHash = hashOf(Items.DIAMOND_PICKAXE);
                long pid = 42L;
                byte[] okPearlRaw = PlayerInvSync.encodeSetPlayerSlotCmd(0, 16, pearlHash, pid, 0);
                PlayerInvSync.ValidatedCommand okPearl = PlayerInvSync.validateCommand(
                    HostAbi.CMD_SET_PLAYER_SLOT, pid, okPearlRaw, 0, okPearlRaw.length, rt.componentBridge(), 64);
                ItemStack okPearlStack = adapter.resolveInventoryCommandStack(okPearl, "CMD_SET_PLAYER_SLOT");
                check(okPearlStack != null && okPearlStack.getCount() == 16, "16 ender pearls accepted");

                byte[] overPearlRaw = PlayerInvSync.encodeSetPlayerSlotCmd(0, 17, pearlHash, pid, 0);
                PlayerInvSync.ValidatedCommand overPearl = PlayerInvSync.validateCommand(
                    HostAbi.CMD_SET_PLAYER_SLOT, pid, overPearlRaw, 0, overPearlRaw.length, rt.componentBridge(), 64);
                check(adapter.resolveInventoryCommandStack(overPearl, "CMD_SET_PLAYER_SLOT") == null,
                    "17 ender pearls rejected (not clamped to 16)");
                check(hasDiagCode(rt.diagnostics(), "CMD_SET_PLAYER_SLOT_OVER_MAX_STACK"),
                    "OVER_MAX_STACK diagnostic emitted");

                byte[] overPickRaw = PlayerInvSync.encodeSetPlayerSlotCmd(0, 2, pickHash, pid, mid);
                PlayerInvSync.ValidatedCommand overPick = PlayerInvSync.validateCommand(
                    HostAbi.CMD_SET_PLAYER_SLOT, pid, overPickRaw, 0, overPickRaw.length, rt.componentBridge(), 64);
                check(adapter.resolveInventoryCommandStack(overPick, "CMD_SET_PLAYER_SLOT") == null,
                    "2 pickaxes rejected");

                byte[] okPickRaw = PlayerInvSync.encodeSetCarriedCmd(1, mid, pickHash, pid);
                PlayerInvSync.ValidatedCommand okPick = PlayerInvSync.validateCommand(
                    HostAbi.CMD_SET_CARRIED, pid, okPickRaw, 0, okPickRaw.length, rt.componentBridge(), 64);
                ItemStack okPickStack = adapter.resolveInventoryCommandStack(okPick, "CMD_SET_CARRIED");
                check(okPickStack != null && okPickStack.getDamageValue() == 1,
                    "CMD_SET_CARRIED reconstructs damaged pickaxe");

                // Per-stack MAX_STACK_SIZE component override is respected.
                ItemStack bigPearl = new ItemStack(Items.ENDER_PEARL);
                bigPearl.set(DataComponents.MAX_STACK_SIZE, 32);
                int bigPearlMid = adapter.internItemStackMeta(bigPearl);
                byte[] bigPearlRaw = PlayerInvSync.encodeSetPlayerSlotCmd(0, 24, pearlHash, pid, bigPearlMid);
                PlayerInvSync.ValidatedCommand bigPearlCmd = PlayerInvSync.validateCommand(
                    HostAbi.CMD_SET_PLAYER_SLOT, pid, bigPearlRaw, 0, bigPearlRaw.length, rt.componentBridge(), 64);
                ItemStack bigPearlOut = adapter.resolveInventoryCommandStack(bigPearlCmd, "CMD_SET_PLAYER_SLOT");
                check(bigPearlOut != null && bigPearlOut.getCount() == 24,
                    "per-stack MAX_STACK_SIZE=32 allows count=24");

                // resolveDropItemsBatch: skips bad entries and preserves valid + MCP1 entries.
                byte[] cubeMcp1 = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present("marrow:energy", new byte[] { 4, 42, 0, 0, 0, 0, 0, 0, 0 })
                ));
                int cubeMetaId = 0x8000_0123;
                check(rt.componentBridge().insertWithId(cubeMetaId, cubeMcp1, 0, cubeMcp1.length),
                    "insert stateful drop metaId");
                long chestHash = hashOf(Items.CHEST);
                int chestId28 = HostCoreRuntime.foldResourceId28(chestHash);
                long foldedChestWithMeta = ((long) chestId28 << 32) | Integer.toUnsignedLong(cubeMetaId);
                long foldedChestUnknownMeta = ((long) chestId28 << 32) | 0x8000_9999L;
                long foldedChestInvalidMeta = ((long) chestId28 << 32) | 0xFFFF_FFFFL;
                long foldedZeroId = 0x0000_0000_0000_0001L;
                long ironHash = hashOf(Items.IRON_INGOT);

                long[][] rows = {
                    { ironHash, 5L },                     // 0: valid plain
                    { 0L, 1L },                           // 1: invalid zero key -> skip
                    { foldedZeroId, 1L },                 // 2: id28 == 0 -> skip
                    { foldedChestInvalidMeta, 1L },       // 3: META_ID_INVALID -> skip
                    { foldedChestUnknownMeta, 1L },       // 4: unknown metaId -> skip
                    { foldedChestWithMeta, 1L },          // 5: valid stateful MCP1 drop!
                    { ironHash, 1_000_000L },             // 6: exceeds MAX_ENTITIES_PER_DROP -> skip
                    { pearlHash, 20L }                    // 7: valid trailing, splits into 16 + 4
                };
                byte[] payload = new byte[16 + rows.length * 16];
                ByteBuffer payloadBuf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
                payloadBuf.putShort(2, (short) rows.length);
                for (int i = 0; i < rows.length; i++) {
                    int base = 16 + i * 16;
                    payloadBuf.putLong(base, rows[i][0]);
                    payloadBuf.putLong(base + 8, rows[i][1]);
                }
                List<ItemStack> drops = adapter.resolveDropItemsBatch(payload, 0, rows.length);
                checkEq(4, drops.size(), "batch kept 4 stacks (iron 5, chest 1, pearl 16, pearl 4)");
                check(drops.get(0).is(Items.IRON_INGOT) && drops.get(0).getCount() == 5, "drop 0 iron x5");
                check(drops.get(1).is(Items.CHEST) && drops.get(1).getCount() == 1, "drop 1 stateful chest x1");
                checkEq(cubeMetaId, adapter.internItemStackMeta(drops.get(1)), "drop 1 keeps exact Blood metaId");
                check(drops.get(2).is(Items.ENDER_PEARL) && drops.get(2).getCount() == 16, "drop 2 pearl x16");
                check(drops.get(3).is(Items.ENDER_PEARL) && drops.get(3).getCount() == 4, "drop 3 pearl x4");

                // SUB_DROP_ITEM_EX (#676): full 64-bit XXH64 + meta_id != 0, invalid auxVal, folded fallback, 256 cap.
                Mc264EntityInspect ei = adapter.entityInspect();
                long cubeMetaU64 = Integer.toUnsignedLong(cubeMetaId);
                List<ItemStack> exChest = ei.resolveDropItemExStacks(adapter, chestHash, 1L, cubeMetaU64);
                checkEq(1, exChest.size(), "drop_item_ex raw 64-bit chest + metaId resolves");
                check(exChest.get(0).is(Items.CHEST) && exChest.get(0).getCount() == 1, "drop_item_ex chest x1");
                checkEq(cubeMetaId, adapter.internItemStackMeta(exChest.get(0)), "drop_item_ex keeps exact Blood metaId");

                check(ei.resolveDropItemExStacks(adapter, chestHash, 1L, 0xFFFF_FFFFL).isEmpty(),
                    "drop_item_ex rejects META_ID_INVALID");
                check(ei.resolveDropItemExStacks(adapter, chestHash, 1L, 0x1_0000_0000L).isEmpty(),
                    "drop_item_ex rejects auxVal > u32::MAX");
                check(ei.resolveDropItemExStacks(adapter, chestHash, 1L, -1L).isEmpty(),
                    "drop_item_ex rejects negative/high-bit auxVal");
                check(ei.resolveDropItemExStacks(adapter, chestHash, 1L, 0x8000_9999L).isEmpty(),
                    "drop_item_ex rejects unknown metaId");

                long foldedChestPlain = (long) chestId28 << 32;
                List<ItemStack> exFolded = ei.resolveDropItemExStacks(adapter, foldedChestPlain, 1L, cubeMetaU64);
                checkEq(1, exFolded.size(), "drop_item_ex folded key with meta=0 keeps explicit auxVal");
                checkEq(cubeMetaId, adapter.internItemStackMeta(exFolded.get(0)), "drop_item_ex folded keeps explicit metaId");
                check(adapter.resolveStackTemplateForDrop(foldedChestPlain, ComponentInternBridge.META_ID_INVALID, "DROP_ITEM_EX_META").isEmpty(),
                    "resolveStackTemplateForDrop rejects explicit META_ID_INVALID even on folded key");

                long exPickHash = hashOf(Items.DIAMOND_PICKAXE);
                List<ItemStack> ex256 = ei.resolveDropItemExStacks(adapter, exPickHash, 256L, 0L);
                checkEq(256, ex256.size(), "drop_item_ex allows 256 unstackable entities (no 64 truncation)");
                check(ei.resolveDropItemExStacks(adapter, exPickHash, 257L, 0L).isEmpty(),
                    "drop_item_ex fails closed on 257 unstackable entities");
                List<ItemStack> exPearls = ei.resolveDropItemExStacks(adapter, pearlHash, 20L, 0L);
                checkEq(2, exPearls.size(), "drop_item_ex splits 20 pearls into 2 stacks");
                check(exPearls.get(0).getCount() == 16 && exPearls.get(1).getCount() == 4, "drop_item_ex pearls 16+4");

                byte[] dexPayload = new byte[PlayerOpsCodec.DROP_ITEM_EX_CMD_BYTES];
                PlayerOpsCodec.putLe16(dexPayload, 0, PlayerOpsCodec.SUB_DROP_ITEM_EX);
                PlayerOpsCodec.putLe64(dexPayload, 64, chestHash);
                PlayerOpsCodec.putLe64(dexPayload, 72, 1L);
                PlayerOpsCodec.putLe64(dexPayload, 80, 0x1_0000_0000L);
                check(!ei.handleDropItemEx(adapter, dexPayload, 0, dexPayload.length),
                    "handleDropItemEx rejects auxVal > u32::MAX");
                PlayerOpsCodec.putLe64(dexPayload, 80, 0xFFFF_FFFFL);
                check(!ei.handleDropItemEx(adapter, dexPayload, 0, dexPayload.length),
                    "handleDropItemEx rejects META_ID_INVALID");
                PlayerOpsCodec.putLe64(dexPayload, 80, 0L);
                PlayerOpsCodec.putLe16(dexPayload, 2, 1);
                check(!ei.handleDropItemEx(adapter, dexPayload, 0, dexPayload.length),
                    "handleDropItemEx rejects non-zero subFlags");
                PlayerOpsCodec.putLe16(dexPayload, 2, 0);
                check(!ei.handleDropItemEx(adapter, dexPayload, 0, 87),
                    "handleDropItemEx rejects short length");

                // Epoch reset (onDisconnect) invalidates patch cache and re-interns cleanly.
                long epochBefore = rt.componentBridgeEpoch();
                rt.onDisconnect();
                check(rt.componentBridgeEpoch() > epochBefore, "onDisconnect increments componentBridgeEpoch");
                int midAfter = adapter.internItemStackMeta(dmgPick);
                check(ComponentInternBridge.isJvmMetaId(midAfter) && rt.componentBridge().contains(midAfter),
                    "re-interned cleanly after epoch reset");

                // validateStrict runs BEFORE patch-only cache (damage=100 valid on diamond, broken on wood).
                ItemStack dia100 = new ItemStack(Items.DIAMOND_PICKAXE);
                dia100.setDamageValue(100);
                int dia100Mid = adapter.internItemStackMeta(dia100);
                check(ComponentInternBridge.isJvmMetaId(dia100Mid), "diamond pickaxe damage=100 interned");
                ItemStack wood100 = new ItemStack(Items.WOODEN_PICKAXE);
                wood100.setDamageValue(100);
                checkEq(ComponentInternBridge.META_ID_INVALID, adapter.internItemStackMeta(wood100),
                    "wooden pickaxe damage=100 rejected despite cached diamond patch");

                // Reverse order: broken wooden pickaxe damage=101 must NOT poison failedPatchCache for diamond.
                ItemStack wood101 = new ItemStack(Items.WOODEN_PICKAXE);
                wood101.setDamageValue(101);
                checkEq(ComponentInternBridge.META_ID_INVALID, adapter.internItemStackMeta(wood101),
                    "wooden pickaxe damage=101 rejected");
                check(!adapter.isPatchCachedAsFailed(wood101.getComponentsPatch()),
                    "item-dependent validateStrict failure not cached in failedPatchCache");
                ItemStack dia101 = new ItemStack(Items.DIAMOND_PICKAXE);
                dia101.setDamageValue(101);
                check(ComponentInternBridge.isJvmMetaId(adapter.internItemStackMeta(dia101)),
                    "diamond pickaxe damage=101 still interns after wooden rejection");

                // >65,535 MUTF-8 string fails closed to META_ID_INVALID in putMirrorStack.
                CompoundTag overUtf = new CompoundTag();
                overUtf.putString("s", "a".repeat(65_536));
                ItemStack overUtfStack = new ItemStack(Items.PAPER);
                overUtfStack.set(DataComponents.CUSTOM_DATA, CustomData.of(overUtf));
                adapter.putMirrorStack(slotBuf, 0, overUtfStack);
                checkEq(ComponentInternBridge.META_ID_INVALID, slotView.getInt(16),
                    "string > 65535 MUTF-8 bytes mirrors as META_ID_INVALID");
                check(adapter.isPatchCachedAsFailed(overUtfStack.getComponentsPatch()),
                    "encode failure cached in failedPatchCache");

                // DELTA_MAX_PAYLOAD_BYTES < len <= MAX_PATCH_BYTES is cached in failedPatchCache when deltaSink is set.
                rt.diagnostics().clear();
                CompoundTag overDelta = new CompoundTag();
                overDelta.putByteArray("blob", new byte[ComponentInternBridge.DELTA_MAX_PAYLOAD_BYTES + 64]);
                ItemStack overDeltaStack = new ItemStack(Items.PAPER);
                overDeltaStack.set(DataComponents.CUSTOM_DATA, CustomData.of(overDelta));
                check(rt.componentBridge().hasDeltaSink(), "runtime bridge has delta sink");
                checkEq(ComponentInternBridge.META_ID_INVALID, adapter.internItemStackMeta(overDeltaStack),
                    "patch > DELTA_MAX_PAYLOAD_BYTES returns META_ID_INVALID");
                check(adapter.isPatchCachedAsFailed(overDeltaStack.getComponentsPatch()),
                    "patch > DELTA_MAX_PAYLOAD_BYTES cached in failedPatchCache");
                check(hasDiagCode(rt.diagnostics(), "MCP1_DELTA_TOO_LARGE")
                    && !hasDiagCode(rt.diagnostics(), "MCP1_INTERN_REJECTED"),
                    "MCP1_DELTA_TOO_LARGE emitted without MCP1_INTERN_REJECTED");

                // Post-reload CMD_COMPONENT_INTERN collision: bridge cleared, putMirrorStack pins JVM ID
                // first, then lazy CMD_COMPONENT_INTERN arrives with identical bytes and Blood-range ID.
                rt.onDisconnect();
                rt.diagnostics().clear();
                ItemStack reloadedCube = new ItemStack(Items.CHEST);
                CompoundTag cubeCd = new CompoundTag();
                cubeCd.putByteArray("marrow_mek_mcp1", cubeMcp1);
                reloadedCube.set(DataComponents.CUSTOM_DATA, CustomData.of(cubeCd));
                adapter.putMirrorStack(slotBuf, 0, reloadedCube);
                int postReloadJvmId = slotView.getInt(16);
                check(ComponentInternBridge.isJvmMetaId(postReloadJvmId),
                    "post-reload putMirrorStack assigns JVM metaId");
                byte[] cubeWire = rt.componentBridge().lookupBytes(postReloadJvmId);
                int lazyBloodId = 0x8000_0456;
                byte[] ciPayload = HostCoreRuntime.encodeComponentInternPayload(lazyBloodId, 0, cubeWire);
                byte[] ciRecord = HostCoreRuntime.encodeCommandRecord(
                    HostAbi.CMD_COMPONENT_INTERN, 0, ciPayload, 0, ciPayload.length);
                check(rt.rings().serverCmd.tryPush(ciRecord), "push lazy CMD_COMPONENT_INTERN");
                rt.drainServerCommands();
                check(!hasDiagCode(rt.diagnostics(), "CMD_COMPONENT_INTERN_REJECTED"),
                    "lazy CMD_COMPONENT_INTERN not rejected when JVM ID already pinned");
                check(Arrays.equals(cubeWire, rt.componentBridge().lookupBytes(lazyBloodId)),
                    "lazy Blood metaId resolves identical bytes");
                check(Arrays.equals(cubeWire, rt.componentBridge().lookupBytes(postReloadJvmId)),
                    "prior JVM metaId stays resolvable for in-flight commands");
                // Subsequent CMD_DROP_ITEMS using lazyBloodId is NOT voided.
                long lazyDropKey = ((long) chestId28 << 32) | Integer.toUnsignedLong(lazyBloodId);
                byte[] lazyDropPayload = new byte[32];
                ByteBuffer ldb = ByteBuffer.wrap(lazyDropPayload).order(ByteOrder.LITTLE_ENDIAN);
                ldb.putShort(2, (short) 1);
                ldb.putLong(16, lazyDropKey);
                ldb.putLong(24, 1L);
                List<ItemStack> lazyDrops = adapter.resolveDropItemsBatch(lazyDropPayload, 0, 1);
                check(lazyDrops.size() == 1 && ItemStack.isSameItemSameComponents(reloadedCube, lazyDrops.get(0)),
                    "post-reload CMD_DROP_ITEMS with lazy Blood metaId succeeds");
                // Subsequent putMirrorStack upgrades cached JVM ID to the Blood-range ID.
                adapter.putMirrorStack(slotBuf, 0, reloadedCube);
                checkEq(lazyBloodId, slotView.getInt(16),
                    "putMirrorStack upgrades cached JVM metaId to aliased Blood metaId");

                // Transient delta-ring-full rejection stays retryable (not cached in failedPatchCache).
                rt.onDisconnect();
                final boolean[] rejectSink = { true };
                rt.componentBridge().setDeltaSink((ch, id, frame, off, len) -> !rejectSink[0]);
                ItemStack retryPick = new ItemStack(Items.IRON_PICKAXE);
                retryPick.setDamageValue(9);
                checkEq(ComponentInternBridge.META_ID_INVALID, adapter.internItemStackMeta(retryPick),
                    "transient delta sink rejection returns META_ID_INVALID");
                check(!adapter.isPatchCachedAsFailed(retryPick.getComponentsPatch()),
                    "transient delta sink rejection is not cached in failedPatchCache");
                rejectSink[0] = false;
                check(ComponentInternBridge.isJvmMetaId(adapter.internItemStackMeta(retryPick)),
                    "retry succeeds once delta sink accepts again");

                // Issue #329: Mc264ItemDetails.encodeSummary reuses MID1 extraction for entity stacks.
                Mc264ItemDetails.EncodeScratch eexScratch = new Mc264ItemDetails.EncodeScratch();
                byte[] sumBuf = new byte[com.marrow.hostcore.ItemDetailsCodec.SUMMARY_BYTES];
                check(!Mc264ItemDetails.encodeSummary(eexScratch, ItemStack.EMPTY, sumBuf, 0),
                    "i329: empty stack summary returns false");
                ItemStack namedPick = new ItemStack(Items.IRON_PICKAXE);
                namedPick.setDamageValue(17);
                namedPick.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Digger"));
                check(Mc264ItemDetails.encodeSummary(eexScratch, namedPick, sumBuf, 0),
                    "i329: named damaged pickaxe summary encodes");
                ByteBuffer sv = ByteBuffer.wrap(sumBuf).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(1, sv.getInt(0), "i329: pickaxe maxStack");
                checkEq(17, sv.getInt(4), "i329: pickaxe damage");
                checkEq(namedPick.getMaxDamage(), sv.getInt(8), "i329: pickaxe maxDamage");
                checkEq(com.marrow.hostcore.ItemDetailsCodec.FLAG_CUSTOM_NAME, sv.getInt(12),
                    "i329: pickaxe FLAG_CUSTOM_NAME");
                testCustomDataSnbt();
                String plain = Mc264ItemDetails.componentPlain(
                    net.minecraft.network.chat.Component.literal("Wolfie").withStyle(ChatFormatting.GOLD),
                    com.marrow.hostcore.EntityExtrasCodec.MAX_CUSTOM_NAME_BYTES
                );
                checkEq("Wolfie", plain, "i329: componentPlain strips style");

                adapter.uninstall();
                check(rt.componentSerializer() == null, "serializer cleared on uninstall");
                check(!rt.hasModernComponentPatchBridge(), "patch bridge false after uninstall");
            } finally {
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }

        private static void testIssue489PlayerSlotChurnAndMirrorOwnership() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-i489-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                adapter.install();
                ComponentInternBridge bridge = rt.componentBridge();
                ComponentInternBridge peer = new ComponentInternBridge();
                bridge.setDeltaSink((ch, id, frame, off, len) -> {
                    int applied = peer.applyInternDelta(frame, off, len);
                    if (applied != id) {
                        throw new AssertionError("i489: peer MCD1 mismatch expected=" + id + " got=" + applied);
                    }
                    return true;
                });

                byte[] slotBuf = new byte[PlayerInvSync.PLAYER_SLOT_BYTES];
                long p1 = 101L;
                long p2 = 102L;
                long stickHash = hashOf(Items.STICK);

                // Two players holding the same patched stack share one meta_id with balanced refCount == 2.
                ItemStack held = new ItemStack(Items.DIAMOND_SWORD);
                held.set(DataComponents.CUSTOM_NAME, Component.literal("keeper"));
                int heldId = adapter.putServerPlayerMirrorSlot(p1, 1, held, slotBuf, 0);
                int heldId2 = adapter.putServerPlayerMirrorSlot(p2, 1, held.copy(), slotBuf, 0);
                checkEq(heldId, heldId2, "i489: identical stack deduplicates across players");
                checkEq(2, bridge.refCount(heldId), "i489: cache hit increments owned refCount to 2");
                // Re-mirroring the same slot keeps refCount balanced at 2.
                checkEq(heldId, adapter.putServerPlayerMirrorSlot(p1, 1, held, slotBuf, 0), "i489: repeat slot same id");
                checkEq(2, bridge.refCount(heldId), "i489: repeat mirror keeps refCount == 2");
                // Player 2 disconnects -> refCount drops 2 -> 1 (still pinned by player 1).
                adapter.releaseServerPlayerInvMeta(p2);
                checkEq(1, bridge.refCount(heldId), "i489: p2 disconnect releases only p2 ref");

                // Mod-owned CMD_COMPONENT_INTERN stays pinned across all churn.
                int modPinnedId = 0x8000_0489;
                byte[] modMcp1 = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME,
                        "pinned-by-mod".getBytes(StandardCharsets.UTF_8))));
                byte[] ciPayload = HostCoreRuntime.encodeComponentInternPayload(modPinnedId, 0, modMcp1);
                byte[] ciRec = HostCoreRuntime.encodeCommandRecord(
                    HostAbi.CMD_COMPONENT_INTERN, 0, ciPayload, 0, ciPayload.length);
                check(rt.rings().serverCmd.tryPush(ciRec), "i489: push mod CMD_COMPONENT_INTERN");
                rt.onServerTick();

                // Put 70,000 differently named real 26.4.1 ItemStacks through player 1's slot 0.
                final int total = 70_000;
                int firstId = 0;
                int lastId = 0;
                int prevId = heldId;
                ItemStack churn = new ItemStack(Items.STICK);
                for (int i = 0; i < total; i++) {
                    churn.set(DataComponents.CUSTOM_NAME, Component.literal("n" + i));
                    int mid = adapter.putServerPlayerMirrorSlot(p1, 0, churn, slotBuf, 0);
                    if (!ComponentInternBridge.isJvmMetaId(mid) || mid <= prevId) {
                        throw new AssertionError("FAIL: replacement " + i + " mirrored invalid meta_id=" + mid
                            + " (entries=" + bridge.size() + ", pinned=" + bridge.pinnedCount()
                            + ", unreferenced=" + bridge.unreferencedCount() + ")");
                    }
                    if (i == 0) {
                        firstId = mid;
                    }
                    lastId = mid;
                    prevId = mid;
                    if ((i + 1) % 250 == 0) {
                        rt.onServerTick();
                    }
                }
                check(!hasDiagCode(rt.diagnostics(), "MCP1_INTERN_REJECTED"),
                    "i489: zero MCP1_INTERN_REJECTED across 70,000 named items");
                checkEq(ComponentInternBridge.DEFAULT_MAX_ENTRIES, bridge.size(), "i489: table capped at 65,536");
                checkEq(3, bridge.pinnedCount(), "i489: only held + mod-pinned + latest slot 0 pinned");
                checkEq(1, bridge.refCount(heldId), "i489: held slot still pinned");
                checkEq(1, bridge.refCount(modPinnedId), "i489: mod-pinned still pinned");
                checkEq(1, bridge.refCount(lastId), "i489: latest slot 0 pinned");
                check(!bridge.contains(firstId) && !peer.contains(firstId), "i489: first item evicted on host and peer");
                checkEq(ComponentInternBridge.DEFAULT_MAX_ENTRIES - 1, peer.size(), "i489: peer tracks live JVM entries");

                // Latest slot item and held item still validate and decode; evicted firstId fails closed.
                byte[] okLast = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, stickHash, p1, lastId);
                PlayerInvSync.ValidatedCommand okCmd = PlayerInvSync.validateCommand(
                    HostAbi.CMD_SET_PLAYER_SLOT, p1, okLast, 0, okLast.length, bridge, 64);
                check(okCmd.rejectReason() == PlayerInvSync.RejectReason.NONE
                    && adapter.resolveInventoryCommandStack(okCmd, "I489_OK") != null,
                    "i489: 70,000th item remains movable");
                byte[] staleCmd = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, stickHash, p1, firstId);
                checkEq(PlayerInvSync.RejectReason.UNKNOWN_META_ID,
                    PlayerInvSync.validateCommand(
                        HostAbi.CMD_SET_PLAYER_SLOT, p1, staleCmd, 0, staleCmd.length, bridge, 64).rejectReason(),
                    "i489: evicted meta_id fails closed");

                // Owned mirror upgrades JVM ID -> Blood alias without dropping mod's pin when slot clears.
                ItemStack aliased = new ItemStack(Items.PAPER);
                aliased.set(DataComponents.CUSTOM_NAME, Component.literal("alias-me"));
                int aliasJvm = adapter.putServerPlayerMirrorSlot(p1, 2, aliased, slotBuf, 0);
                checkEq(1, bridge.refCount(aliasJvm), "i489: aliasJvm owned by slot 2");
                byte[] aliasWire = bridge.lookupBytes(aliasJvm);
                int aliasBlood = 0x8000_0777;
                check(bridge.insertWithId(aliasBlood, aliasWire, 0, aliasWire.length), "i489: bind Blood alias");
                int upgraded = adapter.putServerPlayerMirrorSlot(p1, 2, aliased, slotBuf, 0);
                checkEq(aliasBlood, upgraded, "i489: owned slot upgrades to Blood alias");
                checkEq(2, bridge.refCount(aliasBlood), "i489: Blood alias has mod + mirror refs");
                checkEq(0, bridge.refCount(aliasJvm), "i489: old JVM alias released into grace");
                check(bridge.contains(aliasJvm), "i489: old JVM alias still live in grace");
                adapter.putServerPlayerMirrorSlot(p1, 2, ItemStack.EMPTY, slotBuf, 0);
                checkEq(1, bridge.refCount(aliasBlood), "i489: clearing slot keeps mod's Blood pin");

                // Player 1 disconnect releases heldId and lastId, leaving only the 2 mod-pinned entries.
                adapter.releaseServerPlayerInvMeta(p1);
                checkEq(0, bridge.refCount(heldId), "i489: p1 disconnect releases heldId");
                checkEq(0, bridge.refCount(lastId), "i489: p1 disconnect releases lastId");
                checkEq(2, bridge.pinnedCount(), "i489: only mod-pinned entries remain after disconnect");

                // Container port mirror owns and releases patched slot refs on replace and removal.
                net.minecraft.world.SimpleContainer chest = new net.minecraft.world.SimpleContainer(2);
                ItemStack c1 = new ItemStack(Items.BOOK);
                c1.set(DataComponents.CUSTOM_NAME, Component.literal("chest-1"));
                ItemStack c2 = new ItemStack(Items.BOOK);
                c2.set(DataComponents.CUSTOM_NAME, Component.literal("chest-2"));
                chest.setItem(0, c1);
                check(adapter.publishPortFace(0, 1234L, com.marrow.hostcore.PortMirrorContainer.FACE_NONE,
                    null, chest, null, false), "i489: publish chest c1");
                int c1Id = adapter.internItemStackMeta(c1);
                checkEq(1, bridge.refCount(c1Id), "i489: port mirror pins c1 (transient lookup does not bump)");
                chest.setItem(0, c2);
                check(adapter.publishPortFace(0, 1234L, com.marrow.hostcore.PortMirrorContainer.FACE_NONE,
                    null, chest, null, false), "i489: publish chest c2");
                int c2Id = adapter.internItemStackMeta(c2);
                checkEq(0, bridge.refCount(c1Id), "i489: replacing chest slot releases c1");
                checkEq(1, bridge.refCount(c2Id), "i489: port mirror pins c2");
                check(adapter.publishPortFace(0, 1234L, com.marrow.hostcore.PortMirrorContainer.FACE_NONE,
                    null, null, null, false), "i489: remove chest port");
                checkEq(0, bridge.refCount(c2Id), "i489: removing chest port releases c2");

                // World reset epoch guard: releasing old player slot after onDisconnect does not touch new ID 1.
                ItemStack preReset = new ItemStack(Items.APPLE);
                preReset.set(DataComponents.CUSTOM_NAME, Component.literal("pre-reset"));
                adapter.putServerPlayerMirrorSlot(p1, 0, preReset, slotBuf, 0);
                rt.onDisconnect();
                peer.clear();
                ItemStack postReset = new ItemStack(Items.BREAD);
                postReset.set(DataComponents.CUSTOM_NAME, Component.literal("post-reset"));
                int postId = adapter.putServerPlayerMirrorSlot(p2, 0, postReset, slotBuf, 0);
                checkEq(1, postId, "i489: post-reset starts at ID 1");
                adapter.releaseServerPlayerInvMeta(p1);
                checkEq(1, bridge.refCount(postId), "i489: stale pre-reset release does not touch new ID 1");

                // uninstall() releases all remaining owned mirror refs.
                adapter.uninstall();
                checkEq(0, bridge.refCount(postId), "i489: uninstall releases owned mirror ref");
                checkEq(0, bridge.pinnedCount(), "i489: zero pinned entries after uninstall");
            } finally {
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }

        private static NativeBackend boundBackend() {
            NativeBackend memory = NativeBackend.create();
            return (NativeBackend) Proxy.newProxyInstance(
                NativeBackend.class.getClassLoader(), new Class<?>[] { NativeBackend.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "backendName", "hostCapBit", "allocAligned", "allocateAligned" -> method.invoke(memory, args);
                    case "bind", "isBound" -> true;
                    case "abiVersion" -> HostAbi.ABI_VERSION;
                    case "query" -> -1L;
                    default -> {
                        Class<?> type = method.getReturnType();
                        yield type == int.class ? (Object) 0
                            : type == long.class ? (Object) 0L
                            : type == boolean.class ? (Object) false : null;
                    }
                });
        }

        private static Level bareLevel() throws Exception {
            Class<?> unsafe = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field unsafeField = unsafe.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            // ClientLevel inherits Level's simple entity-ID counter without needing a ServerChunkCache.
            return (Level) unsafe.getMethod("allocateInstance", Class.class)
                .invoke(unsafeField.get(null), Class.forName("net.minecraft.client.multiplayer.ClientLevel"));
        }

        private static ArmorStand armorStand(Level level, int id) {
            ArmorStand stand = new ArmorStand(EntityTypes.ARMOR_STAND, level);
            stand.setId(id);
            return stand;
        }

        private static ItemStack uniqueHead(int seed, int bytes) {
            CompoundTag skin = new CompoundTag();
            skin.putString("texture", seed + "x".repeat(bytes));
            ItemStack head = new ItemStack(Items.PLAYER_HEAD);
            head.set(DataComponents.CUSTOM_DATA, CustomData.of(skin));
            return head;
        }

        private static ByteBuffer nextFrame(DualSpscRing ring) {
            byte[] frame = ring.tryPop();
            return frame == null ? null : ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        }

        private static void testEntityArmorTrackingAndOwnership() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-armor-test-");
            HostCoreRuntime rt = new HostCoreRuntime(boundBackend(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "armor: runtime initialized");
                Mc264Adapter adapter = new Mc264Adapter(rt);
                adapter.install();
                ComponentInternBridge bridge = rt.componentBridge();
                Mc264EntityExtras.Tracker tracker = new Mc264EntityExtras.Tracker(true);
                Level level = bareLevel();
                ArmorStand stand = armorStand(level, 501);
                List<Entity> world = new ArrayList<>(List.of(stand));
                int item = EntityExtrasCodec.HEADER_BYTES + EntityExtrasCodec.RECORD_HEADER_BYTES
                    + EntityExtrasCodec.UUID_BYTES;
                int mask = EntityExtrasCodec.HEADER_BYTES + 9;

                // 1. Head-only worn item acquires exactly one owned meta_id reference.
                stand.setItemSlot(EquipmentSlot.HEAD, uniqueHead(1, 100));
                tracker.sync(world, adapter, rt, 1);
                DualSpscRing ring = DualSpscRing.attach(rt.entityMirrorRing());
                ByteBuffer frame = nextFrame(ring);
                check(frame != null, "armor: head-only frame published");
                checkEq(item + 1 + EntityExtrasCodec.ITEM_BYTES, frame.capacity(), "armor: head-only frame size");
                checkEq(EntityExtrasCodec.HAS_UUID | EntityExtrasCodec.HAS_WORN_ITEMS, frame.get(mask) & 0xFF,
                    "armor: head-only mask");
                checkEq(1 << 5, frame.get(item) & 0xFF, "armor: head-only slots");
                checkEq(adapter.itemHash(Items.PLAYER_HEAD), frame.getLong(item + 1), "armor: head item");
                int headMeta = frame.getInt(item + 17);
                check(ComponentInternBridge.isJvmMetaId(headMeta), "armor: head metaId interned");
                checkEq(1, bridge.refCount(headMeta), "armor: head metaId owned once");
                checkEq(1, bridge.pinnedCount(), "armor: only head pinned");

                // 2. Unchanged stand sends nothing and keeps refCount balanced.
                tracker.sync(world, adapter, rt, 2);
                check(nextFrame(ring) == null, "armor: unchanged stand sends nothing");
                checkEq(1, bridge.refCount(headMeta), "armor: unchanged head stays refCount 1");

                // 3. Equip main hand plus every worn slot; existing head refCount stays 1.
                stand.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK, 3));
                stand.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
                stand.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
                ItemStack chestplate = new ItemStack(Items.IRON_CHESTPLATE);
                stand.setItemSlot(EquipmentSlot.CHEST, chestplate);
                stand.setItemSlot(EquipmentSlot.BODY, new ItemStack(Items.WOLF_ARMOR));
                stand.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
                tracker.sync(world, adapter, rt, 3);
                frame = nextFrame(ring);
                check(frame != null, "armor: full frame published");
                checkEq(adapter.itemHash(Items.STICK), frame.getLong(item), "armor: main hand");
                int worn = item + EntityExtrasCodec.ITEM_BYTES;
                checkEq(0xFC, frame.get(worn) & 0xFF, "armor: every worn slot");
                Item[] order = {
                    Items.IRON_BOOTS, Items.IRON_LEGGINGS, Items.IRON_CHESTPLATE, Items.PLAYER_HEAD,
                    Items.WOLF_ARMOR, Items.SADDLE
                };
                checkEq(worn + 1 + order.length * EntityExtrasCodec.ITEM_BYTES, frame.capacity(),
                    "armor: full frame size");
                for (int i = 0; i < order.length; i++) {
                    checkEq(adapter.itemHash(order[i]), frame.getLong(worn + 1 + i * EntityExtrasCodec.ITEM_BYTES),
                        "armor: slot order " + i);
                }
                checkEq(1, bridge.refCount(headMeta), "armor: re-encoded head stays refCount 1");

                // 4. Live durability mutation updates summary and replaces worn meta_id without leaking.
                chestplate.setDamageValue(7);
                tracker.sync(world, adapter, rt, 4);
                frame = nextFrame(ring);
                check(frame != null, "armor: damaged chestplate frame published");
                int chestOff = worn + 1 + 2 * EntityExtrasCodec.ITEM_BYTES;
                checkEq(7, frame.getInt(chestOff + PlayerInvSync.PLAYER_SLOT_BYTES + 4),
                    "armor: worn piece damage follows the live stack");
                int chestMeta1 = frame.getInt(chestOff + 16);
                check(ComponentInternBridge.isJvmMetaId(chestMeta1), "armor: damaged chest metaId interned");
                checkEq(1, bridge.refCount(chestMeta1), "armor: damaged chest pinned once");
                checkEq(1, bridge.refCount(headMeta), "armor: head still pinned once");

                chestplate.setDamageValue(12);
                tracker.sync(world, adapter, rt, 5);
                frame = nextFrame(ring);
                check(frame != null, "armor: second damage frame published");
                int chestMeta2 = frame.getInt(chestOff + 16);
                check(chestMeta2 != chestMeta1, "armor: new damage yields distinct metaId");
                checkEq(0, bridge.refCount(chestMeta1), "armor: replaced worn metaId released");
                checkEq(1, bridge.refCount(chestMeta2), "armor: latest worn metaId pinned once");

                // 5. Stripping all slots emits UUID-only record and releases every owned worn meta_id.
                for (EquipmentSlot slot : EquipmentSlot.VALUES) {
                    stand.setItemSlot(slot, ItemStack.EMPTY);
                }
                tracker.sync(world, adapter, rt, 6);
                frame = nextFrame(ring);
                check(frame != null, "armor: stripped frame published");
                checkEq(item, frame.capacity(), "armor: stripped stand is UUID only");
                checkEq(EntityExtrasCodec.HAS_UUID, frame.get(mask) & 0xFF, "armor: stripped mask");
                checkEq(0, bridge.refCount(headMeta), "armor: stripped head released");
                checkEq(0, bridge.refCount(chestMeta2), "armor: stripped chest released");
                checkEq(0, bridge.pinnedCount(), "armor: zero pinned after stripping");

                // 6. Burst of 300 unique 1.5 KB player heads stays inside the delta ring and releases cleanly.
                testHeadBurstStaysInsideDeltaRing(adapter, rt, tracker, level, ring);

                // 7. World reset epoch guard: stale tracker.resetLocal() after onDisconnect keeps new ID 1 pinned.
                rt.onDisconnect();
                tracker.resetLocal();
                ArmorStand epochStand = armorStand(level, 601);
                epochStand.setItemSlot(EquipmentSlot.HEAD, uniqueHead(601, 40));
                tracker.sync(List.of(epochStand), adapter, rt, 200);
                ByteBuffer epochFrame = nextFrame(ring);
                check(epochFrame != null, "armor: pre-reset frame published");
                checkEq(1, epochFrame.getInt(item + 17), "armor: pre-reset head got ID 1");
                while (nextFrame(ring) != null) {
                    // drain
                }
                checkEq(1, bridge.pinnedCount(), "armor: pre-reset head pinned");
                rt.onDisconnect();
                byte[] slotBuf = new byte[PlayerInvSync.PLAYER_SLOT_BYTES];
                ItemStack post = new ItemStack(Items.BREAD);
                post.set(DataComponents.CUSTOM_NAME, Component.literal("post-reset-armor"));
                int postId = adapter.putServerPlayerMirrorSlot(99L, 0, post, slotBuf, 0);
                checkEq(1, postId, "armor: post-reset starts at ID 1");
                tracker.resetLocal();
                checkEq(1, bridge.refCount(postId), "armor: stale resetLocal does not drop new ID 1");
                adapter.uninstall();
                checkEq(0, bridge.pinnedCount(), "armor: zero pinned after uninstall");
            } finally {
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }

        private static void testHeadBurstStaysInsideDeltaRing(
            Mc264Adapter adapter, HostCoreRuntime rt, Mc264EntityExtras.Tracker tracker, Level level, DualSpscRing ring
        ) {
            ComponentInternBridge bridge = rt.componentBridge();
            long[] tickBytes = new long[1];
            int[] rejected = new int[1];
            bridge.setDeltaSink((channel, id, delta, off, len) -> {
                if (tickBytes[0] + len > HostCoreRuntime.COMPONENT_DELTA_RING_CAPACITY) {
                    rejected[0]++;
                    return false;
                }
                tickBytes[0] += len;
                return true;
            });
            int stands = 300;
            List<Entity> lobby = new ArrayList<>();
            for (int i = 0; i < stands; i++) {
                ArmorStand stand = armorStand(level, 1000 + i);
                stand.setItemSlot(EquipmentSlot.HEAD, uniqueHead(1000 + i, 1500));
                lobby.add(stand);
            }
            // Append an unarmored stand after the burst: it must not wait behind the component-delta cap.
            ArmorStand bare = armorStand(level, 9999);
            long bareEid = Mc264Adapter.liveEntityId(9999);
            lobby.add(bare);

            Map<Long, Integer> metaByEntity = new HashMap<>();
            boolean bareSeenOnTick1 = false;
            int sent = 0;
            int ticks = 0;
            while (metaByEntity.size() < stands && ticks < 40) {
                ticks++;
                tickBytes[0] = 0L;
                tracker.sync(lobby, adapter, rt, 100 + ticks);
                for (ByteBuffer frame = nextFrame(ring); frame != null; frame = nextFrame(ring)) {
                    int pos = EntityExtrasCodec.HEADER_BYTES;
                    for (int r = frame.getInt(8); r > 0; r--) {
                        long eid = frame.getLong(pos);
                        byte op = frame.get(pos + 8);
                        int recMask = frame.get(pos + 9) & 0xFF;
                        if (op == EntityExtrasCodec.OP_REMOVE) {
                            pos += EntityExtrasCodec.RECORD_HEADER_BYTES;
                            continue;
                        }
                        if ((recMask & EntityExtrasCodec.HAS_WORN_ITEMS) == 0) {
                            if (eid == bareEid && ticks == 1) {
                                bareSeenOnTick1 = true;
                            }
                            pos += EntityExtrasCodec.RECORD_HEADER_BYTES + EntityExtrasCodec.UUID_BYTES;
                            continue;
                        }
                        int stack = pos + EntityExtrasCodec.RECORD_HEADER_BYTES + EntityExtrasCodec.UUID_BYTES + 1;
                        metaByEntity.put(eid, frame.getInt(stack + 16));
                        sent++;
                        pos = stack + EntityExtrasCodec.ITEM_BYTES;
                    }
                }
            }
            check(bareSeenOnTick1, "burst: unarmored entity is not stalled by delta cap");
            checkEq(stands, metaByEntity.size(), "burst: every stand arrives");
            checkEq(stands, sent, "burst: each stand is sent once");
            checkEq(0, rejected[0], "burst: no head overflows the delta ring");
            check(ticks > 1 && ticks <= 10, "burst: spread over a few ticks, took " + ticks);
            checkEq(stands, bridge.pinnedCount(), "burst: every mirrored head is pinned once");
            for (int meta : metaByEntity.values()) {
                check(ComponentInternBridge.isJvmMetaId(meta), "burst: head keeps a usable metaId");
                checkEq(1, bridge.refCount(meta), "burst: head refCount is 1");
            }
            // Removing all stands releases every owned worn-item reference.
            tracker.sync(List.of(), adapter, rt, 150);
            while (nextFrame(ring) != null) {
                // drain OP_REMOVE frames
            }
            checkEq(0, bridge.pinnedCount(), "burst: removing all stands releases every head ref");
            bridge.setDeltaSink(null);
        }

        private static String snbtOf(String customData, boolean[] tooLarge) throws Exception {
            ItemStack stack = new ItemStack(Items.STICK);
            stack.set(DataComponents.CUSTOM_DATA,
                CustomData.of(net.minecraft.nbt.TagParser.parseCompoundFully(customData)));
            return Mc264ItemDetails.customDataSnbt(stack, tooLarge);
        }

        private static String snbtOfTag(CompoundTag tag, boolean[] tooLarge) {
            ItemStack stack = new ItemStack(Items.STICK);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            return Mc264ItemDetails.customDataSnbt(stack, tooLarge);
        }

        private static void testCustomDataSnbt() throws Exception {
            boolean[] tooLarge = new boolean[1];
            check(Mc264ItemDetails.customDataSnbt(new ItemStack(Items.STICK), tooLarge) == null && !tooLarge[0],
                "no custom data");
            checkEq("{}", snbtOf("{}", tooLarge), "empty compound stays apart from none");
            check(!tooLarge[0], "empty compound not too large");
            // The same text is parsed by "parse_snbt reads custom data as the host writes it" in packages/core/nbt.
            checkEq(
                "{\"a b\":[B;1b,-2b],\"i\":[I;1,-2],\"id\":\"say \\\"hi\\\" \\\\ \u5251 \\u0001\","
                    + "\"l\":[L;3L],\"mixed\":[{\"\":1},{\"\":\"two\"},{\"k\":2s}],\"n\":{\"d\":1.5d,\"f\":0.1f}}",
                snbtOf("{n:{f:0.1f,d:1.5d},id:'say \"hi\" \\\\ \u5251 \\x01',mixed:[1,'two',{k:2s}],"
                    + "l:[L;3L],i:[I;1,-2],'a b':[B;1b,-2b]}", tooLarge),
                "keys sorted, strings escaped, mixed list wrapped");
            check(!tooLarge[0], "sample compound not too large");

            // Exact Marrow wrapper keys are stripped without mutating the live stack; unrelated keys stay.
            checkEq(null, snbtOf("{'marrow:mcp1':[B;1b],marrow_mcp1:[B;1b],marrow_rs_mcp1:[B;1b],"
                + "marrow_eio_mcp1:[B;1b],marrow_lio_mcp1:[B;1b],marrow_mek_mcp1:[B;1b]}", tooLarge),
                "Marrow's own entries are not the server's");
            check(!tooLarge[0], "stripped-only compound is absent, not too large");
            checkEq("{\"marrow_other_mcp1\":1}", snbtOf("{marrow_other_mcp1:1}", tooLarge),
                "non-wrapper marrow_*_mcp1 key preserved");
            ItemStack live = new ItemStack(Items.STICK);
            CompoundTag liveTag = new CompoundTag();
            liveTag.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, new byte[] { 1 });
            liveTag.putString("id", "X");
            live.set(DataComponents.CUSTOM_DATA, CustomData.of(liveTag));
            checkEq("{\"id\":\"X\"}", Mc264ItemDetails.customDataSnbt(live, tooLarge),
                "server entry beside Marrow's own");
            check(live.get(DataComponents.CUSTOM_DATA).copyTag()
                .contains(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG),
                "customDataSnbt does not mutate live ItemStack custom_data");

            // Single-empty-key compound inside a compound list is wrapped unambiguously, matching binary NBT.
            CompoundTag wrapRoot = new CompoundTag();
            net.minecraft.nbt.ListTag wrapList = new net.minecraft.nbt.ListTag();
            CompoundTag singleEmpty = new CompoundTag();
            singleEmpty.putInt("", 1);
            CompoundTag twoKeys = new CompoundTag();
            twoKeys.putInt("", 1);
            twoKeys.putInt("a", 2);
            wrapList.add(singleEmpty);
            wrapList.add(new CompoundTag());
            wrapList.add(twoKeys);
            wrapRoot.put("w", wrapList);
            checkEq("{\"w\":[{\"\":{\"\":1}},{},{\"\":1,\"a\":2}]}",
                snbtOfTag(wrapRoot, tooLarge), "wrapper compound preserved");

            // Control chars (including NUL and DEL), valid surrogate pairs, unpaired surrogates, and special floats.
            CompoundTag edge = new CompoundTag();
            edge.putString("s", "\u0000\n\r\t\u001f\u007f\uD83D\uDD25\uD800\uDC00\uD800x\uDC00");
            edge.putFloat("fnan", Float.NaN);
            edge.putFloat("finf", Float.POSITIVE_INFINITY);
            edge.putFloat("fninf", Float.NEGATIVE_INFINITY);
            @SuppressWarnings("removal")
            Tag negZeroF = new net.minecraft.nbt.FloatTag(-0.0f);
            edge.put("fnz", negZeroF);
            edge.putFloat("fmin", Float.MIN_VALUE);
            edge.putFloat("fmax", Float.MAX_VALUE);
            edge.putDouble("dnan", Double.NaN);
            edge.putDouble("dinf", Double.POSITIVE_INFINITY);
            edge.putDouble("dninf", Double.NEGATIVE_INFINITY);
            @SuppressWarnings("removal")
            Tag negZeroD = new net.minecraft.nbt.DoubleTag(-0.0d);
            edge.put("dnz", negZeroD);
            edge.putDouble("dmin", Double.MIN_VALUE);
            edge.putDouble("dmax", Double.MAX_VALUE);
            edge.putDouble("dsci", 1.0e-5d);
            checkEq(
                "{\"dinf\":Infinityd,\"dmax\":1.7976931348623157E308d,\"dmin\":4.9E-324d,"
                    + "\"dnan\":NaNd,\"dninf\":-Infinityd,\"dnz\":-0.0d,\"dsci\":1.0E-5d,"
                    + "\"finf\":Infinityf,\"fmax\":3.4028235E38f,\"fmin\":1.4E-45f,"
                    + "\"fnan\":NaNf,\"fninf\":-Infinityf,\"fnz\":-0.0f,"
                    + "\"s\":\"\\u0000\\u000a\\u000d\\u0009\\u001f\\u007f\uD83D\uDD25\uD800\uDC00?x?\"}",
                snbtOfTag(edge, tooLarge), "escapes, surrogates, and float/double edge cases");
            check(!tooLarge[0], "edge compound fits");

            // EndTag fails closed instead of emitting unquoted END.
            CompoundTag withEnd = new CompoundTag();
            withEnd.put("bad", net.minecraft.nbt.EndTag.INSTANCE);
            check(snbtOfTag(withEnd, tooLarge) == null && tooLarge[0], "EndTag fails closed");

            // UTF-8 byte budget enforced strictly (arrays, escaped control-char strings, and 3-byte CJK).
            int max = ItemDetailsCodec.MAX_TOTAL_TEXT_BYTES;
            check(snbtOf("{big:[I;" + "1,".repeat(200_000) + "1]}", tooLarge) == null && tooLarge[0],
                "huge int array rejected as too large");
            CompoundTag ctrlBomb = new CompoundTag();
            ctrlBomb.putString("k", "\u0001".repeat(6_000)); // 36,000 escaped UTF-8 bytes
            check(snbtOfTag(ctrlBomb, tooLarge) == null && tooLarge[0],
                "control-char expansion rejected inside quoted string");
            CompoundTag cjkExact = new CompoundTag();
            // {"k":"..."} overhead is 8 bytes; 10920 * 3 + 8 = 32768 exact.
            cjkExact.putString("k", "\u4E2D".repeat((max - 8) / 3));
            String cjkOk = snbtOfTag(cjkExact, tooLarge);
            check(cjkOk != null && !tooLarge[0]
                && cjkOk.getBytes(StandardCharsets.UTF_8).length == max,
                "exact 32 KiB UTF-8 CJK compound fits");
            CompoundTag cjkOver = new CompoundTag();
            cjkOver.putString("k", "\u4E2D".repeat((max - 8) / 3 + 1));
            check(snbtOfTag(cjkOver, tooLarge) == null && tooLarge[0],
                "32 KiB + 3 UTF-8 CJK compound rejected early");

            // Nesting depth cap: 64 containers fit, 65 and 512 fail closed as too large.
            for (int depth : new int[] { Mc264ItemDetails.MAX_CUSTOM_DATA_DEPTH,
                Mc264ItemDetails.MAX_CUSTOM_DATA_DEPTH + 1, 512 }) {
                CompoundTag cur = new CompoundTag();
                cur.putInt("v", 1);
                for (int d = 1; d < depth; d++) {
                    CompoundTag outer = new CompoundTag();
                    outer.put("a", cur);
                    cur = outer;
                }
                String res = snbtOfTag(cur, tooLarge);
                if (depth <= Mc264ItemDetails.MAX_CUSTOM_DATA_DEPTH) {
                    check(res != null && !tooLarge[0], "depth " + depth + " accepted");
                } else {
                    check(res == null && tooLarge[0], "depth " + depth + " rejected as too large");
                }
            }
        }

        private static void testItemTooltipsStaticAndDynamic() throws Exception {
            Mc264ItemTooltips.clearStaticTooltips();
            Mc264ItemTooltips.reset();
            try {
                Item sword = net.minecraft.world.item.Items.IRON_SWORD;
                Item apple = net.minecraft.world.item.Items.APPLE;
                ItemStack stackA = new ItemStack(sword, 1);
                ItemStack crafted = new ItemStack(sword, 1);
                check(ItemStack.isSameItemSameComponents(stackA, crafted), "baseline stacks match");
                check(!stackA.has(DataComponents.LORE) || stackA.get(DataComponents.LORE).lines().isEmpty(),
                    "baseline stack has no lore");

                // 1. Static MTTP lines: default gray, RGB + italic/bold, explicit black, no LORE mutation.
                Mc264ItemTooltips.setStaticTooltips(sword, List.of(
                    new com.marrow.hostcore.McntDefs.ItemTooltipLine("tooltip.demo.desc", 0, 0),
                    new com.marrow.hostcore.McntDefs.ItemTooltipLine(
                        "tooltip.demo.accent", 0x55FFFF,
                        com.marrow.hostcore.McntDefs.ITEM_TOOLTIP_FLAG_ITALIC
                            | com.marrow.hostcore.McntDefs.ITEM_TOOLTIP_FLAG_BOLD),
                    new com.marrow.hostcore.McntDefs.ItemTooltipLine(
                        "tooltip.demo.black", 0,
                        com.marrow.hostcore.McntDefs.ITEM_TOOLTIP_FLAG_HAS_COLOR
                            | com.marrow.hostcore.McntDefs.ITEM_TOOLTIP_FLAG_UNDERLINED
                            | com.marrow.hostcore.McntDefs.ITEM_TOOLTIP_FLAG_STRIKETHROUGH)
                ));
                java.util.ArrayList<Component> out = new java.util.ArrayList<>();
                net.minecraft.world.item.component.TooltipDisplay shown =
                    net.minecraft.world.item.component.TooltipDisplay.DEFAULT;
                Mc264ItemTooltips.onAfterAppendHoverText(
                    stackA, shown, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.size() == 3, "static tooltip emitted 3 lines");
                check(out.get(0).getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc0
                    && "tooltip.demo.desc".equals(tc0.getKey()), "static line 0 is translatable");
                check(out.get(0).getStyle().getColor() != null
                    && out.get(0).getStyle().getColor().getValue() == 0xAAAAAA,
                    "static line 0 defaults to vanilla GRAY");
                check(!out.get(0).getStyle().isItalic(), "static line 0 is not forced italic");
                check(out.get(1).getStyle().getColor().getValue() == 0x55FFFF
                    && out.get(1).getStyle().isItalic() && out.get(1).getStyle().isBold(),
                    "static line 1 RGB + italic + bold");
                check(out.get(2).getStyle().getColor().getValue() == 0x000000
                    && out.get(2).getStyle().isUnderlined() && out.get(2).getStyle().isStrikethrough(),
                    "static line 2 explicit black + underlined + strikethrough");
                check(ItemStack.isSameItemSameComponents(stackA, crafted),
                    "static tooltip does not mutate DataComponents.LORE or break stacking");

                // hideTooltip suppresses static and dynamic lines in normal mode, not in creative mode.
                net.minecraft.world.item.component.TooltipDisplay hidden =
                    new net.minecraft.world.item.component.TooltipDisplay(
                        false, true, new java.util.LinkedHashSet<>());
                out.clear();
                Mc264ItemTooltips.onAfterAppendHoverText(
                    stackA, hidden, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.isEmpty(), "hideTooltip suppresses static lines in NORMAL");
                Mc264ItemTooltips.onAfterAppendHoverText(
                    stackA, hidden, net.minecraft.world.item.TooltipFlag.NORMAL.asCreative(), out::add);
                check(out.size() == 3, "creative flag still shows static lines");

                // Snapshot / restore for registry append rollback.
                Map<Item, Component[]> snap = Mc264ItemTooltips.snapshotStaticTooltips();
                Mc264ItemTooltips.setStaticTooltips(apple, List.of(
                    new com.marrow.hostcore.McntDefs.ItemTooltipLine("tooltip.demo.apple", 0, 0)));
                Mc264ItemTooltips.restoreStaticTooltips(snap);
                out.clear();
                Mc264ItemTooltips.onAfterAppendHoverText(
                    new ItemStack(apple, 1), shown, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.isEmpty(), "restoreStaticTooltips rolls back appended item");

                // 2. Dynamic MTL1 lines: bound to exact (item, components, count), render thread only, inside Gui extract.
                ItemStack apple2 = new ItemStack(apple, 2);
                byte[] lit = "Nutrition: +4".getBytes(StandardCharsets.UTF_8);
                byte[] key = "tooltip.demo.shift".getBytes(StandardCharsets.UTF_8);
                int mtlLen = com.marrow.hostcore.HudBridgeCodec.MTL1_HEADER_BYTES
                    + 3 * com.marrow.hostcore.HudBridgeCodec.MTL1_LINE_HEADER_BYTES + lit.length + key.length;
                byte[] mtl = new byte[mtlLen];
                ByteBuffer mb = ByteBuffer.wrap(mtl).order(ByteOrder.LITTLE_ENDIAN);
                mb.putInt(com.marrow.hostcore.HudBridgeCodec.MTL1_MAGIC).putInt(3).putLong(77L);
                mb.putInt(0xFFAA00).putInt(0).putInt(lit.length).put(lit);
                mb.putInt(0).putInt(0).putInt(0);
                mb.putInt(0).putInt(com.marrow.hostcore.HudBridgeCodec.TOOLTIP_LINE_TRANSLATABLE).putInt(key.length).put(key);
                // Mismatched seq rejected.
                check(!Mc264ItemTooltips.applyDecodedPacket(mtl, mtlLen, 1L, 78L, apple2.copy(), 2),
                    "stale MTL1 seq rejected");
                check(Mc264ItemTooltips.applyDecodedPacket(mtl, mtlLen, 1L, 77L, apple2.copy(), 2),
                    "matching MTL1 applied");

                // Outside Gui.extractRenderState -> not injected.
                out.clear();
                Mc264ItemTooltips.onBeforeAdvancedTooltip(
                    apple2, shown, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.isEmpty(), "dynamic lines skipped outside Gui.extractRenderState");

                // Inside Gui.extractRenderState on render thread -> injected for matching stack only.
                Mc264ItemTooltips.onGuiExtractHead();
                Mc264ItemTooltips.onBeforeAdvancedTooltip(
                    apple2, shown, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.size() == 3, "dynamic lines injected for matching vanilla stack");
                check("Nutrition: +4".equals(out.get(0).getString())
                    && out.get(0).getStyle().getColor().getValue() == 0xFFAA00, "dynamic literal + color");
                check(out.get(1).getString().isEmpty(), "dynamic empty spacer line");
                check(out.get(2).getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc2
                    && "tooltip.demo.shift".equals(tc2.getKey()), "dynamic translatable line");

                // Different count, different item, or different custom_data must NOT receive apple2's lines.
                out.clear();
                Mc264ItemTooltips.onBeforeAdvancedTooltip(
                    new ItemStack(apple, 3), shown, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.isEmpty(), "dynamic lines do not leak to different count");
                Mc264ItemTooltips.onBeforeAdvancedTooltip(
                    stackA, shown, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.isEmpty(), "dynamic lines do not leak to different item");
                ItemStack appleTag = new ItemStack(apple, 2);
                CompoundTag ct = new CompoundTag();
                ct.putInt("energy", 500);
                appleTag.set(DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(ct));
                Mc264ItemTooltips.onBeforeAdvancedTooltip(
                    appleTag, shown, net.minecraft.world.item.TooltipFlag.NORMAL, out::add);
                check(out.isEmpty(), "dynamic lines do not leak to different custom_data");

                // Background thread (e.g. SessionSearchTrees) gets static lines, never dynamic lines.
                java.util.ArrayList<Component> bgStatic = new java.util.ArrayList<>();
                java.util.ArrayList<Component> bgDyn = new java.util.ArrayList<>();
                Thread bg = new Thread(() -> {
                    Mc264ItemTooltips.onAfterAppendHoverText(
                        stackA, shown, net.minecraft.world.item.TooltipFlag.NORMAL, bgStatic::add);
                    Mc264ItemTooltips.onBeforeAdvancedTooltip(
                        apple2, shown, net.minecraft.world.item.TooltipFlag.NORMAL, bgDyn::add);
                }, "marrow-tooltip-bg-test");
                bg.start();
                bg.join(5000L);
                check(bgStatic.size() == 3, "background thread receives static MTTP lines");
                check(bgDyn.isEmpty(), "background thread never receives dynamic tooltip lines");

                Mc264ItemTooltips.endGuiExtract();
                check(ItemStack.isSameItemSameComponents(apple2, new ItemStack(apple, 2)),
                    "dynamic tooltip does not mutate DataComponents.LORE");
            } finally {
                Mc264ItemTooltips.reset();
                Mc264ItemTooltips.clearStaticTooltips();
            }
        }

        private static com.marrow.hostcore.PortMirrorContainer.Slot[] popPortSnapshot(DualSpscRing ring, String label) {
            byte[] raw = ring.tryPop();
            check(raw != null && raw.length >= HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES, label + ": snapshot present");
            int count = (raw[6] & 0xFF) | ((raw[7] & 0xFF) << 8);
            checkEq(HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES + count * com.marrow.hostcore.PortMirrorContainer.PORT_SLOT_LE_BYTES,
                raw.length, label + ": snapshot length");
            com.marrow.hostcore.PortMirrorContainer.Slot[] out = new com.marrow.hostcore.PortMirrorContainer.Slot[count];
            for (int i = 0; i < count; i++) {
                out[i] = com.marrow.hostcore.PortMirrorContainer.Slot.decodeLe(
                    raw, HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES + i * com.marrow.hostcore.PortMirrorContainer.PORT_SLOT_LE_BYTES);
            }
            return out;
        }

        private static Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> popFilterVerdicts(
            DualSpscRing ring, int expectedCount, String label
        ) {
            Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> bySlot = new HashMap<>();
            for (int i = 0; i < expectedCount; i++) {
                byte[] raw = ring.tryPop();
                check(raw != null, label + ": MPF1 record " + i + " present");
                com.marrow.hostcore.PortMirrorContainer.FilterRecord rec =
                    com.marrow.hostcore.PortMirrorContainer.decodeFilterRecord(raw, 0, raw.length);
                check(rec != null, label + ": MPF1 record " + i + " valid");
                bySlot.put(rec.slot(), rec);
            }
            check(ring.tryPop() == null, label + ": no trailing ring records");
            return bySlot;
        }

        private static Level bareLevelWithBrewingRecipes() throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field unsafeField = unsafeCls.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            Object unsafe = unsafeField.get(null);
            java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            Level level = bareLevel();
            Class<?> cplCls = Class.forName("net.minecraft.client.multiplayer.ClientPacketListener");
            Object cpl = alloc.invoke(unsafe, cplCls);

            net.minecraft.world.item.crafting.RecipePropertySet inputs =
                net.minecraft.world.item.crafting.RecipePropertySet.create(List.of(
                    net.minecraft.world.item.crafting.Ingredient.of(
                        Items.POTION, Items.SPLASH_POTION, Items.LINGERING_POTION, Items.GLASS_BOTTLE)
                ));
            net.minecraft.world.item.crafting.RecipePropertySet reagents =
                net.minecraft.world.item.crafting.RecipePropertySet.create(List.of(
                    net.minecraft.world.item.crafting.Ingredient.of(Items.NETHER_WART, Items.REDSTONE)
                ));
            Map<net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.RecipePropertySet>,
                net.minecraft.world.item.crafting.RecipePropertySet> sets = Map.of(
                    net.minecraft.world.item.crafting.RecipePropertySet.BREWING_INPUTS, inputs,
                    net.minecraft.world.item.crafting.RecipePropertySet.BREWING_REAGENTS, reagents
                );
            net.minecraft.client.multiplayer.ClientRecipeContainer container =
                new net.minecraft.client.multiplayer.ClientRecipeContainer(
                    sets, net.minecraft.world.item.crafting.SelectableRecipe.SingleInputSet.empty());

            java.lang.reflect.Field recipesField = cplCls.getDeclaredField("recipes");
            recipesField.setAccessible(true);
            recipesField.set(cpl, container);

            java.lang.reflect.Field connField = level.getClass().getDeclaredField("connection");
            connField.setAccessible(true);
            connField.set(level, cpl);
            return level;
        }

        private static boolean effectiveMarrowInsert(
            com.marrow.hostcore.PortMirrorContainer.Slot snapSlot,
            Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> verdicts
        ) {
            if ((snapSlot.access & com.marrow.hostcore.PortMirrorContainer.PORT_DIR_INSERT) == 0) {
                return false;
            }
            if (!snapSlot.isHostFiltered()) {
                return true;
            }
            com.marrow.hostcore.PortMirrorContainer.FilterRecord rec = verdicts.get(snapSlot.slotIndex);
            return rec != null
                && rec.op() == com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_OP_SET
                && (rec.verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_INSERT) != 0
                && rec.maxStack() > 0;
        }

        private static void testIssue549FilteredPortSlots() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-i549-test-");
            HostCoreRuntime rt = new HostCoreRuntime(boundBackend(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i549: runtime initialized");
                Mc264Adapter adapter = new Mc264Adapter(rt);
                adapter.install();
                DualSpscRing ring = DualSpscRing.attach(rt.portMirrorRing());
                net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.ZERO;
                final int both = com.marrow.hostcore.PortMirrorContainer.PORT_DIR_BOTH;
                final int ins = com.marrow.hostcore.PortMirrorContainer.PORT_DIR_INSERT;
                final int ext = com.marrow.hostcore.PortMirrorContainer.PORT_DIR_EXTRACT;
                final int none = com.marrow.hostcore.PortMirrorContainer.PORT_DIR_NONE;
                final int faceNone = com.marrow.hostcore.PortMirrorContainer.FACE_NONE;

                // 1. Unfiltered vanilla containers stay immediate PORT_DIR_BOTH with flags == 0 (no probe wait).
                net.minecraft.world.level.block.entity.ChestBlockEntity chestA =
                    new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
                net.minecraft.world.level.block.entity.ChestBlockEntity chestB =
                    new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
                net.minecraft.world.Container[] unfiltered = {
                    chestA,
                    new net.minecraft.world.level.block.entity.TrappedChestBlockEntity(pos, net.minecraft.world.level.block.Blocks.TRAPPED_CHEST.defaultBlockState()),
                    new net.minecraft.world.CompoundContainer(chestA, chestB),
                    new net.minecraft.world.level.block.entity.BarrelBlockEntity(pos, net.minecraft.world.level.block.Blocks.BARREL.defaultBlockState()),
                    new net.minecraft.world.level.block.entity.DispenserBlockEntity(pos, net.minecraft.world.level.block.Blocks.DISPENSER.defaultBlockState()),
                    new net.minecraft.world.level.block.entity.DropperBlockEntity(pos, net.minecraft.world.level.block.Blocks.DROPPER.defaultBlockState()),
                    new net.minecraft.world.level.block.entity.HopperBlockEntity(pos, net.minecraft.world.level.block.Blocks.HOPPER.defaultBlockState()),
                    new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pos, net.minecraft.world.level.block.Blocks.DECORATED_POT.defaultBlockState()),
                    new net.minecraft.world.level.block.entity.ShelfBlockEntity(pos, net.minecraft.world.level.block.Blocks.OAK_SHELF.defaultBlockState()),
                };
                for (net.minecraft.world.Container c : unfiltered) {
                    String name = c.getClass().getSimpleName();
                    check(adapter.publishPortFace(0, 100L, faceNone, null, c, null, false), "i549: publish " + name);
                    com.marrow.hostcore.PortMirrorContainer.Slot[] snap = popPortSnapshot(ring, "i549 " + name);
                    check(snap.length == c.getContainerSize(), "i549: " + name + " slot count");
                    for (com.marrow.hostcore.PortMirrorContainer.Slot s : snap) {
                        checkEq(both, s.access, "i549: " + name + " immediate PORT_DIR_BOTH");
                        checkEq(0, s.flags, "i549: " + name + " zero flags");
                    }
                    checkEq(0, adapter.probeAndPublishPortFilter(c, faceNone, null, 0, hashOf(Items.COBBLESTONE), 0, new ItemStack(Items.COBBLESTONE)),
                        "i549: " + name + " needs no probe");
                }

                // 2. FurnaceBlockEntity: every face and slot matches vanilla canPlaceItem && canPlaceItemThroughFace.
                net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace =
                    new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pos, net.minecraft.world.level.block.Blocks.FURNACE.defaultBlockState());
                Item[] furnaceItems = { Items.RAW_IRON, Items.COBBLESTONE, Items.DIAMOND_PICKAXE, Items.COAL, Items.BUCKET };
                boolean sawFurnaceSideCoal = false;
                boolean sawFurnaceTopRawIron = false;
                for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                    int face = dir.get3DDataValue();
                    int[] indices = furnace.getSlotsForFace(dir);
                    check(adapter.publishPortFace(0, 200L, face, dir, furnace, indices, false), "i549: publish furnace " + dir);
                    com.marrow.hostcore.PortMirrorContainer.Slot[] snap = popPortSnapshot(ring, "i549 furnace " + dir);
                    checkEq(indices.length, snap.length, "i549: furnace " + dir + " len");
                    int expectedFiltered = 0;
                    for (int i = 0; i < indices.length; i++) {
                        int vSlot = indices[i];
                        if (vSlot == 0) {
                            checkEq(both, snap[i].access, "i549: furnace UP input PORT_DIR_BOTH");
                            check(!snap[i].isHostFiltered(), "i549: furnace UP input unfiltered");
                        } else if (vSlot == 2) {
                            checkEq(ext, snap[i].access, "i549: furnace result slot PORT_DIR_EXTRACT");
                            check(!snap[i].isHostFiltered(), "i549: furnace result slot not filtered");
                        } else if (vSlot == 1) {
                            checkEq(dir == net.minecraft.core.Direction.DOWN ? ins : both, snap[i].access,
                                "i549: furnace fuel slot access " + dir);
                            check(snap[i].isHostFiltered(), "i549: furnace fuel slot host-filtered " + dir);
                            checkEq(Mc264Adapter.FILTER_KEY_FURNACE, snap[i].filterKey(), "i549: furnace filterKey");
                            expectedFiltered++;
                        }
                    }
                    for (Item item : furnaceItems) {
                        ItemStack stack = new ItemStack(item);
                        int sent = adapter.probeAndPublishPortFilter(furnace, face, dir, 0, hashOf(item), 0, stack);
                        checkEq(expectedFiltered, sent, "i549: furnace probe count " + dir + " " + item);
                        Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> verdicts =
                            popFilterVerdicts(ring, sent, "i549 furnace " + dir + " " + item);
                        for (int i = 0; i < indices.length; i++) {
                            int vSlot = indices[i];
                            boolean vanilla = furnace.canPlaceItem(vSlot, stack) && furnace.canPlaceItemThroughFace(vSlot, stack, dir);
                            boolean marrow = effectiveMarrowInsert(snap[i], verdicts);
                            checkEq(vanilla, marrow, "i549: furnace " + dir + " slot " + vSlot + " " + item);
                            if (dir == net.minecraft.core.Direction.NORTH && vSlot == 1 && item == Items.COAL) {
                                check(marrow, "i549: must-succeed furnace side slot 1 coal");
                                com.marrow.hostcore.PortMirrorContainer.FilterRecord r = verdicts.get(i);
                                checkEq(64, r.maxStack(), "i549: furnace coal maxStack 64");
                                check((r.verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_MERGE) != 0,
                                    "i549: furnace coal allows merge");
                                check((r.verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_EXTRACT) != 0,
                                    "i549: furnace side coal allows extract");
                                sawFurnaceSideCoal = true;
                            }
                            if (dir == net.minecraft.core.Direction.UP && vSlot == 0 && item == Items.RAW_IRON) {
                                check(marrow, "i549: must-succeed furnace top slot 0 raw_iron");
                                sawFurnaceTopRawIron = true;
                            }
                            if (dir != net.minecraft.core.Direction.UP
                                && (item == Items.RAW_IRON || item == Items.COBBLESTONE || item == Items.DIAMOND_PICKAXE)) {
                                check(!marrow, "i549: furnace refuses " + item + " on " + dir + " slot " + vSlot);
                            }
                            if (dir == net.minecraft.core.Direction.DOWN && vSlot == 1 && item == Items.COAL) {
                                com.marrow.hostcore.PortMirrorContainer.FilterRecord r = verdicts.get(i);
                                check((r.verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_EXTRACT) == 0,
                                    "i549: furnace bottom coal blocks extract");
                            }
                            if (vSlot == 1 && item == Items.BUCKET) {
                                check(marrow, "i549: empty furnace fuel slot accepts 1 bucket on " + dir);
                                com.marrow.hostcore.PortMirrorContainer.FilterRecord r = verdicts.get(i);
                                checkEq(1, r.maxStack(), "i549: furnace bucket maxStack 1");
                                check((r.verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_MERGE) == 0,
                                    "i549: furnace bucket forbids merge");
                            }
                        }
                    }
                }
                check(sawFurnaceSideCoal && sawFurnaceTopRawIron, "i549: furnace must-succeed cases visited");

                // Non-empty furnace fuel slot holding 1 BUCKET refuses a second bucket and is skipped by probe.
                furnace.setItem(1, new ItemStack(Items.BUCKET));
                int[] northSlots = furnace.getSlotsForFace(net.minecraft.core.Direction.NORTH);
                check(adapter.publishPortFace(0, 200L, net.minecraft.core.Direction.NORTH.get3DDataValue(),
                    net.minecraft.core.Direction.NORTH, furnace, northSlots, false), "i549: publish furnace with bucket");
                com.marrow.hostcore.PortMirrorContainer.Slot[] bucketSnap = popPortSnapshot(ring, "i549 furnace bucket");
                checkEq(ext, bucketSnap[0].access, "i549: furnace fuel slot holding bucket closes insert");
                check(bucketSnap[0].isHostFiltered(), "i549: non-empty furnace fuel slot keeps host-filtered flag");
                checkEq(1L, bucketSnap[0].capacity, "i549: furnace bucket slot capacity 1");
                checkEq(0, adapter.probeAndPublishPortFilter(furnace, net.minecraft.core.Direction.NORTH.get3DDataValue(),
                    net.minecraft.core.Direction.NORTH, 0, hashOf(Items.BUCKET), 0, new ItemStack(Items.BUCKET)),
                    "i549: probe skips non-empty furnace fuel slot");

                // Mismatch reconciliation: non-empty slot -> INVALIDATE; empty slot -> fresh SET.
                adapter.reconcilePortFilterOnMismatch(furnace, net.minecraft.core.Direction.NORTH.get3DDataValue(),
                    net.minecraft.core.Direction.NORTH, hashOf(Items.BUCKET), 0, new ItemStack(Items.BUCKET));
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> misFull =
                    popFilterVerdicts(ring, 1, "i549 mismatch non-empty");
                checkEq(com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_OP_INVALIDATE, misFull.get(0).op(),
                    "i549: mismatch on non-empty slot invalidates");
                furnace.setItem(1, ItemStack.EMPTY);
                adapter.reconcilePortFilterOnMismatch(furnace, net.minecraft.core.Direction.NORTH.get3DDataValue(),
                    net.minecraft.core.Direction.NORTH, hashOf(Items.RAW_IRON), 0, new ItemStack(Items.RAW_IRON));
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> misEmpty =
                    popFilterVerdicts(ring, 1, "i549 mismatch empty");
                checkEq(com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_OP_SET, misEmpty.get(0).op(),
                    "i549: mismatch on empty slot refreshes SET");
                checkEq(0, misEmpty.get(0).verdictFlags(), "i549: mismatch empty raw_iron SET denied");

                // BlastFurnace and Smoker carry distinct filter keys and close result slot 2.
                net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity blast =
                    new net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity(pos, net.minecraft.world.level.block.Blocks.BLAST_FURNACE.defaultBlockState());
                net.minecraft.world.level.block.entity.SmokerBlockEntity smoker =
                    new net.minecraft.world.level.block.entity.SmokerBlockEntity(pos, net.minecraft.world.level.block.Blocks.SMOKER.defaultBlockState());
                check(adapter.publishPortFace(0, 201L, 0, net.minecraft.core.Direction.DOWN, blast, blast.getSlotsForFace(net.minecraft.core.Direction.DOWN), false), "i549: blast");
                com.marrow.hostcore.PortMirrorContainer.Slot[] blastDown = popPortSnapshot(ring, "i549 blast");
                checkEq(ext, blastDown[0].access, "i549: blast result EXTRACT");
                checkEq(Mc264Adapter.FILTER_KEY_BLAST_FURNACE, blastDown[1].filterKey(), "i549: blast key");
                check(adapter.publishPortFace(0, 202L, 0, net.minecraft.core.Direction.DOWN, smoker, smoker.getSlotsForFace(net.minecraft.core.Direction.DOWN), false), "i549: smoker");
                com.marrow.hostcore.PortMirrorContainer.Slot[] smokerDown = popPortSnapshot(ring, "i549 smoker");
                checkEq(ext, smokerDown[0].access, "i549: smoker result EXTRACT");
                checkEq(Mc264Adapter.FILTER_KEY_SMOKER, smokerDown[1].filterKey(), "i549: smoker key");

                // 3. BrewingStandBlockEntity: every face and slot matches vanilla canPlaceItem && canPlaceItemThroughFace.
                Level brewLevel = bareLevelWithBrewingRecipes();
                net.minecraft.world.level.block.entity.BrewingStandBlockEntity stand =
                    new net.minecraft.world.level.block.entity.BrewingStandBlockEntity(pos, net.minecraft.world.level.block.Blocks.BREWING_STAND.defaultBlockState());
                stand.setLevel(brewLevel);
                ItemStack waterBottle = PotionContents.createItemStack(Items.POTION, Potions.WATER);
                ItemStack awkwardPotion = PotionContents.createItemStack(Items.POTION, Potions.AWKWARD);
                int waterMeta = adapter.internItemStackMeta(waterBottle);
                int awkwardMeta = adapter.internItemStackMeta(awkwardPotion);
                check(waterMeta != awkwardMeta && waterMeta != 0 && awkwardMeta != 0, "i549: distinct potion metaIds");
                ItemStack[] brewStacks = {
                    new ItemStack(Items.BLAZE_POWDER),
                    new ItemStack(Items.POTION),
                    waterBottle,
                    awkwardPotion,
                    new ItemStack(Items.GLASS_BOTTLE),
                    new ItemStack(Items.NETHER_WART),
                    new ItemStack(Items.COBBLESTONE),
                };
                int[] brewMetas = { 0, 0, waterMeta, awkwardMeta, 0, 0, 0 };
                boolean sawBrewSideBlaze = false;
                int brewSidePotionHits = 0;
                int brewDownPotionHits = 0;
                for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                    int face = dir.get3DDataValue();
                    int[] indices = stand.getSlotsForFace(dir);
                    check(adapter.publishPortFace(0, 300L, face, dir, stand, indices, false), "i549: publish stand " + dir);
                    com.marrow.hostcore.PortMirrorContainer.Slot[] snap = popPortSnapshot(ring, "i549 stand " + dir);
                    for (int i = 0; i < indices.length; i++) {
                        int vSlot = indices[i];
                        check(snap[i].isHostFiltered(), "i549: stand slot filtered " + dir + " " + vSlot);
                        checkEq(Mc264Adapter.FILTER_KEY_BREWING_STAND, snap[i].filterKey(), "i549: stand filterKey");
                        if (vSlot <= 2) {
                            checkEq(1L, snap[i].capacity, "i549: stand potion slot emptyCap 1");
                        } else if (vSlot == 3) {
                            checkEq(ins, snap[i].access, "i549: stand reagent slot empty PORT_DIR_INSERT");
                        }
                    }
                    for (int k = 0; k < brewStacks.length; k++) {
                        ItemStack stack = brewStacks[k];
                        int meta = brewMetas[k];
                        int sent = adapter.probeAndPublishPortFilter(stand, face, dir, 0, hashOf(stack.getItem()), meta, stack);
                        checkEq(indices.length, sent, "i549: stand probe count " + dir + " " + stack.getItem());
                        Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> verdicts =
                            popFilterVerdicts(ring, sent, "i549 stand " + dir + " " + stack.getItem());
                        for (int i = 0; i < indices.length; i++) {
                            int vSlot = indices[i];
                            boolean vanilla = stand.canPlaceItem(vSlot, stack) && stand.canPlaceItemThroughFace(vSlot, stack, dir);
                            boolean marrow = effectiveMarrowInsert(snap[i], verdicts);
                            checkEq(vanilla, marrow, "i549: stand " + dir + " slot " + vSlot + " " + stack.getItem() + " meta=" + meta);
                            com.marrow.hostcore.PortMirrorContainer.FilterRecord r = verdicts.get(i);
                            checkEq(meta, r.metaId(), "i549: stand verdict preserves metaId");
                            if (dir == net.minecraft.core.Direction.NORTH && vSlot == 4 && stack.is(Items.BLAZE_POWDER)) {
                                check(marrow, "i549: must-succeed brewing stand side slot 4 blaze_powder");
                                sawBrewSideBlaze = true;
                            }
                            if (vSlot <= 2 && k == 1) {
                                if (dir == net.minecraft.core.Direction.NORTH) {
                                    check(marrow, "i549: must-succeed brewing stand side slot " + vSlot + " potion");
                                    brewSidePotionHits++;
                                } else if (dir == net.minecraft.core.Direction.DOWN) {
                                    check(marrow, "i549: must-succeed brewing stand bottom slot " + vSlot + " potion");
                                    brewDownPotionHits++;
                                }
                            }
                            if (vSlot <= 2 && marrow) {
                                checkEq(1, r.maxStack(), "i549: stand potion slot maxStack 1 (even for glass bottle)");
                                check((r.verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_MERGE) == 0,
                                    "i549: stand potion slot forbids merge");
                            }
                            if (vSlot == 3 && stack.is(Items.NETHER_WART)) {
                                check(marrow, "i549: stand reagent accepts nether_wart");
                                check((r.verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_EXTRACT) == 0,
                                    "i549: stand reagent blocks nether_wart extract");
                            }
                        }
                    }
                }
                check(sawBrewSideBlaze && brewSidePotionHits == 3 && brewDownPotionHits == 3,
                    "i549: brewing stand must-succeed cases visited");

                // 4. ShulkerBoxBlockEntity: refuses shulker box, allows cobblestone (64), pickaxe (1), ender pearl (16).
                net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity shulker =
                    new net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity(pos, net.minecraft.world.level.block.Blocks.SHULKER_BOX.defaultBlockState());
                int upFace = net.minecraft.core.Direction.UP.get3DDataValue();
                check(adapter.publishPortFace(0, 400L, upFace, net.minecraft.core.Direction.UP, shulker,
                    shulker.getSlotsForFace(net.minecraft.core.Direction.UP), false), "i549: publish shulker");
                com.marrow.hostcore.PortMirrorContainer.Slot[] shSnap = popPortSnapshot(ring, "i549 shulker");
                checkEq(27, shSnap.length, "i549: shulker 27 slots");
                check(shSnap[0].isHostFiltered() && shSnap[0].filterKey() == Mc264Adapter.FILTER_KEY_SHULKER_BOX, "i549: shulker filtered");
                checkEq(27, adapter.probeAndPublishPortFilter(shulker, upFace, net.minecraft.core.Direction.UP, 0,
                    hashOf(Items.SHULKER_BOX), 0, new ItemStack(Items.SHULKER_BOX)), "i549: shulker probe box");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> shBox = popFilterVerdicts(ring, 27, "i549 shulker box");
                check(!effectiveMarrowInsert(shSnap[0], shBox), "i549: shulker refuses shulker box");
                checkEq(27, adapter.probeAndPublishPortFilter(shulker, upFace, net.minecraft.core.Direction.UP, 0,
                    hashOf(Items.DIAMOND_PICKAXE), 0, new ItemStack(Items.DIAMOND_PICKAXE)), "i549: shulker probe pick");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> shPick = popFilterVerdicts(ring, 27, "i549 shulker pick");
                check(effectiveMarrowInsert(shSnap[0], shPick) && shPick.get(0).maxStack() == 1, "i549: shulker pick maxStack 1");
                checkEq(27, adapter.probeAndPublishPortFilter(shulker, upFace, net.minecraft.core.Direction.UP, 0,
                    hashOf(Items.ENDER_PEARL), 0, new ItemStack(Items.ENDER_PEARL)), "i549: shulker probe pearl");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> shPearl = popFilterVerdicts(ring, 27, "i549 shulker pearl");
                check(effectiveMarrowInsert(shSnap[0], shPearl) && shPearl.get(0).maxStack() == 16, "i549: shulker pearl maxStack 16");

                // 5. CrafterBlockEntity: disabled slot is PORT_DIR_NONE; enabled slot is PORT_DIR_BOTH + RECHECK_INSERT.
                net.minecraft.world.level.block.entity.CrafterBlockEntity crafter =
                    new net.minecraft.world.level.block.entity.CrafterBlockEntity(pos, net.minecraft.world.level.block.Blocks.CRAFTER.defaultBlockState());
                crafter.setSlotState(4, false);
                check(crafter.isSlotDisabled(4), "i549: crafter slot 4 disabled");
                check(adapter.publishPortFace(0, 500L, faceNone, null, crafter, null, false), "i549: publish crafter");
                com.marrow.hostcore.PortMirrorContainer.Slot[] crSnap = popPortSnapshot(ring, "i549 crafter");
                checkEq(none, crSnap[4].access, "i549: crafter disabled slot PORT_DIR_NONE");
                check(!crSnap[4].isHostFiltered(), "i549: crafter disabled slot not filtered");
                checkEq(both, crSnap[0].access, "i549: crafter enabled slot PORT_DIR_BOTH");
                check(!crSnap[0].isHostFiltered(), "i549: crafter enabled slot not host-filtered");
                check((crSnap[0].flags & com.marrow.hostcore.PortMirrorContainer.PORT_SLOT_RECHECK_INSERT) != 0,
                    "i549: crafter enabled slot sets RECHECK_INSERT");

                // 6. ChiseledBookShelfBlockEntity and JukeboxBlockEntity: cap 1, host-filtered.
                net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity bookshelf =
                    new net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity(pos, net.minecraft.world.level.block.Blocks.CHISELED_BOOKSHELF.defaultBlockState());
                check(adapter.publishPortFace(0, 600L, faceNone, null, bookshelf, null, false), "i549: publish bookshelf");
                com.marrow.hostcore.PortMirrorContainer.Slot[] bsSnap = popPortSnapshot(ring, "i549 bookshelf");
                check(bsSnap[0].isHostFiltered() && bsSnap[0].capacity == 1L, "i549: bookshelf filtered cap 1");
                for (Item item : new Item[] { Items.BOOK, Items.COBBLESTONE }) {
                    ItemStack st = new ItemStack(item);
                    int sent = adapter.probeAndPublishPortFilter(bookshelf, faceNone, null, 0, hashOf(item), 0, st);
                    Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> v = popFilterVerdicts(ring, sent, "i549 bookshelf " + item);
                    checkEq(bookshelf.canPlaceItem(0, st), effectiveMarrowInsert(bsSnap[0], v), "i549: bookshelf " + item);
                }

                net.minecraft.world.level.block.entity.JukeboxBlockEntity jukebox =
                    new net.minecraft.world.level.block.entity.JukeboxBlockEntity(pos, net.minecraft.world.level.block.Blocks.JUKEBOX.defaultBlockState());
                check(adapter.publishPortFace(0, 601L, faceNone, null, jukebox, null, false), "i549: publish jukebox");
                com.marrow.hostcore.PortMirrorContainer.Slot[] jbSnap = popPortSnapshot(ring, "i549 jukebox");
                check(jbSnap[0].isHostFiltered() && jbSnap[0].capacity == 1L, "i549: jukebox filtered cap 1");
                checkEq(1, adapter.probeAndPublishPortFilter(jukebox, faceNone, null, 0, hashOf(Items.MUSIC_DISC_13), 0, new ItemStack(Items.MUSIC_DISC_13)), "i549: jukebox disc");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> jbDisc = popFilterVerdicts(ring, 1, "i549 jukebox disc");
                check(effectiveMarrowInsert(jbSnap[0], jbDisc) && jbDisc.get(0).maxStack() == 1, "i549: jukebox accepts disc max 1");
                checkEq(1, adapter.probeAndPublishPortFilter(jukebox, faceNone, null, 0, hashOf(Items.COBBLESTONE), 0, new ItemStack(Items.COBBLESTONE)), "i549: jukebox cobble");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> jbCob = popFilterVerdicts(ring, 1, "i549 jukebox cobble");
                check(!effectiveMarrowInsert(jbSnap[0], jbCob), "i549: jukebox refuses cobble");

                // 7. ComposterBlock: InputContainer (level 0), EmptyContainer (level 7), OutputContainer (level 8).
                net.minecraft.world.level.block.ComposterBlock composter =
                    (net.minecraft.world.level.block.ComposterBlock) net.minecraft.world.level.block.Blocks.COMPOSTER;
                net.minecraft.world.WorldlyContainer compIn = composter.getContainer(
                    composter.defaultBlockState().setValue(net.minecraft.world.level.block.ComposterBlock.LEVEL, 0), brewLevel, pos);
                check(adapter.publishPortFace(0, 700L, upFace, net.minecraft.core.Direction.UP, compIn,
                    compIn.getSlotsForFace(net.minecraft.core.Direction.UP), false), "i549: publish composter in");
                com.marrow.hostcore.PortMirrorContainer.Slot[] ciSnap = popPortSnapshot(ring, "i549 composter in");
                checkEq(ins, ciSnap[0].access, "i549: composter input PORT_DIR_INSERT");
                check(ciSnap[0].isHostFiltered() && ciSnap[0].capacity == 1L, "i549: composter input filtered cap 1");
                checkEq(1, adapter.probeAndPublishPortFilter(compIn, upFace, net.minecraft.core.Direction.UP, 0,
                    hashOf(Items.WHEAT_SEEDS), 0, new ItemStack(Items.WHEAT_SEEDS)), "i549: composter seeds");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> ciSeeds = popFilterVerdicts(ring, 1, "i549 composter seeds");
                check(effectiveMarrowInsert(ciSnap[0], ciSeeds)
                    && (ciSeeds.get(0).verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_EXTRACT) == 0,
                    "i549: composter accepts seeds without extract");
                checkEq(1, adapter.probeAndPublishPortFilter(compIn, upFace, net.minecraft.core.Direction.UP, 0,
                    hashOf(Items.COBBLESTONE), 0, new ItemStack(Items.COBBLESTONE)), "i549: composter cobble");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> ciCob = popFilterVerdicts(ring, 1, "i549 composter cobble");
                check(!effectiveMarrowInsert(ciSnap[0], ciCob), "i549: composter refuses cobble");

                net.minecraft.world.WorldlyContainer compEmpty = composter.getContainer(
                    composter.defaultBlockState().setValue(net.minecraft.world.level.block.ComposterBlock.LEVEL, 7), brewLevel, pos);
                checkEq(none, (int) (adapter.classifyPortSlot(compEmpty, 0, net.minecraft.core.Direction.UP) & 0xFFL),
                    "i549: composter empty container PORT_DIR_NONE");

                net.minecraft.world.WorldlyContainer compOut = composter.getContainer(
                    composter.defaultBlockState().setValue(net.minecraft.world.level.block.ComposterBlock.LEVEL, 8), brewLevel, pos);
                int downFace = net.minecraft.core.Direction.DOWN.get3DDataValue();
                check(adapter.publishPortFace(0, 701L, downFace, net.minecraft.core.Direction.DOWN, compOut,
                    compOut.getSlotsForFace(net.minecraft.core.Direction.DOWN), false), "i549: publish composter out full");
                com.marrow.hostcore.PortMirrorContainer.Slot[] coFull = popPortSnapshot(ring, "i549 composter out full");
                checkEq(ext, coFull[0].access, "i549: composter output full PORT_DIR_EXTRACT");
                compOut.removeItemNoUpdate(0);
                check(adapter.publishPortFace(0, 701L, downFace, net.minecraft.core.Direction.DOWN, compOut,
                    compOut.getSlotsForFace(net.minecraft.core.Direction.DOWN), false), "i549: publish composter out");
                com.marrow.hostcore.PortMirrorContainer.Slot[] coSnap = popPortSnapshot(ring, "i549 composter out");
                checkEq(ext, coSnap[0].access, "i549: composter output PORT_DIR_EXTRACT");
                check(!coSnap[0].isHostFiltered(), "i549: composter output not filtered");

                // 8. Unknown Container subclass fails closed with PORT_SLOT_HOST_FILTERED and no same-tick merge.
                net.minecraft.world.SimpleContainer custom = new net.minecraft.world.SimpleContainer(1) {
                    @Override
                    public boolean canPlaceItem(int slot, ItemStack stack) {
                        return stack.is(Items.COAL);
                    }
                };
                check(adapter.publishPortFace(0, 800L, faceNone, null, custom, null, false), "i549: publish custom");
                com.marrow.hostcore.PortMirrorContainer.Slot[] cuSnap = popPortSnapshot(ring, "i549 custom");
                check(cuSnap[0].isHostFiltered() && cuSnap[0].filterKey() >= 0x0100, "i549: custom fails closed");
                checkEq(1, adapter.probeAndPublishPortFilter(custom, faceNone, null, 0, hashOf(Items.COAL), 0, new ItemStack(Items.COAL)), "i549: custom coal");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> cuCoal = popFilterVerdicts(ring, 1, "i549 custom coal");
                check(effectiveMarrowInsert(cuSnap[0], cuCoal)
                    && (cuCoal.get(0).verdictFlags() & com.marrow.hostcore.PortMirrorContainer.PORT_FILTER_ALLOW_MERGE) == 0,
                    "i549: custom allows coal without merge");
                checkEq(1, adapter.probeAndPublishPortFilter(custom, faceNone, null, 0, hashOf(Items.COBBLESTONE), 0, new ItemStack(Items.COBBLESTONE)), "i549: custom cobble");
                Map<Integer, com.marrow.hostcore.PortMirrorContainer.FilterRecord> cuCob = popFilterVerdicts(ring, 1, "i549 custom cobble");
                check(!effectiveMarrowInsert(cuSnap[0], cuCob), "i549: custom refuses cobble");

                adapter.uninstall();
            } finally {
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }

        private static void testIssue681ServerStateItemComponents(HolderLookup.Provider lookup) throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-i681-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                adapter.install();
                ComponentInternBridge bridge = rt.componentBridge();
                int[] deltaCalls = new int[1];
                bridge.setDeltaSink((ch, id, frame, off, len) -> {
                    deltaCalls[0]++;
                    return true;
                });

                // 1. Empty / null stacks keep the exact legacy payload with no component fields.
                StringBuilder sb = new StringBuilder();
                Mc264ServerState.appendStack(sb, null, adapter::lookupItemStackMeta);
                checkEq("{\"id\":\"minecraft:air\",\"count\":0}", sb.toString(), "i681: null stack");
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, ItemStack.EMPTY, adapter::lookupItemStackMeta);
                checkEq("{\"id\":\"minecraft:air\",\"count\":0}", sb.toString(), "i681: empty stack");

                // 2. Plain non-damageable and plain damageable stacks emit meta_id=0 (even with null lookup).
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, new ItemStack(Items.IRON_INGOT, 16), adapter::lookupItemStackMeta);
                checkEq("{\"id\":\"minecraft:iron_ingot\",\"count\":16,\"meta_id\":0}", sb.toString(),
                    "i681: plain iron_ingot");
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, new ItemStack(Items.DIAMOND_PICKAXE), null);
                checkEq("{\"id\":\"minecraft:diamond_pickaxe\",\"count\":1,\"meta_id\":0,\"damage\":0}",
                    sb.toString(), "i681: plain diamond_pickaxe with null lookup");

                // 3. Valid patched stack NOT yet interned omits meta_id and never mutates ComponentInternBridge.
                ItemStack uninterned = new ItemStack(Items.DIAMOND_PICKAXE);
                uninterned.setDamageValue(120);
                uninterned.set(DataComponents.CUSTOM_NAME, Component.literal("Canary Pick"));
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, uninterned, adapter::lookupItemStackMeta);
                com.google.gson.JsonObject unObj = com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject();
                check(!unObj.has("meta_id"), "i681: uninterned valid patch omits meta_id");
                checkEq(120, unObj.get("damage").getAsInt(), "i681: uninterned damage");
                checkEq("Canary Pick", unObj.get("custom_name").getAsString(), "i681: uninterned custom_name");
                check(!unObj.has("enchantments"), "i681: unenchanted omits enchantments");
                checkEq(0, bridge.size(), "i681: read-only lookup does not insert");
                checkEq(0, bridge.pinnedCount(), "i681: read-only lookup does not pin");
                checkEq(0, bridge.graceCount(), "i681: read-only lookup does not add grace");
                checkEq(0, deltaCalls[0], "i681: read-only lookup emits no MCD1 delta");

                // 4. Owned/interned JVM-range stack emits exact meta_id without bumping refCount or emitting deltas.
                byte[] slotBuf = new byte[PlayerInvSync.PLAYER_SLOT_BYTES];
                int pickMid = adapter.putServerPlayerMirrorSlot(681L, 0, uninterned, slotBuf, 0);
                check(ComponentInternBridge.isJvmMetaId(pickMid), "i681: mirrored pickaxe interned");
                int refBefore = bridge.refCount(pickMid);
                int deltasBefore = deltaCalls[0];
                for (int i = 0; i < 3; i++) {
                    sb.setLength(0);
                    Mc264ServerState.appendStack(sb, uninterned, adapter::lookupItemStackMeta);
                }
                com.google.gson.JsonObject inObj = com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject();
                checkEq(Integer.toUnsignedLong(pickMid), inObj.get("meta_id").getAsLong(), "i681: interned meta_id");
                checkEq(refBefore, bridge.refCount(pickMid), "i681: repeated lookup keeps refCount");
                checkEq(deltasBefore, deltaCalls[0], "i681: repeated lookup emits no delta");

                // 5. Released stack past grace stays evictable (not pulled back into grace), and eviction omits meta_id.
                adapter.putServerPlayerMirrorSlot(681L, 0, ItemStack.EMPTY, slotBuf, 0);
                checkEq(0, bridge.refCount(pickMid), "i681: released refCount 0");
                for (int i = 0; i < bridge.graceEpochs() + 1; i++) {
                    bridge.advanceDrainEpoch();
                }
                checkEq(0, bridge.graceCount(), "i681: past grace window");
                checkEq(1, bridge.evictableCount(), "i681: entry is evictable");
                checkEq(Integer.toUnsignedLong(pickMid), adapter.lookupItemStackMeta(uninterned),
                    "i681: evictable entry still resolves");
                checkEq(0, bridge.refCount(pickMid), "i681: evictable lookup keeps refCount 0");
                checkEq(0, bridge.graceCount(), "i681: evictable lookup does not refresh grace");
                checkEq(1, bridge.evictableCount(), "i681: evictable lookup stays evictable");
                checkEq(1, bridge.evictUnreferenced(), "i681: evict unreferenced");
                checkEq(Mc264ServerState.META_ID_ABSENT, adapter.lookupItemStackMeta(uninterned),
                    "i681: evicted entry returns META_ID_ABSENT without re-interning");
                checkEq(0, bridge.size(), "i681: table stays empty after evicted lookup");

                // 6. Blood-range meta_id (high bit set, not in patchMetaCache) emits unsigned u32; JVM->Blood alias works.
                ItemStack bloodStack = new ItemStack(Items.DIAMOND_SWORD);
                bloodStack.set(DataComponents.CUSTOM_NAME, Component.literal("Blood Blade"));
                byte[] bloodRaw = adapter.stackSerializer().encodePatch(bloodStack.getComponentsPatch());
                int bloodId = 0x8000_0005;
                check(bridge.insertWithId(bloodId, bloodRaw, 0, bloodRaw.length), "i681: insert Blood meta_id");
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, bloodStack, adapter::lookupItemStackMeta);
                com.google.gson.JsonObject bObj = com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject();
                checkEq(2_147_483_653L, bObj.get("meta_id").getAsLong(), "i681: Blood meta_id unsigned u32");
                checkEq(1, bridge.refCount(bloodId), "i681: Blood lookup keeps refCount 1");

                ItemStack aliasStack = new ItemStack(Items.IRON_AXE);
                aliasStack.setDamageValue(9);
                int jvmAliasId = adapter.putServerPlayerMirrorSlot(681L, 1, aliasStack, slotBuf, 0);
                byte[] aliasRaw = bridge.lookupBytes(jvmAliasId);
                int bloodAliasId = 0x8000_0009;
                check(bridge.insertWithId(bloodAliasId, aliasRaw, 0, aliasRaw.length), "i681: alias Blood over JVM");
                checkEq(Integer.toUnsignedLong(bloodAliasId), adapter.lookupItemStackMeta(aliasStack),
                    "i681: lookup promotes cached JVM id to Blood alias");
                checkEq(1, bridge.refCount(bloodAliasId), "i681: alias lookup keeps Blood refCount 1");
                checkEq(1, bridge.refCount(jvmAliasId), "i681: alias lookup keeps JVM refCount 1");

                // clear() invalidates cached patchMetaCache entries (no stale ID reuse across epochs).
                long oldEpoch = bridge.clearEpoch();
                bridge.clear();
                check(bridge.clearEpoch() > oldEpoch, "i681: clear increments epoch");
                ItemStack other = new ItemStack(Items.STICK);
                other.set(DataComponents.CUSTOM_NAME, Component.literal("Other"));
                byte[] otherRaw = adapter.stackSerializer().encodePatch(other.getComponentsPatch());
                int reusedId = bridge.internCanonical(otherRaw);
                checkEq(1, reusedId, "i681: fresh epoch starts at 1");
                checkEq(Mc264ServerState.META_ID_ABSENT, adapter.lookupItemStackMeta(aliasStack),
                    "i681: stale epoch cache does not return newly allocated id");

                // 7. Invalid / uninternable stacks emit 4294967295 without logging or poisoning failedPatchCache.
                ItemStack dia100 = new ItemStack(Items.DIAMOND_PICKAXE);
                dia100.setDamageValue(100);
                int dia100Mid = adapter.internItemStackMeta(dia100);
                check(ComponentInternBridge.isJvmMetaId(dia100Mid), "i681: dia100 interned");
                rt.diagnostics().clear();
                long diagBefore = rt.diagnostics().totalRecorded();
                ItemStack wood100 = new ItemStack(Items.WOODEN_PICKAXE);
                wood100.set(DataComponents.DAMAGE, 100);
                checkEq(dia100.getComponentsPatch(), wood100.getComponentsPatch(),
                    "i681: wood100 shares exact patch key with cached dia100");
                checkEq(0xFFFF_FFFFL, adapter.lookupItemStackMeta(wood100),
                    "i681: broken wooden pickaxe returns 0xFFFFFFFF despite cached diamond patch");
                checkEq(diagBefore, rt.diagnostics().totalRecorded(), "i681: invalid lookup does not spam diagnostics");

                CompoundTag huge = new CompoundTag();
                huge.putByteArray("blob", new byte[ComponentInternBridge.MAX_PATCH_BYTES + 16]);
                ItemStack hugeStack = new ItemStack(Items.PAPER);
                hugeStack.set(DataComponents.CUSTOM_DATA, CustomData.of(huge));
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, hugeStack, adapter::lookupItemStackMeta);
                checkEq(4_294_967_295L,
                    com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject().get("meta_id").getAsLong(),
                    "i681: oversized patch emits 4294967295");
                check(!adapter.isPatchCachedAsFailed(hugeStack.getComponentsPatch()),
                    "i681: lookup does not poison failedPatchCache for oversized patch");
                checkEq(diagBefore, rt.diagnostics().totalRecorded(), "i681: oversized lookup silent");

                CompoundTag overDelta = new CompoundTag();
                overDelta.putByteArray("blob", new byte[ComponentInternBridge.DELTA_MAX_PAYLOAD_BYTES + 64]);
                ItemStack overDeltaStack = new ItemStack(Items.PAPER);
                overDeltaStack.set(DataComponents.CUSTOM_DATA, CustomData.of(overDelta));
                checkEq(0xFFFF_FFFFL, adapter.lookupItemStackMeta(overDeltaStack),
                    "i681: over-delta patch returns 0xFFFFFFFF");
                check(!adapter.isPatchCachedAsFailed(overDeltaStack.getComponentsPatch()),
                    "i681: lookup does not poison failedPatchCache for over-delta patch");
                checkEq(ComponentInternBridge.META_ID_INVALID, adapter.internItemStackMeta(overDeltaStack),
                    "i681: subsequent intern still rejects over-delta patch");
                check(hasDiagCode(rt.diagnostics(), "MCP1_DELTA_TOO_LARGE"),
                    "i681: subsequent intern still logs MCP1_DELTA_TOO_LARGE");

                // 8. damage edge cases: UNBREAKABLE damaged tool and DAMAGE without MAX_DAMAGE.
                ItemStack unbPick = new ItemStack(Items.DIAMOND_PICKAXE);
                unbPick.setDamageValue(55);
                unbPick.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, unbPick, null);
                checkEq(55, com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject().get("damage").getAsInt(),
                    "i681: unbreakable damaged pickaxe keeps damage");

                ItemStack dmgPaper = new ItemStack(Items.PAPER);
                dmgPaper.set(DataComponents.DAMAGE, 7);
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, dmgPaper, null);
                checkEq(7, com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject().get("damage").getAsInt(),
                    "i681: DAMAGE without MAX_DAMAGE is not clamped to 0");

                // 9. enchantments: single, sorted multi, stored-only omitted, direct-only omitted, >64 capped sorted.
                HolderLookup.RegistryLookup<Enchantment> enchReg = lookup.lookupOrThrow(Registries.ENCHANTMENT);
                Holder<Enchantment> eff = enchReg.getOrThrow(Enchantments.EFFICIENCY);
                Holder<Enchantment> unb = enchReg.getOrThrow(Enchantments.UNBREAKING);
                Holder<Enchantment> mend = enchReg.getOrThrow(Enchantments.MENDING);
                Holder<Enchantment> silk = enchReg.getOrThrow(Enchantments.SILK_TOUCH);

                ItemStack singleEnch = new ItemStack(Items.DIAMOND_PICKAXE);
                singleEnch.enchant(silk, 1);
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, singleEnch, s -> 77L);
                check(sb.toString().contains("\"enchantments\":{\"minecraft:silk_touch\":1}"),
                    "i681: single enchantment: " + sb);

                ItemStack canary = new ItemStack(Items.DIAMOND_PICKAXE);
                canary.setDamageValue(120);
                canary.enchant(unb, 3);
                canary.enchant(mend, 1);
                canary.enchant(eff, 5);
                canary.set(DataComponents.CUSTOM_NAME,
                    Component.literal("Canary ").withStyle(ChatFormatting.GOLD).append("Pick"));
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, canary, s -> 42L);
                String expectedCanary = "{\"id\":\"minecraft:diamond_pickaxe\",\"count\":1,\"meta_id\":42,"
                    + "\"damage\":120,\"enchantments\":{\"minecraft:efficiency\":5,\"minecraft:mending\":1,"
                    + "\"minecraft:unbreaking\":3},\"custom_name\":\"Canary Pick\"}";
                checkEq(expectedCanary, sb.toString(), "i681: sorted enchantments and styled custom_name");

                net.minecraft.world.item.enchantment.ItemEnchantments.Mutable storedMut =
                    new net.minecraft.world.item.enchantment.ItemEnchantments.Mutable(
                        net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
                storedMut.set(eff, 5);
                ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
                book.set(DataComponents.STORED_ENCHANTMENTS, storedMut.toImmutable());
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, book, null);
                check(!com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject().has("enchantments"),
                    "i681: stored_enchantments alone does not emit enchantments");

                net.minecraft.world.item.enchantment.ItemEnchantments.Mutable directMut =
                    new net.minecraft.world.item.enchantment.ItemEnchantments.Mutable(
                        net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
                directMut.set(Holder.direct(eff.value()), 2);
                ItemStack directStack = new ItemStack(Items.DIAMOND_PICKAXE);
                directStack.set(DataComponents.ENCHANTMENTS, directMut.toImmutable());
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, directStack, null);
                check(!com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject().has("enchantments"),
                    "i681: direct-only enchantment omits empty object");

                net.minecraft.core.HolderOwner<Enchantment> owner = new net.minecraft.core.HolderOwner<>() {};
                net.minecraft.world.item.enchantment.ItemEnchantments.Mutable manyMut =
                    new net.minecraft.world.item.enchantment.ItemEnchantments.Mutable(
                        net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
                for (int i = 69; i >= 0; i--) {
                    net.minecraft.resources.ResourceKey<Enchantment> rk = net.minecraft.resources.ResourceKey.create(
                        Registries.ENCHANTMENT, Identifier.fromNamespaceAndPath("test", String.format("e%02d", i)));
                    manyMut.set(Holder.Reference.createStandAlone(owner, rk), (i % 5) + 1);
                }
                ItemStack manyStack = new ItemStack(Items.DIAMOND_PICKAXE);
                manyStack.set(DataComponents.ENCHANTMENTS, manyMut.toImmutable());
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, manyStack, null);
                com.google.gson.JsonObject manyEnch = com.google.gson.JsonParser.parseString(sb.toString())
                    .getAsJsonObject().getAsJsonObject("enchantments");
                checkEq(Mc264ServerState.MAX_ENCHANTMENTS, manyEnch.size(), "i681: enchantments capped at 64");
                List<String> keys = new ArrayList<>(manyEnch.keySet());
                checkEq("test:e00", keys.get(0), "i681: capped enchantments start at e00");
                checkEq("test:e63", keys.get(63), "i681: capped enchantments end at e63");

                // 10. custom_name JSON escaping, empty name, and surrogate-safe truncation at 256 chars.
                String tricky = "a\"b\\c\b\f\n\r\t\u0001\u001f\uD83D\uDE00";
                ItemStack trickyStack = new ItemStack(Items.NAME_TAG);
                trickyStack.set(DataComponents.CUSTOM_NAME, Component.literal(tricky));
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, trickyStack, null);
                com.google.gson.JsonObject tObj = com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject();
                checkEq(tricky, tObj.get("custom_name").getAsString(), "i681: custom_name JSON escape round-trip");

                ItemStack emptyName = new ItemStack(Items.NAME_TAG);
                emptyName.set(DataComponents.CUSTOM_NAME, Component.empty());
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, emptyName, null);
                checkEq("", com.google.gson.JsonParser.parseString(sb.toString())
                    .getAsJsonObject().get("custom_name").getAsString(), "i681: empty custom_name preserved");

                String splitEmoji = "a".repeat(Mc264ServerState.MAX_CUSTOM_NAME_CHARS - 1) + "\uD83D\uDE00z";
                ItemStack splitStack = new ItemStack(Items.NAME_TAG);
                splitStack.set(DataComponents.CUSTOM_NAME, Component.literal(splitEmoji));
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, splitStack, null);
                String gotSplit = com.google.gson.JsonParser.parseString(sb.toString())
                    .getAsJsonObject().get("custom_name").getAsString();
                checkEq(Mc264ServerState.MAX_CUSTOM_NAME_CHARS - 1, gotSplit.length(),
                    "i681: truncation drops split trailing high surrogate");
                check(!Character.isHighSurrogate(gotSplit.charAt(gotSplit.length() - 1)),
                    "i681: no dangling high surrogate");

                String fitEmoji = "a".repeat(Mc264ServerState.MAX_CUSTOM_NAME_CHARS - 2) + "\uD83D\uDE00";
                ItemStack fitStack = new ItemStack(Items.NAME_TAG);
                fitStack.set(DataComponents.CUSTOM_NAME, Component.literal(fitEmoji));
                sb.setLength(0);
                Mc264ServerState.appendStack(sb, fitStack, null);
                checkEq(fitEmoji, com.google.gson.JsonParser.parseString(sb.toString())
                    .getAsJsonObject().get("custom_name").getAsString(),
                    "i681: exact 256-char name ending in surrogate pair kept intact");

                // 11. inventory, open_menu (carried + slots + bundle + truncation), and dropped_items shapes.
                net.minecraft.world.SimpleContainer inv = new net.minecraft.world.SimpleContainer(4);
                inv.setItem(0, new ItemStack(Items.ENDER_PEARL, 10));
                inv.setItem(2, canary);
                sb.setLength(0);
                sb.append('[');
                Mc264ServerState.appendInventory(sb, inv, s -> 42L);
                sb.append(']');
                com.google.gson.JsonArray invArr = com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonArray();
                checkEq(2, invArr.size(), "i681: inventory skips empty slots");
                checkEq(0L, invArr.get(0).getAsJsonObject().get("meta_id").getAsLong(), "i681: inv slot 0 meta_id=0");
                com.google.gson.JsonObject inv2 = invArr.get(1).getAsJsonObject();
                checkEq(2, inv2.get("slot").getAsInt(), "i681: inv slot 2 index");
                checkEq(42L, inv2.get("meta_id").getAsLong(), "i681: inv slot 2 meta_id");
                checkEq(120, inv2.get("damage").getAsInt(), "i681: inv slot 2 damage");
                checkEq("Canary Pick", inv2.get("custom_name").getAsString(), "i681: inv slot 2 custom_name");
                checkEq(5, inv2.getAsJsonObject("enchantments").get("minecraft:efficiency").getAsInt(),
                    "i681: inv slot 2 enchantment");

                net.minecraft.world.SimpleContainer chest = new net.minecraft.world.SimpleContainer(2);
                ItemStack bundle = new ItemStack(Items.BUNDLE);
                bundle.set(DataComponents.BUNDLE_CONTENTS,
                    net.minecraft.world.item.component.BundleContents.EMPTY.copyWithContents(
                        Stream.of(new ItemStack(Items.STICK, 3))));
                bundle.set(DataComponents.CUSTOM_NAME, Component.literal("Pouch"));
                chest.setItem(0, bundle);
                net.minecraft.world.inventory.AbstractContainerMenu menu =
                    new net.minecraft.world.inventory.AbstractContainerMenu(null, 7) {
                        {
                            addSlot(new net.minecraft.world.inventory.Slot(chest, 0, 0, 0, net.minecraft.world.inventory.Slot.Section.CONTAINER));
                            addSlot(new net.minecraft.world.inventory.Slot(inv, 2, 18, 0, net.minecraft.world.inventory.Slot.Section.INVENTORY));
                        }
                        @Override
                        public ItemStack quickMoveStack(net.minecraft.world.entity.player.Player p, int i) {
                            return ItemStack.EMPTY;
                        }
                        @Override
                        public boolean stillValid(net.minecraft.world.entity.player.Player p) {
                            return true;
                        }
                    };
                menu.setCarried(canary);
                sb.setLength(0);
                Mc264ServerState.appendOpenMenu(sb, menu, false, inv, s -> 42L);
                com.google.gson.JsonObject menuObj = com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject();
                checkEq(42L, menuObj.getAsJsonObject("carried").get("meta_id").getAsLong(), "i681: menu carried meta_id");
                checkEq("Canary Pick", menuObj.getAsJsonObject("carried").get("custom_name").getAsString(),
                    "i681: menu carried custom_name");
                com.google.gson.JsonArray mSlots = menuObj.getAsJsonArray("slots");
                checkEq(2, mSlots.size(), "i681: menu slots count");
                com.google.gson.JsonObject ms0 = mSlots.get(0).getAsJsonObject();
                checkEq("minecraft:bundle", ms0.get("item").getAsString(), "i681: menu slot keeps item key");
                check(!ms0.get("player_inv").getAsBoolean(), "i681: chest slot player_inv=false");
                checkEq(1, ms0.get("bundle_size").getAsInt(), "i681: bundle_size preserved");
                checkEq("Pouch", ms0.get("custom_name").getAsString(), "i681: bundle custom_name");
                checkEq(42L, ms0.get("meta_id").getAsLong(), "i681: bundle meta_id");
                com.google.gson.JsonObject ms1 = mSlots.get(1).getAsJsonObject();
                check(ms1.get("player_inv").getAsBoolean(), "i681: inv slot player_inv=true");
                checkEq(120, ms1.get("damage").getAsInt(), "i681: menu slot damage");
                checkEq(3, ms1.getAsJsonObject("enchantments").get("minecraft:unbreaking").getAsInt(),
                    "i681: menu slot enchantment");

                // open_menu respects total JSON budget when earlier sections already grew large.
                StringBuilder bigSb = new StringBuilder("x".repeat(48_500));
                int menuStart = bigSb.length();
                Mc264ServerState.appendOpenMenu(bigSb, menu, false, inv, s -> 42L);
                com.google.gson.JsonObject truncObj =
                    com.google.gson.JsonParser.parseString(bigSb.substring(menuStart)).getAsJsonObject();
                check(truncObj.get("slots_truncated").getAsBoolean(), "i681: open_menu truncates past total budget");
                checkEq(0, truncObj.getAsJsonArray("slots").size(), "i681: open_menu emits 0 slots when over budget");

                sb.setLength(0);
                Mc264ServerState.appendDroppedItem(sb, canary, 2.5, 64.0, -3.25, s -> 99L);
                com.google.gson.JsonObject dObj = com.google.gson.JsonParser.parseString(sb.toString()).getAsJsonObject();
                checkEq("minecraft:diamond_pickaxe", dObj.get("id").getAsString(), "i681: drop id");
                checkEq(1, dObj.get("count").getAsInt(), "i681: drop count");
                checkEq(99L, dObj.get("meta_id").getAsLong(), "i681: drop meta_id");
                checkEq(120, dObj.get("damage").getAsInt(), "i681: drop damage");
                checkEq("Canary Pick", dObj.get("custom_name").getAsString(), "i681: drop custom_name");
                checkEq(3, dObj.getAsJsonArray("pos").size(), "i681: drop pos");
                checkNear(2.5, dObj.getAsJsonArray("pos").get(0).getAsDouble(), "i681: drop pos x");
                checkNear(-3.25, dObj.getAsJsonArray("pos").get(2).getAsDouble(), "i681: drop pos z");

                adapter.uninstall();
            } finally {
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }

        private static void deleteRecursive(Path root) throws IOException {
            if (root == null || !Files.exists(root)) {
                return;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
