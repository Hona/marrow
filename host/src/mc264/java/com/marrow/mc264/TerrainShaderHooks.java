package com.marrow.mc264;

import com.marrow.hostcore.HostCoreAgent;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.marrow.mc264.bloodstream.zip.BloodstreamShaderc;
import com.mojang.blaze3d.pipeline.PipelineBuilder;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.util.ShaderCompileException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/**
 * Composable, fail-closed terrain shader hook composer and binding-layout planner for
 * Minecraft {@code 26.4.1}.
 *
 * <p>Discovers {@code assets/<mod_id>/shaders/terrain_hook.vsh} and {@code terrain_hook.fsh}
 * during {@code ShaderManager.loadConfigs}, orders them deterministically in topological pack
 * order ({@code SECT_MOD_TABLE} across mounted {@code .clot} slots, then lexicographically for
 * any extra resource-pack namespaces), isolates each mod's top-level GLSL symbols and
 * {@code // @marrow bind <0..3> ubo|sampler2D} declarations, validates each snippet against
 * both GLSL 330 (vanilla {@code GlslCompiler}) and GLSL 450 (Bloodstream v2), and composes the
 * surviving hooks into:
 * <ol>
 *   <li>Vanilla {@code core/terrain.{vsh,fsh}} (after {@link TerrainShaderAccel} so compact
 *       64-byte quads, pre-multiplied MVP, and fast sampling remain active).</li>
 *   <li>Bloodstream v2 {@code terrain_gbuf.vert}, {@code terrain_gbuf_{solid,cutout}.frag},
 *       {@code shadow_terrain.vert}, {@code shadow_terrain_solid.vert}, and
 *       {@code shadow_cutout.frag} (lazily recompiled only when at least one hook is active).</li>
 * </ol>
 *
 * <p>When no terrain hook is present, every hook point short-circuits on a single volatile read
 * and leaves vanilla shaders, {@link TerrainShaderAccel}, and precompiled
 * {@code BloodstreamSpirv} byte-identical.
 */
public final class TerrainShaderHooks {
    /** Resource path (inside {@code assets/<mod_id>/}) for a vertex terrain hook snippet. */
    public static final String HOOK_VSH_PATH = "shaders/terrain_hook.vsh";
    /** Resource path (inside {@code assets/<mod_id>/}) for a fragment terrain hook snippet. */
    public static final String HOOK_FSH_PATH = "shaders/terrain_hook.fsh";
    /** Marker comment appended to composed vanilla {@code core/terrain.{vsh,fsh}} sources. */
    public static final String GEN_MARKER_PREFIX = "// MARROW_TERRAIN_HOOKS_GEN=";
    /** Marker comment suppressing {@code layout(early_fragment_tests) in;} when a fragment hook may discard. */
    public static final String NO_EARLY_Z_MARKER = "// MARROW_TERRAIN_NO_EARLY_Z";
    /** Prefix for composed {@code set = 0} custom terrain uniform names ({@code MarrowTerrainB0..B7}). */
    public static final String UNIFORM_PREFIX = "MarrowTerrainB";
    /** Classpath root holding bundled Bloodstream v2 terrain GLSL sources for lazy recompilation. */
    public static final String BS_SHADER_RESOURCE_ROOT = "/META-INF/marrow/shaders/bs/";

    /** Required entry function name inside {@code terrain_hook.vsh}. */
    public static final String VERTEX_ENTRY = "marrow_terrain_vertex";
    /** Post-sample entry function name inside {@code terrain_hook.fsh}. */
    public static final String FRAGMENT_ENTRY = "marrow_terrain_fragment";
    /** Optional pre-sample UV entry function name inside {@code terrain_hook.fsh}. */
    public static final String UV_ENTRY = "marrow_terrain_uv";

    /** Matches {@code marrow.GPU_BIND_NONE}. */
    public static final int BIND_NONE = 0;
    /** Matches {@code marrow.GPU_BIND_TEXTURE} ({@code sampler2D}). */
    public static final int BIND_TEXTURE = 1;
    /** Matches {@code marrow.GPU_BIND_UBO} ({@code std140} uniform buffer). */
    public static final int BIND_UBO = 2;

    /** Maximum mod-local terrain binding slots ({@code 0..3}, matches {@code marrow.GPU_TERRAIN_MAX_BINDINGS}). */
    public static final int MAX_LOCAL_BINDINGS = 4;
    /** Maximum composed {@code set = 0} custom terrain bindings on Vulkan and Bloodstream v2. */
    public static final int MAX_GLOBAL_BINDINGS = 8;
    /**
     * Maximum composed {@code set = 0} custom terrain bindings on Metal 3 so vanilla
     * {@code core/terrain} (up to 12 descriptors without OIT) stays in {@code 0..15}, strictly
     * below {@code MetalNative.VBO_SLOT_BASE} ({@code 16}) and Metal's 16-sampler limit.
     */
    public static final int MAX_METAL_GLOBAL_BINDINGS = 4;
    /** First {@code set = 0} binding slot assigned to custom terrain bindings in Bloodstream v2 ({@code 4..11}). */
    public static final int BS_FIRST_CUSTOM_BINDING = 4;
    /** Maximum accepted character length for a single hook snippet. */
    public static final int MAX_SNIPPET_CHARS = 131_072;

    private static final int MAX_RETAINED_PLANS = 4;
    // Lazy holder so TerrainShaderHooks.<clinit> never initializes Identifier (netty-codec) on compile-only CPs.
    private static final class Ids {
        static final Identifier TERRAIN_SHADER_ID =
            Identifier.withDefaultNamespace("core/terrain");
        static final Identifier TERRAIN_VSH_LOC =
            Identifier.withDefaultNamespace("shaders/core/terrain.vsh");
        static final Identifier TERRAIN_FSH_LOC =
            Identifier.withDefaultNamespace("shaders/core/terrain.fsh");
    }

    private static final String VANILLA_MAIN_ANCHOR = "void main() {";
    private static final String VANILLA_VSH_DECODE_ANCHOR =
        "VertexData vertexData = decodeVertex(TerrainVertexBuffer, BufferStartOffsets, gl_VertexIndex);";
    private static final String VANILLA_FSH_CUTOUT_ANCHOR = "    #ifdef ALPHA_CUTOUT";

    /** Canonical GLSL definition of {@code MarrowTerrainVertex} shared across vanilla and Bloodstream v2. */
    public static final String GLSL_VERTEX_STRUCT = """
        struct MarrowTerrainVertex {
            vec3 blockOffsetPos;
            vec3 localPos;
            ivec3 chunkPos;
            ivec3 cameraBlockPos;
            vec3 cameraOffset;
            vec2 uv0;
            vec2 uv2;
            vec4 color;
            vec3 normal;
            uint matBits;
            uint auxBits;
            int cornerId;
            float gameTime;
            bool isShadow;
            bool replaceWave;
        };
        """;

    /** Canonical GLSL definition of {@code MarrowTerrainUv} shared across vanilla and Bloodstream v2. */
    public static final String GLSL_UV_STRUCT = """
        struct MarrowTerrainUv {
            vec2 uv0;
            vec4 uvBounds;
            vec2 atlasSize;
            vec3 localPos;
            vec3 blockOffsetPos;
            ivec3 chunkPos;
            uint matBits;
            uint auxBits;
            float gameTime;
            bool isCutout;
        };
        """;

    /** Canonical GLSL definition of {@code MarrowTerrainFrag} shared across vanilla and Bloodstream v2. */
    public static final String GLSL_FRAG_STRUCT = """
        struct MarrowTerrainFrag {
            vec4 color;
            vec2 uv0;
            vec2 uv2;
            vec3 localPos;
            vec3 blockOffsetPos;
            ivec3 chunkPos;
            ivec3 cameraBlockPos;
            vec3 normal;
            uint matBits;
            uint auxBits;
            float gameTime;
            bool isCutout;
            bool discardFrag;
        };
        """;

    private static final String VANILLA_VSH_VARYINGS = """
        layout(location = 5) out vec3 marrowThLocalPos;
        layout(location = 6) flat out vec3 marrowThBlockOff;
        layout(location = 7) flat out ivec3 marrowThChunkPos;
        layout(location = 8) out vec2 marrowThUv2;
        layout(location = 9) flat out vec3 marrowThNormal;
        layout(location = 10) flat out uvec2 marrowThMeta;
        """;

    private static final String VANILLA_FSH_VARYINGS = """
        layout(location = 5) in vec3 marrowThLocalPos;
        layout(location = 6) flat in vec3 marrowThBlockOff;
        layout(location = 7) flat in ivec3 marrowThChunkPos;
        layout(location = 8) in vec2 marrowThUv2;
        layout(location = 9) flat in vec3 marrowThNormal;
        layout(location = 10) flat in uvec2 marrowThMeta;
        """;

    private static final String BS_VSH_VARYINGS = """
        layout(location = 8) out vec3 marrowThLocalPos;
        layout(location = 9) flat out vec3 marrowThBlockOff;
        layout(location = 10) flat out ivec3 marrowThChunkPos;
        layout(location = 11) flat out uvec2 marrowThMeta;
        """;

    private static final String VANILLA_VSH_UV_BOUNDS_VARYING =
        "layout(location = 11) flat out vec4 marrowThUvBounds;\n";

    private static final String VANILLA_FSH_UV_BOUNDS_VARYING =
        "layout(location = 11) flat in vec4 marrowThUvBounds;\n";

    private static final String BS_FSH_VARYINGS = """
        layout(location = 8) in vec3 marrowThLocalPos;
        layout(location = 9) flat in vec3 marrowThBlockOff;
        layout(location = 10) flat in ivec3 marrowThChunkPos;
        layout(location = 11) flat in uvec2 marrowThMeta;
        """;

    private static final String BS_SHADOW_VSH_VARYINGS = """
        layout(location = 3) out vec3 marrowThLocalPos;
        layout(location = 4) flat out vec3 marrowThBlockOff;
        layout(location = 5) flat out ivec3 marrowThChunkPos;
        layout(location = 6) flat out uvec2 marrowThMeta;
        layout(location = 7) flat out vec4 marrowThUvBounds;
        """;

    private static final String BS_SHADOW_FSH_VARYINGS = """
        layout(location = 3) in vec3 marrowThLocalPos;
        layout(location = 4) flat in vec3 marrowThBlockOff;
        layout(location = 5) flat in ivec3 marrowThChunkPos;
        layout(location = 6) flat in uvec2 marrowThMeta;
        layout(location = 7) flat in vec4 marrowThUvBounds;
        """;

    private static final String VANILLA_NORMAL_HELPER_STD = """
        vec3 marrowThComputeNormal(usamplerBuffer vb, ivec2 offsets, uvec4 pd1, uvec4 pd2) {
            int bBase = offsets.y + int(pd2.y) * PER_BAKED_FACE_INCREMENT;
            vec3 p0 = uintBitsToFloat(texelFetch(vb, bBase).xyz);
            vec3 p1 = uintBitsToFloat(texelFetch(vb, bBase + PER_BAKED_FACE_VERTEX_INCREMENT).xyz);
            vec3 p2 = uintBitsToFloat(texelFetch(vb, bBase + 2 * PER_BAKED_FACE_VERTEX_INCREMENT).xyz);
            vec3 nRaw = cross(p1 - p0, p2 - p0);
            float l2 = dot(nRaw, nRaw);
            if (l2 < 1e-8) {
                vec3 p3 = uintBitsToFloat(texelFetch(vb, bBase + 3 * PER_BAKED_FACE_VERTEX_INCREMENT).xyz);
                nRaw = cross(p2 - p0, p3 - p0);
                l2 = dot(nRaw, nRaw);
                if (l2 < 1e-8) {
                    nRaw = cross(p1 - p0, p3 - p0);
                    l2 = dot(nRaw, nRaw);
                }
            }
            return l2 > 1e-12 ? nRaw * inversesqrt(l2) : vec3(0.0, 1.0, 0.0);
        }
        """;

    private static final String VANILLA_NORMAL_HELPER_COMPACT = """
        vec3 marrowThUnpackCompact(uvec2 xy) {
            uint ux = xy.x & 0x1FFFFFu;
            uint uy = ((xy.x >> 21u) | (xy.y << 11u)) & 0x1FFFFFu;
            uint uz = (xy.y >> 10u) & 0x1FFFFFu;
            return (vec3(float(ux), float(uy), float(uz)) - 1048576.0) * (1.0 / 65536.0);
        }
        vec3 marrowThComputeNormal(usamplerBuffer vb, ivec2 offsets, uvec4 pd1, uvec4 pd2) {
            uint shortIdx = (pd1.x >> 24u) | ((pd1.y & 0xFFu) << 8u);
            int qIdx = (shortIdx != 0xFFFFu) ? int(shortIdx) : int(pd2.y);
            int bBase = offsets.y + (qIdx << 2);
            vec3 p0 = marrowThUnpackCompact(texelFetch(vb, bBase).xy);
            vec3 p1 = marrowThUnpackCompact(texelFetch(vb, bBase + 1).xy);
            vec3 p2 = marrowThUnpackCompact(texelFetch(vb, bBase + 2).xy);
            vec3 nRaw = cross(p1 - p0, p2 - p0);
            float l2 = dot(nRaw, nRaw);
            if (l2 < 1e-8) {
                vec3 p3 = marrowThUnpackCompact(texelFetch(vb, bBase + 3).xy);
                nRaw = cross(p2 - p0, p3 - p0);
                l2 = dot(nRaw, nRaw);
                if (l2 < 1e-8) {
                    nRaw = cross(p1 - p0, p3 - p0);
                    l2 = dot(nRaw, nRaw);
                }
            }
            return l2 > 1e-12 ? nRaw * inversesqrt(l2) : vec3(0.0, 1.0, 0.0);
        }
        """;

    private static final String VANILLA_UV_BOUNDS_HELPER_STD = """
        vec4 marrowThComputeUvBounds(usamplerBuffer vb, ivec2 offsets, uvec4 pd1, uvec4 pd2) {
            int bBase = offsets.y + int(pd2.y) * PER_BAKED_FACE_INCREMENT;
            int i1 = bBase + PER_BAKED_FACE_VERTEX_INCREMENT;
            int i2 = bBase + 2 * PER_BAKED_FACE_VERTEX_INCREMENT;
            int i3 = bBase + 3 * PER_BAKED_FACE_VERTEX_INCREMENT;
            vec2 t0 = vec2(uintBitsToFloat(texelFetch(vb, bBase).w), uintBitsToFloat(texelFetch(vb, bBase + 1).r));
            vec2 t1 = vec2(uintBitsToFloat(texelFetch(vb, i1).w), uintBitsToFloat(texelFetch(vb, i1 + 1).r));
            vec2 t2 = vec2(uintBitsToFloat(texelFetch(vb, i2).w), uintBitsToFloat(texelFetch(vb, i2 + 1).r));
            vec2 t3 = vec2(uintBitsToFloat(texelFetch(vb, i3).w), uintBitsToFloat(texelFetch(vb, i3 + 1).r));
            return vec4(min(min(t0, t1), min(t2, t3)), max(max(t0, t1), max(t2, t3)));
        }
        """;

    private static final String VANILLA_UV_BOUNDS_HELPER_COMPACT = """
        vec4 marrowThComputeUvBounds(usamplerBuffer vb, ivec2 offsets, uvec4 pd1, uvec4 pd2) {
            uint shortIdx = (pd1.x >> 24u) | ((pd1.y & 0xFFu) << 8u);
            int qIdx = (shortIdx != 0xFFFFu) ? int(shortIdx) : int(pd2.y);
            int bBase = offsets.y + (qIdx << 2);
            vec2 t0 = uintBitsToFloat(texelFetch(vb, bBase).zw);
            vec2 t1 = uintBitsToFloat(texelFetch(vb, bBase + 1).zw);
            vec2 t2 = uintBitsToFloat(texelFetch(vb, bBase + 2).zw);
            vec2 t3 = uintBitsToFloat(texelFetch(vb, bBase + 3).zw);
            return vec4(min(min(t0, t1), min(t2, t3)), max(max(t0, t1), max(t2, t3)));
        }
        """;

    private static final String GLSL_CLAMP_UV_HELPER = """
        vec2 marrowThClampUv(vec2 uv, vec2 origUv, vec4 uvBounds, vec2 atlasSize) {
            vec2 bMin = min(uvBounds.xy, uvBounds.zw);
            vec2 bMax = max(uvBounds.xy, uvBounds.zw);
            vec2 mid = 0.5 * (bMin + bMax);
            vec2 halfPx = 0.5 / max(atlasSize, vec2(1.0));
            vec2 lo = min(bMin + halfPx, mid);
            vec2 hi = max(bMax - halfPx, mid);
            vec2 safe = vec2(
                (isnan(uv.x) || isinf(uv.x)) ? origUv.x : uv.x,
                (isnan(uv.y) || isinf(uv.y)) ? origUv.y : uv.y
            );
            vec2 clamped = clamp(safe, lo, hi);
            return vec2(uv.x == origUv.x ? origUv.x : clamped.x, uv.y == origUv.y ? origUv.y : clamped.y);
        }
        """;

    private static final String VANILLA_UV_SAMPLE_HELPERS_STD = """
        vec4 marrowThSampleNearestStd(sampler2D source, vec2 uv, vec2 pixelSize, vec2 du, vec2 dv) {
            vec2 texelScreenSize = max(sqrt(du * du + dv * dv), vec2(1e-10));
            return sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);
        }
        vec4 marrowThSampleRGSSStd(sampler2D source, vec2 uv, vec2 pixelSize, vec2 du, vec2 dv) {
            vec2 texelScreenSize = max(sqrt(du * du + dv * dv), vec2(1e-10));
            float maxTexelSize = max(texelScreenSize.x, texelScreenSize.y);
            float minPixelSize = min(pixelSize.x, pixelSize.y);
            float blendFactor = smoothstep(minPixelSize, minPixelSize * 2.0, maxTexelSize);
            float duLength = length(du);
            float dvLength = length(dv);
            float effectiveDerivative = sqrt(min(duLength, dvLength) * max(duLength, dvLength));
            float mipLevelExact = max(0.0, log2(max(effectiveDerivative, 1e-20) / minPixelSize));
            float mipLevelLow = floor(mipLevelExact);
            float mipLevelHigh = mipLevelLow + 1.0;
            float mipBlend = fract(mipLevelExact);
            const vec2 offsets[4] = vec2[](
                vec2(0.125, 0.375),
                vec2(-0.125, -0.375),
                vec2(0.375, -0.125),
                vec2(-0.375, 0.125)
            );
            vec4 rgssColorLow = vec4(0.0);
            vec4 rgssColorHigh = vec4(0.0);
            for (int i = 0; i < 4; ++i) {
                vec2 sampleUV = uv + offsets[i] * pixelSize;
                rgssColorLow += textureLod(source, sampleUV, mipLevelLow);
                rgssColorHigh += textureLod(source, sampleUV, mipLevelHigh);
            }
            vec4 rgssColor = mix(rgssColorLow * 0.25, rgssColorHigh * 0.25, mipBlend);
            vec4 nearestColor = sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);
            return mix(nearestColor, rgssColor, blendFactor);
        }
        """;

    private static final String VANILLA_UV_SAMPLE_HELPERS_FAST = """
        #ifdef MARROW_FAST_TEXTURE_SAMPLING
        vec4 marrowThSampleNearestFast(sampler2D source, vec2 uv, vec2 texSize, vec2 pixelSize, vec2 du, vec2 dv) {
            vec2 invTexelScreenSize = inversesqrt(max(du * du + dv * dv, vec2(1e-20)));
            return marrowSampleNearestInv(source, uv, texSize, pixelSize, du, dv, invTexelScreenSize);
        }
        vec4 marrowThSampleRGSSFast(sampler2D source, vec2 uv, vec2 texSize, vec2 pixelSize, vec2 du, vec2 dv) {
            vec2 lenSq = du * du + dv * dv;
            float maxLenSq = max(lenSq.x, lenSq.y);
            float minPixelSize = min(pixelSize.x, pixelSize.y);
            if (maxLenSq <= minPixelSize * minPixelSize) {
                return marrowSampleNearestInv(source, uv, texSize, pixelSize, du, dv, inversesqrt(max(lenSq, vec2(1e-20))));
            }
            float maxTexelSize = sqrt(maxLenSq);
            float blendFactor = smoothstep(minPixelSize, minPixelSize * 2.0, maxTexelSize);
            if (blendFactor <= 0.0) {
                return marrowSampleNearestInv(source, uv, texSize, pixelSize, du, dv, inversesqrt(max(lenSq, vec2(1e-20))));
            }
            float duLength = length(du);
            float dvLength = length(dv);
            float effectiveDerivative = sqrt(duLength * dvLength);
            float mipLevelExact = max(0.0, log2(max(effectiveDerivative, 1e-20) / minPixelSize));
            const vec2 offsets[4] = vec2[](
                vec2(0.125, 0.375),
                vec2(-0.125, -0.375),
                vec2(0.375, -0.125),
                vec2(-0.375, 0.125)
            );
            vec4 rgssColor = vec4(0.0);
            for (int i = 0; i < 4; ++i) {
                rgssColor += textureLod(source, uv + offsets[i] * pixelSize, mipLevelExact);
            }
            rgssColor *= 0.25;
            if (blendFactor >= 1.0) {
                return rgssColor;
            }
            vec4 nearestColor = marrowSampleNearestInv(source, uv, texSize, pixelSize, du, dv, inversesqrt(max(lenSq, vec2(1e-20))));
            return mix(nearestColor, rgssColor, blendFactor);
        }
        #endif
        """;

    private static final String BS_UV_SAMPLE_HELPER = """
        vec4 marrowThSampleAtlasCrisp(sampler2D atlas, vec2 uv, vec2 pixelSize, vec2 du, vec2 dv) {
            vec2 texelScreenSize = max(sqrt(du * du + dv * dv), vec2(1e-7));
            vec2 uvTexel = uv / pixelSize;
            vec2 center = floor(uvTexel + 0.5) - 0.5;
            vec2 off = uvTexel - center;
            off = clamp((off - 0.5) * pixelSize / texelScreenSize + 0.5, vec2(0.0), vec2(1.0));
            return textureGrad(atlas, (center + off) * pixelSize, du, dv);
        }
        """;

    private static final Set<String> FORBIDDEN_ANYWHERE = Set.of(
        "gl_FragDepth", "gl_Position", "gl_FragColor", "gl_FragData", "gl_PointSize",
        "subpassInput", "subpassInputMS", "isubpassInput", "usubpassInput",
        "image1D", "image2D", "image3D", "imageCube", "imageBuffer", "image2DArray",
        "iimage2D", "uimage2D", "samplerBuffer", "isamplerBuffer", "usamplerBuffer",
        "sampler1D", "sampler3D", "samplerCube", "sampler2DArray", "sampler2DShadow",
        "samplerCubeArray", "sampler2DMS", "isampler2D", "usampler2D",
        "atomic_uint", "shared", "buffer", "attribute", "varying", "subroutine"
    );

    private static final Set<String> FORBIDDEN_TOP_LEVEL = Set.of(
        "in", "out", "inout", "uniform", "layout", "flat", "smooth", "noperspective",
        "centroid", "invariant", "patch", "sample", "coherent", "volatile", "restrict",
        "readonly", "writeonly"
    );

    private static final Set<String> PRECISION_QUALS = Set.of("lowp", "mediump", "highp");

    private static final Set<String> RESERVED_MACROS = Set.of(
        "main", "bs", "ALPHA_CUTOUT", "MULTIDRAW_TERRAIN", "IMPROVED_FOG", "CLOUDS_IN_FOG",
        "CHECK_WATER_MASK", "PER_FACE_INCREMENT", "PER_BAKED_FACE_INCREMENT",
        "PER_BAKED_FACE_VERTEX_INCREMENT", "OIT", "OIT_ALPHA_ONLY", "OIT_ACCUMULATE",
        "OIT_DEPTH_BOUNDS", "OIT_TRANSMITTANCE", "OIT_ADDITIVE"
    );

    private static final Set<String> GLSL_KEYWORDS = Set.of(
        "void", "bool", "int", "uint", "float", "double",
        "vec2", "vec3", "vec4", "bvec2", "bvec3", "bvec4",
        "ivec2", "ivec3", "ivec4", "uvec2", "uvec3", "uvec4",
        "dvec2", "dvec3", "dvec4",
        "mat2", "mat3", "mat4", "mat2x2", "mat2x3", "mat2x4",
        "mat3x2", "mat3x3", "mat3x4", "mat4x2", "mat4x3", "mat4x4",
        "sampler2D", "struct", "const", "uniform", "layout", "in", "out", "inout",
        "if", "else", "for", "while", "do", "switch", "case", "default",
        "break", "continue", "return", "discard", "true", "false",
        "lowp", "mediump", "highp", "precision", "precise", "invariant"
    );

    private static final AtomicLong NEXT_GEN = new AtomicLong(1L);
    private static final ConcurrentHashMap<Long, Plan> PLANS_BY_GEN = new ConcurrentHashMap<>();
    private static final ThreadLocal<Plan> RELOAD_PLAN = new ThreadLocal<>();
    private static volatile Plan activePlan = Plan.EMPTY;
    private static volatile boolean hasAnyActiveBindings;
    private static volatile boolean hasAnyPendingOrActive;
    private static volatile Map<String, String> cachedBsSources;

    private TerrainShaderHooks() {}

    /** Raw discovered vertex and/or fragment hook source strings for one mod namespace. */
    public record RawHook(String modId, String vertexSource, String fragmentSource) {
        public RawHook {
            Objects.requireNonNull(modId, "modId");
        }
    }

    /** One {@code // @marrow bind <slot> ubo|sampler2D} declaration parsed from a snippet. */
    public record LocalBindingDecl(int localSlot, int kind, String name, String instanceName) {}

    /** One deterministic global {@code set = 0} custom terrain binding assigned by a {@link Plan}. */
    public record GlobalBinding(
        int globalSlot,
        String modId,
        long modKey,
        int localSlot,
        int kind,
        String uniformName
    ) {
        /** Returns the Renderpearl {@link UniformType} for this binding. */
        public UniformType uniformType() {
            return kind == BIND_UBO ? UniformType.UNIFORM_BUFFER : UniformType.COMBINED_IMAGE_SAMPLER;
        }

        /** Returns the explicit {@code set = 0} binding index inside Bloodstream v2 terrain shaders. */
        public int bloodstreamBinding() {
            return BS_FIRST_CUSTOM_BINDING + globalSlot;
        }
    }

    /** One validated, symbol-isolated terrain hook snippet ready to splice into vanilla or Bloodstream GLSL. */
    public record ResolvedSnippet(
        int index,
        String modId,
        ShaderType stage,
        String entryFn,
        String uvEntryFn,
        String vanillaGlsl,
        String bloodstreamGlsl,
        boolean needsNormal,
        boolean mayDiscard,
        List<LocalBindingDecl> bindings
    ) {
        public ResolvedSnippet {
            bindings = List.copyOf(bindings);
        }

        /** Returns {@code true} when this snippet defines {@code marrow_terrain_vertex} or {@code marrow_terrain_fragment}. */
        public boolean hasPrimaryEntry() {
            return entryFn != null;
        }

        /** Returns {@code true} when this fragment snippet defines {@code marrow_terrain_uv}. */
        public boolean hasUvEntry() {
            return uvEntryFn != null;
        }
    }

    /** Structured diagnostic emitted when a snippet is rejected or a shader falls back. */
    public record Diagnostic(String code, String modId, String path, String message) {
        /** Formats this diagnostic for logs and {@code HostDiagRing}. */
        public String format() {
            if (path != null && !path.isEmpty()) {
                return modId + " (" + path + "): " + message;
            }
            return modId + ": " + message;
        }
    }

    /** Pluggable GLSL-to-SPIR-V validator used by {@link #buildPlan}. */
    @FunctionalInterface
    public interface SnippetValidator {
        /**
         * Compiles and validates {@code glsl} for {@code stage}.
         *
         * @param glsl450ExplicitBindings {@code true} for GLSL 450 Vulkan 1.0 with explicit
         *     {@code layout(set = 0, binding = N)}; {@code false} for GLSL 330 Vulkan 1.2 with
         *     auto-bound uniforms (matching vanilla {@code GlslCompiler}).
         */
        void validate(String label, ShaderType stage, String glsl, boolean glsl450ExplicitBindings)
            throws ShaderCompileException;
    }

    /** Pluggable GLSL 450 compiler used by {@link #compileBloodstreamShaders}. */
    @FunctionalInterface
    public interface Glsl450Compiler {
        /** Compiles and validates a standalone GLSL 450 shader stage to Vulkan 1.0 SPIR-V bytes. */
        byte[] compile(String label, ShaderType stage, String glsl) throws ShaderCompileException;
    }

    /** Compiled Bloodstream v2 terrain SPIR-V overrides for an active {@link Plan}. */
    public record BloodstreamCompiled(
        Plan effectivePlan,
        byte[] gbufVertSpv,
        byte[] gbufSolidFragSpv,
        byte[] gbufCutoutFragSpv,
        byte[] shadowSolidVertSpv,
        byte[] shadowCutoutVertSpv,
        byte[] shadowCutoutFragSpv,
        List<Diagnostic> diagnostics
    ) {
        public BloodstreamCompiled {
            diagnostics = List.copyOf(diagnostics);
        }

        /** Returns {@code true} when at least one Bloodstream terrain shader was overridden. */
        public boolean hasOverrides() {
            return effectivePlan != null && !effectivePlan.isEmpty() && gbufVertSpv != null;
        }
    }

    /** Immutable composed terrain-hook plan for one resource-reload generation. */
    public static final class Plan {
        /** Empty fast-path plan ({@code generation == 0}). */
        public static final Plan EMPTY = new Plan(0L, List.of(), List.of(), List.of(), List.of());

        private final long generation;
        private final List<ResolvedSnippet> vertexHooks;
        private final List<ResolvedSnippet> fragmentHooks;
        private final List<ResolvedSnippet> uvHooks;
        private final List<GlobalBinding> bindings;
        private final List<Diagnostic> diagnostics;
        private final List<String> modIds;
        private final boolean hasPostFragmentHooks;
        private final boolean needsNormal;
        private final boolean fragMayDiscard;
        private final boolean hasUboBinding;
        private final boolean hasTextureBinding;
        private final BindGroupLayout bindGroupLayout;
        private final List<CreateInfo.Uniform> bloodstreamUniforms;
        volatile String baseVsh;
        volatile String baseFsh;
        volatile boolean vanillaVshCompatible = true;
        volatile boolean vanillaFshCompatible = true;

        Plan(
            long generation,
            List<ResolvedSnippet> vertexHooks,
            List<ResolvedSnippet> fragmentHooks,
            List<GlobalBinding> bindings,
            List<Diagnostic> diagnostics
        ) {
            this.generation = generation;
            this.vertexHooks = List.copyOf(vertexHooks);
            this.fragmentHooks = List.copyOf(fragmentHooks);
            this.bindings = List.copyOf(bindings);
            this.diagnostics = List.copyOf(diagnostics);

            LinkedHashSet<String> mods = new LinkedHashSet<>();
            boolean norm = false;
            boolean disc = false;
            for (ResolvedSnippet s : this.vertexHooks) {
                mods.add(s.modId());
                if (s.needsNormal()) norm = true;
            }
            List<ResolvedSnippet> uvs = new ArrayList<>();
            boolean postFrag = false;
            for (ResolvedSnippet s : this.fragmentHooks) {
                mods.add(s.modId());
                if (s.hasUvEntry()) uvs.add(s);
                if (s.hasPrimaryEntry()) postFrag = true;
                if (s.needsNormal()) norm = true;
                if (s.mayDiscard()) disc = true;
            }
            this.uvHooks = List.copyOf(uvs);
            this.hasPostFragmentHooks = postFrag;
            this.modIds = List.copyOf(mods);
            this.needsNormal = norm;
            this.fragMayDiscard = disc;

            boolean ubo = false;
            boolean tex = false;
            if (this.bindings.isEmpty()) {
                this.bindGroupLayout = null;
                this.bloodstreamUniforms = List.of();
            } else {
                BindGroupLayout.Builder b = BindGroupLayout.builder();
                List<CreateInfo.Uniform> bs = new ArrayList<>(this.bindings.size());
                for (GlobalBinding gb : this.bindings) {
                    if (gb.kind() == BIND_UBO) ubo = true;
                    if (gb.kind() == BIND_TEXTURE) tex = true;
                    UniformType ut = gb.uniformType();
                    b.withUniform(gb.uniformName(), ut);
                    bs.add(new CreateInfo.Uniform(gb.uniformName(), 0, gb.bloodstreamBinding(), ut, null));
                }
                this.bindGroupLayout = b.build();
                this.bloodstreamUniforms = List.copyOf(bs);
            }
            this.hasUboBinding = ubo;
            this.hasTextureBinding = tex;
        }

        /** Monotonic generation ID ({@code 0} for {@link #EMPTY}). */
        public long generation() { return generation; }
        /** Returns {@code true} when neither vertex nor fragment hooks are active. */
        public boolean isEmpty() { return vertexHooks.isEmpty() && fragmentHooks.isEmpty(); }
        /** Returns {@code true} when at least one vertex hook is active. */
        public boolean hasVertexHooks() { return !vertexHooks.isEmpty(); }
        /** Returns {@code true} when at least one fragment-stage snippet (UV or post-sample) is active. */
        public boolean hasFragmentHooks() { return !fragmentHooks.isEmpty(); }
        /** Returns {@code true} when at least one {@code marrow_terrain_uv} hook is active. */
        public boolean hasUvHooks() { return !uvHooks.isEmpty(); }
        /** Returns {@code true} when at least one post-sample {@code marrow_terrain_fragment} hook is active. */
        public boolean hasPostFragmentHooks() { return hasPostFragmentHooks; }
        /** Returns {@code true} when any active hook references {@code normal}. */
        public boolean needsNormal() { return needsNormal; }
        /** Returns {@code true} when any active fragment hook references {@code discard} or {@code discardFrag}. */
        public boolean fragMayDiscard() { return fragMayDiscard; }
        /** Returns {@code true} when at least one active binding is a UBO. */
        public boolean hasUboBinding() { return hasUboBinding; }
        /** Returns {@code true} when at least one active binding is a 2D texture. */
        public boolean hasTextureBinding() { return hasTextureBinding; }
        /** Active vertex hooks in deterministic topological pack order. */
        public List<ResolvedSnippet> vertexHooks() { return vertexHooks; }
        /** Active fragment-stage snippets (UV, post-sample, or both) in deterministic topological pack order. */
        public List<ResolvedSnippet> fragmentHooks() { return fragmentHooks; }
        /** Active fragment-stage snippets defining {@code marrow_terrain_uv}, in topological pack order. */
        public List<ResolvedSnippet> uvHooks() { return uvHooks; }
        /** Assigned global {@code set = 0} custom terrain bindings. */
        public List<GlobalBinding> bindings() { return bindings; }
        /** Diagnostics recorded while building this plan. */
        public List<Diagnostic> diagnostics() { return diagnostics; }
        /** Distinct active mod IDs in this plan. */
        public List<String> modIds() { return modIds; }
        /** Extra {@link BindGroupLayout} appended to vanilla {@code core/terrain} pipelines, or {@code null}. */
        public BindGroupLayout bindGroupLayout() { return bindGroupLayout; }
        /** Candidate {@link CreateInfo.Uniform} entries ({@code set = 0}, bindings {@code 4..11}) for Bloodstream v2. */
        public List<CreateInfo.Uniform> bloodstreamUniforms() { return bloodstreamUniforms; }

        /** Returns a sub-plan retaining only {@code keptVert}/{@code keptFrag} while preserving assigned global slot numbers. */
        Plan subset(List<ResolvedSnippet> keptVert, List<ResolvedSnippet> keptFrag) {
            if (keptVert.isEmpty() && keptFrag.isEmpty()) {
                return EMPTY;
            }
            Set<String> used = new HashSet<>();
            for (ResolvedSnippet s : keptVert) {
                for (LocalBindingDecl d : s.bindings()) {
                    used.add(s.modId() + "#" + d.localSlot());
                }
            }
            for (ResolvedSnippet s : keptFrag) {
                for (LocalBindingDecl d : s.bindings()) {
                    used.add(s.modId() + "#" + d.localSlot());
                }
            }
            List<GlobalBinding> keptBindings = new ArrayList<>(bindings.size());
            for (GlobalBinding gb : bindings) {
                if (used.contains(gb.modId() + "#" + gb.localSlot())) {
                    keptBindings.add(gb);
                }
            }
            return new Plan(generation, keptVert, keptFrag, keptBindings, diagnostics);
        }
    }

    /** Wrapper {@link ShaderSource} serving unhooked {@code core/terrain.{vsh,fsh}} on fail-closed retry. */
    private static final class FallbackShaderSource implements ShaderSource {
        private final ShaderSource delegate;
        private final String baseVsh;
        private final String baseFsh;

        FallbackShaderSource(ShaderSource delegate, String baseVsh, String baseFsh) {
            this.delegate = delegate;
            this.baseVsh = baseVsh;
            this.baseFsh = baseFsh;
        }

        @Override
        public String getShader(Identifier id, ShaderType type) {
            if (Ids.TERRAIN_SHADER_ID.equals(id)) {
                if (type == ShaderType.VERTEX && baseVsh != null) return baseVsh;
                if (type == ShaderType.FRAGMENT && baseFsh != null) return baseFsh;
            }
            return delegate.getShader(id, type);
        }

        @Override
        public CachedIncludeSource getInclude(Identifier id) {
            return delegate.getInclude(id);
        }

        @Override
        public void close() {
            // Owned by ShaderManager / PipelineCache; never close the delegate here.
        }
    }

    /** Returns the currently active {@link Plan} installed by {@code ShaderManager.apply}. */
    public static Plan activePlan() {
        return activePlan;
    }

    /** Returns {@code true} when the currently active {@link Plan} declares at least one custom binding. */
    public static boolean hasActiveBindings() {
        return hasAnyActiveBindings;
    }

    /** Returns {@code true} when {@code path} is a terrain hook snippet resource path. */
    public static boolean isHookResourcePath(String path) {
        return HOOK_VSH_PATH.equals(path) || HOOK_FSH_PATH.equals(path);
    }

    /**
     * Hook called at the start of {@code ShaderManager.loadConfigs(ResourceManager)}.
     * Discovers, orders, and validates all {@code assets/<mod_id>/shaders/terrain_hook.{vsh,fsh}}.
     */
    public static void beginReload(ResourceManager rm) {
        if (rm == null) {
            RELOAD_PLAN.set(Plan.EMPTY);
            return;
        }
        Map<Identifier, Resource> found;
        try {
            found = rm.listResources("shaders", id -> isHookResourcePath(id.getPath()));
        } catch (RuntimeException ex) {
            emitDiag(new Diagnostic("TERRAIN_HOOK_SCAN_FAIL", "marrow", "", ex.getMessage()));
            RELOAD_PLAN.set(Plan.EMPTY);
            return;
        }
        if (found == null || found.isEmpty()) {
            RELOAD_PLAN.set(Plan.EMPTY);
            return;
        }

        Map<String, String> vshByMod = new LinkedHashMap<>();
        Map<String, String> fshByMod = new LinkedHashMap<>();
        for (Map.Entry<Identifier, Resource> e : found.entrySet()) {
            Identifier id = e.getKey();
            String ns = id.getNamespace();
            if ("minecraft".equals(ns)) {
                continue;
            }
            String path = id.getPath();
            String fullPath = "assets/" + ns + "/" + path;
            try {
                String text = e.getValue().readAllAsString();
                if (text.length() > MAX_SNIPPET_CHARS) {
                    emitDiag(new Diagnostic("TERRAIN_HOOK_REJECTED", ns, fullPath,
                        "snippet exceeds " + MAX_SNIPPET_CHARS + " characters (" + text.length() + ")"));
                    continue;
                }
                if (HOOK_VSH_PATH.equals(path)) {
                    vshByMod.put(ns, text);
                } else if (HOOK_FSH_PATH.equals(path)) {
                    fshByMod.put(ns, text);
                }
            } catch (IOException | RuntimeException ex) {
                emitDiag(new Diagnostic("TERRAIN_HOOK_REJECTED", ns, fullPath,
                    "failed to read snippet: " + ex.getMessage()));
            }
        }
        if (vshByMod.isEmpty() && fshByMod.isEmpty()) {
            RELOAD_PLAN.set(Plan.EMPTY);
            return;
        }

        LinkedHashSet<String> allMods = new LinkedHashSet<>();
        allMods.addAll(vshByMod.keySet());
        allMods.addAll(fshByMod.keySet());
        List<RawHook> raw = new ArrayList<>(allMods.size());
        for (String mod : allMods) {
            raw.add(new RawHook(mod, vshByMod.get(mod), fshByMod.get(mod)));
        }

        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        List<String> modOrder = rt != null ? rt.mountedModIdsInOrder() : List.of();
        int maxBindings = maxGlobalBindingsForActiveDevice();
        Plan plan = buildPlan(raw, modOrder, maxBindings, defaultValidator(), TerrainShaderHooks::emitDiag);
        if (plan.isEmpty()) {
            RELOAD_PLAN.set(Plan.EMPTY);
            return;
        }

        // Pre-check vanilla core/terrain anchors so a resource-pack override of terrain.vsh cannot
        // leave terrain.fsh with unmatched extra varyings (regardless of loadShader iteration order).
        plan.vanillaVshCompatible = probeVanillaAnchor(rm, Ids.TERRAIN_VSH_LOC, true, false, false);
        plan.vanillaFshCompatible = probeVanillaAnchor(
            rm, Ids.TERRAIN_FSH_LOC, false, plan.hasUvHooks(), plan.hasPostFragmentHooks());
        if (!plan.vanillaVshCompatible) {
            emitDiag(new Diagnostic("TERRAIN_HOOK_FALLBACK", "marrow", "assets/minecraft/shaders/core/terrain.vsh",
                "custom core/terrain.vsh is missing decodeVertex anchor; skipping vanilla terrain hooks"));
        } else if (plan.hasFragmentHooks() && !plan.vanillaFshCompatible) {
            String missing = plan.hasUvHooks() && plan.hasPostFragmentHooks()
                ? "atlas-sample or ALPHA_CUTOUT"
                : (plan.hasUvHooks() ? "atlas-sample" : "ALPHA_CUTOUT");
            emitDiag(new Diagnostic("TERRAIN_HOOK_FALLBACK", "marrow", "assets/minecraft/shaders/core/terrain.fsh",
                "custom core/terrain.fsh is missing " + missing + " anchor; skipping vanilla fragment hooks"));
        }

        registerPlan(plan);
        RELOAD_PLAN.set(plan);
    }

    private static boolean probeVanillaAnchor(
        ResourceManager rm,
        Identifier loc,
        boolean isVertex,
        boolean requireUvAnchor,
        boolean requireFragAnchor
    ) {
        try {
            Optional<Resource> opt = rm.getResource(loc);
            if (opt.isEmpty()) return false;
            String src = normalizeLf(opt.get().readAllAsString());
            return isVertex
                ? hasVanillaVertexAnchors(src)
                : hasVanillaFragmentAnchors(src, requireUvAnchor, requireFragAnchor);
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    private static int maxGlobalBindingsForActiveDevice() {
        try {
            GpuDevice dev = RenderSystem.tryGetDevice();
            DeviceInfo info = dev != null ? dev.getDeviceInfo() : null;
            if (info != null && "Metal".equals(info.backendName())) {
                return MAX_METAL_GLOBAL_BINDINGS;
            }
        } catch (RuntimeException ignored) {
            // Fall through to default Vulkan budget.
        }
        return MAX_GLOBAL_BINDINGS;
    }

    private static void registerPlan(Plan plan) {
        PLANS_BY_GEN.put(plan.generation(), plan);
        hasAnyPendingOrActive = true;
        pruneOldPlans(plan.generation());
    }

    private static void pruneOldPlans(long keepNewest) {
        if (PLANS_BY_GEN.size() <= MAX_RETAINED_PLANS) {
            return;
        }
        long keepActive = activePlan.generation();
        long cutoff = keepNewest - MAX_RETAINED_PLANS;
        PLANS_BY_GEN.keySet().removeIf(g -> g != keepActive && g != keepNewest && g <= cutoff);
    }

    /**
     * Composes active terrain hooks into vanilla {@code core/terrain.{vsh,fsh}} after
     * {@link TerrainShaderAccel} has already run its own rewrite.
     */
    public static String transformVanillaShader(String source, Identifier location, ShaderType type) {
        if (!hasAnyPendingOrActive || source == null || location == null) {
            return source;
        }
        Plan plan = RELOAD_PLAN.get();
        if (plan == null || plan.isEmpty()) {
            return source;
        }
        if (type == ShaderType.VERTEX && Ids.TERRAIN_VSH_LOC.equals(location)) {
            plan.baseVsh = source;
            if (!plan.vanillaVshCompatible) {
                return source;
            }
            boolean emitFragVaryings = plan.hasFragmentHooks() && plan.vanillaFshCompatible;
            if (!plan.hasVertexHooks() && !emitFragVaryings) {
                return source;
            }
            return composeVanillaVertex(source, plan, emitFragVaryings);
        }
        if (type == ShaderType.FRAGMENT && Ids.TERRAIN_FSH_LOC.equals(location)) {
            plan.baseFsh = source;
            if (!plan.hasFragmentHooks() || !plan.vanillaVshCompatible || !plan.vanillaFshCompatible) {
                return source;
            }
            return composeVanillaFragment(source, plan);
        }
        return source;
    }

    /**
     * Called from {@link TerrainShaderAccel#onShaderConfigsApplied} right after
     * {@code RenderSystem.setCurrentPipelineCache} installs the reloaded {@code PipelineCache}.
     */
    public static void onShaderConfigsApplied(ShaderSource configs) {
        Plan next = Plan.EMPTY;
        if (configs != null && hasAnyPendingOrActive) {
            Plan fromSrc = lookupPlan(configs);
            if (fromSrc != null) {
                next = fromSrc;
            }
        }
        activePlan = next;
        hasAnyActiveBindings = !next.bindings().isEmpty();
        if (next.isEmpty()) {
            PLANS_BY_GEN.clear();
            hasAnyPendingOrActive = false;
        } else {
            pruneOldPlans(next.generation());
            // Ensure zeroed fallback resources exist outside any render pass when bindings are used.
            if (hasAnyActiveBindings) {
                Mc264Adapter ad = Mc264Adapter.activeAdapter();
                RenderpearlWorldBridge wb = ad != null ? ad.worldBridge() : null;
                GpuDevice dev = RenderSystem.tryGetDevice();
                if (wb != null && dev != null) {
                    wb.ensureTerrainDummies(dev, dev.createCommandEncoder(), next);
                }
            }
        }
    }

    /**
     * Hook called inside {@code PipelineBuilder.generateBackendCreateInfo} immediately after
     * {@code RenderPipeline.getBindGroupLayouts()}. Appends the custom terrain
     * {@link BindGroupLayout} only when {@code pipeline} uses {@code minecraft:core/terrain}
     * and the compiled {@link ShaderSource} carries a non-empty terrain-hook binding plan.
     */
    public static List<BindGroupLayout> extendBindGroupLayouts(
        List<BindGroupLayout> base,
        RenderPipeline pipeline,
        ShaderSource source
    ) {
        if (!hasAnyPendingOrActive || base == null || pipeline == null || source == null
            || source instanceof FallbackShaderSource || !isTerrainPipeline(pipeline)) {
            return base;
        }
        Plan plan = lookupPlan(source);
        if (plan == null || plan.bindGroupLayout() == null) {
            return base;
        }
        List<BindGroupLayout> out = new ArrayList<>(base.size() + 1);
        out.addAll(base);
        out.add(plan.bindGroupLayout());
        return out;
    }

    /**
     * Hook called right before {@code PipelineBuilder.compilePipeline} returns. If a composed
     * {@code core/terrain} pipeline variant failed compilation or {@code PipelineValidator}
     * ({@link CompiledRenderPipeline.Pending#NULL}), logs a clear diagnostic and retries once
     * with the unhooked base {@code core/terrain.{vsh,fsh}} (preserving {@link TerrainShaderAccel}).
     */
    public static CompiledRenderPipeline.Pending retryIfFailed(
        CompiledRenderPipeline.Pending pending,
        PipelineBuilder builder,
        RenderPipeline pipeline,
        RenderPassLayout.Subpass subpass,
        ShaderSource source
    ) {
        if (pending != CompiledRenderPipeline.Pending.NULL || !hasAnyPendingOrActive || builder == null) {
            return pending;
        }
        ShaderSource fallback = fallbackShaderSource(pipeline, source);
        if (fallback == null) {
            return pending;
        }
        return builder.compilePipeline(pipeline, subpass, fallback);
    }

    /**
     * Hook called at the start of {@code ChunkSectionsToRender.renderLayers} to bind active
     * custom terrain-pass UBOs and textures (with zeroed fallbacks for unbound/destroyed slots).
     */
    public static void bindForVanillaPass(RenderPass pass) {
        if (!hasAnyActiveBindings || pass == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        RenderpearlWorldBridge wb = ad != null ? ad.worldBridge() : null;
        if (wb != null) {
            wb.bindTerrainUniforms(pass, activePlan);
        }
    }

    /** Package-private test hook to install or clear a {@link Plan} without a full {@code ShaderManager} reload. */
    static void installPlanForTest(Plan plan) {
        if (plan == null || plan.isEmpty()) {
            activePlan = Plan.EMPTY;
            hasAnyActiveBindings = false;
            PLANS_BY_GEN.clear();
            hasAnyPendingOrActive = false;
            RELOAD_PLAN.remove();
            return;
        }
        registerPlan(plan);
        activePlan = plan;
        hasAnyActiveBindings = !plan.bindings().isEmpty();
    }

    static ShaderSource fallbackShaderSource(RenderPipeline pipeline, ShaderSource source) {
        if (pipeline == null || source == null || source instanceof FallbackShaderSource
            || !isTerrainPipeline(pipeline)) {
            return null;
        }
        Plan plan = lookupPlan(source);
        if (plan == null || plan.isEmpty() || (plan.baseVsh == null && plan.baseFsh == null)) {
            return null;
        }
        emitDiag(new Diagnostic(
            "TERRAIN_HOOK_FALLBACK",
            String.join(",", plan.modIds()),
            String.valueOf(pipeline.getLocation()),
            "composed terrain pipeline failed compilation/validation; falling back to unhooked core/terrain"
        ));
        return new FallbackShaderSource(source, plan.baseVsh, plan.baseFsh);
    }

    static boolean isTerrainPipeline(RenderPipeline pipeline) {
        Map<ShaderType, Identifier> shaders = pipeline.getShaders();
        if (shaders == null) return false;
        return Ids.TERRAIN_SHADER_ID.equals(shaders.get(ShaderType.VERTEX))
            || Ids.TERRAIN_SHADER_ID.equals(shaders.get(ShaderType.FRAGMENT));
    }

    private static Plan lookupPlan(ShaderSource source) {
        long gen = extractGeneration(source.getShader(Ids.TERRAIN_SHADER_ID, ShaderType.VERTEX));
        if (gen == 0L) {
            gen = extractGeneration(source.getShader(Ids.TERRAIN_SHADER_ID, ShaderType.FRAGMENT));
        }
        return gen == 0L ? null : PLANS_BY_GEN.get(gen);
    }

    /** Extracts the {@link #GEN_MARKER_PREFIX} generation from a composed shader source, or {@code 0}. */
    public static long extractGeneration(String source) {
        if (source == null) return 0L;
        int idx = source.lastIndexOf(GEN_MARKER_PREFIX);
        if (idx < 0) return 0L;
        int start = idx + GEN_MARKER_PREFIX.length();
        int end = start;
        while (end < source.length()) {
            char c = source.charAt(end);
            if (c < '0' || c > '9') break;
            end++;
        }
        if (end == start) return 0L;
        try {
            return Long.parseLong(source, start, end, 10);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /**
     * Orders, parses, isolates, assigns deterministic {@code set = 0} binding slots, and validates
     * {@code rawHooks}. Any failing or over-budget snippet is dropped with a {@link Diagnostic}
     * while all other valid snippets remain active.
     */
    public static Plan buildPlan(
        List<RawHook> rawHooks,
        List<String> modOrder,
        int maxGlobalBindings,
        SnippetValidator validator,
        Consumer<Diagnostic> diagSink
    ) {
        if (rawHooks == null || rawHooks.isEmpty()) {
            return Plan.EMPTY;
        }
        int budget = Math.max(0, Math.min(MAX_GLOBAL_BINDINGS, maxGlobalBindings));
        List<RawHook> ordered = sortHooks(rawHooks, modOrder);
        List<Diagnostic> diags = new ArrayList<>();
        Consumer<Diagnostic> report = d -> {
            diags.add(d);
            if (diagSink != null) diagSink.accept(d);
        };

        List<ResolvedSnippet> vertHooks = new ArrayList<>();
        List<ResolvedSnippet> fragHooks = new ArrayList<>();
        List<GlobalBinding> globalBindings = new ArrayList<>();
        Map<String, GlobalBinding> bindingByModSlot = new HashMap<>();
        int nextIdx = 0;

        for (RawHook hook : ordered) {
            String modId = hook.modId();
            if (modId.isEmpty() || "minecraft".equals(modId)) {
                continue;
            }
            if (hook.vertexSource() != null) {
                int idx = nextIdx++;
                tryAcceptSnippet(
                    idx, modId, ShaderType.VERTEX, hook.vertexSource(),
                    budget, validator, vertHooks, globalBindings, bindingByModSlot, report
                );
            }
            if (hook.fragmentSource() != null) {
                int idx = nextIdx++;
                tryAcceptSnippet(
                    idx, modId, ShaderType.FRAGMENT, hook.fragmentSource(),
                    budget, validator, fragHooks, globalBindings, bindingByModSlot, report
                );
            }
        }

        if (vertHooks.isEmpty() && fragHooks.isEmpty()) {
            return diags.isEmpty() ? Plan.EMPTY : new Plan(0L, List.of(), List.of(), List.of(), diags);
        }
        return new Plan(NEXT_GEN.getAndIncrement(), vertHooks, fragHooks, globalBindings, diags);
    }

    /** Sorts {@code rawHooks} by {@code modOrder} (topological pack order), then lexicographically. */
    public static List<RawHook> sortHooks(List<RawHook> rawHooks, List<String> modOrder) {
        Map<String, Integer> rank = new HashMap<>();
        if (modOrder != null) {
            for (int i = 0; i < modOrder.size(); i++) {
                String id = modOrder.get(i);
                if (id != null && !id.isEmpty()) {
                    rank.putIfAbsent(id, i);
                }
            }
        }
        List<RawHook> copy = new ArrayList<>(rawHooks);
        copy.sort(Comparator
            .<RawHook>comparingInt(h -> rank.getOrDefault(h.modId(), Integer.MAX_VALUE))
            .thenComparing(RawHook::modId));
        return copy;
    }

    private static void tryAcceptSnippet(
        int idx,
        String modId,
        ShaderType stage,
        String rawSource,
        int budget,
        SnippetValidator validator,
        List<ResolvedSnippet> accepted,
        List<GlobalBinding> globalBindings,
        Map<String, GlobalBinding> bindingByModSlot,
        Consumer<Diagnostic> report
    ) {
        String relPath = "assets/" + modId + "/" + (stage == ShaderType.VERTEX ? HOOK_VSH_PATH : HOOK_FSH_PATH);
        if (rawSource.length() > MAX_SNIPPET_CHARS) {
            report.accept(new Diagnostic("TERRAIN_HOOK_REJECTED", modId, relPath,
                "snippet exceeds " + MAX_SNIPPET_CHARS + " characters"));
            return;
        }
        ParsedSnippet parsed;
        try {
            parsed = parseSnippet(rawSource, stage);
        } catch (ShaderCompileException ex) {
            report.accept(new Diagnostic("TERRAIN_HOOK_REJECTED", modId, relPath, ex.getMessage()));
            return;
        }

        // Tentatively assign global binding slots (reusing slots already assigned to this mod's other stage).
        long modKey = Xxh64.hash(modId, 0L);
        int[] localToGlobal = { -1, -1, -1, -1 };
        List<GlobalBinding> added = new ArrayList<>();
        int nextGlobal = globalBindings.size();
        for (LocalBindingDecl decl : parsed.bindings) {
            String key = modId + "#" + decl.localSlot();
            GlobalBinding existing = bindingByModSlot.get(key);
            if (existing != null) {
                if (existing.kind() != decl.kind()) {
                    report.accept(new Diagnostic("TERRAIN_HOOK_REJECTED", modId, relPath,
                        "binding slot " + decl.localSlot() + " kind mismatch across vertex/fragment hooks"));
                    return;
                }
                localToGlobal[decl.localSlot()] = existing.globalSlot();
            } else {
                if (nextGlobal >= budget) {
                    report.accept(new Diagnostic("TERRAIN_HOOK_REJECTED", modId, relPath,
                        "exceeds global terrain binding budget (" + budget + " slots)"));
                    return;
                }
                int g = nextGlobal++;
                GlobalBinding gb = new GlobalBinding(g, modId, modKey, decl.localSlot(), decl.kind(), UNIFORM_PREFIX + g);
                added.add(gb);
                localToGlobal[decl.localSlot()] = g;
            }
        }

        String entryFn = parsed.hasEntryDef
            ? "marrow_th_" + idx + (stage == ShaderType.VERTEX ? "_vertex" : "_fragment")
            : null;
        String uvEntryFn = (stage == ShaderType.FRAGMENT && parsed.hasUvEntryDef)
            ? "marrow_th_" + idx + "_uv"
            : null;
        String vanillaGlsl = emitSnippet(parsed, idx, stage, localToGlobal, false);
        String bsGlsl = emitSnippet(parsed, idx, stage, localToGlobal, true);
        ResolvedSnippet candidate = new ResolvedSnippet(
            idx, modId, stage, entryFn, uvEntryFn, vanillaGlsl, bsGlsl,
            parsed.needsNormal, parsed.mayDiscard, parsed.bindings
        );

        if (validator != null) {
            List<ResolvedSnippet> trial = new ArrayList<>(accepted.size() + 1);
            trial.addAll(accepted);
            trial.add(candidate);
            try {
                validator.validate(relPath + " [glsl330]", stage, buildValidationHarness(stage, trial, false), false);
                validator.validate(relPath + " [glsl450]", stage, buildValidationHarness(stage, trial, true), true);
            } catch (ShaderCompileException | RuntimeException | LinkageError ex) {
                report.accept(new Diagnostic("TERRAIN_HOOK_REJECTED", modId, relPath,
                    "SPIR-V validation failed: " + ex.getMessage()));
                return;
            }
        }

        accepted.add(candidate);
        for (GlobalBinding gb : added) {
            globalBindings.add(gb);
            bindingByModSlot.put(gb.modId() + "#" + gb.localSlot(), gb);
        }
    }

    /** Builds a minimal standalone GLSL 330 or GLSL 450 harness for validating {@code snippets}. */
    public static String buildValidationHarness(ShaderType stage, List<ResolvedSnippet> snippets, boolean glsl450) {
        StringBuilder sb = new StringBuilder(1024);
        if (glsl450) {
            sb.append("#version 450\n");
        } else {
            sb.append("#version 330\n#extension GL_ARB_separate_shader_objects : require\n");
        }
        if (stage == ShaderType.VERTEX) {
            sb.append(GLSL_VERTEX_STRUCT);
            for (ResolvedSnippet s : snippets) {
                sb.append(glsl450 ? s.bloodstreamGlsl() : s.vanillaGlsl()).append('\n');
            }
            sb.append("void main() {\n");
            sb.append("    MarrowTerrainVertex v = MarrowTerrainVertex(vec3(0.0), vec3(0.0), ivec3(0), ivec3(0), vec3(0.0), vec2(0.0), vec2(0.0), vec4(1.0), vec3(0.0, 1.0, 0.0), 0u, 0u, 0, 0.0, false, false);\n");
            for (ResolvedSnippet s : snippets) {
                sb.append("    ").append(s.entryFn()).append("(v);\n");
            }
            sb.append("    gl_Position = vec4(v.localPos + v.normal * 0.001 + vec3(v.uv0, v.uv2.x) * 0.001, v.color.a);\n");
            sb.append("}\n");
        } else {
            boolean anyUv = false;
            boolean anyFrag = false;
            for (ResolvedSnippet s : snippets) {
                if (s.hasUvEntry()) anyUv = true;
                if (s.hasPrimaryEntry()) anyFrag = true;
            }
            sb.append("layout(location = 0) out vec4 marrowThHarnessOut;\n");
            if (anyUv) {
                sb.append(GLSL_UV_STRUCT);
            }
            sb.append(GLSL_FRAG_STRUCT);
            for (ResolvedSnippet s : snippets) {
                sb.append(glsl450 ? s.bloodstreamGlsl() : s.vanillaGlsl()).append('\n');
            }
            sb.append("void main() {\n");
            if (!anyUv) {
                sb.append("    MarrowTerrainFrag f = MarrowTerrainFrag(vec4(1.0), vec2(0.0), vec2(0.0), vec3(0.0), vec3(0.0), ivec3(0), ivec3(0), vec3(0.0, 1.0, 0.0), 0u, 0u, 0.0, false, false);\n");
                for (ResolvedSnippet s : snippets) {
                    sb.append("    ").append(s.entryFn()).append("(f);\n");
                }
                sb.append("    if (f.discardFrag) { discard; }\n");
                sb.append("    marrowThHarnessOut = f.color + vec4(f.normal * 0.001, 0.0);\n");
            } else {
                sb.append("    MarrowTerrainUv u = MarrowTerrainUv(vec2(0.25), vec4(0.0, 0.0, 1.0, 1.0), vec2(256.0), vec3(0.0), vec3(0.0), ivec3(0), 0u, 0u, 0.0, false);\n");
                for (ResolvedSnippet s : snippets) {
                    if (s.hasUvEntry()) {
                        sb.append("    ").append(s.uvEntryFn()).append("(u);\n");
                    }
                }
                if (anyFrag) {
                    sb.append("    MarrowTerrainFrag f = MarrowTerrainFrag(vec4(1.0), u.uv0, vec2(0.0), vec3(0.0), vec3(0.0), ivec3(0), ivec3(0), vec3(0.0, 1.0, 0.0), 0u, 0u, 0.0, false, false);\n");
                    for (ResolvedSnippet s : snippets) {
                        if (s.hasPrimaryEntry()) {
                            sb.append("    ").append(s.entryFn()).append("(f);\n");
                        }
                    }
                    sb.append("    if (f.discardFrag) { discard; }\n");
                    sb.append("    marrowThHarnessOut = f.color + vec4(f.normal * 0.001, 0.0) + vec4(u.uv0 * 0.001, 0.0, 0.0);\n");
                } else {
                    sb.append("    marrowThHarnessOut = vec4(u.uv0, 0.0, 1.0);\n");
                }
            }
            sb.append("}\n");
        }
        return sb.toString();
    }

    /** Returns the runtime {@code lwjgl-shaderc} validator (GLSL 330 auto-bind + GLSL 450 Vulkan 1.0 + SPV-val). */
    public static SnippetValidator defaultValidator() {
        return (label, stage, glsl, glsl450) -> {
            if (glsl450) {
                BloodstreamShaderc.compileSingle(label, stage, glsl, null, BloodstreamShaderc.TargetEnv.VULKAN_1_0);
            } else {
                compileGlsl330AutoBind(label, stage, glsl);
            }
        };
    }

    private static void compileGlsl330AutoBind(String label, ShaderType stage, String glsl)
        throws ShaderCompileException {
        long compiler = 0L;
        long opts = 0L;
        long result = 0L;
        ByteBuffer srcBuf = null;
        ByteBuffer fileBuf = null;
        ByteBuffer entryBuf = null;
        try {
            compiler = Shaderc.shaderc_compiler_initialize();
            opts = Shaderc.shaderc_compile_options_initialize();
            if (compiler == 0L || opts == 0L) {
                throw new ShaderCompileException("shaderc initialization returned NULL");
            }
            Shaderc.shaderc_compile_options_set_target_env(
                opts, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
            Shaderc.shaderc_compile_options_set_auto_bind_uniforms(opts, true);
            Shaderc.shaderc_compile_options_set_preserve_bindings(opts, false);
            Shaderc.shaderc_compile_options_set_optimization_level(opts, Shaderc.shaderc_optimization_level_zero);
            int kind = stage == ShaderType.FRAGMENT
                ? Shaderc.shaderc_glsl_fragment_shader
                : Shaderc.shaderc_glsl_vertex_shader;
            srcBuf = MemoryUtil.memUTF8(glsl, false);
            fileBuf = MemoryUtil.memUTF8(label, true);
            entryBuf = MemoryUtil.memUTF8("main", true);
            result = Shaderc.shaderc_compile_into_spv(compiler, srcBuf, kind, fileBuf, entryBuf, opts);
            if (result == 0L) {
                throw new ShaderCompileException("shaderc_compile_into_spv returned NULL");
            }
            if (Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success) {
                String msg = Shaderc.shaderc_result_get_error_message(result);
                throw new ShaderCompileException(msg != null ? msg.trim() : "unknown shaderc error");
            }
        } finally {
            if (result != 0L) Shaderc.shaderc_result_release(result);
            if (opts != 0L) Shaderc.shaderc_compile_options_release(opts);
            if (compiler != 0L) Shaderc.shaderc_compiler_release(compiler);
            if (entryBuf != null) MemoryUtil.memFree(entryBuf);
            if (fileBuf != null) MemoryUtil.memFree(fileBuf);
            if (srcBuf != null) MemoryUtil.memFree(srcBuf);
        }
    }

    // -------------------------------------------------------------------------
    // Vanilla core/terrain.{vsh,fsh} composition (runs AFTER TerrainShaderAccel)
    // -------------------------------------------------------------------------

    /** Returns {@code true} when {@code source} contains the required {@code core/terrain.vsh} anchors. */
    public static boolean hasVanillaVertexAnchors(String source) {
        if (source == null) return false;
        int mainIdx = source.indexOf(VANILLA_MAIN_ANCHOR);
        return mainIdx >= 0 && source.indexOf(VANILLA_VSH_DECODE_ANCHOR, mainIdx) >= 0;
    }

    /** Returns {@code true} when {@code source} contains the required post-sample {@code core/terrain.fsh} anchors. */
    public static boolean hasVanillaFragmentAnchors(String source) {
        return hasVanillaFragmentAnchors(source, false, true);
    }

    /**
     * Returns {@code true} when {@code source} contains the required {@code core/terrain.fsh}
     * anchors for the requested pre-sample UV and/or post-sample fragment hook stages.
     */
    public static boolean hasVanillaFragmentAnchors(String source, boolean requireUvAnchor, boolean requireFragAnchor) {
        if (source == null) return false;
        String norm = normalizeLf(source);
        int mainIdx = norm.indexOf(VANILLA_MAIN_ANCHOR);
        if (mainIdx < 0) return false;
        int searchFrom = mainIdx;
        if (requireUvAnchor) {
            int fastIdx = norm.indexOf(TerrainShaderAccel.FAST_FSH_SAMPLE, mainIdx);
            if (fastIdx >= 0) {
                searchFrom = fastIdx + TerrainShaderAccel.FAST_FSH_SAMPLE.length();
            } else {
                int stdIdx = norm.indexOf(TerrainShaderAccel.VANILLA_FSH_SAMPLE, mainIdx);
                if (stdIdx < 0) return false;
                searchFrom = stdIdx + TerrainShaderAccel.VANILLA_FSH_SAMPLE.length();
            }
        }
        if (requireFragAnchor && norm.indexOf(VANILLA_FSH_CUTOUT_ANCHOR, searchFrom) < 0) {
            return false;
        }
        return true;
    }

    /** Pure composition of {@code plan} into vanilla (or {@link TerrainShaderAccel}-rewritten) {@code core/terrain.vsh}. */
    public static String composeVanillaVertex(String source, Plan plan) {
        return composeVanillaVertex(source, plan, plan != null && plan.hasFragmentHooks());
    }

    /** Pure composition of {@code plan} into {@code core/terrain.vsh} with explicit fragment-varying emission. */
    public static String composeVanillaVertex(String source, Plan plan, boolean emitFragVaryings) {
        if (source == null || plan == null || (!plan.hasVertexHooks() && !emitFragVaryings)) {
            return source;
        }
        String norm = normalizeLf(source);
        int mainIdx = norm.indexOf(VANILLA_MAIN_ANCHOR);
        if (mainIdx < 0) return source;
        int decIdx = norm.indexOf(VANILLA_VSH_DECODE_ANCHOR, mainIdx);
        if (decIdx < 0) return source;

        boolean compact = norm.contains(TerrainShaderAccel.COMPACT_QUAD_MARKER);
        boolean emitUvBounds = emitFragVaryings && plan.hasUvHooks();
        StringBuilder decls = new StringBuilder(1024);
        if (emitFragVaryings) {
            decls.append(VANILLA_VSH_VARYINGS);
            if (emitUvBounds) {
                decls.append(VANILLA_VSH_UV_BOUNDS_VARYING);
            }
        }
        if (plan.needsNormal()) {
            decls.append(compact ? VANILLA_NORMAL_HELPER_COMPACT : VANILLA_NORMAL_HELPER_STD);
        }
        if (emitUvBounds) {
            decls.append(compact ? VANILLA_UV_BOUNDS_HELPER_COMPACT : VANILLA_UV_BOUNDS_HELPER_STD);
        }
        if (plan.hasVertexHooks()) {
            decls.append(GLSL_VERTEX_STRUCT);
            appendHookDecls(decls, plan.vertexHooks(), false);
            decls.append("void marrow_run_terrain_vertex(inout MarrowTerrainVertex v) {\n");
            for (ResolvedSnippet s : plan.vertexHooks()) {
                decls.append("    ").append(s.entryFn()).append("(v);\n");
            }
            decls.append("}\n\n");
        }

        StringBuilder body = new StringBuilder(512);
        body.append('\n');
        body.append("    int marrowThFaceOff = BufferStartOffsets.x + (gl_VertexIndex >> 2) * PER_FACE_INCREMENT;\n");
        body.append("    uvec4 marrowThPd1 = texelFetch(TerrainVertexBuffer, marrowThFaceOff);\n");
        body.append("    uvec4 marrowThPd2 = texelFetch(TerrainVertexBuffer, marrowThFaceOff + 1);\n");
        body.append("    vec3 marrowThBlkOff = unpackPosition(int(marrowThPd1.x));\n");
        if (plan.needsNormal()) {
            body.append("    vec3 marrowThNorm = marrowThComputeNormal(TerrainVertexBuffer, BufferStartOffsets, marrowThPd1, marrowThPd2);\n");
        } else {
            body.append("    vec3 marrowThNorm = vec3(0.0, 1.0, 0.0);\n");
        }
        if (plan.hasVertexHooks()) {
            body.append("    MarrowTerrainVertex marrowThV = MarrowTerrainVertex(\n");
            body.append("        marrowThBlkOff, vertexData.position, ChunkPosition, CameraBlockPos, CameraOffset,\n");
            body.append("        vertexData.UV0, vertexData.UV2, vertexData.color, marrowThNorm,\n");
            body.append("        marrowThPd2.z, marrowThPd2.w, gl_VertexIndex & 3, GameTime * 1200.0, false, false);\n");
            body.append("    marrow_run_terrain_vertex(marrowThV);\n");
            body.append("    vertexData.position = marrowThV.localPos;\n");
            body.append("    vertexData.UV0 = marrowThV.uv0;\n");
            body.append("    vertexData.UV2 = marrowThV.uv2;\n");
            body.append("    vertexData.color = marrowThV.color;\n");
            body.append("    marrowThNorm = marrowThV.normal;\n");
        }
        if (emitFragVaryings) {
            body.append("    marrowThLocalPos = vertexData.position;\n");
            body.append("    marrowThBlockOff = marrowThBlkOff;\n");
            body.append("    marrowThChunkPos = ChunkPosition;\n");
            body.append("    marrowThUv2 = vertexData.UV2;\n");
            body.append("    marrowThNormal = marrowThNorm;\n");
            body.append("    marrowThMeta = marrowThPd2.zw;\n");
            if (emitUvBounds) {
                body.append("    marrowThUvBounds = marrowThComputeUvBounds(TerrainVertexBuffer, BufferStartOffsets, marrowThPd1, marrowThPd2);\n");
            }
        }

        int afterDec = decIdx + VANILLA_VSH_DECODE_ANCHOR.length();
        StringBuilder out = new StringBuilder(norm.length() + decls.length() + body.length() + 64);
        out.append(norm, 0, mainIdx);
        out.append(decls);
        out.append(norm, mainIdx, afterDec);
        out.append(body);
        out.append(norm, afterDec, norm.length());
        out.append('\n').append(GEN_MARKER_PREFIX).append(plan.generation()).append('\n');
        return out.toString();
    }

    /** Pure composition of {@code plan} into vanilla (or {@link TerrainShaderAccel}-rewritten) {@code core/terrain.fsh}. */
    public static String composeVanillaFragment(String source, Plan plan) {
        if (source == null || plan == null || !plan.hasFragmentHooks()) {
            return source;
        }
        String norm = normalizeLf(source);
        int mainIdx = norm.indexOf(VANILLA_MAIN_ANCHOR);
        if (mainIdx < 0) return source;

        boolean hasUv = plan.hasUvHooks();
        boolean hasFrag = plan.hasPostFragmentHooks();
        int sampleIdx = -1;
        int sampleEnd = -1;
        boolean isFastSample = false;
        if (hasUv) {
            // Check FAST_FSH_SAMPLE first because its #else branch contains VANILLA_FSH_SAMPLE.
            int fastIdx = norm.indexOf(TerrainShaderAccel.FAST_FSH_SAMPLE, mainIdx);
            if (fastIdx >= 0) {
                sampleIdx = fastIdx;
                sampleEnd = fastIdx + TerrainShaderAccel.FAST_FSH_SAMPLE.length();
                isFastSample = true;
            } else {
                int stdIdx = norm.indexOf(TerrainShaderAccel.VANILLA_FSH_SAMPLE, mainIdx);
                if (stdIdx < 0) return source;
                sampleIdx = stdIdx;
                sampleEnd = stdIdx + TerrainShaderAccel.VANILLA_FSH_SAMPLE.length();
            }
        }
        int cutIdx = -1;
        if (hasFrag) {
            cutIdx = norm.indexOf(VANILLA_FSH_CUTOUT_ANCHOR, hasUv ? sampleEnd : mainIdx);
            if (cutIdx < 0) return source;
        }

        StringBuilder decls = new StringBuilder(1024);
        decls.append(VANILLA_FSH_VARYINGS);
        if (hasUv) {
            decls.append(VANILLA_FSH_UV_BOUNDS_VARYING);
            decls.append(GLSL_UV_STRUCT);
        }
        decls.append(GLSL_FRAG_STRUCT);
        if (hasUv) {
            decls.append(GLSL_CLAMP_UV_HELPER);
            decls.append(VANILLA_UV_SAMPLE_HELPERS_STD);
            if (isFastSample) {
                decls.append(VANILLA_UV_SAMPLE_HELPERS_FAST);
            }
        }
        appendHookDecls(decls, plan.fragmentHooks(), false);
        if (hasUv) {
            appendRunUvFn(decls, plan.uvHooks());
        }
        if (hasFrag) {
            decls.append("void marrow_run_terrain_fragment(inout MarrowTerrainFrag f) {\n");
            for (ResolvedSnippet s : plan.fragmentHooks()) {
                if (s.hasPrimaryEntry()) {
                    decls.append("    ").append(s.entryFn()).append("(f);\n");
                }
            }
            decls.append("}\n\n");
        }

        StringBuilder uvBody = null;
        if (hasUv) {
            uvBody = new StringBuilder(1024);
            uvBody.append("vec2 marrowThDu = dFdx(texCoord0);\n");
            uvBody.append("    vec2 marrowThDv = dFdy(texCoord0);\n");
            uvBody.append("    vec2 marrowThAtlasSize = max(vec2(textureSize(Sampler0, 0)), vec2(1.0));\n");
            uvBody.append("    #ifdef ALPHA_CUTOUT\n");
            uvBody.append("    bool marrowThIsCutout = true;\n");
            uvBody.append("    #else\n");
            uvBody.append("    bool marrowThIsCutout = false;\n");
            uvBody.append("    #endif\n");
            uvBody.append("    MarrowTerrainUv marrowThU = MarrowTerrainUv(\n");
            uvBody.append("        texCoord0, marrowThUvBounds, marrowThAtlasSize, marrowThLocalPos, marrowThBlockOff,\n");
            uvBody.append("        marrowThChunkPos, marrowThMeta.x, marrowThMeta.y, GameTime * 1200.0, marrowThIsCutout);\n");
            uvBody.append("    marrow_run_terrain_uv(marrowThU);\n");
            uvBody.append("    vec2 marrowThUv = marrowThClampUv(marrowThU.uv0, texCoord0, marrowThUvBounds, marrowThAtlasSize);\n");
            if (isFastSample) {
                uvBody.append("    #ifdef MARROW_FAST_TEXTURE_SAMPLING\n");
                uvBody.append("    vec2 marrowTexSize = vec2(TextureSize);\n");
                uvBody.append("    vec2 marrowPixelSize = 1.0f / marrowTexSize;\n");
                uvBody.append("    vec4 color = (UseRgss == 1 ? marrowThSampleRGSSFast(Sampler0, marrowThUv, marrowTexSize, marrowPixelSize, marrowThDu, marrowThDv) : marrowThSampleNearestFast(Sampler0, marrowThUv, marrowTexSize, marrowPixelSize, marrowThDu, marrowThDv)) * vertexColor;\n");
                uvBody.append("    #else\n");
                uvBody.append("    vec4 color = (UseRgss == 1 ? marrowThSampleRGSSStd(Sampler0, marrowThUv, 1.0f / vec2(TextureSize), marrowThDu, marrowThDv) : marrowThSampleNearestStd(Sampler0, marrowThUv, 1.0f / vec2(TextureSize), marrowThDu, marrowThDv)) * vertexColor;\n");
                uvBody.append("    #endif");
            } else {
                uvBody.append("    vec4 color = (UseRgss == 1 ? marrowThSampleRGSSStd(Sampler0, marrowThUv, 1.0f / vec2(TextureSize), marrowThDu, marrowThDv) : marrowThSampleNearestStd(Sampler0, marrowThUv, 1.0f / vec2(TextureSize), marrowThDu, marrowThDv)) * vertexColor;");
            }
        }

        StringBuilder body = null;
        if (hasFrag) {
            body = new StringBuilder(512);
            if (!hasUv) {
                body.append("    #ifdef ALPHA_CUTOUT\n");
                body.append("    bool marrowThIsCutout = true;\n");
                body.append("    #else\n");
                body.append("    bool marrowThIsCutout = false;\n");
                body.append("    #endif\n");
            }
            String uvExpr = hasUv ? "marrowThUv" : "texCoord0";
            body.append("    MarrowTerrainFrag marrowThF = MarrowTerrainFrag(\n");
            body.append("        color, ").append(uvExpr).append(", marrowThUv2, marrowThLocalPos, marrowThBlockOff,\n");
            body.append("        marrowThChunkPos, CameraBlockPos, marrowThNormal, marrowThMeta.x, marrowThMeta.y,\n");
            body.append("        GameTime * 1200.0, marrowThIsCutout, false);\n");
            body.append("    marrow_run_terrain_fragment(marrowThF);\n");
            body.append("    color = marrowThF.color;\n");
            if (plan.fragMayDiscard()) {
                body.append("    if (marrowThF.discardFrag) {\n        discard;\n    }\n");
            }
        }

        int extraLen = decls.length() + (uvBody != null ? uvBody.length() : 0) + (body != null ? body.length() : 0) + 96;
        StringBuilder out = new StringBuilder(norm.length() + extraLen);
        out.append(norm, 0, mainIdx);
        out.append(decls);
        int cursor = mainIdx;
        if (uvBody != null) {
            out.append(norm, cursor, sampleIdx);
            out.append(uvBody);
            cursor = sampleEnd;
        }
        if (body != null) {
            out.append(norm, cursor, cutIdx);
            out.append(body);
            cursor = cutIdx;
        }
        out.append(norm, cursor, norm.length());
        if (plan.fragMayDiscard()) {
            out.append('\n').append(NO_EARLY_Z_MARKER);
        }
        out.append('\n').append(GEN_MARKER_PREFIX).append(plan.generation()).append('\n');
        return out.toString();
    }

    // -------------------------------------------------------------------------
    // Bloodstream v2 terrain GLSL 450 composition (lazy on reload when active)
    // -------------------------------------------------------------------------

    /** Loads the 8 bundled Bloodstream v2 terrain GLSL sources from {@link #BS_SHADER_RESOURCE_ROOT}. */
    public static Map<String, String> loadBundledBloodstreamSources() throws IOException {
        Map<String, String> cached = cachedBsSources;
        if (cached != null) {
            return cached;
        }
        String[] names = {
            "bs_common.glsl",
            "bs_terrain.glsl",
            "terrain_gbuf.vert",
            "terrain_gbuf_solid.frag",
            "terrain_gbuf_cutout.frag",
            "shadow_terrain.vert",
            "shadow_terrain_solid.vert",
            "shadow_cutout.frag"
        };
        Map<String, String> map = new HashMap<>(names.length * 2);
        for (String name : names) {
            String res = BS_SHADER_RESOURCE_ROOT + name;
            try (InputStream in = TerrainShaderHooks.class.getResourceAsStream(res)) {
                if (in == null) {
                    throw new IOException("Missing bundled Bloodstream shader resource: " + res);
                }
                map.put(name, normalizeLf(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            }
        }
        Map<String, String> immutable = Map.copyOf(map);
        cachedBsSources = immutable;
        return immutable;
    }

    /** Inlines {@code bs_common.glsl} and {@code bs_terrain.glsl} into a Bloodstream terrain shader. */
    public static String inlineBloodstreamIncludes(String source, Map<String, String> sources)
        throws ShaderCompileException {
        String common = sources.get("bs_common.glsl");
        String terrain = sources.get("bs_terrain.glsl");
        if (source == null || common == null || terrain == null) {
            throw new ShaderCompileException("Missing Bloodstream base shader or include");
        }
        String out = normalizeLf(source);
        out = out.replace("#include \"bs_common.glsl\"", normalizeLf(common));
        out = out.replace("#include \"bs_terrain.glsl\"", normalizeLf(terrain));
        return out;
    }

    /** Composes {@code plan} into Bloodstream v2's {@code terrain_gbuf.vert} (with includes inlined). */
    public static String composeBloodstreamGbufVertex(Map<String, String> sources, Plan plan)
        throws ShaderCompileException {
        String base = inlineBloodstreamIncludes(sources.get("terrain_gbuf.vert"), sources);
        if (plan == null || plan.isEmpty()) return base;
        String anchor = "    vec3 worldRel = tv.localPos + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;\n"
            + "    worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));\n\n"
            + "    float vanillaAo = bsUnbakeCardinalAo(tv.brightness, tv.geoNormal, matId);";
        int mainIdx = base.lastIndexOf(VANILLA_MAIN_ANCHOR);
        int aIdx = mainIdx >= 0 ? base.indexOf(anchor, mainIdx) : -1;
        if (mainIdx < 0 || aIdx < 0) {
            throw new ShaderCompileException("Missing composition anchor in Bloodstream terrain_gbuf.vert");
        }
        StringBuilder decls = new StringBuilder(1024);
        if (plan.hasFragmentHooks()) {
            decls.append(BS_VSH_VARYINGS);
        }
        if (plan.hasVertexHooks()) {
            decls.append(GLSL_VERTEX_STRUCT);
            appendHookDecls(decls, plan.vertexHooks(), true);
            decls.append("void marrow_run_terrain_vertex(inout MarrowTerrainVertex v) {\n");
            for (ResolvedSnippet s : plan.vertexHooks()) {
                decls.append("    ").append(s.entryFn()).append("(v);\n");
            }
            decls.append("}\n\n");
        }
        StringBuilder repl = new StringBuilder(512);
        repl.append("    uvec4 marrowThPd2 = texelFetch(u1, BufferStartOffsets.x + (gl_VertexIndex >> 2) * BS_PER_FACE_INCREMENT + 1);\n");
        repl.append("    float vanillaAo = bsUnbakeCardinalAo(tv.brightness, tv.geoNormal, matId);\n");
        repl.append("    vec3 marrowThLocal = tv.localPos;\n");
        repl.append("    bool marrowThReplaceWave = false;\n");
        if (plan.hasVertexHooks()) {
            repl.append("    MarrowTerrainVertex marrowThV = MarrowTerrainVertex(\n");
            repl.append("        tv.blockBase, tv.localPos, ChunkPosition, bs.camBlockPos.xyz, bs.camOffset.xyz,\n");
            repl.append("        tv.uv, tv.light * (240.0 / 255.0), vec4(tv.tint, 1.0), tv.geoNormal,\n");
            repl.append("        marrowThPd2.z, marrowThPd2.w, gl_VertexIndex & 3, bsTime(), false, false);\n");
            repl.append("    marrow_run_terrain_vertex(marrowThV);\n");
            repl.append("    marrowThLocal = marrowThV.localPos;\n");
            repl.append("    marrowThReplaceWave = marrowThV.replaceWave;\n");
            repl.append("    tv.uv = marrowThV.uv0;\n");
            repl.append("    tv.light = clamp(marrowThV.uv2 * (255.0 / 240.0), vec2(0.0), vec2(1.0));\n");
            repl.append("    tv.tint = marrowThV.color.rgb;\n");
            repl.append("    tv.geoNormal = safeNormalize(marrowThV.normal, tv.geoNormal);\n");
        }
        repl.append("    vec3 worldRel = marrowThLocal + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;\n");
        repl.append("    if (!marrowThReplaceWave) {\n");
        repl.append("        worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));\n");
        repl.append("    }\n");
        if (plan.hasFragmentHooks()) {
            repl.append("    marrowThLocalPos = marrowThLocal;\n");
            repl.append("    marrowThBlockOff = tv.blockBase;\n");
            repl.append("    marrowThChunkPos = ChunkPosition;\n");
            repl.append("    marrowThMeta = marrowThPd2.zw;\n");
        }
        return base.substring(0, mainIdx) + decls + base.substring(mainIdx, aIdx)
            + repl + base.substring(aIdx + anchor.length());
    }

    /** Composes {@code plan} into Bloodstream v2's {@code terrain_gbuf_solid.frag} or {@code terrain_gbuf_cutout.frag}. */
    public static String composeBloodstreamGbufFragment(Map<String, String> sources, Plan plan, boolean isCutout)
        throws ShaderCompileException {
        String file = isCutout ? "terrain_gbuf_cutout.frag" : "terrain_gbuf_solid.frag";
        String base = inlineBloodstreamIncludes(sources.get(file), sources);
        if (plan == null || !plan.hasFragmentHooks()) return base;
        if (!isCutout && plan.fragMayDiscard()) {
            base = base.replace("layout(early_fragment_tests) in;\n", "");
        }
        String anchor = isCutout
            ? "    vec4 tex = bsSampleAtlasCrisp(u3, vUv, px);\n"
                + "    if (tex.a < 0.5) {\n"
                + "        discard;\n"
                + "    }\n"
                + "    bsEncodeTerrainGbuf(\n"
                + "        u3, tex, vUv, px, vTintAo, vLight, vWorldRel,\n"
                + "        vGeoNormal, vTangent, vUvBounds, vMatData,\n"
                + "        true, gl_FrontFacing,\n"
                + "        outGbuf0, outGbuf1, outGbuf2, outGbuf3\n"
                + "    );"
            : "    vec4 tex = bsSampleAtlasCrisp(u3, vUv, px);\n"
                + "    bsEncodeTerrainGbuf(\n"
                + "        u3, tex, vUv, px, vTintAo, vLight, vWorldRel,\n"
                + "        vGeoNormal, vTangent, vUvBounds, vMatData,\n"
                + "        false, true,\n"
                + "        outGbuf0, outGbuf1, outGbuf2, outGbuf3\n"
                + "    );";
        int mainIdx = base.lastIndexOf(VANILLA_MAIN_ANCHOR);
        int aIdx = mainIdx >= 0 ? base.indexOf(anchor, mainIdx) : -1;
        if (mainIdx < 0 || aIdx < 0) {
            throw new ShaderCompileException("Missing composition anchor in Bloodstream " + file);
        }
        boolean hasUv = plan.hasUvHooks();
        boolean hasFrag = plan.hasPostFragmentHooks();
        StringBuilder decls = new StringBuilder(1024);
        decls.append(BS_FSH_VARYINGS);
        if (hasUv) {
            decls.append(GLSL_UV_STRUCT);
        }
        decls.append(GLSL_FRAG_STRUCT);
        if (hasUv) {
            decls.append(GLSL_CLAMP_UV_HELPER);
            decls.append(BS_UV_SAMPLE_HELPER);
        }
        appendHookDecls(decls, plan.fragmentHooks(), true);
        if (hasUv) {
            appendRunUvFn(decls, plan.uvHooks());
        }
        if (hasFrag) {
            decls.append("void marrow_run_terrain_fragment(inout MarrowTerrainFrag f) {\n");
            for (ResolvedSnippet s : plan.fragmentHooks()) {
                if (s.hasPrimaryEntry()) {
                    decls.append("    ").append(s.entryFn()).append("(f);\n");
                }
            }
            decls.append("}\n\n");
        }

        String uvExpr = hasUv ? "marrowThUv" : "vUv";
        StringBuilder repl = new StringBuilder(512);
        if (hasUv) {
            repl.append("    vec2 marrowThDu = dFdx(vUv);\n");
            repl.append("    vec2 marrowThDv = dFdy(vUv);\n");
            repl.append("    vec2 marrowThAtlasSize = max(vec2(textureSize(u3, 0)), vec2(1.0));\n");
            repl.append("    MarrowTerrainUv marrowThU = MarrowTerrainUv(\n");
            repl.append("        vUv, vUvBounds, marrowThAtlasSize, marrowThLocalPos, marrowThBlockOff,\n");
            repl.append("        marrowThChunkPos, marrowThMeta.x, marrowThMeta.y, bsTime(), ")
                .append(isCutout ? "true" : "false").append(");\n");
            repl.append("    marrow_run_terrain_uv(marrowThU);\n");
            repl.append("    vec2 marrowThUv = marrowThClampUv(marrowThU.uv0, vUv, vUvBounds, marrowThAtlasSize);\n");
            repl.append("    vec4 tex = marrowThSampleAtlasCrisp(u3, marrowThUv, px, marrowThDu, marrowThDv);\n");
        } else {
            repl.append("    vec4 tex = bsSampleAtlasCrisp(u3, vUv, px);\n");
        }
        if (hasFrag) {
            repl.append("    MarrowTerrainFrag marrowThF = MarrowTerrainFrag(\n");
            repl.append("        vec4(tex.rgb * vTintAo.rgb, tex.a), ").append(uvExpr).append(", vLight * (240.0 / 255.0),\n");
            repl.append("        marrowThLocalPos, marrowThBlockOff, marrowThChunkPos, bs.camBlockPos.xyz,\n");
            repl.append("        vGeoNormal, marrowThMeta.x, marrowThMeta.y, bsTime(), ")
                .append(isCutout ? "true" : "false").append(", false);\n");
            repl.append("    marrow_run_terrain_fragment(marrowThF);\n");
            if (isCutout) {
                repl.append("    if (marrowThF.discardFrag || marrowThF.color.a < 0.5) {\n        discard;\n    }\n");
            } else if (plan.fragMayDiscard()) {
                repl.append("    if (marrowThF.discardFrag) {\n        discard;\n    }\n");
            }
            repl.append("    vec2 marrowThLight = clamp(marrowThF.uv2 * (255.0 / 240.0), vec2(0.0), vec2(1.0));\n");
            repl.append("    bsEncodeTerrainGbuf(\n");
            repl.append("        u3, marrowThF.color, ").append(uvExpr).append(", px, vec4(1.0, 1.0, 1.0, vTintAo.a), marrowThLight, vWorldRel,\n");
            repl.append("        marrowThF.normal, vTangent, vUvBounds, vMatData,\n");
            repl.append(isCutout ? "        true, gl_FrontFacing,\n" : "        false, true,\n");
            repl.append("        outGbuf0, outGbuf1, outGbuf2, outGbuf3\n");
            repl.append("    );");
        } else {
            if (isCutout) {
                repl.append("    if (tex.a < 0.5) {\n        discard;\n    }\n");
            }
            repl.append("    bsEncodeTerrainGbuf(\n");
            repl.append("        u3, tex, ").append(uvExpr).append(", px, vTintAo, vLight, vWorldRel,\n");
            repl.append("        vGeoNormal, vTangent, vUvBounds, vMatData,\n");
            repl.append(isCutout ? "        true, gl_FrontFacing,\n" : "        false, true,\n");
            repl.append("        outGbuf0, outGbuf1, outGbuf2, outGbuf3\n");
            repl.append("    );");
        }
        return base.substring(0, mainIdx) + decls + base.substring(mainIdx, aIdx)
            + repl + base.substring(aIdx + anchor.length());
    }

    /** Composes {@code plan} into Bloodstream v2's {@code shadow_terrain.vert} (cutout shadows). */
    public static String composeBloodstreamShadowCutoutVertex(Map<String, String> sources, Plan plan)
        throws ShaderCompileException {
        String base = inlineBloodstreamIncludes(sources.get("shadow_terrain.vert"), sources);
        if (plan == null || (!plan.hasVertexHooks() && !plan.hasUvHooks())) return base;
        String anchor = "    vec3 worldRel = tv.localPos + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;\n"
            + "    worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));";
        int mainIdx = base.lastIndexOf(VANILLA_MAIN_ANCHOR);
        int aIdx = mainIdx >= 0 ? base.indexOf(anchor, mainIdx) : -1;
        if (mainIdx < 0 || aIdx < 0) {
            throw new ShaderCompileException("Missing composition anchor in Bloodstream shadow_terrain.vert");
        }
        boolean hasVert = plan.hasVertexHooks();
        boolean hasUv = plan.hasUvHooks();
        StringBuilder decls = new StringBuilder(1024);
        if (hasUv) {
            decls.append(BS_SHADOW_VSH_VARYINGS);
        }
        if (hasVert) {
            decls.append(GLSL_VERTEX_STRUCT);
            appendHookDecls(decls, plan.vertexHooks(), true);
            decls.append("void marrow_run_terrain_vertex(inout MarrowTerrainVertex v) {\n");
            for (ResolvedSnippet s : plan.vertexHooks()) {
                decls.append("    ").append(s.entryFn()).append("(v);\n");
            }
            decls.append("}\n\n");
        }

        String repl;
        if (!hasUv) {
            repl = """
                    uvec4 marrowThPd2 = texelFetch(u1, BufferStartOffsets.x + (gl_VertexIndex >> 2) * BS_PER_FACE_INCREMENT + 1);
                    MarrowTerrainVertex marrowThV = MarrowTerrainVertex(
                        tv.blockBase, tv.localPos, ChunkPosition, bs.camBlockPos.xyz, bs.camOffset.xyz,
                        tv.uv, tv.light * (240.0 / 255.0), vec4(tv.tint, 1.0), tv.geoNormal,
                        marrowThPd2.z, marrowThPd2.w, gl_VertexIndex & 3, bsTime(), true, false);
                    marrow_run_terrain_vertex(marrowThV);
                    tv.uv = marrowThV.uv0;
                    tv.tint = marrowThV.color.rgb;
                    tv.geoNormal = safeNormalize(marrowThV.normal, tv.geoNormal);
                    vec3 worldRel = marrowThV.localPos + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;
                    if (!marrowThV.replaceWave) {
                        worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));
                    }""";
        } else {
            StringBuilder rb = new StringBuilder(512);
            rb.append("    uvec4 marrowThPd2 = texelFetch(u1, BufferStartOffsets.x + (gl_VertexIndex >> 2) * BS_PER_FACE_INCREMENT + 1);\n");
            rb.append("    vec3 marrowThLocal = tv.localPos;\n");
            rb.append("    bool marrowThReplaceWave = false;\n");
            if (hasVert) {
                rb.append("    MarrowTerrainVertex marrowThV = MarrowTerrainVertex(\n");
                rb.append("        tv.blockBase, tv.localPos, ChunkPosition, bs.camBlockPos.xyz, bs.camOffset.xyz,\n");
                rb.append("        tv.uv, tv.light * (240.0 / 255.0), vec4(tv.tint, 1.0), tv.geoNormal,\n");
                rb.append("        marrowThPd2.z, marrowThPd2.w, gl_VertexIndex & 3, bsTime(), true, false);\n");
                rb.append("    marrow_run_terrain_vertex(marrowThV);\n");
                rb.append("    marrowThLocal = marrowThV.localPos;\n");
                rb.append("    marrowThReplaceWave = marrowThV.replaceWave;\n");
                rb.append("    tv.uv = marrowThV.uv0;\n");
                rb.append("    tv.tint = marrowThV.color.rgb;\n");
                rb.append("    tv.geoNormal = safeNormalize(marrowThV.normal, tv.geoNormal);\n");
            }
            rb.append("    vec3 worldRel = marrowThLocal + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;\n");
            rb.append("    if (!marrowThReplaceWave) {\n");
            rb.append("        worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));\n");
            rb.append("    }\n");
            rb.append("    marrowThLocalPos = marrowThLocal;\n");
            rb.append("    marrowThBlockOff = tv.blockBase;\n");
            rb.append("    marrowThChunkPos = ChunkPosition;\n");
            rb.append("    marrowThMeta = marrowThPd2.zw;\n");
            rb.append("    marrowThUvBounds = vec4(tv.uvMin, tv.uvMax);");
            repl = rb.toString();
        }
        return base.substring(0, mainIdx) + decls + base.substring(mainIdx, aIdx)
            + repl + base.substring(aIdx + anchor.length());
    }

    /** Composes {@code plan}'s UV hooks into Bloodstream v2's {@code shadow_cutout.frag} (cutout shadows). */
    public static String composeBloodstreamShadowCutoutFragment(Map<String, String> sources, Plan plan)
        throws ShaderCompileException {
        String raw = sources.get("shadow_cutout.frag");
        String common = sources.get("bs_common.glsl");
        if (raw == null || common == null) {
            throw new ShaderCompileException("Missing Bloodstream shadow_cutout.frag or bs_common.glsl");
        }
        String base = normalizeLf(raw);
        if (plan == null || !plan.hasUvHooks()) return base;

        String verAnchor = "#version 450\n";
        String anchor = "    if (texture(u3, vUv).a < 0.5) {\n        discard;\n    }";
        int verIdx = base.indexOf(verAnchor);
        int mainIdx = base.lastIndexOf(VANILLA_MAIN_ANCHOR);
        int aIdx = mainIdx >= 0 ? base.indexOf(anchor, mainIdx) : -1;
        if (verIdx < 0 || mainIdx < 0 || aIdx < 0) {
            throw new ShaderCompileException("Missing composition anchor in Bloodstream shadow_cutout.frag");
        }
        int afterVer = verIdx + verAnchor.length();

        StringBuilder decls = new StringBuilder(1024);
        decls.append(BS_SHADOW_FSH_VARYINGS);
        decls.append(GLSL_UV_STRUCT);
        // Include MarrowTerrainFrag so combined UV+fragment snippets compile cleanly (only _uv is called).
        decls.append(GLSL_FRAG_STRUCT);
        decls.append(GLSL_CLAMP_UV_HELPER);
        appendHookDecls(decls, plan.uvHooks(), true);
        appendRunUvFn(decls, plan.uvHooks());

        String repl = """
                vec2 marrowThDu = dFdx(vUv);
                vec2 marrowThDv = dFdy(vUv);
                vec2 marrowThAtlasSize = max(vec2(textureSize(u3, 0)), vec2(1.0));
                MarrowTerrainUv marrowThU = MarrowTerrainUv(
                    vUv, marrowThUvBounds, marrowThAtlasSize, marrowThLocalPos, marrowThBlockOff,
                    marrowThChunkPos, marrowThMeta.x, marrowThMeta.y, bsTime(), true);
                marrow_run_terrain_uv(marrowThU);
                vec2 marrowThUv = marrowThClampUv(marrowThU.uv0, vUv, marrowThUvBounds, marrowThAtlasSize);
                if (textureGrad(u3, marrowThUv, marrowThDu, marrowThDv).a < 0.5) {
                    discard;
                }""";
        return base.substring(0, afterVer)
            + "#define BS_FRAGMENT_STAGE\n"
            + normalizeLf(common) + "\n"
            + base.substring(afterVer, mainIdx)
            + decls
            + base.substring(mainIdx, aIdx)
            + repl
            + base.substring(aIdx + anchor.length());
    }

    /** Composes {@code plan} into Bloodstream v2's {@code shadow_terrain_solid.vert} (solid shadows). */
    public static String composeBloodstreamShadowSolidVertex(Map<String, String> sources, Plan plan)
        throws ShaderCompileException {
        String base = inlineBloodstreamIncludes(sources.get("shadow_terrain_solid.vert"), sources);
        if (plan == null || !plan.hasVertexHooks()) return base;
        String anchor = "    vec3 localPos = bsDecodeTerrainPosOnly(u1, BufferStartOffsets, gl_VertexIndex);";
        int mainIdx = base.lastIndexOf(VANILLA_MAIN_ANCHOR);
        int aIdx = mainIdx >= 0 ? base.indexOf(anchor, mainIdx) : -1;
        if (mainIdx < 0 || aIdx < 0) {
            throw new ShaderCompileException("Missing composition anchor in Bloodstream shadow_terrain_solid.vert");
        }
        StringBuilder decls = new StringBuilder(1024);
        decls.append(GLSL_VERTEX_STRUCT);
        appendHookDecls(decls, plan.vertexHooks(), true);
        decls.append("void marrow_run_terrain_vertex(inout MarrowTerrainVertex v) {\n");
        for (ResolvedSnippet s : plan.vertexHooks()) {
            decls.append("    ").append(s.entryFn()).append("(v);\n");
        }
        decls.append("}\n\n");

        String repl = """
                BsTerrainVertex marrowThTv = bsDecodeTerrainFull(u1, BufferStartOffsets, gl_VertexIndex);
                uvec4 marrowThPd2 = texelFetch(u1, BufferStartOffsets.x + (gl_VertexIndex >> 2) * BS_PER_FACE_INCREMENT + 1);
                MarrowTerrainVertex marrowThV = MarrowTerrainVertex(
                    marrowThTv.blockBase, marrowThTv.localPos, ChunkPosition, bs.camBlockPos.xyz, bs.camOffset.xyz,
                    marrowThTv.uv, marrowThTv.light * (240.0 / 255.0), vec4(marrowThTv.tint, 1.0), marrowThTv.geoNormal,
                    marrowThPd2.z, marrowThPd2.w, gl_VertexIndex & 3, bsTime(), true, false);
                marrow_run_terrain_vertex(marrowThV);
                vec3 localPos = marrowThV.localPos;""";
        return base.substring(0, mainIdx) + decls + base.substring(mainIdx, aIdx)
            + repl + base.substring(aIdx + anchor.length());
    }

    /**
     * Lazily compiles Bloodstream v2 terrain SPIR-V overrides using bundled GLSL sources and
     * {@link BloodstreamShaderc}, dropping only failing snippets before falling back to empty.
     */
    public static BloodstreamCompiled compileBloodstreamShaders(Plan plan, Path cacheDir) {
        if (plan == null || plan.isEmpty()) {
            return new BloodstreamCompiled(Plan.EMPTY, null, null, null, null, null, null, List.of());
        }
        Map<String, String> sources;
        try {
            sources = loadBundledBloodstreamSources();
        } catch (IOException ex) {
            Diagnostic d = new Diagnostic("BS_TERRAIN_HOOK_FALLBACK", "marrow", BS_SHADER_RESOURCE_ROOT,
                "failed to load bundled Bloodstream terrain shaders: " + ex.getMessage());
            return new BloodstreamCompiled(Plan.EMPTY, null, null, null, null, null, null, List.of(d));
        }
        Glsl450Compiler compiler = (label, stage, glsl) ->
            BloodstreamShaderc.compileSingle(label, stage, glsl, cacheDir, BloodstreamShaderc.TargetEnv.VULKAN_1_0);
        return compileBloodstreamShaders(plan, sources, compiler);
    }

    /**
     * Compiles Bloodstream v2 terrain SPIR-V overrides using explicit {@code sources} and
     * {@code compiler}. If the full plan fails, isolates and drops only the failing snippet(s).
     */
    public static BloodstreamCompiled compileBloodstreamShaders(
        Plan plan,
        Map<String, String> sources,
        Glsl450Compiler compiler
    ) {
        if (plan == null || plan.isEmpty()) {
            return new BloodstreamCompiled(Plan.EMPTY, null, null, null, null, null, null, List.of());
        }
        List<Diagnostic> diags = new ArrayList<>();
        try {
            return compileBloodstreamExact(plan, sources, compiler, diags);
        } catch (ShaderCompileException | RuntimeException | LinkageError firstErr) {
            // Isolate failing snippets incrementally in topological order.
            List<ResolvedSnippet> keptVert = new ArrayList<>();
            for (ResolvedSnippet s : plan.vertexHooks()) {
                List<ResolvedSnippet> trialV = new ArrayList<>(keptVert);
                trialV.add(s);
                Plan trial = plan.subset(trialV, List.of());
                try {
                    compileBloodstreamExact(trial, sources, compiler, List.of());
                    keptVert.add(s);
                } catch (ShaderCompileException | RuntimeException | LinkageError ex) {
                    diags.add(new Diagnostic("BS_TERRAIN_HOOK_REJECTED", s.modId(),
                        "assets/" + s.modId() + "/" + HOOK_VSH_PATH,
                        "failed Bloodstream v2 compile: " + ex.getMessage()));
                }
            }
            List<ResolvedSnippet> keptFrag = new ArrayList<>();
            for (ResolvedSnippet s : plan.fragmentHooks()) {
                List<ResolvedSnippet> trialF = new ArrayList<>(keptFrag);
                trialF.add(s);
                Plan trial = plan.subset(keptVert, trialF);
                try {
                    compileBloodstreamExact(trial, sources, compiler, List.of());
                    keptFrag.add(s);
                } catch (ShaderCompileException | RuntimeException | LinkageError ex) {
                    diags.add(new Diagnostic("BS_TERRAIN_HOOK_REJECTED", s.modId(),
                        "assets/" + s.modId() + "/" + HOOK_FSH_PATH,
                        "failed Bloodstream v2 compile: " + ex.getMessage()));
                }
            }
            Plan eff = plan.subset(keptVert, keptFrag);
            if (eff.isEmpty()) {
                if (diags.isEmpty()) {
                    diags.add(new Diagnostic("BS_TERRAIN_HOOK_FALLBACK", String.join(",", plan.modIds()), "",
                        firstErr.getMessage()));
                }
                return new BloodstreamCompiled(Plan.EMPTY, null, null, null, null, null, null, diags);
            }
            try {
                return compileBloodstreamExact(eff, sources, compiler, diags);
            } catch (ShaderCompileException | RuntimeException | LinkageError ex) {
                diags.add(new Diagnostic("BS_TERRAIN_HOOK_FALLBACK", String.join(",", eff.modIds()), "",
                    ex.getMessage()));
                return new BloodstreamCompiled(Plan.EMPTY, null, null, null, null, null, null, diags);
            }
        }
    }

    private static BloodstreamCompiled compileBloodstreamExact(
        Plan plan,
        Map<String, String> sources,
        Glsl450Compiler compiler,
        List<Diagnostic> diags
    ) throws ShaderCompileException {
        byte[] gbufVert = compiler.compile(
            "bs:terrain_gbuf_hooked.vert", ShaderType.VERTEX, composeBloodstreamGbufVertex(sources, plan));
        byte[] gbufSolidFrag = null;
        byte[] gbufCutoutFrag = null;
        if (plan.hasFragmentHooks()) {
            gbufSolidFrag = compiler.compile(
                "bs:terrain_gbuf_solid_hooked.frag", ShaderType.FRAGMENT,
                composeBloodstreamGbufFragment(sources, plan, false));
            gbufCutoutFrag = compiler.compile(
                "bs:terrain_gbuf_cutout_hooked.frag", ShaderType.FRAGMENT,
                composeBloodstreamGbufFragment(sources, plan, true));
        }
        byte[] shadowSolidVert = null;
        byte[] shadowCutoutVert = null;
        byte[] shadowCutoutFrag = null;
        if (plan.hasVertexHooks()) {
            shadowSolidVert = compiler.compile(
                "bs:shadow_terrain_solid_hooked.vert", ShaderType.VERTEX,
                composeBloodstreamShadowSolidVertex(sources, plan));
        }
        if (plan.hasVertexHooks() || plan.hasUvHooks()) {
            shadowCutoutVert = compiler.compile(
                "bs:shadow_terrain_hooked.vert", ShaderType.VERTEX,
                composeBloodstreamShadowCutoutVertex(sources, plan));
        }
        if (plan.hasUvHooks()) {
            shadowCutoutFrag = compiler.compile(
                "bs:shadow_cutout_hooked.frag", ShaderType.FRAGMENT,
                composeBloodstreamShadowCutoutFragment(sources, plan));
        }
        return new BloodstreamCompiled(plan, gbufVert, gbufSolidFrag, gbufCutoutFrag,
            shadowSolidVert, shadowCutoutVert, shadowCutoutFrag, diags);
    }

    private static void appendHookDecls(StringBuilder sb, List<ResolvedSnippet> hooks, boolean bloodstream) {
        for (ResolvedSnippet s : hooks) {
            sb.append("// --- marrow terrain hook: ").append(s.modId()).append(" ---\n");
            sb.append(bloodstream ? s.bloodstreamGlsl() : s.vanillaGlsl()).append('\n');
        }
    }

    private static void appendRunUvFn(StringBuilder sb, List<ResolvedSnippet> uvHooks) {
        sb.append("void marrow_run_terrain_uv(inout MarrowTerrainUv u) {\n");
        if (uvHooks.size() == 1) {
            sb.append("    ").append(uvHooks.get(0).uvEntryFn()).append("(u);\n");
        } else {
            // Restore read-only fields between composed hooks so only uv0 propagates.
            sb.append("    MarrowTerrainUv marrowThBase = u;\n");
            for (int i = 0; i < uvHooks.size(); i++) {
                if (i > 0) {
                    sb.append("    vec2 marrowThNextUv").append(i).append(" = u.uv0;\n");
                    sb.append("    u = marrowThBase;\n");
                    sb.append("    u.uv0 = marrowThNextUv").append(i).append(";\n");
                }
                sb.append("    ").append(uvHooks.get(i).uvEntryFn()).append("(u);\n");
            }
        }
        sb.append("}\n\n");
    }

    private static void emitDiag(Diagnostic d) {
        String msg = d.format();
        System.err.println("[Marrow WARN] " + d.code() + ": " + msg);
        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        if (rt != null) {
            rt.diagnostics().warn(d.code(), msg);
        }
    }

    private static String normalizeLf(String s) {
        return s.indexOf('\r') >= 0 ? s.replace("\r\n", "\n").replace('\r', '\n') : s;
    }

    // -------------------------------------------------------------------------
    // Lexical GLSL snippet parser, validator, and symbol-isolation rewriter
    // -------------------------------------------------------------------------

    private enum TokKind { IDENT, NUMBER, PUNCT, PP, BIND_DIR, WS }

    private record Tok(TokKind kind, String text, int line, int bindSlot, int bindKind) {
        Tok(TokKind kind, String text, int line) {
            this(kind, text, line, -1, BIND_NONE);
        }
    }

    /** Token-index replacement span for a {@code // @marrow bind} header/declaration. */
    private record BindSpan(int startTok, int endTokExclusive, int localSlot, int kind, String origName) {}

    private record IntRange(int start, int end) {}

    private static final class ParsedSnippet {
        final List<Tok> tokens;
        final List<LocalBindingDecl> bindings;
        final List<BindSpan> bindSpans;
        final List<IntRange> fieldBlocks;
        final Set<String> structNames;
        final Set<String> topSymbols;
        final Set<String> samplerNames;
        final Map<String, Integer> samplerSlotByName;
        final LinkedHashSet<String> definedMacros;
        final boolean hasEntryDef;
        final boolean hasUvEntryDef;
        final boolean needsNormal;
        final boolean mayDiscard;

        ParsedSnippet(
            List<Tok> tokens,
            List<LocalBindingDecl> bindings,
            List<BindSpan> bindSpans,
            List<IntRange> fieldBlocks,
            Set<String> structNames,
            Set<String> topSymbols,
            Set<String> samplerNames,
            Map<String, Integer> samplerSlotByName,
            LinkedHashSet<String> definedMacros,
            boolean hasEntryDef,
            boolean hasUvEntryDef,
            boolean needsNormal,
            boolean mayDiscard
        ) {
            this.tokens = tokens;
            this.bindings = bindings;
            this.bindSpans = bindSpans;
            this.fieldBlocks = fieldBlocks;
            this.structNames = structNames;
            this.topSymbols = topSymbols;
            this.samplerNames = samplerNames;
            this.samplerSlotByName = samplerSlotByName;
            this.definedMacros = definedMacros;
            this.hasEntryDef = hasEntryDef;
            this.hasUvEntryDef = hasUvEntryDef;
            this.needsNormal = needsNormal;
            this.mayDiscard = mayDiscard;
        }
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }

    private static boolean isReservedIdent(String name) {
        return "main".equals(name)
            || name.startsWith("gl_")
            || name.startsWith("marrow_")
            || name.startsWith("marrowTh")
            || name.startsWith("MarrowTerrain")
            || GLSL_KEYWORDS.contains(name);
    }

    private static boolean isReservedMacro(String name) {
        return RESERVED_MACROS.contains(name)
            || name.startsWith("gl_")
            || name.startsWith("GL_")
            || name.startsWith("marrow_")
            || name.startsWith("marrowTh")
            || name.startsWith("MarrowTerrain")
            || name.startsWith("MARROW_")
            || name.startsWith("BS_")
            || name.startsWith("RENDERPEARL_");
    }

    private static List<Tok> tokenize(String raw) throws ShaderCompileException {
        String s = normalizeLf(raw);
        List<Tok> out = new ArrayList<>();
        int n = s.length();
        int i = 0;
        int line = 1;
        boolean atLineStart = true;

        while (i < n) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\f' || c == '\n') {
                int start = i;
                int startLine = line;
                while (i < n) {
                    char wc = s.charAt(i);
                    if (wc == '\n') {
                        line++;
                        atLineStart = true;
                        i++;
                    } else if (wc == ' ' || wc == '\t' || wc == '\f') {
                        i++;
                    } else {
                        break;
                    }
                }
                out.add(new Tok(TokKind.WS, s.substring(start, i), startLine));
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                int startLine = line;
                int nl = s.indexOf('\n', i + 2);
                int end = nl >= 0 ? nl : n;
                String body = s.substring(i + 2, end).trim();
                if (body.startsWith("@marrow")) {
                    out.add(parseBindDirective(body, startLine));
                } else {
                    out.add(new Tok(TokKind.WS, " ", startLine));
                }
                i = end;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int startLine = line;
                int close = s.indexOf("*/", i + 2);
                if (close < 0) {
                    throw new ShaderCompileException("line " + startLine + ": unterminated block comment");
                }
                StringBuilder ws = new StringBuilder(" ");
                for (int k = i + 2; k < close; k++) {
                    if (s.charAt(k) == '\n') {
                        line++;
                        ws.append('\n');
                        atLineStart = true;
                    }
                }
                out.add(new Tok(TokKind.WS, ws.toString(), startLine));
                i = close + 2;
                continue;
            }
            if (c == '#' && atLineStart) {
                int startLine = line;
                int nl = s.indexOf('\n', i);
                int end = nl >= 0 ? nl : n;
                String pp = s.substring(i, end);
                if (pp.stripTrailing().endsWith("\\")) {
                    throw new ShaderCompileException("line " + startLine + ": line-continuation in preprocessor directive is not supported");
                }
                // Strip trailing // comment on preprocessor line.
                int sl = pp.indexOf("//");
                if (sl >= 0) {
                    pp = pp.substring(0, sl);
                }
                if (pp.contains("/*")) {
                    throw new ShaderCompileException("line " + startLine + ": block comment inside preprocessor directive is not supported");
                }
                out.add(new Tok(TokKind.PP, pp.stripTrailing(), startLine));
                i = end;
                atLineStart = false;
                continue;
            }
            atLineStart = false;
            if (isIdentStart(c)) {
                int start = i++;
                while (i < n && isIdentPart(s.charAt(i))) i++;
                out.add(new Tok(TokKind.IDENT, s.substring(start, i), line));
                continue;
            }
            if ((c >= '0' && c <= '9') || (c == '.' && i + 1 < n && s.charAt(i + 1) >= '0' && s.charAt(i + 1) <= '9')) {
                int start = i++;
                while (i < n) {
                    char nc = s.charAt(i);
                    if ((nc == 'e' || nc == 'E') && i + 1 < n && (s.charAt(i + 1) == '+' || s.charAt(i + 1) == '-')) {
                        i += 2;
                    } else if (isIdentPart(nc) || nc == '.') {
                        i++;
                    } else {
                        break;
                    }
                }
                out.add(new Tok(TokKind.NUMBER, s.substring(start, i), line));
                continue;
            }
            out.add(new Tok(TokKind.PUNCT, String.valueOf(c), line));
            i++;
        }
        return out;
    }

    private static Tok parseBindDirective(String body, int line) throws ShaderCompileException {
        String[] parts = body.split("\\s+");
        if (parts.length != 4 || !"@marrow".equals(parts[0]) || !"bind".equals(parts[1])) {
            throw new ShaderCompileException("line " + line
                + ": invalid directive '" + body + "' (expected '// @marrow bind <0..3> ubo|sampler2D')");
        }
        int slot;
        try {
            slot = Integer.parseInt(parts[2]);
        } catch (NumberFormatException ex) {
            throw new ShaderCompileException("line " + line + ": invalid binding slot '" + parts[2] + "'");
        }
        if (slot < 0 || slot >= MAX_LOCAL_BINDINGS) {
            throw new ShaderCompileException("line " + line
                + ": binding slot " + slot + " out of range 0.." + (MAX_LOCAL_BINDINGS - 1));
        }
        int kind;
        if ("ubo".equals(parts[3])) {
            kind = BIND_UBO;
        } else if ("sampler2D".equals(parts[3])) {
            kind = BIND_TEXTURE;
        } else {
            throw new ShaderCompileException("line " + line
                + ": unsupported binding kind '" + parts[3] + "' (expected ubo or sampler2D)");
        }
        return new Tok(TokKind.BIND_DIR, body, line, slot, kind);
    }

    private static int nextSig(List<Tok> toks, int from) {
        int i = from;
        while (i < toks.size() && toks.get(i).kind == TokKind.WS) i++;
        return i;
    }

    private static int findMatching(List<Tok> toks, int openIdx, String open, String close)
        throws ShaderCompileException {
        int depth = 0;
        for (int i = openIdx; i < toks.size(); i++) {
            Tok t = toks.get(i);
            if (t.kind == TokKind.PUNCT) {
                if (open.equals(t.text)) depth++;
                else if (close.equals(t.text)) {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        throw new ShaderCompileException("line " + toks.get(openIdx).line + ": unmatched '" + open + "'");
    }

    private static void expectText(List<Tok> toks, int idx, String want, int dirLine, String ctx)
        throws ShaderCompileException {
        if (idx >= toks.size() || !want.equals(toks.get(idx).text)) {
            String got = idx < toks.size() ? "'" + toks.get(idx).text + "'" : "EOF";
            throw new ShaderCompileException("line " + dirLine + ": expected '" + want + "' in " + ctx + ", got " + got);
        }
    }

    private static String expectIdent(List<Tok> toks, int idx, int dirLine, String ctx)
        throws ShaderCompileException {
        if (idx >= toks.size() || toks.get(idx).kind != TokKind.IDENT) {
            String got = idx < toks.size() ? "'" + toks.get(idx).text + "'" : "EOF";
            throw new ShaderCompileException("line " + dirLine + ": expected identifier in " + ctx + ", got " + got);
        }
        String name = toks.get(idx).text;
        if (isReservedIdent(name)) {
            throw new ShaderCompileException("line " + toks.get(idx).line + ": reserved identifier '" + name + "' in " + ctx);
        }
        return name;
    }

    private static ParsedSnippet parseSnippet(String raw, ShaderType stage) throws ShaderCompileException {
        List<Tok> toks = tokenize(raw);
        String requiredEntry = stage == ShaderType.VERTEX ? VERTEX_ENTRY : FRAGMENT_ENTRY;
        String otherEntry = stage == ShaderType.VERTEX ? FRAGMENT_ENTRY : VERTEX_ENTRY;

        // First scan: validate preprocessor directives, forbidden tokens, and balance.
        LinkedHashSet<String> definedMacros = new LinkedHashSet<>();
        int ppDepth = 0;
        int braceBal = 0;
        int parenBal = 0;
        boolean needsNormal = false;
        boolean mayDiscard = false;
        for (Tok t : toks) {
            if (t.kind == TokKind.PP) {
                ppDepth = checkPreprocessor(t, ppDepth, definedMacros);
            } else if (t.kind == TokKind.IDENT) {
                if (FORBIDDEN_ANYWHERE.contains(t.text)) {
                    throw new ShaderCompileException("line " + t.line + ": forbidden token '" + t.text + "' in terrain hook");
                }
                if ("discard".equals(t.text)) {
                    if (stage == ShaderType.VERTEX) {
                        throw new ShaderCompileException("line " + t.line + ": 'discard' is not allowed in vertex hook");
                    }
                    mayDiscard = true;
                } else if ("discardFrag".equals(t.text) && stage == ShaderType.FRAGMENT) {
                    mayDiscard = true;
                } else if ("normal".equals(t.text)) {
                    needsNormal = true;
                }
            } else if (t.kind == TokKind.PUNCT) {
                if ("{".equals(t.text)) braceBal++;
                else if ("}".equals(t.text)) {
                    braceBal--;
                    if (braceBal < 0) throw new ShaderCompileException("line " + t.line + ": unmatched '}'");
                } else if ("(".equals(t.text)) parenBal++;
                else if (")".equals(t.text)) {
                    parenBal--;
                    if (parenBal < 0) throw new ShaderCompileException("line " + t.line + ": unmatched ')'");
                }
            }
        }
        if (ppDepth != 0) {
            throw new ShaderCompileException("unterminated #if/#ifdef/#ifndef block in terrain hook");
        }
        if (braceBal != 0) {
            throw new ShaderCompileException("unbalanced '{' / '}' in terrain hook");
        }
        if (parenBal != 0) {
            throw new ShaderCompileException("unbalanced '(' / ')' in terrain hook");
        }

        // Second scan: walk top-level declarations to collect bindings, structs, functions, and globals.
        List<LocalBindingDecl> bindings = new ArrayList<>();
        boolean[] seenSlot = new boolean[MAX_LOCAL_BINDINGS];
        List<BindSpan> bindSpans = new ArrayList<>();
        List<IntRange> fieldBlocks = new ArrayList<>();
        Set<String> structNames = new HashSet<>();
        Set<String> topSymbols = new HashSet<>();
        Set<String> samplerNames = new HashSet<>();
        Map<String, Integer> samplerSlotByName = new HashMap<>();
        boolean hasEntryDef = false;
        boolean hasUvEntryDef = false;
        int curPpDepth = 0;

        int i = 0;
        int n = toks.size();
        while (i < n) {
            Tok t = toks.get(i);
            if (t.kind == TokKind.WS) {
                i++;
                continue;
            }
            if (t.kind == TokKind.PP) {
                String dir = ppDirectiveName(t.text);
                if ("if".equals(dir) || "ifdef".equals(dir) || "ifndef".equals(dir)) curPpDepth++;
                else if ("endif".equals(dir)) curPpDepth--;
                i++;
                continue;
            }
            if (t.kind == TokKind.BIND_DIR) {
                if (curPpDepth > 0) {
                    throw new ShaderCompileException("line " + t.line + ": '@marrow bind' cannot be inside #if/#ifdef");
                }
                if (seenSlot[t.bindSlot]) {
                    throw new ShaderCompileException("line " + t.line + ": duplicate '@marrow bind' for slot " + t.bindSlot);
                }
                seenSlot[t.bindSlot] = true;
                if (t.bindKind == BIND_TEXTURE) {
                    int k = nextSig(toks, i + 1);
                    expectText(toks, k, "uniform", t.line, "sampler2D binding");
                    k = nextSig(toks, k + 1);
                    if (k < n && toks.get(k).kind == TokKind.IDENT && PRECISION_QUALS.contains(toks.get(k).text)) {
                        k = nextSig(toks, k + 1);
                    }
                    expectText(toks, k, "sampler2D", t.line, "sampler2D binding");
                    k = nextSig(toks, k + 1);
                    String sName = expectIdent(toks, k, t.line, "sampler2D binding");
                    int semi = nextSig(toks, k + 1);
                    expectText(toks, semi, ";", t.line, "sampler2D binding (arrays are not supported)");
                    bindings.add(new LocalBindingDecl(t.bindSlot, BIND_TEXTURE, sName, ""));
                    bindSpans.add(new BindSpan(i, semi + 1, t.bindSlot, BIND_TEXTURE, sName));
                    samplerNames.add(sName);
                    samplerSlotByName.put(sName, t.bindSlot);
                    i = semi + 1;
                } else {
                    int k = nextSig(toks, i + 1);
                    expectText(toks, k, "layout", t.line, "ubo binding");
                    k = nextSig(toks, k + 1);
                    expectText(toks, k, "(", t.line, "ubo binding");
                    k = nextSig(toks, k + 1);
                    expectText(toks, k, "std140", t.line, "ubo binding (only layout(std140) is allowed)");
                    k = nextSig(toks, k + 1);
                    expectText(toks, k, ")", t.line, "ubo binding");
                    k = nextSig(toks, k + 1);
                    expectText(toks, k, "uniform", t.line, "ubo binding");
                    k = nextSig(toks, k + 1);
                    String blockName = expectIdent(toks, k, t.line, "ubo block name");
                    int openB = nextSig(toks, k + 1);
                    expectText(toks, openB, "{", t.line, "ubo binding");
                    int closeB = findMatching(toks, openB, "{", "}");
                    if (nextSig(toks, openB + 1) >= closeB) {
                        throw new ShaderCompileException("line " + t.line + ": empty UBO block '" + blockName + "'");
                    }
                    int instIdx = nextSig(toks, closeB + 1);
                    if (instIdx < n && ";".equals(toks.get(instIdx).text)) {
                        throw new ShaderCompileException("line " + t.line
                            + ": UBO binding at slot " + t.bindSlot + " must declare an instance name (e.g. '} params;')");
                    }
                    String instName = expectIdent(toks, instIdx, t.line, "ubo instance name");
                    int semi = nextSig(toks, instIdx + 1);
                    expectText(toks, semi, ";", t.line, "ubo binding (arrays are not supported)");
                    bindings.add(new LocalBindingDecl(t.bindSlot, BIND_UBO, blockName, instName));
                    bindSpans.add(new BindSpan(i, openB, t.bindSlot, BIND_UBO, blockName));
                    fieldBlocks.add(new IntRange(openB, closeB));
                    topSymbols.add(instName);
                    i = semi + 1;
                }
                continue;
            }
            if (t.kind == TokKind.PUNCT && ";".equals(t.text)) {
                i++;
                continue;
            }
            if (t.kind == TokKind.IDENT && FORBIDDEN_TOP_LEVEL.contains(t.text)) {
                String hint = "uniform".equals(t.text) || "layout".equals(t.text)
                    ? " (pair custom bindings with '// @marrow bind <0..3> ubo|sampler2D')"
                    : "";
                throw new ShaderCompileException("line " + t.line
                    + ": forbidden top-level qualifier '" + t.text + "'" + hint);
            }
            if (t.kind == TokKind.IDENT && "precision".equals(t.text)) {
                int k = i + 1;
                while (k < n && !";".equals(toks.get(k).text)) k++;
                i = k + 1;
                continue;
            }
            if (t.kind == TokKind.IDENT && "struct".equals(t.text)) {
                int nameIdx = nextSig(toks, i + 1);
                String sName = expectIdent(toks, nameIdx, t.line, "struct declaration");
                int openB = nextSig(toks, nameIdx + 1);
                if (openB < n && "{".equals(toks.get(openB).text)) {
                    int closeB = findMatching(toks, openB, "{", "}");
                    structNames.add(sName);
                    topSymbols.add(sName);
                    fieldBlocks.add(new IntRange(openB, closeB));
                    i = collectDeclaratorsUntilSemi(toks, closeB + 1, topSymbols);
                    continue;
                }
            }
            // Function or global/const variable declaration.
            int k = i;
            while (k < n && toks.get(k).kind == TokKind.IDENT
                && ("const".equals(toks.get(k).text) || "precise".equals(toks.get(k).text)
                    || PRECISION_QUALS.contains(toks.get(k).text))) {
                k = nextSig(toks, k + 1);
            }
            if (k >= n || toks.get(k).kind != TokKind.IDENT) {
                throw new ShaderCompileException("line " + t.line + ": unexpected top-level token '" + t.text + "'");
            }
            if (FORBIDDEN_TOP_LEVEL.contains(toks.get(k).text)) {
                throw new ShaderCompileException("line " + toks.get(k).line
                    + ": forbidden top-level qualifier '" + toks.get(k).text + "'");
            }
            // Skip type token and optional array suffix (e.g. float[4]).
            k = nextSig(toks, k + 1);
            while (k < n && "[".equals(toks.get(k).text)) {
                k = nextSig(toks, findMatching(toks, k, "[", "]") + 1);
            }
            if (k >= n || toks.get(k).kind != TokKind.IDENT) {
                throw new ShaderCompileException("line " + t.line + ": malformed top-level declaration");
            }
            String declName = toks.get(k).text;
            int afterName = nextSig(toks, k + 1);
            if (afterName < n && "(".equals(toks.get(afterName).text)) {
                int closeP = findMatching(toks, afterName, "(", ")");
                int afterP = nextSig(toks, closeP + 1);
                if (otherEntry.equals(declName) || (stage == ShaderType.VERTEX && UV_ENTRY.equals(declName))) {
                    throw new ShaderCompileException("line " + toks.get(k).line
                        + ": '" + declName + "' belongs in the other shader stage");
                }
                if (requiredEntry.equals(declName)) {
                    if (afterP < n && "{".equals(toks.get(afterP).text)) {
                        hasEntryDef = true;
                    }
                } else if (stage == ShaderType.FRAGMENT && UV_ENTRY.equals(declName)) {
                    if (afterP < n && "{".equals(toks.get(afterP).text)) {
                        hasUvEntryDef = true;
                    }
                } else {
                    if (isReservedIdent(declName)) {
                        throw new ShaderCompileException("line " + toks.get(k).line
                            + ": reserved function name '" + declName + "'");
                    }
                    topSymbols.add(declName);
                }
                if (afterP < n && "{".equals(toks.get(afterP).text)) {
                    int closeB = findMatching(toks, afterP, "{", "}");
                    for (int bi = afterP + 1; bi < closeB; bi++) {
                        if (toks.get(bi).kind == TokKind.BIND_DIR) {
                            throw new ShaderCompileException("line " + toks.get(bi).line
                                + ": '@marrow bind' must be at top level");
                        }
                    }
                    i = closeB + 1;
                } else if (afterP < n && ";".equals(toks.get(afterP).text)) {
                    i = afterP + 1;
                } else {
                    throw new ShaderCompileException("line " + toks.get(k).line
                        + ": expected '{' or ';' after function '" + declName + "'");
                }
            } else {
                i = collectDeclaratorsUntilSemi(toks, k, topSymbols);
            }
        }

        if (stage == ShaderType.VERTEX) {
            if (!hasEntryDef) {
                throw new ShaderCompileException("missing required entry function 'void " + VERTEX_ENTRY + "(...)'");
            }
        } else if (!hasEntryDef && !hasUvEntryDef) {
            throw new ShaderCompileException("missing required entry function 'void " + FRAGMENT_ENTRY
                + "(...)' or 'void " + UV_ENTRY + "(...)'");
        }
        return new ParsedSnippet(
            toks, bindings, bindSpans, fieldBlocks, structNames, topSymbols,
            samplerNames, samplerSlotByName, definedMacros, hasEntryDef, hasUvEntryDef,
            needsNormal, mayDiscard
        );
    }

    private static int collectDeclaratorsUntilSemi(List<Tok> toks, int start, Set<String> topSymbols)
        throws ShaderCompileException {
        int n = toks.size();
        int k = nextSig(toks, start);
        boolean expectName = true;
        int depth = 0;
        while (k < n) {
            Tok t = toks.get(k);
            if (t.kind == TokKind.WS) {
                k++;
                continue;
            }
            if (depth == 0 && ";".equals(t.text)) {
                return k + 1;
            }
            if (depth == 0 && ",".equals(t.text)) {
                expectName = true;
                k++;
                continue;
            }
            if (expectName && depth == 0) {
                if (t.kind != TokKind.IDENT) {
                    throw new ShaderCompileException("line " + t.line + ": expected variable name, got '" + t.text + "'");
                }
                if (isReservedIdent(t.text)) {
                    throw new ShaderCompileException("line " + t.line + ": reserved variable name '" + t.text + "'");
                }
                topSymbols.add(t.text);
                expectName = false;
                k++;
                continue;
            }
            if (t.kind == TokKind.PUNCT) {
                if ("(".equals(t.text) || "[".equals(t.text) || "{".equals(t.text)) depth++;
                else if (")".equals(t.text) || "]".equals(t.text) || "}".equals(t.text)) depth--;
            }
            k++;
        }
        throw new ShaderCompileException("missing ';' at end of top-level declaration");
    }

    private static String ppDirectiveName(String pp) {
        int i = 1;
        while (i < pp.length() && (pp.charAt(i) == ' ' || pp.charAt(i) == '\t')) i++;
        int start = i;
        while (i < pp.length() && isIdentPart(pp.charAt(i))) i++;
        return pp.substring(start, i);
    }

    private static int checkPreprocessor(Tok t, int ppDepth, LinkedHashSet<String> definedMacros)
        throws ShaderCompileException {
        String pp = t.text;
        String dir = ppDirectiveName(pp);
        if ("version".equals(dir) || "extension".equals(dir) || "include".equals(dir)
            || "pragma".equals(dir) || "line".equals(dir)) {
            throw new ShaderCompileException("line " + t.line + ": '#" + dir + "' is not allowed in terrain hooks");
        }
        if ("define".equals(dir) || "undef".equals(dir)) {
            int i = pp.indexOf(dir, 1) + dir.length();
            while (i < pp.length() && (pp.charAt(i) == ' ' || pp.charAt(i) == '\t')) i++;
            int start = i;
            while (i < pp.length() && isIdentPart(pp.charAt(i))) i++;
            String name = pp.substring(start, i);
            if (name.isEmpty()) {
                throw new ShaderCompileException("line " + t.line + ": malformed '#" + dir + "'");
            }
            if ("define".equals(dir)) {
                if (isReservedMacro(name)) {
                    throw new ShaderCompileException("line " + t.line + ": cannot '#define' reserved macro '" + name + "'");
                }
                definedMacros.add(name);
            } else if (!definedMacros.contains(name)) {
                throw new ShaderCompileException("line " + t.line + ": cannot '#undef' external macro '" + name + "'");
            }
            return ppDepth;
        }
        if ("if".equals(dir) || "ifdef".equals(dir) || "ifndef".equals(dir)) {
            return ppDepth + 1;
        }
        if ("else".equals(dir) || "elif".equals(dir)) {
            if (ppDepth <= 0) {
                throw new ShaderCompileException("line " + t.line + ": stray '#" + dir + "'");
            }
            return ppDepth;
        }
        if ("endif".equals(dir)) {
            if (ppDepth <= 0) {
                throw new ShaderCompileException("line " + t.line + ": stray '#endif'");
            }
            return ppDepth - 1;
        }
        return ppDepth;
    }

    private static String emitSnippet(
        ParsedSnippet parsed,
        int idx,
        ShaderType stage,
        int[] localToGlobal,
        boolean explicitBindings
    ) {
        String prefix = "marrow_th_" + idx + "_";
        String requiredEntry = stage == ShaderType.VERTEX ? VERTEX_ENTRY : FRAGMENT_ENTRY;
        String renamedEntry = prefix + (stage == ShaderType.VERTEX ? "vertex" : "fragment");
        String renamedUvEntry = stage == ShaderType.FRAGMENT ? prefix + "uv" : null;

        Map<Integer, BindSpan> spanByStart = new HashMap<>();
        for (BindSpan bs : parsed.bindSpans) {
            spanByStart.put(bs.startTok, bs);
        }
        Map<Integer, Integer> fieldEndByStart = new HashMap<>();
        for (IntRange r : parsed.fieldBlocks) {
            fieldEndByStart.put(r.start, r.end);
        }

        StringBuilder sb = new StringBuilder();
        List<Tok> toks = parsed.tokens;
        int n = toks.size();
        String prevSig = "";
        int fieldEnd = -1;
        int fieldBracketDepth = 0;
        boolean fieldExpectType = false;

        int i = 0;
        while (i < n) {
            BindSpan bs = spanByStart.get(i);
            if (bs != null) {
                int g = localToGlobal[bs.localSlot];
                String uName = UNIFORM_PREFIX + g;
                if (bs.kind == BIND_TEXTURE) {
                    if (explicitBindings) {
                        sb.append("layout(set = 0, binding = ").append(BS_FIRST_CUSTOM_BINDING + g)
                            .append(") uniform sampler2D ").append(uName).append(';');
                    } else {
                        sb.append("uniform sampler2D ").append(uName).append(';');
                    }
                    prevSig = ";";
                } else {
                    if (explicitBindings) {
                        sb.append("layout(set = 0, binding = ").append(BS_FIRST_CUSTOM_BINDING + g)
                            .append(", std140) uniform ").append(uName).append(' ');
                    } else {
                        sb.append("layout(std140) uniform ").append(uName).append(' ');
                    }
                    prevSig = uName;
                }
                i = bs.endTokExclusive;
                continue;
            }

            Tok t = toks.get(i);
            if (t.kind == TokKind.WS) {
                sb.append(t.text);
                i++;
                continue;
            }
            if (t.kind == TokKind.PP) {
                sb.append(rewriteDefineBody(t.text, parsed, prefix, requiredEntry, renamedEntry, renamedUvEntry, localToGlobal));
                i++;
                continue;
            }

            if (fieldEnd < 0) {
                Integer fe = fieldEndByStart.get(i);
                if (fe != null) {
                    fieldEnd = fe;
                    fieldBracketDepth = 0;
                    fieldExpectType = true;
                    sb.append(t.text);
                    prevSig = t.text;
                    i++;
                    continue;
                }
            } else if (i == fieldEnd) {
                fieldEnd = -1;
                sb.append(t.text);
                prevSig = t.text;
                i++;
                continue;
            }

            if (fieldEnd >= 0) {
                if (t.kind == TokKind.PUNCT) {
                    if ("[".equals(t.text)) fieldBracketDepth++;
                    else if ("]".equals(t.text)) fieldBracketDepth--;
                    else if (";".equals(t.text) && fieldBracketDepth == 0) fieldExpectType = true;
                    sb.append(t.text);
                } else if (t.kind == TokKind.IDENT) {
                    if (fieldBracketDepth > 0) {
                        sb.append(renameIdent(t.text, prevSig, parsed, prefix, requiredEntry, renamedEntry, renamedUvEntry, localToGlobal));
                    } else if (fieldExpectType) {
                        if (PRECISION_QUALS.contains(t.text)) {
                            sb.append(t.text);
                        } else {
                            sb.append(parsed.structNames.contains(t.text) ? prefix + t.text : t.text);
                            fieldExpectType = false;
                        }
                    } else {
                        sb.append(t.text);
                    }
                } else {
                    sb.append(t.text);
                }
                prevSig = t.text;
                i++;
                continue;
            }

            if (t.kind == TokKind.IDENT) {
                sb.append(renameIdent(t.text, prevSig, parsed, prefix, requiredEntry, renamedEntry, renamedUvEntry, localToGlobal));
            } else {
                sb.append(t.text);
            }
            prevSig = t.text;
            i++;
        }

        if (!parsed.definedMacros.isEmpty()) {
            sb.append('\n');
            for (String m : parsed.definedMacros) {
                sb.append("#undef ").append(m).append('\n');
            }
        }
        return sb.toString();
    }

    private static String renameIdent(
        String ident,
        String prevSig,
        ParsedSnippet parsed,
        String prefix,
        String requiredEntry,
        String renamedEntry,
        String renamedUvEntry,
        int[] localToGlobal
    ) {
        if (".".equals(prevSig)) {
            return ident;
        }
        if (requiredEntry.equals(ident)) {
            return renamedEntry;
        }
        if (renamedUvEntry != null && UV_ENTRY.equals(ident)) {
            return renamedUvEntry;
        }
        if (parsed.samplerNames.contains(ident)) {
            Integer slot = parsed.samplerSlotByName.get(ident);
            if (slot != null && localToGlobal[slot] >= 0) {
                return UNIFORM_PREFIX + localToGlobal[slot];
            }
        }
        if (parsed.topSymbols.contains(ident)) {
            return prefix + ident;
        }
        return ident;
    }

    private static String rewriteDefineBody(
        String pp,
        ParsedSnippet parsed,
        String prefix,
        String requiredEntry,
        String renamedEntry,
        String renamedUvEntry,
        int[] localToGlobal
    ) {
        if (!"define".equals(ppDirectiveName(pp))) {
            return pp;
        }
        int i = pp.indexOf("define", 1) + 6;
        while (i < pp.length() && (pp.charAt(i) == ' ' || pp.charAt(i) == '\t')) i++;
        while (i < pp.length() && isIdentPart(pp.charAt(i))) i++;
        if (i < pp.length() && pp.charAt(i) == '(') {
            int close = pp.indexOf(')', i + 1);
            if (close < 0) return pp;
            i = close + 1;
        }
        StringBuilder out = new StringBuilder(pp.length() + 16);
        out.append(pp, 0, i);
        String prev = "";
        while (i < pp.length()) {
            char c = pp.charAt(i);
            if (isIdentStart(c)) {
                int start = i++;
                while (i < pp.length() && isIdentPart(pp.charAt(i))) i++;
                String id = pp.substring(start, i);
                out.append(renameIdent(id, prev, parsed, prefix, requiredEntry, renamedEntry, renamedUvEntry, localToGlobal));
                prev = id;
            } else {
                out.append(c);
                if (c != ' ' && c != '\t') prev = String.valueOf(c);
                i++;
            }
        }
        return out.toString();
    }
}