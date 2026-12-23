package org.scamguard.kids;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.List;

/**
 * Click-through full-screen layer that paints solid patches over words flagged as bad language.
 * Patch rectangles are in real-screen pixels, the same space as the captured frames.
 */
final class WordBlurOverlay {
    static final class Patch {
        final Rect rect;
        long lastSeen;
        Patch(Rect rect, long now) { this.rect = rect; this.lastSeen = now; }
    }

    private final Context context;
    private final WindowManager windowManager;
    private final List<Patch> patches = new ArrayList<>();
    private PatchView view;
    private int width, height;

    WordBlurOverlay(Context context) {
        this.context = context.getApplicationContext();
        this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    }

    List<Patch> patches() { return patches; }
    boolean isEmpty() { return patches.isEmpty(); }

    /** Call on the main thread after changing the patch list. Creates, resizes or removes the layer as needed. */
    void refresh(int screenWidth, int screenHeight) {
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
                canvas.drawRoundRect(r, r.height() / 4, r.height() / 4, fill);
                dots.setTextSize(Math.max(12, r.height() * 0.7f));
                canvas.drawText("•••", r.centerX(), r.centerY() + dots.getTextSize() * 0.3f, dots);
            }
        }
    }
}
