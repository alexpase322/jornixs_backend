package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayAdjustment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface PayAdjustmentRepository extends JpaRepository<PayAdjustment, Long> {

    @Query("SELECT a FROM PayAdjustment a JOIN FETCH a.user WHERE a.company = :company "
            + "AND a.date >= :start AND a.date <= :end ORDER BY a.date ASC, a.id ASC")
    List<PayAdjustment> findByCompanyAndDateBetween(@Param("company") Company company,
                                                   @Param("start") LocalDate start, @Param("end") LocalDate end);
}
