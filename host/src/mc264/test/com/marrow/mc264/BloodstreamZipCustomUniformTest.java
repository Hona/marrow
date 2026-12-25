package com.marrow.mc264;

import com.marrow.hostcore.BszpBundle;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipUniforms;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipUniforms.CustomUniformReport;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public final class BloodstreamZipCustomUniformTest {
    private static final int HEADER_TABLE_BYTES = 528;
    private static int checks;

    private BloodstreamZipCustomUniformTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void putStr(ByteBuffer b, String s) {
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        b.putInt(raw.length).put(raw);
    }

    private static BszpBundle bundle(String... namesAndExprs) {
        ByteBuffer b = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(BszpBundle.BSZP_MAGIC).putInt(BszpBundle.BSZP_VERSION);
        b.putInt(0).putInt(0).putInt(0).putInt(0).putInt(0).putInt(namesAndExprs.length / 2);
        putStr(b, "test-pack");
        putStr(b, "");
        b.position(b.position() + HEADER_TABLE_BYTES);
        for (int i = 0; i < namesAndExprs.length; i += 2) {
            putStr(b, namesAndExprs[i]);
            b.put((byte) BszpBundle.TYPE_FLOAT).put((byte) 0);
            putStr(b, namesAndExprs[i + 1]);
        }
        b.putInt(8, b.position());
        b.flip();
        return BszpBundle.parse(b);
    }

    private static BloodstreamZipUniforms load(String... namesAndExprs) {
        BloodstreamZipUniforms u = new BloodstreamZipUniforms();
        CustomUniformReport report = u.configure(bundle(namesAndExprs));
        check(report.errors().isEmpty(), "every expression is accepted: " + report.errors());
        return u;
    }

    private static void expect(BloodstreamZipUniforms u, String name, float want) {
        float[] out = new float[4];
        check(u.getCustomUniformValue(name, out), name + " exists");
        check(Math.abs(out[0] - want) < 1.0e-2f, name + " is " + out[0] + ", expected " + want);
    }

    private static void testSmoothStartsAtItsTarget() {
        BloodstreamZipUniforms u = load(
            "one", "smooth(worldTime)",
            "two", "smooth(worldTime, 5)",
            "three", "smooth(worldTime, 15, 30)",
            "id_two", "smooth(7, worldTime)",
            "id_three", "smooth(7, worldTime, 5)",
            "id_four", "smooth(7, worldTime, 15, 30)",
            "nested", "smooth(if(in(biome, 1, 6), 1, 0), 15, 30)");
        u.evaluateCustomUniforms(0.05f);
        for (String name : new String[] { "one", "two", "three", "id_two", "id_three", "id_four" }) {
            expect(u, name, 6000.0f);
        }
        expect(u, "nested", 1.0f);
    }

    private static void testSmoothUsesItsFadeTimes() {
        BloodstreamZipUniforms u = load(
            "plain", "smooth(viewWidth, 0.5, 2)",
            "with_id", "smooth(7, viewWidth, 0.5, 2)",
            "same", "smooth(viewWidth, 0.5)");
        u.evaluateCustomUniforms(0.5f);
        u.setSyntheticDefaults(2920, 1080);
        u.evaluateCustomUniforms(0.5f);
        float up = 1920.0f + 1000.0f * (float) (1.0 - Math.exp(-1.0));
        expect(u, "plain", up);
        expect(u, "with_id", up);
        expect(u, "same", up);
        u.setSyntheticDefaults(1920, 1080);
        u.evaluateCustomUniforms(0.5f);
        expect(u, "plain", up + (1920.0f - up) * (float) (1.0 - Math.exp(-0.25)));
        expect(u, "with_id", up + (1920.0f - up) * (float) (1.0 - Math.exp(-0.25)));
        expect(u, "same", up + (1920.0f - up) * (float) (1.0 - Math.exp(-1.0)));
    }

    private static void testLogicCalls() {
        BloodstreamZipUniforms u = load(
            "and_true", "and(true, worldTime > 1, 2)",
            "and_false", "and(true, false, true)",
            "or_true", "or(false, false, worldTime > 1)",
            "or_false", "or(false, worldTime < 1)",
            "not_true", "not(worldTime < 1)",
            "not_false", "not(true)",
            "tens", "log10(1000)");
        u.evaluateCustomUniforms(0.05f);
        expect(u, "and_true", 1.0f);
        expect(u, "and_false", 0.0f);
        expect(u, "or_true", 1.0f);
        expect(u, "or_false", 0.0f);
        expect(u, "not_true", 1.0f);
        expect(u, "not_false", 0.0f);
        expect(u, "tens", 3.0f);
    }

    private static void testWrongArityIsStillAnError() {
        String[] bad = { "smooth()", "smooth(1, 2, 3, 4, 5)", "and(true)", "or(true)", "not()", "not(true, true)", "log10()" };
        for (String expr : bad) {
            CustomUniformReport report = new BloodstreamZipUniforms().configure(bundle("bad", expr));
            check(report.errors().size() == 1, expr + " is an error");
        }
    }

    public static void main(String[] args) {
        testSmoothStartsAtItsTarget();
        testSmoothUsesItsFadeTimes();
        testLogicCalls();
        testWrongArityIsStillAnError();
        System.out.println("[BloodstreamZipCustomUniformTest] PASS (" + checks + " checks)");
    }
}
