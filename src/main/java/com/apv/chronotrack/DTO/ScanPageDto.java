package com.apv.chronotrack.DTO;

/** What the phone shows before anything is recorded. */
public record ScanPageDto(String workplaceName, String companyName, boolean signedIn, String workerName, String timeZone) {
}
