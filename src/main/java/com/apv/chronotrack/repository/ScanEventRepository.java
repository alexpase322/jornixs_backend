package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.ScanEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ScanEventRepository extends JpaRepository<ScanEvent, Long> {

    Optional<ScanEvent> findByUserIdAndScanId(Long userId, String scanId);

    Optional<ScanEvent> findFirstByUserIdAndTimeLogIdAndOutcomeOrderByIdAsc(Long userId, Long timeLogId, String outcome);
}
