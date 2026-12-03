package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
@Builder
public class PayStubDto {
    // Null while the payroll is only a preview
    private Long id;
    private Long runId;
    private Long workerId;
    private String employeeName;
    // Workplace where the employee put in the most time in the pay period
    private Long workLocationId;
    private String workLocationName;
    private LocalDate periodStart;
    private LocalDate periodEnd;
    private LocalDate payDate;
    private BigDecimal hourlyRate;
    private boolean hasW4;

    private BigDecimal regularHours;
    private BigDecimal overtimeHours;
    private BigDecimal regularPay;
    private BigDecimal overtimePay;
    private BigDecimal otherEarnings;
    private String otherEarningsDescription;
    private BigDecimal grossPay;

    private BigDecimal federalIncomeTax;
    private BigDecimal socialSecurityTax;
    private BigDecimal medicareTax;
    private BigDecimal additionalMedicareTax;
    private BigDecimal totalEmployeeTaxes;
    private BigDecimal otherDeductions;
    private String otherDeductionsDescription;
    private BigDecimal netPay;

    private BigDecimal employerSocialSecurity;
    private BigDecimal employerMedicare;
    private BigDecimal futaTax;
    private BigDecimal sutaTax;
    private BigDecimal totalEmployerTaxes;
}
