package dev.kxwie.studios.kiwiguard.transform.impl.data;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

public class ArithmeticObfuscationTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 3000;

    private final Setting<Integer> density = setting("density", 2);
    private final Setting<Boolean> longs = setting("longs", true);

    public ArithmeticObfuscationTransformer() {
        super("Arithmetic MBA Obfuscation", "obfuscateArithmetic");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int stride = Math.max(1, density.value());

        for (var clazz : context.classes()) {
            if (Exclusions.ARITHMETIC_OBFUSCATE.excluded(clazz))
                continue;

            for (var method : clazz.methods()) {
                if (cantEditMethod(clazz, method))
                    continue;
                if (Exclusions.ARITHMETIC_OBFUSCATE.excluded(method))
                    continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR))
                    continue;
                if (method.insns().size() == 0 || method.insns().size() > MAX_METHOD_INSNS)
                    continue;

                int intA = -1, intB = -1;
                int longA = -1, longB = -1;
                int seen = 0;
                int replaced = 0;

                for (var insn : method.insns().toArray()) {
                    if (context.properties().get(insn).has(Property.IGNORE_INTEGER))
                        continue;

                    int op = insn.getOpcode();
                    boolean isIntOp = op == IADD || op == ISUB || op == IXOR || op == IAND || op == IOR;
                    boolean isLongOp = longs.value() && (op == LADD || op == LSUB || op == LXOR);
                    if (!isIntOp && !isLongOp)
                        continue;

                    seen++;
                    if (stride > 1 && (seen % stride != 0) && rng.nextInt(stride) != 0)
                        continue;

                    if (method.insns().size() > MAX_METHOD_INSNS)
                        break;

                    InsnList mba;
                    if (isIntOp) {
                        if (intA == -1) {
                            intA = method.allocVar(Type.INT_TYPE);
                            intB = method.allocVar(Type.INT_TYPE);
                        }
                        mba = buildIntMba(op, intA, intB);
                    } else {
                        if (longA == -1) {
                            longA = method.allocVar(Type.LONG_TYPE);
                            longB = method.allocVar(Type.LONG_TYPE);
                        }
                        mba = buildLongMba(op, longA, longB);
                    }

                    method.insns().insertBefore(insn, mba);
                    method.insns().remove(insn);
                    replaced++;
                }

                if (replaced > 0) {
                    markChange();
                }
            }
        }
    }

    private static InsnList buildIntMba(int op, int a, int b) {
        var list = new InsnList();
        list.add(new VarInsnNode(ISTORE, b));
        list.add(new VarInsnNode(ISTORE, a));

        switch (op) {
            case IADD -> {
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IXOR));
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IAND));
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(ISHL));
                list.add(new InsnNode(IADD));
            }
            case ISUB -> {
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(ICONST_M1));
                list.add(new InsnNode(IXOR));
                list.add(new InsnNode(IAND));
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new InsnNode(ICONST_M1));
                list.add(new InsnNode(IXOR));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IAND));
                list.add(new InsnNode(ISUB));
            }
            case IXOR -> {
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IOR));
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IAND));
                list.add(new InsnNode(ISUB));
            }
            case IOR -> {
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IXOR));
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IAND));
                list.add(new InsnNode(IADD));
            }
            case IAND -> {
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IOR));
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(IXOR));
                list.add(new InsnNode(ISUB));
            }
            default -> {}
        }
        return list;
    }

    private static InsnList buildLongMba(int op, int a, int b) {
        var list = new InsnList();
        list.add(new VarInsnNode(LSTORE, b));
        list.add(new VarInsnNode(LSTORE, a));

        switch (op) {
            case LADD -> {
                list.add(new VarInsnNode(LLOAD, a));
                list.add(new VarInsnNode(LLOAD, b));
                list.add(new InsnNode(LXOR));
                list.add(new VarInsnNode(LLOAD, a));
                list.add(new VarInsnNode(LLOAD, b));
                list.add(new InsnNode(LAND));
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(LSHL));
                list.add(new InsnNode(LADD));
            }
            case LSUB -> {
                list.add(new VarInsnNode(LLOAD, a));
                list.add(new VarInsnNode(LLOAD, b));
                list.add(new LdcInsnNode(-1L));
                list.add(new InsnNode(LXOR));
                list.add(new InsnNode(LAND));
                list.add(new VarInsnNode(LLOAD, a));
                list.add(new LdcInsnNode(-1L));
                list.add(new InsnNode(LXOR));
                list.add(new VarInsnNode(LLOAD, b));
                list.add(new InsnNode(LAND));
                list.add(new InsnNode(LSUB));
            }
            case LXOR -> {
                list.add(new VarInsnNode(LLOAD, a));
                list.add(new VarInsnNode(LLOAD, b));
                list.add(new InsnNode(LOR));
                list.add(new VarInsnNode(LLOAD, a));
                list.add(new VarInsnNode(LLOAD, b));
                list.add(new InsnNode(LAND));
                list.add(new InsnNode(LSUB));
            }
            default -> {}
        }
        return list;
    }
}
