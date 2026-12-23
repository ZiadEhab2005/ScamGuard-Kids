package org.scamguard.kids;

import java.util.Locale;
import java.util.regex.Pattern;

/** Finds direct searches or messages about nude/adult images and reports the matched words. */
final class NudityTextDetector {
    private static final Pattern ENGLISH_CONTENT = Pattern.compile(
            "\\b(?:porn|pornography|xxx|nudity|nudes?)\\b"
                    + "|\\b(?:nude|naked|adult|sex)\\s+(?:pics?|pictures?|photos?|images?|videos?|content)\\b"
                    + "|\\b(?:nude|naked)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ENGLISH_SAFETY_ADVICE = Pattern.compile(
            "\\b(?:avoid|never|don't|do not|shouldn't|should not|block|report|close|leave)\\b"
                    + ".{0,70}\\b(?:porn|pornography|xxx|nudity|nudes?|nude|naked|adult content|sex videos?)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final String[] ARABIC_CONTENT = {
            "اباحي", "صور عاريه", "صوره عاريه", "فيديو عاري", "فيديوهات عاريه",
            "صور نودز", "نودز", "محتوى للكبار"
    };
    private static final String[] ARABIC_SAFETY_ADVICE = {
            "لا تبحث عن", "لا تشاهد", "لا تفتح", "لا ترسل", "تجنب", "ابتعد عن"
    };

    private static final Pattern NOT_LATIN = Pattern.compile("[^a-z0-9'/-]+"), SPACES = Pattern.compile("\\s+"),
            NOT_LETTERS = Pattern.compile("[^\\p{L}0-9]+");

    private NudityTextDetector() { }

    static ScamDetector.Finding inspect(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String english = raw.toLowerCase(Locale.ROOT).replace('\u2019', '\'');
        english = SPACES.matcher(NOT_LATIN.matcher(english).replaceAll(" ")).replaceAll(" ").trim();
        String arabic = normalizeArabic(raw);

        if (isMakeupPhrase(english) || ENGLISH_SAFETY_ADVICE.matcher(english).find()
                || containsAnyArabic(arabic, ARABIC_SAFETY_ADVICE)) return null;
        java.util.regex.Matcher englishMatcher = ENGLISH_CONTENT.matcher(english);
        boolean englishMatch = englishMatcher.find();
        boolean arabicMatch = containsAnyArabic(arabic, ARABIC_CONTENT);
        if (!englishMatch && !arabicMatch) return null;

        return new ScamDetector.Finding(
                ScamDetector.Category.SENSITIVE_CONTENT,
                "This screen may show a nude or adult image",
                "possible nudity on screen", raw, englishMatch ? englishMatcher.group() : matchedArabic(arabic));
    }

    private static boolean isMakeupPhrase(String text) {
        return containsAny(text, "nude lipstick", "nude makeup", "nude color", "nude colour", "nude shade");
    }

    private static boolean containsAny(String text, String... phrases) {
        for (String phrase : phrases) if (text.contains(phrase)) return true;
        return false;
    }

    private static String matchedArabic(String text) {
        for (String phrase : ARABIC_CONTENT) if (text.contains(normalizeArabic(phrase))) return phrase;
        return "";
    }

    private static boolean containsAnyArabic(String text, String[] phrases) {
        if (!ScamDetector.hasArabic(text)) return false;
        for (String phrase : phrases) if (text.contains(normalizeArabic(phrase))) return true;
        return false;
    }

    private static String normalizeArabic(String raw) {
        StringBuilder normalized = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= '\u064B' && c <= '\u065F') || c == '\u0670' || c == '\u0640') continue;
            switch (c) {
                case '\u0622': case '\u0623': case '\u0625': case '\u0671': c = '\u0627'; break;
                case '\u0629': c = '\u0647'; break;
                case '\u0649': c = '\u064a'; break;
                default: break;
            }
            normalized.append(Character.toLowerCase(c));
        }
        return SPACES.matcher(NOT_LETTERS.matcher(normalized).replaceAll(" ")).replaceAll(" ").trim();
    }
}
