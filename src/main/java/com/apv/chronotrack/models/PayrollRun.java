package com.apv.chronotrack.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * One W-2 payroll: a pay period, a pay date and one pay stub per employee paid.
 * A run is stored only once the administrator finalizes it; previews are never saved.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "payroll_runs")
public class PayrollRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    @Column(name = "period_start", nullable = false)
    private LocalDate periodStart;

    @Column(name = "period_end", nullable = false)
    private LocalDate periodEnd;

    // The date wages are paid. Taxes belong to the quarter and year of this date.
    @Column(name = "pay_date", nullable = false)
    private LocalDate payDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "pay_frequency", nullable = false)
    private PayFrequency payFrequency;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "created_by")
    private String createdBy;

    // Set when the payroll was run for one workplace only; null when it covers every workplace
    @Column(name = "work_location_id")
    private Long workLocationId;

    @Column(name = "work_location_name")
    private String workLocationName;

    @OneToMany(mappedBy = "run", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("employeeName ASC")
    private List<PayStub> stubs = new ArrayList<>();
}
