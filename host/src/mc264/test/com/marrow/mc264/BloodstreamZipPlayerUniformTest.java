package com.marrow.mc264;

import com.marrow.hostcore.BszpBundle;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipUniforms;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

public final class BloodstreamZipPlayerUniformTest {
    private static int checks;

    private BloodstreamZipPlayerUniformTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static ByteBuffer write(int typeTag, String... names) {
        List<BszpBundle.UniformField> fields = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            fields.add(new BszpBundle.UniformField(names[i], typeTag, false, false, 2, i * 4, 4, 1, 0, null, List.of()));
        }
        BloodstreamZipUniforms u = new BloodstreamZipUniforms();
        int size = names.length * 4;
        ByteBuffer dst = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN);
        u.writeBlock(dst, 0, u.compileBlock(fields, size), new BloodstreamZipUniforms.DrawContext());
        return dst;
    }

    private static void testPlayerValuesReachTheShader() {
        String[] names = {
            "currentPlayerHealth", "maxPlayerHealth",
            "currentPlayerHunger", "maxPlayerHunger",
            "currentPlayerAir", "maxPlayerAir",
            "currentPlayerArmor", "maxPlayerArmor"
        };
        float[] want = { 1.0f, 20.0f, 1.0f, 20.0f, 1.0f, 300.0f, 0.0f, 50.0f };
        ByteBuffer got = write(BszpBundle.TYPE_FLOAT, names);
        for (int i = 0; i < names.length; i++) {
            check(got.getFloat(i * 4) == want[i], names[i] + " is " + got.getFloat(i * 4) + ", expected " + want[i]);
        }
    }

    private static void testCameraFlagsReachTheShader() {
        ByteBuffer got = write(BszpBundle.TYPE_BOOL, "firstPersonCamera", "isSpectator");
        check(got.getInt(0) == 1, "firstPersonCamera is true in first person");
        check(got.getInt(4) == 0, "isSpectator is false for a normal player");
    }

    public static void main(String[] args) {
        testPlayerValuesReachTheShader();
        testCameraFlagsReachTheShader();
        System.out.println("[BloodstreamZipPlayerUniformTest] PASS (" + checks + " checks)");
    }
}
