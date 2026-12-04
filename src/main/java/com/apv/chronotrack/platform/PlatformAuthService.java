package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.PlatformAdmin;
import com.apv.chronotrack.models.PlatformSession;
import com.apv.chronotrack.repository.PlatformAdminRepository;
import com.apv.chronotrack.service.EmailService;
import com.apv.chronotrack.service.ScanSignFileService;
import com.apv.chronotrack.utils.ScanTokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Signing in to the platform panel: password, then the code of the authenticator app (or a recovery
 * code). Every password failure looks the same from outside, whether the e-mail exists or not.
 */
@Service
public class PlatformAuthService {

    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final Duration PASSWORD_LINK_LIFETIME = Duration.ofMinutes(30);
    static final int SHORTEST_PASSWORD = 12;

    private static final Logger log = LoggerFactory.getLogger(PlatformAuthService.class);

    private static final int MAX_PASSWORD_LINKS = 5;
    private static final int MAX_KEYS = 10_000;
    private static final int MAX_LENGTH = 255;
    /** More than this, BCrypt does not read. */
    private static final int LONGEST_PASSWORD_BYTES = 72;
    private static final int TOKEN_BITS = 256;
    private static final String UNKNOWN = "(unknown e-mail)";

    private final PlatformAdmins admins;
    private final PlatformAdminRepository adminRepository;
    private final PlatformSessionService sessionService;
    private final PlatformChallenges challenges;
    private final PlatformAuditService auditService;
    private final PlatformSecrets secrets;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final ScanSignFileService qrService;
    private final TransactionTemplate transaction;
    private final Clock clock;
    // Checked when there is no password to check, so both cases take the same time
    private final String unusableHash;

    // Apart, so a flood of made-up e-mails cannot push a real one out of memory
    private final AttemptLimiter passwords;
    private final AttemptLimiter unknownPasswords;
    private final AttemptLimiter unknownAudited;
    private final AttemptLimiter codes;
    private final AttemptLimiter passwordLinks;

    public record LoginAnswer(String challenge, LocalDateTime expiresAt, boolean setupRequired) {
    }

    public record SetupAnswer(String secret, String otpauthUri, String qrDataUri) {
    }

    /** @param recoveryCodes only when the second step was just set up; they are not shown again */
    public record SignedIn(String token, LocalDateTime expiresAt, String email, List<String> recoveryCodes) {
    }

    public record Me(String email, LocalDateTime expiresAt, int recoveryCodesLeft) {
    }

    public record SessionRow(Long id, LocalDateTime createdAt, LocalDateTime lastUsedAt, String ip, String userAgent, boolean current) {
    }

    public record NewRecoveryCodes(List<String> recoveryCodes) {
    }

    public PlatformAuthService(PlatformAdmins admins, PlatformAdminRepository adminRepository, PlatformSessionService sessionService,
                               PlatformChallenges challenges, PlatformAuditService auditService, PlatformSecrets secrets,
                               PasswordEncoder passwordEncoder, EmailService emailService, ScanSignFileService qrService,
                               PlatformTransactionManager transactionManager, Clock clock) {
        this.admins = admins;
        this.adminRepository = adminRepository;
        this.sessionService = sessionService;
        this.challenges = challenges;
        this.auditService = auditService;
        this.secrets = secrets;
        this.passwordEncoder = passwordEncoder;
        this.emailService = emailService;
        this.qrService = qrService;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.unusableHash = passwordEncoder.encode(ScanTokens.newToken(TOKEN_BITS));
        this.passwords = new AttemptLimiter(MAX_FAILURES, WINDOW, MAX_KEYS, clock);
        this.unknownPasswords = new AttemptLimiter(MAX_FAILURES, WINDOW, MAX_KEYS, clock);
        this.unknownAudited = new AttemptLimiter(MAX_FAILURES, WINDOW, 1, clock);
        this.codes = new AttemptLimiter(MAX_FAILURES, WINDOW, MAX_KEYS, clock);
        this.passwordLinks = new AttemptLimiter(MAX_PASSWORD_LINKS, WINDOW, MAX_KEYS, clock);
    }

    // --- Password ---

    /** Not in one transaction: checking a password is slow, and a failure must be kept in the audit. */
    public LoginAnswer login(String email, String password) {
        String typed = PlatformAdmins.normalize(email);
        if (typed.isEmpty() || password == null || password.isEmpty()
                || typed.length() > MAX_LENGTH || password.length() > MAX_LENGTH) {
            throw badLogin();
        }
        boolean known = admins.isAllowed(typed);
        if (!(known ? passwords : unknownPasswords).tryAttempt(typed)) {
            throw tooMany();
        }
        // Looked up when it is of nobody too, so both cases take the same time
        PlatformAdmin admin = adminRepository.findByEmail(known ? typed : "").orElse(null);
        boolean usable = admin != null && admin.getPasswordHash() != null;
        boolean matches = passwordEncoder.matches(password, usable ? admin.getPasswordHash() : unusableHash);
        if (!usable || !matches) {
            // What was typed is not kept when it is not an administrator's e-mail: it could be anything, a password too
            if (known || unknownAudited.tryAttempt(UNKNOWN)) {
                transaction.executeWithoutResult(status ->
                        auditService.record(known ? typed : UNKNOWN, PlatformAuditService.SIGN_IN_FAILED, null, "Wrong password"));
            }
            throw badLogin();
        }
        passwords.forget(typed);
        PlatformChallenges.Issued issued = challenges.issue(admin);
        return new LoginAnswer(issued.token(), issued.expiresAt(), admin.getTotpConfirmedAt() == null);
    }

    /** Answers the same whether the e-mail exists or not. Not in one transaction: what hides the rest is slow. */
    public void requestPassword(String email) {
        String typed = PlatformAdmins.normalize(email);
        boolean allowed = admins.isAllowed(typed) && passwordLinks.tryAttempt(typed);
        // Only so that it takes long for anyone, like a sign-in: what is done for an owner does not show
        passwordEncoder.matches(UNKNOWN, unusableHash);
        transaction.executeWithoutResult(status -> sendPasswordLink(allowed ? typed : ""));
    }

    private void sendPasswordLink(String typed) {
        adminRepository.findByEmailForUpdate(typed).ifPresent(admin -> {
            String token = ScanTokens.newToken(TOKEN_BITS);
            admin.setPasswordTokenHash(ScanTokens.sha256(token));
            admin.setPasswordTokenExpiresAt(PlatformTime.now(clock).plus(PASSWORD_LINK_LIFETIME));
            adminRepository.save(admin);
            auditService.record(typed, PlatformAuditService.PASSWORD_LINK_REQUESTED, null, null);
            emailService.sendPlatformPasswordEmail(typed, token);
        });
    }

    /** Ends every session. The authenticator app is still needed afterwards. */
    @Transactional
    public void resetPassword(String token, String newPassword) {
        if (newPassword == null || newPassword.length() < SHORTEST_PASSWORD
                || newPassword.getBytes(StandardCharsets.UTF_8).length > LONGEST_PASSWORD_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD",
                    "The password must have " + SHORTEST_PASSWORD + " to " + LONGEST_PASSWORD_BYTES + " characters.");
        }
        PlatformAdmin admin = (token == null ? Optional.<PlatformAdmin>empty()
                : adminRepository.findByPasswordTokenHashForUpdate(ScanTokens.sha256(token)))
                .filter(found -> found.getPasswordTokenExpiresAt().isAfter(PlatformTime.now(clock)))
                .filter(found -> admins.isAllowed(found.getEmail()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "BAD_TOKEN", "This link is not valid any more. Ask for a new one."));
        admin.setPasswordHash(passwordEncoder.encode(newPassword));
        admin.setPasswordTokenHash(null);
        admin.setPasswordTokenExpiresAt(null);
        adminRepository.save(admin);
        sessionService.closeAll(admin.getId());
        auditService.record(admin.getEmail(), PlatformAuditService.PASSWORD_CHANGED, null, "All sessions were closed");
        // Whoever was guessing does not keep the owner out of the new password
        passwords.forget(admin.getEmail());
    }

    // --- Second step ---

    public SetupAnswer setup(String challengeToken) {
        PlatformChallenges.Challenge challenge = challenge(challengeToken);
        boolean confirmed = adminRepository.findById(challenge.adminId()).map(PlatformAdmin::getTotpConfirmedAt).isPresent();
        if (!challenge.setupRequired() || confirmed) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_SET_UP", "The second step is already set up.");
        }
        byte[] secret = challenges.newSecret(challenge);
        if (secret == null) {
            throw challengeExpired();
        }
        String uri = Totp.uri(secret, challenge.email());
        return new SetupAnswer(Totp.toBase32(secret), uri,
                "data:image/png;base64," + Base64.getEncoder().encodeToString(qrService.qrPng(uri)));
    }

    /** A wrong code is audited and kept, so it is an answer of the transaction and not an exception in it. */
    public SignedIn verify(String challengeToken, String code) {
        PlatformChallenges.Challenge challenge = challenge(challengeToken);
        requireCodeAttempt(challenge.adminId());
        if (!challenges.tryCode(challenge)) {
            throw challengeExpired();
        }
        Optional<SignedIn> signedIn = Objects.requireNonNull(transaction.execute(status -> signIn(challenge, code)));
        if (signedIn.isEmpty()) {
            challenges.wrongCode(challenge);
            throw badCode();
        }
        codes.forget(String.valueOf(challenge.adminId()));
        challenges.end(challenge);
        return signedIn.get();
    }

    private Optional<SignedIn> signIn(PlatformChallenges.Challenge challenge, String code) {
        // Locked, so the same code is not accepted twice at the same time
        PlatformAdmin admin = adminRepository.findByIdForUpdate(challenge.adminId())
                .filter(found -> Objects.equals(found.getPasswordHash(), challenge.passwordHash()))
                .orElseThrow(PlatformAuthService::challengeExpired);
        List<String> recoveryCodes = null;
        boolean recovered = false;
        if (admin.getTotpConfirmedAt() == null) {
            recoveryCodes = confirmTotp(admin, challenges.startedSecret(challenge), code);
            if (recoveryCodes == null) {
                return wrongCode(admin);
            }
        } else if (useRecoveryCode(admin, code)) {
            recovered = true;
        } else if (!useTotp(admin, code)) {
            return wrongCode(admin);
        }
        admin.setLastLoginAt(PlatformTime.now(clock));
        adminRepository.save(admin);
        PlatformSessionService.Opened session = sessionService.open(admin);
        if (recovered) {
            auditService.record(admin.getEmail(), PlatformAuditService.SIGNED_IN_WITH_RECOVERY_CODE, null,
                    RecoveryCodes.left(admin.getRecoveryHashes()) + " recovery codes left");
        } else {
            auditService.record(admin.getEmail(), PlatformAuditService.SIGNED_IN, null, null);
        }
        return Optional.of(new SignedIn(session.token(), session.expiresAt(), admin.getEmail(), recoveryCodes));
    }

    private Optional<SignedIn> wrongCode(PlatformAdmin admin) {
        auditService.record(admin.getEmail(), PlatformAuditService.SIGN_IN_FAILED, null, "Wrong code");
        return Optional.empty();
    }

    /** @return the recovery codes, or null when the code is not right */
    private List<String> confirmTotp(PlatformAdmin admin, byte[] secret, String code) {
        OptionalLong step = secret == null ? OptionalLong.empty() : Totp.accept(secret, digits(code), clock.instant(), null);
        if (step.isEmpty()) {
            return null;
        }
        List<String> recoveryCodes = RecoveryCodes.generate();
        admin.setTotpSecretEnc(secrets.encrypt(secret));
        admin.setTotpConfirmedAt(PlatformTime.now(clock));
        admin.setTotpLastStep(step.getAsLong());
        admin.setRecoveryHashes(RecoveryCodes.hashes(recoveryCodes));
        auditService.record(admin.getEmail(), PlatformAuditService.TOTP_SET_UP, null, null);
        return recoveryCodes;
    }

    private boolean useTotp(PlatformAdmin admin, String code) {
        if (admin.getTotpSecretEnc() == null) {
            // Removed by a reset that finished meanwhile
            return false;
        }
        Optional<byte[]> secret = secrets.decrypt(admin.getTotpSecretEnc());
        if (secret.isEmpty()) {
            log.error("The authenticator secret of a platform administrator cannot be read: was the signing secret of the server changed?");
            return false;
        }
        OptionalLong step = Totp.accept(secret.get(), digits(code), clock.instant(), admin.getTotpLastStep());
        step.ifPresent(admin::setTotpLastStep);
        return step.isPresent();
    }

    private static boolean useRecoveryCode(PlatformAdmin admin, String code) {
        Optional<String> left = code == null || code.length() > MAX_LENGTH ? Optional.empty() : RecoveryCodes.use(admin.getRecoveryHashes(), code);
        left.ifPresent(admin::setRecoveryHashes);
        return left.isPresent();
    }

    // --- Signed in ---

    @Transactional(readOnly = true)
    public Me me(PlatformPrincipal owner) {
        PlatformAdmin admin = adminRepository.findById(owner.adminId()).orElseThrow();
        return new Me(owner.email(), owner.expiresAt(), RecoveryCodes.left(admin.getRecoveryHashes()));
    }

    @Transactional
    public void logout(PlatformPrincipal owner) {
        sessionService.close(owner.sessionId(), owner.adminId());
        auditService.record(owner.email(), PlatformAuditService.SIGNED_OUT, null, null);
    }

    @Transactional(readOnly = true)
    public List<SessionRow> sessions(PlatformPrincipal owner) {
        return sessionService.listOpen(owner.adminId()).stream().map(session -> row(session, owner)).toList();
    }

    @Transactional
    public void closeSession(PlatformPrincipal owner, long sessionId) {
        if (!sessionService.close(sessionId, owner.adminId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "This session is not open.");
        }
        auditService.record(owner.email(), PlatformAuditService.SESSION_CLOSED, "Session " + sessionId, null);
    }

    /** The old codes stop working. */
    public NewRecoveryCodes newRecoveryCodes(PlatformPrincipal owner, String code) {
        requireCodeAttempt(owner.adminId());
        Optional<List<String>> created = Objects.requireNonNull(transaction.execute(status -> replaceRecoveryCodes(owner, code)));
        NewRecoveryCodes answer = new NewRecoveryCodes(created.orElseThrow(PlatformAuthService::badCode));
        codes.forget(String.valueOf(owner.adminId()));
        return answer;
    }

    private Optional<List<String>> replaceRecoveryCodes(PlatformPrincipal owner, String code) {
        PlatformAdmin admin = adminRepository.findByIdForUpdate(owner.adminId()).orElseThrow();
        if (!useRecoveryCode(admin, code) && !useTotp(admin, code)) {
            auditService.record(owner.email(), PlatformAuditService.SIGN_IN_FAILED, null, "Wrong code for new recovery codes");
            return Optional.empty();
        }
        List<String> recoveryCodes = RecoveryCodes.generate();
        admin.setRecoveryHashes(RecoveryCodes.hashes(recoveryCodes));
        adminRepository.save(admin);
        auditService.record(owner.email(), PlatformAuditService.RECOVERY_CODES_CREATED, null, null);
        return Optional.of(recoveryCodes);
    }

    /** For an authenticator that was lost or stolen: the next sign-in sets up another one. */
    public void resetTotp(PlatformPrincipal owner, String code) {
        requireCodeAttempt(owner.adminId());
        if (!Boolean.TRUE.equals(transaction.execute(status -> clearTotp(owner, code)))) {
            throw badCode();
        }
        codes.forget(String.valueOf(owner.adminId()));
    }

    private boolean clearTotp(PlatformPrincipal owner, String code) {
        PlatformAdmin admin = adminRepository.findByIdForUpdate(owner.adminId()).orElseThrow();
        if (!useRecoveryCode(admin, code) && !useTotp(admin, code)) {
            auditService.record(owner.email(), PlatformAuditService.SIGN_IN_FAILED, null, "Wrong code to reset the authenticator");
            return false;
        }
        admin.setTotpSecretEnc(null);
        admin.setTotpConfirmedAt(null);
        admin.setTotpLastStep(null);
        admin.setRecoveryHashes(null);
        adminRepository.save(admin);
        sessionService.closeAll(admin.getId());
        auditService.record(owner.email(), PlatformAuditService.TOTP_RESET, null, "All sessions were closed");
        return true;
    }

    // --- Helpers ---

    private PlatformChallenges.Challenge challenge(String token) {
        return challenges.find(token)
                .filter(found -> admins.isAllowed(found.email()))
                .orElseThrow(PlatformAuthService::challengeExpired);
    }

    private void requireCodeAttempt(long adminId) {
        if (!codes.tryAttempt(String.valueOf(adminId))) {
            throw tooMany();
        }
    }

    private static SessionRow row(PlatformSession session, PlatformPrincipal owner) {
        return new SessionRow(session.getId(), session.getCreatedAt(), session.getLastUsedAt(), session.getIp(),
                session.getUserAgent(), session.getId() == owner.sessionId());
    }

    /** Apps show the code as "123 456". */
    private static String digits(String code) {
        return code == null ? "" : code.replaceAll("\\s", "");
    }

    private static ApiException badLogin() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "BAD_LOGIN", "The e-mail or the password is not correct.");
    }

    private static ApiException tooMany() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS", "Too many attempts. Wait 15 minutes and try again.");
    }

    private static ApiException badCode() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CODE", "The code is not correct.");
    }

    private static ApiException challengeExpired() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "CHALLENGE_EXPIRED", "This took too long. Sign in again.");
    }
}
