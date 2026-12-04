package com.apv.chronotrack.DTO;

import java.time.LocalDateTime;

/** A phone that records a worker's time by scanning. */
public record LinkedPhoneDto(Long id, String label, LocalDateTime createdAt, LocalDateTime lastUsedAt) {
}
