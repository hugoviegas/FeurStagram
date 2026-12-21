package com.feurstagram.extension;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the Magic tools know about the media and people on screen, learned from
 * the JSON Instagram already receives (feed, stories, reels, profiles). Nothing
 * extra is requested: the responses are read after they arrive, on a background
 * thread, and only the fields the tools need are kept, in memory, for the session.
 */
final class MediaCatalog {

    private MediaCatalog() {}

    static final int TYPE_PHOTO = 1;
    static final int TYPE_VIDEO = 2;
    static final int TYPE_CAROUSEL = 8;

    /** One post, reel, story or carousel item. */
    static final class Item {
        String pk;
        String code;
        String username;
        int type;
        String image;
        String video;
        long takenAt;
        boolean story;
        boolean reel;
        long seen;
        final List<Item> children = new ArrayList<>();
        final List<String> mentions = new ArrayList<>();
        final List<String> tagged = new ArrayList<>();
        /** Each video size Instagram offers, biggest first: {"720p", url}. */
        final List<String[]> qualities = new ArrayList<>();
        /** The song or original sound of a reel, as its own audio file, if Instagram sent one. */
        String music;
        String musicTitle;

        boolean isVideo() { return video != null; }
    }

    /** Responses larger than this are not kept: profile grids and feeds stay well under it. */
    static final int MAX_BODY = 8 * 1024 * 1024;
    private static final int MAX_ITEMS = 4000;
    private static final int MAX_PEOPLE = 4000;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HinstaCatalog");
        t.setPriority(Thread.MIN_PRIORITY);
        t.setDaemon(true);
        return t;
    });

    private static final Map<String, Item> BY_PK = Collections.synchronizedMap(
            new LinkedHashMap<String, Item>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Item> e) {
                    return size() > MAX_ITEMS;
                }
            });
    /** username (lower case) to whether they follow the signed-in account. */
    private static final Map<String, Boolean> FOLLOWS_YOU = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) {
                    return size() > MAX_PEOPLE;
                }
            });
    private static final Map<String, String> NAME_BY_ID = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) {
                    return size() > MAX_PEOPLE;
                }
            });
    private static final Map<String, Boolean> PENDING_FOLLOWS = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>());

    /** CDN file name (last path segment) to the media pk it belongs to. */
    private static final Map<String, String> PK_BY_FILE = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(512, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) {
                    return size() > MAX_ITEMS * 3;
                }
            });
    private static volatile Item lastShownStory;
    private static volatile long lastShownStoryAt;

    private static long sequence;
    private static volatile Runnable listener;

    private static final Pattern FRIENDSHIP_SHOW = Pattern.compile("/friendships/show/(\\d+)/?");
    private static final Pattern MEDIA_IN_PATH = Pattern.compile("/media/(\\d+)");
    private static final Pattern FOLLOW_LIST_PATH = Pattern.compile("/friendships/(\\d+)/(followers|following)/?");

    /** A followers or following list as far as Instagram has loaded it while you scroll. */
    static final class FollowList {
        final String ownerId;
        final boolean followers;
        final Map<String, String> users = Collections.synchronizedMap(new LinkedHashMap<>());
        volatile long updated;
        volatile boolean reachedEnd;
        FollowList(String ownerId, boolean followers) {
            this.ownerId = ownerId;
            this.followers = followers;
        }
    }

    private static final Map<String, FollowList> FOLLOW_LISTS = Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Integer> FOLLOWER_COUNT = Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Integer> FOLLOWING_COUNT = Collections.synchronizedMap(new LinkedHashMap<>());

    static List<FollowList> followLists() {
        synchronized (FOLLOW_LISTS) { return new ArrayList<>(FOLLOW_LISTS.values()); }
    }

    /** Whether {@code path} is a followers/following list or a story viewer list. */
    static boolean isListPath(String path) {
        return path != null && (FOLLOW_LIST_PATH.matcher(path).find()
                || (path.contains("viewer") && MEDIA_IN_PATH.matcher(path).find()));
    }

    static String nameOfId(String id) { return id == null ? null : NAME_BY_ID.get(id); }

    static int expectedCount(String ownerId, boolean followers) {
        Integer n = (followers ? FOLLOWER_COUNT : FOLLOWING_COUNT).get(ownerId);
        return n == null ? -1 : n;
    }

    /** Who viewed one of your stories, as far as the viewer list has loaded. */
    static final class Viewers {
        final String mediaPk;
        final Map<String, String> users = Collections.synchronizedMap(new LinkedHashMap<>());
        volatile int total = -1;
        volatile long updated;
        Viewers(String mediaPk) { this.mediaPk = mediaPk; }
    }

    private static final Map<String, Viewers> VIEWERS = Collections.synchronizedMap(
            new LinkedHashMap<String, Viewers>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Viewers> eldest) {
                    return size() > 40;
                }
            });
    private static volatile Viewers lastViewers;
    private static final android.os.Handler MAIN_HANDLER = new android.os.Handler(android.os.Looper.getMainLooper());

    /** Viewer lists loaded in the last {@code maxAgeMs}, the one loaded last first. */
    static List<Viewers> recentViewerLists(long maxAgeMs) {
        List<Viewers> out = new ArrayList<>();
        long now = android.os.SystemClock.uptimeMillis();
        synchronized (VIEWERS) {
            for (Viewers v : VIEWERS.values()) {
                if (!"?".equals(v.mediaPk) && now - v.updated <= maxAgeMs) out.add(v);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.updated, a.updated));
        return out;
    }

    /** The viewer list Instagram loaded most recently, if within {@code maxAgeMs}. */
    static Viewers latestViewers(long maxAgeMs) {
        Viewers v = lastViewers;
        if (v == null) return null;
        return android.os.SystemClock.uptimeMillis() - v.updated <= maxAgeMs ? v : null;
    }

    /** Whether a response to {@code uri} can hold media or friendship data worth reading. */
    static boolean wants(URI uri) {
        if (uri == null) return false;
        String host = uri.getHost();
        String path = uri.getPath();
        if (host == null || path == null) return false;
        if (host.contains("cdninstagram") || host.contains("fbcdn")) return false;
        if (!host.contains("instagram.com") && !host.contains("facebook.com")) return false;
        if (path.contains("/media/seen") || path.contains("/logging") || path.contains("/pigeon")) return false;
        // a name typed into the search box of a followers list gives only part of it
        String query = uri.getRawQuery();
        if (query != null && FOLLOW_LIST_PATH.matcher(path).find()
                && java.util.regex.Pattern.compile("(^|&)query=[^&]").matcher(query).find()) return false;
        return path.contains("/feed/") || path.contains("/clips/") || path.contains("/media/")
                || path.contains("/users/") || path.contains("/friendships/") || path.contains("graphql")
                || path.contains("/reels") || path.contains("/highlights/") || path.contains("/discover/")
                || path.contains("/stories/") || path.contains("/fbsearch/");
    }

    /** Hand a complete response body over to be read off the main thread. */
    static void ingest(final String path, final byte[] body) {
        if (body == null || body.length < 2) return;
        try {
            WORKER.execute(() -> {
                try {
                    parse(path, new String(body, StandardCharsets.UTF_8));
                } catch (Throwable t) {
                    Log.w("HinstaMagic", "catalog parse failed for " + path, t);
                }
            });
        } catch (Throwable ignored) {
            // a full queue at shutdown is fine
        }
    }

    /** Run once on the main thread after new data arrives (the profile badge listens). */
    static void setListener(Runnable r) { listener = r; }

    private static final List<Runnable> EXTRA_LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Called (on the main thread) after new data arrives, until removed. */
    static void addChangeListener(Runnable r) { if (r != null) EXTRA_LISTENERS.add(r); }
    static void removeChangeListener(Runnable r) { EXTRA_LISTENERS.remove(r); }

    private static void parse(String path, String text) {
        int start = 0;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        if (start >= text.length()) return;
        char first = text.charAt(start);
        if (first != '{' && first != '[') {
            // Some endpoints prefix their JSON (for example "for (;;);").
            int brace = text.indexOf('{');
            if (brace < 0 || brace > 64) return;
            start = brace;
        }
        String friendshipId = null;
        Matcher m = FRIENDSHIP_SHOW.matcher(path == null ? "" : path);
        if (m.find()) friendshipId = m.group(1);

        boolean stories = path != null && (path.contains("reels_media") || path.contains("reels_tray")
                || path.contains("/stories/") || path.contains("/highlights/") || path.contains("feed/reel"));
        boolean changed = false;
        FollowList followList = null;
        Matcher fl = FOLLOW_LIST_PATH.matcher(path == null ? "" : path);
        if (fl.find()) {
            String key = fl.group(1) + ":" + fl.group(2);
            synchronized (FOLLOW_LISTS) {
                followList = FOLLOW_LISTS.get(key);
                if (followList == null || android.os.SystemClock.uptimeMillis() - followList.updated > 30 * 60 * 1000L) {
                    followList = new FollowList(fl.group(1), "followers".equals(fl.group(2)));
                    FOLLOW_LISTS.remove(key);
                    FOLLOW_LISTS.put(key, followList);
                }
            }
        }
        boolean viewerPath = path != null && path.contains("viewer");
        String viewerMedia = null;
        if (viewerPath) {
            Matcher mm = MEDIA_IN_PATH.matcher(path);
            if (mm.find()) viewerMedia = mm.group(1);
        }
        // A body can hold several JSON documents one after another (streamed endpoints).
        JSONTokener tokener = new JSONTokener(text.substring(start));
        int documents = 0;
        while (tokener.more() && documents < 64) {
            Object value;
            try {
                value = tokener.nextValue();
            } catch (Throwable t) {
                break;
            }
            documents++;
            if (value instanceof JSONObject && friendshipId != null) {
                JSONObject o = (JSONObject) value;
                if (o.has("followed_by")) {
                    String name = NAME_BY_ID.get(friendshipId);
                    boolean follows = o.optBoolean("followed_by");
                    if (name != null) FOLLOWS_YOU.put(name, follows);
                    else PENDING_FOLLOWS.put(friendshipId, follows);
                    changed = true;
                }
            }
            changed |= walk(value, stories, 0);
            if (followList != null && value instanceof JSONObject) {
                JSONObject o = (JSONObject) value;
                JSONArray users = o.optJSONArray("users");
                if (users != null) {
                    for (int i = 0; i < users.length(); i++) {
                        JSONObject u = users.optJSONObject(i);
                        if (u == null) continue;
                        String name = u.optString("username", "");
                        if (!name.isEmpty()) {
                            followList.users.put(name.toLowerCase(java.util.Locale.ROOT), u.optString("full_name", ""));
                        }
                    }
                    followList.updated = android.os.SystemClock.uptimeMillis();
                    String next = o.optString("next_max_id", "");
                    if (next.isEmpty() || "null".equals(next)) followList.reachedEnd = true;
                    changed = true;
                }
            }
            try {
                changed |= viewers(value, viewerPath, viewerMedia, 0);
            } catch (Throwable ignored) { }
        }
        if (changed) notifyListener();
    }

    /**
     * Finds a story viewer list in {@code node}: an object with a viewer count next to
     * a list of users, or any list of users in a response to a viewer endpoint.
     */
    private static boolean viewers(Object node, boolean viewerPath, String mediaPk, int depth) {
        if (depth > 12 || node == null) return false;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            boolean changed = false;
            for (int i = 0; i < a.length() && i < 64; i++) changed |= viewers(a.opt(i), viewerPath, mediaPk, depth + 1);
            return changed;
        }
        if (!(node instanceof JSONObject)) return false;
        JSONObject o = (JSONObject) node;
        boolean counted = o.has("total_viewer_count") || o.has("viewer_count") || o.has("user_count")
                || o.has("total_count");
        JSONArray users = o.optJSONArray("users");
        if (users == null) users = o.optJSONArray("viewers");
        if (users == null) users = o.optJSONArray("edges");
        if (users != null && (viewerPath || (counted && o.has("total_viewer_count")))) {
            String key = mediaPk;
            if (key == null) {
                Item shown = recentStory(10 * 60 * 1000L);
                key = shown != null ? shown.pk : "?";
            }
            Viewers v;
            synchronized (VIEWERS) {
                v = VIEWERS.get(key);
                if (v == null) {
                    v = new Viewers(key);
                    VIEWERS.put(key, v);
                }
            }
            int added = 0;
            for (int i = 0; i < users.length(); i++) {
                JSONObject u = users.optJSONObject(i);
                if (u == null) continue;
                if (u.has("node")) u = u.optJSONObject("node");
                if (u != null && u.has("user") && !u.has("username")) u = u.optJSONObject("user");
                if (u == null) continue;
                String name = u.optString("username", "");
                if (name.isEmpty()) continue;
                v.users.put(name.toLowerCase(java.util.Locale.ROOT), u.optString("full_name", ""));
                added++;
            }
            int total = o.optInt("total_viewer_count", o.optInt("viewer_count", o.optInt("user_count", -1)));
            if (total > v.total) v.total = total;
            if (added > 0 || total >= 0) {
                v.updated = android.os.SystemClock.uptimeMillis();
                lastViewers = v;
                return true;
            }
            return false;
        }
        boolean changed = false;
        java.util.Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            Object child = o.opt(keys.next());
            if (child instanceof JSONObject || child instanceof JSONArray) {
                changed |= viewers(child, viewerPath, mediaPk, depth + 1);
            }
        }
        return changed;
    }

    /** The viewers of {@code storyPk} if known, else the viewer list loaded last. */
    static Viewers viewersOf(String storyPk) {
        if (storyPk != null) {
            Viewers v = VIEWERS.get(storyPk);
            if (v != null) return v;
        }
        return lastViewers;
    }

    private static void notifyListener() {
        if (!EXTRA_LISTENERS.isEmpty()) {
            MAIN_HANDLER.post(() -> {
                for (Runnable x : EXTRA_LISTENERS) {
                    try { x.run(); } catch (Throwable ignored) { }
                }
            });
        }
        final Runnable r = listener;
        if (r == null) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try { r.run(); } catch (Throwable ignored) { }
        });
    }

    private static boolean walk(Object node, boolean stories, int depth) {
        if (depth > 48 || node == null) return false;
        boolean changed = false;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) changed |= walk(a.opt(i), stories, depth + 1);
            return changed;
        }
        if (!(node instanceof JSONObject)) return false;
        JSONObject o = (JSONObject) node;
        // A reel (a user's set of stories or a highlight) holds its stories as items.
        if (o.has("reel_type") || o.has("latest_reel_media") || o.has("expiring_at")
                || o.has("seen_ranked_position") || o.has("ranked_position")) {
            stories = true;
        }

        changed |= person(o);
        if (isMedia(o)) {
            Item item = toItem(o, stories);
            if (item != null) {
                synchronized (MediaCatalog.class) {
                    item.seen = ++sequence;
                }
                Item known = BY_PK.get(item.pk);
                if (known != null) keepWhatWasKnown(item, known);
                BY_PK.put(item.pk, item);
                indexFiles(item, item);
                changed = true;
            }
        }
        java.util.Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            // Carousel children are read with their parent; skip walking into them again.
            if ("carousel_media".equals(key) || "image_versions2".equals(key) || "video_versions".equals(key)) continue;
            Object child = o.opt(key);
            if (child instanceof JSONObject || child instanceof JSONArray) changed |= walk(child, stories, depth + 1);
        }
        return changed;
    }

    /** A user object: remember its id and, when present, whether it follows you. */
    private static boolean person(JSONObject o) {
        String username = o.optString("username", null);
        if (username == null || username.isEmpty()) return false;
        String key = username.toLowerCase(java.util.Locale.ROOT);
        String id = idOf(o);
        boolean changed = false;
        if (id != null && !id.isEmpty()) {
            NAME_BY_ID.put(id, key);
            if (o.has("follower_count")) FOLLOWER_COUNT.put(id, o.optInt("follower_count"));
            if (o.has("following_count")) FOLLOWING_COUNT.put(id, o.optInt("following_count"));
            Boolean pending = PENDING_FOLLOWS.remove(id);
            if (pending != null) {
                FOLLOWS_YOU.put(key, pending);
                changed = true;
            }
        }
        JSONObject friendship = o.optJSONObject("friendship_status");
        if (friendship != null && friendship.has("followed_by")) {
            FOLLOWS_YOU.put(key, friendship.optBoolean("followed_by"));
            changed = true;
        }
        return changed;
    }

    private static String idOf(JSONObject o) {
        String id = o.optString("pk_id", null);
        if (id == null || id.isEmpty()) id = o.optString("pk", null);
        if (id == null || id.isEmpty()) id = o.optString("id", null);
        if (id == null || id.isEmpty() || "null".equals(id)) return null;
        int underscore = id.indexOf('_');
        return underscore > 0 ? id.substring(0, underscore) : id;
    }

    private static boolean isMedia(JSONObject o) {
        return (o.has("image_versions2") || o.has("video_versions") || o.has("carousel_media"))
                && (o.has("pk") || o.has("id") || o.has("code"));
    }

    private static Item toItem(JSONObject o, boolean stories) {
        String pk = idOf(o);
        if (pk == null) return null;
        Item item = new Item();
        item.pk = pk;
        item.code = emptyToNull(o.optString("code", null));
        item.takenAt = o.optLong("taken_at", 0);
        int type = o.optInt("media_type", 0);
        String product = o.optString("product_type", "");
        item.story = "story".equals(product) || o.has("expiring_at") || o.has("reel_mentions")
                || o.has("story_bloks_stickers") || o.has("story_link_stickers")
                || (stories && !"clips".equals(product) && !"feed".equals(product)
                        && !"carousel_container".equals(product));
        item.reel = "clips".equals(product);
        JSONObject user = o.optJSONObject("user");
        if (user == null) user = o.optJSONObject("owner");
        if (user != null) {
            String name = user.optString("username", null);
            if (name != null && !name.isEmpty()) item.username = name;
        }
        fillMedia(item, o);
        JSONArray carousel = o.optJSONArray("carousel_media");
        if (carousel != null && carousel.length() > 0) {
            type = TYPE_CAROUSEL;
            for (int i = 0; i < carousel.length(); i++) {
                JSONObject c = carousel.optJSONObject(i);
                if (c == null) continue;
                Item child = new Item();
                child.pk = idOf(c);
                child.username = item.username;
                child.code = item.code;
                fillMedia(child, c);
                if (child.image != null || child.video != null) item.children.add(child);
                tags(child, c);
                for (String t : child.tagged) if (!item.tagged.contains(t)) item.tagged.add(t);
            }
        }
        if (type == 0) type = item.video != null ? TYPE_VIDEO : TYPE_PHOTO;
        item.type = type;
        // Story mentions (the @ stickers).
        JSONArray mentions = o.optJSONArray("reel_mentions");
        if (mentions != null) {
            for (int i = 0; i < mentions.length(); i++) {
                JSONObject mention = mentions.optJSONObject(i);
                JSONObject mu = mention == null ? null : mention.optJSONObject("user");
                String name = mu == null ? null : mu.optString("username", null);
                if (name != null && !name.isEmpty() && !item.mentions.contains(name)) item.mentions.add(name);
            }
        }
        // Newer builds send mentions as bloks stickers.
        JSONArray bloks = o.optJSONArray("story_bloks_stickers");
        if (bloks != null) {
            for (int i = 0; i < bloks.length(); i++) {
                JSONObject b = bloks.optJSONObject(i);
                JSONObject sticker = b == null ? null : b.optJSONObject("bloks_sticker");
                JSONObject data = sticker == null ? null : sticker.optJSONObject("sticker_data");
                JSONObject ig = data == null ? null : data.optJSONObject("ig_mention");
                String name = ig == null ? null : ig.optString("username", null);
                if (name != null && !name.isEmpty() && !item.mentions.contains(name)) item.mentions.add(name);
            }
        }
        tags(item, o);
        if (item.image == null && item.video == null && item.children.isEmpty()) return null;
        return item;
    }

    /** A later, shorter copy of a media (a feed card, a preview) keeps the files read earlier. */
    private static void keepWhatWasKnown(Item item, Item known) {
        if (item.video == null) item.video = known.video;
        if (item.image == null) item.image = known.image;
        if (item.code == null) item.code = known.code;
        if (item.username == null) item.username = known.username;
        if (item.qualities.isEmpty()) item.qualities.addAll(known.qualities);
        if (item.music == null) {
            item.music = known.music;
            item.musicTitle = known.musicTitle;
        }
        if (item.children.isEmpty() && !known.children.isEmpty()) {
            item.children.addAll(known.children);
            if (item.type != TYPE_CAROUSEL && known.type == TYPE_CAROUSEL) item.type = TYPE_CAROUSEL;
        }
        if (item.type == TYPE_PHOTO && item.video != null) item.type = TYPE_VIDEO;
        for (String m : known.mentions) if (!item.mentions.contains(m)) item.mentions.add(m);
        for (String t : known.tagged) if (!item.tagged.contains(t)) item.tagged.add(t);
        item.reel |= known.reel;
    }

    private static void tags(Item item, JSONObject o) {
        JSONObject usertags = o.optJSONObject("usertags");
        JSONArray in = usertags == null ? null : usertags.optJSONArray("in");
        if (in == null) return;
        for (int i = 0; i < in.length(); i++) {
            JSONObject tag = in.optJSONObject(i);
            JSONObject tu = tag == null ? null : tag.optJSONObject("user");
            String name = tu == null ? null : tu.optString("username", null);
            if (name != null && !name.isEmpty() && !item.tagged.contains(name)) item.tagged.add(name);
        }
    }

    private static void fillMedia(Item item, JSONObject o) {
        JSONObject versions = o.optJSONObject("image_versions2");
        JSONArray candidates = versions == null ? null : versions.optJSONArray("candidates");
        item.image = largest(candidates);
        item.video = largest(o.optJSONArray("video_versions"));
        item.qualities.clear();
        JSONArray videos = o.optJSONArray("video_versions");
        if (videos != null) {
            List<int[]> seen = new ArrayList<>();
            List<String[]> found = new ArrayList<>();
            for (int i = 0; i < videos.length(); i++) {
                JSONObject v = videos.optJSONObject(i);
                String url = v == null ? null : v.optString("url", null);
                if (url == null || url.isEmpty()) continue;
                int w = v.optInt("width", 0);
                int h = v.optInt("height", 0);
                int side = Math.min(w, h);
                boolean dup = false;
                for (int[] k : seen) if (k[0] == side) dup = true;
                if (dup || side <= 0) continue;
                seen.add(new int[]{side});
                found.add(new String[]{side + "p", url, String.valueOf(side)});
            }
            java.util.Collections.sort(found, (a, b) -> Integer.parseInt(b[2]) - Integer.parseInt(a[2]));
            for (String[] f : found) item.qualities.add(new String[]{f[0], f[1]});
        }
        JSONObject clips = o.optJSONObject("clips_metadata");
        if (clips != null) {
            JSONObject music = clips.optJSONObject("music_info");
            JSONObject asset = music == null ? null : music.optJSONObject("music_asset_info");
            String url = asset == null ? null : emptyToNull(asset.optString("progressive_download_url", null));
            if (url != null) {
                item.music = url;
                String title = emptyToNull(asset.optString("title", null));
                String artist = emptyToNull(asset.optString("display_artist", null));
                item.musicTitle = title == null ? null : artist == null ? title : artist + " - " + title;
            } else {
                JSONObject original = clips.optJSONObject("original_sound_info");
                url = original == null ? null : emptyToNull(original.optString("progressive_download_url", null));
                if (url != null) {
                    item.music = url;
                    item.musicTitle = emptyToNull(original.optString("original_audio_title", null));
                }
            }
        }
    }

    /** The URL of the biggest rendition in a candidates list. */
    private static String largest(JSONArray list) {
        if (list == null) return null;
        String best = null;
        long bestArea = -1;
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c == null) continue;
            String url = c.optString("url", null);
            if (url == null || url.isEmpty()) continue;
            long area = (long) c.optInt("width", 0) * c.optInt("height", 0);
            if (area > bestArea) {
                bestArea = area;
                best = url;
            }
        }
        return best;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() || "null".equals(s) ? null : s;
    }

    private static void indexFiles(Item owner, Item item) {
        String a = fileOf(item.image);
        String b = fileOf(item.video);
        if (a != null) PK_BY_FILE.put(a, owner.pk);
        if (b != null) PK_BY_FILE.put(b, owner.pk);
        for (Item child : item.children) indexFiles(owner, child);
    }

    private static String fileOf(String url) {
        if (url == null) return null;
        int q = url.indexOf('?');
        String path = q >= 0 ? url.substring(0, q) : url;
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        return name.length() < 8 ? null : name;
    }

    /** Instagram fetched a CDN file: remember which story is on screen. Cheap, any thread. */
    static void noteCdn(URI uri) {
        try {
            String name = fileOf(uri.getRawPath());
            if (name == null) return;
            String pk = PK_BY_FILE.get(name);
            if (pk == null) return;
            Item item = BY_PK.get(pk);
            if (item == null) return;
            long now = android.os.SystemClock.uptimeMillis();
            if (item.story) {
                lastShownStory = item;
                lastShownStoryAt = now;
            } else {
                lastShownMedia = item;
                lastShownMediaAt = now;
                if (item.username != null) {
                    LAST_SHOWN_BY_USER.put(item.username.toLowerCase(java.util.Locale.ROOT), item);
                }
            }
        } catch (Throwable ignored) { }
    }

    private static final Map<String, Item> LAST_SHOWN_BY_USER = Collections.synchronizedMap(new LinkedHashMap<>());

    /** The post or reel of {@code username} whose file Instagram fetched last. */
    static Item lastShownOf(String username) {
        return username == null ? null : LAST_SHOWN_BY_USER.get(username.toLowerCase(java.util.Locale.ROOT));
    }

    private static volatile Item lastShownMedia;
    private static volatile long lastShownMediaAt;

    /** The post or reel whose file Instagram fetched most recently, if within {@code maxAgeMs}. */
    static Item recentMedia(long maxAgeMs) {
        Item item = lastShownMedia;
        if (item == null) return null;
        return android.os.SystemClock.uptimeMillis() - lastShownMediaAt <= maxAgeMs ? item : null;
    }

    /** Reels (or posts) received most recently, newest first. */
    static List<Item> recentPosts(int max, boolean reelsOnly) {
        List<Item> out = new ArrayList<>();
        synchronized (BY_PK) {
            for (Item item : BY_PK.values()) {
                if (item.story) continue;
                if (reelsOnly && !item.reel) continue;
                out.add(item);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.seen, a.seen));
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    /** The story whose file Instagram fetched most recently, if within {@code maxAgeMs}. */
    static Item recentStory(long maxAgeMs) {
        Item item = lastShownStory;
        if (item == null) return null;
        return android.os.SystemClock.uptimeMillis() - lastShownStoryAt <= maxAgeMs ? item : null;
    }

    // --- Lookups ------------------------------------------------------------

    static Item byPk(String pk) {
        return pk == null ? null : BY_PK.get(pk);
    }

    static Item byCode(String code) {
        if (code == null) return null;
        synchronized (BY_PK) {
            for (Item item : BY_PK.values()) {
                if (code.equals(item.code)) return item;
            }
        }
        // A shortcode is the media id in base 64; try that too.
        String pk = codeToPk(code);
        return pk == null ? null : BY_PK.get(pk);
    }

    /** The stories of {@code username} that Instagram sent, oldest first. */
    static List<Item> storiesOf(String username) {
        List<Item> out = new ArrayList<>();
        if (username == null) return out;
        synchronized (BY_PK) {
            for (Item item : BY_PK.values()) {
                if (item.story && username.equalsIgnoreCase(item.username)) out.add(item);
            }
        }
        Collections.sort(out, Comparator.comparingLong((Item i) -> i.takenAt));
        return out;
    }

    /** The stories received most recently, from any account, newest first. */
    static List<Item> recentStories(int max) {
        List<Item> out = new ArrayList<>();
        synchronized (BY_PK) {
            for (Item item : BY_PK.values()) if (item.story) out.add(item);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.seen, a.seen));
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    /** Recent reels and posts of {@code username}, most recently received first. */
    static List<Item> postsOf(String username, boolean reelsOnly) {
        List<Item> out = new ArrayList<>();
        if (username == null) return out;
        synchronized (BY_PK) {
            for (Item item : BY_PK.values()) {
                if (item.story || !username.equalsIgnoreCase(item.username)) continue;
                if (reelsOnly && !item.reel && item.video == null) continue;
                out.add(item);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.seen, a.seen));
        return out;
    }

    /** Whether any media of {@code username} is known. */
    static boolean knowsUser(String username, boolean storiesOnly) {
        if (username == null) return false;
        synchronized (BY_PK) {
            for (Item item : BY_PK.values()) {
                if (username.equalsIgnoreCase(item.username) && (!storiesOnly || item.story)) return true;
            }
        }
        return false;
    }

    /** True, false, or null when it is not known whether {@code username} follows you. */
    static Boolean followsYou(String username) {
        return username == null ? null : FOLLOWS_YOU.get(username.toLowerCase(java.util.Locale.ROOT));
    }

    private static final String ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    static String codeToPk(String code) {
        try {
            java.math.BigInteger n = java.math.BigInteger.ZERO;
            java.math.BigInteger base = java.math.BigInteger.valueOf(64);
            int len = Math.min(code.length(), 11);
            for (int i = 0; i < len; i++) {
                int v = ALPHABET.indexOf(code.charAt(i));
                if (v < 0) return null;
                n = n.multiply(base).add(java.math.BigInteger.valueOf(v));
            }
            return n.toString();
        } catch (Throwable t) {
            return null;
        }
    }
}
