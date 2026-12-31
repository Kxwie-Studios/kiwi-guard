package dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.classgen.impl.StackFrameProbeClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.polymorph.IntMask;
import dev.kxwie.studios.kiwiguard.polymorph.IntPolymorphStack;
import dev.kxwie.studios.kiwiguard.polymorph.impl.AddMask;
import dev.kxwie.studios.kiwiguard.polymorph.impl.SubMask;
import dev.kxwie.studios.kiwiguard.polymorph.impl.XorMask;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.IStringDecryptor;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

public class PolymorphicStringDecryptor implements IStringDecryptor {
    private String name;
    private final Random rng;
    private final boolean ephemeral;
    private final int idxXor, traceXor;
    private final IntPolymorphStack stack;
    private final List<Arg> args = new ArrayList<>(List.of(
            Arg.INDEX, Arg.KEY1, Arg.KEY2)
    );
    private final Map<Arg, String> argTypes = new EnumMap<>(Arg.class);
    private final JClass probeClass;
    private final JField probeInstanceField;
    private final StackFrameProbeClassGenerator probeGen;

    public PolymorphicStringDecryptor() {
        this(random, true, null, null, null);
    }

    public PolymorphicStringDecryptor(Random rng) {
        this(rng, true, null, null, null);
    }

    public PolymorphicStringDecryptor(Random rng, boolean ephemeral) {
        this(rng, ephemeral, null, null, null);
    }

    public PolymorphicStringDecryptor(
            Random rng,
            boolean ephemeral,
            JClass probeClass,
            JField probeInstanceField,
            StackFrameProbeClassGenerator probeGen
    ) {
        this.rng = rng;
        this.ephemeral = ephemeral;
        this.idxXor = rng.nextInt(Character.MAX_VALUE);
        this.traceXor = rng.nextInt(Short.MAX_VALUE);
        this.probeClass = probeClass;
        this.probeInstanceField = probeInstanceField;
        this.probeGen = probeGen;

        this.stack = new IntPolymorphStack();
        int masks = rng.nextInt(3, 10) + 1;

        List<Supplier<IntMask<?>>> types = List.of(
                () -> new XorMask().ofValue(rng.nextInt(Character.MAX_VALUE)),
                () -> new SubMask().ofValue(rng.nextInt(Character.MAX_VALUE)),
                () -> new AddMask().ofValue(rng.nextInt(Character.MAX_VALUE))
        );

        for (int i = 0; i < masks; i++) {
            stack.push(types.get(rng.nextInt(types.size())).get());
        }
        for (var arg : args) {
            argTypes.put(arg, arg.randomType(rng));
        }
        Collections.shuffle(args, rng);
    }

    @Override
    public boolean needsCacheField() {
        return !ephemeral;
    }

    @Override
    public void generate(Context context, JClass clazz, String fieldName, String cacheName) {
        int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC;
        var method = clazz.createMethod(access, name, getDescriptor());

        var idxValVar = -1;
        var xorValueVar = -1;
        var keyParamVar = -1;

        for (var arg : args) {
            switch (arg) {
                case INDEX -> idxValVar = method.allocVar(Type.INT_TYPE);
                case KEY1 -> xorValueVar = method.allocVar(Type.INT_TYPE);
                case KEY2 -> keyParamVar = method.allocVar(Type.INT_TYPE);
            }
        }

        var idxVar = method.allocVar(Type.INT_TYPE);
        var charArrVar = method.allocVar();
        var cachedVar = method.allocVar();
        var elementVar = method.allocVar();
        var hashVar = method.allocVar(Type.INT_TYPE);
        var iVar = method.allocVar(Type.INT_TYPE);
        var valueVar = method.allocVar(Type.INT_TYPE);
        var resultVar = method.allocVar();

        var loop = new LabelNode();
        var afterLoop = new LabelNode();
        var cacheMiss = new LabelNode();

        var body = new InsnBuilder(method.insns())
                .label(new LabelNode())
                ._var(ILOAD, idxValVar)
                .add(context.properties().add(ASMUtils.pushInt(idxXor), Property.IGNORE_INTEGER))
                .ixor()
                ._var(ISTORE, idxVar);

        if (!ephemeral && cacheName != null) {
            body.label(new LabelNode())
                    .field(GETSTATIC, clazz.name(), cacheName, "[Ljava/lang/Object;")
                    ._var(ILOAD, idxVar)
                    .aaload()
                    ._var(ASTORE, cachedVar)
                    ._var(ALOAD, cachedVar)
                    .jump(IFNULL, cacheMiss)
                    ._var(ALOAD, cachedVar)
                    .type(CHECKCAST, "java/lang/String")
                    ._areturn()
                    .label(cacheMiss);
        }

        body.field(GETSTATIC, clazz.name(), fieldName, "[Ljava/lang/String;")
                ._var(ILOAD, idxVar)
                .aaload()
                .method(INVOKEVIRTUAL, "java/lang/String", "toCharArray", "()[C")
                ._var(ASTORE, charArrVar);

        if (probeClass != null && probeGen != null && probeGen.walkerField != null && probeInstanceField != null) {
            body.field(GETSTATIC, probeClass.name(), probeGen.walkerField.name(), probeGen.walkerField.desc())
                    .field(GETSTATIC, probeClass.name(), probeInstanceField.name(), probeInstanceField.desc())
                    .method(INVOKEVIRTUAL, "java/lang/StackWalker", "walk", "(Ljava/util/function/Function;)Ljava/lang/Object;")
                    .type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    .dup2()
                    ._int(32)
                    .lushr()
                    .lxor()
                    .l2i()
                    ._const(traceXor)
                    .ixor()
                    ._var(ISTORE, hashVar);
        } else {
            body.type(NEW, "java/lang/Throwable")
                    .dup()
                    .method(INVOKESPECIAL, "java/lang/Throwable", "<init>", "()V")
                    .method(INVOKEVIRTUAL, "java/lang/Throwable", "getStackTrace", "()[Ljava/lang/StackTraceElement;")
                    ._const(1)
                    .aaload()
                    ._var(ASTORE, elementVar)

                    .label(new LabelNode())
                    ._var(ALOAD, elementVar)
                    .method(INVOKEVIRTUAL, "java/lang/StackTraceElement", "getClassName", "()Ljava/lang/String;")
                    .method(INVOKEVIRTUAL, "java/lang/String", "hashCode", "()I")
                    ._var(ALOAD, elementVar)
                    .method(INVOKEVIRTUAL, "java/lang/StackTraceElement", "getMethodName", "()Ljava/lang/String;")
                    .method(INVOKEVIRTUAL, "java/lang/String", "hashCode", "()I")
                    .ixor()
                    ._const(16)
                    .ishr()
                    ._const(traceXor)
                    .ixor()
                    ._var(ISTORE, hashVar);
        }

        body.label(new LabelNode())
                ._int(0)
                ._var(ISTORE, iVar)

                .label(new LabelNode())
                ._var(ALOAD, charArrVar)
                .arraylength()
                .jump(IFLE, afterLoop)

                .label(loop)
                ._var(ALOAD, charArrVar)
                ._var(ILOAD, iVar)
                .dup2()
                .caload();

        body.add(stack.dumpWithList(() -> new InsnBuilder()._var(ISTORE, valueVar)._var(ILOAD, valueVar).result()));

        body._var(ILOAD, hashVar)
                .ixor()
                ._var(ILOAD, xorValueVar)
                .ixor()
                ._var(ILOAD, keyParamVar)
                .add(context.properties().add(ASMUtils.pushInt(16), Property.IGNORE_INTEGER))
                .ishr()
                .ixor()

                .i2c()
                .castore()

                .label(new LabelNode())
                .iinc(iVar, 1)

                .label(new LabelNode())
                ._var(ILOAD, iVar)
                ._var(ALOAD, charArrVar)
                .arraylength()
                .jump(IF_ICMPLT, loop)

                .label(afterLoop)
                .type(NEW, "java/lang/String")
                .dup()
                ._var(ALOAD, charArrVar)
                .method(INVOKESPECIAL, "java/lang/String", "<init>", "([C)V");

        if (!ephemeral && cacheName != null) {
            body.method(INVOKEVIRTUAL, "java/lang/String", "intern", "()Ljava/lang/String;")
                    ._var(ASTORE, resultVar)
                    .field(GETSTATIC, clazz.name(), cacheName, "[Ljava/lang/Object;")
                    ._var(ILOAD, idxVar)
                    ._var(ALOAD, resultVar)
                    .aastore();
        } else {
            var zeroLoop = new LabelNode();
            var afterZero = new LabelNode();
            body._var(ASTORE, resultVar)
                    ._int(0)
                    ._var(ISTORE, iVar)
                    ._var(ALOAD, charArrVar)
                    .arraylength()
                    .jump(IFLE, afterZero)
                    .label(zeroLoop)
                    ._var(ALOAD, charArrVar)
                    ._var(ILOAD, iVar)
                    ._int(0)
                    .castore()
                    .iinc(iVar, 1)
                    ._var(ILOAD, iVar)
                    ._var(ALOAD, charArrVar)
                    .arraylength()
                    .jump(IF_ICMPLT, zeroLoop)
                    .label(afterZero);
        }

        body._var(ALOAD, resultVar)
                ._areturn();

        method.properties().add(Property.STRING_DECRYPTOR);
    }

    @Override
    public InsnList addAndCall(Context context, JMethod method, AbstractInsnNode callSite, Map<AbstractInsnNode, SimpleFrame> frames, List<String> strings, String str) {
        var callerClass = method.owner().name().replace('/', '.');
        var callerMethod = method.name();
        int traceKey;
        if (probeClass != null && probeGen != null && probeGen.walkerField != null && probeInstanceField != null) {
            long ch = probeGen.computeCallerHashForProbe(callerClass, callerMethod, method.desc());
            traceKey = ((int) (ch ^ (ch >>> 32))) ^ traceXor;
        } else {
            traceKey = ((callerClass.hashCode() ^ callerMethod.hashCode()) >> 16) ^ traceXor;
        }
        var key = method.hasSalt() ? method.salt().value() >> 16 : rng.nextInt() >> 16;
        var idx = strings.size();

        var idxVal = idx ^ idxXor;
        var key1Bound = "S".equals(argTypes.get(Arg.KEY1)) ? Short.MAX_VALUE : Character.MAX_VALUE;
        var firstKey = rng.nextInt(key1Bound);

        var list = new InsnList();
        for (var arg : args) {
            switch (arg) {
                case INDEX -> list.add(context.properties().add(ASMUtils.pushInt(idxVal), Property.IGNORE_INTEGER));
                case KEY1 -> list.add(context.properties().add(ASMUtils.pushInt(firstKey), Property.IGNORE_INTEGER));
                case KEY2 -> {
                    if (method.canSalt(frames.get(callSite))) {
                        var mask = method.seed();
                        var masked = method.salt().value() & mask;

                        list.add(method.salt().load());
                        list.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
                        list.add(new InsnNode(IAND));
                        list.add(context.properties().add(ASMUtils.pushInt(masked ^ (key << 16)), Property.IGNORE_INTEGER));
                        list.add(new InsnNode(IXOR));
                    } else {
                        list.add(context.properties().add(ASMUtils.pushInt((key << 16) | rng.nextInt(Short.MAX_VALUE)), Property.IGNORE_INTEGER));
                    }
                }
            }
        }
        list.add(context.properties().add(new MethodInsnNode(INVOKESTATIC, method.owner().name(), name, getDescriptor(), method.owner().isInterface()), Property.IGNORE_REF_OBFUSCATION));

        var chars = str.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            chars[i] = (char) (chars[i] ^ traceKey ^ firstKey ^ key);
            chars[i] = (char) stack.applyInverse(chars[i]);
        }

        strings.add(new String(chars));
        return list;
    }

    @Override
    public void setName(String name) {
        this.name = name;
    }

    @Override
    public String getDescriptor() {
        var format = new StringBuilder("(");
        for (var arg : args) {
            format.append(argTypes.get(arg));
        }
        return format + ")Ljava/lang/String;";
    }

    private enum Arg {
        INDEX("CCCI"), KEY1("CCSSSI"), KEY2("I");
        private final String possibleTypes;

        Arg(String possibleTypes) {
            this.possibleTypes = possibleTypes;
        }

        public String randomType(Random rng) {
            return String.valueOf(possibleTypes.charAt(rng.nextInt(possibleTypes.length())));
        }
    }
}
