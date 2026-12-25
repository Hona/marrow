package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreAgent;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;

/**
 * Visually-identical shader transforms for Minecraft {@code 26.4.1}'s
 * {@code core/terrain.vsh}, {@code core/terrain.fsh}, and {@code include/texture_sampling.glsl}.
 *
 * <p>Backend-agnostic: targets Renderpearl's SPIR-V pipeline (Vulkan, Metal 3 via SPIRV-Cross,
 * and OpenGL 3.3 via SPIRV-Cross). Skips all transforms when {@link HostAbi#HOOK_WORLD_GBUFFER}
 * or an external shaderpack is active, and keeps {@link #compactQuadActive} strictly latched to
 * the currently installed {@code core/terrain.vsh} source so {@code SectionBufferBuilder} and
 * {@code terrain.vsh} can never diverge.
 */
public final class TerrainShaderAccel {
    /** Marker comment embedded in {@code core/terrain.vsh} when compact 64 B baked quads are active. */
    public static final String COMPACT_QUAD_MARKER = "// MARROW_COMPACT_QUAD";
    /** Marker comment embedded in {@code core/terrain.vsh} when {@code TerrainUniform.ModelViewMat} holds {@code ProjMat * ModelViewMat}. */
    public static final String TERRAIN_MVP_MARKER = "// MARROW_TERRAIN_MVP";
    /** Marker comment embedded in {@code core/terrain.fsh} for backend-aware early-Z injection. */
    public static final String TERRAIN_FSH_MARKER = "// MARROW_TERRAIN_FSH";

    /** Set to {@code true} by a shaderpack integration to disable terrain shader rewrites. */
    public static volatile boolean shaderpackActive;

    /**
     * Latched state indicating whether the currently active {@code PipelineCache}'s
     * {@code core/terrain.vsh} expects 64-byte (4 x 16 B) compact {@code BakedQuad} records
     * and the 16-bit {@code bakedQuadIndex} packed into {@code packedData1}.
     */
    public static volatile boolean compactQuadActive;

    /**
     * Latched state indicating whether the currently active {@code PipelineCache}'s
     * {@code core/terrain.vsh} expects pre-multiplied {@code ProjMat * ModelViewMat}
     * inside {@code TerrainUniform.ModelViewMat}.
     */
    public static volatile boolean terrainMvpActive;

    /** Diagnostic counters for {@link RenderpearlTerrainAccel#statsSummary()}. */
    public static volatile boolean vshPatched;
    /** Diagnostic flag: {@code true} when {@code core/terrain.fsh} was rewritten. */
    public static volatile boolean fshPatched;
    /** Diagnostic flag: {@code true} when {@code include/texture_sampling.glsl} was rewritten. */
    public static volatile boolean samplingPatched;
    /** Diagnostic counter of {@code SOLID} fragment shader variants given {@code early_fragment_tests}. */
    public static volatile int earlyZInjectedCount;

    // Lazy holder so pure string-rewrite helpers work without initializing Identifier (netty-codec).
    private static final class Ids {
        static final Identifier TERRAIN_VSH_LOC =
            Identifier.withDefaultNamespace("shaders/core/terrain.vsh");
        static final Identifier TERRAIN_FSH_LOC =
            Identifier.withDefaultNamespace("shaders/core/terrain.fsh");
        static final Identifier TERRAIN_SHADER_ID =
            Identifier.withDefaultNamespace("core/terrain");
        static final Identifier TEXTURE_SAMPLING_ID =
            Identifier.withDefaultNamespace("texture_sampling.glsl");
    }

    private static final String VANILLA_DECODE_VERTEX = """
        VertexData decodeVertex(usamplerBuffer vertexBuffer, ivec2 vertexBufferOffsets, int vertexID) {
            int faceID = vertexID >> 2; // gl_VertexIndex / 4
            int cornerID = vertexID & 3; // gl_VertexIndex % 4

            int startOffset = vertexBufferOffsets.x + faceID * PER_FACE_INCREMENT;

            uvec4 packedData1 = texelFetch(vertexBuffer, startOffset);
            uvec4 packedData2 = texelFetch(vertexBuffer, startOffset + 1);

            int posPacked = int(packedData1.x);
            uint colorPacked = packedData1.y;
            int bakedQuadIndex = int(packedData2.y);

            uint brightnessPacked = packedData1.z;
            uint brightnessShiftVal = 8u * uint(cornerID);
            uint brightnessUint = (brightnessPacked >> brightnessShiftVal) & 0xFFu;
            float brightness = brightnessUint / 255.0;

            int lightCoordIndex = startOffset + 3 + (cornerID >> 1);
            uint lightCoord01 = packedData1.w;
            uint lightCoord23 = packedData2.r;
            uint lightCoordUint = ((cornerID >> 1) == 1) ? lightCoord23 : lightCoord01;

            uint shiftVal = 16u * (uint(cornerID) & 1u);
            lightCoordUint = (lightCoordUint >> shiftVal) & 0xFFFFu;
            vec2 UV2 = unpackUnorm(lightCoordUint).xy;

            int bakedQuadBufferIndex = vertexBufferOffsets.y + (bakedQuadIndex * PER_BAKED_FACE_INCREMENT) + cornerID * PER_BAKED_FACE_VERTEX_INCREMENT;
            vec4 bakedPackedData1 = uintBitsToFloat(texelFetch(vertexBuffer, bakedQuadBufferIndex));
            float uv0V = uintBitsToFloat(texelFetch(vertexBuffer, bakedQuadBufferIndex + 1).r);

            vec3 position = unpackPosition(posPacked) + vec3(bakedPackedData1.x, bakedPackedData1.y, bakedPackedData1.z);
            vec4 color = vec4(unpackUnorm(colorPacked).yzw * brightness, 1.0f) ;
            vec2 UV0 = vec2(bakedPackedData1.w, uv0V);

            return VertexData(position, color, UV0, UV2);
        }""";

    private static final String COMPACT_DECODE_VERTEX = """
        VertexData decodeVertex(usamplerBuffer vertexBuffer, ivec2 vertexBufferOffsets, int vertexID) {
            int faceID = vertexID >> 2;
            int cornerID = vertexID & 3;

            int startOffset = vertexBufferOffsets.x + faceID * PER_FACE_INCREMENT;

            uvec4 packedData1 = texelFetch(vertexBuffer, startOffset);
            uint posRaw = packedData1.x;
            uint colorPacked = packedData1.y;
            uint shortQuadIdx = (posRaw >> 24u) | ((colorPacked & 0xFFu) << 8u);

            int bakedQuadIndex;
            #ifndef OIT_ALPHA_ONLY
            uint lightCoordUint;
            if (shortQuadIdx != 0xFFFFu) {
                bakedQuadIndex = int(shortQuadIdx);
                if ((cornerID >> 1) == 1) {
                    lightCoordUint = texelFetch(vertexBuffer, startOffset + 1).r;
                } else {
                    lightCoordUint = packedData1.w;
                }
            } else {
                uvec4 packedData2 = texelFetch(vertexBuffer, startOffset + 1);
                bakedQuadIndex = int(packedData2.y);
                lightCoordUint = ((cornerID >> 1) == 1) ? packedData2.r : packedData1.w;
            }
            uint shiftVal = 16u * (uint(cornerID) & 1u);
            lightCoordUint = (lightCoordUint >> shiftVal) & 0xFFFFu;
            vec2 UV2 = vec2(float(lightCoordUint & 0xFFu), float((lightCoordUint >> 8u) & 0xFFu)) * (1.0 / 255.0);
            #else
            if (shortQuadIdx != 0xFFFFu) {
                bakedQuadIndex = int(shortQuadIdx);
            } else {
                bakedQuadIndex = int(texelFetch(vertexBuffer, startOffset + 1).y);
            }
            vec2 UV2 = vec2(0.0);
            #endif

            int bakedQuadBufferIndex = vertexBufferOffsets.y + (bakedQuadIndex << 2) + cornerID;
            uvec4 baked = texelFetch(vertexBuffer, bakedQuadBufferIndex);
            uint ux = baked.x & 0x1FFFFFu;
            uint uy = ((baked.x >> 21u) | (baked.y << 11u)) & 0x1FFFFFu;
            uint uz = (baked.y >> 10u) & 0x1FFFFFu;
            vec3 bakedPos = (vec3(float(ux), float(uy), float(uz)) - 1048576.0) * (1.0 / 65536.0);

            uint brightnessShiftVal = 8u * uint(cornerID);
            float brightness = float((packedData1.z >> brightnessShiftVal) & 0xFFu) * (1.0 / 255.0);

            vec3 position = unpackPosition(int(posRaw)) + bakedPos;
            vec4 color = vec4(unpackUnorm(colorPacked).yzw * brightness, 1.0);
            vec2 UV0 = uintBitsToFloat(baked.zw);

            return VertexData(position, color, UV0, UV2);
        }""";

    private static final String FAST_TEXTURE_SAMPLING = """
        #ifndef MINECRAFT_TEXTURE_SAMPLING_GLSL
        #define MINECRAFT_TEXTURE_SAMPLING_GLSL
        #define MARROW_FAST_TEXTURE_SAMPLING 1

        vec4 marrowSampleNearestInv(sampler2D source, vec2 uv, vec2 texSize, vec2 pixelSize, vec2 du, vec2 dv, vec2 invTexelScreenSize) {
            vec2 uvTexelCoords = uv * texSize;
            vec2 r = round(uvTexelCoords);
            vec2 texelOffset = clamp((uvTexelCoords - r) * (pixelSize * invTexelScreenSize) + 0.5f, 0.0f, 1.0f);
            uv = (r - 0.5f + texelOffset) * pixelSize;
            return textureGrad(source, uv, du, dv);
        }

        vec4 marrowSampleNearestSized(sampler2D source, vec2 uv, vec2 texSize, vec2 pixelSize) {
            vec2 du = dFdx(uv);
            vec2 dv = dFdy(uv);
            vec2 invTexelScreenSize = inversesqrt(max(du * du + dv * dv, vec2(1e-20)));
            return marrowSampleNearestInv(source, uv, texSize, pixelSize, du, dv, invTexelScreenSize);
        }

        vec4 marrowSampleRGSSSized(sampler2D source, vec2 uv, vec2 texSize, vec2 pixelSize) {
            vec2 du = dFdx(uv);
            vec2 dv = dFdy(uv);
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
            float mipLevelExact = max(0.0, log2(effectiveDerivative / minPixelSize));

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

        vec4 sampleNearest(sampler2D source, vec2 uv, vec2 pixelSize, vec2 du, vec2 dv, vec2 texelScreenSize) {
            vec2 invSize = 1.0f / max(texelScreenSize, vec2(1e-10));
            return marrowSampleNearestInv(source, uv, 1.0f / pixelSize, pixelSize, du, dv, invSize);
        }

        vec4 sampleNearest(sampler2D source, vec2 uv, vec2 pixelSize) {
            return marrowSampleNearestSized(source, uv, 1.0f / pixelSize, pixelSize);
        }

        vec4 sampleRGSS(sampler2D source, vec2 uv, vec2 pixelSize) {
            return marrowSampleRGSSSized(source, uv, 1.0f / pixelSize, pixelSize);
        }

        #endif
        """;

    private static final String VANILLA_FSH_SAMPLE =
        "vec4 color = (UseRgss == 1 ? sampleRGSS(Sampler0, texCoord0, 1.0f / TextureSize) "
            + ": sampleNearest(Sampler0, texCoord0, 1.0f / TextureSize)) * vertexColor;";

    private static final String FAST_FSH_SAMPLE = """
        #ifdef MARROW_FAST_TEXTURE_SAMPLING
            vec2 marrowTexSize = vec2(TextureSize);
            vec2 marrowPixelSize = 1.0f / marrowTexSize;
            vec4 color = (UseRgss == 1 ? marrowSampleRGSSSized(Sampler0, texCoord0, marrowTexSize, marrowPixelSize) : marrowSampleNearestSized(Sampler0, texCoord0, marrowTexSize, marrowPixelSize)) * vertexColor;
            #else
            vec4 color = (UseRgss == 1 ? sampleRGSS(Sampler0, texCoord0, 1.0f / TextureSize) : sampleNearest(Sampler0, texCoord0, 1.0f / TextureSize)) * vertexColor;
            #endif""";

    private static final String VANILLA_VSH_FOG_DIST =
        "    sphericalVertexDistance = fog_spherical_distance(pos);\n"
            + "    cylindricalVertexDistance = fog_cylindrical_distance(pos);";

    private static final String FAST_VSH_FOG_DIST =
        "    float marrowDistXZSq = dot(pos.xz, pos.xz);\n"
            + "    sphericalVertexDistance = sqrt(marrowDistXZSq + pos.y * pos.y);\n"
            + "    cylindricalVertexDistance = max(sqrt(marrowDistXZSq), abs(pos.y));";

    private static final String VANILLA_VSH_VIS =
        "    float dist = length(pos);\n"
            + "    chunkVisibility = mix(1.0, ChunkVisibility, clamp((dist - chunkFullyVisibleRange) / chunkFullyVisibleRange, 0.0, 1.0));";

    private static final String FAST_VSH_VIS =
        "    chunkVisibility = ChunkVisibility >= 1.0 ? 1.0 : mix(1.0, ChunkVisibility, clamp((sphericalVertexDistance - chunkFullyVisibleRange) * (1.0 / chunkFullyVisibleRange), 0.0, 1.0));";

    private static final String VANILLA_FSH_FOG_BLOCK =
        "    float environmentalBackgroundValue = smoothstep(ENVIRONMENTAL_BACKGROUND_BLEND_START, 1.0, environmentalValue);\n\n"
            + "    float fogValue = max(environmentalValue, renderDistanceValue);";

    private static final String FAST_FSH_FOG_BLOCK =
        "    float fogValue = max(environmentalValue, renderDistanceValue);\n"
            + "    #ifndef OIT_ACCUMULATE\n"
            + "    if (fogValue <= 0.0 && chunkVisibility >= 1.0) {\n"
            + "        return color;\n"
            + "    }\n"
            + "    #endif\n"
            + "    float environmentalBackgroundValue = environmentalValue <= ENVIRONMENTAL_BACKGROUND_BLEND_START "
            + "? 0.0 : smoothstep(ENVIRONMENTAL_BACKGROUND_BLEND_START, 1.0, environmentalValue);";

    private static final String VANILLA_FSH_SMOOTHSTEP =
        "float environmentalBackgroundValue = smoothstep(ENVIRONMENTAL_BACKGROUND_BLEND_START, 1.0, environmentalValue);";

    private static final String FAST_FSH_SMOOTHSTEP =
        "float environmentalBackgroundValue = environmentalValue <= ENVIRONMENTAL_BACKGROUND_BLEND_START "
            + "? 0.0 : smoothstep(ENVIRONMENTAL_BACKGROUND_BLEND_START, 1.0, environmentalValue);";

    private static final String EXT_SSO = "#extension GL_ARB_separate_shader_objects : require";
    private static final String EARLY_Z_HEADER = EXT_SSO + "\n"
        + "#extension GL_ARB_shader_image_load_store : enable\n"
        + "#if !defined(ALPHA_CUTOUT) && !defined(CHECK_WATER_MASK) && !defined(OIT) && !defined(OIT_ALPHA_ONLY)\n"
        + "layout(early_fragment_tests) in;\n"
        + "#endif";

    private TerrainShaderAccel() {}

    /** Returns {@code true} when a shaderpack or {@link HostAbi#HOOK_WORLD_GBUFFER} is active. */
    public static boolean isShaderpackOrGbufferActive() {
        if (shaderpackActive) {
            return true;
        }
        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        if (rt != null && (rt.activeHooksMask() & HostAbi.HOOK_WORLD_GBUFFER) != 0L) {
            return true;
        }
        return RenderAccelState.isEarlyHookRequested(HostAbi.HOOK_WORLD_GBUFFER);
    }

    /**
     * Returns {@code true} when terrain shader rewrites should run during resource reload.
     * Also checks the mounted runtime and {@code .clot} headers for {@link HostAbi#HOOK_TERRAIN_DRAW}
     * in case shaders reload before the adapter mirrors the hook mask onto {@link RenderpearlTerrainAccel}.
     */
    public static boolean shouldTransformShaders() {
        if (RenderpearlTerrainAccel.DISABLE_TERRAIN_SHADER || isShaderpackOrGbufferActive()) {
            return false;
        }
        if (RenderpearlTerrainAccel.terrainDrawEnabled || RenderpearlTerrainAccel.FORCE_ENABLED) {
            return true;
        }
        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        if (rt != null && (rt.activeHooksMask() & HostAbi.HOOK_TERRAIN_DRAW) != 0L) {
            return true;
        }
        return RenderAccelState.isEarlyHookRequested(HostAbi.HOOK_TERRAIN_DRAW);
    }

    /** Hook called from {@code ShaderManager.loadShader} immediately after reading shader text. */
    public static String transformShaderSource(String source, Identifier location, ShaderType type) {
        if (source == null || location == null) {
            return source;
        }
        String out = source;
        if (shouldTransformShaders()) {
            if (type == ShaderType.VERTEX && Ids.TERRAIN_VSH_LOC.equals(location)) {
                boolean wantCompact = !RenderpearlTerrainAccel.DISABLE_COMPACT_QUAD;
                boolean wantMvp = !RenderpearlTerrainAccel.DISABLE_TERRAIN_MVP;
                out = rewriteTerrainVertex(source, wantCompact, wantMvp);
                vshPatched = !out.equals(source);
            } else if (type == ShaderType.FRAGMENT && Ids.TERRAIN_FSH_LOC.equals(location)) {
                out = rewriteTerrainFragment(source);
                fshPatched = !out.equals(source);
            }
        }
        return TerrainShaderHooks.transformVanillaShader(out, location, type);
    }

    /** Hook replacing {@code CachedIncludeSource.create} inside {@code ShaderManager.loadInclude}. */
    public static ShaderSource.CachedIncludeSource createIncludeSource(Identifier id, String source) {
        if (source != null && Ids.TEXTURE_SAMPLING_ID.equals(id) && shouldTransformShaders()) {
            String out = rewriteTextureSampling(source);
            samplingPatched = !out.equals(source);
            return ShaderSource.CachedIncludeSource.create(id, out);
        }
        return ShaderSource.CachedIncludeSource.create(id, source);
    }

    /**
     * Hook called from {@code ShaderManager.apply} immediately after the new {@code PipelineCache}
     * is installed. Latches {@link #compactQuadActive} directly from the installed
     * {@code core/terrain.vsh} source so CPU packing and GPU decoding can never diverge.
     */
    public static void onShaderConfigsApplied(ShaderSource configs) {
        boolean compact = false;
        boolean mvp = false;
        if (configs != null) {
            String vsh = configs.getShader(Ids.TERRAIN_SHADER_ID, ShaderType.VERTEX);
            if (vsh != null) {
                compact = vsh.contains(COMPACT_QUAD_MARKER);
                mvp = vsh.contains(TERRAIN_MVP_MARKER);
            }
        }
        compactQuadActive = compact;
        terrainMvpActive = mvp;
        TerrainShaderHooks.onShaderConfigsApplied(configs);
    }

    /**
     * Hook called at the start of {@code GlslCompiler.compileToSpv} to inject
     * {@code layout(early_fragment_tests) in;} on opaque {@code SOLID} terrain fragment shaders
     * when targeting Vulkan or Metal (skipping OpenGL 3.3 SPIRV-Cross targets).
     */
    public static String transformBeforeCompile(
        String source,
        ShaderType type,
        ShaderDefines defines,
        DeviceInfo deviceInfo
    ) {
        if (type != ShaderType.FRAGMENT || source == null || !source.contains(TERRAIN_FSH_MARKER)) {
            return source;
        }
        if (!supportsEarlyFragmentTests(deviceInfo) || hasDiscardOrOitDefine(defines)) {
            return source;
        }
        if (source.contains("early_fragment_tests") || source.contains(TerrainShaderHooks.NO_EARLY_Z_MARKER)
            || !source.contains(EXT_SSO)) {
            return source;
        }
        earlyZInjectedCount++;
        return source.replace(EXT_SSO, EARLY_Z_HEADER);
    }

    /** Returns {@code true} when {@code deviceInfo} names a backend with native SPIR-V early-Z. */
    public static boolean supportsEarlyFragmentTests(DeviceInfo deviceInfo) {
        if (deviceInfo == null) {
            return false;
        }
        String backend = deviceInfo.backendName();
        return "Vulkan".equals(backend) || "Metal".equals(backend);
    }

    private static boolean hasDiscardOrOitDefine(ShaderDefines defines) {
        if (defines == null) {
            return false;
        }
        Map<String, String> values = defines.values();
        Set<String> flags = defines.flags();
        return values.containsKey("ALPHA_CUTOUT") || flags.contains("ALPHA_CUTOUT")
            || values.containsKey("CHECK_WATER_MASK") || flags.contains("CHECK_WATER_MASK")
            || values.containsKey("OIT") || flags.contains("OIT")
            || values.containsKey("OIT_ALPHA_ONLY") || flags.contains("OIT_ALPHA_ONLY");
    }

    /** Pure string rewrite for {@code core/terrain.vsh} (exposed for testing). */
    public static String rewriteTerrainVertex(String source, boolean wantCompact) {
        return rewriteTerrainVertex(source, wantCompact, false);
    }

    /** Pure string rewrite for {@code core/terrain.vsh} with optional pre-multiplied MVP. */
    public static String rewriteTerrainVertex(String source, boolean wantCompact, boolean wantMvp) {
        String norm = source.indexOf('\r') >= 0 ? source.replace("\r\n", "\n") : source;
        String out = norm;
        boolean compactApplied = false;
        if (wantCompact && out.contains(VANILLA_DECODE_VERTEX)) {
            out = out.replace(VANILLA_DECODE_VERTEX, COMPACT_DECODE_VERTEX);
            compactApplied = true;
        } else {
            out = out.replace("    int lightCoordIndex = startOffset + 3 + (cornerID >> 1);\n", "");
        }
        String vanillaPos = "gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);";
        boolean mvpApplied = false;
        if (wantMvp && out.contains(vanillaPos) && countOccurrences(out, "ModelViewMat") == 1) {
            out = out.replace(vanillaPos, "gl_Position = ModelViewMat * vec4(pos, 1.0);");
            mvpApplied = true;
        } else {
            out = out.replace(vanillaPos, "gl_Position = ProjMat * (ModelViewMat * vec4(pos, 1.0));");
        }
        boolean hasSpherical = out.contains("sphericalVertexDistance = fog_spherical_distance(pos);");
        if (out.contains(VANILLA_VSH_FOG_DIST)) {
            out = out.replace(VANILLA_VSH_FOG_DIST, FAST_VSH_FOG_DIST);
            hasSpherical = true;
        }
        if (hasSpherical) {
            if (out.contains(VANILLA_VSH_VIS)) {
                out = out.replace(VANILLA_VSH_VIS, FAST_VSH_VIS);
            } else {
                out = out.replace("float dist = length(pos);", "float dist = sphericalVertexDistance;");
            }
        }
        if (compactApplied && !out.contains(COMPACT_QUAD_MARKER)) {
            out = out + "\n" + COMPACT_QUAD_MARKER + "\n";
        }
        if (mvpApplied && !out.contains(TERRAIN_MVP_MARKER)) {
            out = out + "\n" + TERRAIN_MVP_MARKER + "\n";
        }
        return out;
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        for (int idx = 0; (idx = haystack.indexOf(needle, idx)) >= 0; idx += needle.length()) {
            count++;
        }
        return count;
    }

    /** Pure string rewrite for {@code core/terrain.fsh} (exposed for testing). */
    public static String rewriteTerrainFragment(String source) {
        String norm = source.indexOf('\r') >= 0 ? source.replace("\r\n", "\n") : source;
        String out = norm;
        if (out.contains(VANILLA_FSH_FOG_BLOCK)) {
            out = out.replace(VANILLA_FSH_FOG_BLOCK, FAST_FSH_FOG_BLOCK);
        } else {
            out = out.replace(VANILLA_FSH_SMOOTHSTEP, FAST_FSH_SMOOTHSTEP);
        }
        out = out.replace(VANILLA_FSH_SAMPLE, FAST_FSH_SAMPLE);
        if (!out.contains(TERRAIN_FSH_MARKER)) {
            out = out + "\n" + TERRAIN_FSH_MARKER + "\n";
        }
        return out;
    }

    /** Pure string rewrite for {@code include/texture_sampling.glsl} (exposed for testing). */
    public static String rewriteTextureSampling(String source) {
        String norm = source.indexOf('\r') >= 0 ? source.replace("\r\n", "\n") : source;
        // Only replace unmodified vanilla texture_sampling.glsl so custom resource packs stay intact.
        if (norm.contains("MINECRAFT_TEXTURE_SAMPLING_GLSL")
            && norm.contains("vec2 uvTexelCoords = uv / pixelSize;")
            && norm.contains("rgssColorLow += textureLod(source, sampleUV, mipLevelLow);")
            && norm.contains("rgssColorHigh += textureLod(source, sampleUV, mipLevelHigh);")) {
            return FAST_TEXTURE_SAMPLING;
        }
        return source;
    }
}
