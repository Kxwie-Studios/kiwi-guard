package dev.kxwie.studios.kiwiguard.transform.impl.flow;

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
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

import java.util.ArrayList;
import java.util.Random;

public class BogusJumpTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 3500;
    private final Setting<Integer> density = setting("density", 8);

    public BogusJumpTransformer() {
        super("Bogus Jump Obfuscation", "bogusJumps");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int stride = Math.max(2, density.value());

        for (var clazz : context.classes()) {
            if (Exclusions.BOGUS_JUMP.excluded(clazz)) continue;

            for (var method : clazz.methods()) {
                if (cantEditMethod(clazz, method)) continue;
                if (Exclusions.BOGUS_JUMP.excluded(method)) continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR)) continue;

                var insns = method.insns();
                if (insns.size() < 5 || insns.size() > MAX_METHOD_INSNS) continue;

                var frames = method.frames(context);
                if (frames == null) continue;

                var candidates = new ArrayList<AbstractInsnNode>();
                for (var insn : insns) {
                    int op = insn.getOpcode();
                    if (op < 0) continue;
                    if (ASMUtils.isReturn(insn) || op == ATHROW) continue;
                    if (insn instanceof JumpInsnNode || insn instanceof TableSwitchInsnNode || insn instanceof LookupSwitchInsnNode) continue;
                    candidates.add(insn);
                }

                int inserted = 0;
                for (int i = 0; i < candidates.size(); i++) {
                    if (i % stride != 0) continue;
                    var insn = candidates.get(i);
                    var frame = frames.get(insn);
                    if (frame == null) continue;

                    var realLabel = new LabelNode();
                    var deadLabel = new LabelNode();
                    var list = buildOpaquePredicate(method, frame, deadLabel, realLabel, rng);

                    insns.insertBefore(insn, list);
                    inserted++;
                }

                if (inserted > 0) markChange();
            }
        }
    }

    private InsnList buildOpaquePredicate(
            JMethod method,
            dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame frame,
            LabelNode deadLabel,
            LabelNode realLabel,
            Random rng
    ) {
        var list = new InsnList();
        boolean useSalt = method.canSalt(frame);
        int variant = rng.nextInt(6);

        if (useSalt) {
            list.add(method.salt().load());
        } else {
            list.add(ASMUtils.pushInt(rng.nextInt()));
        }

        switch (variant) {
            case 0 -> {
                list.add(new InsnNode(DUP));
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(IADD));
                list.add(new InsnNode(IMUL));
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(IAND));
                list.add(new JumpInsnNode(IFNE, deadLabel));
            }
            case 1 -> {
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(IOR));
                list.add(new JumpInsnNode(IFEQ, deadLabel));
            }
            case 2 -> {
                list.add(new InsnNode(DUP));
                list.add(new InsnNode(IMUL));
                list.add(new InsnNode(ICONST_3));
                list.add(new InsnNode(IAND));
                list.add(new InsnNode(ICONST_2));
                list.add(new JumpInsnNode(IF_ICMPEQ, deadLabel));
            }
            case 3 -> {
                list.add(new InsnNode(DUP));
                list.add(new InsnNode(IMUL));
                list.add(new InsnNode(ICONST_3));
                list.add(new InsnNode(IAND));
                list.add(new InsnNode(ICONST_3));
                list.add(new JumpInsnNode(IF_ICMPEQ, deadLabel));
            }
            case 4 -> {
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(IOR));
                list.add(new InsnNode(DUP));
                list.add(new InsnNode(IMUL));
                list.add(ASMUtils.pushInt(7));
                list.add(new InsnNode(IAND));
                list.add(new InsnNode(ICONST_1));
                list.add(new JumpInsnNode(IF_ICMPNE, deadLabel));
            }
            default -> {
                list.add(new InsnNode(DUP));
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(IADD));
                list.add(new InsnNode(IXOR));
                list.add(new InsnNode(ICONST_1));
                list.add(new InsnNode(IAND));
                list.add(new JumpInsnNode(IFEQ, deadLabel));
            }
        }

        list.add(new JumpInsnNode(GOTO, realLabel));
        list.add(deadLabel);
        list.add(ASMUtils.pushInt(rng.nextInt()));
        list.add(new InsnNode(POP));
        list.add(new JumpInsnNode(GOTO, realLabel));
        list.add(realLabel);
        return list;
    }
}
