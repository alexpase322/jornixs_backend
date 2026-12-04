package com.apv.chronotrack.service;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.utils.ScanTokens;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Checks a worker's e-mail and password on a scanned sign. Every failure looks the same from
 * outside, whether the e-mail exists or not, and failures are limited per e-mail.
 */
@Service
public class ScanLoginService {

    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);
    /** E-mails remembered at once; the one not tried for longest is forgotten first. */
    static final int MAX_EMAILS = 10_000;
    private static final int MAX_LENGTH = 255;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;
    // Checked when there is no account to check, so both cases take the same time
    private final String unusableHash;

    private final Map<String, Deque<Instant>> failures = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
            return size() > MAX_EMAILS;
        }
    };

    public ScanLoginService(UserRepository userRepository, PasswordEncoder passwordEncoder, Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
        this.unusableHash = passwordEncoder.encode(ScanTokens.newToken(256));
    }

    public User authenticate(String email, String password) {
        String typed = email == null ? "" : email.trim();
        if (typed.isEmpty() || password == null || password.isEmpty()
                || typed.length() > MAX_LENGTH || password.length() > MAX_LENGTH) {
            throw badLogin();
        }
        String key = typed.toLowerCase(Locale.ROOT);
        if (!countAttempt(key)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS", "Too many attempts. Wait 15 minutes and try again.");
        }
        // Phones like to capitalize the first letter
        User worker = userRepository.findByEmail(typed)
                .or(() -> userRepository.findByEmail(key))
                .filter(ScanDeviceService::isActiveWorker)
                .orElse(null);
        boolean matches = passwordEncoder.matches(password, worker != null ? worker.getPasswordHash() : unusableHash);
        if (worker == null || !matches) {
            throw badLogin();
        }
        forget(key);
        return worker;
    }

    /** Counts as a failure until the password proves right, so attempts sent together count too. */
    private synchronized boolean countAttempt(String key) {
        Instant now = clock.instant();
        Deque<Instant> recent = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!recent.isEmpty() && !recent.peekFirst().isAfter(now.minus(WINDOW))) {
            recent.removeFirst();
        }
        if (recent.size() >= MAX_FAILURES) {
            return false;
        }
        recent.addLast(now);
        return true;
    }

    private synchronized void forget(String key) {
        failures.remove(key);
    }

    private static ApiException badLogin() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "BAD_LOGIN", "The e-mail or the password is not correct.");
    }
}
