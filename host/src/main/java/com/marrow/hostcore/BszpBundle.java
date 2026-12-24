package com.marrow.hostcore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Strict, pure {@code java.base} decoder and validator for {@code BSZP} v1 shaderpack bundles
 * and {@code BSUV} v1 per-frame custom-uniform packets produced by
 * {@code packages/core/glsl/vulkan_bundle.blood}.
 *
 * <p>All inputs are treated as untrusted data: every count, length, offset, tag, UTF-8 string,
 * floating-point directive, and embedded PNG {@code IHDR} dimension is bounds-checked against
 * overflow and hard memory caps before allocating.
 */
public final class BszpBundle {
    /** Little-endian 4-byte magic {@code "BSZP"}. */
    public static final int BSZP_MAGIC = 0x505A_5342;
    /** Supported {@code BSZP} binary format version. */
    public static final int BSZP_VERSION = 1;
    /** Fixed preamble byte length. */
    public static final int PREAMBLE_BYTES = 32;
    /** Scalar directive block byte length. */
    public static final int DIRECTIVES_BYTES = 40;
    /** Render-target table block byte length. */
    public static final int TARGET_TABLES_BYTES = 488;
    /** Number of {@code colortex} slots in {@code BSZP} v1. */
    public static final int COLORTEX_COUNT = 16;
    /** Number of {@code shadowcolor} slots in {@code BSZP} v1. */
    public static final int SHADOWCOLOR_COUNT = 2;
    /** Maximum {@code draw_buffers} entries serialized per pass. */
    public static final int MAX_DRAW_BUFFERS = 8;

    /** Little-endian 4-byte magic {@code "BSUV"}. */
    public static final int BSUV_MAGIC = 0x5655_5342;
    /** Supported {@code BSUV} binary format version. */
    public static final int BSUV_VERSION = 1;
    /** {@code BSUV} header byte length. */
    public static final int BSUV_HEADER_BYTES = 12;
    /** {@code BSUV} per-entry byte length. */
    public static final int BSUV_ENTRY_BYTES = 28;

    /** {@code CMD_MRHI_RESOURCE} sub-op for {@code BSZN} v1 bundle notifications. */
    public static final int BSZN_SUBOP = 21;
    /** Reserved {@code MRHI} handle for {@code BSZN} v1 bundle notifications. */
    public static final int BSZN_HANDLE = 0x4000_0101;
    /** Little-endian 4-byte magic {@code "BSZN"}. */
    public static final int BSZN_MAGIC = 0x4E5A_5342;
    /** Supported {@code BSZN} notification packet version. */
    public static final int BSZN_VERSION = 1;
    /** {@code BSZN} fixed header byte length. */
    public static final int BSZN_HEADER_BYTES = 28;
    /** Maximum UTF-8 path byte length accepted in a {@code BSZN} packet. */
    public static final int BSZN_MAX_PATH_BYTES = 4096;

    // Hard safety caps for untrusted inputs.
    public static final int MAX_BUNDLE_BYTES = 134_217_728;      // 128 MiB
    public static final int MAX_CUSTOM_PNG_BYTES = 16_777_216;   // 16 MiB
    public static final int MAX_TOTAL_PNG_BYTES = 67_108_864;    // 64 MiB
    public static final int MAX_PNG_DIM = 4096;
    public static final long MAX_PNG_PIXELS = 16_777_216L;       // 4096 * 4096
    public static final long MAX_TOTAL_PNG_PIXELS = 67_108_864L; // 64M px (256 MiB RGBA8)
    public static final int MAX_GLSL_BYTES = 8_388_608;          // 8 MiB per stage
    public static final int MAX_TOTAL_GLSL_BYTES = 67_108_864;   // 64 MiB total
    public static final int MAX_STRING_BYTES = 65_536;           // 64 KiB for metadata/expr strings
    public static final int MAX_PASSES = 1024;
    public static final int MAX_FIELDS = 16_384;
    public static final int MAX_BLOCK_IDS = 262_144;
    public static final int MAX_CUSTOM_TEXTURES = 512;
    public static final int MAX_CUSTOM_UNIFORMS = 16_384;
    public static final int MAX_BSUV_ENTRIES = 16_384;
    public static final int MAX_SHADOW_MAP_RES = 8192;
    public static final int MAX_NOISE_TEX_RES = 4096;
    public static final int MAX_FIXED_BUFFER_DIM = 8192;
    public static final float MAX_RELATIVE_SCALE = 8.0f;
    public static final int MAX_UBO_BYTES = 1_048_576;           // 1 MiB
    public static final int MAX_PUSH_CONSTANT_BYTES = 128;
    public static final int MAX_TOTAL_BINDINGS = 128;
    public static final int MAX_VS_INPUT_LOCATION = 63;
    private static final Pattern CACHE_FILE_NAME_PATTERN = Pattern.compile("^[0-9a-fA-F_-]+\\.bszp$");

    // Header.flags bitmask.
    public static final int FLAG_OLD_LIGHTING = 0x0001;
    public static final int FLAG_SEPARATE_AO = 0x0002;
    public static final int FLAG_SHADOW_HW_FILTER0 = 0x0004;
    public static final int FLAG_SHADOW_HW_FILTER1 = 0x0008;
    public static final int FLAG_HAS_SHADOW = 0x0010;
    public static final int FLAG_CLOUDS_OFF = 0x0020;
    public static final int FLAG_SUN_OFF = 0x0040;
    public static final int FLAG_MOON_OFF = 0x0080;
    public static final int FLAG_VIGNETTE_OFF = 0x0100;

    // Pass.passFlags bitmask.
    public static final int PASS_FLAG_EXCEEDS_METAL_16 = 0x01;

    // Stage visibility bitmask.
    public static final int STAGE_VERTEX = 1;
    public static final int STAGE_FRAGMENT = 2;

    // Pass.kind tags.
    public static final int KIND_SETUP = 0;
    public static final int KIND_BEGIN = 1;
    public static final int KIND_SHADOW = 2;
    public static final int KIND_SHADOW_COMP = 3;
    public static final int KIND_PREPARE = 4;
    public static final int KIND_GBUFFER = 5;
    public static final int KIND_DEFERRED = 6;
    public static final int KIND_COMPOSITE = 7;
    public static final int KIND_FINAL = 8;

    // Pass.vertexMode tags.
    public static final int VERTEX_MODE_STANDARD = 0;
    public static final int VERTEX_MODE_TERRAIN_PULL_264 = 1;
    public static final int VERTEX_MODE_FULLSCREEN_QUAD = 2;

    // Pass.drawMode tags.
    public static final int DRAW_NONE = 0;
    public static final int DRAW_PUSH_CONSTANT = 1;
    public static final int DRAW_UBO = 2;

    // Pass.blendState tags.
    public static final int BLEND_OFF = 0;
    public static final int BLEND_ENABLED = 1;
    public static final int BLEND_DEFAULT = 2;

    // Pass.alphaTestFunc tags.
    public static final int ALPHA_OFF = 0;
    public static final int ALPHA_NEVER = 1;
    public static final int ALPHA_LESS = 2;
    public static final int ALPHA_EQUAL = 3;
    public static final int ALPHA_LEQUAL = 4;
    public static final int ALPHA_GREATER = 5;
    public static final int ALPHA_NOTEQUAL = 6;
    public static final int ALPHA_GEQUAL = 7;
    public static final int ALPHA_ALWAYS = 8;

    // BufferSize.mode tags.
    public static final int SIZE_FULL = 0;
    public static final int SIZE_RELATIVE = 1;
    public static final int SIZE_FIXED = 2;

    // Sampler.kind tags.
    public static final int SAMPLER_2D = 0;
    public static final int SAMPLER_I2D = 1;
    public static final int SAMPLER_U2D = 2;

    // VkUniformType tags (0..=25).
    public static final int TYPE_FLOAT = 0;
    public static final int TYPE_VEC2 = 1;
    public static final int TYPE_VEC3 = 2;
    public static final int TYPE_VEC4 = 3;
    public static final int TYPE_INT = 4;
    public static final int TYPE_IVEC2 = 5;
    public static final int TYPE_IVEC3 = 6;
    public static final int TYPE_IVEC4 = 7;
    public static final int TYPE_UINT = 8;
    public static final int TYPE_UVEC2 = 9;
    public static final int TYPE_UVEC3 = 10;
    public static final int TYPE_UVEC4 = 11;
    public static final int TYPE_BOOL = 12;
    public static final int TYPE_BVEC2 = 13;
    public static final int TYPE_BVEC3 = 14;
    public static final int TYPE_BVEC4 = 15;
    public static final int TYPE_MAT2 = 16;
    public static final int TYPE_MAT3 = 17;
    public static final int TYPE_MAT4 = 18;
    public static final int TYPE_MAT2X3 = 19;
    public static final int TYPE_MAT2X4 = 20;
    public static final int TYPE_MAT3X2 = 21;
    public static final int TYPE_MAT3X4 = 22;
    public static final int TYPE_MAT4X2 = 23;
    public static final int TYPE_MAT4X3 = 24;
    public static final int TYPE_STRUCT = 25;

    // OpenGL internal format tags (glsl.FMT_*).
    public static final int FMT_R8 = 0x8229;
    public static final int FMT_R16 = 0x822A;
    public static final int FMT_RG8 = 0x822B;
    public static final int FMT_RG16 = 0x822C;
    public static final int FMT_R16F = 0x822D;
    public static final int FMT_R32F = 0x822E;
    public static final int FMT_RG16F = 0x822F;
    public static final int FMT_RG32F = 0x8230;
    public static final int FMT_R3_G3_B2 = 0x2A10;
    public static final int FMT_RGB4 = 0x804F;
    public static final int FMT_RGB5 = 0x8050;
    public static final int FMT_RGB8 = 0x8051;
    public static final int FMT_RGB10 = 0x8052;
    public static final int FMT_RGB12 = 0x8053;
    public static final int FMT_RGB16 = 0x8054;
    public static final int FMT_RGBA2 = 0x8055;
    public static final int FMT_RGBA4 = 0x8056;
    public static final int FMT_RGB5_A1 = 0x8057;
    public static final int FMT_RGBA8 = 0x8058;
    public static final int FMT_RGB10_A2 = 0x8059;
    public static final int FMT_RGBA12 = 0x805A;
    public static final int FMT_RGBA16 = 0x805B;
    public static final int FMT_RGBA32F = 0x8814;
    public static final int FMT_RGB32F = 0x8815;
    public static final int FMT_RGBA16F = 0x881A;
    public static final int FMT_RGB16F = 0x881B;
    public static final int FMT_R11F_G11F_B10F = 0x8C3A;
    public static final int FMT_RGB9_E5 = 0x8C3D;
    public static final int FMT_SRGB8 = 0x8C41;
    public static final int FMT_SRGB8_ALPHA8 = 0x8C43;
    public static final int FMT_RGB565 = 0x8D62;
    public static final int FMT_R8_SNORM = 0x8F94;
    public static final int FMT_RG8_SNORM = 0x8F95;
    public static final int FMT_RGB8_SNORM = 0x8F96;
    public static final int FMT_RGBA8_SNORM = 0x8F97;
    public static final int FMT_R16_SNORM = 0x8F98;
    public static final int FMT_RG16_SNORM = 0x8F99;
    public static final int FMT_RGB16_SNORM = 0x8F9A;
    public static final int FMT_RGBA16_SNORM = 0x8F9B;
    public static final int FMT_R8I = 0x8231;
    public static final int FMT_R8UI = 0x8232;
    public static final int FMT_R16I = 0x8233;
    public static final int FMT_R16UI = 0x8234;
    public static final int FMT_R32I = 0x8235;
    public static final int FMT_R32UI = 0x8236;
    public static final int FMT_RG8I = 0x8237;
    public static final int FMT_RG8UI = 0x8238;
    public static final int FMT_RG16I = 0x8239;
    public static final int FMT_RG16UI = 0x823A;
    public static final int FMT_RG32I = 0x823B;
    public static final int FMT_RG32UI = 0x823C;
    public static final int FMT_RGBA32UI = 0x8D70;
    public static final int FMT_RGB32UI = 0x8D71;
    public static final int FMT_RGBA16UI = 0x8D76;
    public static final int FMT_RGB16UI = 0x8D77;
    public static final int FMT_RGBA8UI = 0x8D7C;
    public static final int FMT_RGB8UI = 0x8D7D;
    public static final int FMT_RGBA32I = 0x8D82;
    public static final int FMT_RGB32I = 0x8D83;
    public static final int FMT_RGBA16I = 0x8D88;
    public static final int FMT_RGB16I = 0x8D89;
    public static final int FMT_RGBA8I = 0x8D8E;
    public static final int FMT_RGB8I = 0x8D8F;
    public static final int FMT_RGB10_A2UI = 0x906F;

    // OpenGL blend factor tags (glsl.BLEND_*).
    public static final int GL_BLEND_ZERO = 0x0000;
    public static final int GL_BLEND_ONE = 0x0001;
    public static final int GL_BLEND_SRC_COLOR = 0x0300;
    public static final int GL_BLEND_ONE_MINUS_SRC_COLOR = 0x0301;
    public static final int GL_BLEND_SRC_ALPHA = 0x0302;
    public static final int GL_BLEND_ONE_MINUS_SRC_ALPHA = 0x0303;
    public static final int GL_BLEND_DST_ALPHA = 0x0304;
    public static final int GL_BLEND_ONE_MINUS_DST_ALPHA = 0x0305;
    public static final int GL_BLEND_DST_COLOR = 0x0306;
    public static final int GL_BLEND_ONE_MINUS_DST_COLOR = 0x0307;
    public static final int GL_BLEND_SRC_ALPHA_SATURATE = 0x0308;
    public static final int GL_BLEND_CONSTANT_COLOR = 0x8001;
    public static final int GL_BLEND_ONE_MINUS_CONSTANT_COLOR = 0x8002;
    public static final int GL_BLEND_CONSTANT_ALPHA = 0x8003;
    public static final int GL_BLEND_ONE_MINUS_CONSTANT_ALPHA = 0x8004;

    private static final byte[] PNG_SIG = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    /** Sizing specification for one {@code colortex0..15} render target. */
    public record BufferSize(int mode, float scaleX, float scaleY, int width, int height) {
        public static final BufferSize FULL = new BufferSize(SIZE_FULL, 0.0f, 0.0f, 0, 0);

        /** Resolves target pixel width for the given viewport width, clamped to {@code [1, maxDim]}. */
        public int resolveWidth(int viewportW, int maxDim) {
            int cap = Math.max(1, maxDim);
            int raw = switch (mode) {
                case SIZE_RELATIVE -> Math.round(viewportW * scaleX);
                case SIZE_FIXED -> width;
                default -> viewportW;
            };
            return Math.max(1, Math.min(cap, raw));
        }

        /** Resolves target pixel height for the given viewport height, clamped to {@code [1, maxDim]}. */
        public int resolveHeight(int viewportH, int maxDim) {
            int cap = Math.max(1, maxDim);
            int raw = switch (mode) {
                case SIZE_RELATIVE -> Math.round(viewportH * scaleY);
                case SIZE_FIXED -> height;
                default -> viewportH;
            };
            return Math.max(1, Math.min(cap, raw));
        }
    }

    /** Pack-level metadata header (Section 0). */
    public static final class Header {
        private final int version;
        private final int totalBytes;
        private final int flags;
        private final int passCount;
        private final int blockIdCount;
        private final int customTextureCount;
        private final int customUniformCount;
        private final String packId;
        private final String profileName;
        private final int shadowMapRes;
        private final float shadowDistance;
        private final float sunPathRotationDeg;
        private final float shadowIntervalSize;
        private final float ambientOcclusionLevel;
        private final float wetnessHalflife;
        private final float drynessHalflife;
        private final float eyeBrightnessHalflife;
        private final float centerDepthHalflife;
        private final int noiseTexRes;
        private final int[] colortexFormats;
        private final int colortexClearMask;
        private final int colortexMipmapMask;
        private final float[] colortexClearColors; // 16 * 4 RGBA
        private final int[] shadowcolorFormats;
        private final BufferSize[] colortexSizes;
        private final int payloadOffset;

        Header(
            int version, int totalBytes, int flags,
            int passCount, int blockIdCount, int customTextureCount, int customUniformCount,
            String packId, String profileName,
            int shadowMapRes, float shadowDistance, float sunPathRotationDeg, float shadowIntervalSize,
            float ambientOcclusionLevel, float wetnessHalflife, float drynessHalflife,
            float eyeBrightnessHalflife, float centerDepthHalflife, int noiseTexRes,
            int[] colortexFormats, int colortexClearMask, int colortexMipmapMask,
            float[] colortexClearColors, int[] shadowcolorFormats, BufferSize[] colortexSizes,
            int payloadOffset
        ) {
            this.version = version;
            this.totalBytes = totalBytes;
            this.flags = flags;
            this.passCount = passCount;
            this.blockIdCount = blockIdCount;
            this.customTextureCount = customTextureCount;
            this.customUniformCount = customUniformCount;
            this.packId = packId;
            this.profileName = profileName;
            this.shadowMapRes = shadowMapRes;
            this.shadowDistance = shadowDistance;
            this.sunPathRotationDeg = sunPathRotationDeg;
            this.shadowIntervalSize = shadowIntervalSize;
            this.ambientOcclusionLevel = ambientOcclusionLevel;
            this.wetnessHalflife = wetnessHalflife;
            this.drynessHalflife = drynessHalflife;
            this.eyeBrightnessHalflife = eyeBrightnessHalflife;
            this.centerDepthHalflife = centerDepthHalflife;
            this.noiseTexRes = noiseTexRes;
            this.colortexFormats = colortexFormats;
            this.colortexClearMask = colortexClearMask;
            this.colortexMipmapMask = colortexMipmapMask;
            this.colortexClearColors = colortexClearColors;
            this.shadowcolorFormats = shadowcolorFormats;
            this.colortexSizes = colortexSizes;
            this.payloadOffset = payloadOffset;
        }

        public int version() { return version; }
        public int totalBytes() { return totalBytes; }
        public int flags() { return flags; }
        public boolean hasFlag(int mask) { return (flags & mask) != 0; }
        public int passCount() { return passCount; }
        public int blockIdCount() { return blockIdCount; }
        public int customTextureCount() { return customTextureCount; }
        public int customUniformCount() { return customUniformCount; }
        public String packId() { return packId; }
        public String profileName() { return profileName; }
        public int shadowMapRes() { return shadowMapRes; }
        public float shadowDistance() { return shadowDistance; }
        public float sunPathRotationDeg() { return sunPathRotationDeg; }
        public float shadowIntervalSize() { return shadowIntervalSize; }
        public float ambientOcclusionLevel() { return ambientOcclusionLevel; }
        public float wetnessHalflife() { return wetnessHalflife; }
        public float drynessHalflife() { return drynessHalflife; }
        public float eyeBrightnessHalflife() { return eyeBrightnessHalflife; }
        public float centerDepthHalflife() { return centerDepthHalflife; }
        public int noiseTexRes() { return noiseTexRes; }
        public int colortexFormat(int idx) { return colortexFormats[idx]; }
        public int[] colortexFormats() { return colortexFormats.clone(); }
        public int colortexClearMask() { return colortexClearMask; }
        public boolean isColortexCleared(int idx) { return (colortexClearMask & (1 << idx)) != 0; }
        public int colortexMipmapMask() { return colortexMipmapMask; }
        public boolean isColortexMipmapped(int idx) { return (colortexMipmapMask & (1 << idx)) != 0; }
        public float colortexClearColor(int idx, int channel) { return colortexClearColors[(idx << 2) + channel]; }
        public int shadowcolorFormat(int idx) { return shadowcolorFormats[idx]; }
        public int[] shadowcolorFormats() { return shadowcolorFormats.clone(); }
        public BufferSize colortexSize(int idx) { return colortexSizes[idx]; }
        public int payloadOffset() { return payloadOffset; }
    }

    /** Serialized {@code std140} member inside a struct-typed {@link UniformField}. */
    public record StructMember(
        String name,
        int typeTag,
        boolean isArray,
        int offset,
        int size,
        int elemCount,
        int stride
    ) {}

    /** Serialized {@code std140} uniform field inside {@code MarrowIrisUbo} or {@code MarrowDraw*}. */
    public record UniformField(
        String name,
        int typeTag,
        boolean isArray,
        boolean isPerDraw,
        int stageMask,
        int offset,
        int size,
        int elemCount,
        int stride,
        String defaultStr,
        List<StructMember> members
    ) {
        public UniformField {
            members = List.copyOf(members);
        }

        public boolean hasDefault() {
            return defaultStr != null;
        }
    }

    /** Active 2D sampler binding declared by a pass. */
    public record Sampler(String name, int binding, int kind, boolean isShadow, int stageMask) {}

    /** Active vertex-shader input attribute declared by a pass. */
    public record VsInput(String name, int location, int slots, int typeTag, int elemCount) {}

    /** One lowered Vulkan GLSL 450 shader pass (Section 1). */
    public static final class Pass {
        private final String name;
        private final int kind;
        private final int vertexMode;
        private final int drawBufferCount;
        private final byte[] drawBuffers; // length 8
        private final int flipMask;
        private final int blendState;
        private final int blendSrcRgb;
        private final int blendDstRgb;
        private final int blendSrcAlpha;
        private final int blendDstAlpha;
        private final int alphaTestFunc;
        private final float alphaTestRef;
        private final int uboBinding;
        private final int uboBytes;
        private final int uboStageMask;
        private final int drawMode;
        private final int drawBinding;
        private final int drawBytes;
        private final int drawStageMask;
        private final int terrainVbufBinding;
        private final int blockIdLutBinding;
        private final int totalBindings;
        private final int passFlags;
        private final List<UniformField> uniformFields;
        private final List<UniformField> drawFields;
        private final List<Sampler> samplers;
        private final List<VsInput> vsInputs;
        private final String vsGlsl;
        private final String fsGlsl;

        Pass(
            String name, int kind, int vertexMode, int drawBufferCount, byte[] drawBuffers,
            int flipMask, int blendState, int blendSrcRgb, int blendDstRgb, int blendSrcAlpha, int blendDstAlpha,
            int alphaTestFunc, float alphaTestRef,
            int uboBinding, int uboBytes, int uboStageMask,
            int drawMode, int drawBinding, int drawBytes, int drawStageMask,
            int terrainVbufBinding, int blockIdLutBinding, int totalBindings, int passFlags,
            List<UniformField> uniformFields, List<UniformField> drawFields,
            List<Sampler> samplers, List<VsInput> vsInputs,
            String vsGlsl, String fsGlsl
        ) {
            this.name = name;
            this.kind = kind;
            this.vertexMode = vertexMode;
            this.drawBufferCount = drawBufferCount;
            this.drawBuffers = drawBuffers;
            this.flipMask = flipMask;
            this.blendState = blendState;
            this.blendSrcRgb = blendSrcRgb;
            this.blendDstRgb = blendDstRgb;
            this.blendSrcAlpha = blendSrcAlpha;
            this.blendDstAlpha = blendDstAlpha;
            this.alphaTestFunc = alphaTestFunc;
            this.alphaTestRef = alphaTestRef;
            this.uboBinding = uboBinding;
            this.uboBytes = uboBytes;
            this.uboStageMask = uboStageMask;
            this.drawMode = drawMode;
            this.drawBinding = drawBinding;
            this.drawBytes = drawBytes;
            this.drawStageMask = drawStageMask;
            this.terrainVbufBinding = terrainVbufBinding;
            this.blockIdLutBinding = blockIdLutBinding;
            this.totalBindings = totalBindings;
            this.passFlags = passFlags;
            this.uniformFields = List.copyOf(uniformFields);
            this.drawFields = List.copyOf(drawFields);
            this.samplers = List.copyOf(samplers);
            this.vsInputs = List.copyOf(vsInputs);
            this.vsGlsl = vsGlsl;
            this.fsGlsl = fsGlsl;
        }

        public String name() { return name; }
        public int kind() { return kind; }
        public int vertexMode() { return vertexMode; }
        public int drawBufferCount() { return drawBufferCount; }
        public int drawBuffer(int idx) { return drawBuffers[idx]; }
        public byte[] drawBuffers() { return drawBuffers.clone(); }
        public int flipMask() { return flipMask; }
        public int blendState() { return blendState; }
        public int blendSrcRgb() { return blendSrcRgb; }
        public int blendDstRgb() { return blendDstRgb; }
        public int blendSrcAlpha() { return blendSrcAlpha; }
        public int blendDstAlpha() { return blendDstAlpha; }
        public int alphaTestFunc() { return alphaTestFunc; }
        public float alphaTestRef() { return alphaTestRef; }
        public int uboBinding() { return uboBinding; }
        public int uboBytes() { return uboBytes; }
        public int uboStageMask() { return uboStageMask; }
        public int drawMode() { return drawMode; }
        public int drawBinding() { return drawBinding; }
        public int drawBytes() { return drawBytes; }
        public int drawStageMask() { return drawStageMask; }
        public int terrainVbufBinding() { return terrainVbufBinding; }
        public int blockIdLutBinding() { return blockIdLutBinding; }
        public int totalBindings() { return totalBindings; }
        public int passFlags() { return passFlags; }
        public boolean exceedsMetal16Bindings() { return (passFlags & PASS_FLAG_EXCEEDS_METAL_16) != 0; }
        public List<UniformField> uniformFields() { return uniformFields; }
        public List<UniformField> drawFields() { return drawFields; }
        public List<Sampler> samplers() { return samplers; }
        public List<VsInput> vsInputs() { return vsInputs; }
        public String vsGlsl() { return vsGlsl; }
        public String fsGlsl() { return fsGlsl; }
    }

    /** One {@code block.properties} mapping entry (Section 2). */
    public record BlockIdEntry(String blockName, int id) {}

    /** One embedded custom PNG texture (Section 3). */
    public static final class CustomTexture {
        private final String stage;
        private final String samplerName;
        private final boolean linear;
        private final boolean clamp;
        private final int pngWidth;
        private final int pngHeight;
        private final byte[] rawPngBytes;

        CustomTexture(
            String stage, String samplerName, boolean linear, boolean clamp,
            int pngWidth, int pngHeight, byte[] rawPngBytes
        ) {
            this.stage = stage;
            this.samplerName = samplerName;
            this.linear = linear;
            this.clamp = clamp;
            this.pngWidth = pngWidth;
            this.pngHeight = pngHeight;
            this.rawPngBytes = rawPngBytes;
        }

        public String stage() { return stage; }
        public String samplerName() { return samplerName; }
        public boolean linear() { return linear; }
        public boolean clamp() { return clamp; }
        public int pngWidth() { return pngWidth; }
        public int pngHeight() { return pngHeight; }
        public int rawPngLength() { return rawPngBytes.length; }
        public byte[] rawPngBytes() { return rawPngBytes.clone(); }
    }

    /** One {@code uniform.*} or {@code variable.*} expression entry (Section 4). */
    public record CustomUniform(String name, int typeTag, boolean isVariable, String exprStr) {}

    /** One decoded {@code BSUV} v1 custom-uniform value entry. */
    public record BsuvEntry(long nameHash, int typeTag, int laneCount, int lane0, int lane1, int lane2, int lane3) {
        public int lane(int idx) {
            return switch (idx) {
                case 0 -> lane0;
                case 1 -> lane1;
                case 2 -> lane2;
                case 3 -> lane3;
                default -> throw new IndexOutOfBoundsException(idx);
            };
        }

        public float floatLane(int idx) {
            return Float.intBitsToFloat(lane(idx));
        }
    }

    /** Decoded {@code BSUV} v1 frame packet. */
    public record BsuvPacket(int version, List<BsuvEntry> entries) {
        public BsuvPacket {
            entries = List.copyOf(entries);
        }
    }

    /** Zero-allocation callback for {@link #forEachBsuv(ByteBuffer, BsuvVisitor)}. */
    @FunctionalInterface
    public interface BsuvVisitor {
        void accept(long nameHash, int typeTag, int laneCount, int lane0, int lane1, int lane2, int lane3);
    }

    private final Header header;
    private final List<Pass> passes;
    private final List<BlockIdEntry> blockIdEntries;
    private final List<CustomTexture> customTextures;
    private final List<CustomUniform> customUniforms;

    private BszpBundle(
        Header header,
        List<Pass> passes,
        List<BlockIdEntry> blockIdEntries,
        List<CustomTexture> customTextures,
        List<CustomUniform> customUniforms
    ) {
        this.header = header;
        this.passes = List.copyOf(passes);
        this.blockIdEntries = List.copyOf(blockIdEntries);
        this.customTextures = List.copyOf(customTextures);
        this.customUniforms = List.copyOf(customUniforms);
    }

    public Header header() { return header; }
    public List<Pass> passes() { return passes; }
    public List<BlockIdEntry> blockIdEntries() { return blockIdEntries; }
    public List<CustomTexture> customTextures() { return customTextures; }
    public List<CustomUniform> customUniforms() { return customUniforms; }

    /** Returns the expected lane count (1..4) for a valid {@code BSUV}/custom-uniform type tag, or 0. */
    public static int customUniformLaneCount(int typeTag) {
        return switch (typeTag) {
            case TYPE_FLOAT, TYPE_INT, TYPE_BOOL -> 1;
            case TYPE_VEC2 -> 2;
            case TYPE_VEC3 -> 3;
            case TYPE_VEC4 -> 4;
            default -> 0;
        };
    }

    /**
     * Validates a PNG signature and {@code IHDR} chunk dimensions before handing untrusted bytes
     * to a native decoder. Returns {@code ((long) width << 32) | (height & 0xFFFF_FFFFL)}.
     */
    public static long validatePngHeader(byte[] png, int maxDim) {
        Objects.requireNonNull(png, "png");
        if (png.length < 29 || png.length > MAX_CUSTOM_PNG_BYTES) {
            throw new IllegalArgumentException("Invalid PNG byte length: " + png.length);
        }
        for (int i = 0; i < PNG_SIG.length; i++) {
            if (png[i] != PNG_SIG[i]) {
                throw new IllegalArgumentException("Invalid PNG signature");
            }
        }
        int ihdrLen = be32(png, 8);
        if (ihdrLen != 13 || png.length < 33) {
            throw new IllegalArgumentException("Invalid PNG IHDR chunk length: " + ihdrLen);
        }
        if (png[12] != 'I' || png[13] != 'H' || png[14] != 'D' || png[15] != 'R') {
            throw new IllegalArgumentException("Missing PNG IHDR chunk");
        }
        int w = be32(png, 16);
        int h = be32(png, 20);
        int cap = Math.max(1, Math.min(MAX_PNG_DIM, maxDim));
        if (w <= 0 || h <= 0 || w > cap || h > cap || (long) w * (long) h > MAX_PNG_PIXELS) {
            throw new IllegalArgumentException("PNG dimensions out of bounds: " + w + "x" + h);
        }
        return ((long) w << 32) | (h & 0xFFFF_FFFFL);
    }

    /**
     * Decodes and validates only the {@code BSZP} v1 header from a full bundle or header-only
     * prefix slice.
     */
    public static Header parseHeader(byte[] raw) {
        Objects.requireNonNull(raw, "raw");
        if (raw.length > MAX_BUNDLE_BYTES) {
            throw new IllegalArgumentException("BSZP input exceeds max size: " + raw.length);
        }
        Reader r = new Reader(ByteBuffer.wrap(raw));
        return readHeader(r);
    }

    /** Decodes and strictly validates a complete {@code BSZP} v1 bundle from a byte array. */
    public static BszpBundle parse(byte[] raw) {
        Objects.requireNonNull(raw, "raw");
        return parse(ByteBuffer.wrap(raw));
    }

    /**
     * Decodes and strictly validates a complete {@code BSZP} v1 bundle from {@code buf}'s
     * remaining bytes without mutating {@code buf}'s position, limit, or byte order.
     */
    public static BszpBundle parse(ByteBuffer buf) {
        Objects.requireNonNull(buf, "buf");
        int actualLen = buf.remaining();
        if (actualLen < PREAMBLE_BYTES) {
            throw new IllegalArgumentException("BSZP truncated: " + actualLen + " bytes");
        }
        if (actualLen > MAX_BUNDLE_BYTES) {
            throw new IllegalArgumentException("BSZP exceeds max size: " + actualLen);
        }
        Reader r = new Reader(buf.slice());
        Header header = readHeader(r);
        if (header.totalBytes != actualLen) {
            throw new IllegalArgumentException(
                "BSZP total_bytes mismatch: declared=" + header.totalBytes + ", actual=" + actualLen);
        }

        // Section 1: passes.
        List<Pass> passes = new ArrayList<>(Math.min(header.passCount, 64));
        long totalGlslBytes = 0L;
        for (int i = 0; i < header.passCount; i++) {
            Pass p = readPass(r, i);
            totalGlslBytes += r.lastPassGlslBytes;
            if (totalGlslBytes > MAX_TOTAL_GLSL_BYTES) {
                throw new IllegalArgumentException("BSZP total GLSL bytes exceed limit: " + totalGlslBytes);
            }
            passes.add(p);
        }

        // Section 2: block_id_entries (each entry is at least 6 bytes: u32 len + u16 id).
        if ((long) header.blockIdCount * 6L > r.remaining()) {
            throw new IllegalArgumentException("BSZP truncated in block_id_entries");
        }
        List<BlockIdEntry> blockIds = new ArrayList<>(header.blockIdCount);
        for (int i = 0; i < header.blockIdCount; i++) {
            String blockName = r.readStr(MAX_STRING_BYTES, "block_id.block_name");
            int id = r.readU16();
            if (blockName.isEmpty()) {
                throw new IllegalArgumentException("BSZP empty block_name at index " + i);
            }
            blockIds.add(new BlockIdEntry(blockName, id));
        }

        // Section 3: custom_textures (each entry is at least 14 bytes).
        if ((long) header.customTextureCount * 14L > r.remaining()) {
            throw new IllegalArgumentException("BSZP truncated in custom_textures");
        }
        List<CustomTexture> textures = new ArrayList<>(header.customTextureCount);
        long totalPngBytes = 0L;
        long totalPngPixels = 0L;
        for (int i = 0; i < header.customTextureCount; i++) {
            String stage = r.readStr(MAX_STRING_BYTES, "custom_texture.stage");
            String samplerName = r.readStr(MAX_STRING_BYTES, "custom_texture.sampler_name");
            if (samplerName.isEmpty()) {
                throw new IllegalArgumentException("BSZP empty custom_texture.sampler_name at index " + i);
            }
            boolean linear = r.readBool("custom_texture.linear");
            boolean clamp = r.readBool("custom_texture.clamp");
            int pngLen = r.readBoundedU32(MAX_CUSTOM_PNG_BYTES, "custom_texture.raw_png_bytes");
            if (pngLen > r.remaining()) {
                throw new IllegalArgumentException("BSZP truncated custom_texture PNG at index " + i);
            }
            totalPngBytes += pngLen;
            if (totalPngBytes > MAX_TOTAL_PNG_BYTES) {
                throw new IllegalArgumentException("BSZP total custom PNG bytes exceed limit: " + totalPngBytes);
            }
            byte[] png = r.readBytes(pngLen);
            long dims = validatePngHeader(png, MAX_PNG_DIM);
            int pw = (int) (dims >>> 32);
            int ph = (int) dims;
            long px = (long) pw * (long) ph;
            if (px <= 0L || px > MAX_TOTAL_PNG_PIXELS - totalPngPixels) {
                throw new IllegalArgumentException(
                    "BSZP total decoded custom PNG pixels exceed limit (" + MAX_TOTAL_PNG_PIXELS + ")");
            }
            totalPngPixels += px;
            textures.add(new CustomTexture(stage, samplerName, linear, clamp, pw, ph, png));
        }

        // Section 4: custom_uniforms (each entry is at least 10 bytes).
        if ((long) header.customUniformCount * 10L > r.remaining()) {
            throw new IllegalArgumentException("BSZP truncated in custom_uniforms");
        }
        List<CustomUniform> uniforms = new ArrayList<>(header.customUniformCount);
        for (int i = 0; i < header.customUniformCount; i++) {
            String name = r.readStr(MAX_STRING_BYTES, "custom_uniform.name");
            if (name.isEmpty()) {
                throw new IllegalArgumentException("BSZP empty custom_uniform.name at index " + i);
            }
            int typeTag = r.readU8();
            if (customUniformLaneCount(typeTag) == 0) {
                throw new IllegalArgumentException("BSZP invalid custom_uniform.type_tag: " + typeTag);
            }
            boolean isVar = r.readBool("custom_uniform.is_variable");
            String expr = r.readStr(MAX_STRING_BYTES, "custom_uniform.expr_str");
            uniforms.add(new CustomUniform(name, typeTag, isVar, expr));
        }

        if (r.position() != header.totalBytes || r.remaining() != 0) {
            throw new IllegalArgumentException(
                "BSZP trailing bytes: pos=" + r.position() + ", total=" + header.totalBytes);
        }
        return new BszpBundle(header, passes, blockIds, textures, uniforms);
    }

    /**
     * Decoded {@code BSZN} v1 inline {@code CMD_MRHI_RESOURCE} notification packet
     * ({@code subop = 21}). An empty {@code path} (with {@code packIdNum == 0}) unloads the
     * active {@code .zip} shaderpack.
     */
    public record BsznPacket(int seq, int packIdNum, String path) {
        public boolean isClear() {
            return path.isEmpty();
        }
    }

    /**
     * Decodes and strictly validates a {@code BSZN} v1 notification packet from {@code buf}'s
     * remaining bytes without mutating {@code buf}'s position, limit, or byte order.
     */
    public static BsznPacket parseBszn(ByteBuffer buf) {
        Objects.requireNonNull(buf, "buf");
        int base = buf.position();
        int rem = buf.remaining();
        if (rem < BSZN_HEADER_BYTES) {
            throw new IllegalArgumentException("BSZN truncated header: " + rem + " bytes");
        }
        ByteOrder origOrder = buf.order();
        buf.order(ByteOrder.LITTLE_ENDIAN);
        try {
            int subop = buf.getInt(base);
            if (subop != BSZN_SUBOP) {
                throw new IllegalArgumentException("BSZN bad subop: " + subop);
            }
            int handle = buf.getInt(base + 4);
            if (handle != BSZN_HANDLE) {
                throw new IllegalArgumentException("BSZN bad handle: 0x" + Integer.toHexString(handle));
            }
            int magic = buf.getInt(base + 8);
            if (magic != BSZN_MAGIC) {
                throw new IllegalArgumentException("BSZN bad magic: 0x" + Integer.toHexString(magic));
            }
            int version = buf.getInt(base + 12);
            if (version != BSZN_VERSION) {
                throw new IllegalArgumentException("BSZN unsupported version: " + version);
            }
            int seq = buf.getInt(base + 16);
            int packIdNum = buf.getInt(base + 20);
            int pathLen = buf.getInt(base + 24);
            if (pathLen < 0 || pathLen > BSZN_MAX_PATH_BYTES) {
                throw new IllegalArgumentException(
                    "BSZN path_len out of range: " + Integer.toUnsignedString(pathLen));
            }
            if ((long) BSZN_HEADER_BYTES + (long) pathLen != rem) {
                throw new IllegalArgumentException(
                    "BSZN length mismatch: expected=" + (BSZN_HEADER_BYTES + pathLen) + ", actual=" + rem);
            }
            if (pathLen == 0) {
                if (packIdNum != 0) {
                    throw new IllegalArgumentException("BSZN clear packet must have pack_id_num=0, got " + packIdNum);
                }
                return new BsznPacket(seq, 0, "");
            }
            if (packIdNum < BloodstreamStatePacket.ZIP_PACK_ID_BASE) {
                throw new IllegalArgumentException("BSZN invalid pack_id_num: " + packIdNum);
            }
            CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
            String path;
            try {
                path = utf8.decode(buf.slice(base + BSZN_HEADER_BYTES, pathLen)).toString();
            } catch (CharacterCodingException ex) {
                throw new IllegalArgumentException("BSZN invalid UTF-8 in path", ex);
            }
            for (int i = 0; i < path.length(); i++) {
                char c = path.charAt(i);
                if (c < 0x20 || c == 0x7F) {
                    throw new IllegalArgumentException("BSZN path contains control character");
                }
            }
            return new BsznPacket(seq, packIdNum, path);
        } finally {
            buf.order(origOrder);
        }
    }

    /**
     * Resolves and validates that {@code rawPath} points to a regular, non-symlink {@code .bszp}
     * file located directly inside {@code <gameDir>/.marrow/shader-cache/bszp/}, rejecting
     * traversal, sibling-prefix, nested-directory, symlink, and junction escapes.
     */
    public static Path resolveCachedBundlePath(Path gameDir, String rawPath) throws IOException {
        Objects.requireNonNull(gameDir, "gameDir");
        Objects.requireNonNull(rawPath, "rawPath");
        if (rawPath.isEmpty() || rawPath.length() > BSZN_MAX_PATH_BYTES || !rawPath.endsWith(".bszp")) {
            throw new IllegalArgumentException("BSZN path must be a non-empty .bszp path");
        }
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("BSZN path contains control character");
            }
        }
        Path absGame = gameDir.toAbsolutePath().normalize();
        Path marrowDir = absGame.resolve(".marrow");
        Path shaderCacheDir = marrowDir.resolve("shader-cache");
        Path cacheRoot = shaderCacheDir.resolve("bszp").normalize();
        if (!Files.isDirectory(marrowDir, LinkOption.NOFOLLOW_LINKS)
            || !Files.isDirectory(shaderCacheDir, LinkOption.NOFOLLOW_LINKS)
            || !Files.isDirectory(cacheRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("BSZP cache directory does not exist or traverses a symlink");
        }
        Path candidate;
        try {
            candidate = Path.of(rawPath);
        } catch (InvalidPathException ex) {
            throw new IllegalArgumentException("BSZN invalid filesystem path", ex);
        }
        Path norm = (candidate.isAbsolute() ? candidate : absGame.resolve(candidate)).toAbsolutePath().normalize();
        if (!norm.startsWith(cacheRoot) || !cacheRoot.equals(norm.getParent())) {
            throw new IllegalArgumentException("BSZN path escapes .marrow/shader-cache/bszp");
        }
        Path fileName = norm.getFileName();
        if (fileName == null || !CACHE_FILE_NAME_PATTERN.matcher(fileName.toString()).matches()) {
            throw new IllegalArgumentException("BSZN invalid .bszp filename");
        }
        if (Files.isSymbolicLink(norm) || !Files.isRegularFile(norm, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("BSZP cache entry is missing, not a regular file, or is a symlink");
        }
        Path expectedRoot = absGame.toRealPath().resolve(".marrow").resolve("shader-cache").resolve("bszp");
        Path realRoot = cacheRoot.toRealPath();
        if (!realRoot.equals(expectedRoot)) {
            throw new IllegalArgumentException("BSZP cache directory resolves outside gameDir");
        }
        Path realFile = norm.toRealPath();
        if (!realFile.startsWith(realRoot) || !realRoot.equals(realFile.getParent())) {
            throw new IllegalArgumentException("BSZN canonical path escapes .marrow/shader-cache/bszp");
        }
        return realFile;
    }

    /**
     * Strictly validates containment via {@link #resolveCachedBundlePath(Path, String)} and reads
     * a cached {@code .bszp} bundle bounded by {@link #MAX_BUNDLE_BYTES}.
     */
    public static byte[] readCachedBundle(Path gameDir, String rawPath) throws IOException {
        Path real = resolveCachedBundlePath(gameDir, rawPath);
        try (FileChannel ch = FileChannel.open(real, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long sz = ch.size();
            if (sz < PREAMBLE_BYTES || sz > MAX_BUNDLE_BYTES) {
                throw new IllegalArgumentException("BSZP cached file size out of range: " + sz);
            }
            byte[] data = new byte[(int) sz];
            ByteBuffer bb = ByteBuffer.wrap(data);
            while (bb.hasRemaining()) {
                if (ch.read(bb) < 0) {
                    throw new IOException("Unexpected EOF reading cached BSZP bundle");
                }
            }
            return data;
        }
    }

    /** Decodes and strictly validates a {@code BSUV} v1 custom-uniform packet from a byte array. */
    public static BsuvPacket parseBsuv(byte[] raw) {
        Objects.requireNonNull(raw, "raw");
        return parseBsuv(ByteBuffer.wrap(raw));
    }

    /**
     * Decodes and strictly validates a {@code BSUV} v1 packet from {@code buf}'s remaining bytes
     * without mutating {@code buf}'s position, limit, or byte order.
     */
    public static BsuvPacket parseBsuv(ByteBuffer buf) {
        List<BsuvEntry> out = new ArrayList<>();
        forEachBsuv(buf, (hash, tag, lanes, l0, l1, l2, l3) ->
            out.add(new BsuvEntry(hash, tag, lanes, l0, l1, l2, l3)));
        return new BsuvPacket(BSUV_VERSION, out);
    }

    /**
     * Validates a {@code BSUV} v1 packet in full and then invokes {@code visitor} once per entry
     * with zero heap allocations. Does not mutate {@code buf}'s position, limit, or byte order.
     *
     * @return number of entries visited.
     */
    public static int forEachBsuv(ByteBuffer buf, BsuvVisitor visitor) {
        Objects.requireNonNull(buf, "buf");
        Objects.requireNonNull(visitor, "visitor");
        int base = buf.position();
        int rem = buf.remaining();
        if (rem < BSUV_HEADER_BYTES) {
            throw new IllegalArgumentException("BSUV truncated header: " + rem + " bytes");
        }
        ByteOrder origOrder = buf.order();
        buf.order(ByteOrder.LITTLE_ENDIAN);
        try {
            int magic = buf.getInt(base);
            if (magic != BSUV_MAGIC) {
                throw new IllegalArgumentException("BSUV bad magic: 0x" + Integer.toHexString(magic));
            }
            int version = buf.getInt(base + 4);
            if (version != BSUV_VERSION) {
                throw new IllegalArgumentException("BSUV unsupported version: " + version);
            }
            int count = buf.getInt(base + 8);
            if (count < 0 || count > MAX_BSUV_ENTRIES) {
                throw new IllegalArgumentException("BSUV count out of range: " + Integer.toUnsignedString(count));
            }
            long expected = (long) BSUV_HEADER_BYTES + (long) count * BSUV_ENTRY_BYTES;
            if (expected != rem) {
                throw new IllegalArgumentException(
                    "BSUV length mismatch: expected=" + expected + ", actual=" + rem);
            }
            // Validate all entries before delivering any so callers never observe a partial packet.
            for (int i = 0; i < count; i++) {
                int off = base + BSUV_HEADER_BYTES + i * BSUV_ENTRY_BYTES;
                int typeTag = buf.get(off + 8) & 0xFF;
                int laneCount = buf.get(off + 9) & 0xFF;
                int reserved = buf.getShort(off + 10) & 0xFFFF;
                int wantLanes = customUniformLaneCount(typeTag);
                if (wantLanes == 0) {
                    throw new IllegalArgumentException("BSUV invalid type_tag at " + i + ": " + typeTag);
                }
                if (laneCount != wantLanes) {
                    throw new IllegalArgumentException(
                        "BSUV lane_count mismatch at " + i + ": got=" + laneCount + ", want=" + wantLanes);
                }
                if (reserved != 0) {
                    throw new IllegalArgumentException("BSUV non-zero reserved field at " + i + ": " + reserved);
                }
            }
            for (int i = 0; i < count; i++) {
                int off = base + BSUV_HEADER_BYTES + i * BSUV_ENTRY_BYTES;
                long hash = buf.getLong(off);
                int typeTag = buf.get(off + 8) & 0xFF;
                int laneCount = buf.get(off + 9) & 0xFF;
                int l0 = buf.getInt(off + 12);
                int l1 = buf.getInt(off + 16);
                int l2 = buf.getInt(off + 20);
                int l3 = buf.getInt(off + 24);
                visitor.accept(hash, typeTag, laneCount, l0, l1, l2, l3);
            }
            return count;
        } finally {
            buf.order(origOrder);
        }
    }

    private static Header readHeader(Reader r) {
        r.require(PREAMBLE_BYTES, "preamble");
        int magic = r.readI32();
        if (magic != BSZP_MAGIC) {
            throw new IllegalArgumentException("BSZP bad magic: 0x" + Integer.toHexString(magic));
        }
        int version = r.readI32();
        if (version != BSZP_VERSION) {
            throw new IllegalArgumentException("BSZP unsupported version: " + version);
        }
        int totalBytes = r.readBoundedU32(MAX_BUNDLE_BYTES, "total_bytes");
        int flags = r.readI32();
        int passCount = r.readBoundedU32(MAX_PASSES, "pass_count");
        int blockIdCount = r.readBoundedU32(MAX_BLOCK_IDS, "block_id_count");
        int customTexCount = r.readBoundedU32(MAX_CUSTOM_TEXTURES, "custom_texture_count");
        int customUnifCount = r.readBoundedU32(MAX_CUSTOM_UNIFORMS, "custom_uniform_count");

        String packId = r.readStr(MAX_STRING_BYTES, "pack_id");
        String profileName = r.readStr(MAX_STRING_BYTES, "profile_name");

        r.require(DIRECTIVES_BYTES + TARGET_TABLES_BYTES, "header directives and target tables");
        int shadowMapRes = r.readBoundedU32(MAX_SHADOW_MAP_RES, "shadow_map_res");
        float shadowDistance = r.readFiniteF32("shadow_distance");
        if (shadowDistance < 0.0f) {
            throw new IllegalArgumentException("BSZP negative shadow_distance: " + shadowDistance);
        }
        float sunPathRot = r.readFiniteF32("sun_path_rotation_deg");
        float shadowInterval = r.readFiniteF32("shadow_interval_size");
        if (shadowInterval < 0.0f) {
            throw new IllegalArgumentException("BSZP negative shadow_interval_size: " + shadowInterval);
        }
        float aoLevel = r.readFiniteF32("ambient_occlusion_level");
        float wetHalf = r.readFiniteF32("wetness_halflife");
        float dryHalf = r.readFiniteF32("dryness_halflife");
        float eyeHalf = r.readFiniteF32("eye_brightness_halflife");
        float cdHalf = r.readFiniteF32("center_depth_halflife");
        int noiseTexRes = r.readBoundedU32(MAX_NOISE_TEX_RES, "noise_tex_res");

        int[] colortexFormats = new int[COLORTEX_COUNT];
        for (int i = 0; i < COLORTEX_COUNT; i++) {
            colortexFormats[i] = r.readU16();
        }
        int clearMask = r.readU16();
        int mipmapMask = r.readU16();
        float[] clearColors = new float[COLORTEX_COUNT * 4];
        for (int i = 0; i < clearColors.length; i++) {
            clearColors[i] = r.readFiniteF32("colortex_clear_colors");
        }
        int[] shadowcolorFormats = new int[SHADOWCOLOR_COUNT];
        shadowcolorFormats[0] = r.readU16();
        shadowcolorFormats[1] = r.readU16();

        BufferSize[] sizes = new BufferSize[COLORTEX_COUNT];
        for (int i = 0; i < COLORTEX_COUNT; i++) {
            int mode = r.readU8();
            int p0 = r.readU8();
            int p1 = r.readU8();
            int p2 = r.readU8();
            if ((p0 | p1 | p2) != 0) {
                throw new IllegalArgumentException("BSZP non-zero BufferSize padding at colortex" + i);
            }
            int a = r.readI32();
            int b = r.readI32();
            if (mode == SIZE_FULL) {
                sizes[i] = BufferSize.FULL;
            } else if (mode == SIZE_RELATIVE) {
                float sx = Float.intBitsToFloat(a);
                float sy = Float.intBitsToFloat(b);
                if (!Float.isFinite(sx) || !Float.isFinite(sy)
                    || sx <= 0.0f || sy <= 0.0f || sx > MAX_RELATIVE_SCALE || sy > MAX_RELATIVE_SCALE) {
                    throw new IllegalArgumentException(
                        "BSZP invalid relative BufferSize at colortex" + i + ": " + sx + "x" + sy);
                }
                sizes[i] = new BufferSize(SIZE_RELATIVE, sx, sy, 0, 0);
            } else if (mode == SIZE_FIXED) {
                if (a <= 0 || b <= 0 || a > MAX_FIXED_BUFFER_DIM || b > MAX_FIXED_BUFFER_DIM) {
                    throw new IllegalArgumentException(
                        "BSZP invalid fixed BufferSize at colortex" + i + ": " + a + "x" + b);
                }
                sizes[i] = new BufferSize(SIZE_FIXED, 0.0f, 0.0f, a, b);
            } else {
                throw new IllegalArgumentException("BSZP invalid BufferSize.mode at colortex" + i + ": " + mode);
            }
        }

        int payloadOffset = r.position();
        if (totalBytes < payloadOffset) {
            throw new IllegalArgumentException(
                "BSZP total_bytes smaller than header: " + totalBytes + " < " + payloadOffset);
        }
        return new Header(
            version, totalBytes, flags,
            passCount, blockIdCount, customTexCount, customUnifCount,
            packId, profileName,
            shadowMapRes, shadowDistance, sunPathRot, shadowInterval,
            aoLevel, wetHalf, dryHalf, eyeHalf, cdHalf, noiseTexRes,
            colortexFormats, clearMask, mipmapMask, clearColors, shadowcolorFormats, sizes,
            payloadOffset);
    }

    private static Pass readPass(Reader r, int passIdx) {
        String name = r.readStr(MAX_STRING_BYTES, "pass.name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("BSZP empty pass.name at index " + passIdx);
        }
        // Fixed per-pass fields: 1+1+1+8 + 2+1+8 + 1+4 + 4+4+1 + 1+4+4+1 + 4+4+4+1 = 59 bytes.
        r.require(59, "pass fixed header");
        int kind = r.readU8();
        if (kind > KIND_FINAL) {
            throw new IllegalArgumentException("BSZP invalid pass.kind for " + name + ": " + kind);
        }
        int vertexMode = r.readU8();
        if (vertexMode > VERTEX_MODE_FULLSCREEN_QUAD) {
            throw new IllegalArgumentException("BSZP invalid pass.vertex_mode for " + name + ": " + vertexMode);
        }
        int drawBufCount = r.readU8();
        if (drawBufCount > MAX_DRAW_BUFFERS) {
            throw new IllegalArgumentException("BSZP invalid draw_buffer_count for " + name + ": " + drawBufCount);
        }
        int maxBufIdx = (kind == KIND_SHADOW || kind == KIND_SHADOW_COMP)
            ? SHADOWCOLOR_COUNT - 1
            : COLORTEX_COUNT - 1;
        byte[] drawBufs = new byte[MAX_DRAW_BUFFERS];
        for (int i = 0; i < MAX_DRAW_BUFFERS; i++) {
            byte db = r.readI8();
            if (i < drawBufCount && (db < -1 || db > maxBufIdx)) {
                throw new IllegalArgumentException(
                    "BSZP draw_buffers[" + i + "] out of range for " + name + ": " + db);
            }
            if (i >= drawBufCount && (db < -1 || db > COLORTEX_COUNT - 1)) {
                throw new IllegalArgumentException(
                    "BSZP unused draw_buffers[" + i + "] out of range for " + name + ": " + db);
            }
            drawBufs[i] = db;
        }
        int flipMask = r.readU16();
        int blendState = r.readU8();
        if (blendState > BLEND_DEFAULT) {
            throw new IllegalArgumentException("BSZP invalid blend_state for " + name + ": " + blendState);
        }
        int blendSrcRgb = r.readU16();
        int blendDstRgb = r.readU16();
        int blendSrcAlpha = r.readU16();
        int blendDstAlpha = r.readU16();
        int alphaTestFunc = r.readU8();
        if (alphaTestFunc > ALPHA_ALWAYS) {
            throw new IllegalArgumentException("BSZP invalid alpha_test_func for " + name + ": " + alphaTestFunc);
        }
        float alphaTestRef = r.readFiniteF32("pass.alpha_test_ref");

        int uboBinding = r.readI32();
        int uboBytes = r.readBoundedU32(MAX_UBO_BYTES, "pass.ubo_bytes");
        int uboStageMask = r.readU8();
        if (uboBinding < -1 || uboBinding >= MAX_TOTAL_BINDINGS) {
            throw new IllegalArgumentException("BSZP invalid ubo_binding for " + name + ": " + uboBinding);
        }
        if (uboBinding < 0 && uboBytes != 0) {
            throw new IllegalArgumentException("BSZP non-zero ubo_bytes without ubo_binding for " + name);
        }
        if ((uboBytes & 15) != 0) {
            throw new IllegalArgumentException("BSZP unaligned ubo_bytes for " + name + ": " + uboBytes);
        }
        if ((uboStageMask & ~(STAGE_VERTEX | STAGE_FRAGMENT)) != 0) {
            throw new IllegalArgumentException("BSZP invalid ubo_stage_mask for " + name + ": " + uboStageMask);
        }

        int drawMode = r.readU8();
        int drawBinding = r.readI32();
        int drawBytes = r.readBoundedU32(MAX_UBO_BYTES, "pass.draw_bytes");
        int drawStageMask = r.readU8();
        if (drawMode > DRAW_UBO) {
            throw new IllegalArgumentException("BSZP invalid draw_mode for " + name + ": " + drawMode);
        }
        if (drawMode == DRAW_NONE && (drawBinding != -1 || drawBytes != 0)) {
            throw new IllegalArgumentException("BSZP invalid DRAW_NONE fields for " + name);
        }
        if (drawMode == DRAW_PUSH_CONSTANT && (drawBinding != -1 || drawBytes > MAX_PUSH_CONSTANT_BYTES)) {
            throw new IllegalArgumentException(
                "BSZP invalid DRAW_PUSH_CONSTANT for " + name + ": binding=" + drawBinding + ", bytes=" + drawBytes);
        }
        if (drawMode == DRAW_UBO && (drawBinding < 0 || drawBinding >= MAX_TOTAL_BINDINGS)) {
            throw new IllegalArgumentException("BSZP invalid DRAW_UBO binding for " + name + ": " + drawBinding);
        }
        if ((drawBytes & 15) != 0) {
            throw new IllegalArgumentException("BSZP unaligned draw_bytes for " + name + ": " + drawBytes);
        }
        if ((drawStageMask & ~(STAGE_VERTEX | STAGE_FRAGMENT)) != 0) {
            throw new IllegalArgumentException("BSZP invalid draw_stage_mask for " + name + ": " + drawStageMask);
        }

        int terrainVbufBinding = r.readI32();
        int blockIdLutBinding = r.readI32();
        int totalBindings = r.readBoundedU32(MAX_TOTAL_BINDINGS, "pass.total_bindings");
        int passFlags = r.readU8();
        if (terrainVbufBinding < -1 || terrainVbufBinding >= MAX_TOTAL_BINDINGS) {
            throw new IllegalArgumentException("BSZP invalid terrain_vbuf_binding for " + name);
        }
        if (blockIdLutBinding < -1 || blockIdLutBinding >= MAX_TOTAL_BINDINGS) {
            throw new IllegalArgumentException("BSZP invalid block_id_lut_binding for " + name);
        }

        int ufCount = r.readBoundedU32(MAX_FIELDS, "pass.uniform_field_count");
        if ((long) ufCount * 33L > r.remaining()) {
            throw new IllegalArgumentException("BSZP truncated uniform_fields for " + name);
        }
        List<UniformField> uFields = new ArrayList<>(ufCount);
        for (int i = 0; i < ufCount; i++) {
            uFields.add(readField(r, uboBytes, name));
        }

        int dfCount = r.readBoundedU32(MAX_FIELDS, "pass.draw_field_count");
        if ((long) dfCount * 33L > r.remaining()) {
            throw new IllegalArgumentException("BSZP truncated draw_fields for " + name);
        }
        List<UniformField> dFields = new ArrayList<>(dfCount);
        for (int i = 0; i < dfCount; i++) {
            dFields.add(readField(r, drawBytes, name));
        }

        int sCount = r.readBoundedU32(MAX_FIELDS, "pass.sampler_count");
        if ((long) sCount * 11L > r.remaining()) {
            throw new IllegalArgumentException("BSZP truncated samplers for " + name);
        }
        List<Sampler> samplers = new ArrayList<>(sCount);
        for (int i = 0; i < sCount; i++) {
            String sName = r.readStr(MAX_STRING_BYTES, "sampler.name");
            int binding = r.readBoundedU32(MAX_TOTAL_BINDINGS - 1, "sampler.binding");
            int sKind = r.readU8();
            if (sKind > SAMPLER_U2D) {
                throw new IllegalArgumentException("BSZP invalid sampler.kind for " + name + "." + sName + ": " + sKind);
            }
            boolean isShadow = r.readBool("sampler.is_shadow");
            int stageMask = r.readU8();
            if ((stageMask & ~(STAGE_VERTEX | STAGE_FRAGMENT)) != 0) {
                throw new IllegalArgumentException("BSZP invalid sampler.stage_mask for " + name + "." + sName);
            }
            samplers.add(new Sampler(sName, binding, sKind, isShadow, stageMask));
        }

        int viCount = r.readBoundedU32(MAX_FIELDS, "pass.vs_input_count");
        if ((long) viCount * 17L > r.remaining()) {
            throw new IllegalArgumentException("BSZP truncated vs_inputs for " + name);
        }
        List<VsInput> vsInputs = new ArrayList<>(viCount);
        for (int i = 0; i < viCount; i++) {
            String vName = r.readStr(MAX_STRING_BYTES, "vs_input.name");
            int loc = r.readBoundedU32(MAX_VS_INPUT_LOCATION, "vs_input.location");
            int slots = r.readBoundedU32(MAX_VS_INPUT_LOCATION + 1, "vs_input.slots");
            int typeTag = r.readU8();
            if (typeTag > TYPE_STRUCT) {
                throw new IllegalArgumentException("BSZP invalid vs_input.type_tag for " + name + "." + vName);
            }
            int elemCount = r.readBoundedU32(MAX_FIELDS, "vs_input.elem_count");
            vsInputs.add(new VsInput(vName, loc, slots, typeTag, elemCount));
        }

        int beforeGlsl = r.position();
        String vsGlsl = r.readStr(MAX_GLSL_BYTES, "pass.vs_glsl");
        String fsGlsl = r.readStr(MAX_GLSL_BYTES, "pass.fs_glsl");
        r.lastPassGlslBytes = (r.position() - beforeGlsl) - 8L;
        if (vsGlsl.isEmpty() || fsGlsl.isEmpty()) {
            throw new IllegalArgumentException("BSZP empty GLSL source in pass " + name);
        }

        return new Pass(
            name, kind, vertexMode, drawBufCount, drawBufs,
            flipMask, blendState, blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha,
            alphaTestFunc, alphaTestRef,
            uboBinding, uboBytes, uboStageMask,
            drawMode, drawBinding, drawBytes, drawStageMask,
            terrainVbufBinding, blockIdLutBinding, totalBindings, passFlags,
            uFields, dFields, samplers, vsInputs, vsGlsl, fsGlsl);
    }

    private static UniformField readField(Reader r, int blockBytes, String passName) {
        String name = r.readStr(MAX_STRING_BYTES, "uniform.name");
        r.require(21, "uniform fixed fields");
        int typeTag = r.readU8();
        if (typeTag > TYPE_STRUCT) {
            throw new IllegalArgumentException("BSZP invalid uniform.type_tag for " + passName + "." + name + ": " + typeTag);
        }
        boolean isArray = r.readBool("uniform.is_array");
        boolean isPerDraw = r.readBool("uniform.is_per_draw");
        int stageMask = r.readU8();
        if ((stageMask & ~(STAGE_VERTEX | STAGE_FRAGMENT)) != 0) {
            throw new IllegalArgumentException("BSZP invalid uniform.stage_mask for " + passName + "." + name);
        }
        int offset = r.readBoundedU32(MAX_UBO_BYTES, "uniform.offset");
        int size = r.readBoundedU32(MAX_UBO_BYTES, "uniform.size");
        int elemCount = r.readBoundedU32(MAX_FIELDS, "uniform.elem_count");
        int stride = r.readBoundedU32(MAX_UBO_BYTES, "uniform.stride");
        if ((long) offset + (long) size > blockBytes) {
            throw new IllegalArgumentException(
                "BSZP uniform field out of block bounds: " + passName + "." + name
                    + " [" + offset + ".." + ((long) offset + size) + ") > " + blockBytes);
        }
        boolean hasDefault = r.readBool("uniform.has_default");
        String defRaw = r.readStr(MAX_STRING_BYTES, "uniform.default_str");
        if (!hasDefault && !defRaw.isEmpty()) {
            throw new IllegalArgumentException("BSZP non-empty default_str when has_default=0 for " + name);
        }
        int memberCount = r.readBoundedU32(MAX_FIELDS, "uniform.member_count");
        if (memberCount > 0 && typeTag != TYPE_STRUCT) {
            throw new IllegalArgumentException("BSZP non-struct uniform has members: " + passName + "." + name);
        }
        List<StructMember> members;
        if (memberCount == 0) {
            members = List.of();
        } else {
            if ((long) memberCount * 22L > r.remaining()) {
                throw new IllegalArgumentException("BSZP truncated struct members for " + passName + "." + name);
            }
            int elemBound = (isArray && stride > 0) ? Math.min(stride, size) : size;
            members = new ArrayList<>(memberCount);
            for (int i = 0; i < memberCount; i++) {
                String mName = r.readStr(MAX_STRING_BYTES, "member.name");
                r.require(18, "struct member fixed fields");
                int mTag = r.readU8();
                if (mTag > TYPE_STRUCT) {
                    throw new IllegalArgumentException("BSZP invalid member.type_tag: " + mTag);
                }
                boolean mArr = r.readBool("member.is_array");
                int mOff = r.readBoundedU32(MAX_UBO_BYTES, "member.offset");
                int mSize = r.readBoundedU32(MAX_UBO_BYTES, "member.size");
                int mElem = r.readBoundedU32(MAX_FIELDS, "member.elem_count");
                int mStride = r.readBoundedU32(MAX_UBO_BYTES, "member.stride");
                if ((long) mOff + (long) mSize > elemBound) {
                    throw new IllegalArgumentException(
                        "BSZP struct member out of bounds: " + name + "." + mName);
                }
                members.add(new StructMember(mName, mTag, mArr, mOff, mSize, mElem, mStride));
            }
        }
        return new UniformField(
            name, typeTag, isArray, isPerDraw, stageMask,
            offset, size, elemCount, stride, hasDefault ? defRaw : null, members);
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
            | ((b[off + 1] & 0xFF) << 16)
            | ((b[off + 2] & 0xFF) << 8)
            | (b[off + 3] & 0xFF);
    }

    /** Returns {@code true} if {@code a} and {@code b} represent identical PNG byte sequences. */
    public static boolean samePngBytes(CustomTexture a, CustomTexture b) {
        return Arrays.equals(a.rawPngBytes, b.rawPngBytes);
    }

    private static final class Reader {
        private final ByteBuffer buf;
        private final CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        long lastPassGlslBytes;

        Reader(ByteBuffer slice) {
            this.buf = slice.order(ByteOrder.LITTLE_ENDIAN);
        }

        int position() { return buf.position(); }
        int remaining() { return buf.remaining(); }

        void require(int bytes, String what) {
            if (bytes < 0 || buf.remaining() < bytes) {
                throw new IllegalArgumentException(
                    "BSZP truncated while reading " + what + " (need " + bytes + ", have " + buf.remaining() + ")");
            }
        }

        int readU8() {
            require(1, "u8");
            return buf.get() & 0xFF;
        }

        byte readI8() {
            require(1, "i8");
            return buf.get();
        }

        int readU16() {
            require(2, "u16");
            return buf.getShort() & 0xFFFF;
        }

        int readI32() {
            require(4, "i32");
            return buf.getInt();
        }

        int readBoundedU32(int max, String field) {
            require(4, field);
            int v = buf.getInt();
            if (v < 0 || v > max) {
                throw new IllegalArgumentException(
                    "BSZP " + field + " out of range: " + Integer.toUnsignedString(v) + " (max " + max + ")");
            }
            return v;
        }

        float readFiniteF32(String field) {
            require(4, field);
            float v = Float.intBitsToFloat(buf.getInt());
            if (!Float.isFinite(v)) {
                throw new IllegalArgumentException("BSZP non-finite float in " + field + ": " + v);
            }
            return v;
        }

        boolean readBool(String field) {
            int v = readU8();
            if (v == 0) return false;
            if (v == 1) return true;
            throw new IllegalArgumentException("BSZP invalid bool in " + field + ": " + v);
        }

        byte[] readBytes(int len) {
            require(len, "blob");
            byte[] out = new byte[len];
            buf.get(out);
            return out;
        }

        String readStr(int maxLen, String field) {
            int len = readBoundedU32(maxLen, field + ".len");
            if (len > buf.remaining()) {
                throw new IllegalArgumentException(
                    "BSZP truncated string " + field + " (len=" + len + ", rem=" + buf.remaining() + ")");
            }
            if (len == 0) {
                return "";
            }
            int pos = buf.position();
            ByteBuffer view = buf.slice(pos, len);
            buf.position(pos + len);
            utf8.reset();
            try {
                CharBuffer cb = utf8.decode(view);
                return cb.toString();
            } catch (CharacterCodingException ex) {
                throw new IllegalArgumentException("BSZP invalid UTF-8 in " + field, ex);
            }
        }
    }
}