package dev.kxwie.studios.kxwieguard.transform.impl.optimize;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.transform.Transformer;

public class DeadCodeCleanTransformer extends Transformer {
    public DeadCodeCleanTransformer() {
        super("Clean Dead Code", "cleanDeadCode");
    }

    @Override
    public void transform(Context context) {
        for(var clazz : context.classes()) {
            for(var method : clazz.methods()) {
                var frames = method.frames(context);
                if(frames == null)
                    continue;

                for(var insn : method.insns()) {
                    if(insn instanceof org.objectweb.asm.tree.LabelNode)
                        continue;

                    var frame = frames.get(insn);
                    if(frame != null)
                        continue;

                    method.insns().remove(insn);
                    markChange();
                }
            }
        }
    }
}
