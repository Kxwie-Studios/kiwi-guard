package dev.kxwie.studios.kiwiguard.transform.impl.rename;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.SwitchUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.*;

public class MethodMergeTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 600;
    private static final int MAX_MERGED_INSNS = 3200;

    private static final Set<String> SERIALIZATION_METHODS = Set.of(
            "writeObject(Ljava/io/ObjectOutputStream;)V",
            "readObject(Ljava/io/ObjectInputStream;)V",
            "readObjectNoData()V",
            "writeReplace()Ljava/lang/Object;",
            "readResolve()Ljava/lang/Object;"
    );

    private final Setting<Boolean> packErased = setting("packErased", true);

    public MethodMergeTransformer() {
        super("Method Merging", "methodMerge");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        var graph = context.referenceGraph().build();

        for (var clazz : context.classes()) {
            if (clazz.isModule() || clazz.isInterface() || clazz.isAnnotation() || clazz.isEnum() || clazz.isRecord())
                continue;
            if (Exclusions.METHOD_MERGE.excluded(clazz))
                continue;

            var eligible = new ArrayList<JMethod>();
            for (var method : new ArrayList<>(clazz.methods())) {
                if (!isEligible(clazz, method, graph))
                    continue;
                eligible.add(method);
            }

            if (eligible.size() < 2)
                continue;

            var byDesc = new LinkedHashMap<String, List<JMethod>>();
            for (var m : eligible) {
                byDesc.computeIfAbsent(m.desc(), k -> new ArrayList<>()).add(m);
            }

            var leftovers = new ArrayList<JMethod>();
            for (var entry : byDesc.entrySet()) {
                var group = entry.getValue();
                if (group.size() >= 2) {
                    mergeExactSignatureGroup(context, clazz, group, graph, rng);
                } else {
                    leftovers.addAll(group);
                }
            }

            if (packErased.value() && leftovers.size() >= 2) {
                var packable = leftovers.stream()
                        .filter(m -> m.args().length <= 4)
                        .toList();
                if (packable.size() >= 2) {
                    mergeErasedPackedGroup(context, clazz, packable, graph, rng);
                }
            }
        }
    }

    private boolean isEligible(JClass clazz, JMethod method, dev.kxwie.studios.kiwiguard.analysis.ref.ReferenceGraph graph) {
        if (!method.isPrivate() || !method.isStatic())
            return false;
        if (method.isAbstract() || method.isNative() || method.isSynchronized() || method.isSpecial())
            return false;
        if (method.name().contains("$"))
            return false;
        if (SERIALIZATION_METHODS.contains(method.simpleName()))
            return false;
        if (Exclusions.METHOD_MERGE.excluded(clazz, method))
            return false;
        if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR))
            return false;
        if (method.insns().size() == 0 || method.insns().size() > MAX_METHOD_INSNS)
            return false;
        if (!method.traps().isEmpty())
            return false;
        if (hasAnyAnnotations(method))
            return false;
        if (method.argSlots() + 2 > 200)
            return false;

        var refs = graph.refs(method);
        if (refs.isEmpty())
            return false;
        for (var ref : refs) {
            if (ref.cantEdit())
                return false;
            if (!(ref.insn() instanceof MethodInsnNode call) || call.getOpcode() != INVOKESTATIC)
                return false;
            if (ref.caller().owner() != clazz)
                return false;
        }
        return true;
    }

    private static boolean hasAnyAnnotations(JMethod method) {
        var c = method.core();
        if (c.visibleAnnotations != null && !c.visibleAnnotations.isEmpty()) return true;
        if (c.invisibleAnnotations != null && !c.invisibleAnnotations.isEmpty()) return true;
        if (c.visibleParameterAnnotations != null) {
            for (var arr : c.visibleParameterAnnotations) {
                if (arr != null && !arr.isEmpty()) return true;
            }
        }
        if (c.invisibleParameterAnnotations != null) {
            for (var arr : c.invisibleParameterAnnotations) {
                if (arr != null && !arr.isEmpty()) return true;
            }
        }
        return false;
    }

    private void mergeExactSignatureGroup(
            Context context,
            JClass clazz,
            List<JMethod> group,
            dev.kxwie.studios.kiwiguard.analysis.ref.ReferenceGraph graph,
            Random rng
    ) {
        int totalInsns = 0;
        var batch = new ArrayList<JMethod>();
        for (var m : group) {
            if (totalInsns + m.insns().size() > MAX_MERGED_INSNS)
                break;
            batch.add(m);
            totalInsns += m.insns().size();
        }
        if (batch.size() < 2)
            return;

        var baseDesc = batch.get(0).desc();
        var mergedDesc = baseDesc.replace(")", "I)");
        var mergedName = context.dictionary().newMethodName(clazz, mergedDesc);
        var dispatcher = clazz.createMethod(ACC_PRIVATE | ACC_STATIC, mergedName, mergedDesc);

        int baseArgSlots = batch.get(0).argSlots();
        int selectorSlot = baseArgSlots;
        int oddMul = rng.nextInt() | 1;
        if (oddMul == 1 || oddMul == -1) oddMul = 0x5BD1E995;
        int xorMask = rng.nextInt();

        var selectorKeys = new HashMap<JMethod, Integer>();
        var usedCases = new HashSet<Integer>();
        for (int i = 0; i < batch.size(); i++) {
            int raw = i;
            int enc = (raw * oddMul) ^ xorMask;
            while (!usedCases.add(enc)) {
                raw += 17;
                enc = (raw * oddMul) ^ xorMask;
            }
            selectorKeys.put(batch.get(i), raw);
        }

        for (var target : batch) {
            int rawSel = selectorKeys.get(target);
            for (var ref : graph.refs(target)) {
                if (!(ref.insn() instanceof MethodInsnNode call))
                    continue;
                ref.caller().insns().insertBefore(call, ASMUtils.pushInt(rawSel));
                call.name = mergedName;
                call.desc = mergedDesc;
            }
        }

        var dflt = new LabelNode();
        var caseMap = new HashMap<Integer, LabelNode>();
        var bodies = new InsnList();

        for (var m : batch) {
            int rawSel = selectorKeys.get(m);
            int encKey = (rawSel * oddMul) ^ xorMask;
            var caseLbl = new LabelNode();
            caseMap.put(encKey, caseLbl);
            bodies.add(caseLbl);

            var labelClone = new HashMap<LabelNode, LabelNode>();
            for (var insn : m.insns()) {
                if (insn instanceof LabelNode l) {
                    labelClone.put(l, new LabelNode());
                }
            }
            for (var insn : m.insns()) {
                if (insn instanceof FrameNode || insn instanceof LineNumberNode)
                    continue;
                var cloned = insn.clone(labelClone);
                if (cloned instanceof VarInsnNode v && v.var >= selectorSlot) {
                    v.var += 1;
                } else if (cloned instanceof IincInsnNode inc && inc.var >= selectorSlot) {
                    inc.var += 1;
                }
                bodies.add(cloned);
            }
        }

        var dInsns = dispatcher.insns();
        dInsns.add(new VarInsnNode(ILOAD, selectorSlot));
        dInsns.add(ASMUtils.pushInt(oddMul));
        dInsns.add(new InsnNode(IMUL));
        dInsns.add(ASMUtils.pushInt(xorMask));
        dInsns.add(new InsnNode(IXOR));
        dInsns.add(SwitchUtils.createLookup(dflt, caseMap));
        dInsns.add(bodies);
        dInsns.add(dflt);
        dInsns.add(new TypeInsnNode(NEW, "java/lang/IllegalStateException"));
        dInsns.add(new InsnNode(DUP));
        dInsns.add(new MethodInsnNode(INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false));
        dInsns.add(new InsnNode(ATHROW));

        for (var m : batch) {
            clazz.remove(m);
            markChange();
        }
    }

    private void mergeErasedPackedGroup(
            Context context,
            JClass clazz,
            List<JMethod> group,
            dev.kxwie.studios.kiwiguard.analysis.ref.ReferenceGraph graph,
            Random rng
    ) {
        int totalInsns = 0;
        var batch = new ArrayList<JMethod>();
        for (var m : group) {
            if (totalInsns + m.insns().size() > MAX_MERGED_INSNS)
                break;
            batch.add(m);
            totalInsns += m.insns().size();
        }
        if (batch.size() < 2)
            return;

        var mergedDesc = "([Ljava/lang/Object;I)Ljava/lang/Object;";
        var mergedName = context.dictionary().newMethodName(clazz, mergedDesc);
        var dispatcher = clazz.createMethod(ACC_PRIVATE | ACC_STATIC, mergedName, mergedDesc);

        int oddMul = rng.nextInt() | 1;
        if (oddMul == 1 || oddMul == -1) oddMul = 0x45D9F3B;
        int xorMask = rng.nextInt();

        var selectorKeys = new HashMap<JMethod, Integer>();
        var usedCases = new HashSet<Integer>();
        for (int i = 0; i < batch.size(); i++) {
            int raw = i;
            int enc = (raw * oddMul) ^ xorMask;
            while (!usedCases.add(enc)) {
                raw += 19;
                enc = (raw * oddMul) ^ xorMask;
            }
            selectorKeys.put(batch.get(i), raw);
        }

        for (var target : batch) {
            int rawSel = selectorKeys.get(target);
            var argTypes = target.args();
            var retType = target.returnType();

            for (var ref : graph.refs(target)) {
                if (!(ref.insn() instanceof MethodInsnNode call))
                    continue;
                var caller = ref.caller();
                var pack = new InsnList();

                int[] tmpSlots = new int[argTypes.length];
                for (int i = argTypes.length - 1; i >= 0; i--) {
                    tmpSlots[i] = caller.allocVar(argTypes[i]);
                    pack.add(new VarInsnNode(argTypes[i].getOpcode(ISTORE), tmpSlots[i]));
                }
                pack.add(ASMUtils.pushInt(argTypes.length));
                pack.add(new TypeInsnNode(ANEWARRAY, "java/lang/Object"));
                for (int i = 0; i < argTypes.length; i++) {
                    pack.add(new InsnNode(DUP));
                    pack.add(ASMUtils.pushInt(i));
                    pack.add(new VarInsnNode(argTypes[i].getOpcode(ILOAD), tmpSlots[i]));
                    ASMUtils.box(pack, argTypes[i]);
                    pack.add(new InsnNode(AASTORE));
                }
                pack.add(ASMUtils.pushInt(rawSel));

                caller.insns().insertBefore(call, pack);
                call.name = mergedName;
                call.desc = mergedDesc;

                var post = new InsnList();
                if (retType.getSort() == Type.VOID) {
                    post.add(new InsnNode(POP));
                } else {
                    ASMUtils.unbox(post, retType);
                }
                caller.insns().insert(call, post);
            }
        }

        var dflt = new LabelNode();
        var caseMap = new HashMap<Integer, LabelNode>();
        var bodies = new InsnList();

        for (var m : batch) {
            int rawSel = selectorKeys.get(m);
            int encKey = (rawSel * oddMul) ^ xorMask;
            var caseLbl = new LabelNode();
            caseMap.put(encKey, caseLbl);
            bodies.add(caseLbl);

            var argTypes = m.args();
            var retType = m.returnType();
            int localShift = 2;

            int argSlot = localShift;
            for (int i = 0; i < argTypes.length; i++) {
                bodies.add(new VarInsnNode(ALOAD, 0));
                bodies.add(ASMUtils.pushInt(i));
                bodies.add(new InsnNode(AALOAD));
                ASMUtils.unbox(bodies, argTypes[i]);
                bodies.add(new VarInsnNode(argTypes[i].getOpcode(ISTORE), argSlot));
                argSlot += argTypes[i].getSize();
            }

            var labelClone = new HashMap<LabelNode, LabelNode>();
            for (var insn : m.insns()) {
                if (insn instanceof LabelNode l) {
                    labelClone.put(l, new LabelNode());
                }
            }
            for (var insn : m.insns()) {
                if (insn instanceof FrameNode || insn instanceof LineNumberNode)
                    continue;
                int op = insn.getOpcode();
                if (op == RETURN) {
                    bodies.add(new InsnNode(ACONST_NULL));
                    bodies.add(new InsnNode(ARETURN));
                    continue;
                }
                if (op == IRETURN || op == LRETURN || op == FRETURN || op == DRETURN) {
                    ASMUtils.box(bodies, retType);
                    bodies.add(new InsnNode(ARETURN));
                    continue;
                }
                var cloned = insn.clone(labelClone);
                if (cloned instanceof VarInsnNode v) {
                    v.var += localShift;
                } else if (cloned instanceof IincInsnNode inc) {
                    inc.var += localShift;
                }
                bodies.add(cloned);
            }
        }

        var dInsns = dispatcher.insns();
        dInsns.add(new VarInsnNode(ILOAD, 1));
        dInsns.add(ASMUtils.pushInt(oddMul));
        dInsns.add(new InsnNode(IMUL));
        dInsns.add(ASMUtils.pushInt(xorMask));
        dInsns.add(new InsnNode(IXOR));
        dInsns.add(SwitchUtils.createLookup(dflt, caseMap));
        dInsns.add(bodies);
        dInsns.add(dflt);
        dInsns.add(new TypeInsnNode(NEW, "java/lang/IllegalStateException"));
        dInsns.add(new InsnNode(DUP));
        dInsns.add(new MethodInsnNode(INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false));
        dInsns.add(new InsnNode(ATHROW));

        for (var m : batch) {
            clazz.remove(m);
            markChange();
        }
    }
}
