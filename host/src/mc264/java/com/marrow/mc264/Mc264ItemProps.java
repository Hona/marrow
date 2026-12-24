package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.references.BlockItemIds;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.enchantment.Repairable;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.component.Weapon;
import net.minecraft.world.level.block.Block;

/**
 * Direct-typed, server-safe builder translating {@link ItemDef88} records into Minecraft
 * {@code 26.4.1} {@link Item.Properties} data components.
 *
 * <p>{@link DataComponents#TOOL} rules are attached through
 * {@link Item.Properties#delayedComponent} (matching vanilla {@code ToolMaterial}) so tag lookups
 * execute when {@code BuiltInRegistries.DATA_COMPONENT_INITIALIZERS} runs after tag binding, never
 * throwing during {@code onBeforeRegistryFreeze}.
 *
 * <p>Because {@link ItemDef88} has no {@code tool_kind_mask} field yet (it lives on
 * {@code BlockDef}), tool mineable tags are inferred from the item path suffix ({@code _pickaxe},
 * {@code _axe}, {@code _shovel}, {@code _hoe}, {@code _shears}) with no mod-ID hardcoding; other
 * {@link ItemDef88#ITEM_TOOL} items with {@code miningSpeed > 1.0f} (multi-tools) receive all four
 * vanilla {@code mineable/*} tags.
 *
 * <p>Ported {@link ItemDef88} records store total melee damage in {@code attackDamage} (for
 * example {@code 7.0} for a diamond-tier sword, {@code 5.0} for a pickaxe, {@code 9.0} for an axe,
 * {@code 1.0} for shears) and the offset from vanilla's {@code 4.0} base in {@code attackSpeed}
 * (for example {@code -2.4}, {@code -2.8}, {@code -3.0}). Vanilla's {@code 1.0} player base attack
 * damage is therefore subtracted when constructing the {@link Item#BASE_ATTACK_DAMAGE_ID}
 * {@code ADD_VALUE} modifier.
 */
public final class Mc264ItemProps {
    /** Vanilla player base {@code minecraft:attack_damage} attribute value. */
    static final double PLAYER_BASE_ATTACK_DAMAGE = 1.0d;
    private static final float SWORD_COBWEB_SPEED = 15.0f;

    private Mc264ItemProps() {
    }

    /** Builds a fresh {@link Item.Properties} populated from {@code it}. */
    public static Item.Properties buildItemProperties(ItemDef88 it, HostDiagRing diag) {
        return applyItemProperties(new Item.Properties(), it, null, diag);
    }

    /** Builds a fresh {@link Item.Properties} populated from {@code it} and optional {@code MITM} {@code meta}. */
    public static Item.Properties buildItemProperties(ItemDef88 it, McntDefs.ItemMeta meta, HostDiagRing diag) {
        return applyItemProperties(new Item.Properties(), it, meta, diag);
    }

    /** Applies all {@link ItemDef88} fields onto {@code props} and returns it. */
    static Item.Properties applyItemProperties(Item.Properties props, ItemDef88 it, HostDiagRing diag) {
        return applyItemProperties(props, it, null, diag);
    }

    /** Applies all {@link ItemDef88} and optional {@link McntDefs.ItemMeta} fields onto {@code props}. */
    static Item.Properties applyItemProperties(
        Item.Properties props,
        ItemDef88 it,
        McntDefs.ItemMeta meta,
        HostDiagRing diag
    ) {
        Objects.requireNonNull(props, "props");
        Objects.requireNonNull(it, "it");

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
        if (it.category == ItemDef88.ITEM_BUCKET && clampedStack == 1) {
            props.craftRemainder(Items.BUCKET);
        }
        if (it.nutrition > 0 || it.category == ItemDef88.ITEM_FOOD) {
            int nutrition = Math.max(0, it.nutrition);
            float saturation = Float.isFinite(it.saturation) && it.saturation > 0.0f ? it.saturation : 0.0f;
            props.food(new FoodProperties.Builder()
                .nutrition(nutrition)
                .saturationModifier(saturation)
                .build());
        }

        ItemAttributeModifiers.Builder attrs = null;
        EquipmentSlot armorSlot = resolveArmorSlot(it.armorSlot);
        if (armorSlot != null) {
            applyEquippable(props, it.id, armorSlot, meta, diag);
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
            if (hasDamage || hasSpeed) {
                if (isWeapon) {
                    props.component(DataComponents.WEAPON, new Weapon(1));
                } else {
                    float disableBlocking = isAxePath(path) ? Weapon.AXE_DISABLES_BLOCKING_FOR_SECONDS : 0.0f;
                    props.component(DataComponents.WEAPON, new Weapon(2, disableBlocking));
                }
            }
        }

        if (attrs != null) {
            props.attributes(attrs.build());
        }

        if (Float.isFinite(it.miningSpeed) && it.miningSpeed > 1.0f) {
            final float speed = it.miningSpeed;
            if (isTool) {
                if (isShearsPath(path)) {
                    props.delayedComponent(DataComponents.TOOL, ShearsItem::createToolProperties);
                } else {
                    final TagKey<Block> incorrectTag = incorrectForHarvestTier(it.harvestTier);
                    final List<TagKey<Block>> mineableTags = mineableTagsForPath(path);
                    props.delayedComponent(
                        DataComponents.TOOL,
                        registries -> createToolComponent(registries, incorrectTag, mineableTags, speed)
                    );
                }
            } else if (isWeapon) {
                props.delayedComponent(
                    DataComponents.TOOL,
                    registries -> createSwordToolComponent(registries, speed)
                );
            }
        }

        if (meta != null && !meta.repairIngredient().isEmpty()) {
            applyRepairable(props, it.id, meta.repairIngredient(), diag);
        }

        return props;
    }

    private static void applyEquippable(
        Item.Properties props,
        String itemId,
        EquipmentSlot slot,
        McntDefs.ItemMeta meta,
        HostDiagRing diag
    ) {
        if (meta == null || (meta.equipAsset().isEmpty() && meta.equipSound().isEmpty())) {
            props.equippable(slot);
            return;
        }
        final Identifier assetId = meta.equipAsset().isEmpty() ? null : Identifier.tryParse(meta.equipAsset());
        if (!meta.equipAsset().isEmpty() && assetId == null && diag != null) {
            diag.warn("MCNT_ITEM_EQUIP_ASSET", "Item " + itemId + " has invalid equip asset ID: " + meta.equipAsset());
        }
        final Identifier soundId = meta.equipSound().isEmpty() ? null : Identifier.tryParse(meta.equipSound());
        if (!meta.equipSound().isEmpty() && soundId == null && diag != null) {
            diag.warn("MCNT_ITEM_EQUIP_SOUND", "Item " + itemId + " has invalid equip sound ID: " + meta.equipSound());
        }
        if (soundId != null) {
            // Delayed so custom TBL_SOUND events registered after TBL_ITEM resolve cleanly.
            props.delayedComponent(DataComponents.EQUIPPABLE, registries -> {
                Equippable.Builder eb = Equippable.builder(slot);
                if (assetId != null) {
                    eb.setAsset(ResourceKey.create(EquipmentAssets.ROOT_ID, assetId));
                }
                registries.lookup(Registries.SOUND_EVENT)
                    .flatMap(reg -> reg.get(ResourceKey.create(Registries.SOUND_EVENT, soundId)))
                    .ifPresent(eb::setEquipSound);
                return eb.build();
            });
        } else if (assetId != null) {
            props.component(
                DataComponents.EQUIPPABLE,
                Equippable.builder(slot).setAsset(ResourceKey.create(EquipmentAssets.ROOT_ID, assetId)).build()
            );
        } else {
            props.equippable(slot);
        }
    }

    private static void applyRepairable(
        Item.Properties props,
        String itemId,
        String ingredient,
        HostDiagRing diag
    ) {
        if (ingredient.startsWith("#")) {
            Identifier tagId = Identifier.tryParse(ingredient.substring(1));
            if (tagId == null) {
                if (diag != null) {
                    diag.warn("MCNT_ITEM_REPAIRABLE", "Item " + itemId + " has invalid repair tag: " + ingredient);
                }
                return;
            }
            props.repairable(TagKey.create(Registries.ITEM, tagId));
            return;
        }
        Identifier targetId = Identifier.tryParse(ingredient);
        if (targetId == null) {
            if (diag != null) {
                diag.warn("MCNT_ITEM_REPAIRABLE", "Item " + itemId + " has invalid repair item: " + ingredient);
            }
            return;
        }
        props.delayedComponent(DataComponents.REPAIRABLE, registries ->
            registries.lookup(Registries.ITEM)
                .flatMap(reg -> reg.get(ResourceKey.create(Registries.ITEM, targetId)))
                .map(holder -> new Repairable(HolderSet.direct(holder)))
                .orElseGet(() -> new Repairable(HolderSet.empty()))
        );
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
        float speed
    ) {
        ArrayList<Tool.Rule> rules = new ArrayList<>(1 + mineableTags.size());
        rules.add(Tool.Rule.deniesDrops(registries.getOrThrow(incorrectTag)));
        for (int i = 0; i < mineableTags.size(); i++) {
            rules.add(Tool.Rule.minesAndDrops(registries.getOrThrow(mineableTags.get(i)), speed));
        }
        return new Tool(List.copyOf(rules), 1.0f, 1, true);
    }

    private static Tool createSwordToolComponent(HolderLookup.Provider registries, float speed) {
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
            2,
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
}
