package dev.kxwie.studios.kiwiguard.classgen.impl;

import dev.kxwie.studios.kiwiguard.classgen.IClassGen;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import dev.kxwie.studios.kiwiguard.utils.MathPermutations;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LabelNode;

import java.util.Random;

public class SaltDispatcherClassGenerator implements IClassGen, Opcodes {
    private static final int PRIVATE_STATIC = ACC_PRIVATE | ACC_STATIC;
    private static final int PUBLIC_STATIC = ACC_PUBLIC | ACC_STATIC;
    private static final String MAP_TYPE = "Ljava/util/Map;";

    private JField indyDispatcherClassField;
    private JClass clazz;
    private long mixerSeed;
    private MathPermutations.ArxMix64 arxMix;
    private long hashOffset;
    private long hashPrime;

    @Override
    public JClass create(Context context) {
        var rng = context.random("saltDispatcher");
        mixerSeed = rng.nextLong();
        arxMix = MathPermutations.ArxMix64.random(rng);
        hashOffset = rng.nextLong() | 1L;
        long hp = rng.nextLong() | 1L;
        hashPrime = (hp == 1L || hp == -1L) ? 0x100000001b3L : hp;
        clazz = context.createClass("java/lang/Object", ACC_PUBLIC);
        clazz.properties().add(Property.SYNTHETIC_HELPER);

        var initializedValues = clazz.createField(PRIVATE_STATIC, context.dictionary().newFieldName(clazz, MAP_TYPE), MAP_TYPE);
        indyDispatcherClassField = clazz.createField(PUBLIC_STATIC, context.dictionary().newFieldName(clazz, "Ljava/lang/Class;"), "Ljava/lang/Class;");

        var hasher = generateHasher(context);
        var mixer = generateMixer(context);
        var derive = createDeriveMethod(context, hasher, mixer);
        var deriveRecord = createDeriveRecordMethod(context, initializedValues, hasher, mixer);
        var deriveOrdered = createOrderedDeriveMethod(context, initializedValues, hasher, mixer);

        initialize(context, rng, derive, deriveRecord, deriveOrdered);
        initializeFields(initializedValues);
        return clazz;
    }

    private void initialize(Context context, Random rng, JMethod derive, JMethod deriveRecord, JMethod deriveOrdered) {
        for (var c : context.classes()) {
            if (!c.hasSalt())
                continue;

            var name = c.name().replace('/', '.');
            long nameHash = customHash(name);
            long keyA = rng.nextLong();
            int mixed = arxMix.mix32(nameHash ^ keyA ^ mixerSeed);
            int targetSalt = c.salt().value();
            boolean hasOrder = c.hasFirstInitializerClass() && c.getFirstInitializerClass().hasSalt();
            boolean isDependency = !c.initializes().isEmpty();

            int rawKeyB = hasOrder
                    ? (targetSalt ^ mixed ^ c.getFirstInitializerClass().salt().value())
                    : (targetSalt ^ mixed);
            int maskedKeyB = rawKeyB ^ ((int) (keyA ^ (keyA >>> 32)));

            var list = new InsnBuilder();
            list.label(new LabelNode())
                    .method(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                    .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                    ._long(keyA)
                    .add(context.properties().add(ASMUtils.pushInt(maskedKeyB), Property.IGNORE_INTEGER));

            if (hasOrder) {
                long initHash = customHash(c.getFirstInitializerClass().name().replace('/', '.'));
                list._long(initHash)
                        .method(INVOKESTATIC, clazz.name(), deriveOrdered.name(), deriveOrdered.desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION);
            } else if (isDependency) {
                list.method(INVOKESTATIC, clazz.name(), deriveRecord.name(), deriveRecord.desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION);
            } else {
                list.method(INVOKESTATIC, clazz.name(), derive.name(), derive.desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION);
            }

            list.add(c.salt().store());

            var clinit = c.findOrCreateClinit();
            clinit.setSafeInsn(list.result().getLast());
            clinit.insns().insert(list.result());
        }
    }

    private void initializeFields(JField initializedValues) {
        var clinit = clazz.findOrCreateClinit();
        var builder = new InsnBuilder();
        builder.label(new LabelNode())
                .type(NEW, "java/util/concurrent/ConcurrentHashMap")
                .dup()
                .method(INVOKESPECIAL, "java/util/concurrent/ConcurrentHashMap", "<init>", "()V")
                .field(PUTSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc());
        clinit.insns().insert(builder.result());
    }

    private JMethod createDeriveMethod(Context context, JMethod hasher, JMethod mixer) {
        var desc = "(Ljava/lang/Object;JI)I";
        var method = clazz.createMethod(PUBLIC_STATIC, context.dictionary().newMethodName(clazz, desc), desc);
        var objLocal = method.allocVar();
        var keyALocal = method.allocVar(Type.LONG_TYPE);
        var keyBLocal = method.allocVar(Type.INT_TYPE);

        new InsnBuilder(method.insns())
                .label(new LabelNode())
                ._var(ALOAD, objLocal)
                .type(CHECKCAST, "java/lang/Class")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                ._var(LLOAD, keyALocal)
                .lxor()
                ._long(mixerSeed)
                .lxor()
                .method(INVOKESTATIC, clazz.name(), mixer.name(), mixer.desc())
                ._var(ILOAD, keyBLocal)
                .ixor()
                ._var(LLOAD, keyALocal)
                .dup2()
                ._int(32)
                .lushr()
                .lxor()
                .l2i()
                .ixor()
                ._ireturn();

        return method;
    }

    private JMethod createDeriveRecordMethod(Context context, JField initializedValues, JMethod hasher, JMethod mixer) {
        var desc = "(Ljava/lang/Object;JI)I";
        var method = clazz.createMethod(PUBLIC_STATIC, context.dictionary().newMethodName(clazz, desc), desc);
        var objLocal = method.allocVar();
        var keyALocal = method.allocVar(Type.LONG_TYPE);
        var keyBLocal = method.allocVar(Type.INT_TYPE);
        var nameHashLocal = method.allocVar(Type.LONG_TYPE);
        var resLocal = method.allocVar(Type.INT_TYPE);

        new InsnBuilder(method.insns())
                .label(new LabelNode())
                ._var(ALOAD, objLocal)
                .type(CHECKCAST, "java/lang/Class")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                .dup2()
                ._var(LSTORE, nameHashLocal)
                ._var(LLOAD, keyALocal)
                .lxor()
                ._long(mixerSeed)
                .lxor()
                .method(INVOKESTATIC, clazz.name(), mixer.name(), mixer.desc())
                ._var(ILOAD, keyBLocal)
                .ixor()
                ._var(LLOAD, keyALocal)
                .dup2()
                ._int(32)
                .lushr()
                .lxor()
                .l2i()
                .ixor()
                ._var(ISTORE, resLocal)
                .field(GETSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc())
                ._var(LLOAD, nameHashLocal)
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                ._var(ILOAD, resLocal)
                .method(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")
                .method(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true)
                .pop()
                ._var(ILOAD, resLocal)
                ._ireturn();

        return method;
    }

    private JMethod createOrderedDeriveMethod(Context context, JField initializedValues, JMethod hasher, JMethod mixer) {
        var desc = "(Ljava/lang/Object;JIJ)I";
        var method = clazz.createMethod(PUBLIC_STATIC, context.dictionary().newMethodName(clazz, desc), desc);
        var objLocal = method.allocVar();
        var keyALocal = method.allocVar(Type.LONG_TYPE);
        var keyBLocal = method.allocVar(Type.INT_TYPE);
        var initHashLocal = method.allocVar(Type.LONG_TYPE);

        var callerSalt = method.allocVar(Type.INT_TYPE);
        var foundVal = method.allocVar();
        var nameHashLocal = method.allocVar(Type.LONG_TYPE);
        var resLocal = method.allocVar(Type.INT_TYPE);
        var doneLookup = new LabelNode();

        new InsnBuilder(method.insns())
                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, callerSalt)
                .field(GETSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc())
                ._var(LLOAD, initHashLocal)
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                .method(INVOKEINTERFACE, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", true)
                ._var(ASTORE, foundVal)
                ._var(ALOAD, foundVal)
                .jump(IFNULL, doneLookup)
                ._var(ALOAD, foundVal)
                .type(CHECKCAST, "java/lang/Integer")
                .method(INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I")
                ._var(ISTORE, callerSalt)
                .label(doneLookup)
                ._var(ALOAD, objLocal)
                .type(CHECKCAST, "java/lang/Class")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                .dup2()
                ._var(LSTORE, nameHashLocal)
                ._var(LLOAD, keyALocal)
                .lxor()
                ._long(mixerSeed)
                .lxor()
                .method(INVOKESTATIC, clazz.name(), mixer.name(), mixer.desc())
                ._var(ILOAD, keyBLocal)
                .ixor()
                ._var(LLOAD, keyALocal)
                .dup2()
                ._int(32)
                .lushr()
                .lxor()
                .l2i()
                .ixor()
                ._var(ILOAD, callerSalt)
                .ixor()
                ._var(ISTORE, resLocal)
                .field(GETSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc())
                ._var(LLOAD, nameHashLocal)
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                ._var(ILOAD, resLocal)
                .method(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")
                .method(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true)
                .pop()
                ._var(ILOAD, resLocal)
                ._ireturn();

        return method;
    }

    private long customHash(String s) {
        long h = hashOffset;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= hashPrime;
        }
        return h;
    }

    private JMethod generateMixer(Context context) {
        var desc = "(J)I";
        var method = clazz.createMethod(PRIVATE_STATIC, context.dictionary().newMethodName(clazz, desc), desc);
        var zVar = method.allocVar(Type.LONG_TYPE);

        var b = new InsnBuilder(method.insns())
                .label(new LabelNode());
        arxMix.emitMix64InPlace(b, zVar);
        b._var(LLOAD, zVar)
                .dup2()
                ._int(32)
                .lushr()
                .lxor()
                .l2i()
                ._ireturn();

        return method;
    }

    private JMethod generateHasher(Context context) {
        var desc = "(Ljava/lang/String;)J";
        var method = clazz.createMethod(PRIVATE_STATIC, context.dictionary().newMethodName(clazz, desc), desc);

        var strVar = method.allocVar();
        var hashVar = method.allocVar(Type.LONG_TYPE);
        var iVar = method.allocVar(Type.INT_TYPE);

        var loopLabel = new LabelNode();
        var endLabel = new LabelNode();

        new InsnBuilder(method.insns())
                .label(new LabelNode())
                ._long(hashOffset)
                ._var(LSTORE, hashVar)
                ._int(0)
                ._var(ISTORE, iVar)
                .label(loopLabel)
                ._var(ILOAD, iVar)
                ._var(ALOAD, strVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "length", "()I")
                .jump(IF_ICMPGE, endLabel)
                ._var(LLOAD, hashVar)
                ._var(ALOAD, strVar)
                ._var(ILOAD, iVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C")
                .i2l()
                .lxor()
                ._long(hashPrime)
                .lmul()
                ._var(LSTORE, hashVar)
                .iinc(iVar, 1)
                ._goto(loopLabel)
                .label(endLabel)
                ._var(LLOAD, hashVar)
                ._lreturn();

        return method;
    }

    public void setIndyField(JClass indyClass) {
        if (clazz == null || indyClass == null)
            return;

        var clinit = clazz.findOrCreateClinit();
        var builder = new InsnBuilder()
                .label(new LabelNode())
                ._const(indyClass.type())
                .field(PUTSTATIC, clazz.name(), indyDispatcherClassField.name(), indyDispatcherClassField.desc());

        AbstractInsnNode ret = null;
        for (var insn : clinit.insns()) {
            if (insn.getOpcode() == RETURN) {
                ret = insn;
                break;
            }
        }
        if (ret != null) {
            clinit.insns().insertBefore(ret, builder.result());
        } else {
            clinit.insns().add(builder.result());
        }
    }

    public static long hash(String s) {
        return MathPermutations.fnv1a64(s);
    }
}
