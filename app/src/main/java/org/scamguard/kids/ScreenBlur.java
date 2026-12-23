package org.scamguard.kids;

import android.graphics.Bitmap;

/** Makes a low-detail, blurred preview that is kept only while the safety cover is visible. */
final class ScreenBlur {
    private static final int PREVIEW_WIDTH = 180;
    private static final int BLUR_RADIUS = 8;

    private ScreenBlur() { }

    static Bitmap createPreview(Bitmap source) {
        int width = Math.min(PREVIEW_WIDTH, Math.max(source.getWidth(), 1));
        int height = Math.max(1, Math.round(source.getHeight() * (width / (float) source.getWidth())));
        Bitmap preview = Bitmap.createScaledBitmap(source, width, height, true);
        if (preview == source) preview = source.copy(Bitmap.Config.ARGB_8888, true);
        int[] pixels = new int[width * height];
        int[] temp = new int[pixels.length];
        preview.getPixels(pixels, 0, width, 0, 0, width, height);
        blurHorizontal(pixels, temp, width, height);
        blurVertical(temp, pixels, width, height);
        preview.setPixels(pixels, 0, width, 0, 0, width, height);
        return preview;
    }

    private static void blurHorizontal(int[] input, int[] output, int width, int height) {
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                long red = 0, green = 0, blue = 0;
                int count = 0;
                for (int offset = -BLUR_RADIUS; offset <= BLUR_RADIUS; offset++) {
                    int sampleX = x + offset;
                    if (sampleX < 0 || sampleX >= width) continue;
                    int color = input[row + sampleX];
                    red += (color >>> 16) & 0xFF;
                    green += (color >>> 8) & 0xFF;
                    blue += color & 0xFF;
                    count++;
                }
                output[row + x] = 0xFF000000
                        | ((int) (red / count) << 16)
                        | ((int) (green / count) << 8)
                        | (int) (blue / count);
            }
        }
    }

    private static void blurVertical(int[] input, int[] output, int width, int height) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                long red = 0, green = 0, blue = 0;
                int count = 0;
                for (int offset = -BLUR_RADIUS; offset <= BLUR_RADIUS; offset++) {
                    int sampleY = y + offset;
                    if (sampleY < 0 || sampleY >= height) continue;
                    int color = input[sampleY * width + x];
                    red += (color >>> 16) & 0xFF;
                    green += (color >>> 8) & 0xFF;
                    blue += color & 0xFF;
                    count++;
                }
                output[y * width + x] = 0xFF000000
                        | ((int) (red / count) << 16)
                        | ((int) (green / count) << 8)
                        | (int) (blue / count);
            }
        }
    }
}
