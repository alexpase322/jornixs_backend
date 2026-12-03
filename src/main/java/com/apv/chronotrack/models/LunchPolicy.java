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

/**
 * The lunch break a company takes off each work day, from a given date on.
 *
 * <p>Rules are kept as dated rows instead of one setting on the company so that changing the
 * rule does not rewrite the hours of days that were already worked and paid.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "lunch_policies")
public class LunchPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    /** First work day the rule applies to. */
    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    /** Minutes taken off each qualifying work day. 0 means no automatic deduction. */
    @Column(name = "lunch_minutes", nullable = false)
    private int lunchMinutes;

    /** The rule applies only to work days with at least this many minutes on site. */
    @Column(name = "min_shift_minutes", nullable = false)
    private int minShiftMinutes;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "created_by")
    private String createdBy;
}
