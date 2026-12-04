package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAdmin;
import com.apv.chronotrack.utils.ScanTokens;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Sign-ins waiting for their second step. In memory: after a restart the password is asked again.
 * Only a right password starts one.
 */
@Component
class PlatformChallenges {

    static final Duration LIFETIME = Duration.ofMinutes(5);
    static final int MAX_CODES = 5;
    private static final int MAX_CHALLENGES = 1_000;
    private static final int TOKEN_BITS = 256;

    /** @param passwordHash the one that was checked: a new password ends the sign-in */
    record Challenge(String key, long adminId, String email, String passwordHash, LocalDateTime expiresAt, boolean setupRequired) {
    }

    record Issued(String token, LocalDateTime expiresAt) {
    }

    private static final class Pending {
        private final Challenge challenge;
        private byte[] newSecret;
        private int codes;

        private Pending(Challenge challenge) {
            this.challenge = challenge;
        }
    }

    private final Clock clock;
    private final Map<String, Pending> entries = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Pending> eldest) {
            return size() > MAX_CHALLENGES;
        }
    };

    PlatformChallenges(Clock clock) {
        this.clock = clock;
    }

    synchronized Issued issue(PlatformAdmin admin) {
        String token = ScanTokens.newToken(TOKEN_BITS);
        String key = ScanTokens.sha256(token);
        LocalDateTime expiresAt = PlatformTime.now(clock).plus(LIFETIME);
        entries.put(key, new Pending(new Challenge(key, admin.getId(), admin.getEmail(), admin.getPasswordHash(), expiresAt,
                admin.getTotpConfirmedAt() == null)));
        return new Issued(token, expiresAt);
    }

    synchronized Optional<Challenge> find(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String key = ScanTokens.sha256(token);
        Pending entry = entries.get(key);
        if (entry != null && !entry.challenge.expiresAt().isAfter(PlatformTime.now(clock))) {
            entries.remove(key);
            return Optional.empty();
        }
        return Optional.ofNullable(entry).map(found -> found.challenge);
    }

    /** The authenticator secret being set up: the same one for as long as the challenge lives. Null when it ended. */
    synchronized byte[] newSecret(Challenge challenge) {
        Pending entry = entries.get(challenge.key());
        if (entry == null) {
            return null;
        }
        if (entry.newSecret == null) {
            entry.newSecret = Totp.newSecret();
        }
        return entry.newSecret;
    }

    /** Null when the set-up was not started. */
    synchronized byte[] startedSecret(Challenge challenge) {
        Pending entry = entries.get(challenge.key());
        return entry == null ? null : entry.newSecret;
    }

    /** Counted before the code is looked at, so codes sent together count too. */
    synchronized boolean tryCode(Challenge challenge) {
        Pending entry = entries.get(challenge.key());
        return entry != null && ++entry.codes <= MAX_CODES;
    }

    /** The challenge dies with the last code it allows. */
    synchronized void wrongCode(Challenge challenge) {
        Pending entry = entries.get(challenge.key());
        if (entry != null && entry.codes >= MAX_CODES) {
            entries.remove(challenge.key());
        }
    }

    synchronized void end(Challenge challenge) {
        entries.remove(challenge.key());
    }
}
