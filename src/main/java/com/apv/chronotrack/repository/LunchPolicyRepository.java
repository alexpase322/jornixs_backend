package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.LunchPolicy;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface LunchPolicyRepository extends JpaRepository<LunchPolicy, Long> {

    List<LunchPolicy> findByCompanyOrderByEffectiveFromAscIdAsc(Company company);

    Optional<LunchPolicy> findByCompanyAndEffectiveFrom(Company company, LocalDate effectiveFrom);
}
