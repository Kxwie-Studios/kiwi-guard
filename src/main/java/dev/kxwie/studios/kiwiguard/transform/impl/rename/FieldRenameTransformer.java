package dev.kxwie.studios.kiwiguard.transform.impl.rename;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.naming.Mapping;
import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.utils.MemberUtils;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

public class FieldRenameTransformer extends Transformer {
    private final Setting<Boolean>  preserveRecordNames = setting("preserveRecordNames", true);
    private final Setting<Boolean>  renameEnumConstants = setting("renameEnumConstants", false);
    private final Setting<String>   prefix = setting("prefix", "");
    private final Setting<Boolean>  shuffle = setting("shuffle", false);

    public FieldRenameTransformer() {
        super("Rename Fields", "renameFields");
    }

    @Override
    public void transform(Context context) {
        for(var clazz : context.classes()) {
            mapFields(context, clazz);
        }

        remap(context);
        if(!preserveRecordNames.value())
            transformRecordMethods(context);
    }

    
    private void transformRecordMethods(Context context) {
        if(!context.hasClass("java/lang/runtime/ObjectMethods")) {
            Logger.warn("Couldn't find java.lang.runtime.ObjectMethods class in obfuscator context, skipping preserveRecordNames");
            return;
        }

        var objectMethodsClass = context.forName("java/lang/runtime/ObjectMethods");
        var bootstrapMethod = objectMethodsClass.findMethod(
                "bootstrap",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/TypeDescriptor;Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/invoke/MethodHandle;)Ljava/lang/Object;"
        ).orElse(null);

        if(bootstrapMethod == null) {
            Logger.warn("Failed to find `bootstrap` method in `java.lang.runtime.ObjectMethods` class, report this bug to the github page.");
            return;
        }

        
        var graph = context.referenceGraph().build();
        var bootstrapRefs = graph.refs(bootstrapMethod);

        for(var ref : bootstrapRefs) {
            if(!(ref.insn() instanceof InvokeDynamicInsnNode indy))
                continue;

            var callerClass = ref.callerClass();
            if(!callerClass.isRecord() || indy.bsmArgs.length < 2)
                continue;

            
            var namesArg = indy.bsmArgs[1];
            if(!(namesArg instanceof String))
                continue;

            var newNames = new StringBuilder();
            for(int i = 2; i < indy.bsmArgs.length; i++) {
                var arg = indy.bsmArgs[i];
                if(!(arg instanceof Handle handle))
                    continue;

                newNames.append(handle.getName());
                if (i < indy.bsmArgs.length - 1) {
                    newNames.append(";");
                }
            }

            indy.bsmArgs[1] = newNames.toString();
        }
    }

    private void mapFields(Context context, JClass clazz) {
        if(shuffle.value()) {
            var seed = rng(context).nextLong();

            Collections.shuffle(clazz.core().fields, new Random(seed));
            Collections.shuffle(clazz.fields(), new Random(seed));
        }

        for(var field : clazz.fields()) {
            var impactedClasses = impactedClasses(context, clazz, field);
            if(skipHierarchy(field, impactedClasses))
                continue;

            var name = findOrGenerateName(context, clazz, impactedClasses, field);
            for(var member : impactedClasses) {
                var oldId = MemberUtils.fullField(member, field);
                if(Mappings.FIELD.containsOld(oldId))
                    continue;

                var newId = MemberUtils.fullField(member.name(), name, field.desc());
                Mappings.FIELD.register(oldId, new Mapping(newId, name));

                markChange();
            }
        }
    }

    private String findOrGenerateName(Context context, JClass clazz, Set<JClass> impactedClasses, JField field) {
        for(var member : impactedClasses) {
            var id = MemberUtils.fullField(member, field);

            if(Mappings.FIELD.containsOld(id))
                return Mappings.FIELD.retrieve(id).value();
        }

        return context.dictionary().newFieldName(prefix.value(), impactedClasses, field.desc());
    }

    private boolean skipHierarchy(JField field, Set<JClass> impactedClass) {
        if(field.owner().isLibField(field))
            return true;

        if(field.name().equals("serialVersionUID") && field.desc().equals("J"))
            return true;

        if(!renameEnumConstants.value() && (field.access() & ACC_ENUM) != 0)
            return true;

        var targetName = field.name();
        var targetDesc = field.desc();

        for(var member : impactedClass) {
            var current = member.findField(targetName, targetDesc).orElse(field);

            if(member.isLibrary() || member.isLibField(current))
                return true;

            if(Exclusions.RENAME_FIELD.excluded(member))
                return true;

            if(Exclusions.RENAME_FIELD.excluded(member, current))
                return true;
        }

        return false;
    }

    private Set<JClass> impactedClasses(Context context, JClass clazz, JField field) {
        var classes = new HashSet<JClass>();
        if (field.isPrivate()) {
            classes.add(clazz);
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
                if (parent.hasFieldInTree(context, field) && classes.add(parent)) {
                    queue.add(parent);
                }
            }
        }

        return classes;
    }
}
