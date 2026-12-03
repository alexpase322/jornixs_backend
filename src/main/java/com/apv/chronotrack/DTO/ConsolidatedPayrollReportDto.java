package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Data
@Builder
public class ConsolidatedPayrollReportDto {
    private LocalDate startDate;
    private LocalDate endDate;
    private List<ConsolidatedPayrollEntryDto> entries;
    private BigDecimal grandTotalPay;
    private String companyName;
    private String companyAddress;
    private String companyPhoneNumber;
    private String companyLogoUrl;

    // Set when the report was asked for one workplace only
    private Long workLocationId;
    private String workLocationName;
    // Hours and pay by workplace for the whole period, whatever the filter
    private List<LocationTotalDto> locationTotals;

    // Other income and deductions of the listed workers; grandTotalPay stays the pay for the hours
    private BigDecimal totalOtherEarnings;
    private BigDecimal totalDeductions;
    private BigDecimal grandNetPay;
}
