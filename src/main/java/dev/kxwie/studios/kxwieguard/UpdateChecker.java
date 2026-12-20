package dev.kxwie.studios.kxwieguard;

import com.google.gson.JsonParser;
import dev.kxwie.studios.kxwieguard.log.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

public class UpdateChecker {
    private static final String RELEASES_API_URL =
            "https://api.github.com/repos/Kxwie-Studios/kxwieguard/releases/latest";
    private static final int TIMEOUT_MS = 3000;

    static String parseReleaseTag(String json) {
        var element = JsonParser.parseString(json);
        if (!element.isJsonObject())
            return null;
        var tag = element.getAsJsonObject().get("tag_name");
        return tag != null && !tag.isJsonNull() ? tag.getAsString() : null;
    }

    private static String getLatestReleaseTag() throws IOException {
        var connection = (HttpURLConnection) URI.create(RELEASES_API_URL).toURL().openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "KxwieGuard/" + KxwieGuardInfo.build());
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);

            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("GitHub API returned HTTP " + status);
            }

            try (var reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                var response = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    response.append(line);
                }
                var tag = parseReleaseTag(response.toString());
                if (tag == null || tag.isBlank()) {
                    throw new IOException("Missing tag_name in GitHub release response");
                }
                return tag;
            }
        } finally {
            connection.disconnect();
        }
    }

    public static void checkAndPrintUpdates() {
        try {
            var latest = getLatestReleaseTag();
            var current = KxwieGuardInfo.build();
            if (!latest.equals(current)) {
                Logger.warn("Running %s (Outdated). Please update to the latest version (%s)", KxwieGuardInfo.versionText(), latest);
                return;
            }

            Logger.info("Running %s (Up to date)", KxwieGuardInfo.versionText());
        } catch (Exception e) {
            Logger.warn("Could not check for KxwieGuard updates (%s), continuing anyway", e.getMessage());
        }
    }
}
