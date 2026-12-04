package com.apv.chronotrack.platform;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/** Attempts allowed per key in a sliding window. In memory, like the limit of the scan sign-in. */
final class AttemptLimiter {

    private final int max;
    private final Duration window;
    private final Clock clock;
    private final Map<String, Deque<Instant>> attempts;

    /** @param maxKeys keys remembered at once; the one not tried for longest is forgotten first */
    AttemptLimiter(int max, Duration window, int maxKeys, Clock clock) {
        this.max = max;
        this.window = window;
        this.clock = clock;
        this.attempts = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
                return size() > maxKeys;
            }
        };
    }

    /** Counts as a failure until it proves right (see {@link #forget}), so attempts sent together count too. */
    synchronized boolean tryAttempt(String key) {
        Instant now = clock.instant();
        Deque<Instant> recent = attempts.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!recent.isEmpty() && !recent.peekFirst().isAfter(now.minus(window))) {
            recent.removeFirst();
        }
        if (recent.size() >= max) {
            return false;
        }
        recent.addLast(now);
        return true;
    }

    synchronized void forget(String key) {
        attempts.remove(key);
    }
}
