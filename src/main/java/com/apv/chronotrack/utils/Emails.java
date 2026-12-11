package com.apv.chronotrack.utils;

import java.util.Locale;

/** An e-mail is the same in capitals or small letters. New ones are saved in small letters. */
public final class Emails {

    private Emails() {
    }

    public static String normalize(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}
