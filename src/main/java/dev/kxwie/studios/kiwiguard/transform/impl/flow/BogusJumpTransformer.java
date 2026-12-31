package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleValue;
import dev.kxwie.studios.kiwiguard.classgen.impl.OpaqueSBoxClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;
import java.util.Random;

public class BogusJumpTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 2200;
    private static final int MAX_C2_BYTES = 5400;
    private final Setting<Integer> density = setting("density", 8);

    public BogusJumpTransformer() {
        super("Bogus Jump Obfuscation", "bogusJumps");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int stride = Math.max(2, density.value());
        OpaqueSBoxClassGenerator sboxGen = null;

        for (var clazz : context.transformTargets()) {
            if (clazz.isModule() || clazz.properties().has(Property.TRAP_EXCEPTION, Property.VM_RUNTIME, Property.ARRAY_ORACLE)) continue;
            if (Exclusions.BOGUS_JUMP.excluded(clazz)) continue;

            for (var method : clazz.methods()) {
                if (cantObfuscateBody(clazz, method, true, true)) continue;
                if (Exclusions.BOGUS_JUMP.excluded(method)) continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_FLOW)) continue;

                var insns = method.insns();
                if (insns.size() < 5 || insns.size() > MAX_METHOD_INSNS
                        || ASMUtils.estimateBytecodeSize(insns) > MAX_C2_BYTES) continue;

                var frames = method.frames(context);
                if (frames == null) continue;

                var candidates = new ArrayList<AbstractInsnNode>();
                for (var insn : insns) {
                    int op = insn.getOpcode();
                    if (op < 0) continue;
                    if (ASMUtils.isReturn(insn) || op == ATHROW) continue;
                    if (insn instanceof JumpInsnNode || insn instanceof TableSwitchInsnNode || insn instanceof LookupSwitchInsnNode) continue;
                    var f = frames.get(insn);
                    if (f == null || !f.isInitThis()) continue;
                    candidates.add(insn);
                }

                if (candidates.isEmpty()) continue;

                if (sboxGen == null) {
                    sboxGen = new OpaqueSBoxClassGenerator(rng);
                    sboxGen.create(context);
                }

                int origMaxLocals = method.maxLocals();
                int shadowVar = -1;
                int v1Slot = -1;
                int v2Slot = -1;
                int tmpSlot = -1;
                int inserted = 0;

                int maxInsertions = 24;
                int effectiveStride = Math.max(stride, Math.max(1, candidates.size() / maxInsertions));
                for (int i = 0; i < candidates.size(); i++) {
                    if (i % effectiveStride != 0) continue;
                    if (inserted >= maxInsertions || insns.size() > MAX_METHOD_INSNS
                            || ASMUtils.estimateBytecodeSize(insns) > MAX_C2_BYTES) break;

                    var insn = candidates.get(i);
                    var frame = frames.get(insn);
                    if (frame == null) continue;

                    if (shadowVar == -1) {
                        shadowVar = method.allocVar(Type.INT_TYPE);
                        v1Slot = method.allocVar(Type.INT_TYPE);
                        v2Slot = method.allocVar(Type.INT_TYPE);
                        tmpSlot = method.allocVar(Type.INT_TYPE);
                        var init = new InsnList();
                        init.add(ASMUtils.pushInt(rng.nextInt()));
                        init.add(new VarInsnNode(ISTORE, shadowVar));
                        insns.insert(init);
                    }

                    var realLabel = new LabelNode();
                    var fakeLabel = new LabelNode();
                    var list = buildOpaquePredicate(sboxGen, method, frame, origMaxLocals, shadowVar, v1Slot, v2Slot, tmpSlot, fakeLabel, realLabel, rng);
                    insns.insertBefore(insn, list);
                    inserted++;
                }

                if (inserted > 0) markChange();
            }
        }
    }

    private static int[] pickTwoIntLocals(JMethod method, SimpleFrame frame, int origMaxLocals, Random rng) {
        var ints = new ArrayList<Integer>();
        int limit = Math.min(origMaxLocals, frame.getLocals());
        for (int i = 0; i < limit; i++) {
            if (SimpleValue.INT_VALUE.equals(frame.getLocal(i))) {
                ints.add(i);
            }
        }
        int first = method.canSalt(frame) ? method.salt().local()
                : (ints.isEmpty() ? -1 : ints.get(rng.nextInt(ints.size())));
        int second = -1;
        for (int s : ints) {
            if (s != first) {
                second = s;
                break;
            }
        }
        return new int[]{first, second};
    }

    private InsnList buildOpaquePredicate(
            OpaqueSBoxClassGenerator sbox,
            JMethod method,
            SimpleFrame frame,
            int origMaxLocals,
            int shadowVar,
            int v1Slot,
            int v2Slot,
            int tmpSlot,
            LabelNode fakeLabel,
            LabelNode realLabel,
            Random rng
    ) {
        var list = new InsnList();
        var locals = pickTwoIntLocals(method, frame, origMaxLocals, rng);

        if (locals[0] >= 0) {
            list.add(new VarInsnNode(ILOAD, locals[0]));
        } else {
            list.add(new VarInsnNode(ILOAD, shadowVar));
        }
        list.add(new VarInsnNode(ISTORE, v1Slot));

        if (locals[1] >= 0) {
            list.add(new VarInsnNode(ILOAD, locals[1]));
        } else {
            list.add(new VarInsnNode(ILOAD, v1Slot));
            list.add(ASMUtils.pushInt(rng.nextInt()));
            list.add(new InsnNode(IXOR));
        }
        list.add(new VarInsnNode(ISTORE, v2Slot));

        String owner = sbox.helperClass.name();
        int variant = rng.nextInt(4);
        int oddA = rng.nextInt() | 1;
        if (oddA == 1 || oddA == -1) oddA = 0x3D1B7A29;
        int cConst = rng.nextInt();

        switch (variant) {
            case 0 -> {
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnA0.name(), "(I)I", false));
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnB0.name(), "(I)I", false));
                list.add(new JumpInsnNode(IF_ICMPEQ, fakeLabel));
            }
            case 1 -> {
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(ASMUtils.pushInt(oddA));
                list.add(new InsnNode(IMUL));
                list.add(new VarInsnNode(ILOAD, v2Slot));
                list.add(new InsnNode(IADD));
                list.add(ASMUtils.pushInt(cConst));
                list.add(new InsnNode(IXOR));
                list.add(new VarInsnNode(ISTORE, v1Slot));
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnA1.name(), "(I)I", false));
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnB1.name(), "(I)I", false));
                list.add(new JumpInsnNode(IF_ICMPEQ, fakeLabel));
            }
            case 2 -> {
                int rot = 5 + rng.nextInt(21);
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnA0.name(), "(I)I", false));
                list.add(new VarInsnNode(ISTORE, tmpSlot));
                list.add(new VarInsnNode(ILOAD, tmpSlot));
                list.add(ASMUtils.pushInt(rot));
                list.add(new InsnNode(ISHL));
                list.add(new VarInsnNode(ILOAD, tmpSlot));
                list.add(ASMUtils.pushInt(32 - rot));
                list.add(new InsnNode(IUSHR));
                list.add(new InsnNode(IOR));

                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnB0.name(), "(I)I", false));
                list.add(new VarInsnNode(ISTORE, tmpSlot));
                list.add(new VarInsnNode(ILOAD, tmpSlot));
                list.add(ASMUtils.pushInt(rot));
                list.add(new InsnNode(ISHL));
                list.add(new VarInsnNode(ILOAD, tmpSlot));
                list.add(ASMUtils.pushInt(32 - rot));
                list.add(new InsnNode(IUSHR));
                list.add(new InsnNode(IOR));
                list.add(new JumpInsnNode(IF_ICMPEQ, fakeLabel));
            }
            default -> {
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnA1.name(), "(I)I", false));
                list.add(new VarInsnNode(ILOAD, v2Slot));
                list.add(new InsnNode(IXOR));
                list.add(new VarInsnNode(ILOAD, v1Slot));
                list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnB1.name(), "(I)I", false));
                list.add(new VarInsnNode(ILOAD, v2Slot));
                list.add(new InsnNode(IXOR));
                list.add(new JumpInsnNode(IF_ICMPEQ, fakeLabel));
            }
        }

        list.add(new JumpInsnNode(GOTO, realLabel));
        list.add(fakeLabel);
        int fakeMul = rng.nextInt() | 1;
        int fakeAdd = rng.nextInt();
        if (frame.getStackSize() == 0 && rng.nextInt(4) == 0) {
            var fakeLoop = new LabelNode();
            list.add(fakeLoop);
            list.add(new VarInsnNode(ILOAD, shadowVar));
            list.add(ASMUtils.pushInt(fakeMul));
            list.add(new InsnNode(IMUL));
            list.add(new VarInsnNode(ILOAD, v1Slot));
            list.add(new InsnNode(IXOR));
            list.add(ASMUtils.pushInt(fakeAdd));
            list.add(new InsnNode(IADD));
            list.add(new InsnNode(DUP));
            list.add(new VarInsnNode(ISTORE, shadowVar));
            list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnA0.name(), "(I)I", false));
            list.add(new VarInsnNode(ILOAD, shadowVar));
            list.add(new MethodInsnNode(INVOKESTATIC, owner, sbox.spnB0.name(), "(I)I", false));
            list.add(new JumpInsnNode(IF_ICMPEQ, fakeLoop));
        } else {
            list.add(new VarInsnNode(ILOAD, shadowVar));
            list.add(ASMUtils.pushInt(fakeMul));
            list.add(new InsnNode(IMUL));
            list.add(new VarInsnNode(ILOAD, v1Slot));
            list.add(new InsnNode(IXOR));
            list.add(new VarInsnNode(ILOAD, v2Slot));
            list.add(new InsnNode(IADD));
            list.add(ASMUtils.pushInt(fakeAdd));
            list.add(new InsnNode(IXOR));
            list.add(new VarInsnNode(ISTORE, shadowVar));
        }
        list.add(realLabel);
        return list;
    }
}
