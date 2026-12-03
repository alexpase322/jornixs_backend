package com.apv.chronotrack.payroll;

import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.TimeLog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkedTimeTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 4, 6);
    /** 30 minutes on work days of 6 hours or more, since the start of the year. */
    private static final List<WorkedTime.Rule> THIRTY_MINUTES = List.of(new WorkedTime.Rule(LocalDate.of(2026, 1, 1), 30, 360));

    @Test
    @DisplayName("Without a rule only the punched lunch is taken off")
    void noRule() {
        List<TimeLog> logs = day(MONDAY, "08:00", "12:00", "12:45", "17:00");
        WorkedTime.Day day = single(logs, List.of());
        assertEquals(495, day.workedMinutes());
        assertEquals(45, day.lunchTakenMinutes());
        assertEquals(45, day.lunchDeductedMinutes());
        assertEquals(495, day.paidMinutes());
        assertFalse(day.ruleApplied());
        assertEquals(8.25, WorkedTime.paidHours(logs, List.of()));
    }

    @Test
    @DisplayName("No lunch punched: the company's minutes are taken off")
    void ruleWithoutPunches() {
        WorkedTime.Day day = single(day(MONDAY, "08:00", null, null, "17:00"), THIRTY_MINUTES);
        assertEquals(540, day.workedMinutes());
        assertEquals(0, day.lunchTakenMinutes());
        assertEquals(30, day.lunchDeductedMinutes());
        assertEquals(510, day.paidMinutes());
        assertTrue(day.ruleApplied());
    }

    @Test
    @DisplayName("Lunch shorter than the rule: the company's minutes are taken off")
    void shorterLunchThanRule() {
        // On site 9 hours, 20 minutes of lunch punched
        WorkedTime.Day day = single(day(MONDAY, "08:00", "12:00", "12:20", "17:00"), THIRTY_MINUTES);
        assertEquals(520, day.workedMinutes());
        assertEquals(30, day.lunchDeductedMinutes());
        assertEquals(510, day.paidMinutes());
        assertTrue(day.ruleApplied());
    }

    @Test
    @DisplayName("Lunch longer than the rule: all of the time taken is taken off")
    void longerLunchThanRule() {
        WorkedTime.Day day = single(day(MONDAY, "08:00", "12:00", "12:50", "17:00"), THIRTY_MINUTES);
        assertEquals(490, day.workedMinutes());
        assertEquals(50, day.lunchTakenMinutes());
        assertEquals(50, day.lunchDeductedMinutes());
        assertEquals(490, day.paidMinutes());
        assertFalse(day.ruleApplied());
    }

    @Test
    @DisplayName("A work day shorter than the rule's minimum is left alone")
    void shortDay() {
        WorkedTime.Day day = single(day(MONDAY, "08:00", null, null, "12:00"), THIRTY_MINUTES);
        assertEquals(240, day.paidMinutes());
        assertEquals(0, day.lunchDeductedMinutes());
    }

    @Test
    @DisplayName("A rule does not reach back before its start date, and the latest rule wins")
    void rulesByDate() {
        List<WorkedTime.Rule> rules = List.of(
                new WorkedTime.Rule(LocalDate.of(2026, 4, 7), 30, 0),
                new WorkedTime.Rule(LocalDate.of(2026, 4, 8), 60, 0),
                new WorkedTime.Rule(LocalDate.of(2026, 4, 9), 0, 0));
        List<TimeLog> week = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            week.addAll(day(MONDAY.plusDays(i), "08:00", null, null, "16:00"));
        }
        List<WorkedTime.Day> days = WorkedTime.days(week, rules);
        assertEquals(480, days.get(0).paidMinutes(), "Monday is before the first rule");
        assertEquals(450, days.get(1).paidMinutes(), "Tuesday: 30 minutes");
        assertEquals(420, days.get(2).paidMinutes(), "Wednesday: 60 minutes");
        assertEquals(480, days.get(3).paidMinutes(), "Thursday: the rule was turned off");
        assertEquals(30.5, WorkedTime.paidHours(week, rules));
    }

    @Test
    @DisplayName("A night shift that ends after midnight is one work day")
    void nightShift() {
        List<TimeLog> logs = List.of(
                log(EventType.INGRESO, MONDAY.atTime(22, 0)),
                log(EventType.SALIDA, MONDAY.plusDays(1).atTime(6, 0)));
        List<WorkedTime.Day> days = WorkedTime.days(logs, THIRTY_MINUTES);
        assertEquals(1, days.size());
        assertEquals(MONDAY, days.get(0).date());
        assertEquals(450, days.get(0).paidMinutes());
    }

    @Test
    @DisplayName("A clock-in with no clock-out is not counted")
    void openShift() {
        List<TimeLog> logs = List.of(log(EventType.INGRESO, MONDAY.atTime(8, 0)));
        assertEquals(0, WorkedTime.paidMinutes(logs, THIRTY_MINUTES));
    }

    private static WorkedTime.Day single(List<TimeLog> logs, List<WorkedTime.Rule> rules) {
        List<WorkedTime.Day> days = WorkedTime.days(logs, rules);
        assertEquals(1, days.size());
        return days.get(0);
    }

    /** Clock-in, optional lunch start and end, clock-out, as "HH:mm". */
    private static List<TimeLog> day(LocalDate date, String in, String lunchStart, String lunchEnd, String out) {
        List<TimeLog> logs = new ArrayList<>();
        logs.add(log(EventType.INGRESO, at(date, in)));
        if (lunchStart != null) {
            logs.add(log(EventType.INICIO_ALMUERZO, at(date, lunchStart)));
            logs.add(log(EventType.FINAL_ALMUERZO, at(date, lunchEnd)));
        }
        logs.add(log(EventType.SALIDA, at(date, out)));
        return logs;
    }

    private static LocalDateTime at(LocalDate date, String time) {
        String[] parts = time.split(":");
        return date.atTime(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
    }

    private static TimeLog log(EventType type, LocalDateTime timestamp) {
        TimeLog log = new TimeLog();
        log.setEventType(type);
        log.setTimestamp(timestamp);
        return log;
    }
}
