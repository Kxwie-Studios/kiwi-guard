package dev.kxwie.studios.kiwiguard.naming;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public enum Mappings {
    CLASS, FIELD, METHOD;

    private final Map<String, Mapping> mappings;
    private final Set<String> newKeys;
    private final Set<String> newPrefixes;

    Mappings() {
        this.mappings = new HashMap<>();
        this.newKeys = new HashSet<>();
        this.newPrefixes = new HashSet<>();
    }

    public void register(String oldKey, Mapping newKey) {
        var prev = mappings.put(oldKey, newKey);
        if (prev != null && !prev.key().equals(newKey.key())) {
            rebuildIndexes();
            return;
        }
        indexKey(newKey.key());
    }

    private void indexKey(String k) {
        newKeys.add(k);
        if (this == METHOD) {
            int p = k.indexOf('(');
            if (p > 0) {
                newPrefixes.add(k.substring(0, p + 1));
            }
        } else if (this == FIELD) {
            int sp = k.indexOf(' ');
            if (sp > 0) {
                newPrefixes.add(k.substring(0, sp + 1));
            }
        }
    }

    private void rebuildIndexes() {
        newKeys.clear();
        newPrefixes.clear();
        for (var m : mappings.values()) {
            indexKey(m.key());
        }
    }

    public Mapping retrieve(String oldKey) {
        return mappings.getOrDefault(oldKey, new Mapping(oldKey, oldKey));
    }

    public boolean containsOld(String oldKey) {
        return mappings.containsKey(oldKey);
    }

    public boolean containsNew(String key) {
        return newKeys.contains(key);
    }

    public boolean containsNewPrefix(String prefix) {
        return newPrefixes.contains(prefix);
    }

    public Map<String, Mapping> getMappings() {
        return mappings;
    }

    public void clear() {
        mappings.clear();
        newKeys.clear();
        newPrefixes.clear();
    }

    public static void clearAll() {
        for (var mapping : values()) {
            mapping.clear();
        }
    }
}
