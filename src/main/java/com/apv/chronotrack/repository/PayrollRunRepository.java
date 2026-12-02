package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayrollRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface PayrollRunRepository extends JpaRepository<PayrollRun, Long> {

    List<PayrollRun> findByCompanyOrderByPayDateDescIdDesc(Company company);

    Optional<PayrollRun> findTopByCompanyOrderByPayDateDescIdDesc(Company company);

    @Query("SELECT COUNT(r) FROM PayrollRun r WHERE r.company = :company AND r.periodStart <= :end AND r.periodEnd >= :start")
    long countOverlapping(@Param("company") Company company, @Param("start") LocalDate start, @Param("end") LocalDate end);
}
