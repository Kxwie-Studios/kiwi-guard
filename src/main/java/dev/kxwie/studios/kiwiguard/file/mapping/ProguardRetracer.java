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
    private static final Pattern LINE_PREFIX_PATTERN = Pattern.compile("^(\\d+):(\\d+):(.*)$");
    private static final Pattern ORIG_RANGE_SUFFIX = Pattern.compile("^(.*\\))(?::(\\d+)(?::(\\d+))?)$");

    private record MethodEntry(String origName, int obfStart, int obfEnd, int origStart, int origEnd) {
        boolean matchesLine(int line) {
            return line > 0 && obfStart > 0 && obfEnd >= obfStart && line >= obfStart && line <= obfEnd;
        }

        int remapLine(int obfLine) {
            if (origStart <= 0 || obfStart <= 0) {
                return obfLine;
            }
            int mapped = origStart + (obfLine - obfStart);
            if (origEnd >= origStart && mapped > origEnd) {
                return origEnd;
            }
            return mapped;
        }
    }

    private final Map<String, String> obfToOrigClass = new HashMap<>();
    private final Map<String, Map<String, List<MethodEntry>>> obfToOrigMethods = new HashMap<>();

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

                int obfStart = -1;
                int obfEnd = -1;
                var lpMatch = LINE_PREFIX_PATTERN.matcher(lhs);
                if (lpMatch.matches()) {
                    obfStart = Integer.parseInt(lpMatch.group(1));
                    obfEnd = Integer.parseInt(lpMatch.group(2));
                    lhs = lpMatch.group(3).trim();
                }

                int origStart = obfStart;
                int origEnd = obfEnd;
                var suffixMatch = ORIG_RANGE_SUFFIX.matcher(lhs);
                if (suffixMatch.matches()) {
                    lhs = suffixMatch.group(1);
                    origStart = Integer.parseInt(suffixMatch.group(2));
                    origEnd = suffixMatch.group(3) != null ? Integer.parseInt(suffixMatch.group(3)) : origStart;
                }

                int lparen = lhs.indexOf('(');
                if (lparen > 0) {
                    int spaceBeforeName = lhs.lastIndexOf(' ', lparen);
                    if (spaceBeforeName > 0) {
                        var origMethod = lhs.substring(spaceBeforeName + 1, lparen).trim();
                        retracer.obfToOrigMethods
                                .computeIfAbsent(currentObfClass, k -> new HashMap<>())
                                .computeIfAbsent(obfMember, k -> new ArrayList<>())
                                .add(new MethodEntry(origMethod, obfStart, obfEnd, origStart, origEnd));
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

    private static int parseFrameLine(String source) {
        int colon = source.lastIndexOf(':');
        if (colon < 0 || colon + 1 >= source.length()) {
            return -1;
        }
        try {
            return Integer.parseInt(source.substring(colon + 1).trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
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

            int frameLine = parseFrameLine(source);
            var entries = obfToOrigMethods.getOrDefault(obfClass, Map.of()).get(obfMethod);
            Set<String> matchedNames = new LinkedHashSet<>();
            int remappedLine = frameLine;

            if (entries != null && !entries.isEmpty()) {
                if (frameLine > 0) {
                    List<MethodEntry> lineHits = new ArrayList<>();
                    for (var entry : entries) {
                        if (entry.matchesLine(frameLine)) {
                            lineHits.add(entry);
                        }
                    }
                    if (!lineHits.isEmpty()) {
                        for (var hit : lineHits) {
                            matchedNames.add(hit.origName());
                        }
                        if (lineHits.size() == 1) {
                            remappedLine = lineHits.get(0).remapLine(frameLine);
                        }
                    }
                }
                if (matchedNames.isEmpty()) {
                    for (var entry : entries) {
                        matchedNames.add(entry.origName());
                    }
                }
            }
            var origMethod = matchedNames.isEmpty() ? obfMethod : String.join("|", matchedNames);

            var simpleOrig = origClass.contains(".")
                    ? origClass.substring(origClass.lastIndexOf('.') + 1)
                    : origClass;
            int dollar = simpleOrig.indexOf('$');
            if (dollar > 0)
                simpleOrig = simpleOrig.substring(0, dollar);
            var newSource = "Native Method".equals(source) || "Unknown Source".equals(source)
                    ? source
                    : (remappedLine > 0
                        ? simpleOrig + ".java:" + remappedLine
                        : (source.contains(":")
                            ? simpleOrig + ".java" + source.substring(source.indexOf(':'))
                            : simpleOrig + ".java"));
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
