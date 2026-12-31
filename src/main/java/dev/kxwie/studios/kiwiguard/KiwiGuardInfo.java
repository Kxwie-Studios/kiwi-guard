package dev.kxwie.studios.kiwiguard;

import java.io.InputStream;
import java.util.Properties;

public class KiwiGuardInfo {
    private static final String FALLBACK_VERSION = "3.2.0";
    private static final String VERSION = resolveVersion();

    private static String resolveVersion() {
        Package pkg = KiwiGuardInfo.class.getPackage();
        if (pkg != null) {
            String impl = pkg.getImplementationVersion();
            if (impl != null && !impl.isBlank() && !impl.contains("${")) {
                return impl.trim();
            }
        }
        try (InputStream is = KiwiGuardInfo.class.getResourceAsStream("/kiwiguard-version.properties")) {
            if (is != null) {
                Properties props = new Properties();
                props.load(is);
                String prop = props.getProperty("version");
                if (prop != null && !prop.isBlank() && !prop.contains("${")) {
                    return prop.trim();
                }
            }
        } catch (Exception ignored) {
        }
        return FALLBACK_VERSION;
    }

    public static String rawVersion() {
        return VERSION;
    }

    public static String build() {
        return VERSION.startsWith("v") ? VERSION : "v" + VERSION;
    }

    public static String type() {
        return "Kiwi Guard";
    }

    public static String versionText() {
        return String.format("%s %s", type(), build());
    }
}
