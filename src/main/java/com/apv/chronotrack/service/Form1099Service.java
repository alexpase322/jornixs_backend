package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.Nec1099Dto;
import com.apv.chronotrack.DTO.Nec1099ReportDto;
import com.apv.chronotrack.DTO.W9Data;
import com.apv.chronotrack.DTO.WeeklyPaySummaryDto;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.models.AdjustmentType;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayAdjustment;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.payroll.IrsPdfForm;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.PayAdjustmentRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.WorkWeekRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Form 1099-NEC, the year-end statement for 1099 contractors.
 *
 * <p>Jornixs does not record payments to contractors, only their timesheets, so the amount it
 * proposes for box 1a is the gross pay of approved timesheets. The form reports what was paid
 * during the calendar year, which the administrator confirms or corrects before printing.
 */
@Service
@RequiredArgsConstructor
public class Form1099Service {

    /** File name of the bundled IRS form, without year and extension. */
    public static final String FORM = "f1099nec";

    /** First year reported on the December 2026 revision, the oldest one bundled. */
    private static final int FIRST_FORM_YEAR = 2026;

    private static final BigDecimal THRESHOLD_THROUGH_2025 = new BigDecimal("600");
    // P.L. 119-21: $2,000 for tax years beginning after 2025, adjusted for inflation from 2027 on
    private static final BigDecimal THRESHOLD_FROM_2026 = new BigDecimal("2000");
    private static final int LAST_CONFIRMED_THRESHOLD_YEAR = 2026;
    private static final BigDecimal HALF = new BigDecimal("0.5");

    private final UserRepository userRepository;
    private final WorkWeekRepository workWeekRepository;
    private final TimeLogRepository timeLogRepository;
    private final PayrollCalculationService hoursService;
    private final ObjectMapper objectMapper;
    private final PayAdjustmentRepository adjustmentRepository;

    /** A contractor with the W-9 details the form needs and the figures calculated for the year. */
    public record Recipient(User user, W9Data w9, Nec1099Dto figures) {
    }

    public static BigDecimal threshold(int year) {
        return year >= 2026 ? THRESHOLD_FROM_2026 : THRESHOLD_THROUGH_2025;
    }

    /** The year of the bundled form to print a given tax year on, or null when there is none. */
    public static Integer formYear(int year) {
        if (year < FIRST_FORM_YEAR) {
            return null;
        }
        int candidate = IrsPdfForm.closestAvailableYear(FORM, year);
        return candidate <= year && IrsPdfForm.isAvailable(FORM, candidate) ? candidate : null;
    }

    @Transactional(readOnly = true)
    public Nec1099ReportDto report(User admin, int year) {
        List<Recipient> recipients = recipients(admin, year);
        BigDecimal threshold = threshold(year);
        String thresholdText = "$" + new DecimalFormat("#,##0").format(threshold);

        List<String> notes = new ArrayList<>();
        notes.add("The amounts come from approved timesheets of work weeks ending in " + year
                + ", at each contractor's current hourly rate, plus the other income entered in Payroll Reports. Form 1099-NEC reports what you actually paid during "
                + year + ": compare each amount with your payment records and correct it before printing.");
        notes.add("A Form 1099-NEC is required for each contractor you paid " + thresholdText + " or more in " + year + ".");
        if (year > LAST_CONFIRMED_THRESHOLD_YEAR) {
            notes.add("The reporting threshold may be adjusted for inflation after 2026. Jornixs has not loaded the "
                    + year + " figure yet, so " + thresholdText + " is used; check the IRS instructions for " + year + ".");
        }
        notes.add("Give Copy B to each contractor and file with the IRS by January 31.");
        notes.add("Copy A for the IRS cannot be printed from a PDF. File it free online in the IRS IRIS portal (irs.gov/iris) "
                + "by typing in the amounts shown here, or order the official red forms from the IRS.");
        if (formYear(year) == null) {
            notes.add("The official Form 1099-NEC for " + year + " is not included in Jornixs. Use the figures above on the IRS form.");
        }

        return Nec1099ReportDto.builder()
                .year(year)
                .threshold(threshold)
                .officialFormAvailable(formYear(year) != null)
                .contractors(recipients.stream().map(Recipient::figures).toList())
                .notes(notes)
                .build();
    }

    /** Every 1099 contractor of the administrator's company with their figures for the year, by name. */
    @Transactional(readOnly = true)
    public List<Recipient> recipients(User admin, int year) {
        Company company = userRepository.findById(admin.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found."))
                .getCompany();

        LocalDate firstDay = LocalDate.of(year, 1, 1);
        LocalDate lastDay = LocalDate.of(year, 12, 31);
        List<WorkWeek> weeks = workWeekRepository.findByCompanyAndEndDateBetweenOrderByStartDateAsc(company, firstDay, lastDay);
        Map<Long, List<TimeLog>> logsByWorker = weeks.isEmpty()
                ? Map.of()
                : timeLogRepository.findByCompanyAndTimestampBetween(company,
                                weeks.get(0).getStartDate().atStartOfDay(), lastDay.atTime(LocalTime.MAX)).stream()
                        .collect(Collectors.groupingBy(log -> log.getUser().getId()));
        List<WorkedTime.Rule> lunchRules = hoursService.lunchRulesFor(company);
        BigDecimal threshold = threshold(year);
        // Other income (tips, bonus) is compensation too. Deductions do not lower what is reported.
        Map<Long, BigDecimal> otherIncomeByWorker = adjustmentRepository.findByCompanyAndDateBetween(company, firstDay, lastDay).stream()
                .filter(adjustment -> adjustment.getType() == AdjustmentType.EARNING)
                .collect(Collectors.groupingBy(adjustment -> adjustment.getUser().getId(),
                        Collectors.reducing(BigDecimal.ZERO, PayAdjustment::getAmount, BigDecimal::add)));

        List<Recipient> recipients = new ArrayList<>();
        for (User worker : userRepository.findByCompany(company)) {
            if (worker.getRole().getRoleName() != RoleName.ROLE_TRABAJADOR
                    || worker.getEffectiveWorkerType() != WorkerType.CONTRACTOR_1099) {
                continue;
            }
            W9Data w9 = readW9(worker);
            Nec1099Dto figures = figuresFor(worker, w9, weeks, logsByWorker.getOrDefault(worker.getId(), List.of()),
                    lunchRules, threshold, year, otherIncomeByWorker.getOrDefault(worker.getId(), BigDecimal.ZERO));
            // A contractor who left and has nothing for the year is not listed
            boolean hasAmounts = figures.getProposedCompensation().signum() > 0 || figures.getUnapprovedCompensation().signum() > 0;
            if (worker.isAccountActive() || hasAmounts) {
                recipients.add(new Recipient(worker, w9, figures));
            }
        }
        recipients.sort(Comparator.comparing(recipient -> recipient.figures().getRecipientName(), String.CASE_INSENSITIVE_ORDER));
        return recipients;
    }

    private Nec1099Dto figuresFor(User worker, W9Data w9, List<WorkWeek> weeks, List<TimeLog> workerLogs,
                                  List<WorkedTime.Rule> lunchRules, BigDecimal threshold, int year, BigDecimal otherIncome) {
        BigDecimal approved = BigDecimal.ZERO;
        BigDecimal unapproved = BigDecimal.ZERO;
        BigDecimal overtimePremium = BigDecimal.ZERO;
        int approvedWeeks = 0;
        int unapprovedWeeks = 0;
        List<String> notes = new ArrayList<>();

        if (worker.getHourlyRate() == null) {
            notes.add("No hourly rate on file, so nothing could be calculated from the timesheets.");
        } else {
            Map<Long, List<TimeLog>> logsByWeek = workerLogs.stream()
                    .collect(Collectors.groupingBy(log -> log.getWorkWeek().getId()));
            for (WorkWeek week : weeks) {
                List<TimeLog> logs = logsByWeek.get(week.getId());
                if (logs == null || logs.isEmpty()) {
                    continue;
                }
                WeeklyPaySummaryDto weekly = hoursService.calculateWeeklyPay(worker, week, logs, lunchRules);
                if (weekly.getTotalHours() <= 0) {
                    continue;
                }
                if (weekly.getStatus() == TimesheetStatus.APPROVED) {
                    approved = approved.add(weekly.getTotalPay());
                    overtimePremium = overtimePremium.add(
                            worker.getHourlyRate().multiply(HALF).multiply(BigDecimal.valueOf(weekly.getOvertimeHours())));
                    approvedWeeks++;
                } else {
                    unapproved = unapproved.add(weekly.getTotalPay());
                    unapprovedWeeks++;
                }
            }
        }
        approved = approved.setScale(2, RoundingMode.HALF_UP);
        unapproved = unapproved.setScale(2, RoundingMode.HALF_UP);

        String tin = tinOf(w9);
        String classification = w9 != null ? w9.taxClassification() : null;
        boolean hasAddress = w9 != null && hasText(w9.streetAddress()) && hasText(w9.cityStateZip());
        otherIncome = otherIncome.setScale(2, RoundingMode.HALF_UP);
        BigDecimal proposed = approved.add(otherIncome);
        boolean reportable = proposed.compareTo(threshold) >= 0;

        if (tin == null) {
            notes.add("No taxpayer identification number on file. The contractor must complete the W-9 in their profile before the form is printed.");
        }
        if (!hasAddress) {
            notes.add("No address on file.");
        }
        if (unapprovedWeeks > 0) {
            notes.add(unapprovedWeeks + " week(s) with hours are not approved ($" + new DecimalFormat("#,##0.00").format(unapproved)
                    + ") and are not included.");
        }
        if (classification != null && classification.toLowerCase().contains("corporation")) {
            notes.add("The W-9 says \"" + classification + "\". Payments to corporations are generally not reported on Form 1099-NEC.");
        }
        if (!reportable && proposed.signum() > 0) {
            notes.add("Below the $" + new DecimalFormat("#,##0").format(threshold) + " reporting threshold for " + year
                    + ": a Form 1099-NEC is not required unless you paid more than the timesheets show.");
        }

        return Nec1099Dto.builder()
                .workerId(worker.getId())
                .recipientName(recipientName(worker, w9))
                .active(worker.isAccountActive())
                .tinLast4(tin != null && tin.length() >= 4 ? tin.substring(tin.length() - 4) : null)
                .tinType(tin == null ? null : usesEin(w9) ? "EIN" : "SSN")
                .taxClassification(classification)
                .hasAddress(hasAddress)
                .timesheetCompensation(approved)
                .otherIncome(otherIncome)
                .proposedCompensation(proposed)
                .overtimePremium(overtimePremium.setScale(2, RoundingMode.HALF_UP))
                .approvedWeeks(approvedWeeks)
                .unapprovedWeeks(unapprovedWeeks)
                .unapprovedCompensation(unapproved)
                .reportable(reportable)
                .notes(notes)
                .build();
    }

    private W9Data readW9(User worker) {
        String json = worker.getW9Data();
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, W9Data.class);
        } catch (Exception e) {
            return null;
        }
    }

    /** A contractor who gave an EIN is reported under it; otherwise under the SSN. */
    public static boolean usesEin(W9Data w9) {
        return w9 != null && hasText(w9.ein());
    }

    /** The TIN as entered on the W-9, or null when there is none. */
    public static String tinOf(W9Data w9) {
        if (w9 == null) {
            return null;
        }
        if (hasText(w9.ein())) {
            return w9.ein().trim();
        }
        return hasText(w9.ssn()) ? w9.ssn().trim() : null;
    }

    /** The name that goes with the TIN: the business name with an EIN, the person's name otherwise. */
    public static String recipientName(User worker, W9Data w9) {
        if (usesEin(w9) && hasText(w9.businessName())) {
            return w9.businessName().trim();
        }
        return hasText(worker.getFullName()) ? worker.getFullName().trim() : worker.getEmail();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
