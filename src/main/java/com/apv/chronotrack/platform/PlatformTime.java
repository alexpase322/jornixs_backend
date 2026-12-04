package com.apv.chronotrack.platform;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** Every time of the platform panel is UTC. */
public final class PlatformTime {

    private PlatformTime() {
    }

    public static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock.withZone(ZoneOffset.UTC)).truncatedTo(ChronoUnit.MICROS);
    }

    /** UTC moment of a time the application stored in the server's own zone (most creation dates). */
    public static LocalDateTime fromServer(LocalDateTime stored) {
        return convert(stored, ZoneId.systemDefault(), ZoneOffset.UTC);
    }

    /** The other way around, to compare with such a time. */
    public static LocalDateTime toServer(LocalDateTime utc) {
        return convert(utc, ZoneOffset.UTC, ZoneId.systemDefault());
    }

    private static LocalDateTime convert(LocalDateTime time, ZoneId from, ZoneId to) {
        return time == null ? null : time.atZone(from).withZoneSameInstant(to).toLocalDateTime();
    }
}
