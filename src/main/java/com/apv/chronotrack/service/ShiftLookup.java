package com.apv.chronotrack.service;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.TimeLogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;

/**
 * Reads a worker's shifts and current state from their time logs. A shift is a clock-in and
 * everything up to its clock-out. It only reads; {@link PunchService} writes.
 */
@Service
@RequiredArgsConstructor
public class ShiftLookup {

    /** An open shift older than this is a forgotten clock-out. */
    public static final Duration STALE_AFTER = Duration.ofHours(16);

    /** A corrected closing event further than this from a clock-in is not part of its shift. */
    private static final Duration LONGEST_SHIFT = Duration.ofHours(24);

    private final TimeLogRepository timeLogRepository;
    private final Clock clock;

    public enum Status { OUT, WORKING, ON_LUNCH }

    /** @param events the shift's events, oldest first */
    public record Shift(List<TimeLog> events) {

        /** The clock-in (or the first event there is, when the clock-in is missing). */
        public TimeLog opening() {
            return events.get(0);
        }

        public boolean lunchTaken() {
            return events.stream().anyMatch(log -> log.getEventType() == EventType.INICIO_ALMUERZO);
        }
    }

    /**
     * @param lastEvent the worker's last event, null when there is none
     * @param shift     the shift of the last event, open or just closed; null when there is none
     * @param at        the moment the state was read (UTC)
     */
    public record State(Status status, TimeLog lastEvent, Shift shift, LocalDateTime at) {

        public boolean isOpen() {
            return status != Status.OUT;
        }

        /** True for an open shift older than 16 hours: the worker forgot to clock out. */
        public boolean isStale() {
            return isOpen() && Duration.between(shift.opening().getTimestamp(), at).compareTo(STALE_AFTER) > 0;
        }

        public Duration sinceLastEvent() {
            return lastEvent == null ? null : Duration.between(lastEvent.getTimestamp(), at);
        }
    }

    /** Current UTC time with the precision the database keeps. */
    public LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(ZoneOffset.UTC)).truncatedTo(ChronoUnit.MICROS);
    }

    /** The worker's state now. Rows in the future are ignored. */
    public State currentState(User worker) {
        LocalDateTime now = now();
        List<TimeLog> newestFirst = upTo(worker, now);
        if (newestFirst.isEmpty()) {
            return new State(Status.OUT, null, null, now);
        }
        TimeLog last = newestFirst.get(0);
        return new State(statusAfter(last.getEventType()), last, new Shift(walkBack(newestFirst, false)), now);
    }

    public Optional<Shift> openShift(User worker) {
        State state = currentState(worker);
        return state.isOpen() ? Optional.of(state.shift()) : Optional.empty();
    }

    /** True when an open shift is older than 16 hours at this moment. */
    public boolean isStale(Shift openShift) {
        return Duration.between(openShift.opening().getTimestamp(), now()).compareTo(STALE_AFTER) > 0;
    }

    /** The event right before this one, if any. */
    public Optional<TimeLog> previous(TimeLog log) {
        return upTo(log.getUser(), log.getTimestamp()).stream()
                .filter(other -> isBefore(other, log))
                .findFirst();
    }

    /**
     * The clock-in a closing event at this time belongs to: the last one with no clock-out in
     * between. An automatic clock-out does not count, so a forgotten one can be corrected.
     *
     * @param excludedId the event being edited, if it already exists
     */
    public Optional<TimeLog> openingFor(User worker, LocalDateTime at, Long excludedId) {
        List<TimeLog> newestFirst = upTo(worker, at).stream()
                .filter(log -> excludedId == null || !excludedId.equals(log.getId()))
                .toList();
        if (newestFirst.isEmpty() || isRealClockOut(newestFirst.get(0))) {
            return Optional.empty();
        }
        TimeLog opening = walkBack(newestFirst, true).get(0);
        boolean inReach = opening.getEventType() == EventType.INGRESO
                && Duration.between(opening.getTimestamp(), at).compareTo(LONGEST_SHIFT) <= 0;
        return inReach ? Optional.of(opening) : Optional.empty();
    }

    /** The closing events after a clock-in, up to its clock-out or the next clock-in. */
    public List<TimeLog> closingEventsAfter(TimeLog opening) {
        List<TimeLog> events = new ArrayList<>();
        LocalDateTime limit = opening.getTimestamp().plus(LONGEST_SHIFT);
        for (TimeLog log : timeLogRepository.findTop100ByUserAndTimestampGreaterThanEqualOrderByTimestampAscIdAsc(
                opening.getUser(), opening.getTimestamp())) {
            if (!isBefore(opening, log)) {
                continue;
            }
            if (log.getEventType() == EventType.INGRESO || log.getTimestamp().isAfter(limit)) {
                break;
            }
            events.add(log);
            if (log.getEventType() == EventType.SALIDA) {
                break;
            }
        }
        return events;
    }

    /** The shift right before a clock-in, when it was never closed. */
    public Optional<Shift> openShiftBefore(TimeLog clockIn) {
        List<TimeLog> newestFirst = upTo(clockIn.getUser(), clockIn.getTimestamp()).stream()
                .filter(log -> isBefore(log, clockIn))
                .toList();
        if (newestFirst.isEmpty() || newestFirst.get(0).getEventType() == EventType.SALIDA) {
            return Optional.empty();
        }
        Shift shift = new Shift(walkBack(newestFirst, false));
        // A lunch start with no clock-in counts no time
        boolean counts = shift.opening().getEventType() == EventType.INGRESO || newestFirst.get(0).getEventType() != EventType.INICIO_ALMUERZO;
        return counts ? Optional.of(shift) : Optional.empty();
    }

    /** The first clock-in from this moment on, other than the given event. */
    public Optional<TimeLog> nextClockIn(User worker, LocalDateTime from, Long excludedId) {
        return timeLogRepository.findTop100ByUserAndTimestampGreaterThanEqualOrderByTimestampAscIdAsc(worker, from).stream()
                .filter(log -> log.getEventType() == EventType.INGRESO && !log.getId().equals(excludedId))
                .findFirst();
    }

    /** Open shifts of the company's workers that are older than 16 hours. */
    public List<Shift> staleShifts(Company company) {
        return timeLogRepository.findLastEventsOfOpenShifts(company, now()).stream()
                .map(last -> currentState(last.getUser()))
                .filter(State::isStale)
                .map(State::shift)
                .toList();
    }

    private List<TimeLog> upTo(User worker, LocalDateTime at) {
        return timeLogRepository.findTop100ByUserAndTimestampLessThanEqualOrderByTimestampDescIdDesc(worker, at);
    }

    private static Status statusAfter(EventType last) {
        return switch (last) {
            case INGRESO, FINAL_ALMUERZO -> Status.WORKING;
            case INICIO_ALMUERZO -> Status.ON_LUNCH;
            case SALIDA -> Status.OUT;
        };
    }

    /** From the newest event back to its clock-in, or to the previous clock-out. Oldest first. */
    private static List<TimeLog> walkBack(List<TimeLog> newestFirst, boolean throughAutoClose) {
        LinkedList<TimeLog> events = new LinkedList<>();
        for (TimeLog log : newestFirst) {
            boolean clockOut = throughAutoClose ? isRealClockOut(log) : log.getEventType() == EventType.SALIDA;
            if (clockOut && !events.isEmpty()) {
                break;
            }
            events.addFirst(log);
            if (log.getEventType() == EventType.INGRESO) {
                break;
            }
        }
        return events;
    }

    private static boolean isRealClockOut(TimeLog log) {
        return log.getEventType() == EventType.SALIDA && !TimeLog.SOURCE_AUTO_CLOSE.equals(log.getSource());
    }

    private static boolean isBefore(TimeLog first, TimeLog second) {
        int byTime = first.getTimestamp().compareTo(second.getTimestamp());
        return byTime != 0 ? byTime < 0 : first.getId() < second.getId();
    }
}
