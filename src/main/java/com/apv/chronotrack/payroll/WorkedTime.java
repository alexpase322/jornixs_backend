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

    /** Paid time per work day, in date order. */
    public static List<Day> days(List<TimeLog> logs, List<Rule> rules) {
        List<TimeLog> sorted = new ArrayList<>(logs);
        sorted.sort(Comparator.comparing(TimeLog::getTimestamp));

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
                        shiftDay = at.toLocalDate();
                    }
                    lunchStart = null;
                    workStart = at;
                }
            } else if (event == EventType.SALIDA || event == EventType.INICIO_ALMUERZO) {
                if (workStart != null) {
                    totals.computeIfAbsent(shiftDay, d -> new long[2])[0] += Duration.between(workStart, at).toMinutes();
                    workStart = null;
                    lunchStart = event == EventType.INICIO_ALMUERZO ? at : null;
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
        return days(logs, rules).stream().mapToLong(Day::paidMinutes).sum();
    }

    /** Paid hours rounded to two decimals, the unit used by the reports. */
    public static double paidHours(List<TimeLog> logs, List<Rule> rules) {
        return toHours(paidMinutes(logs, rules));
    }

    public static double toHours(long minutes) {
        return Math.round((minutes / 60.0) * 100.0) / 100.0;
    }
}
