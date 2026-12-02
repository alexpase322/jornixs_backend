package com.apv.chronotrack.payroll;

import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.models.FilingStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Expected values are worked by hand from IRS Pub. 15-T (2026), Worksheet 1A. */
class FederalWithholdingCalculatorTest {

    private static final TaxTables.Year Y2026 = TaxTables.forYear(2026);

    private static W4Data w4(FilingStatus status) {
        W4Data w4 = new W4Data();
        w4.setFilingStatus(status);
        return w4;
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(new BigDecimal(expected), actual);
    }

    @Test
    @DisplayName("Single, weekly $1,000, no adjustments")
    void singleWeekly() {
        // 52,000 - 8,600 = 43,400 -> 1,240 + 12% x 23,500 = 4,060 -> / 52 = 78.08
        assertMoney("78.08", FederalWithholdingCalculator.compute(new BigDecimal("1000"), 52, w4(FilingStatus.SINGLE_OR_MFS), Y2026));
    }

    @Test
    @DisplayName("No W-4 on file is withheld as Single with no adjustments")
    void missingW4() {
        assertMoney("78.08", FederalWithholdingCalculator.compute(new BigDecimal("1000"), 52, null, Y2026));
    }

    @Test
    @DisplayName("Married jointly, biweekly $3,000, $4,400 dependents credit, $10 extra")
    void marriedBiweeklyWithCreditsAndExtra() {
        // 78,000 - 12,900 = 65,100 -> 2,480 + 12% x 21,000 = 5,000 -> / 26 = 192.3077
        // credits 4,400 / 26 = 169.2308 -> 23.0769 + 10 = 33.08
        W4Data w4 = w4(FilingStatus.MARRIED_JOINTLY);
        w4.setDependentsTotal(new BigDecimal("4400"));
        w4.setExtraWithholding(new BigDecimal("10"));
        assertMoney("33.08", FederalWithholdingCalculator.compute(new BigDecimal("3000"), 26, w4, Y2026));
    }

    @Test
    @DisplayName("Head of household, Step 2 checked, semimonthly $2,500, other income and deductions")
    void headOfHouseholdMultipleJobs() {
        // 60,000 + 1,200 - 3,000 - 0 = 58,200 -> 3,870 + 22% x 12,400 = 6,598 -> / 24 = 274.92
        W4Data w4 = w4(FilingStatus.HEAD_OF_HOUSEHOLD);
        w4.setMultipleJobs(true);
        w4.setOtherIncome(new BigDecimal("1200"));
        w4.setDeductions(new BigDecimal("3000"));
        assertMoney("274.92", FederalWithholdingCalculator.compute(new BigDecimal("2500"), 24, w4, Y2026));
    }

    @Test
    @DisplayName("Top bracket: single, monthly $60,000")
    void topBracket() {
        // 720,000 - 8,600 = 711,400 -> 192,979.25 + 37% x 63,300 = 216,400.25 -> / 12 = 18,033.35
        assertMoney("18033.35", FederalWithholdingCalculator.compute(new BigDecimal("60000"), 12, w4(FilingStatus.SINGLE_OR_MFS), Y2026));
    }

    @Test
    @DisplayName("Wages under the standard amount have nothing withheld")
    void lowWages() {
        assertMoney("0.00", FederalWithholdingCalculator.compute(new BigDecimal("140"), 52, w4(FilingStatus.SINGLE_OR_MFS), Y2026));
    }

    @Test
    @DisplayName("Credits larger than the tax never produce a negative amount")
    void creditsLargerThanTax() {
        W4Data w4 = w4(FilingStatus.SINGLE_OR_MFS);
        w4.setDependentsTotal(new BigDecimal("20000"));
        assertMoney("0.00", FederalWithholdingCalculator.compute(new BigDecimal("1000"), 52, w4, Y2026));
    }

    @Test
    @DisplayName("Exempt employees have no federal income tax withheld")
    void exempt() {
        W4Data w4 = w4(FilingStatus.SINGLE_OR_MFS);
        w4.setExempt(true);
        w4.setExtraWithholding(new BigDecimal("50"));
        assertMoney("0.00", FederalWithholdingCalculator.compute(new BigDecimal("1000"), 52, w4, Y2026));
    }
}
