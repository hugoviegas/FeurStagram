package com.feurstagram.extension;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * A ghost next to the notifications heart in the Home header. A tap opens a small
 * popup with the three ghost-mode switches (story views, DM read receipts, typing
 * indicator), the same preferences as Settings > Privacy > Ghost mode. A green dot
 * on the ghost says at least one of them is on.
 */
final class GhostButton {

    private GhostButton() {}

    static final String KEY_SHOW = "ghost_header_button";
    static final String[] KEYS = {"ghost_story_views", "ghost_dm_seen", "ghost_typing"};
    private static final String[] LABELS = {"Ocultar visualização dos stories",
            "Ocultar visto nas DMs", "Ocultar \u201cdigitando\u2026\u201d"};
    private static final int GREEN = 0xFF2EBD59;

    private static final List<WeakReference<GhostView>> VIEWS = new ArrayList<>();

    static boolean enabled() { return Config.getBlocked(KEY_SHOW, true); }

    static int activeCount() {
        int n = 0;
        for (String k : KEYS) if (Config.getBlocked(k, false)) n++;
        return n;
    }

    static void install(ViewGroup root) {
        if (root == null) return;
        try {
            root.getViewTreeObserver().addOnGlobalLayoutListener(new Keeper(root));
        } catch (Throwable ignored) { }
    }

    private static void refresh() {
        for (int i = VIEWS.size() - 1; i >= 0; i--) {
            GhostView v = VIEWS.get(i).get();
            if (v == null) VIEWS.remove(i);
            else v.invalidate();
        }
    }

    private static final class Keeper implements ViewTreeObserver.OnGlobalLayoutListener {
        private final WeakReference<ViewGroup> root;
        private long last;

        Keeper(ViewGroup root) { this.root = new WeakReference<>(root); }

        @Override
        public void onGlobalLayout() {
            long now = SystemClock.uptimeMillis();
            if (now - last < 150) return;
            last = now;
            try {
                ViewGroup scope = root.get();
                if (scope == null) return;
                Context context = scope.getContext();
                View window = scope.getRootView();
                int containerId = Hiders.resolveId(context, "action_bar_buttons_container_right");
                int heartId = Hiders.resolveId(context, "notification");
                if (window == null || containerId == 0 || heartId == 0) return;
                List<View> containers = new ArrayList<>();
                MagicTools.collect(window, containerId, containers);
                for (View c : containers) {
                    if (!(c instanceof LinearLayout)) continue;
                    LinearLayout row = (LinearLayout) c;
                    View heart = row.findViewById(heartId);
                    // Only the Home header holds the heart.
                    if (heart == null || heart.getParent() != row) continue;
                    GhostView ghost = null;
                    for (int i = 0; i < row.getChildCount(); i++) {
                        if (row.getChildAt(i) instanceof GhostView) ghost = (GhostView) row.getChildAt(i);
                    }
                    if (!enabled()) {
                        if (ghost != null) row.removeView(ghost);
                        continue;
                    }
                    if (ghost != null) continue;
                    View model = heart.getVisibility() == View.VISIBLE && heart.getWidth() > 0 ? heart : null;
                    if (model == null) {
                        for (int i = 0; i < row.getChildCount(); i++) {
                            View ch = row.getChildAt(i);
                            if (ch.getVisibility() == View.VISIBLE && ch.getWidth() > 0) { model = ch; break; }
                        }
                    }
                    if (model == null || !(model.getLayoutParams() instanceof LinearLayout.LayoutParams)) continue;
                    ghost = new GhostView(context, tintOf(model));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            (LinearLayout.LayoutParams) model.getLayoutParams());
                    lp.width = model.getWidth();
                    lp.height = model.getHeight();
                    row.addView(ghost, row.indexOfChild(heart), lp);
                    VIEWS.add(new WeakReference<>(ghost));
                }
            } catch (Throwable ignored) {
                // no ghost rather than no Instagram
            }
        }
    }

    private static int tintOf(View model) {
        View probe = model;
        if (!(probe instanceof ImageView) && probe instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) probe;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (g.getChildAt(i) instanceof ImageView) { probe = g.getChildAt(i); break; }
            }
        }
        if (probe instanceof ImageView) {
            ColorStateList tint = ((ImageView) probe).getImageTintList();
            if (tint != null) return tint.getDefaultColor();
        }
        int night = model.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_NO ? Color.BLACK : Color.WHITE;
    }

    static void showPopup(Context from) {
        Activity activity = Activities.forContext(from);
        if (activity == null) return;
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER, 28f, activity));
        int pad = Settings.dp(activity, 20);
        card.setPadding(pad, pad, pad, Settings.dp(activity, 12));

        TextView title = new TextView(activity);
        title.setText("\uD83D\uDC7B  Modo fantasma");
        Settings.titleLarge(title);
        title.setTextColor(Settings.ON_SURFACE);
        card.addView(title);

        for (int i = 0; i < KEYS.length; i++) {
            final String key = KEYS[i];
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Settings.dp(activity, 12), 0, Settings.dp(activity, 12));
            TextView label = new TextView(activity);
            label.setText(LABELS[i]);
            label.setTextColor(Settings.ON_SURFACE);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final ExpressiveSwitch toggle = new ExpressiveSwitch(activity);
            toggle.setChecked(Config.getBlocked(key, false));
            toggle.setContentDescription(LABELS[i]);
            toggle.setOnCheckedChangeListener((btn, on) -> {
                Config.setBlocked(key, on);
                refresh();
            });
            row.addView(toggle);
            row.setOnClickListener(v -> toggle.toggle());
            card.addView(row);
        }

        TextView close = new TextView(activity);
        close.setText("Fechar");
        close.setTextColor(Settings.ON_SURFACE);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        int h = Settings.dp(activity, 14);
        int v = Settings.dp(activity, 8);
        close.setPadding(h, v, h, v);
        close.setOnClickListener(x -> dialog.dismiss());
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END);
        actions.addView(close);
        card.addView(actions);

        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(Math.min(activity.getResources().getDisplayMetrics().widthPixels
                    - Settings.dp(activity, 32), Settings.dp(activity, 420)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    static final class GhostView extends View {
        private final Drawable glyph;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF arc = new RectF();

        GhostView(Context context, int tint) {
            super(context);
            glyph = Settings.igIcon(context, tint, "threads_icons_cotton_ghost_outline_24");
            stroke.setColor(tint);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setStrokeWidth(Settings.dp(context, 2));
            dot.setColor(GREEN);
            setClickable(true);
            setFocusable(true);
            setContentDescription("Modo fantasma");
            setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), null, null));
            setOnClickListener(v -> showPopup(v.getContext()));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int size = Settings.dp(getContext(), 24);
            int l = (getWidth() - size) / 2;
            int t = (getHeight() - size) / 2;
            if (glyph != null) {
                glyph.setBounds(l, t, l + size, t + size);
                glyph.draw(canvas);
            } else {
                float u = size / 24f;
                path.reset();
                arc.set(l + 5 * u, t + 3 * u, l + 19 * u, t + 17 * u);
                path.moveTo(l + 5 * u, t + 10 * u);
                path.arcTo(arc, 180, 180);
                path.lineTo(l + 19 * u, t + 21 * u);
                path.lineTo(l + 16.5f * u, t + 19 * u);
                path.lineTo(l + 14 * u, t + 21 * u);
                path.lineTo(l + 12 * u, t + 19 * u);
                path.lineTo(l + 10 * u, t + 21 * u);
                path.lineTo(l + 7.5f * u, t + 19 * u);
                path.lineTo(l + 5 * u, t + 21 * u);
                path.close();
                canvas.drawPath(path, stroke);
                canvas.drawCircle(l + 9.5f * u, t + 10 * u, 1.1f * u, stroke);
                canvas.drawCircle(l + 14.5f * u, t + 10 * u, 1.1f * u, stroke);
            }
            if (activeCount() > 0) {
                float r = size * 0.15f;
                canvas.drawCircle(l + size - r * 0.5f, t + r * 0.5f, r, dot);
            }
        }
    }
}
