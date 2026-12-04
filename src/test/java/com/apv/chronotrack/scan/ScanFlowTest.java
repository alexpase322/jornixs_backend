package com.apv.chronotrack.scan;

import com.apv.chronotrack.models.LunchPolicy;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.ScanEvent;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WeeklyTimesheet;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.repository.LunchPolicyRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a scan records, over HTTP. */
class ScanFlowTest extends ScanApiSupport {

    @Autowired LunchPolicyRepository lunchPolicyRepository;
    @Autowired WeeklyTimesheetRepository timesheetRepository;

    private Site site;
    private String token;
    private String phone;

    @BeforeEach
    void setUp() throws Exception {
        site = new Site("America/New_York");
        token = site.northToken;
        phone = signIn(token, site.worker);
    }

    private List<ScanEvent> evidence() {
        return eventRepository.findAll().stream()
                .filter(event -> event.getUserId().equals(site.worker.getId()))
                .sorted(Comparator.comparing(ScanEvent::getId))
                .toList();
    }

    private List<String> outcomes() {
        return evidence().stream().map(ScanEvent::getOutcome).toList();
    }

    private List<Reply> together(List<Callable<Reply>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CyclicBarrier barrier = new CyclicBarrier(calls.size());
        try {
            List<Future<Reply>> futures = new ArrayList<>();
            for (Callable<Reply> call : calls) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return call.call();
                }));
            }
            List<Reply> replies = new ArrayList<>();
            for (Future<Reply> future : futures) {
                replies.add(future.get());
            }
            return replies;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("A full day: clock in, lunch, back, clock out")
    void fullDay() throws Exception {
        Reply in = scan(token, phone);
        recorded(in, "INGRESO");
        assertEquals("worker " + site.number, in.text("workerName"));
        assertEquals("North " + site.number, in.text("workplaceName"));
        assertEquals("America/New_York", in.text("timeZone"));
        assertEquals("2026-11-09T13:00:00", in.text("timestamp"));
        assertEquals(List.of("FORGOT_CLOCK_IN"), in.list("fixes"));
        assertNull(in.text("notice"));

        now("2026-11-09T17:00");
        choose(scan(token, phone), "START_LUNCH", "CLOCK_OUT");
        Reply lunch = punch(token, phone, "START_LUNCH");
        recorded(lunch, "INICIO_ALMUERZO");
        assertEquals(List.of("CHANGE_TO_CLOCK_OUT"), lunch.list("fixes"));

        now("2026-11-09T17:30");
        Reply back = scan(token, phone);
        recorded(back, "FINAL_ALMUERZO");
        assertEquals(30, back.number("lunchMinutes"));
        assertEquals(List.of("LEAVE_FROM_LUNCH"), back.list("fixes"));

        now("2026-11-09T22:00");
        choose(scan(token, phone), "CLOCK_OUT", "START_LUNCH");
        Reply out = punch(token, phone, "CLOCK_OUT");
        recorded(out, "SALIDA");
        assertEquals(8 * 60 + 30, out.number("shiftMinutes"));
        assertNull(out.number("lunchMinutes"));
        assertEquals(List.of("CHANGE_TO_LUNCH"), out.list("fixes"));

        now("2026-11-09T22:29");
        choose(scan(token, phone), "CLOCK_IN");
        now("2026-11-09T22:30");
        recorded(scan(token, phone), "INGRESO");

        List<TimeLog> logs = site.logs();
        assertEquals(List.of("INGRESO", "INICIO_ALMUERZO", "FINAL_ALMUERZO", "SALIDA", "INGRESO"), site.logTypes());
        assertTrue(logs.stream().allMatch(log -> TimeLog.SOURCE_SCAN.equals(log.getSource())));
        assertTrue(logs.stream().allMatch(log -> site.north.getId().equals(log.getWorkLocationId())));
        assertEquals(List.of(), site.timeAlertTypes());
        assertEquals(List.of("RECORDED", "CHOOSE", "RECORDED", "RECORDED", "CHOOSE", "RECORDED", "CHOOSE", "RECORDED"), outcomes());
    }

    @Test
    @DisplayName("The company's lunch rule is taken off the shift shown to the worker")
    void lunchRule() throws Exception {
        LunchPolicy policy = new LunchPolicy();
        policy.setCompany(site.company);
        policy.setEffectiveFrom(LocalDate.parse("2026-11-01"));
        policy.setLunchMinutes(45);
        policy.setMinShiftMinutes(360);
        lunchPolicyRepository.save(policy);
        scan(token, phone);
        now("2026-11-09T21:00");
        assertEquals(8 * 60 - 45, punch(token, phone, "CLOCK_OUT").number("shiftMinutes"));
    }

    @Test
    @DisplayName("Looking at the sign records nothing")
    void viewRecordsNothing() throws Exception {
        Reply page = view(token, phone);
        assertEquals(200, page.status);
        assertTrue(page.json().get("signedIn").asBoolean());
        assertEquals("worker " + site.number, page.text("workerName"));
        assertEquals("Company " + site.number, page.text("companyName"));
        assertEquals("America/New_York", page.text("timeZone"));
        assertEquals("no-store", page.response.getHeader("Cache-Control"));
        assertEquals(List.of(), site.logs());
        assertEquals(List.of(), evidence());
    }

    @Test
    @DisplayName("A second scan within two minutes records nothing")
    void cooldown() throws Exception {
        Reply in = scan(token, phone);
        pass(Duration.ofSeconds(119));
        Reply again = scan(token, phone);
        assertEquals("ALREADY_RECORDED", again.text("status"));
        assertEquals(in.number("timeLogId"), again.number("timeLogId"));
        assertEquals("INGRESO", again.text("eventType"));
        assertEquals(List.of("FORGOT_CLOCK_IN"), again.list("fixes"));
        // Neither does a choice left open on another tab
        assertEquals("ALREADY_RECORDED", punch(token, phone, "CLOCK_OUT").text("status"));
        pass(Duration.ofSeconds(1));
        choose(scan(token, phone), "START_LUNCH", "CLOCK_OUT");
        assertEquals(1, site.logs().size());
    }

    @Test
    @DisplayName("A short or very long lunch is asked; in between it ends by itself")
    void lunchLengths() throws Exception {
        scan(token, phone);
        now("2026-11-09T16:00");
        punch(token, phone, "START_LUNCH");
        now("2026-11-09T16:19");
        choose(scan(token, phone), "END_LUNCH", "LEAVE_FROM_LUNCH");
        now("2026-11-09T19:01");
        choose(scan(token, phone), "LEAVE_FROM_LUNCH", "END_LUNCH");
        Reply left = punch(token, phone, "LEAVE_FROM_LUNCH");
        recorded(left, "SALIDA");
        assertEquals(180, left.number("shiftMinutes")); // only until lunch started
        assertTrue(left.text("notice").contains("end of lunch"));
        assertEquals(List.of(), left.list("fixes"));
        assertEquals(List.of(TimeAlert.MISSING_LUNCH_END), site.timeAlertTypes());

        now("2026-11-10T13:00");
        scan(token, phone);
        now("2026-11-10T16:00");
        punch(token, phone, "START_LUNCH");
        now("2026-11-10T19:00");
        recorded(scan(token, phone), "FINAL_ALMUERZO"); // exactly 3 h
    }

    @Test
    @DisplayName("An action that no longer fits answers STATE_CHANGED, the same when it is repeated")
    void stateChanged() throws Exception {
        String scanId = newId();
        refused(punch(token, phone, "CLOCK_OUT", scanId), 409, "STATE_CHANGED");
        scan(token, phone);
        minutes(60);
        refused(punch(token, phone, "CLOCK_OUT", scanId), 409, "STATE_CHANGED");
        refused(punch(token, phone, "CLOCK_IN"), 409, "STATE_CHANGED");
        refused(punch(token, phone, "END_LUNCH"), 409, "STATE_CHANGED");
        refused(punch(token, phone, "LEAVE_FROM_LUNCH"), 409, "STATE_CHANGED");
        assertEquals(1, site.logs().size());
    }

    @Test
    @DisplayName("A forgotten shift is closed with no extra time, told, and then they clock in")
    void staleShift() throws Exception {
        scan(token, phone);
        now("2026-11-10T13:00");
        Reply in = scan(token, phone);
        recorded(in, "INGRESO");
        assertTrue(in.text("notice").contains("Monday, November 9"), in.text("notice"));
        List<TimeLog> logs = site.logs();
        assertEquals(List.of("INGRESO", "SALIDA", "INGRESO"), site.logTypes());
        assertEquals(TimeLog.SOURCE_AUTO_CLOSE, logs.get(1).getSource());
        assertEquals(logs.get(0).getTimestamp().plusSeconds(1), logs.get(1).getTimestamp());
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_OUT), site.timeAlertTypes());
    }

    @Test
    @DisplayName("A choice tapped a day later closes the forgotten shift and answers STATE_CHANGED")
    void staleChoice() throws Exception {
        scan(token, phone);
        now("2026-11-10T13:00");
        refused(punch(token, phone, "CLOCK_OUT"), 409, "STATE_CHANGED");
        assertEquals(List.of("INGRESO", "SALIDA"), site.logTypes());
        assertEquals(1, site.alerts(TimeAlert.MISSING_CLOCK_OUT).size());
        assertEquals(List.of("RECORDED", "STATE_CHANGED"), outcomes());
    }

    @Test
    @DisplayName("A scan just after a scan never closes a shift that turns 16 hours old in between")
    void cooldownBeforeStale() throws Exception {
        scan(token, phone);
        now("2026-11-10T04:59");
        punch(token, phone, "START_LUNCH");
        pass(Duration.ofSeconds(90));
        assertEquals("ALREADY_RECORDED", scan(token, phone).text("status"));
        assertEquals(List.of("INGRESO", "INICIO_ALMUERZO"), site.logTypes());
    }

    @Test
    @DisplayName("A night shift stays in the week and at the workplace of its clock-in")
    void nightShift() throws Exception {
        now("2026-11-09T02:00"); // Sunday 9 p.m.
        scan(token, phone);
        now("2026-11-09T10:00"); // Monday 5 a.m., leaving through the other site
        Reply out = punch(site.southToken, phone, "CLOCK_OUT");
        recorded(out, "SALIDA");
        assertEquals(8 * 60, out.number("shiftMinutes"));
        List<TimeLog> logs = site.logs();
        assertEquals(logs.get(0).getWorkWeek().getId(), logs.get(1).getWorkWeek().getId());
        assertEquals(site.north.getId(), logs.get(1).getWorkLocationId());
        TimeAlert alert = site.alerts(TimeAlert.OTHER_WORKPLACE).get(0);
        assertEquals(LocalDate.parse("2026-11-08"), alert.getDate());
    }

    @Test
    @DisplayName("Clocking in where they are not assigned is flagged once; with no assignment it is not")
    void otherWorkplace() throws Exception {
        scan(site.southToken, phone);
        minutes(240);
        punch(site.southToken, phone, "CLOCK_OUT");
        assertEquals(1, site.alerts(TimeAlert.OTHER_WORKPLACE).size());
        assertTrue(site.logs().stream().allMatch(log -> site.south.getId().equals(log.getWorkLocationId())));

        User loose = site.user("loose", RoleName.ROLE_TRABAJADOR);
        String loosePhone = signIn(site.southToken, loose);
        recorded(scan(site.southToken, loosePhone), "INGRESO");
        assertEquals(1, site.alerts(TimeAlert.OTHER_WORKPLACE).size());
    }

    @Test
    @DisplayName("A clock-in in a week already submitted is recorded and flagged")
    void lockedWeek() throws Exception {
        scan(token, phone);
        minutes(240);
        punch(token, phone, "CLOCK_OUT");
        for (WeeklyTimesheet timesheet : timesheetRepository.findAll()) {
            if (timesheet.getUser().getId().equals(site.worker.getId())) {
                timesheet.setStatus(TimesheetStatus.SUBMITTED);
                timesheetRepository.save(timesheet);
            }
        }
        minutes(60);
        recorded(scan(token, phone), "INGRESO");
        assertEquals(List.of(TimeAlert.LOCKED_WEEK), site.timeAlertTypes());
        minutes(60);
        recorded(punch(token, phone, "CLOCK_OUT"), "SALIDA");
    }

    // --- Fixes ---

    @Test
    @DisplayName("Forgot to clock in: the clock-in becomes a clock-out, and the next scan is a clock-in")
    void forgotClockIn() throws Exception {
        now("2026-11-09T22:00");
        Reply in = scan(token, phone);
        minutes(10);
        Reply fixed = fix(token, phone, in.number("timeLogId"), "FORGOT_CLOCK_IN");
        recorded(fixed, "SALIDA");
        assertEquals(in.number("timeLogId"), fixed.number("timeLogId"));
        assertEquals(in.text("timestamp"), fixed.text("timestamp"));
        assertNull(fixed.number("shiftMinutes"));
        assertEquals(List.of(), fixed.list("fixes"));
        assertTrue(fixed.text("notice").contains("clock-in is missing"));
        assertEquals(List.of(TimeAlert.MISSING_CLOCK_IN), site.alertTypes());

        // The original stays as evidence
        assertEquals(List.of("RECORDED", "FIXED"), outcomes());
        assertEquals(List.of("INGRESO", "SALIDA"), evidence().stream().map(ScanEvent::getEventType).toList());

        refused(punch(token, phone, "CLOCK_OUT"), 409, "STATE_CHANGED");
        choose(scan(token, phone), "CLOCK_IN"); // 10 minutes later
        now("2026-11-10T13:00");
        Reply next = scan(token, phone);
        recorded(next, "INGRESO");
        assertNull(next.text("notice"));
        assertEquals(1, site.timeAlertTypes().size());
    }

    @Test
    @DisplayName("Left from lunch: the lunch end becomes a clock-out and only the time before lunch counts")
    void leaveFromLunch() throws Exception {
        scan(token, phone);
        minutes(240);
        punch(token, phone, "START_LUNCH");
        minutes(120);
        Reply back = scan(token, phone);
        recorded(back, "FINAL_ALMUERZO");
        Reply fixed = fix(token, phone, back.number("timeLogId"), "LEAVE_FROM_LUNCH");
        recorded(fixed, "SALIDA");
        assertEquals(240, fixed.number("shiftMinutes"));
        assertEquals(List.of(), fixed.list("fixes"));
        assertEquals(List.of(TimeAlert.MISSING_LUNCH_END), site.timeAlertTypes());
    }

    @Test
    @DisplayName("Lunch start and clock-out can be swapped both ways")
    void swapLunchAndClockOut() throws Exception {
        scan(token, phone);
        minutes(240);
        Reply out = punch(token, phone, "CLOCK_OUT");
        Reply lunch = fix(token, phone, out.number("timeLogId"), "CHANGE_TO_LUNCH");
        recorded(lunch, "INICIO_ALMUERZO");
        assertNull(lunch.number("shiftMinutes"));
        assertEquals(List.of("CHANGE_TO_CLOCK_OUT"), lunch.list("fixes"));
        Reply outAgain = fix(token, phone, out.number("timeLogId"), "CHANGE_TO_CLOCK_OUT");
        recorded(outAgain, "SALIDA");
        assertEquals(240, outAgain.number("shiftMinutes"));
        assertEquals(List.of("INGRESO", "SALIDA"), site.logTypes());
        assertEquals(List.of(), site.timeAlertTypes());
        assertEquals(List.of("INGRESO", "SALIDA", "INICIO_ALMUERZO", "SALIDA"),
                evidence().stream().map(ScanEvent::getEventType).toList());
    }

    @Test
    @DisplayName("A fix is refused late, on an older event, on someone else's, on a button's, or of the wrong kind")
    void refusedFixes() throws Exception {
        Long first = scan(token, phone).number("timeLogId");
        refused(fix(token, phone, first, "CHANGE_TO_LUNCH"), 409, "STATE_CHANGED");
        refused(fix(token, phone, 999_999_999L, "FORGOT_CLOCK_IN"), 409, "STATE_CHANGED");

        User other = site.user("other", RoleName.ROLE_TRABAJADOR);
        String otherPhone = signIn(token, other);
        refused(fix(token, otherPhone, first, "FORGOT_CLOCK_IN"), 409, "STATE_CHANGED");

        pass(Duration.ofSeconds(601));
        refused(fix(token, phone, first, "FORGOT_CLOCK_IN"), 409, "STATE_CHANGED");
        punch(token, phone, "START_LUNCH");
        refused(fix(token, phone, first, "FORGOT_CLOCK_IN"), 409, "STATE_CHANGED");

        TimeLog last = site.logs().get(1);
        last.setSource(TimeLog.SOURCE_BUTTON);
        timeLogRepository.save(last);
        refused(fix(token, phone, last.getId(), "CHANGE_TO_CLOCK_OUT"), 409, "STATE_CHANGED");
        assertEquals(List.of("INGRESO", "INICIO_ALMUERZO"), site.logTypes());
        assertEquals(List.of(), site.alertTypes());
    }

    // --- Repeated requests ---

    @Test
    @DisplayName("Repeating a step gives its first answer, however much later, and records nothing")
    void repeated() throws Exception {
        String scanId = newId();
        Reply first = scan(token, phone, scanId);
        recorded(first, "INGRESO");
        now("2026-11-09T20:00");
        assertEquals(first.body(), scan(token, phone, scanId.toUpperCase()).body());
        String punchId = newId();
        Reply out = punch(token, phone, "CLOCK_OUT", punchId);
        now("2026-11-10T20:00");
        assertEquals(out.body(), punch(token, phone, "CLOCK_OUT", punchId).body());
        assertEquals(2, site.logs().size());
        // Never an answer to something else
        refused(punch(token, phone, "START_LUNCH", punchId), 400, "INVALID_REQUEST");
        refused(scan(token, phone, punchId), 400, "INVALID_REQUEST");
        assertEquals(2, evidence().size());
    }

    @Test
    @DisplayName("The scan id belongs to the worker and has to be a UUID")
    void scanIds() throws Exception {
        String scanId = newId();
        scan(token, phone, scanId);
        User other = site.user("other", RoleName.ROLE_TRABAJADOR);
        recorded(scan(token, signIn(token, other), scanId), "INGRESO");
        assertEquals(1, site.logs(other).size());
        for (String bad : new String[]{"", "1-1-1-1-1", "x".repeat(36), newId() + "0"}) {
            refused(scan(token, phone, bad), 400, "INVALID_REQUEST");
        }
        refused(send(post(token + "/scan", phone, Map.of())), 400, "INVALID_REQUEST");
        refused(punch(token, phone, "SOMETHING"), 400, "INVALID_REQUEST");
        refused(send(post(token + "/punch", phone, Map.of("scanId", newId()))), 400, "INVALID_REQUEST");
        refused(send(post(token + "/fix", phone, Map.of("scanId", newId(), "action", "FORGOT_CLOCK_IN"))), 400, "INVALID_REQUEST");
        refused(send(post(token + "/location", phone, Map.of("denied", true))), 400, "INVALID_REQUEST");
        refused(send(post(token + "/scan", phone, Map.of()).content("{oops")), 400, "INVALID_REQUEST");
        assertEquals(1, site.logs().size());
    }

    @RepeatedTest(5)
    @DisplayName("The same scan sent several times at once records one event and gets one answer")
    void sameScanTogether() throws Exception {
        String scanId = newId();
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            calls.add(() -> scan(token, phone, scanId));
        }
        Set<String> bodies = new HashSet<>();
        for (Reply reply : together(calls)) {
            recorded(reply, "INGRESO");
            bodies.add(reply.body());
        }
        assertEquals(1, bodies.size());
        assertEquals(1, site.logs().size());
        assertEquals(1, evidence().size());
    }

    @RepeatedTest(5)
    @DisplayName("Different scans sent at once record one event; the rest are told it is already recorded")
    void differentScansTogether() throws Exception {
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            calls.add(() -> scan(token, phone));
        }
        List<String> statuses = new ArrayList<>();
        for (Reply reply : together(calls)) {
            statuses.add(reply.text("status"));
        }
        statuses.sort(null);
        assertEquals(List.of("ALREADY_RECORDED", "ALREADY_RECORDED", "ALREADY_RECORDED", "RECORDED"), statuses);
        assertEquals(1, site.logs().size());

        minutes(60);
        List<Callable<Reply>> taps = List.of(() -> punch(token, phone, "CLOCK_OUT"), () -> punch(token, phone, "START_LUNCH"));
        List<String> answers = new ArrayList<>();
        for (Reply reply : together(taps)) {
            answers.add(reply.text("status"));
        }
        answers.sort(null);
        assertEquals(List.of("ALREADY_RECORDED", "RECORDED"), answers);
        assertEquals(2, site.logs().size());
    }

    // --- Location ---

    /** A record that is not a clock-in, so its location is reported afterwards. */
    private Long startLunch() throws Exception {
        recorded(scan(token, phone), "INGRESO");
        minutes(60);
        return punch(token, phone, "START_LUNCH").number("timeLogId");
    }

    /** Evidence of the record of {@link #startLunch()}. */
    private List<ScanEvent> lunchEvidence() {
        return evidence().subList(1, evidence().size());
    }

    @Test
    @DisplayName("Clocking in needs a position inside the area, and is recorded with it")
    void clockInInside() throws Exception {
        for (Object missing : Arrays.asList(null, Map.of(), Map.of("latitude", 25.0), Map.of("latitude", 900.0, "longitude", -80.0))) {
            refused(scanFrom(token, phone, newId(), missing), 409, "LOCATION_REQUIRED");
        }
        Reply far = scanFrom(token, phone, newId(), position(25.01, 20));
        refused(far, 409, "OUTSIDE_AREA");
        assertEquals("You are about 1.1 km from " + site.north.getName() + ". You must be within 150 m to clock in.", far.text("message"));
        refused(scanFrom(token, phone, newId(), position(26.0, 5)), 409, "OUTSIDE_AREA"); // at the other workplace
        assertEquals(List.of(), site.logs());
        assertEquals(List.of(), evidence());

        // The same step, repeated with a position
        String scanId = newId();
        refused(scanFrom(token, phone, scanId, null), 409, "LOCATION_REQUIRED");
        recorded(scanFrom(token, phone, scanId, position(25.001, 20)), "INGRESO");
        recorded(scanFrom(token, phone, scanId, null), "INGRESO"); // the answer was lost: the same one comes back
        assertEquals(1, evidence().size());
        ScanEvent row = evidence().get(0);
        assertEquals(25.001, row.getLatitude());
        assertEquals(20.0, row.getAccuracyMeters());
        assertEquals(111, Math.round(row.getDistanceMeters()));
        minutes(30);
        assertEquals(List.of(), site.alertTypes());
        assertEquals(List.of("INGRESO"), site.logTypes());
    }

    @Test
    @DisplayName("The margin of error counts for the worker up to 100 m; a vague position is not proof")
    void clockInAccuracy() throws Exception {
        // 0.002 degrees are about 222 m; the radius is 150 m
        refused(scanFrom(token, phone, newId(), position(25.002, 50)), 409, "OUTSIDE_AREA");
        refused(scanFrom(token, phone, newId(), position(25.002, -500)), 409, "OUTSIDE_AREA");
        refused(scanFrom(token, phone, newId(), position(25.003, 5000)), 409, "LOCATION_NOT_PRECISE");
        recorded(scanFrom(token, phone, newId(), position(25.002, 80)), "INGRESO");
    }

    @Test
    @DisplayName("A clock-in chosen after a recent clock-out is checked too")
    void chosenClockIn() throws Exception {
        recorded(scan(token, phone), "INGRESO");
        minutes(60);
        recorded(punchFrom(token, phone, "CLOCK_OUT", newId(), null), "SALIDA");
        minutes(5);
        choose(scanFrom(token, phone, newId(), null), "CLOCK_IN");
        refused(punchFrom(token, phone, "CLOCK_IN", newId(), null), 409, "LOCATION_REQUIRED");
        refused(punchFrom(token, phone, "CLOCK_IN", newId(), position(25.01, 5)), 409, "OUTSIDE_AREA");
        assertEquals(List.of("INGRESO", "SALIDA"), site.logTypes());
        recorded(punchFrom(token, phone, "CLOCK_IN", newId(), position(25.0, 5)), "INGRESO");
    }

    @Test
    @DisplayName("Lunch and clock-out never need a location")
    void closingEventsAnywhere() throws Exception {
        recorded(scan(token, phone), "INGRESO");
        minutes(60);
        recorded(punchFrom(token, phone, "START_LUNCH", newId(), position(40.0, 5)), "INICIO_ALMUERZO");
        minutes(30);
        recorded(scanFrom(token, phone, newId(), null), "FINAL_ALMUERZO");
        minutes(60);
        recorded(punchFrom(token, phone, "CLOCK_OUT", newId(), null), "SALIDA");
    }

    @Test
    @DisplayName("A refused clock-in keeps nothing, and the forgotten clock-out is still explained when it is accepted")
    void refusedAfterForgottenShift() throws Exception {
        recorded(scan(token, phone), "INGRESO");
        now("2026-11-10T13:00");
        refused(scanFrom(token, phone, newId(), null), 409, "LOCATION_REQUIRED");
        assertEquals(List.of("INGRESO"), site.logTypes());
        Reply accepted = scan(token, phone);
        recorded(accepted, "INGRESO");
        assertTrue(accepted.text("notice").contains("no clock-out"), accepted.body());
        assertEquals(List.of("INGRESO", "SALIDA", "INGRESO"), site.logTypes());
    }

    @Test
    @DisplayName("A location outside the area is flagged, once for each record")
    void outsideArea() throws Exception {
        Long log = startLunch();
        assertEquals(204, location(token, phone, log, "latitude", 25.01, "longitude", -80.0, "accuracy", 20.0).status);
        TimeAlert alert = site.alerts(TimeAlert.OUTSIDE_AREA).get(0);
        assertTrue(alert.getDetail().contains("1112 m"), alert.getDetail());
        assertEquals(log, alert.getTimeLogId());
        // A second report is ignored
        assertEquals(204, location(token, phone, log, "latitude", 25.0, "longitude", -80.0).status);
        assertEquals(204, location(token, phone, log, "denied", true).status);
        assertEquals(List.of(TimeAlert.OUTSIDE_AREA), site.alertTypes());

        List<ScanEvent> rows = lunchEvidence();
        assertEquals(List.of("RECORDED", "RECORDED", "LOCATION"), outcomes());
        assertNull(rows.get(0).getLatitude()); // a record with no LOCATION row is one that never reported
        assertEquals(25.01, rows.get(1).getLatitude());
        assertEquals(20.0, rows.get(1).getAccuracyMeters());
        assertEquals(1112, Math.round(rows.get(1).getDistanceMeters()));
    }

    @Test
    @DisplayName("The phone's accuracy counts in the worker's favour, up to 100 m")
    void accuracy() throws Exception {
        // 0.002 degrees are about 222 m; the radius is 150 m
        Long log = startLunch();
        location(token, phone, log, "latitude", 25.002, "longitude", -80.0, "accuracy", 80.0);
        assertEquals(List.of(), site.alertTypes());
        minutes(30);
        log = scan(token, phone).number("timeLogId");
        location(token, phone, log, "latitude", 25.003, "longitude", -80.0, "accuracy", 5000.0); // 334 m
        assertEquals(List.of(TimeAlert.OUTSIDE_AREA), site.alertTypes());
        minutes(60);
        log = punch(token, phone, "CLOCK_OUT").number("timeLogId");
        location(token, phone, log, "latitude", 25.002, "longitude", -80.0, "accuracy", -500.0);
        assertEquals(2, site.alertTypes().size());
    }

    @Test
    @DisplayName("A denied, missing or impossible location is flagged as no location")
    void noLocation() throws Exception {
        Long log = startLunch();
        assertEquals(204, location(token, phone, log, "denied", true).status);
        minutes(60);
        log = scan(token, phone).number("timeLogId");
        assertEquals(204, location(token, phone, log, "latitude", 25.0).status);
        minutes(60);
        log = punch(token, phone, "CLOCK_OUT").number("timeLogId");
        assertEquals(204, location(token, phone, log, "latitude", 900.0, "longitude", -80.0).status);
        assertEquals(3, site.alerts(TimeAlert.NO_LOCATION).size());
    }

    @Test
    @DisplayName("A phone that never reports its location is flagged when the time to do it is over")
    void silentPhone() throws Exception {
        Long log = startLunch();
        minutes(14);
        assertEquals(List.of(), site.alertTypes());
        minutes(1);
        assertEquals(List.of(TimeAlert.NO_LOCATION), site.alertTypes());
        assertEquals(log, site.alerts(TimeAlert.NO_LOCATION).get(0).getTimeLogId());
        JsonNode alert = asUser(site.admin, HttpMethod.GET, "/api/admin/time-alerts", null).json().get(0);
        assertEquals("NO_LOCATION", alert.get("type").asText());
        assertTrue(alert.get("resolvable").asBoolean());
        assertEquals(204, asUser(site.admin, HttpMethod.POST, "/api/admin/time-alerts/" + alert.get("id").asLong() + "/resolve", Map.of()).status);

        // One that does is not
        minutes(60);
        log = scan(token, phone).number("timeLogId");
        location(token, phone, log, "latitude", 25.0, "longitude", -80.0);
        minutes(30);
        assertEquals(List.of(), site.alertTypes());
    }

    @Test
    @DisplayName("An accuracy that is not a number counts as none")
    void impossibleAccuracy() throws Exception {
        Long log = startLunch();
        assertEquals(204, location(token, phone, log, "latitude", 40.0, "longitude", -80.0, "accuracy", "NaN").status);
        assertEquals(List.of(TimeAlert.OUTSIDE_AREA), site.alertTypes());
        assertEquals(0.0, lunchEvidence().get(1).getAccuracyMeters());
    }

    @Test
    @DisplayName("Very long workplace names never cost a punch")
    void longNames() throws Exception {
        for (WorkLocation location : List.of(site.north, site.south)) {
            location.setName("N".repeat(250));
            workLocationRepository.save(location);
        }
        recorded(scan(site.southToken, phone), "INGRESO");
        assertEquals(List.of(TimeAlert.OTHER_WORKPLACE), site.alertTypes());
    }

    @Test
    @DisplayName("The location has to be of the worker's own recent scan")
    void foreignLocation() throws Exception {
        Long log = startLunch();
        User other = site.user("other", RoleName.ROLE_TRABAJADOR);
        String otherPhone = signIn(token, other);
        refused(location(token, otherPhone, log, "denied", true), 404, "RECORD_NOT_FOUND");
        refused(location(token, null, log, "denied", true), 401, "NOT_LINKED");
        refused(location(token, phone, 999_999_999L, "denied", true), 404, "RECORD_NOT_FOUND");
        pass(Duration.ofSeconds(15 * 60 + 1));
        refused(location(token, phone, log, "latitude", 25.0, "longitude", -80.0), 404, "RECORD_NOT_FOUND");
        assertEquals(List.of(TimeAlert.NO_LOCATION), site.alertTypes());
    }

    @Test
    @DisplayName("The distance is from the sign that was scanned, not from the sign the report names")
    void locationOfScannedSign() throws Exception {
        Long log = startLunch();
        location(site.southToken, phone, log, "latitude", 26.0, "longitude", -80.0, "accuracy", 5.0);
        assertEquals(1, site.alerts(TimeAlert.OUTSIDE_AREA).size());
        assertEquals(site.north.getId(), lunchEvidence().get(1).getWorkLocationId());
    }
}
