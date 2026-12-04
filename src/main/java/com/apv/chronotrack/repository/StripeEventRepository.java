package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.StripeEvent;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface StripeEventRepository extends JpaRepository<StripeEvent, Long> {

    @Query("SELECT e.id FROM StripeEvent e WHERE e.eventId = :eventId")
    Optional<Long> findIdByEventId(@Param("eventId") String eventId);

    /**
     * Locks the event until the transaction ends.
     *
     * @return 0 when it was already processed, maybe by another delivery at the same time
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE StripeEvent e SET e.attempts = e.attempts + 1 WHERE e.id = :id AND e.status <> 'PROCESSED'")
    int startAttempt(@Param("id") Long id);

    /** Events of a subscription that came after one, and were understood. Nothing comes after its end. */
    @Query("SELECT COUNT(e.id) FROM StripeEvent e WHERE e.objectId = :subscriptionId AND e.type IN ('customer.subscription.updated', 'customer.subscription.deleted') "
            + "AND e.status <> 'FAILED' AND e.eventId <> :eventId AND (e.stripeCreatedAt > :createdAt OR e.type = 'customer.subscription.deleted')")
    long countLaterOfSubscription(@Param("subscriptionId") String subscriptionId, @Param("eventId") String eventId,
                                  @Param("createdAt") LocalDateTime createdAt);

    /** Updates of a subscription in the same second as one, and understood: which came first is not known. */
    @Query("SELECT COUNT(e.id) FROM StripeEvent e WHERE e.objectId = :subscriptionId AND e.type = 'customer.subscription.updated' "
            + "AND e.status <> 'FAILED' AND e.eventId <> :eventId AND e.stripeCreatedAt = :createdAt")
    long countSameTimeOfSubscription(@Param("subscriptionId") String subscriptionId, @Param("eventId") String eventId,
                                     @Param("createdAt") LocalDateTime createdAt);

    @Query("SELECT COUNT(e.id) FROM StripeEvent e WHERE e.type = 'checkout.session.completed' AND LOWER(e.email) = LOWER(:email) "
            + "AND e.status = 'PROCESSED' AND e.eventId <> :eventId AND e.stripeCreatedAt > :createdAt")
    long countLaterCheckouts(@Param("email") String email, @Param("eventId") String eventId, @Param("createdAt") LocalDateTime createdAt);

    /** @param status or "ALL" */
    @Query("SELECT e FROM StripeEvent e WHERE (:status = 'ALL' OR e.status = :status) ORDER BY e.receivedAt DESC, e.id DESC")
    Page<StripeEvent> search(@Param("status") String status, Pageable page);

    long countByStatus(String status);

    @Query("SELECT MAX(e.receivedAt) FROM StripeEvent e")
    Optional<LocalDateTime> lastReceivedAt();
}
