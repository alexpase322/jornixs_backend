package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.WorkerType;

/** What the public registration screen needs to know about a pending invitation. */
public record RegistrationInfoDto(String email, String companyName, WorkerType workerType) {
}
