package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.analysis.flow.graph.Block;
import dev.kxwie.studios.kiwiguard.analysis.flow.graph.ControlFlowGraph;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.FrameString;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.SwitchUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.BiPredicate;


public class ControlFlowFlatteningTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 3500;
    private final Setting<Boolean> useSalt = setting("useSalt", true);

    private final BiPredicate<ControlFlowGraph, Block> goodBlock = (graph, block) -> {
        if(block.inTrap())          return false;
        if(block.inTrapHandler())   return false;
        if(block.inTrapEnd())       return false;
        if(block.expectsValue())    return false;

        if(!block.start().isInitThis())
            return false;

        var method = graph.method();
        return (!useSalt.value() || !method.hasSalt()) || method.canSalt(block);
    };

    public ControlFlowFlatteningTransformer() {
        super("Control Flow Flattening", "controlFlowFlatten");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        for(var clazz : context.classes()) {
            if(Exclusions.FLOW_FLATTEN.excluded(clazz))
                continue;

            for(var method : clazz.methods()) {
                if(cantEditMethod(clazz, method, true))
                    continue;

                if(method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR))
                    continue;

                if(Exclusions.FLOW_FLATTEN.excluded(method))
                    continue;

                if(method.insns().size() > MAX_METHOD_INSNS)
                    continue;

                var graph = method.createFlowGraph(context);
                if(graph.isEmpty())
                    continue;

                fixLocals(method);
                var grouped = grouped(graph);
                int flattenerLocal = -1;
                boolean flattenedAny = false;

                for(var group : grouped) {
                    group = group.stream().filter(e -> goodBlock.test(graph, e)).toList();
                    if(group.size() < 3)
                        continue;

                    if(flattenerLocal == -1) {
                        flattenerLocal = method.allocVar(Type.INT_TYPE);

                        var list = new InsnList();
                        list.add(ASMUtils.pushInt(0));
                        list.add(new VarInsnNode(ISTORE, flattenerLocal));

                        method.insns().insert(list);
                    }

                    var dispatcher = new LabelNode();
                    var cases = new HashMap<LabelNode, Integer>();
                    var labelToKey = new HashMap<LabelNode, Integer>();
                    var labelToRawSaltKey = new HashMap<LabelNode, Integer>();
                    boolean saltUsable = useSalt.value()
                            && method.hasSalt()
                            && hasEnoughSaltEntropy(method.salt().value(), group.size());

                    for(var block : group) {
                        var list = new InsnList();
                        var lbl = new LabelNode();
                        boolean useBlockSalt = saltUsable && method.canSalt(block);

                        int key;
                        if(useBlockSalt) {
                            int saltValue = method.salt().value();
                            int rawKey = uniqueInt(cases, saltValue, rng);
                            list.add(method.salt().load());
                            list.add(context.properties().add(ASMUtils.pushInt(rawKey), Property.IGNORE_INTEGER));
                            list.add(new InsnNode(IAND));
                            key = saltValue & rawKey;
                            labelToRawSaltKey.put(block.label(), rawKey);
                        } else {
                            key = uniqueInt(cases, -1, rng);
                            list.add(context.properties().add(ASMUtils.pushInt(key), Property.IGNORE_INTEGER));
                        }

                        list.add(new VarInsnNode(ISTORE, flattenerLocal));
                        list.add(new JumpInsnNode(GOTO, dispatcher));
                        list.add(lbl);

                        cases.put(lbl, key);
                        labelToKey.put(block.label(), key);
                        method.insns().insert(block.label(), list);
                    }

                    for (var block : group) {
                        var tail = block.lastInsn();
                        if (tail instanceof JumpInsnNode jump && jump.getOpcode() == GOTO && labelToKey.containsKey(jump.label)) {
                            var targetLbl = jump.label;
                            var route = new InsnList();
                            if (saltUsable && method.canSalt(block) && labelToRawSaltKey.containsKey(targetLbl)) {
                                route.add(method.salt().load());
                                route.add(context.properties().add(ASMUtils.pushInt(labelToRawSaltKey.get(targetLbl)), Property.IGNORE_INTEGER));
                                route.add(new InsnNode(IAND));
                            } else {
                                route.add(context.properties().add(ASMUtils.pushInt(labelToKey.get(targetLbl)), Property.IGNORE_INTEGER));
                            }
                            route.add(new VarInsnNode(ISTORE, flattenerLocal));
                            jump.label = dispatcher;
                            method.insns().insertBefore(jump, route);
                        }
                    }

                    var list = new InsnList();
                    list.add(dispatcher);
                    list.add(new VarInsnNode(ILOAD, flattenerLocal));
                    list.add(SwitchUtils.createLookupInvert(dispatcher, cases));

                    method.insns().add(list);
                    flattenedAny = true;
                }

                if (flattenedAny) {
                    markChange();
                }
            }
        }
    }

    private static boolean hasEnoughSaltEntropy(int saltValue, int groupSize) {
        int bits = Integer.bitCount(saltValue);
        if (bits >= 16)
            return true;
        return (1L << bits) >= (long) groupSize * 4L;
    }

    private int uniqueInt(Map<LabelNode, Integer> cases, int mask, Random rng) {
        int res;
        do {
            res = rng.nextInt();
        } while (cases.containsValue(res & mask));

        return res;
    }

    private List<List<Block>> grouped(ControlFlowGraph graph) {
        var map = new HashMap<String, List<Block>>();

        for(var block : graph.blocks()) {
            if(block.start() == null)
                continue;

            map.computeIfAbsent(FrameString.generate(block.start()), ignored -> new ArrayList<>()).add(block);
        }

        return map.values().stream().toList();
    }

    private void fixLocals(JMethod method) {
        int maxUsed = 0;
        for(var insn : method.insns()) {
            if(insn instanceof VarInsnNode v) {
                var isCategoryTwo = v.getOpcode() == LLOAD || v.getOpcode() == LSTORE
                        || v.getOpcode() == DLOAD || v.getOpcode() == DSTORE;

                var slots = isCategoryTwo ? 2 : 1;
                maxUsed = Math.max(maxUsed, v.var + slots);
            } else if(insn instanceof IincInsnNode v) {
                maxUsed = Math.max(maxUsed, v.var + 1);
            }
        }

        if(maxUsed > method.maxLocals())
            method.setMaxLocals(maxUsed);
    }
}