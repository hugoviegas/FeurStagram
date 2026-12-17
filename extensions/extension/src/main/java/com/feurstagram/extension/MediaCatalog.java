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

    private static long sequence;
    private static volatile Runnable listener;

    private static final Pattern FRIENDSHIP_SHOW = Pattern.compile("/friendships/show/(\\d+)/?");

    /** Whether a response to {@code uri} can hold media or friendship data worth reading. */
    static boolean wants(URI uri) {
        if (uri == null) return false;
        String host = uri.getHost();
        String path = uri.getPath();
        if (host == null || path == null) return false;
        if (host.contains("cdninstagram") || host.contains("fbcdn")) return false;
        if (!host.contains("instagram.com") && !host.contains("facebook.com")) return false;
        if (path.contains("/media/seen") || path.contains("/logging") || path.contains("/pigeon")) return false;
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
        }
        if (changed) notifyListener();
    }

    private static void notifyListener() {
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

        changed |= person(o);
        if (isMedia(o)) {
            Item item = toItem(o, stories);
            if (item != null) {
                synchronized (MediaCatalog.class) {
                    item.seen = ++sequence;
                }
                BY_PK.put(item.pk, item);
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
        item.story = "story".equals(product) || o.has("expiring_at")
                || (stories && product.isEmpty() && !o.has("carousel_media"));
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
