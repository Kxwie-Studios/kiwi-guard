package dev.kxwie.studios.kxwieguard.transform.impl.rename;

import dev.kxwie.studios.kxwieguard.analysis.ref.MethodCallNode;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.exclude.Exclusions;
import dev.kxwie.studios.kxwieguard.property.Property;
import dev.kxwie.studios.kxwieguard.transform.Transformer;
import dev.kxwie.studios.kxwieguard.tree.impl.JMethod;
import dev.kxwie.studios.kxwieguard.utils.ASMUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.HashMap;
import java.util.HashSet;

public class MethodParameterObfuscationTransformer extends Transformer {

    public MethodParameterObfuscationTransformer() {
        super("Method Parameter Obfuscation", "methodParameterObfuscate");
    }

    @Override
    public void transform(Context context) {
        var graph = context.referenceGraph().build();
        var remappedByMethod = new HashMap<JMethod, String>();

        for (var clazz : context.classes()) {
            if (Exclusions.PARAMETER_OBFUSCATE.excluded(clazz)) continue;
            if (clazz.isRecord() || clazz.isEnum()) continue;

            for (var method : clazz.methods()) {
                if (cantEditMethod(clazz, method, false)) continue;
                if (method.isAbstract() || method.isNative()) continue;
                if (Exclusions.PARAMETER_OBFUSCATE.excluded(method)) continue;
                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR)) continue;

                if (!method.isNonHierarchical()) continue;

                var refs = graph.refs(method);
                if (refs.stream().anyMatch(MethodCallNode::cantEdit)) continue;

                var oldDesc = method.desc();
                var candidateDesc = oldDesc.replace(")", "I)");
                if (clazz.findMethod(method.name(), candidateDesc).isPresent()) continue;

                method.allocParameter(Type.INT_TYPE);
                method.removeAccessFlags(ACC_VARARGS);

                remappedByMethod.put(method, method.desc());
                markChange();
            }
        }

        if (remappedByMethod.isEmpty()) return;

        var modifiedCalls = new HashSet<MethodInsnNode>();
        for (var entry : remappedByMethod.entrySet()) {
            var target = entry.getKey();
            var newDesc = entry.getValue();

            for (var ref : graph.refs(target)) {
                if (!(ref.insn() instanceof MethodInsnNode call)) continue;
                if (!modifiedCalls.add(call)) continue;

                call.desc = newDesc;

                var push = new InsnList();
                push.add(ASMUtils.pushInt(0));
                ref.caller().insns().insertBefore(call, push);
            }
        }
    }
}
