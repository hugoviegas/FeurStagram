package com.feurstagram.extension;

import android.app.Activity;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/** A small rounded label floating near the top of the screen, for long jobs and shortcuts. */
final class StatusPill {

    private final WeakReference<TextView> view;

    private StatusPill(TextView view) {
        this.view = new WeakReference<>(view);
    }

    static StatusPill show(Activity activity, String text, View.OnClickListener onTap) {
        return show(activity, text, onTap, 0);
    }

    /** {@code topOffsetDp} is added below the status bar. */
    static StatusPill show(Activity activity, String text, View.OnClickListener onTap, int topOffsetDp) {
        try {
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof FrameLayout)) return new StatusPill(null);
            TextView t = new TextView(activity);
            t.setText(text);
            t.setTextColor(Color.WHITE);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            int h = Settings.dp(activity, 16);
            int v = Settings.dp(activity, 10);
            t.setPadding(h, v, h, v);
            t.setGravity(Gravity.CENTER);
            t.setBackground(Settings.roundedRect(0xE6262626, 22f, activity));
            t.setElevation(Settings.dp(activity, 6));
            t.setMaxWidth(activity.getResources().getDisplayMetrics().widthPixels - Settings.dp(activity, 48));
            if (onTap != null) t.setOnClickListener(onTap);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = Settings.statusBarHeight(activity) + Settings.dp(activity, 56 + topOffsetDp);
            ((FrameLayout) decor).addView(t, lp);
            return new StatusPill(t);
        } catch (Throwable e) {
            return new StatusPill(null);
        }
    }

    void setText(String text) {
        TextView t = view.get();
        if (t != null) t.setText(text);
    }

    boolean isShowing() {
        TextView t = view.get();
        return t != null && t.getParent() != null;
    }

    void bringToFront() {
        TextView t = view.get();
        if (t != null) t.bringToFront();
    }

    void remove() {
        TextView t = view.get();
        if (t != null && t.getParent() instanceof ViewGroup) ((ViewGroup) t.getParent()).removeView(t);
    }
}
