package org.scamguard.kids;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Click-through full-screen layer that paints solid patches over words flagged as bad language.
 * Patch rectangles are in real-screen pixels, the same space as the captured frames.
 */
final class WordBlurOverlay {
    static final class Patch {
        final Rect rect;
        /** Other words on the same line; seeing them again proves the covered word is still there. */
        final Set<String> context;
        long lastSeen;
        /** Capture time of the frame in which the text around the cover changed without scrolling, or 0. */
        long suspectAt;
        /** True once the cover travelled with a scrolling list; it then keeps travelling, even off screen. */
        boolean inList;
        /** Full reads in a row that did not find the line this cover belongs to. */
        int misses;
        Patch(Rect rect, Set<String> context, long now) { this.rect = rect; this.context = context; this.lastSeen = now; }
    }

    private static final class Move {
        final long frameNs;
        final ScrollTracker.Motion motion;
        Move(long frameNs, ScrollTracker.Motion motion) { this.frameNs = frameNs; this.motion = motion; }
    }

    /** A frame reaches us, and our redraw reaches the screen, about this much after the text itself moved. */
    private static final float LAG_MS = 125;
    private static final int MAX_TRAIL = 420;

    private final Context context;
    private final WindowManager windowManager;
    private final List<Patch> patches = new ArrayList<>();
    private PatchView view;
    private int width, height;
    private final ArrayDeque<Move> moves = new ArrayDeque<>();
    private int listTop = -1, listBottom = -1, trail;
    private long lastMoveNs;
    private final Runnable settle = () -> { trail = 0; if (view != null) view.invalidate(); };

    WordBlurOverlay(Context context) {
        this.context = context.getApplicationContext();
        this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    }

    /** Main thread, once per captured frame that changed: moves the covers along with the text. */
    void onMotion(ScrollTracker.Motion motion, long frameNs) {
        moves.addLast(new Move(frameNs, motion));
        while (frameNs - moves.peekFirst().frameNs > 6_000_000_000L) moves.removeFirst();
        if (motion.kind == ScrollTracker.Kind.SCROLL) {
            if (motion.list) { listTop = motion.top; listBottom = motion.bottom; }
            float gapMs = (frameNs - lastMoveNs) / 1e6f;
            gapMs = gapMs > 100 ? 16 : Math.max(8, gapMs); // the first step after a rest took one screen refresh
            trail = Math.max(-MAX_TRAIL, Math.min(MAX_TRAIL, Math.round(motion.dy * LAG_MS / gapMs)));
            lastMoveNs = frameNs;
        }
        if (patches.isEmpty()) return;
        for (Patch patch : patches) apply(patch, motion, frameNs);
        if (motion.kind == ScrollTracker.Kind.SCROLL && view != null) {
            view.invalidate();
            view.removeCallbacks(settle);
            view.postDelayed(settle, 90);
        }
    }

    private void apply(Patch patch, ScrollTracker.Motion motion, long frameNs) {
        int middle = patch.rect.centerY(), line = patch.rect.height();
        if (motion.kind == ScrollTracker.Kind.SCROLL) {
            // A sliding notification also "scrolls"; a cover only follows movement of the list it belongs to.
            if (patch.inList && motion.list || middle >= motion.top && middle <= motion.bottom) {
                patch.inList = motion.list;
                patch.rect.offset(0, motion.dy);
            }
        } else if (motion.kind == ScrollTracker.Kind.SCENE && patch.suspectAt == 0
                // A cover being drawn or settling also changes the picture; that says nothing about the text.
                && !(motion.top >= patch.rect.top - MAX_TRAIL && motion.bottom <= patch.rect.bottom + MAX_TRAIL)
                && patch.rect.bottom + line >= motion.top && patch.rect.top - line <= motion.bottom
                && motion.changed(patch.rect.top, patch.rect.bottom)) {
            patch.suspectAt = frameNs;
        }
    }

    /** Moves something read from an older frame to where it is on the screen now. */
    Patch toNow(Patch patch, long frameNs) {
        for (Move move : moves) if (move.frameNs > frameNs) apply(patch, move.motion, move.frameNs);
        return patch;
    }

    /** Main thread: new bad words plus the ordinary lines from one OCR pass over the frame captured at frameNs. */
    void onRead(List<Patch> found, List<Patch> lines, int judgeFrom, int judgeTo, long frameNs, int screenWidth, int screenHeight) {
        long now = SystemClock.elapsedRealtime();
        for (Patch line : lines) toNow(line, frameNs);
        for (Patch fresh : found) {
            toNow(fresh, frameNs);
            Iterator<Patch> old = patches.iterator();
            while (old.hasNext()) {
                Patch patch = old.next();
                int shared = Math.min(patch.rect.right, fresh.rect.right) - Math.max(patch.rect.left, fresh.rect.left);
                // The word was readable, so a cover of the same line was misplaced: the new position replaces it.
                if (shared * 10 > 7 * Math.max(patch.rect.width(), fresh.rect.width())
                        && Math.abs(patch.rect.centerY() - fresh.rect.centerY()) < 3 * fresh.rect.height()
                        && (Rect.intersects(patch.rect, fresh.rect) || patch.context.equals(fresh.context))) old.remove();
            }
            patches.add(fresh);
        }
        Iterator<Patch> all = patches.iterator();
        while (all.hasNext()) {
            Patch patch = all.next();
            if (patch.lastSeen == 0) { patch.lastSeen = now; continue; }
            boolean known = false;
            // Only rows that were just read completely say anything about a cover that was not confirmed.
            boolean full = patch.rect.centerY() >= judgeFrom && patch.rect.centerY() < judgeTo;
            for (Patch line : lines)
                if (line.rect.top <= patch.rect.centerY() && line.rect.bottom >= patch.rect.centerY() && sameLine(patch, line)) { known = true; break; }
            boolean visible = patch.rect.top >= 0 && patch.rect.bottom <= screenHeight && !outsideList(patch.rect)
                    && (!patch.inList || patch.rect.top >= listTop + patch.rect.height() && patch.rect.bottom <= listBottom - patch.rect.height());
            if (known) { patch.lastSeen = now; patch.suspectAt = 0; patch.misses = 0; }
            // The line is not where the cover is: it slipped (the real word was found again above) or the text is gone.
            else if (full && visible && !patch.context.isEmpty() && ++patch.misses >= 2) { all.remove(); continue; }
            boolean replaced = full && patch.suspectAt != 0 && frameNs >= patch.suspectAt && now - patch.lastSeen > 700;
            boolean farAway = patch.rect.bottom < -3 * screenHeight || patch.rect.top > 4 * screenHeight;
            if (replaced || farAway || now - patch.lastSeen > 60_000) all.remove();
        }
        refresh(screenWidth, screenHeight);
    }

    private boolean outsideList(Rect rect) {
        return listTop >= 0 && (rect.bottom < listTop - rect.height() || rect.top > listBottom + rect.height());
    }

    /** At least half of the words that stood next to the covered word are on this line. */
    private static boolean sameLine(Patch patch, Patch line) {
        int shared = 0;
        for (String word : patch.context) if (line.context.contains(word)) shared++;
        return shared > 0 && shared * 2 >= patch.context.size();
    }

    /** Call on the main thread after changing the patch list. Creates, resizes or removes the layer as needed. */
    private void refresh(int screenWidth, int screenHeight) {
        if (patches.isEmpty()) { dismiss(); return; }
        if (view != null && (width != screenWidth || height != screenHeight)) dismiss();
        if (view == null) {
            if (windowManager == null || (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context))) { patches.clear(); return; }
            width = screenWidth;
            height = screenHeight;
            PatchView next = new PatchView(context);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(width, height,
                    Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            try { windowManager.addView(next, lp); view = next; } catch (RuntimeException unavailable) { patches.clear(); return; }
        }
        view.invalidate();
    }

    void dismiss() {
        patches.clear();
        listTop = listBottom = -1;
        trail = 0;
        PatchView old = view;
        view = null;
        if (old != null && windowManager != null) {
            try { windowManager.removeView(old); } catch (RuntimeException ignored) { }
        }
    }

    private final class PatchView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);

        PatchView(Context context) {
            super(context);
            fill.setColor(0xFF2B2F36);
            dots.setColor(0xFFB8BEC8);
            dots.setTextAlign(Paint.Align.CENTER);
        }

        @Override protected void onDraw(Canvas canvas) {
            for (Patch patch : patches) {
                RectF r = new RectF(patch.rect);
                if (patch.inList && outsideList(patch.rect)) continue;
                if (patch.inList && trail != 0) {
                    // While scrolling, also cover where the word is about to be by the time this is on screen.
                    RectF ahead = new RectF(r);
                    if (trail > 0) ahead.bottom += trail; else ahead.top += trail;
                    canvas.drawRoundRect(ahead, r.height() / 4, r.height() / 4, fill);
                }
                canvas.drawRoundRect(r, r.height() / 4, r.height() / 4, fill);
                dots.setTextSize(Math.max(12, r.height() * 0.7f));
                canvas.drawText("•••", r.centerX(), r.centerY() + dots.getTextSize() * 0.3f, dots);
            }
        }
    }
}
