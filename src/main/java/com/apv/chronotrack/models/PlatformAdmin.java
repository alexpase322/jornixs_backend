package com.apv.chronotrack.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Someone who runs Jornixs and may use the platform panel. Not a user of any company. The e-mails
 * come from the server's settings; a row whose e-mail is no longer there is good for nothing.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "platform_admins")
public class PlatformAdmin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Lower case
    @Column(name = "email", nullable = false, unique = true)
    private String email;

    // Null until the first password is chosen
    @Column(name = "password_hash")
    private String passwordHash;

    // Encrypted. Null until the second step is set up
    @Column(name = "totp_secret_enc")
    private String totpSecretEnc;

    @Column(name = "totp_confirmed_at")
    private LocalDateTime totpConfirmedAt;

    // Last 30-second step whose code was used; that code and older ones are refused
    @Column(name = "totp_last_step")
    private Long totpLastStep;

    // SHA-256 of the recovery codes not used yet, one per line
    @Column(name = "recovery_hashes", columnDefinition = "TEXT")
    private String recoveryHashes;

    // SHA-256 of the token in the last password link; the token itself is never stored
    @Column(name = "password_token_hash", length = 64)
    private String passwordTokenHash;

    @Column(name = "password_token_expires_at")
    private LocalDateTime passwordTokenExpiresAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "last_login_at")
    private LocalDateTime lastLoginAt;
}
