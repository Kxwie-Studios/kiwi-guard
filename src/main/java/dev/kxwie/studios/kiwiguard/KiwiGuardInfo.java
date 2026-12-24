package dev.kxwie.studios.kiwiguard;

public class KiwiGuardInfo {
    private static final int major = 2, minor = 3, patch = 0;

    public static String build() {
        return String.format("v%s.%s.%s", major, minor, patch);
    }

    public static String type() {
        return "Kiwi Guard";
    }

    public static String versionText() {
        return String.format("%s %s", type(), build());
    }
}
