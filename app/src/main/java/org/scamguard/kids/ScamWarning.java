package org.scamguard.kids;

/** Short, child-friendly warning text shared by overlays, notifications, and history. */
final class ScamWarning {
    private ScamWarning() { }

    static String title(ScamDetector.Finding finding) {
        switch (finding.category) {
            case PII:
                return "Keep your info private";
            case TRADING_SCAM:
                return "Pause before trading";
            case SCAM_SIGNAL:
                return "This could be a scam";
            case GROOMING_SIGNAL:
                return "This chat may be unsafe";
            case SENSITIVE_CONTENT:
                return "Screen blurred for safety";
            case WEB_THREAT:
                return "This website may be fake";
            case ADULT_WEBSITE:
                return "This website isn't for kids";
            default:
                return "Pause before you reply";
        }
    }

    static String body(ScamDetector.Finding finding) {
        switch (finding.category) {
            case PII:
                return "This message may ask for private info. Don’t share it. Ask an adult you trust. It could be a mistake.";
            case TRADING_SCAM:
                return "This trade may be a trick. Don’t send an item or money first. Ask an adult you trust. It could be a mistake.";
            case SCAM_SIGNAL:
                return "This message may be trying to trick you. Don’t tap links or share passwords or codes. Ask an adult you trust. It could be a mistake.";
            case GROOMING_SIGNAL:
                return "Someone may be asking for photos, your location, or secrets. Don’t send them. Stop chatting and tell an adult you trust. It could be a mistake.";
            case SENSITIVE_CONTENT:
                return "This screen may show an unsafe picture. It’s blurred now. Press Back to leave, then tell an adult you trust. It could be a mistake.";
            case WEB_THREAT:
                return "This link may be a fake page that steals logins. Don’t sign in or enter info. Ask an adult you trust. It could be a mistake.";
            case ADULT_WEBSITE:
                return "This website may show adult content. Press Back to leave and tell an adult you trust. It could be a mistake.";
            default:
                return "This message might not be safe. Pause and ask an adult you trust. It could be a mistake.";
        }
    }

    static String historyReason(ScamDetector.Finding finding) {
        switch (finding.category) {
            case PII:
                return "A message may ask for private information.";
            case TRADING_SCAM:
                return "A trade offer may be a trick.";
            case SCAM_SIGNAL:
                return "A message may be trying to trick you.";
            case GROOMING_SIGNAL:
                return "Someone may be asking for photos, location, or secrets.";
            case SENSITIVE_CONTENT:
                return "A picture may be unsafe.";
            case WEB_THREAT:
                return "A link may be a fake or dangerous website.";
            case ADULT_WEBSITE:
                return "A website may show adult content.";
            default:
                return "Something in a message may be unsafe.";
        }
    }
}
