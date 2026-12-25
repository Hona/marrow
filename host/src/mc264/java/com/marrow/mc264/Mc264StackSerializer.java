package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.ComponentInternBridge.EnchantmentEntry;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.JavaNbtMutf8;
import com.mojang.serialization.DataResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import net.minecraft.ReportedException;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtAccounterException;
import net.minecraft.nbt.NbtException;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Direct-typed, server-safe Minecraft {@code 26.4.1} {@link ComponentInternBridge.StackSerializer}
 * converting {@link ItemStack} {@link DataComponentPatch} values to and from canonical
 * {@code "MCP1"} v1 bytes without reflection.
 *
 * <p>Every vanilla component stays under its real {@code minecraft:*} {@code MCP1} key (with
 * {@code !minecraft:*} removals mapped to {@link ComponentInternBridge#ENTRY_FLAG_REMOVED}), so
 * {@code packages/game/component/custom_data.blood} treats all vanilla components as host-native
 * siblings and preserves them verbatim. {@code minecraft:custom_data} compounds are serialized as
 * canonical named-root NBT (empty root name, unsigned UTF-8-sorted keys via
 * {@link JavaNbtMutf8#writeNamedCompoundCanonical}), so mod patches already wrapped under
 * {@code "marrow_mcp1"} (or legacy {@code "marrow_{rs,eio,lio,mek}_mcp1"}) round-trip
 * byte-for-byte and hit their original Blood-range {@code meta_id} in
 * {@link ComponentInternBridge}.
 *
 * <p>Raw unwrapped non-{@code minecraft:*} {@code MCP1} entries (and non-NBT
 * {@code minecraft:block_entity_data} payloads) are carried inside
 * {@code DataComponents.CUSTOM_DATA} as a canonical {@code MCP1} {@code TAG_Byte_Array} under
 * {@link #CUSTOM_DATA_RAW_MCP1_TAG} ({@code "marrow:mcp1"}) so they survive world saves, chests,
 * and {@code ItemEntity} drops and unpack back to their exact original {@code MCP1} bytes.
 *
 * <p>This class intentionally keeps no {@code net.minecraft.*} static fields so constructing and
 * installing it before {@code Bootstrap.bootStrap()} never triggers registry initialization.
 */
public final class Mc264StackSerializer implements ComponentInternBridge.StackSerializer<ItemStack> {
    /**
     * Reserved {@code TAG_Byte_Array} field inside {@code minecraft:custom_data} carrying raw
     * unwrapped non-host-native {@code MCP1} entries across vanilla {@link ItemStack} storage.
     */
    public static final String CUSTOM_DATA_RAW_MCP1_TAG = "marrow:mcp1";

    private static final String MINECRAFT_PREFIX = "minecraft:";
    private static final String REMOVED_PREFIX = "!";
    private static final byte CUSTOM_NAME_NBT_PREFIX = 0x00;
    private static final int NBT_MARKER_BYTES = 4;
    private static final int MAX_NBT_DEPTH = 64;
    private static final int MAX_NBT_NODES = 65_536;
    private static final long MAX_NBT_ACCOUNTER_BYTES = 4L * ComponentInternBridge.MAX_PATCH_BYTES;
    private static final byte[] EMPTY_UNNAMED_COMPOUND_NBT = new byte[] { 0x0A, 0x00, 0x00, 0x00 };

    private final Supplier<HolderLookup.Provider> registryAccessSupplier;
    private final LongFunction<Item> itemResolver;
    private final HostDiagRing diagnostics;

    /**
     * Creates a serializer backed by a live {@link HolderLookup.Provider} supplier and item-hash
     * resolver. When {@code registryAccessSupplier} returns {@code null}, built-in registries are
     * used as a fallback.
     */
    public Mc264StackSerializer(
        Supplier<HolderLookup.Provider> registryAccessSupplier,
        LongFunction<Item> itemResolver,
        HostDiagRing diagnostics
    ) {
        this.registryAccessSupplier = Objects.requireNonNull(registryAccessSupplier, "registryAccessSupplier");
        this.itemResolver = Objects.requireNonNull(itemResolver, "itemResolver");
        this.diagnostics = diagnostics;
    }

    /**
     * Encodes {@code stack}'s {@link DataComponentPatch} into canonical {@code "MCP1"} v1 bytes.
     *
     * <p>Returns the 12-byte empty {@code "MCP1"} patch when {@code stack} is {@code null}, empty,
     * or has an empty patch. Fails closed by throwing {@link IllegalArgumentException} on codec
     * errors, malformed {@link #CUSTOM_DATA_RAW_MCP1_TAG} envelopes, or payloads exceeding
     * {@link ComponentInternBridge#MAX_PATCH_BYTES}; never returns {@code null} on error because
     * {@link ComponentInternBridge#internStack} treats {@code null} as {@code META_ID_EMPTY}.
     */
    @Override
    public byte[] encodeComponents(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return ComponentInternBridge.emptyPatchBytes();
        }
        DataComponentPatch patch = stack.getComponentsPatch();
        if (patch.isEmpty()) {
            return ComponentInternBridge.emptyPatchBytes();
        }
        String invalid = validateForEncode(stack);
        if (invalid != null) {
            throw new IllegalArgumentException("ItemStack failed validateStrict: " + invalid);
        }
        return encodePatch(patch);
    }

    /**
     * Validates {@code stack}'s item-plus-component invariants at count {@code 1} so encoding
     * matches {@link #decodeStack}'s {@link ItemStack#validateStrict} gate (rejecting broken items,
     * {@code MAX_DAMAGE} with {@code MAX_STACK_SIZE > 1}, and invalid container/bundle contents)
     * without rejecting solely on stack count. Returns {@code null} when valid, or an error message.
     */
    static String validateForEncode(ItemStack stack) {
        ItemStack probe = stack.getCount() == 1 ? stack : stack.copyWithCount(1);
        DataResult<ItemStack> validated = ItemStack.validateStrict(probe);
        return validated.error().map(DataResult.Error::message).orElse(null);
    }

    /**
     * Encodes {@code patch} into canonical {@code "MCP1"} v1 bytes, throwing
     * {@link IllegalArgumentException} if encoding fails or exceeds {@code MCP1} bounds.
     */
    public byte[] encodePatch(DataComponentPatch patch) {
        if (patch == null || patch.isEmpty()) {
            return ComponentInternBridge.emptyPatchBytes();
        }
        if (patch.size() > ComponentInternBridge.MAX_PATCH_ENTRIES) {
            throw new IllegalArgumentException(
                "DataComponentPatch exceeds MAX_PATCH_ENTRIES: " + patch.size());
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, resolveRegistryAccess());
        DataResult<Tag> encoded = DataComponentPatch.CODEC.encodeStart(ops, patch);
        Tag root = encoded.result().orElse(null);
        if (!(root instanceof CompoundTag patchTag)) {
            String err = encoded.error().map(DataResult.Error::message).orElse("non-compound result");
            throw new IllegalArgumentException("DataComponentPatch.CODEC encode failed: " + err);
        }
        if (patchTag.isEmpty()) {
            return ComponentInternBridge.emptyPatchBytes();
        }

        int remaining = ComponentInternBridge.MAX_PATCH_BYTES - ComponentInternBridge.PATCH_HEADER_BYTES;
        List<ComponentEntry> entries = new ArrayList<>(patchTag.size());
        for (Map.Entry<String, Tag> entry : patchTag.entrySet()) {
            String rawKey = entry.getKey();
            if (rawKey == null || rawKey.isEmpty()) {
                throw new IllegalArgumentException("DataComponentPatch contains an empty key");
            }
            if (rawKey.startsWith(REMOVED_PREFIX)) {
                String keyId = rawKey.substring(REMOVED_PREFIX.length());
                remaining = consumeEntryHeader(keyId, remaining);
                entries.add(ComponentEntry.removed(keyId));
                continue;
            }
            Tag value = entry.getValue();
            if (ComponentInternBridge.KEY_CUSTOM_DATA.equals(rawKey)) {
                if (!(value instanceof CompoundTag cdTag)) {
                    throw new IllegalArgumentException("minecraft:custom_data did not encode as CompoundTag");
                }
                remaining = appendCustomDataEntries(cdTag, patchTag, entries, remaining);
                continue;
            }
            remaining = consumeEntryHeader(rawKey, remaining);
            byte[] payload = encodeVanillaValue(rawKey, value, remaining);
            if (payload.length > remaining) {
                throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
            }
            remaining -= payload.length;
            entries.add(ComponentEntry.present(rawKey, payload));
        }

        if (entries.size() > ComponentInternBridge.MAX_PATCH_ENTRIES) {
            throw new IllegalArgumentException(
                "Encoded MCP1 patch exceeds MAX_PATCH_ENTRIES: " + entries.size());
        }
        byte[] out = ComponentInternBridge.encodePatchChecked(entries);
        if (out == null) {
            throw new IllegalArgumentException("Encoded MCP1 patch failed canonical bounds check");
        }
        return out;
    }

    @Override
    public ItemStack decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
        if (itemHash == 0L || count <= 0) {
            return null;
        }
        Item item = itemResolver.apply(itemHash);
        return decodeStack(item, count, metaId, canonicalMcp1);
    }

    /**
     * Reconstructs and strictly validates an {@link ItemStack} for an already-resolved
     * {@link Item}, returning {@code null} if {@code canonicalMcp1} is malformed, oversized,
     * unresolvable against the active registries, or violates {@link ItemStack#validateStrict}.
     */
    public ItemStack decodeStack(Item item, int count, int metaId, byte[] canonicalMcp1) {
        if (item == null || item == Items.AIR || count <= 0) {
            return null;
        }
        DataComponentPatch patch = decodePatch(canonicalMcp1);
        if (patch == null) {
            return null;
        }
        ItemStack stack = new ItemStack(item, count);
        if (!patch.isEmpty()) {
            stack.applyComponents(patch);
        }
        DataResult<ItemStack> validated = ItemStack.validateStrict(stack);
        if (validated.error().isPresent()) {
            warn(
                "MCP1_INVALID_STACK",
                "Rejected decoded stack metaId=0x" + Integer.toHexString(metaId)
                    + ": " + validated.error().get().message()
            );
            return null;
        }
        return stack;
    }

    /**
     * Decodes canonical {@code "MCP1"} v1 bytes into a {@link DataComponentPatch}, or returns
     * {@code null} on malformed, oversized, or unresolvable input.
     */
    public DataComponentPatch decodePatch(byte[] canonicalMcp1) {
        if (canonicalMcp1 == null || canonicalMcp1.length > ComponentInternBridge.MAX_PATCH_BYTES) {
            warn("MCP1_DECODE_BOUNDS", "Rejected null or oversized MCP1 patch");
            return null;
        }
        if (canonicalMcp1.length == 0
            || ComponentInternBridge.isEmptyCanonicalPatch(canonicalMcp1, 0, canonicalMcp1.length)) {
            return DataComponentPatch.EMPTY;
        }
        List<ComponentEntry> entries =
            ComponentInternBridge.decodePatch(canonicalMcp1, 0, canonicalMcp1.length);
        if (entries == null) {
            warn("MCP1_DECODE_BAD", "Rejected non-canonical MCP1 patch len=" + canonicalMcp1.length);
            return null;
        }

        NbtAccounter accounter = new NbtAccounter(MAX_NBT_ACCOUNTER_BYTES, MAX_NBT_DEPTH);
        CompoundTag patchTag = new CompoundTag();
        List<ComponentEntry> rawModEntries = null;
        CompoundTag explicitCustomData = null;
        boolean customDataRemoved = false;

        for (int i = 0; i < entries.size(); i++) {
            ComponentEntry e = entries.get(i);
            String keyId = e.keyId();
            if (!keyId.startsWith(MINECRAFT_PREFIX)) {
                if (rawModEntries == null) {
                    rawModEntries = new ArrayList<>();
                }
                rawModEntries.add(e);
                continue;
            }
            if (e.isRemoved()) {
                if (ComponentInternBridge.KEY_CUSTOM_DATA.equals(keyId)) {
                    customDataRemoved = true;
                }
                patchTag.put(REMOVED_PREFIX + keyId, new CompoundTag());
                continue;
            }
            byte[] payload = e.payload();
            if (ComponentInternBridge.KEY_CUSTOM_DATA.equals(keyId)) {
                CompoundTag cd = readNamedCompoundBounded(payload, 0, payload.length, accounter);
                if (cd == null) {
                    warn("MCP1_DECODE_CUSTOM_DATA", "Rejected malformed or oversized minecraft:custom_data NBT");
                    return null;
                }
                if (cd.contains(CUSTOM_DATA_RAW_MCP1_TAG)) {
                    warn(
                        "MCP1_DECODE_RESERVED_TAG",
                        "Rejected minecraft:custom_data containing reserved " + CUSTOM_DATA_RAW_MCP1_TAG
                    );
                    return null;
                }
                explicitCustomData = cd;
                continue;
            }
            if (ComponentInternBridge.KEY_BLOCK_ENTITY_DATA.equals(keyId)) {
                CompoundTag be;
                try {
                    be = probeBlockEntityCompound(payload, accounter);
                } catch (NbtAccounterException ex) {
                    warn("MCP1_DECODE_BOUNDS", "minecraft:block_entity_data exceeded NBT quota");
                    return null;
                }
                if (be == null) {
                    // Matches custom_data.blood: non-NBT block_entity_data is non-host-native.
                    if (rawModEntries == null) {
                        rawModEntries = new ArrayList<>();
                    }
                    rawModEntries.add(e);
                } else {
                    patchTag.put(keyId, be);
                }
                continue;
            }
            Tag decoded = decodeVanillaValue(keyId, payload, accounter);
            if (decoded == null) {
                warn("MCP1_DECODE_ENTRY", "Failed decoding MCP1 entry '" + keyId + "'");
                return null;
            }
            patchTag.put(keyId, decoded);
        }

        if (rawModEntries != null && !rawModEntries.isEmpty()) {
            if (customDataRemoved) {
                warn(
                    "MCP1_DECODE_CUSTOM_DATA_CONFLICT",
                    "Cannot combine !minecraft:custom_data with unwrapped mod MCP1 entries"
                );
                return null;
            }
            CompoundTag cd = explicitCustomData != null ? explicitCustomData : new CompoundTag();
            if (explicitCustomData != null && explicitCustomData.isEmpty()) {
                rawModEntries.add(ComponentEntry.present(
                    ComponentInternBridge.KEY_CUSTOM_DATA, EMPTY_UNNAMED_COMPOUND_NBT));
            }
            byte[] inner = ComponentInternBridge.encodePatchChecked(rawModEntries);
            if (inner == null) {
                warn("MCP1_DECODE_WRAP_FAIL", "Failed encoding unwrapped mod MCP1 envelope");
                return null;
            }
            cd.putByteArray(CUSTOM_DATA_RAW_MCP1_TAG, inner);
            patchTag.put(ComponentInternBridge.KEY_CUSTOM_DATA, cd);
        } else if (explicitCustomData != null) {
            patchTag.put(ComponentInternBridge.KEY_CUSTOM_DATA, explicitCustomData);
        }

        if (patchTag.isEmpty()) {
            return DataComponentPatch.EMPTY;
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, resolveRegistryAccess());
        DataResult<DataComponentPatch> parsed = DataComponentPatch.CODEC.parse(ops, patchTag);
        DataComponentPatch result = parsed.result().orElse(null);
        if (result == null) {
            String err = parsed.error().map(DataResult.Error::message).orElse("unknown error");
            warn("MCP1_DECODE_CODEC", "DataComponentPatch.CODEC parse failed: " + err);
            return null;
        }
        return result;
    }

    private HolderLookup.Provider resolveRegistryAccess() {
        HolderLookup.Provider provider = registryAccessSupplier.get();
        if (provider != null) {
            return provider;
        }
        return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    private static int appendCustomDataEntries(
        CompoundTag cdTag,
        CompoundTag outerPatchTag,
        List<ComponentEntry> out,
        int remaining
    ) {
        if (!cdTag.contains(CUSTOM_DATA_RAW_MCP1_TAG)) {
            remaining = consumeEntryHeader(ComponentInternBridge.KEY_CUSTOM_DATA, remaining);
            byte[] nbt = encodeCanonicalNamedCompound(cdTag, remaining);
            out.add(ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, nbt));
            return remaining - nbt.length;
        }
        Tag rawTag = cdTag.get(CUSTOM_DATA_RAW_MCP1_TAG);
        if (!(rawTag instanceof ByteArrayTag bat)) {
            throw new IllegalArgumentException(CUSTOM_DATA_RAW_MCP1_TAG + " must be a TAG_Byte_Array");
        }
        byte[] innerBytes = bat.getAsByteArray();
        if (innerBytes.length == 0
            || innerBytes.length > ComponentInternBridge.MAX_PATCH_BYTES
            || ComponentInternBridge.isEmptyCanonicalPatch(innerBytes, 0, innerBytes.length)) {
            throw new IllegalArgumentException(CUSTOM_DATA_RAW_MCP1_TAG + " is empty or oversized");
        }
        List<ComponentEntry> innerEntries =
            ComponentInternBridge.decodePatch(innerBytes, 0, innerBytes.length);
        if (innerEntries == null || innerEntries.isEmpty()) {
            throw new IllegalArgumentException(CUSTOM_DATA_RAW_MCP1_TAG + " is not valid canonical MCP1");
        }
        CompoundTag stripped = cdTag.copy();
        stripped.remove(CUSTOM_DATA_RAW_MCP1_TAG);

        boolean preserveEmptyCustomData = false;
        boolean hasWrapped = false;
        for (int i = 0; i < innerEntries.size(); i++) {
            ComponentEntry ie = innerEntries.get(i);
            String ik = ie.keyId();
            byte[] ip = ie.payload();
            if (!ie.isRemoved()
                && stripped.isEmpty()
                && ComponentInternBridge.KEY_CUSTOM_DATA.equals(ik)
                && Arrays.equals(ip, EMPTY_UNNAMED_COMPOUND_NBT)) {
                preserveEmptyCustomData = true;
                continue;
            }
            if (!isRawWrappedEntry(ie, ip)
                || outerPatchTag.contains(ik)
                || outerPatchTag.contains(REMOVED_PREFIX + ik)) {
                throw new IllegalArgumentException(
                    "Disallowed or colliding entry '" + ik + "' inside " + CUSTOM_DATA_RAW_MCP1_TAG);
            }
            remaining = consumeEntryHeader(ik, remaining);
            if (ip.length > remaining) {
                throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
            }
            remaining -= ip.length;
            out.add(ie);
            hasWrapped = true;
        }
        if (!hasWrapped) {
            throw new IllegalArgumentException(CUSTOM_DATA_RAW_MCP1_TAG + " contained no wrapped entries");
        }
        if (!stripped.isEmpty()) {
            remaining = consumeEntryHeader(ComponentInternBridge.KEY_CUSTOM_DATA, remaining);
            byte[] nbt = encodeCanonicalNamedCompound(stripped, remaining);
            out.add(ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, nbt));
            remaining -= nbt.length;
        } else if (preserveEmptyCustomData) {
            remaining = consumeEntryHeader(ComponentInternBridge.KEY_CUSTOM_DATA, remaining);
            if (EMPTY_UNNAMED_COMPOUND_NBT.length > remaining) {
                throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
            }
            out.add(ComponentEntry.present(
                ComponentInternBridge.KEY_CUSTOM_DATA, EMPTY_UNNAMED_COMPOUND_NBT));
            remaining -= EMPTY_UNNAMED_COMPOUND_NBT.length;
        }
        return remaining;
    }

    private static boolean isRawWrappedEntry(ComponentEntry entry, byte[] payload) {
        String keyId = entry.keyId();
        if (!keyId.startsWith(MINECRAFT_PREFIX)) {
            return true;
        }
        if (entry.isRemoved() || !ComponentInternBridge.KEY_BLOCK_ENTITY_DATA.equals(keyId)) {
            return false;
        }
        try {
            return probeBlockEntityCompound(
                payload, new NbtAccounter(MAX_NBT_ACCOUNTER_BYTES, MAX_NBT_DEPTH)) == null;
        } catch (NbtAccounterException ex) {
            return false;
        }
    }

    private static byte[] encodeVanillaValue(String keyId, Tag value, int maxBytes) {
        if (value == null || value == EndTag.INSTANCE) {
            throw new IllegalArgumentException("Null or END tag for component '" + keyId + "'");
        }
        if (ComponentInternBridge.KEY_DAMAGE.equals(keyId)
            || ComponentInternBridge.KEY_MAX_DAMAGE.equals(keyId)
            || ComponentInternBridge.KEY_DYED_COLOR.equals(keyId)) {
            if (value instanceof IntTag it) {
                return requireFits(ComponentInternBridge.encodeI32Payload(it.value()), maxBytes);
            }
            throw new IllegalArgumentException("Expected IntTag for '" + keyId + "'");
        }
        if (ComponentInternBridge.KEY_UNBREAKABLE.equals(keyId)) {
            if (value instanceof CompoundTag ct && ct.isEmpty()) {
                return requireFits(ComponentInternBridge.encodeBoolPayload(true), maxBytes);
            }
            throw new IllegalArgumentException("Expected empty CompoundTag for '" + keyId + "'");
        }
        if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(keyId)
            || ComponentInternBridge.KEY_ITEM_NAME.equals(keyId)) {
            if (value instanceof StringTag st && st.value().indexOf('\0') < 0) {
                String text = st.value();
                if (hasLoneSurrogate(text)) {
                    throw new IllegalArgumentException("Lone surrogate in minecraft:custom_name");
                }
                return requireFits(text.getBytes(StandardCharsets.UTF_8), maxBytes);
            }
            if (maxBytes < 2) {
                throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
            }
            byte[] tagged = encodeCanonicalAnyTag(value, maxBytes - 1);
            byte[] out = new byte[1 + tagged.length];
            out[0] = CUSTOM_NAME_NBT_PREFIX;
            System.arraycopy(tagged, 0, out, 1, tagged.length);
            return out;
        }
        if (ComponentInternBridge.KEY_LORE.equals(keyId)) {
            if (!(value instanceof ListTag lt)) {
                throw new IllegalArgumentException("Expected ListTag for minecraft:lore");
            }
            if (lt.size() <= ComponentInternBridge.MAX_LORE_LINES && isAllPlainStrings(lt)) {
                List<String> lines = new ArrayList<>(lt.size());
                for (int i = 0; i < lt.size(); i++) {
                    lines.add(((StringTag) lt.get(i)).value());
                }
                byte[] encoded = ComponentInternBridge.encodeLorePayload(lines);
                if (encoded == null) {
                    throw new IllegalArgumentException("Failed encoding minecraft:lore payload");
                }
                return requireFits(encoded, maxBytes);
            }
            if (maxBytes <= NBT_MARKER_BYTES) {
                throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
            }
            return prependNbtMarker(encodeCanonicalAnyTag(lt, maxBytes - NBT_MARKER_BYTES));
        }
        if (ComponentInternBridge.KEY_ENCHANTMENTS.equals(keyId)
            || ComponentInternBridge.KEY_STORED_ENCHANTMENTS.equals(keyId)) {
            if (!(value instanceof CompoundTag ct)) {
                throw new IllegalArgumentException("Expected CompoundTag for '" + keyId + "'");
            }
            if (ct.size() <= ComponentInternBridge.MAX_ENCHANTMENTS && isAllIntEntries(ct)) {
                List<EnchantmentEntry> list = new ArrayList<>(ct.size());
                for (Map.Entry<String, Tag> e : ct.entrySet()) {
                    list.add(EnchantmentEntry.named(e.getKey(), ((IntTag) e.getValue()).value()));
                }
                byte[] encoded = ComponentInternBridge.encodeEnchantmentsPayload(list);
                if (encoded == null) {
                    throw new IllegalArgumentException("Failed encoding '" + keyId + "' payload");
                }
                return requireFits(encoded, maxBytes);
            }
            if (maxBytes <= NBT_MARKER_BYTES) {
                throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
            }
            return prependNbtMarker(encodeCanonicalNamedCompound(ct, maxBytes - NBT_MARKER_BYTES));
        }
        if (ComponentInternBridge.KEY_BLOCK_ENTITY_DATA.equals(keyId)) {
            if (!(value instanceof CompoundTag ct)) {
                throw new IllegalArgumentException("Expected CompoundTag for minecraft:block_entity_data");
            }
            return encodeCanonicalNamedCompound(ct, maxBytes);
        }
        if (value instanceof CompoundTag ct) {
            return encodeCanonicalNamedCompound(ct, maxBytes);
        }
        return encodeCanonicalAnyTag(value, maxBytes);
    }

    private static Tag decodeVanillaValue(String keyId, byte[] payload, NbtAccounter accounter) {
        if (payload == null || payload.length > ComponentInternBridge.MAX_PAYLOAD_BYTES) {
            return null;
        }
        if (ComponentInternBridge.KEY_DAMAGE.equals(keyId)
            || ComponentInternBridge.KEY_MAX_DAMAGE.equals(keyId)
            || ComponentInternBridge.KEY_DYED_COLOR.equals(keyId)) {
            Integer v = ComponentInternBridge.decodeI32Payload(payload);
            return v != null ? IntTag.valueOf(v.intValue()) : null;
        }
        if (ComponentInternBridge.KEY_UNBREAKABLE.equals(keyId)) {
            Boolean b = ComponentInternBridge.decodeBoolPayload(payload);
            if (b != null) {
                return b.booleanValue() ? new CompoundTag() : null;
            }
            CompoundTag ct = readNamedCompoundBounded(payload, 0, payload.length, accounter);
            return (ct != null && ct.isEmpty()) ? ct : null;
        }
        if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(keyId)
            || ComponentInternBridge.KEY_ITEM_NAME.equals(keyId)) {
            if (payload.length > 0 && payload[0] == CUSTOM_NAME_NBT_PREFIX) {
                return readAnyTagBounded(payload, 1, payload.length - 1, accounter);
            }
            if (!ComponentInternBridge.isValidUtf8(payload, 0, payload.length)) {
                return null;
            }
            return StringTag.valueOf(new String(payload, StandardCharsets.UTF_8));
        }
        if (ComponentInternBridge.KEY_LORE.equals(keyId)) {
            if (hasNbtMarker(payload)) {
                Tag t = readAnyTagBounded(payload, NBT_MARKER_BYTES, payload.length - NBT_MARKER_BYTES, accounter);
                return t instanceof ListTag ? t : null;
            }
            List<String> lines = ComponentInternBridge.decodeLorePayload(payload);
            if (lines == null) {
                return null;
            }
            ListTag lt = new ListTag();
            for (int i = 0; i < lines.size(); i++) {
                lt.add(StringTag.valueOf(lines.get(i)));
            }
            return lt;
        }
        if (ComponentInternBridge.KEY_ENCHANTMENTS.equals(keyId)
            || ComponentInternBridge.KEY_STORED_ENCHANTMENTS.equals(keyId)) {
            if (hasNbtMarker(payload)) {
                return readNamedCompoundBounded(
                    payload, NBT_MARKER_BYTES, payload.length - NBT_MARKER_BYTES, accounter);
            }
            List<EnchantmentEntry> list = ComponentInternBridge.decodeEnchantmentsPayload(payload);
            if (list == null) {
                return null;
            }
            CompoundTag ct = new CompoundTag();
            for (int i = 0; i < list.size(); i++) {
                EnchantmentEntry ee = list.get(i);
                if (!ee.isNamed()) {
                    return null;
                }
                ct.put(ee.namedId(), IntTag.valueOf(ee.level()));
            }
            return ct;
        }
        if (payload.length == 0) {
            return null;
        }
        if (payload[0] == Tag.TAG_COMPOUND) {
            return readNamedCompoundBounded(payload, 0, payload.length, accounter);
        }
        return readAnyTagBounded(payload, 0, payload.length, accounter);
    }

    static byte[] encodeCanonicalNamedCompound(CompoundTag tag, int maxBytes) {
        int limit = Math.min(maxBytes, ComponentInternBridge.MAX_PAYLOAD_BYTES);
        if (limit < EMPTY_UNNAMED_COMPOUND_NBT.length) {
            throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
        }
        if (tag.isEmpty()) {
            return EMPTY_UNNAMED_COMPOUND_NBT;
        }
        BoundedByteArrayOutputStream baos = new BoundedByteArrayOutputStream(limit);
        try (DataOutputStream dos = new DataOutputStream(baos)) {
            // Use writeUnnamedTag instead of NbtIo.write so strings > 65,535 MUTF-8 bytes throw
            // UTFDataFormatException rather than being silently replaced with "" by
            // StringFallbackDataOutput.
            NbtIo.writeUnnamedTag(tag, dos);
            dos.flush();
            byte[] raw = baos.toByteArray();
            JavaNbtMutf8.CompoundTag parsed = JavaNbtMutf8.readNamedCompoundEntry(
                raw, 0, raw.length, MAX_NBT_DEPTH, MAX_NBT_NODES, limit).tag();
            byte[] canonical = JavaNbtMutf8.writeNamedCompoundCanonical(parsed);
            return requireFits(canonical, limit);
        } catch (IOException | NbtException | ReportedException ex) {
            throw new IllegalArgumentException("Failed encoding canonical NBT compound: " + ex.getMessage(), ex);
        }
    }

    private static byte[] encodeCanonicalAnyTag(Tag tag, int maxBytes) {
        int limit = Math.min(maxBytes, ComponentInternBridge.MAX_PAYLOAD_BYTES);
        if (limit < 1) {
            throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
        }
        BoundedByteArrayOutputStream baos = new BoundedByteArrayOutputStream(limit);
        try (DataOutputStream dos = new DataOutputStream(baos)) {
            NbtIo.writeAnyTag(tag, dos);
            dos.flush();
            byte[] raw = baos.toByteArray();
            JavaNbtMutf8.Tag parsed = JavaNbtMutf8.readTagged(
                raw, 0, raw.length, MAX_NBT_DEPTH, MAX_NBT_NODES);
            byte[] canonical = JavaNbtMutf8.writeTagged(parsed, true);
            return requireFits(canonical, limit);
        } catch (IOException | NbtException | ReportedException ex) {
            throw new IllegalArgumentException("Failed encoding canonical NBT tag: " + ex.getMessage(), ex);
        }
    }

    /**
     * Parses a {@code minecraft:block_entity_data} payload against a probe bounded by the remaining
     * shared {@code accounter} quota so non-NBT binary blobs return {@code null} without leaving
     * dirty depth on {@code accounter}, while quota/depth exhaustion throws
     * {@link NbtAccounterException} so callers fail closed instead of wrapping an NBT bomb.
     */
    private static CompoundTag probeBlockEntityCompound(byte[] raw, NbtAccounter accounter) {
        if (raw == null || raw.length < EMPTY_UNNAMED_COMPOUND_NBT.length
            || raw.length > ComponentInternBridge.MAX_PAYLOAD_BYTES
            || raw[0] != Tag.TAG_COMPOUND) {
            return null;
        }
        long remainingQuota = Math.max(0L, MAX_NBT_ACCOUNTER_BYTES - accounter.getUsage());
        NbtAccounter probe = new NbtAccounter(remainingQuota, MAX_NBT_DEPTH);
        ByteArrayInputStream bais = new ByteArrayInputStream(raw);
        DataInputStream dis = new DataInputStream(bais);
        try {
            CompoundTag tag = NbtIo.read(dis, probe);
            if (bais.available() != 0) {
                return null;
            }
            accounter.accountBytes(probe.getUsage());
            return tag;
        } catch (NbtAccounterException ex) {
            throw ex;
        } catch (IOException | NbtException | ReportedException | IllegalArgumentException ex) {
            if (ex.getCause() instanceof NbtAccounterException nae) {
                throw nae;
            }
            return null;
        }
    }

    private static CompoundTag readNamedCompoundBounded(
        byte[] raw, int off, int len, NbtAccounter accounter
    ) {
        if (raw == null || off < 0 || len < EMPTY_UNNAMED_COMPOUND_NBT.length
            || len > ComponentInternBridge.MAX_PAYLOAD_BYTES || off > raw.length - len
            || raw[off] != Tag.TAG_COMPOUND) {
            return null;
        }
        ByteArrayInputStream bais = new ByteArrayInputStream(raw, off, len);
        DataInputStream dis = new DataInputStream(bais);
        try {
            CompoundTag tag = NbtIo.read(dis, accounter);
            return bais.available() == 0 ? tag : null;
        } catch (IOException | NbtException | ReportedException | IllegalArgumentException ex) {
            return null;
        }
    }

    private static Tag readAnyTagBounded(byte[] raw, int off, int len, NbtAccounter accounter) {
        if (raw == null || off < 0 || len < 1
            || len > ComponentInternBridge.MAX_PAYLOAD_BYTES || off > raw.length - len) {
            return null;
        }
        ByteArrayInputStream bais = new ByteArrayInputStream(raw, off, len);
        DataInputStream dis = new DataInputStream(bais);
        try {
            Tag tag = NbtIo.readAnyTag(dis, accounter);
            if (tag == null || tag == EndTag.INSTANCE || bais.available() != 0) {
                return null;
            }
            return tag;
        } catch (IOException | NbtException | ReportedException | IllegalArgumentException ex) {
            return null;
        }
    }

    private static int consumeEntryHeader(String keyId, int remaining) {
        if (keyId == null || keyId.isEmpty() || hasLoneSurrogate(keyId)) {
            throw new IllegalArgumentException("Invalid MCP1 component key");
        }
        int keyLen = keyId.getBytes(StandardCharsets.UTF_8).length;
        if (keyLen > ComponentInternBridge.MAX_KEY_BYTES) {
            throw new IllegalArgumentException("MCP1 component key exceeds MAX_KEY_BYTES: " + keyLen);
        }
        int overhead = ComponentInternBridge.PATCH_ENTRY_HEADER_BYTES + keyLen;
        if (overhead > remaining) {
            throw new IllegalArgumentException("Encoded MCP1 patch exceeds MAX_PATCH_BYTES");
        }
        return remaining - overhead;
    }

    private static byte[] requireFits(byte[] bytes, int maxBytes) {
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException(
                "Encoded MCP1 entry exceeds remaining budget: " + bytes.length + " > " + maxBytes);
        }
        return bytes;
    }

    private static boolean isAllPlainStrings(ListTag list) {
        for (int i = 0; i < list.size(); i++) {
            Tag elem = list.get(i);
            if (!(elem instanceof StringTag st) || hasLoneSurrogate(st.value())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAllIntEntries(CompoundTag tag) {
        for (Map.Entry<String, Tag> e : tag.entrySet()) {
            if (hasLoneSurrogate(e.getKey()) || !(e.getValue() instanceof IntTag)) {
                return false;
            }
        }
        return true;
    }

    private static byte[] prependNbtMarker(byte[] body) {
        byte[] out = new byte[NBT_MARKER_BYTES + body.length];
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xFF;
        out[2] = (byte) 0xFF;
        out[3] = (byte) 0xFF;
        System.arraycopy(body, 0, out, NBT_MARKER_BYTES, body.length);
        return out;
    }

    private static boolean hasNbtMarker(byte[] payload) {
        return payload.length > NBT_MARKER_BYTES
            && payload[0] == (byte) 0xFF
            && payload[1] == (byte) 0xFF
            && payload[2] == (byte) 0xFF
            && payload[3] == (byte) 0xFF;
    }

    private static boolean hasLoneSurrogate(String s) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= n || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    private void warn(String code, String message) {
        if (diagnostics != null) {
            diagnostics.warn(code, message);
        }
    }

    private static final class BoundedByteArrayOutputStream extends ByteArrayOutputStream {
        private final int maxBytes;

        BoundedByteArrayOutputStream(int maxBytes) {
            super(Math.min(Math.max(64, maxBytes), 256));
            this.maxBytes = maxBytes;
        }

        @Override
        public void write(int b) {
            if (count >= maxBytes) {
                throw new IllegalArgumentException("NBT payload exceeds max bytes: " + maxBytes);
            }
            super.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (len > maxBytes - count) {
                throw new IllegalArgumentException("NBT payload exceeds max bytes: " + maxBytes);
            }
            super.write(b, off, len);
        }
    }
}
