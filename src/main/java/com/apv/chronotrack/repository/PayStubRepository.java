package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayStub;
import com.apv.chronotrack.models.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface PayStubRepository extends JpaRepository<PayStub, Long> {

    List<PayStub> findByUserOrderByPayDateDescIdDesc(User user);

    List<PayStub> findByUserAndTaxYear(User user, int taxYear);

    @Query("SELECT s FROM PayStub s JOIN FETCH s.run r JOIN FETCH s.user WHERE r.company = :company AND s.taxYear = :year ORDER BY s.payDate, s.id")
    List<PayStub> findByCompanyAndTaxYear(@Param("company") Company company, @Param("year") int year);

    @Query("SELECT s FROM PayStub s JOIN FETCH s.run r JOIN FETCH s.user WHERE r.company = :company AND s.payDate BETWEEN :start AND :end ORDER BY s.payDate, s.id")
    List<PayStub> findByCompanyAndPayDateBetween(@Param("company") Company company, @Param("start") LocalDate start, @Param("end") LocalDate end);
}
