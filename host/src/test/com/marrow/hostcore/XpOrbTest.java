package com.marrow.hostcore;

import com.marrow.bridge.MarrowXpOrbAccess;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;

/**
 * Pure {@code java.base} unit tests for {@link ServerEventCodec}, {@link PlayerOpsCodec} XP/entity-data
 * constants, and {@link ClassFileHooker#implementFieldAccessors} with {@link ClassFileHooker.MethodInvoker}
 * injecting {@link MarrowXpOrbAccess} (including invoking a {@code private void setValue(int)} method).
 */
public final class XpOrbTest {
    private XpOrbTest() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("XpOrbTest failed: " + msg);
        }
    }

    private static final class BytesLoader extends ClassLoader {
        BytesLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    private static byte[] buildFakeOrbClass(String internalName) {
        ClassDesc owner = ClassDesc.ofInternalName(internalName);
        ClassDesc intDesc = ConstantDescs.CD_int;
        return ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("age", intDesc, ClassFile.ACC_PRIVATE);
            cb.withField("count", intDesc, ClassFile.ACC_PRIVATE);
            cb.withField("health", intDesc, ClassFile.ACC_PRIVATE);
            cb.withField("syncedValue", intDesc, ClassFile.ACC_PRIVATE);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void);
                code.aload(0);
                code.iconst_1();
                code.putfield(owner, "count", intDesc);
                code.aload(0);
                code.iconst_5();
                code.putfield(owner, "health", intDesc);
                code.return_();
            });
            cb.withMethodBody("setValue", MethodTypeDesc.ofDescriptor("(I)V"), ClassFile.ACC_PRIVATE, code -> {
                code.aload(0);
                code.iload(1);
                code.putfield(owner, "syncedValue", intDesc);
                code.return_();
            });
            cb.withMethodBody("getValue", MethodTypeDesc.ofDescriptor("()I"), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.getfield(owner, "syncedValue", intDesc);
                code.ireturn();
            });
        });
    }

    private static void testAccessorAndPrivateInvoker() throws Exception {
        String internal = "com/marrow/hostcore/FakeXpOrbFixture";
        byte[] raw = buildFakeOrbClass(internal);
        List<ClassFileHooker.FieldAccessor> fields = List.of(
            new ClassFileHooker.FieldAccessor("age", "I", "marrow$getAge", "marrow$setAge"),
            new ClassFileHooker.FieldAccessor("count", "I", "marrow$getCount", "marrow$setCount"),
            new ClassFileHooker.FieldAccessor("health", "I", "marrow$getHealth", "marrow$setHealth")
        );
        List<ClassFileHooker.MethodInvoker> invokers = List.of(
            new ClassFileHooker.MethodInvoker("setValue", "(I)V", "marrow$setValue")
        );
        var resolver = ClassFileHooker.resolverFor(XpOrbTest.class.getClassLoader());
        byte[] patched = ClassFileHooker.implementFieldAccessors(
            raw, Mc264Hooks.IFACE_XP_ORB_ACCESS, fields, invokers, resolver
        );
        check(patched != null, "expected patched bytes");
        List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
        check(errs.isEmpty(), "verify errors: " + errs);

        byte[] again = ClassFileHooker.implementFieldAccessors(
            patched, Mc264Hooks.IFACE_XP_ORB_ACCESS, fields, invokers, resolver
        );
        check(again == null, "second pass should be idempotent null");

        boolean threw = false;
        try {
            ClassFileHooker.implementFieldAccessors(
                raw, Mc264Hooks.IFACE_XP_ORB_ACCESS, fields,
                List.of(new ClassFileHooker.MethodInvoker("noSuchMethod", "(I)V", "marrow$setValue")),
                resolver
            );
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "missing target method must throw IllegalArgumentException");

        Class<?> cls = new BytesLoader(XpOrbTest.class.getClassLoader())
            .define(internal.replace('/', '.'), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        check(inst instanceof MarrowXpOrbAccess, "implements MarrowXpOrbAccess");
        MarrowXpOrbAccess acc = (MarrowXpOrbAccess) inst;
        check(acc.marrow$getAge() == 0, "default age");
        check(acc.marrow$getCount() == 1, "default count");
        check(acc.marrow$getHealth() == 5, "default health");
        acc.marrow$setAge(1234);
        acc.marrow$setCount(42);
        acc.marrow$setHealth(3);
        acc.marrow$setValue(180_600);
        check(acc.marrow$getAge() == 1234, "updated age");
        check(acc.marrow$getCount() == 42, "updated count");
        check(acc.marrow$getHealth() == 3, "updated health");
        int gotVal = (Integer) cls.getMethod("getValue").invoke(inst);
        check(gotVal == 180_600, "private setValue invoked for >32767 value, got " + gotVal);
    }

    private static void testServerEventCodec() {
        byte[] buf = new byte[ServerEventCodec.XP_ORB_EVENT_BYTES];
        check(ServerEventCodec.encodeXpOrbEvent(
            buf, 0, 0, 255, 0, 0, 0, 1L, 0L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
        ) == 0, "reject kind 0");
        check(ServerEventCodec.encodeXpOrbEvent(
            buf, 0, 6, 255, 0, 0, 0, 1L, 0L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
        ) == 0, "reject kind 6");
        check(ServerEventCodec.encodeXpOrbEvent(
            new byte[87], 0, 1, 255, 0, 0, 0, 1L, 0L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
        ) == 0, "reject short buffer");

        int n = ServerEventCodec.encodeXpOrbEvent(
            buf, 0,
            ServerEventCodec.XP_ORB_EV_MERGE,
            ServerEventCodec.REMOVAL_UNKNOWN,
            0xFF,
            -1,
            77,
            0x0000_0001_0000_0010L,
            0x0000_0001_0000_0020L,
            12.5, Double.NaN, Double.POSITIVE_INFINITY,
            180_600, 3, 200,
            50, 2, 100,
            2, 5
        );
        check(n == 88, "encoded 88 bytes");
        check((buf[0] & 0xFF) == ServerEventCodec.XP_ORB_EV_MERGE, "kind");
        check((buf[1] & 0xFF) == 255, "removalReason");
        check(PlayerOpsCodec.le32(buf, 4) == ServerEventCodec.XP_ORB_FLAG_MASK, "flags masked");
        check(PlayerOpsCodec.le32(buf, 8) == -1, "dim");
        check(PlayerOpsCodec.le32(buf, 12) == 77, "playerId");
        check(PlayerOpsCodec.le64(buf, 16) == 0x0000_0001_0000_0010L, "orbId");
        check(PlayerOpsCodec.le64(buf, 24) == 0x0000_0001_0000_0020L, "otherOrbId");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(buf, 32)) == 12.5, "x");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(buf, 40)) == 0.0, "NaN y sanitized");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(buf, 48)) == 0.0, "Inf z sanitized");
        check(PlayerOpsCodec.le32(buf, 56) == 180_600, "orbValue");
        check(PlayerOpsCodec.le32(buf, 60) == 3, "orbCount");
        check(PlayerOpsCodec.le32(buf, 64) == 200, "orbAge");
        check(PlayerOpsCodec.le32(buf, 68) == 50, "otherValue");
        check(PlayerOpsCodec.le32(buf, 72) == 2, "otherCount");
        check(PlayerOpsCodec.le32(buf, 76) == 100, "otherAge");
        check(PlayerOpsCodec.le32(buf, 80) == 2, "playerXpDelay");
        check(PlayerOpsCodec.le32(buf, 84) == 5, "orbHealth");
        check(ServerEventCodec.MSE1_HEADER_BYTES + ServerEventCodec.XP_ORB_EVENT_BYTES
            <= ServerEventCodec.MSE1_MAILBOX_BYTES, "fits MSE1 mailbox");
        check(20 + ServerEventCodec.XP_ABSORB_MAX_BUCKETS * 12 < 65_272, "max absorb batch fits CMD ring");
    }

    public static void main(String[] args) throws Exception {
        testAccessorAndPrivateInvoker();
        testServerEventCodec();
        System.out.println("XpOrbTest: OK");
    }
}
