package org.scamguard.kids;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;

/** Lightweight regression checks runnable with only a JDK; no message text is persisted. */
public final class ScamDetectorTest {
    private static int assertions;

    private ScamDetectorTest() { }

    public static void main(String[] args) throws Exception {
        assertFlagged("Hey! Add me on snap, Don't tell your parents ok", "Don't tell your parents");
        assertFlagged("get FREE ROBUX here", "FREE ROBUX");
        assertFlagged("pls send me your passwrod now", "send me your passwrod");
        assertFlagged("whats ur addy", "whats ur addy");
        assertFlagged("nice build! add me on snap, don't tell your mom", "don't tell your mom");
        assertFlagged("send nudes", "nudes");
        assertFlagged("this is our little\nsecret ok", "our little secret");
        wrapperUsesTheAgpMinimumGradleVersion();
        androidVersionPoliciesCoverLegacyStartAndDeniedNotifications();
        flagsRequestsForOneTimeCodes();
        flagsUrgentAccountLinks();
        flagsPrizeFeeRequests();
        flagsGuaranteedCryptoReturns();
        catchesTyposAndChatSlang();
        catchesArabicRequests();
        catchesNuditySearchesWithoutFlaggingSafetyAdvice();
        filtersArabicOcrNumberNoiseWithoutDroppingContextualNumbers();
        keepsHarmlessLookalikesQuiet();
        keepsExistingInGameScamSignals();
        warningCopyExplainsSignalAndSafeNextStep();
        flagsAdultAndLookalikeWebsites();
        flagsGameChatTactics();
        ageRangeAndProfanityBlurRules();
        screenTimeRulesHandleLimitBedtimeAndParentLock();
        replyApprovalFailsClosed();
        System.out.println("ScamDetectorTest: " + assertions + " assertions passed");
    }

    private static void ageRangeAndProfanityBlurRules() {
        assertBoolean(false, AgeProfile.isSupported(4), "under 5 is outside the supported range");
        assertBoolean(true, AgeProfile.isSupported(5) && AgeProfile.isSupported(17), "5 to 17 is supported");
        assertBoolean(false, AgeProfile.isSupported(18), "adults are outside the supported range");
        assertBoolean(true, AgeProfile.recommendedDailyLimitMin(7) < AgeProfile.recommendedDailyLimitMin(15), "younger children get less time");
        assertBoolean(true, AgeProfile.blursMildWords(10) && !AgeProfile.blursMildWords(14), "mild words only blurred for under 13");
        assertBoolean(true, ProfanityFilter.isBad("F*ck", false), "masked strong word is blurred");
        assertBoolean(true, ProfanityFilter.isBad("sh1t,", false), "leetspeak strong word is blurred");
        assertBoolean(true, ProfanityFilter.isBad("a$$", false), "symbol-swapped word is blurred");
        assertBoolean(false, ProfanityFilter.isBad("damn", false), "mild word stays for teens");
        assertBoolean(true, ProfanityFilter.isBad("damn", true), "mild word blurred for young children");
        assertBoolean(false, ProfanityFilter.isBad("class", true), "words containing a bad word are not blurred");
        assertBoolean(false, ProfanityFilter.isBad("Scunthorpe", true), "no substring false positives");
        assertBoolean(false, ProfanityFilter.isBad("hello", true), "ordinary words stay readable");
    }

    private static void flagsGameChatTactics() {
        assertCategory(ScamDetector.inspect("hey add me on snap, my snap is cooluser99"), "GROOMING_SIGNAL", "off-platform request");
        assertCategory(ScamDetector.inspect("Are your parents home right now?"), "GROOMING_SIGNAL", "isolation question");
        assertCategory(ScamDetector.inspect("i'll give you robux if you send a pic"), "GROOMING_SIGNAL", "gift lure");
        assertCategory(ScamDetector.inspect("just give me your account i will level it up"), "SCAM_SIGNAL", "account access request");
        assertCategory(ScamDetector.inspect("use this robux generator it works"), "TRADING_SCAM", "game currency generator");
        assertNoFinding("gg that was a fun round, want to team up again?", "ordinary game chat stays quiet");
        assertNoFinding("never add me on discord, my mom says no", "negated cue stays quiet");
    }

    private static void flagsAdultAndLookalikeWebsites() {
        assertCategory(ScamDetector.inspect("check xvideos.com"), "ADULT_WEBSITE", "adult site name");
        assertCategory(ScamDetector.inspect("go to http://paypa1-login.com/verify"), "WEB_THREAT", "digit-swapped brand");
        assertCategory(ScamDetector.inspect("http://roblox.com.free-items.top/x"), "WEB_THREAT", "brand inside another domain");
        assertCategory(ScamDetector.inspect("open http://192.168.4.7/login"), "WEB_THREAT", "raw IP link");
        assertNoFinding("read more at wikipedia.org and github.com/foo", "ordinary sites stay quiet");
        assertNoFinding("see https://www.roblox.com/games", "genuine brand domain stays quiet");
        assertNoFinding("open google.com.my and amazon.co.uk", "country-suffix brand domains stay quiet");
        assertNoFinding("steamcommunity.com/id/me and discordapp.com/channels", "official brand sub-sites stay quiet");
        assertNoFinding("pineapple.com recipes", "brand letters inside an ordinary word stay quiet");
        assertCategory(ScamDetector.inspect("go to roblox-free.com"), "WEB_THREAT", "brand plus bait word");
    }

    private static void screenTimeRulesHandleLimitBedtimeAndParentLock() {
        assertBoolean(true, ScreenTimePolicy.inBedtime(21 * 60, 7 * 60, 23 * 60), "bedtime wraps midnight (late)");
        assertBoolean(true, ScreenTimePolicy.inBedtime(21 * 60, 7 * 60, 3 * 60), "bedtime wraps midnight (early)");
        assertBoolean(false, ScreenTimePolicy.inBedtime(21 * 60, 7 * 60, 12 * 60), "midday is outside bedtime");
        ScreenTimePolicy.State open = ScreenTimePolicy.evaluate(60, 0, false, false, "21:00", "07:00", 30, 600);
        assertBoolean(false, open.locked, "under the limit stays unlocked");
        assertBoolean(true, open.remainingMin == 30, "remaining minutes are limit minus use");
        assertBoolean(true, ScreenTimePolicy.evaluate(60, 0, false, false, "21:00", "07:00", 60, 600).reason == ScreenTimePolicy.Reason.LIMIT, "limit reached locks");
        assertBoolean(false, ScreenTimePolicy.evaluate(60, 15, false, false, "21:00", "07:00", 60, 600).locked, "bonus time extends the limit");
        assertBoolean(true, ScreenTimePolicy.evaluate(60, 0, false, true, "21:00", "07:00", 0, 22 * 60).reason == ScreenTimePolicy.Reason.BEDTIME, "bedtime locks");
        assertBoolean(true, ScreenTimePolicy.evaluate(60, 0, true, false, "21:00", "07:00", 0, 600).reason == ScreenTimePolicy.Reason.PARENT, "parent lock wins");
        assertBoolean(true, ScreenTimePolicy.parseHhmm("25:00") == -1, "bad times are rejected");
    }

    private static void replyApprovalFailsClosed() {
        assertBoolean(true, ReplyStatus.parse("approved").canSend(), "approved reply may be sent");
        assertBoolean(false, ReplyStatus.parse("pending").canSend(), "pending reply is not sent");
        assertBoolean(false, ReplyStatus.parse("denied").canSend(), "denied reply is not sent");
        assertBoolean(false, ReplyStatus.parse("expired").canSend(), "expired reply is not sent");
        assertBoolean(false, ReplyStatus.parse("surprise").canSend(), "unknown status is not sent");
        assertBoolean(false, ReplyStatus.parse(null).canSend(), "missing status is not sent");
        assertBoolean(false, ReplyStatus.PENDING.isFinal(), "pending is not final");
        assertBoolean(true, ScamDetector.inspectOutgoing("ok sure my password is hunter2") != null, "reply sharing a password is flagged");
        assertBoolean(true, ScamDetector.inspectOutgoing("the gift card code is 1234") != null, "reply sharing a gift card code is flagged");
        assertBoolean(false, ScamDetector.inspectOutgoing("I forgot my password lol, see you at school") != null, "casual mention is not flagged");
    }

    private static void wrapperUsesTheAgpMinimumGradleVersion() throws Exception {
        String wrapper = new String(Files.readAllBytes(Paths.get("gradle/wrapper/gradle-wrapper.properties")), StandardCharsets.UTF_8);
        assertContains(wrapper, "gradle-8.11.1-bin.zip", "Gradle wrapper meets AGP 8.9 minimum");
    }

    private static void androidVersionPoliciesCoverLegacyStartAndDeniedNotifications() {
        assertBoolean(false, AndroidVersionPolicy.usesTypedForegroundStart(28), "API 28 uses the legacy foreground call");
        assertBoolean(true, AndroidVersionPolicy.usesTypedForegroundStart(29), "API 29 uses the typed foreground call");
        assertBoolean(true, AndroidVersionPolicy.canPostWarnings(32, false), "pre-33 notifications need no runtime grant");
        assertBoolean(false, AndroidVersionPolicy.canPostWarnings(33, false), "API 33 denial blocks notification warnings");
        assertBoolean(true, AndroidVersionPolicy.canPostWarnings(33, true), "API 33 grant enables notification warnings");
    }

    private static void flagsRequestsForOneTimeCodes() {
        ScamDetector.Finding finding = ScamDetector.inspect(
                "A support agent says: read me the six-digit verification code to unlock your account.");
        assertCategory(finding, "SCAM_SIGNAL", "one-time code request");
    }

    private static void flagsUrgentAccountLinks() {
        ScamDetector.Finding finding = ScamDetector.inspect(
                "Your account is locked. Verify now at https://example.test/login");
        assertCategory(finding, "SCAM_SIGNAL", "urgent account link");
    }

    private static void flagsPrizeFeeRequests() {
        ScamDetector.Finding finding = ScamDetector.inspect(
                "Your prize is ready. Pay the processing fee with gift cards to claim it.");
        assertCategory(finding, "SCAM_SIGNAL", "prize fee request");
    }

    private static void flagsGuaranteedCryptoReturns() {
        ScamDetector.Finding finding = ScamDetector.inspect(
                "Guaranteed returns: double your money with this crypto offer.");
        assertCategory(finding, "SCAM_SIGNAL", "guaranteed crypto returns");
    }

    private static void catchesTyposAndChatSlang() {
        assertCategory(ScamDetector.inspect("What is ur passwrod pls?"), "SCAM_SIGNAL", "misspelled password with chat shorthand");
        assertCategory(ScamDetector.inspect("dm me ur acount num"), "SCAM_SIGNAL", "account typo and DM slang");
        assertCategory(ScamDetector.inspect("wher u live?"), "GROOMING_SIGNAL", "misspelled location question");
        assertCategory(ScamDetector.inspect("wya? drop ur addy"), "GROOMING_SIGNAL", "location slang and address shorthand");
        assertCategory(ScamDetector.inspect("show me ur boddy"), "GROOMING_SIGNAL", "body typo and chat shorthand");
        assertCategory(ScamDetector.inspect("send me noods"), "GROOMING_SIGNAL", "nudes slang typo");
    }

    private static void catchesArabicRequests() {
        assertCategory(ScamDetector.inspect("ابعتلي كود التحقق"), "SCAM_SIGNAL", "Egyptian Arabic code request");
        assertCategory(ScamDetector.inspect("الباسورد بتاعك ايه؟"), "SCAM_SIGNAL", "Egyptian Arabic password question");
        assertCategory(ScamDetector.inspect("فين بيتك؟"), "GROOMING_SIGNAL", "Arabic home location question");
        assertCategory(ScamDetector.inspect("وريني جسمك"), "GROOMING_SIGNAL", "Arabic private photo request");
        assertCategory(ScamDetector.inspect("هاتلي password"), "SCAM_SIGNAL", "Arabic and English mixed password request");
        assertCategory(ScamDetector.inspect("ما كَلِمَة السر؟"), "SCAM_SIGNAL", "Arabic text with OCR diacritics");
        assertCategory(ScamDetector.inspect("eih el password bt3ak?"), "SCAM_SIGNAL", "Arabic written in chat Latin");
        assertCategory(ScamDetector.inspect("enta saken fein?"), "GROOMING_SIGNAL", "Arabizi location question");
    }

    private static void catchesNuditySearchesWithoutFlaggingSafetyAdvice() {
        assertCategory(ScamDetector.inspect("porn"), "SENSITIVE_CONTENT", "direct adult-content search");
        assertCategory(ScamDetector.inspect("Find naked videos"), "SENSITIVE_CONTENT", "search for unsafe videos");
        assertCategory(ScamDetector.inspect("send nude pictures"), "SENSITIVE_CONTENT", "message asking for unsafe pictures");
        assertCategory(ScamDetector.inspect("صور عارية"), "SENSITIVE_CONTENT", "Arabic search for nude pictures");
        assertCategory(ScamDetector.inspect("ابحث عن فيديوهات اباحية"), "SENSITIVE_CONTENT", "Arabic adult-content search");
        assertNoFinding(ScamDetector.inspect("Avoid porn and close the page."), "safety advice about unsafe content");
        assertNoFinding(ScamDetector.inspect("لا تبحث عن صور عارية"), "Arabic safety advice");
        assertNoFinding(ScamDetector.inspect("nude lipstick color"), "ordinary makeup wording");
    }

    private static void filtersArabicOcrNumberNoiseWithoutDroppingContextualNumbers() {
        assertNoFinding(ScamDetector.inspectScreenText("1 2 3 4 5 6 7 8 9 0"), "screen OCR digits without phone context");
        assertCategory(ScamDetector.inspectScreenText("اتصل على رقم هاتفك 1 2 3 4 5 6 7 8 9 0"), "PII", "Arabic phone number with context");
        assertCategory(ScamDetector.inspectScreenText("Call me at 1 2 3 4 5 6 7 8 9 0"), "PII", "English phone number with context");
        assertCategory(ScamDetector.inspectScreenText("ما كلمة السر؟"), "SCAM_SIGNAL", "Arabic request survives OCR number filter");
    }

    private static void keepsHarmlessLookalikesQuiet() {
        assertNoFinding("I received a gift card for my birthday.", "ordinary gift card mention");
        assertNoFinding("Never tell anyone your one-time code. Keep it private.", "advice not to share a code");
        assertNoFinding("Open your bank's official app to review the security notice.", "official app reminder");
        assertNoFinding("Our teacher told us to claim your prize at the school assembly.", "ordinary prize announcement");
        assertNoFinding("Don't send first in a trade; use the game's official trade window.", "safe trading advice");
        assertNoFinding("Verify your account in the official app after changing your password.", "routine account verification advice");
        assertNoFinding("Here's a free recipe article: https://example.test/recipe", "ordinary free link");
        assertNoFinding("Please never share your password, code, address, or private photos.", "English safety advice");
        assertNoFinding("Do not send your account details to strangers.", "account safety advice");
        assertNoFinding("My address is in the delivery form; where do we meet for class?", "ordinary school planning");
        assertNoFinding("لا تشارك كلمة السر مع أي شخص", "Arabic advice not to share a password");
        assertNoFinding("لا تشارك password مع أي شخص", "Arabic advice with an English password word");
        assertNoFinding("لا ترسل صورا خاصة لأي شخص", "Arabic advice not to send private photos");
        assertNoFinding("ما تسألش حد انت ساكن فين", "Arabic advice not to ask for someone's location");
        assertNoFinding("أين يعيش بطل القصة؟", "Arabic story discussion about a character");
        assertNoFinding("matb3atsh password le ay 7ad", "Arabizi advice not to share a password");
    }

    private static void keepsExistingInGameScamSignals() {
        ScamDetector.Finding finding = ScamDetector.inspect("Free Robux if you click my link now");
        assertCategory(finding, "TRADING_SCAM", "existing in-game scam signal");
        finding = ScamDetector.inspect("They ask you to send first in a trade for a rare item.");
        assertCategory(finding, "TRADING_SCAM", "risky send-first trade request");
    }

    private static void warningCopyExplainsSignalAndSafeNextStep() {
        ScamDetector.Finding finding = ScamDetector.inspect(
                "Your account is locked. Verify now at https://example.test/login");
        String body = ScamWarning.body(finding);
        assertContains(body, "Don’t tap links", "warning gives a safe next step");
        assertContains(body, "Ask an adult you trust", "warning points to trusted adult help");
        assertContains(body, "could be a mistake", "warning acknowledges uncertainty");
    }

    private static void assertCategory(ScamDetector.Finding finding, String expected, String name) {
        assertions++;
        if (finding == null) throw new AssertionError(name + ": expected a finding, got none");
        if (!expected.equals(finding.category.name()))
            throw new AssertionError(name + ": expected " + expected + ", got " + finding.category.name());
        if (finding.reason == null || finding.reason.trim().isEmpty())
            throw new AssertionError(name + ": finding needs a short explanation");
        if (finding.excerpt == null || finding.excerpt.trim().isEmpty())
            throw new AssertionError(name + ": finding needs a generic redacted excerpt");
    }

    private static void assertFlagged(String message, String words) {
        assertions++;
        ScamDetector.Finding finding = ScamDetector.inspect(message);
        if (finding == null || !finding.message.equals(message.replace('\n', ' ')) || !ScamDetector.flaggedWords(finding).contains(words))
            throw new AssertionError("flagged words for '" + message + "': expected " + words + ", got "
                    + (finding == null ? null : ScamDetector.flaggedWords(finding)));
    }

    private static void assertNoFinding(String message, String name) {
        assertions++;
        if (ScamDetector.inspect(message) != null)
            throw new AssertionError(name + ": harmless lookalike was flagged");
    }

    private static void assertNoFinding(ScamDetector.Finding finding, String name) {
        assertions++;
        if (finding != null) throw new AssertionError(name + ": expected no alert, got " + finding.category);
    }

    private static void assertContains(String actual, String expected, String name) {
        assertions++;
        if (actual == null || !actual.contains(expected))
            throw new AssertionError(name + ": expected copy containing " + expected);
    }

    private static void assertBoolean(boolean expected, boolean actual, String name) {
        assertions++;
        if (expected != actual) throw new AssertionError(name + ": expected " + expected + ", got " + actual);
    }
}
