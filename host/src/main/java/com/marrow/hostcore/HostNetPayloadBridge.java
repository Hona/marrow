package com.marrow.hostcore;

import com.marrow.hostcore.MarrowPayloadFactory.PayloadClasses;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Pure Java 8, {@link SymbolTable}-driven custom payload networking bridge wiring
 * {@link MarrowPayloadFactory} for Minecraft {@code 1.21.1} and {@code 26.1.2} C2S/S2C packets
 * ({@link HostAbi#CMD_NET_SEND}).
 *
 * <p>All Minecraft classes, constructors, and methods are resolved once during
 * {@link #bind(int, SymbolTable, ClassLoader, HostDiagRing)} using canonical Mojang internal names
 * and bound as {@link MethodHandle} instances via {@link MethodHandles#publicLookup()}. Zero
 * obfuscated literals, OpenGL bindings, or third-party loader references appear in this class.
 *
 * <p>On Minecraft {@code 1.21.1} and {@code 26.1.2}, vanilla {@code DiscardedPayload} stores only
 * the channel identifier and discards payload bytes on decode while writing zero bytes on encode.
 * This bridge instead instantiates the loader-scoped {@code MarrowRawPayload} and
 * {@code MarrowRawPayloadCodec} pair created by
 * {@link MarrowPayloadFactory#definePayloadClasses(ClassLoader, SymbolTable)}, preserving raw
 * bytes up to {@link #MAX_PAYLOAD_BYTES} ({@code 130,816} bytes, matching
 * {@link HostAbi#PACKET_MAX_PAYLOAD_BYTES} plus the 16-byte {@code marrow:raw} header).
 *
 * <h2>Vanilla {@code STREAM_CODEC} Registration Notes ({@code 1.21.1} &amp; {@code 26.1.2})</h2>
 * <p>Verified via read-only {@code javap} against the official {@code 1.21.1} and {@code 26.1.2}
 * client JARs:
 * <ul>
 *   <li>{@code CustomPacketPayload.codec(FallbackProvider, List)} collects the supplied
 *       {@code TypeAndCodec} entries with {@code Collectors.toUnmodifiableMap(tc -> tc.type().id(),
 *       TypeAndCodec::codec)} into an unmodifiable {@code Map} keyed by {@code ResourceLocation}
 *       ({@code 1.21.1}) or {@code Identifier} ({@code 26.1.2}), and passes that map plus the
 *       {@code FallbackProvider} into an anonymous {@code StreamCodec} ({@code CustomPacketPayload$1}).</li>
 *   <li>{@code ClientboundCustomPayloadPacket.GAMEPLAY_STREAM_CODEC},
 *       {@code ClientboundCustomPayloadPacket.CONFIG_STREAM_CODEC}, and
 *       {@code ServerboundCustomPayloadPacket.STREAM_CODEC} are {@code public static final}
 *       fields built in {@code <clinit>} by wrapping {@code CustomPacketPayload.codec(...)} with
 *       {@code StreamCodec.map(Packet::new, Packet::payload)}. Their default fallback delegates to
 *       {@code DiscardedPayload.codec(id, MAX_PAYLOAD_SIZE)} ({@code 1,048,576} bytes clientbound,
 *       {@code 32,767} bytes serverbound), which drops unknown payload bytes.</li>
 *   <li>{@code GameProtocols} installs those {@code static final} codecs into
 *       {@code ProtocolInfoBuilder.addPacket(PacketType, StreamCodec)} during protocol setup.</li>
 *   <li>Because the inner map is unmodifiable and the {@code STREAM_CODEC} fields are
 *       {@code static final}, this bridge never uses {@code sun.misc.Unsafe} or reflective final
 *       field mutation. Instead, class-transform hooks or caller-owned mutable maps should supply
 *       codecs before freezing: append {@link #createTypeAndCodec(String)} entries to the mutable
 *       {@code List} passed to {@code CustomPacketPayload.codec}, route a custom
 *       {@code FallbackProvider} to {@link #createStreamCodec(String)}, or call
 *       {@link #registerCodecIntoMap(Map, String)} against a caller-supplied mutable {@code Map}.</li>
 * </ul>
 *
 * <h2>ClassLoader Isolation &amp; Concurrency</h2>
 * <p>No static table in this class holds a strong reference to a {@link HostNetPayloadBridge}, its
 * target {@link ClassLoader}, or any Minecraft class. Per-concrete-listener {@code send(Packet)}
 * handles are cached inside a {@code ClassValue<WeakHashMap<HostNetPayloadBridge, Object>>}
 * keyed by identity (since {@code HostNetPayloadBridge} inherits {@link Object#equals} and
 * {@link Object#hashCode}), so retired game and child {@link ClassLoader} instances remain
 * collectible once the caller releases the bridge.
 */
public final class HostNetPayloadBridge {
    /** Maximum number of distinct channel identifiers cached per bound bridge. */
    public static final int MAX_CHANNELS = 256;

    /** Maximum raw payload length in bytes, matching {@link MarrowPayloadFactory#MAX_PAYLOAD_BYTES}. */
    public static final int MAX_PAYLOAD_BYTES = MarrowPayloadFactory.MAX_PAYLOAD_BYTES;

    /** Canonical raw custom payload channel carrying 16-byte framed Marrow wire payloads. */
    public static final String CHANNEL_MARROW_RAW = "marrow:raw";

    /**
     * Built-in Marrow channels eagerly registered when wrapping a vanilla
     * {@code CustomPacketPayload.codec} lookup map via {@link #wrapVanillaCodecMap}.
     */
    public static final List<String> DEFAULT_CHANNELS = Collections.unmodifiableList(Arrays.asList(
            CHANNEL_MARROW_RAW,
            VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL,
            VanillaJeiTransferBridge.UTILITY_CHANNEL));

    /** Canonical Mojang internal name for {@code ResourceLocation} ({@code 1.21.1}). */
    public static final String MOJANG_RESOURCE_LOCATION = "net/minecraft/resources/ResourceLocation";
    /** Canonical Mojang internal name for {@code Identifier} ({@code 26.1.2}). */
    public static final String MOJANG_IDENTIFIER = "net/minecraft/resources/Identifier";
    /** Canonical Mojang internal name for {@code Packet}. */
    public static final String MOJANG_PACKET = "net/minecraft/network/protocol/Packet";
    /** Canonical Mojang internal name for {@code CustomPacketPayload}. */
    public static final String MOJANG_CUSTOM_PACKET_PAYLOAD =
            MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD;
    /** Canonical Mojang internal name for {@code CustomPacketPayload$Type}. */
    public static final String MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE =
            MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE;
    /** Canonical Mojang internal name for {@code CustomPacketPayload$TypeAndCodec}. */
    public static final String MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE_AND_CODEC =
            "net/minecraft/network/protocol/common/custom/CustomPacketPayload$TypeAndCodec";
    /** Canonical Mojang internal name for {@code CustomPacketPayload$FallbackProvider}. */
    public static final String MOJANG_CUSTOM_PACKET_PAYLOAD_FALLBACK_PROVIDER =
            "net/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider";
    /** Canonical Mojang internal name for {@code ClientboundCustomPayloadPacket}. */
    public static final String MOJANG_CLIENTBOUND_CUSTOM_PAYLOAD_PACKET =
            "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
    /** Canonical Mojang internal name for {@code ServerboundCustomPayloadPacket}. */
    public static final String MOJANG_SERVERBOUND_CUSTOM_PAYLOAD_PACKET =
            "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket";
    /** Canonical Mojang internal name for {@code ServerCommonPacketListenerImpl}. */
    public static final String MOJANG_SERVER_COMMON_PACKET_LISTENER =
            "net/minecraft/server/network/ServerCommonPacketListenerImpl";
    /** Canonical Mojang internal name for {@code ClientCommonPacketListenerImpl}. */
    public static final String MOJANG_CLIENT_COMMON_PACKET_LISTENER =
            "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl";
    /** Canonical Mojang internal name for {@code ClientPacketListener}. */
    public static final String MOJANG_CLIENT_PACKET_LISTENER =
            "net/minecraft/client/multiplayer/ClientPacketListener";
    /** Canonical Mojang internal name for {@code Connection}. */
    public static final String MOJANG_CONNECTION = "net/minecraft/network/Connection";

    /** Diagnostic code emitted when {@link #bind} is called for an unsupported Minecraft version. */
    public static final String DIAG_UNSUPPORTED_VERSION = "NET_PAYLOAD_UNSUPPORTED_VERSION";
    /** Diagnostic code emitted when {@link #bind} cannot resolve a required symbol or class. */
    public static final String DIAG_BIND_MISSING = "NET_PAYLOAD_BIND_MISSING";
    /** Diagnostic code emitted when an invalid {@code namespace:path} channel identifier is rejected. */
    public static final String DIAG_INVALID_CHANNEL = "NET_PAYLOAD_INVALID_CHANNEL";
    /** Diagnostic code emitted when a bridge has already cached {@link #MAX_CHANNELS} channels. */
    public static final String DIAG_CHANNEL_LIMIT = "NET_PAYLOAD_CHANNEL_LIMIT";
    /** Diagnostic code emitted when a {@code null} or oversized payload byte array is rejected. */
    public static final String DIAG_INVALID_PAYLOAD = "NET_PAYLOAD_INVALID_PAYLOAD";
    /** Diagnostic code emitted when channel construction or packet wrapping fails. */
    public static final String DIAG_WRAP_FAIL = "NET_PAYLOAD_WRAP_FAIL";
    /** Diagnostic code emitted when unwrapping a custom payload packet fails. */
    public static final String DIAG_UNWRAP_FAIL = "NET_PAYLOAD_UNWRAP_FAIL";
    /** Diagnostic code emitted when sending a packet through a listener or connection fails. */
    public static final String DIAG_SEND_FAIL = "NET_PAYLOAD_SEND_FAIL";
    /** Diagnostic code emitted when inserting a codec into a caller-supplied map fails. */
    public static final String DIAG_CODEC_MAP_FAIL = "NET_PAYLOAD_CODEC_MAP_FAIL";

    private static final MethodType MT_O_O = MethodType.methodType(Object.class, Object.class);
    private static final MethodType MT_O_OO =
            MethodType.methodType(Object.class, Object.class, Object.class);
    private static final MethodType MT_V_OO =
            MethodType.methodType(void.class, Object.class, Object.class);

    private static final Object MISSING_SEND_HANDLE = new Object();

    // Per-concrete-listener cache of unbound send(Packet) handles adapted to (Object, Object)V.
    // Weak keys prevent retaining dropped bridges, while ClassValue releases entries with the class.
    private static final ClassValue<WeakHashMap<HostNetPayloadBridge, Object>> SEND_HANDLES =
            new ClassValue<WeakHashMap<HostNetPayloadBridge, Object>>() {
                @Override
                protected WeakHashMap<HostNetPayloadBridge, Object> computeValue(Class<?> type) {
                    return new WeakHashMap<HostNetPayloadBridge, Object>(2);
                }
            };

    /**
     * Predicate authorizing lazy codec synthesis on {@link CustomPayloadCodecMap#get(Object)}
     * misses for registered channels mounted after {@code CustomPacketPayload.codec} runs.
     */
    @FunctionalInterface
    public interface ChannelPredicate {
        /**
         * Returns {@code true} when {@code channelId} (a validated {@code namespace:path} string)
         * is authorized for lazy {@code StreamCodec} synthesis.
         */
        boolean test(String channelId);
    }

    /**
     * Externally unmodifiable, thread-safe {@link Map} replacing the map captured inside
     * {@code CustomPacketPayload.codec(FallbackProvider, List)} without {@code sun.misc.Unsafe} or
     * reflective {@code static final} field mutation.
     *
     * <p>All non-null vanilla entries are copied into a {@link ConcurrentHashMap} and never
     * overwritten. When a bound {@link HostNetPayloadBridge} is supplied, {@link #DEFAULT_CHANNELS}
     * and any caller-staged channel identifiers are eagerly inserted, and subsequent
     * {@link #get(Object)} misses for {@code ResourceLocation}/{@code Identifier} keys authorized
     * by the {@link ChannelPredicate} lazily synthesize and cache a {@code StreamCodec} via
     * {@code putIfAbsent}, strictly capped at {@link #MAX_CHANNELS} ({@code 256}) custom channels.
     * Unknown or unauthorized channels return {@code null} so vanilla falls through to
     * {@code DiscardedPayload}. {@link #containsKey(Object)} and collection views reflect only
     * currently materialized entries without synthesizing new codecs.
     */
    public static final class CustomPayloadCodecMap extends AbstractMap<Object, Object> {
        private final ConcurrentHashMap<Object, Object> backing;
        private final Map<Object, Object> unmodifiableView;
        private final HostNetPayloadBridge bridge;
        private final ChannelPredicate allowDynamicChannel;
        private final WeakReference<ClassLoader> resolvedLoaderRef;
        private final int vanillaChannelCount;
        private final int maxCustomChannels;
        private final Object lazyLock = new Object();
        private int customChannelCount;
        private boolean limitWarned;

        CustomPayloadCodecMap(
                Map<?, ?> vanillaMap,
                HostNetPayloadBridge bridge,
                Collection<String> stagedChannels,
                ChannelPredicate allowDynamicChannel,
                ClassLoader resolvedLoader,
                int maxCustomChannels) {
            int initialCap = vanillaMap != null
                    ? Math.max(16, vanillaMap.size() + DEFAULT_CHANNELS.size() + 4)
                    : 16;
            this.backing = new ConcurrentHashMap<Object, Object>(initialCap);
            this.bridge = bridge;
            this.allowDynamicChannel = allowDynamicChannel;
            this.resolvedLoaderRef = new WeakReference<ClassLoader>(resolvedLoader);
            this.maxCustomChannels = Math.max(0, maxCustomChannels);

            Set<String> vanillaChannelIds = null;
            if (vanillaMap != null) {
                for (Map.Entry<?, ?> entry : vanillaMap.entrySet()) {
                    Object key = entry.getKey();
                    Object value = entry.getValue();
                    if (key == null || value == null) {
                        if (bridge != null) {
                            warn(bridge.diag, DIAG_CODEC_MAP_FAIL,
                                    "Skipped null key/value entry while wrapping vanilla codec map");
                        }
                        continue;
                    }
                    this.backing.put(key, value);
                    if (bridge != null && bridge.isIdInstance(key)) {
                        String idStr = bridge.extractChannelIdSafe(key);
                        if (idStr != null) {
                            if (vanillaChannelIds == null) {
                                vanillaChannelIds = new HashSet<String>();
                            }
                            vanillaChannelIds.add(idStr);
                        }
                    }
                }
            }
            this.vanillaChannelCount = this.backing.size();
            this.unmodifiableView = Collections.unmodifiableMap(this.backing);

            if (bridge != null) {
                synchronized (lazyLock) {
                    for (int i = 0; i < DEFAULT_CHANNELS.size(); i++) {
                        registerEagerChannel(DEFAULT_CHANNELS.get(i), vanillaChannelIds);
                    }
                    if (stagedChannels != null) {
                        for (String channelId : stagedChannels) {
                            registerEagerChannel(channelId, vanillaChannelIds);
                        }
                    }
                }
            }
        }

        private void registerEagerChannel(String channelId, Set<String> vanillaChannelIds) {
            if (!isValidChannelId(channelId)) {
                warn(bridge.diag, DIAG_INVALID_CHANNEL,
                        "Rejected invalid staged custom payload channel identifier: " + channelId);
                return;
            }
            if (vanillaChannelIds != null && vanillaChannelIds.contains(channelId)) {
                return;
            }
            ChannelEntry cached = bridge.findCachedChannel(channelId);
            if (cached != null && backing.containsKey(cached.idObj)) {
                return;
            }
            if (customChannelCount >= maxCustomChannels) {
                warnLimitOnce(channelId);
                return;
            }
            ChannelEntry entry = bridge.resolveChannel(channelId);
            if (entry == null || backing.containsKey(entry.idObj)) {
                return;
            }
            Object codec = bridge.newCodecForEntry(channelId, entry);
            if (codec == null) {
                return;
            }
            if (backing.putIfAbsent(entry.idObj, codec) == null) {
                customChannelCount++;
            }
        }

        private Object resolveLazy(Object idKey) {
            if (bridge == null || allowDynamicChannel == null || !bridge.isIdInstance(idKey)) {
                return null;
            }
            String channelId = bridge.extractChannelIdSafe(idKey);
            if (!isValidChannelId(channelId)) {
                return null;
            }
            if (!isChannelAllowed(channelId)) {
                return null;
            }
            synchronized (lazyLock) {
                Object again = backing.get(idKey);
                if (again != null) {
                    return again;
                }
                if (customChannelCount >= maxCustomChannels) {
                    warnLimitOnce(channelId);
                    return null;
                }
                ChannelEntry entry = bridge.resolveChannel(channelId);
                if (entry == null) {
                    return null;
                }
                if (!idKey.equals(entry.idObj)) {
                    warn(bridge.diag, DIAG_CODEC_MAP_FAIL,
                            "Rejected lazy codec lookup with mismatched identifier for channel '"
                                    + channelId + "'");
                    return null;
                }
                Object againCanon = backing.get(entry.idObj);
                if (againCanon != null) {
                    return againCanon;
                }
                Object codec = bridge.newCodecForEntry(channelId, entry);
                if (codec == null) {
                    return null;
                }
                Object raced = backing.putIfAbsent(entry.idObj, codec);
                if (raced != null) {
                    return raced;
                }
                customChannelCount++;
                return codec;
            }
        }

        private boolean isChannelAllowed(String channelId) {
            try {
                return allowDynamicChannel.test(channelId);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(bridge.diag, DIAG_CODEC_MAP_FAIL,
                        "ChannelPredicate threw for channel '" + channelId + "': " + t);
                return false;
            }
        }

        private void warnLimitOnce(String channelId) {
            if (!limitWarned) {
                limitWarned = true;
                warn(bridge.diag, DIAG_CHANNEL_LIMIT,
                        "CustomPayloadCodecMap rejected channel '" + channelId
                                + "': reached MAX_CHANNELS (" + maxCustomChannels + ")");
            }
        }

        /** Returns the number of vanilla entries copied when this map was created. */
        public int vanillaChannelCount() {
            return vanillaChannelCount;
        }

        /** Returns the number of non-vanilla custom channel codecs currently materialized. */
        public int customChannelCount() {
            synchronized (lazyLock) {
                return customChannelCount;
            }
        }

        /** Returns the maximum number of non-vanilla custom channels allowed in this map. */
        public int maxCustomChannels() {
            return maxCustomChannels;
        }

        /**
         * Returns the {@link ClassLoader} resolved when wrapping the vanilla map, or {@code null}
         * if none was discovered or it has since been collected.
         */
        public ClassLoader resolvedClassLoader() {
            return resolvedLoaderRef.get();
        }

        @Override
        public Object get(Object key) {
            if (key == null) {
                return null;
            }
            Object existing = backing.get(key);
            if (existing != null) {
                return existing;
            }
            return resolveLazy(key);
        }

        @Override
        public Object getOrDefault(Object key, Object defaultValue) {
            Object value = get(key);
            return value != null ? value : defaultValue;
        }

        @Override
        public boolean containsKey(Object key) {
            return key != null && backing.containsKey(key);
        }

        @Override
        public boolean containsValue(Object value) {
            return value != null && backing.containsValue(value);
        }

        @Override
        public int size() {
            return backing.size();
        }

        @Override
        public boolean isEmpty() {
            return backing.isEmpty();
        }

        @Override
        public void forEach(BiConsumer<? super Object, ? super Object> action) {
            unmodifiableView.forEach(action);
        }

        @Override
        public Set<Entry<Object, Object>> entrySet() {
            return unmodifiableView.entrySet();
        }

        @Override
        public Set<Object> keySet() {
            return unmodifiableView.keySet();
        }

        @Override
        public Collection<Object> values() {
            return unmodifiableView.values();
        }

        @Override
        public Object put(Object key, Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void putAll(Map<?, ?> m) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object remove(Object key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean remove(Object key, Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object putIfAbsent(Object key, Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object replace(Object key, Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean replace(Object key, Object oldValue, Object newValue) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void replaceAll(BiFunction<? super Object, ? super Object, ?> function) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object computeIfAbsent(Object key, Function<? super Object, ?> mappingFunction) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object computeIfPresent(
                Object key, BiFunction<? super Object, ? super Object, ?> remappingFunction) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object compute(
                Object key, BiFunction<? super Object, ? super Object, ?> remappingFunction) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object merge(
                Object key,
                Object value,
                BiFunction<? super Object, ? super Object, ?> remappingFunction) {
            throw new UnsupportedOperationException();
        }
    }

    /** Immutable decoded Marrow custom payload returned by {@link #unwrapPacket(Object)}. */
    public static final class DecodedPayload {
        private final String channelId;
        private final byte[] data;

        /**
         * Creates an immutable decoded payload, defensively copying {@code data}.
         *
         * @throws IllegalArgumentException if {@code channelId} or {@code data} is {@code null},
         *         or if {@code data.length > MAX_PAYLOAD_BYTES}.
         */
        public DecodedPayload(String channelId, byte[] data) {
            this(channelId, data, true);
        }

        DecodedPayload(String channelId, byte[] data, boolean copy) {
            if (channelId == null) {
                throw new IllegalArgumentException("channelId must not be null");
            }
            if (data == null) {
                throw new IllegalArgumentException("data must not be null");
            }
            if (data.length > MAX_PAYLOAD_BYTES) {
                throw new IllegalArgumentException(
                        "payload size " + data.length + " exceeds MAX_PAYLOAD_BYTES (" + MAX_PAYLOAD_BYTES + ")");
            }
            this.channelId = channelId;
            this.data = copy ? data.clone() : data;
        }

        /** Canonical {@code namespace:path} channel identifier. */
        public String channelId() {
            return channelId;
        }

        /** Defensive copy of the raw payload bytes. */
        public byte[] data() {
            return data.clone();
        }

        /** Raw payload length in bytes without copying the underlying array. */
        public int length() {
            return data.length;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof DecodedPayload)) {
                return false;
            }
            DecodedPayload other = (DecodedPayload) o;
            return channelId.equals(other.channelId) && Arrays.equals(data, other.data);
        }

        @Override
        public int hashCode() {
            return 31 * channelId.hashCode() + Arrays.hashCode(data);
        }

        @Override
        public String toString() {
            return "DecodedPayload{channelId=" + channelId + ", length=" + data.length + "}";
        }
    }

    private static final class ChannelEntry {
        final Object idObj;
        final Object typeObj;

        ChannelEntry(Object idObj, Object typeObj) {
            this.idObj = idObj;
            this.typeObj = typeObj;
        }
    }

    private static final class SendBinding {
        final Class<?> owner;
        final MethodHandle handle;

        SendBinding(Class<?> owner, MethodHandle handle) {
            this.owner = owner;
            this.handle = handle;
        }
    }

    private final int mcVersion;
    private final boolean identityMode;
    private final WeakReference<ClassLoader> loaderRef;
    private final HostDiagRing diag;
    private final PayloadClasses payloadClasses;
    private final Class<?> clsId;
    private final Class<?> clsPayloadType;
    private final Class<?> clsPacket;
    private final Class<?> clsClientbound;
    private final Class<?> clsServerbound;
    private final MethodHandle mhIdFromNamespaceAndPath;
    private final MethodHandle mhIdGetNamespace;
    private final MethodHandle mhIdGetPath;
    private final MethodHandle mhPayloadTypeCtor;
    private final MethodHandle mhPayloadTypeId;
    private final MethodHandle mhTypeAndCodecCtor;
    private final MethodHandle mhClientboundCtor;
    private final MethodHandle mhClientboundPayload;
    private final MethodHandle mhServerboundCtor;
    private final MethodHandle mhServerboundPayload;
    private final SendBinding[] sendBindings;
    private final ConcurrentHashMap<String, ChannelEntry> channels =
            new ConcurrentHashMap<String, ChannelEntry>();
    private final Object channelLock = new Object();

    private HostNetPayloadBridge(
            int mcVersion,
            boolean identityMode,
            ClassLoader loader,
            HostDiagRing diag,
            PayloadClasses payloadClasses,
            Class<?> clsId,
            Class<?> clsPayloadType,
            Class<?> clsPacket,
            Class<?> clsClientbound,
            Class<?> clsServerbound,
            MethodHandle mhIdFromNamespaceAndPath,
            MethodHandle mhIdGetNamespace,
            MethodHandle mhIdGetPath,
            MethodHandle mhPayloadTypeCtor,
            MethodHandle mhPayloadTypeId,
            MethodHandle mhTypeAndCodecCtor,
            MethodHandle mhClientboundCtor,
            MethodHandle mhClientboundPayload,
            MethodHandle mhServerboundCtor,
            MethodHandle mhServerboundPayload,
            SendBinding[] sendBindings) {
        this.mcVersion = mcVersion;
        this.identityMode = identityMode;
        this.loaderRef = new WeakReference<ClassLoader>(loader);
        this.diag = diag;
        this.payloadClasses = payloadClasses;
        this.clsId = clsId;
        this.clsPayloadType = clsPayloadType;
        this.clsPacket = clsPacket;
        this.clsClientbound = clsClientbound;
        this.clsServerbound = clsServerbound;
        this.mhIdFromNamespaceAndPath = mhIdFromNamespaceAndPath;
        this.mhIdGetNamespace = mhIdGetNamespace;
        this.mhIdGetPath = mhIdGetPath;
        this.mhPayloadTypeCtor = mhPayloadTypeCtor;
        this.mhPayloadTypeId = mhPayloadTypeId;
        this.mhTypeAndCodecCtor = mhTypeAndCodecCtor;
        this.mhClientboundCtor = mhClientboundCtor;
        this.mhClientboundPayload = mhClientboundPayload;
        this.mhServerboundCtor = mhServerboundCtor;
        this.mhServerboundPayload = mhServerboundPayload;
        this.sendBindings = sendBindings;
    }

    /**
     * Binds a new {@link HostNetPayloadBridge} for {@code mcVersion} using {@code symbols} and
     * {@code loader}.
     *
     * <p>Returns {@code null} (fail-closed) on Minecraft {@code 1.7.10}, on unsupported version
     * codes, when {@code symbols} is {@code null}, or when any required class, constructor, or
     * method cannot be resolved. Optional {@code send(Packet)} targets
     * ({@code ServerCommonPacketListenerImpl}, {@code ClientCommonPacketListenerImpl},
     * {@code ClientPacketListener}, and {@code Connection}) and
     * {@code CustomPacketPayload$TypeAndCodec} are bound when present so the bridge works on both
     * client and dedicated server JARs.
     *
     * @param mcVersion packed Minecraft version code ({@link HostAbi#MC_1_21_1} or
     *                  {@link HostAbi#MC_26_1_2}+).
     * @param symbols   verified {@link SymbolTable} for resolving Mojang names.
     * @param loader    target {@link ClassLoader} holding Minecraft classes (defaults to this
     *                  class's loader when {@code null}).
     * @param diag      optional diagnostic ring for structured warnings and info entries.
     * @return a bound bridge instance, or {@code null} if unsupported or missing required symbols.
     */
    public static HostNetPayloadBridge bind(
            int mcVersion,
            SymbolTable symbols,
            ClassLoader loader,
            HostDiagRing diag) {
        if (mcVersion == HostAbi.MC_1_7_10) {
            info(diag, DIAG_UNSUPPORTED_VERSION,
                    "HostNetPayloadBridge is not used on Minecraft 1.7.10 (mc=" + mcVersion + ")");
            return null;
        }
        if (mcVersion != HostAbi.MC_1_21_1 && mcVersion < HostAbi.MC_26_1_2) {
            warn(diag, DIAG_UNSUPPORTED_VERSION,
                    "HostNetPayloadBridge unsupported Minecraft version: " + mcVersion);
            return null;
        }
        if (symbols == null) {
            warn(diag, DIAG_BIND_MISSING,
                    "Cannot bind HostNetPayloadBridge: SymbolTable is null (mc=" + mcVersion + ")");
            return null;
        }

        boolean useIdentifier = mcVersion >= HostAbi.MC_26_1_2;
        boolean identityMode = useIdentifier && symbols.isIdentityMode();
        ClassLoader cl = loader != null ? loader : HostNetPayloadBridge.class.getClassLoader();
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        String idOwner = useIdentifier ? MOJANG_IDENTIFIER : MOJANG_RESOURCE_LOCATION;
        String idDesc = "L" + idOwner + ";";
        String cppDesc = "L" + MOJANG_CUSTOM_PACKET_PAYLOAD + ";";
        String typeDesc = "L" + MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE + ";";

        try {
            Class<?> clsId = loadClassReq(symbols, cl, idOwner, diag);
            Class<?> clsPayloadType = loadClassReq(symbols, cl, MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE, diag);
            Class<?> clsPacket = loadClassReq(symbols, cl, MOJANG_PACKET, diag);
            Class<?> clsClientbound = loadClassReq(symbols, cl, MOJANG_CLIENTBOUND_CUSTOM_PAYLOAD_PACKET, diag);
            Class<?> clsServerbound = loadClassReq(symbols, cl, MOJANG_SERVERBOUND_CUSTOM_PAYLOAD_PACKET, diag);
            if (clsId == null || clsPayloadType == null || clsPacket == null
                    || clsClientbound == null || clsServerbound == null) {
                return null;
            }

            MethodHandle mhIdFromNsPath = bindMethodReq(
                    symbols, cl, pub, idOwner, "fromNamespaceAndPath",
                    "(Ljava/lang/String;Ljava/lang/String;)" + idDesc, true, MT_O_OO, diag);
            MethodHandle mhTypeCtor = bindMethodReq(
                    symbols, cl, pub, MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE, "<init>",
                    "(" + idDesc + ")V", false, MT_O_O, diag);
            MethodHandle mhTypeId = bindMethodReq(
                    symbols, cl, pub, MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE, "id",
                    "()" + idDesc, false, MT_O_O, diag);
            MethodHandle mhCbCtor = bindMethodReq(
                    symbols, cl, pub, MOJANG_CLIENTBOUND_CUSTOM_PAYLOAD_PACKET, "<init>",
                    "(" + cppDesc + ")V", false, MT_O_O, diag);
            MethodHandle mhCbPayload = bindMethodReq(
                    symbols, cl, pub, MOJANG_CLIENTBOUND_CUSTOM_PAYLOAD_PACKET, "payload",
                    "()" + cppDesc, false, MT_O_O, diag);
            MethodHandle mhSbCtor = bindMethodReq(
                    symbols, cl, pub, MOJANG_SERVERBOUND_CUSTOM_PAYLOAD_PACKET, "<init>",
                    "(" + cppDesc + ")V", false, MT_O_O, diag);
            MethodHandle mhSbPayload = bindMethodReq(
                    symbols, cl, pub, MOJANG_SERVERBOUND_CUSTOM_PAYLOAD_PACKET, "payload",
                    "()" + cppDesc, false, MT_O_O, diag);
            if (mhIdFromNsPath == null || mhTypeCtor == null || mhTypeId == null
                    || mhCbCtor == null || mhCbPayload == null
                    || mhSbCtor == null || mhSbPayload == null) {
                return null;
            }

            MethodHandle mhIdGetNs = bindMethodOpt(
                    symbols, cl, pub, idOwner, "getNamespace", "()Ljava/lang/String;", false, MT_O_O);
            MethodHandle mhIdGetPath = bindMethodOpt(
                    symbols, cl, pub, idOwner, "getPath", "()Ljava/lang/String;", false, MT_O_O);

            String codecDesc = "L" + MarrowPayloadFactory.MOJANG_STREAM_CODEC + ";";
            MethodHandle mhTypeAndCodecCtor = bindMethodOpt(
                    symbols, cl, pub, MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE_AND_CODEC, "<init>",
                    "(" + typeDesc + codecDesc + ")V", false, MT_O_OO);

            String sendDesc = "(L" + MOJANG_PACKET + ";)V";
            List<SendBinding> sendList = new ArrayList<SendBinding>(4);
            addSendBindingOpt(sendList, symbols, cl, pub, MOJANG_SERVER_COMMON_PACKET_LISTENER, sendDesc);
            addSendBindingOpt(sendList, symbols, cl, pub, MOJANG_CLIENT_COMMON_PACKET_LISTENER, sendDesc);
            addSendBindingOpt(sendList, symbols, cl, pub, MOJANG_CLIENT_PACKET_LISTENER, sendDesc);
            addSendBindingOpt(sendList, symbols, cl, pub, MOJANG_CONNECTION, sendDesc);

            PayloadClasses payloadClasses = MarrowPayloadFactory.definePayloadClasses(cl, symbols);

            return new HostNetPayloadBridge(
                    mcVersion,
                    identityMode,
                    cl,
                    diag,
                    payloadClasses,
                    clsId,
                    clsPayloadType,
                    clsPacket,
                    clsClientbound,
                    clsServerbound,
                    mhIdFromNsPath,
                    mhIdGetNs,
                    mhIdGetPath,
                    mhTypeCtor,
                    mhTypeId,
                    mhTypeAndCodecCtor,
                    mhCbCtor,
                    mhCbPayload,
                    mhSbCtor,
                    mhSbPayload,
                    sendList.toArray(new SendBinding[sendList.size()]));
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_BIND_MISSING,
                    "Failed binding HostNetPayloadBridge (mc=" + mcVersion + "): " + t);
            return null;
        }
    }

    /** Returns the packed Minecraft version code this bridge was bound for. */
    public int mcVersion() {
        return mcVersion;
    }

    /** Returns the number of distinct channel identifiers currently cached by this bridge. */
    public int cachedChannelCount() {
        return channels.size();
    }

    /**
     * Returns {@code true} if the target {@link ClassLoader} captured via {@link WeakReference}
     * is still identical to {@code loader} (including both {@code null}).
     */
    public boolean isBoundToLoader(ClassLoader loader) {
        return loaderRef.get() == loader;
    }

    /**
     * Validates a strict Minecraft {@code namespace:path} channel identifier.
     *
     * <p>Requires an explicit colon separating a non-empty namespace ({@code [a-z0-9._-]}) and a
     * non-empty path ({@code [a-z0-9/._-]}), matching {@code ResourceLocation} ({@code 1.21.1})
     * and {@code Identifier} ({@code 26.1.2}) character checks without implicit default namespaces.
     */
    public static boolean isValidChannelId(String channelId) {
        if (channelId == null) {
            return false;
        }
        int len = channelId.length();
        int colon = channelId.indexOf(':');
        if (colon <= 0 || colon >= len - 1) {
            return false;
        }
        for (int i = 0; i < colon; i++) {
            if (!isValidNamespaceChar(channelId.charAt(i))) {
                return false;
            }
        }
        for (int i = colon + 1; i < len; i++) {
            if (!isValidPathChar(channelId.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the cached {@code CustomPacketPayload$Type} token for {@code channelId}, creating
     * and caching it on first use up to {@link #MAX_CHANNELS} ({@code 256}) distinct channels.
     *
     * <p>Returns {@code null} (and logs a diagnostic warning) when {@code channelId} is invalid,
     * when the channel cache has reached {@link #MAX_CHANNELS} for an uncached channel, or when
     * identifier/type construction fails.
     */
    public Object getOrCreatePayloadType(String channelId) {
        ChannelEntry entry = resolveChannel(channelId);
        return entry != null ? entry.typeObj : null;
    }

    /**
     * Creates a byte-preserving {@code StreamCodec} for {@code channelId} using the bound
     * {@link MarrowPayloadFactory} payload/codec class pair (matching
     * {@link MarrowPayloadFactory#newCodec(Object)} while staying isolated to this bridge's
     * {@link ClassLoader}).
     *
     * @return the generated {@code StreamCodec} instance, or {@code null} if the channel is
     *         invalid, the cache cap is exceeded, or construction fails.
     */
    public Object createStreamCodec(String channelId) {
        ChannelEntry entry = resolveChannel(channelId);
        if (entry == null) {
            return null;
        }
        try {
            return payloadClasses.newCodec(entry.typeObj);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_WRAP_FAIL,
                    "Failed creating StreamCodec for channel '" + channelId + "': " + t);
            return null;
        }
    }

    /**
     * Creates a {@code CustomPacketPayload$TypeAndCodec} pairing {@code channelId}'s cached type
     * with a generated {@link MarrowPayloadFactory} {@code StreamCodec}, suitable for appending to
     * a mutable {@code List} passed to {@code CustomPacketPayload.codec}.
     *
     * @return the {@code TypeAndCodec} instance, or {@code null} if {@code TypeAndCodec} was not
     *         mapped, the channel is invalid/over cap, or construction fails.
     */
    public Object createTypeAndCodec(String channelId) {
        if (mhTypeAndCodecCtor == null) {
            warn(diag, DIAG_CODEC_MAP_FAIL,
                    "Cannot create TypeAndCodec for channel '" + channelId + "': constructor unmapped");
            return null;
        }
        ChannelEntry entry = resolveChannel(channelId);
        if (entry == null) {
            return null;
        }
        try {
            Object codec = payloadClasses.newCodec(entry.typeObj);
            if (codec == null) {
                warn(diag, DIAG_CODEC_MAP_FAIL,
                        "Cannot create TypeAndCodec for channel '" + channelId + "': newCodec returned null");
                return null;
            }
            return mhTypeAndCodecCtor.invokeExact(entry.typeObj, codec);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_CODEC_MAP_FAIL,
                    "Failed creating TypeAndCodec for channel '" + channelId + "': " + t);
            return null;
        }
    }

    /**
     * Inserts {@code (id, StreamCodec)} for {@code channelId} into a caller-supplied mutable
     * {@code Map} keyed by {@code ResourceLocation} ({@code 1.21.1}) or {@code Identifier}
     * ({@code 26.1.2}), matching the map layout read by {@code CustomPacketPayload.codec}.
     *
     * <p>Never mutates unmodifiable maps or {@code static final} fields via
     * {@code sun.misc.Unsafe}; if {@code codecMap} is {@code null} or unmodifiable (throws
     * {@link UnsupportedOperationException}), logs a warning and returns {@code false}.
     */
    public boolean registerCodecIntoMap(Map<Object, Object> codecMap, String channelId) {
        if (codecMap == null) {
            warn(diag, DIAG_CODEC_MAP_FAIL,
                    "Cannot register codec for channel '" + channelId + "': map is null");
            return false;
        }
        ChannelEntry entry = resolveChannel(channelId);
        if (entry == null) {
            return false;
        }
        try {
            Object codec = payloadClasses.newCodec(entry.typeObj);
            if (codec == null) {
                warn(diag, DIAG_CODEC_MAP_FAIL,
                        "Cannot register codec for channel '" + channelId + "': newCodec returned null");
                return false;
            }
            codecMap.put(entry.idObj, codec);
            return true;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_CODEC_MAP_FAIL,
                    "Failed registering codec into map for channel '" + channelId + "': " + t);
            return false;
        }
    }

    /**
     * Resolves the game {@link ClassLoader} for a vanilla {@code CustomPacketPayload.codec} map.
     *
     * <p>Inspects the first non-null key with a non-bootstrap {@link ClassLoader} (for example,
     * {@code BrandPayload}'s {@code ResourceLocation} or {@code Identifier}). When
     * {@code vanillaMap} is {@code null}, empty, or keyed solely by bootstrap classes, walks the
     * call stack (via reflective {@code StackWalker} on Java 9+ or {@code SecurityManager}
     * class context on Java 8) skipping JDK and Marrow trampoline frames, and finally falls back
     * to the current thread's context {@link ClassLoader}.
     */
    public static ClassLoader resolveCodecMapClassLoader(Map<?, ?> vanillaMap) {
        if (vanillaMap != null && !vanillaMap.isEmpty()) {
            for (Object key : vanillaMap.keySet()) {
                if (key != null) {
                    ClassLoader cl = key.getClass().getClassLoader();
                    if (cl != null) {
                        return cl;
                    }
                }
            }
        }
        ClassLoader caller = CallerClassLoaderResolver.findCallerClassLoader();
        if (caller != null) {
            return caller;
        }
        return Thread.currentThread().getContextClassLoader();
    }

    /**
     * Wraps the vanilla map produced inside {@code CustomPacketPayload.codec} in a thread-safe,
     * externally unmodifiable {@link CustomPayloadCodecMap}.
     *
     * <p>Eagerly registers {@link #DEFAULT_CHANNELS} without overwriting vanilla entries and
     * lazily synthesizes codecs for {@code ResourceLocation}/{@code Identifier} keys approved by
     * {@code allowDynamicChannel}, up to {@link #MAX_CHANNELS} ({@code 256}) custom channels.
     * Unknown channels return {@code null} so vanilla falls back to {@code DiscardedPayload}.
     * When {@code bridge} is {@code null}, returns an externally unmodifiable copy of the
     * non-null vanilla entries with no custom codec synthesis.
     */
    public static Map<Object, Object> wrapVanillaCodecMap(
            Map<?, ?> vanillaMap,
            HostNetPayloadBridge bridge,
            ChannelPredicate allowDynamicChannel) {
        return wrapVanillaCodecMap(vanillaMap, bridge, null, allowDynamicChannel);
    }

    /**
     * Wraps the vanilla map produced inside {@code CustomPacketPayload.codec} in a thread-safe,
     * externally unmodifiable {@link CustomPayloadCodecMap}, eagerly registering
     * {@link #DEFAULT_CHANNELS} followed by any valid {@code stagedChannels} without overwriting
     * vanilla entries, and lazily synthesizing codecs for keys approved by
     * {@code allowDynamicChannel} up to {@link #MAX_CHANNELS} ({@code 256}) custom channels.
     */
    public static Map<Object, Object> wrapVanillaCodecMap(
            Map<?, ?> vanillaMap,
            HostNetPayloadBridge bridge,
            Collection<String> stagedChannels,
            ChannelPredicate allowDynamicChannel) {
        ClassLoader resolved = resolveCodecMapClassLoader(vanillaMap);
        return new CustomPayloadCodecMap(
                vanillaMap, bridge, stagedChannels, allowDynamicChannel, resolved, MAX_CHANNELS);
    }

    /**
     * Wraps {@code data} in a {@code ClientboundCustomPayloadPacket} carrying a generated
     * {@link MarrowPayloadFactory} payload for {@code channelId}.
     *
     * <p>Defensively copies {@code data}. Rejects {@code null} {@code data}, lengths exceeding
     * {@link #MAX_PAYLOAD_BYTES} ({@code 130,816}), invalid channels, and uncached channels beyond
     * {@link #MAX_CHANNELS} by returning {@code null} without consuming a channel cache slot for
     * invalid payloads.
     */
    public Object wrapClientboundPacket(String channelId, byte[] data) {
        return wrapPacket(channelId, data, mhClientboundCtor, "clientbound");
    }

    /**
     * Wraps {@code data} in a {@code ServerboundCustomPayloadPacket} carrying a generated
     * {@link MarrowPayloadFactory} payload for {@code channelId}.
     *
     * <p>Defensively copies {@code data}. Rejects {@code null} {@code data}, lengths exceeding
     * {@link #MAX_PAYLOAD_BYTES} ({@code 130,816}), invalid channels, and uncached channels beyond
     * {@link #MAX_CHANNELS} by returning {@code null} without consuming a channel cache slot for
     * invalid payloads.
     */
    public Object wrapServerboundPacket(String channelId, byte[] data) {
        return wrapPacket(channelId, data, mhServerboundCtor, "serverbound");
    }

    /**
     * Sends {@code packet} through {@code connectionOrListener} using a cached {@code send(Packet)}
     * {@link MethodHandle} resolved per concrete listener or connection class.
     *
     * <p>Returns {@code false} (and logs a warning) when either argument is {@code null}, when
     * {@code packet} is not an instance of {@code Packet}, when no mapped {@code send(Packet)}
     * binding matches {@code connectionOrListener}, or when invocation throws any non-VM
     * {@link Throwable}. Always rethrows {@link VirtualMachineError}.
     */
    public boolean sendPacket(Object connectionOrListener, Object packet) {
        if (connectionOrListener == null) {
            warn(diag, DIAG_SEND_FAIL, "Cannot send packet: connection or listener is null");
            return false;
        }
        if (packet == null) {
            warn(diag, DIAG_SEND_FAIL, "Cannot send packet: packet is null");
            return false;
        }
        if (!clsPacket.isInstance(packet)) {
            warn(diag, DIAG_SEND_FAIL,
                    "Cannot send packet: expected instance of " + clsPacket.getName()
                            + ", got " + packet.getClass().getName());
            return false;
        }

        Class<?> concrete = connectionOrListener.getClass();
        Object cached = getOrResolveSendHandle(concrete);
        if (cached == MISSING_SEND_HANDLE) {
            warn(diag, DIAG_SEND_FAIL,
                    "No send(Packet) binding available for " + concrete.getName()
                            + " (mc=" + mcVersion + ")");
            return false;
        }

        MethodHandle mh = (MethodHandle) cached;
        try {
            mh.invokeExact(connectionOrListener, packet);
            return true;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_SEND_FAIL,
                    "Failed sending packet via " + concrete.getName() + ": " + t);
            return false;
        }
    }

    /**
     * Unwraps a {@code ClientboundCustomPayloadPacket} or {@code ServerboundCustomPayloadPacket}
     * carrying a generated {@link MarrowPayloadFactory} payload into an immutable
     * {@link DecodedPayload}.
     *
     * <p>Returns {@code null} for {@code null}, non-custom-payload objects, and non-Marrow or
     * unknown payloads (such as vanilla {@code BrandPayload} or {@code DiscardedPayload}).
     */
    public DecodedPayload unwrapPacket(Object packet) {
        if (packet == null) {
            return null;
        }
        final MethodHandle mhPayload;
        if (clsServerbound.isInstance(packet)) {
            mhPayload = mhServerboundPayload;
        } else if (clsClientbound.isInstance(packet)) {
            mhPayload = mhClientboundPayload;
        } else {
            return null;
        }

        try {
            Object payload = mhPayload.invokeExact(packet);
            if (payload == null) {
                return null;
            }
            Object typeObj = MarrowPayloadFactory.extractType(payload);
            if (typeObj == null || !clsPayloadType.isInstance(typeObj)) {
                return null;
            }
            byte[] data = MarrowPayloadFactory.extractData(payload);
            if (data == null) {
                return null;
            }
            Object idObj = mhPayloadTypeId.invokeExact(typeObj);
            String channelId = extractChannelId(idObj);
            if (!isValidChannelId(channelId)) {
                warn(diag, DIAG_UNWRAP_FAIL,
                        "Rejected unwrapped payload with invalid channel identifier: " + channelId);
                return null;
            }
            // MarrowPayloadFactory.extractData already returns a fresh defensive copy.
            return new DecodedPayload(channelId, data, false);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_UNWRAP_FAIL,
                    "Failed unwrapping custom payload packet " + packet.getClass().getName() + ": " + t);
            return null;
        }
    }

    private Object wrapPacket(String channelId, byte[] data, MethodHandle ctor, String direction) {
        if (data == null) {
            warn(diag, DIAG_INVALID_PAYLOAD,
                    "Rejected " + direction + " payload for channel '" + channelId + "': data is null");
            return null;
        }
        if (data.length > MAX_PAYLOAD_BYTES) {
            warn(diag, DIAG_INVALID_PAYLOAD,
                    "Rejected " + direction + " payload for channel '" + channelId + "': "
                            + data.length + " bytes exceeds MAX_PAYLOAD_BYTES (" + MAX_PAYLOAD_BYTES + ")");
            return null;
        }
        ChannelEntry entry = resolveChannel(channelId);
        if (entry == null) {
            return null;
        }
        try {
            Object payload = payloadClasses.newPayload(entry.typeObj, data);
            return ctor.invokeExact(payload);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_WRAP_FAIL,
                    "Failed wrapping " + direction + " packet for channel '" + channelId + "': " + t);
            return null;
        }
    }

    private ChannelEntry resolveChannel(String channelId) {
        if (!isValidChannelId(channelId)) {
            warn(diag, DIAG_INVALID_CHANNEL,
                    "Rejected invalid custom payload channel identifier: " + channelId);
            return null;
        }
        ChannelEntry existing = channels.get(channelId);
        if (existing != null) {
            return existing;
        }
        synchronized (channelLock) {
            existing = channels.get(channelId);
            if (existing != null) {
                return existing;
            }
            if (channels.size() >= MAX_CHANNELS) {
                warn(diag, DIAG_CHANNEL_LIMIT,
                        "Rejected channel '" + channelId + "': reached MAX_CHANNELS (" + MAX_CHANNELS + ")");
                return null;
            }
            int colon = channelId.indexOf(':');
            String namespace = channelId.substring(0, colon);
            String path = channelId.substring(colon + 1);
            try {
                Object idObj = mhIdFromNamespaceAndPath.invokeExact((Object) namespace, (Object) path);
                if (idObj == null || !clsId.isInstance(idObj)) {
                    warn(diag, DIAG_WRAP_FAIL,
                            "fromNamespaceAndPath returned unexpected object for channel '" + channelId + "': " + idObj);
                    return null;
                }
                Object typeObj = mhPayloadTypeCtor.invokeExact(idObj);
                if (typeObj == null || !clsPayloadType.isInstance(typeObj)) {
                    warn(diag, DIAG_WRAP_FAIL,
                            "CustomPacketPayload$Type constructor returned unexpected object for channel '"
                                    + channelId + "': " + typeObj);
                    return null;
                }
                ChannelEntry created = new ChannelEntry(idObj, typeObj);
                channels.put(channelId, created);
                return created;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_WRAP_FAIL,
                        "Failed constructing CustomPacketPayload$Type for channel '" + channelId + "': " + t);
                return null;
            }
        }
    }

    private boolean isIdInstance(Object key) {
        return key != null && clsId.isInstance(key);
    }

    private ChannelEntry findCachedChannel(String channelId) {
        return channelId != null ? channels.get(channelId) : null;
    }

    private Object newCodecForEntry(String channelId, ChannelEntry entry) {
        try {
            Object codec = payloadClasses.newCodec(entry.typeObj);
            if (codec == null) {
                warn(diag, DIAG_CODEC_MAP_FAIL,
                        "Cannot create codec for channel '" + channelId + "': newCodec returned null");
                return null;
            }
            return codec;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_CODEC_MAP_FAIL,
                    "Failed creating codec for channel '" + channelId + "': " + t);
            return null;
        }
    }

    private String extractChannelIdSafe(Object idObj) {
        try {
            return extractChannelId(idObj);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_CODEC_MAP_FAIL,
                    "Failed extracting channel identifier from " + idObj.getClass().getName() + ": " + t);
            return null;
        }
    }

    private static final class CallerClassLoaderResolver {
        private static final class Java8CallerContext extends SecurityManager {
            Class<?>[] stack() {
                return getClassContext();
            }
        }

        private static final String SELF = HostNetPayloadBridge.class.getName();
        private static final String BRIDGE = "com.marrow.bridge.MarrowBridge";
        private static final String AGENT = "com.marrow.hostcore.HostCoreAgent";
        private static final String RUNTIME = "com.marrow.hostcore.HostCoreRuntime";

        private static final Object STACK_WALKER;
        private static final Method WALK_METHOD;
        private static final Method FRAME_GET_CLASS;
        private static final Java8CallerContext JAVA8_CTX;
        private static final Function<Stream<?>, ClassLoader> WALKER_FN =
                new Function<Stream<?>, ClassLoader>() {
                    @Override
                    public ClassLoader apply(Stream<?> stream) {
                        Iterator<?> it = stream.iterator();
                        while (it.hasNext()) {
                            Object frame = it.next();
                            try {
                                Class<?> cls = (Class<?>) FRAME_GET_CLASS.invoke(frame);
                                ClassLoader cl = acceptFrame(cls);
                                if (cl != null) {
                                    return cl;
                                }
                            } catch (ReflectiveOperationException | RuntimeException ignored) {
                                // Fall through to next strategy if frame inspection fails.
                                return null;
                            }
                        }
                        return null;
                    }
                };

        static {
            Object walker = null;
            Method walk = null;
            Method getCls = null;
            try {
                Class<?> swCls = Class.forName("java.lang.StackWalker");
                Class<?> optCls = Class.forName("java.lang.StackWalker$Option");
                Object retain = optCls.getField("RETAIN_CLASS_REFERENCE").get(null);
                walker = swCls.getMethod("getInstance", optCls).invoke(null, retain);
                walk = swCls.getMethod("walk", Function.class);
                Class<?> frameCls = Class.forName("java.lang.StackWalker$StackFrame");
                getCls = frameCls.getMethod("getDeclaringClass");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Java 8 runtime or restricted stack walker; fall back to getClassContext/TCCL.
                walker = null;
                walk = null;
                getCls = null;
            }
            STACK_WALKER = walker;
            WALK_METHOD = walk;
            FRAME_GET_CLASS = getCls;

            Java8CallerContext ctx = null;
            if (walker == null) {
                try {
                    ctx = new Java8CallerContext();
                } catch (RuntimeException ignored) {
                    // SecurityManager creation blocked; fall back to TCCL.
                    ctx = null;
                }
            }
            JAVA8_CTX = ctx;
        }

        private CallerClassLoaderResolver() {}

        static ClassLoader findCallerClassLoader() {
            if (STACK_WALKER != null) {
                try {
                    return (ClassLoader) WALK_METHOD.invoke(STACK_WALKER, WALKER_FN);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Fall through to TCCL.
                    return null;
                }
            }
            if (JAVA8_CTX != null) {
                Class<?>[] stack = JAVA8_CTX.stack();
                if (stack != null) {
                    for (int i = 0; i < stack.length; i++) {
                        ClassLoader cl = acceptFrame(stack[i]);
                        if (cl != null) {
                            return cl;
                        }
                    }
                }
            }
            return null;
        }

        private static ClassLoader acceptFrame(Class<?> cls) {
            if (cls == null) {
                return null;
            }
            String name = cls.getName();
            if (isSkippedFrame(name)) {
                return null;
            }
            return cls.getClassLoader();
        }

        private static boolean isSkippedFrame(String name) {
            return isClassOrNested(name, SELF)
                    || isClassOrNested(name, BRIDGE)
                    || isClassOrNested(name, AGENT)
                    || isClassOrNested(name, RUNTIME)
                    || name.startsWith("java.")
                    || name.startsWith("javax.")
                    || name.startsWith("jdk.")
                    || name.startsWith("sun.")
                    || name.startsWith("com.sun.");
        }

        private static boolean isClassOrNested(String name, String base) {
            return name.equals(base)
                    || (name.length() > base.length()
                            && name.startsWith(base)
                            && name.charAt(base.length()) == '$');
        }
    }

    private String extractChannelId(Object idObj) throws Throwable {
        if (idObj == null) {
            return null;
        }
        if (mhIdGetNamespace != null && mhIdGetPath != null && clsId.isInstance(idObj)) {
            Object ns = mhIdGetNamespace.invokeExact(idObj);
            Object path = mhIdGetPath.invokeExact(idObj);
            if (ns instanceof String && path instanceof String) {
                return ((String) ns) + ":" + ((String) path);
            }
            return null;
        }
        return idObj.toString();
    }

    private Object getOrResolveSendHandle(Class<?> concrete) {
        WeakHashMap<HostNetPayloadBridge, Object> map = SEND_HANDLES.get(concrete);
        synchronized (map) {
            Object cached = map.get(this);
            if (cached != null) {
                return cached;
            }
            MethodHandle resolved = resolveSendHandle(concrete);
            Object stored = resolved != null ? resolved : MISSING_SEND_HANDLE;
            map.put(this, stored);
            return stored;
        }
    }

    private MethodHandle resolveSendHandle(Class<?> concrete) {
        for (int i = 0; i < sendBindings.length; i++) {
            SendBinding sb = sendBindings[i];
            if (sb.owner.isAssignableFrom(concrete)) {
                return sb.handle;
            }
        }
        if (identityMode) {
            try {
                MethodType mt = MethodType.methodType(void.class, clsPacket);
                return MethodHandles.publicLookup().findVirtual(concrete, "send", mt).asType(MT_V_OO);
            } catch (NoSuchMethodException | IllegalAccessException | LinkageError miss) {
                return null;
            }
        }
        return null;
    }

    private static Class<?> loadClassReq(
            SymbolTable symbols, ClassLoader cl, String mojangInternal, HostDiagRing diag) {
        String mapped = symbols.findClass(mojangInternal);
        if (mapped == null || mapped.isEmpty()) {
            warn(diag, DIAG_BIND_MISSING,
                    "Missing class mapping for '" + mojangInternal + "' (mc=" + symbols.mcCode() + ")");
            return null;
        }
        try {
            return Class.forName(mapped.replace('/', '.'), false, cl);
        } catch (ClassNotFoundException | LinkageError | SecurityException e) {
            warn(diag, DIAG_BIND_MISSING,
                    "Failed loading class '" + mojangInternal + "' (mapped='" + mapped + "'): " + e);
            return null;
        }
    }

    private static Class<?> loadClassOpt(SymbolTable symbols, ClassLoader cl, String mojangInternal) {
        String mapped = symbols.findClass(mojangInternal);
        if (mapped == null || mapped.isEmpty()) {
            return null;
        }
        try {
            return Class.forName(mapped.replace('/', '.'), false, cl);
        } catch (ClassNotFoundException | LinkageError | SecurityException miss) {
            return null;
        }
    }

    private static MethodHandle bindMethodReq(
            SymbolTable symbols,
            ClassLoader cl,
            MethodHandles.Lookup lookup,
            String owner,
            String name,
            String desc,
            boolean isStatic,
            MethodType adaptedType,
            HostDiagRing diag) {
        try {
            return symbols.bindMethod(cl, lookup, owner, name, desc, isStatic).asType(adaptedType);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_BIND_MISSING, "Failed binding " + owner + "." + name + desc + ": " + t);
            return null;
        }
    }

    private static MethodHandle bindMethodOpt(
            SymbolTable symbols,
            ClassLoader cl,
            MethodHandles.Lookup lookup,
            String owner,
            String name,
            String desc,
            boolean isStatic,
            MethodType adaptedType) {
        try {
            return symbols.bindMethod(cl, lookup, owner, name, desc, isStatic).asType(adaptedType);
        } catch (RuntimeException | LinkageError miss) {
            return null;
        }
    }

    private static void addSendBindingOpt(
            List<SendBinding> out,
            SymbolTable symbols,
            ClassLoader cl,
            MethodHandles.Lookup lookup,
            String owner,
            String sendDesc) {
        Class<?> cls = loadClassOpt(symbols, cl, owner);
        if (cls == null) {
            return;
        }
        MethodHandle mh = bindMethodOpt(symbols, cl, lookup, owner, "send", sendDesc, false, MT_V_OO);
        if (mh != null) {
            out.add(new SendBinding(cls, mh));
        }
    }

    private static boolean isValidNamespaceChar(char c) {
        return c == '_' || c == '-' || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.';
    }

    private static boolean isValidPathChar(char c) {
        return c == '_' || c == '-' || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '/' || c == '.';
    }

    private static void rethrowIfFatal(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) {
            rethrowIfFatal(t.getCause());
        }
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
    }

    private static void info(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.info(code, message);
        }
    }

    private static void warn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }
}
