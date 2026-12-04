package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.ClockInRequestDto;
import com.apv.chronotrack.exception.PunchNotAllowedException;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.PunchAction;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkerType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** Real threads and real transactions, each one committed. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PunchConcurrencyTest extends TimeTestSupport {

    @BeforeEach
    void setUp() {
        createCompany(NEW_YORK);
        now("2026-11-09T13:00"); // first Monday morning of a week nobody has punched in
    }

    /** Starts everything at the same moment and returns the failures. */
    private static List<Throwable> together(List<Callable<?>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CyclicBarrier barrier = new CyclicBarrier(calls.size());
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Callable<?> call : calls) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return call.call();
                }));
            }
            List<Throwable> failures = new ArrayList<>();
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    failures.add(e.getCause());
                }
            }
            return failures;
        } finally {
            pool.shutdownNow();
        }
    }

    private PunchService.PunchRequest scan(User user, PunchAction action) {
        return new PunchService.PunchRequest(user.getId(), action, TimeLog.SOURCE_SCAN, north, false);
    }

    @RepeatedTest(3)
    @DisplayName("First punches of the week by several workers at once create one week")
    void firstPunchOfTheWeek() throws Exception {
        List<Callable<?>> calls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            User user = createUser("w" + i + "@example.com", RoleName.ROLE_TRABAJADOR, WorkerType.CONTRACTOR_1099);
            calls.add(() -> punchService.record(scan(user, PunchAction.CLOCK_IN)));
        }
        assertEquals(List.of(), together(calls));
        assertEquals(1, workWeekRepository.count());
        assertEquals(6, timesheetRepository.count());
        assertEquals(6, timeLogRepository.count());
    }

    @RepeatedTest(3)
    @DisplayName("A double tap records one event, from the button and from a scan")
    void doubleTap() throws Exception {
        ClockInRequestDto request = new ClockInRequestDto();
        request.setLatitude(25.0);
        request.setLongitude(-80.0);
        List<Throwable> failures = together(List.of(
                () -> timeLogService.recordClockIn(worker, request),
                () -> timeLogService.recordClockIn(worker, request),
                () -> punchService.record(scan(worker, PunchAction.CLOCK_IN))));
        assertEquals(2, failures.size());
        failures.forEach(failure -> assertInstanceOf(PunchNotAllowedException.class, failure));
        assertEquals(1, timeLogRepository.count());
        assertEquals(1, timesheetRepository.count());
        assertEquals(1, workWeekRepository.count());

        now("2026-11-09T17:00");
        List<Throwable> lunchOrOut = together(List.of(
                () -> timeLogService.recordTimeLog(worker, EventType.SALIDA),
                () -> timeLogService.recordTimeLog(worker, EventType.SALIDA)));
        assertEquals(1, lunchOrOut.size());
        assertEquals(2, timeLogRepository.count());
    }

    @RepeatedTest(3)
    @DisplayName("A forgotten shift is closed once even when two requests find it at the same time")
    void autoCloseOnce() throws Exception {
        punchService.record(scan(worker, PunchAction.CLOCK_IN));
        now("2026-11-10T13:00");
        List<Throwable> failures = together(List.of(
                () -> punchService.record(scan(worker, PunchAction.CLOCK_IN)),
                () -> punchService.record(scan(worker, PunchAction.CLOCK_IN)),
                () -> timeLogService.recordTimeLog(worker, EventType.SALIDA)));
        // One clock-in wins; the button either closes the forgotten shift or the shift the clock-in opened
        List<TimeLog> logs = timeLogRepository.findAll();
        assertEquals(1, logs.stream().filter(log -> TimeLog.SOURCE_AUTO_CLOSE.equals(log.getSource())).count());
        assertEquals(1, alertRepository.count());
        failures.forEach(failure -> assertInstanceOf(PunchNotAllowedException.class, failure));
    }

    @RepeatedTest(3)
    @DisplayName("Submitting while clocking in: either the submit is refused or the clock-in is, never both accepted")
    void submitWhileClockingIn() throws Exception {
        punchService.record(scan(worker, PunchAction.CLOCK_IN));
        now("2026-11-09T15:00");
        punchService.record(scan(worker, PunchAction.CLOCK_OUT));
        now("2026-11-09T16:00");
        Long week = workWeekRepository.findAll().get(0).getId();
        List<Throwable> failures = together(List.of(
                () -> {
                    timesheetService.submitTimesheet(worker, week);
                    return null;
                },
                () -> punchService.record(new PunchService.PunchRequest(worker.getId(), PunchAction.CLOCK_IN, TimeLog.SOURCE_BUTTON, north, true))));
        assertEquals(1, failures.size());
        assertInstanceOf(IllegalStateException.class, failures.get(0));
    }
}
