package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface TimeAlertRepository extends JpaRepository<TimeAlert, Long> {

    @Query("SELECT a FROM TimeAlert a JOIN FETCH a.user WHERE a.company = :company AND a.resolvedAt IS NULL "
            + "AND a.createdAt <= :now ORDER BY a.createdAt DESC, a.id DESC")
    List<TimeAlert> findOpen(@Param("company") Company company, @Param("now") LocalDateTime now);

    Optional<TimeAlert> findFirstByTimeLogIdAndTypeAndResolvedAtIsNull(Long timeLogId, String type);

    Optional<TimeAlert> findFirstByUserAndTypeAndDateAndTimeLogIdIsNullAndResolvedAtIsNull(User user, String type, LocalDate date);

    @Query("SELECT a FROM TimeAlert a JOIN FETCH a.user WHERE a.company = :company AND a.resolvedAt IS NULL "
            + "AND a.type IN :types AND a.date >= :start AND a.date <= :end")
    List<TimeAlert> findOpenOfTypes(@Param("company") Company company, @Param("types") Collection<String> types,
                                    @Param("start") LocalDate start, @Param("end") LocalDate end);
}
