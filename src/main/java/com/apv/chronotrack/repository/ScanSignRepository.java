package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.ScanSign;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ScanSignRepository extends JpaRepository<ScanSign, Long> {

    Optional<ScanSign> findByTokenAndRevokedAtIsNull(String token);

    List<ScanSign> findByWorkLocationIdAndRevokedAtIsNullOrderByIdAsc(Long workLocationId);
}
