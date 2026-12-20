package dev.kxwie.studios.kxwieguard.exclude;

import dev.kxwie.studios.kxwieguard.tree.impl.JClass;
import dev.kxwie.studios.kxwieguard.tree.impl.JField;
import dev.kxwie.studios.kxwieguard.tree.impl.JMethod;

import java.util.Objects;

public class Exclusion {
    private final StringFilter filter;
    private final boolean inclusion;

    public Exclusion(String pattern) {
        if(pattern.startsWith("!")) {
            inclusion = true;
            pattern = pattern.substring(1);
        } else {
            inclusion = false;
        }

        this.filter = new StringFilter(pattern);
    }

    public boolean isInclusion() {
        return inclusion;
    }

    public boolean matchesPattern(String target) {
        return filter.test(target);
    }

    public boolean matchesClass(JClass clazz) {
        var match = filter.test(clazz.originalName());
        return inclusion != match;
    }

    public boolean matchesMethod(JMethod method) {
        return matchesMethod(method.owner(), method);
    }

    public boolean matchesField(JField field) {
        return matchesField(field.owner(), field);
    }

    public boolean matchesMethod(JClass clazz, JMethod method) {
        var match = filter.test(clazz.originalName() + "." + method.simpleOriginalName());
        return inclusion != match;
    }

    public boolean matchesField(JClass clazz, JField field) {
        var match = filter.test(clazz.originalName() + "." + field.simpleOriginalName());
        return inclusion != match;
    }

    @Override
    public int hashCode() {
        return Objects.hash(inclusion, filter.string());
    }

    @Override
    public boolean equals(Object obj) {
        if(!(obj instanceof Exclusion e))
            return false;

        return e.inclusion == inclusion && e.filter.string().equals(filter.string());
    }

    @Override
    public String toString() {
        return (inclusion ? "!" : "") + filter.string();
    }
}