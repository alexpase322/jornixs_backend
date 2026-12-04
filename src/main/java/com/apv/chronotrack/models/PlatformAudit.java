package com.apv.chronotrack.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Something done, or refused, in the platform panel. Only ever added. Plain ids and names (no
 * foreign keys), so a row outlives what it is about.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "platform_audit", indexes = {
        @Index(name = "ix_platform_audit_created_at", columnList = "created_at"),
        @Index(name = "ix_platform_audit_company", columnList = "company_id")
})
public class PlatformAudit {

    public static final int TEXT_LENGTH = 255;
    public static final int REASON_LENGTH = 300;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // "at" is a word of SQL
    @Column(name = "created_at", nullable = false)
    private LocalDateTime at;

    @Column(name = "admin_email", nullable = false)
    private String adminEmail;

    @Column(name = "action", nullable = false, length = 60)
    private String action;

    @Column(name = "company_id")
    private Long companyId;

    @Column(name = "company_name")
    private String companyName;

    @Column(name = "target")
    private String target;

    @Column(name = "reason", length = REASON_LENGTH)
    private String reason;

    @Column(name = "details", columnDefinition = "TEXT")
    private String details;

    @Column(name = "ip", length = 100)
    private String ip;
}
