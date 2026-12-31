package dev.kxwie.studios.kiwiguard.classgen.impl;

import dev.kxwie.studios.kiwiguard.classgen.IClassGen;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;

import java.util.Random;

public class StackFrameProbeClassGenerator implements IClassGen, Opcodes {
    public JField instanceField;
    private final long hashOffset;
    private final long hashPrime;
    private final long sepA;
    private final long sepB;

    public StackFrameProbeClassGenerator() {
        this.hashOffset = 0xcbf29ce484222325L;
        this.hashPrime = 0x100000001b3L;
        this.sepA = 35L;
        this.sepB = 58L;
    }

    public StackFrameProbeClassGenerator(Random rng) {
        this.hashOffset = rng.nextLong() | 1L;
        long p = (rng.nextLong() | 1L);
        this.hashPrime = (p == 1L || p == -1L) ? 0x100000001b3L : p;
        this.sepA = 17L + rng.nextInt(97);
        this.sepB = 131L + rng.nextInt(97);
    }

    @Override
    public JClass create(Context context) {
        var clazz = context.createClass("java/lang/Object", ACC_PUBLIC | ACC_FINAL);
        clazz.interfaces().add("java/util/function/Function");
        clazz.properties().add(Property.SYNTHETIC_HELPER);

        var instDesc = "L" + clazz.name() + ";";
        instanceField = clazz.createField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(clazz, instDesc), instDesc);

        var init = clazz.createMethod(ACC_PUBLIC, "<init>", "()V");
        new InsnBuilder(init.insns())
                .label(new LabelNode())
                ._var(ALOAD, 0)
                .method(INVOKESPECIAL, "java/lang/Object", "<init>", "()V")
                ._return();

        var clinit = clazz.findOrCreateClinit();
        clinit.insns().insert(new InsnBuilder()
                .label(new LabelNode())
                .type(NEW, clazz.name())
                .dup()
                .method(INVOKESPECIAL, clazz.name(), "<init>", "()V")
                .field(PUTSTATIC, clazz.name(), instanceField.name(), instanceField.desc())
                .result());

        var mixName = context.dictionary().newMethodName(clazz, "(JLjava/lang/String;)J");
        var mixMethod = clazz.createMethod(ACC_PRIVATE | ACC_STATIC, mixName, "(JLjava/lang/String;)J");
        int hVar = mixMethod.allocVar(Type.LONG_TYPE);
        int sVar = mixMethod.allocVar();
        int iVar = mixMethod.allocVar(Type.INT_TYPE);
        var loop = new LabelNode();
        var end = new LabelNode();
        new InsnBuilder(mixMethod.insns())
                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, iVar)
                .label(loop)
                ._var(ILOAD, iVar)
                ._var(ALOAD, sVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "length", "()I")
                .jump(IF_ICMPGE, end)
                ._var(LLOAD, hVar)
                ._var(ALOAD, sVar)
                ._var(ILOAD, iVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C")
                .i2l()
                .lxor()
                ._long(hashPrime)
                .lmul()
                ._var(LSTORE, hVar)
                .iinc(iVar, 1)
                ._goto(loop)
                .label(end)
                ._var(LLOAD, hVar)
                ._lreturn();

        var apply = clazz.createMethod(ACC_PUBLIC, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;");
        apply.allocVar();
        int streamVar = apply.allocVar();
        int itVar = apply.allocVar();
        int frameVar = apply.allocVar();
        int hashVar = apply.allocVar(Type.LONG_TYPE);
        var emptyLbl = new LabelNode();

        new InsnBuilder(apply.insns())
                .label(new LabelNode())
                ._var(ALOAD, streamVar)
                .type(CHECKCAST, "java/util/stream/BaseStream")
                .method(INVOKEINTERFACE, "java/util/stream/BaseStream", "iterator", "()Ljava/util/Iterator;", true)
                ._var(ASTORE, itVar)
                ._var(ALOAD, itVar)
                .method(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", true)
                .jump(IFEQ, emptyLbl)
                ._var(ALOAD, itVar)
                .method(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;", true)
                .pop()
                ._var(ALOAD, itVar)
                .method(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", true)
                .jump(IFEQ, emptyLbl)
                ._var(ALOAD, itVar)
                .method(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;", true)
                .type(CHECKCAST, "java/lang/StackWalker$StackFrame")
                ._var(ASTORE, frameVar)
                ._long(hashOffset)
                ._var(ALOAD, frameVar)
                .method(INVOKEINTERFACE, "java/lang/StackWalker$StackFrame", "getDeclaringClass", "()Ljava/lang/Class;", true)
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), mixName, "(JLjava/lang/String;)J")
                ._long(sepA)
                .lxor()
                ._long(hashPrime)
                .lmul()
                ._var(ALOAD, frameVar)
                .method(INVOKEINTERFACE, "java/lang/StackWalker$StackFrame", "getMethodName", "()Ljava/lang/String;", true)
                .method(INVOKESTATIC, clazz.name(), mixName, "(JLjava/lang/String;)J")
                ._long(sepB)
                .lxor()
                ._long(hashPrime)
                .lmul()
                ._var(ALOAD, frameVar)
                .method(INVOKEINTERFACE, "java/lang/StackWalker$StackFrame", "getDescriptor", "()Ljava/lang/String;", true)
                .method(INVOKESTATIC, clazz.name(), mixName, "(JLjava/lang/String;)J")
                ._var(LSTORE, hashVar)
                ._var(LLOAD, hashVar)
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                ._areturn()
                .label(emptyLbl)
                ._long(0L)
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                ._areturn();

        context.addArtificial(clazz);
        return clazz;
    }

    public long computeCallerHashForProbe(String className, String methodName, String desc) {
        long h = hashOffset;
        h = mixWithPrime(h, className, hashPrime);
        h = (h ^ sepA) * hashPrime;
        h = mixWithPrime(h, methodName, hashPrime);
        h = (h ^ sepB) * hashPrime;
        h = mixWithPrime(h, desc, hashPrime);
        return h;
    }

    public static long computeCallerHash(String className, String methodName, String desc) {
        long h = 0xcbf29ce484222325L;
        h = mixWithPrime(h, className, 0x100000001b3L);
        h = (h ^ 35L) * 0x100000001b3L;
        h = mixWithPrime(h, methodName, 0x100000001b3L);
        h = (h ^ 58L) * 0x100000001b3L;
        h = mixWithPrime(h, desc, 0x100000001b3L);
        return h;
    }

    private static long mixWithPrime(long h, String s, long prime) {
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= prime;
        }
        return h;
    }
}
