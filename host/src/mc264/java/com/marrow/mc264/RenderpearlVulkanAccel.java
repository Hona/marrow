package com.marrow.mc264;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDebugOptions;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.vulkan.Destroyable;
import com.mojang.renderpearl.backend.vulkan.RenderPassCache;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import com.mojang.renderpearl.util.dx.DXUtils;
import com.mojang.renderpearl.util.dx.dxgi.DXGISwapchain3;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.ObjectBidirectionalIterator;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import com.marrow.hostcore.LodBridgeCodec;
import com.mojang.renderpearl.api.device.DeviceInfo;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaBudget;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.KHRUnifiedImageLayouts;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkAttachmentDescription2;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceUnifiedImageLayoutsFeaturesKHR;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;

/**
 * Vulkan-backend Renderpearl optimizations for Minecraft 26.4.1.
 *
 * <p>Every optimization is gated on {@link RenderAccelState#stateDedup} (or
 * {@link RenderAccelState#isEarlyStateDedupRequested()} for device-creation features) plus its
 * static ablation kill-switch, and is strictly visually identical and Vulkan-spec-sound.
 */
public final class RenderpearlVulkanAccel {

    private RenderpearlVulkanAccel() {}

    // =========================================================================
    // (a) Scoped, lazy, coalesced vkCmdPipelineBarrier2KHR
    // =========================================================================

    private static final int P_BUF_COPY_W  = 1 << 0;
    private static final int P_BUF_COPY_R  = 1 << 1;
    private static final int P_IMG_COPY_W  = 1 << 2;
    private static final int P_IMG_COPY_R  = 1 << 3;
    private static final int P_IMG_CLEAR_W = 1 << 4;
    private static final int P_RP_COLOR_W  = 1 << 5;
    private static final int P_RP_DEPTH_W  = 1 << 6;
    private static final int P_RP_BUF_R    = 1 << 7;
    private static final int P_RP_IMG_R    = 1 << 8;

    private static final int P_IMG_ALL =
        P_IMG_COPY_W | P_IMG_COPY_R | P_IMG_CLEAR_W | P_RP_COLOR_W | P_RP_DEPTH_W | P_RP_IMG_R;
    private static final int P_BUF_ALL = P_BUF_COPY_W | P_BUF_COPY_R | P_RP_BUF_R;

    private static final long STAGE_GFX_BUF_READ =
        KHRSynchronization2.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_INDEX_INPUT_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_VERTEX_ATTRIBUTE_INPUT_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT_KHR;

    private static final long ACCESS_GFX_BUF_READ =
        KHRSynchronization2.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_INDEX_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_VERTEX_ATTRIBUTE_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_UNIFORM_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT_KHR;

    private static final long STAGE_GFX_IMG_ALL =
        KHRSynchronization2.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT_KHR;

    private static final long ACCESS_GFX_IMG_ALL =
        KHRSynchronization2.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_INPUT_ATTACHMENT_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT_KHR
            | KHRSynchronization2.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT_KHR;

    private static final long STAGE_DEPTH_TESTS =
        KHRSynchronization2.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT_KHR;

    private static final long STAGE_SHADERS =
        KHRSynchronization2.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT_KHR
            | KHRSynchronization2.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT_KHR;

    // Unsynchronized producer bitmasks per consumer domain for the active currentCommandBuffer.
    private static int needCopy;
    private static int needClear;
    private static int needGfx;
    private static int needEnd;
    private static boolean needHostRead;

    // Active render pass attachment aspect summary (conservative defaults if toggled mid-pass).
    private static boolean activePassHasColor = true;
    private static boolean activePassHasDepth = true;

    // Disjoint-range tracking for coalescing consecutive buffer writes/copies.
    private static final int MAX_DIRTY_BUFS = 64;
    private static final long[] dirtyBufHandle = new long[MAX_DIRTY_BUFS];
    private static final long[] dirtyBufStart = new long[MAX_DIRTY_BUFS];
    private static final long[] dirtyBufEnd = new long[MAX_DIRTY_BUFS];
    private static int dirtyBufCount;
    private static boolean dirtyBufOverflow;

    // Distinct-image tracking (separate for COPY and CLEAR) for coalescing consecutive ops.
    private static final int MAX_DIRTY_IMGS = 32;
    private static final long[] dirtyCopyImgHandle = new long[MAX_DIRTY_IMGS];
    private static int dirtyCopyImgCount;
    private static boolean dirtyCopyImgOverflow;
    private static final long[] dirtyClearImgHandle = new long[MAX_DIRTY_IMGS];
    private static int dirtyClearImgCount;
    private static boolean dirtyClearImgOverflow;

    private static boolean barriersEnabled() {
        return RenderAccelState.stateDedup && !RenderAccelState.DISABLE_BARRIERS;
    }

    private static void resetBarrierState() {
        needCopy = 0;
        needClear = 0;
        needGfx = 0;
        needEnd = 0;
        needHostRead = false;
        dirtyBufCount = 0;
        dirtyBufOverflow = false;
        dirtyCopyImgCount = 0;
        dirtyCopyImgOverflow = false;
        dirtyClearImgCount = 0;
        dirtyClearImgOverflow = false;
    }

    private static long srcStageFor(int mask) {
        long s = 0L;
        if ((mask & (P_BUF_COPY_W | P_BUF_COPY_R | P_IMG_COPY_W | P_IMG_COPY_R)) != 0) {
            s |= KHRSynchronization2.VK_PIPELINE_STAGE_2_COPY_BIT_KHR;
        }
        if ((mask & P_IMG_CLEAR_W) != 0) {
            s |= KHRSynchronization2.VK_PIPELINE_STAGE_2_CLEAR_BIT_KHR;
        }
        if ((mask & P_RP_COLOR_W) != 0) {
            s |= KHRSynchronization2.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT_KHR;
        }
        if ((mask & P_RP_DEPTH_W) != 0) {
            s |= STAGE_DEPTH_TESTS;
        }
        if ((mask & P_RP_BUF_R) != 0) {
            s |= STAGE_GFX_BUF_READ;
        }
        if ((mask & P_RP_IMG_R) != 0) {
            s |= STAGE_SHADERS;
        }
        return s;
    }

    private static long srcAccessFor(int mask) {
        long a = 0L;
        if ((mask & (P_BUF_COPY_W | P_IMG_COPY_W | P_IMG_CLEAR_W)) != 0) {
            a |= KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR;
        }
        if ((mask & P_RP_COLOR_W) != 0) {
            a |= KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT_KHR;
        }
        if ((mask & P_RP_DEPTH_W) != 0) {
            a |= KHRSynchronization2.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT_KHR;
        }
        return a;
    }

    private static void emitBarrier(
        VkCommandBuffer cmdBuf, long srcStage, long srcAccess, long dstStage, long dstAccess
    ) {
        if (cmdBuf == null || srcStage == 0L || dstStage == 0L) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryBarrier2.Buffer mb = VkMemoryBarrier2.calloc(1, stack).sType$Default();
            mb.srcStageMask(srcStage);
            mb.srcAccessMask(srcAccess);
            mb.dstStageMask(dstStage);
            mb.dstAccessMask(dstAccess);
            VkDependencyInfo dep = VkDependencyInfo.calloc(stack).sType$Default();
            dep.pMemoryBarriers(mb);
            KHRSynchronization2.vkCmdPipelineBarrier2KHR(cmdBuf, dep);
        }
        RenderAccelState.barriersEmitted++;
    }

    private static boolean overlapsDirtyBuf(long handle, long start, long end) {
        if (dirtyBufOverflow) {
            return true;
        }
        for (int i = 0; i < dirtyBufCount; i++) {
            if (dirtyBufHandle[i] == handle && start < dirtyBufEnd[i] && end > dirtyBufStart[i]) {
                return true;
            }
        }
        return false;
    }

    private static void recordDirtyBuf(long handle, long start, long end) {
        if (dirtyBufOverflow) {
            return;
        }
        if (dirtyBufCount >= MAX_DIRTY_BUFS) {
            dirtyBufOverflow = true;
            return;
        }
        int idx = dirtyBufCount++;
        dirtyBufHandle[idx] = handle;
        dirtyBufStart[idx] = start;
        dirtyBufEnd[idx] = end;
    }

    private static boolean containsImg(long[] arr, int count, boolean overflow, long handle) {
        if (handle == 0L) {
            return false;
        }
        if (overflow) {
            return true;
        }
        for (int i = 0; i < count; i++) {
            if (arr[i] == handle) {
                return true;
            }
        }
        return false;
    }

    private static void recordDirtyCopyImg(long handle) {
        if (handle == 0L || dirtyCopyImgOverflow) {
            return;
        }
        if (dirtyCopyImgCount >= MAX_DIRTY_IMGS) {
            dirtyCopyImgOverflow = true;
            return;
        }
        dirtyCopyImgHandle[dirtyCopyImgCount++] = handle;
    }

    private static void recordDirtyClearImg(long handle) {
        if (handle == 0L || dirtyClearImgOverflow) {
            return;
        }
        if (dirtyClearImgCount >= MAX_DIRTY_IMGS) {
            dirtyClearImgOverflow = true;
            return;
        }
        dirtyClearImgHandle[dirtyClearImgCount++] = handle;
    }

    private static long vkBufOf(GpuBuffer buf) {
        return buf instanceof VulkanGpuBuffer vb ? vb.vkBuffer() : 0L;
    }

    private static long vkImgOf(GpuTexture tex) {
        return tex instanceof VulkanGpuTexture vt ? vt.vkImage() : 0L;
    }

    private static long safeEnd(long off, long len) {
        if (len <= 0L) {
            return off;
        }
        long sum = off + len;
        return sum < off ? Long.MAX_VALUE : sum;
    }

    /** {@code HEAD_VETO} on {@code VulkanCommandEncoder.memoryBarrier(MemoryStack)}. */
    public static boolean shouldSkipInstanceMemoryBarrier() {
        if (barriersEnabled()) {
            RenderAccelState.barriersSkipped++;
            return true;
        }
        // Vanilla ALL_COMMANDS -> ALL_COMMANDS is about to execute; discard any stale pending bits.
        if (needEnd != 0 || needGfx != 0 || needCopy != 0 || needClear != 0) {
            resetBarrierState();
        }
        return false;
    }

    /** {@code HEAD} on {@code VulkanCommandEncoder.endCommandBuffer()}. */
    public static void onBeforeEndCommandBuffer(VkCommandBuffer cmdBuf, VulkanRenderPass currentPass) {
        if (currentPass != null) {
            return;
        }
        if (cmdBuf != null && needEnd != 0) {
            long srcStage = srcStageFor(needEnd);
            long srcAccess = srcAccessFor(needEnd);
            long dstStage = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
            long dstAccess = KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR;
            if (needHostRead) {
                dstStage |= KHRSynchronization2.VK_PIPELINE_STAGE_2_HOST_BIT_KHR;
                dstAccess |= KHRSynchronization2.VK_ACCESS_2_HOST_READ_BIT_KHR;
            }
            emitBarrier(cmdBuf, srcStage, srcAccess, dstStage, dstAccess);
        }
        if (needEnd != 0 || needGfx != 0 || needCopy != 0 || needClear != 0 || needHostRead) {
            resetBarrierState();
        }
    }

    /** {@code HEAD} on {@code VulkanCommandEncoder.destroy()}. */
    public static void onEncoderDestroy() {
        drainAsyncDxgiPresent();
        drainAsyncPresent();
        resetBarrierState();
        activeVkPass = null;
    }

    // =========================================================================
    // Fast non-blocking (timeout == 0) timeline-semaphore poll
    // =========================================================================

    private static final ThreadLocal<LongBuffer> SEM_COUNTER_SCRATCH =
        ThreadLocal.withInitial(() -> ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).asLongBuffer());
    private static volatile Thread semPollOwnerThread;
    private static long semPollOwnerAddr;

    /**
     * Polls {@code VulkanCommandEncoder.submitSemaphore} via {@code vkGetSemaphoreCounterValue}
     * before {@code vkWaitSemaphores} (for both {@code timeoutNs == 0L} polls and blocking waits),
     * avoiding {@code vkWaitSemaphores} and
     * {@code VkSemaphoreWaitInfo} setup. Returns {@code -1L} when disabled so the caller falls
     * through to vanilla {@code vkWaitSemaphores}.
     */
    public static long pollSubmitSemaphore(VulkanDevice device, long semaphore, long target) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_FAST_FENCE_POLL
            || device == null || semaphore == 0L) {
            return -1L;
        }
        VkDevice vkDev = device.vkDevice();
        if (vkDev == null) {
            return -1L;
        }
        Thread cur = Thread.currentThread();
        Thread owner = semPollOwnerThread;
        long addr;
        if (owner == cur && semPollOwnerAddr != 0L) {
            addr = semPollOwnerAddr;
        } else {
            LongBuffer buf = SEM_COUNTER_SCRATCH.get();
            addr = MemoryUtil.memAddress(buf);
            if (owner == null) {
                synchronized (SEM_COUNTER_SCRATCH) {
                    if (semPollOwnerThread == null) {
                        semPollOwnerAddr = addr;
                        semPollOwnerThread = cur;
                    }
                }
            }
        }
        int rc = VK12.nvkGetSemaphoreCounterValue(vkDev, semaphore, addr);
        if (rc != VK12.VK_SUCCESS) {
            VulkanUtils.crashIfFailure(device, rc, "Failed to query semaphore counter value");
            return -1L;
        }
        long value = MemoryUtil.memGetLong(addr);
        if (value < 0L) {
            return -1L;
        }
        RenderAccelState.fastFencePolls++;
        if (value >= target) {
            RenderAccelState.fastFencePollHits++;
        }
        return value;
    }

    /** {@code HEAD} on {@code VulkanCommandEncoder.createRenderPass(RenderPassDescriptor)}. */
    public static void onBeforeCreateRenderPass(VkCommandBuffer cmdBuf, RenderPassDescriptor desc) {
        if (!barriersEnabled()) {
            activePassHasColor = true;
            activePassHasDepth = true;
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        int mask = needGfx;
        if (mask != 0 && cmdBuf != null) {
            long srcStage = srcStageFor(mask);
            long srcAccess = srcAccessFor(mask);
            long dstStage = 0L;
            long dstAccess = 0L;
            if ((mask & P_BUF_COPY_W) != 0) {
                dstStage |= STAGE_GFX_BUF_READ;
                dstAccess |= ACCESS_GFX_BUF_READ;
            }
            if ((mask & (P_IMG_COPY_W | P_IMG_CLEAR_W | P_RP_COLOR_W | P_RP_DEPTH_W | P_IMG_COPY_R | P_RP_IMG_R)) != 0) {
                dstStage |= STAGE_GFX_IMG_ALL;
                dstAccess |= ACCESS_GFX_IMG_ALL;
            }
            if (dstStage != 0L) {
                emitBarrier(cmdBuf, srcStage, srcAccess, dstStage, dstAccess);
            }
            needGfx = 0;
        }
        boolean hasColor = false;
        boolean hasDepth = false;
        List<RenderPassDescriptor.Attachment> atts = desc.attachments();
        for (int i = 0, n = atts.size(); i < n; i++) {
            GpuFormat fmt = atts.get(i).textureView().texture().getFormat();
            if (fmt.hasColorAspect()) {
                hasColor = true;
            }
            if (fmt.hasDepthAspect() || fmt.hasStencilAspect()) {
                hasDepth = true;
            }
        }
        activePassHasColor = hasColor;
        activePassHasDepth = hasDepth;
    }

    /** {@code TAIL} on {@code VulkanCommandEncoder.submitRenderPass()}. */
    public static void onAfterSubmitRenderPass() {
        activeVkPass = null;
        if (!barriersEnabled()) {
            activePassHasColor = true;
            activePassHasDepth = true;
            return;
        }
        int bits = P_RP_BUF_R | P_RP_IMG_R;
        if (activePassHasColor) {
            bits |= P_RP_COLOR_W;
        }
        if (activePassHasDepth) {
            bits |= P_RP_DEPTH_W;
        }
        needCopy |= bits;
        needClear |= (bits & P_IMG_ALL);
        // Next render pass cannot write buffers, so only image RAW/WAW/WAR bits matter for needGfx.
        needGfx |= (bits & (P_RP_COLOR_W | P_RP_DEPTH_W | P_RP_IMG_R));
        needEnd |= bits;
        activePassHasColor = true;
        activePassHasDepth = true;
    }

    /** {@code HEAD} on {@code VulkanCommandEncoder.writeToBuffer}. */
    public static void onBeforeWriteToBuffer(VkCommandBuffer cmdBuf, GpuBufferSlice dst, ByteBuffer data) {
        if (!barriersEnabled() || dst == null || data == null) {
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        long dstBuf = vkBufOf(dst.buffer());
        long dstStart = dst.offset();
        long dstEnd = safeEnd(dstStart, data.remaining());
        int flushMask = needCopy & (P_RP_BUF_R | P_BUF_COPY_R);
        if ((needCopy & P_BUF_COPY_W) != 0 && (dstBuf == 0L || overlapsDirtyBuf(dstBuf, dstStart, dstEnd))) {
            flushMask |= P_BUF_COPY_W;
        }
        if (flushMask != 0 && cmdBuf != null) {
            emitBarrier(
                cmdBuf,
                srcStageFor(flushMask),
                srcAccessFor(flushMask),
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COPY_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR);
            needCopy &= ~flushMask;
            if ((flushMask & P_BUF_COPY_W) != 0) {
                dirtyBufCount = 0;
                dirtyBufOverflow = false;
            }
        }
        if (dstBuf == 0L) {
            dirtyBufOverflow = true;
        } else {
            recordDirtyBuf(dstBuf, dstStart, dstEnd);
        }
        needCopy |= P_BUF_COPY_W;
        needGfx |= P_BUF_COPY_W;
        needEnd |= P_BUF_COPY_W;
    }

    /** {@code HEAD} on {@code VulkanCommandEncoder.copyToBuffer}. */
    public static void onBeforeCopyToBuffer(VkCommandBuffer cmdBuf, GpuBufferSlice src, GpuBufferSlice dst) {
        if (!barriersEnabled() || src == null || dst == null) {
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        long srcBuf = vkBufOf(src.buffer());
        long srcStart = src.offset();
        long srcEnd = safeEnd(srcStart, src.length());
        long dstBuf = vkBufOf(dst.buffer());
        long dstStart = dst.offset();
        long dstEnd = safeEnd(dstStart, src.length());

        int flushMask = needCopy & (P_RP_BUF_R | P_BUF_COPY_R);
        if ((needCopy & P_BUF_COPY_W) != 0
            && (srcBuf == 0L || dstBuf == 0L
                || overlapsDirtyBuf(srcBuf, srcStart, srcEnd)
                || overlapsDirtyBuf(dstBuf, dstStart, dstEnd))) {
            flushMask |= P_BUF_COPY_W;
        }
        if (flushMask != 0 && cmdBuf != null) {
            emitBarrier(
                cmdBuf,
                srcStageFor(flushMask),
                srcAccessFor(flushMask),
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COPY_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR
                    | KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR);
            needCopy &= ~flushMask;
            if ((flushMask & P_BUF_COPY_W) != 0) {
                dirtyBufCount = 0;
                dirtyBufOverflow = false;
            }
        }
        if (dstBuf == 0L) {
            dirtyBufOverflow = true;
        } else {
            recordDirtyBuf(dstBuf, dstStart, dstEnd);
        }
        needCopy |= (P_BUF_COPY_W | P_BUF_COPY_R);
        needGfx |= P_BUF_COPY_W;
        needEnd |= (P_BUF_COPY_W | P_BUF_COPY_R);
        if ((dst.buffer().usage() & GpuBuffer.USAGE_MAP_READ) != 0) {
            needHostRead = true;
        }
    }

    /** {@code HEAD} on {@code clearColorTexture}, {@code clearDepthTexture}, {@code clearStencilTexture}. */
    public static void onBeforeClearTexture(VkCommandBuffer cmdBuf, GpuTexture tex) {
        onBeforeClearTextures(cmdBuf, tex, null);
    }

    /** {@code HEAD} on {@code clearColorAndDepthTextures}. */
    public static void onBeforeClearTextures(VkCommandBuffer cmdBuf, GpuTexture tex1, GpuTexture tex2) {
        if (!barriersEnabled()) {
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        long img1 = vkImgOf(tex1);
        long img2 = vkImgOf(tex2);
        int flushMask = needClear & (P_RP_COLOR_W | P_RP_DEPTH_W | P_RP_IMG_R | P_IMG_COPY_W | P_IMG_COPY_R);
        if ((needClear & P_IMG_CLEAR_W) != 0
            && ((tex1 != null && (img1 == 0L || containsImg(dirtyClearImgHandle, dirtyClearImgCount, dirtyClearImgOverflow, img1)))
                || (tex2 != null && (img2 == 0L || containsImg(dirtyClearImgHandle, dirtyClearImgCount, dirtyClearImgOverflow, img2))))) {
            flushMask |= P_IMG_CLEAR_W;
        }
        if (flushMask != 0 && cmdBuf != null) {
            emitBarrier(
                cmdBuf,
                srcStageFor(flushMask),
                srcAccessFor(flushMask),
                KHRSynchronization2.VK_PIPELINE_STAGE_2_CLEAR_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR);
            needClear &= ~flushMask;
            if ((flushMask & P_IMG_CLEAR_W) != 0) {
                dirtyClearImgCount = 0;
                dirtyClearImgOverflow = false;
            }
        }
        if (tex1 != null) {
            if (img1 == 0L) dirtyClearImgOverflow = true; else recordDirtyClearImg(img1);
        }
        if (tex2 != null) {
            if (img2 == 0L) dirtyClearImgOverflow = true; else recordDirtyClearImg(img2);
        }
        needCopy |= P_IMG_CLEAR_W;
        needClear |= P_IMG_CLEAR_W;
        needGfx |= P_IMG_CLEAR_W;
        needEnd |= P_IMG_CLEAR_W;
    }

    /** {@code HEAD} on {@code writeToTexture}. */
    public static void onBeforeWriteToTexture(VkCommandBuffer cmdBuf, GpuTexture dst) {
        if (!barriersEnabled()) {
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        long dstImg = vkImgOf(dst);
        int flushMask = needCopy & (P_RP_COLOR_W | P_RP_DEPTH_W | P_RP_IMG_R | P_IMG_CLEAR_W | P_IMG_COPY_R);
        if ((needCopy & P_IMG_COPY_W) != 0
            && (dstImg == 0L || containsImg(dirtyCopyImgHandle, dirtyCopyImgCount, dirtyCopyImgOverflow, dstImg))) {
            flushMask |= P_IMG_COPY_W;
        }
        if (flushMask != 0 && cmdBuf != null) {
            emitBarrier(
                cmdBuf,
                srcStageFor(flushMask),
                srcAccessFor(flushMask),
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COPY_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR);
            needCopy &= ~flushMask;
            if ((flushMask & P_IMG_COPY_W) != 0) {
                dirtyCopyImgCount = 0;
                dirtyCopyImgOverflow = false;
            }
        }
        if (dstImg == 0L) dirtyCopyImgOverflow = true; else recordDirtyCopyImg(dstImg);
        needCopy |= P_IMG_COPY_W;
        needClear |= P_IMG_COPY_W;
        needGfx |= P_IMG_COPY_W;
        needEnd |= P_IMG_COPY_W;
    }

    /** {@code HEAD} on {@code copyBufferToTexture}. */
    public static void onBeforeCopyBufferToTexture(VkCommandBuffer cmdBuf, GpuBufferSlice src, GpuTexture dst) {
        if (!barriersEnabled()) {
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        long srcBuf = src != null ? vkBufOf(src.buffer()) : 0L;
        long srcStart = src != null ? src.offset() : 0L;
        long srcEnd = src != null ? safeEnd(srcStart, src.length()) : Long.MAX_VALUE;
        long dstImg = vkImgOf(dst);
        int flushMask = needCopy & (P_RP_COLOR_W | P_RP_DEPTH_W | P_RP_IMG_R | P_IMG_CLEAR_W | P_IMG_COPY_R);
        if ((needCopy & P_IMG_COPY_W) != 0
            && (dstImg == 0L || containsImg(dirtyCopyImgHandle, dirtyCopyImgCount, dirtyCopyImgOverflow, dstImg))) {
            flushMask |= P_IMG_COPY_W;
        }
        if ((needCopy & P_BUF_COPY_W) != 0 && (srcBuf == 0L || overlapsDirtyBuf(srcBuf, srcStart, srcEnd))) {
            flushMask |= P_BUF_COPY_W;
        }
        if (flushMask != 0 && cmdBuf != null) {
            emitBarrier(
                cmdBuf,
                srcStageFor(flushMask),
                srcAccessFor(flushMask),
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COPY_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR
                    | KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR);
            needCopy &= ~flushMask;
            if ((flushMask & P_BUF_COPY_W) != 0) {
                dirtyBufCount = 0;
                dirtyBufOverflow = false;
            }
            if ((flushMask & P_IMG_COPY_W) != 0) {
                dirtyCopyImgCount = 0;
                dirtyCopyImgOverflow = false;
            }
        }
        if (dstImg == 0L) dirtyCopyImgOverflow = true; else recordDirtyCopyImg(dstImg);
        needCopy |= (P_IMG_COPY_W | P_BUF_COPY_R);
        needClear |= P_IMG_COPY_W;
        needGfx |= P_IMG_COPY_W;
        needEnd |= (P_IMG_COPY_W | P_BUF_COPY_R);
    }

    /** {@code HEAD} on {@code copyTextureToBuffer}. */
    public static void onBeforeCopyTextureToBuffer(VkCommandBuffer cmdBuf, GpuTexture src, GpuBuffer dst) {
        if (!barriersEnabled()) {
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        int flushMask = needCopy & (P_IMG_ALL | P_BUF_ALL);
        if (flushMask != 0 && cmdBuf != null) {
            emitBarrier(
                cmdBuf,
                srcStageFor(flushMask),
                srcAccessFor(flushMask),
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COPY_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR
                    | KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR);
            needCopy &= ~flushMask;
            dirtyBufCount = 0;
            dirtyBufOverflow = false;
            dirtyCopyImgCount = 0;
            dirtyCopyImgOverflow = false;
        }
        long dstBuf = vkBufOf(dst);
        if (dstBuf == 0L) {
            dirtyBufOverflow = true;
        } else {
            recordDirtyBuf(dstBuf, 0L, Long.MAX_VALUE);
        }
        needCopy |= (P_BUF_COPY_W | P_IMG_COPY_R);
        needClear |= P_IMG_COPY_R;
        needGfx |= (P_BUF_COPY_W | P_IMG_COPY_R);
        needEnd |= (P_BUF_COPY_W | P_IMG_COPY_R);
        needHostRead = true;
    }

    /** {@code HEAD} on {@code copyTextureToTexture}. */
    public static void onBeforeCopyTextureToTexture(VkCommandBuffer cmdBuf, GpuTexture src, GpuTexture dst) {
        if (!barriersEnabled()) {
            return;
        }
        if (cmdBuf == null && needEnd != 0) {
            resetBarrierState();
        }
        int flushMask = needCopy & P_IMG_ALL;
        if (flushMask != 0 && cmdBuf != null) {
            emitBarrier(
                cmdBuf,
                srcStageFor(flushMask),
                srcAccessFor(flushMask),
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COPY_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR
                    | KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR);
            needCopy &= ~flushMask;
            dirtyCopyImgCount = 0;
            dirtyCopyImgOverflow = false;
        }
        long dstImg = vkImgOf(dst);
        if (dstImg == 0L) dirtyCopyImgOverflow = true; else recordDirtyCopyImg(dstImg);
        needCopy |= (P_IMG_COPY_W | P_IMG_COPY_R);
        needClear |= (P_IMG_COPY_W | P_IMG_COPY_R);
        needGfx |= (P_IMG_COPY_W | P_IMG_COPY_R);
        needEnd |= (P_IMG_COPY_W | P_IMG_COPY_R);
    }

    // =========================================================================
    // (b) VkFramebuffer cache (deferred destroy via VulkanCommandEncoder)
    // =========================================================================

    private static final int MAX_FB_CACHE = 256;
    private static final Object FB_LOCK = new Object();
    private static final Object2LongLinkedOpenHashMap<FbKey> FB_CACHE = new Object2LongLinkedOpenHashMap<>();
    private static final FbKey FB_PROBE = new FbKey();
    private static volatile boolean hasCachedFbs;
    private static boolean lastFbCached;

    private static final class FbKey {
        long renderPass;
        int width;
        int height;
        int count;
        long v0;
        long v1;
        long[] extra; // used only when count > 2 (e.g. 7-attachment OIT)
        int hash;

        void set(long rp, int w, int h, LongBuffer att, int n, boolean copyExtra) {
            this.renderPass = rp;
            this.width = w;
            this.height = h;
            this.count = n;
            int pos = att.position();
            this.v0 = n > 0 ? att.get(pos) : 0L;
            this.v1 = n > 1 ? att.get(pos + 1) : 0L;
            int hc = Long.hashCode(rp);
            hc = 31 * hc + w;
            hc = 31 * hc + h;
            hc = 31 * hc + n;
            hc = 31 * hc + Long.hashCode(v0);
            hc = 31 * hc + Long.hashCode(v1);
            if (n > 2) {
                int extraLen = n - 2;
                if (copyExtra || this.extra == null || this.extra.length != extraLen) {
                    this.extra = new long[extraLen];
                }
                for (int i = 0; i < extraLen; i++) {
                    long v = att.get(pos + 2 + i);
                    this.extra[i] = v;
                    hc = 31 * hc + Long.hashCode(v);
                }
            } else {
                this.extra = null;
            }
            this.hash = hc;
        }

        boolean containsView(long view) {
            if (count > 0 && v0 == view) return true;
            if (count > 1 && v1 == view) return true;
            if (extra != null) {
                for (long v : extra) {
                    if (v == view) return true;
                }
            }
            return false;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof FbKey k)) return false;
            return renderPass == k.renderPass
                && width == k.width
                && height == k.height
                && count == k.count
                && v0 == k.v0
                && v1 == k.v1
                && (count <= 2 || Arrays.equals(extra, k.extra));
        }
    }

    /** {@code REDIRECT_INVOKE} on {@code VK12.vkCreateFramebuffer} in {@code VulkanCommandEncoder.createRenderPass}. */
    public static int createOrGetFramebuffer(
        VkDevice vkDevice,
        VkFramebufferCreateInfo createInfo,
        VkAllocationCallbacks allocator,
        LongBuffer pFramebuffer,
        VulkanCommandEncoder encoder
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_FB_CACHE
            || allocator != null || createInfo.layers() != 1) {
            lastFbCached = false;
            return VK12.vkCreateFramebuffer(vkDevice, createInfo, allocator, pFramebuffer);
        }
        LongBuffer att = createInfo.pAttachments();
        int count = createInfo.attachmentCount();
        if (att == null || count <= 0 || att.remaining() < count) {
            lastFbCached = false;
            return VK12.vkCreateFramebuffer(vkDevice, createInfo, allocator, pFramebuffer);
        }
        long rp = createInfo.renderPass();
        int w = createInfo.width();
        int h = createInfo.height();
        synchronized (FB_LOCK) {
            FB_PROBE.set(rp, w, h, att, count, false);
            long hit = FB_CACHE.getAndMoveToLast(FB_PROBE);
            if (hit != 0L) {
                pFramebuffer.put(0, hit);
                lastFbCached = true;
                RenderAccelState.fbCacheHits++;
                return VK12.VK_SUCCESS;
            }
        }
        int rc = VK12.vkCreateFramebuffer(vkDevice, createInfo, null, pFramebuffer);
        if (rc != VK12.VK_SUCCESS) {
            lastFbCached = false;
            return rc;
        }
        long fb = pFramebuffer.get(0);
        FbKey key = new FbKey();
        key.set(rp, w, h, att, count, true);
        long evicted = 0L;
        synchronized (FB_LOCK) {
            if (FB_CACHE.size() >= MAX_FB_CACHE) {
                evicted = FB_CACHE.removeFirstLong();
            }
            FB_CACHE.putAndMoveToLast(key, fb);
            hasCachedFbs = true;
        }
        if (evicted != 0L) {
            final long dead = evicted;
            encoder.queueForDestroy(() -> VK12.vkDestroyFramebuffer(vkDevice, dead, null));
        }
        lastFbCached = true;
        RenderAccelState.fbCacheMisses++;
        return VK12.VK_SUCCESS;
    }

    /** {@code REDIRECT_INVOKE} on {@code queueForDestroy} in {@code VulkanCommandEncoder.createRenderPass}. */
    public static void maybeQueueFramebufferDestroy(VulkanCommandEncoder encoder, Destroyable destroyable) {
        if (lastFbCached) {
            lastFbCached = false;
            return;
        }
        encoder.queueForDestroy(destroyable);
    }

    /** {@code BEFORE_INVOKE} on {@code queueForDestroy} in {@code VulkanGpuTextureView.close()}. */
    public static void onTextureViewClose(VulkanDevice device, long vkImageView) {
        if (!hasCachedFbs || device == null || vkImageView == 0L) {
            return;
        }
        VkDevice vkDev = device.vkDevice();
        VulkanCommandEncoder encoder = device.createCommandEncoder();
        synchronized (FB_LOCK) {
            ObjectBidirectionalIterator<Object2LongMap.Entry<FbKey>> it = FB_CACHE.object2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                Object2LongMap.Entry<FbKey> e = it.next();
                if (e.getKey().containsView(vkImageView)) {
                    final long fb = e.getLongValue();
                    it.remove();
                    encoder.queueForDestroy(() -> VK12.vkDestroyFramebuffer(vkDev, fb, null));
                }
            }
            hasCachedFbs = !FB_CACHE.isEmpty();
        }
    }

    // =========================================================================
    // (c) VkBufferView cache (for TEXEL_BUFFER on VulkanGpuBuffer.Direct)
    // =========================================================================

    private static final int MAX_BV_CACHE = 256;
    private static final Object BV_LOCK = new Object();
    private static final Object2LongLinkedOpenHashMap<BvKey> BV_CACHE = new Object2LongLinkedOpenHashMap<>();
    private static final BvKey BV_PROBE = new BvKey();
    private static volatile boolean hasCachedBvs;
    private static boolean lastBvCached;

    private static final class BvKey {
        long buffer;
        long offset;
        long range;
        int format;
        int hash;

        void set(long buf, long off, long rng, int fmt) {
            this.buffer = buf;
            this.offset = off;
            this.range = rng;
            this.format = fmt;
            int hc = Long.hashCode(buf);
            hc = 31 * hc + Long.hashCode(off);
            hc = 31 * hc + Long.hashCode(rng);
            hc = 31 * hc + fmt;
            this.hash = hc;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof BvKey k)) return false;
            return buffer == k.buffer && offset == k.offset && range == k.range && format == k.format;
        }
    }

    /** {@code REDIRECT_INVOKE} on {@code VK12.vkCreateBufferView} in {@code VulkanRenderPass.pushDescriptors}. */
    public static int createOrGetBufferView(
        VkDevice vkDevice,
        VkBufferViewCreateInfo createInfo,
        VkAllocationCallbacks allocator,
        LongBuffer pView,
        VulkanCommandEncoder encoder,
        GpuBufferSlice slice
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_BV_CACHE
            || allocator != null || slice == null || !(slice.buffer() instanceof VulkanGpuBuffer.Direct)) {
            lastBvCached = false;
            return VK12.vkCreateBufferView(vkDevice, createInfo, allocator, pView);
        }
        long buf = createInfo.buffer();
        long off = createInfo.offset();
        long rng = createInfo.range();
        int fmt = createInfo.format();
        synchronized (BV_LOCK) {
            BV_PROBE.set(buf, off, rng, fmt);
            long hit = BV_CACHE.getAndMoveToLast(BV_PROBE);
            if (hit != 0L) {
                pView.put(0, hit);
                lastBvCached = true;
                RenderAccelState.bvCacheHits++;
                return VK12.VK_SUCCESS;
            }
        }
        int rc = VK12.vkCreateBufferView(vkDevice, createInfo, null, pView);
        if (rc != VK12.VK_SUCCESS) {
            lastBvCached = false;
            return rc;
        }
        long view = pView.get(0);
        BvKey key = new BvKey();
        key.set(buf, off, rng, fmt);
        long evicted = 0L;
        synchronized (BV_LOCK) {
            if (BV_CACHE.size() >= MAX_BV_CACHE) {
                evicted = BV_CACHE.removeFirstLong();
            }
            BV_CACHE.putAndMoveToLast(key, view);
            hasCachedBvs = true;
        }
        if (evicted != 0L) {
            final long dead = evicted;
            encoder.queueForDestroy(() -> VK12.vkDestroyBufferView(vkDevice, dead, null));
        }
        lastBvCached = true;
        RenderAccelState.bvCacheMisses++;
        return VK12.VK_SUCCESS;
    }

    /** {@code REDIRECT_INVOKE} on {@code queueForDestroy} in {@code VulkanRenderPass.pushDescriptors}. */
    public static void maybeQueueBufferViewDestroy(VulkanCommandEncoder encoder, Destroyable destroyable) {
        if (lastBvCached) {
            lastBvCached = false;
            return;
        }
        encoder.queueForDestroy(destroyable);
    }

    private static void evictBufferViews(VulkanDevice device, long vkBuffer) {
        if (!hasCachedBvs || device == null || vkBuffer == 0L) {
            return;
        }
        VkDevice vkDev = device.vkDevice();
        VulkanCommandEncoder encoder = device.createCommandEncoder();
        synchronized (BV_LOCK) {
            ObjectBidirectionalIterator<Object2LongMap.Entry<BvKey>> it = BV_CACHE.object2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                Object2LongMap.Entry<BvKey> e = it.next();
                if (e.getKey().buffer == vkBuffer) {
                    final long view = e.getLongValue();
                    it.remove();
                    encoder.queueForDestroy(() -> VK12.vkDestroyBufferView(vkDev, view, null));
                }
            }
            hasCachedBvs = !BV_CACHE.isEmpty();
        }
    }

    // =========================================================================
    // (d) True persistent VMA mapping for VulkanGpuBuffer$Direct (HOST_COHERENT)
    // =========================================================================

    private static final Object MAP_LOCK = new Object();
    private static final Long2LongOpenHashMap PERSIST_MAPS = new Long2LongOpenHashMap();
    private static volatile boolean hasPersistMaps;

    /**
     * {@code REDIRECT_INVOKE} on {@code Vma.vmaMapMemory} in {@code VulkanGpuBuffer$Direct.map}.
     *
     * <p>{@code VulkanGpuBuffer$Direct.<init>} always sets
     * {@code HOST_VISIBLE | HOST_COHERENT} for every buffer with {@code MAP_READ | MAP_WRITE},
     * and {@code map()} rejects all other buffers, so no explicit flush/invalidate is needed.
     */
    public static int persistentVmaMap(long vma, long allocation, PointerBuffer ppData, int mappingRefCount) {
        if (hasPersistMaps) {
            synchronized (MAP_LOCK) {
                long ptr = PERSIST_MAPS.get(allocation);
                if (ptr != 0L) {
                    ppData.put(0, ptr);
                    RenderAccelState.persistMapHits++;
                    return VK12.VK_SUCCESS;
                }
            }
        }
        int rc = Vma.vmaMapMemory(vma, allocation, ppData);
        // Only adopt into persistent tracking on the 0 -> 1 transition so prior un-cached maps
        // cannot skew VMA's internal map reference count when stateDedup flips dynamically.
        if (rc == VK12.VK_SUCCESS && mappingRefCount == 1
            && RenderAccelState.stateDedup && !RenderAccelState.DISABLE_PERSIST_MAP) {
            long ptr = ppData.get(0);
            if (ptr != 0L) {
                synchronized (MAP_LOCK) {
                    PERSIST_MAPS.put(allocation, ptr);
                    hasPersistMaps = true;
                }
                RenderAccelState.persistMapMisses++;
            }
        }
        return rc;
    }

    /** {@code REDIRECT_INVOKE} on {@code Vma.vmaUnmapMemory} in {@code VulkanGpuBuffer$Direct$1.run}. */
    public static void persistentVmaUnmap(long vma, long allocation) {
        if (hasPersistMaps) {
            synchronized (MAP_LOCK) {
                if (PERSIST_MAPS.containsKey(allocation)) {
                    return;
                }
            }
        }
        Vma.vmaUnmapMemory(vma, allocation);
    }

    /** {@code BEFORE_INVOKE} on {@code queueForDestroy} in {@code VulkanGpuBuffer$Direct.close()}. */
    public static void onDirectBufferClose(VulkanGpuBuffer buffer, VulkanDevice device, long vmaAllocation) {
        if (hasPersistMaps && device != null && vmaAllocation != 0L) {
            long removed;
            synchronized (MAP_LOCK) {
                removed = PERSIST_MAPS.remove(vmaAllocation);
                hasPersistMaps = !PERSIST_MAPS.isEmpty();
            }
            if (removed != 0L) {
                Vma.vmaUnmapMemory(device.vma(), vmaAllocation);
            }
        }
        if (buffer != null) {
            evictBufferViews(device, buffer.vkBuffer());
        }
    }

    // =========================================================================
    // (e) Release checkpoints & debug labels + (g) VK_KHR_unified_image_layouts
    // =========================================================================

    private static int openDebugGroups;
    private static FeatureSet unifiedImageLayoutsFeatureSet;

    /** {@code HEAD} on {@code VulkanBackend.createDevice(String, int, GpuDebugOptions)}. */
    public static void onBeforeCreateDevice(GpuDebugOptions debugOptions) {
        RenderAccelState.validationLayersEnabled = debugOptions != null && debugOptions.useValidationLayers();
    }

    /** {@code HEAD} on private {@code VulkanBackend.createDevice(FeatureSet, VulkanPhysicalDevice)}. */
    public static void onCreatingVkDevice(FeatureSet enabledFeatures) {
        RenderAccelState.unifiedLayoutsActive = enabledFeatures != null
            && enabledFeatures.extensions().contains(KHRUnifiedImageLayouts.VK_KHR_UNIFIED_IMAGE_LAYOUTS_EXTENSION_NAME);
    }

    /** {@code TAIL_FILTER_RETURN} on {@code VulkanFeatureSets.optionalFeatureSets()}. */
    public static Set<FeatureSet> filterOptionalFeatureSets(Set<FeatureSet> base) {
        if (!RenderAccelState.isEarlyStateDedupRequested()) {
            return base;
        }
        boolean wantUnified = !RenderAccelState.DISABLE_UNIFIED_LAYOUTS;
        boolean dropCheckpoints = !RenderAccelState.DISABLE_NO_DEBUG
            && !RenderAccelState.validationLayersEnabled
            && !RenderAccelState.VK_DEBUG;
        if (!wantUnified && !dropCheckpoints) {
            return base;
        }
        ObjectOpenHashSet<FeatureSet> copy = new ObjectOpenHashSet<>(base);
        if (dropCheckpoints) {
            copy.remove(VulkanFeatureSets.NV_DIAGNOSTIC_CHECKPOINT_FEATURESET);
            copy.remove(VulkanFeatureSets.AMD_BUFFER_MARKER_FEATURESET);
        }
        if (wantUnified) {
            FeatureSet fs = unifiedImageLayoutsFeatureSet;
            if (fs == null) {
                VulkanPNextStruct struct = new VulkanPNextStruct(VkPhysicalDeviceUnifiedImageLayoutsFeaturesKHR.class);
                VulkanFeature feat = new VulkanFeature(struct, "unifiedImageLayouts");
                fs = new FeatureSet(
                    "KHR Unified Image Layouts",
                    Set.of(KHRUnifiedImageLayouts.VK_KHR_UNIFIED_IMAGE_LAYOUTS_EXTENSION_NAME),
                    Set.of(feat));
                unifiedImageLayoutsFeatureSet = fs;
            }
            copy.add(fs);
        }
        return copy;
    }

    /** {@code HEAD_VETO} for checkpoints and {@code VulkanDebug$Enabled.setObjectName}. */
    public static boolean shouldSkipVkDebug() {
        if (RenderAccelState.stateDedup && !RenderAccelState.DISABLE_NO_DEBUG
            && !RenderAccelState.validationLayersEnabled && !RenderAccelState.VK_DEBUG) {
            RenderAccelState.debugCallsSkipped++;
            return true;
        }
        return false;
    }

    /** {@code HEAD_VETO} for {@code VulkanDebug$Enabled.beginDebugGroup} (keeps begin/end balanced). */
    public static boolean shouldSkipBeginDebugGroup() {
        if (shouldSkipVkDebug()) {
            return true;
        }
        openDebugGroups++;
        return false;
    }

    /** {@code HEAD_VETO} for {@code VulkanDebug$Enabled.endDebugGroup} (keeps begin/end balanced). */
    public static boolean shouldSkipEndDebugGroup() {
        if (openDebugGroups > 0) {
            openDebugGroups--;
            return false;
        }
        RenderAccelState.debugCallsSkipped++;
        return true;
    }

    // =========================================================================
    // (f) Skip empty VulkanTransientMemory command buffer
    // =========================================================================

    private static VkCommandBuffer pendingTransientCmdBuf;

    /** Called at {@code HEAD} of {@code VulkanTransientMemory.beginSubmit()}. */
    public static boolean shouldDeferTransientCmdBuf() {
        return RenderAccelState.stateDedup && !RenderAccelState.DISABLE_EMPTY_TRANSIENT;
    }

    /** Lazily allocates the transient copy command buffer on non-ReBAR GPUs when actually needed. */
    public static VkCommandBuffer allocLazyTransientCmdBuf(VulkanCommandEncoder encoder) {
        VkCommandBuffer cb = encoder.allocateAndBeginTransientCommandBuffer();
        pendingTransientCmdBuf = cb;
        return cb;
    }

    /** Consumed at {@code HEAD} of {@code VulkanQueue$Submission.close()} to prepend to stage 0. */
    public static VkCommandBuffer takePendingTransientCmdBuf() {
        VkCommandBuffer cb = pendingTransientCmdBuf;
        pendingTransientCmdBuf = null;
        return cb;
    }

    /** Records a skipped empty transient command buffer in {@code VulkanTransientMemory.endSubmit()}. */
    public static void onEmptyTransientSkipped() {
        RenderAccelState.emptyTransientSkipped++;
    }

    // =========================================================================
    // (g) RenderPassCache initialLayout = UNDEFINED on full-area loadOp == CLEAR
    // =========================================================================

    private static RenderPassCache fullAreaRenderPassCache;
    private static VulkanDevice fullAreaCacheDevice;
    private static volatile Thread fullAreaRenderPassThread;

    /**
     * {@code REDIRECT_INVOKE} on {@code RenderPassCache.getRenderPass(RenderPassLayout, List)}
     * in {@code VulkanCommandEncoder.createRenderPass}.
     *
     * <p>Only full-attachment {@code renderArea} passes use {@code initialLayout = UNDEFINED}
     * on {@code CLEAR}; partial-area passes (such as {@code GuiItemAtlas.drawToSlot}) keep
     * {@code initialLayout = GENERAL} so pixels outside {@code renderArea} are preserved.
     */
    public static long getRenderPassForArea(
        RenderPassCache defaultCache,
        RenderPassLayout layout,
        List<RenderPassDescriptor.Attachment> attachments,
        VulkanDevice device,
        RenderPass.RenderArea renderArea,
        int width,
        int height
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_CLEAR_LAYOUT
            || renderArea == null
            || renderArea.x() != 0 || renderArea.y() != 0
            || renderArea.width() != width || renderArea.height() != height) {
            return defaultCache.getRenderPass(layout, attachments);
        }
        boolean anyClear = false;
        for (int i = 0, n = attachments.size(); i < n; i++) {
            RenderPassDescriptor.Attachment a = attachments.get(i);
            if (a.textureView().getWidth(0) != width || a.textureView().getHeight(0) != height) {
                return defaultCache.getRenderPass(layout, attachments);
            }
            if (a.clearValue() != null) {
                anyClear = true;
            }
        }
        if (!anyClear) {
            return defaultCache.getRenderPass(layout, attachments);
        }
        RenderPassCache cache = fullAreaRenderPassCache;
        if (cache == null || fullAreaCacheDevice != device) {
            cache = new RenderPassCache(device);
            fullAreaRenderPassCache = cache;
            fullAreaCacheDevice = device;
        }
        fullAreaRenderPassThread = Thread.currentThread();
        try {
            return cache.getRenderPass(layout, attachments);
        } finally {
            fullAreaRenderPassThread = null;
        }
    }

    /** {@code REDIRECT_INVOKE} on {@code VkAttachmentDescription2.initialLayout(int)} in {@code RenderPassCache}. */
    public static VkAttachmentDescription2 filterAttachmentInitialLayout(
        VkAttachmentDescription2 desc, int defaultLayout
    ) {
        if (fullAreaRenderPassThread == Thread.currentThread()
            && desc.loadOp() == VK12.VK_ATTACHMENT_LOAD_OP_CLEAR) {
            int stencilOp = desc.stencilLoadOp();
            if (!hasStencilAspect(desc.format())
                || stencilOp == VK12.VK_ATTACHMENT_LOAD_OP_CLEAR
                || stencilOp == VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE) {
                return desc.initialLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED);
            }
        }
        return desc.initialLayout(defaultLayout);
    }

    private static boolean hasStencilAspect(int vkFormat) {
        return vkFormat == VK12.VK_FORMAT_S8_UINT
            || vkFormat == VK12.VK_FORMAT_D16_UNORM_S8_UINT
            || vkFormat == VK12.VK_FORMAT_D24_UNORM_S8_UINT
            || vkFormat == VK12.VK_FORMAT_D32_SFLOAT_S8_UINT;
    }

    // =========================================================================
    // (h) Disk-backed VkPipelineCache (<gameDir>/.marrow/vk_pipeline.cache)
    // =========================================================================

    private static final long MAX_PIPELINE_CACHE_BYTES = 128L * 1024L * 1024L;
    private static final int VK_PIPELINE_CACHE_HEADER_MIN = 32;
    private static final Object PIPE_CACHE_LOCK = new Object();
    private static volatile long pipelineCacheHandle;
    private static volatile VkDevice pipelineCacheDevice;
    private static volatile boolean pipelineCacheFailed;

    /** {@code REDIRECT_INVOKE} on {@code VK12.vkCreateGraphicsPipelines} in {@code VulkanRenderPipeline.compile}. */
    public static int createGraphicsPipelinesCached(
        VkDevice vkDevice,
        long existingCache,
        VkGraphicsPipelineCreateInfo.Buffer createInfos,
        VkAllocationCallbacks allocator,
        LongBuffer pPipelines
    ) {
        long cache = existingCache;
        if (cache == 0L && !RenderAccelState.DISABLE_PIPE_CACHE && RenderAccelState.isEarlyStateDedupRequested()) {
            cache = getOrCreatePipelineCache(vkDevice);
        }
        return VK12.vkCreateGraphicsPipelines(vkDevice, cache, createInfos, allocator, pPipelines);
    }

    private static Path resolvePipelineCachePath() {
        String gd = System.getProperty("marrow.gamedir");
        if (gd == null || gd.isBlank()) {
            gd = System.getProperty("user.dir", ".");
        }
        return Path.of(gd).resolve(".marrow").resolve("vk_pipeline.cache");
    }

    private static long getOrCreatePipelineCache(VkDevice vkDevice) {
        long h = pipelineCacheHandle;
        if (h != 0L && pipelineCacheDevice == vkDevice) {
            return h;
        }
        if (pipelineCacheFailed) {
            return 0L;
        }
        synchronized (PIPE_CACHE_LOCK) {
            if (pipelineCacheHandle != 0L && pipelineCacheDevice == vkDevice) {
                return pipelineCacheHandle;
            }
            if (pipelineCacheFailed) {
                return 0L;
            }
            ByteBuffer initial = loadValidatedPipelineCache(vkDevice, resolvePipelineCachePath());
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer pCache = stack.callocLong(1);
                VkPipelineCacheCreateInfo ci = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
                if (initial != null) {
                    ci.pInitialData(initial);
                }
                int rc = VK12.vkCreatePipelineCache(vkDevice, ci, null, pCache);
                if (rc != VK12.VK_SUCCESS && initial != null) {
                    ci.pInitialData(null);
                    rc = VK12.vkCreatePipelineCache(vkDevice, ci, null, pCache);
                    if (rc == VK12.VK_SUCCESS) {
                        RenderAccelState.pipelineCacheLoadedBytes = 0L;
                    }
                } else if (rc == VK12.VK_SUCCESS && initial != null) {
                    RenderAccelState.pipelineCacheLoadedBytes = initial.remaining();
                }
                if (rc == VK12.VK_SUCCESS) {
                    pipelineCacheDevice = vkDevice;
                    pipelineCacheHandle = pCache.get(0);
                    RenderAccelState.pipelineCacheActive = true;
                    RenderAccelState.setPreStatsShutdownCallback(RenderpearlVulkanAccel::flushPipelineCacheIfOpen);
                    return pipelineCacheHandle;
                }
                pipelineCacheFailed = true;
                return 0L;
            } finally {
                if (initial != null) {
                    MemoryUtil.memFree(initial);
                }
            }
        }
    }

    private static ByteBuffer loadValidatedPipelineCache(VkDevice vkDevice, Path path) {
        if (!Files.isRegularFile(path)) {
            return null;
        }
        ByteBuffer buf = null;
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size < VK_PIPELINE_CACHE_HEADER_MIN || size > MAX_PIPELINE_CACHE_BYTES) {
                return null;
            }
            buf = MemoryUtil.memAlloc((int) size).order(ByteOrder.LITTLE_ENDIAN);
            while (buf.hasRemaining()) {
                if (ch.read(buf) < 0) {
                    MemoryUtil.memFree(buf);
                    return null;
                }
            }
            buf.flip();
            int headerSize = buf.getInt(0);
            int headerVersion = buf.getInt(4);
            int vendorId = buf.getInt(8);
            int deviceId = buf.getInt(12);
            if (headerSize < VK_PIPELINE_CACHE_HEADER_MIN || headerSize > size || headerVersion != 1) {
                MemoryUtil.memFree(buf);
                return null;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
                VK12.vkGetPhysicalDeviceProperties(vkDevice.getPhysicalDevice(), props);
                if (props.vendorID() != vendorId || props.deviceID() != deviceId) {
                    MemoryUtil.memFree(buf);
                    return null;
                }
                ByteBuffer uuid = props.pipelineCacheUUID();
                for (int i = 0; i < VK12.VK_UUID_SIZE; i++) {
                    if (buf.get(16 + i) != uuid.get(i)) {
                        MemoryUtil.memFree(buf);
                        return null;
                    }
                }
            }
            return buf;
        } catch (IOException | RuntimeException e) {
            if (buf != null) {
                MemoryUtil.memFree(buf);
            }
            return null;
        }
    }

    private static void flushPipelineCacheIfOpen() {
        synchronized (PIPE_CACHE_LOCK) {
            if (pipelineCacheHandle == 0L || pipelineCacheDevice == null) {
                return;
            }
            writePipelineCacheLocked(pipelineCacheDevice, pipelineCacheHandle);
        }
    }

    private static void saveAndDestroyPipelineCache(VkDevice vkDevice) {
        synchronized (PIPE_CACHE_LOCK) {
            if (pipelineCacheHandle == 0L || pipelineCacheDevice != vkDevice) {
                return;
            }
            long handle = pipelineCacheHandle;
            pipelineCacheHandle = 0L;
            pipelineCacheDevice = null;
            pipelineCacheFailed = false;
            try {
                writePipelineCacheLocked(vkDevice, handle);
            } finally {
                VK12.vkDestroyPipelineCache(vkDevice, handle, null);
            }
        }
    }

    private static void writePipelineCacheLocked(VkDevice vkDevice, long handle) {
        ByteBuffer data = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pSize = stack.callocPointer(1);
            int rc = VK12.vkGetPipelineCacheData(vkDevice, handle, pSize, null);
            long size = pSize.get(0);
            if (rc == VK12.VK_SUCCESS && size >= VK_PIPELINE_CACHE_HEADER_MIN && size <= MAX_PIPELINE_CACHE_BYTES) {
                data = MemoryUtil.memAlloc((int) size);
                rc = VK12.vkGetPipelineCacheData(vkDevice, handle, pSize, data);
                long written = pSize.get(0);
                if (rc == VK12.VK_SUCCESS && written >= VK_PIPELINE_CACHE_HEADER_MIN && written <= size) {
                    data.position(0).limit((int) written);
                    Path target = resolvePipelineCachePath();
                    Path parent = target.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    Path tmp = target.resolveSibling("vk_pipeline.cache.tmp." + ProcessHandle.current().pid());
                    try (FileChannel ch = FileChannel.open(
                        tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                        while (data.hasRemaining()) {
                            ch.write(data);
                        }
                    }
                    try {
                        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    RenderAccelState.pipelineCacheSavedBytes = written;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Cache persistence is best-effort and must never fail device shutdown.
        } finally {
            if (data != null) {
                MemoryUtil.memFree(data);
            }
        }
    }

    // =========================================================================
    // (i) VulkanRenderPass state & descriptor deduplication
    // =========================================================================

    private static final int MAX_VB_SLOTS = 16;
    private static VulkanRenderPass activeVkPass;
    private static final long[] boundVbHandle = new long[MAX_VB_SLOTS];
    private static final long[] boundVbOffset = new long[MAX_VB_SLOTS];
    private static long boundIbHandle;
    private static IndexType boundIbType;
    private static boolean scissorValid;
    private static int scissorX;
    private static int scissorY;
    private static int scissorW;
    private static int scissorH;

    private static void resetPassState(VulkanRenderPass pass) {
        activeVkPass = pass;
        Arrays.fill(boundVbHandle, 0L);
        Arrays.fill(boundVbOffset, 0L);
        boundIbHandle = 0L;
        boundIbType = null;
        scissorValid = false;
    }

    /** {@code TAIL} on {@code VulkanRenderPass.<init>}. */
    public static void onVkRenderPassInit(VulkanRenderPass pass, RenderPass.RenderArea renderArea) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_VK_DEDUP) {
            activeVkPass = null;
            return;
        }
        resetPassState(pass);
        if (renderArea != null) {
            scissorValid = true;
            scissorX = renderArea.x();
            scissorY = renderArea.y();
            scissorW = renderArea.width();
            scissorH = renderArea.height();
        }
    }

    /** {@code HEAD_VETO} on {@code VulkanRenderPass.setUniform(int, Object)}. */
    public static boolean shouldSkipVkSetUniform(ReferenceList<Object> uniforms, int slot, Object value) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_VK_DEDUP) {
            return false;
        }
        if (slot < 0 || slot >= uniforms.size()) {
            return false;
        }
        Object prev = uniforms.get(slot);
        if (uniformValueEquals(prev, value)) {
            RenderAccelState.descUpdatesSkipped++;
            return true;
        }
        return false;
    }

    private static boolean uniformValueEquals(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof GpuBufferSlice sa && b instanceof GpuBufferSlice sb) {
            return sa.buffer() == sb.buffer() && sa.offset() == sb.offset() && sa.length() == sb.length();
        }
        if (a instanceof TextureViewAndSampler ta && b instanceof TextureViewAndSampler tb) {
            return ta.view() == tb.view() && ta.sampler() == tb.sampler();
        }
        return false;
    }

    /** {@code HEAD_VETO} on {@code VulkanRenderPass.setVertexBuffer(int, GpuBufferSlice)}. */
    public static boolean shouldSkipVkSetVertexBuffer(VulkanRenderPass pass, int slot, GpuBufferSlice slice) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_VK_DEDUP || slice == null) {
            return false;
        }
        if (slot < 0 || slot >= MAX_VB_SLOTS || !(slice.buffer() instanceof VulkanGpuBuffer vb)) {
            return false;
        }
        if (activeVkPass != pass) {
            resetPassState(pass);
        }
        long handle = vb.vkBuffer();
        long off = slice.offset();
        if (handle != 0L && boundVbHandle[slot] == handle && boundVbOffset[slot] == off) {
            RenderAccelState.vkStateSkipped++;
            return true;
        }
        boundVbHandle[slot] = handle;
        boundVbOffset[slot] = off;
        return false;
    }

    /** {@code HEAD_VETO} on {@code VulkanRenderPass.setIndexBuffer(GpuBuffer, IndexType)}. */
    public static boolean shouldSkipVkSetIndexBuffer(VulkanRenderPass pass, GpuBuffer buffer, IndexType type) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_VK_DEDUP
            || type == null || !(buffer instanceof VulkanGpuBuffer vb)) {
            return false;
        }
        if (activeVkPass != pass) {
            resetPassState(pass);
        }
        long handle = vb.vkBuffer();
        if (handle != 0L && boundIbHandle == handle && boundIbType == type) {
            RenderAccelState.vkStateSkipped++;
            return true;
        }
        boundIbHandle = handle;
        boundIbType = type;
        return false;
    }

    /** {@code HEAD_VETO} on {@code VulkanRenderPass.enableScissor(int, int, int, int)} (also covers disableScissor). */
    public static boolean shouldSkipVkEnableScissor(VulkanRenderPass pass, int x, int y, int w, int h) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_VK_DEDUP) {
            return false;
        }
        if (activeVkPass != pass) {
            resetPassState(pass);
        }
        if (scissorValid && scissorX == x && scissorY == y && scissorW == w && scissorH == h) {
            RenderAccelState.vkStateSkipped++;
            return true;
        }
        scissorValid = true;
        scissorX = x;
        scissorY = y;
        scissorW = w;
        scissorH = h;
        return false;
    }

    // =========================================================================
    // (j) Bounded 1-slot async vkQueuePresentKHR + deferred vkAcquireNextImageKHR
    // =========================================================================

    private static final Object PRESENT_LOCK = new Object();
    private static volatile Thread presentThread;
    private static volatile boolean presentStop;
    private static volatile boolean presentBusy;
    private static volatile boolean hasCompletedResult;
    private static volatile Thread waitingThread;

    // 1-slot request (written before volatile presentBusy = true).
    private static VkQueue reqQueue;
    private static long reqSwapchain;
    private static int reqImageIndex;
    private static long reqWaitSemaphore;
    private static VulkanDevice reqDevice;

    // 1-slot result (written before volatile presentBusy = false).
    private static int completedResult;
    private static VulkanDevice completedDevice;
    private static Throwable completedThrowable;

    // Deferred acquire & feedback state (Render thread only).
    private static boolean acquireDeferred;
    private static boolean inRealAcquire;
    private static boolean deferredAcquireFailed;
    private static volatile boolean pendingSuboptimal;
    private static volatile boolean pendingOutOfDate;
    private static SurfaceException pendingSurfaceException;

    private static boolean asyncPresentEnabled() {
        return RenderAccelState.stateDedup && !RenderAccelState.DISABLE_ASYNC_PRESENT;
    }

    private static void ensurePresentThread() {
        Thread t = presentThread;
        if (t != null && t.isAlive()) {
            return;
        }
        synchronized (PRESENT_LOCK) {
            t = presentThread;
            if (t != null && t.isAlive()) {
                return;
            }
            presentStop = false;
            t = new Thread(RenderpearlVulkanAccel::presentLoop, "marrow-vk-present");
            t.setDaemon(true);
            t.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
            presentThread = t;
            t.start();
        }
    }

    private static void presentLoop() {
        VkPresentInfoKHR info = null;
        LongBuffer pWait = null;
        LongBuffer pSwap = null;
        IntBuffer pIdx = null;
        try {
            info = VkPresentInfoKHR.calloc().sType$Default();
            pWait = MemoryUtil.memAllocLong(1);
            pSwap = MemoryUtil.memAllocLong(1);
            pIdx = MemoryUtil.memAllocInt(1);
            info.pWaitSemaphores(pWait);
            info.swapchainCount(1);
            info.pSwapchains(pSwap);
            info.pImageIndices(pIdx);
            while (true) {
                if (!presentBusy) {
                    for (int spin = 0; spin < RenderAccelState.ASYNC_PRESENT_WORKER_SPINS && !presentBusy && !presentStop; spin++) {
                        Thread.onSpinWait();
                    }
                    while (!presentBusy) {
                        if (presentStop) {
                            return;
                        }
                        LockSupport.park();
                    }
                }
                VkQueue q = reqQueue;
                VulkanDevice dev = reqDevice;
                pWait.put(0, reqWaitSemaphore);
                pSwap.put(0, reqSwapchain);
                pIdx.put(0, reqImageIndex);
                reqQueue = null;
                reqDevice = null;
                int rc = VK12.VK_SUCCESS;
                Throwable err = null;
                try {
                    rc = KHRSwapchain.vkQueuePresentKHR(q, info);
                } catch (Throwable t) {
                    err = t;
                } finally {
                    completedResult = rc;
                    completedDevice = dev;
                    completedThrowable = err;
                    hasCompletedResult = true;
                    presentBusy = false;
                    Thread w = waitingThread;
                    if (w != null) {
                        LockSupport.unpark(w);
                    }
                }
            }
        } finally {
            if (info != null) info.free();
            if (pWait != null) MemoryUtil.memFree(pWait);
            if (pSwap != null) MemoryUtil.memFree(pSwap);
            if (pIdx != null) MemoryUtil.memFree(pIdx);
            if (presentBusy) {
                presentBusy = false;
                Thread w = waitingThread;
                if (w != null) LockSupport.unpark(w);
            }
        }
    }

    /**
     * Waits for any in-flight {@code vkQueuePresentKHR} on {@code marrow-vk-present} to return
     * and records its status. Called before every {@code VkQueue} and {@code VkSwapchainKHR}
     * operation so external synchronization is strictly preserved.
     */
    public static void drainAsyncPresent() {
        if (!presentBusy && !hasCompletedResult) {
            return;
        }
        synchronized (PRESENT_LOCK) {
            if (presentBusy) {
                RenderAccelState.asyncPresentWaits++;
                for (int i = 0; i < RenderAccelState.ASYNC_PRESENT_WAIT_SPINS && presentBusy; i++) {
                    Thread.onSpinWait();
                }
                if (presentBusy) {
                    boolean interrupted = false;
                    waitingThread = Thread.currentThread();
                    try {
                        while (presentBusy) {
                            Thread pt = presentThread;
                            if (pt == null || !pt.isAlive()) {
                                presentBusy = false;
                                break;
                            }
                            LockSupport.parkNanos(PRESENT_LOCK, 100_000_000L);
                            if (Thread.interrupted()) {
                                interrupted = true;
                            }
                        }
                    } finally {
                        waitingThread = null;
                        if (interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            }
            if (hasCompletedResult) {
                hasCompletedResult = false;
                Throwable err = completedThrowable;
                completedThrowable = null;
                int rc = completedResult;
                VulkanDevice dev = completedDevice;
                completedDevice = null;
                if (err != null) {
                    if (err instanceof Error e) throw e;
                    if (err instanceof RuntimeException re) throw re;
                    throw new RuntimeException("Async vkQueuePresentKHR failed", err);
                }
                if (rc == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) {
                    pendingSuboptimal = true;
                    pendingOutOfDate = true;
                    pendingSurfaceException = new SurfaceException("Failed to present image, swapchain out of date");
                } else if (rc == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                    pendingSuboptimal = true;
                } else if (rc != VK12.VK_SUCCESS && dev != null) {
                    VulkanUtils.crashIfFailure(dev, rc, "Failed to present image");
                }
            }
        }
    }

    private static void shutdownAsyncPresent() {
        drainAsyncPresent();
        Thread t;
        synchronized (PRESENT_LOCK) {
            t = presentThread;
            presentStop = true;
            presentThread = null;
        }
        if (t != null) {
            LockSupport.unpark(t);
            try {
                t.join(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** {@code TAIL_FILTER_RETURN} on {@code VulkanGpuSurface.isSuboptimal()} (non-blocking). */
    public static boolean filterIsSuboptimal(boolean original) {
        return original || pendingSuboptimal;
    }

    /** {@code HEAD_VETO} on {@code VulkanGpuSurface.acquireNextTexture()}. */
    public static boolean shouldDeferAcquire(
        SurfaceException eatenException, boolean swapchainOutOfDate
    ) throws SurfaceException {
        if (inRealAcquire) {
            return false;
        }
        if (pendingSurfaceException != null) {
            SurfaceException ex = pendingSurfaceException;
            pendingSurfaceException = null;
            throw new SurfaceException(ex);
        }
        if (eatenException != null || swapchainOutOfDate) {
            drainAsyncPresent();
            return false;
        }
        if (pendingOutOfDate) {
            throw new SurfaceException("Failed to acquire image, swapchain out of date");
        }
        if (asyncPresentEnabled()) {
            acquireDeferred = true;
            deferredAcquireFailed = false;
            return true;
        }
        drainAsyncPresent();
        return false;
    }

    /** {@code HEAD_VETO} on {@code VulkanGpuSurface.blitFromTexture(...)}. */
    public static boolean onBeforeSurfaceBlit(VulkanGpuSurface surface) {
        if (!acquireDeferred) {
            if (presentBusy || hasCompletedResult) {
                drainAsyncPresent();
            }
            return false;
        }
        acquireDeferred = false;
        drainAsyncPresent();
        if (pendingOutOfDate) {
            deferredAcquireFailed = true;
            return true;
        }
        inRealAcquire = true;
        try {
            surface.acquireNextTexture();
            return false;
        } catch (SurfaceException e) {
            pendingSuboptimal = true;
            pendingOutOfDate = true;
            pendingSurfaceException = e;
            deferredAcquireFailed = true;
            return true;
        } finally {
            inRealAcquire = false;
        }
    }

    /** {@code HEAD_VETO} on {@code VulkanGpuSurface.present()}. */
    public static boolean shouldSkipSurfacePresent() {
        if (deferredAcquireFailed) {
            deferredAcquireFailed = false;
            return true;
        }
        return false;
    }

    /** {@code REDIRECT_INVOKE} on {@code KHRSwapchain.vkQueuePresentKHR} in {@code VulkanGpuSurface.present()}. */
    public static int queuePresent(VkQueue queue, VkPresentInfoKHR presentInfo, VulkanDevice device) {
        if (!asyncPresentEnabled()) {
            drainAsyncPresent();
            return KHRSwapchain.vkQueuePresentKHR(queue, presentInfo);
        }
        LongBuffer pWait = presentInfo.pWaitSemaphores();
        LongBuffer pSwap = presentInfo.pSwapchains();
        IntBuffer pIdx = presentInfo.pImageIndices();
        if (presentInfo.swapchainCount() != 1 || pWait == null || pWait.remaining() != 1
            || pSwap == null || pSwap.remaining() < 1 || pIdx == null || pIdx.remaining() < 1) {
            drainAsyncPresent();
            return KHRSwapchain.vkQueuePresentKHR(queue, presentInfo);
        }
        long waitSem = pWait.get(pWait.position());
        long swapchain = pSwap.get(pSwap.position());
        int imageIndex = pIdx.get(pIdx.position());

        drainAsyncPresent();
        ensurePresentThread();
        synchronized (PRESENT_LOCK) {
            reqQueue = queue;
            reqSwapchain = swapchain;
            reqImageIndex = imageIndex;
            reqWaitSemaphore = waitSem;
            reqDevice = device;
            presentBusy = true;
        }
        RenderAccelState.asyncPresents++;
        LockSupport.unpark(presentThread);
        return VK12.VK_SUCCESS;
    }

    /** {@code HEAD} on {@code VulkanGpuSurface.configure}, {@code destroySwapchain}, and {@code close}. */
    public static void onSurfaceReset() {
        drainAsyncPresent();
        acquireDeferred = false;
        deferredAcquireFailed = false;
        pendingSuboptimal = false;
        pendingOutOfDate = false;
        pendingSurfaceException = null;
    }

    // =========================================================================
    // (k) Bounded 1-slot async D3D12GpuSurface / DXGISwapchain3.present()
    // =========================================================================

    private static final Object DXGI_PRESENT_LOCK = new Object();
    private static volatile Thread dxgiPresentThread;
    private static volatile boolean dxgiPresentStop;
    private static volatile boolean dxgiPresentBusy;
    private static volatile boolean dxgiHasCompletedResult;
    private static volatile Thread dxgiWaitingThread;

    // 1-slot request (written before volatile dxgiPresentBusy = true).
    private static DXGISwapchain3 dxgiReqSwapchain;
    private static int dxgiReqSyncInterval;
    private static int dxgiReqFlags;

    // 1-slot result (written before volatile dxgiPresentBusy = false).
    private static int dxgiCompletedHr;
    private static Throwable dxgiCompletedThrowable;

    private static boolean asyncDxgiPresentEnabled() {
        return RenderAccelState.stateDedup
            && !RenderAccelState.DISABLE_ASYNC_DXGI_PRESENT;
    }

    private static void ensureDxgiPresentThread() {
        Thread t = dxgiPresentThread;
        if (t != null && t.isAlive()) {
            return;
        }
        synchronized (DXGI_PRESENT_LOCK) {
            t = dxgiPresentThread;
            if (t != null && t.isAlive()) {
                return;
            }
            dxgiPresentStop = false;
            t = new Thread(RenderpearlVulkanAccel::dxgiPresentLoop, "marrow-dxgi-present");
            t.setDaemon(true);
            t.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
            dxgiPresentThread = t;
            t.start();
        }
    }

    private static void dxgiPresentLoop() {
        while (true) {
            if (!dxgiPresentBusy) {
                for (int spin = 0; spin < RenderAccelState.ASYNC_PRESENT_WORKER_SPINS && !dxgiPresentBusy && !dxgiPresentStop; spin++) {
                    Thread.onSpinWait();
                }
                while (!dxgiPresentBusy) {
                    if (dxgiPresentStop) {
                        return;
                    }
                    LockSupport.park();
                }
            }
            DXGISwapchain3 sc = dxgiReqSwapchain;
            int syncInterval = dxgiReqSyncInterval;
            int flags = dxgiReqFlags;
            dxgiReqSwapchain = null;
            int hr = 0;
            Throwable err = null;
            try {
                hr = sc.present(syncInterval, flags);
            } catch (Throwable t) {
                err = t;
            } finally {
                dxgiCompletedHr = hr;
                dxgiCompletedThrowable = err;
                dxgiHasCompletedResult = true;
                dxgiPresentBusy = false;
                Thread w = dxgiWaitingThread;
                if (w != null) {
                    LockSupport.unpark(w);
                }
            }
        }
    }

    /**
     * Waits for any in-flight {@code DXGISwapchain3.present} on {@code marrow-dxgi-present} to
     * finish and propagates any failure HRESULT or exception identically to
     * {@code D3D12GpuSurface.present()}. Called before {@code blitFromTexture}, {@code configure},
     * {@code destroySwapchain}, {@code close}, and {@code VulkanDevice.close}.
     */
    public static void drainAsyncDxgiPresent() {
        if (!dxgiPresentBusy && !dxgiHasCompletedResult) {
            return;
        }
        synchronized (DXGI_PRESENT_LOCK) {
            if (dxgiPresentBusy) {
                RenderAccelState.asyncDxgiPresentWaits++;
                for (int i = 0; i < RenderAccelState.ASYNC_PRESENT_WAIT_SPINS && dxgiPresentBusy; i++) {
                    Thread.onSpinWait();
                }
                if (dxgiPresentBusy) {
                    boolean interrupted = false;
                    dxgiWaitingThread = Thread.currentThread();
                    try {
                        while (dxgiPresentBusy) {
                            Thread pt = dxgiPresentThread;
                            if (pt == null || !pt.isAlive()) {
                                dxgiPresentBusy = false;
                                break;
                            }
                            LockSupport.parkNanos(DXGI_PRESENT_LOCK, 100_000_000L);
                            if (Thread.interrupted()) {
                                interrupted = true;
                            }
                        }
                    } finally {
                        dxgiWaitingThread = null;
                        if (interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            }
            if (dxgiHasCompletedResult) {
                dxgiHasCompletedResult = false;
                Throwable err = dxgiCompletedThrowable;
                dxgiCompletedThrowable = null;
                int hr = dxgiCompletedHr;
                dxgiCompletedHr = 0;
                if (err != null) {
                    if (err instanceof Error e) throw e;
                    if (err instanceof RuntimeException re) throw re;
                    throw new RuntimeException("Async DXGISwapchain3.present failed", err);
                }
                if (hr < 0) {
                    DXUtils.crashIfFailure(hr);
                }
            }
        }
    }

    /** {@code HEAD} on {@code D3D12GpuSurface.destroySwapchain()} (drains DXGI and Vulkan presents). */
    public static void onDxgiDestroySwapchain() {
        drainAsyncDxgiPresent();
        drainAsyncPresent();
    }

    /**
     * {@code REDIRECT_INVOKE} on {@code DXGISwapchain3.present(int, int)} in
     * {@code D3D12GpuSurface.present()}. Strictly 1-to-1 (never drops or skips a frame).
     */
    public static int dxgiPresent(DXGISwapchain3 swapchain, int syncInterval, int flags) {
        drainAsyncDxgiPresent();
        if (!asyncDxgiPresentEnabled() || swapchain == null) {
            return swapchain.present(syncInterval, flags);
        }
        ensureDxgiPresentThread();
        synchronized (DXGI_PRESENT_LOCK) {
            dxgiReqSwapchain = swapchain;
            dxgiReqSyncInterval = syncInterval;
            dxgiReqFlags = flags;
            dxgiPresentBusy = true;
        }
        RenderAccelState.asyncDxgiPresents++;
        LockSupport.unpark(dxgiPresentThread);
        return 0;
    }

    private static void shutdownAsyncDxgiPresent() {
        drainAsyncDxgiPresent();
        Thread t;
        synchronized (DXGI_PRESENT_LOCK) {
            t = dxgiPresentThread;
            dxgiPresentStop = true;
            dxgiPresentThread = null;
        }
        if (t != null) {
            LockSupport.unpark(t);
            try {
                t.join(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // =========================================================================
    // VulkanDevice shutdown cleanup
    // =========================================================================

    private static volatile VulkanDevice activeVulkanDevice;

    /** {@code TAIL} on {@code VulkanDevice.<init>}: captures the live device for VRAM budget queries. */
    public static void onDeviceInitTail(VulkanDevice device) {
        if (device != null) {
            activeVulkanDevice = device;
        }
    }

    /** Returns the live {@link VulkanDevice}, or {@code null} when not running on Vulkan or closed. */
    public static VulkanDevice activeDevice() {
        return activeVulkanDevice;
    }

    /**
     * Queries device-local VMA heap budgets into {@code out3 = [budgetBytes, usedBytes, flags]}
     * using {@link MemoryStack} with zero heap allocation. Returns {@code false} when no Vulkan
     * device is active.
     */
    public static boolean queryMemoryInfo(long[] out3) {
        if (out3 == null || out3.length < 3) {
            return false;
        }
        out3[0] = 0L;
        out3[1] = 0L;
        out3[2] = 0L;
        VulkanDevice dev = activeVulkanDevice;
        if (dev == null) {
            return false;
        }
        long vma = dev.vma();
        VkDevice vkDev = dev.vkDevice();
        if (vma == 0L || vkDev == null) {
            return false;
        }
        VkPhysicalDevice phys = vkDev.getPhysicalDevice();
        if (phys == null) {
            return false;
        }
        long totalBudget = 0L;
        long totalUsed = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties props = VkPhysicalDeviceMemoryProperties.malloc(stack);
            VK10.vkGetPhysicalDeviceMemoryProperties(phys, props);
            int heapCount = Math.max(0, Math.min(props.memoryHeapCount(), VK10.VK_MAX_MEMORY_HEAPS));
            VmaBudget.Buffer budgets = VmaBudget.calloc(VK10.VK_MAX_MEMORY_HEAPS, stack);
            Vma.vmaGetHeapBudgets(vma, budgets);
            for (int i = 0; i < heapCount; i++) {
                if ((props.memoryHeaps(i).flags() & VK10.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) {
                    VmaBudget b = budgets.get(i);
                    long hb = b.budget();
                    long hu = b.usage();
                    if (hb > 0L) {
                        totalBudget = (Long.MAX_VALUE - totalBudget < hb) ? Long.MAX_VALUE : (totalBudget + hb);
                    }
                    if (hu > 0L) {
                        totalUsed = (Long.MAX_VALUE - totalUsed < hu) ? Long.MAX_VALUE : (totalUsed + hu);
                    }
                }
            }
        }
        int flags = 0;
        DeviceInfo info = dev.getDeviceInfo();
        if (info != null && info.underlyingExtensions() != null
            && info.underlyingExtensions().contains("VK_EXT_memory_budget")) {
            flags |= LodBridgeCodec.GPU_MEM_FLAG_OS_BUDGET;
        }
        out3[0] = totalBudget;
        out3[1] = totalUsed;
        out3[2] = flags;
        return true;
    }

    /** {@code HEAD} on {@code VulkanDevice.close()} (before {@code commandEncoder.destroy()}). */
    public static void onDeviceCloseHead(VulkanDevice device) {
        if (activeVulkanDevice == device) {
            activeVulkanDevice = null;
        }
        shutdownAsyncDxgiPresent();
        shutdownAsyncPresent();
        if (device == null) {
            return;
        }
        VkDevice vkDev = device.vkDevice();
        VulkanCommandEncoder encoder = device.createCommandEncoder();
        if (encoder != null) {
            synchronized (FB_LOCK) {
                ObjectBidirectionalIterator<Object2LongMap.Entry<FbKey>> it = FB_CACHE.object2LongEntrySet().fastIterator();
                while (it.hasNext()) {
                    final long fb = it.next().getLongValue();
                    encoder.queueForDestroy(() -> VK12.vkDestroyFramebuffer(vkDev, fb, null));
                }
                FB_CACHE.clear();
                hasCachedFbs = false;
            }
            synchronized (BV_LOCK) {
                ObjectBidirectionalIterator<Object2LongMap.Entry<BvKey>> it = BV_CACHE.object2LongEntrySet().fastIterator();
                while (it.hasNext()) {
                    final long bv = it.next().getLongValue();
                    encoder.queueForDestroy(() -> VK12.vkDestroyBufferView(vkDev, bv, null));
                }
                BV_CACHE.clear();
                hasCachedBvs = false;
            }
        }
        lastFbCached = false;
        lastBvCached = false;
        activeVkPass = null;
        openDebugGroups = 0;
        resetBarrierState();
    }

    /** {@code BEFORE_INVOKE} on {@code Vma.vmaDestroyAllocator} in {@code VulkanDevice.close()} (queue is idle). */
    public static void onDeviceBeforeDestroyAllocator(VulkanDevice device) {
        pendingTransientCmdBuf = null;
        if (device == null) {
            return;
        }
        VkDevice vkDev = device.vkDevice();
        synchronized (FB_LOCK) {
            ObjectBidirectionalIterator<Object2LongMap.Entry<FbKey>> it = FB_CACHE.object2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                VK12.vkDestroyFramebuffer(vkDev, it.next().getLongValue(), null);
            }
            FB_CACHE.clear();
            hasCachedFbs = false;
        }
        synchronized (BV_LOCK) {
            ObjectBidirectionalIterator<Object2LongMap.Entry<BvKey>> it = BV_CACHE.object2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                VK12.vkDestroyBufferView(vkDev, it.next().getLongValue(), null);
            }
            BV_CACHE.clear();
            hasCachedBvs = false;
        }
        if (fullAreaRenderPassCache != null && fullAreaCacheDevice == device) {
            fullAreaRenderPassCache.destroy();
            fullAreaRenderPassCache = null;
            fullAreaCacheDevice = null;
        }
        if (hasPersistMaps) {
            long vma = device.vma();
            synchronized (MAP_LOCK) {
                for (Long2LongMap.Entry e : PERSIST_MAPS.long2LongEntrySet()) {
                    if (e.getLongValue() != 0L) {
                        Vma.vmaUnmapMemory(vma, e.getLongKey());
                    }
                }
                PERSIST_MAPS.clear();
                hasPersistMaps = false;
            }
        }
        saveAndDestroyPipelineCache(vkDev);
        RenderAccelState.printStatsOnce();
    }
}
