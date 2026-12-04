package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.ClockInRequestDto;
import com.apv.chronotrack.DTO.TimeLogDTO;
import com.apv.chronotrack.DTO.WorkerCorrectionRequestDto;
import com.apv.chronotrack.models.*;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TimeLogService {

    private final TimeLogRepository timeLogRepository;
    private final UserRepository userRepository;
    private final UserWorkAssignmentRepository assignmentRepository;
    private final WorkWeekRepository workWeekRepository;
    private final PunchService punchService;
    private final TimeCorrectionService correctionService;
    private final ShiftLookup shiftLookup;

    // --- Acciones del Trabajador ---
    @Transactional
    public TimeLogDTO recordClockIn(User user, ClockInRequestDto request) {

        User freshUser = punchService.lockWorker(user.getId());

        // ¡NUEVA VALIDACIÓN! Verificar si el usuario está dentro de la zona de trabajo.
        if (!isWithinGeofence(freshUser, request.getLatitude(), request.getLongitude())) {
            throw new IllegalStateException("Cannot clock in. You are not within the allowed work area.");
        }

        return toDto(punchService.record(new PunchService.PunchRequest(
                freshUser.getId(), PunchAction.CLOCK_IN, TimeLog.SOURCE_BUTTON, null, true)).log());
    }

    // En la clase TimeLogService.java
// ...

    private boolean isWithinGeofence(User user, double userLat, double userLon) {
        // Buscamos la asignación ACTIVA del usuario en la nueva tabla
        Optional<UserWorkLocationAssignment> currentAssignmentOpt = assignmentRepository.findByUserAndIsCurrentTrue(user);

        if (currentAssignmentOpt.isEmpty()) {
            return false; // Si no tiene una asignación activa, no puede marcar ingreso.
        }

        WorkLocation workLocation = currentAssignmentOpt.get().getWorkLocation();

        Double locationLat = workLocation.getLatitude();
        Double locationLon = workLocation.getLongitude();
        Double radius = workLocation.getGeofenceRadiusMeters();

        if (locationLat == null || locationLon == null || radius == null) {
            return true;
        }

        double distance = calculateDistance(locationLat, locationLon, userLat, userLon);
        return distance <= radius;
    }

    static double calculateDistance(double lat1, double lon1, double lat2, double lon2) {
        final int R = 6371; // Radio de la Tierra en kilómetros
        double latDistance = Math.toRadians(lat2 - lat1);
        double lonDistance = Math.toRadians(lon2 - lon1);
        double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(lonDistance / 2) * Math.sin(lonDistance / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        double distance = R * c * 1000; // Convertir a metros
        return distance;
    }

    @Transactional
    public TimeLogDTO recordTimeLog(User user, EventType eventType) {
        PunchAction action = switch (eventType) {
            case INGRESO -> throw new IllegalArgumentException("Clock in with your location.");
            case INICIO_ALMUERZO -> PunchAction.START_LUNCH;
            case FINAL_ALMUERZO -> PunchAction.END_LUNCH;
            case SALIDA -> PunchAction.CLOCK_OUT;
        };
        PunchService.PunchResult result = punchService.record(new PunchService.PunchRequest(
                user.getId(), action, TimeLog.SOURCE_BUTTON, null, true));
        // A forgotten shift is closed instead, so the worker is not left "working" for ever
        return toDto(result.log() != null ? result.log() : result.autoClosed());
    }

    // --- Consultas del Trabajador ---

    /** The shifts of the local day, plus the open shift even when it started before. */
    @Transactional(readOnly = true)
    public List<TimeLogDTO> getTodaysLogs(User user) {
        User worker = findFreshUser(user);
        LocalDate today = CompanyTime.dayOf(worker.getCompany()).apply(shiftLookup.now());
        return withOpenShift(worker, logsInRange(worker, today, today));
    }

    /** The current work week, plus the open shift even when it started last week. */
    @Transactional(readOnly = true)
    public List<TimeLogDTO> getCurrentWeekLogs(User user) {
        User worker = findFreshUser(user);
        LocalDate today = CompanyTime.dayOf(worker.getCompany()).apply(shiftLookup.now());
        return withOpenShift(worker, logsInRange(worker, today.with(DayOfWeek.MONDAY), today.with(DayOfWeek.SUNDAY)));
    }

    @Transactional(readOnly = true)
    public List<TimeLogDTO> getLogsByDateRange(User user, LocalDate startDate, LocalDate endDate) {
        return logsInRange(findFreshUser(user), startDate, endDate).stream().map(TimeLogService::toDto).collect(Collectors.toList());
    }

    // --- Métodos Privados Auxiliares ---

    private List<TimeLog> logsInRange(User worker, LocalDate startDate, LocalDate endDate) {
        List<WorkWeek> weeks = workWeekRepository.findOverlappingWeeks(worker.getCompany(), startDate, endDate);
        if (weeks.isEmpty()) {
            return List.of();
        }
        Map<Long, List<TimeLog>> logsByWeek = timeLogRepository.findByUserAndWorkWeeks(worker, weeks).stream()
                .collect(Collectors.groupingBy(log -> log.getWorkWeek().getId()));
        List<TimeLog> logs = new ArrayList<>();
        for (WorkWeek week : weeks) {
            logs.addAll(WorkedTime.inRange(logsByWeek.getOrDefault(week.getId(), List.of()),
                    week.getStartDate(), week.getEndDate(), startDate, endDate, CompanyTime.dayOf(worker.getCompany())));
        }
        return logs;
    }

    private List<TimeLogDTO> withOpenShift(User worker, List<TimeLog> logs) {
        Map<Long, TimeLog> byId = new LinkedHashMap<>();
        logs.forEach(log -> byId.put(log.getId(), log));
        shiftLookup.openShift(worker).ifPresent(shift -> shift.events().forEach(log -> byId.put(log.getId(), log)));
        return byId.values().stream()
                .sorted(Comparator.comparing(TimeLog::getTimestamp).thenComparing(TimeLog::getId))
                .map(TimeLogService::toDto)
                .collect(Collectors.toList());
    }

    private User findFreshUser(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
    }

    private static TimeLogDTO toDto(TimeLog log) {
        return new TimeLogDTO(log.getId(), log.getEventType(), log.getTimestamp(), log.getWorkWeek().getId());
    }

    @Transactional
    public TimeLogDTO correctWorkerTimeLog(WorkerCorrectionRequestDto request, User worker) {
        return toDto(correctionService.correct(worker.getId(), request.getTimeLogIdToEdit(), request.getEventType(),
                request.getTimestamp(), TimeCorrectionService.Actor.WORKER));
    }
}
