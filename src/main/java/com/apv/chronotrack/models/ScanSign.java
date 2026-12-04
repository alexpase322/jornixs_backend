package com.apv.chronotrack.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * The link printed on a workplace's sign (QR and NFC). A workplace has at most one that is not
 * revoked. Plain ids, no foreign keys, so a workplace can still be deleted.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "scan_signs")
public class ScanSign {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ToString.Exclude
    @Column(name = "token", nullable = false, unique = true, length = 40)
    private String token;

    @Column(name = "company_id", nullable = false)
    private Long companyId;

    @Column(name = "work_location_id", nullable = false)
    private Long workLocationId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;
}
