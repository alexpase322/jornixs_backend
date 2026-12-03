package com.apv.chronotrack.DTO;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Which Forms 1099-NEC to print and with what amounts. The amounts are what the administrator
 * confirmed on screen; a contractor with no amount here uses the timesheet figure.
 */
@Data
public class Nec1099PdfRequest {

    @Min(value = 2000, message = "Year is not valid.")
    @Max(value = 2100, message = "Year is not valid.")
    private int year;

    /** One contractor only; null prints every contractor that reaches the reporting threshold. */
    private Long workerId;

    @Valid
    private List<Amount> amounts = new ArrayList<>();

    @Data
    public static class Amount {
        @NotNull
        private Long workerId;

        /** Box 1a. */
        @DecimalMin(value = "0", message = "Nonemployee compensation cannot be negative.")
        private BigDecimal nonemployeeCompensation;

        /** Box 1d. Left blank on the form when null or zero. */
        @DecimalMin(value = "0", message = "Overtime compensation cannot be negative.")
        private BigDecimal overtimeCompensation;
    }
}
