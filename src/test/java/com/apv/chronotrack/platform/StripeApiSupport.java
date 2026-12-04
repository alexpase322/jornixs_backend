package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Payment;
import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.repository.PaymentRepository;
import com.apv.chronotrack.repository.StripeEventRepository;
import com.apv.chronotrack.service.PlanCatalog;
import com.apv.chronotrack.service.StripeGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.net.ApiResource;
import com.stripe.net.Webhook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

/** A Stripe that says what each test tells it to, and the events it sends, signed. */
abstract class StripeApiSupport extends PlatformApiSupport {

    static final String GROWTH = price("Growth", PlanCatalog.MONTH);
    static final String CORPORATE = price("Corporate", PlanCatalog.MONTH);
    /** Too long for its column: the database refuses it. */
    static final String IMPOSSIBLE = "price_" + "x".repeat(400);
    private static final AtomicInteger NEXT = new AtomicInteger();

    @Autowired PaymentRepository paymentRepository;
    @Autowired StripeEventRepository stripeEventRepository;

    static String price(String plan, String interval) {
        return PlanCatalog.all().stream().filter(each -> each.name().equals(plan) && each.interval().equals(interval)).findFirst().orElseThrow().priceId();
    }

    /** Different from that of every other test. */
    static String unique(String name) {
        return name + NEXT.incrementAndGet();
    }

    static Set<String> names(JsonNode object) {
        Set<String> names = new TreeSet<>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }

    // --- What Stripe has ---

    StripeGateway.Subscription subscription(String id, String customerId, String email, String status, String priceId) {
        LocalDateTime now = utcNow().withNano(0);
        return new StripeGateway.Subscription(id, customerId, email, status, "si_" + id, priceId, "month", new BigDecimal("49.00"), "USD",
                now.plusDays(12), "trialing".equals(status) ? now.plusDays(9) : null, false, now.minusDays(40), false);
    }

    /** The same one, ending with its period or not. */
    static StripeGateway.Subscription ending(StripeGateway.Subscription old, boolean cancel) {
        return new StripeGateway.Subscription(old.id(), old.customerId(), old.email(), old.status(), old.itemId(), old.priceId(), old.interval(),
                old.amount(), old.currency(), old.currentPeriodEnd(), old.trialEnd(), cancel, old.createdAt(), old.liveMode());
    }

    StripeGateway.Subscription has(StripeGateway.Subscription subscription) throws StripeException {
        when(stripeGateway.subscription(subscription.id())).thenReturn(Optional.of(subscription));
        return subscription;
    }

    /** Stripe has the subscription of the company. */
    StripeGateway.Subscription has(Site site, String status, String priceId) throws StripeException {
        return has(subscription(site.company().getStripeSubscriptionId(), site.company().getStripeCustomerId(), site.admin.getEmail(), status, priceId));
    }

    static StripeException down() {
        return new ApiConnectionException("Could not connect with sk_test_secret");
    }

    // --- What it sends ---

    class Sent {
        final String id = unique("evt_test_");
        final String type;
        final Map<String, Object> object;
        final LocalDateTime created;

        Sent(String type, Map<String, Object> object, LocalDateTime created) {
            this.type = type;
            this.object = object;
            this.created = created.withNano(0);
        }

        String json() throws Exception {
            return objectMapper.writeValueAsString(Map.of("id", id, "object", "event", "api_version", "2025-03-31.basil", "type", type,
                    "created", created.toEpochSecond(ZoneOffset.UTC), "data", Map.of("object", object)));
        }

        Reply arrives() throws Exception {
            long now = System.currentTimeMillis() / 1000;
            String payload = json();
            return webhook(payload, "t=" + now + ",v1=" + Webhook.Util.computeHmacSha256("whsec_not_used", now + "." + payload));
        }

        /** It arrived, and this is what became of it. */
        StripeEvent outcome() throws Exception {
            Reply reply = arrives();
            assertEquals(200, reply.status, reply.body());
            return row();
        }

        StripeEvent row() {
            return stripeEventRepository.findIdByEventId(id).flatMap(stripeEventRepository::findById).orElseThrow();
        }

        /** Stripe still has it. */
        Sent kept() throws Exception {
            when(stripeGateway.event(id)).thenReturn(Optional.of(ApiResource.GSON.fromJson(json(), Event.class)));
            return this;
        }
    }

    Reply webhook(String payload, String signature) throws Exception {
        return send(MockMvcRequestBuilders.post("/api/webhooks/stripe").header("Stripe-Signature", signature)
                .contentType(MediaType.APPLICATION_JSON).content(payload));
    }

    Sent event(String type, Map<String, Object> object) {
        return new Sent(type, object, utcNow());
    }

    Sent subscriptionEvent(String type, String subscriptionId, String customerId, String status, String priceId, LocalDateTime created) {
        Map<String, Object> object = new HashMap<>(Map.of("id", subscriptionId, "object", "subscription", "customer", customerId, "status", status));
        if (priceId != null) {
            object.put("items", Map.of("data", List.of(Map.of("price", Map.of("id", priceId)))));
        }
        return new Sent("customer.subscription." + type, object, created);
    }

    Sent updated(Site site, String status, String priceId) {
        return subscriptionEvent("updated", site.company().getStripeSubscriptionId(), site.company().getStripeCustomerId(), status, priceId, utcNow());
    }

    Sent checkout(String email, String priceId, String customerId, String subscriptionId) {
        Map<String, Object> object = new HashMap<>(Map.of("id", unique("cs_test_"), "object", "checkout.session",
                "customer", customerId, "subscription", subscriptionId));
        if (email != null) {
            object.put("customer_details", Map.of("email", email));
        }
        if (priceId != null) {
            object.put("client_reference_id", priceId);
        }
        return event("checkout.session.completed", object);
    }

    Sent invoice(String type, String invoiceId, String customerId, String email, int cents, LocalDateTime paidAt) {
        boolean paid = type.equals("payment_succeeded");
        Map<String, Object> object = new HashMap<>(Map.of("id", invoiceId, "object", "invoice", "customer", customerId, "currency", "usd",
                "amount_paid", paid ? cents : 0, "amount_due", cents, "customer_email", email));
        if (paidAt != null) {
            object.put("status_transitions", Map.of("paid_at", paidAt.toEpochSecond(ZoneOffset.UTC)));
        }
        return event("invoice." + type, object);
    }

    // --- What was stored ---

    /** Oldest first. */
    List<Payment> payments(String invoiceId) {
        return paymentRepository.findAll().stream().filter(payment -> invoiceId.equals(payment.getStripeSessionId())).toList();
    }

    List<RegistrationInvitation> invitations(String email) {
        return invitationRepository.findAll().stream().filter(invitation -> invitation.getEmail().equalsIgnoreCase(email)).toList();
    }

    /** @param subscriptionId null when it was not paid */
    RegistrationInvitation invitation(String email, String subscriptionId) {
        RegistrationInvitation invitation = new RegistrationInvitation();
        invitation.setEmail(email);
        invitation.setToken("secret-token-of-" + email);
        invitation.setPlanId(GROWTH);
        invitation.setCreatedAt(utcNow());
        invitation.setExpiryDate(LocalDateTime.now().plusDays(1));
        if (subscriptionId != null) {
            invitation.setStripeSubscriptionId(subscriptionId);
            invitation.setStripeCustomerId(subscriptionId.replace("sub_", "cus_"));
        }
        return invitationRepository.save(invitation);
    }
}
