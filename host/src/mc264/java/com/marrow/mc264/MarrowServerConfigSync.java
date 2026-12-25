package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.PackSyncCodec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-side {@code marrow:cfg_sync} ({@code MCS1}) config-overlay reader, diff encoder, and
 * broadcaster.
 *
 * <p>Reads optional {@code <serverDir>/config/marrow-server-sync.bcfg} (strict
 * {@code <server_mod_id>.<subkey>} allowlist; when absent, defaults to all non-secret keys in
 * {@code config/<mod_id>.bcfg} for mounted server mods), enforces the exact
 * {@code packages/runtime/cfg_overlay.blood} firewall and bounds, emits {@code SNAPSHOT} frames
 * ({@code <= 1 MiB}) during {@code CONFIGURATION} after {@code READY}, and emits {@code DELTA}
 * frames ({@code <= 256 KiB} each, with {@code FIRE_RELOAD} on the final frame only) on reload.
 *
 * <p>Server-safe: zero {@code net.minecraft.client.*} references.
 */
public final class MarrowServerConfigSync {
    public static final String ALLOWLIST_FILE_NAME = "marrow-server-sync.bcfg";
    public static final String CTL_CFG_SERVER_APPLY = "marrow.ctl.cfg.server_apply";
    public static final String CTL_CFG_SERVER_CLEAR = "marrow.ctl.cfg.server_clear";
    public static final String CTL_CFG_RELOAD_LOCAL = "marrow.ctl.cfg.reload_local";

    public static final int MAX_BCFG_FILE_BYTES = 1_048_576;
    public static final int MAX_MOD_ID_BYTES = 64;
    public static final int MAX_KEY_DEPTH = 64;
    public static final int MAX_ENTRIES_PER_MOD = 1_024;
    public static final int MAX_ALLOWLIST_RULES = 4_096;
    /** Little-endian FourCC {@code "MCFG"} for the {@code client_config} subtable in {@code SECT_BIN_TABLES}. */
    public static final int FOURCC_MCFG = 0x4746_434D;
    /** Supported {@code MCFG} subtable format version (mirrors {@code wire.MCFG_FORMAT_VERSION}). */
    public static final int MCFG_FORMAT_VERSION = 1;
    /** Fixed header size in bytes of an {@code MCFG} v1 subtable. */
    public static final int MCFG_HEADER_BYTES = 12;
    /** Maximum accepted {@code MCFG} v1 subtable payload size (1 MiB). */
    public static final int MCFG_MAX_BYTES = 1_048_576;
    /** Maximum distinct mods in one {@code MCFG} v1 subtable. */
    public static final int MCFG_MAX_MODS = 1_024;
    /** Maximum total keys across one {@code MCFG} v1 subtable. */
    public static final int MCFG_MAX_TOTAL_KEYS = 8_192;
    /** Maximum UTF-8 byte length of an unprefixed {@code client_config} key in {@code MCFG} v1. */
    public static final int MCFG_MAX_KEY_BYTES = 1_024;

    private static final Set<String> DENIED_MOD_IDS = Set.of(
        "marrow", "ui", "shader", "hud", "agent", "bloodstream", "vessel",
        "dev", "fuzz", "runtime", "host", "game_dir", "world_dir", "clot_path",
        "marrow-server-sync"
    );
    private static final Set<String> SHARED_EPHEMERAL_UI_KEYS = Set.of(
        "jei.open_category", "jei.show_recipes", "jei.show_uses", "jei.search"
    );
    private static final Set<String> WINDOWS_RESERVED = Set.of(
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"
    );
    private static final Set<String> SECRET_TOKENS = Set.of(
        "secret", "secrets", "token", "tokens", "password", "passwords", "passwd",
        "passphrase", "pwd", "apikey", "privatekey", "privkey", "credential",
        "credentials", "webhook", "webhooks", "rcon", "cookie", "cookies",
        "jwt", "bearer", "auth", "oauth", "keystore", "dsn", "jdbc", "pem",
        "salt", "seed"
    );
    private static final String[] SECRET_COMPACT_PHRASES = {
        "secret", "password", "passwd", "passphrase", "apikey", "privatekey",
        "privkey", "accesstoken", "authtoken", "refreshtoken", "sessiontoken",
        "bottoken", "apitoken", "dbpass", "signingkey", "encryptionkey",
        "masterkey", "hmackey", "licensekey", "keystore", "databaseurl",
        "dburl", "connectionstring", "webhook", "credential", "oauth", "jdbc"
    };

    /** Parsed {@code config/marrow-server-sync.bcfg} policy. */
    public record AllowlistPolicy(
        boolean explicit,
        boolean enabled,
        Set<String> exactAllow,
        Set<String> wildcardMods,
        Set<String> exactDeny,
        Set<String> denyMods,
        int ignoredRules
    ) {
        public static final AllowlistPolicy DEFAULT_ALL_NON_SECRET = new AllowlistPolicy(
            false, true, Set.of(), Set.of(), Set.of(), Set.of(), 0
        );

        public AllowlistPolicy {
            exactAllow = exactAllow != null ? Set.copyOf(exactAllow) : Set.of();
            wildcardMods = wildcardMods != null ? Set.copyOf(wildcardMods) : Set.of();
            exactDeny = exactDeny != null ? Set.copyOf(exactDeny) : Set.of();
            denyMods = denyMods != null ? Set.copyOf(denyMods) : Set.of();
        }

        /** Returns {@code true} when {@code modId.subkey} is permitted by this policy. */
        public boolean allows(String modId, String subkey) {
            if (!enabled) {
                return false;
            }
            String scoped = modId + "." + subkey;
            if (exactDeny.contains(scoped) || denyMods.contains(modId)) {
                return false;
            }
            if (!explicit) {
                return !isSecretSubkey(subkey);
            }
            if (exactAllow.contains(scoped)) {
                return true;
            }
            return wildcardMods.contains(modId) && !isSecretSubkey(subkey);
        }
    }

    /** Outcome of reloading server-synced config files and computing {@code MCS1} {@code DELTA} frames. */
    public record ReloadResult(
        int generation,
        int localReloadedFiles,
        int totalKeys,
        int setCount,
        int unsetCount,
        int skippedCount,
        int recipients,
        List<byte[]> deltaFrames
    ) {
        public ReloadResult {
            deltaFrames = deltaFrames != null ? List.copyOf(deltaFrames) : List.of();
        }
    }

    private final HostDiagRing diag;
    private boolean loaded;
    private int generation;
    private TreeMap<String, String> lastSnapshot = new TreeMap<>();

    public MarrowServerConfigSync() {
        this(null);
    }

    public MarrowServerConfigSync(HostDiagRing diag) {
        this.diag = diag;
    }

    /**
     * Convenience entrypoint for server commands (such as {@code /marrow config reload}):
     * reloads local server {@code config/<mod>.bcfg} files and broadcasts any {@code MCS1}
     * {@code DELTA} frames to connected remote players.
     */
    public static ReloadResult reloadAndBroadcast(MinecraftServer server) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || server == null) {
            return new ReloadResult(0, 0, 0, 0, 0, 0, 0, List.of());
        }
        return ad.reloadAndBroadcastServerConfig(server);
    }

    /** Reloads local runtime configs, recomputes the synced overlay, and broadcasts {@code DELTA} frames. */
    public ReloadResult reloadAndBroadcast(
        MinecraftServer server,
        HostCoreRuntime runtime,
        Set<String> serverModIds
    ) {
        Mc264Adapter ad = Mc264Adapter.active();
        Predicate<ServerPlayer> isLocal = ad != null
            ? p -> ad.packSync().isMemoryListener(p.connection)
            : p -> false;
        return reloadAndBroadcast(server, runtime, serverModIds, isLocal);
    }

    /**
     * Reloads local runtime configs, recomputes the synced overlay, and broadcasts {@code DELTA}
     * frames to remote players (skipping any player matching {@code isLocalPlayer}).
     */
    public ReloadResult reloadAndBroadcast(
        MinecraftServer server,
        HostCoreRuntime runtime,
        Set<String> serverModIds,
        Predicate<ServerPlayer> isLocalPlayer
    ) {
        Set<String> excluded = runtime != null
            ? Mc264PackSync.collectClientConfigKeys(runtime.mountedClotPaths())
            : Set.of();
        return reloadAndBroadcast(server, runtime, serverModIds, excluded, isLocalPlayer);
    }

    /**
     * Reloads local runtime configs, recomputes the synced overlay excluding declared
     * {@code client_config} keys ({@code <mod_id>.<subkey>}), and broadcasts {@code DELTA}
     * frames to remote players (skipping any player matching {@code isLocalPlayer}).
     */
    public ReloadResult reloadAndBroadcast(
        MinecraftServer server,
        HostCoreRuntime runtime,
        Set<String> serverModIds,
        Set<String> excludedClientKeys,
        Predicate<ServerPlayer> isLocalPlayer
    ) {
        Objects.requireNonNull(server, "server");
        int localReloaded = 0;
        if (runtime != null && runtime.isInitialized() && !runtime.isShutdown()) {
            int rc = runtime.setControl(CTL_CFG_RELOAD_LOCAL, "");
            if (rc >= 0) {
                localReloaded = rc;
            } else {
                warn("CFG_RELOAD_LOCAL_FAIL", "marrow.ctl.cfg.reload_local returned rc=" + rc);
            }
        }
        Path serverDir = server.getServerDirectory();
        if (serverDir == null && runtime != null) {
            serverDir = runtime.gameDir();
        }
        ReloadResult diff = reload(serverDir, serverModIds, excludedClientKeys, localReloaded);
        if (diff.deltaFrames().isEmpty()) {
            return diff;
        }
        // Unpublished integrated singleplayer has zero remote players.
        if (!server.isDedicatedServer() && !server.isPublished()) {
            return diff;
        }
        int sentPlayers = 0;
        if (server.getPlayerList() != null) {
            var type = MarrowPayload.typeFor(PackSyncCodec.CHANNEL_CFG_SYNC);
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player == null || player.connection == null) {
                    continue;
                }
                if (isLocalPlayer != null && isLocalPlayer.test(player)) {
                    continue;
                }
                for (byte[] frame : diff.deltaFrames()) {
                    player.connection.send(new ClientboundCustomPayloadPacket(new MarrowPayload(type, frame)));
                }
                sentPlayers++;
            }
        }
        return new ReloadResult(
            diff.generation(),
            diff.localReloadedFiles(),
            diff.totalKeys(),
            diff.setCount(),
            diff.unsetCount(),
            diff.skippedCount(),
            sentPlayers,
            diff.deltaFrames()
        );
    }

    /**
     * Returns an encoded {@code MCS1} {@code SNAPSHOT} frame ({@code <= 1 MiB}) reflecting the
     * current synced server config overlay, loading from disk on first call.
     */
    public synchronized byte[] buildSnapshotFrame(Path serverDir, Set<String> serverModIds, boolean fireReload) {
        return buildSnapshotFrame(serverDir, serverModIds, Set.of(), fireReload);
    }

    /**
     * Returns an encoded {@code MCS1} {@code SNAPSHOT} frame ({@code <= 1 MiB}) reflecting the
     * current synced server config overlay, excluding any scoped {@code client_config} keys in
     * {@code excludedClientKeys} (even if explicitly listed in {@code marrow-server-sync.bcfg}).
     */
    public synchronized byte[] buildSnapshotFrame(
        Path serverDir,
        Set<String> serverModIds,
        Set<String> excludedClientKeys,
        boolean fireReload
    ) {
        if (!loaded) {
            int[] skipped = new int[1];
            this.lastSnapshot = readSyncedOverlay(serverDir, serverModIds, excludedClientKeys, skipped);
            this.generation = 1;
            this.loaded = true;
        }
        List<PackSyncCodec.Mcs1Entry> sets = new ArrayList<>(lastSnapshot.size());
        for (Map.Entry<String, String> e : lastSnapshot.entrySet()) {
            if (excludedClientKeys != null && excludedClientKeys.contains(e.getKey())) {
                continue;
            }
            sets.add(new PackSyncCodec.Mcs1Entry(e.getKey(), e.getValue()));
        }
        int flags = fireReload ? PackSyncCodec.MCS1_CFG_FLAG_FIRE_RELOAD : 0;
        return PackSyncCodec.encodeMcs1(
            PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT,
            flags,
            generation,
            sets,
            List.of()
        );
    }

    /** Re-reads synced config files from {@code serverDir} and computes bounded {@code DELTA} frames. */
    public synchronized ReloadResult reload(Path serverDir, Set<String> serverModIds) {
        return reload(serverDir, serverModIds, Set.of(), 0);
    }

    /**
     * Re-reads synced config files from {@code serverDir}, excluding scoped {@code client_config}
     * keys in {@code excludedClientKeys}, and computes bounded {@code DELTA} frames.
     */
    public synchronized ReloadResult reload(
        Path serverDir,
        Set<String> serverModIds,
        Set<String> excludedClientKeys
    ) {
        return reload(serverDir, serverModIds, excludedClientKeys, 0);
    }

    private synchronized ReloadResult reload(
        Path serverDir,
        Set<String> serverModIds,
        Set<String> excludedClientKeys,
        int localReloaded
    ) {
        int[] skipped = new int[1];
        TreeMap<String, String> next = readSyncedOverlay(serverDir, serverModIds, excludedClientKeys, skipped);
        List<PackSyncCodec.Mcs1Entry> sets = new ArrayList<>();
        List<String> unsets = new ArrayList<>();
        for (Map.Entry<String, String> e : next.entrySet()) {
            String prev = lastSnapshot.get(e.getKey());
            if (!e.getValue().equals(prev)) {
                sets.add(new PackSyncCodec.Mcs1Entry(e.getKey(), e.getValue()));
            }
        }
        for (String prevKey : lastSnapshot.keySet()) {
            if (!next.containsKey(prevKey)) {
                unsets.add(prevKey);
            }
        }
        this.loaded = true;
        if (sets.isEmpty() && unsets.isEmpty()) {
            return new ReloadResult(generation, localReloaded, next.size(), 0, 0, skipped[0], 0, List.of());
        }
        this.generation = this.generation == Integer.MAX_VALUE ? 1 : (this.generation + 1);
        this.lastSnapshot = next;
        List<byte[]> frames = encodeDeltaFrames(this.generation, sets, unsets);
        return new ReloadResult(
            generation, localReloaded, next.size(), sets.size(), unsets.size(), skipped[0], 0, frames
        );
    }

    /** Returns the current monotonic config-sync generation. */
    public synchronized int generation() {
        return generation;
    }

    /** Returns an unmodifiable copy of the last loaded overlay snapshot. */
    public synchronized Map<String, String> currentSnapshot() {
        return Collections.unmodifiableMap(new TreeMap<>(lastSnapshot));
    }

    /** Clears cached overlay state on server stop. */
    public synchronized void reset() {
        this.loaded = false;
        this.generation = 0;
        this.lastSnapshot = new TreeMap<>();
    }

    /**
     * Encodes {@code sets} and {@code unsets} into one or more {@code MCS1} {@code DELTA} frames,
     * each strictly {@code <= 256 KiB}, setting {@code FIRE_RELOAD} only on the final frame.
     */
    public static List<byte[]> encodeDeltaFrames(
        int gen,
        List<PackSyncCodec.Mcs1Entry> sets,
        List<String> unsets
    ) {
        if ((sets == null || sets.isEmpty()) && (unsets == null || unsets.isEmpty())) {
            return List.of();
        }
        List<PackSyncCodec.Mcs1Entry> allSets = sets != null ? sets : List.of();
        List<String> allUnsets = unsets != null ? unsets : List.of();
        record Batch(List<PackSyncCodec.Mcs1Entry> sets, List<String> unsets) {}
        List<Batch> batches = new ArrayList<>();
        List<PackSyncCodec.Mcs1Entry> curSets = new ArrayList<>();
        List<String> curUnsets = new ArrayList<>();
        int curBytes = PackSyncCodec.MCS1_CFG_HEADER_BYTES;

        // Emit unsets before sets so a multi-frame delta stays under the client's 1 MiB / 4096-key cap.
        for (String key : allUnsets) {
            int recLen = 2 + key.getBytes(StandardCharsets.UTF_8).length;
            if ((!curSets.isEmpty() || !curUnsets.isEmpty())
                && (curBytes + recLen > PackSyncCodec.MCS1_CFG_MAX_DELTA_BYTES
                    || curSets.size() + curUnsets.size() >= PackSyncCodec.MCS1_CFG_MAX_KEYS)) {
                batches.add(new Batch(curSets, curUnsets));
                curSets = new ArrayList<>();
                curUnsets = new ArrayList<>();
                curBytes = PackSyncCodec.MCS1_CFG_HEADER_BYTES;
            }
            curUnsets.add(key);
            curBytes += recLen;
        }
        for (PackSyncCodec.Mcs1Entry e : allSets) {
            int recLen = 4
                + e.key().getBytes(StandardCharsets.UTF_8).length
                + e.value().getBytes(StandardCharsets.UTF_8).length;
            if ((!curSets.isEmpty() || !curUnsets.isEmpty())
                && (curBytes + recLen > PackSyncCodec.MCS1_CFG_MAX_DELTA_BYTES
                    || curSets.size() + curUnsets.size() >= PackSyncCodec.MCS1_CFG_MAX_KEYS)) {
                batches.add(new Batch(curSets, curUnsets));
                curSets = new ArrayList<>();
                curUnsets = new ArrayList<>();
                curBytes = PackSyncCodec.MCS1_CFG_HEADER_BYTES;
            }
            curSets.add(e);
            curBytes += recLen;
        }
        if (!curSets.isEmpty() || !curUnsets.isEmpty()) {
            batches.add(new Batch(curSets, curUnsets));
        }
        List<byte[]> out = new ArrayList<>(batches.size());
        for (int i = 0; i < batches.size(); i++) {
            Batch b = batches.get(i);
            int flags = (i == batches.size() - 1) ? PackSyncCodec.MCS1_CFG_FLAG_FIRE_RELOAD : 0;
            out.add(PackSyncCodec.encodeMcs1(PackSyncCodec.MCS1_CFG_MSG_DELTA, flags, gen, b.sets(), b.unsets()));
        }
        return out;
    }

    /** Reads and filters {@code config/<mod_id>.bcfg} under {@code config/marrow-server-sync.bcfg}. */
    private TreeMap<String, String> readSyncedOverlay(
        Path serverDir,
        Set<String> serverModIds,
        Set<String> excludedClientKeys,
        int[] skippedOut
    ) {
        TreeMap<String, String> out = new TreeMap<>();
        if (serverDir == null || serverModIds == null || serverModIds.isEmpty()) {
            return out;
        }
        Path cfgDir = serverDir.toAbsolutePath().normalize().resolve("config");
        if (!Files.isDirectory(cfgDir, LinkOption.NOFOLLOW_LINKS)) {
            return out;
        }
        Path allowFile = cfgDir.resolve(ALLOWLIST_FILE_NAME);
        AllowlistPolicy policy = AllowlistPolicy.DEFAULT_ALL_NON_SECRET;
        if (Files.exists(allowFile, LinkOption.NOFOLLOW_LINKS)) {
            String raw = readRegularUtf8Bounded(allowFile, MAX_BCFG_FILE_BYTES);
            if (raw == null) {
                warn("CFG_SYNC_ALLOWLIST_FAIL",
                    "Could not read " + ALLOWLIST_FILE_NAME + "; failing closed with 0 synced keys.");
                return out;
            }
            policy = parseAllowlist(raw);
            skippedOut[0] += policy.ignoredRules();
            if (!policy.enabled()) {
                return out;
            }
        }
        TreeSet<String> sortedMods = new TreeSet<>();
        for (String mid : serverModIds) {
            if (isValidModCfgId(mid) && !isDeniedOverlayModId(mid)) {
                sortedMods.add(mid);
            }
        }
        int totalUtf8 = 0;
        int totalFrameBytes = PackSyncCodec.MCS1_CFG_HEADER_BYTES;
        for (String modId : sortedMods) {
            Path modFile = cfgDir.resolve(modId + ".bcfg").normalize();
            if (!modFile.startsWith(cfgDir) || !Files.exists(modFile, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String raw = readRegularUtf8Bounded(modFile, MAX_BCFG_FILE_BYTES);
            if (raw == null) {
                warn("CFG_SYNC_READ_FAIL", "Skipped unreadable or oversized config/" + modId + ".bcfg");
                skippedOut[0]++;
                continue;
            }
            Map<String, String> entries = parseBcfg(raw, MAX_ENTRIES_PER_MOD);
            for (Map.Entry<String, String> e : entries.entrySet()) {
                String subkey = e.getKey();
                String val = e.getValue();
                if (!policy.allows(modId, subkey)) {
                    continue;
                }
                String scoped = modId + "." + subkey;
                if (excludedClientKeys != null && excludedClientKeys.contains(scoped)) {
                    continue;
                }
                if (!isOverlayEntryAllowed(sortedMods, scoped, val)) {
                    skippedOut[0]++;
                    continue;
                }
                int kBytes = scoped.getBytes(StandardCharsets.UTF_8).length;
                int vBytes = val.getBytes(StandardCharsets.UTF_8).length;
                if (out.size() >= PackSyncCodec.MCS1_CFG_MAX_KEYS
                    || totalUtf8 + kBytes + vBytes > PackSyncCodec.MCS1_CFG_MAX_TOTAL_UTF8_BYTES
                    || totalFrameBytes + 4 + kBytes + vBytes > PackSyncCodec.MCS1_CFG_MAX_SNAPSHOT_BYTES) {
                    warn("CFG_SYNC_CAP", "Reached MCS1 snapshot cap; skipping remaining synced config keys.");
                    skippedOut[0]++;
                    return out;
                }
                out.put(scoped, val);
                totalUtf8 += kBytes + vBytes;
                totalFrameBytes += 4 + kBytes + vBytes;
            }
        }
        return out;
    }

    /**
     * Parses {@code config/marrow-server-sync.bcfg} into a strict {@link AllowlistPolicy}.
     *
     * <p>Supported entries:
     * <ul>
     *   <li>{@code enabled = true|false}</li>
     *   <li>{@code allow = "mod.key1, mod.key2, other.*"}</li>
     *   <li>{@code <mod_id>.<subkey> = true|false|1|0|allow|deny} (or bare {@code <mod_id>.<subkey>})</li>
     *   <li>{@code <mod_id>.* = true|false|1|0|allow|deny} (or bare {@code <mod_id>.*})</li>
     *   <li>{@code [<mod_id>]} section headers flattening {@code <subkey> = true} to {@code <mod_id>.<subkey>}</li>
     * </ul>
     */
    public static AllowlistPolicy parseAllowlist(String text) {
        if (text == null) {
            return new AllowlistPolicy(true, true, Set.of(), Set.of(), Set.of(), Set.of(), 0);
        }
        String src = stripBom(text);
        boolean enabled = true;
        HashSet<String> exactAllow = new HashSet<>();
        HashSet<String> wildcardMods = new HashSet<>();
        HashSet<String> exactDeny = new HashSet<>();
        HashSet<String> denyMods = new HashSet<>();
        int ignored = 0;
        int rules = 0;
        String section = "";
        int len = src.length();
        int pos = 0;
        while (pos < len) {
            int nl = src.indexOf('\n', pos);
            int end = nl < 0 ? len : nl;
            String line = src.substring(pos, end);
            pos = nl < 0 ? len : nl + 1;
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            line = trimAscii(line);
            if (line.isEmpty() || isCommentLine(line)) {
                continue;
            }
            if (line.charAt(0) == '[') {
                String sec = parseSectionHeader(line);
                if (sec == null) {
                    // Fail closed: ignore subsequent keys until the next valid [section] header.
                    section = null;
                    ignored++;
                } else {
                    section = sec;
                }
                continue;
            }
            if (section == null) {
                ignored++;
                continue;
            }
            int sep = findSeparator(line);
            if (sep < 0) {
                // Bare pattern line: `<mod_id>.<subkey>` or `<mod_id>.*`.
                String pattern = stripInlineComment(line);
                if (!section.isEmpty()) {
                    pattern = section + "." + pattern;
                }
                if (rules < MAX_ALLOWLIST_RULES && addRule(pattern, true, exactAllow, wildcardMods, exactDeny, denyMods)) {
                    rules++;
                } else {
                    ignored++;
                }
                continue;
            }
            String rawKey = trimAscii(line.substring(0, sep));
            String rawVal = parseBcfgValue(trimAscii(line.substring(sep + 1)));
            if (rawKey.isEmpty() || rawVal == null) {
                ignored++;
                continue;
            }
            String fullKey = section.isEmpty() ? rawKey : (section + "." + rawKey);
            if ("enabled".equals(fullKey)) {
                Boolean b = parseAllowBool(rawVal);
                if (b != null) {
                    enabled = b.booleanValue();
                } else {
                    // Fail closed on malformed `enabled = ...` (for example a typo like `flase`).
                    enabled = false;
                    ignored++;
                }
                continue;
            }
            if ("allow".equals(fullKey)) {
                for (String part : rawVal.split(",")) {
                    String pat = trimAscii(part);
                    if (pat.isEmpty()) {
                        continue;
                    }
                    if (rules < MAX_ALLOWLIST_RULES
                        && addRule(pat, true, exactAllow, wildcardMods, exactDeny, denyMods)) {
                        rules++;
                    } else {
                        ignored++;
                    }
                }
                continue;
            }
            Boolean allow = parseAllowBool(rawVal);
            if (allow == null || rules >= MAX_ALLOWLIST_RULES) {
                ignored++;
                continue;
            }
            if (addRule(fullKey, allow.booleanValue(), exactAllow, wildcardMods, exactDeny, denyMods)) {
                rules++;
            } else {
                ignored++;
            }
        }
        return new AllowlistPolicy(true, enabled, exactAllow, wildcardMods, exactDeny, denyMods, ignored);
    }

    private static boolean addRule(
        String pattern,
        boolean allow,
        Set<String> exactAllow,
        Set<String> wildcardMods,
        Set<String> exactDeny,
        Set<String> denyMods
    ) {
        if (pattern == null || pattern.isEmpty()) {
            return false;
        }
        int dot = pattern.indexOf('.');
        if (dot <= 0 || dot + 1 >= pattern.length()) {
            return false;
        }
        String modId = pattern.substring(0, dot);
        String subkey = pattern.substring(dot + 1);
        if (!isValidModCfgId(modId) || isDeniedOverlayModId(modId)) {
            return false;
        }
        if ("*".equals(subkey)) {
            if (allow) {
                wildcardMods.add(modId);
            } else {
                denyMods.add(modId);
            }
            return true;
        }
        if (pattern.getBytes(StandardCharsets.UTF_8).length > PackSyncCodec.MCS1_CFG_MAX_KEY_BYTES
            || isEphemeralSubkey(subkey)
            || SHARED_EPHEMERAL_UI_KEYS.contains(pattern)
            || SHARED_EPHEMERAL_UI_KEYS.contains(subkey)
            || !isValidModCfgKey(subkey)) {
            return false;
        }
        if (allow) {
            exactAllow.add(pattern);
        } else {
            exactDeny.add(pattern);
        }
        return true;
    }

    private static Boolean parseAllowBool(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "true", "1", "allow", "yes", "on" -> Boolean.TRUE;
            case "false", "0", "deny", "no", "off" -> Boolean.FALSE;
            default -> null;
        };
    }

    /** Lenient {@code .bcfg} parser mirroring {@code packages/core/bcfg/lib.blood}. */
    public static Map<String, String> parseBcfg(String text, int maxEntries) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (text == null || maxEntries <= 0) {
            return out;
        }
        String src = stripBom(text);
        String section = "";
        int len = src.length();
        int pos = 0;
        while (pos < len) {
            int nl = src.indexOf('\n', pos);
            int end = nl < 0 ? len : nl;
            String line = src.substring(pos, end);
            pos = nl < 0 ? len : nl + 1;
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            line = trimAscii(line);
            if (line.isEmpty() || isCommentLine(line)) {
                continue;
            }
            if (line.charAt(0) == '[') {
                section = parseSectionHeader(line);
                continue;
            }
            if (section == null) {
                continue;
            }
            int sep = findSeparator(line);
            if (sep <= 0) {
                continue;
            }
            String key = trimAscii(line.substring(0, sep));
            String val = parseBcfgValue(trimAscii(line.substring(sep + 1)));
            if (key.isEmpty() || val == null) {
                continue;
            }
            String fullKey = section.isEmpty() ? key : (section + "." + key);
            if (!out.containsKey(fullKey) && out.size() >= maxEntries) {
                continue;
            }
            out.put(fullKey, val);
        }
        return out;
    }

    /** Mirrors {@code rt_cfg_is_denied_overlay_mod_id} in {@code packages/runtime/cfg_overlay.blood}. */
    public static boolean isDeniedOverlayModId(String modId) {
        return modId == null || DENIED_MOD_IDS.contains(modId) || modId.startsWith("clot_path");
    }

    /** Mirrors {@code is_valid_mod_cfg_id} in {@code packages/runtime/state.blood}. */
    public static boolean isValidModCfgId(String modId) {
        if (modId == null || modId.isEmpty() || modId.length() > MAX_MOD_ID_BYTES || "marrow".equals(modId)) {
            return false;
        }
        for (int i = 0; i < modId.length(); i++) {
            char c = modId.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return !WINDOWS_RESERVED.contains(modId);
    }

    /** Mirrors {@code is_valid_mod_cfg_key} in {@code packages/runtime/state.blood} (capped to MCS1 key limit). */
    public static boolean isValidModCfgKey(String subkey) {
        return isValidModCfgKeyBounded(subkey, PackSyncCodec.MCS1_CFG_MAX_KEY_BYTES);
    }

    private static boolean isValidModCfgKeyBounded(String subkey, int maxBytes) {
        if (subkey == null || subkey.isEmpty()) {
            return false;
        }
        byte[] raw = subkey.getBytes(StandardCharsets.UTF_8);
        if (raw.length == 0 || raw.length > maxBytes) {
            return false;
        }
        if (raw[0] == '.' || raw[raw.length - 1] == '.') {
            return false;
        }
        boolean prevDot = false;
        int depth = 1;
        for (int i = 0; i < raw.length; i++) {
            int c = raw[i] & 0xFF;
            if (c <= 0x20 || c == 0x7F) {
                return false;
            }
            if (c == 0xEF && i + 2 < raw.length && (raw[i + 1] & 0xFF) == 0xBB && (raw[i + 2] & 0xFF) == 0xBF) {
                return false;
            }
            if (c == '=' || c == ':' || c == '"' || c == '[' || c == ']' || c == '\\' || c == '#' || c == ';') {
                return false;
            }
            if (c == '/' && i + 1 < raw.length && raw[i + 1] == '/') {
                return false;
            }
            if (c == '.') {
                if (prevDot) {
                    return false;
                }
                depth++;
                if (depth > MAX_KEY_DEPTH) {
                    return false;
                }
                prevDot = true;
            } else {
                prevDot = false;
            }
        }
        return true;
    }

    /** Mirrors {@code is_valid_mod_cfg_val} + {@code CFG_OVERLAY_MAX_VAL_BYTES}. */
    public static boolean isValidModCfgVal(String val) {
        if (val == null) {
            return false;
        }
        byte[] raw = val.getBytes(StandardCharsets.UTF_8);
        if (raw.length > PackSyncCodec.MCS1_CFG_MAX_VAL_BYTES) {
            return false;
        }
        for (byte b : raw) {
            int c = b & 0xFF;
            if ((c < 0x20 && c != '\t' && c != '\n' && c != '\r') || c == 0x7F) {
                return false;
            }
        }
        return true;
    }

    /** Mirrors {@code rt_is_ephemeral_mod_cfg_subkey} ({@code __*}). */
    public static boolean isEphemeralSubkey(String subkey) {
        return subkey != null && subkey.startsWith("__");
    }

    /**
     * Strictly decodes an {@code MCFG} v1 {@code SECT_BIN_TABLES} payload and returns the scoped
     * {@code <mod_id>.<subkey>} keys belonging to {@code allowedModIds} (the enclosing
     * {@code .clot}'s own {@code SECT_MOD_TABLE}). Returns an empty set on any malformed payload
     * (fail-closed, bounded, matching {@code manifest.decode_mcfg_v1}).
     */
    public static Set<String> decodeMcfgScopedKeys(byte[] raw, Set<String> allowedModIds) {
        if (raw == null || raw.length < MCFG_HEADER_BYTES || raw.length > MCFG_MAX_BYTES) {
            return Set.of();
        }
        if (allowedModIds == null || allowedModIds.isEmpty()) {
            return Set.of();
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt() != FOURCC_MCFG) {
            return Set.of();
        }
        int ver = bb.getShort() & 0xFFFF;
        int rsv = bb.getShort() & 0xFFFF;
        if (ver != MCFG_FORMAT_VERSION || rsv != 0) {
            return Set.of();
        }
        long modCount = Integer.toUnsignedLong(bb.getInt());
        if (modCount > MCFG_MAX_MODS || modCount * 8L > bb.remaining()) {
            return Set.of();
        }
        var decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        HashSet<String> seenMods = new HashSet<>();
        HashSet<String> out = new HashSet<>();
        int totalKeys = 0;
        for (int mi = 0; mi < (int) modCount; mi++) {
            if (bb.remaining() < 2) {
                return Set.of();
            }
            int idLen = bb.getShort() & 0xFFFF;
            if (idLen == 0 || idLen > MAX_MOD_ID_BYTES || idLen > bb.remaining()) {
                return Set.of();
            }
            int idPos = bb.position();
            bb.position(idPos + idLen);
            final String modId;
            try {
                decoder.reset();
                modId = decoder.decode(ByteBuffer.wrap(raw, idPos, idLen)).toString();
            } catch (CharacterCodingException e) {
                return Set.of();
            }
            if (!isValidModCfgId(modId) || !seenMods.add(modId)) {
                return Set.of();
            }
            if (bb.remaining() < 2) {
                return Set.of();
            }
            int keyCount = bb.getShort() & 0xFFFF;
            if (keyCount == 0 || keyCount > MAX_ENTRIES_PER_MOD
                || keyCount > MCFG_MAX_TOTAL_KEYS - totalKeys
                || keyCount * 3L > bb.remaining()) {
                return Set.of();
            }
            boolean keepMod = allowedModIds.contains(modId) && !isDeniedOverlayModId(modId);
            HashSet<String> seenKeys = new HashSet<>();
            for (int ki = 0; ki < keyCount; ki++) {
                if (bb.remaining() < 2) {
                    return Set.of();
                }
                int kLen = bb.getShort() & 0xFFFF;
                if (kLen == 0 || kLen > MCFG_MAX_KEY_BYTES || kLen > bb.remaining()) {
                    return Set.of();
                }
                int kPos = bb.position();
                bb.position(kPos + kLen);
                final String key;
                try {
                    decoder.reset();
                    key = decoder.decode(ByteBuffer.wrap(raw, kPos, kLen)).toString();
                } catch (CharacterCodingException e) {
                    return Set.of();
                }
                String scoped = modId + "." + key;
                if (isEphemeralSubkey(key)
                    || SHARED_EPHEMERAL_UI_KEYS.contains(key)
                    || SHARED_EPHEMERAL_UI_KEYS.contains(scoped)
                    || !isValidModCfgKeyBounded(key, MCFG_MAX_KEY_BYTES)
                    || !seenKeys.add(key)) {
                    return Set.of();
                }
                if (keepMod) {
                    out.add(scoped);
                }
            }
            totalKeys += keyCount;
        }
        if (bb.hasRemaining()) {
            return Set.of();
        }
        return Set.copyOf(out);
    }

    /**
     * Returns {@code true} when {@code subkey} looks like a secret, credential, connection string,
     * or local filesystem path key (splitting on {@code .}, {@code _}, {@code -}, and camelCase).
     */
    public static boolean isSecretSubkey(String subkey) {
        if (subkey == null || subkey.isEmpty()) {
            return false;
        }
        List<String> tokens = splitSubkeyTokens(subkey);
        if (tokens.isEmpty()) {
            return false;
        }
        StringBuilder compact = new StringBuilder(subkey.length());
        for (String tok : tokens) {
            if (SECRET_TOKENS.contains(tok)) {
                return true;
            }
            compact.append(tok);
        }
        String last = tokens.get(tokens.size() - 1);
        if ("path".equals(last) || "dir".equals(last)) {
            return true;
        }
        String compactStr = compact.toString();
        for (String phrase : SECRET_COMPACT_PHRASES) {
            if (compactStr.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitSubkeyTokens(String subkey) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int n = subkey.length();
        for (int i = 0; i < n; i++) {
            char c = subkey.charAt(i);
            if (c == '.' || c == '_' || c == '-' || c == '/') {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                continue;
            }
            if (cur.length() > 0 && Character.isUpperCase(c)) {
                char prev = subkey.charAt(i - 1);
                boolean lowerOrDigitToUpper = Character.isLowerCase(prev) || Character.isDigit(prev);
                boolean acronymEnd = Character.isUpperCase(prev)
                    && i + 1 < n && Character.isLowerCase(subkey.charAt(i + 1));
                if (lowerOrDigitToUpper || acronymEnd) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            }
            cur.append(Character.toLowerCase(c));
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    /** Mirrors {@code rt_cfg_overlay_entry_allowed} in {@code packages/runtime/cfg_overlay.blood}. */
    public static boolean isOverlayEntryAllowed(Set<String> serverModIds, String scopedKey, String val) {
        if (serverModIds == null || scopedKey == null || !isValidModCfgVal(val)) {
            return false;
        }
        byte[] kb = scopedKey.getBytes(StandardCharsets.UTF_8);
        if (kb.length == 0 || kb.length > PackSyncCodec.MCS1_CFG_MAX_KEY_BYTES) {
            return false;
        }
        if (SHARED_EPHEMERAL_UI_KEYS.contains(scopedKey)) {
            return false;
        }
        int dot = scopedKey.indexOf('.');
        if (dot <= 0 || dot + 1 >= scopedKey.length()) {
            return false;
        }
        String modId = scopedKey.substring(0, dot);
        String subkey = scopedKey.substring(dot + 1);
        if (isDeniedOverlayModId(modId) || !isValidModCfgId(modId) || !serverModIds.contains(modId)) {
            return false;
        }
        if (isEphemeralSubkey(subkey) || SHARED_EPHEMERAL_UI_KEYS.contains(subkey)) {
            return false;
        }
        return isValidModCfgKey(subkey);
    }

    static String readRegularUtf8Bounded(Path path, int maxBytes) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            long size = Files.size(path);
            if (size < 0L || size > maxBytes) {
                return null;
            }
            byte[] raw = Files.readAllBytes(path);
            if (raw.length > maxBytes) {
                return null;
            }
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString();
        } catch (CharacterCodingException e) {
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    private static String stripBom(String s) {
        return !s.isEmpty() && s.charAt(0) == '\uFEFF' ? s.substring(1) : s;
    }

    private static String trimAscii(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && (s.charAt(a) == ' ' || s.charAt(a) == '\t')) {
            a++;
        }
        while (b > a && (s.charAt(b - 1) == ' ' || s.charAt(b - 1) == '\t')) {
            b--;
        }
        return (a == 0 && b == s.length()) ? s : s.substring(a, b);
    }

    private static boolean isCommentLine(String s) {
        char c = s.charAt(0);
        return c == '#' || c == ';' || (c == '/' && s.length() >= 2 && s.charAt(1) == '/');
    }

    private static String parseSectionHeader(String line) {
        int close = line.indexOf(']');
        if (close < 1) {
            return null;
        }
        String rest = trimAscii(line.substring(close + 1));
        if (!rest.isEmpty() && !isCommentLine(rest)) {
            return null;
        }
        String name = trimAscii(line.substring(1, close));
        if (name.isEmpty()) {
            return "";
        }
        return isValidModCfgKey(name) ? name : null;
    }

    private static int findSeparator(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '=' || c == ':') {
                return i;
            }
        }
        return -1;
    }

    private static String stripInlineComment(String s) {
        for (int i = 1; i < s.length(); i++) {
            char prev = s.charAt(i - 1);
            if (prev != ' ' && prev != '\t') {
                continue;
            }
            char c = s.charAt(i);
            if (c == '#' || c == ';' || (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/')) {
                return trimAscii(s.substring(0, i));
            }
        }
        return trimAscii(s);
    }

    private static String parseBcfgValue(String raw) {
        if (raw.isEmpty()) {
            return "";
        }
        if (raw.charAt(0) != '"') {
            return stripInlineComment(raw);
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 1; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"') {
                String trailing = trimAscii(raw.substring(i + 1));
                if (!trailing.isEmpty() && !isCommentLine(trailing)) {
                    return null;
                }
                return sb.toString();
            }
            if (c == '\\') {
                if (i + 1 >= raw.length()) {
                    return null;
                }
                char esc = raw.charAt(++i);
                switch (esc) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    default -> {
                        return null;
                    }
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private void warn(String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }
}