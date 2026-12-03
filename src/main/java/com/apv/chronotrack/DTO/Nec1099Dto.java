package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** One contractor's figures for Form 1099-NEC, as calculated from their timesheets. */
@Data
@Builder
public class Nec1099Dto {

    private Long workerId;
    private String recipientName;
    private boolean active;

    /** Last four digits of the TIN from the W-9; null when the W-9 has none. */
    private String tinLast4;
    /** "SSN" or "EIN"; null when there is no TIN. */
    private String tinType;
    /** Federal tax classification the contractor chose on the W-9. */
    private String taxClassification;
    private boolean hasAddress;

    /**
     * Gross pay of approved timesheets for work weeks ending in the year, at the contractor's
     * current hourly rate. The starting point for box 1a; the administrator can correct it.
     */
    private BigDecimal timesheetCompensation;
    /** Other income (tips, bonus) entered for the contractor with a date in the year. */
    private BigDecimal otherIncome;
    /** Timesheets plus other income: what Jornixs proposes for box 1a. */
    private BigDecimal proposedCompensation;
    /** The "half" of time-and-a-half included in the amount above. Shown for reference. */
    private BigDecimal overtimePremium;
    private int approvedWeeks;

    /** Weeks with hours whose timesheet is not approved. They are left out of the amount. */
    private int unapprovedWeeks;
    private BigDecimal unapprovedCompensation;

    /** True when the proposed amount reaches the year's reporting threshold. */
    private boolean reportable;

    private List<String> notes;
}
