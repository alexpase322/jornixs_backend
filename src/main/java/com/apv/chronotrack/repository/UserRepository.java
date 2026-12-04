package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    // Spring Data JPA creará automáticamente la consulta para buscar un usuario por su email.
    Optional<User> findByEmail(String email);
    Optional<User> findByRegistrationToken(String token);
    // Cuenta el total de trabajadores de una compañía
    long countByCompany(Company company);

    // Encuentra todos los trabajadores de una compañía
    List<User> findByCompany(Company company);

    // Busca usuarios por Compañía Y cuyo campo accountActive sea 'true'
    List<User> findByCompanyAndAccountActiveTrue(Company company);

    List<User> findByCompanyAndAccountActiveFalse(Company company);

    Optional<User> findByPasswordResetToken(String token);

    long countByCompanyAndRole_RoleName(Company company, RoleName roleName);

    long countByCompany_IdAndRole_RoleNameAndAccountActiveTrue(Long companyId, RoleName roleName);

    // First administrator of a company who can sign in
    Optional<User> findFirstByCompany_IdAndRole_RoleNameAndAccountActiveTrueOrderByIdAsc(Long companyId, RoleName roleName);

    // An update, not an entity save: signing in must not overwrite anything else
    @Transactional
    @Modifying
    @Query("UPDATE User u SET u.lastLoginAt = :now WHERE u.id = :id")
    void recordLogin(@Param("id") Long id, @Param("now") LocalDateTime now);

    // Locks the row until the transaction ends
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);
}
