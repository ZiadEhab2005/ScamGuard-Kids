package org.scamguard.kids;

/** Supported ages and the recommended starting rules for each band. Mirrors pc-dashboard/policy.py. */
final class AgeProfile {
    static final int MIN_AGE = 5, MAX_AGE = 17;
    enum Band { YOUNG, CHILD, TEEN }

    private AgeProfile() { }

    static boolean isSupported(int age) { return age >= MIN_AGE && age <= MAX_AGE; }

    static Band band(int age) { return age <= 8 ? Band.YOUNG : age <= 12 ? Band.CHILD : Band.TEEN; }

    static int recommendedDailyLimitMin(int age) { switch (band(age)) { case YOUNG: return 60; case CHILD: return 90; default: return 150; } }

    static String recommendedBedStart(int age) { switch (band(age)) { case YOUNG: return "19:30"; case CHILD: return "20:30"; default: return "22:00"; } }

    /** Under 13 also blurs mild words (damn, crap...). */
    static boolean blursMildWords(int age) { return age <= 12; }
}
