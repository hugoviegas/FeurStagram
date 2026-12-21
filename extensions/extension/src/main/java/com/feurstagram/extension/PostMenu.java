package com.feurstagram.extension;

import android.app.Activity;
import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Magic in a post's options menu. When Instagram's "..." or share sheet is open, a
 * small "Magic" label floats above it; a tap opens the Magic sheet for that post:
 * download all, download one picture of a carousel, and the tagged people.
 */
final class PostMenu {

    private PostMenu() {}

    static final String KEY = "magic_post_menu";

    static boolean enabled() { return Config.getBlocked(KEY, true); }

    private static final String[] OPTION_LABELS = {
            "copiar link", "copy link", "sobre esta conta", "about this account", "denunciar", "report",
            "não tenho interesse", "not interested", "adicionar aos favoritos", "add to favorites",
            "deixar de seguir", "unfollow", "ocultar", "hide", "por que você está vendo esta publicação",
            "why you're seeing this post", "qr code", "salvar", "save", "remix", "compartilhar", "share",
            "ir para a publicação", "go to post", "fixar", "pin",
    };

    private static StatusPill pill;
    private static float touchYAtOpen = -1;
    private static WeakReference<View> copyRow = new WeakReference<>(null);

    // --- Where the last tap landed, to know which post's "..." was pressed -------

    private static volatile float lastDownY = -1;
    private static volatile long lastDownAt;

    static void track(Activity activity) {
        try {
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof android.widget.FrameLayout)) return;
            View spy = new View(activity) {
                @Override
                public boolean onTouchEvent(MotionEvent e) {
                    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        lastDownY = e.getRawY();
                        lastDownAt = SystemClock.uptimeMillis();
                    }
                    return false; // the tap goes on to Instagram untouched
                }
            };
            spy.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            spy.setWillNotDraw(true);
            ((android.widget.FrameLayout) decor).addView(spy, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable ignored) {
            // without it the post is found from the screen alone
        }
    }

    private static int found;

    // --- The floating label ------------------------------------------------------

    /** Show or hide the Magic label for the options sheet on screen. */
    static void update(Activity activity, View window) {
        if (activity == null || window == null) return;
        if (!enabled()) {
            hide();
            return;
        }
        found = 0;
        View link = null;
        List<TextView> texts = new ArrayList<>();
        collectTexts(window, texts, 0);
        int height = window.getHeight();
        Rect r = new Rect();
        for (TextView t : texts) {
            if (!t.isShown() || !t.getGlobalVisibleRect(r) || r.top < height / 4) continue;
            CharSequence cs = t.getText();
            if (cs == null || cs.length() > 60) continue;
            String s = cs.toString().trim().toLowerCase(Locale.ROOT);
            for (String label : OPTION_LABELS) {
                if (s.equals(label)) {
                    found++;
                    if (label.equals("copiar link") || label.equals("copy link")) link = t;
                    break;
                }
            }
        }
        if (found < 3) {
            hide();
            return;
        }
        copyRow = new WeakReference<>(link);
        if (pill != null && pill.isShowing()) {
            pill.bringToFront();
            return;
        }
        // the tap that opened the sheet is the last one before it appeared
        touchYAtOpen = SystemClock.uptimeMillis() - lastDownAt < 4000 ? lastDownY : -1;
        pill = StatusPill.show(activity, "\u2728  Magic: baixar e ver marcações", v -> open(activity), 0);
    }

    private static void hide() {
        if (pill != null) pill.remove();
        pill = null;
    }

    private static void open(Activity activity) {
        hide();
        View window = activity.getWindow().getDecorView();
        if (MagicTools.reelsOnScreen(activity, window)) {
            MediaCatalog.Item playing = MediaCatalog.recentMedia(90_000L);
            if (playing != null) {
                MagicTools.showPostSheet(activity, playing);
                return;
            }
            View link = copyRow.get();
            if (link != null && MagicTools.clickCopyLink(link)) return;
            MagicTools.toast(activity, "Não achei este reel. Deixe ele tocar um pouco e tente de novo.");
            return;
        }
        String user = postOwnerAt(activity, window, touchYAtOpen);
        MediaCatalog.Item item = user == null ? null : MediaCatalog.lastShownOf(user);
        if (item == null && user != null) {
            List<MediaCatalog.Item> posts = MediaCatalog.postsOf(user, false);
            if (!posts.isEmpty()) item = posts.get(0);
        }
        if (item == null) {
            MediaCatalog.Item shown = MediaCatalog.recentMedia(20_000L);
            if (shown != null && (user == null || user.equalsIgnoreCase(shown.username))) item = shown;
        }
        if (item != null) {
            MagicTools.showPostSheet(activity, item);
            return;
        }
        View link = copyRow.get();
        if (link != null && MagicTools.clickCopyLink(link)) return;
        MagicTools.toast(activity, "Não achei este post. Role até ele de novo e tente outra vez.");
    }

    /** The feed post whose header sits closest above {@code y}, else the one most on screen. */
    private static String postOwnerAt(Context context, View window, float y) {
        int nameId = Hiders.resolveId(context, "row_feed_photo_profile_name");
        if (nameId == 0) return null;
        List<View> names = new ArrayList<>();
        MagicTools.collect(window, nameId, names);
        String best = null;
        int bestTop = Integer.MIN_VALUE;
        String fallback = null;
        int fallbackTop = Integer.MAX_VALUE;
        int[] at = new int[2];
        for (View v : names) {
            if (!(v instanceof TextView) || !v.isShown()) continue;
            String user = MagicTools.cleanUser(((TextView) v).getText());
            if (user == null) continue;
            v.getLocationOnScreen(at);
            int top = at[1];
            if (y >= 0 && top <= y + v.getHeight() && top > bestTop) {
                bestTop = top;
                best = user;
            }
            if (top >= 0 && top < fallbackTop) {
                fallbackTop = top;
                fallback = user;
            }
        }
        return best != null ? best : fallback;
    }

    private static void collectTexts(View view, List<TextView> out, int depth) {
        if (depth > 50 || out.size() > 400) return;
        if (view instanceof TextView) out.add((TextView) view);
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) collectTexts(g.getChildAt(i), out, depth + 1);
        }
    }
}
