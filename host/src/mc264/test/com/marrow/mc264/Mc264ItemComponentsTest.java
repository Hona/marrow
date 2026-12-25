package com.marrow.mc264;

import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.Xxh64;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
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
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerEquipment;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerSynchronizer;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.RemoteSlot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemCooldowns;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.component.BlockTransformers;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.component.Consumables;
import net.minecraft.world.item.component.CookingFuel;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.SeededContainerLoot;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.item.component.Weapon;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.TransmuteRecipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.providers.number.ints.ResolvableInt;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for {@link Mc264ItemComponents},
 * {@link Mc264ItemDetails} extended flags, {@code minecraft:item_name} serialization,
 * {@code marrow:bar}, and {@link ItemExtras} ({@code MITX} v1) in {@link Mc264ItemProps}.
 */
public final class Mc264ItemComponentsTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private Mc264ItemComponentsTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264ItemComponentsTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[Mc264ItemComponentsTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        int passed = Runner.runAll();
        System.out.println("[Mc264ItemComponentsTest] PASS (" + passed + " checks)");
    }

    private static final class Runner {
        private static int checks;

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

        private static long hashOf(Item item) {
            return Xxh64.hash(BuiltInRegistries.ITEM.getKey(item).toString());
        }

        private static int detailFlags(ItemStack stack) {
            byte[] sum = new byte[ItemDetailsCodec.SUMMARY_BYTES];
            check(Mc264ItemDetails.encodeSummary(new Mc264ItemDetails.EncodeScratch(), stack, sum, 0), "summary encodes");
            return ByteBuffer.wrap(sum).order(ByteOrder.LITTLE_ENDIAN).getInt(12);
        }

        static int runAll() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
            Map<Long, Item> byHash = new HashMap<>();
            for (Item item : BuiltInRegistries.ITEM) {
                Identifier id = BuiltInRegistries.ITEM.getKey(item);
                if (id != null) {
                    byHash.put(Xxh64.hash(id.toString()), item);
                }
            }

            testItemDetailsFlags(reloadable);
            testItemNameAndCustomBar(worldLookup, byHash);
            testComponentQueriesMergeExtractAndBounds(worldLookup, byHash);
            testMitxItemProps(reloadable);
            testSkipImplicitLiquidBlockPairing();
            testKeepCraftRemainderComponents(worldLookup, reloadable);
            testMarrowItemHandledUseSyncsInventory();
            testItemCraftedVanillaAndMarrow();
            return checks;
        }

        private static void testItemDetailsFlags(HolderLookup.Provider reloadable) {
            int hoeFlags = detailFlags(new ItemStack(Items.IRON_HOE));
            check((hoeFlags & ItemDetailsCodec.FLAG_TRANSFORMER_HOE) != 0, "iron hoe has TRANSFORMER_HOE");
            check((detailFlags(new ItemStack(Items.IRON_SHOVEL)) & ItemDetailsCodec.FLAG_TRANSFORMER_SHOVEL) != 0, "shovel flag");
            check((detailFlags(new ItemStack(Items.IRON_AXE)) & ItemDetailsCodec.FLAG_TRANSFORMER_AXE) != 0, "axe flag");
            ItemStack wax = new ItemStack(Items.HONEYCOMB);
            wax.set(DataComponents.BLOCK_TRANSFORMER,
                reloadable.lookupOrThrow(Registries.BLOCK_TRANSFORMER).getOrThrow(BlockTransformers.HONEYCOMB));
            check((detailFlags(wax) & ItemDetailsCodec.FLAG_TRANSFORMER_HONEYCOMB) != 0, "honeycomb flag");

            // Patched stick with hoe block_transformer does not set FLAG_HAS_OTHER.
            ItemStack hoeStick = new ItemStack(Items.STICK);
            hoeStick.set(DataComponents.BLOCK_TRANSFORMER,
                reloadable.lookupOrThrow(Registries.BLOCK_TRANSFORMER).getOrThrow(BlockTransformers.HOE));
            checkEq(ItemDetailsCodec.FLAG_TRANSFORMER_HOE, detailFlags(hoeStick), "patched hoe stick flag only");

            // Equippable slot bits.
            int helmFlags = detailFlags(new ItemStack(Items.IRON_HELMET));
            checkEq(ItemDetailsCodec.EQUIP_HEAD,
                (helmFlags & ItemDetailsCodec.FLAG_EQUIP_SLOT_MASK) >>> ItemDetailsCodec.FLAG_EQUIP_SLOT_SHIFT, "helmet HEAD");
            int chestFlags = detailFlags(new ItemStack(Items.DIAMOND_CHESTPLATE));
            checkEq(ItemDetailsCodec.EQUIP_CHEST,
                (chestFlags & ItemDetailsCodec.FLAG_EQUIP_SLOT_MASK) >>> ItemDetailsCodec.FLAG_EQUIP_SLOT_SHIFT, "chestplate CHEST");

            // TooltipDisplay hideTooltip.
            ItemStack hidden = new ItemStack(Items.APPLE);
            hidden.set(DataComponents.TOOLTIP_DISPLAY,
                new TooltipDisplay(TooltipDisplay.DEFAULT.splitLines(), true, new LinkedHashSet<>()));
            checkEq(ItemDetailsCodec.FLAG_HIDE_TOOLTIP, detailFlags(hidden), "hideTooltip flag only");

            // Container / bundle flags.
            check((detailFlags(new ItemStack(Items.SHULKER_BOX)) & ItemDetailsCodec.FLAG_HAS_CONTAINER) != 0, "shulker HAS_CONTAINER");
            check((detailFlags(new ItemStack(Items.BUNDLE)) & ItemDetailsCodec.FLAG_HAS_BUNDLE) != 0, "bundle HAS_BUNDLE");
        }

        private static void testItemNameAndCustomBar(HolderLookup.Provider lookup, Map<Long, Item> byHash) {
            HostDiagRing diag = new HostDiagRing(64, 0L);
            Mc264StackSerializer ser = new Mc264StackSerializer(() -> lookup, byHash::get, diag);

            // Plain UTF-8 minecraft:item_name (non-italic) round-trip.
            byte[] plainMcp1 = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_ITEM_NAME, "Empty Scroll".getBytes(StandardCharsets.UTF_8))
            ));
            ItemStack decoded = ser.decodeStack(Items.PAPER, 1, 1, plainMcp1);
            check(decoded != null, "item_name plain decodes");
            checkEq("Empty Scroll", decoded.get(DataComponents.ITEM_NAME).getString(), "item_name text");
            check(!decoded.get(DataComponents.ITEM_NAME).getStyle().isItalic(), "item_name non-italic");
            check(java.util.Arrays.equals(plainMcp1, ser.encodeComponents(decoded)), "item_name canonical round-trip");

            // Styled minecraft:item_name round-trip.
            ItemStack styled = new ItemStack(Items.PAPER);
            styled.set(DataComponents.ITEM_NAME, Component.literal("Waystone Scroll").withStyle(ChatFormatting.AQUA));
            byte[] styledMcp1 = ser.encodeComponents(styled);
            ItemStack styledBack = ser.decodeStack(Items.PAPER, 1, 2, styledMcp1);
            check(styledBack != null && styledBack.get(DataComponents.ITEM_NAME).equals(styled.get(DataComponents.ITEM_NAME)),
                "styled item_name round-trip");

            // marrow:bar custom fill bar.
            byte[] barPayload = new byte[] { 9, (byte) 0xFF, 0x66, 0x66, 0x00 };
            byte[] barMcp1 = ComponentInternBridge.encodePatchChecked(List.of(
                ComponentEntry.present(ComponentInternBridge.KEY_BAR, barPayload)
            ));
            ItemStack barred = ser.decodeStack(Items.PAPER, 1, 3, barMcp1);
            int bar = Mc264ItemComponents.readCustomBar(barred);
            checkEq(9, bar >>> 24, "marrow:bar width");
            checkEq(0x006666FF, bar & 0x00FF_FFFF, "marrow:bar rgb");
            checkEq(-1, Mc264ItemComponents.readCustomBar(new ItemStack(Items.PAPER)), "no bar on plain paper");
        }

        private static void testComponentQueriesMergeExtractAndBounds(
            HolderLookup.Provider lookup,
            Map<Long, Item> byHash
        ) throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-ic-test-");
            HostCoreRuntime rt = new HostCoreRuntime(NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                Mc264StackSerializer ser = new Mc264StackSerializer(() -> lookup, byHash::get, rt.diagnostics());
                Mc264ItemComponents ic = new Mc264ItemComponents(
                    rt, ser, () -> lookup, byHash::get,
                    st -> rt.componentBridge().internStack(st, ser),
                    null, null, slot -> slot == 0 ? 42 : 0
                );

                // 1. Shulker box with enchanted sword + stone + custom_data + custom_name.
                ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
                sword.enchant(lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 3);
                sword.setDamageValue(12);
                NonNullList<ItemStack> boxItems = NonNullList.withSize(27, ItemStack.EMPTY);
                boxItems.set(2, new ItemStack(Items.STONE, 20));
                boxItems.set(7, sword);
                ItemStack box = new ItemStack(Items.SHULKER_BOX);
                box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(boxItems));
                box.set(DataComponents.CUSTOM_NAME, Component.literal("Builder Box"));
                CompoundTag cd = new CompoundTag();
                cd.putInt("tag_v", 7);
                box.set(DataComponents.CUSTOM_DATA, CustomData.of(cd));
                int boxMeta = rt.componentBridge().internStack(box, ser);
                check(boxMeta > 0, "box interned");

                byte[] infoOut = new byte[24];
                checkEq(24L, ic.handle(HostQueryCodec.OP_ITEM_CONTAINER_INFO, i32(boxMeta), infoOut), "container info len");
                ByteBuffer ib = ByteBuffer.wrap(infoOut).order(ByteOrder.LITTLE_ENDIAN);
                int cflags = ib.getInt(0);
                check((cflags & HostQueryCodec.CI_HAS_CONTAINER) != 0, "CI_HAS_CONTAINER");
                check((cflags & HostQueryCodec.CI_HAS_CUSTOM_DATA) != 0, "CI_HAS_CUSTOM_DATA");
                checkEq(2, ib.getInt(8), "non_empty_count=2");
                check(ib.getInt(20) > 0, "custom_data_bytes > 0");

                byte[] slotReq = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(boxMeta).putInt(0).putInt(16).array();
                byte[] slotOut = new byte[8 + 16 * 32];
                checkEq(8L + 64L, ic.handle(HostQueryCodec.OP_ITEM_CONTAINER_SLOTS, slotReq, slotOut), "container slots len");
                ByteBuffer sb = ByteBuffer.wrap(slotOut).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(2, sb.getInt(0), "slots total=2");
                checkEq(2, sb.getInt(4), "slots copied=2");
                checkEq(2, sb.getShort(8) & 0xFFFF, "first slot idx=2");
                checkEq(20, sb.getInt(12), "first count=20");
                checkEq(7, sb.getShort(40) & 0xFFFF, "second slot idx=7");
                check((sb.getShort(42) & HostQueryCodec.CS_GLINT) != 0, "sword child has GLINT");
                check(sb.getInt(56) > 0, "sword child lazily interned meta_id");
                checkEq(12, sb.getInt(60), "sword child damage=12");

                // 2. Lectern block_entity_data Book.
                ItemStack book = new ItemStack(Items.WRITABLE_BOOK);
                RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, lookup);
                CompoundTag lecTag = new CompoundTag();
                lecTag.put("Book", ItemStack.CODEC.encodeStart(ops, book).getOrThrow());
                ItemStack lectern = new ItemStack(Items.LECTERN);
                lectern.set(DataComponents.BLOCK_ENTITY_DATA, TypedEntityData.of(BlockEntityTypes.LECTERN, lecTag));
                int lecMeta = rt.componentBridge().internStack(lectern, ser);
                checkEq(24L, ic.handle(HostQueryCodec.OP_ITEM_CONTAINER_INFO, i32(lecMeta), infoOut), "lectern info");
                check((ByteBuffer.wrap(infoOut).order(ByteOrder.LITTLE_ENDIAN).getInt(0) & HostQueryCodec.CI_HAS_BLOCK_ENTITY_BOOK) != 0,
                    "lectern CI_HAS_BLOCK_ENTITY_BOOK");
                byte[] lecSlotReq = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(lecMeta).putInt(0).putInt(4).array();
                checkEq(40L, ic.handle(HostQueryCodec.OP_ITEM_CONTAINER_SLOTS, lecSlotReq, slotOut), "lectern book slot");

                // 3. SeededContainerLoot: never leaks seed in loot_table, export, or client intern (incl. nested!).
                long secretSeed = 0x1234_5678_9ABC_DEF0L;
                ResourceKey<LootTable> ltKey = ResourceKey.create(
                    Registries.LOOT_TABLE, Identifier.withDefaultNamespace("chests/end_city_treasure"));
                ItemStack lootBox = new ItemStack(Items.SHULKER_BOX);
                lootBox.set(DataComponents.CONTAINER_LOOT, new SeededContainerLoot(ltKey, secretSeed));
                ItemStack outer = new ItemStack(Items.CHEST);
                outer.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(lootBox)));
                int lootMeta = rt.componentBridge().internStack(lootBox, ser);
                int outerMeta = rt.componentBridge().internStack(outer, ser);

                byte[] ltOut = new byte[264];
                long ltRc = ic.handle(HostQueryCodec.OP_ITEM_CONTAINER_LOOT_TABLE, i32(lootMeta), ltOut);
                check(ltRc > 8L, "loot table returned");
                int ltLen = ByteBuffer.wrap(ltOut).order(ByteOrder.LITTLE_ENDIAN).getInt(4);
                checkEq("minecraft:chests/end_city_treasure",
                    new String(ltOut, 8, ltLen, StandardCharsets.UTF_8), "loot table id");

                byte[] expReq = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(outerMeta).putInt(HostQueryCodec.COMPONENT_READ_FLAG_REDACT_LOOT_SEED)
                    .putLong(0L).putInt(0).putInt(4096).array();
                byte[] expOut = new byte[4116];
                long expRc = ic.handle(HostQueryCodec.OP_COMPONENT_READ, expReq, expOut);
                check(expRc > 20L, "nested loot export ok");
                byte[] exported = java.util.Arrays.copyOfRange(expOut, 20, (int) expRc);
                DataComponentPatch expPatch = ser.decodePatch(exported);
                ItemStack innerBack = expPatch.split().added().get(DataComponents.CONTAINER).copyOne();
                checkEq(0L, innerBack.get(DataComponents.CONTAINER_LOOT).seed(), "nested loot seed stripped on export");

                // Client intern also strips seed from raw unredacted MCP1.
                int clientLootId = ic.internClientPatch(ser.encodeComponents(lootBox));
                check(clientLootId > 0, "client intern accepts loot box");
                checkEq(1, rt.componentBridge().refCount(clientLootId), "client intern stays pinned");
                DataComponentPatch clPatch = ser.decodePatch(rt.componentBridge().lookupBytes(clientLootId));
                checkEq(0L, clPatch.split().added().get(DataComponents.CONTAINER_LOOT).seed(), "client intern strips seed");

                // 4. Deeply nested container bomb (depth = 9 > MAX_CONTAINER_DEPTH 8) fails closed.
                ItemStack nested = new ItemStack(Items.STONE);
                for (int d = 0; d < 9; d++) {
                    ItemStack wrap = new ItemStack(Items.CHEST);
                    wrap.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(nested)));
                    nested = wrap;
                }
                check(!Mc264ItemComponents.checkContainerDepth(
                    nested.getComponentsPatch(), lookup, HostQueryCodec.MAX_CONTAINER_DEPTH, HostQueryCodec.MAX_CONTAINER_TOTAL_ITEMS),
                    "depth 9 rejected");
                byte[] deepMcp1 = ser.encodeComponents(nested);
                checkEq(ComponentInternBridge.META_ID_INVALID, ic.internClientPatch(deepMcp1), "client intern rejects depth 9");
                checkEq(ComponentInternBridge.META_ID_INVALID, ic.mergeAndIntern(0, deepMcp1), "merge rejects depth 9");
                int deepMeta = rt.componentBridge().internCanonical(deepMcp1);
                check(ic.sanitizeForExport(deepMcp1) == null, "export rejects depth 9");
                byte[] deepSlotReq = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(deepMeta).putInt(0).putInt(4).array();
                checkEq(40L, ic.handle(HostQueryCodec.OP_ITEM_CONTAINER_SLOTS, deepSlotReq, slotOut), "deep slot entry");
                ByteBuffer dsb = ByteBuffer.wrap(slotOut).order(ByteOrder.LITTLE_ENDIAN);
                check((dsb.getShort(10) & HostQueryCodec.CS_DEPTH_LIMITED) != 0, "deep child flagged CS_DEPTH_LIMITED");
                checkEq(ComponentInternBridge.META_ID_INVALID, dsb.getInt(24), "deep child meta_id is META_ID_INVALID");

                // 5. Food / consumable / group_index / use_remainder / patched stick.
                byte[] foodOut = new byte[32];
                checkEq(32L, ic.handle(HostQueryCodec.OP_ITEM_FOOD, itemKey(Items.GOLDEN_APPLE, 0), foodOut), "golden apple food");
                ByteBuffer fb = ByteBuffer.wrap(foodOut).order(ByteOrder.LITTLE_ENDIAN);
                check((fb.getInt(0) & HostQueryCodec.FOOD_HAS_FOOD) != 0, "gapple HAS_FOOD");
                check((fb.getInt(0) & HostQueryCodec.FOOD_HAS_CONSUMABLE) != 0, "gapple HAS_CONSUMABLE");
                check((fb.getInt(0) & HostQueryCodec.FOOD_CAN_ALWAYS_EAT) != 0, "gapple CAN_ALWAYS_EAT");
                checkEq(4, fb.getInt(4), "gapple nutrition=4");
                checkEq(2, fb.getInt(16), "gapple 2 effects");

                checkEq(32L, ic.handle(HostQueryCodec.OP_ITEM_FOOD, itemKey(Items.ROTTEN_FLESH, 0), foodOut), "rotten flesh food");
                check((ByteBuffer.wrap(foodOut).order(ByteOrder.LITTLE_ENDIAN).getInt(0) & HostQueryCodec.FOOD_HAS_HARMFUL_EFFECT) != 0,
                    "rotten flesh harmful");

                checkEq(32L, ic.handle(HostQueryCodec.OP_ITEM_FOOD, itemKey(Items.MUSHROOM_STEW, 0), foodOut), "stew food");
                checkEq(hashOf(Items.BOWL), ByteBuffer.wrap(foodOut).order(ByteOrder.LITTLE_ENDIAN).getLong(24), "stew use_remainder=bowl");

                checkEq(0L, ic.handle(HostQueryCodec.OP_ITEM_FOOD, itemKey(Items.STICK, 0), foodOut), "plain stick not food");
                ItemStack foodStick = new ItemStack(Items.STICK);
                foodStick.set(DataComponents.FOOD, new FoodProperties(6, 4.0f, false));
                foodStick.set(DataComponents.CONSUMABLE, Consumables.defaultFood()
                    .consumeSeconds(0.8f)
                    .onConsume(new ApplyStatusEffectsConsumeEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 0), 1.0f))
                    .onConsume(new ApplyStatusEffectsConsumeEffect(new MobEffectInstance(MobEffects.POISON, 60, 1), 0.5f))
                    .build());
                int fsMeta = rt.componentBridge().internStack(foodStick, ser);
                byte[] effReq = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(hashOf(Items.STICK)).putInt(fsMeta).putInt(8).array();
                byte[] effOut = new byte[4 + 8 * 24];
                checkEq(52L, ic.handle(HostQueryCodec.OP_ITEM_CONSUME_EFFECTS, effReq, effOut), "patched stick 2 effects");
                checkEq(0, effOut[4 + 21] & 0xFF, "effect 0 group_index=0");
                checkEq(1, effOut[4 + 24 + 21] & 0xFF, "effect 1 group_index=1");
                checkEq(HostQueryCodec.EFFECT_CAT_HARMFUL, effOut[4 + 24 + 20], "effect 1 harmful");

                // 6. Sibling-preserving component_merge (keeps enchantments, damage, custom_name, repair_cost, lore).
                ItemStack wand = new ItemStack(Items.DIAMOND_SWORD);
                wand.enchant(lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.MENDING), 1);
                wand.setDamageValue(42);
                wand.set(DataComponents.REPAIR_COST, 3);
                wand.set(DataComponents.CUSTOM_NAME, Component.literal("My Wand").withStyle(ChatFormatting.GOLD));
                wand.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Keep me"))));
                int wandMeta = rt.componentBridge().internStack(wand, ser);
                byte[] overlay = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present("constructionwand:options", new byte[] { 1, 2, 3, 4 })
                ));
                int mergedMeta = ic.mergeAndIntern(wandMeta, overlay);
                checkEq(0, rt.componentBridge().refCount(mergedMeta), "component_merge is transient (grace-protected)");
                check(mergedMeta > 0 && mergedMeta != wandMeta, "merged wand meta");
                ItemStack mergedWand = ser.decodeStack(Items.DIAMOND_SWORD, 1, mergedMeta, rt.componentBridge().lookupBytes(mergedMeta));
                checkEq(42, mergedWand.getDamageValue(), "merge keeps damage");
                checkEq(3, mergedWand.get(DataComponents.REPAIR_COST), "merge keeps repair_cost");
                checkEq("My Wand", mergedWand.get(DataComponents.CUSTOM_NAME).getString(), "merge keeps custom_name");
                check(!mergedWand.get(DataComponents.ENCHANTMENTS).isEmpty(), "merge keeps enchantments");
                checkEq(1, mergedWand.get(DataComponents.LORE).lines().size(), "merge keeps lore");

                // 6b. setContainerAndIntern preserves siblings, clears cleanly, and rejects deep/oversize/unknown.
                ItemStack bagChild = wand.copy();
                ItemContainerContents bagContents = ItemContainerContents.fromItems(List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND, 12), bagChild));
                int withCont = ic.setContainerAndIntern(mergedMeta, bagContents);
                check(withCont != ComponentInternBridge.META_ID_INVALID && withCont != ComponentInternBridge.META_ID_EMPTY, "setContainerAndIntern ok");
                checkEq(0, rt.componentBridge().refCount(withCont), "setContainerAndIntern is transient");
                ItemStack decodedBag = ser.decodeStack(Items.DIAMOND_SWORD, 1, withCont, rt.componentBridge().lookupBytes(withCont));
                checkEq("My Wand", decodedBag.get(DataComponents.CUSTOM_NAME).getString(), "setContainer keeps custom_name");
                checkEq(42, decodedBag.getDamageValue(), "setContainer keeps damage");
                check(!decodedBag.get(DataComponents.ENCHANTMENTS).isEmpty(), "setContainer keeps enchantments");
                NonNullList<ItemStack> bagOut = NonNullList.withSize(3, ItemStack.EMPTY);
                decodedBag.get(DataComponents.CONTAINER).copyInto(bagOut);
                check(bagOut.get(0).isEmpty(), "setContainer slot 0 empty");
                checkEq(12, bagOut.get(1).getCount(), "setContainer slot 1 count 12");
                checkEq("My Wand", bagOut.get(2).get(DataComponents.CUSTOM_NAME).getString(), "setContainer slot 2 nested meta preserved");
                int clearedBag = ic.setContainerAndIntern(withCont, null);
                checkEq(mergedMeta, clearedBag, "setContainer clear restores exact sibling meta_id");
                int onlyCont = ic.setContainerAndIntern(ComponentInternBridge.META_ID_EMPTY, bagContents);
                check(onlyCont > 0, "setContainer on empty base ok");
                checkEq(ComponentInternBridge.META_ID_EMPTY, ic.setContainerAndIntern(onlyCont, null), "setContainer clear to empty");
                checkEq(ComponentInternBridge.META_ID_INVALID, ic.setContainerAndIntern(0x12345678, bagContents), "setContainer unknown base rejected");
                ItemStack deepWrap = new ItemStack(Items.STONE);
                for (int d = 0; d < HostQueryCodec.MAX_CONTAINER_DEPTH + 1; d++) {
                    ItemStack next = new ItemStack(Items.SHULKER_BOX);
                    next.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(deepWrap)));
                    deepWrap = next;
                }
                checkEq(ComponentInternBridge.META_ID_INVALID,
                    ic.setContainerAndIntern(ComponentInternBridge.META_ID_EMPTY, ItemContainerContents.fromItems(List.of(deepWrap))),
                    "setContainer rejects excessive nesting depth");
                ItemStack hugeChild = new ItemStack(Items.STONE);
                CompoundTag hugeTag = new CompoundTag();
                hugeTag.putByteArray("blob", new byte[ComponentInternBridge.DELTA_MAX_PAYLOAD_BYTES + 128]);
                hugeChild.set(DataComponents.CUSTOM_DATA, CustomData.of(hugeTag));
                checkEq(ComponentInternBridge.META_ID_INVALID,
                    ic.setContainerAndIntern(ComponentInternBridge.META_ID_EMPTY, ItemContainerContents.fromItems(List.of(hugeChild))),
                    "setContainer rejects payload > DELTA_MAX_PAYLOAD_BYTES");

                // 6c. MarrowCustomRecipe optional shaped display codec, isSpecial, placementInfo, and display().
                var jsonOps = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, lookup);
                var plainJson = com.google.gson.JsonParser.parseString("{\"id\":\"inmis:plain\"}");
                MarrowCustomRecipe plainRec = MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, plainJson).getOrThrow();
                check(plainRec.isSpecial() && !plainRec.hasShapedDisplay() && plainRec.display().isEmpty(), "plain custom recipe stays special");
                var shapedJson = com.google.gson.JsonParser.parseString(
                    "{\"id\":\"inmis:plated\",\"category\":\"equipment\",\"group\":\"bags\","
                        + "\"pattern\":[\"II\",\"IS\"],\"key\":{\"I\":\"minecraft:iron_ingot\",\"S\":\"minecraft:stick\"},"
                        + "\"result\":{\"id\":\"minecraft:chest\",\"count\":1}}");
                MarrowCustomRecipe shapedRec = MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, shapedJson).getOrThrow();
                check(!shapedRec.isSpecial() && shapedRec.hasShapedDisplay(), "shaped custom recipe is learnable");
                checkEq(2, shapedRec.displayWidth(), "shaped width 2");
                checkEq(2, shapedRec.displayHeight(), "shaped height 2");
                checkEq("bags", shapedRec.group(), "shaped group");
                check(shapedRec.category() == net.minecraft.world.item.crafting.CraftingBookCategory.EQUIPMENT, "shaped category");
                checkEq(1, shapedRec.display().size(), "shaped display count 1");
                check(shapedRec.display().get(0) instanceof net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay, "ShapedCraftingRecipeDisplay");
                check(!shapedRec.placementInfo().isImpossibleToPlace(), "shaped placementInfo placeable");
                var partialJson = com.google.gson.JsonParser.parseString(
                    "{\"id\":\"inmis:bad\",\"pattern\":[\"I\"],\"key\":{\"I\":\"minecraft:iron_ingot\"}}");
                check(MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, partialJson).isError(), "partial shaped display rejected");

                // 6d. item_set_default_components EQUIPPABLE clear/restore on vanilla leather chestplate.
                var origEq = Items.LEATHER_CHESTPLATE.components().get(DataComponents.EQUIPPABLE);
                check(origEq != null, "leather chestplate starts equippable");
                check(Mc264WorldOps.applyItemDefaultComponents(
                    Items.LEATHER_CHESTPLATE, com.marrow.hostcore.PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE, 0, 0, 0f, false, lookup),
                    "clear equippable ok");
                check(Items.LEATHER_CHESTPLATE.components().get(DataComponents.EQUIPPABLE) == null, "equippable cleared");
                check(Mc264WorldOps.applyItemDefaultComponents(
                    Items.LEATHER_CHESTPLATE, com.marrow.hostcore.PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE, 0, 0, 0f, false, lookup),
                    "restore equippable ok");
                check(origEq.equals(Items.LEATHER_CHESTPLATE.components().get(DataComponents.EQUIPPABLE)), "equippable restored");
                Mc264WorldOps.resetAll();

                // 7. Atomic container extraction (shulker box + dyed bundle, preserves siblings & refuses loot/count>1).
                checkEq(15, ic.extractFromContainerStack(box, hashOf(Items.STONE), 0, 15), "extract 15 stone from shulker");
                checkEq("Builder Box", box.get(DataComponents.CUSTOM_NAME).getString(), "shulker name preserved");
                checkEq(7, box.get(DataComponents.CUSTOM_DATA).copyTag().getIntOr("tag_v", 0), "shulker custom_data preserved");
                NonNullList<ItemStack> after = NonNullList.withSize(27, ItemStack.EMPTY);
                box.get(DataComponents.CONTAINER).copyInto(after);
                checkEq(5, after.get(2).getCount(), "slot 2 has 5 stone left");
                checkEq(Items.DIAMOND_SWORD, after.get(7).getItem(), "slot 7 sword preserved at index 7");
                checkEq(0, ic.extractFromContainerStack(lootBox, hashOf(Items.STONE), 0, 1), "refuses loot box");
                ItemStack stacked = box.copyWithCount(2);
                checkEq(0, ic.extractFromContainerStack(stacked, hashOf(Items.STONE), 0, 1), "refuses count=2");

                ItemStack bundle = new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace("red_bundle")));
                bundle.set(DataComponents.CUSTOM_NAME, Component.literal("Red Pouch"));
                bundle.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(
                    new ItemStackTemplate(Items.STONE, 10),
                    new ItemStackTemplate(Items.DIRT, 8)
                )));
                checkEq(10, ic.extractFromContainerStack(bundle, hashOf(Items.STONE), 0, 64), "extract all stone from bundle");
                checkEq("Red Pouch", bundle.get(DataComponents.CUSTOM_NAME).getString(), "bundle name preserved");
                checkEq(1, bundle.get(DataComponents.BUNDLE_CONTENTS).size(), "bundle keeps dirt");
            } finally {
                rt.shutdown();
            }
        }

        private static void testMitxItemProps(HolderLookup.Provider reloadable) {
            HostDiagRing diag = new HostDiagRing(64, 0L);
            // Knife: custom mineable tag, no creative destroy, Weapon(1), repairable tag.
            ItemExtras knifeEx = new ItemExtras(
                ItemExtras.FLAG_NO_CREATIVE_DESTROY | ItemExtras.FLAG_HAS_WEAPON_DAMAGE | ItemExtras.FLAG_HAS_TOOL_DAMAGE,
                0.0f, 0, 0, 0, ItemExtras.USE_ANIM_NONE, 0, 1, 1,
                "", "", "#minecraft:iron_tool_materials", "minecraft:mineable/hoe",
                "", "", "", "", "", List.of(), List.of()
            );
            ItemDef88 knifeDef = new ItemDef88(
                0, "fd:iron_knife", Xxh64.hash("fd:iron_knife"), 0, 0, 1, 14, 250,
                ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL, 2, ItemDef88.ARMOR_NONE,
                3.5f, -2.0f, 6.0f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ).withExtras(knifeEx);
            RecProps kp = new RecProps();
            Mc264ItemProps.applyItemProperties(kp, knifeDef, diag);
            DataComponentMap km = kp.immediate.build();
            Weapon kw = km.get(DataComponents.WEAPON);
            check(kw != null && kw.itemDamagePerAttack() == 1, "knife Weapon(1)");
            Tool kt = kp.resolve(DataComponents.TOOL, reloadable);
            check(kt != null && kt.rules().size() == 2 && !kt.canDestroyBlocksInCreative(), "knife single mineable tag + no creative destroy");
            check(kt.rules().get(1).blocks().unwrapKey().map(k -> k.equals(BlockTags.MINEABLE_WITH_HOE)).orElse(false),
                "knife uses custom mineable tag");

            // Drink + use_remainder + compostable + fuel + villager_food + consume & stew effects.
            ItemExtras drinkEx = new ItemExtras(
                ItemExtras.FLAG_ALWAYS_EDIBLE | ItemExtras.FLAG_HAS_CONSUMABLE,
                0.8f, 300, 0, ItemExtras.COMPOST_BPS_MEDIUM, ItemExtras.USE_ANIM_DRINK, 2, 0, 0,
                "minecraft:glass_bottle", "minecraft:bowl", "", "", "", "", "", "", "item.fd.tonic",
                List.of(new ItemExtras.Effect("minecraft:regeneration", 100, 1, 5000, 0)),
                List.of(new ItemExtras.Effect("minecraft:strength", 120, 0, 10000, 0))
            );
            ItemDef88 drinkDef = new ItemDef88(
                1, "fd:tonic", Xxh64.hash("fd:tonic"), 0, 0, 16, 0, 0,
                ItemDef88.RARITY_COMMON, ItemDef88.ITEM_FOOD, 0, ItemDef88.ARMOR_NONE,
                0, 0, 0, 0, 0, 0, 2, 0, 0.5f, 0, 0, 0, 0, 0, 0
            ).withExtras(drinkEx);
            RecProps dp = new RecProps();
            Mc264ItemProps.applyItemProperties(dp, drinkDef, diag);
            DataComponentMap dm = dp.immediate.build();
            check(dm.get(DataComponents.FOOD).canAlwaysEat(), "tonic alwaysEdible");
            check(dm.has(DataComponents.USE_REMAINDER), "tonic USE_REMAINDER");
            check(dm.has(DataComponents.COMPOSTABLE), "tonic COMPOSTABLE");
            CookingFuel cf = dm.get(DataComponents.COOKING_FUEL);
            check(cf != null && cf.burnTime() instanceof ResolvableInt.Constant c && c.value() == 300, "tonic fuel=300");
            check(dm.has(DataComponents.VILLAGER_FOOD), "tonic VILLAGER_FOOD");
            Consumable dc = dp.resolve(DataComponents.CONSUMABLE, reloadable);
            check(dc != null && dc.animation() == ItemUseAnimation.DRINK && Math.abs(dc.consumeSeconds() - 0.8f) < 1e-4f
                && dc.onConsumeEffects().size() == 1, "tonic Consumable DRINK 0.8s + 1 effect");
            SuspiciousStewEffects se = dp.resolve(DataComponents.SUSPICIOUS_STEW_EFFECTS, reloadable);
            check(se != null && se.effects().size() == 1 && se.effects().get(0).duration() == 120, "tonic stew effect");
            checkEq("item.fd.tonic", dp.descOverride, "tonic overrideDescription");

            // Probe helmet: Equippable assetId + equipSound.
            ItemExtras helmEx = new ItemExtras(
                0, 0.0f, 0, 0, 0, 0, 0, 0, 0,
                "", "", "#minecraft:repairs_iron_armor", "", "", "",
                "minecraft:iron", "minecraft:item.armor.equip_iron", "",
                List.of(), List.of()
            );
            ItemDef88 helmDef = new ItemDef88(
                2, "top:iron_helmet_probe", Xxh64.hash("top:iron_helmet_probe"), 0, 0, 1, 9, 165,
                ItemDef88.RARITY_COMMON, ItemDef88.ITEM_ARMOR, 0, ItemDef88.ARMOR_HEAD,
                0, 0, 0, 2.0f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
            ).withExtras(helmEx);
            RecProps hp = new RecProps();
            Mc264ItemProps.applyItemProperties(hp, helmDef, diag);
            Equippable eq = hp.immediate.build().get(DataComponents.EQUIPPABLE);
            check(eq != null && eq.slot() == EquipmentSlot.HEAD, "helmet slot HEAD");
            checkEq(EquipmentAssets.IRON, eq.assetId().orElse(null), "helmet assetId IRON");
            check(eq.equipSound().isPresent(), "helmet equipSound present");
        }

        private static void unfreezeRegistry(Object reg) throws Exception {
            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(reg, false);
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(reg, new IdentityHashMap<>());
        }

        private static ItemDef88 simpleItemDef(int defId, String id, int maxStack, int category, int blockId) {
            return new ItemDef88(
                defId, id, Xxh64.hash(id), 0, 0, maxStack, 0, 0,
                ItemDef88.RARITY_COMMON, category, 0, ItemDef88.ARMOR_NONE,
                0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, blockId, 0,
                McntDefs.CREATIVE_TAB_UNASSIGNED, 0
            );
        }

        private static void testSkipImplicitLiquidBlockPairing() throws Exception {
            unfreezeRegistry(BuiltInRegistries.FLUID);
            unfreezeRegistry(BuiltInRegistries.BLOCK);
            unfreezeRegistry(BuiltInRegistries.ITEM);

            Path tmp = Files.createTempDirectory("marrow-mc264-liq-pair-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                String slimeId = "industrialforegoing:pink_slime";
                String bucketId = "industrialforegoing:pink_slime_bucket";
                String solidId = "industrialforegoing:pink_slime_block";
                String crateId = "iftest:implicit_crate";
                String nectarId = "iftest:water_nectar";
                String explicitId = "iftest:explicit_slime_placer";

                ItemDef88 slimeDef = simpleItemDef(0, slimeId, 64, ItemDef88.ITEM_PLAIN, 0);
                ItemDef88 bucketDef = simpleItemDef(1, bucketId, 1, ItemDef88.ITEM_BUCKET, 0);
                ItemDef88 solidDef = simpleItemDef(2, solidId, 64, ItemDef88.ITEM_BLOCK_ITEM, 0);
                ItemDef88 crateDef = simpleItemDef(3, crateId, 64, ItemDef88.ITEM_PLAIN, 0);
                ItemDef88 nectarDef = simpleItemDef(4, nectarId, 16, ItemDef88.ITEM_FOOD, 0);
                ItemExtras explicitEx = new ItemExtras(
                    0, 0f, 0, 0, 0, ItemExtras.USE_ANIM_NONE, 0, 0, 0,
                    "", "", "", "", slimeId, "", "", "", "", List.of(), List.of()
                );
                ItemDef88 explicitDef = simpleItemDef(5, explicitId, 1, ItemDef88.ITEM_PLAIN, 0).withExtras(explicitEx);

                long slimeHash = Xxh64.hash(slimeId);
                long bucketHash = Xxh64.hash(bucketId);
                McntDefs.FluidExtras flx = new McntDefs.FluidExtras(
                    slimeHash, 0L, bucketHash, "", "", "", 0, 4, 1, 5, 100.0f, 1.0f, 0, 0.25f, 1.0f, 0, 0
                );
                McntDefs.FluidDef fluidDef = new McntDefs.FluidDef(
                    0, slimeId, slimeHash, 0xFF88CCFF, 1000, 1000, 300_000, 0, false, 0, flx
                );

                Map<String, Block> byId = new LinkedHashMap<>();
                Map<Integer, Block> byDefId = new LinkedHashMap<>();
                Map<Long, Block> blocksByHash = new HashMap<>();
                int fluidRegCount = Mc264Fluids.registerLoadedFluids(
                    rt,
                    new McntDefs.FluidDef[] { fluidDef },
                    new McntDefs.BlockDef[0],
                    new ItemDef88[] { slimeDef, bucketDef },
                    byId,
                    blocksByHash
                );
                checkEq(2, fluidRegCount, "registerLoadedFluids registers fluid and MarrowLiquidBlock only");
                Block liquidBlock = byId.get(slimeId);
                check(liquidBlock instanceof Mc264Fluids.MarrowLiquidBlock,
                    "registerLoadedFluids stores MarrowLiquidBlock in byId");
                checkEq(liquidBlock, blocksByHash.get(slimeHash),
                    "registerLoadedFluids stores MarrowLiquidBlock in registeredBlocksByHash");
                check(!BuiltInRegistries.ITEM.containsKey(Identifier.parse(slimeId)),
                    "registerLoadedFluids does not auto-register a BlockItem for MarrowLiquidBlock");

                ResourceKey<Block> solidKey = ResourceKey.create(Registries.BLOCK, Identifier.parse(solidId));
                Block solidBlock = Registry.register(
                    BuiltInRegistries.BLOCK, solidKey,
                    new MarrowBlock(0, BlockBehaviour.Properties.of().setId(solidKey), false, null, null, rt));
                byId.put(solidId, solidBlock);
                byDefId.put(0, solidBlock);

                ResourceKey<Block> crateKey = ResourceKey.create(Registries.BLOCK, Identifier.parse(crateId));
                Block crateBlock = Registry.register(
                    BuiltInRegistries.BLOCK, crateKey,
                    new MarrowBlock(1, BlockBehaviour.Properties.of().setId(crateKey), false, null, null, rt));
                byId.put(crateId, crateBlock);
                byDefId.put(1, crateBlock);

                // Vanilla LiquidBlock in byId also must not be implicitly paired.
                byId.put(nectarId, Blocks.WATER);

                check(!Mc264ItemProps.canImplicitlyPairBlock(null), "null cannot implicitly pair");
                check(!Mc264ItemProps.canImplicitlyPairBlock(liquidBlock), "MarrowLiquidBlock cannot implicitly pair");
                check(!Mc264ItemProps.canImplicitlyPairBlock(Blocks.WATER), "vanilla LiquidBlock cannot implicitly pair");
                check(Mc264ItemProps.canImplicitlyPairBlock(solidBlock), "normal MarrowBlock can implicitly pair");

                // 1. Standalone ITEM_PLAIN sharing an ID with MarrowLiquidBlock stays a plain MarrowItem.
                Item slimeItem = Mc264ItemProps.registerModItem(slimeDef, Identifier.parse(slimeId), byId, byDefId, rt);
                check(slimeItem instanceof MarrowItem,
                    "pink_slime is MarrowItem (got " + slimeItem.getClass().getSimpleName() + ")");
                check(!(slimeItem instanceof BlockItem), "pink_slime is not a BlockItem");
                checkEq("item.industrialforegoing.pink_slime", slimeItem.getDescriptionId(),
                    "pink_slime keeps item.* description key");
                check(!Item.BY_BLOCK.containsKey(liquidBlock),
                    "MarrowLiquidBlock is not added to Item.BY_BLOCK for standalone ITEM_PLAIN");

                // 2. Fluid bucket stays a standalone MarrowItem with BUCKET craft remainder and fluid binding.
                Item bucketItem = Mc264ItemProps.registerModItem(bucketDef, Identifier.parse(bucketId), byId, byDefId, rt);
                check(bucketItem instanceof MarrowItem && !(bucketItem instanceof BlockItem),
                    "pink_slime_bucket stays a standalone MarrowItem");
                checkEq("item.industrialforegoing.pink_slime_bucket", bucketItem.getDescriptionId(),
                    "pink_slime_bucket keeps item.* description key");
                ItemStackTemplate rem = bucketItem.getCraftingRemainder();
                check(rem != null && rem.item().value() == Items.BUCKET,
                    "pink_slime_bucket keeps Items.BUCKET crafting remainder");
                Fluid fluid = BuiltInRegistries.FLUID.getValue(Identifier.parse(slimeId));
                checkEq(ResourceKey.create(Registries.ITEM, Identifier.parse(bucketId)), fluid.getBucket(),
                    "fluid keeps bucketItem key binding");

                // 3. Other non-block-item categories (ITEM_FOOD) also skip vanilla LiquidBlock.
                Item nectarItem = Mc264ItemProps.registerModItem(nectarDef, Identifier.parse(nectarId), byId, byDefId, rt);
                check(nectarItem instanceof MarrowItem && !(nectarItem instanceof BlockItem),
                    "ITEM_FOOD sharing ID with LiquidBlock stays MarrowItem");
                checkEq("item.iftest.water_nectar", nectarItem.getDescriptionId(),
                    "water_nectar keeps item.* description key");
                check(!Item.BY_BLOCK.containsKey(Blocks.WATER),
                    "Blocks.WATER is not added to Item.BY_BLOCK");

                // 4. Normal block+item pairs (both ITEM_BLOCK_ITEM and implicit ITEM_PLAIN) stay paired.
                Item solidItem = Mc264ItemProps.registerModItem(solidDef, Identifier.parse(solidId), byId, byDefId, rt);
                check(solidItem instanceof MarrowBlockItem, "pink_slime_block registers as MarrowBlockItem");
                checkEq("block.industrialforegoing.pink_slime_block", solidItem.getDescriptionId(),
                    "pink_slime_block keeps block.* description key");
                checkEq(solidItem, Item.BY_BLOCK.get(solidBlock), "pink_slime_block enters Item.BY_BLOCK");

                Item crateItem = Mc264ItemProps.registerModItem(crateDef, Identifier.parse(crateId), byId, byDefId, rt);
                check(crateItem instanceof MarrowBlockItem, "implicit same-ID normal block stays MarrowBlockItem");
                checkEq("block.iftest.implicit_crate", crateItem.getDescriptionId(),
                    "implicit_crate keeps block.* description key");
                checkEq(crateItem, Item.BY_BLOCK.get(crateBlock), "implicit_crate enters Item.BY_BLOCK");

                // 5. Explicit MITX.block_id pairing remains untouched.
                Item explicitItem = Mc264ItemProps.registerModItem(
                    explicitDef, Identifier.parse(explicitId), byId, byDefId, rt);
                check(explicitItem instanceof MarrowBlockItem mbi && mbi.getBlock() == liquidBlock,
                    "explicit MITX.block_id still pairs with targeted block");
            } finally {
                rt.shutdown();
            }
        }

        private static ItemDef88 toolItemDef(int defId, String id, int maxStack, int durability, int category) {
            return new ItemDef88(
                defId, id, Xxh64.hash(id), 0, 0, maxStack, 14, durability,
                ItemDef88.RARITY_COMMON, category, 0, ItemDef88.ARMOR_NONE,
                0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0,
                McntDefs.CREATIVE_TAB_UNASSIGNED, 0
            );
        }

        private static ItemExtras craftRemainderExtras(int flags, String craftRemainder) {
            return new ItemExtras(
                flags, 0f, 0, 0, 0, ItemExtras.USE_ANIM_NONE, 0, 0, 0,
                "", craftRemainder, "", "", "", "", "", "", "", List.of(), List.of()
            );
        }

        private static void testKeepCraftRemainderComponents(
            HolderLookup.Provider lookup,
            HolderLookup.Provider reloadable
        ) throws Exception {
            unfreezeRegistry(BuiltInRegistries.ITEM);

            // Shaped, shapeless, and transmute recipes all inherit CraftingRecipe.getRemainingItems,
            // which delegates to CraftingRecipe.defaultCraftingReminder.
            checkEq(CraftingRecipe.class,
                ShapedRecipe.class.getMethod("getRemainingItems", CraftingInput.class).getDeclaringClass(),
                "ShapedRecipe inherits CraftingRecipe.getRemainingItems");
            checkEq(CraftingRecipe.class,
                ShapelessRecipe.class.getMethod("getRemainingItems", CraftingInput.class).getDeclaringClass(),
                "ShapelessRecipe inherits CraftingRecipe.getRemainingItems");
            checkEq(CraftingRecipe.class,
                TransmuteRecipe.class.getMethod("getRemainingItems", CraftingInput.class).getDeclaringClass(),
                "TransmuteRecipe inherits CraftingRecipe.getRemainingItems");

            Path tmp = Files.createTempDirectory("marrow-mc264-craft-rem-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                int keep = ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS;
                String mortarId = "crtest:mortar_keep";
                String pestleId = "crtest:pestle_keep_implicit";
                String plainMortarId = "crtest:mortar_plain";
                String soupId = "crtest:soup_bowl";
                String bucketId = "crtest:fluid_bucket";
                String reusableBucketId = "crtest:reusable_bucket";
                String grainId = "crtest:grain";

                Item mortarKeep = Mc264ItemProps.registerModItem(
                    toolItemDef(0, mortarId, 1, 64, ItemDef88.ITEM_TOOL)
                        .withExtras(craftRemainderExtras(keep, mortarId)),
                    Identifier.parse(mortarId), Map.of(), Map.of(), rt);
                Item pestleKeep = Mc264ItemProps.registerModItem(
                    toolItemDef(1, pestleId, 16, 0, ItemDef88.ITEM_PLAIN)
                        .withExtras(craftRemainderExtras(keep, "")),
                    Identifier.parse(pestleId), Map.of(), Map.of(), rt);
                Item mortarPlain = Mc264ItemProps.registerModItem(
                    toolItemDef(2, plainMortarId, 1, 64, ItemDef88.ITEM_TOOL)
                        .withExtras(craftRemainderExtras(0, plainMortarId)),
                    Identifier.parse(plainMortarId), Map.of(), Map.of(), rt);
                Item soupBowl = Mc264ItemProps.registerModItem(
                    toolItemDef(3, soupId, 1, 0, ItemDef88.ITEM_FOOD)
                        .withExtras(craftRemainderExtras(keep, "minecraft:bowl")),
                    Identifier.parse(soupId), Map.of(), Map.of(), rt);
                Item fluidBucket = Mc264ItemProps.registerModItem(
                    toolItemDef(4, bucketId, 1, 0, ItemDef88.ITEM_BUCKET)
                        .withExtras(craftRemainderExtras(keep, "")),
                    Identifier.parse(bucketId), Map.of(), Map.of(), rt);
                Item reusableBucket = Mc264ItemProps.registerModItem(
                    toolItemDef(5, reusableBucketId, 1, 0, ItemDef88.ITEM_BUCKET)
                        .withExtras(craftRemainderExtras(keep, reusableBucketId)),
                    Identifier.parse(reusableBucketId), Map.of(), Map.of(), rt);
                Item grain = Mc264ItemProps.registerModItem(
                    simpleItemDef(6, grainId, 64, ItemDef88.ITEM_PLAIN, 0),
                    Identifier.parse(grainId), Map.of(), Map.of(), rt);
                Mc264ItemProps.resolveDeferredCraftRemainders(rt.diagnostics());
                for (DataComponentInitializers.PendingComponents<?> p
                    : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                    p.apply();
                }

                check(Mc264ItemProps.keepsCraftRemainderComponents(mortarKeep), "mortar_keep enabled");
                check(Mc264ItemProps.keepsCraftRemainderComponents(pestleKeep), "pestle_keep_implicit enabled");
                check(Mc264ItemProps.keepsCraftRemainderComponents(reusableBucket), "reusable_bucket enabled");
                check(!Mc264ItemProps.keepsCraftRemainderComponents(mortarPlain), "mortar_plain disabled");
                check(!Mc264ItemProps.keepsCraftRemainderComponents(soupBowl), "non-self soup_bowl disabled");
                check(!Mc264ItemProps.keepsCraftRemainderComponents(fluidBucket), "default-bucket fluid_bucket disabled");
                check(!Mc264ItemProps.keepsCraftRemainderComponents(grain), "plain grain disabled");
                check(!Mc264ItemProps.keepsCraftRemainderComponents(Items.MILK_BUCKET), "vanilla milk bucket disabled");

                // Self-remainder template is populated for both explicit self and empty craft_remainder.
                ItemStackTemplate mortarTmpl = Mc264ItemProps.filterCraftingRemainder(null, mortarKeep);
                check(mortarTmpl != null && mortarTmpl.item().value() == mortarKeep,
                    "mortar_keep registers self template");
                ItemStackTemplate pestleTmpl = Mc264ItemProps.filterCraftingRemainder(null, pestleKeep);
                check(pestleTmpl != null && pestleTmpl.item().value() == pestleKeep,
                    "pestle_keep_implicit registers self template for recipe display");

                // Non-self remainders emit MITX_CRAFT_REMAINDER warnings instead of silently overriding.
                boolean warnedSoup = false;
                boolean warnedBucket = false;
                for (HostDiagRing.Entry entry : rt.diagnostics().snapshot()) {
                    if ("MITX_CRAFT_REMAINDER".equals(entry.code())) {
                        if (entry.message().contains(soupId)) warnedSoup = true;
                        if (entry.message().contains(bucketId)) warnedBucket = true;
                    }
                }
                check(warnedSoup, "warned for non-self craft_remainder on soup_bowl");
                check(warnedBucket, "warned for default non-self craft_remainder on fluid_bucket");

                net.minecraft.core.Holder<Enchantment> unbreaking =
                    lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING);
                net.minecraft.core.Holder<Enchantment> mending =
                    lookup.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.MENDING);

                CompoundTag mortarTag = new CompoundTag();
                mortarTag.putInt("uses", 7);
                ItemStack mortarIn = new ItemStack(mortarKeep);
                mortarIn.set(DataComponents.CUSTOM_NAME, Component.literal("Grandma's Mortar"));
                mortarIn.enchant(unbreaking, 3);
                mortarIn.enchant(mending, 1);
                mortarIn.setDamageValue(19);
                mortarIn.set(DataComponents.CUSTOM_DATA, CustomData.of(mortarTag));

                ItemStack mortarOverstacked = mortarIn.copy();
                mortarOverstacked.setCount(3);

                CompoundTag pestleTag = new CompoundTag();
                pestleTag.putInt("tier", 2);
                ItemStack pestleIn = new ItemStack(pestleKeep, 5);
                pestleIn.set(DataComponents.CUSTOM_NAME, Component.literal("Stone Pestle"));
                pestleIn.enchant(unbreaking, 2);
                pestleIn.set(DataComponents.CUSTOM_DATA, CustomData.of(pestleTag));

                ItemStack soupIn = new ItemStack(soupBowl);
                soupIn.set(DataComponents.CUSTOM_NAME, Component.literal("Named Soup"));

                ItemStack bucketIn = new ItemStack(fluidBucket);
                bucketIn.set(DataComponents.CUSTOM_NAME, Component.literal("Named Bucket"));

                ItemStack reusableIn = new ItemStack(reusableBucket);
                reusableIn.set(DataComponents.CUSTOM_NAME, Component.literal("Everfull Pail"));

                ItemStack milkIn = new ItemStack(Items.MILK_BUCKET);
                milkIn.set(DataComponents.CUSTOM_NAME, Component.literal("Named Milk"));

                ItemStack grainIn = new ItemStack(grain, 8);

                CraftingInput input = CraftingInput.of(3, 3, List.of(
                    mortarIn, mortarOverstacked, pestleIn,
                    soupIn, bucketIn, reusableIn,
                    milkIn, grainIn, ItemStack.EMPTY
                ));
                checkEq(9, input.size(), "3x3 CraftingInput keeps all 9 slots");

                // Apply the real Mc264Hooks entry to real 26.4.1 CraftingRecipe.class, verify bytecode,
                // define it in a child loader so the JVM verifier runs on the interface, and invoke it.
                ClassLoader parent = Mc264ItemComponentsTest.class.getClassLoader();
                byte[] origBytes;
                try (InputStream is = parent.getResourceAsStream(Mc264Hooks.CLS_CRAFTING_RECIPE + ".class")) {
                    check(is != null, "CraftingRecipe.class resource present");
                    origBytes = is.readAllBytes();
                }
                var resolver = ClassFileHooker.resolverFor(parent);
                byte[] hookedBytes = ClassFileHooker.apply(
                    origBytes,
                    Mc264Hooks.hooksFor(Mc264Hooks.CLS_CRAFTING_RECIPE, true),
                    List.of(),
                    resolver
                );
                check(hookedBytes != null && hookedBytes.length > origBytes.length,
                    "CraftingRecipe.class transformed by Mc264Hooks");
                var verifyErrors = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver))
                    .verify(hookedBytes);
                check(verifyErrors.isEmpty(), "hooked CraftingRecipe verifies cleanly: " + verifyErrors);

                String binaryName = Mc264Hooks.CLS_CRAFTING_RECIPE.replace('/', '.');
                ClassLoader child = new ClassLoader(parent) {
                    @Override
                    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        if (binaryName.equals(name)) {
                            Class<?> loaded = findLoadedClass(name);
                            if (loaded == null) {
                                loaded = defineClass(name, hookedBytes, 0, hookedBytes.length);
                            }
                            if (resolve) {
                                resolveClass(loaded);
                            }
                            return loaded;
                        }
                        return super.loadClass(name, resolve);
                    }
                };
                Class<?> hookedRecipe = child.loadClass(binaryName);
                Method defaultRem = hookedRecipe.getMethod("defaultCraftingReminder", CraftingInput.class);
                List<?> rems = (List<?>) defaultRem.invoke(null, input);
                checkEq(9, rems.size(), "hooked defaultCraftingReminder returns 9 slots");

                // Slot 0: mortar_keep (count 1) preserves name, enchantments, damage, custom_data.
                ItemStack r0 = (ItemStack) rems.get(0);
                check(r0 != mortarIn && r0.getItem() == mortarKeep, "mortar_keep returns distinct copy");
                checkEq(1, r0.getCount(), "mortar_keep remainder count == 1");
                checkEq("Grandma's Mortar", r0.get(DataComponents.CUSTOM_NAME).getString(),
                    "mortar_keep keeps custom name");
                ItemEnchantments r0Ench = r0.get(DataComponents.ENCHANTMENTS);
                check(r0Ench != null && r0Ench.getLevel(unbreaking) == 3 && r0Ench.getLevel(mending) == 1,
                    "mortar_keep keeps enchantments");
                checkEq(19, r0.getDamageValue(), "mortar_keep keeps damage");
                checkEq(mortarTag, r0.get(DataComponents.CUSTOM_DATA).copyTag(), "mortar_keep keeps custom_data");
                check(ItemStack.isSameItemSameComponents(mortarIn, r0), "mortar_keep matches input components");

                // Mutating the returned stack must not alias the input stack.
                r0.setDamageValue(42);
                r0.set(DataComponents.CUSTOM_NAME, Component.literal("Changed"));
                checkEq(19, mortarIn.getDamageValue(), "mutating remainder does not alter input damage");
                checkEq("Grandma's Mortar", mortarIn.get(DataComponents.CUSTOM_NAME).getString(),
                    "mutating remainder does not alter input name");

                // Slot 1: overstacked mortar_keep (count 3) still returns count == 1 (no dupe).
                ItemStack r1 = (ItemStack) rems.get(1);
                check(r1 != mortarOverstacked && r1.getItem() == mortarKeep, "overstacked mortar returns copy");
                checkEq(1, r1.getCount(), "overstacked mortar remainder count == 1");
                checkEq(19, r1.getDamageValue(), "overstacked mortar keeps damage");
                checkEq(3, r1.get(DataComponents.ENCHANTMENTS).getLevel(unbreaking),
                    "overstacked mortar keeps Unbreaking III");

                // Slot 2: stackable pestle_keep_implicit (count 5) returns count == 1; ResultSlot math stays 5.
                ItemStack r2 = (ItemStack) rems.get(2);
                check(r2 != pestleIn && r2.getItem() == pestleKeep, "pestle returns distinct copy");
                checkEq(1, r2.getCount(), "stacked pestle remainder count == 1");
                checkEq("Stone Pestle", r2.get(DataComponents.CUSTOM_NAME).getString(), "pestle keeps custom name");
                checkEq(2, r2.get(DataComponents.ENCHANTMENTS).getLevel(unbreaking), "pestle keeps Unbreaking II");
                checkEq(pestleTag, r2.get(DataComponents.CUSTOM_DATA).copyTag(), "pestle keeps custom_data");
                ItemStack remainingInSlot = pestleIn.copy();
                remainingInSlot.shrink(1);
                check(ItemStack.isSameItemSameComponents(remainingInSlot, r2), "pestle merges back cleanly");
                r2.grow(remainingInSlot.getCount());
                checkEq(5, r2.getCount(), "ResultSlot merge keeps exact stack count 5 (no dupe)");

                // Slots 3-8: non-self, default bucket, explicit reusable bucket, vanilla, plain, empty.
                ItemStack r3 = (ItemStack) rems.get(3);
                check(r3.getItem() == Items.BOWL && r3.getCount() == 1 && !r3.has(DataComponents.CUSTOM_NAME),
                    "soup_bowl keeps template Items.BOWL remainder");
                ItemStack r4 = (ItemStack) rems.get(4);
                check(r4.getItem() == Items.BUCKET && r4.getCount() == 1 && !r4.has(DataComponents.CUSTOM_NAME),
                    "fluid_bucket keeps default Items.BUCKET remainder");
                ItemStack r5 = (ItemStack) rems.get(5);
                check(r5.getItem() == reusableBucket && r5.getCount() == 1
                        && "Everfull Pail".equals(r5.get(DataComponents.CUSTOM_NAME).getString()),
                    "reusable_bucket with explicit self craft_remainder keeps components");
                ItemStack r6 = (ItemStack) rems.get(6);
                check(r6.getItem() == Items.BUCKET && r6.getCount() == 1 && !r6.has(DataComponents.CUSTOM_NAME),
                    "vanilla milk bucket returns plain Items.BUCKET");
                check(((ItemStack) rems.get(7)).isEmpty(), "plain ingredient has empty remainder");
                check(((ItemStack) rems.get(8)).isEmpty(), "empty slot has empty remainder");

                // Unflagged self-remainder item keeps returning a fresh template without input components.
                ItemStack plainIn = new ItemStack(mortarPlain);
                plainIn.set(DataComponents.CUSTOM_NAME, Component.literal("Should Reset"));
                plainIn.enchant(unbreaking, 1);
                plainIn.setDamageValue(12);
                ItemStackTemplate plainTmpl = Mc264ItemProps.filterCraftingRemainder(null, mortarPlain);
                check(plainTmpl != null && plainTmpl.item().value() == mortarPlain, "mortar_plain has self template");
                NonNullList<ItemStack> plainOrig = NonNullList.withSize(1, ItemStack.EMPTY);
                plainOrig.set(0, plainTmpl.create());
                NonNullList<ItemStack> plainOut = Mc264ItemProps.filterDefaultCraftingRemainder(
                    plainOrig, CraftingInput.of(1, 1, List.of(plainIn)));
                ItemStack rp = plainOut.get(0);
                check(rp.getItem() == mortarPlain && rp.getCount() == 1
                        && !rp.has(DataComponents.CUSTOM_NAME)
                        && rp.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY).isEmpty()
                        && rp.getDamageValue() == 0,
                    "unflagged mortar_plain still returns a fresh mortar");

                // Empty CraftingInput is a safe no-op.
                NonNullList<ItemStack> emptyOut = Mc264ItemProps.filterDefaultCraftingRemainder(
                    NonNullList.create(), CraftingInput.EMPTY);
                check(emptyOut.isEmpty(), "empty CraftingInput stays empty");
            } finally {
                rt.shutdown();
                try (var walk = Files.walk(tmp)) {
                    for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        }

        private static long useSyncTick = 200L;

        private static final class UseSyncServerLevel extends ServerLevel {
            UseSyncServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public long getGameTime() {
                return useSyncTick;
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return Blocks.STONE.defaultBlockState();
            }
        }

        private static final class UseSyncClientLevel extends ClientLevel {
            UseSyncClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public long getGameTime() {
                return useSyncTick;
            }
        }

        private static final class RecordingSynchronizer implements ContainerSynchronizer {
            int initialCount;
            List<ItemStack> lastItems = List.of();
            ItemStack lastCarried = ItemStack.EMPTY;

            void reset() {
                initialCount = 0;
                lastItems = List.of();
                lastCarried = ItemStack.EMPTY;
            }

            @Override
            public void sendInitialData(
                AbstractContainerMenu menu,
                List<ItemStack> items,
                ItemStack carried,
                int[] dataSlots
            ) {
                initialCount++;
                lastItems = List.copyOf(items);
                lastCarried = carried.copy();
            }

            @Override
            public void sendSlotChange(AbstractContainerMenu menu, int slot, ItemStack stack) {}

            @Override
            public void sendCarriedChange(AbstractContainerMenu menu, ItemStack stack) {}

            @Override
            public void sendDataChange(AbstractContainerMenu menu, int id, int value) {}

            @Override
            public RemoteSlot createSlot() {
                return RemoteSlot.PLACEHOLDER;
            }
        }

        private static <T> T allocUnsafe(Object unsafe, Class<T> type) throws Exception {
            return type.cast(Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, type));
        }

        private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        }

        private static MarrowItem registerTestMarrowItem(
            String id,
            int defId,
            int continuousUseTicks,
            Equippable equippable,
            HostCoreRuntime rt
        ) {
            ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, Identifier.parse(id));
            Item.Properties props = new Item.Properties().setId(key).stacksTo(1);
            if (equippable != null) {
                props.component(DataComponents.EQUIPPABLE, equippable);
            }
            MarrowItem item = Registry.register(
                BuiltInRegistries.ITEM,
                key,
                new MarrowItem(defId, 0, props, rt, true, continuousUseTicks, null)
            );
            DataComponentMap.Builder cm = DataComponentMap.builder()
                .addAll(DataComponents.COMMON_ITEM_COMPONENTS)
                .set(DataComponents.MAX_STACK_SIZE, 1);
            if (equippable != null) {
                cm.set(DataComponents.EQUIPPABLE, equippable);
            }
            BuiltInRegistries.ITEM.getOrThrow(key).bindComponents(cm.build());
            return item;
        }

        private static void initTestPlayerBase(
            Player player,
            Level level,
            MarrowEntity dataSource,
            EntityEquipment eq,
            Inventory inv,
            InventoryMenu menu
        ) throws Exception {
            setField(player, Entity.class, "id", 77);
            setField(player, Entity.class, "type", EntityTypes.PLAYER);
            setField(player, Entity.class, "level", level);
            setField(player, Entity.class, "blockPosition", new BlockPos(0, 64, 0));
            setField(player, Entity.class, "entityData", dataSource.getEntityData());
            setField(player, Entity.class, "firstTick", true);
            setField(player, LivingEntity.class, "equipment", eq);
            setField(player, LivingEntity.class, "useItem", ItemStack.EMPTY);
            setField(player, Player.class, "inventory", inv);
            setField(player, Player.class, "cooldowns", new ItemCooldowns());
            setField(player, Player.class, "abilities", new Abilities());
            setField(player, Player.class, "inventoryMenu", menu);
            setField(player, Player.class, "containerMenu", menu);
        }

        private static void testMarrowItemHandledUseSyncsInventory() throws Exception {
            unfreezeRegistry(BuiltInRegistries.ITEM);

            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            NativeBackend real = NativeBackend.create();
            int[] dispatches = new int[1];
            int[] hookResult = { HostAbi.OUT_CANCEL_EVENT };
            Runnable[] onDispatch = new Runnable[1];
            NativeBackend mod = (NativeBackend) Proxy.newProxyInstance(
                Mc264ItemComponentsTest.class.getClassLoader(),
                new Class<?>[] { NativeBackend.class },
                (p, m, a) -> {
                    if (m.getName().equals("isBound")) {
                        return true;
                    }
                    if (m.getName().equals("dispatch")) {
                        if ((Long) a[1] != HostAbi.HOOK_ITEM_ACTION) {
                            return 0;
                        }
                        dispatches[0]++;
                        if (onDispatch[0] != null) {
                            onDispatch[0].run();
                        }
                        return hookResult[0];
                    }
                    try {
                        return m.invoke(real, a);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            );

            Path tmp = Files.createTempDirectory("marrow-mc264-item-use-sync-");
            HostCoreRuntime rt = new HostCoreRuntime(mod, tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                setField(rt, HostCoreRuntime.class, "initialized", true);
                setField(rt, HostCoreRuntime.class, "activeHooksMask", HostAbi.HOOK_ITEM_ACTION);
                Field hf = HostCoreRuntime.class.getDeclaredField("hostFrame");
                hf.setAccessible(true);
                ((OffHeapRegion) hf.get(rt)).putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_ACTION);

                Equippable swappableChest = Equippable.builder(EquipmentSlot.CHEST).build();
                Equippable unswappableChest = Equippable.builder(EquipmentSlot.CHEST).setSwappable(false).build();
                MarrowItem jetpack = registerTestMarrowItem("marrowtest:swappable_jetpack", 100, 0, swappableChest, rt);
                MarrowItem unswappable = registerTestMarrowItem("marrowtest:unswappable_pack", 101, 0, unswappableChest, rt);
                MarrowItem explicitJetpack = registerTestMarrowItem("marrowtest:explicit_jetpack", 102, 20, swappableChest, rt);
                explicitJetpack.setCombatFlags(false, true);
                MarrowItem wand = registerTestMarrowItem("marrowtest:plain_wand", 103, 0, null, rt);

                check(jetpack.components().get(DataComponents.EQUIPPABLE).swappable(), "jetpack is swappable");
                check(!unswappable.components().get(DataComponents.EQUIPPABLE).swappable(), "unswappable pack has swappable=false");

                UseSyncServerLevel serverLevel = allocUnsafe(unsafe, UseSyncServerLevel.class);
                setField(serverLevel, Level.class, "isClientSide", false);
                setField(serverLevel, Level.class, "random", RandomSource.create(1L));
                setField(serverLevel, Level.class, "dimension", Level.OVERWORLD);

                UseSyncClientLevel clientLevel = allocUnsafe(unsafe, UseSyncClientLevel.class);
                setField(clientLevel, Level.class, "isClientSide", true);
                setField(clientLevel, Level.class, "random", RandomSource.create(2L));
                setField(clientLevel, Level.class, "dimension", Level.OVERWORLD);

                MarrowEntity serverData = new MarrowEntity(EntityTypes.PIG, clientLevel, 98, 0L, List.of(), false);
                MarrowEntity clientData = new MarrowEntity(EntityTypes.PIG, clientLevel, 99, 0L, List.of(), false);

                ServerPlayer serverPlayer = allocUnsafe(unsafe, ServerPlayer.class);
                EntityEquipment serverEq = new PlayerEquipment(serverPlayer);
                Inventory serverInv = new Inventory(serverPlayer, serverEq);
                serverInv.setSelectedSlot(0);
                InventoryMenu serverMenu = new InventoryMenu(serverInv, false, serverPlayer);
                initTestPlayerBase(serverPlayer, serverLevel, serverData, serverEq, serverInv, serverMenu);
                ServerPlayerGameMode gameMode = new ServerPlayerGameMode(serverPlayer);
                setField(serverPlayer, ServerPlayer.class, "gameMode", gameMode);
                RecordingSynchronizer serverSync = new RecordingSynchronizer();
                serverMenu.setSynchronizer(serverSync);
                serverSync.reset();

                LocalPlayer clientPlayer = allocUnsafe(unsafe, LocalPlayer.class);
                EntityEquipment clientEq = new PlayerEquipment(clientPlayer);
                Inventory clientInv = new Inventory(clientPlayer, clientEq);
                clientInv.setSelectedSlot(0);
                InventoryMenu clientMenu = new InventoryMenu(clientInv, true, clientPlayer);
                initTestPlayerBase(clientPlayer, clientLevel, clientData, clientEq, clientInv, clientMenu);
                setField(clientPlayer, AbstractClientPlayer.class, "playerInfo", allocUnsafe(unsafe, PlayerInfo.class));
                clientPlayer.input = new ClientInput();
                RecordingSynchronizer clientSync = new RecordingSynchronizer();
                clientMenu.setSynchronizer(clientSync);
                clientSync.reset();

                int chestMenuSlot = InventoryMenu.ARMOR_SLOT_START + 1;
                int hotbar0MenuSlot = InventoryMenu.USE_ROW_SLOT_START;

                // 1. #778: client predicts Equippable swap; server handles HOOK_ITEM_ACTION without
                // changing the held stack (where ServerPlayerGameMode.useItem returns early without
                // calling sendAllDataToRemote), so MarrowItem.use must resync inventoryMenu.
                useSyncTick = 200L;
                clientEq.set(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                clientInv.setItem(0, new ItemStack(jetpack));
                InteractionResult clientPred = jetpack.use(clientLevel, clientPlayer, InteractionHand.MAIN_HAND);
                check(clientPred instanceof InteractionResult.Success, "client predicts swappable jetpack equip");
                if (clientPred instanceof InteractionResult.Success s && s.heldItemTransformedTo() != null) {
                    clientPlayer.setItemInHand(InteractionHand.MAIN_HAND, s.heldItemTransformedTo());
                }
                check(clientPlayer.getItemBySlot(EquipmentSlot.CHEST).is(jetpack),
                    "client predicted swap overwrites armor.chest with jetpack");
                checkEq(0, dispatches[0], "client use does not dispatch HOOK_ITEM_ACTION");
                checkEq(0, clientSync.initialCount, "client use does not call sendAllDataToRemote");

                serverEq.set(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                ItemStack serverJetpack = new ItemStack(jetpack);
                serverInv.setItem(0, serverJetpack);
                hookResult[0] = HostAbi.OUT_CANCEL_EVENT;
                onDispatch[0] = null;
                InteractionResult serverRes = gameMode.useItem(
                    serverPlayer, serverLevel, serverJetpack, InteractionHand.MAIN_HAND);
                check(serverRes instanceof InteractionResult.Success s
                        && s.swingSource() == InteractionResult.SwingSource.SERVER_ONLY
                        && s.heldItemTransformedTo() == serverJetpack,
                    "handled jetpack gameMode.useItem returns SERVER_ONLY success (got " + serverRes + ")");
                checkEq(1, dispatches[0], "server use dispatches HOOK_ITEM_ACTION once");
                checkEq(1, serverSync.initialCount,
                    "handled MarrowItem.use calls inventoryMenu.sendAllDataToRemote even when stack is unchanged");
                check(serverPlayer.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                    "server keeps iron_chestplate in armor.chest");
                check(serverSync.lastItems.get(chestMenuSlot).is(Items.IRON_CHESTPLATE),
                    "resynced snapshot carries iron_chestplate in chest slot");
                check(serverSync.lastItems.get(hotbar0MenuSlot).is(jetpack),
                    "resynced snapshot carries jetpack in hotbar slot 0");

                // Replay ClientPacketListener.handleContainerContent (containerId == 0).
                clientMenu.initializeContents(1, serverSync.lastItems, serverSync.lastCarried);
                check(clientPlayer.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                    "client discards predicted swap and restores iron_chestplate");
                check(clientPlayer.getItemInHand(InteractionHand.MAIN_HAND).is(jetpack),
                    "client restores jetpack in main hand");

                // 2. OUT_CANCEL_INTERACT removing jetpack from hotbar slot 0 (e.g. moved to back slot)
                // still syncs the unchanged iron_chestplate and cleared hotbar slot in MarrowItem.use.
                useSyncTick = 210L;
                dispatches[0] = 0;
                serverSync.reset();
                clientEq.set(EquipmentSlot.CHEST, new ItemStack(jetpack));
                clientInv.setItem(0, new ItemStack(Items.IRON_CHESTPLATE));
                // Note: ItemStack.transformAfterSuccessfulInteraction fills heldItemTransformedTo with
                // the original stack reference when use() returns SUCCESS_SERVER, so
                // ServerPlayerGameMode.useItem still takes its early return and skips sendAllDataToRemote.
                hookResult[0] = HostAbi.OUT_CANCEL_INTERACT;
                onDispatch[0] = () -> serverInv.setItem(0, ItemStack.EMPTY);
                InteractionResult moveRes = gameMode.useItem(
                    serverPlayer, serverLevel, serverJetpack, InteractionHand.MAIN_HAND);
                check(moveRes instanceof InteractionResult.Success s
                        && s.swingSource() == InteractionResult.SwingSource.SERVER_ONLY,
                    "OUT_CANCEL_INTERACT returns SERVER_ONLY success (got " + moveRes + ")");
                check(serverInv.getItem(0).isEmpty(), "server hotbar slot 0 stays empty after gameMode.useItem");
                checkEq(1, serverSync.initialCount, "MarrowItem.use syncs after handler empties held slot");
                check(serverSync.lastItems.get(chestMenuSlot).is(Items.IRON_CHESTPLATE),
                    "resynced snapshot keeps iron_chestplate after held slot cleared");
                check(serverSync.lastItems.get(hotbar0MenuSlot).isEmpty(),
                    "resynced snapshot reflects cleared hotbar slot 0");
                clientMenu.initializeContents(2, serverSync.lastItems, serverSync.lastCarried);
                check(clientPlayer.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                    "client restores iron_chestplate after jetpack moved to accessory slot");
                check(clientPlayer.getItemInHand(InteractionHand.MAIN_HAND).isEmpty(),
                    "client clears hotbar slot 0 after jetpack moved to accessory slot");

                // 3. Unhandled HOOK_ITEM_ACTION on unswappable equippable and plain item does not sync.
                useSyncTick = 220L;
                dispatches[0] = 0;
                serverSync.reset();
                onDispatch[0] = null;
                hookResult[0] = 0;
                clientInv.setItem(0, new ItemStack(unswappable));
                checkEq(InteractionResult.PASS,
                    unswappable.use(clientLevel, clientPlayer, InteractionHand.MAIN_HAND),
                    "client unswappable equippable returns PASS without swapping");
                check(clientPlayer.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                    "client unswappable equippable leaves armor.chest intact");

                serverInv.setItem(0, new ItemStack(unswappable));
                checkEq(InteractionResult.PASS,
                    unswappable.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "unhandled unswappable equippable returns PASS");
                checkEq(1, dispatches[0], "unswappable use dispatches HOOK_ITEM_ACTION");
                checkEq(0, serverSync.initialCount, "unhandled unswappable use skips sendAllDataToRemote");

                serverInv.setItem(0, new ItemStack(wand));
                checkEq(InteractionResult.PASS,
                    wand.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "unhandled plain MarrowItem returns PASS");
                checkEq(0, serverSync.initialCount, "unhandled plain MarrowItem skips sendAllDataToRemote");

                // 4. Handled HOOK_ITEM_ACTION on unswappable and plain items also syncs (matching
                // MarrowBlockItem.use and Mc264Adapter.onBeforeUseItem, covering offhand fallthrough).
                useSyncTick = 230L;
                serverSync.reset();
                hookResult[0] = HostAbi.OUT_CANCEL_EVENT;
                serverInv.setItem(0, new ItemStack(unswappable));
                checkEq(InteractionResult.SUCCESS_SERVER,
                    unswappable.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "handled unswappable use returns SUCCESS_SERVER");
                checkEq(1, serverSync.initialCount, "handled unswappable use syncs inventoryMenu");

                useSyncTick = 240L;
                serverSync.reset();
                serverInv.setItem(0, new ItemStack(wand));
                checkEq(InteractionResult.SUCCESS_SERVER,
                    wand.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "handled plain MarrowItem use returns SUCCESS_SERVER");
                checkEq(1, serverSync.initialCount, "handled plain MarrowItem use syncs inventoryMenu");
                check(rt.consumeSuppressedOffhandUseItem(77, useSyncTick),
                    "handled main-hand use suppresses same-tick offhand use");

                // 5. explicitStartUse branch also syncs when handled (both idle and startUsingItem).
                useSyncTick = 250L;
                serverSync.reset();
                serverInv.setItem(0, new ItemStack(explicitJetpack));
                checkEq(InteractionResult.SUCCESS_SERVER,
                    explicitJetpack.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "handled explicitStartUse without startUsingItem returns SUCCESS_SERVER");
                checkEq(1, serverSync.initialCount, "handled explicitStartUse syncs inventoryMenu");

                useSyncTick = 260L;
                serverSync.reset();
                Field lff = LivingEntity.class.getDeclaredField("DATA_LIVING_ENTITY_FLAGS");
                lff.setAccessible(true);
                @SuppressWarnings("unchecked")
                EntityDataAccessor<Byte> livingFlags = (EntityDataAccessor<Byte>) lff.get(null);
                onDispatch[0] = () -> serverPlayer.getEntityData().set(livingFlags, (byte) 1);
                checkEq(InteractionResult.CONSUME,
                    explicitJetpack.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "handled explicitStartUse while using item returns CONSUME");
                checkEq(1, serverSync.initialCount,
                    "handled explicitStartUse while using item syncs inventoryMenu");
                serverPlayer.getEntityData().set(livingFlags, (byte) 0);
                onDispatch[0] = null;

                // 6. MarrowItem.useOn syncs when handled (client useOn returns PASS and falls through
                // to predicted useItem), suppresses same-tick use() without resyncing, and skips when unhandled.
                useSyncTick = 270L;
                dispatches[0] = 0;
                serverSync.reset();
                serverInv.setItem(0, new ItemStack(jetpack));
                UseOnContext useOnCtx = new UseOnContext(
                    serverPlayer,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(new Vec3(0.5, 65.0, 0.5), Direction.UP, new BlockPos(0, 64, 0), false)
                );
                hookResult[0] = HostAbi.OUT_CANCEL_EVENT;
                checkEq(InteractionResult.SUCCESS_SERVER, jetpack.useOn(useOnCtx),
                    "handled MarrowItem.useOn returns SUCCESS_SERVER");
                checkEq(1, dispatches[0], "useOn dispatches HOOK_ITEM_ACTION once");
                checkEq(1, serverSync.initialCount, "handled MarrowItem.useOn syncs inventoryMenu");
                check(serverSync.lastItems.get(chestMenuSlot).is(Items.IRON_CHESTPLATE),
                    "useOn resync snapshot carries iron_chestplate in chest slot");
                checkEq(InteractionResult.PASS,
                    jetpack.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "same-tick use() after handled useOn is suppressed");
                checkEq(1, dispatches[0], "suppressed same-tick use() does not re-dispatch");
                checkEq(1, serverSync.initialCount, "suppressed same-tick use() does not duplicate sync");

                useSyncTick = 280L;
                serverSync.reset();
                hookResult[0] = 0;
                checkEq(InteractionResult.PASS, jetpack.useOn(useOnCtx),
                    "unhandled MarrowItem.useOn returns PASS");
                checkEq(0, serverSync.initialCount, "unhandled MarrowItem.useOn skips sendAllDataToRemote");

                // 7. Null inventoryMenu and non-ServerPlayer guards.
                useSyncTick = 290L;
                hookResult[0] = HostAbi.OUT_CANCEL_EVENT;
                setField(serverPlayer, Player.class, "inventoryMenu", null);
                checkEq(InteractionResult.SUCCESS_SERVER,
                    jetpack.use(serverLevel, serverPlayer, InteractionHand.MAIN_HAND),
                    "handled use tolerates null inventoryMenu");
                useSyncTick = 300L;
                checkEq(InteractionResult.SUCCESS_SERVER, jetpack.useOn(useOnCtx),
                    "handled useOn tolerates null inventoryMenu");
                setField(serverPlayer, Player.class, "inventoryMenu", serverMenu);

                useSyncTick = 310L;
                clientSync.reset();
                clientInv.setItem(0, new ItemStack(jetpack));
                checkEq(InteractionResult.SUCCESS_SERVER,
                    jetpack.use(serverLevel, clientPlayer, InteractionHand.MAIN_HAND),
                    "handled use with non-ServerPlayer returns SUCCESS_SERVER");
                checkEq(0, clientSync.initialCount,
                    "handled use does not call sendAllDataToRemote on non-ServerPlayer");
            } finally {
                rt.shutdown();
            }
        }

        private static void testItemCraftedVanillaAndMarrow() throws Exception {
            unfreezeRegistry(BuiltInRegistries.ITEM);

            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            NativeBackend real = NativeBackend.create();
            List<long[]> events = new java.util.ArrayList<>();
            Runnable[] onDispatch = new Runnable[1];
            NativeBackend mod = (NativeBackend) Proxy.newProxyInstance(
                Mc264ItemComponentsTest.class.getClassLoader(),
                new Class<?>[] { NativeBackend.class },
                (p, m, a) -> {
                    if (m.getName().equals("isBound")) {
                        return true;
                    }
                    if (m.getName().equals("dispatch")) {
                        if ((Long) a[1] != HostAbi.HOOK_ITEM_ACTION) {
                            return 0;
                        }
                        if (onDispatch[0] != null) {
                            onDispatch[0].run();
                        }
                        return 0;
                    }
                    try {
                        return m.invoke(real, a);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            );

            Path tmp = Files.createTempDirectory("marrow-mc264-item-crafted-");
            HostCoreRuntime rt = new HostCoreRuntime(mod, tmp, HostAbi.MC_26_4_1, true, false, true);
            Field activeField = Mc264Adapter.class.getDeclaredField("active");
            activeField.setAccessible(true);
            Object prevActive = activeField.get(null);
            try {
                setField(rt, HostCoreRuntime.class, "initialized", true);
                OffHeapRegion fr = rt.hostFrame();
                Mc264Adapter ad = new Mc264Adapter(rt);
                ad.install();

                // Register stackable MarrowItem, MarrowBlockItem, MarrowArrowItem, and a vanilla-base
                // Item that stamps custom_data inside onCraftedBy (like MapItem.onCraftedPostProcess).
                ResourceKey<Item> miKey = ResourceKey.create(Registries.ITEM, Identifier.parse("marrowtest:craft_torch"));
                MarrowItem marrowTorch = Registry.register(
                    BuiltInRegistries.ITEM, miKey,
                    new MarrowItem(200, 0, new Item.Properties().setId(miKey).stacksTo(64), rt));
                DataComponentMap stack64 = DataComponentMap.builder()
                    .addAll(DataComponents.COMMON_ITEM_COMPONENTS)
                    .set(DataComponents.MAX_STACK_SIZE, 64)
                    .build();
                BuiltInRegistries.ITEM.getOrThrow(miKey).bindComponents(stack64);

                ResourceKey<Item> mbiKey = ResourceKey.create(Registries.ITEM, Identifier.parse("marrowtest:craft_block"));
                MarrowBlockItem marrowBlockItem = Registry.register(
                    BuiltInRegistries.ITEM, mbiKey,
                    new MarrowBlockItem(201, 0, Blocks.STONE, new Item.Properties().setId(mbiKey).stacksTo(64), rt));
                BuiltInRegistries.ITEM.getOrThrow(mbiKey).bindComponents(stack64);

                long arrowHash = Xxh64.hash("marrowtest:craft_arrow");
                ResourceKey<Item> maiKey = ResourceKey.create(Registries.ITEM, Identifier.parse("marrowtest:craft_arrow"));
                MarrowRangedItems.MarrowArrowItem marrowArrow = Registry.register(
                    BuiltInRegistries.ITEM, maiKey,
                    new MarrowRangedItems.MarrowArrowItem(
                        arrowHash, 0L, 0.0f, new Item.Properties().setId(maiKey).stacksTo(64), rt));
                BuiltInRegistries.ITEM.getOrThrow(maiKey).bindComponents(stack64);

                int[] postProcCalls = new int[1];
                boolean[] throwInCraft = new boolean[1];
                ResourceKey<Item> ppKey = ResourceKey.create(Registries.ITEM, Identifier.parse("marrowtest:post_proc"));
                Item postProcItem = Registry.register(
                    BuiltInRegistries.ITEM, ppKey,
                    new Item(new Item.Properties().setId(ppKey).stacksTo(64)) {
                        @Override
                        public void onCraftedBy(ItemStack stack, Player player) {
                            postProcCalls[0]++;
                            CompoundTag tag = new CompoundTag();
                            tag.putInt("stamped", 9);
                            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
                        }
                    });
                BuiltInRegistries.ITEM.getOrThrow(ppKey).bindComponents(stack64);

                ResourceKey<Item> throwKey = ResourceKey.create(Registries.ITEM, Identifier.parse("marrowtest:throw_craft"));
                MarrowItem throwingMarrow = Registry.register(
                    BuiltInRegistries.ITEM, throwKey,
                    new MarrowItem(202, 0, new Item.Properties().setId(throwKey).stacksTo(64), rt) {
                        @Override
                        public void onCraftedBy(ItemStack stack, Player player) {
                            if (throwInCraft[0]) {
                                throw new IllegalStateException("onCraftedBy boom");
                            }
                            super.onCraftedBy(stack, player);
                        }
                    });
                BuiltInRegistries.ITEM.getOrThrow(throwKey).bindComponents(stack64);

                // 1. Classification checks.
                check(!Mc264WorldOps.isMarrowCraftedItem(Items.TORCH), "i999: torch is vanilla");
                check(!Mc264WorldOps.isMarrowCraftedItem(Items.AIR), "i999: air is vanilla");
                check(!Mc264WorldOps.isMarrowCraftedItem(Items.OAK_BOAT), "i999: boat is vanilla-class");
                check(!Mc264WorldOps.isMarrowCraftedItem(Items.OAK_SIGN), "i999: sign is vanilla-class");
                check(!Mc264WorldOps.isMarrowCraftedItem(Items.FILLED_MAP), "i999: map is vanilla");
                check(Mc264WorldOps.isMarrowCraftedItem(marrowTorch), "i999: MarrowItem classified");
                check(Mc264WorldOps.isMarrowCraftedItem(marrowBlockItem), "i999: MarrowBlockItem classified");
                check(Mc264WorldOps.isMarrowCraftedItem(marrowArrow), "i999: MarrowArrowItem classified");
                checkEq(0L, Mc264WorldOps.marrowItemHash(Items.TORCH), "i999: torch marrowItemHash 0");
                checkEq(arrowHash, Mc264WorldOps.marrowItemHash(marrowArrow), "i999: arrow marrowItemHash");

                UseSyncServerLevel serverLevel = allocUnsafe(unsafe, UseSyncServerLevel.class);
                setField(serverLevel, Level.class, "isClientSide", false);
                setField(serverLevel, Level.class, "random", RandomSource.create(11L));
                setField(serverLevel, Level.class, "dimension", Level.OVERWORLD);

                UseSyncClientLevel clientLevel = allocUnsafe(unsafe, UseSyncClientLevel.class);
                setField(clientLevel, Level.class, "isClientSide", true);
                setField(clientLevel, Level.class, "random", RandomSource.create(12L));
                setField(clientLevel, Level.class, "dimension", Level.OVERWORLD);

                MarrowEntity serverData = new MarrowEntity(EntityTypes.PIG, clientLevel, 198, 0L, List.of(), false);
                MarrowEntity clientData = new MarrowEntity(EntityTypes.PIG, clientLevel, 199, 0L, List.of(), false);

                ServerPlayer serverPlayer = allocUnsafe(unsafe, ServerPlayer.class);
                EntityEquipment serverEq = new PlayerEquipment(serverPlayer);
                Inventory serverInv = new Inventory(serverPlayer, serverEq);
                InventoryMenu serverMenu = new InventoryMenu(serverInv, false, serverPlayer);
                initTestPlayerBase(serverPlayer, serverLevel, serverData, serverEq, serverInv, serverMenu);
                setField(serverPlayer, ServerPlayer.class, "gameMode", new ServerPlayerGameMode(serverPlayer));

                LocalPlayer clientPlayer = allocUnsafe(unsafe, LocalPlayer.class);
                EntityEquipment clientEq = new PlayerEquipment(clientPlayer);
                Inventory clientInv = new Inventory(clientPlayer, clientEq);
                InventoryMenu clientMenu = new InventoryMenu(clientInv, true, clientPlayer);
                initTestPlayerBase(clientPlayer, clientLevel, clientData, clientEq, clientInv, clientMenu);
                setField(clientPlayer, AbstractClientPlayer.class, "playerInfo", allocUnsafe(unsafe, PlayerInfo.class));
                clientPlayer.input = new ClientInput();

                int[] trySetMetaId = { -2 };
                int[] lastSetMetaOk = { -1 };
                boolean[] throwInDispatch = { false };
                onDispatch[0] = () -> {
                    events.add(new long[] {
                        fr.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR),
                        fr.getLong(HostAbi.HF_COMBAT_LOOT_HASH),
                        fr.getInt(HostAbi.HF_HELD_STACK + 8L),
                        fr.getInt(HostAbi.HF_TARGET_BLOCK_ID),
                        fr.getInt(HostAbi.HF_HELD_STACK + 12L),
                        fr.getInt(HostAbi.HF_INTERACT_FLAGS),
                    });
                    if (trySetMetaId[0] != -2) {
                        byte[] out = new byte[1];
                        int rc = Mc264WorldOps.handleSyncCall(
                            null, ad, com.marrow.hostcore.PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META,
                            i32(trySetMetaId[0]), 4, out, 1);
                        checkEq(1, rc, "i999: set_meta rc");
                        lastSetMetaOk[0] = out[0];
                    }
                    if (throwInDispatch[0]) {
                        throw new IllegalStateException("dispatch boom");
                    }
                };

                // Intern a valid CUSTOM_DATA patch for set_meta and meta_id checks.
                ItemStack patchProto = new ItemStack(Items.TORCH, 1);
                CompoundTag patchTag = new CompoundTag();
                patchTag.putString("quest", "marked");
                patchProto.set(DataComponents.CUSTOM_DATA, CustomData.of(patchTag));
                int patchMetaId = ad.internItemStackMeta(patchProto);
                check(patchMetaId != ComponentInternBridge.META_ID_EMPTY
                    && patchMetaId != ComponentInternBridge.META_ID_INVALID,
                    "i999: interned CUSTOM_DATA meta_id valid");

                // 2. Unsubscribed HOOK_ITEM_ACTION: still calls item.onCraftedBy, zero dispatches.
                fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                rt.syncHooksMask();
                Mc264WorldOps.onItemStackCraftedBy(Items.TORCH, new ItemStack(Items.TORCH, 4), serverPlayer, 4);
                Mc264WorldOps.onItemStackCraftedBy(marrowTorch, new ItemStack(marrowTorch, 4), serverPlayer, 4);
                Mc264WorldOps.onItemStackCraftedBy(postProcItem, new ItemStack(postProcItem, 1), serverPlayer, 1);
                checkEq(1, postProcCalls[0], "i999: unsubscribed still calls Item.onCraftedBy");
                checkEq(0, events.size(), "i999: unsubscribed produces 0 dispatches");

                // 3. Subscribe HOOK_ITEM_ACTION; client LocalPlayer still skipped.
                fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_ACTION);
                rt.syncHooksMask();
                Mc264WorldOps.onItemStackCraftedBy(Items.TORCH, new ItemStack(Items.TORCH, 4), clientPlayer, 4);
                Mc264WorldOps.onItemStackCraftedBy(marrowTorch, new ItemStack(marrowTorch, 4), clientPlayer, 4);
                checkEq(0, events.size(), "i999: client player produces 0 dispatches");

                // 4. Vanilla 4x4=16 torches; item_crafted_set_meta refused for vanilla items.
                long torchHash = Xxh64.hash("minecraft:torch");
                trySetMetaId[0] = patchMetaId;
                ItemStack vanillaTorch = new ItemStack(Items.TORCH, 4);
                for (int i = 0; i < 4; i++) {
                    lastSetMetaOk[0] = -1;
                    Mc264WorldOps.onItemStackCraftedBy(Items.TORCH, vanillaTorch, serverPlayer, 4);
                    checkEq(0, lastSetMetaOk[0], "i999: vanilla rejects item_crafted_set_meta(patch)");
                }
                check(vanillaTorch.getComponentsPatch().isEmpty(), "i999: vanilla stack untouched");
                checkEq(4, events.size(), "i999: 4 vanilla torch events");
                long sum = 0L;
                for (long[] ev : events) {
                    checkEq(77L, ev[0], "i999: vanilla actor 77");
                    checkEq(torchHash, ev[1], "i999: vanilla torch hash");
                    checkEq(4L, ev[2], "i999: vanilla HF_HELD_STACK count 4");
                    checkEq(4L, ev[3], "i999: vanilla block_state_id count 4");
                    checkEq(0L, ev[4], "i999: bare vanilla meta_id 0");
                    checkEq((long) HostCoreRuntime.EV_FLAG_ITEM_CRAFTED, ev[5], "i999: vanilla flag");
                    sum += ev[3];
                }
                checkEq(16L, sum, "i999: 4x4 == 16 torches");

                // Vanilla also rejects META_ID_EMPTY set_meta.
                events.clear();
                trySetMetaId[0] = ComponentInternBridge.META_ID_EMPTY;
                lastSetMetaOk[0] = -1;
                Mc264WorldOps.onItemStackCraftedBy(Items.TORCH, vanillaTorch, serverPlayer, 4);
                checkEq(0, lastSetMetaOk[0], "i999: vanilla rejects item_crafted_set_meta(EMPTY)");
                trySetMetaId[0] = -2;

                // 5. Vanilla onCraftedBy post-processing runs before meta_id is interned.
                events.clear();
                ItemStack ppStack = new ItemStack(postProcItem, 2);
                Mc264WorldOps.onItemStackCraftedBy(postProcItem, ppStack, serverPlayer, 2);
                checkEq(1, events.size(), "i999: post-proc item dispatched once");
                int expectedPpMeta = ad.internItemStackMeta(ppStack);
                check(expectedPpMeta != 0, "i999: post-proc stamped non-empty meta");
                checkEq((long) expectedPpMeta, events.get(0)[4], "i999: meta_id reflects post-processed stack");
                checkEq(2L, events.get(0)[3], "i999: post-proc count 2");

                // 6. Vanilla partial furnace shift-click (copy=10, amount=6) + onTake (rem=4, amount=0) + neg.
                events.clear();
                Mc264WorldOps.onItemStackCraftedBy(Items.IRON_INGOT, new ItemStack(Items.IRON_INGOT, 10), serverPlayer, 6);
                Mc264WorldOps.onItemStackCraftedBy(Items.IRON_INGOT, new ItemStack(Items.IRON_INGOT, 4), serverPlayer, 0);
                Mc264WorldOps.onItemStackCraftedBy(Items.IRON_INGOT, new ItemStack(Items.IRON_INGOT, 4), serverPlayer, -1);
                checkEq(1, events.size(), "i999: vanilla partial shift-click fires once");
                checkEq(6L, events.get(0)[2], "i999: vanilla partial count uses amount 6, not stack 10");
                checkEq(6L, events.get(0)[3], "i999: vanilla partial block_state_id 6");

                // 7. MarrowItem normal craft: fires ONCE (no double-fire) and item_crafted_set_meta patches stack.
                events.clear();
                trySetMetaId[0] = patchMetaId;
                lastSetMetaOk[0] = -1;
                ItemStack mtStack = new ItemStack(marrowTorch, 4);
                Mc264WorldOps.onItemStackCraftedBy(marrowTorch, mtStack, serverPlayer, 4);
                checkEq(1, events.size(), "i999: MarrowItem normal craft fires once");
                checkEq(Xxh64.hash("marrowtest:craft_torch"), events.get(0)[1], "i999: MarrowItem hash");
                checkEq(4L, events.get(0)[3], "i999: MarrowItem count 4");
                checkEq(1, lastSetMetaOk[0], "i999: MarrowItem accepts item_crafted_set_meta");
                check(mtStack.has(DataComponents.CUSTOM_DATA), "i999: MarrowItem stack patched in place");
                trySetMetaId[0] = -2;
                byte[] afterOut = { 1 };
                Mc264WorldOps.handleSyncCall(
                    null, ad, com.marrow.hostcore.PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META, i32(0), 4, afterOut, 1);
                checkEq(0, (int) afterOut[0], "i999: ACTIVE_CRAFT cleared after return");

                // 8. MarrowItem partial furnace shift-click (copy=10, amount=6) + onTake (rem=4, amount=0).
                events.clear();
                Mc264WorldOps.onItemStackCraftedBy(marrowTorch, new ItemStack(marrowTorch, 10), serverPlayer, 6);
                Mc264WorldOps.onItemStackCraftedBy(marrowTorch, new ItemStack(marrowTorch, 4), serverPlayer, 0);
                checkEq(1, events.size(), "i999: MarrowItem partial shift-click fires once");
                checkEq(6L, events.get(0)[3], "i999: MarrowItem partial count 6, not 10");

                // 9. CraftingMenu.quickMoveStack sequence: MarrowItem fires once (pre-move, patched),
                //    vanilla torch fires once (post-move via onQuickCraft).
                net.minecraft.world.SimpleContainer dummyCont = new net.minecraft.world.SimpleContainer(1);
                boolean[] throwInSlot = { false };
                net.minecraft.world.inventory.Slot probeSlot =
                    new net.minecraft.world.inventory.Slot(dummyCont, 0, 0, 0, net.minecraft.world.inventory.Slot.Section.RESULT) {
                        @Override
                        protected void onQuickCraft(ItemStack original, int diff) {
                            if (throwInSlot[0]) {
                                throw new IllegalStateException("slot boom");
                            }
                            Mc264WorldOps.onItemStackCraftedBy(original.getItem(), original, serverPlayer, diff);
                        }
                    };
                events.clear();
                trySetMetaId[0] = patchMetaId;
                ItemStack liveMarrow = new ItemStack(marrowTorch, 4);
                ItemStack copyMarrow = liveMarrow.copy();
                marrowTorch.onCraftedBy(liveMarrow, serverPlayer); // CraftingMenu line 55 (pre-move)
                check(liveMarrow.has(DataComponents.CUSTOM_DATA), "i999: pre-move live MarrowItem patched");
                liveMarrow.setCount(0); // moved into inventory
                Mc264WorldOps.onCraftingMenuQuickCraft(probeSlot, liveMarrow, copyMarrow); // line 81
                checkEq(1, events.size(), "i999: MarrowItem 3x3 shift-click fires once, not twice");
                checkEq(4L, events.get(0)[3], "i999: MarrowItem 3x3 shift-click count 4");
                check(!Mc264WorldOps.isMarrowCraftDispatchSuppressed(), "i999: suppression cleared after quickCraft");
                trySetMetaId[0] = -2;

                events.clear();
                ItemStack liveVanilla = new ItemStack(Items.TORCH, 4);
                ItemStack copyVanilla = liveVanilla.copy();
                Items.TORCH.onCraftedBy(liveVanilla, serverPlayer); // line 55 (no dispatch for vanilla)
                liveVanilla.setCount(0);
                Mc264WorldOps.onCraftingMenuQuickCraft(probeSlot, liveVanilla, copyVanilla); // line 81
                checkEq(1, events.size(), "i999: vanilla 3x3 shift-click fires once");
                checkEq(4L, events.get(0)[3], "i999: vanilla 3x3 shift-click count 4");

                // 10. MarrowBlockItem and MarrowArrowItem each fire once (no double-fire).
                events.clear();
                Mc264WorldOps.onItemStackCraftedBy(marrowBlockItem, new ItemStack(marrowBlockItem, 2), serverPlayer, 2);
                Mc264WorldOps.onItemStackCraftedBy(marrowArrow, new ItemStack(marrowArrow, 4), serverPlayer, 4);
                checkEq(2, events.size(), "i999: MarrowBlockItem + MarrowArrowItem each fire once");
                checkEq(Xxh64.hash("marrowtest:craft_block"), events.get(0)[1], "i999: MarrowBlockItem hash");
                checkEq(2L, events.get(0)[3], "i999: MarrowBlockItem count");
                checkEq(arrowHash, events.get(1)[1], "i999: MarrowArrowItem hash");
                checkEq(4L, events.get(1)[3], "i999: MarrowArrowItem count");

                // 11. ThreadLocal cleanup on exceptions (onCraftedBy, onQuickCraft, dispatch).
                throwInCraft[0] = true;
                try {
                    Mc264WorldOps.onItemStackCraftedBy(throwingMarrow, new ItemStack(throwingMarrow, 1), serverPlayer, 1);
                    check(false, "i999: expected onCraftedBy throw");
                } catch (IllegalStateException expected) {
                    check(!Mc264WorldOps.isMarrowCraftDispatchSuppressed(), "i999: suppression cleared on item throw");
                } finally {
                    throwInCraft[0] = false;
                }

                throwInSlot[0] = true;
                try {
                    Mc264WorldOps.onCraftingMenuQuickCraft(
                        probeSlot, ItemStack.EMPTY, new ItemStack(marrowTorch, 4));
                    check(false, "i999: expected slot throw");
                } catch (IllegalStateException expected) {
                    check(!Mc264WorldOps.isMarrowCraftDispatchSuppressed(), "i999: suppression cleared on slot throw");
                } finally {
                    throwInSlot[0] = false;
                }

                throwInDispatch[0] = true;
                try {
                    Mc264WorldOps.onItemStackCraftedBy(marrowTorch, new ItemStack(marrowTorch, 1), serverPlayer, 1);
                    check(false, "i999: expected dispatch throw");
                } catch (IllegalStateException expected) {
                    afterOut[0] = 1;
                    Mc264WorldOps.handleSyncCall(
                        null, ad, com.marrow.hostcore.PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META, i32(0), 4, afterOut, 1);
                    checkEq(0, (int) afterOut[0], "i999: ACTIVE_CRAFT cleared on dispatch throw");
                } finally {
                    throwInDispatch[0] = false;
                }
            } finally {
                activeField.set(null, prevActive);
                rt.shutdown();
            }
        }

        private static byte[] i32(int v) {
            return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
        }

        private static byte[] itemKey(Item item, int metaId) {
            return ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(hashOf(item)).putInt(metaId).array();
        }

        private static final class RecProps extends Item.Properties {
            final DataComponentMap.Builder immediate = DataComponentMap.builder();
            final Map<DataComponentType<?>, DataComponentInitializers.SingleComponentInitializer<?>> delayed = new HashMap<>();
            String descOverride;

            @Override
            public <T> Item.Properties component(DataComponentType<T> type, T value) {
                immediate.set(type, value);
                return super.component(type, value);
            }

            @Override
            public <T> Item.Properties delayedComponent(
                DataComponentType<T> type,
                DataComponentInitializers.SingleComponentInitializer<T> init
            ) {
                delayed.put(type, init);
                return super.delayedComponent(type, init);
            }

            @Override
            public Item.Properties overrideDescription(String key) {
                this.descOverride = key;
                return super.overrideDescription(key);
            }

            @SuppressWarnings("unchecked")
            <T> T resolve(DataComponentType<T> type, HolderLookup.Provider regs) {
                DataComponentInitializers.SingleComponentInitializer<T> init =
                    (DataComponentInitializers.SingleComponentInitializer<T>) delayed.get(type);
                return init != null ? init.create(regs) : null;
            }
        }
    }
}
