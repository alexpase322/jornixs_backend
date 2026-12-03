package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/** The lunch rule in force today (null when there is none) and every rule the company has set. */
@Data
@Builder
public class LunchSettingsDto {
    private LunchPolicyDto current;
    private List<LunchPolicyDto> history;
}
