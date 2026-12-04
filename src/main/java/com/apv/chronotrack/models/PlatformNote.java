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

/** A private note of the platform owner about a company. The company never sees it. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "platform_notes", indexes = @Index(name = "ix_platform_notes_company", columnList = "company_id"))
public class PlatformNote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "company_id", nullable = false)
    private Long companyId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime at;

    @Column(name = "admin_email", nullable = false)
    private String adminEmail;

    @Column(name = "text", nullable = false, columnDefinition = "TEXT")
    private String text;
}
