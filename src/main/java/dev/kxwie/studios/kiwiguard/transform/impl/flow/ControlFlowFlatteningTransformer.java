package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.analysis.flow.graph.Block;
import dev.kxwie.studios.kiwiguard.analysis.flow.graph.ControlFlowGraph;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleInterpreter;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleValue;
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

import java.util.*;

public class ControlFlowFlatteningTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 2200;
    private static final int MAX_C2_BYTES = 4400;
    private static final int MAX_FLATTEN_BLOCKS = 120;

    private final Setting<Boolean> useSalt = setting("useSalt", true);
    private final Setting<Integer> decoys = setting("decoys", 6);

    public ControlFlowFlatteningTransformer() {
        super("Control Flow Flattening", "controlFlowFlatten");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int decoyTarget = Math.max(4, Math.min(10, decoys.value()));

        for (var clazz : context.transformTargets()) {
            if (clazz.isModule() || clazz.properties().has(Property.TRAP_EXCEPTION, Property.VM_RUNTIME, Property.ARRAY_ORACLE))
                continue;
            if (Exclusions.FLOW_FLATTEN.excluded(clazz))
                continue;

            for (var method : clazz.methods()) {
                if (cantObfuscateBody(clazz, method, true, true))
                    continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_FLOW))
                    continue;
                if (Exclusions.FLOW_FLATTEN.excluded(method))
                    continue;
                if (method.insns().size() < 6 || method.insns().size() > MAX_METHOD_INSNS
                        || ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                    continue;

                if (flattenMethod(context, method, rng, decoyTarget)) {
                    markChange();
                }
            }
        }
    }

    private boolean flattenMethod(Context context, JMethod method, Random rng, int decoyCount) {
        var backupLabelMap = new HashMap<LabelNode, LabelNode>();
        for (var insn : method.insns()) {
            if (insn instanceof LabelNode l) {
                backupLabelMap.put(l, new LabelNode());
            }
        }
        var backupInsns = new InsnList();
        for (var insn : method.insns()) {
            backupInsns.add(insn.clone(backupLabelMap));
        }
        var backupTraps = new ArrayList<TryCatchBlockNode>(method.traps().size());
        for (var t : method.traps()) {
            backupTraps.add(new TryCatchBlockNode(
                    backupLabelMap.getOrDefault(t.start, t.start),
                    backupLabelMap.getOrDefault(t.end, t.end),
                    backupLabelMap.getOrDefault(t.handler, t.handler),
                    t.type
            ));
        }
        var backupLocalVars = new ArrayList<LocalVariableNode>(method.localVariables().size());
        for (var lv : method.localVariables()) {
            backupLocalVars.add(new LocalVariableNode(
                    lv.name, lv.desc, lv.signature,
                    backupLabelMap.getOrDefault(lv.start, lv.start),
                    backupLabelMap.getOrDefault(lv.end, lv.end),
                    lv.index
            ));
        }
        int backupMaxLocals = method.maxLocals();
        var backupVisLvAnn = method.core().visibleLocalVariableAnnotations;
        var backupInvisLvAnn = method.core().invisibleLocalVariableAnnotations;
        int backupSaltLocal = method.hasSalt() ? method.salt().local() : -1;

        try {
            if (!tryFlatten(context, method, rng, decoyCount)) {
                restore(method, backupInsns, backupTraps, backupLocalVars, backupMaxLocals, backupVisLvAnn, backupInvisLvAnn, backupSaltLocal);
                return false;
            }
            if (method.frames(context) == null) {
                restore(method, backupInsns, backupTraps, backupLocalVars, backupMaxLocals, backupVisLvAnn, backupInvisLvAnn, backupSaltLocal);
                return false;
            }
            return true;
        } catch (Throwable t) {
            restore(method, backupInsns, backupTraps, backupLocalVars, backupMaxLocals, backupVisLvAnn, backupInvisLvAnn, backupSaltLocal);
            return false;
        }
    }

    private static void restore(
            JMethod method,
            InsnList backupInsns,
            List<TryCatchBlockNode> backupTraps,
            List<LocalVariableNode> backupLocalVars,
            int backupMaxLocals,
            List<LocalVariableAnnotationNode> visAnn,
            List<LocalVariableAnnotationNode> invisAnn,
            int backupSaltLocal
    ) {
        method.insns().clear();
        method.insns().add(backupInsns);
        method.traps().clear();
        method.traps().addAll(backupTraps);
        method.localVariables().clear();
        method.localVariables().addAll(backupLocalVars);
        method.setMaxLocals(backupMaxLocals);
        method.core().visibleLocalVariableAnnotations = visAnn;
        method.core().invisibleLocalVariableAnnotations = invisAnn;
        if (method.hasSalt() && backupSaltLocal >= 0) {
            method.salt().updateVar(backupSaltLocal);
        }
    }

    private boolean tryFlatten(Context context, JMethod method, Random rng, int decoyCount) {
        fixLocals(method);

        boolean isInit = "<init>".equals(method.name());
        LabelNode postSuperLabel = null;
        if (isInit) {
            postSuperLabel = splitAfterSingleSuperInit(context, method);
            if (postSuperLabel == null)
                return false;
        }

        if (!splitMixedPrimitiveLocals(context, method))
            return false;

        var graph = method.createFlowGraph(context);
        if (graph.isEmpty() || graph.blocks().size() < 3)
            return false;

        var allFrames = method.frames(context);
        if (allFrames == null)
            return false;

        int argSlots = method.argSlots();
        int origMaxLocals = Math.max(method.maxLocals(), argSlots);

        if (hasMixedParamKind(method, allFrames, argSlots))
            return false;

        var candidateSet = new LinkedHashSet<Block>();
        boolean seenPostSuper = !isInit;
        for (var block : graph.blocks()) {
            if (isInit && !seenPostSuper) {
                if (block.label() == postSuperLabel) {
                    seenPostSuper = true;
                } else {
                    continue;
                }
            }
            if (isBlockEligible(block)) {
                candidateSet.add(block);
                if (candidateSet.size() >= MAX_FLATTEN_BLOCKS)
                    break;
            }
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            var it = candidateSet.iterator();
            while (it.hasNext()) {
                var b = it.next();
                if (b.start().getStackSize() > 0) {
                    if (!canSpillStack(b, candidateSet)) {
                        it.remove();
                        changed = true;
                    }
                }
            }
        }

        if (candidateSet.size() < 3)
            return false;

        var flattened = new ArrayList<>(candidateSet);
        var flattenedByLabel = new HashMap<LabelNode, Block>();
        for (var b : flattened) {
            flattenedByLabel.put(b.label(), b);
        }

        var localKind = new int[origMaxLocals];
        var localMergedRef = new String[origMaxLocals];
        for (var f : allFrames.values()) {
            int limit = Math.min(origMaxLocals, f.getLocals());
            for (int v = 0; v < limit; v++) {
                var val = f.getLocal(v);
                if (val == null || val.isUninitialized())
                    continue;
                if (val.uninitializedInsn() != null || (val.isThis() && !val.isInitializedThis())) {
                    localKind[v] = -1;
                    continue;
                }
                int k = valueKind(val);
                if (localKind[v] == 0) {
                    localKind[v] = k;
                } else if (localKind[v] != k) {
                    localKind[v] = -1;
                }
                if (k == 5 && val.type() != SimpleInterpreter.NULL_TYPE) {
                    String internal = val.type().getInternalName();
                    if (localMergedRef[v] == null) {
                        localMergedRef[v] = internal;
                    } else if (!localMergedRef[v].equals(internal)) {
                        localMergedRef[v] = context.hierarchy().commonSuperClass(localMergedRef[v], internal);
                    }
                }
            }
        }

        var liveAtAnyFlattened = new boolean[origMaxLocals];
        for (var b : flattened) {
            var st = b.start();
            int limit = Math.min(origMaxLocals, st.getLocals());
            for (int v = 0; v < limit; v++) {
                var val = st.getLocal(v);
                if (val != null && !val.isUninitialized()) {
                    liveAtAnyFlattened[v] = true;
                    if (localKind[v] == -1) {
                        return false;
                    }
                }
            }
        }

        int saltLocal = method.hasSalt() ? method.salt().local() : -1;
        boolean isInitSaltedParam = method.hasSalt() && saltLocal < argSlots;
        AbstractInsnNode saltStoreInsn = (!isInit && method.hasSalt() && saltLocal >= argSlots)
                ? findLeadingSaltStore(method, saltLocal)
                : null;
        boolean canUseSaltInPrologue = useSalt.value() && method.hasSalt()
                && (isInitSaltedParam || saltStoreInsn != null);

        var storedBeforeSalt = new HashSet<Integer>();
        if (saltStoreInsn != null) {
            for (var insn : method.insns()) {
                if (insn instanceof VarInsnNode v) {
                    int op = v.getOpcode();
                    if (op == ISTORE || op == LSTORE || op == FSTORE || op == DSTORE || op == ASTORE) {
                        storedBeforeSalt.add(v.var);
                    }
                }
                if (insn == saltStoreInsn) {
                    break;
                }
            }
        }

        var toNormalize = new ArrayList<int[]>();
        for (int v = argSlots; v < origMaxLocals; v++) {
            if (v == saltLocal && saltStoreInsn != null) continue;
            if (storedBeforeSalt.contains(v)) continue;
            if (!liveAtAnyFlattened[v]) continue;
            if (localKind[v] <= 0) return false;
            toNormalize.add(new int[]{v, localKind[v]});
        }

        var spillSlotByKey = new HashMap<String, Integer>();
        var spillKinds = new ArrayList<int[]>();
        var blockSpillSlots = new HashMap<Block, int[]>();
        var blockSpillTypes = new HashMap<Block, Type[]>();

        for (var b : flattened) {
            int ss = b.start().getStackSize();
            if (ss <= 0) continue;
            int[] slots = new int[ss];
            Type[] types = new Type[ss];
            for (int j = 0; j < ss; j++) {
                var sv = b.start().getStack(j);
                var t = sv.type();
                int kind = valueKind(sv);
                String key = j + ":" + (kind == 5 ? "A" : String.valueOf(kind));
                Integer slot = spillSlotByKey.get(key);
                if (slot == null) {
                    Type allocType = switch (kind) {
                        case 1 -> Type.INT_TYPE;
                        case 2 -> Type.LONG_TYPE;
                        case 3 -> Type.FLOAT_TYPE;
                        case 4 -> Type.DOUBLE_TYPE;
                        default -> Type.getObjectType("java/lang/Object");
                    };
                    slot = method.allocVar(allocType);
                    spillSlotByKey.put(key, slot);
                    spillKinds.add(new int[]{slot, kind});
                }
                slots[j] = slot;
                types[j] = t;
            }
            blockSpillSlots.put(b, slots);
            blockSpillTypes.put(b, types);
        }

        int stVar = method.allocVar(Type.INT_TYPE);
        int rkVar = method.allocVar(Type.INT_TYPE);
        int shadowVar = method.allocVar(Type.INT_TYPE);
        int paccVar = method.allocVar(Type.INT_TYPE);
        int tmpStVar = method.allocVar(Type.INT_TYPE);

        int oddMul = rng.nextInt() | 1;
        if (oddMul == 1 || oddMul == -1) oddMul = 0x5BD1E995;

        var usedCaseKeys = new HashSet<Integer>();
        var blockSt = new HashMap<Block, Integer>();
        var blockRk = new HashMap<Block, Integer>();
        var blockCaseKey = new HashMap<Block, Integer>();
        var blockCaseLabel = new HashMap<Block, LabelNode>();

        for (var b : flattened) {
            int stVal, rkVal, cKey;
            do {
                stVal = rng.nextInt();
                rkVal = rng.nextInt();
                cKey = dispatchHash(stVal, rkVal, oddMul);
            } while (!usedCaseKeys.add(cKey));
            blockSt.put(b, stVal);
            blockRk.put(b, rkVal);
            blockCaseKey.put(b, cKey);
            blockCaseLabel.put(b, new LabelNode());
        }

        var decoyKeys = new ArrayList<Integer>();
        var decoyLabels = new ArrayList<LabelNode>();
        for (int d = 0; d < decoyCount; d++) {
            int stVal, rkVal, cKey;
            do {
                stVal = rng.nextInt();
                rkVal = rng.nextInt();
                cKey = dispatchHash(stVal, rkVal, oddMul);
            } while (!usedCaseKeys.add(cKey));
            decoyKeys.add(cKey);
            decoyLabels.add(new LabelNode());
        }

        var externalEntryBlocks = new HashSet<Block>();
        for (var b : flattened) {
            if (b == graph.firstBlock() || (isInit && b.label() == postSuperLabel)) {
                externalEntryBlocks.add(b);
                continue;
            }
            for (var pred : b.predecessors()) {
                if (!candidateSet.contains(pred)) {
                    externalEntryBlocks.add(b);
                    break;
                }
            }
        }

        var dispatcher = new LabelNode();

        var prologue = new InsnList();
        for (var entry : toNormalize) {
            emitDefaultInit(prologue, entry[0], entry[1]);
        }
        for (var entry : spillKinds) {
            emitDefaultInit(prologue, entry[0], entry[1]);
        }
        prologue.add(ASMUtils.pushInt(0));
        prologue.add(new VarInsnNode(ISTORE, stVar));
        prologue.add(ASMUtils.pushInt(0));
        prologue.add(new VarInsnNode(ISTORE, rkVar));
        prologue.add(ASMUtils.pushInt(rng.nextInt()));
        prologue.add(new VarInsnNode(ISTORE, shadowVar));
        prologue.add(ASMUtils.pushInt(0));
        prologue.add(new VarInsnNode(ISTORE, tmpStVar));
        emitPathAccPrologue(prologue, method, paccVar, canUseSaltInPrologue, rng);

        var rebuilt = new InsnList();
        boolean prologueInserted = false;

        for (var block : graph.blocks()) {
            if (!candidateSet.contains(block)) {
                for (var insn : block.insns()) {
                    if (insn instanceof FrameNode) continue;
                    method.insns().remove(insn);
                    rebuilt.add(insn);
                    if (!isInit && !prologueInserted && saltStoreInsn != null && insn == saltStoreInsn) {
                        rebuilt.add(prologue);
                        prologueInserted = true;
                    }
                }
                if (isInit && !prologueInserted) {
                    boolean nextIsPostSuper = block.defaultBlock() != null && block.defaultBlock().label() == postSuperLabel;
                    if (nextIsPostSuper) {
                        rebuilt.add(prologue);
                        prologueInserted = true;
                    }
                }
                continue;
            }

            if (!prologueInserted) {
                if (!isInit && saltStoreInsn != null && block.insns().contains(saltStoreInsn)) {
                    for (var insn : block.insns()) {
                        if (insn instanceof FrameNode) continue;
                        if (insn == block.label()) {
                            method.insns().remove(insn);
                            rebuilt.add(insn);
                            continue;
                        }
                        method.insns().remove(insn);
                        rebuilt.add(insn);
                        if (insn == saltStoreInsn) {
                            rebuilt.add(prologue);
                            prologueInserted = true;
                            break;
                        }
                    }
                    emitExternalEntry(rebuilt, context, method, block, blockSt.get(block), blockRk.get(block),
                            stVar, rkVar, paccVar, dispatcher, canUseSaltInPrologue, rng);
                    continue;
                }
                rebuilt.add(prologue);
                prologueInserted = true;
            }

            if (externalEntryBlocks.contains(block)) {
                method.insns().remove(block.label());
                rebuilt.add(block.label());
                emitExternalEntry(rebuilt, context, method, block, blockSt.get(block), blockRk.get(block),
                        stVar, rkVar, paccVar, dispatcher, canUseSaltInPrologue && method.canSalt(block), rng);
            }
        }

        var shuffled = new ArrayList<>(flattened);
        Collections.shuffle(shuffled, rng);

        var switchTrampolines = new InsnList();

        for (var block : shuffled) {
            var caseLbl = blockCaseLabel.get(block);
            rebuilt.add(caseLbl);

            emitLocalNarrowing(rebuilt, block, origMaxLocals, localKind, localMergedRef);

            if (blockSpillSlots.containsKey(block)) {
                int[] slots = blockSpillSlots.get(block);
                Type[] types = blockSpillTypes.get(block);
                for (int j = 0; j < slots.length; j++) {
                    emitSpillLoad(rebuilt, slots[j], types[j]);
                }
            }

            var bodyInsns = new ArrayList<AbstractInsnNode>();
            boolean skippingSaltPrefix = (!isInit && saltStoreInsn != null && block.insns().contains(saltStoreInsn));
            for (var insn : block.insns()) {
                if (insn == block.label() || insn instanceof FrameNode || insn instanceof LineNumberNode)
                    continue;
                if (skippingSaltPrefix) {
                    if (insn == saltStoreInsn) {
                        skippingSaltPrefix = false;
                    }
                    continue;
                }
                bodyInsns.add(insn);
            }

            AbstractInsnNode last = bodyInsns.isEmpty() ? null : bodyInsns.get(bodyInsns.size() - 1);
            int curRk = blockRk.get(block);

            if (last instanceof JumpInsnNode jmp && jmp.getOpcode() == GOTO) {
                for (int i = 0; i < bodyInsns.size() - 1; i++) {
                    method.insns().remove(bodyInsns.get(i));
                    rebuilt.add(bodyInsns.get(i));
                }
                method.insns().remove(last);
                var target = flattenedByLabel.get(jmp.label);
                if (target != null) {
                    emitSpillStoreIfNeeded(rebuilt, target, blockSpillSlots, blockSpillTypes);
                    emitRollingTransition(rebuilt, curRk, blockSt.get(target), blockRk.get(target), stVar, rkVar, paccVar, dispatcher, rng);
                } else {
                    rebuilt.add(new JumpInsnNode(GOTO, jmp.label));
                }
            } else if (last instanceof JumpInsnNode jmp) {
                for (int i = 0; i < bodyInsns.size() - 1; i++) {
                    method.insns().remove(bodyInsns.get(i));
                    rebuilt.add(bodyInsns.get(i));
                }
                method.insns().remove(last);

                var takenTarget = flattenedByLabel.get(jmp.label);
                var fallBlock = block.defaultBlock();
                var fallTarget = fallBlock != null && candidateSet.contains(fallBlock) ? fallBlock : null;

                var takenLbl = new LabelNode();
                rebuilt.add(new JumpInsnNode(jmp.getOpcode(), takenLbl));

                if (fallTarget != null) {
                    emitSpillStoreIfNeeded(rebuilt, fallTarget, blockSpillSlots, blockSpillTypes);
                    emitRollingTransition(rebuilt, curRk, blockSt.get(fallTarget), blockRk.get(fallTarget), stVar, rkVar, paccVar, dispatcher, rng);
                } else if (fallBlock != null) {
                    rebuilt.add(new JumpInsnNode(GOTO, fallBlock.label()));
                }

                rebuilt.add(takenLbl);
                if (takenTarget != null) {
                    emitSpillStoreIfNeeded(rebuilt, takenTarget, blockSpillSlots, blockSpillTypes);
                    emitRollingTransition(rebuilt, curRk, blockSt.get(takenTarget), blockRk.get(takenTarget), stVar, rkVar, paccVar, dispatcher, rng);
                } else {
                    rebuilt.add(new JumpInsnNode(GOTO, jmp.label));
                }
            } else if (last instanceof TableSwitchInsnNode ts) {
                for (int i = 0; i < bodyInsns.size() - 1; i++) {
                    method.insns().remove(bodyInsns.get(i));
                    rebuilt.add(bodyInsns.get(i));
                }
                method.insns().remove(last);
                var remapped = new HashMap<LabelNode, LabelNode>();
                ts.dflt = remapSwitchTarget(ts.dflt, flattenedByLabel, remapped, switchTrampolines, curRk, blockSt, blockRk, stVar, rkVar, paccVar, dispatcher, rng);
                for (int i = 0; i < ts.labels.size(); i++) {
                    ts.labels.set(i, remapSwitchTarget(ts.labels.get(i), flattenedByLabel, remapped, switchTrampolines, curRk, blockSt, blockRk, stVar, rkVar, paccVar, dispatcher, rng));
                }
                rebuilt.add(ts);
            } else if (last instanceof LookupSwitchInsnNode ls) {
                for (int i = 0; i < bodyInsns.size() - 1; i++) {
                    method.insns().remove(bodyInsns.get(i));
                    rebuilt.add(bodyInsns.get(i));
                }
                method.insns().remove(last);
                var remapped = new HashMap<LabelNode, LabelNode>();
                ls.dflt = remapSwitchTarget(ls.dflt, flattenedByLabel, remapped, switchTrampolines, curRk, blockSt, blockRk, stVar, rkVar, paccVar, dispatcher, rng);
                for (int i = 0; i < ls.labels.size(); i++) {
                    ls.labels.set(i, remapSwitchTarget(ls.labels.get(i), flattenedByLabel, remapped, switchTrampolines, curRk, blockSt, blockRk, stVar, rkVar, paccVar, dispatcher, rng));
                }
                rebuilt.add(ls);
            } else {
                for (var insn : bodyInsns) {
                    method.insns().remove(insn);
                    rebuilt.add(insn);
                }
                boolean terminates = last != null && (ASMUtils.isReturn(last) || last.getOpcode() == ATHROW);
                if (!terminates && block.defaultBlock() != null) {
                    var fall = block.defaultBlock();
                    if (candidateSet.contains(fall)) {
                        emitSpillStoreIfNeeded(rebuilt, fall, blockSpillSlots, blockSpillTypes);
                        emitRollingTransition(rebuilt, curRk, blockSt.get(fall), blockRk.get(fall), stVar, rkVar, paccVar, dispatcher, rng);
                    } else {
                        rebuilt.add(new JumpInsnNode(GOTO, fall.label()));
                    }
                }
            }
        }

        rebuilt.add(switchTrampolines);

        for (int d = 0; d < decoyLabels.size(); d++) {
            rebuilt.add(decoyLabels.get(d));
            int dm = rng.nextInt() | 1;
            int da = rng.nextInt();
            int ds = rng.nextInt();
            int dr = 5 + rng.nextInt(21);
            int dmix = rng.nextInt();
            int doff = rng.nextInt();

            rebuilt.add(new VarInsnNode(ILOAD, shadowVar));
            rebuilt.add(ASMUtils.pushInt(dm));
            rebuilt.add(new InsnNode(IMUL));
            rebuilt.add(new VarInsnNode(ILOAD, rkVar));
            rebuilt.add(new InsnNode(IXOR));
            rebuilt.add(ASMUtils.pushInt(da));
            rebuilt.add(new InsnNode(IADD));
            rebuilt.add(new VarInsnNode(ISTORE, shadowVar));

            rebuilt.add(new VarInsnNode(ILOAD, rkVar));
            rebuilt.add(ASMUtils.pushInt(ds));
            rebuilt.add(new InsnNode(IXOR));
            rebuilt.add(new InsnNode(DUP));
            rebuilt.add(ASMUtils.pushInt(dr));
            rebuilt.add(new InsnNode(ISHL));
            rebuilt.add(new InsnNode(SWAP));
            rebuilt.add(ASMUtils.pushInt(32 - dr));
            rebuilt.add(new InsnNode(IUSHR));
            rebuilt.add(new InsnNode(IOR));
            rebuilt.add(ASMUtils.pushInt(dmix));
            rebuilt.add(new InsnNode(IADD));
            rebuilt.add(new VarInsnNode(ISTORE, rkVar));

            rebuilt.add(new VarInsnNode(ILOAD, stVar));
            rebuilt.add(new VarInsnNode(ILOAD, shadowVar));
            rebuilt.add(new InsnNode(IXOR));
            rebuilt.add(ASMUtils.pushInt(doff));
            rebuilt.add(new InsnNode(IADD));
            rebuilt.add(new VarInsnNode(ISTORE, stVar));
            rebuilt.add(new JumpInsnNode(GOTO, dispatcher));
        }

        var caseMap = new HashMap<Integer, LabelNode>(flattened.size() + decoyLabels.size());
        for (var b : flattened) {
            caseMap.put(blockCaseKey.get(b), blockCaseLabel.get(b));
        }
        for (int d = 0; d < decoyLabels.size(); d++) {
            caseMap.put(decoyKeys.get(d), decoyLabels.get(d));
        }

        rebuilt.add(dispatcher);
        rebuilt.add(new VarInsnNode(ILOAD, stVar));
        rebuilt.add(new VarInsnNode(ILOAD, paccVar));
        rebuilt.add(new InsnNode(IXOR));
        rebuilt.add(new VarInsnNode(ISTORE, tmpStVar));
        rebuilt.add(new VarInsnNode(ILOAD, tmpStVar));
        rebuilt.add(new VarInsnNode(ILOAD, rkVar));
        rebuilt.add(new InsnNode(IXOR));
        rebuilt.add(ASMUtils.pushInt(oddMul));
        rebuilt.add(new InsnNode(IMUL));
        rebuilt.add(new VarInsnNode(ILOAD, tmpStVar));
        rebuilt.add(ASMUtils.pushInt(16));
        rebuilt.add(new InsnNode(IUSHR));
        rebuilt.add(new VarInsnNode(ILOAD, rkVar));
        rebuilt.add(new InsnNode(IADD));
        rebuilt.add(new InsnNode(IXOR));
        rebuilt.add(SwitchUtils.createLookup(decoyLabels.get(0), caseMap));

        method.insns().clear();
        method.insns().add(rebuilt);
        method.localVariables().clear();
        method.core().visibleLocalVariableAnnotations = null;
        method.core().invisibleLocalVariableAnnotations = null;
        return true;
    }

    private static int dispatchHash(int st, int rk, int oddMul) {
        return ((st ^ rk) * oddMul) ^ ((st >>> 16) + rk);
    }

    private static void emitPathAccPrologue(InsnList out, JMethod method, int paccVar, boolean useMethodSalt, Random rng) {
        out.add(ASMUtils.pushInt(rng.nextInt() | 1));
        int slot = method.isStatic() ? 0 : 1;
        boolean mixedDynamic = false;
        for (Type arg : method.args()) {
            int sort = arg.getSort();
            if (sort == Type.INT || sort == Type.SHORT || sort == Type.CHAR || sort == Type.BYTE || sort == Type.BOOLEAN) {
                out.add(new VarInsnNode(ILOAD, slot));
                out.add(new InsnNode(IXOR));
                out.add(ASMUtils.pushInt(rng.nextInt() | 1));
                out.add(new InsnNode(IMUL));
                out.add(ASMUtils.pushInt(rng.nextInt() | 1));
                out.add(new InsnNode(IADD));
                mixedDynamic = true;
            } else if (sort == Type.LONG) {
                out.add(new VarInsnNode(LLOAD, slot));
                out.add(new InsnNode(DUP2));
                out.add(ASMUtils.pushInt(32));
                out.add(new InsnNode(LUSHR));
                out.add(new InsnNode(LXOR));
                out.add(new InsnNode(L2I));
                out.add(new InsnNode(IXOR));
                out.add(ASMUtils.pushInt(rng.nextInt() | 1));
                out.add(new InsnNode(IMUL));
                mixedDynamic = true;
            } else if (sort == Type.OBJECT || sort == Type.ARRAY) {
                out.add(new VarInsnNode(ALOAD, slot));
                out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/System", "identityHashCode", "(Ljava/lang/Object;)I", false));
                out.add(new InsnNode(IXOR));
                out.add(ASMUtils.pushInt(rng.nextInt() | 1));
                out.add(new InsnNode(IMUL));
                out.add(ASMUtils.pushInt(rng.nextInt() | 1));
                out.add(new InsnNode(IADD));
                mixedDynamic = true;
            }
            slot += arg.getSize();
        }
        if (!mixedDynamic) {
            if (useMethodSalt && method.hasSalt()) {
                out.add(method.salt().load());
            } else {
                out.add(new MethodInsnNode(INVOKESTATIC, "java/lang/System", "nanoTime", "()J", false));
                out.add(new InsnNode(L2I));
            }
            out.add(new InsnNode(IXOR));
            out.add(ASMUtils.pushInt(rng.nextInt() | 1));
            out.add(new InsnNode(IMUL));
        }
        out.add(new VarInsnNode(ISTORE, paccVar));
        for (int r = 0; r < 2; r++) {
            emitStepPathAcc(out, paccVar, rng);
        }
    }

    private static void emitStepPathAcc(InsnList out, int paccVar, Random rng) {
        int pSalt = rng.nextInt() | 1;
        int pMul = rng.nextInt() | 1;
        int pRot = 5 + rng.nextInt(23);
        out.add(new VarInsnNode(ILOAD, paccVar));
        out.add(ASMUtils.pushInt(pSalt));
        out.add(new InsnNode(IADD));
        out.add(ASMUtils.pushInt(pMul));
        out.add(new InsnNode(IMUL));
        out.add(new InsnNode(DUP));
        out.add(ASMUtils.pushInt(pRot));
        out.add(new InsnNode(ISHL));
        out.add(new InsnNode(SWAP));
        out.add(ASMUtils.pushInt(32 - pRot));
        out.add(new InsnNode(IUSHR));
        out.add(new InsnNode(IOR));
        out.add(new InsnNode(DUP));
        out.add(ASMUtils.pushInt(13));
        out.add(new InsnNode(IUSHR));
        out.add(new InsnNode(IXOR));
        out.add(new VarInsnNode(ISTORE, paccVar));
    }

    private static void emitExternalEntry(
            InsnList out,
            Context context,
            JMethod method,
            Block block,
            int targetSt,
            int targetRk,
            int stVar,
            int rkVar,
            int paccVar,
            LabelNode dispatcher,
            boolean useMethodSalt,
            Random rng
    ) {
        if (useMethodSalt && method.hasSalt()) {
            int mask = method.seed();
            int masked = method.salt().value() & mask;
            out.add(method.salt().load());
            out.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
            out.add(new InsnNode(IAND));
            out.add(context.properties().add(ASMUtils.pushInt(masked ^ targetRk), Property.IGNORE_INTEGER));
            out.add(new InsnNode(IXOR));
        } else {
            out.add(ASMUtils.pushInt(targetRk));
        }
        out.add(new InsnNode(DUP));
        out.add(new VarInsnNode(ISTORE, rkVar));
        out.add(ASMUtils.pushInt(targetRk ^ targetSt));
        out.add(new InsnNode(IXOR));
        out.add(new VarInsnNode(ILOAD, paccVar));
        out.add(new InsnNode(IXOR));
        out.add(new VarInsnNode(ISTORE, stVar));
        out.add(new JumpInsnNode(GOTO, dispatcher));
    }

    private static void emitRollingTransition(
            InsnList out,
            int curRk,
            int targetSt,
            int targetRk,
            int stVar,
            int rkVar,
            int paccVar,
            LabelNode dispatcher,
            Random rng
    ) {
        int blockSalt = rng.nextInt();
        int rot = 3 + rng.nextInt(25);
        int mix = rng.nextInt();
        int x = curRk ^ blockSalt;
        int rkPrime = ((x << rot) | (x >>> (32 - rot))) + mix;

        emitStepPathAcc(out, paccVar, rng);

        out.add(new VarInsnNode(ILOAD, rkVar));
        out.add(ASMUtils.pushInt(blockSalt));
        out.add(new InsnNode(IXOR));
        out.add(new InsnNode(DUP));
        out.add(ASMUtils.pushInt(rot));
        out.add(new InsnNode(ISHL));
        out.add(new InsnNode(SWAP));
        out.add(ASMUtils.pushInt(32 - rot));
        out.add(new InsnNode(IUSHR));
        out.add(new InsnNode(IOR));
        out.add(ASMUtils.pushInt(mix));
        out.add(new InsnNode(IADD));
        out.add(ASMUtils.pushInt(rkPrime ^ targetRk));
        out.add(new InsnNode(IXOR));
        out.add(new InsnNode(DUP));
        out.add(new VarInsnNode(ISTORE, rkVar));
        out.add(ASMUtils.pushInt(targetRk ^ targetSt));
        out.add(new InsnNode(IXOR));
        out.add(new VarInsnNode(ILOAD, paccVar));
        out.add(new InsnNode(IXOR));
        out.add(new VarInsnNode(ISTORE, stVar));
        out.add(new JumpInsnNode(GOTO, dispatcher));
    }

    private static LabelNode remapSwitchTarget(
            LabelNode origTarget,
            Map<LabelNode, Block> flattenedByLabel,
            Map<LabelNode, LabelNode> remapped,
            InsnList trampolines,
            int curRk,
            Map<Block, Integer> blockSt,
            Map<Block, Integer> blockRk,
            int stVar,
            int rkVar,
            int paccVar,
            LabelNode dispatcher,
            Random rng
    ) {
        var target = flattenedByLabel.get(origTarget);
        if (target == null)
            return origTarget;
        return remapped.computeIfAbsent(origTarget, k -> {
            var tramp = new LabelNode();
            trampolines.add(tramp);
            emitRollingTransition(trampolines, curRk, blockSt.get(target), blockRk.get(target), stVar, rkVar, paccVar, dispatcher, rng);
            return tramp;
        });
    }

    private static void emitSpillStoreIfNeeded(
            InsnList out,
            Block target,
            Map<Block, int[]> spillSlots,
            Map<Block, Type[]> spillTypes
    ) {
        int[] slots = spillSlots.get(target);
        if (slots == null) return;
        Type[] types = spillTypes.get(target);
        for (int j = slots.length - 1; j >= 0; j--) {
            out.add(new VarInsnNode(types[j].getOpcode(ISTORE), slots[j]));
        }
    }

    private static void emitSpillLoad(InsnList out, int slot, Type type) {
        int sort = type.getSort();
        if (sort == Type.OBJECT || sort == Type.ARRAY) {
            out.add(new VarInsnNode(ALOAD, slot));
            if (!"java/lang/Object".equals(type.getInternalName())) {
                out.add(new TypeInsnNode(CHECKCAST, type.getInternalName()));
            }
        } else {
            out.add(new VarInsnNode(type.getOpcode(ILOAD), slot));
        }
    }

    private static void emitLocalNarrowing(
            InsnList out,
            Block block,
            int origMaxLocals,
            int[] localKind,
            String[] localMergedRef
    ) {
        var st = block.start();
        int limit = Math.min(origMaxLocals, st.getLocals());
        for (int v = 0; v < limit; v++) {
            if (localKind[v] != 5) continue;
            var val = st.getLocal(v);
            if (val == null || val.isUninitialized()) continue;
            if (val.type() == SimpleInterpreter.NULL_TYPE) {
                out.add(new InsnNode(ACONST_NULL));
                out.add(new VarInsnNode(ASTORE, v));
                continue;
            }
            String expected = val.type().getInternalName();
            String merged = localMergedRef[v];
            if (merged != null && !merged.equals(expected) && !"java/lang/Object".equals(expected)) {
                out.add(new VarInsnNode(ALOAD, v));
                out.add(new TypeInsnNode(CHECKCAST, expected));
                out.add(new VarInsnNode(ASTORE, v));
            }
        }
    }

    private static void emitDefaultInit(InsnList out, int slot, int kind) {
        switch (kind) {
            case 1 -> { out.add(new InsnNode(ICONST_0)); out.add(new VarInsnNode(ISTORE, slot)); }
            case 2 -> { out.add(new InsnNode(LCONST_0)); out.add(new VarInsnNode(LSTORE, slot)); }
            case 3 -> { out.add(new InsnNode(FCONST_0)); out.add(new VarInsnNode(FSTORE, slot)); }
            case 4 -> { out.add(new InsnNode(DCONST_0)); out.add(new VarInsnNode(DSTORE, slot)); }
            case 5 -> { out.add(new InsnNode(ACONST_NULL)); out.add(new VarInsnNode(ASTORE, slot)); }
            default -> {}
        }
    }

    private static boolean isBlockEligible(Block block) {
        if (block.start() == null) return false;
        if (block.inTrap() || block.inTrapHandler() || block.inTrapEnd()) return false;
        if (!block.start().isInitThis()) return false;
        if (hasUninitializedObject(block.start())) return false;
        if (block.end() != null && hasUninitializedObject(block.end())) return false;
        for (var insn : block.insns()) {
            int op = insn.getOpcode();
            if (op == JSR || op == RET) return false;
        }
        return true;
    }

    private static boolean canSpillStack(Block block, Set<Block> candidateSet) {
        var st = block.start();
        for (int j = 0; j < st.getStackSize(); j++) {
            var sv = st.getStack(j);
            if (sv == null || sv.isUninitialized() || sv.uninitializedInsn() != null)
                return false;
            if (sv.isThis() && !sv.isInitializedThis())
                return false;
            if (sv.type() == null || sv.type() == SimpleInterpreter.NULL_TYPE)
                return false;
        }
        if (block.predecessors().isEmpty())
            return false;
        for (var pred : block.predecessors()) {
            if (!candidateSet.contains(pred))
                return false;
            var last = pred.lastInsn();
            if (last instanceof TableSwitchInsnNode || last instanceof LookupSwitchInsnNode)
                return false;
        }
        return true;
    }

    private static boolean hasUninitializedObject(org.objectweb.asm.tree.analysis.Frame<SimpleValue> frame) {
        for (int i = 0; i < frame.getLocals(); i++) {
            var v = frame.getLocal(i);
            if (v != null && (v.uninitializedInsn() != null || (v.isThis() && !v.isInitializedThis())))
                return true;
        }
        for (int i = 0; i < frame.getStackSize(); i++) {
            var v = frame.getStack(i);
            if (v != null && (v.uninitializedInsn() != null || (v.isThis() && !v.isInitializedThis())))
                return true;
        }
        return false;
    }

    private static int valueKind(SimpleValue v) {
        if (v == null || v.isUninitialized() || v.type() == null) return 0;
        return switch (v.type().getSort()) {
            case Type.INT, Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT -> 1;
            case Type.LONG -> 2;
            case Type.FLOAT -> 3;
            case Type.DOUBLE -> 4;
            case Type.OBJECT, Type.ARRAY -> 5;
            default -> -1;
        };
    }

    private static boolean hasMixedParamKind(JMethod method, Map<AbstractInsnNode, SimpleFrame> frames, int argSlots) {
        var kinds = new int[argSlots];
        for (var f : frames.values()) {
            int limit = Math.min(argSlots, f.getLocals());
            for (int v = 0; v < limit; v++) {
                var val = f.getLocal(v);
                if (val == null || val.isUninitialized()) continue;
                int k = valueKind(val);
                if (kinds[v] == 0) kinds[v] = k;
                else if (kinds[v] != k) return true;
            }
        }
        return false;
    }

    private static boolean splitMixedPrimitiveLocals(Context context, JMethod method) {
        int argSlots = method.argSlots();
        int maxLocals = Math.max(method.maxLocals(), argSlots);
        var usedKinds = new int[maxLocals];

        for (var insn : method.insns()) {
            int slot = -1;
            int bit = 0;
            if (insn instanceof VarInsnNode v) {
                slot = v.var;
                bit = switch (v.getOpcode()) {
                    case ILOAD, ISTORE -> 1;
                    case LLOAD, LSTORE -> 2;
                    case FLOAD, FSTORE -> 4;
                    case DLOAD, DSTORE -> 8;
                    case ALOAD, ASTORE -> 16;
                    default -> 0;
                };
            } else if (insn instanceof IincInsnNode inc) {
                slot = inc.var;
                bit = 1;
            }
            if (slot >= 0 && slot < maxLocals && bit != 0) {
                usedKinds[slot] |= bit;
            }
        }

        var remaps = new HashMap<Long, Integer>();
        for (int s = argSlots; s < maxLocals; s++) {
            int mask = usedKinds[s];
            if (Integer.bitCount(mask) <= 1) {
                if (s > 0 && ((usedKinds[s - 1] & (2 | 8)) != 0) && mask != 0) {
                    int singleBit = mask;
                    remaps.put(((long) s << 8) | singleBit, allocForBit(method, singleBit));
                }
                continue;
            }
            boolean firstKept = false;
            for (int bit : new int[]{1, 2, 4, 8, 16}) {
                if ((mask & bit) == 0) continue;
                if (!firstKept && (s == 0 || ((usedKinds[s - 1] & (2 | 8)) == 0))) {
                    firstKept = true;
                    continue;
                }
                remaps.put(((long) s << 8) | bit, allocForBit(method, bit));
            }
        }

        if (remaps.isEmpty())
            return true;

        for (var insn : method.insns()) {
            if (insn instanceof VarInsnNode v) {
                int bit = switch (v.getOpcode()) {
                    case ILOAD, ISTORE -> 1;
                    case LLOAD, LSTORE -> 2;
                    case FLOAD, FSTORE -> 4;
                    case DLOAD, DSTORE -> 8;
                    case ALOAD, ASTORE -> 16;
                    default -> 0;
                };
                Integer ns = remaps.get(((long) v.var << 8) | bit);
                if (ns != null) v.var = ns;
            } else if (insn instanceof IincInsnNode inc) {
                Integer ns = remaps.get(((long) inc.var << 8) | 1);
                if (ns != null) inc.var = ns;
            }
        }

        if (method.hasSalt()) {
            Integer ns = remaps.get(((long) method.salt().local() << 8) | 1);
            if (ns != null) {
                method.salt().updateVar(ns);
            }
        }
        return true;
    }

    private static int allocForBit(JMethod method, int bit) {
        return switch (bit) {
            case 2 -> method.allocVar(Type.LONG_TYPE);
            case 4 -> method.allocVar(Type.FLOAT_TYPE);
            case 8 -> method.allocVar(Type.DOUBLE_TYPE);
            case 16 -> method.allocVar();
            default -> method.allocVar(Type.INT_TYPE);
        };
    }

    private static LabelNode splitAfterSingleSuperInit(Context context, JMethod method) {
        var frames = method.frames(context);
        if (frames == null) return null;

        MethodInsnNode superCall = null;
        for (var insn : method.insns()) {
            if (insn instanceof MethodInsnNode mi && mi.getOpcode() == INVOKESPECIAL && "<init>".equals(mi.name)) {
                var f = frames.get(insn);
                if (f != null && !f.isInitThis()) {
                    int recvIdx = f.getStackSize() - Type.getArgumentTypes(mi.desc).length - 1;
                    if (recvIdx >= 0 && f.getStack(recvIdx).isThis() && !f.getStack(recvIdx).isInitializedThis()) {
                        if (superCall != null) return null;
                        superCall = mi;
                    }
                }
            }
        }
        if (superCall == null) return null;

        for (var trap : method.traps()) {
            int startIdx = method.insns().indexOf(trap.start);
            int callIdx = method.insns().indexOf(superCall);
            if (startIdx >= 0 && startIdx <= callIdx) return null;
        }

        for (var cur = method.insns().getFirst(); cur != null && cur != superCall; cur = cur.getNext()) {
            if (cur instanceof JumpInsnNode || cur instanceof TableSwitchInsnNode || cur instanceof LookupSwitchInsnNode)
                return null;
        }

        var next = superCall.getNext();
        if (next instanceof LabelNode existing) {
            return existing;
        }
        var lbl = new LabelNode();
        method.insns().insert(superCall, lbl);
        return lbl;
    }

    private static AbstractInsnNode findLeadingSaltStore(JMethod method, int saltLocal) {
        int steps = 0;
        for (var cur = method.insns().getFirst(); cur != null && steps < 96; cur = cur.getNext(), steps++) {
            if (cur instanceof JumpInsnNode || cur instanceof TableSwitchInsnNode || cur instanceof LookupSwitchInsnNode)
                return null;
            if (cur instanceof VarInsnNode v && v.getOpcode() == ISTORE && v.var == saltLocal) {
                return v;
            }
        }
        return null;
    }

    private void fixLocals(JMethod method) {
        int maxUsed = method.argSlots();
        for (var insn : method.insns()) {
            if (insn instanceof VarInsnNode v) {
                var isCategoryTwo = v.getOpcode() == LLOAD || v.getOpcode() == LSTORE
                        || v.getOpcode() == DLOAD || v.getOpcode() == DSTORE;
                maxUsed = Math.max(maxUsed, v.var + (isCategoryTwo ? 2 : 1));
            } else if (insn instanceof IincInsnNode v) {
                maxUsed = Math.max(maxUsed, v.var + 1);
            }
        }
        if (maxUsed > method.maxLocals())
            method.setMaxLocals(maxUsed);
    }
}
