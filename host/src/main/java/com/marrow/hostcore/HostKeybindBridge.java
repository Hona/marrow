package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Pure Java 8 bridge that mirrors {@code MCNT} {@code TBL_KEYBIND} entries into vanilla
 * Minecraft's Controls screen across {@code 1.7.10}, {@code 1.21.1}, and {@code 26.1.2}, and reads
 * user-rebound key codes back as canonical GLFW key codes (or {@code 0} when unbound).
 *
 * <p>All vanilla classes, fields, and methods are resolved strictly through {@link SymbolTable}
 * using canonical Mojang/MCP names (zero hardcoded obfuscated literals, zero {@code org.lwjgl.*}
 * imports, zero {@code sun.misc.Unsafe}, zero third-party loader APIs).
 *
 * <p>Verified {@code javap -p} modifiers on the vanilla key-binding array fields:
 * <ul>
 *   <li>{@code 1.7.10}: {@code GameSettings.keyBindings} is non-final {@code public KeyBinding[]}.</li>
 *   <li>{@code 1.21.1}: {@code Options.keyMappings} is {@code public final KeyMapping[]}.</li>
 *   <li>{@code 26.1.2}: {@code Options.keyMappings} is {@code public final KeyMapping[]}.</li>
 * </ul>
 * Because {@code Options.keyMappings} is a non-static {@code final} instance field on a regular
 * (non-record) class in {@code 1.21.1} and {@code 26.1.2}, this bridge enables reflective access
 * via {@link Field#setAccessible(boolean)} and replaces the array via {@link Field#set}, matching
 * {@link CreativeTabBridge}. If a runtime rejects access or final-field mutation, it fails closed
 * returning {@code 0} before instantiating any mappings or mutating category tables.
 */
public final class HostKeybindBridge {
    /** Maximum total keybinds allowed in {@code Options.keyMappings} / {@code GameSettings.keyBindings}. */
    public static final int MAX_KEYBINDS = 512;

    /** {@code MCNT} v1 table directory index for {@code KeybindDef} records ({@code 13}). */
    public static final int TBL_KEYBIND = 13;

    /** Fixed serialized byte stride of one {@code MCNT} {@code KeybindDef} record ({@code 32}). */
    public static final int STRIDE_KEYBIND = 32;

    /** Canonical unbound key code in {@code MCNT} and Marrow input ({@code 0}). */
    public static final int KEY_UNBOUND = 0;

    /** LWJGL 2 {@code Keyboard.KEY_NONE} sentinel ({@code 0}). */
    public static final int LWJGL2_KEY_NONE = 0;

    /** Activation context matching {@code content.KEYCTX_INGAME} ({@code 0}). */
    public static final int KEYCTX_INGAME = 0;
    /** Activation context matching {@code content.KEYCTX_GUI} ({@code 1}). */
    public static final int KEYCTX_GUI = 1;
    /** Activation context matching {@code content.KEYCTX_UNIVERSAL} ({@code 2}). */
    public static final int KEYCTX_UNIVERSAL = 2;
    /** Activation context matching {@code content.KEYCTX_ANY} ({@code 3}). */
    public static final int KEYCTX_ANY = 3;

    private static final int GLFW_KEY_UNKNOWN = -1;
    private static final int GLFW_KEY_MIN = 32;
    private static final int MARROW_MOUSE_MAX = 8;
    private static final int LWJGL2_MOUSE_BASE = -100;
    private static final int LWJGL2_MOUSE_MAX = LWJGL2_MOUSE_BASE + MARROW_MOUSE_MAX - 1;
    private static final int GLFW_TABLE_SIZE = 350;
    private static final int LWJGL2_TABLE_SIZE = 256;

    private static final String DIAG_INFO = "KEYBIND_REGISTER_OK";
    private static final String DIAG_WARN = "KEYBIND_REGISTER_WARN";
    private static final String DIAG_MISSING = "KEYBIND_MISSING_SYMBOL";
    private static final String DIAG_CAP = "KEYBIND_CAP_REACHED";
    private static final String DIAG_READ = "KEYBIND_READ_WARN";
    private static final String DIAG_RESTORE = "KEYBIND_RESTORE_WARN";

    private static final String M_GAME_SETTINGS_17 = "net/minecraft/client/settings/GameSettings";
    private static final String M_KEY_BINDING_17 = "net/minecraft/client/settings/KeyBinding";
    private static final String M_INT_HASH_MAP_17 = "net/minecraft/util/IntHashMap";
    private static final String M_OPTIONS = "net/minecraft/client/Options";
    private static final String M_KEY_MAPPING = "net/minecraft/client/KeyMapping";
    private static final String M_KEY_CATEGORY_26 = "net/minecraft/client/KeyMapping$Category";
    private static final String M_IDENTIFIER_26 = "net/minecraft/resources/Identifier";
    private static final String M_INPUT_KEY = "com/mojang/blaze3d/platform/InputConstants$Key";
    private static final String M_INPUT_TYPE = "com/mojang/blaze3d/platform/InputConstants$Type";

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private static final Object TRACKING_LOCK = new Object();
    private static final Set<Class<?>> TRACKED_CLASSES =
        Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>());
    private static final ClassValue<TrackedKeyClass> CLASS_STATE = new ClassValue<TrackedKeyClass>() {
        @Override
        protected TrackedKeyClass computeValue(Class<?> type) {
            return new TrackedKeyClass();
        }
    };
    private static final IdentityProbe LOOKUP_PROBE = new IdentityProbe();
    private static volatile boolean hasAnyTracked;
    private static final MarrowBridge.KeybindHook BRIDGE_HOOK = new MarrowBridge.KeybindHook() {
        @Override
        public void onResetMapping() {
            HostKeybindBridge.onResetMapping();
        }

        @Override
        public boolean shouldSuppressConflict(Object first, Object second) {
            return HostKeybindBridge.shouldSuppressConflict(first, second);
        }
    };

    private static final Set<String> VANILLA_CATEGORIES_26 = buildVanillaCategories26();
    private static final int[] LWJGL2_TO_GLFW = buildLwjgl2ToGlfw();
    private static final int[] GLFW_TO_LWJGL2 = buildGlfwToLwjgl2(LWJGL2_TO_GLFW);

    private HostKeybindBridge() {}

    /**
     * Immutable specification for one declarative keybind to register in vanilla Controls.
     */
    public static final class KeybindSpec {
        /** Canonical {@code "ns:path"} identifier (for example {@code "examplemod:open_panel"}). */
        public final String id;
        /** Localization key passed to Minecraft's {@code KeyMapping} / {@code KeyBinding} constructor. */
        public final String translationKey;
        /** Category localization key (for example {@code "category.examplemod.key_bindings"}). */
        public final String category;
        /** Default GLFW key code ({@code >= 32}), 1-based mouse button ({@code 1..8}), or {@code 0} when unbound. */
        public final int glfwKey;
        /** Required modifier bitmask ({@code KEYMOD_*}). */
        public final int mods;
        /** Activation context ({@code KEYCTX_*}). */
        public final int context;

        /**
         * Creates an immutable {@code KeybindSpec} with an explicit translation key.
         *
         * @throws NullPointerException if {@code id}, {@code translationKey}, or {@code category} is {@code null}
         */
        public KeybindSpec(
            String id,
            String translationKey,
            String category,
            int glfwKey,
            int mods,
            int context
        ) {
            this.id = Objects.requireNonNull(id, "id");
            this.translationKey = Objects.requireNonNull(translationKey, "translationKey");
            this.category = Objects.requireNonNull(category, "category");
            this.glfwKey = glfwKey;
            this.mods = mods;
            this.context = context;
        }

        /**
         * Creates an immutable {@code KeybindSpec}, deriving {@link #translationKey} from {@code id}
         * via {@link HostKeybindBridge#defaultTranslationKey(String)}.
         */
        public KeybindSpec(String id, String category, int glfwKey, int mods, int context) {
            this(id, defaultTranslationKey(Objects.requireNonNull(id, "id")), category, glfwKey, mods, context);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof KeybindSpec)) {
                return false;
            }
            KeybindSpec other = (KeybindSpec) o;
            return glfwKey == other.glfwKey
                && mods == other.mods
                && context == other.context
                && id.equals(other.id)
                && translationKey.equals(other.translationKey)
                && category.equals(other.category);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, translationKey, category, glfwKey, mods, context);
        }

        @Override
        public String toString() {
            return "KeybindSpec(id=" + id + ", key=" + translationKey + ", cat=" + category
                + ", glfw=" + glfwKey + ", mods=" + mods + ", ctx=" + context + ")";
        }
    }

    /**
     * Derives the canonical vanilla translation key for a {@code "ns:path"} identifier
     * ({@code "key.<ns>.<path>"}), or {@code "key.marrow.<id>"} when {@code id} has no colon.
     */
    public static String defaultTranslationKey(String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        int colon = id.indexOf(':');
        if (colon > 0 && colon < id.length() - 1) {
            return "key." + id.substring(0, colon) + "." + id.substring(colon + 1);
        }
        return "key.marrow." + id;
    }

    /**
     * Decodes {@code TBL_KEYBIND} ({@code 13}) from an {@code MCNT} v1 section into an
     * unmodifiable list of {@link KeybindSpec} records.
     *
     * <p>Exact 32-byte little-endian layout from {@code packages/game/content/codec.blood}:
     * {@code id_hash:u64@0, name_off:u32@8, name_len:u32@12, category_off:u32@16,
     * category_len:u32@20, default_key:u16@24, mod_mask:u16@26, context:u8@28, pad:u8[3]@29}.
     *
     * @throws IllegalArgumentException if the {@code MCNT} header, directory, or bounds are invalid
     */
    public static List<KeybindSpec> decodeTableFromMcnt(byte[] mcntRaw) {
        if (mcntRaw == null || mcntRaw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("invalid MCNT: truncated header");
        }
        if (Xxh64.le32(mcntRaw, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad magic");
        }
        if (Xxh64.le32(mcntRaw, 4) != ItemDef88.MCNT_VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported version");
        }
        if (Xxh64.le32(mcntRaw, 12) != ItemDef88.MCNT_TABLE_COUNT) {
            throw new IllegalArgumentException("invalid MCNT: bad table count");
        }
        long total = Xxh64.le64(mcntRaw, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > mcntRaw.length) {
            throw new IllegalArgumentException("invalid MCNT: bad total length");
        }
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, 28));
        checkMcntRange(poolOff, poolLen, total, "string pool");

        int dirBase = ItemDef88.MCNT_HEADER_BYTES + TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        long tblOff = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, dirBase));
        long tblCnt = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, dirBase + 4));
        int stride = Xxh64.le32(mcntRaw, dirBase + 8);
        if (stride != STRIDE_KEYBIND) {
            throw new IllegalArgumentException("invalid MCNT: bad TBL_KEYBIND stride " + stride);
        }
        if (tblCnt > MAX_KEYBINDS) {
            throw new IllegalArgumentException("invalid MCNT: TBL_KEYBIND too large " + tblCnt);
        }
        checkMcntRange(tblOff, tblCnt * STRIDE_KEYBIND, total, "TBL_KEYBIND");

        int count = (int) tblCnt;
        if (count == 0) {
            return Collections.emptyList();
        }
        int base = (int) tblOff;
        int po = (int) poolOff;
        int pl = (int) poolLen;
        List<KeybindSpec> out = new ArrayList<KeybindSpec>(count);
        for (int i = 0; i < count; i++) {
            int at = base + i * STRIDE_KEYBIND;
            String id = decodePoolUtf8(mcntRaw, po, pl, Xxh64.le32(mcntRaw, at + 8), Xxh64.le32(mcntRaw, at + 12));
            String cat = decodePoolUtf8(mcntRaw, po, pl, Xxh64.le32(mcntRaw, at + 16), Xxh64.le32(mcntRaw, at + 20));
            int defaultKey = le16(mcntRaw, at + 24);
            int modMask = le16(mcntRaw, at + 26);
            int context = mcntRaw[at + 28] & 0xFF;
            if (!id.isEmpty() && !cat.isEmpty()) {
                out.add(new KeybindSpec(id, defaultTranslationKey(id), cat, defaultKey, modMask, context));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Converts a GLFW keyboard key code into its LWJGL 2 {@code Keyboard.KEY_*} code for
     * Minecraft {@code 1.7.10}, returning {@code 0} ({@code KEY_NONE}) for unmapped codes.
     */
    public static int glfwToLwjgl2Key(int glfw) {
        if (glfw <= 0 || glfw >= GLFW_TO_LWJGL2.length) {
            return LWJGL2_KEY_NONE;
        }
        return GLFW_TO_LWJGL2[glfw];
    }

    /**
     * Converts an LWJGL 2 {@code Keyboard.KEY_*} code from Minecraft {@code 1.7.10} back into
     * its GLFW keyboard key code, returning {@code 0} ({@link #KEY_UNBOUND}) when unmapped.
     */
    public static int lwjgl2ToGlfwKey(int lwjgl) {
        if (lwjgl <= 0 || lwjgl >= LWJGL2_TO_GLFW.length) {
            return KEY_UNBOUND;
        }
        return LWJGL2_TO_GLFW[lwjgl];
    }

    /**
     * Registers {@code specs} into vanilla Minecraft's {@code Options.keyMappings}
     * ({@code 1.21.1} / {@code 26.1.2}) or {@code GameSettings.keyBindings} ({@code 1.7.10}).
     *
     * <p>Deduplicates against both existing vanilla entries and duplicate entries within
     * {@code specs} (by translation key / {@code getName()} / {@code getKeyDescription()}), caps
     * the total registered array length at {@link #MAX_KEYBINDS}, registers new categories before
     * attaching mappings, and triggers {@code KeyMapping.resetMapping()} (or
     * {@code KeyBinding.resetKeyBindingArrayAndHash()} on {@code 1.7.10}).
     *
     * <p>Fails closed returning {@code 0} on {@code null} {@code optionsOrSettings}, {@code null}
     * or empty {@code specs}, {@code null} {@code symbols}, unsupported {@code mcVersion}, missing
     * required {@link SymbolTable} entries, or reflective mutation failure.
     *
     * @return number of newly registered keybinds ({@code >= 0})
     */
    public static int registerKeybinds(
        int mcVersion,
        Object optionsOrSettings,
        List<KeybindSpec> specs,
        SymbolTable symbols,
        ClassLoader loader,
        HostDiagRing diag
    ) {
        if (optionsOrSettings == null || specs == null || specs.isEmpty() || symbols == null) {
            return 0;
        }
        ClassLoader cl = inferClassLoader(optionsOrSettings, loader);
        if (mcVersion == HostAbi.MC_1_7_10) {
            return register17(optionsOrSettings, specs, symbols, cl, diag);
        }
        if (mcVersion == HostAbi.MC_1_21_1) {
            return register21(optionsOrSettings, specs, symbols, cl, diag);
        }
        if (mcVersion >= HostAbi.MC_26_1_2) {
            return register26(optionsOrSettings, specs, symbols, cl, diag);
        }
        warn(diag, DIAG_WARN, "Unsupported mcVersion for keybind registration: " + mcVersion);
        return 0;
    }

    /**
     * Reads the current (possibly user-rebound) key code from a vanilla {@code KeyMapping}
     * ({@code 1.21.1} / {@code 26.1.2}) or {@code KeyBinding} ({@code 1.7.10}) instance.
     *
     * <p>Returns a GLFW key code ({@code >= 32}), a 1-based Marrow mouse code ({@code 1..8}) when
     * {@code InputConstants$Type.MOUSE} is bound and mapped (or a {@code 1.7.10} LWJGL 2 mouse
     * code {@code -100..-93} is bound), or {@code 0} ({@link #KEY_UNBOUND}) when unbound,
     * unmapped, or missing required {@link SymbolTable} entries.
     */
    public static int readCurrentKeyCode(int mcVersion, Object keyMapping, SymbolTable symbols) {
        return readCurrentKeyCode(mcVersion, keyMapping, symbols, null);
    }

    /**
     * Variant of {@link #readCurrentKeyCode(int, Object, SymbolTable)} that records diagnostic
     * warnings to {@code diag} when reflective lookup or invocation fails.
     */
    public static int readCurrentKeyCode(
        int mcVersion,
        Object keyMapping,
        SymbolTable symbols,
        HostDiagRing diag
    ) {
        if (keyMapping == null || symbols == null) {
            return KEY_UNBOUND;
        }
        ClassLoader cl = inferClassLoader(keyMapping, null);
        try {
            if (mcVersion == HostAbi.MC_1_7_10) {
                Class<?> clsKb = loadMappedClass(symbols, M_KEY_BINDING_17, cl);
                if (clsKb == null || !clsKb.isInstance(keyMapping)) {
                    return KEY_UNBOUND;
                }
                MethodHandle getCode = unreflectOpt(
                    findMappedMethod(symbols, clsKb, M_KEY_BINDING_17, "getKeyCode", "()I", false, NO_PARAMS),
                    diag
                );
                if (getCode == null) {
                    return KEY_UNBOUND;
                }
                int lwjgl = (Integer) getCode.invoke(keyMapping);
                return decodeLwjgl2Binding(lwjgl);
            }
            if (mcVersion == HostAbi.MC_1_21_1 || mcVersion >= HostAbi.MC_26_1_2) {
                Class<?> clsKm = loadMappedClass(symbols, M_KEY_MAPPING, cl);
                Class<?> clsInputKey = loadMappedClass(symbols, M_INPUT_KEY, cl);
                if (clsKm == null || clsInputKey == null || !clsKm.isInstance(keyMapping)) {
                    return KEY_UNBOUND;
                }
                Field keyField = findMappedField(symbols, clsKm, M_KEY_MAPPING, "key", false);
                MethodHandle getValue = unreflectOpt(
                    findMappedMethod(symbols, clsInputKey, M_INPUT_KEY, "getValue", "()I", false, NO_PARAMS),
                    diag
                );
                if (keyField == null || getValue == null) {
                    return KEY_UNBOUND;
                }
                makeAccessible(keyField);
                Object keyObj = keyField.get(keyMapping);
                if (keyObj == null || !clsInputKey.isInstance(keyObj)) {
                    return KEY_UNBOUND;
                }
                int value = (Integer) getValue.invoke(keyObj);
                InputTypeBinding types = bindOptionalInputTypes(symbols, clsInputKey, cl);
                if (types.getType != null) {
                    Object typeObj = types.getType.invoke(keyObj);
                    if (types.mouse != null && typeObj == types.mouse) {
                        return (value >= 0 && value < MARROW_MOUSE_MAX) ? (value + 1) : KEY_UNBOUND;
                    }
                    if (typeObj != null && types.keysym != null && typeObj != types.keysym) {
                        return KEY_UNBOUND;
                    }
                }
                return value >= GLFW_KEY_MIN ? value : KEY_UNBOUND;
            }
            return KEY_UNBOUND;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_READ, "Failed reading current key code for mc=" + mcVersion + ": " + t);
            return KEY_UNBOUND;
        }
    }

    // -----------------------------------------------------------------------
    // Marrow keybind ownership tracking, vanilla map restoration, and conflicts
    // -----------------------------------------------------------------------

    /** Returns the shared {@link MarrowBridge.KeybindHook} backed by this bridge's tracking state. */
    public static MarrowBridge.KeybindHook bridgeHook() {
        return BRIDGE_HOOK;
    }

    /**
     * Returns {@code true} when {@code keyMapping} was created and registered by this bridge.
     */
    public static boolean isMarrowKeybind(Object keyMapping) {
        if (keyMapping == null || !hasAnyTracked) {
            return false;
        }
        synchronized (TRACKING_LOCK) {
            return lookupSpecLocked(keyMapping) != null;
        }
    }

    /**
     * Returns the {@link KeybindSpec} associated with a Marrow-registered {@code KeyMapping} /
     * {@code KeyBinding} instance, or {@code null} for vanilla/untracked instances.
     */
    public static KeybindSpec specFor(Object keyMapping) {
        if (keyMapping == null || !hasAnyTracked) {
            return null;
        }
        synchronized (TRACKING_LOCK) {
            return lookupSpecLocked(keyMapping);
        }
    }

    /**
     * Returns {@code true} when two {@code KEYCTX_*} activation contexts overlap.
     * {@link #KEYCTX_GUI} and {@link #KEYCTX_INGAME} are disjoint; {@link #KEYCTX_UNIVERSAL} and
     * {@link #KEYCTX_ANY} overlap every context.
     */
    public static boolean contextsOverlap(int ctxA, int ctxB) {
        if (ctxA == KEYCTX_UNIVERSAL || ctxA == KEYCTX_ANY
            || ctxB == KEYCTX_UNIVERSAL || ctxB == KEYCTX_ANY) {
            return true;
        }
        return ctxA == ctxB;
    }

    /**
     * Returns {@code true} when {@code KeyMapping.same(first, second)} should be vetoed to
     * {@code false} because the pair involves at least one Marrow-registered keybind whose
     * activation context does not overlap or whose required modifier mask differs.
     *
     * <p>Vanilla keybinds default to {@link #KEYCTX_INGAME} with {@code mods = 0}, except
     * {@code key.screenshot} and {@code key.fullscreen} which are treated as
     * {@link #KEYCTX_UNIVERSAL}. Vanilla-vs-vanilla pairs and self-comparisons return
     * {@code false} (never suppressed).
     */
    public static boolean shouldSuppressConflict(Object first, Object second) {
        if (first == null || second == null || first == second || !hasAnyTracked) {
            return false;
        }
        KeybindSpec specA;
        KeybindSpec specB;
        int ctxA;
        int ctxB;
        synchronized (TRACKING_LOCK) {
            specA = lookupSpecLocked(first);
            specB = lookupSpecLocked(second);
            if (specA == null && specB == null) {
                return false;
            }
            ctxA = specA != null ? specA.context : vanillaContextLocked(first);
            ctxB = specB != null ? specB.context : vanillaContextLocked(second);
        }
        int modsA = specA != null ? specA.mods : 0;
        int modsB = specB != null ? specB.mods : 0;
        return !contextsOverlap(ctxA, ctxB) || modsA != modsB;
    }

    /**
     * Re-purges Marrow-registered instances from every tracked vanilla lookup map using cached
     * field/method bindings (zero {@link SymbolTable} lookups). Invoked from the tail of patched
     * {@code KeyMapping.resetMapping()} and {@code KeyBinding.resetKeyBindingArrayAndHash()}.
     */
    public static void onResetMapping() {
        if (!hasAnyTracked) {
            return;
        }
        synchronized (TRACKING_LOCK) {
            boolean anyLeft = false;
            List<Class<?>> classes = new ArrayList<Class<?>>(TRACKED_CLASSES);
            for (int i = 0; i < classes.size(); i++) {
                Class<?> cls = classes.get(i);
                TrackedKeyClass state = CLASS_STATE.get(cls);
                state.expungeStale();
                if (!state.owned.isEmpty()) {
                    anyLeft = true;
                    if (state.binding != null) {
                        restoreLocked(state, null);
                    }
                }
            }
            hasAnyTracked = anyLeft;
        }
    }

    /**
     * Re-purges Marrow-registered instances from the vanilla lookup map of {@code keyMappingClass}
     * using cached field/method bindings.
     */
    public static void onResetMapping(Class<?> keyMappingClass) {
        if (keyMappingClass == null || !hasAnyTracked) {
            return;
        }
        synchronized (TRACKING_LOCK) {
            if (!TRACKED_CLASSES.contains(keyMappingClass)) {
                return;
            }
            TrackedKeyClass state = CLASS_STATE.get(keyMappingClass);
            state.expungeStale();
            if (!state.owned.isEmpty() && state.binding != null) {
                restoreLocked(state, null);
            }
        }
    }

    /**
     * Restores vanilla's {@code KeyMapping.MAP} ({@code 1.21.1} / {@code 26.1.2}) or
     * {@code KeyBinding.hash} ({@code 1.7.10}) so only non-Marrow keybinds occupy it, caching the
     * resolved reflection handles for subsequent {@link #onResetMapping()} callbacks.
     */
    public static void restoreVanillaKeyMap(int mcVersion, ClassLoader cl, SymbolTable symbols) {
        if (symbols == null || !hasAnyTracked) {
            return;
        }
        ClassLoader useCl = cl != null ? cl : HostKeybindBridge.class.getClassLoader();
        Class<?> cls;
        MapBinding binding;
        if (mcVersion == HostAbi.MC_1_7_10) {
            cls = loadMappedClass(symbols, M_KEY_BINDING_17, useCl);
            if (cls == null) {
                return;
            }
            binding = resolveBinding17(cls, symbols, useCl);
        } else if (mcVersion == HostAbi.MC_1_21_1 || mcVersion >= HostAbi.MC_26_1_2) {
            cls = loadMappedClass(symbols, M_KEY_MAPPING, useCl);
            if (cls == null) {
                return;
            }
            MethodHandle getName = unreflectOpt(
                findMappedMethod(symbols, cls, M_KEY_MAPPING, "getName", "()Ljava/lang/String;", false, NO_PARAMS),
                null
            );
            binding = resolveBindingModern(mcVersion, cls, symbols, getName);
        } else {
            return;
        }
        restoreForClass(cls, binding, null);
    }

    /** Clears tracked Marrow keybind state (for unit tests). */
    static void resetTrackingForTest() {
        synchronized (TRACKING_LOCK) {
            for (Class<?> cls : new ArrayList<Class<?>>(TRACKED_CLASSES)) {
                TrackedKeyClass state = CLASS_STATE.get(cls);
                state.owned.clear();
                state.expungeStale();
                state.binding = null;
            }
            TRACKED_CLASSES.clear();
            hasAnyTracked = false;
        }
    }

    private static void trackMarrowKeybind(Class<?> cls, Object instance, KeybindSpec spec, MapBinding binding) {
        if (cls == null || instance == null || spec == null) {
            return;
        }
        synchronized (TRACKING_LOCK) {
            TrackedKeyClass state = CLASS_STATE.get(cls);
            state.expungeStale();
            state.owned.put(new WeakIdentityKey(instance, state.queue), spec);
            if (binding != null) {
                state.binding = binding;
            }
            TRACKED_CLASSES.add(cls);
            hasAnyTracked = true;
        }
    }

    private static KeybindSpec lookupSpecLocked(Object instance) {
        if (instance == null) {
            return null;
        }
        for (Class<?> cls = instance.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
            if (!TRACKED_CLASSES.contains(cls)) {
                continue;
            }
            TrackedKeyClass state = CLASS_STATE.get(cls);
            if (state.owned.isEmpty()) {
                continue;
            }
            LOOKUP_PROBE.target = instance;
            LOOKUP_PROBE.hash = System.identityHashCode(instance);
            try {
                KeybindSpec spec = state.owned.get(LOOKUP_PROBE);
                if (spec != null) {
                    return spec;
                }
            } finally {
                LOOKUP_PROBE.target = null;
            }
        }
        return null;
    }

    private static boolean isOwnedLocked(TrackedKeyClass state, Object instance) {
        if (instance == null || state.owned.isEmpty()) {
            return false;
        }
        LOOKUP_PROBE.target = instance;
        LOOKUP_PROBE.hash = System.identityHashCode(instance);
        try {
            return state.owned.containsKey(LOOKUP_PROBE);
        } finally {
            LOOKUP_PROBE.target = null;
        }
    }

    private static int vanillaContextLocked(Object instance) {
        if (instance == null) {
            return KEYCTX_INGAME;
        }
        for (Class<?> cls = instance.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
            if (!TRACKED_CLASSES.contains(cls)) {
                continue;
            }
            MapBinding binding = CLASS_STATE.get(cls).binding;
            if (binding != null && binding.getName != null) {
                try {
                    Object raw = binding.getName.invoke(instance);
                    if ("key.screenshot".equals(raw) || "key.fullscreen".equals(raw)) {
                        return KEYCTX_UNIVERSAL;
                    }
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                }
                break;
            }
        }
        return KEYCTX_INGAME;
    }

    private static void restoreForClass(Class<?> cls, MapBinding binding, HostDiagRing diag) {
        if (cls == null) {
            return;
        }
        synchronized (TRACKING_LOCK) {
            if (!TRACKED_CLASSES.contains(cls)) {
                return;
            }
            TrackedKeyClass state = CLASS_STATE.get(cls);
            state.expungeStale();
            if (binding != null) {
                state.binding = binding;
            }
            if (!state.owned.isEmpty() && state.binding != null) {
                restoreLocked(state, diag);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void restoreLocked(TrackedKeyClass state, HostDiagRing diag) {
        MapBinding b = state.binding;
        if (b == null) {
            return;
        }
        try {
            if (b.mcVersion == HostAbi.MC_1_7_10) {
                if (b.keybindArrayField == null || b.hashField == null
                    || b.getKeyCode == null || b.clearMap == null || b.addKey == null) {
                    return;
                }
                Object rawList = b.keybindArrayField.get(null);
                Object hashObj = b.hashField.get(null);
                if (!(rawList instanceof List) || hashObj == null) {
                    return;
                }
                List<?> list = (List<?>) rawList;
                b.clearMap.invoke(hashObj);
                for (int i = 0; i < list.size(); i++) {
                    Object kb = list.get(i);
                    if (kb == null || isOwnedLocked(state, kb)) {
                        continue;
                    }
                    int code = (Integer) b.getKeyCode.invoke(kb);
                    b.addKey.invoke(hashObj, code, kb);
                }
                return;
            }
            if (b.mapField == null) {
                return;
            }
            Object rawMap = b.mapField.get(null);
            if (!(rawMap instanceof Map)) {
                return;
            }
            Map<Object, Object> map = (Map<Object, Object>) rawMap;
            if (b.mcVersion >= HostAbi.MC_26_1_2) {
                // In 26.1.2, KeyMapping.MAP is Map<InputConstants.Key, List<KeyMapping>>.
                Iterator<Map.Entry<Object, Object>> it = map.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<Object, Object> entry = it.next();
                    Object val = entry.getValue();
                    if (val instanceof List) {
                        List<?> entries = (List<?>) val;
                        for (int i = entries.size() - 1; i >= 0; i--) {
                            if (isOwnedLocked(state, entries.get(i))) {
                                entries.remove(i);
                            }
                        }
                        if (entries.isEmpty()) {
                            it.remove();
                        }
                    } else if (isOwnedLocked(state, val)) {
                        it.remove();
                    }
                }
                return;
            }
            // In 1.21.1, KeyMapping.MAP is a 1-to-1 Map<InputConstants.Key, KeyMapping>.
            if (b.allField == null || b.keyField == null) {
                return;
            }
            Object rawAll = b.allField.get(null);
            if (!(rawAll instanceof Map)) {
                return;
            }
            Map<?, ?> all = (Map<?, ?>) rawAll;
            map.clear();
            for (Object km : all.values()) {
                if (km == null || isOwnedLocked(state, km)) {
                    continue;
                }
                Object keyObj = b.keyField.get(km);
                if (keyObj != null) {
                    map.put(keyObj, km);
                }
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_RESTORE, "Failed restoring vanilla key map for mc=" + b.mcVersion + ": " + t);
        }
    }

    private static MapBinding resolveBindingModern(
        int mcVersion, Class<?> clsKm, SymbolTable symbols, MethodHandle getName
    ) {
        Field allField = findMappedField(symbols, clsKm, M_KEY_MAPPING, "ALL", true);
        Field mapField = findMappedField(symbols, clsKm, M_KEY_MAPPING, "MAP", true);
        Field keyField = findMappedField(symbols, clsKm, M_KEY_MAPPING, "key", false);
        try {
            if (allField != null) {
                makeAccessible(allField);
            }
            if (mapField != null) {
                makeAccessible(mapField);
            }
            if (keyField != null) {
                makeAccessible(keyField);
            }
        } catch (RuntimeException e) {
            return getName != null ? MapBinding.modern(mcVersion, null, null, null, getName) : null;
        }
        if (mapField == null && getName == null) {
            return null;
        }
        return MapBinding.modern(mcVersion, allField, mapField, keyField, getName);
    }

    private static MapBinding resolveBinding17(Class<?> clsKb, SymbolTable symbols, ClassLoader cl) {
        Field arrField = findMappedField(symbols, clsKb, M_KEY_BINDING_17, "keybindArray", true);
        Field hashField = findMappedField(symbols, clsKb, M_KEY_BINDING_17, "hash", true);
        Class<?> clsIntHash = loadMappedClass(symbols, M_INT_HASH_MAP_17, cl);
        if (arrField == null || hashField == null || clsIntHash == null) {
            return null;
        }
        MethodHandle getKeyCode = unreflectOpt(
            findMappedMethod(symbols, clsKb, M_KEY_BINDING_17, "getKeyCode", "()I", false, NO_PARAMS),
            null
        );
        MethodHandle clearMap = unreflectOpt(
            findMappedMethod(symbols, clsIntHash, M_INT_HASH_MAP_17, "clearMap", "()V", false, NO_PARAMS),
            null
        );
        MethodHandle addKey = unreflectOpt(
            findMappedMethod(
                symbols, clsIntHash, M_INT_HASH_MAP_17, "addKey", "(ILjava/lang/Object;)V",
                false, new Class<?>[] { int.class, Object.class }
            ),
            null
        );
        if (getKeyCode == null || clearMap == null || addKey == null) {
            return null;
        }
        try {
            makeAccessible(arrField);
            makeAccessible(hashField);
        } catch (RuntimeException e) {
            return null;
        }
        return MapBinding.legacy17(arrField, hashField, getKeyCode, clearMap, addKey);
    }

    private static final class TrackedKeyClass {
        final ReferenceQueue<Object> queue = new ReferenceQueue<Object>();
        final Map<WeakIdentityKey, KeybindSpec> owned = new HashMap<WeakIdentityKey, KeybindSpec>();
        MapBinding binding;

        void expungeStale() {
            Reference<?> ref;
            while ((ref = queue.poll()) != null) {
                owned.remove(ref);
            }
        }
    }

    private static final class MapBinding {
        final int mcVersion;
        final Field allField;
        final Field mapField;
        final Field keyField;
        final MethodHandle getName;
        final Field keybindArrayField;
        final Field hashField;
        final MethodHandle getKeyCode;
        final MethodHandle clearMap;
        final MethodHandle addKey;

        private MapBinding(
            int mcVersion,
            Field allField,
            Field mapField,
            Field keyField,
            MethodHandle getName,
            Field keybindArrayField,
            Field hashField,
            MethodHandle getKeyCode,
            MethodHandle clearMap,
            MethodHandle addKey
        ) {
            this.mcVersion = mcVersion;
            this.allField = allField;
            this.mapField = mapField;
            this.keyField = keyField;
            this.getName = getName;
            this.keybindArrayField = keybindArrayField;
            this.hashField = hashField;
            this.getKeyCode = getKeyCode;
            this.clearMap = clearMap;
            this.addKey = addKey;
        }

        static MapBinding modern(
            int mcVersion, Field allField, Field mapField, Field keyField, MethodHandle getName
        ) {
            return new MapBinding(mcVersion, allField, mapField, keyField, getName, null, null, null, null, null);
        }

        static MapBinding legacy17(
            Field arrField, Field hashField, MethodHandle getKeyCode, MethodHandle clearMap, MethodHandle addKey
        ) {
            return new MapBinding(HostAbi.MC_1_7_10, null, null, null, null, arrField, hashField, getKeyCode, clearMap, addKey);
        }
    }

    private static final class WeakIdentityKey extends WeakReference<Object> {
        final int hash;

        WeakIdentityKey(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.hash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            Object a = get();
            if (a == null) {
                return false;
            }
            if (other instanceof WeakIdentityKey) {
                return a == ((WeakIdentityKey) other).get();
            }
            if (other instanceof IdentityProbe) {
                return a == ((IdentityProbe) other).target;
            }
            return false;
        }
    }

    private static final class IdentityProbe {
        Object target;
        int hash;

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (other instanceof WeakIdentityKey) {
                Object v = ((WeakIdentityKey) other).get();
                return v != null && v == target;
            }
            return other == this;
        }
    }

    // -----------------------------------------------------------------------
    // 1.7.10 registration (GameSettings.keyBindings + KeyBinding)
    // -----------------------------------------------------------------------

    private static int register17(
        Object settings,
        List<KeybindSpec> specs,
        SymbolTable symbols,
        ClassLoader cl,
        HostDiagRing diag
    ) {
        Class<?> clsSettings = loadMappedClass(symbols, M_GAME_SETTINGS_17, cl);
        Class<?> clsKb = loadMappedClass(symbols, M_KEY_BINDING_17, cl);
        if (clsSettings == null || clsKb == null) {
            warn(diag, DIAG_MISSING, "Missing 1.7.10 GameSettings/KeyBinding class mapping");
            return 0;
        }
        if (!clsSettings.isInstance(settings)) {
            warn(diag, DIAG_WARN, "Expected 1.7.10 GameSettings instance, got " + settings.getClass().getName());
            return 0;
        }
        Field bindingsField = findArrayField(symbols, clsSettings, M_GAME_SETTINGS_17, "keyBindings", clsKb);
        MethodHandle getDesc = unreflectOpt(
            findMappedMethod(symbols, clsKb, M_KEY_BINDING_17, "getKeyDescription", "()Ljava/lang/String;", false, NO_PARAMS),
            diag
        );
        MethodHandle resetHash = unreflectOpt(
            findMappedMethod(symbols, clsKb, M_KEY_BINDING_17, "resetKeyBindingArrayAndHash", "()V", true, NO_PARAMS),
            diag
        );
        MethodHandle ctor = unreflectCtorOpt(clsKb, new Class<?>[] { String.class, int.class, String.class }, diag);
        if (bindingsField == null || getDesc == null || resetHash == null || ctor == null) {
            warn(diag, DIAG_MISSING, "Missing required 1.7.10 keybind symbol(s); failing closed");
            return 0;
        }
        try {
            Object[] existing = readKeyArray(bindingsField, settings, diag);
            if (existing == null) {
                return 0;
            }
            List<KeybindSpec> toAdd = filterAndCapSpecs(existing, getDesc, specs, diag);
            if (toAdd.isEmpty()) {
                return 0;
            }
            if (!probeWritable(bindingsField, settings, existing, diag)) {
                return 0;
            }
            MapBinding mapBinding = resolveBinding17(clsKb, symbols, cl);
            List<Object> created = new ArrayList<Object>(toAdd.size());
            boolean restored = false;
            try {
                for (int i = 0; i < toAdd.size(); i++) {
                    KeybindSpec spec = toAdd.get(i);
                    int lwjglKey = encodeLwjgl2Binding(spec.glfwKey);
                    Object kb = ctor.invoke(spec.translationKey, lwjglKey, spec.category);
                    created.add(kb);
                    trackMarrowKeybind(clsKb, kb, spec, mapBinding);
                }
                if (!appendAndAssign(bindingsField, settings, existing, created, diag)) {
                    return 0;
                }
                resetHash.invoke();
                restoreForClass(clsKb, mapBinding, diag);
                restored = true;
                info(diag, DIAG_INFO, "Registered " + created.size() + " keybind(s) on 1.7.10");
                return created.size();
            } finally {
                if (!restored && !created.isEmpty()) {
                    restoreForClass(clsKb, mapBinding, diag);
                }
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_WARN, "Failed registering 1.7.10 keybinds: " + t);
            return 0;
        }
    }

    private static int encodeLwjgl2Binding(int code) {
        if (code >= 1 && code <= MARROW_MOUSE_MAX) {
            return LWJGL2_MOUSE_BASE + (code - 1);
        }
        return glfwToLwjgl2Key(code);
    }

    private static int decodeLwjgl2Binding(int lwjgl) {
        if (lwjgl >= LWJGL2_MOUSE_BASE && lwjgl <= LWJGL2_MOUSE_MAX) {
            return (lwjgl - LWJGL2_MOUSE_BASE) + 1;
        }
        return lwjgl2ToGlfwKey(lwjgl);
    }

    // -----------------------------------------------------------------------
    // 1.21.1 registration (Options.keyMappings + KeyMapping + CATEGORY_SORT_ORDER)
    // -----------------------------------------------------------------------

    private static int register21(
        Object options,
        List<KeybindSpec> specs,
        SymbolTable symbols,
        ClassLoader cl,
        HostDiagRing diag
    ) {
        Class<?> clsOptions = loadMappedClass(symbols, M_OPTIONS, cl);
        Class<?> clsKm = loadMappedClass(symbols, M_KEY_MAPPING, cl);
        if (clsOptions == null || clsKm == null) {
            warn(diag, DIAG_MISSING, "Missing 1.21.1 Options/KeyMapping class mapping");
            return 0;
        }
        if (!clsOptions.isInstance(options)) {
            warn(diag, DIAG_WARN, "Expected 1.21.1 Options instance, got " + options.getClass().getName());
            return 0;
        }
        Field mappingsField = findArrayField(symbols, clsOptions, M_OPTIONS, "keyMappings", clsKm);
        Field sortOrderField = findMappedField(symbols, clsKm, M_KEY_MAPPING, "CATEGORY_SORT_ORDER", true);
        MethodHandle getName = unreflectOpt(
            findMappedMethod(symbols, clsKm, M_KEY_MAPPING, "getName", "()Ljava/lang/String;", false, NO_PARAMS),
            diag
        );
        MethodHandle resetMapping = unreflectOpt(
            findMappedMethod(symbols, clsKm, M_KEY_MAPPING, "resetMapping", "()V", true, NO_PARAMS),
            diag
        );
        MethodHandle ctor3 = unreflectCtorOpt(clsKm, new Class<?>[] { String.class, int.class, String.class }, diag);
        if (mappingsField == null || sortOrderField == null || getName == null || resetMapping == null || ctor3 == null) {
            warn(diag, DIAG_MISSING, "Missing required 1.21.1 keybind symbol(s); failing closed");
            return 0;
        }
        InputTypeBinding types = bindOptionalInputTypes(symbols, null, cl);
        MethodHandle ctor4 = types.clsType != null
            ? unreflectCtorOpt(clsKm, new Class<?>[] { String.class, types.clsType, int.class, String.class }, null)
            : null;
        try {
            Object[] existing = readKeyArray(mappingsField, options, diag);
            if (existing == null) {
                return 0;
            }
            makeAccessible(sortOrderField);
            Object rawSortMap = sortOrderField.get(null);
            if (!(rawSortMap instanceof Map)) {
                warn(diag, DIAG_MISSING, "1.21.1 KeyMapping.CATEGORY_SORT_ORDER is not a Map");
                return 0;
            }
            @SuppressWarnings("unchecked")
            Map<Object, Object> sortOrder = (Map<Object, Object>) rawSortMap;

            List<KeybindSpec> toAdd = filterAndCapSpecs(existing, getName, specs, diag);
            if (toAdd.isEmpty()) {
                return 0;
            }
            if (!probeWritable(mappingsField, options, existing, diag)) {
                return 0;
            }
            if (!ensureCategories21(sortOrder, toAdd, diag)) {
                return 0;
            }
            MapBinding mapBinding = resolveBindingModern(HostAbi.MC_1_21_1, clsKm, symbols, getName);
            List<Object> created = new ArrayList<Object>(toAdd.size());
            boolean restored = false;
            try {
                for (int i = 0; i < toAdd.size(); i++) {
                    KeybindSpec spec = toAdd.get(i);
                    Object km = constructModernKeyMapping(ctor3, ctor4, types.mouse, spec.translationKey, spec.glfwKey, spec.category);
                    created.add(km);
                    trackMarrowKeybind(clsKm, km, spec, mapBinding);
                }
                if (!appendAndAssign(mappingsField, options, existing, created, diag)) {
                    return 0;
                }
                resetMapping.invoke();
                restoreForClass(clsKm, mapBinding, diag);
                restored = true;
                info(diag, DIAG_INFO, "Registered " + created.size() + " keybind(s) on 1.21.1");
                return created.size();
            } finally {
                if (!restored && !created.isEmpty()) {
                    restoreForClass(clsKm, mapBinding, diag);
                }
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_WARN, "Failed registering 1.21.1 keybinds: " + t);
            return 0;
        }
    }

    private static boolean ensureCategories21(
        Map<Object, Object> sortOrder,
        List<KeybindSpec> specs,
        HostDiagRing diag
    ) {
        try {
            synchronized (sortOrder) {
                int max = 0;
                boolean hasAny = false;
                for (Object v : sortOrder.values()) {
                    if (v instanceof Integer) {
                        int n = (Integer) v;
                        if (!hasAny || n > max) {
                            max = n;
                            hasAny = true;
                        }
                    }
                }
                for (int i = 0; i < specs.size(); i++) {
                    String cat = specs.get(i).category;
                    if (!sortOrder.containsKey(cat)) {
                        if (hasAny && max < Integer.MAX_VALUE) {
                            max++;
                        } else if (!hasAny) {
                            max = 1;
                            hasAny = true;
                        }
                        sortOrder.put(cat, Integer.valueOf(max));
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_WARN, "Failed updating 1.21.1 KeyMapping.CATEGORY_SORT_ORDER: " + t);
            return false;
        }
    }

    // -----------------------------------------------------------------------
    // 26.1.2 registration (Options.keyMappings + KeyMapping + KeyMapping$Category)
    // -----------------------------------------------------------------------

    private static int register26(
        Object options,
        List<KeybindSpec> specs,
        SymbolTable symbols,
        ClassLoader cl,
        HostDiagRing diag
    ) {
        Class<?> clsOptions = loadMappedClass(symbols, M_OPTIONS, cl);
        Class<?> clsKm = loadMappedClass(symbols, M_KEY_MAPPING, cl);
        Class<?> clsCat = loadMappedClass(symbols, M_KEY_CATEGORY_26, cl);
        Class<?> clsId = loadMappedClass(symbols, M_IDENTIFIER_26, cl);
        if (clsOptions == null || clsKm == null || clsCat == null || clsId == null) {
            warn(diag, DIAG_MISSING, "Missing 26.1.2 Options/KeyMapping/Category/Identifier class mapping");
            return 0;
        }
        if (!clsOptions.isInstance(options)) {
            warn(diag, DIAG_WARN, "Expected 26.1.2 Options instance, got " + options.getClass().getName());
            return 0;
        }
        Field mappingsField = findArrayField(symbols, clsOptions, M_OPTIONS, "keyMappings", clsKm);
        MethodHandle getName = unreflectOpt(
            findMappedMethod(symbols, clsKm, M_KEY_MAPPING, "getName", "()Ljava/lang/String;", false, NO_PARAMS),
            diag
        );
        MethodHandle resetMapping = unreflectOpt(
            findMappedMethod(symbols, clsKm, M_KEY_MAPPING, "resetMapping", "()V", true, NO_PARAMS),
            diag
        );
        MethodHandle idFactory = unreflectOpt(
            findMappedMethod(
                symbols, clsId, M_IDENTIFIER_26, "fromNamespaceAndPath",
                "(Ljava/lang/String;Ljava/lang/String;)L" + M_IDENTIFIER_26 + ";",
                true, new Class<?>[] { String.class, String.class }
            ),
            diag
        );
        MethodHandle catRegister = unreflectOpt(
            findMappedMethod(
                symbols, clsCat, M_KEY_CATEGORY_26, "register",
                "(L" + M_IDENTIFIER_26 + ";)L" + M_KEY_CATEGORY_26 + ";",
                true, new Class<?>[] { clsId }
            ),
            diag
        );
        MethodHandle ctor3 = unreflectCtorOpt(clsKm, new Class<?>[] { String.class, int.class, clsCat }, diag);
        if (mappingsField == null || getName == null || resetMapping == null
            || idFactory == null || catRegister == null || ctor3 == null) {
            warn(diag, DIAG_MISSING, "Missing required 26.1.2 keybind symbol(s); failing closed");
            return 0;
        }
        Field catSortOrderField = findMappedField(symbols, clsCat, M_KEY_CATEGORY_26, "SORT_ORDER", true);
        MethodHandle catId = unreflectOpt(
            findMappedMethod(
                symbols, clsCat, M_KEY_CATEGORY_26, "id",
                "()L" + M_IDENTIFIER_26 + ";",
                false, NO_PARAMS
            ),
            null
        );
        MethodHandle kmGetCat = unreflectOpt(
            findMappedMethod(
                symbols, clsKm, M_KEY_MAPPING, "getCategory",
                "()L" + M_KEY_CATEGORY_26 + ";",
                false, NO_PARAMS
            ),
            null
        );
        InputTypeBinding types = bindOptionalInputTypes(symbols, null, cl);
        MethodHandle ctor4 = types.clsType != null
            ? unreflectCtorOpt(clsKm, new Class<?>[] { String.class, types.clsType, int.class, clsCat }, null)
            : null;
        try {
            Object[] existing = readKeyArray(mappingsField, options, diag);
            if (existing == null) {
                return 0;
            }
            List<KeybindSpec> toAdd = filterAndCapSpecs(existing, getName, specs, diag);
            if (toAdd.isEmpty()) {
                return 0;
            }
            if (!probeWritable(mappingsField, options, existing, diag)) {
                return 0;
            }
            Map<String, Object> categoryInstances = resolveCategories26(
                clsCat, catSortOrderField, catId, kmGetCat, idFactory, catRegister, existing, toAdd, diag
            );
            if (categoryInstances == null) {
                return 0;
            }
            MapBinding mapBinding = resolveBindingModern(HostAbi.MC_26_1_2, clsKm, symbols, getName);
            List<Object> created = new ArrayList<Object>(toAdd.size());
            boolean restored = false;
            try {
                for (int i = 0; i < toAdd.size(); i++) {
                    KeybindSpec spec = toAdd.get(i);
                    String[] parts = toCategoryIdentifier(spec.category, spec.id);
                    Object catObj = categoryInstances.get(parts[0] + ":" + parts[1]);
                    if (catObj == null) {
                        warn(diag, DIAG_WARN, "Missing resolved 26.1.2 category for " + spec.category);
                        return 0;
                    }
                    Object km = constructModernKeyMapping(ctor3, ctor4, types.mouse, spec.translationKey, spec.glfwKey, catObj);
                    created.add(km);
                    trackMarrowKeybind(clsKm, km, spec, mapBinding);
                }
                if (!appendAndAssign(mappingsField, options, existing, created, diag)) {
                    return 0;
                }
                resetMapping.invoke();
                restoreForClass(clsKm, mapBinding, diag);
                restored = true;
                info(diag, DIAG_INFO, "Registered " + created.size() + " keybind(s) on 26.1.2");
                return created.size();
            } finally {
                if (!restored && !created.isEmpty()) {
                    restoreForClass(clsKm, mapBinding, diag);
                }
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_WARN, "Failed registering 26.1.2 keybinds: " + t);
            return 0;
        }
    }

    private static Map<String, Object> resolveCategories26(
        Class<?> clsCat,
        Field sortOrderField,
        MethodHandle catId,
        MethodHandle kmGetCat,
        MethodHandle idFactory,
        MethodHandle catRegister,
        Object[] existing,
        List<KeybindSpec> specs,
        HostDiagRing diag
    ) throws Throwable {
        // KeyBindsList in 26.1.2 compares KeyMapping$Category by reference equality (if_acmpeq),
        // so every KeyMapping in a category must share the canonical instance registered in SORT_ORDER.
        Map<String, Object> byKey = new HashMap<String, Object>();
        synchronized (clsCat) {
            seedCategoriesFromSortOrder(byKey, clsCat, sortOrderField, catId);
            seedCategoriesFromExisting(byKey, clsCat, kmGetCat, catId, existing);

            Map<String, String[]> needed = new LinkedHashMap<String, String[]>();
            for (int i = 0; i < specs.size(); i++) {
                KeybindSpec spec = specs.get(i);
                String[] parts = toCategoryIdentifier(spec.category, spec.id);
                String key = parts[0] + ":" + parts[1];
                if (!byKey.containsKey(key)) {
                    needed.put(key, parts);
                }
            }
            for (Map.Entry<String, String[]> e : needed.entrySet()) {
                String[] parts = e.getValue();
                Object idObj = idFactory.invoke(parts[0], parts[1]);
                if (idObj == null) {
                    warn(diag, DIAG_WARN, "Identifier.fromNamespaceAndPath returned null for " + e.getKey());
                    return null;
                }
                try {
                    Object registered = catRegister.invoke(idObj);
                    if (registered == null || !clsCat.isInstance(registered)) {
                        warn(diag, DIAG_WARN, "KeyMapping$Category.register returned invalid value for " + e.getKey());
                        return null;
                    }
                    byKey.put(e.getKey(), registered);
                } catch (IllegalArgumentException already) {
                    seedCategoriesFromSortOrder(byKey, clsCat, sortOrderField, catId);
                    if (!byKey.containsKey(e.getKey())) {
                        warn(diag, DIAG_WARN, "26.1.2 category already registered but unreadable: " + e.getKey());
                        return null;
                    }
                }
            }
        }
        return byKey;
    }

    private static void seedCategoriesFromSortOrder(
        Map<String, Object> byKey,
        Class<?> clsCat,
        Field sortOrderField,
        MethodHandle catId
    ) throws Throwable {
        if (sortOrderField == null || catId == null) {
            return;
        }
        try {
            makeAccessible(sortOrderField);
            Object raw = sortOrderField.get(null);
            if (!(raw instanceof List)) {
                return;
            }
            List<?> list = (List<?>) raw;
            for (int i = 0; i < list.size(); i++) {
                Object entry = list.get(i);
                if (entry != null && clsCat.isInstance(entry)) {
                    Object id = catId.invoke(entry);
                    if (id != null) {
                        byKey.putIfAbsent(id.toString(), entry);
                    }
                }
            }
        } catch (IllegalAccessException | RuntimeException ignore) {
            // Optional seed when SORT_ORDER is inaccessible; caller handles register() cleanly.
        }
    }

    private static void seedCategoriesFromExisting(
        Map<String, Object> byKey,
        Class<?> clsCat,
        MethodHandle kmGetCat,
        MethodHandle catId,
        Object[] existing
    ) throws Throwable {
        if (kmGetCat == null || catId == null) {
            return;
        }
        for (int i = 0; i < existing.length; i++) {
            Object km = existing[i];
            if (km == null) {
                continue;
            }
            Object cat = kmGetCat.invoke(km);
            if (cat != null && clsCat.isInstance(cat)) {
                Object id = catId.invoke(cat);
                if (id != null) {
                    byKey.putIfAbsent(id.toString(), cat);
                }
            }
        }
    }

    /**
     * Converts a keybind category string and optional {@code "ns:path"} spec id into a valid
     * Minecraft {@code Identifier} {@code [namespace, path]} pair for {@code 26.1.2}.
     */
    static String[] toCategoryIdentifier(String category, String specId) {
        if (category.startsWith("key.categories.")) {
            String rest = category.substring("key.categories.".length());
            if (VANILLA_CATEGORIES_26.contains(rest)) {
                return new String[] { "minecraft", rest };
            }
            int dot = rest.indexOf('.');
            if (dot > 0 && dot < rest.length() - 1) {
                return new String[] { sanitizeNamespace(rest.substring(0, dot)), sanitizePath(rest.substring(dot + 1)) };
            }
            return new String[] { "marrow", sanitizePath(rest) };
        }
        int colon = category.indexOf(':');
        if (colon >= 0) {
            return new String[] {
                sanitizeNamespace(category.substring(0, colon)),
                sanitizePath(category.substring(colon + 1))
            };
        }
        if (category.startsWith("key.category.")) {
            String rest = category.substring("key.category.".length());
            int dot = rest.indexOf('.');
            if (dot > 0 && dot < rest.length() - 1) {
                return new String[] { sanitizeNamespace(rest.substring(0, dot)), sanitizePath(rest.substring(dot + 1)) };
            }
        }
        if (category.startsWith("category.")) {
            String rest = category.substring("category.".length());
            int dot = rest.indexOf('.');
            if (dot > 0 && dot < rest.length() - 1) {
                return new String[] { sanitizeNamespace(rest.substring(0, dot)), sanitizePath(rest.substring(dot + 1)) };
            }
        }
        return new String[] { sanitizeNamespace(extractNamespace(specId)), sanitizePath(category) };
    }

    private static String extractNamespace(String id) {
        if (id == null) {
            return "marrow";
        }
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : "marrow";
    }

    private static String sanitizeNamespace(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "marrow";
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.length() == 0 ? "marrow" : sb.toString();
    }

    private static String sanitizePath(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "misc";
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '/' || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.length() == 0 ? "misc" : sb.toString();
    }

    // -----------------------------------------------------------------------
    // Shared array, deduplication, and reflection helpers
    // -----------------------------------------------------------------------

    private static Object constructModernKeyMapping(
        MethodHandle ctor3,
        MethodHandle ctor4,
        Object mouseType,
        String translationKey,
        int glfwKey,
        Object categoryObj
    ) throws Throwable {
        if (glfwKey >= 1 && glfwKey <= MARROW_MOUSE_MAX) {
            if (ctor4 != null && mouseType != null) {
                return ctor4.invoke(translationKey, mouseType, glfwKey - 1, categoryObj);
            }
            return ctor3.invoke(translationKey, GLFW_KEY_UNKNOWN, categoryObj);
        }
        int code = glfwKey >= GLFW_KEY_MIN ? glfwKey : GLFW_KEY_UNKNOWN;
        return ctor3.invoke(translationKey, code, categoryObj);
    }

    private static Object[] readKeyArray(Field field, Object target, HostDiagRing diag) throws IllegalAccessException {
        try {
            makeAccessible(field);
        } catch (RuntimeException e) {
            warn(diag, DIAG_WARN, "Cannot make field " + field.getName() + " accessible: " + e);
            return null;
        }
        Object raw = field.get(target);
        if (!(raw instanceof Object[])) {
            warn(diag, DIAG_WARN, "Keybind array field " + field.getName() + " is null or non-array");
            return null;
        }
        return (Object[]) raw;
    }

    private static boolean probeWritable(Field field, Object target, Object[] existing, HostDiagRing diag) {
        if (!Modifier.isFinal(field.getModifiers())) {
            return true;
        }
        try {
            field.set(target, existing);
            return true;
        } catch (IllegalAccessException | RuntimeException e) {
            warn(diag, DIAG_WARN, "Cannot write final field " + field.getDeclaringClass().getName()
                + "." + field.getName() + " (failing closed): " + e);
            return false;
        }
    }

    private static boolean appendAndAssign(
        Field field,
        Object target,
        Object[] existing,
        List<Object> created,
        HostDiagRing diag
    ) {
        Class<?> componentType = field.getType().getComponentType();
        Object[] merged = (Object[]) Array.newInstance(componentType, existing.length + created.size());
        System.arraycopy(existing, 0, merged, 0, existing.length);
        for (int i = 0; i < created.size(); i++) {
            merged[existing.length + i] = created.get(i);
        }
        try {
            field.set(target, merged);
            return true;
        } catch (IllegalAccessException | RuntimeException e) {
            warn(diag, DIAG_WARN, "Failed assigning " + field.getName() + ": " + e);
            return false;
        }
    }

    private static List<KeybindSpec> filterAndCapSpecs(
        Object[] existing,
        MethodHandle getName,
        List<KeybindSpec> specs,
        HostDiagRing diag
    ) throws Throwable {
        Set<String> seen = new HashSet<String>(existing.length + specs.size());
        for (int i = 0; i < existing.length; i++) {
            Object entry = existing[i];
            if (entry != null) {
                Object name = getName.invoke(entry);
                if (name instanceof String) {
                    seen.add((String) name);
                }
            }
        }
        int remaining = MAX_KEYBINDS - existing.length;
        if (remaining <= 0) {
            warn(diag, DIAG_CAP, "Keybind cap (" + MAX_KEYBINDS + ") already reached with " + existing.length + " entries");
            return Collections.emptyList();
        }
        List<KeybindSpec> out = new ArrayList<KeybindSpec>(Math.min(specs.size(), remaining));
        int skippedCap = 0;
        for (int i = 0; i < specs.size(); i++) {
            KeybindSpec spec = specs.get(i);
            if (spec == null || spec.translationKey.isEmpty() || spec.category.isEmpty()) {
                continue;
            }
            if (!seen.add(spec.translationKey)) {
                continue;
            }
            if (out.size() >= remaining) {
                skippedCap++;
                continue;
            }
            out.add(spec);
        }
        if (skippedCap > 0) {
            warn(diag, DIAG_CAP, "Skipped " + skippedCap + " keybind(s) beyond MAX_KEYBINDS=" + MAX_KEYBINDS);
        }
        return out;
    }

    private static final class InputTypeBinding {
        static final InputTypeBinding EMPTY = new InputTypeBinding(null, null, null, null);
        final Class<?> clsType;
        final Object keysym;
        final Object mouse;
        final MethodHandle getType;

        InputTypeBinding(Class<?> clsType, Object keysym, Object mouse, MethodHandle getType) {
            this.clsType = clsType;
            this.keysym = keysym;
            this.mouse = mouse;
            this.getType = getType;
        }
    }

    private static InputTypeBinding bindOptionalInputTypes(
        SymbolTable symbols,
        Class<?> clsInputKey,
        ClassLoader cl
    ) {
        Class<?> clsType = loadMappedClass(symbols, M_INPUT_TYPE, cl);
        if (clsType == null) {
            return InputTypeBinding.EMPTY;
        }
        Object keysym = readOptionalStaticField(symbols, clsType, M_INPUT_TYPE, "KEYSYM");
        Object mouse = readOptionalStaticField(symbols, clsType, M_INPUT_TYPE, "MOUSE");
        MethodHandle getType = clsInputKey != null
            ? unreflectOpt(
                findMappedMethod(
                    symbols, clsInputKey, M_INPUT_KEY, "getType",
                    "()L" + M_INPUT_TYPE + ";", false, NO_PARAMS
                ),
                null
            )
            : null;
        return new InputTypeBinding(clsType, keysym, mouse, getType);
    }

    private static Object readOptionalStaticField(
        SymbolTable symbols,
        Class<?> owner,
        String mojangOwner,
        String mojangName
    ) {
        Field f = findMappedField(symbols, owner, mojangOwner, mojangName, true);
        if (f == null) {
            return null;
        }
        try {
            makeAccessible(f);
            return f.get(null);
        } catch (IllegalAccessException | RuntimeException e) {
            return null;
        }
    }

    private static final Class<?>[] NO_PARAMS = new Class<?>[0];

    private static Class<?> loadMappedClass(SymbolTable symbols, String mojangInternal, ClassLoader cl) {
        String mapped = symbols.findClass(mojangInternal);
        if (mapped == null || mapped.isEmpty()) {
            return null;
        }
        String binary = mapped.replace('/', '.');
        try {
            return Class.forName(binary, false, cl);
        } catch (ClassNotFoundException | LinkageError miss) {
            return null;
        }
    }

    private static Field findArrayField(
        SymbolTable symbols,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        Class<?> elementClass
    ) {
        Field f = findMappedField(symbols, owner, mojangOwner, mojangName, false);
        if (f == null || !f.getType().isArray()) {
            return null;
        }
        Class<?> comp = f.getType().getComponentType();
        if (comp.isPrimitive() || !comp.isAssignableFrom(elementClass)) {
            return null;
        }
        return f;
    }

    private static Field findMappedField(
        SymbolTable symbols,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        boolean expectStatic
    ) {
        if (owner == null) {
            return null;
        }
        SymbolTable.Entry entry = symbols.findField(mojangOwner, mojangName);
        if (entry == null || entry.name() == null || entry.name().isEmpty()) {
            return null;
        }
        String name = entry.name();
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers()) == expectStatic) {
                    return f;
                }
            } catch (NoSuchFieldException miss) {
                // Walk superclass chain.
            }
        }
        return null;
    }

    private static Method findMappedMethod(
        SymbolTable symbols,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        String mojangDesc,
        boolean expectStatic,
        Class<?>[] paramTypes
    ) {
        if (owner == null) {
            return null;
        }
        SymbolTable.Entry entry = symbols.findMethod(mojangOwner, mojangName, mojangDesc);
        if (entry == null || entry.name() == null || entry.name().isEmpty()) {
            return null;
        }
        String name = entry.name();
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, paramTypes);
                if (Modifier.isStatic(m.getModifiers()) == expectStatic) {
                    return m;
                }
            } catch (NoSuchMethodException miss) {
                // Walk superclass chain.
            }
        }
        return null;
    }

    private static MethodHandle unreflectOpt(Method m, HostDiagRing diag) {
        if (m == null) {
            return null;
        }
        try {
            if (!Modifier.isPublic(m.getModifiers()) || !Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
                m.setAccessible(true);
            }
            return LOOKUP.unreflect(m);
        } catch (IllegalAccessException | RuntimeException e) {
            warn(diag, DIAG_WARN, "Could not bind method " + m.getName() + ": " + e);
            return null;
        }
    }

    private static MethodHandle unreflectCtorOpt(Class<?> owner, Class<?>[] params, HostDiagRing diag) {
        try {
            Constructor<?> c = owner.getDeclaredConstructor(params);
            if (!Modifier.isPublic(c.getModifiers()) || !Modifier.isPublic(owner.getModifiers())) {
                c.setAccessible(true);
            }
            return LOOKUP.unreflectConstructor(c);
        } catch (NoSuchMethodException | IllegalAccessException | RuntimeException e) {
            warn(diag, DIAG_WARN, "Could not bind constructor on " + owner.getName() + ": " + e);
            return null;
        }
    }

    private static void makeAccessible(Field f) {
        if (!Modifier.isPublic(f.getModifiers())
            || !Modifier.isPublic(f.getDeclaringClass().getModifiers())
            || Modifier.isFinal(f.getModifiers())) {
            f.setAccessible(true);
        }
    }

    private static ClassLoader inferClassLoader(Object instance, ClassLoader explicit) {
        if (explicit != null) {
            return explicit;
        }
        if (instance != null && instance.getClass().getClassLoader() != null) {
            return instance.getClass().getClassLoader();
        }
        ClassLoader ctx = Thread.currentThread().getContextClassLoader();
        return ctx != null ? ctx : HostKeybindBridge.class.getClassLoader();
    }

    private static void rethrowIfFatal(Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        if (t instanceof InvocationTargetException) {
            Throwable cause = t.getCause();
            if (cause instanceof VirtualMachineError) {
                throw (VirtualMachineError) cause;
            }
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

    // -----------------------------------------------------------------------
    // MCNT v1 helpers
    // -----------------------------------------------------------------------

    private static void checkMcntRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || off > total || len > total - off))
            || (len == 0L && off != 0L && (off < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || off > total))) {
            throw new IllegalArgumentException("invalid MCNT: " + name + " out of bounds");
        }
    }

    private static String decodePoolUtf8(byte[] buf, int poolOff, int poolLen, int strOff, int strLen) {
        long o = Integer.toUnsignedLong(strOff);
        long l = Integer.toUnsignedLong(strLen);
        if (l == 0L || o > poolLen || l > poolLen - o) {
            return "";
        }
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer cb = dec.decode(ByteBuffer.wrap(buf, poolOff + (int) o, (int) l));
            return cb.toString();
        } catch (CharacterCodingException bad) {
            return "";
        }
    }

    private static int le16(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    // -----------------------------------------------------------------------
    // Key tables & vanilla 26.1.2 categories
    // -----------------------------------------------------------------------

    private static Set<String> buildVanillaCategories26() {
        Set<String> s = new HashSet<String>(12);
        s.add("movement");
        s.add("misc");
        s.add("multiplayer");
        s.add("gameplay");
        s.add("inventory");
        s.add("creative");
        s.add("spectator");
        s.add("debug");
        return Collections.unmodifiableSet(s);
    }

    // Matches MinecraftAdapter17 and LWJGL 2 org.lwjgl.input.Keyboard constants.
    private static int[] buildLwjgl2ToGlfw() {
        int[] t = new int[LWJGL2_TABLE_SIZE];
        t[0x01] = 256; // Escape
        t[0x02] = 49; t[0x03] = 50; t[0x04] = 51; t[0x05] = 52; t[0x06] = 53; // 1..5
        t[0x07] = 54; t[0x08] = 55; t[0x09] = 56; t[0x0A] = 57; t[0x0B] = 48; // 6..0
        t[0x0C] = 45; t[0x0D] = 61; t[0x0E] = 259; t[0x0F] = 258; // Minus, Equal, Backspace, Tab
        t[0x10] = 81; t[0x11] = 87; t[0x12] = 69; t[0x13] = 82; t[0x14] = 84; // Q W E R T
        t[0x15] = 89; t[0x16] = 85; t[0x17] = 73; t[0x18] = 79; t[0x19] = 80; // Y U I O P
        t[0x1A] = 91; t[0x1B] = 93; t[0x1C] = 257; t[0x1D] = 341; // [, ], Enter, LCtrl
        t[0x1E] = 65; t[0x1F] = 83; t[0x20] = 68; t[0x21] = 70; t[0x22] = 71; // A S D F G
        t[0x23] = 72; t[0x24] = 74; t[0x25] = 75; t[0x26] = 76; // H J K L
        t[0x27] = 59; t[0x28] = 39; t[0x29] = 96; t[0x2A] = 340; t[0x2B] = 92; // ; ' ` LShift \
        t[0x2C] = 90; t[0x2D] = 88; t[0x2E] = 67; t[0x2F] = 86; t[0x30] = 66; // Z X C V B
        t[0x31] = 78; t[0x32] = 77; // N M
        t[0x33] = 44; t[0x34] = 46; t[0x35] = 47; t[0x36] = 344; // , . / RShift
        t[0x38] = 342; t[0x39] = 32; t[0x3A] = 280; // LAlt, Space, CapsLock
        t[0x3B] = 290; t[0x3C] = 291; t[0x3D] = 292; t[0x3E] = 293; t[0x3F] = 294; // F1..F5
        t[0x40] = 295; t[0x41] = 296; t[0x42] = 297; t[0x43] = 298; t[0x44] = 299; // F6..F10
        t[0x57] = 300; t[0x58] = 301; // F11, F12
        t[0x9C] = 335; t[0x9D] = 345; t[0xB8] = 346; // KPEnter, RCtrl, RAlt
        t[0xC7] = 268; t[0xC8] = 265; t[0xC9] = 266; // Home, Up, PageUp
        t[0xCB] = 263; t[0xCD] = 262; // Left, Right
        t[0xCF] = 269; t[0xD0] = 264; t[0xD1] = 267; // End, Down, PageDown
        t[0xD2] = 260; t[0xD3] = 261; // Insert, Delete
        t[0xDB] = 343; t[0xDC] = 347; // LSuper, RSuper
        return t;
    }

    private static int[] buildGlfwToLwjgl2(int[] lwjglToGlfw) {
        int[] inv = new int[GLFW_TABLE_SIZE];
        for (int lwjgl = 1; lwjgl < lwjglToGlfw.length; lwjgl++) {
            int glfw = lwjglToGlfw[lwjgl];
            if (glfw > 0 && glfw < inv.length && inv[glfw] == 0) {
                inv[glfw] = lwjgl;
            }
        }
        return inv;
    }
}
