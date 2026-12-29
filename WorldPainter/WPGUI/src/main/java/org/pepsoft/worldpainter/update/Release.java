package org.pepsoft.worldpainter.update;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * A release of this version of WorldPainter on GitHub.
 */
final class Release {
    private Release(String version, String notes, String page, String downloadUrl, long size, String sha256) {
        this.version = version;
        this.notes = notes;
        this.page = page;
        this.downloadUrl = downloadUrl;
        this.size = size;
        this.sha256 = sha256;
    }

    /** Whether the release has a package for Windows of which it can be checked that it was downloaded correctly. */
    boolean isInstallable() {
        return (downloadUrl != null) && (sha256 != null) && (size > 0);
    }

    /**
     * Get the latest release, or {@code null} if there are none.
     */
    static Release getLatest() throws IOException {
        final HttpURLConnection connection = connect(latestReleaseUrl);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        try (InputStream in = connection.getInputStream()) {
            return parse(new ObjectMapper().readTree(in));
        } catch (FileNotFoundException e) {
            // This is what GitHub answers if nothing has been released yet
            return null;
        } finally {
            connection.disconnect();
        }
    }

    static Release parse(JsonNode json) throws IOException {
        final String tag = json.path("tag_name").asText("");
        final String version = tag.startsWith("v") ? tag.substring(1) : tag;
        if (! version.matches("\\d{1,6}(\\.\\d{1,6}){0,3}")) {
            throw new IOException("The latest release has an unknown kind of version number: \"" + tag + "\"");
        }
        String url = null, sha256 = null;
        long size = 0;
        for (JsonNode asset: json.path("assets")) {
            if (PACKAGE_NAME.equals(asset.path("name").asText())) {
                final String assetUrl = asset.path("browser_download_url").asText(""), digest = asset.path("digest").asText("");
                url = assetUrl.startsWith(downloadPrefix) ? assetUrl : null;
                sha256 = digest.matches("sha256:[0-9a-f]{64}") ? digest.substring(7) : null;
                size = asset.path("size").asLong();
            }
        }
        return new Release(version, json.path("body").asText("").replace("\r", "").trim(), RELEASES_PAGE + "/tag/" + tag, url, size, sha256);
    }

    static HttpURLConnection connect(String url) throws IOException {
        final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("User-Agent", "evil-WorldPainter");
        return connection;
    }

    static boolean isNewer(String version, String thanVersion) {
        final String[] parts = version.split("\\."), thanParts = thanVersion.split("\\.");
        for (int i = 0; i < Math.max(parts.length, thanParts.length); i++) {
            final int part = (i < parts.length) ? Integer.parseInt(parts[i]) : 0, thanPart = (i < thanParts.length) ? Integer.parseInt(thanParts[i]) : 0;
            if (part != thanPart) {
                return part > thanPart;
            }
        }
        return false;
    }

    final String version, notes, page, downloadUrl, sha256;
    final long size;

    static final String RELEASES_PAGE = "https://github.com/Corrstud0/evil-WorldPainter/releases";
    static final String PACKAGE_NAME = "WorldPainter-Windows.zip";

    // Not final so that they can be changed by tests
    static String latestReleaseUrl = "https://api.github.com/repos/Corrstud0/evil-WorldPainter/releases/latest";
    static String downloadPrefix = RELEASES_PAGE + "/download/";
}
