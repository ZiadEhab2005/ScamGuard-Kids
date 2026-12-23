package org.scamguard.kids;

/**
 * Finds how far the screen scrolled vertically between two frames, so word covers can follow the text
 * without waiting for OCR. Works on a sparse luminance grid: every pixel row, a few columns.
 */
final class ScrollTracker {
    static final int COLS = 16;
    private static final int CELL_DIFF = 24, ROW_STEP = 3;

    enum Kind { STILL, SCROLL, SCENE }

    static final class Motion {
        final Kind kind;
        /** Pixels the content moved down (negative = up). */
        final int dy;
        /** Rows that changed or scrolled, inclusive. */
        final int top, bottom;
        /** For SCENE: the rows where the picture clearly changed, not just shimmered; null means all of them. */
        final java.util.BitSet touched;
        /** For SCROLL: this is the main list moving (top and bottom are then its steady edges), not a sliding notification. */
        boolean list;
        Motion(Kind kind, int dy, int top, int bottom) { this(kind, dy, top, bottom, null); }
        Motion(Kind kind, int dy, int top, int bottom, java.util.BitSet touched) {
            this.kind = kind; this.dy = dy; this.top = top; this.bottom = bottom; this.touched = touched;
        }

        /** True if at least a quarter of these rows clearly changed. */
        boolean changed(int from, int to) {
            if (touched == null) return true;
            from = Math.max(0, from);
            return to > from && touched.get(from, to).cardinality() * 4 >= to - from;
        }
    }

    private static final Motion STILL = new Motion(Kind.STILL, 0, 0, -1);
    private byte[] previous, current;
    private int[] previousSum, currentSum;
    private boolean[] textured;
    private int rows, lastDy;
    private boolean primed;

    /** Buffer to fill with rows * COLS luminance bytes before calling {@link #advance}. */
    byte[] begin(int rowCount) {
        if (rowCount != rows) {
            rows = rowCount;
            previous = new byte[rows * COLS];
            current = new byte[rows * COLS];
            previousSum = new int[rows];
            currentSum = new int[rows];
            textured = new boolean[rows];
            primed = false;
            edgeCount = strangers = 0;
            lastDy = 0;
        }
        return current;
    }

    Motion advance() {
        Motion motion = compare();
        byte[] cells = previous; previous = current; current = cells;
        int[] sums = previousSum; previousSum = currentSum; currentSum = sums;
        primed = true;
        lastDy = motion.kind == Kind.SCROLL ? motion.dy : 0;
        return motion;
    }

    private static final int EDGES = 40;
    private final int[] tops = new int[EDGES], bottoms = new int[EDGES];
    private int edgeCount, strangers;

    /**
     * One frame's edges are noisy: blank rows look unmoved and an animation can reach outside the list.
     * The quarter points of the recent ones are steady.
     */
    private Motion steady(int dy, int top, int bottom) {
        if (edgeCount >= 5) {
            int listTop = quarter(tops, false), listBottom = quarter(bottoms, true);
            boolean list = (Math.min(bottom, listBottom) - Math.max(top, listTop)) * 2 > listBottom - listTop;
            if (!list && ++strangers < 12) return new Motion(Kind.SCROLL, dy, top, bottom);
            if (!list) edgeCount = 0; // another, smaller list is being scrolled now
        }
        strangers = 0;
        tops[edgeCount % EDGES] = top;
        bottoms[edgeCount % EDGES] = bottom;
        edgeCount++;
        boolean known = edgeCount >= 5;
        Motion motion = new Motion(Kind.SCROLL, dy, known ? quarter(tops, false) : top, known ? quarter(bottoms, true) : bottom);
        motion.list = true;
        return motion;
    }

    private int quarter(int[] edges, boolean upper) {
        int n = Math.min(edgeCount, EDGES);
        int[] sorted = java.util.Arrays.copyOf(edges, n);
        java.util.Arrays.sort(sorted);
        return sorted[upper ? n - 1 - n / 4 : n / 4];
    }

    private Motion compare() {
        int top = -1, bottom = -1;
        java.util.BitSet touched = new java.util.BitSet(rows);
        for (int y = 0; y < rows; y++) {
            int base = y * COLS, sum = 0, changed = 0;
            for (int c = 0; c < COLS; c++) {
                int v = current[base + c] & 0xFF;
                // Weighted so that text moving sideways inside a row also changes the sum.
                sum += v * (1 + (c & 3));
                if (Math.abs(v - (previous[base + c] & 0xFF)) > CELL_DIFF) changed++;
            }
            currentSum[y] = sum;
            if (changed > 2) touched.set(y);
            if (changed > 0) { if (top < 0) top = y; bottom = y; }
        }
        if (!primed) return new Motion(Kind.SCENE, 0, 0, rows - 1);
        if (top < 0) return STILL;
        int height = bottom - top + 1;
        if (height < 200) return new Motion(Kind.SCENE, 0, top, bottom, touched);
        for (int y = top; y <= bottom; y++) textured[y] = y > 0 && Math.abs(currentSum[y] - currentSum[y - 1]) > 25;

        int range = height * 7 / 10;
        // Scrolling is smooth, so the previous speed is usually right; check around it before the full search.
        int[] best = new int[4];
        long[] cost = new long[4];
        java.util.Arrays.fill(cost, Long.MAX_VALUE);
        if (lastDy != 0) {
            search(top, bottom, Math.max(-range, lastDy - 40), Math.min(range, lastDy + 40), best, cost);
            Motion near = verify(best, cost, top, bottom, 0.85f);
            if (near != null) return near;
            java.util.Arrays.fill(cost, Long.MAX_VALUE);
        }
        search(top, bottom, -range, range, best, cost);
        Motion found = verify(best, cost, top, bottom, 0.6f);
        return found != null ? found : new Motion(Kind.SCENE, 0, top, bottom, touched);
    }

    /** Ranks shifts by comparing row sums; keeps the four cheapest that are not direct neighbours of each other. */
    private void search(int top, int bottom, int from, int to, int[] best, long[] cost) {
        for (int dy = from; dy <= to; dy++) {
            if (dy == 0) continue;
            int start = Math.max(top, top + dy), end = Math.min(bottom, bottom + dy), n = 0;
            long total = 0;
            for (int y = start; y <= end; y += ROW_STEP) {
                int d = currentSum[y] - previousSum[y - dy];
                if (d < 0) d = -d;
                total += d > 400 ? 400 : d;
                n++;
            }
            if (n < 15) continue;
            long mean = total * 64 / n;
            int slot = -1;
            for (int i = 0; i < best.length; i++) if (cost[i] != Long.MAX_VALUE && Math.abs(best[i] - dy) <= 2) { slot = i; break; }
            if (slot < 0) { slot = 0; for (int i = 1; i < best.length; i++) if (cost[i] > cost[slot]) slot = i; }
            if (mean < cost[slot]) { cost[slot] = mean; best[slot] = dy; }
        }
    }

    /** Checks the candidates cell by cell on rows that contain text or edges. */
    private Motion verify(int[] best, long[] cost, int top, int bottom, float needed) {
        float topScore = 0;
        int chosen = 0;
        for (int i = 0; i < best.length; i++) {
            if (cost[i] == Long.MAX_VALUE) continue;
            float score = score(best[i], top, bottom);
            if (score > topScore) { topScore = score; chosen = best[i]; }
        }
        if (chosen == 0 || topScore < needed || topScore < score(0, top, bottom) + 0.05f) return null;
        // Fixed headers and input bars match without a shift; keep only the rows that really travelled.
        int first = -1, last = -1;
        for (int y = Math.max(top, top + chosen); y <= Math.min(bottom, bottom + chosen); y++)
            if (textured[y] && same(y, y - chosen) >= COLS - 2 && same(y, y) < COLS - 1) { if (first < 0) first = y; last = y; }
        if (first < 0) return null;
        return steady(chosen, Math.max(0, Math.min(first, first - chosen)), Math.min(rows - 1, Math.max(last, last - chosen)));
    }

    private float score(int dy, int top, int bottom) {
        int good = 0, all = 0;
        for (int y = Math.max(top, top + dy); y <= Math.min(bottom, bottom + dy); y++) {
            if (!textured[y]) continue;
            all++;
            if (same(y, y - dy) >= COLS - 2) good++;
        }
        return all < 12 ? 0 : good / (float) all;
    }

    private int same(int now, int before) {
        int a = now * COLS, b = before * COLS, equal = 0;
        for (int c = 0; c < COLS; c++) if (Math.abs((current[a + c] & 0xFF) - (previous[b + c] & 0xFF)) <= CELL_DIFF) equal++;
        return equal;
    }
}
