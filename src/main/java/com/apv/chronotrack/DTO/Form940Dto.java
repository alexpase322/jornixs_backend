package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** The figures of Form 940 (Employer's Annual Federal Unemployment Tax Return), named by form line. */
@Data
@Builder
public class Form940Dto {
    private int year;
    private boolean officialFormAvailable;
    private String stateCode;

    private BigDecimal line3TotalPayments;
    private BigDecimal line5PaymentsOver7000;
    private BigDecimal line6Subtotal;
    private BigDecimal line7TaxableFutaWages;
    private BigDecimal line8FutaTax;
    private BigDecimal line12TotalFutaTax;
    // Entered by the user. Null if not provided.
    private BigDecimal line13Deposits;
    private BigDecimal line14BalanceDue;
    private BigDecimal line15Overpayment;

    // Part 5: only required when line 12 is more than $500
    private boolean quarterlyBreakdownRequired;
    private BigDecimal quarter1Liability;
    private BigDecimal quarter2Liability;
    private BigDecimal quarter3Liability;
    private BigDecimal quarter4Liability;

    private List<String> notes;
}
