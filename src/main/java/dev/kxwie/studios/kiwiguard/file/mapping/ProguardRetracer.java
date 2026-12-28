package dev.kxwie.studios.kiwiguard.file.mapping;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class ProguardRetracer {
    private static final Pattern FRAME_PATTERN = Pattern.compile(
            "^(\\s*at\\s+(?:[A-Za-z0-9_.$@/-]+/)?)([A-Za-z0-9_.$]+)\\.([A-Za-z0-9_$<>]+)\\(([^)]*)\\)(.*)$"
    );
    private static final Pattern HEADER_CLASS_PATTERN = Pattern.compile(
            "^((?:Caused by:\\s+|Suppressed:\\s+|Exception in thread \"[^\"]*\"\\s+)?)(?:([A-Za-z0-9_.$]+)(:.*|$))$"
    );

    private final Map<String, String> obfToOrigClass = new HashMap<>();
    private final Map<String, Map<String, Set<String>>> obfToOrigMethods = new HashMap<>();

    public static ProguardRetracer load(Path mapFile) throws IOException {
        return parse(Files.readString(mapFile));
    }

    public static ProguardRetracer parse(String mapContent) {
        var retracer = new ProguardRetracer();
        String currentOrigClass = null;
        String currentObfClass = null;

        for (var rawLine : mapContent.split("\\R")) {
            if (rawLine.isBlank() || rawLine.startsWith("#"))
                continue;

            if (!Character.isWhitespace(rawLine.charAt(0))) {
                int arrow = rawLine.indexOf(" -> ");
                if (arrow <= 0)
                    continue;
                currentOrigClass = rawLine.substring(0, arrow).trim();
                var rhs = rawLine.substring(arrow + 4).trim();
                if (rhs.endsWith(":"))
                    rhs = rhs.substring(0, rhs.length() - 1).trim();
                currentObfClass = rhs;
                retracer.obfToOrigClass.put(currentObfClass, currentOrigClass);
            } else if (currentObfClass != null) {
                var trimmed = rawLine.trim();
                int arrow = trimmed.indexOf(" -> ");
                if (arrow <= 0)
                    continue;
                var lhs = trimmed.substring(0, arrow).trim();
                var obfMember = trimmed.substring(arrow + 4).trim();
                int lparen = lhs.indexOf('(');
                if (lparen > 0) {
                    int spaceBeforeName = lhs.lastIndexOf(' ', lparen);
                    if (spaceBeforeName > 0) {
                        var origMethod = lhs.substring(spaceBeforeName + 1, lparen).trim();
                        retracer.obfToOrigMethods
                                .computeIfAbsent(currentObfClass, k -> new HashMap<>())
                                .computeIfAbsent(obfMember, k -> new LinkedHashSet<>())
                                .add(origMethod);
                    }
                }
            }
        }
        return retracer;
    }

    public String retrace(String stackTrace) {
        var lines = stackTrace.split("\\R", -1);
        List<String> out = new ArrayList<>(lines.length);
        for (var line : lines) {
            out.add(retraceLine(line));
        }
        return String.join("\n", out);
    }

    public String retraceLine(String line) {
        var fm = FRAME_PATTERN.matcher(line);
        if (fm.matches()) {
            var prefix = fm.group(1);
            var obfClass = fm.group(2);
            var obfMethod = fm.group(3);
            var source = fm.group(4);
            var suffix = fm.group(5);

            var origClass = obfToOrigClass.get(obfClass);
            if (origClass == null)
                return line;

            var methods = obfToOrigMethods.getOrDefault(obfClass, Map.of()).get(obfMethod);
            var origMethod = (methods == null || methods.isEmpty())
                    ? obfMethod
                    : String.join("|", methods);

            var simpleOrig = origClass.contains(".")
                    ? origClass.substring(origClass.lastIndexOf('.') + 1)
                    : origClass;
            int dollar = simpleOrig.indexOf('$');
            if (dollar > 0)
                simpleOrig = simpleOrig.substring(0, dollar);
            var newSource = "Native Method".equals(source) || "Unknown Source".equals(source)
                    ? source
                    : (source.contains(":")
                        ? simpleOrig + ".java" + source.substring(source.indexOf(':'))
                        : simpleOrig + ".java");
            return prefix + origClass + "." + origMethod + "(" + newSource + ")" + suffix;
        }

        var hm = HEADER_CLASS_PATTERN.matcher(line);
        if (hm.matches()) {
            var prefix = hm.group(1);
            var cls = hm.group(2);
            var rest = hm.group(3);
            var origClass = obfToOrigClass.get(cls);
            if (origClass != null) {
                return prefix + origClass + rest;
            }
        }
        return line;
    }
}
