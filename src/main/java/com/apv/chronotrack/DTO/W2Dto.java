package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

/** One employee's Form W-2 figures for a tax year, named by box. */
@Data
@Builder
public class W2Dto {
    private Long workerId;
    private String employeeName;
    // Last four digits only; the full number is printed on the form itself
    private String ssnLast4;
    private boolean hasW4;

    private BigDecimal box1Wages;
    private BigDecimal box2FederalIncomeTax;
    private BigDecimal box3SocialSecurityWages;
    private BigDecimal box4SocialSecurityTax;
    private BigDecimal box5MedicareWages;
    private BigDecimal box6MedicareTax;
    // Box 12 code TT: qualified overtime compensation (the "half" of time-and-a-half)
    private BigDecimal box12QualifiedOvertime;
}
