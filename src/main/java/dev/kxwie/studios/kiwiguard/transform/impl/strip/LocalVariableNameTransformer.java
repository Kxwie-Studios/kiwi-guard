package dev.kxwie.studios.kiwiguard.transform.impl.strip;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleValue;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import org.objectweb.asm.tree.*;

import java.util.*;

public class LocalVariableNameTransformer extends Transformer {
    private final Setting<Boolean> multiplexSlots = setting("multiplexSlots", true);

    public LocalVariableNameTransformer() {
        super("Remove Local Names", "localNames");
    }

    @Override
    public void transform(Context context) {
        for (var clazz : context.classes()) {
            if (Exclusions.LOCAL_NAMES.excluded(clazz))
                continue;

            for (var method : clazz.methods()) {
                if (Exclusions.LOCAL_NAMES.excluded(method))
                    continue;

                method.core().parameters = null;
                method.localVariables().clear();
                method.core().visibleLocalVariableAnnotations = null;
                method.core().invisibleLocalVariableAnnotations = null;
                markChange();

                if (multiplexSlots.value() && !cantObfuscateBody(clazz, method, false, false)) {
                    multiplexLocalSlots(context, method);
                }
            }
        }
    }

    private void multiplexLocalSlots(Context context, JMethod method) {
        if (!method.traps().isEmpty() || method.insns().size() < 8 || method.insns().size() > 1600)
            return;

        var frames = method.frames(context);
        if (frames == null)
            return;

        var insns = method.insns().toArray();
        int argSlots = method.argSlots();
        int maxLocal = method.maxLocals();
        if (maxLocal <= argSlots + 1)
            return;

        var firstIdx = new int[maxLocal];
        var lastIdx = new int[maxLocal];
        var slotKind = new int[maxLocal];
        Arrays.fill(firstIdx, Integer.MAX_VALUE);
        Arrays.fill(lastIdx, -1);

        var labelIndex = new HashMap<LabelNode, Integer>();
        for (int i = 0; i < insns.length; i++) {
            if (insns[i] instanceof LabelNode l) {
                labelIndex.put(l, i);
            }
        }

        var backEdges = new ArrayList<int[]>();
        for (int i = 0; i < insns.length; i++) {
            var insn = insns[i];
            if (insn instanceof JumpInsnNode jmp) {
                Integer t = labelIndex.get(jmp.label);
                if (t != null && t <= i) {
                    backEdges.add(new int[]{t, i});
                }
            } else if (insn instanceof TableSwitchInsnNode ts) {
                recordSwitchBackEdges(ts.dflt, ts.labels, i, labelIndex, backEdges);
            } else if (insn instanceof LookupSwitchInsnNode ls) {
                recordSwitchBackEdges(ls.dflt, ls.labels, i, labelIndex, backEdges);
            }

            if (insn instanceof VarInsnNode v) {
                int s = v.var;
                if (s < argSlots || s >= maxLocal) continue;
                int op = v.getOpcode();
                int kind = switch (op) {
                    case ILOAD, ISTORE -> 1;
                    case FLOAD, FSTORE -> 2;
                    case ALOAD, ASTORE -> 3;
                    default -> -1;
                };
                if (kind == -1) {
                    slotKind[s] = -1;
                    if (s + 1 < maxLocal) slotKind[s + 1] = -1;
                } else {
                    if (slotKind[s] == 0) slotKind[s] = kind;
                    else if (slotKind[s] != kind) slotKind[s] = -1;
                }
                firstIdx[s] = Math.min(firstIdx[s], i);
                lastIdx[s] = Math.max(lastIdx[s], i);
            } else if (insn instanceof IincInsnNode inc) {
                int s = inc.var;
                if (s < argSlots || s >= maxLocal) continue;
                if (slotKind[s] == 0) slotKind[s] = 1;
                else if (slotKind[s] != 1) slotKind[s] = -1;
                firstIdx[s] = Math.min(firstIdx[s], i);
                lastIdx[s] = Math.max(lastIdx[s], i);
            }
        }

        for (int s = argSlots; s < maxLocal; s++) {
            if (slotKind[s] <= 0 || lastIdx[s] < firstIdx[s]) continue;
            for (int i = 0; i < insns.length; i++) {
                var f = frames.get(insns[i]);
                if (f != null && s < f.getLocals()) {
                    var lv = f.getLocal(s);
                    if (lv != null && lv != SimpleValue.UNINITIALIZED_VALUE && lv.uninitializedInsn() != null) {
                        slotKind[s] = -1;
                        break;
                    }
                }
            }
        }

        var remaps = new HashMap<Integer, Integer>();
        var claimed = new HashSet<Integer>();

        for (int a = argSlots; a < maxLocal; a++) {
            if (slotKind[a] <= 0 || lastIdx[a] < firstIdx[a] || claimed.contains(a)) continue;
            for (int b = argSlots; b < maxLocal; b++) {
                if (b == a || slotKind[b] <= 0 || slotKind[b] == slotKind[a]) continue;
                if (lastIdx[b] < firstIdx[b] || claimed.contains(b)) continue;
                if (lastIdx[a] >= firstIdx[b]) continue;
                if (crossesBackEdge(firstIdx[a], lastIdx[b], backEdges)) continue;
                if (!(insns[firstIdx[b]] instanceof VarInsnNode st) || !isStore(st.getOpcode())) continue;

                remaps.put(b, a);
                claimed.add(a);
                claimed.add(b);
                break;
            }
        }

        if (remaps.isEmpty())
            return;

        var savedVars = new HashMap<AbstractInsnNode, Integer>();
        for (var insn : insns) {
            if (insn instanceof VarInsnNode v && remaps.containsKey(v.var)) {
                savedVars.put(v, v.var);
                v.var = remaps.get(v.var);
            } else if (insn instanceof IincInsnNode inc && remaps.containsKey(inc.var)) {
                savedVars.put(inc, inc.var);
                inc.var = remaps.get(inc.var);
            }
        }

        if (method.frames(context) == null) {
            for (var e : savedVars.entrySet()) {
                if (e.getKey() instanceof VarInsnNode v) v.var = e.getValue();
                else if (e.getKey() instanceof IincInsnNode inc) inc.var = e.getValue();
            }
        } else {
            markChange();
        }
    }

    private static void recordSwitchBackEdges(
            LabelNode dflt,
            List<LabelNode> labels,
            int idx,
            Map<LabelNode, Integer> labelIndex,
            List<int[]> backEdges
    ) {
        Integer dt = labelIndex.get(dflt);
        if (dt != null && dt <= idx) backEdges.add(new int[]{dt, idx});
        for (var l : labels) {
            Integer t = labelIndex.get(l);
            if (t != null && t <= idx) backEdges.add(new int[]{t, idx});
        }
    }

    private static boolean crossesBackEdge(int start, int end, List<int[]> backEdges) {
        for (var edge : backEdges) {
            if (edge[0] <= end && edge[1] >= start) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStore(int op) {
        return op == ISTORE || op == FSTORE || op == ASTORE;
    }
}
