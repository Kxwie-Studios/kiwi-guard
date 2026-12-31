package dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.classgen.impl.StackFrameProbeClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.IStringDecryptor;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.CryptUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.List;
import java.util.Map;
import java.util.Random;

public class DefaultStringDecryptor implements IStringDecryptor {
    private String decryptorName;
    private final Random rng;
    private final boolean ephemeral;
    private final int[] keys;
    private final int idxXor, traceXor;
    private final JClass probeClass;
    private final JField probeInstanceField;
    private final StackFrameProbeClassGenerator probeGen;

    public DefaultStringDecryptor() {
        this(random, true, null, null, null);
    }

    public DefaultStringDecryptor(Random rng) {
        this(rng, true, null, null, null);
    }

    public DefaultStringDecryptor(Random rng, boolean ephemeral) {
        this(rng, ephemeral, null, null, null);
    }

    public DefaultStringDecryptor(
            Random rng,
            boolean ephemeral,
            JClass probeClass,
            JField probeInstanceField,
            StackFrameProbeClassGenerator probeGen
    ) {
        this.rng = rng;
        this.ephemeral = ephemeral;
        this.keys = CryptUtils.generateKeys(rng, 32, 255);
        this.idxXor = rng.nextInt();
        this.traceXor = rng.nextInt();
        this.probeClass = probeClass;
        this.probeInstanceField = probeInstanceField;
        this.probeGen = probeGen;
    }

    @Override
    public boolean needsCacheField() {
        return !ephemeral;
    }

    @Override
    public void generate(Context context, JClass clazz, String fieldName, String cacheName) {
        int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC;
        var method = clazz.createMethod(access, decryptorName, "(II)Ljava/lang/String;");

        var idxValVar = method.allocVar(Type.INT_TYPE);
        var xorValueVar = method.allocVar(Type.INT_TYPE);

        var cachedVar = method.allocVar();
        var idxVar = method.allocVar(Type.INT_TYPE);
        var charArrVar = method.allocVar();
        var elementVar = method.allocVar();
        var hashVar = method.allocVar(Type.INT_TYPE);
        var iVar = method.allocVar(Type.INT_TYPE);
        var xorKey = method.allocVar(Type.INT_TYPE);
        var resultVar = method.allocVar();

        var loop = new LabelNode();
        var afterLoop = new LabelNode();
        var cacheMiss = new LabelNode();

        var builder = new InsnBuilder()
                .label(new LabelNode())
                ._var(ILOAD, idxValVar)
                .add(context.properties().add(ASMUtils.pushInt(idxXor), Property.IGNORE_INTEGER))
                .ixor()
                ._var(ISTORE, idxVar);

        if (!ephemeral && cacheName != null) {
            builder.label(new LabelNode())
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

        builder.field(GETSTATIC, clazz.name(), fieldName, "[Ljava/lang/String;")
                ._var(ILOAD, idxVar)
                .aaload()
                .method(INVOKEVIRTUAL, "java/lang/String", "toCharArray", "()[C")
                ._var(ASTORE, charArrVar);

        if (probeClass != null && probeGen != null && probeGen.walkerField != null && probeInstanceField != null) {
            builder.field(GETSTATIC, probeClass.name(), probeGen.walkerField.name(), probeGen.walkerField.desc())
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
            builder.type(NEW, "java/lang/Throwable")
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

        builder.label(new LabelNode())
                ._int(0)
                ._var(ISTORE, iVar)

                .label(new LabelNode())
                ._var(ALOAD, charArrVar)
                .arraylength()
                .jump(IFLE, afterLoop)

                .label(loop)
                ._var(ILOAD, iVar)
                .add(context.properties().add(ASMUtils.pushInt(keys.length - 1), Property.IGNORE_INTEGER))
                .iand();

        var end = new LabelNode();
        var routeBuilder = new InsnBuilder();
        var lbls = new LabelNode[keys.length];

        for (int i = 0; i < keys.length; i++) {
            var route = new LabelNode();
            lbls[i] = route;

            routeBuilder
                    .label(route)
                    .add(context.properties().add(ASMUtils.pushInt(keys[i]), Property.IGNORE_INTEGER))
                    ._var(ISTORE, xorKey)
                    ._goto(end);
        }

        builder.tableswitch(lbls[0], 0, keys.length - 1, lbls)
                .add(routeBuilder)

                .label(end)
                ._var(ALOAD, charArrVar)
                ._var(ILOAD, iVar)

                ._var(ALOAD, charArrVar)
                ._var(ILOAD, iVar)
                .caload()
                ._var(ILOAD, xorKey)
                .ixor()
                ._var(ILOAD, xorValueVar)
                .add(context.properties().add(ASMUtils.pushInt(16), Property.IGNORE_INTEGER))
                .ishr()
                .ixor()
                ._var(ILOAD, hashVar)
                .ixor()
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
            builder.method(INVOKEVIRTUAL, "java/lang/String", "intern", "()Ljava/lang/String;")
                    ._var(ASTORE, resultVar)
                    .field(GETSTATIC, clazz.name(), cacheName, "[Ljava/lang/Object;")
                    ._var(ILOAD, idxVar)
                    ._var(ALOAD, resultVar)
                    .aastore();
        } else {
            var zeroLoop = new LabelNode();
            var afterZero = new LabelNode();
            builder._var(ASTORE, resultVar)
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

        builder._var(ALOAD, resultVar)
                ._areturn();

        method.insns().add(builder.result());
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

        var key = rng.nextInt() >> 16;
        var encryptedString = CryptUtils.xor(str, key ^ traceKey, keys, keys[0]);
        var idx = strings.size();
        var idxVal = idx ^ idxXor;

        var builder = new InsnBuilder().add(context.properties().add(ASMUtils.pushInt(idxVal), Property.IGNORE_INTEGER));
        if (method.canSalt(frames.get(callSite))) {
            var mask = method.seed();
            var masked = method.salt().value() & mask;

            builder
                    .add(method.salt().load())
                    ._int(mask)
                    .iand()
                    ._int(masked ^ (key << 16))
                    .ixor();
        } else {
            builder._int((key << 16) | rng.nextInt(Short.MAX_VALUE)).addProps(context, Property.IGNORE_INTEGER);
        }
        builder.add(context.properties().add(new MethodInsnNode(INVOKESTATIC, method.owner().name(), decryptorName, "(II)Ljava/lang/String;", method.owner().isInterface()), Property.IGNORE_REF_OBFUSCATION));
        strings.add(encryptedString);

        return builder.result();
    }

    @Override
    public void setName(String name) {
        this.decryptorName = name;
    }

    @Override
    public String getDescriptor() {
        return "(II)Ljava/lang/String;";
    }
}
