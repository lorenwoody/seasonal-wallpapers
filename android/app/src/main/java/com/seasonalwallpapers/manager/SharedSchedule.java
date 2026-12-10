package com.seasonalwallpapers.manager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.temporal.TemporalAdjusters;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class SharedSchedule {
    static final String[] VIDEO_FIELDS = {"url_1080p", "url_4k", "url_1080p_hdr", "url_4k_hdr"};
    static final String THANKSGIVING = "thanksgiving";
    static final String AFTER_THANKSGIVING = "after-thanksgiving";

    final JSONObject data;
    final JSONObject legacy;
    final String sha;

    SharedSchedule(JSONObject data, JSONObject legacy, String sha) throws JSONException {
        if (data.getInt("version") != 1) {
            throw new JSONException("This schedule version is not supported.");
        }
        data.getJSONObject("collections");
        data.getJSONArray("rules");
        this.data = data;
        this.legacy = legacy;
        this.sha = sha;
    }

    static JSONObject json(Object... pairs) {
        JSONObject object = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) {
            put(object, (String) pairs[i], pairs[i + 1]);
        }
        return object;
    }

    static void put(JSONObject object, String key, Object value) {
        try {
            object.put(key, value);
        } catch (JSONException error) {
            throw new IllegalArgumentException(error);
        }
    }

    JSONObject collections() { return data.optJSONObject("collections"); }
    JSONArray rules() { return data.optJSONArray("rules"); }
    String fallback() { return data.optString("fallback"); }

    List<String> collectionIds() {
        List<String> ids = new ArrayList<>();
        collections().keys().forEachRemaining(ids::add);
        return ids;
    }

    String name(String id) {
        JSONObject collection = collections().optJSONObject(id);
        return collection == null ? id : collection.optString("name", id);
    }

    JSONArray items(String id) {
        JSONObject collection = collections().optJSONObject(id);
        if (collection == null) return new JSONArray();
        JSONArray items = collection.optJSONArray("items");
        if (items == null) items = legacy.optJSONArray(id);
        return items == null ? new JSONArray() : items;
    }

    void setItems(String id, JSONArray items) {
        put(collections().optJSONObject(id), "items", items);
    }

    boolean isScheduled(String id) {
        if (fallback().equals(id)) return true;
        for (int i = 0; i < rules().length(); i++) {
            if (rules().optJSONObject(i).optString("collection").equals(id)) return true;
        }
        return false;
    }

    String activeCollection(LocalDate date) {
        int year = date.getYear();
        for (int i = 0; i < rules().length(); i++) {
            JSONObject rule = rules().optJSONObject(i);
            LocalDate start = boundary(rule.optString("start"), year);
            LocalDate end = boundary(rule.optString("end"), year);
            boolean atOrAfter = !date.isBefore(start);
            boolean atOrBefore = !date.isAfter(end);
            if (start.isAfter(end) ? atOrAfter || atOrBefore : atOrAfter && atOrBefore) {
                return rule.optString("collection");
            }
        }
        return fallback();
    }

    static LocalDate boundary(String value, int year) {
        LocalDate thanksgiving = LocalDate.of(year, 11, 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY));
        if (value.equals(THANKSGIVING)) return thanksgiving;
        if (value.equals(AFTER_THANKSGIVING)) return thanksgiving.plusDays(1);
        return MonthDay.parse("--" + value).atYear(year);
    }

    static String dateLabel(String value) {
        if (value.equals(THANKSGIVING)) return "Thanksgiving";
        if (value.equals(AFTER_THANKSGIVING)) return "Friday after Thanksgiving";
        LocalDate date = boundary(value, 2000);
        return date.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.US)
                + " " + date.getDayOfMonth();
    }

    static String video(JSONObject item) {
        for (String key : VIDEO_FIELDS) {
            String value = item.optString(key, "");
            if (!value.trim().isEmpty()) return value;
        }
        return "";
    }

    static String mediaKey(String link) {
        URI url = URI.create(link);
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null
                || url.getPath() == null) {
            throw new IllegalArgumentException("Enter a direct public HTTPS media link.");
        }
        String path = url.getPath().toLowerCase(Locale.ROOT);
        if (path.endsWith(".mp4")) return "url_1080p";
        if (path.matches(".*\\.(jpe?g|png|webp)$")) return "url_img";
        throw new IllegalArgumentException("Use a direct MP4, JPG, PNG, or WebP link.");
    }

    static boolean placeholder(JSONObject item) {
        return item.optString("url_img").contains("example.invalid") || video(item).contains("example.invalid");
    }

    static String itemTitle(JSONObject item) {
        String name = item.optString("title").trim();
        return name.isEmpty() ? "Untitled wallpaper" : name;
    }
}
