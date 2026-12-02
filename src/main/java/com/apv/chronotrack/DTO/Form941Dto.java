package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** The figures of Form 941 (Employer's Quarterly Federal Tax Return), named by form line. */
@Data
@Builder
public class Form941Dto {
    private int year;
    private int quarter;
    private boolean officialFormAvailable;

    private int line1EmployeeCount;
    private BigDecimal line2Wages;
    private BigDecimal line3FederalIncomeTax;
    private BigDecimal line5aWages;
    private BigDecimal line5aTax;
    private BigDecimal line5cWages;
    private BigDecimal line5cTax;
    private BigDecimal line5dWages;
    private BigDecimal line5dTax;
    private BigDecimal line5eTotal;
    private BigDecimal line6TotalBeforeAdjustments;
    private BigDecimal line7FractionsOfCents;
    private BigDecimal line10TotalAfterAdjustments;
    private BigDecimal line12TotalTaxes;
    // Entered by the user: what was actually deposited for the quarter. Null if not provided.
    private BigDecimal line13Deposits;
    private BigDecimal line14BalanceDue;
    private BigDecimal line15Overpayment;

    // Part 2
    private boolean under2500;
    private BigDecimal month1Liability;
    private BigDecimal month2Liability;
    private BigDecimal month3Liability;

    private List<String> notes;
}
