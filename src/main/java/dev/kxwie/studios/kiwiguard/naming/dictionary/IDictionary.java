package dev.kxwie.studios.kiwiguard.naming.dictionary;


import dev.kxwie.studios.kiwiguard.tree.impl.JClass;

import java.util.Collection;

public interface IDictionary {
    String newClassName(String prefix);
    String newMethodName(String prefix, JClass owner, String desc);
    String newFieldName(String prefix, JClass owner, String desc);

    default String newMethodName(String prefix, Collection<JClass> impacted, String desc) {
        return newMethodName(prefix, impacted.iterator().next(), desc);
    }

    default String newFieldName(String prefix, Collection<JClass> impacted, String desc) {
        return newFieldName(prefix, impacted.iterator().next(), desc);
    }

    String newClassName();
    String newMethodName(JClass owner, String desc);
    String newFieldName(JClass owner, String desc);

    String newName(int count);

    void revertClass();
    void revertMethod();
    void revertField();
}
