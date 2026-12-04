package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.repository.AuditLogRepository;
import com.apv.chronotrack.repository.PlatformAuditRepository;
import com.apv.chronotrack.repository.StripeEventRepository;
import com.apv.chronotrack.service.EmailService;
import com.apv.chronotrack.service.StripeGateway;
import com.stripe.exception.StripeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** How the server is, and the record of what was done. */
@Service
public class PlatformSystemService {

    private static final Logger log = LoggerFactory.getLogger(PlatformSystemService.class);

    /** The mail server may never answer. */
    private static final int MAIL_SECONDS = 25;
    private static final int STRIPE_REFUSED_KEY = 401;
    private static final long MEGABYTE = 1024 * 1024;
    private static final String PLATFORM = "PLATFORM";
    private static final String COMPANY = "COMPANY";

    private final JdbcTemplate jdbcTemplate;
    private final PlatformCompanyQueries companyQueries;
    private final StripeEventRepository stripeEventRepository;
    private final PlatformAuditRepository platformAuditRepository;
    private final AuditLogRepository auditLogRepository;
    private final PlatformAuditService auditService;
    private final StripeGateway stripeGateway;
    private final EmailService emailService;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final boolean mailConfigured;

    public PlatformSystemService(JdbcTemplate jdbcTemplate, PlatformCompanyQueries companyQueries, StripeEventRepository stripeEventRepository,
                                 PlatformAuditRepository platformAuditRepository, AuditLogRepository auditLogRepository,
                                 PlatformAuditService auditService, StripeGateway stripeGateway, EmailService emailService,
                                 TransactionTemplate transaction, Clock clock, @Value("${spring.mail.username:}") String mailUser,
                                 @Value("${spring.mail.password:}") String mailPassword) {
        this.jdbcTemplate = jdbcTemplate;
        this.companyQueries = companyQueries;
        this.stripeEventRepository = stripeEventRepository;
        this.platformAuditRepository = platformAuditRepository;
        this.auditLogRepository = auditLogRepository;
        this.auditService = auditService;
        this.stripeGateway = stripeGateway;
        this.emailService = emailService;
        this.transaction = transaction;
        this.clock = clock;
        this.mailConfigured = !mailUser.isBlank() && !mailPassword.isBlank();
    }

    public record Database(boolean ok, Long ms) {
    }

    public record Stripe(boolean ok, String error) {
    }

    public record Mail(boolean configured) {
    }

    public record Health(Database database, Stripe stripe, Mail mail, LocalDateTime serverTime, String jvmTimeZone, LocalDateTime startedAt,
                         long memoryUsedMb, long memoryMaxMb, LocalDateTime lastStripeEventAt, LocalDateTime lastPunchAt) {
    }

    /** Not in a transaction: Stripe may take seconds to answer. */
    public Health health() {
        Runtime runtime = Runtime.getRuntime();
        LocalDateTime now = PlatformTime.now(clock);
        return new Health(database(), stripe(), new Mail(mailConfigured), now, ZoneId.systemDefault().getId(),
                LocalDateTime.ofInstant(Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()), ZoneOffset.UTC),
                (runtime.totalMemory() - runtime.freeMemory()) / MEGABYTE, runtime.maxMemory() / MEGABYTE,
                stripeEventRepository.lastReceivedAt().orElse(null), companyQueries.lastPunch(now).orElse(null));
    }

    private Database database() {
        long start = System.nanoTime();
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return new Database(true, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        } catch (RuntimeException e) {
            log.error("The database did not answer: {}", e.getMessage(), e);
            return new Database(false, null);
        }
    }

    /** Stripe's own messages are only logged: they may have part of the key. */
    private Stripe stripe() {
        try {
            stripeGateway.ping();
            return new Stripe(true, null);
        } catch (StripeException e) {
            log.warn("Stripe did not answer: {}", e.getMessage());
            boolean refused = e.getStatusCode() != null && e.getStatusCode() == STRIPE_REFUSED_KEY;
            return new Stripe(false, refused ? "Stripe does not accept our key." : "Stripe did not answer.");
        } catch (RuntimeException e) {
            log.warn("Stripe did not answer: {}", e.getMessage(), e);
            return new Stripe(false, "Stripe did not answer.");
        }
    }

    /** Only to the signed-in owner. Answers when the mail server took it, or not. */
    public void sendTestEmail(PlatformPrincipal owner) {
        FutureTask<Void> sending = new FutureTask<>(() -> {
            emailService.sendTestEmail(owner.email());
            return null;
        });
        Thread thread = new Thread(sending, "platform-test-email");
        thread.setDaemon(true);
        thread.start();
        try {
            sending.get(MAIL_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            log.warn("The test e-mail was not sent: {}", e.getCause().getMessage());
            throw mailError("The mail server did not take the e-mail. The server's log says why.");
        } catch (TimeoutException e) {
            sending.cancel(true);
            throw mailError("The mail server did not answer in " + MAIL_SECONDS + " seconds.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw mailError("The e-mail was not sent.");
        }
        transaction.executeWithoutResult(status ->
                auditService.record(owner.email(), PlatformAuditService.TEST_EMAIL_SENT, owner.email(), null));
    }

    private static ApiException mailError(String message) {
        return new ApiException(HttpStatus.BAD_GATEWAY, "MAIL_ERROR", message);
    }

    /** What was done in the panel, or inside the companies. */
    @Transactional(readOnly = true)
    public PlatformPage<PlatformRows.AuditRow> audit(String source, Long companyId, String from, String to, Integer page, Integer size) {
        LocalDateTime first = PlatformPage.from(from);
        LocalDateTime last = PlatformPage.to(to);
        PageRequest request = PlatformPage.request(page, size);
        long company = PlatformPage.idOrAny(companyId);
        return switch (source == null ? PLATFORM : source) {
            case PLATFORM -> PlatformPage.of(platformAuditRepository.search(company, first, last, request), PlatformRows.AuditRow::of);
            // Those are stored in the server's zone
            case COMPANY -> PlatformPage.of(auditLogRepository.search(company, PlatformTime.toServer(first), PlatformTime.toServer(last), request),
                    PlatformRows.AuditRow::of);
            default -> throw PlatformPage.invalid("The source is not valid.");
        };
    }
}
