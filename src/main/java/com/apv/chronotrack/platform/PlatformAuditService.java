package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PlatformAudit;
import com.apv.chronotrack.repository.PlatformAuditRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;

/**
 * The record of the platform panel. Always part of the transaction of what it records: without one
 * it refuses, and if it cannot be written the action does not happen. Never pass a secret here.
 */
@Service
@RequiredArgsConstructor
public class PlatformAuditService {

    public static final String SIGNED_IN = "SIGNED_IN";
    public static final String SIGNED_IN_WITH_RECOVERY_CODE = "SIGNED_IN_WITH_RECOVERY_CODE";
    public static final String SIGN_IN_FAILED = "SIGN_IN_FAILED";
    public static final String SIGNED_OUT = "SIGNED_OUT";
    public static final String SESSION_CLOSED = "SESSION_CLOSED";
    public static final String TOTP_SET_UP = "TOTP_SET_UP";
    public static final String TOTP_RESET = "TOTP_RESET";
    public static final String RECOVERY_CODES_CREATED = "RECOVERY_CODES_CREATED";
    public static final String PASSWORD_LINK_REQUESTED = "PASSWORD_LINK_REQUESTED";
    public static final String PASSWORD_CHANGED = "PASSWORD_CHANGED";
    public static final String COMPANY_VIEWED = "COMPANY_VIEWED";
    public static final String COMPANY_EDITED = "COMPANY_EDITED";
    public static final String COMPANY_SUSPENDED = "COMPANY_SUSPENDED";
    public static final String COMPANY_REACTIVATED = "COMPANY_REACTIVATED";
    public static final String FREE_ACCESS_SET = "FREE_ACCESS_SET";
    public static final String FREE_ACCESS_ENDED = "FREE_ACCESS_ENDED";
    public static final String NOTE_ADDED = "NOTE_ADDED";
    public static final String NOTE_DELETED = "NOTE_DELETED";
    public static final String PASSWORD_RESET_SENT = "PASSWORD_RESET_SENT";
    public static final String USER_ACTIVATED = "USER_ACTIVATED";
    public static final String USER_DEACTIVATED = "USER_DEACTIVATED";
    public static final String PHONES_SIGNED_OUT = "PHONES_SIGNED_OUT";
    public static final String WORKER_INVITATION_RESENT = "WORKER_INVITATION_RESENT";
    public static final String USER_EMAIL_CHANGED = "USER_EMAIL_CHANGED";
    public static final String TEST_EMAIL_SENT = "TEST_EMAIL_SENT";
    public static final String SUBSCRIPTION_SYNCED = "SUBSCRIPTION_SYNCED";
    public static final String PLAN_CHANGED = "PLAN_CHANGED";
    public static final String SUBSCRIPTION_CANCELED = "SUBSCRIPTION_CANCELED";
    public static final String SUBSCRIPTION_RESUMED = "SUBSCRIPTION_RESUMED";
    public static final String TRIAL_EXTENDED = "TRIAL_EXTENDED";
    public static final String SUBSCRIPTION_LINKED = "SUBSCRIPTION_LINKED";
    public static final String COMPANY_INVITED = "COMPANY_INVITED";
    public static final String COMPANY_INVITATION_RESENT = "COMPANY_INVITATION_RESENT";
    public static final String COMPANY_INVITATION_CANCELED = "COMPANY_INVITATION_CANCELED";
    public static final String STRIPE_EVENT_RETRIED = "STRIPE_EVENT_RETRIED";

    private final PlatformAuditRepository auditRepository;
    private final PlatformCache cache;
    private final Clock clock;

    /** Something that is not about a company. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String adminEmail, String action, String target, String details) {
        record(adminEmail, action, null, target, null, details);
    }

    /** @param company may be null, like everything after it */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String adminEmail, String action, Company company, String target, String reason, String details) {
        PlatformAudit entry = new PlatformAudit();
        entry.setAt(PlatformTime.now(clock));
        entry.setAdminEmail(shorten(adminEmail, PlatformAudit.TEXT_LENGTH));
        entry.setAction(action);
        if (company != null) {
            entry.setCompanyId(company.getId());
            entry.setCompanyName(shorten(company.getCompanyName(), PlatformAudit.TEXT_LENGTH));
        }
        entry.setTarget(shorten(target, PlatformAudit.TEXT_LENGTH));
        entry.setReason(shorten(reason, PlatformAudit.REASON_LENGTH));
        entry.setDetails(details);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request) {
            entry.setIp(ClientIp.of(request.getRequest()));
        }
        auditRepository.save(entry);
        // Every change made in the panel is recorded here, so this is where its figures stop being good
        cache.clearAfterCommit();
    }

    private static String shorten(String text, int length) {
        return text != null && text.length() > length ? text.substring(0, length) : text;
    }
}
