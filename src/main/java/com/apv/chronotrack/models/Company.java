package com.apv.chronotrack.models;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonManagedReference;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;


@Data
@NoArgsConstructor
@Entity
@DynamicUpdate // only what changed is written: a save from elsewhere must not undo a suspension
@Table(name = "companies")
public class Company {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "company_name", nullable = false)
    private String companyName;

    @Column(name = "address")
    private String address;

    @Column(name = "phone_number")
    private String phoneNumber;

    @Column(name = "ein", unique = true)
    private String ein;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    // Relación: Una Compañía tiene muchos Usuarios
    @OneToMany(mappedBy = "company", cascade = CascadeType.ALL, orphanRemoval = true)
    @JsonManagedReference("company-users") // <-- AÑADIR
    private List<User> users;

    @Column(name = "work_latitude")
    private Double workLatitude;

    @Column(name = "work_longitude")
    private Double workLongitude;

    // Radio en metros para la cerca virtual
    @Column(name = "geofence_radius_meters")
    private Double geofenceRadiusMeters;

    private String subscriptionPlan;

    private String stripeCustomerId; // ID del cliente en Stripe
    private String stripeSubscriptionId; // ID de la suscripción activa

    @Column(name = "plan_price_id")
    private String planPriceId;

    @Enumerated(EnumType.STRING)
    private SubscriptionStatus subscriptionStatus;

    @Column(name = "logo_url")
    private String logoUrl;

    // IANA time zone of the company's days and weeks. Null keeps UTC days.
    @Column(name = "time_zone", length = 64)
    private String timeZone;

    // UTC moment a time zone was first saved. Events before it keep their UTC day.
    @Column(name = "time_zone_since")
    private LocalDateTime timeZoneSince;

    // --- W-2 payroll settings (all optional until the company starts running W-2 payroll) ---

    @Enumerated(EnumType.STRING)
    @Column(name = "pay_frequency")
    private PayFrequency payFrequency;

    // Two-letter state where the employees work (Form 940 line 1a)
    @Column(name = "state_code", length = 2)
    private String stateCode;

    // State unemployment (reemployment) tax account number
    @Column(name = "state_employer_id")
    private String stateEmployerId;

    // State unemployment tax rate as a percentage, e.g. 2.7000 means 2.7%
    @Column(name = "suta_rate", precision = 7, scale = 4)
    private BigDecimal sutaRate;

    // State unemployment taxable wage base per employee per year
    @Column(name = "suta_wage_base", precision = 12, scale = 2)
    private BigDecimal sutaWageBase;

    // --- Set from the platform panel only ---

    // UTC. While set, the company's administrators cannot sign in; its workers still can
    @JsonIgnore
    @Column(name = "suspended_at")
    private LocalDateTime suspendedAt;

    @JsonIgnore
    @Column(name = "suspended_reason", length = 300)
    private String suspendedReason;

    // Last day (the company's own) the company may be used without an active Stripe subscription
    @JsonIgnore
    @Column(name = "free_access_until")
    private LocalDate freeAccessUntil;

    @JsonIgnore
    public PayFrequency getEffectivePayFrequency() {
        return payFrequency != null ? payFrequency : PayFrequency.WEEKLY;
    }
}
