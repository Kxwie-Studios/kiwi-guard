package dev.kxwie.studios.kiwiguard.transform.impl.rename;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.naming.Mapping;
import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.IAccessFlags;

import java.util.ArrayList;
import java.util.Collections;

public class ClassRenameTransformer extends Transformer {
    private final Setting<String> prefix = setting("prefix", "");
    private final Setting<Boolean> randomize = setting("randomize", false);
    private final Setting<Boolean> widenAccess = setting("widenAccess", true);

    public ClassRenameTransformer() {
        super("Rename Classes", "renameClasses");
    }

    @Override
    public void transform(Context context) {
        var classes = new ArrayList<>(context.classes());
        if (randomize.value())
            Collections.shuffle(classes, rng(context));

        if (widenAccess.value()) {
            for (var clazz : context.jarClasses()) {
                if (clazz.isModule())
                    continue;
                widenToPublic(clazz);
                for (var field : clazz.fields()) {
                    if (!field.isPrivate())
                        widenToPublic(field);
                }
                for (var method : clazz.methods()) {
                    if (!method.isPrivate() && !method.name().equals("<clinit>"))
                        widenToPublic(method);
                }
            }
        }

        for (var clazz : classes) {
            if (Exclusions.RENAME_CLASS.excluded(clazz))
                continue;

            var basePrefix = prefix.value().replace('.', '/');
            var nestHost = clazz.core().nestHostClass;
            if (nestHost != null && context.hasJarClass(nestHost)) {
                var hostClass = context.forName(nestHost);
                if (Exclusions.RENAME_CLASS.excluded(hostClass)) {
                    int slash = nestHost.lastIndexOf('/');
                    basePrefix = slash >= 0 ? nestHost.substring(0, slash + 1) : "";
                }
            }

            var newClassName = context.dictionary().newClassName(basePrefix);
            Mappings.CLASS.register(clazz.name(), new Mapping(newClassName, newClassName));
            clazz.setSourceFile(newClassName + ".java");
            markChange();
        }

        remap(context);
    }

    private static void widenToPublic(IAccessFlags target) {
        if (target.isPublic())
            return;
        target.removeAccessFlags(ACC_PRIVATE | ACC_PROTECTED);
        target.addAccessFlags(ACC_PUBLIC);
    }
}
