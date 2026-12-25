package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.RegistryIdsCodec;
import com.marrow.hostcore.RegistryIdsCodec.LineBuffer;
import com.marrow.hostcore.RegistryIdsCodec.RegistryEntry;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;

/**
 * Direct-typed, zero-reflection Minecraft {@code 26.4.1} exporter for {@code MRG1} v1 registry
 * identifier snapshots backing {@code marrow.Data.registry_ids}.
 *
 * <p>Uses only common {@code net.minecraft.core} and {@code net.minecraft.resources} types so it
 * is safe to load and verify on a dedicated server.
 */
final class Mc264RegistryIds {
    static final int STATIC_REGISTRY_COUNT = 10;
    private static final int DYNAMIC_REGISTRY_COUNT = 2;
    private static final byte[] EMPTY_BYTES = new byte[0];

    private Mc264RegistryIds() {}

    /** Captures the current sizes of all 7 exported built-in registries into a fresh array. */
    static int[] captureStaticSizes() {
        return new int[] {
            BuiltInRegistries.ITEM.size(),
            BuiltInRegistries.BLOCK.size(),
            BuiltInRegistries.FLUID.size(),
            BuiltInRegistries.ENTITY_TYPE.size(),
            BuiltInRegistries.MENU.size(),
            BuiltInRegistries.MOB_EFFECT.size(),
            BuiltInRegistries.POTION.size(),
            BuiltInRegistries.ATTRIBUTE.size(),
            BuiltInRegistries.PARTICLE_TYPE.size(),
            BuiltInRegistries.SOUND_EVENT.size()
        };
    }

    /** Returns {@code true} when {@code prev} matches the current 7 built-in registry sizes. */
    static boolean staticSizesMatch(int[] prev) {
        return prev != null
            && prev.length == STATIC_REGISTRY_COUNT
            && prev[0] == BuiltInRegistries.ITEM.size()
            && prev[1] == BuiltInRegistries.BLOCK.size()
            && prev[2] == BuiltInRegistries.FLUID.size()
            && prev[3] == BuiltInRegistries.ENTITY_TYPE.size()
            && prev[4] == BuiltInRegistries.MENU.size()
            && prev[5] == BuiltInRegistries.MOB_EFFECT.size()
            && prev[6] == BuiltInRegistries.POTION.size()
            && prev[7] == BuiltInRegistries.ATTRIBUTE.size()
            && prev[8] == BuiltInRegistries.PARTICLE_TYPE.size()
            && prev[9] == BuiltInRegistries.SOUND_EVENT.size();
    }

    /**
     * Builds the static {@code MRG1} v1 snapshot for the 7 built-in registries
     * ({@code item}, {@code block}, {@code fluid}, {@code entity_type}, {@code menu},
     * {@code mob_effect}, {@code potion}) in exact registry order, including registered Marrow
     * mod entries. Returns {@code null} if no registry could be encoded.
     */
    static byte[] buildStaticMrg1(HostDiagRing diag) {
        int remaining = RegistryIdsCodec.MRG1_MAX_BYTES
            - (RegistryIdsCodec.MRG1_HEADER_BYTES + STATIC_REGISTRY_COUNT * RegistryIdsCodec.MRG1_ENTRY_BYTES);
        List<RegistryEntry> entries = new ArrayList<>(STATIC_REGISTRY_COUNT);
        remaining = appendRegistry(entries, BuiltInRegistries.ITEM, RegistryIdsCodec.REG_ITEM, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.BLOCK, RegistryIdsCodec.REG_BLOCK, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.FLUID, RegistryIdsCodec.REG_FLUID, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.ENTITY_TYPE, RegistryIdsCodec.REG_ENTITY_TYPE, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.MENU, RegistryIdsCodec.REG_MENU, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.MOB_EFFECT, RegistryIdsCodec.REG_MOB_EFFECT, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.POTION, RegistryIdsCodec.REG_POTION, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.ATTRIBUTE, RegistryIdsCodec.REG_ATTRIBUTE, remaining, diag);
        remaining = appendRegistry(entries, BuiltInRegistries.PARTICLE_TYPE, RegistryIdsCodec.REG_PARTICLE_TYPE, remaining, diag);
        appendRegistry(entries, BuiltInRegistries.SOUND_EVENT, RegistryIdsCodec.REG_SOUND_EVENT, remaining, diag);
        if (entries.isEmpty()) {
            return null;
        }
        return RegistryIdsCodec.encode(entries, RegistryIdsCodec.MRG1_MAX_BYTES);
    }

    /**
     * Builds the bounded dynamic {@code MRG1} v1 snapshot for {@code minecraft:enchantment} and
     * {@code minecraft:worldgen/biome} from {@code access} in exact registry order.
     *
     * <p>An oversized or malformed registry (for example from a hostile remote server) is skipped
     * with a warning instead of truncating or exhausting memory. Returns {@code null} when neither
     * registry is present or fits.
     */
    static byte[] buildDynamicMrg1(RegistryAccess access, HostDiagRing diag) {
        if (access == null) {
            return null;
        }
        int remaining = RegistryIdsCodec.MRG1_MAX_DYNAMIC_BYTES
            - (RegistryIdsCodec.MRG1_HEADER_BYTES + DYNAMIC_REGISTRY_COUNT * RegistryIdsCodec.MRG1_ENTRY_BYTES);
        List<RegistryEntry> entries = new ArrayList<>(DYNAMIC_REGISTRY_COUNT);
        Optional<? extends Registry<?>> ench = access.lookup(Registries.ENCHANTMENT);
        if (ench.isPresent()) {
            remaining = appendRegistry(entries, ench.get(), RegistryIdsCodec.REG_ENCHANTMENT, remaining, diag);
        }
        Optional<? extends Registry<?>> biome = access.lookup(Registries.BIOME);
        if (biome.isPresent()) {
            appendRegistry(entries, biome.get(), RegistryIdsCodec.REG_BIOME, remaining, diag);
        }
        if (entries.isEmpty()) {
            return null;
        }
        return RegistryIdsCodec.encode(entries, RegistryIdsCodec.MRG1_MAX_DYNAMIC_BYTES);
    }

    private static <T> int appendRegistry(
        List<RegistryEntry> out,
        Registry<T> reg,
        String regName,
        int remainingBytes,
        HostDiagRing diag
    ) {
        if (reg == null) {
            return remainingBytes;
        }
        byte[] payload = encodeRegistryPayload(reg, regName, remainingBytes, diag);
        if (payload == null) {
            return remainingBytes;
        }
        out.add(new RegistryEntry(Xxh64.hash(regName), payload));
        return remainingBytes - payload.length;
    }

    /**
     * Streams {@code reg.listElements()} (backed by {@code MappedRegistry.byId}, preserving exact
     * raw integer ID / registration order) into a bounded UTF-8 {@code "ns:path\n"} buffer.
     */
    private static <T> byte[] encodeRegistryPayload(
        Registry<T> reg,
        String regName,
        int maxPayloadBytes,
        HostDiagRing diag
    ) {
        int size = reg.size();
        if (size < 0 || size > RegistryIdsCodec.MAX_ENTRIES_PER_REGISTRY) {
            warnSkipped(diag, regName, "entry count " + size + " exceeds cap "
                + RegistryIdsCodec.MAX_ENTRIES_PER_REGISTRY);
            return null;
        }
        if (size == 0) {
            return EMPTY_BYTES;
        }
        if (maxPayloadBytes <= 0) {
            warnSkipped(diag, regName, "no remaining payload budget");
            return null;
        }
        int initCap = (int) Math.min(Math.min((long) size * 28L, (long) maxPayloadBytes), 65_536L);
        LineBuffer lb = new LineBuffer(initCap, maxPayloadBytes, RegistryIdsCodec.MAX_ENTRIES_PER_REGISTRY);
        Iterator<Holder.Reference<T>> it = reg.listElements().iterator();
        while (it.hasNext()) {
            Holder.Reference<T> ref = it.next();
            if (ref == null) {
                continue;
            }
            Optional<ResourceKey<T>> keyOpt = ref.unwrapKey();
            if (keyOpt.isEmpty()) {
                warnSkipped(diag, regName, "unbound holder missing key");
                return null;
            }
            Identifier id = keyOpt.get().identifier();
            if (id == null || !lb.append(id.toString())) {
                warnSkipped(diag, regName, "payload exceeds cap (" + maxPayloadBytes
                    + " B) or contains invalid identifier");
                return null;
            }
        }
        return lb.toByteArray();
    }

    private static void warnSkipped(HostDiagRing diag, String regName, String reason) {
        if (diag != null) {
            diag.warn("REGISTRY_IDS_SKIP", "Skipping registry " + regName + ": " + reason);
        }
    }
}
