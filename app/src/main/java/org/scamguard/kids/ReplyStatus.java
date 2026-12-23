package org.scamguard.kids;

/** Parent decision on a flagged reply. Anything but APPROVED keeps the reply unsent (fail closed). */
enum ReplyStatus {
    PENDING, APPROVED, DENIED, EXPIRED, UNKNOWN;

    static ReplyStatus parse(String value) {
        if (value == null) return UNKNOWN;
        switch (value) {
            case "pending": return PENDING;
            case "approved": return APPROVED;
            case "denied": return DENIED;
            case "expired": return EXPIRED;
            default: return UNKNOWN;
        }
    }

    boolean canSend() { return this == APPROVED; }
    boolean isFinal() { return this == APPROVED || this == DENIED || this == EXPIRED; }
}
