package com.marrow.mc264;

import com.marrow.hostcore.McntDefs;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.UpdateInterval;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;

public final class Mc264SeatSyncTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264SeatSyncTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264SeatSyncTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    public static void main(String[] args) throws Exception {
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[Mc264SeatSyncTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        BootstrapRunner.run();
        System.out.println("[Mc264SeatSyncTest] PASS (" + checks + " checks)");
    }

    private static final class BootstrapRunner {
        private static final List<McntDefs.EntitySeat> SEATS = List.of(
            new McntDefs.EntitySeat(0f, 1f, 1f),
            new McntDefs.EntitySeat(0f, 1f, -1f),
            new McntDefs.EntitySeat(0f, 1f, -2f)
        );

        private static Object unsafe;
        private static int nextEntityId = 1000;

        private static final class TestServerLevel extends ServerLevel {
            TestServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public int getNextEntityId() {
                return nextEntityId++;
            }
        }

        private static void setField(Object o, Class<?> c, String name, Object val) throws Exception {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, val);
        }

        private static <T extends Level> T makeLevel(Class<T> cls, boolean client) throws Exception {
            T lvl = cls.cast(Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, cls));
            setField(lvl, Level.class, "isClientSide", client);
            setField(lvl, Level.class, "random", RandomSource.create(1L));
            setField(lvl, Level.class, "dimension", Level.OVERWORLD);
            return lvl;
        }

        private static MarrowEntity makeMob(Level lvl, int id, UUID uuid, List<McntDefs.EntitySeat> seats) {
            MarrowEntity e = new MarrowEntity(EntityTypes.PIG, lvl, 0, 0L, seats, false);
            e.setId(id);
            if (uuid != null) {
                e.setUUID(uuid);
            }
            e.setYRot(0f);
            e.setPos(10.0, 64.0, 20.0);
            return e;
        }

        private static void applyPackets(List<Packet<?>> packets, MarrowEntity clientVehicle, MarrowEntity[] clientMobs) {
            for (Packet<?> pkt : packets) {
                if (pkt instanceof ClientboundSetPassengersPacket p) {
                    if (p.getVehicle() != clientVehicle.getId()) {
                        continue;
                    }
                    clientVehicle.ejectPassengers();
                    for (int riderId : p.getPassengers()) {
                        for (MarrowEntity cm : clientMobs) {
                            if (cm.getId() == riderId) {
                                cm.startRiding(clientVehicle, true, false);
                                clientVehicle.positionRider(cm);
                            }
                        }
                    }
                } else if (pkt instanceof ClientboundSetEntityDataPacket p) {
                    if (p.id() != clientVehicle.getId()) {
                        continue;
                    }
                    clientVehicle.getEntityData().assignValues(p.packedItems());
                }
            }
        }

        private static void verifyRider(String step, MarrowEntity sv, MarrowEntity cv, Entity sr, Entity cr, int expectedSeat) {
            checkEq(expectedSeat, sv.seatIndexOf(sr), step + ": server seat");
            checkEq(expectedSeat, cv.seatIndexOf(cr), step + ": client seat");
            Vec3 sp = sv.getPassengerRidingPosition(sr);
            Vec3 cp = cv.getPassengerRidingPosition(cr);
            checkEq(sp, cp, step + ": riding position");
            Vec3 expectedPos = sp.subtract(cr.getVehicleAttachmentPoint(cv));
            checkEq(expectedPos, cr.position(), step + ": client rider world position");
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            unsafe = uf.get(null);

            ClientLevel sl = makeLevel(ClientLevel.class, false);
            ServerLevel trackerLvl = makeLevel(TestServerLevel.class, false);
            ClientLevel cl = makeLevel(ClientLevel.class, true);
            UUID uuidA = UUID.fromString("00000000-0000-0000-0000-00000000000a");
            UUID uuidB = UUID.fromString("00000000-0000-0000-0000-00000000000b");

            MarrowEntity sv = makeMob(sl, 100, null, SEATS);
            MarrowEntity cv = makeMob(cl, 100, null, SEATS);
            MarrowEntity[] sm = { makeMob(sl, 1, uuidA, List.of()), makeMob(sl, 2, uuidB, List.of()) };
            MarrowEntity[] cm = { makeMob(cl, 1, uuidA, List.of()), makeMob(cl, 2, uuidB, List.of()) };

            List<Packet<?>> sent = new ArrayList<>();
            ServerEntity.Synchronizer sync = new ServerEntity.Synchronizer() {
                @Override
                public void sendToTrackingPlayers(Packet<? super ClientGamePacketListener> packet) {
                    sent.add(packet);
                }

                @Override
                public void sendToTrackingPlayersAndSelf(Packet<? super ClientGamePacketListener> packet) {
                    sent.add(packet);
                }

                @Override
                public void sendToTrackingPlayersFiltered(
                    Packet<? super ClientGamePacketListener> packet,
                    Predicate<ServerPlayer> filter
                ) {
                    sent.add(packet);
                }
            };
            ServerEntity tracker = new ServerEntity(trackerLvl, sv, UpdateInterval.periodic(3), true, sync);

            check(sv.mountInSeat(sm[0], 1), "mount A in seat 1");
            sent.clear();
            tracker.sendChanges();
            applyPackets(sent, cv, cm);
            verifyRider("single rider in seat 1", sv, cv, sm[0], cm[0], 1);

            check(sv.mountInSeat(sm[1], 0), "mount B in seat 0");
            sent.clear();
            tracker.sendChanges();
            applyPackets(sent, cv, cm);
            verifyRider("A stays in seat 1 when B mounts seat 0", sv, cv, sm[0], cm[0], 1);
            verifyRider("B in seat 0", sv, cv, sm[1], cm[1], 0);

            check(sv.mountInSeat(sm[0], 2), "move A to seat 2 leaving seat 1 empty");
            sent.clear();
            tracker.sendChanges();
            boolean sawPassengers = sent.stream().anyMatch(p -> p instanceof ClientboundSetPassengersPacket);
            boolean sawEntityData = sent.stream().anyMatch(p -> p instanceof ClientboundSetEntityDataPacket);
            check(!sawPassengers, "seat-only change does not need passenger packet");
            check(sawEntityData, "seat-only change sends entity data packet immediately even off periodic interval");
            applyPackets(sent, cv, cm);
            verifyRider("two riders with free seat between: A in seat 2", sv, cv, sm[0], cm[0], 2);
            verifyRider("two riders with free seat between: B in seat 0", sv, cv, sm[1], cm[1], 0);

            MarrowEntity lateVehicle = makeMob(cl, 100, null, SEATS);
            MarrowEntity[] lateMobs = { makeMob(cl, 1, uuidA, List.of()), makeMob(cl, 2, uuidB, List.of()) };
            List<Packet<?>> pairing = new ArrayList<>();
            tracker.sendPairingData(null, pairing::add);
            applyPackets(pairing, lateVehicle, lateMobs);
            verifyRider("late tracker sees A in seat 2", sv, lateVehicle, sm[0], lateMobs[0], 2);
            verifyRider("late tracker sees B in seat 0", sv, lateVehicle, sm[1], lateMobs[1], 0);

            sm[1].removeVehicle();
            sent.clear();
            tracker.sendChanges();
            applyPackets(sent, cv, cm);
            verifyRider("after B leaves, A stays in seat 2", sv, cv, sm[0], cm[0], 2);

            setField(sm[1], Entity.class, "boardingCooldown", 0);
            check(sv.mountInSeat(sm[1], 1), "remount B in seat 1 before disk save");
            TagValueOutput out = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            sv.addAdditionalSaveData(out);
            CompoundTag saved = out.buildResult();

            HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();
            MarrowEntity reloaded = makeMob(sl, 200, null, SEATS);
            ValueInput in = TagValueInput.create(ProblemReporter.DISCARDING, lookup, saved);
            reloaded.readAdditionalSaveData(in);
            MarrowEntity[] reloadedMobs = { makeMob(sl, 11, uuidA, List.of()), makeMob(sl, 12, uuidB, List.of()) };
            check(reloadedMobs[0].startRiding(reloaded, true, false), "reload mount A");
            check(reloadedMobs[1].startRiding(reloaded, true, false), "reload mount B");
            checkEq(2, reloaded.seatIndexOf(reloadedMobs[0]), "reload restores A to seat 2");
            checkEq(1, reloaded.seatIndexOf(reloadedMobs[1]), "reload restores B to seat 1");

            ServerEntity reloadedTracker = new ServerEntity(trackerLvl, reloaded, UpdateInterval.periodic(3), true, sync);
            MarrowEntity reloadedClient = makeMob(cl, 200, null, SEATS);
            MarrowEntity[] reloadedClientMobs = { makeMob(cl, 11, uuidA, List.of()), makeMob(cl, 12, uuidB, List.of()) };
            List<Packet<?>> reloadPairing = new ArrayList<>();
            reloadedTracker.sendPairingData(null, reloadPairing::add);
            applyPackets(reloadPairing, reloadedClient, reloadedClientMobs);
            verifyRider("pairing after reload: A in seat 2", reloaded, reloadedClient, reloadedMobs[0], reloadedClientMobs[0], 2);
            verifyRider("pairing after reload: B in seat 1", reloaded, reloadedClient, reloadedMobs[1], reloadedClientMobs[1], 1);

            MarrowEntity seatlessServer = makeMob(sl, 300, null, List.of());
            MarrowEntity seatlessClient = makeMob(cl, 300, null, List.of());
            checkEq(-1, seatlessServer.seatIndexOf(sm[0]), "seatless server seatIndexOf is -1");
            checkEq(-1, seatlessClient.seatIndexOf(cm[0]), "seatless client seatIndexOf is -1");
            Field accField = MarrowEntity.class.getDeclaredField("PASSENGER_SEATS");
            accField.setAccessible(true);
            int seatsDataId = ((net.minecraft.network.syncher.EntityDataAccessor<?>) accField.get(null)).id();
            var seatlessNonDefault = seatlessServer.getEntityData().getNonDefaultValues();
            boolean hasSeatsEntry = seatlessNonDefault != null
                && seatlessNonDefault.stream().anyMatch(v -> v.id() == seatsDataId);
            check(!hasSeatsEntry, "seatless entity keeps default PASSENGER_SEATS with no extra network payload");
            TagValueOutput seatlessOut = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            seatlessServer.addAdditionalSaveData(seatlessOut);
            check(!seatlessOut.buildResult().contains("marrow_saved_seats"),
                "seatless entity writes no saved seats NBT");

            // Full 16-seat vehicle in reverse order (covers top sign-bit nibble at shift 60 and
            // entity-data-before-passengers arrival order).
            check(McntDefs.MAX_ENTITY_SEATS <= 16, "MAX_ENTITY_SEATS fits in 16 x 4-bit long");
            List<McntDefs.EntitySeat> seats16 = new ArrayList<>(16);
            for (int i = 0; i < 16; i++) {
                seats16.add(new McntDefs.EntitySeat(i * 0.5f, 1f, -i));
            }
            MarrowEntity sv16 = makeMob(sl, 400, null, seats16);
            MarrowEntity cv16 = makeMob(cl, 400, null, seats16);
            MarrowEntity[] sm16 = new MarrowEntity[16];
            MarrowEntity[] cm16 = new MarrowEntity[16];
            for (int i = 0; i < 16; i++) {
                UUID u = new UUID(0L, 100L + i);
                sm16[i] = makeMob(sl, 410 + i, u, List.of());
                cm16[i] = makeMob(cl, 410 + i, u, List.of());
                check(sv16.mountInSeat(sm16[i], 15 - i), "mount rider " + i + " in seat " + (15 - i));
            }
            ServerEntity tracker16 = new ServerEntity(trackerLvl, sv16, UpdateInterval.periodic(3), true, sync);
            List<Packet<?>> pair16 = new ArrayList<>();
            tracker16.sendPairingData(null, pair16::add);
            // Force ClientboundSetEntityDataPacket before ClientboundSetPassengersPacket.
            List<Packet<?>> dataFirst = new ArrayList<>();
            for (Packet<?> p : pair16) {
                if (p instanceof ClientboundSetEntityDataPacket) dataFirst.add(p);
            }
            for (Packet<?> p : pair16) {
                if (p instanceof ClientboundSetPassengersPacket) dataFirst.add(p);
            }
            applyPackets(dataFirst, cv16, cm16);
            for (int i = 0; i < 16; i++) {
                verifyRider("16-seat reversed rider " + i, sv16, cv16, sm16[i], cm16[i], 15 - i);
            }
            // Remount rider 0 at the tail (order 15) in seat 15 so nibble 15 (bits 60..63, sign bit) is 0xF.
            sm16[0].removeVehicle();
            setField(sm16[0], Entity.class, "boardingCooldown", 0);
            check(sv16.mountInSeat(sm16[0], 15), "remount rider 0 at order 15 in seat 15");
            checkEq(15, sv16.getPassengers().indexOf(sm16[0]), "rider 0 is at passenger index 15");
            sent.clear();
            tracker16.sendChanges();
            applyPackets(sent, cv16, cm16);
            verifyRider("16-seat order 15 in seat 15 (sign bit)", sv16, cv16, sm16[0], cm16[0], 15);
            verifyRider("16-seat order 14 in seat 0", sv16, cv16, sm16[15], cm16[15], 0);

            // Oversized marrow_saved_seats NBT is bounded to seats.size().
            TagValueOutput bloatedOut = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            var bloatedList = bloatedOut.childrenList("marrow_saved_seats");
            for (int i = 0; i < 20; i++) {
                var entry = bloatedList.addChild();
                entry.putInt("seat", i % SEATS.size());
                entry.putLong("u0", 0L);
                entry.putLong("u1", 500L + i);
            }
            MarrowEntity capped = makeMob(sl, 500, null, SEATS);
            capped.readAdditionalSaveData(TagValueInput.create(ProblemReporter.DISCARDING, lookup, bloatedOut.buildResult()));
            Field savedField = MarrowEntity.class.getDeclaredField("savedSeatsByUuid");
            savedField.setAccessible(true);
            checkEq(SEATS.size(), ((java.util.Map<?, ?>) savedField.get(capped)).size(),
                "savedSeatsByUuid capped at seats.size()");
        }
    }
}
