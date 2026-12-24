package com.marrow.hostcore;

import com.marrow.hostcore.ProxyBlockFactory.ClassWriter8;
import com.marrow.hostcore.ProxyBlockFactory.Label;
import com.marrow.hostcore.ProxyBlockFactory.VType;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodType;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static com.marrow.hostcore.ProxyBlockFactory.toInternal;

/**
 * Pure Java 8 JVMS-4.1 bytecode generator for byte-preserving custom packet payloads and matching
 * {@code StreamCodec} implementations on modern Minecraft ({@code 1.21.1} and {@code 26.1.2}).
 *
 * <p>Emits Java 8 (major version {@code 52}, minor {@code 0}) classfiles with verified
 * {@code StackMapTable} attributes and zero dependency on ASM, Mixin, Forge, Fabric, NeoForge, or
 * {@code java.lang.classfile}. All Minecraft class and method names are supplied explicitly or
 * resolved from {@link SymbolTable} using canonical Mojang internal names.
 *
 * <p>Generated classes (defined together inside a single child {@link ClassLoader}):
 * <ul>
 *   <li>{@code com/marrow/generated/MarrowRawPayload}: implements {@code CustomPacketPayload},
 *       declares {@code public final Object type} and {@code public final byte[] data}, validates
 *       {@code data.length <= MAX_PAYLOAD_BYTES} with defensive copying in its public constructor,
 *       and returns {@code type} from the mapped {@code type()} method.</li>
 *   <li>{@code com/marrow/generated/MarrowRawPayloadCodec}: implements {@code StreamCodec},
 *       holds the channel's {@code public final Object type}, reads raw remaining buffer bytes in
 *       {@code decode(Object)} (rejecting sizes outside {@code 0..MAX_PAYLOAD_BYTES} with
 *       {@link IllegalArgumentException} before allocating), and writes raw bytes in
 *       {@code encode(Object, Object)} after validating {@code data.length <= MAX_PAYLOAD_BYTES}.</li>
 * </ul>
 */
public final class MarrowPayloadFactory {
    /**
     * Maximum raw payload length in bytes ({@link HostAbi#PACKET_MAX_PAYLOAD_BYTES} plus
     * {@link HostAbi#PACKET_HEADER_BYTES}), sized so a 16-byte {@code marrow:raw} header and a
     * full {@code 130,800}-byte packet payload fit.
     */
    public static final int MAX_PAYLOAD_BYTES = 130_816;

    /** Classfile major version emitted by this factory (Java SE 8 = 52). */
    public static final int CLASS_MAJOR_JAVA_8 = ProxyBlockFactory.CLASS_MAJOR_JAVA_8;
    /** Internal package prefix for generated payload classes. */
    public static final String GENERATED_PACKAGE = ProxyBlockFactory.GENERATED_PACKAGE;
    /** Default JVM internal name for the emitted raw payload class. */
    public static final String DEFAULT_PAYLOAD_CLASS_NAME = GENERATED_PACKAGE + "MarrowRawPayload";
    /** Default JVM internal name for the emitted raw payload codec class. */
    public static final String DEFAULT_CODEC_CLASS_NAME = GENERATED_PACKAGE + "MarrowRawPayloadCodec";

    /** Public final instance field holding the {@code CustomPacketPayload$Type} token. */
    public static final String FIELD_TYPE = "type";
    /** Public final instance field holding the raw payload bytes. */
    public static final String FIELD_DATA = "data";

    /** Canonical Mojang internal name for {@code CustomPacketPayload}. */
    public static final String MOJANG_CUSTOM_PACKET_PAYLOAD =
            "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
    /** Canonical Mojang internal name for {@code CustomPacketPayload$Type}. */
    public static final String MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE =
            "net/minecraft/network/protocol/common/custom/CustomPacketPayload$Type";
    /** Canonical Mojang internal name for {@code StreamCodec}. */
    public static final String MOJANG_STREAM_CODEC =
            "net/minecraft/network/codec/StreamCodec";
    /** Canonical Mojang internal name for {@code StreamDecoder}. */
    public static final String MOJANG_STREAM_DECODER =
            "net/minecraft/network/codec/StreamDecoder";
    /** Canonical Mojang internal name for {@code StreamEncoder}. */
    public static final String MOJANG_STREAM_ENCODER =
            "net/minecraft/network/codec/StreamEncoder";
    /** Canonical Mojang internal name for {@code FriendlyByteBuf}. */
    public static final String MOJANG_FRIENDLY_BYTE_BUF =
            "net/minecraft/network/FriendlyByteBuf";
    /** Canonical Netty internal name for {@code ByteBuf}. */
    public static final String NETTY_BYTE_BUF = "io/netty/buffer/ByteBuf";

    private static final String OBJ_INTERNAL = "java/lang/Object";
    private static final String IAE_INTERNAL = "java/lang/IllegalArgumentException";
    private static final String ERR_RANGE = "payload size must be in 0.." + MAX_PAYLOAD_BYTES;

    private static final ClassValue<TypeRegistry> REGISTRY_BY_TYPE =
            new ClassValue<TypeRegistry>() {
                @Override
                protected TypeRegistry computeValue(Class<?> type) {
                    return new TypeRegistry();
                }
            };

    // Anchors generated PayloadClasses to a class defined by the effective parent ClassLoader so
    // live loaders keep their cached entries across GC while a shared parent Type class never
    // retains retired child ClassLoaders.
    private static final ClassValue<List<PayloadClasses>> PINNED_BY_ANCHOR =
            new ClassValue<List<PayloadClasses>>() {
                @Override
                protected List<PayloadClasses> computeValue(Class<?> anchor) {
                    return new ArrayList<PayloadClasses>(1);
                }
            };

    private MarrowPayloadFactory() {}

    /**
     * Defines and caches the paired generated {@code MarrowRawPayload} and
     * {@code MarrowRawPayloadCodec} classes for the given {@link ClassLoader} and resolved
     * {@link SymbolTable} entries.
     *
     * <p>The four target classes ({@code CustomPacketPayload}, {@code CustomPacketPayload$Type},
     * {@code StreamCodec}, {@code FriendlyByteBuf}) and {@code CustomPacketPayload.type()} are
     * required in {@code symbols}. The inherited/library methods ({@code decode}, {@code encode},
     * {@code readableBytes}, {@code readBytes}, {@code writeBytes}) are resolved through
     * {@code symbols} first and otherwise keep their canonical names.
     */
    public static PayloadClasses definePayloadClasses(ClassLoader loader, SymbolTable symbols) {
        Objects.requireNonNull(symbols, "symbols");
        String payloadIface = requireClass(symbols, MOJANG_CUSTOM_PACKET_PAYLOAD);
        String typeClass = requireClass(symbols, MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE);
        String streamCodecIface = requireClass(symbols, MOJANG_STREAM_CODEC);
        String bufClass = requireClass(symbols, MOJANG_FRIENDLY_BYTE_BUF);

        String typeDesc = "()L" + MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE + ";";
        String typeMethod = requireMethodName(symbols, MOJANG_CUSTOM_PACKET_PAYLOAD, "type", typeDesc);

        String decodeDesc = "(Ljava/lang/Object;)Ljava/lang/Object;";
        String decodeMethod = optionalMethodName(symbols, MOJANG_STREAM_DECODER, "decode", decodeDesc, null);
        if (decodeMethod == null) {
            decodeMethod = optionalMethodName(symbols, MOJANG_STREAM_CODEC, "decode", decodeDesc, "decode");
        }

        String encodeDesc = "(Ljava/lang/Object;Ljava/lang/Object;)V";
        String encodeMethod = optionalMethodName(symbols, MOJANG_STREAM_ENCODER, "encode", encodeDesc, null);
        if (encodeMethod == null) {
            encodeMethod = optionalMethodName(symbols, MOJANG_STREAM_CODEC, "encode", encodeDesc, "encode");
        }

        String readableBytes = optionalMethodName(
                symbols, MOJANG_FRIENDLY_BYTE_BUF, "readableBytes", "()I", "readableBytes");

        String readBytes = optionalMethodName(
                symbols, MOJANG_FRIENDLY_BYTE_BUF, "readBytes",
                "([B)L" + MOJANG_FRIENDLY_BYTE_BUF + ";", null);
        if (readBytes == null) {
            readBytes = optionalMethodName(
                    symbols, MOJANG_FRIENDLY_BYTE_BUF, "readBytes",
                    "([B)L" + NETTY_BYTE_BUF + ";", "readBytes");
        }

        String writeBytes = optionalMethodName(
                symbols, MOJANG_FRIENDLY_BYTE_BUF, "writeBytes",
                "([B)L" + MOJANG_FRIENDLY_BYTE_BUF + ";", null);
        if (writeBytes == null) {
            writeBytes = optionalMethodName(
                    symbols, MOJANG_FRIENDLY_BYTE_BUF, "writeBytes",
                    "([B)L" + NETTY_BYTE_BUF + ";", "writeBytes");
        }

        return definePayloadClasses(
                loader,
                payloadIface,
                typeClass,
                streamCodecIface,
                bufClass,
                typeMethod,
                decodeMethod,
                encodeMethod,
                readableBytes,
                readBytes,
                writeBytes);
    }

    /**
     * Defines and caches the paired generated {@code MarrowRawPayload} and
     * {@code MarrowRawPayloadCodec} classes inside a single child {@link ClassLoader} of
     * {@code loader}.
     *
     * <p>The exact return descriptors of {@code readBytesName(byte[])} and
     * {@code writeBytesName(byte[])} are inspected on the loaded {@code bufClassInternal} so both
     * covariant overrides (returning {@code FriendlyByteBuf}) and Netty bridge methods (returning
     * {@code io.netty.buffer.ByteBuf}), as well as {@code void} test buffers and interface buffers,
     * link cleanly.
     */
    public static PayloadClasses definePayloadClasses(
            ClassLoader loader,
            String payloadIfaceInternal,
            String typeClassInternal,
            String streamCodecIfaceInternal,
            String bufClassInternal,
            String typeMethodName,
            String decodeMethodName,
            String encodeMethodName,
            String readableBytesName,
            String readBytesName,
            String writeBytesName) {
        ContractDescriptor contract = new ContractDescriptor(
                requireInternalName(payloadIfaceInternal, "payloadIfaceInternal"),
                requireInternalName(typeClassInternal, "typeClassInternal"),
                requireInternalName(streamCodecIfaceInternal, "streamCodecIfaceInternal"),
                requireInternalName(bufClassInternal, "bufClassInternal"),
                requireIdentifier(typeMethodName, "typeMethodName"),
                requireIdentifier(decodeMethodName, "decodeMethodName"),
                requireIdentifier(encodeMethodName, "encodeMethodName"),
                requireIdentifier(readableBytesName, "readableBytesName"),
                requireIdentifier(readBytesName, "readBytesName"),
                requireIdentifier(writeBytesName, "writeBytesName"));

        ClassLoader factoryLoader = MarrowPayloadFactory.class.getClassLoader();
        ClassLoader effectiveParent = loader != null ? loader : factoryLoader;
        ResolvedContract resolved = resolveContract(effectiveParent, contract);

        TypeRegistry registry = REGISTRY_BY_TYPE.get(resolved.typeCls);
        synchronized (registry) {
            return getOrCreateLocked(registry, effectiveParent, factoryLoader, contract, resolved, null);
        }
    }

    private static ResolvedContract resolveContract(ClassLoader effectiveParent, ContractDescriptor contract) {
        final Class<?> payloadIfaceCls;
        final Class<?> typeCls;
        final Class<?> codecIfaceCls;
        final Class<?> bufCls;
        final boolean bufIsInterface;
        final String readRetDesc;
        final String writeRetDesc;
        try {
            payloadIfaceCls = loadInternal(effectiveParent, contract.payloadIface);
            typeCls = loadInternal(effectiveParent, contract.typeClass);
            codecIfaceCls = loadInternal(effectiveParent, contract.codecIface);
            bufCls = loadInternal(effectiveParent, contract.bufClass);
            if (!payloadIfaceCls.isInterface()) {
                throw new IllegalArgumentException(
                        "payload type is not an interface: " + contract.payloadIface);
            }
            if (!codecIfaceCls.isInterface()) {
                throw new IllegalArgumentException(
                        "stream codec type is not an interface: " + contract.codecIface);
            }
            bufIsInterface = bufCls.isInterface();
            Method readableMethod = bufCls.getMethod(contract.readableBytes);
            if (readableMethod.getReturnType() != int.class) {
                throw new IllegalArgumentException(
                        "readableBytes method must return int: "
                                + contract.bufClass + "." + contract.readableBytes);
            }
            Method readMethod = bufCls.getMethod(contract.readBytes, byte[].class);
            Method writeMethod = bufCls.getMethod(contract.writeBytes, byte[].class);
            readRetDesc = descriptorOf(readMethod.getReturnType());
            writeRetDesc = descriptorOf(writeMethod.getReturnType());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "failed resolving payload contract on ClassLoader " + effectiveParent + ": " + e, e);
        }

        String cacheKey = buildCacheKey(
                contract.payloadIface,
                contract.typeClass,
                contract.codecIface,
                contract.bufClass,
                contract.typeMethod,
                contract.decodeMethod,
                contract.encodeMethod,
                contract.readableBytes,
                contract.readBytes,
                contract.writeBytes,
                bufIsInterface,
                readRetDesc,
                writeRetDesc);
        return new ResolvedContract(
                payloadIfaceCls, typeCls, codecIfaceCls, bufCls,
                bufIsInterface, readRetDesc, writeRetDesc, cacheKey);
    }

    private static PayloadClasses getOrCreateLocked(
            TypeRegistry registry,
            ClassLoader effectiveParent,
            ClassLoader factoryLoader,
            ContractDescriptor contract,
            ResolvedContract resolved,
            RecipeRef reusableRecipe) {
        registry.expungeStaleEntries();
        List<EntryRef> bucket = registry.byKey.get(resolved.cacheKey);
        if (bucket != null) {
            for (int i = bucket.size() - 1; i >= 0; i--) {
                EntryRef ref = bucket.get(i);
                PayloadClasses existing = ref.get();
                if (existing == null) {
                    bucket.remove(i);
                    if (ref.isExpired()) {
                        registry.latest.compareAndSet(ref, null);
                    }
                    continue;
                }
                if (existing.matches(
                        effectiveParent,
                        resolved.payloadIfaceCls,
                        resolved.typeCls,
                        resolved.codecIfaceCls,
                        resolved.bufCls)) {
                    registry.latest.set(ref);
                    return existing;
                }
            }
            if (bucket.isEmpty()) {
                registry.byKey.remove(resolved.cacheKey);
                bucket = null;
            }
        }

        byte[] payloadBytes = emitPayloadClass(
                DEFAULT_PAYLOAD_CLASS_NAME, contract.payloadIface, contract.typeClass, contract.typeMethod);
        byte[] codecBytes = emitCodecClass(
                DEFAULT_CODEC_CLASS_NAME,
                DEFAULT_PAYLOAD_CLASS_NAME,
                contract.typeClass,
                contract.codecIface,
                contract.bufClass,
                resolved.bufIsInterface,
                contract.decodeMethod,
                contract.encodeMethod,
                contract.readableBytes,
                contract.readBytes,
                resolved.readRetDesc,
                contract.writeBytes,
                resolved.writeRetDesc);

        PayloadClassLoader childLoader = new PayloadClassLoader(effectiveParent, factoryLoader);
        Class<?> payloadCls = childLoader.define(DEFAULT_PAYLOAD_CLASS_NAME.replace('/', '.'), payloadBytes);
        Class<?> codecCls = childLoader.define(DEFAULT_CODEC_CLASS_NAME.replace('/', '.'), codecBytes);

        PayloadClasses created = new PayloadClasses(
                effectiveParent,
                resolved.payloadIfaceCls,
                resolved.typeCls,
                resolved.codecIfaceCls,
                resolved.bufCls,
                childLoader,
                DEFAULT_PAYLOAD_CLASS_NAME,
                DEFAULT_CODEC_CLASS_NAME,
                payloadCls,
                codecCls,
                payloadBytes,
                codecBytes);
        childLoader.owner = created;

        Class<?> pinAnchor = selectPinAnchor(
                effectiveParent,
                resolved.payloadIfaceCls,
                resolved.typeCls,
                resolved.codecIfaceCls,
                resolved.bufCls);
        final RecipeRef recipe;
        if (pinAnchor != null) {
            pinToAnchor(pinAnchor, created);
            recipe = null;
        } else if (effectiveParent != null) {
            // Unanchored loaders (for example a delegating child loader whose contract classes all
            // live in a parent loader) are never pinned to a parent class; keep only the 10 mapping
            // strings beside a WeakReference to effectiveParent so static lookup can recreate the
            // latest pair while effectiveParent stays alive and evict it once collected.
            recipe = (reusableRecipe != null && reusableRecipe.get() == effectiveParent)
                    ? reusableRecipe
                    : new RecipeRef(effectiveParent, contract, registry.loaderQueue);
        } else {
            recipe = null;
        }

        if (bucket == null) {
            bucket = new ArrayList<EntryRef>(1);
            registry.byKey.put(resolved.cacheKey, bucket);
        }
        EntryRef createdRef = new EntryRef(resolved.cacheKey, created, registry.queue, recipe);
        bucket.add(createdRef);
        registry.latest.set(createdRef);
        return created;
    }

    /**
     * Instantiates the generated {@code MarrowRawPayload} registered for {@code type}'s runtime
     * class (most recently defined via {@link #definePayloadClasses}).
     *
     * <p>Defensively copies {@code data} and rejects {@code null} or lengths above
     * {@link #MAX_PAYLOAD_BYTES} with {@link IllegalArgumentException}.
     */
    public static Object newPayload(Object type, byte[] data) {
        if (type == null) {
            throw new IllegalArgumentException("payload type must not be null");
        }
        return requireRegisteredForType(type.getClass()).newPayload(type, data);
    }

    /**
     * Instantiates the generated {@code MarrowRawPayloadCodec} registered for {@code type}'s
     * runtime class, bound to {@code type} for {@code decode(Object)}.
     */
    public static Object newCodec(Object type) {
        if (type == null) {
            throw new IllegalArgumentException("payload type must not be null");
        }
        return requireRegisteredForType(type.getClass()).newCodec(type);
    }

    /**
     * Extracts a defensive copy of the raw payload bytes from a generated {@code MarrowRawPayload}
     * instance, or returns {@code null} if {@code payload} is {@code null} or not a generated
     * payload instance created by this factory.
     *
     * @throws IllegalArgumentException if a generated payload's {@code data} array exceeds
     *         {@link #MAX_PAYLOAD_BYTES}
     */
    public static byte[] extractData(Object payload) {
        PayloadClasses owner = ownerOfPayload(payload);
        return owner != null ? owner.extractData(payload) : null;
    }

    /**
     * Extracts the channel {@code type} token from a generated {@code MarrowRawPayload} instance,
     * or returns {@code null} if {@code payload} is {@code null} or not created by this factory.
     */
    public static Object extractType(Object payload) {
        PayloadClasses owner = ownerOfPayload(payload);
        return owner != null ? owner.extractType(payload) : null;
    }

    /**
     * Emits the raw Java 8 (major {@code 52}) classfile bytes for {@code MarrowRawPayload} without
     * loading or defining it.
     */
    public static byte[] emitPayloadClass(
            String payloadClassInternal,
            String payloadIfaceInternal,
            String typeClassInternal,
            String typeMethodName) {
        String self = requireInternalName(payloadClassInternal, "payloadClassInternal");
        String pIface = requireInternalName(payloadIfaceInternal, "payloadIfaceInternal");
        String tClass = requireInternalName(typeClassInternal, "typeClassInternal");
        String mType = requireIdentifier(typeMethodName, "typeMethodName");

        int clsFlags = ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL | ClassWriter8.ACC_SUPER;
        ClassWriter8 cw = new ClassWriter8(self, OBJ_INTERNAL, new String[] { pIface }, clsFlags);
        int fieldFlags = ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL;
        cw.addField(fieldFlags, FIELD_TYPE, "Ljava/lang/Object;");
        cw.addField(fieldFlags, FIELD_DATA, "[B");

        // public <init>(Object type, byte[] data) -> this(type, data, true)
        PayloadCodeBuilder pubCtor = new PayloadCodeBuilder(
                cw, ClassWriter8.ACC_PUBLIC, "<init>", "(Ljava/lang/Object;[B)V");
        pubCtor.aload(0).aload(1).aload(2).iconst(1)
                .invokespecial(self, "<init>", "(Ljava/lang/Object;[BZ)V")
                .vreturn()
                .finish();

        // package-private <init>(Object type, byte[] data, boolean copy)
        // Validates non-null type/data, castability to typeClass, and data.length <= MAX_PAYLOAD_BYTES.
        PayloadCodeBuilder ctor = new PayloadCodeBuilder(
                cw, 0, "<init>", "(Ljava/lang/Object;[BZ)V");
        Label typeOk = new Label();
        Label dataOk = new Label();
        Label lenOk = new Label();
        Label noCopy = new Label();

        ctor.aload(0).invokespecial(OBJ_INTERNAL, "<init>", "()V")
                .aload(1).ifnonnull(typeOk);
        emitThrowIae(ctor, "payload type must not be null");
        ctor.bind(typeOk)
                .aload(1).checkcastIfNeeded(tClass).pop()
                .aload(2).ifnonnull(dataOk);
        emitThrowIae(ctor, "payload data must not be null");
        ctor.bind(dataOk)
                .aload(2).arraylength().iconst(MAX_PAYLOAD_BYTES).ifIcmple(lenOk);
        emitThrowIae(ctor, ERR_RANGE);
        ctor.bind(lenOk)
                .iload(3).ifeq(noCopy)
                .aload(2).aload(2).arraylength()
                .invokestatic("java/util/Arrays", "copyOf", "([BI)[B")
                .astore(2)
                .bind(noCopy)
                .aload(0).aload(1).putfield(self, FIELD_TYPE, "Ljava/lang/Object;")
                .aload(0).aload(2).putfield(self, FIELD_DATA, "[B")
                .vreturn()
                .finish();

        // public <Type> <typeMethodName>()
        PayloadCodeBuilder typeGetter = new PayloadCodeBuilder(
                cw, ClassWriter8.ACC_PUBLIC, mType, "()L" + tClass + ";");
        typeGetter.aload(0)
                .getfield(self, FIELD_TYPE, "Ljava/lang/Object;")
                .checkcastIfNeeded(tClass)
                .areturn()
                .finish();

        return cw.toByteArray();
    }

    /**
     * Emits the raw Java 8 (major {@code 52}) classfile bytes for {@code MarrowRawPayloadCodec}
     * without loading or defining it.
     */
    public static byte[] emitCodecClass(
            String codecClassInternal,
            String payloadClassInternal,
            String typeClassInternal,
            String streamCodecIfaceInternal,
            String bufClassInternal,
            boolean bufIsInterface,
            String decodeMethodName,
            String encodeMethodName,
            String readableBytesName,
            String readBytesName,
            String readBytesReturnDesc,
            String writeBytesName,
            String writeBytesReturnDesc) {
        String self = requireInternalName(codecClassInternal, "codecClassInternal");
        String pClass = requireInternalName(payloadClassInternal, "payloadClassInternal");
        String tClass = requireInternalName(typeClassInternal, "typeClassInternal");
        String cIface = requireInternalName(streamCodecIfaceInternal, "streamCodecIfaceInternal");
        String bClass = requireInternalName(bufClassInternal, "bufClassInternal");
        String mDecode = requireIdentifier(decodeMethodName, "decodeMethodName");
        String mEncode = requireIdentifier(encodeMethodName, "encodeMethodName");
        String mReadable = requireIdentifier(readableBytesName, "readableBytesName");
        String mRead = requireIdentifier(readBytesName, "readBytesName");
        String rRet = requireReturnDescriptor(readBytesReturnDesc, "readBytesReturnDesc");
        String mWrite = requireIdentifier(writeBytesName, "writeBytesName");
        String wRet = requireReturnDescriptor(writeBytesReturnDesc, "writeBytesReturnDesc");

        int clsFlags = ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL | ClassWriter8.ACC_SUPER;
        ClassWriter8 cw = new ClassWriter8(self, OBJ_INTERNAL, new String[] { cIface }, clsFlags);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_TYPE, "Ljava/lang/Object;");

        // public <init>(Object type)
        PayloadCodeBuilder ctor = new PayloadCodeBuilder(
                cw, ClassWriter8.ACC_PUBLIC, "<init>", "(Ljava/lang/Object;)V");
        Label typeOk = new Label();
        ctor.aload(0).invokespecial(OBJ_INTERNAL, "<init>", "()V")
                .aload(1).ifnonnull(typeOk);
        emitThrowIae(ctor, "payload codec type must not be null");
        ctor.bind(typeOk)
                .aload(0).aload(1).checkcastIfNeeded(tClass)
                .putfield(self, FIELD_TYPE, "Ljava/lang/Object;")
                .vreturn()
                .finish();

        // public Object <decodeMethodName>(Object buf)
        // Reads raw remaining bytes up to MAX_PAYLOAD_BYTES; throws IAE before allocating if invalid.
        PayloadCodeBuilder dec = new PayloadCodeBuilder(
                cw, ClassWriter8.ACC_PUBLIC, mDecode, "(Ljava/lang/Object;)Ljava/lang/Object;");
        Label decBufOk = new Label();
        Label decBadLen = new Label();
        Label decLenOk = new Label();
        Label decEmpty = new Label();

        dec.aload(1).ifnonnull(decBufOk);
        emitThrowIae(dec, "payload buffer must not be null");
        dec.bind(decBufOk)
                .aload(1).checkcastIfNeeded(bClass).astore(2)
                .aload(2);
        emitInvokeBuf(dec, bufIsInterface, bClass, mReadable, "()I");
        dec.istore(3)
                .iload(3).iflt(decBadLen)
                .iload(3).iconst(MAX_PAYLOAD_BYTES).ifIcmple(decLenOk)
                .bind(decBadLen);
        emitThrowIae(dec, ERR_RANGE);
        dec.bind(decLenOk)
                .iload(3).newByteArray().astore(4)
                .iload(3).ifeq(decEmpty)
                .aload(2).aload(4);
        emitInvokeBuf(dec, bufIsInterface, bClass, mRead, "([B)" + rRet);
        emitDiscardReturn(dec, rRet);
        dec.bind(decEmpty)
                .newObj(pClass).dup()
                .aload(0).getfield(self, FIELD_TYPE, "Ljava/lang/Object;")
                .aload(4).iconst(0)
                .invokespecial(pClass, "<init>", "(Ljava/lang/Object;[BZ)V")
                .areturn()
                .finish();

        // public void <encodeMethodName>(Object buf, Object payload)
        // Validates non-null buf/payload/data and data.length <= MAX_PAYLOAD_BYTES before writing.
        PayloadCodeBuilder enc = new PayloadCodeBuilder(
                cw, ClassWriter8.ACC_PUBLIC, mEncode, "(Ljava/lang/Object;Ljava/lang/Object;)V");
        Label encBufOk = new Label();
        Label encPayOk = new Label();
        Label encDataOk = new Label();
        Label encLenOk = new Label();
        Label encDone = new Label();

        enc.aload(1).ifnonnull(encBufOk);
        emitThrowIae(enc, "payload buffer must not be null");
        enc.bind(encBufOk)
                .aload(1).checkcastIfNeeded(bClass).astore(3)
                .aload(2).ifnonnull(encPayOk);
        emitThrowIae(enc, "payload must not be null");
        enc.bind(encPayOk)
                .aload(2).checkcast(pClass).getfield(pClass, FIELD_DATA, "[B").astore(4)
                .aload(4).ifnonnull(encDataOk);
        emitThrowIae(enc, "payload data must not be null");
        enc.bind(encDataOk)
                .aload(4).arraylength().istore(5)
                .iload(5).iconst(MAX_PAYLOAD_BYTES).ifIcmple(encLenOk);
        emitThrowIae(enc, ERR_RANGE);
        enc.bind(encLenOk)
                .iload(5).ifeq(encDone)
                .aload(3).aload(4);
        emitInvokeBuf(enc, bufIsInterface, bClass, mWrite, "([B)" + wRet);
        emitDiscardReturn(enc, wRet);
        enc.bind(encDone)
                .vreturn()
                .finish();

        return cw.toByteArray();
    }

    /** Paired generated payload and codec classes plus fast instantiation and access helpers. */
    public static final class PayloadClasses {
        private final ClassLoader parentLoader;
        private final Class<?> payloadIfaceClass;
        private final Class<?> typeClass;
        private final Class<?> codecIfaceClass;
        private final Class<?> bufClass;
        private final byte[] payloadBytecode;
        private final byte[] codecBytecode;
        private final Constructor<?> payloadCtor;
        private final Constructor<?> codecCtor;
        private final Field typeField;
        private final Field dataField;

        /** Defining child {@link ClassLoader} that holds both generated classes. */
        public final ClassLoader definingLoader;
        /** JVM internal name of {@link #payloadClass}. */
        public final String payloadClassName;
        /** JVM internal name of {@link #codecClass}. */
        public final String codecClassName;
        /** Generated {@code MarrowRawPayload} class implementing {@code CustomPacketPayload}. */
        public final Class<?> payloadClass;
        /** Generated {@code MarrowRawPayloadCodec} class implementing {@code StreamCodec}. */
        public final Class<?> codecClass;

        PayloadClasses(
                ClassLoader parentLoader,
                Class<?> payloadIfaceClass,
                Class<?> typeClass,
                Class<?> codecIfaceClass,
                Class<?> bufClass,
                ClassLoader definingLoader,
                String payloadClassName,
                String codecClassName,
                Class<?> payloadClass,
                Class<?> codecClass,
                byte[] payloadBytecode,
                byte[] codecBytecode) {
            this.parentLoader = parentLoader;
            this.payloadIfaceClass = payloadIfaceClass;
            this.typeClass = typeClass;
            this.codecIfaceClass = codecIfaceClass;
            this.bufClass = bufClass;
            this.definingLoader = definingLoader;
            this.payloadClassName = payloadClassName;
            this.codecClassName = codecClassName;
            this.payloadClass = payloadClass;
            this.codecClass = codecClass;
            this.payloadBytecode = payloadBytecode.clone();
            this.codecBytecode = codecBytecode.clone();
            try {
                this.payloadCtor = payloadClass.getConstructor(Object.class, byte[].class);
                this.codecCtor = codecClass.getConstructor(Object.class);
                this.typeField = payloadClass.getField(FIELD_TYPE);
                this.dataField = payloadClass.getField(FIELD_DATA);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("generated payload class missing expected member", e);
            }
        }

        boolean matches(ClassLoader parent, Class<?> pIface, Class<?> tCls, Class<?> cIface, Class<?> bCls) {
            return this.parentLoader == parent
                    && this.payloadIfaceClass == pIface
                    && this.typeClass == tCls
                    && this.codecIfaceClass == cIface
                    && this.bufClass == bCls;
        }

        /** Returns a defensive copy of the emitted {@code MarrowRawPayload} classfile bytes. */
        public byte[] payloadBytecode() {
            return payloadBytecode.clone();
        }

        /** Returns a defensive copy of the emitted {@code MarrowRawPayloadCodec} classfile bytes. */
        public byte[] codecBytecode() {
            return codecBytecode.clone();
        }

        /** Creates a new generated payload instance with a defensive copy of {@code data}. */
        public Object newPayload(Object type, byte[] data) {
            try {
                return payloadCtor.newInstance(type, data);
            } catch (InvocationTargetException e) {
                throw rethrowUnchecked(e.getCause());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("failed constructing MarrowRawPayload", e);
            }
        }

        /** Creates a new generated codec instance bound to {@code type} for decoding. */
        public Object newCodec(Object type) {
            try {
                return codecCtor.newInstance(type);
            } catch (InvocationTargetException e) {
                throw rethrowUnchecked(e.getCause());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("failed constructing MarrowRawPayloadCodec", e);
            }
        }

        /**
         * Returns a defensive copy of {@code payload}'s raw bytes, or {@code null} if
         * {@code payload} is not an instance of {@link #payloadClass} or has {@code null} data.
         */
        public byte[] extractData(Object payload) {
            if (payload == null || !payloadClass.isInstance(payload)) {
                return null;
            }
            try {
                byte[] raw = (byte[]) dataField.get(payload);
                if (raw == null) {
                    return null;
                }
                if (raw.length > MAX_PAYLOAD_BYTES) {
                    throw new IllegalArgumentException(ERR_RANGE);
                }
                return raw.clone();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("failed reading MarrowRawPayload.data", e);
            }
        }

        /**
         * Returns {@code payload}'s {@code type} token, or {@code null} if {@code payload} is not
         * an instance of {@link #payloadClass}.
         */
        public Object extractType(Object payload) {
            if (payload == null || !payloadClass.isInstance(payload)) {
                return null;
            }
            try {
                return typeField.get(payload);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("failed reading MarrowRawPayload.type", e);
            }
        }
    }

    private static final class ContractDescriptor {
        final String payloadIface;
        final String typeClass;
        final String codecIface;
        final String bufClass;
        final String typeMethod;
        final String decodeMethod;
        final String encodeMethod;
        final String readableBytes;
        final String readBytes;
        final String writeBytes;

        ContractDescriptor(
                String payloadIface,
                String typeClass,
                String codecIface,
                String bufClass,
                String typeMethod,
                String decodeMethod,
                String encodeMethod,
                String readableBytes,
                String readBytes,
                String writeBytes) {
            this.payloadIface = payloadIface;
            this.typeClass = typeClass;
            this.codecIface = codecIface;
            this.bufClass = bufClass;
            this.typeMethod = typeMethod;
            this.decodeMethod = decodeMethod;
            this.encodeMethod = encodeMethod;
            this.readableBytes = readableBytes;
            this.readBytes = readBytes;
            this.writeBytes = writeBytes;
        }
    }

    private static final class ResolvedContract {
        final Class<?> payloadIfaceCls;
        final Class<?> typeCls;
        final Class<?> codecIfaceCls;
        final Class<?> bufCls;
        final boolean bufIsInterface;
        final String readRetDesc;
        final String writeRetDesc;
        final String cacheKey;

        ResolvedContract(
                Class<?> payloadIfaceCls,
                Class<?> typeCls,
                Class<?> codecIfaceCls,
                Class<?> bufCls,
                boolean bufIsInterface,
                String readRetDesc,
                String writeRetDesc,
                String cacheKey) {
            this.payloadIfaceCls = payloadIfaceCls;
            this.typeCls = typeCls;
            this.codecIfaceCls = codecIfaceCls;
            this.bufCls = bufCls;
            this.bufIsInterface = bufIsInterface;
            this.readRetDesc = readRetDesc;
            this.writeRetDesc = writeRetDesc;
            this.cacheKey = cacheKey;
        }
    }

    private static final class RecipeRef extends WeakReference<ClassLoader> {
        final ContractDescriptor contract;

        RecipeRef(ClassLoader effectiveParent, ContractDescriptor contract, ReferenceQueue<ClassLoader> queue) {
            super(effectiveParent, queue);
            this.contract = contract;
        }
    }

    private static final class EntryRef extends WeakReference<PayloadClasses> {
        final String cacheKey;
        final RecipeRef recipe;

        EntryRef(
                String cacheKey,
                PayloadClasses referent,
                ReferenceQueue<PayloadClasses> queue,
                RecipeRef recipe) {
            super(referent, queue);
            this.cacheKey = cacheKey;
            this.recipe = recipe;
        }

        boolean isExpired() {
            return get() == null && (recipe == null || recipe.get() == null);
        }
    }

    private static final class TypeRegistry {
        final Map<String, List<EntryRef>> byKey = new HashMap<String, List<EntryRef>>();
        final ReferenceQueue<PayloadClasses> queue = new ReferenceQueue<PayloadClasses>();
        final ReferenceQueue<ClassLoader> loaderQueue = new ReferenceQueue<ClassLoader>();
        final AtomicReference<EntryRef> latest = new AtomicReference<EntryRef>();

        void expungeStaleEntries() {
            EntryRef ref;
            while ((ref = (EntryRef) queue.poll()) != null) {
                removeRef(ref);
            }
            RecipeRef staleRecipe;
            while ((staleRecipe = (RecipeRef) loaderQueue.poll()) != null) {
                EntryRef curLatest = latest.get();
                if (curLatest != null && curLatest.recipe == staleRecipe) {
                    latest.compareAndSet(curLatest, null);
                }
            }
            EntryRef curLatest = latest.get();
            if (curLatest != null && curLatest.isExpired()) {
                latest.compareAndSet(curLatest, null);
            }
        }

        private void removeRef(EntryRef ref) {
            List<EntryRef> bucket = byKey.get(ref.cacheKey);
            if (bucket != null) {
                for (int i = bucket.size() - 1; i >= 0; i--) {
                    EntryRef cur = bucket.get(i);
                    if (cur == ref || cur.get() == null) {
                        bucket.remove(i);
                        if (cur.isExpired()) {
                            latest.compareAndSet(cur, null);
                        }
                    }
                }
                if (bucket.isEmpty()) {
                    byKey.remove(ref.cacheKey);
                }
            }
            if (ref.isExpired()) {
                latest.compareAndSet(ref, null);
            }
        }
    }

    private static Class<?> selectPinAnchor(
            ClassLoader effectiveParent,
            Class<?> payloadIfaceCls,
            Class<?> typeCls,
            Class<?> codecIfaceCls,
            Class<?> bufCls) {
        if (isStrictAncestor(effectiveParent, payloadIfaceCls.getClassLoader())
                || isStrictAncestor(effectiveParent, typeCls.getClassLoader())
                || isStrictAncestor(effectiveParent, codecIfaceCls.getClassLoader())
                || isStrictAncestor(effectiveParent, bufCls.getClassLoader())) {
            return null;
        }
        if (bufCls.getClassLoader() == effectiveParent) {
            return bufCls;
        }
        if (payloadIfaceCls.getClassLoader() == effectiveParent) {
            return payloadIfaceCls;
        }
        if (codecIfaceCls.getClassLoader() == effectiveParent) {
            return codecIfaceCls;
        }
        if (typeCls.getClassLoader() == effectiveParent) {
            return typeCls;
        }
        return null;
    }

    private static boolean isStrictAncestor(ClassLoader maybeAncestor, ClassLoader loader) {
        if (maybeAncestor == loader || loader == null) {
            return false;
        }
        for (ClassLoader cur = loader.getParent(); cur != null; cur = cur.getParent()) {
            if (cur == maybeAncestor) {
                return true;
            }
        }
        return maybeAncestor == null;
    }

    private static void pinToAnchor(Class<?> anchor, PayloadClasses created) {
        List<PayloadClasses> pinned = PINNED_BY_ANCHOR.get(anchor);
        synchronized (pinned) {
            pinned.add(created);
        }
    }

    static int cachedEntryCountForTest(Class<?> typeClass) {
        TypeRegistry registry = REGISTRY_BY_TYPE.get(typeClass);
        synchronized (registry) {
            registry.expungeStaleEntries();
            int total = 0;
            for (List<EntryRef> bucket : registry.byKey.values()) {
                total += bucket.size();
            }
            return total;
        }
    }

    static int cachedBucketCountForTest(Class<?> typeClass) {
        TypeRegistry registry = REGISTRY_BY_TYPE.get(typeClass);
        synchronized (registry) {
            registry.expungeStaleEntries();
            return registry.byKey.size();
        }
    }

    static boolean hasLatestForTest(Class<?> typeClass) {
        TypeRegistry registry = REGISTRY_BY_TYPE.get(typeClass);
        synchronized (registry) {
            registry.expungeStaleEntries();
            return registry.latest.get() != null;
        }
    }

    static void clearForTest(Class<?>... classes) {
        for (int i = 0; i < classes.length; i++) {
            Class<?> cls = classes[i];
            if (cls != null) {
                REGISTRY_BY_TYPE.remove(cls);
                PINNED_BY_ANCHOR.remove(cls);
            }
        }
    }

    private static final class PayloadClassLoader extends ClassLoader {
        private final ClassLoader hostcoreLoader;
        volatile PayloadClasses owner;

        PayloadClassLoader(ClassLoader parent, ClassLoader hostcoreLoader) {
            super(parent);
            this.hostcoreLoader = hostcoreLoader;
        }

        Class<?> define(String binaryName, byte[] bytecode) {
            return defineClass(binaryName, bytecode, 0, bytecode.length);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (hostcoreLoader != null && name.startsWith("com.marrow.hostcore.")) {
                return hostcoreLoader.loadClass(name);
            }
            throw new ClassNotFoundException(name);
        }
    }

    private static PayloadClasses ownerOfPayload(Object payload) {
        if (payload == null) {
            return null;
        }
        ClassLoader cl = payload.getClass().getClassLoader();
        if (!(cl instanceof PayloadClassLoader)) {
            return null;
        }
        return ((PayloadClassLoader) cl).owner;
    }

    private static PayloadClasses requireRegisteredForType(Class<?> runtimeType) {
        for (Class<?> c = runtimeType; c != null; c = c.getSuperclass()) {
            TypeRegistry registry = REGISTRY_BY_TYPE.get(c);
            EntryRef ref = registry.latest.get();
            if (ref != null) {
                PayloadClasses pc = ref.get();
                if (pc != null) {
                    return pc;
                }
                if (ref.recipe != null) {
                    PayloadClasses recreated = recreateLatestLocked(registry, c);
                    if (recreated != null) {
                        return recreated;
                    }
                } else {
                    registry.latest.compareAndSet(ref, null);
                }
            }
        }
        throw new IllegalStateException(
                "no payload classes defined for type " + runtimeType.getName()
                        + "; call MarrowPayloadFactory.definePayloadClasses first");
    }

    private static PayloadClasses recreateLatestLocked(TypeRegistry registry, Class<?> expectedType) {
        synchronized (registry) {
            registry.expungeStaleEntries();
            EntryRef curRef = registry.latest.get();
            if (curRef == null) {
                return null;
            }
            PayloadClasses existing = curRef.get();
            if (existing != null) {
                return existing;
            }
            RecipeRef recipe = curRef.recipe;
            if (recipe == null) {
                registry.latest.compareAndSet(curRef, null);
                return null;
            }
            ClassLoader parent = recipe.get();
            if (parent == null) {
                registry.latest.compareAndSet(curRef, null);
                return null;
            }
            ResolvedContract resolved = resolveContract(parent, recipe.contract);
            if (resolved.typeCls != expectedType) {
                throw new IllegalStateException(
                        "payload type class changed while recreating registration for "
                                + expectedType.getName() + " on ClassLoader " + parent
                                + ": resolved " + resolved.typeCls.getName());
            }
            return getOrCreateLocked(
                    registry, parent, MarrowPayloadFactory.class.getClassLoader(),
                    recipe.contract, resolved, recipe);
        }
    }

    private static RuntimeException rethrowUnchecked(Throwable cause) {
        if (cause instanceof RuntimeException) {
            throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        return new IllegalStateException("unexpected checked exception from generated payload", cause);
    }

    private static Class<?> loadInternal(ClassLoader loader, String internalName)
            throws ClassNotFoundException {
        return Class.forName(internalName.replace('/', '.'), false, loader);
    }

    private static String descriptorOf(Class<?> type) {
        String md = MethodType.methodType(type).toMethodDescriptorString();
        return md.substring(2);
    }

    private static String requireClass(SymbolTable symbols, String mojang) {
        String resolved = symbols.findClass(mojang);
        if (resolved == null || resolved.isEmpty()) {
            throw new IllegalStateException(
                    "missing SymbolTable class mapping for " + mojang + " (mcCode=" + symbols.mcCode() + ")");
        }
        return resolved;
    }

    private static String requireMethodName(SymbolTable symbols, String owner, String mojang, String desc) {
        SymbolTable.Entry entry = symbols.findMethod(owner, mojang, desc);
        if (entry == null || entry.name().isEmpty()) {
            throw new IllegalStateException(
                    "missing SymbolTable method mapping for " + owner + "." + mojang + desc
                            + " (mcCode=" + symbols.mcCode() + ")");
        }
        return entry.name();
    }

    private static String optionalMethodName(
            SymbolTable symbols, String owner, String mojang, String desc, String fallback) {
        SymbolTable.Entry entry = symbols.findMethod(owner, mojang, desc);
        if (entry != null && !entry.name().isEmpty()) {
            return entry.name();
        }
        return fallback;
    }

    private static String requireInternalName(String name, String param) {
        Objects.requireNonNull(name, param);
        if (name.isEmpty()) {
            throw new IllegalArgumentException(param + " must be non-empty");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || c == ';' || c == '[') {
                throw new IllegalArgumentException(param + " is not a valid internal class name: " + name);
            }
        }
        return toInternal(name);
    }

    private static String requireIdentifier(String name, String param) {
        Objects.requireNonNull(name, param);
        if (name.isEmpty()) {
            throw new IllegalArgumentException(param + " must be non-empty");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || c == '.' || c == ';' || c == '[' || c == '/') {
                throw new IllegalArgumentException(param + " is not a valid JVM method name: " + name);
            }
        }
        return name;
    }

    private static String requireReturnDescriptor(String desc, String param) {
        Objects.requireNonNull(desc, param);
        if (desc.isEmpty()) {
            throw new IllegalArgumentException(param + " must be non-empty");
        }
        if ("V".equals(desc) || isFieldDescriptor(desc)) {
            return desc;
        }
        throw new IllegalArgumentException(param + " is not a valid JVM return descriptor: " + desc);
    }

    private static boolean isFieldDescriptor(String desc) {
        int i = 0;
        int len = desc.length();
        while (i < len && desc.charAt(i) == '[') {
            i++;
        }
        if (i >= len) {
            return false;
        }
        char c = desc.charAt(i);
        if (c == 'L') {
            int semi = desc.indexOf(';', i + 1);
            return semi == len - 1 && semi > i + 1;
        }
        return i == len - 1
                && (c == 'Z' || c == 'B' || c == 'C' || c == 'S' || c == 'I' || c == 'J' || c == 'F' || c == 'D');
    }

    private static String buildCacheKey(
            String pIface,
            String tClass,
            String cIface,
            String bClass,
            String mType,
            String mDecode,
            String mEncode,
            String mReadable,
            String mRead,
            String mWrite,
            boolean bufIsInterface,
            String readRetDesc,
            String writeRetDesc) {
        return pIface + '\0' + tClass + '\0' + cIface + '\0' + bClass + '\0'
                + mType + '\0' + mDecode + '\0' + mEncode + '\0'
                + mReadable + '\0' + mRead + '\0' + mWrite + '\0'
                + (bufIsInterface ? 'I' : 'C') + '\0' + readRetDesc + '\0' + writeRetDesc;
    }

    private static void emitThrowIae(PayloadCodeBuilder b, String message) {
        b.newObj(IAE_INTERNAL).dup().ldcString(message)
                .invokespecial(IAE_INTERNAL, "<init>", "(Ljava/lang/String;)V")
                .athrow();
    }

    private static void emitInvokeBuf(
            PayloadCodeBuilder b, boolean isInterface, String owner, String name, String desc) {
        if (isInterface) {
            b.invokeinterface(owner, name, desc);
        } else {
            b.invokevirtual(owner, name, desc);
        }
    }

    private static void emitDiscardReturn(PayloadCodeBuilder b, String retDesc) {
        if ("V".equals(retDesc)) {
            return;
        }
        if ("J".equals(retDesc) || "D".equals(retDesc)) {
            b.pop2();
        } else {
            b.pop();
        }
    }

    // -----------------------------------------------------------------------
    // Minimal JVMS-4.1 Java 8 method bytecode builder (reusing ClassWriter8/Label/VType)
    // -----------------------------------------------------------------------

    private static final class PayloadCodeBuilder {
        private static final int T_BYTE = 8;

        private final ClassWriter8 cw;
        private final int access;
        private final String name;
        private final String desc;
        private final ByteArrayOutputStream code = new ByteArrayOutputStream(96);
        private final List<VType> locals = new ArrayList<VType>();
        private final List<VType> stack = new ArrayList<VType>();
        private final List<Label> boundLabels = new ArrayList<Label>();
        private int stackDepth;
        private int maxStack;
        private int maxLocals;
        private boolean reachable = true;

        PayloadCodeBuilder(ClassWriter8 cw, int access, String name, String desc) {
            this.cw = cw;
            this.access = access;
            this.name = name;
            this.desc = desc;
            if ((access & ClassWriter8.ACC_STATIC) == 0) {
                locals.add("<init>".equals(name) ? VType.UNINIT_THIS : VType.object(cw.thisName));
            }
            List<VType> params = parseParamTypes(desc);
            for (int i = 0; i < params.size(); i++) {
                VType p = params.get(i);
                locals.add(p);
                if (p.isWide()) {
                    locals.add(VType.TOP);
                }
            }
            this.maxLocals = locals.size();
        }

        private void push(VType t) {
            stack.add(t);
            stackDepth += t.isWide() ? 2 : 1;
            if (stackDepth > maxStack) {
                maxStack = stackDepth;
            }
        }

        private VType popType() {
            VType t = stack.remove(stack.size() - 1);
            stackDepth -= t.isWide() ? 2 : 1;
            return t;
        }

        private void setLocal(int idx, VType t) {
            while (locals.size() <= idx + (t.isWide() ? 1 : 0)) {
                locals.add(VType.TOP);
            }
            locals.set(idx, t);
            if (t.isWide()) {
                locals.set(idx + 1, VType.TOP);
            }
            int needed = idx + (t.isWide() ? 2 : 1);
            if (needed > maxLocals) {
                maxLocals = needed;
            }
        }

        private VType getLocal(int idx) {
            VType t = locals.get(idx);
            int needed = idx + (t.isWide() ? 2 : 1);
            if (needed > maxLocals) {
                maxLocals = needed;
            }
            return t;
        }

        private void u1(int v) {
            code.write(v & 0xFF);
        }

        private void u2(int v) {
            code.write((v >>> 8) & 0xFF);
            code.write(v & 0xFF);
        }

        private void recordBranchTarget(Label l) {
            VType[] curL = trimTrailingTop(locals.toArray(new VType[locals.size()]));
            VType[] curS = stack.toArray(new VType[stack.size()]);
            if (l.locals == null) {
                l.locals = curL;
                l.stack = curS;
                return;
            }
            int len = Math.min(l.locals.length, curL.length);
            VType[] merged = new VType[len];
            for (int i = 0; i < len; i++) {
                merged[i] = VType.merge(l.locals[i], curL[i]);
            }
            l.locals = trimTrailingTop(merged);
            if (l.stack.length != curS.length) {
                throw new IllegalStateException("stack height mismatch at label in " + name + desc);
            }
            VType[] ms = new VType[curS.length];
            for (int i = 0; i < curS.length; i++) {
                ms[i] = VType.merge(l.stack[i], curS[i]);
            }
            l.stack = ms;
        }

        private static VType[] trimTrailingTop(VType[] arr) {
            int end = arr.length;
            while (end > 0 && arr[end - 1] == VType.TOP && !(end >= 2 && arr[end - 2].isWide())) {
                end--;
            }
            return end == arr.length ? arr : Arrays.copyOf(arr, end);
        }

        private PayloadCodeBuilder branch(int opcode, Label target) {
            recordBranchTarget(target);
            int opPc = code.size();
            u1(opcode);
            if (target.pc >= 0) {
                int rel = target.pc - opPc;
                checkBranchOffset(rel);
                u2(rel);
            } else {
                target.patches.add(Integer.valueOf(opPc));
                u2(0);
            }
            return this;
        }

        private static void checkBranchOffset(int rel) {
            if (rel < Short.MIN_VALUE || rel > Short.MAX_VALUE) {
                throw new IllegalStateException("branch offset overflow: " + rel);
            }
        }

        PayloadCodeBuilder bind(Label l) {
            if (l.pc >= 0) {
                throw new IllegalStateException("label already bound in " + name + desc);
            }
            l.pc = code.size();
            if (reachable) {
                recordBranchTarget(l);
            } else if (l.locals == null) {
                l.locals = trimTrailingTop(locals.toArray(new VType[locals.size()]));
                l.stack = stack.toArray(new VType[stack.size()]);
            }
            locals.clear();
            for (int i = 0; i < l.locals.length; i++) {
                locals.add(l.locals[i]);
            }
            stack.clear();
            stackDepth = 0;
            for (int i = 0; i < l.stack.length; i++) {
                push(l.stack[i]);
            }
            reachable = true;
            boundLabels.add(l);
            return this;
        }

        PayloadCodeBuilder iconst(int v) {
            if (v >= -1 && v <= 5) {
                u1(0x03 + v);
            } else if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) {
                u1(0x10);
                u1(v);
            } else if (v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) {
                u1(0x11);
                u2(v);
            } else {
                ldcIndex(cw.cpInt(v));
            }
            push(VType.INT);
            return this;
        }

        PayloadCodeBuilder ldcString(String s) {
            ldcIndex(cw.cpString(s));
            push(VType.object("java/lang/String"));
            return this;
        }

        private void ldcIndex(int idx) {
            if (idx <= 255) {
                u1(0x12);
                u1(idx);
            } else {
                u1(0x13);
                u2(idx);
            }
        }

        PayloadCodeBuilder iload(int idx) {
            if (idx <= 3) u1(0x1A + idx); else { u1(0x15); u1(idx); }
            push(getLocal(idx));
            return this;
        }

        PayloadCodeBuilder aload(int idx) {
            if (idx <= 3) u1(0x2A + idx); else { u1(0x19); u1(idx); }
            push(getLocal(idx));
            return this;
        }

        PayloadCodeBuilder istore(int idx) {
            VType t = popType();
            if (idx <= 3) u1(0x3B + idx); else { u1(0x36); u1(idx); }
            setLocal(idx, t);
            return this;
        }

        PayloadCodeBuilder astore(int idx) {
            VType t = popType();
            if (idx <= 3) u1(0x4B + idx); else { u1(0x3A); u1(idx); }
            setLocal(idx, t);
            return this;
        }

        PayloadCodeBuilder pop() {
            VType t = popType();
            if (t.isWide()) {
                throw new IllegalStateException("pop on wide category-2 value");
            }
            u1(0x57);
            return this;
        }

        PayloadCodeBuilder pop2() {
            VType t = popType();
            if (!t.isWide()) {
                popType();
            }
            u1(0x58);
            return this;
        }

        PayloadCodeBuilder dup() {
            VType t = stack.get(stack.size() - 1);
            if (t.isWide()) {
                throw new IllegalStateException("dup on wide category-2 value");
            }
            u1(0x59);
            push(t);
            return this;
        }

        PayloadCodeBuilder ifeq(Label l) { popType(); return branch(0x99, l); }
        PayloadCodeBuilder iflt(Label l) { popType(); return branch(0x9B, l); }
        PayloadCodeBuilder ifIcmple(Label l) { popType(); popType(); return branch(0xA4, l); }
        PayloadCodeBuilder ifnonnull(Label l) { popType(); return branch(0xC7, l); }

        PayloadCodeBuilder areturn() { u1(0xB0); popType(); reachable = false; return this; }
        PayloadCodeBuilder vreturn() { u1(0xB1); reachable = false; return this; }
        PayloadCodeBuilder athrow() { u1(0xBF); popType(); reachable = false; return this; }

        PayloadCodeBuilder getfield(String owner, String fname, String fdesc) {
            u1(0xB4);
            u2(cw.cpMemberRef(9, owner, fname, fdesc));
            popType();
            push(VType.fromDescriptor(fdesc));
            return this;
        }

        PayloadCodeBuilder putfield(String owner, String fname, String fdesc) {
            u1(0xB5);
            u2(cw.cpMemberRef(9, owner, fname, fdesc));
            popType();
            popType();
            return this;
        }

        PayloadCodeBuilder invokevirtual(String owner, String mname, String mdesc) {
            return invoke(0xB6, 10, owner, mname, mdesc, false);
        }

        PayloadCodeBuilder invokespecial(String owner, String mname, String mdesc) {
            return invoke(0xB7, 10, owner, mname, mdesc, false);
        }

        PayloadCodeBuilder invokestatic(String owner, String mname, String mdesc) {
            return invoke(0xB8, 10, owner, mname, mdesc, true);
        }

        PayloadCodeBuilder invokeinterface(String owner, String mname, String mdesc) {
            return invoke(0xB9, 11, owner, mname, mdesc, false);
        }

        private PayloadCodeBuilder invoke(
                int op, int refTag, String owner, String mname, String mdesc, boolean isStatic) {
            u1(op);
            u2(cw.cpMemberRef(refTag, owner, mname, mdesc));
            List<VType> params = parseParamTypes(mdesc);
            if (op == 0xB9) {
                int argSlots = 1;
                for (int i = 0; i < params.size(); i++) {
                    argSlots += params.get(i).isWide() ? 2 : 1;
                }
                u1(argSlots);
                u1(0);
            }
            for (int i = 0; i < params.size(); i++) {
                popType();
            }
            if (!isStatic) {
                VType recv = popType();
                if ("<init>".equals(mname) && recv == VType.UNINIT_THIS) {
                    VType initObj = VType.object(cw.thisName);
                    for (int i = 0; i < locals.size(); i++) {
                        if (locals.get(i) == VType.UNINIT_THIS) {
                            locals.set(i, initObj);
                        }
                    }
                    for (int i = 0; i < stack.size(); i++) {
                        if (stack.get(i) == VType.UNINIT_THIS) {
                            stack.set(i, initObj);
                        }
                    }
                }
            }
            String ret = mdesc.substring(mdesc.indexOf(')') + 1);
            if (!"V".equals(ret)) {
                push(VType.fromDescriptor(ret));
            }
            return this;
        }

        PayloadCodeBuilder newObj(String internal) {
            u1(0xBB);
            u2(cw.cpClass(internal));
            // Only used inline before invokespecial with no intervening branch targets.
            push(VType.object(internal));
            return this;
        }

        PayloadCodeBuilder newByteArray() {
            u1(0xBC);
            u1(T_BYTE);
            popType();
            push(VType.object("[B"));
            return this;
        }

        PayloadCodeBuilder arraylength() {
            u1(0xBE);
            popType();
            push(VType.INT);
            return this;
        }

        PayloadCodeBuilder checkcast(String internal) {
            u1(0xC0);
            u2(cw.cpClass(internal));
            popType();
            push(VType.object(internal));
            return this;
        }

        PayloadCodeBuilder checkcastIfNeeded(String internal) {
            if (!OBJ_INTERNAL.equals(internal)) {
                checkcast(internal);
            }
            return this;
        }

        void finish() {
            byte[] raw = code.toByteArray();
            Map<Integer, Label> byPc = new LinkedHashMap<Integer, Label>();
            for (int i = 0; i < boundLabels.size(); i++) {
                Label l = boundLabels.get(i);
                for (int j = 0; j < l.patches.size(); j++) {
                    int opPc = l.patches.get(j).intValue();
                    int rel = l.pc - opPc;
                    checkBranchOffset(rel);
                    raw[opPc + 1] = (byte) ((rel >>> 8) & 0xFF);
                    raw[opPc + 2] = (byte) (rel & 0xFF);
                }
                if (!l.patches.isEmpty()) {
                    byPc.put(Integer.valueOf(l.pc), l);
                }
            }

            byte[] smtAttr = buildStackMapTable(byPc);
            int codeAttrName = cw.cpUtf8("Code");
            int smtAttrName = smtAttr != null ? cw.cpUtf8("StackMapTable") : 0;
            int nameIdx = cw.cpUtf8(name);
            int descIdx = cw.cpUtf8(desc);

            ByteArrayOutputStream rec = new ByteArrayOutputStream(raw.length + 64);
            DataOutputStream d = new DataOutputStream(rec);
            try {
                d.writeShort(access);
                d.writeShort(nameIdx);
                d.writeShort(descIdx);
                d.writeShort(1);
                int codeAttrLen = 2 + 2 + 4 + raw.length + 2 + 2
                        + (smtAttr != null ? (6 + smtAttr.length) : 0);
                d.writeShort(codeAttrName);
                d.writeInt(codeAttrLen);
                d.writeShort(maxStack);
                d.writeShort(maxLocals);
                d.writeInt(raw.length);
                d.write(raw);
                d.writeShort(0);
                if (smtAttr != null) {
                    d.writeShort(1);
                    d.writeShort(smtAttrName);
                    d.writeInt(smtAttr.length);
                    d.write(smtAttr);
                } else {
                    d.writeShort(0);
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            cw.finishMethod(rec.toByteArray());
        }

        private byte[] buildStackMapTable(Map<Integer, Label> byPc) {
            if (byPc.isEmpty()) {
                return null;
            }
            int[] pcs = new int[byPc.size()];
            int k = 0;
            for (Integer pc : byPc.keySet()) {
                pcs[k++] = pc.intValue();
            }
            Arrays.sort(pcs);

            ByteArrayOutputStream out = new ByteArrayOutputStream(64);
            DataOutputStream d = new DataOutputStream(out);
            try {
                d.writeShort(pcs.length);
                int prevPc = -1;
                for (int i = 0; i < pcs.length; i++) {
                    int pc = pcs[i];
                    int delta = (prevPc < 0) ? pc : (pc - prevPc - 1);
                    Label l = byPc.get(Integer.valueOf(pc));
                    List<VType> locEntries = collapseWide(l.locals);
                    d.writeByte(255); // full_frame
                    d.writeShort(delta);
                    d.writeShort(locEntries.size());
                    for (int li = 0; li < locEntries.size(); li++) {
                        writeVType(d, locEntries.get(li));
                    }
                    d.writeShort(l.stack.length);
                    for (int si = 0; si < l.stack.length; si++) {
                        writeVType(d, l.stack[si]);
                    }
                    prevPc = pc;
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return out.toByteArray();
        }

        private static List<VType> collapseWide(VType[] slotIndexed) {
            List<VType> out = new ArrayList<VType>(slotIndexed.length);
            int i = 0;
            while (i < slotIndexed.length) {
                VType t = slotIndexed[i];
                out.add(t);
                i += t.isWide() ? 2 : 1;
            }
            return out;
        }

        private void writeVType(DataOutputStream d, VType t) throws IOException {
            d.writeByte(t.tag);
            if (t.tag == VType.TAG_OBJECT) {
                d.writeShort(cw.cpClass(t.internalName));
            }
        }

        private static List<VType> parseParamTypes(String mdesc) {
            List<VType> out = new ArrayList<VType>(4);
            int i = 1;
            int end = mdesc.indexOf(')');
            while (i < end) {
                int start = i;
                while (mdesc.charAt(i) == '[') {
                    i++;
                }
                if (mdesc.charAt(i) == 'L') {
                    i = mdesc.indexOf(';', i) + 1;
                } else {
                    i++;
                }
                out.add(VType.fromDescriptor(mdesc.substring(start, i)));
            }
            return out;
        }
    }
}
