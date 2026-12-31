package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.FrameString;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleValue;
import dev.kxwie.studios.kiwiguard.classgen.impl.TrapExceptionClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.SwitchUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.*;

public class ExceptionFlowTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 2200;
    private static final int MAX_C2_BYTES = 5400;

    private final Setting<Integer> maxTransitions = setting("maxTransitions", 5);

    private JClass trapExClass;
    private JField trapTokenField;

    public ExceptionFlowTransformer() {
        super("Trap Dispatch Flow Obfuscation", "exceptionFlow");
    }

    private void ensureTrapException(Context context) {
        if (trapExClass == null) {
            var gen = new TrapExceptionClassGenerator();
            trapExClass = gen.create(context);
            trapTokenField = gen.tokenField;
        }
    }

    @Override
    public void transform(Context context) {
        trapExClass = null;
        trapTokenField = null;
        var rng = rng(context);
        int cap = Math.max(1, Math.min(12, maxTransitions.value()));

        for (var clazz : context.transformTargets()) {
            if (clazz.isModule() || clazz.properties().has(Property.TRAP_EXCEPTION, Property.VM_RUNTIME, Property.ARRAY_ORACLE))
                continue;
            if (Exclusions.EXCEPTION_FLOW.excluded(clazz))
                continue;

            for (var method : clazz.methods()) {
                if (cantObfuscateBody(clazz, method, false, true))
                    continue;
                if (Exclusions.EXCEPTION_FLOW.excluded(method))
                    continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_FLOW))
                    continue;

                var insns = method.insns();
                if (insns.size() < 8 || insns.size() > MAX_METHOD_INSNS
                        || ASMUtils.estimateBytecodeSize(insns) > MAX_C2_BYTES)
                    continue;

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                var trappedInsns = collectTrappedInsns(method);
                var byFrameKey = new LinkedHashMap<String, List<JumpInsnNode>>();

                for (var insn : insns) {
                    if (!(insn instanceof JumpInsnNode jmp) || jmp.getOpcode() != GOTO)
                        continue;
                    if (trappedInsns.contains(jmp))
                        continue;
                    var f = frames.get(jmp);
                    if (f == null || !f.isInitThis() || f.getStackSize() != 0)
                        continue;
                    if (hasUninitialized(f))
                        continue;
                    var tf = frames.get(jmp.label);
                    if (tf == null || tf.getStackSize() != 0 || !tf.isInitThis() || hasUninitialized(tf))
                        continue;

                    int jmpIdx = insns.indexOf(jmp);
                    int targetIdx = insns.indexOf(jmp.label);
                    if (targetIdx >= 0 && targetIdx <= jmpIdx && byFrameKey.size() > 0)
                        continue;

                    byFrameKey.computeIfAbsent(FrameString.generate(f), k -> new ArrayList<>()).add(jmp);
                }

                List<JumpInsnNode> bestGroup = null;
                for (var g : byFrameKey.values()) {
                    if (bestGroup == null || g.size() > bestGroup.size()) {
                        bestGroup = g;
                    }
                }
                if (bestGroup == null || bestGroup.isEmpty())
                    continue;

                var selected = new ArrayList<JumpInsnNode>();
                int step = Math.max(1, bestGroup.size() / cap);
                for (int i = 0; i < bestGroup.size() && selected.size() < cap; i += step) {
                    selected.add(bestGroup.get(i));
                }
                if (selected.isEmpty())
                    continue;

                ensureTrapException(context);

                int rkVar = method.allocVar(Type.INT_TYPE);
                int methodRk = rng.nextInt();
                int oddMul = rng.nextInt() | 1;
                if (oddMul == 1 || oddMul == -1) oddMul = 0x5BD1E995;
                int finalXor = rng.nextInt();

                var initRk = new InsnList();
                var saltStore = (method.hasSalt() && method.salt().local() >= method.argSlots())
                        ? findLeadingSaltStore(method, method.salt().local())
                        : null;
                if (method.hasSalt() && (method.salt().local() < method.argSlots() || saltStore != null)) {
                    int mask = method.seed();
                    int masked = method.salt().value() & mask;
                    initRk.add(method.salt().load());
                    initRk.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
                    initRk.add(new InsnNode(IAND));
                    initRk.add(context.properties().add(ASMUtils.pushInt(masked ^ methodRk), Property.IGNORE_INTEGER));
                    initRk.add(new InsnNode(IXOR));
                } else {
                    initRk.add(ASMUtils.pushInt(methodRk));
                }
                initRk.add(new VarInsnNode(ISTORE, rkVar));

                if (saltStore != null) {
                    insns.insert(saltStore, initRk);
                } else {
                    insns.insert(initRk);
                }

                var sharedHandler = new LabelNode();
                var targetRawKey = new LinkedHashMap<LabelNode, Integer>();
                var caseMap = new HashMap<Integer, LabelNode>();

                for (var jmp : selected) {
                    var targetLbl = jmp.label;
                    Integer rawKey = targetRawKey.get(targetLbl);
                    if (rawKey == null) {
                        int rkCandidate;
                        int encCase;
                        do {
                            rkCandidate = rng.nextInt();
                            encCase = (rkCandidate * oddMul) ^ finalXor;
                        } while (caseMap.containsKey(encCase));
                        rawKey = rkCandidate;
                        targetRawKey.put(targetLbl, rawKey);
                        caseMap.put(encCase, targetLbl);
                    }

                    var tryStart = new LabelNode();
                    var innerStart = new LabelNode();
                    var tryEnd = new LabelNode();
                    var throwSeq = new InsnList();
                    throwSeq.add(tryStart);
                    throwSeq.add(new TypeInsnNode(NEW, trapExClass.name()));
                    throwSeq.add(new InsnNode(DUP));
                    throwSeq.add(new VarInsnNode(ILOAD, rkVar));
                    throwSeq.add(ASMUtils.pushInt(rawKey));
                    throwSeq.add(new InsnNode(IXOR));
                    throwSeq.add(new MethodInsnNode(INVOKESPECIAL, trapExClass.name(), "<init>", "(I)V", false));
                    throwSeq.add(innerStart);
                    throwSeq.add(new InsnNode(ATHROW));
                    throwSeq.add(tryEnd);

                    insns.insertBefore(jmp, throwSeq);
                    insns.remove(jmp);
                    method.traps().add(0, new TryCatchBlockNode(tryStart, tryEnd, sharedHandler, trapExClass.name()));
                    method.traps().add(0, new TryCatchBlockNode(innerStart, tryEnd, sharedHandler, trapExClass.name()));
                }

                var dflt = new LabelNode();
                var handlerBlock = new InsnList();
                handlerBlock.add(sharedHandler);
                handlerBlock.add(new FieldInsnNode(GETFIELD, trapExClass.name(), trapTokenField.name(), "I"));
                handlerBlock.add(new VarInsnNode(ILOAD, rkVar));
                handlerBlock.add(new InsnNode(IXOR));
                handlerBlock.add(ASMUtils.pushInt(oddMul));
                handlerBlock.add(new InsnNode(IMUL));
                handlerBlock.add(ASMUtils.pushInt(finalXor));
                handlerBlock.add(new InsnNode(IXOR));
                handlerBlock.add(SwitchUtils.createLookup(dflt, caseMap));
                handlerBlock.add(dflt);
                handlerBlock.add(new TypeInsnNode(NEW, "java/lang/IllegalStateException"));
                handlerBlock.add(new InsnNode(DUP));
                handlerBlock.add(new MethodInsnNode(INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false));
                handlerBlock.add(new InsnNode(ATHROW));

                insns.add(handlerBlock);
                markChange();
            }
        }
    }

    private static Set<AbstractInsnNode> collectTrappedInsns(JMethod method) {
        var set = new HashSet<AbstractInsnNode>();
        for (var trap : method.traps()) {
            for (AbstractInsnNode cur = trap.start; cur != null && cur != trap.end; cur = cur.getNext()) {
                set.add(cur);
            }
        }
        return set;
    }

    private static boolean hasUninitialized(SimpleFrame f) {
        for (int i = 0; i < f.getLocals(); i++) {
            SimpleValue v = f.getLocal(i);
            if (v != null && (v.uninitializedInsn() != null || (v.isThis() && !v.isInitializedThis())))
                return true;
        }
        return false;
    }

    private static AbstractInsnNode findLeadingSaltStore(JMethod method, int saltLocal) {
        int steps = 0;
        for (var cur = method.insns().getFirst(); cur != null && steps < 24; cur = cur.getNext(), steps++) {
            if (cur instanceof JumpInsnNode || cur instanceof TableSwitchInsnNode || cur instanceof LookupSwitchInsnNode)
                return null;
            if (cur instanceof VarInsnNode v && v.getOpcode() == ISTORE && v.var == saltLocal) {
                return v;
            }
        }
        return null;
    }
}
