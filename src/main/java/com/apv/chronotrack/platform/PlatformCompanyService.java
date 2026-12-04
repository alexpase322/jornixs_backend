package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PlatformNote;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.PlatformAuditRepository;
import com.apv.chronotrack.repository.PlatformNoteRepository;
import com.apv.chronotrack.service.PayrollCalculationService;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/** One company in the panel: everything about it, and what the owner does to it. */
@Service
@RequiredArgsConstructor
public class PlatformCompanyService {

    static final int NOTE_LENGTH = 2_000;
    private static final int TEXT_LENGTH = 255;
    private static final int PAYROLL_RUNS = 10;
    private static final int PAYMENTS = 12;
    /** A longer free access is a mistyped year. */
    private static final int LONGEST_FREE_ACCESS_YEARS = 5;
    private static final String NOBODY = "";

    private final PlatformCompanies companies;
    private final PlatformCompanyQueries queries;
    private final PlatformPaymentQueries paymentQueries;
    private final CompanyRepository companyRepository;
    private final PlatformNoteRepository noteRepository;
    private final PlatformAuditRepository auditRepository;
    private final PlatformAuditService auditService;
    private final PayrollCalculationService payrollCalculationService;
    private final Clock clock;

    public record Header(@JsonUnwrapped PlatformCompanies.Row row, String address, String phoneNumber, String einLast4,
                         String suspendedReason, String stripeCustomerId, String stripeSubscriptionId, String logoUrl) {
    }

    /** @param open like the company's own list: the forgotten open shifts are part of it */
    public record Alerts(long open, List<PlatformCompanies.StaleShiftRow> staleShifts) {
    }

    public record Note(Long id, LocalDateTime at, String adminEmail, String text) {
    }

    public record Detail(Header company, List<PlatformCompanyQueries.Administrator> administrators,
                         List<PlatformCompanyQueries.Workplace> workplaces, List<PlatformCompanyQueries.Run> payrollRuns, Alerts alerts,
                         double hoursThisWeek, List<Note> notes, List<PlatformRows.PaymentRow> payments, List<PlatformRows.AuditRow> audit) {
    }

    public record Edit(String companyName, String address, String phoneNumber, String ein, String reason) {
    }

    public List<PlatformCompanies.Row> list() {
        return companies.all().stream().map(PlatformCompanies.Snapshot::row).toList();
    }

    @Transactional(readOnly = true)
    public Detail detail(Long companyId) {
        PlatformCompanies.Snapshot company = companies.one(companyId).orElseThrow(PlatformCompanyService::notFound);
        PlatformCompanyQueries.Base base = company.base();
        PlatformCompanyQueries.Details more = queries.details(companyId).orElseThrow(PlatformCompanyService::notFound);
        Header header = new Header(company.row(), more.address(), more.phoneNumber(), more.einLast4(), more.suspendedReason(),
                base.stripeCustomerId(), base.stripeSubscriptionId(), more.logoUrl());
        List<PlatformCompanyQueries.Administrator> administrators = queries.administrators(companyId);
        return new Detail(header,
                administrators.stream().map(admin -> new PlatformCompanyQueries.Administrator(admin.id(), admin.fullName(), admin.email(),
                        admin.active(), PlatformTime.fromServer(admin.createdAt()), admin.lastLoginAt())).toList(),
                queries.workplacesOf(companyId),
                queries.payrollRuns(companyId, PageRequest.of(0, PAYROLL_RUNS)),
                new Alerts(company.row().openAlerts(), companies.describe(company.staleShifts())),
                hoursThisWeek(base),
                noteRepository.findByCompanyIdOrderByIdDesc(companyId).stream()
                        .map(note -> new Note(note.getId(), note.getAt(), note.getAdminEmail(), note.getText())).toList(),
                payments(base, administrators),
                auditRepository.findTop20ByCompanyIdOrderByAtDescIdDesc(companyId).stream().map(PlatformRows.AuditRow::of).toList());
    }

    /** As payroll counts them. A shift that is still open counts when it is closed. */
    private double hoursThisWeek(PlatformCompanyQueries.Base base) {
        Map<Long, List<TimeLog>> byWorker = queries.punchesOfWeek(base.id(), companies.mondayOf(base)).stream()
                .collect(Collectors.groupingBy(PlatformCompanyQueries.Punch::userId,
                        Collectors.mapping(PlatformCompanyService::timeLog, Collectors.toList())));
        Company zone = PlatformCompanies.zoneOf(base);
        List<WorkedTime.Rule> rules = payrollCalculationService.lunchRulesFor(companyRepository.getReferenceById(base.id()));
        return WorkedTime.toHours(byWorker.values().stream()
                .mapToLong(logs -> WorkedTime.paidMinutes(logs, rules, CompanyTime.dayOf(zone))).sum());
    }

    /** For the calculation only: never saved. */
    private static TimeLog timeLog(PlatformCompanyQueries.Punch punch) {
        TimeLog log = new TimeLog();
        log.setId(punch.id());
        log.setEventType(punch.type());
        log.setTimestamp(punch.at());
        log.setSource(punch.source());
        return log;
    }

    private List<PlatformRows.PaymentRow> payments(PlatformCompanyQueries.Base base, List<PlatformCompanyQueries.Administrator> administrators) {
        List<String> emails = new ArrayList<>(administrators.stream().map(admin -> PlatformAdmins.normalize(admin.email())).toList());
        emails.add(NOBODY); // the list of a query cannot be empty
        Optional<PlatformPayers.Payer> payer = Optional.of(new PlatformPayers.Payer(base.id(), base.name()));
        return paymentQueries.ofCompany(Objects.requireNonNullElse(base.stripeCustomerId(), NOBODY), emails, PageRequest.of(0, PAYMENTS)).stream()
                .map(payment -> PlatformRows.PaymentRow.of(payment, payer)).toList();
    }

    // --- Actions ---

    @Transactional
    public void edit(PlatformPrincipal owner, Long companyId, Edit edit) {
        String why = PlatformReason.require(edit.reason());
        Company company = locked(companyId);
        List<String> changes = new ArrayList<>();
        String name = text(edit.companyName(), "name");
        if (name.isEmpty()) {
            throw PlatformPage.invalid("Write the name of the company.");
        }
        change(changes, "Name", company.getCompanyName(), name, () -> company.setCompanyName(name));
        String address = text(edit.address(), "address");
        change(changes, "Address", company.getAddress(), address, () -> company.setAddress(address));
        String phoneNumber = text(edit.phoneNumber(), "phone number");
        change(changes, "Phone", company.getPhoneNumber(), phoneNumber, () -> company.setPhoneNumber(phoneNumber));
        if (edit.ein() != null) {
            changeEin(changes, company, edit.ein());
        }
        if (changes.isEmpty()) {
            return;
        }
        try {
            companyRepository.saveAndFlush(company);
        } catch (DataIntegrityViolationException e) {
            throw einInUse(); // somebody else saved it at the same time
        }
        auditService.record(owner.email(), PlatformAuditService.COMPANY_EDITED, company, null, why, String.join("\n", changes));
    }

    /** Only the end of each EIN is recorded. */
    private void changeEin(List<String> changes, Company company, String typed) {
        String digits = typed.replaceAll("[\\s-]", "");
        if (!digits.matches("[0-9]{9}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EIN", "An EIN has 9 digits, like 12-3456789.");
        }
        if (queries.countOtherWithEin(digits, company.getId()) > 0) {
            throw einInUse();
        }
        String current = company.getEin();
        if (current != null && current.replaceAll("[\\s-]", "").equals(digits)) {
            return;
        }
        company.setEin(digits.substring(0, 2) + "-" + digits.substring(2));
        changes.add("EIN: " + lastDigits(current) + " -> " + lastDigits(digits));
    }

    private static String lastDigits(String ein) {
        return ein == null ? "(empty)" : "ending in " + ein.substring(Math.max(0, ein.length() - 4));
    }

    /** Spaces around it, and empty instead of missing, are not a change. */
    private static void change(List<String> changes, String what, String stored, String after, Runnable set) {
        String before = stored == null ? "" : stored.trim();
        if (!before.equals(after)) {
            changes.add(what + ": " + shown(before) + " -> " + shown(after));
            set.run();
        }
    }

    private static String shown(String text) {
        return text.isEmpty() ? "(empty)" : text;
    }

    @Transactional
    public void suspend(PlatformPrincipal owner, Long companyId, String reason) {
        String why = PlatformReason.require(reason);
        Company company = locked(companyId);
        if (company.getSuspendedAt() != null) {
            throw noChange("This company is already suspended.");
        }
        company.setSuspendedAt(PlatformTime.now(clock));
        company.setSuspendedReason(why);
        companyRepository.save(company);
        auditService.record(owner.email(), PlatformAuditService.COMPANY_SUSPENDED, company, null, why, null);
    }

    @Transactional
    public void reactivate(PlatformPrincipal owner, Long companyId, String reason) {
        String why = PlatformReason.require(reason);
        Company company = locked(companyId);
        if (company.getSuspendedAt() == null) {
            throw noChange("This company is not suspended.");
        }
        String before = "Suspended since " + company.getSuspendedAt().toLocalDate() + " (UTC): " + company.getSuspendedReason();
        company.setSuspendedAt(null);
        company.setSuspendedReason(null);
        companyRepository.save(company);
        auditService.record(owner.email(), PlatformAuditService.COMPANY_REACTIVATED, company, null, why, before);
    }

    /** @param until the last day, on the company's calendar; null ends it */
    @Transactional
    public void setFreeAccess(PlatformPrincipal owner, Long companyId, LocalDate until, String reason) {
        String why = PlatformReason.require(reason);
        Company company = locked(companyId);
        LocalDate before = company.getFreeAccessUntil();
        if (Objects.equals(before, until)) {
            throw noChange(until == null ? "This company has no free access." : "This company already has free access until that day.");
        }
        LocalDate today = CompanyTime.today(company, clock);
        if (until != null) {
            requireFreeAccessDay(until, today);
        }
        company.setFreeAccessUntil(until);
        companyRepository.save(company);
        auditService.record(owner.email(), until == null ? PlatformAuditService.FREE_ACCESS_ENDED : PlatformAuditService.FREE_ACCESS_SET,
                company, null, why, (before == null ? "None" : "Until " + before) + " -> " + (until == null ? "none" : "until " + until));
    }

    static void requireFreeAccessDay(LocalDate until, LocalDate today) {
        if (until == null || until.isBefore(today) || until.isAfter(today.plusYears(LONGEST_FREE_ACCESS_YEARS))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DATE",
                    "Choose a day from today to " + LONGEST_FREE_ACCESS_YEARS + " years from now.");
        }
    }

    @Transactional
    public void addNote(PlatformPrincipal owner, Long companyId, String text) {
        String typed = text == null ? "" : text.trim();
        if (typed.isEmpty() || typed.length() > NOTE_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TEXT", "Write the note, in up to " + NOTE_LENGTH + " characters.");
        }
        Company company = companyRepository.findById(companyId).orElseThrow(PlatformCompanyService::notFound);
        PlatformNote note = new PlatformNote();
        note.setCompanyId(companyId);
        note.setAt(PlatformTime.now(clock));
        note.setAdminEmail(owner.email());
        note.setText(typed);
        noteRepository.save(note);
        auditService.record(owner.email(), PlatformAuditService.NOTE_ADDED, company, "Note #" + note.getId(), null, null);
    }

    /** The text is gone for good: the audit only keeps whose note it was. */
    @Transactional
    public void deleteNote(PlatformPrincipal owner, Long noteId) {
        PlatformNote note = noteRepository.findById(noteId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Note not found."));
        Company company = companyRepository.findById(note.getCompanyId()).orElse(null);
        noteRepository.delete(note);
        auditService.record(owner.email(), PlatformAuditService.NOTE_DELETED, company, "Note #" + noteId, null,
                "Written by " + note.getAdminEmail() + " on " + note.getAt().toLocalDate());
    }

    /** Locked until the end: nobody else changes the company meanwhile. */
    private Company locked(Long companyId) {
        return companyRepository.findByIdForUpdate(companyId).orElseThrow(PlatformCompanyService::notFound);
    }

    private static String text(String typed, String what) {
        String text = typed == null ? "" : typed.trim();
        if (text.length() > TEXT_LENGTH) {
            throw PlatformPage.invalid("The " + what + " is too long.");
        }
        return text;
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Company not found.");
    }

    private static ApiException einInUse() {
        return new ApiException(HttpStatus.CONFLICT, "EIN_IN_USE", "Another company already has this EIN.");
    }

    static ApiException noChange(String message) {
        return new ApiException(HttpStatus.CONFLICT, "NO_CHANGE", message);
    }
}
