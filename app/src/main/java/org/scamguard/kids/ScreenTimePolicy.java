package org.scamguard.kids;

/** Screen-time rules. Mirrors pc-dashboard/policy.py so the phone enforces the same decision offline. */
final class ScreenTimePolicy {
    enum Reason { NONE, PARENT, BEDTIME, LIMIT }

    static final class State {
        final boolean locked;
        final Reason reason;
        final int remainingMin;
        State(boolean locked, Reason reason, int remainingMin) { this.locked = locked; this.reason = reason; this.remainingMin = remainingMin; }
    }

    private ScreenTimePolicy() { }

    /** "HH:mm" to minutes since midnight, or -1 if malformed. */
    static int parseHhmm(String value) {
        if (value == null || !value.matches("\\d{1,2}:\\d{2}")) return -1;
        String[] parts = value.split(":");
        int h = Integer.parseInt(parts[0]), m = Integer.parseInt(parts[1]);
        return h < 24 && m < 60 ? h * 60 + m : -1;
    }

    /** Window may wrap midnight (21:00-07:00). Equal start and end means no window. */
    static boolean inBedtime(int start, int end, int now) {
        if (start == end) return false;
        return start < end ? now >= start && now < end : now >= start || now < end;
    }

    static State evaluate(int dailyLimitMin, int bonusMin, boolean parentLocked, boolean bedtimeEnabled,
                          String bedStart, String bedEnd, int usedMin, int nowMin) {
        int limit = Math.max(0, dailyLimitMin) + Math.max(0, bonusMin);
        int remaining = Math.max(0, limit - Math.max(0, usedMin));
        if (parentLocked) return new State(true, Reason.PARENT, remaining);
        int start = parseHhmm(bedStart), end = parseHhmm(bedEnd);
        if (bedtimeEnabled && start >= 0 && end >= 0 && inBedtime(start, end, nowMin))
            return new State(true, Reason.BEDTIME, remaining);
        if (usedMin >= limit) return new State(true, Reason.LIMIT, 0);
        return new State(false, Reason.NONE, remaining);
    }
}
