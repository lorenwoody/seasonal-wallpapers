package com.seasonalwallpapers.manager;

import android.text.Html;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class WallpaperApi {
    static final String REPOSITORY = "https://api.github.com/repos/lorenwoody/seasonal-wallpapers";
    private static final String CONFIG_PATH = "wallpaper-manager.json";
    static final String USER_AGENT = "SeasonalWallpapersAndroid/1.1 (github.com/lorenwoody/seasonal-wallpapers)";
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;

    static final class HttpError extends IOException {
        final int status;
        HttpError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static String query(String value) {
        return android.net.Uri.encode(value);
    }

    private static String segment(String value) {
        return query(value).replace("+", "%20");
    }

    static byte[] request(String address, String token, String body, int maxBytes) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(address).toURL().openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(12_000);
        connection.setInstanceFollowRedirects(token.isEmpty());
        connection.setRequestProperty("User-Agent", USER_AGENT);
        if (address.startsWith(REPOSITORY + "/")) {
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        }
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("PUT");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (var output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new HttpError(status, "Server returned HTTP " + status + ".");
            }
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1; ) {
                    if (output.size() + count > maxBytes) throw new IOException("The response is too large.");
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String text(String url, String token) throws IOException {
        return new String(request(url, token, null, MAX_RESPONSE), StandardCharsets.UTF_8);
    }

    private static JSONObject file(String path, String ref, String token) throws Exception {
        try {
            return new JSONObject(text(REPOSITORY + "/contents/" + path + "?ref=" + query(ref), token));
        } catch (HttpError error) {
            if (error.status == 404 && path.equals(CONFIG_PATH)) {
                throw new IOException("The schedule file is missing on this branch. Merge the Android app change or choose its preview branch.");
            }
            throw error;
        }
    }

    private static String content(JSONObject file) throws Exception {
        if (!file.getString("encoding").equals("base64")) throw new IOException("Unexpected repository file format.");
        return new String(Base64.decode(file.getString("content"), Base64.DEFAULT), StandardCharsets.UTF_8);
    }

    static SharedSchedule load(String ref, String token) throws Exception {
        String history = REPOSITORY + "/commits?sha=" + query(ref) + "&per_page=1";
        JSONArray commits = new JSONArray(text(history, token));
        if (commits.length() == 0) throw new IOException("This GitHub branch has no commits.");
        String revision = commits.getJSONObject(0).getString("sha");
        JSONObject configFile = file(CONFIG_PATH, revision, token);
        JSONObject configuration = new JSONObject(content(configFile));
        JSONObject palette = configuration.getJSONObject("collections");
        JSONObject legacy = new JSONObject();
        for (var iterator = palette.keys(); iterator.hasNext(); ) {
            String id = iterator.next();
            if (palette.getJSONObject(id).has("items")) continue;
            if (!id.matches("fall|halloween|christmas|winter|spring|summer")) {
                throw new IOException("Missing playlist for a collection.");
            }
            legacy.put(id, new JSONArray(content(file("playlists/" + id + ".json", revision, token))));
        }
        SharedSchedule schedule = new SharedSchedule(configuration, legacy, configFile.getString("sha"));
        schedule.activeCollection(java.time.LocalDate.now());
        return schedule;
    }

    static String save(SharedSchedule schedule, String branch, String token) throws Exception {
        byte[] bytes = (schedule.data.toString(2) + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 900_000) throw new IOException("The combined collections file is too large to save.");
        String payload = Base64.encodeToString(bytes, Base64.NO_WRAP);
        JSONObject update = SharedSchedule.json("message", "Update wallpaper collections and calendar",
                "content", payload, "sha", schedule.sha, "branch", branch);
        try {
            byte[] response = request(REPOSITORY + "/contents/" + CONFIG_PATH, token, update.toString(), MAX_RESPONSE);
            return new JSONObject(new String(response, StandardCharsets.UTF_8))
                    .getJSONObject("content").getString("sha");
        } catch (HttpError error) {
            if (error.status == 409 || error.status == 422) {
                throw new IOException("GitHub rejected the update. Keep your draft and check for a newer schedule or branch restrictions.");
            }
            if (error.status == 401 || error.status == 403 || error.status == 404) {
                throw new IOException("GitHub denied the save. Check that your token has repository Contents read and write access.");
            }
            throw error;
        }
    }

    static JSONArray importPlaylist(String address) throws Exception {
        URI url = URI.create(address);
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null) {
            throw new IOException("Use a public HTTPS raw playlist URL.");
        }
        JSONArray imported = new JSONArray(text(address, ""));
        if (imported.length() == 0) throw new IOException("This playlist is empty.");
        for (int i = 0; i < imported.length(); i++) {
            JSONObject item = imported.getJSONObject(i);
            boolean hasMedia = false;
            for (String key : new String[]{"url_img", "url_1080p", "url_4k", "url_1080p_hdr", "url_4k_hdr"}) {
                String value = item.optString(key);
                if (value.trim().isEmpty()) continue;
                URI media = URI.create(value);
                if (!"https".equalsIgnoreCase(media.getScheme()) || media.getHost() == null
                        || media.getUserInfo() != null || (!key.equals("url_img")
                        && !media.getPath().toLowerCase(Locale.ROOT).endsWith(".mp4"))) {
                    throw new IOException("Item " + (i + 1) + " needs public HTTPS media URLs and direct MP4 video links.");
                }
                hasMedia = true;
            }
            if (!hasMedia) throw new IOException("Item " + (i + 1) + " has no Overflight media URL.");
        }
        return imported;
    }

    static final class SearchPage {
        final List<JSONObject> items;
        final boolean more;
        final String cursor;
        SearchPage(List<JSONObject> items, boolean more, String cursor) {
            this.items = items;
            this.more = more;
            this.cursor = cursor;
        }
    }

    static SearchPage commons(String theme, boolean animated, String cursor) throws Exception {
        String mediaFilter = animated ? "filetype:video " : "filetype:bitmap ";
        String url = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2"
                + "&generator=search&gsrnamespace=6&gsrlimit=20&gsrsearch=" + query(mediaFilter + theme)
                + (animated ? "&prop=videoinfo&viprop=url|extmetadata" : "&prop=imageinfo&iiprop=url|extmetadata&iiurlwidth=640");
        url = url.replace("|", "%7C") + (cursor.isEmpty() ? "" : "&gsroffset=" + segment(cursor));
        JSONObject response = new JSONObject(text(url, ""));
        if (response.has("error")) throw new IOException("Wikimedia could not complete the search.");
        List<JSONObject> results = new ArrayList<>();
        JSONObject queryResult = response.optJSONObject("query");
        JSONArray pages = queryResult == null ? null : queryResult.optJSONArray("pages");
        if (pages != null) {
            List<JSONObject> ranked = new ArrayList<>();
            for (int i = 0; i < pages.length(); i++) ranked.add(pages.getJSONObject(i));
            ranked.sort(Comparator.comparingInt(page -> page.optInt("index", Integer.MAX_VALUE)));
            for (JSONObject page : ranked) {
                JSONArray information = page.optJSONArray(animated ? "videoinfo" : "imageinfo");
                if (information == null || information.length() == 0) continue;
                JSONObject info = information.getJSONObject(0);
                String media = info.optString("url");
                try {
                    if (!SharedSchedule.mediaKey(media).equals(animated ? "url_1080p" : "url_img")) continue;
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                JSONObject metadata = info.optJSONObject("extmetadata");
                String title = page.getString("title").replaceFirst("^File:", "").replaceFirst("\\.[^.]+$", "");
                results.add(SharedSchedule.json("title", title, "location", "Wikimedia Commons",
                        animated ? "url_1080p" : "url_img", media, "author", metadata(metadata, "Artist"),
                        "license", metadata(metadata, "LicenseShortName"), "license_url", metadata(metadata, "LicenseUrl"),
                        "source", info.optString("descriptionurl")));
            }
        }
        JSONObject continuation = response.optJSONObject("continue");
        String next = continuation == null ? "" : continuation.optString("gsroffset", "");
        return new SearchPage(results, !next.isEmpty(), next);
    }

    private static String metadata(JSONObject metadata, String key) {
        JSONObject field = metadata == null ? null : metadata.optJSONObject(key);
        return field == null ? "" : Html.fromHtml(field.optString("value"), Html.FROM_HTML_MODE_LEGACY).toString().trim();
    }

    static SearchPage archive(String theme, String cursor) throws Exception {
        int page = cursor.isEmpty() ? 1 : Integer.parseInt(cursor);
        int rows = 12;
        String words = theme.replaceAll("[^\\p{L}\\p{N} '-]", " ").trim();
        if (words.isEmpty()) throw new IOException("Enter a theme with letters or numbers.");
        String search = "collection:stock_footage AND mediatype:movies AND licenseurl:* AND (" + words + ")";
        String url = "https://archive.org/advancedsearch.php?output=json&rows=" + rows + "&page=" + page
                + "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=licenseurl&q=" + query(search);
        JSONObject response = new JSONObject(text(url, "")).optJSONObject("response");
        if (response == null) throw new IOException("Internet Archive could not complete the search.");
        JSONArray documents = response.getJSONArray("docs");
        List<JSONObject> results = new ArrayList<>();
        boolean hadFailures = false;
        for (int i = 0; i < documents.length(); i++) {
            JSONObject document = documents.getJSONObject(i);
            String license = document.optString("licenseurl").replaceFirst("^http:", "https:");
            if (!license.matches("https://creativecommons\\.org/(publicdomain|licenses)/[^?#\\s]+")) continue;
            String id = segment(document.getString("identifier"));
            try {
                JSONObject detail = new JSONObject(text("https://archive.org/metadata/" + id, ""));
                JSONArray files = detail.getJSONArray("files");
                JSONObject item = detail.getJSONObject("metadata");
                String selected = mp4(files);
                if (selected.isEmpty()) continue;
                results.add(SharedSchedule.json("title", document.optString("title"), "location", "Internet Archive",
                        "author", item.optString("creator"), "license_url", license,
                        "source", "https://archive.org/details/" + id,
                        "url_1080p", "https://archive.org/download/" + id + "/" + segment(selected)));
            } catch (IOException | org.json.JSONException error) {
                hadFailures = true;
            }
        }
        if (hadFailures && results.isEmpty()) {
            throw new IOException("Internet Archive could not retrieve these video links. Try again.");
        }
        return new SearchPage(results, (long) page * rows < response.optLong("numFound"), Integer.toString(page + 1));
    }

    private static String mp4(JSONArray files) throws Exception {
        String compatible = "";
        for (int i = 0; i < files.length(); i++) {
            JSONObject file = files.getJSONObject(i);
            String name = file.optString("name");
            if (!name.toLowerCase(Locale.ROOT).endsWith(".mp4") || name.contains("/")) continue;
            if (Boolean.parseBoolean(file.optString("private"))) continue;
            String format = file.optString("format").toLowerCase(Locale.ROOT);
            if (format.contains("h.264") && !format.contains("512kb")) return name;
            if (compatible.isEmpty()) compatible = name;
        }
        return compatible;
    }
}
