package org.scamguard.kids;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Patterns;

/** Stores one trusted adult email locally for child-initiated help messages. */
final class TrustedAdultStore {
    private static final String PREFS = "trusted_adult_contact";
    private static final String EMAIL = "email";

    private TrustedAdultStore() { }

    static String getEmail(Context context) {
        String stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(EMAIL, "");
        return stored == null ? "" : stored.trim();
    }

    static boolean isValidEmail(String email) {
        return email != null && Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches();
    }

    static boolean saveEmail(Context context, String email) {
        String cleaned = email == null ? "" : email.trim();
        if (!isValidEmail(cleaned)) return false;
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(EMAIL, cleaned).commit();
    }

    static void clear(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        preferences.edit().remove(EMAIL).commit();
    }
}
