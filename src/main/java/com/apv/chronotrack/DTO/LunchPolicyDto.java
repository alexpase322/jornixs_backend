package com.apv.chronotrack.DTO;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A company lunch rule, as shown and edited in Company settings. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LunchPolicyDto {

    private Long id;

    /** First work day the rule applies to. */
    @NotNull(message = "The start date is required.")
    private LocalDate effectiveFrom;

    /** Minutes taken off each qualifying work day. 0 turns the automatic deduction off. */
    @NotNull(message = "Lunch minutes are required.")
    @Min(value = 0, message = "Lunch minutes cannot be negative.")
    @Max(value = 240, message = "Lunch minutes cannot be more than 240.")
    private Integer lunchMinutes;

    /** The rule applies only to work days at least this long, in hours. */
    @NotNull(message = "The minimum work day is required.")
    @DecimalMin(value = "0", message = "The minimum work day cannot be negative.")
    @DecimalMax(value = "24", message = "The minimum work day cannot be more than 24 hours.")
    private BigDecimal minShiftHours;

    /** True for the rule in force today. */
    private boolean current;
}
