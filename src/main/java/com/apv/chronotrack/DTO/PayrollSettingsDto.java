package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.PayFrequency;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** The company's W-2 payroll configuration. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PayrollSettingsDto {

    @NotNull(message = "Pay frequency is required.")
    private PayFrequency payFrequency;

    @Pattern(regexp = "^$|^[A-Za-z]{2}$", message = "State must be a two-letter code, e.g. FL.")
    private String stateCode;

    private String stateEmployerId;

    // Percentage: 2.7 means 2.7%
    @DecimalMin(value = "0", message = "The unemployment tax rate cannot be negative.")
    @DecimalMax(value = "20", message = "The unemployment tax rate must be a percentage, e.g. 2.7.")
    private BigDecimal sutaRate;

    @DecimalMin(value = "0", message = "The wage base cannot be negative.")
    private BigDecimal sutaWageBase;

    // Read-only: the most recent tax year whose federal tables are loaded
    private Integer taxTablesYear;
}
