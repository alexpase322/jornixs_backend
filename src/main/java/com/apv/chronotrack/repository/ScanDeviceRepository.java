package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.ScanDevice;
import com.apv.chronotrack.models.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ScanDeviceRepository extends JpaRepository<ScanDevice, Long> {

    @Query("SELECT d FROM ScanDevice d JOIN FETCH d.user WHERE d.tokenHash = :tokenHash")
    Optional<ScanDevice> findByTokenHash(@Param("tokenHash") String tokenHash);

    @Query("SELECT d FROM ScanDevice d WHERE d.user = :user AND d.revokedAt IS NULL AND d.expiresAt > :now ORDER BY d.createdAt DESC, d.id DESC")
    List<ScanDevice> findActive(@Param("user") User user, @Param("now") LocalDateTime now);

    // Updates, not entity saves: a renewal must never undo a revocation made at the same time

    @Modifying
    @Query("UPDATE ScanDevice d SET d.lastUsedAt = :now, d.expiresAt = :expiresAt WHERE d.id = :id AND d.revokedAt IS NULL")
    void renew(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("expiresAt") LocalDateTime expiresAt);

    @Modifying
    @Query("UPDATE ScanDevice d SET d.revokedAt = :now WHERE d.id = :id AND d.revokedAt IS NULL")
    void revoke(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Modifying
    @Query("UPDATE ScanDevice d SET d.revokedAt = :now WHERE d.user = :user AND d.revokedAt IS NULL")
    void revokeAll(@Param("user") User user, @Param("now") LocalDateTime now);
}
