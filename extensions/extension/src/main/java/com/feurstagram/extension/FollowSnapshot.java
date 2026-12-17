package com.feurstagram.extension;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Save your own followers and following lists on the phone and compare them later:
 * who stopped following you and who is new. Hinsta makes no requests of its own:
 * it scrolls Instagram's own list slowly, reads what Instagram loads, waits when
 * Instagram asks it to, and keeps what it has read so nothing is lost on a pause.
 */
final class FollowSnapshot {

    private FollowSnapshot() {}

    static final String KEY = "magic_follow_snapshot";
    private static final String KEY_SELF = "self_user_id";

    static boolean enabled() { return Config.getBlocked(KEY, true); }

    private static StatusPill pill;
    private static AutoScroller scroller;
    private static String jobKey;
    private static final Map<String, String> collected = Collections.synchronizedMap(new LinkedHashMap<>());

    // --- Spotting your own followers / following screen ----------------------------

    /** Called on each layout of the main window. */
    static void update(Activity activity, View window) {
        if (scroller != null && scroller.running) return;
        if (!enabled()) {
            hidePill();
            return;
        }
        Target t = target(activity, window);
        if (t == null) {
            hidePill();
            return;
        }
        if (pill != null && pill.isShowing()) {
            pill.setText(pillText(t));
            pill.bringToFront();
            return;
        }
        pill = StatusPill.show(activity, pillText(t), v -> openPanel(activity), 48);
    }

    private static String pillText(Target t) {
        return t.followers ? "\uD83D\uDCCB  Salvar e comparar seguidores" : "\uD83D\uDCCB  Salvar e comparar quem você segue";
    }

    private static void hidePill() {
        if (pill != null) pill.remove();
        pill = null;
    }

    static final class Target {
        final String ownerId;
        final boolean followers;
        final View list;
        Target(String ownerId, boolean followers, View list) {
            this.ownerId = ownerId;
            this.followers = followers;
            this.list = list;
        }
    }

    /** Your own followers or following list, if it is the one on screen. */
    private static Target target(Context context, View window) {
        List<MediaCatalog.FollowList> lists = MediaCatalog.followLists();
        MediaCatalog.FollowList latest = null;
        for (MediaCatalog.FollowList l : lists) {
            if (latest == null || l.updated > latest.updated) latest = l;
        }
        if (latest == null || android.os.SystemClock.uptimeMillis() - latest.updated > 10 * 60 * 1000L) return null;
        int remove = countButtons(window, "remover", "remove");
        int following = countButtons(window, "seguindo", "following");
        String self = Config.getString(KEY_SELF, "");
        if (latest.followers && remove >= 2) {
            // only your own followers list has a Remove button on each row
            if (!latest.ownerId.equals(self)) Config.putString(KEY_SELF, latest.ownerId);
            self = latest.ownerId;
        }
        if (self == null || self.isEmpty() || !latest.ownerId.equals(self)) return null;
        boolean followers;
        if (remove >= 2) followers = true;
        else if (following >= 3) followers = false;
        else return null;
        // the tab on screen is the one whose list Instagram loaded last
        if (latest.followers != followers) return null;
        int rowId = Hiders.resolveId(context, "follow_list_username");
        View list = AutoScroller.findList(window, rowId);
        if (list == null) return null;
        return new Target(self, followers, list);
    }

    private static int countButtons(View window, String... labels) {
        List<TextView> texts = new ArrayList<>();
        collectTexts(window, texts, 0);
        int n = 0;
        Rect r = new Rect();
        for (TextView t : texts) {
            CharSequence cs = t.getText();
            if (cs == null || cs.length() > 20 || !t.isShown() || !t.getGlobalVisibleRect(r)) continue;
            String s = cs.toString().trim().toLowerCase(Locale.ROOT);
            for (String l : labels) if (s.equals(l)) n++;
        }
        return n;
    }

    private static void collectTexts(View view, List<TextView> out, int depth) {
        if (depth > 50 || out.size() > 600) return;
        if (view instanceof TextView) out.add((TextView) view);
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) collectTexts(g.getChildAt(i), out, depth + 1);
        }
    }

    // --- The panel -------------------------------------------------------------------

    private static void openPanel(final Activity activity) {
        final Target t = target(activity, activity.getWindow().getDecorView());
        if (t == null) {
            MagicTools.toast(activity, "Abra a lista dos seus seguidores ou de quem você segue");
            return;
        }
        final String kind = t.followers ? "followers" : "following";
        final String noun = t.followers ? "seguidores" : "pessoas que você segue";
        final int expected = MediaCatalog.expectedCount(t.ownerId, t.followers);
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER, 28f, activity));
        int pad = Settings.dp(activity, 20);
        card.setPadding(pad, pad, pad, Settings.dp(activity, 12));

        TextView heading = new TextView(activity);
        heading.setText(t.followers ? "\uD83D\uDCCB  Seus seguidores" : "\uD83D\uDCCB  Quem você segue");
        Settings.titleLarge(heading);
        heading.setTextColor(Settings.ON_SURFACE);
        card.addView(heading);

        List<File> saved = snapshots(activity, t.ownerId, kind, true);
        StringBuilder info = new StringBuilder();
        if (saved.isEmpty()) {
            info.append("Nenhuma lista salva ainda. Salve agora e de novo daqui a alguns dias para ver quem deixou de seguir e quem é novo.");
        } else {
            Snapshot last = read(saved.get(0));
            info.append("Última lista salva: ").append(last.users.size()).append(" ").append(noun)
                    .append(", em ").append(date(last.time)).append(".");
        }
        info.append("\n\nO Hinsta rola a lista do próprio Instagram devagar, com pausas, e lê o que ele carrega. ")
                .append("Deixe o app aberto nesta tela até terminar. Se o Instagram pedir calma, o Hinsta espera e continua sozinho.");
        if (expected > 100_000) {
            info.append("\n\nAtenção: com mais de 100 mil, é provável que não dê para salvar a lista inteira.");
        } else if (expected > 5_000) {
            info.append("\n\nAtenção: com ").append(expected).append(" ").append(noun)
                    .append(", pode levar horas com o app aberto nesta tela.");
        } else if (expected > 0) {
            int minutes = Math.max(1, expected / 120);
            info.append("\n\nCom ").append(expected).append(" ").append(noun).append(", deve levar uns ")
                    .append(minutes).append(" min.");
        }
        card.addView(note(activity, info.toString()));

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setGravity(Gravity.END);
        actions.addView(button(activity, "Salvar a lista agora", v -> {
            dialog.dismiss();
            start(activity, t, expected);
        }));
        if (saved.size() >= 2) {
            actions.addView(button(activity, "Comparar as duas últimas", v -> {
                dialog.dismiss();
                compare(activity, read(saved.get(1)), read(saved.get(0)), noun);
            }));
        }
        actions.addView(button(activity, "Fechar", v -> dialog.dismiss()));
        card.addView(actions);
        show(activity, dialog, card);
    }

    // --- The slow scroll ---------------------------------------------------------------

    private static void start(final Activity activity, final Target t, final int expected) {
        hidePill();
        final String kind = t.followers ? "followers" : "following";
        String key = t.ownerId + ":" + kind;
        if (!key.equals(jobKey)) {
            collected.clear();
            // pick up a list left half done earlier
            File partial = partialFile(activity, t.ownerId, kind);
            if (partial.exists()) collected.putAll(read(partial).users);
        }
        jobKey = key;
        final String noun = t.followers ? "seguidores" : "seguindo";
        pill = StatusPill.show(activity, "Salvando " + noun + "\u2026  \u00B7  toque para parar", v -> {
            if (scroller != null) scroller.stop();
        }, 48);
        final int[] lastSaved = {collected.size()};
        scroller = new AutoScroller(t.list, new AutoScroller.Job() {
            private MediaCatalog.FollowList list() {
                for (MediaCatalog.FollowList l : MediaCatalog.followLists()) {
                    if (l.ownerId.equals(t.ownerId) && l.followers == t.followers) return l;
                }
                return null;
            }
            private void merge() {
                MediaCatalog.FollowList l = list();
                if (l == null) return;
                synchronized (l.users) { collected.putAll(l.users); }
            }
            @Override public int loaded() {
                merge();
                return collected.size();
            }
            @Override public boolean done() {
                MediaCatalog.FollowList l = list();
                return (l != null && l.reachedEnd) || (expected > 0 && collected.size() >= expected);
            }
            @Override public void onUpdate(AutoScroller s) {
                merge();
                int n = collected.size();
                if (n - lastSaved[0] >= 100) {
                    write(partialFile(activity, t.ownerId, kind), collected, false);
                    lastSaved[0] = n;
                }
                String of = expected > 0 ? n + " de " + expected : String.valueOf(n);
                if (s.running) {
                    if (pill != null) {
                        pill.setText(s.paused()
                                ? "O Instagram pediu calma. Continuo em " + (s.pauseLeftMs() / 60000 + 1)
                                + " min (" + of + ")  \u00B7  toque para parar"
                                : "Salvando " + noun + ": " + of + "  \u00B7  toque para parar");
                    }
                    return;
                }
                hidePill();
                scroller = null;
                finish(activity, t, expected, s.finished || done());
            }
        }, 4000, 15, 20000);
        scroller.start();
    }

    private static void finish(Activity activity, Target t, int expected, boolean complete) {
        String kind = t.followers ? "followers" : "following";
        String noun = t.followers ? "seguidores" : "pessoas que você segue";
        Map<String, String> users;
        synchronized (collected) { users = new LinkedHashMap<>(collected); }
        if (!complete && expected > 0 && users.size() >= expected * 0.98) complete = true;
        if (!complete) {
            write(partialFile(activity, t.ownerId, kind), users, false);
            MagicTools.toast(activity, "Parei em " + users.size() + (expected > 0 ? " de " + expected : "")
                    + ". O que já li está guardado: toque em Salvar de novo para continuar.");
            return;
        }
        File dir = dir(activity);
        File out = new File(dir, t.ownerId + "_" + kind + "_" + System.currentTimeMillis() + ".txt");
        write(out, users, true);
        partialFile(activity, t.ownerId, kind).delete();
        collected.clear();
        jobKey = null;
        List<File> saved = snapshots(activity, t.ownerId, kind, true);
        if (saved.size() >= 2) {
            compare(activity, read(saved.get(1)), read(saved.get(0)), noun);
        } else {
            MagicTools.toast(activity, "Lista salva: " + users.size() + " " + noun
                    + ". Salve de novo outro dia para comparar.");
        }
    }

    // --- Compare ---------------------------------------------------------------------

    private static void compare(final Activity activity, Snapshot before, Snapshot now, String noun) {
        List<String> gone = new ArrayList<>();
        List<String> added = new ArrayList<>();
        for (String u : before.users.keySet()) if (!now.users.containsKey(u)) gone.add(u);
        for (String u : now.users.keySet()) if (!before.users.containsKey(u)) added.add(u);

        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Settings.roundedRect(Settings.SURFACE_CONTAINER, 28f, activity));
        int pad = Settings.dp(activity, 20);
        card.setPadding(pad, pad, pad, Settings.dp(activity, 12));
        TextView heading = new TextView(activity);
        heading.setText("\uD83D\uDCCB  O que mudou");
        Settings.titleLarge(heading);
        heading.setTextColor(Settings.ON_SURFACE);
        card.addView(heading);
        card.addView(note(activity, "De " + date(before.time) + " (" + before.users.size() + ") para "
                + date(now.time) + " (" + now.users.size() + " " + noun + ")."));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        boolean followers = noun.startsWith("seguidores");
        section(activity, dialog, list, followers ? "Deixaram de seguir você" : "Você deixou de seguir", gone, before);
        section(activity, dialog, list, followers ? "Novos seguidores" : "Começou a seguir", added, now);
        card.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.min(Settings.dp(activity, 420), activity.getResources().getDisplayMetrics().heightPixels / 2)));
        card.addView(button(activity, "Fechar", v -> dialog.dismiss()));
        show(activity, dialog, card);
    }

    private static void section(Activity activity, Dialog dialog, LinearLayout list, String title,
                                List<String> users, Snapshot names) {
        TextView h = new TextView(activity);
        h.setText(title + " (" + users.size() + ")");
        h.setTextColor(Settings.ON_SURFACE);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        h.setPadding(0, Settings.dp(activity, 12), 0, Settings.dp(activity, 4));
        list.addView(h);
        if (users.isEmpty()) {
            list.addView(note(activity, "Ninguém"));
            return;
        }
        for (final String u : users) {
            TextView row = new TextView(activity);
            String full = names.users.get(u);
            row.setText("@" + u + (full != null && !full.isEmpty() ? "  \u00B7  " + full : ""));
            row.setTextColor(0xFF4DA3FF);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            row.setPadding(0, Settings.dp(activity, 6), 0, Settings.dp(activity, 6));
            row.setOnClickListener(v -> {
                dialog.dismiss();
                MagicTools.openProfile(activity, u);
            });
            list.addView(row);
        }
    }

    // --- Files -----------------------------------------------------------------------

    static final class Snapshot {
        long time;
        boolean complete;
        final Map<String, String> users = new LinkedHashMap<>();
    }

    private static File dir(Context context) {
        File d = new File(context.getFilesDir(), "hinsta_followers");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File partialFile(Context context, String owner, String kind) {
        return new File(dir(context), owner + "_" + kind + "_partial.txt");
    }

    /** Complete snapshots, newest first. */
    private static List<File> snapshots(Context context, String owner, String kind, boolean completeOnly) {
        File[] files = dir(context).listFiles();
        List<File> out = new ArrayList<>();
        if (files == null) return out;
        String prefix = owner + "_" + kind + "_";
        for (File f : files) {
            String n = f.getName();
            if (!n.startsWith(prefix) || n.contains("partial")) continue;
            out.add(f);
        }
        Collections.sort(out, (a, b) -> b.getName().compareTo(a.getName()));
        return out;
    }

    private static void write(File f, Map<String, String> users, boolean complete) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write("#time=" + System.currentTimeMillis() + ";complete=" + complete + "\n");
            synchronized (users) {
                for (Map.Entry<String, String> e : users.entrySet()) {
                    String full = e.getValue() == null ? "" : e.getValue().replace('\n', ' ').replace('\t', ' ');
                    w.write(e.getKey() + "\t" + full + "\n");
                }
            }
        } catch (Throwable ignored) { }
    }

    private static Snapshot read(File f) {
        Snapshot s = new Snapshot();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#")) {
                    for (String part : line.substring(1).split(";")) {
                        if (part.startsWith("time=")) s.time = Long.parseLong(part.substring(5));
                        if (part.startsWith("complete=")) s.complete = Boolean.parseBoolean(part.substring(9));
                    }
                    continue;
                }
                int tab = line.indexOf('\t');
                if (tab > 0) s.users.put(line.substring(0, tab), line.substring(tab + 1));
                else if (!line.isEmpty()) s.users.put(line, "");
            }
        } catch (Throwable ignored) { }
        return s;
    }

    private static String date(long time) {
        return new SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(new Date(time));
    }

    // --- Small views -------------------------------------------------------------------

    private static TextView note(Context context, String text) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setTextColor(Settings.ON_SURFACE_VARIANT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setPadding(0, Settings.dp(context, 10), 0, Settings.dp(context, 10));
        return t;
    }

    private static TextView button(Context context, String text, View.OnClickListener onClick) {
        TextView b = new TextView(context);
        b.setText(text);
        b.setTextColor(Settings.ON_SURFACE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        b.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        int h = Settings.dp(context, 14);
        int v = Settings.dp(context, 10);
        b.setPadding(h, v, h, v);
        b.setGravity(Gravity.END);
        b.setBackground(Settings.ripple(Settings.RIPPLE, Settings.roundedRect(0x00000000, 20f, context)));
        b.setOnClickListener(onClick);
        return b;
    }

    private static void show(Activity activity, Dialog dialog, View card) {
        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(Math.min(activity.getResources().getDisplayMetrics().widthPixels
                    - Settings.dp(activity, 32), Settings.dp(activity, 480)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }
}
