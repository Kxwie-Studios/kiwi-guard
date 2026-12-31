package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;

import java.util.Collections;

public class ControlFlowShufflingTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 2200;
    private static final int MAX_C2_BYTES = 5600;

    public ControlFlowShufflingTransformer() {
        super("Control Flow Shuffling", "controlFlowShuffle");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        for(var clazz : context.transformTargets()) {
            if(clazz.isModule() || clazz.properties().has(Property.TRAP_EXCEPTION, Property.VM_RUNTIME, Property.ARRAY_ORACLE))
                continue;

            if(Exclusions.FLOW_SHUFFLE.excluded(clazz))
                continue;

            for(var method : clazz.methods()) {
                if(cantObfuscateBody(clazz, method, false, true))
                    continue;

                if(method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_FLOW))
                    continue;

                if(Exclusions.FLOW_SHUFFLE.excluded(method))
                    continue;

                if(!method.traps().isEmpty() || method.insns().size() > MAX_METHOD_INSNS
                        || dev.kxwie.studios.kiwiguard.utils.ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                    continue;

                var graph = method.createFlowGraph(context);
                if(graph.blocks().size() <= 3)
                    continue;

                method.localVariables().clear();
                method.core().visibleLocalVariableAnnotations = null;
                method.core().invisibleLocalVariableAnnotations = null;
                var firstBlock = graph.firstBlock();
                var blocks = graph.blocks();

                Collections.shuffle(blocks, rng);
                blocks.remove(firstBlock);
                blocks.add(0, firstBlock);

                var rebuilt = new InsnList();
                for(var block : blocks) {
                    for(var insn : block.insns()) {
                        method.insns().remove(insn);
                        if(insn instanceof FrameNode)
                            continue;

                        rebuilt.add(insn);
                    }

                    if(block.deadEnd() || block.ends() || block.defaultBlock() == null)
                        continue;

                    var dfltIdx = blocks.indexOf(block.defaultBlock());
                    var currIdx = blocks.indexOf(block);
                    if((dfltIdx - currIdx) == 1)
                        continue;

                    rebuilt.add(new JumpInsnNode(GOTO, block.defaultBlock().label()));
                }

                method.insns().clear();
                method.insns().add(rebuilt);
                markChange();
            }
        }
    }
}
