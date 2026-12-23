package org.scamguard.kids;

import android.graphics.Bitmap;
import android.graphics.Rect;

/** Cheap change detector: samples a coarse grid of pixels so unchanged screens skip OCR entirely. */
final class FrameSignature {
    static final int COLS = 36, ROWS = 72;
    private int[] previous;
    private final int[] current = new int[COLS * ROWS];
    private boolean[] changed = new boolean[COLS * ROWS];
    private int width, height;

    /** Returns how many grid cells changed since the previous frame (all of them for the first frame). */
    int update(Bitmap frame) {
        width = frame.getWidth();
        height = frame.getHeight();
        for (int r = 0; r < ROWS; r++) {
            int y = Math.min(height - 1, (int) ((r + 0.5f) * height / ROWS));
            for (int c = 0; c < COLS; c++) current[r * COLS + c] = frame.getPixel(Math.min(width - 1, (int) ((c + 0.5f) * width / COLS)), y);
        }
        boolean[] next = new boolean[COLS * ROWS];
        int count = 0;
        for (int i = 0; i < current.length; i++) {
            next[i] = previous == null || distance(current[i], previous[i]) > 60;
            if (next[i]) count++;
        }
        changed = next;
        previous = current.clone();
        return count;
    }

    boolean[] changedCells() { return changed; }
    int width() { return width; }
    int height() { return height; }

    private static int distance(int a, int b) {
        return Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)) + Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)) + Math.abs((a & 0xFF) - (b & 0xFF));
    }

    /** True when the cells just around a patch (not the patch itself) did not change, so its word is probably still there. */
    static boolean ringStable(boolean[] changed, Rect rect, int frameWidth, int frameHeight) {
        if (changed == null || frameWidth <= 0 || frameHeight <= 0) return false;
        int c0 = Math.max(0, rect.left * COLS / frameWidth - 1), c1 = Math.min(COLS - 1, rect.right * COLS / frameWidth + 1);
        int r0 = Math.max(0, rect.top * ROWS / frameHeight - 1), r1 = Math.min(ROWS - 1, rect.bottom * ROWS / frameHeight + 1);
        for (int r = r0; r <= r1; r++) for (int c = c0; c <= c1; c++) {
            int cx = (int) ((c + 0.5f) * frameWidth / COLS), cy = (int) ((r + 0.5f) * frameHeight / ROWS);
            if (rect.contains(cx, cy)) continue;
            if (changed[r * COLS + c]) return false;
        }
        return true;
    }
}
