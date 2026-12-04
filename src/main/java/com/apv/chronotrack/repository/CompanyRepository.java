package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface CompanyRepository extends JpaRepository<Company, Long> {
    // Método para validar que el EIN de la empresa no esté ya registrado
    Optional<Company> findByEin(String ein);

    /** A company's ids in Stripe. */
    record StripeLink(Long companyId, String companyName, String customerId, String subscriptionId) {
    }

    @Query("SELECT new com.apv.chronotrack.repository.CompanyRepository$StripeLink(c.id, c.companyName, c.stripeCustomerId, c.stripeSubscriptionId) "
            + "FROM Company c WHERE c.stripeCustomerId = :customerId OR c.stripeSubscriptionId = :subscriptionId ORDER BY c.id")
    List<StripeLink> findStripeLinks(@Param("customerId") String customerId, @Param("subscriptionId") String subscriptionId);

    @Query("SELECT c.stripeCustomerId FROM Company c WHERE c.stripeCustomerId IS NOT NULL")
    Set<String> findStripeCustomerIds();

    boolean existsByIdAndSuspendedAtIsNotNull(Long id);

    // Locks the row until the transaction ends
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Company c WHERE c.id = :id")
    Optional<Company> findByIdForUpdate(@Param("id") Long id);
}