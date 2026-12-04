package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkerType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Set;

/** People of every company. The tokens and tax forms in their rows are never read. */
public interface PlatformUserQueries extends Repository<User, Long> {

    String FILTER = "FROM User u JOIN u.company c JOIN u.role r "
            + "WHERE (LOWER(u.email) LIKE :q ESCAPE '!' OR LOWER(COALESCE(u.fullName, '')) LIKE :q ESCAPE '!' OR LOWER(c.companyName) LIKE :q ESCAPE '!') "
            + "AND (:companyId = -1L OR c.id = :companyId) AND r.roleName IN :roles "
            + "AND (:status = 'ALL' OR (:status = 'ACTIVE' AND u.accountActive = true) "
            + "OR (:status = 'INVITED' AND u.accountActive = false AND u.registrationToken IS NOT NULL) "
            + "OR (:status = 'DEACTIVATED' AND u.accountActive = false AND u.registrationToken IS NULL))";

    record Row(Long id, String fullName, String email, RoleName role, String status, WorkerType workerType,
               LocalDateTime createdAt, LocalDateTime lastLoginAt, Long companyId, String companyName) {
    }

    @Query(value = "SELECT new com.apv.chronotrack.platform.PlatformUserQueries$Row(u.id, u.fullName, u.email, r.roleName, "
            + "CASE WHEN u.accountActive = true THEN 'ACTIVE' WHEN u.registrationToken IS NOT NULL THEN 'INVITED' ELSE 'DEACTIVATED' END, "
            + "u.workerType, u.createdAt, u.lastLoginAt, c.id, c.companyName) " + FILTER + " ORDER BY LOWER(u.email), u.id",
            countQuery = "SELECT COUNT(u.id) " + FILTER)
    Page<Row> search(@Param("q") String q, @Param("companyId") long companyId, @Param("roles") Collection<RoleName> roles,
                     @Param("status") String status, Pageable page);

    /** Those of these (in lower case) that somebody has. */
    @Query("SELECT LOWER(u.email) FROM User u WHERE LOWER(u.email) IN :emails")
    Set<String> emailsInUse(@Param("emails") Collection<String> emails);

    @Query("SELECT COUNT(u.id) FROM User u WHERE LOWER(u.email) = :email AND u.id <> :id")
    long countOtherWithEmail(@Param("email") String email, @Param("id") long id);
}
