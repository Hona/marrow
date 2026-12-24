package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Tells the runtime what is around each player and how acts went: {@code SNS1} batches on the entity
 * mirror ring (see {@code world_mirror/senses.blood}). For one thread; allocates once.
 */
final class SenseFeed {
    static final int KIND_RESET = 254;
    private static final int KIND_AROUND = 253;
    private static final int MAGIC = 0x31534E53;
    private static final int HEADER = 16;
    private static final int RECORD = 64;
    private static final int MOST_RECORDS = 1000;

    private final byte[] bytes = new byte[HEADER + MOST_RECORDS * RECORD];
    private final ByteBuffer out = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    private int records;
    private int kept;

    /** Adds a piece of news. It stays until the runtime has it. */
    void news(long entity, int number, int id, int kind, int refusal, int hits, int kills, float amount, Vec3 at, float guard) {
        Vec3 where = at != null ? at : Vec3.ZERO;
        float safeGuard = Float.isFinite(guard) && guard > 0.0f ? guard : 0.0f;
        add(entity, number, id, kind, refusal, hits, kills, amount, where.x, where.y, where.z, safeGuard);
        kept = records;
    }

    /** Adds the time of day and the rain around {@code player}. */
    void around(long entity, Player player, float guard) {
        if (player == null) {
            return;
        }
        Level level = player.level();
        if (level == null) {
            return;
        }
        boolean sky = level.dimensionType().hasSkyLight();
        float safeGuard = Float.isFinite(guard) && guard > 0.0f ? guard : 0.0f;
        add(entity, 0, 0, KIND_AROUND, 0, 0, 0,
            sky ? day(level.getDefaultClockTime()) : 0.0f, sky ? level.getRainLevel(1.0f) : 0.0f, 0.0, 0.0, safeGuard);
    }

    boolean isEmpty() {
        return records == 0 && kept == 0;
    }

    private void add(long entity, int number, int id, int kind, int refusal, int hits, int kills, float amount, double x, double y, double z, float guard) {
        if (records >= MOST_RECORDS) {
            return;
        }
        out.position(HEADER + records++ * RECORD);
        out.putLong(entity).putInt(number).putInt(id).put((byte) kind).put((byte) refusal).putShort((short) 0);
        out.putInt(hits).putInt(kills).putFloat(amount).putDouble(x).putDouble(y).putDouble(z).putFloat(guard).putInt(0);
    }

    /** Hands over what was added. When the ring is full, news waits for the next time. */
    void publish(HostCoreRuntime runtime) {
        if (records == 0) {
            return;
        }
        out.putInt(0, MAGIC).putInt(4, records).putLong(8, 0L);
        boolean sent = runtime.publishEntityMirrorBatch(bytes, 0, HEADER + records * RECORD);
        records = sent || kept > MOST_RECORDS / 2 ? 0 : kept;
        kept = records;
    }

    void clear() {
        records = 0;
        kept = 0;
    }

    /** How bright the sky is: 1 for most of the day, 0 at night, and a dusk between them. */
    static float day(long ticks) {
        double angle = (Math.floorMod(ticks, 24000L) / 24000.0 - 0.25) * Math.PI * 2.0;
        return (float) Math.clamp(Math.cos(angle) * 2.0 + 0.3, 0.0, 1.0);
    }
}
