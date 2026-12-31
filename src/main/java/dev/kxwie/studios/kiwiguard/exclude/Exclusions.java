package dev.kxwie.studios.kiwiguard.exclude;

import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;

import java.util.HashSet;
import java.util.Set;

public enum Exclusions {
    GLOBAL("global", true, false, false),

    RENAME_CLASS("renameClass", true, true, true, "renameClasses"),
    RENAME_FIELD("renameField", true, true, false, "renameFields"),
    RENAME_METHOD("renameMethod", true, false, true, "renameMethods"),

    LOCAL_NAMES("localNames", true, false, true),
    LINE_NUMBERS("lineNumbers", true, false, true),
    TRIM("trim", true, true, true),

    METHOD_SALTING("methodSalting", true, false, true),
    CLASS_SALTING("classSalting", true, false, true),
    PARAMETER_OBFUSCATE("methodParameterObfuscate", true, false, true),
    METHOD_MERGE("methodMerge", true, false, true),

    REFERENCE_OBFUSCATE("referenceObfuscate", true, false, true),
    FIX_CONSTANTS("fixConstants", true, true, false),
    STATIC_ARRAY_SHIELD("staticArrayShield", true, true, true),
    INTEGER_ENCRYPTION("integerEncrypt", true, false, true),
    NUMBER_OBFUSCATE("obfuscateNumbers", true, false, true),
    ARITHMETIC_OBFUSCATE("obfuscateArithmetic", true, false, true),
    STRING_ENCRYPTION("stringEncrypt", true, false, true, "encryptStrings"),
    VIRTUALIZE("virtualize", true, false, true),

    SWITCH_OBFUSCATE("obfuscateSwitches", true, false, true),
    FLOW_FLATTEN("controlFlowFlatten", true, false, true),
    FLOW_SHUFFLE("controlFlowShuffle", true, false, true),
    BOGUS_JUMP("bogusJumps", true, false, true),
    EXCEPTION_FLOW("exceptionFlow", true, false, true),
    CLEAN_DEAD_CODE("cleanDeadCode", true, false, true),
    STRIP_METADATA("stripMetadata", true, true, true);

    private static final class Bucket {
        final Set<Exclusion> classExclusions = new HashSet<>();
        final Set<Exclusion> fieldExclusions = new HashSet<>();
        final Set<Exclusion> methodExclusions = new HashSet<>();
    }

    private final boolean excludesClass, excludesField, excludesMethod;
    private final String key;
    private final String[] aliases;
    private final ThreadLocal<Bucket> bucket = ThreadLocal.withInitial(Bucket::new);

    Exclusions(String key, boolean excludesClass, boolean excludesField, boolean excludesMethod, String... aliases) {
        this.key = key;
        this.aliases = aliases;
        this.excludesClass = excludesClass;
        this.excludesField = excludesField;
        this.excludesMethod = excludesMethod;
    }

    public static Exclusions fromKey(String key) {
        for (var e : values()) {
            if (e.key.equals(key))
                return e;
            for (var alias : e.aliases) {
                if (alias.equals(key))
                    return e;
            }
        }
        return null;
    }

    private static boolean evaluate(Set<Exclusion> rules, String target) {
        if (rules.isEmpty())
            return false;

        boolean hasExclusions = false;
        boolean hasInclusions = false;
        boolean matchedExclusion = false;
        boolean matchedInclusion = false;

        for (var rule : rules) {
            if (rule.isInclusion()) {
                hasInclusions = true;
                if (rule.matchesPattern(target))
                    matchedInclusion = true;
            } else {
                hasExclusions = true;
                if (rule.matchesPattern(target))
                    matchedExclusion = true;
            }
        }

        if (hasExclusions) {
            return matchedExclusion && !matchedInclusion;
        }
        return hasInclusions && !matchedInclusion;
    }

    public boolean excluded(JClass clazz) {
        var match = evaluate(bucket.get().classExclusions, clazz.originalName());
        if (this == GLOBAL) return match;
        return match || GLOBAL.excluded(clazz);
    }

    public boolean excluded(JField field) {
        return excluded(field.owner(), field);
    }

    public boolean excluded(JClass clazz, JField field) {
        return evaluate(bucket.get().fieldExclusions, clazz.originalName() + "." + field.simpleOriginalName());
    }

    public boolean excluded(JMethod method) {
        return excluded(method.owner(), method);
    }

    public boolean excluded(JClass clazz, JMethod method) {
        return evaluate(bucket.get().methodExclusions, clazz.originalName() + "." + method.simpleOriginalName());
    }

    public void clear() {
        Bucket b = bucket.get();
        b.classExclusions.clear();
        b.fieldExclusions.clear();
        b.methodExclusions.clear();
    }

    public static void clearAll() {
        for (var e : values()) {
            e.clear();
        }
    }

    public String key() {
        return key;
    }

    public boolean excludesClass() {
        return excludesClass;
    }

    public boolean excludesField() {
        return excludesField;
    }

    public boolean excludesMethod() {
        return excludesMethod;
    }

    public void addMethod(String pattern) {
        bucket.get().methodExclusions.add(new Exclusion(pattern));
    }

    public void addField(String pattern) {
        bucket.get().fieldExclusions.add(new Exclusion(pattern));
    }

    public void addClass(String pattern) {
        bucket.get().classExclusions.add(new Exclusion(pattern));
    }

    public Set<Exclusion> classExclusions() {
        return bucket.get().classExclusions;
    }

    public Set<Exclusion> fieldExclusions() {
        return bucket.get().fieldExclusions;
    }

    public Set<Exclusion> methodExclusions() {
        return bucket.get().methodExclusions;
    }
}
