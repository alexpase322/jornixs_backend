package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.PunchAction;
import com.apv.chronotrack.models.PunchFix;

/** Bodies of the scan endpoints. */
public final class ScanRequests {

    private ScanRequests() {
    }

    /** Where the phone is. Needed to clock in. */
    public record Position(Double latitude, Double longitude, Double accuracy) {
    }

    public record Scan(String scanId, Position position) {
    }

    public record Punch(String scanId, PunchAction action, Position position) {
    }

    public record Fix(String scanId, Long timeLogId, PunchFix action) {
    }

    public record Location(Long timeLogId, Double latitude, Double longitude, Double accuracy, Boolean denied) {
        public Position position() {
            return new Position(latitude, longitude, accuracy);
        }
    }
}
