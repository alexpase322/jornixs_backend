package com.apv.chronotrack.platform;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformCacheTest {

    private final PlatformApiSupport.TestClock clock = new PlatformApiSupport.TestClock();
    private final PlatformCache cache = new PlatformCache(clock);
    private final AtomicInteger loads = new AtomicInteger();

    @AfterEach
    void endTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private int get(String key) {
        return cache.get(key, loads::incrementAndGet);
    }

    @Test
    void isKeptForHalfAMinuteAndEachKeyByItself() {
        assertTrue(PlatformCache.LIFETIME.compareTo(Duration.ofSeconds(60)) <= 0);
        assertEquals(1, get("a"));
        assertEquals(2, get("b"));
        clock.now = clock.now.plus(PlatformCache.LIFETIME).minusMillis(1);
        assertEquals(1, get("a"));
        clock.now = clock.now.plusMillis(1);
        assertEquals(3, get("a"));
    }

    @Test
    void isEmptiedAtOnceWithoutATransaction() {
        assertEquals(1, get("a"));
        cache.clearAfterCommit();
        assertEquals(2, get("a"));
    }

    @Test
    void isEmptiedWhenTheTransactionIsCommitted() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertEquals(1, get("a"));
        cache.clearAfterCommit();
        assertEquals(1, get("a"));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(2, get("a"));
    }

    @Test
    void whatWasReadBeforeAChangeIsNotKeptAfterIt() {
        assertEquals(1, cache.<Integer>get("a", () -> {
            cache.clearAfterCommit(); // somebody else, while this was loading
            return loads.incrementAndGet();
        }));
        assertEquals(2, get("a"));
    }
}
