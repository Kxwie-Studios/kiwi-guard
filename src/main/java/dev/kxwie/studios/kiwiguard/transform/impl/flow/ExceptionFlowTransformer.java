package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;

public class ExceptionFlowTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 3500;

    private static final String[] BOGUS_EXCEPTIONS = {
        "java/lang/AssertionError",
        "java/lang/StackOverflowError",
        "java/lang/ClassCircularityError"
    };

    public ExceptionFlowTransformer() {
        super("Exception Flow Obfuscation", "exceptionFlow");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        for (var clazz : context.classes()) {
            if (Exclusions.EXCEPTION_FLOW.excluded(clazz)) continue;

            for (var method : clazz.methods()) {
                if (cantEditMethod(clazz, method)) continue;
                if (Exclusions.EXCEPTION_FLOW.excluded(method)) continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR)) continue;

                var insns = method.insns();
                if (insns.size() < 6 || insns.size() > MAX_METHOD_INSNS) continue;

                var candidates = new ArrayList<AbstractInsnNode>();
                for (var insn : insns) {
                    if (insn instanceof LabelNode || insn instanceof LineNumberNode || insn instanceof FrameNode) continue;
                    if (ASMUtils.isReturn(insn)) continue;
                    if (insn instanceof JumpInsnNode) continue;
                    if (insn instanceof TableSwitchInsnNode || insn instanceof LookupSwitchInsnNode) continue;
                    if (insn.getOpcode() == ATHROW) continue;
                    candidates.add(insn);
                }

                if (candidates.size() < 4) continue;

                int inserted = 0;
                int step = Math.max(4, candidates.size() / 4);
                var appendedHandlers = new InsnList();
                for (int i = 0; i + step < candidates.size(); i += step) {
                    var start = candidates.get(i);
                    var end   = candidates.get(i + step - 1);

                    var startLabel   = new LabelNode();
                    var endLabel     = new LabelNode();
                    var handlerLabel = new LabelNode();

                    insns.insertBefore(start, startLabel);
                    insns.insert(end, endLabel);

                    appendedHandlers.add(handlerLabel);
                    appendedHandlers.add(new InsnNode(ATHROW));

                    var exType = BOGUS_EXCEPTIONS[rng.nextInt(BOGUS_EXCEPTIONS.length)];
                    method.traps().add(new TryCatchBlockNode(startLabel, endLabel, handlerLabel, exType));
                    inserted++;
                }

                if (inserted > 0) {
                    insns.add(appendedHandlers);
                    markChange();
                }
            }
        }
    }
}
