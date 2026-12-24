package dev.kxwie.studios.kiwiguard.transform.impl.strip;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import org.objectweb.asm.tree.LineNumberNode;

public class LineNumberTransformer extends Transformer {
    private final Setting<Boolean> remove = setting("remove", true);

    public LineNumberTransformer() {
        super("Line Number Mutation", "lineNumbers");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        for(var clazz : context.classes()) {
            if(Exclusions.LINE_NUMBERS.excluded(clazz))
                continue;

            for(var method : clazz.methods()) {
                if(Exclusions.LINE_NUMBERS.excluded(method))
                    continue;

                for(var insn : method.insns()) {
                    if(!(insn instanceof LineNumberNode ln))
                        continue;

                    if(remove.value()) {
                        method.insns().remove(ln);
                    } else {
                        ln.line = rng.nextInt(Short.MAX_VALUE);
                    }
                    markChange();
                }
            }
        }
    }
}
