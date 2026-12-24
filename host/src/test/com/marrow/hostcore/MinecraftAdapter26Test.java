package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.ClassFilePatcherV2.Point;
import com.marrow.hostcore.Mc26PatchPlan.Domain;
import com.marrow.hostcore.Mc26PatchPlan.HookSpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Pure Java 8 standalone test suite for {@link Mc26PatchPlan} and {@link MinecraftAdapter26}.
 *
 * <p>Validates:
 * <ul>
 *   <li>Every hook specification in {@link Mc26PatchPlan} and its matching {@code public static}
 *       trampoline on {@link MinecraftAdapter26}.</li>
 *   <li>Every hook target and callsite against the real vanilla {@code minecraft-26.1.2-client.jar}
 *       when discoverable via {@code MARROW_PRISM_DIR}, {@code APPDATA}, or {@code HOME} (skipping
 *       cleanly when absent), plus {@code ClassFilePatcherV2} patching and reflective JDK 24+
 *       {@code java.lang.classfile.ClassFile#verify} across every patched real class.</li>
 *   <li>End-to-end runtime adapter behavior (textures, matrices, FOV, camera override, HUD cache,
 *       input events, dynamicfps, multi-player {@link PlayerInvSync}, {@link WorldEventGate}, and
 *       v2 server/client commands) using real {@link SymbolTable}-bound {@link MethodHandle}s against
 *       compiled synthetic 26.1.2 vanilla stubs.</li>
 * </ul>
 */
public final class MinecraftAdapter26Test {
    private static int passed;
    private static int failed;
    private static int realClassesVerified;
    private static int realHooksChecked;

    private MinecraftAdapter26Test() {}

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors("synthetic bridge26 failure", "synthetic vm failure", "further hook errors suppressed",
            "MC_FONT_MISSING: ", "CLOT_MOUNT_FAIL: Failed to mount clot slot 0: ",
            "Duplicate block registry name 'm26a:one'", "unreadable 26 patch",
            "AD26 rejecting item write: failed applying cached component patch for metaId=0x1",
            "AD26 rejecting item write: unresolved metaId=0x1", "HWA_META_NO_HOST_PATCH: Rejecting drop with metaId=0x1");
        Path tmp = Files.createTempDirectory("marrow-ad26-test-");
        try {
            testPatchPlanInvariants();
            testBootstrapBridge26LinkageAndDelegation();
            testMathHelpers();
            testLifecycleAndMissingHandlesDiagnostics(tmp);
            testPackRepositoryWrapExecution();
            testRealMinecraft26Jar();
            testEndToEndWithStubClasses(tmp);
            testRegistryRowRetryAndVirtualPackResources(tmp);
            testShadowPassDisconnectAndCreativeTabSync(tmp);
            testWorldActionsDirtyGateAndHideGui(tmp);
            testRenderLayersAndJeiTransfer(tmp);
            testCloudsRetargetF1DropsAndHeldItem(tmp);
            testJeiDefaultsUninstallAndSenderDeferral(tmp);
            testMouseButtonsCommandExecAndCleanup(tmp);
            testDefaultsKnownPackCommandExecAndEffectSync(tmp);
            testFogSkyEffectsAndBlockInteractDefId(tmp);
            testCommandVetoCombatUseOnAndCreative(tmp);
            testHeldMetaAndCommittedBreak26(tmp);
            testShadowGuardEntityChunkKeybindAndNetBridge26(tmp);
            testPortBusSerializerStopClearAndBroadcastDedup26(tmp);
            testOpaquePortBusRebuildAndResolverEpoch26(tmp);
            testDropSuppressionNetS2cAndBeforeWorldLoad26(tmp);
            testScreenClosePauseBlockColorsAndPatchCache26(tmp);
            testPlacementFaceHudDeferAndInput26(tmp);
            testTerrainMdiAndScreenFlags26(tmp);
        } finally {
            HostSuite.deleteTree(tmp);
            MinecraftAdapter26 cur = MinecraftAdapter26.active();
            if (cur != null) {
                cur.uninstall();
            }
            MarrowBridge.setBridge26(null);
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.fogOverrideRgba = 0;
        }
        System.out.println("[MinecraftAdapter26Test] passed=" + passed + " failed=" + failed
            + " realHooksChecked=" + realHooksChecked + " realClassesVerified=" + realClassesVerified);
        if (failed != 0) {
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // 1. Declarative Mc26PatchPlan invariants
    // -------------------------------------------------------------------------

    private static void testPatchPlanInvariants() throws Exception {
        List<HookSpec> specs = Mc26PatchPlan.allSpecs();
        check(specs.size() >= 45, "plan has complete hook set (" + specs.size() + ")");
        Set<String> ids = new HashSet<String>();
        Set<String> expectedOwners = new HashSet<String>(Arrays.asList(
            Mc26PatchPlan.CLS_MINECRAFT,
            Mc26PatchPlan.CLS_LEVEL_RENDERER,
            Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER,
            Mc26PatchPlan.CLS_GAME_RENDERER,
            Mc26PatchPlan.CLS_CAMERA,
            Mc26PatchPlan.CLS_GUI,
            Mc26PatchPlan.CLS_KEYBOARD_HANDLER,
            Mc26PatchPlan.CLS_MOUSE_HANDLER,
            Mc26PatchPlan.CLS_WINDOW,
            Mc26PatchPlan.CLS_MINECRAFT_SERVER,
            Mc26PatchPlan.CLS_SERVER_LEVEL,
            Mc26PatchPlan.CLS_LEVEL,
            Mc26PatchPlan.CLS_PLAYER_LIST,
            Mc26PatchPlan.CLS_SERVER_GAME_PACKET_LISTENER,
            Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE,
            Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES,
            Mc26PatchPlan.CLS_MODEL_MANAGER,
            Mc26PatchPlan.CLS_FOG_RENDERER,
            Mc26PatchPlan.CLS_SKY_RENDERER,
            Mc26PatchPlan.CLS_CLOUD_RENDERER,
            Mc26PatchPlan.CLS_PACK_REPOSITORY,
            Mc26PatchPlan.CLS_COMMANDS,
            Mc26PatchPlan.CLS_DEFAULT_TOOLTIP_POSITIONER,
            Mc26PatchPlan.CLS_MENU_TOOLTIP_POSITIONER
        ));
        check(Mc26PatchPlan.targetClasses().containsAll(expectedOwners), "all expected vanilla 26.1.2 owners present");
        checkEq(54, specs.size(), "Mc26PatchPlan ALL_SPECS count stays 54");
        check(Mc26PatchPlan.targetClasses().contains(Mc26PatchPlan.CLS_CUSTOM_PACKET_PAYLOAD),
            "26.1.2 targets CustomPacketPayload");
        check(Mc26PatchPlan.targetClasses().contains(Mc26PatchPlan.CLS_CLIENT_COMMON_PACKET_LISTENER),
            "26.1.2 targets ClientCommonPacketListenerImpl");
        check(Mc26PatchPlan.targetClasses().contains(Mc26PatchPlan.CLS_CLIENT_LEVEL),
            "26.1.2 targets ClientLevel");
        check(!Mc26PatchPlan.targetClasses(true).contains(Mc26PatchPlan.CLS_CLIENT_LEVEL),
            "26.1.2 server plan excludes ClientLevel");
        checkEq(2, Mc26PatchPlan.clientChunkHooks().size(),
            "Mc26PatchPlan declares 2 client-only ClientLevel chunk hooks");
        checkEq(2, Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_CLIENT_LEVEL, false, false, false).size(),
            "ClientLevel has 2 client chunk hooks");
        check(Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_CLIENT_LEVEL, true, false, false).isEmpty(),
            "ClientLevel has 0 dedicated-server hooks");
        check(Mc26PatchPlan.targetClasses().contains(Mc26PatchPlan.CLS_BLOCK),
            "26.1.2 targets Block");

        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        ClassLoader cl = MinecraftAdapter26.class.getClassLoader();
        for (HookSpec s : specs) {
            check(ids.add(s.id()), "unique hook id: " + s.id());
            MethodHook h = s.hook();
            check(Mc26PatchPlan.ADAPTER_OWNER.equals(h.targetOwner), s.id() + " targets MinecraftAdapter26");
            MethodType mt = MethodType.fromMethodDescriptorString(h.targetDesc, cl);
            MethodHandle mh = null;
            try {
                mh = pub.findStatic(MinecraftAdapter26.class, h.targetName, mt);
            } catch (NoSuchMethodException | IllegalAccessException e) {
                fail("missing trampoline " + h.targetName + h.targetDesc + " for " + s.id() + ": " + e);
            }
            check(mh != null, "trampoline resolves: " + s.id());
            // Confirm trampoline only uses java.lang.Object and primitives (zero MC compile-time coupling).
            check(isObjectOrPrimitive(mt.returnType()), s.id() + " return type decoupled");
            for (int i = 0; i < mt.parameterCount(); i++) {
                check(isObjectOrPrimitive(mt.parameterType(i)), s.id() + " param " + i + " decoupled");
            }
        }

        // Dedicated server domain filter excludes client-only classes and retains server/shared classes.
        Set<String> serverTargets = Mc26PatchPlan.targetClasses(true);
        check(!serverTargets.contains(Mc26PatchPlan.CLS_MINECRAFT), "server plan excludes Minecraft");
        check(!serverTargets.contains(Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER), "server plan excludes ChunkSectionsToRender");
        check(!serverTargets.contains(Mc26PatchPlan.CLS_SKY_RENDERER), "server plan excludes SkyRenderer");
        check(!serverTargets.contains(Mc26PatchPlan.CLS_CLOUD_RENDERER), "server plan excludes CloudRenderer");
        check(!serverTargets.contains(Mc26PatchPlan.CLS_DEFAULT_TOOLTIP_POSITIONER),
            "server plan excludes DefaultTooltipPositioner");
        check(!serverTargets.contains(Mc26PatchPlan.CLS_MENU_TOOLTIP_POSITIONER),
            "server plan excludes MenuTooltipPositioner");
        check(!serverTargets.contains(Mc26PatchPlan.CLS_CLIENT_COMMON_PACKET_LISTENER),
            "server plan excludes ClientCommonPacketListenerImpl");
        check(serverTargets.contains(Mc26PatchPlan.CLS_CUSTOM_PACKET_PAYLOAD),
            "server plan includes CustomPacketPayload");
        check(serverTargets.contains(Mc26PatchPlan.CLS_BLOCK),
            "server plan includes Block");
        checkEq(2, Mc26PatchPlan.tooltipHooks().size(), "Mc26PatchPlan declares 2 client-only tooltip clamp hooks");
        for (MethodHook th : Mc26PatchPlan.tooltipHooks()) {
            check(Mc26PatchPlan.isTooltipHook(th)
                && "positionTooltip".equals(th.methodName)
                && Mc26PatchPlan.DESC_POSITION_TOOLTIP.equals(th.methodDesc),
                "tooltip hook targets positionTooltip -> clampTooltipScreenWidth");
        }
        checkEq(1, Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_DEFAULT_TOOLTIP_POSITIONER, false, false, false).size(),
            "DefaultTooltipPositioner has 1 client tooltip hook");
        checkEq(1, Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_MENU_TOOLTIP_POSITIONER, false, false, false).size(),
            "MenuTooltipPositioner has 1 client tooltip hook");
        check(Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_DEFAULT_TOOLTIP_POSITIONER, true, false, false).isEmpty(),
            "DefaultTooltipPositioner has 0 dedicated-server hooks");
        check(Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_MENU_TOOLTIP_POSITIONER, true, false, false).isEmpty(),
            "MenuTooltipPositioner has 0 dedicated-server hooks");

        // normalizeStateBits preserves all 9 builtin state bits, clears STATE_FACING under STATE_FACING_6, and strips unknown bits.
        Method normSb26 = MinecraftAdapter26.class.getDeclaredMethod("normalizeStateBits", int.class);
        normSb26.setAccessible(true);
        int allNoFacing4 = ProxyBlockFactory.STATE_LIT
            | ProxyBlockFactory.STATE_TIER
            | ProxyBlockFactory.STATE_AXIS
            | ProxyBlockFactory.STATE_OPEN
            | ProxyBlockFactory.STATE_POWERED
            | ProxyBlockFactory.STATE_WATERLOGGED
            | ProxyBlockFactory.STATE_ACTIVE
            | ProxyBlockFactory.STATE_FACING_6;
        checkEq(allNoFacing4,
            ((Integer) normSb26.invoke(null, Integer.valueOf(allNoFacing4 | ProxyBlockFactory.STATE_FACING | 0xFFFFFE00))).intValue(),
            "26 normalizeStateBits preserves STATE_TIER/AXIS/OPEN/ACTIVE, drops STATE_FACING with STATE_FACING_6, strips high bits");
        int extraOnly = ProxyBlockFactory.STATE_AXIS | ProxyBlockFactory.STATE_OPEN
            | ProxyBlockFactory.STATE_ACTIVE | ProxyBlockFactory.STATE_TIER | ProxyBlockFactory.STATE_FACING;
        checkEq(extraOnly,
            ((Integer) normSb26.invoke(null, Integer.valueOf(extraOnly))).intValue(),
            "26 normalizeStateBits retains STATE_FACING when STATE_FACING_6 is clear");
        checkEq(7, Mc26PatchPlan.gbufferHooks().size(), "Mc26PatchPlan declares 7 client-only gbuffer hooks (incl. cloud veto)");
        List<MethodHook> cloudHooks = Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_CLOUD_RENDERER, false, false, false);
        checkEq(3, cloudHooks.size(), "CloudRenderer has HEAD_VETO + 2 gbuffer hooks");
        check(cloudHooks.get(0).point == Point.HEAD_VETO
            && "shouldSkipVanillaClouds".equals(cloudHooks.get(0).targetName)
            && cloudHooks.get(1).point == Point.HEAD
            && cloudHooks.get(2).point == Point.TAIL,
            "CloudRenderer shouldSkipVanillaClouds HEAD_VETO ordered before gbuffer HEAD/TAIL");
        List<MethodHook> csrHooks = Mc26PatchPlan.hooksFor(Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER, false, false, false);
        checkEq(3, csrHooks.size(), "ChunkSectionsToRender has HEAD_VETO + 2 gbuffer hooks");
        check(csrHooks.get(0).point == Point.HEAD_VETO
            && csrHooks.get(1).point == Point.HEAD && Mc26PatchPlan.isGbufferHook(csrHooks.get(1))
            && csrHooks.get(2).point == Point.TAIL && Mc26PatchPlan.isGbufferHook(csrHooks.get(2)),
            "ChunkSectionsToRender gbuffer HEAD/TAIL follow HEAD_VETO");
        check(serverTargets.contains(Mc26PatchPlan.CLS_MINECRAFT_SERVER), "server plan includes MinecraftServer");
        check(serverTargets.contains(Mc26PatchPlan.CLS_SERVER_LEVEL), "server plan includes ServerLevel");
        check(serverTargets.contains(Mc26PatchPlan.CLS_LEVEL), "server plan includes Level");
        check(serverTargets.contains(Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES), "server plan includes BuiltInRegistries");
        check(serverTargets.contains(Mc26PatchPlan.CLS_PACK_REPOSITORY), "server plan includes PackRepository");
        check(serverTargets.contains(Mc26PatchPlan.CLS_COMMANDS), "server plan includes Commands");
        MethodHook cmdHook = Mc26PatchPlan.commandsHook();
        check(cmdHook.point == Point.HEAD
            && "performPrefixedCommand".equals(cmdHook.methodName)
            && Mc26PatchPlan.DESC_PERFORM_PREFIXED_COMMAND.equals(cmdHook.methodDesc)
            && Mc26PatchPlan.BRIDGE_OWNER.equals(cmdHook.targetOwner)
            && "onCommandExec".equals(cmdHook.targetName)
            && "(Ljava/lang/Object;Ljava/lang/String;I)V".equals(cmdHook.targetDesc),
            "commandsHook targets MarrowBridge.onCommandExec(Object, String, int)");
        check(Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_MINECRAFT), "isTargetClass client");
        check(!Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_MINECRAFT, true), "isTargetClass server false for Minecraft");
        check(!Mc26PatchPlan.isTargetClass(null), "isTargetClass null false");
        check(Mc26PatchPlan.patchClass("com/example/NotTargeted", new byte[16]) == null, "patchClass untouched -> null");
        check(Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_MINECRAFT, null) == null, "patchClass null bytes -> null");

        // Verify critical hook point placements.
        HookSpec terrain = findSpec("chunkSections.renderGroup");
        check(terrain != null && terrain.hook().point == Point.HEAD_VETO, "ChunkSectionsToRender.renderGroup is HEAD_VETO");
        HookSpec bootstrap = findSpec("registries.bootStrap");
        check(bootstrap != null && bootstrap.hook().point == Point.BEFORE_INVOKE
            && "freeze".equals(bootstrap.hook().matchName), "BuiltInRegistries.bootStrap hooks before freeze()");
        HookSpec redirectUse = findSpec("net.redirectUseItemOn");
        check(redirectUse != null && redirectUse.hook().point == Point.REDIRECT_INVOKE
            && "useItemOn".equals(redirectUse.hook().matchName), "handleUseItemOn redirects useItemOn");
        HookSpec fovRedir = findSpec("camera.setupPerspective");
        check(fovRedir != null && fovRedir.hook().point == Point.REDIRECT_INVOKE
            && Mc26PatchPlan.CLS_PROJECTION.equals(fovRedir.hook().matchOwner), "Camera redirects Projection.setupPerspective");

        // Ensure every hook referencing a spec is also present in specsFor(owner).
        for (HookSpec s : specs) {
            check(Mc26PatchPlan.specsFor(s.owner()).contains(s), "specsFor contains " + s.id());
            check(s.appliesTo(false), s.id() + " applies in client mode");
            if (s.domain() == Domain.CLIENT) {
                check(!s.appliesTo(true), s.id() + " excluded in dedicated server mode");
            }
        }
    }

    private static HookSpec findSpec(String id) {
        for (HookSpec s : Mc26PatchPlan.allSpecs()) {
            if (id.equals(s.id())) {
                return s;
            }
        }
        return null;
    }

    private static boolean isObjectOrPrimitive(Class<?> c) {
        return c.isPrimitive() || c == Object.class;
    }

    // -------------------------------------------------------------------------
    // 1b. Bootstrap MarrowBridge.Bridge26 linkage, delegation & isolation
    // -------------------------------------------------------------------------

    private static void testBootstrapBridge26LinkageAndDelegation() throws Exception {
        List<HookSpec> adapterSpecs = Mc26PatchPlan.allSpecs();
        List<HookSpec> adapterSpecsExplicit = Mc26PatchPlan.allSpecs(false);
        List<HookSpec> bridgeSpecs = Mc26PatchPlan.allSpecs(true);
        checkEq(54, adapterSpecs.size(), "Mc26PatchPlan declares all 54 trampoline specs");
        checkEq(adapterSpecs.size(), adapterSpecsExplicit.size(), "allSpecs(false) matches allSpecs()");
        checkEq(adapterSpecs.size(), bridgeSpecs.size(), "allSpecs(true) matches allSpecs() size");

        // Index all public static methods on MarrowBridge by exact name + JVM descriptor.
        Map<String, Method> bridgeStaticBySig = new HashMap<String, Method>();
        Method[] declaredBridge = MarrowBridge.class.getDeclaredMethods();
        for (int i = 0; i < declaredBridge.length; i++) {
            Method m = declaredBridge[i];
            int mod = m.getModifiers();
            if (Modifier.isPublic(mod) && Modifier.isStatic(mod) && !m.isSynthetic()) {
                bridgeStaticBySig.put(m.getName() + jvmMethodDescriptor(m), m);
            }
        }

        // Index all public instance methods on MarrowBridge.Bridge26 by exact name + JVM descriptor.
        Map<String, Method> ifaceBySig = new HashMap<String, Method>();
        Method[] declaredIface = MarrowBridge.Bridge26.class.getDeclaredMethods();
        for (int i = 0; i < declaredIface.length; i++) {
            Method m = declaredIface[i];
            int mod = m.getModifiers();
            if (Modifier.isPublic(mod) && !Modifier.isStatic(mod) && !m.isSynthetic()) {
                String sig = m.getName() + jvmMethodDescriptor(m);
                check(m.isDefault(), "Bridge26." + sig + " has a default implementation");
                ifaceBySig.put(sig, m);
            }
        }

        // Confirm 100% reflection linkage and 1-to-1 bijection across plan, MarrowBridge, and Bridge26.
        Set<String> planSigs = new HashSet<String>();
        for (int i = 0; i < adapterSpecs.size(); i++) {
            HookSpec as = adapterSpecs.get(i);
            HookSpec bs = bridgeSpecs.get(i);
            MethodHook ah = as.hook();
            MethodHook bh = bs.hook();
            check(Mc26PatchPlan.ADAPTER_OWNER.equals(adapterSpecsExplicit.get(i).hook().targetOwner),
                "allSpecs(false) targets ADAPTER_OWNER: " + as.id());
            check(Mc26PatchPlan.BRIDGE_OWNER.equals(bh.targetOwner),
                "allSpecs(true) targets BRIDGE_OWNER: " + bs.id());
            check(as.id().equals(bs.id()) && as.owner().equals(bs.owner()) && as.domain() == bs.domain()
                && as.note().equals(bs.note()), "bridge HookSpec preserves metadata: " + as.id());
            check(sameHookExceptOwner(ah, bh), "bridge MethodHook preserves fields: " + as.id());

            String sig = ah.targetName + ah.targetDesc;
            check(planSigs.add(sig), "unique 26 trampoline signature: " + sig);

            Method bm = bridgeStaticBySig.get(sig);
            check(bm != null, "MarrowBridge exposes public static " + sig + " for " + as.id());
            if (bm != null) {
                check(isObjectOrPrimitive(bm.getReturnType()), "MarrowBridge." + sig + " return decoupled");
                Class<?>[] pt = bm.getParameterTypes();
                for (int p = 0; p < pt.length; p++) {
                    check(isObjectOrPrimitive(pt[p]), "MarrowBridge." + sig + " param " + p + " decoupled");
                }
            }
            check(ifaceBySig.containsKey(sig), "Bridge26 declares matching method " + sig);
        }
        checkEq(planSigs.size(), ifaceBySig.size(), "Bridge26 has no extra methods beyond Mc26PatchPlan");

        // Confirm headlessWindowHook() stays targeted at GLFW in both modes across all (dedicated, headless).
        MethodHook headless = Mc26PatchPlan.headlessWindowHook();
        check(Mc26PatchPlan.GLFW_CLASS.equals(headless.targetOwner)
            && "glfwWindowHint".equals(headless.targetName)
            && "(II)V".equals(headless.targetDesc),
            "headlessWindowHook targets GLFW.glfwWindowHint(II)V");

        boolean[] flags = new boolean[] { false, true };
        for (int di = 0; di < flags.length; di++) {
            for (int hi = 0; hi < flags.length; hi++) {
                boolean dedicated = flags[di];
                boolean headlessMode = flags[hi];
                for (String owner : Mc26PatchPlan.targetClasses()) {
                    List<MethodHook> defList = Mc26PatchPlan.hooksFor(owner, dedicated, headlessMode);
                    List<MethodHook> directList = Mc26PatchPlan.hooksFor(owner, dedicated, headlessMode, false);
                    List<MethodHook> bridgeList = Mc26PatchPlan.hooksFor(owner, dedicated, headlessMode, true);
                    checkEq(defList.size(), directList.size(),
                        "hooksFor default matches false for " + owner + " d=" + dedicated + " h=" + headlessMode);
                    checkEq(directList.size(), bridgeList.size(),
                        "hooksFor bridge matches direct size for " + owner + " d=" + dedicated + " h=" + headlessMode);
                    for (int k = 0; k < directList.size(); k++) {
                        MethodHook dh = directList.get(k);
                        MethodHook bh = bridgeList.get(k);
                        check(sameHookExceptOwner(dh, bh),
                            "hooksFor bridge preserves hook " + owner + "[" + k + "]");
                        if (Mc26PatchPlan.GLFW_CLASS.equals(dh.targetOwner)) {
                            check(Mc26PatchPlan.GLFW_CLASS.equals(bh.targetOwner),
                                "GLFW headlessWindowHook preserved in bridge mode");
                        } else if (Mc26PatchPlan.CLS_PACK_REPOSITORY.equals(owner)
                            || Mc26PatchPlan.CLS_COMMANDS.equals(owner)) {
                            check(Mc26PatchPlan.BRIDGE_OWNER.equals(dh.targetOwner)
                                && Mc26PatchPlan.BRIDGE_OWNER.equals(bh.targetOwner),
                                owner + " hook targets bootstrap MarrowBridge in both modes");
                        } else if (Mc26PatchPlan.isGbufferHook(dh)) {
                            check(Mc26PatchPlan.isGbufferHook(bh),
                                "G-buffer hook targets bootstrap MarrowBridge in both modes: " + dh.targetName);
                        } else if (Mc26PatchPlan.isTooltipHook(dh)) {
                            check(Mc26PatchPlan.isTooltipHook(bh),
                                "Tooltip hook targets bootstrap MarrowBridge in both modes: " + dh.targetName);
                        } else if (Mc26PatchPlan.isCombatOrCommandHook(dh)) {
                            check(Mc26PatchPlan.isCombatOrCommandHook(bh),
                                "Combat/command hook targets bootstrap MarrowBridge in both modes: " + dh.targetName);
                        } else if (Mc26PatchPlan.isRuntimeBootstrapHook(dh)) {
                            check(Mc26PatchPlan.isRuntimeBootstrapHook(bh),
                                "Runtime bootstrap hook targets MarrowBridge in both modes: " + dh.targetName);
                        } else {
                            check(Mc26PatchPlan.ADAPTER_OWNER.equals(dh.targetOwner),
                                "direct hook targets ADAPTER_OWNER: " + dh.targetName);
                            check(Mc26PatchPlan.BRIDGE_OWNER.equals(bh.targetOwner),
                                "bridge hook targets BRIDGE_OWNER: " + bh.targetName);
                        }
                    }
                }
            }
        }
        check(Mc26PatchPlan.hooksFor(null, false, false, true).isEmpty(), "hooksFor(null, ..., true) empty");
        check(Mc26PatchPlan.patchClass("com/example/NotTargeted", new byte[16], false, false, true) == null,
            "patchClass(untargeted, ..., true) -> null");
        check(Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_MINECRAFT, null, false, false, true) == null,
            "patchClass(null bytes, ..., true) -> null");

        // Cache key isolation across all 8 (dedicated, headless, useBootstrapBridge) combinations.
        Set<String> keys = new HashSet<String>();
        for (int di = 0; di < flags.length; di++) {
            for (int hi = 0; hi < flags.length; hi++) {
                boolean dedicated = flags[di];
                boolean headlessMode = flags[hi];
                String k3 = Mc26PatchPlan.cacheKey("X", dedicated, headlessMode);
                String k4False = Mc26PatchPlan.cacheKey("X", dedicated, headlessMode, false);
                String k4True = Mc26PatchPlan.cacheKey("X", dedicated, headlessMode, true);
                check(k3.equals(k4False), "cacheKey 3-arg equals 4-arg(false)");
                check(keys.add(k4False), "distinct cacheKey false d=" + dedicated + " h=" + headlessMode);
                check(keys.add(k4True), "distinct cacheKey true d=" + dedicated + " h=" + headlessMode);
                check(!Mc26PatchPlan.cacheKey("b=1|X", dedicated, headlessMode, false).equals(k4True),
                    "cacheKey resists pipe prefix collision");
                check(!Mc26PatchPlan.cacheKey("X|b=1", dedicated, headlessMode, false).equals(k4True),
                    "cacheKey resists pipe suffix collision");
            }
        }

        // Exercise null, default no-op, forwarding, RuntimeException, and VirtualMachineError on ALL 54 delegates.
        MarrowBridge.Bridge26 prevBridge = MarrowBridge.bridge26;
        MarrowBridge.ErrorSink prevSink = MarrowBridge.errorSink;
        final List<String> recordedErrors = new ArrayList<String>();
        final List<Throwable> recordedThrowables = new ArrayList<Throwable>();
        MarrowBridge.ErrorSink sink = new MarrowBridge.ErrorSink() {
            @Override
            public void onHookError(String hook, Throwable error) {
                recordedErrors.add(hook);
                recordedThrowables.add(error);
            }
        };
        try {
            MarrowBridge.errorSink = sink;
            MarrowBridge.resetErrorsForTest();

            // (a) bridge26 == null: safe default returns, zero errors.
            MarrowBridge.setBridge26(null);
            for (String sig : planSigs) {
                Method bm = bridgeStaticBySig.get(sig);
                Object res = bm.invoke(null, zeroArgsFor(bm));
                checkDefaultBridge26Return(bm, res, "null bridge26 " + sig);
            }
            checkEq(0L, MarrowBridge.errorCount(), "null bridge26 records zero errors");

            // (b) default no-op Bridge26 implementation: safe default returns, zero errors.
            MarrowBridge.setBridge26(new MarrowBridge.Bridge26() {});
            for (String sig : planSigs) {
                Method bm = bridgeStaticBySig.get(sig);
                Object res = bm.invoke(null, sentinelArgsFor(bm, 1));
                checkDefaultBridge26Return(bm, res, "default Bridge26 " + sig);
            }
            checkEq(0L, MarrowBridge.errorCount(), "default Bridge26 records zero errors");

            // (c) recording Bridge26: every call forwards exact arguments and returns sentinel value.
            final Map<String, Object[]> calls = new HashMap<String, Object[]>();
            final Object sentinelObj = new Object();
            MarrowBridge.Bridge26 recorder = (MarrowBridge.Bridge26) Proxy.newProxyInstance(
                MarrowBridge.Bridge26.class.getClassLoader(),
                new Class<?>[] { MarrowBridge.Bridge26.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        calls.put(method.getName() + jvmMethodDescriptor(method),
                            args != null ? args.clone() : new Object[0]);
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) {
                            return Boolean.TRUE;
                        }
                        if (rt == float.class) {
                            return Float.valueOf(92.5f);
                        }
                        if (rt == Object.class) {
                            return sentinelObj;
                        }
                        return null;
                    }
                }
            );
            MarrowBridge.setBridge26(recorder);
            int idx = 10;
            for (String sig : planSigs) {
                Method bm = bridgeStaticBySig.get(sig);
                Object[] sent = sentinelArgsFor(bm, idx++);
                Object res = bm.invoke(null, sent);
                Object[] got = calls.get(sig);
                check(got != null && Arrays.equals(sent, got), "Bridge26 forwards exact args for " + sig);
                Class<?> rt = bm.getReturnType();
                if (rt == boolean.class) {
                    check(Boolean.TRUE.equals(res), "Bridge26 forwards boolean return for " + sig);
                } else if (rt == float.class) {
                    check(Float.valueOf(92.5f).equals(res), "Bridge26 forwards float return for " + sig);
                } else if (rt == Object.class) {
                    check(res == sentinelObj, "Bridge26 forwards Object return for " + sig);
                }
            }
            checkEq(planSigs.size(), calls.size(), "all 54 Bridge26 methods invoked");
            checkEq(0L, MarrowBridge.errorCount(), "forwarding Bridge26 records zero errors");

            // (d) RuntimeException: reported to errorSink, swallowed, default value returned.
            recordedErrors.clear();
            recordedThrowables.clear();
            MarrowBridge.resetErrorsForTest();
            final RuntimeException boom = new RuntimeException("synthetic bridge26 failure");
            MarrowBridge.Bridge26 throwingRt = (MarrowBridge.Bridge26) Proxy.newProxyInstance(
                MarrowBridge.Bridge26.class.getClassLoader(),
                new Class<?>[] { MarrowBridge.Bridge26.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        throw boom;
                    }
                }
            );
            MarrowBridge.setBridge26(throwingRt);
            for (String sig : planSigs) {
                Method bm = bridgeStaticBySig.get(sig);
                int before = recordedErrors.size();
                Object res = bm.invoke(null, zeroArgsFor(bm));
                checkDefaultBridge26Return(bm, res, "throwing RuntimeException " + sig);
                check(recordedErrors.size() == before + 1
                    && bm.getName().equals(recordedErrors.get(before))
                    && recordedThrowables.get(before) == boom,
                    "RuntimeException reported to errorSink for " + sig);
            }
            checkEq(planSigs.size(), MarrowBridge.errorCount(), "all 54 RuntimeExceptions counted");

            // (e) VirtualMachineError: reported to errorSink AND rethrown verbatim.
            recordedErrors.clear();
            recordedThrowables.clear();
            MarrowBridge.resetErrorsForTest();
            final InternalError vmErr = new InternalError("synthetic vm failure");
            MarrowBridge.Bridge26 throwingVm = (MarrowBridge.Bridge26) Proxy.newProxyInstance(
                MarrowBridge.Bridge26.class.getClassLoader(),
                new Class<?>[] { MarrowBridge.Bridge26.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        throw vmErr;
                    }
                }
            );
            MarrowBridge.setBridge26(throwingVm);
            for (String sig : planSigs) {
                Method bm = bridgeStaticBySig.get(sig);
                int before = recordedErrors.size();
                Throwable caught = null;
                try {
                    bm.invoke(null, zeroArgsFor(bm));
                } catch (InvocationTargetException ite) {
                    caught = ite.getCause();
                }
                check(caught == vmErr, "VirtualMachineError rethrown for " + sig);
                check(recordedErrors.size() == before + 1
                    && bm.getName().equals(recordedErrors.get(before))
                    && recordedThrowables.get(before) == vmErr,
                    "VirtualMachineError reported to errorSink before rethrow for " + sig);
            }

            // (f) Isolated bootstrap-only ClassLoader: direct adapter fails with NoClassDefFoundError,
            //     while bootstrap-bridge patched bytecode executes and fires Bridge26.onRegisterContentHook.
            byte[] rawRegistries = buildMinimalBuiltInRegistriesClass();
            byte[] directPatched = Mc26PatchPlan.patchClass(
                Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, rawRegistries, false, false, false);
            byte[] bridgePatched = Mc26PatchPlan.patchClass(
                Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, rawRegistries, false, false, true);
            check(directPatched != null && bridgePatched != null, "synthetic BuiltInRegistries patched in both modes");
            if (directPatched != null && bridgePatched != null) {
                Set<String> directRefs = readConstantPoolMethodRefs(directPatched);
                Set<String> bridgeRefs = readConstantPoolMethodRefs(bridgePatched);
                check(directRefs.contains(Mc26PatchPlan.ADAPTER_OWNER + ".onRegisterContentHook()V"),
                    "direct patch emits MinecraftAdapter26.onRegisterContentHook");
                check(!hasMethodRefOwner(directRefs, Mc26PatchPlan.BRIDGE_OWNER),
                    "direct patch omits MarrowBridge");
                check(bridgeRefs.contains(Mc26PatchPlan.BRIDGE_OWNER + ".onRegisterContentHook()V"),
                    "bridge patch emits MarrowBridge.onRegisterContentHook");
                check(!hasMethodRefOwner(bridgeRefs, Mc26PatchPlan.ADAPTER_OWNER),
                    "bridge patch omits MinecraftAdapter26");

                final AtomicInteger bootstrapCalls = new AtomicInteger();
                MarrowBridge.setBridge26(new MarrowBridge.Bridge26() {
                    @Override
                    public void onRegisterContentHook() {
                        bootstrapCalls.incrementAndGet();
                    }
                });
                Class<?> isolatedBridgeCls = defineInIsolatedBootstrapLoader(
                    "net.minecraft.core.registries.BuiltInRegistries", bridgePatched);
                isolatedBridgeCls.getMethod("bootStrap").invoke(null);
                checkEq(1, bootstrapCalls.get(),
                    "isolated loader executes bridge-patched BuiltInRegistries.bootStrap");

                Class<?> isolatedDirectCls = defineInIsolatedBootstrapLoader(
                    "net.minecraft.core.registries.BuiltInRegistries", directPatched);
                Throwable directErr = null;
                try {
                    isolatedDirectCls.getMethod("bootStrap").invoke(null);
                } catch (InvocationTargetException ite) {
                    directErr = ite.getCause();
                }
                check(directErr instanceof NoClassDefFoundError,
                    "isolated loader rejects direct-patched BuiltInRegistries with NoClassDefFoundError (got "
                        + directErr + ")");
            }

            // (g) Synthetic Window in headless + bootstrap bridge mode: keeps GLFW hint, routes onFocus to bridge.
            byte[] rawWindow = buildMinimalWindowClass();
            byte[] winPatched = Mc26PatchPlan.patchClass(
                Mc26PatchPlan.CLS_WINDOW, rawWindow, false, true, true);
            check(winPatched != null, "synthetic Window patched in headless bridge mode");
            if (winPatched != null) {
                Set<String> winRefs = readConstantPoolMethodRefs(winPatched);
                check(winRefs.contains(Mc26PatchPlan.GLFW_CLASS + ".glfwWindowHint(II)V"),
                    "headless bridge Window patch retains GLFW.glfwWindowHint");
                check(winRefs.contains(Mc26PatchPlan.BRIDGE_OWNER + ".onWindowFocus(Ljava/lang/Object;JZ)V"),
                    "headless bridge Window patch routes onWindowFocus to MarrowBridge");
                check(!hasMethodRefOwner(winRefs, Mc26PatchPlan.ADAPTER_OWNER),
                    "headless bridge Window patch omits MinecraftAdapter26");
            }
        } finally {
            MarrowBridge.setBridge26(prevBridge);
            MarrowBridge.errorSink = prevSink;
            MarrowBridge.resetErrorsForTest();
        }
    }

    private static boolean sameHookExceptOwner(MethodHook a, MethodHook b) {
        return eqObj(a.methodName, b.methodName)
            && eqObj(a.methodDesc, b.methodDesc)
            && a.point == b.point
            && eqObj(a.matchOwner, b.matchOwner)
            && eqObj(a.matchName, b.matchName)
            && eqObj(a.matchDesc, b.matchDesc)
            && a.hasPrevSipush == b.hasPrevSipush
            && a.prevSipush == b.prevSipush
            && a.vetoReturnTrue == b.vetoReturnTrue
            && eqObj(a.targetName, b.targetName)
            && eqObj(a.targetDesc, b.targetDesc)
            && a.args.length == b.args.length;
    }

    private static boolean eqObj(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String jvmMethodDescriptor(Method m) {
        StringBuilder sb = new StringBuilder();
        sb.append('(');
        Class<?>[] pt = m.getParameterTypes();
        for (int i = 0; i < pt.length; i++) {
            appendTypeDesc(sb, pt[i]);
        }
        sb.append(')');
        appendTypeDesc(sb, m.getReturnType());
        return sb.toString();
    }

    private static void appendTypeDesc(StringBuilder sb, Class<?> c) {
        if (c == void.class) { sb.append('V'); return; }
        if (c == boolean.class) { sb.append('Z'); return; }
        if (c == byte.class) { sb.append('B'); return; }
        if (c == char.class) { sb.append('C'); return; }
        if (c == short.class) { sb.append('S'); return; }
        if (c == int.class) { sb.append('I'); return; }
        if (c == long.class) { sb.append('J'); return; }
        if (c == float.class) { sb.append('F'); return; }
        if (c == double.class) { sb.append('D'); return; }
        if (c.isArray()) { sb.append('['); appendTypeDesc(sb, c.getComponentType()); return; }
        sb.append('L').append(c.getName().replace('.', '/')).append(';');
    }

    private static Object[] zeroArgsFor(Method m) {
        Class<?>[] pt = m.getParameterTypes();
        Object[] out = new Object[pt.length];
        for (int i = 0; i < pt.length; i++) {
            Class<?> c = pt[i];
            if (c == boolean.class) { out[i] = Boolean.FALSE; }
            else if (c == int.class) { out[i] = Integer.valueOf(0); }
            else if (c == long.class) { out[i] = Long.valueOf(0L); }
            else if (c == float.class) { out[i] = Float.valueOf(0.0f); }
            else if (c == double.class) { out[i] = Double.valueOf(0.0d); }
        }
        return out;
    }

    private static Object[] sentinelArgsFor(Method m, int seed) {
        Class<?>[] pt = m.getParameterTypes();
        Object[] out = new Object[pt.length];
        for (int i = 0; i < pt.length; i++) {
            Class<?> c = pt[i];
            int v = seed * 31 + i + 1;
            if (c == boolean.class) { out[i] = Boolean.valueOf((v & 1) != 0); }
            else if (c == int.class) { out[i] = Integer.valueOf(v); }
            else if (c == long.class) { out[i] = Long.valueOf(v * 100000L + 7L); }
            else if (c == float.class) { out[i] = Float.valueOf(v + 0.25f); }
            else if (c == double.class) { out[i] = Double.valueOf(v + 0.5d); }
            else { out[i] = "arg-" + v; }
        }
        return out;
    }

    private static void checkDefaultBridge26Return(Method m, Object res, String label) {
        Class<?> rt = m.getReturnType();
        if (rt == void.class) {
            check(res == null, label + " returns void/null");
        } else if (rt == boolean.class) {
            check(Boolean.FALSE.equals(res), label + " returns false");
        } else if (rt == float.class) {
            check(Float.valueOf(70.0f).equals(res), label + " returns 70.0f (got " + res + ")");
        } else {
            check(res == null, label + " returns null");
        }
    }

    private static Class<?> defineInIsolatedBootstrapLoader(String binaryName, final byte[] bytes) {
        final ClassLoader bridgeLoader = MarrowBridge.class.getClassLoader();
        ClassLoader isolated = new ClassLoader(null) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (name.startsWith("com.marrow.bridge.")) {
                    return bridgeLoader != null
                        ? bridgeLoader.loadClass(name)
                        : Class.forName(name, false, null);
                }
                throw new ClassNotFoundException("Isolated loader blocks: " + name);
            }

            Class<?> defineTarget(String targetName, byte[] code) {
                return defineClass(targetName, code, 0, code.length);
            }
        };
        try {
            Method def = isolated.getClass().getDeclaredMethod("defineTarget", String.class, byte[].class);
            def.setAccessible(true);
            return (Class<?>) def.invoke(isolated, binaryName, bytes);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to define isolated class " + binaryName, e);
        }
    }

    private static byte[] buildMinimalBuiltInRegistriesClass() throws IOException {
        MiniClassWriter cw = new MiniClassWriter(Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES);
        int freezeRef = cw.methodRef(Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "freeze", "()V");
        cw.addMethod(Modifier.PUBLIC | Modifier.STATIC, "freeze", "()V", 0, 0, new byte[] { (byte) 0xB1 });
        cw.addMethod(Modifier.PUBLIC | Modifier.STATIC, "bootStrap", "()V", 0, 0, new byte[] {
            (byte) 0xB8, (byte) (freezeRef >>> 8), (byte) freezeRef,
            (byte) 0xB1
        });
        return cw.toByteArray();
    }

    private static byte[] buildMinimalWindowClass() throws IOException {
        MiniClassWriter cw = new MiniClassWriter(Mc26PatchPlan.CLS_WINDOW);
        int glfwCreate = cw.methodRef(
            Mc26PatchPlan.GLFW_CLASS, "glfwCreateWindow", "(IILjava/lang/CharSequence;JJ)J");
        cw.addMethod(Modifier.PRIVATE, "createGlfwWindow", Mc26PatchPlan.DESC_WINDOW_CREATE_GLFW, 8, 7, new byte[] {
            0x1B, // iload_1 (w)
            0x1C, // iload_2 (h)
            0x2D, // aload_3 (title)
            0x09, // lconst_0 (monitor)
            0x09, // lconst_0 (share)
            (byte) 0xB8, (byte) (glfwCreate >>> 8), (byte) glfwCreate,
            (byte) 0xAD // lreturn
        });
        cw.addMethod(Modifier.PRIVATE, "onFocus", "(JZ)V", 0, 4, new byte[] { (byte) 0xB1 });
        return cw.toByteArray();
    }

    private static final class MiniClassWriter {
        private final List<byte[]> pool = new ArrayList<byte[]>();
        private final List<byte[]> methods = new ArrayList<byte[]>();
        private final Map<String, Integer> utf8Cache = new HashMap<String, Integer>();
        private final int thisClass;
        private final int superClass;
        private final int codeUtf8;

        MiniClassWriter(String internalName) throws IOException {
            this.thisClass = classRef(internalName);
            this.superClass = classRef("java/lang/Object");
            this.codeUtf8 = utf8("Code");
        }

        private int addEntry(byte[] entry) {
            pool.add(entry);
            return pool.size();
        }

        int utf8(String s) throws IOException {
            Integer existing = utf8Cache.get(s);
            if (existing != null) {
                return existing.intValue();
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeByte(1);
            out.writeUTF(s);
            int idx = addEntry(bo.toByteArray());
            utf8Cache.put(s, Integer.valueOf(idx));
            return idx;
        }

        int classRef(String internalName) throws IOException {
            int n = utf8(internalName);
            return addEntry(new byte[] { 7, (byte) (n >>> 8), (byte) n });
        }

        int methodRef(String owner, String name, String desc) throws IOException {
            int c = classRef(owner);
            int ni = utf8(name);
            int di = utf8(desc);
            int nat = addEntry(new byte[] { 12, (byte) (ni >>> 8), (byte) ni, (byte) (di >>> 8), (byte) di });
            return addEntry(new byte[] { 10, (byte) (c >>> 8), (byte) c, (byte) (nat >>> 8), (byte) nat });
        }

        void addMethod(int flags, String name, String desc, int maxStack, int maxLocals, byte[] code)
            throws IOException {
            int ni = utf8(name);
            int di = utf8(desc);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeShort(flags);
            out.writeShort(ni);
            out.writeShort(di);
            out.writeShort(1); // 1 attribute: Code
            out.writeShort(codeUtf8);
            out.writeInt(12 + code.length);
            out.writeShort(maxStack);
            out.writeShort(maxLocals);
            out.writeInt(code.length);
            out.write(code);
            out.writeShort(0); // exception_table_length
            out.writeShort(0); // attributes_count
            methods.add(bo.toByteArray());
        }

        byte[] toByteArray() throws IOException {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeInt(0xCAFEBABE);
            out.writeShort(0);
            out.writeShort(52); // Java 8
            out.writeShort(pool.size() + 1);
            for (int i = 0; i < pool.size(); i++) {
                out.write(pool.get(i));
            }
            out.writeShort(Modifier.PUBLIC | 0x0020); // ACC_PUBLIC | ACC_SUPER
            out.writeShort(thisClass);
            out.writeShort(superClass);
            out.writeShort(0); // interfaces
            out.writeShort(0); // fields
            out.writeShort(methods.size());
            for (int i = 0; i < methods.size(); i++) {
                out.write(methods.get(i));
            }
            out.writeShort(0); // attributes
            return bo.toByteArray();
        }
    }

    private static boolean hasMethodRefOwner(Set<String> refs, String owner) {
        String prefix = owner + ".";
        for (String r : refs) {
            if (r.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> readConstantPoolMethodRefs(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        int magic = in.readInt();
        if (magic != 0xCAFEBABE) {
            throw new IOException("bad class magic: 0x" + Integer.toHexString(magic));
        }
        in.readUnsignedShort(); // minor
        in.readUnsignedShort(); // major
        int cpCount = in.readUnsignedShort();
        String[] utf8 = new String[cpCount];
        int[] clsName = new int[cpCount];
        int[] natName = new int[cpCount];
        int[] natDesc = new int[cpCount];
        int[] mrCls = new int[cpCount];
        int[] mrNat = new int[cpCount];
        boolean[] isMr = new boolean[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1:
                    utf8[i] = in.readUTF();
                    break;
                case 7:
                    clsName[i] = in.readUnsignedShort();
                    break;
                case 10:
                    isMr[i] = true;
                    mrCls[i] = in.readUnsignedShort();
                    mrNat[i] = in.readUnsignedShort();
                    break;
                case 12:
                    natName[i] = in.readUnsignedShort();
                    natDesc[i] = in.readUnsignedShort();
                    break;
                case 3:
                case 4:
                case 9:
                case 11:
                case 17:
                case 18:
                    in.skipBytes(4);
                    break;
                case 5:
                case 6:
                    in.skipBytes(8);
                    i++;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    in.skipBytes(2);
                    break;
                case 15:
                    in.skipBytes(3);
                    break;
                default:
                    throw new IOException("unknown constant pool tag " + tag + " at " + i);
            }
        }
        Set<String> out = new HashSet<String>();
        for (int i = 1; i < cpCount; i++) {
            if (isMr[i]) {
                String owner = utf8[clsName[mrCls[i]]];
                String name = utf8[natName[mrNat[i]]];
                String desc = utf8[natDesc[mrNat[i]]];
                if (owner != null && name != null && desc != null) {
                    out.add(owner + "." + name + desc);
                }
            }
        }
        return out;
    }
    // -------------------------------------------------------------------------
    // 2. Matrix math helpers
    // -------------------------------------------------------------------------

    public static final class V13Layer26 {
        public static final V13Layer26 CUTOUT = new V13Layer26("CUTOUT");
        public static final V13Layer26 TRANSLUCENT = new V13Layer26("TRANSLUCENT");
        public final String name;
        public V13Layer26(String name) { this.name = name; }
    }
    public static final class V13Ibrt26 {
        public static final Map<W8Blk26, V13Layer26> TYPE_BY_BLOCK = new LinkedHashMap<W8Blk26, V13Layer26>();
        public static void setRenderLayer(W8Blk26 blk, V13Layer26 l) { TYPE_BY_BLOCK.put(blk, l); }
        static void reset() { TYPE_BY_BLOCK.clear(); }
    }
    public static final class V13Item26 {
        public final String id;
        public V13Item26(String id) { this.id = id; }
    }
    public static final class V13Stack26 {
        public static final V13Stack26 EMPTY = new V13Stack26(new V13Item26("minecraft:air"), 0);
        public final V13Item26 item;
        public int count;
        public V13Stack26(V13Item26 item, int count) { this.item = item; this.count = count; }
        public boolean isEmpty() { return count <= 0 || this == EMPTY; }
        public V13Item26 getItem() { return item; }
        public int getCount() { return count; }
        public void setCount(int c) { this.count = c; }
        public int getMaxStackSize() { return 64; }
        public V13Stack26 copy() { return new V13Stack26(item, count); }
        public static boolean isSameItemSameComponents(V13Stack26 a, V13Stack26 b) { return a.item == b.item; }
    }
    public static final class V13Slot26 {
        public V13Stack26 stack = V13Stack26.EMPTY;
        public V13Stack26 getItem() { return stack; }
        public void set(V13Stack26 s) { this.stack = s; }
        public void setChanged() {}
        public int getMaxStackSize() { return 64; }
        public boolean mayPlace(V13Stack26 s) { return true; }
        public boolean mayPickup(V13Player26 p) { return true; }
    }
    public static final class V13Menu26 {
        public final List<V13Slot26> slots = new ArrayList<V13Slot26>();
        public V13Stack26 carried = V13Stack26.EMPTY;
        public int broadcasts;
        public V13Menu26(int n) {
            for (int i = 0; i < n; i++) {
                slots.add(new V13Slot26());
            }
        }
        public V13Stack26 getCarried() { return carried; }
        public void setCarried(V13Stack26 s) { this.carried = s; }
        public void broadcastChanges() { broadcasts++; }
        public boolean stillValid(V13Player26 p) { return true; }
    }
    public static final class V13Player26 {
        public final int entityId;
        public int permLevel;
        public float health = 8.0f;
        public V13Menu26 containerMenu;
        public V13Menu26 inventoryMenu;
        public V13Player26(int entityId) { this.entityId = entityId; }
        public int getId() { return entityId; }
        public boolean hasPermissions(int lvl) { return permLevel >= lvl; }
        public boolean isCreative() { return false; }
        public float getMaxHealth() { return 20.0f; }
        public void setHealth(float h) { this.health = h; }
    }
    public static final class V13Listener26 {
        public final V13Player26 player;
        public V13Listener26(V13Player26 p) { this.player = p; }
    }
    public static final class V13CppType26 {
        private final W8Id26 id;
        public V13CppType26(String s) { this.id = new W8Id26(s); }
        public W8Id26 id() { return id; }
    }
    public static final class V13Disc26 {
        private final V13CppType26 t;
        private final byte[] d;
        public V13Disc26(String ch, byte[] d) { this.t = new V13CppType26(ch); this.d = d; }
        public V13CppType26 type() { return t; }
        public byte[] data() { return d; }
    }
    public static final class V13SbPkt26 {
        private final V13Disc26 p;
        public V13SbPkt26(V13Disc26 p) { this.p = p; }
        public V13Disc26 payload() { return p; }
    }

    private static void testRenderLayersAndJeiTransfer(Path tmp) throws Exception {
        try {
            ClassLoader tcl = MinecraftAdapter26Test.class.getClassLoader();
            Field fPcl = HostSuite.privateField(MinecraftAdapter26.class, "proxyClassLoader");
            Field fPbc = HostSuite.privateField(MinecraftAdapter26.class, "proxyBlockClass");

            String cReg = W8Reg26.class.getName().replace('.', '/');
            String cRegs = W8Regs26.class.getName().replace('.', '/');
            String cId = W8Id26.class.getName().replace('.', '/');
            String cRk = W8Rk26.class.getName().replace('.', '/');
            String cBlk = W8Blk26.class.getName().replace('.', '/');
            String cBp = W8Bp26.class.getName().replace('.', '/');
            String cIbrt = V13Ibrt26.class.getName().replace('.', '/');
            String cLay = V13Layer26.class.getName().replace('.', '/');

            byte[] rlMv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
                new String[][] {
                    { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, cReg },
                    { "net/minecraft/core/registries/Registries", cRegs },
                    { "net/minecraft/core/Registry", cReg },
                    { "net/minecraft/resources/Identifier", cId },
                    { "net/minecraft/resources/ResourceKey", cRk },
                    { "net/minecraft/world/level/block/Block", cBlk },
                    { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", cBp },
                    { "net/minecraft/world/item/Item$Properties", W8Ip26.class.getName().replace('.', '/') },
                    { "net/minecraft/client/renderer/ItemBlockRenderTypes", cIbrt },
                    { "net/minecraft/client/renderer/chunk/ChunkSectionLayer", cLay },
                },
                new String[][] {
                    { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", "L" + cReg + ";" },
                    { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "ITEM", "ITEM", "L" + cReg + ";" },
                    { "net/minecraft/core/registries/Registries", "BLOCK", "BLOCK", "L" + cRk + ";" },
                    { "net/minecraft/core/registries/Registries", "ITEM", "ITEM", "L" + cRk + ";" },
                    { "net/minecraft/client/renderer/ItemBlockRenderTypes", "TYPE_BY_BLOCK", "TYPE_BY_BLOCK", "Ljava/util/Map;" },
                    { "net/minecraft/client/renderer/chunk/ChunkSectionLayer", "CUTOUT", "CUTOUT", "L" + cLay + ";" },
                    { "net/minecraft/client/renderer/chunk/ChunkSectionLayer", "TRANSLUCENT", "TRANSLUCENT", "L" + cLay + ";" },
                },
                new String[][] {
                    { "net/minecraft/resources/Identifier", "tryParse", "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", "tryParse", "(Ljava/lang/String;)L" + cId + ";" },
                    { "net/minecraft/core/Registry", "containsKey", "(Lnet/minecraft/resources/Identifier;)Z", "containsKey", "(L" + cId + ";)Z" },
                    { "net/minecraft/core/ResourceKey", "create", "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;", "create", "(L" + cRk + ";L" + cId + ";)L" + cRk + ";" },
                    { "net/minecraft/resources/ResourceKey", "create", "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;", "create", "(L" + cRk + ";L" + cId + ";)L" + cRk + ";" },
                    { "net/minecraft/core/Registry", "register", "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceKey;Ljava/lang/Object;)Ljava/lang/Object;", "register", "(L" + cReg + ";L" + cRk + ";Ljava/lang/Object;)Ljava/lang/Object;" },
                    { "net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/Identifier;", "getKey", "(Ljava/lang/Object;)L" + cId + ";" },
                    { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", "of", "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "of", "()L" + cBp + ";" },
                    { "net/minecraft/client/renderer/ItemBlockRenderTypes", "setRenderLayer",
                        "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)V",
                        "setRenderLayer", "(L" + cBlk + ";L" + cLay + ";)V" },
                }
            );
            byte[] mcnt = buildMcnt26(
                new String[] { "demo:solid", "mekanism:fluid_tank", "demo:glass" }, new String[0]);
            Path clot = writeClot26(tmp.resolve("rl26.clot"), mcnt);

            // Dedicated server skips applyAllClientRenderLayers.
            ProxyBlockFactory.resetRuntimeStateForTest();
            W8Reg26.reset();
            W8Id26.failFlaky = false;
            V13Ibrt26.reset();
            HostCoreRuntime rtSrv = new HostCoreRuntime(new MockBackend(), tmp.resolve("rl26-srv"), HostAbi.MC_26_1_2, true, false, true);
            rtSrv.loadMappings(rlMv);
            rtSrv.mountClots(Collections.singletonList(clot));
            MinecraftAdapter26 adSrv = new MinecraftAdapter26(rtSrv);
            adSrv.install();
            try {
                fPcl.set(adSrv, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adSrv, W8ProxyBlk26.class);
                adSrv.onRegisterContent(HostAbi.MC_26_1_2);
                checkEq(0, V13Ibrt26.TYPE_BY_BLOCK.size(), "26.1.2 server skips applyAllClientRenderLayers");
            } finally {
                adSrv.uninstall();
                rtSrv.shutdown();
            }

            // Client applies ChunkSectionLayer CUTOUT / TRANSLUCENT + late dynamic block.
            ProxyBlockFactory.resetRuntimeStateForTest();
            W8Reg26.reset();
            V13Ibrt26.reset();
            HostCoreRuntime rtCli = new HostCoreRuntime(new MockBackend(), tmp.resolve("rl26-cli"), HostAbi.MC_26_1_2, true, false, false);
            rtCli.loadMappings(rlMv);
            rtCli.mountClots(Collections.singletonList(clot));
            MinecraftAdapter26 adCli = new MinecraftAdapter26(rtCli);
            adCli.install();
            try {
                fPcl.set(adCli, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adCli, W8ProxyBlk26.class);
                adCli.onRegisterContent(HostAbi.MC_26_1_2);
                checkEq(2, V13Ibrt26.TYPE_BY_BLOCK.size(), "26.1.2 client applied 2 non-solid render layers");
                check("CUTOUT".equals(V13Ibrt26.TYPE_BY_BLOCK.get(W8Reg26.BLOCK.byId.get("mekanism:fluid_tank")).name),
                    "26.1.2 fluid_tank -> CUTOUT");
                check("TRANSLUCENT".equals(V13Ibrt26.TYPE_BY_BLOCK.get(W8Reg26.BLOCK.byId.get("demo:glass")).name),
                    "26.1.2 glass -> TRANSLUCENT");
                W8ProxyBlk26 late = new W8ProxyBlk26(new W8Bp26(), 950);
                ProxyBlockFactory.registerBlockState(new ProxyBlockFactory.BlockStateSpec(
                    950, 0, 0, new ProxyBlockFactory.StatePropDef[0], "enderio:conduit", ProxyBlockFactory.RENDER_SOLID));
                check(adCli.applyClientRenderLayer(late, 950, tcl), "26.1.2 late dynamic block applied");
                check("CUTOUT".equals(V13Ibrt26.TYPE_BY_BLOCK.get(late).name), "26.1.2 late conduit -> CUTOUT");
            } finally {
                adCli.uninstall();
                rtCli.shutdown();
            }

            // VanillaJeiTransferBridge routing via onCustomPayload(listener, packet) on 26.1.2.
            String cIt = V13Item26.class.getName().replace('.', '/');
            String cStk = V13Stack26.class.getName().replace('.', '/');
            String cSl = V13Slot26.class.getName().replace('.', '/');
            String cMn = V13Menu26.class.getName().replace('.', '/');
            String cPl = V13Player26.class.getName().replace('.', '/');
            String cLst = V13Listener26.class.getName().replace('.', '/');
            String cTyp = V13CppType26.class.getName().replace('.', '/');
            String cDisc = V13Disc26.class.getName().replace('.', '/');
            String cPkt = V13SbPkt26.class.getName().replace('.', '/');
            W8Reg26.reset();
            V13Item26 stick = new V13Item26("minecraft:stick");
            W8Id26 stickId = new W8Id26("minecraft:stick");
            W8Reg26.ITEM.byId.put("minecraft:stick", stick);
            W8Reg26.ITEM.byObj.put(stick, stickId);
            final long stickHash = Xxh64.hash("minecraft:stick");

            byte[] jeiMv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
                new String[][] {
                    { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, cReg },
                    { "net/minecraft/core/Registry", cReg },
                    { "net/minecraft/resources/Identifier", cId },
                    { "net/minecraft/world/item/Item", cIt },
                    { "net/minecraft/world/item/ItemStack", cStk },
                    { "net/minecraft/world/inventory/Slot", cSl },
                    { "net/minecraft/world/inventory/AbstractContainerMenu", cMn },
                    { "net/minecraft/world/inventory/CraftingMenu", cMn },
                    { "net/minecraft/world/entity/Entity", cPl },
                    { "net/minecraft/world/entity/LivingEntity", cPl },
                    { "net/minecraft/world/entity/player/Player", cPl },
                    { "net/minecraft/server/level/ServerPlayer", cPl },
                    { Mc26PatchPlan.CLS_SERVER_GAME_PACKET_LISTENER, cLst },
                    { "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", cPkt },
                    { "net/minecraft/network/protocol/common/custom/CustomPacketPayload", cDisc },
                    { "net/minecraft/network/protocol/common/custom/DiscardedPayload", cDisc },
                    { "net/minecraft/network/protocol/common/custom/CustomPacketPayload$Type", cTyp },
                },
                new String[][] {
                    { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "ITEM", "ITEM", "L" + cReg + ";" },
                    { "net/minecraft/world/inventory/AbstractContainerMenu", "slots", "slots", "Ljava/util/List;" },
                    { "net/minecraft/world/item/ItemStack", "EMPTY", "EMPTY", "L" + cStk + ";" },
                    { "net/minecraft/world/entity/player/Player", "containerMenu", "containerMenu", "L" + cMn + ";" },
                    { "net/minecraft/world/entity/player/Player", "inventoryMenu", "inventoryMenu", "L" + cMn + ";" },
                    { Mc26PatchPlan.CLS_SERVER_GAME_PACKET_LISTENER, "player", "player", "L" + cPl + ";" },
                },
                new String[][] {
                    { "net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/Identifier;", "getKey", "(Ljava/lang/Object;)L" + cId + ";" },
                    { "net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges", "()V", "broadcastChanges", "()V" },
                    { "net/minecraft/world/inventory/AbstractContainerMenu", "getCarried", "()Lnet/minecraft/world/item/ItemStack;", "getCarried", "()L" + cStk + ";" },
                    { "net/minecraft/world/inventory/AbstractContainerMenu", "setCarried", "(Lnet/minecraft/world/item/ItemStack;)V", "setCarried", "(L" + cStk + ";)V" },
                    { "net/minecraft/world/inventory/AbstractContainerMenu", "stillValid", "(Lnet/minecraft/world/entity/player/Player;)Z", "stillValid", "(L" + cPl + ";)Z" },
                    { "net/minecraft/world/inventory/Slot", "getItem", "()Lnet/minecraft/world/item/ItemStack;", "getItem", "()L" + cStk + ";" },
                    { "net/minecraft/world/inventory/Slot", "set", "(Lnet/minecraft/world/item/ItemStack;)V", "set", "(L" + cStk + ";)V" },
                    { "net/minecraft/world/inventory/Slot", "setChanged", "()V", "setChanged", "()V" },
                    { "net/minecraft/world/inventory/Slot", "getMaxStackSize", "()I", "getMaxStackSize", "()I" },
                    { "net/minecraft/world/inventory/Slot", "getMaxStackSize", "(Lnet/minecraft/world/item/ItemStack;)I", "getMaxStackSize", "(L" + cStk + ";)I" },
                    { "net/minecraft/world/item/ItemStack", "getComponentsPatch", "()Lnet/minecraft/core/component/DataComponentPatch;", "getComponentsPatch", "()Ljava/lang/Object;" },
                    { "net/minecraft/server/level/ServerPlayer", "createCommandSourceStack", "()Lnet/minecraft/commands/CommandSourceStack;", "createCommandSourceStack", "()Ljava/lang/Object;" },
                    { "net/minecraft/server/level/ServerPlayer", "serverLevel", "()Lnet/minecraft/server/level/ServerLevel;", "serverLevel", "()Ljava/lang/Object;" },
                    { "net/minecraft/server/level/ServerPlayer", "setGameMode", "(Lnet/minecraft/world/level/GameType;)Z", "setGameMode", "(Ljava/lang/Object;)Z" },
                    { "net/minecraft/world/entity/player/Player", "getAbilities", "()Lnet/minecraft/world/entity/player/Abilities;", "getAbilities", "()Ljava/lang/Object;" },
                    { "net/minecraft/world/entity/player/Player", "getInventory", "()Lnet/minecraft/world/entity/player/Inventory;", "getInventory", "()Ljava/lang/Object;" },
                    { "net/minecraft/world/entity/player/Player", "getFoodData", "()Lnet/minecraft/world/food/FoodData;", "getFoodData", "()Ljava/lang/Object;" },
                    { "net/minecraft/world/entity/Entity", "level", "()Lnet/minecraft/world/level/Level;", "level", "()Ljava/lang/Object;" },
                    { "net/minecraft/world/inventory/Slot", "mayPlace", "(Lnet/minecraft/world/item/ItemStack;)Z", "mayPlace", "(L" + cStk + ";)Z" },
                    { "net/minecraft/world/inventory/Slot", "mayPickup", "(Lnet/minecraft/world/entity/player/Player;)Z", "mayPickup", "(L" + cPl + ";)Z" },
                    { "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z" },
                    { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "getItem", "()L" + cIt + ";" },
                    { "net/minecraft/world/item/ItemStack", "getCount", "()I", "getCount", "()I" },
                    { "net/minecraft/world/item/ItemStack", "setCount", "(I)V", "setCount", "(I)V" },
                    { "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I" },
                    { "net/minecraft/world/item/ItemStack", "copy", "()Lnet/minecraft/world/item/ItemStack;", "copy", "()L" + cStk + ";" },
                    { "net/minecraft/world/item/ItemStack", "isSameItemSameComponents", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z", "isSameItemSameComponents", "(L" + cStk + ";L" + cStk + ";)Z" },
                    { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
                    { "net/minecraft/world/entity/Entity", "hasPermissions", "(I)Z", "hasPermissions", "(I)Z" },
                    { "net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z" },
                    { "net/minecraft/world/entity/LivingEntity", "getMaxHealth", "()F", "getMaxHealth", "()F" },
                    { "net/minecraft/world/entity/LivingEntity", "setHealth", "(F)V", "setHealth", "(F)V" },
                    { "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "payload", "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;", "payload", "()L" + cDisc + ";" },
                    { "net/minecraft/network/protocol/common/custom/CustomPacketPayload", "type", "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;", "type", "()L" + cTyp + ";" },
                    { "net/minecraft/network/protocol/common/custom/CustomPacketPayload$Type", "id", "()Lnet/minecraft/resources/Identifier;", "id", "()L" + cId + ";" },
                    { "net/minecraft/network/protocol/common/custom/DiscardedPayload", "data", "()[B", "data", "()[B" },
                }
            );
            HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("jei26"), HostAbi.MC_26_1_2, true, false, false);
            rt.loadMappings(jeiMv);
            rt.setJeiRecipeResolver(new HostCoreRuntime.JeiRecipeResolver() {
                @Override
                public HostCoreRuntime.ResolvedJeiRecipe resolveRecipe(
                    int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
                ) {
                    return recipeId == 42
                        ? new HostCoreRuntime.ResolvedJeiRecipe(
                            new VanillaJeiTransferBridge.RecipeSlot[] {
                                VanillaJeiTransferBridge.RecipeSlot.exact(0, stickHash, 4)
                            }, 1, 1)
                        : null;
                }
            });
            final AtomicReference<byte[]> lastS2c = new AtomicReference<byte[]>();
            rt.setNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                @Override public boolean sendS2c(long pid, String ch, byte[] p, int o, int l) {
                    lastS2c.set(Arrays.copyOfRange(p, o, o + l));
                    return true;
                }
            });
            MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
            ad.install();
            try {
                check(rt.init(0L), "26.1.2 jei rt init");
                V13Player26 p = new V13Player26(26);
                V13Menu26 menu = new V13Menu26(46);
                menu.slots.get(10).stack = new V13Stack26(stick, 10);
                p.containerMenu = menu;
                V13Listener26 lst = new V13Listener26(p);

                byte[] c2s = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                    26L, 3, 0, 42, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
                MinecraftAdapter26.onCustomPayload(
                    lst, new V13SbPkt26(new V13Disc26(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, c2s)));
                checkEq(4, menu.slots.get(1).stack.count, "26.1.2 grid slot 1 received 4 sticks");
                checkEq(6, menu.slots.get(10).stack.count, "26.1.2 inv slot 10 left with 6 sticks");
                check(lastS2c.get() != null && lastS2c.get().length == 48, "26.1.2 sent 48 B S2C result");
                check(VanillaJeiTransferBridge.JeiTransferResultS2c.decode(lastS2c.get()).isOk(), "26.1.2 S2C OK");

                // JUT1 HEAL fail-closed 403 non-OP survival, 200 OP level 2.
                byte[] healJut = new byte[VanillaJeiTransferBridge.UTILITY_PACKET_BYTES];
                Xxh64.putLe32(healJut, 0, VanillaJeiTransferBridge.UTILITY_MAGIC);
                healJut[4] = 1;
                healJut[6] = 5; // HEAL
                rt.setJeiCheatEnabled(true);
                checkEq(403, ad.handleJeiUtilityPayload(p, healJut, 0, healJut.length).statusCode,
                    "26.1.2 JUT1 HEAL 403 for non-OP survival");
                p.permLevel = 2;
                checkEq(200, ad.handleJeiUtilityPayload(p, healJut, 0, healJut.length).statusCode,
                    "26.1.2 JUT1 HEAL 200 for OP level 2");
                check(p.health == 20.0f, "26.1.2 OP heal restored health to 20.0");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            ProxyBlockFactory.resetRuntimeStateForTest();
        }
    }

    private static void putLe64_26(byte[] b, int off, long v) { Xxh64.putLe32(b, off, (int) v); Xxh64.putLe32(b, off + 4, (int) (v >>> 32)); }

    private static int countDiag26(HostDiagRing ring, String code) {
        int n = 0;
        List<HostDiagRing.Entry> list = ring.snapshot();
        for (int i = 0; i < list.size(); i++) {
            if (code.equals(list.get(i).code())) {
                n++;
            }
        }
        return n;
    }

    private static void testRegistryRowRetryAndVirtualPackResources(Path tmp) throws Exception {
        // Pure Java 8 (no javac needed): test #5, N2, and #7 gbuffer/portBus on MinecraftAdapter26.
        W8Reg26.reset();
        W8Id26.failFlaky = true;
        byte[] mcnt0 = buildMcnt26(
            new String[] { "m26a:one", "m26a:two" },
            new String[] { "m26a:item_one" });
        byte[] mcnt1 = buildMcnt26(
            new String[] { "m26b:flaky", "M26A:ONE" },
            new String[] { "m26b:item_two", "M26A:ITEM_ONE" });
        Path c0 = writeClot26(tmp.resolve("w8_26_a.clot"), mcnt0);
        Path c1 = writeClot26(tmp.resolve("w8_26_b.clot"), mcnt1);

        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("rt26_w8"), HostAbi.MC_26_1_2, true, false, false);
        rt.loadMappings(buildW8Reg26Mvmap());
        rt.mountClots(Arrays.asList(c0, c1));
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        ad.install();
        try {
            ClassLoader tcl = MinecraftAdapter26Test.class.getClassLoader();
            Field fPcl = HostSuite.privateField(MinecraftAdapter26.class, "proxyClassLoader");
            Field fPbc = HostSuite.privateField(MinecraftAdapter26.class, "proxyBlockClass");
            Field fPic = HostSuite.privateField(MinecraftAdapter26.class, "proxyItemClass");
            fPcl.set(ad, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
            fPbc.set(ad, W8ProxyBlk26.class);
            fPic.set(ad, W8ProxyItm26.class);

            Field fDone = HostSuite.privateField(MinecraftAdapter26.class, "registriesBootstrapped");

            // First call: m26b:flaky returns null from Identifier.tryParse -> MCNT_REG_ROW_FAIL, not sticky complete.
            ad.onRegisterContent(HostAbi.MC_26_1_2);
            check(!fDone.getBoolean(ad), "W8 #5 (26): registriesBootstrapped stays false after row failure");
            check(countDiag26(rt.diagnostics(), "MCNT_REG_ROW_FAIL") >= 1,
                "W8 #5 (26): MCNT_REG_ROW_FAIL logged");
            check(countDiag26(rt.diagnostics(), "MCNT_DUP_NAME") >= 2,
                "W8 N2 (26): MCNT_DUP_NAME logged for duplicate block and item");
            check(ProxyItemFactory.getItemDef(0) != null && "m26a:item_one".equals(ProxyItemFactory.getItemDef(0).id),
                "W8 N2 (26): item defId 0 is m26a:item_one");
            check(ProxyItemFactory.getItemDef(1) != null && "m26b:item_two".equals(ProxyItemFactory.getItemDef(1).id),
                "W8 N2 (26): item defId 1 is m26b:item_two (cumulative offset)");
            checkEq(2, rt.itemDefs().length, "W8 N2 (26): duplicate item rejected (2 unique items)");
            checkEq(2, W8Reg26.BLOCK.byId.size(), "W8 #5 (26): 2 valid blocks registered on attempt 1");
            checkEq(0, ((W8ProxyBlk26) W8Reg26.BLOCK.byId.get("m26a:one")).defId, "W8 N2 (26): m26a:one defId=0");
            checkEq(1, ((W8ProxyBlk26) W8Reg26.BLOCK.byId.get("m26a:two")).defId, "W8 N2 (26): m26a:two defId=1");
            checkEq(0, ((W8ProxyItm26) W8Reg26.ITEM.byId.get("m26a:item_one")).defId, "W8 N2 (26): m26a:item_one defId=0");
            checkEq(1, ((W8ProxyItm26) W8Reg26.ITEM.byId.get("m26b:item_two")).defId, "W8 N2 (26): m26b:item_two defId=1");
            int regCallsBefore = W8Reg26.registerCalls;

            // Retry: m26b:flaky succeeds idempotently.
            W8Id26.failFlaky = false;
            ad.onRegisterContent(HostAbi.MC_26_1_2);
            check(fDone.getBoolean(ad), "W8 #5 (26): registriesBootstrapped becomes true on retry");
            check(W8Reg26.BLOCK.byId.containsKey("m26b:flaky"), "W8 #5 (26): flaky block registered on retry");
            checkEq(3, W8Reg26.BLOCK.byId.size(), "W8 #5/N2 (26): 3 unique blocks registered total");
            checkEq(2, ((W8ProxyBlk26) W8Reg26.BLOCK.byId.get("m26b:flaky")).defId, "W8 N2 (26): m26b:flaky defId=2 (cumulative offset)");
            checkEq(regCallsBefore + 1, W8Reg26.registerCalls, "W8 #5 (26): retry is idempotent (only 1 new register call)");

            // #7 VCAT publish on init.
            ad.onInit(new W8Id26("minecraft:mc"), HostAbi.MC_26_1_2);
            String vcatHex = b.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
            check(vcatHex != null && !vcatHex.isEmpty(), "W8 #7 (26): VCAT hex published on init");

            // W8 virtual PackResources getResource: invokes Identifier.getNamespace/getPath via (Object)Object without WrongMethodTypeException.
            Method mBuildPr = MinecraftAdapter26.class.getDeclaredMethod(
                "buildVirtualPackResources",
                ClassLoader.class, SymbolTable.class, VirtualPackV2.class,
                Object.class, Object.class, Object.class, Class.class, Class.class);
            mBuildPr.setAccessible(true);
            Object prProxy = mBuildPr.invoke(ad, tcl, rt.symbolTable(), rt.getVirtualPack(),
                "loc", "title", "CLIENT", Object.class, Object.class);
            check(prProxy instanceof W8PackRes26, "W8 vpack: PackResources proxy created");
            W8IoSup26 got = ((W8PackRes26) prProxy).getResource("CLIENT", new W8Id26("marrow:textures/missing.png"));
            check(got == null, "W8 vpack: getResource returns null for absent asset without WrongMethodTypeException");

            // #7 VanillaPortBusBridge delegation (short payload rejected cleanly, bridge accessor non-null).
            check(ad.vanillaPortBusBridge() != null, "W8 #7 (26): vanillaPortBusBridge() initialized");
            check(ad.onServerCommand(HostAbi.CMD_STORAGE_TRANSFER, 0, new byte[4], 0, 4),
                "W8 #7 (26): short CMD_STORAGE_TRANSFER handled");
            check(countDiag26(rt.diagnostics(), "AD26_CMD_STORAGE_SHORT") >= 1,
                "W8 #7 (26): AD26_CMD_STORAGE_SHORT logged");
        } finally {
            ad.uninstall();
            rt.shutdown();
            ProxyItemFactory.clearItemDefs();
        }
    }

    private static byte[] buildMcnt26(String[] blocks, String[] items) throws IOException {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] bOff = new int[blocks.length];
        int[] bLen = new int[blocks.length];
        for (int i = 0; i < blocks.length; i++) {
            byte[] bs = blocks[i].getBytes(StandardCharsets.UTF_8);
            bOff[i] = pool.size(); bLen[i] = bs.length; pool.write(bs);
        }
        int[] iOff = new int[items.length];
        int[] iLen = new int[items.length];
        for (int i = 0; i < items.length; i++) {
            byte[] bs = items[i].getBytes(StandardCharsets.UTF_8);
            iOff[i] = pool.size(); iLen[i] = bs.length; pool.write(bs);
        }
        byte[] pb = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itmOff = blkOff + blocks.length * 48;
        int poolOff = itmOff + items.length * ItemDef88.STRIDE;
        int total = poolOff + pb.length;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        putLe64_26(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, pb.length);
        Xxh64.putLe32(raw, 64, blkOff);
        Xxh64.putLe32(raw, 68, blocks.length);
        Xxh64.putLe32(raw, 72, 48);
        Xxh64.putLe32(raw, 80, itmOff);
        Xxh64.putLe32(raw, 84, items.length);
        Xxh64.putLe32(raw, 88, ItemDef88.STRIDE);
        for (int i = 0; i < blocks.length; i++) {
            int o = blkOff + i * 48;
            putLe64_26(raw, o, Xxh64.hash(blocks[i]));
            Xxh64.putLe32(raw, o + 8, bOff[i]);
            Xxh64.putLe32(raw, o + 12, bLen[i]);
        }
        for (int i = 0; i < items.length; i++) {
            int o = itmOff + i * ItemDef88.STRIDE;
            putLe64_26(raw, o, Xxh64.hash(items[i]));
            Xxh64.putLe32(raw, o + 8, iOff[i]);
            Xxh64.putLe32(raw, o + 12, iLen[i]);
            raw[o + 16] = 64;
        }
        System.arraycopy(pb, 0, raw, poolOff, pb.length);
        return raw;
    }

    private static Path writeClot26(Path path, byte[] mcnt) throws IOException {
        int hd = HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES;
        int total = hd + ((mcnt.length + 63) / 64) * 64;
        byte[] img = new byte[total];
        byte[] magic = { 'C', 'L', 'O', 'T', 'I', 'M', 'G', '1' };
        System.arraycopy(magic, 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        putLe64_26(img, 16, total);
        Xxh64.putLe32(img, 24, 64);
        Xxh64.putLe32(img, 28, 16);
        int dir = 64 + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
        Xxh64.putLe32(img, dir, hd >>> 6);
        Xxh64.putLe32(img, dir + 4, 1);
        putLe64_26(img, dir + 8, mcnt.length);
        System.arraycopy(mcnt, 0, img, hd, mcnt.length);
        Blake3.Hasher hasher = new Blake3.Hasher();
        hasher.update(img, 0, 32);
        hasher.update(img, 64, total - 64);
        System.arraycopy(hasher.digest(), 0, img, 32, Blake3.DIGEST_LEN);
        Files.write(path, img);
        return path;
    }

    private static void testShadowPassDisconnectAndCreativeTabSync(Path tmp) throws Exception {
        String[][] cls = {
            { Mc26PatchPlan.CLS_MINECRAFT, V9Mc26.class.getName().replace('.', '/') },
            { ShaderShadowPassDriver.ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER, V9Sections26.class.getName().replace('.', '/') },
            { ShaderShadowPassDriver.ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP, V9Group26.class.getName().replace('.', '/') },
        };
        String lGrp = "L" + cls[2][1] + ";";
        String[][] mtds = {
            { Mc26PatchPlan.CLS_MINECRAFT, "getConnection",
                "()Lnet/minecraft/client/multiplayer/ClientPacketListener;",
                "getConn", "()Ljava/lang/Object;" },
            { ShaderShadowPassDriver.ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER,
                ShaderShadowPassDriver.ChunkDrawFactory.MC26_RENDER_GROUP,
                ShaderShadowPassDriver.ChunkDrawFactory.MC26_RENDER_GROUP_DESC,
                "renderGroup", "(" + lGrp + "Ljava/lang/Object;)V" },
        };
        byte[] mvmap = SyntheticMvmap.encode(HostAbi.MC_26_1_2, cls, new String[0][], mtds);

        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v9-rt26"), HostAbi.MC_26_1_2, true, false, false);
        rt.loadMappings(mvmap);
        rt.init(0L);
        V9ShadowGl26 gl = new V9ShadowGl26();
        rt.setGbufferGlCallbacksForTest(gl);
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        ad.setShadowGlForTest(gl);
        ad.install();
        try {
            V9Mc26 mc = new V9Mc26();
            V9Sections26 sec = new V9Sections26();

            // Disabled: zero GL calls, lazy driver stays null.
            MinecraftAdapter26.onTerrainDraw(sec, V9Group26.OPAQUE, "smp");
            checkEq(0, gl.glCalls, "V9 (26): 0 GL calls when disabled");
            check(ad.shadowPassDriverForTest() == null, "V9 (26): driver stays null when disabled");

            // Enabled with shadow stage program: executes shadow pass once per frame, zero recursion.
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_SHADOW] = 26;
            rt.setGbufferShaderPrograms(true, progs, 0, 0, 1024, 0, 0, 0);
            ad.onFrameBegin(mc);
            sec.reenter = true;
            MinecraftAdapter26.onTerrainDraw(sec, V9Group26.OPAQUE, "smp");
            checkEq(2, sec.groups.size(), "V9 (26): shadow pass rendered OPAQUE + TRANSLUCENT without recursion");
            check(gl.liveFbos.size() > 0 && gl.liveTex.size() > 0, "V9 (26): managed ShadowTarget allocated");
            MinecraftAdapter26.onTerrainDraw(sec, V9Group26.TRANSLUCENT, "smp");
            checkEq(2, sec.groups.size(), "V9 (26): shadow pass runs at most once per frame");
            ad.onFrameEnd(mc);

            // Disconnect (onSetLevel(mc, null)) clears HF_CAM_POS, world_dir config, and destroys ShadowTarget.
            rt.renderFrameSync().setCamera(10.5d, 72.0d, -33.25d, 45.0f, -15.0f);
            rt.flushRenderToHostFrame();
            b.configs.put("world_dir", "/tmp/world_a");
            MinecraftAdapter26.onSetLevel(mc, null);
            OffHeapRegion frame = rt.hostFrame();
            check(frame.getDouble(HostAbi.HF_CAM_POS) == 0.0d
                && frame.getDouble(HostAbi.HF_CAM_POS + 8L) == 0.0d
                && frame.getDouble(HostAbi.HF_CAM_POS + 16L) == 0.0d,
                "V9 (26): onSetLevel(null) clears HF_CAM_POS to 0,0,0");
            check("".equals(b.configs.get("world_dir")), "V9 (26): onSetLevel(null) clears world_dir config");
            checkEq(0, gl.liveFbos.size(), "V9 (26): onSetLevel(null) destroys managed ShadowTarget FBOs");
            checkEq(0, gl.liveTex.size(), "V9 (26): onSetLevel(null) destroys managed ShadowTarget textures");
            // Subsequent onFrameBegin flush keeps HF_CAM_POS at 0,0,0.
            rt.flushRenderToHostFrame();
            check(frame.getDouble(HostAbi.HF_CAM_POS) == 0.0d
                && frame.getDouble(HostAbi.HF_CAM_POS + 8L) == 0.0d
                && frame.getDouble(HostAbi.HF_CAM_POS + 16L) == 0.0d,
                "V9 (26): HF_CAM_POS remains 0,0,0 after flushRenderToHostFrame");

            // CreativeTabBridge.markConnectionSynced() advances on new connection.
            mc.conn = new Object();
            long ep0 = CreativeTabBridge.markConnectionSynced();
            MinecraftAdapter26.onClientTickHook(mc);
            long ep1 = CreativeTabBridge.markConnectionSynced();
            checkEq(ep0 + 2L, ep1, "V9 (26): markConnectionSynced called on new connection");
            MinecraftAdapter26.onClientTickHook(mc);
            long ep2 = CreativeTabBridge.markConnectionSynced();
            checkEq(ep1 + 1L, ep2, "V9 (26): markConnectionSynced not repeated on same connection");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    public enum V9Group26 { OPAQUE, TRANSLUCENT }

    public static final class V9Mc26 {
        public Object conn;
        public Object getConn() { return conn; }
    }

    public static final class V9Sections26 {
        final List<V9Group26> groups = new ArrayList<V9Group26>();
        boolean reenter;
        public void renderGroup(V9Group26 g, Object sampler) {
            groups.add(g);
            if (reenter) {
                MinecraftAdapter26.onTerrainDraw(this, g, sampler);
            }
        }
    }

    private static final class V9ShadowGl26 implements ShaderShadowPassDriver.ShadowGl {
        int nextFbo = 1;
        int nextTex = 1;
        int drawFbo;
        int readFbo;
        int prog;
        int glCalls;
        final HashSet<Integer> liveFbos = new HashSet<Integer>();
        final HashSet<Integer> liveTex = new HashSet<Integer>();
        @Override public void bindFramebuffer(int t, int f) { glCalls++; if (t == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) readFbo = f; else if (t == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) drawFbo = f; else { readFbo = f; drawFbo = f; } }
        @Override public void drawBuffers(int[] b) { glCalls++; }
        @Override public void useProgram(int p) { glCalls++; prog = p; }
        @Override public void viewport(int x, int y, int w, int h) { glCalls++; }
        @Override public void activeTexture(int u) { glCalls++; }
        @Override public void bindTexture2D(int t) { glCalls++; }
        @Override public void blitDepth(int s, int d, int sw, int sh, int dw, int dh) { glCalls++; }
        @Override public int getBoundFramebuffer() { glCalls++; return drawFbo; }
        @Override public int getBoundReadFramebuffer() { glCalls++; return readFbo; }
        @Override public int getBoundProgram() { glCalls++; return prog; }
        @Override public boolean getViewport(int[] o) { glCalls++; o[0] = 0; o[1] = 0; o[2] = 1280; o[3] = 720; return true; }
        @Override public int genFramebuffer() { glCalls++; int id = nextFbo++; liveFbos.add(Integer.valueOf(id)); return id; }
        @Override public void deleteFramebuffer(int f) { glCalls++; liveFbos.remove(Integer.valueOf(f)); }
        @Override public int genTexture() { glCalls++; int id = nextTex++; liveTex.add(Integer.valueOf(id)); return id; }
        @Override public void deleteTexture(int t) { glCalls++; liveTex.remove(Integer.valueOf(t)); }
        @Override public void texImage2DNull(int t, int l, int inf, int w, int h, int f, int ty) { glCalls++; }
        @Override public void texParameteri(int t, int p, int v) { glCalls++; }
        @Override public void texParameterfv(int t, int p, float[] v) { glCalls++; }
        @Override public void framebufferTexture2D(int t, int a, int tt, int tex, int l) { glCalls++; }
        @Override public int checkFramebufferStatus(int t) { glCalls++; return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
        @Override public void readBuffer(int m) { glCalls++; }
        @Override public void clearColor(float r, float g, float b, float a) { glCalls++; }
        @Override public void clearDepth(double d) { glCalls++; }
        @Override public void clear(int m) { glCalls++; }
        @Override public boolean isEnabled(int c) { glCalls++; return false; }
        @Override public void enable(int c) { glCalls++; }
        @Override public void disable(int c) { glCalls++; }
        @Override public void depthMask(boolean f) { glCalls++; }
        @Override public void depthFunc(int f) { glCalls++; }
        @Override public void colorMask(boolean r, boolean g, boolean b, boolean a) { glCalls++; }
        @Override public void polygonOffset(float f, float u) { glCalls++; }
        @Override public void cullFace(int m) { glCalls++; }
        @Override public int getInteger(int p) { glCalls++; return p == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE ? ShaderShadowPassDriver.GL_TEXTURE0 : (p == ShaderShadowPassDriver.GL_FRAMEBUFFER_BINDING ? drawFbo : (p == ShaderShadowPassDriver.GL_READ_FRAMEBUFFER_BINDING ? readFbo : (p == ShaderShadowPassDriver.GL_CURRENT_PROGRAM ? prog : 0))); }
        @Override public float getFloat(int p) { glCalls++; return 0.0f; }
        @Override public boolean getBoolean(int p) { glCalls++; return true; }
        @Override public void getBooleanv(int p, boolean[] o) { glCalls++; Arrays.fill(o, true); }
    }

    private static byte[] buildW8Reg26Mvmap() throws IOException {
        String[][] cls = {
            { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, W8Reg26.class.getName().replace('.', '/') },
            { "net/minecraft/core/registries/Registries", W8Regs26.class.getName().replace('.', '/') },
            { "net/minecraft/core/Registry", W8Reg26.class.getName().replace('.', '/') },
            { "net/minecraft/resources/Identifier", W8Id26.class.getName().replace('.', '/') },
            { "net/minecraft/resources/ResourceKey", W8Rk26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/block/Block", W8Blk26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", W8Bp26.class.getName().replace('.', '/') },
            { "net/minecraft/world/item/Item", W8Itm26.class.getName().replace('.', '/') },
            { "net/minecraft/world/item/Item$Properties", W8Ip26.class.getName().replace('.', '/') },
            { "net/minecraft/server/packs/PackResources", W8PackRes26.class.getName().replace('.', '/') },
            { "net/minecraft/server/packs/resources/IoSupplier", W8IoSup26.class.getName().replace('.', '/') },
        };
        String lReg = "L" + cls[0][1] + ";";
        String lId = "L" + cls[3][1] + ";";
        String lRk = "L" + cls[4][1] + ";";
        String lBp = "L" + cls[6][1] + ";";
        String[][] flds = {
            { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", lReg },
            { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "ITEM", "ITEM", lReg },
            { "net/minecraft/core/registries/Registries", "BLOCK", "BLOCK", lRk },
            { "net/minecraft/core/registries/Registries", "ITEM", "ITEM", lRk },
        };
        String[][] mtds = {
            { "net/minecraft/resources/Identifier", "tryParse", "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", "tryParse", "(Ljava/lang/String;)" + lId },
            { "net/minecraft/resources/Identifier", "getNamespace", "()Ljava/lang/String;", "getNamespace", "()Ljava/lang/String;" },
            { "net/minecraft/resources/Identifier", "getPath", "()Ljava/lang/String;", "getPath", "()Ljava/lang/String;" },
            { "net/minecraft/core/Registry", "containsKey", "(Lnet/minecraft/resources/Identifier;)Z", "containsKey", "(" + lId + ")Z" },
            { "net/minecraft/resources/ResourceKey", "create", "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;", "create", "(" + lRk + lId + ")" + lRk },
            { "net/minecraft/core/Registry", "register", "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceKey;Ljava/lang/Object;)Ljava/lang/Object;", "register", "(" + lReg + lRk + "Ljava/lang/Object;)Ljava/lang/Object;" },
            { "net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/Identifier;", "getKey", "(Ljava/lang/Object;)" + lId },
            { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", "of", "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "of", "()" + lBp },
            { "net/minecraft/world/item/Item$Properties", "<init>", "()V", "<init>", "()V" },
        };
        return SyntheticMvmap.encode(HostAbi.MC_26_1_2, cls, flds, mtds);
    }

    public static final class W8Id26 {
        static volatile boolean failFlaky;
        public final String id;
        public W8Id26(String id) { this.id = id; }
        public static W8Id26 tryParse(String s) {
            if (failFlaky && "m26b:flaky".equals(s)) { return null; }
            return new W8Id26(s);
        }
        public String getNamespace() { int c = id.indexOf(':'); return c > 0 ? id.substring(0, c) : "minecraft"; }
        public String getPath() { int c = id.indexOf(':'); return c > 0 ? id.substring(c + 1) : id; }
        @Override public String toString() { return id; }
    }
    public interface W8IoSup26 { InputStream get() throws IOException; }
    public interface W8PackRes26 { W8IoSup26 getResource(Object packType, W8Id26 id); }
    public static final class W8Rk26 {
        public final W8Id26 loc;
        public W8Rk26(W8Id26 loc) { this.loc = loc; }
        public static W8Rk26 create(W8Rk26 reg, W8Id26 loc) { return new W8Rk26(loc); }
        @Override public String toString() { return "ResourceKey[minecraft:root / " + loc.id + "]"; }
    }
    public static final class W8Regs26 {
        public static final W8Rk26 BLOCK = new W8Rk26(new W8Id26("minecraft:block"));
        public static final W8Rk26 ITEM = new W8Rk26(new W8Id26("minecraft:item"));
    }
    public static final class W8Reg26 implements Iterable<Object> {
        public static final W8Reg26 BLOCK = new W8Reg26();
        public static final W8Reg26 ITEM = new W8Reg26();
        static int registerCalls;
        final Map<String, Object> byId = new LinkedHashMap<String, Object>();
        final Map<Object, W8Id26> byObj = new HashMap<Object, W8Id26>();
        static void reset() {
            registerCalls = 0;
            BLOCK.byId.clear(); BLOCK.byObj.clear(); ITEM.byId.clear(); ITEM.byObj.clear();
        }
        public boolean containsKey(W8Id26 id) { return byId.containsKey(id.id); }
        public static Object register(W8Reg26 reg, W8Rk26 key, Object val) {
            registerCalls++;
            reg.byId.put(key.loc.id, val);
            reg.byObj.put(val, key.loc);
            return val;
        }
        public W8Id26 getKey(Object val) { return byObj.get(val); }
        @Override public java.util.Iterator<Object> iterator() { return byId.values().iterator(); }
    }
    public static final class W8Bp26 { public static W8Bp26 of() { return new W8Bp26(); } }
    public static class W8Blk26 { public W8Blk26(W8Bp26 p) {} }
    public static final class W8ProxyBlk26 extends W8Blk26 {
        public final int defId;
        public W8ProxyBlk26(W8Bp26 p, int defId) { super(p); this.defId = defId; }
    }
    public static final class W8Ip26 { public W8Ip26() {} }
    public static class W8Itm26 { public W8Itm26(W8Ip26 p) {} }
    public static final class W8ProxyItm26 extends W8Itm26 {
        public final int defId;
        public W8ProxyItm26(W8Ip26 p, int defId) { super(p); this.defId = defId; }
    }

    public static final class V11Opt26 { public boolean hideGui; }
    public static final class V11Win26 {
        public long handle() { return 0x2626L; }
        public int getWidth() { return 1280; }
        public int getHeight() { return 720; }
        public int getScreenWidth() { return 1280; }
        public int getScreenHeight() { return 720; }
        public int getGuiScale() { return 2; }
    }
    public static final class V11BtnInfo26 {
        public final int button; public final int modifiers;
        public V11BtnInfo26(int b, int m) { this.button = b; this.modifiers = m; }
        public int button() { return button; }
        public int modifiers() { return modifiers; }
    }
    public static final class V11Mouse26 {
        public int moves, buttons;
        public boolean sawFlag;
        public void onMove(long win, double x, double y) {
            moves++;
            sawFlag = HostWorldActions.isCurrentThreadDispatchingSyntheticMouse();
            MinecraftAdapter26.onMouseMove(this, win, x, y);
        }
        public void onButton(long win, V11BtnInfo26 info, int action) {
            buttons++;
            MinecraftAdapter26.onMouseButton(this, win, info, action);
        }
    }
    public static final class V11Rk26 {
        public final String id;
        public V11Rk26(String id) { this.id = id; }
        public String identifier() { return id; }
    }
    public static final class V11Level26 {
        public final List<Object> spawned = new ArrayList<Object>();
        public int chunkLookups;
        public int sunCalls;
        public final V11Rk26 dim = new V11Rk26("minecraft:overworld");
        public V11Rk26 dimension() { return dim; }
        public boolean addFreshEntity(V11Entity26 e) { spawned.add(e); return true; }
        public V11Level26 getChunkSource() { return this; }
        public V11Chunk26 getChunkNow(int cx, int cz) { chunkLookups++; return new V11Chunk26(); }
        public float getSunAngle(float pt) { sunCalls++; return 1.25f; }
    }
    public static final class V11Chunk26 {
        public Object[] getSections() { return new Object[24]; }
        public int getMinSectionY() { return -4; }
    }
    public static final class V11Lr26 { public final V11Level26 level; public V11Lr26(V11Level26 l) { this.level = l; } }
    public static final class V11Conn26 {
        public double x, y, z; public float yaw, pitch; public int calls;
        public void teleport(double x, double y, double z, float yaw, float pitch) {
            this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch; this.calls++;
        }
    }
    public static class V11Entity26 {
        public final V11Level26 lvl;
        public V11Entity26(V11Level26 l) { this.lvl = l; }
        public int getId() { return 11; }
        public V11Level26 level() { return lvl; }
    }
    public static final class V11Player26 extends V11Entity26 {
        public final V11Conn26 connection = new V11Conn26();
        public V11Player26(V11Level26 l) { super(l); }
        public void setYHeadRot(float y) {}
    }
    public static final class V11Plist26 {
        public final List<Object> players = new ArrayList<Object>();
        public List<Object> getPlayers() { return players; }
    }
    public static final class V11Srv26 {
        public final V11Plist26 plist = new V11Plist26();
        public V11Level26 ow;
        public V11Level26 overworld() { return ow; }
        public V11Plist26 getPlayerList() { return plist; }
    }
    public static final class V11Item26 {}
    public static final class V11Stack26 {
        public int count; public final V11Item26 item;
        public V11Stack26(V11Item26 it, int count) { this.item = it; this.count = count; }
        public int getMaxStackSize() { return 64; }
        public void setCount(int c) { this.count = c; }
    }
    public static final class V11ItemEntity26 extends V11Entity26 {
        public V11ItemEntity26(V11Level26 l, double x, double y, double z, V11Stack26 s) { super(l); }
        public void setDefaultPickUpDelay() {}
    }
    public static final class V11Mc26 {
        public final V11Opt26 options = new V11Opt26();
        public final V11Win26 win = new V11Win26();
        public final V11Mouse26 mouseHandler = new V11Mouse26();
        public V11Level26 level;
        public V11Player26 player;
        public V11Win26 getWindow() { return win; }
    }

    private static void testWorldActionsDirtyGateAndHideGui(Path tmp) throws Exception {
        String[][] cls = {
            { Mc26PatchPlan.CLS_MINECRAFT, V11Mc26.class.getName().replace('.', '/') },
            { "net/minecraft/client/Options", V11Opt26.class.getName().replace('.', '/') },
            { Mc26PatchPlan.CLS_WINDOW, V11Win26.class.getName().replace('.', '/') },
            { "net/minecraft/client/MouseHandler", V11Mouse26.class.getName().replace('.', '/') },
            { "net/minecraft/client/input/MouseButtonInfo", V11BtnInfo26.class.getName().replace('.', '/') },
            { Mc26PatchPlan.CLS_LEVEL_RENDERER, V11Lr26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/Level", V11Level26.class.getName().replace('.', '/') },
            { "net/minecraft/server/level/ServerLevel", V11Level26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/LevelAccessor", V11Level26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/chunk/ChunkSource", V11Level26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/chunk/ChunkAccess", V11Chunk26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/chunk/LevelChunk", V11Chunk26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/chunk/LevelChunkSection", Object.class.getName().replace('.', '/') },
            { "net/minecraft/resources/ResourceKey", V11Rk26.class.getName().replace('.', '/') },
            { "net/minecraft/resources/Identifier", String.class.getName().replace('.', '/') },
            { "net/minecraft/server/MinecraftServer", V11Srv26.class.getName().replace('.', '/') },
            { "net/minecraft/server/players/PlayerList", V11Plist26.class.getName().replace('.', '/') },
            { "net/minecraft/server/level/ServerPlayer", V11Player26.class.getName().replace('.', '/') },
            { "net/minecraft/server/network/ServerGamePacketListenerImpl", V11Conn26.class.getName().replace('.', '/') },
            { "net/minecraft/world/entity/Entity", V11Entity26.class.getName().replace('.', '/') },
            { "net/minecraft/world/entity/item/ItemEntity", V11ItemEntity26.class.getName().replace('.', '/') },
            { "net/minecraft/world/item/Item", V11Item26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/ItemLike", V11Item26.class.getName().replace('.', '/') },
            { "net/minecraft/world/item/ItemStack", V11Stack26.class.getName().replace('.', '/') },
        };
        String lLvl = "L" + V11Level26.class.getName().replace('.', '/') + ";";
        String lChk = "L" + V11Chunk26.class.getName().replace('.', '/') + ";";
        String[][] mtds = {
            { "net/minecraft/world/level/LevelAccessor", "getChunkSource", "()Lnet/minecraft/world/level/chunk/ChunkSource;", "getChunkSource", "()" + lLvl },
            { "net/minecraft/world/level/chunk/ChunkSource", "getChunkNow", "(II)Lnet/minecraft/world/level/chunk/LevelChunk;", "getChunkNow", "(II)" + lChk },
            { "net/minecraft/world/level/chunk/ChunkAccess", "getSections", "()[Lnet/minecraft/world/level/chunk/LevelChunkSection;", "getSections", "()[Ljava/lang/Object;" },
            { "net/minecraft/world/entity/Entity", "level", "()Lnet/minecraft/world/level/Level;", "level", "()" + lLvl },
            { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
            { "net/minecraft/server/MinecraftServer", "overworld", "()Lnet/minecraft/server/level/ServerLevel;", "overworld", "()" + lLvl },
            { "net/minecraft/server/MinecraftServer", "getPlayerList", "()Lnet/minecraft/server/players/PlayerList;", "getPlayerList", "()L" + V11Plist26.class.getName().replace('.', '/') + ";" },
        };
        byte[] mvmap = SyntheticMvmap.encode(HostAbi.MC_26_1_2, cls, new String[0][], mtds);

        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v11-ad26"), HostAbi.MC_26_1_2, true, false, false);
        rt.loadMappings(mvmap);
        rt.init(0L);
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        ad.install();
        try {
            V11Level26 lvl = new V11Level26();
            V11Player26 pl = new V11Player26(lvl);
            V11Lr26 lr = new V11Lr26(lvl);
            V11Mc26 mc = new V11Mc26();
            mc.level = lvl;
            mc.player = pl;
            ad.attachMinecraft(mc);

            // hideGui change-only emission & extractShaderEnvironment skipped when shaders off.
            MinecraftAdapter26.onRunTickHead(mc, true);
            check("0".equals(b.configs.get("hud.hidden")), "26 initial hud.hidden=0");
            checkEq(0L, lvl.sunCalls, "26 extractShaderEnvironment skipped when shaders off");
            int afterFirst = b.setConfigCalls.get();
            MinecraftAdapter26.onRunTickHead(mc, true);
            checkEq(afterFirst, b.setConfigCalls.get(), "26 steady frame 0 setConfig calls");
            mc.options.hideGui = true;
            MinecraftAdapter26.onRunTickHead(mc, true);
            check("1".equals(b.configs.get("hud.hidden")), "26 hideGui=true -> hud.hidden=1");
            checkEq(afterFirst + 1L, b.setConfigCalls.get(), "26 transition emits once");

            // onSectionDirty feeds chunk ingest only while a mod subscribes to one of the hooks 40..42.
            MinecraftAdapter26.onSectionDirty(lr, 2, 3, 4);
            checkEq(0L, lvl.chunkLookups, "26 onSectionDirty skipped without a terrain hook");
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_TERRAIN_REBUILD);
            rt.syncHooksMask();
            MinecraftAdapter26.onSectionDirty(lr, 5, 3, 6);
            check(lvl.chunkLookups >= 1, "26 ingest ran when HOOK_TERRAIN_REBUILD set");
            MinecraftAdapter26.onSetLevel(mc, null);
            // CMD_SYNTH_MOUSE (36) + re-entrancy suppression.
            rt.hostFrame().putFloat(HostAbi.HF_MOUSE_X, -2.0f);
            byte[] click = HostWorldActions.encodeSynthMouse(
                20.0f, 15.0f, HostAbi.SYNTH_MOUSE_BUTTON_LEFT, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0);
            check(ad.onClientCommand(HostAbi.CMD_SYNTH_MOUSE, 0, click, 0, click.length), "26 CMD_SYNTH_MOUSE handled");
            checkEq(1L, mc.mouseHandler.moves, "26 onMove called");
            checkEq(1L, mc.mouseHandler.buttons, "26 onButton called");
            check(mc.mouseHandler.sawFlag, "26 dispatching flag true inside onMove");
            check(rt.hostFrame().getFloat(HostAbi.HF_MOUSE_X) == -2.0f, "26 onMouseMove suppressed during synthetic dispatch");

            // CMD_DROP_ITEMS (10) pending + flush on server tick, CMD_TELEPORT (4).
            V11Item26 customItem = new V11Item26();
            ad.registerItem("demo:plate", customItem);
            long keyBits = HostWorldActions.packItemKey(Xxh64.hash("demo:plate"), 0);
            byte[] drop = HostWorldActions.encodeDropItems(0, 0, 3, 64, 4, keyBits, 4L);
            check(ad.onServerCommand(HostAbi.CMD_DROP_ITEMS, 0, drop, 0, drop.length), "26 CMD_DROP_ITEMS queued");
            checkEq(1L, ad.worldActions().pendingDropCount(), "26 drop pending before server attach");
            V11Srv26 srv = new V11Srv26();
            srv.ow = lvl;
            srv.plist.players.add(pl);
            ad.onServerTick(srv);
            checkEq(0L, ad.worldActions().pendingDropCount(), "26 drop flushed on server tick");
            checkEq(1L, lvl.spawned.size(), "26 ItemEntity spawned");

            byte[] tp = HostWorldActions.encodeTeleport(99.0, 75.0, 12.0, 0, -45.0f, 10.0f, 0);
            check(ad.onServerCommand(HostAbi.CMD_TELEPORT, 0, tp, 0, tp.length), "26 CMD_TELEPORT handled");
            checkEq(1L, pl.connection.calls, "26 connection.teleport invoked");
            check(Math.abs(pl.connection.x - 99.0) < 1e-6, "26 teleport x == 99");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }
    public static final class V15KeyEv26 {
        public final int key;
        public V15KeyEv26(int key, int scan, int mods) { this.key = key; }
    }
    public static final class V15Kb26 {
        public final V11Opt26 opt;
        public final List<String> events = new ArrayList<String>();
        public V15Kb26(V11Opt26 opt) { this.opt = opt; }
        public void keyPress(long win, int action, V15KeyEv26 ev) {
            events.add(win + ":" + ev.key + ":" + action);
            if (ev.key == 290 && action == InputDpiNormalizer.KEY_ACTION_PRESS) {
                opt.hideGui = !opt.hideGui;
            }
        }
    }
    public static final class V15Item26 {}
    public static final class V15Stack26 {
        public final V15Item26 item;
        public final int count;
        public V15Stack26(V15Item26 item, int count) { this.item = item; this.count = count; }
        public boolean isEmpty() { return item == null || count <= 0; }
        public V15Item26 getItem() { return item; }
        public int getCount() { return count; }
    }
    public static final class V15Player26 {
        public V15Stack26 held;
        public int getId() { return 26; }
        public V15Stack26 getMainHandItem() { return held; }
    }
    public static final class V15Mc26 {
        public final V11Opt26 options = new V11Opt26();
        public final V11Win26 win = new V11Win26();
        public final V15Kb26 keyboardHandler = new V15Kb26(options);
        public final V11Level26 level = new V11Level26();
        public final V15Player26 player = new V15Player26();
        public V11Win26 getWindow() { return win; }
    }

    private static void testCloudsRetargetF1DropsAndHeldItem(Path tmp) throws Exception {
        // 1. Mc26PatchPlan.retargetToBridge handles HEAD_FILTER_INT_ARG0 and HEAD_FILTER_INT_ARG1_FROM_01.
        MethodHook f0 = MethodHook.headFilterIntArg0("_glUseProgram", "(I)V",
            Mc26PatchPlan.ADAPTER_OWNER, "onGlUseProgram", "(I)I");
        MethodHook f0b = Mc26PatchPlan.retargetToBridge(f0);
        check(f0b.point == Point.HEAD_FILTER_INT_ARG0
            && Mc26PatchPlan.BRIDGE_OWNER.equals(f0b.targetOwner)
            && "onGlUseProgram".equals(f0b.targetName) && "(I)I".equals(f0b.targetDesc),
            "retargetToBridge retargets HEAD_FILTER_INT_ARG0");
        MethodHook f1 = MethodHook.headFilterIntArg1From01("_glBindFramebuffer", "(II)V",
            Mc26PatchPlan.ADAPTER_OWNER, "onGlBindFramebuffer", "(II)I");
        MethodHook f1b = Mc26PatchPlan.retargetToBridge(f1);
        check(f1b.point == Point.HEAD_FILTER_INT_ARG1_FROM_01
            && Mc26PatchPlan.BRIDGE_OWNER.equals(f1b.targetOwner)
            && "onGlBindFramebuffer".equals(f1b.targetName) && "(II)I".equals(f1b.targetDesc),
            "retargetToBridge retargets HEAD_FILTER_INT_ARG1_FROM_01");
        MethodHook ext = MethodHook.headFilterIntArg0("_glUseProgram", "(I)V",
            Mc26PatchPlan.BRIDGE_OWNER, "onGlUseProgram", "(I)I");
        check(Mc26PatchPlan.retargetToBridge(ext) == ext,
            "retargetToBridge returns non-adapter HEAD_FILTER unchanged");

        // 2. F1 synthetic key tap, hud.hidden retry, composite-only extractShaderEnvironment,
        //    HOOK_ITEM_ACTION HF_HELD_ITEM_HASH, and pending-drop clear across server change/stop.
        String[][] cls = {
            { Mc26PatchPlan.CLS_MINECRAFT, V15Mc26.class.getName().replace('.', '/') },
            { "net/minecraft/client/Options", V11Opt26.class.getName().replace('.', '/') },
            { Mc26PatchPlan.CLS_WINDOW, V11Win26.class.getName().replace('.', '/') },
            { Mc26PatchPlan.CLS_KEYBOARD_HANDLER, V15Kb26.class.getName().replace('.', '/') },
            { "net/minecraft/client/input/KeyEvent", V15KeyEv26.class.getName().replace('.', '/') },
            { "net/minecraft/world/level/Level", V11Level26.class.getName().replace('.', '/') },
            { "net/minecraft/server/level/ServerLevel", V11Level26.class.getName().replace('.', '/') },
            { "net/minecraft/world/entity/Entity", V15Player26.class.getName().replace('.', '/') },
            { "net/minecraft/world/entity/LivingEntity", V15Player26.class.getName().replace('.', '/') },
            { "net/minecraft/world/entity/player/Player", V15Player26.class.getName().replace('.', '/') },
            { "net/minecraft/world/item/Item", V15Item26.class.getName().replace('.', '/') },
            { "net/minecraft/world/item/ItemStack", V15Stack26.class.getName().replace('.', '/') },
            { "net/minecraft/server/MinecraftServer", V11Srv26.class.getName().replace('.', '/') },
            { "net/minecraft/server/players/PlayerList", V11Plist26.class.getName().replace('.', '/') },
        };
        String lLvl = "L" + V11Level26.class.getName().replace('.', '/') + ";";
        String lStk = "L" + V15Stack26.class.getName().replace('.', '/') + ";";
        String lIt = "L" + V15Item26.class.getName().replace('.', '/') + ";";
        String lWin = "L" + V11Win26.class.getName().replace('.', '/') + ";";
        String lEv = "L" + V15KeyEv26.class.getName().replace('.', '/') + ";";
        String[][] mtds = {
            { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
            { "net/minecraft/server/MinecraftServer", "overworld", "()Lnet/minecraft/server/level/ServerLevel;", "overworld", "()" + lLvl },
            { "net/minecraft/server/MinecraftServer", "getPlayerList", "()Lnet/minecraft/server/players/PlayerList;", "getPlayerList", "()L" + V11Plist26.class.getName().replace('.', '/') + ";" },
            { Mc26PatchPlan.CLS_MINECRAFT, "getWindow", "()Lcom/mojang/blaze3d/platform/Window;", "getWindow", "()" + lWin },
            { Mc26PatchPlan.CLS_WINDOW, "handle", "()J", "handle", "()J" },
            { Mc26PatchPlan.CLS_KEYBOARD_HANDLER, "keyPress", "(JILnet/minecraft/client/input/KeyEvent;)V", "keyPress", "(JI" + lEv + ")V" },
            { "net/minecraft/client/input/KeyEvent", "<init>", "(III)V", "<init>", "(III)V" },
            { "net/minecraft/world/entity/LivingEntity", "getMainHandItem", "()Lnet/minecraft/world/item/ItemStack;", "getMainHandItem", "()" + lStk },
            { "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z" },
            { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "getItem", "()" + lIt },
            { "net/minecraft/world/item/ItemStack", "getCount", "()I", "getCount", "()I" },
        };
        byte[] mvmap = SyntheticMvmap.encode(HostAbi.MC_26_1_2, cls, new String[0][], mtds);

        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_ITEM_ACTION;
        b.failHudHiddenRemaining = 1;
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                return HostAbi.OUT_MOVEMENT_OVERRIDE;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v15-g26"), HostAbi.MC_26_1_2, true, false, false);
        rt.loadMappings(mvmap);
        rt.init(0L);
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        ad.install();
        try {
            V15Mc26 mc = new V15Mc26();
            V15Item26 blade = new V15Item26();
            ad.registerItem("ember:blade", blade);
            mc.player.held = new V15Stack26(blade, 1);
            ad.attachMinecraft(mc);

            MinecraftAdapter26.onRunTickHead(mc, true);
            check(!b.configs.containsKey("hud.hidden"), "26 rejected hud.hidden does not advance lastHideGui");
            checkEq(0L, mc.level.sunCalls, "26 extractShaderEnvironment skipped when Off");
            MinecraftAdapter26.onRunTickHead(mc, true);
            check("0".equals(b.configs.get("hud.hidden")), "26 rejected hud.hidden retried on next frame");

            ad.onWorldPost(null, null, null, HostAbi.MC_26_1_2);
            checkEq(0L, mc.level.sunCalls, "26 onWorldPost skips extractShaderEnvironment when Off");
            rt.hostFrame().putInt(HostAbi.HF_ACTIVE_PACK_IDX, 1000);
            ad.onWorldPost(null, null, null, HostAbi.MC_26_1_2);
            checkEq(1L, mc.level.sunCalls, "26 Frame-0 Off->Pack syncs shader env in onWorldPost");
            ad.onWorldPost(null, null, null, HostAbi.MC_26_1_2);
            checkEq(1L, mc.level.sunCalls, "26 onWorldPost does not re-sync shader env within same frame");
            MinecraftAdapter26.onRunTickTail(mc, true);

            MinecraftAdapter26.onRunTickHead(mc, true);
            checkEq(2L, mc.level.sunCalls, "26 extractShaderEnvironment runs when HF_ACTIVE_PACK_IDX == 1000");

            long expectedHash = Xxh64.hash("ember:blade");
            rt.hostFrame().putLong(HostAbi.HF_HELD_ITEM_HASH, 0L);
            rt.hostFrame().putLong(HostAbi.HF_COMBAT_LOOT_HASH, 0L);
            MinecraftAdapter26.onStartUseItem(mc);
            checkEq(expectedHash, rt.hostFrame().getLong(HostAbi.HF_HELD_ITEM_HASH), "26 onStartUseItem sets HF_HELD_ITEM_HASH");
            checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_HASH), "26 onStartUseItem does not write HF_COMBAT_LOOT_HASH");
            long secondHash = Xxh64.hash("ember:staff");
            V15Item26 staff = new V15Item26();
            ad.registerItem("ember:staff", staff);
            mc.player.held = new V15Stack26(staff, 1);
            rt.hostFrame().putLong(HostAbi.HF_HELD_ITEM_HASH, 0L);
            rt.hostFrame().putLong(HostAbi.HF_COMBAT_LOOT_HASH, 0L);
            MarrowBridge.onHook(HostAbi.HOOK_ITEM_ACTION);
            checkEq(secondHash, rt.hostFrame().getLong(HostAbi.HF_HELD_ITEM_HASH), "26 onHook(HOOK_ITEM_ACTION) updates to second item");
            checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_HASH), "26 onHook(HOOK_ITEM_ACTION) does not write HF_COMBAT_LOOT_HASH");

            // Generated ProxyItem_26_1_2 skips untargeted client HOOK_ITEM_ACTION in onStartUseItem (server useOn/use is authoritative).
            Field fPicUse = HostSuite.privateField(MinecraftAdapter26.class, "proxyItemClass");
            final int[] itemActCalls = { 0 };
            MockBackend.DispatchCallback prevCb = b.onDispatch;
            b.onDispatch = new MockBackend.DispatchCallback() {
                @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                    if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
                        itemActCalls[0]++;
                        return HostAbi.OUT_CANCEL_EVENT;
                    }
                    return HostAbi.OUT_MOVEMENT_OVERRIDE;
                }
            };
            try {
                fPicUse.set(ad, V15Item26.class);
                rt.hostFrame().putLong(HostAbi.HF_HELD_ITEM_HASH, 0L);
                boolean vetoProxy = MinecraftAdapter26.onStartUseItem(mc);
                check(!vetoProxy, "26 onStartUseItem does not veto generated ProxyItem_26_1_2 on client");
                checkEq(0L, itemActCalls[0], "26 onStartUseItem skips untargeted client HOOK_ITEM_ACTION for ProxyItem_26_1_2");
                checkEq(secondHash, rt.hostFrame().getLong(HostAbi.HF_HELD_ITEM_HASH), "26 onStartUseItem still syncs HF_HELD_ITEM_HASH for ProxyItem_26_1_2");
            } finally {
                fPicUse.set(ad, null);
                b.onDispatch = prevCb;
            }

            // F1 (GLFW 290) tap forwards edge-triggered PRESS + RELEASE.
            int word = 290 >>> 6;
            long bit = 1L << (290 & 63);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) word * 8L, bit);
            MinecraftAdapter26.onRunTickHead(mc, true);
            checkEq(2L, mc.keyboardHandler.events.size(), "26 F1 tap emits PRESS + RELEASE");
            check(mc.options.hideGui, "26 F1 tap toggles options.hideGui=true");
            MinecraftAdapter26.onRunTickHead(mc, true);
            checkEq(2L, mc.keyboardHandler.events.size(), "26 holding F1 does not re-fire");
            check("1".equals(b.configs.get("hud.hidden")), "26 F1 tap emits hud.hidden=1 on next frame");

            // Pending drops cleared on server stop and server instance change, preserved on same server.
            V11Srv26 srvA = new V11Srv26();
            V11Srv26 srvB = new V11Srv26();
            ad.attachServer(srvA);
            long keyBits = HostWorldActions.packItemKey(Xxh64.hash("unknown:unregistered"), 0);
            byte[] drop = HostWorldActions.encodeDropItems(0, 0, 1, 64, 1, keyBits, 1L);
            ad.onServerCommand(HostAbi.CMD_DROP_ITEMS, 0, drop, 0, drop.length);
            ad.onServerTick(srvA);
            int queued = ad.worldActions().pendingDropCount();
            check(queued >= 1, "26 unresolved drop stays queued on same server");
            ad.attachServer(srvB);
            checkEq(0L, ad.worldActions().pendingDropCount(), "26 pending drops cleared when server changes");
            ad.onServerCommand(HostAbi.CMD_DROP_ITEMS, 0, drop, 0, drop.length);
            check(ad.worldActions().pendingDropCount() >= 1, "26 drop queued on srvB");
            MinecraftAdapter26.onStopServer(srvB);
            checkEq(0L, ad.worldActions().pendingDropCount(), "26 pending drops cleared on onStopServer");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    public static final class V20Id26 {
        public final String s;
        public V20Id26(String s) { this.s = s; }
        public static V20Id26 tryParse(String s) { return new V20Id26(s); }
        @Override public String toString() { return s; }
    }
    public static final class V20Disc26 {
        public final V20Id26 id;
        public final byte[] data;
        public V20Disc26(V20Id26 id, byte[] data) { this.id = id; this.data = data; }
    }
    public static final class V20CbPkt26 {
        public final V20Disc26 payload;
        public V20CbPkt26(Object payload) { this.payload = (V20Disc26) payload; }
    }
    public static final class V20Conn26 {
        public final List<V20CbPkt26> sent = new ArrayList<V20CbPkt26>();
        public void send(Object pkt) { sent.add((V20CbPkt26) pkt); }
    }
    public static final class V20Player26 {
        public int id;
        public V20Conn26 connection = new V20Conn26();
        public V20Player26(int id) { this.id = id; }
        public int getId() { return id; }
    }
    public static final class V20ExecSrv26 implements java.util.concurrent.Executor {
        public final List<Runnable> tasks = new ArrayList<Runnable>();
        @Override public void execute(Runnable r) { tasks.add(r); }
    }

    private static void testJeiDefaultsUninstallAndSenderDeferral(Path tmp) throws Exception {
        try {
            String cId = V20Id26.class.getName().replace('.', '/');
            String cDisc = V20Disc26.class.getName().replace('.', '/');
            String cCb = V20CbPkt26.class.getName().replace('.', '/');
            String cConn = V20Conn26.class.getName().replace('.', '/');
            String cPl = V20Player26.class.getName().replace('.', '/');
            byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
                new String[][] {
                    { "net/minecraft/resources/Identifier", cId },
                    { "net/minecraft/network/protocol/Packet", "java/lang/Object" },
                    { "net/minecraft/network/protocol/common/custom/CustomPacketPayload", "java/lang/Object" },
                    { "net/minecraft/network/protocol/common/custom/DiscardedPayload", cDisc },
                    { "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket", cCb },
                    { "net/minecraft/server/network/ServerCommonPacketListenerImpl", cConn },
                    { "net/minecraft/server/level/ServerPlayer", cPl },
                    { "net/minecraft/world/entity/Entity", cPl },
                },
                new String[][] {
                    { "net/minecraft/server/level/ServerPlayer", "connection", "connection", "L" + cConn + ";" },
                },
                new String[][] {
                    { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
                    { "net/minecraft/server/network/ServerCommonPacketListenerImpl", "send",
                        "(Lnet/minecraft/network/protocol/Packet;)V", "send", "(Ljava/lang/Object;)V" },
                    { "net/minecraft/resources/Identifier", "tryParse",
                        "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", "tryParse", "(Ljava/lang/String;)L" + cId + ";" },
                }
            );

            // Stock integrated install/uninstall + single-push local S2C.
            HostCoreRuntime rtInt = new HostCoreRuntime(new MockBackend(), tmp.resolve("v20-26-int"), HostAbi.MC_26_1_2, true, false, false);
            MinecraftAdapter26 adInt = new MinecraftAdapter26(rtInt);
            try {
                adInt.install();
                check(rtInt.jeiRecipeResolver() != null, "26 stock install registers default JEI resolver");
                check(rtInt.netS2cSender() != null, "26 stock install registers default NetS2cSender");
                check(!rtInt.sendNetS2c(1L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 5, 6 }),
                    "26 integrated rejects non-zero recipient before localPid is published");
                check(rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) == null,
                    "26 integrated does not enqueue remote recipient locally");
                check(rtInt.sendNetS2c(0L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 5, 6 }),
                    "26 integrated allows explicit recipient 0 locally");
                check(rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) != null,
                    "26 integrated recipient 0 popped once");
                rtInt.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 1L);
                check(rtInt.sendNetS2c(1L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 5, 6 }),
                    "26 integrated sendNetS2c succeeds for localPid");
                byte[] popped = rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
                check(popped != null && popped.length == 2, "26 integrated S2C popped once");
                check(rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) == null,
                    "26 integrated S2C does not double-push");
                check(!rtInt.sendNetS2c(2L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 5, 6 }),
                    "26 integrated rejects non-matching recipient 2 locally");

                // Simulate partial install (installed=false while callbacks are registered): uninstall still cleans up!
                Field fInst = HostSuite.privateField(MinecraftAdapter26.class, "installed");
                fInst.setBoolean(adInt, false);
                adInt.uninstall();
                check(rtInt.jeiRecipeResolver() == null, "26 uninstall after partial install clears JEI resolver");
                check(rtInt.netS2cSender() == null, "26 uninstall after partial install clears NetS2cSender");
                check(MarrowBridge.dispatcher != adInt, "26 uninstall after partial install clears dispatcher");
                Field fPr = HostSuite.privateField(ProxyBlockFactory.class, "posResolver");
                Field fSc = HostSuite.privateField(ProxyBlockFactory.class, "stackCodec");
                check(fPr.get(null) == null && fSc.get(null) == null,
                    "26 uninstall clears ProxyBlockFactory.posResolver and stackCodec");
            } finally {
                adInt.uninstall();
                rtInt.shutdown();
            }

            // Dedicated server: S2C delivery via bindCtorOpt + null-sender fail-closed + missing loopIsSameThread defers.
            HostCoreRuntime rtDed = new HostCoreRuntime(new MockBackend(), tmp.resolve("v20-26-ded"), HostAbi.MC_26_1_2, true, false, true);
            rtDed.loadMappings(mv);
            MinecraftAdapter26 adDed = new MinecraftAdapter26(rtDed);
            try {
                adDed.install();
                check(rtDed.init(0L), "26 ded init");
                V20ExecSrv26 srv = new V20ExecSrv26();
                adDed.attachServer(srv);
                V20Player26 p = new V20Player26(61);
                MinecraftAdapter26.onPlayerJoinHook(null, null, p, null);
                check(rtDed.sendNetS2c(61L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 3, 4 }),
                    "26 dedicated sendNetS2c delivers ClientboundCustomPayloadPacket");
                checkEq(1L, p.connection.sent.size(), "26 connection received 1 packet");
                check(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(p.connection.sent.get(0).payload.id.s),
                    "26 DiscardedPayload channel matches");

                byte[] spoof = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                    61L, 1, 0, 1, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
                VanillaJeiTransferBridge.TransferResult deferredRes = adDed.handleJeiTransferPayload(null, spoof, 0, spoof.length);
                check(deferredRes == null && srv.tasks.size() == 1,
                    "26 defers JEI transfer to Executor server when loopIsSameThread is unmapped");
                p.connection.sent.clear();
                srv.tasks.get(0).run();
                checkEq(1L, p.connection.sent.size(), "26 deferred null-sender transfer replied INVALID_REQUEST");
                check(VanillaJeiTransferBridge.JeiTransferResultS2c.decode(p.connection.sent.get(0).payload.data).status
                    == VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST,
                    "26 dedicated null-sender transfer returns INVALID_REQUEST");
            } finally {
                adDed.uninstall();
                rtDed.shutdown();
            }
        } finally {
            ProxyBlockFactory.resetRuntimeStateForTest();
        }
    }

    private static void testMathHelpers() {
        float[] a = {
            2, 0, 0, 0,
            0, 3, 0, 0,
            0, 0, 4, 0,
            5, 6, 7, 1
        };
        float[] inv = new float[16];
        check(MinecraftAdapter26.invertMat4(a, inv), "invertMat4 affine succeeds");
        float[] prod = new float[16];
        MinecraftAdapter26.multiplyMat4(a, inv, prod);
        for (int i = 0; i < 16; i++) {
            float expect = (i % 5 == 0) ? 1.0f : 0.0f;
            check(Math.abs(prod[i] - expect) < 1.0e-5f, "a * inv(a)[" + i + "] == " + expect + " got " + prod[i]);
        }
        float[] singular = new float[16];
        check(!MinecraftAdapter26.invertMat4(singular, inv), "invertMat4 singular returns false");
    }

    // -------------------------------------------------------------------------
    // 3. Install/uninstall and SymbolTable diagnostic reporting
    // -------------------------------------------------------------------------

    private static void testLifecycleAndMissingHandlesDiagnostics(Path tmp) {
        MockBackend backend = new MockBackend();
        HostDiagRing diag = new HostDiagRing(1024, 0L);
        HostCoreRuntime rt = new HostCoreRuntime(
            backend, tmp.resolve("lc"), HostAbi.MC_26_1_2, false, false, false,
            4096L, 4096L, 4096L, diag);
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        check(!ad.isInstalled(), "initially uninstalled");
        check(MinecraftAdapter26.active() == null, "active initially null");

        ad.install();
        check(ad.isInstalled(), "installed after install()");
        check(MinecraftAdapter26.active() == ad, "active == ad");
        check(MarrowBridge.dispatcher == ad, "MarrowBridge.dispatcher == ad");
        checkEq(HostAbi.MC_26_1_2, rt.hostFrame().getInt(HostAbi.HF_MC_VERSION_ID), "HF_MC_VERSION_ID");
        check((rt.hostFrame().getInt(HostAbi.HF_HOST_FLAGS) & HostAbi.HOST_FLAG_CORE_GL) != 0, "HOST_FLAG_CORE_GL set");
        long caps = rt.hostFrame().getLong(HostAbi.HF_HOST_CAPS_MASK);
        check((caps & HostAbi.HCAP_TERRAIN_HOOK) != 0L, "HCAP_TERRAIN_HOOK set");
        check((caps & HostAbi.HCAP_PLAYER_INV) != 0L, "HCAP_PLAYER_INV set");
        check((caps & HostAbi.HCAP_MULTIPLAYER) != 0L, "HCAP_MULTIPLAYER set");

        // Binding against an empty URLClassLoader reports misses cleanly into HostDiagRing (never silent).
        URLClassLoader emptyCl = new URLClassLoader(new URL[0], null);
        try {
            check(!ad.bindClientHandles(emptyCl), "bindClientHandles returns false on empty loader");
            check(!ad.bindServerHandles(emptyCl), "bindServerHandles returns false on empty loader");
            check(diag.totalRecorded() > 50L, "missing binds reported to HostDiagRing (" + diag.totalRecorded() + ")");
        } finally {
            try {
                emptyCl.close();
            } catch (IOException e) {
                fail("close emptyCl: " + e);
            }
        }

        // Calling a trampoline with null/unbound objects never throws or corrupts state.
        MinecraftAdapter26.onMinecraftInit(null);
        MinecraftAdapter26.onClientTickHook(null);
        MinecraftAdapter26.onServerTickHook(null, null);
        check(!MinecraftAdapter26.onTerrainDraw(null, null, null), "null terrain draw returns false");

        ad.uninstall();
        check(!ad.isInstalled(), "uninstalled after uninstall()");
        check(MinecraftAdapter26.active() == null, "active null after uninstall");
        check(MarrowBridge.dispatcher != ad, "MarrowBridge.dispatcher restored");
        rt.uninstallFromBridge();
        rt.shutdown();
    }

    // -------------------------------------------------------------------------
    // 4. Real vanilla minecraft-26.1.2-client.jar verification + JDK 24+ ClassFile.verify
    // -------------------------------------------------------------------------

    private static Path resolvePrismRoot() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.trim().isEmpty()) {
            return Paths.get(env.trim());
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.trim().isEmpty()) {
                return Paths.get(appData.trim(), "PrismLauncher");
            }
        } else {
            String home = System.getenv("HOME");
            if (home == null || home.trim().isEmpty()) {
                home = System.getProperty("user.home", "");
            }
            if (!home.trim().isEmpty()) {
                return os.contains("mac")
                    ? Paths.get(home.trim(), "Library", "Application Support", "PrismLauncher")
                    : Paths.get(home.trim(), ".local", "share", "PrismLauncher");
            }
        }
        return null;
    }

    private static void testRealMinecraft26Jar() throws Exception {
        Path prism = resolvePrismRoot();
        Path mcJar = prism == null
            ? null
            : prism.resolve("libraries").resolve("com").resolve("mojang")
                .resolve("minecraft").resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
        if (mcJar == null || !Files.isRegularFile(mcJar)) {
            System.out.println("[MinecraftAdapter26Test] SKIP real 26.1.2 jar verification (not found)");
            return;
        }
        System.out.println("[MinecraftAdapter26Test] Verifying real jar: " + mcJar.getFileName());

        List<URL> urls = new ArrayList<URL>();
        urls.add(mcJar.toUri().toURL());
        Path libsDir = prism.resolve("libraries");
        if (Files.isDirectory(libsDir)) {
            final List<Path> extra = new ArrayList<Path>();
            try (Stream<Path> walk = Files.walk(libsDir)) {
                walk.forEach(new java.util.function.Consumer<Path>() {
                    @Override
                    public void accept(Path p) {
                        if (!Files.isRegularFile(p)) {
                            return;
                        }
                        String rel = libsDir.relativize(p).toString().replace('\\', '/');
                        if (rel.endsWith(".jar")
                            && !rel.contains("-natives-")
                            && !rel.startsWith("com/mojang/minecraft/")
                            && !rel.startsWith("net/minecraftforge/")
                            && !rel.startsWith("net/fabricmc/")
                            && !rel.startsWith("org/lwjgl/lwjgl/")) {
                            extra.add(p);
                        }
                    }
                });
            }
            Collections.sort(extra, Collections.reverseOrder());
            for (Path p : extra) {
                urls.add(p.toUri().toURL());
            }
        }

        try (JarFile jf = new JarFile(mcJar.toFile());
             URLClassLoader ucl = new URLClassLoader(
                 urls.toArray(new URL[0]), MinecraftAdapter26Test.class.getClassLoader())) {
            Verifier24 verifier = Verifier24.create(ucl);

            // Cache raw class bytes for each target owner.
            Map<String, byte[]> origByOwner = new LinkedHashMap<String, byte[]>();
            for (String owner : Mc26PatchPlan.targetClasses()) {
                JarEntry je = jf.getJarEntry(owner + ".class");
                check(je != null, "real jar contains " + owner);
                if (je != null) {
                    origByOwner.put(owner, readAllBytes(jf, je));
                }
            }

            // Confirm ChunkSectionsToRender.renderGroup opens RenderPass strictly after offset 0.
            byte[] csrBytes = origByOwner.get(Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER);
            if (csrBytes != null) {
                String latin = new String(csrBytes, StandardCharsets.ISO_8859_1);
                check(latin.contains("createRenderPass"), "ChunkSectionsToRender contains createRenderPass");
            }

            // Verify EVERY single hook spec individually matches a real method and (when applicable) callsite.
            Map<String, Set<String>> methodsByOwner = new HashMap<String, Set<String>>();
            for (HookSpec spec : Mc26PatchPlan.allSpecs()) {
                byte[] orig = origByOwner.get(spec.owner());
                if (orig == null) {
                    continue;
                }
                Set<String> declared = methodsByOwner.get(spec.owner());
                if (declared == null) {
                    declared = readDeclaredMethods(orig);
                    methodsByOwner.put(spec.owner(), declared);
                }
                MethodHook h = spec.hook();
                String key = h.methodName + h.methodDesc;
                check(declared.contains(key), "real 26.1.2 declares " + spec.owner() + "." + key + " (" + spec.id() + ")");
                byte[] single = ClassFilePatcherV2.patch(orig, Collections.singletonList(h));
                check(single != null && single.length > orig.length - 16,
                    "single hook patches " + spec.id() + " on " + spec.owner());
                if (single != null) {
                    String singleLatin = new String(single, StandardCharsets.ISO_8859_1);
                    check(singleLatin.contains(h.targetName),
                        "single patched " + spec.id() + " references " + h.targetName);
                }
                realHooksChecked++;
            }

            // Verify every client-only G-buffer hook individually against its real 26.1.2 owner class.
            String[] gbOwners = {
                Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER,
                Mc26PatchPlan.CLS_SKY_RENDERER,
                Mc26PatchPlan.CLS_CLOUD_RENDERER
            };
            int gbMatched = 0;
            for (String gbOwner : gbOwners) {
                byte[] orig = origByOwner.get(gbOwner);
                check(orig != null, "real 26.1.2 jar contains " + gbOwner);
                if (orig == null) {
                    continue;
                }
                for (MethodHook h : Mc26PatchPlan.hooksFor(gbOwner, false, false, false)) {
                    if (!Mc26PatchPlan.isGbufferHook(h)) {
                        continue;
                    }
                    byte[] single = ClassFilePatcherV2.patch(orig, Collections.singletonList(h));
                    check(single != null && single.length > orig.length - 16,
                        "single gbuffer hook patches " + gbOwner + "." + h.methodName + " (" + h.point + ")");
                    gbMatched++;
                }
            }
            checkEq(7, gbMatched, "all 7 real 26.1.2 gbuffer hooks matched individually");

            // Verify both real 26.1.2 tooltip positioner classes patch cleanly with clampTooltipScreenWidth.
            String[] ttOwners = {
                Mc26PatchPlan.CLS_DEFAULT_TOOLTIP_POSITIONER,
                Mc26PatchPlan.CLS_MENU_TOOLTIP_POSITIONER
            };
            int ttMatched = 0;
            for (String ttOwner : ttOwners) {
                byte[] orig = origByOwner.get(ttOwner);
                check(orig != null, "real 26.1.2 jar contains " + ttOwner);
                if (orig == null) {
                    continue;
                }
                for (MethodHook h : Mc26PatchPlan.hooksFor(ttOwner, false, false, false)) {
                    if (!Mc26PatchPlan.isTooltipHook(h)) {
                        continue;
                    }
                    byte[] single = ClassFilePatcherV2.patch(orig, Collections.singletonList(h));
                    check(single != null && single.length > orig.length,
                        "single tooltip hook patches " + ttOwner + "." + h.methodName);
                    if (single != null) {
                        check(readConstantPoolMethodRefs(single).contains(
                            Mc26PatchPlan.BRIDGE_OWNER + ".clampTooltipScreenWidth(I)I"),
                            ttOwner + " references MarrowBridge.clampTooltipScreenWidth(I)I");
                    }
                    ttMatched++;
                }
            }
            checkEq(2, ttMatched, "both real 26.1.2 tooltip clamp hooks matched individually");

            // Patch every target class with the full client/combined hook list and verify with ClassFile.of().verify().
            for (Map.Entry<String, byte[]> e : origByOwner.entrySet()) {
                String owner = e.getKey();
                byte[] orig = e.getValue();
                byte[] patched = Mc26PatchPlan.patchClass(owner, orig, false);
                check(patched != null, "combined patch succeeded for " + owner);
                if (patched != null && verifier != null) {
                    List<VerifyError> errs = verifier.verify(patched);
                    check(errs.isEmpty(), "ClassFile.verify(client, " + owner + ")" + fmtFirstErr(errs));
                    if (errs.isEmpty()) {
                        realClassesVerified++;
                    }
                }
                boolean headless = Mc26PatchPlan.CLS_WINDOW.equals(owner);
                byte[] bridgePatched = Mc26PatchPlan.patchClass(owner, orig, false, headless, true);
                check(bridgePatched != null, "bootstrap-bridge patch succeeded for " + owner);
                if (bridgePatched != null) {
                    Set<String> refs = readConstantPoolMethodRefs(bridgePatched);
                    check(!hasMethodRefOwner(refs, Mc26PatchPlan.ADAPTER_OWNER),
                        "bootstrap-bridge " + owner + " omits MinecraftAdapter26");
                    check(hasMethodRefOwner(refs, Mc26PatchPlan.BRIDGE_OWNER),
                        "bootstrap-bridge " + owner + " references MarrowBridge");
                    if (verifier != null) {
                        List<VerifyError> bErrs = verifier.verify(bridgePatched);
                        check(bErrs.isEmpty(), "ClassFile.verify(bridge-client, " + owner + ")" + fmtFirstErr(bErrs));
                    }
                }
            }

            // Also verify dedicated-server filtered patched classes.
            for (String owner : Mc26PatchPlan.targetClasses(true)) {
                byte[] orig = origByOwner.get(owner);
                if (orig == null) {
                    continue;
                }
                byte[] patched = Mc26PatchPlan.patchClass(owner, orig, true);
                check(patched != null, "server-filtered patch succeeded for " + owner);
                if (patched != null && verifier != null) {
                    List<VerifyError> errs = verifier.verify(patched);
                    check(errs.isEmpty(), "ClassFile.verify(server, " + owner + ")" + fmtFirstErr(errs));
                }
            }
        }
    }


    private static void testPackRepositoryWrapExecution() throws Exception {
        String elem = Mc26PatchPlan.CLS_REPOSITORY_SOURCE;
        String repo = Mc26PatchPlan.CLS_PACK_REPOSITORY;
        String arrDesc = "[L" + elem + ";";
        String ctorDesc = "(" + arrDesc + ")V";
        ByteArrayOutputStream cp = new ByteArrayOutputStream();
        DataOutputStream cd = new DataOutputStream(cp);
        cd.writeByte(1); cd.writeUTF(repo);
        cd.writeByte(7); cd.writeShort(1);
        cd.writeByte(1); cd.writeUTF("java/lang/Object");
        cd.writeByte(7); cd.writeShort(3);
        cd.writeByte(1); cd.writeUTF("<init>");
        cd.writeByte(1); cd.writeUTF("()V");
        cd.writeByte(12); cd.writeShort(5); cd.writeShort(6);
        cd.writeByte(10); cd.writeShort(4); cd.writeShort(7);
        cd.writeByte(1); cd.writeUTF(ctorDesc);
        cd.writeByte(1); cd.writeUTF("sources");
        cd.writeByte(1); cd.writeUTF(arrDesc);
        cd.writeByte(12); cd.writeShort(10); cd.writeShort(11);
        cd.writeByte(9); cd.writeShort(2); cd.writeShort(12);
        cd.writeByte(1); cd.writeUTF("Code");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(52);
        d.writeShort(15);
        d.write(cp.toByteArray());
        d.writeShort(0x0021);
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(0);
        d.writeShort(1);
        d.writeShort(0x0011); d.writeShort(10); d.writeShort(11); d.writeShort(0);
        d.writeShort(1);
        d.writeShort(0x0081); d.writeShort(5); d.writeShort(9); d.writeShort(1);
        d.writeShort(14);
        byte[] code = new byte[] {
            (byte) 0x2A, (byte) 0xB7, 0, 8,
            (byte) 0x2A, (byte) 0x2B, (byte) 0xB5, 0, 13,
            (byte) 0xB1
        };
        d.writeInt(12 + code.length);
        d.writeShort(2); d.writeShort(2);
        d.writeInt(code.length);
        d.write(code);
        d.writeShort(0); d.writeShort(0);
        d.writeShort(0);
        byte[] rawRepo = bos.toByteArray();

        // Build minimal interface RepositorySource classfile.
        ByteArrayOutputStream icp = new ByteArrayOutputStream();
        DataOutputStream icd = new DataOutputStream(icp);
        icd.writeByte(1); icd.writeUTF(elem);
        icd.writeByte(7); icd.writeShort(1);
        icd.writeByte(1); icd.writeUTF("java/lang/Object");
        icd.writeByte(7); icd.writeShort(3);
        ByteArrayOutputStream ibos = new ByteArrayOutputStream();
        DataOutputStream id = new DataOutputStream(ibos);
        id.writeInt(0xCAFEBABE);
        id.writeShort(0);
        id.writeShort(52);
        id.writeShort(5);
        id.write(icp.toByteArray());
        id.writeShort(0x0601); // public interface abstract
        id.writeShort(2);
        id.writeShort(4);
        id.writeShort(0); id.writeShort(0); id.writeShort(0); id.writeShort(0);
        final byte[] rawIf = ibos.toByteArray();

        final byte[] patchedRepo = Mc26PatchPlan.patchClass(repo, rawRepo, false, false, false);
        check(patchedRepo != null && patchedRepo.length > rawRepo.length, "26.1.2 PackRepository.<init> patched");
        check(Mc26PatchPlan.patchClass(repo, patchedRepo, false, false, false) == null, "26.1.2 PackRepository patch idempotent");
        check(Mc26PatchPlan.patchClass(repo, rawRepo, true, false, true) != null, "26.1.2 PackRepository patched in server bridge mode");

        final AtomicInteger seenTag = new AtomicInteger();
        final Class<?>[] ifHolder = new Class<?>[1];
        ClassLoader cl = new ClassLoader(MinecraftAdapter26Test.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if ("net.minecraft.server.packs.repository.RepositorySource".equals(name)) {
                    return defineClass(name, rawIf, 0, rawIf.length);
                }
                if ("net.minecraft.server.packs.repository.PackRepository".equals(name)) {
                    return defineClass(name, patchedRepo, 0, patchedRepo.length);
                }
                return super.findClass(name);
            }
        };
        ifHolder[0] = cl.loadClass("net.minecraft.server.packs.repository.RepositorySource");
        InvocationHandler noop = new InvocationHandler() {
            @Override public Object invoke(Object proxy, Method method, Object[] args) { return null; }
        };
        final Object s1 = Proxy.newProxyInstance(cl, new Class<?>[] { ifHolder[0] }, noop);
        final Object s2 = Proxy.newProxyInstance(cl, new Class<?>[] { ifHolder[0] }, noop);
        MarrowBridge.Dispatcher prev = MarrowBridge.dispatcher;
        MarrowBridge.dispatcher = (MarrowBridge.Dispatcher) Proxy.newProxyInstance(
            MarrowBridge.Dispatcher.class.getClassLoader(),
            new Class<?>[] { MarrowBridge.Dispatcher.class },
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if ("wrapPackSources".equals(method.getName())) {
                        Object[] src = (Object[]) args[0];
                        seenTag.set(((Integer) args[1]).intValue());
                        Object[] out = (Object[]) Array.newInstance(ifHolder[0], 2);
                        out[0] = src[0];
                        out[1] = s2;
                        return out;
                    }
                    if (method.getReturnType() == int.class) { return Integer.valueOf(0); }
                    if (method.getReturnType() == boolean.class) { return Boolean.FALSE; }
                    return null;
                }
            }
        );
        try {
            Class<?> repoCls = cl.loadClass("net.minecraft.server.packs.repository.PackRepository");
            Object[] inArr = (Object[]) Array.newInstance(ifHolder[0], 1);
            inArr[0] = s1;
            Object inst = repoCls.getConstructor(inArr.getClass()).newInstance((Object) inArr);
            Object[] stored = (Object[]) repoCls.getField("sources").get(inst);
            checkEq(HostAbi.MC_26_1_2, seenTag.get(), "26.1.2 wrapPackSources received MC_26_1_2 tag");
            checkEq(2, stored.length, "26.1.2 PackRepository received wrapped 2-element RepositorySource[]");
            check(stored[0] == s1 && stored[1] == s2, "26.1.2 PackRepository preserved original and appended virtual source");
        } finally {
            MarrowBridge.dispatcher = prev;
        }
    }

    private static String fmtFirstErr(List<VerifyError> errs) {
        if (errs == null || errs.isEmpty()) {
            return "";
        }
        String msg = errs.get(0).getMessage();
        if (msg == null) {
            return ": VerifyError";
        }
        int nl = msg.indexOf('\n');
        return ": " + (nl >= 0 ? msg.substring(0, nl) : msg);
    }

    private static byte[] readAllBytes(JarFile jf, JarEntry je) throws IOException {
        try (InputStream in = jf.getInputStream(je)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, (int) je.getSize()));
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) >= 0) {
                out.write(buf, 0, r);
            }
            return out.toByteArray();
        }
    }

    /** Minimal pure-Java-8 classfile constant-pool + methods_info reader returning {@code name + descriptor}. */
    private static Set<String> readDeclaredMethods(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        int magic = in.readInt();
        if (magic != 0xCAFEBABE) {
            throw new IOException("bad class magic: 0x" + Integer.toHexString(magic));
        }
        in.readUnsignedShort(); // minor
        in.readUnsignedShort(); // major
        int cpCount = in.readUnsignedShort();
        String[] utf8 = new String[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1:
                    utf8[i] = in.readUTF();
                    break;
                case 3:
                case 4:
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    in.skipBytes(4);
                    break;
                case 5:
                case 6:
                    in.skipBytes(8);
                    i++;
                    break;
                case 7:
                case 8:
                case 16:
                case 19:
                case 20:
                    in.skipBytes(2);
                    break;
                case 15:
                    in.skipBytes(3);
                    break;
                default:
                    throw new IOException("unknown constant pool tag " + tag + " at " + i);
            }
        }
        in.skipBytes(6); // access_flags, this_class, super_class
        int ifaceCount = in.readUnsignedShort();
        in.skipBytes(ifaceCount * 2);
        int fieldCount = in.readUnsignedShort();
        for (int i = 0; i < fieldCount; i++) {
            in.skipBytes(6);
            int ac = in.readUnsignedShort();
            for (int a = 0; a < ac; a++) {
                in.skipBytes(2);
                int len = in.readInt();
                in.skipBytes(len);
            }
        }
        int methodCount = in.readUnsignedShort();
        Set<String> out = new HashSet<String>(methodCount * 2);
        for (int i = 0; i < methodCount; i++) {
            in.readUnsignedShort(); // flags
            int nameIdx = in.readUnsignedShort();
            int descIdx = in.readUnsignedShort();
            out.add(utf8[nameIdx] + utf8[descIdx]);
            int ac = in.readUnsignedShort();
            for (int a = 0; a < ac; a++) {
                in.skipBytes(2);
                int len = in.readInt();
                in.skipBytes(len);
            }
        }
        return out;
    }

    /** Reflective wrapper around JDK 24+ {@code java.lang.classfile.ClassFile#verify}. */
    private static final class Verifier24 {
        private final Object classFile;
        private final Method verifyMethod;

        private Verifier24(Object classFile, Method verifyMethod) {
            this.classFile = classFile;
            this.verifyMethod = verifyMethod;
        }

        static Verifier24 create(ClassLoader resolverLoader) throws Exception {
            Class<?> cfCls;
            try {
                cfCls = Class.forName("java.lang.classfile.ClassFile");
            } catch (ClassNotFoundException e) {
                String spec = System.getProperty("java.specification.version", "8");
                if (!spec.startsWith("1.") && Integer.parseInt(spec) >= 24) {
                    throw new IllegalStateException("JDK " + spec + " missing ClassFile API", e);
                }
                return null;
            }
            Class<?> chrCls = Class.forName("java.lang.classfile.ClassHierarchyResolver");
            Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
            Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");

            Object resLoader = chrCls.getMethod("ofResourceParsing", ClassLoader.class).invoke(null, resolverLoader);
            Object defRes = chrCls.getMethod("defaultResolver").invoke(null);
            Object combined = chrCls.getMethod("orElse", chrCls).invoke(resLoader, defRes);
            // Fallback unknown optional third-party classes to java.lang.Object.
            Class<?> cdCls = Class.forName("java.lang.constant.ClassDesc");
            Class<?> chiCls = Class.forName("java.lang.classfile.ClassHierarchyResolver$ClassHierarchyInfo");
            Object cdObject = cdCls.getMethod("of", String.class).invoke(null, "java.lang.Object");
            final Object objInfo = chiCls.getMethod("ofClass", cdCls).invoke(null, cdObject);
            Object fallback = java.lang.reflect.Proxy.newProxyInstance(
                chrCls.getClassLoader(),
                new Class<?>[] { chrCls },
                new java.lang.reflect.InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("getClassInfo".equals(method.getName())) {
                            return objInfo;
                        }
                        return null;
                    }
                });
            combined = chrCls.getMethod("orElse", chrCls).invoke(combined, fallback);

            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
            Method vm = cfCls.getMethod("verify", byte[].class);
            return new Verifier24(cf, vm);
        }

        @SuppressWarnings("unchecked")
        List<VerifyError> verify(byte[] bytes) throws Exception {
            return (List<VerifyError>) verifyMethod.invoke(classFile, new Object[] { bytes });
        }
    }

    // -------------------------------------------------------------------------
    // 5. End-to-end runtime behavior against compiled synthetic 26.1.2 stubs
    // -------------------------------------------------------------------------

    private static void testEndToEndWithStubClasses(Path tmp) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            System.out.println("[MinecraftAdapter26Test] SKIP stub compilation (no javac on JRE)");
            return;
        }
        Path stubOut = tmp.resolve("stubs");
        Files.createDirectories(stubOut);
        compileStubs(compiler, stubOut);

        try (URLClassLoader stubCl = new URLClassLoader(
            new URL[] { stubOut.toUri().toURL() }, MinecraftAdapter26Test.class.getClassLoader())) {
            MockBackend backend = new MockBackend();
            backend.hooksMask = HostAbi.HOOK_VALID_MASK;
            final List<Long> firedHooks = new CopyOnWriteArrayList<Long>();
            final AtomicInteger terrainReturn = new AtomicInteger(0);
            final AtomicInteger inputReturn = new AtomicInteger(0);
            final AtomicInteger blockReturn = new AtomicInteger(0);
            final boolean[] writeCamOverride = new boolean[1];
            final float[] nextFovScale = new float[] { 1.0f };
            backend.onDispatch = new MockBackend.DispatchCallback() {
                @Override
                public int onDispatch(OffHeapRegion frame, long hookBit) {
                    firedHooks.add(Long.valueOf(hookBit));
                    if (hookBit == HostAbi.HOOK_TERRAIN_DRAW) {
                        int rv = terrainReturn.get();
                        if ((rv & HostAbi.OUT_CANCEL_EVENT) != 0) {
                            frame.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK,
                                frame.getByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK) & 0xFF);
                        }
                        return rv;
                    }
                    if (hookBit == HostAbi.HOOK_INPUT || hookBit == HostAbi.HOOK_ITEM_ACTION) {
                        return inputReturn.get();
                    }
                    if (hookBit == HostAbi.HOOK_BLOCK_BREAK || hookBit == HostAbi.HOOK_BLOCK_INTERACT) {
                        return blockReturn.get();
                    }
                    if (writeCamOverride[0]) {
                        frame.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 1);
                        frame.putDouble(HostAbi.HF_OUT_FREECAM_POS, 100.5d);
                        frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 8L, 72.25d);
                        frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 16L, -44.75d);
                        frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH, 135.0f);
                        frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L, -22.5f);
                        frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, nextFovScale[0]);
                        return HostAbi.OUT_CAMERA_OVERRIDE;
                    }
                    return 0;
                }
            };

            HostDiagRing diag = new HostDiagRing(1024, 0L);
            HostCoreRuntime rt = new HostCoreRuntime(
                backend, tmp.resolve("rt26"), HostAbi.MC_26_1_2, false, false, false,
                8192L, 8192L, 8192L, diag);
            rt.init(0L);
            MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
            ad.install();

            // Instantiate stub Minecraft 26.1.2 world & client graph.
            Object mc = stubCl.loadClass("net.minecraft.client.Minecraft").getConstructor().newInstance();
            Object gr = getField(mc, "gameRenderer");
            Object lr = getField(mc, "levelRenderer");
            Object cam = gr.getClass().getMethod("getMainCamera").invoke(gr);
            Object grs = gr.getClass().getMethod("getGameRenderState").invoke(gr);
            Object lrs = getField(grs, "levelRenderState");
            Object crs = getField(lrs, "cameraRenderState");
            Object dt = stubCl.loadClass("net.minecraft.client.DeltaTracker$Stub").getConstructor().newInstance();
            Object proj = stubCl.loadClass("net.minecraft.client.renderer.Projection").getConstructor().newInstance();
            Object sections = stubCl.loadClass("net.minecraft.client.renderer.chunk.ChunkSectionsToRender")
                .getConstructor().newInstance();
            Object gui = stubCl.loadClass("net.minecraft.client.gui.Gui").getConstructor().newInstance();
            Object win = mc.getClass().getMethod("getWindow").invoke(mc);

            // Init binds handles via SymbolTable and captures textures/viewport/targets.
            MinecraftAdapter26.onMinecraftInit(mc);
            OffHeapRegion frame = rt.hostFrame();
            checkEq(1920, frame.getInt(HostAbi.HF_FB_WIDTH), "fb width 1920");
            checkEq(1080, frame.getInt(HostAbi.HF_FB_HEIGHT), "fb height 1080");
            // InputDpiNormalizer normalizes HF_WIN_WIDTH/HEIGHT to physical framebuffer pixels.
            checkEq(1920, frame.getInt(HostAbi.HF_WIN_WIDTH), "normalized win width 1920");
            checkEq(1080, frame.getInt(HostAbi.HF_WIN_HEIGHT), "normalized win height 1080");
            InputDpiNormalizer.Viewport vpNorm = rt.inputNormalizer().getCurrentViewport();
            checkEq(960, vpNorm.rawWindowWidth, "raw window width 960");
            checkEq(540, vpNorm.rawWindowHeight, "raw window height 540");
            checkEq(2, vpNorm.intGuiScale, "gui scale 2");
            checkEq(17, frame.getInt(HostAbi.HF_MAIN_FBO_ID), "HF_MAIN_FBO_ID == 17");
            checkEq(21, frame.getInt(HostAbi.HF_MAIN_COLOR_TEX), "HF_MAIN_COLOR_TEX == 21");
            checkEq(22, frame.getInt(HostAbi.HF_MAIN_DEPTH_TEX), "HF_MAIN_DEPTH_TEX == 22");
            checkEq(33, ad.cachedTerrainAtlasTexId(), "initial terrain atlas == 33");
            checkEq(44, ad.cachedLightmapTexId(), "initial lightmap == 44");

            // ChunkSectionsToRender.renderGroup HEAD_VETO: allow vs veto, plus terrain atlas update to 77.
            terrainReturn.set(0);
            frame.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, 0);
            check(!MinecraftAdapter26.onTerrainDraw(sections, "OPAQUE", null), "terrain draw allowed");
            checkEq(77, frame.getInt(HostAbi.HF_TERRAIN_ATLAS_TEX), "HF_TERRAIN_ATLAS_TEX == 77");
            checkEq(44, frame.getInt(HostAbi.HF_LIGHTMAP_TEX_ID), "HF_LIGHTMAP_TEX_ID == 44");
            terrainReturn.set(HostAbi.OUT_CANCEL_EVENT);
            check(!MinecraftAdapter26.onTerrainDraw(sections, null, null), "null layer group fails open");
            check(MinecraftAdapter26.onTerrainDraw(sections, "OPAQUE", null), "terrain draw vetoed on matching draw mask");
            frame.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, 0);
            terrainReturn.set(0);

            // Render frame + LevelRenderer.renderLevel -> real depthFar, eyeInWater, modelView, viewProj.
            MinecraftAdapter26.onRunTickHead(mc, true);
            Object fogWater = stubCl.loadClass("net.minecraft.world.level.material.FogType").getField("WATER").get(null);
            setField(crs, "fogType", fogWater);
            setField(crs, "depthFar", Float.valueOf(512.0f));
            MinecraftAdapter26.onLevelRenderTail(lr, dt, crs, null, sections);
            check(Math.abs(frame.getFloat(HostAbi.HF_DEPTH_FAR) - 512.0f) < 1.0e-4f, "HF_DEPTH_FAR == 512");
            checkEq(RenderFrameSync.EYE_IN_WATER, frame.getInt(HostAbi.HF_EYE_IN_WATER), "HF_EYE_IN_WATER == WATER");
            float[] vp = rt.renderFrameSync().getViewProjCopy();
            float[] mv = rt.renderFrameSync().getModelViewCopy();
            check(Math.abs(mv[0] - 1.0f) < 1.0e-5f && Math.abs(mv[12] - 2.0f) < 1.0e-5f, "modelView captured");
            // Stub proj scales by 2 on diag; proj * mv -> vp[0]=2, vp[12]=4.
            check(Math.abs(vp[0] - 2.0f) < 1.0e-5f && Math.abs(vp[12] - 4.0f) < 1.0e-5f, "viewProj == proj * mv");
            check(frame.getFloat(HostAbi.HF_GBUFFER_MV_INV + 48L) == 0.0f, "mv inverse skipped when shaders off");
            int[] invProgs26 = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            invProgs26[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 1;
            rt.setGbufferShaderPrograms(true, invProgs26, 0, 0, 1024, 0, 0, 0);
            try {
                MinecraftAdapter26.onLevelRenderTail(lr, dt, crs, null, sections);
            } finally {
                rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
            }
            check(Math.abs(frame.getFloat(HostAbi.HF_GBUFFER_MV_INV + 48L) - (-2.0f)) < 1.0e-5f, "mv inverse written when shaders on");
            check(firedHooks.contains(Long.valueOf(HostAbi.HOOK_WORLD_RENDER_INSTANCED)), "HOOK_WORLD_RENDER_INSTANCED fired");
            check(firedHooks.contains(Long.valueOf(HostAbi.HOOK_WORLD_POST)), "HOOK_WORLD_POST fired");

            // Check LAVA and POWDER_SNOW fog types.
            Object fogLava = stubCl.loadClass("net.minecraft.world.level.material.FogType").getField("LAVA").get(null);
            setField(crs, "fogType", fogLava);
            MinecraftAdapter26.onCameraExtractRenderState(cam, crs, 0.5f);
            checkEq(RenderFrameSync.EYE_IN_LAVA, rt.renderFrameSync().getEyeInWater(), "EYE_IN_LAVA");
            Object fogSnow = stubCl.loadClass("net.minecraft.world.level.material.FogType").getField("POWDER_SNOW").get(null);
            setField(crs, "fogType", fogSnow);
            MinecraftAdapter26.onCameraExtractRenderState(cam, crs, 0.5f);
            checkEq(RenderFrameSync.EYE_IN_POWDER_SNOW, rt.renderFrameSync().getEyeInWater(), "EYE_IN_POWDER_SNOW");

            // OUT_CAMERA_OVERRIDE + FOV redirect.
            writeCamOverride[0] = true;
            nextFovScale[0] = 0.5f;
            MinecraftAdapter26.onClientTickHook(mc);
            check(rt.renderFrameSync().isCameraOverrideActive(), "camera override active");
            MinecraftAdapter26.onCameraUpdate(cam, dt);
            check(Math.abs(((Double) getField(cam, "lastSetX")).doubleValue() - 100.5d) < 1.0e-6d, "Camera.setPosition X");
            check(Math.abs(((Float) getField(cam, "lastSetYaw")).floatValue() - 135.0f) < 1.0e-4f, "Camera.setRotation yaw");
            MinecraftAdapter26.onExtractCamera(gr, dt, 0.5f, 0.5f);
            Object crsPos = getField(crs, "pos");
            check(Math.abs(((Double) getField(crsPos, "y")).doubleValue() - 72.25d) < 1.0e-6d, "CRS.pos.y overridden");
            MinecraftAdapter26.redirectSetupPerspective(proj, 0.05f, 512.0f, 80.0f, 1920.0f, 1080.0f);
            check(Math.abs(((Float) getField(proj, "lastFov")).floatValue() - 40.0f) < 1.0e-4f, "setupPerspective FOV scaled to 40");
            float fovOut = MinecraftAdapter26.redirectGetFov(cam);
            check(Math.abs(fovOut - 35.0f) < 1.0e-4f, "redirectGetFov scaled 70 -> 35");
            writeCamOverride[0] = false;
            nextFovScale[0] = 1.0f;
            frame.putInt(HostAbi.HF_OUT_FLAGS, 0);
            frame.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 0);
            frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, 1.0f);

            // Gui.extractRenderState -> HOOK_HUD_CACHE + onHud2d (no double fire on preFlip).
            int hudBefore = countHook(firedHooks, HostAbi.HOOK_HUD_2D);
            int cacheBefore = countHook(firedHooks, HostAbi.HOOK_HUD_CACHE);
            MinecraftAdapter26.onHudCachePre(gui, null, dt);
            MinecraftAdapter26.onGuiExtractTail(gui, null, dt);
            MinecraftAdapter26.onPreFlipFrame(mc);
            checkEq(cacheBefore + 1, countHook(firedHooks, HostAbi.HOOK_HUD_CACHE), "HOOK_HUD_CACHE fired once");
            checkEq(hudBefore + 1, countHook(firedHooks, HostAbi.HOOK_HUD_2D), "HOOK_HUD_2D fired once (no double fire)");
            MinecraftAdapter26.onRunTickTail(mc, true);

            // Input: keyPress, charTyped -> EV_CHAR, onMove, onButton, onScroll -> EV_SCROLL.
            drainRing(rt.rings().clientEvent);
            Object keyEv = stubCl.loadClass("net.minecraft.client.input.KeyEvent")
                .getConstructor(int.class, int.class, int.class).newInstance(65, 30, InputDpiNormalizer.MOD_SHIFT);
            check(!MinecraftAdapter26.onKeyPress(null, 1L, 1, keyEv), "keyPress allowed");
            check((frame.getLong(HostAbi.HF_KEY_BITMAP + 8L) & (1L << 1)) != 0L, "key 65 bit set");

            Object charEv = stubCl.loadClass("net.minecraft.client.input.CharacterEvent")
                .getConstructor(int.class).newInstance('A');
            check(!MinecraftAdapter26.onCharTyped(null, 1L, charEv), "charTyped allowed");

            // Invalid control codepoint ignored.
            Object badChar = stubCl.loadClass("net.minecraft.client.input.CharacterEvent")
                .getConstructor(int.class).newInstance(0x07);
            check(!MinecraftAdapter26.onCharTyped(null, 1L, badChar), "control char ignored");

            MinecraftAdapter26.onMouseMove(null, 1L, 200.0d, 100.0d);
            check(Math.abs(rt.inputNormalizer().getCurrentMouse().x - 400.0f) < 1.0e-3f, "DPI mouse X normalized 200->400");

            Object btnInfo = stubCl.loadClass("net.minecraft.client.input.MouseButtonInfo")
                .getConstructor(int.class, int.class).newInstance(0, InputDpiNormalizer.MOD_CTRL);
            check(!MinecraftAdapter26.onMouseButton(null, 1L, btnInfo, 1), "mouse button press allowed");
            checkEq(1, frame.getInt(HostAbi.HF_MOUSE_BUTTONS), "mouse button 0 bit set");

            inputReturn.set(HostAbi.OUT_CANCEL_EVENT);
            check(MinecraftAdapter26.onMouseScroll(null, 1L, 1.5d, -2.0d), "scroll vetoed when OUT_CANCEL_EVENT");
            inputReturn.set(0);

            List<int[]> clientEvs = drainEvents(rt.rings().clientEvent);
            check(hasEventKind(clientEvs, HostAbi.EV_KEY, 65), "EV_KEY 65 pushed");
            check(hasEventKind(clientEvs, HostAbi.EV_CHAR, 'A'), "EV_CHAR 'A' pushed");
            check(hasEventKind(clientEvs, HostAbi.EV_MOUSE_BTN, 0), "EV_MOUSE_BTN 0 pushed");
            check(hasEventKind(clientEvs, HostAbi.EV_SCROLL, Float.floatToIntBits(1.5f)), "EV_SCROLL dx=1.5 pushed");

            // Window focus/iconify (dynamicfps).
            final boolean[] lastWinState = new boolean[] { true, false };
            ad.setDynamicFpsListener(new MinecraftAdapter26.DynamicFpsListener() {
                @Override
                public void onWindowStateChanged(boolean focused, boolean iconified) {
                    lastWinState[0] = focused;
                    lastWinState[1] = iconified;
                }
            });
            MinecraftAdapter26.onWindowFocus(win, 1L, false);
            check(!ad.isWindowFocused() && ad.shouldThrottleRender(), "unfocused -> throttle");
            check("0".equals(backend.configs.get("window.focused")), "window.focused=0 forwarded");
            MinecraftAdapter26.onWindowIconify(win, 1L, true);
            check(ad.isWindowIconified() && lastWinState[1], "iconified tracked");
            MinecraftAdapter26.onWindowIconify(win, 1L, false);
            MinecraftAdapter26.onWindowFocus(win, 1L, true);
            check(!ad.shouldThrottleRender(), "focused + uniconified -> no throttle");

            // Multi-player PlayerInvSync across 3 online ServerPlayers (NOT get(0)!).
            Object srv = stubCl.loadClass("net.minecraft.server.MinecraftServer").getConstructor().newInstance();
            Object ow = srv.getClass().getMethod("overworld").invoke(srv);
            Object nether = getField(srv, "nether");
            Class<?> spCls = stubCl.loadClass("net.minecraft.server.level.ServerPlayer");
            Object p1 = spCls.getConstructor(int.class, String.class, stubCl.loadClass("net.minecraft.world.level.Level"),
                String.class, int.class, boolean.class).newInstance(101, "Alice", ow, "minecraft:stone", 12, false);
            Object p2 = spCls.getConstructor(int.class, String.class, stubCl.loadClass("net.minecraft.world.level.Level"),
                String.class, int.class, boolean.class).newInstance(202, "Bob", nether, "minecraft:diamond", 5, true);
            Object p3 = spCls.getConstructor(int.class, String.class, stubCl.loadClass("net.minecraft.world.level.Level"),
                String.class, int.class, boolean.class).newInstance(303, "Cara", ow, "minecraft:iron_ingot", 32, false);
            Object plist = srv.getClass().getMethod("getPlayerList").invoke(srv);
            @SuppressWarnings("unchecked")
            List<Object> rawPlayers = (List<Object>) plist.getClass().getMethod("getPlayers").invoke(plist);
            rawPlayers.add(p1);
            rawPlayers.add(p2);
            rawPlayers.add(p3);

            Object stoneItem = stubCl.loadClass("net.minecraft.world.item.Item").getConstructor(String.class).newInstance("minecraft:stone");
            long stoneHash = ad.registerItem("minecraft:stone", stoneItem);

            MinecraftAdapter26.onServerTickHook(srv, null);
            PlayerInvSync invSync = rt.playerInvSync();
            checkEq(3, invSync.playerCount(), "all 3 ServerPlayers synced");
            checkEq(12, invSync.getSlot(101L, 0).count(), "Alice slot 0 == 12");
            checkEq(5, invSync.getSlot(202L, 0).count(), "Bob slot 0 == 5");
            check(invSync.getSlot(202L, 0).metaId() != 0, "Bob patched stack interned non-zero metaId");
            checkEq(32, invSync.getSlot(303L, 0).count(), "Cara slot 0 == 32");
            checkEq(-1, invSync.getPlayerHeader(202L).dim(), "Bob dim == -1 (Nether)");

            // CMD_SET_PLAYER_SLOT targeting Cara (303) MUST NOT modify Alice (101).
            byte[] setSlotPayload = PlayerInvSync.encodeSetPlayerSlotCmd(2, 7, stoneHash, 303L, 0);
            byte[] setSlotRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_SET_PLAYER_SLOT, 0, setSlotPayload, 0, setSlotPayload.length);
            check(rt.rings().serverCmd.tryPush(setSlotRec, 0, setSlotRec.length), "push CMD_SET_PLAYER_SLOT");
            rt.drainServerCommands();
            Object p1Inv = p1.getClass().getMethod("getInventory").invoke(p1);
            Object p3Inv = p3.getClass().getMethod("getInventory").invoke(p3);
            checkEq(0, ((Integer) getField(p1Inv, "setCalls")).intValue(), "Alice untouched by Cara's command");
            checkEq(1, ((Integer) getField(p3Inv, "setCalls")).intValue(), "Cara inventory updated");

            // W8 #10: CMD_SET_PLAYER_SLOT with non-zero metaId (no applyComponents handle on stub) MUST reject with INV_META_REJECT!
            int bobMeta = invSync.getSlot(202L, 0).metaId();
            int rejectBefore26 = countDiag26(diag, "INV_META_REJECT");
            byte[] badMetaPayload = PlayerInvSync.encodeSetPlayerSlotCmd(2, 9, stoneHash, 303L, bobMeta);
            byte[] badMetaRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_SET_PLAYER_SLOT, 0, badMetaPayload, 0, badMetaPayload.length);
            check(rt.rings().serverCmd.tryPush(badMetaRec, 0, badMetaRec.length), "push bad-meta CMD_SET_PLAYER_SLOT");
            rt.drainServerCommands();
            checkEq(1, ((Integer) getField(p3Inv, "setCalls")).intValue(),
                "W8 #10 (26): cached patch w/o apply handle rejected (Cara untouched)");
            check(countDiag26(diag, "INV_META_REJECT") > rejectBefore26,
                "W8 #10 (26): INV_META_REJECT logged");

            // W8 #10: uncached unknown non-zero metaId also rejected with INV_META_REJECT.
            int unknownMeta = rt.componentBridge().internPatch(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present("minecraft:damage", new byte[] { 3 })));
            int rejectBefore26b = countDiag26(diag, "INV_META_REJECT");
            byte[] unkPayload = PlayerInvSync.encodeSetPlayerSlotCmd(2, 4, stoneHash, 303L, unknownMeta);
            byte[] unkRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_SET_PLAYER_SLOT, 0, unkPayload, 0, unkPayload.length);
            check(rt.rings().serverCmd.tryPush(unkRec, 0, unkRec.length), "push unknown-meta CMD_SET_PLAYER_SLOT");
            rt.drainServerCommands();
            checkEq(1, ((Integer) getField(p3Inv, "setCalls")).intValue(),
                "W8 #10 (26): unknown metaId rejected (Cara untouched)");
            check(countDiag26(diag, "INV_META_REJECT") > rejectBefore26b,
                "W8 #10 (26): INV_META_REJECT logged for unknown metaId");

            // W8 #7: ShaderGbufferBridge frame hooks on 26.1.2.
            int[] gbProgs26 = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            gbProgs26[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 26;
            rt.setGbufferShaderPrograms(true, gbProgs26, 3, 0, 1024, 0, 0, 0);
            ad.onFrameBegin(mc);
            check(rt.gbufferBridge().isInFrame(), "W8 #7 (26): gbuffer enters frame on onFrameBegin");
            ad.onFrameEnd(mc);
            check(!rt.gbufferBridge().isInFrame(), "W8 #7 (26): gbuffer exits frame on onFrameEnd");
            rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);

            // W8 OUT_SET_ANGLES: forwards HF_OUT_FREECAM_YAW_PITCH to player setYRot/setXRot/setYHeadRot (pitch clamped).
            frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH, 123.5f);
            frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L, -120.0f);
            frame.putInt(HostAbi.HF_OUT_FLAGS, frame.getInt(HostAbi.HF_OUT_FLAGS) | HostAbi.OUT_SET_ANGLES);
            writeCamOverride[0] = false;
            MinecraftAdapter26.onClientTickHook(mc);
            Object localPlayer = getField(mc, "player");
            check(Math.abs(((Float) getField(localPlayer, "yRot")).floatValue() - 123.5f) < 1.0e-4f,
                "W8 OUT_SET_ANGLES: player.yRot == 123.5");
            check(Math.abs(((Float) getField(localPlayer, "xRot")).floatValue() - (-90.0f)) < 1.0e-4f,
                "W8 OUT_SET_ANGLES: player.xRot clamped to -90.0");
            check(Math.abs(((Float) getField(localPlayer, "yHeadRot")).floatValue() - 123.5f) < 1.0e-4f,
                "W8 OUT_SET_ANGLES: player.yHeadRot == 123.5");
            checkEq(0, frame.getInt(HostAbi.HF_OUT_FLAGS) & HostAbi.OUT_SET_ANGLES,
                "W8 OUT_SET_ANGLES: bit cleared from HF_OUT_FLAGS");

            // Player leave removes Bob only.
            rawPlayers.remove(p2);
            MinecraftAdapter26.onPlayerLeaveHook(plist, p2);
            checkEq(2, invSync.playerCount(), "2 players remain after Bob leaves");
            check(!invSync.hasPlayer(202L), "Bob removed");
            check(invSync.hasPlayer(101L) && invSync.hasPlayer(303L), "Alice & Cara remain");

            // WorldEventGate: destroyBlock passive suppression + veto + client drop + useItemOn redirect.
            Class<?> bpCls = stubCl.loadClass("net.minecraft.core.BlockPos");
            Object pos = bpCls.getConstructor(int.class, int.class, int.class).newInstance(10, 64, -20);
            Object gm = stubCl.loadClass("net.minecraft.server.level.ServerPlayerGameMode")
                .getConstructor(spCls, stubCl.loadClass("net.minecraft.server.level.ServerLevel"))
                .newInstance(p1, ow);
            long dispatchedBefore = rt.worldEventGate().dispatchedCount();
            check(!MinecraftAdapter26.onDestroyBlockHead(gm, pos), "destroyBlock allowed");
            check(rt.worldEventGate().isInPlayerDestroy(), "enterPlayerDestroy active");
            MinecraftAdapter26.onBlockStateChange(ow, pos, null, null);
            checkEq(dispatchedBefore + 1L, rt.worldEventGate().dispatchedCount(), "nested passive removal suppressed");
            MinecraftAdapter26.onDestroyBlockTail(gm, pos);
            check(!rt.worldEventGate().isInPlayerDestroy(), "exitPlayerDestroy restored");

            // Vetoed destroyBlock returns true and does not enter destroy depth.
            blockReturn.set(HostAbi.OUT_CANCEL_EVENT);
            Object pos2 = bpCls.getConstructor(int.class, int.class, int.class).newInstance(11, 64, -20);
            check(MinecraftAdapter26.onDestroyBlockHead(gm, pos2), "destroyBlock vetoed");
            check(!rt.worldEventGate().isInPlayerDestroy(), "vetoed destroyBlock did not enter depth");

            // Client-side level.setBlock dropped.
            Object clientLvl = stubCl.loadClass("net.minecraft.client.multiplayer.ClientLevel").getConstructor().newInstance();
            long droppedClientBefore = rt.worldEventGate().droppedClientCount();
            MinecraftAdapter26.onBlockStateChange(clientLvl, pos2, null, null);
            checkEq(droppedClientBefore + 1L, rt.worldEventGate().droppedClientCount(), "client block event dropped");

            // redirectUseItemOn returns non-null CONSUME / FAIL / delegates.
            Object hit = stubCl.loadClass("net.minecraft.world.phys.BlockHitResult")
                .getConstructor(bpCls).newInstance(pos2);
            Object resConsume = stubCl.loadClass("net.minecraft.world.InteractionResult").getField("CONSUME").get(null);
            Object resFail = stubCl.loadClass("net.minecraft.world.InteractionResult").getField("FAIL").get(null);
            Object resSuccess = stubCl.loadClass("net.minecraft.world.InteractionResult").getField("SUCCESS").get(null);
            blockReturn.set(HostAbi.OUT_CANCEL_INTERACT);
            check(MinecraftAdapter26.redirectUseItemOn(gm, p1, ow, null, null, hit) == resConsume,
                "redirectUseItemOn OUT_CANCEL_INTERACT -> CONSUME");
            blockReturn.set(HostAbi.OUT_CANCEL_EVENT);
            Object pos3 = bpCls.getConstructor(int.class, int.class, int.class).newInstance(12, 64, -20);
            Object hit3 = stubCl.loadClass("net.minecraft.world.phys.BlockHitResult").getConstructor(bpCls).newInstance(pos3);
            check(MinecraftAdapter26.redirectUseItemOn(gm, p1, ow, null, null, hit3) == resFail,
                "redirectUseItemOn OUT_CANCEL_EVENT -> FAIL");
            blockReturn.set(0);
            Object pos4 = bpCls.getConstructor(int.class, int.class, int.class).newInstance(13, 64, -20);
            Object hit4 = stubCl.loadClass("net.minecraft.world.phys.BlockHitResult").getConstructor(bpCls).newInstance(pos4);
            check(MinecraftAdapter26.redirectUseItemOn(gm, p1, ow, null, null, hit4) == resSuccess,
                "redirectUseItemOn allowed -> delegates to real useItemOn");

            // Leaked destroyDepth recovers on next server tick.
            rt.worldEventGate().enterPlayerDestroy();
            MinecraftAdapter26.onServerTickHook(srv, null);
            check(!rt.worldEventGate().isInPlayerDestroy(), "server tick recovers leaked destroyDepth");

            // CMD_SET_BLOCK (v2 20 B + stateMeta in flags + trailing UTF-8 id) to Nether (dim=-1).
            final List<String> resolvedBlocks = new ArrayList<String>();
            ad.setBlockStateResolver(new MinecraftAdapter26.BlockStateResolver() {
                @Override
                public Object resolve(int dim, int defId, int stateMeta, String blockId) {
                    resolvedBlocks.add(dim + ":" + defId + ":" + stateMeta + ":" + blockId);
                    try {
                        return stubCl.loadClass("net.minecraft.world.level.block.state.BlockState")
                            .getConstructor(int.class).newInstance(defId * 100 + stateMeta);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            });
            byte[] idBytes = "marrow:furnace".getBytes(StandardCharsets.UTF_8);
            ByteBuffer sb = ByteBuffer.allocate(20 + idBytes.length).order(ByteOrder.LITTLE_ENDIAN);
            sb.putInt(-1).putInt(3).putInt(70).putInt(-9).putInt(42).put(idBytes);
            byte[] sbRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 5, sb.array(), 0, sb.capacity());
            check(rt.rings().serverCmd.tryPush(sbRec, 0, sbRec.length), "push CMD_SET_BLOCK");

            // CMD_BLOCK_BATCH (v2 16 B header + 2 * 16 B BlockEdit) to Overworld (dim=0), visualOnly flag=1.
            ByteBuffer bb = ByteBuffer.allocate(16 + 32).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0).putInt(2).putInt(1).putInt(0);
            bb.putLong(WorldEventGate.packBlockPos(1, 2, 3)).putInt(7).putShort((short) 0x0203).putShort((short) 0);
            bb.putLong(WorldEventGate.packBlockPos(-4, 5, -6)).putInt(9).putShort((short) 6).putShort((short) 15);
            byte[] bbRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_BLOCK_BATCH, 0, bb.array(), 0, bb.capacity());
            check(rt.rings().serverCmd.tryPush(bbRec, 0, bbRec.length), "push CMD_BLOCK_BATCH");
            rt.drainServerCommands();
            check(resolvedBlocks.contains("-1:42:5:marrow:furnace"), "CMD_SET_BLOCK resolved dim=-1 meta=5");
            check(resolvedBlocks.contains("0:7:515:null"), "CMD_BLOCK_BATCH[0] resolved dim=0 def=7 16-bit meta");
            check(resolvedBlocks.contains("0:9:6:null"), "CMD_BLOCK_BATCH[1] resolved dim=0 def=9 meta=6");
            checkEq(1, ((Integer) getField(nether, "setBlockCalls")).intValue(), "Nether setBlock called once");
            checkEq(2, ((Integer) getField(ow, "setBlockCalls")).intValue(), "Overworld setBlock called twice");
            checkEq(2, ((Integer) getField(ow, "lastFlags")).intValue(), "visualOnly batch passed update flag 2");

            // CMD_BLOCK_BATCH with overflowing count logs AD26_CMD_BATCH_BOUNDS instead of throwing.
            long diagBefore = diag.totalRecorded();
            ByteBuffer badBatch = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            badBatch.putInt(0).putInt(999).putInt(0).putInt(0);
            byte[] badBatchRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_BLOCK_BATCH, 0, badBatch.array(), 0, 16);
            check(rt.rings().serverCmd.tryPush(badBatchRec, 0, badBatchRec.length), "push malformed CMD_BLOCK_BATCH");
            // CMD_SET_BLOCK with stateId=0, stateMeta=0 removes block.
            ByteBuffer airBuf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
            airBuf.putInt(0).putInt(1).putInt(2).putInt(3).putInt(0);
            byte[] airRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, airBuf.array(), 0, 20);
            check(rt.rings().serverCmd.tryPush(airRec, 0, airRec.length), "push air CMD_SET_BLOCK");
            rt.drainServerCommands();
            check(diag.totalRecorded() > diagBefore, "malformed CMD_BLOCK_BATCH logged to HostDiagRing");
            checkEq(3, ((Integer) getField(ow, "setBlockCalls")).intValue(), "air CMD_SET_BLOCK invoked removeBlock");

            // Issue #23: tagged mod block IDs never collide with vanilla global BlockState IDs.
            {
                ad.setBlockStateResolver(null);
                Object modBlk = stubCl.loadClass("net.minecraft.world.level.block.Block")
                    .getConstructor(int.class).newInstance(Integer.valueOf(900));
                @SuppressWarnings("unchecked")
                java.util.concurrent.ConcurrentHashMap<Integer, Object> byDef =
                    (java.util.concurrent.ConcurrentHashMap<Integer, Object>)
                        HostSuite.privateField(MinecraftAdapter26.class, "registeredBlocksByDef").get(ad);
                byDef.put(Integer.valueOf(0), modBlk);
                @SuppressWarnings("unchecked")
                List<Integer> codes = (List<Integer>) getField(ow, "placedCodes");
                codes.clear();
                int missBefore = 0;
                for (HostDiagRing.Entry de : diag.snapshot()) {
                    if ("AD26_MOD_BLOCK_DEF_MISS".equals(de.code())) {
                        missBefore++;
                    }
                }
                int[] singleIds = new int[] {
                    1,
                    HostCoreRuntime.MOD_BLOCK_STATE_BIT | 0,
                    HostCoreRuntime.MOD_BLOCK_STATE_BIT | 99,
                    0x80000001
                };
                for (int si = 0; si < singleIds.length; si++) {
                    ByteBuffer buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
                    buf.putInt(0).putInt(10 + si).putInt(64).putInt(10).putInt(singleIds[si]);
                    byte[] rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, buf.array(), 0, 20);
                    check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "push #23 CMD_SET_BLOCK " + si);
                }
                ByteBuffer mix = ByteBuffer.allocate(16 + 48).order(ByteOrder.LITTLE_ENDIAN);
                mix.putInt(0).putInt(3).putInt(0).putInt(0);
                mix.putLong(WorldEventGate.packBlockPos(20, 64, 20)).putInt(1).putShort((short) 0).putShort((short) 0);
                mix.putLong(WorldEventGate.packBlockPos(21, 64, 20)).putInt(HostCoreRuntime.MOD_BLOCK_STATE_BIT | 0).putShort((short) 0).putShort((short) 0);
                mix.putLong(WorldEventGate.packBlockPos(22, 64, 20)).putInt(HostCoreRuntime.MOD_BLOCK_STATE_BIT | 100).putShort((short) 0).putShort((short) 0);
                byte[] mixRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_BLOCK_BATCH, 0, mix.array(), 0, mix.capacity());
                check(rt.rings().serverCmd.tryPush(mixRec, 0, mixRec.length), "push #23 CMD_BLOCK_BATCH");
                rt.drainServerCommands();
                checkEq(4, codes.size(), "26 #23: only valid vanilla + mod placements ran");
                checkEq(1, codes.get(0).intValue(), "26 #23: CMD_SET_BLOCK stateId=1 -> vanilla 1");
                checkEq(900, codes.get(1).intValue(), "26 #23: CMD_SET_BLOCK tagged def 0 -> mod 900");
                checkEq(1, codes.get(2).intValue(), "26 #23: CMD_BLOCK_BATCH stateId=1 -> vanilla 1");
                checkEq(900, codes.get(3).intValue(), "26 #23: CMD_BLOCK_BATCH tagged def 0 -> mod 900");
                int missAfter = 0;
                for (HostDiagRing.Entry de : diag.snapshot()) {
                    if ("AD26_MOD_BLOCK_DEF_MISS".equals(de.code())) {
                        missAfter++;
                    }
                }
                checkEq(missBefore + 2, missAfter, "26 #23: missing mod defIds 99 and 100 logged AD26_MOD_BLOCK_DEF_MISS");
                byDef.remove(Integer.valueOf(0));
            }

            // Escape latch: consumed press suppresses repeat and clears on release.
            Object escEv = stubCl.loadClass("net.minecraft.client.input.KeyEvent")
                .getConstructor(int.class, int.class, int.class)
                .newInstance(InputDpiNormalizer.KEY_ESCAPE, 1, 0);
            inputReturn.set(HostAbi.OUT_CANCEL_EVENT);
            check(MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_PRESS, escEv),
                "Escape press cancelled");
            inputReturn.set(0);
            check(MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_REPEAT, escEv),
                "Escape repeat suppressed by latch");
            check(!MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_RELEASE, escEv),
                "Escape release clears latch");
            check(!rt.inputNormalizer().isEscapeConsumedThisPress(), "Escape latch cleared after release");

            // Layered Escape: cancelled press keeps marrowScreenOpen open; uncancelled press closes it.
            ad.onOpenScreen(0, 12, 0, 0L, true);
            check(ad.isMarrowScreenOpen(), "26 marrowScreenOpen opened for layered Escape");
            inputReturn.set(HostAbi.OUT_CANCEL_EVENT);
            check(MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_PRESS, escEv),
                "26 cancelled Escape press vetoes vanilla");
            check(ad.isMarrowScreenOpen(), "26 cancelled Escape press keeps marrowScreenOpen open");
            inputReturn.set(0);
            MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_RELEASE, escEv);
            check(MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_PRESS, escEv),
                "26 uncancelled Escape press vetoes vanilla while closing marrow screen");
            check(!ad.isMarrowScreenOpen(), "26 uncancelled Escape press closes marrowScreenOpen");
            MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_RELEASE, escEv);

            // Custom payload dispatch + world load/save hooks.
            final AtomicInteger payloadCalls = new AtomicInteger();
            ad.setCustomPayloadListener(new MinecraftAdapter26.CustomPayloadListener() {
                @Override
                public void onCustomPayload(Object listener, Object player, String channelId, Object payload) {
                    payloadCalls.incrementAndGet();
                }
            });
            int netBefore = countHook(firedHooks, HostAbi.HOOK_NET_C2S);
            MinecraftAdapter26.onCustomPayload(null, null);
            checkEq(1, payloadCalls.get(), "CustomPayloadListener invoked");
            checkEq(netBefore + 1, countHook(firedHooks, HostAbi.HOOK_NET_C2S), "HOOK_NET_C2S fired");
            int loadBefore = countHook(firedHooks, HostAbi.HOOK_WORLD_LOAD);
            int saveBefore = countHook(firedHooks, HostAbi.HOOK_WORLD_SAVE);
            MinecraftAdapter26.onServerLoadLevel(srv);
            MinecraftAdapter26.onSaveEverything(srv, false, true, false);
            checkEq(loadBefore + 1, countHook(firedHooks, HostAbi.HOOK_WORLD_LOAD), "HOOK_WORLD_LOAD fired");
            checkEq(saveBefore + 1, countHook(firedHooks, HostAbi.HOOK_WORLD_SAVE), "HOOK_WORLD_SAVE fired");

            // CMD_MARK_SECTION_DIRTY (12 B) and CMD_DIRTY_CHUNK (16 B).
            ByteBuffer msd = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            msd.putInt(4).putInt(-2).putInt(9);
            byte[] msdRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_MARK_SECTION_DIRTY, 0, msd.array(), 0, 12);
            check(rt.rings().clientCmd.tryPush(msdRec, 0, msdRec.length), "push CMD_MARK_SECTION_DIRTY");
            rt.drainClientCommands();
            check("4,-2,9".equals(getField(lr, "lastDirty")), "LevelRenderer.setSectionDirty(4,-2,9) invoked");
            ByteBuffer dc = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            dc.putInt(0).putInt(32).putInt(-16).putInt(48);
            byte[] dcRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_DIRTY_CHUNK, 0, dc.array(), 0, 16);
            check(rt.rings().clientCmd.tryPush(dcRec, 0, dcRec.length), "push CMD_DIRTY_CHUNK");
            rt.drainClientCommands();
            check("N:2,-1,3".equals(getField(lr, "lastDirty")), "LevelRenderer.setSectionDirtyWithNeighbors(2,-1,3)");

            // BuiltInRegistries.bootStrap content registration (idempotent).
            final AtomicInteger regCount = new AtomicInteger();
            ad.setContentRegistrationListener(new MinecraftAdapter26.ContentRegistrationListener() {
                @Override
                public void onRegisterContent(HostCoreRuntime runtime, ClassLoader loader) {
                    regCount.incrementAndGet();
                }
            });
            MinecraftAdapter26.onRegisterContentHook();
            MinecraftAdapter26.onRegisterContentHook();
            checkEq(1, regCount.get(), "content registration fires once");

            // ModelManager reload/apply + FogRenderer computeFogColor blend.
            MinecraftAdapter26.onModelReloadBegin(null);
            MinecraftAdapter26.onModelApplyTail(null, null);
            Object fogVec = stubCl.loadClass("org.joml.Vector4f").getConstructor().newInstance();
            MarrowBridge.fogOverrideRgba = 0xFF0000FF; // opaque red
            MinecraftAdapter26.onComputeFogColor(null, null, 0.0f, null, 8, 0.0f, fogVec);
            check(Math.abs(((Float) getField(fogVec, "x")).floatValue() - 1.0f) < 1.0e-3f, "fog R blended to 1.0");
            check(Math.abs(((Float) getField(fogVec, "y")).floatValue() - 0.0f) < 1.0e-3f, "fog G blended to 0.0");
            MarrowBridge.fogOverrideRgba = 0;

            // Uninstalled redirect fallback delegates cleanly without active adapter.
            ad.uninstall();
            MinecraftAdapter26.redirectSetupPerspective(proj, 0.05f, 256.0f, 90.0f, 800.0f, 600.0f);
            check(Math.abs(((Float) getField(proj, "lastFov")).floatValue() - 90.0f) < 1.0e-4f, "fallback setupPerspective passes 90");
            check(MinecraftAdapter26.redirectUseItemOn(gm, p1, ow, null, null, hit4) == resSuccess, "fallback useItemOn works");

            rt.uninstallFromBridge();
            rt.shutdown();
        }
    }

    private static void compileStubs(JavaCompiler compiler, Path outDir) throws IOException {
        Map<String, String> srcs = new LinkedHashMap<String, String>();
        srcs.put("org.joml.Matrix4fc",
            "package org.joml; public interface Matrix4fc { float[] get(float[] dest); }");
        srcs.put("org.joml.Matrix4f",
            "package org.joml; public class Matrix4f implements Matrix4fc {\n"
                + "  public final float[] m = new float[16];\n"
                + "  public Matrix4f() { m[0]=1; m[5]=1; m[10]=1; m[15]=1; }\n"
                + "  public float[] get(float[] d) { System.arraycopy(m, 0, d, 0, 16); return d; }\n"
                + "}");
        srcs.put("org.joml.Vector4f",
            "package org.joml; public class Vector4f { public float x=0, y=1, z=1, w=1; }");
        srcs.put("com.mojang.blaze3d.opengl.DirectStateAccess",
            "package com.mojang.blaze3d.opengl; public class DirectStateAccess {}");
        srcs.put("com.mojang.blaze3d.systems.GpuDevice",
            "package com.mojang.blaze3d.systems; public interface GpuDevice {}");
        srcs.put("com.mojang.blaze3d.opengl.GlDevice",
            "package com.mojang.blaze3d.opengl; import com.mojang.blaze3d.systems.GpuDevice;\n"
                + "public class GlDevice implements GpuDevice {\n"
                + "  public DirectStateAccess directStateAccess() { return new DirectStateAccess(); }\n"
                + "}");
        srcs.put("com.mojang.blaze3d.systems.RenderSystem",
            "package com.mojang.blaze3d.systems; import com.mojang.blaze3d.opengl.GlDevice;\n"
                + "public class RenderSystem {\n"
                + "  private static final GlDevice DEV = new GlDevice();\n"
                + "  public static GpuDevice tryGetDevice() { return DEV; }\n"
                + "}");
        srcs.put("com.mojang.blaze3d.textures.GpuTexture",
            "package com.mojang.blaze3d.textures; public abstract class GpuTexture {}");
        srcs.put("com.mojang.blaze3d.opengl.GlTexture",
            "package com.mojang.blaze3d.opengl; import com.mojang.blaze3d.textures.GpuTexture;\n"
                + "public class GlTexture extends GpuTexture {\n"
                + "  private final int id; private final int fbo;\n"
                + "  public GlTexture(int id, int fbo) { this.id = id; this.fbo = fbo; }\n"
                + "  public int glId() { return id; }\n"
                + "  public int getFbo(DirectStateAccess dsa, GpuTexture dep) { return fbo; }\n"
                + "}");
        srcs.put("com.mojang.blaze3d.textures.GpuTextureView",
            "package com.mojang.blaze3d.textures; public class GpuTextureView {\n"
                + "  private final GpuTexture t; public GpuTextureView(GpuTexture t) { this.t = t; }\n"
                + "  public GpuTexture texture() { return t; }\n"
                + "}");
        srcs.put("com.mojang.blaze3d.pipeline.RenderTarget",
            "package com.mojang.blaze3d.pipeline;\n"
                + "import com.mojang.blaze3d.opengl.GlTexture; import com.mojang.blaze3d.textures.GpuTexture;\n"
                + "public class RenderTarget {\n"
                + "  public int width=1920, height=1080;\n"
                + "  private final GpuTexture col = new GlTexture(21, 17), dep = new GlTexture(22, 0);\n"
                + "  public GpuTexture getColorTexture() { return col; }\n"
                + "  public GpuTexture getDepthTexture() { return dep; }\n"
                + "}");
        srcs.put("com.mojang.blaze3d.platform.Window",
            "package com.mojang.blaze3d.platform; public class Window {\n"
                + "  public int getWidth() { return 1920; } public int getHeight() { return 1080; }\n"
                + "  public int getScreenWidth() { return 960; } public int getScreenHeight() { return 540; }\n"
                + "  public int getGuiScale() { return 2; }\n"
                + "}");
        srcs.put("net.minecraft.resources.Identifier",
            "package net.minecraft.resources; public class Identifier {\n"
                + "  private final String s; public Identifier(String s) { this.s = s; }\n"
                + "  public static Identifier tryParse(String s) { return new Identifier(s); }\n"
                + "  public String toString() { return s; }\n"
                + "}");
        srcs.put("net.minecraft.resources.ResourceKey",
            "package net.minecraft.resources; public class ResourceKey<T> {\n"
                + "  private final Identifier id; public ResourceKey(Identifier id) { this.id = id; }\n"
                + "  public Identifier identifier() { return id; }\n"
                + "}");
        srcs.put("net.minecraft.core.BlockPos",
            "package net.minecraft.core; public class BlockPos {\n"
                + "  public final int x, y, z;\n"
                + "  public BlockPos(int x, int y, int z) { this.x=x; this.y=y; this.z=z; }\n"
                + "  public long asLong() { return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL); }\n"
                + "}");
        srcs.put("net.minecraft.core.Direction",
            "package net.minecraft.core; public enum Direction { DOWN, UP, NORTH, SOUTH, WEST, EAST;\n"
                + "  public int get3DDataValue() { return ordinal(); }\n"
                + "}");
        srcs.put("net.minecraft.core.Registry",
            "package net.minecraft.core; import net.minecraft.resources.Identifier; import java.util.*;\n"
                + "public interface Registry<T> {\n"
                + "  boolean containsKey(Identifier id); Object getValue(Identifier id); Identifier getKey(Object v);\n"
                + "}");
        srcs.put("net.minecraft.core.DefaultedRegistry",
            "package net.minecraft.core; public interface DefaultedRegistry<T> extends Registry<T> {}");
        srcs.put("net.minecraft.core.component.DataComponentPatch",
            "package net.minecraft.core.component; public class DataComponentPatch {\n"
                + "  public static final DataComponentPatch EMPTY = new DataComponentPatch(true, \"\");\n"
                + "  private final boolean empty; private final String tag;\n"
                + "  public DataComponentPatch(boolean e, String t) { this.empty=e; this.tag=t; }\n"
                + "  public boolean isEmpty() { return empty; }\n"
                + "  public String toString() { return tag; }\n"
                + "}");
        srcs.put("net.minecraft.world.phys.Vec3",
            "package net.minecraft.world.phys; public class Vec3 {\n"
                + "  public final double x, y, z;\n"
                + "  public Vec3(double x, double y, double z) { this.x=x; this.y=y; this.z=z; }\n"
                + "}");
        srcs.put("net.minecraft.world.phys.BlockHitResult",
            "package net.minecraft.world.phys; import net.minecraft.core.*;\n"
                + "public class BlockHitResult {\n"
                + "  private final BlockPos pos; public BlockHitResult(BlockPos p) { this.pos=p; }\n"
                + "  public BlockPos getBlockPos() { return pos; }\n"
                + "  public Direction getDirection() { return Direction.UP; }\n"
                + "}");
        srcs.put("net.minecraft.world.InteractionHand",
            "package net.minecraft.world; public enum InteractionHand { MAIN_HAND, OFF_HAND }");
        srcs.put("net.minecraft.world.InteractionResult",
            "package net.minecraft.world; public enum InteractionResult { SUCCESS, CONSUME, FAIL, PASS }");
        srcs.put("net.minecraft.world.level.ItemLike",
            "package net.minecraft.world.level; public interface ItemLike {}");
        srcs.put("net.minecraft.world.level.GameType",
            "package net.minecraft.world.level; public enum GameType { SURVIVAL, CREATIVE;\n"
                + "  public int getId() { return ordinal(); }\n"
                + "}");
        srcs.put("net.minecraft.world.level.material.FogType",
            "package net.minecraft.world.level.material; public enum FogType { LAVA, WATER, POWDER_SNOW, ATMOSPHERIC, NONE }");
        srcs.put("net.minecraft.world.level.storage.LevelResource",
            "package net.minecraft.world.level.storage; public class LevelResource {\n"
                + "  public static final LevelResource ROOT = new LevelResource();\n"
                + "}");
        srcs.put("net.minecraft.world.level.block.state.BlockBehaviour",
            "package net.minecraft.world.level.block.state; import net.minecraft.world.level.block.Block;\n"
                + "public class BlockBehaviour {\n"
                + "  public static class BlockStateBase {\n"
                + "    public final int code; public BlockStateBase(int c) { this.code=c; }\n"
                + "    public Block getBlock() { return null; }\n"
                + "    public boolean isAir() { return code == 0; }\n"
                + "  }\n"
                + "}");
        srcs.put("net.minecraft.world.level.block.state.BlockState",
            "package net.minecraft.world.level.block.state;\n"
                + "public class BlockState extends BlockBehaviour.BlockStateBase {\n"
                + "  public BlockState(int c) { super(c); }\n"
                + "}");
        srcs.put("net.minecraft.world.level.block.state.StateDefinition",
            "package net.minecraft.world.level.block.state; public class StateDefinition {}");
        srcs.put("net.minecraft.world.level.block.Block",
            "package net.minecraft.world.level.block; import net.minecraft.world.level.block.state.*;\n"
                + "public class Block {\n"
                + "  private final int defaultCode;\n"
                + "  public Block() { this(1); }\n"
                + "  public Block(int c) { this.defaultCode = c; }\n"
                + "  public static BlockState stateById(int id) { return id > 0 && id < 1000 ? new BlockState(id) : null; }\n"
                + "  public BlockState defaultBlockState() { return new BlockState(defaultCode); }\n"
                + "  public StateDefinition getStateDefinition() { return null; }\n"
                + "}");
        srcs.put("net.minecraft.world.level.ChunkPos",
            "package net.minecraft.world.level; public class ChunkPos { public int x() { return 0; } public int z() { return 0; } }");
        srcs.put("net.minecraft.world.level.chunk.ChunkAccess",
            "package net.minecraft.world.level.chunk; import net.minecraft.world.level.ChunkPos;\n"
                + "public class ChunkAccess { public ChunkPos getPos() { return new ChunkPos(); } }");
        srcs.put("net.minecraft.world.level.Level",
            "package net.minecraft.world.level;\n"
                + "import net.minecraft.core.BlockPos; import net.minecraft.resources.*;\n"
                + "import net.minecraft.world.level.block.state.BlockState;\n"
                + "public class Level {\n"
                + "  public static final ResourceKey<Level> OVERWORLD = new ResourceKey<>(new Identifier(\"minecraft:overworld\"));\n"
                + "  public static final ResourceKey<Level> NETHER = new ResourceKey<>(new Identifier(\"minecraft:the_nether\"));\n"
                + "  public static final ResourceKey<Level> END = new ResourceKey<>(new Identifier(\"minecraft:the_end\"));\n"
                + "  private final boolean client; private final ResourceKey<Level> dim;\n"
                + "  public int setBlockCalls; public int lastFlags; public final java.util.List<Integer> placedCodes = new java.util.ArrayList<Integer>();\n"
                + "  public Level(boolean c, ResourceKey<Level> d) { this.client=c; this.dim=d; }\n"
                + "  public boolean isClientSide() { return client; }\n"
                + "  public ResourceKey<Level> dimension() { return dim; }\n"
                + "  public BlockState getBlockState(BlockPos p) { return new BlockState(1); }\n"
                + "  public boolean setBlock(BlockPos p, BlockState s, int f) { setBlockCalls++; lastFlags=f; placedCodes.add(Integer.valueOf(s != null ? s.code : -1)); return true; }\n"
                + "  public boolean removeBlock(BlockPos p, boolean m) { setBlockCalls++; return true; }\n"
                + "  public long getDefaultClockTime() { return 1200L; }\n"
                + "  public float getRainLevel(float pt) { return 0.25f; }\n"
                + "  public float getThunderLevel(float pt) { return 0.0f; }\n"
                + "}");
        srcs.put("net.minecraft.server.level.ServerLevel",
            "package net.minecraft.server.level; import net.minecraft.world.level.Level;\n"
                + "import net.minecraft.resources.ResourceKey; import net.minecraft.server.MinecraftServer;\n"
                + "public class ServerLevel extends Level {\n"
                + "  private final MinecraftServer srv;\n"
                + "  public ServerLevel(MinecraftServer s, ResourceKey<Level> d) { super(false, d); this.srv=s; }\n"
                + "  public MinecraftServer getServer() { return srv; }\n"
                + "}");
        srcs.put("net.minecraft.client.multiplayer.ClientLevel",
            "package net.minecraft.client.multiplayer; import net.minecraft.world.level.Level;\n"
                + "public class ClientLevel extends Level { public ClientLevel() { super(true, OVERWORLD); } }");
        srcs.put("net.minecraft.world.item.ItemInstance",
            "package net.minecraft.world.item; public interface ItemInstance { default int getMaxStackSize() { return 64; } }");
        srcs.put("net.minecraft.world.item.Item",
            "package net.minecraft.world.item; import net.minecraft.world.level.ItemLike;\n"
                + "public class Item implements ItemLike {\n"
                + "  public final String id; public Item(String id) { this.id=id; }\n"
                + "  public int getDefaultMaxStackSize() { return 64; }\n"
                + "}");
        srcs.put("net.minecraft.world.item.ItemStack",
            "package net.minecraft.world.item;\n"
                + "import net.minecraft.core.component.DataComponentPatch; import net.minecraft.world.level.ItemLike;\n"
                + "public class ItemStack implements ItemInstance {\n"
                + "  public static final ItemStack EMPTY = new ItemStack();\n"
                + "  private final Item item; private int count; private final DataComponentPatch patch;\n"
                + "  private ItemStack() { this.item=null; this.count=0; this.patch=DataComponentPatch.EMPTY; }\n"
                + "  public ItemStack(ItemLike i, int c) { this(i, c, DataComponentPatch.EMPTY); }\n"
                + "  public ItemStack(ItemLike i, int c, DataComponentPatch p) { this.item=(Item)i; this.count=c; this.patch=p; }\n"
                + "  public boolean isEmpty() { return item == null || count <= 0; }\n"
                + "  public Item getItem() { return item; }\n"
                + "  public int getCount() { return count; }\n"
                + "  public DataComponentPatch getComponentsPatch() { return patch; }\n"
                + "}");
        srcs.put("net.minecraft.core.registries.BuiltInRegistries",
            "package net.minecraft.core.registries; import net.minecraft.core.*;\n"
                + "import net.minecraft.resources.Identifier; import net.minecraft.world.item.Item;\n"
                + "import net.minecraft.world.level.block.Block;\n"
                + "public class BuiltInRegistries {\n"
                + "  public static final DefaultedRegistry<Item> ITEM = new DefaultedRegistry<Item>() {\n"
                + "    public boolean containsKey(Identifier id) { return true; }\n"
                + "    public Object getValue(Identifier id) { return new Item(id.toString()); }\n"
                + "    public Identifier getKey(Object v) { return new Identifier(((Item)v).id); }\n"
                + "  };\n"
                + "  public static final DefaultedRegistry<Block> BLOCK = new DefaultedRegistry<Block>() {\n"
                + "    public boolean containsKey(Identifier id) { return false; }\n"
                + "    public Object getValue(Identifier id) { return null; }\n"
                + "    public Identifier getKey(Object v) { return new Identifier(\"minecraft:air\"); }\n"
                + "  };\n"
                + "}");
        srcs.put("net.minecraft.world.entity.item.ItemEntity",
            "package net.minecraft.world.entity.item; public class ItemEntity {}");
        srcs.put("net.minecraft.world.entity.Entity",
            "package net.minecraft.world.entity; import net.minecraft.world.level.Level; import java.util.UUID;\n"
                + "public class Entity {\n"
                + "  private final int id; private final UUID uuid; private final String name; private final Level lvl;\n"
                + "  public Entity(int id, String name, Level lvl) { this.id=id; this.name=name; this.lvl=lvl; this.uuid=new UUID(0L, id); }\n"
                + "  public int getId() { return id; } public UUID getUUID() { return uuid; }\n"
                + "  public String getScoreboardName() { return name; } public Level level() { return lvl; }\n"
                + "  public double getX() { return 1.0; } public double getY() { return 64.0; } public double getZ() { return 2.0; }\n"
                + "  public float yRot; public float xRot; public float yHeadRot;\n"
                + "  public float getYRot() { return yRot; } public float getXRot() { return xRot; }\n"
                + "  public void setYRot(float v) { yRot = v; } public void setXRot(float v) { xRot = v; }\n"
                + "  public void setYHeadRot(float v) { yHeadRot = v; }\n"
                + "  public boolean isShiftKeyDown() { return false; }\n"
                + "}");
        srcs.put("net.minecraft.world.entity.LivingEntity",
            "package net.minecraft.world.entity; import net.minecraft.world.level.Level;\n"
                + "public class LivingEntity extends Entity {\n"
                + "  public LivingEntity(int id, String name, Level lvl) { super(id, name, lvl); }\n"
                + "  public float getHealth() { return 20.0f; }\n"
                + "}");
        srcs.put("net.minecraft.world.food.FoodData",
            "package net.minecraft.world.food; public class FoodData { public int getFoodLevel() { return 20; } }");
        srcs.put("net.minecraft.world.inventory.AbstractContainerMenu",
            "package net.minecraft.world.inventory; import net.minecraft.world.item.ItemStack;\n"
                + "public class AbstractContainerMenu {\n"
                + "  public ItemStack carried = ItemStack.EMPTY;\n"
                + "  public ItemStack getCarried() { return carried; }\n"
                + "  public void setCarried(ItemStack s) { carried = s; }\n"
                + "  public void broadcastChanges() {}\n"
                + "}");
        srcs.put("net.minecraft.world.entity.player.Inventory",
            "package net.minecraft.world.entity.player; import net.minecraft.world.item.ItemStack;\n"
                + "public class Inventory {\n"
                + "  private final ItemStack[] slots = new ItemStack[41];\n"
                + "  public int selected; public int setCalls;\n"
                + "  public Inventory() { java.util.Arrays.fill(slots, ItemStack.EMPTY); }\n"
                + "  public int getSelectedSlot() { return selected; }\n"
                + "  public void setSelectedSlot(int s) { selected = s; }\n"
                + "  public int getContainerSize() { return 41; }\n"
                + "  public ItemStack getItem(int i) { return slots[i]; }\n"
                + "  public void setItem(int i, ItemStack s) { slots[i] = s; setCalls++; }\n"
                + "}");
        srcs.put("net.minecraft.world.entity.player.Player",
            "package net.minecraft.world.entity.player; import net.minecraft.world.entity.LivingEntity;\n"
                + "import net.minecraft.world.entity.item.ItemEntity; import net.minecraft.world.food.FoodData;\n"
                + "import net.minecraft.world.inventory.AbstractContainerMenu; import net.minecraft.world.item.ItemStack;\n"
                + "import net.minecraft.world.level.Level;\n"
                + "public class Player extends LivingEntity {\n"
                + "  private final Inventory inv = new Inventory();\n"
                + "  public final AbstractContainerMenu inventoryMenu = new AbstractContainerMenu();\n"
                + "  public AbstractContainerMenu containerMenu = inventoryMenu;\n"
                + "  public Player(int id, String name, Level lvl) { super(id, name, lvl); }\n"
                + "  public Inventory getInventory() { return inv; }\n"
                + "  public FoodData getFoodData() { return new FoodData(); }\n"
                + "  public ItemEntity drop(ItemStack s, boolean b) { return new ItemEntity(); }\n"
                + "}");
        srcs.put("net.minecraft.server.level.ServerPlayer",
            "package net.minecraft.server.level; import net.minecraft.core.component.DataComponentPatch;\n"
                + "import net.minecraft.world.entity.player.Player; import net.minecraft.world.item.*;\n"
                + "import net.minecraft.world.level.*;\n"
                + "public class ServerPlayer extends Player {\n"
                + "  public ServerPlayer(int id, String name, Level lvl, String itemId, int cnt, boolean patched) {\n"
                + "    super(id, name, lvl);\n"
                + "    DataComponentPatch p = patched ? new DataComponentPatch(false, \"custom:\" + id) : DataComponentPatch.EMPTY;\n"
                + "    getInventory().setItem(0, new ItemStack(new Item(itemId), cnt, p));\n"
                + "    getInventory().setCalls = 0;\n"
                + "  }\n"
                + "  public GameType gameMode() { return GameType.SURVIVAL; }\n"
                + "}");
        srcs.put("net.minecraft.server.level.ServerPlayerGameMode",
            "package net.minecraft.server.level; import net.minecraft.world.*; import net.minecraft.world.item.ItemStack;\n"
                + "import net.minecraft.world.level.Level; import net.minecraft.world.phys.BlockHitResult;\n"
                + "public class ServerPlayerGameMode {\n"
                + "  protected ServerLevel level; protected final ServerPlayer player;\n"
                + "  public ServerPlayerGameMode(ServerPlayer p, ServerLevel l) { this.player=p; this.level=l; }\n"
                + "  public InteractionResult useItemOn(ServerPlayer p, Level l, ItemStack s, InteractionHand h, BlockHitResult r) {\n"
                + "    return InteractionResult.SUCCESS;\n"
                + "  }\n"
                + "}");
        srcs.put("net.minecraft.server.players.PlayerList",
            "package net.minecraft.server.players; import net.minecraft.server.level.ServerPlayer; import java.util.*;\n"
                + "public class PlayerList {\n"
                + "  private final List<ServerPlayer> players = new ArrayList<>();\n"
                + "  public List<ServerPlayer> getPlayers() { return players; }\n"
                + "}");
        srcs.put("net.minecraft.server.MinecraftServer",
            "package net.minecraft.server; import net.minecraft.resources.ResourceKey;\n"
                + "import net.minecraft.server.level.ServerLevel; import net.minecraft.server.players.PlayerList;\n"
                + "import net.minecraft.world.level.Level; import net.minecraft.world.level.storage.LevelResource;\n"
                + "import java.nio.file.*; import java.util.*;\n"
                + "public class MinecraftServer {\n"
                + "  private final PlayerList pl = new PlayerList();\n"
                + "  public final ServerLevel ow = new ServerLevel(this, Level.OVERWORLD);\n"
                + "  public final ServerLevel nether = new ServerLevel(this, Level.NETHER);\n"
                + "  public PlayerList getPlayerList() { return pl; }\n"
                + "  public ServerLevel overworld() { return ow; }\n"
                + "  public ServerLevel getLevel(ResourceKey<Level> k) { return k == Level.NETHER ? nether : ow; }\n"
                + "  public Iterable<ServerLevel> getAllLevels() { return Arrays.asList(ow, nether); }\n"
                + "  public Path getWorldPath(LevelResource r) { return Paths.get(\".\"); }\n"
                + "}");
        srcs.put("net.minecraft.server.network.ServerGamePacketListenerImpl",
            "package net.minecraft.server.network; import net.minecraft.server.level.ServerPlayer;\n"
                + "public class ServerGamePacketListenerImpl { public ServerPlayer player; }");
        srcs.put("net.minecraft.network.protocol.common.custom.CustomPacketPayload",
            "package net.minecraft.network.protocol.common.custom; import net.minecraft.resources.Identifier;\n"
                + "public interface CustomPacketPayload {\n"
                + "  Type<? extends CustomPacketPayload> type();\n"
                + "  final class Type<T extends CustomPacketPayload> {\n"
                + "    private final Identifier id; public Type(Identifier id) { this.id=id; }\n"
                + "    public Identifier id() { return id; }\n"
                + "  }\n"
                + "}");
        srcs.put("net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket",
            "package net.minecraft.network.protocol.common; import net.minecraft.network.protocol.common.custom.CustomPacketPayload;\n"
                + "public class ServerboundCustomPayloadPacket { public CustomPacketPayload payload() { return null; } }");
        srcs.put("net.minecraft.client.DeltaTracker",
            "package net.minecraft.client; public interface DeltaTracker {\n"
                + "  float getGameTimeDeltaPartialTick(boolean ignoreFreeze);\n"
                + "  class Stub implements DeltaTracker { public float getGameTimeDeltaPartialTick(boolean b) { return 0.5f; } }\n"
                + "}");
        srcs.put("net.minecraft.client.input.KeyEvent",
            "package net.minecraft.client.input; public class KeyEvent {\n"
                + "  private final int k, s, m; public KeyEvent(int k, int s, int m) { this.k=k; this.s=s; this.m=m; }\n"
                + "  public int key() { return k; } public int scancode() { return s; } public int modifiers() { return m; }\n"
                + "}");
        srcs.put("net.minecraft.client.input.CharacterEvent",
            "package net.minecraft.client.input; public class CharacterEvent {\n"
                + "  private final int cp; public CharacterEvent(int cp) { this.cp=cp; }\n"
                + "  public int codepoint() { return cp; }\n"
                + "}");
        srcs.put("net.minecraft.client.input.MouseButtonInfo",
            "package net.minecraft.client.input; public class MouseButtonInfo {\n"
                + "  private final int b, m; public MouseButtonInfo(int b, int m) { this.b=b; this.m=m; }\n"
                + "  public int button() { return b; } public int modifiers() { return m; }\n"
                + "}");
        srcs.put("net.minecraft.client.MouseHandler",
            "package net.minecraft.client; public class MouseHandler {\n"
                + "  public boolean isMouseGrabbed() { return false; } public void grabMouse() {} public void releaseMouse() {}\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.Projection",
            "package net.minecraft.client.renderer; public class Projection {\n"
                + "  public float lastFov;\n"
                + "  public void setupPerspective(float n, float f, float fov, float w, float h) { lastFov = fov; }\n"
                + "}");
        srcs.put("net.minecraft.client.Camera",
            "package net.minecraft.client; import net.minecraft.world.phys.Vec3;\n"
                + "import net.minecraft.world.level.material.FogType;\n"
                + "public class Camera {\n"
                + "  public double lastSetX, lastSetY, lastSetZ; public float lastSetYaw, lastSetPitch;\n"
                + "  private float depthFar = 256f;\n"
                + "  public Vec3 position() { return new Vec3(0, 64, 0); }\n"
                + "  public float xRot() { return 0f; } public float yRot() { return 0f; }\n"
                + "  public float getFov() { return 70f; }\n"
                + "  public FogType getFluidInCamera() { return FogType.NONE; }\n"
                + "  protected void setPosition(double x, double y, double z) { lastSetX=x; lastSetY=y; lastSetZ=z; }\n"
                + "  protected void setRotation(float y, float p) { lastSetYaw=y; lastSetPitch=p; }\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.state.level.CameraRenderState",
            "package net.minecraft.client.renderer.state.level;\n"
                + "import net.minecraft.world.phys.Vec3; import net.minecraft.world.level.material.FogType;\n"
                + "import org.joml.Matrix4f;\n"
                + "public class CameraRenderState {\n"
                + "  public Vec3 pos = new Vec3(0, 64, 0); public float xRot, yRot, depthFar = 256f;\n"
                + "  public FogType fogType = FogType.NONE;\n"
                + "  public Matrix4f viewRotationMatrix = new Matrix4f();\n"
                + "  public Matrix4f projectionMatrix = new Matrix4f();\n"
                + "  public CameraRenderState() { viewRotationMatrix.m[12]=2f; projectionMatrix.m[0]=2f; projectionMatrix.m[5]=2f; }\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.state.level.LevelRenderState",
            "package net.minecraft.client.renderer.state.level;\n"
                + "public class LevelRenderState { public CameraRenderState cameraRenderState = new CameraRenderState(); }");
        srcs.put("net.minecraft.client.renderer.state.GameRenderState",
            "package net.minecraft.client.renderer.state; import net.minecraft.client.renderer.state.level.LevelRenderState;\n"
                + "public class GameRenderState { public final LevelRenderState levelRenderState = new LevelRenderState(); }");
        srcs.put("net.minecraft.client.renderer.GameRenderer",
            "package net.minecraft.client.renderer; import net.minecraft.client.Camera;\n"
                + "import net.minecraft.client.renderer.state.GameRenderState;\n"
                + "import com.mojang.blaze3d.opengl.GlTexture; import com.mojang.blaze3d.textures.GpuTextureView;\n"
                + "public class GameRenderer {\n"
                + "  private final Camera cam = new Camera(); private final GameRenderState grs = new GameRenderState();\n"
                + "  private final GpuTextureView lm = new GpuTextureView(new GlTexture(44, 0));\n"
                + "  public Camera getMainCamera() { return cam; }\n"
                + "  public GameRenderState getGameRenderState() { return grs; }\n"
                + "  public GpuTextureView lightmap() { return lm; }\n"
                + "  public GpuTextureView levelLightmap() { return lm; }\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.LevelRenderer",
            "package net.minecraft.client.renderer; public class LevelRenderer {\n"
                + "  public String lastDirty = \"\";\n"
                + "  public void setSectionDirty(int x, int y, int z) { lastDirty = x + \",\" + y + \",\" + z; }\n"
                + "  public void setSectionDirtyWithNeighbors(int x, int y, int z) { lastDirty = \"N:\" + x + \",\" + y + \",\" + z; }\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.chunk.ChunkSectionsToRender",
            "package net.minecraft.client.renderer.chunk; import com.mojang.blaze3d.opengl.GlTexture;\n"
                + "import com.mojang.blaze3d.textures.GpuTextureView;\n"
                + "public class ChunkSectionsToRender {\n"
                + "  private final GpuTextureView v = new GpuTextureView(new GlTexture(77, 0));\n"
                + "  public GpuTextureView textureView() { return v; }\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.texture.AbstractTexture",
            "package net.minecraft.client.renderer.texture; import com.mojang.blaze3d.textures.GpuTexture;\n"
                + "public class AbstractTexture {\n"
                + "  private final GpuTexture t; public AbstractTexture(GpuTexture t) { this.t=t; }\n"
                + "  public GpuTexture getTexture() { return t; }\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.texture.TextureAtlas",
            "package net.minecraft.client.renderer.texture; import net.minecraft.resources.Identifier;\n"
                + "import com.mojang.blaze3d.textures.GpuTexture;\n"
                + "public class TextureAtlas extends AbstractTexture {\n"
                + "  public static final Identifier LOCATION_BLOCKS = new Identifier(\"minecraft:textures/atlas/blocks.png\");\n"
                + "  public TextureAtlas(GpuTexture t) { super(t); }\n"
                + "}");
        srcs.put("net.minecraft.client.renderer.texture.TextureManager",
            "package net.minecraft.client.renderer.texture; import net.minecraft.resources.Identifier;\n"
                + "import com.mojang.blaze3d.opengl.GlTexture;\n"
                + "public class TextureManager {\n"
                + "  public AbstractTexture getTexture(Identifier id) { return new AbstractTexture(new GlTexture(33, 0)); }\n"
                + "}");
        srcs.put("net.minecraft.data.AtlasIds",
            "package net.minecraft.data; import net.minecraft.resources.Identifier;\n"
                + "public class AtlasIds { public static final Identifier BLOCKS = new Identifier(\"minecraft:blocks\"); }");
        srcs.put("net.minecraft.client.resources.model.sprite.AtlasManager",
            "package net.minecraft.client.resources.model.sprite; import net.minecraft.resources.Identifier;\n"
                + "import net.minecraft.client.renderer.texture.TextureAtlas; import com.mojang.blaze3d.opengl.GlTexture;\n"
                + "public class AtlasManager {\n"
                + "  public TextureAtlas getAtlasOrThrow(Identifier id) { return new TextureAtlas(new GlTexture(33, 0)); }\n"
                + "}");
        srcs.put("net.minecraft.client.gui.Gui",
            "package net.minecraft.client.gui; public class Gui {}");
        srcs.put("net.minecraft.client.Minecraft",
            "package net.minecraft.client; import com.mojang.blaze3d.pipeline.RenderTarget;\n"
                + "import com.mojang.blaze3d.platform.Window; import net.minecraft.client.multiplayer.ClientLevel;\n"
                + "import net.minecraft.client.renderer.*; import net.minecraft.client.renderer.texture.TextureManager;\n"
                + "import net.minecraft.client.resources.model.sprite.AtlasManager;\n"
                + "import net.minecraft.world.entity.player.Player;\n"
                + "public class Minecraft {\n"
                + "  private final Window win = new Window(); private final RenderTarget rt = new RenderTarget();\n"
                + "  private final AtlasManager am = new AtlasManager(); private final TextureManager tm = new TextureManager();\n"
                + "  private final DeltaTracker dt = new DeltaTracker.Stub();\n"
                + "  public final LevelRenderer levelRenderer = new LevelRenderer();\n"
                + "  public final GameRenderer gameRenderer = new GameRenderer();\n"
                + "  public final MouseHandler mouseHandler = new MouseHandler();\n"
                + "  public ClientLevel level = new ClientLevel();\n"
                + "  public Player player = new Player(1, \"Local\", level);\n"
                + "  public Object screen = null;\n"
                + "  public Window getWindow() { return win; }\n"
                + "  public RenderTarget getMainRenderTarget() { return rt; }\n"
                + "  public AtlasManager getAtlasManager() { return am; }\n"
                + "  public TextureManager getTextureManager() { return tm; }\n"
                + "  public DeltaTracker getDeltaTracker() { return dt; }\n"
                + "}");

        List<JavaFileObject> units = new ArrayList<JavaFileObject>(srcs.size());
        for (final Map.Entry<String, String> e : srcs.entrySet()) {
            units.add(new SimpleJavaFileObject(
                java.net.URI.create("string:///" + e.getKey().replace('.', '/') + ".java"),
                JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return e.getValue();
                }
            });
        }
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            boolean isJdk8 = System.getProperty("java.specification.version", "").startsWith("1.");
            List<String> opts = isJdk8
                ? Arrays.asList("-source", "8", "-target", "8", "-Xlint:-options", "-d", outDir.toString())
                : Arrays.asList("--release", "8", "-Xlint:-options", "-d", outDir.toString());
            Boolean ok = compiler.getTask(null, fm, null, opts, null, units).call();
            check(Boolean.TRUE.equals(ok), "synthetic 26.1.2 stubs compiled");
        }
    }

    // -------------------------------------------------------------------------
    // Helpers and MockBackend
    // -------------------------------------------------------------------------

    private static Object getField(Object obj, String name) throws Exception {
        Field f = obj.getClass().getField(name);
        return f.get(obj);
    }

    private static void setField(Object obj, String name, Object val) throws Exception {
        Field f = obj.getClass().getField(name);
        f.set(obj, val);
    }

    private static int countHook(List<Long> fired, long bit) {
        int n = 0;
        for (Long v : fired) {
            if (v.longValue() == bit) {
                n++;
            }
        }
        return n;
    }

    private static void drainRing(DualSpscRing ring) {
        byte[] buf = new byte[64];
        while (ring.tryPop(buf, 0, buf.length) >= 0) {
            // discard
        }
    }

    private static List<int[]> drainEvents(DualSpscRing ring) {
        List<int[]> out = new ArrayList<int[]>();
        byte[] buf = new byte[16];
        while (ring.tryPop(buf, 0, 16) == 16) {
            int kind = (buf[0] & 0xFF) | ((buf[1] & 0xFF) << 8);
            int mods = (buf[2] & 0xFF) | ((buf[3] & 0xFF) << 8);
            int a = Xxh64.le32(buf, 4);
            int b = Xxh64.le32(buf, 8);
            int c = Xxh64.le32(buf, 12);
            out.add(new int[] { kind, mods, a, b, c });
        }
        return out;
    }

    private static boolean hasEventKind(List<int[]> evs, int kind, int expectedA) {
        for (int[] e : evs) {
            if (e[0] == kind && e[2] == expectedA) {
                return true;
            }
        }
        return false;
    }

    private static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            fail(msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected == actual) {
            passed++;
        } else {
            fail(msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void fail(String msg) {
        failed++;
        System.err.println("  FAIL: " + msg);
    }

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
        private final ByteBuffer buf;

        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        }

        @Override public long address() { return addr; }
        @Override public long byteSize() { return buf.capacity(); }
        @Override public byte getByte(long o) { return buf.get((int) o); }
        @Override public short getShort(long o) { return buf.getShort((int) o); }
        @Override public int getInt(long o) { return buf.getInt((int) o); }
        @Override public long getLong(long o) { return buf.getLong((int) o); }
        @Override public float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public void putByte(long o, byte v) { buf.put((int) o, v); }
        @Override public void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public void getBytes(long o, byte[] dst, int off, int len) { System.arraycopy(buf.array(), (int) o, dst, off, len); }
        @Override public void putBytes(long o, byte[] src, int off, int len) { System.arraycopy(src, off, buf.array(), (int) o, len); }
        @Override public synchronized long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public synchronized void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public void fillZero(long o, long len) { Arrays.fill(buf.array(), (int) o, (int) (o + len), (byte) 0); }
    }

    public static final class V29Aabb26 {
        public double minX, minY, minZ, maxX, maxY, maxZ;
        public V29Aabb26(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
        }
    }
    public static final class V29Pos26 {
        public final long packed;
        public V29Pos26(int x, int y, int z) {
            this.packed = (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
        }
        public long asLong() { return packed; }
    }
    public static final class V29Be26 {
        public final V29Pos26 pos;
        public V29Be26(int x, int y, int z) { this.pos = new V29Pos26(x, y, z); }
        public V29Pos26 getBlockPos() { return pos; }
    }
    public static final class V29MobEffects26 {
        public static final Object NIGHT_VISION = new Object();
        public static final Object DARKNESS = new Object();
    }
    public static final class V29Entity26 {
        public V29Aabb26 bb;
        public double x, y, z;
        public boolean nv;
        public boolean dark;
        public boolean cullable = true;
        public V29Aabb26 getBoundingBox() { return bb; }
        public double getX() { return x; }
        public double getY() { return y; }
        public double getZ() { return z; }
        public boolean hasEffect(Object h) { return (h == V29MobEffects26.NIGHT_VISION && nv) || (h == V29MobEffects26.DARKNESS && dark); }
    }
    public static final class V29OptInst26 {
        public Double val = Double.valueOf(0.5d);
        public Object get() { return val; }
    }
    public static final class V29Opts26 {
        public V29OptInst26 g = new V29OptInst26();
        public int rd = 8;
        public V29OptInst26 gamma() { return g; }
        public int getEffectiveRenderDistance() { return rd; }
    }
    public static final class V29Rk26 {
        public V20Id26 id = new V20Id26("minecraft:overworld");
        public V20Id26 identifier() { return id; }
    }
    public static final class V29Level26 {
        public V29Rk26 rk = new V29Rk26();
        public long clock = 3000L;
        public float rain;
        public float thunder;
        public int skyFlash;
        public V29Rk26 dimension() { return rk; }
        public long getDefaultClockTime() { return clock; }
        public float getRainLevel(float pt) { return rain; }
        public float getThunderLevel(float pt) { return thunder; }
        public int getSkyFlashTime() { return skyFlash; }
    }
    public static final class V29Mc26 {
        public V29Level26 level = new V29Level26();
        public V29Entity26 player = new V29Entity26();
        public Object screen;
        public V29Opts26 options = new V29Opts26();
        public int attackCalls;
        public int useCalls;
        private boolean startAttack() { attackCalls++; return true; }
        private void startUseItem() { useCalls++; }
    }

    private static void testMouseButtonsCommandExecAndCleanup(Path tmp) throws Exception {
        String cMc = V29Mc26.class.getName().replace('.', '/');
        String cL = V29Level26.class.getName().replace('.', '/');
        String cRk = V29Rk26.class.getName().replace('.', '/');
        String cId = V20Id26.class.getName().replace('.', '/');
        String cO = V29Opts26.class.getName().replace('.', '/');
        String cOi = V29OptInst26.class.getName().replace('.', '/');
        String cE = V29Entity26.class.getName().replace('.', '/');
        String cBb = V29Aabb26.class.getName().replace('.', '/');
        String cBe = V29Be26.class.getName().replace('.', '/');
        String cBp = V29Pos26.class.getName().replace('.', '/');
        String cMe = V29MobEffects26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, cMc },
                { Mc26PatchPlan.CLS_LEVEL, cL },
                { "net/minecraft/client/multiplayer/ClientLevel", cL },
                { "net/minecraft/resources/ResourceKey", cRk },
                { "net/minecraft/resources/Identifier", cId },
                { "net/minecraft/client/Options", cO },
                { "net/minecraft/client/OptionInstance", cOi },
                { "net/minecraft/world/entity/Entity", cE },
                { "net/minecraft/world/entity/LivingEntity", cE },
                { "net/minecraft/world/entity/player/Player", cE },
                { "net/minecraft/world/phys/AABB", cBb },
                { "net/minecraft/world/level/block/entity/BlockEntity", cBe },
                { "net/minecraft/core/BlockPos", cBp },
                { "net/minecraft/world/effect/MobEffects", cMe },
                { "net/minecraft/core/Holder", "java/lang/Object" },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "level", "level", "L" + cL + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT, "player", "player", "L" + cE + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT, "screen", "screen", "Ljava/lang/Object;" },
                { Mc26PatchPlan.CLS_MINECRAFT, "options", "options", "L" + cO + ";" },
                { "net/minecraft/world/phys/AABB", "minX", "minX", "D" },
                { "net/minecraft/world/phys/AABB", "minY", "minY", "D" },
                { "net/minecraft/world/phys/AABB", "minZ", "minZ", "D" },
                { "net/minecraft/world/phys/AABB", "maxX", "maxX", "D" },
                { "net/minecraft/world/phys/AABB", "maxY", "maxY", "D" },
                { "net/minecraft/world/phys/AABB", "maxZ", "maxZ", "D" },
                { "net/minecraft/world/effect/MobEffects", "NIGHT_VISION", "NIGHT_VISION", "Ljava/lang/Object;" },
                { "net/minecraft/world/effect/MobEffects", "DARKNESS", "DARKNESS", "Ljava/lang/Object;" },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "startAttack", "()Z", "startAttack", "()Z" },
                { Mc26PatchPlan.CLS_MINECRAFT, "startUseItem", "()V", "startUseItem", "()V" },
                { "net/minecraft/world/entity/Entity", "getBoundingBox", "()Lnet/minecraft/world/phys/AABB;", "getBoundingBox", "()L" + cBb + ";" },
                { "net/minecraft/world/entity/Entity", "getX", "()D", "getX", "()D" },
                { "net/minecraft/world/entity/Entity", "getY", "()D", "getY", "()D" },
                { "net/minecraft/world/entity/Entity", "getZ", "()D", "getZ", "()D" },
                { "net/minecraft/world/entity/LivingEntity", "hasEffect", "(Lnet/minecraft/core/Holder;)Z", "hasEffect", "(Ljava/lang/Object;)Z" },
                { "net/minecraft/world/level/block/entity/BlockEntity", "getBlockPos", "()Lnet/minecraft/core/BlockPos;", "getBlockPos", "()L" + cBp + ";" },
                { "net/minecraft/core/BlockPos", "asLong", "()J", "asLong", "()J" },
                { "net/minecraft/client/Options", "gamma", "()Lnet/minecraft/client/OptionInstance;", "gamma", "()L" + cOi + ";" },
                { "net/minecraft/client/Options", "getEffectiveRenderDistance", "()I", "getEffectiveRenderDistance", "()I" },
                { "net/minecraft/client/OptionInstance", "get", "()Ljava/lang/Object;", "get", "()Ljava/lang/Object;" },
                { Mc26PatchPlan.CLS_LEVEL, "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dimension", "()L" + cRk + ";" },
                { "net/minecraft/resources/ResourceKey", "identifier", "()Lnet/minecraft/resources/Identifier;", "identifier", "()L" + cId + ";" },
                { Mc26PatchPlan.CLS_LEVEL, "getDefaultClockTime", "()J", "getDefaultClockTime", "()J" },
                { Mc26PatchPlan.CLS_LEVEL, "getRainLevel", "(F)F", "getRainLevel", "(F)F" },
                { Mc26PatchPlan.CLS_LEVEL, "getThunderLevel", "(F)F", "getThunderLevel", "(F)F" },
                { "net/minecraft/client/multiplayer/ClientLevel", "getSkyFlashTime", "()I", "getSkyFlashTime", "()I" },
            }
        );
        MockBackend b = new MockBackend();
        final AtomicInteger cmdCount = new AtomicInteger();
        final int[] nextOut = { 0 };
        b.hooksMask = HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_CLIENT_TICK;
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_COMMAND_EXEC) {
                    cmdCount.incrementAndGet();
                }
                return nextOut[0];
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v29-26"), HostAbi.MC_26_1_2, true, false, false);
        rt.loadMappings(mv);
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        try {
            ad.install();
            V29Mc26 mc = new V29Mc26();
            MinecraftAdapter26.onMinecraftInit(mc);

            // RenderFrameSync receives renderDistanceChunks * 16.0f.
            check(Math.abs(rt.renderFrameSync().getRenderDistanceBlocks() - 128.0f) < 1.0e-5f,
                "26 RenderFrameSync renderDistanceBlocks == 128 from Options");
            MinecraftAdapter26.onSetupFog(null, null, 14, null, 0.0f, null);
            check(Math.abs(rt.renderFrameSync().getRenderDistanceBlocks() - 224.0f) < 1.0e-5f,
                "26 onSetupFog updates RenderFrameSync renderDistanceBlocks == 224");

            // MarrowBridge.onCommandExec dispatches HOOK_COMMAND_EXEC.
            MarrowBridge.onCommandExec(null, "/say hi", HostAbi.MC_26_1_2);
            checkEq(1L, cmdCount.get(), "26 MarrowBridge.onCommandExec delivers HOOK_COMMAND_EXEC");

            // HF_MOUSE_BUTTONS rising-edge startAttack/startUseItem + screen/null-player suppression.
            nextOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, 1);
            MinecraftAdapter26.onClientTickHook(mc);
            checkEq(1L, mc.attackCalls, "26 rising bit 0 invokes startAttack");
            checkEq(0L, mc.useCalls, "26 bit 1 unset does not invoke startUseItem");
            MinecraftAdapter26.onClientTickHook(mc);
            checkEq(1L, mc.attackCalls, "26 held bit 0 does not double-fire");
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, 3);
            MinecraftAdapter26.onClientTickHook(mc);
            checkEq(1L, mc.attackCalls, "26 held bit 0 still suppressed when bit 1 rises");
            checkEq(1L, mc.useCalls, "26 rising bit 1 invokes startUseItem");
            mc.screen = new Object();
            MinecraftAdapter26.onClientTickHook(mc);
            checkEq(1L, mc.attackCalls, "26 screen open suppresses startAttack");
            checkEq(1L, mc.useCalls, "26 screen open suppresses startUseItem");
            mc.screen = null;
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, 0);
            MinecraftAdapter26.onClientTickHook(mc);
            V29Entity26 savedPlayer = mc.player;
            mc.player = null;
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, 3);
            MinecraftAdapter26.onClientTickHook(mc);
            checkEq(1L, mc.attackCalls, "26 null player suppresses startAttack");
            checkEq(1L, mc.useCalls, "26 null player suppresses startUseItem");
            mc.player = savedPlayer;
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, 1);
            MinecraftAdapter26.onClientTickHook(mc);
            checkEq(2L, mc.attackCalls, "26 bit 0 fires again after player restored");
            // World unload resets previous button bits.
            ad.onWorldUnload();
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, 1);
            MinecraftAdapter26.onClientTickHook(mc);
            checkEq(3L, mc.attackCalls, "26 onWorldUnload resets prevSynthMouseButtons");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    public static final class V46KnownPack26 {
        public final String ns, id, ver;
        public V46KnownPack26(String ns, String id, String ver) { this.ns = ns; this.id = id; this.ver = ver; }
    }
    public static final class V46Comp26 {
        public final String text;
        public V46Comp26(String text) { this.text = text; }
        public static V46Comp26 literal(String s) { return new V46Comp26(s); }
    }
    public static final class V46PackSrc26 { public static final V46PackSrc26 BUILT_IN = new V46PackSrc26(); }
    public static final class V46PackLoc26 {
        public static volatile java.util.Optional<?> lastKnown;
        public V46PackLoc26(String id, V46Comp26 title, V46PackSrc26 src, java.util.Optional<?> known) {
            lastKnown = known;
        }
    }
    public interface V46PackSup26 { Object openPrimary(V46PackLoc26 loc); }
    public static final class V46PackPos26 { public static final V46PackPos26 TOP = new V46PackPos26(); }
    public static final class V46PackSel26 {
        public V46PackSel26(boolean req, V46PackPos26 pos, boolean fixed) {}
    }
    public static final class V46PackType26 { public static final V46PackType26 SERVER_DATA = new V46PackType26(); }
    public static final class V46Pack26 {
        public static V46Pack26 readMetaAndCreate(V46PackLoc26 loc, V46PackSup26 sup, V46PackType26 pt, V46PackSel26 sel) {
            return new V46Pack26();
        }
    }
    public static final class V46Prop26 { public final String name; public V46Prop26(String n) { this.name = n; } }
    public static final class V46Bsp26 { public static final V46Prop26 LIT = new V46Prop26("lit"); }
    public static final class V46State26 {
        public final boolean lit;
        public V46State26(boolean lit) { this.lit = lit; }
        public boolean hasProperty(V46Prop26 p) { return p == V46Bsp26.LIT; }
        public Comparable<?> getValue(V46Prop26 p) { return Boolean.valueOf(lit); }
        public Object setValue(V46Prop26 p, Comparable<?> v) { return new V46State26(Boolean.TRUE.equals(v)); }
    }
    public static class V46Blk26 {
        public V46State26 defState = new V46State26(false);
        public int regCalls;
        public V46Blk26(W8Bp26 p) {}
        public V46State26 defaultBlockState() { return defState; }
        public void registerDefaultState(V46State26 s) { this.defState = s; this.regCalls++; }
    }
    public static final class V46ProxyBlk26 extends V46Blk26 {
        public V46ProxyBlk26(W8Bp26 p, int defId) {
            super(p);
            // Simulate ProxyBlockFactory constructor applying explicit MBSP lit default=1 (true).
            this.defState = new V46State26(true);
        }
    }
    public static final class V46Holder26 {
        public final Object val;
        public V46Holder26(Object v) { this.val = v; }
        public static V46Holder26 direct(Object v) { return new V46Holder26(v); }
    }
    public static final class V46Mei26 {
        public final V46Holder26 holder;
        public final int duration, amp;
        public final boolean ambient, visible;
        public V46Mei26(V46Holder26 h, int d, int a, boolean amb, boolean vis) {
            this.holder = h; this.duration = d; this.amp = a; this.ambient = amb; this.visible = vis;
        }
    }
    public static class V46Ent26 {
        public final int id;
        public V46Ent26(int id) { this.id = id; }
        public int getId() { return id; }
    }
    public static final class V46Liv26 extends V46Ent26 {
        public final List<V46Mei26> added = new ArrayList<V46Mei26>();
        public final List<V46Holder26> removed = new ArrayList<V46Holder26>();
        public V46Liv26(int id) { super(id); }
        public boolean addEffect(V46Mei26 inst) { added.add(inst); return true; }
        public boolean removeEffect(V46Holder26 h) { removed.add(h); return true; }
    }
    public static final class V46EffReg26 {
        public static final V46EffReg26 MOB_EFFECT = new V46EffReg26();
        public final Map<String, Object> byKey = new HashMap<String, Object>();
        public boolean containsKey(W8Id26 id) { return id != null && byKey.containsKey(id.id); }
        public Object getValue(W8Id26 id) { return id != null ? byKey.get(id.id) : null; }
        public V46Holder26 wrapAsHolder(Object v) { return new V46Holder26(v); }
    }
    public static final class V46Lvl26 {
        public final List<V46Ent26> ents = new ArrayList<V46Ent26>();
        public V46Ent26 getEntity(int id) {
            for (V46Ent26 e : ents) { if (e.id == id) { return e; } }
            return null;
        }
    }
    public static final class V46Pl26 {
        public final List<String> messages = new ArrayList<String>();
        public final List<Boolean> overlays = new ArrayList<Boolean>();
        public void broadcastSystemMessage(V46Comp26 msg, boolean overlay) {
            messages.add(msg != null ? msg.text : null);
            overlays.add(Boolean.valueOf(overlay));
        }
    }
    public static final class V46Srv26 {
        public final V46Lvl26 level;
        public final V46Pl26 playerList = new V46Pl26();
        public V46Srv26(V46Lvl26 level) { this.level = level; }
        public Iterable<V46Lvl26> getAllLevels() { return Collections.singletonList(level); }
        public V46Pl26 getPlayerList() { return playerList; }
    }
    public static final class V46Css26 {
        public final V46Ent26 entity;
        public V46Css26(V46Ent26 entity) { this.entity = entity; }
        public V46Ent26 getEntity() { return entity; }
    }

    private static void testDefaultsKnownPackCommandExecAndEffectSync(Path tmp) throws Exception {
        // 1. Confirm applyDefaultProp was removed and explicit MBSP lit default=1 is preserved.
        boolean hasApplyDefault = false;
        for (Method m : MinecraftAdapter26.class.getDeclaredMethods()) {
            if ("applyDefaultProp".equals(m.getName())) { hasApplyDefault = true; }
        }
        check(!hasApplyDefault, "v46-26: duplicate applyDefaultProp helper removed");

        W8Reg26.reset();
        byte[] mcnt = buildMcnt26(new String[] { "v46:lamp" }, new String[0]);
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        mcnt[blkOff + 30] = (byte) (ProxyBlockFactory.STATE_LIT & 0xFF);
        mcnt[blkOff + 31] = (byte) ((ProxyBlockFactory.STATE_LIT >>> 8) & 0xFF);
        Path clot = writeClot26(tmp.resolve("v46_lamp26.clot"), mcnt);

        String cReg = W8Reg26.class.getName().replace('.', '/');
        String cRegs = W8Regs26.class.getName().replace('.', '/');
        String cId = W8Id26.class.getName().replace('.', '/');
        String cRk = W8Rk26.class.getName().replace('.', '/');
        String cBlk = V46Blk26.class.getName().replace('.', '/');
        String cBp = W8Bp26.class.getName().replace('.', '/');
        String cSt = V46State26.class.getName().replace('.', '/');
        String cPr = V46Prop26.class.getName().replace('.', '/');
        String cBsp = V46Bsp26.class.getName().replace('.', '/');
        String cItm = W8Itm26.class.getName().replace('.', '/');
        String cIp = W8Ip26.class.getName().replace('.', '/');
        byte[] mvReg = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, cReg },
                { "net/minecraft/core/registries/Registries", cRegs },
                { "net/minecraft/core/Registry", cReg },
                { "net/minecraft/resources/Identifier", cId },
                { "net/minecraft/resources/ResourceKey", cRk },
                { "net/minecraft/world/level/block/Block", cBlk },
                { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", cBp },
                { "net/minecraft/world/level/block/state/BlockState", cSt },
                { "net/minecraft/world/level/block/state/StateHolder", cSt },
                { "net/minecraft/world/level/block/state/properties/Property", cPr },
                { "net/minecraft/world/level/block/state/properties/BlockStateProperties", cBsp },
                { "net/minecraft/world/item/Item", cItm },
                { "net/minecraft/world/item/Item$Properties", cIp },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", "L" + cReg + ";" },
                { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "ITEM", "ITEM", "L" + cReg + ";" },
                { "net/minecraft/core/registries/Registries", "BLOCK", "BLOCK", "L" + cRk + ";" },
                { "net/minecraft/core/registries/Registries", "ITEM", "ITEM", "L" + cRk + ";" },
                { "net/minecraft/world/level/block/state/properties/BlockStateProperties", "LIT", "LIT", "L" + cPr + ";" },
            },
            new String[][] {
                { "net/minecraft/resources/Identifier", "tryParse", "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", "tryParse", "(Ljava/lang/String;)L" + cId + ";" },
                { "net/minecraft/core/Registry", "containsKey", "(Lnet/minecraft/resources/Identifier;)Z", "containsKey", "(L" + cId + ";)Z" },
                { "net/minecraft/resources/ResourceKey", "create", "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;", "create", "(L" + cRk + ";L" + cId + ";)L" + cRk + ";" },
                { "net/minecraft/core/Registry", "register", "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceKey;Ljava/lang/Object;)Ljava/lang/Object;", "register", "(L" + cReg + ";L" + cRk + ";Ljava/lang/Object;)Ljava/lang/Object;" },
                { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", "of", "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "of", "()L" + cBp + ";" },
                { "net/minecraft/world/level/block/Block", "defaultBlockState", "()Lnet/minecraft/world/level/block/state/BlockState;", "defaultBlockState", "()L" + cSt + ";" },
                { "net/minecraft/world/level/block/Block", "registerDefaultState", "(Lnet/minecraft/world/level/block/state/BlockState;)V", "registerDefaultState", "(L" + cSt + ";)V" },
                { "net/minecraft/world/level/block/state/StateHolder", "setValue", "(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;", "setValue", "(L" + cPr + ";Ljava/lang/Comparable;)Ljava/lang/Object;" },
                { "net/minecraft/world/level/block/state/StateHolder", "hasProperty", "(Lnet/minecraft/world/level/block/state/properties/Property;)Z", "hasProperty", "(L" + cPr + ";)Z" },
                { "net/minecraft/world/level/block/state/StateHolder", "getValue", "(Lnet/minecraft/world/level/block/state/properties/Property;)Ljava/lang/Comparable;", "getValue", "(L" + cPr + ";)Ljava/lang/Comparable;" },
                { "net/minecraft/world/item/Item$Properties", "<init>", "()V", "<init>", "()V" },
            }
        );
        HostCoreRuntime rtReg = new HostCoreRuntime(new MockBackend(), tmp.resolve("v46-reg"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rtReg.loadMappings(mvReg);
            rtReg.mountClots(Collections.singletonList(clot));
            MinecraftAdapter26 adReg = new MinecraftAdapter26(rtReg);
            adReg.install();
            try {
                ClassLoader tcl = MinecraftAdapter26Test.class.getClassLoader();
                Field fPcl = HostSuite.privateField(MinecraftAdapter26.class, "proxyClassLoader");
                Field fPbc = HostSuite.privateField(MinecraftAdapter26.class, "proxyBlockClass");
                fPcl.set(adReg, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adReg, V46ProxyBlk26.class);
                adReg.onRegisterContent(HostAbi.MC_26_1_2);
                Object regObj = W8Reg26.BLOCK.byId.get("v46:lamp");
                check(regObj instanceof V46ProxyBlk26, "v46-26: lamp registered");
                if (regObj instanceof V46ProxyBlk26) {
                    V46ProxyBlk26 lamp = (V46ProxyBlk26) regObj;
                    check(lamp.defState.lit, "v46-26: explicit MBSP lit default=1 not overwritten to false");
                    checkEq(0L, lamp.regCalls, "v46-26: registerDefaultState not called redundantly by adapter");
                }
            } finally {
                adReg.uninstall();
            }
        } finally {
            rtReg.shutdown();
        }

        // 2. KnownPack in buildVirtualPack (mapped vs unmapped).
        String cComp = V46Comp26.class.getName().replace('.', '/');
        String cPs = V46PackSrc26.class.getName().replace('.', '/');
        String cLoc = V46PackLoc26.class.getName().replace('.', '/');
        String cSup = V46PackSup26.class.getName().replace('.', '/');
        String cPos = V46PackPos26.class.getName().replace('.', '/');
        String cSel = V46PackSel26.class.getName().replace('.', '/');
        String cPt = V46PackType26.class.getName().replace('.', '/');
        String cPk = V46Pack26.class.getName().replace('.', '/');
        String cKp = V46KnownPack26.class.getName().replace('.', '/');
        String[][] kpF = new String[][] {
            { "net/minecraft/server/packs/repository/PackSource", "BUILT_IN", "BUILT_IN", "L" + cPs + ";" },
            { "net/minecraft/server/packs/repository/Pack$Position", "TOP", "TOP", "L" + cPos + ";" },
        };
        String[][] kpM = new String[][] {
            { "net/minecraft/network/chat/Component", "literal", "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;", "literal", "(Ljava/lang/String;)L" + cComp + ";" },
            { "net/minecraft/server/packs/repository/Pack", "readMetaAndCreate",
                "(Lnet/minecraft/server/packs/PackLocationInfo;Lnet/minecraft/server/packs/repository/Pack$ResourcesSupplier;"
                    + "Lnet/minecraft/server/packs/PackType;Lnet/minecraft/server/packs/PackSelectionConfig;)"
                    + "Lnet/minecraft/server/packs/repository/Pack;",
                "readMetaAndCreate", "(L" + cLoc + ";L" + cSup + ";L" + cPt + ";L" + cSel + ";)L" + cPk + ";" },
        };
        SymbolTable symNoKp = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_26_1_2, new String[][] {
            { "net/minecraft/network/chat/Component", cComp },
            { "net/minecraft/network/chat/MutableComponent", cComp },
            { "net/minecraft/server/packs/repository/PackSource", cPs },
            { "net/minecraft/server/packs/PackLocationInfo", cLoc },
            { "net/minecraft/server/packs/repository/Pack$ResourcesSupplier", cSup },
            { "net/minecraft/server/packs/repository/Pack$Position", cPos },
            { "net/minecraft/server/packs/PackSelectionConfig", cSel },
            { "net/minecraft/server/packs/PackType", cPt },
            { "net/minecraft/server/packs/repository/Pack", cPk },
        }, kpF, kpM));
        SymbolTable symWithKp = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_26_1_2, new String[][] {
            { "net/minecraft/network/chat/Component", cComp },
            { "net/minecraft/network/chat/MutableComponent", cComp },
            { "net/minecraft/server/packs/repository/PackSource", cPs },
            { "net/minecraft/server/packs/PackLocationInfo", cLoc },
            { "net/minecraft/server/packs/repository/Pack$ResourcesSupplier", cSup },
            { "net/minecraft/server/packs/repository/Pack$Position", cPos },
            { "net/minecraft/server/packs/PackSelectionConfig", cSel },
            { "net/minecraft/server/packs/PackType", cPt },
            { "net/minecraft/server/packs/repository/Pack", cPk },
            { "net/minecraft/server/packs/repository/KnownPack", cKp },
        }, kpF, kpM));
        HostCoreRuntime rtKp = new HostCoreRuntime(new MockBackend(), tmp.resolve("v46-kp"), HostAbi.MC_26_1_2, true, false, false);
        try {
            MinecraftAdapter26 adKp = new MinecraftAdapter26(rtKp);
            Method bvp = MinecraftAdapter26.class.getDeclaredMethod(
                "buildVirtualPack", ClassLoader.class, SymbolTable.class, VirtualPackV2.class, Object.class);
            bvp.setAccessible(true);
            ClassLoader tcl = MinecraftAdapter26Test.class.getClassLoader();
            V46PackLoc26.lastKnown = null;
            bvp.invoke(adKp, tcl, symNoKp, rtKp.getVirtualPack(), V46PackType26.SERVER_DATA);
            check(V46PackLoc26.lastKnown != null && !V46PackLoc26.lastKnown.isPresent(),
                "v46-26: unmapped KnownPack yields Optional.empty()");
            V46PackLoc26.lastKnown = null;
            bvp.invoke(adKp, tcl, symWithKp, rtKp.getVirtualPack(), V46PackType26.SERVER_DATA);
            check(V46PackLoc26.lastKnown != null && V46PackLoc26.lastKnown.isPresent(),
                "v46-26: mapped KnownPack populated in PackLocationInfo");
            V46KnownPack26 got = (V46KnownPack26) V46PackLoc26.lastKnown.get();
            check(ProxyEntityFactory.KNOWN_PACK_NAMESPACE.equals(got.ns)
                && ProxyEntityFactory.KNOWN_PACK_ID.equals(got.id)
                && ProxyEntityFactory.KNOWN_PACK_VERSION.equals(got.ver),
                "v46-26: KnownPack matches ProxyEntityFactory defaults");
        } finally {
            rtKp.shutdown();
        }

        // 3. onCommandExec + CMD_EFFECT_SYNC.
        String cEnt = V46Ent26.class.getName().replace('.', '/');
        String cLiv = V46Liv26.class.getName().replace('.', '/');
        String cHol = V46Holder26.class.getName().replace('.', '/');
        String cMei = V46Mei26.class.getName().replace('.', '/');
        String cEreg = V46EffReg26.class.getName().replace('.', '/');
        String cLvl = V46Lvl26.class.getName().replace('.', '/');
        String cSrv = V46Srv26.class.getName().replace('.', '/');
        String cCss = V46Css26.class.getName().replace('.', '/');
        String cPl = V46Pl26.class.getName().replace('.', '/');
        String cCmp = V46Comp26.class.getName().replace('.', '/');
        byte[] mvEff = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/world/entity/Entity", cEnt },
                { "net/minecraft/world/entity/LivingEntity", cLiv },
                { "net/minecraft/core/Holder", cHol },
                { "net/minecraft/world/effect/MobEffectInstance", cMei },
                { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, cEreg },
                { "net/minecraft/core/Registry", cEreg },
                { "net/minecraft/core/IdMap", cEreg },
                { "net/minecraft/resources/Identifier", W8Id26.class.getName().replace('.', '/') },
                { Mc26PatchPlan.CLS_LEVEL, cLvl },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, cLvl },
                { Mc26PatchPlan.CLS_MINECRAFT_SERVER, cSrv },
                { "net/minecraft/commands/CommandSourceStack", cCss },
                { Mc26PatchPlan.CLS_PLAYER_LIST, cPl },
                { "net/minecraft/network/chat/Component", cCmp },
                { "net/minecraft/network/chat/MutableComponent", cCmp },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "MOB_EFFECT", "MOB_EFFECT", "L" + cEreg + ";" },
            },
            new String[][] {
                { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
                { "net/minecraft/world/entity/LivingEntity", "addEffect", "(Lnet/minecraft/world/effect/MobEffectInstance;)Z", "addEffect", "(L" + cMei + ";)Z" },
                { "net/minecraft/world/entity/LivingEntity", "removeEffect", "(Lnet/minecraft/core/Holder;)Z", "removeEffect", "(L" + cHol + ";)Z" },
                { "net/minecraft/resources/Identifier", "tryParse", "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", "tryParse", "(Ljava/lang/String;)L" + W8Id26.class.getName().replace('.', '/') + ";" },
                { "net/minecraft/core/Registry", "containsKey", "(Lnet/minecraft/resources/Identifier;)Z", "containsKey", "(L" + W8Id26.class.getName().replace('.', '/') + ";)Z" },
                { "net/minecraft/core/Registry", "getValue", "(Lnet/minecraft/resources/Identifier;)Ljava/lang/Object;", "getValue", "(L" + W8Id26.class.getName().replace('.', '/') + ";)Ljava/lang/Object;" },
                { "net/minecraft/core/Registry", "wrapAsHolder", "(Ljava/lang/Object;)Lnet/minecraft/core/Holder;", "wrapAsHolder", "(Ljava/lang/Object;)L" + cHol + ";" },
                { "net/minecraft/core/Holder", "direct", "(Ljava/lang/Object;)Lnet/minecraft/core/Holder;", "direct", "(Ljava/lang/Object;)L" + cHol + ";" },
                { Mc26PatchPlan.CLS_LEVEL, "getEntity", "(I)Lnet/minecraft/world/entity/Entity;", "getEntity", "(I)L" + cEnt + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT_SERVER, "getAllLevels", "()Ljava/lang/Iterable;", "getAllLevels", "()Ljava/lang/Iterable;" },
                { "net/minecraft/commands/CommandSourceStack", "getEntity", "()Lnet/minecraft/world/entity/Entity;", "getEntity", "()L" + cEnt + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT_SERVER, "getPlayerList", "()Lnet/minecraft/server/players/PlayerList;", "getPlayerList", "()L" + cPl + ";" },
                { Mc26PatchPlan.CLS_PLAYER_LIST, "broadcastSystemMessage", "(Lnet/minecraft/network/chat/Component;Z)V", "broadcastSystemMessage", "(L" + cCmp + ";Z)V" },
                { "net/minecraft/network/chat/Component", "literal", "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;", "literal", "(Ljava/lang/String;)L" + cCmp + ";" },
            }
        );
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_COMMAND_EXEC;
        final String[] seenCmd = { null };
        final long[] seenActor = { -1L };
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_COMMAND_EXEC) {
                    seenActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    int n = frame.getInt(HostAbi.HF_STATUS_LEN);
                    byte[] raw = new byte[n];
                    frame.getBytes(HostAbi.HF_STATUS_DATA, raw, 0, n);
                    seenCmd[0] = new String(raw, StandardCharsets.UTF_8);
                }
                return 0;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v46-eff"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rt.loadMappings(mvEff);
            rt.init(0L);
            MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
            rt.setServerCommandListener(ad);
            V46Lvl26 lvl = new V46Lvl26();
            V46Liv26 liv = new V46Liv26(88);
            lvl.ents.add(liv);
            V46Srv26 srv = new V46Srv26(lvl);
            Field fSrv = HostSuite.privateField(MinecraftAdapter26.class, "serverInstance");
            fSrv.set(ad, srv);

            ad.onCommandExec(new V46Css26(liv), "/ember status", HostAbi.MC_26_1_2);
            checkEq(88L, seenActor[0], "v46-26: CommandSourceStack senderId == 88");
            check("ember status".equals(seenCmd[0]), "v46-26: command text stripped '/'");
            checkEq(0L, rt.hostFrame().getInt(HostAbi.HF_STATUS_LEN), "v46-26: HF_STATUS_LEN zeroed");

            V46EffReg26.MOB_EFFECT.byKey.clear();
            Object hasteObj = "haste";
            Object wardObj = "ward";
            V46EffReg26.MOB_EFFECT.byKey.put("minecraft:haste", hasteObj);
            V46EffReg26.MOB_EFFECT.byKey.put("minecraft:slowness", "slowness");
            ad.registerCustomEffect(1005, wardObj);

            byte[] pAdd = new byte[16];
            Xxh64.putLe32(pAdd, 0, 88);
            pAdd[4] = 3; pAdd[5] = 0; pAdd[6] = 3; pAdd[7] = 1;
            Xxh64.putLe32(pAdd, 8, 150);
            byte[] rAdd = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EFFECT_SYNC, 0, pAdd, 0, 16);
            rt.rings().serverCmd.tryPush(rAdd, 0, rAdd.length);
            rt.drainServerCommands();
            checkEq(0L, countDiag26(rt.diagnostics(), "CMD_SERVER_UNHANDLED"), "v46-26: CMD_EFFECT_SYNC not unhandled");
            checkEq(1L, liv.added.size(), "v46-26: vanilla effect added");
            check(hasteObj.equals(liv.added.get(0).holder.val), "v46-26: vanilla effect value");
            check(liv.added.get(0).ambient && !liv.added.get(0).visible, "v46-26: flags ambient=1, visible=0");

            byte[] pCus = new byte[16];
            Xxh64.putLe32(pCus, 0, 88);
            pCus[4] = (byte) (1005 & 0xFF); pCus[5] = (byte) ((1005 >>> 8) & 0xFF);
            pCus[6] = 0; pCus[7] = 3;
            Xxh64.putLe32(pCus, 8, 90);
            check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, pCus, 0, 16), "v46-26: custom effect handled");
            checkEq(2L, liv.added.size(), "v46-26: custom effect added");
            check(wardObj.equals(liv.added.get(1).holder.val), "v46-26: custom effect value");

            byte[] pRem = new byte[16];
            Xxh64.putLe32(pRem, 0, 88);
            pRem[4] = 3; pRem[5] = 0;
            Xxh64.putLe32(pRem, 8, -1);
            check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, pRem, 0, 16), "v46-26: remove effect handled");
            checkEq(1L, liv.removed.size(), "v46-26: effect removed");
            check(hasteObj.equals(liv.removed.get(0).val), "v46-26: removed haste");

            byte[] bcPayload = "PROBE_BROADCAST".getBytes(StandardCharsets.UTF_8);
            byte[] bcRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 1, bcPayload, 0, bcPayload.length);
            rt.rings().serverCmd.tryPush(bcRec, 0, bcRec.length);
            rt.drainServerCommands();
            checkEq(0L, countDiag26(rt.diagnostics(), "CMD_SERVER_UNHANDLED"), "i21-26: CMD_CHAT server broadcast handled");
            checkEq(1L, srv.playerList.messages.size(), "i21-26: broadcastSystemMessage called once");
            check("PROBE_BROADCAST".equals(srv.playerList.messages.get(0)), "i21-26: broadcast text matches");
            check(!srv.playerList.overlays.get(0).booleanValue(), "i21-26: broadcast overlay is false");
        } finally {
            rt.shutdown();
        }
    }

    public static final class V60Vec4f26 {
        public float x, y, z, w;
        public V60Vec4f26(float x, float y, float z, float w) { this.x = x; this.y = y; this.z = z; this.w = w; }
    }
    public static final class V60FogData26 {
        public V60Vec4f26 color = new V60Vec4f26(0.1f, 0.2f, 0.3f, 1.0f);
        public float environmentalStart = 8.0f;
        public float environmentalEnd = 64.0f;
    }
    public static final class V60SkyRs26 { public int skyColor = 0x3366CC; }
    public static final class V60CamRs26 { public V60FogData26 fogData = new V60FogData26(); }
    public static final class V60LvlRs26 {
        public V60CamRs26 cameraRenderState = new V60CamRs26();
        public V60SkyRs26 skyRenderState = new V60SkyRs26();
    }
    public static final class V60GameRs26 { public V60LvlRs26 levelRenderState = new V60LvlRs26(); }
    public static final class V60Gr26 {
        public final V60GameRs26 grs = new V60GameRs26();
        public V60GameRs26 getGameRenderState() { return grs; }
    }
    public static final class V60Mc26 { public final V60Gr26 gameRenderer = new V60Gr26(); }
    public enum V60EffCat26 { BENEFICIAL, HARMFUL, NEUTRAL }
    public static class V60MobEffect26 {
        protected V60MobEffect26(V60EffCat26 cat, int color) {}
    }
    public static final class V60EffReg26 {
        public static final V60EffReg26 MOB_EFFECT = new V60EffReg26();
        public final Map<String, Object> byKey = new LinkedHashMap<String, Object>();
        public boolean containsKey(W8Id26 id) { return id != null && byKey.containsKey(id.id); }
        public Object getValue(W8Id26 id) { return id != null ? byKey.get(id.id) : null; }
        public static Object register(V60EffReg26 r, W8Id26 id, Object v) { r.byKey.put(id.id, v); return v; }
        public V46Holder26 wrapAsHolder(Object v) { return new V46Holder26(v); }
    }
    public static final class V60ProxyBlk26 {
        public final int marrowDefId;
        public V60ProxyBlk26(int id) { this.marrowDefId = id; }
    }
    public static final class V60Bs26 {
        public final V60ProxyBlk26 blk;
        public V60Bs26(V60ProxyBlk26 blk) { this.blk = blk; }
        public V60ProxyBlk26 getBlock() { return blk; }
    }
    public static final class V60Pos26 {
        public final long packed;
        public V60Pos26(long packed) { this.packed = packed; }
        public long asLong() { return packed; }
    }
    public static final class V60Hit26 {
        public final V60Pos26 pos;
        public V60Hit26(V60Pos26 pos) { this.pos = pos; }
        public V60Pos26 getBlockPos() { return pos; }
    }
    public static final class V60Lvl26 {
        public boolean clientSide;
        public V60Bs26 state;
        public final List<V46Ent26> ents = new ArrayList<V46Ent26>();
        public boolean isClientSide() { return clientSide; }
        public V60Bs26 getBlockState(V60Pos26 p) { return state; }
        public V46Ent26 getEntity(int id) {
            for (V46Ent26 e : ents) { if (e.id == id) { return e; } }
            return null;
        }
    }
    public static final class V60Srv26 {
        public final V60Lvl26 lvl;
        public V60Srv26(V60Lvl26 lvl) { this.lvl = lvl; }
        public Iterable<V60Lvl26> getAllLevels() { return Collections.singletonList(lvl); }
    }

    private static byte[] buildMcntEffects26(String[] ids, long[] hashes) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size(); lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] pb = pool.toByteArray();
        int poolOff = ProxyEntityFactory.MCNT_HEADER_AND_DIR_BYTES;
        int effOff = poolOff + pb.length;
        int total = effOff + ids.length * ProxyEntityFactory.STRIDE_EFFECT;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ProxyEntityFactory.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ProxyEntityFactory.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ProxyEntityFactory.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, pb.length);
        int db = ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_EFFECT * ProxyEntityFactory.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, db, effOff);
        Xxh64.putLe32(raw, db + 4, ids.length);
        Xxh64.putLe32(raw, db + 8, ProxyEntityFactory.STRIDE_EFFECT);
        System.arraycopy(pb, 0, raw, poolOff, pb.length);
        for (int i = 0; i < ids.length; i++) {
            int at = effOff + i * ProxyEntityFactory.STRIDE_EFFECT;
            HostCoreRuntime.putLe64(raw, at, hashes[i]);
            Xxh64.putLe32(raw, at + 8, offs[i]);
            Xxh64.putLe32(raw, at + 12, lens[i]);
            Xxh64.putLe32(raw, at + 16, 0xFF00FF00);
        }
        return raw;
    }

    private static void testFogSkyEffectsAndBlockInteractDefId(Path tmp) throws Exception {
        ProxyEntityFactory.resetForTest();
        V60EffReg26.MOB_EFFECT.byKey.clear();
        try {
            String cId = W8Id26.class.getName().replace('.', '/');
            String cV4 = V60Vec4f26.class.getName().replace('.', '/');
            String cFd = V60FogData26.class.getName().replace('.', '/');
            String cSrs = V60SkyRs26.class.getName().replace('.', '/');
            String cCrs = V60CamRs26.class.getName().replace('.', '/');
            String cLrs = V60LvlRs26.class.getName().replace('.', '/');
            String cGrs = V60GameRs26.class.getName().replace('.', '/');
            String cGr = V60Gr26.class.getName().replace('.', '/');
            String cMc = V60Mc26.class.getName().replace('.', '/');
            String cReg = V60EffReg26.class.getName().replace('.', '/');
            String cEnt = V46Ent26.class.getName().replace('.', '/');
            String cLiv = V46Liv26.class.getName().replace('.', '/');
            String cHol = V46Holder26.class.getName().replace('.', '/');
            String cMei = V46Mei26.class.getName().replace('.', '/');
            String cBlk = V60ProxyBlk26.class.getName().replace('.', '/');
            String cBs = V60Bs26.class.getName().replace('.', '/');
            String cPos = V60Pos26.class.getName().replace('.', '/');
            String cHit = V60Hit26.class.getName().replace('.', '/');
            String cLvl = V60Lvl26.class.getName().replace('.', '/');
            String cSrv = V60Srv26.class.getName().replace('.', '/');
            byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
                new String[][] {
                    { Mc26PatchPlan.CLS_MINECRAFT, cMc },
                    { Mc26PatchPlan.CLS_GAME_RENDERER, cGr },
                    { "net/minecraft/client/renderer/state/GameRenderState", cGrs },
                    { "net/minecraft/client/renderer/state/level/LevelRenderState", cLrs },
                    { "net/minecraft/client/renderer/state/level/CameraRenderState", cCrs },
                    { "net/minecraft/client/renderer/state/level/SkyRenderState", cSrs },
                    { "net/minecraft/client/renderer/fog/FogData", cFd },
                    { "org/joml/Vector4f", cV4 },
                    { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, cReg },
                    { "net/minecraft/core/Registry", cReg },
                    { "net/minecraft/resources/Identifier", cId },
                    { "net/minecraft/world/effect/MobEffect", V60MobEffect26.class.getName().replace('.', '/') },
                    { "net/minecraft/world/effect/MobEffectCategory", V60EffCat26.class.getName().replace('.', '/') },
                    { "net/minecraft/world/effect/MobEffectInstance", cMei },
                    { "net/minecraft/core/Holder", cHol },
                    { "net/minecraft/world/entity/Entity", cEnt },
                    { "net/minecraft/world/entity/LivingEntity", cLiv },
                    { Mc26PatchPlan.CLS_LEVEL, cLvl },
                    { Mc26PatchPlan.CLS_SERVER_LEVEL, cLvl },
                    { Mc26PatchPlan.CLS_MINECRAFT_SERVER, cSrv },
                    { "net/minecraft/core/BlockPos", cPos },
                    { "net/minecraft/world/phys/BlockHitResult", cHit },
                    { "net/minecraft/world/level/block/Block", cBlk },
                    { "net/minecraft/world/level/block/state/BlockState", cBs },
                    { "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase", cBs },
                },
                new String[][] {
                    { Mc26PatchPlan.CLS_MINECRAFT, "gameRenderer", "gameRenderer", "L" + cGr + ";" },
                    { "net/minecraft/client/renderer/state/GameRenderState", "levelRenderState", "levelRenderState", "L" + cLrs + ";" },
                    { "net/minecraft/client/renderer/state/level/LevelRenderState", "cameraRenderState", "cameraRenderState", "L" + cCrs + ";" },
                    { "net/minecraft/client/renderer/state/level/LevelRenderState", "skyRenderState", "skyRenderState", "L" + cSrs + ";" },
                    { "net/minecraft/client/renderer/state/level/SkyRenderState", "skyColor", "skyColor", "I" },
                    { "net/minecraft/client/renderer/state/level/CameraRenderState", "fogData", "fogData", "L" + cFd + ";" },
                    { "net/minecraft/client/renderer/fog/FogData", "color", "color", "L" + cV4 + ";" },
                    { "net/minecraft/client/renderer/fog/FogData", "environmentalStart", "environmentalStart", "F" },
                    { "net/minecraft/client/renderer/fog/FogData", "environmentalEnd", "environmentalEnd", "F" },
                    { "org/joml/Vector4f", "x", "x", "F" },
                    { "org/joml/Vector4f", "y", "y", "F" },
                    { "org/joml/Vector4f", "z", "z", "F" },
                    { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "MOB_EFFECT", "MOB_EFFECT", "L" + cReg + ";" },
                },
                new String[][] {
                    { Mc26PatchPlan.CLS_GAME_RENDERER, "getGameRenderState", "()Lnet/minecraft/client/renderer/state/GameRenderState;", "getGameRenderState", "()L" + cGrs + ";" },
                    { "net/minecraft/resources/Identifier", "tryParse", "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", "tryParse", "(Ljava/lang/String;)L" + cId + ";" },
                    { "net/minecraft/core/Registry", "containsKey", "(Lnet/minecraft/resources/Identifier;)Z", "containsKey", "(L" + cId + ";)Z" },
                    { "net/minecraft/core/Registry", "getValue", "(Lnet/minecraft/resources/Identifier;)Ljava/lang/Object;", "getValue", "(L" + cId + ";)Ljava/lang/Object;" },
                    { "net/minecraft/core/Registry", "register", "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/Identifier;Ljava/lang/Object;)Ljava/lang/Object;", "register", "(L" + cReg + ";L" + cId + ";Ljava/lang/Object;)Ljava/lang/Object;" },
                    { "net/minecraft/core/Registry", "wrapAsHolder", "(Ljava/lang/Object;)Lnet/minecraft/core/Holder;", "wrapAsHolder", "(Ljava/lang/Object;)L" + cHol + ";" },
                    { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
                    { "net/minecraft/world/entity/LivingEntity", "addEffect", "(Lnet/minecraft/world/effect/MobEffectInstance;)Z", "addEffect", "(L" + cMei + ";)Z" },
                    { "net/minecraft/world/entity/LivingEntity", "removeEffect", "(Lnet/minecraft/core/Holder;)Z", "removeEffect", "(L" + cHol + ";)Z" },
                    { Mc26PatchPlan.CLS_LEVEL, "isClientSide", "()Z", "isClientSide", "()Z" },
                    { Mc26PatchPlan.CLS_LEVEL, "getBlockState", "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;", "getBlockState", "(L" + cPos + ";)L" + cBs + ";" },
                    { Mc26PatchPlan.CLS_LEVEL, "getEntity", "(I)Lnet/minecraft/world/entity/Entity;", "getEntity", "(I)L" + cEnt + ";" },
                    { Mc26PatchPlan.CLS_MINECRAFT_SERVER, "getAllLevels", "()Ljava/lang/Iterable;", "getAllLevels", "()Ljava/lang/Iterable;" },
                    { "net/minecraft/core/BlockPos", "asLong", "()J", "asLong", "()J" },
                    { "net/minecraft/world/phys/BlockHitResult", "getBlockPos", "()Lnet/minecraft/core/BlockPos;", "getBlockPos", "()L" + cPos + ";" },
                    { "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase", "getBlock", "()Lnet/minecraft/world/level/block/Block;", "getBlock", "()L" + cBlk + ";" },
                }
            );
            Path cA = writeClot26(tmp.resolve("v60_a.clot"),
                buildMcntEffects26(new String[] { "x:hi" }, new long[] { 0x9000_0000_0000_0001L }));
            Path cB = writeClot26(tmp.resolve("v60_b.clot"),
                buildMcntEffects26(new String[] { "y:lo" }, new long[] { 3L }));

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_BLOCK_INTERACT;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v60-rt"), HostAbi.MC_26_1_2, true, false, false);
            try {
                rt.loadMappings(mv);
                rt.mountClots(Arrays.asList(cA, cB));
                rt.init(0L);
                MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
                V60Mc26 mc = new V60Mc26();
                V60Lvl26 lvl = new V60Lvl26();
                V46Liv26 liv = new V46Liv26(33);
                lvl.ents.add(liv);
                Field fMc = HostSuite.privateField(MinecraftAdapter26.class, "minecraftInstance");
                fMc.set(ad, mc);
                Field fSrv = HostSuite.privateField(MinecraftAdapter26.class, "serverInstance");
                fSrv.set(ad, new V60Srv26(lvl));
                ad.install();
                try {
                    // 1. SkyRenderState.skyColor + FogData.color populate uniforms when enabled.
                    rt.shaderGbufferBridge().setEnabled(true);
                    MinecraftAdapter26.onLevelRenderTail(null, null, mc.gameRenderer.grs.levelRenderState.cameraRenderState, null, null);
                    ShaderGbufferBridge.ShaderFrameUniforms u = rt.shaderGbufferBridge().getUniforms();
                    check(Math.abs(u.fogColor[0] - 0.1f) < 1e-6f && Math.abs(u.fogColor[2] - 0.3f) < 1e-6f, "v60-26: FogData.color synced");
                    check(Math.abs(u.skyColor[0] - (0x33 / 255.0f)) < 1e-6f && Math.abs(u.skyColor[2] - (0xCC / 255.0f)) < 1e-6f, "v60-26: SkyRenderState.skyColor synced");
                    check(Float.compare(8.0f, u.fogStart) == 0 && Float.compare(64.0f, u.fogEnd) == 0, "v60-26: FogData range synced");

                    // 2. Canonical effect IDs (0 rejected, 1 -> minecraft:speed) + MCNT registration order.
                    V60EffReg26.MOB_EFFECT.byKey.put("minecraft:speed", "sp26");
                    V60EffReg26.MOB_EFFECT.byKey.put("minecraft:slowness", "sl26");
                    MinecraftAdapter26.onRegisterContentHook();

                    byte[] p0 = new byte[16];
                    Xxh64.putLe32(p0, 0, 33); Xxh64.putLe32(p0, 8, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p0, 0, 16);
                    checkEq(0L, liv.added.size(), "v60-26: EFFECT_NONE rejected");

                    byte[] p1 = new byte[16];
                    Xxh64.putLe32(p1, 0, 33); p1[4] = 1; Xxh64.putLe32(p1, 8, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1, 0, 16);
                    check("sp26".equals(liv.added.get(0).holder.val), "v60-26: EFFECT_SPEED (1) -> minecraft:speed");

                    byte[] p1000 = new byte[16];
                    Xxh64.putLe32(p1000, 0, 33);
                    p1000[4] = (byte) (1000 & 0xFF); p1000[5] = (byte) ((1000 >>> 8) & 0xFF);
                    Xxh64.putLe32(p1000, 8, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1000, 0, 16);
                    check(V60EffReg26.MOB_EFFECT.byKey.get("y:lo") == liv.added.get(1).holder.val, "v60-26: 1000 -> y:lo (hash 3)");

                    // Reload replaces stale mappings (1001 gone when only cA mounted).
                    rt.mountClots(Collections.singletonList(cA));
                    Field fBoot = HostSuite.privateField(MinecraftAdapter26.class, "registriesBootstrapped");
                    fBoot.setBoolean(ad, false);
                    MinecraftAdapter26.onRegisterContentHook();
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1000, 0, 16);
                    check(V60EffReg26.MOB_EFFECT.byKey.get("x:hi") == liv.added.get(2).holder.val, "v60-26: reload remaps 1000 -> x:hi");
                    byte[] p1001 = new byte[16];
                    Xxh64.putLe32(p1001, 0, 33);
                    p1001[4] = (byte) (1001 & 0xFF); p1001[5] = (byte) ((1001 >>> 8) & 0xFF);
                    Xxh64.putLe32(p1001, 8, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1001, 0, 16);
                    checkEq(3L, liv.added.size(), "v60-26: stale 1001 cleared on reload");

                    // 3. useItemOn HEAD + onBlockInteract resolve ProxyBlock marrowDefId=17 -> wire 18 once.
                    V60Pos26 bp = new V60Pos26(WorldEventGate.packBlockPos(3, 65, 9));
                    lvl.state = new V60Bs26(new V60ProxyBlk26(17));
                    V60Hit26 hit = new V60Hit26(bp);
                    MinecraftAdapter26.onUseItemOnHead(null, liv, lvl, null, null, hit);
                    ad.onBlockInteract(17, null, lvl.state, lvl, bp, liv, null, hit, HostAbi.MC_26_1_2);
                    byte[] rec = new byte[16];
                    checkEq(16L, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-26: one EV_BLOCK_INTERACT emitted");
                    checkEq(18L, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-26: resolved rawDefId=17 -> wire 18");
                    checkEq(-1L, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-26: follow-up interact deduplicated");

                    V60Pos26 bp2 = new V60Pos26(WorldEventGate.packBlockPos(4, 65, 9));
                    ad.onBlockInteract(0, null, null, lvl, bp2, liv, null, new V60Hit26(bp2), HostAbi.MC_26_1_2);
                    checkEq(16L, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-26: defId=0 interact emitted");
                    checkEq(18L, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-26: defId=0 resolved to wire 18");

                    V60Pos26 bp3 = new V60Pos26(WorldEventGate.packBlockPos(5, 65, 9));
                    lvl.state = new V60Bs26(new V60ProxyBlk26(0));
                    V60Hit26 hit3 = new V60Hit26(bp3);
                    MinecraftAdapter26.onUseItemOnHead(null, liv, lvl, null, null, hit3);
                    ad.onBlockInteract(0, null, lvl.state, lvl, bp3, liv, null, hit3, HostAbi.MC_26_1_2);
                    checkEq(16L, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-26: rawDefId=0 interact emitted");
                    checkEq(1L, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-26: rawDefId=0 -> wire 1");
                    checkEq(-1L, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-26: rawDefId=0 duplicate deduplicated");
                } finally {
                    ad.uninstall();
                }
            } finally {
                rt.shutdown();
            }
        } finally {
            ProxyEntityFactory.resetForTest();
        }
    }

    public static final class V79Id26 {
        public final String id;
        public V79Id26(String id) { this.id = id; }
        @Override public String toString() { return id; }
    }
    public static final class V79Rk26 {
        public final V79Id26 id;
        public V79Rk26(String id) { this.id = new V79Id26(id); }
        public V79Id26 identifier() { return id; }
    }
    public static final class V79Holder26 {
        public final V79Rk26 key;
        public V79Holder26(String id) { this.key = new V79Rk26(id); }
        public java.util.Optional<V79Rk26> unwrapKey() { return java.util.Optional.of(key); }
    }
    public static final class V79Enchs26 {
        public final Map<V79Holder26, Integer> map = new LinkedHashMap<V79Holder26, Integer>();
        public Set<Map.Entry<V79Holder26, Integer>> entrySet() { return map.entrySet(); }
    }
    public static final class V79Item26 {}
    public static final class V79Stack26 {
        public final V79Item26 item;
        public final int count;
        public final V79Enchs26 enchs = new V79Enchs26();
        public V79Stack26(V79Item26 item, int count) { this.item = item; this.count = count; }
        public boolean isEmpty() { return count <= 0 || item == null; }
        public V79Item26 getItem() { return item; }
        public int getCount() { return count; }
        public V79Enchs26 getEnchantments() { return enchs; }
    }
    public static final class V79Level26 {
        public final boolean client;
        public V79Level26(boolean client) { this.client = client; }
        public boolean isClientSide() { return client; }
    }
    public static final class V79Ent26 {
        public final int id;
        public final V79Level26 level;
        public V79Stack26 mainHand;
        public boolean sneaking;
        public boolean creative;
        public V79Ent26(int id, V79Level26 level) { this.id = id; this.level = level; }
        public int getId() { return id; }
        public V79Level26 level() { return level; }
        public V79Stack26 getMainHandItem() { return mainHand; }
        public boolean isShiftKeyDown() { return sneaking; }
        public boolean isCreative() { return creative; }
    }
    public static final class V79Dmg26 {
        public final V79Ent26 ent;
        public V79Dmg26(V79Ent26 ent) { this.ent = ent; }
        public V79Ent26 getEntity() { return ent; }
    }
    public static final class V79Css26 {
        public final V79Ent26 ent;
        public V79Css26(V79Ent26 ent) { this.ent = ent; }
        public V79Ent26 getEntity() { return ent; }
    }
    public static final class V79CmdCtx26 {
        public final Object src;
        public V79CmdCtx26(Object src) { this.src = src; }
        public Object getSource() { return src; }
    }
    public static final class V79ParseResults {
        public final V79CmdCtx26 ctx;
        public V79ParseResults(Object src) { this.ctx = new V79CmdCtx26(src); }
        public V79CmdCtx26 getContext() { return ctx; }
    }
    public enum V79Hand26 { MAIN_HAND, OFF_HAND }
    public static final class V79Dir26 {
        public final int d;
        public V79Dir26(int d) { this.d = d; }
        public int get3DDataValue() { return d; }
    }
    public static final class V79Pos26 {
        public final long packed;
        public V79Pos26(long packed) { this.packed = packed; }
        public long asLong() { return packed; }
    }
    public static final class V79Uoc26 {
        public final V79Level26 lvl;
        public final V79Ent26 player;
        public final V79Pos26 pos;
        public final V79Dir26 face;
        public final V79Hand26 hand;
        public final V79Stack26 stack;
        public V79Uoc26(V79Level26 lvl, V79Ent26 player, V79Pos26 pos, V79Dir26 face, V79Hand26 hand, V79Stack26 stack) {
            this.lvl = lvl; this.player = player; this.pos = pos; this.face = face; this.hand = hand; this.stack = stack;
        }
        public V79Level26 getLevel() { return lvl; }
        public V79Ent26 getPlayer() { return player; }
        public V79Pos26 getClickedPos() { return pos; }
        public V79Dir26 getClickedFace() { return face; }
        public V79Hand26 getHand() { return hand; }
        public V79Stack26 getItemInHand() { return stack; }
    }
    public static final class V79Spgm26 {
        public final V79Level26 level;
        public final V79Ent26 player;
        public V79Spgm26(V79Level26 level, V79Ent26 player) { this.level = level; this.player = player; }
    }

    private static void testCommandVetoCombatUseOnAndCreative(Path tmp) throws Exception {
        String cId = V79Id26.class.getName().replace('.', '/');
        String cRk = V79Rk26.class.getName().replace('.', '/');
        String cHol = V79Holder26.class.getName().replace('.', '/');
        String cEnc = V79Enchs26.class.getName().replace('.', '/');
        String cItem = V79Item26.class.getName().replace('.', '/');
        String cStk = V79Stack26.class.getName().replace('.', '/');
        String cLvl = V79Level26.class.getName().replace('.', '/');
        String cEnt = V79Ent26.class.getName().replace('.', '/');
        String cDmg = V79Dmg26.class.getName().replace('.', '/');
        String cCss = V79Css26.class.getName().replace('.', '/');
        String cHand = V79Hand26.class.getName().replace('.', '/');
        String cDir = V79Dir26.class.getName().replace('.', '/');
        String cPos = V79Pos26.class.getName().replace('.', '/');
        String cUoc = V79Uoc26.class.getName().replace('.', '/');
        String cSpgm = V79Spgm26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/resources/Identifier", cId },
                { "net/minecraft/resources/ResourceKey", cRk },
                { "net/minecraft/core/Holder", cHol },
                { "net/minecraft/world/item/enchantment/ItemEnchantments", cEnc },
                { "net/minecraft/world/item/Item", cItem },
                { "net/minecraft/world/item/ItemStack", cStk },
                { Mc26PatchPlan.CLS_LEVEL, cLvl },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, cLvl },
                { "net/minecraft/world/entity/Entity", cEnt },
                { "net/minecraft/world/entity/LivingEntity", cEnt },
                { "net/minecraft/world/entity/player/Player", cEnt },
                { "net/minecraft/world/damagesource/DamageSource", cDmg },
                { "net/minecraft/commands/CommandSourceStack", cCss },
                { "net/minecraft/world/InteractionHand", cHand },
                { "net/minecraft/core/Direction", cDir },
                { "net/minecraft/core/BlockPos", cPos },
                { "net/minecraft/world/item/context/UseOnContext", cUoc },
                { Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, cSpgm },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, "level", "level", "L" + cLvl + ";" },
                { Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, "player", "player", "L" + cEnt + ";" },
            },
            new String[][] {
                { "net/minecraft/resources/ResourceKey", "identifier", "()Lnet/minecraft/resources/Identifier;", "identifier", "()L" + cId + ";" },
                { "net/minecraft/core/Holder", "unwrapKey", "()Ljava/util/Optional;", "unwrapKey", "()Ljava/util/Optional;" },
                { "net/minecraft/world/item/enchantment/ItemEnchantments", "entrySet", "()Ljava/util/Set;", "entrySet", "()Ljava/util/Set;" },
                { "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z" },
                { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "getItem", "()L" + cItem + ";" },
                { "net/minecraft/world/item/ItemStack", "getCount", "()I", "getCount", "()I" },
                { "net/minecraft/world/item/ItemStack", "getEnchantments", "()Lnet/minecraft/world/item/enchantment/ItemEnchantments;", "getEnchantments", "()L" + cEnc + ";" },
                { Mc26PatchPlan.CLS_LEVEL, "isClientSide", "()Z", "isClientSide", "()Z" },
                { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
                { "net/minecraft/world/entity/Entity", "level", "()Lnet/minecraft/world/level/Level;", "level", "()L" + cLvl + ";" },
                { "net/minecraft/world/entity/Entity", "isShiftKeyDown", "()Z", "isShiftKeyDown", "()Z" },
                { "net/minecraft/world/entity/LivingEntity", "getMainHandItem", "()Lnet/minecraft/world/item/ItemStack;", "getMainHandItem", "()L" + cStk + ";" },
                { "net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z" },
                { "net/minecraft/world/damagesource/DamageSource", "getEntity", "()Lnet/minecraft/world/entity/Entity;", "getEntity", "()L" + cEnt + ";" },
                { "net/minecraft/commands/CommandSourceStack", "getEntity", "()Lnet/minecraft/world/entity/Entity;", "getEntity", "()L" + cEnt + ";" },
                { "net/minecraft/core/BlockPos", "asLong", "()J", "asLong", "()J" },
                { "net/minecraft/core/Direction", "get3DDataValue", "()I", "get3DDataValue", "()I" },
                { "net/minecraft/world/item/context/UseOnContext", "getLevel", "()Lnet/minecraft/world/level/Level;", "getLevel", "()L" + cLvl + ";" },
                { "net/minecraft/world/item/context/UseOnContext", "getPlayer", "()Lnet/minecraft/world/entity/player/Player;", "getPlayer", "()L" + cEnt + ";" },
                { "net/minecraft/world/item/context/UseOnContext", "getClickedPos", "()Lnet/minecraft/core/BlockPos;", "getClickedPos", "()L" + cPos + ";" },
                { "net/minecraft/world/item/context/UseOnContext", "getClickedFace", "()Lnet/minecraft/core/Direction;", "getClickedFace", "()L" + cDir + ";" },
                { "net/minecraft/world/item/context/UseOnContext", "getHand", "()Lnet/minecraft/world/InteractionHand;", "getHand", "()L" + cHand + ";" },
                { "net/minecraft/world/item/context/UseOnContext", "getItemInHand", "()Lnet/minecraft/world/item/ItemStack;", "getItemInHand", "()L" + cStk + ";" },
            }
        );

        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_COMBAT_DAMAGE | HostAbi.HOOK_ITEM_ACTION | HostAbi.HOOK_BLOCK_BREAK;
        final AtomicInteger cmdCancel = new AtomicInteger();
        final long[] cmdActor = new long[1];
        final AtomicInteger combatCalls = new AtomicInteger();
        final long[] combatSeen = new long[3];
        final int[] combatFlags = new int[1];
        final long[] useOnPos = new long[1];
        final int[] useOnFace = new int[1];
        final int[] useOnFlags = new int[1];
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_COMMAND_EXEC) {
                    cmdActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    return cmdCancel.get();
                }
                if (hookBit == HostAbi.HOOK_COMBAT_DAMAGE) {
                    combatCalls.incrementAndGet();
                    combatSeen[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    combatSeen[1] = frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET);
                    combatSeen[2] = frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH);
                    combatFlags[0] = frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF;
                    return HostAbi.OUT_CANCEL_EVENT;
                }
                if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
                    useOnPos[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                    useOnFace[0] = frame.getInt(HostAbi.HF_CLICKED_FACE);
                    useOnFlags[0] = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                }
                return 0;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v79-26"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
            ad.install();
            try {
                V79Level26 srvLvl = new V79Level26(false);
                V79Level26 cliLvl = new V79Level26(true);
                V79Ent26 attacker = new V79Ent26(301, srvLvl);
                V79Ent26 victim = new V79Ent26(402, srvLvl);
                V79Ent26 cliVictim = new V79Ent26(403, cliLvl);
                V79Item26 item = new V79Item26();
                ad.registerItem("ember:cleaver", item);
                V79Stack26 stack = new V79Stack26(item, 1);
                stack.enchs.map.put(new V79Holder26("ember:scorching"), Integer.valueOf(3));
                attacker.mainHand = stack;

                // 1. onCommandExecVeto unwraps ParseResults -> getContext().getSource()
                cmdCancel.set(HostAbi.OUT_CANCEL_EVENT);
                check(ad.onCommandExecVeto(new V79ParseResults(new V79Css26(attacker)), "/ember color #38BDF8"),
                    "v79-26: onCommandExecVeto returns true on veto");
                checkEq(301L, cmdActor[0], "v79-26: ParseResults unwrapped senderId == 301");
                cmdCancel.set(0);
                check(!ad.onCommandExecVeto(new V79ParseResults(new V79Css26(attacker)), "/other"),
                    "v79-26: onCommandExecVeto returns false without veto");

                // 2. onCombatDamageServer / onCombatDamage
                check(!ad.onCombatDamageServer(null, srvLvl, new V79Dmg26(attacker), 5.0f), "v79-26: null victim -> false");
                check(!ad.onCombatDamageServer(victim, cliLvl, new V79Dmg26(attacker), 5.0f), "v79-26: client serverLevel -> false");
                check(!ad.onCombatDamage(cliVictim, new V79Dmg26(attacker), 5.0f), "v79-26: client entity level -> false");
                checkEq(0L, combatCalls.get(), "v79-26: skipped null/client combat");
                check(ad.onCombatDamageServer(victim, srvLvl, new V79Dmg26(attacker), 9.0f), "v79-26: server combat veto -> true");
                checkEq(301L, combatSeen[0], "v79-26: attackerId == 301");
                checkEq(402L, combatSeen[1], "v79-26: victimId == 402");
                checkEq(ComponentInternBridge.xxh64("ember:cleaver"), combatSeen[2], "v79-26: weaponHash matches");
                checkEq(3L, combatFlags[0], "v79-26: custom enchant level 3 extracted");

                // 3. UseOnTargetListener writes pos64/face/interactFlags right before HOOK_ITEM_ACTION
                attacker.sneaking = true;
                long expectedPos = ProxyItemFactory.UseOnTarget.packPos64(33, -12, 44);
                V79Uoc26 uoc = new V79Uoc26(srvLvl, attacker, new V79Pos26(expectedPos),
                    new V79Dir26(2), V79Hand26.OFF_HAND, stack);
                ProxyItemFactory.dispatchItemUseOn(0, uoc, HostAbi.MC_26_1_2, Object.class);
                checkEq(expectedPos, useOnPos[0], "v79-26: useOn pos64 written");
                checkEq(2L, useOnFace[0], "v79-26: useOn face == 2");
                checkEq(3L, useOnFlags[0], "v79-26: useOn flags == sneaking|offhand (3)");

                // 4. EV_BLOCK_BREAK creative flag
                while (rt.rings().serverEvent.tryPop() != null) {
                    // drain prior events
                }
                attacker.creative = true;
                V79Pos26 bp = new V79Pos26(WorldEventGate.packBlockPos(7, 64, 8));
                V79Spgm26 spgm = new V79Spgm26(srvLvl, attacker);
                check(!MinecraftAdapter26.onDestroyBlockHead(spgm, bp), "v79-26: destroyBlock allowed");
                MinecraftAdapter26.onDestroyBlockTail(spgm, bp);
                byte[] brk = rt.rings().serverEvent.tryPop();
                check(brk != null, "v79-26: EV_BLOCK_BREAK emitted");
                int brkMods = (brk[2] & 0xFF) | ((brk[3] & 0xFF) << 8);
                checkEq(HostCoreRuntime.EV_MOD_CREATIVE, brkMods & HostCoreRuntime.EV_MOD_CREATIVE,
                    "v79-26: creative break sets EV_MOD_CREATIVE (32)");
                checkEq(WorldEventGate.EV_FLAG_CREATIVE,
                    rt.hostFrame().getInt(HostAbi.HF_INTERACT_FLAGS) & WorldEventGate.EV_FLAG_CREATIVE,
                    "v79-26: creative break sets HF_INTERACT_FLAGS creative bit (4)");

                // 5. Uninstall clears UseOnTargetListener (subsequent HOOK_ITEM_ACTION is untargeted and clears stale pos64)
                ad.uninstall();
                useOnPos[0] = -1L;
                long sentinel = ProxyItemFactory.UseOnTarget.packPos64(5, 6, 7);
                rt.hostFrame().putLong(HostAbi.HF_COMBAT_LOOT_POS64, sentinel);
                ProxyItemFactory.dispatchItemUseOn(0, uoc, HostAbi.MC_26_1_2, Object.class);
                checkEq(0L, useOnPos[0],
                    "v79-26: uninstall cleared UseOnTargetListener and cleared stale pos64 on dispatch");
                checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_POS64),
                    "v79-26: uninstall cleared UseOnTargetListener");
            } finally {
                ad.uninstall();
            }
        } finally {
            ProxyItemFactory.setUseOnTargetListener(null);
            rt.shutdown();
        }
    }

    private static void testHeldMetaAndCommittedBreak26(Path tmp) throws Exception {
        String cLvl = V79Level26.class.getName().replace('.', '/');
        String cPos = V79Pos26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { Mc26PatchPlan.CLS_LEVEL, cLvl },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, cLvl },
                { "net/minecraft/core/BlockPos", cPos },
            },
            new String[0][],
            new String[][] {
                { Mc26PatchPlan.CLS_LEVEL, "isClientSide", "()Z", "isClientSide", "()Z" },
                { "net/minecraft/core/BlockPos", "asLong", "()J", "asLong", "()J" },
            }
        );
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_BLOCK_BREAK;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v95-26"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
            ad.install();
            try {
                HostCoreRuntime.HeldStackMetaResolver res = rt.heldStackMetaResolver();
                check(res != null, "v95-26: HeldStackMetaResolver installed");
                checkEq(0, res.resolveStackMetaId(null), "v95-26: null stack meta_id == 0");
                checkEq(0, res.resolveStackMetaId(McComponentSerializers.ModernStack.empty(1L, 0)),
                    "v95-26: empty ModernStack meta_id == 0");

                ad.onInit(new Object(), HostAbi.MC_26_1_2);
                // onBlockBreak (/setblock / affectNeighborsAfterRemoval) sets EV_FLAG_COMMITTED.
                V79Level26 lvl = new V79Level26(false);
                ad.onBlockBreak(1, new Object(), lvl, new V79Pos26(WorldEventGate.packBlockPos(8, 64, 9)), false, HostAbi.MC_26_1_2);
                byte[] ev = rt.rings().serverEvent.tryPop();
                check(ev != null, "v95-26: onBlockBreak emitted EV_BLOCK_BREAK");
                int mods = (ev[2] & 0xFF) | ((ev[3] & 0xFF) << 8);
                checkEq(HostCoreRuntime.EV_MOD_COMMITTED, mods & HostCoreRuntime.EV_MOD_COMMITTED,
                    "v95-26: onBlockBreak sets EV_MOD_COMMITTED");
                checkEq(WorldEventGate.EV_FLAG_COMMITTED,
                    rt.hostFrame().getInt(HostAbi.HF_INTERACT_FLAGS) & WorldEventGate.EV_FLAG_COMMITTED,
                    "v95-26: onBlockBreak sets EV_FLAG_COMMITTED");

                ad.onWorldUnload();
                MinecraftAdapter26.onModelApplyTail(null, null);
                check(rt.vesselMmdl2RegionForTest() == null, "v95-26: null modelManager MMDL2 fails closed");

                ad.uninstall();
                check(rt.heldStackMetaResolver() == null, "v95-26: uninstall clears HeldStackMetaResolver");
            } finally {
                ad.uninstall();
            }
        } finally {
            rt.shutdown();
        }
    }

    public static final class WireSpawnReason26 {
        public static final WireSpawnReason26 COMMAND = new WireSpawnReason26();
    }
    public static final class WireEnt26 {
        public final int id;
        public boolean discarded;
        public double x;
        public double y;
        public double z;
        public WireEnt26(int id) { this.id = id; }
        public int getId() { return id; }
        public void snapTo(double nx, double ny, double nz, float yaw, float pitch) { x = nx; y = ny; z = nz; }
        public void setPos(double nx, double ny, double nz) { x = nx; y = ny; z = nz; }
        public float getYRot() { return 0f; }
        public float getXRot() { return 0f; }
        public void discard() { discarded = true; }
    }
    public static final class WireEntType26 {
        private int nextId = 200;
        public final List<WireEnt26> created = new ArrayList<WireEnt26>();
        public WireEnt26 create(WireLevel26 lvl, WireSpawnReason26 reason) {
            WireEnt26 e = new WireEnt26(nextId++);
            created.add(e);
            return e;
        }
    }
    public static final class WireLevel26 {
        public final Map<Integer, WireEnt26> byId = new HashMap<Integer, WireEnt26>();
        public final List<String> forced = new ArrayList<String>();
        public boolean addFreshEntity(WireEnt26 e) { byId.put(Integer.valueOf(e.id), e); return true; }
        public WireEnt26 getEntity(int id) { return byId.get(Integer.valueOf(id)); }
        public boolean setChunkForced(int cx, int cz, boolean force) {
            forced.add(cx + "," + cz + "=" + force);
            return true;
        }
    }
    public static final class WireSrv26 {
        public final WireLevel26 ow;
        public WireSrv26(WireLevel26 ow) { this.ow = ow; }
        public WireLevel26 overworld() { return ow; }
        public Iterable<WireLevel26> getAllLevels() { return Collections.singletonList(ow); }
    }
    public static final class WireId26 {
        private final String s;
        private WireId26(String s) { this.s = s; }
        public static WireId26 fromNamespaceAndPath(String ns, String path) { return new WireId26(ns + ":" + path); }
        @Override public String toString() { return s; }
        @Override public boolean equals(Object o) { return o instanceof WireId26 && s.equals(((WireId26) o).s); }
        @Override public int hashCode() { return s.hashCode(); }
    }
    public static final class WireCat26 {
        public static final List<WireCat26> SORT_ORDER = new ArrayList<WireCat26>();
        private final WireId26 id;
        public WireCat26(WireId26 id) { this.id = id; }
        public WireId26 id() { return id; }
        public static WireCat26 register(WireId26 id) {
            WireCat26 c = new WireCat26(id);
            SORT_ORDER.add(c);
            return c;
        }
    }
    public static final class WireKey26 {
        public static int resetCalls;
        private final String name;
        public final WireCat26 cat;
        public WireKey26(String name, int keyCode, WireCat26 cat) { this.name = name; this.cat = cat; }
        public String getName() { return name; }
        public WireCat26 getCategory() { return cat; }
        public static void resetMapping() { resetCalls++; }
    }
    public static final class WireOpts26 {
        public WireKey26[] keyMappings = new WireKey26[0];
    }
    public static final class WireMc26 {
        public WireOpts26 options;
        public WireMc26(WireOpts26 o) { this.options = o; }
    }

    private static byte[] buildWireMcntKeybind26(String id, String cat, int glfwKey) {
        byte[] ib = id.getBytes(StandardCharsets.UTF_8);
        byte[] cb = cat.getBytes(StandardCharsets.UTF_8);
        int tblOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = tblOff + HostKeybindBridge.STRIDE_KEYBIND;
        int total = poolOff + ib.length + cb.length;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, ib.length + cb.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + HostKeybindBridge.TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, tblOff);
        Xxh64.putLe32(raw, dirBase + 4, 1);
        Xxh64.putLe32(raw, dirBase + 8, HostKeybindBridge.STRIDE_KEYBIND);
        System.arraycopy(ib, 0, raw, poolOff, ib.length);
        System.arraycopy(cb, 0, raw, poolOff + ib.length, cb.length);
        HostCoreRuntime.putLe64(raw, tblOff, Xxh64.hash(id));
        Xxh64.putLe32(raw, tblOff + 8, 0);
        Xxh64.putLe32(raw, tblOff + 12, ib.length);
        Xxh64.putLe32(raw, tblOff + 16, ib.length);
        Xxh64.putLe32(raw, tblOff + 20, cb.length);
        raw[tblOff + 24] = (byte) (glfwKey & 0xFF);
        raw[tblOff + 25] = (byte) ((glfwKey >>> 8) & 0xFF);
        return raw;
    }

    private static void testShadowGuardEntityChunkKeybindAndNetBridge26(Path tmp) throws Exception {
        WireKey26.resetCalls = 0;
        WireCat26.SORT_ORDER.clear();
        String cMc = WireMc26.class.getName().replace('.', '/');
        String cOpt = WireOpts26.class.getName().replace('.', '/');
        String cKb = WireKey26.class.getName().replace('.', '/');
        String cCat = WireCat26.class.getName().replace('.', '/');
        String cId = WireId26.class.getName().replace('.', '/');
        String cSrv = WireSrv26.class.getName().replace('.', '/');
        String cLvl = WireLevel26.class.getName().replace('.', '/');
        String cEnt = WireEnt26.class.getName().replace('.', '/');
        String cEt = WireEntType26.class.getName().replace('.', '/');
        String cSr = WireSpawnReason26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, cMc },
                { "net/minecraft/client/Options", cOpt },
                { "net/minecraft/client/KeyMapping", cKb },
                { "net/minecraft/client/KeyMapping$Category", cCat },
                { "net/minecraft/resources/Identifier", cId },
                { Mc26PatchPlan.CLS_MINECRAFT_SERVER, cSrv },
                { Mc26PatchPlan.CLS_LEVEL, cLvl },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, cLvl },
                { "net/minecraft/world/entity/Entity", cEnt },
                { "net/minecraft/world/entity/EntityType", cEt },
                { "net/minecraft/world/entity/EntitySpawnReason", cSr },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "options", "options", "L" + cOpt + ";" },
                { "net/minecraft/client/Options", "keyMappings", "keyMappings", "[L" + cKb + ";" },
                { "net/minecraft/client/KeyMapping$Category", "SORT_ORDER", "SORT_ORDER", "Ljava/util/List;" },
                { "net/minecraft/world/entity/EntitySpawnReason", "COMMAND", "COMMAND", "L" + cSr + ";" },
            },
            new String[][] {
                { "net/minecraft/client/KeyMapping", "getName", "()Ljava/lang/String;", "getName", "()Ljava/lang/String;" },
                { "net/minecraft/client/KeyMapping", "getCategory", "()Lnet/minecraft/client/KeyMapping$Category;",
                    "getCategory", "()L" + cCat + ";" },
                { "net/minecraft/client/KeyMapping", "resetMapping", "()V", "resetMapping", "()V" },
                { "net/minecraft/resources/Identifier", "fromNamespaceAndPath",
                    "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;",
                    "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + cId + ";" },
                { "net/minecraft/client/KeyMapping$Category", "register",
                    "(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/KeyMapping$Category;",
                    "register", "(L" + cId + ";)L" + cCat + ";" },
                { "net/minecraft/client/KeyMapping$Category", "id",
                    "()Lnet/minecraft/resources/Identifier;", "id", "()L" + cId + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT_SERVER, "overworld",
                    "()Lnet/minecraft/server/level/ServerLevel;", "overworld", "()L" + cLvl + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT_SERVER, "getAllLevels",
                    "()Ljava/lang/Iterable;", "getAllLevels", "()Ljava/lang/Iterable;" },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, "addFreshEntity",
                    "(Lnet/minecraft/world/entity/Entity;)Z", "addFreshEntity", "(L" + cEnt + ";)Z" },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, "getEntity",
                    "(I)Lnet/minecraft/world/entity/Entity;", "getEntity", "(I)L" + cEnt + ";" },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, "setChunkForced", "(IIZ)Z", "setChunkForced", "(IIZ)Z" },
                { "net/minecraft/world/entity/EntityType", "create",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnReason;)Lnet/minecraft/world/entity/Entity;",
                    "create", "(L" + cLvl + ";L" + cSr + ";)L" + cEnt + ";" },
                { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
                { "net/minecraft/world/entity/Entity", "snapTo", "(DDDFF)V", "snapTo", "(DDDFF)V" },
                { "net/minecraft/world/entity/Entity", "setPos", "(DDD)V", "setPos", "(DDD)V" },
                { "net/minecraft/world/entity/Entity", "getYRot", "()F", "getYRot", "()F" },
                { "net/minecraft/world/entity/Entity", "getXRot", "()F", "getXRot", "()F" },
                { "net/minecraft/world/entity/Entity", "discard", "()V", "discard", "()V" },
            }
        );
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("wire-26"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rt.loadMappings(mv);
            rt.loadContentDefs(buildWireMcntKeybind26("jei:show_recipes", "JEI", 82));
            rt.init(0L);
            MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
            ad.install();
            try {
                // 1. Opcodes 16/17/18/37 + tick flush + onWorldUnload.
                WireLevel26 lvl = new WireLevel26();
                WireSrv26 srv = new WireSrv26(lvl);
                WireEntType26 et = new WireEntType26();
                ad.attachServer(srv);
                ad.registerCustomEntityType(3, et);

                WireEntType26 et0 = new WireEntType26();
                ad.registerCustomEntityType(0, et0);
                byte[] spZero = HostWorldActions.EntitySpawnCommand.encode(0, 0, 5.0, 80.0, -2.0, 555L);
                check(!ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, spZero, 0, spZero.length),
                    "26 CMD_ENTITY_SPAWN rejects reserved wire defId=0");
                checkEq(0L, et0.created.size(), "26 wire defId=0 did not invoke rawDefId=0");
                byte[] spRaw0 = HostWorldActions.EntitySpawnCommand.encode(1, 0, 2.0, 80.0, -1.0, 556L);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, spRaw0, 0, spRaw0.length),
                    "26 CMD_ENTITY_SPAWN wire defId=1 routes to rawDefId=0");
                checkEq(1L, et0.created.size(), "26 rawDefId=0 spawned via wire defId=1");

                long genId = (3L << 32) | 77L;
                byte[] sp = HostWorldActions.EntitySpawnCommand.encode(4, 0, 5.0, 80.0, -2.0, genId);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, sp, 0, sp.length), "26 CMD_ENTITY_SPAWN routed");
                checkEq(1L, et.created.size(), "26 EntityType.create(Level, EntitySpawnReason) called");
                WireEnt26 e = et.created.get(0);
                byte[] sync = HostWorldActions.EntitySyncCommand.encode(
                    e.id, HostWorldActions.ENTITY_SYNC_DIRTY_POS, 11.0, 81.0, -6.0, 0f, 0f, 0f, 0f, 0f);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SYNC, 0, sync, 0, sync.length), "26 CMD_ENTITY_SYNC routed");
                check(e.x == 11.0 && e.y == 81.0 && e.z == -6.0, "26 entity sync updated position");
                byte[] dsp = HostWorldActions.EntityDespawnCommand.encode(genId);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_DESPAWN, 0, dsp, 0, dsp.length), "26 CMD_ENTITY_DESPAWN routed");
                check(e.discarded, "26 entity discarded");

                byte[] cf = HostWorldActions.ChunkForceCommand.encode(0, -2, 8, true);
                check(ad.onServerCommand(HostAbi.CMD_CHUNK_FORCE, 0, cf, 0, cf.length), "26 CMD_CHUNK_FORCE enqueued");
                checkEq(1L, ad.worldActions().pendingChunkForceCount(), "26 pendingChunkForceCount == 1 before tick");
                ad.onServerTick(srv);
                checkEq(0L, ad.worldActions().pendingChunkForceCount(), "26 onServerTick flushed chunk forces");
                checkEq(1L, lvl.forced.size(), "26 setChunkForced invoked once");

                check(ad.onServerCommand(HostAbi.CMD_CHUNK_FORCE, 0, cf, 0, cf.length), "26 re-enqueue chunk force");
                ad.onWorldUnload();
                checkEq(0L, ad.worldActions().pendingChunkForceCount(), "26 onWorldUnload clears pending chunk forces");

                // 2. HostKeybindBridge once-per-Options registration.
                WireOpts26 o1 = new WireOpts26();
                WireMc26 mc = new WireMc26(o1);
                ad.onInit(mc, HostAbi.MC_26_1_2);
                checkEq(1L, o1.keyMappings.length, "26 registers 1 keybind on onInit");
                checkEq(1L, WireKey26.resetCalls, "26 resetMapping called once");
                ad.onTick(mc, HostAbi.MC_26_1_2);
                checkEq(1L, WireKey26.resetCalls, "26 does not re-register for same Options");
                WireOpts26 o2 = new WireOpts26();
                mc.options = o2;
                ad.onTick(mc, HostAbi.MC_26_1_2);
                checkEq(1L, o2.keyMappings.length, "26 registers once on new Options instance");
                checkEq(2L, WireKey26.resetCalls, "26 resetMapping called for new Options");

                // 3. HostNetPayloadBridge fails closed when symbols are missing and keeps loopback intact.
                check(ad.ensureNetPayloadBridge(WireMc26.class.getClassLoader()) == null,
                    "26 ensureNetPayloadBridge returns null without payload symbols");
                check(rt.pushNetC2s(0L, "demo:ping", new byte[] { 4 }, 0, 1), "26 pushNetC2s");
                check(ad.onClientCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                    "26 integrated CMD_NET_SEND returns true preserving loopback");
                check(rt.peekPacketArenaMeta(false, new long[3]), "26 integrated CMD_NET_SEND keeps C2S packet queued");

                // 4. Shadow pass guard in handleTerrainDraw skips dispatch while gb.isInShadowPass() is true.
                rt.setGbufferGlCallbacksForTest(new V9ShadowGl26());
                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 9;
                rt.setGbufferShaderPrograms(true, progs, 0, 55, 1024, 0, 0, 0);
                ShaderGbufferBridge gb = rt.shaderGbufferBridge();
                check(gb.beginShadowPass(), "26 beginShadowPass entered");
                try {
                    check(!MinecraftAdapter26.onTerrainDraw(new Object(), "solid", null),
                        "26 onTerrainDraw returns false while gb.isInShadowPass() is true");
                } finally {
                    gb.endShadowPass();
                }
            } finally {
                ad.uninstall();
            }
        } finally {
            rt.shutdown();
        }
    }


    public static final class Patch26 {
        public static final Patch26 EMPTY = new Patch26("", true);
        public final String tag;
        public final boolean empty;
        public Patch26(String tag, boolean empty) { this.tag = tag; this.empty = empty; }
        public boolean isEmpty() { return empty; }
        @Override public String toString() { return tag; }
    }

    public static final class Stack26 {
        public final Patch26 patch;
        public final boolean fail;
        public Stack26(Patch26 patch, boolean fail) { this.patch = patch; this.fail = fail; }
        public Patch26 getComponentsPatch() {
            if (fail) {
                throw new IllegalStateException("unreadable 26 patch");
            }
            return patch;
        }
    }

    public static final class LanId26 {
        public final String ns;
        public final String path;
        private LanId26(String ns, String path) { this.ns = ns; this.path = path; }
        public static LanId26 fromNamespaceAndPath(String ns, String path) { return new LanId26(ns, path); }
        public String getNamespace() { return ns; }
        public String getPath() { return path; }
        @Override public String toString() { return ns + ":" + path; }
    }
    public interface LanPkt26 {}
    public static final class LanType26 {
        private final LanId26 id;
        public LanType26(LanId26 id) { this.id = id; }
        public LanId26 id() { return id; }
    }
    public interface LanPayload26 { LanType26 type(); }
    public interface LanCodec26 {
        Object decode(Object buf);
        void encode(Object buf, Object val);
    }
    public static class LanBuf26 {
        private byte[] buf = new byte[0];
        public int readableBytes() { return buf.length; }
        public LanBuf26 readBytes(byte[] dst) { System.arraycopy(buf, 0, dst, 0, dst.length); return this; }
        public LanBuf26 writeBytes(byte[] src) { buf = src.clone(); return this; }
    }
    public static final class LanCb26 implements LanPkt26 {
        private final LanPayload26 p;
        public LanCb26(LanPayload26 p) { this.p = p; }
        public LanPayload26 payload() { return p; }
    }
    public static final class LanSb26 implements LanPkt26 {
        private final LanPayload26 p;
        public LanSb26(LanPayload26 p) { this.p = p; }
        public LanPayload26 payload() { return p; }
    }
    public static final class LanConn26 {
        public final List<LanPkt26> sent = new ArrayList<LanPkt26>();
        public void send(LanPkt26 pkt) { sent.add(pkt); }
    }
    public static final class LanPlayer26 {
        private final int id;
        public final LanConn26 connection = new LanConn26();
        public LanPlayer26(int id) { this.id = id; }
        public int getId() { return id; }
    }

    private static void testPortBusSerializerStopClearAndBroadcastDedup26(Path tmp) throws Exception {
        Field fSer = HostSuite.privateField(MinecraftAdapter26.class, "portBusStackSerializer");

        // 1. Missing getComponentsPatch handle -> META_ID_INVALID (not META_ID_EMPTY).
        HostCoreRuntime rtMiss = new HostCoreRuntime(new MockBackend(), tmp.resolve("miss26"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rtMiss.loadMappings(SyntheticMvmap.encode(HostAbi.MC_26_1_2, new String[0][], new String[0][], new String[0][]));
            rtMiss.init(0L);
            MinecraftAdapter26 adMiss = new MinecraftAdapter26(rtMiss);
            @SuppressWarnings("unchecked")
            ComponentInternBridge.StackSerializer<Object> serMiss =
                (ComponentInternBridge.StackSerializer<Object>) fSer.get(adMiss);
            byte[] rawMiss = serMiss.encodeComponents(new Object());
            check(rawMiss != null && rawMiss.length > 0, "26 missing handles returns non-empty invalid marker");
            checkEq(ComponentInternBridge.META_ID_INVALID,
                rtMiss.componentBridge().internStack(new Object(), serMiss),
                "26 missing handles internStack -> META_ID_INVALID");
            checkEq(ComponentInternBridge.META_ID_INVALID,
                rtMiss.componentBridge().lookupIdByBytes(rawMiss, 0, rawMiss.length),
                "26 missing handles lookupIdByBytes -> META_ID_INVALID");
            checkEq(0L, rtMiss.componentBridge().size(), "26 missing handles leaves bridge empty");
        } finally {
            rtMiss.shutdown();
        }

        // 2. Read-only encoding (no ref leak), error -> META_ID_INVALID, and ComponentPatchSerializer.
        String cStk = Stack26.class.getName().replace('.', '/');
        String cPat = Patch26.class.getName().replace('.', '/');
        byte[] mvPat = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/world/item/ItemStack", cStk },
                { "net/minecraft/core/component/DataComponentPatch", cPat },
            },
            new String[][] {
                { "net/minecraft/core/component/DataComponentPatch", "EMPTY", "EMPTY", "L" + cPat + ";" },
            },
            new String[][] {
                { "net/minecraft/world/item/ItemStack", "getComponentsPatch",
                    "()Lnet/minecraft/core/component/DataComponentPatch;",
                    "getComponentsPatch", "()L" + cPat + ";" },
                { "net/minecraft/core/component/DataComponentPatch", "isEmpty", "()Z", "isEmpty", "()Z" },
            }
        );
        HostCoreRuntime rtOk = new HostCoreRuntime(new MockBackend(), tmp.resolve("ok26"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rtOk.loadMappings(mvPat);
            rtOk.init(0L);
            MinecraftAdapter26 adOk = new MinecraftAdapter26(rtOk);
            adOk.install();
            try {
                @SuppressWarnings("unchecked")
                ComponentInternBridge.StackSerializer<Object> serOk =
                    (ComponentInternBridge.StackSerializer<Object>) fSer.get(adOk);
                ComponentInternBridge cb = rtOk.componentBridge();

                check(serOk.encodeComponents(null) == null, "26 null stack -> null");
                check(serOk.encodeComponents(new Stack26(Patch26.EMPTY, false)) == null, "26 EMPTY patch -> null");
                check(serOk.encodeComponents(new Stack26(new Patch26("e", true), false)) == null, "26 isEmpty patch -> null");
                checkEq(ComponentInternBridge.META_ID_INVALID,
                    cb.internStack(new Stack26(Patch26.EMPTY, true), serOk),
                    "26 throwing getComponentsPatch -> META_ID_INVALID");
                checkEq(0L, cb.size(), "26 throwing getComponentsPatch leaves bridge empty");

                Stack26 s1 = new Stack26(new Patch26("prot=4", false), false);
                byte[] ro = serOk.encodeComponents(s1);
                check(ro != null && ro.length > ComponentInternBridge.PATCH_HEADER_BYTES,
                    "26 read-only encode returns canonical MCP1 bytes");
                checkEq(0L, cb.size(), "26 read-only encode does not insert into bridge");
                int id = cb.internStack(s1, serOk);
                checkEq(1L, cb.refCount(id), "26 internStack refCount is 1 (no leaked temp ref)");
                check(Arrays.equals(ro, serOk.encodeComponents(new Stack26(new Patch26("prot=4", false), false))),
                    "26 distinct equal patch encodes identically");
                checkEq(1L, cb.refCount(id), "26 read-only encode keeps refCount 1");
                check(cb.release(id), "26 release succeeds");
                checkEq(0L, cb.refCount(id), "26 release drops refCount to 0");

                // Custom ComponentPatchSerializer encodes without mutating bridge or leaking refs.
                final byte[] customBytes26 = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentInternBridge.ComponentEntry.present("minecraft:damage",
                        ComponentInternBridge.encodeI32Payload(9))));
                rtOk.onServerStop();
                adOk.setComponentPatchSerializer(new MinecraftAdapter26.ComponentPatchSerializer() {
                    @Override
                    public byte[] encode(Object dataComponentPatch) {
                        return customBytes26;
                    }
                });
                check(Arrays.equals(customBytes26, serOk.encodeComponents(new Stack26(new Patch26("custom", false), false))),
                    "26 custom ComponentPatchSerializer encodes canonical bytes");
                checkEq(0L, cb.size(), "26 custom serializer read-only encode leaves bridge empty");
                int cid26 = cb.internStack(new Stack26(new Patch26("custom", false), false), serOk);
                checkEq(1L, cb.refCount(cid26), "26 custom serializer internStack refCount 1");
                adOk.setComponentPatchSerializer(null);
                rtOk.onServerStop();
                checkEq(0L, cb.size(), "26 onServerStop clears bridge after custom serializer");

                // Per-dimension onWorldUnload preserves bridge; integrated onStopServer and remote onSetLevel(null) clear it.
                cb.internStack(s1, serOk);
                check(cb.size() >= 1, "26 bridge populated before unload");
                adOk.onWorldUnload();
                check(cb.size() >= 1, "26 per-dimension onWorldUnload preserves componentBridge");
                MinecraftAdapter26.onStopServer(new Object());
                checkEq(0L, cb.size(), "26 integrated onStopServer clears componentBridge");

                cb.internStack(s1, serOk);
                check(cb.size() >= 1, "26 bridge populated before remote disconnect");
                MinecraftAdapter26.onSetLevel(new Object(), null);
                checkEq(0L, cb.size(), "26 remote onSetLevel(null) clears componentBridge");
            } finally {
                adOk.uninstall();
            }
        } finally {
            rtOk.shutdown();
        }

        // 3. Integrated server broadcast flush does not resend to LAN guest before local client reads.
        String cId = LanId26.class.getName().replace('.', '/');
        String cPkt = LanPkt26.class.getName().replace('.', '/');
        String cTyp = LanType26.class.getName().replace('.', '/');
        String cPay = LanPayload26.class.getName().replace('.', '/');
        String cCod = LanCodec26.class.getName().replace('.', '/');
        String cBuf = LanBuf26.class.getName().replace('.', '/');
        String cCb = LanCb26.class.getName().replace('.', '/');
        String cSb = LanSb26.class.getName().replace('.', '/');
        String cConn = LanConn26.class.getName().replace('.', '/');
        String cPl = LanPlayer26.class.getName().replace('.', '/');
        String mPay = "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
        byte[] mvLan = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/resources/Identifier", cId },
                { "net/minecraft/network/protocol/Packet", cPkt },
                { mPay, cPay },
                { mPay + "$Type", cTyp },
                { "net/minecraft/network/codec/StreamCodec", cCod },
                { "net/minecraft/network/FriendlyByteBuf", cBuf },
                { "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket", cCb },
                { "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", cSb },
                { "net/minecraft/server/network/ServerCommonPacketListenerImpl", cConn },
                { "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl", cConn },
                { "net/minecraft/server/level/ServerPlayer", cPl },
                { "net/minecraft/world/entity/Entity", cPl },
            },
            new String[][] {
                { "net/minecraft/server/level/ServerPlayer", "connection", "connection", "L" + cConn + ";" },
            },
            new String[][] {
                { "net/minecraft/resources/Identifier", "fromNamespaceAndPath",
                    "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;",
                    "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + cId + ";" },
                { "net/minecraft/resources/Identifier", "getNamespace", "()Ljava/lang/String;", "getNamespace", "()Ljava/lang/String;" },
                { "net/minecraft/resources/Identifier", "getPath", "()Ljava/lang/String;", "getPath", "()Ljava/lang/String;" },
                { mPay, "type", "()L" + mPay + "$Type;", "type", "()L" + cTyp + ";" },
                { mPay + "$Type", "<init>", "(Lnet/minecraft/resources/Identifier;)V", "<init>", "(L" + cId + ";)V" },
                { mPay + "$Type", "id", "()Lnet/minecraft/resources/Identifier;", "id", "()L" + cId + ";" },
                { "net/minecraft/network/FriendlyByteBuf", "readBytes",
                    "([B)Lnet/minecraft/network/FriendlyByteBuf;", "readBytes", "([B)L" + cBuf + ";" },
                { "net/minecraft/network/FriendlyByteBuf", "writeBytes",
                    "([B)Lnet/minecraft/network/FriendlyByteBuf;", "writeBytes", "([B)L" + cBuf + ";" },
                { "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket", "<init>",
                    "(L" + mPay + ";)V", "<init>", "(L" + cPay + ";)V" },
                { "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket", "payload",
                    "()L" + mPay + ";", "payload", "()L" + cPay + ";" },
                { "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "<init>",
                    "(L" + mPay + ";)V", "<init>", "(L" + cPay + ";)V" },
                { "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "payload",
                    "()L" + mPay + ";", "payload", "()L" + cPay + ";" },
                { "net/minecraft/server/network/ServerCommonPacketListenerImpl", "send",
                    "(Lnet/minecraft/network/protocol/Packet;)V", "send", "(L" + cPkt + ";)V" },
                { "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl", "send",
                    "(Lnet/minecraft/network/protocol/Packet;)V", "send", "(L" + cPkt + ";)V" },
                { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
            }
        );
        HostCoreRuntime rtLan = new HostCoreRuntime(new MockBackend(), tmp.resolve("lan26"), HostAbi.MC_26_1_2, true, false, false);
        rtLan.loadMappings(mvLan);
        rtLan.init(0L);
        rtLan.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 1L);
        MinecraftAdapter26 adLan = new MinecraftAdapter26(rtLan);
        adLan.install();
        try {
            LanPlayer26 localPl = new LanPlayer26(1);
            LanPlayer26 guestPl = new LanPlayer26(2);
            Field fPlayers = HostSuite.privateField(MinecraftAdapter26.class, "serverPlayers");
            @SuppressWarnings("unchecked")
            Map<Long, Object> pmap = (Map<Long, Object>) fPlayers.get(adLan);
            pmap.put(Long.valueOf(1L), localPl);
            pmap.put(Long.valueOf(2L), guestPl);

            check(rtLan.enqueueNetS2cLocal(0L, VanillaJeiTransferBridge.UTILITY_CHANNEL, new byte[] { 7, 8, 9 }, 0, 3),
                "26 enqueue target-0 broadcast onto S2C ring");
            check(adLan.ensureNetPayloadBridge(LanPlayer26.class.getClassLoader()) != null, "26 ensureNetPayloadBridge bound for LAN test");
            check(adLan.onServerCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                "26 first CMD_NET_SEND flush succeeds");
            checkEq(1L, guestPl.connection.sent.size(), "26 LAN guest received broadcast once on flush 1");
            checkEq(0L, localPl.connection.sent.size(), "26 local player not sent remote packet");
            check(!rtLan.peekPacketArenaMeta(true, new long[3]),
                "26 outbound S2C ring empty after broadcast flush");

            check(adLan.onServerCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                "26 second CMD_NET_SEND flush succeeds");
            checkEq(1L, guestPl.connection.sent.size(), "26 LAN guest does not receive duplicate broadcast on flush 2");
            check(Arrays.equals(new byte[] { 7, 8, 9 }, rtLan.popNetS2c(VanillaJeiTransferBridge.UTILITY_CHANNEL)),
                "26 local client receives broadcast copy from inbound queue");
            check(rtLan.popNetS2c(VanillaJeiTransferBridge.UTILITY_CHANNEL) == null,
                "26 local broadcast copy consumed once");

            MockBackend bSp = new MockBackend();
            bSp.hooksMask = HostAbi.HOOK_NET_S2C;
            final AtomicInteger s2cHits = new AtomicInteger();
            bSp.onDispatch = new MockBackend.DispatchCallback() {
                @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                    if (hookBit == HostAbi.HOOK_NET_S2C) {
                        s2cHits.incrementAndGet();
                    }
                    return 0;
                }
            };
            HostCoreRuntime rtSp = new HostCoreRuntime(bSp, tmp.resolve("sp-net26"), HostAbi.MC_26_1_2, true, false, false);
            rtSp.init(0L);
            MinecraftAdapter26 adSp = new MinecraftAdapter26(rtSp);
            try {
                check(rtSp.enqueueNetS2cLocal(0L, "demo:sp", new byte[] { 9 }, 0, 1), "26 sp enqueue S2C");
                rtSp.onClientTick(null, HostAbi.MC_26_1_2);
                checkEq(1L, s2cHits.get(), "26 sp initial HOOK_NET_S2C fired");
                rtSp.onClientTick(null, HostAbi.MC_26_1_2);
                checkEq(1L, s2cHits.get(), "26 sp unread packet does not re-fire without doorbell");
                check(adSp.onServerCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                    "26 sp CMD_NET_SEND returns true");
                rtSp.onClientTick(null, HostAbi.MC_26_1_2);
                checkEq(2L, s2cHits.get(), "26 sp CMD_NET_SEND sets pendingS2cNotify and fires HOOK_NET_S2C");
            } finally {
                rtSp.shutdown();
            }
        } finally {
            adLan.uninstall();
            rtLan.shutdown();
        }
    }

    public static final class OpaqueItem26 {}

    public static final class OpaquePatch26 {
        public static final OpaquePatch26 EMPTY = new OpaquePatch26("", true);
        public final String tag;
        public final boolean empty;
        public OpaquePatch26(String tag, boolean empty) { this.tag = tag; this.empty = empty; }
        public boolean isEmpty() { return empty; }
        @Override public String toString() { return tag; }
    }

    public static final class OpaqueStack26 {
        public final OpaqueItem26 item;
        public int count;
        public OpaquePatch26 patch;
        public OpaqueStack26(OpaqueItem26 item, int count) {
            this.item = item;
            this.count = count;
        }
        public OpaqueStack26(OpaqueItem26 item, int count, OpaquePatch26 patch) {
            this.item = item;
            this.count = count;
            this.patch = patch;
        }
        public OpaquePatch26 getComponentsPatch() { return patch; }
        public void applyComponentsAndValidate(OpaquePatch26 p) { this.patch = p; }
    }

    private static void testOpaquePortBusRebuildAndResolverEpoch26(Path tmp) throws Exception {
        String cItm = OpaqueItem26.class.getName().replace('.', '/');
        String cStk = OpaqueStack26.class.getName().replace('.', '/');
        String cPat = OpaquePatch26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/world/level/ItemLike", cItm },
                { "net/minecraft/world/item/Item", cItm },
                { "net/minecraft/world/item/ItemStack", cStk },
                { "net/minecraft/core/component/DataComponentPatch", cPat },
            },
            new String[][] {
                { "net/minecraft/core/component/DataComponentPatch", "EMPTY", "EMPTY", "L" + cPat + ";" },
            },
            new String[][] {
                { "net/minecraft/world/item/ItemStack", "<init>",
                    "(Lnet/minecraft/world/level/ItemLike;I)V",
                    "<init>", "(L" + cItm + ";I)V" },
                { "net/minecraft/world/item/ItemStack", "getComponentsPatch",
                    "()Lnet/minecraft/core/component/DataComponentPatch;",
                    "getComponentsPatch", "()L" + cPat + ";" },
                { "net/minecraft/world/item/ItemStack", "applyComponentsAndValidate",
                    "(Lnet/minecraft/core/component/DataComponentPatch;)V",
                    "applyComponentsAndValidate", "(L" + cPat + ";)V" },
                { "net/minecraft/core/component/DataComponentPatch", "isEmpty", "()Z", "isEmpty", "()Z" },
            }
        );
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("opaque26"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            check(!rt.hasModernComponentPatchBridge(), "26 test runs without modern HostPatchBridge");
            MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
            final String itemId = "minecraft:diamond_sword";
            final OpaqueItem26 swordItem = new OpaqueItem26();
            final long itemHash = ad.registerItem(itemId, swordItem);

            Field fHostMap = HostSuite.privateField(MinecraftAdapter26.class, "hostPatchByMetaId");
            @SuppressWarnings("unchecked")
            Map<Integer, Object> hostPatchMap = (Map<Integer, Object>) fHostMap.get(ad);

            Field fMetaMap = HostSuite.privateField(MinecraftAdapter26.class, "metaIdByHostPatch");
            @SuppressWarnings("unchecked")
            Map<Object, Integer> metaIdMap = (Map<Object, Integer>) fMetaMap.get(ad);

            Field fSer = HostSuite.privateField(MinecraftAdapter26.class, "portBusStackSerializer");
            @SuppressWarnings("unchecked")
            ComponentInternBridge.StackSerializer<Object> ser =
                (ComponentInternBridge.StackSerializer<Object>) fSer.get(ad);

            final OpaqueStack26[] slots = new OpaqueStack26[2];
            final OpaquePatch26 patchA = new OpaquePatch26("opaque_26=prot4", false);
            slots[0] = new OpaqueStack26(swordItem, 1, patchA);
            VanillaPortBusBridge.ContainerOps ops = new VanillaPortBusBridge.ContainerOps() {
                @Override public boolean isProxy(Object obj) { return false; }
                @Override public Object resolveContainer(Object level, int x, int y, int z) { return slots; }
                @Override public boolean isSided(Object container) { return false; }
                @Override public int getContainerSize(Object container) { return slots.length; }
                @Override public int[] getSlotsForFace(Object container, int face) { return null; }
                @Override public Object getItem(Object container, int slot) { return slots[slot]; }
                @Override public void setItem(Object container, int slot, Object stack) { slots[slot] = (OpaqueStack26) stack; }
                @Override public int getMaxStackSize(Object container) { return 64; }
                @Override public boolean canPlaceItem(Object container, int slot, Object stack) { return true; }
                @Override public boolean canPlaceItemThroughFace(Object container, int slot, Object stack, int face) { return true; }
                @Override public boolean canTakeItemThroughFace(Object container, int slot, Object stack, int face) { return true; }
                @Override public void setChanged(Object container) {}
                @Override public boolean isStackEmpty(Object stack) { return stack == null || ((OpaqueStack26) stack).count <= 0; }
                @Override public int getStackCount(Object stack) { return stack == null ? 0 : ((OpaqueStack26) stack).count; }
                @Override public int getStackMaxSize(Object stack) { return 1; }
                @Override public Object copyStackWithCount(Object stack, int newCount) {
                    OpaqueStack26 s = (OpaqueStack26) stack;
                    return new OpaqueStack26(s.item, newCount, s.patch);
                }
                @Override public String getStackItemId(Object stack) { return stack == null ? null : itemId; }
                @Override public Object emptyStack() { return null; }
                @Override public Object createStack(String id, int count, int metaId, byte[] canonicalMcp1) { return null; }
            };

            ComponentInternBridge cb = rt.componentBridge();
            VanillaPortBusBridge pb = new VanillaPortBusBridge(ops, cb, ser, null);
            HostWorldActions.ReflectiveItemStackResolver waRes =
                (HostWorldActions.ReflectiveItemStackResolver) ad.worldActions().itemResolver();
            int id28 = HostWorldActions.foldId28(itemHash);

            // Read-only scan and simulated extract must not populate adapter caches or bridge.
            pb.querySummary(slots, VanillaPortBusBridge.FACE_NONE, true);
            checkEq(0L, cb.size(), "26 read-only port-bus scan leaves bridge empty");
            checkEq(0L, hostPatchMap.size(), "26 read-only port-bus scan leaves hostPatchByMetaId empty");
            checkEq(0L, metaIdMap.size(), "26 read-only port-bus scan leaves metaIdByHostPatch empty");
            VanillaPortBusBridge.TransferResult simExt =
                pb.extractItem(slots, VanillaPortBusBridge.FACE_NONE, itemId, 0, 1L, true, false);
            checkEq(1L, simExt.moved, "26 simulated extract sees opaque sword");
            checkEq(0L, cb.size(), "26 simulated extract leaves bridge empty");
            checkEq(0L, hostPatchMap.size(), "26 simulated extract leaves hostPatchByMetaId empty");

            // Owning extract interns and caches patchA without an extra retain; reinsert rebuilds patchA.
            VanillaPortBusBridge.TransferResult ext =
                pb.extractItem(slots, VanillaPortBusBridge.FACE_NONE, itemId, 0, 1L, false, false);
            checkEq(1L, ext.moved, "26 owning extract removes 1 opaque sword");
            int metaId = ext.metaId;
            check(metaId != ComponentInternBridge.META_ID_EMPTY && metaId != ComponentInternBridge.META_ID_INVALID,
                "26 owning extract assigns valid metaId");
            checkEq(0L, cb.refCount(metaId), "26 owning extract releases temporary ref with no extra retain");
            check(hostPatchMap.get(Integer.valueOf(metaId)) == patchA,
                "26 owning extract caches original opaque patch under returned metaId");

            VanillaPortBusBridge.TransferResult ins =
                pb.insertItem(slots, VanillaPortBusBridge.FACE_NONE, itemId, metaId, 1L, false, true);
            check(ins.rejectReason == VanillaPortBusBridge.RejectReason.NONE,
                "26 reinsert of newly interned opaque sword succeeds (actual=" + ins.rejectReason + ")");
            checkEq(1L, ins.moved, "26 reinsert moved 1 opaque sword");
            check(slots[0] != null && slots[0].patch == patchA,
                "26 reinserted sword preserves original opaque patch");
            checkEq(metaId, cb.internStack(slots[0], ser), "26 direct internStack matches metaId");
            checkEq(1L, cb.refCount(metaId), "26 direct internStack holds refCount 1 (no extra retain)");
            check(cb.release(metaId), "26 release metaId succeeds");
            checkEq(0L, cb.refCount(metaId), "26 refCount drops to 0 after release");

            // Persistent worldActionsResolver resolves patchA before reset and rejects recycled ID after reset.
            OpaqueStack26 dropBefore = (OpaqueStack26) waRes.resolveItemStack(0L, id28, 1, metaId);
            check(dropBefore != null && dropBefore.patch == patchA,
                "26 worldActionsResolver resolves patchA before onServerStop");

            ad.onWorldUnload();
            OpaqueStack26 dropAfterDimUnload = (OpaqueStack26) waRes.resolveItemStack(0L, id28, 1, metaId);
            check(dropAfterDimUnload != null && dropAfterDimUnload.patch == patchA,
                "26 per-dimension onWorldUnload preserves worldActionsResolver patch");

            rt.onServerStop();
            McComponentSerializers.ModernStack otherModern =
                new McComponentSerializers.ModernStack(itemHash, 1,
                    Collections.singletonMap(ComponentInternBridge.KEY_DAMAGE,
                        java.util.Optional.<Object>of(Integer.valueOf(42))));
            int recycledId = rt.internModernStack(otherModern);
            checkEq(metaId, recycledId, "26 internModernStack recycles metaId 1 after onServerStop");
            check(waRes.resolveItemStack(0L, id28, 1, recycledId) == null,
                "26 drop rejects recycled metaId instead of inheriting previous world's patch");
            check(ser.decodeStack(itemHash, 1, recycledId, cb.lookupBytes(recycledId)) == null,
                "26 adapter decodeStack rejects recycled metaId after onServerStop");
        } finally {
            rt.shutdown();
        }
    }

    private static void testDropSuppressionNetS2cAndBeforeWorldLoad26(Path tmp) throws Exception {
        String cId = V79Id26.class.getName().replace('.', '/');
        String cRk = V79Rk26.class.getName().replace('.', '/');
        String cLvl = V79Level26.class.getName().replace('.', '/');
        String cEnt = V79Ent26.class.getName().replace('.', '/');
        String cPos = V79Pos26.class.getName().replace('.', '/');
        String cSpgm = V79Spgm26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/resources/Identifier", cId },
                { "net/minecraft/resources/ResourceKey", cRk },
                { Mc26PatchPlan.CLS_LEVEL, cLvl },
                { Mc26PatchPlan.CLS_SERVER_LEVEL, cLvl },
                { "net/minecraft/world/entity/Entity", cEnt },
                { "net/minecraft/world/entity/LivingEntity", cEnt },
                { "net/minecraft/world/entity/player/Player", cEnt },
                { "net/minecraft/core/BlockPos", cPos },
                { Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, cSpgm },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, "level", "level", "L" + cLvl + ";" },
                { Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, "player", "player", "L" + cEnt + ";" },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_LEVEL, "isClientSide", "()Z", "isClientSide", "()Z" },
                { Mc26PatchPlan.CLS_LEVEL, "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dimension", "()L" + cRk + ";" },
                { "net/minecraft/resources/ResourceKey", "identifier", "()Lnet/minecraft/resources/Identifier;", "identifier", "()L" + cId + ";" },
                { "net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I" },
                { "net/minecraft/world/entity/Entity", "isShiftKeyDown", "()Z", "isShiftKeyDown", "()Z" },
                { "net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z" },
                { "net/minecraft/core/BlockPos", "asLong", "()J", "asLong", "()J" },
            }
        );
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_BLOCK_BREAK;
        final int[] nextOut = new int[1];
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                return nextOut[0];
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("drops-26"), HostAbi.MC_26_1_2, true, false, false);
        MinecraftAdapter26 ad = null;
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            ad = new MinecraftAdapter26(rt);
            ad.install();
            V79Level26 lvlA = new V79Level26(false);
            V79Level26 lvlB = new V79Level26(false);
            V79Ent26 player = new V79Ent26(11, lvlA);
            V79Spgm26 gm = new V79Spgm26(lvlA, player);
            V79Pos26 pos1 = new V79Pos26(WorldEventGate.packBlockPos(4, 70, 5));
            V79Pos26 pos2 = new V79Pos26(WorldEventGate.packBlockPos(5, 70, 5));

            nextOut[0] = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
            check(!MinecraftAdapter26.onDestroyBlockHead(gm, pos1), "26.1.2 suppress allows destroyBlock");
            check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos2, HostAbi.MC_26_1_2), "26.1.2 neighbor not suppressed");
            check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlB, pos1, HostAbi.MC_26_1_2), "26.1.2 other level not suppressed");
            check(MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos1, HostAbi.MC_26_1_2), "26.1.2 matching pos suppressed");
            check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos1, HostAbi.MC_26_1_2), "26.1.2 one-shot suppression");
            MinecraftAdapter26.onDestroyBlockTail(gm, pos1);

            // Cancelled break discards suppress flag.
            nextOut[0] = HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
            check(MinecraftAdapter26.onDestroyBlockHead(gm, pos2), "26.1.2 cancelled break vetoes");
            check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "26.1.2 cancel clears suppress flag");
            check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos2, HostAbi.MC_26_1_2), "26.1.2 cancel pushes no scope");

            // onNetS2C returns false on null/unrecognized vanilla packet.
            check(!MarrowBridge.onNetS2C(null, null), "26.1.2 onNetS2C(null) -> false");
            check(!MarrowBridge.onNetS2C(null, new Object()), "26.1.2 onNetS2C(vanilla) -> false");

            // onBeforeWorldLoad discards stale chunk-ingest records before loadLevel spawn chunks.
            OffHeapRegion ring = rt.chunkIngestRing();
            check(ChunkIngestBridge.writeUniform(ring, 0, 1, 0, 2, 1, false, 1, 15, 0, null, null, null),
                "26.1.2 write stale chunk record");
            MarrowBridge.onBeforeWorldLoad(null, HostAbi.MC_26_1_2);
            check(ChunkIngestBridge.isEmpty(ring), "26.1.2 onBeforeWorldLoad discards stale record");
        } finally {
            if (ad != null) {
                ad.uninstall();
            }
            rt.shutdown();
        }
    }

    public static final class PauseScreen26 {
        public final boolean pause;
        public PauseScreen26(boolean pause) { this.pause = pause; }
        public boolean isPauseScreen() { return pause; }
    }

    public static final class GuardMc26 {
        public final V11Opt26 options = new V11Opt26();
        public final V11Win26 win = new V11Win26();
        public final V15Kb26 keyboardHandler = new V15Kb26(options);
        public final V15Player26 player = new V15Player26();
        public PauseScreen26 screen;
        public V11Win26 getWindow() { return win; }
    }

    public static final class TintBp26 {
        public static TintBp26 of() { return new TintBp26(); }
        public TintBp26 setId(Object k) { return this; }
    }
    public static class TintBlock26 {
        public TintBlock26(TintBp26 p) {}
    }
    public static final class TintProxyBlock26 extends TintBlock26 {
        public final int defId;
        public TintProxyBlock26(TintBp26 p, int defId) { super(p); this.defId = defId; }
    }
    public interface TintSource26 {
        int color(Object state);
        int colorInWorld(Object state, Object level, Object pos);
        Set<Object> relevantProperties();
    }
    public static final class TintSources26 {
        public static int constantCalls;
        public static TintSource26 constant(final int argb) {
            constantCalls++;
            return new TintSource26() {
                @Override public int color(Object state) { return argb; }
                @Override public int colorInWorld(Object state, Object level, Object pos) { return argb; }
                @Override public Set<Object> relevantProperties() { return Collections.emptySet(); }
            };
        }
    }
    public static final class TintBlockColors26 {
        public int registerCalls;
        public final Map<TintBlock26, List<TintSource26>> map =
            new java.util.IdentityHashMap<TintBlock26, List<TintSource26>>();
        public void register(List<TintSource26> sources, TintBlock26... blocks) {
            registerCalls++;
            for (TintBlock26 b : blocks) {
                map.put(b, sources);
            }
        }
    }
    public static final class TintMc26 {
        public TintBlockColors26 blockColors;
        public TintBlockColors26 getBlockColors() { return blockColors; }
    }

    private static void pushCloseScreenCmd26(HostCoreRuntime rt) {
        byte[] payload = HostCoreRuntime.encodeOpenScreenPayload(0, 0, 0, 0L);
        byte[] rec = new byte[(int) HostAbi.CMD_HEADER_BYTES + payload.length];
        rec[0] = (byte) (HostAbi.CMD_OPEN_SCREEN & 0xFF);
        rec[1] = (byte) ((HostAbi.CMD_OPEN_SCREEN >>> 8) & 0xFF);
        Xxh64.putLe32(rec, 4, payload.length);
        System.arraycopy(payload, 0, rec, (int) HostAbi.CMD_HEADER_BYTES, payload.length);
        check(rt.rings().clientCmd.tryPush(rec), "26 push close CMD_OPEN_SCREEN");
    }

    @SuppressWarnings("unchecked")
    private static void testScreenClosePauseBlockColorsAndPatchCache26(Path tmp) throws Exception {
        String cMc = GuardMc26.class.getName().replace('.', '/');
        String cOpt = V11Opt26.class.getName().replace('.', '/');
        String cWin = V11Win26.class.getName().replace('.', '/');
        String cKb = V15Kb26.class.getName().replace('.', '/');
        String cEv = V15KeyEv26.class.getName().replace('.', '/');
        String cPl = V15Player26.class.getName().replace('.', '/');
        String cScr = PauseScreen26.class.getName().replace('.', '/');
        byte[] mvScr = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, cMc },
                { "net/minecraft/client/Options", cOpt },
                { Mc26PatchPlan.CLS_WINDOW, cWin },
                { Mc26PatchPlan.CLS_KEYBOARD_HANDLER, cKb },
                { "net/minecraft/client/input/KeyEvent", cEv },
                { "net/minecraft/world/entity/player/Player", cPl },
                { "net/minecraft/client/gui/screens/Screen", cScr },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "options", "options", "L" + cOpt + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT, "keyboardHandler", "keyboardHandler", "L" + cKb + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT, "player", "player", "L" + cPl + ";" },
                { Mc26PatchPlan.CLS_MINECRAFT, "screen", "screen", "L" + cScr + ";" },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "getWindow", "()Lcom/mojang/blaze3d/platform/Window;", "getWindow", "()L" + cWin + ";" },
                { Mc26PatchPlan.CLS_WINDOW, "handle", "()J", "handle", "()J" },
                { Mc26PatchPlan.CLS_KEYBOARD_HANDLER, "keyPress", "(JILnet/minecraft/client/input/KeyEvent;)V", "keyPress", "(JIL" + cEv + ";)V" },
                { "net/minecraft/client/input/KeyEvent", "<init>", "(III)V", "<init>", "(III)V" },
                { "net/minecraft/client/gui/screens/Screen", "isPauseScreen", "()Z", "isPauseScreen", "()Z" },
            }
        );

        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_FRAME_BEGIN;
        final boolean[] closeOnTick = new boolean[1];
        final boolean[] closeOnFrame = new boolean[1];
        final int[] tickOut = new int[1];
        final int[] frameOut = new int[1];
        final HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("guard26-scr"), HostAbi.MC_26_1_2, true, false, false);
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_CLIENT_TICK) {
                    if (closeOnTick[0]) {
                        closeOnTick[0] = false;
                        pushCloseScreenCmd26(rt);
                    }
                    return tickOut[0];
                }
                if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                    if (closeOnFrame[0]) {
                        closeOnFrame[0] = false;
                        pushCloseScreenCmd26(rt);
                    }
                    return frameOut[0];
                }
                return 0;
            }
        };
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        try {
            rt.loadMappings(mvScr);
            rt.init(0L);
            ad.install();
            GuardMc26 mc = new GuardMc26();
            ad.onInit(mc, HostAbi.MC_26_1_2);

            int escWord = InputDpiNormalizer.KEY_ESCAPE >>> 6;
            long escBit = 1L << (InputDpiNormalizer.KEY_ESCAPE & 63);
            ad.onOpenScreen(0, 4, 0, 0L, true);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
            closeOnTick[0] = true;
            tickOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
            ad.onTick(mc, HostAbi.MC_26_1_2);
            check(!ad.isMarrowScreenOpen(), "26 tick CMD_OPEN_SCREEN(0) closed Marrow screen");
            checkEq(0L, mc.keyboardHandler.events.size(), "26 closing tick suppresses synthetic Escape tap");

            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
            ad.onTick(mc, HostAbi.MC_26_1_2);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
            ad.onTick(mc, HostAbi.MC_26_1_2);
            checkEq(2L, mc.keyboardHandler.events.size(), "26 subsequent Escape tap dispatches PRESS + RELEASE");

            ad.onOpenScreen(0, 5, 0, 0L, true);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
            tickOut[0] = 0;
            ad.onTick(mc, HostAbi.MC_26_1_2);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
            closeOnFrame[0] = true;
            frameOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
            ad.onFrameBegin(mc);
            check(!ad.isMarrowScreenOpen(), "26 frame CMD_OPEN_SCREEN(0) closed Marrow screen");
            checkEq(2L, mc.keyboardHandler.events.size(), "26 closing frame suppresses synthetic Escape tap");
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
            frameOut[0] = 0;

            mc.screen = new PauseScreen26(true);
            ad.onTick(mc, HostAbi.MC_26_1_2);
            check("1".equals(b.configs.get("ui.mc_pause_screen")), "26 pause screen publishes ui.mc_pause_screen=1");
            int calls = b.setConfigCalls.get();
            ad.onTick(mc, HostAbi.MC_26_1_2);
            checkEq(calls, b.setConfigCalls.get(), "26 steady pause screen emits 0 extra setConfig calls");
            mc.screen = new PauseScreen26(false);
            ad.onTick(mc, HostAbi.MC_26_1_2);
            check("0".equals(b.configs.get("ui.mc_pause_screen")), "26 non-pause screen publishes ui.mc_pause_screen=0");

            // 2. Patch cache: duplicate reverse-map removal + recycled ID + same-epoch stale eviction.
            ComponentInternBridge cb = rt.componentBridge();
            Field fHost = HostSuite.privateField(MinecraftAdapter26.class, "hostPatchByMetaId");
            Field fMeta = HostSuite.privateField(MinecraftAdapter26.class, "metaIdByHostPatch");
            Map<Integer, Object> hostMap = (Map<Integer, Object>) fHost.get(ad);
            Map<Object, Integer> metaMap = (Map<Object, Integer>) fMeta.get(ad);
            Method mCache = MinecraftAdapter26.class.getDeclaredMethod("cacheHostPatch", int.class, Object.class, long.class);
            Method mEnc = MinecraftAdapter26.class.getDeclaredMethod("encodeComponentPatchReadOnly", Object.class);
            Method mInt = MinecraftAdapter26.class.getDeclaredMethod("internComponentPatch", Object.class);
            mCache.setAccessible(true);
            mEnc.setAccessible(true);
            mInt.setAccessible(true);

            Object patchA = new Object() { @Override public String toString() { return "patch-alpha-26"; } };
            Object patchB = new Object() { @Override public String toString() { return "patch-beta-26"; } };
            int idA = ((Integer) mInt.invoke(ad, patchA)).intValue();
            long ep0 = cb.clearEpoch();
            mCache.invoke(ad, Integer.valueOf(idA), patchB, Long.valueOf(ep0));
            check(hostMap.get(Integer.valueOf(idA)) == patchB, "26 cacheHostPatch replaces host entry with patchB");
            check(Integer.valueOf(idA).equals(metaMap.get(patchB)), "26 cacheHostPatch inserts patchB reverse entry");
            check(!metaMap.containsKey(patchA), "26 cacheHostPatch evicts stale reverse entry for prev patchA");

            cb.clear();
            byte[] otherBytes = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present(
                    ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(88))));
            int recycled = cb.internCanonical(otherBytes);
            checkEq(idA, recycled, "26 bridge recycles metaId after clear");
            byte[] encB = (byte[]) mEnc.invoke(ad, patchB);
            check(encB != null && !Arrays.equals(otherBytes, encB),
                "26 encodeComponentPatchReadOnly rejects recycled ID bytes after clear");
            int idB = ((Integer) mInt.invoke(ad, patchB)).intValue();
            check(idB != recycled, "26 internComponentPatch allocates distinct ID after clear instead of recycled ID");
            cb.clear();
            int recycled2 = cb.internCanonical(otherBytes);
            mCache.invoke(ad, Integer.valueOf(recycled2), patchA, Long.valueOf(ep0));
            check(!metaMap.containsKey(patchA), "26 cacheHostPatch ignores stale epoch insert");
            int reInternB = ((Integer) mInt.invoke(ad, patchB)).intValue();
            check(reInternB != recycled2, "26 internComponentPatch after second clear does not return recycled ID");

            long curEp = cb.clearEpoch();
            Object patchGhost = new Object() { @Override public String toString() { return "patch-ghost-26"; } };
            mCache.invoke(ad, Integer.valueOf(9999), patchGhost, Long.valueOf(curEp));
            check(mEnc.invoke(ad, patchGhost) != null, "26 encodeComponentPatchReadOnly encodes ghost patch");
            check(!metaMap.containsKey(patchGhost) && !hostMap.containsKey(Integer.valueOf(9999)),
                "26 same-epoch missing entry evicted on read-only miss");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }

        // 3. BlockColors on 26.1.2 (unmapped no-op, BlockTintSources.constant, and Proxy fallback).
        String cTmc = TintMc26.class.getName().replace('.', '/');
        String cReg = W8Reg26.class.getName().replace('.', '/');
        String cRegs = W8Regs26.class.getName().replace('.', '/');
        String cId = W8Id26.class.getName().replace('.', '/');
        String cRk = W8Rk26.class.getName().replace('.', '/');
        String cBlk = TintBlock26.class.getName().replace('.', '/');
        String cBp = TintBp26.class.getName().replace('.', '/');
        String cIp = W8Ip26.class.getName().replace('.', '/');
        String cBc = TintBlockColors26.class.getName().replace('.', '/');
        String cBts = TintSource26.class.getName().replace('.', '/');
        String cBtss = TintSources26.class.getName().replace('.', '/');

        byte[] mcnt = buildMcnt26(
            new String[] { "tint:purple_a", "tint:purple_b", "tint:plain" }, new String[0]);
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        Xxh64.putLe32(mcnt, blkOff + 0 * 48 + 44, 0x7F3FB2FF);
        Xxh64.putLe32(mcnt, blkOff + 1 * 48 + 44, 0x7F3FB2FF);
        Xxh64.putLe32(mcnt, blkOff + 2 * 48 + 44, 0);
        Path clot = writeClot26(tmp.resolve("tint26.clot"), mcnt);

        String[][] baseCls = {
            { Mc26PatchPlan.CLS_MINECRAFT, cTmc },
            { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, cReg },
            { "net/minecraft/core/registries/Registries", cRegs },
            { "net/minecraft/core/Registry", cReg },
            { "net/minecraft/resources/Identifier", cId },
            { "net/minecraft/resources/ResourceKey", cRk },
            { Mc26PatchPlan.CLS_BLOCK, cBlk },
            { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", cBp },
            { "net/minecraft/world/item/Item$Properties", cIp },
        };
        String[][] baseFld = {
            { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", "L" + cReg + ";" },
            { Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "ITEM", "ITEM", "L" + cReg + ";" },
            { "net/minecraft/core/registries/Registries", "BLOCK", "BLOCK", "L" + cRk + ";" },
            { "net/minecraft/core/registries/Registries", "ITEM", "ITEM", "L" + cRk + ";" },
        };
        String[][] baseMtd = {
            { "net/minecraft/resources/Identifier", "tryParse", "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", "tryParse", "(Ljava/lang/String;)L" + cId + ";" },
            { "net/minecraft/core/Registry", "containsKey", "(Lnet/minecraft/resources/Identifier;)Z", "containsKey", "(L" + cId + ";)Z" },
            { "net/minecraft/resources/ResourceKey", "create", "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;", "create", "(L" + cRk + ";L" + cId + ";)L" + cRk + ";" },
            { "net/minecraft/core/Registry", "register", "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceKey;Ljava/lang/Object;)Ljava/lang/Object;", "register", "(L" + cReg + ";L" + cRk + ";Ljava/lang/Object;)Ljava/lang/Object;" },
            { "net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/Identifier;", "getKey", "(Ljava/lang/Object;)L" + cId + ";" },
            { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", "of", "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "of", "()L" + cBp + ";" },
            { "net/minecraft/world/level/block/state/BlockBehaviour$Properties", "setId", "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "setId", "(Ljava/lang/Object;)L" + cBp + ";" },
        };
        byte[] mvUnmapped = SyntheticMvmap.encode(HostAbi.MC_26_1_2, baseCls, baseFld, baseMtd);

        List<String[]> cList = new ArrayList<String[]>(Arrays.asList(baseCls));
        cList.add(new String[] { "net/minecraft/client/color/block/BlockColors", cBc });
        cList.add(new String[] { "net/minecraft/client/color/block/BlockTintSource", cBts });
        List<String[]> mProxyList = new ArrayList<String[]>(Arrays.asList(baseMtd));
        mProxyList.add(new String[] { Mc26PatchPlan.CLS_MINECRAFT, "getBlockColors",
            "()Lnet/minecraft/client/color/block/BlockColors;", "getBlockColors", "()L" + cBc + ";" });
        mProxyList.add(new String[] { "net/minecraft/client/color/block/BlockColors", "register",
            "(Ljava/util/List;[Lnet/minecraft/world/level/block/Block;)V", "register", "(Ljava/util/List;[L" + cBlk + ";)V" });
        byte[] mvProxy = SyntheticMvmap.encode(HostAbi.MC_26_1_2, cList.toArray(new String[0][]), baseFld, mProxyList.toArray(new String[0][]));

        cList.add(new String[] { "net/minecraft/client/color/block/BlockTintSources", cBtss });
        List<String[]> mConstList = new ArrayList<String[]>(mProxyList);
        mConstList.add(new String[] { "net/minecraft/client/color/block/BlockTintSources", "constant",
            "(I)Lnet/minecraft/client/color/block/BlockTintSource;", "constant", "(I)L" + cBts + ";" });
        byte[] mvConst = SyntheticMvmap.encode(HostAbi.MC_26_1_2, cList.toArray(new String[0][]), baseFld, mConstList.toArray(new String[0][]));

        ClassLoader tcl = MinecraftAdapter26Test.class.getClassLoader();
        Field fPcl = HostSuite.privateField(MinecraftAdapter26.class, "proxyClassLoader");
        Field fPbc = HostSuite.privateField(MinecraftAdapter26.class, "proxyBlockClass");

        ProxyBlockFactory.resetRuntimeStateForTest();
        W8Reg26.reset();
        W8Id26.failFlaky = false;
        TintSources26.constantCalls = 0;
        MockBackend bC = new MockBackend();
        HostCoreRuntime rtC = new HostCoreRuntime(bC, tmp.resolve("tint26-cli"), HostAbi.MC_26_1_2, true, false, false);
        MinecraftAdapter26 adC = new MinecraftAdapter26(rtC);
        adC.install();
        try {
            rtC.loadMappings(mvUnmapped);
            rtC.mountClots(Collections.singletonList(clot));
            fPcl.set(adC, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
            fPbc.set(adC, TintProxyBlock26.class);
            adC.onRegisterContent(HostAbi.MC_26_1_2);
            TintMc26 tmc = new TintMc26();
            adC.onInit(tmc, HostAbi.MC_26_1_2);
            check(!bC.configs.containsKey("ui.mc_pause_screen"), "26 unmapped isPauseScreen is no-op");
            checkEq(0L, TintSources26.constantCalls, "26 unmapped BlockColors is no-op");

            rtC.loadMappings(mvConst);
            adC.onTick(tmc, HostAbi.MC_26_1_2);
            checkEq(0L, TintSources26.constantCalls, "26 null blockColors defers registration");

            tmc.blockColors = new TintBlockColors26();
            adC.onTick(tmc, HostAbi.MC_26_1_2);
            TintBlock26 bPa = (TintBlock26) W8Reg26.BLOCK.byId.get("tint:purple_a");
            TintBlock26 bPb = (TintBlock26) W8Reg26.BLOCK.byId.get("tint:purple_b");
            TintBlock26 bPl = (TintBlock26) W8Reg26.BLOCK.byId.get("tint:plain");
            check(bPa != null && bPb != null && bPl != null, "26 test blocks registered in W8Reg26");
            checkEq(1L, tmc.blockColors.registerCalls, "26 same-color blocks grouped into 1 register call");
            checkEq(1L, TintSources26.constantCalls, "26 uses BlockTintSources.constant when mapped");
            check(tmc.blockColors.map.containsKey(bPa) && tmc.blockColors.map.containsKey(bPb), "26 dyed blocks registered");
            check(!tmc.blockColors.map.containsKey(bPl), "26 map_color==0 block skipped");
            checkEq(1L, tmc.blockColors.map.get(bPa).size(), "26 single tint layer registered");
            checkEq(0xFF7F3FB2, tmc.blockColors.map.get(bPa).get(0).color(null), "26 BlockTintSource color ARGB");
            adC.onTick(tmc, HostAbi.MC_26_1_2);
            checkEq(1L, tmc.blockColors.registerCalls, "26 BlockColors registration is idempotent");

            // Proxy fallback when BlockTintSources.constant is absent (only BlockTintSource interface mapped).
            tmc.blockColors = new TintBlockColors26();
            rtC.loadMappings(mvProxy);
            adC.onTick(tmc, HostAbi.MC_26_1_2);
            checkEq(1L, tmc.blockColors.registerCalls, "26 Proxy fallback registers BlockTintSource");
            TintSource26 proxySrc = tmc.blockColors.map.get(bPa).get(0);
            check(Proxy.isProxyClass(proxySrc.getClass()), "26 fallback creates dynamic Proxy");
            checkEq(0xFF7F3FB2, proxySrc.color(null), "26 Proxy color ARGB");
            checkEq(0xFF7F3FB2, proxySrc.colorInWorld(null, null, null), "26 Proxy colorInWorld ARGB");
            check(proxySrc.relevantProperties() != null && proxySrc.relevantProperties().isEmpty(),
                "26 Proxy relevantProperties returns empty set");
        } finally {
            adC.uninstall();
            rtC.shutdown();
            ProxyBlockFactory.resetRuntimeStateForTest();
        }

        // Dedicated server skips BlockColors.
        W8Reg26.reset();
        HostCoreRuntime rtS = new HostCoreRuntime(new MockBackend(), tmp.resolve("tint26-srv"), HostAbi.MC_26_1_2, true, false, true);
        MinecraftAdapter26 adS = new MinecraftAdapter26(rtS);
        adS.install();
        try {
            rtS.loadMappings(mvConst);
            rtS.mountClots(Collections.singletonList(clot));
            fPcl.set(adS, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
            fPbc.set(adS, TintProxyBlock26.class);
            TintMc26 tmc = new TintMc26();
            tmc.blockColors = new TintBlockColors26();
            adS.onRegisterContent(HostAbi.MC_26_1_2);
            adS.onInit(tmc, HostAbi.MC_26_1_2);
            checkEq(0L, tmc.blockColors.registerCalls, "26 dedicated server skips BlockColors");
        } finally {
            adS.uninstall();
            rtS.shutdown();
            ProxyBlockFactory.resetRuntimeStateForTest();
        }
    }

    public static final class F2Dir26 {
        public final int id3d;
        public F2Dir26(int id3d) { this.id3d = id3d; }
        public int get3DDataValue() { return id3d; }
    }
    public static final class F2Pos26 {
        public final long packed;
        public F2Pos26(int x, int y, int z) { this.packed = WorldEventGate.packBlockPos(x, y, z); }
        public long asLong() { return packed; }
    }
    public static final class F2Level26 {
        public boolean isClientSide() { return false; }
    }
    public static final class F2Uoc26 {
        public final F2Level26 level;
        public final F2Pos26 pos;
        public final F2Dir26 face;
        public F2Uoc26(F2Level26 level, F2Pos26 pos, F2Dir26 face) {
            this.level = level; this.pos = pos; this.face = face;
        }
        public F2Level26 getLevel() { return level; }
        public F2Pos26 getClickedPos() { return pos; }
        public F2Dir26 getClickedFace() { return face; }
    }
    public static final class F2Btn26 {
        public final int button;
        public F2Btn26(int button) { this.button = button; }
        public int button() { return button; }
        public int modifiers() { return 0; }
    }
    public static final class F2Mc26 {
        public Object screen;
    }
    public static final class F2Gui26 {}

    private static void testPlacementFaceHudDeferAndInput26(Path tmp) throws Exception {
        String cDir = F2Dir26.class.getName().replace('.', '/');
        String cPos = F2Pos26.class.getName().replace('.', '/');
        String cLvl = F2Level26.class.getName().replace('.', '/');
        String cUoc = F2Uoc26.class.getName().replace('.', '/');
        String cBtn = F2Btn26.class.getName().replace('.', '/');
        String cMc = F2Mc26.class.getName().replace('.', '/');
        String cGui = F2Gui26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/core/Direction", cDir },
                { "net/minecraft/core/BlockPos", cPos },
                { Mc26PatchPlan.CLS_LEVEL, cLvl },
                { "net/minecraft/world/item/context/UseOnContext", cUoc },
                { "net/minecraft/client/input/MouseButtonInfo", cBtn },
                { Mc26PatchPlan.CLS_MINECRAFT, cMc },
                { Mc26PatchPlan.CLS_GUI, cGui },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "screen", "screen", "Ljava/lang/Object;" },
            },
            new String[][] {
                { "net/minecraft/core/Direction", "get3DDataValue", "()I", "get3DDataValue", "()I" },
                { "net/minecraft/core/BlockPos", "asLong", "()J", "asLong", "()J" },
                { Mc26PatchPlan.CLS_LEVEL, "isClientSide", "()Z", "isClientSide", "()Z" },
                { "net/minecraft/world/item/context/UseOnContext", "getLevel",
                    "()Lnet/minecraft/world/level/Level;", "getLevel", "()L" + cLvl + ";" },
                { "net/minecraft/world/item/context/UseOnContext", "getClickedPos",
                    "()Lnet/minecraft/core/BlockPos;", "getClickedPos", "()L" + cPos + ";" },
                { "net/minecraft/world/item/context/UseOnContext", "getClickedFace",
                    "()Lnet/minecraft/core/Direction;", "getClickedFace", "()L" + cDir + ";" },
                { "net/minecraft/client/input/MouseButtonInfo", "button", "()I", "button", "()I" },
                { "net/minecraft/client/input/MouseButtonInfo", "modifiers", "()I", "modifiers", "()I" },
            }
        );
        MockBackend b = new MockBackend();
        final List<Integer> faces = new ArrayList<Integer>();
        final AtomicInteger hudCalls = new AtomicInteger();
        final AtomicInteger inputOut = new AtomicInteger();
        b.hooksMask = HostAbi.HOOK_BLOCK_PLACE | HostAbi.HOOK_HUD_2D | HostAbi.HOOK_INPUT;
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_BLOCK_PLACE) {
                    faces.add(Integer.valueOf(frame.getInt(HostAbi.HF_CLICKED_FACE)));
                } else if (hookBit == HostAbi.HOOK_HUD_2D) {
                    hudCalls.incrementAndGet();
                } else if (hookBit == HostAbi.HOOK_INPUT) {
                    return inputOut.get();
                }
                return 0;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("f2-26"), HostAbi.MC_26_1_2, true, false, false);
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        try {
            rt.loadMappings(mv);
            rt.init(1L);
            ad.install();
            F2Level26 lvl = new F2Level26();
            F2Pos26 pos = new F2Pos26(12, 70, -3);
            Object baseSt = new Object();
            ProxyBlockFactory.getStateForPlacement(new Object(), 2, baseSt, new F2Uoc26(lvl, pos, new F2Dir26(5)), HostAbi.MC_26_1_2);
            ad.onBlockPlace(2, baseSt, lvl, pos, null, null, HostAbi.MC_26_1_2);
            check(!faces.isEmpty() && faces.get(faces.size() - 1).intValue() == 5,
                "26.1.2 onBlockPlace carries clicked face 5 (EAST) from PlacementHandler");

            // With vanilla screen open, onGuiExtractTail defers HOOK_HUD_2D until onPreFlipFrame.
            F2Mc26 mc = new F2Mc26();
            mc.screen = new Object();
            ad.onFrameBegin(mc);
            MinecraftAdapter26.onGuiExtractTail(new F2Gui26(), null, null);
            checkEq(0L, hudCalls.get(), "26.1.2 onGuiExtractTail defers HOOK_HUD_2D while vanilla screen open");
            MinecraftAdapter26.onPreFlipFrame(mc);
            checkEq(1L, hudCalls.get(), "26.1.2 onPreFlipFrame dispatches HOOK_HUD_2D once above screen");
            MinecraftAdapter26.onPreFlipFrame(mc);
            checkEq(1L, hudCalls.get(), "26.1.2 onPreFlipFrame does not double-fire in same frame");

            // Cancelled mouse press over vanilla screen suppresses matching release.
            inputOut.set(HostAbi.OUT_CANCEL_EVENT);
            check(MinecraftAdapter26.onMouseButton(null, 1L, new F2Btn26(0), 1), "26.1.2 cancelled press vetoed");
            inputOut.set(0);
            check(MinecraftAdapter26.onMouseButton(null, 1L, new F2Btn26(0), 0),
                "26.1.2 matching release suppressed after cancelled press");
            check(!MinecraftAdapter26.onMouseButton(null, 1L, new F2Btn26(0), 0),
                "26.1.2 subsequent release not suppressed");
        } finally {
            ad.uninstall();
            rt.shutdown();
            ProxyBlockFactory.resetRuntimeStateForTest();
        }
    }

    public enum V4LayerGroup26 { OPAQUE, TRANSLUCENT, TRIPWIRE }
    public static class V4ContainerScreen26 {}
    public static final class V4EditBox26 {
        public boolean visible;
        public boolean focused;
        public boolean isVisible() { return visible; }
        public boolean isFocused() { return focused; }
    }
    public static final class V4CreativeScreen26 extends V4ContainerScreen26 {
        private final V4EditBox26 searchBox = new V4EditBox26();
    }
    public static final class V4ChatScreen26 {}
    public static final class V4KeyEv26 {
        public final int key;
        public V4KeyEv26(int key) { this.key = key; }
        public int key() { return key; }
        public int scancode() { return 0; }
        public int modifiers() { return 0; }
    }
    public static final class V4ChunkPos26 {
        public final int x;
        public final int z;
        public V4ChunkPos26(int x, int z) { this.x = x; this.z = z; }
    }
    public static final class V4Chunk26 {
        public final V4ChunkPos26 pos;
        public V4Chunk26(int x, int z) { this.pos = new V4ChunkPos26(x, z); }
        public V4ChunkPos26 getPos() { return pos; }
        public Object[] getSections() { return new Object[0]; }
    }
    public static final class V4Level26 {
        public final boolean client;
        public int chunkLookups;
        public V4Level26(boolean client) { this.client = client; }
        public boolean isClientSide() { return client; }
        public V4Level26 getChunkSource() { return this; }
        public V4Chunk26 getChunkNow(int cx, int cz) { chunkLookups++; return new V4Chunk26(cx, cz); }
    }
    public static final class V4Mc26 {
        public Object screen;
        public int modelManagerCalls;
        public Object getModelManager() { modelManagerCalls++; return null; }
    }

    private static void testTerrainMdiAndScreenFlags26(Path tmp) throws Exception {
        String cMc = V4Mc26.class.getName().replace('.', '/');
        String cCs = V4ContainerScreen26.class.getName().replace('.', '/');
        String cCr = V4CreativeScreen26.class.getName().replace('.', '/');
        String cEb = V4EditBox26.class.getName().replace('.', '/');
        String cKey = V4KeyEv26.class.getName().replace('.', '/');
        String cBtn = F2Btn26.class.getName().replace('.', '/');
        String cCp = V4ChunkPos26.class.getName().replace('.', '/');
        String cCk = V4Chunk26.class.getName().replace('.', '/');
        String cLv = V4Level26.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_26_1_2,
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, cMc },
                { "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen", cCs },
                { "net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen", cCr },
                { "net/minecraft/client/gui/components/EditBox", cEb },
                { "net/minecraft/client/input/KeyEvent", cKey },
                { "net/minecraft/client/input/MouseButtonInfo", cBtn },
                { "net/minecraft/world/level/ChunkPos", cCp },
                { "net/minecraft/world/level/chunk/ChunkAccess", cCk },
                { "net/minecraft/world/level/chunk/LevelChunk", cCk },
                { Mc26PatchPlan.CLS_LEVEL, cLv },
                { "net/minecraft/world/level/LevelAccessor", cLv },
                { "net/minecraft/world/level/chunk/ChunkSource", cLv },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "screen", "screen", "Ljava/lang/Object;" },
                { "net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen",
                    "searchBox", "searchBox", "L" + cEb + ";" },
                { "net/minecraft/world/level/ChunkPos", "x", "x", "I" },
                { "net/minecraft/world/level/ChunkPos", "z", "z", "I" },
            },
            new String[][] {
                { Mc26PatchPlan.CLS_MINECRAFT, "getModelManager",
                    "()L" + Mc26PatchPlan.CLS_MODEL_MANAGER + ";", "getModelManager", "()Ljava/lang/Object;" },
                { "net/minecraft/client/gui/components/EditBox", "isVisible", "()Z", "isVisible", "()Z" },
                { "net/minecraft/client/gui/components/EditBox", "isFocused", "()Z", "isFocused", "()Z" },
                { "net/minecraft/client/input/KeyEvent", "key", "()I", "key", "()I" },
                { "net/minecraft/client/input/KeyEvent", "scancode", "()I", "scancode", "()I" },
                { "net/minecraft/client/input/KeyEvent", "modifiers", "()I", "modifiers", "()I" },
                { "net/minecraft/client/input/MouseButtonInfo", "button", "()I", "button", "()I" },
                { "net/minecraft/client/input/MouseButtonInfo", "modifiers", "()I", "modifiers", "()I" },
                { Mc26PatchPlan.CLS_LEVEL, "isClientSide", "()Z", "isClientSide", "()Z" },
                { "net/minecraft/world/level/LevelAccessor", "getChunkSource",
                    "()Lnet/minecraft/world/level/chunk/ChunkSource;", "getChunkSource", "()L" + cLv + ";" },
                { "net/minecraft/world/level/chunk/ChunkSource", "getChunkNow",
                    "(II)Lnet/minecraft/world/level/chunk/LevelChunk;", "getChunkNow", "(II)L" + cCk + ";" },
                { "net/minecraft/world/level/chunk/ChunkAccess", "getPos",
                    "()Lnet/minecraft/world/level/ChunkPos;", "getPos", "()L" + cCp + ";" },
                { "net/minecraft/world/level/chunk/ChunkAccess", "getSections",
                    "()[Lnet/minecraft/world/level/chunk/LevelChunkSection;", "getSections", "()[Ljava/lang/Object;" },
            }
        );
        MockBackend b = new MockBackend();
        final List<Integer> seenReqMasks = new ArrayList<Integer>();
        final AtomicInteger drawCalls = new AtomicInteger();
        final AtomicInteger nextDrawMask = new AtomicInteger();
        final AtomicInteger nextOut = new AtomicInteger();
        final int[] seenFogMeta = new int[2];
        final float[] seenFogColor = new float[3];
        b.hooksMask = 0L;
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_TERRAIN_DRAW) {
                    drawCalls.incrementAndGet();
                    seenReqMasks.add(Integer.valueOf(frame.getByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK) & 0xFF));
                    seenFogColor[0] = frame.getFloat(0xCE0L);
                    seenFogColor[1] = frame.getFloat(0xCE4L);
                    seenFogColor[2] = frame.getFloat(0xCE8L);
                    seenFogMeta[0] = frame.getInt(0xCF8L);
                    seenFogMeta[1] = frame.getInt(0xCFCL);
                    int dm = nextDrawMask.get();
                    if (dm != 0) {
                        frame.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK,
                            frame.getInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK) | dm);
                    }
                    return nextOut.get();
                } else if (hookBit == HostAbi.HOOK_INPUT) {
                    return nextOut.get();
                }
                return 0;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v4-26"), HostAbi.MC_26_1_2, true, false, false);
        MinecraftAdapter26 ad = new MinecraftAdapter26(rt);
        try {
            rt.loadMappings(mv);
            rt.init(1L);
            ad.install();
            V4Mc26 mc = new V4Mc26();
            MinecraftAdapter26.onMinecraftInit(mc);
            check("0".equals(b.configs.get("ui.mc_container_screen")), "V4 26 init resets container=0");
            check("0".equals(b.configs.get("ui.mc_creative_screen")), "V4 26 init resets creative=0");
            check("0".equals(b.configs.get("ui.mc_creative_search")), "V4 26 init resets search=0");

            // Arm B gate: HOOK_VESSEL_TERRAIN_DRAW == 0 and CAP_WORLD_READ == 0 skip ingest & MMDL2 export.
            V4Level26 cliLvl = new V4Level26(true);
            V4Level26 srvLvl = new V4Level26(false);
            MinecraftAdapter26.onChunkLoad(cliLvl, new V4ChunkPos26(1, 2));
            checkEq(0L, cliLvl.chunkLookups, "V4 26 Arm B skips client onChunkLoad ingest");
            MinecraftAdapter26.onModelApplyTail(null, null);
            checkEq(0L, mc.modelManagerCalls, "V4 26 Arm B skips exportVesselMmdl2IfReady");

            // Issue #18: CAP_WORLD_READ alone ingests client chunks without enabling Vessel draw/MMDL2, skips integrated server.
            OffHeapRegion hf = rt.hostFrame();
            hf.putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
            rt.syncHooksMask();
            check(rt.isTerrainIngestActive() && !rt.isVesselTerrainDrawActive(),
                "V4 26 CAP_WORLD_READ enables ingest only");
            MinecraftAdapter26.onChunkLoad(srvLvl, new V4ChunkPos26(9, 10));
            checkEq(0L, srvLvl.chunkLookups, "V4 26 CAP_WORLD_READ skips integrated-server double ingest");
            MinecraftAdapter26.onChunkLoad(cliLvl, new V4ChunkPos26(9, 10));
            checkEq(1L, cliLvl.chunkLookups, "V4 26 CAP_WORLD_READ ingests client chunk");
            MinecraftAdapter26.onModelApplyTail(null, null);
            checkEq(0L, mc.modelManagerCalls, "V4 26 CAP_WORLD_READ skips exportVesselMmdl2IfReady");
            cliLvl.chunkLookups = 0;
            hf.putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, 0);

            // Enable HOOK_VESSEL_TERRAIN_DRAW + HOOK_INPUT.
            hf.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_VESSEL_TERRAIN_DRAW | HostAbi.HOOK_INPUT);
            rt.syncHooksMask();
            MinecraftAdapter26.onChunkLoad(srvLvl, new V4ChunkPos26(2, 3));
            checkEq(0L, srvLvl.chunkLookups, "V4 26 skips integrated-server double ingest");
            MinecraftAdapter26.onChunkLoad(cliLvl, new V4ChunkPos26(2, 3));
            checkEq(1L, cliLvl.chunkLookups, "V4 26 Arm C ingests client chunk via ChunkPos");
            MinecraftAdapter26.onModelApplyTail(null, null);
            checkEq(1L, mc.modelManagerCalls, "V4 26 Arm C invokes exportVesselMmdl2IfReady");

            // Live fog via lastFogColor + uniforms range + OPAQUE/TRANSLUCENT/TRIPWIRE/null + fail-open + shader bypass.
            Field fHasFog = HostSuite.privateField(MinecraftAdapter26.class, "hasLastFogColor");
            Field fR = HostSuite.privateField(MinecraftAdapter26.class, "lastFogR");
            Field fG = HostSuite.privateField(MinecraftAdapter26.class, "lastFogG");
            Field fB = HostSuite.privateField(MinecraftAdapter26.class, "lastFogB");
            fHasFog.setBoolean(ad, true); fR.setFloat(ad, 0.2f); fG.setFloat(ad, 0.4f); fB.setFloat(ad, 0.8f);
            ShaderGbufferBridge.ShaderFrameUniforms u = rt.shaderGbufferBridge().getUniforms();
            u.fogStart = 20.0f; u.fogEnd = 120.0f;
            rt.renderFrameSync().setEyeInWater(0);

            nextOut.set(HostAbi.OUT_CANCEL_EVENT);
            nextDrawMask.set(HostAbi.TERRAIN_PASS_BIT_SOLID);
            check(MinecraftAdapter26.onTerrainDraw(null, V4LayerGroup26.OPAQUE, null),
                "V4 26 OPAQUE vetoed when Solid drew");
            checkEq(7L, seenReqMasks.get(0).intValue(), "V4 26 OPAQUE req mask = 0x07");
            checkEq(0L, hf.getByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK) & 0xFF, "V4 26 req mask cleared");
            check(Math.abs(seenFogColor[0] - 0.2f) < 1e-6f && Math.abs(seenFogColor[1] - 0.4f) < 1e-6f
                && Math.abs(seenFogColor[2] - 0.8f) < 1e-6f, "V4 26 fog color written");
            checkEq((long) HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, seenFogMeta[0], "V4 26 air fog cylindrical");
            checkEq(1L, seenFogMeta[1], "V4 26 fog valid = 1");

            // TRANSLUCENT fails open when only SOLID is in HF_TERRAIN_DRAW_PASS_MASK.
            rt.renderFrameSync().setEyeInWater(1);
            nextDrawMask.set(0);
            check(!MinecraftAdapter26.onTerrainDraw(null, V4LayerGroup26.TRANSLUCENT, null),
                "V4 26 TRANSLUCENT fails open without matching draw bit");
            checkEq(8L, seenReqMasks.get(1).intValue(), "V4 26 TRANSLUCENT req mask = 0x08");
            checkEq((long) HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL, seenFogMeta[0], "V4 26 water fog spherical");

            int beforeSkip = drawCalls.get();
            check(!MinecraftAdapter26.onTerrainDraw(null, V4LayerGroup26.TRIPWIRE, null), "V4 26 TRIPWIRE skips");
            check(!MinecraftAdapter26.onTerrainDraw(null, null, null), "V4 26 null skips");
            checkEq((long) beforeSkip, drawCalls.get(), "V4 26 skipped groups make 0 dispatches");

            hf.putInt(HostAbi.HF_ACTIVE_PACK_IDX, 2);
            nextDrawMask.set(HostAbi.TERRAIN_PASS_BIT_SOLID);
            check(MinecraftAdapter26.onTerrainDraw(null, V4LayerGroup26.OPAQUE, null),
                "V4 26 keeps Vessel MDI active on built-in native preset 2");
            int afterNative26 = drawCalls.get();
            checkEq((long) (beforeSkip + 1), afterNative26, "V4 26 built-in native preset dispatches HOOK_TERRAIN_DRAW");
            hf.putInt(HostAbi.HF_ACTIVE_PACK_IDX, 1000);
            check(!MinecraftAdapter26.onTerrainDraw(null, V4LayerGroup26.OPAQUE, null),
                "V4 26 bypasses MDI when external .zip pack (>= 1000) is active");
            checkEq((long) afterNative26, drawCalls.get(), "V4 26 external .zip shader bypass makes 0 dispatches");
            hf.putInt(HostAbi.HF_ACTIVE_PACK_IDX, 0);

            // Stale marrowScreenOpen cleared on vanilla screen + 3D gameplay right-click allowed.
            nextOut.set(0);
            mc.screen = null;
            ad.onOpenScreen(0, 21, 0, 0L, true);
            check(ad.isMarrowScreenOpen(), "V4 26 marrowScreenOpen true");
            mc.screen = new V4ChatScreen26();
            check(!MinecraftAdapter26.onKeyPress(null, 1L, InputDpiNormalizer.KEY_ACTION_PRESS,
                new V4KeyEv26(InputDpiNormalizer.KEY_ESCAPE)), "V4 26 Escape with vanilla screen not vetoed");
            check(!ad.isMarrowScreenOpen(), "V4 26 vanilla screen cleared stale marrowScreenOpen");
            mc.screen = null;
            check(!MinecraftAdapter26.onMouseButton(null, 1L, new F2Btn26(1), 1),
                "V4 26 3D right-click allowed after vanilla screen close");
            check(!MinecraftAdapter26.onMouseButton(null, 1L, new F2Btn26(0), 1),
                "V4 26 3D left-click allowed");

            // JEI screen-type flags + dedup + teardown reset.
            mc.screen = new V4ChatScreen26();
            ad.onTick(mc, HostAbi.MC_26_1_2);
            check("0".equals(b.configs.get("ui.mc_container_screen")), "V4 26 chat container=0");
            int steady = b.setConfigCalls.get();
            ad.onTick(mc, HostAbi.MC_26_1_2);
            checkEq((long) steady, b.setConfigCalls.get(), "V4 26 steady chat 0 setConfig calls");

            V4CreativeScreen26 cr = new V4CreativeScreen26();
            cr.searchBox.visible = false;
            cr.searchBox.focused = true;
            mc.screen = cr;
            ad.onTick(mc, HostAbi.MC_26_1_2);
            check("1".equals(b.configs.get("ui.mc_container_screen")), "V4 26 creative container=1");
            check("1".equals(b.configs.get("ui.mc_creative_screen")), "V4 26 creative=1");
            check("0".equals(b.configs.get("ui.mc_creative_search")), "V4 26 hidden creative search=0");
            cr.searchBox.visible = true;
            ad.onTick(mc, HostAbi.MC_26_1_2);
            check("1".equals(b.configs.get("ui.mc_creative_search")), "V4 26 creative search=1");

            ad.uninstall();
            check("0".equals(b.configs.get("ui.mc_container_screen")), "V4 26 uninstall resets container=0");
            check("0".equals(b.configs.get("ui.mc_creative_screen")), "V4 26 uninstall resets creative=0");
            check("0".equals(b.configs.get("ui.mc_creative_search")), "V4 26 uninstall resets search=0");

            ad.install();
            MinecraftAdapter26.onMinecraftInit(mc);
            ad.onTick(mc, HostAbi.MC_26_1_2);
            check("1".equals(b.configs.get("ui.mc_creative_search")), "V4 26 re-init restores search=1");
            ad.onShutdown(mc);
            check("0".equals(b.configs.get("ui.mc_container_screen")), "V4 26 shutdown resets container=0");
            check("0".equals(b.configs.get("ui.mc_creative_screen")), "V4 26 shutdown resets creative=0");
            check("0".equals(b.configs.get("ui.mc_creative_search")), "V4 26 shutdown resets search=0");
            ad.uninstall();
            rt.shutdown();

            // Issue #18 dedicated server: CAP_WORLD_READ ingests server chunks immediately without Vessel draw.
            MockBackend bDed = new MockBackend();
            bDed.hooksMask = 0L;
            HostCoreRuntime rtDed = new HostCoreRuntime(bDed, tmp.resolve("v4-26-ded"), HostAbi.MC_26_1_2, true, false, true);
            MinecraftAdapter26 adDed = new MinecraftAdapter26(rtDed);
            try {
                rtDed.loadMappings(mv);
                rtDed.init(0L);
                adDed.install();
                V4Level26 dedSrv = new V4Level26(false);
                MinecraftAdapter26.onChunkLoad(dedSrv, new V4ChunkPos26(5, 6));
                checkEq(0L, dedSrv.chunkLookups, "V4 26 ded server skips ingest when CAP_WORLD_READ clear");
                rtDed.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
                rtDed.syncHooksMask();
                MinecraftAdapter26.onChunkLoad(dedSrv, new V4ChunkPos26(5, 6));
                checkEq(1L, dedSrv.chunkLookups, "V4 26 ded server ingests server chunk when CAP_WORLD_READ set");
                check(!rtDed.isVesselTerrainDrawActive(), "V4 26 ded server keeps Vessel draw inactive");
            } finally {
                adDed.uninstall();
                rtDed.shutdown();
                check(!rtDed.isTerrainIngestActive(), "V4 26 ded server shutdown clears activeCapsMask");
            }
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    private static final class MockBackend implements NativeBackend {
        interface DispatchCallback {
            int onDispatch(OffHeapRegion frame, long hookBit);
        }

        private long nextAddr = 0x20000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final Map<String, String> configs = new LinkedHashMap<String, String>();
        final AtomicInteger setConfigCalls = new AtomicInteger();
        long hooksMask;
        DispatchCallback onDispatch;

        @Override public String backendName() { return "mock"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }

        @Override
        public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) {
                nextAddr += (align - rem);
            }
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }

        private synchronized HeapRegion find(long addr) {
            return regions.get(Long.valueOf(addr));
        }

        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) {
            HeapRegion f = find(frameAddr);
            if (f != null) {
                f.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
                return 0;
            }
            return -1;
        }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            HeapRegion f = find(frameAddr);
            return (onDispatch != null && f != null) ? onDispatch.onDispatch(f, hookBit) : 0;
        }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int w, int h) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        volatile int failHudHiddenRemaining;
        @Override public int setConfig(long flags, String key, String val) {
            setConfigCalls.incrementAndGet();
            if ("hud.hidden".equals(key) && failHudHiddenRemaining > 0) {
                failHudHiddenRemaining--;
                return -1;
            }
            configs.put(key, val);
            return 0;
        }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion r = find(outAddr);
                if (r != null && outCap >= 8L) {
                    r.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                }
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }
}