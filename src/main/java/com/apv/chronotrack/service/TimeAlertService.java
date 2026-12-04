package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.TimeAlertDto;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.repository.TimeAlertRepository;
import com.apv.chronotrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** "Needs attention": what an administrator should look at in the time records. */
@Service
@RequiredArgsConstructor
public class TimeAlertService {

    /** Alerts about time that was probably worked but is not recorded. */
    public static final List<String> MISSING_TIME_TYPES =
            List.of(TimeAlert.MISSING_CLOCK_OUT, TimeAlert.MISSING_CLOCK_IN, TimeAlert.MISSING_LUNCH_END);

    private final TimeAlertRepository alertRepository;
    private final UserRepository userRepository;
    private final ShiftLookup shiftLookup;

    /**
     * Opens an alert about a time log. One of the same type that is still open for that log is
     * updated instead of repeated, except edits: each of those is its own line.
     *
     * @param date local day of the shift
     */
    @Transactional
    public TimeAlert raise(String type, TimeLog log, LocalDate date, String detail) {
        return raise(type, log, date, detail, shiftLookup.now());
    }

    /** @param from when it shows on the list; until then it can be withdrawn and nobody sees it */
    @Transactional
    public TimeAlert raise(String type, TimeLog log, LocalDate date, String detail, LocalDateTime from) {
        TimeAlert alert = TimeAlert.WORKER_EDIT.equals(type)
                ? new TimeAlert()
                : alertRepository.findFirstByTimeLogIdAndTypeAndResolvedAtIsNull(log.getId(), type).orElseGet(TimeAlert::new);
        alert.setCompany(log.getUser().getCompany());
        alert.setUser(log.getUser());
        alert.setType(type);
        alert.setTimeLogId(log.getId());
        alert.setWorkLocationName(log.getWorkLocationName());
        alert.setDate(date);
        alert.setDetail(fit(detail));
        alert.setCreatedAt(from);
        return alertRepository.save(alert);
    }

    /** Takes back an open alert about a time log: what it says did not happen. */
    @Transactional
    public void withdraw(String type, TimeLog log) {
        alertRepository.findFirstByTimeLogIdAndTypeAndResolvedAtIsNull(log.getId(), type).ifPresent(alertRepository::delete);
    }

    /** An administrator's correction resolved it. */
    @Transactional
    public void close(String type, Long timeLogId) {
        alertRepository.findFirstByTimeLogIdAndTypeAndResolvedAtIsNull(timeLogId, type).ifPresent(alert -> {
            alert.setResolvedAt(shiftLookup.now());
            alert.setResolvedBy("Time correction");
            alertRepository.save(alert);
        });
    }

    /** Opens an alert about a worker rather than one time log, or updates that day's when it is still open. */
    @Transactional
    public TimeAlert raiseForWorker(String type, User worker, String workplaceName, LocalDate date, String detail) {
        TimeAlert alert = alertRepository.findFirstByUserAndTypeAndDateAndTimeLogIdIsNullAndResolvedAtIsNull(worker, type, date)
                .orElseGet(TimeAlert::new);
        alert.setCompany(worker.getCompany());
        alert.setUser(worker);
        alert.setType(type);
        alert.setWorkLocationName(workplaceName);
        alert.setDate(date);
        alert.setDetail(fit(detail));
        alert.setCreatedAt(shiftLookup.now());
        return alertRepository.save(alert);
    }

    /** Open alerts newest first, plus the open shifts that nobody has closed yet. */
    @Transactional(readOnly = true)
    public List<TimeAlertDto> listOpen(User admin) {
        Company company = fresh(admin).getCompany();
        List<TimeAlertDto> alerts = new ArrayList<>();
        for (TimeAlert alert : alertRepository.findOpen(company, shiftLookup.now())) {
            alerts.add(TimeAlertDto.builder()
                    .id(alert.getId())
                    .type(alert.getType())
                    .workerId(alert.getUser().getId())
                    .workerName(displayName(alert.getUser()))
                    .workplaceName(alert.getWorkLocationName())
                    .date(alert.getDate())
                    .createdAt(alert.getCreatedAt())
                    .detail(alert.getDetail())
                    .resolvable(true)
                    .build());
        }
        for (ShiftLookup.Shift shift : shiftLookup.staleShifts(company)) {
            TimeLog opening = shift.opening();
            User worker = opening.getUser();
            // Someone who left without clocking out would otherwise stay on the list for ever
            if (!worker.isAccountActive() || worker.getRole().getRoleName() != RoleName.ROLE_TRABAJADOR) {
                continue;
            }
            alerts.add(TimeAlertDto.builder()
                    .type(TimeAlert.MISSING_CLOCK_OUT)
                    .workerId(worker.getId())
                    .workerName(displayName(worker))
                    .workplaceName(opening.getWorkLocationName())
                    .date(CompanyTime.dayOf(company).apply(opening.getTimestamp()))
                    .createdAt(opening.getTimestamp().plus(ShiftLookup.STALE_AFTER))
                    .detail("Still open: there is no clock-out for this shift.")
                    .resolvable(false)
                    .build());
        }
        alerts.sort(Comparator.comparing(TimeAlertDto::getCreatedAt).reversed());
        return alerts;
    }

    @Transactional
    public void resolve(User admin, Long alertId) {
        User freshAdmin = fresh(admin);
        TimeAlert alert = alertRepository.findById(alertId)
                .filter(candidate -> candidate.getCompany().getId().equals(freshAdmin.getCompany().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Alert not found."));
        if (alert.getResolvedAt() == null) {
            alert.setResolvedAt(shiftLookup.now());
            alert.setResolvedBy(freshAdmin.getEmail());
            alertRepository.save(alert);
        }
    }

    /** Unresolved MISSING_* alerts on these days, forgotten open shifts included, by worker id. */
    @Transactional(readOnly = true)
    public Map<Long, Integer> missingTimeByWorker(Company company, LocalDate start, LocalDate end) {
        Map<Long, Integer> counts = new HashMap<>();
        alertRepository.findOpenOfTypes(company, MISSING_TIME_TYPES, start, end)
                .forEach(alert -> counts.merge(alert.getUser().getId(), 1, Integer::sum));
        for (ShiftLookup.Shift shift : shiftLookup.staleShifts(company)) {
            LocalDate day = CompanyTime.dayOf(company).apply(shift.opening().getTimestamp());
            if (!day.isBefore(start) && !day.isAfter(end)) {
                counts.merge(shift.opening().getUser().getId(), 1, Integer::sum);
            }
        }
        return counts;
    }

    /** Two long workplace names must not cost a punch. */
    private static String fit(String detail) {
        return detail.length() > TimeAlert.DETAIL_LENGTH ? detail.substring(0, TimeAlert.DETAIL_LENGTH - 3) + "..." : detail;
    }

    static String displayName(User user) {
        return user.getFullName() != null && !user.getFullName().isBlank() ? user.getFullName() : user.getEmail();
    }

    private User fresh(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));
    }
}
