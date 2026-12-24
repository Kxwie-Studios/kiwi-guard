package dev.kxwie.studios.kiwiguard.transform.impl.rename;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.ref.MethodCallNode;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public class MethodParameterObfuscationTransformer extends Transformer {
    private static final Set<String> SERIALIZATION_METHODS = Set.of(
            "writeObject(Ljava/io/ObjectOutputStream;)V",
            "readObject(Ljava/io/ObjectInputStream;)V",
            "readObjectNoData()V",
            "writeReplace()Ljava/lang/Object;",
            "readResolve()Ljava/lang/Object;"
    );

    private record ParamSpec(String newDesc, int expectedValue) {}

    public MethodParameterObfuscationTransformer() {
        super("Method Parameter Obfuscation", "methodParameterObfuscate");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        var graph = context.referenceGraph().build();
        var remappedByMethod = new LinkedHashMap<JMethod, ParamSpec>();

        for (var clazz : context.classes()) {
            if (clazz.isModule() || clazz.isRecord() || clazz.isEnum()) continue;
            if (Exclusions.PARAMETER_OBFUSCATE.excluded(clazz)) continue;

            for (var method : clazz.methods()) {
                if (cantEditMethod(clazz, method, false)) continue;
                if (method.isAbstract() || method.isNative()) continue;
                if (SERIALIZATION_METHODS.contains(method.simpleName())) continue;
                if (method.argSlots() + 1 > 255) continue;
                if (Exclusions.PARAMETER_OBFUSCATE.excluded(method)) continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR)) continue;

                if (!method.isNonHierarchical()) continue;

                var refs = graph.refs(method);
                if (refs.stream().anyMatch(MethodCallNode::cantEdit)) continue;

                var oldDesc = method.desc();
                var candidateDesc = oldDesc.replace(")", "I)");
                if (clazz.findMethod(method.name(), candidateDesc).isPresent()) continue;

                int paramLocal = method.allocParameter(Type.INT_TYPE);
                method.removeAccessFlags(ACC_VARARGS);
                int expectedVal = rng.nextInt();

                if (method.insns().size() > 0) {
                    var okLabel = new LabelNode();
                    var guard = new InsnList();
                    guard.add(new VarInsnNode(ILOAD, paramLocal));
                    guard.add(context.properties().add(ASMUtils.pushInt(expectedVal), Property.IGNORE_INTEGER));
                    guard.add(new InsnNode(IXOR));
                    guard.add(new JumpInsnNode(IFEQ, okLabel));
                    guard.add(new TypeInsnNode(NEW, "java/lang/IllegalStateException"));
                    guard.add(new InsnNode(DUP));
                    guard.add(new MethodInsnNode(INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false));
                    guard.add(new InsnNode(ATHROW));
                    guard.add(okLabel);
                    method.insns().insert(guard);
                }

                remappedByMethod.put(method, new ParamSpec(method.desc(), expectedVal));
                markChange();
            }
        }

        if (remappedByMethod.isEmpty()) return;

        var callerFrames = new HashMap<JMethod, Map<AbstractInsnNode, SimpleFrame>>();
        var modifiedCalls = new HashSet<MethodInsnNode>();
        for (var entry : remappedByMethod.entrySet()) {
            var target = entry.getKey();
            var spec = entry.getValue();

            for (var ref : graph.refs(target)) {
                if (!(ref.insn() instanceof MethodInsnNode call)) continue;
                if (!modifiedCalls.add(call)) continue;

                var caller = ref.caller();
                var frames = callerFrames.computeIfAbsent(caller, m -> m.frames(context));
                var frame = frames != null ? frames.get(call) : null;

                call.desc = spec.newDesc();

                var push = new InsnList();
                if (caller.canSalt(frame)) {
                    int mask = caller.seed();
                    int masked = caller.salt().value() & mask;
                    push.add(caller.salt().load());
                    push.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
                    push.add(new InsnNode(IAND));
                    push.add(context.properties().add(ASMUtils.pushInt(masked ^ spec.expectedValue()), Property.IGNORE_INTEGER));
                    push.add(new InsnNode(IXOR));
                } else {
                    push.add(context.properties().add(ASMUtils.pushInt(spec.expectedValue()), Property.IGNORE_INTEGER));
                }
                caller.insns().insertBefore(call, push);
            }
        }
    }
}
