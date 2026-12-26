package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.VirtualPackV2;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.AbstractPackMetadataResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackMetadataResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;

/**
 * Direct-compiled Minecraft {@code 26.4.1} {@link PackResources} and {@link RepositorySource}
 * exposing {@link VirtualPackV2} (mounted {@code .clot} assets, models, lang, tags, and recipes)
 * with zero reflection.
 */
public final class MarrowPackResources extends AbstractPackMetadataResources implements PackResources {
    public static final String PACK_ID = "marrow:virtual";
    /** Filename under {@code <gameDir>/.marrow/} tracking already-seen {@code default_enabled} built-in packs. */
    public static final String SEEN_RESOURCE_PACKS_FILE = "seen-resourcepacks.txt";
    private static final long MAX_SEEN_FILE_BYTES = 1_048_576L;
    private static final String VANILLA_PACK_ID = "vanilla";
    static final String BUILTIN_SHADER_NS = "marrow";
    static final String BLOCK_GRAYSCALE_FSH_PATH = "shaders/core/block_grayscale.fsh";
    private static final byte[] BLOCK_GRAYSCALE_FSH_BYTES = (
        "#version 330\n"
        + "#extension GL_ARB_separate_shader_objects : require\n"
        + "#include <minecraft:fog.glsl>\n"
        + "#include <minecraft:dynamictransforms.glsl>\n"
        + "uniform sampler2D Sampler0;\n"
        + "layout(location = 0) in float sphericalVertexDistance;\n"
        + "layout(location = 1) in float cylindricalVertexDistance;\n"
        + "layout(location = 2) in vec4 vertexColor;\n"
        + "layout(location = 3) in vec2 texCoord0;\n"
        + "layout(location = 0) out vec4 fragColor;\n"
        + "void main() {\n"
        + "    vec4 base = texture(Sampler0, texCoord0) * vertexColor;\n"
        + "    float luma = dot(base.rgb, vec3(0.299, 0.587, 0.114));\n"
        + "    vec4 color = vec4(vec3(luma), base.a) * ColorModulator;\n"
        + "    #ifdef ALPHA_CUTOUT\n"
        + "    if (color.a < ALPHA_CUTOUT) {\n"
        + "        discard;\n"
        + "    }\n"
        + "    #endif\n"
        + "    fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);\n"
        + "}\n"
    ).getBytes(StandardCharsets.UTF_8);

    static boolean matchesBuiltinGrayscalePrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) return true;
        String p = prefix.endsWith("/") ? prefix : prefix + "/";
        return BLOCK_GRAYSCALE_FSH_PATH.startsWith(p) || BLOCK_GRAYSCALE_FSH_PATH.equals(prefix);
    }

    static byte[] builtinBlockGrayscaleFsh() {
        return BLOCK_GRAYSCALE_FSH_BYTES.clone();
    }
    private static final class BuiltinSources {
        static final PackSource OPTIONAL = PackSource.create(PackSource.BUILT_IN::decorate, false);
        static final PackSource AUTO = PackSource.create(PackSource.BUILT_IN::decorate, true);
    }
    private static final String WG_FEATURE_DIR = "worldgen/feature";
    private static final String WG_FEATURE_PFX = "worldgen/feature/";
    private static final String WG_CONFIGURED_DIR = "worldgen/configured_feature";
    private static final String WG_CONFIGURED_PFX = "worldgen/configured_feature/";

    private final VirtualPackV2 vpack;
    private final int dataLayer;

    public MarrowPackResources(PackLocationInfo location, VirtualPackV2 vpack) {
        this(location, vpack, 0);
    }

    public MarrowPackResources(PackLocationInfo location, VirtualPackV2 vpack, int dataLayer) {
        super(Objects.requireNonNull(location, "location"));
        this.vpack = Objects.requireNonNull(vpack, "vpack");
        this.dataLayer = Math.max(0, dataLayer);
    }

    @Override
    public IoSupplier<InputStream> getRootResource(String... names) {
        if (names != null && names.length == 1 && PACK_META.equals(names[0])) {
            byte[] meta = VirtualPackV2.synthesizePackMcmeta(HostAbi.MC_26_4_1);
            return () -> new ByteArrayInputStream(meta);
        }
        byte[] data = vpack.getRootResource(names);
        if (data == null) {
            return null;
        }
        final byte[] bytes = data;
        return () -> new ByteArrayInputStream(bytes);
    }

    private byte[] readLayerResource(boolean serverData, String namespace, String path) {
        return dataLayer > 0
            ? vpack.getExtraDataLayerResource(dataLayer, namespace, path)
            : vpack.getResource(serverData, namespace, path);
    }

    private List<String> listLayerPaths(boolean serverData, String namespace, String prefix) {
        return dataLayer > 0
            ? vpack.listExtraDataLayerPaths(dataLayer, namespace, prefix)
            : vpack.listPaths(serverData, namespace, prefix);
    }

    @Override
    public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
        if (type == null || id == null) {
            return null;
        }
        boolean serverData = type == PackType.SERVER_DATA;
        if (dataLayer > 0 && !serverData) {
            return null;
        }
        String path = id.getPath();
        byte[] data = readLayerResource(serverData, id.getNamespace(), path);
        if (data == null && serverData && path.startsWith(WG_FEATURE_PFX)) {
            byte[] legacy = readLayerResource(true, id.getNamespace(), WG_CONFIGURED_PFX + path.substring(WG_FEATURE_PFX.length()));
            if (legacy != null) {
                data = VirtualPackV2.translateConfiguredFeature264(legacy);
            }
        }
        if (data == null && !serverData && BUILTIN_SHADER_NS.equals(id.getNamespace())
            && BLOCK_GRAYSCALE_FSH_PATH.equals(path)) {
            data = BLOCK_GRAYSCALE_FSH_BYTES;
        }
        if (data == null) {
            return null;
        }
        final byte[] bytes = data;
        return () -> new ByteArrayInputStream(bytes);
    }

    @Override
    public void listResources(PackType type, String namespace, String prefix, ResourceOutput out) {
        if (type == null || namespace == null || prefix == null || out == null) {
            return;
        }
        boolean serverData = type == PackType.SERVER_DATA;
        if (dataLayer > 0 && !serverData) {
            return;
        }
        boolean mapWg = serverData && (WG_FEATURE_DIR.equals(prefix)
            || prefix.startsWith(WG_FEATURE_PFX)
            || "worldgen".equals(prefix)
            || "worldgen/".equals(prefix));
        java.util.HashSet<String> emittedFeatures = mapWg ? new java.util.HashSet<>() : null;
        for (String path : listLayerPaths(serverData, namespace, prefix)) {
            Identifier id = Identifier.tryBuild(namespace, path);
            if (id == null) {
                continue;
            }
            byte[] data = readLayerResource(serverData, namespace, path);
            if (data != null) {
                if (emittedFeatures != null && path.startsWith(WG_FEATURE_PFX)) {
                    emittedFeatures.add(path);
                }
                out.accept(id, () -> new ByteArrayInputStream(data));
            }
        }
        if (!serverData && BUILTIN_SHADER_NS.equals(namespace) && matchesBuiltinGrayscalePrefix(prefix)) {
            Identifier sid = Identifier.tryBuild(BUILTIN_SHADER_NS, BLOCK_GRAYSCALE_FSH_PATH);
            if (sid != null && readLayerResource(false, BUILTIN_SHADER_NS, BLOCK_GRAYSCALE_FSH_PATH) == null) {
                out.accept(sid, () -> new ByteArrayInputStream(BLOCK_GRAYSCALE_FSH_BYTES));
            }
        }
        if (mapWg) {
            String legacyPrefix = prefix.startsWith(WG_FEATURE_PFX)
                ? WG_CONFIGURED_PFX + prefix.substring(WG_FEATURE_PFX.length())
                : WG_CONFIGURED_DIR;
            for (String legacyPath : listLayerPaths(true, namespace, legacyPrefix)) {
                if (!legacyPath.startsWith(WG_CONFIGURED_PFX)) {
                    continue;
                }
                String mapped = WG_FEATURE_PFX + legacyPath.substring(WG_CONFIGURED_PFX.length());
                if (emittedFeatures.contains(mapped)) {
                    continue;
                }
                Identifier id = Identifier.tryBuild(namespace, mapped);
                if (id == null) {
                    continue;
                }
                byte[] legacy = readLayerResource(true, namespace, legacyPath);
                if (legacy != null) {
                    byte[] translated = VirtualPackV2.translateConfiguredFeature264(legacy);
                    out.accept(id, () -> new ByteArrayInputStream(translated));
                }
            }
        }
    }

    @Override
    public Set<String> getNamespaces(PackType type) {
        if (type == null) {
            return Set.of();
        }
        if (dataLayer > 0) {
            return type == PackType.SERVER_DATA ? vpack.getExtraDataLayerNamespaces(dataLayer) : Set.of();
        }
        Set<String> base = vpack.getNamespaces(type == PackType.SERVER_DATA);
        if (type == PackType.CLIENT_RESOURCES && !base.contains(BUILTIN_SHADER_NS)) {
            LinkedHashSet<String> withMarrow = new LinkedHashSet<>(base);
            withMarrow.add(BUILTIN_SHADER_NS);
            return java.util.Collections.unmodifiableSet(withMarrow);
        }
        return base;
    }

    @Override
    public void close() {
        // Backed by HostCoreRuntime's retained VirtualPackV2.
    }

    /**
     * Returns the deterministic {@link KnownPack} version string for {@code vpack}'s active
     * server-data digest so distinct packs never collide in {@code SynchronizeRegistriesTask}.
     */
    public static String knownPackVersion(VirtualPackV2 vpack) {
        Objects.requireNonNull(vpack, "vpack");
        return vpack.serverDataDigestHex();
    }

    /**
     * Populates {@code vpack}'s {@code 26.4+} {@code RegistryDataLoader} directory prefixes and
     * built-in {@code feature_type} / {@code placement_modifier_type} sets directly from the live
     * Minecraft registries (zero reflection, dedicated-server-safe).
     */
    public static void syncRuntimeRegistries(VirtualPackV2 vpack) {
        Objects.requireNonNull(vpack, "vpack");
        if (vpack.mcVersion() < HostAbi.MC_26_4_1) {
            return;
        }
        LinkedHashSet<String> dirs = new LinkedHashSet<>();
        collectRegistryDirs(RegistryDataLoader.WORLD_REGISTRIES, dirs);
        collectRegistryDirs(RegistryDataLoader.DIMENSION_REGISTRIES, dirs);
        collectRegistryDirs(RegistryDataLoader.RELOADABLE_REGISTRIES, dirs);
        LinkedHashSet<String> featureTypes = new LinkedHashSet<>();
        for (Identifier id : BuiltInRegistries.FEATURE_TYPE.keySet()) {
            if ("minecraft".equals(id.getNamespace())) {
                featureTypes.add(id.getPath());
            }
        }
        LinkedHashSet<String> placementTypes = new LinkedHashSet<>();
        for (Identifier id : BuiltInRegistries.PLACEMENT_MODIFIER_TYPE.keySet()) {
            if ("minecraft".equals(id.getNamespace())) {
                placementTypes.add(id.getPath());
            }
        }
        vpack.configureRuntimeRegistries(dirs, featureTypes, placementTypes);
    }

    private static void collectRegistryDirs(
        List<RegistryDataLoader.RegistryData<?>> registries,
        Set<String> out
    ) {
        for (RegistryDataLoader.RegistryData<?> rd : registries) {
            Identifier id = rd.key().identifier();
            if (!"minecraft".equals(id.getNamespace())) {
                continue;
            }
            String path = id.getPath();
            if ("recipe".equals(path) || "advancement".equals(path) || "loot_table".equals(path)) {
                continue;
            }
            out.add(path + "/");
        }
    }

    /** Creates a required, top-positioned {@link RepositorySource} for {@code type}. */
    public static RepositorySource repositorySource(VirtualPackV2 vpack, PackType type) {
        Objects.requireNonNull(vpack, "vpack");
        Objects.requireNonNull(type, "type");
        return consumer -> {
            if (type == PackType.SERVER_DATA) {
                syncRuntimeRegistries(vpack);
            }
            Optional<KnownPack> known = type == PackType.SERVER_DATA
                ? Optional.of(new KnownPack(McntDefs.KNOWN_PACK_NAMESPACE, McntDefs.KNOWN_PACK_ID, knownPackVersion(vpack)))
                : Optional.empty();
            PackLocationInfo loc = new PackLocationInfo(
                PACK_ID,
                Component.literal("Marrow Virtual Pack"),
                PackSource.BUILT_IN,
                known
            );
            Pack.ResourcesSupplier supplier = new Pack.ResourcesSupplier() {
                @Override
                public PackMetadataResources openMetadata(PackLocationInfo info) {
                    return new MarrowPackResources(info, vpack);
                }

                @Override
                public Stream<PackResources> openResources(PackLocationInfo info, Pack.Metadata meta) {
                    int extra = type == PackType.SERVER_DATA ? vpack.extraDataLayerCount() : 0;
                    List<PackResources> overlays = List.of();
                    if (type == PackType.SERVER_DATA) {
                        Mc264Adapter ad = Mc264Adapter.activeAdapter();
                        java.nio.file.Path gd = (ad != null && ad.runtime() != null && ad.runtime().gameDir() != null)
                            ? ad.runtime().gameDir() : java.nio.file.Path.of(".");
                        com.marrow.hostcore.HostDiagRing diag = (ad != null && ad.runtime() != null)
                            ? ad.runtime().diagnostics() : null;
                        overlays = Mc264BiomeModifiers.openEnabledDataOverlays(
                            info, vpack, Mc264WorldgenConfig.fromGameDir(gd, diag), diag);
                    }
                    if (extra <= 0 && overlays.isEmpty()) {
                        return Stream.of(new MarrowPackResources(info, vpack));
                    }
                    Stream.Builder<PackResources> sb = Stream.builder();
                    sb.add(new MarrowPackResources(info, vpack, 0));
                    for (int layer = 1; layer <= extra; layer++) {
                        if (!vpack.getExtraDataLayerNamespaces(layer).isEmpty()) {
                            sb.add(new MarrowPackResources(info, vpack, layer));
                        }
                    }
                    for (PackResources ov : overlays) {
                        sb.add(ov);
                    }
                    return sb.build();
                }
            };
            PackSelectionConfig cfg = new PackSelectionConfig(true, Pack.Position.TOP, false);
            Pack pack = Pack.readMetaAndCreate(loc, supplier, type, cfg);
            if (pack != null) {
                consumer.accept(pack);
            }
            if (type == PackType.CLIENT_RESOURCES) {
                for (VirtualPackV2.BuiltinPack bp : vpack.getBuiltinPacks()) {
                    boolean autoAdd = bp.activation() != VirtualPackV2.BuiltinPackActivation.OPTIONAL;
                    boolean required = bp.activation() == VirtualPackV2.BuiltinPackActivation.ALWAYS_ENABLED;
                    PackSource source = autoAdd ? BuiltinSources.AUTO : BuiltinSources.OPTIONAL;
                    PackLocationInfo bpLoc = new PackLocationInfo(
                        bp.id(),
                        Component.literal(bp.title()),
                        source,
                        Optional.empty()
                    );
                    final String bpId = bp.id();
                    Pack.ResourcesSupplier bpSupplier = new Pack.ResourcesSupplier() {
                        @Override
                        public PackMetadataResources openMetadata(PackLocationInfo info) {
                            return new BuiltinPackResources(info, vpack, bpId);
                        }

                        @Override
                        public Stream<PackResources> openResources(PackLocationInfo info, Pack.Metadata meta) {
                            return Stream.of(new BuiltinPackResources(info, vpack, bpId));
                        }
                    };
                    PackSelectionConfig bpCfg = new PackSelectionConfig(required, Pack.Position.TOP, false);
                    Pack bpPack = Pack.readMetaAndCreate(bpLoc, bpSupplier, type, bpCfg);
                    if (bpPack != null) {
                        consumer.accept(bpPack);
                    }
                }
            } else if (type == PackType.SERVER_DATA) {
                for (VirtualPackV2.BuiltinDataPack dp : vpack.getBuiltinDataPacks()) {
                    PackLocationInfo dpLoc = new PackLocationInfo(
                        dp.id(),
                        Component.literal(dp.title()),
                        BuiltinSources.OPTIONAL,
                        Optional.empty()
                    );
                    final String dpId = dp.id();
                    Pack.ResourcesSupplier dpSupplier = new Pack.ResourcesSupplier() {
                        @Override
                        public PackMetadataResources openMetadata(PackLocationInfo info) {
                            return new BuiltinDataPackResources(info, vpack, dpId);
                        }

                        @Override
                        public Stream<PackResources> openResources(PackLocationInfo info, Pack.Metadata meta) {
                            return Stream.of(new BuiltinDataPackResources(info, vpack, dpId));
                        }
                    };
                    PackSelectionConfig dpCfg = new PackSelectionConfig(false, Pack.Position.TOP, false);
                    Pack dpPack = Pack.readMetaAndCreate(dpLoc, dpSupplier, type, dpCfg);
                    if (dpPack != null) {
                        consumer.accept(dpPack);
                    }
                }
            }
        };
    }

    /**
     * Dedicated, server-safe {@link PackResources} implementation for a single optional mod data
     * pack ({@code marrow_datapacks/<mod_id>/<pack_id>/...}), offered as {@code <mod_id>/<pack_id>}
     * and disabled by default until enabled via {@code /datapack enable} or world creation.
     */
    static final class BuiltinDataPackResources extends AbstractPackMetadataResources implements PackResources {
        private final VirtualPackV2 vpack;
        private final String dataPackId;

        BuiltinDataPackResources(PackLocationInfo location, VirtualPackV2 vpack, String dataPackId) {
            super(Objects.requireNonNull(location, "location"));
            this.vpack = Objects.requireNonNull(vpack, "vpack");
            this.dataPackId = Objects.requireNonNull(dataPackId, "dataPackId");
        }

        @Override
        public IoSupplier<InputStream> getRootResource(String... names) {
            byte[] data = vpack.getBuiltinDataPackRootResource(dataPackId, names);
            if (data == null) {
                return null;
            }
            return () -> new ByteArrayInputStream(data);
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
            if (type != PackType.SERVER_DATA || id == null) {
                return null;
            }
            String path = id.getPath();
            byte[] data = vpack.getBuiltinDataPackResource(dataPackId, id.getNamespace(), path);
            if (data == null && path.startsWith(WG_FEATURE_PFX)) {
                byte[] legacy = vpack.getBuiltinDataPackResource(
                    dataPackId, id.getNamespace(), WG_CONFIGURED_PFX + path.substring(WG_FEATURE_PFX.length())
                );
                if (legacy != null) {
                    data = VirtualPackV2.translateConfiguredFeature264(legacy);
                }
            }
            if (data == null) {
                return null;
            }
            final byte[] bytes = data;
            return () -> new ByteArrayInputStream(bytes);
        }

        @Override
        public void listResources(PackType type, String namespace, String prefix, ResourceOutput out) {
            if (type != PackType.SERVER_DATA || namespace == null || prefix == null || out == null) {
                return;
            }
            boolean mapWg = WG_FEATURE_DIR.equals(prefix)
                || prefix.startsWith(WG_FEATURE_PFX)
                || "worldgen".equals(prefix)
                || "worldgen/".equals(prefix);
            HashSet<String> emittedFeatures = mapWg ? new HashSet<>() : null;
            for (String path : vpack.listBuiltinDataPackPaths(dataPackId, namespace, prefix)) {
                Identifier id = Identifier.tryBuild(namespace, path);
                if (id == null) {
                    continue;
                }
                byte[] data = vpack.getBuiltinDataPackResource(dataPackId, namespace, path);
                if (data != null) {
                    if (emittedFeatures != null && path.startsWith(WG_FEATURE_PFX)) {
                        emittedFeatures.add(path);
                    }
                    out.accept(id, () -> new ByteArrayInputStream(data));
                }
            }
            if (mapWg) {
                String legacyPrefix = prefix.startsWith(WG_FEATURE_PFX)
                    ? WG_CONFIGURED_PFX + prefix.substring(WG_FEATURE_PFX.length())
                    : WG_CONFIGURED_DIR;
                for (String legacyPath : vpack.listBuiltinDataPackPaths(dataPackId, namespace, legacyPrefix)) {
                    if (!legacyPath.startsWith(WG_CONFIGURED_PFX)) {
                        continue;
                    }
                    String mapped = WG_FEATURE_PFX + legacyPath.substring(WG_CONFIGURED_PFX.length());
                    if (emittedFeatures.contains(mapped)) {
                        continue;
                    }
                    Identifier id = Identifier.tryBuild(namespace, mapped);
                    if (id == null) {
                        continue;
                    }
                    byte[] legacy = vpack.getBuiltinDataPackResource(dataPackId, namespace, legacyPath);
                    if (legacy != null) {
                        byte[] translated = VirtualPackV2.translateConfiguredFeature264(legacy);
                        out.accept(id, () -> new ByteArrayInputStream(translated));
                    }
                }
            }
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            if (type != PackType.SERVER_DATA) {
                return Set.of();
            }
            return vpack.getBuiltinDataPackNamespaces(dataPackId);
        }

        @Override
        public void close() {
            // Backed by HostCoreRuntime's retained VirtualPackV2.
        }
    }

    /**
     * Dedicated {@link PackResources} implementation for a single built-in mod resource pack
     * ({@code marrow_packs/<mod_id>/<pack_id>/...}). Kept distinct from {@link MarrowPackResources}
     * so {@code Mc264HostAssets} marks its GUI sprite overrides with {@code MSPR_FLAG_PACK_OVERRIDE}.
     */
    static final class BuiltinPackResources extends AbstractPackMetadataResources implements PackResources {
        private final VirtualPackV2 vpack;
        private final String builtinPackId;
        private volatile Set<String> cachedItemNamespaces;

        BuiltinPackResources(PackLocationInfo location, VirtualPackV2 vpack, String builtinPackId) {
            super(Objects.requireNonNull(location, "location"));
            this.vpack = Objects.requireNonNull(vpack, "vpack");
            this.builtinPackId = Objects.requireNonNull(builtinPackId, "builtinPackId");
        }

        private Set<String> extraLoadedNamespaces() {
            VirtualPackV2.BuiltinPack bp = vpack.getBuiltinPack(builtinPackId);
            if (bp == null || !bp.onlyLoadedNamespaces()) {
                return null;
            }
            Set<String> cached = cachedItemNamespaces;
            if (cached != null) {
                return cached;
            }
            HashSet<String> ns = new HashSet<>();
            for (Identifier id : BuiltInRegistries.ITEM.keySet()) {
                ns.add(id.getNamespace());
            }
            Set<String> frozen = Set.copyOf(ns);
            cachedItemNamespaces = frozen;
            return frozen;
        }

        @Override
        public IoSupplier<InputStream> getRootResource(String... names) {
            byte[] data = vpack.getBuiltinPackRootResource(builtinPackId, names);
            if (data == null) {
                return null;
            }
            return () -> new ByteArrayInputStream(data);
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
            if (type != PackType.CLIENT_RESOURCES || id == null) {
                return null;
            }
            byte[] data = vpack.getBuiltinPackResource(
                builtinPackId, id.getNamespace(), id.getPath(), extraLoadedNamespaces()
            );
            if (data == null) {
                return null;
            }
            return () -> new ByteArrayInputStream(data);
        }

        @Override
        public void listResources(PackType type, String namespace, String prefix, ResourceOutput out) {
            if (type != PackType.CLIENT_RESOURCES || namespace == null || prefix == null || out == null) {
                return;
            }
            Set<String> extra = extraLoadedNamespaces();
            for (String path : vpack.listBuiltinPackPaths(builtinPackId, namespace, prefix, extra)) {
                Identifier id = Identifier.tryBuild(namespace, path);
                if (id == null) {
                    continue;
                }
                byte[] data = vpack.getBuiltinPackResource(builtinPackId, namespace, path, extra);
                if (data != null) {
                    out.accept(id, () -> new ByteArrayInputStream(data));
                }
            }
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            if (type != PackType.CLIENT_RESOURCES) {
                return Set.of();
            }
            return vpack.getBuiltinPackNamespaces(builtinPackId, extraLoadedNamespaces());
        }

        @Override
        public void close() {
            // Backed by HostCoreRuntime's retained VirtualPackV2.
        }
    }

    /**
     * Applies first-launch {@code default_enabled} and missing {@code always_enabled} built-in pack
     * selections to {@code selectedIds} (typically {@code Options.resourcePacks}) before
     * {@code Options.loadSelectedResourcePacks} calls {@code PackRepository.setSelected}.
     *
     * <p>When any built-in pack is selected or newly added and {@code marrow:virtual} is absent
     * from {@code selectedIds}, inserts {@code marrow:virtual} before it (right after
     * {@code vanilla} when present) so {@code PackRepository.rebuildSelected} never appends
     * {@code marrow:virtual} at {@code TOP} above a built-in pack. Newly inserted built-in packs
     * are placed immediately after {@code marrow:virtual} (and any contiguous built-in packs after
     * it), keeping user resource packs above them.
     *
     * @return {@code true} if {@code selectedIds} was modified
     */
    public static boolean applyBuiltinPackDefaults(
        List<String> selectedIds,
        List<VirtualPackV2.BuiltinPack> builtinPacks,
        Predicate<String> isAvailableAndCompatible,
        Path seenFile
    ) {
        if (selectedIds == null || builtinPacks == null || builtinPacks.isEmpty()) {
            return false;
        }
        Predicate<String> available = isAvailableAndCompatible != null ? isAvailableAndCompatible : id -> true;
        TreeSet<String> seen = readSeenResourcePacks(seenFile);
        HashSet<String> allBuiltinIds = new HashSet<>(builtinPacks.size() * 2);
        ArrayList<String> toInsert = new ArrayList<>();
        boolean seenChanged = false;
        for (VirtualPackV2.BuiltinPack bp : builtinPacks) {
            if (bp == null) {
                continue;
            }
            String id = bp.id();
            allBuiltinIds.add(id);
            VirtualPackV2.BuiltinPackActivation act = bp.activation();
            if (act == VirtualPackV2.BuiltinPackActivation.ALWAYS_ENABLED) {
                if (!selectedIds.contains(id) && available.test(id)) {
                    toInsert.add(id);
                }
            } else if (act == VirtualPackV2.BuiltinPackActivation.DEFAULT_ENABLED) {
                if (!seen.contains(id)) {
                    if (selectedIds.contains(id)) {
                        seen.add(id);
                        seenChanged = true;
                    } else if (available.test(id)) {
                        toInsert.add(id);
                        seen.add(id);
                        seenChanged = true;
                    }
                }
            }
        }
        boolean hasAnyBuiltin = !toInsert.isEmpty();
        if (!hasAnyBuiltin) {
            for (String id : selectedIds) {
                if (allBuiltinIds.contains(id)) {
                    hasAnyBuiltin = true;
                    break;
                }
            }
        }
        boolean listChanged = false;
        if (hasAnyBuiltin) {
            int virtualIdx = selectedIds.indexOf(PACK_ID);
            if (virtualIdx < 0 && available.test(PACK_ID)) {
                int firstBuiltin = -1;
                for (int i = 0; i < selectedIds.size(); i++) {
                    if (allBuiltinIds.contains(selectedIds.get(i))) {
                        firstBuiltin = i;
                        break;
                    }
                }
                int vanillaIdx = selectedIds.indexOf(VANILLA_PACK_ID);
                int insertVirtual = vanillaIdx >= 0 ? vanillaIdx + 1 : 0;
                if (firstBuiltin >= 0 && firstBuiltin < insertVirtual) {
                    insertVirtual = firstBuiltin;
                }
                selectedIds.add(insertVirtual, PACK_ID);
                virtualIdx = insertVirtual;
                listChanged = true;
            }
            if (!toInsert.isEmpty()) {
                int insertAt;
                if (virtualIdx >= 0) {
                    insertAt = virtualIdx + 1;
                } else {
                    int vanillaIdx = selectedIds.indexOf(VANILLA_PACK_ID);
                    insertAt = vanillaIdx >= 0 ? vanillaIdx + 1 : 0;
                }
                while (insertAt < selectedIds.size() && allBuiltinIds.contains(selectedIds.get(insertAt))) {
                    insertAt++;
                }
                for (String id : toInsert) {
                    selectedIds.add(insertAt++, id);
                    listChanged = true;
                }
            }
        }
        if (seenChanged && seenFile != null) {
            writeSeenResourcePacks(seenFile, seen);
        }
        return listChanged;
    }

    private static TreeSet<String> readSeenResourcePacks(Path seenFile) {
        TreeSet<String> out = new TreeSet<>();
        if (seenFile == null || !Files.isRegularFile(seenFile, LinkOption.NOFOLLOW_LINKS)) {
            return out;
        }
        try {
            long size = Files.size(seenFile);
            if (size <= 0L || size > MAX_SEEN_FILE_BYTES) {
                return out;
            }
            for (String raw : Files.readAllLines(seenFile, StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (!line.isEmpty() && !line.startsWith("#")) {
                    out.add(line);
                }
            }
        } catch (IOException ex) {
            warnSeenFile("reading", seenFile, ex);
        }
        return out;
    }

    private static void writeSeenResourcePacks(Path seenFile, Set<String> seen) {
        if (Files.isSymbolicLink(seenFile)) {
            return;
        }
        try {
            Path parent = seenFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            StringBuilder sb = new StringBuilder(64 + seen.size() * 32);
            sb.append("# Marrow seen default_enabled built-in resource packs\n");
            for (String id : seen) {
                sb.append(id).append('\n');
            }
            Path tmp = parent != null
                ? Files.createTempFile(parent, "seen-resourcepacks-", ".tmp")
                : seenFile.resolveSibling(seenFile.getFileName() + ".tmp");
            try {
                Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, seenFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(tmp, seenFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException ex) {
            warnSeenFile("writing", seenFile, ex);
        }
    }

    private static void warnSeenFile(String op, Path path, IOException ex) {
        PrintStream out = System.out;
        if (out != null) {
            out.println("[Marrow] [WARN] MarrowPackResources: failed " + op + " " + path + ": " + ex.getMessage());
        }
    }

    /**
     * Returns {@code true} when {@code key} is a non-{@code minecraft} dimension whose winning
     * entry in {@code datapackDimensions} was loaded from Marrow's virtual pack with
     * {@link Lifecycle#stable()} and whose {@code data/<ns>/dimension/<path>.json} is still
     * mounted in {@code vpack}.
     *
     * <p>Vanilla-namespace dimensions (including replaced {@code minecraft:overworld},
     * {@code minecraft:the_nether}, and {@code minecraft:the_end}), third-party datapack
     * dimensions, third-party overrides of a mod dimension, and unmounted mod dimensions all
     * return {@code false}.
     */
    public static boolean isMountedModDimension(
        VirtualPackV2 vpack,
        Registry<LevelStem> datapackDimensions,
        ResourceKey<LevelStem> key
    ) {
        if (vpack == null || datapackDimensions == null || key == null) {
            return false;
        }
        Identifier id = key.identifier();
        String ns = id.getNamespace();
        if ("minecraft".equals(ns)) {
            return false;
        }
        Optional<RegistrationInfo> regInfo = datapackDimensions.registrationInfo(key);
        if (regInfo.isEmpty()) {
            return false;
        }
        RegistrationInfo info = regInfo.get();
        if (info.lifecycle() != Lifecycle.stable()) {
            return false;
        }
        Optional<KnownPack> known = info.knownPackInfo();
        if (known.isEmpty()) {
            return false;
        }
        KnownPack kp = known.get();
        if (!McntDefs.KNOWN_PACK_NAMESPACE.equals(kp.namespace())
            || !McntDefs.KNOWN_PACK_ID.equals(kp.id())) {
            return false;
        }
        String relPath = "dimension/" + id.getPath() + ".json";
        if (vpack.resourceExists(true, ns, relPath)) {
            return true;
        }
        int extra = vpack.extraDataLayerCount();
        for (int layer = 1; layer <= extra; layer++) {
            if (vpack.getExtraDataLayerResource(layer, ns, relPath) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Promotes non-{@code minecraft} dimensions provided by mounted Marrow mods from
     * {@link Lifecycle#experimental()} to {@link Lifecycle#stable()} in a freshly baked
     * {@link WorldDimensions.Complete}, preserving registration order and leaving replaced or
     * missing vanilla dimensions, third-party datapacks, and unmounted mod dimensions
     * experimental.
     */
    public static WorldDimensions.Complete filterBakedDimensions(
        WorldDimensions.Complete complete,
        Registry<LevelStem> datapackDimensions,
        VirtualPackV2 vpack
    ) {
        if (complete == null || datapackDimensions == null || vpack == null) {
            return complete;
        }
        if (complete.lifecycle() == Lifecycle.stable()) {
            return complete;
        }
        Registry<LevelStem> dims = complete.dimensions();
        List<Holder.Reference<LevelStem>> elements = dims.listElements().toList();
        boolean anyPromoted = false;
        for (Holder.Reference<LevelStem> ref : elements) {
            ResourceKey<LevelStem> key = ref.key();
            Lifecycle cur = dims.registrationInfo(key)
                .map(RegistrationInfo::lifecycle)
                .orElse(Lifecycle.experimental());
            if (cur == Lifecycle.experimental() && isMountedModDimension(vpack, datapackDimensions, key)) {
                anyPromoted = true;
                break;
            }
        }
        if (!anyPromoted) {
            return complete;
        }
        boolean hasBuiltin = dims.containsKey(LevelStem.OVERWORLD)
            && dims.containsKey(LevelStem.NETHER)
            && dims.containsKey(LevelStem.END);
        Lifecycle base = hasBuiltin ? Lifecycle.stable() : Lifecycle.experimental();
        WritableRegistry<LevelStem> rebuilt = new MappedRegistry<>(Registries.LEVEL_STEM, base);
        for (Holder.Reference<LevelStem> ref : elements) {
            ResourceKey<LevelStem> key = ref.key();
            RegistrationInfo info = dims.registrationInfo(key)
                .orElseGet(() -> new RegistrationInfo(Optional.empty(), Lifecycle.experimental()));
            if (info.lifecycle() == Lifecycle.experimental()
                && isMountedModDimension(vpack, datapackDimensions, key)) {
                info = new RegistrationInfo(info.knownPackInfo(), Lifecycle.stable());
            }
            rebuilt.register(key, ref.value(), info);
        }
        return new WorldDimensions.Complete(rebuilt.freeze(), complete.specialWorldProperty());
    }

    /** Appends Marrow's {@link RepositorySource} to a {@code PackRepository} constructor array. */
    public static Object[] wrapSources(Object[] sources, VirtualPackV2 vpack) {
        if (!(sources instanceof RepositorySource[] typed)) {
            return sources;
        }
        boolean isServer = false;
        for (RepositorySource s : typed) {
            if (s instanceof ServerPacksSource) {
                isServer = true;
                break;
            }
        }
        RepositorySource[] out = Arrays.copyOf(typed, typed.length + 1);
        out[typed.length] = repositorySource(vpack, isServer ? PackType.SERVER_DATA : PackType.CLIENT_RESOURCES);
        return out;
    }
}
