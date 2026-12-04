package com.apv.chronotrack.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Something in a worker's time records an administrator should look at. Open until resolved. */
@Data
@NoArgsConstructor
@Entity
@Table(name = "time_alerts")
public class TimeAlert {

    public static final String MISSING_CLOCK_OUT = "MISSING_CLOCK_OUT";
    public static final String MISSING_CLOCK_IN = "MISSING_CLOCK_IN";
    public static final String MISSING_LUNCH_END = "MISSING_LUNCH_END";
    public static final String OUTSIDE_AREA = "OUTSIDE_AREA";
    public static final String NO_LOCATION = "NO_LOCATION";
    public static final String OTHER_WORKPLACE = "OTHER_WORKPLACE";
    public static final String LOCKED_WEEK = "LOCKED_WEEK";
    public static final String SHARED_PHONE = "SHARED_PHONE";
    public static final String WORKER_EDIT = "WORKER_EDIT";

    public static final int DETAIL_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    // Plain text, not an enum: new types must not need a database change
    @Column(name = "alert_type", nullable = false, length = 40)
    private String type;

    // Plain id (no foreign key) so a time log can still be deleted
    @Column(name = "time_log_id")
    private Long timeLogId;

    @Column(name = "work_location_name")
    private String workLocationName;

    // Local day of the shift the alert is about
    @Column(name = "alert_date", nullable = false)
    private LocalDate date;

    @Column(name = "detail", length = DETAIL_LENGTH)
    private String detail;

    // When it shows on the list; in the future while it can still be withdrawn
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @Column(name = "resolved_by")
    private String resolvedBy;
}
