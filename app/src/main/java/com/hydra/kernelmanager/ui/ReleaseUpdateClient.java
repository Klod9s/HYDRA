// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

// Adapted from Klod9s/ION and Klod9s/ONYX.

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;

/** Public release metadata only. No account token, device metrics or installed version sent. */
final class ReleaseUpdateClient {
    private static final String ENDPOINT =
            "https://api.github.com/repos/Klod9s/HYDRA/releases?per_page=30";
    private static final String RELEASE_BASE = "https://github.com/Klod9s/HYDRA/releases/tag/";
    private static final int MAX_BYTES = 1024 * 1024;

    static final class Release {
        final String tag, notes;
        Release(String tag, String notes) { this.tag = tag; this.notes = notes; }
        String url() { return RELEASE_BASE + tag; }
    }

    private volatile HttpsURLConnection active;
    private volatile boolean cancelled;

    void cancel() {
        cancelled = true;
        HttpsURLConnection connection = active;
        if (connection != null) new Thread(connection::disconnect, "HydraReleaseClose").start();
    }

    Release fetch(String installed) throws Exception {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(ENDPOINT).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "HYDRA-Release-Check");
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        try {
            active = connection;
            if (cancelled) throw new IOException("Cancelled");
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("GitHub HTTP " + status);
            try (InputStream stream = connection.getInputStream();
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = stream.read(buffer)) != -1) {
                    if (cancelled) throw new IOException("Cancelled");
                    if (bytes.size() + n > MAX_BYTES) throw new IOException("Release response too large");
                    bytes.write(buffer, 0, n);
                }
                return select(new JSONArray(new String(bytes.toByteArray(), StandardCharsets.UTF_8)), installed);
            }
        } finally {
            active = null;
            connection.disconnect();
        }
    }

    static Release select(JSONArray releases, String installed) {
        Release best = null;
        ReleaseVersion bestVersion = null;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject item = releases.optJSONObject(i);
            if (item == null || item.optBoolean("draft")) continue;
            String tag = item.optString("tag_name");
            if (!ReleaseVersion.eligible(tag, item.optBoolean("prerelease"), installed)) continue;
            JSONArray assets = item.optJSONArray("assets");
            boolean apk = false;
            if (assets != null) {
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject asset = assets.optJSONObject(j);
                    if (asset != null && asset.optString("name").toLowerCase(Locale.ROOT).endsWith(".apk")
                            && "uploaded".equals(asset.optString("state"))) {
                        apk = true; break;
                    }
                }
            }
            if (!apk) continue;
            ReleaseVersion version = ReleaseVersion.parse(tag);
            if (bestVersion == null || version.compareTo(bestVersion) > 0) {
                bestVersion = version;
                best = new Release(tag, excerpt(item.isNull("body") ? "" : item.optString("body")));
            }
        }
        return best;
    }

    static String excerpt(String body) {
        StringBuilder out = new StringBuilder();
        int lines = 0;
        boolean more = false;
        for (String raw : body.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.matches("[-*_]{3,}")) continue;
            line = line.replaceFirst("^#{1,6}\\s+", "")
                    .replaceFirst("^[-*+]\\s+", "• ")
                    .replace("**", "").replace("__", "").replace(String.valueOf((char) 96), "");
            if (lines >= 8 || out.length() + line.length() > 1000) { more = true; break; }
            if (out.length() > 0) out.append('\n');
            out.append(line);
            lines++;
        }
        if (out.length() == 0) out.append("See GitHub for release details.");
        if (more) out.append("\n… View release for the full changelog.");
        return out.toString();
    }
}
