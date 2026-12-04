package com.apv.chronotrack.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.LocalDateTime;

/**
 * Evidence of every scan step: rows are only added, never changed. A clock-in carries its position;
 * any other recorded event without a LOCATION row is one whose phone never reported where it was (alert NO_LOCATION). Plain ids, no foreign keys.
 */
@Getter
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Immutable
@Entity
@Table(name = "scan_events",
        uniqueConstraints = @UniqueConstraint(name = "uk_scan_events_worker_scan", columnNames = {"user_id", "scan_id"}),
        indexes = @Index(name = "ix_scan_events_time_log", columnList = "time_log_id"))
public class ScanEvent {

    public static final String RECORDED = "RECORDED";
    public static final String FIXED = "FIXED";
    public static final String ALREADY_RECORDED = "ALREADY_RECORDED";
    public static final String CHOOSE = "CHOOSE";
    public static final String STATE_CHANGED = "STATE_CHANGED";
    public static final String LOCATION = "LOCATION";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "company_id", nullable = false)
    private Long companyId;

    @Column(name = "device_id", nullable = false)
    private Long deviceId;

    // The workplace of the sign that was scanned
    @Column(name = "work_location_id", nullable = false)
    private Long workLocationId;

    @Column(name = "work_location_name")
    private String workLocationName;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    // Client id of the step; null for LOCATION rows
    @Column(name = "scan_id", length = 36)
    private String scanId;

    // What was asked for: SCAN, PUNCH <action>, FIX <action> <time log>
    @Column(name = "step", length = 80)
    private String step;

    @Column(name = "outcome", nullable = false, length = 40)
    private String outcome;

    @Column(name = "time_log_id")
    private Long timeLogId;

    @Column(name = "event_type", length = 30)
    private String eventType;

    @Column(name = "event_timestamp")
    private LocalDateTime eventTimestamp;

    @Column(name = "latitude")
    private Double latitude;

    @Column(name = "longitude")
    private Double longitude;

    @Column(name = "accuracy_meters")
    private Double accuracyMeters;

    @Column(name = "distance_meters")
    private Double distanceMeters;

    // JSON of the first answer, given again when the step is repeated
    @Column(name = "answer", columnDefinition = "TEXT")
    private String answer;
}
