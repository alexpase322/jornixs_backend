package com.apv.chronotrack.service;

import com.apv.chronotrack.exception.PunchNotAllowedException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.PunchAction;
import com.apv.chronotrack.models.PunchFix;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Records every punch, from the dashboard buttons or from a scan. The worker's row is locked
 * first, so a worker's punches and corrections happen one at a time.
 */
@Service
@RequiredArgsConstructor
public class PunchService {

    /** How long the event just scanned can still be changed by the worker. */
    public static final Duration FIX_WINDOW = Duration.ofMinutes(10);

    /** An automatic clock-out comes this long after the shift's last event. */
    static final Duration AUTO_CLOSE_AFTER = Duration.ofSeconds(1);

    private static final DateTimeFormatter DETAIL_TIME = DateTimeFormatter.ofPattern("MM/dd/yyyy h:mm a", Locale.US);

    private final UserRepository userRepository;
    private final TimeLogRepository timeLogRepository;
    private final UserWorkAssignmentRepository assignmentRepository;
    private final WorkWeekService workWeekService;
    private final ShiftLookup shiftLookup;
    private final TimeAlertService alertService;

    /**
     * @param source           {@link TimeLog#SOURCE_BUTTON} or {@link TimeLog#SOURCE_SCAN}
     * @param workplace        where the clock-in happened; null for the worker's assigned workplace.
     *                         Closing events always take the workplace of their clock-in.
     * @param refuseLockedWeek refuse a clock-in in a week already submitted or processed; otherwise it
     *                         is recorded with a LOCKED_WEEK alert. Closing events are never refused.
     */
    public record PunchRequest(Long workerId, PunchAction action, String source, WorkLocation workplace, boolean refuseLockedWeek) {
    }

    /**
     * @param log        the event recorded; null when a closing action found a forgotten shift, which
     *                   was closed automatically instead
     * @param autoClosed the automatic clock-out of a forgotten shift, when there was one
     */
    public record PunchResult(TimeLog log, TimeLog autoClosed) {
    }

    /** @param autoClosed the automatic clock-out just added to a forgotten shift, when there was one */
    public record Ready(User worker, ShiftLookup.State state, TimeLog autoClosed) {
    }

    /** Locks the worker's row until the transaction ends. Call it before reading the worker's records. */
    @Transactional(propagation = Propagation.MANDATORY)
    public User lockWorker(Long workerId) {
        return userRepository.findByIdForUpdate(workerId)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
    }

    /**
     * Locks the worker, closes a forgotten shift if there is one, and returns the state to decide on.
     * Call {@link #record} in the same transaction to act on it.
     */
    @Transactional
    public Ready prepare(Long workerId) {
        User worker = lockWorker(workerId);
        ShiftLookup.State state = shiftLookup.currentState(worker);
        if (!state.isStale()) {
            return new Ready(worker, state, null);
        }
        TimeLog autoClosed = autoClose(worker, state.shift());
        return new Ready(worker, shiftLookup.currentState(worker), autoClosed);
    }

    @Transactional
    public PunchResult record(PunchRequest request) {
        Ready ready = prepare(request.workerId());
        if (ready.autoClosed() != null && request.action() != PunchAction.CLOCK_IN) {
            return new PunchResult(null, ready.autoClosed());
        }
        if (!isAllowed(request.action(), ready.state().status())) {
            TimeLog last = ready.state().lastEvent();
            throw new PunchNotAllowedException("Action not allowed. Last event was: " + (last != null ? last.getEventType() : null));
        }
        TimeLog log = request.action() == PunchAction.CLOCK_IN ? clockIn(ready, request) : close(ready, request);
        return new PunchResult(log, ready.autoClosed());
    }

    /** What the worker can change this event into right now. Empty unless it is their latest event and a recent scan. */
    @Transactional(readOnly = true)
    public List<PunchFix> availableFixes(TimeLog log) {
        ShiftLookup.State state = shiftLookup.currentState(log.getUser());
        if (state.lastEvent() == null || !state.lastEvent().getId().equals(log.getId())
                || !TimeLog.SOURCE_SCAN.equals(log.getSource())
                || state.sinceLastEvent().compareTo(FIX_WINDOW) > 0) {
            return List.of();
        }
        return switch (log.getEventType()) {
            case INGRESO -> List.of(PunchFix.FORGOT_CLOCK_IN);
            case INICIO_ALMUERZO -> List.of(PunchFix.CHANGE_TO_CLOCK_OUT);
            case FINAL_ALMUERZO -> List.of(PunchFix.LEAVE_FROM_LUNCH);
            // Only when they were working: a clock-out made during lunch cannot start another lunch
            case SALIDA -> shiftLookup.previous(log)
                    .map(TimeLog::getEventType)
                    .filter(type -> type == EventType.INGRESO || type == EventType.FINAL_ALMUERZO)
                    .map(type -> List.of(PunchFix.CHANGE_TO_LUNCH))
                    .orElse(List.of());
        };
    }

    /** Changes the event the worker just scanned. Only their latest event, for a few minutes. */
    @Transactional
    public TimeLog convertLast(Long workerId, Long timeLogId, PunchFix fix) {
        User worker = lockWorker(workerId);
        TimeLog log = timeLogRepository.findById(timeLogId)
                .filter(candidate -> candidate.getUser().getId().equals(worker.getId()))
                .filter(candidate -> availableFixes(candidate).contains(fix))
                .orElseThrow(() -> new PunchNotAllowedException("This record can no longer be changed."));
        switch (fix) {
            case FORGOT_CLOCK_IN -> {
                log.setEventType(EventType.SALIDA);
                alertService.raise(TimeAlert.MISSING_CLOCK_IN, log, dayOf(log),
                        "Clocked out at " + describe(log) + " with no clock-in.");
            }
            case LEAVE_FROM_LUNCH -> {
                log.setEventType(EventType.SALIDA);
                raiseMissingLunchEnd(log);
            }
            case CHANGE_TO_LUNCH -> log.setEventType(EventType.INICIO_ALMUERZO);
            case CHANGE_TO_CLOCK_OUT -> log.setEventType(EventType.SALIDA);
        }
        return timeLogRepository.save(log);
    }

    /** Puts a closing event in the week and at the workplace of its shift's clock-in. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void inheritShift(TimeLog log, TimeLog opening) {
        log.setWorkWeek(opening.getWorkWeek());
        WorkLocations.Ref workplace = WorkLocations.of(opening, assignmentRepository.findByUserWithLocation(opening.getUser()));
        log.setWorkLocationId(workplace.id());
        log.setWorkLocationName(workplace.id() != null ? workplace.name() : null);
    }

    /** Forgotten clock-out: closed one second after the last event, so no time is added. */
    @Transactional(propagation = Propagation.MANDATORY)
    public TimeLog autoClose(User worker, ShiftLookup.Shift shift) {
        TimeLog last = shift.events().get(shift.events().size() - 1);
        TimeLog saved = saveClosing(worker, shift.opening(), EventType.SALIDA,
                last.getTimestamp().plus(AUTO_CLOSE_AFTER), TimeLog.SOURCE_AUTO_CLOSE);
        alertService.raise(TimeAlert.MISSING_CLOCK_OUT, saved, dayOf(shift.opening()),
                "No clock-out. The last event was at " + describe(last) + "; nothing after it is counted until it is corrected.");
        return saved;
    }

    private TimeLog clockIn(Ready ready, PunchRequest request) {
        User worker = ready.worker();
        Company company = worker.getCompany();
        LocalDateTime now = ready.state().at();
        WorkWeek week = workWeekService.findOrCreateWeek(company, CompanyTime.dayOf(company).apply(now));
        TimesheetStatus status = workWeekService.findOrCreateTimesheet(worker, week).getStatus();
        boolean locked = status != TimesheetStatus.OPEN;
        if (locked && request.refuseLockedWeek()) {
            throw new IllegalStateException("Cannot record time. This week's timesheet has already been submitted or processed.");
        }
        TimeLog log = new TimeLog();
        log.setUser(worker);
        log.setEventType(EventType.INGRESO);
        log.setTimestamp(now);
        log.setWorkWeek(week);
        log.setSource(request.source());
        if (request.workplace() != null) {
            log.setWorkLocationId(request.workplace().getId());
            log.setWorkLocationName(request.workplace().getName());
        } else {
            WorkLocations.stamp(log, assignmentRepository);
        }
        TimeLog saved = timeLogRepository.save(log);
        if (locked) {
            alertService.raise(TimeAlert.LOCKED_WEEK, saved, dayOf(saved),
                    "Clocked in at " + describe(saved) + " in a week that is already " + status.name().toLowerCase(Locale.ROOT) + ".");
        }
        return saved;
    }

    private TimeLog close(Ready ready, PunchRequest request) {
        TimeLog saved = saveClosing(ready.worker(), ready.state().shift().opening(), request.action().getEventType(),
                ready.state().at(), request.source());
        if (request.action() == PunchAction.LEAVE_FROM_LUNCH) {
            raiseMissingLunchEnd(saved);
        }
        return saved;
    }

    private TimeLog saveClosing(User worker, TimeLog opening, EventType type, LocalDateTime at, String source) {
        TimeLog log = new TimeLog();
        log.setUser(worker);
        log.setEventType(type);
        log.setTimestamp(at);
        log.setSource(source);
        inheritShift(log, opening);
        return timeLogRepository.save(log);
    }

    private void raiseMissingLunchEnd(TimeLog clockOut) {
        TimeLog opening = shiftLookup.openingFor(clockOut.getUser(), clockOut.getTimestamp(), clockOut.getId()).orElse(clockOut);
        alertService.raise(TimeAlert.MISSING_LUNCH_END, clockOut, dayOf(opening),
                "Clocked out at " + describe(clockOut) + " without ending lunch. Nothing after the lunch start is counted until it is corrected.");
    }

    static boolean isAllowed(PunchAction action, ShiftLookup.Status status) {
        return switch (action) {
            case CLOCK_IN -> status == ShiftLookup.Status.OUT;
            case START_LUNCH, CLOCK_OUT -> status == ShiftLookup.Status.WORKING;
            case END_LUNCH, LEAVE_FROM_LUNCH -> status == ShiftLookup.Status.ON_LUNCH;
        };
    }

    private static LocalDate dayOf(TimeLog log) {
        return CompanyTime.dayOf(log.getUser().getCompany()).apply(log.getTimestamp());
    }

    /** The event's time on the company's wall clock, for alert details. */
    static String describe(TimeLog log) {
        Company company = log.getUser().getCompany();
        return CompanyTime.toLocal(company, log.getTimestamp()).format(DETAIL_TIME)
                + (CompanyTime.zoneOf(company) == null ? " UTC" : "");
    }
}
