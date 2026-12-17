package com.feurstagram.extension;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * "Don't auto-advance stories": when on, a story stays on screen when its time
 * runs out, until you tap to go on. The patch passes the answer of Instagram's
 * own "should this story autoplay" check through {@link #allowAutoplay(boolean)},
 * which says no while the switch is on, as Instagram's internal
 * disable_story_autoplay setting does.
 */
public final class AutoAdvance {

    private AutoAdvance() {}

    static final String KEY = "magic_no_auto_advance";

    static boolean blocked() { return Config.getBlocked(KEY, false); }

    /** Called by the patched story code with its own answer. */
    public static boolean allowAutoplay(boolean original) {
        try {
            return original && !blocked();
        } catch (Throwable t) {
            return original;
        }
    }

    /** The on/off row shown at the top of the story wand. */
    static View switchRow(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = Settings.dp(context, 12);
        row.setPadding(p, Settings.dp(context, 8), p, Settings.dp(context, 8));
        row.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER_HIGH, 16f, context));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(context);
        label.setText("Não avançar sozinho");
        label.setTextColor(Settings.ON_SURFACE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        texts.addView(label);
        TextView sub = new TextView(context);
        sub.setText("O story fica parado no fim até você tocar");
        sub.setTextColor(Settings.ON_SURFACE_VARIANT);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        texts.addView(sub);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final ExpressiveSwitch toggle = new ExpressiveSwitch(context);
        toggle.setChecked(blocked());
        toggle.setContentDescription("Não avançar sozinho");
        toggle.setOnCheckedChangeListener((b, on) -> Config.setBlocked(KEY, on));
        row.addView(toggle);
        row.setOnClickListener(v -> toggle.toggle());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Settings.dp(context, 12);
        row.setLayoutParams(lp);
        return row;
    }
}
