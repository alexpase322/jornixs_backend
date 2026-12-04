package com.apv.chronotrack.DTO;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Builder
public class TimeAlertDto {
    // Null for alerts computed from the data (an open shift nobody closed)
    private Long id;
    private String type;
    private Long workerId;
    private String workerName;
    private String workplaceName;
    private LocalDate date;
    private LocalDateTime createdAt;
    private String detail;
    private boolean resolvable;
}
