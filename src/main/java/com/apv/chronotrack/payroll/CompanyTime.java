package com.apv.chronotrack.payroll;

import com.apv.chronotrack.models.Company;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.function.Function;

/**
 * A company's local days. Timestamps are stored in UTC; a company with a time zone counts its
 * days and weeks in that zone from the moment the zone was set. Events before that, and companies
 * with no zone, keep the UTC date, so weeks that were already paid do not change.
 */
public final class CompanyTime {

    private CompanyTime() {
    }

    /** The company's zone, or null when it has none. */
    public static ZoneId zoneOf(Company company) {
        if (company == null || company.getTimeZone() == null || company.getTimeZone().isBlank()) {
            return null;
        }
        try {
            return ZoneId.of(company.getTimeZone());
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** Resolves the local date of a UTC timestamp for this company. */
    public static Function<LocalDateTime, LocalDate> dayOf(Company company) {
        ZoneId zone = zoneOf(company);
        if (zone == null) {
            return LocalDateTime::toLocalDate;
        }
        LocalDateTime since = company.getTimeZoneSince();
        return at -> since != null && at.isBefore(since) ? at.toLocalDate() : convert(at, zone).toLocalDate();
    }

    public static LocalDate today(Company company, Clock clock) {
        return dayOf(company).apply(LocalDateTime.now(clock.withZone(ZoneOffset.UTC)));
    }

    /** The UTC moment a local day starts. */
    public static LocalDateTime startOfDay(Company company, LocalDate day) {
        ZoneId zone = zoneOf(company);
        if (zone == null) {
            return day.atStartOfDay();
        }
        LocalDateTime start = LocalDateTime.ofInstant(day.atStartOfDay(zone).toInstant(), ZoneOffset.UTC);
        LocalDateTime since = company.getTimeZoneSince();
        return since != null && start.isBefore(since) ? day.atStartOfDay() : start;
    }

    /** A UTC timestamp on the company's wall clock, for display. UTC when the company has no zone. */
    public static LocalDateTime toLocal(Company company, LocalDateTime utc) {
        ZoneId zone = zoneOf(company);
        return zone == null ? utc : convert(utc, zone);
    }

    private static LocalDateTime convert(LocalDateTime utc, ZoneId zone) {
        return utc.atZone(ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDateTime();
    }
}
