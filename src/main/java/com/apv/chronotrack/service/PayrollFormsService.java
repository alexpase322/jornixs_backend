package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.Form940Dto;
import com.apv.chronotrack.DTO.Form941Dto;
import com.apv.chronotrack.DTO.W2Dto;
import com.apv.chronotrack.DTO.W2ReportDto;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.exception.BusinessRuleException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayStub;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.payroll.IrsPdfForm;
import com.apv.chronotrack.payroll.TaxTables;
import com.apv.chronotrack.repository.PayStubRepository;
import com.apv.chronotrack.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Adds up finalized pay stubs into the figures of the federal payroll forms:
 * Form 941 (quarterly), Form 940 (annual FUTA) and Forms W-2 / W-3 (annual).
 */
@Service
@RequiredArgsConstructor
public class PayrollFormsService {

    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    private static final BigDecimal DEPOSIT_THRESHOLD_941 = new BigDecimal("2500");
    private static final BigDecimal QUARTERLY_THRESHOLD_940 = new BigDecimal("500");
    /** Form W-2 box 12 code TT (qualified overtime) exists from tax year 2026 on. */
    private static final int FIRST_YEAR_WITH_OVERTIME_CODE = 2026;

    private final UserRepository userRepository;
    private final PayStubRepository stubRepository;
    private final W4Service w4Service;

    // ------------------------------------------------------------------ Form 941

    /**
     * @param deposits what the employer actually deposited for the quarter (line 13), or null to leave
     *                 lines 13 to 15 for the preparer
     */
    @Transactional(readOnly = true)
    public Form941Dto form941(User admin, int year, int quarter, BigDecimal deposits) {
        if (quarter < 1 || quarter > 4) {
            throw new BusinessRuleException("Quarter must be between 1 and 4.");
        }
        Company company = companyOf(admin);
        int firstMonth = (quarter - 1) * 3 + 1;
        LocalDate start = LocalDate.of(year, firstMonth, 1);
        LocalDate end = start.plusMonths(3).minusDays(1);
        List<PayStub> stubs = stubRepository.findByCompanyAndPayDateBetween(company, start, end);
        TaxTables.Year tables = TaxTables.forYear(year);

        // Line 1: employees paid for the pay period that includes the 12th of the quarter's last month
        LocalDate twelfth = LocalDate.of(year, firstMonth + 2, 12);
        int employeeCount = (int) stubs.stream()
                .filter(s -> !twelfth.isBefore(s.getRun().getPeriodStart()) && !twelfth.isAfter(s.getRun().getPeriodEnd()))
                .map(s -> s.getUser().getId())
                .distinct()
                .count();

        BigDecimal wages = sum(stubs, PayStub::getGrossPay);
        BigDecimal federalIncomeTax = sum(stubs, PayStub::getFederalIncomeTax);

        BigDecimal ssWages = sum(stubs, PayStub::getSocialSecurityWages);
        BigDecimal ssTax = cents(ssWages.multiply(tables.socialSecurityRate()).multiply(TWO));
        BigDecimal medicareWages = sum(stubs, PayStub::getMedicareWages);
        BigDecimal medicareTax = cents(medicareWages.multiply(tables.medicareRate()).multiply(TWO));
        BigDecimal additionalWages = sum(stubs, PayStub::getAdditionalMedicareWages);
        BigDecimal additionalTax = cents(additionalWages.multiply(tables.additionalMedicareRate()));
        BigDecimal line5e = ssTax.add(medicareTax).add(additionalTax);
        BigDecimal line6 = federalIncomeTax.add(line5e);

        // Line 7: the employee share on lines 5a-5d versus what was actually withheld paycheck by paycheck
        BigDecimal withheldFromEmployees = sum(stubs, PayStub::getSocialSecurityTax)
                .add(sum(stubs, PayStub::getMedicareTax))
                .add(sum(stubs, PayStub::getAdditionalMedicareTax));
        BigDecimal employeeShareOnForm = ssTax.add(medicareTax).divide(TWO, 10, RoundingMode.HALF_UP).add(additionalTax);
        BigDecimal line7 = cents(withheldFromEmployees.subtract(employeeShareOnForm));
        BigDecimal line12 = line6.add(line7);

        // Part 2: liability by month of the pay date; cents of rounding go to the last month with payroll
        BigDecimal[] months = new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        for (PayStub stub : stubs) {
            int index = stub.getPayDate().getMonthValue() - firstMonth;
            months[index] = months[index].add(stub.getFederalIncomeTax())
                    .add(stub.getSocialSecurityTax()).add(stub.getMedicareTax()).add(stub.getAdditionalMedicareTax())
                    .add(stub.getEmployerSocialSecurity()).add(stub.getEmployerMedicare());
        }
        spreadRounding(months, line12);

        List<String> notes = new ArrayList<>();
        if (stubs.isEmpty()) {
            notes.add("No W-2 payroll was finalized with a pay date in this quarter.");
        }
        if (!TaxTables.hasYear(year)) {
            notes.add("Tax rates for " + year + " are not loaded yet; the " + tables.year() + " rates were used.");
        }
        boolean under2500 = line12.compareTo(DEPOSIT_THRESHOLD_941) < 0;
        if (!under2500) {
            notes.add("Part 2 is filled in as a monthly schedule depositor. If the IRS classified you as a semiweekly depositor, complete Schedule B (Form 941) instead.");
        }
        if (deposits == null) {
            notes.add("Lines 13 to 15 are left blank: enter the deposits you made for the quarter, or type them here before downloading.");
        }
        notes.add("Review every figure, then sign and date page 2 before mailing or e-filing.");

        BigDecimal balance = deposits != null ? line12.subtract(deposits) : null;
        return Form941Dto.builder()
                .year(year)
                .quarter(quarter)
                .officialFormAvailable(IrsPdfForm.isAvailable("f941", year))
                .line1EmployeeCount(employeeCount)
                .line2Wages(wages)
                .line3FederalIncomeTax(federalIncomeTax)
                .line5aWages(ssWages).line5aTax(ssTax)
                .line5cWages(medicareWages).line5cTax(medicareTax)
                .line5dWages(additionalWages).line5dTax(additionalTax)
                .line5eTotal(line5e)
                .line6TotalBeforeAdjustments(line6)
                .line7FractionsOfCents(line7)
                .line10TotalAfterAdjustments(line12)
                .line12TotalTaxes(line12)
                .line13Deposits(deposits != null ? cents(deposits) : null)
                .line14BalanceDue(balance != null && balance.signum() > 0 ? cents(balance) : null)
                .line15Overpayment(balance != null && balance.signum() < 0 ? cents(balance.negate()) : null)
                .under2500(under2500)
                .month1Liability(months[0]).month2Liability(months[1]).month3Liability(months[2])
                .notes(notes)
                .build();
    }

    // ------------------------------------------------------------------ Form 940

    @Transactional(readOnly = true)
    public Form940Dto form940(User admin, int year, BigDecimal deposits) {
        Company company = companyOf(admin);
        List<PayStub> stubs = stubRepository.findByCompanyAndTaxYear(company, year);
        TaxTables.Year tables = TaxTables.forYear(year);

        BigDecimal totalPayments = sum(stubs, PayStub::getGrossPay);
        BigDecimal taxableFutaWages = sum(stubs, PayStub::getFutaWages);
        BigDecimal over7000 = totalPayments.subtract(taxableFutaWages);
        BigDecimal futaTax = cents(taxableFutaWages.multiply(tables.futaRate()));

        BigDecimal[] quarters = new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        for (PayStub stub : stubs) {
            int index = (stub.getPayDate().getMonthValue() - 1) / 3;
            quarters[index] = quarters[index].add(stub.getFutaTax());
        }
        spreadRounding(quarters, futaTax);

        List<String> notes = new ArrayList<>();
        if (stubs.isEmpty()) {
            notes.add("No W-2 payroll was finalized with a pay date in " + year + ".");
        }
        if (company.getStateCode() == null || company.getStateCode().isBlank()) {
            notes.add("Line 1a is blank: set the company's state in Payroll Settings.");
        }
        notes.add("Lines 9 to 11 are left blank. That is correct only if all these wages were also subject to state unemployment tax, the state tax was paid on time, and your state is not a credit reduction state.");
        if (deposits == null) {
            notes.add("Lines 13 to 15 are left blank: enter the FUTA deposits you made for the year, or type them here before downloading.");
        }
        notes.add("Review every figure, then sign and date page 2 before mailing or e-filing.");

        BigDecimal balance = deposits != null ? futaTax.subtract(deposits) : null;
        return Form940Dto.builder()
                .year(year)
                .officialFormAvailable(IrsPdfForm.isAvailable("f940", year))
                .stateCode(company.getStateCode())
                .line3TotalPayments(totalPayments)
                .line5PaymentsOver7000(over7000)
                .line6Subtotal(over7000)
                .line7TaxableFutaWages(taxableFutaWages)
                .line8FutaTax(futaTax)
                .line12TotalFutaTax(futaTax)
                .line13Deposits(deposits != null ? cents(deposits) : null)
                .line14BalanceDue(balance != null && balance.signum() > 0 ? cents(balance) : null)
                .line15Overpayment(balance != null && balance.signum() < 0 ? cents(balance.negate()) : null)
                .quarterlyBreakdownRequired(futaTax.compareTo(QUARTERLY_THRESHOLD_940) > 0)
                .quarter1Liability(quarters[0]).quarter2Liability(quarters[1])
                .quarter3Liability(quarters[2]).quarter4Liability(quarters[3])
                .notes(notes)
                .build();
    }

    // ------------------------------------------------------------------ Forms W-2 / W-3

    @Transactional(readOnly = true)
    public W2ReportDto w2Report(User admin, int year) {
        Company company = companyOf(admin);
        List<PayStub> stubs = stubRepository.findByCompanyAndTaxYear(company, year);

        Map<Long, List<PayStub>> byEmployee = new LinkedHashMap<>();
        for (PayStub stub : stubs) {
            byEmployee.computeIfAbsent(stub.getUser().getId(), id -> new ArrayList<>()).add(stub);
        }

        List<W2Dto> employees = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (List<PayStub> employeeStubs : byEmployee.values()) {
            User employee = employeeStubs.get(0).getUser();
            W4Data w4 = w4Service.read(employee);
            String ssn = w4 != null && w4.getSsn() != null ? w4.getSsn() : "";
            if (ssn.isBlank()) {
                notes.add(employeeStubs.get(employeeStubs.size() - 1).getEmployeeName()
                        + " has no SSN on file (no Form W-4). Enter the W-4 before printing this employee's W-2.");
            }
            employees.add(toW2(employee.getId(), employeeStubs.get(employeeStubs.size() - 1).getEmployeeName(),
                    ssn.length() >= 4 ? ssn.substring(ssn.length() - 4) : null, w4 != null, employeeStubs, year));
        }
        employees.sort((a, b) -> a.getEmployeeName().compareToIgnoreCase(b.getEmployeeName()));

        if (stubs.isEmpty()) {
            notes.add("No W-2 payroll was finalized with a pay date in " + year + ".");
        }
        notes.add("Copies B and C go to each employee and Copy D stays with you, all by January 31.");
        notes.add("Copy A and Form W-3 for the Social Security Administration cannot be printed on plain paper. File them free online at ssa.gov/bso (W-2 Online) by typing in the totals shown here, or order the official red forms from the IRS.");

        return W2ReportDto.builder()
                .year(year)
                .officialFormAvailable(IrsPdfForm.isAvailable("fw2", year))
                .employees(employees)
                .totals(toW2(null, "Total", null, true, stubs, year))
                .notes(notes)
                .build();
    }

    private W2Dto toW2(Long workerId, String name, String ssnLast4, boolean hasW4, List<PayStub> stubs, int year) {
        BigDecimal overtimePremium = sum(stubs, PayStub::getOvertimePremium);
        return W2Dto.builder()
                .workerId(workerId)
                .employeeName(name)
                .ssnLast4(ssnLast4)
                .hasW4(hasW4)
                .box1Wages(sum(stubs, PayStub::getGrossPay))
                .box2FederalIncomeTax(sum(stubs, PayStub::getFederalIncomeTax))
                .box3SocialSecurityWages(sum(stubs, PayStub::getSocialSecurityWages))
                .box4SocialSecurityTax(sum(stubs, PayStub::getSocialSecurityTax))
                .box5MedicareWages(sum(stubs, PayStub::getMedicareWages))
                .box6MedicareTax(sum(stubs, PayStub::getMedicareTax).add(sum(stubs, PayStub::getAdditionalMedicareTax)))
                .box12QualifiedOvertime(year >= FIRST_YEAR_WITH_OVERTIME_CODE ? overtimePremium : BigDecimal.ZERO.setScale(2))
                .build();
    }

    // ------------------------------------------------------------------ helpers

    /** Puts the few cents of rounding difference on the last period that has a liability, so the parts add up to the total. */
    static void spreadRounding(BigDecimal[] parts, BigDecimal total) {
        BigDecimal sum = BigDecimal.ZERO;
        int last = -1;
        for (int i = 0; i < parts.length; i++) {
            parts[i] = cents(parts[i]);
            sum = sum.add(parts[i]);
            if (parts[i].signum() != 0) {
                last = i;
            }
        }
        if (last >= 0) {
            parts[last] = parts[last].add(total.subtract(sum));
        }
    }

    private Company companyOf(User user) {
        return userRepository.findById(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found."))
                .getCompany();
    }

    private static BigDecimal sum(List<PayStub> stubs, Function<PayStub, BigDecimal> field) {
        return stubs.stream().map(field).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal cents(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
