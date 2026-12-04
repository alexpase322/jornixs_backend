package com.apv.chronotrack.platform;

import com.apv.chronotrack.utils.AfterCommit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Keeps the platform-wide figures for a moment, because they read every company. Emptied when
 * something is done in the panel, so the owner always sees the result of an action.
 */
@Component
@RequiredArgsConstructor
public class PlatformCache {

    /** Half a minute: the overview is made from the companies list, so together they stay under a minute. */
    static final Duration LIFETIME = Duration.ofSeconds(30);

    private record Entry(Object value, long generation, Instant until) {
    }

    private final Clock clock;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();

    @SuppressWarnings("unchecked") // each key always has the same type
    public <T> T get(String key, Supplier<T> loader) {
        Instant now = clock.instant();
        long current = generation.get(); // read before loading: what is emptied meanwhile is not kept
        Entry entry = entries.get(key);
        if (entry != null && entry.generation() == current && now.isBefore(entry.until())) {
            return (T) entry.value();
        }
        T value = loader.get();
        entries.put(key, new Entry(value, current, now.plus(LIFETIME)));
        return value;
    }

    /** When the current transaction is committed; at once when there is none. */
    public void clearAfterCommit() {
        AfterCommit.run(generation::incrementAndGet);
    }
}
