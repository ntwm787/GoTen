package org.goten.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

final class AppUpdates {
    static final String RELEASES = "https://github.com/ntwm787/GoTen/releases";

    static String newerVersion(String installed) throws Exception {
        URL endpoint = new URL("https://api.github.com/repos/ntwm787/GoTen/releases?per_page=30");
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(7000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int status = connection.getResponseCode();
            if (status == 404) throw new java.io.FileNotFoundException();
            if (status != 200) throw new java.io.IOException("GitHub HTTP " + status);
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 1024 * 1024) throw new java.io.IOException("Release list too large");
                    bytes.write(buffer, 0, count);
                }
                return newerVersion(installed, new JSONArray(new String(bytes.toByteArray(), StandardCharsets.UTF_8)));
            }
        } finally {
            connection.disconnect();
        }
    }

    static String newerVersion(String installed, JSONArray releases) throws Exception {
        String newest = installed;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.getJSONObject(i);
            String tag = release.optString("tag_name").replaceFirst("^[vV]", "");
            if (!release.optBoolean("draft") && tag.matches("[0-9]{1,9}\\.[0-9]{1,9}(?:\\.[0-9]{1,9})?")
                    && compareVersions(tag, newest) > 0) {
                newest = tag;
            }
        }
        return newest.equals(installed) ? null : newest;
    }

    private static int compareVersions(String first, String second) {
        String[] left = first.split("\\.");
        String[] right = second.split("\\.");
        for (int i = 0; i < 3; i++) {
            int leftPart = i < left.length ? Integer.parseInt(left[i]) : 0;
            int rightPart = i < right.length ? Integer.parseInt(right[i]) : 0;
            int difference = Integer.compare(leftPart, rightPart);
            if (difference != 0) return difference;
        }
        return 0;
    }
}
