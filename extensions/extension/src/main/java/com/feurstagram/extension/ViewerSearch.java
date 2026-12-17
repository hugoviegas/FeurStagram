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

    private static Map<String, String> known(int[] total) {
        Map<String, String> all = new LinkedHashMap<>();
        MediaCatalog.Item story = MediaCatalog.recentStory(30 * 60 * 1000L);
        MediaCatalog.Viewers v = MediaCatalog.viewersOf(story == null ? null : story.pk);
        if (v != null) {
            synchronized (v.users) { all.putAll(v.users); }
            total[0] = v.total;
        }
        for (Map.Entry<String, String> e : ON_SCREEN.entrySet()) {
            if (!all.containsKey(e.getKey())) all.put(e.getKey(), e.getValue());
        }
        return all;
    }

    static void show(final Activity activity) {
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
        inputLp.topMargin = Settings.dp(activity, 12);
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
                ViewGroup.LayoutParams.MATCH_PARENT, Settings.dp(activity, 260)));

        final Runnable update = () -> render(activity, dialog, input.getText().toString(), summary, results);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { update.run(); }
        });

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
                    - Settings.dp(activity, 32), Settings.dp(activity, 440)), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        update.run();
        dialog.show();
        input.requestFocus();
    }

    private static void render(Activity activity, Dialog dialog, String raw, TextView summary, LinearLayout results) {
        int[] total = {-1};
        Map<String, String> all = known(total);
        String q = raw.trim().toLowerCase(Locale.ROOT);
        if (q.startsWith("@")) q = q.substring(1);
        String loaded = all.size() + (total[0] > all.size() ? " de " + total[0] : "");
        results.removeAllViews();
        if (all.isEmpty()) {
            summary.setText("Ainda não carregou ninguém. Abra a lista de quem viu e role um pouco.");
            return;
        }
        int matches = 0;
        for (Map.Entry<String, String> e : all.entrySet()) {
            String user = e.getKey();
            String full = e.getValue() == null ? "" : e.getValue();
            if (!q.isEmpty() && !user.contains(q) && !full.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (++matches > 50) continue;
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
            summary.setText("Viram: " + loaded + " carregados. Digite para procurar.");
        } else if (matches > 0) {
            summary.setText(matches == 1 ? "Viu seu story:" : matches + " pessoas encontradas, todas viram:");
        } else {
            boolean complete = total[0] >= 0 && all.size() >= total[0];
            summary.setText(complete
                    ? "\u2717  \u201c" + raw.trim() + "\u201d não viu seu story."
                    : "\u2717  \u201c" + raw.trim() + "\u201d não está entre os " + loaded
                    + " que carregaram. Role a lista até o fim para ter certeza.");
        }
    }
}
