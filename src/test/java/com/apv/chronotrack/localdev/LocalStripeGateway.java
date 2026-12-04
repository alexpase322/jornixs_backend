package com.apv.chronotrack.localdev;

import com.apv.chronotrack.service.PlanCatalog;
import com.apv.chronotrack.service.StripeGateway;
import com.stripe.exception.InvalidRequestException;
import com.stripe.model.Event;
import com.stripe.net.ApiResource;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

/**
 * Stands in for Stripe in the local demo: nothing leaves the computer. It has the subscriptions of
 * the demo companies, and what is done to them lasts until the application stops.
 */
@Component
@Profile(LocalDevSeeder.PROFILE)
public class LocalStripeGateway implements StripeGateway {

    /** The subscription of the demo invitation that was paid. */
    static final String INVITED_CUSTOMER = "cus_local_invited";
    static final String INVITED_SUBSCRIPTION = "sub_local_invited";
    /** The event of the demo that failed: it can be tried again. */
    static final String FAILED_EVENT = "evt_local_failed";

    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();

    public LocalStripeGateway() {
        add("demo", LocalDevSeeder.ADMIN_EMAIL, "Growth", "active", 200);
        add("trial", LocalDevSeeder.TRIAL_ADMIN_EMAIL, "Entrepreneur", "trialing", 5);
        add("suspended", LocalDevSeeder.SUSPENDED_ADMIN_EMAIL, "Corporate", "canceled", 120);
        add("invited", "paid.invitation@demo.test", "Growth", "active", 2);
        add("unlinked", "paid.no.account@demo.test", "Entrepreneur", "active", 1);
    }

    private void add(String name, String email, String planName, String status, int daysOld) {
        PlanCatalog.Plan plan = PlanCatalog.all().stream()
                .filter(each -> each.name().equals(planName) && each.interval().equals(PlanCatalog.MONTH)).findFirst().orElseThrow();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        String id = "sub_local_" + name;
        subscriptions.put(id, new Subscription(id, "cus_local_" + name, email, status, "si_local_" + name, plan.priceId(), plan.interval(),
                plan.amount(), "USD", now.plusDays(12), "trialing".equals(status) ? now.plusDays(9) : null, false, now.minusDays(daysOld), false));
    }

    @Override
    public void ping() {
        // Always there
    }

    @Override
    public Optional<Subscription> subscription(String subscriptionId) {
        return Optional.ofNullable(subscriptions.get(subscriptionId));
    }

    @Override
    public List<Subscription> runningSubscriptions() {
        return subscriptions.values().stream().filter(Subscription::running).toList();
    }

    @Override
    public List<Invoice> invoices(String subscriptionId, int howMany) {
        Subscription subscription = subscriptions.get(subscriptionId);
        if (subscription == null || subscription.trialEnd() != null) {
            return List.of();
        }
        return IntStream.range(0, Math.min(3, howMany)).mapToObj(month -> new Invoice("in_" + subscriptionId + "_" + month, "DEMO-000" + (3 - month),
                subscription.currentPeriodEnd().minusMonths(month + 1L), subscription.amount(), subscription.currency(), "paid", null)).toList();
    }

    @Override
    public Subscription changePlan(String subscriptionId, String itemId, String priceId) throws InvalidRequestException {
        PlanCatalog.Plan plan = PlanCatalog.find(priceId).orElseThrow();
        return change(subscriptionId, old -> with(old, plan.priceId(), plan.interval(), plan.amount(), old.trialEnd(), old.cancelAtPeriodEnd()));
    }

    @Override
    public Subscription setCancelAtPeriodEnd(String subscriptionId, boolean cancel) throws InvalidRequestException {
        return change(subscriptionId, old -> with(old, old.priceId(), old.interval(), old.amount(), old.trialEnd(), cancel));
    }

    @Override
    public Subscription setTrialEnd(String subscriptionId, Instant trialEnd) throws InvalidRequestException {
        return change(subscriptionId, old -> with(old, old.priceId(), old.interval(), old.amount(),
                LocalDateTime.ofInstant(trialEnd, ZoneOffset.UTC), old.cancelAtPeriodEnd()));
    }

    private Subscription change(String subscriptionId, UnaryOperator<Subscription> change) throws InvalidRequestException {
        Subscription changed = subscriptions.computeIfPresent(subscriptionId, (id, old) -> change.apply(old));
        if (changed == null) {
            throw new InvalidRequestException("No such subscription: " + subscriptionId, "id", null, "resource_missing", 404, null);
        }
        return changed;
    }

    private static Subscription with(Subscription old, String priceId, String interval, BigDecimal amount, LocalDateTime trialEnd, boolean cancel) {
        return new Subscription(old.id(), old.customerId(), old.email(), old.status(), old.itemId(), priceId, interval, amount, old.currency(),
                trialEnd != null ? trialEnd : old.currentPeriodEnd(), trialEnd, cancel, old.createdAt(), old.liveMode());
    }

    @Override
    public Optional<Event> event(String eventId) {
        if (!FAILED_EVENT.equals(eventId)) {
            return Optional.empty();
        }
        return Optional.of(ApiResource.GSON.fromJson("""
                {"id": "%s", "object": "event", "type": "customer.subscription.updated", "data": {"object":
                {"id": "sub_local_demo", "object": "subscription", "customer": "cus_local_demo", "status": "active"}}}
                """.formatted(FAILED_EVENT), Event.class));
    }
}
