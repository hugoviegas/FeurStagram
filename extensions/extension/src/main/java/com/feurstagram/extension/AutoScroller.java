package com.feurstagram.extension;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;

import java.lang.ref.WeakReference;

/**
 * Scrolls one of Instagram's own lists slowly, a screen at a time, so Instagram loads
 * the next page the same way it does when you scroll by hand. Nothing is requested
 * by Hinsta itself: it only moves the list, waits between moves, rests now and then,
 * and stops for a while when Instagram answers that it wants things slower.
 */
final class AutoScroller {

    interface Job {
        /** How many entries have been loaded so far. */
        int loaded();
        /** True once everything is in. */
        boolean done();
        /** Progress or state changed; also called once when it stops. */
        void onUpdate(AutoScroller scroller);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile AutoScroller throttleTarget;

    final long stepMs;
    final int restEvery;
    final long restMs;
    private final WeakReference<View> list;
    private final Job job;

    boolean running;
    boolean finished;
    boolean stuck;
    long pausedUntil;
    private int steps;
    private int idleSteps;
    private int lastLoaded = -1;
    private long backoffMs = 5 * 60 * 1000L;

    AutoScroller(View list, Job job, long stepMs, int restEvery, long restMs) {
        this.list = new WeakReference<>(list);
        this.job = job;
        this.stepMs = stepMs;
        this.restEvery = restEvery;
        this.restMs = restMs;
    }

    void start() {
        if (running) return;
        running = true;
        finished = false;
        stuck = false;
        throttleTarget = this;
        MAIN.removeCallbacks(tick);
        MAIN.postDelayed(tick, 600);
        job.onUpdate(this);
    }

    void stop() {
        running = false;
        MAIN.removeCallbacks(tick);
        if (throttleTarget == this) throttleTarget = null;
        View v = list.get();
        if (v != null) v.setKeepScreenOn(false);
        job.onUpdate(this);
    }

    boolean paused() {
        return pausedUntil > SystemClock.uptimeMillis();
    }

    long pauseLeftMs() {
        return Math.max(0, pausedUntil - SystemClock.uptimeMillis());
    }

    /** Instagram refused or limited a list request: wait, longer each time. */
    static void onThrottled() {
        AutoScroller s = throttleTarget;
        if (s == null || !s.running) return;
        MAIN.post(() -> {
            s.pausedUntil = SystemClock.uptimeMillis() + s.backoffMs;
            s.backoffMs = Math.min(s.backoffMs * 2, 60 * 60 * 1000L);
            MAIN.removeCallbacks(s.tick);
            MAIN.postDelayed(s.tick, s.pauseLeftMs() + 1000);
            s.job.onUpdate(s);
        });
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            View v = list.get();
            if (v == null || !v.isAttachedToWindow()) {
                running = false;
                if (throttleTarget == AutoScroller.this) throttleTarget = null;
                job.onUpdate(AutoScroller.this);
                return;
            }
            v.setKeepScreenOn(true);
            if (job.done()) {
                finished = true;
                stop();
                return;
            }
            if (paused()) {
                MAIN.postDelayed(this, pauseLeftMs() + 1000);
                job.onUpdate(AutoScroller.this);
                return;
            }
            int loaded = job.loaded();
            if (loaded == lastLoaded && !v.canScrollVertically(1)) {
                idleSteps++;
            } else {
                idleSteps = 0;
            }
            lastLoaded = loaded;
            if (idleSteps >= 8) {
                // the list stopped growing and cannot move: Instagram has nothing more to give
                stuck = true;
                stop();
                return;
            }
            scroll(v);
            steps++;
            long delay = stepMs;
            if (restEvery > 0 && steps % restEvery == 0) delay += restMs;
            MAIN.postDelayed(this, delay);
            job.onUpdate(AutoScroller.this);
        }
    };

    private static void scroll(View v) {
        int by = Math.max(200, (int) (v.getHeight() * 0.85f));
        try {
            if (v instanceof AbsListView) {
                ((AbsListView) v).scrollListBy(by);
            } else {
                // RecyclerView and NestedScrollView move their content on scrollBy
                v.scrollBy(0, by);
            }
        } catch (Throwable ignored) { }
    }

    /** The biggest vertically scrollable list on screen, preferring one that holds {@code rowId}. */
    static View findList(View window, int rowId) {
        View[] best = {null};
        long[] bestArea = {0};
        find(window, rowId, best, bestArea, 0);
        return best[0];
    }

    private static void find(View v, int rowId, View[] best, long[] bestArea, int depth) {
        if (v == null || depth > 60 || !v.isShown()) return;
        boolean list = v instanceof AbsListView || v.getClass().getName().contains("RecyclerView");
        if (list && (v.canScrollVertically(1) || v.canScrollVertically(-1) || v.getHeight() > 0)) {
            long area = (long) v.getWidth() * v.getHeight();
            if (rowId != 0 && v.findViewById(rowId) != null) area *= 4;
            if (area > bestArea[0]) {
                bestArea[0] = area;
                best[0] = v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) find(g.getChildAt(i), rowId, best, bestArea, depth + 1);
        }
    }
}
