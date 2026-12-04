package com.apv.chronotrack.models;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Data
@NoArgsConstructor
@Entity
@Table(name = "registration_invitations")
public class RegistrationInvitation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false)
    private String email;

    @Column(unique = true, nullable = false)
    private String token;

    @Column(nullable = false)
    private LocalDateTime expiryDate;

    private String planId;

    private String StripeSubscriptionId;

    private String StripeCustomerId;

    // Copied to the company when it registers; null for a paid invitation
    @Column(name = "free_access_until")
    private LocalDate freeAccessUntil;

    // UTC. Null on invitations sent before this column existed
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now(ZoneOffset.UTC);

}
