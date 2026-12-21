package dev.kxwie.studios.kiwiguard.transform.impl.salt;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.ref.MethodCallNode;
import dev.kxwie.studios.kiwiguard.analysis.ref.ReferenceGraph;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.salt.ISalt;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;


public class MethodSaltTransformer extends Transformer {
    public MethodSaltTransformer() {
        super("Method Salting", "methodSalting");
    }

    @Override
    public void transform(Context context) {
        var graph = context.referenceGraph().build();
        var saltedMethods = new HashSet<JMethod>();

        
        for(var clazz : context.classes()) {
            registerClass(context, graph, clazz, saltedMethods);
        }

        
        for(var method : saltedMethods) {
            method.salt().updateVar(method.allocParameter(Type.INT_TYPE));
            markChange();
        }

        var modified = new HashSet<AbstractInsnNode>();
        for(var method : saltedMethods) {
            var refs = graph.refs(method);
            var salt = method.salt();

            for(var ref : refs) {
                if (!(ref.insn() instanceof MethodInsnNode call))
                    continue;
                if(!modified.add(call)) 
                    continue;

                var caller = ref.caller();
                var frames = caller.frames(context);
                if (frames == null)
                    continue;

                salt(context, caller, salt, call, frames);
            }
        }
    }

    private void salt(Context context, JMethod caller, ISalt salt, MethodInsnNode call, Map<AbstractInsnNode, SimpleFrame> frames) {
        var list = new InsnList();

        if(!caller.canSalt(frames.get(call))) { 
            list.add(context.properties().add(ASMUtils.pushInt(salt.value()), Property.UNPROTECTED_SALT));
        } else {
            var mask = caller.seed();
            var masked = caller.salt().value() & mask;

            list.add(caller.salt().load());
            list.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IAND));
            list.add(context.properties().add(ASMUtils.pushInt(masked ^ salt.value()), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IXOR));
        }

        caller.insns().insertBefore(call, list);
        call.desc = call.desc.replace(")", "I)");
    }

    private void registerClass(Context context, ReferenceGraph graph, JClass clazz, Set<JMethod> saltedMethods) {
        var toCheck = new HashSet<JMethod>();

        
        for(var method : clazz.methods()) {
            var impactedClasses = impactedClasses(context, clazz, method);

            if(skipMethodAndTree(graph, method, impactedClasses)) {
                toCheck.addAll(method.tree());
                toCheck.add(method);
            }
        }

        
        for(var method : clazz.methods()) {
            if(toCheck.contains(method))
                continue;

            var newDesc = method.desc().replace(")", "I)");
            var impacted = impactedClasses(context, clazz, method);
            boolean collision = false;
            for (var member : impacted) {
                if (member.findMethod(method.name(), newDesc).isPresent()) {
                    collision = true;
                    break;
                }
            }
            if(collision)
                continue;

            registerMethodTree(context, clazz, method, saltedMethods);
        }
    }

    private void registerMethodTree(Context context, JClass clazz, JMethod method, Set<JMethod> saltedMethods) {
        var impacted = impactedClasses(context, clazz, method);
        var salt = findOrGenerateSalt(context, method, impacted);

        for(var member : method.tree()) {
            if(!saltedMethods.add(member))
                continue;

            member.removeAccessFlags(ACC_VARARGS);
            member.makeSalt(salt, -1);
        }

        if(!saltedMethods.add(method))
            return;

        method.removeAccessFlags(ACC_VARARGS);
        method.makeSalt(salt, -1);
    }

    private int findOrGenerateSalt(Context context, JMethod method, Set<JClass> impactedClasses) {
        for(var clazz : impactedClasses) {
            var foundOpt = clazz.findMethod(method.name(), method.desc());
            if(foundOpt.isEmpty())
                continue;

            var found = foundOpt.get();
            if(!found.hasSalt())
                continue;

            return found.salt().value();
        }

        return rng(context).nextInt();
    }

    private boolean skipMethodAndTree(ReferenceGraph graph, JMethod method, Set<JClass> impactedClasses) {
        if(method.owner().isLibMethod(method))
            return true;

        var targetName = method.name();
        var targetDesc = method.desc();

        for(var member : impactedClasses) {
            var current = member.findMethod(targetName, targetDesc).orElse(method);

            if(member.isLibMethod(current))
                return true;

            if(Exclusions.METHOD_SALTING.excluded(member))
                return true;

            if(Exclusions.METHOD_SALTING.excluded(member, current))
                return true;

            if(cantEditMethod(member, current, false))
                return true;

            var refs = graph.refs(current);
            if (refs.stream().anyMatch(MethodCallNode::cantEdit))
                return true;
        }

        return false;
    }

    private Set<JClass> impactedClasses(Context context, JClass clazz, JMethod method) {
        var classes = new HashSet<>(clazz.children());
        classes.add(clazz);

        for(var parent : clazz.tree()) {
            if(!parent.hasMethodInTree(context, method))
                continue;

            classes.add(parent);
            classes.addAll(parent.children());
        }

        return classes;
    }
}