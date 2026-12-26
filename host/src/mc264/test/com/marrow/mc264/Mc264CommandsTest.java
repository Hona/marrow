package com.marrow.mc264;

import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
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
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.SignableCommand;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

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
        testServerCommandTimelineSidecarWiring();
        testClientLocalXraySyncsRemoteSubscription();
        testPackLoadRequestResultAndEffectParticleGuard();
        testCommandTreeCodecAndBrigadier();
        testTrackedCommandResultsWiring();
        testDynamicCommandSuggestionsWiring();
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

        // 3. Verify Mc264ClientCommands never calls raw Brigadier *ArgumentType factories
        // (26.4.1 SignableCommand requires SerializableArgument wrappers).
        byte[] ccBytes = readClassBytes(cl, Mc264Hooks.CLIENT_COMMANDS + ".class");
        ClassModel ccModel = ClassFile.of().parse(ccBytes);
        for (ClassElement ce : ccModel) {
            if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                for (CodeElement codeEl : mm.code().get()) {
                    if (codeEl instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        boolean rawBrigadierArg = owner.startsWith("com/mojang/brigadier/arguments/")
                            && !"com/mojang/brigadier/arguments/ArgumentType".equals(owner);
                        check(!rawBrigadierArg,
                            "Mc264ClientCommands must use SerializableArgument wrappers, not " + owner);
                    }
                }
            }
        }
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
        CommandNode<SuggestionContext> marrowRw = rw.getRoot().getChild("marrow");
        check(marrowRw != null, "marrow registered (rw)");
        assertAllRestricted(marrowRw);

        // Every ArgumentCommandNode in both /mod and /marrow must be a 26.4.1 SerializableArgument wrapper.
        check(assertAllSerializableArgs(modRo) == 0, "ro /mod has no argument nodes");
        check(assertAllSerializableArgs(marrowRo) >= 10, "ro /marrow argument nodes checked");
        int rwModArgs = assertAllSerializableArgs(modRw);
        int rwMarrowArgs = assertAllSerializableArgs(marrowRw);
        check(rwModArgs >= 10, "rw /mod argument nodes checked: " + rwModArgs);
        check(rwMarrowArgs >= 10, "rw /marrow argument nodes checked: " + rwMarrowArgs);

        // Parse and run SignableCommand.of on every argument-bearing branch (matches ClientPacketListener.sendCommand).
        SuggestionContext ctx = new TestSuggestionContext();
        for (String sample : List.of(
            "marrow ff 10000",
            "marrow ff 10000 5000 --exact",
            "marrow fastforward 600 --exact",
            "marrow forecast 1200 500 --exact",
            "marrow catchup 100",
            "marrow snapshot before break",
            "marrow snap s1",
            "marrow rewind latest",
            "marrow rewind 1",
            "marrow rewind before break",
            "marrow xray radius 64",
            "marrow quarantine grapple",
            "marrow unquarantine grapple",
            "mod new make a grapple",
            "mod edit grapple make it faster",
            "mod reload grapple",
            "mod load grapple",
            "mod disable grapple",
            "mod enable grapple",
            "mod rollback grapple 2",
            "mod unload grapple",
            "mod cancel 3"
        )) {
            ParseResults<SuggestionContext> parsed = rw.parse(sample, ctx);
            check(parsed.getExceptions().isEmpty() && !parsed.getReader().canRead(),
                "sample parses cleanly: '" + sample + "' errs=" + parsed.getExceptions()
                    + " rem='" + parsed.getReader().getRemaining() + "'");
            SignableCommand<SuggestionContext> signable = SignableCommand.of(parsed);
            check(!signable.requiresSignature(), "sample does not require chat signature: " + sample);
        }
    }

    private static void assertAllRestricted(CommandNode<SuggestionContext> node) {
        check(node.getRequirement() instanceof PermissionProviderCheck<?> ppc
                && SuggestionBox.RESTRICTED_COMMAND_CHECK.equals(ppc.test()),
            "node '" + node.getName() + "' must require SuggestionBox.RESTRICTED_COMMAND_CHECK");
        for (CommandNode<SuggestionContext> child : node.getChildren()) {
            assertAllRestricted(child);
        }
    }

    private static int assertAllSerializableArgs(CommandNode<SuggestionContext> node) {
        int count = 0;
        if (node instanceof ArgumentCommandNode<?, ?> argNode) {
            check(SerializableArgument.castOrThrow(argNode.getType()) != null,
                "arg node '" + argNode.getName() + "' passes SerializableArgument.castOrThrow");
            check(SerializableArgument.unwrapOrThrow(argNode.getType()) != null,
                "arg node '" + argNode.getName() + "' passes SerializableArgument.unwrapOrThrow");
            count++;
        }
        for (CommandNode<SuggestionContext> child : node.getChildren()) {
            count += assertAllSerializableArgs(child);
        }
        return count;
    }

    private static final class TestSuggestionContext implements SuggestionContext {
        @Override public PermissionSet permissions() { return PermissionSet.ALL_PERMISSIONS; }
        @Override public FeatureFlagSet enabledFeatures() { return FeatureFlagSet.of(); }
        @Override public Collection<String> onlinePlayerNames() { return List.of(); }
        @Override public Collection<String> allTeams() { return List.of(); }
        @Override public Stream<Identifier> availableSounds() { return Stream.empty(); }
        @Override public Stream<Identifier> availablePostEffects() { return Stream.empty(); }
        @Override public MinecraftServer server() { return null; }
        @Override public Level level() { return null; }
        @Override public Set<ResourceKey<Level>> levels() { return Set.of(); }
        @Override public Entity entity() { return null; }
        @Override public Vec3 position() { return Vec3.ZERO; }
        @Override public HolderLookup.Provider holderLookups() { return null; }
        @Override public CompletableFuture<Suggestions> suggestObjectiveNames(CommandContext<?> c, SuggestionsBuilder b) {
            return b.buildFuture();
        }
        @Override public CompletableFuture<Suggestions> customSuggestion(CommandContext<?> c) {
            return Suggestions.empty();
        }
        @Override public <E> CompletableFuture<Suggestions> suggestRegistryElements(
            CommandContext<?> c,
            ResourceKey<? extends Registry<? extends E>> key,
            ElementSuggestionType type,
            SuggestionsBuilder b,
            Predicate<E> filter
        ) {
            return b.buildFuture();
        }
        @Override public <E> void suggestRegistryElements(
            HolderLookup<E> lookup,
            ElementSuggestionType type,
            SuggestionsBuilder b,
            Predicate<E> filter
        ) {}
        @Override public <T extends net.minecraft.world.level.storage.loot.Validatable>
            net.minecraft.commands.arguments.ValidationWrapper<T> getOrCreateValidationWrapper(
                Holder<T> holder,
                net.minecraft.util.context.ContextKeySet keys
            ) {
            throw new UnsupportedOperationException("unused in test");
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

        // Dedicated op 2 passes checkAccess for snapshot/rewind (defaultSidecarHook still enforces
        // unpublished singleplayer at execution time with rc=-3), and is denied admin/catchup subs.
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

        // /marrow rewind <id|latest|label>: exact label match, most recent on duplicates, crisp miss.
        queries.put(HostCoreRuntime.QUERY_TIMELINE_JSON,
            ("{\"catchup_mode\":\"prompt\",\"snapshots\":["
                + "{\"id\":7,\"tick\":1200,\"label\":\"before\",\"total_bytes\":512},"
                + "{\"id\":9,\"tick\":1400,\"label\":\"dup\",\"total_bytes\":512},"
                + "{\"id\":12,\"tick\":1600,\"label\":\"dup\",\"total_bytes\":512},"
                + "{\"id\":10,\"tick\":1500,\"label\":\"dup\",\"total_bytes\":512},"
                + "{\"id\":15,\"tick\":1800,\"label\":\"before break\",\"total_bytes\":512}"
                + "]}").getBytes(StandardCharsets.UTF_8));
        calls.clear();
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind before").getFirst().ok(), "rewind by label ok");
        check(calls.contains("rewind:7"), "rewind by label resolves #7");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind dup").getFirst().ok(), "rewind dup label ok");
        check(calls.contains("rewind:12"), "rewind dup label picks most recent #12");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind before break").getFirst().ok(), "rewind multi-word label ok");
        check(calls.contains("rewind:15"), "rewind multi-word label resolves #15");
        Mc264ServerCommands.CommandReply caseMiss = Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind Before").getFirst();
        check(!caseMiss.ok() && "No snapshot found matching 'Before'.".equals(caseMiss.message()),
            "rewind label match is exact/case-sensitive: " + caseMiss.message());
        Mc264ServerCommands.CommandReply miss = Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind nope").getFirst();
        check(!miss.ok() && "No snapshot found matching 'nope'.".equals(miss.message()),
            "rewind missing label message: " + miss.message());
        Mc264ServerCommands.CommandReply zeroMiss = Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind 0").getFirst();
        check(!zeroMiss.ok() && "No snapshot found matching '0'.".equals(zeroMiss.message()),
            "rewind 0 does not alias latest: " + zeroMiss.message());
        Mc264ServerCommands.CommandReply emptyRw = Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind").getFirst();
        check(!emptyRw.ok() && "Usage: /marrow rewind <id|latest|label>".equals(emptyRw.message()),
            "rewind empty usage: " + emptyRw.message());

        // Pending catchup ticks above MAX_SIM_TICKS are clamped.
        queries.put(HostCoreRuntime.QUERY_TIMELINE_JSON,
            "{\"catchup_mode\":\"prompt\",\"snapshots\":[],\"pending_catchup\":{\"ticks\":99999999}}"
                .getBytes(StandardCharsets.UTF_8));
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow catchup").getFirst().ok(), "clamped catchup ok");
        check(calls.stream().anyMatch(c -> c.startsWith("ctl:marrow.ctl.sim.start_ff=") && c.contains("\"ticks\":576000")),
            "catchup clamps pending_catchup.ticks to MAX_SIM_TICKS");
    }

    private static void testServerCommandTimelineSidecarWiring() {
        Mc264TimelineSidecar sidecar = new Mc264TimelineSidecar();
        Mc264ServerCommands.TimelineSidecarHook hook = Mc264ServerCommands.defaultSidecarHook(sidecar, null);
        // Without a local singleplayer MinecraftServer, defaultSidecarHook fails closed.
        check(hook.snapshot(null, null, "x", 10L) == -3, "defaultSidecarHook snapshot denies null server");
        check(hook.rewind(null, null, 0L) == -3, "defaultSidecarHook rewind denies null server");
        check(hook.rewindDetailed(null, null, 0L).status() == Mc264TimelineSidecar.RewindStatus.DENIED_NOT_SINGLEPLAYER,
            "defaultSidecarHook rewindDetailed denies null server");
        check(hook.startFastForward(null, null, 100L, 1000L, false, "ff") == -3,
            "defaultSidecarHook startFastForward denies null server");
        check(hook.runForecast(null, null, 100L, 1000L, false) == -3,
            "defaultSidecarHook runForecast denies null server");
        check(hook.cancelFastForward(null, null) == -3, "defaultSidecarHook cancelFastForward denies null server");

        // RewindResult -> rc and reply formatting.
        var okPlain = new Mc264TimelineSidecar.RewindResult(
            Mc264TimelineSidecar.RewindStatus.OK, 5L, 5, 1, 2, 0, 1, 0);
        check(Mc264ServerCommands.rewindResultToRc(okPlain) == 5, "rewindResultToRc OK");
        check("Rewound to snapshot #5.".equals(Mc264ServerCommands.formatRewindReply(okPlain).message()),
            "formatRewindReply OK plain");
        var okSkip = new Mc264TimelineSidecar.RewindResult(
            Mc264TimelineSidecar.RewindStatus.OK, 5L, 5, 1, 2, 3, 1, 4);
        Mc264ServerCommands.CommandReply skipReply = Mc264ServerCommands.formatRewindReply(okSkip);
        check(skipReply.ok() && skipReply.message().contains("3 unloaded block(s)")
            && skipReply.message().contains("4 unloaded container(s)"), "formatRewindReply skipped counts");
        var ovf = Mc264TimelineSidecar.RewindResult.fail(
            Mc264TimelineSidecar.RewindStatus.BLOCK_DELTA_OVERFLOW, 5L, -8);
        check(Mc264ServerCommands.rewindResultToRc(ovf) == -8, "rewindResultToRc overflow");
        Mc264ServerCommands.CommandReply ovfReply = Mc264ServerCommands.formatRewindReply(ovf);
        check(!ovfReply.ok() && ovfReply.message().contains("Marrow block changes"),
            "formatRewindReply explains block delta overflow");
        var itemOvf = Mc264TimelineSidecar.RewindResult.fail(
            Mc264TimelineSidecar.RewindStatus.ITEM_ENTITY_OVERFLOW, 6L, -8);
        check(Mc264ServerCommands.rewindResultToRc(itemOvf) == -8, "rewindResultToRc item overflow");
        Mc264ServerCommands.CommandReply itemOvfReply = Mc264ServerCommands.formatRewindReply(itemOvf);
        check(!itemOvfReply.ok() && itemOvfReply.message().contains("dropped item entities"),
            "formatRewindReply explains item entity overflow");

        // End-to-end dispatch -> Mc264TimelineSidecar -> tickWith pumps step_ff and flush_step.
        List<String> nativeCalls = new ArrayList<>();
        int[] nextSnap = { 1 };
        int[] stepRc = { 1 };
        int[] flushRc = { 2 };
        int[] drains = { 0 };
        Mc264TimelineSidecar.NativeOps nops = new Mc264TimelineSidecar.NativeOps() {
            @Override
            public int setControl(String key, String value) {
                nativeCalls.add(key + "=" + value);
                return switch (key) {
                    case HostCoreRuntime.CTL_SIM_SNAPSHOT -> nextSnap[0]++;
                    case HostCoreRuntime.CTL_SIM_RESTORE -> 1;
                    case Mc264TimelineSidecar.CTL_STEP_FF -> stepRc[0];
                    case Mc264TimelineSidecar.CTL_FLUSH_STEP -> {
                        int r = flushRc[0];
                        flushRc[0] = 0;
                        yield r;
                    }
                    default -> 0;
                };
            }
            @Override public int setConfig(String key, String value) { return 0; }
            @Override public byte[] queryBytes(long kind, long arg) { return null; }
            @Override public void drainServerCommands() { drains[0]++; }
            @Override public void warn(String code, String msg) {}
        };
        Mc264ServerCommands.RuntimeOps ops = new Mc264ServerCommands.RuntimeOps() {
            @Override public boolean isInitialized() { return true; }
            @Override public int setControl(String key, String value) { return nops.setControl(key, value); }
            @Override public int setConfig(String key, String value) { return 0; }
            @Override public byte[] queryBytes(long kind, long arg) { return null; }
            @Override public int reloadConfig() { return 0; }
            @Override public int snapshot(String label, long unixMs) {
                return (int) sidecar.takeSnapshotWith(null, nops, null, label, unixMs, true);
            }
            @Override public int rewind(long id) {
                return Mc264ServerCommands.rewindResultToRc(sidecar.rewindToSnapshotWith(null, nops, null, id, true));
            }
            @Override public Mc264ServerCommands.CommandReply rewindReply(long id) {
                return Mc264ServerCommands.formatRewindReply(sidecar.rewindToSnapshotWith(null, nops, null, id, true));
            }
            @Override public int startFastForward(long ticks, long maxMs, boolean exact, String reason) {
                return sidecar.startFastForwardWith(nops, ticks, maxMs, sidecar.sliceMs(), exact, reason);
            }
            @Override public int runForecast(long ticks, long maxMs, boolean exact) {
                return sidecar.runForecastWith(nops, ticks, maxMs, exact);
            }
            @Override public int cancelFastForward() {
                return sidecar.cancelFastForwardWith(nops);
            }
            @Override public long nowMillis() { return 1_700_000_000_123L; }
        };
        Mc264ServerCommands.SourceGate spOwner = new Mc264ServerCommands.SourceGate(true, true, 0, false, false, true);

        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow snapshot s1").getFirst().ok(), "sidecar snapshot ok");
        check(sidecar.snapshotCount() == 1, "sidecar registered snapshot");
        check(nativeCalls.contains(HostCoreRuntime.CTL_SIM_SNAPSHOT + "={\"label\":\"s1\",\"unix_ms\":1700000000123}"),
            "snapshot preserves label and unix_ms");
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind latest").getFirst().ok(), "sidecar rewind ok");
        check(drains[0] == 1, "sidecar rewind drained server commands");
        check(!Mc264ServerCommands.dispatch(ops, spOwner, "marrow rewind 99").getFirst().ok(), "missing snapshot rejected");

        // /marrow ff marks jobActive, blocks concurrent ff, and pumps step_ff on tickWith.
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow ff 200").getFirst().ok(), "ff starts via sidecar");
        check(sidecar.isJobActive() && !sidecar.isFlushPending(), "ff sets jobActive");
        check(!Mc264ServerCommands.dispatch(ops, spOwner, "marrow ff 100").getFirst().ok(), "concurrent ff rejected");
        check(!Mc264ServerCommands.dispatch(ops, spOwner, "marrow forecast 50").getFirst().ok(), "forecast rejected while ff active");
        sidecar.tickWith(null, nops, null, true, 1_700_000_000_200L);
        check(nativeCalls.stream().anyMatch(c -> c.startsWith(Mc264TimelineSidecar.CTL_STEP_FF + "=")),
            "tickWith pumps step_ff for /marrow ff");

        // /marrow ff cancel transitions jobActive -> flushPending and tickWith pumps flush_step.
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow ff cancel").getFirst().ok(), "ff cancel ok");
        check(!sidecar.isJobActive() && sidecar.isFlushPending(), "ff cancel sets flushPending");
        sidecar.tickWith(null, nops, null, true, 1_700_000_000_300L);
        check(!sidecar.isFlushPending() && drains[0] == 2, "tickWith drains flush_step after cancel");

        // /marrow catchup also sets jobActive and completes into flush_step.
        stepRc[0] = 0;
        flushRc[0] = 1;
        check(Mc264ServerCommands.dispatch(ops, spOwner, "marrow catchup 100").getFirst().ok(), "catchup starts via sidecar");
        check(sidecar.isJobActive(), "catchup sets jobActive");
        sidecar.tickWith(null, nops, null, true, 1_700_000_000_400L);
        check(!sidecar.isJobActive() && !sidecar.isFlushPending() && drains[0] == 3,
            "tickWith finishes catchup and flushes");
    }

    private static void testClientLocalXraySyncsRemoteSubscription() {
        Mc264XraySync sync = new Mc264XraySync();
        boolean[] enabled = { false };
        int[] radius = { 32 };
        int[] mask = { 0x0F };
        int[] clears = { 0 };
        List<com.marrow.hostcore.PackSyncCodec.XraySubscribe> sent = new ArrayList<>();
        java.util.function.ToIntBiFunction<String, String> setCfg = (k, v) -> {
            if ("marrow.xray.radius".equals(k)) {
                radius[0] = Integer.parseInt(v);
                return 0;
            }
            if ("marrow.xray".equals(k)) {
                switch (v) {
                    case "on", "1" -> enabled[0] = true;
                    case "off", "0" -> enabled[0] = false;
                    case "toggle" -> enabled[0] = !enabled[0];
                    case "all" -> { enabled[0] = true; mask[0] = 0x0F; }
                    case "item" -> { enabled[0] = true; mask[0] = 0x01; }
                    case "fluid" -> { enabled[0] = true; mask[0] = 0x02; }
                    case "energy" -> { enabled[0] = true; mask[0] = 0x04; }
                    case "chemical" -> { enabled[0] = true; mask[0] = 0x08; }
                    default -> { return -2; }
                }
                return 0;
            }
            return -2;
        };
        Runnable onChanged = () -> sync.syncRemoteSubscriptionCore(
            new Mc264XraySync.ClientState(enabled[0], radius[0], mask[0], Mc264XraySync.DEFAULT_KEY_CODE, false),
            true,
            frame -> sent.add(Mc264XraySync.decodeServerSubscribe(frame)),
            () -> clears[0]++
        );

        // Changing radius while off sends no spurious SUBSCRIBE.
        check(Mc264ClientCommands.applyLocalXrayCore("radius 24", setCfg, onChanged).ok(), "radius while off ok");
        check(sent.isEmpty() && !sync.isClientSubscribedRemote(), "radius while off sends nothing");

        // /marrow xray on, <domain>, radius 96 (clamped to 48) each push MXR1 SUBSCRIBE.
        check(Mc264ClientCommands.applyLocalXrayCore("on", setCfg, onChanged).ok(), "xray on ok");
        check(sent.getLast().enabled() && sent.getLast().radius() == 24 && sent.getLast().domainMask() == 0x0F,
            "xray on sends SUBSCRIBE(true, 24, 0x0F)");
        check(Mc264ClientCommands.applyLocalXrayCore("energy", setCfg, onChanged).ok(), "xray energy ok");
        check(sent.getLast().enabled() && sent.getLast().domainMask() == 0x04, "xray energy sends mask 0x04");
        check(Mc264ClientCommands.applyLocalXrayCore("radius 96", setCfg, onChanged).ok(), "xray radius 96 ok");
        check(sent.getLast().enabled() && sent.getLast().radius() == 48 && sent.getLast().domainMask() == 0x04,
            "xray radius 96 clamps to 48 on wire");

        // Simulate receiving a remote snapshot, then /marrow xray off unsubscribes and clears remote view.
        var snap = com.marrow.hostcore.PackSyncCodec.decodeMxr1(
            com.marrow.hostcore.PackSyncCodec.encodeXraySnapshot(1L, 0, List.of(), List.of()), false);
        check(sync.applyClientPayloadCore(snap, true, () -> 0, () -> {})
            == Mc264XraySync.ClientPayloadOutcome.APPLIED_SNAPSHOT, "snapshot applied");
        check(Mc264ClientCommands.applyLocalXrayCore("off", setCfg, onChanged).ok(), "xray off ok");
        check(!sent.getLast().enabled() && !sync.isClientSubscribedRemote() && clears[0] == 1,
            "xray off unsubscribes and clears remote view");

        // Invalid syntax and failed setConfig never trigger onConfigChanged.
        int before = sent.size();
        check(!Mc264ClientCommands.applyLocalXrayCore("radius 4", setCfg, onChanged).ok(), "radius 4 rejected");
        check(!Mc264ClientCommands.applyLocalXrayCore("bogus", setCfg, onChanged).ok(), "bogus rejected");
        check(!Mc264ClientCommands.applyLocalXrayCore("on", (k, v) -> -1, onChanged).ok(), "failed setConfig rejected");
        check(sent.size() == before, "rejected commands do not send SUBSCRIBE");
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
        mb.putInt(ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES + 8,
            McntDefs.STRIDE_BLOCK);
        mb.putInt(ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES + 8,
            ItemDef88.STRIDE);
        mb.putInt(ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * ItemDef88.MCNT_DIR_ENTRY_BYTES + 8,
            McntDefs.STRIDE_ENTITY);
        mb.putInt(ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_SOUND * ItemDef88.MCNT_DIR_ENTRY_BYTES + 8,
            McntDefs.STRIDE_SOUND);
        mb.putInt(ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_CREATIVE_TAB * ItemDef88.MCNT_DIR_ENTRY_BYTES + 8,
            McntDefs.STRIDE_CREATIVE_TAB);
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

        // parseMcnt includes TBL_EFFECT and TBL_PARTICLE for APPEND_ONLY live loads.
        Mc264RegistrySwap.SlotContent parsedFx = Mc264RegistrySwap.parseMcnt(mcnt);
        check(!parsedFx.isEmpty(), "effect+particle-only SlotContent is non-empty");
        check(parsedFx.effects().length == 1 && "grapple:dash".equals(parsedFx.effects()[0].id),
            "parseMcnt decodes TBL_EFFECT");
        check(parsedFx.particles().length == 1 && "grapple:spark".equals(parsedFx.particles()[0].id()),
            "parseMcnt decodes TBL_PARTICLE");
        check(parsedFx.allIds().equals(Set.of("grapple:dash", "grapple:spark")),
            "SlotContent.allIds includes effects and particles");

        // Compatibility checks accept slot-local defId/nameOff shifts and reject every field edit or collision.
        long dashHash = Xxh64.hash("grapple:dash");
        McntDefs.EffectDef effBase = new McntDefs.EffectDef(
            0, "grapple:dash", dashHash, 0, 12, 0x22AAFFFF, McntDefs.EFF_BENEFICIAL, false, 20, 0);
        check(Mc264RegistrySwap.checkEffectDefCompat(effBase, new McntDefs.EffectDef(
            7, "grapple:dash", dashHash, 64, 12, 0x22AAFFFF, McntDefs.EFF_BENEFICIAL, false, 20, 0)) == null,
            "effect compat ignores slot-local defId/nameOff");
        check(Mc264RegistrySwap.checkEffectDefCompat(effBase, new McntDefs.EffectDef(
            0, "grapple:other", dashHash, 0, 13, 0x22AAFFFF, McntDefs.EFF_BENEFICIAL, false, 20, 0)) != null,
            "effect compat rejects hash collision");
        check(Mc264RegistrySwap.checkEffectDefCompat(effBase, new McntDefs.EffectDef(
            0, "grapple:dash", dashHash, 0, 12, 0x22AAFFFF, McntDefs.EFF_HARMFUL, false, 20, 0)) != null,
            "effect compat rejects category change");
        check(Mc264RegistrySwap.checkEffectDefCompat(effBase, new McntDefs.EffectDef(
            0, "grapple:dash", dashHash, 0, 12, 0x33AAFFFF, McntDefs.EFF_BENEFICIAL, false, 20, 0)) != null,
            "effect compat rejects color_rgba change");
        check(Mc264RegistrySwap.checkEffectDefCompat(effBase, new McntDefs.EffectDef(
            0, "grapple:dash", dashHash, 0, 12, 0x22AAFFFF, McntDefs.EFF_BENEFICIAL, true, 20, 0)) != null,
            "effect compat rejects is_instant change");
        check(Mc264RegistrySwap.checkEffectDefCompat(effBase, new McntDefs.EffectDef(
            0, "grapple:dash", dashHash, 0, 12, 0x22AAFFFF, McntDefs.EFF_BENEFICIAL, false, 10, 0)) != null,
            "effect compat rejects tick_interval change");
        check(Mc264RegistrySwap.checkEffectDefCompat(effBase, new McntDefs.EffectDef(
            0, "grapple:dash", dashHash, 0, 12, 0x22AAFFFF, McntDefs.EFF_BENEFICIAL, false, 20,
            McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)) != null,
            "effect compat rejects flags change");

        long sparkHash = Xxh64.hash("grapple:spark");
        McntDefs.ParticleDef prtBase = new McntDefs.ParticleDef(
            0, "grapple:spark", sparkHash, 0xFFCC00FF, 0.2f, -0.05f, 25, 0, McntDefs.PART_FLAG_FULLBRIGHT);
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            4, "grapple:spark", sparkHash, 0xFFCC00FF, 0.2f, -0.05f, 25, 0, McntDefs.PART_FLAG_FULLBRIGHT)) == null,
            "particle compat ignores slot-local defId");
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            0, "grapple:other", sparkHash, 0xFFCC00FF, 0.2f, -0.05f, 25, 0, McntDefs.PART_FLAG_FULLBRIGHT)) != null,
            "particle compat rejects hash collision");
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            0, "grapple:spark", sparkHash, 0xFFCC00FF, 0.2f, -0.05f, 25, 0, McntDefs.PART_FLAG_BLOCK_STATE)) != null,
            "particle compat rejects flags change");
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            0, "grapple:spark", sparkHash, 0x00CC00FF, 0.2f, -0.05f, 25, 0, McntDefs.PART_FLAG_FULLBRIGHT)) != null,
            "particle compat rejects color_rgba change");
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            0, "grapple:spark", sparkHash, 0xFFCC00FF, 0.5f, -0.05f, 25, 0, McntDefs.PART_FLAG_FULLBRIGHT)) != null,
            "particle compat rejects size change");
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            0, "grapple:spark", sparkHash, 0xFFCC00FF, 0.2f, 0.05f, 25, 0, McntDefs.PART_FLAG_FULLBRIGHT)) != null,
            "particle compat rejects gravity change");
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            0, "grapple:spark", sparkHash, 0xFFCC00FF, 0.2f, -0.05f, 40, 0, McntDefs.PART_FLAG_FULLBRIGHT)) != null,
            "particle compat rejects lifetime_ticks change");
        check(Mc264RegistrySwap.checkParticleDefCompat(prtBase, new McntDefs.ParticleDef(
            0, "grapple:spark", sparkHash, 0xFFCC00FF, 0.2f, -0.05f, 25, 3, McntDefs.PART_FLAG_FULLBRIGHT)) != null,
            "particle compat rejects tex_id change");

        // Newly appended effects and particles trigger a client resource reload.
        check(!Mc264PackLoadHost.needsClientReloadForAppend(null), "needsClientReloadForAppend null=false");
        check(!Mc264PackLoadHost.needsClientReloadForAppend(new Mc264RegistrySwap.AppendResult(
            true, false, "", 0, 0, 0, 0, 0, 0, 1, 0, List.of(), List.of(), List.of(), 1L, 0L)),
            "needsClientReloadForAppend tab-only=false");
        check(Mc264PackLoadHost.needsClientReloadForAppend(new Mc264RegistrySwap.AppendResult(
            true, false, "", 0, 0, 0, 1, 0, 0, 0, 0, List.of(), List.of(), List.of(), 1L, 1L)),
            "needsClientReloadForAppend effect=true");
        check(Mc264PackLoadHost.needsClientReloadForAppend(new Mc264RegistrySwap.AppendResult(
            true, false, "", 0, 0, 0, 0, 0, 1, 0, 0, List.of(), List.of(), List.of(), 1L, 1L)),
            "needsClientReloadForAppend particle=true");

        // Slot-10 MTAG v1 payloads are not MCNT; corrupt MTAG and unknown magic fail closed.
        byte[] emptyMtag = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 0x4741544D).putInt(4, 1).array();
        byte[] oneTagMtag = ByteBuffer.allocate(48 + 16 + 8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 0x4741544D).putInt(4, 1).putInt(8, 1).putInt(12, 1)
            .putInt(20, 1).putInt(24, 1).putInt(28, 1).putInt(32, 1).putInt(36, 1)
            .putLong(48, 0x1234L).putInt(56, 0).putInt(60, 1).putLong(64, 0x5678L).array();
        byte[] badMtag = java.util.Arrays.copyOf(emptyMtag, 48);
        badMtag[4] = 2;
        byte[] truncMtag = java.util.Arrays.copyOf(emptyMtag, 47);
        check(!Mc264PackLoadHost.hasMcntPayload(null), "hasMcntPayload null=false");
        check(!Mc264PackLoadHost.hasMcntPayload(new byte[0]), "hasMcntPayload empty=false");
        check(!Mc264PackLoadHost.hasMcntPayload(emptyMtag), "hasMcntPayload empty MTAG=false");
        check(!Mc264PackLoadHost.hasMcntPayload(oneTagMtag), "hasMcntPayload non-empty MTAG=false");
        check(Mc264PackLoadHost.hasMcntPayload(mcnt), "hasMcntPayload MCNT=true");
        check(Mc264PackLoadHost.hasMcntPayload(badMtag), "hasMcntPayload corrupt MTAG=true");
        check(Mc264PackLoadHost.hasMcntPayload(truncMtag), "hasMcntPayload truncated MTAG=true");
        check(Mc264PackLoadHost.hasMcntPayload(new byte[] { 'X', 'Y', 'Z', 'W' }),
            "hasMcntPayload unknown magic=true");
        check(Mc264RegistrySwap.parseMcnt(emptyMtag).isEmpty(), "empty MTAG parses as empty SlotContent");
        check(Mc264RegistrySwap.parseMcnt(oneTagMtag).isEmpty(), "non-empty MTAG parses as empty SlotContent");

        // #684: evaluateDevDataReloadGate fail-closed matrix.
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, true, true, true, true, true, false, false, true, false) == null,
            "i684 gate allows unpublished local SP with -Dmarrow.dev=true");
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, true, true, true, true, true, true, false, false, true, false).contains("dedicated server"),
            "i684 gate blocks dedicated runtime");
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, true, true, true, true, true, true, false, true, false).contains("dedicated server"),
            "i684 gate blocks dedicated server");
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            false, false, true, true, true, true, true, false, false, true, false).contains("-Dmarrow.dev=true"),
            "i684 gate blocks missing -Dmarrow.dev=true");
        check("Minecraft client is not ready yet".equals(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, false, false, false, false, false, false, false, false, false)),
            "i684 gate reports client not ready");
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, true, false, false, false, false, false, false, false, false).contains("open unpublished"),
            "i684 gate blocks title screen");
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, true, true, false, false, false, false, false, false, false).contains("remote server"),
            "i684 gate blocks remote server");
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, true, true, true, true, true, false, true, true, false).contains("LAN-published"),
            "i684 gate blocks LAN-published world");
        check(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, true, true, true, true, true, false, false, false, false).contains("running unpublished"),
            "i684 gate blocks stopped server");
        check("server data reloader is not ready".equals(Mc264PackLoadHost.evaluateDevDataReloadGate(
            true, false, true, true, true, true, true, false, false, true, true)),
            "i684 gate reports busy reloader");
    }

    private static void testCommandTreeCodecAndBrigadier() {
        ByteBuffer bb = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(com.marrow.hostcore.CommandTreeCodec.FOURCC_MCMD);
        bb.putShort((short) 1).putShort((short) 0).putInt(2);
        bb.put((byte) 1).put((byte) 0).putShort((short) 1).putInt(4);
        putMcmdStr(bb, "theoneprobe");
        putMcmdStr(bb, "theoneprobe");
        bb.putInt(-1).put((byte) 0).put((byte) 0).put((byte) 1).put((byte) 0);
        putMcmdStr(bb, "top"); bb.putShort((short) 0);
        bb.putInt(0).put((byte) 0).put((byte) 0).put((byte) 1).put((byte) 0);
        putMcmdStr(bb, "ping"); bb.putShort((short) 0);
        bb.putInt(0).put((byte) 0).put((byte) 2).put((byte) 0).put((byte) 0);
        putMcmdStr(bb, "count"); bb.putShort((short) 0);
        bb.putInt(2).put((byte) 2).put((byte) 0).put((byte) 7).put((byte) 0);
        putMcmdStr(bb, "n"); bb.putLong(1L).putLong(64L); bb.putShort((short) 0);
        bb.put((byte) 0).put((byte) 0).putShort((short) 0).putInt(2);
        putMcmdStr(bb, "betterf3");
        bb.putInt(-1).put((byte) 0).put((byte) 0).put((byte) 1).put((byte) 0);
        putMcmdStr(bb, "bf3"); bb.putShort((short) 0);
        bb.putInt(0).put((byte) 0).put((byte) 0).put((byte) 1).put((byte) 0);
        putMcmdStr(bb, "config"); bb.putShort((short) 0);

        byte[] raw = java.util.Arrays.copyOf(bb.array(), bb.position());
        List<com.marrow.hostcore.CommandTreeCodec.CommandDef> defs = com.marrow.hostcore.CommandTreeCodec.decode(raw);
        check(defs.size() == 2, "mcmd: decoded 2 commands");
        check("top".equals(defs.get(0).rootName()) && defs.get(0).aliases().size() == 1, "mcmd: server root + alias");
        check(defs.get(0).nodes().get(3).hasMin() && defs.get(0).nodes().get(3).maxLong() == 64L, "mcmd: int bounds");
        check("bf3".equals(defs.get(1).rootName()) && defs.get(1).side() == 0, "mcmd: client root");
        check("top".equals(com.marrow.hostcore.CommandTreeCodec.extractRoot("/top ping")), "mcmd: extractRoot slash");
        check("cp".equals(com.marrow.hostcore.CommandTreeCodec.extractRoot("cp mode compact")), "mcmd: extractRoot bare");

        byte[] bad = raw.clone();
        bad[0] = 0;
        boolean threw = false;
        try { com.marrow.hostcore.CommandTreeCodec.decode(bad); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "mcmd: bad magic rejected");
        threw = false;
        try { com.marrow.hostcore.CommandTreeCodec.decode(java.util.Arrays.copyOf(raw, raw.length + 1)); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "mcmd: trailing byte rejected");
        check(com.marrow.hostcore.CommandTreeCodec.isReservedRoot("mod"), "mcmd: mod reserved");
        check(com.marrow.hostcore.CommandTreeCodec.isReservedRoot("marrow"), "mcmd: marrow reserved");
        check(!com.marrow.hostcore.CommandTreeCodec.isValidToken("bad name"), "mcmd: space rejected");
        check(!com.marrow.hostcore.CommandTreeCodec.isValidToken("/slash"), "mcmd: slash rejected");

        // MCMD v1 suggest source byte (0..=4 on Arg, rejected on Literal or >4).
        ByteBuffer sb = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        sb.putInt(com.marrow.hostcore.CommandTreeCodec.FOURCC_MCMD);
        sb.putShort((short) 1).putShort((short) 0).putInt(1);
        sb.put((byte) 1).put((byte) 0).putShort((short) 0).putInt(5);
        putMcmdStr(sb, "sg");
        int rootSugOff = sb.position() + 7;
        sb.putInt(-1).put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0);
        putMcmdStr(sb, "pick"); sb.putShort((short) 0);
        int arg1SugOff = sb.position() + 7;
        sb.putInt(0).put((byte) 9).put((byte) 0).put((byte) 1).put((byte) 1);
        putMcmdStr(sb, "item"); sb.putShort((short) 0);
        sb.putInt(0).put((byte) 9).put((byte) 0).put((byte) 1).put((byte) 2);
        putMcmdStr(sb, "ent"); sb.putShort((short) 0);
        sb.putInt(0).put((byte) 6).put((byte) 0).put((byte) 1).put((byte) 3);
        putMcmdStr(sb, "who"); sb.putShort((short) 0);
        sb.putInt(0).put((byte) 9).put((byte) 0).put((byte) 1).put((byte) 4);
        putMcmdStr(sb, "blk"); sb.putShort((short) 1); putMcmdStr(sb, "minecraft:air");
        byte[] sraw = java.util.Arrays.copyOf(sb.array(), sb.position());
        List<com.marrow.hostcore.CommandTreeCodec.CommandDef> sdefs = com.marrow.hostcore.CommandTreeCodec.decode(sraw);
        check(sdefs.get(0).nodes().get(0).suggest() == com.marrow.hostcore.CommandTreeCodec.SUGGEST_NONE, "mcmd: root suggest none");
        check(sdefs.get(0).nodes().get(1).suggest() == com.marrow.hostcore.CommandTreeCodec.SUGGEST_ITEMS, "mcmd: suggest items");
        check(sdefs.get(0).nodes().get(2).suggest() == com.marrow.hostcore.CommandTreeCodec.SUGGEST_ENTITIES, "mcmd: suggest entities");
        check(sdefs.get(0).nodes().get(3).suggest() == com.marrow.hostcore.CommandTreeCodec.SUGGEST_PLAYERS, "mcmd: suggest players");
        check(sdefs.get(0).nodes().get(4).suggest() == com.marrow.hostcore.CommandTreeCodec.SUGGEST_BLOCKS, "mcmd: suggest blocks");
        byte[] badLit = sraw.clone();
        badLit[rootSugOff] = 1;
        threw = false;
        try { com.marrow.hostcore.CommandTreeCodec.decode(badLit); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "mcmd: suggest on literal rejected");
        byte[] badTag = sraw.clone();
        badTag[arg1SugOff] = 5;
        threw = false;
        try { com.marrow.hostcore.CommandTreeCodec.decode(badTag); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "mcmd: unknown suggest tag rejected");

        // Dynamic suggestion provider attachment policy preserves vanilla client-side completions
        // for Bool/BlockPos/Vec3/Player/Entity unless static suggestions or suggest: is declared.
        check(com.marrow.hostcore.CommandTreeCodec.supportsDynamicSuggestions(com.marrow.hostcore.CommandTreeCodec.KIND_WORD), "mcmd: word dynamic");
        check(com.marrow.hostcore.CommandTreeCodec.supportsDynamicSuggestions(com.marrow.hostcore.CommandTreeCodec.KIND_IDENT), "mcmd: ident dynamic");
        check(!com.marrow.hostcore.CommandTreeCodec.supportsDynamicSuggestions(com.marrow.hostcore.CommandTreeCodec.KIND_BLOCK_POS), "mcmd: blockpos keeps vanilla");
        check(!com.marrow.hostcore.CommandTreeCodec.supportsDynamicSuggestions(com.marrow.hostcore.CommandTreeCodec.KIND_PLAYER), "mcmd: player keeps vanilla");
        check(!com.marrow.hostcore.CommandTreeCodec.supportsDynamicSuggestions(com.marrow.hostcore.CommandTreeCodec.KIND_BOOL), "mcmd: bool keeps vanilla");
        var plainPos = new com.marrow.hostcore.CommandTreeCodec.NodeDef(
            0, "pos", com.marrow.hostcore.CommandTreeCodec.KIND_BLOCK_POS, 0, true, false, false, 0L, 0L, 0.0, 0.0, List.of());
        var sugPos = new com.marrow.hostcore.CommandTreeCodec.NodeDef(
            0, "pos", com.marrow.hostcore.CommandTreeCodec.KIND_BLOCK_POS, 0, true, false, false, 0L, 0L, 0.0, 0.0, List.of("0 64 0"));
        check(!Mc264Brigadier.shouldAttachSuggestionProvider(plainPos), "mcmd: plain blockpos unattached");
        check(Mc264Brigadier.shouldAttachSuggestionProvider(sugPos), "mcmd: static-sug blockpos attached");
    }

    private static void testDynamicCommandSuggestionsWiring() throws Exception {
        ClassLoader cl = Mc264CommandsTest.class.getClassLoader();
        ClassModel cm = ClassFile.of().parse(readClassBytes(cl, "com/marrow/mc264/Mc264Adapter.class"));
        boolean sawPred = false;
        boolean sawHandle = false;
        boolean sawClearAllUninstall = false;
        boolean sawClearSrvLoad = false;
        boolean sawClearSrvBeforeStop = false;
        boolean sawClearSrvStop = false;
        boolean sawClearPlayerLeave = false;
        boolean sawMigrateRespawn = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) continue;
            String mname = mm.methodName().stringValue();
            for (CodeElement ce : mm.code().get()) {
                if (!(ce instanceof InvokeInstruction inv)) continue;
                if (!inv.owner().asInternalName().equals("com/marrow/hostcore/CommandSuggestions")) continue;
                String name = inv.name().stringValue();
                if (name.equals("isSuggestSyncOp")) sawPred = true;
                if (name.equals("handleSyncCall")) sawHandle = true;
                if (name.equals("clearAll") && mname.equals("uninstall")) sawClearAllUninstall = true;
                if (name.equals("clearSide") && mname.equals("onBeforeServerLoadLevel")) sawClearSrvLoad = true;
                if (name.equals("clearSide") && mname.equals("onBeforeServerStop")) sawClearSrvBeforeStop = true;
                if (name.equals("clearSide") && mname.equals("onServerStop")) sawClearSrvStop = true;
                if (name.equals("clearPlayer") && mname.equals("onPlayerLeave")) sawClearPlayerLeave = true;
                if (name.equals("migratePlayer") && mname.equals("onPlayerRespawn")) sawMigrateRespawn = true;
            }
        }
        check(sawPred && sawHandle, "i1074: Mc264Adapter routes CommandSuggestions sync ops");
        check(sawClearAllUninstall, "i1074: uninstall clears all CommandSuggestions");
        check(sawClearSrvLoad && sawClearSrvBeforeStop && sawClearSrvStop,
            "i1074: server load/stop clears server CommandSuggestions");
        check(sawClearPlayerLeave, "i1074: onPlayerLeave clears per-player CommandSuggestions");
        check(sawMigrateRespawn, "i1074: onPlayerRespawn migrates per-player CommandSuggestions");

        // Verify Mc264Brigadier.suggestForNodeWithPlayer answers from cache with zero mod calls,
        // supports exact-path + per-player precedence, and falls back to static + .Players source.
        var store = new com.marrow.hostcore.CommandSuggestions();
        store.set(1, com.marrow.hostcore.CommandTreeCodec.SIDE_SERVER, "homes", "home", "name", 0, "spawn\nhub");
        store.set(1, com.marrow.hostcore.CommandTreeCodec.SIDE_SERVER, "homes", "home", "name", 7, "base\nbarn");
        var sP7 = Mc264Brigadier.suggestForNodeWithPlayer(
            store, com.marrow.hostcore.CommandTreeCodec.SIDE_SERVER, "homes", "home", "home", "name",
            List.of("static"), com.marrow.hostcore.CommandTreeCodec.SUGGEST_NONE, 7, null, null,
            new com.mojang.brigadier.suggestion.SuggestionsBuilder("home ba", 5)).join();
        check(sP7.getList().stream().map(com.mojang.brigadier.suggestion.Suggestion::getText).toList()
            .equals(List.of("barn", "base")), "i1074: per-player dynamic filtered");
        var sP9 = Mc264Brigadier.suggestForNodeWithPlayer(
            store, com.marrow.hostcore.CommandTreeCodec.SIDE_SERVER, "homes", "home", "home", "name",
            List.of("static"), com.marrow.hostcore.CommandTreeCodec.SUGGEST_NONE, 9, null, null,
            new com.mojang.brigadier.suggestion.SuggestionsBuilder("home ", 5)).join();
        check(sP9.getList().stream().map(com.mojang.brigadier.suggestion.Suggestion::getText).toList()
            .equals(List.of("hub", "spawn")), "i1074: shared dynamic fallback");
        SuggestionContext fakeCtx = (SuggestionContext) java.lang.reflect.Proxy.newProxyInstance(
            cl, new Class<?>[] { SuggestionContext.class },
            (proxy, method, args) -> "onlinePlayerNames".equals(method.getName())
                ? List.of("Alice", "Bob")
                : null);
        var sPlayers = Mc264Brigadier.suggestForNodeWithPlayer(
            store, com.marrow.hostcore.CommandTreeCodec.SIDE_SERVER, "other", "msg", "msg", "who",
            List.of("all"), com.marrow.hostcore.CommandTreeCodec.SUGGEST_PLAYERS, 0, null, fakeCtx,
            new com.mojang.brigadier.suggestion.SuggestionsBuilder("msg a", 4)).join();
        check(sPlayers.getList().stream().map(com.mojang.brigadier.suggestion.Suggestion::getText).toList()
            .equals(List.of("Alice", "all")), "i1074: static + .Players combined");

        // Verify Mc264Brigadier has zero net.minecraft.client.* references in bytecode.
        ClassModel bcm = ClassFile.of().parse(readClassBytes(cl, "com/marrow/mc264/Mc264Brigadier.class"));
        for (var entry : bcm.constantPool()) {
            if (entry instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                check(!ce.asInternalName().startsWith("net/minecraft/client/"),
                    "i1074: Mc264Brigadier must not reference client class " + ce.asInternalName());
            }
        }
    }

    private static void testTrackedCommandResultsWiring() throws Exception {
        ClassLoader cl = Mc264CommandsTest.class.getClassLoader();
        ClassModel cm = ClassFile.of().parse(readClassBytes(cl, "com/marrow/mc264/Mc264Adapter.class"));
        boolean sawSyncPred = false;
        boolean sawHandleSync = false;
        boolean sawValidBytes = false;
        boolean sawStart = false;
        boolean sawReport = false;
        boolean sawReject = false;
        boolean sawSeal = false;
        boolean sawResetOpen = false;
        boolean sawOpen = false;
        boolean sawCloseClearStop = false;
        boolean sawCloseClearBeforeStop = false;
        boolean sawCloseClearUninstall = false;
        boolean sawPerformCmd = false;
        boolean sawUnpack = false;
        boolean sawRunTracked = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mname = mm.methodName().stringValue();
            if (mname.equals("runTrackedCommand")) {
                sawRunTracked = true;
            }
            for (CodeElement ce : mm.code().get()) {
                if (!(ce instanceof InvokeInstruction inv)) {
                    continue;
                }
                String owner = inv.owner().asInternalName();
                String name = inv.name().stringValue();
                if (owner.equals("com/marrow/hostcore/CommandResults")) {
                    if (name.equals("isCommandSyncOp")) sawSyncPred = true;
                    if (name.equals("handleSyncCall")) sawHandleSync = true;
                    if (name.equals("isValidTrackedCommandBytes") && mname.equals("onServerCommand")) sawValidBytes = true;
                    if (name.equals("start") && mname.equals("onServerCommand")) sawStart = true;
                    if (name.equals("report")) sawReport = true;
                    if (name.equals("reject")) sawReject = true;
                    if (name.equals("sealFinished") && mname.equals("onServerTick")) sawSeal = true;
                    if (name.equals("resetAndOpen") && mname.equals("onBeforeServerLoadLevel")) sawResetOpen = true;
                    if (name.equals("open") && mname.equals("onServerLoadLevel")) sawOpen = true;
                    if (name.equals("closeAndClear") && mname.equals("onServerStop")) sawCloseClearStop = true;
                    if (name.equals("closeAndClear") && mname.equals("onBeforeServerStop")) sawCloseClearBeforeStop = true;
                    if (name.equals("closeAndClear") && mname.equals("uninstall")) sawCloseClearUninstall = true;
                } else if (mname.equals("runTrackedCommand")) {
                    if (owner.equals("net/minecraft/commands/Commands") && name.equals("performCommand")) {
                        sawPerformCmd = true;
                    } else if (owner.equals("net/minecraft/commands/ParseBox$Result") && name.equals("unpack")) {
                        sawUnpack = true;
                    }
                }
            }
        }
        check(sawSyncPred && sawHandleSync, "i1020: Mc264Adapter routes CommandResults sync ops");
        check(sawValidBytes && sawStart && sawReport && sawReject, "i1020: onServerCommand validates/tracks CMD_EXEC");
        check(sawSeal, "i1020: onServerTick calls CommandResults.sealFinished");
        check(sawResetOpen && sawOpen, "i1020: world load resets and opens CommandResults");
        check(sawCloseClearBeforeStop && sawCloseClearStop && sawCloseClearUninstall,
            "i1020: server stop and uninstall call CommandResults.closeAndClear");
        check(sawRunTracked && sawPerformCmd && sawUnpack,
            "i1020: runTrackedCommand uses Commands.performCommand and ParseBox$Result.unpack");
    }

    private static void putMcmdStr(ByteBuffer bb, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        bb.putShort((short) b.length).put(b);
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