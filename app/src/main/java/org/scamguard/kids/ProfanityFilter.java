package org.scamguard.kids;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Whole-word profanity check used to blur words on screen. Handles simple obfuscation (f*ck, sh1t, a$$). */
final class ProfanityFilter {
    private static final Set<String> STRONG = new HashSet<>(Arrays.asList(
            "fuck", "fucks", "fucked", "fucker", "fuckers", "fucking", "motherfucker", "mf", "shit", "shits", "shitty", "bullshit", "bitch", "bitches",
            "asshole", "assholes", "ass", "bastard", "dick", "dicks", "cock", "cunt", "pussy", "slut", "sluts", "whore", "whores", "wanker", "twat",
            "nigger", "nigga", "niggers", "faggot", "fag", "retard", "retarded", "kys", "porn", "porno", "cum", "blowjob", "handjob", "nudes",
            "sharmouta", "sharmota", "3ars", "kos", "kosomak", "manyak", "ayre", "khawal", "5awal"));
    /** Milder words, blurred only for younger children. */
    private static final Set<String> MILD = new HashSet<>(Arrays.asList("damn", "dammit", "hell", "crap", "piss", "pissed", "suck", "sucks", "stupid", "idiot", "dumb", "shut"));
    private static final String[] ARABIC = {"كس امك", "كس", "شرموطه", "شرموطة", "عرص", "منيوك", "خول", "ابن الكلب", "زب"};

    private ProfanityFilter() { }

    static boolean isBad(String word, boolean strict) {
        if (word == null) return false;
        String token = normalize(word);
        if (token.length() < 2 || token.length() > 20) return false;
        if (matches(token, STRONG)) return true;
        return strict && matches(token, MILD);
    }

    /** Arabic words are checked on whole OCR tokens (Latin OCR does not read Arabic; used for typed/previewed text). */
    static boolean containsArabicProfanity(String text) {
        if (text == null) return false;
        for (String token : text.split("[\\s،.,!?؟]+")) for (String bad : ARABIC) if (token.equals(bad)) return true;
        return false;
    }

    private static String normalize(String raw) {
        StringBuilder out = new StringBuilder();
        for (char c : raw.toLowerCase(Locale.ROOT).toCharArray()) {
            switch (c) {
                case '@': out.append('a'); break;
                case '$': out.append('s'); break;
                case '0': out.append('o'); break;
                case '1': case '!': out.append('i'); break;
                case '3': out.append('e'); break;
                case '*': out.append('*'); break;
                case '\'': case '’': break;
                default: if (Character.isLetterOrDigit(c)) out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean matches(String token, Set<String> words) {
        if (words.contains(token)) return true;
        if (token.indexOf('*') < 0 && !token.contains("5") && !token.contains("4")) return false;
        String swapped = token.replace('5', 's').replace('4', 'a');
        if (words.contains(swapped)) return true;
        if (swapped.indexOf('*') < 0) return false;
        for (String bad : words) {
            if (bad.length() != swapped.length()) continue;
            boolean ok = true, anyLetter = false;
            for (int i = 0; i < bad.length() && ok; i++) {
                char c = swapped.charAt(i);
                if (c == '*') continue;
                anyLetter = true;
                ok = c == bad.charAt(i);
            }
            if (ok && anyLetter) return true;
        }
        return false;
    }
}
