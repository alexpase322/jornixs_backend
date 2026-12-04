package com.apv.chronotrack.service;

import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Manual corrections, by the worker or by an administrator, with the same shift rules as punches. */
@Service
@RequiredArgsConstructor
public class TimeCorrectionService {

    /** Who corrects, and so which weeks they may touch. */
    public enum Actor { WORKER, ADMIN }

    private static final Duration CLOCK_SKEW = Duration.ofMinutes(2);

    private final PunchService punchService;
    private final ShiftLookup shiftLookup;
    private final WorkWeekService workWeekService;
    private final TimeAlertService alertService;
    private final TimeLogRepository timeLogRepository;
    private final UserWorkAssignmentRepository assignmentRepository;

    /**
     * Adds an event, or changes one when {@code timeLogIdToEdit} is given. A closing event takes
     * the week and workplace of its shift; a clock-in takes the week of its local date and its
     * closing events follow it. A shift left with no clock-out before another clock-in is closed
     * automatically, as a scan would.
     */
    @Transactional
    public TimeLog correct(Long workerId, Long timeLogIdToEdit, EventType type, LocalDateTime timestamp, Actor actor) {
        User worker = punchService.lockWorker(workerId);
        if (timestamp.isAfter(shiftLookup.now().plus(CLOCK_SKEW))) {
            throw new IllegalStateException("The time cannot be in the future.");
        }

        TimeLog log = null;
        if (timeLogIdToEdit != null) {
            log = timeLogRepository.findById(timeLogIdToEdit)
                    .orElseThrow(() -> new EntityNotFoundException("Time log record not found."));
            if (!log.getUser().getId().equals(worker.getId())) {
                throw new SecurityException(actor == Actor.WORKER
                        ? "You do not have permission to edit this record."
                        : "This time log does not belong to the specified worker.");
            }
        }

        Optional<TimeLog> opening = type == EventType.INGRESO
                ? Optional.empty()
                : shiftLookup.openingFor(worker, timestamp, timeLogIdToEdit);
        if (log == null && type == EventType.SALIDA) {
            // The clock-out added to a shift that was closed automatically replaces the automatic one
            log = opening.flatMap(this::automaticClockOut).orElse(null);
        }
        boolean editing = log != null;

        WorkWeek week = opening.map(TimeLog::getWorkWeek)
                .orElseGet(() -> workWeekService.findOrCreateWeek(worker.getCompany(),
                        CompanyTime.dayOf(worker.getCompany()).apply(timestamp)));
        requireEditable(worker, week, actor);

        WorkWeek oldWeek = null;
        LocalDateTime oldTimestamp = null;
        boolean wasClockIn = false;
        boolean wasAutomatic = false;
        List<TimeLog> shiftEvents = new ArrayList<>();
        String change = "Added ";
        if (editing) {
            oldWeek = log.getWorkWeek();
            if (!oldWeek.getId().equals(week.getId())) {
                requireEditable(worker, oldWeek, actor);
            }
            oldTimestamp = log.getTimestamp();
            wasClockIn = log.getEventType() == EventType.INGRESO;
            wasAutomatic = TimeLog.SOURCE_AUTO_CLOSE.equals(log.getSource());
            if (wasClockIn) {
                shiftEvents.addAll(shiftLookup.closingEventsAfter(log));
            }
            change = "Changed " + name(log.getEventType()) + " " + PunchService.describe(log) + " to ";
        } else {
            log = new TimeLog();
            log.setUser(worker);
        }

        log.setEventType(type);
        log.setTimestamp(timestamp);
        log.setSource(TimeLog.SOURCE_CORRECTION);
        if (opening.isPresent()) {
            punchService.inheritShift(log, opening.get());
        } else {
            log.setWorkWeek(week);
        }
        TimeLog saved = timeLogRepository.saveAndFlush(log);
        opening.ifPresent(clockIn -> settleAutomaticClockOut(clockIn, saved, actor));
        if (wasAutomatic && type == EventType.SALIDA && actor == Actor.ADMIN) {
            alertService.close(TimeAlert.MISSING_CLOCK_OUT, saved.getId());
        }
        if (type == EventType.INGRESO) {
            closeShiftBefore(worker, saved);
            shiftEvents.addAll(shiftLookup.closingEventsAfter(saved));
        }
        if (opening.isEmpty() && !editing) {
            stampWorkplace(saved, shiftEvents);
        }
        reattach(worker, type == EventType.INGRESO ? saved : null, oldWeek, shiftEvents, actor);
        if (wasClockIn && type != EventType.INGRESO) {
            reopenCurrentShift(worker, actor);
        }
        shiftLookup.nextClockIn(worker, timestamp, saved.getId()).ifPresent(next -> closeShiftBefore(worker, next));
        if (editing) {
            shiftLookup.nextClockIn(worker, oldTimestamp, saved.getId()).ifPresent(next -> closeShiftBefore(worker, next));
        }

        if (actor == Actor.WORKER) {
            LocalDate day = CompanyTime.dayOf(worker.getCompany()).apply(opening.orElse(saved).getTimestamp());
            alertService.raise(TimeAlert.WORKER_EDIT, saved, day, change + name(type) + " " + PunchService.describe(saved) + ".");
        }
        return saved;
    }

    /** Deletes an event. The caller holds the worker's lock and checked that its week can be edited. */
    @Transactional
    public void delete(TimeLog log) {
        User worker = log.getUser();
        boolean wasClockIn = log.getEventType() == EventType.INGRESO;
        List<TimeLog> shiftEvents = wasClockIn ? shiftLookup.closingEventsAfter(log) : List.of();
        timeLogRepository.delete(log);
        timeLogRepository.flush();
        if (wasClockIn) {
            reattach(worker, null, log.getWorkWeek(), shiftEvents, Actor.ADMIN);
            reopenCurrentShift(worker, Actor.ADMIN);
        }
        shiftLookup.nextClockIn(worker, log.getTimestamp(), log.getId()).ifPresent(next -> closeShiftBefore(worker, next));
    }

    private void requireEditable(User worker, WorkWeek week, Actor actor) {
        if (!isEditable(worker, week, actor)) {
            throw new IllegalStateException(actor == Actor.WORKER
                    ? "Action denied: you cannot modify a week that has already been submitted or is under review."
                    : "Action denied: cannot modify a record from an already approved week.");
        }
    }

    private boolean isEditable(User worker, WorkWeek week, Actor actor) {
        TimesheetStatus status = workWeekService.findOrCreateTimesheet(worker, week).getStatus();
        return actor == Actor.WORKER
                ? status == TimesheetStatus.OPEN || status == TimesheetStatus.REJECTED
                : status != TimesheetStatus.APPROVED;
    }

    /** A new event with no clock-in of its own: where its shift was scanned, or the assigned workplace. */
    private void stampWorkplace(TimeLog log, List<TimeLog> shiftEvents) {
        shiftEvents.stream()
                .filter(event -> TimeLog.SOURCE_SCAN.equals(event.getSource()) && event.getWorkLocationId() != null)
                .findFirst()
                .ifPresent(scanned -> {
                    log.setWorkLocationId(scanned.getWorkLocationId());
                    log.setWorkLocationName(scanned.getWorkLocationName());
                });
        WorkLocations.stamp(log, assignmentRepository);
        timeLogRepository.save(log);
    }

    /**
     * Closing events go where their clock-in is.
     *
     * @param clockIn the corrected clock-in; null when the one they had is gone, so they go back to
     *                the shift before it
     * @param oldWeek the week the corrected event was in, if any
     */
    private void reattach(User worker, TimeLog clockIn, WorkWeek oldWeek, List<TimeLog> shiftEvents, Actor actor) {
        for (TimeLog event : shiftEvents) {
            TimeLog opening = shiftLookup.openingFor(worker, event.getTimestamp(), event.getId()).orElse(clockIn);
            if (opening == null) {
                continue;
            }
            boolean toClockIn = clockIn != null && opening.getId().equals(clockIn.getId());
            Optional<TimeLog> automatic = toClockIn ? Optional.empty() : automaticClockOut(opening)
                    .filter(auto -> !auto.getId().equals(event.getId()) && auto.getTimestamp().isBefore(event.getTimestamp()));
            if (automatic.isPresent() && (TimeLog.SOURCE_AUTO_CLOSE.equals(event.getSource())
                    || Duration.between(opening.getTimestamp(), event.getTimestamp()).compareTo(ShiftLookup.STALE_AFTER) > 0)) {
                continue; // that shift really was forgotten
            }
            boolean alreadyThere = event.getWorkWeek().getId().equals(opening.getWorkWeek().getId());
            boolean cameWithTheShift = oldWeek != null && event.getWorkWeek().getId().equals(oldWeek.getId());
            // An older row may sit in a third week; it is only moved when that week can be edited
            if ((alreadyThere || cameWithTheShift || isEditable(worker, event.getWorkWeek(), actor))
                    && (toClockIn || isEditable(worker, opening.getWorkWeek(), actor))) {
                punchService.inheritShift(event, opening);
                timeLogRepository.save(event);
                automatic.ifPresent(auto -> removeAutomaticClockOut(auto, actor));
            }
        }
    }

    /** Two clock-ins in a row would pay everything in between: the earlier shift is closed as forgotten. */
    private void closeShiftBefore(User worker, TimeLog clockIn) {
        shiftLookup.openShiftBefore(clockIn).ifPresent(shift -> {
            TimeLog last = shift.events().get(shift.events().size() - 1);
            // Events a second apart are the same one twice
            if (last.getTimestamp().plus(PunchService.AUTO_CLOSE_AFTER).isBefore(clockIn.getTimestamp())) {
                punchService.autoClose(worker, shift);
            }
        });
    }

    /** A shift closed automatically gets its real clock-out, or stays closed after the event just corrected. */
    private void settleAutomaticClockOut(TimeLog opening, TimeLog saved, Actor actor) {
        automaticClockOut(opening).filter(auto -> !auto.getId().equals(saved.getId())).ifPresent(auto -> {
            if (saved.getEventType() == EventType.SALIDA) {
                removeAutomaticClockOut(auto, actor);
            } else if (!auto.getTimestamp().isAfter(saved.getTimestamp())) {
                auto.setTimestamp(saved.getTimestamp().plus(PunchService.AUTO_CLOSE_AFTER));
                timeLogRepository.saveAndFlush(auto);
            }
        });
    }

    /** With the clock-in that closed it gone, a shift that can still be going on is open again. */
    private void reopenCurrentShift(User worker, Actor actor) {
        ShiftLookup.State state = shiftLookup.currentState(worker);
        if (state.lastEvent() != null && TimeLog.SOURCE_AUTO_CLOSE.equals(state.lastEvent().getSource())) {
            TimeLog opening = state.shift().opening();
            if (opening.getEventType() == EventType.INGRESO
                    && Duration.between(opening.getTimestamp(), state.at()).compareTo(ShiftLookup.STALE_AFTER) <= 0
                    && isEditable(worker, opening.getWorkWeek(), actor)) {
                removeAutomaticClockOut(state.lastEvent(), actor);
            }
        }
    }

    /** Only an administrator's correction closes its alert too. */
    private void removeAutomaticClockOut(TimeLog auto, Actor actor) {
        if (actor == Actor.ADMIN) {
            alertService.close(TimeAlert.MISSING_CLOCK_OUT, auto.getId());
        }
        timeLogRepository.delete(auto);
        timeLogRepository.flush();
    }

    private Optional<TimeLog> automaticClockOut(TimeLog opening) {
        return shiftLookup.closingEventsAfter(opening).stream()
                .filter(event -> TimeLog.SOURCE_AUTO_CLOSE.equals(event.getSource()))
                .findFirst();
    }

    private static String name(EventType type) {
        return switch (type) {
            case INGRESO -> "clock-in";
            case INICIO_ALMUERZO -> "lunch start";
            case FINAL_ALMUERZO -> "lunch end";
            case SALIDA -> "clock-out";
        };
    }
}
