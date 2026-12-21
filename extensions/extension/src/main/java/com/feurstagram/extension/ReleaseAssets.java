package com.feurstagram.extension;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;

/**
 * The pure-Java half of the updater: reading GitHub's release JSON, comparing
 * versions and choosing which APK fits the installed app. Nothing here touches
 * Android, so it can be tested on a plain JVM.
 *
 * Hinsta ships two APKs per release: the normal one, which replaces Instagram
 * (package com.instagram.android), and the clone, which installs next to it
 * under its own package and whose asset name ends in "-clone.apk".
 */
final class ReleaseAssets {

    /**
     * Built at run time on purpose: the Clone patch rewrites every string constant
     * equal to Instagram's package name, which turned this one into the clone's own
     * package and made the clone look like the normal build to the updater.
     */
    static final String NORMAL_PACKAGE = String.join(".", "com", "instagram", "android");
    static final String DEV_PACKAGE = "com.instagram.android.feurstagram.dev";

    private ReleaseAssets() {}

    /** The clone is any Hinsta package other than the normal and the development one. */
    static boolean isClonePackage(String pkg) {
        return pkg != null && !NORMAL_PACKAGE.equals(pkg) && !DEV_PACKAGE.equals(pkg);
    }

    /**
     * The tag a "releases/latest" redirect points at, read from its Location
     * header ("…/releases/tag/v460-0-0-0-55-11" gives "v460-0-0-0-55-11"), or null.
     */
    static String tagFromLocation(String location) {
        if (location == null) return null;
        int at = location.lastIndexOf("/tag/");
        if (at < 0) return null;
        String tag = location.substring(at + 5);
        int end = tag.indexOf('?');
        if (end >= 0) tag = tag.substring(0, end);
        try {
            tag = URLDecoder.decode(tag, "UTF-8");
        } catch (Throwable ignored) {
        }
        return tag.isEmpty() ? null : tag;
    }

    /**
     * The download address of the APK for this build, built from the tag the way
     * the workflow names its assets ("hinsta-460.0.0.0.55.11-clone.apk"). Used
     * when only the tag is known, because the API call failed.
     */
    static String assetUrl(String repo, String tag, boolean clone) {
        return "https://github.com/" + repo + "/releases/download/" + tag
                + "/hinsta-" + normalize(tag) + (clone ? "-clone" : "") + ".apk";
    }

    /** The file name at the end of a download address. */
    private static String fileName(String url) {
        int slash = url.lastIndexOf('/');
        return slash < 0 ? url : url.substring(slash + 1);
    }

    /** Whether an asset's file name is the APK for this kind of build. */
    static boolean assetFits(String url, boolean clone) {
        if (url == null) return false;
        String name = fileName(url).toLowerCase(java.util.Locale.ROOT);
        if (!name.endsWith(".apk")) return false;
        return name.endsWith("-clone.apk") == clone;
    }

    /** Pull the first "tag_name":"..." value out of the release JSON. */
    static String extractTagName(String json) {
        return stringField(json, "\"tag_name\"", 0);
    }

    /** The release description (Markdown), unescaped, or null. */
    static String extractReleaseBody(String json) {
        String raw = stringField(json, "\"body\"", 0);
        return raw == null || raw.trim().isEmpty() ? null : raw;
    }

    /**
     * Read the JSON string value that follows {@code key} at or after {@code from},
     * decoding the backslash escapes GitHub actually emits: newline, carriage
     * return, tab, quote, backslash, slash and 4-digit hex code points.
     * Returns null when the key is absent or the value isn't a string.
     */
    static String stringField(String json, String key, int from) {
        if (json == null) return null;
        int at = json.indexOf(key, from);
        if (at < 0) return null;
        int colon = json.indexOf(':', at + key.length());
        if (colon < 0) return null;
        int open = colon + 1;
        while (open < json.length() && Character.isWhitespace(json.charAt(open))) open++;
        if (open >= json.length() || json.charAt(open) != '"') return null;

        StringBuilder out = new StringBuilder();
        for (int i = open + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') return out.toString();
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (++i >= json.length()) break;
            char escape = json.charAt(i);
            switch (escape) {
                case 'n': out.append('\n'); break;
                case 'r': break;               // CRLF -> LF
                case 't': out.append('\t'); break;
                case 'b': case 'f': break;
                case 'u':
                    if (i + 4 < json.length()) {
                        try {
                            out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                        } catch (Throwable ignored) {
                        }
                        i += 4;
                    }
                    break;
                default: out.append(escape); break; // " \ /
            }
        }
        return out.toString();
    }

    /**
     * Pick the download URL of the .apk asset matching this build: the
     * "-clone.apk" asset for a clone install, the plain ".apk" asset otherwise.
     * Returns null when no suitable asset is present.
     */
    static String extractApkUrl(String json, boolean clone) {
        if (json == null) return null;
        List<String> urls = new ArrayList<>();
        int idx = 0;
        while (true) {
            String url = stringField(json, "\"browser_download_url\"", idx);
            if (url == null) break;
            urls.add(url);
            idx = json.indexOf("\"browser_download_url\"", idx) + 1;
        }
        for (String url : urls) {
            if (assetFits(url, clone)) return url;
        }
        return null;
    }

    /**
     * Byte size of the asset this build would download, or -1. Used to show a
     * total before the first byte arrives; the server's Content-Length wins once
     * the download starts.
     */
    static long extractApkSize(String json, boolean clone) {
        if (json == null) return -1;
        int idx = 0;
        while (true) {
            int at = json.indexOf("\"browser_download_url\"", idx);
            if (at < 0) return -1;
            String url = stringField(json, "\"browser_download_url\"", idx);
            idx = at + 1;
            if (!assetFits(url, clone)) continue;
            // "size" belongs to the same asset object, and GitHub emits it before
            // browser_download_url — so search backwards from this asset's start.
            int assetStart = json.lastIndexOf('{', at);
            int size = assetStart < 0 ? -1 : json.indexOf("\"size\"", assetStart);
            if (size < 0 || size > at) return -1;
            int colon = json.indexOf(':', size);
            int end = colon;
            while (end + 1 < json.length() && Character.isDigit(json.charAt(end + 1))) end++;
            try {
                return Long.parseLong(json.substring(colon + 1, end + 1).trim());
            } catch (Throwable t) {
                return -1;
            }
        }
    }

    /** "v434-0-0-44-74" -> "434.0.0.44.74" so it matches the installed versionName. */
    static String normalize(String tag) {
        if (tag == null) return "";
        String value = tag.trim();
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1);
        }
        return value.replace('-', '.');
    }

    /** True if dotted version `latest` is strictly greater than `installed`. */
    static boolean isNewer(String latest, String installed) {
        String[] a = latest.split("\\.");
        String[] b = installed.split("\\.");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int x = i < a.length ? parse(a[i]) : 0;
            int y = i < b.length ? parse(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int parse(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable t) {
            return 0;
        }
    }
}
