package dev.kxwie.studios.kiwiguard.transform.impl.flow;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.SwitchUtils;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public class SwitchObfuscationTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 4000;
    private final Setting<Integer> decoys = setting("decoys", 2);

    public SwitchObfuscationTransformer() {
        super("Switch Bijection Obfuscation", "obfuscateSwitches");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int decoyCount = Math.max(0, Math.min(6, decoys.value()));

        for (var clazz : context.classes()) {
            if (clazz.isModule()) continue;
            if (Exclusions.SWITCH_OBFUSCATE.excluded(clazz)) continue;

            for (var method : clazz.methods()) {
                if (cantEditMethod(clazz, method)) continue;
                if (Exclusions.SWITCH_OBFUSCATE.excluded(method)) continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR)) continue;
                if (method.insns().size() == 0 || method.insns().size() > MAX_METHOD_INSNS) continue;

                var frames = method.frames(context);
                boolean changed = false;

                for (var insn : method.insns().toArray()) {
                    if (method.insns().size() > MAX_METHOD_INSNS) break;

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

                    int oddMul = rng.nextInt() | 1;
                    if (oddMul == 1 || oddMul == -1) oddMul = 0x45D9F3B;
                    int xorMask = rng.nextInt();

                    var mapped = new HashMap<Integer, LabelNode>(realCases.size() + decoyCount);
                    for (var entry : realCases.entrySet()) {
                        int encKey = (entry.getKey() * oddMul) ^ xorMask;
                        mapped.put(encKey, entry.getValue());
                    }

                    var decoyTrampolines = new InsnList();
                    for (int d = 0; d < decoyCount; d++) {
                        int candidate = rng.nextInt();
                        if (mapped.containsKey(candidate)) continue;
                        var decoyLabel = new LabelNode();
                        mapped.put(candidate, decoyLabel);
                        decoyTrampolines.add(decoyLabel);
                        decoyTrampolines.add(new JumpInsnNode(GOTO, dflt));
                    }

                    var prefix = new InsnList();
                    prefix.add(context.properties().add(ASMUtils.pushInt(oddMul), Property.IGNORE_INTEGER));
                    prefix.add(new InsnNode(IMUL));

                    var frame = frames != null ? frames.get(insn) : null;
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
                    if (decoyTrampolines.size() > 0) {
                        method.insns().insert(newSwitch, decoyTrampolines);
                    }
                    method.insns().remove(insn);
                    changed = true;
                }

                if (changed) markChange();
            }
        }
    }
}
