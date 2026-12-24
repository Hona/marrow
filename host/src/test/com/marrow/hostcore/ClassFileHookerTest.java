package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.FieldSpec;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.InvokeMatch;
import com.marrow.hostcore.ClassFileHooker.MethodSpec;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/** Unit tests for {@link ClassFileHooker} using JDK 25 {@link ClassFile#verify} and live execution. */
public final class ClassFileHookerTest {
    private static int checks;
    public static final List<String> LOG = new ArrayList<>();
    public static boolean veto;

    private ClassFileHookerTest() {}

    public static void onHead(int x, String tag) {
        LOG.add("head:" + x + ":" + tag);
    }

    public static void onTail(int tag) {
        LOG.add("tail:" + tag);
    }

    public static boolean shouldVeto(int x) {
        LOG.add("veto?" + x);
        return veto;
    }

    public static void onBefore(String tag) {
        LOG.add("before:" + tag);
    }

    public static void onAfter(String tag) {
        LOG.add("after:" + tag);
    }

    public static int redirectHelper(int x, int bonus) {
        LOG.add("redirect:" + x + ":" + bonus);
        return x * 10 + bonus;
    }

    public static int filterArg0(int a) {
        return a + 5;
    }

    public static int filterArg1(int a, int b) {
        return a == 10 ? b * 3 : b;
    }

    public static String maybeOverride(int x, String secret) {
        return x == 99 ? "override:" + secret : null;
    }

    public static String filterReturn(String orig, String secret) {
        return orig + ":" + secret;
    }

    public static boolean filterBoolReturn(boolean orig, int flag) {
        return orig || flag == 1;
    }

    public static String redirectWithStatic(String staticSecret) {
        return "seen:" + staticSecret;
    }

    public static float filterDamage(int mode, float amount) {
        return switch (mode) {
            case 1 -> amount * 1.5f;
            case 2 -> 0.0f;
            case 3 -> -1.0f;
            case 4 -> Float.NaN;
            default -> amount;
        };
    }

    public interface InjectedProbe {
        String marrow$readSecret();
        void marrow$setCounter(int value);
        int marrow$getCounter();
    }

    public interface ExistingMarker {
        String marker();
    }

    public static final class MarkedSample implements ExistingMarker {
        private int counter = 7;
        public MarkedSample() {}
        @Override
        public String marker() {
            return "ok:" + counter;
        }
    }

    public static final class Sample {
        public float lastDamage = -99.0f;

        public boolean hurt(int mode, float amount) {
            this.lastDamage = amount;
            return true;
        }
        private static String staticSecret = "st99";
        private final String secret = "s42";
        public Sample() {}

        public String label(int x) {
            return "lbl:" + x + ":" + secret;
        }

        public String wrap(int x) {
            return "w:" + x;
        }

        public boolean flag(int x) {
            return x > 0;
        }

        public static int helper(int x) {
            return x + 1;
        }

        public int compute(int x) {
            if (x < 0) {
                return -1;
            }
            int a = helper(x);
            int b = helper(a);
            return b;
        }

        public boolean gate(int x) {
            return x > 100;
        }

        public String greet(int x) {
            return "hi:" + x;
        }

        public static int pair(int a, int b) {
            return a * 100 + b;
        }

        public static void setStaticSecret(String value) {
            staticSecret = value;
        }

        public static String rawTag() {
            return "raw";
        }

        public String readTag() {
            return rawTag();
        }
    }

    private static final class DefiningLoader extends ClassLoader {
        DefiningLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    private static byte[] readClassBytes(Class<?> cls) throws IOException {
        String res = cls.getName().replace('.', '/') + ".class";
        try (InputStream in = cls.getClassLoader().getResourceAsStream(res)) {
            if (in == null) {
                throw new IOException("Missing resource: " + res);
            }
            return in.readAllBytes();
        }
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) throws Exception {
        String owner = ClassFileHookerTest.class.getName().replace('.', '/');
        String sampleOwner = Sample.class.getName().replace('.', '/');
        byte[] raw = readClassBytes(Sample.class);
        ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(ClassFileHookerTest.class.getClassLoader());

        // 1. Empty hooks/fields returns null.
        check(ClassFileHooker.apply(raw, List.of(), List.of(), resolver) == null, "empty apply returns null");

        // 2. Optional unmatched hook returns null; required unmatched hook throws.
        Hook missingOpt = Hook.head("nope", "()V", owner, "onTail", "(I)V", Arg.iconst(1)).asOptional();
        check(ClassFileHooker.apply(raw, List.of(missingOpt), List.of(), resolver) == null,
            "optional unmatched hook returns null");
        boolean threw = false;
        try {
            ClassFileHooker.apply(raw, List.of(Hook.head("nope", "()V", owner, "onTail", "(I)V", Arg.iconst(1))),
                List.of(), resolver);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "required unmatched hook throws IllegalArgumentException");

        // 3. Apply all hook points + injected field, verify with ClassFile.verify, and execute.
        List<Hook> hooks = List.of(
            Hook.head("compute", "(I)I", owner, "onHead", "(ILjava/lang/String;)V", Arg.iload(1), Arg.sconst("c")),
            Hook.tail("compute", "(I)I", owner, "onTail", "(I)V", Arg.iconst(7)),
            Hook.beforeInvoke("compute", "(I)I", InvokeMatch.first(sampleOwner, "helper", "(I)I"),
                owner, "onBefore", "(Ljava/lang/String;)V", Arg.sconst("h0")),
            Hook.afterInvoke("compute", "(I)I", InvokeMatch.first(sampleOwner, "helper", "(I)I"),
                owner, "onAfter", "(Ljava/lang/String;)V", Arg.sconst("h0")),
            Hook.redirectInvoke("compute", "(I)I", new InvokeMatch(sampleOwner, "helper", "(I)I", 1),
                owner, "redirectHelper", "(II)I", Arg.iconst(2)),
            Hook.headVeto("gate", "(I)Z", owner, "shouldVeto", "(I)Z", false, true, Arg.iload(1)),
            Hook.headVeto("greet", "(I)Ljava/lang/String;", owner, "shouldVeto", "(I)Z", Arg.iload(1)),
            Hook.filterIntArg0("pair", "(II)I", owner, "filterArg0"),
            Hook.filterIntArg1From01("pair", "(II)I", owner, "filterArg1")
        );
        List<FieldSpec> fields = List.of(
            new FieldSpec(Modifier.PUBLIC | ClassFile.ACC_SYNTHETIC, "marrow$tag", "I")
        );
        byte[] patched = ClassFileHooker.apply(raw, hooks, fields, resolver);
        check(patched != null, "patched bytes non-null");
        List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
        check(errs.isEmpty(), "ClassFile.verify clean: " + errs);

        // Idempotent field injection.
        check(ClassFileHooker.apply(patched, List.of(), fields, resolver) == null,
            "duplicate field spec is a no-op");

        // Load patched Sample in a child loader and invoke.
        Class<?> cls = new DefiningLoader(ClassFileHookerTest.class.getClassLoader()).define(Sample.class.getName(), patched);
        Object inst = cls.getDeclaredConstructor().newInstance();
        Field tagField = cls.getField("marrow$tag");
        checkEq(0, tagField.getInt(inst), "injected field default 0");
        tagField.setInt(inst, 42);
        checkEq(42, tagField.getInt(inst), "injected field writable");

        Method compute = cls.getMethod("compute", int.class);
        LOG.clear();
        checkEq(-1, compute.invoke(inst, -3), "early return value preserved");
        checkEq(List.of("head:-3:c", "tail:7"), LOG, "head + tail fire on early return");

        LOG.clear();
        // helper(4)=5, redirectHelper(5, 2)=52
        checkEq(52, compute.invoke(inst, 4), "ordinal-1 redirect computes 52");
        checkEq(List.of("head:4:c", "before:h0", "after:h0", "redirect:5:2", "tail:7"), LOG,
            "exact hook execution order");

        Method gate = cls.getMethod("gate", int.class);
        Method greet = cls.getMethod("greet", int.class);
        veto = false;
        checkEq(Boolean.FALSE, gate.invoke(inst, 5), "gate unvetoed");
        checkEq("hi:5", greet.invoke(inst, 5), "greet unvetoed");
        veto = true;
        checkEq(Boolean.TRUE, gate.invoke(inst, 5), "gate vetoed returns true");
        checkEq(null, greet.invoke(inst, 5), "greet vetoed returns null");

        Method pair = cls.getMethod("pair", int.class, int.class);
        // a=5 -> filterArg0=10; b=4 -> filterArg1(10, 4)=12 -> 10*100+12=1012
        checkEq(1012, pair.invoke(null, 5, 4), "HEAD_FILTER_INT_ARG0 + ARG1_FROM_01 chain");
        // a=1 -> filterArg0=6; b=4 -> filterArg1(6, 4)=4 -> 604
        checkEq(604, pair.invoke(null, 1, 4), "HEAD_FILTER_INT_ARG1_FROM_01 non-matching branch");

        // 4. Duplicate REDIRECT_INVOKE on same call site is rejected.
        boolean dupThrew = false;
        try {
            ClassFileHooker.apply(raw, List.of(
                Hook.redirectInvoke("compute", "(I)I", InvokeMatch.first(sampleOwner, "helper", "(I)I"),
                    owner, "redirectHelper", "(II)I", Arg.iconst(1)),
                Hook.redirectInvoke("compute", "(I)I", InvokeMatch.first(sampleOwner, "helper", "(I)I"),
                    owner, "redirectHelper", "(II)I", Arg.iconst(2))
            ), List.of(), resolver);
        } catch (IllegalArgumentException expected) {
            dupThrew = true;
        }
        check(dupThrew, "duplicate REDIRECT_INVOKE throws");

        // 5. HEAD_OVERRIDE_REF, TAIL_FILTER_RETURN, and Arg.field (private instance field read).
        byte[] patched2 = ClassFileHooker.apply(raw, List.of(
            Hook.headOverrideRef("label", "(I)Ljava/lang/String;",
                owner, "maybeOverride", "(ILjava/lang/String;)Ljava/lang/String;",
                Arg.iload(1), Arg.field(sampleOwner, "secret", "Ljava/lang/String;")),
            Hook.tailFilterReturn("wrap", "(I)Ljava/lang/String;",
                owner, "filterReturn", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                Arg.field(sampleOwner, "secret", "Ljava/lang/String;")),
            Hook.tailFilterReturn("flag", "(I)Z",
                owner, "filterBoolReturn", "(ZI)Z", Arg.iconst(1)),
            Hook.redirectInvoke("readTag", "()Ljava/lang/String;",
                InvokeMatch.all(sampleOwner, "rawTag", "()Ljava/lang/String;"),
                owner, "redirectWithStatic", "(Ljava/lang/String;)Ljava/lang/String;",
                Arg.staticField(sampleOwner, "staticSecret", "Ljava/lang/String;"))
        ), List.of(), resolver);
        check(patched2 != null, "patched2 non-null");
        List<VerifyError> errs2 = ClassFileHooker.verify(patched2, resolver);
        check(errs2.isEmpty(), "ClassFile.verify clean for override/filter/field: " + errs2);
        Class<?> cls2 = new DefiningLoader(ClassFileHookerTest.class.getClassLoader()).define(Sample.class.getName(), patched2);
        Object inst2 = cls2.getDeclaredConstructor().newInstance();
        checkEq("lbl:7:s42", cls2.getMethod("label", int.class).invoke(inst2, 7), "HEAD_OVERRIDE_REF null falls through");
        checkEq("override:s42", cls2.getMethod("label", int.class).invoke(inst2, 99), "HEAD_OVERRIDE_REF non-null returns early");
        checkEq("w:3:s42", cls2.getMethod("wrap", int.class).invoke(inst2, 3), "TAIL_FILTER_RETURN ref with Arg.field");
        checkEq(Boolean.TRUE, cls2.getMethod("flag", int.class).invoke(inst2, -5), "TAIL_FILTER_RETURN boolean");
        checkEq("seen:st99", cls2.getMethod("readTag").invoke(inst2), "REDIRECT_INVOKE with Arg.staticField initial");
        cls2.getMethod("setStaticSecret", String.class).invoke(null, "st100");
        checkEq("seen:st100", cls2.getMethod("readTag").invoke(inst2), "REDIRECT_INVOKE with Arg.staticField updated");

        // 6. HEAD_FILTER_FLOAT_OR_VETO: passthrough, boost, 0.0f allowed, negative/NaN veto.
        byte[] patched3 = ClassFileHooker.apply(raw, List.of(
            Hook.headFilterFloatOrVeto("hurt", "(IF)Z",
                owner, "filterDamage", "(IF)F", Arg.iload(1), Arg.fload(2))
        ), List.of(), resolver);
        check(patched3 != null, "patched3 non-null");
        List<VerifyError> errs3 = ClassFileHooker.verify(patched3, resolver);
        check(errs3.isEmpty(), "ClassFile.verify clean for HEAD_FILTER_FLOAT_OR_VETO: " + errs3);
        Class<?> cls3 = new DefiningLoader(ClassFileHookerTest.class.getClassLoader()).define(Sample.class.getName(), patched3);
        Object inst3 = cls3.getDeclaredConstructor().newInstance();
        Method hurtM = cls3.getMethod("hurt", int.class, float.class);
        Field lastDmgF = cls3.getField("lastDamage");
        checkEq(Boolean.TRUE, hurtM.invoke(inst3, 0, 4.0f), "float filter passthrough returns true");
        checkEq(4.0f, lastDmgF.getFloat(inst3), "float filter passthrough preserves amount");
        checkEq(Boolean.TRUE, hurtM.invoke(inst3, 1, 4.0f), "float filter boost returns true");
        checkEq(6.0f, lastDmgF.getFloat(inst3), "float filter boost overwrites local float");
        checkEq(Boolean.TRUE, hurtM.invoke(inst3, 2, 4.0f), "float filter 0.0f is not vetoed");
        checkEq(0.0f, lastDmgF.getFloat(inst3), "float filter 0.0f stored");
        lastDmgF.setFloat(inst3, -99.0f);
        checkEq(Boolean.FALSE, hurtM.invoke(inst3, 3, 4.0f), "float filter negative vetoes");
        checkEq(-99.0f, lastDmgF.getFloat(inst3), "float filter negative skips body");
        checkEq(Boolean.FALSE, hurtM.invoke(inst3, 4, 4.0f), "float filter NaN vetoes");
        checkEq(-99.0f, lastDmgF.getFloat(inst3), "float filter NaN skips body");

        // 7. Interface + method injection (0 prior interfaces and existing interface) + idempotency.
        String probeInternal = InjectedProbe.class.getName().replace('.', '/');
        ClassDesc cdSample = ClassDesc.ofInternalName(sampleOwner);
        List<MethodSpec> sampleMethods = List.of(
            new MethodSpec(ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC,
                "marrow$readSecret", "()Ljava/lang/String;", cb -> {
                    cb.aload(0);
                    cb.getfield(cdSample, "secret", ConstantDescs.CD_String);
                    cb.areturn();
                }),
            new MethodSpec(ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC,
                "marrow$setCounter", "(I)V", cb -> {
                    cb.aload(0);
                    cb.iload(1);
                    cb.putfield(cdSample, "marrow$cnt", ConstantDescs.CD_int);
                    cb.return_();
                }),
            new MethodSpec(ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC,
                "marrow$getCounter", "()I", cb -> {
                    cb.aload(0);
                    cb.getfield(cdSample, "marrow$cnt", ConstantDescs.CD_int);
                    cb.ireturn();
                })
        );
        byte[] patched4 = ClassFileHooker.apply(
            raw, List.of(),
            List.of(new FieldSpec(ClassFile.ACC_PRIVATE, "marrow$cnt", "I")),
            List.of(probeInternal),
            sampleMethods,
            resolver
        );
        check(patched4 != null, "interface/method injection produces bytes");
        List<VerifyError> errs4 = ClassFileHooker.verify(patched4, resolver);
        check(errs4.isEmpty(), "ClassFile.verify clean for injected interface/methods: " + errs4);
        check(ClassFileHooker.apply(
            patched4, List.of(),
            List.of(new FieldSpec(ClassFile.ACC_PRIVATE, "marrow$cnt", "I")),
            List.of(probeInternal),
            sampleMethods,
            resolver
        ) == null, "interface/method/field injection is idempotent");
        Class<?> cls4 = new DefiningLoader(ClassFileHookerTest.class.getClassLoader())
            .define(Sample.class.getName(), patched4);
        InjectedProbe probe = (InjectedProbe) cls4.getDeclaredConstructor().newInstance();
        checkEq("s42", probe.marrow$readSecret(), "injected interface reads private field");
        checkEq(0, probe.marrow$getCounter(), "injected field starts at 0");
        probe.marrow$setCounter(123);
        checkEq(123, probe.marrow$getCounter(), "injected interface mutates injected field");

        byte[] markedRaw = readClassBytes(MarkedSample.class);
        String markedOwner = MarkedSample.class.getName().replace('.', '/');
        ClassDesc cdMarked = ClassDesc.ofInternalName(markedOwner);
        byte[] markedPatched = ClassFileHooker.apply(
            markedRaw, List.of(), List.of(),
            List.of(probeInternal, ExistingMarker.class.getName().replace('.', '/')),
            List.of(
                new MethodSpec(ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC,
                    "marrow$readSecret", "()Ljava/lang/String;", cb -> {
                        cb.loadConstant("marked");
                        cb.areturn();
                    }),
                new MethodSpec(ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC,
                    "marrow$setCounter", "(I)V", cb -> {
                        cb.aload(0);
                        cb.iload(1);
                        cb.putfield(cdMarked, "counter", ConstantDescs.CD_int);
                        cb.return_();
                    }),
                new MethodSpec(ClassFile.ACC_PUBLIC | ClassFile.ACC_SYNTHETIC,
                    "marrow$getCounter", "()I", cb -> {
                        cb.aload(0);
                        cb.getfield(cdMarked, "counter", ConstantDescs.CD_int);
                        cb.ireturn();
                    })
            ),
            resolver
        );
        check(markedPatched != null, "marked class patched");
        check(ClassFileHooker.verify(markedPatched, resolver).isEmpty(), "marked class verifies cleanly");
        Class<?> markedCls = new DefiningLoader(ClassFileHookerTest.class.getClassLoader())
            .define(MarkedSample.class.getName(), markedPatched);
        Class<?>[] ifaces = markedCls.getInterfaces();
        check(ifaces.length == 2 && ifaces[0] == ExistingMarker.class && ifaces[1] == InjectedProbe.class,
            "existing interface order preserved and duplicate skipped");
        Object markedInst = markedCls.getDeclaredConstructor().newInstance();
        checkEq("ok:7", ((ExistingMarker) markedInst).marker(), "existing interface still works");
        ((InjectedProbe) markedInst).marrow$setCounter(42);
        checkEq("ok:42", ((ExistingMarker) markedInst).marker(), "injected method updates private field");
        checkEq(42, ((InjectedProbe) markedInst).marrow$getCounter(), "injected getter reads updated field");

        System.out.println("[ClassFileHookerTest] PASS (" + checks + " checks)");
    }
}
