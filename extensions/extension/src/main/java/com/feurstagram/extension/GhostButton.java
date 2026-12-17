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

    private static final class Keeper implements ViewTreeObserver.OnGlobalLayoutListener,
            ViewTreeObserver.OnPreDrawListener {
        private final WeakReference<ViewGroup> root;
        private long last;
        private GhostView overlay;
        private WeakReference<View> overlayHeart = new WeakReference<>(null);

        Keeper(ViewGroup root) {
            this.root = new WeakReference<>(root);
            try { root.getViewTreeObserver().addOnPreDrawListener(this); } catch (Throwable ignored) { }
        }

        @Override
        public boolean onPreDraw() {
            try { placeOverlay(); } catch (Throwable ignored) { }
            return true;
        }

        @Override
        public void onGlobalLayout() {
            long now = SystemClock.uptimeMillis();
            if (now - last < 150) return;
            last = now;
            try {
                ViewGroup scope = root.get();
                if (scope == null) return;
                View window = scope.getRootView();
                if (window == null) return;
                View heart = findHeart(scope.getContext(), window);
                if (heart == null || !enabled()) {
                    removeInline(window);
                    hideOverlay();
                    return;
                }
                if (insertInline(scope.getContext(), heart)) {
                    hideOverlay();
                } else {
                    showOverlay(scope.getContext(), window, heart);
                }
            } catch (Throwable ignored) {
                // no ghost rather than no Instagram
            }
        }

        /** The Home header's notifications heart: by its id, else by its description. */
        private View findHeart(Context context, View window) {
            int top = window.getHeight() / 4;
            int heartId = Hiders.resolveId(context, "notification");
            if (heartId != 0) {
                List<View> hearts = new ArrayList<>();
                MagicTools.collect(window, heartId, hearts);
                for (View h : hearts) if (inHeader(h, top)) return h;
            }
            int containerId = Hiders.resolveId(context, "action_bar_buttons_container_right");
            if (containerId != 0) {
                List<View> rows = new ArrayList<>();
                MagicTools.collect(window, containerId, rows);
                for (View r : rows) {
                    View h = byDescription(r, 0);
                    if (h != null && inHeader(h, top)) return h;
                }
            }
            return null;
        }

        private static boolean inHeader(View v, int maxTop) {
            if (v == null || !v.isShown() || v.getWidth() <= 0) return false;
            int[] at = new int[2];
            v.getLocationInWindow(at);
            return at[1] >= 0 && at[1] < maxTop;
        }

        private static View byDescription(View v, int depth) {
            if (v == null || depth > 8) return null;
            CharSequence d = v.getContentDescription();
            if (d != null) {
                String s = d.toString().toLowerCase(java.util.Locale.ROOT);
                if (s.contains("notifica") || s.contains("notification") || s.contains("atividade")
                        || s.contains("activity")) {
                    return v;
                }
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View f = byDescription(g.getChildAt(i), depth + 1);
                    if (f != null) return f;
                }
            }
            return null;
        }

        /** Put the ghost in the heart's own row, right before it, when that row is a horizontal LinearLayout. */
        private boolean insertInline(Context context, View heart) {
            View item = heart;
            for (int depth = 0; depth < 4 && item != null; depth++) {
                if (item.getParent() instanceof LinearLayout) {
                    LinearLayout row = (LinearLayout) item.getParent();
                    ViewGroup.LayoutParams rowLp = row.getLayoutParams();
                    boolean grows = rowLp == null || rowLp.width == ViewGroup.LayoutParams.WRAP_CONTENT;
                    if (row.getOrientation() == LinearLayout.HORIZONTAL && grows) {
                        for (int i = 0; i < row.getChildCount(); i++) {
                            if (row.getChildAt(i) instanceof GhostView) return true;
                        }
                        int w = item.getWidth() > 0 ? item.getWidth() : Settings.dp(context, 44);
                        int h = item.getHeight() > 0 ? item.getHeight() : Settings.dp(context, 44);
                        GhostView ghost = new GhostView(context, tintOf(heart));
                        LinearLayout.LayoutParams lp = item.getLayoutParams() instanceof LinearLayout.LayoutParams
                                ? new LinearLayout.LayoutParams((LinearLayout.LayoutParams) item.getLayoutParams())
                                : new LinearLayout.LayoutParams(w, h);
                        lp.width = w;
                        lp.height = h;
                        lp.weight = 0;
                        row.addView(ghost, row.indexOfChild(item), lp);
                        VIEWS.add(new WeakReference<>(ghost));
                        return true;
                    }
                }
                item = item.getParent() instanceof View ? (View) item.getParent() : null;
            }
            return false;
        }

        private void removeInline(View window) {
            List<View> found = new ArrayList<>();
            collectGhosts(window, found, 0);
            for (View g : found) {
                if (g != overlay && g.getParent() instanceof ViewGroup) ((ViewGroup) g.getParent()).removeView(g);
            }
        }

        private void collectGhosts(View v, List<View> out, int depth) {
            if (depth > 30) return;
            if (v instanceof GhostView) out.add(v);
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) collectGhosts(g.getChildAt(i), out, depth + 1);
            }
        }

        /** Any other layout: float the ghost over the header, just left of the heart. */
        private void showOverlay(Context context, View window, View heart) {
            if (!(window instanceof android.widget.FrameLayout)) return;
            android.widget.FrameLayout decor = (android.widget.FrameLayout) window;
            if (overlay == null || overlay.getParent() != decor) {
                if (overlay != null && overlay.getParent() instanceof ViewGroup) {
                    ((ViewGroup) overlay.getParent()).removeView(overlay);
                }
                overlay = new GhostView(context, tintOf(heart));
                int size = heart.getHeight() > 0 ? heart.getHeight() : Settings.dp(context, 44);
                android.widget.FrameLayout.LayoutParams lp =
                        new android.widget.FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
                decor.addView(overlay, lp);
                VIEWS.add(new WeakReference<>(overlay));
            }
            overlayHeart = new WeakReference<>(heart);
            placeOverlay();
        }

        private void placeOverlay() {
            if (overlay == null) return;
            View heart = overlayHeart.get();
            if (heart == null || !heart.isShown() || !enabled()) {
                if (overlay.getVisibility() != View.GONE) overlay.setVisibility(View.GONE);
                return;
            }
            int[] at = new int[2];
            heart.getLocationInWindow(at);
            android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) overlay.getLayoutParams();
            int size = heart.getHeight() > 0 ? heart.getHeight() : lp.height;
            int left = at[0] - size;
            int top = at[1];
            if (lp.leftMargin != left || lp.topMargin != top || lp.width != size) {
                lp.leftMargin = left;
                lp.topMargin = top;
                lp.width = size;
                lp.height = size;
                overlay.setLayoutParams(lp);
            }
            if (overlay.getVisibility() != View.VISIBLE) overlay.setVisibility(View.VISIBLE);
        }

        private void hideOverlay() {
            overlayHeart = new WeakReference<>(null);
            if (overlay != null && overlay.getVisibility() != View.GONE) overlay.setVisibility(View.GONE);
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
