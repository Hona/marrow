package com.marrow.mc264;

import java.util.Objects;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Typed Minecraft {@code 26.4.1} custom-payload carrier for Marrow mod network channels.
 *
 * @param type registered channel payload type
 * @param data raw payload bytes (bounded by {@link #MAX_PAYLOAD_BYTES})
 */
public record MarrowPayload(Type<MarrowPayload> type, byte[] data) implements CustomPacketPayload {
    /** Matches Minecraft 26.4.1 {@code ClientboundCustomPayloadPacket.MAX_PAYLOAD_SIZE} (1 MiB). */
    public static final int MAX_PAYLOAD_BYTES = 1024 * 1024;
    /** Matches Minecraft 26.4.1 {@code ServerboundCustomPayloadPacket.MAX_PAYLOAD_SIZE} (32,767 B). */
    public static final int MAX_C2S_PAYLOAD_BYTES = 32_767;

    public MarrowPayload {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(data, "data");
        if (data.length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Payload exceeds " + MAX_PAYLOAD_BYTES + " bytes: " + data.length);
        }
    }

    /** Creates a {@link Type} for a namespaced channel ID such as {@code "marrow:net"}. */
    public static Type<MarrowPayload> typeFor(String channelId) {
        return new Type<>(Identifier.parse(channelId));
    }

    /** Creates a bounded {@link StreamCodec} reading and writing the remaining payload bytes. */
    public static StreamCodec<FriendlyByteBuf, MarrowPayload> codecFor(Type<MarrowPayload> type) {
        Objects.requireNonNull(type, "type");
        return CustomPacketPayload.codec(
            (payload, buf) -> buf.writeBytes(payload.data()),
            buf -> {
                int len = buf.readableBytes();
                if (len > MAX_PAYLOAD_BYTES) {
                    throw new IllegalArgumentException("Incoming payload exceeds " + MAX_PAYLOAD_BYTES + " bytes: " + len);
                }
                byte[] bytes = new byte[len];
                buf.readBytes(bytes);
                return new MarrowPayload(type, bytes);
            }
        );
    }
}
