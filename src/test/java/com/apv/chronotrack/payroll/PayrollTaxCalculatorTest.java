package com.apv.chronotrack.payroll;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PayrollTaxCalculatorTest {

    private static final TaxTables.Year Y2026 = TaxTables.forYear(2026);
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private static PayrollTaxCalculator.Input input(String gross, String ytdSs, String ytdMedicare, String ytdFuta, String ytdSuta) {
        return new PayrollTaxCalculator.Input(bd(gross), 52, null, bd(ytdSs), bd(ytdMedicare), bd(ytdFuta), bd(ytdSuta),
                bd("2.7"), bd("7000"));
    }

    @Test
    @DisplayName("First paycheck of the year: every tax applies in full")
    void firstPaycheck() {
        PayrollTaxCalculator.Result r = PayrollTaxCalculator.compute(input("1000", "0", "0", "0", "0"), Y2026);
        assertEquals(bd("78.08"), r.federalIncomeTax());
        assertEquals(bd("62.00"), r.socialSecurityTax());
        assertEquals(bd("14.50"), r.medicareTax());
        assertEquals(bd("0.00"), r.additionalMedicareTax());
        assertEquals(bd("154.58"), r.totalEmployeeTaxes());
        assertEquals(bd("62.00"), r.employerSocialSecurity());
        assertEquals(bd("14.50"), r.employerMedicare());
        assertEquals(bd("6.00"), r.futaTax());
        assertEquals(bd("27.00"), r.sutaTax());
        assertEquals(bd("109.50"), r.totalEmployerTaxes());
    }

    @Test
    @DisplayName("Social Security stops at the annual wage base ($184,500 in 2026)")
    void socialSecurityWageBase() {
        PayrollTaxCalculator.Result r = PayrollTaxCalculator.compute(input("1000", "184000", "184000", "7000", "7000"), Y2026);
        assertEquals(bd("500.00"), r.socialSecurityWages());
        assertEquals(bd("31.00"), r.socialSecurityTax());
        assertEquals(bd("31.00"), r.employerSocialSecurity());
        assertEquals(bd("1000.00"), r.medicareWages());
        assertEquals(bd("14.50"), r.medicareTax());

        PayrollTaxCalculator.Result over = PayrollTaxCalculator.compute(input("1000", "190000", "190000", "7000", "7000"), Y2026);
        assertEquals(bd("0.00"), over.socialSecurityTax());
    }

    @Test
    @DisplayName("Additional Medicare applies only to wages above $200,000 and only to the employee")
    void additionalMedicare() {
        PayrollTaxCalculator.Result r = PayrollTaxCalculator.compute(input("1000", "199500", "199500", "7000", "7000"), Y2026);
        assertEquals(bd("500.00"), r.additionalMedicareWages());
        assertEquals(bd("4.50"), r.additionalMedicareTax());
        assertEquals(bd("14.50"), r.employerMedicare());
    }

    @Test
    @DisplayName("FUTA and SUTA stop at their per-employee wage bases")
    void unemploymentWageBases() {
        PayrollTaxCalculator.Result r = PayrollTaxCalculator.compute(input("1000", "6800", "6800", "6800", "6900"), Y2026);
        assertEquals(bd("200.00"), r.futaWages());
        assertEquals(bd("1.20"), r.futaTax());
        assertEquals(bd("100.00"), r.sutaWages());
        assertEquals(bd("2.70"), r.sutaTax());
    }

    @Test
    @DisplayName("SUTA is zero until the company configures its rate")
    void sutaNotConfigured() {
        PayrollTaxCalculator.Input in = new PayrollTaxCalculator.Input(bd("1000"), 52, null, ZERO, ZERO, ZERO, ZERO, null, null);
        PayrollTaxCalculator.Result r = PayrollTaxCalculator.compute(in, Y2026);
        assertEquals(0, r.sutaTax().signum());
        assertEquals(bd("6.00"), r.futaTax());
    }
}
