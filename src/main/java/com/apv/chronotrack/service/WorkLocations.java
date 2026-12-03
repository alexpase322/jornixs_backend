package com.apv.chronotrack.service;

import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Which workplace a clock event, a work week or a pay period belongs to.
 *
 * <p>A worker is assigned to one workplace at a time. New clock events record that workplace.
 * Events from before that was recorded fall back to the assignment that was in force when
 * they happened.
 */
public final class WorkLocations {

    /** Id used by the reports to ask for work that belongs to no workplace. */
    public static final long UNASSIGNED_ID = 0L;

    private WorkLocations() {
    }

    /** A workplace by id and name. The id is null for work that belongs to no workplace. */
    public record Ref(Long id, String name) {
        public static final Ref UNASSIGNED = new Ref(null, "Unassigned");

        /** True when this is the workplace a report filter asks for. */
        public boolean matches(Long filterId) {
            if (filterId == null) {
                return true;
            }
            return filterId == UNASSIGNED_ID ? id == null : filterId.equals(id);
        }
    }

    /** Records on a new clock event the workplace its worker is assigned to right now. */
    public static void stamp(TimeLog log, UserWorkAssignmentRepository assignments) {
        if (log.getWorkLocationId() != null || log.getUser() == null) {
            return;
        }
        assignments.findByUserAndIsCurrentTrue(log.getUser()).ifPresent(assignment -> {
            log.setWorkLocationId(assignment.getWorkLocation().getId());
            log.setWorkLocationName(assignment.getWorkLocation().getName());
        });
    }

    /**
     * The workplace of a clock event.
     *
     * @param history the worker's assignments, oldest first
     */
    public static Ref of(TimeLog log, List<UserWorkLocationAssignment> history) {
        if (log.getWorkLocationId() != null) {
            return new Ref(log.getWorkLocationId(), log.getWorkLocationName());
        }
        if (history == null || history.isEmpty()) {
            return Ref.UNASSIGNED;
        }
        LocalDateTime at = log.getTimestamp();
        // The last assignment made on or before the event; an event older than every
        // assignment takes the first one.
        UserWorkLocationAssignment match = history.get(0);
        for (UserWorkLocationAssignment assignment : history) {
            if (assignment.getAssignmentDate() != null && !assignment.getAssignmentDate().isAfter(at)) {
                match = assignment;
            }
        }
        return new Ref(match.getWorkLocation().getId(), match.getWorkLocation().getName());
    }

    /**
     * The workplace where most of the time of these events was worked. A work week or a pay
     * period counts as a whole toward this workplace, so overtime is never split between two.
     */
    public static Ref primary(List<TimeLog> logs, List<UserWorkLocationAssignment> history) {
        // Grouped by id, so a workplace that was renamed along the way still counts as one
        Map<Long, List<TimeLog>> logsById = new LinkedHashMap<>();
        Map<Long, Ref> refsById = new LinkedHashMap<>();
        for (TimeLog log : logs) {
            Ref ref = of(log, history);
            Long key = ref.id() != null ? ref.id() : UNASSIGNED_ID;
            logsById.computeIfAbsent(key, k -> new ArrayList<>()).add(log);
            refsById.put(key, ref);
        }
        Ref best = null;
        long bestMinutes = -1;
        for (Map.Entry<Long, List<TimeLog>> entry : logsById.entrySet()) {
            Ref candidate = refsById.get(entry.getKey());
            long minutes = WorkedTime.paidMinutes(entry.getValue(), List.of());
            boolean tieBreak = minutes == bestMinutes && best != null
                    && Objects.toString(candidate.name(), "").compareToIgnoreCase(Objects.toString(best.name(), "")) < 0;
            if (minutes > bestMinutes || tieBreak) {
                best = candidate;
                bestMinutes = minutes;
            }
        }
        return best != null ? best : Ref.UNASSIGNED;
    }
}
