package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.ConsolidatedPayrollReportDto;
import com.apv.chronotrack.DTO.DailySummaryDto;
import com.apv.chronotrack.DTO.DetailedPayrollReportDto;
import com.apv.chronotrack.DTO.Nec1099Dto;
import com.apv.chronotrack.DTO.PayrollRunDto;
import com.apv.chronotrack.DTO.PayrollRunRequest;
import com.apv.chronotrack.DTO.TimeLogDTO;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.PunchAction;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkerType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimeReportsTest extends TimeTestSupport {

    private static final LocalDate WEEK = LocalDate.parse("2026-11-02"); // Monday to Sunday 11/08
    private static final LocalDate SUNDAY = LocalDate.parse("2026-11-08");
    private static final LocalDate NEXT_WEEK = LocalDate.parse("2026-11-09");

    private void punch(User user, PunchAction action, String utc) {
        now(utc);
        punchService.record(new PunchService.PunchRequest(user.getId(), action, TimeLog.SOURCE_SCAN, north, false));
        em.flush();
        em.clear();
    }

    private double consolidated(String start, String end, User user) {
        return entry(adminService.generateConsolidatedPayrollReport(day(start), day(end), admin), user);
    }

    private static double entry(ConsolidatedPayrollReportDto report, User user) {
        return report.getEntries().stream().filter(e -> e.getWorkerId().equals(user.getId())).findFirst().orElseThrow().getTotalHours();
    }

    private double detailed(String start, String end, User user) {
        return adminService.generateDetailedPayrollReport(user.getId(), day(start), day(end), admin).getGrandTotalHours();
    }

    private PayrollRunDto payroll(LocalDate start, LocalDate end) {
        PayrollRunRequest request = new PayrollRunRequest();
        request.setPeriodStart(start);
        request.setPeriodEnd(end);
        request.setPayDate(end.plusDays(3));
        return payrollService.preview(admin, request);
    }

    private Nec1099Dto form1099() {
        return form1099Service.report(admin, 2026).getContractors().stream()
                .filter(dto -> dto.getWorkerId().equals(worker.getId())).findFirst().orElseThrow();
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    @DisplayName("Sunday 4 pm to 10 pm in New York is paid in that Sunday's week everywhere")
    void sundayEvening() {
        createCompany(NEW_YORK);
        User employee = createUser("employee@example.com", RoleName.ROLE_TRABAJADOR, WorkerType.EMPLOYEE_W2);
        for (User user : List.of(worker, employee)) {
            punch(user, PunchAction.CLOCK_IN, "2026-11-08T21:00");
            punch(user, PunchAction.CLOCK_OUT, "2026-11-09T03:00");
        }
        setStatus(worker, WEEK, TimesheetStatus.APPROVED);
        setStatus(employee, WEEK, TimesheetStatus.APPROVED);

        for (User user : List.of(worker, employee)) {
            assertEquals(6.0, consolidated("2026-11-02", "2026-11-08", user));
            assertEquals(6.0, detailed("2026-11-02", "2026-11-08", user));
            assertEquals(0.0, consolidated("2026-11-09", "2026-11-15", user));
            assertEquals(0.0, detailed("2026-11-09", "2026-11-15", user));
        }
        assertMoney("120.00", form1099().getTimesheetCompensation());
        PayrollRunDto run = payroll(WEEK, SUNDAY);
        assertMoney("6.00", run.getStubs().get(0).getRegularHours());
        assertTrue(payroll(NEXT_WEEK, NEXT_WEEK.plusDays(6)).getStubs().isEmpty());

        DetailedPayrollReportDto report = adminService.generateDetailedPayrollReport(worker.getId(), WEEK, SUNDAY, admin);
        List<DailySummaryDto> days = report.getDailySummariesByWeek().get(weekOf(WEEK).getId());
        assertEquals(1, days.size());
        assertEquals(SUNDAY, days.get(0).getDate());
        assertEquals(6.0, days.get(0).getTotalHours());
        assertEquals(2, report.getTimeLogsByWeek().get(weekOf(WEEK).getId()).size());
    }

    @Test
    @DisplayName("Consecutive ranges that cut a week, and a night shift over the end of a month, are counted once")
    void cutWeeksAndMonths() {
        createCompany(NEW_YORK);
        // Wednesday 8 am to 4 pm, and Monday 11/30 10 pm to Tuesday 12/01 6 am
        punch(worker, PunchAction.CLOCK_IN, "2026-11-04T13:00");
        punch(worker, PunchAction.CLOCK_OUT, "2026-11-04T21:00");
        punch(worker, PunchAction.CLOCK_IN, "2026-12-01T03:00");
        punch(worker, PunchAction.CLOCK_OUT, "2026-12-01T11:00");

        assertEquals(8.0, consolidated("2026-11-02", "2026-11-04", worker));
        assertEquals(0.0, consolidated("2026-11-05", "2026-11-08", worker));
        assertEquals(8.0, consolidated("2026-11-30", "2026-11-30", worker), "the night shift belongs to November 30");
        assertEquals(16.0, consolidated("2026-11-01", "2026-11-30", worker));
        assertEquals(0.0, consolidated("2026-12-01", "2026-12-31", worker));
        assertEquals(16.0, detailed("2026-11-01", "2026-11-30", worker));
        assertEquals(0.0, detailed("2026-12-01", "2026-12-31", worker));
    }

    @Test
    @DisplayName("Changing the zone later never loses a shift whose day moved out of its week")
    void zoneChangedLater() {
        createCompany(NEW_YORK);
        punch(worker, PunchAction.CLOCK_IN, "2026-11-09T04:30"); // Sunday 11:30 pm in New York
        punch(worker, PunchAction.CLOCK_OUT, "2026-11-09T06:30");
        company = companyRepository.findById(company.getId()).orElseThrow();
        company.setTimeZone("Europe/Madrid"); // now it reads Monday
        companyRepository.saveAndFlush(company);

        assertEquals(2.0, consolidated("2026-11-02", "2026-11-08", worker));
        assertEquals(0.0, consolidated("2026-11-09", "2026-11-15", worker));
        assertEquals(0.0, consolidated("2026-11-02", "2026-11-07", worker));
        assertEquals(2.0, consolidated("2026-11-08", "2026-11-10", worker));
    }

    @Test
    @DisplayName("No zone: an old clock-out stored in the next week breaks nothing and pays what it paid")
    void legacyRows() {
        createCompany(null);
        legacyLog(worker, EventType.INGRESO, "2026-11-06T13:00", WEEK);
        legacyLog(worker, EventType.SALIDA, "2026-11-06T21:00", WEEK);
        legacyLog(worker, EventType.INGRESO, "2026-11-08T22:00", WEEK);
        legacyLog(worker, EventType.SALIDA, "2026-11-09T06:00", NEXT_WEEK);
        legacyLog(worker, EventType.INGRESO, "2026-11-09T13:00", NEXT_WEEK);
        legacyLog(worker, EventType.SALIDA, "2026-11-09T18:00", NEXT_WEEK);
        em.flush();
        em.clear();

        assertEquals(8.0, consolidated("2026-11-02", "2026-11-08", worker));
        assertEquals(5.0, consolidated("2026-11-09", "2026-11-15", worker));
        assertEquals(13.0, detailed("2026-11-02", "2026-11-15", worker));
        assertEquals(5.0, detailed("2026-11-09", "2026-11-09", worker));
        assertMoney("260.00", form1099().getUnapprovedCompensation());
        now("2026-11-09T19:00");
        assertEquals(3, timeLogService.getCurrentWeekLogs(worker).size());
        assertEquals(5.0, adminService.getDashboardStats(admin).getTotalHoursThisWeek());
        assertEquals(1, adminService.getDashboardStats(admin).getActiveWorkersToday());
    }

    @Test
    @DisplayName("Monday 00:30: the worker still sees the shift opened on Sunday, until it is closed")
    void openShiftFromLastWeek() {
        createCompany(NEW_YORK);
        punch(worker, PunchAction.CLOCK_IN, "2026-11-09T03:00"); // Sunday 10 pm
        now("2026-11-09T05:30");                                  // Monday 00:30

        List<TimeLogDTO> week = timeLogService.getCurrentWeekLogs(worker);
        assertEquals(1, week.size());
        assertEquals(EventType.INGRESO, week.get(0).getEventType());
        assertEquals(1, timeLogService.getTodaysLogs(worker).size());

        punch(worker, PunchAction.CLOCK_OUT, "2026-11-09T06:00");
        assertTrue(timeLogService.getCurrentWeekLogs(worker).isEmpty());
        assertTrue(timeLogService.getTodaysLogs(worker).isEmpty());
        assertEquals(2, timeLogService.getLogsByDateRange(worker, SUNDAY, SUNDAY).size());
        assertEquals(0.0, adminService.getDashboardStats(admin).getTotalHoursThisWeek());
    }

    @Test
    @DisplayName("Payroll warns about employees with unresolved missing punches in the paid weeks, and never blocks")
    void payrollWarning() {
        createCompany(NEW_YORK);
        User employee = createUser("employee@example.com", RoleName.ROLE_TRABAJADOR, WorkerType.EMPLOYEE_W2);
        punch(employee, PunchAction.CLOCK_IN, "2026-11-04T13:00");
        punch(employee, PunchAction.CLOCK_OUT, "2026-11-04T21:00");
        punch(employee, PunchAction.CLOCK_IN, "2026-11-05T13:00");
        now("2026-11-09T12:00");
        // Nobody scanned again: the open shift itself is a warning
        assertTrue(hasMissingWarning(payroll(WEEK, SUNDAY)));
        assertFalse(hasMissingWarning(payroll(NEXT_WEEK, NEXT_WEEK.plusDays(6))));

        punch(employee, PunchAction.CLOCK_IN, "2026-11-09T13:00"); // closes Thursday's shift
        PayrollRunDto run = payroll(WEEK, SUNDAY);
        assertMoney("8.00", run.getStubs().get(0).getRegularHours());
        assertTrue(run.getWarnings().stream().anyMatch(w -> w.contains("employee has 1 missing punch alert")));

        TimeAlert alert = alertRepository.findOpen(company, shiftLookup.now()).get(0);
        assertEquals(TimeAlert.MISSING_CLOCK_OUT, alert.getType());
        assertEquals(day("2026-11-05"), alert.getDate());
        alertService.resolve(admin, alert.getId());
        assertFalse(hasMissingWarning(payroll(WEEK, SUNDAY)));
    }

    private static boolean hasMissingWarning(PayrollRunDto run) {
        return run.getWarnings().stream().anyMatch(w -> w.contains("missing punch alert"));
    }

}
