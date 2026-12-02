package com.apv.chronotrack.payroll;

import com.apv.chronotrack.DTO.W4Data;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Computes every tax on one W-2 paycheck: what is withheld from the employee and what
 * the employer owes on top. Pure arithmetic, no database access.
 */
public final class PayrollTaxCalculator {

    private PayrollTaxCalculator() {
    }

    /** Everything needed to tax one paycheck. Year-to-date figures exclude this paycheck. */
    public record Input(
            BigDecimal grossPay,
            int periodsPerYear,
            W4Data w4,
            BigDecimal ytdSocialSecurityWages,
            BigDecimal ytdMedicareWages,
            BigDecimal ytdFutaWages,
            BigDecimal ytdSutaWages,
            /** State unemployment rate as a percentage (2.7 means 2.7%), or null if not configured. */
            BigDecimal sutaRatePercent,
            /** State unemployment taxable wage base per employee per year, or null if not configured. */
            BigDecimal sutaWageBase) {
    }

    public record Result(
            BigDecimal federalIncomeTax,
            BigDecimal socialSecurityWages,
            BigDecimal socialSecurityTax,
            BigDecimal medicareWages,
            BigDecimal medicareTax,
            BigDecimal additionalMedicareWages,
            BigDecimal additionalMedicareTax,
            BigDecimal employerSocialSecurity,
            BigDecimal employerMedicare,
            BigDecimal futaWages,
            BigDecimal futaTax,
            BigDecimal sutaWages,
            BigDecimal sutaTax) {

        public BigDecimal totalEmployeeTaxes() {
            return federalIncomeTax.add(socialSecurityTax).add(medicareTax).add(additionalMedicareTax);
        }

        public BigDecimal totalEmployerTaxes() {
            return employerSocialSecurity.add(employerMedicare).add(futaTax).add(sutaTax);
        }
    }

    public static Result compute(Input in, TaxTables.Year t) {
        BigDecimal gross = nz(in.grossPay()).max(BigDecimal.ZERO);

        BigDecimal federalIncomeTax = FederalWithholdingCalculator.compute(gross, in.periodsPerYear(), in.w4(), t);

        // Social Security: 6.2% each for employee and employer, up to the annual wage base.
        BigDecimal ssWages = taxableUnderCap(gross, nz(in.ytdSocialSecurityWages()), t.socialSecurityWageBase());
        BigDecimal ssTax = cents(ssWages.multiply(t.socialSecurityRate()));

        // Medicare: 1.45% each on all wages.
        BigDecimal medicareTax = cents(gross.multiply(t.medicareRate()));

        // Additional Medicare: 0.9% withheld from the employee only, on wages above $200,000 in the year.
        BigDecimal ytdMedicare = nz(in.ytdMedicareWages());
        BigDecimal overBefore = ytdMedicare.subtract(t.additionalMedicareThreshold()).max(BigDecimal.ZERO);
        BigDecimal overAfter = ytdMedicare.add(gross).subtract(t.additionalMedicareThreshold()).max(BigDecimal.ZERO);
        BigDecimal additionalWages = overAfter.subtract(overBefore);
        BigDecimal additionalTax = cents(additionalWages.multiply(t.additionalMedicareRate()));

        // FUTA: employer only, on the first $7,000 per employee per year.
        BigDecimal futaWages = taxableUnderCap(gross, nz(in.ytdFutaWages()), t.futaWageBase());
        BigDecimal futaTax = cents(futaWages.multiply(t.futaRate()));

        // State unemployment (SUTA): employer only, rate and wage base assigned by the state.
        BigDecimal sutaWages = BigDecimal.ZERO;
        BigDecimal sutaTax = BigDecimal.ZERO;
        if (in.sutaRatePercent() != null && in.sutaRatePercent().signum() > 0) {
            sutaWages = in.sutaWageBase() != null && in.sutaWageBase().signum() > 0
                    ? taxableUnderCap(gross, nz(in.ytdSutaWages()), in.sutaWageBase())
                    : gross;
            sutaTax = cents(sutaWages.multiply(in.sutaRatePercent()).divide(BigDecimal.valueOf(100), 10, RoundingMode.HALF_UP));
        }

        return new Result(
                // Never withhold more income tax than what is left after FICA.
                federalIncomeTax.min(gross.subtract(ssTax).subtract(medicareTax).subtract(additionalTax).max(BigDecimal.ZERO)),
                cents(ssWages), ssTax,
                cents(gross), medicareTax,
                cents(additionalWages), additionalTax,
                ssTax, medicareTax,
                cents(futaWages), futaTax,
                cents(sutaWages), sutaTax);
    }

    /** The part of this paycheck that still falls under an annual per-employee wage cap. */
    static BigDecimal taxableUnderCap(BigDecimal gross, BigDecimal ytdWages, BigDecimal cap) {
        BigDecimal remaining = cap.subtract(ytdWages).max(BigDecimal.ZERO);
        return gross.min(remaining);
    }

    private static BigDecimal cents(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
