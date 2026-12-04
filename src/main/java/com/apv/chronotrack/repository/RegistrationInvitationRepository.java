package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.RegistrationInvitation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface RegistrationInvitationRepository extends JpaRepository<RegistrationInvitation, Long> {
    Optional<RegistrationInvitation> findByToken(String token);

    /** Locked until the transaction ends. Newest first. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM RegistrationInvitation i WHERE LOWER(i.email) = LOWER(:email) ORDER BY i.id DESC")
    List<RegistrationInvitation> findByEmailForUpdate(@Param("email") String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM RegistrationInvitation i WHERE i.id = :id")
    Optional<RegistrationInvitation> findByIdForUpdate(@Param("id") Long id);

    @Query("SELECT i FROM RegistrationInvitation i WHERE i.StripeSubscriptionId = :subscriptionId")
    List<RegistrationInvitation> findBySubscription(@Param("subscriptionId") String subscriptionId);

    @Query("SELECT COUNT(i.id) FROM RegistrationInvitation i WHERE i.StripeCustomerId = :customerId")
    long countByCustomer(@Param("customerId") String customerId);

    @Query("SELECT i.StripeCustomerId FROM RegistrationInvitation i WHERE i.StripeCustomerId IS NOT NULL")
    Set<String> findStripeCustomerIds();

    // Paid ones have a Stripe subscription
    @Query("SELECT COUNT(i.id) FROM RegistrationInvitation i WHERE i.expiryDate < :now AND i.StripeSubscriptionId IS NOT NULL")
    long countExpiredPaid(@Param("now") LocalDateTime now);

    long countByExpiryDateBefore(LocalDateTime now);
}