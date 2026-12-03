package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.AdjustmentType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Other income or a deduction entered for a contractor. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PayAdjustmentDto {

    private Long id;

    @NotNull(message = "Choose a worker.")
    private Long workerId;
    private String workerName;

    @NotNull(message = "The date is required.")
    private LocalDate date;

    @NotNull(message = "Choose other income or deduction.")
    private AdjustmentType type;

    @NotBlank(message = "A description is required, for example Tips or Advance.")
    @Size(max = 100, message = "The description cannot be longer than 100 characters.")
    private String description;

    @NotNull(message = "The amount is required.")
    @DecimalMin(value = "0.01", message = "The amount must be greater than zero.")
    @Digits(integer = 10, fraction = 2, message = "The amount can have at most two decimals.")
    private BigDecimal amount;
}
