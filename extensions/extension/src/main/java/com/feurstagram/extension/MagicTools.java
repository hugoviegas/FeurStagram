package com.feurstagram.extension;

import android.app.Activity;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hinsta's Magic tools.
 *
 * <ul>
 *   <li>A magic wand button over the story viewer and the Reels viewer. It lists the
 *   stories (or reels) of the account on screen, with a download button for each
 *   and the accounts mentioned in each story, and can hold the story paused.</li>
 *   <li>Copying a post, reel or story link ("Copy link" in any share menu) opens the
 *   same sheet for that media.</li>
 *   <li>On another account's profile, a badge next to the menu button: a person with
 *   a check when they follow you back, with a cross when they don't. A tap on it
 *   adds or removes them from Hinsta's favourites.</li>
 * </ul>
 *
 * Media comes from {@link MediaCatalog}, filled from the responses Instagram already
 * receives, so downloads are the original files from Instagram's servers, with no
 * watermark. Everything here is defensive: when Instagram's layout changes, a tool
 * just does not show up.
 */
public final class MagicTools {

    private MagicTools() {}

    static final String KEY_WAND = "magic_wand";
    static final String KEY_COPY = "magic_copy_menu";
    static final String KEY_BADGE = "magic_follow_badge";
    static final String KEY_FAVORITES = "magic_favorites";

    private static final int GREEN = 0xFF2EBD59;
    private static final int RED = 0xFFFF3040;

    static boolean wandEnabled() { return Config.getBlocked(KEY_WAND, true); }
    static boolean copyMenuEnabled() { return Config.getBlocked(KEY_COPY, true); }
    static boolean badgeEnabled() { return Config.getBlocked(KEY_BADGE, true); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<WeakReference<Keeper>> KEEPERS = new ArrayList<>();

    private static final java.util.Map<Activity, Boolean> INSTALLED = new java.util.WeakHashMap<>();

    /** The tools for an Activity the main one did not cover (a post or reel opened from a profile). */
    static void installOn(Activity activity) {
        try {
            if (activity == null || INSTALLED.containsKey(activity)) return;
            View decor = activity.getWindow().getDecorView();
            if (decor instanceof ViewGroup) install((ViewGroup) decor);
        } catch (Throwable ignored) { }
    }

    /** Watch {@code root}'s window for the story viewer, the Reels viewer and profiles. */
    static void install(ViewGroup root) {
        if (root == null) return;
        try {
            Activity owner = Activities.unwrap(root.getContext());
            if (owner != null) {
                if (INSTALLED.containsKey(owner)) return;
                INSTALLED.put(owner, Boolean.TRUE);
            }
            // the window's decor lives as long as the Activity, a tab bar may not
            ViewGroup scope = root;
            if (owner != null && owner.getWindow() != null && owner.getWindow().getDecorView() instanceof ViewGroup) {
                scope = (ViewGroup) owner.getWindow().getDecorView();
            }
            Keeper keeper = new Keeper(scope);
            scope.getViewTreeObserver().addOnGlobalLayoutListener(keeper);
            KEEPERS.add(new WeakReference<>(keeper));
            MediaCatalog.setListener(MagicTools::refreshAll);
        } catch (Throwable ignored) {
            // no tools rather than no Instagram
        }
    }

    static void refreshAll() {
        for (int i = KEEPERS.size() - 1; i >= 0; i--) {
            Keeper k = KEEPERS.get(i).get();
            if (k == null) KEEPERS.remove(i);
            else k.onGlobalLayout();
        }
    }

    /** Whether the response to {@code uri} should be read into the catalog. */
    static boolean catalogWanted(java.net.URI uri) {
        try {
            return (wandEnabled() || copyMenuEnabled() || badgeEnabled() || PostMenu.enabled()
                    || FollowSnapshot.enabled()) && MediaCatalog.wants(uri);
        } catch (Throwable t) {
            return false;
        }
    }

    // --- Copy link ----------------------------------------------------------

    private static final Pattern POST_LINK = Pattern.compile(
            "instagram\\.com/(?:[A-Za-z0-9._]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)");
    private static final Pattern STORY_LINK = Pattern.compile(
            "instagram\\.com/stories/([A-Za-z0-9._]+)/(\\d+)");

    /**
     * Replaces every {@code ClipboardManager.setPrimaryClip} call in Instagram: the
     * clip is copied exactly as before, then a copied Instagram link opens the
     * Magic sheet for that media.
     */
    public static void setPrimaryClip(ClipboardManager clipboard, ClipData clip) {
        clipboard.setPrimaryClip(clip);
        try {
            boolean forced = SystemClock.uptimeMillis() - forceUntil < 0;
            if (clip == null || clip.getItemCount() == 0 || !(copyMenuEnabled() || forced)) return;
            CharSequence text = clip.getItemAt(0).getText();
            if (text == null) return;
            final String link = text.toString();
            if (!link.contains("instagram.com/")) return;
            MAIN.postDelayed(() -> openForLink(link), 350);
        } catch (Throwable ignored) {
            // copying must never break
        }
    }

    /** Replaces Instagram's older {@code setText} clipboard calls, same as {@link #setPrimaryClip}. */
    public static void setText(Object clipboard, CharSequence text) {
        try {
            if (clipboard instanceof ClipboardManager) ((ClipboardManager) clipboard).setText(text);
            else if (clipboard instanceof android.text.ClipboardManager) ((android.text.ClipboardManager) clipboard).setText(text);
        } catch (Throwable ignored) {
            return;
        }
        try {
            boolean forced = SystemClock.uptimeMillis() - forceUntil < 0;
            if (text == null || !(copyMenuEnabled() || forced)) return;
            final String link = text.toString();
            if (!link.contains("instagram.com/")) return;
            MAIN.postDelayed(() -> openForLink(link), 350);
        } catch (Throwable ignored) { }
    }

    /** Bring the hidden wand back, at its first place. */
    static void showWandAgain(Context context) {
        Config.setBlocked(KEY_WAND, true);
        Config.putString(KEY_WAND_POS, "");
        resetWandPosition();
        refreshAll();
        toast(context, "A varinha voltou. Ela aparece nos stories e nos Reels.");
    }

    private static void openForLink(String link) {
        Activity activity = Activities.latest();
        if (activity == null) return;
        try {
            openForLinkIn(activity, link);
        } catch (Throwable t) {
            toast(activity, "Hinsta: não consegui abrir o Magic para este link");
        }
    }

    private static void openForLinkIn(Activity activity, String link) {
        Matcher story = STORY_LINK.matcher(link);
        if (story.find()) {
            String user = story.group(1);
            MediaCatalog.Item item = MediaCatalog.byPk(story.group(2));
            showStorySheet(activity, user, item);
            return;
        }
        String code = null;
        Matcher post = POST_LINK.matcher(link);
        if (post.find() && !link.contains("/share/")) code = post.group(1);
        if (code != null) {
            showForCode(activity, code);
            return;
        }
        if (link.contains("/share/")) {
            // a share link: ask instagram.com where it leads, the way a browser would
            final String shareLink = link.trim();
            new Thread(() -> {
                final String resolved = resolveShareLink(shareLink);
                MAIN.post(() -> {
                    Matcher m = resolved == null ? null : POST_LINK.matcher(resolved);
                    if (m != null && m.find() && !resolved.contains("/share/")) showForCode(activity, m.group(1));
                    else showOnScreen(activity, null);
                });
            }, "HinstaShareLink").start();
        }
    }

    /** Only the post or reel of the copied link, never a list of others. */
    private static void showForCode(Activity activity, String code) {
        MediaCatalog.Item item = MediaCatalog.byCode(code);
        if (item != null) {
            showItemsSheet(activity, "Link copiado", single(item), false, item);
            return;
        }
        showOnScreen(activity, code);
    }

    /** The media Instagram loaded last for the screen, if it can be the copied one. */
    private static void showOnScreen(Activity activity, String code) {
        MediaCatalog.Item shown = MediaCatalog.recentMedia(120_000L);
        if (shown != null && (code == null || shown.code == null || code.equals(shown.code))) {
            showItemsSheet(activity, "Link copiado", single(shown), false, shown);
            return;
        }
        Toast.makeText(activity, "Hinsta: ainda não carreguei este post. Abra ele e copie o link de novo.",
                Toast.LENGTH_LONG).show();
    }

    /** Where an instagram.com/share/... link redirects to, or null. */
    private static String resolveShareLink(String link) {
        String url = link;
        try {
            int space = url.indexOf(' ');
            if (space > 0) url = url.substring(0, space);
            for (int hop = 0; hop < 4; hop++) {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36");
                int status = c.getResponseCode();
                String location = c.getHeaderField("Location");
                c.disconnect();
                if (status < 300 || status >= 400 || location == null) return url;
                url = new java.net.URL(new java.net.URL(url), location).toString();
                if (!url.contains("/share/")) return url;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** Until when a copied link opens the Magic sheet even with that switch off. */
    private static volatile long forceUntil;

    /** Press Instagram's own "Copy link" row so that the copied link opens the Magic sheet. */
    static boolean clickCopyLink(View row) {
        try {
            View v = row;
            for (int i = 0; i < 4 && v != null && !v.isClickable(); i++) {
                v = v.getParent() instanceof View ? (View) v.getParent() : null;
            }
            if (v == null) return false;
            forceUntil = SystemClock.uptimeMillis() + 3000;
            return v.performClick();
        } catch (Throwable t) {
            return false;
        }
    }

    /** The Magic sheet for one feed post. */
    static void showPostSheet(Activity activity, MediaCatalog.Item item) {
        String title = item.username == null ? "Post" : "Post de @" + item.username;
        showItemsSheet(activity, title, single(item), false, item);
    }

    /** Whether the Reels viewer is what is on screen. */
    static boolean reelsOnScreen(Context context, View window) {
        int pagerId = Hiders.resolveId(context, "clips_viewer_view_pager");
        if (pagerId == 0 || window == null) return false;
        List<View> pagers = new ArrayList<>();
        collect(window, pagerId, pagers);
        int min = window.getWidth() * 6 / 10;
        for (View p : pagers) if (onScreen(p, min)) return true;
        return false;
    }

    private static List<MediaCatalog.Item> single(MediaCatalog.Item item) {
        List<MediaCatalog.Item> list = new ArrayList<>();
        list.add(item);
        return list;
    }

    // --- The window watcher -------------------------------------------------

    private static final class Keeper implements ViewTreeObserver.OnGlobalLayoutListener {
        private final WeakReference<ViewGroup> root;
        private WandView wand;
        private long lastRun;
        private boolean tracked;

        Keeper(ViewGroup root) {
            this.root = new WeakReference<>(root);
        }

        @Override
        public void onGlobalLayout() {
            long now = SystemClock.uptimeMillis();
            if (now - lastRun < 120) {
                MAIN.removeCallbacks(deferred);
                MAIN.postDelayed(deferred, 150);
                return;
            }
            lastRun = now;
            run();
        }

        private final Runnable deferred = this::run;

        private void run() {
            try {
                ViewGroup scope = root.get();
                if (scope == null) return;
                View window = scope.getRootView();
                if (!(window instanceof FrameLayout)) return;
                Context context = scope.getContext();
                updateWand(context, (FrameLayout) window);
                if (badgeEnabled()) FollowBadge.update(context, window);
                Activity activity = Activities.forView(scope);
                if (activity != null) {
                    if (!tracked) {
                        tracked = true;
                        PostMenu.track(activity);
                    }
                    PostMenu.update(activity, window);
                    if (!reelsOnScreen(context, window)) AlwaysFullscreen.leftReels(activity);
                    FollowSnapshot.update(activity, window);
                }
            } catch (Throwable ignored) {
                // a missing tool is fine; taking Instagram down is not
            }
        }

        private void updateWand(Context context, FrameLayout decor) {
            Mode mode = wandEnabled() ? detect(context, decor) : null;
            if (mode == null) {
                if (wand != null) wand.setVisibility(View.GONE);
                return;
            }
            if (wand == null || wand.getParent() != decor) {
                if (wand != null && wand.getParent() instanceof ViewGroup) {
                    ((ViewGroup) wand.getParent()).removeView(wand);
                }
                wand = new WandView(context);
                decor.addView(wand, wandParams(context, decor));
            }
            boolean modeChanged = wand.mode == null || wand.mode.viewers != mode.viewers;
            wand.mode = mode;
            placeInTopBar(context, decor, wand, !mode.story);
            if (modeChanged) wand.invalidate();
            if (wand.getVisibility() != View.VISIBLE) wand.setVisibility(View.VISIBLE);
            if (decor.getChildAt(decor.getChildCount() - 1) != wand) wand.bringToFront();
        }
    }

    static final String KEY_WAND_POS = "magic_wand_pos";

    /**
     * In Reels, with no place of your own chosen, the wand sits in Instagram's top bar,
     * just left of its top-right button, drawn as a plain icon like Instagram's own.
     */
    private static void placeInTopBar(Context context, FrameLayout decor, WandView wand, boolean reels) {
        String saved = Config.getString(KEY_WAND_POS, "");
        boolean own = saved != null && saved.contains(",");
        View anchor = reels && !own ? topRightButton(decor, wand) : null;
        wand.setFlat(anchor != null);
        if (anchor == null) {
            if (wand.inBar) {
                wand.inBar = false;
                wand.setLayoutParams(wandParams(context, decor));
            }
            return;
        }
        int[] at = new int[2];
        anchor.getLocationInWindow(at);
        int size = Settings.dp(context, 40);
        int left = Math.max(0, at[0] - size - Settings.dp(context, 8));
        int top = Math.max(0, at[1] + anchor.getHeight() / 2 - size / 2);
        ViewGroup.LayoutParams current = wand.getLayoutParams();
        if (current instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) current;
            if (wand.inBar && lp.leftMargin == left && lp.topMargin == top) return;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
        lp.leftMargin = left;
        lp.topMargin = top;
        wand.inBar = true;
        wand.setLayoutParams(lp);
    }

    /** Instagram's own button at the right end of the Reels top bar, or null. */
    private static View topRightButton(View decor, View skip) {
        int w = decor.getWidth();
        int h = decor.getHeight();
        if (w <= 0 || h <= 0) return null;
        View[] best = {null};
        int[] bestRight = {0};
        findTopRight(decor, skip, w, h, best, bestRight, 0);
        return best[0];
    }

    private static void findTopRight(View v, View skip, int w, int h, View[] best, int[] bestRight, int depth) {
        if (v == null || v == skip || depth > 40 || !v.isShown()) return;
        if (v.isClickable() && !(v instanceof ViewGroup && ((ViewGroup) v).getChildCount() > 3)) {
            Rect r = new Rect();
            if (v.getGlobalVisibleRect(r)) {
                int maxSide = w / 6;
                boolean small = r.width() > 0 && r.width() <= maxSide && r.height() <= maxSide;
                boolean top = r.bottom <= h * 0.14f && r.top >= 0;
                boolean right = r.right >= w * 0.8f;
                if (small && top && right && r.right > bestRight[0]) {
                    bestRight[0] = r.right;
                    best[0] = v;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) findTopRight(g.getChildAt(i), skip, w, h, best, bestRight, depth + 1);
        }
    }

    /** Where the wand sits: where you left it, else top right under the header. */
    static FrameLayout.LayoutParams wandParams(Context context, View decor) {
        int size = Settings.dp(context, 40);
        String saved = Config.getString(KEY_WAND_POS, "");
        int w = decor.getWidth();
        int h = decor.getHeight();
        if (saved != null && saved.contains(",") && w > 0 && h > 0) {
            try {
                String[] parts = saved.split(",");
                float fx = Float.parseFloat(parts[0]);
                float fy = Float.parseFloat(parts[1]);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
                lp.leftMargin = Math.max(0, Math.min(w - size, Math.round(fx * w)));
                lp.topMargin = Math.max(0, Math.min(h - size, Math.round(fy * h)));
                return lp;
            } catch (Throwable ignored) { }
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.topMargin = Settings.statusBarHeight(context) + Settings.dp(context, 84);
        lp.rightMargin = Settings.dp(context, 12);
        return lp;
    }

    static void resetWandPosition() {
        Config.putString(KEY_WAND_POS, "");
        for (int i = KEEPERS.size() - 1; i >= 0; i--) {
            Keeper k = KEEPERS.get(i).get();
            if (k != null && k.wand != null && k.wand.getParent() instanceof View) {
                k.wand.setLayoutParams(wandParams(k.wand.getContext(), (View) k.wand.getParent()));
            }
        }
    }

    static void hideWand(Context context) {
        Config.setBlocked(KEY_WAND, false);
        refreshAll();
        toast(context, "Varinha escondida. Para ela voltar: Configurações do Hinsta \u203A Magic tools \u203A Show the wand again");
    }

    /** Long-press on the wand: put it back where it started, or hide it. */
    private static void wandMenu(final Activity activity) {
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER, 28f, activity));
        int pad = Settings.dp(activity, 20);
        card.setPadding(pad, pad, pad, Settings.dp(activity, 12));
        TextView heading = new TextView(activity);
        heading.setText("\u2728  Varinha");
        Settings.titleLarge(heading);
        heading.setTextColor(Settings.ON_SURFACE);
        card.addView(heading);
        card.addView(note(activity, "Arraste a varinha para onde quiser. Toque duas vezes nela para ela voltar ao lugar."));
        card.addView(textButton(activity, "Voltar ao lugar original", v -> {
            resetWandPosition();
            dialog.dismiss();
        }));
        card.addView(textButton(activity, "Esconder varinha", v -> {
            dialog.dismiss();
            hideWand(activity);
        }));
        card.addView(textButton(activity, "Fechar", v -> dialog.dismiss()));
        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(Math.min(activity.getResources().getDisplayMetrics().widthPixels
                    - Settings.dp(activity, 32), Settings.dp(activity, 420)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    /** What the wand acts on: the story or reel on screen, and whose it is. */
    static final class Mode {
        final boolean story;
        final String username;
        final boolean viewers;
        Mode(boolean story, String username) {
            this(story, username, false);
        }
        Mode(boolean story, String username, boolean viewers) {
            this.story = story;
            this.username = username;
            this.viewers = viewers;
        }
    }

    private static Mode detect(Context context, View window) {
        int screenWidth = window.getWidth();
        if (screenWidth <= 0) return null;
        if (ViewerSearch.scan(context, window)) return new Mode(true, null, true);
        int rootId = Hiders.resolveId(context, "reel_viewer_root");
        if (rootId != 0) {
            List<View> roots = new ArrayList<>();
            collect(window, rootId, roots);
            for (View r : roots) {
                if (!onScreen(r, screenWidth * 6 / 10)) continue;
                String user = storyUsername(context, r);
                return new Mode(true, user);
            }
        }
        int pagerId = Hiders.resolveId(context, "clips_viewer_view_pager");
        if (pagerId != 0) {
            List<View> pagers = new ArrayList<>();
            collect(window, pagerId, pagers);
            for (View p : pagers) {
                if (!onScreen(p, screenWidth * 6 / 10)) continue;
                String user = visibleKnownUser(p, false);
                if (user == null) {
                    MediaCatalog.Item shown = MediaCatalog.recentMedia(60_000L);
                    if (shown != null) user = shown.username;
                }
                return new Mode(false, user);
            }
        }
        return null;
    }

    private static boolean onScreen(View v, int minWidth) {
        if (v == null || !v.isShown() || v.getWidth() < minWidth) return false;
        Rect r = new Rect();
        return v.getGlobalVisibleRect(r) && r.width() >= minWidth && r.height() > v.getHeight() / 2;
    }

    private static String storyUsername(Context context, View root) {
        int titleId = Hiders.resolveId(context, "reel_viewer_title");
        if (titleId != 0) {
            View title = root.findViewById(titleId);
            if (title instanceof TextView) {
                String text = cleanUser(((TextView) title).getText());
                if (text != null) return text;
            }
        }
        int headerId = Hiders.resolveId(context, "reel_viewer_header");
        View header = headerId == 0 ? null : root.findViewById(headerId);
        String known = visibleKnownUser(header != null ? header : root, true);
        if (known != null) return known;
        for (String idName : new String[]{"reel_viewer_profile_picture", "reel_viewer_header",
                "reel_viewer_title_row_compose", "reel_viewer_title"}) {
            int id = Hiders.resolveId(context, idName);
            View v = id == 0 ? null : root.findViewById(id);
            String fromDesc = descUser(v, 0);
            if (fromDesc != null) return fromDesc;
        }
        return null;
    }

    /** A username read from the content descriptions under {@code v}, for Compose headers. */
    private static String descUser(View v, int depth) {
        if (v == null || depth > 6) return null;
        CharSequence d = v.getContentDescription();
        if (d != null) {
            String s = d.toString().trim();
            int apostrophe = s.indexOf('\'');
            if (apostrophe < 0) apostrophe = s.indexOf('\u2019');
            if (apostrophe > 0) s = s.substring(0, apostrophe);
            String name = cleanUser(s);
            if (name != null && MediaCatalog.knowsUser(name, true)) return name;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String n = descUser(g.getChildAt(i), depth + 1);
                if (n != null) return n;
            }
        }
        return null;
    }

    /** The first on-screen text under {@code scope} that is an account with known media. */
    private static String visibleKnownUser(View scope, boolean stories) {
        if (scope == null) return null;
        List<TextView> texts = new ArrayList<>();
        collectTexts(scope, texts, 0);
        Rect r = new Rect();
        for (TextView t : texts) {
            if (!t.isShown() || !t.getGlobalVisibleRect(r)) continue;
            String name = cleanUser(t.getText());
            if (name != null && MediaCatalog.knowsUser(name, stories)) return name;
        }
        return null;
    }

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._]{1,30}");

    static String cleanUser(CharSequence text) {
        if (text == null) return null;
        String s = text.toString().trim();
        if (s.startsWith("@")) s = s.substring(1);
        int space = s.indexOf(' ');
        if (space > 0) s = s.substring(0, space);
        int dot = s.indexOf('\u2022');
        if (dot > 0) s = s.substring(0, dot).trim();
        return USERNAME.matcher(s).matches() ? s : null;
    }

    static void collect(View view, int id, List<View> out) {
        if (view.getId() == id) out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), id, out);
        }
    }

    private static void collectTexts(View view, List<TextView> out, int depth) {
        if (depth > 40 || out.size() > 200) return;
        if (view instanceof TextView) out.add((TextView) view);
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) collectTexts(g.getChildAt(i), out, depth + 1);
        }
    }

    // --- The wand ------------------------------------------------------------

    static final class WandView extends View {
        Mode mode;
        private final Drawable glyph;
        private final Drawable search;
        private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final GradientDrawable bubble = new GradientDrawable();
        private boolean flat;
        boolean inBar;

        /** Flat: a plain icon in Instagram's top bar; otherwise the round floating button. */
        void setFlat(boolean flat) {
            if (this.flat == flat) return;
            this.flat = flat;
            setBackground(flat ? null : bubble);
            setElevation(flat ? 0 : Settings.dp(getContext(), 2));
            invalidate();
        }

        WandView(Context context) {
            super(context);
            bubble.setShape(GradientDrawable.OVAL);
            bubble.setColor(0x66000000);
            setBackground(bubble);
            glyph = Settings.igIcon(context, Color.WHITE, "instagram_sparkles_pano_outline_24",
                    "instagram_sparkles_outline_24", "instagram_stars_outline_24");
            search = Settings.igIcon(context, Color.WHITE, "instagram_search_pano_outline_24",
                    "instagram_search_outline_24");
            fallback.setColor(Color.WHITE);
            fallback.setStrokeWidth(Settings.dp(context, 2));
            fallback.setStyle(Paint.Style.STROKE);
            setClickable(true);
            setContentDescription("Hinsta magic tools");
            slop = android.view.ViewConfiguration.get(context).getScaledTouchSlop();
        }

        private final int slop;
        private float downX, downY;
        private int startLeft, startTop;
        private boolean dragging;
        private boolean longPressed;
        private long lastTapAt;
        private final Runnable longPress = () -> {
            longPressed = true;
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            Activity a = Activities.forView(this);
            if (a != null) wandMenu(a);
        };
        private final Runnable singleTap = this::open;

        private void open() {
            Activity activity = Activities.forView(this);
            if (activity == null || mode == null) return;
            if (mode.viewers) ViewerSearch.show(activity);
            else if (mode.story) openStory(activity, mode.username);
            else showReelSheet(activity, mode.username);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            if (!(getParent() instanceof View)) return super.onTouchEvent(e);
            View parent = (View) getParent();
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: {
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startLeft = getLeft();
                    startTop = getTop();
                    dragging = false;
                    longPressed = false;
                    MAIN.postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout());
                    setPressed(true);
                    return true;
                }
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (!dragging && !longPressed && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        MAIN.removeCallbacks(longPress);
                    }
                    if (dragging) {
                        inBar = false;
                        setFlat(false);
                        int size = getWidth();
                        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
                        lp.leftMargin = Math.max(0, Math.min(parent.getWidth() - size, Math.round(startLeft + dx)));
                        lp.topMargin = Math.max(0, Math.min(parent.getHeight() - size, Math.round(startTop + dy)));
                        setLayoutParams(lp);
                    }
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP: {
                    MAIN.removeCallbacks(longPress);
                    setPressed(false);
                    if (dragging) {
                        if (getLayoutParams() instanceof FrameLayout.LayoutParams && parent.getWidth() > 0) {
                            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
                            Config.putString(KEY_WAND_POS, (lp.leftMargin / (float) parent.getWidth()) + ","
                                    + (lp.topMargin / (float) parent.getHeight()));
                        }
                    } else if (!longPressed) {
                        long now = SystemClock.uptimeMillis();
                        if (now - lastTapAt < 300) {
                            // double tap: back to where it started
                            MAIN.removeCallbacks(singleTap);
                            lastTapAt = 0;
                            resetWandPosition();
                            toast(getContext(), "Varinha de volta ao lugar");
                        } else {
                            lastTapAt = now;
                            MAIN.postDelayed(singleTap, 300);
                        }
                    }
                    dragging = false;
                    return true;
                }
                case android.view.MotionEvent.ACTION_CANCEL:
                    MAIN.removeCallbacks(longPress);
                    setPressed(false);
                    dragging = false;
                    return true;
                default:
                    return true;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int size = Settings.dp(getContext(), flat ? 26 : 22);
            int l = (getWidth() - size) / 2;
            int t = (getHeight() - size) / 2;
            Drawable icon = mode != null && mode.viewers && search != null ? search : glyph;
            if (icon != null) {
                icon.setBounds(l, t, l + size, t + size);
                icon.draw(canvas);
            } else {
                canvas.drawLine(l, t + size, l + size, t, fallback);
                canvas.drawCircle(l + size * 0.8f, t + size * 0.2f, size * 0.15f, fallback);
            }
        }
    }

    // --- Sheets ---------------------------------------------------------------

    /** The wand on a story: work out which story is on screen, then open its sheet. */
    private static void openStory(Activity activity, String username) {
        MediaCatalog.Item focus = MediaCatalog.recentStory(90_000L);
        if (focus != null && username != null && focus.username != null
                && !focus.username.equalsIgnoreCase(username)) {
            focus = null;
        }
        if (username == null && focus != null) username = focus.username;
        showStorySheet(activity, username, focus);
    }

    private static void showStorySheet(Activity activity, String username, MediaCatalog.Item focus) {
        List<MediaCatalog.Item> stories = username != null
                ? MediaCatalog.storiesOf(username) : MediaCatalog.recentStories(12);
        if (focus != null) {
            stories.remove(focus);
            stories.add(0, focus);
        }
        String title = username == null ? "Stories" : "Stories de @" + username;
        showItemsSheet(activity, title, stories, true, focus);
    }

    static void showReelSheet(Activity activity, String username) {
        // the reel playing now is the one whose video Instagram fetched last
        MediaCatalog.Item focus = MediaCatalog.recentMedia(90_000L);
        if (focus != null && username != null && focus.username != null
                && !focus.username.equalsIgnoreCase(username)) {
            MediaCatalog.Item own = MediaCatalog.lastShownOf(username);
            focus = own != null ? own : focus;
        }
        if (username == null && focus != null) username = focus.username;
        List<MediaCatalog.Item> reels = username != null
                ? MediaCatalog.postsOf(username, true) : new ArrayList<>();
        if (reels.isEmpty()) reels = MediaCatalog.recentPosts(12, true);
        if (focus != null) {
            reels.remove(focus);
            reels.add(0, focus);
        }
        if (reels.size() > 12) reels = new ArrayList<>(reels.subList(0, 12));
        String title = username == null ? "Reels" : "Reels de @" + username;
        showItemsSheet(activity, title, reels, false, focus);
    }

    /** The Magic sheet: one row per media, with download and mentions. */
    private static void showItemsSheet(final Activity activity, String title, List<MediaCatalog.Item> items,
                                       boolean story, MediaCatalog.Item focus) {
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER, 28f, activity));
        int pad = Settings.dp(activity, 20);
        card.setPadding(pad, pad, pad, Settings.dp(activity, 12));

        TextView heading = new TextView(activity);
        heading.setText("\u2728  " + title);
        Settings.titleLarge(heading);
        heading.setTextColor(Settings.ON_SURFACE);
        card.addView(heading);

        if (story) card.addView(AutoAdvance.switchRow(activity));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollLp.topMargin = Settings.dp(activity, 8);
        card.addView(scroll, scrollLp);

        if (items.isEmpty()) {
            list.addView(note(activity, story
                    ? "Ainda não chegou nenhum story desta conta. Feche e abra o story de novo."
                    : "Ainda não chegou nada desta conta. Role de novo até este vídeo e tente outra vez."));
        }
        int index = 0;
        for (final MediaCatalog.Item item : items) {
            index++;
            list.addView(itemRow(activity, dialog, item, story, item == focus ? 0 : index, item == focus));
        }

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        if (items.size() > 1) {
            actions.addView(textButton(activity, "Baixar tudo", v -> {
                int n = 0;
                for (MediaCatalog.Item item : items) n += downloadAll(activity, item);
                toast(activity, n == 0 ? "Nada para baixar" : "Baixando " + n + " arquivo(s)");
                dialog.dismiss();
            }));
        }
        if (wandEnabled()) {
            actions.addView(textButton(activity, "Esconder varinha", v -> {
                dialog.dismiss();
                hideWand(activity);
            }));
        }
        actions.addView(textButton(activity, "Fechar", v -> dialog.dismiss()));
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = Settings.dp(activity, 8);
        card.addView(actions, actionsLp);

        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(Math.min(activity.getResources().getDisplayMetrics().widthPixels
                    - Settings.dp(activity, 32), Settings.dp(activity, 480)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private static View itemRow(final Activity activity, final Dialog dialog, final MediaCatalog.Item item,
                                boolean story, int index, boolean focus) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        int p = Settings.dp(activity, 12);
        row.setPadding(p, p, p, p);
        row.setBackground(Settings.roundedRect(focus ? Settings.OUTLINE_VARIANT : Settings.SURFACE_CONTAINER_HIGH,
                16f, activity));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = Settings.dp(activity, 8);
        row.setLayoutParams(rowLp);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(activity);
        label.setTextColor(Settings.ON_SURFACE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        label.setText(describe(item, story, index));
        top.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(textButton(activity, "Baixar", v -> {
            int n = downloadAll(activity, item);
            toast(activity, n == 0 ? "Nada para baixar" : "Baixando " + n + " arquivo(s)");
        }));
        row.addView(top);

        if (item.isVideo() && item.children.isEmpty()) row.addView(videoOptions(activity, item));

        if (item.children.size() > 1) {
            TextView pick = new TextView(activity);
            pick.setTextColor(Settings.ON_SURFACE_VARIANT);
            pick.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            pick.setText("Baixar só uma imagem: toque no número");
            pick.setPadding(0, Settings.dp(activity, 6), 0, 0);
            row.addView(pick);
            android.widget.HorizontalScrollView strip = new android.widget.HorizontalScrollView(activity);
            strip.setHorizontalScrollBarEnabled(false);
            LinearLayout numbers = new LinearLayout(activity);
            numbers.setOrientation(LinearLayout.HORIZONTAL);
            int i = 0;
            for (final MediaCatalog.Item child : item.children) {
                final int slide = ++i;
                if (child.username == null) child.username = item.username;
                if (child.code == null) child.code = item.code;
                String text = (child.isVideo() ? "\u25B6 " : "") + slide;
                numbers.addView(textButton(activity, text, v -> {
                    boolean ok = download(activity, child, slide);
                    toast(activity, ok ? "Baixando a imagem " + slide : "Nada para baixar");
                }));
            }
            strip.addView(numbers);
            row.addView(strip);
        }

        Set<String> people = new LinkedHashSet<>(item.mentions);
        people.addAll(item.tagged);
        if (!people.isEmpty()) {
            TextView who = new TextView(activity);
            who.setTextColor(Settings.ON_SURFACE_VARIANT);
            who.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            int count = people.size();
            String kind = item.mentions.isEmpty()
                    ? (count == 1 ? "1 pessoa marcada" : count + " pessoas marcadas")
                    : (count == 1 ? "1 menção" : count + " menções");
            who.setText(kind + " \u00B7 toque no nome para abrir o perfil");
            who.setPadding(0, Settings.dp(activity, 6), 0, 0);
            row.addView(who);
            LinearLayout chips = new LinearLayout(activity);
            chips.setOrientation(LinearLayout.VERTICAL);
            for (final String name : people) {
                TextView chip = new TextView(activity);
                chip.setText("@" + name);
                chip.setTextColor(0xFF4DA3FF);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                chip.setPadding(0, Settings.dp(activity, 6), 0, Settings.dp(activity, 6));
                chip.setOnClickListener(v -> {
                    dialog.dismiss();
                    openProfile(activity, name);
                });
                chips.addView(chip);
            }
            row.addView(chips);
        } else if (story) {
            TextView none = new TextView(activity);
            none.setTextColor(Settings.ON_SURFACE_VARIANT);
            none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            none.setText("Sem menções");
            none.setPadding(0, Settings.dp(activity, 4), 0, 0);
            row.addView(none);
        }
        return row;
    }

    /** Video size buttons and audio only, for a single video. */
    private static View videoOptions(final Activity activity, final MediaCatalog.Item item) {
        android.widget.HorizontalScrollView strip = new android.widget.HorizontalScrollView(activity);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        if (item.qualities.size() > 1) {
            for (final String[] q : item.qualities) {
                buttons.addView(textButton(activity, q[0], v -> {
                    boolean ok = downloadUrl(activity, item, q[1], "_" + q[0], true);
                    toast(activity, ok ? "Baixando o vídeo em " + q[0] : "Nada para baixar");
                }));
            }
        }
        buttons.addView(textButton(activity, "\u266B Só o áudio", v -> downloadAudio(activity, item)));
        strip.addView(buttons);
        strip.setPadding(0, Settings.dp(activity, 4), 0, 0);
        return strip;
    }

    /** The reel's song or sound as its own file, else the sound taken out of the video. */
    private static void downloadAudio(final Activity activity, final MediaCatalog.Item item) {
        if (item.music != null) {
            boolean ok = downloadUrl(activity, item, item.music, "_audio", false);
            toast(activity, ok ? "Baixando o áudio" + (item.musicTitle != null ? ": " + item.musicTitle : "")
                    : "Nada para baixar");
            return;
        }
        if (item.video == null) {
            toast(activity, "Este post não tem áudio");
            return;
        }
        toast(activity, "Baixando o áudio\u2026");
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            String result = AudioExtractor.extract(app, item.video, fileBase(item) + "_audio");
            MAIN.post(() -> toast(app, result));
        }, "HinstaAudio").start();
    }

    static String fileBase(MediaCatalog.Item item) {
        String user = item.username == null ? "instagram" : item.username;
        String id = item.code != null ? item.code : item.pk;
        return (user + "_" + id).replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static boolean downloadUrl(Context context, MediaCatalog.Item item, String url, String suffix, boolean video) {
        String name = fileBase(item) + suffix + (video ? ".mp4" : ".m4a");
        try {
            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(name);
            request.setDescription("Hinsta");
            request.setMimeType(video ? "video/mp4" : "audio/mp4");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(
                    video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC, "Hinsta/" + name);
            dm.enqueue(request);
            return true;
        } catch (Throwable t) {
            toast(context, "Falha ao baixar: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static String describe(MediaCatalog.Item item, boolean story, int index) {
        String kind;
        if (item.type == MediaCatalog.TYPE_CAROUSEL) kind = "Carrossel (" + item.children.size() + ")";
        else kind = item.isVideo() ? "Vídeo" : "Foto";
        StringBuilder sb = new StringBuilder();
        sb.append(story ? (index == 0 ? "Este story" : "Story " + index)
                : (index == 0 ? (item.reel ? "Este reel" : "Este post") : (item.reel ? "Reel" : "Post")))
                .append(" · ").append(kind);
        if (item.takenAt > 0) sb.append(" · ").append(ago(item.takenAt));
        if (item.username != null && (!story || index != 0)) sb.append(" · @").append(item.username);
        return sb.toString();
    }

    private static String ago(long takenAtSeconds) {
        long seconds = System.currentTimeMillis() / 1000 - takenAtSeconds;
        if (seconds < 3600) return "há " + Math.max(1, seconds / 60) + " min";
        if (seconds < 86400) return "há " + seconds / 3600 + " h";
        return "há " + seconds / 86400 + " d";
    }

    private static TextView note(Context context, String text) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setTextColor(Settings.ON_SURFACE_VARIANT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setPadding(0, Settings.dp(context, 12), 0, Settings.dp(context, 12));
        return t;
    }

    private static TextView textButton(Context context, String text, View.OnClickListener onClick) {
        TextView b = new TextView(context);
        b.setText(text);
        b.setTextColor(Settings.ON_SURFACE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        b.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        int h = Settings.dp(context, 14);
        int v = Settings.dp(context, 8);
        b.setPadding(h, v, h, v);
        b.setBackground(Settings.ripple(Settings.RIPPLE, Settings.roundedRect(0x00000000, 20f, context)));
        b.setOnClickListener(onClick);
        return b;
    }

    static void toast(Context context, String text) {
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) { }
    }

    static void openProfile(Context context, String username) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/" + username + "/"));
            intent.setPackage(context.getPackageName());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable t) {
            toast(context, "Não deu para abrir @" + username);
        }
    }

    // --- Downloads ------------------------------------------------------------

    /** Queue every file of {@code item} (each carousel slide); returns how many. */
    static int downloadAll(Context context, MediaCatalog.Item item) {
        if (item == null) return 0;
        int n = 0;
        if (item.children.isEmpty()) {
            if (download(context, item, 0)) n++;
        } else {
            int i = 0;
            for (MediaCatalog.Item child : item.children) {
                if (download(context, child, ++i)) n++;
            }
        }
        return n;
    }

    private static boolean download(Context context, MediaCatalog.Item item, int slide) {
        String url = item.video != null ? item.video : item.image;
        if (url == null) return false;
        boolean video = item.video != null;
        String user = item.username == null ? "instagram" : item.username;
        String id = item.code != null ? item.code : item.pk;
        String name = user + "_" + id + (slide > 0 ? "_" + slide : "") + (video ? ".mp4" : ".jpg");
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        try {
            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(name);
            request.setDescription("Hinsta");
            request.setMimeType(video ? "video/mp4" : "image/jpeg");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(
                    video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES, "Hinsta/" + name);
            dm.enqueue(request);
            return true;
        } catch (Throwable t) {
            toast(context, "Falha ao baixar: " + t.getClass().getSimpleName());
            return false;
        }
    }

    // --- Follow-back badge and favourites ------------------------------------

    static final class FollowBadge {
        private FollowBadge() {}

        static void update(Context context, View window) {
            int barId = Hiders.resolveId(context, "action_bar_layout");
            int rightId = Hiders.resolveId(context, "right_action_bar_buttons");
            if (barId == 0 || rightId == 0) return;
            if (!isOtherProfile(context, window)) {
                removeAll(window, barId, rightId);
                return;
            }
            List<View> bars = new ArrayList<>();
            collect(window, barId, bars);
            Rect r = new Rect();
            for (View bar : bars) {
                if (!bar.isShown() || !bar.getGlobalVisibleRect(r)) continue;
                String user = barUsername(context, bar);
                View right = bar.findViewById(rightId);
                if (!(right instanceof LinearLayout)) continue;
                LinearLayout buttons = (LinearLayout) right;
                BadgeView badge = null;
                View menu = null;
                for (int i = 0; i < buttons.getChildCount(); i++) {
                    View child = buttons.getChildAt(i);
                    if (child instanceof BadgeView) badge = (BadgeView) child;
                    else if (child instanceof ImageView && child.getVisibility() == View.VISIBLE) menu = child;
                }
                if (user == null) {
                    if (badge != null) buttons.removeView(badge);
                    continue;
                }
                Boolean follows = MediaCatalog.followsYou(user);
                if (badge == null) {
                    if (menu == null || menu.getWidth() == 0
                            || !(menu.getLayoutParams() instanceof LinearLayout.LayoutParams)) continue;
                    badge = new BadgeView(context);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            (LinearLayout.LayoutParams) menu.getLayoutParams());
                    lp.width = menu.getWidth();
                    lp.height = menu.getHeight();
                    buttons.addView(badge, buttons.indexOfChild(menu), lp);
                }
                badge.set(user, follows, menu);
            }
        }

        private static boolean isOtherProfile(Context context, View window) {
            for (String name : new String[] {"profile_header_follow_button",
                    "profile_header_user_action_follow_button", "profile_header_actions_top_row"}) {
                int id = Hiders.resolveId(context, name);
                if (id == 0) continue;
                List<View> found = new ArrayList<>();
                collect(window, id, found);
                for (View v : found) {
                    if (v.isShown()) {
                        int create = Hiders.resolveId(context, "profile_header_create_button");
                        View own = create == 0 ? null : window.findViewById(create);
                        return own == null || !own.isShown();
                    }
                }
            }
            return false;
        }

        private static void removeAll(View window, int barId, int rightId) {
            List<View> bars = new ArrayList<>();
            collect(window, barId, bars);
            for (View bar : bars) {
                View right = bar.findViewById(rightId);
                if (!(right instanceof ViewGroup)) continue;
                ViewGroup g = (ViewGroup) right;
                for (int i = g.getChildCount() - 1; i >= 0; i--) {
                    if (g.getChildAt(i) instanceof BadgeView) g.removeViewAt(i);
                }
            }
        }

        private static String barUsername(Context context, View bar) {
            for (String name : new String[] {"action_bar_title", "action_bar_large_title",
                    "action_bar_textview_title", "action_bar_title_textview", "action_bar_large_title_auto_size"}) {
                int id = Hiders.resolveId(context, name);
                if (id == 0) continue;
                View v = bar.findViewById(id);
                if (v instanceof TextView && v.isShown()) {
                    String user = cleanUser(((TextView) v).getText());
                    if (user != null) return user;
                }
            }
            List<TextView> texts = new ArrayList<>();
            collectTexts(bar, texts, 0);
            for (TextView t : texts) {
                if (!t.isShown()) continue;
                String user = cleanUser(t.getText());
                if (user != null && MediaCatalog.followsYou(user) != null) return user;
            }
            return null;
        }
    }

    static final class BadgeView extends View {
        private String user;
        private Boolean follows;
        private int tint = Color.WHITE;
        private final Drawable person;
        private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint star = new Paint(Paint.ANTI_ALIAS_FLAG);

        BadgeView(Context context) {
            super(context);
            person = Settings.igIcon(context, Color.WHITE, "instagram_user_pano_outline_24", "instagram_user_outline_24");
            mark.setColor(Color.WHITE);
            mark.setStyle(Paint.Style.STROKE);
            mark.setStrokeCap(Paint.Cap.ROUND);
            mark.setStrokeWidth(Settings.dp(context, 1.6f));
            star.setColor(0xFFFFC83D);
            setClickable(true);
            setBackground(Settings.ripple(0x33808080, null));
            setOnClickListener(v -> onTap());
        }

        void set(String user, Boolean follows, View menu) {
            if (TextUtils.equals(this.user, user) && follows == this.follows) return;
            this.user = user;
            this.follows = follows;
            if (menu instanceof ImageView && ((ImageView) menu).getImageTintList() != null) {
                tint = ((ImageView) menu).getImageTintList().getDefaultColor();
            } else {
                int night = getResources().getConfiguration().uiMode
                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
                tint = night == android.content.res.Configuration.UI_MODE_NIGHT_NO ? Color.BLACK : Color.WHITE;
            }
            if (person != null) person.setTint(tint);
            setContentDescription(follows == null ? "Não sei se segue você"
                    : follows ? "Segue você de volta" : "Não segue você de volta");
            invalidate();
        }

        private void onTap() {
            if (user == null) return;
            Context context = getContext();
            String state = follows == null ? "Ainda não sei se @" + user + " segue você"
                    : follows ? "@" + user + " segue você de volta" : "@" + user + " não segue você de volta";
            boolean fav = Favorites.contains(user);
            Activity activity = Activities.forView(this);
            if (activity == null) return;
            Settings.showConfirm(activity, state,
                    fav ? "Está nos favoritos do Hinsta." : "Quer guardar nos favoritos do Hinsta?",
                    fav ? "Remover dos favoritos" : "\u2605 Favoritar",
                    Settings.PRIMARY, Settings.ON_PRIMARY,
                    () -> {
                        if (fav) Favorites.remove(user);
                        else Favorites.add(user);
                        toast(context, fav ? "Removido dos favoritos" : "Adicionado aos favoritos");
                        invalidate();
                    });
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (user == null) return;
            Context c = getContext();
            int size = Settings.dp(c, 24);
            int l = (getWidth() - size) / 2;
            int t = (getHeight() - size) / 2;
            if (person != null) {
                person.setBounds(l, t, l + size, t + size);
                person.draw(canvas);
            }
            float r = size * 0.26f;
            float cx = l + size - r * 0.6f;
            float cy = t + size - r * 0.6f;
            if (follows != null) {
                dot.setColor(follows ? GREEN : RED);
                canvas.drawCircle(cx, cy, r, dot);
                float k = r * 0.5f;
                if (follows) {
                    canvas.drawLine(cx - k, cy, cx - k * 0.2f, cy + k * 0.7f, mark);
                    canvas.drawLine(cx - k * 0.2f, cy + k * 0.7f, cx + k, cy - k * 0.6f, mark);
                } else {
                    canvas.drawLine(cx - k, cy - k, cx + k, cy + k, mark);
                    canvas.drawLine(cx - k, cy + k, cx + k, cy - k, mark);
                }
            }
            if (Favorites.contains(user)) {
                canvas.drawCircle(l + r * 0.5f, t + r * 0.5f, r * 0.55f, star);
            }
        }
    }

    /** Hinsta's own list of favourite accounts, kept in Hinsta's preferences. */
    static final class Favorites {
        private Favorites() {}

        static List<String> all() {
            List<String> out = new ArrayList<>();
            String raw = Config.getString(KEY_FAVORITES, "");
            if (raw == null || raw.isEmpty()) return out;
            for (String s : raw.split(",")) {
                if (!s.isEmpty() && !out.contains(s)) out.add(s);
            }
            return out;
        }

        static boolean contains(String user) {
            return user != null && all().contains(user.toLowerCase(Locale.ROOT));
        }

        static void add(String user) {
            List<String> list = all();
            String key = user.toLowerCase(Locale.ROOT);
            if (!list.contains(key)) list.add(key);
            Config.putString(KEY_FAVORITES, TextUtils.join(",", list));
        }

        static void remove(String user) {
            List<String> list = all();
            list.remove(user.toLowerCase(Locale.ROOT));
            Config.putString(KEY_FAVORITES, TextUtils.join(",", list));
        }
    }
}
