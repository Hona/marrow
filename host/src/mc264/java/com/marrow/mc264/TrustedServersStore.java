package com.marrow.mc264;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.PackSyncCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Atomic, fail-closed persistence for client-approved remote server modpacks at
 * {@code <gameDir>/.marrow/trusted-servers.json}.
 *
 * <p>Records are keyed by normalized {@code host:port} (default port {@code 25565}, IPv6 bracketed).
 * Auto-trust is strictly limited to registry-attested (Path A) packs with zero sensitive
 * capabilities, zero {@link #CAP_REMOTE_DENY_MASK} bits, zero unknown capability bits, an exact
 * pinned {@code required_pack_hash} and {@code canonical_content_hash}, and no per-mod or union
 * capability escalation.
 *
 * <p>Server-safe: uses only {@code java.base}, {@code gson}, and {@code com.marrow.hostcore}.
 */
public final class TrustedServersStore {
    public static final int SCHEMA_VERSION = 1;
    public static final int DEFAULT_PORT = 25565;
    public static final int MAX_FILE_BYTES = 1_048_576;
    public static final int MAX_ENTRIES = 1_024;
    public static final int MAX_MODS_PER_ENTRY = PackSyncCodec.MPS1_MAX_ENTRIES;
    public static final String REL_FILE_NAME = "trusted-servers.json";

    // Capability bitmasks mirroring packages/core/manifest/caps.blood.
    public static final long CAP_HOST = 1L << 9;
    public static final long CAP_INPUT_WRITE = 1L << 10;
    public static final long CAP_MENU_WRITE = 1L << 11;
    public static final long CAP_MIC = 1L << 14;
    public static final long CAP_FILES = 1L << 15;
    public static final long CAP_FS = 1L << 16;
    public static final long CAP_NET_RAW = 1L << 17;
    public static final long CAP_PROCESS = 1L << 18;
    public static final long CAP_ENGINE_MASK = 0x0008_FFFFL;
    public static final long CAP_HOST_MASK = 0x0007_0000L;
    public static final long CAP_VALID_MASK = CAP_ENGINE_MASK | CAP_HOST_MASK;
    public static final long CAP_REMOTE_DENY_MASK = CAP_HOST | CAP_HOST_MASK;
    public static final long CAP_SENSITIVE_MASK =
        CAP_HOST | CAP_INPUT_WRITE | CAP_MENU_WRITE | CAP_MIC | CAP_FILES;

    // Service bitmasks mirroring packages/core/abi_vtable/lib.blood and pack_swap.blood.
    public static final long SVC_BIT_ADMIN = 1L << 4;
    public static final long SVC_BIT_INPUT_WRITE = 1L << 11;
    public static final long SVC_BIT_MENU_WRITE = 1L << 12;
    public static final long SVC_BIT_MIC = 1L << 14;
    public static final long SVC_BIT_FILES = 1L << 15;
    public static final long SVC_REMOTE_SENSITIVE_MASK =
        SVC_BIT_INPUT_WRITE | SVC_BIT_MENU_WRITE | SVC_BIT_MIC | SVC_BIT_FILES;

    private static final Set<String> SENSITIVE_CAP_NAMES = Set.of(
        "Host", "InputWrite", "MenuWrite", "Mic", "Files"
    );
    private static final Set<String> DENIED_CAP_NAMES = Set.of(
        "Host", "Fs", "NetRaw", "Process"
    );
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final AtomicLong TMP_SEQ = new AtomicLong();

    /** Capability and artifact summary of one planned mod used for trust-policy checks. */
    public record PlannedModCaps(
        String id,
        String kind,
        long capsMask,
        List<String> caps,
        List<String> sensitiveCaps,
        String version,
        String blake3
    ) {
        public PlannedModCaps {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(kind, "kind");
            caps = caps != null ? List.copyOf(caps) : List.of();
            sensitiveCaps = sensitiveCaps != null ? List.copyOf(sensitiveCaps) : List.of();
            version = version != null ? version : "";
            blake3 = blake3 != null ? blake3.toLowerCase(Locale.ROOT) : "";
        }

        public PlannedModCaps(
            String id,
            String kind,
            long capsMask,
            List<String> caps,
            List<String> sensitiveCaps
        ) {
            this(id, kind, capsMask, caps, sensitiveCaps, "", "");
        }
    }

    /** Pinned trust record persisted for one normalized {@code host:port}. */
    public record TrustRecord(
        String serverKey,
        long requiredPackHash,
        long canonicalContentHash,
        long approvedCapsMask,
        Map<String, Long> modCapsMasks,
        Map<String, String> modVersions,
        Map<String, String> modBlake3,
        boolean keepClientOnlyMods,
        long updatedAtEpochMs
    ) {
        public TrustRecord {
            Objects.requireNonNull(serverKey, "serverKey");
            modCapsMasks = (modCapsMasks == null || modCapsMasks.isEmpty())
                ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(modCapsMasks));
            modVersions = (modVersions == null || modVersions.isEmpty())
                ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(modVersions));
            modBlake3 = (modBlake3 == null || modBlake3.isEmpty())
                ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(modBlake3));
        }
    }

    /** Outcome of {@link #evaluateAutoTrust}. */
    public record TrustDecision(boolean trusted, String reason, boolean keepClientOnlyMods) {
        public static TrustDecision allow(boolean keepClientOnlyMods) {
            return new TrustDecision(true, "trusted", keepClientOnlyMods);
        }

        public static TrustDecision prompt(String reason) {
            return new TrustDecision(false, reason, true);
        }
    }

    private final Path filePath;
    private final HostDiagRing diag;

    public TrustedServersStore(Path gameDir, HostDiagRing diag) {
        Objects.requireNonNull(gameDir, "gameDir");
        this.filePath = gameDir.toAbsolutePath().normalize().resolve(".marrow").resolve(REL_FILE_NAME);
        this.diag = diag;
    }

    /** Returns the resolved path to {@code <gameDir>/.marrow/trusted-servers.json}. */
    public Path filePath() {
        return filePath;
    }

    /** Returns {@code true} when {@code capsMask} carries unknown, host-denied, or sensitive bits. */
    public static boolean hasDisallowedAutoTrustBits(long capsMask) {
        return (capsMask & ~CAP_VALID_MASK) != 0L
            || (capsMask & CAP_REMOTE_DENY_MASK) != 0L
            || (capsMask & CAP_SENSITIVE_MASK) != 0L;
    }

    /** Returns {@code true} when {@code capsMask} carries unknown or {@link #CAP_REMOTE_DENY_MASK} bits. */
    public static boolean hasRemoteDeniedOrUnknownBits(long capsMask) {
        return (capsMask & ~CAP_VALID_MASK) != 0L || (capsMask & CAP_REMOTE_DENY_MASK) != 0L;
    }

    /** Returns {@code true} when {@code capName} is a canonical PascalCase sensitive capability. */
    public static boolean isSensitiveCapName(String capName) {
        return capName != null && SENSITIVE_CAP_NAMES.contains(capName);
    }

    /** Returns {@code true} when {@code capName} is a canonical PascalCase remote-denied capability. */
    public static boolean isDeniedCapName(String capName) {
        return capName != null && DENIED_CAP_NAMES.contains(capName);
    }

    /**
     * Normalizes a raw server address into canonical lowercase {@code host:port}
     * (bracketed for IPv6, default port {@code 25565}), or returns {@code null} if invalid.
     */
    public static String normalizeServerKey(String rawAddress) {
        if (rawAddress == null) {
            return null;
        }
        String s = rawAddress.trim();
        if (s.isEmpty() || s.length() > 300) {
            return null;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '/' || c == '\\' || c == '?' || c == '#' || c == '@') {
                return null;
            }
        }
        String lower = s.toLowerCase(Locale.ROOT);
        String host;
        int port = DEFAULT_PORT;
        if (lower.startsWith("[")) {
            int close = lower.indexOf(']');
            if (close <= 1) {
                return null;
            }
            host = lower.substring(1, close);
            if (!isValidIpv6Literal(host)) {
                return null;
            }
            String rest = lower.substring(close + 1);
            if (!rest.isEmpty()) {
                if (!rest.startsWith(":")) {
                    return null;
                }
                port = parsePortStrict(rest.substring(1));
                if (port < 0) {
                    return null;
                }
            }
            return "[" + host + "]:" + port;
        }
        int firstColon = lower.indexOf(':');
        int lastColon = lower.lastIndexOf(':');
        if (firstColon >= 0 && firstColon != lastColon) {
            // Bare IPv6 literal without brackets.
            if (!isValidIpv6Literal(lower)) {
                return null;
            }
            return "[" + lower + "]:" + DEFAULT_PORT;
        }
        if (firstColon >= 0) {
            host = lower.substring(0, firstColon);
            port = parsePortStrict(lower.substring(firstColon + 1));
            if (port < 0) {
                return null;
            }
        } else {
            host = lower;
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (!isValidHostName(host)) {
            return null;
        }
        return host + ":" + port;
    }

    /** Normalizes a separate {@code host} and {@code port} into canonical {@code host:port}, or {@code null}. */
    public static String normalizeServerKey(String host, int port) {
        if (host == null || port < 1 || port > 65535) {
            return null;
        }
        String trimmed = host.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            return normalizeServerKey(trimmed + ":" + port);
        }
        if (trimmed.indexOf(':') >= 0) {
            return normalizeServerKey("[" + trimmed + "]:" + port);
        }
        return normalizeServerKey(trimmed + ":" + port);
    }

    /**
     * Returns {@code true} when {@code mods} is eligible for {@code Always Trust}:
     * every entry is Path A ({@code registry}) with zero sensitive, denied, or unknown capabilities.
     */
    public static boolean canOfferAlwaysTrust(Collection<PlannedModCaps> mods) {
        if (mods == null || mods.size() > MAX_MODS_PER_ENTRY) {
            return false;
        }
        for (PlannedModCaps mod : mods) {
            if (mod == null || !PackSyncCodec.isValidModId(mod.id())) {
                return false;
            }
            if (!PackSyncCodec.ENTRY_KIND_REGISTRY.equals(mod.kind())) {
                return false;
            }
            if (hasDisallowedAutoTrustBits(mod.capsMask())) {
                return false;
            }
            if (!mod.sensitiveCaps().isEmpty()) {
                return false;
            }
            for (String c : mod.caps()) {
                if (isSensitiveCapName(c) || isDeniedCapName(c)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Evaluates whether a planned server pack may be auto-approved without showing the consent
     * prompt. Fails closed on missing, corrupt, escalated, sensitive, or mismatched records.
     */
    public synchronized TrustDecision evaluateAutoTrust(
        String rawServerKey,
        long requiredPackHash,
        long canonicalContentHash,
        Collection<PlannedModCaps> mods
    ) {
        String key = normalizeServerKey(rawServerKey);
        if (key == null) {
            return TrustDecision.prompt("Server address is not eligible for pinned trust.");
        }
        if (!canOfferAlwaysTrust(mods)) {
            return TrustDecision.prompt("Pack contains non-registry entries or sensitive capabilities.");
        }
        Map<String, TrustRecord> all = readAllLocked();
        TrustRecord rec = all.get(key);
        if (rec == null) {
            return TrustDecision.prompt("Server is not in trusted-servers.json.");
        }
        if (hasDisallowedAutoTrustBits(rec.approvedCapsMask())) {
            return TrustDecision.prompt("Stored trust record contains disallowed capabilities.");
        }
        for (Long storedModMask : rec.modCapsMasks().values()) {
            if (storedModMask == null || hasDisallowedAutoTrustBits(storedModMask.longValue())) {
                return TrustDecision.prompt("Stored per-mod trust record contains disallowed capabilities.");
            }
        }
        if (rec.requiredPackHash() != requiredPackHash || rec.canonicalContentHash() != canonicalContentHash) {
            return TrustDecision.prompt("Server modpack hash changed since it was trusted.");
        }
        long union = 0L;
        for (PlannedModCaps mod : mods) {
            Long prev = rec.modCapsMasks().get(mod.id());
            if (prev == null) {
                return TrustDecision.prompt("Server added a new mod: " + mod.id());
            }
            if ((mod.capsMask() & ~prev.longValue()) != 0L) {
                return TrustDecision.prompt("Mod " + mod.id() + " requested new capabilities.");
            }
            String pinnedVer = rec.modVersions().get(mod.id());
            if (pinnedVer != null && !pinnedVer.equals(mod.version())) {
                return TrustDecision.prompt("Mod " + mod.id() + " version changed since it was trusted.");
            }
            String pinnedB3 = rec.modBlake3().get(mod.id());
            if (pinnedB3 != null && !pinnedB3.equals(mod.blake3())) {
                return TrustDecision.prompt("Mod " + mod.id() + " digest changed since it was trusted.");
            }
            union |= mod.capsMask();
        }
        if ((union & ~rec.approvedCapsMask()) != 0L) {
            return TrustDecision.prompt("Server modpack requested new capabilities.");
        }
        return TrustDecision.allow(rec.keepClientOnlyMods());
    }

    /** Returns the pinned {@link TrustRecord} for {@code rawServerKey}, or {@code null} if absent. */
    public synchronized TrustRecord get(String rawServerKey) {
        String key = normalizeServerKey(rawServerKey);
        if (key == null) {
            return null;
        }
        return readAllLocked().get(key);
    }

    /**
     * Atomically stores a pinned trust record for {@code rawServerKey}.
     *
     * @throws IllegalArgumentException if {@code rawServerKey} is invalid or {@code mods} is not
     *         eligible for {@code Always Trust} (contains sensitive, denied, unknown, or non-registry entries).
     */
    public synchronized TrustRecord putTrust(
        String rawServerKey,
        long requiredPackHash,
        long canonicalContentHash,
        Collection<PlannedModCaps> mods,
        boolean keepClientOnlyMods
    ) throws IOException {
        String key = normalizeServerKey(rawServerKey);
        if (key == null) {
            throw new IllegalArgumentException("Invalid server key for trust store: " + rawServerKey);
        }
        if (!canOfferAlwaysTrust(mods)) {
            throw new IllegalArgumentException(
                "Refusing to persist Always Trust for pack with non-registry entries or sensitive/denied capabilities"
            );
        }
        long union = 0L;
        TreeMap<String, Long> perMod = new TreeMap<>();
        TreeMap<String, String> perModVer = new TreeMap<>();
        TreeMap<String, String> perModB3 = new TreeMap<>();
        for (PlannedModCaps mod : mods) {
            long m = mod.capsMask();
            union |= m;
            perMod.put(mod.id(), Long.valueOf(m));
            if (!mod.version().isEmpty() && PackSyncCodec.isValidSemVer(mod.version())) {
                perModVer.put(mod.id(), mod.version());
            }
            if (Mc264DataClotTransfer.isLowerHex64(mod.blake3())) {
                perModB3.put(mod.id(), mod.blake3());
            }
        }
        TrustRecord record = new TrustRecord(
            key,
            requiredPackHash,
            canonicalContentHash,
            union,
            perMod,
            perModVer,
            perModB3,
            keepClientOnlyMods,
            System.currentTimeMillis()
        );
        LinkedHashMap<String, TrustRecord> all = new LinkedHashMap<>(readAllLocked());
        all.remove(key);
        while (all.size() >= MAX_ENTRIES) {
            String oldestKey = all.keySet().iterator().next();
            all.remove(oldestKey);
        }
        all.put(key, record);
        writeAllLocked(all);
        return record;
    }

    /** Atomically removes any pinned trust record for {@code rawServerKey}. */
    public synchronized boolean remove(String rawServerKey) throws IOException {
        String key = normalizeServerKey(rawServerKey);
        if (key == null) {
            return false;
        }
        LinkedHashMap<String, TrustRecord> all = new LinkedHashMap<>(readAllLocked());
        if (all.remove(key) == null) {
            return false;
        }
        writeAllLocked(all);
        return true;
    }

    /** Parses an unsigned 64-bit hex string with optional {@code 0x}/{@code 0X} prefix. */
    public static long parseHexU64Strict(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("null hex string");
        }
        String s = raw.trim();
        if (s.startsWith("0x") || s.startsWith("0X")) {
            s = s.substring(2);
        }
        if (s.isEmpty() || s.length() > 16) {
            throw new IllegalArgumentException("invalid hex u64 length: " + raw);
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) {
                throw new IllegalArgumentException("invalid hex digit in: " + raw);
            }
        }
        return Long.parseUnsignedLong(s, 16);
    }

    /** Formats an unsigned 64-bit mask as {@code 0x} + lowercase hex digits. */
    public static String formatHexMask(long mask) {
        return "0x" + Long.toHexString(mask);
    }

    private Map<String, TrustRecord> readAllLocked() {
        if (!Files.exists(filePath, LinkOption.NOFOLLOW_LINKS)) {
            return Map.of();
        }
        if (!Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS)) {
            warn("TRUST_STORE_REJECTED", "Ignoring non-regular trusted-servers.json: " + filePath);
            return Map.of();
        }
        try {
            long size = Files.size(filePath);
            if (size <= 0L || size > MAX_FILE_BYTES) {
                warn("TRUST_STORE_REJECTED", "Ignoring empty or oversized trusted-servers.json (" + size + " B)");
                return Map.of();
            }
            String text = Files.readString(filePath, StandardCharsets.UTF_8);
            JsonElement rootEl = JsonParser.parseString(text);
            if (!rootEl.isJsonObject()) {
                return Map.of();
            }
            JsonObject root = rootEl.getAsJsonObject();
            JsonElement schemaEl = root.get("schema");
            if (!isExactSchemaVersion(schemaEl, SCHEMA_VERSION)) {
                warn("TRUST_STORE_SCHEMA", "Ignoring trusted-servers.json with unsupported schema");
                return Map.of();
            }
            JsonElement serversEl = root.get("servers");
            if (serversEl == null || !serversEl.isJsonObject()) {
                return Map.of();
            }
            JsonObject servers = serversEl.getAsJsonObject();
            LinkedHashMap<String, TrustRecord> out = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : servers.entrySet()) {
                if (out.size() >= MAX_ENTRIES) {
                    break;
                }
                String normKey = normalizeServerKey(entry.getKey());
                if (normKey == null || !entry.getValue().isJsonObject()) {
                    continue;
                }
                TrustRecord rec = parseRecord(normKey, entry.getValue().getAsJsonObject());
                if (rec != null) {
                    out.put(normKey, rec);
                }
            }
            return out;
        } catch (IOException | JsonParseException | IllegalArgumentException | ArithmeticException e) {
            warn("TRUST_STORE_READ_FAIL", "Failed reading trusted-servers.json (failing closed): " + e.getMessage());
            return Map.of();
        }
    }

    private static TrustRecord parseRecord(String key, JsonObject obj) {
        try {
            String reqHex = getString(obj, "required_pack_hash");
            String canonHex = getString(obj, "canonical_content_hash");
            String capsHex = getString(obj, "approved_caps_mask_hex");
            if (reqHex == null || canonHex == null || capsHex == null) {
                return null;
            }
            long reqHash = parseHexU64Strict(reqHex);
            long canonHash = parseHexU64Strict(canonHex);
            long approvedCaps = parseHexU64Strict(capsHex);
            if (hasDisallowedAutoTrustBits(approvedCaps)) {
                return null;
            }
            JsonElement modCapsEl = obj.get("mod_caps");
            if (modCapsEl == null || !modCapsEl.isJsonObject()) {
                return null;
            }
            JsonObject modCapsObj = modCapsEl.getAsJsonObject();
            if (modCapsObj.size() > MAX_MODS_PER_ENTRY) {
                return null;
            }
            TreeMap<String, Long> modCaps = new TreeMap<>();
            for (Map.Entry<String, JsonElement> me : modCapsObj.entrySet()) {
                if (!PackSyncCodec.isValidModId(me.getKey())
                    || !me.getValue().isJsonPrimitive()
                    || !me.getValue().getAsJsonPrimitive().isString()) {
                    return null;
                }
                long m = parseHexU64Strict(me.getValue().getAsString());
                if (hasDisallowedAutoTrustBits(m) || (m & ~approvedCaps) != 0L) {
                    return null;
                }
                modCaps.put(me.getKey(), Long.valueOf(m));
            }
            boolean keepClient = true;
            JsonElement keepEl = obj.get("keep_client_only_mods");
            if (keepEl != null && keepEl.isJsonPrimitive() && keepEl.getAsJsonPrimitive().isBoolean()) {
                keepClient = keepEl.getAsBoolean();
            }
            long updatedAt = 0L;
            JsonElement tsEl = obj.get("updated_at_ms");
            if (tsEl != null && tsEl.isJsonPrimitive() && tsEl.getAsJsonPrimitive().isNumber()) {
                updatedAt = Math.max(0L, tsEl.getAsLong());
            }
            TreeMap<String, String> modVersions = new TreeMap<>();
            JsonElement mvEl = obj.get("mod_versions");
            if (mvEl != null) {
                if (!mvEl.isJsonObject() || mvEl.getAsJsonObject().size() > MAX_MODS_PER_ENTRY) {
                    return null;
                }
                for (Map.Entry<String, JsonElement> me : mvEl.getAsJsonObject().entrySet()) {
                    if (!modCaps.containsKey(me.getKey())
                        || !me.getValue().isJsonPrimitive()
                        || !me.getValue().getAsJsonPrimitive().isString()) {
                        return null;
                    }
                    String v = me.getValue().getAsString();
                    if (!PackSyncCodec.isValidSemVer(v)) {
                        return null;
                    }
                    modVersions.put(me.getKey(), v);
                }
            }
            TreeMap<String, String> modBlake3 = new TreeMap<>();
            JsonElement mbEl = obj.get("mod_blake3");
            if (mbEl != null) {
                if (!mbEl.isJsonObject() || mbEl.getAsJsonObject().size() > MAX_MODS_PER_ENTRY) {
                    return null;
                }
                for (Map.Entry<String, JsonElement> me : mbEl.getAsJsonObject().entrySet()) {
                    if (!modCaps.containsKey(me.getKey())
                        || !me.getValue().isJsonPrimitive()
                        || !me.getValue().getAsJsonPrimitive().isString()) {
                        return null;
                    }
                    String b3 = me.getValue().getAsString().toLowerCase(Locale.ROOT);
                    if (!Mc264DataClotTransfer.isLowerHex64(b3)) {
                        return null;
                    }
                    modBlake3.put(me.getKey(), b3);
                }
            }
            return new TrustRecord(
                key, reqHash, canonHash, approvedCaps, modCaps, modVersions, modBlake3, keepClient, updatedAt
            );
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void writeAllLocked(Map<String, TrustRecord> all) throws IOException {
        Path parent = filePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (Files.isSymbolicLink(filePath)) {
            throw new IOException("Refusing to overwrite symlink at " + filePath);
        }
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA_VERSION);
        JsonObject servers = new JsonObject();
        for (Map.Entry<String, TrustRecord> entry : all.entrySet()) {
            TrustRecord r = entry.getValue();
            JsonObject obj = new JsonObject();
            obj.addProperty("required_pack_hash", String.format(Locale.ROOT, "%016x", r.requiredPackHash()));
            obj.addProperty("canonical_content_hash", String.format(Locale.ROOT, "%016x", r.canonicalContentHash()));
            obj.addProperty("approved_caps_mask_hex", formatHexMask(r.approvedCapsMask()));
            JsonObject mc = new JsonObject();
            for (Map.Entry<String, Long> me : r.modCapsMasks().entrySet()) {
                mc.addProperty(me.getKey(), formatHexMask(me.getValue().longValue()));
            }
            obj.add("mod_caps", mc);
            if (!r.modVersions().isEmpty()) {
                JsonObject mv = new JsonObject();
                for (Map.Entry<String, String> me : r.modVersions().entrySet()) {
                    mv.addProperty(me.getKey(), me.getValue());
                }
                obj.add("mod_versions", mv);
            }
            if (!r.modBlake3().isEmpty()) {
                JsonObject mb = new JsonObject();
                for (Map.Entry<String, String> me : r.modBlake3().entrySet()) {
                    mb.addProperty(me.getKey(), me.getValue());
                }
                obj.add("mod_blake3", mb);
            }
            obj.addProperty("keep_client_only_mods", r.keepClientOnlyMods());
            obj.addProperty("updated_at_ms", r.updatedAtEpochMs());
            servers.add(entry.getKey(), obj);
        }
        root.add("servers", servers);
        byte[] bytes = (GSON.toJson(root) + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE_BYTES) {
            throw new IOException("trusted-servers.json exceeds " + MAX_FILE_BYTES + " bytes");
        }
        String tmpName = REL_FILE_NAME + "." + ProcessHandle.current().pid() + "." + TMP_SEQ.incrementAndGet() + ".tmp";
        Path tmp = parent != null ? parent.resolve(tmpName) : Path.of(tmpName);
        boolean created = false;
        boolean moved = false;
        try {
            Files.write(tmp, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            created = true;
            try {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, filePath, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (created && !moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort cleanup of uncommitted temp file.
                }
            }
        }
    }

    private static boolean isExactSchemaVersion(JsonElement el, int expected) {
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return false;
        }
        // Reject non-integer JSON numbers such as 1.5, 1.0, or 1e0.
        String raw = el.getAsJsonPrimitive().getAsString();
        return Integer.toString(expected).equals(raw);
    }

    private static String getString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        return el.getAsString();
    }

    private static int parsePortStrict(String s) {
        if (s.isEmpty() || s.length() > 5) {
            return -1;
        }
        int val = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            val = val * 10 + (c - '0');
        }
        return (val >= 1 && val <= 65535) ? val : -1;
    }

    private static boolean isValidHostName(String host) {
        if (host.isEmpty() || host.length() > 253 || host.startsWith(".") || host.contains("..")) {
            return false;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '-' || c == '.' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidIpv6Literal(String host) {
        if (host.length() < 2 || host.length() > 64 || host.indexOf(':') < 0) {
            return false;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'f')
                || c == ':' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private void warn(String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }
}