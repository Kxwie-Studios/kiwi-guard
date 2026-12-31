package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.classgen.impl.OpaqueSBoxClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.SwitchUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public class SwitchObfuscationTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 4500;
    private final Setting<Integer> decoys = setting("decoys", 3);

    public SwitchObfuscationTransformer() {
        super("Switch Bijection Obfuscation", "obfuscateSwitches");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int decoyCount = Math.max(0, Math.min(8, decoys.value()));
        OpaqueSBoxClassGenerator sboxGen = null;

        for (var clazz : context.transformTargets()) {
            if (clazz.isModule() || clazz.properties().has(Property.TRAP_EXCEPTION, Property.VM_RUNTIME, Property.ARRAY_ORACLE)) continue;
            if (Exclusions.SWITCH_OBFUSCATE.excluded(clazz)) continue;

            for (var method : clazz.methods()) {
                if (cantObfuscateBody(clazz, method, true, true)) continue;
                if (Exclusions.SWITCH_OBFUSCATE.excluded(method)) continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_FLOW)) continue;
                if (method.insns().size() == 0 || method.insns().size() > MAX_METHOD_INSNS) continue;

                var frames = method.frames(context);
                if (frames == null) continue;
                boolean changed = false;
                int shadowVar = -1;

                for (var insn : method.insns().toArray()) {
                    if (method.insns().size() > MAX_METHOD_INSNS) break;
                    var frame = frames.get(insn);
                    if (frame == null || !frame.isInitThis()) continue;

                    LabelNode dflt;
                    Map<Integer, LabelNode> realCases = new LinkedHashMap<>();

                    if (insn instanceof TableSwitchInsnNode table) {
                        dflt = table.dflt;
                        for (int i = 0; i < table.labels.size(); i++) {
                            var lbl = table.labels.get(i);
                            if (lbl != dflt) {
                                realCases.put(table.min + i, lbl);
                            }
                        }
                    } else if (insn instanceof LookupSwitchInsnNode lookup) {
                        dflt = lookup.dflt;
                        for (int i = 0; i < lookup.keys.size(); i++) {
                            var lbl = lookup.labels.get(i);
                            if (lbl != dflt) {
                                realCases.put(lookup.keys.get(i), lbl);
                            }
                        }
                    } else {
                        continue;
                    }

                    if (realCases.size() < 2) continue;

                    if (shadowVar == -1 && decoyCount > 0) {
                        shadowVar = method.allocVar(Type.INT_TYPE);
                        var init = new InsnList();
                        init.add(ASMUtils.pushInt(rng.nextInt()));
                        init.add(new VarInsnNode(ISTORE, shadowVar));
                        method.insns().insert(init);
                    }

                    int oddMul = rng.nextInt() | 1;
                    if (oddMul == 1 || oddMul == -1) oddMul = 0x45D9F3B;
                    int xorMask = rng.nextInt();

                    var mapped = new HashMap<Integer, LabelNode>(realCases.size() + decoyCount);
                    for (var entry : realCases.entrySet()) {
                        int encKey = (entry.getKey() * oddMul) ^ xorMask;
                        mapped.put(encKey, entry.getValue());
                    }

                    var realTargets = new ArrayList<>(realCases.values());
                    var decoyBlocks = new InsnList();
                    var decoyLabels = new ArrayList<LabelNode>();
                    for (int d = 0; d < decoyCount; d++) {
                        int candidate = rng.nextInt();
                        if (mapped.containsKey(candidate)) continue;
                        var decoyLabel = new LabelNode();
                        mapped.put(candidate, decoyLabel);
                        decoyLabels.add(decoyLabel);
                    }

                    if (!decoyLabels.isEmpty() && sboxGen == null) {
                        sboxGen = new OpaqueSBoxClassGenerator(rng);
                        sboxGen.create(context);
                    }

                    for (int d = 0; d < decoyLabels.size(); d++) {
                        var decoyLabel = decoyLabels.get(d);
                        int dm = rng.nextInt() | 1;
                        int da = rng.nextInt();
                        var fallbackTarget = (d + 1 < decoyLabels.size()) ? decoyLabels.get(d + 1) : dflt;
                        var fakeAlt = realTargets.get(rng.nextInt(realTargets.size()));

                        decoyBlocks.add(decoyLabel);
                        decoyBlocks.add(new VarInsnNode(ILOAD, shadowVar));
                        decoyBlocks.add(ASMUtils.pushInt(dm));
                        decoyBlocks.add(new InsnNode(IMUL));
                        decoyBlocks.add(ASMUtils.pushInt(da));
                        decoyBlocks.add(new InsnNode(IXOR));
                        decoyBlocks.add(new InsnNode(DUP));
                        decoyBlocks.add(new VarInsnNode(ISTORE, shadowVar));
                        decoyBlocks.add(new MethodInsnNode(INVOKESTATIC, sboxGen.helperClass.name(), sboxGen.spnA0.name(), "(I)I", false));
                        decoyBlocks.add(new VarInsnNode(ILOAD, shadowVar));
                        decoyBlocks.add(new MethodInsnNode(INVOKESTATIC, sboxGen.helperClass.name(), sboxGen.spnB0.name(), "(I)I", false));
                        decoyBlocks.add(new JumpInsnNode(IF_ICMPEQ, fakeAlt));
                        decoyBlocks.add(new JumpInsnNode(GOTO, fallbackTarget));
                    }

                    var prefix = new InsnList();
                    prefix.add(context.properties().add(ASMUtils.pushInt(oddMul), Property.IGNORE_INTEGER));
                    prefix.add(new InsnNode(IMUL));

                    if (method.canSalt(frame)) {
                        int mask = method.seed();
                        int masked = method.salt().value() & mask;
                        prefix.add(method.salt().load());
                        prefix.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
                        prefix.add(new InsnNode(IAND));
                        prefix.add(context.properties().add(ASMUtils.pushInt(masked ^ xorMask), Property.IGNORE_INTEGER));
                        prefix.add(new InsnNode(IXOR));
                        prefix.add(new InsnNode(IXOR));
                    } else {
                        prefix.add(context.properties().add(ASMUtils.pushInt(xorMask), Property.IGNORE_INTEGER));
                        prefix.add(new InsnNode(IXOR));
                    }

                    var newSwitch = SwitchUtils.createLookup(dflt, mapped);
                    method.insns().insertBefore(insn, prefix);
                    method.insns().insertBefore(insn, newSwitch);
                    if (decoyBlocks.size() > 0) {
                        method.insns().insert(newSwitch, decoyBlocks);
                    }
                    method.insns().remove(insn);
                    changed = true;
                }

                if (changed) markChange();
            }
        }
    }
}
