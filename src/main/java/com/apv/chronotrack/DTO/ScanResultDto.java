package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.PunchAction;
import com.apv.chronotrack.models.PunchFix;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScanResultDto {

    public enum Status { RECORDED, ALREADY_RECORDED, CHOOSE }

    private Status status;
    private String workerName;
    private String workplaceName;
    private String timeZone;
    private Long timeLogId;
    private EventType eventType;
    private LocalDateTime timestamp;
    // Only for CHOOSE, most likely first
    private List<PunchAction> choices;
    private List<PunchFix> fixes;
    // When a lunch just ended
    private Long lunchMinutes;
    // Paid minutes, when a shift just ended
    private Long shiftMinutes;
    private String notice;
}
