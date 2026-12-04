package com.apv.chronotrack.service;

import com.apv.chronotrack.auth.AuthService;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.Payment;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.PaymentRepository;
import com.apv.chronotrack.repository.RegistrationInvitationRepository;
import com.apv.chronotrack.repository.StripeEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * What each event of Stripe changes here. Events may come twice, late or in another order. The object
 * is read as JSON, so that it does not depend on the version of the API Stripe wrote it with.
 */
@Component
@RequiredArgsConstructor
public class StripeEventHandler {

    private static final Logger log = LoggerFactory.getLogger(StripeEventHandler.class);

    private static final String SUCCEEDED = "succeeded";
    private static final String TRIAL_STARTED = "trial_started";
    private static final String FAILED = "failed";
    private static final String CANCELED = "canceled";

    private final InvitationService invitationService;
    private final AuthService authService;
    private final StripeGateway stripeGateway;
    private final PaymentRepository paymentRepository;
    private final CompanyRepository companyRepository;
    private final RegistrationInvitationRepository invitationRepository;
    private final StripeEventRepository eventRepository;

    /** @param explanation why, when nothing was done */
    record Outcome(String status, String explanation) {

        static final Outcome PROCESSED = new Outcome(StripeEvent.PROCESSED, null);

        static Outcome ignored(String why) {
            return new Outcome(StripeEvent.IGNORED, why);
        }

        static Outcome failed(String why) {
            return new Outcome(StripeEvent.FAILED, why);
        }
    }

    /**
     * In the transaction of the caller.
     *
     * @param again it came before: what it says may be old
     */
    Outcome handle(StripeEvent event, JsonNode object, boolean again) {
        return switch (event.getType()) {
            case "checkout.session.completed" -> checkout(event, object, again);
            case "invoice.payment_succeeded" -> invoicePaid(event, object);
            case "invoice.payment_failed" -> invoiceNotPaid(event, object);
            case "customer.subscription.updated", "customer.subscription.deleted" -> subscription(event, object, again);
            default -> Outcome.ignored("Jornixs does nothing with this kind of event.");
        };
    }

    // --- Somebody subscribed ---

    private Outcome checkout(StripeEvent event, JsonNode session, boolean again) {
        String priceId = text(session.path("client_reference_id"));
        String email = text(session.path("customer_details").path("email"));
        String customerId = id(session.path("customer"));
        String subscriptionId = id(session.path("subscription"));

        Optional<CompanyRepository.StripeLink> owner = companyRepository.findStripeLinks(customerId, subscriptionId).stream().findFirst();
        if (owner.isPresent()) {
            return Outcome.ignored("It already belongs to the company " + owner.get().companyName() + ".");
        }
        if (email == null || priceId == null) {
            if (customerId != null && invitationRepository.countByCustomer(customerId) > 0) {
                return Outcome.ignored("Its customer already has an invitation.");
            }
            throw new IllegalStateException("Stripe did not say the e-mail or the plan, so no invitation was sent. "
                    + "Send it from \"Paid without account\", then try this event again.");
        }
        if (eventRepository.countLaterCheckouts(email, event.getEventId(), event.getStripeCreatedAt()) > 0) {
            return Outcome.ignored("This e-mail subscribed again after this, and has the invitation of that subscription.");
        }
        if (again && subscriptionId != null && !isRunningNow(subscriptionId)) {
            return Outcome.ignored("The subscription has ended, so nobody was invited.");
        }
        invitationService.createAndSendInvitation(email, priceId, customerId, subscriptionId);
        log.info("Servicio activado e invitacion enviada correctamente para: {}", email);
        return Outcome.PROCESSED;
    }

    // --- Payments ---

    private Outcome invoicePaid(StripeEvent event, JsonNode invoice) {
        long cents = invoice.path("amount_paid").asLong();
        if (isStored(invoice, List.of(SUCCEEDED, TRIAL_STARTED))) {
            return Outcome.ignored("This payment was already stored.");
        }
        long paidAt = invoice.path("status_transitions").path("paid_at").asLong();
        store(invoice, cents, cents == 0 ? TRIAL_STARTED : SUCCEEDED, paidAt == 0 ? event.getStripeCreatedAt() : StripeEventService.time(paidAt));
        return Outcome.PROCESSED;
    }

    /** Stripe tries to charge an invoice several times. It is stored once. */
    private Outcome invoiceNotPaid(StripeEvent event, JsonNode invoice) {
        if (isStored(invoice, List.of(FAILED))) {
            return Outcome.ignored("This invoice was already stored as not paid.");
        }
        store(invoice, invoice.path("amount_due").asLong(), FAILED, event.getStripeCreatedAt());
        return Outcome.PROCESSED;
    }

    private boolean isStored(JsonNode invoice, List<String> statuses) {
        String invoiceId = text(invoice.path("id"));
        if (invoiceId == null) {
            throw new IllegalStateException("The event has no invoice.");
        }
        return paymentRepository.existsByStripeSessionIdAndStatusIn(invoiceId, statuses);
    }

    private void store(JsonNode invoice, long cents, String status, LocalDateTime at) {
        String currency = text(invoice.path("currency"));
        Payment payment = new Payment();
        payment.setStripeSessionId(text(invoice.path("id")));
        payment.setAmount(cents / 100.0);
        payment.setCurrency(currency != null ? currency.toUpperCase(Locale.ROOT) : "USD");
        payment.setCustomerEmail(text(invoice.path("customer_email")));
        payment.setStripeCustomerId(id(invoice.path("customer")));
        payment.setStatus(status);
        payment.setPaidAt(at);
        paymentRepository.save(payment);
    }

    // --- Changes of a subscription ---

    private Outcome subscription(StripeEvent event, JsonNode subscription, boolean again) {
        String subscriptionId = text(subscription.path("id"));
        String customerId = id(subscription.path("customer"));
        if (subscriptionId == null || customerId == null) {
            throw new IllegalStateException("The event has no subscription or no customer.");
        }
        boolean deleted = event.getType().endsWith(".deleted");
        String status = deleted ? CANCELED : text(subscription.path("status"));
        String priceId = deleted ? null : text(subscription.path("items").path("data").path(0).path("price").path("id"));
        Change change = new Change(event, subscriptionId, status, priceId, again);
        if (again) {
            // What it said may be old
            change = asItIsNow(change);
        } else if (isLate(change)) {
            return late();
        }

        List<CompanyRepository.StripeLink> links = companyRepository.findStripeLinks(customerId, subscriptionId);
        Optional<CompanyRepository.StripeLink> own = links.stream().filter(link -> subscriptionId.equals(link.subscriptionId())).findFirst();
        if (own.isPresent()) {
            return apply(own.get(), change, false);
        }
        if (links.isEmpty()) {
            if (invitationRepository.countByCustomer(customerId) > 0) {
                return Outcome.ignored("This customer was invited and has not registered yet. The status is asked to Stripe when they do.");
            }
            if (!change.running()) {
                return Outcome.ignored("It is not running, and no company has it.");
            }
            throw new IllegalStateException("No company has the Stripe customer " + customerId + ".");
        }
        if (links.size() > 1) {
            throw new IllegalStateException("More than one company has the Stripe customer " + customerId + ".");
        }
        return otherSubscription(links.get(0), change);
    }

    /** @param again it came before, and this is how the subscription is now */
    private record Change(StripeEvent event, String subscriptionId, String status, String priceId, boolean again) {

        boolean running() {
            return StripeGateway.isRunning(status);
        }
    }

    private Change asItIsNow(Change change) {
        Optional<StripeGateway.Subscription> now = StripeErrors.call(() -> stripeGateway.subscription(change.subscriptionId()));
        return new Change(change.event(), change.subscriptionId(), now.map(StripeGateway.Subscription::status).orElse(CANCELED),
                now.map(StripeGateway.Subscription::priceId).orElse(null), true);
    }

    private boolean isLate(Change change) {
        return eventRepository.countLaterOfSubscription(change.subscriptionId(), change.event().getEventId(),
                change.event().getStripeCreatedAt()) > 0;
    }

    private static Outcome late() {
        return Outcome.ignored("A later event of this subscription had already arrived.");
    }

    /** The customer is a company's, the subscription is not the company's one. */
    private Outcome otherSubscription(CompanyRepository.StripeLink company, Change change) {
        if (company.subscriptionId() != null && isRunningNow(company.subscriptionId())) {
            return Outcome.ignored("It is not the subscription of the company " + company.companyName()
                    + ", whose own one is still running.");
        }
        return apply(company, change, true);
    }

    private boolean isRunningNow(String subscriptionId) {
        return StripeErrors.call(() -> stripeGateway.subscription(subscriptionId)).map(StripeGateway.Subscription::running).orElse(false);
    }

    /** @param adopt the company takes this subscription, if it is running */
    private Outcome apply(CompanyRepository.StripeLink link, Change change, boolean adopt) {
        Company company = companyRepository.findByIdForUpdate(link.companyId()).orElseThrow();
        String stored = company.getStripeSubscriptionId();
        if (!Objects.equals(stored, link.subscriptionId()) && !change.subscriptionId().equals(stored)) {
            // Decided on what the company had before the lock: it is not true any more
            return Outcome.ignored("The company took another subscription while this event waited.");
        }
        if (!change.again()) {
            // Asked with the company locked: another event may have been done while this one waited for it
            if (isLate(change)) {
                return late();
            }
            if (!CANCELED.equals(change.status()) && eventRepository.countSameTimeOfSubscription(change.subscriptionId(),
                    change.event().getEventId(), change.event().getStripeCreatedAt()) > 0) {
                change = asItIsNow(change);
            }
        }
        if (adopt && change.running()) {
            log.info("The subscription of company {} is now {}", company.getId(), change.subscriptionId());
            company.setStripeSubscriptionId(change.subscriptionId());
        }
        authService.updateSubscriptionStatus(company, change.status(), change.priceId());
        return Outcome.PROCESSED;
    }

    // --- Reading ---

    static String text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
    }

    /** Stripe gives the id, or the whole object. */
    static String id(JsonNode node) {
        return text(node.isObject() ? node.path("id") : node);
    }
}
