package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDisplay;
import net.minecraft.core.Direction;
import net.minecraft.core.Position;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.ProjectileItem;
import net.minecraft.world.level.Level;

/**
 * {@link MarrowItem} subclass implementing vanilla {@link ProjectileItem} for items bound as the
 * {@code default_item_hash} of an {@code ENT_BASE_THROWN_ITEM} entity, enabling native dispenser
 * launch via {@code DispenseBehaviorIds.DEFAULT_PROJECTILE}.
 */
public final class MarrowProjectileItem extends MarrowItem implements ProjectileItem {
    public MarrowProjectileItem(
        int defId,
        int itemFlags,
        Item.Properties properties,
        HostCoreRuntime runtime,
        boolean canNestInContainers,
        int continuousUseTicks,
        ItemUseAnimation useAnimOverride,
        ItemDisplay.BarDef barDef
    ) {
        super(defId, itemFlags, properties, runtime, canNestInContainers, continuousUseTicks, useAnimOverride, barDef);
    }

    @Override
    public Projectile asProjectile(Level level, Position pos, ItemStack stack, Direction direction) {
        ItemStack copy = (stack != null && !stack.isEmpty()) ? stack.copyWithCount(1) : new ItemStack(this);
        MarrowThrownItemEntity proj = Mc264ThrownItem.createForItemHash(itemHash(), level, pos.x(), pos.y(), pos.z(), copy);
        if (proj != null) {
            return proj;
        }
        return new Snowball(level, pos.x(), pos.y(), pos.z(), copy);
    }
}
