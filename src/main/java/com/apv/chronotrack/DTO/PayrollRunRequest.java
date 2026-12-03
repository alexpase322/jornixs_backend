package com.apv.chronotrack.DTO;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** A pay period to preview or finalize, plus optional per-employee adjustments. */
@Data
public class PayrollRunRequest {

    @NotNull(message = "Period start date is required.")
    private LocalDate periodStart;

    @NotNull(message = "Period end date is required.")
    private LocalDate periodEnd;

    @NotNull(message = "Pay date is required.")
    private LocalDate payDate;

    /** Only employees of this workplace; null pays every workplace. */
    private Long workLocationId;

    @Valid
    private List<Adjustment> adjustments = new ArrayList<>();

    @Data
    public static class Adjustment {
        @NotNull
        private Long workerId;

        // Bonus or other taxable pay, added to gross wages
        @DecimalMin(value = "0", message = "Other earnings cannot be negative.")
        private BigDecimal otherEarnings;

        @Size(max = 100)
        private String otherEarningsDescription;

        // After-tax deduction, subtracted from net pay
        @DecimalMin(value = "0", message = "Other deductions cannot be negative.")
        private BigDecimal otherDeductions;

        @Size(max = 100)
        private String otherDeductionsDescription;
    }
}
