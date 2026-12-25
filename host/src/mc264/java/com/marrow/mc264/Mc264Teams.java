package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.TeamColor;

/**
 * Dedicated-server-safe handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_TEAM}
 * ({@code WorldRead.player_team}). Delegates client-thread lookups to
 * {@link Mc264TeamsClient} only when not running on a dedicated server.
 */
final class Mc264Teams {
    private static final int[] LEGACY_RGB = {
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA,
        0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
        0x555555, 0x5555FF, 0x55FF55, 0x55FFFF,
        0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
    };
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static final int ST_OBFUSCATED = 1;
    private static final int ST_BOLD = 1 << 1;
    private static final int ST_STRIKETHROUGH = 1 << 2;
    private static final int ST_UNDERLINE = 1 << 3;
    private static final int ST_ITALIC = 1 << 4;

    private Mc264Teams() {}

    static int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != 16 || out == null || outCap < PlayerOpsCodec.PLAYER_TEAM_HDR_BYTES) {
            return -1;
        }
        long hi = PlayerOpsCodec.le64(in, 0);
        long lo = PlayerOpsCodec.le64(in, 8);
        if (hi == 0L && lo == 0L) {
            return 0;
        }
        UUID uuid = new UUID(hi, lo);
        if (srv != null && srv.isSameThread()) {
            if (srv.getPlayerList() == null) {
                return -1;
            }
            ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
            if (sp == null) {
                return 0;
            }
            PlayerTeam team = sp.getTeam();
            Component formatted = PlayerTeam.formatNameForTeam(team, Component.literal(sp.getScoreboardName()));
            return encode(team, formatted, out, outCap);
        }
        if (adapter == null) {
            return -1;
        }
        HostCoreRuntime rt = adapter.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            return -1;
        }
        return Mc264TeamsClient.queryClient(adapter, uuid, out, outCap);
    }

    static int encode(PlayerTeam team, Component formatted, byte[] out, int outCap) {
        int flags = PlayerOpsCodec.PLAYER_TEAM_FLAG_ONLINE;
        String teamName = "";
        String prefix = "";
        String suffix = "";
        int colorRgb = 0x00FF_FFFF;
        if (team != null) {
            flags |= PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_TEAM;
            String rawName = team.getName();
            teamName = rawName != null ? rawName : "";
            prefix = encodeFormatted(team.getPlayerPrefix(), PlayerOpsCodec.PLAYER_TEAM_MAX_PREFIX_BYTES);
            suffix = encodeFormatted(team.getPlayerSuffix(), PlayerOpsCodec.PLAYER_TEAM_MAX_SUFFIX_BYTES);
            Optional<TeamColor> col = team.getColor();
            if (col != null && col.isPresent()) {
                colorRgb = col.get().rgb() & 0x00FF_FFFF;
                flags |= PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_COLOR;
            }
            if (team.isAllowFriendlyFire()) {
                flags |= PlayerOpsCodec.PLAYER_TEAM_FLAG_ALLOW_FRIENDLY_FIRE;
            }
        }
        String fmtStr = encodeFormatted(formatted, PlayerOpsCodec.PLAYER_TEAM_MAX_FORMATTED_BYTES);
        long teamHash = (team != null) ? Xxh64.hash(teamName) : 0L;
        return PlayerOpsCodec.encodePlayerTeam(out, 0, outCap, teamHash, colorRgb, flags, teamName, prefix, suffix, fmtStr);
    }

    /**
     * Converts a {@link Component} into legacy {@code §0..§f}/{@code §k..§o}/{@code §r} and
     * {@code §#RRGGBB} codes compatible with {@link Mc264HudPhases#parseFormattedText} and
     * {@code GLYPH_FLAG_RICH}, emitting the opening run's color/style when non-default.
     */
    static String encodeFormatted(Component comp, int maxChars) {
        if (comp == null || maxChars <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int[] prevColor = new int[] { -1 };
        int[] prevStyle = new int[] { 0 };
        comp.visitWithoutResult((style, text) -> {
            if (text == null || text.isEmpty()) {
                return Optional.empty();
            }
            TextColor tc = style.getColor();
            int rgb = tc != null ? (tc.getValue() & 0x00FF_FFFF) : -1;
            int sf = styleBits(style);
            if (rgb != prevColor[0] || sf != prevStyle[0]) {
                if (rgb != prevColor[0] || (prevStyle[0] & ~sf) != 0) {
                    if (rgb < 0) {
                        sb.append("\u00A7r");
                    } else {
                        appendColorCode(sb, rgb);
                    }
                    appendStyleCodes(sb, sf);
                } else {
                    appendStyleCodes(sb, sf & ~prevStyle[0]);
                }
                prevColor[0] = rgb;
                prevStyle[0] = sf;
            }
            sb.append(text);
            return sb.length() >= maxChars ? Optional.of(Unit.INSTANCE) : Optional.empty();
        }, Style.EMPTY);
        return sb.toString();
    }

    private static int styleBits(Style s) {
        int f = 0;
        if (s.isObfuscated()) f |= ST_OBFUSCATED;
        if (s.isBold()) f |= ST_BOLD;
        if (s.isStrikethrough()) f |= ST_STRIKETHROUGH;
        if (s.isUnderlined()) f |= ST_UNDERLINE;
        if (s.isItalic()) f |= ST_ITALIC;
        return f;
    }

    private static void appendColorCode(StringBuilder sb, int rgb) {
        for (int i = 0; i < LEGACY_RGB.length; i++) {
            if (LEGACY_RGB[i] == rgb) {
                sb.append('\u00A7').append(Character.toLowerCase(HEX[i]));
                return;
            }
        }
        sb.append("\u00A7#");
        for (int shift = 20; shift >= 0; shift -= 4) {
            sb.append(HEX[(rgb >>> shift) & 0xF]);
        }
    }

    private static void appendStyleCodes(StringBuilder sb, int sf) {
        if ((sf & ST_OBFUSCATED) != 0) sb.append("\u00A7k");
        if ((sf & ST_BOLD) != 0) sb.append("\u00A7l");
        if ((sf & ST_STRIKETHROUGH) != 0) sb.append("\u00A7m");
        if ((sf & ST_UNDERLINE) != 0) sb.append("\u00A7n");
        if ((sf & ST_ITALIC) != 0) sb.append("\u00A7o");
    }
}