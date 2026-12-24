package dev.kxwie.studios.kiwiguard.naming.dictionary;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;

import java.util.Collection;

public class SimpleDictionary implements IDictionary {
    private final Context context;
    private final String dictionary;
    private int classCounter = 0;

    public SimpleDictionary(Context context, String dictionary) {
        if (dictionary == null || dictionary.isEmpty())
            throw new IllegalArgumentException("Dictionary must not be null or empty");

        this.context = context;
        this.dictionary = dictionary;
    }

    @Override
    public String newClassName(String prefix) {
        var result = "";

        do {
            result = prefix + newName(classCounter++);
        } while (isClassMapped(result));

        return result;
    }

    private boolean isClassMapped(String name) {
        return context.hasClass(name) || Mappings.CLASS.containsNew(name);
    }

    @Override
    public String newMethodName(String prefix, JClass owner, String desc) {
        int counter = 0;
        var result = "";

        do {
            result = prefix + newName(counter++);
        } while (isMappedMethod(owner, result));

        return result;
    }

    @Override
    public String newMethodName(String prefix, Collection<JClass> impacted, String desc) {
        int counter = 0;
        var result = "";

        do {
            result = prefix + newName(counter++);
        } while (isMappedMethodAny(impacted, result));

        return result;
    }

    @Override
    public String newFieldName(String prefix, JClass owner, String desc) {
        int counter = 0;
        var result = "";

        do {
            result = prefix + newName(counter++);
        } while (isMappedField(owner, result));

        return result;
    }

    @Override
    public String newFieldName(String prefix, Collection<JClass> impacted, String desc) {
        int counter = 0;
        var result = "";

        do {
            result = prefix + newName(counter++);
        } while (isMappedFieldAny(impacted, result));

        return result;
    }

    @Override
    public String newClassName() {
        return newClassName("");
    }

    @Override
    public String newMethodName(JClass owner, String desc) {
        return newMethodName("", owner, desc);
    }

    @Override
    public String newFieldName(JClass owner, String desc) {
        return newFieldName("", owner, desc);
    }

    @Override
    public String newName(int count) {
        int base = dictionary.length();
        var result = new StringBuilder();

        for (int i = count; i >= 0; i = (i / base) - 1) {
            int idx = i % base;
            result.append(dictionary.charAt(idx));
        }

        return result.reverse().toString();
    }

    @Override
    public void revertClass() {
        classCounter--;
    }

    @Override
    public void revertMethod() {}

    @Override
    public void revertField() {}

    
    private boolean isMappedMethodAny(Collection<JClass> classes, String name) {
        for (var clazz : classes) {
            if (isMappedMethod(clazz, name))
                return true;
        }
        return false;
    }

    private boolean isMappedFieldAny(Collection<JClass> classes, String name) {
        for (var clazz : classes) {
            if (isMappedField(clazz, name))
                return true;
        }
        return false;
    }

    private boolean isMappedMethod(JClass clazz, String name) {
        for(var member : clazz.tree()) {
            var mappedName = "%s.%s(".formatted(member.name(), name);
            if(Mappings.METHOD.getMappings().values().stream().anyMatch(e -> e.key().startsWith(mappedName)))
                return true;

            if(member.methods().stream().anyMatch(e -> e.name().equals(name)))
                return true;
        }

        var mappedName = "%s.%s(".formatted(clazz.name(), name);
        if(Mappings.METHOD.getMappings().values().stream().anyMatch(e -> e.key().startsWith(mappedName)))
            return true;

        return clazz.methods().stream().anyMatch(e -> e.name().equals(name));
    }

    private boolean isMappedField(JClass clazz, String name) {
        for(var member : clazz.tree()) {
            var mappedName = "%s.%s ".formatted(member.name(), name);
            if(Mappings.FIELD.getMappings().values().stream().anyMatch(e -> e.key().startsWith(mappedName)))
                return true;

            if(member.fields().stream().anyMatch(e -> e.name().equals(name)))
                return true;
        }

        var mappedName = "%s.%s ".formatted(clazz.name(), name);
        if(Mappings.FIELD.getMappings().values().stream().anyMatch(e -> e.key().startsWith(mappedName)))
            return true;

        return clazz.fields().stream().anyMatch(e -> e.name().equals(name));
    }
}
