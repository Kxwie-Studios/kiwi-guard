package dev.kxwie.studios.kiwiguard.transform.impl.data;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

public class NumberObfuscationTransformer extends Transformer {
    private final Setting<Boolean> longs = setting("longs", true);
    private final Setting<Boolean> floats = setting("floats", true);
    private final Setting<Boolean> doubles = setting("doubles", true);

    public NumberObfuscationTransformer() {
        super("Number Obfuscation", "obfuscateNumbers");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);

        for (var clazz : context.transformTargets()) {
            if (clazz.isModule())
                continue;
            if (Exclusions.NUMBER_OBFUSCATE.excluded(clazz))
                continue;

            for (var method : clazz.methods()) {
                if (Exclusions.NUMBER_OBFUSCATE.excluded(method))
                    continue;

                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_MBA))
                    continue;

                if (method.insns().size() == 0)
                    continue;

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                for (var insn : method.insns().toArray()) {
                    if (context.properties().get(insn).has(Property.IGNORE_INTEGER))
                        continue;

                    var frame = frames.get(insn);
                    if (frame == null)
                        continue;

                    InsnList replacement = null;
                    if (longs.value() && isLongPush(insn)) {
                        replacement = obfuscateLong(context, method, frame, extractLong(insn), rng);
                    } else if (floats.value() && isFloatPush(insn)) {
                        replacement = obfuscateFloat(context, method, frame, extractFloat(insn), rng);
                    } else if (doubles.value() && isDoublePush(insn)) {
                        replacement = obfuscateDouble(context, method, frame, extractDouble(insn), rng);
                    }

                    if (replacement != null) {
                        method.insns().insertBefore(insn, replacement);
                        method.insns().remove(insn);
                        markChange();
                    }
                }
            }
        }
    }

    private InsnList obfuscateLong(Context context, JMethod method, SimpleFrame frame, long value, java.util.Random rng) {
        var list = new InsnList();
        if (method.canSalt(frame)) {
            int saltMask = method.seed();
            long saltPart = (long) (method.salt().value() & saltMask);
            long randKey = rng.nextLong();
            long encoded = value ^ saltPart ^ randKey;

            list.add(method.salt().load());
            list.add(context.properties().add(ASMUtils.pushInt(saltMask), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IAND));
            list.add(new InsnNode(I2L));
            list.add(new LdcInsnNode(randKey));
            list.add(new InsnNode(LXOR));
            list.add(new LdcInsnNode(encoded));
            list.add(new InsnNode(LXOR));
        } else {
            long key = rng.nextLong();
            list.add(new LdcInsnNode(key));
            list.add(new LdcInsnNode(value ^ key));
            list.add(context.properties().add(new InsnNode(LXOR), Property.IGNORE_MBA));
        }
        return list;
    }

    private InsnList obfuscateFloat(Context context, JMethod method, SimpleFrame frame, float value, java.util.Random rng) {
        int rawBits = Float.floatToRawIntBits(value);
        var list = new InsnList();
        if (method.canSalt(frame)) {
            int mask = method.seed();
            int masked = method.salt().value() & mask;
            list.add(method.salt().load());
            list.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IAND));
            list.add(context.properties().add(ASMUtils.pushInt(masked ^ rawBits), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IXOR));
        } else {
            int key = rng.nextInt();
            list.add(context.properties().add(ASMUtils.pushInt(key), Property.IGNORE_INTEGER));
            list.add(context.properties().add(ASMUtils.pushInt(rawBits ^ key), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IXOR));
        }
        list.add(context.properties().add(
                new MethodInsnNode(INVOKESTATIC, "java/lang/Float", "intBitsToFloat", "(I)F", false),
                Property.IGNORE_REF_OBFUSCATION
        ));
        return list;
    }

    private InsnList obfuscateDouble(Context context, JMethod method, SimpleFrame frame, double value, java.util.Random rng) {
        long rawBits = Double.doubleToRawLongBits(value);
        var list = obfuscateLong(context, method, frame, rawBits, rng);
        list.add(context.properties().add(
                new MethodInsnNode(INVOKESTATIC, "java/lang/Double", "longBitsToDouble", "(J)D", false),
                Property.IGNORE_REF_OBFUSCATION
        ));
        return list;
    }

    private static boolean isLongPush(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        return op == LCONST_0 || op == LCONST_1 || (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Long);
    }

    private static long extractLong(AbstractInsnNode insn) {
        if (insn.getOpcode() == LCONST_0) return 0L;
        if (insn.getOpcode() == LCONST_1) return 1L;
        return (Long) ((LdcInsnNode) insn).cst;
    }

    private static boolean isFloatPush(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        return op == FCONST_0 || op == FCONST_1 || op == FCONST_2
                || (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Float);
    }

    private static float extractFloat(AbstractInsnNode insn) {
        if (insn.getOpcode() == FCONST_0) return 0.0f;
        if (insn.getOpcode() == FCONST_1) return 1.0f;
        if (insn.getOpcode() == FCONST_2) return 2.0f;
        return (Float) ((LdcInsnNode) insn).cst;
    }

    private static boolean isDoublePush(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        return op == DCONST_0 || op == DCONST_1
                || (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Double);
    }

    private static double extractDouble(AbstractInsnNode insn) {
        if (insn.getOpcode() == DCONST_0) return 0.0;
        if (insn.getOpcode() == DCONST_1) return 1.0;
        return (Double) ((LdcInsnNode) insn).cst;
    }
}
