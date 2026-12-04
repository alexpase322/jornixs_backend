package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.PlatformAdmin;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PlatformAdminRepository extends JpaRepository<PlatformAdmin, Long> {

    Optional<PlatformAdmin> findByEmail(String email);

    // Locked until the transaction ends, so a code or a link is never used twice at the same time
    // and nothing saved meanwhile is written over

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM PlatformAdmin a WHERE a.id = :id")
    Optional<PlatformAdmin> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM PlatformAdmin a WHERE a.email = :email")
    Optional<PlatformAdmin> findByEmailForUpdate(@Param("email") String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM PlatformAdmin a WHERE a.passwordTokenHash = :hash")
    Optional<PlatformAdmin> findByPasswordTokenHashForUpdate(@Param("hash") String hash);
}
