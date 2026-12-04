package com.apv.chronotrack.platform;

import com.apv.chronotrack.auth.AuthService;
import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.service.EmailService;
import com.apv.chronotrack.service.ScanDeviceService;
import com.apv.chronotrack.utils.AfterCommit;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** People of every company: finding them, and what support has to do for them. */
@Service
@RequiredArgsConstructor
public class PlatformUserService {

    private static final String ALL = "ALL";
    private static final String ACTIVE = "ACTIVE";
    private static final String INVITED = "INVITED";
    private static final String DEACTIVATED = "DEACTIVATED";
    private static final Set<String> STATUSES = Set.of(ALL, ACTIVE, INVITED, DEACTIVATED);

    private static final int EMAIL_LENGTH = 255;
    private static final Pattern EMAIL = Pattern.compile("[^\\s@<>()\\[\\],;:\\\\\"]+@[^\\s@<>()\\[\\],;:\\\\\".]+(\\.[^\\s@<>()\\[\\],;:\\\\\".]+)+");

    private final PlatformUserQueries queries;
    private final UserRepository userRepository;
    private final CompanyRepository companyRepository;
    private final AuthService authService;
    private final ScanDeviceService scanDeviceService;
    private final EmailService emailService;
    private final PlatformAuditService auditService;

    public record Search(String q, Long companyId, String role, String status, Integer page, Integer size) {
    }

    public record Row(Long id, String fullName, String email, String role, String status, WorkerType workerType, LocalDateTime createdAt,
                      LocalDateTime lastLoginAt, Long companyId, String companyName) {

        private static Row of(PlatformUserQueries.Row user) {
            boolean worker = user.role() == RoleName.ROLE_TRABAJADOR;
            // Workers from before there were types are 1099; administrators have none
            WorkerType type = !worker ? null : user.workerType() != null ? user.workerType() : WorkerType.CONTRACTOR_1099;
            return new Row(user.id(), user.fullName(), user.email(), worker ? "WORKER" : "ADMIN", user.status(), type,
                    PlatformTime.fromServer(user.createdAt()), user.lastLoginAt(), user.companyId(), user.companyName());
        }
    }

    @Transactional(readOnly = true)
    public PlatformPage<Row> search(Search search) {
        String status = search.status() == null ? ALL : search.status();
        if (!STATUSES.contains(status)) {
            throw PlatformPage.invalid("The status is not valid.");
        }
        return PlatformPage.of(queries.search(PlatformPage.contains(search.q()), PlatformPage.idOrAny(search.companyId()),
                roles(search.role()), status, PlatformPage.request(search.page(), search.size())), Row::of);
    }

    private static Collection<RoleName> roles(String role) {
        return switch (role == null ? ALL : role) {
            case ALL -> List.of(RoleName.values());
            case "ADMIN" -> List.of(RoleName.ROLE_ADMINISTRADOR);
            case "WORKER" -> List.of(RoleName.ROLE_TRABAJADOR);
            default -> throw PlatformPage.invalid("The role is not valid.");
        };
    }

    // --- Actions ---

    /** The same link they would get from "forgot password". */
    @Transactional
    public void sendPasswordReset(PlatformPrincipal owner, Long userId, String reason) {
        String why = PlatformReason.require(reason);
        User user = locked(userId);
        if (!user.isAccountActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_ACTIVE", "Only an active account can get a password link.");
        }
        authService.requestPasswordReset(user.getEmail());
        record(owner, PlatformAuditService.PASSWORD_RESET_SENT, user, why, null);
    }

    @Transactional
    public void activate(PlatformPrincipal owner, Long userId, String reason) {
        String why = PlatformReason.require(reason);
        User user = locked(userId);
        requireRegistered(user);
        if (user.isAccountActive()) {
            throw PlatformCompanyService.noChange("This account is already active.");
        }
        user.setAccountActive(true);
        userRepository.save(user);
        record(owner, PlatformAuditService.USER_ACTIVATED, user, why, null);
    }

    @Transactional
    public void deactivate(PlatformPrincipal owner, Long userId, String reason) {
        String why = PlatformReason.require(reason);
        User user = locked(userId);
        requireRegistered(user);
        if (!user.isAccountActive()) {
            throw PlatformCompanyService.noChange("This account is already deactivated.");
        }
        if (user.getRole().getRoleName() == RoleName.ROLE_ADMINISTRADOR) {
            // Locked, so the last two administrators are not deactivated at the same time
            companyRepository.findByIdForUpdate(user.getCompany().getId());
            if (userRepository.countByCompany_IdAndRole_RoleNameAndAccountActiveTrue(user.getCompany().getId(), RoleName.ROLE_ADMINISTRADOR) <= 1) {
                throw new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN",
                        "This is the last active administrator of the company. Nobody could manage it.");
            }
        }
        user.setAccountActive(false);
        userRepository.save(user);
        record(owner, PlatformAuditService.USER_DEACTIVATED, user, why, null);
    }

    /** An invited worker is not deactivated nor activated: registering is what makes the account. */
    private static void requireRegistered(User user) {
        if (INVITED.equals(statusOf(user))) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_REGISTERED", "This person was invited and has not registered yet.");
        }
    }

    @Transactional
    public void signOutPhones(PlatformPrincipal owner, Long userId, String reason) {
        String why = PlatformReason.require(reason);
        User user = locked(userId);
        if (user.getRole().getRoleName() != RoleName.ROLE_TRABAJADOR) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_A_WORKER", "Only workers have phones linked.");
        }
        scanDeviceService.revokeAll(user);
        record(owner, PlatformAuditService.PHONES_SIGNED_OUT, user, why, null);
    }

    /** A new link; the one sent before stops working. */
    @Transactional
    public void resendInvitation(PlatformPrincipal owner, Long userId, String reason) {
        String why = PlatformReason.require(reason);
        User user = locked(userId);
        if (!INVITED.equals(statusOf(user))) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_INVITED", "This person has no invitation waiting.");
        }
        if (user.getCompany().getSuspendedAt() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "SUSPENDED", "The company is suspended: nobody can register in it.");
        }
        inviteAgain(user);
        userRepository.save(user);
        record(owner, PlatformAuditService.WORKER_INVITATION_RESENT, user, why, null);
    }

    private void inviteAgain(User user) {
        String token = UUID.randomUUID().toString();
        user.setRegistrationToken(token);
        user.setTokenExpiryDate(LocalDateTime.now().plusDays(1)); // like the first one, which registration compares with the server's time
        String email = user.getEmail();
        String companyName = user.getCompany().getCompanyName();
        AfterCommit.run(() -> emailService.sendRegistrationInvite(email, token, companyName));
    }

    /**
     * The new address is stored in lower case. Sessions of the old one end by themselves, because
     * they name it, and are not of who gets that address later, because they have the user's id. An invited worker gets a new link, so the one in the old mailbox is worth nothing.
     */
    @Transactional
    public void changeEmail(PlatformPrincipal owner, Long userId, String email, String reason) {
        String why = PlatformReason.require(reason);
        String typed = requireEmail(email);
        User user = locked(userId);
        String before = user.getEmail();
        if (typed.equals(before)) {
            throw PlatformCompanyService.noChange("This is already their e-mail.");
        }
        if (queries.countOtherWithEmail(typed, userId) > 0) {
            throw emailInUse();
        }
        boolean invited = INVITED.equals(statusOf(user));
        user.setEmail(typed);
        user.setPasswordResetToken(null);
        user.setPasswordResetTokenExpiry(null);
        if (invited) {
            inviteAgain(user);
        }
        try {
            userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw emailInUse(); // somebody else took it at the same time
        }
        scanDeviceService.revokeAll(user);
        AfterCommit.run(() -> {
            emailService.sendEmailChangedNotice(before, before, typed);
            if (!invited) { // who is invited gets the invitation there
                emailService.sendEmailChangedNotice(typed, before, typed);
            }
        });
        record(owner, PlatformAuditService.USER_EMAIL_CHANGED, user, why, before + " -> " + typed);
    }

    /** In lower case. */
    static String requireEmail(String email) {
        String typed = PlatformAdmins.normalize(email);
        if (typed.length() > EMAIL_LENGTH || !EMAIL.matcher(typed).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EMAIL", "Write a valid e-mail.");
        }
        return typed;
    }

    /** Locked until the end: nobody else changes the account meanwhile. */
    private User locked(Long userId) {
        return userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "User not found."));
    }

    /** An administrator of a company may have activated somebody invited: active comes first. */
    private static String statusOf(User user) {
        return user.isAccountActive() ? ACTIVE : user.getRegistrationToken() != null ? INVITED : DEACTIVATED;
    }

    private void record(PlatformPrincipal owner, String action, User user, String reason, String details) {
        Company company = user.getCompany();
        auditService.record(owner.email(), action, company, user.getEmail(), reason, details);
    }

    static ApiException emailInUse() {
        return new ApiException(HttpStatus.CONFLICT, "EMAIL_IN_USE", "Another user already has this e-mail.");
    }
}
