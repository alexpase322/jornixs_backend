package com.apv.chronotrack.payroll;

import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.models.FilingStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Federal income tax withholding for one paycheck, following IRS Publication 15-T,
 * Worksheet 1A (Percentage Method Tables for Automated Payroll Systems), for
 * Forms W-4 from 2020 or later.
 */
public final class FederalWithholdingCalculator {

    private FederalWithholdingCalculator() {
    }

    /**
     * @param taxableWages   line 1a: taxable wages for this payroll period
     * @param periodsPerYear line 1b: 52, 26, 24 or 12
     * @param w4             the employee's Form W-4, or null if none was furnished
     *                       (Pub. 15-T: withhold as Single with no other entries)
     */
    public static BigDecimal compute(BigDecimal taxableWages, int periodsPerYear, W4Data w4, TaxTables.Year tables) {
        if (taxableWages == null || taxableWages.signum() <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        if (w4 != null && w4.isExempt()) {
            return BigDecimal.ZERO.setScale(2);
        }

        FilingStatus status = (w4 != null && w4.getFilingStatus() != null) ? w4.getFilingStatus() : FilingStatus.SINGLE_OR_MFS;
        boolean multipleJobs = w4 != null && w4.isMultipleJobs();
        BigDecimal periods = BigDecimal.valueOf(periodsPerYear);

        // Step 1: adjusted annual wage amount
        BigDecimal annualWages = taxableWages.multiply(periods);                                   // 1c
        BigDecimal withOtherIncome = annualWages.add(w4 != null ? nz(w4.getOtherIncome()) : BigDecimal.ZERO); // 1e
        BigDecimal deductions = w4 != null ? nz(w4.getDeductions()) : BigDecimal.ZERO;             // 1f
        BigDecimal standardAdjustment = multipleJobs
                ? BigDecimal.ZERO
                : (status == FilingStatus.MARRIED_JOINTLY ? tables.w4AdjustmentJoint() : tables.w4AdjustmentOther()); // 1g
        BigDecimal adjustedAnnualWage = withOtherIncome.subtract(deductions).subtract(standardAdjustment).max(BigDecimal.ZERO); // 1i

        // Step 2: tentative withholding amount
        BigDecimal annualTax = annualTax(adjustedAnnualWage, tables.schedule(status, multipleJobs)); // 2g
        BigDecimal tentative = annualTax.divide(periods, 10, RoundingMode.HALF_UP);                // 2h

        // Step 3: tax credits
        BigDecimal credits = (w4 != null ? nz(w4.getDependentsTotal()) : BigDecimal.ZERO)
                .divide(periods, 10, RoundingMode.HALF_UP);                                        // 3b
        BigDecimal afterCredits = tentative.subtract(credits).max(BigDecimal.ZERO);                // 3c

        // Step 4: extra withholding per pay period
        BigDecimal extra = w4 != null ? nz(w4.getExtraWithholding()) : BigDecimal.ZERO;            // 4a
        return afterCredits.add(extra).setScale(2, RoundingMode.HALF_UP);                          // 4b
    }

    static BigDecimal annualTax(BigDecimal adjustedAnnualWage, List<TaxTables.Bracket> schedule) {
        TaxTables.Bracket row = schedule.get(0);
        for (TaxTables.Bracket candidate : schedule) {
            if (adjustedAnnualWage.compareTo(candidate.over()) >= 0) {
                row = candidate;
            } else {
                break;
            }
        }
        return row.baseTax().add(adjustedAnnualWage.subtract(row.over()).multiply(row.rate()));
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
