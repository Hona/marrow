package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.InvokeMatch;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Client-only bytecode hooks for Minecraft {@code 26.4.1} scene culling, zero-allocation model
 * compilation, visible-only/sorted animated sprites, cached {@code animateTick}, and HUD mesh
 * caching.
 *
 * <p>Does not reference any {@code net.minecraft.*} class directly so {@link HostCoreAgent} can
 * initialize it before registering the {@code ClassFileTransformer}. All runtime bridges default
 * to {@code false} (no-op) on bare Marrow.
 */
public final class Mc264SceneHooks {
    public static final String BRIDGE_ENTITY_CULL = "com/marrow/mc264/EntityCullBridge";
    public static final String BRIDGE_ANIM_SPRITE = "com/marrow/mc264/AnimatedSpriteAccel";
    public static final String BRIDGE_HUD_CACHE = "com/marrow/mc264/HudCacheBridge";

    public static final String CLS_LEVEL_EXTRACTOR = "net/minecraft/client/renderer/extract/LevelExtractor";
    public static final String CLS_RENDER_SECTION =
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection";
    public static final String CLS_ENTITY_RENDERER = "net/minecraft/client/renderer/entity/EntityRenderer";
    public static final String CLS_MODEL_PART = "net/minecraft/client/model/geom/ModelPart";
    public static final String CLS_MODEL_PART_CUBE = "net/minecraft/client/model/geom/ModelPart$Cube";
    public static final String CLS_VERTEX_CONSUMER = "com/mojang/blaze3d/vertex/VertexConsumer";
    public static final String CLS_TEXTURE_ATLAS = "net/minecraft/client/renderer/texture/TextureAtlas";
    public static final String CLS_SINGLE_QUAD_PARTICLE = "net/minecraft/client/particle/SingleQuadParticle";
    public static final String CLS_FLAME_FEATURE = "net/minecraft/client/renderer/feature/FlameFeatureRenderer";
    public static final String CLS_SCREEN_EFFECT = "net/minecraft/client/renderer/ScreenEffectRenderer";
    public static final String CLS_CLIENT_LEVEL = "net/minecraft/client/multiplayer/ClientLevel";
    public static final String CLS_GUI_RENDERER = "net/minecraft/client/gui/render/GuiRenderer";
    public static final String CLS_HUD = "net/minecraft/client/gui/Hud";

    // Initialize ConstantDescs before MethodTypeDesc.ofDescriptor to avoid JDK 25's
    // PrimitiveClassDescImpl <-> ConstantDescs static-initializer ordering cycle.
    private static final ClassDesc CD_INT = ConstantDescs.CD_int;
    private static final ClassDesc CD_ENTITY_CULL = ClassDesc.ofInternalName(BRIDGE_ENTITY_CULL);
    private static final ClassDesc CD_ANIM_SPRITE = ClassDesc.ofInternalName(BRIDGE_ANIM_SPRITE);
    private static final ClassDesc CD_HUD_CACHE = ClassDesc.ofInternalName(BRIDGE_HUD_CACHE);

    private static final ClassDesc CD_LEVEL_EXTRACTOR = ClassDesc.ofInternalName(CLS_LEVEL_EXTRACTOR);
    private static final ClassDesc CD_MINECRAFT = ClassDesc.ofInternalName("net/minecraft/client/Minecraft");
    private static final ClassDesc CD_CLIENT_LEVEL = ClassDesc.ofInternalName(CLS_CLIENT_LEVEL);
    private static final ClassDesc CD_LEVEL_RENDERER =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/LevelRenderer");
    private static final ClassDesc CD_TEXTURE_ATLAS = ClassDesc.ofInternalName(CLS_TEXTURE_ATLAS);
    private static final ClassDesc CD_ATLAS_SPRITE =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/texture/TextureAtlasSprite");
    private static final ClassDesc CD_SINGLE_QUAD_PARTICLE = ClassDesc.ofInternalName(CLS_SINGLE_QUAD_PARTICLE);
    private static final ClassDesc CD_GPU_TEX_VIEW_ARR =
        ClassDesc.ofDescriptor("[Lcom/mojang/renderpearl/api/textures/GpuTextureView;");
    private static final ClassDesc CD_GUI_RENDERER = ClassDesc.ofInternalName(CLS_GUI_RENDERER);
    private static final ClassDesc CD_GUI_RENDER_STATE =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/state/gui/GuiRenderState");
    private static final ClassDesc CD_STAGED_VB =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/StagedVertexBuffer");
    private static final ClassDesc CD_PROJECTION =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/Projection");
    private static final ClassDesc CD_PROJ_BUF =
        ClassDesc.ofInternalName("net/minecraft/client/renderer/ProjectionMatrixBuffer");
    private static final ClassDesc CD_GUI_ITEM_ATLAS =
        ClassDesc.ofInternalName("net/minecraft/client/gui/render/GuiItemAtlas");
    private static final ClassDesc CD_LIST = ClassDesc.ofInternalName("java/util/List");

    private static final String DESC_APPLY_FRUSTUM = "(Lnet/minecraft/client/renderer/culling/Frustum;)V";
    private static final String DESC_EXTRACT_ENTITIES =
        "(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;"
            + "Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V";
    private static final String DESC_IS_ENTITY_VISIBLE =
        "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z";
    private static final String DESC_EXTRACT_BES =
        "(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V";
    private static final String DESC_SHOULD_RENDER =
        "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z";
    private static final String DESC_PARTICLE_EXTRACT =
        "(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lnet/minecraft/client/Camera;F)V";

    private static final MethodTypeDesc MTD_ON_APPLY_FRUSTUM = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/renderer/LevelRenderer;"
            + "Lnet/minecraft/client/renderer/culling/Frustum;)V"
    );
    private static final MethodTypeDesc MTD_ON_BEGIN_ENTITIES = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/renderer/LevelRenderer;"
            + "Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;)V"
    );
    private static final MethodTypeDesc MTD_FILTER_ENTITY_VISIBLE = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/renderer/LevelRenderer;"
            + "Lnet/minecraft/world/entity/Entity;DDDF)Z"
    );
    private static final MethodTypeDesc MTD_EXTRACT_BES = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/multiplayer/ClientLevel;"
            + "Lnet/minecraft/client/renderer/LevelRenderer;Lnet/minecraft/client/Camera;F"
            + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;)Z"
    );
    private static final MethodTypeDesc MTD_TRY_SHOULD_RENDER = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/entity/EntityRenderer;Lnet/minecraft/world/entity/Entity;"
            + "Lnet/minecraft/client/renderer/culling/Frustum;DDDF)I"
    );
    private static final MethodTypeDesc MTD_UPLOAD_ANIM = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/texture/TextureAtlas;Ljava/util/List;"
            + "[Lcom/mojang/renderpearl/api/textures/GpuTextureView;I)Z"
    );
    private static final MethodTypeDesc MTD_ON_ATLAS_CLEAR = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/texture/TextureAtlas;)V"
    );
    private static final MethodTypeDesc MTD_MARK_ATLAS_SPRITE = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V"
    );
    private static final MethodTypeDesc MTD_HUD_RENDER_HEAD = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/gui/render/GuiRenderer;"
            + "Lnet/minecraft/client/renderer/state/gui/GuiRenderState;"
            + "Lnet/minecraft/client/renderer/StagedVertexBuffer;"
            + "Lnet/minecraft/client/renderer/Projection;"
            + "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;"
            + "Lnet/minecraft/client/gui/render/GuiItemAtlas;I)Z"
    );
    private static final MethodTypeDesc MTD_HUD_BEFORE_END_DRAW = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/gui/render/GuiRenderer;Ljava/util/List;"
            + "Lnet/minecraft/client/renderer/StagedVertexBuffer;I"
            + "Lnet/minecraft/client/gui/render/GuiItemAtlas;)V"
    );
    private static final MethodTypeDesc MTD_HUD_RENDERER_VOID = MethodTypeDesc.ofDescriptor(
        "(Lnet/minecraft/client/gui/render/GuiRenderer;)V"
    );

    private static final Map<String, List<Hook>> SIMPLE_HOOKS = Map.ofEntries(
        Map.entry(CLS_RENDER_SECTION, List.of(
            Hook.tail(
                "setSectionMesh",
                "(Lnet/minecraft/client/renderer/chunk/SectionMesh;)Lnet/minecraft/client/renderer/chunk/SectionMesh;",
                BRIDGE_ENTITY_CULL,
                "onSectionMeshChanged",
                "(Lnet/minecraft/client/renderer/chunk/SectionMesh;)V",
                new Arg.Local(TypeKind.REFERENCE, 1)
            )
        )),
        Map.entry(CLS_MODEL_PART, List.of(
            Hook.headVeto(
                "translateAndRotate",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;)V",
                BRIDGE_ENTITY_CULL,
                "translateAndRotate",
                "(Lnet/minecraft/client/model/geom/ModelPart;Lcom/mojang/blaze3d/vertex/PoseStack;)Z",
                new Arg.This(),
                new Arg.Local(TypeKind.REFERENCE, 1)
            )
        )),
        Map.entry(CLS_MODEL_PART_CUBE, List.of(
            Hook.headVeto(
                "compile",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
                BRIDGE_ENTITY_CULL,
                "compileCube",
                "(Lnet/minecraft/client/model/geom/ModelPart$Cube;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lcom/mojang/blaze3d/vertex/VertexConsumer;III)Z",
                new Arg.This(),
                new Arg.Local(TypeKind.REFERENCE, 1),
                new Arg.Local(TypeKind.REFERENCE, 2),
                new Arg.Local(TypeKind.INT, 3),
                new Arg.Local(TypeKind.INT, 4),
                new Arg.Local(TypeKind.INT, 5)
            )
        )),
        Map.entry(CLS_VERTEX_CONSUMER, List.of(
            Hook.head(
                "putBakedQuad",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V",
                BRIDGE_ANIM_SPRITE,
                "markQuadVisible",
                "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V",
                new Arg.Local(TypeKind.REFERENCE, 2)
            ),
            Hook.headVeto(
                "putBakedQuad",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V",
                BRIDGE_ENTITY_CULL,
                "putBakedQuad",
                "(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                    + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;)Z",
                new Arg.This(),
                new Arg.Local(TypeKind.REFERENCE, 1),
                new Arg.Local(TypeKind.REFERENCE, 2),
                new Arg.Local(TypeKind.REFERENCE, 3)
            ),
            Hook.head(
                "putBakedQuadWithGlint",
                "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                    + "Lcom/mojang/blaze3d/vertex/QuadInstance;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;)V",
                BRIDGE_ANIM_SPRITE,
                "markQuadVisible",
                "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V",
                new Arg.Local(TypeKind.REFERENCE, 2)
            )
        )),
        Map.entry(CLS_FLAME_FEATURE, List.of(
            Hook.head(
                "prepare",
                "(Lnet/minecraft/client/renderer/feature/FlameFeatureRenderer$Submit;"
                    + "Lcom/mojang/blaze3d/vertex/VertexConsumer;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
                BRIDGE_ANIM_SPRITE,
                "markFlameSpritesVisible",
                "(Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
                new Arg.Local(TypeKind.REFERENCE, 3),
                new Arg.Local(TypeKind.REFERENCE, 4)
            )
        )),
        Map.entry(CLS_SCREEN_EFFECT, List.of(
            Hook.head(
                "buildSpriteQuad",
                "(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lorg/joml/Matrix4f;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;FFFFFI)V",
                BRIDGE_ANIM_SPRITE,
                "markAtlasSpriteVisible",
                "(Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
                new Arg.Local(TypeKind.REFERENCE, 2)
            )
        )),
        Map.entry(CLS_CLIENT_LEVEL, List.of(
            Hook.head(
                "animateTick",
                "(III)V",
                BRIDGE_ANIM_SPRITE,
                "beginAnimateTick",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;III)V",
                new Arg.This(),
                new Arg.Local(TypeKind.INT, 1),
                new Arg.Local(TypeKind.INT, 2),
                new Arg.Local(TypeKind.INT, 3)
            ),
            Hook.tail(
                "animateTick",
                "(III)V",
                BRIDGE_ANIM_SPRITE,
                "endAnimateTick",
                "()V"
            ),
            Hook.headVeto(
                "doAnimateTick",
                "(IIIILnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/block/Block;"
                    + "Lnet/minecraft/core/BlockPos$MutableBlockPos;)V",
                BRIDGE_ANIM_SPRITE,
                "doAnimateTick",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;IIIILnet/minecraft/util/RandomSource;"
                    + "Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos$MutableBlockPos;)Z",
                new Arg.This(),
                new Arg.Local(TypeKind.INT, 1),
                new Arg.Local(TypeKind.INT, 2),
                new Arg.Local(TypeKind.INT, 3),
                new Arg.Local(TypeKind.INT, 4),
                new Arg.Local(TypeKind.REFERENCE, 5),
                new Arg.Local(TypeKind.REFERENCE, 6),
                new Arg.Local(TypeKind.REFERENCE, 7)
            ),
            Hook.head(
                "sendBlockUpdated",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;I)V",
                BRIDGE_ENTITY_CULL,
                "onBlockChanged",
                "()V"
            ),
            Hook.head(
                "setBlocksDirty",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;)V",
                BRIDGE_ENTITY_CULL,
                "onBlockChanged",
                "()V"
            )
        )),
        Map.entry(CLS_HUD, List.of(
            Hook.headVeto(
                "extractDebugOverlay",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                BRIDGE_HUD_CACHE,
                "shouldSkipDebugOverlay",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/components/DebugScreenOverlay;)Z",
                Arg.THIS,
                Arg.field(CLS_HUD, "debugOverlay", "Lnet/minecraft/client/gui/components/DebugScreenOverlay;")
            ),
            Hook.redirectInvoke(
                "extractVignette",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/Entity;)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/GuiGraphicsExtractor",
                    "blit",
                    "(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIII)V"
                ),
                BRIDGE_HUD_CACHE,
                "blitVignette",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/GuiPipeline;"
                    + "Lnet/minecraft/resources/Identifier;IIFFIIIII)V"
            ),
            Hook.redirectInvoke(
                "extractPortalOverlay",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;F)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/GuiGraphicsExtractor",
                    "blitSprite",
                    "(Lnet/minecraft/client/gui/GuiPipeline;"
                        + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;IIIII)V"
                ),
                BRIDGE_ANIM_SPRITE,
                "blitPortalSprite",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/GuiPipeline;"
                    + "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;IIIII)V"
            )
        ))
    );

    private static final Set<String> CLIENT_TARGETS = Set.of(
        CLS_LEVEL_EXTRACTOR,
        CLS_RENDER_SECTION,
        CLS_ENTITY_RENDERER,
        CLS_MODEL_PART,
        CLS_MODEL_PART_CUBE,
        CLS_VERTEX_CONSUMER,
        CLS_TEXTURE_ATLAS,
        CLS_SINGLE_QUAD_PARTICLE,
        CLS_FLAME_FEATURE,
        CLS_SCREEN_EFFECT,
        CLS_CLIENT_LEVEL,
        CLS_GUI_RENDERER,
        CLS_HUD
    );

    private Mc264SceneHooks() {}

    /** Returns the set of internal class names patched on the given side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? Set.of() : CLIENT_TARGETS;
    }

    /** Returns {@code true} if {@code internalName} is patched on the given side. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return !dedicatedServer && internalName != null && CLIENT_TARGETS.contains(internalName);
    }

    /**
     * Patches {@code classBytes} for {@code internalName}, or returns {@code null} when untouched.
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        ClassHierarchyResolver resolver
    ) {
        if (dedicatedServer || internalName == null || classBytes == null) {
            return null;
        }
        List<Hook> simple = SIMPLE_HOOKS.get(internalName);
        if (simple != null) {
            return ClassFileHooker.apply(classBytes, simple, List.of(), resolver);
        }
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.resolverFor(null);
        return switch (internalName) {
            case CLS_LEVEL_EXTRACTOR -> patchLevelExtractor(classBytes, eff);
            case CLS_ENTITY_RENDERER -> patchEntityRenderer(classBytes, eff);
            case CLS_TEXTURE_ATLAS -> patchTextureAtlas(classBytes, eff);
            case CLS_SINGLE_QUAD_PARTICLE -> patchSingleQuadParticle(classBytes, eff);
            case CLS_GUI_RENDERER -> patchGuiRenderer(classBytes, eff);
            default -> null;
        };
    }

    private static byte[] patchLevelExtractor(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("applyFrustum".equals(name) && DESC_APPLY_FRUSTUM.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode((CodeBuilder code, CodeElement el) -> {
                        if (el instanceof ReturnInstruction) {
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.invokestatic(CD_ENTITY_CULL, "onApplyFrustum", MTD_ON_APPLY_FRUSTUM);
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("extractVisibleEntities".equals(name) && DESC_EXTRACT_ENTITIES.equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.aload(2);
                            code.invokestatic(CD_ENTITY_CULL, "onBeginExtractEntities", MTD_ON_BEGIN_ENTITIES);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("isEntityVisible".equals(name) && DESC_IS_ENTITY_VISIBLE.equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode((CodeBuilder code, CodeElement el) -> {
                        if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.IRETURN) {
                            Label skip = code.newLabel();
                            code.dup();
                            code.ifeq(skip);
                            code.pop();
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.dload(3);
                            code.dload(5);
                            code.dload(7);
                            code.fload(9);
                            code.invokestatic(CD_ENTITY_CULL, "filterEntityVisible", MTD_FILTER_ENTITY_VISIBLE);
                            code.labelBinding(skip);
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("extractVisibleBlockEntities".equals(name) && DESC_EXTRACT_BES.equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "minecraft", CD_MINECRAFT);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "level", CD_CLIENT_LEVEL);
                            code.aload(0);
                            code.getfield(CD_LEVEL_EXTRACTOR, "levelRenderer", CD_LEVEL_RENDERER);
                            code.aload(1);
                            code.fload(2);
                            code.aload(3);
                            code.invokestatic(CD_ENTITY_CULL, "extractVisibleBlockEntities", MTD_EXTRACT_BES);
                            code.ifeq(cont);
                            code.return_();
                            code.labelBinding(cont);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        requireAll(CLS_LEVEL_EXTRACTOR, matched,
            "applyFrustum", "extractVisibleEntities", "isEntityVisible", "extractVisibleBlockEntities");
        return out;
    }

    private static byte[] patchEntityRenderer(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[1];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "shouldRender".equals(mm.methodName().stringValue())
                && DESC_SHOULD_RENDER.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        Label runVanilla = code.newLabel();
                        code.aload(0);
                        code.aload(1);
                        code.aload(2);
                        code.dload(3);
                        code.dload(5);
                        code.dload(7);
                        code.fload(9);
                        code.invokestatic(CD_ENTITY_CULL, "tryShouldRenderEntity", MTD_TRY_SHOULD_RENDER);
                        code.dup();
                        code.iflt(runVanilla);
                        code.ireturn();
                        code.labelBinding(runVanilla);
                        code.pop();
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        requireAll(CLS_ENTITY_RENDERER, matched, "shouldRender");
        return out;
    }

    private static byte[] patchTextureAtlas(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("uploadAnimationFrames".equals(name) && "()V".equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.aload(0);
                            code.getfield(CD_TEXTURE_ATLAS, "animatedTexturesStates", CD_LIST);
                            code.aload(0);
                            code.getfield(CD_TEXTURE_ATLAS, "mipViews", CD_GPU_TEX_VIEW_ARR);
                            code.aload(0);
                            code.getfield(CD_TEXTURE_ATLAS, "maxMipLevel", CD_INT);
                            code.invokestatic(CD_ANIM_SPRITE, "uploadAnimationFrames", MTD_UPLOAD_ANIM);
                            code.ifeq(cont);
                            code.return_();
                            code.labelBinding(cont);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("clearTextureData".equals(name) && "()V".equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_ANIM_SPRITE, "onAtlasClear", MTD_ON_ATLAS_CLEAR);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        requireAll(CLS_TEXTURE_ATLAS, matched, "uploadAnimationFrames", "clearTextureData");
        return out;
    }

    private static byte[] patchSingleQuadParticle(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[1];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "extract".equals(mm.methodName().stringValue())
                && DESC_PARTICLE_EXTRACT.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        code.aload(0);
                        code.getfield(CD_SINGLE_QUAD_PARTICLE, "sprite", CD_ATLAS_SPRITE);
                        code.invokestatic(CD_ANIM_SPRITE, "markAtlasSpriteVisible", MTD_MARK_ATLAS_SPRITE);
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        requireAll(CLS_SINGLE_QUAD_PARTICLE, matched, "extract");
        return out;
    }

    private static byte[] patchGuiRenderer(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (ClassBuilder cb, ClassElement ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("render".equals(name) && "()V".equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "renderState", CD_GUI_RENDER_STATE);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "vertexBuffer", CD_STAGED_VB);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "guiProjection", CD_PROJECTION);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "guiProjectionMatrixBuffer", CD_PROJ_BUF);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "itemAtlas", CD_GUI_ITEM_ATLAS);
                            code.aload(0);
                            code.getfield(CD_GUI_RENDERER, "cachedGuiScale", CD_INT);
                            code.invokestatic(CD_HUD_CACHE, "onRenderHead", MTD_HUD_RENDER_HEAD);
                            code.ifeq(cont);
                            code.return_();
                            code.labelBinding(cont);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            if (el instanceof InvokeInstruction ii
                                && "net/minecraft/client/renderer/StagedVertexBuffer".equals(ii.owner().asInternalName())
                                && "endDraw".equals(ii.name().stringValue())
                                && "()V".equals(ii.type().stringValue())) {
                                matched[1] = true;
                                code.aload(0);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "draws", CD_LIST);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "vertexBuffer", CD_STAGED_VB);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "firstDrawIndexAfterBlur", CD_INT);
                                code.aload(0);
                                code.getfield(CD_GUI_RENDERER, "itemAtlas", CD_GUI_ITEM_ATLAS);
                                code.invokestatic(CD_HUD_CACHE, "onBeforeEndDraw", MTD_HUD_BEFORE_END_DRAW);
                            }
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("invalidateItemAtlas".equals(name) && "()V".equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_HUD_CACHE, "onInvalidate", MTD_HUD_RENDERER_VOID);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("close".equals(name) && "()V".equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_HUD_CACHE, "onClose", MTD_HUD_RENDERER_VOID);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        requireAll(CLS_GUI_RENDERER, matched, "render", "render->endDraw", "invalidateItemAtlas", "close");
        return out;
    }

    private static void requireAll(String owner, boolean[] matched, String... labels) {
        for (int i = 0; i < matched.length; i++) {
            if (!matched[i]) {
                throw new IllegalArgumentException("Required scene hook did not match " + owner + "." + labels[i]);
            }
        }
    }
}