package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;

/**
 * Text commands of the client command ring: a chat line the local player says
 * ({@link HostAbi#CMD_CHAT} with {@code flags == 0}) and a clipboard write
 * ({@link HostAbi#CMD_CLIPBOARD} with {@code op == 1}).
 */
public final class ClientText {
    private static final int CLIPBOARD_HEADER_BYTES = 4;
    private static final int CLIPBOARD_OP_WRITE = 1;

    /** What the game does with the text, on the client thread. */
    public interface Game {
        /** Whether there is a player with a server connection to speak through. */
        boolean connected();

        /** Sends a chat message as the local player. */
        void chat(String message);

        /** Sends a command, without its leading slash, as the local player. */
        void command(String command);

        /** Replaces the text of the system clipboard. */
        void clipboard(String text);
    }

    private ClientText() {}

    /** Delivers one record to {@code game}; returns {@code false} when it is not one of the two handled here. */
    public static boolean deliver(
        int opcode, int flags, byte[] payload, int offset, int length, Game game, HostDiagRing diag
    ) {
        if (payload == null || offset < 0 || length < 0 || offset > payload.length - length) {
            return false;
        }
        if (opcode == HostAbi.CMD_CHAT && flags == 0) {
            say(new String(payload, offset, length, StandardCharsets.UTF_8), game, diag);
            return true;
        }
        if (opcode == HostAbi.CMD_CLIPBOARD && length >= CLIPBOARD_HEADER_BYTES
            && payload[offset] == CLIPBOARD_OP_WRITE) {
            game.clipboard(new String(
                payload, offset + CLIPBOARD_HEADER_BYTES, length - CLIPBOARD_HEADER_BYTES, StandardCharsets.UTF_8
            ));
            return true;
        }
        return false;
    }

    /** A line as typed into the chat box: spaces collapsed, then a leading {@code /} makes it a command. */
    private static void say(String text, Game game, HostDiagRing diag) {
        StringBuilder line = new StringBuilder(text.length());
        boolean space = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '\u00a0') {
                space = line.length() > 0;
                continue;
            }
            // The server disconnects a player who sends one of these (StringUtil.isAllowedChatCharacter).
            if (c == '\u00a7' || c < ' ' || c == 127) {
                diag.warn("CHAT_BAD_CHARACTER", "Dropped a chat line with a character the server refuses");
                return;
            }
            if (space) {
                line.append(' ');
                space = false;
            }
            line.append(c);
        }
        if (line.isEmpty() || line.toString().equals("/")) {
            return;
        }
        if (!game.connected()) {
            diag.warn("CHAT_NOT_CONNECTED", "Dropped a chat line: not connected to a server");
            return;
        }
        if (line.charAt(0) == '/') {
            game.command(line.substring(1));
        } else {
            game.chat(line.toString());
        }
    }
}
