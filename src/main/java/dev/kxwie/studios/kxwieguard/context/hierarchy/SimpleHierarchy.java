package dev.kxwie.studios.kxwieguard.context.hierarchy;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.tree.impl.JClass;
import dev.kxwie.studios.kxwieguard.tree.impl.JField;
import dev.kxwie.studios.kxwieguard.tree.impl.JMethod;
import org.objectweb.asm.Type;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;


public class SimpleHierarchy implements IHierarchy {
    private final Context context;
    private final Predicate<JMethod> blacklistedMethod = (JMethod::isNonHierarchical); 
    private final Predicate<JField> blacklistedField = (JField::isNonHierarchical); 

    public SimpleHierarchy(Context context) {
        this.context = context;
    }

    @Override
    public void build() {
        var classes = context.jarClasses();
        this.clearHierarchy(classes);

        classes.forEach(this::build);
        classes.forEach(clazz -> {
            clazz.methods().forEach(this::build);
            clazz.fields().forEach(this::build);
        });
    }

    @Override
    public void build(JClass clazz) {
        var parents = getTree(clazz).stream()
                .map(context::forName)
                .filter(e -> e != clazz)
                .toList();

        clazz.parents().addAll(parents);
        for(var parent : parents) {
            parent.children().add(clazz);
        }
    }

    @Override
    public void build(JMethod method) {
        var owner = method.owner();
        if(blacklistedMethod.test(method))
            return;

        
        for(var parent : owner.parents()) {
            var opt = parent.findMethod(method.name(), method.desc());
            if(opt.isEmpty())
                continue;

            var parentMethod = opt.get();
            if(parentMethod.isVirtual() != method.isVirtual())
                continue;

            if(blacklistedMethod.test(parentMethod))
                continue;

            method.parents().add(parentMethod);
            parentMethod.children().add(method);
        }

        
        for(var child : owner.children()) {
            var opt = child.findMethod(method.name(), method.desc());
            if(opt.isEmpty())
                continue;

            var childMethod = opt.get();
            if(childMethod.isVirtual() != method.isVirtual())
                continue;

            if(blacklistedMethod.test(childMethod))
                continue;

            method.children().add(childMethod);
            childMethod.parents().add(method);
        }
    }

    @Override
    public void build(JField field) {
        var owner = field.owner();
        if(blacklistedField.test(field))
            return;

        
        for(var parent : owner.parents()) {
            var opt = parent.findField(field.name(), field.desc());
            if(opt.isEmpty())
                continue;

            var parentField = opt.get();
            if(parentField.isVirtual() != field.isVirtual())
                continue;

            if(blacklistedField.test(parentField))
                continue;

            field.parents().add(parentField);
            parentField.children().add(field);
        }

        
        for(var child : owner.children()) {
            var opt = child.findField(field.name(), field.desc());
            if(opt.isEmpty())
                continue;

            var childField = opt.get();
            if(childField.isVirtual() != field.isVirtual())
                continue;

            if(blacklistedField.test(childField))
                continue;

            field.children().add(childField);
            childField.parents().add(field);
        }
    }

    @Override
    public void buildIfEmpty(JClass clazz) {
        if(!clazz.tree().isEmpty())
            return;

        build(clazz);
    }

    @Override
    public void buildIfEmpty(JMethod method) {
        if(!method.tree().isEmpty())
            return;

        build(method);
    }

    @Override
    public void buildIfEmpty(JField field) {
        if(!field.tree().isEmpty())
            return;

        build(field);
    }

    @Override
    public String commonSuperClass(String type1, String type2) {
        if (type1.equals(type2))
            return type1;

        if(type1.startsWith("[") || type2.startsWith("[")) {
            if(!type1.startsWith("[") || !type2.startsWith("["))
                return object;

            return commonArray(type1, type2);
        }

        if(!context.hasClass(type1) || !context.hasClass(type2))
            return object;

        var node = context.forName(type1);
        var other = context.forName(type2);

        if(node.parents().isEmpty())
            build(node);
        if(other.parents().isEmpty())
            build(other);

        if(node.isAssignableFrom(other))
            return node.name();
        if(other.isAssignableFrom(node))
            return other.name();

        if(node.isInterface() || other.isInterface())
            return object;

        var nodeClasses = new LinkedHashSet<JClass>();
        var otherClasses = new LinkedHashSet<JClass>();
        getSuperClasses(node, nodeClasses);
        getSuperClasses(other, otherClasses);

        if(otherClasses.contains(node))
            return node.name();
        if(nodeClasses.contains(other))
            return other.name();

        for(var clazz : nodeClasses) {
            if(otherClasses.contains(clazz))
                return clazz.name();
        }

        return object;
    }

    private String commonArray(String type1, String type2) {
        var t1 = Type.getObjectType(type1);
        var t2 = Type.getObjectType(type2);
        int d1 = t1.getDimensions();
        int d2 = t2.getDimensions();
        var e1 = t1.getElementType();
        var e2 = t2.getElementType();

        if (d1 != d2) {
            int minDims = Math.min(d1, d2);
            var shorterElem = (d1 < d2) ? e1 : e2;
            int refDims = (shorterElem.getSort() == Type.OBJECT) ? minDims : minDims - 1;
            return refDims <= 0 ? object : "[".repeat(refDims) + "Ljava/lang/Object;";
        }

        if (e1.getSort() == Type.OBJECT && e2.getSort() == Type.OBJECT) {
            var common = commonSuperClass(e1.getInternalName(), e2.getInternalName());
            return "[".repeat(d1) + "L" + common + ";";
        }

        if (e1.equals(e2)) {
            return type1;
        }

        int refDims = d1 - 1;
        return refDims <= 0 ? object : "[".repeat(refDims) + "Ljava/lang/Object;";
    }

    private void getSuperClasses(JClass clazz, Set<JClass> classes) {
        if(!classes.add(clazz))
            return;

        if(clazz.superName() == null || !context.hasClass(clazz.superName()))
            return;

        var superClazz = context.forName(clazz.superName());
        getSuperClasses(superClazz, classes);
    }

    private List<String> getTree(JClass clazz) {
        var tree = new ArrayList<String>();
        trace(context, clazz, tree);
        return tree;
    }

    private void clearHierarchy(List<JClass> classes) {
        classes.forEach(clazz -> {
            clazz.clear();

            clazz.methods().forEach(JMethod::clear);
            clazz.fields().forEach(JField::clear);
        });
        context.libraries().values().forEach(lib -> {
            lib.children().clear();
            lib.methods().forEach(m -> m.children().clear());
            lib.fields().forEach(f -> f.children().clear());
        });
    }
}