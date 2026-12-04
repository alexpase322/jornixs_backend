package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.ScanPageDto;
import com.apv.chronotrack.DTO.ScanRequests;
import com.apv.chronotrack.DTO.ScanResultDto;
import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.PunchAction;
import com.apv.chronotrack.models.ScanDevice;
import com.apv.chronotrack.models.ScanEvent;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.ScanEventRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * What happens when a worker scans a sign with their own phone. It decides; {@link PunchService}
 * records. Every step holds the worker's lock and leaves a {@link ScanEvent} row.
 */
@Service
@RequiredArgsConstructor
public class ScanService {

    /** A second scan this soon records nothing. */
    private static final Duration COOLDOWN = Duration.ofMinutes(2);
    /** A clock-in this soon after a clock-out is asked first. */
    private static final Duration ASK_AFTER_CLOCK_OUT = Duration.ofMinutes(30);
    private static final Duration SHORTEST_LUNCH = Duration.ofMinutes(20);
    private static final Duration LONGEST_LUNCH = Duration.ofHours(3);
    /** How long after the punch its location is accepted. */
    private static final Duration LOCATION_WINDOW = Duration.ofMinutes(15);
    private static final double MAX_ACCURACY_METERS = 100;

    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final DateTimeFormatter NOTICE_DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US);
    private static final String MISSING_CLOCK_IN_NOTICE = "Your administrator will see that the clock-in is missing.";
    private static final String MISSING_LUNCH_END_NOTICE = "Your administrator will see that the end of lunch is missing.";

    private final ScanSignService signService;
    private final ScanDeviceService deviceService;
    private final PunchService punchService;
    private final ShiftLookup shiftLookup;
    private final TimeAlertService alertService;
    private final PayrollCalculationService calculationService;
    private final ScanEventRepository eventRepository;
    private final TimeLogRepository timeLogRepository;
    private final UserRepository userRepository;
    private final UserWorkAssignmentRepository assignmentRepository;
    private final WorkLocationRepository locationRepository;
    private final ObjectMapper objectMapper;

    /** @param result null when the step is no longer possible (STATE_CHANGED) */
    public record Answer(ScanResultDto result) {
    }

    /** @param credential the new phone credential, for the cookie */
    public record Linked(ScanPageDto page, String credential) {
    }

    /** One request of a worker whose row is locked. */
    private record Step(ScanSignService.Place place, ScanDevice device, User worker, String scanId, String name,
                        ScanRequests.Position position) {
        Company company() {
            return place.company();
        }

        WorkLocation workplace() {
            return place.workplace();
        }
    }

    // --- Before recording ---

    @Transactional(readOnly = true)
    public ScanPageDto view(String token, String credential) {
        ScanSignService.Place place = signService.require(token);
        return page(place, deviceService.findLinked(credential, place.company()).map(ScanDevice::getUser).orElse(null));
    }

    /**
     * Remembers this phone for a worker who just proved who they are.
     *
     * @param sessionStart  when the worker's session started (UTC), if that is the proof instead of the password
     * @param oldCredential the cookie the browser had, if any
     */
    @Transactional
    public Linked link(String token, Long workerId, LocalDateTime sessionStart, String oldCredential, String label) {
        ScanSignService.Place place = signService.require(token);
        // Locked, so phones signed out at the same time are not linked again
        User worker = userRepository.findByIdForUpdate(workerId)
                .filter(ScanDeviceService::isActiveWorker)
                .orElseThrow(ScanService::notLinked);
        if (!worker.getCompany().getId().equals(place.company().getId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "WRONG_COMPANY", "This sign belongs to another company.");
        }
        if (sessionStart != null && worker.getScanLinksValidFrom() != null && !sessionStart.isAfter(worker.getScanLinksValidFrom())) {
            throw notLinked();
        }
        deviceService.find(oldCredential).ifPresent(old -> {
            User owner = old.getUser();
            if (!owner.getId().equals(worker.getId()) && owner.getCompany().getId().equals(worker.getCompany().getId())) {
                // The last one to use this phone may not be the one whose session is still in it
                if (sessionStart != null) {
                    throw notLinked();
                }
                alertService.raiseForWorker(TimeAlert.SHARED_PHONE, worker, place.workplace().getName(),
                        CompanyTime.dayOf(place.company()).apply(shiftLookup.now()),
                        "Signed in on a phone that " + TimeAlertService.displayName(owner) + " was using.");
            }
            // The browser is about to forget it
            deviceService.revoke(old);
        });
        return new Linked(page(place, worker), deviceService.create(worker, label));
    }

    // --- Steps ---

    @Transactional
    public Answer scan(String token, String credential, ScanRequests.Scan request) {
        return run(token, credential, request.scanId(), "SCAN", request.position(), this::decide);
    }

    @Transactional
    public Answer punch(String token, String credential, ScanRequests.Punch request) {
        return run(token, credential, request.scanId(), "PUNCH " + request.action(), request.position(), step -> {
            require(request.action());
            ShiftLookup.State before = shiftLookup.currentState(step.worker());
            if (justScanned(before)) {
                return alreadyRecorded(step, before.lastEvent());
            }
            PunchService.Ready ready = punchService.prepare(step.worker().getId());
            if (!PunchService.isAllowed(request.action(), ready.state().status())) {
                return stateChanged(step);
            }
            return record(step, request.action(), ready.autoClosed() != null ? forgottenClockOut(step, before) : null);
        });
    }

    @Transactional
    public Answer fix(String token, String credential, ScanRequests.Fix request) {
        return run(token, credential, request.scanId(), "FIX " + request.action() + " " + request.timeLogId(), null, step -> {
            require(request.action());
            require(request.timeLogId());
            boolean possible = timeLogRepository.findById(request.timeLogId())
                    .filter(log -> log.getUser().getId().equals(step.worker().getId()))
                    .filter(log -> punchService.availableFixes(log).contains(request.action()))
                    .isPresent();
            if (!possible) {
                return stateChanged(step);
            }
            TimeLog log = punchService.convertLast(step.worker().getId(), request.timeLogId(), request.action());
            String notice = switch (request.action()) {
                case FORGOT_CLOCK_IN -> MISSING_CLOCK_IN_NOTICE;
                case LEAVE_FROM_LUNCH -> MISSING_LUNCH_END_NOTICE;
                case CHANGE_TO_LUNCH, CHANGE_TO_CLOCK_OUT -> null;
            };
            return answer(step, ScanEvent.FIXED, log, result(step, ScanResultDto.Status.RECORDED, log, notice));
        });
    }

    /** Checks the sign and the phone, locks the worker, and gives a repeated step its first answer again. */
    private Answer run(String token, String credential, String scanId, String name, ScanRequests.Position position,
                       Function<Step, Answer> action) {
        ScanSignService.Place place = signService.require(token);
        ScanDevice device = deviceService.findLinked(credential, place.company()).orElseThrow(ScanService::notLinked);
        String id = scanId == null ? "" : scanId.toLowerCase(Locale.ROOT);
        if (!UUID.matcher(id).matches()) {
            throw invalidRequest();
        }
        User worker = punchService.lockWorker(device.getUser().getId());
        Optional<ScanEvent> first = eventRepository.findByUserIdAndScanId(worker.getId(), id);
        if (first.isPresent() && !first.get().getStep().equals(name)) {
            throw invalidRequest();
        }
        Answer answer = first.map(event -> new Answer(read(event.getAnswer())))
                .orElseGet(() -> action.apply(new Step(place, device, worker, id, name, position)));
        deviceService.renew(device);
        return answer;
    }

    /** What a plain scan does in each state. */
    private Answer decide(Step step) {
        ShiftLookup.State before = shiftLookup.currentState(step.worker());
        if (justScanned(before)) {
            return alreadyRecorded(step, before.lastEvent());
        }
        PunchService.Ready ready = punchService.prepare(step.worker().getId());
        ShiftLookup.State state = ready.state();
        String notice = ready.autoClosed() != null ? forgottenClockOut(step, before) : null;
        Duration sinceLast = state.sinceLastEvent();
        return switch (state.status()) {
            case OUT -> {
                boolean justLeft = sinceLast != null && sinceLast.compareTo(ASK_AFTER_CLOCK_OUT) < 0;
                yield justLeft ? choose(step, notice, PunchAction.CLOCK_IN) : record(step, PunchAction.CLOCK_IN, notice);
            }
            case WORKING -> state.shift().lunchTaken()
                    ? choose(step, notice, PunchAction.CLOCK_OUT, PunchAction.START_LUNCH)
                    : choose(step, notice, PunchAction.START_LUNCH, PunchAction.CLOCK_OUT);
            case ON_LUNCH -> {
                if (sinceLast.compareTo(SHORTEST_LUNCH) < 0) {
                    yield choose(step, notice, PunchAction.END_LUNCH, PunchAction.LEAVE_FROM_LUNCH);
                }
                yield sinceLast.compareTo(LONGEST_LUNCH) > 0
                        ? choose(step, notice, PunchAction.LEAVE_FROM_LUNCH, PunchAction.END_LUNCH)
                        : record(step, PunchAction.END_LUNCH, notice);
            }
        };
    }

    private Answer record(Step step, PunchAction action, String notice) {
        if (action == PunchAction.CLOCK_IN) {
            requireInside(step);
        }
        TimeLog log = punchService.record(new PunchService.PunchRequest(step.worker().getId(), action,
                TimeLog.SOURCE_SCAN, step.workplace(), false)).log();
        flagOtherWorkplace(step, log);
        if (action != PunchAction.CLOCK_IN) {
            // Withdrawn when the position arrives; a phone that never reports one is flagged
            alertService.raise(TimeAlert.NO_LOCATION, log, shiftDay(log),
                    "Scanned at " + PunchService.describe(log) + " and the phone never reported its location.",
                    shiftLookup.now().plus(LOCATION_WINDOW));
        }
        String shown = action == PunchAction.LEAVE_FROM_LUNCH ? MISSING_LUNCH_END_NOTICE : notice;
        return answer(step, ScanEvent.RECORDED, log, result(step, ScanResultDto.Status.RECORDED, log, shown));
    }

    private Answer choose(Step step, String notice, PunchAction... choices) {
        ScanResultDto result = result(step, ScanResultDto.Status.CHOOSE, null, notice);
        result.setChoices(List.of(choices));
        return answer(step, ScanEvent.CHOOSE, null, result);
    }

    private Answer alreadyRecorded(Step step, TimeLog last) {
        return answer(step, ScanEvent.ALREADY_RECORDED, last, result(step, ScanResultDto.Status.ALREADY_RECORDED, last, null));
    }

    /** Answered, not thrown: an automatic clock-out made on the way must be kept. */
    private Answer stateChanged(Step step) {
        return answer(step, ScanEvent.STATE_CHANGED, null, null);
    }

    private Answer answer(Step step, String outcome, TimeLog log, ScanResultDto result) {
        ScanEvent.ScanEventBuilder event = evidence(step.workplace(), step.company(), step.worker(), step.device())
                .scanId(step.scanId())
                .step(step.name())
                .outcome(outcome)
                .answer(write(result));
        if (log != null) {
            event.timeLogId(log.getId()).eventType(log.getEventType().name()).eventTimestamp(log.getTimestamp());
            if (outcome.equals(ScanEvent.RECORDED) && log.getEventType() == EventType.INGRESO) {
                locate(event, step.workplace(), step.position());
            }
        }
        eventRepository.save(event.build());
        return new Answer(result);
    }

    private static boolean justScanned(ShiftLookup.State state) {
        return state.lastEvent() != null && TimeLog.SOURCE_SCAN.equals(state.lastEvent().getSource())
                && state.sinceLastEvent().compareTo(COOLDOWN) < 0;
    }

    /** Once when they clock in, and again only if they go on to scan at yet another workplace. */
    private void flagOtherWorkplace(Step step, TimeLog log) {
        Long scanned = step.workplace().getId();
        if (log.getEventType() != EventType.INGRESO && scanned.equals(log.getWorkLocationId())) {
            return;
        }
        List<WorkLocation> assigned = assignmentRepository.findByUserWithLocation(step.worker()).stream()
                .filter(UserWorkLocationAssignment::isCurrent)
                .map(UserWorkLocationAssignment::getWorkLocation)
                .toList();
        if (assigned.isEmpty() || assigned.stream().anyMatch(location -> location.getId().equals(scanned))) {
            return;
        }
        alertService.raise(TimeAlert.OTHER_WORKPLACE, log, shiftDay(log),
                "Scanned at " + step.workplace().getName() + " at " + PunchService.describe(log)
                        + "; the assigned workplace is " + assigned.get(0).getName() + ".");
    }

    // --- Location ---

    /**
     * Clocking in is only possible at the workplace, as with the dashboard button. The other events are
     * always recorded, so time that was worked is never lost. Thrown, so nothing of the step is kept.
     */
    private static void requireInside(Step step) {
        ScanRequests.Position position = step.position();
        if (!isValid(position)) {
            throw new ApiException(HttpStatus.CONFLICT, "LOCATION_REQUIRED", "Share your location to clock in.");
        }
        WorkLocation workplace = step.workplace();
        double distance = distance(workplace, position);
        if (!isOutside(workplace, position, distance)) {
            return;
        }
        if (accuracy(position) > MAX_ACCURACY_METERS) {
            throw new ApiException(HttpStatus.CONFLICT, "LOCATION_NOT_PRECISE",
                    "Your phone only gave an approximate location. Turn on precise location for your browser and try again.");
        }
        throw new ApiException(HttpStatus.CONFLICT, "OUTSIDE_AREA",
                "You are about " + distanceText(distance) + " from " + workplace.getName() + ". You must be within "
                        + distanceText(workplace.getGeofenceRadiusMeters()) + " to clock in.");
    }

    private static double distance(WorkLocation workplace, ScanRequests.Position position) {
        return TimeLogService.calculateDistance(workplace.getLatitude(), workplace.getLongitude(),
                position.latitude(), position.longitude());
    }

    private static double accuracy(ScanRequests.Position position) {
        return position.accuracy() != null && Double.isFinite(position.accuracy()) ? Math.max(0, position.accuracy()) : 0;
    }

    /** The phone's own margin of error counts in favour of the worker, up to a limit. */
    private static boolean isOutside(WorkLocation workplace, ScanRequests.Position position, double distance) {
        return distance - Math.min(accuracy(position), MAX_ACCURACY_METERS) > workplace.getGeofenceRadiusMeters();
    }

    private static String distanceText(double meters) {
        return meters < 1000 ? Math.round(meters) + " m" : String.format(Locale.US, "%.1f km", meters / 1000);
    }

    private static boolean isValid(ScanRequests.Position position) {
        return position != null
                && position.latitude() != null && Math.abs(position.latitude()) <= 90
                && position.longitude() != null && Math.abs(position.longitude()) <= 180;
    }

    private static void locate(ScanEvent.ScanEventBuilder event, WorkLocation scanned, ScanRequests.Position position) {
        event.latitude(position.latitude())
                .longitude(position.longitude())
                .accuracyMeters(accuracy(position))
                .distanceMeters(distance(scanned, position));
    }

    /** Where the phone was, sent after a punch that is not a clock-in was answered. Accepted once for each record. */
    @Transactional
    public void location(String token, String credential, ScanRequests.Location request) {
        ScanSignService.Place place = signService.require(token);
        ScanDevice device = deviceService.findLinked(credential, place.company()).orElseThrow(ScanService::notLinked);
        require(request.timeLogId());
        User worker = punchService.lockWorker(device.getUser().getId());
        LocalDateTime oldest = shiftLookup.now().minus(LOCATION_WINDOW);
        ScanEvent recorded = eventRepository
                .findFirstByUserIdAndTimeLogIdAndOutcomeOrderByIdAsc(worker.getId(), request.timeLogId(), ScanEvent.RECORDED)
                .filter(event -> !event.getCreatedAt().isBefore(oldest))
                .orElseThrow(ScanService::recordNotFound);
        TimeLog log = timeLogRepository.findById(request.timeLogId()).orElseThrow(ScanService::recordNotFound);
        // A clock-in already came with its position
        if (recorded.getLatitude() != null || eventRepository.findFirstByUserIdAndTimeLogIdAndOutcomeOrderByIdAsc(worker.getId(), log.getId(), ScanEvent.LOCATION).isPresent()) {
            return;
        }

        // Measured from the sign that was scanned, whatever sign this request names
        WorkLocation scanned = locationRepository.findById(recorded.getWorkLocationId()).orElseThrow(ScanService::recordNotFound);
        ScanEvent.ScanEventBuilder event = evidence(scanned, place.company(), worker, device)
                .outcome(ScanEvent.LOCATION)
                .timeLogId(log.getId());
        if (!Boolean.TRUE.equals(request.denied()) && isValid(request.position())) {
            double distance = distance(scanned, request.position());
            alertService.withdraw(TimeAlert.NO_LOCATION, log);
            locate(event, scanned, request.position());
            if (isOutside(scanned, request.position(), distance)) {
                alertService.raise(TimeAlert.OUTSIDE_AREA, log, shiftDay(log),
                        "Scanned at " + PunchService.describe(log) + " about " + Math.round(distance) + " m from "
                                + scanned.getName() + " (allowed: " + Math.round(scanned.getGeofenceRadiusMeters()) + " m).");
            }
        } else {
            alertService.raise(TimeAlert.NO_LOCATION, log, shiftDay(log),
                    "Scanned at " + PunchService.describe(log) + " without sharing the phone's location.");
        }
        eventRepository.save(event.build());
    }

    // --- Answers ---

    private static ScanPageDto page(ScanSignService.Place place, User worker) {
        return new ScanPageDto(place.workplace().getName(), place.company().getCompanyName(), worker != null,
                worker != null ? TimeAlertService.displayName(worker) : null, place.company().getTimeZone());
    }

    private ScanResultDto result(Step step, ScanResultDto.Status status, TimeLog log, String notice) {
        ScanResultDto result = ScanResultDto.builder()
                .status(status)
                .workerName(TimeAlertService.displayName(step.worker()))
                .workplaceName(step.workplace().getName())
                .timeZone(step.company().getTimeZone())
                .choices(List.of())
                .fixes(List.of())
                .notice(notice)
                .build();
        if (log != null) {
            result.setTimeLogId(log.getId());
            result.setEventType(log.getEventType());
            result.setTimestamp(log.getTimestamp());
            result.setFixes(punchService.availableFixes(log));
            result.setLunchMinutes(lunchMinutes(log));
            result.setShiftMinutes(shiftMinutes(step, log));
        }
        return result;
    }

    private Long lunchMinutes(TimeLog log) {
        if (log.getEventType() != EventType.FINAL_ALMUERZO) {
            return null;
        }
        return shiftLookup.previous(log)
                .filter(previous -> previous.getEventType() == EventType.INICIO_ALMUERZO)
                .map(previous -> Duration.between(previous.getTimestamp(), log.getTimestamp()).toMinutes())
                .orElse(null);
    }

    private Long shiftMinutes(Step step, TimeLog log) {
        if (log.getEventType() != EventType.SALIDA) {
            return null;
        }
        ShiftLookup.Shift shift = shiftLookup.currentState(step.worker()).shift();
        // A clock-out with no clock-in has no shift to count
        if (shift.opening().getEventType() != EventType.INGRESO) {
            return null;
        }
        return WorkedTime.paidMinutes(shift.events(), calculationService.lunchRulesFor(step.company()), CompanyTime.dayOf(step.company()));
    }

    private static String forgottenClockOut(Step step, ShiftLookup.State before) {
        LocalDate day = CompanyTime.dayOf(step.company()).apply(before.shift().opening().getTimestamp());
        return "Your shift of " + day.format(NOTICE_DAY) + " has no clock-out. Ask your administrator to correct it.";
    }

    private LocalDate shiftDay(TimeLog log) {
        TimeLog opening = log.getEventType() == EventType.INGRESO
                ? log
                : shiftLookup.openingFor(log.getUser(), log.getTimestamp(), log.getId()).orElse(log);
        return CompanyTime.dayOf(log.getUser().getCompany()).apply(opening.getTimestamp());
    }

    private ScanEvent.ScanEventBuilder evidence(WorkLocation scanned, Company company, User worker, ScanDevice device) {
        return ScanEvent.builder()
                .userId(worker.getId())
                .companyId(company.getId())
                .deviceId(device.getId())
                .workLocationId(scanned.getId())
                .workLocationName(scanned.getName())
                .createdAt(shiftLookup.now());
    }

    private String write(ScanResultDto result) {
        try {
            return result == null ? null : objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not store the answer.", e);
        }
    }

    private ScanResultDto read(String answer) {
        try {
            return answer == null ? null : objectMapper.readValue(answer, ScanResultDto.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read the answer.", e);
        }
    }

    private static void require(Object value) {
        if (value == null) {
            throw invalidRequest();
        }
    }

    private static ApiException invalidRequest() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request is not valid.");
    }

    private static ApiException notLinked() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "NOT_LINKED", "Sign in to record your time.");
    }

    private static ApiException recordNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "There is no recent record to add a location to.");
    }
}
