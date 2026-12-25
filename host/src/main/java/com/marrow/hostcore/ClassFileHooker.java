package com.marrow.hostcore;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Interfaces;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * JDK 25 {@link java.lang.classfile} bytecode hooker.
 *
 * <p>Replaces manual constant-pool, branch-offset, and {@code StackMapTable} rewriting with the
 * standard JDK Class-File API. Untouched methods are copied verbatim; transformed methods have
 * their {@code StackMapTable} frames generated automatically using the supplied
 * {@link ClassHierarchyResolver}.
 */
public final class ClassFileHooker {

    private ClassFileHooker() {}

    /** Injection or rewrite point for a {@link Hook}. */
    public enum Point {
        HEAD,
        HEAD_VETO,
        HEAD_OVERRIDE_REF,
        TAIL,
        TAIL_FILTER_RETURN,
        FINALLY,
        BEFORE_INVOKE,
        AFTER_INVOKE,
        REDIRECT_INVOKE,
        HEAD_FILTER_INT_ARG0,
        HEAD_FILTER_INT_ARG1_FROM_01,
        HEAD_FILTER_FLOAT_OR_VETO
    }

    /** Argument pushed onto the operand stack before invoking a static hook helper. */
    public sealed interface Arg {
        record This() implements Arg {}
        record Local(TypeKind kind, int slot) implements Arg {
            public Local {
                Objects.requireNonNull(kind, "kind");
                if (slot < 0) {
                    throw new IllegalArgumentException("Negative local slot: " + slot);
                }
            }
        }
        record IntConst(int value) implements Arg {}
        record LongConst(long value) implements Arg {}
        record FloatConst(float value) implements Arg {}
        record DoubleConst(double value) implements Arg {}
        record StringConst(String value) implements Arg {
            public StringConst {
                Objects.requireNonNull(value, "value");
            }
        }
        record NullConst() implements Arg {}
        record Field(String owner, String name, String desc) implements Arg {
            public Field {
                Objects.requireNonNull(owner, "owner");
                Objects.requireNonNull(name, "name");
                Objects.requireNonNull(desc, "desc");
            }
        }
        record StaticField(String owner, String name, String desc) implements Arg {
            public StaticField {
                Objects.requireNonNull(owner, "owner");
                Objects.requireNonNull(name, "name");
                Objects.requireNonNull(desc, "desc");
            }
        }

        Arg THIS = new This();
        Arg NULL = new NullConst();

        static Arg iload(int slot) { return new Local(TypeKind.INT, slot); }
        static Arg lload(int slot) { return new Local(TypeKind.LONG, slot); }
        static Arg fload(int slot) { return new Local(TypeKind.FLOAT, slot); }
        static Arg dload(int slot) { return new Local(TypeKind.DOUBLE, slot); }
        static Arg aload(int slot) { return new Local(TypeKind.REFERENCE, slot); }
        static Arg iconst(int value) { return new IntConst(value); }
        static Arg lconst(long value) { return new LongConst(value); }
        static Arg fconst(float value) { return new FloatConst(value); }
        static Arg dconst(double value) { return new DoubleConst(value); }
        static Arg sconst(String value) { return new StringConst(value); }
        static Arg field(String owner, String name, String desc) { return new Field(owner, name, desc); }
        static Arg staticField(String owner, String name, String desc) { return new StaticField(owner, name, desc); }

        default void emit(CodeBuilder cb) {
            switch (this) {
                case This() -> cb.aload(0);
                case Local(TypeKind kind, int slot) -> cb.loadLocal(kind, slot);
                case IntConst(int value) -> cb.loadConstant(value);
                case LongConst(long value) -> cb.loadConstant(value);
                case FloatConst(float value) -> cb.loadConstant(value);
                case DoubleConst(double value) -> cb.loadConstant(value);
                case StringConst(String value) -> cb.loadConstant(value);
                case NullConst() -> cb.aconst_null();
                case Field(String owner, String name, String desc) -> {
                    cb.aload(0);
                    cb.getfield(ClassDesc.ofInternalName(owner), name, ClassDesc.ofDescriptor(desc));
                }
                case StaticField(String owner, String name, String desc) ->
                    cb.getstatic(ClassDesc.ofInternalName(owner), name, ClassDesc.ofDescriptor(desc));
            }
        }
    }

    /**
     * Matcher for an invoke instruction inside a method body.
     *
     * @param owner internal class name (for example {@code net/minecraft/client/Minecraft}), or {@code null} for any owner
     * @param name method name
     * @param desc method descriptor, or {@code null} for any descriptor
     * @param ordinal zero-based occurrence index to match, or {@code -1} to match every occurrence
     */
    public record InvokeMatch(String owner, String name, String desc, int ordinal) {
        public InvokeMatch {
            Objects.requireNonNull(name, "name");
            if (ordinal < -1) {
                throw new IllegalArgumentException("ordinal must be >= -1: " + ordinal);
            }
        }

        public static InvokeMatch all(String owner, String name, String desc) {
            return new InvokeMatch(owner, name, desc, -1);
        }

        public static InvokeMatch first(String owner, String name, String desc) {
            return new InvokeMatch(owner, name, desc, 0);
        }

        boolean matchesSignature(InvokeInstruction inv) {
            if (!name.equals(inv.name().stringValue())) {
                return false;
            }
            if (owner != null && !owner.equals(inv.owner().asInternalName())) {
                return false;
            }
            return desc == null || desc.equals(inv.type().stringValue());
        }
    }

    /** Synthetic or extra field added to a transformed class if absent. */
    public record FieldSpec(int flags, String name, String desc) {
        public FieldSpec {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(desc, "desc");
        }
    }

    /** Synthetic or extra method added to a transformed class if absent (matched by name + descriptor). */
    public record MethodSpec(int flags, String name, String desc, Consumer<CodeBuilder> body) {
        public MethodSpec {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(desc, "desc");
            Objects.requireNonNull(body, "body");
        }
    }

    /** Declarative static-helper hook targeting a single method signature. */
    public record Hook(
        String methodName,
        String methodDesc,
        Point point,
        String targetOwner,
        String targetName,
        String targetDesc,
        List<Arg> args,
        InvokeMatch match,
        boolean invertVeto,
        boolean vetoReturnTrue,
        boolean optional
    ) {
        public Hook {
            Objects.requireNonNull(methodName, "methodName");
            Objects.requireNonNull(methodDesc, "methodDesc");
            Objects.requireNonNull(point, "point");
            Objects.requireNonNull(targetOwner, "targetOwner");
            Objects.requireNonNull(targetName, "targetName");
            Objects.requireNonNull(targetDesc, "targetDesc");
            args = args == null ? List.of() : List.copyOf(args);
            boolean needsMatch = point == Point.BEFORE_INVOKE
                || point == Point.AFTER_INVOKE
                || point == Point.REDIRECT_INVOKE;
            if (needsMatch && match == null) {
                throw new IllegalArgumentException(point + " requires an InvokeMatch");
            }
            if (!needsMatch && match != null) {
                throw new IllegalArgumentException(point + " does not accept an InvokeMatch");
            }
            if (point == Point.FINALLY && !targetDesc.endsWith(")V")) {
                throw new IllegalArgumentException("FINALLY hook target must return void: " + targetDesc);
            }
            if (point == Point.HEAD_FILTER_FLOAT_OR_VETO) {
                if (!targetDesc.endsWith(")F")) {
                    throw new IllegalArgumentException("HEAD_FILTER_FLOAT_OR_VETO target must return float: " + targetDesc);
                }
                if (args.isEmpty()
                    || !(args.get(args.size() - 1) instanceof Arg.Local loc)
                    || loc.kind() != TypeKind.FLOAT) {
                    throw new IllegalArgumentException("HEAD_FILTER_FLOAT_OR_VETO requires trailing Arg.fload(slot)");
                }
            }
        }

        public Hook asOptional() {
            return new Hook(methodName, methodDesc, point, targetOwner, targetName, targetDesc,
                args, match, invertVeto, vetoReturnTrue, true);
        }

        public static Hook head(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.HEAD, targetOwner, targetName, targetDesc,
                List.of(args), null, false, false, false);
        }

        public static Hook headVeto(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.HEAD_VETO, targetOwner, targetName, targetDesc,
                List.of(args), null, false, false, false);
        }

        public static Hook headVeto(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc,
                boolean invertVeto, boolean vetoReturnTrue, Arg... args) {
            return new Hook(methodName, methodDesc, Point.HEAD_VETO, targetOwner, targetName, targetDesc,
                List.of(args), null, invertVeto, vetoReturnTrue, false);
        }

        public static Hook headOverrideRef(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.HEAD_OVERRIDE_REF, targetOwner, targetName, targetDesc,
                List.of(args), null, false, false, false);
        }

        /**
         * Invokes a {@code float}-returning static helper at method entry. A negative or
         * {@code NaN} result cancels the method with its default return value; any non-negative
         * result overwrites the {@code float} local referenced by the trailing {@link Arg#fload}.
         */
        public static Hook headFilterFloatOrVeto(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.HEAD_FILTER_FLOAT_OR_VETO, targetOwner, targetName, targetDesc,
                List.of(args), null, false, false, false);
        }

        public static Hook tail(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.TAIL, targetOwner, targetName, targetDesc,
                List.of(args), null, false, false, false);
        }

        /**
         * Invokes a {@code void} static helper on every normal return and every uncaught exception
         * leaving the original method body (after any {@code HEAD}/{@code HEAD_VETO} prologue).
         * Skipped when {@code HEAD_VETO} or {@code HEAD_OVERRIDE_REF} returns early, and excluded
         * from its own catch-all range so a throwing exit hook is never invoked twice.
         */
        public static Hook exit(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.FINALLY, targetOwner, targetName, targetDesc,
                List.of(args), null, false, false, false);
        }

        public static Hook tailFilterReturn(String methodName, String methodDesc,
                String targetOwner, String targetName, String targetDesc, Arg... extraArgs) {
            return new Hook(methodName, methodDesc, Point.TAIL_FILTER_RETURN, targetOwner, targetName, targetDesc,
                List.of(extraArgs), null, false, false, false);
        }

        public static Hook beforeInvoke(String methodName, String methodDesc, InvokeMatch match,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.BEFORE_INVOKE, targetOwner, targetName, targetDesc,
                List.of(args), match, false, false, false);
        }

        public static Hook afterInvoke(String methodName, String methodDesc, InvokeMatch match,
                String targetOwner, String targetName, String targetDesc, Arg... args) {
            return new Hook(methodName, methodDesc, Point.AFTER_INVOKE, targetOwner, targetName, targetDesc,
                List.of(args), match, false, false, false);
        }

        public static Hook redirectInvoke(String methodName, String methodDesc, InvokeMatch match,
                String targetOwner, String targetName, String targetDesc, Arg... extraArgs) {
            return new Hook(methodName, methodDesc, Point.REDIRECT_INVOKE, targetOwner, targetName, targetDesc,
                List.of(extraArgs), match, false, false, false);
        }

        public static Hook filterIntArg0(String methodName, String methodDesc,
                String targetOwner, String targetName) {
            return new Hook(methodName, methodDesc, Point.HEAD_FILTER_INT_ARG0,
                targetOwner, targetName, "(I)I", List.of(), null, false, false, false);
        }

        public static Hook filterIntArg1From01(String methodName, String methodDesc,
                String targetOwner, String targetName) {
            return new Hook(methodName, methodDesc, Point.HEAD_FILTER_INT_ARG1_FROM_01,
                targetOwner, targetName, "(II)I", List.of(), null, false, false, false);
        }
    }

    /**
     * Builds a cached {@link ClassHierarchyResolver} that parses {@code .class} resources from
     * {@code loader} without loading or initializing classes, falling back to the JDK resolver.
     */
    public static ClassHierarchyResolver resolverFor(ClassLoader loader) {
        ClassHierarchyResolver base = ClassHierarchyResolver.defaultResolver();
        if (loader != null) {
            base = ClassHierarchyResolver.ofResourceParsing(loader).orElse(base);
        }
        return base.cached(ConcurrentHashMap::new);
    }

    /**
     * Builds a cached {@link ClassHierarchyResolver} that reads class headers from {@code jar}
     * (plus the JDK default resolver) without loading any class.
     */
    public static ClassHierarchyResolver resolverForJar(JarFile jar) {
        Objects.requireNonNull(jar, "jar");
        ClassHierarchyResolver fromJar = ClassHierarchyResolver.ofResourceParsing(cd -> openJarClass(jar, cd));
        return fromJar.orElse(ClassHierarchyResolver.defaultResolver()).cached(ConcurrentHashMap::new);
    }

    /**
     * Builds a cached {@link ClassHierarchyResolver} that resolves unknown external classes as
     * direct subclasses of {@code java.lang.Object}. Use only for offline transforms where the
     * full runtime classpath is unavailable and stack-map merges only need {@code Object}.
     */
    public static ClassHierarchyResolver offlineResolver(ClassHierarchyResolver primary) {
        ClassHierarchyResolver base = primary != null ? primary : ClassHierarchyResolver.defaultResolver();
        return base.orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object))
            .cached(ConcurrentHashMap::new);
    }

    private static InputStream openJarClass(JarFile jar, ClassDesc cd) {
        String desc = cd.descriptorString();
        if (!desc.startsWith("L") || !desc.endsWith(";")) {
            return null;
        }
        String entryName = desc.substring(1, desc.length() - 1) + ".class";
        JarEntry entry = jar.getJarEntry(entryName);
        if (entry == null) {
            return null;
        }
        try {
            return jar.getInputStream(entry);
        } catch (IOException e) {
            return null;
        }
    }

    /** Applies {@code hooks} using the default JDK hierarchy resolver. */
    public static byte[] apply(byte[] classBytes, List<Hook> hooks) {
        return apply(classBytes, hooks, List.of(), resolverFor(null));
    }

    /** Applies {@code hooks} and {@code fields} using {@code resolver}. Returns {@code null} if nothing changed. */
    public static byte[] apply(
        byte[] classBytes,
        List<Hook> hooks,
        List<FieldSpec> fields,
        ClassHierarchyResolver resolver
    ) {
        return apply(classBytes, hooks, fields, List.of(), List.of(), resolver);
    }

    /**
     * Applies {@code hooks}, {@code fields}, extra {@code interfaces} (internal names), and extra
     * {@code methods} using {@code resolver}. Already-present fields, interfaces, and methods are
     * skipped so repeated calls are idempotent. Returns {@code null} if nothing changed.
     */
    public static byte[] apply(
        byte[] classBytes,
        List<Hook> hooks,
        List<FieldSpec> fields,
        List<String> interfaces,
        List<MethodSpec> methods,
        ClassHierarchyResolver resolver
    ) {
        Objects.requireNonNull(classBytes, "classBytes");
        List<Hook> hookList = hooks == null ? List.of() : hooks;
        List<FieldSpec> fieldList = fields == null ? List.of() : fields;
        List<String> ifaceList = interfaces == null ? List.of() : interfaces;
        List<MethodSpec> methodList = methods == null ? List.of() : methods;
        if (hookList.isEmpty() && fieldList.isEmpty() && ifaceList.isEmpty() && methodList.isEmpty()) {
            return null;
        }
        ClassHierarchyResolver effResolver = resolver != null ? resolver : resolverFor(null);
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(effResolver));
        ClassModel model = cf.parse(classBytes);

        Set<String> existingFields = new HashSet<>();
        for (FieldModel fm : model.fields()) {
            existingFields.add(fm.fieldName().stringValue() + ":" + fm.fieldType().stringValue());
        }
        List<FieldSpec> fieldsToAdd = new ArrayList<>();
        for (FieldSpec fs : fieldList) {
            if (existingFields.add(fs.name() + ":" + fs.desc())) {
                fieldsToAdd.add(fs);
            }
        }

        Set<String> existingIfaces = new HashSet<>();
        List<ClassDesc> mergedIfaces = new ArrayList<>();
        for (ClassEntry ie : model.interfaces()) {
            existingIfaces.add(ie.asInternalName());
            mergedIfaces.add(ie.asSymbol());
        }
        boolean addedIface = false;
        for (String iface : ifaceList) {
            Objects.requireNonNull(iface, "interface");
            if (existingIfaces.add(iface)) {
                mergedIfaces.add(ClassDesc.ofInternalName(iface));
                addedIface = true;
            }
        }
        final boolean updateIfaces = addedIface;

        Set<String> existingMethods = new HashSet<>();
        for (MethodModel mm : model.methods()) {
            existingMethods.add(mm.methodName().stringValue() + mm.methodType().stringValue());
        }
        List<MethodSpec> methodsToAdd = new ArrayList<>();
        for (MethodSpec ms : methodList) {
            if (existingMethods.add(ms.name() + ms.desc())) {
                methodsToAdd.add(ms);
            }
        }

        boolean[] matched = new boolean[hookList.size()];
        boolean[] anyChanged = new boolean[] { !fieldsToAdd.isEmpty() || updateIfaces || !methodsToAdd.isEmpty() };
        if (hookList.isEmpty() && !anyChanged[0]) {
            return null;
        }

        ClassTransform transform = new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (updateIfaces && ce instanceof Interfaces) {
                    return;
                }
                if (ce instanceof MethodModel mm && mm.code().isPresent()) {
                    String mName = mm.methodName().stringValue();
                    String mDesc = mm.methodType().stringValue();
                    List<Integer> indices = null;
                    for (int i = 0; i < hookList.size(); i++) {
                        Hook h = hookList.get(i);
                        if (h.methodName().equals(mName) && h.methodDesc().equals(mDesc)) {
                            if (indices == null) {
                                indices = new ArrayList<>();
                            }
                            indices.add(i);
                        }
                    }
                    if (indices != null) {
                        List<Integer> bound = indices;
                        cb.transformMethod(mm, MethodTransform.transformingCode(
                            new MethodHookTransform(mm, hookList, bound, matched, anyChanged)));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (updateIfaces) {
                    cb.withInterfaceSymbols(mergedIfaces);
                }
                for (FieldSpec fs : fieldsToAdd) {
                    cb.withField(fs.name(), ClassDesc.ofDescriptor(fs.desc()), fs.flags());
                }
                for (MethodSpec ms : methodsToAdd) {
                    cb.withMethodBody(ms.name(), MethodTypeDesc.ofDescriptor(ms.desc()), ms.flags(), ms.body());
                }
            }
        };

        byte[] out = cf.transformClass(model, transform);
        for (int i = 0; i < hookList.size(); i++) {
            Hook h = hookList.get(i);
            if (!matched[i] && !h.optional()) {
                throw new IllegalArgumentException(
                    "Required hook did not match " + model.thisClass().asInternalName()
                        + "." + h.methodName() + h.methodDesc() + " (" + h.point() + ")"
                );
            }
        }
        return anyChanged[0] ? out : null;
    }

    /**
     * Descriptor for a zero-reflection getter and optional setter generated for an instance field.
     *
     * @param fieldName existing non-static field name on the target class
     * @param fieldDesc JVM field descriptor (for example {@code "F"} or {@code "I"})
     * @param getterName public getter method name, or {@code null} to omit
     * @param setterName public setter method name, or {@code null} to omit
     */
    public record FieldAccessor(String fieldName, String fieldDesc, String getterName, String setterName) {
        public FieldAccessor {
            Objects.requireNonNull(fieldName, "fieldName");
            Objects.requireNonNull(fieldDesc, "fieldDesc");
            if (getterName == null && setterName == null) {
                throw new IllegalArgumentException("FieldAccessor requires getterName or setterName");
            }
        }
    }

    /**
     * Specification of one public forwarding method invoking an existing non-static (including
     * {@code private}) method on the target class with {@code invokespecial}.
     *
     * @param targetName existing non-static method name on the target class
     * @param methodDesc JVM method descriptor (for example {@code "(I)V"})
     * @param bridgeName public forwarding method name to emit
     */
    public record MethodInvoker(String targetName, String methodDesc, String bridgeName) {
        public MethodInvoker {
            Objects.requireNonNull(targetName, "targetName");
            Objects.requireNonNull(methodDesc, "methodDesc");
            Objects.requireNonNull(bridgeName, "bridgeName");
        }
    }

    /**
     * Adds {@code interfaceInternalName} and direct {@code getfield}/{@code putfield} accessor
     * methods to {@code classBytes} at class-load time with zero reflection.
     */
    public static byte[] implementFieldAccessors(
        byte[] classBytes,
        String interfaceInternalName,
        List<FieldAccessor> accessors,
        ClassHierarchyResolver resolver
    ) {
        return implementFieldAccessors(classBytes, interfaceInternalName, accessors, List.of(), resolver);
    }

    /**
     * Adds {@code interfaceInternalName}, direct {@code getfield}/{@code putfield} accessors, and
     * direct {@code invokespecial} forwarding methods for non-static (including {@code private})
     * target methods at class-load time with zero reflection. Fails loudly when a requested field
     * or method is missing or has a different descriptor.
     */
    public static byte[] implementFieldAccessors(
        byte[] classBytes,
        String interfaceInternalName,
        List<FieldAccessor> accessors,
        List<MethodInvoker> invokers,
        ClassHierarchyResolver resolver
    ) {
        Objects.requireNonNull(classBytes, "classBytes");
        Objects.requireNonNull(interfaceInternalName, "interfaceInternalName");
        Objects.requireNonNull(accessors, "accessors");
        Objects.requireNonNull(invokers, "invokers");
        ClassHierarchyResolver effResolver = resolver != null ? resolver : resolverFor(null);
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(effResolver));
        ClassModel model = cf.parse(classBytes);
        String ownerInternal = model.thisClass().asInternalName();
        ClassDesc ownerDesc = ClassDesc.ofInternalName(ownerInternal);
        ClassDesc ifaceDesc = ClassDesc.ofInternalName(interfaceInternalName);

        for (FieldAccessor acc : accessors) {
            boolean found = false;
            for (FieldModel fm : model.fields()) {
                if (fm.fieldName().stringValue().equals(acc.fieldName())
                    && fm.fieldType().stringValue().equals(acc.fieldDesc())
                    && !fm.flags().has(AccessFlag.STATIC)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new IllegalArgumentException(
                    "Required instance field not found: " + ownerInternal + "." + acc.fieldName() + ":" + acc.fieldDesc()
                );
            }
        }

        boolean[] invPrivate = new boolean[invokers.size()];
        for (int ii = 0; ii < invokers.size(); ii++) {
            MethodInvoker inv = invokers.get(ii);
            boolean found = false;
            for (MethodModel mm : model.methods()) {
                if (mm.methodName().stringValue().equals(inv.targetName())
                    && mm.methodType().stringValue().equals(inv.methodDesc())
                    && !mm.flags().has(AccessFlag.STATIC)) {
                    invPrivate[ii] = mm.flags().has(AccessFlag.PRIVATE);
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new IllegalArgumentException(
                    "Required instance method not found: " + ownerInternal + "." + inv.targetName() + inv.methodDesc()
                );
            }
        }

        boolean hasIface = false;
        List<ClassDesc> ifaces = new ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ce : model.interfaces()) {
            if (ce.asInternalName().equals(interfaceInternalName)) {
                hasIface = true;
            }
            ifaces.add(ClassDesc.ofInternalName(ce.asInternalName()));
        }
        if (!hasIface) {
            ifaces.add(ifaceDesc);
        }

        Set<String> existingMethods = new HashSet<>();
        for (MethodModel mm : model.methods()) {
            existingMethods.add(mm.methodName().stringValue() + mm.methodType().stringValue());
        }
        boolean addIface = !hasIface;
        boolean[] anyMethod = new boolean[] { false };
        for (FieldAccessor acc : accessors) {
            if (acc.getterName() != null && !existingMethods.contains(acc.getterName() + "()" + acc.fieldDesc())) {
                anyMethod[0] = true;
            }
            if (acc.setterName() != null && !existingMethods.contains(acc.setterName() + "(" + acc.fieldDesc() + ")V")) {
                anyMethod[0] = true;
            }
        }
        for (MethodInvoker inv : invokers) {
            if (!existingMethods.contains(inv.bridgeName() + inv.methodDesc())) {
                anyMethod[0] = true;
            }
        }
        if (!addIface && !anyMethod[0]) {
            return null;
        }

        ClassTransform tx = new ClassTransform() {
            @Override
            public void accept(ClassBuilder cb, ClassElement ce) {
                if (addIface && ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(ClassBuilder cb) {
                if (addIface) {
                    cb.withInterfaceSymbols(ifaces);
                }
                for (FieldAccessor acc : accessors) {
                    ClassDesc fDesc = ClassDesc.ofDescriptor(acc.fieldDesc());
                    TypeKind tk = TypeKind.fromDescriptor(acc.fieldDesc());
                    if (acc.getterName() != null) {
                        String gDesc = "()" + acc.fieldDesc();
                        if (existingMethods.add(acc.getterName() + gDesc)) {
                            cb.withMethodBody(acc.getterName(), MethodTypeDesc.ofDescriptor(gDesc), ClassFile.ACC_PUBLIC, code -> {
                                code.aload(0);
                                code.getfield(ownerDesc, acc.fieldName(), fDesc);
                                code.return_(tk);
                            });
                        }
                    }
                    if (acc.setterName() != null) {
                        String sDesc = "(" + acc.fieldDesc() + ")V";
                        if (existingMethods.add(acc.setterName() + sDesc)) {
                            cb.withMethodBody(acc.setterName(), MethodTypeDesc.ofDescriptor(sDesc), ClassFile.ACC_PUBLIC, code -> {
                                code.aload(0);
                                code.loadLocal(tk, 1);
                                code.putfield(ownerDesc, acc.fieldName(), fDesc);
                                code.return_();
                            });
                        }
                    }
                }
                for (int ii = 0; ii < invokers.size(); ii++) {
                    MethodInvoker inv = invokers.get(ii);
                    final boolean isPriv = invPrivate[ii];
                    if (existingMethods.add(inv.bridgeName() + inv.methodDesc())) {
                        MethodTypeDesc mtd = MethodTypeDesc.ofDescriptor(inv.methodDesc());
                        cb.withMethodBody(inv.bridgeName(), mtd, ClassFile.ACC_PUBLIC, code -> {
                            code.aload(0);
                            int slot = 1;
                            for (int pi = 0; pi < mtd.parameterCount(); pi++) {
                                TypeKind ptk = TypeKind.from(mtd.parameterType(pi));
                                code.loadLocal(ptk, slot);
                                slot += ptk.slotSize();
                            }
                            if (isPriv) {
                                code.invokespecial(ownerDesc, inv.targetName(), mtd);
                            } else {
                                code.invokevirtual(ownerDesc, inv.targetName(), mtd);
                            }
                            code.return_(TypeKind.from(mtd.returnType()));
                        });
                    }
                }
            }
        };
        return cf.transformClass(model, tx);
    }

    /** Verifies {@code classBytes} using JDK 25 {@link ClassFile#verify}. */
    public static List<VerifyError> verify(byte[] classBytes, ClassHierarchyResolver resolver) {
        Objects.requireNonNull(classBytes, "classBytes");
        ClassHierarchyResolver effResolver = resolver != null ? resolver : resolverFor(null);
        return ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(effResolver)).verify(classBytes);
    }

    private static final class MethodHookTransform implements CodeTransform {
        private final boolean isStatic;
        private final ClassDesc returnType;
        private final List<Hook> allHooks;
        private final List<Integer> indices;
        private final int[] seenOrdinals;
        private final boolean[] matched;
        private final boolean[] anyChanged;
        private final boolean hasFinally;
        private final List<Label[]> finallyRanges;
        private Label finallySegStart;
        private boolean finallySegHasInsn;

        MethodHookTransform(
            MethodModel mm,
            List<Hook> allHooks,
            List<Integer> indices,
            boolean[] matched,
            boolean[] anyChanged
        ) {
            this.isStatic = mm.flags().has(AccessFlag.STATIC);
            this.returnType = mm.methodTypeSymbol().returnType();
            this.allHooks = allHooks;
            this.indices = indices;
            this.seenOrdinals = new int[indices.size()];
            this.matched = matched;
            this.anyChanged = anyChanged;
            boolean fin = false;
            for (int idx : indices) {
                if (allHooks.get(idx).point() == Point.FINALLY) {
                    fin = true;
                    break;
                }
            }
            this.hasFinally = fin;
            this.finallyRanges = fin ? new ArrayList<>() : List.of();
        }

        private void closeFinallySegment(CodeBuilder cb) {
            if (finallySegStart != null && finallySegHasInsn) {
                Label segEnd = cb.newLabel();
                cb.labelBinding(segEnd);
                finallyRanges.add(new Label[] { finallySegStart, segEnd });
            }
            finallySegStart = null;
            finallySegHasInsn = false;
        }

        private void emitFinallyHooks(CodeBuilder cb) {
            for (int k = 0; k < indices.size(); k++) {
                int idx = indices.get(k);
                Hook h = allHooks.get(idx);
                if (h.point() == Point.FINALLY) {
                    emitCall(cb, h);
                    matched[idx] = true;
                    anyChanged[0] = true;
                }
            }
        }

        @Override
        public void atStart(CodeBuilder cb) {
            int arg0Slot = isStatic ? 0 : 1;
            for (int k = 0; k < indices.size(); k++) {
                int idx = indices.get(k);
                Hook h = allHooks.get(idx);
                switch (h.point()) {
                    case HEAD -> {
                        emitCall(cb, h);
                        matched[idx] = true;
                        anyChanged[0] = true;
                    }
                    case HEAD_VETO -> {
                        emitCall(cb, h);
                        Label cont = cb.newLabel();
                        if (h.invertVeto()) {
                            cb.ifne(cont);
                        } else {
                            cb.ifeq(cont);
                        }
                        emitDefaultReturn(cb, returnType, h.vetoReturnTrue());
                        cb.labelBinding(cont);
                        matched[idx] = true;
                        anyChanged[0] = true;
                    }
                    case HEAD_OVERRIDE_REF -> {
                        emitCall(cb, h);
                        Label cont = cb.newLabel();
                        cb.dup();
                        cb.ifnull(cont);
                        cb.areturn();
                        cb.labelBinding(cont);
                        cb.pop();
                        matched[idx] = true;
                        anyChanged[0] = true;
                    }
                    case HEAD_FILTER_INT_ARG0 -> {
                        cb.iload(arg0Slot);
                        cb.invokestatic(
                            ClassDesc.ofInternalName(h.targetOwner()),
                            h.targetName(),
                            MethodTypeDesc.ofDescriptor(h.targetDesc()));
                        cb.istore(arg0Slot);
                        matched[idx] = true;
                        anyChanged[0] = true;
                    }
                    case HEAD_FILTER_INT_ARG1_FROM_01 -> {
                        cb.iload(arg0Slot);
                        cb.iload(arg0Slot + 1);
                        cb.invokestatic(
                            ClassDesc.ofInternalName(h.targetOwner()),
                            h.targetName(),
                            MethodTypeDesc.ofDescriptor(h.targetDesc()));
                        cb.istore(arg0Slot + 1);
                        matched[idx] = true;
                        anyChanged[0] = true;
                    }
                    case HEAD_FILTER_FLOAT_OR_VETO -> {
                        int floatSlot = ((Arg.Local) h.args().get(h.args().size() - 1)).slot();
                        emitCall(cb, h);
                        Label cont = cb.newLabel();
                        cb.dup();
                        cb.fconst_0();
                        cb.fcmpl();
                        cb.ifge(cont);
                        cb.pop();
                        emitDefaultReturn(cb, returnType, h.vetoReturnTrue());
                        cb.labelBinding(cont);
                        cb.fstore(floatSlot);
                        matched[idx] = true;
                        anyChanged[0] = true;
                    }
                    default -> {}
                }
            }
            if (hasFinally) {
                // Start the guarded body strictly after HEAD / HEAD_VETO / HEAD_OVERRIDE_REF so
                // early veto returns (and prologue throws) do not trigger FINALLY hooks.
                finallySegStart = cb.newLabel();
                cb.labelBinding(finallySegStart);
                finallySegHasInsn = false;
            }
        }

        @Override
        public void accept(CodeBuilder cb, CodeElement el) {
            if (el instanceof ReturnInstruction) {
                for (int k = 0; k < indices.size(); k++) {
                    int idx = indices.get(k);
                    Hook h = allHooks.get(idx);
                    if (h.point() == Point.TAIL || h.point() == Point.TAIL_FILTER_RETURN) {
                        emitCall(cb, h);
                        matched[idx] = true;
                        anyChanged[0] = true;
                        if (hasFinally) {
                            finallySegHasInsn = true;
                        }
                    }
                }
                if (hasFinally) {
                    closeFinallySegment(cb);
                    emitFinallyHooks(cb);
                    cb.with(el);
                    finallySegStart = cb.newLabel();
                    cb.labelBinding(finallySegStart);
                    finallySegHasInsn = false;
                    return;
                }
                cb.with(el);
                return;
            }
            if (hasFinally && el instanceof Instruction) {
                finallySegHasInsn = true;
            }
            if (el instanceof InvokeInstruction inv) {
                Hook redirect = null;
                int redirectIdx = -1;
                List<Integer> after = null;
                for (int k = 0; k < indices.size(); k++) {
                    int idx = indices.get(k);
                    Hook h = allHooks.get(idx);
                    Point p = h.point();
                    if (p != Point.BEFORE_INVOKE && p != Point.AFTER_INVOKE && p != Point.REDIRECT_INVOKE) {
                        continue;
                    }
                    if (!h.match().matchesSignature(inv)) {
                        continue;
                    }
                    int ord = seenOrdinals[k]++;
                    if (h.match().ordinal() != -1 && h.match().ordinal() != ord) {
                        continue;
                    }
                    if (p == Point.BEFORE_INVOKE) {
                        emitCall(cb, h);
                        matched[idx] = true;
                        anyChanged[0] = true;
                    } else if (p == Point.REDIRECT_INVOKE) {
                        if (redirect != null) {
                            throw new IllegalArgumentException(
                                "Multiple REDIRECT_INVOKE hooks matched "
                                    + inv.owner().asInternalName() + "." + inv.name().stringValue()
                                    + inv.type().stringValue());
                        }
                        redirect = h;
                        redirectIdx = idx;
                    } else {
                        if (after == null) {
                            after = new ArrayList<>();
                        }
                        after.add(idx);
                    }
                }
                if (redirect != null) {
                    emitCall(cb, redirect);
                    matched[redirectIdx] = true;
                    anyChanged[0] = true;
                } else {
                    cb.with(el);
                }
                if (after != null) {
                    for (int idx : after) {
                        emitCall(cb, allHooks.get(idx));
                        matched[idx] = true;
                        anyChanged[0] = true;
                    }
                }
                return;
            }
            cb.with(el);
        }

        @Override
        public void atEnd(CodeBuilder cb) {
            if (!hasFinally) {
                return;
            }
            closeFinallySegment(cb);
            if (finallyRanges.isEmpty()) {
                return;
            }
            // Emitted after all original ExceptionCatch entries so the method's own catch blocks
            // keep priority and this handler only runs for exceptions escaping the body.
            Label handler = cb.newLabel();
            cb.labelBinding(handler);
            // The caught Throwable remains on the operand stack across void FINALLY calls.
            emitFinallyHooks(cb);
            cb.athrow();
            for (Label[] range : finallyRanges) {
                cb.exceptionCatchAll(range[0], range[1], handler);
            }
        }

        private static void emitCall(CodeBuilder cb, Hook h) {
            for (Arg arg : h.args()) {
                arg.emit(cb);
            }
            cb.invokestatic(
                ClassDesc.ofInternalName(h.targetOwner()),
                h.targetName(),
                MethodTypeDesc.ofDescriptor(h.targetDesc()));
        }

        private static void emitDefaultReturn(CodeBuilder cb, ClassDesc ret, boolean vetoReturnTrue) {
            switch (ret.descriptorString()) {
                case "V" -> cb.return_();
                case "Z" -> {
                    if (vetoReturnTrue) {
                        cb.iconst_1();
                    } else {
                        cb.iconst_0();
                    }
                    cb.ireturn();
                }
                case "I", "B", "S", "C" -> {
                    cb.iconst_0();
                    cb.ireturn();
                }
                case "J" -> {
                    cb.lconst_0();
                    cb.lreturn();
                }
                case "F" -> {
                    cb.fconst_0();
                    cb.freturn();
                }
                case "D" -> {
                    cb.dconst_0();
                    cb.dreturn();
                }
                default -> {
                    cb.aconst_null();
                    cb.areturn();
                }
            }
        }
    }
}
