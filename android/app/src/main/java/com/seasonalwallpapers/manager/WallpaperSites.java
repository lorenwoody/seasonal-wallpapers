package com.seasonalwallpapers.manager;

import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class WallpaperSites {
    static final String DESKTOP_HUT = "DesktopHut";
    static final String MOTION_BGS = "MotionBGS";
    static final String RESULT_SITE = "_wallpaper_site";
    private static final String DESKTOP_ORIGIN = "https://www.desktophut.com";
    private static final String MOTION_ORIGIN = "https://motionbgs.com";
    private static final Pattern ANCHOR = Pattern.compile("<a\\b([^>]*)>(.*?)</a\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "([\\w:-]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s<>]+)))?");
    private static final Pattern MOTION_TITLE = Pattern.compile(
            "<span\\b[^>]*class=(?:\"ttl\"|'ttl'|ttl(?=\\s|>))[^>]*>(.*?)</span>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern VIDEO_TAG = Pattern.compile(
            "<source\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE = Pattern.compile("(\\d{3,4})\\s*[x×]\\s*(\\d{3,4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern MOTION_PREVIEW = Pattern.compile(
            "(/media/(\\d+)/[^/]+?)\\.\\d{3,4}x\\d{3,4}\\.mp4", Pattern.CASE_INSENSITIVE);
    private static final Pattern MOTION_DOWNLOAD = Pattern.compile("/dl/[a-z0-9-]+/(\\d+)/?");
    private static final Pattern HEADING = Pattern.compile(
            "<h1\\b[^>]*>(.*?)</h1\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]*>");

    private WallpaperSites() {}

    static WallpaperApi.SearchPage search(String site, String theme, String cursor) throws IOException {
        boolean desktop = site.equals(DESKTOP_HUT);
        String origin = desktop ? DESKTOP_ORIGIN : MOTION_ORIGIN;
        String initial = origin + (desktop ? "/search/" : "/search?q=") + android.net.Uri.encode(theme);
        String address = cursor.isEmpty() ? initial : cursor;
        URI url = trusted(origin, address, false);
        if (url == null || !isSearchPage(desktop, url)) throw new IOException("This search page is unavailable.");
        return parseSearch(site, url, fetch(url));
    }

    static WallpaperApi.SearchPage parseSearch(String site, URI page, String html) {
        boolean desktop = site.equals(DESKTOP_HUT);
        List<JSONObject> results = new ArrayList<>();
        Matcher heading = HEADING.matcher(html);
        if (heading.find()) {
            String title = plain(heading.group(1)).toLowerCase(Locale.ROOT);
            if (title.startsWith("no matches for") || title.startsWith("no results found")) {
                return new WallpaperApi.SearchPage(results, false, "");
            }
        }
        Set<String> seen = new HashSet<>();
        String next = "";
        Matcher anchors = ANCHOR.matcher(html);
        while (anchors.find()) {
            String attrs = anchors.group(1);
            URI link = trusted(page.toString(), attribute(attrs, "href"), false);
            if (link == null || !sameHost(page, link)) continue;
            String inner = anchors.group(2);
            if (isSearchPage(desktop, link)) {
                if (attribute(attrs, "rel").equalsIgnoreCase("next") || plain(inner).equalsIgnoreCase("next")) {
                    next = link.toString();
                }
                continue;
            }

            if (!link.getPath().matches("/[a-zA-Z0-9-]+/?")) continue;
            String title;
            if (desktop) {
                if (!containsClass(attribute(attrs, "class"), "wallpaper-card")) continue;
                title = attribute(attrs, "aria-label").replaceFirst("(?i)\\s+—\\s+animated wallpaper$", "");
                if (title.isEmpty()) title = attribute(attrs, "title");
            } else {
                Matcher label = MOTION_TITLE.matcher(inner);
                if (!label.find()) continue;
                title = plain(label.group(1));
            }
            if (!title.isEmpty() && seen.add(link.toString())) {
                results.add(SharedSchedule.json("title", title, "location", site,
                        "source", link.toString(), RESULT_SITE, site));
            }
        }
        return new WallpaperApi.SearchPage(results, !next.isEmpty(), next);
    }

    static JSONObject resolve(JSONObject result) throws IOException {
        String site = result.optString(RESULT_SITE);
        URI page = trusted(site.equals(DESKTOP_HUT) ? DESKTOP_ORIGIN : MOTION_ORIGIN,
                result.optString("source"), false);
        if (page == null || !page.getPath().matches("/[a-zA-Z0-9-]+/?")
                || !(site.equals(DESKTOP_HUT) && sameHost(URI.create(DESKTOP_ORIGIN), page)
                || site.equals(MOTION_BGS) && sameHost(URI.create(MOTION_ORIGIN), page))) {
            throw new IOException("The wallpaper page link is invalid.");
        }
        List<Video> videos = candidates(site, page, fetch(page));
        videos.sort(Comparator.comparingLong(Video::pixels).reversed());
        Set<URI> checked = new HashSet<>();
        for (Video video : videos) {
            if (!checked.add(video.url) || !availableMp4(video.url)) continue;
            JSONObject item = SharedSchedule.json("title", SharedSchedule.itemTitle(result), "location", site,
                    "source", page.toString(), "url_1080p", video.url.toString());
            if (video.width > 0 && video.height > 0) {
                SharedSchedule.put(item, "width", video.width);
                SharedSchedule.put(item, "height", video.height);
            }
            if (video.width >= 3840 && video.height >= 2160) {
                SharedSchedule.put(item, "url_4k", video.url.toString());
            }
            return item;
        }
        throw new IOException("No direct MP4 download is available for this wallpaper.");
    }

    static List<Video> candidates(String site, URI page, String html) {
        boolean desktop = site.equals(DESKTOP_HUT);
        Matcher asset = desktop ? null : motionAsset(page, html);
        List<Video> videos = new ArrayList<>();
        Matcher anchors = ANCHOR.matcher(html);
        while (anchors.find()) {
            String attrs = anchors.group(1);
            String label = plain(anchors.group(2));
            URI link = trusted(page.toString(), attribute(attrs, "href"), true);
            if (link == null) continue;
            int[] size = dimensions(label);
            if (desktop) {
                String path = link.getPath().toLowerCase(Locale.ROOT);
                if (!desktopHost(link) || !path.startsWith("/files/") || !path.endsWith(".mp4")) continue;
                if (!hasAttribute(attrs, "download") && !attribute(attrs, "id").equals("primaryDownloadBtn")) continue;
                if (size[0] == 0) size = dimensions(path);
            } else {
                if (asset == null || !sameHost(page, link)) continue;
                Matcher download = MOTION_DOWNLOAD.matcher(link.getPath());
                if (!download.matches() || !download.group(1).equals(asset.group(2))
                        || size[0] == 0 || !label.toLowerCase(Locale.ROOT).contains("mp4")) continue;
                link = page.resolve(asset.group(1) + "." + size[0] + "x" + size[1] + ".mp4");
            }
            videos.add(new Video(link, size[0], size[1]));
        }
        return videos;
    }

    private static Matcher motionAsset(URI page, String html) {
        Matcher sources = VIDEO_TAG.matcher(html);
        while (sources.find()) {
            URI video = trusted(page.toString(), attribute(sources.group(1), "src"), true);
            if (video == null || !sameHost(page, video)) continue;
            Matcher asset = MOTION_PREVIEW.matcher(video.getRawPath());
            if (asset.matches()) return asset;
        }
        return null;
    }

    private static boolean availableMp4(URI url) {
        for (int redirect = 0; redirect <= 3; redirect++) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) url.toURL().openConnection();
                connection.setRequestMethod("HEAD");
                connection.setConnectTimeout(7_000);
                connection.setReadTimeout(7_000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", WallpaperApi.USER_AGENT);
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    url = trusted(url.toString(), connection.getHeaderField("Location"), true);
                    if (url == null || !url.getPath().toLowerCase(Locale.ROOT).endsWith(".mp4")) return false;
                    continue;
                }
                String type = connection.getContentType();
                return status >= 200 && status < 300 && connection.getContentLengthLong() != 0
                        && type != null && type.toLowerCase(Locale.ROOT).startsWith("video/mp4");
            } catch (IOException error) {
                return false;
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        return false;
    }

    private static String fetch(URI url) throws IOException {
        return new String(WallpaperApi.request(url.toString(), "", null, 2 * 1024 * 1024),
                StandardCharsets.UTF_8);
    }

    private static URI trusted(String base, String address, boolean media) {
        if (address == null || address.isEmpty()) return null;
        try {
            URI url = URI.create(base).resolve(address);
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null
                    || url.getUserInfo() != null || url.getPort() != -1) return null;
            if (url.getHost().equalsIgnoreCase("motionbgs.com")
                    || url.getHost().equalsIgnoreCase("www.desktophut.com")
                    || media && desktopHost(url)) return url;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        return null;
    }

    private static boolean desktopHost(URI url) {
        return url.getHost().equalsIgnoreCase("www.desktophut.com")
                || url.getHost().equalsIgnoreCase("media.desktophut.com")
                || url.getHost().equalsIgnoreCase("desktophut.com");
    }

    private static boolean sameHost(URI first, URI second) {
        return first.getHost().equalsIgnoreCase(second.getHost());
    }

    private static boolean isSearchPage(boolean desktop, URI url) {
        String path = url.getPath();
        return path.equals("/search") || path.startsWith(desktop ? "/search/" : "/tag:");
    }

    private static boolean containsClass(String classes, String name) {
        for (String element : classes.split("\\s+")) {
            if (element.equals(name)) return true;
        }
        return false;
    }

    private static boolean hasAttribute(String attrs, String name) {
        Matcher matcher = ATTRIBUTE.matcher(attrs);
        while (matcher.find()) {
            if (matcher.group(1).equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private static String attribute(String attrs, String name) {
        Matcher matcher = ATTRIBUTE.matcher(attrs);
        while (matcher.find()) {
            if (!matcher.group(1).equalsIgnoreCase(name)) continue;
            for (int group = 2; group <= 4; group++) {
                if (matcher.group(group) != null) return decode(matcher.group(group)).trim();
            }
            return "";
        }
        return "";
    }

    private static String plain(String markup) {
        return decode(TAG.matcher(markup).replaceAll(" ")).replaceAll("\\s+", " ").trim();
    }

    private static String decode(String value) {
        return value.replace("&quot;", "\"").replace("&#39;", "'").replace("&#039;", "'")
                .replace("&apos;", "'").replace("&nbsp;", " ").replace("&times;", "×")
                .replace("&mdash;", "—").replace("&amp;", "&");
    }

    private static int[] dimensions(String value) {
        Matcher matcher = SIZE.matcher(value);
        if (!matcher.find()) return new int[] {0, 0};
        return new int[] {Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))};
    }

    static final class Video {
        final URI url;
        final int width;
        final int height;

        Video(URI url, int width, int height) {
            this.url = url;
            this.width = width;
            this.height = height;
        }

        long pixels() {
            return (long) width * height;
        }
    }
}
