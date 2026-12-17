package com.feurstagram.extension;

import android.app.Activity;
import android.view.WindowManager;

/**
 * "Always full screen in Reels". Once you turn on Instagram's own full screen mode in
 * Reels (long-press a video, then Full screen), swiping to the next video normally
 * turns it off. With this switch on, Instagram is told to stay in full screen when it
 * would leave because of a swipe; tapping out of full screen still works as before.
 */
public final class AlwaysFullscreen {

    private AlwaysFullscreen() {}

    static final String KEY = "magic_reels_always_fullscreen";

    /** Instagram also turns the window's secure flag back off when it leaves full screen. */
    private static volatile boolean held;

    static boolean enabled() {
        return Config.getBlocked(KEY, true);
    }

    /** Called with each argument of Instagram's "leave full screen" method; true keeps full screen. */
    public static boolean keep(Object source) {
        try {
            if (!(source instanceof Enum) || !enabled()) return false;
            String name = ((Enum<?>) source).name();
            if (name.contains("SWIPE")) {
                held = true;
                return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** Off the Reels viewer, undo what a skipped exit would have undone. */
    static void leftReels(Activity activity) {
        if (!held || activity == null) return;
        held = false;
        try {
            activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } catch (Throwable ignored) { }
    }
}
