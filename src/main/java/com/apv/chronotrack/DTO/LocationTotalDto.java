package com.apv.chronotrack.DTO;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;

/** Hours and gross pay of one workplace over a report period. */
@Data
public class LocationTotalDto {

    /** Null for work that belongs to no workplace. */
    private Long workLocationId;
    private String workLocationName;
    private double totalHours = 0.0;
    private BigDecimal totalPay = BigDecimal.ZERO;

    @JsonIgnore
    private Set<Long> workerIds = new HashSet<>();

    public LocationTotalDto(Long workLocationId, String workLocationName) {
        this.workLocationId = workLocationId;
        this.workLocationName = workLocationName;
    }

    public void add(Long workerId, double hours, BigDecimal pay) {
        workerIds.add(workerId);
        totalHours = Math.round((totalHours + hours) * 100.0) / 100.0;
        totalPay = totalPay.add(pay);
    }

    /** Workers with at least one work week at this workplace. */
    public int getWorkers() {
        return workerIds.size();
    }
}
