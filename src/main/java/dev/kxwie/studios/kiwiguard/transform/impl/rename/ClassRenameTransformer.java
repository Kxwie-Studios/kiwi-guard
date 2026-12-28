package dev.kxwie.studios.kiwiguard.transform.impl.rename;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.naming.Mapping;
import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.IAccessFlags;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class ClassRenameTransformer extends Transformer {
    private static final String MIXIN_ANNOTATION = "org/spongepowered/asm/mixin/Mixin";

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

        var pinnedPackages = computePinnedPackages(context);
        var defaultPrefix = prefix.value().replace('.', '/');
        if (defaultPrefix.isEmpty() && context.hasModuleDescriptor()) {
            defaultPrefix = "kg/internal/";
        }
        var packagesWithMovedClasses = new HashSet<String>();
        for (var clazz : classes) {
            if (clazz.isModule() || Exclusions.RENAME_CLASS.excluded(clazz))
                continue;
            var basePrefix = pinnedPackages.getOrDefault(clazz.name(), defaultPrefix);
            var origPkg = packagePrefix(clazz.name());
            if (!origPkg.equals(basePrefix)) {
                packagesWithMovedClasses.add(origPkg);
            }
        }

        if (widenAccess.value()) {
            for (var clazz : context.jarClasses()) {
                if (clazz.isModule() || clazz.isAnnotatedBy(MIXIN_ANNOTATION))
                    continue;
                boolean excluded = Exclusions.RENAME_CLASS.excluded(clazz);
                if (excluded && !packagesWithMovedClasses.contains(packagePrefix(clazz.name())))
                    continue;

                widenToPublic(clazz);
                for (var field : clazz.fields()) {
                    if (!field.isPrivate())
                        widenToPublic(field);
                }
                for (var method : clazz.methods()) {
                    if (!method.isPrivate() && !method.name().equals("<clinit>") && !hasNarrowExcludedOverride(clazz, method))
                        widenToPublic(method);
                }
            }
        }

        for (var clazz : classes) {
            if (clazz.isModule())
                continue;
            if (Exclusions.RENAME_CLASS.excluded(clazz))
                continue;

            var basePrefix = pinnedPackages.getOrDefault(clazz.name(), defaultPrefix);
            var newClassName = context.dictionary().newClassName(basePrefix);
            Mappings.CLASS.register(clazz.name(), new Mapping(newClassName, newClassName));
            clazz.setSourceFile(newClassName + ".java");
            markChange();
        }

        remap(context);
    }

    private static boolean hasNarrowExcludedOverride(JClass owner, JMethod method) {
        for (var child : owner.children()) {
            if (child.isLibrary() || Exclusions.RENAME_CLASS.excluded(child) || child.isAnnotatedBy(MIXIN_ANNOTATION)) {
                var opt = child.findMethod(method.name(), method.desc());
                if (opt.isPresent() && !opt.get().isPublic())
                    return true;
            }
        }
        return false;
    }

    private static Map<String, String> computePinnedPackages(Context context) {
        var adjacency = new HashMap<String, Set<String>>();
        for (var clazz : context.jarClasses()) {
            var name = clazz.name();
            if (clazz.core().nestHostClass != null)
                link(adjacency, name, clazz.core().nestHostClass);
            if (clazz.core().nestMembers != null) {
                for (var m : clazz.core().nestMembers)
                    link(adjacency, name, m);
            }
            if (clazz.core().permittedSubclasses != null) {
                for (var sub : clazz.core().permittedSubclasses)
                    link(adjacency, name, sub);
            }
        }

        var pinned = new HashMap<String, String>();
        var visited = new HashSet<String>();
        for (var start : adjacency.keySet()) {
            if (!visited.add(start))
                continue;

            var component = new ArrayList<String>();
            var queue = new ArrayDeque<String>();
            queue.add(start);
            while (!queue.isEmpty()) {
                var cur = queue.poll();
                component.add(cur);
                for (var next : adjacency.getOrDefault(cur, Set.of())) {
                    if (visited.add(next))
                        queue.add(next);
                }
            }

            String fixedPkg = null;
            for (var member : component) {
                if (!context.hasJarClass(member)) {
                    fixedPkg = packagePrefix(member);
                    break;
                }
                var c = context.forName(member);
                if (c.isLibrary() || c.isModule() || Exclusions.RENAME_CLASS.excluded(c)) {
                    fixedPkg = packagePrefix(member);
                    break;
                }
            }

            if (fixedPkg != null) {
                for (var member : component) {
                    pinned.put(member, fixedPkg);
                }
            }
        }
        return pinned;
    }

    private static void link(Map<String, Set<String>> graph, String a, String b) {
        if (a == null || b == null || a.equals(b))
            return;
        graph.computeIfAbsent(a, k -> new HashSet<>()).add(b);
        graph.computeIfAbsent(b, k -> new HashSet<>()).add(a);
    }

    private static String packagePrefix(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash >= 0 ? internalName.substring(0, slash + 1) : "";
    }

    private static void widenToPublic(IAccessFlags target) {
        if (target.isPublic())
            return;
        target.removeAccessFlags(ACC_PRIVATE | ACC_PROTECTED);
        target.addAccessFlags(ACC_PUBLIC);
    }
}
