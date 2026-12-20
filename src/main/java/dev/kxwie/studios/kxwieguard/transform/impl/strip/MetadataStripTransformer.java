package dev.kxwie.studios.kxwieguard.transform.impl.strip;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.exclude.Exclusions;
import dev.kxwie.studios.kxwieguard.transform.Setting;
import dev.kxwie.studios.kxwieguard.transform.Transformer;
import dev.kxwie.studios.kxwieguard.tree.impl.JClass;
import dev.kxwie.studios.kxwieguard.tree.impl.JMethod;

import java.util.ArrayList;

public class MetadataStripTransformer extends Transformer {
    private final Setting<Boolean> stripSourceFile = setting("stripSourceFile", true);
    private final Setting<Boolean> stripSignatures = setting("stripSignatures", false);
    private final Setting<Boolean> stripInnerClasses = setting("stripInnerClasses", false);
    private final Setting<Boolean> markSynthetic = setting("markSynthetic", true);

    public MetadataStripTransformer() {
        super("Strip Metadata", "stripMetadata");
    }

    @Override
    public void transform(Context context) {
        var targets = new ArrayList<JClass>(context.classes());
        targets.addAll(context.artificials().values());

        for (var clazz : targets) {
            if (Exclusions.STRIP_METADATA.excluded(clazz))
                continue;

            boolean changed = false;

            if (stripSourceFile.value()) {
                if (clazz.sourceFile() != null || clazz.sourceDebug() != null) {
                    clazz.setSourceFile(null);
                    clazz.setSourceDebug(null);
                    changed = true;
                }
            }

            if (stripSignatures.value()) {
                if (clazz.core().signature != null) {
                    clazz.core().signature = null;
                    changed = true;
                }
                for (var field : clazz.fields()) {
                    if (Exclusions.STRIP_METADATA.excluded(field))
                        continue;
                    if (field.core().signature != null) {
                        field.core().signature = null;
                        changed = true;
                    }
                }
                for (var method : clazz.methods()) {
                    if (Exclusions.STRIP_METADATA.excluded(method))
                        continue;
                    if (method.core().signature != null) {
                        method.core().signature = null;
                        changed = true;
                    }
                }
            }

            if (stripInnerClasses.value()) {
                if (clazz.core().innerClasses != null && !clazz.core().innerClasses.isEmpty()) {
                    clazz.core().innerClasses.clear();
                    changed = true;
                }
                if (clazz.core().outerClass != null || clazz.core().outerMethod != null) {
                    clazz.core().outerClass = null;
                    clazz.core().outerMethod = null;
                    clazz.core().outerMethodDesc = null;
                    changed = true;
                }
            }

            if (markSynthetic.value() && !clazz.isRecord() && !clazz.isAnnotation() && !clazz.isModule()) {
                for (var field : clazz.fields()) {
                    if (Exclusions.STRIP_METADATA.excluded(field))
                        continue;
                    if (field.name().equals("serialVersionUID") && field.desc().equals("J"))
                        continue;
                    if (!field.isSynthetic() && (!field.isPublic() || !field.name().equals(field.originalName()))) {
                        field.addAccessFlags(ACC_SYNTHETIC);
                        changed = true;
                    }
                }
                for (var method : clazz.methods()) {
                    if (Exclusions.STRIP_METADATA.excluded(method))
                        continue;
                    if (shouldSkipSynthetic(clazz, method))
                        continue;
                    if (!method.isSynthetic() && (!method.isPublic() || !method.name().equals(method.originalName()))) {
                        method.addAccessFlags(ACC_SYNTHETIC);
                        changed = true;
                    }
                }
            }

            if (changed) {
                markChange();
            }
        }
    }

    private static boolean shouldSkipSynthetic(JClass clazz, JMethod method) {
        if (method.isSpecial() || method.isAbstract() || method.isNative())
            return true;
        if (method.name().equals("main") && method.desc().equals("([Ljava/lang/String;)V"))
            return true;
        if (clazz.isEnum() && (method.name().equals("values") || method.name().equals("valueOf")))
            return true;
        return false;
    }
}
