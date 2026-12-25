package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import java.util.ArrayList;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.alchemy.Potion;

/**
 * Dedicated-server-safe registration of {@code MEXT}/{@code MPOT} v1 custom {@link Potion} entries
 * into {@link BuiltInRegistries#POTION} (invoked right after {@code TBL_EFFECT} registration so
 * potions may reference both vanilla and mod-registered {@link MobEffect}s).
 *
 * <p>Registered potions work directly with vanilla potions, splash potions, lingering potions,
 * tipped arrows, {@code 26.4.1} {@code minecraft:brewing} JSON recipes, and
 * {@code WorldRead.potion_list} / {@code potion_id}.
 */
public final class Mc264Potions {
    private Mc264Potions() {}

    /** Registers all decoded {@code MPOT} definitions not already present in {@link BuiltInRegistries#POTION}. */
    public static int registerPotions(McntExtDir.PotionDef[] potions, HostDiagRing diag) {
        if (potions == null || potions.length == 0) {
            return 0;
        }
        int count = 0;
        for (McntExtDir.PotionDef pd : potions) {
            if (pd == null) continue;
            Identifier parsed = Identifier.tryParse(pd.id());
            if (parsed == null) {
                if (diag != null) diag.warn("MPOT_ID", "Skipping invalid potion ID: " + pd.id());
                continue;
            }
            if (BuiltInRegistries.POTION.containsKey(parsed)) {
                continue;
            }
            McntExtDir.PotionEffectDef[] effDefs = pd.effects();
            ArrayList<MobEffectInstance> instances = new ArrayList<>(effDefs.length);
            boolean missingEffect = false;
            for (McntExtDir.PotionEffectDef ef : effDefs) {
                Identifier effId = Identifier.tryParse(ef.effectId());
                Optional<Holder.Reference<MobEffect>> holder = effId != null
                    ? BuiltInRegistries.MOB_EFFECT.get(effId)
                    : Optional.empty();
                if (holder.isEmpty()) {
                    if (diag != null) {
                        diag.warn("MPOT_EFFECT_MISSING",
                            "Skipping potion '" + pd.id() + "': unknown mob effect '" + ef.effectId() + "'");
                    }
                    missingEffect = true;
                    break;
                }
                instances.add(new MobEffectInstance(
                    holder.get(),
                    ef.durationTicks(),
                    ef.amplifier(),
                    ef.ambient(),
                    ef.visible(),
                    ef.showIcon()
                ));
            }
            if (missingEffect) {
                continue;
            }
            String baseName = (pd.baseName() == null || pd.baseName().isEmpty())
                ? parsed.getPath()
                : pd.baseName();
            ResourceKey<Potion> key = ResourceKey.create(Registries.POTION, parsed);
            Potion potion = new Potion(baseName, instances.toArray(new MobEffectInstance[0]));
            Registry.register(BuiltInRegistries.POTION, key, potion);
            count++;
        }
        return count;
    }
}
