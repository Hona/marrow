package com.marrow.mc264;

import com.marrow.hostcore.McntDefs;
import java.util.List;
import net.minecraft.world.entity.Entity;

/**
 * Shared package-private contract for Marrow-registered entities supporting {@code MSET} seats,
 * saveability, and sneak-dismount policy ({@link MarrowEntity} and {@link MarrowPlainEntity}).
 */
public interface MarrowSeatedEntity {
    int marrowDefId();
    List<McntDefs.EntitySeat> seats();
    int seatOccupantId(int seat);
    boolean mountInSeat(Entity rider, int seat);
    String describeMountFailure(Entity rider, int seat);
    boolean isSaveable();
    boolean noSneakDismount();
}