package dev.kxwie.studios.kiwiguard.transform.impl.data;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import java.util.Random;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

public class ArithmeticObfuscationTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 3200;

    private final Setting<Integer> density = setting("density", 2);
    private final Setting<Boolean> longs = setting("longs", true);
    private final Setting<Boolean> nested = setting("nested", true);
    private final Setting<Boolean> iinc = setting("iinc", true);

    public ArithmeticObfuscationTransformer() {
        super("Arithmetic MBA Obfuscation", "obfuscateArithmetic");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int stride = Math.max(1, density.value());

        for (var clazz : context.classes()) {
            if (clazz.isModule())
                continue;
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

                    if (insn instanceof IincInsnNode inc && iinc.value()) {
                        seen++;
                        if (stride > 1 && (seen % stride != 0) && rng.nextInt(stride) != 0)
                            continue;
                        if (method.insns().size() > MAX_METHOD_INSNS)
                            break;
                        if (intA == -1) {
                            intA = method.allocVar(Type.INT_TYPE);
                            intB = method.allocVar(Type.INT_TYPE);
                        }
                        var mba = new InsnList();
                        mba.add(new VarInsnNode(ILOAD, inc.var));
                        mba.add(ASMUtils.pushInt(inc.incr));
                        mba.add(buildIntMba(IADD, intA, intB, rng, nested.value()));
                        mba.add(new VarInsnNode(ISTORE, inc.var));
                        method.insns().insertBefore(insn, mba);
                        method.insns().remove(insn);
                        replaced++;
                        continue;
                    }

                    int op = insn.getOpcode();
                    boolean isIntOp = op == IADD || op == ISUB || op == IXOR || op == IAND || op == IOR;
                    boolean isLongOp = longs.value() && (op == LADD || op == LSUB || op == LXOR || op == LAND || op == LOR);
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
                        mba = buildIntMba(op, intA, intB, rng, nested.value());
                    } else {
                        if (longA == -1) {
                            longA = method.allocVar(Type.LONG_TYPE);
                            longB = method.allocVar(Type.LONG_TYPE);
                        }
                        mba = buildLongMba(op, longA, longB, rng);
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

    private static int modInverse32(int odd) {
        int inv = 1;
        for (int i = 0; i < 5; i++) {
            inv *= 2 - odd * inv;
        }
        return inv;
    }

    private static void emitOpaqueZero(InsnList list, int varSlot) {
        list.add(new VarInsnNode(ILOAD, varSlot));
        list.add(new InsnNode(DUP));
        list.add(new InsnNode(ICONST_1));
        list.add(new InsnNode(IADD));
        list.add(new InsnNode(IMUL));
        list.add(new InsnNode(ICONST_1));
        list.add(new InsnNode(IAND));
    }

    private static void emitAffineWrap(InsnList list, Random rng) {
        int m = rng.nextInt() | 1;
        if (m == 1 || m == -1) m = 0x5BD1E995;
        int mInv = modInverse32(m);
        int c = rng.nextInt();
        list.add(ASMUtils.pushInt(m));
        list.add(new InsnNode(IMUL));
        list.add(ASMUtils.pushInt(c));
        list.add(new InsnNode(IADD));
        list.add(ASMUtils.pushInt(mInv));
        list.add(new InsnNode(IMUL));
        list.add(ASMUtils.pushInt(c * mInv));
        list.add(new InsnNode(ISUB));
    }

    private static InsnList buildIntMba(int op, int a, int b, Random rng, boolean allowNested) {
        var list = new InsnList();
        list.add(new VarInsnNode(ISTORE, b));
        list.add(new VarInsnNode(ISTORE, a));
        int variant = rng.nextInt(allowNested ? 4 : 3);

        switch (op) {
            case IADD -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(IADD));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 2) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IADD));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IADD));
                    emitOpaqueZero(list, a);
                    list.add(new InsnNode(IXOR));
                }
            }
            case ISUB -> {
                if (variant == 0) {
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
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 2) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(ISUB));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(ISUB));
                    emitOpaqueZero(list, b);
                    list.add(new InsnNode(IADD));
                }
            }
            case IXOR -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 2) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IOR));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                    emitAffineWrap(list, rng);
                }
            }
            case IOR -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IADD));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 2) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                    emitAffineWrap(list, rng);
                }
            }
            case IAND -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 2) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ISUB));
                    emitAffineWrap(list, rng);
                }
            }
            default -> {}
        }

        if (allowNested && variant < 3 && rng.nextInt(3) == 0) {
            emitAffineWrap(list, rng);
        }
        return list;
    }

    private static InsnList buildLongMba(int op, int a, int b, Random rng) {
        var list = new InsnList();
        list.add(new VarInsnNode(LSTORE, b));
        list.add(new VarInsnNode(LSTORE, a));
        int variant = rng.nextInt(3);

        switch (op) {
            case LADD -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LXOR));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(LSHL));
                    list.add(new InsnNode(LADD));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LOR));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LADD));
                } else {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LOR));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(LSHL));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LSUB));
                }
            }
            case LSUB -> {
                if (variant == 0) {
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
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LXOR));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(LSHL));
                    list.add(new InsnNode(LSUB));
                } else {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(LSHL));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LSUB));
                }
            }
            case LXOR -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LOR));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LSUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LADD));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(LSHL));
                    list.add(new InsnNode(LSUB));
                } else {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LOR));
                }
            }
            case LOR -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LXOR));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LADD));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LADD));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LSUB));
                } else {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LAND));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                }
            }
            case LAND -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LOR));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LSUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LADD));
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LOR));
                    list.add(new InsnNode(LSUB));
                } else {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LOR));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                }
            }
            default -> {}
        }
        return list;
    }
}
