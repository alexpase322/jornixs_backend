package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.PayStubDto;
import com.apv.chronotrack.DTO.PayrollRunDto;
import com.apv.chronotrack.DTO.PayrollRunRequest;
import com.apv.chronotrack.DTO.PayrollSettingsDto;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.DTO.WeeklyPaySummaryDto;
import com.apv.chronotrack.exception.BusinessRuleException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.exception.UnauthorizedException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayFrequency;
import com.apv.chronotrack.models.PayStub;
import com.apv.chronotrack.models.PayrollRun;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.payroll.PayrollTaxCalculator;
import com.apv.chronotrack.payroll.TaxTables;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.PayStubRepository;
import com.apv.chronotrack.repository.PayrollRunRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.repository.WorkWeekRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.function.Function;

/**
 * W-2 payroll: turns the approved hours of a pay period into pay stubs with every
 * federal tax calculated. Jornixs calculates and records; it does not move money or
 * file returns.
 */
@Service
@RequiredArgsConstructor
public class PayrollService {

    private static final DateTimeFormatter US_DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");
    private static final BigDecimal OVERTIME_PREMIUM_MULTIPLIER = new BigDecimal("0.5");

    private final UserRepository userRepository;
    private final CompanyRepository companyRepository;
    private final WorkWeekRepository workWeekRepository;
    private final TimeLogRepository timeLogRepository;
    private final PayrollRunRepository runRepository;
    private final PayStubRepository stubRepository;
    private final PayrollCalculationService hoursService;
    private final W4Service w4Service;
    private final AuditService auditService;
    private final UserWorkAssignmentRepository assignmentRepository;
    private final WorkLocationRepository workLocationRepository;
    private final TimeAlertService alertService;

    // ------------------------------------------------------------------ settings

    @Transactional(readOnly = true)
    public PayrollSettingsDto getSettings(User admin) {
        return toSettingsDto(companyOf(admin));
    }

    @Transactional
    public PayrollSettingsDto updateSettings(User admin, PayrollSettingsDto request) {
        Company company = companyOf(admin);
        company.setPayFrequency(request.getPayFrequency());
        company.setStateCode(blankToNull(request.getStateCode()) != null ? request.getStateCode().trim().toUpperCase() : null);
        company.setStateEmployerId(blankToNull(request.getStateEmployerId()));
        company.setSutaRate(request.getSutaRate());
        company.setSutaWageBase(request.getSutaWageBase());
        companyRepository.save(company);
        return toSettingsDto(company);
    }

    private PayrollSettingsDto toSettingsDto(Company company) {
        return PayrollSettingsDto.builder()
                .payFrequency(company.getEffectivePayFrequency())
                .stateCode(company.getStateCode())
                .stateEmployerId(company.getStateEmployerId())
                .sutaRate(company.getSutaRate())
                .sutaWageBase(company.getSutaWageBase())
                .taxTablesYear(TaxTables.latestYear())
                .build();
    }

    // ------------------------------------------------------------------ runs

    /** Calculates a payroll without saving anything. */
    @Transactional(readOnly = true)
    public PayrollRunDto preview(User admin, PayrollRunRequest request) {
        Company company = companyOf(admin);
        Calculation calc = calculate(company, request);
        PayrollRunDto dto = toDto(null, request.getPeriodStart(), request.getPeriodEnd(), request.getPayDate(),
                company.getEffectivePayFrequency(), calc.stubs, calc.warnings, false, true);
        WorkLocations.Ref workplace = workplaceFilter(company, request.getWorkLocationId());
        if (workplace != null) {
            dto.setWorkLocationId(request.getWorkLocationId());
            dto.setWorkLocationName(workplace.name());
        }
        return dto;
    }

    /** Calculates the payroll again and saves it. From here on the pay stubs do not change. */
    @Transactional
    public PayrollRunDto finalizeRun(User admin, PayrollRunRequest request) {
        User freshAdmin = fresh(admin);
        Company company = freshAdmin.getCompany();
        Calculation calc = calculate(company, request);
        if (calc.stubs.isEmpty()) {
            throw new BusinessRuleException(request.getWorkLocationId() != null
                    ? "There is nothing to pay in this period for this workplace: no W-2 employee has hours or other earnings there."
                    : "There is nothing to pay in this period: no W-2 employee has hours or other earnings.");
        }

        PayrollRun run = new PayrollRun();
        run.setCompany(company);
        WorkLocations.Ref workplace = workplaceFilter(company, request.getWorkLocationId());
        if (workplace != null) {
            run.setWorkLocationId(request.getWorkLocationId());
            run.setWorkLocationName(workplace.name());
        }
        run.setPeriodStart(request.getPeriodStart());
        run.setPeriodEnd(request.getPeriodEnd());
        run.setPayDate(request.getPayDate());
        run.setPayFrequency(company.getEffectivePayFrequency());
        run.setCreatedBy(freshAdmin.getFullName());
        for (PayStub stub : calc.stubs) {
            stub.setRun(run);
            run.getStubs().add(stub);
        }
        PayrollRun saved = runRepository.save(run);

        auditService.logAction(freshAdmin, company, "PAYROLL_FINALIZED", PayrollRun.class.getSimpleName(), saved.getId(),
                "W-2 payroll finalized for " + request.getPeriodStart() + " to " + request.getPeriodEnd()
                        + " (" + calc.stubs.size() + " employees).");
        return toDto(saved, true, true);
    }

    @Transactional(readOnly = true)
    public List<PayrollRunDto> listRuns(User admin) {
        Company company = companyOf(admin);
        List<PayrollRun> runs = runRepository.findByCompanyOrderByPayDateDescIdDesc(company);
        List<PayrollRunDto> result = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            result.add(toDto(runs.get(i), i == 0, false));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public PayrollRunDto getRun(User admin, Long runId) {
        PayrollRun run = runOf(admin, runId);
        return toDto(run, isLatest(run), true);
    }

    @Transactional
    public void deleteRun(User admin, Long runId) {
        PayrollRun run = runOf(admin, runId);
        if (!isLatest(run)) {
            throw new BusinessRuleException("Only the most recent payroll can be deleted, because later payrolls depend on its year-to-date totals.");
        }
        runRepository.delete(run);
        auditService.logAction(admin, run.getCompany(), "PAYROLL_DELETED", PayrollRun.class.getSimpleName(), runId,
                "W-2 payroll deleted: " + run.getPeriodStart() + " to " + run.getPeriodEnd() + ".");
    }

    // ------------------------------------------------------------------ access for other services

    /** A saved run of the administrator's own company. */
    @Transactional(readOnly = true)
    public PayrollRun runOf(User admin, Long runId) {
        PayrollRun run = runRepository.findById(runId)
                .orElseThrow(() -> new ResourceNotFoundException("Payroll not found."));
        if (!run.getCompany().getId().equals(companyOf(admin).getId())) {
            throw new UnauthorizedException("Access denied: this payroll belongs to another company.");
        }
        return run;
    }

    /** A pay stub the caller may see: any stub of the company for an administrator, only their own for a worker. */
    @Transactional(readOnly = true)
    public PayStub stubFor(User caller, Long stubId) {
        PayStub stub = stubRepository.findById(stubId)
                .orElseThrow(() -> new ResourceNotFoundException("Pay stub not found."));
        User freshCaller = fresh(caller);
        boolean isAdmin = freshCaller.getRole().getRoleName() == RoleName.ROLE_ADMINISTRADOR;
        boolean sameCompany = stub.getRun().getCompany().getId().equals(freshCaller.getCompany().getId());
        boolean ownStub = stub.getUser().getId().equals(freshCaller.getId());
        if (!(isAdmin && sameCompany) && !ownStub) {
            throw new UnauthorizedException("Access denied: this pay stub is not yours.");
        }
        return stub;
    }

    @Transactional(readOnly = true)
    public List<PayStubDto> listOwnStubs(User worker) {
        return stubRepository.findByUserOrderByPayDateDescIdDesc(fresh(worker)).stream()
                .map(stub -> toStubDto(stub, stub.getRun().getId(), stub.getRun().getPeriodStart(), stub.getRun().getPeriodEnd()))
                .toList();
    }

    // ------------------------------------------------------------------ calculation

    private record Calculation(List<PayStub> stubs, List<String> warnings) {
    }

    private Calculation calculate(Company company, PayrollRunRequest request) {
        LocalDate start = request.getPeriodStart();
        LocalDate end = request.getPeriodEnd();
        LocalDate payDate = request.getPayDate();
        if (end.isBefore(start)) {
            throw new BusinessRuleException("The period end date cannot be before the start date.");
        }
        // Runs may share a period (one per workplace, for example) as long as nobody is paid twice
        Set<Long> alreadyPaid = new HashSet<>(stubRepository.findPaidWorkerIds(company, start, end));
        List<String> skippedAlreadyPaid = new ArrayList<>();
        workplaceFilter(company, request.getWorkLocationId());
        List<WorkedTime.Rule> lunchRules = hoursService.lunchRulesFor(company);
        Map<Long, List<UserWorkLocationAssignment>> assignmentsByWorker = assignmentRepository.findByCompanyWithLocation(company).stream()
                .collect(Collectors.groupingBy(assignment -> assignment.getUser().getId()));
        Optional<PayrollRun> latest = runRepository.findTopByCompanyOrderByPayDateDescIdDesc(company);
        if (latest.isPresent() && payDate.isBefore(latest.get().getPayDate())) {
            throw new BusinessRuleException("The pay date cannot be earlier than the pay date of the last payroll ("
                    + latest.get().getPayDate().format(US_DATE) + ").");
        }

        List<String> warnings = new ArrayList<>();
        int taxYear = payDate.getYear();
        TaxTables.Year tables = TaxTables.forYear(taxYear);
        if (!TaxTables.hasYear(taxYear)) {
            warnings.add("Federal tax tables for " + taxYear + " are not loaded yet. The " + tables.year()
                    + " tables were used; ask Jornixs support to add the new year before paying.");
        }
        boolean sutaConfigured = company.getSutaRate() != null && company.getSutaRate().signum() > 0;
        if (!sutaConfigured) {
            warnings.add("The state unemployment (SUTA) rate is not set in Payroll Settings, so SUTA was calculated as $0.00.");
        }

        Map<Long, PayrollRunRequest.Adjustment> adjustments = new HashMap<>();
        if (request.getAdjustments() != null) {
            for (PayrollRunRequest.Adjustment adjustment : request.getAdjustments()) {
                adjustments.put(adjustment.getWorkerId(), adjustment);
            }
        }

        List<User> employees = userRepository.findByCompany(company).stream()
                .filter(u -> u.getRole().getRoleName() == RoleName.ROLE_TRABAJADOR)
                .filter(User::isW2Employee)
                .sorted(Comparator.comparing(u -> u.getFullName() != null ? u.getFullName() : u.getEmail(), String.CASE_INSENSITIVE_ORDER))
                .toList();
        if (employees.isEmpty()) {
            warnings.add("This company has no W-2 employees yet. Invite one, or change a worker's type to W-2.");
        }
        for (Long workerId : adjustments.keySet()) {
            if (employees.stream().noneMatch(e -> e.getId().equals(workerId))) {
                throw new BusinessRuleException("Adjustments can only be entered for W-2 employees of this company.");
            }
        }

        // Whole work weeks (Monday to Sunday) that end inside the pay period.
        List<WorkWeek> weeks = workWeekRepository.findByCompanyAndEndDateBetweenOrderByStartDateAsc(company, start, end);
        Map<Long, Integer> missingTime = weeks.isEmpty() ? Map.of()
                : alertService.missingTimeByWorker(company, weeks.get(0).getStartDate(), weeks.get(weeks.size() - 1).getEndDate());

        int periodsPerYear = company.getEffectivePayFrequency().getPeriodsPerYear();
        int unapprovedTimesheets = 0;
        List<PayStub> stubs = new ArrayList<>();

        for (User employee : employees) {
            if (employee.getHourlyRate() == null) {
                warnings.add(displayName(employee) + " has no hourly rate and was skipped.");
                continue;
            }
            BigDecimal regularHours = BigDecimal.ZERO;
            BigDecimal overtimeHours = BigDecimal.ZERO;
            BigDecimal regularPay = BigDecimal.ZERO;
            BigDecimal overtimePay = BigDecimal.ZERO;
            List<TimeLog> periodLogs = new ArrayList<>();

            for (WorkWeek week : weeks) {
                List<TimeLog> logs = timeLogRepository.findByUserAndWorkWeekOrderByTimestampAsc(employee, week);
                if (logs.isEmpty()) {
                    continue;
                }
                periodLogs.addAll(logs);
                WeeklyPaySummaryDto weekly = hoursService.calculateWeeklyPay(employee, week, logs, lunchRules);
                if (weekly.getTotalHours() <= 0) {
                    continue;
                }
                regularHours = regularHours.add(BigDecimal.valueOf(weekly.getRegularHours()));
                overtimeHours = overtimeHours.add(BigDecimal.valueOf(weekly.getOvertimeHours()));
                regularPay = regularPay.add(weekly.getRegularPay());
                overtimePay = overtimePay.add(weekly.getOvertimePay());
                if (weekly.getStatus() != TimesheetStatus.APPROVED) {
                    unapprovedTimesheets++;
                }
            }

            int missing = missingTime.getOrDefault(employee.getId(), 0);
            if (missing > 0) {
                warnings.add(displayName(employee) + " has " + missing + " missing punch alert(s) in this period that nobody has resolved. Check their hours before paying.");
            }

            PayrollRunRequest.Adjustment adjustment = adjustments.get(employee.getId());
            BigDecimal otherEarnings = adjustment != null ? cents(nz(adjustment.getOtherEarnings())) : BigDecimal.ZERO.setScale(2);
            BigDecimal otherDeductions = adjustment != null ? cents(nz(adjustment.getOtherDeductions())) : BigDecimal.ZERO.setScale(2);

            regularPay = cents(regularPay);
            overtimePay = cents(overtimePay);
            BigDecimal gross = regularPay.add(overtimePay).add(otherEarnings);
            if (gross.signum() <= 0) {
                continue;
            }

            // The pay stub belongs to the workplace where the employee put in the most time this period
            WorkLocations.Ref workplace = workplaceOf(periodLogs, assignmentsByWorker.getOrDefault(employee.getId(), List.of()));
            if (!workplace.matches(request.getWorkLocationId())) {
                continue;
            }
            if (alreadyPaid.contains(employee.getId())) {
                skippedAlreadyPaid.add(displayName(employee));
                continue;
            }

            W4Data w4 = w4Service.read(employee);
            if (w4 == null) {
                warnings.add(displayName(employee) + " has no Form W-4 on file. Federal income tax was withheld as Single with no adjustments, as the IRS requires.");
            }

            List<PayStub> yearToDate = employee.getId() != null
                    ? stubRepository.findByUserAndTaxYear(employee, taxYear)
                    : List.of();
            PayrollTaxCalculator.Result tax = PayrollTaxCalculator.compute(new PayrollTaxCalculator.Input(
                    gross, periodsPerYear, w4,
                    sum(yearToDate, PayStub::getSocialSecurityWages),
                    sum(yearToDate, PayStub::getMedicareWages),
                    sum(yearToDate, PayStub::getFutaWages),
                    sum(yearToDate, PayStub::getSutaWages),
                    company.getSutaRate(), company.getSutaWageBase()), tables);

            BigDecimal net = gross.subtract(tax.totalEmployeeTaxes()).subtract(otherDeductions);
            if (net.signum() < 0) {
                throw new BusinessRuleException("The other deductions entered for " + displayName(employee)
                        + " are larger than the net pay ($" + gross.subtract(tax.totalEmployeeTaxes()) + ").");
            }

            PayStub stub = new PayStub();
            stub.setUser(employee);
            stub.setPayDate(payDate);
            stub.setTaxYear(taxYear);
            stub.setEmployeeName(displayName(employee));
            stub.setHourlyRate(employee.getHourlyRate());
            stub.setHasW4(w4 != null);
            stub.setRegularHours(regularHours.setScale(2, RoundingMode.HALF_UP));
            stub.setOvertimeHours(overtimeHours.setScale(2, RoundingMode.HALF_UP));
            stub.setRegularPay(regularPay);
            stub.setOvertimePay(overtimePay);
            stub.setOvertimePremium(cents(employee.getHourlyRate().multiply(OVERTIME_PREMIUM_MULTIPLIER).multiply(overtimeHours)));
            stub.setOtherEarnings(otherEarnings);
            stub.setOtherEarningsDescription(adjustment != null ? blankToNull(adjustment.getOtherEarningsDescription()) : null);
            stub.setGrossPay(gross);
            stub.setSocialSecurityWages(tax.socialSecurityWages());
            stub.setMedicareWages(tax.medicareWages());
            stub.setAdditionalMedicareWages(tax.additionalMedicareWages());
            stub.setFutaWages(tax.futaWages());
            stub.setSutaWages(tax.sutaWages());
            stub.setFederalIncomeTax(tax.federalIncomeTax());
            stub.setSocialSecurityTax(tax.socialSecurityTax());
            stub.setMedicareTax(tax.medicareTax());
            stub.setAdditionalMedicareTax(tax.additionalMedicareTax());
            stub.setOtherDeductions(otherDeductions);
            stub.setOtherDeductionsDescription(adjustment != null ? blankToNull(adjustment.getOtherDeductionsDescription()) : null);
            stub.setNetPay(net);
            stub.setEmployerSocialSecurity(tax.employerSocialSecurity());
            stub.setEmployerMedicare(tax.employerMedicare());
            stub.setFutaTax(tax.futaTax());
            stub.setSutaTax(tax.sutaTax());
            stub.setWorkLocationId(workplace.id());
            stub.setWorkLocationName(workplace.name());
            stubs.add(stub);
        }

        if (!skippedAlreadyPaid.isEmpty()) {
            if (stubs.isEmpty()) {
                throw new BusinessRuleException("A payroll already exists for all or part of this period.");
            }
            warnings.add("Already paid for all or part of this period, so not included: " + String.join(", ", skippedAlreadyPaid) + ".");
        }

        if (unapprovedTimesheets > 0) {
            warnings.add(unapprovedTimesheets + " weekly timesheet(s) in this period are not approved yet. Their hours are included; approve them first if you want to be sure they are final.");
        }
        if (!employees.isEmpty() && stubs.isEmpty()) {
            warnings.add("No hours were recorded in work weeks ending between " + start.format(US_DATE) + " and " + end.format(US_DATE) + ".");
        }
        return new Calculation(stubs, warnings);
    }

    // ------------------------------------------------------------------ mapping

    private PayrollRunDto toDto(PayrollRun run, boolean deletable, boolean includeStubs) {
        PayrollRunDto dto = toDto(run, run.getPeriodStart(), run.getPeriodEnd(), run.getPayDate(), run.getPayFrequency(),
                run.getStubs(), List.of(), deletable, includeStubs);
        dto.setWorkLocationId(run.getWorkLocationId());
        dto.setWorkLocationName(run.getWorkLocationName());
        return dto;
    }

    /** The workplace a run is limited to, checked against the company. Null when the run covers every workplace. */
    private WorkLocations.Ref workplaceFilter(Company company, Long workLocationId) {
        if (workLocationId == null) {
            return null;
        }
        if (workLocationId == WorkLocations.UNASSIGNED_ID) {
            return WorkLocations.Ref.UNASSIGNED;
        }
        WorkLocation location = workLocationRepository.findById(workLocationId)
                .filter(candidate -> candidate.getCompany().getId().equals(company.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Workplace not found."));
        return new WorkLocations.Ref(location.getId(), location.getName());
    }

    /** Workplace of a pay period: where most of its time was worked, or the latest assignment when there are no hours. */
    private static WorkLocations.Ref workplaceOf(List<TimeLog> periodLogs, List<UserWorkLocationAssignment> history) {
        if (!periodLogs.isEmpty()) {
            return WorkLocations.primary(periodLogs, history);
        }
        if (history.isEmpty()) {
            return WorkLocations.Ref.UNASSIGNED;
        }
        WorkLocation latest = history.get(history.size() - 1).getWorkLocation();
        return new WorkLocations.Ref(latest.getId(), latest.getName());
    }

    private PayrollRunDto toDto(PayrollRun run, LocalDate start, LocalDate end, LocalDate payDate, PayFrequency frequency,
                                List<PayStub> stubs, List<String> warnings, boolean deletable, boolean includeStubs) {
        Long runId = run != null ? run.getId() : null;
        BigDecimal federalDeposit = sum(stubs, PayStub::getFederalIncomeTax)
                .add(sum(stubs, PayStub::getSocialSecurityTax)).add(sum(stubs, PayStub::getMedicareTax))
                .add(sum(stubs, PayStub::getAdditionalMedicareTax))
                .add(sum(stubs, PayStub::getEmployerSocialSecurity)).add(sum(stubs, PayStub::getEmployerMedicare));
        return PayrollRunDto.builder()
                .id(runId)
                .finalized(run != null)
                .periodStart(start)
                .periodEnd(end)
                .payDate(payDate)
                .payFrequency(frequency)
                .createdAt(run != null ? run.getCreatedAt() : null)
                .createdBy(run != null ? run.getCreatedBy() : null)
                .deletable(deletable)
                .employeeCount(stubs.size())
                .totalGross(sum(stubs, PayStub::getGrossPay))
                .totalEmployeeTaxes(sum(stubs, PayStub::getTotalEmployeeTaxes))
                .totalOtherDeductions(sum(stubs, PayStub::getOtherDeductions))
                .totalNet(sum(stubs, PayStub::getNetPay))
                .totalEmployerTaxes(sum(stubs, PayStub::getTotalEmployerTaxes))
                .totalFederalDeposit(federalDeposit)
                .warnings(warnings)
                .stubs(includeStubs ? stubs.stream().map(s -> toStubDto(s, runId, start, end)).toList() : null)
                .build();
    }

    public PayStubDto toStubDto(PayStub stub, Long runId, LocalDate periodStart, LocalDate periodEnd) {
        return PayStubDto.builder()
                .id(stub.getId())
                .runId(runId)
                .workerId(stub.getUser().getId())
                .employeeName(stub.getEmployeeName())
                .workLocationId(stub.getWorkLocationId())
                .workLocationName(stub.getWorkLocationName())
                .periodStart(periodStart)
                .periodEnd(periodEnd)
                .payDate(stub.getPayDate())
                .hourlyRate(stub.getHourlyRate())
                .hasW4(stub.isHasW4())
                .regularHours(stub.getRegularHours())
                .overtimeHours(stub.getOvertimeHours())
                .regularPay(stub.getRegularPay())
                .overtimePay(stub.getOvertimePay())
                .otherEarnings(stub.getOtherEarnings())
                .otherEarningsDescription(stub.getOtherEarningsDescription())
                .grossPay(stub.getGrossPay())
                .federalIncomeTax(stub.getFederalIncomeTax())
                .socialSecurityTax(stub.getSocialSecurityTax())
                .medicareTax(stub.getMedicareTax())
                .additionalMedicareTax(stub.getAdditionalMedicareTax())
                .totalEmployeeTaxes(stub.getTotalEmployeeTaxes())
                .otherDeductions(stub.getOtherDeductions())
                .otherDeductionsDescription(stub.getOtherDeductionsDescription())
                .netPay(stub.getNetPay())
                .employerSocialSecurity(stub.getEmployerSocialSecurity())
                .employerMedicare(stub.getEmployerMedicare())
                .futaTax(stub.getFutaTax())
                .sutaTax(stub.getSutaTax())
                .totalEmployerTaxes(stub.getTotalEmployerTaxes())
                .build();
    }

    // ------------------------------------------------------------------ helpers

    private boolean isLatest(PayrollRun run) {
        return runRepository.findTopByCompanyOrderByPayDateDescIdDesc(run.getCompany())
                .map(latest -> latest.getId().equals(run.getId()))
                .orElse(false);
    }

    private User fresh(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));
    }

    private Company companyOf(User user) {
        return fresh(user).getCompany();
    }

    private static String displayName(User user) {
        return user.getFullName() != null && !user.getFullName().isBlank() ? user.getFullName() : user.getEmail();
    }

    static BigDecimal sum(List<PayStub> stubs, Function<PayStub, BigDecimal> field) {
        return stubs.stream().map(field).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal cents(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
