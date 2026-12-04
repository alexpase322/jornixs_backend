package com.apv.chronotrack.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** An event Stripe sent, and what became of it. The payload is not kept; it is read again from Stripe. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "stripe_events", indexes = {
        @Index(name = "ix_stripe_events_received_at", columnList = "received_at"),
        @Index(name = "ix_stripe_events_status", columnList = "status"),
        @Index(name = "ix_stripe_events_object_id", columnList = "object_id")
})
public class StripeEvent {

    // Plain text, not an enum: a new status must not need a database change
    public static final String PROCESSED = "PROCESSED";
    public static final String IGNORED = "IGNORED";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, unique = true)
    private String eventId;

    @Column(name = "type", nullable = false, length = 100)
    private String type;

    @Column(name = "object_id")
    private String objectId;

    @Column(name = "customer_id")
    private String customerId;

    @Column(name = "email")
    private String email;

    @Column(name = "stripe_created_at")
    private LocalDateTime stripeCreatedAt;

    @Column(name = "received_at", nullable = false)
    private LocalDateTime receivedAt;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    // Why it failed or was ignored
    @Column(name = "error", columnDefinition = "TEXT")
    private String error;

    @Column(name = "attempts", nullable = false)
    private int attempts;
}
