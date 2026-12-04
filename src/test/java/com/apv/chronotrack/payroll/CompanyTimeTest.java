package com.apv.chronotrack.payroll;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.TimeLog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompanyTimeTest {

    private static final LocalDateTime SUNDAY_NIGHT = LocalDateTime.parse("2026-11-09T03:00"); // Sunday 10 pm in New York

    @Test
    @DisplayName("No zone keeps UTC days; a zone counts local days, but only from when it was set")
    void days() {
        assertEquals(LocalDate.parse("2026-11-09"), CompanyTime.dayOf(company(null, null)).apply(SUNDAY_NIGHT));
        assertEquals(LocalDate.parse("2026-11-09"), CompanyTime.dayOf(null).apply(SUNDAY_NIGHT));
        Company newYork = company("America/New_York", LocalDateTime.parse("2026-11-01T00:00"));
        assertEquals(LocalDate.parse("2026-11-08"), CompanyTime.dayOf(newYork).apply(SUNDAY_NIGHT));
        newYork.setTimeZoneSince(SUNDAY_NIGHT.plusMinutes(1));
        assertEquals(LocalDate.parse("2026-11-09"), CompanyTime.dayOf(newYork).apply(SUNDAY_NIGHT), "before the zone was set");
        assertEquals(LocalDate.parse("2026-11-09"), CompanyTime.dayOf(company("Not/AZone", null)).apply(SUNDAY_NIGHT));
        assertEquals(LocalDateTime.parse("2026-11-08T22:00"), CompanyTime.toLocal(newYork, SUNDAY_NIGHT));
    }

    @Test
    @DisplayName("A local day starts at its own midnight, summer and winter")
    void startOfDay() {
        Company newYork = company("America/New_York", LocalDateTime.parse("2026-01-01T00:00"));
        assertEquals(LocalDateTime.parse("2026-11-01T04:00"), CompanyTime.startOfDay(newYork, LocalDate.parse("2026-11-01")));
        assertEquals(LocalDateTime.parse("2026-11-02T05:00"), CompanyTime.startOfDay(newYork, LocalDate.parse("2026-11-02")));
        assertEquals(LocalDateTime.parse("2026-11-02T00:00"), CompanyTime.startOfDay(company(null, null), LocalDate.parse("2026-11-02")));
    }

    @Test
    @DisplayName("Splitting into shifts never changes what is counted, whatever the events")
    void shiftsMatchDays() {
        Random random = new Random(7);
        List<WorkedTime.Rule> rules = List.of(new WorkedTime.Rule(LocalDate.parse("2026-01-01"), 30, 0));
        Function<LocalDateTime, LocalDate> dayOf = CompanyTime.dayOf(company("America/New_York", null));
        LocalDate monday = LocalDate.parse("2026-11-09");
        for (int round = 0; round < 3000; round++) {
            List<TimeLog> logs = new ArrayList<>();
            LocalDateTime at = monday.atTime(5, 0);
            int size = random.nextInt(14);
            for (int i = 0; i < size; i++) {
                at = at.plusMinutes(random.nextInt(900));
                TimeLog log = log(EventType.values()[random.nextInt(4)], at);
                log.setSource(random.nextBoolean() ? TimeLog.SOURCE_SCAN : null);
                logs.add(log);
            }
            long total = WorkedTime.paidMinutes(logs, rules, dayOf);

            // Any cut of the week in two gives back the whole week
            LocalDate sunday = monday.plusDays(6);
            for (int cut = 0; cut < 6; cut++) {
                LocalDate lastDay = monday.plusDays(cut);
                long first = WorkedTime.paidMinutes(WorkedTime.inRange(logs, monday, sunday, monday, lastDay, dayOf), rules, dayOf);
                long second = WorkedTime.paidMinutes(WorkedTime.inRange(logs, monday, sunday, lastDay.plusDays(1), sunday, dayOf), rules, dayOf);
                assertEquals(total, first + second);
            }
            List<TimeLog> again = new ArrayList<>();
            for (WorkedTime.Shift shift : WorkedTime.shifts(logs, dayOf)) {
                again.addAll(shift.logs());
                assertTrue(WorkedTime.days(shift.logs(), rules, dayOf).stream().allMatch(day -> day.date().equals(shift.day())));
            }
            assertEquals(logs.size(), again.size());
        }
    }

    @Test
    @DisplayName("Without a zone, cutting by shift day gives the same hours as cutting by timestamp for same-day shifts")
    void sameDayShiftsUnchanged() {
        LocalDate monday = LocalDate.parse("2026-11-09");
        List<TimeLog> logs = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            logs.add(log(EventType.INGRESO, monday.plusDays(i).atTime(8, 0)));
            logs.add(log(EventType.INICIO_ALMUERZO, monday.plusDays(i).atTime(12, 0)));
            logs.add(log(EventType.FINAL_ALMUERZO, monday.plusDays(i).atTime(12, 20 + i)));
            logs.add(log(EventType.SALIDA, monday.plusDays(i).atTime(17, 0)));
        }
        Function<LocalDateTime, LocalDate> dayOf = CompanyTime.dayOf(company(null, null));
        LocalDate start = monday.plusDays(2);
        LocalDate end = monday.plusDays(4);
        List<TimeLog> byTimestamp = logs.stream()
                .filter(log -> !log.getTimestamp().toLocalDate().isBefore(start) && !log.getTimestamp().toLocalDate().isAfter(end))
                .toList();
        assertEquals(byTimestamp, WorkedTime.inRange(logs, monday, monday.plusDays(6), start, end, dayOf));
        assertEquals(WorkedTime.days(logs, List.of()), WorkedTime.days(logs, List.of(), dayOf));
    }

    private static Company company(String zone, LocalDateTime since) {
        Company company = new Company();
        company.setTimeZone(zone);
        company.setTimeZoneSince(since);
        return company;
    }

    private static TimeLog log(EventType type, LocalDateTime at) {
        TimeLog log = new TimeLog();
        log.setEventType(type);
        log.setTimestamp(at);
        return log;
    }
}
