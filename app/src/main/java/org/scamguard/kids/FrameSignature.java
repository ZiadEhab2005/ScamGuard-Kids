package org.scamguard.kids;

import android.graphics.Bitmap;

/** Cheap change detector: samples a coarse grid of pixels so unchanged screens skip OCR entirely. */
final class FrameSignature {
    static final int COLS = 36, ROWS = 72;
    private int[] previous;
    private final int[] current = new int[COLS * ROWS];

    /** Returns how many grid cells changed since the previous frame (all of them for the first frame). */
    int update(Bitmap frame) {
        int width = frame.getWidth(), height = frame.getHeight();
        for (int r = 0; r < ROWS; r++) {
            int y = Math.min(height - 1, (int) ((r + 0.5f) * height / ROWS));
            for (int c = 0; c < COLS; c++) current[r * COLS + c] = frame.getPixel(Math.min(width - 1, (int) ((c + 0.5f) * width / COLS)), y);
        }
        int count = 0;
        for (int i = 0; i < current.length; i++) {
            if (previous == null || distance(current[i], previous[i]) > 60) count++;
        }
        previous = current.clone();
        return count;
    }

    private static int distance(int a, int b) {
        return Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)) + Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)) + Math.abs((a & 0xFF) - (b & 0xFF));
    }
}
