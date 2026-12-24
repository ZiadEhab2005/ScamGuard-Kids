package org.scamguard.parent;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.os.Build;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** One picture, or the live view, over the whole screen. Pinch or double-tap to zoom, drag to move, ✕ or Back to close. */
final class FullScreen {
    final TextView chip;
    private final Dialog dialog;
    private final ZoomImage image;

    FullScreen(Activity activity, Ui ui, Bitmap first, boolean live, Runnable closed) {
        dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar);
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(Color.BLACK);
        image = new ZoomImage(activity);
        image.setContentDescription(live ? "Child's screen, live" : "Alert snapshot");
        image.show(first);
        root.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout top = new FrameLayout(activity);
        top.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), 0);
        chip = ui.chip("", Color.WHITE, 0x99000000);
        chip.setVisibility(live ? View.VISIBLE : View.GONE);
        top.addView(chip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL));
        TextView close = ui.text("✕", 20, Color.WHITE, true);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("Close full screen");
        close.setBackground(ui.shape(0x99000000, 24, 0));
        close.setOnClickListener(v -> dialog.dismiss());
        top.addView(close, new FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), Gravity.END));
        root.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        dialog.setContentView(root);

        Window window = dialog.getWindow();
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (live) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(lp);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                top.setPadding(ui.dp(12), ui.dp(12) + insets.getInsets(WindowInsets.Type.displayCutout()).top, ui.dp(12), 0);
                return insets;
            });
        } else window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);

        int before = activity.getRequestedOrientation();
        activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED); // turning the phone would rebuild the page underneath
        dialog.setOnDismissListener(d -> { activity.setRequestedOrientation(before); closed.run(); });
        dialog.show();
        if (Build.VERSION.SDK_INT >= 30 && window.getInsetsController() != null) {
            window.getInsetsController().setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            window.getInsetsController().hide(WindowInsets.Type.systemBars());
        }
    }

    /** The next live picture; the zoom stays where the parent put it. */
    void show(Bitmap bitmap) { image.show(bitmap); }
    void close() { dialog.dismiss(); }

    private static final class ZoomImage extends ImageView {
        private static final float MAX_ZOOM = 6f;
        private final Matrix matrix = new Matrix();
        private final ScaleGestureDetector pinch;
        private final GestureDetector touch;
        private int pictureWidth, pictureHeight;
        private float fit = 1, zoom = 1, left, top;

        ZoomImage(Context context) {
            super(context);
            setScaleType(ScaleType.MATRIX);
            pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) { zoomTo(zoom * d.getScaleFactor(), d.getFocusX(), d.getFocusY()); return true; }
            });
            touch = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onDoubleTap(MotionEvent e) { zoomTo(zoom > 1.05f ? 1 : 2.5f, e.getX(), e.getY()); return true; }
                @Override public boolean onScroll(MotionEvent from, MotionEvent to, float dx, float dy) { left -= dx; top -= dy; place(); return true; }
            });
        }

        void show(Bitmap bitmap) {
            setImageBitmap(bitmap);
            if (bitmap.getWidth() == pictureWidth && bitmap.getHeight() == pictureHeight) return;
            pictureWidth = bitmap.getWidth(); pictureHeight = bitmap.getHeight();
            reset();
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) { super.onSizeChanged(w, h, oldW, oldH); reset(); }

        private void reset() {
            if (getWidth() == 0 || pictureWidth == 0) return;
            fit = Math.min(getWidth() / (float) pictureWidth, getHeight() / (float) pictureHeight);
            zoom = 1;
            place();
        }

        private void zoomTo(float wanted, float x, float y) {
            float next = Math.max(1, Math.min(MAX_ZOOM, wanted)), by = next / zoom;
            left = x - (x - left) * by;
            top = y - (y - top) * by;
            zoom = next;
            place();
        }

        /** Centres a side that fits; otherwise keeps the picture's edges from coming inside the screen. */
        private void place() {
            float width = pictureWidth * fit * zoom, height = pictureHeight * fit * zoom;
            left = width <= getWidth() ? (getWidth() - width) / 2 : Math.max(getWidth() - width, Math.min(0, left));
            top = height <= getHeight() ? (getHeight() - height) / 2 : Math.max(getHeight() - height, Math.min(0, top));
            matrix.setScale(fit * zoom, fit * zoom);
            matrix.postTranslate(left, top);
            setImageMatrix(matrix);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            pinch.onTouchEvent(event);
            touch.onTouchEvent(event);
            return true;
        }
    }
}
