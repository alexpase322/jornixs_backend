package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.FilingStatus;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * The employee's answers on Form W-4 (2020 or later). Stored as JSON on the user,
 * the same way the W-9 answers of 1099 contractors are stored.
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class W4Data {

    // Step 1(a) and 1(b)
    @NotBlank(message = "First name is required.")
    private String firstName;

    @Size(max = 1, message = "Middle initial must be a single letter.")
    private String middleInitial;

    @NotBlank(message = "Last name is required.")
    private String lastName;

    @NotBlank(message = "Street address is required.")
    private String streetAddress;

    @NotBlank(message = "City, state and ZIP code are required.")
    private String cityStateZip;

    @NotBlank(message = "SSN is required.")
    @Pattern(regexp = "^(?!000|666)[0-8][0-9]{2}-(?!00)[0-9]{2}-(?!0000)[0-9]{4}$", message = "SSN format must be ###-##-####.")
    private String ssn;

    // Step 1(c)
    @NotNull(message = "Filing status is required.")
    private FilingStatus filingStatus = FilingStatus.SINGLE_OR_MFS;

    // Step 2(c): two jobs in total, or married filing jointly and the spouse also works
    private boolean multipleJobs;

    // Step 3
    @DecimalMin(value = "0", message = "Amount cannot be negative.")
    private BigDecimal qualifyingChildrenAmount;

    @DecimalMin(value = "0", message = "Amount cannot be negative.")
    private BigDecimal otherDependentsAmount;

    @DecimalMin(value = "0", message = "Amount cannot be negative.")
    private BigDecimal dependentsTotal;

    // Step 4
    @DecimalMin(value = "0", message = "Amount cannot be negative.")
    private BigDecimal otherIncome;

    @DecimalMin(value = "0", message = "Amount cannot be negative.")
    private BigDecimal deductions;

    @DecimalMin(value = "0", message = "Amount cannot be negative.")
    private BigDecimal extraWithholding;

    // "Exempt from withholding" box
    private boolean exempt;

    // Step 5: date the employee signed (ISO yyyy-MM-dd)
    private String signedDate;
}
