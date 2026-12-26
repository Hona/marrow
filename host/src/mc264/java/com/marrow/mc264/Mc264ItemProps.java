package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.references.BlockItemIds;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.component.Consumables;
import net.minecraft.world.item.component.CookingFuel;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.component.UseRemainder;
import net.minecraft.world.item.component.Weapon;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.enchantment.Repairable;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.providers.number.floats.ContextFloatProviders;
import net.minecraft.world.level.storage.loot.providers.number.floats.ResolvableFloat;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders;
import net.minecraft.world.level.storage.loot.providers.number.ints.ResolvableInt;

/**
 * Direct-typed, server-safe builder translating {@link ItemDef88} and optional trailing
 * {@link ItemExtras} ({@code MITX} v1) records into Minecraft {@code 26.4.1}
 * {@link Item.Properties} data components.
 *
 * <p>Tag- and registry-dependent components ({@link DataComponents#TOOL},
 * {@link DataComponents#REPAIRABLE}, {@link DataComponents#USE_REMAINDER},
 * {@link DataComponents#CONSUMABLE} with effects, {@link DataComponents#SUSPICIOUS_STEW_EFFECTS},
 * and {@link DataComponents#EQUIPPABLE} with custom sounds) are attached through
 * {@link Item.Properties#delayedComponent} so lookups execute after all mod entries and tags bind,
 * never throwing during {@code onBeforeRegistryFreeze}.
 */
public final class Mc264ItemProps {
    /** Vanilla player base {@code minecraft:attack_damage} attribute value. */
    static final double PLAYER_BASE_ATTACK_DAMAGE = 1.0d;
    private static final float SWORD_COBWEB_SPEED = 15.0f;

    private record PendingCraftRemainder(Item item, String ownerId, Identifier remainderId) {}
    private static final java.util.List<PendingCraftRemainder> PENDING_CRAFT_REMAINDERS =
        new java.util.ArrayList<>();
    private static final java.util.concurrent.ConcurrentHashMap<Item, net.minecraft.world.item.ItemStackTemplate>
        RESOLVED_CRAFT_REMAINDERS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean hasResolvedCraftRemainders;
    private static final java.util.Set<Item> KEEP_CRAFT_REMAINDER_ITEMS =
        java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile boolean hasKeepCraftRemainderItems;

    private Mc264ItemProps() {
    }

    /**
     * {@code tailFilterReturn} on {@code Item.getCraftingRemainder()} resolving self- and
     * forward-referencing {@code MITX.craft_remainder} entries with zero reflection.
     */
    public static net.minecraft.world.item.ItemStackTemplate filterCraftingRemainder(
        net.minecraft.world.item.ItemStackTemplate orig,
        Item self
    ) {
        if (orig != null || !hasResolvedCraftRemainders || self == null) {
            return orig;
        }
        return RESOLVED_CRAFT_REMAINDERS.get(self);
    }

    /**
     * Returns {@code true} when {@code item} was registered with
     * {@link ItemExtras#FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS} and a self (or empty) crafting remainder.
     */
    static boolean keepsCraftRemainderComponents(Item item) {
        return hasKeepCraftRemainderItems && item != null && KEEP_CRAFT_REMAINDER_ITEMS.contains(item);
    }

    /**
     * {@code tailFilterReturn} on {@code CraftingRecipe.defaultCraftingReminder(CraftingInput)}
     * returning {@code copyWithCount(1)} of the input stack (keeping its data components without
     * duplicating stacked inputs) for items with
     * {@link ItemExtras#FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS}.
     */
    public static NonNullList<ItemStack> filterDefaultCraftingRemainder(
        NonNullList<ItemStack> orig,
        CraftingInput input
    ) {
        if (!hasKeepCraftRemainderItems || orig == null || input == null) {
            return orig;
        }
        int n = Math.min(orig.size(), input.size());
        for (int i = 0; i < n; i++) {
            ItemStack in = input.getItem(i);
            if (in != null && !in.isEmpty() && KEEP_CRAFT_REMAINDER_ITEMS.contains(in.getItem())) {
                orig.set(i, in.copyWithCount(1));
            }
        }
        return orig;
    }

    /** Resolves any queued self- or forward-referencing {@code MITX.craft_remainder} entries. */
    static void resolveDeferredCraftRemainders(HostDiagRing diag) {
        java.util.List<PendingCraftRemainder> batch;
        synchronized (PENDING_CRAFT_REMAINDERS) {
            if (PENDING_CRAFT_REMAINDERS.isEmpty()) return;
            batch = new java.util.ArrayList<>(PENDING_CRAFT_REMAINDERS);
            PENDING_CRAFT_REMAINDERS.clear();
        }
        for (PendingCraftRemainder p : batch) {
            if (BuiltInRegistries.ITEM.containsKey(p.remainderId())) {
                Item rem = BuiltInRegistries.ITEM.getValue(p.remainderId());
                if (rem != null && rem != Items.AIR) {
                    RESOLVED_CRAFT_REMAINDERS.put(p.item(), new net.minecraft.world.item.ItemStackTemplate(rem));
                    hasResolvedCraftRemainders = true;
                }
            } else if (diag != null) {
                diag.warn("MITX_CRAFT_REMAINDER",
                    "Item " + p.ownerId() + " references unknown craft_remainder " + p.remainderId());
            }
        }
    }

    static final class DoubleHighMarrowBlockItem extends MarrowBlockItem {
        DoubleHighMarrowBlockItem(
            int defId,
            int itemFlags,
            Block block,
            Item.Properties properties,
            HostCoreRuntime runtime,
            boolean canNestInContainers,
            int continuousUseTicks,
            ItemUseAnimation useAnimOverride,
            ItemDisplay.BarDef barDef
        ) {
            super(defId, itemFlags, block, properties, runtime, canNestInContainers, continuousUseTicks, useAnimOverride, barDef);
        }

        @Override
        protected boolean placeBlock(BlockPlaceContext ctx, BlockState state) {
            Level level = ctx.getLevel();
            BlockPos above = ctx.getClickedPos().above();
            BlockState upper = level.isWaterAt(above) ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
            level.setBlock(above, upper, 27);
            return super.placeBlock(ctx, state);
        }
    }

    /**
     * Applies the description-key policy for a {@link net.minecraft.world.item.BlockItem} paired
     * with {@code paired}. In Minecraft 26.4.1, {@code BlockItem} does not override
     * {@code getDescriptionId()} and {@code useBlockDescriptionPrefix()} derives
     * {@code block.<item_ns>.<item_path>} from the item ID rather than reading the block. When
     * {@code ex.descKey} is empty and {@link ItemExtras#FLAG_USE_ITEM_DESC_PREFIX} is clear, a
     * primary paired item inherits {@code paired}'s explicit {@code BlockExtras.desc_key} if set.
     */
    static Item.Properties applyBlockItemDescription(
        Item.Properties props,
        Block paired,
        ItemExtras ex,
        String itemId
    ) {
        if (ex != null && !ex.descKey.isEmpty()) {
            return props;
        }
        if (ex != null && ex.hasFlag(ItemExtras.FLAG_USE_ITEM_DESC_PREFIX)) {
            return props.useItemDescriptionPrefix();
        }
        boolean isPrimary = ex == null || ex.blockId.isEmpty() || ex.blockId.equals(itemId);
        if (isPrimary && paired != null) {
            String blockDesc = Mc264CraftBlockOps.blockDescKey(paired);
            if (!blockDesc.isEmpty()) {
                return props.overrideDescription(blockDesc);
            }
        }
        return props.useBlockDescriptionPrefix();
    }

    /**
     * Returns {@code true} when {@code candidate} may be implicitly paired with an item sharing
     * its registry ID. {@link LiquidBlock} instances (including {@link Mc264Fluids.MarrowLiquidBlock})
     * are excluded so a standalone item sharing an ID with a fluid stays a plain item instead of
     * becoming a {@link MarrowBlockItem} that places liquid. Explicit {@code MITX.block_id} pairing
     * is unaffected.
     */
    static boolean canImplicitlyPairBlock(Block candidate) {
        return candidate != null && !(candidate instanceof LiquidBlock);
    }

    /** Resolves the paired {@link Block} for {@code it} (including {@code MITX.block_id}) and registers the item. */
    static Item registerModItem(
        ItemDef88 it,
        Identifier parsed,
        java.util.Map<String, Block> byId,
        java.util.Map<Integer, Block> byDefId,
        com.marrow.hostcore.HostCoreRuntime runtime
    ) {
        ItemExtras ex = it.extras != null ? it.extras : ItemExtras.NONE;
        Item.Properties props = buildItemProperties(it, runtime.itemMeta(it.defId), runtime.diagnostics(), runtime);
        Block paired = null;
        if (!ex.blockId.isEmpty()) {
            paired = byId.get(ex.blockId);
            if (paired == null) {
                Identifier bid = Identifier.tryParse(ex.blockId);
                if (bid != null && BuiltInRegistries.BLOCK.containsKey(bid)) {
                    paired = BuiltInRegistries.BLOCK.getValue(bid);
                }
            }
            if (paired == null) {
                runtime.diagnostics().warn("MITX_BLOCK_ID", "Item " + it.id + " references unknown block_id " + ex.blockId);
            }
        }
        if (paired == null) {
            Block cand = byId.get(it.id);
            if (canImplicitlyPairBlock(cand)) {
                paired = cand;
            }
        }
        if (paired == null && it.category == ItemDef88.ITEM_BLOCK_ITEM) {
            paired = byDefId.get(it.blockId);
        }
        return registerResolvedItem(it, parsed, paired, props, runtime);
    }

    /**
     * Registers {@code it} with an already-resolved {@code paired} block (or {@code null} for
     * standalone items) and pre-built {@code props}. Shared by boot-time {@link #registerModItem}
     * and hot-join {@link Mc264Adapter#registerItemDef} so sign, double-high, projectile, and
     * {@code MITX} item behavior stays identical on both paths.
     */
    static Item registerResolvedItem(
        ItemDef88 it,
        Identifier parsed,
        Block paired,
        Item.Properties props,
        HostCoreRuntime runtime
    ) {
        Item reg = registerResolvedItemInner(it, parsed, paired, props, runtime);
        if (reg != null) {
            ItemExtras ex = it.extras != null ? it.extras : ItemExtras.NONE;
            if (ex.hasFlag(ItemExtras.FLAG_LECTERN_BOOK)) {
                Mc264Lectern.registerLecternBook(reg);
            }
            if (ex.hasFlag(ItemExtras.FLAG_DYNAMIC_FUEL)) {
                Mc264EntityControl.registerDynamicFuelItem(reg);
            }
            if (ex.hasFlag(ItemExtras.FLAG_ITEM_ENTITY_FLUID_EVENT)) {
                Mc264EntityControl.registerFluidEventItem(reg);
            }
            if (it.display != null && it.display.secondaryBar != null) {
                Mc264ItemDisplay.registerSecondaryBar(reg, it.display.secondaryBar);
            }
            if (!ex.craftRemainder.isEmpty() && reg.getCraftingRemainder() == null) {
                Identifier crId = Identifier.tryParse(ex.craftRemainder);
                if (crId != null) {
                    if (crId.equals(parsed)) {
                        RESOLVED_CRAFT_REMAINDERS.put(reg, new net.minecraft.world.item.ItemStackTemplate(reg));
                        hasResolvedCraftRemainders = true;
                    } else if (BuiltInRegistries.ITEM.containsKey(crId)) {
                        Item rem = BuiltInRegistries.ITEM.getValue(crId);
                        if (rem != null && rem != Items.AIR) {
                            RESOLVED_CRAFT_REMAINDERS.put(reg, new net.minecraft.world.item.ItemStackTemplate(rem));
                            hasResolvedCraftRemainders = true;
                        }
                    } else {
                        synchronized (PENDING_CRAFT_REMAINDERS) {
                            PENDING_CRAFT_REMAINDERS.add(new PendingCraftRemainder(reg, it.id, crId));
                        }
                    }
                }
            }
            if (ex.hasFlag(ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS)) {
                HostDiagRing diag = runtime != null ? runtime.diagnostics() : null;
                if (!ex.craftRemainder.isEmpty()) {
                    Identifier crId = Identifier.tryParse(ex.craftRemainder);
                    if (crId != null && crId.equals(parsed)) {
                        KEEP_CRAFT_REMAINDER_ITEMS.add(reg);
                        hasKeepCraftRemainderItems = true;
                    } else if (diag != null) {
                        diag.warn("MITX_CRAFT_REMAINDER",
                            "Item " + it.id + " sets MITX_FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS with non-self craft_remainder "
                                + ex.craftRemainder + "; keeping template remainder");
                    }
                } else if (reg.getCraftingRemainder() == null) {
                    RESOLVED_CRAFT_REMAINDERS.put(reg, new ItemStackTemplate(reg));
                    hasResolvedCraftRemainders = true;
                    KEEP_CRAFT_REMAINDER_ITEMS.add(reg);
                    hasKeepCraftRemainderItems = true;
                } else if (diag != null) {
                    diag.warn("MITX_CRAFT_REMAINDER",
                        "Item " + it.id + " sets MITX_FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS with a default non-self craft_remainder; keeping template remainder");
                }
            }
            if (runtime != null) {
                long effHash = Mc264RegistrySwap.effectiveHash(it.idHash, it.id);
                com.marrow.hostcore.McntExtDir.ItemExt2Def ext2 = runtime.itemExt2(effHash);
                if (ext2 != null && ext2.maxAnvilNameLen() > 0) {
                    Mc264ItemDisplay.registerMaxAnvilNameLen(reg, ext2.maxAnvilNameLen());
                }
            }
        }
        return reg;
    }

    private static Item registerResolvedItemInner(
        ItemDef88 it,
        Identifier parsed,
        Block paired,
        Item.Properties props,
        HostCoreRuntime runtime
    ) {
        ItemExtras ex = it.extras != null ? it.extras : ItemExtras.NONE;
        ItemDisplay.BarDef bar = it.display != null ? it.display.bar : null;
        boolean canNest = (it.flags & ItemDef88.ITEM_NO_CONTAINER_NEST) == 0
            && !ex.hasFlag(ItemExtras.FLAG_NO_CONTAINER_NEST)
            && !(paired instanceof net.minecraft.world.level.block.ShulkerBoxBlock);
        int contTicks = Math.max(0, ex.continuousUseTicks);
        ItemUseAnimation animOverride = (contTicks > 0 && ex.useAnim != ItemExtras.USE_ANIM_NONE)
            ? resolveUseAnimation(ex.useAnim) : null;
        ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, parsed);
        props.setId(key);
        if (paired != null) {
            applyBlockItemDescription(props, paired, ex, it.id);
            // Leave SIGN_TEXT_FRONT/SIGN_TEXT_BACK unset on sign Item.Properties: SignText.createTooltip
            // prints blank Front:/Back: lines whenever a component differs from SignText.EMPTY (including
            // color-only defaults). MarrowBlockBases applies defaultTextColor in onPlace and setPlacedBy.
            net.minecraft.world.item.BlockItem bi;
            if (paired instanceof MarrowBlockBases.MarrowStandingSignBlock ss && ss.pairedWallBlock() != null) {
                bi = new net.minecraft.world.item.StandingAndWallBlockItem(
                    ss, ss.pairedWallBlock(), net.minecraft.core.Direction.DOWN, props);
            } else if (paired instanceof MarrowBlockBases.MarrowCeilingHangingSignBlock cs && cs.pairedWallBlock() != null) {
                bi = new net.minecraft.world.item.HangingSignItem(
                    cs, cs.pairedWallBlock(), props);
            } else if (paired instanceof MarrowBlockBases.MarrowSkullBlock sk) {
                props.equippableUnswappable(net.minecraft.world.entity.EquipmentSlot.HEAD);
                if (sk.noteBlockSound() != null) {
                    props.component(DataComponents.NOTE_BLOCK_SOUND, sk.noteBlockSound());
                }
                if (sk.pairedWallBlock() != null) {
                    bi = new net.minecraft.world.item.StandingAndWallBlockItem(
                        sk, sk.pairedWallBlock(), net.minecraft.core.Direction.DOWN, props);
                } else {
                    bi = new MarrowBlockItem(it.defId, it.flags, paired, props, runtime, canNest, contTicks, animOverride, bar);
                }
            } else {
                boolean doubleHigh = paired instanceof net.minecraft.world.level.block.DoorBlock
                    || ex.hasFlag(ItemExtras.FLAG_DOUBLE_HIGH);
                MarrowBlockItem mbi = doubleHigh
                    ? new DoubleHighMarrowBlockItem(it.defId, it.flags, paired, props, runtime, canNest, contTicks, animOverride, bar)
                    : new MarrowBlockItem(it.defId, it.flags, paired, props, runtime, canNest, contTicks, animOverride, bar);
                mbi.setNoReequipAnim(ex.hasFlag(ItemExtras.FLAG_NO_REEQUIP_ANIM));
                mbi.setNoBreakReset(ex.hasFlag(ItemExtras.FLAG_NO_BREAK_RESET));
                mbi.setExtraRenderAndDurabilityFlags(
                    ex.hasFlag(ItemExtras.FLAG_NO_BLOCK_TRANSFORM),
                    ex.hasFlag(ItemExtras.FLAG_UPRIGHT_SPEAR_HOLD),
                    ex.hasFlag(ItemExtras.FLAG_INDESTRUCTIBLE_AT_ONE));
                bi = mbi;
            }
            net.minecraft.world.item.BlockItem reg = net.minecraft.core.Registry.register(BuiltInRegistries.ITEM, key, bi);
            // Do not overwrite an existing primary Block -> Item mapping when a secondary item aliases a block.
            if (ex.blockId.isEmpty() || !Item.BY_BLOCK.containsKey(paired)) {
                reg.registerBlocks(Item.BY_BLOCK, reg);
            }
            return reg;
        }
        long effHash = Mc264RegistrySwap.effectiveHash(it.idHash, it.id);
        net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.vehicle.boat.AbstractBoat> boatType =
            Mc264Boats.boatEntityForItem(effHash);
        if (boatType != null) {
            props.stacksTo(1);
            props.spawns(boatType);
            if (ex.fuelBurnTicks <= 0) {
                props.cookingFuel(net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProviders.COOKING_TIME_BOATS);
            }
            if (ex.dispenseBehavior.isEmpty() && Mc264Boats.autoDispenseForItem(effHash)) {
                props.dispensed(net.minecraft.core.dispenser.DispenseBehaviorIds.BOAT);
            }
            return net.minecraft.core.Registry.register(
                BuiltInRegistries.ITEM, key, new net.minecraft.world.item.BoatItem(props));
        }
        String spawnEggTarget = runtime != null ? runtime.spawnEggEntityId(effHash) : null;
        if (spawnEggTarget != null && !spawnEggTarget.isEmpty()) {
            Identifier entId = Identifier.tryParse(spawnEggTarget);
            if (entId != null && BuiltInRegistries.ENTITY_TYPE.containsKey(entId)) {
                net.minecraft.world.entity.EntityType<?> et = BuiltInRegistries.ENTITY_TYPE.getValue(entId);
                props.spawns(et);
                if (ex.dispenseBehavior.isEmpty()) {
                    props.dispensed(net.minecraft.core.dispenser.DispenseBehaviorIds.SPAWN_EGG);
                }
                return net.minecraft.core.Registry.register(
                    BuiltInRegistries.ITEM, key, new net.minecraft.world.item.SpawnEggItem(props));
            }
            if (runtime.diagnostics() != null) {
                runtime.diagnostics().warn(
                    "MSEG_ENTITY_ID",
                    "Spawn egg " + it.id + " references unknown entity_id " + spawnEggTarget);
            }
        }
        com.marrow.hostcore.McntExtDir.ItemExt2Def ext2 = runtime != null ? runtime.itemExt2(effHash) : null;
        if (ext2 != null) {
            if (ext2.armorPiercePct() > 0.0f) {
                Mc264Projectiles.registerItemArmorPierce(effHash, ext2.armorPiercePct());
            }
            if (!ext2.extraEnchants().isEmpty()) {
                Mc264BlockEntityNbt.registerExtraSupportedEnchants(effHash, ext2.extraEnchants(), ext2.extraEnchantsPrimary());
            }
            if (ext2.itemBase() == com.marrow.hostcore.McntExtDir.ITEM_BASE_ARROW) {
                if (ex.dispenseBehavior.isEmpty()) {
                    props.dispensed(net.minecraft.core.dispenser.DispenseBehaviorIds.DEFAULT_PROJECTILE);
                }
                long entHash = com.marrow.hostcore.Xxh64.hash(ext2.refId());
                return net.minecraft.core.Registry.register(
                    BuiltInRegistries.ITEM, key,
                    new MarrowRangedItems.MarrowArrowItem(effHash, entHash, ext2.armorPiercePct(), props, runtime));
            }
            if (ext2.itemBase() == com.marrow.hostcore.McntExtDir.ITEM_BASE_BOW) {
                return net.minecraft.core.Registry.register(
                    BuiltInRegistries.ITEM, key,
                    new MarrowRangedItems.MarrowBowItem(
                        effHash, it.flags, ext2,
                        ex.hasFlag(ItemExtras.FLAG_EXPLICIT_START_USE),
                        ex.hasFlag(ItemExtras.FLAG_CAN_SWEEP),
                        bar, props, runtime));
            }
            if (ext2.itemBase() == com.marrow.hostcore.McntExtDir.ITEM_BASE_CROSSBOW) {
                props.component(DataComponents.CHARGED_PROJECTILES,
                    net.minecraft.world.item.component.ChargedProjectiles.EMPTY);
                return net.minecraft.core.Registry.register(
                    BuiltInRegistries.ITEM, key,
                    new MarrowRangedItems.MarrowCrossbowItem(
                        effHash, it.flags, ext2,
                        ex.hasFlag(ItemExtras.FLAG_EXPLICIT_START_USE),
                        ex.hasFlag(ItemExtras.FLAG_CAN_SWEEP),
                        bar, props, runtime));
            }
            if (ext2.itemBase() == com.marrow.hostcore.McntExtDir.ITEM_BASE_FISHING_ROD) {
                return net.minecraft.core.Registry.register(
                    BuiltInRegistries.ITEM, key,
                    new MarrowRangedItems.MarrowFishingRodItem(effHash, bar, props, runtime));
            }
            if (ext2.itemBase() == com.marrow.hostcore.McntExtDir.ITEM_BASE_SHEARS) {
                return net.minecraft.core.Registry.register(
                    BuiltInRegistries.ITEM, key,
                    new MarrowRangedItems.MarrowShearsItem(effHash, it.flags, bar, props, runtime));
            }
        }
        com.marrow.hostcore.McntExtDir.SmithingTemplateDef smt =
            runtime != null ? runtime.smithingTemplate(effHash) : null;
        if (smt != null || (ext2 != null && ext2.itemBase() == com.marrow.hostcore.McntExtDir.ITEM_BASE_SMITHING_TEMPLATE)) {
            String baseKey = "item." + parsed.getNamespace() + "." + parsed.getPath().replace('/', '.');
            String appliesKey = smt != null ? smt.appliesToKey() : baseKey + ".applies_to";
            String ingKey = smt != null ? smt.ingredientsKey() : baseKey + ".ingredients";
            String baseDescKey = smt != null ? smt.baseSlotDescKey() : baseKey + ".base_slot_description";
            String addDescKey = smt != null ? smt.additionSlotDescKey() : baseKey + ".additions_slot_description";
            java.util.List<Identifier> baseIcons = parseIconCsv(smt != null ? smt.baseSlotIconsCsv() : "");
            java.util.List<Identifier> addIcons = parseIconCsv(smt != null ? smt.additionSlotIconsCsv() : "");
            return net.minecraft.core.Registry.register(
                BuiltInRegistries.ITEM, key,
                new net.minecraft.world.item.SmithingTemplateItem(
                    net.minecraft.network.chat.Component.translatable(appliesKey).withStyle(net.minecraft.ChatFormatting.BLUE),
                    net.minecraft.network.chat.Component.translatable(ingKey).withStyle(net.minecraft.ChatFormatting.BLUE),
                    net.minecraft.network.chat.Component.translatable(baseDescKey),
                    net.minecraft.network.chat.Component.translatable(addDescKey),
                    baseIcons, addIcons, props));
        }
        boolean isProj = Mc264ThrownItem.isDispenseProjectileItem(effHash);
        if (isProj && ex.dispenseBehavior.isEmpty()) {
            props.dispensed(net.minecraft.core.dispenser.DispenseBehaviorIds.DEFAULT_PROJECTILE);
        }
        MarrowItem item = isProj
            ? new MarrowProjectileItem(it.defId, it.flags, props, runtime, canNest, contTicks, animOverride, bar)
            : new MarrowItem(it.defId, it.flags, props, runtime, canNest, contTicks, animOverride, bar);
        item.setNoReequipAnim(ex.hasFlag(ItemExtras.FLAG_NO_REEQUIP_ANIM));
        item.setNoBreakReset(ex.hasFlag(ItemExtras.FLAG_NO_BREAK_RESET));
        item.setExtraRenderAndDurabilityFlags(
            ex.hasFlag(ItemExtras.FLAG_NO_BLOCK_TRANSFORM),
            ex.hasFlag(ItemExtras.FLAG_UPRIGHT_SPEAR_HOLD),
            ex.hasFlag(ItemExtras.FLAG_INDESTRUCTIBLE_AT_ONE));
        item.setCombatFlags(
            ex.hasFlag(ItemExtras.FLAG_CAN_SWEEP),
            ex.hasFlag(ItemExtras.FLAG_EXPLICIT_START_USE));
        return net.minecraft.core.Registry.register(BuiltInRegistries.ITEM, key, item);
    }

    /** Builds a fresh {@link Item.Properties} populated from {@code it} (including {@code it.extras}). */
    public static Item.Properties buildItemProperties(ItemDef88 it, HostDiagRing diag) {
        return applyItemProperties(new Item.Properties(), it, null, diag);
    }

    /** Builds a fresh {@link Item.Properties} populated from {@code it}, optional {@code MITM} {@code meta}, and {@code MITX} {@code it.extras}. */
    public static Item.Properties buildItemProperties(ItemDef88 it, McntDefs.ItemMeta meta, HostDiagRing diag) {
        return applyItemProperties(new Item.Properties(), it, meta, diag, null);
    }

    /** Builds a fresh {@link Item.Properties} including optional {@code MEXT} {@code MIT2} and {@code MIAM} records. */
    public static Item.Properties buildItemProperties(
        ItemDef88 it, McntDefs.ItemMeta meta, HostDiagRing diag, HostCoreRuntime runtime
    ) {
        return applyItemProperties(new Item.Properties(), it, meta, diag, runtime);
    }

    /** Applies all {@link ItemDef88} and {@link ItemExtras} fields onto {@code props} and returns it. */
    static Item.Properties applyItemProperties(Item.Properties props, ItemDef88 it, HostDiagRing diag) {
        return applyItemProperties(props, it, null, diag);
    }

    /** Applies all {@link ItemDef88}, optional {@link McntDefs.ItemMeta}, and {@link ItemExtras} fields onto {@code props}. */
    static Item.Properties applyItemProperties(Item.Properties props, ItemDef88 it, McntDefs.ItemMeta meta, HostDiagRing diag) {
        return applyItemProperties(props, it, meta, diag, null);
    }

    static Item.Properties applyItemProperties(
        Item.Properties props, ItemDef88 it, McntDefs.ItemMeta meta, HostDiagRing diag, HostCoreRuntime runtime
    ) {
        Objects.requireNonNull(props, "props");
        Objects.requireNonNull(it, "it");
        ItemExtras ex = it.extras != null ? it.extras : ItemExtras.NONE;

        int clampedStack = Math.clamp(it.maxStack <= 0 ? Item.DEFAULT_MAX_STACK_SIZE : it.maxStack,
            1, Item.ABSOLUTE_MAX_STACK_SIZE);
        if (it.durability > 0 && it.maxStack <= 1) {
            props.durability(it.durability);
        } else {
            if (it.durability > 0 && diag != null) {
                diag.warn(
                    "MCNT_ITEM_STACKABLE_DURABILITY",
                    "Item " + it.id + " sets durability=" + it.durability
                        + " with maxStack=" + it.maxStack + "; keeping stackable without MAX_DAMAGE"
                );
            }
            props.stacksTo(clampedStack);
        }

        if ((it.flags & ItemDef88.ITEM_FIREPROOF) != 0) {
            props.fireResistant();
        }
        props.rarity(switch (it.rarity) {
            case ItemDef88.RARITY_UNCOMMON -> Rarity.UNCOMMON;
            case ItemDef88.RARITY_RARE -> Rarity.RARE;
            case ItemDef88.RARITY_EPIC -> Rarity.EPIC;
            default -> Rarity.COMMON;
        });
        if ((it.flags & ItemDef88.ITEM_GLINT) != 0) {
            props.component(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        if (it.enchantability > 0) {
            props.enchantable(it.enchantability);
        }
        if (!ex.craftRemainder.isEmpty()) {
            Identifier crId = Identifier.tryParse(ex.craftRemainder);
            if (crId == null) {
                if (diag != null) {
                    diag.warn("MITX_CRAFT_REMAINDER", "Item " + it.id + " has invalid craft_remainder " + ex.craftRemainder);
                }
            } else if (BuiltInRegistries.ITEM.containsKey(crId)) {
                Item rem = BuiltInRegistries.ITEM.getValue(crId);
                if (rem != null && rem != Items.AIR) {
                    props.craftRemainder(rem);
                }
            }
            // Self- and forward-referencing craft_remainder IDs resolve in registerResolvedItem /
            // resolveDeferredCraftRemainders once the registration pass finishes.
        } else if (it.category == ItemDef88.ITEM_BUCKET && clampedStack == 1) {
            props.craftRemainder(Items.BUCKET);
        }

        applyFoodAndConsumable(props, it, ex, diag);
        applyExtrasComponents(props, it, ex, meta, diag);

        ItemAttributeModifiers.Builder attrs = null;
        EquipmentSlot armorSlot = resolveArmorSlot(it.armorSlot);
        if (armorSlot != null) {
            applyEquippable(props, it, ex, meta, armorSlot, diag);
            EquipmentSlotGroup group = EquipmentSlotGroup.bySlot(armorSlot);
            Identifier modId = Identifier.fromNamespaceAndPath("marrow", "armor." + armorSlot.getName());
            if (Float.isFinite(it.armorDefense) && it.armorDefense > 0.0f) {
                attrs = ensureBuilder(attrs);
                attrs.add(
                    Attributes.ARMOR,
                    new AttributeModifier(modId, it.armorDefense, AttributeModifier.Operation.ADD_VALUE),
                    group
                );
            }
            if (Float.isFinite(it.armorToughness) && it.armorToughness > 0.0f) {
                attrs = ensureBuilder(attrs);
                attrs.add(
                    Attributes.ARMOR_TOUGHNESS,
                    new AttributeModifier(modId, it.armorToughness, AttributeModifier.Operation.ADD_VALUE),
                    group
                );
            }
            if (Float.isFinite(it.knockbackRes) && it.knockbackRes > 0.0f) {
                attrs = ensureBuilder(attrs);
                attrs.add(
                    Attributes.KNOCKBACK_RESISTANCE,
                    new AttributeModifier(
                        modId, Math.min(1.0f, it.knockbackRes), AttributeModifier.Operation.ADD_VALUE),
                    group
                );
            }
        } else if (it.category == ItemDef88.ITEM_ARMOR && diag != null) {
            diag.warn(
                "MCNT_ITEM_ARMOR_SLOT",
                "Armor item " + it.id + " has unsupported armorSlot=" + it.armorSlot
            );
        }

        String path = itemPath(it.id);
        boolean isTool = it.category == ItemDef88.ITEM_TOOL;
        boolean isWeapon = it.category == ItemDef88.ITEM_WEAPON;
        if (isTool || isWeapon) {
            boolean hasDamage = Float.isFinite(it.attackDamage) && it.attackDamage > 0.0f;
            boolean hasSpeed = Float.isFinite(it.attackSpeed) && it.attackSpeed != 0.0f;
            if (hasDamage) {
                double bonus = Math.max(0.0d, (double) it.attackDamage - PLAYER_BASE_ATTACK_DAMAGE);
                attrs = ensureBuilder(attrs);
                attrs.add(
                    Attributes.ATTACK_DAMAGE,
                    new AttributeModifier(
                        Item.BASE_ATTACK_DAMAGE_ID, bonus, AttributeModifier.Operation.ADD_VALUE),
                    EquipmentSlotGroup.MAINHAND
                );
            }
            if (hasSpeed) {
                attrs = ensureBuilder(attrs);
                attrs.add(
                    Attributes.ATTACK_SPEED,
                    new AttributeModifier(
                        Item.BASE_ATTACK_SPEED_ID, it.attackSpeed, AttributeModifier.Operation.ADD_VALUE),
                    EquipmentSlotGroup.MAINHAND
                );
            }
            if (hasDamage || hasSpeed || ex.hasFlag(ItemExtras.FLAG_HAS_WEAPON_DAMAGE)) {
                if (ex.hasFlag(ItemExtras.FLAG_HAS_WEAPON_DAMAGE)) {
                    float disableBlocking = (!isWeapon && isAxePath(path)) ? Weapon.AXE_DISABLES_BLOCKING_FOR_SECONDS : 0.0f;
                    props.component(DataComponents.WEAPON, new Weapon(ex.weaponDamagePerAttack, disableBlocking));
                } else if (isWeapon) {
                    props.component(DataComponents.WEAPON, new Weapon(1));
                } else {
                    float disableBlocking = isAxePath(path) ? Weapon.AXE_DISABLES_BLOCKING_FOR_SECONDS : 0.0f;
                    props.component(DataComponents.WEAPON, new Weapon(2, disableBlocking));
                }
            }
        } else if (ex.hasFlag(ItemExtras.FLAG_HAS_WEAPON_DAMAGE)) {
            props.component(DataComponents.WEAPON, new Weapon(ex.weaponDamagePerAttack));
        }
        if (ex.hasFlag(ItemExtras.FLAG_HAS_ATTACK_KNOCKBACK) && ex.attackKnockbackMilli != 0) {
            attrs = ensureBuilder(attrs);
            attrs.add(
                Attributes.ATTACK_KNOCKBACK,
                new AttributeModifier(
                    Identifier.parse("marrow:base_attack_knockback"),
                    ex.attackKnockbackMilli / 1000.0d,
                    AttributeModifier.Operation.ADD_VALUE),
                EquipmentSlotGroup.MAINHAND
            );
        }

        boolean hasExplicitTransformer = false;
        boolean isShearsBase = false;
        if (runtime != null) {
            long effHash = Mc264RegistrySwap.effectiveHash(it.idHash, it.id);
            com.marrow.hostcore.McntExtDir.ItemExt2Def ext2 = runtime.itemExt2(effHash);
            if (ext2 != null) {
                isShearsBase = ext2.itemBase() == com.marrow.hostcore.McntExtDir.ITEM_BASE_SHEARS;
            }
            if (ext2 != null) {
                if (ext2.disableBlockingSecs() > 0.0f) {
                    int dmgPerAtk = ex.hasFlag(ItemExtras.FLAG_HAS_WEAPON_DAMAGE)
                        ? ex.weaponDamagePerAttack : (isWeapon ? 1 : (isTool ? 2 : 1));
                    props.component(DataComponents.WEAPON, new Weapon(dmgPerAtk, ext2.disableBlockingSecs()));
                }
                if (ext2.blocksAttacks()) {
                    float angle = ext2.blockAngleDeg() > 0.0f ? ext2.blockAngleDeg() : 90.0f;
                    props.component(DataComponents.BLOCKS_ATTACKS,
                        new net.minecraft.world.item.component.BlocksAttacks(
                            ext2.blockDelaySecs(),
                            1.0f,
                            List.of(new net.minecraft.world.item.component.BlocksAttacks.DamageReduction(
                                angle, java.util.Optional.empty(), 0.0f, ext2.blockDamageFactor())),
                            net.minecraft.world.item.component.BlocksAttacks.ItemDamageFunction.DEFAULT,
                            java.util.Optional.empty(),
                            java.util.Optional.of(net.minecraft.sounds.SoundEvents.SHIELD_BLOCK),
                            java.util.Optional.of(net.minecraft.sounds.SoundEvents.SHIELD_BREAK)));
                }
                if (!ext2.blockTransformerId().isEmpty()) {
                    hasExplicitTransformer = true;
                    Identifier btId = Identifier.tryParse(ext2.blockTransformerId());
                    if (btId != null) {
                        props.delayedHolderComponent(
                            DataComponents.BLOCK_TRANSFORMER,
                            ResourceKey.create(Registries.BLOCK_TRANSFORMER, btId));
                    } else if (diag != null) {
                        diag.warn("MIT2_BLOCK_TRANSFORMER", "Item " + it.id + " has invalid block_transformer_id " + ext2.blockTransformerId());
                    }
                }
            }
            List<com.marrow.hostcore.McntExtDir.ItemAttrModDef> extraMods = runtime.itemAttrMods(effHash);
            if (!extraMods.isEmpty()) {
                EquipmentSlotGroup[] groups = EquipmentSlotGroup.values();
                for (com.marrow.hostcore.McntExtDir.ItemAttrModDef am : extraMods) {
                    Identifier aid = Identifier.tryParse(am.attrId());
                    Identifier mid = Identifier.tryParse(am.modifierId());
                    if (aid == null || mid == null) continue;
                    var holderOpt = BuiltInRegistries.ATTRIBUTE.get(aid);
                    if (holderOpt.isEmpty()) {
                        if (diag != null) diag.warn("MIAM_ATTRIBUTE", "Item " + it.id + " references unknown attribute " + am.attrId());
                        continue;
                    }
                    AttributeModifier.Operation op = switch (am.operation()) {
                        case 1 -> AttributeModifier.Operation.ADD_MULTIPLIED_BASE;
                        case 2 -> AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL;
                        default -> AttributeModifier.Operation.ADD_VALUE;
                    };
                    EquipmentSlotGroup grp = (am.slotGroup() >= 0 && am.slotGroup() < groups.length)
                        ? groups[am.slotGroup()] : EquipmentSlotGroup.MAINHAND;
                    attrs = ensureBuilder(attrs);
                    attrs.add(holderOpt.get(), new AttributeModifier(mid, am.amount(), op), grp);
                }
            }
        }

        if (attrs != null) {
            props.attributes(attrs.build());
        }

        final boolean canBreakInCreative = (it.flags & ItemDef88.ITEM_NO_CREATIVE_BREAK) == 0
            && !ex.hasFlag(ItemExtras.FLAG_NO_CREATIVE_DESTROY);
        boolean attachedTool = false;
        boolean hasCustomMineable = !ex.mineableTag.isEmpty();
        if (hasCustomMineable || (Float.isFinite(it.miningSpeed) && it.miningSpeed > 1.0f)) {
            final float speed = (Float.isFinite(it.miningSpeed) && it.miningSpeed > 0.0f) ? it.miningSpeed : 1.0f;
            final int dmgPerBlock = ex.hasFlag(ItemExtras.FLAG_HAS_TOOL_DAMAGE) ? ex.toolDamagePerBlock : (isWeapon ? 2 : 1);
            if (hasCustomMineable) {
                Identifier tagId = Identifier.tryParse(ex.mineableTag);
                if (tagId != null) {
                    final TagKey<Block> incorrectTag = incorrectForHarvestTier(it.harvestTier);
                    final List<TagKey<Block>> mineableTags = List.of(TagKey.create(Registries.BLOCK, tagId));
                    props.delayedComponent(
                        DataComponents.TOOL,
                        registries -> createToolComponent(registries, incorrectTag, mineableTags, speed, dmgPerBlock, canBreakInCreative)
                    );
                    attachedTool = true;
                } else if (diag != null) {
                    diag.warn("MITX_MINEABLE_TAG", "Item " + it.id + " has invalid mineable_tag " + ex.mineableTag);
                }
            } else if (isTool) {
                if (isShearsPath(path) || isShearsBase) {
                    props.delayedComponent(DataComponents.TOOL, registries -> {
                        Tool base = ShearsItem.createToolProperties(registries);
                        return canBreakInCreative
                            ? base
                            : new Tool(base.rules(), base.defaultMiningSpeed(), base.damagePerBlock(), false);
                    });
                } else {
                    final TagKey<Block> incorrectTag = incorrectForHarvestTier(it.harvestTier);
                    final List<TagKey<Block>> mineableTags = mineableTagsForPath(path);
                    props.delayedComponent(
                        DataComponents.TOOL,
                        registries -> createToolComponent(registries, incorrectTag, mineableTags, speed, dmgPerBlock, canBreakInCreative)
                    );
                }
                attachedTool = true;
            } else if (isWeapon) {
                props.delayedComponent(
                    DataComponents.TOOL,
                    registries -> createSwordToolComponent(registries, speed, dmgPerBlock)
                );
                attachedTool = true;
            }
        }
        if (isShearsBase && !attachedTool) {
            props.delayedComponent(DataComponents.TOOL, registries -> {
                Tool base = ShearsItem.createToolProperties(registries);
                return canBreakInCreative
                    ? base
                    : new Tool(base.rules(), base.defaultMiningSpeed(), base.damagePerBlock(), false);
            });
            attachedTool = true;
        }
        if (isTool && !hasExplicitTransformer) {
            if (isAxePath(path)) {
                props.delayedHolderComponent(
                    DataComponents.BLOCK_TRANSFORMER,
                    net.minecraft.world.item.component.BlockTransformers.AXE);
            } else if (matchesToolKind(path, "shovel")) {
                props.delayedHolderComponent(
                    DataComponents.BLOCK_TRANSFORMER,
                    net.minecraft.world.item.component.BlockTransformers.SHOVEL);
            } else if (matchesToolKind(path, "hoe")) {
                props.delayedHolderComponent(
                    DataComponents.BLOCK_TRANSFORMER,
                    net.minecraft.world.item.component.BlockTransformers.HOE);
            }
        }
        if (!canBreakInCreative && !attachedTool) {
            props.component(DataComponents.TOOL, new Tool(List.of(), 1.0f, 0, false));
        }

        if (!ex.descKey.isEmpty()) {
            props.overrideDescription(ex.descKey);
        }
        return props;
    }

    private static void applyFoodAndConsumable(Item.Properties props, ItemDef88 it, ItemExtras ex, HostDiagRing diag) {
        boolean isFood = it.nutrition > 0 || it.category == ItemDef88.ITEM_FOOD || ex.hasFlag(ItemExtras.FLAG_ALWAYS_EDIBLE);
        boolean customConsumable = ex.hasFlag(ItemExtras.FLAG_HAS_CONSUMABLE)
            || ex.consumeSeconds > 0.0f
            || ex.useAnim == ItemExtras.USE_ANIM_DRINK
            || (isFood && ex.useAnim != ItemExtras.USE_ANIM_NONE && ex.useAnim != ItemExtras.USE_ANIM_EAT)
            || ex.hasFlag(ItemExtras.FLAG_NO_CONSUME_PARTICLES)
            || !ex.consumeEffects.isEmpty();

        if (isFood) {
            int nutrition = Math.max(0, it.nutrition);
            float saturation = Float.isFinite(it.saturation) && it.saturation > 0.0f ? it.saturation : 0.0f;
            FoodProperties.Builder fb = new FoodProperties.Builder()
                .nutrition(nutrition)
                .saturationModifier(saturation);
            if (ex.hasFlag(ItemExtras.FLAG_ALWAYS_EDIBLE)) {
                fb.alwaysEdible();
            }
            FoodProperties food = fb.build();
            if (!customConsumable) {
                props.food(food);
                return;
            }
            if (ex.consumeEffects.isEmpty()) {
                props.food(food, buildConsumable(ex, null, it.id, diag));
                return;
            }
            props.component(DataComponents.FOOD, food);
            props.delayedComponent(DataComponents.CONSUMABLE, regs -> buildConsumable(ex, regs, it.id, diag));
        } else if (customConsumable && ex.hasFlag(ItemExtras.FLAG_HAS_CONSUMABLE)) {
            if (ex.consumeEffects.isEmpty()) {
                props.component(DataComponents.CONSUMABLE, buildConsumable(ex, null, it.id, diag));
            } else {
                props.delayedComponent(DataComponents.CONSUMABLE, regs -> buildConsumable(ex, regs, it.id, diag));
            }
        }
    }

    private static Consumable buildConsumable(ItemExtras ex, HolderLookup.Provider regs, String itemId, HostDiagRing diag) {
        boolean isDrink = ex.useAnim == ItemExtras.USE_ANIM_DRINK;
        Consumable.Builder cb = isDrink ? Consumables.defaultDrink() : Consumables.defaultFood();
        if (Float.isFinite(ex.consumeSeconds) && ex.consumeSeconds > 0.0f) {
            cb.consumeSeconds(ex.consumeSeconds);
        }
        if (ex.useAnim != ItemExtras.USE_ANIM_NONE) {
            cb.animation(resolveUseAnimation(ex.useAnim));
        }
        if (ex.hasFlag(ItemExtras.FLAG_NO_CONSUME_PARTICLES)) {
            cb.hasConsumeParticles(false);
        }
        if (regs != null && !ex.consumeEffects.isEmpty()) {
            HolderLookup<MobEffect> effLookup = regs.lookupOrThrow(Registries.MOB_EFFECT);
            for (ItemExtras.Effect e : ex.consumeEffects) {
                Identifier id = Identifier.tryParse(e.effectId());
                Optional<Holder.Reference<MobEffect>> holder = id != null
                    ? effLookup.get(ResourceKey.create(Registries.MOB_EFFECT, id))
                    : Optional.empty();
                if (holder.isEmpty()) {
                    if (diag != null) {
                        diag.warn("MITX_CONSUME_EFFECT", "Item " + itemId + " references unknown mob effect " + e.effectId());
                    }
                    continue;
                }
                MobEffectInstance inst = new MobEffectInstance(
                    holder.get(), e.durationTicks(), e.amplifier(), e.ambient(), e.showParticles(), e.showIcon());
                cb.onConsume(new ApplyStatusEffectsConsumeEffect(inst, e.probability()));
            }
        }
        return cb.build();
    }

    private static void applyExtrasComponents(Item.Properties props, ItemDef88 it, ItemExtras ex, McntDefs.ItemMeta meta, HostDiagRing diag) {
        String repairSpec = !ex.repairId.isEmpty() ? ex.repairId : (meta != null ? meta.repairIngredient() : "");
        if (!repairSpec.isEmpty()) {
            if (repairSpec.startsWith("#")) {
                Identifier tagId = Identifier.tryParse(repairSpec.substring(1));
                if (tagId != null) {
                    props.repairable(TagKey.create(Registries.ITEM, tagId));
                } else if (diag != null) {
                    diag.warn("MCNT_ITEM_REPAIRABLE", "Item " + it.id + " has invalid repair tag: " + repairSpec);
                }
            } else {
                Identifier itemId = Identifier.tryParse(repairSpec);
                if (itemId != null) {
                    ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, itemId);
                    props.delayedComponent(DataComponents.REPAIRABLE, regs ->
                        regs.lookup(Registries.ITEM).flatMap(r -> r.get(key))
                            .map(h -> new Repairable(HolderSet.direct(h)))
                            .orElseGet(() -> new Repairable(HolderSet.empty())));
                } else if (diag != null) {
                    diag.warn("MCNT_ITEM_REPAIRABLE", "Item " + it.id + " has invalid repair item: " + repairSpec);
                }
            }
        }
        if (ex.isNone()) {
            return;
        }
        if (!ex.useRemainder.isEmpty()) {
            Identifier urId = Identifier.tryParse(ex.useRemainder);
            if (urId != null) {
                if (BuiltInRegistries.ITEM.containsKey(urId)) {
                    Item rem = BuiltInRegistries.ITEM.getValue(urId);
                    if (rem != null && rem != Items.AIR) {
                        props.usingConvertsTo(rem);
                    }
                } else {
                    ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, urId);
                    props.delayedComponent(DataComponents.USE_REMAINDER, regs ->
                        new UseRemainder(new ItemStackTemplate(regs.getOrThrow(key), 1, net.minecraft.core.component.DataComponentPatch.EMPTY)));
                }
            } else if (diag != null) {
                diag.warn("MITX_USE_REMAINDER", "Item " + it.id + " has invalid use_remainder " + ex.useRemainder);
            }
        }
        if (ex.compostChanceBps > 0) {
            var key = switch (ex.compostChanceBps) {
                case ItemExtras.COMPOST_BPS_LOW -> ContextIntProviders.COMPOSTABLE_LOW;
                case ItemExtras.COMPOST_BPS_LOW_MEDIUM -> ContextIntProviders.COMPOSTABLE_LOW_MEDIUM;
                case ItemExtras.COMPOST_BPS_MEDIUM -> ContextIntProviders.COMPOSTABLE_MEDIUM;
                case ItemExtras.COMPOST_BPS_MEDIUM_HIGH -> ContextIntProviders.COMPOSTABLE_MEDIUM_HIGH;
                case ItemExtras.COMPOST_BPS_ALWAYS -> ContextIntProviders.COMPOSTABLE_ALWAYS_ADD_ONE;
                default -> null;
            };
            if (key != null) {
                props.compostable(key);
            }
        }
        if (ex.fuelBurnTicks > 0) {
            props.component(
                DataComponents.COOKING_FUEL,
                new CookingFuel(
                    new ResolvableInt.Constant(ex.fuelBurnTicks),
                    ResolvableFloat.fromKey(ContextFloatProviders.COOKING_DEFAULT_SPEED_MULTIPLIER)
                )
            );
        }
        if (ex.villagerFood > 0) {
            props.villagerFood(ex.villagerFood);
        }

        if (!ex.dispenseBehavior.isEmpty()) {
            Identifier dbId = Identifier.tryParse(ex.dispenseBehavior);
            if (dbId != null) {
                props.dispensed(ResourceKey.create(Registries.DISPENSE_BEHAVIOR, dbId));
            }
        }
        if (!ex.stewEffects.isEmpty()) {
            props.delayedComponent(DataComponents.SUSPICIOUS_STEW_EFFECTS, regs -> {
                HolderLookup<MobEffect> effLookup = regs.lookupOrThrow(Registries.MOB_EFFECT);
                ArrayList<SuspiciousStewEffects.Entry> list = new ArrayList<>(ex.stewEffects.size());
                for (ItemExtras.Effect e : ex.stewEffects) {
                    Identifier id = Identifier.tryParse(e.effectId());
                    Optional<Holder.Reference<MobEffect>> h = id != null
                        ? effLookup.get(ResourceKey.create(Registries.MOB_EFFECT, id))
                        : Optional.empty();
                    if (h.isPresent()) {
                        list.add(new SuspiciousStewEffects.Entry(h.get(), Math.max(0, e.durationTicks())));
                    } else if (diag != null) {
                        diag.warn("MITX_STEW_EFFECT", "Item " + it.id + " references unknown mob effect " + e.effectId());
                    }
                }
                return new SuspiciousStewEffects(List.copyOf(list));
            });
        }
    }

    private static void applyEquippable(
        Item.Properties props,
        ItemDef88 it,
        ItemExtras ex,
        McntDefs.ItemMeta meta,
        EquipmentSlot slot,
        HostDiagRing diag
    ) {
        String assetStr = !ex.equipAsset.isEmpty() ? ex.equipAsset : (meta != null ? meta.equipAsset() : "");
        String soundStr = !ex.equipSound.isEmpty() ? ex.equipSound : (meta != null ? meta.equipSound() : "");
        boolean unswappable = ex.hasFlag(ItemExtras.FLAG_EQUIP_UNSWAPPABLE);
        if (assetStr.isEmpty() && soundStr.isEmpty() && !unswappable) {
            props.equippable(slot);
            return;
        }
        if (assetStr.isEmpty() && soundStr.isEmpty()) {
            props.equippableUnswappable(slot);
            return;
        }
        Identifier assetId = assetStr.isEmpty() ? null : Identifier.tryParse(assetStr);
        Identifier soundId = soundStr.isEmpty() ? null : Identifier.tryParse(soundStr);
        if (soundId != null && !BuiltInRegistries.SOUND_EVENT.containsKey(soundId)) {
            props.delayedComponent(DataComponents.EQUIPPABLE, regs -> {
                Equippable.Builder eb = Equippable.builder(slot).setSwappable(!unswappable);
                if (assetId != null) {
                    eb.setAsset(ResourceKey.create(EquipmentAssets.ROOT_ID, assetId));
                }
                Optional<Holder.Reference<SoundEvent>> sh =
                    regs.lookupOrThrow(Registries.SOUND_EVENT).get(ResourceKey.create(Registries.SOUND_EVENT, soundId));
                if (sh.isPresent()) {
                    eb.setEquipSound(sh.get());
                } else if (diag != null) {
                    diag.warn("MITX_EQUIP_SOUND", "Item " + it.id + " references unknown equip_sound " + soundStr);
                }
                return eb.build();
            });
            return;
        }
        Equippable.Builder eb = Equippable.builder(slot).setSwappable(!unswappable);
        if (assetId != null) {
            eb.setAsset(ResourceKey.create(EquipmentAssets.ROOT_ID, assetId));
        }
        if (soundId != null) {
            Optional<Holder.Reference<SoundEvent>> sh = BuiltInRegistries.SOUND_EVENT.get(soundId);
            sh.ifPresent(eb::setEquipSound);
        }
        props.component(DataComponents.EQUIPPABLE, eb.build());
    }

    /** Maps an {@link ItemExtras} {@code USE_ANIM_*} code to {@link ItemUseAnimation}. */
    static ItemUseAnimation resolveUseAnimation(int code) {
        return switch (code) {
            case ItemExtras.USE_ANIM_EAT -> ItemUseAnimation.EAT;
            case ItemExtras.USE_ANIM_DRINK -> ItemUseAnimation.DRINK;
            case ItemExtras.USE_ANIM_BLOCK -> ItemUseAnimation.BLOCK;
            case ItemExtras.USE_ANIM_BOW -> ItemUseAnimation.BOW;
            case ItemExtras.USE_ANIM_TRIDENT -> ItemUseAnimation.TRIDENT;
            case ItemExtras.USE_ANIM_CROSSBOW -> ItemUseAnimation.CROSSBOW;
            case ItemExtras.USE_ANIM_SPYGLASS -> ItemUseAnimation.SPYGLASS;
            case ItemExtras.USE_ANIM_TOOT_HORN -> ItemUseAnimation.TOOT_HORN;
            case ItemExtras.USE_ANIM_BRUSH -> ItemUseAnimation.BRUSH;
            case ItemExtras.USE_ANIM_BUNDLE -> ItemUseAnimation.BUNDLE;
            case ItemExtras.USE_ANIM_SPEAR -> ItemUseAnimation.SPEAR;
            default -> ItemUseAnimation.NONE;
        };
    }

    /** Maps an {@link ItemDef88} {@code ARMOR_*} constant to {@link EquipmentSlot}, or {@code null}. */
    static EquipmentSlot resolveArmorSlot(int armorSlot) {
        return switch (armorSlot) {
            case ItemDef88.ARMOR_HEAD -> EquipmentSlot.HEAD;
            case ItemDef88.ARMOR_CHEST -> EquipmentSlot.CHEST;
            case ItemDef88.ARMOR_LEGS -> EquipmentSlot.LEGS;
            case ItemDef88.ARMOR_FEET -> EquipmentSlot.FEET;
            default -> null;
        };
    }

    /** Maps an {@link ItemDef88#harvestTier} value ({@code 0..4+}) to vanilla's incorrect-for-tool tag. */
    static TagKey<Block> incorrectForHarvestTier(int harvestTier) {
        if (harvestTier <= 0) {
            return BlockTags.INCORRECT_FOR_WOODEN_TOOL;
        }
        return switch (harvestTier) {
            case 1 -> BlockTags.INCORRECT_FOR_STONE_TOOL;
            case 2 -> BlockTags.INCORRECT_FOR_IRON_TOOL;
            case 3 -> BlockTags.INCORRECT_FOR_DIAMOND_TOOL;
            default -> BlockTags.INCORRECT_FOR_NETHERITE_TOOL;
        };
    }

    /** Returns the vanilla {@code mineable/*} tags inferred from an item ID path. */
    static List<TagKey<Block>> mineableTagsForPath(String path) {
        if (matchesToolKind(path, "pickaxe")) {
            return List.of(BlockTags.MINEABLE_WITH_PICKAXE);
        }
        if (isAxePath(path)) {
            return List.of(BlockTags.MINEABLE_WITH_AXE);
        }
        if (matchesToolKind(path, "shovel")) {
            return List.of(BlockTags.MINEABLE_WITH_SHOVEL);
        }
        if (matchesToolKind(path, "hoe")) {
            return List.of(BlockTags.MINEABLE_WITH_HOE);
        }
        return List.of(
            BlockTags.MINEABLE_WITH_PICKAXE,
            BlockTags.MINEABLE_WITH_AXE,
            BlockTags.MINEABLE_WITH_SHOVEL,
            BlockTags.MINEABLE_WITH_HOE
        );
    }

    private static Tool createToolComponent(
        HolderLookup.Provider registries,
        TagKey<Block> incorrectTag,
        List<TagKey<Block>> mineableTags,
        float speed,
        int damagePerBlock,
        boolean canDestroyInCreative
    ) {
        ArrayList<Tool.Rule> rules = new ArrayList<>(1 + mineableTags.size());
        rules.add(Tool.Rule.deniesDrops(registries.getOrThrow(incorrectTag)));
        for (int i = 0; i < mineableTags.size(); i++) {
            rules.add(Tool.Rule.minesAndDrops(registries.getOrThrow(mineableTags.get(i)), speed));
        }
        return new Tool(List.copyOf(rules), 1.0f, damagePerBlock, canDestroyInCreative);
    }

    private static Tool createSwordToolComponent(HolderLookup.Provider registries, float speed, int damagePerBlock) {
        return new Tool(
            List.of(
                Tool.Rule.minesAndDrops(
                    HolderSet.direct(registries.getOrThrow(BlockItemIds.COBWEB.block())),
                    SWORD_COBWEB_SPEED
                ),
                Tool.Rule.overrideSpeed(registries.getOrThrow(BlockTags.SWORD_INSTANTLY_MINES), Float.MAX_VALUE),
                Tool.Rule.overrideSpeed(registries.getOrThrow(BlockTags.SWORD_EFFICIENT), speed)
            ),
            1.0f,
            damagePerBlock,
            false
        );
    }

    private static ItemAttributeModifiers.Builder ensureBuilder(ItemAttributeModifiers.Builder existing) {
        return existing != null ? existing : ItemAttributeModifiers.builder();
    }

    private static String itemPath(String id) {
        if (id == null) {
            return "";
        }
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private static boolean isAxePath(String path) {
        return matchesToolKind(path, "axe");
    }

    private static boolean isShearsPath(String path) {
        return matchesToolKind(path, "shears");
    }

    private static boolean matchesToolKind(String path, String kind) {
        return path.equals(kind) || path.endsWith("_" + kind);
    }

    static java.util.List<Identifier> parseIconCsv(String csv) {
        if (csv == null || csv.isEmpty()) return java.util.List.of();
        java.util.ArrayList<Identifier> out = new java.util.ArrayList<>();
        for (String part : csv.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            Identifier id = Identifier.tryParse(s);
            if (id != null) out.add(id);
        }
        return java.util.List.copyOf(out);
    }
}
