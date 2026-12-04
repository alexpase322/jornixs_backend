package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.ClockInRequestDto;
import com.apv.chronotrack.DTO.ManualTimeLogRequestDto;
import com.apv.chronotrack.DTO.TimeAlertDto;
import com.apv.chronotrack.DTO.TimeLogDTO;
import com.apv.chronotrack.DTO.TimesheetSummaryDto;
import com.apv.chronotrack.DTO.WorkerCorrectionRequestDto;
import com.apv.chronotrack.exception.PunchNotAllowedException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.PunchAction;
import com.apv.chronotrack.models.PunchFix;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PunchServiceTest extends TimeTestSupport {

    private static final LocalDate WEEK = LocalDate.parse("2026-11-02");
    private static final LocalDate NEXT_WEEK = LocalDate.parse("2026-11-09");

    @BeforeEach
    void setUp() {
        createCompany(NEW_YORK);
    }

    private PunchService.PunchResult scan(PunchAction action, String utc) {
        now(utc);
        return punchService.record(new PunchService.PunchRequest(worker.getId(), action, TimeLog.SOURCE_SCAN, south, false));
    }

    private TimeLogDTO buttonClockIn(String utc, double latitude) {
        now(utc);
        ClockInRequestDto request = new ClockInRequestDto();
        request.setLatitude(latitude);
        request.setLongitude(-80.0);
        return timeLogService.recordClockIn(worker, request);
    }

    private TimeLogDTO workerFix(Long id, EventType type, String utc) {
        WorkerCorrectionRequestDto request = new WorkerCorrectionRequestDto();
        request.setTimeLogIdToEdit(id);
        request.setEventType(type);
        request.setTimestamp(at(utc));
        return timeLogService.correctWorkerTimeLog(request, worker);
    }

    private TimeLogDTO adminFix(Long id, EventType type, String utc) {
        ManualTimeLogRequestDto request = new ManualTimeLogRequestDto();
        request.setWorkerId(worker.getId());
        request.setTimeLogIdToEdit(id);
        request.setEventType(type);
        request.setTimestamp(at(utc));
        return adminService.performManualTimeCorrection(request, admin);
    }

    private TimeLog log(Long id) {
        em.flush();
        em.clear();
        return timeLogRepository.findById(id).orElseThrow();
    }

    private List<String> openAlertTypes() {
        return alertRepository.findOpen(company, shiftLookup.now()).stream().map(TimeAlert::getType).toList();
    }

    private double hours(LocalDate monday) {
        return adminService.generateDetailedPayrollReport(worker.getId(), monday, monday.plusDays(6), admin).getGrandTotalHours();
    }

    @Test
    @DisplayName("The state machine: only the actions that fit the state, several shifts a day, future rows ignored")
    void stateMachine() {
        assertThrows(PunchNotAllowedException.class, () -> scan(PunchAction.CLOCK_OUT, "2026-11-04T13:00"));
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        assertThrows(PunchNotAllowedException.class, () -> scan(PunchAction.CLOCK_IN, "2026-11-04T13:01"));
        assertThrows(PunchNotAllowedException.class, () -> scan(PunchAction.END_LUNCH, "2026-11-04T13:01"));
        assertThrows(PunchNotAllowedException.class, () -> scan(PunchAction.LEAVE_FROM_LUNCH, "2026-11-04T13:01"));
        scan(PunchAction.START_LUNCH, "2026-11-04T17:00");
        assertThrows(PunchNotAllowedException.class, () -> scan(PunchAction.CLOCK_OUT, "2026-11-04T17:10"));
        scan(PunchAction.END_LUNCH, "2026-11-04T17:30");
        now("2026-11-04T18:00");
        assertTrue(shiftLookup.currentState(worker).shift().lunchTaken());
        legacyLog(worker, EventType.SALIDA, "2026-11-20T13:00", LocalDate.parse("2026-11-16"));
        scan(PunchAction.CLOCK_OUT, "2026-11-04T21:00");
        // A second shift the same day
        scan(PunchAction.CLOCK_IN, "2026-11-04T22:00");
        scan(PunchAction.CLOCK_OUT, "2026-11-04T23:00");
        assertEquals(8.5, hours(WEEK));
    }

    @Test
    @DisplayName("Closing events take the week and workplace of the clock-in, also when the assignment changes or the week is locked")
    void closingEventsInherit() {
        TimeLog in = scan(PunchAction.CLOCK_IN, "2026-11-09T03:00").log(); // Sunday 10 pm, at South
        setStatus(worker, WEEK, TimesheetStatus.APPROVED);
        setStatus(worker, NEXT_WEEK, TimesheetStatus.SUBMITTED);
        now("2026-11-09T07:00");
        TimeLog out = log(timeLogService.recordTimeLog(worker, EventType.SALIDA).getId());
        assertEquals(weekOf(WEEK).getId(), out.getWorkWeek().getId());
        assertEquals("South site", out.getWorkLocationName());
        assertEquals(TimeLog.SOURCE_BUTTON, out.getSource());
        assertEquals(4.0, hours(WEEK));
        assertNotNull(in.getId());
    }

    @Test
    @DisplayName("Dashboard clock-in keeps the geofence and the locked-week refusal; a scan in a locked week is recorded and flagged")
    void clockInRules() {
        assertThrows(IllegalStateException.class, () -> buttonClockIn("2026-11-04T13:00", 26.0));
        setStatus(worker, WEEK, TimesheetStatus.SUBMITTED);
        assertThrows(IllegalStateException.class, () -> buttonClockIn("2026-11-04T13:00", 25.0));
        assertEquals(0, timeLogRepository.count());

        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        assertEquals(List.of(TimeAlert.LOCKED_WEEK), openAlertTypes());

        // Sunday 10 pm in New York is still last week, even though it is Monday in UTC
        scan(PunchAction.CLOCK_OUT, "2026-11-04T14:00");
        assertThrows(IllegalStateException.class, () -> buttonClockIn("2026-11-09T03:00", 25.0));
        TimeLog monday = log(buttonClockIn("2026-11-09T05:30", 25.0).getId());
        assertEquals(weekOf(NEXT_WEEK).getId(), monday.getWorkWeek().getId());
        assertEquals("North site", monday.getWorkLocationName());
    }

    @Test
    @DisplayName("A shift open for more than 16 hours is closed with no extra time, flagged, and the clock-in goes through")
    void autoClose() {
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        scan(PunchAction.START_LUNCH, "2026-11-04T17:00");
        now("2026-11-05T04:59");
        assertFalse(shiftLookup.currentState(worker).isStale());
        TimeLogDTO next = buttonClockIn("2026-11-05T13:00", 25.0);

        TimeLog closed = timeLogRepository.findAll().stream().filter(l -> TimeLog.SOURCE_AUTO_CLOSE.equals(l.getSource())).findFirst().orElseThrow();
        assertEquals(EventType.SALIDA, closed.getEventType());
        assertEquals(at("2026-11-04T17:00:01"), closed.getTimestamp());
        assertEquals("South site", closed.getWorkLocationName());
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT), openAlertTypes());
        assertEquals(EventType.INGRESO, next.getEventType());
        assertEquals(4.0, hours(WEEK));
    }

    @Test
    @DisplayName("A closing button on a forgotten shift closes it instead of paying the hours in between")
    void closingButtonOnForgottenShift() {
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        now("2026-11-05T13:00");
        assertTrue(alertService.listOpen(admin).stream().anyMatch(a -> a.getId() == null && !a.isResolvable()
                && a.getType().equals(TimeAlert.MISSING_CLOCK_OUT) && a.getDate().equals(day("2026-11-04"))));
        TimeLogDTO closed = timeLogService.recordTimeLog(worker, EventType.SALIDA);
        assertEquals(at("2026-11-04T13:00:01"), closed.getTimestamp());
        assertEquals(0.0, hours(WEEK));
        List<TimeAlertDto> alerts = alertService.listOpen(admin);
        assertEquals(1, alerts.size());
        assertTrue(alerts.get(0).isResolvable());

        PunchService.PunchResult result = scan(PunchAction.CLOCK_IN, "2026-11-05T13:01");
        assertNull(result.autoClosed());
    }

    @Test
    @DisplayName("Adding the real clock-out of a shift closed automatically replaces the automatic one")
    void correctingAutoClose() {
        scan(PunchAction.CLOCK_IN, "2026-11-09T03:00"); // Sunday 10 pm
        scan(PunchAction.CLOCK_IN, "2026-11-10T13:00");
        TimeLogDTO fixed = adminFix(null, EventType.SALIDA, "2026-11-09T11:00");
        assertEquals(weekOf(WEEK).getId(), fixed.getWorkWeekId());
        assertEquals(8.0, hours(WEEK));
        assertEquals(3, timeLogRepository.count());
        assertTrue(timeLogRepository.findAll().stream().noneMatch(l -> TimeLog.SOURCE_AUTO_CLOSE.equals(l.getSource())));
    }

    @Test
    @DisplayName("Leaving from lunch is a clock-out that pays up to the lunch start and is flagged")
    void leaveFromLunch() {
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        scan(PunchAction.START_LUNCH, "2026-11-04T17:00");
        scan(PunchAction.LEAVE_FROM_LUNCH, "2026-11-04T22:00");
        assertEquals(List.of(TimeAlert.MISSING_LUNCH_END), openAlertTypes());
        assertEquals(4.0, hours(WEEK));
        // The manager adds the missing lunch end and the afternoon is paid
        adminFix(null, EventType.FINAL_ALMUERZO, "2026-11-04T17:30");
        assertEquals(8.5, hours(WEEK));
    }

    @Test
    @DisplayName("The event just scanned can be changed for 10 minutes, only if it is the last one and came from a scan")
    void fixes() {
        TimeLog in = scan(PunchAction.CLOCK_IN, "2026-11-04T22:00").log();
        assertEquals(List.of(PunchFix.FORGOT_CLOCK_IN), punchService.availableFixes(in));
        now("2026-11-04T22:11");
        assertTrue(punchService.availableFixes(in).isEmpty());
        assertThrows(PunchNotAllowedException.class, () -> punchService.convertLast(worker.getId(), in.getId(), PunchFix.FORGOT_CLOCK_IN));
        now("2026-11-04T22:09");
        assertThrows(PunchNotAllowedException.class, () -> punchService.convertLast(worker.getId(), in.getId(), PunchFix.CHANGE_TO_LUNCH));
        assertEquals(EventType.SALIDA, punchService.convertLast(worker.getId(), in.getId(), PunchFix.FORGOT_CLOCK_IN).getEventType());
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_IN), openAlertTypes());
        assertTrue(punchService.availableFixes(in).isEmpty());
        // The manager adds the clock-in that was missing
        adminFix(null, EventType.INGRESO, "2026-11-04T14:00");
        assertEquals(8.0, hours(WEEK));

        scan(PunchAction.CLOCK_IN, "2026-11-05T13:00");
        TimeLog lunch = scan(PunchAction.START_LUNCH, "2026-11-05T17:00").log();
        assertEquals(EventType.SALIDA, punchService.convertLast(worker.getId(), lunch.getId(), PunchFix.CHANGE_TO_CLOCK_OUT).getEventType());
        assertEquals(EventType.INICIO_ALMUERZO, punchService.convertLast(worker.getId(), lunch.getId(), PunchFix.CHANGE_TO_LUNCH).getEventType());
        TimeLog back = scan(PunchAction.END_LUNCH, "2026-11-05T17:30").log();
        assertThrows(PunchNotAllowedException.class, () -> punchService.convertLast(worker.getId(), lunch.getId(), PunchFix.CHANGE_TO_CLOCK_OUT));
        punchService.convertLast(worker.getId(), back.getId(), PunchFix.LEAVE_FROM_LUNCH);
        assertTrue(openAlertTypes().contains(TimeAlert.MISSING_LUNCH_END));
        assertTrue(punchService.availableFixes(back).isEmpty());

        TimeLogDTO button = buttonClockIn("2026-11-06T13:00", 25.0);
        assertThrows(PunchNotAllowedException.class, () -> punchService.convertLast(worker.getId(), button.getId(), PunchFix.FORGOT_CLOCK_IN));
    }

    @Test
    @DisplayName("Worker corrections follow the shift, refuse the future and raise an alert")
    void workerCorrections() {
        scan(PunchAction.CLOCK_IN, "2026-11-09T03:00"); // Sunday 10 pm
        TimeLog out = scan(PunchAction.CLOCK_OUT, "2026-11-09T07:00").log();
        assertThrows(IllegalStateException.class, () -> workerFix(out.getId(), EventType.SALIDA, "2026-11-09T07:03"));
        now("2026-11-09T12:00");
        TimeLogDTO fixed = workerFix(out.getId(), EventType.SALIDA, "2026-11-09T08:00");
        assertEquals(weekOf(WEEK).getId(), fixed.getWorkWeekId());
        assertEquals("South site", log(fixed.getId()).getWorkLocationName());
        assertEquals(5.0, hours(WEEK));
        TimeAlert alert = alertRepository.findOpen(company, shiftLookup.now()).get(0);
        assertEquals(TimeAlert.WORKER_EDIT, alert.getType());
        assertEquals(day("2026-11-08"), alert.getDate());
        assertEquals("Changed clock-out 11/09/2026 2:00 AM to clock-out 11/09/2026 3:00 AM.", alert.getDetail());

        // The lunch added later belongs to the shift too
        assertEquals(weekOf(WEEK).getId(), workerFix(null, EventType.INICIO_ALMUERZO, "2026-11-09T05:00").getWorkWeekId());
        assertEquals(weekOf(WEEK).getId(), workerFix(null, EventType.FINAL_ALMUERZO, "2026-11-09T05:30").getWorkWeekId());
        assertEquals(4.5, hours(WEEK));

        // Another worker's record
        assertThrows(SecurityException.class, () -> correctionService.correct(admin.getId(), out.getId(), EventType.SALIDA,
                at("2026-11-09T08:00"), TimeCorrectionService.Actor.WORKER));
    }

    @Test
    @DisplayName("Moving a clock-in to another week moves its whole shift, and both weeks must be editable")
    void movingAShift() {
        TimeLog in = scan(PunchAction.CLOCK_IN, "2026-11-09T04:30").log(); // Sunday 11:30 pm
        TimeLog out = scan(PunchAction.CLOCK_OUT, "2026-11-09T12:30").log();
        assertEquals(8.0, hours(WEEK));

        // To Monday 00:30
        setStatus(worker, NEXT_WEEK, TimesheetStatus.SUBMITTED);
        assertThrows(IllegalStateException.class, () -> workerFix(in.getId(), EventType.INGRESO, "2026-11-09T05:30"));
        em.clear();
        setStatus(worker, NEXT_WEEK, TimesheetStatus.APPROVED);
        assertThrows(IllegalStateException.class, () -> adminFix(in.getId(), EventType.INGRESO, "2026-11-09T05:30"));
        em.clear();
        setStatus(worker, NEXT_WEEK, TimesheetStatus.SUBMITTED);
        adminFix(in.getId(), EventType.INGRESO, "2026-11-09T05:30");
        assertEquals(weekOf(NEXT_WEEK).getId(), log(in.getId()).getWorkWeek().getId());
        assertEquals(weekOf(NEXT_WEEK).getId(), log(out.getId()).getWorkWeek().getId());
        assertEquals(0.0, hours(WEEK));
        assertEquals(7.0, hours(NEXT_WEEK));

        // And back, only while the week it leaves can be edited
        setStatus(worker, NEXT_WEEK, TimesheetStatus.APPROVED);
        assertThrows(IllegalStateException.class, () -> adminFix(in.getId(), EventType.INGRESO, "2026-11-09T04:00"));
        em.clear();
        setStatus(worker, NEXT_WEEK, TimesheetStatus.REJECTED);
        workerFix(in.getId(), EventType.INGRESO, "2026-11-09T04:00");
        assertEquals(weekOf(WEEK).getId(), log(out.getId()).getWorkWeek().getId());
        assertEquals(8.5, hours(WEEK));
    }

    @Test
    @DisplayName("A clock-out added before its clock-in ends up in the shift's week once the clock-in is added")
    void clockOutFirst() {
        now("2026-11-09T18:00");
        TimeLogDTO out = workerFix(null, EventType.SALIDA, "2026-11-09T11:00");
        assertEquals(weekOf(NEXT_WEEK).getId(), out.getWorkWeekId());
        workerFix(null, EventType.INGRESO, "2026-11-09T03:00");
        assertEquals(weekOf(WEEK).getId(), log(out.getId()).getWorkWeek().getId());
        assertEquals(8.0, hours(WEEK));
    }

    @Test
    @DisplayName("Deleting a clock-in leaves no paid time and the worker can clock in again")
    void deleteClockIn() {
        TimeLog in = scan(PunchAction.CLOCK_IN, "2026-11-09T03:00").log();
        scan(PunchAction.START_LUNCH, "2026-11-09T05:00");
        scan(PunchAction.LEAVE_FROM_LUNCH, "2026-11-09T07:00");
        adminService.deleteTimeLog(in.getId(), admin);
        em.flush();
        em.clear();
        assertEquals(0.0, hours(WEEK));
        assertEquals(0.0, hours(NEXT_WEEK));
        assertNotNull(scan(PunchAction.CLOCK_IN, "2026-11-09T13:00").log());
        // Only the row of the open shift is left when its clock-in is deleted: nothing breaks
        TimeLog lunch = scan(PunchAction.START_LUNCH, "2026-11-09T17:00").log();
        timeLogRepository.delete(timeLogRepository.findById(shiftLookup.previous(lunch).orElseThrow().getId()).orElseThrow());
        assertNotNull(scan(PunchAction.END_LUNCH, "2026-11-09T17:30").log());
    }

    @Test
    @DisplayName("A week with an open shift cannot be submitted; other weeks can")
    void submitWithOpenShift() {
        scan(PunchAction.CLOCK_IN, "2026-11-09T03:00"); // Sunday 10 pm
        now("2026-11-09T05:30");
        Long week = weekOf(WEEK).getId();
        assertEquals("Clock out before submitting this week.",
                assertThrows(IllegalStateException.class, () -> timesheetService.submitTimesheet(worker, week)).getMessage());
        now("2026-11-09T20:00");
        assertTrue(assertThrows(IllegalStateException.class, () -> timesheetService.submitTimesheet(worker, week)).getMessage()
                .contains("ask your manager"));
        adminFix(null, EventType.SALIDA, "2026-11-09T07:00");
        scan(PunchAction.CLOCK_IN, "2026-11-09T21:00");
        timesheetService.submitTimesheet(worker, week);
        assertEquals(TimesheetStatus.SUBMITTED, timesheetRepository.findByUserAndWorkWeek(worker, weekOf(WEEK)).orElseThrow().getStatus());
        // The worker can still clock out of the open shift afterwards
        assertNotNull(timeLogService.recordTimeLog(worker, EventType.SALIDA));
    }

    @Test
    @DisplayName("The week of a shift that ended on Monday is in the worker's history as open and can be submitted from there")
    void submitLastWeek() {
        scan(PunchAction.CLOCK_IN, "2026-11-09T03:00"); // Sunday 10 pm
        scan(PunchAction.CLOCK_OUT, "2026-11-09T11:00");
        assertTrue(timeLogService.getCurrentWeekLogs(worker).isEmpty());
        TimesheetSummaryDto open = timesheetService.getFilteredTimesheets(worker, TimesheetStatus.OPEN, null).stream()
                .filter(timesheet -> timesheet.getWeekStartDate().equals(WEEK)).findFirst().orElseThrow();
        timesheetService.submitTimesheet(worker, open.getWorkWeekId());
        timesheetService.approveTimesheet(open.getTimesheetId(), admin);
        assertEquals(8.0, hours(WEEK));
    }

    @Test
    @DisplayName("A clock-in corrected after a forgotten one closes the forgotten shift, and correcting that one takes its alert away")
    void clockInAfterForgottenShift() {
        scan(PunchAction.CLOCK_IN, "2026-11-02T13:00"); // Monday 8 am, never clocked out
        now("2026-11-03T14:00");
        workerFix(null, EventType.INGRESO, "2026-11-03T13:00");
        scan(PunchAction.CLOCK_OUT, "2026-11-03T21:00");
        assertEquals(8.0, hours(WEEK));
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT, TimeAlert.WORKER_EDIT), openAlertTypes().stream().sorted().toList());

        adminFix(null, EventType.SALIDA, "2026-11-02T21:00");
        assertEquals(16.0, hours(WEEK));
        assertEquals(List.of(TimeAlert.WORKER_EDIT), openAlertTypes());
    }

    @Test
    @DisplayName("A forgotten afternoon after a corrected second clock-in adds no time")
    void secondClockInForgotten() {
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        now("2026-11-04T19:05");
        workerFix(null, EventType.INGRESO, "2026-11-04T19:00");
        scan(PunchAction.CLOCK_IN, "2026-11-06T13:00");
        assertEquals(0.0, hours(WEEK));
        assertEquals(2, openAlertTypes().stream().filter(TimeAlert.MISSING_CLOCK_OUT::equals).count());
    }

    @Test
    @DisplayName("A day added before another one is not paid through the night while it has no clock-out, and is whole at the end")
    void missingDayAddedInOrder() {
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        scan(PunchAction.CLOCK_OUT, "2026-11-04T21:00");
        adminFix(null, EventType.INGRESO, "2026-11-03T13:00");
        assertEquals(8.0, hours(WEEK));
        adminFix(null, EventType.INICIO_ALMUERZO, "2026-11-03T17:00");
        assertEquals(12.0, hours(WEEK));
        adminFix(null, EventType.FINAL_ALMUERZO, "2026-11-03T17:30");
        assertEquals(12.0, hours(WEEK));
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT), openAlertTypes());
        TimeLogDTO out = adminFix(null, EventType.SALIDA, "2026-11-03T21:00");
        assertEquals(15.5, hours(WEEK));
        assertEquals(List.of(), openAlertTypes());
        assertTrue(timeLogRepository.findAll().stream().noneMatch(l -> TimeLog.SOURCE_AUTO_CLOSE.equals(l.getSource())));
        // Deleting a clock-out does not pay through the night either
        adminService.deleteTimeLog(out.getId(), admin);
        assertEquals(12.0, hours(WEEK));
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT), openAlertTypes());
    }

    @Test
    @DisplayName("A day's clock-out added before its clock-in does not pay the previous shift through the night")
    void clockOutFirstAfterForgottenShift() {
        scan(PunchAction.CLOCK_IN, "2026-11-02T21:00"); // Monday 4 pm, never clocked out
        scan(PunchAction.CLOCK_IN, "2026-11-04T14:00");
        scan(PunchAction.CLOCK_OUT, "2026-11-04T22:00");
        adminFix(null, EventType.SALIDA, "2026-11-03T18:00");
        adminFix(null, EventType.INGRESO, "2026-11-03T14:00");
        assertEquals(12.0, hours(WEEK));
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT), openAlertTypes());
    }

    @Test
    @DisplayName("The missing clock-in of a scanned shift takes the workplace that was scanned, for the whole shift")
    void missingClockInWorkplace() {
        TimeLog scanned = scan(PunchAction.CLOCK_IN, "2026-11-03T21:00").log(); // at South, assigned to North
        punchService.convertLast(worker.getId(), scanned.getId(), PunchFix.FORGOT_CLOCK_IN);
        TimeLogDTO in = adminFix(null, EventType.INGRESO, "2026-11-03T13:00");
        assertEquals("South site", log(in.getId()).getWorkLocationName());

        // No scan to go by: the assigned workplace, for the closing events of the same week too
        now("2026-11-05T22:00");
        TimeLog out = new TimeLog();
        out.setUser(worker);
        out.setEventType(EventType.SALIDA);
        out.setTimestamp(at("2026-11-05T21:00"));
        out.setSource(TimeLog.SOURCE_CORRECTION);
        out.setWorkWeek(weekOf(WEEK));
        out.setWorkLocationId(south.getId());
        out.setWorkLocationName("South site");
        timeLogRepository.save(out);
        in = adminFix(null, EventType.INGRESO, "2026-11-05T13:00");
        assertEquals("North site", log(in.getId()).getWorkLocationName());
        assertEquals("North site", log(out.getId()).getWorkLocationName());
    }

    @Test
    @DisplayName("A mistaken clock-in in the middle of a shift can be changed, moved or deleted, and the shift is whole again")
    void mistakenClockIn() {
        scan(PunchAction.CLOCK_IN, "2026-11-09T03:00"); // Sunday 10 pm
        TimeLog out = scan(PunchAction.CLOCK_OUT, "2026-11-09T11:00").log();
        now("2026-11-10T01:00");
        Long mistake = adminFix(null, EventType.INGRESO, "2026-11-09T05:30").getId();
        assertEquals(weekOf(NEXT_WEEK).getId(), log(out.getId()).getWorkWeek().getId());
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT), openAlertTypes());

        adminService.deleteTimeLog(mistake, admin);
        assertEquals(8.0, hours(WEEK));
        assertEquals(0.0, hours(NEXT_WEEK));
        assertEquals(List.of(), openAlertTypes());
        assertEquals(2, timeLogRepository.count());

        mistake = adminFix(null, EventType.INGRESO, "2026-11-09T05:30").getId();
        adminFix(mistake, EventType.INGRESO, "2026-11-09T22:00");
        assertEquals(weekOf(WEEK).getId(), log(out.getId()).getWorkWeek().getId());
        assertEquals(8.0, hours(WEEK));
        adminFix(mistake, EventType.INGRESO, "2026-11-09T05:30");

        adminFix(mistake, EventType.INICIO_ALMUERZO, "2026-11-09T05:30");
        adminFix(null, EventType.FINAL_ALMUERZO, "2026-11-09T06:00");
        assertEquals(7.5, hours(WEEK));
        assertEquals(0.0, hours(NEXT_WEEK));
        assertEquals(List.of(), openAlertTypes());
        assertEquals(4, timeLogRepository.count());
    }

    @Test
    @DisplayName("Deleting a mistaken clock-in opens again the shift that is still going on")
    void mistakenClockInWhileWorking() {
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        now("2026-11-04T15:00");
        Long mistake = adminFix(null, EventType.INGRESO, "2026-11-04T14:00").getId();
        adminService.deleteTimeLog(mistake, admin);
        assertTrue(shiftLookup.openShift(worker).isPresent());
        assertEquals(List.of(), openAlertTypes());
        scan(PunchAction.CLOCK_OUT, "2026-11-04T21:00");
        assertEquals(8.0, hours(WEEK));
    }

    @Test
    @DisplayName("Deleting a clock-in does not give its hours to a shift that was really forgotten")
    void deleteAfterForgottenShift() {
        scan(PunchAction.CLOCK_IN, "2026-11-02T21:00"); // Monday 4 pm
        TimeLog tuesday = scan(PunchAction.CLOCK_IN, "2026-11-03T14:00").log();
        scan(PunchAction.CLOCK_OUT, "2026-11-03T18:00");
        adminService.deleteTimeLog(tuesday.getId(), admin);
        assertEquals(0.0, hours(WEEK));
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT), openAlertTypes());
    }

    @Test
    @DisplayName("A detail that does not fit is cut instead of losing the punch")
    void longDetail() {
        TimeLog in = scan(PunchAction.CLOCK_IN, "2026-11-04T13:00").log();
        alertService.raise(TimeAlert.OTHER_WORKPLACE, in, day("2026-11-04"), "x".repeat(900));
        alertService.raiseForWorker(TimeAlert.SHARED_PHONE, worker, "North site", day("2026-11-04"), "x".repeat(501));
        em.flush();
        assertTrue(alertRepository.findOpen(company, shiftLookup.now()).stream().allMatch(a -> a.getDetail().length() == 500));
    }

    @Test
    @DisplayName("Alerts are only seen and resolved by administrators of the same company")
    void alertsByCompany() {
        scan(PunchAction.CLOCK_IN, "2026-11-04T13:00");
        scan(PunchAction.CLOCK_IN, "2026-11-05T13:00");
        Long alertId = alertRepository.findOpen(company, shiftLookup.now()).get(0).getId();
        User ownAdmin = admin;
        createOtherCompanyAdmin();
        assertTrue(alertService.listOpen(admin).isEmpty());
        assertThrows(ResourceNotFoundException.class, () -> alertService.resolve(admin, alertId));
        alertService.resolve(ownAdmin, alertId);
        assertTrue(alertService.listOpen(ownAdmin).isEmpty());
    }

    private void createOtherCompanyAdmin() {
        company = new Company();
        company.setCompanyName("Other Co");
        company = companyRepository.save(company);
        admin = createUser("other@example.com", RoleName.ROLE_ADMINISTRADOR, null);
    }
}
