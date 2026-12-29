package dev.kxwie.studios.kiwiguard.naming;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public enum Mappings {
    CLASS, FIELD, METHOD;

    private static final class State {
        final Map<String, Mapping> mappings = new HashMap<>();
        final Set<String> newKeys = new HashSet<>();
        final Set<String> newPrefixes = new HashSet<>();
    }

    private final ThreadLocal<State> state = ThreadLocal.withInitial(State::new);

    public void register(String oldKey, Mapping newKey) {
        State s = state.get();
        var prev = s.mappings.put(oldKey, newKey);
        if (prev != null && !prev.key().equals(newKey.key())) {
            rebuildIndexes(s);
            return;
        }
        indexKey(s, newKey.key());
    }

    private void indexKey(State s, String k) {
        s.newKeys.add(k);
        if (this == METHOD) {
            int p = k.indexOf('(');
            if (p > 0) {
                s.newPrefixes.add(k.substring(0, p + 1));
            }
        } else if (this == FIELD) {
            int sp = k.indexOf(' ');
            if (sp > 0) {
                s.newPrefixes.add(k.substring(0, sp + 1));
            }
        }
    }

    private void rebuildIndexes(State s) {
        s.newKeys.clear();
        s.newPrefixes.clear();
        for (var m : s.mappings.values()) {
            indexKey(s, m.key());
        }
    }

    public Mapping retrieve(String oldKey) {
        return state.get().mappings.getOrDefault(oldKey, new Mapping(oldKey, oldKey));
    }

    public boolean containsOld(String oldKey) {
        return state.get().mappings.containsKey(oldKey);
    }

    public boolean containsNew(String key) {
        return state.get().newKeys.contains(key);
    }

    public boolean containsNewPrefix(String prefix) {
        return state.get().newPrefixes.contains(prefix);
    }

    public Map<String, Mapping> getMappings() {
        return state.get().mappings;
    }

    public void clear() {
        State s = state.get();
        s.mappings.clear();
        s.newKeys.clear();
        s.newPrefixes.clear();
    }

    public static void clearAll() {
        for (var mapping : values()) {
            mapping.clear();
        }
    }
}
