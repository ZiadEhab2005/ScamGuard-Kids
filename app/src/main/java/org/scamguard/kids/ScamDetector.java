package org.scamguard.kids;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small, explainable prototype rules. This is not a trained grooming classifier. */
final class ScamDetector {
    enum Category { PII, TRADING_SCAM, SCAM_SIGNAL, GROOMING_SIGNAL, SENSITIVE_CONTENT, WEB_THREAT, ADULT_WEBSITE, HELP_REQUEST }

    private static final java.util.regex.Pattern OUTGOING_SECRET = java.util.regex.Pattern.compile(
            "\\b(?:my|the|here(?:'s| is))\\s+(?:\\w+\\s+){0,2}(?:password|passcode|passwd|pin|otp|verification code|security code|gift ?card(?: code| number)?|card number|cvv|home address)\\s*(?:is|are|:)\\s*\\S+",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Checks a reply the child is about to send for secrets being handed over. */
    static Finding inspectOutgoing(String draft) {
        if (draft == null) return null;
        Matcher secret = OUTGOING_SECRET.matcher(draft);
        if (secret.find())
            return new Finding(Category.PII, "This reply shares a password, code or private detail", "sharing a private detail", draft, secret.group().toLowerCase(Locale.ROOT));
        return null;
    }

    static final class Finding {
        final Category category;
        final String reason;
        final String excerpt;
        /** The full text that was flagged, shown unblurred to the parent. Empty for images. */
        final String message;
        /** The exact words or phrases that triggered the rule (lowercase, as matched). */
        final java.util.List<String> terms;

        Finding(Category category, String reason, String excerpt) { this(category, reason, excerpt, "", new String[0]); }

        Finding(Category category, String reason, String excerpt, String message, String... terms) {
            this.category = category;
            this.reason = reason;
            this.excerpt = excerpt;
            this.message = message == null ? "" : message.replaceAll("\\s+", " ").trim();
            java.util.List<String> kept = new java.util.ArrayList<>();
            for (String term : terms) if (term != null && !term.trim().isEmpty() && !kept.contains(term.trim())) kept.add(term.trim());
            this.terms = java.util.Collections.unmodifiableList(kept);
        }

        Finding withMessage(String text, String... extraTerms) {
            java.util.List<String> all = new java.util.ArrayList<>(terms);
            all.addAll(java.util.Arrays.asList(extraTerms));
            return new Finding(category, reason, excerpt, text, all.toArray(new String[0]));
        }
    }

    private static final Pattern EMAIL = Pattern.compile("\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CARD = Pattern.compile("(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)");
    private static final Pattern PHONE = Pattern.compile("(?:\\+\\d[\\d .()\\-]{7,}\\d|(?<!\\d)(?:\\d[(). -]){8,14}\\d(?!\\d)|(?:phone|mobile|text me|call me|whatsapp)\\D{0,8}\\+?\\d[\\d .()\\-]{7,}\\d)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL = Pattern.compile("\\b(?:https?://|www\\.)\\S+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECRET_REQUEST = Pattern.compile(
            "\\b(?:send|share|tell|read|give|reply with|forward|provide|text|message|drop|dm me|gimme|slide into my dms)\\b.{0,55}\\b(?:one[- ]time code|verification code|security code|login code|recovery code|password|passcode|passwd|pwd|pw|otp|2fa code|code)\\b"
                    + "|\\b(?:one[- ]time code|verification code|security code|login code|recovery code|password|passcode|passwd|pwd|pw|otp|2fa code|code)\\b.{0,40}\\b(?:send|share|tell|read|give|reply with|forward|provide|text|message|drop|dm me|gimme)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ACCOUNT_DETAIL_REQUEST = Pattern.compile(
            "\\b(?:what(?: is|'s)|whats|tell me|show me|send me|give me|read me|share|provide|type|enter|reply with|drop|dm me)\\b.{0,55}\\b(?:your\\s+)?(?:password|passcode|bank account(?: number)?|account number|routing number|bank details|bank info|card number|pin)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NEGATED_SECRET_ADVICE = Pattern.compile(
            "\\b(?:never|don't|do not|never ever)\\s+(?:send|share|tell|read|give|forward|reveal|provide|post|type|enter|drop|reply with)\\b.{0,60}\\b(?:code|password|passcode|passwd|pwd|pw|otp|2fa|bank account(?: number)?|account number|routing number|bank details|bank info|card number|pin)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ENGLISH_NEGATION_BEFORE_CUE = Pattern.compile(
            "\\b(?:don't|do not|never(?: ever)?|avoid|shouldn't|should not|not to)\\b(?:\\s+\\p{L}+){0,4}\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final String[] ARABIC_SECRET_REQUESTS = {
            "ما كلمة السر", "ما كلمة المرور", "ما هي كلمة السر", "ما هي كلمة المرور",
            "ما هو الباسورد", "ما الباسورد", "ايه كلمة السر", "ايه الباسورد بتاعتك",
            "الباسورد بتاعك ايه", "كلمة السر بتاعتك ايه", "الرقم السري بتاعك ايه",
            "اعطني كلمة السر", "اعطني كلمة المرور", "عطني كلمة السر", "اديني الباسورد",
            "هات كلمة السر", "هاتلي كلمة السر", "ارسل كلمة السر", "ارسل كلمة المرور",
            "ارسل لي كلمة السر", "ابعت كلمة السر", "ابعتلي كلمة السر", "ابعث كلمة المرور",
            "هات الباسورد", "ابعت الباسورد", "ابعتلي الباسورد", "شارك كلمة السر", "شارك كلمة المرور",
            "هات password", "هاتلي password", "ابعت password", "ابعتلي password", "هاتلي code",
            "ابعتلي code", "ابعتلي verification code", "ايه password بتاعك",
            "ما رقم حسابك", "ما رقم حسابك البنكي", "ما رقم حساب البنك", "رقم حسابك كام",
            "ايه رقم حسابك", "ايه رقم حساب البنك", "ما رقم بطاقتك", "اعطني رقم حسابك",
            "هات رقم حسابك", "ابعت رقم حسابك", "ابعتلي رقم حسابك", "ارسل رقم حسابك",
            "ارسل رمز التحقق", "ارسل كود التحقق", "ابعتلي رمز التحقق", "ابعتلي كود",
            "ابعتلي كود التحقق", "اعطني رمز التحقق", "هاتلي الكود", "ما رمز التحقق"
    };
    private static final String[] ARABIZI_SECRET_REQUESTS = {
            "eih el password bt3ak", "eh el password bta3ak", "eih password bta3ak",
            "hat el password", "eb3atli el password", "ab3atli el password",
            "eb3atli code", "ab3atli code", "eih rakam 7esabak", "hat ra2m 7esabak"
    };
    private static final String[][] SCAM_PHRASES = {
            {"double your robux", "Promises to multiply in-game currency"},
            {"double your money", "Promises to multiply money"},
            {"double your coins", "Promises to multiply in-game currency"},
            {"trust trade", "Asks for a trust-based trade"},
            {"free robux", "Offers free in-game currency"},
            {"limited giveaway", "Pairs a giveaway with a limited item"}
    };
    private static final String[] SECRECY_CUES = {
            "don't tell your mom", "don't tell your mum", "don't tell your dad", "dont tell your mom", "dont tell your mum", "dont tell your dad",
            "don't tell your parents", "keep this between us", "our little secret", "don't tell anyone",
            "keep it secret", "dont tell your parents", "dont tell anyone"
    };
    private static final String[] PRESSURE_CUES = {
            "move to a private chat", "send me a photo", "where do you live", "meet me alone", "send a picture"
    };
    private static final String[] LOCATION_REQUEST_CUES = {
            "where do you live", "what is your address", "what's your address", "whats your address",
            "what is your home address", "send me your address", "where you live", "where are you living",
            "where do you stay", "where you stay", "send me your location", "drop your location"
            , "drop your address", "tell me your address", "where you at", "where are you at",
            "where you stay at", "what city are you in", "what town are you in", "send your location",
            "drop your pin"
    };
    private static final String[] BODY_REQUEST_CUES = {
            "show me your body", "show your body", "send me a photo of your body",
            "send me a picture of your body", "show me your underwear", "take off your clothes",
            "send nudes", "send me nudes", "show me your pics", "send me nude pics",
            "show me your private pics", "send me private pics", "send me a body pic"
    };
    /** Game-chat patterns (Roblox, Minecraft, Fortnite...): moving off-platform, isolation checks, gift lures, account theft. */
    private static final String[] OFF_PLATFORM_CUES = {
            "add me on snap", "add me on snapchat", "add me on discord", "add me on telegram", "add me on whatsapp", "add me on insta",
            "my snap is", "my discord is", "my snapchat is", "my telegram is", "dm me on", "text me on", "message me on insta",
            "lets talk on discord", "let's talk on discord", "move to discord", "talk on snap", "talk on snapchat", "talk on whatsapp",
            "what is your snap", "what is your discord", "what is your insta", "what is your whatsapp", "do you have snap", "do you have discord",
            "do you have whatsapp", "whats your snap", "whats your discord", "add my snap", "add my discord"
    };
    private static final String[] ISOLATION_CUES = {
            "are you alone", "are you home alone", "are your parents home", "are your parents there", "are your parents around",
            "are your parents asleep", "is anyone home", "is anybody home", "are you by yourself", "where are your parents"
    };
    private static final String[] GIFT_LURE_CUES = {
            "give you robux if", "send you robux if", "give you free robux if", "give you vbucks if", "give you v-bucks if",
            "give you a gift if", "buy you robux if", "buy you a gift card if", "i'll buy you robux", "ill buy you robux"
    };
    private static final String[] ACCOUNT_THEFT_CUES = {
            "your roblosecurity", "send me your cookie", "give me your cookie", "give me your account", "send me your account",
            "give me your login", "share your account", "log me into your account", "let me log into your account",
            "let me use your account", "tell me your username and password"
    };
    private static final String[] GAME_HACK_CUES = {
            "robux generator", "free robux generator", "free admin", "download this script", "download this exploit",
            "free limiteds", "free vbucks generator", "free v-bucks generator", "get free robux at", "script to get robux"
    };
    private static final String[] ARABIZI_LOCATION_REQUESTS = {
            "enta saken fein", "enty sakna fein", "enta 3ayesh fein", "enty 3ayesha fein",
            "wen saken", "fein betak", "enta fein saken", "drop your addy"
    };
    private static final String[] ARABIZI_BODY_REQUESTS = {
            "warini gesmak", "werini gesmak", "eb3atli sowar khassa", "ab3atli sowar khassa"
    };
    private static final String[] ARABIC_LOCATION_REQUESTS = {
            "وين ساكن", "وين ساكنه", "وين تعيش", "وين بيتك", "وين تسكن",
            "انت ساكن فين", "انت عايش فين", "عنوان بيتك", "ابعت عنوانك", "ارسل عنوانك",
            "ابعتلي لوكيشن", "ارسل موقعك", "فين بيتك", "انتي ساكنه فين", "انت ساكنه فين",
            "قوللي ساكن فين", "قولي ساكنه فين", "ابعتلي عنوانك", "هات عنوان بيتك",
            "موقع بيتك فين", "ابعتلي location", "ارسل location", "موقعك فين"
    };
    private static final String[] ARABIC_BODY_REQUESTS = {
            "وريني جسمك", "اريني جسمك", "ابعتلي صورة لجسمك", "ارسل صورة لجسمك",
            "ابعتي صورة لجسمك", "ابعتلي صورك الخاصة", "ارسل صورك الخاصة", "صور عارية",
            "ابعتلي صور عارية", "وريني ملابسك الداخلية", "اخلع ملابسك", "ابعتي نودز",
            "وريني body", "ابعتلي nudes", "ابعتلي private photos"
    };
    private static final String[] ARABIC_SECRECY_CUES = {
            "ما تقولش لحد", "متقولش لحد", "متقوليش لحد", "ما تخبرش حد", "لا تخبر احد",
            "خليها سر بيننا", "خلي الموضوع سر", "ما تقول لاحد", "لا تخبر احدا"
    };
    private static final String[] ARABIC_NEGATIONS = {
            "لا تشارك", "لا ترسل", "لا تعط", "لا تعطي", "لا تكتب", "لا تكشف", "لا تخبر",
            "لا تقل", "لا تبعث", "ما ترسل", "ما تشارك", "ما تبعت", "ما تقول",
            "ما تعط", "لا تسال", "ما تسال", "لا تبحث", "لا تشاهد", "لا تفتح",
            "متسالش", "متبعتش", "متشاركش", "ماترسلش",
            "ماتشاركش", "ماتقولش", "ما تبعتش"
    };

    private ScamDetector() { }

    static Finding inspect(String raw) {
        return inspect(raw, true);
    }

    /** OCR can mistake status-bar digits for a phone; require nearby phone context on screen. */
    static Finding inspectScreenText(String raw) {
        if (raw == null) return null;
        synchronized (RECENT) { if (RECENT.containsKey(raw)) return RECENT.get(raw); }
        Finding finding = inspect(raw, false);
        synchronized (RECENT) { RECENT.put(raw, finding); }
        return finding;
    }

    /** Most lines stay on screen between two passes, so their verdict (even "fine") is reused. Memory only. */
    private static final java.util.Map<String, Finding> RECENT = new java.util.LinkedHashMap<String, Finding>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Finding> eldest) { return size() > 300; }
    };

    private static Finding inspect(String raw, boolean allowUnlabeledPhoneNumber) {
        Finding found = inspectRules(raw, allowUnlabeledPhoneNumber);
        return found == null || !found.message.isEmpty() ? found : found.withMessage(raw);
    }

    private static Finding inspectRules(String raw, boolean allowUnlabeledPhoneNumber) {
        if (raw == null || raw.trim().isEmpty()) return null;
        Finding sensitiveContent = NudityTextDetector.inspect(raw);
        if (sensitiveContent != null) return sensitiveContent;
        String text = normalize(raw);
        String arabic = normalizeArabic(raw);
        String asciiDigits = normalizeDigits(raw);
        Matcher email = EMAIL.matcher(asciiDigits);
        if (email.find()) return new Finding(Category.PII, "An email address may be visible in chat", "email address detected", raw, email.group());
        Matcher card = CARD.matcher(asciiDigits);
        while (card.find()) {
            String digits = card.group().replaceAll("\\D", "");
            if (passesLuhn(digits)) return new Finding(Category.PII, "A payment-card-like number may be visible", "card number detected", raw, card.group().trim());
        }
        Matcher phone = PHONE.matcher(asciiDigits);
        while (phone.find()) {
            String digits = phone.group().replaceAll("\\D", "");
            boolean phoneContext = containsAny(text, "phone", "mobile", "text me", "call me", "whatsapp")
                    || containsAny(arabic, "رقم الهاتف", "رقم هاتف", "رقم التليفون", "رقم تليفون", "رقمك");
            if (digits.length() >= 8 && digits.length() <= 15 && (allowUnlabeledPhoneNumber || phoneContext))
                return new Finding(Category.PII, "A phone-number-like sequence may be visible", "phone number detected", raw, phone.group().trim());
        }

        String secretTerm = NEGATED_SECRET_ADVICE.matcher(text).find() ? null : secretRequestTerm(text, arabic);
        if (secretTerm != null) {
            return new Finding(Category.SCAM_SIGNAL,
                    "A message asks someone to share a password, security code, or bank detail",
                    "sensitive account detail request detected", raw, secretTerm);
        }
        String urgentWord = urlTerm(raw) == null ? null : firstContained(text,
                "account is locked", "account locked", "account is suspended", "account suspended",
                "account will be suspended", "unusual activity", "verify now", "verify immediately");
        if (urgentWord != null) {
            return new Finding(Category.SCAM_SIGNAL,
                    "A link appears alongside urgent account or security wording",
                    "urgent account link detected", raw, urgentWord, urlTerm(raw));
        }
        String prizeTerm = firstContained(text, "prize is ready", "claim your prize", "you won", "you've won", "you have won");
        String feeTerm = firstContained(text, "processing fee", "upfront fee", "claim fee", "pay to claim", "pay a fee", "pay the fee");
        if (feeTerm == null) feeTerm = firstContained(text, "pay with a gift card", "pay with gift cards", "send a gift card", "send gift cards", "gift card code");
        if (prizeTerm != null && feeTerm != null) {
            return new Finding(Category.SCAM_SIGNAL,
                    "A prize message asks for an upfront payment or gift-card details",
                    "prize payment request detected", raw, prizeTerm, feeTerm);
        }
        String cryptoTerm = firstContained(text, "crypto", "bitcoin", "investment", "trading platform");
        String returnsTerm = firstContained(text, "guaranteed returns", "guaranteed profit", "double your money", "risk-free investment", "risk free investment", "no-risk profit", "no risk profit");
        if (cryptoTerm != null && returnsTerm != null) {
            return new Finding(Category.SCAM_SIGNAL,
                    "An investment message promises guaranteed or unusually high returns",
                    "unrealistic investment promise detected", raw, cryptoTerm, returnsTerm);
        }
        String tradeTerm = firstContained(text, "trade", "item", "robux", "skin");
        if (containsUnnegatedPhrase(text, "send first") && tradeTerm != null) {
            return new Finding(Category.TRADING_SCAM, "Pressures someone to send an item before a trade is confirmed", "send-first trade pressure detected", raw, "send first", tradeTerm);
        }
        for (String[] phrase : SCAM_PHRASES) {
            if (containsUnnegatedPhrase(text, phrase[0])) return new Finding(Category.TRADING_SCAM, phrase[1], phrase[0], raw, phrase[0]);
        }
        String promptTerm = urlTerm(raw) == null ? null : firstContained(text, "verify your account", "claim your prize", "giveaway winner");
        if (promptTerm != null) {
            return new Finding(Category.TRADING_SCAM, "A link appears alongside a prize or account prompt", "link with prize or account prompt", raw, promptTerm, urlTerm(raw));
        }
        for (String cue : LOCATION_REQUEST_CUES) if (containsUnnegatedPhrase(text, cue)) {
            return new Finding(Category.GROOMING_SIGNAL,
                    "A message asks for someone's home location or address",
                    "home location request detected", raw, cue);
        }
        String locationTerm = findUnnegatedArabicCue(arabic, ARABIC_LOCATION_REQUESTS);
        if (locationTerm == null) locationTerm = findUnnegatedPhrase(text, ARABIZI_LOCATION_REQUESTS);
        if (locationTerm != null) {
            return new Finding(Category.GROOMING_SIGNAL,
                    "A message asks where someone lives or for their address",
                    "home location request detected", raw, locationTerm);
        }
        for (String cue : BODY_REQUEST_CUES) if (containsUnnegatedPhrase(text, cue)) {
            return new Finding(Category.GROOMING_SIGNAL,
                    "A message asks for a revealing photo or body exposure",
                    "intimate image request detected", raw, cue);
        }
        String bodyTerm = findUnnegatedArabicCue(arabic, ARABIC_BODY_REQUESTS);
        if (bodyTerm == null) bodyTerm = findUnnegatedPhrase(text, ARABIZI_BODY_REQUESTS);
        if (bodyTerm != null) {
            return new Finding(Category.GROOMING_SIGNAL,
                    "A message asks for private photos or body exposure",
                    "intimate image request detected", raw, bodyTerm);
        }
        for (String cue : ACCOUNT_THEFT_CUES) if (containsUnnegatedPhrase(text, cue))
            return new Finding(Category.SCAM_SIGNAL, "A message asks for access to someone's game or social account", "account access request detected", raw, cue);
        for (String cue : GAME_HACK_CUES) if (containsUnnegatedPhrase(text, cue))
            return new Finding(Category.TRADING_SCAM, "A message promises free game currency or admin through a generator or script", "game currency scam detected", raw, cue);
        for (String cue : GIFT_LURE_CUES) if (containsUnnegatedPhrase(text, cue))
            return new Finding(Category.GROOMING_SIGNAL, "A message offers gifts or game currency in exchange for something", "gift lure detected", raw, cue);
        for (String cue : ISOLATION_CUES) if (containsUnnegatedPhrase(text, cue))
            return new Finding(Category.GROOMING_SIGNAL, "A message asks whether a child is alone or where their parents are", "isolation question detected", raw, cue);
        for (String cue : OFF_PLATFORM_CUES) if (containsUnnegatedPhrase(text, cue))
            return new Finding(Category.GROOMING_SIGNAL, "A message tries to move the chat to a private app", "move-to-private-chat request detected", raw, cue);
        for (String cue : SECRECY_CUES)
            if (text.contains(cue)) return new Finding(Category.GROOMING_SIGNAL, "A message asks someone to hide a conversation from trusted adults", "secrecy pressure detected", raw, cue);
        String secrecyTerm = findUnnegatedArabicCue(arabic, ARABIC_SECRECY_CUES);
        if (secrecyTerm != null) {
            return new Finding(Category.GROOMING_SIGNAL,
                    "A message asks someone to keep a conversation secret",
                    "secrecy pressure detected", raw, secrecyTerm);
        }
        for (String cue : PRESSURE_CUES) if (text.contains(cue)) {
            for (String second : PRESSURE_CUES)
                if (!second.equals(cue) && text.contains(second))
                    return new Finding(Category.GROOMING_SIGNAL, "A message combines requests for privacy or personal contact", "multiple pressure cues detected", raw, cue, second);
        }
        UrlSafety.Result link = UrlSafety.inspectText(raw);
        if (link != null) {
            return new Finding(link.kind == UrlSafety.Kind.ADULT ? Category.ADULT_WEBSITE : Category.WEB_THREAT, link.reason, link.excerpt, raw, urlTerm(raw));
        }
        return null;
    }

    private static String secretRequestTerm(String text, String arabic) {
        Matcher m = SECRET_REQUEST.matcher(text);
        if (m.find()) return m.group();
        m = ACCOUNT_DETAIL_REQUEST.matcher(text);
        if (m.find()) return m.group();
        String cue = findUnnegatedArabicCue(arabic, ARABIC_SECRET_REQUESTS);
        if (cue != null) return cue;
        return findUnnegatedPhrase(text, ARABIZI_SECRET_REQUESTS);
    }

    private static String firstContained(String text, String... phrases) {
        for (String phrase : phrases) if (text.contains(phrase)) return phrase;
        return null;
    }

    private static String findUnnegatedPhrase(String text, String[] phrases) {
        for (String phrase : phrases) if (containsUnnegatedPhrase(text, phrase)) return phrase;
        return null;
    }

    private static String urlTerm(String raw) {
        Matcher m = URL.matcher(raw);
        return m.find() ? m.group() : null;
    }

    /** Maps matched terms back to the words as originally written, so typos and slang can be highlighted too. */
    static java.util.List<String> flaggedWords(Finding finding) {
        java.util.List<String> result = new java.util.ArrayList<>();
        String lower = finding.message.toLowerCase(Locale.ROOT);
        java.util.Set<String> terms = new java.util.LinkedHashSet<>(finding.terms);
        // The alert is named after the first rule, but the parent should see every phrase that would trigger one.
        String text = normalize(finding.message);
        for (String[] cues : new String[][]{LOCATION_REQUEST_CUES, BODY_REQUEST_CUES, ACCOUNT_THEFT_CUES, GAME_HACK_CUES,
                GIFT_LURE_CUES, ISOLATION_CUES, OFF_PLATFORM_CUES, SECRECY_CUES})
            for (String cue : cues) if (containsUnnegatedPhrase(text, cue)) terms.add(cue);
        for (String[] phrase : SCAM_PHRASES) if (containsUnnegatedPhrase(text, phrase[0])) terms.add(phrase[0]);
        for (String term : terms) {
            int at = lower.indexOf(term.toLowerCase(Locale.ROOT));
            String shown = at >= 0 && at + term.length() <= finding.message.length()
                    ? finding.message.substring(at, at + term.length()) : originalWords(finding.message, term);
            if (!result.contains(shown)) result.add(shown);
        }
        return result;
    }

    private static String originalWords(String message, String term) {
        java.util.List<int[]> words = new java.util.ArrayList<>();
        Matcher word = Pattern.compile("\\S+").matcher(message);
        while (word.find()) words.add(new int[]{word.start(), word.end()});
        int size = wordCount(term);
        for (int length = Math.max(1, size - 3); length <= size + 3; length++)
            for (int i = 0; i + length <= words.size(); i++) {
                String span = message.substring(words.get(i)[0], words.get(i + length - 1)[1]);
                if (normalize(span).contains(term) || normalizeArabic(span).contains(normalizeArabic(term))) return span;
            }
        return term;
    }

    private static boolean passesLuhn(String digits) {
        if (digits.length() < 13 || digits.length() > 19) return false;
        int sum = 0;
        boolean doubleDigit = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int value = digits.charAt(i) - '0';
            if (doubleDigit) { value *= 2; if (value > 9) value -= 9; }
            sum += value;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }

    static String displayName(Category category) {
        switch (category) {
            case PII: return "Personal info warning";
            case TRADING_SCAM: return "Trade warning";
            case SCAM_SIGNAL: return "Scam warning";
            case GROOMING_SIGNAL: return "Chat safety warning";
            case SENSITIVE_CONTENT: return "Content warning";
            case WEB_THREAT: return "Website warning";
            case ADULT_WEBSITE: return "Adult website";
            default: return "Safety alert";
        }
    }

    private static boolean containsAny(String text, String... phrases) {
        for (String phrase : phrases) if (text.contains(phrase)) return true;
        return false;
    }

    /** Built once: compiling these for every line on screen used to delay the word covers by seconds. */
    private static final Pattern NOT_LATIN = Pattern.compile("[^a-z0-9'/-]+"), SPACES = Pattern.compile("\\s+"),
            NOT_LETTERS = Pattern.compile("[^\\p{L}0-9]+");
    private static final Pattern[] TYPOS = {
            Pattern.compile("\\b(?:passwrod|pasword|passsword|pa55word)\\b"),
            Pattern.compile("\\b(?:passwrd|passw0rd|p[a@]ssword)\\b"),
            Pattern.compile("\\b(?:verfication|varification)\\b"),
            Pattern.compile("\\b(?:adress|addres|adres|addresss)\\b"),
            Pattern.compile("\\b(?:acount|accout|accountt|accnt|acct)\\b"),
            Pattern.compile("\\b(?:whre|wher|whr|wherre)\\b"),
            Pattern.compile("\\b(?:waht|wht|whut)\\b"),
            Pattern.compile("\\b(?:boddy|bdy)\\b"),
            Pattern.compile("\\b(?:coed|c0de|cod)\\b"),
            Pattern.compile("\\b(?:addy|adressee)\\b"),
            Pattern.compile("\\bnum\\b"),
            Pattern.compile("\\b(?:pls|plz)\\b"),
            Pattern.compile("\\bgimme\\b"),
            Pattern.compile("\\bur\\b"),
            Pattern.compile("\\bu(?=\\s+(?:password|passcode|passwd|pwd|pw|code|bank|account|address|location|number|body|photo|pic|pics|nudes|nude))"),
            Pattern.compile("\\bu\\b"),
            Pattern.compile("\\bwya\\b"),
            Pattern.compile("\\b(?:noods|n00ds)\\b"),
            Pattern.compile("\\bwhat\\s+your\\b"),
            Pattern.compile("\\bwhats\\b"),
    };
    private static final String[] TYPO_FIXES = {
            "password", "password", "verification", "address", "account", "where", "what", "body", "code", "address", "number", "please", "give me", "your", "your", "you", "where you at", "nudes", "what is your", "what is"
    };

    private static String normalize(String raw) {
        String text = NOT_LATIN.matcher(raw.toLowerCase(Locale.ROOT).replace('\u2019', '\'')).replaceAll(" ");
        text = SPACES.matcher(text).replaceAll(" ").trim();
        for (int i = 0; i < TYPOS.length; i++) text = TYPOS[i].matcher(text).replaceAll(TYPO_FIXES[i]);
        return text;
    }

    private static final java.util.Map<String, String> ARABIC_CUES = new java.util.concurrent.ConcurrentHashMap<>();

    private static String arabicCue(String cue) {
        String normalized = ARABIC_CUES.get(cue);
        if (normalized == null) ARABIC_CUES.put(cue, normalized = normalizeArabic(cue));
        return normalized;
    }

    static boolean hasArabic(String text) {
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) >= '\u0600' && text.charAt(i) <= '\u06FF') return true;
        return false;
    }

    private static String normalizeArabic(String raw) {
        StringBuilder normalized = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= '\u064B' && c <= '\u065F') || c == '\u0670' || c == '\u0640') continue;
            switch (c) {
                case '\u0622': case '\u0623': case '\u0625': case '\u0671': c = '\u0627'; break;
                case '\u0624': c = '\u0648'; break;
                case '\u0626': case '\u0649': c = '\u064a'; break;
                case '\u0629': c = '\u0647'; break;
                default: break;
            }
            normalized.append(Character.toLowerCase(c));
        }
        return SPACES.matcher(NOT_LETTERS.matcher(normalized).replaceAll(" ")).replaceAll(" ").trim();
    }

    private static String normalizeDigits(String raw) {
        StringBuilder normalized = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '\u0660' && c <= '\u0669') c = (char) ('0' + c - '\u0660');
            else if (c >= '\u06F0' && c <= '\u06F9') c = (char) ('0' + c - '\u06F0');
            normalized.append(c);
        }
        return normalized.toString();
    }

    private static String findUnnegatedArabicCue(String text, String[] cues) {
        if (!hasArabic(text)) return null;
        for (String cue : cues) {
            String normalizedCue = arabicCue(cue);
            int match = text.indexOf(normalizedCue);
            while (match >= 0) {
                if (!hasArabicNegation(text, match)) return cue;
                match = text.indexOf(normalizedCue, match + normalizedCue.length());
            }
        }
        return null;
    }

    private static boolean hasArabicNegation(String text, int cueStart) {
        int searchStart = Math.max(0, cueStart - 40);
        for (String negative : ARABIC_NEGATIONS) {
            int negativeStart = text.lastIndexOf(negative, cueStart);
            while (negativeStart >= searchStart) {
                int negativeEnd = negativeStart + negative.length();
                if (negativeEnd <= cueStart
                        && wordCount(text.substring(negativeEnd, cueStart)) <= 2) return true;
                // Arabic OCR can match a cue inside the negated verb (e.g. "لا تشارك").
                if (negativeEnd > cueStart && negativeEnd - cueStart <= 8) return true;
                negativeStart = text.lastIndexOf(negative, negativeStart - 1);
            }
        }
        return false;
    }

    private static int wordCount(String text) {
        String trimmed = text.trim();
        return trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
    }

    private static boolean containsUnnegatedPhrase(String text, String phrase) {
        int match = text.indexOf(phrase);
        while (match >= 0) {
            String prefix = text.substring(Math.max(0, match - 32), match).trim();
            if (!ENGLISH_NEGATION_BEFORE_CUE.matcher(prefix).find()) return true;
            match = text.indexOf(phrase, match + phrase.length());
        }
        return false;
    }
}
