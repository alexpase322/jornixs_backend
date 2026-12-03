package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** Form 1099-NEC figures for every 1099 contractor of a company in one calendar year. */
@Data
@Builder
public class Nec1099ReportDto {

    private int year;

    /** A Form 1099-NEC is required from this amount of nonemployee compensation on. */
    private BigDecimal threshold;

    /** False when the official IRS form for the year is not bundled with Jornixs. */
    private boolean officialFormAvailable;

    private List<Nec1099Dto> contractors;
    private List<String> notes;
}
