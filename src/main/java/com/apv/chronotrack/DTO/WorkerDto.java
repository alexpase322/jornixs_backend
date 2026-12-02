package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.WorkerType;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;

@Data
@Builder
public class WorkerDto {
    private Long id;
    private String fullName;
    private String email;
    private BigDecimal hourlyRate;
    private boolean isActive;
    private Long workLocationId;
    private String workLocationName;
    private WorkerType workerType;
    // W-2 employees only: whether a Form W-4 is on file
    private boolean hasW4;
}