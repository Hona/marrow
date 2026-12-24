package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.InvokeMatch;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Declarative JDK 25 {@link ClassFileHooker} hook table for Renderpearl Vulkan backend,
 * frontend, and frame-graph acceleration on unobfuscated Minecraft {@code 26.4.1}.
 *
 * <p>Kept strictly separate from {@link Mc264Hooks} and references zero Minecraft or LWJGL
 * types so {@link HostCoreAgent} can eagerly initialize it before registering its transformer.
 * All runtime hooks are client-only and disabled by default on bare Marrow until
 * {@code RenderAccelState.stateDedup} is enabled.
 */
public final class Mc264RenderAccelHooks {

    public static final String STATE = "com/marrow/mc264/RenderAccelState";
    public static final String VK_ACCEL = "com/marrow/mc264/RenderpearlVulkanAccel";
    public static final String FRAME_ACCEL = "com/marrow/mc264/RenderpearlFrameAccel";

    // Vulkan backend target classes
    public static final String CLS_VK_CMD_ENCODER = "com/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder";
    public static final String CLS_VK_RENDER_PASS = "com/mojang/renderpearl/backend/vulkan/VulkanRenderPass";
    public static final String CLS_VK_DEVICE = "com/mojang/renderpearl/backend/vulkan/VulkanDevice";
    public static final String CLS_VK_BACKEND = "com/mojang/renderpearl/backend/vulkan/VulkanBackend";
    public static final String CLS_VK_FEATURE_SETS = "com/mojang/renderpearl/backend/vulkan/VulkanFeatureSets";
    public static final String CLS_VK_RENDER_PASS_CACHE = "com/mojang/renderpearl/backend/vulkan/RenderPassCache";
    public static final String CLS_VK_RENDER_PIPELINE = "com/mojang/renderpearl/backend/vulkan/VulkanRenderPipeline";
    public static final String CLS_VK_TEX_VIEW = "com/mojang/renderpearl/backend/vulkan/VulkanGpuTextureView";
    public static final String CLS_VK_BUF_DIRECT = "com/mojang/renderpearl/backend/vulkan/VulkanGpuBuffer$Direct";
    public static final String CLS_VK_BUF_DIRECT_UNMAP = "com/mojang/renderpearl/backend/vulkan/VulkanGpuBuffer$Direct$1";
    public static final String CLS_VK_TRANSIENT_MEM = "com/mojang/renderpearl/backend/vulkan/VulkanTransientMemory";
    public static final String CLS_VK_QUEUE = "com/mojang/renderpearl/backend/vulkan/VulkanQueue";
    public static final String CLS_VK_QUEUE_SUBMISSION = "com/mojang/renderpearl/backend/vulkan/VulkanQueue$Submission";
    public static final String CLS_VK_SURFACE = "com/mojang/renderpearl/backend/vulkan/VulkanGpuSurface";
    public static final String CLS_D3D12_SURFACE = "com/mojang/renderpearl/backend/vulkan/D3D12GpuSurface";
    public static final String CLS_VK_DEBUG_ENABLED = "com/mojang/renderpearl/backend/vulkan/VulkanDebug$Enabled";
    public static final String CLS_VK_CHECKPOINT_STORAGE =
        "com/mojang/renderpearl/backend/vulkan/checkpoints/AbstractCheckpointStorage";
    public static final String CLS_VK_NV_CHECKPOINT =
        "com/mojang/renderpearl/backend/vulkan/checkpoints/NvidiaCheckpointExtension";

    // Backend-agnostic frontend & frame-graph target classes
    public static final String CLS_FE_RENDER_PASS = "com/mojang/renderpearl/frontend/FrontendRenderPass";
    public static final String CLS_FE_CMD_ENCODER = "com/mojang/renderpearl/frontend/FrontendCommandEncoder";
    public static final String CLS_RT_DESC = "com/mojang/blaze3d/resource/RenderTargetDescriptor";
    public static final String CLS_SDL_EVENT_HANDLER = "com/mojang/blaze3d/platform/SDLEventHandler";
    public static final String CLS_GAME_RENDERER = "net/minecraft/client/renderer/GameRenderer";
    public static final String CLS_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    public static final String CLS_PROJ_MAT_BUF = "net/minecraft/client/renderer/ProjectionMatrixBuffer";
    public static final String CLS_GLOBAL_SETTINGS = "net/minecraft/client/renderer/GlobalSettingsUniform";
    public static final String CLS_CLOUD_RENDERER = "net/minecraft/client/renderer/CloudRenderer";
    public static final String CLS_MOVING_BLOCK_RENDERER =
        "net/minecraft/client/renderer/feature/MovingBlockFeatureRenderer";
    public static final String CLS_LIGHTMAP = "net/minecraft/client/renderer/Lightmap";

    // Shared descriptor fragments
    private static final String D_VK_CMDBUF = "Lorg/lwjgl/vulkan/VkCommandBuffer;";
    private static final String D_VK_DEV = "Lorg/lwjgl/vulkan/VkDevice;";
    private static final String D_VK_ALLOC = "Lorg/lwjgl/vulkan/VkAllocationCallbacks;";
    private static final String D_VK_DEVICE = "Lcom/mojang/renderpearl/backend/vulkan/VulkanDevice;";
    private static final String D_VK_ENCODER = "Lcom/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder;";
    private static final String D_VK_RP = "Lcom/mojang/renderpearl/backend/vulkan/VulkanRenderPass;";
    private static final String D_DESTROYABLE = "Lcom/mojang/renderpearl/backend/vulkan/Destroyable;";
    private static final String D_GPU_BUF = "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;";
    private static final String D_GPU_SLICE = "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;";
    private static final String D_GPU_TEX = "Lcom/mojang/renderpearl/api/textures/GpuTexture;";
    private static final String D_GPU_TEX_VIEW = "Lcom/mojang/renderpearl/api/textures/GpuTextureView;";
    private static final String D_GPU_SAMPLER = "Lcom/mojang/renderpearl/api/textures/GpuSampler;";
    private static final String D_CMD_ENC = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;";
    private static final String D_RP_DESC = "Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;";
    private static final String D_RP_AREA = "Lcom/mojang/renderpearl/api/commands/RenderPass$RenderArea;";
    private static final String D_RP_LAYOUT = "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;";
    private static final String D_VEC4FC = "Lorg/joml/Vector4fc;";
    private static final String D_CAM_STATE = "Lnet/minecraft/client/renderer/state/level/CameraRenderState;";
    private static final String D_PLAYER_STATE = "Lnet/minecraft/client/renderer/state/level/PlayerRenderState;";
    private static final String D_OPTS_STATE = "Lnet/minecraft/client/renderer/state/OptionsRenderState;";
    private static final String D_LEVEL_STATE = "Lnet/minecraft/client/renderer/state/level/LevelRenderState;";
    private static final String D_GAME_STATE = "Lnet/minecraft/client/renderer/state/GameRenderState;";

    private static final String CLS_CMD_ENC = "com/mojang/renderpearl/api/commands/CommandEncoder";
    private static final String CLS_VK12 = "org/lwjgl/vulkan/VK12";
    private static final String CLS_VMA = "org/lwjgl/util/vma/Vma";

    private static final String DESC_VCE_CREATE_RP =
        "(" + D_RP_DESC + ")Lcom/mojang/renderpearl/backend/api/RenderPassBackend;";
    private static final String DESC_VRP_INIT =
        "(" + D_VK_DEVICE + D_VK_ENCODER + D_VK_CMDBUF
            + "Lcom/mojang/renderpearl/backend/vulkan/checkpoints/CheckpointExtension$CheckpointStorage;"
            + D_RP_AREA + "IILjava/util/function/Supplier;)V";
    private static final String DESC_FE_RP_INIT =
        "(Lcom/mojang/renderpearl/backend/api/RenderPassBackend;"
            + "Lcom/mojang/renderpearl/frontend/FrontendGpuDevice;"
            + D_RP_LAYOUT + "Ljava/lang/Runnable;" + D_RP_AREA + "Ljava/util/List;)V";
    private static final String DESC_GR_3D_HUD =
        "(" + D_CAM_STATE + D_PLAYER_STATE + D_OPTS_STATE + "Z)V";
    private static final String DESC_LR_ADD_MAIN =
        "(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;"
            + "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"
            + D_GPU_SLICE
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Z)V";
    private static final String DESC_LR_MAIN_LAMBDA =
        "(" + D_GPU_SLICE
            + "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Z"
            + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;ZZ)V";
    private static final String DESC_ENC_CREATE_RP_CD =
        "(Ljava/util/function/Supplier;" + D_RP_LAYOUT + D_GPU_TEX_VIEW
            + "Ljava/util/Optional;" + D_GPU_TEX_VIEW + "Ljava/util/OptionalDouble;)"
            + "Lcom/mojang/renderpearl/api/commands/RenderPass;";

    private static final Arg VCE_CMDBUF = Arg.field(CLS_VK_CMD_ENCODER, "currentCommandBuffer", D_VK_CMDBUF);

    private static final Map<String, List<Hook>> CLIENT_HOOKS = Map.ofEntries(
        // ---- VulkanCommandEncoder: (a) barriers, (b) fb cache, (g) full-area clear layout ----
        Map.entry(CLS_VK_CMD_ENCODER, List.of(
            Hook.headVeto("memoryBarrier", "(Lorg/lwjgl/system/MemoryStack;)V",
                VK_ACCEL, "shouldSkipInstanceMemoryBarrier", "()Z"),
            Hook.head("endCommandBuffer", "()V",
                VK_ACCEL, "onBeforeEndCommandBuffer", "(" + D_VK_CMDBUF + D_VK_RP + ")V",
                VCE_CMDBUF, Arg.field(CLS_VK_CMD_ENCODER, "currentRenderPass", D_VK_RP)),
            Hook.head("destroy", "()V",
                VK_ACCEL, "onEncoderDestroy", "()V"),
            Hook.head("createRenderPass", DESC_VCE_CREATE_RP,
                VK_ACCEL, "onBeforeCreateRenderPass", "(" + D_VK_CMDBUF + D_RP_DESC + ")V",
                VCE_CMDBUF, Arg.aload(1)),
            Hook.redirectInvoke("createRenderPass", DESC_VCE_CREATE_RP,
                InvokeMatch.first(CLS_VK_RENDER_PASS_CACHE, "getRenderPass", "(" + D_RP_LAYOUT + "Ljava/util/List;)J"),
                VK_ACCEL, "getRenderPassForArea",
                "(L" + CLS_VK_RENDER_PASS_CACHE + ";" + D_RP_LAYOUT + "Ljava/util/List;"
                    + D_VK_DEVICE + D_RP_AREA + "II)J",
                Arg.field(CLS_VK_CMD_ENCODER, "device", D_VK_DEVICE),
                Arg.aload(6), Arg.iload(3), Arg.iload(4)),
            Hook.redirectInvoke("createRenderPass", DESC_VCE_CREATE_RP,
                InvokeMatch.first(CLS_VK12, "vkCreateFramebuffer",
                    "(" + D_VK_DEV + "Lorg/lwjgl/vulkan/VkFramebufferCreateInfo;" + D_VK_ALLOC + "Ljava/nio/LongBuffer;)I"),
                VK_ACCEL, "createOrGetFramebuffer",
                "(" + D_VK_DEV + "Lorg/lwjgl/vulkan/VkFramebufferCreateInfo;" + D_VK_ALLOC
                    + "Ljava/nio/LongBuffer;" + D_VK_ENCODER + ")I",
                Arg.THIS),
            Hook.redirectInvoke("createRenderPass", DESC_VCE_CREATE_RP,
                InvokeMatch.first(CLS_VK_CMD_ENCODER, "queueForDestroy", "(" + D_DESTROYABLE + ")V"),
                VK_ACCEL, "maybeQueueFramebufferDestroy", "(" + D_VK_ENCODER + D_DESTROYABLE + ")V"),
            Hook.tail("submitRenderPass", "()V",
                VK_ACCEL, "onAfterSubmitRenderPass", "()V"),
            Hook.head("writeToBuffer", "(" + D_GPU_SLICE + "Ljava/nio/ByteBuffer;)V",
                VK_ACCEL, "onBeforeWriteToBuffer", "(" + D_VK_CMDBUF + D_GPU_SLICE + "Ljava/nio/ByteBuffer;)V",
                VCE_CMDBUF, Arg.aload(1), Arg.aload(2)),
            Hook.head("copyToBuffer", "(" + D_GPU_SLICE + D_GPU_SLICE + ")V",
                VK_ACCEL, "onBeforeCopyToBuffer", "(" + D_VK_CMDBUF + D_GPU_SLICE + D_GPU_SLICE + ")V",
                VCE_CMDBUF, Arg.aload(1), Arg.aload(2)),
            Hook.head("clearColorTexture", "(" + D_GPU_TEX + D_VEC4FC + ")V",
                VK_ACCEL, "onBeforeClearTexture", "(" + D_VK_CMDBUF + D_GPU_TEX + ")V",
                VCE_CMDBUF, Arg.aload(1)),
            Hook.head("clearColorAndDepthTextures", "(" + D_GPU_TEX + D_VEC4FC + D_GPU_TEX + "D)V",
                VK_ACCEL, "onBeforeClearTextures", "(" + D_VK_CMDBUF + D_GPU_TEX + D_GPU_TEX + ")V",
                VCE_CMDBUF, Arg.aload(1), Arg.aload(3)),
            Hook.head("clearDepthTexture", "(" + D_GPU_TEX + "D)V",
                VK_ACCEL, "onBeforeClearTexture", "(" + D_VK_CMDBUF + D_GPU_TEX + ")V",
                VCE_CMDBUF, Arg.aload(1)),
            Hook.head("clearStencilTexture", "(" + D_GPU_TEX + "B)V",
                VK_ACCEL, "onBeforeClearTexture", "(" + D_VK_CMDBUF + D_GPU_TEX + ")V",
                VCE_CMDBUF, Arg.aload(1)),
            Hook.head("writeToTexture", "(" + D_GPU_TEX + "Ljava/nio/ByteBuffer;IIIIII)V",
                VK_ACCEL, "onBeforeWriteToTexture", "(" + D_VK_CMDBUF + D_GPU_TEX + ")V",
                VCE_CMDBUF, Arg.aload(1)),
            Hook.head("copyBufferToTexture", "(" + D_GPU_SLICE + "IIII" + D_GPU_TEX + "IIIIII)V",
                VK_ACCEL, "onBeforeCopyBufferToTexture", "(" + D_VK_CMDBUF + D_GPU_SLICE + D_GPU_TEX + ")V",
                VCE_CMDBUF, Arg.aload(1), Arg.aload(6)),
            Hook.head("copyTextureToBuffer", "(" + D_GPU_TEX + D_GPU_BUF + "JIIIII)V",
                VK_ACCEL, "onBeforeCopyTextureToBuffer", "(" + D_VK_CMDBUF + D_GPU_TEX + D_GPU_BUF + ")V",
                VCE_CMDBUF, Arg.aload(1), Arg.aload(2)),
            Hook.head("copyTextureToTexture", "(" + D_GPU_TEX + D_GPU_TEX + "IIIIIII)V",
                VK_ACCEL, "onBeforeCopyTextureToTexture", "(" + D_VK_CMDBUF + D_GPU_TEX + D_GPU_TEX + ")V",
                VCE_CMDBUF, Arg.aload(1), Arg.aload(2))
        )),

        // ---- VulkanRenderPass: (c) bv cache, (i) state & descriptor dedup ----
        Map.entry(CLS_VK_RENDER_PASS, List.of(
            Hook.tail("<init>", DESC_VRP_INIT,
                VK_ACCEL, "onVkRenderPassInit", "(" + D_VK_RP + D_RP_AREA + ")V",
                Arg.THIS, Arg.aload(5)),
            Hook.headVeto("setUniform", "(ILjava/lang/Object;)V",
                VK_ACCEL, "shouldSkipVkSetUniform",
                "(Lit/unimi/dsi/fastutil/objects/ReferenceList;ILjava/lang/Object;)Z",
                Arg.field(CLS_VK_RENDER_PASS, "uniforms", "Lit/unimi/dsi/fastutil/objects/ReferenceList;"),
                Arg.iload(1), Arg.aload(2)),
            Hook.headVeto("setVertexBuffer", "(I" + D_GPU_SLICE + ")V",
                VK_ACCEL, "shouldSkipVkSetVertexBuffer", "(" + D_VK_RP + "I" + D_GPU_SLICE + ")Z",
                Arg.THIS, Arg.iload(1), Arg.aload(2)),
            Hook.headVeto("setIndexBuffer", "(" + D_GPU_BUF + "Lcom/mojang/renderpearl/api/pipeline/IndexType;)V",
                VK_ACCEL, "shouldSkipVkSetIndexBuffer",
                "(" + D_VK_RP + D_GPU_BUF + "Lcom/mojang/renderpearl/api/pipeline/IndexType;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2)),
            Hook.headVeto("enableScissor", "(IIII)V",
                VK_ACCEL, "shouldSkipVkEnableScissor", "(" + D_VK_RP + "IIII)Z",
                Arg.THIS, Arg.iload(1), Arg.iload(2), Arg.iload(3), Arg.iload(4)),
            Hook.redirectInvoke("pushDescriptors", "()V",
                InvokeMatch.first(CLS_VK12, "vkCreateBufferView",
                    "(" + D_VK_DEV + "Lorg/lwjgl/vulkan/VkBufferViewCreateInfo;" + D_VK_ALLOC + "Ljava/nio/LongBuffer;)I"),
                VK_ACCEL, "createOrGetBufferView",
                "(" + D_VK_DEV + "Lorg/lwjgl/vulkan/VkBufferViewCreateInfo;" + D_VK_ALLOC
                    + "Ljava/nio/LongBuffer;" + D_VK_ENCODER + D_GPU_SLICE + ")I",
                Arg.field(CLS_VK_RENDER_PASS, "encoder", D_VK_ENCODER), Arg.aload(10)),
            Hook.redirectInvoke("pushDescriptors", "()V",
                InvokeMatch.first(CLS_VK_CMD_ENCODER, "queueForDestroy", "(" + D_DESTROYABLE + ")V"),
                VK_ACCEL, "maybeQueueBufferViewDestroy", "(" + D_VK_ENCODER + D_DESTROYABLE + ")V")
        )),

        // ---- VulkanGpuTextureView: (b) fb cache invalidation ----
        Map.entry(CLS_VK_TEX_VIEW, List.of(
            Hook.beforeInvoke("close", "()V",
                InvokeMatch.first(CLS_VK_CMD_ENCODER, "queueForDestroy", "(" + D_DESTROYABLE + ")V"),
                VK_ACCEL, "onTextureViewClose", "(" + D_VK_DEVICE + "J)V",
                Arg.field(CLS_VK_TEX_VIEW, "device", D_VK_DEVICE),
                Arg.field(CLS_VK_TEX_VIEW, "vkImageView", "J"))
        )),

        // ---- VulkanGpuBuffer$Direct & $1: (c) bv invalidation, (d) persistent VMA map ----
        Map.entry(CLS_VK_BUF_DIRECT, List.of(
            Hook.redirectInvoke("map", "(JJZZ)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice$MappedView;",
                InvokeMatch.first(CLS_VMA, "vmaMapMemory", "(JJLorg/lwjgl/PointerBuffer;)I"),
                VK_ACCEL, "persistentVmaMap", "(JJLorg/lwjgl/PointerBuffer;I)I",
                Arg.field(CLS_VK_BUF_DIRECT, "mappingRefCount", "I")),
            Hook.beforeInvoke("close", "()V",
                InvokeMatch.first(CLS_VK_CMD_ENCODER, "queueForDestroy", "(" + D_DESTROYABLE + ")V"),
                VK_ACCEL, "onDirectBufferClose",
                "(Lcom/mojang/renderpearl/backend/vulkan/VulkanGpuBuffer;" + D_VK_DEVICE + "J)V",
                Arg.THIS,
                Arg.field(CLS_VK_BUF_DIRECT, "device", D_VK_DEVICE),
                Arg.field(CLS_VK_BUF_DIRECT, "vmaAllocation", "J"))
        )),
        Map.entry(CLS_VK_BUF_DIRECT_UNMAP, List.of(
            Hook.redirectInvoke("run", "()V",
                InvokeMatch.first(CLS_VMA, "vmaUnmapMemory", "(JJ)V"),
                VK_ACCEL, "persistentVmaUnmap", "(JJ)V")
        )),

        // ---- VulkanDevice: live device capture, shutdown cleanup & pipeline cache save ----
        Map.entry(CLS_VK_DEVICE, List.of(
            Hook.tail("<init>",
                "(Lcom/mojang/renderpearl/backend/vulkan/VulkanInstance;"
                    + "Lcom/mojang/renderpearl/backend/vulkan/VulkanPhysicalDevice;"
                    + "Lcom/mojang/renderpearl/backend/vulkan/init/FeatureSet;"
                    + D_VK_DEV + "J"
                    + "Lcom/mojang/renderpearl/backend/vulkan/checkpoints/CheckpointExtension;)V",
                VK_ACCEL, "onDeviceInitTail", "(" + D_VK_DEVICE + ")V", Arg.THIS),
            Hook.head("close", "()V",
                VK_ACCEL, "onDeviceCloseHead", "(" + D_VK_DEVICE + ")V", Arg.THIS),
            Hook.beforeInvoke("close", "()V",
                InvokeMatch.first(CLS_VMA, "vmaDestroyAllocator", "(J)V"),
                VK_ACCEL, "onDeviceBeforeDestroyAllocator", "(" + D_VK_DEVICE + ")V", Arg.THIS)
        )),

        // ---- VulkanBackend & VulkanFeatureSets: (e) debug/checkpoints, (g) unified image layouts ----
        Map.entry(CLS_VK_BACKEND, List.of(
            Hook.head("createDevice",
                "(Ljava/lang/String;ILcom/mojang/renderpearl/api/device/GpuDebugOptions;)Lcom/mojang/renderpearl/api/device/GpuDevice;",
                VK_ACCEL, "onBeforeCreateDevice", "(Lcom/mojang/renderpearl/api/device/GpuDebugOptions;)V",
                Arg.aload(3)),
            Hook.head("createDevice",
                "(Lcom/mojang/renderpearl/backend/vulkan/init/FeatureSet;Lcom/mojang/renderpearl/backend/vulkan/VulkanPhysicalDevice;)" + D_VK_DEV,
                VK_ACCEL, "onCreatingVkDevice", "(Lcom/mojang/renderpearl/backend/vulkan/init/FeatureSet;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_VK_FEATURE_SETS, List.of(
            Hook.tailFilterReturn("optionalFeatureSets", "()Ljava/util/Set;",
                VK_ACCEL, "filterOptionalFeatureSets", "(Ljava/util/Set;)Ljava/util/Set;")
        )),

        // ---- RenderPassCache: (g) initialLayout = UNDEFINED on full-area CLEAR ----
        Map.entry(CLS_VK_RENDER_PASS_CACHE, List.of(
            Hook.redirectInvoke("getRenderPass",
                "(" + D_RP_LAYOUT + "Lcom/mojang/renderpearl/backend/vulkan/RenderPassCache$PermutationKey;)J",
                InvokeMatch.first("org/lwjgl/vulkan/VkAttachmentDescription2", "initialLayout",
                    "(I)Lorg/lwjgl/vulkan/VkAttachmentDescription2;"),
                VK_ACCEL, "filterAttachmentInitialLayout",
                "(Lorg/lwjgl/vulkan/VkAttachmentDescription2;I)Lorg/lwjgl/vulkan/VkAttachmentDescription2;")
        )),

        // ---- VulkanRenderPipeline: (h) disk-backed VkPipelineCache ----
        Map.entry(CLS_VK_RENDER_PIPELINE, List.of(
            Hook.redirectInvoke("compile",
                "(" + D_VK_DEVICE + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$CreateInfo;)L" + CLS_VK_RENDER_PIPELINE + ";",
                InvokeMatch.first(CLS_VK12, "vkCreateGraphicsPipelines",
                    "(" + D_VK_DEV + "JLorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;" + D_VK_ALLOC + "Ljava/nio/LongBuffer;)I"),
                VK_ACCEL, "createGraphicsPipelinesCached",
                "(" + D_VK_DEV + "JLorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;" + D_VK_ALLOC + "Ljava/nio/LongBuffer;)I")
        )),

        // ---- Debug & checkpoints: (e) dynamic gating + (j) queue sync ----
        Map.entry(CLS_VK_DEBUG_ENABLED, List.of(
            Hook.headVeto("beginDebugGroup", "(" + D_VK_CMDBUF + "Ljava/util/function/Supplier;)V",
                VK_ACCEL, "shouldSkipBeginDebugGroup", "()Z"),
            Hook.headVeto("endDebugGroup", "(" + D_VK_CMDBUF + ")V",
                VK_ACCEL, "shouldSkipEndDebugGroup", "()Z"),
            Hook.headVeto("setObjectName", "(" + D_VK_DEV + "IJLjava/lang/String;)V",
                VK_ACCEL, "shouldSkipVkDebug", "()Z"),
            Hook.headVeto("setObjectName", "(" + D_VK_DEV + "IJLjava/util/function/Supplier;)V",
                VK_ACCEL, "shouldSkipVkDebug", "()Z")
        )),
        Map.entry(CLS_VK_CHECKPOINT_STORAGE, List.of(
            Hook.headVeto("recordCheckpoint",
                "(" + D_VK_CMDBUF + "Lcom/mojang/renderpearl/backend/vulkan/checkpoints/CheckpointExtension$CheckpointType;Ljava/util/function/Supplier;)V",
                VK_ACCEL, "shouldSkipVkDebug", "()Z")
        )),
        Map.entry(CLS_VK_NV_CHECKPOINT, List.of(
            Hook.head("retrieveCheckpoints", "(Z)Ljava/util/List;",
                VK_ACCEL, "drainAsyncPresent", "()V")
        )),

        // ---- Queue & Surface: (j) bounded 1-slot async present + deferred acquire ----
        Map.entry(CLS_VK_QUEUE, List.of(
            Hook.head("waitIdle", "()V", VK_ACCEL, "drainAsyncPresent", "()V")
        )),
        Map.entry(CLS_VK_QUEUE_SUBMISSION, List.of(
            Hook.beforeInvoke("close", "()V",
                InvokeMatch.first("org/lwjgl/vulkan/KHRSynchronization2", "vkQueueSubmit2KHR",
                    "(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo2$Buffer;J)I"),
                VK_ACCEL, "drainAsyncPresent", "()V")
        )),
        Map.entry(CLS_VK_SURFACE, List.of(
            Hook.tailFilterReturn("isSuboptimal", "()Z",
                VK_ACCEL, "filterIsSuboptimal", "(Z)Z"),
            Hook.headVeto("acquireNextTexture", "()V",
                VK_ACCEL, "shouldDeferAcquire",
                "(Lcom/mojang/renderpearl/api/device/SurfaceException;Z)Z",
                Arg.field(CLS_VK_SURFACE, "eatenException", "Lcom/mojang/renderpearl/api/device/SurfaceException;"),
                Arg.field(CLS_VK_SURFACE, "swapchainOutOfDate", "Z")),
            Hook.headVeto("blitFromTexture",
                "(Lcom/mojang/renderpearl/backend/api/CommandEncoderBackend;" + D_GPU_TEX_VIEW + ")V",
                VK_ACCEL, "onBeforeSurfaceBlit", "(L" + CLS_VK_SURFACE + ";)Z",
                Arg.THIS),
            Hook.headVeto("present", "()V",
                VK_ACCEL, "shouldSkipSurfacePresent", "()Z"),
            Hook.redirectInvoke("present", "()V",
                InvokeMatch.first("org/lwjgl/vulkan/KHRSwapchain", "vkQueuePresentKHR",
                    "(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkPresentInfoKHR;)I"),
                VK_ACCEL, "queuePresent",
                "(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkPresentInfoKHR;" + D_VK_DEVICE + ")I",
                Arg.field(CLS_VK_SURFACE, "device", D_VK_DEVICE)),
            Hook.head("configure", "(Lcom/mojang/renderpearl/api/device/GpuSurface$Configuration;)V",
                VK_ACCEL, "onSurfaceReset", "()V"),
            Hook.head("destroySwapchain", "()V",
                VK_ACCEL, "onSurfaceReset", "()V"),
            Hook.head("close", "()V",
                VK_ACCEL, "onSurfaceReset", "()V")
        )),
        Map.entry(CLS_D3D12_SURFACE, List.of(
            Hook.head("blitFromTexture",
                "(Lcom/mojang/renderpearl/backend/api/CommandEncoderBackend;" + D_GPU_TEX_VIEW + ")V",
                VK_ACCEL, "drainAsyncDxgiPresent", "()V"),
            Hook.head("configure", "(Lcom/mojang/renderpearl/api/device/GpuSurface$Configuration;)V",
                VK_ACCEL, "drainAsyncDxgiPresent", "()V"),
            Hook.head("destroySwapchain", "()V", VK_ACCEL, "onDxgiDestroySwapchain", "()V"),
            Hook.head("close", "()V", VK_ACCEL, "drainAsyncDxgiPresent", "()V"),
            Hook.redirectInvoke("present", "()V",
                InvokeMatch.all("com/mojang/renderpearl/util/dx/dxgi/DXGISwapchain3", "present", "(II)I"),
                VK_ACCEL, "dxgiPresent",
                "(Lcom/mojang/renderpearl/util/dx/dxgi/DXGISwapchain3;II)I")
        )),

        // ---- FrontendRenderPass: (i) backend-agnostic pipeline & uniform dedup ----
        Map.entry(CLS_FE_RENDER_PASS, List.of(
            Hook.headVeto("setPipeline", "(Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;)V",
                FRAME_ACCEL, "shouldSkipFeSetPipeline",
                "(Ljava/lang/Object;Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;)Z",
                Arg.field(CLS_FE_RENDER_PASS, "boundPipeline", "Lcom/mojang/renderpearl/frontend/FrontendRenderPipeline;"),
                Arg.aload(1)),
            Hook.headVeto("setUniform", "(Ljava/lang/String;" + D_GPU_TEX_VIEW + ")V",
                FRAME_ACCEL, "shouldSkipFeSetUniformView",
                "(Ljava/util/HashMap;Ljava/lang/String;" + D_GPU_TEX_VIEW + ")Z",
                Arg.field(CLS_FE_RENDER_PASS, "uniforms", "Ljava/util/HashMap;"),
                Arg.aload(1), Arg.aload(2)),
            Hook.headVeto("setUniform", "(Ljava/lang/String;" + D_GPU_TEX_VIEW + D_GPU_SAMPLER + ")V",
                FRAME_ACCEL, "shouldSkipFeSetUniformSampler",
                "(Ljava/util/HashMap;Ljava/lang/String;" + D_GPU_TEX_VIEW + D_GPU_SAMPLER + ")Z",
                Arg.field(CLS_FE_RENDER_PASS, "uniforms", "Ljava/util/HashMap;"),
                Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            Hook.headVeto("setUniform", "(Ljava/lang/String;" + D_GPU_BUF + ")V",
                FRAME_ACCEL, "shouldSkipFeSetUniformBuffer",
                "(Ljava/util/HashMap;Ljava/lang/String;" + D_GPU_BUF + ")Z",
                Arg.field(CLS_FE_RENDER_PASS, "uniforms", "Ljava/util/HashMap;"),
                Arg.aload(1), Arg.aload(2)),
            Hook.headVeto("setUniform", "(Ljava/lang/String;" + D_GPU_SLICE + ")V",
                FRAME_ACCEL, "shouldSkipFeSetUniformSlice",
                "(Ljava/util/HashMap;Ljava/lang/String;" + D_GPU_SLICE + ")Z",
                Arg.field(CLS_FE_RENDER_PASS, "uniforms", "Ljava/util/HashMap;"),
                Arg.aload(1), Arg.aload(2))
        )),

        // ---- FrontendCommandEncoder: texture-write invalidation for water_mask & sky caches ----
        Map.entry(CLS_FE_CMD_ENCODER, List.of(
            Hook.head("createRenderPass", "(" + D_RP_DESC + ")Lcom/mojang/renderpearl/api/commands/RenderPass;",
                FRAME_ACCEL, "onFrontendCreateRenderPass", "(" + D_RP_DESC + ")V", Arg.aload(1)),
            Hook.head("clearColorTexture", "(" + D_GPU_TEX + D_VEC4FC + ")V",
                FRAME_ACCEL, "onTextureWritten", "(" + D_GPU_TEX + ")V", Arg.aload(1)),
            Hook.head("clearColorAndDepthTextures", "(" + D_GPU_TEX + D_VEC4FC + D_GPU_TEX + "D)V",
                FRAME_ACCEL, "onTextureWritten", "(" + D_GPU_TEX + ")V", Arg.aload(1)),
            Hook.head("writeToTexture", "(" + D_GPU_TEX + "Ljava/nio/ByteBuffer;IIIIII)V",
                FRAME_ACCEL, "onTextureWritten", "(" + D_GPU_TEX + ")V", Arg.aload(1)),
            Hook.head("copyBufferToTexture", "(" + D_GPU_SLICE + "IIII" + D_GPU_TEX + "IIIIII)V",
                FRAME_ACCEL, "onTextureWritten", "(" + D_GPU_TEX + ")V", Arg.aload(6)),
            Hook.head("copyTextureToTexture", "(" + D_GPU_TEX + D_GPU_TEX + "IIIIIII)V",
                FRAME_ACCEL, "onTextureWritten", "(" + D_GPU_TEX + ")V", Arg.aload(2))
        )),

        // ---- RenderTargetDescriptor: water_mask clear skip & cache invalidation on free ----
        Map.entry(CLS_RT_DESC, List.of(
            Hook.redirectInvoke("prepare", "(Lcom/mojang/blaze3d/pipeline/RenderTarget;)V",
                InvokeMatch.first(CLS_CMD_ENC, "clearColorTexture", "(" + D_GPU_TEX + D_VEC4FC + ")V"),
                FRAME_ACCEL, "maybeClearPreparedColor", "(" + D_CMD_ENC + D_GPU_TEX + D_VEC4FC + ")V"),
            Hook.head("free", "(Lcom/mojang/blaze3d/pipeline/RenderTarget;)V",
                FRAME_ACCEL, "onRenderTargetFree", "(Lcom/mojang/blaze3d/pipeline/RenderTarget;)V",
                Arg.aload(1))
        )),

        // ---- GameRenderer: ONLY render() and render3dHud(...) ----
        Map.entry(CLS_GAME_RENDERER, List.of(
            Hook.head("render", "()V", STATE, "pollBridgeMask", "()V"),
            Hook.redirectInvoke("render", "()V",
                InvokeMatch.first(CLS_CMD_ENC, "clearDepthTexture", "(" + D_GPU_TEX + "D)V"),
                FRAME_ACCEL, "maybeClearPreGuiDepth", "(" + D_CMD_ENC + D_GPU_TEX + "D)V"),
            Hook.redirectInvoke("render3dHud", DESC_GR_3D_HUD,
                InvokeMatch.first(CLS_CMD_ENC, "clearDepthTexture", "(" + D_GPU_TEX + "D)V"),
                FRAME_ACCEL, "maybeClear3dHudDepth",
                "(" + D_CMD_ENC + D_GPU_TEX + "D" + D_CAM_STATE + D_PLAYER_STATE + D_OPTS_STATE
                    + "Z" + D_GAME_STATE + "Lnet/minecraft/client/Minecraft;)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.iload(4),
                Arg.field(CLS_GAME_RENDERER, "gameRenderState", D_GAME_STATE),
                Arg.field(CLS_GAME_RENDERER, "minecraft", "Lnet/minecraft/client/Minecraft;"))
        )),

        // ---- LevelRenderer: ONLY addMainPass, lambda$addCloudsPass$0, getImprovedFogTextures, lambda$addSkyPass$0, blitSky ----
        Map.entry(CLS_LEVEL_RENDERER, List.of(
            Hook.head("addMainPass", DESC_LR_ADD_MAIN,
                FRAME_ACCEL, "onAddMainPass",
                "(Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;)V",
                Arg.aload(2)),
            Hook.redirectInvoke("lambda$addMainPass$0", DESC_LR_MAIN_LAMBDA,
                InvokeMatch.first(CLS_CMD_ENC, "createRenderPass", DESC_ENC_CREATE_RP_CD),
                FRAME_ACCEL, "createMainRenderPass",
                "(" + D_CMD_ENC + "Ljava/util/function/Supplier;" + D_RP_LAYOUT + D_GPU_TEX_VIEW
                    + "Ljava/util/Optional;" + D_GPU_TEX_VIEW + "Ljava/util/OptionalDouble;"
                    + "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;ZZZZ"
                    + D_OPTS_STATE + D_LEVEL_STATE + "L" + CLS_GAME_RENDERER + ";Z)"
                    + "Lcom/mojang/renderpearl/api/commands/RenderPass;",
                Arg.aload(2), Arg.iload(3), Arg.iload(5), Arg.iload(6), Arg.iload(7),
                Arg.field(CLS_LEVEL_RENDERER, "optionsRenderState", D_OPTS_STATE),
                Arg.field(CLS_LEVEL_RENDERER, "levelRenderState", D_LEVEL_STATE),
                Arg.field(CLS_LEVEL_RENDERER, "gameRenderer", "L" + CLS_GAME_RENDERER + ";"),
                Arg.field(CLS_LEVEL_RENDERER, "currentFrameRendersEntityOutline", "Z")),
            Hook.redirectInvoke("lambda$addCloudsPass$0", "(" + D_GPU_SLICE + ")V",
                InvokeMatch.first(CLS_CMD_ENC, "clearColorAndDepthTextures",
                    "(" + D_GPU_TEX + D_VEC4FC + D_GPU_TEX + "D)V"),
                FRAME_ACCEL, "maybeClearUnusedOitClouds",
                "(" + D_CMD_ENC + D_GPU_TEX + D_VEC4FC + D_GPU_TEX + "D)V"),
            Hook.redirectInvoke("getImprovedFogTextures",
                "()Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;",
                InvokeMatch.first(CLS_GAME_RENDERER, "useImprovedTransparency", "()Z"),
                FRAME_ACCEL, "shouldAttachCloudsInFog",
                "(L" + CLS_GAME_RENDERER + ";" + D_OPTS_STATE + D_LEVEL_STATE + ")Z",
                Arg.field(CLS_LEVEL_RENDERER, "optionsRenderState", D_OPTS_STATE),
                Arg.field(CLS_LEVEL_RENDERER, "levelRenderState", D_LEVEL_STATE)),
            Hook.headVeto("lambda$addSkyPass$0", "(" + D_GPU_SLICE + ")V",
                FRAME_ACCEL, "shouldSkipSkyPass",
                "(" + D_GPU_SLICE + "Lnet/minecraft/client/renderer/LevelTargetBundle;"
                    + D_LEVEL_STATE + "Lnet/minecraft/client/renderer/SkyRenderer;)Z",
                Arg.aload(1),
                Arg.field(CLS_LEVEL_RENDERER, "targets", "Lnet/minecraft/client/renderer/LevelTargetBundle;"),
                Arg.field(CLS_LEVEL_RENDERER, "levelRenderState", D_LEVEL_STATE),
                Arg.field(CLS_LEVEL_RENDERER, "skyRenderer", "Lnet/minecraft/client/renderer/SkyRenderer;")),
            Hook.tail("lambda$addSkyPass$0", "(" + D_GPU_SLICE + ")V",
                FRAME_ACCEL, "commitSkyCache", "()V"),
            Hook.redirectInvoke("blitSky",
                "(Lcom/mojang/renderpearl/api/commands/RenderPass;" + D_GPU_SAMPLER + ")V",
                InvokeMatch.first("com/mojang/blaze3d/systems/RenderSystem", "getCompiledPipeline",
                    "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;)Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;"),
                FRAME_ACCEL, "getBlitSkyPipeline",
                "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;)Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;")
        )),

        // ---- ProjectionMatrixBuffer, GlobalSettingsUniform, CloudRenderer, Lightmap, SDLEventHandler ----
        Map.entry(CLS_PROJ_MAT_BUF, List.of(
            Hook.headOverrideRef("writeBuffer", "(Lorg/joml/Matrix4f;)" + D_GPU_SLICE,
                FRAME_ACCEL, "maybeSkipProjectionWrite",
                "(L" + CLS_PROJ_MAT_BUF + ";Lorg/joml/Matrix4f;" + D_GPU_SLICE + ")" + D_GPU_SLICE,
                Arg.THIS, Arg.aload(1), Arg.field(CLS_PROJ_MAT_BUF, "bufferSlice", D_GPU_SLICE)),
            Hook.head("close", "()V",
                FRAME_ACCEL, "onProjectionBufferClose",
                "(L" + CLS_PROJ_MAT_BUF + ";" + D_GPU_SLICE + ")V",
                Arg.THIS, Arg.field(CLS_PROJ_MAT_BUF, "bufferSlice", D_GPU_SLICE))
        )),
        Map.entry(CLS_GLOBAL_SETTINGS, List.of(
            Hook.headVeto("update", "(IIDJFILnet/minecraft/world/phys/Vec3;Z)V",
                FRAME_ACCEL, "shouldSkipGlobalSettingsUpdate",
                "(L" + CLS_GLOBAL_SETTINGS + ";" + D_GPU_BUF + "IIDJFILnet/minecraft/world/phys/Vec3;Z)Z",
                Arg.THIS, Arg.field(CLS_GLOBAL_SETTINGS, "buffer", D_GPU_BUF),
                Arg.iload(1), Arg.iload(2), Arg.dload(3), Arg.lload(5),
                Arg.fload(7), Arg.iload(8), Arg.aload(9), Arg.iload(10)),
            Hook.head("close", "()V",
                FRAME_ACCEL, "onGlobalSettingsClose", "(L" + CLS_GLOBAL_SETTINGS + ";)V",
                Arg.THIS)
        )),
        Map.entry(CLS_CLOUD_RENDERER, List.of(
            Hook.head("prepare", "(ILnet/minecraft/client/CloudStatus;FILnet/minecraft/world/phys/Vec3;JF)V",
                FRAME_ACCEL, "onCloudUboUsed", "()V"),
            Hook.head("render", "(Lnet/minecraft/client/CloudStatus;Lcom/mojang/renderpearl/api/commands/RenderPass;)V",
                FRAME_ACCEL, "onCloudUboUsed", "()V"),
            Hook.headVeto("endFrame", "()V",
                FRAME_ACCEL, "shouldSkipCloudEndFrame", "()Z")
        )),
        Map.entry(CLS_LIGHTMAP, List.of(
            Hook.headVeto("render", "(Lnet/minecraft/client/renderer/state/LightmapRenderState;)V",
                FRAME_ACCEL, "shouldSkipLightmapRender",
                "(L" + CLS_LIGHTMAP + ";Lnet/minecraft/client/renderer/state/LightmapRenderState;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.head("close", "()V",
                FRAME_ACCEL, "onLightmapClose", "(L" + CLS_LIGHTMAP + ";)V",
                Arg.THIS)
        )),
        Map.entry(CLS_SDL_EVENT_HANDLER, List.of(
            Hook.redirectInvoke("pollEvents", "()V",
                InvokeMatch.first("org/lwjgl/sdl/SDL_Event", "malloc", "()Lorg/lwjgl/sdl/SDL_Event;"),
                FRAME_ACCEL, "acquireSdlEvent", "()Lorg/lwjgl/sdl/SDL_Event;"),
            Hook.redirectInvoke("pollEvents", "()V",
                InvokeMatch.all("org/lwjgl/sdl/SDL_Event", "close", "()V"),
                FRAME_ACCEL, "releaseSdlEvent", "(Lorg/lwjgl/sdl/SDL_Event;)V")
        )),
        Map.entry(CLS_MOVING_BLOCK_RENDERER, List.of(
            Hook.headVeto("buildGroup",
                "(Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Ljava/util/List;)V",
                FRAME_ACCEL, "shouldSkipEmptyMovingBlockGroup", "(Ljava/util/List;)Z",
                Arg.aload(2)),
            Hook.redirectInvoke("buildGroup",
                "(Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Ljava/util/List;)V",
                InvokeMatch.first("net/minecraft/client/renderer/block/ModelBlockRenderer", "tesselateBlock",
                    "(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                        + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                        + "Lnet/minecraft/core/BlockPos;"
                        + "Lnet/minecraft/world/level/block/state/BlockState;"
                        + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"),
                FRAME_ACCEL, "tesselateMovingBlock",
                "(Lnet/minecraft/client/renderer/block/ModelBlockRenderer;"
                    + "Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                    + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                    + "Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;JZ"
                    + "Lnet/minecraft/client/renderer/feature/FeatureFrameContext;)V",
                Arg.iload(3), Arg.aload(1))
        ))
    );

    private static final Set<String> CLIENT_TARGETS;
    private static volatile String mountedClotPaths;

    static {
        Set<String> cli = new LinkedHashSet<>(CLIENT_HOOKS.keySet());
        cli.add(CLS_VK_TRANSIENT_MEM);
        CLIENT_TARGETS = Set.copyOf(cli);
    }

    private Mc264RenderAccelHooks() {}

    /** Records the validated {@code .clot} path list from {@link HostCoreAgent} for early capability checks. */
    public static void setClotPaths(String clotPaths) {
        mountedClotPaths = clotPaths;
    }

    /** Returns the {@code .clot} path list recorded by {@link HostCoreAgent}, or {@code null}. */
    public static String clotPaths() {
        return mountedClotPaths;
    }

    /** Returns the immutable set of internal class names targeted for the given side. */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return dedicatedServer ? Set.of() : CLIENT_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is patched on the given side. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return !dedicatedServer && internalName != null && CLIENT_TARGETS.contains(internalName);
    }

    /** Returns the declarative hooks for {@code internalName}, or an empty list. */
    public static List<Hook> hooksFor(String internalName, boolean dedicatedServer) {
        if (dedicatedServer || internalName == null) {
            return List.of();
        }
        return CLIENT_HOOKS.getOrDefault(internalName, List.of());
    }

    /**
     * Patches a single Minecraft {@code 26.4.1} classfile for Renderpearl acceleration.
     *
     * @return patched bytes, or {@code null} if {@code internalName} is not targeted or unchanged.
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
        ClassHierarchyResolver eff = resolver != null
            ? resolver
            : ClassFileHooker.offlineResolver(ClassFileHooker.resolverFor(null));
        byte[] cur = classBytes;
        boolean changed = false;
        List<Hook> hooks = CLIENT_HOOKS.get(internalName);
        if (hooks != null && !hooks.isEmpty()) {
            byte[] p = ClassFileHooker.apply(cur, hooks, List.of(), eff);
            if (p != null) {
                cur = p;
                changed = true;
            }
        }
        if (CLS_VK_TRANSIENT_MEM.equals(internalName)) {
            cur = patchVulkanTransientMemory(cur, eff);
            changed = true;
        } else if (CLS_VK_QUEUE_SUBMISSION.equals(internalName)) {
            cur = patchQueueSubmissionPrepend(cur, eff);
            changed = true;
        } else if (CLS_VK_CMD_ENCODER.equals(internalName)) {
            byte[] p = patchVulkanCommandEncoderAwait(cur, eff);
            if (p != null) {
                cur = p;
                changed = true;
            }
        } else if (CLS_FE_RENDER_PASS.equals(internalName)) {
            byte[] p = patchFrontendRenderPassInit(cur, eff);
            if (p != null) {
                cur = p;
                changed = true;
            }
            byte[] p2 = patchFrontendRenderPassSetPipeline(cur, eff);
            if (p2 != null) {
                cur = p2;
                changed = true;
            }
        } else if (CLS_MOVING_BLOCK_RENDERER.equals(internalName)) {
            byte[] p = patchMovingBlockRenderer(cur, eff);
            if (p != null) {
                cur = p;
                changed = true;
            }
        }
        return changed ? cur : null;
    }

    /**
     * Makes {@code VulkanTransientMemory}'s per-submit command buffer lazy so frames that
     * record zero {@code recordGpuMappedCopy} calls (every frame on ReBAR GPUs) neither
     * allocate, begin, end, nor submit an empty {@code VkCommandBuffer}. Safe under {@code -ea}.
     */
    private static byte[] patchVulkanTransientMemory(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_VK_TRANSIENT_MEM);
        ClassDesc cdAccel = ClassDesc.ofInternalName(VK_ACCEL);
        ClassDesc cdCmdBuf = ClassDesc.ofDescriptor(D_VK_CMDBUF);
        ClassDesc cdEnc = ClassDesc.ofDescriptor(D_VK_ENCODER);
        boolean[] matched = new boolean[3]; // beginSubmit, endSubmit, recordGpuMappedCopy

        ClassTransform tx = new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String name = mm.methodName().stringValue();
                    String desc = mm.methodType().stringValue();
                    if ("beginSubmit".equals(name) && "()V".equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            @Override
                            public void atStart(CodeBuilder b) {
                                Label cont = b.newLabel();
                                b.invokestatic(cdAccel, "shouldDeferTransientCmdBuf",
                                    MethodTypeDesc.ofDescriptor("()Z"));
                                b.ifeq(cont);
                                b.aload(0);
                                b.iconst_0();
                                b.putfield(cdSelf, "anyCommandRecorded", ConstantDescs.CD_boolean);
                                b.return_();
                                b.labelBinding(cont);
                                matched[0] = true;
                            }

                            @Override
                            public void accept(CodeBuilder b, CodeElement el) {
                                b.with(el);
                            }
                        }));
                        return;
                    }
                    if ("endSubmit".equals(name) && "()V".equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            private boolean inserted;

                            @Override
                            public void accept(CodeBuilder b, CodeElement el) {
                                if (!inserted && el instanceof FieldInstruction fi
                                    && fi.opcode() == Opcode.GETSTATIC
                                    && "$assertionsDisabled".equals(fi.name().stringValue())
                                    && CLS_VK_TRANSIENT_MEM.equals(fi.owner().asInternalName())) {
                                    inserted = true;
                                    matched[1] = true;
                                    Label hasCb = b.newLabel();
                                    b.aload(0);
                                    b.getfield(cdSelf, "commandBuffer", cdCmdBuf);
                                    b.ifnonnull(hasCb);
                                    b.aload(0);
                                    b.iconst_0();
                                    b.putfield(cdSelf, "anyCommandRecorded", ConstantDescs.CD_boolean);
                                    b.aload(0);
                                    b.dup();
                                    b.getfield(cdSelf, "submitIndex", ConstantDescs.CD_long);
                                    b.lconst_1();
                                    b.ladd();
                                    b.putfield(cdSelf, "submitIndex", ConstantDescs.CD_long);
                                    b.invokestatic(cdAccel, "onEmptyTransientSkipped",
                                        MethodTypeDesc.ofDescriptor("()V"));
                                    b.return_();
                                    b.labelBinding(hasCb);
                                }
                                b.with(el);
                            }
                        }));
                        return;
                    }
                    if ("recordGpuMappedCopy".equals(name)
                        && "(Lcom/mojang/renderpearl/backend/vulkan/VulkanTransientMemory$TransferPair;)V".equals(desc)) {
                        cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                            private boolean inserted;

                            @Override
                            public void accept(CodeBuilder b, CodeElement el) {
                                if (!inserted && el instanceof InvokeInstruction inv
                                    && "org/lwjgl/system/MemoryStack".equals(inv.owner().asInternalName())
                                    && "stackPush".equals(inv.name().stringValue())) {
                                    inserted = true;
                                    matched[2] = true;
                                    Label hasCb = b.newLabel();
                                    b.aload(0);
                                    b.getfield(cdSelf, "commandBuffer", cdCmdBuf);
                                    b.ifnonnull(hasCb);
                                    b.aload(0);
                                    b.aload(0);
                                    b.getfield(cdSelf, "encoder", cdEnc);
                                    b.invokestatic(cdAccel, "allocLazyTransientCmdBuf",
                                        MethodTypeDesc.ofDescriptor("(" + D_VK_ENCODER + ")" + D_VK_CMDBUF));
                                    b.putfield(cdSelf, "commandBuffer", cdCmdBuf);
                                    b.labelBinding(hasCb);
                                }
                                b.with(el);
                            }
                        }));
                        return;
                    }
                }
                cb.with(ce);
            }
        };
        byte[] out = cf.transformClass(model, tx);
        if (!matched[0] || !matched[1] || !matched[2]) {
            throw new IllegalArgumentException(
                "VulkanTransientMemory patch did not match all points: begin="
                    + matched[0] + " end=" + matched[1] + " record=" + matched[2]);
        }
        return out;
    }

    /** Prepends any lazily allocated transient command buffer to stage 0 before {@code vkQueueSubmit2KHR}. */
    private static byte[] patchQueueSubmissionPrepend(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_VK_QUEUE_SUBMISSION);
        ClassDesc cdStage = ClassDesc.ofInternalName(CLS_VK_QUEUE_SUBMISSION + "$SubmitStage");
        ClassDesc cdRefList = ClassDesc.ofInternalName("it/unimi/dsi/fastutil/objects/ReferenceArrayList");
        ClassDesc cdList = ClassDesc.ofInternalName("java/util/List");
        ClassDesc cdAccel = ClassDesc.ofInternalName(VK_ACCEL);
        boolean[] matched = new boolean[1];

        CodeTransform prepend = new CodeTransform() {
            @Override
            public void atStart(CodeBuilder b) {
                int slot = b.allocateLocal(TypeKind.REFERENCE);
                Label skip = b.newLabel();
                b.invokestatic(cdAccel, "takePendingTransientCmdBuf",
                    MethodTypeDesc.ofDescriptor("()" + D_VK_CMDBUF));
                b.astore(slot);
                b.aload(slot);
                b.ifnull(skip);
                b.aload(0);
                b.getfield(cdSelf, "stages", cdRefList);
                b.invokevirtual(cdRefList, "isEmpty", MethodTypeDesc.ofDescriptor("()Z"));
                b.ifne(skip);
                b.aload(0);
                b.getfield(cdSelf, "stages", cdRefList);
                b.iconst_0();
                b.invokevirtual(cdRefList, "get", MethodTypeDesc.ofDescriptor("(I)Ljava/lang/Object;"));
                b.checkcast(cdStage);
                b.invokevirtual(cdStage, "commandBuffers", MethodTypeDesc.ofDescriptor("()Ljava/util/List;"));
                b.iconst_0();
                b.aload(slot);
                b.invokeinterface(cdList, "add", MethodTypeDesc.ofDescriptor("(ILjava/lang/Object;)V"));
                b.labelBinding(skip);
                matched[0] = true;
            }

            @Override
            public void accept(CodeBuilder b, CodeElement el) {
                b.with(el);
            }
        };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
            mm -> "close".equals(mm.methodName().stringValue()) && "()V".equals(mm.methodType().stringValue()),
            prepend));
        if (!matched[0]) {
            throw new IllegalArgumentException("VulkanQueue$Submission.close()V did not match");
        }
        return out;
    }

    /** Replaces {@code attachmentTextureViews.stream().map(...).toList()} in {@code FrontendRenderPass.<init>}. */
    private static byte[] patchFrontendRenderPassInit(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        ClassDesc cdFrame = ClassDesc.ofInternalName(FRAME_ACCEL);
        boolean[] replaced = new boolean[1];

        CodeTransform rewrite = new CodeTransform() {
            private int step;
            private CodeElement e0, e1, e2;

            private void flush(CodeBuilder b) {
                if (step >= 1) b.with(e0);
                if (step >= 2) b.with(e1);
                if (step >= 3) b.with(e2);
                step = 0;
                e0 = null;
                e1 = null;
                e2 = null;
            }

            @Override
            public void accept(CodeBuilder b, CodeElement el) {
                if (replaced[0]) {
                    b.with(el);
                    return;
                }
                if (step == 0 && el instanceof InvokeInstruction inv
                    && "java/util/List".equals(inv.owner().asInternalName())
                    && "stream".equals(inv.name().stringValue())
                    && "()Ljava/util/stream/Stream;".equals(inv.type().stringValue())) {
                    e0 = el;
                    step = 1;
                    return;
                }
                if (step == 1 && el instanceof InvokeDynamicInstruction indy
                    && "apply".equals(indy.name().stringValue())
                    && "()Ljava/util/function/Function;".equals(indy.type().stringValue())) {
                    e1 = el;
                    step = 2;
                    return;
                }
                if (step == 2 && el instanceof InvokeInstruction inv
                    && "java/util/stream/Stream".equals(inv.owner().asInternalName())
                    && "map".equals(inv.name().stringValue())
                    && "(Ljava/util/function/Function;)Ljava/util/stream/Stream;".equals(inv.type().stringValue())) {
                    e2 = el;
                    step = 3;
                    return;
                }
                if (step == 3 && el instanceof InvokeInstruction inv
                    && "java/util/stream/Stream".equals(inv.owner().asInternalName())
                    && "toList".equals(inv.name().stringValue())
                    && "()Ljava/util/List;".equals(inv.type().stringValue())) {
                    step = 0;
                    e0 = null;
                    e1 = null;
                    e2 = null;
                    replaced[0] = true;
                    b.invokestatic(cdFrame, "extractAttachmentTextures",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/List;)Ljava/util/List;"));
                    return;
                }
                if (step > 0) {
                    flush(b);
                }
                b.with(el);
            }

            @Override
            public void atEnd(CodeBuilder b) {
                if (step > 0) {
                    flush(b);
                }
            }
        };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
            mm -> "<init>".equals(mm.methodName().stringValue()) && DESC_FE_RP_INIT.equals(mm.methodType().stringValue()),
            rewrite));
        return replaced[0] ? out : null;
    }

    /**
     * Replaces {@code this.uniforms.forEach(this::setUniform)} in
     * {@code FrontendRenderPass.setPipeline} with a direct call to
     * {@code RenderpearlFrameAccel.repushFeUniforms}, avoiding both the capturing lambda and
     * redundant {@code HashMap.put} / {@code Object2IntOpenHashMap.getOrDefault} calls.
     */
    private static byte[] patchFrontendRenderPassSetPipeline(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_FE_RENDER_PASS);
        ClassDesc cdFrame = ClassDesc.ofInternalName(FRAME_ACCEL);
        ClassDesc cdPipe = ClassDesc.ofInternalName("com/mojang/renderpearl/frontend/FrontendRenderPipeline");
        ClassDesc cdBackend = ClassDesc.ofInternalName("com/mojang/renderpearl/backend/api/RenderPassBackend");
        boolean[] replaced = new boolean[1];

        CodeTransform rewrite = new CodeTransform() {
            private int step;
            private CodeElement e0, e1;

            private void flush(CodeBuilder b) {
                if (step >= 1) b.with(e0);
                if (step >= 2) b.with(e1);
                step = 0;
                e0 = null;
                e1 = null;
            }

            @Override
            public void accept(CodeBuilder b, CodeElement el) {
                if (replaced[0]) {
                    b.with(el);
                    return;
                }
                if (el instanceof LoadInstruction li && li.typeKind() == TypeKind.REFERENCE && li.slot() == 0) {
                    if (step > 0) {
                        flush(b);
                    }
                    e0 = el;
                    step = 1;
                    return;
                }
                if (step == 1 && el instanceof InvokeDynamicInstruction indy
                    && "accept".equals(indy.name().stringValue())
                    && ("(L" + CLS_FE_RENDER_PASS + ";)Ljava/util/function/BiConsumer;").equals(indy.type().stringValue())) {
                    e1 = el;
                    step = 2;
                    return;
                }
                if (step == 2 && el instanceof InvokeInstruction inv
                    && "java/util/HashMap".equals(inv.owner().asInternalName())
                    && "forEach".equals(inv.name().stringValue())
                    && "(Ljava/util/function/BiConsumer;)V".equals(inv.type().stringValue())) {
                    step = 0;
                    e0 = null;
                    e1 = null;
                    replaced[0] = true;
                    b.aload(0);
                    b.getfield(cdSelf, "boundPipeline", cdPipe);
                    b.aload(0);
                    b.getfield(cdSelf, "backend", cdBackend);
                    b.invokestatic(cdFrame, "repushFeUniforms", MethodTypeDesc.ofDescriptor(
                        "(Ljava/util/HashMap;Lcom/mojang/renderpearl/frontend/FrontendRenderPipeline;"
                            + "Lcom/mojang/renderpearl/backend/api/RenderPassBackend;)V"));
                    return;
                }
                if (step > 0) {
                    flush(b);
                }
                b.with(el);
            }

            @Override
            public void atEnd(CodeBuilder b) {
                if (step > 0) {
                    flush(b);
                }
            }
        };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
            mm -> "setPipeline".equals(mm.methodName().stringValue())
                && "(Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;)V".equals(mm.methodType().stringValue()),
            rewrite));
        return replaced[0] ? out : null;
    }

    /**
     * Adds a fast non-blocking {@code vkGetSemaphoreCounterValue} path for {@code timeoutNs == 0L}
     * at the head of {@code VulkanCommandEncoder.awaitSubmitCompletion(long, long)}, updating
     * {@code completedSubmitIndex} in place when the counter advances.
     */
    private static byte[] patchVulkanCommandEncoderAwait(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        ClassDesc cdSelf = ClassDesc.ofInternalName(CLS_VK_CMD_ENCODER);
        ClassDesc cdAccel = ClassDesc.ofInternalName(VK_ACCEL);
        ClassDesc cdDev = ClassDesc.ofDescriptor(D_VK_DEVICE);
        boolean[] matched = new boolean[1];

        CodeTransform tx = new CodeTransform() {
            @Override
            public void atStart(CodeBuilder b) {
                matched[0] = true;
                Label skip = b.newLabel();
                Label notDone = b.newLabel();
                Label doPoll = b.newLabel();
                Label noUpdate = b.newLabel();
                Label retFalse = b.newLabel();
                int polledSlot = b.allocateLocal(TypeKind.LONG);

                b.aload(0);
                b.getfield(cdSelf, "completedSubmitIndex", ConstantDescs.CD_long);
                b.lload(1);
                b.lcmp();
                b.iflt(notDone);
                b.iconst_1();
                b.ireturn();

                b.labelBinding(notDone);
                b.lload(1);
                b.aload(0);
                b.getfield(cdSelf, "currentSubmitIndex", ConstantDescs.CD_long);
                b.lcmp();
                b.ifne(doPoll);
                // Preserve vanilla's IllegalStateException when waiting on the current submit.
                b.lload(3);
                b.lconst_0();
                b.lcmp();
                b.ifne(skip);
                b.iconst_0();
                b.ireturn();

                b.labelBinding(doPoll);
                b.aload(0);
                b.getfield(cdSelf, "device", cdDev);
                b.aload(0);
                b.getfield(cdSelf, "submitSemaphore", ConstantDescs.CD_long);
                b.lload(1);
                b.invokestatic(cdAccel, "pollSubmitSemaphore",
                    MethodTypeDesc.ofDescriptor("(" + D_VK_DEVICE + "JJ)J"));
                b.lstore(polledSlot);

                b.lload(polledSlot);
                b.lconst_0();
                b.lcmp();
                b.iflt(skip);

                b.lload(polledSlot);
                b.aload(0);
                b.getfield(cdSelf, "completedSubmitIndex", ConstantDescs.CD_long);
                b.lcmp();
                b.ifle(noUpdate);
                b.aload(0);
                b.lload(polledSlot);
                b.putfield(cdSelf, "completedSubmitIndex", ConstantDescs.CD_long);

                b.labelBinding(noUpdate);
                b.lload(polledSlot);
                b.lload(1);
                b.lcmp();
                b.iflt(retFalse);
                b.iconst_1();
                b.ireturn();

                b.labelBinding(retFalse);
                // When timeoutNs != 0, fall through to blocking vkWaitSemaphores.
                b.lload(3);
                b.lconst_0();
                b.lcmp();
                b.ifne(skip);
                b.iconst_0();
                b.ireturn();

                b.labelBinding(skip);
            }

            @Override
            public void accept(CodeBuilder b, CodeElement el) {
                b.with(el);
            }
        };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
            mm -> "awaitSubmitCompletion".equals(mm.methodName().stringValue())
                && "(JJ)Z".equals(mm.methodType().stringValue()),
            tx));
        return matched[0] ? out : null;
    }

    /**
     * Replaces {@code new ModelBlockRenderer(ao, false, blockColors)} in
     * {@code MovingBlockFeatureRenderer.buildGroup} with
     * {@code RenderpearlFrameAccel.acquireMovingBlockRenderer}.
     */
    private static byte[] patchMovingBlockRenderer(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        ClassDesc cdFrame = ClassDesc.ofInternalName(FRAME_ACCEL);
        String mbr = "net/minecraft/client/renderer/block/ModelBlockRenderer";
        String initDesc = "(ZZLnet/minecraft/client/color/block/BlockColors;)V";
        boolean[] replaced = new boolean[1];

        CodeTransform rewrite = new CodeTransform() {
            private int state; // 0 = scan, 1 = saw new, 2 = dropped new+dup waiting for <init>
            private CodeElement savedNew;

            @Override
            public void accept(CodeBuilder b, CodeElement el) {
                if (replaced[0]) {
                    b.with(el);
                    return;
                }
                if (state == 0 && el instanceof NewObjectInstruction noi
                    && mbr.equals(noi.className().asInternalName())) {
                    savedNew = el;
                    state = 1;
                    return;
                }
                if (state == 1) {
                    if (el instanceof StackInstruction si && si.opcode() == Opcode.DUP) {
                        savedNew = null;
                        state = 2;
                        return;
                    }
                    b.with(savedNew);
                    savedNew = null;
                    state = 0;
                    b.with(el);
                    return;
                }
                if (state == 2 && el instanceof InvokeInstruction inv
                    && inv.opcode() == Opcode.INVOKESPECIAL
                    && mbr.equals(inv.owner().asInternalName())
                    && "<init>".equals(inv.name().stringValue())
                    && initDesc.equals(inv.type().stringValue())) {
                    state = 0;
                    replaced[0] = true;
                    b.invokestatic(cdFrame, "acquireMovingBlockRenderer", MethodTypeDesc.ofDescriptor(
                        "(ZZLnet/minecraft/client/color/block/BlockColors;)L" + mbr + ";"));
                    return;
                }
                b.with(el);
            }

            @Override
            public void atEnd(CodeBuilder b) {
                if (savedNew != null) {
                    b.with(savedNew);
                    savedNew = null;
                }
            }
        };
        byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
            mm -> "buildGroup".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/client/renderer/feature/FeatureFrameContext;Ljava/util/List;)V"
                    .equals(mm.methodType().stringValue()),
            rewrite));
        return replaced[0] ? out : null;
    }
}
