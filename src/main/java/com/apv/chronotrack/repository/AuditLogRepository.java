package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    // A row of the log without loading its user and company
    record Row(Long id, LocalDateTime timestamp, String actor, String action, Long companyId, String companyName,
               String targetEntity, Long targetEntityId, String details) {
    }

    String ROW = "SELECT new com.apv.chronotrack.repository.AuditLogRepository$Row(a.id, a.timestamp, u.email, a.action, c.id, "
            + "c.companyName, a.targetEntity, a.targetEntityId, a.details) FROM AuditLog a JOIN a.company c LEFT JOIN a.user u ";

    // Company -1 is all of them
    @Query(value = ROW + "WHERE (:companyId = -1L OR c.id = :companyId) AND a.timestamp >= :from AND a.timestamp < :to "
            + "ORDER BY a.timestamp DESC, a.id DESC",
            countQuery = "SELECT COUNT(a.id) FROM AuditLog a WHERE (:companyId = -1L OR a.company.id = :companyId) "
                    + "AND a.timestamp >= :from AND a.timestamp < :to")
    Page<Row> search(@Param("companyId") long companyId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to, Pageable page);

    @Query(ROW + "WHERE a.action IN :actions ORDER BY a.timestamp DESC, a.id DESC")
    List<Row> latest(@Param("actions") Collection<String> actions, Pageable page);
}
