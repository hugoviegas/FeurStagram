package com.feurstagram.extension;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Search the viewers of your own story by name or @handle. Names come from the
 * viewer list Instagram downloaded and from the rows shown on screen, so the search
 * covers everyone the list has loaded so far.
 */
final class ViewerSearch {

    private ViewerSearch() {}

    /** Usernames seen in viewer-list rows during the current visit, lower case to full name. */
    private static final Map<String, String> ON_SCREEN = new LinkedHashMap<>();
    private static long lastSeenAt;

    /** True when a story viewer list is on screen; also records the rows it shows. */
    static boolean scan(Context context, View window) {
        int rowId = Hiders.resolveId(context, "story_viewers_list_interaction_username");
        int dividerId = Hiders.resolveId(context, "reel_dashboard_viewer_list_divider");
        int spinnerId = Hiders.resolveId(context, "viewers_list_loading_spinner");
        boolean found = false;
        List<View> rows = new ArrayList<>();
        if (rowId != 0) MagicTools.collect(window, rowId, rows);
        long now = SystemClock.uptimeMillis();
        for (View v : rows) {
            if (!v.isShown()) continue;
            found = true;
            if (v instanceof TextView) {
                String name = MagicTools.cleanUser(((TextView) v).getText());
                if (name != null) {
                    if (now - lastSeenAt > 5 * 60 * 1000L) ON_SCREEN.clear();
                    ON_SCREEN.put(name.toLowerCase(Locale.ROOT), "");
                }
            }
        }
        if (!found) {
            for (int id : new int[]{dividerId, spinnerId}) {
                if (id == 0) continue;
                List<View> list = new ArrayList<>();
                MagicTools.collect(window, id, list);
                for (View v : list) if (v.isShown()) { found = true; break; }
                if (found) break;
            }
        }
        if (found) lastSeenAt = now;
        return found;
    }

    /** The story whose viewers the search shows; null means the list Instagram loaded last. */
    private static String selectedPk;
    private static AutoScroller loader;
    private static StatusPill loaderPill;

    private static MediaCatalog.Viewers selected() {
        if (selectedPk != null) {
            MediaCatalog.Viewers v = MediaCatalog.viewersOf(selectedPk);
            if (v != null && selectedPk.equals(v.mediaPk)) return v;
        }
        return MediaCatalog.latestViewers(30 * 60 * 1000L);
    }

    private static Map<String, String> known(int[] total) {
        Map<String, String> all = new LinkedHashMap<>();
        MediaCatalog.Viewers v = selected();
        if (v != null) {
            synchronized (v.users) { all.putAll(v.users); }
            total[0] = v.total;
            return all;
        }
        all.putAll(ON_SCREEN);
        return all;
    }

    /** Your stories with a loaded viewer list, oldest first, so they read Story 1, 2, 3. */
    private static List<MediaCatalog.Viewers> stories() {
        List<MediaCatalog.Viewers> list = MediaCatalog.recentViewerLists(6 * 60 * 60 * 1000L);
        java.util.Collections.sort(list, (a, b) -> {
            MediaCatalog.Item ia = MediaCatalog.byPk(a.mediaPk);
            MediaCatalog.Item ib = MediaCatalog.byPk(b.mediaPk);
            long ta = ia == null ? 0 : ia.takenAt;
            long tb = ib == null ? 0 : ib.takenAt;
            if (ta != tb) return Long.compare(ta, tb);
            return a.mediaPk.compareTo(b.mediaPk);
        });
        return list;
    }

    private static String label(MediaCatalog.Viewers v, int index) {
        MediaCatalog.Item item = MediaCatalog.byPk(v.mediaPk);
        StringBuilder sb = new StringBuilder("Story ").append(index);
        if (item != null && item.takenAt > 0) {
            java.text.DateFormat f = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT);
            sb.append(" \u00B7 ").append(f.format(new java.util.Date(item.takenAt * 1000L)));
        }
        int n = v.users.size();
        sb.append(" \u00B7 ").append(n);
        if (v.total > n) sb.append("/").append(v.total);
        return sb.toString();
    }

    static void show(final Activity activity) {
        selectedPk = null;
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER, 28f, activity));
        int pad = Settings.dp(activity, 20);
        card.setPadding(pad, pad, pad, Settings.dp(activity, 12));

        TextView title = new TextView(activity);
        title.setText("Quem viu seu story");
        Settings.titleLarge(title);
        title.setTextColor(Settings.ON_SURFACE);
        card.addView(title);

        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout chips = new LinearLayout(activity);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chipScroll.addView(chips);
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.topMargin = Settings.dp(activity, 10);
        card.addView(chipScroll, chipLp);

        final EditText input = new EditText(activity);
        input.setHint("Nome ou @");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTextColor(Settings.ON_SURFACE);
        input.setHintTextColor(Settings.ON_SURFACE_VARIANT);
        int ip = Settings.dp(activity, 14);
        input.setPadding(ip, ip, ip, ip);
        input.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER_HIGH, 16f, activity));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.topMargin = Settings.dp(activity, 10);
        card.addView(input, inputLp);

        final TextView summary = new TextView(activity);
        summary.setTextColor(Settings.ON_SURFACE_VARIANT);
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        summary.setPadding(0, Settings.dp(activity, 10), 0, Settings.dp(activity, 4));
        card.addView(summary);

        ScrollView scroll = new ScrollView(activity);
        final LinearLayout results = new LinearLayout(activity);
        results.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(results);
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Settings.dp(activity, 240)));

        final Runnable[] update = new Runnable[1];
        update[0] = () -> {
            renderChips(activity, chips, update[0]);
            render(activity, dialog, input.getText().toString(), summary, results);
        };
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { update[0].run(); }
        });

        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END);
        actions.addView(button(activity, "Carregar todos", x -> loadAll(activity, dialog, update[0])));
        actions.addView(button(activity, "Fechar", x -> dialog.dismiss()));
        card.addView(actions);

        // the list keeps growing while you scroll Instagram's own list: show it as it comes
        final Runnable live = () -> { if (dialog.isShowing()) update[0].run(); };
        MediaCatalog.addChangeListener(live);
        dialog.setOnDismissListener(d -> MediaCatalog.removeChangeListener(live));

        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(Math.min(activity.getResources().getDisplayMetrics().widthPixels
                    - Settings.dp(activity, 32), Settings.dp(activity, 440)), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        update[0].run();
        dialog.show();
        input.requestFocus();
    }

    private static TextView button(Context context, String text, View.OnClickListener onClick) {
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

    private static void renderChips(Activity activity, LinearLayout chips, Runnable update) {
        chips.removeAllViews();
        List<MediaCatalog.Viewers> list = stories();
        if (list.size() < 2) {
            ((View) chips.getParent()).setVisibility(View.GONE);
            return;
        }
        ((View) chips.getParent()).setVisibility(View.VISIBLE);
        MediaCatalog.Viewers current = selected();
        int i = 0;
        for (final MediaCatalog.Viewers v : list) {
            i++;
            boolean on = current != null && current.mediaPk.equals(v.mediaPk);
            TextView chip = new TextView(activity);
            chip.setText(label(v, i));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            chip.setTextColor(on ? 0xFF000000 : Settings.ON_SURFACE);
            int h = Settings.dp(activity, 12);
            int p = Settings.dp(activity, 7);
            chip.setPadding(h, p, h, p);
            chip.setBackground(Settings.roundedRect(on ? 0xFFFFFFFF : Settings.SURFACE_CONTAINER_HIGH, 16f, activity));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Settings.dp(activity, 8);
            chip.setOnClickListener(x -> {
                selectedPk = v.mediaPk;
                update.run();
            });
            chips.addView(chip, lp);
        }
    }

    /**
     * Scroll Instagram's viewer list to the end, a screen every second and a half, so it
     * downloads every page; the search fills in as pages arrive.
     */
    private static void loadAll(final Activity activity, final Dialog dialog, final Runnable update) {
        final View window = activity.getWindow().getDecorView();
        int rowId = Hiders.resolveId(activity, "story_viewers_list_interaction_username");
        View list = AutoScroller.findList(window, rowId);
        if (list == null) {
            MagicTools.toast(activity, "Abra a lista de quem viu o story primeiro");
            return;
        }
        // the list on screen is the story whose viewers Instagram loaded last
        selectedPk = null;
        final MediaCatalog.Viewers target = MediaCatalog.latestViewers(30 * 60 * 1000L);
        if (target != null && target.total >= 0 && target.users.size() >= target.total) {
            MagicTools.toast(activity, "A lista deste story já está completa");
            return;
        }
        if (loader != null) loader.stop();
        if (loaderPill != null) loaderPill.remove();
        dialog.hide();
        loaderPill = StatusPill.show(activity, "Carregando quem viu\u2026  \u00B7  toque para parar", x -> {
            if (loader != null) loader.stop();
        });
        loader = new AutoScroller(list, new AutoScroller.Job() {
            @Override public int loaded() {
                MediaCatalog.Viewers v = selected();
                return v == null ? 0 : v.users.size();
            }
            @Override public boolean done() {
                MediaCatalog.Viewers v = selected();
                return v != null && v.total >= 0 && v.users.size() >= v.total;
            }
            @Override public void onUpdate(AutoScroller s) {
                MediaCatalog.Viewers v = selected();
                int n = v == null ? 0 : v.users.size();
                String of = v != null && v.total > 0 ? n + " de " + v.total : String.valueOf(n);
                if (s.running) {
                    if (loaderPill != null) {
                        loaderPill.setText(s.paused()
                                ? "O Instagram pediu calma. Continuo em " + (s.pauseLeftMs() / 60000 + 1) + " min  \u00B7  toque para parar"
                                : "Carregando quem viu: " + of + "  \u00B7  toque para parar");
                    }
                    return;
                }
                if (loaderPill != null) loaderPill.remove();
                loaderPill = null;
                loader = null;
                if (!activity.isFinishing()) {
                    try {
                        dialog.show();
                        update.run();
                    } catch (Throwable ignored) { }
                }
            }
        }, 1500, 12, 6000);
        loader.start();
    }

    private static void render(Activity activity, Dialog dialog, String raw, TextView summary, LinearLayout results) {
        int[] total = {-1};
        Map<String, String> all = known(total);
        String q = raw.trim().toLowerCase(Locale.ROOT);
        if (q.startsWith("@")) q = q.substring(1);
        String loaded = all.size() + (total[0] > all.size() ? " de " + total[0] : "");
        results.removeAllViews();
        if (all.isEmpty()) {
            summary.setText("Ainda não carregou ninguém. Abra a lista de quem viu e toque em Carregar todos.");
            return;
        }
        boolean complete = total[0] >= 0 && all.size() >= total[0];
        int matches = 0;
        for (Map.Entry<String, String> e : all.entrySet()) {
            String user = e.getKey();
            String full = e.getValue() == null ? "" : e.getValue();
            if (!q.isEmpty() && !user.contains(q) && !full.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (++matches > 100) continue;
            final String name = user;
            TextView row = new TextView(activity);
            row.setText("\u2713  @" + user + (full.isEmpty() ? "" : "  \u00B7  " + full));
            row.setTextColor(Settings.ON_SURFACE);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            row.setPadding(0, Settings.dp(activity, 8), 0, Settings.dp(activity, 8));
            row.setOnClickListener(v -> {
                dialog.dismiss();
                MagicTools.openProfile(activity, name);
            });
            results.addView(row);
        }
        if (q.isEmpty()) {
            summary.setText(complete
                    ? "Viram: " + loaded + ", lista completa. Digite para procurar."
                    : "Viram: " + loaded + " carregados. Toque em Carregar todos para ter a lista inteira.");
        } else if (matches > 0) {
            summary.setText(matches == 1 ? "Viu este story:" : matches + " pessoas encontradas, todas viram este story:");
        } else {
            summary.setText(complete
                    ? "\u2717  \u201c" + raw.trim() + "\u201d não viu este story."
                    : "\u2717  \u201c" + raw.trim() + "\u201d não está entre os " + loaded
                    + " que carregaram. Toque em Carregar todos para ter certeza.");
        }
    }
}
