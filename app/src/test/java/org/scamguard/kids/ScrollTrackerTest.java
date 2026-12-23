package org.scamguard.kids;

import java.util.Random;

/** Simulates a chat list between a fixed header and a fixed input bar. */
public final class ScrollTrackerTest {
    private static final int H = 2220, TOP = 260, BOTTOM = 1950;
    private static int assertions;

    public static void main(String[] args) {
        byte[][] page = new byte[9000][ScrollTracker.COLS];
        Random random = new Random(4);
        for (int y = 0; y < page.length; y++) {
            int inBubble = y % 170;
            for (int c = 0; c < ScrollTracker.COLS; c++) {
                int v = inBubble < 20 ? 30 : 50;
                if (inBubble > 50 && inBubble < 85 && c < 4 + (y / 170) * 7 % 12 && random.nextInt(3) == 0) v = 230;
                page[y][c] = (byte) v;
            }
        }
        ScrollTracker tracker = new ScrollTracker();
        draw(tracker, page, 3000, -1, 0);
        check(tracker.advance().kind == ScrollTracker.Kind.SCENE, "first frame has nothing to compare with");
        draw(tracker, page, 3000, -1, 0);
        check(tracker.advance().kind == ScrollTracker.Kind.STILL, "unchanged screen is still");

        int offset = 3000;
        for (int step : new int[]{1, 3, 12, 40, 95, 160, 300, 700, -700, -260, -33, -2, 170, -170, 340}) {
            offset += step;
            // The cover trails the text by a few pixels, exactly as on a real phone.
            draw(tracker, page, offset, 900 - step / 2, 0);
            ScrollTracker.Motion m = tracker.advance();
            check(m.kind == ScrollTracker.Kind.SCROLL && m.dy == -step, "scroll by " + step + ", got " + m.kind + " " + m.dy);
            check(m.top >= TOP - 5 && m.bottom <= BOTTOM + 5, "fixed bars stay out of the moving area: " + m.top + ".." + m.bottom);
        }
        draw(tracker, page, offset, -1, 0);
        tracker.advance();
        draw(tracker, page, offset, -1, 77);
        check(tracker.advance().kind == ScrollTracker.Kind.SCENE, "a different screen is not a scroll");

        long started = System.nanoTime();
        for (int i = 0; i < 200; i++) { draw(tracker, page, 3000 + (i % 2) * 333, -1, 0); tracker.advance(); }
        System.out.println("ScrollTrackerTest: " + assertions + " assertions passed, " + (System.nanoTime() - started) / 200_000 + " us per frame");
    }

    private static void draw(ScrollTracker tracker, byte[][] page, int offset, int patchY, int seed) {
        byte[] out = tracker.begin(H);
        Random random = new Random(seed);
        for (int y = 0; y < H; y++) for (int c = 0; c < ScrollTracker.COLS; c++) {
            byte v = y < TOP || y > BOTTOM ? (byte) (y % 40 < 12 && c % 3 == 0 ? 200 : 20) : page[y - TOP + offset][c];
            if (patchY >= 0 && y >= patchY && y < patchY + 50 && c > 2 && c < 5) v = 45;
            if (seed != 0 && y >= TOP && y <= BOTTOM) v = (byte) random.nextInt(256);
            out[y * ScrollTracker.COLS + c] = v;
        }
    }

    private static void check(boolean ok, String name) { assertions++; if (!ok) throw new AssertionError(name); }
}
