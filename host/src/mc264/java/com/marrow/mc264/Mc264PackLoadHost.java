package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostCoreRuntime;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Client-thread host driver for parked {@link HostCoreRuntime#QUERY_AGENT_PACK_LOAD} ({@code 29})
 * requests ({@code load}, {@code rollback}, and {@code unload}).
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never loaded on a
 * dedicated server.
 *
 * <p>Enforces:
 * <ul>
 *   <li>Strict local-dev singleplayer gate ({@link Mc264ClientCommands#isLocalDevAllowed}) and
 *       Java-side {@link HostCoreRuntime#resolveSafeDevClot} confinement (no symlinks/junctions).</li>
 *   <li>Fail-closed {@code needs_restart: true} rejection (with {@code abort_single}) if a staged
 *       {@code MCNT} makes an incompatible edit to an existing registry entry (including
 *       {@code TBL_EFFECT} or {@code TBL_PARTICLE}), conflicts with a non-Marrow entry, or crosses
 *       a block-state palette-bit boundary in {@link Mc264RegistrySwap#appendContent}.</li>
 *   <li>Zero-copy {@code VirtualPackV2} lifetime: always calls
 *       {@link HostCoreRuntime#unmountVirtualPackSlot(int)} on {@code oldSlot} <b>before</b>
 *       {@code commit_single}, {@code rollback_single}, or {@code unload_single} can call
 *       {@code msys_mmap_close}, and re-mounts {@code oldSlot} if the native swap fails.</li>
 *   <li>Non-blocking async {@code mc.reloadResourcePacks()} and {@code srv.reloadResources(...)}
 *       (never calls {@code .join()} on the render thread), followed by
 *       {@code Commands.sendCommands} on the server thread when data or registries changed.</li>
 * </ul>
 */
public final class Mc264PackLoadHost {
    /** Maximum time to wait for async resource/data reloads before reporting completion (45 s). */
    public static final long RELOAD_TIMEOUT_NS = 45_000_000_000L;
    private static final int MAX_RESULT_RETRIES = 20;

    /** Decoded {@link HostCoreRuntime#QUERY_AGENT_PACK_LOAD} request. */
    public record PackLoadRequest(
        long reqId,
        String op,
        String absPath,
        String relPath,
        String modId,
        Integer rev,
        boolean resetState,
        String policy,
        String allowedSvcMaskHex,
        boolean hasMcnt,
        boolean hasAssets,
        boolean hasData
    ) {}

    /** Entry parsed from {@link HostCoreRuntime#QUERY_PACK_SWAP_STATUS_JSON} {@code revs[]}. */
    record RevStatus(String modId, int slot, int clotSlot, long currentRev) {}

    private static final class QueuedResult {
        final String json;
        int attempts;

        QueuedResult(String json) {
            this.json = json;
        }
    }

    private static final class InFlightReload {
        final long reqId;
        final String modId;
        final int slot;
        final int clotSlot;
        final long rev;
        final boolean keptMcnt;
        final List<String> retainedIds;
        final CompletableFuture<Void> clientFuture;
        final CompletableFuture<Void> serverFuture;
        final IntegratedServer server;
        final boolean sendCommands;
        final long startedNs;

        InFlightReload(
            long reqId,
            String modId,
            int slot,
            int clotSlot,
            long rev,
            boolean keptMcnt,
            List<String> retainedIds,
            CompletableFuture<Void> clientFuture,
            CompletableFuture<Void> serverFuture,
            IntegratedServer server,
            boolean sendCommands,
            long startedNs
        ) {
            this.reqId = reqId;
            this.modId = modId;
            this.slot = slot;
            this.clotSlot = clotSlot;
            this.rev = rev;
            this.keptMcnt = keptMcnt;
            this.retainedIds = retainedIds;
            this.clientFuture = clientFuture;
            this.serverFuture = serverFuture;
            this.server = server;
            this.sendCommands = sendCommands;
            this.startedNs = startedNs;
        }
    }

    // Accessed strictly on the Minecraft client/render thread.
    private static final int CTL_ERR_INVALID = -2;
    private static final int CTL_ERR_BAD_ARG = -1;
    private static final int RT_ERR_REENTRANT = -8;
    private static final ArrayDeque<QueuedResult> PENDING_RESULTS = new ArrayDeque<>();
    private static InFlightReload inFlight;
    private static CompletableFuture<Void> lingeringClientReload;
    private static CompletableFuture<Void> lingeringServerReload;
    private static IntegratedServer lingeringServer;
    private static volatile CompletableFuture<Void> devDataReloadInFlight;
    private static volatile IntegratedServer devDataReloadServer;
    private static boolean appendDefIdDesync;

    private Mc264PackLoadHost() {}

    /**
     * Polls and advances {@link HostCoreRuntime#QUERY_AGENT_PACK_LOAD} ({@code 29}) once per
     * client tick on the render thread. Callers gate on
     * {@link HostCoreRuntime#shouldPollClientModQueues()} for zero-tax idle runs.
     */
    public static void onClientTick(Mc264Adapter adapter, Minecraft mc) {
        if (adapter == null || mc == null || !mc.isSameThread()) {
            return;
        }
        HostCoreRuntime runtime = adapter.runtime();
        if (runtime == null || !runtime.isInitialized() || runtime.isShutdown() || runtime.isDedicatedServer()) {
            return;
        }
        if (!runtime.isAppendModeDirty()) {
            appendDefIdDesync = false;
        }
        flushPendingResults(runtime);
        long nowNs = System.nanoTime();
        if (inFlight != null) {
            if (!tryFinishInFlight(mc, runtime, nowNs)) {
                return;
            }
            flushPendingResults(runtime);
        }
        // Wait for any timed-out lingering reload or active LoadingOverlay before claiming a new swap.
        if (hasLingeringReload(mc) || Mc264ClientRegistrySwap.hasActiveLoadingOverlay(mc)) {
            return;
        }
        String rawJson = runtime.pollAgentPackLoadJson();
        if (rawJson == null) {
            return;
        }
        PackLoadRequest req = parseRequest(rawJson);
        if (req == null) {
            runtime.diagnostics().warn("PACK_LOAD_BAD_REQ", "Dropped malformed QUERY_AGENT_PACK_LOAD payload");
            return;
        }
        if (!Mc264ClientCommands.isLocalDevAllowed(mc, runtime)) {
            enqueueResult(buildResultJson(
                req.reqId(), false, 403, -1, -1, req.modId(), 0L, 0L, false, false, List.of(),
                "Live pack operations require -Dmarrow.dev=true in an unpublished local singleplayer world."
            ));
            flushPendingResults(runtime);
            return;
        }
        if (mc.level == null) {
            enqueueResult(buildResultJson(
                req.reqId(), false, 409, -1, -1, req.modId(), 0L, 0L, false, false, List.of(),
                "No active singleplayer world is loaded."
            ));
            flushPendingResults(runtime);
            return;
        }
        IntegratedServer srv = mc.getSingleplayerServer();
        if (srv == null || srv.isDedicatedServer() || srv.isPublished() || !srv.isRunning()) {
            enqueueResult(buildResultJson(
                req.reqId(), false, 403, -1, -1, req.modId(), 0L, 0L, false, false, List.of(),
                "Live pack operations require a running unpublished IntegratedServer."
            ));
            flushPendingResults(runtime);
            return;
        }
        switch (req.op()) {
            case "load" -> executeLoad(adapter, mc, srv, runtime, req, nowNs);
            case "rollback" -> executeRollback(mc, srv, runtime, req, nowNs);
            case "unload" -> executeUnload(mc, srv, runtime, req, nowNs);
            default -> enqueueResult(buildResultJson(
                req.reqId(), false, 400, -1, -1, req.modId(), 0L, 0L, false, false, List.of(),
                "Unsupported pack operation: " + req.op()
            ));
        }
        flushPendingResults(runtime);
    }

    private static void executeLoad(
        Mc264Adapter adapter,
        Minecraft mc,
        IntegratedServer srv,
        HostCoreRuntime runtime,
        PackLoadRequest req,
        long nowNs
    ) {
        int stagedSlot = -1;
        int oldSlot = -1;
        boolean oldWasMounted = false;
        boolean oldUnmounted = false;
        Path oldPath = null;
        boolean committed = false;
        boolean resultHandled = false;
        String modIdHint = req.modId();
        Mc264RegistrySwap.AppendResult appendRes = null;
        List<String> retainedIds = List.of();
        try {
            if (!runtime.isAppendModeDirty()) {
                appendDefIdDesync = false;
            }
            Path realClot = HostCoreRuntime.resolveSafeDevClot(runtime.gameDir(), req.relPath());
            if (realClot == null) {
                resultHandled = true;
                enqueueResult(buildResultJson(
                    req.reqId(), false, 403, -1, -1, req.modId(), 0L, 0L, false, false, List.of(),
                    "Refused .clot path outside .marrow/dev/ or traversing a symlink/junction."
                ));
                return;
            }
            HostCoreRuntime.ClotSlotProbe fileProbe = HostCoreRuntime.probeClotFile(realClot);
            modIdHint = !req.modId().isEmpty() ? req.modId() : fileProbe.modId();
            // Fail closed before stage_single so commit_single can never unmap an existing
            // owner.clot_slot without unmounting its VirtualPackV2 view first.
            if (modIdHint.isEmpty()) {
                resultHandled = true;
                enqueueResult(buildResultJson(
                    req.reqId(), false, 409, -1, -1, "", 0L, 0L, false, false, List.of(),
                    "Could not determine single-mod ID from .clot header; refusing live load."
                ));
                return;
            }

            // 1. Stage into a spare clot_slot (never clobbering the live slot on failure).
            JsonObject stageObj = new JsonObject();
            stageObj.addProperty("path", realClot.toString());
            stageObj.addProperty("mod_id_hint", modIdHint);
            if (req.rev() != null) {
                stageObj.addProperty("rev", req.rev());
            }
            stageObj.addProperty("policy", req.policy().isEmpty() ? "workbench" : req.policy());
            if (!req.allowedSvcMaskHex().isEmpty()) {
                stageObj.addProperty("allowed_svc_mask_hex", req.allowedSvcMaskHex());
            }
            stageObj.addProperty("reset_state", req.resetState());
            int stageRc = runtime.setControl(HostCoreRuntime.CTL_PACK_STAGE_SINGLE, stageObj.toString());
            if (stageRc < 0) {
                int status = stageRc == HostCoreRuntime.PACK_SWAP_ERR_POLICY ? 403 : 409;
                String err = readLastPackError(runtime, "stage_single failed (rc=" + stageRc + ")");
                resultHandled = true;
                enqueueResult(buildResultJson(
                    req.reqId(), false, status, -1, -1, modIdHint, 0L, 0L, false, false, List.of(), err
                ));
                return;
            }
            stagedSlot = stageRc;

            // 2. Locate any existing single-mod clot_slot being replaced (before commit unmaps it).
            oldSlot = findExistingClotSlot(runtime, modIdHint);
            if (oldSlot == stagedSlot) {
                oldSlot = -1;
            }
            Set<String> prevIds = oldSlot >= 0 ? readSlotMcntIds(runtime, oldSlot) : Set.of();

            // 3. Inspect staged MCNT: reject on prior def_id desync, malformed bytes, or incompatible edits.
            byte[] mcntRaw;
            try {
                mcntRaw = querySlotMcntStrict(runtime, stagedSlot);
            } catch (RuntimeException e) {
                int toAbort = stagedSlot;
                stagedSlot = -1;
                safeAbortStaged(runtime, toAbort);
                resultHandled = true;
                enqueueResult(buildResultJson(
                    req.reqId(), false, 409, -1, -1, modIdHint, 0L, 0L, false, false, List.of(),
                    "Failed reading staged MCNT: " + e.getMessage()
                ));
                return;
            }

            boolean hasMcnt = hasMcntPayload(mcntRaw);
            if (hasMcnt) {
                if (appendDefIdDesync) {
                    int toAbort = stagedSlot;
                    stagedSlot = -1;
                    safeAbortStaged(runtime, toAbort);
                    resultHandled = true;
                    enqueueResult(buildResultJson(
                        req.reqId(), false, 409, -1, -1, modIdHint, 0L, 0L, true, false, List.of(),
                        "A prior MCNT commit failed after appending registry IDs; restart or re-enter the world before loading more content."
                    ));
                    return;
                }
                Mc264RegistrySwap.SlotContent slotContent;
                try {
                    slotContent = Mc264RegistrySwap.parseMcnt(mcntRaw);
                } catch (RuntimeException e) {
                    int toAbort = stagedSlot;
                    stagedSlot = -1;
                    safeAbortStaged(runtime, toAbort);
                    resultHandled = true;
                    enqueueResult(buildResultJson(
                        req.reqId(), false, 409, -1, -1, modIdHint, 0L, 0L, false, false, List.of(),
                        "Malformed staged MCNT: " + e.getMessage()
                    ));
                    return;
                }
                if (!slotContent.isEmpty() || !prevIds.isEmpty()) {
                    try {
                        appendRes = Mc264ClientRegistrySwap.appendContent(
                            adapter, slotContent, prevIds, srv, srv.registryAccess()
                        );
                    } catch (RuntimeException e) {
                        int toAbort = stagedSlot;
                        stagedSlot = -1;
                        safeAbortStaged(runtime, toAbort);
                        resultHandled = true;
                        enqueueResult(buildResultJson(
                            req.reqId(), false, 409, -1, -1, modIdHint, 0L, 0L, false, false, List.of(),
                            "Registry append failed: " + e.getMessage()
                        ));
                        return;
                    }
                    if (!appendRes.ok()) {
                        int toAbort = stagedSlot;
                        stagedSlot = -1;
                        safeAbortStaged(runtime, toAbort);
                        resultHandled = true;
                        enqueueResult(buildResultJson(
                            req.reqId(), false, 409, -1, -1, modIdHint, 0L, 0L,
                            appendRes.needsRestart(), false, appendRes.retainedIds(), appendRes.reason()
                        ));
                        return;
                    }
                    retainedIds = appendRes.retainedIds();
                    if (appendRes.totalAdded() > 0) {
                        runtime.setAppendModeDirty(true);
                    }
                }
            } else if (!prevIds.isEmpty()) {
                retainedIds = List.copyOf(prevIds);
            }

            // 4. Zero-copy VirtualPackV2 lifetime: unmount oldSlot BEFORE commit_single closes its mmap.
            oldWasMounted = oldSlot >= 0 && runtime.getVirtualPack().isSlotMounted(oldSlot);
            oldPath = oldSlot >= 0 ? runtime.mountedClotPath(oldSlot) : null;
            HostCoreRuntime.ClotSlotProbe oldProbe = oldPath != null
                ? HostCoreRuntime.probeClotFile(oldPath)
                : HostCoreRuntime.ClotSlotProbe.EMPTY;
            if (oldSlot >= 0) {
                runtime.unmountVirtualPackSlot(oldSlot);
                oldUnmounted = true;
            }

            // 5. Commit staged slot (keeps r(N-1) alive and closes stagedSlot on failure).
            int committedSlot = stagedSlot;
            JsonObject commitObj = new JsonObject();
            commitObj.addProperty("staged_clot_slot", committedSlot);
            commitObj.addProperty("append_mcnt", hasMcnt);
            commitObj.addProperty("reset_state", req.resetState());
            if (req.rev() != null) {
                commitObj.addProperty("rev", req.rev());
            }
            commitObj.addProperty("rel_path", req.relPath());
            int baseSlot = runtime.setControl(HostCoreRuntime.CTL_PACK_COMMIT_SINGLE, commitObj.toString());
            if (baseSlot < 0) {
                stagedSlot = -1;
                // CTL_ERR_INVALID (and pre-dispatch ABI/reentrancy errors) return before
                // ps_take_staged_single consumes and closes the staged slot.
                if (baseSlot == CTL_ERR_INVALID || baseSlot == CTL_ERR_BAD_ARG || baseSlot == RT_ERR_REENTRANT) {
                    safeAbortStaged(runtime, committedSlot);
                }
                if (oldUnmounted && (oldWasMounted || oldPath != null)) {
                    safeRemount(runtime, oldSlot, oldPath);
                    oldUnmounted = false;
                }
                boolean needsRestart = appendRes != null && appendRes.totalAdded() > 0;
                if (needsRestart) {
                    appendDefIdDesync = true;
                }
                String err = readLastPackError(runtime, "commit_single failed (rc=" + baseSlot + ")");
                resultHandled = true;
                enqueueResult(buildResultJson(
                    req.reqId(), false, 409, -1, -1, modIdHint, 0L, 0L, needsRestart, false, retainedIds, err
                ));
                return;
            }
            committed = true;
            stagedSlot = -1;
            oldUnmounted = false;

            // 6. Mount the newly committed slot into VirtualPackV2 (zero-copy when spans are exposed).
            HostCoreRuntime.ClotSlotProbe mountedProbe = runtime.mountSingleVirtualPackSlot(committedSlot, realClot);
            if (appendRes != null && !appendRes.newParticles().isEmpty()) {
                Mc264Particles.warnMissingParticleDescriptions(runtime, appendRes.newParticles());
            }
            RevStatus revInfo = findRevByClotSlot(runtime, committedSlot, modIdHint);
            String finalModId = revInfo != null && !revInfo.modId().isEmpty() ? revInfo.modId() : modIdHint;
            long finalRev = revInfo != null ? revInfo.currentRev() : (req.rev() != null ? req.rev().longValue() : 1L);

            boolean addedAny = appendRes != null && appendRes.totalAdded() > 0;
            if (!addedAny) {
                runtime.bumpPackEpoch();
            }
            runtime.syncHooksMask();
            if (addedAny) {
                adapter.republishStaticRegistryMetadata();
            }

            boolean oldUnknown = oldWasMounted && oldPath == null;
            boolean needClientReload = mountedProbe.hasAssets() || fileProbe.hasAssets() || oldProbe.hasAssets()
                || oldUnknown || needsClientReloadForAppend(appendRes);
            boolean needServerReload = mountedProbe.hasData() || fileProbe.hasData() || oldProbe.hasData()
                || oldUnknown || addedAny;
            boolean needSendCommands = needServerReload || addedAny;

            scheduleReloadsOrFinish(
                mc, srv, req.reqId(), finalModId, baseSlot, committedSlot, finalRev, false, retainedIds,
                needClientReload, needServerReload, needSendCommands, nowNs
            );
            resultHandled = true;
        } catch (RuntimeException e) {
            boolean needsRestart = false;
            if (!committed) {
                if (stagedSlot >= 0) {
                    safeAbortStaged(runtime, stagedSlot);
                }
                if (oldUnmounted && (oldWasMounted || oldPath != null)) {
                    safeRemount(runtime, oldSlot, oldPath);
                }
                if (appendRes != null && appendRes.totalAdded() > 0) {
                    appendDefIdDesync = true;
                    needsRestart = true;
                }
            }
            runtime.diagnostics().warn("PACK_LOAD_ERROR", "Unexpected error loading " + modIdHint + ": " + e);
            if (!resultHandled) {
                enqueueResult(buildResultJson(
                    req.reqId(), false, 409, -1, -1, modIdHint, 0L, 0L, needsRestart, false, retainedIds,
                    "Pack load failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName())
                ));
            }
        }
    }

    private static void executeRollback(
        Minecraft mc,
        IntegratedServer srv,
        HostCoreRuntime runtime,
        PackLoadRequest req,
        long nowNs
    ) {
        String modId = req.modId();
        int oldSlot = -1;
        boolean oldWasMounted = false;
        boolean oldUnmounted = false;
        Path oldPath = null;
        boolean committed = false;
        boolean resultHandled = false;
        try {
            oldSlot = findExistingClotSlot(runtime, modId);
            oldWasMounted = oldSlot >= 0 && runtime.getVirtualPack().isSlotMounted(oldSlot);
            oldPath = oldSlot >= 0 ? runtime.mountedClotPath(oldSlot) : null;
            HostCoreRuntime.ClotSlotProbe oldProbe = oldPath != null
                ? HostCoreRuntime.probeClotFile(oldPath)
                : HostCoreRuntime.ClotSlotProbe.EMPTY;
            Set<String> prevIds = oldSlot >= 0 ? readSlotMcntIds(runtime, oldSlot) : Set.of();

            // Unmount oldSlot BEFORE rollback_single unmaps it via msys_mmap_close.
            if (oldSlot >= 0) {
                runtime.unmountVirtualPackSlot(oldSlot);
                oldUnmounted = true;
            }

            JsonObject obj = new JsonObject();
            obj.addProperty("mod_id", modId);
            if (req.rev() != null) {
                obj.addProperty("rev", req.rev());
            }
            obj.addProperty("reset_state", req.resetState());
            int restoredRev = runtime.setControl(HostCoreRuntime.CTL_PACK_ROLLBACK_SINGLE, obj.toString());
            if (restoredRev < 0) {
                if (oldUnmounted && (oldWasMounted || oldPath != null)) {
                    safeRemount(runtime, oldSlot, oldPath);
                    oldUnmounted = false;
                }
                int status = restoredRev == HostCoreRuntime.PACK_SWAP_ERR_NOT_FOUND ? 404 : 409;
                String err = readLastPackError(runtime, "rollback_single failed (rc=" + restoredRev + ")");
                resultHandled = true;
                enqueueResult(buildResultJson(
                    req.reqId(), false, status, -1, -1, modId, 0L, 0L, false, false, List.of(), err
                ));
                return;
            }
            committed = true;
            oldUnmounted = false;

            RevStatus revInfo = findRevByModId(runtime, modId);
            int newClotSlot = revInfo != null ? revInfo.clotSlot() : -1;
            int newModSlot = revInfo != null ? revInfo.slot() : -1;
            HostCoreRuntime.ClotSlotProbe newProbe = HostCoreRuntime.ClotSlotProbe.EMPTY;
            Set<String> newIds = Set.of();
            if (newClotSlot >= 0 && newClotSlot < HostCoreRuntime.MAX_CLOT_SLOTS) {
                newProbe = runtime.mountSingleVirtualPackSlot(newClotSlot, null);
                newIds = readSlotMcntIds(runtime, newClotSlot);
            }
            List<String> retained = diffRetained(prevIds, newIds);
            runtime.bumpPackEpoch();
            runtime.syncHooksMask();

            boolean oldUnknown = oldWasMounted && oldPath == null;
            boolean needClientReload = newProbe.hasAssets() || oldProbe.hasAssets() || oldUnknown;
            boolean needServerReload = newProbe.hasData() || oldProbe.hasData() || oldUnknown;
            scheduleReloadsOrFinish(
                mc, srv, req.reqId(), modId, newModSlot, newClotSlot, restoredRev, false, retained,
                needClientReload, needServerReload, needServerReload, nowNs
            );
            resultHandled = true;
        } catch (RuntimeException e) {
            if (!committed && oldUnmounted && (oldWasMounted || oldPath != null)) {
                safeRemount(runtime, oldSlot, oldPath);
            }
            runtime.diagnostics().warn("PACK_LOAD_ERROR", "Unexpected error rolling back " + modId + ": " + e);
            if (!resultHandled) {
                enqueueResult(buildResultJson(
                    req.reqId(), false, 409, -1, -1, modId, 0L, 0L, false, false, List.of(),
                    "Pack rollback failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName())
                ));
            }
        }
    }

    private static void executeUnload(
        Minecraft mc,
        IntegratedServer srv,
        HostCoreRuntime runtime,
        PackLoadRequest req,
        long nowNs
    ) {
        String modId = req.modId();
        int oldSlot = -1;
        boolean oldWasMounted = false;
        boolean oldUnmounted = false;
        Path oldPath = null;
        boolean committed = false;
        boolean resultHandled = false;
        try {
            oldSlot = findExistingClotSlot(runtime, modId);
            oldWasMounted = oldSlot >= 0 && runtime.getVirtualPack().isSlotMounted(oldSlot);
            oldPath = oldSlot >= 0 ? runtime.mountedClotPath(oldSlot) : null;
            HostCoreRuntime.ClotSlotProbe oldProbe = oldPath != null
                ? HostCoreRuntime.probeClotFile(oldPath)
                : HostCoreRuntime.ClotSlotProbe.EMPTY;
            Set<String> prevIds = oldSlot >= 0 ? readSlotMcntIds(runtime, oldSlot) : Set.of();
            boolean hadMcnt = !prevIds.isEmpty() || oldProbe.hasMcnt();

            // Unmount oldSlot BEFORE unload_single unmaps it via msys_mmap_close.
            if (oldSlot >= 0) {
                runtime.unmountVirtualPackSlot(oldSlot);
                oldUnmounted = true;
            }

            JsonObject obj = new JsonObject();
            obj.addProperty("mod_id", modId);
            obj.addProperty("keep_mcnt", true);
            int rc = runtime.setControl(HostCoreRuntime.CTL_PACK_UNLOAD_SINGLE, obj.toString());
            if (rc < 0) {
                if (oldUnmounted && (oldWasMounted || oldPath != null)) {
                    safeRemount(runtime, oldSlot, oldPath);
                    oldUnmounted = false;
                }
                int status = rc == HostCoreRuntime.PACK_SWAP_ERR_NOT_FOUND ? 404 : 409;
                String err = readLastPackError(runtime, "unload_single failed (rc=" + rc + ")");
                resultHandled = true;
                enqueueResult(buildResultJson(
                    req.reqId(), false, status, -1, -1, modId, 0L, 0L, false, false, List.of(), err
                ));
                return;
            }
            committed = true;
            oldUnmounted = false;

            runtime.bumpPackEpoch();
            runtime.syncHooksMask();
            List<String> retained = List.copyOf(prevIds);
            boolean oldUnknown = oldWasMounted && oldPath == null;
            boolean needClientReload = oldProbe.hasAssets() || oldUnknown;
            boolean needServerReload = oldProbe.hasData() || oldUnknown;
            scheduleReloadsOrFinish(
                mc, srv, req.reqId(), modId, -1, -1, 0L, hadMcnt, retained,
                needClientReload, needServerReload, needServerReload, nowNs
            );
            resultHandled = true;
        } catch (RuntimeException e) {
            if (!committed && oldUnmounted && (oldWasMounted || oldPath != null)) {
                safeRemount(runtime, oldSlot, oldPath);
            }
            runtime.diagnostics().warn("PACK_LOAD_ERROR", "Unexpected error unloading " + modId + ": " + e);
            if (!resultHandled) {
                enqueueResult(buildResultJson(
                    req.reqId(), false, 409, -1, -1, modId, 0L, 0L, false, false, List.of(),
                    "Pack unload failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName())
                ));
            }
        }
    }

    private static void safeAbortStaged(HostCoreRuntime runtime, int stagedSlot) {
        try {
            abortStaged(runtime, stagedSlot);
        } catch (RuntimeException e) {
            runtime.diagnostics().warn("PACK_LOAD_ABORT_FAIL", "Failed aborting staged slot " + stagedSlot + ": " + e);
        }
    }

    private static void safeRemount(HostCoreRuntime runtime, int slot, Path path) {
        try {
            runtime.mountSingleVirtualPackSlot(slot, path);
        } catch (RuntimeException e) {
            runtime.diagnostics().warn("PACK_LOAD_REMOUNT_FAIL", "Failed re-mounting clot slot " + slot + ": " + e);
        }
    }

    private static boolean isSameRunningServer(Minecraft mc, IntegratedServer srv) {
        return mc != null && srv != null && srv.isRunning() && mc.getSingleplayerServer() == srv;
    }

    private static boolean hasLingeringReload(Minecraft mc) {
        if (lingeringClientReload != null && lingeringClientReload.isDone()) {
            lingeringClientReload = null;
        }
        if (lingeringServerReload != null
            && (lingeringServerReload.isDone() || !isSameRunningServer(mc, lingeringServer))) {
            lingeringServerReload = null;
            lingeringServer = null;
        }
        CompletableFuture<Void> devFut = devDataReloadInFlight;
        if (devFut != null && (devFut.isDone() || !isSameRunningServer(mc, devDataReloadServer))) {
            devDataReloadInFlight = null;
            devDataReloadServer = null;
            devFut = null;
        }
        return lingeringClientReload != null || lingeringServerReload != null || devFut != null;
    }

    /**
     * Pure gate evaluation for live {@code POST /data/reload}. Returns {@code null} when allowed,
     * or a plain single-line denial reason (fail closed).
     */
    public static String evaluateDevDataReloadGate(
        boolean devMode,
        boolean dedicated,
        boolean gameLoadFinished,
        boolean hasLevel,
        boolean localServer,
        boolean hasSingleplayerServer,
        boolean serverPresent,
        boolean serverDedicated,
        boolean serverPublished,
        boolean serverRunning,
        boolean reloadBusy
    ) {
        if (dedicated || serverDedicated) {
            return "live data/ reload is disabled on dedicated servers; restart the server to apply";
        }
        if (!devMode) {
            return "live data/ reload requires -Dmarrow.dev=true; restart the game to apply";
        }
        if (!gameLoadFinished) {
            return "Minecraft client is not ready yet";
        }
        if (!hasLevel) {
            return "live data/ reload requires an open unpublished local singleplayer world";
        }
        if (!localServer && !hasSingleplayerServer && !serverPresent) {
            return "live data/ reload is disabled on remote servers; restart the game to apply";
        }
        if (serverPublished) {
            return "live data/ reload is disabled on LAN-published worlds; restart the game to apply";
        }
        if (!localServer || !hasSingleplayerServer || !serverPresent || !serverRunning) {
            return "live data/ reload requires a running unpublished local singleplayer world";
        }
        if (reloadBusy) {
            return "server data reloader is not ready";
        }
        return null;
    }

    /**
     * Evaluates whether live {@code POST /data/reload} may run right now on {@code mc}.
     * Returns {@code null} when allowed, or a plain single-line denial reason.
     */
    public static String checkDevDataReloadGate(Minecraft mc, HostCoreRuntime runtime) {
        if (runtime == null) {
            return "server data reloader is not ready";
        }
        if (runtime.isDedicatedServer()) {
            return "live data/ reload is disabled on dedicated servers; restart the server to apply";
        }
        if (!runtime.isDevMode()) {
            return "live data/ reload requires -Dmarrow.dev=true; restart the game to apply";
        }
        if (mc == null || !mc.isGameLoadFinished()) {
            return "Minecraft client is not ready yet";
        }
        IntegratedServer srv = mc.getSingleplayerServer();
        boolean busy;
        if (mc.isSameThread()) {
            busy = inFlight != null || hasLingeringReload(mc);
        } else {
            CompletableFuture<Void> devFut = devDataReloadInFlight;
            busy = inFlight != null || (devFut != null && !devFut.isDone());
        }
        return evaluateDevDataReloadGate(
            runtime.isDevMode(),
            runtime.isDedicatedServer(),
            true,
            mc.level != null,
            mc.isLocalServer(),
            mc.hasSingleplayerServer(),
            srv != null,
            srv != null && srv.isDedicatedServer(),
            srv != null && srv.isPublished(),
            srv != null && srv.isRunning(),
            busy
        );
    }

    /**
     * Schedules an asynchronous {@code IntegratedServer.reloadResources(...)} followed by
     * {@code Commands.sendCommands} for every online player, strictly gated on
     * {@code -Dmarrow.dev=true} in an unpublished local singleplayer world. Never blocks the
     * render thread.
     */
    public static CompletableFuture<Void> triggerDevDataReload(Minecraft mc, HostCoreRuntime runtime) {
        if (mc == null || !mc.isGameLoadFinished()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Minecraft client is not ready yet"));
        }
        CompletableFuture<Void> out = new CompletableFuture<>();
        try {
            mc.execute(() -> {
                try {
                    String denial = checkDevDataReloadGate(mc, runtime);
                    if (denial != null) {
                        out.completeExceptionally(new IllegalStateException(denial));
                        return;
                    }
                    if (!Mc264ClientCommands.isLocalDevAllowed(mc, runtime)) {
                        out.completeExceptionally(new IllegalStateException(
                            "live data/ reload requires -Dmarrow.dev=true in an unpublished local singleplayer world"
                        ));
                        return;
                    }
                    IntegratedServer srv = mc.getSingleplayerServer();
                    if (srv == null || srv.isDedicatedServer() || srv.isPublished() || !srv.isRunning()) {
                        out.completeExceptionally(new IllegalStateException(
                            "live data/ reload requires a running unpublished local singleplayer world"
                        ));
                        return;
                    }
                    CompletableFuture<Void> fut = reloadServerResourcesAsync(srv);
                    devDataReloadServer = srv;
                    devDataReloadInFlight = fut;
                    fut.whenComplete((ignored, err) -> {
                        if (devDataReloadInFlight == fut) {
                            devDataReloadInFlight = null;
                            devDataReloadServer = null;
                        }
                        if (err != null) {
                            out.completeExceptionally(err);
                        } else {
                            dispatchSendCommands(srv);
                            out.complete(null);
                        }
                    });
                } catch (Throwable t) {
                    out.completeExceptionally(t);
                }
            });
        } catch (Throwable t) {
            out.completeExceptionally(t);
        }
        return out;
    }

    static CompletableFuture<Void> reloadServerResourcesAsync(IntegratedServer srv) {
        return CompletableFuture
            .supplyAsync(() -> List.copyOf(srv.getPackRepository().getSelectedIds()), srv)
            .thenCompose(srv::reloadResources);
    }

    private static void scheduleReloadsOrFinish(
        Minecraft mc,
        IntegratedServer srv,
        long reqId,
        String modId,
        int slot,
        int clotSlot,
        long rev,
        boolean keptMcnt,
        List<String> retainedIds,
        boolean needClientReload,
        boolean needServerReload,
        boolean needSendCommands,
        long nowNs
    ) {
        CompletableFuture<Void> clientFut = null;
        CompletableFuture<Void> serverFut = null;
        if (needClientReload) {
            try {
                clientFut = mc.reloadResourcePacks();
            } catch (RuntimeException e) {
                clientFut = CompletableFuture.failedFuture(e);
            }
        }
        if (needServerReload) {
            try {
                serverFut = reloadServerResourcesAsync(srv);
            } catch (RuntimeException e) {
                serverFut = CompletableFuture.failedFuture(e);
            }
        }
        if (clientFut == null && serverFut == null) {
            if (needSendCommands) {
                dispatchSendCommands(srv);
            }
            enqueueResult(buildResultJson(
                reqId, true, 200, slot, clotSlot, modId, rev, 0L, false, keptMcnt, retainedIds, ""
            ));
            return;
        }
        inFlight = new InFlightReload(
            reqId, modId, slot, clotSlot, rev, keptMcnt, retainedIds,
            clientFut, serverFut, srv, needSendCommands, nowNs
        );
    }

    private static boolean tryFinishInFlight(Minecraft mc, HostCoreRuntime runtime, long nowNs) {
        InFlightReload cur = inFlight;
        if (cur == null) {
            return true;
        }
        boolean serverAlive = isSameRunningServer(mc, cur.server);
        boolean serverGone = cur.server != null && !serverAlive;
        boolean clientDone = cur.clientFuture == null || cur.clientFuture.isDone();
        boolean serverFutureDone = cur.serverFuture == null || cur.serverFuture.isDone();
        boolean serverDone = serverFutureDone || serverGone;
        boolean timedOut = (nowNs - cur.startedNs) >= RELOAD_TIMEOUT_NS;
        if (!timedOut && !serverGone && (!clientDone || !serverDone)) {
            return false;
        }
        inFlight = null;
        if (!clientDone) {
            lingeringClientReload = cur.clientFuture;
        }
        if (!serverFutureDone && serverAlive) {
            lingeringServerReload = cur.serverFuture;
            lingeringServer = cur.server;
        }
        if (cur.sendCommands && serverAlive) {
            if (serverFutureDone) {
                dispatchSendCommands(cur.server);
            } else {
                IntegratedServer targetSrv = cur.server;
                cur.serverFuture.whenComplete((v, t) -> dispatchSendCommands(targetSrv));
            }
        }
        String warn = "";
        if (serverGone && (!clientDone || !serverFutureDone)) {
            warn = "singleplayer server stopped before reload completed";
        } else if (timedOut && (!clientDone || !serverDone)) {
            warn = "resource reload still running after timeout";
        } else if (cur.clientFuture != null && cur.clientFuture.isCompletedExceptionally()) {
            warn = "client resource reload failed";
        } else if (cur.serverFuture != null && cur.serverFuture.isCompletedExceptionally()) {
            warn = "server data reload failed";
        }
        if (!warn.isEmpty()) {
            runtime.diagnostics().warn("PACK_LOAD_RELOAD_WARN", cur.modId + ": " + warn);
        }
        // The .clot swap itself already committed; report ok=true with any reload warning in error.
        enqueueResult(buildResultJson(
            cur.reqId, true, 200, cur.slot, cur.clotSlot, cur.modId, cur.rev, 0L,
            false, cur.keptMcnt, cur.retainedIds, warn
        ));
        return true;
    }

    private static void dispatchSendCommands(IntegratedServer srv) {
        if (srv == null || !srv.isRunning()) {
            return;
        }
        srv.execute(() -> {
            if (!srv.isRunning() || srv.getPlayerList() == null || srv.getCommands() == null) {
                return;
            }
            for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                srv.getCommands().sendCommands(sp);
            }
        });
    }

    /** Returns {@code true} when raw slot-10 bytes are non-empty and not a valid {@code MTAG} v1 table. */
    static boolean hasMcntPayload(byte[] raw) {
        return raw != null && raw.length > 0 && !HostCoreRuntime.isValidMtagV1(raw);
    }

    /**
     * Returns {@code true} when {@code appendRes} registered entries whose client-side resources
     * (models, renderers, effect sprites, sounds, or particle sprite sets) require a resource-pack
     * reload.
     */
    static boolean needsClientReloadForAppend(Mc264RegistrySwap.AppendResult appendRes) {
        return appendRes != null && (
            appendRes.addedBlocks() > 0
                || appendRes.addedItems() > 0
                || appendRes.addedEntities() > 0
                || appendRes.addedEffects() > 0
                || appendRes.addedSounds() > 0
                || appendRes.addedParticles() > 0
        );
    }

    private static byte[] querySlotMcntStrict(HostCoreRuntime runtime, int clotSlot) {
        long need = runtime.backend().query(HostCoreRuntime.QUERY_CLOT_SLOT_MCNT, clotSlot, 0L, 0L);
        if (need < 0L) {
            throw new IllegalStateException("QUERY_CLOT_SLOT_MCNT failed (rc=" + need + ")");
        }
        if (need == 0L) {
            return null;
        }
        byte[] raw = runtime.queryBytes(HostCoreRuntime.QUERY_CLOT_SLOT_MCNT, clotSlot);
        if (raw == null || raw.length == 0) {
            throw new IllegalStateException("QUERY_CLOT_SLOT_MCNT returned empty bytes for " + need + " B");
        }
        return raw;
    }

    private static Set<String> readSlotMcntIds(HostCoreRuntime runtime, int clotSlot) {
        try {
            byte[] raw = runtime.queryBytes(HostCoreRuntime.QUERY_CLOT_SLOT_MCNT, clotSlot);
            if (raw == null || raw.length == 0) {
                return Set.of();
            }
            return Mc264RegistrySwap.parseMcnt(raw).allIds();
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    private static List<String> diffRetained(Set<String> prevIds, Set<String> newIds) {
        if (prevIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String id : prevIds) {
            if (!newIds.contains(id)) {
                out.add(id);
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }

    private static void abortStaged(HostCoreRuntime runtime, int stagedSlot) {
        runtime.setControl(HostCoreRuntime.CTL_PACK_ABORT_SINGLE, Integer.toString(stagedSlot));
    }

    private static int findExistingClotSlot(HostCoreRuntime runtime, String modId) {
        if (modId == null || modId.isEmpty()) {
            return -1;
        }
        RevStatus rev = findRevByModId(runtime, modId);
        if (rev != null && rev.clotSlot() >= 0 && rev.clotSlot() < HostCoreRuntime.MAX_CLOT_SLOTS) {
            return rev.clotSlot();
        }
        return runtime.findMountedSingleModClotSlot(modId);
    }

    private static RevStatus findRevByModId(HostCoreRuntime runtime, String modId) {
        for (RevStatus r : readRevStatuses(runtime)) {
            if (modId.equals(r.modId())) {
                return r;
            }
        }
        return null;
    }

    private static RevStatus findRevByClotSlot(HostCoreRuntime runtime, int clotSlot, String fallbackModId) {
        RevStatus byMod = null;
        for (RevStatus r : readRevStatuses(runtime)) {
            if (r.clotSlot() == clotSlot) {
                return r;
            }
            if (!fallbackModId.isEmpty() && fallbackModId.equals(r.modId())) {
                byMod = r;
            }
        }
        return byMod;
    }

    private static List<RevStatus> readRevStatuses(HostCoreRuntime runtime) {
        JsonObject obj = queryPackSwapStatus(runtime);
        if (obj == null || !obj.has("revs") || !obj.get("revs").isJsonArray()) {
            return List.of();
        }
        List<RevStatus> out = new ArrayList<>();
        for (JsonElement el : obj.getAsJsonArray("revs")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject r = el.getAsJsonObject();
            String id = optStr(r, "mod_id", "");
            int slot = (int) optLong(r, "slot", -1L);
            int clotSlot = (int) optLong(r, "clot_slot", -1L);
            long curRev = optLong(r, "current_rev", 0L);
            out.add(new RevStatus(id, slot, clotSlot, curRev));
        }
        return out;
    }

    private static String readLastPackError(HostCoreRuntime runtime, String fallback) {
        JsonObject obj = queryPackSwapStatus(runtime);
        String err = obj != null ? optStr(obj, "last_error", "") : "";
        return err.isEmpty() ? fallback : err;
    }

    private static JsonObject queryPackSwapStatus(HostCoreRuntime runtime) {
        byte[] raw = runtime.queryBytes(HostCoreRuntime.QUERY_PACK_SWAP_STATUS_JSON, 0L);
        if (raw == null || raw.length == 0) {
            return null;
        }
        try {
            JsonElement el = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Parses a {@link HostCoreRuntime#QUERY_AGENT_PACK_LOAD} JSON string, or returns {@code null}. */
    public static PackLoadRequest parseRequest(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) {
                return null;
            }
            JsonObject o = el.getAsJsonObject();
            long reqId = optLong(o, "req_id", 0L);
            String op = optStr(o, "op", "");
            if (reqId <= 0L || op.isEmpty()) {
                return null;
            }
            Integer rev = null;
            if (o.has("rev") && !o.get("rev").isJsonNull()) {
                long rv = o.get("rev").getAsLong();
                if (rv < 1L || rv > Integer.MAX_VALUE) {
                    return null;
                }
                rev = (int) rv;
            }
            return new PackLoadRequest(
                reqId,
                op,
                optStr(o, "abs_path", ""),
                optStr(o, "rel_path", ""),
                optStr(o, "mod_id", ""),
                rev,
                optBool(o, "reset_state", false),
                optStr(o, "policy", "workbench"),
                optStr(o, "allowed_svc_mask_hex", ""),
                optBool(o, "has_mcnt", false),
                optBool(o, "has_assets", false),
                optBool(o, "has_data", false)
            );
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Builds the {@code marrow.ctl.pack.agent_result} JSON payload. */
    public static String buildResultJson(
        long reqId,
        boolean ok,
        int statusCode,
        int slot,
        int clotSlot,
        String modId,
        long rev,
        long stateBytes,
        boolean needsRestart,
        boolean keptMcnt,
        List<String> retainedIds,
        String error
    ) {
        JsonObject o = new JsonObject();
        o.addProperty("req_id", reqId);
        o.addProperty("ok", ok);
        o.addProperty("status_code", statusCode);
        o.addProperty("slot", slot);
        o.addProperty("clot_slot", clotSlot);
        o.addProperty("mod_id", modId == null ? "" : modId);
        o.addProperty("rev", rev);
        o.addProperty("state_bytes", stateBytes);
        o.addProperty("needs_restart", needsRestart);
        o.addProperty("kept_mcnt", keptMcnt);
        JsonArray arr = new JsonArray();
        if (retainedIds != null) {
            for (String id : retainedIds) {
                if (id != null) {
                    arr.add(id);
                }
            }
        }
        o.add("retained_ids", arr);
        o.addProperty("error", error == null ? "" : error);
        return o.toString();
    }

    private static void enqueueResult(String json) {
        PENDING_RESULTS.addLast(new QueuedResult(json));
    }

    private static void flushPendingResults(HostCoreRuntime runtime) {
        while (!PENDING_RESULTS.isEmpty() && !runtime.isShutdown() && runtime.backend().isBound()) {
            QueuedResult head = PENDING_RESULTS.peekFirst();
            int rc = runtime.reportAgentPackLoadResult(head.json);
            if (rc == 0) {
                PENDING_RESULTS.removeFirst();
            } else if (++head.attempts >= MAX_RESULT_RETRIES) {
                PENDING_RESULTS.removeFirst();
                runtime.diagnostics().warn("PACK_LOAD_REPLY_DROP", "Dropped pack load result after rc=" + rc);
            } else {
                break;
            }
        }
    }

    private static String optStr(JsonObject o, String k, String fb) {
        if (!o.has(k) || o.get(k).isJsonNull()) {
            return fb;
        }
        return o.get(k).getAsString();
    }

    private static long optLong(JsonObject o, String k, long fb) {
        if (!o.has(k) || o.get(k).isJsonNull()) {
            return fb;
        }
        return o.get(k).getAsLong();
    }

    private static boolean optBool(JsonObject o, String k, boolean fb) {
        if (!o.has(k) || o.get(k).isJsonNull()) {
            return fb;
        }
        return o.get(k).getAsBoolean();
    }
}