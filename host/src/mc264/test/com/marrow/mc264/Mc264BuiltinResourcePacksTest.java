package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.AbstractPackMetadataResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackMetadataResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.validation.DirectoryValidator;

/**
 * Unit tests for built-in mod resource packs ({@code marrow_packs/<mod_id>/<pack_id>/...}):
 * {@link MarrowPackResources#applyBuiltinPackDefaults}, {@code seen-resourcepacks.txt} persistence,
 * {@link PackRepository#openAllSelected()} ordering, {@code only_loaded_namespaces}, and
 * {@code pack.mcmeta}/{@code pack.png} root resource exposure on Minecraft {@code 26.4.1}.
 */
public final class Mc264BuiltinResourcePacksTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static final String EA_ID = "eatinganimation:supporteatinganimation";
    private static final String CS_ID = "clientsort:clientsort-dark-mode";
    private static final String REQ_ID = "alpha:required";
    private static int checks;

    private Mc264BuiltinResourcePacksTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        testApplyBuiltinPackDefaultsAndSeenFile();

        ClassLoader cl = Mc264BuiltinResourcePacksTest.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                hasRuntime = false;
                break;
            }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testPackRepositoryOrderingAndResourceManager();
            testOptionalDataPacksServerRepository();
            System.out.println("[Mc264BuiltinResourcePacksTest] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264BuiltinResourcePacksTest] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static VirtualPackV2 buildSamplePack(boolean includeFarmersDelight, boolean includeRequired) {
        List<Map.Entry<String, byte[]>> entries = new ArrayList<>();
        entries.add(e("assets/eatinganimationid/textures/item/apple_0.png", "BASE"));
        if (includeFarmersDelight) {
            entries.add(e("assets/farmersdelight/items/hamburger.json", "{\"source\":\"fd_base\"}"));
        }
        entries.add(e("marrow_packs/eatinganimation/supporteatinganimation/pack.mcmeta",
            "{\"pack\":{\"min_format\":104,\"max_format\":104,\"description\":\"Mod support\"},"
                + "\"marrow\":{\"title\":\"Eating Animation: Mod Support\",\"activation\":\"default_enabled\",\"only_loaded_namespaces\":true}}"));
        entries.add(e("marrow_packs/eatinganimation/supporteatinganimation/pack.png", "PNG_ICON"));
        entries.add(e("marrow_packs/eatinganimation/supporteatinganimation/assets/farmersdelight/items/hamburger.json",
            "{\"source\":\"ea_override\"}"));
        entries.add(e("marrow_packs/eatinganimation/supporteatinganimation/assets/adorn/items/mug.json",
            "{\"source\":\"ea_adorn\"}"));
        entries.add(e("marrow_packs/clientsort/clientsort-dark-mode/pack.mcmeta",
            "{\"pack\":{\"min_format\":84,\"max_format\":999,\"description\":\"Dark buttons\"}}"));
        entries.add(e("marrow_packs/clientsort/clientsort-dark-mode/assets/clientsort/textures/gui/sprites/widget/sort.png",
            "DARK_SORT"));
        if (includeRequired) {
            entries.add(e("marrow_packs/alpha/required/pack.mcmeta",
                "{\"pack\":{\"min_format\":104,\"max_format\":104,\"description\":\"Always on\"},"
                    + "\"marrow\":{\"title\":\"Alpha Required\",\"activation\":\"always_enabled\"}}"));
        }
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        mountEntries(vp, 0, entries);
        return vp;
    }

    private static void testApplyBuiltinPackDefaultsAndSeenFile() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-bp-seen-");
        try {
            Path seen = tmp.resolve(".marrow").resolve(MarrowPackResources.SEEN_RESOURCE_PACKS_FILE);
            VirtualPackV2 vp = buildSamplePack(false, false);
            List<VirtualPackV2.BuiltinPack> builtins = vp.getBuiltinPacks();

            // 1. Optional-only pack does not alter selection or create seen file.
            List<String> optOnly = new ArrayList<>();
            boolean cOpt = MarrowPackResources.applyBuiltinPackDefaults(
                optOnly, List.of(vp.getBuiltinPack(CS_ID)), id -> true, seen);
            check(!cOpt && optOnly.isEmpty() && !Files.exists(seen), "optional-only leaves options and seen untouched");

            // 2. Incompatible default_enabled pack is skipped and NOT marked seen.
            List<String> incomp = new ArrayList<>();
            boolean cIncomp = MarrowPackResources.applyBuiltinPackDefaults(
                incomp, builtins, id -> !EA_ID.equals(id), seen);
            check(!cIncomp && incomp.isEmpty() && !Files.exists(seen), "incompatible pack not added or marked seen");

            // 3. First launch with existing user pack: vanilla < marrow:virtual < ea < file/user.zip.
            List<String> sel = new ArrayList<>(List.of("vanilla", "file/user.zip"));
            boolean c1 = MarrowPackResources.applyBuiltinPackDefaults(sel, builtins, id -> true, seen);
            check(c1, "first launch modifies selection");
            check(sel.equals(List.of("vanilla", MarrowPackResources.PACK_ID, EA_ID, "file/user.zip")),
                "first launch order: " + sel);
            check(Files.isRegularFile(seen), "seen file created");
            check(Files.readString(seen, StandardCharsets.UTF_8).contains(EA_ID), "seen file records EA_ID");

            // 4. Second launch unchanged: no-op.
            boolean c2 = MarrowPackResources.applyBuiltinPackDefaults(sel, builtins, id -> true, seen);
            check(!c2 && sel.equals(List.of("vanilla", MarrowPackResources.PACK_ID, EA_ID, "file/user.zip")),
                "second launch is idempotent");

            // 5. Player disables EA_ID and restarts: stays disabled.
            List<String> disabled = new ArrayList<>(List.of("vanilla", MarrowPackResources.PACK_ID, "file/user.zip"));
            boolean c3 = MarrowPackResources.applyBuiltinPackDefaults(disabled, builtins, id -> true, seen);
            check(!c3 && disabled.equals(List.of("vanilla", MarrowPackResources.PACK_ID, "file/user.zip")),
                "disabled default_enabled pack stays disabled across restart: " + disabled);

            // 6. Existing selection has EA_ID without marrow:virtual -> marrow:virtual placed BEFORE EA_ID.
            List<String> missingVirtual = new ArrayList<>(List.of(EA_ID));
            boolean c4 = MarrowPackResources.applyBuiltinPackDefaults(missingVirtual, builtins, id -> true, seen);
            check(c4 && missingVirtual.equals(List.of(MarrowPackResources.PACK_ID, EA_ID)),
                "marrow:virtual inserted before already-selected built-in pack: " + missingVirtual);

            // 7. always_enabled pack alphabetically before marrow:virtual is still seeded after marrow:virtual.
            VirtualPackV2 vpReq = buildSamplePack(false, true);
            Path seen2 = tmp.resolve(".marrow2").resolve(MarrowPackResources.SEEN_RESOURCE_PACKS_FILE);
            List<String> fresh = new ArrayList<>();
            boolean c5 = MarrowPackResources.applyBuiltinPackDefaults(fresh, vpReq.getBuiltinPacks(), id -> true, seen2);
            check(c5 && fresh.equals(List.of(MarrowPackResources.PACK_ID, REQ_ID, EA_ID)),
                "always_enabled + default_enabled seeded after marrow:virtual: " + fresh);
        } finally {
            deleteTree(tmp);
        }
    }

    private static void testPackRepositoryOrderingAndResourceManager() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-bp-repo-");
        try {
            // 1. SERVER_DATA repositorySource emits ONLY marrow:virtual.
            VirtualPackV2 vpSolo = buildSamplePack(false, true);
            List<String> serverIds = new ArrayList<>();
            MarrowPackResources.repositorySource(vpSolo, PackType.SERVER_DATA).loadPacks(p -> serverIds.add(p.getId()));
            check(serverIds.equals(List.of(MarrowPackResources.PACK_ID)), "SERVER_DATA excludes built-in packs: " + serverIds);

            // 2. CLIENT_RESOURCES emits marrow:virtual first, then (modId, packId) sorted built-in packs.
            List<String> clientIds = new ArrayList<>();
            MarrowPackResources.repositorySource(vpSolo, PackType.CLIENT_RESOURCES).loadPacks(p -> clientIds.add(p.getId()));
            check(clientIds.equals(List.of(MarrowPackResources.PACK_ID, REQ_ID, CS_ID, EA_ID)),
                "CLIENT_RESOURCES emission order: " + clientIds);

            // 3. PackRepository.openAllSelected() order: vanilla < marrow:virtual < alpha:required < ea < file/user.zip.
            VirtualPackV2 vpBoth = buildSamplePack(true, true);
            RepositorySource vanillaSrc = stubPackSource("vanilla", true, Pack.Position.BOTTOM, Map.of());
            RepositorySource userSrc = stubPackSource("file/user.zip", false, Pack.Position.TOP,
                Map.of("farmersdelight:items/user_only.json", "{\"source\":\"user\"}"));
            PackRepository repo = new PackRepository(
                vanillaSrc,
                userSrc,
                MarrowPackResources.repositorySource(vpBoth, PackType.CLIENT_RESOURCES)
            );
            repo.reload();

            Pack eaPack = repo.getPack(EA_ID);
            check(eaPack != null && !eaPack.isRequired() && !eaPack.isFixedPosition(), "ea pack toggleable and movable");
            check("Eating Animation: Mod Support".equals(eaPack.getTitle().getString()), "ea pack title");
            check(eaPack.getPackSource().shouldAddAutomatically(), "ea pack shouldAddAutomatically=true");
            try (PackMetadataResources meta = eaPack.openMetadata()) {
                IoSupplier<InputStream> icon = meta.getRootResource("pack.png");
                check(icon != null, "ea pack.png exposed");
                try (InputStream in = icon.get()) {
                    check(Arrays.equals("PNG_ICON".getBytes(StandardCharsets.UTF_8), in.readAllBytes()), "ea pack.png bytes");
                }
                check(meta.getRootResource("pack.mcmeta") != null, "ea pack.mcmeta exposed");
            }
            Pack csPack = repo.getPack(CS_ID);
            check(csPack != null && !csPack.isRequired() && !csPack.getPackSource().shouldAddAutomatically(),
                "cs pack optional and shouldAddAutomatically=false");
            Pack reqPack = repo.getPack(REQ_ID);
            check(reqPack != null && reqPack.isRequired(), "alpha:required isRequired=true");

            Path seen = tmp.resolve(".marrow").resolve(MarrowPackResources.SEEN_RESOURCE_PACKS_FILE);
            List<String> opts = new ArrayList<>(List.of("file/user.zip"));
            MarrowPackResources.applyBuiltinPackDefaults(
                opts,
                vpBoth.getBuiltinPacks(),
                id -> {
                    Pack p = repo.getPack(id);
                    return p != null && p.getCompatibility().isCompatible();
                },
                seen
            );
            repo.setSelected(opts);
            List<PackResources> opened = repo.openAllSelected();
            List<String> openIds = new ArrayList<>();
            for (PackResources pr : opened) {
                openIds.add(pr.packId());
            }
            check(openIds.equals(List.of("vanilla", MarrowPackResources.PACK_ID, REQ_ID, EA_ID, "file/user.zip")),
                "openAllSelected order: " + openIds);

            // 4. BuiltinPackResources is distinct from MarrowPackResources (so MSPR_FLAG_PACK_OVERRIDE triggers),
            //    overrides farmersdelight:items/hamburger.json, and hides unloaded adorn:items/mug.json.
            try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, opened)) {
                Optional<Resource> burger = rm.getResource(Identifier.fromNamespaceAndPath("farmersdelight", "items/hamburger.json"));
                check(burger.isPresent(), "hamburger present");
                check(!(burger.get().source() instanceof MarrowPackResources),
                    "built-in pack source is distinct from MarrowPackResources for MSPR override");
                try (InputStream in = burger.get().open()) {
                    String txt = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    check("{\"source\":\"ea_override\"}".equals(txt), "ea overrides fd base: " + txt);
                }
                check(rm.getResource(Identifier.fromNamespaceAndPath("adorn", "items/mug.json")).isEmpty(),
                    "unloaded adorn hidden by only_loaded_namespaces");
                check(rm.getResource(Identifier.fromNamespaceAndPath("clientsort", "textures/gui/sprites/widget/sort.png")).isEmpty(),
                    "optional clientsort-dark-mode not active until selected");
            }

            // 5. User pack overrides built-in pack when both define the same file; disabling EA reverts to fd_base.
            repo.removePack(EA_ID);
            try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, repo.openAllSelected())) {
                Optional<Resource> burger = rm.getResource(Identifier.fromNamespaceAndPath("farmersdelight", "items/hamburger.json"));
                check(burger.isPresent(), "hamburger still present when ea disabled");
                try (InputStream in = burger.get().open()) {
                    String txt = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    check("{\"source\":\"fd_base\"}".equals(txt), "disabling ea reverts to fd_base: " + txt);
                }
            }
        } finally {
            deleteTree(tmp);
        }
    }

    private static void testOptionalDataPacksServerRepository() throws Exception {
        String baseRec = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:book\"],\"result\":{\"id\":\"minecraft:paper\"}}";
        String hardRec = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:diamond\"],\"result\":{\"id\":\"minecraft:paper\"}}";
        String hardOnly = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:emerald\"],\"result\":{\"id\":\"minecraft:stick\"}}";
        String alphaRec = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:gold_ingot\"],\"result\":{\"id\":\"minecraft:stick\"}}";
        List<Map.Entry<String, byte[]>> entries = new ArrayList<>();
        entries.add(e("data/xpstorage/recipe/book.json", baseRec));
        entries.add(e("marrow_datapacks/xpstorage/hard/pack.mcmeta",
            "{\"pack\":{\"min_format\":129,\"max_format\":129,\"description\":\"Hard recipes\"},"
                + "\"marrow\":{\"title\":\"XP Storage: Hard\"}}"));
        entries.add(e("marrow_datapacks/xpstorage/hard/pack.png", "DP_ICON"));
        entries.add(e("marrow_datapacks/xpstorage/hard/data/xpstorage/recipe/book.json", hardRec));
        entries.add(e("marrow_datapacks/xpstorage/hard/data/xpstorage/recipe/hard_only.json", hardOnly));
        entries.add(e("marrow_datapacks/xpstorage/hard/data/xpstorage/neoforge/biome_modifier/bad.json", "{}"));
        entries.add(e("marrow_datapacks/alpha/hard/pack.mcmeta",
            "{\"pack\":{\"min_format\":129,\"max_format\":129,\"description\":\"Alpha hard\"}}"));
        entries.add(e("marrow_datapacks/alpha/hard/data/alpha/recipe/wand.json", alphaRec));
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        mountEntries(vp, 0, entries);

        // 1. CLIENT_RESOURCES never emits optional data packs; SERVER_DATA emits <mod>/<name>.
        List<String> clientIds = new ArrayList<>();
        MarrowPackResources.repositorySource(vp, PackType.CLIENT_RESOURCES).loadPacks(p -> clientIds.add(p.getId()));
        check(clientIds.equals(List.of(MarrowPackResources.PACK_ID)),
            "dp: CLIENT_RESOURCES excludes optional data packs: " + clientIds);

        List<String> serverIds = new ArrayList<>();
        MarrowPackResources.repositorySource(vp, PackType.SERVER_DATA).loadPacks(p -> serverIds.add(p.getId()));
        check(serverIds.equals(List.of(MarrowPackResources.PACK_ID, "alpha/hard", "xpstorage/hard")),
            "dp: SERVER_DATA emission order: " + serverIds);

        // 2. wrapSources attaches SERVER_DATA repositorySource alongside ServerPacksSource (integrated + dedicated).
        RepositorySource[] raw = new RepositorySource[] { new ServerPacksSource(new DirectoryValidator(p -> true)) };
        RepositorySource[] wrapped = (RepositorySource[]) MarrowPackResources.wrapSources(raw, vp);
        PackRepository repo = new PackRepository(wrapped);

        // 3. MinecraftServer.configurePackRepository leaves optional data packs available and DISABLED by default.
        WorldDataConfiguration cfg = MinecraftServer.configurePackRepository(
            repo, WorldDataConfiguration.DEFAULT, true, false
        );
        check(repo.isAvailable("xpstorage/hard") && repo.isAvailable("alpha/hard"),
            "dp: both optional packs listed as available");
        check(repo.getSelectedIds().contains("vanilla") && repo.getSelectedIds().contains(MarrowPackResources.PACK_ID),
            "dp: vanilla and marrow:virtual enabled by default: " + repo.getSelectedIds());
        check(!repo.getSelectedIds().contains("xpstorage/hard") && !repo.getSelectedIds().contains("alpha/hard"),
            "dp: optional packs NOT enabled by default: " + repo.getSelectedIds());
        check(!cfg.dataPacks().getEnabled().contains("xpstorage/hard"),
            "dp: WorldDataConfiguration does not auto-enable xpstorage/hard");

        Pack xpPack = repo.getPack("xpstorage/hard");
        check(xpPack != null, "dp: xpstorage/hard pack present");
        check(!xpPack.isRequired() && !xpPack.isFixedPosition(), "dp: not required, not fixed");
        check(xpPack.getDefaultPosition() == Pack.Position.TOP, "dp: default position TOP");
        check(!xpPack.getPackSource().shouldAddAutomatically(), "dp: shouldAddAutomatically=false");
        check(xpPack.getCompatibility().isCompatible(), "dp: 26.4.1 data_major 129 compatible");
        check("XP Storage: Hard".equals(xpPack.getTitle().getString()), "dp: custom title");
        check(xpPack.location().knownPackInfo().isEmpty(), "dp: no KnownPack so dynamic entries sync cleanly");
        try (PackMetadataResources meta = xpPack.openMetadata()) {
            IoSupplier<InputStream> icon = meta.getRootResource("pack.png");
            check(icon != null, "dp: pack.png exposed");
            try (InputStream in = icon.get()) {
                check(Arrays.equals("DP_ICON".getBytes(StandardCharsets.UTF_8), in.readAllBytes()), "dp: pack.png bytes");
            }
            check(meta.getRootResource("pack.mcmeta") != null, "dp: pack.mcmeta exposed");
        }
        Pack alphaPack = repo.getPack("alpha/hard");
        check(alphaPack != null && "alpha/hard".equals(alphaPack.getTitle().getString()), "dp: alpha/hard default title");

        // 4. While disabled, MultiPackResourceManager serves only base marrow:virtual data.
        Identifier bookId = Identifier.fromNamespaceAndPath("xpstorage", "recipe/book.json");
        Identifier hardOnlyId = Identifier.fromNamespaceAndPath("xpstorage", "recipe/hard_only.json");
        Identifier badNfId = Identifier.fromNamespaceAndPath("xpstorage", "neoforge/biome_modifier/bad.json");
        Identifier wandId = Identifier.fromNamespaceAndPath("alpha", "recipe/wand.json");
        try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, repo.openAllSelected())) {
            Optional<Resource> book = rm.getResource(bookId);
            check(book.isPresent(), "dp: base book recipe present while disabled");
            try (InputStream in = book.get().open()) {
                check(baseRec.equals(new String(in.readAllBytes(), StandardCharsets.UTF_8)), "dp: base book served");
            }
            check(rm.getResource(hardOnlyId).isEmpty(), "dp: hard_only absent while disabled");
            check(rm.getResource(wandId).isEmpty(), "dp: alpha wand absent while disabled");
        }

        // 5. Enabling xpstorage/hard (matching /datapack enable) places it at TOP above marrow:virtual
        //    without enabling alpha/hard, and keeps disallowed SERVER_DATA entries hidden.
        check(repo.addPack("xpstorage/hard"), "dp: addPack(xpstorage/hard) succeeds");
        List<String> sel = new ArrayList<>(repo.getSelectedIds());
        check(sel.indexOf(MarrowPackResources.PACK_ID) < sel.indexOf("xpstorage/hard"),
            "dp: xpstorage/hard placed above marrow:virtual: " + sel);
        check(!sel.contains("alpha/hard"), "dp: alpha/hard stays disabled");
        try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, repo.openAllSelected())) {
            Optional<Resource> book = rm.getResource(bookId);
            check(book.isPresent(), "dp: book recipe present while enabled");
            try (InputStream in = book.get().open()) {
                check(hardRec.equals(new String(in.readAllBytes(), StandardCharsets.UTF_8)), "dp: hard overrides base");
            }
            check(rm.getResource(hardOnlyId).isPresent(), "dp: hard_only present while enabled");
            check(rm.getResource(badNfId).isEmpty(), "dp: neoforge entry still blocked when enabled");
            check(rm.listResources("recipe", id -> id.equals(hardOnlyId)).containsKey(hardOnlyId),
                "dp: listResources lists hard_only");
            check(rm.getResource(wandId).isEmpty(), "dp: alpha wand still absent");
        }

        // 6. Persisted DataPackConfig with xpstorage/hard enabled stays enabled on reload; disabling reverts.
        WorldDataConfiguration enabledCfg = new WorldDataConfiguration(
            new DataPackConfig(List.of("vanilla", MarrowPackResources.PACK_ID, "xpstorage/hard"), List.of()),
            cfg.enabledFeatures()
        );
        MinecraftServer.configurePackRepository(repo, enabledCfg, false, false);
        check(repo.getSelectedIds().contains("xpstorage/hard") && !repo.getSelectedIds().contains("alpha/hard"),
            "dp: persisted enabled selection survives configurePackRepository");

        check(repo.removePack("xpstorage/hard"), "dp: removePack(xpstorage/hard) succeeds");
        try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, repo.openAllSelected())) {
            try (InputStream in = rm.getResource(bookId).orElseThrow().open()) {
                check(baseRec.equals(new String(in.readAllBytes(), StandardCharsets.UTF_8)), "dp: disabling reverts to base");
            }
            check(rm.getResource(hardOnlyId).isEmpty(), "dp: disabling hides hard_only");
        }
    }

    private static RepositorySource stubPackSource(
        String id,
        boolean required,
        Pack.Position pos,
        Map<String, String> files
    ) {
        byte[] metaBytes = "{\"pack\":{\"min_format\":104,\"max_format\":104,\"description\":\"stub\"}}"
            .getBytes(StandardCharsets.UTF_8);
        return consumer -> {
            PackLocationInfo loc = new PackLocationInfo(id, Component.literal(id), PackSource.DEFAULT, Optional.empty());
            Pack.ResourcesSupplier sup = new Pack.ResourcesSupplier() {
                @Override
                public PackMetadataResources openMetadata(PackLocationInfo info) {
                    return new StubPack(info, metaBytes, files);
                }

                @Override
                public Stream<PackResources> openResources(PackLocationInfo info, Pack.Metadata meta) {
                    return Stream.of(new StubPack(info, metaBytes, files));
                }
            };
            Pack p = Pack.readMetaAndCreate(loc, sup, PackType.CLIENT_RESOURCES, new PackSelectionConfig(required, pos, false));
            if (p != null) {
                consumer.accept(p);
            }
        };
    }

    private static final class StubPack extends AbstractPackMetadataResources implements PackResources {
        private final byte[] meta;
        private final Map<String, String> files;

        StubPack(PackLocationInfo loc, byte[] meta, Map<String, String> files) {
            super(loc);
            this.meta = meta;
            this.files = files;
        }

        @Override
        public IoSupplier<InputStream> getRootResource(String... names) {
            if (names != null && names.length == 1 && PACK_META.equals(names[0])) {
                return () -> new ByteArrayInputStream(meta);
            }
            return null;
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
            if (type != PackType.CLIENT_RESOURCES || id == null) {
                return null;
            }
            String v = files.get(id.toString());
            return v != null ? () -> new ByteArrayInputStream(v.getBytes(StandardCharsets.UTF_8)) : null;
        }

        @Override
        public void listResources(PackType type, String namespace, String prefix, ResourceOutput out) {
            if (type != PackType.CLIENT_RESOURCES) {
                return;
            }
            for (Map.Entry<String, String> entry : files.entrySet()) {
                Identifier id = Identifier.tryParse(entry.getKey());
                if (id != null && id.getNamespace().equals(namespace) && id.getPath().startsWith(prefix)) {
                    byte[] b = entry.getValue().getBytes(StandardCharsets.UTF_8);
                    out.accept(id, () -> new ByteArrayInputStream(b));
                }
            }
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            if (type != PackType.CLIENT_RESOURCES || files.isEmpty()) {
                return Set.of();
            }
            java.util.HashSet<String> ns = new java.util.HashSet<>();
            for (String k : files.keySet()) {
                int c = k.indexOf(':');
                if (c > 0) {
                    ns.add(k.substring(0, c));
                }
            }
            return ns;
        }

        @Override
        public void close() {}
    }

    private static Map.Entry<String, byte[]> e(String path, String text) {
        return Map.entry(path, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void mountEntries(VirtualPackV2 vp, int slot, List<Map.Entry<String, byte[]>> raw) {
        record Rec(byte[] path, long hash, byte[] data) {}
        List<Rec> recs = new ArrayList<>(raw.size());
        for (Map.Entry<String, byte[]> it : raw) {
            byte[] pb = it.getKey().getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(pb, Xxh64.hash(pb, 0, pb.length, 0L), it.getValue()));
        }
        recs.sort((a, b) -> Long.compareUnsigned(a.hash, b.hash));
        int n = recs.size();
        ByteBuffer vfs = ByteBuffer.allocate(n * VirtualPackV2.ASSET_ENTRY_STRIDE).order(ByteOrder.LITTLE_ENDIAN);
        ByteArrayOutputStream arena = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int pOff = arena.size();
            arena.writeBytes(r.path);
            int dOff = arena.size();
            arena.writeBytes(r.data);
            vfs.putLong(i * 8, r.hash);
            vfs.putInt(8 * n + i * 4, pOff);
            vfs.putInt(12 * n + i * 4, r.path.length);
            vfs.putLong(16 * n + i * 8, dOff);
            vfs.putInt(24 * n + i * 4, r.data.length);
            vfs.putInt(28 * n + i * 4, 0);
        }
        vp.mountSlot(slot, vfs.array(), arena.toByteArray());
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
