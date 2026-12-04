package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.PlatformSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface PlatformSessionRepository extends JpaRepository<PlatformSession, Long> {

    Optional<PlatformSession> findByTokenHash(String tokenHash);

    @Query("""
            SELECT s FROM PlatformSession s WHERE s.adminId = :adminId AND s.revokedAt IS NULL
            AND s.expiresAt > :now AND s.lastUsedAt > :idleSince ORDER BY s.lastUsedAt DESC, s.id DESC""")
    List<PlatformSession> findOpen(@Param("adminId") Long adminId, @Param("now") LocalDateTime now, @Param("idleSince") LocalDateTime idleSince);

    // Updates, not entity saves: using a session must never undo a revocation made at the same time

    @Modifying
    @Query("UPDATE PlatformSession s SET s.lastUsedAt = :now WHERE s.id = :id AND s.revokedAt IS NULL")
    void touch(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Modifying
    @Query("UPDATE PlatformSession s SET s.revokedAt = :now WHERE s.id = :id AND s.adminId = :adminId AND s.revokedAt IS NULL")
    int revoke(@Param("id") Long id, @Param("adminId") Long adminId, @Param("now") LocalDateTime now);

    @Modifying
    @Query("UPDATE PlatformSession s SET s.revokedAt = :now WHERE s.adminId = :adminId AND s.revokedAt IS NULL")
    void revokeAll(@Param("adminId") Long adminId, @Param("now") LocalDateTime now);
}
