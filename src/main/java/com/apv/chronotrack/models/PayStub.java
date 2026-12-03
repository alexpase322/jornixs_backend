package com.apv.chronotrack.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What one W-2 employee was paid in one payroll run, with every tax amount as it was
 * calculated that day. Stubs are never recalculated, so later changes to rates, W-4s
 * or tax tables do not alter payroll history.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "pay_stubs")
public class PayStub {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payroll_run_id", nullable = false)
    private PayrollRun run;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    // Copied from the run so year and quarter totals can be queried directly
    @Column(name = "pay_date", nullable = false)
    private LocalDate payDate;

    @Column(name = "tax_year", nullable = false)
    private int taxYear;

    // --- Snapshot of the employee at the time of payment ---
    @Column(name = "employee_name", nullable = false)
    private String employeeName;

    @Column(name = "hourly_rate", precision = 10, scale = 2, nullable = false)
    private BigDecimal hourlyRate;

    // False when no W-4 was on file and tax was withheld as Single with no adjustments
    @Column(name = "has_w4", nullable = false)
    private boolean hasW4;

    // --- Earnings ---
    @Column(name = "regular_hours", precision = 8, scale = 2, nullable = false)
    private BigDecimal regularHours = BigDecimal.ZERO;

    @Column(name = "overtime_hours", precision = 8, scale = 2, nullable = false)
    private BigDecimal overtimeHours = BigDecimal.ZERO;

    @Column(name = "regular_pay", precision = 12, scale = 2, nullable = false)
    private BigDecimal regularPay = BigDecimal.ZERO;

    @Column(name = "overtime_pay", precision = 12, scale = 2, nullable = false)
    private BigDecimal overtimePay = BigDecimal.ZERO;

    // The "half" of time-and-a-half: reported on Form W-2 box 12 with code TT
    @Column(name = "overtime_premium", precision = 12, scale = 2, nullable = false)
    private BigDecimal overtimePremium = BigDecimal.ZERO;

    // Bonus or other taxable pay added by the administrator
    @Column(name = "other_earnings", precision = 12, scale = 2, nullable = false)
    private BigDecimal otherEarnings = BigDecimal.ZERO;

    @Column(name = "other_earnings_description")
    private String otherEarningsDescription;

    @Column(name = "gross_pay", precision = 12, scale = 2, nullable = false)
    private BigDecimal grossPay = BigDecimal.ZERO;

    // --- Wage bases of this paycheck (after annual caps) ---
    @Column(name = "social_security_wages", precision = 12, scale = 2, nullable = false)
    private BigDecimal socialSecurityWages = BigDecimal.ZERO;

    @Column(name = "medicare_wages", precision = 12, scale = 2, nullable = false)
    private BigDecimal medicareWages = BigDecimal.ZERO;

    @Column(name = "additional_medicare_wages", precision = 12, scale = 2, nullable = false)
    private BigDecimal additionalMedicareWages = BigDecimal.ZERO;

    @Column(name = "futa_wages", precision = 12, scale = 2, nullable = false)
    private BigDecimal futaWages = BigDecimal.ZERO;

    @Column(name = "suta_wages", precision = 12, scale = 2, nullable = false)
    private BigDecimal sutaWages = BigDecimal.ZERO;

    // --- Withheld from the employee ---
    @Column(name = "federal_income_tax", precision = 12, scale = 2, nullable = false)
    private BigDecimal federalIncomeTax = BigDecimal.ZERO;

    @Column(name = "social_security_tax", precision = 12, scale = 2, nullable = false)
    private BigDecimal socialSecurityTax = BigDecimal.ZERO;

    @Column(name = "medicare_tax", precision = 12, scale = 2, nullable = false)
    private BigDecimal medicareTax = BigDecimal.ZERO;

    @Column(name = "additional_medicare_tax", precision = 12, scale = 2, nullable = false)
    private BigDecimal additionalMedicareTax = BigDecimal.ZERO;

    // After-tax deduction entered by the administrator (advance, garnishment, uniform...)
    @Column(name = "other_deductions", precision = 12, scale = 2, nullable = false)
    private BigDecimal otherDeductions = BigDecimal.ZERO;

    @Column(name = "other_deductions_description")
    private String otherDeductionsDescription;

    @Column(name = "net_pay", precision = 12, scale = 2, nullable = false)
    private BigDecimal netPay = BigDecimal.ZERO;

    // --- Owed by the employer on top of the wages ---
    @Column(name = "employer_social_security", precision = 12, scale = 2, nullable = false)
    private BigDecimal employerSocialSecurity = BigDecimal.ZERO;

    @Column(name = "employer_medicare", precision = 12, scale = 2, nullable = false)
    private BigDecimal employerMedicare = BigDecimal.ZERO;

    @Column(name = "futa_tax", precision = 12, scale = 2, nullable = false)
    private BigDecimal futaTax = BigDecimal.ZERO;

    @Column(name = "suta_tax", precision = 12, scale = 2, nullable = false)
    private BigDecimal sutaTax = BigDecimal.ZERO;

    // Workplace where the employee put in the most time in the pay period (null = none)
    @Column(name = "work_location_id")
    private Long workLocationId;

    @Column(name = "work_location_name")
    private String workLocationName;

    public BigDecimal getTotalEmployeeTaxes() {
        return federalIncomeTax.add(socialSecurityTax).add(medicareTax).add(additionalMedicareTax);
    }

    public BigDecimal getTotalEmployerTaxes() {
        return employerSocialSecurity.add(employerMedicare).add(futaTax).add(sutaTax);
    }
}
