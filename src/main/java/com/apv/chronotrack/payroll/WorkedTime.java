package com.apv.chronotrack.payroll;

import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.TimeLog;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Turns clock events into paid time, one work day at a time.
 *
 * <p>Time between clock-in and clock-out counts as worked, except the lunch break the worker
 * punched. When the company has a lunch rule, at least the rule's minutes are taken off every
 * work day that is long enough: a worker who punches a shorter lunch, or none, is still deducted
 * the company's minutes, and a worker who takes longer is deducted what they actually took.
 */
public final class WorkedTime {

    private WorkedTime() {
    }

    /**
     * The company's lunch rule from a given date on.
     *
     * @param lunchMinutes    minutes taken off each qualifying work day; 0 turns the rule off
     * @param minShiftMinutes the rule only applies to days with at least this much time on site
     *                        (worked time plus punched lunch)
     */
    public record Rule(LocalDate effectiveFrom, int lunchMinutes, int minShiftMinutes) {
    }

    /**
     * One work day. A shift belongs to the day it started on, so a night shift that ends after
     * midnight is one day.
     *
     * @param workedMinutes        time between clock-in and clock-out, without the punched lunch
     * @param lunchTakenMinutes    lunch the worker punched
     * @param lunchDeductedMinutes lunch taken off in total: the punched lunch or the rule's minutes,
     *                             whichever is larger
     * @param paidMinutes          worked time minus whatever the rule added on top of the punched lunch
     */
    public record Day(LocalDate date, long workedMinutes, long lunchTakenMinutes, long lunchDeductedMinutes, long paidMinutes) {

        /** True when the rule took off more than the worker punched. */
        public boolean ruleApplied() {
            return lunchDeductedMinutes > lunchTakenMinutes;
        }
    }

    /** The rule in force on a date: the latest one that starts on or before it. Null when there is none. */
    public static Rule ruleFor(LocalDate date, List<Rule> rules) {
        Rule match = null;
        if (rules != null) {
            for (Rule rule : rules) {
                if (!rule.effectiveFrom().isAfter(date)
                        && (match == null || !rule.effectiveFrom().isBefore(match.effectiveFrom()))) {
                    match = rule;
                }
            }
        }
        return match;
    }

    /**
     * Consecutive events that count together: a clock-in and everything up to its clock-out. A
     * closing event that closes nothing stands alone.
     */
    public record Shift(LocalDate day, List<TimeLog> logs) {
    }

    /** Splits events into shifts the same way {@link #days} counts them, in time order. */
    public static List<Shift> shifts(List<TimeLog> logs, Function<LocalDateTime, LocalDate> dayOf) {
        List<Shift> shifts = new ArrayList<>();
        boolean working = false;
        boolean onLunch = false;
        for (TimeLog log : sorted(logs)) {
            EventType event = log.getEventType();
            boolean starts = event == EventType.INGRESO || event == EventType.FINAL_ALMUERZO
                    ? !working && !(event == EventType.FINAL_ALMUERZO && onLunch)
                    : !working && !onLunch;
            if (starts || shifts.isEmpty()) {
                shifts.add(new Shift(dayOf.apply(log.getTimestamp()), new ArrayList<>()));
            }
            shifts.get(shifts.size() - 1).logs().add(log);
            if (event == EventType.INGRESO || event == EventType.FINAL_ALMUERZO) {
                working = true;
                onLunch = false;
            } else if (working) {
                working = false;
                onLunch = event == EventType.INICIO_ALMUERZO;
            } else if (endsLunch(log)) {
                onLunch = false;
            }
        }
        return shifts;
    }

    /**
     * The events of a work week that a date range covers. A shift goes with its day as a whole, and
     * a day outside its own week counts as the nearest day of the week, so two consecutive ranges
     * never lose a shift or count it twice.
     */
    public static List<TimeLog> inRange(List<TimeLog> weekLogs, LocalDate weekStart, LocalDate weekEnd,
                                        LocalDate start, LocalDate end, Function<LocalDateTime, LocalDate> dayOf) {
        if (!weekStart.isBefore(start) && !weekEnd.isAfter(end)) {
            return weekLogs;
        }
        List<TimeLog> covered = new ArrayList<>();
        for (Shift shift : shifts(weekLogs, dayOf)) {
            LocalDate day = withinWeek(shift.day(), weekStart, weekEnd);
            if (!day.isBefore(start) && !day.isAfter(end)) {
                covered.addAll(shift.logs());
            }
        }
        return covered;
    }

    /** The shift's day, or the nearest day of its week when the two do not match. */
    public static LocalDate withinWeek(LocalDate day, LocalDate weekStart, LocalDate weekEnd) {
        return day.isBefore(weekStart) ? weekStart : day.isAfter(weekEnd) ? weekEnd : day;
    }

    private static List<TimeLog> sorted(List<TimeLog> logs) {
        List<TimeLog> sorted = new ArrayList<>(logs);
        sorted.sort(Comparator.comparing(TimeLog::getTimestamp)
                .thenComparing(TimeLog::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        return sorted;
    }

    /** A clock-out during lunch ends it. Older rows (no source) keep counting the way they always did. */
    private static boolean endsLunch(TimeLog log) {
        return log.getEventType() == EventType.SALIDA && log.getSource() != null;
    }

    /** Paid time per work day, in date order. */
    public static List<Day> days(List<TimeLog> logs, List<Rule> rules) {
        return days(logs, rules, LocalDateTime::toLocalDate);
    }

    /** @param dayOf the local date of a timestamp, see {@link CompanyTime#dayOf} */
    public static List<Day> days(List<TimeLog> logs, List<Rule> rules, Function<LocalDateTime, LocalDate> dayOf) {
        List<TimeLog> sorted = sorted(logs);

        // date -> {worked minutes, punched lunch minutes}
        Map<LocalDate, long[]> totals = new LinkedHashMap<>();
        LocalDateTime workStart = null;
        LocalDateTime lunchStart = null;
        LocalDate shiftDay = null;

        for (TimeLog log : sorted) {
            EventType event = log.getEventType();
            LocalDateTime at = log.getTimestamp();

            if (event == EventType.INGRESO || event == EventType.FINAL_ALMUERZO) {
                // Starts counting only if not already counting, so a repeated event is ignored.
                if (workStart == null) {
                    boolean backFromLunch = event == EventType.FINAL_ALMUERZO && lunchStart != null && shiftDay != null;
                    if (backFromLunch) {
                        totals.computeIfAbsent(shiftDay, d -> new long[2])[1] += Duration.between(lunchStart, at).toMinutes();
                    } else {
                        // A clock-in (or a stray "end lunch" with no lunch open) starts a new work day
                        shiftDay = dayOf.apply(at);
                    }
                    lunchStart = null;
                    workStart = at;
                }
            } else if (event == EventType.SALIDA || event == EventType.INICIO_ALMUERZO) {
                if (workStart != null) {
                    totals.computeIfAbsent(shiftDay, d -> new long[2])[0] += Duration.between(workStart, at).toMinutes();
                    workStart = null;
                    lunchStart = event == EventType.INICIO_ALMUERZO ? at : null;
                } else if (endsLunch(log)) {
                    lunchStart = null;
                }
            }
        }

        List<Day> days = new ArrayList<>();
        totals.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> days.add(toDay(entry.getKey(), entry.getValue()[0], entry.getValue()[1], rules)));
        return days;
    }

    private static Day toDay(LocalDate date, long worked, long lunchTaken, List<Rule> rules) {
        Rule rule = ruleFor(date, rules);
        boolean applies = rule != null
                && rule.lunchMinutes() > 0
                && worked > 0
                && worked + lunchTaken >= rule.minShiftMinutes();
        long deducted = applies ? Math.max(lunchTaken, rule.lunchMinutes()) : lunchTaken;
        long paid = Math.max(0, worked - (deducted - lunchTaken));
        return new Day(date, worked, lunchTaken, deducted, paid);
    }

    public static long paidMinutes(List<TimeLog> logs, List<Rule> rules) {
        return paidMinutes(logs, rules, LocalDateTime::toLocalDate);
    }

    public static long paidMinutes(List<TimeLog> logs, List<Rule> rules, Function<LocalDateTime, LocalDate> dayOf) {
        return days(logs, rules, dayOf).stream().mapToLong(Day::paidMinutes).sum();
    }

    /** Paid hours rounded to two decimals, the unit used by the reports. */
    public static double paidHours(List<TimeLog> logs, List<Rule> rules) {
        return toHours(paidMinutes(logs, rules));
    }

    public static double paidHours(List<TimeLog> logs, List<Rule> rules, Function<LocalDateTime, LocalDate> dayOf) {
        return toHours(paidMinutes(logs, rules, dayOf));
    }

    public static double toHours(long minutes) {
        return Math.round((minutes / 60.0) * 100.0) / 100.0;
    }
}
