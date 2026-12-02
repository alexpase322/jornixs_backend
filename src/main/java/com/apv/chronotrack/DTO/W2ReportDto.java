package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/** Every Form W-2 of a tax year plus the totals that go on Form W-3. */
@Data
@Builder
public class W2ReportDto {
    private int year;
    private boolean officialFormAvailable;
    private List<W2Dto> employees;
    // Sum of every box across all employees (Form W-3)
    private W2Dto totals;
    private List<String> notes;
}
