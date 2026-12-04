package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.StripeEventRepository;
import com.apv.chronotrack.service.StripeEventService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** Payments, and the events Stripe sent. */
@Service
@RequiredArgsConstructor
public class PlatformBillingService {

    private static final String ALL = "ALL";
    private static final String FAILED_PAYMENT = "failed";
    private static final Set<String> PAYMENT_STATUSES = Set.of("succeeded", FAILED_PAYMENT, "trial_started");
    private static final Set<String> EVENT_STATUSES = Set.of(StripeEvent.PROCESSED, StripeEvent.IGNORED, StripeEvent.FAILED);
    private static final String NOBODY = "";
    private static final BigDecimal NOTHING = new BigDecimal("0.00");

    private final PlatformCompanies companies;
    private final PlatformCompanyQueries companyQueries;
    private final PlatformPaymentQueries paymentQueries;
    private final CompanyRepository companyRepository;
    private final StripeEventRepository eventRepository;
    private final StripeEventService eventService;
    private final PlatformAuditService auditService;

    public record Total(String currency, BigDecimal succeeded, BigDecimal failed) {
    }

    /** @param totals of every page; what Stripe told twice counts once */
    public record Payments(List<PlatformRows.PaymentRow> items, int page, int size, long total, List<Total> totals) {
    }

    public record EventRow(Long id, String eventId, String type, String status, String error, int attempts, String customerId, String email,
                           Long companyId, String companyName, LocalDateTime receivedAt, LocalDateTime createdAt) {

        private static EventRow of(StripeEvent event, PlatformPayers payers) {
            Optional<PlatformPayers.Payer> payer = payers.find(event.getCustomerId(), event.getEmail());
            return new EventRow(event.getId(), event.getEventId(), event.getType(), event.getStatus(), event.getError(), event.getAttempts(),
                    event.getCustomerId(), event.getEmail(), payer.map(PlatformPayers.Payer::companyId).orElse(null),
                    payer.map(PlatformPayers.Payer::companyName).orElse(null), event.getReceivedAt(), event.getStripeCreatedAt());
        }
    }

    @Transactional(readOnly = true)
    public Payments payments(String from, String to, String status, Long companyId, Integer page, Integer size) {
        LocalDateTime first = PlatformPage.from(from);
        LocalDateTime last = PlatformPage.to(to);
        String which = oneOf(status, PAYMENT_STATUSES);
        long company = PlatformPage.idOrAny(companyId);
        String customer = NOBODY;
        List<String> emails = new ArrayList<>(List.of(NOBODY)); // the list of a query cannot be empty
        if (companyId != null) {
            customer = companyQueries.companies(companyId, companyId).stream().map(PlatformCompanyQueries.Base::stripeCustomerId)
                    .filter(Objects::nonNull).findFirst().orElse(NOBODY);
            companyQueries.administrators(companyId).forEach(admin -> emails.add(PlatformAdmins.normalize(admin.email())));
        }
        PlatformPayers payers = payers();
        Page<PlatformPaymentQueries.Row> found = paymentQueries.search(first, last, which, company, customer, emails, PlatformPage.request(page, size));
        return new Payments(found.getContent().stream()
                .map(payment -> PlatformRows.PaymentRow.of(payment, payers.find(payment.stripeCustomerId(), payment.customerEmail()))).toList(),
                found.getNumber(), found.getSize(), found.getTotalElements(),
                totals(paymentQueries.totals(first, last, which, company, customer, emails)));
    }

    /** By currency, however its name was stored. */
    private static List<Total> totals(List<PlatformPaymentQueries.Total> stored) {
        Map<String, Total> byCurrency = new TreeMap<>();
        stored.forEach(sum -> {
            BigDecimal amount = PlatformRows.money(sum.amount());
            boolean failed = FAILED_PAYMENT.equals(sum.status());
            String currency = PlatformRows.currency(sum.currency());
            byCurrency.merge(currency, new Total(currency, failed ? NOTHING : amount, failed ? amount : NOTHING),
                    (one, other) -> new Total(currency, one.succeeded().add(other.succeeded()), one.failed().add(other.failed())));
        });
        return List.copyOf(byCurrency.values());
    }

    @Transactional(readOnly = true)
    public PlatformPage<EventRow> events(String status, Integer page, Integer size) {
        PlatformPayers payers = payers();
        return PlatformPage.of(eventRepository.search(oneOf(status, EVENT_STATUSES), PlatformPage.request(page, size)),
                event -> EventRow.of(event, payers));
    }

    /** Not in a transaction: what the event does has its own, and so has recording that it failed. */
    public EventRow retry(PlatformPrincipal owner, Long eventId) {
        StripeEvent event = eventService.retry(eventId, row -> auditService.record(owner.email(), PlatformAuditService.STRIPE_EVENT_RETRIED,
                companyOf(row), row.getEventId(), null, row.getType() + ": " + row.getStatus() + (row.getError() == null ? "" : ". " + row.getError())));
        return EventRow.of(event, payers());
    }

    private Company companyOf(StripeEvent event) {
        return payers().find(event.getCustomerId(), event.getEmail())
                .flatMap(payer -> companyRepository.findById(payer.companyId())).orElse(null);
    }

    private PlatformPayers payers() {
        return new PlatformPayers(companies.all().stream().map(PlatformCompanies.Snapshot::base).toList(), companyQueries.adminEmails());
    }

    private static String oneOf(String status, Set<String> statuses) {
        if (status == null || status.isBlank() || ALL.equals(status)) {
            return ALL;
        }
        if (!statuses.contains(status)) {
            throw PlatformPage.invalid("The status is not valid.");
        }
        return status;
    }
}
