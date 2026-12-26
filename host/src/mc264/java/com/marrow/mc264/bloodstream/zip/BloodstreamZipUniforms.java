package com.marrow.mc264.bloodstream.zip;

import com.marrow.hostcore.BszpBundle;
import com.marrow.hostcore.Xxh64;
import com.marrow.mc264.Mc264WeatherControl;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/**
 * Zero-steady-state-allocation uniform state, {@code std140} block writer, {@code BSUV} v1 consumer,
 * and compiled OptiFine/Iris custom-uniform expression evaluator for {@link BloodstreamZipRunner}.
 *
 * <p>All projection and shadow matrices are maintained in classic OpenGL {@code [-1, 1]} depth
 * convention to match the {@code gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5} epilogue
 * emitted by {@code packages/core/glsl}.
 */
public final class BloodstreamZipUniforms {
    // Canonical MC_RENDER_STAGE_* constants matching packages/core/glsl/compat.blood.
    public static final int STAGE_NONE = 0;
    public static final int STAGE_SKY = 1;
    public static final int STAGE_SUNSET = 2;
    public static final int STAGE_CUSTOM_SKY = 3;
    public static final int STAGE_SUN = 4;
    public static final int STAGE_MOON = 5;
    public static final int STAGE_STARS = 6;
    public static final int STAGE_VOID = 7;
    public static final int STAGE_TERRAIN_SOLID = 8;
    public static final int STAGE_TERRAIN_CUTOUT_MIPPED = 9;
    public static final int STAGE_TERRAIN_CUTOUT = 10;
    public static final int STAGE_ENTITIES = 11;
    public static final int STAGE_BLOCK_ENTITIES = 12;
    public static final int STAGE_DESTROY = 13;
    public static final int STAGE_OUTLINE = 14;
    public static final int STAGE_DEBUG = 15;
    public static final int STAGE_HAND_SOLID = 16;
    public static final int STAGE_TERRAIN_TRANSLUCENT = 17;
    public static final int STAGE_TRIPWIRE = 18;
    public static final int STAGE_PARTICLES = 19;
    public static final int STAGE_CLOUDS = 20;
    public static final int STAGE_RAIN_SNOW = 21;
    public static final int STAGE_WORLD_BORDER = 22;
    public static final int STAGE_HAND_TRANSLUCENT = 23;

    // Divisible by 1..16 and 600, and strictly below 2^24 so float32 stays exact.
    private static final int FRAME_COUNTER_WRAP = 3_603_600;
    private static final float Z_NEAR = 0.05f;
    private static final float TWO_PI = (float) (Math.PI * 2.0);
    private static final float LN2 = 0.6931471805599453f;
    private static final double TELEPORT_DIST_SQ = 32.0 * 32.0;
    private static final int GL_LINEAR_FOG = 9729;
    private static final int GL_EXP_FOG = 2048;
    private static final int UNKNOWN_BIOME_ID = -2;
    private static final int MAX_EXPR_DEPTH = 64;
    private static final int MAX_EXPR_NODES = 1024;
    private static final int MAX_EVAL_SLOTS = 256;

    // Built-in uniform slot IDs for zero-alloc switch dispatch.
    private static final int U_UNKNOWN = 0;
    private static final int U_CUSTOM = 1;
    private static final int U_MARROW_MVP = 2;
    private static final int U_MARROW_MVP_INV = 3;
    private static final int U_MARROW_MV = 4;
    private static final int U_MARROW_MV_INV = 5;
    private static final int U_MARROW_PROJ = 6;
    private static final int U_MARROW_PROJ_INV = 7;
    private static final int U_MARROW_NORMAL = 8;
    private static final int U_MARROW_TEX_MAT = 9;
    private static final int U_MARROW_FOG = 10;
    private static final int U_MARROW_CAM_BLOCK = 11;
    private static final int U_MARROW_CAM_OFFSET = 12;
    private static final int U_MARROW_CARDINAL = 13;
    private static final int U_ALPHA_TEST_REF = 14;
    private static final int U_GBUF_PROJ = 15;
    private static final int U_GBUF_PROJ_INV = 16;
    private static final int U_GBUF_MV = 17;
    private static final int U_GBUF_MV_INV = 18;
    private static final int U_GBUF_PREV_PROJ = 19;
    private static final int U_GBUF_PREV_MV = 20;
    private static final int U_SHADOW_MV = 21;
    private static final int U_SHADOW_MV_INV = 22;
    private static final int U_SHADOW_PROJ = 23;
    private static final int U_SHADOW_PROJ_INV = 24;
    private static final int U_SUN_POS = 25;
    private static final int U_MOON_POS = 26;
    private static final int U_SHADOW_LIGHT_POS = 27;
    private static final int U_UP_POS = 28;
    private static final int U_CAM_POS = 29;
    private static final int U_PREV_CAM_POS = 30;
    private static final int U_CAM_POS_INT = 31;
    private static final int U_CAM_POS_FRACT = 32;
    private static final int U_REL_EYE_POS = 33;
    private static final int U_EYE_POS = 34;
    private static final int U_VELOCITY = 35;
    private static final int U_WORLD_TIME = 36;
    private static final int U_WORLD_DAY = 37;
    private static final int U_FRAME_TIME_COUNTER = 38;
    private static final int U_FRAME_TIME = 39;
    private static final int U_FRAME_COUNTER = 40;
    private static final int U_SUN_ANGLE = 41;
    private static final int U_SHADOW_ANGLE = 42;
    private static final int U_RAIN_STRENGTH = 43;
    private static final int U_WETNESS = 44;
    private static final int U_THUNDER_STRENGTH = 45;
    private static final int U_IS_EYE_IN_WATER = 46;
    private static final int U_EYE_BRIGHTNESS = 47;
    private static final int U_EYE_BRIGHTNESS_SMOOTH = 48;
    private static final int U_NEAR = 49;
    private static final int U_FAR = 50;
    private static final int U_VIEW_WIDTH = 51;
    private static final int U_VIEW_HEIGHT = 52;
    private static final int U_ASPECT_RATIO = 53;
    private static final int U_SCREEN_BRIGHTNESS = 54;
    private static final int U_NIGHT_VISION = 55;
    private static final int U_BLINDNESS = 56;
    private static final int U_DARKNESS_FACTOR = 57;
    private static final int U_DARKNESS_LIGHT_FACTOR = 58;
    private static final int U_FOG_COLOR = 59;
    private static final int U_SKY_COLOR = 60;
    private static final int U_FOG_START = 61;
    private static final int U_FOG_END = 62;
    private static final int U_FOG_DENSITY = 63;
    private static final int U_FOG_MODE = 64;
    private static final int U_FOG_SHAPE = 65;
    private static final int U_HELD_LIGHT = 66;
    private static final int U_HELD_LIGHT2 = 67;
    private static final int U_HELD_ITEM = 68;
    private static final int U_HELD_ITEM2 = 69;
    private static final int U_MOON_PHASE = 70;
    private static final int U_CENTER_DEPTH_SMOOTH = 71;
    private static final int U_EYE_ALTITUDE = 72;
    private static final int U_BIOME = 73;
    private static final int U_BIOME_CATEGORY = 74;
    private static final int U_BIOME_PRECIP = 75;
    private static final int U_RAINFALL = 76;
    private static final int U_TEMPERATURE = 77;
    private static final int U_ATLAS_SIZE = 78;
    private static final int U_RENDER_STAGE = 79;
    private static final int U_ENTITY_COLOR = 80;
    private static final int U_ENTITY_ID = 81;
    private static final int U_BLOCK_ENTITY_ID = 82;
    private static final int U_CURRENT_ITEM_ID = 83;
    private static final int U_CHUNK_OFFSET = 84;
    private static final int U_CLOUD_HEIGHT = 85;
    private static final int U_BEDROCK_LEVEL = 86;
    private static final int U_END_FLASH = 87;
    private static final int U_IS_RIGHT_HANDED = 88;
    private static final int U_IS_ELYTRA = 89;
    private static final int U_HIDE_GUI = 90;
    private static final int U_COLOR_MODULATOR = 91;
    private static final int U_PLAYER_LOOK = 92;
    private static final int U_PLAYER_BODY = 93;
    private static final int U_PLAYER_MOOD = 94;
    private static final int U_CONST_MOOD = 95;
    private static final int U_IS_ALIVE = 96;
    private static final int U_IS_BURNING = 97;
    private static final int U_IS_HURT = 98;
    private static final int U_IS_IN_LAVA = 99;
    private static final int U_IS_IN_WATER = 100;
    private static final int U_IS_INVISIBLE = 101;
    private static final int U_IS_ON_GROUND = 102;
    private static final int U_IS_RIDING = 103;
    private static final int U_IS_SNEAKING = 104;
    private static final int U_IS_SPRINTING = 105;
    private static final int U_IS_WET = 106;
    private static final int U_IS_FIRST_PERSON = 107;
    private static final int U_IS_SPECTATOR = 108;
    private static final int U_HEALTH = 109;
    private static final int U_MAX_HEALTH = 110;
    private static final int U_HUNGER = 111;
    private static final int U_AIR = 112;
    private static final int U_MAX_AIR = 113;
    private static final int U_ARMOR = 114;
    private static final int U_ABSORPTION = 115;
    private static final int U_IS_REND_SHADOW = 116;
    private static final int U_IS_REND_SKY = 117;
    private static final int U_IS_REND_TERRAIN = 118;
    private static final int U_IS_REND_ENTITIES = 119;
    private static final int U_IS_REND_BLOCK_ENT = 120;
    private static final int U_IS_REND_WATER = 121;
    private static final int U_IS_REND_HAND = 122;
    private static final int U_IS_REND_WEATHER = 123;
    private static final int U_IS_REND_PARTICLES = 124;
    private static final int U_IS_REND_CLOUDS = 125;
    private static final int U_IS_REND_FALSE = 126;
    private static final int U_TEX_MAT_SINGLE = 127;
    private static final int U_CURRENT_COLOR_SPACE = 128;
    private static final int U_IS_REND_DEFERRED = 129;
    private static final int U_IS_REND_COMPOSITE = 130;
    private static final int U_IS_REND_FINAL = 131;
    private static final int U_IS_GLOWING = 132;
    private static final int U_IS_SWIMMING = 133;
    private static final int U_HEIGHT_LIMIT = 134;
    private static final int U_LOGICAL_HEIGHT_LIMIT = 135;
    private static final int U_HAS_CEILING = 136;
    private static final int U_HAS_SKYLIGHT = 137;
    private static final int U_AMBIENT_LIGHT = 138;
    private static final int U_SHADOW_FADE_BUILTIN = 139;
    private static final int U_FOG_COLOR_ALPHA = 140;
    private static final int U_LIGHTNING_BOLT_POS = 141;
    private static final int U_CURRENT_PLAYER_HEALTH = 142;
    private static final int U_CURRENT_PLAYER_HUNGER = 143;
    private static final int U_CURRENT_PLAYER_AIR = 144;
    private static final int U_CURRENT_PLAYER_ARMOR = 145;
    private static final int U_MAX_PLAYER_HUNGER = 146;
    private static final int U_MAX_PLAYER_ARMOR = 147;
    private static final float MAX_PLAYER_HUNGER = 20.0f;
    private static final float MAX_PLAYER_ARMOR = 50.0f;

    // Matrix IDs for expression `mat.col.row` access.
    private static final int M_GBUF_PROJ = 0;
    private static final int M_GBUF_PROJ_INV = 1;
    private static final int M_GBUF_MV = 2;
    private static final int M_GBUF_MV_INV = 3;
    private static final int M_GBUF_PREV_PROJ = 4;
    private static final int M_GBUF_PREV_MV = 5;
    private static final int M_SHADOW_PROJ = 6;
    private static final int M_SHADOW_PROJ_INV = 7;
    private static final int M_SHADOW_MV = 8;
    private static final int M_SHADOW_MV_INV = 9;

    private static final Map<String, Integer> BUILTIN_IDS = buildBuiltinMap();
    private static final Map<String, Integer> BIOME_IDS = buildBiomeIdMap();

    /** Reusable per-draw uniform context (zero allocation per draw). */
    public static final class DrawContext {
        public final Matrix4f modelView = new Matrix4f();
        public final Matrix4f projection = new Matrix4f();
        public final Matrix4f mvp = new Matrix4f();
        public final Matrix4f modelViewInv = new Matrix4f();
        public final Matrix4f projectionInv = new Matrix4f();
        public final Matrix4f mvpInv = new Matrix4f();
        public final Matrix3f normalMat = new Matrix3f();
        private boolean invDirty = true;

        public int renderStage = STAGE_NONE;
        public int passKind = BszpBundle.KIND_GBUFFER;
        public float alphaTestRef;
        public float entityColorR, entityColorG, entityColorB, entityColorA;
        public int entityId = -1;
        public int blockEntityId = -1;
        public int currentRenderedItemId = -1;
        public float chunkOffX, chunkOffY, chunkOffZ;
        public float colorModR = 1.0f, colorModG = 1.0f, colorModB = 1.0f, colorModA = 1.0f;

        public void setMatrices(Matrix4fc mv, Matrix4fc proj) {
            modelView.set(mv);
            projection.set(proj);
            mvp.set(proj).mul(mv);
            invDirty = true;
        }

        public void resetDrawParams(int stage, int kind, float alphaRef) {
            this.renderStage = stage;
            this.passKind = kind;
            this.alphaTestRef = alphaRef;
            this.entityColorR = 0.0f;
            this.entityColorG = 0.0f;
            this.entityColorB = 0.0f;
            this.entityColorA = 0.0f;
            this.entityId = -1;
            this.blockEntityId = -1;
            this.currentRenderedItemId = -1;
            this.chunkOffX = 0.0f;
            this.chunkOffY = 0.0f;
            this.chunkOffZ = 0.0f;
            this.colorModR = 1.0f;
            this.colorModG = 1.0f;
            this.colorModB = 1.0f;
            this.colorModA = 1.0f;
        }

        void ensureDerived() {
            if (!invDirty) return;
            modelViewInv.set(modelView).invert();
            projectionInv.set(projection).invert();
            mvpInv.set(mvp).invert();
            modelView.normal(normalMat);
            invDirty = false;
        }
    }

    /** Summary of custom-uniform compilation and evaluation for a loaded bundle. */
    public record CustomUniformReport(
        int total,
        int parsed,
        int evaluated,
        List<String> errors
    ) {
        public CustomUniformReport {
            errors = List.copyOf(errors);
        }
    }

    /** Pre-resolved {@code std140} layout for one UBO or push-constant block. */
    public static final class CompiledBlock {
        final int byteSize;
        final byte[] defaultTemplate;
        final int[] slotIds;
        final int[] customIdx;
        final int[] typeTags;
        final int[] offsets;
        final int[] sizes;
        final int[] elemCounts;
        final int[] strides;
        final int[][] fogMemberOffsets; // [color, density, start, end, scale] for U_MARROW_FOG

        CompiledBlock(
            int byteSize, byte[] defaultTemplate,
            int[] slotIds, int[] customIdx, int[] typeTags,
            int[] offsets, int[] sizes, int[] elemCounts, int[] strides,
            int[][] fogMemberOffsets
        ) {
            this.byteSize = byteSize;
            this.defaultTemplate = defaultTemplate;
            this.slotIds = slotIds;
            this.customIdx = customIdx;
            this.typeTags = typeTags;
            this.offsets = offsets;
            this.sizes = sizes;
            this.elemCounts = elemCounts;
            this.strides = strides;
            this.fogMemberOffsets = fogMemberOffsets;
        }

        public int byteSize() { return byteSize; }
    }

    // Pack header directives.
    private int shadowMapRes = 1024;
    private float shadowDistance = 160.0f;
    private float sunPathRotationDeg;
    private float shadowIntervalSize = 2.0f;
    private float wetnessHalflife = 600.0f;
    private float drynessHalflife = 200.0f;
    private float eyeBrightnessHalflife = 10.0f;
    private float centerDepthHalflife = 1.0f;

    // Frame matrices (classic OpenGL [-1, 1] depth).
    public final Matrix4f gbufferProjection = new Matrix4f();
    public final Matrix4f gbufferProjectionInverse = new Matrix4f();
    public final Matrix4f gbufferModelView = new Matrix4f();
    public final Matrix4f gbufferModelViewInverse = new Matrix4f();
    public final Matrix4f gbufferPreviousProjection = new Matrix4f();
    public final Matrix4f gbufferPreviousModelView = new Matrix4f();
    public final Matrix4f shadowModelView = new Matrix4f();
    public final Matrix4f shadowModelViewInverse = new Matrix4f();
    public final Matrix4f shadowProjection = new Matrix4f();
    public final Matrix4f shadowProjectionInverse = new Matrix4f();
    public final Matrix4f fullscreenOrtho = new Matrix4f().setOrtho(0.0f, 1.0f, 0.0f, 1.0f, -1.0f, 1.0f, false);
    public final Matrix4f identityMat = new Matrix4f();
    private final Matrix4f[] textureMatrices = new Matrix4f[8];

    // Shadow-space basis (rows of R) and snap offset for section culling.
    public double shadowBxX = 1, shadowBxY, shadowBxZ;
    public double shadowByX, shadowByY = 1, shadowByZ;
    public double shadowBzX, shadowBzY, shadowBzZ = 1;
    public float shadowSnapOffX, shadowSnapOffY, shadowSnapOffZ;

    // World-space celestial unit directions (used by sun/moon billboard drawing).
    public float sunWorldX, sunWorldY = 1.0f, sunWorldZ;
    public float moonWorldX, moonWorldY = -1.0f, moonWorldZ;
    public int dimension;

    // View-space length-100 vectors.
    private final Vector3f sunPosition = new Vector3f(0, 100, 0);
    private final Vector3f moonPosition = new Vector3f(0, -100, 0);
    private final Vector3f shadowLightPosition = new Vector3f(0, 100, 0);
    private final Vector3f upPosition = new Vector3f(0, 100, 0);

    // Camera & frame scalars.
    private double camX, camY, camZ;
    private double prevCamX, prevCamY, prevCamZ;
    private int camBlockX, camBlockY, camBlockZ;
    private float camFractX, camFractY, camFractZ;
    private float relEyeX, relEyeY, relEyeZ;
    private float eyePosX, eyePosY, eyePosZ;
    private float velX, velY, velZ;
    private float lookX, lookY, lookZ = -1.0f;
    private float bodyX, bodyY, bodyZ = -1.0f;
    private float cardDown = 0.5f, cardUp = 1.0f, cardNs = 0.8f, cardEw = 0.6f;

    private int worldTime = 6000;
    private int worldDay;
    private double accumTimeSec;
    private float frameTimeCounter;
    private float frameTime = 1.0f / 60.0f;
    private int frameCounter;
    private float sunAngle = 0.25f;
    private float shadowAngle = 0.25f;
    private float rainStrength;
    private float wetness;
    private float thunderStrength;
    private int isEyeInWater;
    private int eyeBrightBlock;
    private int eyeBrightSky = 240;
    private float eyeBrightSmoothBlock;
    private float eyeBrightSmoothSky = 240.0f;
    private float near = Z_NEAR;
    private float far = 192.0f;
    private float viewWidth = 1920.0f;
    private float viewHeight = 1080.0f;
    private float aspectRatio = 1920.0f / 1080.0f;
    private float screenBrightness = 1.0f;
    private float nightVision;
    private float blindness;
    private float darknessFactor;
    private float darknessLightFactor;
    public float fogR = 0.75f, fogG = 0.85f, fogB = 1.0f;
    public float skyR = 0.47f, skyG = 0.65f, skyB = 1.0f;
    private float fogStart = 128.0f;
    private float fogEnd = 192.0f;
    private float fogDensity = 0.005f;
    private int fogMode = GL_LINEAR_FOG;
    private int fogShape;
    private int heldBlockLightValue;
    private int heldBlockLightValue2;
    private int heldItemId = -1;
    private int heldItemId2 = -1;
    private int moonPhase;
    private float centerDepthTarget = 0.95f;
    private float centerDepthSmooth = 0.95f;
    private float eyeAltitude = 64.0f;
    private int biome = 1; // plains
    private int biomeCategory = 5; // CAT_PLAINS
    private int biomePrecipitation = 1; // PPT_RAIN
    private float rainfall = 0.4f;
    private float temperature = 0.8f;
    private int atlasW = 1024;
    private int atlasH = 1024;
    private float cloudHeight = 192.0f;
    private int bedrockLevel = -64;
    private int heightLimit = 384;
    private int logicalHeightLimit = 384;
    private boolean hasCeiling;
    private boolean hasSkylight = true;
    private float ambientLight;
    private float endFlashIntensity;
    private boolean isRightHanded = true;
    private boolean isElytraFlying;
    private boolean hideGui;
    private boolean isAlive = true;
    private boolean isBurning;
    private boolean isHurt;
    private boolean isInLava;
    private boolean isInWater;
    private boolean isInvisible;
    private boolean isOnGround = true;
    private boolean isRiding;
    private boolean isSneaking;
    private boolean isSprinting;
    private boolean isWet;
    private boolean isFirstPerson = true;
    private boolean isSpectator;
    private boolean isGlowing;
    private boolean isSwimming;
    private float health = 20.0f;
    private float maxHealth = 20.0f;
    private float currentPlayerHealth = 1.0f;
    private float currentPlayerHunger = 1.0f;
    private float currentPlayerAir = 1.0f;
    private float currentPlayerArmor;
    private float hunger = 20.0f;
    private float air = 300.0f;
    private float maxAir = 300.0f;
    private float armor;
    private float absorption;
    private float shadowFadeBuiltin = 1.0f;

    // Temporal tracking.
    private boolean historyReady;
    private long lastFrameNs;
    private ClientLevel prevLevel;
    private int prevDimension = Integer.MIN_VALUE;
    private int rngState = 0x6D2B_79F5;
    private long frameEpoch = 1L;

    // Custom uniform program & zero-alloc evaluation storage.
    private int customCount;
    private String[] customNames = new String[0];
    private int[] customTypeTags = new int[0];
    private boolean[] customIsVar = new boolean[0];
    private ExprNode[] customExprs = new ExprNode[0];
    private int[] customEvalOrder = new int[0];
    private float[] customFloats = new float[0]; // customCount * 4
    private int[] customWords = new int[0];      // customCount * 4 (std140-ready)
    private long[] bsuvEpoch = new long[0];      // frameEpoch when overridden by BSUV
    private float[] smoothValues = new float[0];
    private boolean[] smoothInit = new boolean[0];
    private final Map<String, Integer> customNameToIdx = new HashMap<>();
    private final Long2IntOpenHashMap customHashToIdx = new Long2IntOpenHashMap();
    private final float[] evalStack = new float[MAX_EVAL_SLOTS * 4];
    private List<String> customCompileErrors = List.of();
    private int customParsedCount;
    private int customLastEvalCount;
    private final BszpBundle.BsuvVisitor bsuvVisitor = this::acceptBsuvEntry;

    // Scratch.
    private final float[] mat16 = new float[16];
    private final float[] mat9 = new float[9];
    private final Matrix4f rotScratch = new Matrix4f();
    private BlockPos.MutableBlockPos eyeBlockScratch;

    public BloodstreamZipUniforms() {
        customHashToIdx.defaultReturnValue(-1);
        for (int i = 0; i < 8; i++) {
            textureMatrices[i] = new Matrix4f();
        }
        // OptiFine/Iris lightmap matrix: translate(1/32) * scale(1/256).
        textureMatrices[1].identity()
            .translate(1.0f / 32.0f, 1.0f / 32.0f, 1.0f / 32.0f)
            .scale(1.0f / 256.0f, 1.0f / 256.0f, 1.0f / 256.0f);
        setSyntheticDefaults(1920, 1080);
    }

    /** Configures header directives and compiles all {@code custom_uniforms} from {@code bundle}. */
    public CustomUniformReport configure(BszpBundle bundle) {
        BszpBundle.Header h = bundle.header();
        this.shadowMapRes = h.shadowMapRes() > 0 ? Math.max(64, h.shadowMapRes()) : 1024;
        this.shadowDistance = h.shadowDistance() > 1.0f ? h.shadowDistance() : 160.0f;
        this.sunPathRotationDeg = h.sunPathRotationDeg();
        this.shadowIntervalSize = h.shadowIntervalSize();
        this.wetnessHalflife = Math.max(0.0f, h.wetnessHalflife());
        this.drynessHalflife = Math.max(0.0f, h.drynessHalflife());
        this.eyeBrightnessHalflife = Math.max(0.0f, h.eyeBrightnessHalflife());
        this.centerDepthHalflife = Math.max(0.0f, h.centerDepthHalflife());
        compileCustomUniforms(bundle.customUniforms());
        resetHistory();
        return lastCustomUniformReport();
    }

    /** Resets temporal matrices, smoothing states, and {@code BSUV} overrides. */
    public void resetHistory() {
        historyReady = false;
        lastFrameNs = 0L;
        prevLevel = null;
        prevDimension = Integer.MIN_VALUE;
        Arrays.fill(smoothInit, false);
        Arrays.fill(smoothValues, 0.0f);
        Arrays.fill(bsuvEpoch, 0L);
    }

    /** Populates realistic offline defaults (useful for validation and unit tests without a JVM world). */
    public void setSyntheticDefaults(int width, int height) {
        this.viewWidth = Math.max(1, width);
        this.viewHeight = Math.max(1, height);
        this.aspectRatio = this.viewWidth / this.viewHeight;
        this.near = Z_NEAR;
        this.far = 192.0f;
        this.gbufferProjection.setPerspective((float) Math.toRadians(70.0), aspectRatio, near, far, false);
        this.gbufferProjectionInverse.set(gbufferProjection).invert();
        this.gbufferModelView.identity();
        this.gbufferModelViewInverse.identity();
        this.gbufferPreviousProjection.set(gbufferProjection);
        this.gbufferPreviousModelView.set(gbufferModelView);
        this.camX = 12.5; this.camY = 72.62; this.camZ = -34.25;
        this.prevCamX = 12.4; this.prevCamY = 72.62; this.prevCamZ = -34.20;
        this.camBlockX = 12; this.camBlockY = 72; this.camBlockZ = -35;
        this.camFractX = 0.5f; this.camFractY = 0.62f; this.camFractZ = 0.75f;
        this.eyeAltitude = (float) camY;
        this.worldTime = 6000;
        this.worldDay = 1;
        this.frameTime = 1.0f / 60.0f;
        this.frameTimeCounter = 12.5f;
        this.frameCounter = 42;
        this.sunAngle = 0.25f;
        this.shadowAngle = 0.25f;
        this.eyeBrightBlock = 0;
        this.eyeBrightSky = 240;
        this.eyeBrightSmoothBlock = 0.0f;
        this.eyeBrightSmoothSky = 240.0f;
        this.biome = 1;
        this.biomeCategory = 5;
        this.biomePrecipitation = 1;
        this.endFlashIntensity = 0.0f;
        updateCelestialAndShadow(0.0f);
    }

    public void setCenterDepthSample(float depth01) {
        if (Float.isFinite(depth01)) {
            this.centerDepthTarget = clamp01(depth01);
        }
    }

    public float shadowDistance() { return shadowDistance; }
    public int shadowMapRes() { return shadowMapRes; }
    public float far() { return far; }
    public int moonPhase() { return moonPhase; }
    public float rainStrength() { return rainStrength; }
    public float frameTime() { return frameTime; }

    /**
     * Applies a validated {@code BSUV} v1 frame packet from the Blood runtime with zero heap
     * allocations. Matching entries override the built-in expression evaluator for the current
     * (and immediately upcoming) frame.
     *
     * @return number of entries parsed from the packet.
     */
    public int applyBsuv(ByteBuffer bsuvPacket) {
        if (bsuvPacket == null || customCount == 0) {
            return bsuvPacket == null ? 0 : BszpBundle.forEachBsuv(bsuvPacket, bsuvVisitor);
        }
        return BszpBundle.forEachBsuv(bsuvPacket, bsuvVisitor);
    }

    private void acceptBsuvEntry(
        long nameHash, int typeTag, int laneCount, int l0, int l1, int l2, int l3
    ) {
        int idx = customHashToIdx.get(nameHash);
        if (idx < 0 || customTypeTags[idx] != typeTag) {
            return;
        }
        int base = idx << 2;
        customWords[base] = l0;
        customWords[base + 1] = l1;
        customWords[base + 2] = l2;
        customWords[base + 3] = l3;
        if (typeTag == BszpBundle.TYPE_INT || typeTag == BszpBundle.TYPE_BOOL) {
            customFloats[base] = l0;
            customFloats[base + 1] = 0.0f;
            customFloats[base + 2] = 0.0f;
            customFloats[base + 3] = 0.0f;
        } else {
            customFloats[base] = safeFloat(Float.intBitsToFloat(l0));
            customFloats[base + 1] = laneCount > 1 ? safeFloat(Float.intBitsToFloat(l1)) : 0.0f;
            customFloats[base + 2] = laneCount > 2 ? safeFloat(Float.intBitsToFloat(l2)) : 0.0f;
            customFloats[base + 3] = laneCount > 3 ? safeFloat(Float.intBitsToFloat(l3)) : 0.0f;
        }
        // Valid for both the current frame (if called after updateFrame) and next updateFrame.
        bsuvEpoch[idx] = frameEpoch + 1L;
    }

    /**
     * Updates all frame-level uniforms from live Minecraft {@code 26.4.1} render state and evaluates
     * custom uniforms.
     *
     * @return {@code true} if temporal history remained valid (no resize/world-change/teleport).
     */
    public boolean updateFrame(
        Minecraft mc,
        LevelRenderState lrs,
        int w,
        int h,
        int atlasWidth,
        int atlasHeight,
        Matrix4fc capturedProjOrNull,
        boolean resized
    ) {
        frameEpoch++;
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        GameRenderState grs = mc.gameRenderer.gameRenderState();
        OptionsRenderState opts = grs.optionsRenderState;
        LightmapRenderState lm = grs.lightmapRenderState;
        CameraRenderState cam = lrs.cameraRenderState;
        SkyRenderState sky = lrs.skyRenderState;

        long nowNs = System.nanoTime();
        float dt = (lastFrameNs != 0L && nowNs > lastFrameNs)
            ? Math.min(0.25f, (float) ((nowNs - lastFrameNs) * 1.0e-9))
            : (1.0f / 60.0f);
        lastFrameNs = nowNs;
        this.frameTime = dt;
        this.accumTimeSec = (this.accumTimeSec + dt) % 3600.0;
        this.frameTimeCounter = (float) this.accumTimeSec;

        this.viewWidth = Math.max(1, w);
        this.viewHeight = Math.max(1, h);
        this.aspectRatio = this.viewWidth / this.viewHeight;
        this.atlasW = Math.max(1, atlasWidth);
        this.atlasH = Math.max(1, atlasHeight);

        Vec3 cp = cam.pos;
        this.camX = cp.x;
        this.camY = cp.y;
        this.camZ = cp.z;
        this.camBlockX = (int) Math.floor(camX);
        this.camBlockY = (int) Math.floor(camY);
        this.camBlockZ = (int) Math.floor(camZ);
        this.camFractX = (float) (camX - camBlockX);
        this.camFractY = (float) (camY - camBlockY);
        this.camFractZ = (float) (camZ - camBlockZ);
        this.eyeAltitude = (float) camY;

        this.dimension = classifyDimension(level);
        double dcx = camX - prevCamX;
        double dcy = camY - prevCamY;
        double dcz = camZ - prevCamZ;
        boolean teleported = !historyReady || (dcx * dcx + dcy * dcy + dcz * dcz) > TELEPORT_DIST_SQ;
        boolean worldChanged = level != prevLevel || dimension != prevDimension;
        boolean historyValid = historyReady && !resized && !worldChanged && !teleported;

        // Convert vanilla reversed-Z [1..0] projection to classic OpenGL [-1, 1]: z_gl = w - 2 * z_rev.
        Matrix4fc srcProj = capturedProjOrNull != null ? capturedProjOrNull : cam.projectionMatrix;
        reverseZToGlProjection(srcProj, gbufferProjection);
        gbufferProjectionInverse.set(gbufferProjection).invert();
        gbufferModelView.set(cam.viewRotationMatrix);
        gbufferModelViewInverse.set(gbufferModelView).invert();

        if (!historyValid) {
            gbufferPreviousProjection.set(gbufferProjection);
            gbufferPreviousModelView.set(gbufferModelView);
            prevCamX = camX;
            prevCamY = camY;
            prevCamZ = camZ;
            Arrays.fill(smoothInit, false);
        }

        // Camera look/body vectors in world space.
        lookX = -gbufferModelViewInverse.m20();
        lookY = -gbufferModelViewInverse.m21();
        lookZ = -gbufferModelViewInverse.m22();
        bodyX = lookX;
        bodyY = 0.0f;
        bodyZ = lookZ;
        float bLen = (float) Math.sqrt(bodyX * bodyX + bodyZ * bodyZ);
        if (bLen > 1.0e-5f) {
            bodyX /= bLen;
            bodyZ /= bLen;
        }

        // Time & celestial angles (OptiFine/Iris: sunAngle 0=sunrise, 0.25=noon, 0.5=sunset, 0.75=midnight).
        long clock = Mc264WeatherControl.effectiveDayTime(level);
        this.worldTime = (int) Math.floorMod(clock, 24000L);
        this.worldDay = (int) Math.floorDiv(clock, 24000L);
        float celestialRad = sky != null ? sky.sunAngle : ((worldTime - 6000.0f) / 24000.0f) * TWO_PI;
        float celestial = posFrac(celestialRad / TWO_PI);
        this.sunAngle = celestial < 0.75f ? celestial + 0.25f : celestial - 0.75f;
        this.shadowAngle = sunAngle < 0.5f ? sunAngle : sunAngle - 0.5f;
        this.moonPhase = (sky != null && sky.moonPhase != null) ? sky.moonPhase.index() : 0;
        this.endFlashIntensity = sky != null ? Math.max(0.0f, sky.endFlashIntensity) : 0.0f;
        updateCelestialAndShadow(celestialRad);

        // Weather & smoothing.
        float pt = lrs.worldPartialTicks;
        this.rainStrength = clamp01(Mc264WeatherControl.onRenderRainLevel(level, pt));
        this.thunderStrength = clamp01(Mc264WeatherControl.onRenderThunderLevel(level, pt));
        if (!historyReady || worldChanged) {
            this.wetness = this.rainStrength;
        } else {
            float hl = rainStrength > wetness ? wetnessHalflife : drynessHalflife;
            this.wetness = smoothHalflife(wetness, rainStrength, dt, hl);
        }

        // Eye brightness (0..240).
        if (eyeBlockScratch == null) eyeBlockScratch = new BlockPos.MutableBlockPos();
        eyeBlockScratch.set(camBlockX, camBlockY, camBlockZ);
        this.eyeBrightBlock = Math.max(0, Math.min(240, level.getBrightness(LightLayer.BLOCK, eyeBlockScratch) * 16));
        this.eyeBrightSky = Math.max(0, Math.min(240, level.getBrightness(LightLayer.SKY, eyeBlockScratch) * 16));
        if (!historyReady || worldChanged || teleported) {
            this.eyeBrightSmoothBlock = eyeBrightBlock;
            this.eyeBrightSmoothSky = eyeBrightSky;
            this.centerDepthSmooth = centerDepthTarget;
        } else {
            this.eyeBrightSmoothBlock = smoothHalflife(eyeBrightSmoothBlock, eyeBrightBlock, dt, eyeBrightnessHalflife);
            this.eyeBrightSmoothSky = smoothHalflife(eyeBrightSmoothSky, eyeBrightSky, dt, eyeBrightnessHalflife);
            this.centerDepthSmooth = smoothHalflife(centerDepthSmooth, centerDepthTarget, dt, centerDepthHalflife);
        }

        // Near/far & fog/sky colors (sRGB [0, 1] per OptiFine/Iris convention).
        this.near = Z_NEAR;
        this.far = Math.max(16.0f, opts.renderDistance * 16.0f);
        this.isEyeInWater = mapFogType(cam.fogType);
        this.isFirstPerson = cam.isFirstPerson;
        this.cloudHeight = Float.isFinite(lrs.cloudHeight) ? lrs.cloudHeight : 192.0f;
        this.bedrockLevel = level.getMinY();
        this.heightLimit = Math.max(16, level.getMaxY() - level.getMinY() + 1);
        this.logicalHeightLimit = this.heightLimit;
        DimensionType dimType = level.dimensionType();
        this.hasCeiling = dimType != null && dimType.hasCeiling();
        this.hasSkylight = dimType == null || dimType.hasSkyLight();
        this.ambientLight = hasSkylight ? 0.0f : 0.1f;

        Vector3fc sc = sky != null ? sky.skyColor : null;
        if (sc != null) {
            this.skyR = clamp01(sc.x());
            this.skyG = clamp01(sc.y());
            this.skyB = clamp01(sc.z());
        }
        FogData fd = cam.fogData;
        if (fd != null) {
            Vector4f fc = fd.color;
            if (fc != null) {
                this.fogR = clamp01(fc.x);
                this.fogG = clamp01(fc.y);
                this.fogB = clamp01(fc.z);
            } else {
                this.fogR = skyR; this.fogG = skyG; this.fogB = skyB;
            }
            float fs = Math.min(fd.environmentalStart, fd.renderDistanceStart);
            float fe = Math.min(fd.environmentalEnd, fd.renderDistanceEnd);
            this.fogStart = Float.isFinite(fs) ? fs : far * 0.75f;
            this.fogEnd = Float.isFinite(fe) ? Math.max(this.fogStart + 0.01f, fe) : far;
        } else {
            this.fogR = skyR; this.fogG = skyG; this.fogB = skyB;
            this.fogStart = far * 0.75f;
            this.fogEnd = far;
        }
        this.fogMode = isEyeInWater == 0 ? GL_LINEAR_FOG : GL_EXP_FOG;
        this.fogDensity = isEyeInWater == 1 ? 0.05f : (isEyeInWater == 2 ? 2.0f : (isEyeInWater == 3 ? 1.0f : 0.005f));
        this.fogShape = 0;

        // Cardinal lighting.
        CardinalLighting card = level.cardinalLighting();
        this.cardDown = card != null ? card.down() : (dimension == 1 ? 0.9f : 0.5f);
        this.cardUp = card != null ? card.up() : (dimension == 1 ? 0.9f : 1.0f);
        this.cardNs = card != null ? card.north() : 0.8f;
        this.cardEw = card != null ? card.east() : 0.6f;

        // Options & status effects.
        this.screenBrightness = (mc.options != null && mc.options.gamma() != null)
            ? clamp01(mc.options.gamma().get().floatValue())
            : (lm != null ? clamp01(lm.brightness) : 1.0f);
        this.hideGui = grs.guiRenderState != null && grs.guiRenderState.isHudHidden;
        this.nightVision = lm != null ? clamp01(lm.nightVisionEffectIntensity) : 0.0f;
        this.darknessFactor = lm != null ? clamp01(lm.darknessEffectScale) : 0.0f;
        this.darknessLightFactor = this.darknessFactor;
        this.blindness = 0.0f;

        if (player != null) {
            MobEffectInstance blind = player.getEffect(MobEffects.BLINDNESS);
            if (blind != null) {
                this.blindness = blind.isInfiniteDuration() ? 1.0f : clamp01(blind.getDuration() / 20.0f);
            }
            Vec3 ep = player.getEyePosition(pt);
            this.eyePosX = (float) ep.x;
            this.eyePosY = (float) ep.y;
            this.eyePosZ = (float) ep.z;
            this.relEyeX = (float) (ep.x - camX);
            this.relEyeY = (float) (ep.y - camY);
            this.relEyeZ = (float) (ep.z - camZ);
            Vec3 dm = player.getDeltaMovement();
            this.velX = (float) dm.x;
            this.velY = (float) dm.y;
            this.velZ = (float) dm.z;
            this.heldBlockLightValue = itemLightEmission(player.getMainHandItem());
            this.heldBlockLightValue2 = itemLightEmission(player.getOffhandItem());
            this.heldItemId = -1;
            this.heldItemId2 = -1;
            this.isRightHanded = player.getMainArm() == HumanoidArm.RIGHT;
            this.isElytraFlying = player.isFallFlying();
            this.isAlive = player.isAlive();
            this.isBurning = player.isOnFire();
            this.isHurt = player.hurtTime > 0;
            this.isInLava = player.isInLava();
            this.isInWater = player.isInWater();
            this.isInvisible = player.isInvisible();
            this.isOnGround = player.onGround();
            this.isRiding = player.isPassenger();
            this.isSneaking = player.isCrouching();
            this.isSprinting = player.isSprinting();
            this.isWet = player.isInWaterOrRain();
            this.isSpectator = player.isSpectator();
            this.isSwimming = player.isSwimming();
            this.isGlowing = false;
            this.health = player.getHealth();
            this.maxHealth = Math.max(1.0f, player.getMaxHealth());
            boolean canBeHurt = mc.gameMode != null && mc.gameMode.canHurtPlayer();
            this.currentPlayerHealth = canBeHurt ? clamp01(this.health / this.maxHealth) : -1.0f;
            this.hunger = player.getFoodData() != null ? player.getFoodData().getFoodLevel() : 20.0f;
            this.air = player.getAirSupply();
            this.maxAir = Math.max(1, player.getMaxAirSupply());
            this.armor = player.getArmorValue();
            this.currentPlayerHunger = canBeHurt ? clamp01(this.hunger / MAX_PLAYER_HUNGER) : -1.0f;
            this.currentPlayerAir = canBeHurt ? clamp01(this.air / this.maxAir) : -1.0f;
            this.currentPlayerArmor = canBeHurt ? clamp01(this.armor / MAX_PLAYER_ARMOR) : -1.0f;
            this.absorption = player.getAbsorptionAmount();
        } else {
            this.eyePosX = (float) camX;
            this.eyePosY = (float) camY;
            this.eyePosZ = (float) camZ;
            this.relEyeX = 0.0f; this.relEyeY = 0.0f; this.relEyeZ = 0.0f;
            this.velX = 0.0f; this.velY = 0.0f; this.velZ = 0.0f;
            this.heldBlockLightValue = 0;
            this.heldBlockLightValue2 = 0;
            this.currentPlayerHealth = -1.0f;
            this.currentPlayerHunger = -1.0f;
            this.currentPlayerAir = -1.0f;
            this.currentPlayerArmor = -1.0f;
        }

        // Biome IDs matching packages/core/glsl/expr.blood.
        Holder<Biome> bh = level.getBiome(camBlockX, camBlockY, camBlockZ);
        Biome b = bh != null ? bh.value() : null;
        if (b != null) {
            this.temperature = b.getBaseTemperature();
            if (eyeBlockScratch == null) eyeBlockScratch = new BlockPos.MutableBlockPos();
            Biome.Precipitation ppt = b.getPrecipitationAt(eyeBlockScratch, level.getSeaLevel());
            this.biomePrecipitation = ppt == Biome.Precipitation.SNOW ? 2 : (ppt == Biome.Precipitation.RAIN ? 1 : 0);
            this.rainfall = b.hasPrecipitation() ? 0.5f : 0.0f;
        } else {
            this.temperature = 0.8f;
            this.biomePrecipitation = 1;
            this.rainfall = 0.4f;
        }
        String biomeName = bh != null ? bh.getRegisteredName() : "minecraft:plains";
        this.biome = lookupBiomeId(biomeName);
        this.biomeCategory = lookupBiomeCategory(biomeName, dimension);

        evaluateCustomUniforms(dt);

        this.prevLevel = level;
        this.prevDimension = dimension;
        return historyValid;
    }

    /** Advances previous-frame matrices, camera position, and {@code frameCounter} after a frame. */
    public void endFrame() {
        gbufferPreviousProjection.set(gbufferProjection);
        gbufferPreviousModelView.set(gbufferModelView);
        prevCamX = camX;
        prevCamY = camY;
        prevCamZ = camZ;
        historyReady = true;
        frameCounter = (frameCounter + 1) % FRAME_COUNTER_WRAP;
    }

    /** Converts a reversed-Z {@code [1..0]} projection matrix to classic OpenGL {@code [-1, 1]}. */
    public static void reverseZToGlProjection(Matrix4fc revZ, Matrix4f outGl) {
        outGl.set(revZ);
        outGl.m02(revZ.m03() - 2.0f * revZ.m02());
        outGl.m12(revZ.m13() - 2.0f * revZ.m12());
        outGl.m22(revZ.m23() - 2.0f * revZ.m22());
        outGl.m32(revZ.m33() - 2.0f * revZ.m32());
    }

    private void updateCelestialAndShadow(float celestialRad) {
        float rotRad = (float) Math.toRadians(sunPathRotationDeg);
        float cosR = (float) Math.cos(rotRad);
        float sinR = (float) Math.sin(rotRad);
        float sinA = (float) Math.sin(celestialRad);
        float cosA = (float) Math.cos(celestialRad);

        // Matches OptiFine/Iris: RotY(-90) * RotZ(sunPathRotation) * RotX(celestialRad) * (0, 1, 0).
        sunWorldX = -sinA;
        sunWorldY = cosA * cosR;
        sunWorldZ = -cosA * sinR;
        float sInv = invLen(sunWorldX, sunWorldY, sunWorldZ);
        sunWorldX *= sInv; sunWorldY *= sInv; sunWorldZ *= sInv;
        moonWorldX = -sunWorldX;
        moonWorldY = -sunWorldY;
        moonWorldZ = -sunWorldZ;

        boolean useSun = sunAngle < 0.5f;
        float slX = useSun ? sunWorldX : moonWorldX;
        float slY = useSun ? sunWorldY : moonWorldY;
        float slZ = useSun ? sunWorldZ : moonWorldZ;
        float lightAng = useSun ? celestialRad : (celestialRad + (float) Math.PI);
        if (dimension == 2) {
            lightAng = 0.35f;
            float sa = (float) Math.sin(lightAng);
            float ca = (float) Math.cos(lightAng);
            slX = -sa; slY = ca * cosR; slZ = -ca * sinR;
        }
        this.shadowFadeBuiltin = dimension == 1 ? 0.0f : clamp01(1.0f - (Math.abs(Math.abs(sunAngle - 0.5f) - 0.25f) - 0.23f) * 100.0f);

        // View-space length-100 directions (pure rotation, w = 0).
        transformDir100(gbufferModelView, sunWorldX, sunWorldY, sunWorldZ, sunPosition);
        transformDir100(gbufferModelView, moonWorldX, moonWorldY, moonWorldZ, moonPosition);
        transformDir100(gbufferModelView, slX, slY, slZ, shadowLightPosition);
        transformDir100(gbufferModelView, 0.0f, 1.0f, 0.0f, upPosition);

        // Shadow rotation R = RotX(+90) * RotX(-lightAng) * RotZ(-sunPathRot) * RotY(+90)
        // so R * shadowLightWorld == (0, 0, +1).
        rotScratch.identity()
            .rotateX((float) (Math.PI * 0.5) - lightAng)
            .rotateZ(-rotRad)
            .rotateY((float) (Math.PI * 0.5));

        shadowBxX = rotScratch.m00(); shadowBxY = rotScratch.m10(); shadowBxZ = rotScratch.m20();
        shadowByX = rotScratch.m01(); shadowByY = rotScratch.m11(); shadowByZ = rotScratch.m21();
        shadowBzX = rotScratch.m02(); shadowBzY = rotScratch.m12(); shadowBzZ = rotScratch.m22();

        double interval = shadowIntervalSize > 0.0001f
            ? shadowIntervalSize
            : (2.0 * shadowDistance) / Math.max(1, shadowMapRes);
        double camLx = camX * shadowBxX + camY * shadowBxY + camZ * shadowBxZ;
        double camLy = camX * shadowByX + camY * shadowByY + camZ * shadowByZ;
        double camLz = camX * shadowBzX + camY * shadowBzY + camZ * shadowBzZ;
        shadowSnapOffX = (float) (camLx - Math.round(camLx / interval) * interval);
        shadowSnapOffY = (float) (camLy - Math.round(camLy / interval) * interval);
        shadowSnapOffZ = (float) (camLz - Math.round(camLz / interval) * interval);

        // Classic OptiFine/Iris shadowModelView & GL [-1, 1] shadowProjection.
        shadowModelView.identity()
            .translate(shadowSnapOffX, shadowSnapOffY, shadowSnapOffZ - 100.0f)
            .mul(rotScratch);
        shadowModelViewInverse.set(shadowModelView).invert();

        float half = Math.max(16.0f, shadowDistance);
        shadowProjection.setOrtho(-half, half, -half, half, 0.05f, 256.0f, false);
        shadowProjectionInverse.set(shadowProjection).invert();
    }

    private static void transformDir100(Matrix4fc mv, float x, float y, float z, Vector3f out) {
        float vx = mv.m00() * x + mv.m10() * y + mv.m20() * z;
        float vy = mv.m01() * x + mv.m11() * y + mv.m21() * z;
        float vz = mv.m02() * x + mv.m12() * y + mv.m22() * z;
        float s = invLen(vx, vy, vz) * 100.0f;
        out.set(vx * s, vy * s, vz * s);
    }

    /** Compiles a {@code std140} block layout (UBO or push constant) for fast per-frame writes. */
    public CompiledBlock compileBlock(List<BszpBundle.UniformField> fields, int byteSize) {
        byte[] tmpl = new byte[byteSize];
        ByteBuffer tb = ByteBuffer.wrap(tmpl).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int n = fields.size();
        int[] slotIds = new int[n];
        int[] cIdx = new int[n];
        int[] tags = new int[n];
        int[] offs = new int[n];
        int[] sizes = new int[n];
        int[] elems = new int[n];
        int[] strides = new int[n];
        int[][] fogOffs = new int[n][];

        for (int i = 0; i < n; i++) {
            BszpBundle.UniformField f = fields.get(i);
            tags[i] = f.typeTag();
            offs[i] = f.offset();
            sizes[i] = f.size();
            elems[i] = f.elemCount();
            strides[i] = f.stride();
            cIdx[i] = -1;

            if (f.offset() < 0 || f.size() < 0 || (long) f.offset() + f.size() > byteSize) {
                warnUniformLayout(f.name(), f.typeTag(), f.size(), "out of block bounds (" + byteSize + ")");
                slotIds[i] = U_UNKNOWN;
                continue;
            }
            if (f.hasDefault()) {
                writeDefaultLiteral(tb, f.offset(), f.size(), f.typeTag(), f.defaultStr());
            }

            Integer ci = !f.isArray() ? customNameToIdx.get(f.name()) : null;
            if (ci != null && !customIsVar[ci] && customTypeTags[ci] == f.typeTag()) {
                int need = BszpBundle.customUniformLaneCount(f.typeTag()) * 4;
                if (need > 0 && f.size() >= need) {
                    slotIds[i] = U_CUSTOM;
                    cIdx[i] = ci;
                } else {
                    warnUniformLayout(f.name(), f.typeTag(), f.size(), "custom uniform requires " + need + " bytes");
                    slotIds[i] = U_UNKNOWN;
                }
                continue;
            }
            int sid = resolveBuiltinId(f.name());
            if (sid == U_UNKNOWN) {
                slotIds[i] = U_UNKNOWN;
                continue;
            }
            if (sid == U_MARROW_FOG) {
                if (f.isArray() || f.typeTag() != BszpBundle.TYPE_STRUCT) {
                    warnUniformLayout(f.name(), f.typeTag(), f.size(), "expected non-array struct");
                    slotIds[i] = U_UNKNOWN;
                    continue;
                }
                int[] mo = { -1, -1, -1, -1, -1 };
                for (BszpBundle.StructMember m : f.members()) {
                    if (m.isArray() || m.offset() < 0 || m.size() < 0) continue;
                    int slot;
                    int wantTag;
                    int need;
                    switch (m.name()) {
                        case "color" -> { slot = 0; wantTag = BszpBundle.TYPE_VEC4; need = 16; }
                        case "density" -> { slot = 1; wantTag = BszpBundle.TYPE_FLOAT; need = 4; }
                        case "start" -> { slot = 2; wantTag = BszpBundle.TYPE_FLOAT; need = 4; }
                        case "end" -> { slot = 3; wantTag = BszpBundle.TYPE_FLOAT; need = 4; }
                        case "scale" -> { slot = 4; wantTag = BszpBundle.TYPE_FLOAT; need = 4; }
                        default -> { continue; }
                    }
                    if (m.typeTag() == wantTag && m.size() >= need && (long) m.offset() + need <= f.size()) {
                        mo[slot] = f.offset() + m.offset();
                    } else {
                        warnUniformLayout(f.name() + "." + m.name(), m.typeTag(), m.size(),
                            "expected tag=" + wantTag + " size>=" + need);
                    }
                }
                fogOffs[i] = mo;
                slotIds[i] = U_MARROW_FOG;
                continue;
            }
            if (sid == U_MARROW_TEX_MAT) {
                if (f.typeTag() == BszpBundle.TYPE_MAT4 && f.size() >= 64) {
                    slotIds[i] = U_MARROW_TEX_MAT;
                } else {
                    warnUniformLayout(f.name(), f.typeTag(), f.size(), "expected mat4 with size>=64");
                    slotIds[i] = U_UNKNOWN;
                }
                continue;
            }
            int need = f.isArray() ? -1 : requiredBuiltinBytes(sid, f.typeTag());
            if (need < 0 || f.size() < need) {
                warnUniformLayout(f.name(), f.typeTag(), f.size(),
                    f.isArray() ? "unexpected array" : (need < 0 ? "incompatible typeTag" : "requires " + need + " bytes"));
                slotIds[i] = U_UNKNOWN;
                continue;
            }
            slotIds[i] = sid;
        }
        return new CompiledBlock(byteSize, tmpl, slotIds, cIdx, tags, offs, sizes, elems, strides, fogOffs);
    }

    /**
     * Returns the exact minimum byte width written by {@link #writeBlock} for a non-array builtin
     * uniform slot and {@code typeTag}, or {@code -1} when {@code typeTag} is incompatible.
     */
    private static int requiredBuiltinBytes(int sid, int tag) {
        return switch (sid) {
            case U_MARROW_MVP, U_MARROW_MVP_INV, U_MARROW_MV, U_MARROW_MV_INV,
                 U_MARROW_PROJ, U_MARROW_PROJ_INV, U_TEX_MAT_SINGLE,
                 U_GBUF_PROJ, U_GBUF_PROJ_INV, U_GBUF_MV, U_GBUF_MV_INV,
                 U_GBUF_PREV_PROJ, U_GBUF_PREV_MV,
                 U_SHADOW_MV, U_SHADOW_MV_INV, U_SHADOW_PROJ, U_SHADOW_PROJ_INV ->
                tag == BszpBundle.TYPE_MAT4 ? 64 : -1;
            case U_MARROW_NORMAL ->
                tag == BszpBundle.TYPE_MAT3 ? 48 : -1;
            case U_MARROW_CAM_OFFSET, U_MARROW_CARDINAL, U_ENTITY_COLOR, U_COLOR_MODULATOR ->
                tag == BszpBundle.TYPE_VEC4 ? 16 : -1;
            case U_MARROW_CAM_BLOCK ->
                tag == BszpBundle.TYPE_IVEC4 ? 16 : -1;
            case U_FOG_COLOR, U_SKY_COLOR, U_LIGHTNING_BOLT_POS ->
                tag == BszpBundle.TYPE_VEC4 ? 16 : (tag == BszpBundle.TYPE_VEC3 ? 12 : -1);
            case U_SUN_POS, U_MOON_POS, U_SHADOW_LIGHT_POS, U_UP_POS,
                 U_CAM_POS, U_PREV_CAM_POS, U_CAM_POS_FRACT, U_REL_EYE_POS,
                 U_EYE_POS, U_VELOCITY, U_PLAYER_LOOK, U_PLAYER_BODY, U_CHUNK_OFFSET ->
                (tag == BszpBundle.TYPE_VEC3 || tag == BszpBundle.TYPE_VEC4) ? 12 : -1;
            case U_CAM_POS_INT ->
                (tag == BszpBundle.TYPE_IVEC3 || tag == BszpBundle.TYPE_IVEC4) ? 12 : -1;
            case U_EYE_BRIGHTNESS, U_EYE_BRIGHTNESS_SMOOTH, U_ATLAS_SIZE ->
                (tag == BszpBundle.TYPE_VEC2 || tag == BszpBundle.TYPE_IVEC2 || tag == BszpBundle.TYPE_UVEC2) ? 8 : -1;
            default ->
                (tag == BszpBundle.TYPE_FLOAT || tag == BszpBundle.TYPE_INT
                    || tag == BszpBundle.TYPE_UINT || tag == BszpBundle.TYPE_BOOL) ? 4 : -1;
        };
    }

    private static void warnUniformLayout(String name, int tag, int size, String reason) {
        System.err.println("[bloodstream-zip] WARN: skipping uniform '" + name
            + "' (tag=" + tag + ", size=" + size + "): " + reason);
    }
    /** Writes a compiled {@code std140} block into {@code dst} at offset {@code baseOff} (zero-alloc). */
    public void writeBlock(ByteBuffer dst, int baseOff, CompiledBlock block, DrawContext dc) {
        if (block == null || block.byteSize == 0 || baseOff < 0 || (long) baseOff + block.byteSize > dst.limit()) {
            return;
        }
        dst.put(baseOff, block.defaultTemplate, 0, block.byteSize);
        int n = block.slotIds.length;
        for (int i = 0; i < n; i++) {
            int sid = block.slotIds[i];
            if (sid == U_UNKNOWN) {
                continue;
            }
            int off = baseOff + block.offsets[i];
            int tag = block.typeTags[i];
            switch (sid) {
                case U_CUSTOM -> {
                    int ci = block.customIdx[i];
                    int lanes = BszpBundle.customUniformLaneCount(tag);
                    int wb = ci << 2;
                    for (int l = 0; l < lanes; l++) {
                        dst.putInt(off + (l << 2), customWords[wb + l]);
                    }
                }
                case U_MARROW_MVP -> putMat4(dst, off, dc.mvp);
                case U_MARROW_MVP_INV -> { dc.ensureDerived(); putMat4(dst, off, dc.mvpInv); }
                case U_MARROW_MV -> putMat4(dst, off, dc.modelView);
                case U_MARROW_MV_INV -> { dc.ensureDerived(); putMat4(dst, off, dc.modelViewInv); }
                case U_MARROW_PROJ -> putMat4(dst, off, dc.projection);
                case U_MARROW_PROJ_INV -> { dc.ensureDerived(); putMat4(dst, off, dc.projectionInv); }
                case U_MARROW_NORMAL -> { dc.ensureDerived(); putMat3Std140(dst, off, dc.normalMat); }
                case U_MARROW_TEX_MAT -> {
                    int cnt = Math.min(8, Math.max(1, block.elemCounts[i]));
                    int stride = block.strides[i] > 0 ? block.strides[i] : 64;
                    for (int k = 0; k < cnt; k++) {
                        if ((long) k * stride + 64L <= block.sizes[i]) {
                            putMat4(dst, off + k * stride, textureMatrices[k]);
                        }
                    }
                }
                case U_TEX_MAT_SINGLE -> putMat4(dst, off, identityMat);
                case U_MARROW_FOG -> {
                    int[] mo = block.fogMemberOffsets[i];
                    if (mo != null) {
                        if (mo[0] >= 0) putVec4(dst, baseOff + mo[0], fogR, fogG, fogB, 1.0f);
                        if (mo[1] >= 0) dst.putFloat(baseOff + mo[1], fogDensity);
                        if (mo[2] >= 0) dst.putFloat(baseOff + mo[2], fogStart);
                        if (mo[3] >= 0) dst.putFloat(baseOff + mo[3], fogEnd);
                        if (mo[4] >= 0) dst.putFloat(baseOff + mo[4], 1.0f / Math.max(fogEnd - fogStart, 1.0e-4f));
                    }
                }
                case U_MARROW_CAM_BLOCK -> putIVec4(dst, off, camBlockX, camBlockY, camBlockZ, 0);
                case U_MARROW_CAM_OFFSET -> putVec4(dst, off, -camFractX, -camFractY, -camFractZ, 0.0f);
                case U_MARROW_CARDINAL -> putVec4(dst, off, cardDown, cardUp, cardNs, cardEw);
                case U_ALPHA_TEST_REF -> putScalar(dst, off, tag, dc.alphaTestRef);
                case U_GBUF_PROJ -> putMat4(dst, off, gbufferProjection);
                case U_GBUF_PROJ_INV -> putMat4(dst, off, gbufferProjectionInverse);
                case U_GBUF_MV -> putMat4(dst, off, gbufferModelView);
                case U_GBUF_MV_INV -> putMat4(dst, off, gbufferModelViewInverse);
                case U_GBUF_PREV_PROJ -> putMat4(dst, off, gbufferPreviousProjection);
                case U_GBUF_PREV_MV -> putMat4(dst, off, gbufferPreviousModelView);
                case U_SHADOW_MV -> putMat4(dst, off, shadowModelView);
                case U_SHADOW_MV_INV -> putMat4(dst, off, shadowModelViewInverse);
                case U_SHADOW_PROJ -> putMat4(dst, off, shadowProjection);
                case U_SHADOW_PROJ_INV -> putMat4(dst, off, shadowProjectionInverse);
                case U_SUN_POS -> putVec3(dst, off, sunPosition.x, sunPosition.y, sunPosition.z);
                case U_MOON_POS -> putVec3(dst, off, moonPosition.x, moonPosition.y, moonPosition.z);
                case U_SHADOW_LIGHT_POS -> putVec3(dst, off, shadowLightPosition.x, shadowLightPosition.y, shadowLightPosition.z);
                case U_UP_POS -> putVec3(dst, off, upPosition.x, upPosition.y, upPosition.z);
                case U_CAM_POS -> putVec3(dst, off, (float) camX, (float) camY, (float) camZ);
                case U_PREV_CAM_POS -> putVec3(dst, off, (float) prevCamX, (float) prevCamY, (float) prevCamZ);
                case U_CAM_POS_INT -> putIVec3(dst, off, camBlockX, camBlockY, camBlockZ);
                case U_CAM_POS_FRACT -> putVec3(dst, off, camFractX, camFractY, camFractZ);
                case U_REL_EYE_POS -> putVec3(dst, off, relEyeX, relEyeY, relEyeZ);
                case U_EYE_POS -> putVec3(dst, off, eyePosX, eyePosY, eyePosZ);
                case U_VELOCITY -> putVec3(dst, off, velX, velY, velZ);
                case U_PLAYER_LOOK -> putVec3(dst, off, lookX, lookY, lookZ);
                case U_PLAYER_BODY -> putVec3(dst, off, bodyX, bodyY, bodyZ);
                case U_WORLD_TIME -> putIntOrFloat(dst, off, tag, worldTime);
                case U_WORLD_DAY -> putIntOrFloat(dst, off, tag, worldDay);
                case U_FRAME_TIME_COUNTER -> putScalar(dst, off, tag, frameTimeCounter);
                case U_FRAME_TIME -> putScalar(dst, off, tag, frameTime);
                case U_FRAME_COUNTER -> putIntOrFloat(dst, off, tag, frameCounter);
                case U_SUN_ANGLE -> putScalar(dst, off, tag, sunAngle);
                case U_SHADOW_ANGLE -> putScalar(dst, off, tag, shadowAngle);
                case U_RAIN_STRENGTH -> putScalar(dst, off, tag, rainStrength);
                case U_WETNESS -> putScalar(dst, off, tag, wetness);
                case U_THUNDER_STRENGTH -> putScalar(dst, off, tag, thunderStrength);
                case U_IS_EYE_IN_WATER -> putIntOrFloat(dst, off, tag, isEyeInWater);
                case U_EYE_BRIGHTNESS -> putIVec2OrVec2(dst, off, tag, eyeBrightBlock, eyeBrightSky);
                case U_EYE_BRIGHTNESS_SMOOTH -> putIVec2OrVec2(dst, off, tag,
                    Math.round(eyeBrightSmoothBlock), Math.round(eyeBrightSmoothSky));
                case U_NEAR -> putScalar(dst, off, tag, near);
                case U_FAR -> putScalar(dst, off, tag, far);
                case U_VIEW_WIDTH -> putScalar(dst, off, tag, viewWidth);
                case U_VIEW_HEIGHT -> putScalar(dst, off, tag, viewHeight);
                case U_ASPECT_RATIO -> putScalar(dst, off, tag, aspectRatio);
                case U_SCREEN_BRIGHTNESS -> putScalar(dst, off, tag, screenBrightness);
                case U_NIGHT_VISION -> putScalar(dst, off, tag, nightVision);
                case U_BLINDNESS -> putScalar(dst, off, tag, blindness);
                case U_DARKNESS_FACTOR -> putScalar(dst, off, tag, darknessFactor);
                case U_DARKNESS_LIGHT_FACTOR -> putScalar(dst, off, tag, darknessLightFactor);
                case U_FOG_COLOR -> {
                    if (tag == BszpBundle.TYPE_VEC4) putVec4(dst, off, fogR, fogG, fogB, 1.0f);
                    else putVec3(dst, off, fogR, fogG, fogB);
                }
                case U_FOG_COLOR_ALPHA -> putScalar(dst, off, tag, 1.0f);
                case U_SKY_COLOR -> {
                    if (tag == BszpBundle.TYPE_VEC4) putVec4(dst, off, skyR, skyG, skyB, 1.0f);
                    else putVec3(dst, off, skyR, skyG, skyB);
                }
                case U_FOG_START -> putScalar(dst, off, tag, fogStart);
                case U_FOG_END -> putScalar(dst, off, tag, fogEnd);
                case U_FOG_DENSITY -> putScalar(dst, off, tag, fogDensity);
                case U_FOG_MODE -> putIntOrFloat(dst, off, tag, fogMode);
                case U_FOG_SHAPE -> putIntOrFloat(dst, off, tag, fogShape);
                case U_HELD_LIGHT -> putIntOrFloat(dst, off, tag, heldBlockLightValue);
                case U_HELD_LIGHT2 -> putIntOrFloat(dst, off, tag, heldBlockLightValue2);
                case U_HELD_ITEM -> putIntOrFloat(dst, off, tag, heldItemId);
                case U_HELD_ITEM2 -> putIntOrFloat(dst, off, tag, heldItemId2);
                case U_MOON_PHASE -> putIntOrFloat(dst, off, tag, moonPhase);
                case U_CENTER_DEPTH_SMOOTH -> putScalar(dst, off, tag, centerDepthSmooth);
                case U_EYE_ALTITUDE -> putScalar(dst, off, tag, eyeAltitude);
                case U_BIOME -> putIntOrFloat(dst, off, tag, biome);
                case U_BIOME_CATEGORY -> putIntOrFloat(dst, off, tag, biomeCategory);
                case U_BIOME_PRECIP -> putIntOrFloat(dst, off, tag, biomePrecipitation);
                case U_RAINFALL -> putScalar(dst, off, tag, rainfall);
                case U_TEMPERATURE -> putScalar(dst, off, tag, temperature);
                case U_ATLAS_SIZE -> putIVec2OrVec2(dst, off, tag, atlasW, atlasH);
                case U_RENDER_STAGE -> putIntOrFloat(dst, off, tag, dc.renderStage);
                case U_ENTITY_COLOR -> putVec4(dst, off, dc.entityColorR, dc.entityColorG, dc.entityColorB, dc.entityColorA);
                case U_ENTITY_ID -> putIntOrFloat(dst, off, tag, dc.entityId);
                case U_BLOCK_ENTITY_ID -> putIntOrFloat(dst, off, tag, dc.blockEntityId);
                case U_CURRENT_ITEM_ID -> putIntOrFloat(dst, off, tag, dc.currentRenderedItemId);
                case U_CHUNK_OFFSET -> putVec3(dst, off, dc.chunkOffX, dc.chunkOffY, dc.chunkOffZ);
                case U_CLOUD_HEIGHT -> putScalar(dst, off, tag, cloudHeight);
                case U_BEDROCK_LEVEL -> putIntOrFloat(dst, off, tag, bedrockLevel);
                case U_HEIGHT_LIMIT -> putIntOrFloat(dst, off, tag, heightLimit);
                case U_LOGICAL_HEIGHT_LIMIT -> putIntOrFloat(dst, off, tag, logicalHeightLimit);
                case U_HAS_CEILING -> putBool(dst, off, tag, hasCeiling);
                case U_HAS_SKYLIGHT -> putBool(dst, off, tag, hasSkylight);
                case U_AMBIENT_LIGHT -> putScalar(dst, off, tag, ambientLight);
                case U_END_FLASH -> putScalar(dst, off, tag, endFlashIntensity);
                case U_IS_RIGHT_HANDED -> putBool(dst, off, tag, isRightHanded);
                case U_IS_ELYTRA -> putBool(dst, off, tag, isElytraFlying);
                case U_HIDE_GUI -> putBool(dst, off, tag, hideGui);
                case U_COLOR_MODULATOR -> putVec4(dst, off, dc.colorModR, dc.colorModG, dc.colorModB, dc.colorModA);
                case U_PLAYER_MOOD -> putScalar(dst, off, tag, 0.0f);
                case U_CONST_MOOD -> putScalar(dst, off, tag, -1.0f);
                case U_CURRENT_COLOR_SPACE -> putIntOrFloat(dst, off, tag, 0);
                case U_SHADOW_FADE_BUILTIN -> putScalar(dst, off, tag, shadowFadeBuiltin);
                case U_IS_ALIVE -> putBool(dst, off, tag, isAlive);
                case U_IS_BURNING -> putBool(dst, off, tag, isBurning);
                case U_IS_HURT -> putBool(dst, off, tag, isHurt);
                case U_IS_IN_LAVA -> putBool(dst, off, tag, isInLava);
                case U_IS_IN_WATER -> putBool(dst, off, tag, isInWater);
                case U_IS_INVISIBLE -> putBool(dst, off, tag, isInvisible);
                case U_IS_ON_GROUND -> putBool(dst, off, tag, isOnGround);
                case U_IS_RIDING -> putBool(dst, off, tag, isRiding);
                case U_IS_SNEAKING -> putBool(dst, off, tag, isSneaking);
                case U_IS_SPRINTING -> putBool(dst, off, tag, isSprinting);
                case U_IS_WET -> putBool(dst, off, tag, isWet);
                case U_IS_FIRST_PERSON -> putBool(dst, off, tag, isFirstPerson);
                case U_IS_SPECTATOR -> putBool(dst, off, tag, isSpectator);
                case U_IS_GLOWING -> putBool(dst, off, tag, isGlowing);
                case U_IS_SWIMMING -> putBool(dst, off, tag, isSwimming);
                case U_HEALTH -> putScalar(dst, off, tag, health);
                case U_MAX_HEALTH -> putScalar(dst, off, tag, maxHealth);
                case U_CURRENT_PLAYER_HEALTH -> putScalar(dst, off, tag, currentPlayerHealth);
                case U_CURRENT_PLAYER_HUNGER -> putScalar(dst, off, tag, currentPlayerHunger);
                case U_CURRENT_PLAYER_AIR -> putScalar(dst, off, tag, currentPlayerAir);
                case U_CURRENT_PLAYER_ARMOR -> putScalar(dst, off, tag, currentPlayerArmor);
                case U_MAX_PLAYER_HUNGER -> putScalar(dst, off, tag, MAX_PLAYER_HUNGER);
                case U_MAX_PLAYER_ARMOR -> putScalar(dst, off, tag, MAX_PLAYER_ARMOR);
                case U_LIGHTNING_BOLT_POS -> {
                    if (tag == BszpBundle.TYPE_VEC4) putVec4(dst, off, 0.0f, 0.0f, 0.0f, 0.0f);
                    else putVec3(dst, off, 0.0f, 0.0f, 0.0f);
                }
                case U_HUNGER -> putScalar(dst, off, tag, hunger);
                case U_AIR -> putScalar(dst, off, tag, air);
                case U_MAX_AIR -> putScalar(dst, off, tag, maxAir);
                case U_ARMOR -> putScalar(dst, off, tag, armor);
                case U_ABSORPTION -> putScalar(dst, off, tag, absorption);
                case U_IS_REND_SHADOW -> putBool(dst, off, tag, dc.passKind == BszpBundle.KIND_SHADOW || dc.passKind == BszpBundle.KIND_SHADOW_COMP);
                case U_IS_REND_SKY -> putBool(dst, off, tag, dc.renderStage >= STAGE_SKY && dc.renderStage <= STAGE_VOID);
                case U_IS_REND_TERRAIN -> putBool(dst, off, tag, dc.renderStage >= STAGE_TERRAIN_SOLID && dc.renderStage <= STAGE_TERRAIN_CUTOUT);
                case U_IS_REND_ENTITIES -> putBool(dst, off, tag, dc.renderStage == STAGE_ENTITIES);
                case U_IS_REND_BLOCK_ENT -> putBool(dst, off, tag, dc.renderStage == STAGE_BLOCK_ENTITIES);
                case U_IS_REND_WATER -> putBool(dst, off, tag, dc.renderStage == STAGE_TERRAIN_TRANSLUCENT);
                case U_IS_REND_HAND -> putBool(dst, off, tag, dc.renderStage == STAGE_HAND_SOLID || dc.renderStage == STAGE_HAND_TRANSLUCENT);
                case U_IS_REND_WEATHER -> putBool(dst, off, tag, dc.renderStage == STAGE_RAIN_SNOW);
                case U_IS_REND_PARTICLES -> putBool(dst, off, tag, dc.renderStage == STAGE_PARTICLES);
                case U_IS_REND_CLOUDS -> putBool(dst, off, tag, dc.renderStage == STAGE_CLOUDS);
                case U_IS_REND_DEFERRED -> putBool(dst, off, tag, dc.passKind == BszpBundle.KIND_DEFERRED);
                case U_IS_REND_COMPOSITE -> putBool(dst, off, tag, dc.passKind == BszpBundle.KIND_COMPOSITE);
                case U_IS_REND_FINAL -> putBool(dst, off, tag, dc.passKind == BszpBundle.KIND_FINAL);
                case U_IS_REND_FALSE -> putBool(dst, off, tag, false);
                default -> { /* keep default template bytes */ }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Custom uniform expression compiler & zero-alloc evaluator
    // -------------------------------------------------------------------------

    /** Evaluates all compiled custom uniforms in topological order with zero heap allocations. */
    public int evaluateCustomUniforms(float dtSec) {
        float dt = Float.isFinite(dtSec) && dtSec >= 0.0f ? Math.min(dtSec, 1.0f) : (1.0f / 60.0f);
        int evaluated = 0;
        for (int oi = 0; oi < customEvalOrder.length; oi++) {
            int idx = customEvalOrder[oi];
            if (bsuvEpoch[idx] >= frameEpoch) {
                evaluated++;
                continue;
            }
            ExprNode node = customExprs[idx];
            if (node == null) {
                continue;
            }
            int lanes = evalNode(node, 0, dt);
            int base = idx << 2;
            int tag = customTypeTags[idx];
            float v0 = safeFloat(evalStack[0]);
            float v1 = lanes > 1 ? safeFloat(evalStack[1]) : v0;
            float v2 = lanes > 2 ? safeFloat(evalStack[2]) : v0;
            float v3 = lanes > 3 ? safeFloat(evalStack[3]) : v0;
            if (tag == BszpBundle.TYPE_INT) {
                int iv = (int) v0;
                customFloats[base] = iv;
                customFloats[base + 1] = 0.0f;
                customFloats[base + 2] = 0.0f;
                customFloats[base + 3] = 0.0f;
                customWords[base] = iv;
                customWords[base + 1] = 0;
                customWords[base + 2] = 0;
                customWords[base + 3] = 0;
            } else if (tag == BszpBundle.TYPE_BOOL) {
                int bv = v0 != 0.0f ? 1 : 0;
                customFloats[base] = bv;
                customFloats[base + 1] = 0.0f;
                customFloats[base + 2] = 0.0f;
                customFloats[base + 3] = 0.0f;
                customWords[base] = bv;
                customWords[base + 1] = 0;
                customWords[base + 2] = 0;
                customWords[base + 3] = 0;
            } else {
                int want = BszpBundle.customUniformLaneCount(tag);
                customFloats[base] = v0;
                customFloats[base + 1] = want > 1 ? v1 : 0.0f;
                customFloats[base + 2] = want > 2 ? v2 : 0.0f;
                customFloats[base + 3] = want > 3 ? v3 : 0.0f;
                customWords[base] = Float.floatToRawIntBits(customFloats[base]);
                customWords[base + 1] = Float.floatToRawIntBits(customFloats[base + 1]);
                customWords[base + 2] = Float.floatToRawIntBits(customFloats[base + 2]);
                customWords[base + 3] = Float.floatToRawIntBits(customFloats[base + 3]);
            }
            evaluated++;
        }
        this.customLastEvalCount = evaluated;
        return evaluated;
    }

    /** Copies the last evaluated 4-lane float value for {@code name} into {@code out4}. */
    public boolean getCustomUniformValue(String name, float[] out4) {
        Integer idx = customNameToIdx.get(name);
        if (idx == null) return false;
        int base = idx << 2;
        out4[0] = customFloats[base];
        out4[1] = customFloats[base + 1];
        out4[2] = customFloats[base + 2];
        out4[3] = customFloats[base + 3];
        return true;
    }

    public CustomUniformReport lastCustomUniformReport() {
        return new CustomUniformReport(customCount, customParsedCount, customLastEvalCount, customCompileErrors);
    }

    private void compileCustomUniforms(List<BszpBundle.CustomUniform> list) {
        int n = list.size();
        this.customCount = n;
        this.customNames = new String[n];
        this.customTypeTags = new int[n];
        this.customIsVar = new boolean[n];
        this.customExprs = new ExprNode[n];
        this.customFloats = new float[n * 4];
        this.customWords = new int[n * 4];
        this.bsuvEpoch = new long[n];
        this.customNameToIdx.clear();
        this.customHashToIdx.clear();

        for (int i = 0; i < n; i++) {
            BszpBundle.CustomUniform cu = list.get(i);
            customNames[i] = cu.name();
            customTypeTags[i] = cu.typeTag();
            customIsVar[i] = cu.isVariable();
            customNameToIdx.put(cu.name(), i);
            if (!cu.isVariable()) {
                customHashToIdx.put(Xxh64.hash(cu.name(), 0L), i);
            }
        }

        List<String> errs = new ArrayList<>();
        int[] smoothCounter = { 0 };
        int parsed = 0;
        List<List<Integer>> deps = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            BszpBundle.CustomUniform cu = list.get(i);
            List<Integer> d = new ArrayList<>(4);
            deps.add(d);
            try {
                Parser p = new Parser(cu.exprStr(), customNameToIdx, smoothCounter, d);
                ExprNode node = p.parseAll();
                customExprs[i] = node;
                parsed++;
            } catch (IllegalArgumentException ex) {
                errs.add(cu.name() + ": " + ex.getMessage() + " [expr=" + cu.exprStr() + "]");
            }
        }

        // Iterative topological sort (DFS, handles MAX_CUSTOM_UNIFORMS chains without recursion).
        byte[] state = new byte[n]; // 0=unvisited, 1=visiting, 2=done
        int[] order = new int[n];
        int ordLen = 0;
        int[] stackNode = new int[n];
        int[] stackEdge = new int[n];
        for (int start = 0; start < n; start++) {
            if (state[start] != 0) {
                continue;
            }
            int top = 0;
            stackNode[0] = start;
            stackEdge[0] = 0;
            state[start] = 1;
            while (top >= 0) {
                int u = stackNode[top];
                List<Integer> ds = deps.get(u);
                int ei = stackEdge[top];
                if (ei >= ds.size()) {
                    state[u] = 2;
                    order[ordLen++] = u;
                    top--;
                    continue;
                }
                stackEdge[top] = ei + 1;
                int v = ds.get(ei);
                if (v == u || state[v] == 1) {
                    if (customExprs[u] != null) {
                        errs.add(customNames[u] + ": cyclic dependency on " + customNames[v]);
                        customExprs[u] = null;
                        parsed = Math.max(0, parsed - 1);
                    }
                } else if (state[v] == 0) {
                    top++;
                    stackNode[top] = v;
                    stackEdge[top] = 0;
                    state[v] = 1;
                }
            }
        }
        this.customEvalOrder = ordLen == n ? order : Arrays.copyOf(order, ordLen);
        this.smoothValues = new float[smoothCounter[0]];
        this.smoothInit = new boolean[smoothCounter[0]];
        this.customParsedCount = parsed;
        this.customLastEvalCount = 0;
        this.customCompileErrors = List.copyOf(errs);
    }

    // AST opcodes.
    private static final int OP_CONST = 0;
    private static final int OP_BUILTIN = 1;
    private static final int OP_CUSTOM = 2;
    private static final int OP_MAT_ELEM = 3;
    private static final int OP_MAT_COL = 4;
    private static final int OP_SWIZZLE = 5;
    private static final int OP_NEG = 6;
    private static final int OP_NOT = 7;
    private static final int OP_ADD = 8;
    private static final int OP_SUB = 9;
    private static final int OP_MUL = 10;
    private static final int OP_DIV = 11;
    private static final int OP_MOD = 12;
    private static final int OP_EQ = 13;
    private static final int OP_NE = 14;
    private static final int OP_LT = 15;
    private static final int OP_LE = 16;
    private static final int OP_GT = 17;
    private static final int OP_GE = 18;
    private static final int OP_AND = 19;
    private static final int OP_OR = 20;
    private static final int OP_IF = 21;
    private static final int OP_VEC = 22;
    private static final int OP_SMOOTH = 23;
    private static final int OP_IN = 24;
    private static final int OP_BETWEEN = 25;
    private static final int OP_RANDOM = 26;
    private static final int OP_FUNC = 27;
    private static final int OP_EQUALS = 28;

    // Function sub-opcodes for OP_FUNC.
    private static final int FN_CLAMP = 0, FN_MIN = 1, FN_MAX = 2, FN_MIX = 3,
        FN_SIN = 4, FN_COS = 5, FN_TAN = 6, FN_ASIN = 7, FN_ACOS = 8, FN_ATAN = 9,
        FN_SINH = 10, FN_COSH = 11, FN_TANH = 12, FN_TORAD = 13, FN_TODEG = 14,
        FN_ABS = 15, FN_SIGN = 16, FN_POW = 17, FN_SQRT = 18, FN_INVSQRT = 19,
        FN_FLOOR = 20, FN_CEIL = 21, FN_ROUND = 22, FN_TRUNC = 23, FN_FRACT = 24,
        FN_FMOD = 25, FN_EXP = 26, FN_EXP2 = 27, FN_LOG = 28, FN_LOG2 = 29,
        FN_STEP = 30, FN_SMOOTHSTEP = 31, FN_LENGTH = 32, FN_DISTANCE = 33,
        FN_DOT = 34, FN_CROSS = 35, FN_NORMALIZE = 36, FN_PRINT = 37,
        FN_CAST_FLOAT = 38, FN_CAST_INT = 39, FN_CAST_BOOL = 40, FN_LOG10 = 41;

    private static final class ExprNode {
        final int op;
        final int a;
        final int b;
        final float fval;
        final ExprNode[] args;
        final int height;

        ExprNode(int op, int a, int b, float fval, ExprNode[] args) {
            this.op = op;
            this.a = a;
            this.b = b;
            this.fval = fval;
            this.args = args;
            int maxChild = 0;
            for (int i = 0; i < args.length; i++) {
                int ch = args[i].height;
                if (ch > maxChild) maxChild = ch;
            }
            this.height = 1 + maxChild;
        }
    }

    private int evalNode(ExprNode n, int sp, float dt) {
        if (sp >= MAX_EVAL_SLOTS - 4) {
            evalStack[sp << 2] = 0.0f;
            return 1;
        }
        int o = sp << 2;
        switch (n.op) {
            case OP_CONST -> {
                evalStack[o] = n.fval;
                return 1;
            }
            case OP_BUILTIN -> {
                return readBuiltinForExpr(n.a, o);
            }
            case OP_CUSTOM -> {
                int cb = n.a << 2;
                int lc = BszpBundle.customUniformLaneCount(customTypeTags[n.a]);
                for (int i = 0; i < lc; i++) evalStack[o + i] = customFloats[cb + i];
                return lc;
            }
            case OP_MAT_ELEM -> {
                Matrix4f m = matrixById(n.a);
                int col = n.b & 3;
                int row = (n.b >>> 2) & 3;
                evalStack[o] = m.get(col, row);
                return 1;
            }
            case OP_MAT_COL -> {
                Matrix4f m = matrixById(n.a);
                int col = n.b & 3;
                evalStack[o] = m.get(col, 0);
                evalStack[o + 1] = m.get(col, 1);
                evalStack[o + 2] = m.get(col, 2);
                evalStack[o + 3] = m.get(col, 3);
                return 4;
            }
            case OP_SWIZZLE -> {
                int lc = evalNode(n.args[0], sp, dt);
                float x0 = evalStack[o];
                float x1 = lc > 1 ? evalStack[o + 1] : 0.0f;
                float x2 = lc > 2 ? evalStack[o + 2] : 0.0f;
                float x3 = lc > 3 ? evalStack[o + 3] : 0.0f;
                int len = n.a;
                int mask = n.b;
                for (int i = 0; i < len; i++) {
                    int c = (mask >>> (i * 2)) & 3;
                    evalStack[o + i] = c == 0 ? x0 : (c == 1 ? x1 : (c == 2 ? x2 : x3));
                }
                return len;
            }
            case OP_NEG -> {
                int lc = evalNode(n.args[0], sp, dt);
                for (int i = 0; i < lc; i++) evalStack[o + i] = -evalStack[o + i];
                return lc;
            }
            case OP_NOT -> {
                evalNode(n.args[0], sp, dt);
                evalStack[o] = evalStack[o] == 0.0f ? 1.0f : 0.0f;
                return 1;
            }
            case OP_ADD, OP_SUB, OP_MUL, OP_DIV, OP_MOD -> {
                int la = evalNode(n.args[0], sp, dt);
                int lb = evalNode(n.args[1], sp + 1, dt);
                int ob = (sp + 1) << 2;
                int lc = Math.max(la, lb);
                float a0 = evalStack[o];
                float b0 = evalStack[ob];
                for (int i = 0; i < lc; i++) {
                    float av = la == 1 ? a0 : evalStack[o + i];
                    float bv = lb == 1 ? b0 : evalStack[ob + i];
                    evalStack[o + i] = switch (n.op) {
                        case OP_ADD -> av + bv;
                        case OP_SUB -> av - bv;
                        case OP_MUL -> av * bv;
                        case OP_DIV -> bv == 0.0f ? 0.0f : av / bv;
                        default -> bv == 0.0f ? 0.0f : (av % bv);
                    };
                }
                return lc;
            }
            case OP_EQ, OP_NE, OP_LT, OP_LE, OP_GT, OP_GE -> {
                evalNode(n.args[0], sp, dt);
                evalNode(n.args[1], sp + 1, dt);
                float av = evalStack[o];
                float bv = evalStack[(sp + 1) << 2];
                boolean r = switch (n.op) {
                    case OP_EQ -> av == bv;
                    case OP_NE -> av != bv;
                    case OP_LT -> av < bv;
                    case OP_LE -> av <= bv;
                    case OP_GT -> av > bv;
                    default -> av >= bv;
                };
                evalStack[o] = r ? 1.0f : 0.0f;
                return 1;
            }
            case OP_AND -> {
                evalNode(n.args[0], sp, dt);
                if (evalStack[o] == 0.0f) {
                    evalStack[o] = 0.0f;
                    return 1;
                }
                evalNode(n.args[1], sp, dt);
                evalStack[o] = evalStack[o] != 0.0f ? 1.0f : 0.0f;
                return 1;
            }
            case OP_OR -> {
                evalNode(n.args[0], sp, dt);
                if (evalStack[o] != 0.0f) {
                    evalStack[o] = 1.0f;
                    return 1;
                }
                evalNode(n.args[1], sp, dt);
                evalStack[o] = evalStack[o] != 0.0f ? 1.0f : 0.0f;
                return 1;
            }
            case OP_IF -> {
                ExprNode[] as = n.args;
                int last = as.length - 1;
                for (int i = 0; i < last; i += 2) {
                    evalNode(as[i], sp, dt);
                    if (evalStack[o] != 0.0f) {
                        return evalNode(as[i + 1], sp, dt);
                    }
                }
                return evalNode(as[last], sp, dt);
            }
            case OP_VEC -> {
                int target = n.a;
                ExprNode[] as = n.args;
                if (as.length == 1) {
                    int lc = evalNode(as[0], sp, dt);
                    if (lc == 1) {
                        float v = evalStack[o];
                        for (int i = 1; i < target; i++) evalStack[o + i] = v;
                    }
                    return target;
                }
                int filled = 0;
                int tmpO = (sp + 1) << 2;
                for (int i = 0; i < as.length && filled < target; i++) {
                    int lc = evalNode(as[i], sp + 1, dt);
                    for (int k = 0; k < lc && filled < target; k++) {
                        evalStack[o + filled++] = evalStack[tmpO + k];
                    }
                }
                while (filled < target) evalStack[o + filled++] = 0.0f;
                return target;
            }
            case OP_SMOOTH -> {
                ExprNode[] as = n.args;
                int slot = n.a;
                evalNode(as[0], sp, dt);
                float target = safeFloat(evalStack[o]);
                float fadeIn = 1.0f;
                float fadeOut = 1.0f;
                if (as.length >= 2) {
                    evalNode(as[1], sp + 1, dt);
                    fadeIn = evalStack[(sp + 1) << 2];
                    fadeOut = fadeIn;
                }
                if (as.length >= 3) {
                    evalNode(as[2], sp + 1, dt);
                    fadeOut = evalStack[(sp + 1) << 2];
                }
                float res;
                if (!smoothInit[slot]) {
                    res = target;
                    smoothInit[slot] = true;
                } else {
                    float prev = smoothValues[slot];
                    float fade = target >= prev ? fadeIn : fadeOut;
                    if (!Float.isFinite(fade) || fade <= 1.0e-5f) {
                        res = target;
                    } else {
                        float k = clamp01(1.0f - (float) Math.exp(-dt / fade));
                        res = prev + (target - prev) * k;
                    }
                }
                smoothValues[slot] = res;
                evalStack[o] = res;
                return 1;
            }
            case OP_IN -> {
                evalNode(n.args[0], sp, dt);
                float x = evalStack[o];
                int ob = (sp + 1) << 2;
                for (int i = 1; i < n.args.length; i++) {
                    evalNode(n.args[i], sp + 1, dt);
                    if (x == evalStack[ob]) {
                        evalStack[o] = 1.0f;
                        return 1;
                    }
                }
                evalStack[o] = 0.0f;
                return 1;
            }
            case OP_BETWEEN -> {
                evalNode(n.args[0], sp, dt);
                evalNode(n.args[1], sp + 1, dt);
                evalNode(n.args[2], sp + 2, dt);
                float x = evalStack[o];
                float lo = evalStack[(sp + 1) << 2];
                float hi = evalStack[(sp + 2) << 2];
                evalStack[o] = (x >= lo && x <= hi) ? 1.0f : 0.0f;
                return 1;
            }
            case OP_EQUALS -> {
                evalNode(n.args[0], sp, dt);
                evalNode(n.args[1], sp + 1, dt);
                evalNode(n.args[2], sp + 2, dt);
                float a = evalStack[o];
                float b = evalStack[(sp + 1) << 2];
                float eps = evalStack[(sp + 2) << 2];
                evalStack[o] = Math.abs(a - b) <= eps ? 1.0f : 0.0f;
                return 1;
            }
            case OP_RANDOM -> {
                int s;
                if (n.args.length >= 1) {
                    evalNode(n.args[0], sp, dt);
                    s = Float.floatToRawIntBits(evalStack[o]) ^ 0x9E37_79B9;
                    s ^= s << 13; s ^= s >>> 17; s ^= s << 5;
                } else {
                    s = rngState;
                    s ^= s << 13; s ^= s >>> 17; s ^= s << 5;
                    if (s == 0) s = 0x6D2B_79F5;
                    rngState = s;
                }
                evalStack[o] = (s >>> 8) * (1.0f / 16777216.0f);
                return 1;
            }
            case OP_FUNC -> {
                return evalFunc(n.a, n.args, sp, dt);
            }
            default -> {
                evalStack[o] = 0.0f;
                return 1;
            }
        }
    }

    private int evalFunc(int fn, ExprNode[] as, int sp, float dt) {
        int o = sp << 2;
        int o1 = (sp + 1) << 2;
        int o2 = (sp + 2) << 2;
        switch (fn) {
            case FN_MIN, FN_MAX -> {
                int lc = evalNode(as[0], sp, dt);
                for (int i = 1; i < as.length; i++) {
                    int lb = evalNode(as[i], sp + 1, dt);
                    int m = Math.max(lc, lb);
                    float a0 = evalStack[o], b0 = evalStack[o1];
                    for (int k = 0; k < m; k++) {
                        float av = lc == 1 ? a0 : evalStack[o + k];
                        float bv = lb == 1 ? b0 : evalStack[o1 + k];
                        evalStack[o + k] = fn == FN_MIN ? Math.min(av, bv) : Math.max(av, bv);
                    }
                    lc = m;
                }
                return lc;
            }
            case FN_CLAMP, FN_MIX, FN_SMOOTHSTEP -> {
                int l0 = evalNode(as[0], sp, dt);
                int l1 = evalNode(as[1], sp + 1, dt);
                int l2 = evalNode(as[2], sp + 2, dt);
                int lc = Math.max(l0, Math.max(l1, l2));
                float x0 = evalStack[o], y0 = evalStack[o1], z0 = evalStack[o2];
                for (int k = 0; k < lc; k++) {
                    float x = l0 == 1 ? x0 : evalStack[o + k];
                    float y = l1 == 1 ? y0 : evalStack[o1 + k];
                    float z = l2 == 1 ? z0 : evalStack[o2 + k];
                    if (fn == FN_CLAMP) {
                        evalStack[o + k] = Math.max(y, Math.min(z, x));
                    } else if (fn == FN_MIX) {
                        evalStack[o + k] = x + (y - x) * z;
                    } else {
                        float d = y - x;
                        float t = Math.abs(d) < 1.0e-7f ? (z < x ? 0.0f : 1.0f) : clamp01((z - x) / d);
                        evalStack[o + k] = t * t * (3.0f - 2.0f * t);
                    }
                }
                return lc;
            }
            case FN_POW, FN_FMOD, FN_STEP -> {
                int l0 = evalNode(as[0], sp, dt);
                int l1 = evalNode(as[1], sp + 1, dt);
                int lc = Math.max(l0, l1);
                float x0 = evalStack[o], y0 = evalStack[o1];
                for (int k = 0; k < lc; k++) {
                    float x = l0 == 1 ? x0 : evalStack[o + k];
                    float y = l1 == 1 ? y0 : evalStack[o1 + k];
                    if (fn == FN_POW) {
                        evalStack[o + k] = (float) Math.pow(x, y);
                    } else if (fn == FN_FMOD) {
                        // OptiFine fmod(x, y) is positive floor-mod: x - y * floor(x / y).
                        evalStack[o + k] = y == 0.0f ? 0.0f : (float) (x - y * Math.floor(x / y));
                    } else {
                        evalStack[o + k] = y < x ? 0.0f : 1.0f;
                    }
                }
                return lc;
            }
            case FN_ATAN -> {
                int l0 = evalNode(as[0], sp, dt);
                if (as.length == 2) {
                    int l1 = evalNode(as[1], sp + 1, dt);
                    int lc = Math.max(l0, l1);
                    float x0 = evalStack[o], y0 = evalStack[o1];
                    for (int k = 0; k < lc; k++) {
                        float y = l0 == 1 ? x0 : evalStack[o + k];
                        float x = l1 == 1 ? y0 : evalStack[o1 + k];
                        evalStack[o + k] = (float) Math.atan2(y, x);
                    }
                    return lc;
                }
                for (int k = 0; k < l0; k++) evalStack[o + k] = (float) Math.atan(evalStack[o + k]);
                return l0;
            }
            case FN_LENGTH -> {
                int lc = evalNode(as[0], sp, dt);
                float s = 0.0f;
                for (int k = 0; k < lc; k++) { float v = evalStack[o + k]; s += v * v; }
                evalStack[o] = (float) Math.sqrt(s);
                return 1;
            }
            case FN_DISTANCE -> {
                int l0 = evalNode(as[0], sp, dt);
                int l1 = evalNode(as[1], sp + 1, dt);
                int lc = Math.min(l0, l1);
                float s = 0.0f;
                for (int k = 0; k < lc; k++) { float d = evalStack[o + k] - evalStack[o1 + k]; s += d * d; }
                evalStack[o] = (float) Math.sqrt(s);
                return 1;
            }
            case FN_DOT -> {
                int l0 = evalNode(as[0], sp, dt);
                int l1 = evalNode(as[1], sp + 1, dt);
                int lc = Math.min(l0, l1);
                float s = 0.0f;
                for (int k = 0; k < lc; k++) s += evalStack[o + k] * evalStack[o1 + k];
                evalStack[o] = s;
                return 1;
            }
            case FN_CROSS -> {
                evalNode(as[0], sp, dt);
                evalNode(as[1], sp + 1, dt);
                float ax = evalStack[o], ay = evalStack[o + 1], az = evalStack[o + 2];
                float bx = evalStack[o1], by = evalStack[o1 + 1], bz = evalStack[o1 + 2];
                evalStack[o] = ay * bz - az * by;
                evalStack[o + 1] = az * bx - ax * bz;
                evalStack[o + 2] = ax * by - ay * bx;
                return 3;
            }
            case FN_NORMALIZE -> {
                int lc = evalNode(as[0], sp, dt);
                float s = 0.0f;
                for (int k = 0; k < lc; k++) { float v = evalStack[o + k]; s += v * v; }
                float inv = s > 1.0e-12f ? (float) (1.0 / Math.sqrt(s)) : 0.0f;
                for (int k = 0; k < lc; k++) evalStack[o + k] *= inv;
                return lc;
            }
            case FN_PRINT -> {
                return evalNode(as[as.length - 1], sp, dt);
            }
            default -> {
                int lc = evalNode(as[0], sp, dt);
                for (int k = 0; k < lc; k++) {
                    float x = evalStack[o + k];
                    evalStack[o + k] = switch (fn) {
                        case FN_SIN -> (float) Math.sin(x);
                        case FN_COS -> (float) Math.cos(x);
                        case FN_TAN -> (float) Math.tan(x);
                        case FN_ASIN -> (float) Math.asin(Math.max(-1.0f, Math.min(1.0f, x)));
                        case FN_ACOS -> (float) Math.acos(Math.max(-1.0f, Math.min(1.0f, x)));
                        case FN_SINH -> (float) Math.sinh(x);
                        case FN_COSH -> (float) Math.cosh(x);
                        case FN_TANH -> (float) Math.tanh(x);
                        case FN_TORAD -> (float) Math.toRadians(x);
                        case FN_TODEG -> (float) Math.toDegrees(x);
                        case FN_ABS -> Math.abs(x);
                        case FN_SIGN -> Math.signum(x);
                        case FN_SQRT -> x <= 0.0f ? 0.0f : (float) Math.sqrt(x);
                        case FN_INVSQRT -> x <= 1.0e-12f ? 0.0f : (float) (1.0 / Math.sqrt(x));
                        case FN_FLOOR -> (float) Math.floor(x);
                        case FN_CEIL -> (float) Math.ceil(x);
                        case FN_ROUND -> (float) Math.round(x);
                        case FN_TRUNC, FN_CAST_INT -> (float) (int) x;
                        case FN_FRACT -> (float) (x - Math.floor(x));
                        case FN_EXP -> (float) Math.exp(x);
                        case FN_EXP2 -> (float) Math.pow(2.0, x);
                        case FN_LOG -> x <= 0.0f ? 0.0f : (float) Math.log(x);
                        case FN_LOG2 -> x <= 0.0f ? 0.0f : (float) (Math.log(x) / LN2);
                        case FN_LOG10 -> x <= 0.0f ? 0.0f : (float) Math.log10(x);
                        case FN_CAST_BOOL -> x != 0.0f ? 1.0f : 0.0f;
                        default -> x;
                    };
                }
                return lc;
            }
        }
    }

    private int readBuiltinForExpr(int sid, int o) {
        switch (sid) {
            case U_CAM_POS -> { evalStack[o] = (float) camX; evalStack[o + 1] = (float) camY; evalStack[o + 2] = (float) camZ; return 3; }
            case U_PREV_CAM_POS -> { evalStack[o] = (float) prevCamX; evalStack[o + 1] = (float) prevCamY; evalStack[o + 2] = (float) prevCamZ; return 3; }
            case U_CAM_POS_INT -> { evalStack[o] = camBlockX; evalStack[o + 1] = camBlockY; evalStack[o + 2] = camBlockZ; return 3; }
            case U_CAM_POS_FRACT -> { evalStack[o] = camFractX; evalStack[o + 1] = camFractY; evalStack[o + 2] = camFractZ; return 3; }
            case U_REL_EYE_POS -> { evalStack[o] = relEyeX; evalStack[o + 1] = relEyeY; evalStack[o + 2] = relEyeZ; return 3; }
            case U_EYE_POS -> { evalStack[o] = eyePosX; evalStack[o + 1] = eyePosY; evalStack[o + 2] = eyePosZ; return 3; }
            case U_VELOCITY -> { evalStack[o] = velX; evalStack[o + 1] = velY; evalStack[o + 2] = velZ; return 3; }
            case U_SUN_POS -> { evalStack[o] = sunPosition.x; evalStack[o + 1] = sunPosition.y; evalStack[o + 2] = sunPosition.z; return 3; }
            case U_MOON_POS -> { evalStack[o] = moonPosition.x; evalStack[o + 1] = moonPosition.y; evalStack[o + 2] = moonPosition.z; return 3; }
            case U_SHADOW_LIGHT_POS -> { evalStack[o] = shadowLightPosition.x; evalStack[o + 1] = shadowLightPosition.y; evalStack[o + 2] = shadowLightPosition.z; return 3; }
            case U_UP_POS -> { evalStack[o] = upPosition.x; evalStack[o + 1] = upPosition.y; evalStack[o + 2] = upPosition.z; return 3; }
            case U_FOG_COLOR -> { evalStack[o] = fogR; evalStack[o + 1] = fogG; evalStack[o + 2] = fogB; return 3; }
            case U_SKY_COLOR -> { evalStack[o] = skyR; evalStack[o + 1] = skyG; evalStack[o + 2] = skyB; return 3; }
            case U_PLAYER_LOOK -> { evalStack[o] = lookX; evalStack[o + 1] = lookY; evalStack[o + 2] = lookZ; return 3; }
            case U_PLAYER_BODY -> { evalStack[o] = bodyX; evalStack[o + 1] = bodyY; evalStack[o + 2] = bodyZ; return 3; }
            case U_EYE_BRIGHTNESS -> { evalStack[o] = eyeBrightBlock; evalStack[o + 1] = eyeBrightSky; return 2; }
            case U_EYE_BRIGHTNESS_SMOOTH -> { evalStack[o] = eyeBrightSmoothBlock; evalStack[o + 1] = eyeBrightSmoothSky; return 2; }
            case U_ATLAS_SIZE -> { evalStack[o] = atlasW; evalStack[o + 1] = atlasH; return 2; }
            case U_LIGHTNING_BOLT_POS -> { evalStack[o] = 0.0f; evalStack[o + 1] = 0.0f; evalStack[o + 2] = 0.0f; evalStack[o + 3] = 0.0f; return 4; }
            default -> {
                evalStack[o] = switch (sid) {
                    case U_WORLD_TIME -> worldTime;
                    case U_WORLD_DAY -> worldDay;
                    case U_FRAME_TIME_COUNTER -> frameTimeCounter;
                    case U_FRAME_TIME -> frameTime;
                    case U_FRAME_COUNTER -> frameCounter;
                    case U_SUN_ANGLE -> sunAngle;
                    case U_SHADOW_ANGLE -> shadowAngle;
                    case U_RAIN_STRENGTH -> rainStrength;
                    case U_WETNESS -> wetness;
                    case U_THUNDER_STRENGTH -> thunderStrength;
                    case U_IS_EYE_IN_WATER -> isEyeInWater;
                    case U_NEAR -> near;
                    case U_FAR -> far;
                    case U_VIEW_WIDTH -> viewWidth;
                    case U_VIEW_HEIGHT -> viewHeight;
                    case U_ASPECT_RATIO -> aspectRatio;
                    case U_SCREEN_BRIGHTNESS -> screenBrightness;
                    case U_NIGHT_VISION -> nightVision;
                    case U_BLINDNESS -> blindness;
                    case U_DARKNESS_FACTOR -> darknessFactor;
                    case U_DARKNESS_LIGHT_FACTOR -> darknessLightFactor;
                    case U_FOG_START -> fogStart;
                    case U_FOG_END -> fogEnd;
                    case U_FOG_DENSITY -> fogDensity;
                    case U_FOG_MODE -> fogMode;
                    case U_FOG_SHAPE -> fogShape;
                    case U_HELD_LIGHT -> heldBlockLightValue;
                    case U_HELD_LIGHT2 -> heldBlockLightValue2;
                    case U_HELD_ITEM -> heldItemId;
                    case U_HELD_ITEM2 -> heldItemId2;
                    case U_MOON_PHASE -> moonPhase;
                    case U_CENTER_DEPTH_SMOOTH -> centerDepthSmooth;
                    case U_EYE_ALTITUDE -> eyeAltitude;
                    case U_BIOME -> biome;
                    case U_BIOME_CATEGORY -> biomeCategory;
                    case U_BIOME_PRECIP -> biomePrecipitation;
                    case U_RAINFALL -> rainfall;
                    case U_TEMPERATURE -> temperature;
                    case U_CLOUD_HEIGHT -> cloudHeight;
                    case U_BEDROCK_LEVEL -> bedrockLevel;
                    case U_HEIGHT_LIMIT -> heightLimit;
                    case U_LOGICAL_HEIGHT_LIMIT -> logicalHeightLimit;
                    case U_HAS_CEILING -> hasCeiling ? 1.0f : 0.0f;
                    case U_HAS_SKYLIGHT -> hasSkylight ? 1.0f : 0.0f;
                    case U_AMBIENT_LIGHT -> ambientLight;
                    case U_END_FLASH -> endFlashIntensity;
                    case U_IS_RIGHT_HANDED -> isRightHanded ? 1.0f : 0.0f;
                    case U_IS_ELYTRA -> isElytraFlying ? 1.0f : 0.0f;
                    case U_HIDE_GUI -> hideGui ? 1.0f : 0.0f;
                    case U_IS_ALIVE -> isAlive ? 1.0f : 0.0f;
                    case U_IS_BURNING -> isBurning ? 1.0f : 0.0f;
                    case U_IS_HURT -> isHurt ? 1.0f : 0.0f;
                    case U_IS_IN_LAVA -> isInLava ? 1.0f : 0.0f;
                    case U_IS_IN_WATER -> isInWater ? 1.0f : 0.0f;
                    case U_IS_INVISIBLE -> isInvisible ? 1.0f : 0.0f;
                    case U_IS_ON_GROUND -> isOnGround ? 1.0f : 0.0f;
                    case U_IS_RIDING -> isRiding ? 1.0f : 0.0f;
                    case U_IS_SNEAKING -> isSneaking ? 1.0f : 0.0f;
                    case U_IS_SPRINTING -> isSprinting ? 1.0f : 0.0f;
                    case U_IS_WET -> isWet ? 1.0f : 0.0f;
                    case U_IS_FIRST_PERSON -> isFirstPerson ? 1.0f : 0.0f;
                    case U_IS_SPECTATOR -> isSpectator ? 1.0f : 0.0f;
                    case U_IS_GLOWING -> isGlowing ? 1.0f : 0.0f;
                    case U_IS_SWIMMING -> isSwimming ? 1.0f : 0.0f;
                    case U_HEALTH -> health;
                    case U_MAX_HEALTH -> maxHealth;
                    case U_CURRENT_PLAYER_HEALTH -> currentPlayerHealth;
                    case U_CURRENT_PLAYER_HUNGER -> currentPlayerHunger;
                    case U_CURRENT_PLAYER_AIR -> currentPlayerAir;
                    case U_CURRENT_PLAYER_ARMOR -> currentPlayerArmor;
                    case U_MAX_PLAYER_HUNGER -> MAX_PLAYER_HUNGER;
                    case U_MAX_PLAYER_ARMOR -> MAX_PLAYER_ARMOR;
                    case U_HUNGER -> hunger;
                    case U_AIR -> air;
                    case U_MAX_AIR -> maxAir;
                    case U_ARMOR -> armor;
                    case U_ABSORPTION -> absorption;
                    case U_CONST_MOOD -> -1.0f;
                    case U_SHADOW_FADE_BUILTIN -> shadowFadeBuiltin;
                    default -> 0.0f;
                };
                return 1;
            }
        }
    }

    private Matrix4f matrixById(int id) {
        return switch (id) {
            case M_GBUF_PROJ -> gbufferProjection;
            case M_GBUF_PROJ_INV -> gbufferProjectionInverse;
            case M_GBUF_MV -> gbufferModelView;
            case M_GBUF_MV_INV -> gbufferModelViewInverse;
            case M_GBUF_PREV_PROJ -> gbufferPreviousProjection;
            case M_GBUF_PREV_MV -> gbufferPreviousModelView;
            case M_SHADOW_PROJ -> shadowProjection;
            case M_SHADOW_PROJ_INV -> shadowProjectionInverse;
            case M_SHADOW_MV -> shadowModelView;
            default -> shadowModelViewInverse;
        };
    }

    private static int matrixId(String name) {
        return switch (name) {
            case "gbufferProjection" -> M_GBUF_PROJ;
            case "gbufferProjectionInverse" -> M_GBUF_PROJ_INV;
            case "gbufferModelView" -> M_GBUF_MV;
            case "gbufferModelViewInverse" -> M_GBUF_MV_INV;
            case "gbufferPreviousProjection" -> M_GBUF_PREV_PROJ;
            case "gbufferPreviousModelView" -> M_GBUF_PREV_MV;
            case "shadowProjection" -> M_SHADOW_PROJ;
            case "shadowProjectionInverse" -> M_SHADOW_PROJ_INV;
            case "shadowModelView" -> M_SHADOW_MV;
            case "shadowModelViewInverse" -> M_SHADOW_MV_INV;
            default -> -1;
        };
    }

    /** Compact recursive-descent parser for OptiFine/Iris custom-uniform expressions. */
    private static final class Parser {
        private static final ExprNode[] NO_ARGS = new ExprNode[0];
        private final String s;
        private final int len;
        private final Map<String, Integer> customs;
        private final int[] smoothCounter;
        private final List<Integer> deps;
        private int pos;
        private int depth;
        private int nodeCount;

        Parser(String s, Map<String, Integer> customs, int[] smoothCounter, List<Integer> deps) {
            this.s = s;
            this.len = s.length();
            this.customs = customs;
            this.smoothCounter = smoothCounter;
            this.deps = deps;
        }

        ExprNode parseAll() {
            ExprNode n = parseTernary();
            skipWs();
            if (pos != len) {
                throw new IllegalArgumentException("unexpected trailing token at " + pos + ": '" + s.charAt(pos) + "'");
            }
            return n;
        }

        private void enter() {
            if (++depth > MAX_EXPR_DEPTH) {
                throw new IllegalArgumentException("expression nesting exceeds " + MAX_EXPR_DEPTH);
            }
        }

        private ExprNode mk(int op, int a, int b, float fval, ExprNode[] args) {
            if (++nodeCount > MAX_EXPR_NODES) {
                throw new IllegalArgumentException("expression node count exceeds " + MAX_EXPR_NODES);
            }
            ExprNode node = new ExprNode(op, a, b, fval, args);
            if (node.height > MAX_EXPR_DEPTH) {
                throw new IllegalArgumentException("expression AST height exceeds " + MAX_EXPR_DEPTH);
            }
            return node;
        }

        private void skipWs() {
            while (pos < len && s.charAt(pos) <= ' ') pos++;
        }

        private boolean match(String tok) {
            skipWs();
            if (s.startsWith(tok, pos)) {
                pos += tok.length();
                return true;
            }
            return false;
        }

        private boolean matchChar(char c) {
            skipWs();
            if (pos < len && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        private ExprNode parseTernary() {
            enter();
            try {
                ExprNode c = parseOr();
                if (matchChar('?')) {
                    ExprNode t = parseTernary();
                    if (!matchChar(':')) throw new IllegalArgumentException("expected ':' in ternary");
                    ExprNode f = parseTernary();
                    return mk(OP_IF, 0, 0, 0, new ExprNode[] { c, t, f });
                }
                return c;
            } finally {
                depth--;
            }
        }

        private ExprNode parseOr() {
            ExprNode l = parseAnd();
            while (match("||")) {
                l = mk(OP_OR, 0, 0, 0, new ExprNode[] { l, parseAnd() });
            }
            return l;
        }

        private ExprNode parseAnd() {
            ExprNode l = parseEq();
            while (match("&&")) {
                l = mk(OP_AND, 0, 0, 0, new ExprNode[] { l, parseEq() });
            }
            return l;
        }

        private ExprNode parseEq() {
            ExprNode l = parseRel();
            while (true) {
                if (match("==")) l = mk(OP_EQ, 0, 0, 0, new ExprNode[] { l, parseRel() });
                else if (match("!=")) l = mk(OP_NE, 0, 0, 0, new ExprNode[] { l, parseRel() });
                else return l;
            }
        }

        private ExprNode parseRel() {
            ExprNode l = parseAdd();
            while (true) {
                if (match("<=")) l = mk(OP_LE, 0, 0, 0, new ExprNode[] { l, parseAdd() });
                else if (match(">=")) l = mk(OP_GE, 0, 0, 0, new ExprNode[] { l, parseAdd() });
                else if (matchChar('<')) l = mk(OP_LT, 0, 0, 0, new ExprNode[] { l, parseAdd() });
                else if (matchChar('>')) l = mk(OP_GT, 0, 0, 0, new ExprNode[] { l, parseAdd() });
                else return l;
            }
        }

        private ExprNode parseAdd() {
            ExprNode l = parseMul();
            while (true) {
                if (matchChar('+')) l = mk(OP_ADD, 0, 0, 0, new ExprNode[] { l, parseMul() });
                else if (matchChar('-')) l = mk(OP_SUB, 0, 0, 0, new ExprNode[] { l, parseMul() });
                else return l;
            }
        }

        private ExprNode parseMul() {
            ExprNode l = parseUnary();
            while (true) {
                if (matchChar('*')) l = mk(OP_MUL, 0, 0, 0, new ExprNode[] { l, parseUnary() });
                else if (matchChar('/')) l = mk(OP_DIV, 0, 0, 0, new ExprNode[] { l, parseUnary() });
                else if (matchChar('%')) l = mk(OP_MOD, 0, 0, 0, new ExprNode[] { l, parseUnary() });
                else return l;
            }
        }

        private ExprNode parseUnary() {
            enter();
            try {
                if (matchChar('+')) return parseUnary();
                if (matchChar('-')) return mk(OP_NEG, 0, 0, 0, new ExprNode[] { parseUnary() });
                if (matchChar('!')) return mk(OP_NOT, 0, 0, 0, new ExprNode[] { parseUnary() });
                return parsePostfix();
            } finally {
                depth--;
            }
        }

        private ExprNode parsePostfix() {
            ExprNode n = parsePrimary();
            while (matchChar('.')) {
                skipWs();
                int start = pos;
                while (pos < len && isIdentPart(s.charAt(pos))) pos++;
                String sw = s.substring(start, pos);
                if (sw.isEmpty() || sw.length() > 4) {
                    throw new IllegalArgumentException("invalid swizzle '." + sw + "'");
                }
                int mask = 0;
                for (int i = 0; i < sw.length(); i++) {
                    int c = switch (sw.charAt(i)) {
                        case 'x', 'r', 's', '0' -> 0;
                        case 'y', 'g', 't', '1' -> 1;
                        case 'z', 'b', 'p', '2' -> 2;
                        case 'w', 'a', 'q', '3' -> 3;
                        default -> throw new IllegalArgumentException("invalid swizzle component '" + sw.charAt(i) + "'");
                    };
                    mask |= c << (i * 2);
                }
                n = mk(OP_SWIZZLE, sw.length(), mask, 0, new ExprNode[] { n });
            }
            return n;
        }

        private ExprNode parsePrimary() {
            skipWs();
            if (pos >= len) {
                throw new IllegalArgumentException("unexpected end of expression");
            }
            char c = s.charAt(pos);
            if (c == '(') {
                pos++;
                ExprNode inner = parseTernary();
                if (!matchChar(')')) throw new IllegalArgumentException("missing ')'");
                return inner;
            }
            if ((c >= '0' && c <= '9') || c == '.') {
                return parseNumber();
            }
            if (isIdentStart(c)) {
                int start = pos++;
                while (pos < len && isIdentPart(s.charAt(pos))) pos++;
                String id = s.substring(start, pos);
                if (matchChar('(')) {
                    return parseCall(id);
                }
                if ("pi".equals(id)) return mk(OP_CONST, 0, 0, (float) Math.PI, NO_ARGS);
                if ("true".equals(id)) return mk(OP_CONST, 0, 0, 1.0f, NO_ARGS);
                if ("false".equals(id)) return mk(OP_CONST, 0, 0, 0.0f, NO_ARGS);

                int mid = matrixId(id);
                if (mid >= 0) {
                    if (!matchChar('.')) {
                        throw new IllegalArgumentException("matrix '" + id + "' requires .col.row indexing");
                    }
                    int col = readDigit03(id);
                    if (matchChar('.')) {
                        int row = readDigit03(id);
                        return mk(OP_MAT_ELEM, mid, col | (row << 2), 0, NO_ARGS);
                    }
                    return mk(OP_MAT_COL, mid, col, 0, NO_ARGS);
                }

                Integer ci = customs.get(id);
                if (ci != null) {
                    if (!deps.contains(ci)) deps.add(ci);
                    return mk(OP_CUSTOM, ci, 0, 0, NO_ARGS);
                }
                int bid = resolveBuiltinId(id);
                if (bid != U_UNKNOWN) {
                    return mk(OP_BUILTIN, bid, 0, 0, NO_ARGS);
                }
                throw new IllegalArgumentException("unknown identifier '" + id + "'");
            }
            throw new IllegalArgumentException("unexpected character '" + c + "' at " + pos);
        }

        private int readDigit03(String ctx) {
            skipWs();
            if (pos < len) {
                char ch = s.charAt(pos);
                if (ch >= '0' && ch <= '3' && (pos + 1 >= len || !isIdentPart(s.charAt(pos + 1)))) {
                    pos++;
                    return ch - '0';
                }
            }
            throw new IllegalArgumentException("expected matrix index 0..3 for '" + ctx + "'");
        }

        private ExprNode parseNumber() {
            int start = pos;
            if (s.startsWith("0x", pos) || s.startsWith("0X", pos)) {
                pos += 2;
                int hs = pos;
                while (pos < len && isHex(s.charAt(pos))) pos++;
                if (pos == hs) throw new IllegalArgumentException("empty hex literal");
                long v = Long.parseUnsignedLong(s.substring(hs, pos), 16);
                return mk(OP_CONST, 0, 0, (float) v, NO_ARGS);
            }
            while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            if (pos < len && s.charAt(pos) == '.') {
                pos++;
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            String num = s.substring(start, pos);
            if (pos < len && (s.charAt(pos) == 'f' || s.charAt(pos) == 'F' || s.charAt(pos) == 'd' || s.charAt(pos) == 'D')) {
                pos++;
            }
            float v = Float.parseFloat(num);
            if (!Float.isFinite(v)) {
                throw new IllegalArgumentException("non-finite literal: " + num);
            }
            return mk(OP_CONST, 0, 0, v, NO_ARGS);
        }

        private ExprNode parseCall(String name) {
            List<ExprNode> list = new ArrayList<>(4);
            if (!matchChar(')')) {
                while (true) {
                    list.add(parseTernary());
                    if (matchChar(')')) break;
                    if (!matchChar(',')) throw new IllegalArgumentException("expected ',' or ')' in " + name + "(...)");
                }
            }
            ExprNode[] as = list.toArray(NO_ARGS);
            int n = as.length;
            return switch (name) {
                case "if" -> {
                    if (n < 3 || (n & 1) == 0) throw arity(name, n);
                    yield mk(OP_IF, 0, 0, 0, as);
                }
                case "vec2" -> { if (n < 1 || n > 2) throw arity(name, n); yield mk(OP_VEC, 2, 0, 0, as); }
                case "vec3" -> { if (n < 1 || n > 3) throw arity(name, n); yield mk(OP_VEC, 3, 0, 0, as); }
                case "vec4" -> { if (n < 1 || n > 4) throw arity(name, n); yield mk(OP_VEC, 4, 0, 0, as); }
                case "smooth" -> {
                    if (n < 1 || n > 4) throw arity(name, n);
                    boolean hasId = n == 4 || (n > 1 && as[0].op == OP_CONST);
                    yield mk(OP_SMOOTH, smoothCounter[0]++, 0, 0, hasId ? Arrays.copyOfRange(as, 1, n) : as);
                }
                case "and" -> chain(OP_AND, name, as);
                case "or" -> chain(OP_OR, name, as);
                case "not" -> { if (n != 1) throw arity(name, n); yield mk(OP_NOT, 0, 0, 0, as); }
                case "in" -> { if (n < 2) throw arity(name, n); yield mk(OP_IN, 0, 0, 0, as); }
                case "between" -> { if (n != 3) throw arity(name, n); yield mk(OP_BETWEEN, 0, 0, 0, as); }
                case "equals" -> { if (n != 3) throw arity(name, n); yield mk(OP_EQUALS, 0, 0, 0, as); }
                case "random" -> { if (n > 1) throw arity(name, n); yield mk(OP_RANDOM, 0, 0, 0, as); }
                case "clamp" -> fn(FN_CLAMP, name, as, 3, 3);
                case "min" -> fn(FN_MIN, name, as, 2, 64);
                case "max" -> fn(FN_MAX, name, as, 2, 64);
                case "mix", "lerp" -> fn(FN_MIX, name, as, 3, 3);
                case "sin" -> fn(FN_SIN, name, as, 1, 1);
                case "cos" -> fn(FN_COS, name, as, 1, 1);
                case "tan" -> fn(FN_TAN, name, as, 1, 1);
                case "asin" -> fn(FN_ASIN, name, as, 1, 1);
                case "acos" -> fn(FN_ACOS, name, as, 1, 1);
                case "atan" -> fn(FN_ATAN, name, as, 1, 2);
                case "atan2" -> fn(FN_ATAN, name, as, 2, 2);
                case "sinh" -> fn(FN_SINH, name, as, 1, 1);
                case "cosh" -> fn(FN_COSH, name, as, 1, 1);
                case "tanh" -> fn(FN_TANH, name, as, 1, 1);
                case "torad", "radians" -> fn(FN_TORAD, name, as, 1, 1);
                case "todeg", "degrees" -> fn(FN_TODEG, name, as, 1, 1);
                case "abs" -> fn(FN_ABS, name, as, 1, 1);
                case "sign", "signum" -> fn(FN_SIGN, name, as, 1, 1);
                case "pow" -> fn(FN_POW, name, as, 2, 2);
                case "sqrt" -> fn(FN_SQRT, name, as, 1, 1);
                case "inversesqrt" -> fn(FN_INVSQRT, name, as, 1, 1);
                case "floor" -> fn(FN_FLOOR, name, as, 1, 1);
                case "ceil" -> fn(FN_CEIL, name, as, 1, 1);
                case "round" -> fn(FN_ROUND, name, as, 1, 1);
                case "trunc" -> fn(FN_TRUNC, name, as, 1, 1);
                case "fract", "frac" -> fn(FN_FRACT, name, as, 1, 1);
                case "fmod", "mod" -> fn(FN_FMOD, name, as, 2, 2);
                case "exp" -> fn(FN_EXP, name, as, 1, 1);
                case "exp2" -> fn(FN_EXP2, name, as, 1, 1);
                case "log" -> fn(FN_LOG, name, as, 1, 1);
                case "log2" -> fn(FN_LOG2, name, as, 1, 1);
                case "log10" -> fn(FN_LOG10, name, as, 1, 1);
                case "step" -> fn(FN_STEP, name, as, 2, 2);
                case "smoothstep" -> fn(FN_SMOOTHSTEP, name, as, 3, 3);
                case "length" -> fn(FN_LENGTH, name, as, 1, 1);
                case "distance" -> fn(FN_DISTANCE, name, as, 2, 2);
                case "dot" -> fn(FN_DOT, name, as, 2, 2);
                case "cross" -> fn(FN_CROSS, name, as, 2, 2);
                case "normalize" -> fn(FN_NORMALIZE, name, as, 1, 1);
                case "print", "printb" -> fn(FN_PRINT, name, as, 3, 3);
                case "float" -> fn(FN_CAST_FLOAT, name, as, 1, 1);
                case "int" -> fn(FN_CAST_INT, name, as, 1, 1);
                case "bool" -> fn(FN_CAST_BOOL, name, as, 1, 1);
                default -> throw new IllegalArgumentException("unsupported function '" + name + "'");
            };
        }

        private ExprNode chain(int op, String name, ExprNode[] as) {
            if (as.length < 2) throw arity(name, as.length);
            ExprNode l = as[0];
            for (int i = 1; i < as.length; i++) {
                l = mk(op, 0, 0, 0, new ExprNode[] { l, as[i] });
            }
            return l;
        }

        private ExprNode fn(int code, String name, ExprNode[] as, int min, int max) {
            if (as.length < min || as.length > max) throw arity(name, as.length);
            return mk(OP_FUNC, code, 0, 0, as);
        }

        private static IllegalArgumentException arity(String name, int got) {
            return new IllegalArgumentException("wrong arity for " + name + ": " + got);
        }

        private static boolean isIdentStart(char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
        }

        private static boolean isIdentPart(char c) {
            return isIdentStart(c) || (c >= '0' && c <= '9');
        }

        private static boolean isHex(char c) {
            return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
        }
    }

    // -------------------------------------------------------------------------
    // std140 encoding & default literal helpers
    // -------------------------------------------------------------------------

    private void writeDefaultLiteral(ByteBuffer dst, int off, int size, int tag, String raw) {
        if (raw == null || raw.isBlank() || size < 4) return;
        String s = raw.trim();
        try {
            if (tag == BszpBundle.TYPE_MAT4 && size >= 64 && s.startsWith("mat4(") && s.endsWith(")")) {
                float d = Float.parseFloat(s.substring(5, s.length() - 1).trim());
                dst.putFloat(off, d);
                dst.putFloat(off + 20, d);
                dst.putFloat(off + 40, d);
                dst.putFloat(off + 60, d);
                return;
            }
            if (tag == BszpBundle.TYPE_MAT3 && size >= 44 && s.startsWith("mat3(") && s.endsWith(")")) {
                float d = Float.parseFloat(s.substring(5, s.length() - 1).trim());
                dst.putFloat(off, d);
                dst.putFloat(off + 20, d);
                dst.putFloat(off + 40, d);
                return;
            }
            int lp = s.indexOf('(');
            int rp = s.lastIndexOf(')');
            String inner = (lp >= 0 && rp == s.length() - 1) ? s.substring(lp + 1, rp) : s;
            String[] parts = inner.split(",");
            int lanes = Math.min(4, size / 4);
            if (tag == BszpBundle.TYPE_FLOAT || tag == BszpBundle.TYPE_INT
                || tag == BszpBundle.TYPE_UINT || tag == BszpBundle.TYPE_BOOL) {
                lanes = 1;
            } else if (tag == BszpBundle.TYPE_VEC2 || tag == BszpBundle.TYPE_IVEC2
                || tag == BszpBundle.TYPE_UVEC2 || tag == BszpBundle.TYPE_BVEC2) {
                lanes = Math.min(lanes, 2);
            } else if (tag == BszpBundle.TYPE_VEC3 || tag == BszpBundle.TYPE_IVEC3
                || tag == BszpBundle.TYPE_UVEC3 || tag == BszpBundle.TYPE_BVEC3) {
                lanes = Math.min(lanes, 3);
            }
            boolean isFloat = tag <= BszpBundle.TYPE_VEC4;
            boolean isBool = tag >= BszpBundle.TYPE_BOOL && tag <= BszpBundle.TYPE_BVEC4;
            for (int i = 0; i < lanes; i++) {
                String tok = parts[Math.min(i, parts.length - 1)].trim();
                if (tok.endsWith("f") || tok.endsWith("F") || tok.endsWith("u") || tok.endsWith("U")) {
                    if (!"false".equalsIgnoreCase(tok)) {
                        tok = tok.substring(0, tok.length() - 1);
                    }
                }
                if (isBool) {
                    int bv = ("true".equals(tok) || "1".equals(tok)) ? 1 : 0;
                    dst.putInt(off + (i << 2), bv);
                } else if (isFloat) {
                    float fv = Float.parseFloat(tok);
                    dst.putFloat(off + (i << 2), safeFloat(fv));
                } else {
                    int iv = tok.contains(".") ? (int) Float.parseFloat(tok) : Integer.decode(tok);
                    dst.putInt(off + (i << 2), iv);
                }
            }
        } catch (NumberFormatException ignored) {
            // Leave zero-initialized when a default initializer is a non-literal expression.
        }
    }

    private void putMat4(ByteBuffer dst, int off, Matrix4fc m) {
        m.get(mat16);
        for (int i = 0; i < 16; i++) {
            dst.putFloat(off + (i << 2), safeFloat(mat16[i]));
        }
    }

    private void putMat3Std140(ByteBuffer dst, int off, Matrix3f m) {
        m.get(mat9);
        for (int c = 0; c < 3; c++) {
            int co = off + (c << 4);
            dst.putFloat(co, safeFloat(mat9[c * 3]));
            dst.putFloat(co + 4, safeFloat(mat9[c * 3 + 1]));
            dst.putFloat(co + 8, safeFloat(mat9[c * 3 + 2]));
        }
    }

    private static void putVec3(ByteBuffer dst, int off, float x, float y, float z) {
        dst.putFloat(off, safeFloat(x));
        dst.putFloat(off + 4, safeFloat(y));
        dst.putFloat(off + 8, safeFloat(z));
    }

    private static void putVec4(ByteBuffer dst, int off, float x, float y, float z, float w) {
        dst.putFloat(off, safeFloat(x));
        dst.putFloat(off + 4, safeFloat(y));
        dst.putFloat(off + 8, safeFloat(z));
        dst.putFloat(off + 12, safeFloat(w));
    }

    private static void putIVec3(ByteBuffer dst, int off, int x, int y, int z) {
        dst.putInt(off, x);
        dst.putInt(off + 4, y);
        dst.putInt(off + 8, z);
    }

    private static void putIVec4(ByteBuffer dst, int off, int x, int y, int z, int w) {
        dst.putInt(off, x);
        dst.putInt(off + 4, y);
        dst.putInt(off + 8, z);
        dst.putInt(off + 12, w);
    }

    private static void putIVec2OrVec2(ByteBuffer dst, int off, int tag, int x, int y) {
        if (tag == BszpBundle.TYPE_VEC2) {
            dst.putFloat(off, x);
            dst.putFloat(off + 4, y);
        } else {
            dst.putInt(off, x);
            dst.putInt(off + 4, y);
        }
    }

    private static void putScalar(ByteBuffer dst, int off, int tag, float v) {
        float sv = safeFloat(v);
        if (tag == BszpBundle.TYPE_INT || tag == BszpBundle.TYPE_UINT) {
            dst.putInt(off, (int) sv);
        } else if (tag == BszpBundle.TYPE_BOOL) {
            dst.putInt(off, sv != 0.0f ? 1 : 0);
        } else {
            dst.putFloat(off, sv);
        }
    }

    private static void putIntOrFloat(ByteBuffer dst, int off, int tag, int v) {
        if (tag == BszpBundle.TYPE_FLOAT) {
            dst.putFloat(off, v);
        } else if (tag == BszpBundle.TYPE_BOOL) {
            dst.putInt(off, v != 0 ? 1 : 0);
        } else {
            dst.putInt(off, v);
        }
    }

    private static void putBool(ByteBuffer dst, int off, int tag, boolean v) {
        if (tag == BszpBundle.TYPE_FLOAT) {
            dst.putFloat(off, v ? 1.0f : 0.0f);
        } else {
            dst.putInt(off, v ? 1 : 0);
        }
    }

    private static int itemLightEmission(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        Item item = stack.getItem();
        if (item instanceof BlockItem bi) {
            return Math.max(0, Math.min(15, bi.getBlock().defaultBlockState().getLightEmission()));
        }
        return 0;
    }

    private static int classifyDimension(ClientLevel level) {
        ResourceKey<Level> key = level.dimension();
        if (Level.NETHER.equals(key)) return 1;
        if (Level.END.equals(key)) return 2;
        if (Level.OVERWORLD.equals(key)) return 0;
        DimensionType dt = level.dimensionType();
        if (dt != null && dt.hasCeiling() && !dt.hasSkyLight()) return 1;
        if (dt != null && !dt.hasSkyLight()) return 2;
        return 0;
    }

    private static int mapFogType(FogType type) {
        if (type == FogType.WATER) return 1;
        if (type == FogType.LAVA) return 2;
        if (type == FogType.POWDER_SNOW) return 3;
        return 0;
    }

    private static float smoothHalflife(float cur, float target, float dt, float halflife) {
        if (halflife <= 1.0e-4f) return target;
        float k = 1.0f - (float) Math.exp((-LN2 * dt) / halflife);
        return cur + (target - cur) * clamp01(k);
    }

    private static float posFrac(float v) {
        return (float) (v - Math.floor(v));
    }

    private static float invLen(float x, float y, float z) {
        float l2 = x * x + y * y + z * z;
        return l2 > 1.0e-12f ? (float) (1.0 / Math.sqrt(l2)) : 1.0f;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v) || v <= 0.0f) return 0.0f;
        return Math.min(v, 1.0f);
    }

    private static float safeFloat(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static int resolveBuiltinId(String name) {
        Integer id = BUILTIN_IDS.get(name);
        if (id != null) return id;
        if (name.startsWith("is_rendering_")) return U_IS_REND_FALSE;
        return U_UNKNOWN;
    }

    /** Maps a registered biome name (for example {@code "minecraft:plains"}) to {@code expr.blood}'s ID. */
    public static int lookupBiomeId(String registeredName) {
        if (registeredName == null || registeredName.isEmpty()) return 1;
        int colon = registeredName.indexOf(':');
        String ns = colon >= 0 ? registeredName.substring(0, colon) : "minecraft";
        if (!"minecraft".equals(ns)) return UNKNOWN_BIOME_ID;
        String path = (colon >= 0 ? registeredName.substring(colon + 1) : registeredName).toUpperCase(Locale.ROOT);
        Integer id = BIOME_IDS.get(path);
        return id != null ? id : UNKNOWN_BIOME_ID;
    }

    private static int lookupBiomeCategory(String registeredName, int dim) {
        if (dim == 1) return 16; // CAT_NETHER
        if (dim == 2) return 8;  // CAT_THE_END
        if (registeredName == null) return 5;
        String p = registeredName;
        if (p.contains("ocean")) return 11;
        if (p.contains("river")) return 13;
        if (p.contains("beach") || p.contains("shore")) return 9;
        if (p.contains("desert")) return 12;
        if (p.contains("badlands")) return 4;
        if (p.contains("savanna")) return 6;
        if (p.contains("jungle")) return 3;
        if (p.contains("swamp")) return 14;
        if (p.contains("mushroom")) return 15;
        if (p.contains("caves") || p.contains("deep_dark")) return 17;
        if (p.contains("peaks") || p.contains("slopes") || p.contains("meadow") || p.contains("grove")) return 18;
        if (p.contains("snowy") || p.contains("ice") || p.contains("frozen")) return 7;
        if (p.contains("taiga")) return 1;
        if (p.contains("windswept")) return 2;
        if (p.contains("forest") || p.contains("pale_garden")) return 10;
        if (p.contains("plains")) return 5;
        return 0;
    }

    private static Map<String, Integer> buildBuiltinMap() {
        Map<String, Integer> m = new HashMap<>(256);
        m.put("marrow_mvp", U_MARROW_MVP);
        m.put("marrow_ModelViewProjectionMatrix", U_MARROW_MVP);
        m.put("marrow_mvp_inv", U_MARROW_MVP_INV);
        m.put("marrow_ModelViewProjectionMatrixInverse", U_MARROW_MVP_INV);
        m.put("marrow_ModelViewMatrix", U_MARROW_MV);
        m.put("modelViewMatrix", U_MARROW_MV);
        m.put("marrow_ModelViewMatrixInverse", U_MARROW_MV_INV);
        m.put("modelViewMatrixInverse", U_MARROW_MV_INV);
        m.put("marrow_ProjectionMatrix", U_MARROW_PROJ);
        m.put("projectionMatrix", U_MARROW_PROJ);
        m.put("marrow_ProjectionMatrixInverse", U_MARROW_PROJ_INV);
        m.put("projectionMatrixInverse", U_MARROW_PROJ_INV);
        m.put("marrow_NormalMatrix", U_MARROW_NORMAL);
        m.put("normalMatrix", U_MARROW_NORMAL);
        m.put("marrow_TextureMatrix", U_MARROW_TEX_MAT);
        m.put("textureMatrix", U_TEX_MAT_SINGLE);
        m.put("marrow_Fog", U_MARROW_FOG);
        m.put("marrow_CamBlockPos", U_MARROW_CAM_BLOCK);
        m.put("marrow_CamOffset", U_MARROW_CAM_OFFSET);
        m.put("marrow_Cardinal", U_MARROW_CARDINAL);
        m.put("marrow_AlphaTestRef", U_ALPHA_TEST_REF);
        m.put("alphaTestRef", U_ALPHA_TEST_REF);
        m.put("gbufferProjection", U_GBUF_PROJ);
        m.put("gbufferProjectionInverse", U_GBUF_PROJ_INV);
        m.put("gbufferModelView", U_GBUF_MV);
        m.put("gbufferModelViewInverse", U_GBUF_MV_INV);
        m.put("gbufferPreviousProjection", U_GBUF_PREV_PROJ);
        m.put("gbufferPreviousModelView", U_GBUF_PREV_MV);
        m.put("shadowModelView", U_SHADOW_MV);
        m.put("shadowModelViewInverse", U_SHADOW_MV_INV);
        m.put("shadowProjection", U_SHADOW_PROJ);
        m.put("shadowProjectionInverse", U_SHADOW_PROJ_INV);
        m.put("sunPosition", U_SUN_POS);
        m.put("moonPosition", U_MOON_POS);
        m.put("shadowLightPosition", U_SHADOW_LIGHT_POS);
        m.put("upPosition", U_UP_POS);
        m.put("cameraPosition", U_CAM_POS);
        m.put("previousCameraPosition", U_PREV_CAM_POS);
        m.put("cameraPositionInt", U_CAM_POS_INT);
        m.put("cameraPositionFract", U_CAM_POS_FRACT);
        m.put("relativeEyePosition", U_REL_EYE_POS);
        m.put("eyePosition", U_EYE_POS);
        m.put("velocity", U_VELOCITY);
        m.put("playerLookVector", U_PLAYER_LOOK);
        m.put("playerBodyVector", U_PLAYER_BODY);
        m.put("worldTime", U_WORLD_TIME);
        m.put("worldDay", U_WORLD_DAY);
        m.put("frameTimeCounter", U_FRAME_TIME_COUNTER);
        m.put("frameTime", U_FRAME_TIME);
        m.put("frameCounter", U_FRAME_COUNTER);
        m.put("sunAngle", U_SUN_ANGLE);
        m.put("shadowAngle", U_SHADOW_ANGLE);
        m.put("rainStrength", U_RAIN_STRENGTH);
        m.put("wetness", U_WETNESS);
        m.put("thunderStrength", U_THUNDER_STRENGTH);
        m.put("isEyeInWater", U_IS_EYE_IN_WATER);
        m.put("eyeBrightness", U_EYE_BRIGHTNESS);
        m.put("eyeBrightnessSmooth", U_EYE_BRIGHTNESS_SMOOTH);
        m.put("near", U_NEAR);
        m.put("far", U_FAR);
        m.put("viewWidth", U_VIEW_WIDTH);
        m.put("viewHeight", U_VIEW_HEIGHT);
        m.put("aspectRatio", U_ASPECT_RATIO);
        m.put("screenBrightness", U_SCREEN_BRIGHTNESS);
        m.put("nightVision", U_NIGHT_VISION);
        m.put("blindness", U_BLINDNESS);
        m.put("darknessFactor", U_DARKNESS_FACTOR);
        m.put("darknessLightFactor", U_DARKNESS_LIGHT_FACTOR);
        m.put("fogColor", U_FOG_COLOR);
        m.put("fogColorAlpha", U_FOG_COLOR_ALPHA);
        m.put("skyColor", U_SKY_COLOR);
        m.put("fogStart", U_FOG_START);
        m.put("fogEnd", U_FOG_END);
        m.put("fogDensity", U_FOG_DENSITY);
        m.put("fogMode", U_FOG_MODE);
        m.put("fogShape", U_FOG_SHAPE);
        m.put("heldBlockLightValue", U_HELD_LIGHT);
        m.put("heldBlockLightValue2", U_HELD_LIGHT2);
        m.put("heldItemId", U_HELD_ITEM);
        m.put("heldItemId2", U_HELD_ITEM2);
        m.put("moonPhase", U_MOON_PHASE);
        m.put("centerDepthSmooth", U_CENTER_DEPTH_SMOOTH);
        m.put("eyeAltitude", U_EYE_ALTITUDE);
        m.put("biome", U_BIOME);
        m.put("biome_category", U_BIOME_CATEGORY);
        m.put("biome_precipitation", U_BIOME_PRECIP);
        m.put("rainfall", U_RAINFALL);
        m.put("temperature", U_TEMPERATURE);
        m.put("atlasSize", U_ATLAS_SIZE);
        m.put("renderStage", U_RENDER_STAGE);
        m.put("entityColor", U_ENTITY_COLOR);
        m.put("entityId", U_ENTITY_ID);
        m.put("blockEntityId", U_BLOCK_ENTITY_ID);
        m.put("currentRenderedItemId", U_CURRENT_ITEM_ID);
        m.put("chunkOffset", U_CHUNK_OFFSET);
        m.put("cloudHeight", U_CLOUD_HEIGHT);
        m.put("bedrockLevel", U_BEDROCK_LEVEL);
        m.put("heightLimit", U_HEIGHT_LIMIT);
        m.put("logicalHeightLimit", U_LOGICAL_HEIGHT_LIMIT);
        m.put("hasCeiling", U_HAS_CEILING);
        m.put("hasSkylight", U_HAS_SKYLIGHT);
        m.put("ambientLight", U_AMBIENT_LIGHT);
        m.put("endFlashIntensity", U_END_FLASH);
        m.put("isRightHanded", U_IS_RIGHT_HANDED);
        m.put("isElytraFlying", U_IS_ELYTRA);
        m.put("hideGUI", U_HIDE_GUI);
        m.put("colorModulator", U_COLOR_MODULATOR);
        m.put("playerMood", U_PLAYER_MOOD);
        m.put("constantMoodOverride", U_CONST_MOOD);
        m.put("currentColorSpaceConversion", U_CURRENT_COLOR_SPACE);
        m.put("shadowFade", U_SHADOW_FADE_BUILTIN);
        m.put("is_alive", U_IS_ALIVE);
        m.put("is_burning", U_IS_BURNING);
        m.put("is_hurt", U_IS_HURT);
        m.put("is_in_lava", U_IS_IN_LAVA);
        m.put("is_in_water", U_IS_IN_WATER);
        m.put("is_invisible", U_IS_INVISIBLE);
        m.put("is_on_ground", U_IS_ON_GROUND);
        m.put("is_riding", U_IS_RIDING);
        m.put("is_sneaking", U_IS_SNEAKING);
        m.put("is_sprinting", U_IS_SPRINTING);
        m.put("is_wet", U_IS_WET);
        m.put("is_first_person", U_IS_FIRST_PERSON);
        m.put("is_spectator", U_IS_SPECTATOR);
        m.put("is_glowing", U_IS_GLOWING);
        m.put("is_swimming", U_IS_SWIMMING);
        m.put("health", U_HEALTH);
        m.put("max_health", U_MAX_HEALTH);
        m.put("currentPlayerHealth", U_CURRENT_PLAYER_HEALTH);
        m.put("maxPlayerHealth", U_MAX_HEALTH);
        m.put("currentPlayerHunger", U_CURRENT_PLAYER_HUNGER);
        m.put("maxPlayerHunger", U_MAX_PLAYER_HUNGER);
        m.put("currentPlayerAir", U_CURRENT_PLAYER_AIR);
        m.put("maxPlayerAir", U_MAX_AIR);
        m.put("currentPlayerArmor", U_CURRENT_PLAYER_ARMOR);
        m.put("maxPlayerArmor", U_MAX_PLAYER_ARMOR);
        m.put("firstPersonCamera", U_IS_FIRST_PERSON);
        m.put("isSpectator", U_IS_SPECTATOR);
        m.put("lightningBoltPosition", U_LIGHTNING_BOLT_POS);
        m.put("hunger", U_HUNGER);
        m.put("air", U_AIR);
        m.put("max_air", U_MAX_AIR);
        m.put("armor", U_ARMOR);
        m.put("absorption", U_ABSORPTION);
        m.put("is_rendering_shadow", U_IS_REND_SHADOW);
        m.put("is_rendering_sky", U_IS_REND_SKY);
        m.put("is_rendering_terrain", U_IS_REND_TERRAIN);
        m.put("is_rendering_entities", U_IS_REND_ENTITIES);
        m.put("is_rendering_block_entities", U_IS_REND_BLOCK_ENT);
        m.put("is_rendering_water", U_IS_REND_WATER);
        m.put("is_rendering_hand", U_IS_REND_HAND);
        m.put("is_rendering_weather", U_IS_REND_WEATHER);
        m.put("is_rendering_particles", U_IS_REND_PARTICLES);
        m.put("is_rendering_clouds", U_IS_REND_CLOUDS);
        m.put("is_rendering_deferred", U_IS_REND_DEFERRED);
        m.put("is_rendering_composite", U_IS_REND_COMPOSITE);
        m.put("is_rendering_final", U_IS_REND_FINAL);
        return m;
    }

    private static Map<String, Integer> buildBiomeIdMap() {
        Map<String, Integer> m = new HashMap<>(128);
        m.put("OCEAN", 0); m.put("PLAINS", 1); m.put("DESERT", 2);
        m.put("EXTREME_HILLS", 3); m.put("MOUNTAINS", 3); m.put("WINDSWEPT_HILLS", 3);
        m.put("FOREST", 4); m.put("TAIGA", 5); m.put("SWAMP", 6); m.put("SWAMPLAND", 6);
        m.put("RIVER", 7); m.put("HELL", 8); m.put("NETHER", 8); m.put("NETHER_WASTES", 8);
        m.put("SKY", 9); m.put("THE_END", 9); m.put("FROZEN_OCEAN", 10); m.put("FROZEN_RIVER", 11);
        m.put("ICE_PLAINS", 12); m.put("SNOWY_PLAINS", 12); m.put("SNOWY_TUNDRA", 12);
        m.put("SNOWY_MOUNTAINS", 13); m.put("MUSHROOM_FIELDS", 14); m.put("MUSHROOM_FIELD_SHORE", 15);
        m.put("BEACH", 16); m.put("DESERT_HILLS", 17); m.put("WOODED_HILLS", 18);
        m.put("TAIGA_HILLS", 19); m.put("MOUNTAIN_EDGE", 20); m.put("JUNGLE", 21);
        m.put("JUNGLE_HILLS", 22); m.put("JUNGLE_EDGE", 23); m.put("SPARSE_JUNGLE", 23);
        m.put("DEEP_OCEAN", 24); m.put("STONE_SHORE", 25); m.put("STONY_SHORE", 25);
        m.put("SNOWY_BEACH", 26); m.put("BIRCH_FOREST", 27); m.put("BIRCH_FOREST_HILLS", 28);
        m.put("DARK_FOREST", 29); m.put("SNOWY_TAIGA", 30); m.put("SNOWY_TAIGA_HILLS", 31);
        m.put("GIANT_TREE_TAIGA", 32); m.put("OLD_GROWTH_PINE_TAIGA", 32); m.put("GIANT_TREE_TAIGA_HILLS", 33);
        m.put("WINDSWEPT_FOREST", 34); m.put("WOODED_MOUNTAINS", 34);
        m.put("SAVANNA", 35); m.put("SAVANNA_PLATEAU", 36);
        m.put("BADLANDS", 37); m.put("WOODED_BADLANDS", 38); m.put("WOODED_BADLANDS_PLATEAU", 38);
        m.put("BADLANDS_PLATEAU", 39); m.put("SMALL_END_ISLANDS", 40); m.put("END_MIDLANDS", 41);
        m.put("END_HIGHLANDS", 42); m.put("END_BARRENS", 43); m.put("WARM_OCEAN", 44);
        m.put("LUKEWARM_OCEAN", 45); m.put("COLD_OCEAN", 46); m.put("DEEP_WARM_OCEAN", 47);
        m.put("DEEP_LUKEWARM_OCEAN", 48); m.put("DEEP_COLD_OCEAN", 49); m.put("DEEP_FROZEN_OCEAN", 50);
        m.put("THE_VOID", 127); m.put("SUNFLOWER_PLAINS", 129);
        m.put("GRAVELLY_MOUNTAINS", 131); m.put("WINDSWEPT_GRAVELLY_HILLS", 131);
        m.put("FLOWER_FOREST", 132); m.put("ICE_SPIKES", 140);
        m.put("OLD_GROWTH_BIRCH_FOREST", 155); m.put("TALL_BIRCH_FOREST", 155);
        m.put("GIANT_SPRUCE_TAIGA", 160); m.put("OLD_GROWTH_SPRUCE_TAIGA", 160);
        m.put("SHATTERED_SAVANNA", 163); m.put("WINDSWEPT_SAVANNA", 163);
        m.put("ERODED_BADLANDS", 165); m.put("BAMBOO_JUNGLE", 168);
        m.put("SOUL_SAND_VALLEY", 170); m.put("CRIMSON_FOREST", 171);
        m.put("WARPED_FOREST", 172); m.put("BASALT_DELTAS", 173);
        m.put("DRIPSTONE_CAVES", 174); m.put("LUSH_CAVES", 175);
        m.put("MEADOW", 177); m.put("GROVE", 178); m.put("SNOWY_SLOPES", 179);
        m.put("FROZEN_PEAKS", 180); m.put("JAGGED_PEAKS", 181); m.put("STONY_PEAKS", 182);
        m.put("DEEP_DARK", 183); m.put("MANGROVE_SWAMP", 184); m.put("CHERRY_GROVE", 185);
        m.put("PALE_GARDEN", 186);
        return m;
    }
}