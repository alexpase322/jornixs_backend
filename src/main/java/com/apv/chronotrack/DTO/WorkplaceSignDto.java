package com.apv.chronotrack.DTO;

import java.time.LocalDateTime;

/** The scan sign of a workplace. The url is null until a sign is created. */
public record WorkplaceSignDto(String url, LocalDateTime createdAt, String timeZone) {
}
