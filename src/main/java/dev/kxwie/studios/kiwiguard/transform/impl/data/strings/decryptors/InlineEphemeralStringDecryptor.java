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
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import dev.kxwie.studios.kiwiguard.utils.MathPermutations;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.List;
import java.util.Map;
import java.util.Random;

public class InlineEphemeralStringDecryptor implements IStringDecryptor {
    private static final String DESC = "(Ljava/lang/String;II)Ljava/lang/String;";

    private String decryptorName;
    private final Random rng;
    private final JClass probeClass;
    private final JField probeInstanceField;
    private final StackFrameProbeClassGenerator probeGen;
    private final boolean useStackWalker;
    private final long buildSecret;
    private final long fallbackSeed;
    private final MathPermutations.ArxMix64 mixer;
    private final int family;
    private final long fbMul;
    private final int charRot;

    public InlineEphemeralStringDecryptor(
            Random rng,
            JClass probeClass,
            JField probeInstanceField,
            StackFrameProbeClassGenerator probeGen,
            boolean useStackWalker
    ) {
        this.rng = rng;
        this.probeClass = probeClass;
        this.probeInstanceField = probeInstanceField;
        this.probeGen = probeGen;
        this.useStackWalker = useStackWalker;
        this.buildSecret = rng.nextLong();
        this.fallbackSeed = rng.nextLong();
        this.mixer = MathPermutations.ArxMix64.random(rng);
        this.family = rng.nextInt(3);
        long fm = rng.nextLong() | 1L;
        this.fbMul = (fm == 1L || fm == -1L) ? 0x6A09E667F3BCC909L : fm;
        this.charRot = 3 + rng.nextInt(11);
    }

    public InlineEphemeralStringDecryptor(Random rng, JClass probeClass, JField probeInstanceField, boolean useStackWalker) {
        this(rng, probeClass, probeInstanceField, null, useStackWalker);
    }

    private static int permPos(int i, int len) {
        return (i & 1) == 0 ? (i >>> 1) : (len - 1 - (i >>> 1));
    }

    @Override
    public void generate(Context context, JClass clazz, String fieldName, String cacheName) {
        int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC;
        var method = clazz.createMethod(access, decryptorName, DESC);

        int blobVar = method.allocVar();
        int siteKeyVar = method.allocVar(Type.INT_TYPE);
        int saltMixVar = method.allocVar(Type.INT_TYPE);

        int stateVar = method.allocVar(Type.LONG_TYPE);
        int zVar = method.allocVar(Type.LONG_TYPE);
        int inVar = method.allocVar();
        int outVar = method.allocVar();
        int lenVar = method.allocVar(Type.INT_TYPE);
        int iVar = method.allocVar(Type.INT_TYPE);
        int posVar = method.allocVar(Type.INT_TYPE);
        int cVar = method.allocVar(Type.INT_TYPE);
        int kVar = method.allocVar(Type.INT_TYPE);
        int resVar = method.allocVar();

        var decLoop = new LabelNode();
        var oddPos = new LabelNode();
        var havePos = new LabelNode();
        var afterDec = new LabelNode();
        var zeroLoop = new LabelNode();
        var afterZero = new LabelNode();

        var body = new InsnBuilder(method.insns())
                .label(new LabelNode());

        if (useStackWalker) {
            if (probeGen != null && probeGen.walkerField != null) {
                body.field(GETSTATIC, probeClass.name(), probeGen.walkerField.name(), probeGen.walkerField.desc());
            } else {
                body.field(GETSTATIC, "java/lang/StackWalker$Option", "RETAIN_CLASS_REFERENCE", "Ljava/lang/StackWalker$Option;")
                        .method(INVOKESTATIC, "java/lang/StackWalker", "getInstance", "(Ljava/lang/StackWalker$Option;)Ljava/lang/StackWalker;");
            }
            body.field(GETSTATIC, probeClass.name(), probeInstanceField.name(), probeInstanceField.desc())
                    .method(INVOKEVIRTUAL, "java/lang/StackWalker", "walk", "(Ljava/util/function/Function;)Ljava/lang/Object;")
                    .type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J");
        } else {
            body._long(buildSecret ^ fallbackSeed);
        }

        body._var(ILOAD, siteKeyVar)
                .i2l()
                ._long(mixer.saltA())
                .lmul()
                .lxor()
                ._var(ILOAD, saltMixVar)
                .i2l()
                ._int(32)
                .lshl()
                ._var(ILOAD, saltMixVar)
                .i2l()
                ._long(0xFFFFFFFFL)
                .land()
                .lor()
                .lxor()
                ._long(buildSecret)
                .lxor();

        if (clazz.hasSalt()) {
            body.add(clazz.salt().load())
                    .i2l()
                    ._long(mixer.saltB())
                    .lmul()
                    .lxor();
        }

        body._var(LSTORE, stateVar)
                ._var(ALOAD, blobVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "toCharArray", "()[C")
                ._var(ASTORE, inVar)
                ._var(ALOAD, inVar)
                .arraylength()
                ._var(ISTORE, lenVar)
                ._var(ILOAD, lenVar)
                .newarray(T_CHAR)
                ._var(ASTORE, outVar)
                ._int(0)
                ._var(ISTORE, iVar)
                ._var(ILOAD, lenVar)
                .jump(IFLE, afterDec)
                .label(decLoop)
                ._var(LLOAD, stateVar)
                ._long(mixer.gamma())
                .ladd()
                .dup2()
                ._var(LSTORE, stateVar)
                ._var(LSTORE, zVar);

        mixer.emitMix64InPlace(body, zVar);

        body._var(ILOAD, iVar)
                ._int(1)
                .iand()
                .jump(IFNE, oddPos)
                ._var(ILOAD, iVar)
                ._int(1)
                .iushr()
                ._var(ISTORE, posVar)
                ._goto(havePos)
                .label(oddPos)
                ._var(ILOAD, lenVar)
                ._int(1)
                .isub()
                ._var(ILOAD, iVar)
                ._int(1)
                .iushr()
                .isub()
                ._var(ISTORE, posVar)
                .label(havePos)
                ._var(ALOAD, inVar)
                ._var(ILOAD, posVar)
                .caload()
                ._var(ISTORE, cVar)
                ._var(LLOAD, zVar)
                .l2i()
                ._var(LLOAD, zVar)
                ._int(16)
                .lushr()
                .l2i()
                .ixor()
                ._var(ISTORE, kVar);

        if (family == 0) {
            body._var(ALOAD, outVar)
                    ._var(ILOAD, iVar)
                    ._var(ILOAD, cVar)
                    ._var(ILOAD, kVar)
                    .ixor()
                    .i2c()
                    .castore();
        } else if (family == 1) {
            body._var(ALOAD, outVar)
                    ._var(ILOAD, iVar)
                    ._var(ILOAD, cVar)
                    ._var(ILOAD, kVar)
                    .isub()
                    .i2c()
                    .castore()
                    ._var(LLOAD, stateVar)
                    ._var(ILOAD, cVar)
                    .i2l()
                    ._long(fbMul)
                    .lmul()
                    .lxor()
                    ._var(LSTORE, stateVar);
        } else {
            body._var(ILOAD, cVar)
                    ._int(16 - charRot)
                    .ishl()
                    ._var(ILOAD, cVar)
                    ._int(charRot)
                    .iushr()
                    .ior()
                    ._int(0xFFFF)
                    .iand()
                    ._var(ILOAD, kVar)
                    .ixor()
                    .i2c()
                    ._var(ISTORE, kVar)
                    ._var(ALOAD, outVar)
                    ._var(ILOAD, iVar)
                    ._var(ILOAD, kVar)
                    .castore()
                    ._var(LLOAD, stateVar)
                    ._var(ILOAD, cVar)
                    .i2l()
                    ._long(fbMul)
                    .lmul()
                    .lxor()
                    ._var(LSTORE, stateVar);
        }

        body.iinc(iVar, 1)
                ._var(ILOAD, iVar)
                ._var(ILOAD, lenVar)
                .jump(IF_ICMPLT, decLoop)
                .label(afterDec)
                .type(NEW, "java/lang/String")
                .dup()
                ._var(ALOAD, outVar)
                .method(INVOKESPECIAL, "java/lang/String", "<init>", "([C)V")
                ._var(ASTORE, resVar)
                ._int(0)
                ._var(ISTORE, iVar)
                ._var(ILOAD, lenVar)
                .jump(IFLE, afterZero)
                .label(zeroLoop)
                ._var(ALOAD, outVar)
                ._var(ILOAD, iVar)
                ._int(0)
                .castore()
                ._var(ALOAD, inVar)
                ._var(ILOAD, iVar)
                ._int(0)
                .castore()
                .iinc(iVar, 1)
                ._var(ILOAD, iVar)
                ._var(ILOAD, lenVar)
                .jump(IF_ICMPLT, zeroLoop)
                .label(afterZero)
                ._var(ALOAD, resVar)
                ._areturn();

        method.properties().add(Property.STRING_DECRYPTOR);
    }

    @Override
    public InsnList addAndCall(
            Context context,
            JMethod method,
            AbstractInsnNode callSite,
            Map<AbstractInsnNode, SimpleFrame> frames,
            List<String> strings,
            String str
    ) {
        var owner = method.owner();
        long callerHash;
        if (useStackWalker) {
            callerHash = probeGen != null
                    ? probeGen.computeCallerHashForProbe(owner.name().replace('/', '.'), method.name(), method.desc())
                    : StackFrameProbeClassGenerator.computeCallerHash(owner.name().replace('/', '.'), method.name(), method.desc());
        } else {
            callerHash = buildSecret ^ fallbackSeed;
        }

        int siteKey = rng.nextInt();
        int saltMix = rng.nextInt();

        long state = callerHash
                ^ (((long) siteKey) * mixer.saltA())
                ^ ((((long) saltMix) << 32) | (((long) saltMix) & 0xFFFFFFFFL))
                ^ buildSecret;
        if (owner.hasSalt()) {
            state ^= ((long) owner.salt().value()) * mixer.saltB();
        }

        var plain = str.toCharArray();
        var enc = new char[plain.length];
        for (int i = 0; i < plain.length; i++) {
            state += mixer.gamma();
            long z = mixer.mix64(state);
            int k = ((int) z) ^ ((int) (z >>> 16));
            char cipher;
            if (family == 0) {
                cipher = (char) (plain[i] ^ k);
            } else if (family == 1) {
                cipher = (char) (plain[i] + k);
                state ^= ((long) cipher) * fbMul;
            } else {
                int x = (plain[i] ^ k) & 0xFFFF;
                int rot = ((x << charRot) | (x >>> (16 - charRot))) & 0xFFFF;
                cipher = (char) rot;
                state ^= ((long) cipher) * fbMul;
            }
            enc[permPos(i, plain.length)] = cipher;
        }
        var encryptedBlob = new String(enc);

        var builder = new InsnBuilder()
                .add(context.properties().add(new LdcInsnNode(encryptedBlob), Property.IGNORE_STRING))
                .add(context.properties().add(ASMUtils.pushInt(siteKey), Property.IGNORE_INTEGER));

        if (method.canSalt(frames.get(callSite))) {
            int mask = method.seed();
            int masked = method.salt().value() & mask;
            builder.add(method.salt().load())
                    .add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER))
                    .iand()
                    .add(context.properties().add(ASMUtils.pushInt(masked ^ saltMix), Property.IGNORE_INTEGER))
                    .ixor();
        } else {
            builder.add(context.properties().add(ASMUtils.pushInt(saltMix), Property.IGNORE_INTEGER));
        }

        builder.add(context.properties().add(
                new MethodInsnNode(INVOKESTATIC, owner.name(), decryptorName, DESC, owner.isInterface()),
                Property.IGNORE_REF_OBFUSCATION
        ));
        strings.add(encryptedBlob);
        return builder.result();
    }

    @Override
    public void setName(String name) {
        this.decryptorName = name;
    }

    @Override
    public String getDescriptor() {
        return DESC;
    }

    @Override
    public boolean needsCacheField() {
        return false;
    }

    @Override
    public boolean needsBackingField() {
        return false;
    }
}
