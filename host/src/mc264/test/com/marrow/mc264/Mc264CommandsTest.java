package com.marrow.mc264;

import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import java.io.InputStream;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.permissions.PermissionProviderCheck;

/**
 * Unit and bytecode-verification tests for {@link Mc264ClientCommands},
 * {@link Mc264ServerCommands}, {@link Mc264PackLoadHost}, and the client-only
 * {@code SuggestionBox.fromPacket} hook.
 *
 * <p>Pure gate, routing, parser, and classfile checks always run (including on the 18-JAR
 * compile-only {@code MARROW_MC264_CP}). Live {@link SuggestionBox} / {@code Commands}
 * initialization checks skip cleanly when runtime logging libraries are absent.
 */
public final class Mc264CommandsTest {
    private static final String[] RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264CommandsTest() {}

    public static void main(String[] args) throws Exception {
        testClientCommandGatesAndRouting();
        testClientModIdJsonParsing();
        testSendUnattendedAndSuggestionBoxBytecode();
        testServerCommandAccessGates();
        testServerCommandDispatch();
        testPackLoadRequestResultAndEffectParticleGuard();
        if (hasRuntimeDeps()) {
            testSuggestionBoxRegistration();
            System.out.println("Mc264CommandsTest: ALL PASSED (" + checks + " checks, incl. SuggestionBox)");
        } else {
            System.out.println("[Mc264CommandsTest] SKIPPED live SuggestionBox init (compile-only MARROW_MC264_CP)");
            System.out.println("Mc264CommandsTest: ALL PASSED (" + checks + " checks)");
        }
    }

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264CommandsTest.class.getClassLoader();
        for (String r : RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                return false;
            }
        }
        return true;
    }

    private static void testClientCommandGatesAndRouting() {
        Mc264ClientCommands.ClientGateContext localDev = new Mc264ClientCommands.ClientGateContext(
            false, true, true, true, true, true, true, false, false);
        Mc264ClientCommands.ClientGateContext noDev = new Mc264ClientCommands.ClientGateContext(
            false, true, true, false, true, true, true, false, false);
        Mc264ClientCommands.ClientGateContext remote = new Mc264ClientCommands.ClientGateContext(
            false, true, true, true, false, false, false, false, false);
        Mc264ClientCommands.ClientGateContext lanPublished = new Mc264ClientCommands.ClientGateContext(
            false, true, true, true, true, true, true, false, true);
        Mc264ClientCommands.ClientGateContext dedicated = new Mc264ClientCommands.ClientGateContext(
            false, true, true, true, true, true, true, true, false);
        Mc264ClientCommands.ClientGateContext suppressed = new Mc264ClientCommands.ClientGateContext(
            true, true, true, true, true, true, true, false, false);
        Mc264ClientCommands.ClientGateContext wrongThread = new Mc264ClientCommands.ClientGateContext(
            false, false, true, true, true, true, true, false, false);
        Mc264ClientCommands.ClientGateContext notChat = new Mc264ClientCommands.ClientGateContext(
            false, true, false, true, true, true, true, false, false);

        // Non-matching commands pass through untouched.
        for (String other : List.of("give @s stone", "mode", "mods", "marrowx", "//set 0", "")) {
            Mc264ClientCommands.Decision d = Mc264ClientCommands.evaluate(localDev, other);
            check(d.action() == Mc264ClientCommands.Action.PASS_THROUGH && !d.consume(),
                "pass through: " + other);
        }

        // Ui.send_chat (suppressed) rejects ALL /mod and /marrow commands and consumes them (never sent).
        for (String cmd : List.of("mod", "mod list", "mod new evil", "marrow", "marrow rewind latest",
            "marrow config reload", "/marrow rewind latest", "//marrow config reload", "/mod new evil", "///mod list")) {
            Mc264ClientCommands.Decision d = Mc264ClientCommands.evaluate(suppressed, cmd);
            check(d.action() == Mc264ClientCommands.Action.REJECT_SUPPRESSED && d.consume(),
                "Ui.send_chat blocked and consumed: " + cmd);
        }

        // Wrong thread and non-ChatScreen (book/sign/clickEvent/null) rejected and consumed.
        for (Mc264ClientCommands.ClientGateContext bad : List.of(wrongThread, notChat)) {
            Mc264ClientCommands.Decision d1 = Mc264ClientCommands.evaluate(bad, "mod new hi");
            Mc264ClientCommands.Decision d2 = Mc264ClientCommands.evaluate(bad, "mod list");
            Mc264ClientCommands.Decision d3 = Mc264ClientCommands.evaluate(bad, "marrow rewind latest");
            check(d1.action() == Mc264ClientCommands.Action.REJECT_LOCAL && d1.consume(), "bad origin rejects mod new");
            check(d2.action() == Mc264ClientCommands.Action.REJECT_LOCAL && d2.consume(), "bad origin rejects mod list");
            check(d3.action() == Mc264ClientCommands.Action.REJECT_LOCAL && d3.consume(), "bad origin rejects marrow rewind");
        }

        // Read-only /mod subcommands work on remote, LAN, and !devMode, and are always consumed locally.
        for (Mc264ClientCommands.ClientGateContext ctx : List.of(localDev, noDev, remote, lanPublished)) {
            for (String ro : List.of("mod", "mod list", "mod status", "mod help")) {
                Mc264ClientCommands.Decision d = Mc264ClientCommands.evaluate(ctx, ro);
                check(d.action() == Mc264ClientCommands.Action.MOD_CTL && d.consume(),
                    "read-only allowed and consumed: " + ro);
            }
        }

        // Mutating /mod subcommands rejected on !devMode, remote, LAN-published, dedicated; allowed on localDev.
        List<String> muts = List.of(
            "mod allow",
            "mod new add a hook",
            "mod edit grapple faster",
            "mod reload grapple",
            "mod load revs/grapple/r1.clot",
            "mod disable grapple",
            "mod enable grapple",
            "mod rollback grapple 1",
            "mod unload grapple",
            "mod cancel 1"
        );
        for (String m : muts) {
            for (Mc264ClientCommands.ClientGateContext bad : List.of(noDev, remote, lanPublished, dedicated)) {
                Mc264ClientCommands.Decision d = Mc264ClientCommands.evaluate(bad, m);
                check(d.action() == Mc264ClientCommands.Action.REJECT_LOCAL && d.consume(),
                    "mutation blocked and never sent over wire: " + m);
            }
            Mc264ClientCommands.Decision ok = Mc264ClientCommands.evaluate(localDev, m);
            check(ok.action() == Mc264ClientCommands.Action.MOD_CTL && ok.consume(),
                "mutation allowed in localDev: " + m);
        }

        // /marrow client-only vs server-forwarded routing.
        Mc264ClientCommands.Decision bare = Mc264ClientCommands.evaluate(remote, "marrow");
        check(bare.action() == Mc264ClientCommands.Action.OPEN_BUILTIN && "0xFF01".equals(bare.payload()) && bare.consume(),
            "/marrow opens 0xFF01");
        Mc264ClientCommands.Decision tl = Mc264ClientCommands.evaluate(remote, "marrow timeline");
        check(tl.action() == Mc264ClientCommands.Action.OPEN_BUILTIN && "0xFF02".equals(tl.payload()) && tl.consume(),
            "/marrow timeline opens 0xFF02");
        Mc264ClientCommands.Decision xr = Mc264ClientCommands.evaluate(remote, "marrow xray radius 32");
        check(xr.action() == Mc264ClientCommands.Action.XRAY_LOCAL && "radius 32".equals(xr.payload()) && xr.consume(),
            "/marrow xray handled locally");
        Mc264ClientCommands.Decision st = Mc264ClientCommands.evaluate(remote, "marrow status");
        check(st.action() == Mc264ClientCommands.Action.MOD_CTL && "status".equals(st.payload()) && st.consume(),
            "/marrow status handled locally");
        for (String srvCmd : List.of("marrow snapshot test", "marrow rewind latest", "marrow ff 100",
            "marrow forecast 200", "marrow catchup skip", "marrow quarantine foo", "marrow config reload",
            "marrow reload-config", "marrow pack", "marrow xray allow_all on", "marrow xray ALLOW_ALL off")) {
            Mc264ClientCommands.Decision d = Mc264ClientCommands.evaluate(localDev, srvCmd);
            check(d.action() == Mc264ClientCommands.Action.FORWARD_TO_SERVER && !d.consume(),
                "forwards to server: " + srvCmd);
        }
    }

    private static void testClientModIdJsonParsing() {
        byte[] raw = "[{\"slot\":0,\"id\":\"enderio\"},{\"slot\":1,\"id\":\"grapple\"},{\"slot\":2,\"id\":\"enderio\"},{\"slot\":3,\"id\":\"BAD!\"},{\"slot\":4,\"id\":\"marrow\"}]"
            .getBytes(StandardCharsets.UTF_8);
        List<String> ids = Mc264ClientCommands.parseModIdsJson(raw);
        check(ids.equals(List.of("enderio", "grapple")), "parseModIdsJson filters and deduplicates: " + ids);
        check(Mc264ClientCommands.parseModIdsJson("not json".getBytes(StandardCharsets.UTF_8)).isEmpty(),
            "parseModIdsJson rejects malformed JSON");
    }

    private static void testSendUnattendedAndSuggestionBoxBytecode() throws Exception {
        ClassLoader cl = Mc264CommandsTest.class.getClassLoader();
        // 1. Verify ClientPacketListener.sendUnattendedCommand never calls sendCommand or Mc264ClientCommands.
        byte[] cplBytes = readClassBytes(cl, Mc264Hooks.CLS_CLIENT_PACKET_LISTENER + ".class");
        ClassModel cpl = ClassFile.of().parse(cplBytes);
        boolean foundUnattended = false;
        for (ClassElement ce : cpl) {
            if (ce instanceof MethodModel mm && "sendUnattendedCommand".equals(mm.methodName().stringValue())) {
                foundUnattended = true;
                for (CodeElement codeEl : mm.code().orElseThrow()) {
                    if (codeEl instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        check(!"sendCommand".equals(name), "sendUnattendedCommand must not call sendCommand");
                        check(!"onClientSendCommand".equals(name), "sendUnattendedCommand must not call onClientSendCommand");
                        check(!Mc264Hooks.CLIENT_COMMANDS.equals(owner),
                            "sendUnattendedCommand must not call Mc264ClientCommands");
                    }
                }
            }
        }
        check(foundUnattended, "found ClientPacketListener.sendUnattendedCommand");

        // 2. Patch and verify real SuggestionBox.class (client only; untouched on dedicated server).
        byte[] sbBytes = readClassBytes(cl, Mc264Hooks.CLS_SUGGESTION_BOX + ".class");
        ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(ClassFileHooker.resolverFor(cl));
        check(Mc264Hooks.patchClass(Mc264Hooks.CLS_SUGGESTION_BOX, sbBytes, true, resolver) == null,
            "dedicated server does not patch SuggestionBox");
        byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_SUGGESTION_BOX, sbBytes, false, resolver);
        check(patched != null && patched.length > 0, "client patches SuggestionBox");
        List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
        check(errs.isEmpty(), "patched SuggestionBox verifies cleanly: " + errs);

        ClassModel sbModel = ClassFile.of().parse(patched);
        boolean hookedFromPacket = false;
        boolean hookedFromFullTree = false;
        for (ClassElement ce : sbModel) {
            if (ce instanceof MethodModel mm) {
                String mn = mm.methodName().stringValue();
                if ("fromPacket".equals(mn) || "fromFullTree".equals(mn)) {
                    for (CodeElement codeEl : mm.code().orElseThrow()) {
                        if (codeEl instanceof InvokeInstruction inv
                            && Mc264Hooks.CLIENT_COMMANDS.equals(inv.owner().asInternalName())
                            && "onSuggestionBoxDispatcher".equals(inv.name().stringValue())) {
                            if ("fromPacket".equals(mn)) {
                                hookedFromPacket = true;
                            } else {
                                hookedFromFullTree = true;
                            }
                        }
                    }
                }
            }
        }
        check(hookedFromPacket, "SuggestionBox.fromPacket invokes Mc264ClientCommands.onSuggestionBoxDispatcher");
        check(!hookedFromFullTree, "SuggestionBox.fromFullTree stays untouched");
    }

    private static void testSuggestionBoxRegistration() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // Read-only (remote / non-dev).
        CommandDispatcher<SuggestionContext> ro = new CommandDispatcher<>();
        Mc264ClientCommands.registerSuggestions(ro, false, () -> List.of("grapple", "enderio"));
        CommandNode<SuggestionContext> modRo = ro.getRoot().getChild("mod");
        check(modRo != null, "mod registered (ro)");
        check(modRo.getChild("list") != null && modRo.getChild("status") != null, "mod list/status present (ro)");
        for (String mut : List.of("new", "edit", "reload", "load", "disable", "enable", "rollback", "unload", "cancel", "allow")) {
            check(modRo.getChild(mut) == null, "mutating /mod " + mut + " hidden when !allowMutating");
        }
        assertAllRestricted(modRo);
        CommandNode<SuggestionContext> marrowRo = ro.getRoot().getChild("marrow");
        check(marrowRo != null && marrowRo.getChild("xray") != null && marrowRo.getChild("timeline") != null,
            "marrow registered (ro)");
        assertAllRestricted(marrowRo);

        // Local dev: mutating /mod subcommands present.
        CommandDispatcher<SuggestionContext> rw = new CommandDispatcher<>();
        Mc264ClientCommands.registerSuggestions(rw, true, () -> List.of("grapple", "enderio"));
        CommandNode<SuggestionContext> modRw = rw.getRoot().getChild("mod");
        for (String mut : List.of("new", "edit", "reload", "load", "disable", "enable", "rollback", "unload", "cancel", "allow")) {
            check(modRw.getChild(mut) != null, "mutating /mod " + mut + " present in local dev");
        }
        assertAllRestricted(modRw);
    }

    private static void assertAllRestricted(CommandNode<SuggestionContext> node) {
        check(node.getRequirement() instanceof PermissionProviderCheck<?> ppc
                && SuggestionBox.RESTRICTED_COMMAND_CHECK.equals(ppc.test()),
            "node '" + node.getName() + "' must require SuggestionBox.RESTRICTED_COMMAND_CHECK");
        for (CommandNode<SuggestionContext> child : node.getChildren()) {
            assertAllRestricted(child);
        }
    }

    private static void testServerCommandAccessGates() {
        Mc264ServerCommands.SourceGate cmdBlock = new Mc264ServerCommands.SourceGate(false, false, 2, false, false, false);
        Mc264ServerCommands.SourceGate fnLevel3 = new Mc264ServerCommands.SourceGate(false, false, 3, true, false, false);
        Mc264ServerCommands.SourceGate entitySrc = new Mc264ServerCommands.SourceGate(false, true, 4, true, false, false);
        Mc264ServerCommands.SourceGate nonOp = new Mc264ServerCommands.SourceGate(true, true, 0, true, false, false);
        Mc264ServerCommands.SourceGate mod1 = new Mc264ServerCommands.SourceGate(true, true, 1, true, false, false);
        Mc264ServerCommands.SourceGate op2Ded = new Mc264ServerCommands.SourceGate(true, true, 2, true, false, false);
        Mc264ServerCommands.SourceGate op3Ded = new Mc264ServerCommands.SourceGate(true, true, 3, true, false, false);
        Mc264ServerCommands.SourceGate spOwnerNoCheats = new Mc264ServerCommands.SourceGate(true, true, 0, false, false, true);
        Mc264ServerCommands.SourceGate lanOwnerNoCheats = new Mc264ServerCommands.SourceGate(true, true, 0, false, true, true);
        Mc264ServerCommands.SourceGate consoleDed = new Mc264ServerCommands.SourceGate(false, false, 4, true, false, false);
        Mc264ServerCommands.SourceGate consoleSp = new Mc264ServerCommands.SourceGate(false, false, 4, false, false, false);

        for (Mc264ServerCommands.SourceGate bad : List.of(cmdBlock, fnLevel3, entitySrc, nonOp, mod1, lanOwnerNoCheats)) {
            check(Mc264ServerCommands.checkAccess(bad, "snapshot", "") != null, "reject snapshot for " + bad);
            check(Mc264ServerCommands.checkAccess(bad, "rewind", "latest") != null, "reject rewind for " + bad);
            check(Mc264ServerCommands.checkAccess(bad, "quarantine", "foo") != null, "reject quarantine for " + bad);
            check(Mc264ServerCommands.checkAccess(bad, "config", "reload") != null, "reject config reload for " + bad);
            check(Mc264ServerCommands.checkAccess(bad, "reload-config", "") != null, "reject reload-config for " + bad);
        }

        // Dedicated op 2 can snapshot/rewind/ff, cannot config reload / reload-config / xray allow_all / catchup.
        check(Mc264ServerCommands.checkAccess(op2Ded, "snapshot", "") == null, "op2 ded snapshot");
        check(Mc264ServerCommands.checkAccess(op2Ded, "rewind", "1") == null, "op2 ded rewind");
        check(Mc264ServerCommands.checkAccess(op2Ded, "config", "reload") != null, "op2 ded config reload denied");
        check(Mc264ServerCommands.checkAccess(op2Ded, "reload-config", "") != null, "op2 ded reload-config denied");
        check(Mc264ServerCommands.checkAccess(op2Ded, "xray", "allow_all") != null, "op2 ded xray allow_all denied");
        check(Mc264ServerCommands.checkAccess(op3Ded, "config", "reload") == null, "op3 ded config reload allowed");
        check(Mc264ServerCommands.checkAccess(op3Ded, "reload-config", "") == null, "op3 ded reload-config allowed");
        check(Mc264ServerCommands.checkAccess(op3Ded, "catchup", "100") != null, "op3 ded catchup denied");
        check(Mc264ServerCommands.checkAccess(consoleDed, "catchup", "100") != null, "console ded catchup denied");
        check(Mc264ServerCommands.checkAccess(consoleDed, "config", "reload") == null, "console ded config reload allowed");

        // Unpublished SP owner (even level 0) and SP console allowed for everything incl. catchup.
        check(Mc264ServerCommands.checkAccess(spOwnerNoCheats, "catchup", "100") == null, "sp owner catchup");
        check(Mc264ServerCommands.checkAccess(spOwnerNoCheats, "config", "reload") == null, "sp owner config reload");
        check(Mc264ServerCommands.checkAccess(consoleSp, "catchup", "skip") == null, "sp console catchup");
    }

    private static void testServerCommandDispatch() {
        List<String> calls = new ArrayList<>();
        Map<Long, byte[]> queries = new HashMap<>();
        queries.put(HostCoreRuntime.QUERY_PACK_SWAP_STATUS_JSON,
            "{\"staging\":false,\"pack_epoch\":4,\"append_mode\":true,\"active_slots\":2,\"cdylibs_loaded\":3,\"cdylibs_cap\":2048,\"last_error\":\"\",\"revs\":[{\"mod_id\":\"grapple\",\"slot\":1,\"clot_slot\":2,\"current_rev\":2}]}"
                .getBytes(StandardCharsets.UTF_8));
        queries.put(HostAbi.QUERY_MOD_LIST_JSON,
            "[{\"slot\":0,\"id\":\"enderio\"},{\"slot\":1,\"id\":\"grapple\"}]".getBytes(StandardCharsets.UTF_8));
        queries.put(HostCoreRuntime.QUERY_TIMELINE_JSON,
            "{\"catchup_mode\":\"prompt\",\"snapshots\":[{\"id\":7,\"tick\":1200,\"label\":\"before\",\"total_bytes\":512}],\"total_bytes\":512,\"cap_bytes\":67108864,\"active_job\":null,\"pending_catchup\":{\"ticks\":2400},\"last_receipt\":{\"ticks_requested\":1200,\"ticks_run\":1200,\"exact\":true}}"
                .getBytes(StandardCharsets.UTF_8));

        Mc264ServerCommands.RuntimeOps ops = new Mc264ServerCommands.RuntimeOps() {
            @Override public boolean isInitialized() { return true; }
            @Override public int setControl(String key, String value) { calls.add("ctl:" + key + "=" + value); return 0; }
            @Override public int setConfig(String key, String value) { calls.add("cfg:" + key + "=" + value); return 0; }
            @Override public byte[] queryBytes(long kind, long arg) { return queries.get(kind); }
            @Override public int reloadConfig() { calls.add("reload_cfg"); return 3; }
            @Override public int snapshot(String label, long unixMs) { calls.add("snap:" + label + "@" + unixMs); return 8; }
            @Override public int rewind(long id) { calls.add("rewind:" + id); return id == 0 ? 7 : (int) id; }
            @Override public long nowMillis() { return 1_700_000_000_000L; }
        };
        Mc264ServerCommands.SourceGate spOwner = new Mc264ServerCommands.SourceGate(true, true, 0, false, false, true);

        check(Mc264ServerCommands.isMarrowCommand("marrow status"), "isMarrowCommand without slash");
        check(!Mc264ServerCommands.isMarrowCommand("/marrow"), "isMarrowCommand rejects leading slash");
        check(!Mc264ServerCommands.isMarrowCommand("/marrow rewind latest"), "isMarrowCommand rejects //marrow bypass");
        check(!Mc264ServerCommands.dispatch(ops, spOwner, "/marrow rewind latest").getFirst().ok(),
            "dispatch rejects leading slash");
        check(!Mc264ServerCommands.isMarrowCommand("marrow2"), "isMarrowCommand rejects prefix");

        // Opped LAN guest must NOT open 0xFF02 on the host's screen; local SP owner may.
        Mc264ServerCommands.SourceGate lanGuestOp = new Mc264ServerCommands.SourceGate(true, true, 4, false, true, false);
        Mc264ServerCommands.CommandReply guestTl = Mc264ServerCommands.dispatch(ops, lanGuestOp, "marrow timeline").getFirst();
        check(guestTl.ok() && guestTl.message().startsWith("Timeline:"), "LAN guest gets timeline summary");
        check(!calls.contains("ctl:marrow.ctl.ui.open_builtin=0xFF02"), "LAN guest cannot open host 0xFF02");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow timeline").getFirst().ok(), "SP owner opens timeline");
        check(calls.contains("ctl:marrow.ctl.ui.open_builtin=0xFF02"), "SP owner triggers 0xFF02");

        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow snapshot pre-edit").getFirst().ok(), "snapshot ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind latest").getFirst().ok(), "rewind latest ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind 7").getFirst().ok(), "rewind 7 ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow forecast 1200 500 --exact").getFirst().ok(), "forecast ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow ff 600 --exact").getFirst().ok(), "ff ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow ff cancel").getFirst().ok(), "ff cancel ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow catchup preview").getFirst().ok(), "catchup preview ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow catchup skip").getFirst().ok(), "catchup skip ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow quarantine grapple").getFirst().ok(), "quarantine ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow unquarantine grapple").getFirst().ok(), "unquarantine ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow config reload").getFirst().ok(), "config reload ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow reload-config").getFirst().ok(), "reload-config ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow xray radius 64").getFirst().ok(), "xray radius ok");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow pack").size() == 2, "pack lists header + rev");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow snapshots").size() == 2, "snapshots lists header + entry");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow status").getFirst().message().contains("mods=2"), "status summary");

        check(calls.contains("snap:pre-edit@1700000000000"), "snapshot hook called");
        check(calls.contains("rewind:0") && calls.contains("rewind:7"), "rewind hook called");
        check(calls.contains("ctl:marrow.ctl.mod.quarantine=set:grapple"), "quarantine ctl");
        check(calls.contains("ctl:marrow.ctl.mod.quarantine=clear:grapple"), "unquarantine ctl");
        check(calls.contains("ctl:marrow.ctl.sim.cancel_ff="), "cancel_ff ctl");
        check(calls.contains("ctl:marrow.ctl.sim.skip_catchup=1700000000000"), "skip_catchup ctl");
        check(calls.contains("cfg:marrow.xray.radius=64"), "xray radius cfg");

        // Pending catchup ticks above MAX_SIM_TICKS are clamped.
        queries.put(HostCoreRuntime.QUERY_TIMELINE_JSON,
            "{\"catchup_mode\":\"prompt\",\"snapshots\":[],\"pending_catchup\":{\"ticks\":99999999}}"
                .getBytes(StandardCharsets.UTF_8));
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow catchup").getFirst().ok(), "clamped catchup ok");
        check(calls.stream().anyMatch(c -> c.startsWith("ctl:marrow.ctl.sim.start_ff=") && c.contains("\"ticks\":576000")),
            "catchup clamps pending_catchup.ticks to MAX_SIM_TICKS");
    }

    private static void testPackLoadRequestResultAndEffectParticleGuard() {
        String reqJson = "{\"req_id\":9,\"op\":\"load\",\"abs_path\":\"/x/r1.clot\",\"rel_path\":\"revs/g/r1.clot\","
            + "\"mod_id\":\"grapple\",\"rev\":2,\"reset_state\":true,\"policy\":\"workbench\","
            + "\"allowed_svc_mask_hex\":\"\",\"has_mcnt\":true,\"has_assets\":true,\"has_data\":false}";
        Mc264PackLoadHost.PackLoadRequest req = Mc264PackLoadHost.parseRequest(reqJson);
        check(req != null && req.reqId() == 9L && "load".equals(req.op()) && Integer.valueOf(2).equals(req.rev())
            && req.resetState() && req.hasMcnt() && req.hasAssets() && !req.hasData(), "parseRequest valid");
        check(Mc264PackLoadHost.parseRequest("{}") == null, "parseRequest rejects empty");
        check(Mc264PackLoadHost.parseRequest("{\"req_id\":1,\"op\":\"load\",\"rev\":0}") == null, "parseRequest rejects rev=0");

        String resJson = Mc264PackLoadHost.buildResultJson(
            9L, false, 409, -1, -1, "grapple", 0L, 0L, true, false, List.of("grapple:old"), "restart needed");
        check(resJson.contains("\"needs_restart\":true") && resJson.contains("grapple:old"), "buildResultJson fields");

        // Build MCNT v1 containing one TBL_EFFECT and one TBL_PARTICLE.
        byte[] effName = "grapple:dash".getBytes(StandardCharsets.UTF_8);
        byte[] partName = "grapple:spark".getBytes(StandardCharsets.UTF_8);
        int effOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int partOff = effOff + McntDefs.STRIDE_EFFECT;
        int poolOff = partOff + McntDefs.STRIDE_PARTICLE;
        int total = poolOff + effName.length + partName.length;
        ByteBuffer mb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        mb.putInt(0, ItemDef88.MCNT_MAGIC);
        mb.putInt(4, ItemDef88.MCNT_VERSION);
        mb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        mb.putLong(16, total);
        mb.putInt(24, poolOff);
        mb.putInt(28, effName.length + partName.length);
        int dEff = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_EFFECT * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dEff, effOff);
        mb.putInt(dEff + 4, 1);
        mb.putInt(dEff + 8, McntDefs.STRIDE_EFFECT);
        mb.putLong(effOff, Xxh64.hash("grapple:dash"));
        mb.putInt(effOff + 8, 0);
        mb.putInt(effOff + 12, effName.length);
        int dPart = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_PARTICLE * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dPart, partOff);
        mb.putInt(dPart + 4, 1);
        mb.putInt(dPart + 8, McntDefs.STRIDE_PARTICLE);
        mb.putLong(partOff, Xxh64.hash("grapple:spark"));
        mb.putInt(partOff + 8, effName.length);
        mb.putInt(partOff + 12, partName.length);
        mb.position(poolOff);
        mb.put(effName);
        mb.put(partName);
        byte[] mcnt = mb.array();

        String bothKnown = Mc264PackLoadHost.findUnsupportedNewEffectOrParticle(
            mcnt, Set.of("grapple:dash")::contains, Set.of("grapple:spark")::contains);
        check(bothKnown == null, "existing effect/particle allowed");

        String newEff = Mc264PackLoadHost.findUnsupportedNewEffectOrParticle(
            mcnt, Set.<String>of()::contains, Set.of("grapple:spark")::contains);
        check(newEff != null && newEff.contains("grapple:dash") && newEff.contains("TBL_EFFECT"),
            "new TBL_EFFECT rejected with restart message: " + newEff);

        String newPart = Mc264PackLoadHost.findUnsupportedNewEffectOrParticle(
            mcnt, Set.of("grapple:dash")::contains, Set.<String>of()::contains);
        check(newPart != null && newPart.contains("grapple:spark") && newPart.contains("TBL_PARTICLE"),
            "new TBL_PARTICLE rejected with restart message: " + newPart);
    }

    private static byte[] readClassBytes(ClassLoader cl, String resource) throws Exception {
        try (InputStream in = cl.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("Missing class resource: " + resource);
            }
            return in.readAllBytes();
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        checks++;
    }
}