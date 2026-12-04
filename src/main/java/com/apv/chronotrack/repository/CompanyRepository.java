package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;

public interface CompanyRepository extends JpaRepository<Company, Long> {
    // Método para validar que el EIN de la empresa no esté ya registrado
    Optional<Company> findByEin(String ein);

    Optional<Company> findByStripeCustomerId(String stripeCustomerId);

    // Locks the row until the transaction ends
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Company c WHERE c.id = :id")
    Optional<Company> findByIdForUpdate(@Param("id") Long id);
}