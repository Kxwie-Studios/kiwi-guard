package dev.kxwie.studios.kiwiguard.transform.impl.rename;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.naming.Mapping;
import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.MemberUtils;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

public class MethodRenameTransformer extends Transformer {
    private static final Set<String> SERIALIZATION_METHODS = Set.of(
            "writeObject(Ljava/io/ObjectOutputStream;)V",
            "readObject(Ljava/io/ObjectInputStream;)V",
            "readObjectNoData()V",
            "writeReplace()Ljava/lang/Object;",
            "readResolve()Ljava/lang/Object;"
    );

    private final Setting<String> prefix = setting("prefix", "");
    private final Setting<Boolean> shuffle = setting("shuffle", false);

    public MethodRenameTransformer() {
        super("Rename Methods", "renameMethods");
    }

    @Override
    public void transform(Context context) {
        for(var clazz : context.classes()) {
            mapMethods(context, clazz);
        }

        remapLambdaSamNames(context);
        remap(context);
    }

    private void remapLambdaSamNames(Context context) {
        for (var clazz : context.jarClasses()) {
            for (var method : clazz.methods()) {
                for (var insn : method.insns()) {
                    if (!(insn instanceof InvokeDynamicInsnNode indy))
                        continue;

                    if (!"java/lang/invoke/LambdaMetafactory".equals(indy.bsm.getOwner()))
                        continue;

                    if (indy.bsmArgs == null || indy.bsmArgs.length < 1 || !(indy.bsmArgs[0] instanceof Type samType))
                        continue;

                    var returnType = Type.getReturnType(indy.desc);
                    if (returnType.getSort() != Type.OBJECT)
                        continue;

                    var samId = MemberUtils.fullMethod(returnType.getInternalName(), indy.name, samType.getDescriptor());
                    if (Mappings.METHOD.containsOld(samId)) {
                        indy.name = Mappings.METHOD.retrieve(samId).value();
                    }
                }
            }
        }
    }

    private void mapMethods(Context context, JClass clazz) {
        if(shuffle.value()) {
            var seed = rng(context).nextLong();

            Collections.shuffle(clazz.core().methods, new Random(seed));
            Collections.shuffle(clazz.methods(), new Random(seed));
        }

        for(var method : clazz.methods()) {
            var impactedClasses = impactedClasses(context, clazz, method);
            if(skipHierarchy(method, impactedClasses))
                continue;

            var name = findOrGenerateName(context, clazz, impactedClasses, method);
            for(var member : impactedClasses) {
                var oldId = MemberUtils.fullMethod(member, method);
                if(Mappings.METHOD.containsOld(oldId))
                    continue;

                var newId = MemberUtils.fullMethod(member.name(), name, method.desc());
                Mappings.METHOD.register(oldId, new Mapping(newId, name));

                markChange();
            }
        }
    }

    private String findOrGenerateName(Context context, JClass clazz, Set<JClass> impactedClasses, JMethod method) {
        for(var member : impactedClasses) {
            var id = MemberUtils.fullMethod(member, method);

            if(Mappings.METHOD.containsOld(id))
                return Mappings.METHOD.retrieve(id).value();
        }

        return context.dictionary().newMethodName(prefix.value(), impactedClasses, method.desc());
    }

    private boolean isRecordAccessor(JClass owner, JMethod method) {
        if (!owner.isRecord() || owner.core().recordComponents == null)
            return false;

        for (var comp : owner.core().recordComponents) {
            if (comp.name.equals(method.name()) && ("()" + comp.descriptor).equals(method.desc())) {
                return true;
            }
        }
        return false;
    }

    private boolean skipHierarchy(JMethod method, Set<JClass> impactedClasses) {
        if(method.owner().isLibMethod(method))
            return true;

        var targetName = method.name();
        var targetDesc = method.desc();
        var sig = targetName + targetDesc;
        if (SERIALIZATION_METHODS.contains(sig))
            return true;

        for(var member : impactedClasses) {
            var current = member.findMethod(targetName, targetDesc).orElse(method);

            if(member.isLibrary() || member.isLibMethod(current))
                return true;

            if(isRecordAccessor(member, current))
                return true;

            if(Exclusions.RENAME_METHOD.excluded(member))
                return true;

            if(Exclusions.RENAME_METHOD.excluded(member, current))
                return true;

            if(cantEditMethod(member, current, false, true))
                return true;
        }

        return false;
    }

    private Set<JClass> impactedClasses(Context context, JClass clazz, JMethod method) {
        var classes = new java.util.LinkedHashSet<JClass>();
        if (method.isPrivate() || method.isSpecial()) {
            classes.add(clazz);
            return classes;
        }

        if (method.isStatic()) {
            var queue = new ArrayDeque<JClass>();
            classes.add(clazz);
            queue.add(clazz);
            while (!queue.isEmpty()) {
                var current = queue.poll();
                for (var child : current.children()) {
                    if (child.findMethod(method.name(), method.desc()).isEmpty() && classes.add(child)) {
                        queue.add(child);
                    }
                }
            }
            return classes;
        }

        var queue = new ArrayDeque<JClass>();
        classes.add(clazz);
        queue.add(clazz);

        while (!queue.isEmpty()) {
            var current = queue.poll();
            for (var child : current.children()) {
                if (classes.add(child)) {
                    queue.add(child);
                }
            }
            for (var parent : current.parents()) {
                if (parent.hasMethodInTree(context, method) && classes.add(parent)) {
                    queue.add(parent);
                }
            }
        }

        return classes;
    }
}
