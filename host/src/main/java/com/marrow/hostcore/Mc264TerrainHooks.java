package com.marrow.hostcore;

import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Interfaces;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * JDK 25 {@link ClassFile} bytecode hooks for Minecraft {@code 26.4.1}'s Renderpearl terrain
 * pipeline, 7-bucket per-face-direction culling, terrain shaders, and fast section compilation.
 *
 * <p>Kept strictly free of static references to {@code net.minecraft.*} or {@code com.mojang.*}
 * so {@link HostCoreAgent} can eagerly initialize this class before registering its transformer.
 * All runtime behavior is delegated to {@code com.marrow.mc264.RenderpearlTerrainAccel} and
 * {@code com.marrow.mc264.TerrainShaderAccel}, which are disabled by default on bare Marrow.
 */
public final class Mc264TerrainHooks {
    /**
     * Single-slot metadata attachment interface injected onto selected Minecraft terrain classes
     * so {@code RenderpearlTerrainAccel} avoids reflection and per-frame hash-map lookups.
     */
    public interface MetaHolder {
        /** Returns the attached metadata object, or {@code null}. */
        Object marrow$getMeta();

        /** Stores the attached metadata object. */
        void marrow$setMeta(Object meta);
    }

    /**
     * Dirty-flag and layer-tag interface injected onto {@code UberGpuBuffer} for O(1)
     * empty-upload skipping and O(1) allocation-free invalidation.
     */
    public interface UberTagHolder {
        /** Returns {@code true} when staged uploads, removals, or empty heaps may need work. */
        boolean marrow$isDirty();

        /** Updates the pending-work flag. */
        void marrow$setDirty(boolean dirty);

        /** Returns the packed {@code (layerOrdinal, isIndex)} tag, or {@code 0} if untagged. */
        int marrow$getTag();

        /** Stores the packed {@code (layerOrdinal, isIndex)} tag. */
        void marrow$setTag(int tag);
    }

    /** Internal name of the runtime terrain accelerator. */
    public static final String ACCEL = "com/marrow/mc264/RenderpearlTerrainAccel";
    /** Internal name of the runtime terrain shader accelerator. */
    public static final String SHADER_ACCEL = "com/marrow/mc264/TerrainShaderAccel";
    /** Internal name of the composable terrain shader hook planner/composer. */
    public static final String SHADER_HOOKS = "com/marrow/mc264/TerrainShaderHooks";

    /** Target class: {@code LevelRenderer}. */
    public static final String CLS_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    /** Target class: {@code SectionOcclusionGraph}. */
    public static final String CLS_OCCLUSION_GRAPH = "net/minecraft/client/renderer/SectionOcclusionGraph";
    /** Target class: {@code CompiledSectionMesh}. */
    public static final String CLS_COMPILED_MESH = "net/minecraft/client/renderer/chunk/CompiledSectionMesh";
    /** Target class: {@code SectionRenderDispatcher}. */
    public static final String CLS_DISPATCHER = "net/minecraft/client/renderer/chunk/SectionRenderDispatcher";
    /** Target class: {@code SectionRenderDispatcher$RenderSection}. */
    public static final String CLS_RENDER_SECTION =
        "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection";
    /** Target class: {@code UberGpuBuffer}. */
    public static final String CLS_UBER_BUFFER = "com/mojang/blaze3d/vertex/UberGpuBuffer";
    /** Target class: {@code SectionBufferBuilder}. */
    public static final String CLS_SECTION_BUILDER = "com/mojang/blaze3d/vertex/SectionBufferBuilder";
    /** Target class: {@code MeshData}. */
    public static final String CLS_MESH_DATA = "com/mojang/blaze3d/vertex/MeshData";
    /** Target class: {@code SectionCompiler}. */
    public static final String CLS_SECTION_COMPILER = "net/minecraft/client/renderer/chunk/SectionCompiler";
    /** Target class: {@code SectionCopy}. */
    public static final String CLS_SECTION_COPY = "net/minecraft/client/renderer/chunk/SectionCopy";
    /** Target class: {@code BlockModelLighter$Cache}. */
    public static final String CLS_LIGHT_CACHE = "net/minecraft/client/renderer/block/BlockModelLighter$Cache";
    /** Target class: {@code SectionUpdateTracker}. */
    public static final String CLS_UPDATE_TRACKER = "net/minecraft/client/SectionUpdateTracker";
    /** Target class: {@code SectionUpdateTracker$SectionDirtyState}. */
    public static final String CLS_DIRTY_STATE = "net/minecraft/client/SectionUpdateTracker$SectionDirtyState";
    /** Target class: {@code LevelExtractor}. */
    public static final String CLS_LEVEL_EXTRACTOR = "net/minecraft/client/renderer/extract/LevelExtractor";
    /** Target class: {@code ShaderManager}. */
    public static final String CLS_SHADER_MANAGER = "net/minecraft/client/renderer/ShaderManager";
    /** Target class: {@code GlslCompiler}. */
    public static final String CLS_GLSL_COMPILER = "com/mojang/blaze3d/pipeline/GlslCompiler";
    /** Target class: {@code PipelineBuilder}. */
    public static final String CLS_PIPELINE_BUILDER = "com/mojang/blaze3d/pipeline/PipelineBuilder";
    /** Target class: {@code ChunkSectionsToRender}. */
    public static final String CLS_CHUNK_SECTIONS_TO_RENDER =
        "net/minecraft/client/renderer/chunk/ChunkSectionsToRender";

    private static final String FIELD_META = "marrow$meta";
    private static final String FIELD_DIRTY = "marrow$dirty";
    private static final String FIELD_TAG = "marrow$tag";

    private static final ClassDesc CD_ACCEL = ClassDesc.ofInternalName(ACCEL);
    private static final ClassDesc CD_SHADER_ACCEL = ClassDesc.ofInternalName(SHADER_ACCEL);
    private static final ClassDesc CD_SHADER_HOOKS = ClassDesc.ofInternalName(SHADER_HOOKS);
    private static final ClassDesc CD_META_HOLDER =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
    private static final ClassDesc CD_UBER_TAG_HOLDER =
        ClassDesc.ofInternalName("com/marrow/hostcore/Mc264TerrainHooks$UberTagHolder");

    private static final Set<String> CLIENT_TARGETS = Set.of(
        CLS_LEVEL_RENDERER,
        CLS_OCCLUSION_GRAPH,
        CLS_COMPILED_MESH,
        CLS_DISPATCHER,
        CLS_RENDER_SECTION,
        CLS_UBER_BUFFER,
        CLS_SECTION_BUILDER,
        CLS_MESH_DATA,
        CLS_SECTION_COMPILER,
        CLS_SECTION_COPY,
        CLS_LIGHT_CACHE,
        CLS_UPDATE_TRACKER,
        CLS_DIRTY_STATE,
        CLS_LEVEL_EXTRACTOR,
        CLS_SHADER_MANAGER,
        CLS_GLSL_COMPILER,
        CLS_PIPELINE_BUILDER,
        CLS_CHUNK_SECTIONS_TO_RENDER
    );

    private Mc264TerrainHooks() {}

    /** Returns the immutable set of internal class names targeted for the given side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? Set.of() : CLIENT_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is patched by this hook set. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return !dedicatedServer && internalName != null && CLIENT_TARGETS.contains(internalName);
    }

    /**
     * Patches a single Minecraft {@code 26.4.1} classfile for Renderpearl terrain acceleration.
     *
     * @return patched classfile bytes, or {@code null} when {@code internalName} is not targeted
     *         or {@code classBytes} is {@code null}
     * @throws IllegalStateException if a required target method or bytecode anchor is missing
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        ClassHierarchyResolver resolver
    ) {
        if (dedicatedServer || internalName == null || classBytes == null || !CLIENT_TARGETS.contains(internalName)) {
            return null;
        }
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.offlineResolver(null);
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(eff));
        ClassModel model = cf.parse(classBytes);
        return switch (internalName) {
            case CLS_LEVEL_RENDERER -> patchLevelRenderer(cf, model);
            case CLS_OCCLUSION_GRAPH -> patchOcclusionGraph(cf, model);
            case CLS_COMPILED_MESH -> patchCompiledSectionMesh(cf, model);
            case CLS_DISPATCHER -> patchDispatcher(cf, model);
            case CLS_RENDER_SECTION -> patchRenderSection(cf, model);
            case CLS_UBER_BUFFER -> patchUberBuffer(cf, model);
            case CLS_SECTION_BUILDER -> patchSectionBufferBuilder(cf, model);
            case CLS_MESH_DATA -> patchMeshData(cf, model);
            case CLS_SECTION_COMPILER -> patchSectionCompiler(cf, model);
            case CLS_SECTION_COPY -> patchSectionCopy(cf, model);
            case CLS_LIGHT_CACHE -> patchLightCache(cf, model);
            case CLS_UPDATE_TRACKER -> patchUpdateTracker(cf, model);
            case CLS_DIRTY_STATE -> patchDirtyState(cf, model);
            case CLS_LEVEL_EXTRACTOR -> patchLevelExtractor(cf, model);
            case CLS_SHADER_MANAGER -> patchShaderManager(cf, model);
            case CLS_GLSL_COMPILER -> patchGlslCompiler(cf, model);
            case CLS_PIPELINE_BUILDER -> patchPipelineBuilder(cf, model);
            case CLS_CHUNK_SECTIONS_TO_RENDER -> patchChunkSectionsToRender(cf, model);
            default -> null;
        };
    }

    private static void require(boolean cond, String cls, String detail) {
        if (!cond) {
            throw new IllegalStateException("Mc264TerrainHooks: missing anchor in " + cls + ": " + detail);
        }
    }

    private static boolean hasInterface(ClassModel model, String internalName) {
        for (ClassEntry ce : model.interfaces()) {
            if (internalName.equals(ce.asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private static void emitInterfacesWith(ClassBuilder cb, Interfaces existing, ClassDesc extra) {
        List<ClassDesc> list = new ArrayList<>(existing.interfaces().size() + 1);
        for (ClassEntry ce : existing.interfaces()) {
            list.add(ce.asSymbol());
        }
        if (!list.contains(extra)) {
            list.add(extra);
        }
        cb.withInterfaceSymbols(list);
    }

    private static void emitMetaHolderMembers(ClassBuilder cb, ClassDesc owner, boolean isVolatile) {
        int flags = ClassFile.ACC_PUBLIC | (isVolatile ? ClassFile.ACC_VOLATILE : 0);
        cb.withField(FIELD_META, ConstantDescs.CD_Object, flags);
        cb.withMethodBody(
            "marrow$getMeta",
            MethodTypeDesc.of(ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(owner, FIELD_META, ConstantDescs.CD_Object);
                code.areturn();
            }
        );
        cb.withMethodBody(
            "marrow$setMeta",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.aload(1);
                code.putfield(owner, FIELD_META, ConstantDescs.CD_Object);
                code.return_();
            }
        );
    }

    private static void emitUberTagHolderMembers(ClassBuilder cb, ClassDesc owner) {
        cb.withField(FIELD_DIRTY, ConstantDescs.CD_boolean, ClassFile.ACC_PUBLIC | ClassFile.ACC_VOLATILE);
        cb.withField(FIELD_TAG, ConstantDescs.CD_int, ClassFile.ACC_PUBLIC | ClassFile.ACC_VOLATILE);
        cb.withMethodBody(
            "marrow$isDirty",
            MethodTypeDesc.of(ConstantDescs.CD_boolean),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(owner, FIELD_DIRTY, ConstantDescs.CD_boolean);
                code.ireturn();
            }
        );
        cb.withMethodBody(
            "marrow$setDirty",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_boolean),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.iload(1);
                code.putfield(owner, FIELD_DIRTY, ConstantDescs.CD_boolean);
                code.return_();
            }
        );
        cb.withMethodBody(
            "marrow$getTag",
            MethodTypeDesc.of(ConstantDescs.CD_int),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.getfield(owner, FIELD_TAG, ConstantDescs.CD_int);
                code.ireturn();
            }
        );
        cb.withMethodBody(
            "marrow$setTag",
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int),
            ClassFile.ACC_PUBLIC,
            code -> {
                code.aload(0);
                code.iload(1);
                code.putfield(owner, FIELD_TAG, ConstantDescs.CD_int);
                code.return_();
            }
        );
    }

    private static MethodTransform prependVoidStatic(ClassDesc target, String method) {
        MethodTypeDesc mtd = MethodTypeDesc.of(ConstantDescs.CD_void);
        return MethodTransform.transformingCode(new CodeTransform() {
            @Override
            public void atStart(CodeBuilder cb) {
                cb.invokestatic(target, method, mtd);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement el) {
                cb.with(el);
            }
        });
    }

    private static MethodTransform appendVoidStatic(ClassDesc target, String method) {
        MethodTypeDesc mtd = MethodTypeDesc.of(ConstantDescs.CD_void);
        return MethodTransform.transformingCode((cb, el) -> {
            if (el instanceof ReturnInstruction) {
                cb.invokestatic(target, method, mtd);
            }
            cb.with(el);
        });
    }

    private static boolean isInvoke(CodeElement el, String owner, String name, String desc) {
        return el instanceof InvokeInstruction inv
            && owner.equals(inv.owner().asInternalName())
            && name.equals(inv.name().stringValue())
            && desc.equals(inv.type().stringValue());
    }

    private static byte[] patchLevelRenderer(ClassFile cf, ClassModel model) {
        ClassDesc cdLr = ClassDesc.ofInternalName(CLS_LEVEL_RENDERER);
        ClassDesc cdTexMgr = ClassDesc.ofInternalName("net/minecraft/client/renderer/texture/TextureManager");
        ClassDesc cdLrs = ClassDesc.ofInternalName("net/minecraft/client/renderer/state/level/LevelRenderState");
        ClassDesc cdOrs = ClassDesc.ofInternalName("net/minecraft/client/renderer/state/OptionsRenderState");
        ClassDesc cdGr = ClassDesc.ofInternalName("net/minecraft/client/renderer/GameRenderer");
        String prepDesc = "(Lorg/joml/Matrix4fc;Z)Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;";
        MethodTypeDesc prepHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/LevelRenderer;"
                + "Lorg/joml/Matrix4fc;Z"
                + "Lnet/minecraft/client/renderer/texture/TextureManager;"
                + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;"
                + "Lnet/minecraft/client/renderer/state/OptionsRenderState;)"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;"
        );
        MethodTypeDesc resortHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/LevelRenderer;"
                + "Lnet/minecraft/client/renderer/GameRenderer;"
                + "Lnet/minecraft/world/phys/Vec3;)Z"
        );
        String invDesc = "(Lnet/minecraft/client/multiplayer/ClientLevel;"
            + "Lnet/minecraft/client/Options;"
            + "Lnet/minecraft/client/Camera;"
            + "Lnet/minecraft/client/color/block/BlockColors;)V";

        String dynGpu = "net/minecraft/client/renderer/DynamicGpuData";
        String writeTtDesc = "(Lorg/joml/Matrix4fc;II)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;";
        MethodTypeDesc writeTtHookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/DynamicGpuData;Lorg/joml/Matrix4fc;II"
                + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;"
                + "Lnet/minecraft/client/renderer/state/OptionsRenderState;)"
                + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
        );
        boolean[] matched = new boolean[8];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("prepareChunkRendersIndirect".equals(name) && prepDesc.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label fallback = code.newLabel();
                            code.aload(0);
                            code.aload(1);
                            code.iload(2);
                            code.aload(0);
                            code.getfield(cdLr, "textureManager", cdTexMgr);
                            code.aload(0);
                            code.getfield(cdLr, "levelRenderState", cdLrs);
                            code.aload(0);
                            code.getfield(cdLr, "optionsRenderState", cdOrs);
                            code.invokestatic(CD_ACCEL, "prepareChunkRendersIndirect", prepHookDesc);
                            code.dup();
                            code.ifnull(fallback);
                            code.areturn();
                            code.labelBinding(fallback);
                            code.pop();
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            if (isInvoke(el, dynGpu, "writeTerrainTransform", writeTtDesc)) {
                                matched[6] = true;
                                code.aload(0);
                                code.getfield(cdLr, "levelRenderState", cdLrs);
                                code.aload(0);
                                code.getfield(cdLr, "optionsRenderState", cdOrs);
                                code.invokestatic(CD_ACCEL, "writeTerrainTransform", writeTtHookDesc);
                                return;
                            }
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("prepareChunkRenders".equals(name) && prepDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (isInvoke(el, dynGpu, "writeTerrainTransform", writeTtDesc)) {
                            matched[7] = true;
                            code.aload(0);
                            code.getfield(cdLr, "levelRenderState", cdLrs);
                            code.aload(0);
                            code.getfield(cdLr, "optionsRenderState", cdOrs);
                            code.invokestatic(CD_ACCEL, "writeTerrainTransform", writeTtHookDesc);
                            return;
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("scheduleTranslucentSectionResort".equals(name)
                    && "(Lnet/minecraft/world/phys/Vec3;)V".equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label cont = code.newLabel();
                            code.aload(0);
                            code.aload(0);
                            code.getfield(cdLr, "gameRenderer", cdGr);
                            code.aload(1);
                            code.invokestatic(CD_ACCEL, "shouldSkipTranslucentResort", resortHookDesc);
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
                if ("clearVisibleSections".equals(name) && "()V".equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, appendVoidStatic(CD_ACCEL, "bumpVisibleSectionsEpoch"));
                    return;
                }
                if ("resetLevelRenderData".equals(name) && "()V".equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "onLevelReset"));
                    return;
                }
                if ("invalidateCompiledGeometry".equals(name) && invDesc.equals(desc)) {
                    matched[4] = true;
                    cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "onLevelReset"));
                    return;
                }
                if ("close".equals(name) && "()V".equals(desc)) {
                    matched[5] = true;
                    cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "onLevelRendererClose"));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_LEVEL_RENDERER, "prepareChunkRendersIndirect");
        require(matched[1], CLS_LEVEL_RENDERER, "scheduleTranslucentSectionResort");
        require(matched[2], CLS_LEVEL_RENDERER, "clearVisibleSections");
        require(matched[3], CLS_LEVEL_RENDERER, "resetLevelRenderData");
        require(matched[4], CLS_LEVEL_RENDERER, "invalidateCompiledGeometry");
        require(matched[5], CLS_LEVEL_RENDERER, "close");
        require(matched[6], CLS_LEVEL_RENDERER, "prepareChunkRendersIndirect.writeTerrainTransform");
        require(matched[7], CLS_LEVEL_RENDERER, "prepareChunkRenders.writeTerrainTransform");
        return out;
    }

    private static byte[] patchOcclusionGraph(ClassFile cf, ClassModel model) {
        String addDesc = "(Lnet/minecraft/client/renderer/culling/Frustum;Ljava/util/List;Ljava/util/List;)V";
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "addSectionsInFrustum".equals(mm.methodName().stringValue())
                && addDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, appendVoidStatic(CD_ACCEL, "bumpVisibleSectionsEpoch"));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_OCCLUSION_GRAPH, "addSectionsInFrustum");
        return out;
    }

    private static byte[] patchCompiledSectionMesh(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_COMPILED_MESH);
        String initDesc = "(Lnet/minecraft/client/renderer/chunk/TranslucencyPointOfView;"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;J)V";
        MethodTypeDesc onInitDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
                + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;)V"
        );
        MethodTypeDesc onCloseDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;)V"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("<init>".equals(name) && initDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.aload(2);
                                code.invokestatic(CD_ACCEL, "onCompiledSectionMeshInit", onInitDesc);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("close".equals(name) && "()V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onCompiledSectionMeshClose", onCloseDesc);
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
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, true);
                }
            }
        });
        require(matched[0], CLS_COMPILED_MESH, "<init>");
        require(matched[1], CLS_COMPILED_MESH, "close");
        return out;
    }

    private static byte[] patchDispatcher(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_DISPATCHER);
        String initDesc = "(Lnet/minecraft/TracingExecutor;"
            + "Lnet/minecraft/client/renderer/RenderBuffers;"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler;"
            + "Ljava/util/function/Consumer;)V";
        String stagingCreateDesc = "(Ljava/lang/String;Lcom/mojang/renderpearl/api/device/GpuDevice;I)"
            + "Lcom/mojang/blaze3d/vertex/StagingBuffer;";
        String lambdaDesc = "(IILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$SectionUberBuffers;";
        MethodTypeDesc adjHeapDesc = MethodTypeDesc.ofDescriptor(
            "(ILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)I"
        );
        MethodTypeDesc regDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lcom/mojang/blaze3d/vertex/UberGpuBuffer;"
                + "Lcom/mojang/blaze3d/vertex/UberGpuBuffer;)V"
        );
        MethodTypeDesc skipUploadDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;)Z"
        );
        MethodTypeDesc disposeDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;)V"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[5];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("<init>".equals(name) && initDesc.equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (isInvoke(el, "com/mojang/blaze3d/vertex/StagingBuffer", "create", stagingCreateDesc)) {
                                matched[0] = true;
                                code.invokestatic(
                                    CD_ACCEL, "createStagingBuffer", MethodTypeDesc.ofDescriptor(stagingCreateDesc)
                                );
                                return;
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("lambda$new$0".equals(name) && lambdaDesc.equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.iload(2);
                                code.aload(3);
                                code.invokestatic(CD_ACCEL, "adjustVertexHeapSize", adjHeapDesc);
                                code.istore(2);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                if (el instanceof ConstantInstruction ci
                                    && ci.constantValue() instanceof Integer iv
                                    && iv.intValue() == 33_554_432) {
                                    matched[2] = true;
                                    code.with(el);
                                    code.aload(3);
                                    code.invokestatic(CD_ACCEL, "adjustIndexHeapSize", adjHeapDesc);
                                    return;
                                }
                                if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                                    code.aload(0);
                                    code.aload(3);
                                    code.aload(4);
                                    code.aload(5);
                                    code.invokestatic(CD_ACCEL, "registerUberBuffers", regDesc);
                                }
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("uploadTerrainBuffersToGpu".equals(name) && "()V".equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label cont = code.newLabel();
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "shouldSkipUpload", skipUploadDesc);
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
                    if ("dispose".equals(name) && "()V".equals(desc)) {
                        matched[4] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onDispatcherDispose", disposeDesc);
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
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, true);
                }
            }
        });
        require(matched[0], CLS_DISPATCHER, "<init> StagingBuffer.create");
        require(matched[1], CLS_DISPATCHER, "lambda$new$0");
        require(matched[2], CLS_DISPATCHER, "lambda$new$0 index heap size constant");
        require(matched[3], CLS_DISPATCHER, "uploadTerrainBuffersToGpu");
        require(matched[4], CLS_DISPATCHER, "dispose");
        return out;
    }

    private static byte[] patchRenderSection(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_RENDER_SECTION);
        ClassDesc cdDisp = ClassDesc.ofInternalName(CLS_DISPATCHER);
        String setMeshDesc = "(Lnet/minecraft/client/renderer/chunk/SectionMesh;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionMesh;";
        String vbCbDesc = "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)V";
        String ibCbDesc = "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;Z)V";
        MethodTypeDesc onUploadDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;"
                + "Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;Z)V"
        );
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("setSectionMesh".equals(name) && setMeshDesc.equals(desc)) {
                    matched[0] = true;
                    MethodTypeDesc repDesc = MethodTypeDesc.ofDescriptor(
                        "(Lnet/minecraft/client/renderer/chunk/SectionMesh;"
                        + "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)V");
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                            code.dup();
                            code.aload(0);
                            code.invokestatic(CD_ACCEL, "onSectionMeshReplaced", repDesc);
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("reset".equals(name) && "()V".equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, appendVoidStatic(CD_ACCEL, "bumpMeshAndOccEpoch"));
                    return;
                }
                if ("vertexBufferUploadCallback".equals(name) && vbCbDesc.equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(cdSelf, "this$0", cdDisp);
                            code.aload(1);
                            code.aload(2);
                            code.iconst_0();
                            code.invokestatic(CD_ACCEL, "onLayerBufferUploaded", onUploadDesc);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("indexBufferUploadCallback".equals(name) && ibCbDesc.equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.getfield(cdSelf, "this$0", cdDisp);
                            code.aload(1);
                            code.aload(2);
                            code.iconst_1();
                            code.invokestatic(CD_ACCEL, "onLayerBufferUploaded", onUploadDesc);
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
        require(matched[0], CLS_RENDER_SECTION, "setSectionMesh");
        require(matched[1], CLS_RENDER_SECTION, "reset");
        require(matched[2], CLS_RENDER_SECTION, "vertexBufferUploadCallback");
        require(matched[3], CLS_RENDER_SECTION, "indexBufferUploadCallback");
        return out;
    }

    private static byte[] patchUberBuffer(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_UBER_BUFFER);
        String addDesc = "(Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/UberGpuBuffer$UploadCallback;"
            + "Ljava/nio/ByteBuffer;)Z";
        String uploadDesc = "(Lcom/mojang/renderpearl/api/device/GpuDevice;"
            + "Lcom/mojang/blaze3d/vertex/StagingBuffer$Uploader;)Z";
        MethodTypeDesc onFreeDesc = MethodTypeDesc.ofDescriptor("(ILjava/lang/Object;)V");
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$UberTagHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[5];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_UBER_TAG_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("addAllocation".equals(name) && addDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.iconst_1();
                                code.putfield(cdSelf, FIELD_DIRTY, ConstantDescs.CD_boolean);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("removeAllocation".equals(name) && "(Ljava/lang/Object;)V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.iconst_1();
                                code.putfield(cdSelf, FIELD_DIRTY, ConstantDescs.CD_boolean);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("freeAllocation".equals(name) && "(Ljava/lang/Object;)V".equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.getfield(cdSelf, FIELD_TAG, ConstantDescs.CD_int);
                                code.aload(1);
                                code.invokestatic(CD_ACCEL, "onUberFree", onFreeDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("uploadStagedAllocations".equals(name) && uploadDesc.equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.IRETURN) {
                                // Keep dirty=true when a heap was created or reclaimed so a second
                                // completely-free heap is still checked next frame.
                                code.dup();
                                code.aload(0);
                                code.swap();
                                code.putfield(cdSelf, FIELD_DIRTY, ConstantDescs.CD_boolean);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("close".equals(name) && "()V".equals(desc)) {
                        matched[4] = true;
                        cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "bumpMeshAndOccEpoch"));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_UBER_TAG_HOLDER);
                }
                if (!already) {
                    emitUberTagHolderMembers(cb, cdSelf);
                }
            }
        });
        require(matched[0], CLS_UBER_BUFFER, "addAllocation");
        require(matched[1], CLS_UBER_BUFFER, "removeAllocation");
        require(matched[2], CLS_UBER_BUFFER, "freeAllocation");
        require(matched[3], CLS_UBER_BUFFER, "uploadStagedAllocations");
        require(matched[4], CLS_UBER_BUFFER, "close");
        return out;
    }

    private static byte[] patchSectionBufferBuilder(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_SECTION_BUILDER);
        ClassDesc cdBuf = ClassDesc.ofInternalName("com/mojang/blaze3d/vertex/ByteBufferBuilder");
        ClassDesc cdLayer = ClassDesc.ofInternalName("net/minecraft/client/renderer/chunk/ChunkSectionLayer");
        ClassDesc cdTopo = ClassDesc.ofInternalName("com/mojang/renderpearl/api/pipeline/PrimitiveTopology");
        ClassDesc cdList = ClassDesc.ofInternalName("java/util/ArrayList");
        String regDesc = "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)I";
        String writeDesc = "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V";
        MethodTypeDesc tryRegDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                + "Ljava/util/ArrayList;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)I"
        );
        MethodTypeDesc buildStartDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;)V"
        );
        MethodTypeDesc buildEndDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/MeshData;"
                + "Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;"
                + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lcom/mojang/renderpearl/api/pipeline/PrimitiveTopology;"
                + "Ljava/util/ArrayList;)V"
        );
        MethodTypeDesc tryWriteDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;"
                + "Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;)Z"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[3];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("getOrRegisterBakedQuad".equals(name) && regDesc.equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.aload(1);
                                code.aload(0);
                                code.getfield(cdSelf, "bakedQuads", cdList);
                                code.aload(0);
                                code.getfield(cdSelf, "layer", cdLayer);
                                code.invokestatic(CD_ACCEL, "tryGetOrRegisterBakedQuad", tryRegDesc);
                                code.dup();
                                code.iflt(fallback);
                                code.ireturn();
                                code.labelBinding(fallback);
                                code.pop();
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("build".equals(name) && "()Lcom/mojang/blaze3d/vertex/MeshData;".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onSectionBufferBuildStart", buildStartDesc);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                                    code.dup();
                                    code.aload(0);
                                    code.aload(0);
                                    code.getfield(cdSelf, "layer", cdLayer);
                                    code.aload(0);
                                    code.getfield(cdSelf, "primitiveTopology", cdTopo);
                                    code.aload(0);
                                    code.getfield(cdSelf, "bakedQuads", cdList);
                                    code.invokestatic(CD_ACCEL, "onSectionBufferBuilt", buildEndDesc);
                                }
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("writeBakedQuad".equals(name) && writeDesc.equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.aload(0);
                                code.getfield(cdSelf, "buffer", cdBuf);
                                code.aload(1);
                                code.invokestatic(CD_ACCEL, "tryWriteCompactBakedQuad", tryWriteDesc);
                                code.ifeq(fallback);
                                code.return_();
                                code.labelBinding(fallback);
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
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, false);
                }
            }
        });
        require(matched[0], CLS_SECTION_BUILDER, "getOrRegisterBakedQuad");
        require(matched[1], CLS_SECTION_BUILDER, "build");
        require(matched[2], CLS_SECTION_BUILDER, "writeBakedQuad");
        return out;
    }

    private static byte[] patchMeshData(ClassFile cf, ClassModel model) {
        String decodeDesc = "(Ljava/nio/ByteBuffer;ILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
            + "Lcom/mojang/blaze3d/vertex/CompactVectorArray;I)V";
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/nio/ByteBuffer;ILnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
                + "Lcom/mojang/blaze3d/vertex/CompactVectorArray;I)Z"
        );
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "decodeQuadCentroidsFromPerFaceData".equals(mm.methodName().stringValue())
                && decodeDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        Label fallback = code.newLabel();
                        code.aload(0);
                        code.iload(1);
                        code.aload(2);
                        code.aload(3);
                        code.iload(4);
                        code.invokestatic(CD_ACCEL, "tryDecodeCompactQuadCentroids", hookDesc);
                        code.ifeq(fallback);
                        code.return_();
                        code.labelBinding(fallback);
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
        require(matched[0], CLS_MESH_DATA, "decodeQuadCentroidsFromPerFaceData");
        return out;
    }

    private static byte[] patchSectionCompiler(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_SECTION_COMPILER);
        ClassDesc cdFluidSet = ClassDesc.ofInternalName("net/minecraft/client/renderer/block/FluidStateModelSet");
        String compileDesc = "(Lnet/minecraft/core/SectionPos;"
            + "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;"
            + "Lcom/mojang/blaze3d/vertex/VertexSorting;"
            + "Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;";
        String fluidTessDesc = "(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/client/renderer/block/FluidRenderer$Output;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/material/FluidState;)V";
        String fluidTessRedirectDesc = "(Lnet/minecraft/client/renderer/block/FluidRenderer;"
            + fluidTessDesc.substring(1);
        MethodTypeDesc startDesc = MethodTypeDesc.ofDescriptor("(Lnet/minecraft/core/SectionPos;)[B");
        MethodTypeDesc opaqueDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/core/BlockPos;[BLnet/minecraft/world/level/block/state/BlockState;)V"
        );
        MethodTypeDesc fluidDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/block/FluidStateModelSet;"
                + "Lnet/minecraft/world/level/material/FluidState;)V"
        );
        MethodTypeDesc endDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;)V"
        );
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "compile".equals(mm.methodName().stringValue())
                && compileDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    private int occSlot = -1;
                    private int stateSlot = -1;

                    @Override
                    public void atStart(CodeBuilder code) {
                        occSlot = code.allocateLocal(TypeKind.REFERENCE);
                        stateSlot = code.allocateLocal(TypeKind.REFERENCE);
                        code.aconst_null();
                        code.astore(stateSlot);
                        code.aload(1);
                        code.invokestatic(CD_ACCEL, "onSectionCompileStart", startDesc);
                        code.astore(occSlot);
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        if (isInvoke(el, "net/minecraft/world/level/block/state/BlockState", "isSolidRender", "()Z")) {
                            matched[2] = true;
                            code.dup();
                            code.astore(stateSlot);
                        } else if (isInvoke(el, "net/minecraft/client/renderer/chunk/VisGraph", "setOpaque", "(Lnet/minecraft/core/BlockPos;)V")) {
                            matched[3] = true;
                            Label skipOcc = code.newLabel();
                            code.aload(occSlot);
                            code.ifnull(skipOcc);
                            code.dup();
                            code.aload(occSlot);
                            code.aload(stateSlot);
                            code.invokestatic(CD_ACCEL, "onSectionOpaqueBlock", opaqueDesc);
                            code.labelBinding(skipOcc);
                        } else if (isInvoke(el, "net/minecraft/client/renderer/block/FluidRenderer", "tesselate", fluidTessDesc)
                            || isInvoke(el, Mc264Hooks.FLUIDS_CLIENT, "onTesselateFluid", fluidTessRedirectDesc)) {
                            matched[1] = true;
                            // Top of stack is FluidState; peek it without touching local slots.
                            code.dup();
                            code.aload(0);
                            code.getfield(cdSelf, "fluidModelSet", cdFluidSet);
                            code.swap();
                            code.invokestatic(CD_ACCEL, "onSectionFluid", fluidDesc);
                        } else if (el instanceof ReturnInstruction ri && ri.opcode() == Opcode.ARETURN) {
                            code.dup();
                            code.invokestatic(CD_ACCEL, "onSectionCompileEnd", endDesc);
                        }
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_SECTION_COMPILER, "compile");
        require(matched[1], CLS_SECTION_COMPILER, "FluidRenderer.tesselate");
        require(matched[2], CLS_SECTION_COMPILER, "BlockState.isSolidRender");
        require(matched[3], CLS_SECTION_COMPILER, "VisGraph.setOpaque");
        return out;
    }

    private static byte[] patchSectionCopy(ClassFile cf, ClassModel model) {
        String copyDesc = "(Ljava/util/Map;)Lcom/google/common/collect/ImmutableMap;";
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "<init>".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/world/level/chunk/LevelChunk;I)V".equals(mm.methodType().stringValue())) {
                cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                    if (isInvoke(el, "com/google/common/collect/ImmutableMap", "copyOf", copyDesc)) {
                        matched[0] = true;
                        code.invokestatic(CD_ACCEL, "copyBlockEntities", MethodTypeDesc.ofDescriptor(copyDesc));
                        return;
                    }
                    code.with(el);
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_SECTION_COPY, "ImmutableMap.copyOf");
        return out;
    }

    private static byte[] patchLightCache(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_LIGHT_CACHE);
        String shadeDesc = "(Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/core/BlockPos;)F";
        String packedDesc = "(Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/core/BlockPos;)I";
        MethodTypeDesc selfVoid = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V");
        MethodTypeDesc tryShadeDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/Object;Lnet/minecraft/world/level/block/state/BlockState;"
                + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/core/BlockPos;)F"
        );
        MethodTypeDesc tryPackedDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/Object;Lnet/minecraft/world/level/BlockAndLightGetter;"
                + "Lnet/minecraft/core/BlockPos;)I"
        );
        boolean already = hasInterface(model, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder");
        boolean[] sawIfaces = { false };
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof Interfaces inf) {
                    sawIfaces[0] = true;
                    emitInterfacesWith(cb, inf, CD_META_HOLDER);
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("enable".equals(name) && "()V".equals(desc)) {
                        matched[0] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onLightCacheEnable", selfVoid);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("disable".equals(name) && "()V".equals(desc)) {
                        matched[1] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                            if (el instanceof ReturnInstruction) {
                                code.aload(0);
                                code.invokestatic(CD_ACCEL, "onLightCacheDisable", selfVoid);
                            }
                            code.with(el);
                        }));
                        return;
                    }
                    if ("getShadeBrightness".equals(name) && shadeDesc.equals(desc)) {
                        matched[2] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                Label popFallback = code.newLabel();
                                code.aload(0);
                                code.getfield(cdSelf, "enabled", ConstantDescs.CD_boolean);
                                code.ifeq(fallback);
                                code.aload(0);
                                code.aload(1);
                                code.aload(2);
                                code.aload(3);
                                code.invokestatic(CD_ACCEL, "tryGetShadeBrightness", tryShadeDesc);
                                code.dup();
                                code.invokestatic(
                                    ConstantDescs.CD_Float, "isNaN", MethodTypeDesc.ofDescriptor("(F)Z")
                                );
                                code.ifne(popFallback);
                                code.freturn();
                                code.labelBinding(popFallback);
                                code.pop();
                                code.labelBinding(fallback);
                            }

                            @Override
                            public void accept(CodeBuilder code, CodeElement el) {
                                code.with(el);
                            }
                        }));
                        return;
                    }
                    if ("lambda$new$2".equals(name) && packedDesc.equals(desc)) {
                        matched[3] = true;
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder code) {
                                Label fallback = code.newLabel();
                                code.aload(0);
                                code.aload(1);
                                code.aload(2);
                                code.invokestatic(CD_ACCEL, "tryGetPackedBrightness", tryPackedDesc);
                                code.dup();
                                code.loadConstant(Integer.MAX_VALUE);
                                code.if_icmpeq(fallback);
                                code.ireturn();
                                code.labelBinding(fallback);
                                code.pop();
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
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (!sawIfaces[0]) {
                    cb.withInterfaceSymbols(CD_META_HOLDER);
                }
                if (!already) {
                    emitMetaHolderMembers(cb, cdSelf, false);
                }
            }
        });
        require(matched[0], CLS_LIGHT_CACHE, "enable");
        require(matched[1], CLS_LIGHT_CACHE, "disable");
        require(matched[2], CLS_LIGHT_CACHE, "getShadeBrightness");
        require(matched[3], CLS_LIGHT_CACHE, "lambda$new$2");
        return out;
    }

    private static byte[] patchUpdateTracker(ClassFile cf, ClassModel model) {
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "<init>".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/world/level/LevelHeightAccessor;I)V".equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, appendVoidStatic(CD_ACCEL, "bumpDirtyMutationEpoch"));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_UPDATE_TRACKER, "<init>");
        return out;
    }

    private static byte[] patchDirtyState(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_DIRTY_STATE);
        MethodTypeDesc voidMtd = MethodTypeDesc.of(ConstantDescs.CD_void);
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("setDirty".equals(name) && "(Z)V".equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, prependVoidStatic(CD_ACCEL, "bumpDirtyMutationEpoch"));
                    return;
                }
                if ("setSectionNode".equals(name) && "(J)V".equals(desc)) {
                    matched[1] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            Label same = code.newLabel();
                            code.aload(0);
                            code.getfield(cdSelf, "sectionNode", ConstantDescs.CD_long);
                            code.lload(1);
                            code.lcmp();
                            code.ifeq(same);
                            code.invokestatic(CD_ACCEL, "bumpDirtyMutationEpoch", voidMtd);
                            code.labelBinding(same);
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
        require(matched[0], CLS_DIRTY_STATE, "setDirty");
        require(matched[1], CLS_DIRTY_STATE, "setSectionNode");
        return out;
    }

    private static byte[] patchLevelExtractor(ClassFile cf, ClassModel model) {
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_LEVEL_EXTRACTOR);
        ClassDesc cdTracker = ClassDesc.ofInternalName(CLS_UPDATE_TRACKER);
        ClassDesc cdLevel = ClassDesc.ofInternalName("net/minecraft/client/multiplayer/ClientLevel");
        ClassDesc cdLr = ClassDesc.ofInternalName(CLS_LEVEL_RENDERER);
        ClassDesc cdLrs = ClassDesc.ofInternalName("net/minecraft/client/renderer/state/level/LevelRenderState");
        String extractDesc = "(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V";
        String rrcInternal = "net/minecraft/client/renderer/chunk/RenderRegionCache";
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/SectionUpdateTracker;"
                + "Lnet/minecraft/client/multiplayer/ClientLevel;"
                + "Lnet/minecraft/client/renderer/LevelRenderer;"
                + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;)Z"
        );
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "extract".equals(mm.methodName().stringValue())
                && extractDesc.equals(mm.methodType().stringValue())) {
                CodeModel cm = mm.code().orElseThrow();
                // Locate the exit label of the visibleSections dirty-scan loop immediately
                // following `new RenderRegionCache`.
                Label exitLabel = findDirtyScanExitLabel(cm, rrcInternal);
                require(exitLabel != null, CLS_LEVEL_EXTRACTOR, "extract dirty-scan loop exit label");
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    private boolean injected;

                    @Override
                    public void accept(CodeBuilder code, CodeElement el) {
                        if (!injected && el instanceof NewObjectInstruction noi
                            && rrcInternal.equals(noi.className().asInternalName())) {
                            injected = true;
                            matched[0] = true;
                            code.aload(0);
                            code.getfield(cdSelf, "sectionUpdateTracker", cdTracker);
                            code.aload(0);
                            code.getfield(cdSelf, "level", cdLevel);
                            code.aload(0);
                            code.getfield(cdSelf, "levelRenderer", cdLr);
                            code.aload(0);
                            code.getfield(cdSelf, "levelRenderState", cdLrs);
                            code.invokestatic(CD_ACCEL, "tryExtractDirtySections", hookDesc);
                            code.ifne(exitLabel);
                        }
                        code.with(el);
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        require(matched[0], CLS_LEVEL_EXTRACTOR, "extract new RenderRegionCache");
        return out;
    }

    private static Label findDirtyScanExitLabel(CodeModel cm, String rrcInternal) {
        boolean sawNew = false;
        boolean sawHasNext = false;
        for (CodeElement el : cm) {
            if (!sawNew) {
                if (el instanceof NewObjectInstruction noi
                    && rrcInternal.equals(noi.className().asInternalName())) {
                    sawNew = true;
                }
            } else if (!sawHasNext) {
                if (isInvoke(el, "java/util/Iterator", "hasNext", "()Z")) {
                    sawHasNext = true;
                }
            } else if (el instanceof BranchInstruction bi && bi.opcode() == Opcode.IFEQ) {
                return bi.target();
            }
        }
        return null;
    }

    private static byte[] patchShaderManager(ClassFile cf, ClassModel model) {
        String loadShaderDesc = "(Lnet/minecraft/resources/Identifier;"
            + "Lnet/minecraft/server/packs/resources/Resource;"
            + "Lcom/mojang/renderpearl/api/pipeline/ShaderType;"
            + "Lcom/google/common/collect/ImmutableMap$Builder;)V";
        String loadIncludeDesc = "(Lnet/minecraft/resources/Identifier;"
            + "Lnet/minecraft/server/packs/resources/Resource;"
            + "Lcom/google/common/collect/ImmutableMap$Builder;)V";
        String createIncDesc = "(Lnet/minecraft/resources/Identifier;Ljava/lang/String;)"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource$CachedIncludeSource;";
        String applyDesc = "(Lcom/mojang/blaze3d/pipeline/PipelineBuilder;"
            + "Lnet/minecraft/client/renderer/ShaderManager$PendingResults;)V";
        String setCacheDesc = "(Lcom/mojang/blaze3d/pipeline/PipelineCache;)"
            + "Lcom/mojang/blaze3d/pipeline/PipelineCache;";
        MethodTypeDesc txShaderDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/String;Lnet/minecraft/resources/Identifier;"
                + "Lcom/mojang/renderpearl/api/pipeline/ShaderType;)Ljava/lang/String;"
        );
        MethodTypeDesc onApplyDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/pipeline/ShaderSource;)V"
        );
        ClassDesc cdPending = ClassDesc.ofInternalName("net/minecraft/client/renderer/ShaderManager$PendingResults");
        ClassDesc cdConfigs = ClassDesc.ofInternalName("net/minecraft/client/renderer/ShaderManager$Configs");

        String loadConfigsDesc = "(Lnet/minecraft/server/packs/resources/ResourceManager;)"
            + "Lnet/minecraft/client/renderer/ShaderManager$Configs;";
        MethodTypeDesc beginReloadDesc = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/server/packs/resources/ResourceManager;)V"
        );
        boolean[] matched = new boolean[4];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("loadConfigs".equals(name) && loadConfigsDesc.equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                        @Override
                        public void atStart(CodeBuilder code) {
                            code.aload(0);
                            code.invokestatic(CD_SHADER_HOOKS, "beginReload", beginReloadDesc);
                        }

                        @Override
                        public void accept(CodeBuilder code, CodeElement el) {
                            code.with(el);
                        }
                    }));
                    return;
                }
                if ("loadShader".equals(name) && loadShaderDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        code.with(el);
                        if (isInvoke(el, "net/minecraft/server/packs/resources/Resource",
                            "readAllAsString", "()Ljava/lang/String;")) {
                            matched[0] = true;
                            code.aload(0);
                            code.aload(2);
                            code.invokestatic(CD_SHADER_ACCEL, "transformShaderSource", txShaderDesc);
                        }
                    }));
                    return;
                }
                if ("loadInclude".equals(name) && loadIncludeDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (isInvoke(el, "com/mojang/blaze3d/pipeline/ShaderSource$CachedIncludeSource",
                            "create", createIncDesc)) {
                            matched[1] = true;
                            code.invokestatic(
                                CD_SHADER_ACCEL, "createIncludeSource", MethodTypeDesc.ofDescriptor(createIncDesc)
                            );
                            return;
                        }
                        code.with(el);
                    }));
                    return;
                }
                if ("apply".equals(name) && applyDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        code.with(el);
                        if (isInvoke(el, "com/mojang/blaze3d/systems/RenderSystem",
                            "setCurrentPipelineCache", setCacheDesc)) {
                            matched[2] = true;
                            code.aload(2);
                            code.getfield(cdPending, "configs", cdConfigs);
                            code.invokestatic(CD_SHADER_ACCEL, "onShaderConfigsApplied", onApplyDesc);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_SHADER_MANAGER, "loadShader readAllAsString");
        require(matched[1], CLS_SHADER_MANAGER, "loadInclude CachedIncludeSource.create");
        require(matched[2], CLS_SHADER_MANAGER, "apply setCurrentPipelineCache");
        require(matched[3], CLS_SHADER_MANAGER, "loadConfigs");
        return out;
    }

    private static byte[] patchGlslCompiler(ClassFile cf, ClassModel model) {
        String compileDesc = "(Ljava/lang/String;Ljava/lang/String;"
            + "Lcom/mojang/renderpearl/api/pipeline/ShaderType;"
            + "Lnet/minecraft/client/renderer/ShaderDefines;"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource;"
            + "Lcom/mojang/renderpearl/api/device/DeviceInfo;)Ljava/nio/ByteBuffer;";
        MethodTypeDesc hookDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/String;Lcom/mojang/renderpearl/api/pipeline/ShaderType;"
                + "Lnet/minecraft/client/renderer/ShaderDefines;"
                + "Lcom/mojang/renderpearl/api/device/DeviceInfo;)Ljava/lang/String;"
        );
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "compileToSpv".equals(mm.methodName().stringValue())
                && compileDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        code.aload(2);
                        code.aload(3);
                        code.aload(4);
                        code.aload(6);
                        code.invokestatic(CD_SHADER_ACCEL, "transformBeforeCompile", hookDesc);
                        code.astore(2);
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
        require(matched[0], CLS_GLSL_COMPILER, "compileToSpv");
        return out;
    }

    private static byte[] patchPipelineBuilder(ClassFile cf, ClassModel model) {
        String genDesc = "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
            + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)"
            + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$CreateInfo;";
        String compileDesc = "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
            + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;"
            + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)"
            + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$Pending;";
        MethodTypeDesc extendDesc = MethodTypeDesc.ofDescriptor(
            "(Ljava/util/List;Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
                + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)Ljava/util/List;"
        );
        MethodTypeDesc retryDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$Pending;"
                + "Lcom/mojang/blaze3d/pipeline/PipelineBuilder;"
                + "Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
                + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;"
                + "Lcom/mojang/blaze3d/pipeline/ShaderSource;)"
                + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$Pending;"
        );
        boolean[] matched = new boolean[2];
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if ("generateBackendCreateInfo".equals(name) && genDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        code.with(el);
                        if (isInvoke(el, "com/mojang/blaze3d/pipeline/RenderPipeline",
                            "getBindGroupLayouts", "()Ljava/util/List;")) {
                            matched[0] = true;
                            code.aload(1);
                            code.aload(3);
                            code.invokestatic(CD_SHADER_HOOKS, "extendBindGroupLayouts", extendDesc);
                        }
                    }));
                    return;
                }
                if ("compilePipeline".equals(name) && compileDesc.equals(desc)) {
                    cb.transformMethod(mm, MethodTransform.transformingCode((code, el) -> {
                        if (el instanceof ReturnInstruction ri && ri.typeKind() == TypeKind.REFERENCE) {
                            matched[1] = true;
                            code.aload(0);
                            code.aload(1);
                            code.aload(2);
                            code.aload(3);
                            code.invokestatic(CD_SHADER_HOOKS, "retryIfFailed", retryDesc);
                        }
                        code.with(el);
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        require(matched[0], CLS_PIPELINE_BUILDER, "generateBackendCreateInfo getBindGroupLayouts");
        require(matched[1], CLS_PIPELINE_BUILDER, "compilePipeline areturn");
        return out;
    }

    private static byte[] patchChunkSectionsToRender(ClassFile cf, ClassModel model) {
        String renderLayersDesc = "([Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"
            + "Lcom/mojang/renderpearl/api/textures/GpuSampler;"
            + "Lcom/mojang/renderpearl/api/commands/RenderPass;"
            + "Lcom/mojang/renderpearl/api/textures/GpuTextureView;"
            + "Lcom/mojang/renderpearl/api/textures/GpuTextureView;"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;"
            + "ZLnet/minecraft/client/renderer/oit/OitStage;Z)V";
        MethodTypeDesc bindDesc = MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"
        );
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof MethodModel mm && mm.code().isPresent()
                && "renderLayers".equals(mm.methodName().stringValue())
                && renderLayersDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        code.aload(3);
                        code.invokestatic(CD_SHADER_HOOKS, "bindForVanillaPass", bindDesc);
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
        require(matched[0], CLS_CHUNK_SECTIONS_TO_RENDER, "renderLayers");
        return out;
    }
}
