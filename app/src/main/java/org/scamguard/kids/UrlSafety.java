package org.scamguard.kids;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Flags adult sites and look-alike/phishing hosts in links or addresses seen on screen. */
final class UrlSafety {
    enum Kind { ADULT, DECEPTIVE, LOOKALIKE, RISKY }

    static final class Result {
        final Kind kind;
        final String reason;
        final String excerpt;
        Result(Kind kind, String reason, String excerpt) { this.kind = kind; this.reason = reason; this.excerpt = excerpt; }
    }

    private static final String[] ADULT_WORDS = {"porn", "xxx", "xnxx", "xvideos", "nsfw", "hentai", "onlyfans", "sexcam",
            "camgirl", "erotic", "nude", "adultcam", "redtube", "xhamster"};
    private static final String[] ADULT_TLDS = {".xxx", ".porn", ".sex", ".adult"};
    private static final String[] BRANDS = {"paypal", "roblox", "discord", "instagram", "facebook", "tiktok", "snapchat",
            "whatsapp", "google", "apple", "amazon", "fortnite", "minecraft", "steam", "netflix"};
    private static final String[] RISKY_TLDS = {".xyz", ".top", ".click", ".tk", ".gq", ".ml", ".cf", ".work", ".icu", ".buzz", ".rest", ".monster"};
    private static final String[] BAIT = {"free", "gift", "prize", "login", "verify", "claim", "robux", "win"};
    private static final String[] OFFICIAL = {"steamcommunity.com", "steampowered.com", "discordapp.com", "discord.gg", "fbcdn.net",
            "googleusercontent.com", "gstatic.com", "ytimg.com"};
    private static final String[] BAIT_SUFFIX = {"free", "login", "verify", "support", "secure", "official", "gift", "robux", "account", "help"};
    private static final java.util.List<String> SECOND_LEVEL = java.util.Arrays.asList("com", "co", "org", "net", "gov", "edu", "ac");
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(?:\\.\\d{1,3}){3}");
    /** Scheme links, www. links, or bare domains with a common TLD (OCR of a browser address bar). */
    static final Pattern CANDIDATE = Pattern.compile(
            "(?:https?://|www\\.)\\S+|\\b[a-z0-9][a-z0-9.-]{1,60}\\.(?:com|net|org|xyz|top|click|tk|gq|ml|cf|work|icu|buzz|rest|monster|xxx|porn|sex|adult|io|co|me|tv|live|site|online|shop)\\b(?:/\\S*)?",
            Pattern.CASE_INSENSITIVE);

    private UrlSafety() { }

    static Result inspectText(String raw) {
        if (raw == null) return null;
        Matcher matcher = CANDIDATE.matcher(raw);
        while (matcher.find()) {
            Result result = inspectUrl(matcher.group());
            if (result != null) return result;
        }
        return null;
    }

    static Result inspectUrl(String candidate) {
        if (candidate == null) return null;
        String value = candidate.trim().replaceAll("[.,;)]+$", "");
        String host = hostOf(value);
        if (host.isEmpty() || !host.contains(".")) return null;
        String flat = host.replace("-", "").replace(".", "");
        for (String tld : ADULT_TLDS) if (host.endsWith(tld)) return adult(host);
        for (String word : ADULT_WORDS) if (flat.contains(word)) return adult(host);
        if (value.replaceFirst("^[a-z]+://", "").split("[/?#]", 2)[0].contains("@")
                || IPV4.matcher(host).matches() || host.startsWith("xn--") || host.contains(".xn--"))
            return new Result(Kind.DECEPTIVE, "This link hides where it really goes", "deceptive link: " + host);
        String registrable = registrable(host);
        String[] tokens = host.split("[.-]");
        for (String brand : BRANDS) {
            if (registrable.split("\\.")[0].equals(brand) || java.util.Arrays.asList(OFFICIAL).contains(registrable)) continue;
            for (String token : tokens) {
                String deswapped = token.replace('0', 'o').replace('1', 'l').replace('$', 's').replace('5', 's');
                boolean baity = token.startsWith(brand) && java.util.Arrays.asList(BAIT_SUFFIX).contains(token.substring(brand.length()));
                if (token.equals(brand) || deswapped.equals(brand) || baity)
                    return new Result(Kind.LOOKALIKE, "Look-alike of " + brand + " - may be a phishing site", "look-alike link: " + host);
            }
        }
        for (String tld : RISKY_TLDS) {
            if (!host.endsWith(tld)) continue;
            for (String bait : BAIT) if (host.contains(bait))
                return new Result(Kind.RISKY, "Unusual site address promising free items or logins", "risky link: " + host);
        }
        return null;
    }

    private static String registrable(String host) {
        String[] l = host.split("\\.");
        if (l.length >= 3 && SECOND_LEVEL.contains(l[l.length - 2]) && l[l.length - 1].length() == 2)
            return l[l.length - 3] + "." + l[l.length - 2] + "." + l[l.length - 1];
        return l.length >= 2 ? l[l.length - 2] + "." + l[l.length - 1] : host;
    }

    private static Result adult(String host) {
        return new Result(Kind.ADULT, "This website looks like adult content", "adult website: " + host);
    }

    private static String hostOf(String value) {
        String rest = value.toLowerCase(Locale.ROOT).replaceFirst("^[a-z][a-z0-9+.-]*://", "");
        String authority = rest.split("[/?#]", 2)[0];
        int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        return authority.replaceFirst(":\\d+$", "");
    }
}
