package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.PayFrequency;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** A payroll run with its pay stubs: either a saved (finalized) run or an unsaved preview. */
@Data
@Builder
public class PayrollRunDto {
    // Null for a preview
    private Long id;
    private boolean finalized;
    private LocalDate periodStart;
    private LocalDate periodEnd;
    private LocalDate payDate;
    // Set when the payroll covers one workplace only
    private Long workLocationId;
    private String workLocationName;
    private PayFrequency payFrequency;
    private LocalDateTime createdAt;
    private String createdBy;
    // Only the most recent run can be deleted, so year-to-date figures stay consistent
    private boolean deletable;

    private int employeeCount;
    private BigDecimal totalGross;
    private BigDecimal totalEmployeeTaxes;
    private BigDecimal totalOtherDeductions;
    private BigDecimal totalNet;
    private BigDecimal totalEmployerTaxes;
    // Federal income tax + both halves of Social Security and Medicare: what goes to the IRS
    private BigDecimal totalFederalDeposit;

    // Things the administrator should review before finalizing
    private List<String> warnings;
    // Null in list views
    private List<PayStubDto> stubs;
}
