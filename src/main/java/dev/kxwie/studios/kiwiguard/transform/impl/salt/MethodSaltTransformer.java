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

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

public class MethodSaltTransformer extends Transformer {
    private static final Set<String> SERIALIZATION_METHODS = Set.of(
            "writeObject(Ljava/io/ObjectOutputStream;)V",
            "readObject(Ljava/io/ObjectInputStream;)V",
            "readObjectNoData()V",
            "writeReplace()Ljava/lang/Object;",
            "readResolve()Ljava/lang/Object;"
    );

    public MethodSaltTransformer() {
        super("Method Salting", "methodSalting");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        var graph = context.referenceGraph().build();
        var saltedMethods = new LinkedHashSet<JMethod>();
        var callerFrameCache = new HashMap<JMethod, Map<AbstractInsnNode, SimpleFrame>>();

        for (var clazz : context.classes()) {
            registerClass(context, graph, clazz, saltedMethods, callerFrameCache, rng);
        }

        for (var method : saltedMethods) {
            method.salt().updateVar(method.allocParameter(Type.INT_TYPE));
            markChange();
        }

        var modified = new HashSet<AbstractInsnNode>();
        for (var method : saltedMethods) {
            var refs = graph.refs(method);
            var salt = method.salt();

            for (var ref : refs) {
                if (!(ref.insn() instanceof MethodInsnNode call))
                    continue;
                if (!modified.add(call))
                    continue;

                var caller = ref.caller();
                var frames = callerFrameCache.get(caller);
                if (frames == null) {
                    frames = caller.frames(context);
                    if (frames != null)
                        callerFrameCache.put(caller, frames);
                }
                if (frames == null)
                    continue;

                salt(context, caller, salt, call, frames);
            }
        }
    }

    private void salt(Context context, JMethod caller, ISalt salt, MethodInsnNode call, Map<AbstractInsnNode, SimpleFrame> frames) {
        var list = new InsnList();

        if (!caller.canSalt(frames.get(call))) {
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

    private void registerClass(
            Context context,
            ReferenceGraph graph,
            JClass clazz,
            Set<JMethod> saltedMethods,
            Map<JMethod, Map<AbstractInsnNode, SimpleFrame>> callerFrameCache,
            Random rng
    ) {
        var toCheck = new HashSet<JMethod>();

        for (var method : clazz.methods()) {
            var impactedClasses = impactedClasses(context, clazz, method);

            if (skipMethodAndTree(context, graph, method, impactedClasses, callerFrameCache)) {
                toCheck.addAll(method.tree());
                toCheck.add(method);
            }
        }

        for (var method : clazz.methods()) {
            if (toCheck.contains(method))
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
            if (collision)
                continue;

            registerMethodTree(context, clazz, method, saltedMethods, rng);
        }
    }

    private void registerMethodTree(Context context, JClass clazz, JMethod method, Set<JMethod> saltedMethods, Random rng) {
        var impacted = impactedClasses(context, clazz, method);
        var salt = findOrGenerateSalt(method, impacted, rng);

        for (var memberClass : impacted) {
            var opt = memberClass.findMethod(method.name(), method.desc());
            if (opt.isEmpty())
                continue;
            var member = opt.get();
            if (!saltedMethods.add(member))
                continue;

            member.removeAccessFlags(ACC_VARARGS);
            member.makeSalt(salt, -1);
        }

        for (var member : method.tree()) {
            if (!saltedMethods.add(member))
                continue;

            member.removeAccessFlags(ACC_VARARGS);
            member.makeSalt(salt, -1);
        }

        if (!saltedMethods.add(method))
            return;

        method.removeAccessFlags(ACC_VARARGS);
        method.makeSalt(salt, -1);
    }

    private int findOrGenerateSalt(JMethod method, Set<JClass> impactedClasses, Random rng) {
        for (var clazz : impactedClasses) {
            var foundOpt = clazz.findMethod(method.name(), method.desc());
            if (foundOpt.isEmpty())
                continue;

            var found = foundOpt.get();
            if (!found.hasSalt())
                continue;

            return found.salt().value();
        }

        return rng.nextInt();
    }

    private static boolean isRecordAccessor(JClass owner, JMethod method) {
        if (!owner.isRecord() || owner.core().recordComponents == null)
            return false;
        for (var comp : owner.core().recordComponents) {
            if (comp.name.equals(method.name()) && ("()" + comp.descriptor).equals(method.desc())) {
                return true;
            }
        }
        return false;
    }

    private boolean skipMethodAndTree(
            Context context,
            ReferenceGraph graph,
            JMethod method,
            Set<JClass> impactedClasses,
            Map<JMethod, Map<AbstractInsnNode, SimpleFrame>> callerFrameCache
    ) {
        if (method.owner().isLibMethod(method))
            return true;

        var targetName = method.name();
        var targetDesc = method.desc();
        if (SERIALIZATION_METHODS.contains(targetName + targetDesc))
            return true;

        for (var member : impactedClasses) {
            var current = member.findMethod(targetName, targetDesc).orElse(method);

            if (member.isLibMethod(current))
                return true;

            if (isRecordAccessor(member, current))
                return true;

            if (current.argSlots() + 1 > 255)
                return true;

            if (Exclusions.METHOD_SALTING.excluded(member))
                return true;

            if (Exclusions.METHOD_SALTING.excluded(member, current))
                return true;

            if (cantEditMethod(member, current, false))
                return true;

            var refs = graph.refs(current);
            for (var ref : refs) {
                if (ref.cantEdit())
                    return true;
                if (ref.insn() instanceof MethodInsnNode) {
                    var caller = ref.caller();
                    var frames = callerFrameCache.containsKey(caller)
                            ? callerFrameCache.get(caller)
                            : caller.frames(context);
                    callerFrameCache.putIfAbsent(caller, frames);
                    if (frames == null)
                        return true;
                }
            }
        }

        return false;
    }

    private Set<JClass> impactedClasses(Context context, JClass clazz, JMethod method) {
        var classes = new LinkedHashSet<JClass>();
        if (method.isPrivate() || method.isStatic() || method.isSpecial()) {
            classes.add(clazz);
            return classes;
        }
        var queue = new java.util.ArrayDeque<JClass>();
        classes.add(clazz);
        queue.add(clazz);

        while (!queue.isEmpty()) {
            var cur = queue.poll();
            for (var child : cur.children()) {
                if (classes.add(child)) {
                    queue.add(child);
                }
            }
            for (var parent : cur.parents()) {
                if (parent.hasMethodInTree(context, method) && classes.add(parent)) {
                    queue.add(parent);
                }
            }
        }

        return classes;
    }
}