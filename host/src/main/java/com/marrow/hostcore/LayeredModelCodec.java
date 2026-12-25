package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java parser, validator, and constants for zero-ABI dynamic client model payloads:
 * <ul>
 *   <li>{@value #KEY_ITEM_LAYERS} / {@value #KEY_ITEM_LAYERS_LARGE}: per-stack layered 2D extruded
 *       item sprites consumed by the {@code marrow:layered_item} {@code ItemModel}.</li>
 *   <li>{@value #KEY_ARMOR_LAYERS}: per-stack multi-layer 3D worn armor textures consumed by
 *       {@code EquipmentLayerRenderer}.</li>
 *   <li>Connected-texture ({@code marrow:connected}) neighbor bitmasks, canonical suffixes, and
 *       47-tile index mapping.</li>
 * </ul>
 *
 * <p>No Minecraft classes are referenced so this codec stays safe on dedicated servers and in
 * standalone {@code hostcore} unit tests.
 */
public final class LayeredModelCodec {
    /** Default {@code MCP1} / {@code custom_data} key for {@code marrow:layered_item} layers. */
    public static final String KEY_ITEM_LAYERS = "marrow:item_layers";
    /** Default {@code MCP1} / {@code custom_data} key for large (in-hand) {@code marrow:layered_item} layers. */
    public static final String KEY_ITEM_LAYERS_LARGE = "marrow:item_layers_large";
    /** {@code MCP1} / {@code custom_data} key for per-stack worn armor layers. */
    public static final String KEY_ARMOR_LAYERS = "marrow:armor_layers";

    /** Precomputed {@code xxh64} of {@link #KEY_ITEM_LAYERS}. */
    public static final long HASH_ITEM_LAYERS = Xxh64.hash(KEY_ITEM_LAYERS);
    /** Precomputed {@code xxh64} of {@link #KEY_ITEM_LAYERS_LARGE}. */
    public static final long HASH_ITEM_LAYERS_LARGE = Xxh64.hash(KEY_ITEM_LAYERS_LARGE);
    /** Precomputed {@code xxh64} of {@link #KEY_ARMOR_LAYERS}. */
    public static final long HASH_ARMOR_LAYERS = Xxh64.hash(KEY_ARMOR_LAYERS);

    /** Maximum UTF-8 bytes accepted for a single layer-list payload. */
    public static final int MAX_PAYLOAD_BYTES = 16_384;
    /** Maximum item layers parsed from one payload. */
    public static final int MAX_ITEM_LAYERS = 32;
    /** Maximum armor layers parsed from one payload. */
    public static final int MAX_ARMOR_LAYERS = 16;
    /** Maximum absolute pixel offset (in 16-unit model pixels) for an item layer. */
    public static final float MAX_OFFSET_PX = 32.0f;
    /** Default opaque white ARGB tint. */
    public static final int DEFAULT_TINT = 0xFFFF_FFFF;

    /** Item layer flag: force translucent item render type. */
    public static final int ITEM_FLAG_TRANSLUCENT = 1;
    /** Item layer flag: emit only front/back faces and skip side-edge extrusion. */
    public static final int ITEM_FLAG_NO_EXTRUDE = 1 << 1;
    /** Item layer flag: render only in large (non-GUI/ground/fixed/shelf) display contexts. */
    public static final int ITEM_FLAG_LARGE_ONLY = 1 << 2;
    /** Item layer flag: render only in small display contexts (omitted when large layers apply). */
    public static final int ITEM_FLAG_SMALL_ONLY = 1 << 3;
    /** Item layer flag: use {@code Direction.UP} shade override for flat emissive highlights. */
    public static final int ITEM_FLAG_UNSHADED = 1 << 4;
    /** Item layer flag: omit this layer if its sprite is absent from the atlas. */
    public static final int ITEM_FLAG_SKIP_MISSING = 1 << 5;
    /** Item layer flag: resolve the sprite from the {@code blocks} atlas instead of {@code items}. */
    public static final int ITEM_FLAG_BLOCK_ATLAS = 1 << 6;
    /** Item layer flag: suppress enchantment glint on this layer's quads. */
    public static final int ITEM_FLAG_NO_FOIL = 1 << 7;
    /** Bitmask of all defined item layer flags. */
    public static final int ITEM_FLAGS_MASK = 0xFF;

    /** Armor layer flag: use translucent entity rendering instead of cutout armor rendering. */
    public static final int ARMOR_FLAG_TRANSLUCENT = 1;
    /** Armor layer flag: render at fullbright ({@code 15/15} block and sky light) in the armor layering pass. */
    public static final int ARMOR_FLAG_EMISSIVE = 1 << 1;
    /** Armor layer flag: keep static {@code equipment/*.json} base layers and draw this layer on top. */
    public static final int ARMOR_FLAG_OVERLAY = 1 << 2;
    /** Armor layer flag: prefer the player's override texture (such as an elytra cape) when present. */
    public static final int ARMOR_FLAG_USE_PLAYER_TEXTURE = 1 << 3;
    /** Armor layer flag: skip this layer when its texture resource is absent from the resource manager. */
    public static final int ARMOR_FLAG_SKIP_MISSING = 1 << 4;
    /** Armor layer flag: suppress enchantment glint on this layer. */
    public static final int ARMOR_FLAG_NO_FOIL = 1 << 5;
    /** Armor layer flag: multiply {@code argbTint} by {@code minecraft:dyed_color} when present. */
    public static final int ARMOR_FLAG_DYEABLE = 1 << 6;
    /** Bitmask of all defined armor layer flags. */
    public static final int ARMOR_FLAGS_MASK = 0x7F;

    /** Sentinel texture token in {@code marrow:armor_layers} that hides base layers without drawing. */
    public static final String ARMOR_TEXTURE_NONE = "-";

    // Connected-texture neighbor mask bits (in face-local UV space: U=top, D=bottom, L=left, R=right).
    /** CTM bit: connected to the neighbor above ({@code -V}). */
    public static final int CTM_U = 1;
    /** CTM bit: connected to the neighbor below ({@code +V}). */
    public static final int CTM_D = 1 << 1;
    /** CTM bit: connected to the neighbor on the left ({@code -U}). */
    public static final int CTM_L = 1 << 2;
    /** CTM bit: connected to the neighbor on the right ({@code +U}). */
    public static final int CTM_R = 1 << 3;
    /** CTM bit: connected diagonally up-left (only kept when both {@link #CTM_U} and {@link #CTM_L} are set). */
    public static final int CTM_UL = 1 << 4;
    /** CTM bit: connected diagonally up-right (only kept when both {@link #CTM_U} and {@link #CTM_R} are set). */
    public static final int CTM_UR = 1 << 5;
    /** CTM bit: connected diagonally down-left (only kept when both {@link #CTM_D} and {@link #CTM_L} are set). */
    public static final int CTM_DL = 1 << 6;
    /** CTM bit: connected diagonally down-right (only kept when both {@link #CTM_D} and {@link #CTM_R} are set). */
    public static final int CTM_DR = 1 << 7;

    /** Connected-texture mode. */
    public enum CtmMode {
        /** 4-bit cardinal connections (16 variants: base + 15 {@code u/d/l/r} combinations). */
        CORNERLESS_FULL,
        /** 2-bit horizontal connections (4 variants: base, {@code l}, {@code r}, {@code lr}). */
        HORIZONTAL,
        /** 2-bit vertical connections (4 variants: base, {@code u}, {@code d}, {@code ud}). */
        VERTICAL,
        /** 8-bit cardinal + corner connections (47 canonical variants). */
        FULL;

        /** Parses a mode name (or {@code null} if unknown). */
        public static CtmMode parse(String raw) {
            if (raw == null) return null;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "cornerless_full", "cornerless_16", "cornerless" -> CORNERLESS_FULL;
                case "horizontal", "horiz_4", "horiz" -> HORIZONTAL;
                case "vertical", "vert_4", "vert" -> VERTICAL;
                case "full", "full_47" -> FULL;
                default -> null;
            };
        }
    }

    /** Connected-texture sprite suffix naming scheme. */
    public enum CtmNaming {
        /** Directional suffixes: {@code u}, {@code d}, {@code l}, {@code r}, {@code udlr}, plus {@code _ul/_ur/_dl/_dr} for {@code full}. */
        UDLR,
        /** Dense zero-based index: {@code 0..46} ({@code full}), {@code 0..15} ({@code cornerless_full}), {@code 0..3} ({@code horizontal}/{@code vertical}). */
        INDEX,
        /** Decimal canonical bitmask ({@code 0..255}). */
        MASK;

        /** Parses a naming scheme (defaults to {@link #UDLR} when {@code raw} is {@code null}, returns {@code null} if unknown). */
        public static CtmNaming parse(String raw) {
            if (raw == null || raw.isBlank()) return UDLR;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "udlr" -> UDLR;
                case "index" -> INDEX;
                case "mask" -> MASK;
                default -> null;
            };
        }
    }

    /** One parsed {@code marrow:layered_item} sprite layer. */
    public record ItemLayerSpec(
        String sprite,
        int argbTint,
        int luminosity,
        float offsetX,
        float offsetY,
        int flags
    ) {
        public ItemLayerSpec {
            sprite = sprite == null ? "" : sprite.trim();
            luminosity = clampLuminosity(luminosity);
            offsetX = clampOffset(offsetX);
            offsetY = clampOffset(offsetY);
            flags = flags & ITEM_FLAGS_MASK;
        }

        /** Returns {@code true} when this layer should use a translucent render type. */
        public boolean isTranslucent() {
            return (flags & ITEM_FLAG_TRANSLUCENT) != 0 || ((argbTint >>> 24) & 0xFF) < 255;
        }
    }

    /** One parsed {@code marrow:armor_layers} worn-equipment layer. */
    public record ArmorLayerSpec(
        String layerType,
        String texture,
        int argbTint,
        int luminosity,
        int flags
    ) {
        public ArmorLayerSpec {
            layerType = layerType == null ? "" : layerType.trim().toLowerCase(Locale.ROOT);
            texture = texture == null ? "" : texture.trim();
            luminosity = clampLuminosity(luminosity);
            flags = flags & ARMOR_FLAGS_MASK;
        }

        /** Returns {@code true} when this entry suppresses base layers without drawing a texture. */
        public boolean isHideMarker() {
            return texture.isEmpty() || ARMOR_TEXTURE_NONE.equals(texture);
        }

        /** Returns {@code true} when this entry keeps the static {@code equipment/*.json} base layers. */
        public boolean isOverlay() {
            return (flags & ARMOR_FLAG_OVERLAY) != 0;
        }
    }

    // Standard 47-tile CTM lookup table mapping canonical 8-bit mask -> index 0..46 (or -1 if non-canonical).
    // Ordered in the classic 12x4 CTM sheet layout (0 = isolated, 26 = all 8 connected, 46 = 4-way cross).
    private static final int[] FULL_47_MASKS = {
        // Row 0 (0..11)
        0,
        CTM_R,
        CTM_L | CTM_R,
        CTM_L,
        CTM_D | CTM_R,
        CTM_D | CTM_L,
        CTM_D | CTM_L | CTM_R | CTM_DL,
        CTM_D | CTM_L | CTM_R | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL | CTM_DL | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UR | CTM_DL | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL | CTM_UR | CTM_DL,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL | CTM_UR | CTM_DR,
        // Row 1 (12..23)
        CTM_D,
        CTM_D | CTM_R | CTM_DR,
        CTM_D | CTM_L | CTM_R | CTM_DL | CTM_DR,
        CTM_D | CTM_L | CTM_DL,
        CTM_U | CTM_R,
        CTM_U | CTM_L,
        CTM_U | CTM_D | CTM_R | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_DL,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL | CTM_UR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UR | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_DL | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL | CTM_DL,
        // Row 2 (24..35)
        CTM_U | CTM_D,
        CTM_U | CTM_D | CTM_R | CTM_UR | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL | CTM_UR | CTM_DL | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_UL | CTM_DL,
        CTM_U | CTM_D | CTM_R | CTM_UR,
        CTM_U | CTM_L | CTM_R | CTM_UL,
        CTM_U | CTM_D | CTM_L | CTM_UL,
        CTM_U | CTM_L | CTM_R | CTM_UR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_DL,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL,
        // Row 3 (36..46)
        CTM_U,
        CTM_U | CTM_R | CTM_UR,
        CTM_U | CTM_L | CTM_R | CTM_UL | CTM_UR,
        CTM_U | CTM_L | CTM_UL,
        CTM_D | CTM_L | CTM_R,
        CTM_U | CTM_D | CTM_R,
        CTM_U | CTM_L | CTM_R,
        CTM_U | CTM_D | CTM_L,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UL | CTM_DR,
        CTM_U | CTM_D | CTM_L | CTM_R | CTM_UR | CTM_DL,
        CTM_U | CTM_D | CTM_L | CTM_R
    };

    private static final int[] MASK_TO_FULL_47 = new int[256];

    static {
        Arrays.fill(MASK_TO_FULL_47, -1);
        for (int i = 0; i < FULL_47_MASKS.length; i++) {
            int m = FULL_47_MASKS[i];
            if (MASK_TO_FULL_47[m] != -1) {
                throw new AssertionError("Duplicate FULL_47 mask " + m + " at index " + i);
            }
            MASK_TO_FULL_47[m] = i;
        }
    }

    private LayeredModelCodec() {}

    /** Clamps a luminosity value into {@code 0..15}. */
    public static int clampLuminosity(int lum) {
        if (lum < 0) return 0;
        return Math.min(lum, 15);
    }

    /** Clamps a pixel offset into {@code [-32, 32]}, mapping non-finite values to {@code 0}. */
    public static float clampOffset(float v) {
        if (!Float.isFinite(v)) return 0.0f;
        if (v < -MAX_OFFSET_PX) return -MAX_OFFSET_PX;
        if (v > MAX_OFFSET_PX) return MAX_OFFSET_PX;
        return v == 0.0f ? 0.0f : v;
    }

    /**
     * Parses an ARGB color token: {@code #RRGGBB}, {@code #AARRGGBB}, {@code 0xRRGGBB},
     * {@code 0xAARRGGBB}, or signed/unsigned decimal 32-bit integer. Returns {@code defaultValue}
     * when blank or malformed.
     */
    public static int parseArgb(String raw, int defaultValue) {
        if (raw == null) return defaultValue;
        String s = raw.trim();
        if (s.isEmpty()) return defaultValue;
        try {
            if (s.charAt(0) == '#') {
                String hex = s.substring(1);
                if (hex.length() == 6) {
                    return 0xFF00_0000 | Integer.parseUnsignedInt(hex, 16);
                }
                if (hex.length() == 8) {
                    return Integer.parseUnsignedInt(hex, 16);
                }
                return defaultValue;
            }
            if (s.length() > 2 && s.charAt(0) == '0' && (s.charAt(1) == 'x' || s.charAt(1) == 'X')) {
                String hex = s.substring(2);
                if (hex.length() == 6) {
                    return 0xFF00_0000 | Integer.parseUnsignedInt(hex, 16);
                }
                if (hex.length() >= 1 && hex.length() <= 8) {
                    return Integer.parseUnsignedInt(hex, 16);
                }
                return defaultValue;
            }
            long v = Long.parseLong(s);
            if (v < Integer.MIN_VALUE || v > 0xFFFF_FFFFL) {
                return defaultValue;
            }
            return (int) v;
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    /** Multiplies two {@code 0xAARRGGBB} colors channel-wise. */
    public static int multiplyArgb(int a, int b) {
        if (a == -1) return b;
        if (b == -1) return a;
        int aa = (((a >>> 24) & 0xFF) * ((b >>> 24) & 0xFF) + 127) / 255;
        int ar = (((a >>> 16) & 0xFF) * ((b >>> 16) & 0xFF) + 127) / 255;
        int ag = (((a >>> 8) & 0xFF) * ((b >>> 8) & 0xFF) + 127) / 255;
        int ab = ((a & 0xFF) * (b & 0xFF) + 127) / 255;
        return (aa << 24) | (ar << 16) | (ag << 8) | ab;
    }

    /** Parses a UTF-8 {@code marrow:item_layers} payload slice. */
    public static List<ItemLayerSpec> parseItemLayers(byte[] raw, int off, int len) {
        if (raw == null || off < 0 || len <= 0 || len > MAX_PAYLOAD_BYTES || len > raw.length - off) {
            return List.of();
        }
        return parseItemLayers(new String(raw, off, len, StandardCharsets.UTF_8));
    }

    /**
     * Parses a newline- or semicolon-delimited {@code marrow:item_layers} string.
     * Each record has the form {@code sprite[,argb_tint[,luminosity[,offset_x[,offset_y[,flags]]]]]}.
     */
    public static List<ItemLayerSpec> parseItemLayers(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_PAYLOAD_BYTES) {
            return List.of();
        }
        ArrayList<ItemLayerSpec> out = null;
        int n = text.length();
        int start = 0;
        while (start < n) {
            int end = nextRecordEnd(text, start, n);
            if (end > start) {
                ItemLayerSpec spec = parseItemLayerLine(text, start, end);
                if (spec != null) {
                    if (out == null) out = new ArrayList<>(4);
                    out.add(spec);
                    if (out.size() >= MAX_ITEM_LAYERS) break;
                }
            }
            start = end + 1;
        }
        return out == null ? List.of() : Collections.unmodifiableList(out);
    }

    private static ItemLayerSpec parseItemLayerLine(String text, int start, int end) {
        String line = text.substring(start, end).trim();
        if (line.isEmpty() || line.charAt(0) == '#') return null;
        String[] parts = splitCsv(line, 6);
        String sprite = parts[0].trim();
        if (!isValidResourceId(sprite)) return null;
        int tint = parts.length > 1 ? parseArgb(parts[1], DEFAULT_TINT) : DEFAULT_TINT;
        int lum = parts.length > 2 ? parseIntSafe(parts[2], 0) : 0;
        float ox = parts.length > 3 ? parseFloatSafe(parts[3], 0.0f) : 0.0f;
        float oy = parts.length > 4 ? parseFloatSafe(parts[4], 0.0f) : 0.0f;
        int flags = parts.length > 5 ? parseIntSafe(parts[5], 0) : 0;
        return new ItemLayerSpec(sprite, tint, lum, ox, oy, flags);
    }

    /** Parses a UTF-8 {@code marrow:armor_layers} payload slice. */
    public static List<ArmorLayerSpec> parseArmorLayers(byte[] raw, int off, int len) {
        if (raw == null || off < 0 || len <= 0 || len > MAX_PAYLOAD_BYTES || len > raw.length - off) {
            return List.of();
        }
        return parseArmorLayers(new String(raw, off, len, StandardCharsets.UTF_8));
    }

    /**
     * Parses a newline- or semicolon-delimited {@code marrow:armor_layers} string.
     * Each record has the form {@code layer_type,texture_id[,argb_tint[,luminosity[,flags]]]}.
     */
    public static List<ArmorLayerSpec> parseArmorLayers(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_PAYLOAD_BYTES) {
            return List.of();
        }
        ArrayList<ArmorLayerSpec> out = null;
        int n = text.length();
        int start = 0;
        while (start < n) {
            int end = nextRecordEnd(text, start, n);
            if (end > start) {
                ArmorLayerSpec spec = parseArmorLayerLine(text, start, end);
                if (spec != null) {
                    if (out == null) out = new ArrayList<>(4);
                    out.add(spec);
                    if (out.size() >= MAX_ARMOR_LAYERS) break;
                }
            }
            start = end + 1;
        }
        return out == null ? List.of() : Collections.unmodifiableList(out);
    }

    private static ArmorLayerSpec parseArmorLayerLine(String text, int start, int end) {
        String line = text.substring(start, end).trim();
        if (line.isEmpty() || line.charAt(0) == '#') return null;
        String[] parts = splitCsv(line, 5);
        if (parts.length < 2) return null;
        String layerType = parts[0].trim().toLowerCase(Locale.ROOT);
        if (layerType.isEmpty() || !isValidLayerTypeToken(layerType)) return null;
        String tex = parts[1].trim();
        boolean hide = tex.isEmpty() || ARMOR_TEXTURE_NONE.equals(tex);
        if (!hide && !isValidResourceId(tex)) return null;
        int tint = parts.length > 2 ? parseArgb(parts[2], DEFAULT_TINT) : DEFAULT_TINT;
        int lum = parts.length > 3 ? parseIntSafe(parts[3], 0) : 0;
        int flags = parts.length > 4 ? parseIntSafe(parts[4], 0) : 0;
        return new ArmorLayerSpec(layerType, hide ? ARMOR_TEXTURE_NONE : tex, tint, lum, flags);
    }

    /**
     * Canonicalizes a raw 8-bit neighbor mask for {@code mode}. Diagonal bits in {@link CtmMode#FULL}
     * are masked off unless both adjacent cardinal bits are set, yielding exactly 47 distinct states.
     */
    public static int canonicalizeCtmMask(CtmMode mode, int rawMask) {
        if (mode == null) return 0;
        return switch (mode) {
            case HORIZONTAL -> rawMask & (CTM_L | CTM_R);
            case VERTICAL -> rawMask & (CTM_U | CTM_D);
            case CORNERLESS_FULL -> rawMask & (CTM_U | CTM_D | CTM_L | CTM_R);
            case FULL -> {
                int m = rawMask & (CTM_U | CTM_D | CTM_L | CTM_R);
                if ((m & (CTM_U | CTM_L)) == (CTM_U | CTM_L) && (rawMask & CTM_UL) != 0) m |= CTM_UL;
                if ((m & (CTM_U | CTM_R)) == (CTM_U | CTM_R) && (rawMask & CTM_UR) != 0) m |= CTM_UR;
                if ((m & (CTM_D | CTM_L)) == (CTM_D | CTM_L) && (rawMask & CTM_DL) != 0) m |= CTM_DL;
                if ((m & (CTM_D | CTM_R)) == (CTM_D | CTM_R) && (rawMask & CTM_DR) != 0) m |= CTM_DR;
                yield m;
            }
        };
    }

    /** Returns the dense {@code 0..46} index for a canonical {@link CtmMode#FULL} mask. */
    public static int full47Index(int rawMask) {
        int canon = canonicalizeCtmMask(CtmMode.FULL, rawMask);
        return MASK_TO_FULL_47[canon];
    }

    /** Returns the canonical 8-bit mask for a {@code 0..46} {@link CtmMode#FULL} index. */
    public static int full47Mask(int index) {
        if (index < 0 || index >= FULL_47_MASKS.length) {
            throw new IllegalArgumentException("FULL_47 index out of range: " + index);
        }
        return FULL_47_MASKS[index];
    }

    /**
     * Returns the sprite suffix (without prefix) for a canonicalized {@code mask}, or {@code ""}
     * when {@code mask == 0} under {@link CtmNaming#UDLR} (meaning keep the base sprite).
     */
    public static String ctmSuffix(CtmMode mode, CtmNaming naming, int rawMask) {
        int m = canonicalizeCtmMask(mode, rawMask);
        CtmNaming n = naming == null ? CtmNaming.UDLR : naming;
        return switch (n) {
            case MASK -> Integer.toString(m);
            case INDEX -> switch (mode) {
                case HORIZONTAL -> Integer.toString((m >>> 2) & 3);
                case VERTICAL -> Integer.toString(m & 3);
                case CORNERLESS_FULL -> Integer.toString(m & 15);
                case FULL -> Integer.toString(MASK_TO_FULL_47[m]);
            };
            case UDLR -> {
                if (m == 0) yield "";
                StringBuilder sb = new StringBuilder(16);
                if ((m & CTM_U) != 0) sb.append('u');
                if ((m & CTM_D) != 0) sb.append('d');
                if ((m & CTM_L) != 0) sb.append('l');
                if ((m & CTM_R) != 0) sb.append('r');
                if (mode == CtmMode.FULL) {
                    if ((m & CTM_UL) != 0) sb.append("_ul");
                    if ((m & CTM_UR) != 0) sb.append("_ur");
                    if ((m & CTM_DL) != 0) sb.append("_dl");
                    if ((m & CTM_DR) != 0) sb.append("_dr");
                }
                yield sb.toString();
            }
        };
    }

    /**
     * Remaps a face-canonical 8-bit CTM mask into a quad's actual UV orientation given the
     * quad's {@code +U} and {@code +V} axes expressed in the face's canonical basis:
     * {@code 0 = +R, 1 = -R, 2 = +D, 3 = -D}.
     */
    public static int remapCtmMaskForUvAxes(int mask, int uAxis, int vAxis) {
        if (uAxis == 0 && vAxis == 2) return mask;
        if (uAxis < 0 || uAxis > 3 || vAxis < 0 || vAxis > 3 || (uAxis >>> 1) == (vAxis >>> 1)) {
            return mask;
        }
        int r = axisBit(mask, uAxis);
        int l = axisBit(mask, uAxis ^ 1);
        int d = axisBit(mask, vAxis);
        int u = axisBit(mask, vAxis ^ 1);
        int out = 0;
        if (u != 0) out |= CTM_U;
        if (d != 0) out |= CTM_D;
        if (l != 0) out |= CTM_L;
        if (r != 0) out |= CTM_R;
        if (diagBit(mask, vAxis ^ 1, uAxis ^ 1)) out |= CTM_UL;
        if (diagBit(mask, vAxis ^ 1, uAxis)) out |= CTM_UR;
        if (diagBit(mask, vAxis, uAxis ^ 1)) out |= CTM_DL;
        if (diagBit(mask, vAxis, uAxis)) out |= CTM_DR;
        return out;
    }

    private static int axisBit(int mask, int axis) {
        return switch (axis) {
            case 0 -> mask & CTM_R;
            case 1 -> mask & CTM_L;
            case 2 -> mask & CTM_D;
            case 3 -> mask & CTM_U;
            default -> 0;
        };
    }

    private static boolean diagBit(int mask, int a, int b) {
        int h = (a <= 1) ? a : b; // 0=+R, 1=-R (L)
        int v = (a >= 2) ? a : b; // 2=+D, 3=-D (U)
        if (v == 3 && h == 1) return (mask & CTM_UL) != 0;
        if (v == 3 && h == 0) return (mask & CTM_UR) != 0;
        if (v == 2 && h == 1) return (mask & CTM_DL) != 0;
        if (v == 2 && h == 0) return (mask & CTM_DR) != 0;
        return false;
    }

    /** Validates a Minecraft {@code namespace:path} resource identifier string (no traversal or control chars). */
    public static boolean isValidResourceId(String id) {
        if (id == null || id.isEmpty() || id.length() > 256) return false;
        int colon = id.indexOf(':');
        if (colon <= 0 || colon == id.length() - 1 || id.indexOf(':', colon + 1) >= 0) {
            return false;
        }
        for (int i = 0; i < colon; i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        for (int i = colon + 1; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/')) {
                return false;
            }
        }
        return !id.contains("..");
    }

    private static boolean isValidLayerTypeToken(String s) {
        if (s.length() > 64) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static int nextRecordEnd(String s, int start, int n) {
        for (int i = start; i < n; i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r' || c == ';') return i;
        }
        return n;
    }

    private static String[] splitCsv(String line, int maxFields) {
        String[] tmp = new String[maxFields];
        int count = 0;
        int start = 0;
        int n = line.length();
        for (int i = 0; i < n && count < maxFields - 1; i++) {
            if (line.charAt(i) == ',') {
                tmp[count++] = line.substring(start, i);
                start = i + 1;
            }
        }
        int lastEnd = line.indexOf(',', start);
        tmp[count++] = lastEnd >= 0 ? line.substring(start, lastEnd) : line.substring(start);
        return count == maxFields ? tmp : Arrays.copyOf(tmp, count);
    }

    private static int parseIntSafe(String raw, int def) {
        String s = raw.trim();
        if (s.isEmpty()) return def;
        try {
            if (s.length() > 2 && s.charAt(0) == '0' && (s.charAt(1) == 'x' || s.charAt(1) == 'X')) {
                return Integer.parseUnsignedInt(s.substring(2), 16);
            }
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private static float parseFloatSafe(String raw, float def) {
        String s = raw.trim();
        if (s.isEmpty()) return def;
        try {
            float v = Float.parseFloat(s);
            return Float.isFinite(v) ? v : def;
        } catch (NumberFormatException ex) {
            return def;
        }
    }
}
