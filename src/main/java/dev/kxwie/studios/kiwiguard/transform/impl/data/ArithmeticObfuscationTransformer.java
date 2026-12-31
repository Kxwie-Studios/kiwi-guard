package dev.kxwie.studios.kiwiguard.transform.impl.data;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleValue;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.MathPermutations;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;
import java.util.Random;

public class ArithmeticObfuscationTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 2400;
    private static final int MAX_C2_BYTES = 5600;

    private final Setting<Integer> density = setting("density", 2);
    private final Setting<Boolean> longs = setting("longs", true);
    private final Setting<Boolean> nested = setting("nested", true);
    private final Setting<Boolean> iinc = setting("iinc", true);
    private final Setting<Boolean> quadratic = setting("quadratic", true);
    private final Setting<Boolean> threeVar = setting("threeVar", true);
    private final Setting<Boolean> extendedOps = setting("extendedOps", true);

    public ArithmeticObfuscationTransformer() {
        super("Arithmetic MBA Obfuscation", "obfuscateArithmetic");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int stride = Math.max(1, density.value());

        for (var clazz : context.transformTargets()) {
            if (clazz.isModule() || clazz.properties().has(Property.TRAP_EXCEPTION, Property.VM_RUNTIME, Property.ARRAY_ORACLE))
                continue;
            if (Exclusions.ARITHMETIC_OBFUSCATE.excluded(clazz))
                continue;

            for (var method : clazz.methods()) {
                if (cantObfuscateBody(clazz, method, true, true))
                    continue;
                if (Exclusions.ARITHMETIC_OBFUSCATE.excluded(method))
                    continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_MBA))
                    continue;
                if (method.insns().size() == 0 || method.insns().size() > MAX_METHOD_INSNS
                        || ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                    continue;

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                int origMaxLocals = method.maxLocals();
                int intA = -1, intB = -1, intTmp = -1, intIdx = -1, mbaMem = -1, memSeed = -1;
                boolean canUseMbaMem = !"<init>".equals(method.name());
                int longA = -1, longB = -1, longD = -1, longU = -1, longIdx = -1, longMbaMem = -1;
                int seen = 0;
                int replaced = 0;

                for (var insn : method.insns().toArray()) {
                    if (context.properties().get(insn).has(Property.IGNORE_INTEGER, Property.IGNORE_MBA))
                        continue;

                    var frame = frames.get(insn);
                    if (frame == null || !frame.isInitThis())
                        continue;

                    if (insn instanceof IincInsnNode inc && iinc.value()) {
                        seen++;
                        if (stride > 1 && (seen % stride != 0) && rng.nextInt(stride) != 0)
                            continue;
                        if (method.insns().size() > MAX_METHOD_INSNS
                                || ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                            break;
                        if (intA == -1) {
                            intA = method.allocVar(Type.INT_TYPE);
                            intB = method.allocVar(Type.INT_TYPE);
                            intTmp = method.allocVar(Type.INT_TYPE);
                            intIdx = method.allocVar(Type.INT_TYPE);
                            if (canUseMbaMem) {
                                mbaMem = method.allocVar(Type.getType("[I"));
                                memSeed = method.allocVar(Type.INT_TYPE);
                            }
                        }
                        int zSlot = findLiveIntLocal(method, frame, origMaxLocals, rng);
                        int effSeed = zSlot >= 0 ? zSlot : memSeed;
                        var mba = new InsnList();
                        mba.add(new VarInsnNode(ILOAD, inc.var));
                        mba.add(ASMUtils.pushInt(inc.incr));
                        mba.add(buildIntMba(IADD, intA, intB, intTmp, intIdx, zSlot, effSeed, mbaMem, rng, nested.value(), quadratic.value(), threeVar.value()));
                        mba.add(new VarInsnNode(ISTORE, inc.var));
                        method.insns().insertBefore(insn, mba);
                        method.insns().remove(insn);
                        replaced++;
                        continue;
                    }

                    if (extendedOps.value() && insn instanceof JumpInsnNode jmp
                            && (jmp.getOpcode() == IF_ICMPEQ || jmp.getOpcode() == IF_ICMPNE)) {
                        seen++;
                        if (stride > 1 && (seen % stride != 0) && rng.nextInt(stride) != 0)
                            continue;
                        if (method.insns().size() > MAX_METHOD_INSNS
                                || ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                            break;
                        if (intA == -1) {
                            intA = method.allocVar(Type.INT_TYPE);
                            intB = method.allocVar(Type.INT_TYPE);
                            intTmp = method.allocVar(Type.INT_TYPE);
                            intIdx = method.allocVar(Type.INT_TYPE);
                            if (canUseMbaMem) {
                                mbaMem = method.allocVar(Type.getType("[I"));
                                memSeed = method.allocVar(Type.INT_TYPE);
                            }
                        }
                        int zSlot = findLiveIntLocal(method, frame, origMaxLocals, rng);
                        int effSeed = zSlot >= 0 ? zSlot : memSeed;
                        var cmp = buildIfIcmpEqNe(jmp, intA, intB, intTmp, intIdx, effSeed, mbaMem, rng, quadratic.value());
                        method.insns().insertBefore(insn, cmp);
                        method.insns().remove(insn);
                        replaced++;
                        continue;
                    }

                    int op = insn.getOpcode();
                    boolean isIntBinOp = op == IADD || op == ISUB || op == IXOR || op == IAND || op == IOR;
                    boolean isExtIntOp = extendedOps.value() && (op == IMUL || op == ISHL || op == ISHR || op == IUSHR || op == INEG);
                    boolean isLongOp = longs.value() && (op == LADD || op == LSUB || op == LXOR || op == LAND || op == LOR);
                    if (!isIntBinOp && !isExtIntOp && !isLongOp)
                        continue;

                    seen++;
                    if (stride > 1 && (seen % stride != 0) && rng.nextInt(stride) != 0)
                        continue;

                    if (method.insns().size() > MAX_METHOD_INSNS
                            || ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                        break;

                    InsnList mba;
                    if (isIntBinOp) {
                        if (intA == -1) {
                            intA = method.allocVar(Type.INT_TYPE);
                            intB = method.allocVar(Type.INT_TYPE);
                            intTmp = method.allocVar(Type.INT_TYPE);
                            intIdx = method.allocVar(Type.INT_TYPE);
                            if (canUseMbaMem) {
                                mbaMem = method.allocVar(Type.getType("[I"));
                                memSeed = method.allocVar(Type.INT_TYPE);
                            }
                        }
                        int zSlot = findLiveIntLocal(method, frame, origMaxLocals, rng);
                        int effSeed = zSlot >= 0 ? zSlot : memSeed;
                        mba = buildIntMba(op, intA, intB, intTmp, intIdx, zSlot, effSeed, mbaMem, rng, nested.value(), quadratic.value(), threeVar.value());
                    } else if (isExtIntOp) {
                        if (intA == -1) {
                            intA = method.allocVar(Type.INT_TYPE);
                            intB = method.allocVar(Type.INT_TYPE);
                            intTmp = method.allocVar(Type.INT_TYPE);
                            intIdx = method.allocVar(Type.INT_TYPE);
                            if (canUseMbaMem) {
                                mbaMem = method.allocVar(Type.getType("[I"));
                                memSeed = method.allocVar(Type.INT_TYPE);
                            }
                        }
                        int zSlot = findLiveIntLocal(method, frame, origMaxLocals, rng);
                        int effSeed = zSlot >= 0 ? zSlot : memSeed;
                        mba = buildExtendedIntMba(op, intA, intB, intTmp, intIdx, zSlot, effSeed, mbaMem, rng, quadratic.value());
                    } else {
                        if (longA == -1) {
                            longA = method.allocVar(Type.LONG_TYPE);
                            longB = method.allocVar(Type.LONG_TYPE);
                            longD = method.allocVar(Type.LONG_TYPE);
                            longU = method.allocVar(Type.LONG_TYPE);
                            longIdx = method.allocVar(Type.INT_TYPE);
                            if (canUseMbaMem) {
                                longMbaMem = method.allocVar(Type.getType("[J"));
                                if (memSeed == -1) {
                                    memSeed = method.allocVar(Type.INT_TYPE);
                                }
                            }
                        }
                        int zSlot = findLiveIntLocal(method, frame, origMaxLocals, rng);
                        int intSeedSlot = zSlot >= 0 ? zSlot : memSeed;
                        mba = buildLongMba(op, longA, longB, longD, longU, longIdx, intSeedSlot, longMbaMem, rng, quadratic.value());
                    }

                    method.insns().insertBefore(insn, mba);
                    method.insns().remove(insn);
                    replaced++;
                }

                if (mbaMem != -1 || longMbaMem != -1) {
                    var initMem = new InsnList();
                    initMem.add(new LabelNode());
                    if (mbaMem != -1) {
                        initMem.add(new InsnNode(ICONST_4));
                        initMem.add(new IntInsnNode(NEWARRAY, T_INT));
                        initMem.add(new VarInsnNode(ASTORE, mbaMem));
                    }
                    if (longMbaMem != -1) {
                        initMem.add(new InsnNode(ICONST_4));
                        initMem.add(new IntInsnNode(NEWARRAY, T_LONG));
                        initMem.add(new VarInsnNode(ASTORE, longMbaMem));
                    }
                    if (memSeed != -1) {
                        int refSlot = mbaMem != -1 ? mbaMem : longMbaMem;
                        initMem.add(new VarInsnNode(ALOAD, refSlot));
                        initMem.add(new MethodInsnNode(INVOKESTATIC, "java/lang/System", "identityHashCode", "(Ljava/lang/Object;)I", false));
                        initMem.add(new VarInsnNode(ISTORE, memSeed));
                    }
                    method.insns().insert(initMem);
                }

                if (replaced > 0) {
                    markChange();
                }
            }
        }
    }

    private static int findLiveIntLocal(JMethod method, SimpleFrame frame, int origMaxLocals, Random rng) {
        if (method.canSalt(frame)) {
            return method.salt().local();
        }
        var candidates = new ArrayList<Integer>();
        int limit = Math.min(origMaxLocals, frame.getLocals());
        for (int i = 0; i < limit; i++) {
            if (SimpleValue.INT_VALUE.equals(frame.getLocal(i))) {
                candidates.add(i);
            }
        }
        return candidates.isEmpty() ? -1 : candidates.get(rng.nextInt(candidates.size()));
    }

    private static void emitAliasedMemBounce(InsnList list, int idxSlot, int tmpSlot, int seedSlot, int mbaMemSlot, Random rng) {
        if (mbaMemSlot < 0) {
            return;
        }
        int slotSalt = rng.nextInt() | 1;
        int memMask = rng.nextInt() | 1;
        int useSeed = seedSlot >= 0 ? seedSlot : tmpSlot;
        list.add(new VarInsnNode(ISTORE, tmpSlot));
        list.add(new VarInsnNode(ILOAD, useSeed));
        list.add(new VarInsnNode(ILOAD, useSeed));
        list.add(ASMUtils.pushInt(7));
        list.add(new InsnNode(IUSHR));
        list.add(new InsnNode(IXOR));
        list.add(ASMUtils.pushInt(slotSalt));
        list.add(new InsnNode(IXOR));
        list.add(new InsnNode(ICONST_3));
        list.add(new InsnNode(IAND));
        list.add(new VarInsnNode(ISTORE, idxSlot));
        list.add(new VarInsnNode(ALOAD, mbaMemSlot));
        list.add(new VarInsnNode(ILOAD, idxSlot));
        list.add(new VarInsnNode(ILOAD, tmpSlot));
        list.add(ASMUtils.pushInt(memMask));
        list.add(new InsnNode(IXOR));
        list.add(new InsnNode(IASTORE));
        list.add(new VarInsnNode(ALOAD, mbaMemSlot));
        list.add(new VarInsnNode(ILOAD, idxSlot));
        list.add(new InsnNode(IALOAD));
        list.add(ASMUtils.pushInt(memMask));
        list.add(new InsnNode(IXOR));
    }

    private static void emitAliasedLongMemBounce(InsnList list, int idxSlot, int tmpLongSlot, int seedLongSlot, int intSeedSlot, int longMbaMemSlot, Random rng) {
        if (longMbaMemSlot < 0) {
            return;
        }
        int slotSalt = rng.nextInt() | 1;
        long memMask = rng.nextLong() | 1L;
        int useSeed = seedLongSlot >= 0 ? seedLongSlot : tmpLongSlot;
        list.add(new VarInsnNode(LSTORE, tmpLongSlot));
        list.add(new VarInsnNode(LLOAD, useSeed));
        list.add(new VarInsnNode(LLOAD, useSeed));
        list.add(ASMUtils.pushInt(19));
        list.add(new InsnNode(LUSHR));
        list.add(new InsnNode(LXOR));
        list.add(new InsnNode(L2I));
        if (intSeedSlot >= 0) {
            list.add(new VarInsnNode(ILOAD, intSeedSlot));
            list.add(new InsnNode(IXOR));
        }
        list.add(ASMUtils.pushInt(slotSalt));
        list.add(new InsnNode(IXOR));
        list.add(new InsnNode(ICONST_3));
        list.add(new InsnNode(IAND));
        list.add(new VarInsnNode(ISTORE, idxSlot));
        list.add(new VarInsnNode(ALOAD, longMbaMemSlot));
        list.add(new VarInsnNode(ILOAD, idxSlot));
        list.add(new VarInsnNode(LLOAD, tmpLongSlot));
        list.add(new LdcInsnNode(memMask));
        list.add(new InsnNode(LXOR));
        list.add(new InsnNode(LASTORE));
        list.add(new VarInsnNode(ALOAD, longMbaMemSlot));
        list.add(new VarInsnNode(ILOAD, idxSlot));
        list.add(new InsnNode(LALOAD));
        list.add(new LdcInsnNode(memMask));
        list.add(new InsnNode(LXOR));
    }

    private static void emitXorShiftInv32(InsnList list, int shift) {
        list.add(new InsnNode(DUP));
        list.add(ASMUtils.pushInt(shift));
        list.add(new InsnNode(IUSHR));
        list.add(new InsnNode(IXOR));
    }

    private static void emitXorShiftInv64(InsnList list, int shift) {
        list.add(new InsnNode(DUP2));
        list.add(ASMUtils.pushInt(shift));
        list.add(new InsnNode(LUSHR));
        list.add(new InsnNode(LXOR));
    }

    private static void emitQuadWrap32(InsnList list, int idxSlot, int tmpSlot, int seedSlot, int mbaMemSlot, Random rng) {
        if (mbaMemSlot < 0) {
            return;
        }
        int sh = 17 + rng.nextInt(5);
        var poly = MathPermutations.QuadPoly32.random(rng);
        emitXorShiftInv32(list, sh);
        poly.emitEval(list, tmpSlot);
        emitAliasedMemBounce(list, idxSlot, tmpSlot, seedSlot, mbaMemSlot, rng);
        poly.emitInverseStackOnly(list);
        emitXorShiftInv32(list, sh);
    }

    private static void emitQuadWrap64(InsnList list, int idxSlot, int tmpSlot, int dSlot, int uSlot, int intSeedSlot, int longMbaMemSlot, Random rng) {
        if (longMbaMemSlot < 0) {
            return;
        }
        int sh = 33 + rng.nextInt(7);
        var poly = MathPermutations.QuadPoly64.random(rng);
        emitXorShiftInv64(list, sh);
        poly.emitEval(list, tmpSlot);
        emitAliasedLongMemBounce(list, idxSlot, dSlot, tmpSlot, intSeedSlot, longMbaMemSlot, rng);
        poly.emitInverse(list, dSlot, uSlot);
        emitXorShiftInv64(list, sh);
    }

    private static void emitAffineWrap(InsnList list, int idxSlot, int tmpSlot, int seedSlot, int mbaMemSlot, Random rng) {
        if (mbaMemSlot < 0) {
            return;
        }
        int m = rng.nextInt() | 1;
        if (m == 1 || m == -1) m = 0x5BD1E995;
        int mInv = MathPermutations.modInverse32(m);
        int c = rng.nextInt();
        list.add(ASMUtils.pushInt(m));
        list.add(new InsnNode(IMUL));
        list.add(ASMUtils.pushInt(c));
        list.add(new InsnNode(IADD));
        emitAliasedMemBounce(list, idxSlot, tmpSlot, seedSlot, mbaMemSlot, rng);
        list.add(ASMUtils.pushInt(mInv));
        list.add(new InsnNode(IMUL));
        list.add(ASMUtils.pushInt(c * mInv));
        list.add(new InsnNode(ISUB));
    }

    private static InsnList buildIfIcmpEqNe(
            JumpInsnNode jmp, int a, int b, int tmp, int idx, int seed, int mbaMem, Random rng, boolean useQuad
    ) {
        var list = new InsnList();
        list.add(new VarInsnNode(ISTORE, b));
        list.add(new VarInsnNode(ISTORE, a));
        int oddMul = rng.nextInt() | 1;
        if (oddMul == 1 || oddMul == -1) oddMul = 0x45D9F3B;
        int effSeed = seed >= 0 ? seed : b;

        if (useQuad && rng.nextBoolean()) {
            int sh = 17 + rng.nextInt(5);
            var poly = MathPermutations.QuadPoly32.random(rng);
            list.add(new VarInsnNode(ILOAD, a));
            emitXorShiftInv32(list, sh);
            poly.emitEval(list, tmp);
            emitAliasedMemBounce(list, idx, tmp, effSeed, mbaMem, rng);
            list.add(new VarInsnNode(ISTORE, a));
            list.add(new VarInsnNode(ILOAD, a));
            list.add(new VarInsnNode(ILOAD, b));
            emitXorShiftInv32(list, sh);
            poly.emitEval(list, tmp);
            emitAliasedMemBounce(list, idx, tmp, effSeed, mbaMem, rng);
            list.add(new InsnNode(ISUB));
            list.add(ASMUtils.pushInt(oddMul));
            list.add(new InsnNode(IMUL));
        } else {
            list.add(new VarInsnNode(ILOAD, a));
            emitAliasedMemBounce(list, idx, tmp, effSeed, mbaMem, rng);
            list.add(new VarInsnNode(ILOAD, b));
            list.add(new InsnNode(ISUB));
            list.add(ASMUtils.pushInt(oddMul));
            list.add(new InsnNode(IMUL));
        }

        list.add(new JumpInsnNode(jmp.getOpcode() == IF_ICMPEQ ? IFEQ : IFNE, jmp.label));
        return list;
    }

    private static InsnList buildExtendedIntMba(
            int op, int a, int b, int tmp, int idx, int z, int effSeed, int mbaMem, Random rng, boolean useQuad
    ) {
        var list = new InsnList();
        int seed = effSeed >= 0 ? effSeed : a;
        switch (op) {
            case INEG -> {
                list.add(new VarInsnNode(ISTORE, a));
                if (z >= 0 && rng.nextBoolean()) {
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(ISUB));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(ISUB));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(IADD));
                }
                if (useQuad && rng.nextBoolean()) {
                    emitQuadWrap32(list, idx, tmp, seed, mbaMem, rng);
                }
            }
            case IMUL -> {
                list.add(new VarInsnNode(ISTORE, b));
                list.add(new VarInsnNode(ISTORE, a));
                list.add(new VarInsnNode(ILOAD, a));
                emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                list.add(new VarInsnNode(ISTORE, a));
                if (z >= 0 && rng.nextBoolean()) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IMUL));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IMUL));
                    list.add(new InsnNode(ISUB));
                } else {
                    int c1 = rng.nextInt();
                    int c2 = rng.nextInt();
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(ASMUtils.pushInt(c1));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(ASMUtils.pushInt(c2));
                    list.add(new InsnNode(IADD));
                    list.add(new InsnNode(IMUL));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(ASMUtils.pushInt(c2));
                    list.add(new InsnNode(IMUL));
                    list.add(new InsnNode(ISUB));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(ASMUtils.pushInt(c1));
                    list.add(new InsnNode(IMUL));
                    list.add(new InsnNode(ISUB));
                    list.add(ASMUtils.pushInt(c1 * c2));
                    list.add(new InsnNode(ISUB));
                }
                if (useQuad && rng.nextInt(3) == 0) {
                    emitQuadWrap32(list, idx, tmp, seed, mbaMem, rng);
                }
            }
            case ISHL, ISHR, IUSHR -> {
                list.add(new VarInsnNode(ISTORE, b));
                list.add(new VarInsnNode(ISTORE, a));
                int highNoise = (rng.nextInt() & ~31);
                list.add(new VarInsnNode(ILOAD, b));
                list.add(ASMUtils.pushInt(31));
                list.add(new InsnNode(IAND));
                if (z >= 0) {
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(ASMUtils.pushInt(~31));
                    list.add(new InsnNode(IAND));
                    list.add(ASMUtils.pushInt(highNoise));
                    list.add(new InsnNode(IXOR));
                } else {
                    list.add(ASMUtils.pushInt(highNoise));
                }
                list.add(new InsnNode(IOR));
                emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                list.add(new VarInsnNode(ISTORE, b));
                list.add(new VarInsnNode(ILOAD, a));
                list.add(new VarInsnNode(ILOAD, b));
                list.add(new InsnNode(op));
                if (useQuad && rng.nextInt(3) == 0) {
                    emitQuadWrap32(list, idx, tmp, seed, mbaMem, rng);
                }
            }
            default -> {}
        }
        return list;
    }

    private static InsnList buildIntMba(
            int op, int a, int b, int tmp, int idx, int z, int effSeed, int mbaMem,
            Random rng, boolean allowNested, boolean useQuad, boolean useThreeVar
    ) {
        var list = new InsnList();
        list.add(new VarInsnNode(ISTORE, b));
        list.add(new VarInsnNode(ISTORE, a));
        int seed = effSeed >= 0 ? effSeed : a;

        if (useThreeVar && z >= 0 && rng.nextBoolean()) {
            switch (op) {
                case IADD -> {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(IADD));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);

                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IOR));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IADD));
                    list.add(new InsnNode(IADD));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(IADD));
                }
                case ISUB -> {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(IADD));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);

                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(IADD));
                    list.add(new InsnNode(ISUB));
                }
                case IXOR -> {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IOR));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                }
                case IAND -> {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ISUB));
                    list.add(new VarInsnNode(ISTORE, b));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(ISUB));
                }
                case IOR -> {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IADD));
                    list.add(new VarInsnNode(ISTORE, b));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    emitAliasedMemBounce(list, idx, tmp, z, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(ISUB));
                    list.add(new VarInsnNode(ILOAD, z));
                    list.add(new InsnNode(ISUB));
                }
                default -> {}
            }
            if (useQuad && rng.nextInt(3) == 0) {
                emitQuadWrap32(list, idx, tmp, z, mbaMem, rng);
            }
            return list;
        }

        int variant = rng.nextInt(3);
        switch (op) {
            case IADD -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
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
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(ISUB));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IADD));
                }
            }
            case ISUB -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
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
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(ISUB));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(ISUB));
                }
            }
            case IXOR -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_1));
                    list.add(new InsnNode(ISHL));
                    list.add(new InsnNode(ISUB));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IOR));
                }
            }
            case IOR -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(IADD));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ISUB));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IAND));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                }
            }
            case IAND -> {
                if (variant == 0) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(ISUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IADD));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ISUB));
                } else {
                    list.add(new VarInsnNode(ILOAD, a));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    emitAliasedMemBounce(list, idx, tmp, seed, mbaMem, rng);
                    list.add(new VarInsnNode(ILOAD, b));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                    list.add(new InsnNode(IOR));
                    list.add(new InsnNode(ICONST_M1));
                    list.add(new InsnNode(IXOR));
                }
            }
            default -> {}
        }

        if (allowNested) {
            if (useQuad && rng.nextBoolean()) {
                emitQuadWrap32(list, idx, tmp, seed, mbaMem, rng);
            } else if (rng.nextInt(3) == 0) {
                emitAffineWrap(list, idx, tmp, seed, mbaMem, rng);
            }
        }
        return list;
    }

    private static InsnList buildLongMba(
            int op, int a, int b, int d, int u, int idx, int intSeedSlot, int longMbaMem, Random rng, boolean useQuad
    ) {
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LSUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LADD));
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LADD));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LADD));
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LAND));
                    list.add(new InsnNode(LSUB));
                } else {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LXOR));
                    list.add(new InsnNode(LSUB));
                } else if (variant == 1) {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LADD));
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new VarInsnNode(LLOAD, b));
                    list.add(new InsnNode(LOR));
                    list.add(new InsnNode(LSUB));
                } else {
                    list.add(new VarInsnNode(LLOAD, a));
                    list.add(new LdcInsnNode(-1L));
                    list.add(new InsnNode(LXOR));
                    emitAliasedLongMemBounce(list, idx, d, a, intSeedSlot, longMbaMem, rng);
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

        if (useQuad && rng.nextInt(3) == 0) {
            emitQuadWrap64(list, idx, a, d, u, intSeedSlot, longMbaMem, rng);
        }
        return list;
    }
}
