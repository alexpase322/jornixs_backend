package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.PlatformAudit;
import org.springframework.http.HttpStatus;

/** Why the owner does something to a customer. Asked for every change, kept in the audit. */
public final class PlatformReason {

    private static final int SHORTEST = 3;

    /** Body of the actions that need nothing else. */
    public record Body(String reason) {
    }

    private PlatformReason() {
    }

    /** The reason without spaces around it. */
    public static String require(String reason) {
        String text = reason == null ? "" : reason.trim();
        if (text.length() < SHORTEST || text.length() > PlatformAudit.REASON_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REASON",
                    "Write the reason, in " + SHORTEST + " to " + PlatformAudit.REASON_LENGTH + " characters.");
        }
        return text;
    }
}
