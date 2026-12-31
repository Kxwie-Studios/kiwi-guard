package dev.kxwie.studios.kiwiguard.transform.impl.optimize;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

public class DeadCodeCleanTransformer extends Transformer {
    public DeadCodeCleanTransformer() {
        super("Clean Dead Code", "cleanDeadCode");
    }

    @Override
    public void transform(Context context) {
        for(var clazz : context.transformTargets()) {
            if(Exclusions.CLEAN_DEAD_CODE.excluded(clazz))
                continue;

            for(var method : clazz.methods()) {
                if(Exclusions.CLEAN_DEAD_CODE.excluded(method))
                    continue;

                var frames = method.frames(context);
                if(frames == null)
                    continue;

                var removed = false;
                for(var insn : method.insns().toArray()) {
                    if(insn instanceof LabelNode)
                        continue;

                    var frame = frames.get(insn);
                    if(frame != null)
                        continue;

                    method.insns().remove(insn);
                    markChange();
                    removed = true;
                }

                if (removed && !method.traps().isEmpty()) {
                    method.traps().removeIf(trap -> isDeadTrap(method.insns(), trap, frames));
                }
            }
        }
    }

    private static boolean isDeadTrap(org.objectweb.asm.tree.InsnList insns, TryCatchBlockNode trap, java.util.Map<AbstractInsnNode, ?> frames) {
        if (frames.get(trap.handler) == null)
            return true;

        int startIdx = insns.indexOf(trap.start);
        int endIdx = insns.indexOf(trap.end);
        int handlerIdx = insns.indexOf(trap.handler);
        if (startIdx < 0 || endIdx < 0 || handlerIdx < 0 || startIdx >= endIdx)
            return true;

        boolean hasBodyInsn = false;
        for (var cur = trap.start.getNext(); cur != null && cur != trap.end; cur = cur.getNext()) {
            if (!(cur instanceof LabelNode || cur instanceof LineNumberNode || cur instanceof FrameNode)) {
                hasBodyInsn = true;
                break;
            }
        }
        return !hasBodyInsn;
    }
}
