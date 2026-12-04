package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.PlatformAudit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface PlatformAuditRepository extends JpaRepository<PlatformAudit, Long> {

    // Company -1 is all of them, and what is about none
    @Query(value = "SELECT a FROM PlatformAudit a WHERE (:companyId = -1L OR a.companyId = :companyId) AND a.at >= :from AND a.at < :to "
            + "ORDER BY a.at DESC, a.id DESC",
            countQuery = "SELECT COUNT(a.id) FROM PlatformAudit a WHERE (:companyId = -1L OR a.companyId = :companyId) AND a.at >= :from AND a.at < :to")
    Page<PlatformAudit> search(@Param("companyId") long companyId, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to, Pageable page);

    List<PlatformAudit> findTop20ByCompanyIdOrderByAtDescIdDesc(Long companyId);

    List<PlatformAudit> findTop20ByCompanyIdIsNotNullOrderByAtDescIdDesc();
}
