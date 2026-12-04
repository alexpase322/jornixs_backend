package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Payment;
import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.stripe.net.Webhook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What Stripe tells the application: each event is recorded, and done once whatever the order. */
class StripeWebhookApiTest extends StripeApiSupport {

    @Autowired TransactionTemplate transaction;

    private static void processed(StripeEvent event) {
        assertEquals(StripeEvent.PROCESSED, event.getStatus(), event.getError());
        assertNull(event.getError());
    }

    private static void ignored(StripeEvent event, String why) {
        assertEquals(StripeEvent.IGNORED, event.getStatus(), event.getError());
        assertTrue(event.getError().contains(why), event.getError());
    }

    private static void failed(StripeEvent event, String why) {
        assertEquals(StripeEvent.FAILED, event.getStatus(), event.getError());
        assertTrue(event.getError().contains(why), event.getError());
    }

    private Reply retry(String session, long id) throws Exception {
        return post(session, "/api/platform/stripe-events/" + id + "/retry", Map.of());
    }

    // --- The door ---

    @Test
    @DisplayName("An event that Stripe did not sign is refused and not recorded")
    void signature() throws Exception {
        Site site = new Site();
        Sent event = updated(site, "canceled", null);
        String payload = event.json();
        long now = System.currentTimeMillis() / 1000;
        String good = Webhook.Util.computeHmacSha256("whsec_not_used", now + "." + payload);
        for (String signature : List.of("x", "t=" + now + ",v1=00", "t=" + (now - 4000) + ",v1=" + good,
                "t=" + now + ",v1=" + Webhook.Util.computeHmacSha256("whsec_other", now + "." + payload))) {
            assertEquals(400, webhook(payload, signature).status, signature);
        }
        assertEquals(400, webhook(payload + " ", "t=" + now + ",v1=" + good).status);
        assertTrue(stripeEventRepository.findIdByEventId(event.id).isEmpty());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
    }

    @Test
    @DisplayName("What is recorded of an event: who it is about, when, and what became of it")
    void recorded() throws Exception {
        Site site = new Site();
        Sent event = new Sent("invoice.payment_succeeded", Map.of("id", unique("in_"), "customer", Map.of("id", site.company().getStripeCustomerId()),
                "amount_paid", 4900, "currency", "usd", "customer_email", "Payer@Company.test"), utcNow().minusHours(2));
        StripeEvent row = event.outcome();
        processed(row);
        assertEquals("invoice.payment_succeeded", row.getType());
        assertEquals(event.object.get("id"), row.getObjectId());
        assertEquals(site.company().getStripeCustomerId(), row.getCustomerId());
        assertEquals("Payer@Company.test", row.getEmail());
        assertEquals(event.created, row.getStripeCreatedAt());
        assertEquals(utcNow(), row.getReceivedAt());
        assertEquals(1, row.getAttempts());
    }

    @Test
    @DisplayName("Other kinds of events are recorded and nothing is done")
    void otherKinds() throws Exception {
        StripeEvent row = event("customer.created", Map.of("id", "cus_y", "object", "customer", "email", "a@b.test")).outcome();
        ignored(row, "nothing with this kind");
        assertEquals("cus_y", row.getCustomerId());
        assertEquals("a@b.test", row.getEmail());
    }

    // --- Payments ---

    @Test
    @DisplayName("A payment keeps its customer and when it was paid, and is stored once however many times it arrives")
    void duplicates() throws Exception {
        Site site = new Site();
        String customer = site.company().getStripeCustomerId();
        String invoice = unique("in_");
        LocalDateTime paidAt = utcNow().minusDays(3).withNano(0);
        Sent event = invoice("payment_succeeded", invoice, customer, "p@company.test", 4950, paidAt);
        processed(event.outcome());
        processed(event.outcome()); // the same event again
        ignored(invoice("payment_succeeded", invoice, customer, "p@company.test", 4950, paidAt).outcome(), "already stored");
        assertEquals(1, payments(invoice).size());
        assertEquals(1, event.row().getAttempts());
        Payment payment = payments(invoice).get(0);
        assertEquals(49.50, payment.getAmount());
        assertEquals("USD", payment.getCurrency());
        assertEquals("succeeded", payment.getStatus());
        assertEquals(customer, payment.getStripeCustomerId());
        assertEquals("p@company.test", payment.getCustomerEmail());
        assertEquals(paidAt, payment.getPaidAt());
    }

    @Test
    @DisplayName("The same event at the same time from several deliveries is done once")
    void atTheSameTime() throws Exception {
        Site site = new Site();
        String invoice = unique("in_");
        Sent event = invoice("payment_succeeded", invoice, site.company().getStripeCustomerId(), "p@company.test", 4900, null);
        ExecutorService threads = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Integer>> deliveries = IntStream.range(0, 6).mapToObj(i -> (Callable<Integer>) () -> event.arrives().status).toList();
            for (Future<Integer> delivery : threads.invokeAll(deliveries)) {
                assertEquals(200, delivery.get());
            }
        } finally {
            threads.shutdownNow();
        }
        assertEquals(1, payments(invoice).size());
        processed(event.row());
    }

    @Test
    @DisplayName("The start of a trial is not money; an invoice that could not be charged is stored once, and again when it is paid")
    void trialsAndFailures() throws Exception {
        String customer = new Site().company().getStripeCustomerId();
        String trial = unique("in_");
        processed(invoice("payment_succeeded", trial, customer, "p@company.test", 0, null).outcome());
        assertEquals("trial_started", payments(trial).get(0).getStatus());
        assertEquals(0.0, payments(trial).get(0).getAmount());

        String invoice = unique("in_");
        Sent failure = invoice("payment_failed", invoice, customer, "p@company.test", 4900, null);
        processed(failure.outcome());
        ignored(invoice("payment_failed", invoice, customer, "p@company.test", 4900, null).outcome(), "already stored as not paid");
        processed(invoice("payment_succeeded", invoice, customer, "p@company.test", 4900, null).outcome());
        List<Payment> stored = payments(invoice);
        assertEquals(List.of("failed", "succeeded"), stored.stream().map(Payment::getStatus).toList());
        assertEquals(49.0, stored.get(0).getAmount());
        assertEquals(failure.created, stored.get(0).getPaidAt());
    }

    // --- Subscriptions ---

    @Test
    @DisplayName("A subscription's event changes the status and the plan of its company, and of no other")
    void updates() throws Exception {
        Site site = new Site();
        Site other = new Site();
        processed(updated(site, "past_due", CORPORATE).outcome());
        assertEquals(SubscriptionStatus.PAST_DUE, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());
        assertEquals(CORPORATE, site.company().getPlanPriceId());
        assertEquals(SubscriptionStatus.ACTIVE, other.company().getSubscriptionStatus());
        assertEquals("Growth", other.company().getSubscriptionPlan());
        verify(stripeGateway, never()).subscription(anyString());
    }

    @Test
    @DisplayName("An event that arrives after a later one of its subscription is ignored, and nothing comes after the end")
    void outOfOrder() throws Exception {
        Site site = new Site();
        String subscription = site.company().getStripeSubscriptionId();
        String customer = site.company().getStripeCustomerId();
        LocalDateTime now = utcNow();
        processed(subscriptionEvent("updated", subscription, customer, "past_due", CORPORATE, now).outcome());
        ignored(subscriptionEvent("updated", subscription, customer, "active", GROWTH, now.minusMinutes(5)).outcome(), "later event");
        assertEquals(SubscriptionStatus.PAST_DUE, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());

        processed(subscriptionEvent("deleted", subscription, customer, "canceled", null, now.plusMinutes(1)).outcome());
        ignored(subscriptionEvent("updated", subscription, customer, "active", GROWTH, now.plusMinutes(1)).outcome(), "later event");
        assertEquals(SubscriptionStatus.CANCELED, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());
    }

    @Test
    @DisplayName("An event that changes nothing does not hide an earlier one that does")
    void otherEventsDoNotHide() throws Exception {
        Site site = new Site();
        String subscription = site.company().getStripeSubscriptionId();
        String customer = site.company().getStripeCustomerId();
        subscriptionEvent("trial_will_end", subscription, customer, "trialing", GROWTH, utcNow().plusMinutes(1)).outcome();
        processed(subscriptionEvent("updated", subscription, customer, "past_due", GROWTH, utcNow()).outcome());
        assertEquals(SubscriptionStatus.PAST_DUE, site.company().getSubscriptionStatus());
    }

    @Test
    @DisplayName("Another subscription of the same customer does not touch the company, unless its own ended")
    void otherSubscription() throws Exception {
        Site site = new Site();
        String customer = site.company().getStripeCustomerId();
        String own = site.company().getStripeSubscriptionId();
        has(site, "active", GROWTH);
        ignored(subscriptionEvent("deleted", unique("sub_old_"), customer, "canceled", null, utcNow()).outcome(), "not the subscription of the company");
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());

        ignored(subscriptionEvent("updated", unique("sub_new_"), customer, "active", CORPORATE, utcNow()).outcome(), "still running");
        assertEquals("Growth", site.company().getSubscriptionPlan());
        assertEquals(own, site.company().getStripeSubscriptionId());

        has(site, "canceled", GROWTH);
        site.change(company -> company.setSubscriptionStatus(SubscriptionStatus.CANCELED));
        String again = unique("sub_again_");
        processed(subscriptionEvent("updated", again, customer, "active", CORPORATE, utcNow()).outcome());
        assertEquals(again, site.company().getStripeSubscriptionId());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());
    }

    @Test
    @DisplayName("When the company's own subscription had ended, the end of the one it really pays counts")
    void replacedSubscription() throws Exception {
        for (String type : List.of("deleted", "updated")) {
            Site site = new Site();
            String stored = site.company().getStripeSubscriptionId();
            has(site, "canceled", GROWTH);
            processed(subscriptionEvent(type, unique("sub_real_"), site.company().getStripeCustomerId(), "unpaid", null, utcNow()).outcome());
            assertEquals(type.equals("deleted") ? SubscriptionStatus.CANCELED : SubscriptionStatus.PAST_DUE, site.company().getSubscriptionStatus());
            assertEquals(stored, site.company().getStripeSubscriptionId());
        }
    }

    @Test
    @DisplayName("Two events at the same time: the older one does not win, whichever gets the company last")
    void togetherOutOfOrder() throws Exception {
        Site site = new Site();
        String subscription = site.company().getStripeSubscriptionId();
        String customer = site.company().getStripeCustomerId();
        Sent older = subscriptionEvent("updated", subscription, customer, "past_due", GROWTH, utcNow().minusSeconds(5));
        Sent newer = subscriptionEvent("updated", subscription, customer, "active", CORPORATE, utcNow());
        ExecutorService threads = Executors.newFixedThreadPool(2);
        List<Future<Reply>> deliveries = new ArrayList<>();
        try {
            transaction.executeWithoutResult(status -> {
                companyRepository.findByIdForUpdate(site.companyId).orElseThrow();
                for (Sent each : List.of(newer, older)) {
                    deliveries.add(threads.submit(each::arrives));
                    try {
                        Thread.sleep(300); // it waits for the company
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
            });
            for (Future<Reply> delivery : deliveries) {
                assertEquals(200, delivery.get().status);
            }
        } finally {
            threads.shutdownNow();
        }
        processed(newer.row());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());
    }

    @Test
    @DisplayName("Two events of the same second: what counts is how the subscription is now")
    void sameSecond() throws Exception {
        Site site = new Site();
        processed(updated(site, "active", CORPORATE).outcome());
        has(site, "active", CORPORATE);
        processed(updated(site, "past_due", GROWTH).outcome());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());
        // Its end is its end
        reset(stripeGateway);
        processed(subscriptionEvent("deleted", site.company().getStripeSubscriptionId(), site.company().getStripeCustomerId(), "canceled", null, utcNow()).outcome());
        assertEquals(SubscriptionStatus.CANCELED, site.company().getSubscriptionStatus());
    }

    @Test
    @DisplayName("A company with a customer and no subscription takes the one that runs")
    void adopted() throws Exception {
        Site site = new Site();
        site.change(company -> company.setStripeSubscriptionId(null));
        String subscription = unique("sub_first_");
        processed(subscriptionEvent("updated", subscription, site.company().getStripeCustomerId(), "trialing", GROWTH, utcNow()).outcome());
        assertEquals(subscription, site.company().getStripeSubscriptionId());
        assertEquals(SubscriptionStatus.TRIALING, site.company().getSubscriptionStatus());
    }

    @Test
    @DisplayName("Somebody who was invited and has not registered is not an error; a customer of nobody is")
    void noCompany() throws Exception {
        String invited = unique("sub_invited_");
        invitation(unique("invited") + "@webhook.test", invited);
        ignored(subscriptionEvent("updated", invited, invited.replace("sub_", "cus_"), "active", GROWTH, utcNow()).outcome(), "not registered yet");
        failed(subscriptionEvent("updated", unique("sub_"), "cus_nobody", "active", GROWTH, utcNow()).outcome(), "No company has the Stripe customer cus_nobody");
        // Nothing has to be done about one that is over
        ignored(subscriptionEvent("deleted", unique("sub_"), "cus_nobody", "canceled", null, utcNow()).outcome(), "not running, and no company has it");
        ignored(subscriptionEvent("updated", unique("sub_"), "cus_nobody", "unpaid", GROWTH, utcNow()).outcome(), "not running, and no company has it");
    }

    // --- Subscribing ---

    @Test
    @DisplayName("Who subscribes gets an invitation; who had one keeps it, with the new plan and a new link")
    void invited() throws Exception {
        String email = unique("buyer") + "@webhook.test";
        String subscription = unique("sub_");
        processed(checkout(email, GROWTH, "cus_" + subscription, subscription).outcome());
        RegistrationInvitation first = invitations(email).get(0);
        assertEquals(subscription, first.getStripeSubscriptionId());
        verify(emailService).sendCompanyRegistrationInvite(email, first.getToken());

        String second = unique("sub_");
        pass(Duration.ofMinutes(1));
        processed(checkout(email.toUpperCase(), CORPORATE, "cus_" + second, second).outcome());
        assertEquals(1, invitations(email).size());
        RegistrationInvitation now = invitations(email).get(0);
        assertEquals(first.getId(), now.getId());
        assertEquals(CORPORATE, now.getPlanId());
        assertEquals(second, now.getStripeSubscriptionId());
        assertEquals("cus_" + second, now.getStripeCustomerId());
        assertNotEquals(first.getToken(), now.getToken());
        verify(emailService).sendCompanyRegistrationInvite(email, now.getToken());
    }

    @Test
    @DisplayName("The same checkout again sends no second invitation, nor does one that arrives late")
    void invitedOnce() throws Exception {
        String email = unique("buyer") + "@webhook.test";
        Sent late = checkout(email, GROWTH, unique("cus_"), unique("sub_"));
        pass(Duration.ofMinutes(5));
        Sent event = checkout(email, CORPORATE, unique("cus_"), unique("sub_"));
        processed(event.outcome());
        processed(event.outcome());
        ignored(late.outcome(), "subscribed again after this");
        verify(emailService, times(1)).sendCompanyRegistrationInvite(eq(email), anyString());
        assertEquals(CORPORATE, invitations(email).get(0).getPlanId());
    }

    @Test
    @DisplayName("A checkout without e-mail or plan waits for somebody; that of a company is ignored")
    void notInvited() throws Exception {
        failed(checkout(null, GROWTH, unique("cus_"), unique("sub_")).outcome(), "no invitation was sent");
        failed(checkout(unique("buyer") + "@webhook.test", null, unique("cus_"), unique("sub_")).outcome(), "no invitation was sent");
        Site site = new Site();
        ignored(checkout(site.admin.getEmail(), GROWTH, site.company().getStripeCustomerId(), site.company().getStripeSubscriptionId()).outcome(),
                "already belongs to the company Company " + site.number);
        verify(emailService, never()).sendCompanyRegistrationInvite(anyString(), anyString());
    }

    @Test
    @DisplayName("An e-mail that cannot be sent does not undo the invitation")
    void mailDown() throws Exception {
        doThrow(new IllegalStateException("down")).when(emailService).sendCompanyRegistrationInvite(anyString(), anyString());
        String email = unique("buyer") + "@webhook.test";
        processed(checkout(email, GROWTH, unique("cus_"), unique("sub_")).outcome());
        assertEquals(1, invitations(email).size());
    }

    // --- Failures ---

    @Test
    @DisplayName("When it fails nothing of it stays, Stripe is answered 200, and the failure is recorded without the database's words")
    void rollback() throws Exception {
        Site site = new Site();
        StripeEvent row = updated(site, "past_due", IMPOSSIBLE).outcome();
        failed(row, "The database refused it.");
        assertFalse(row.getError().contains("price_"), row.getError());
        assertEquals(1, row.getAttempts());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
        assertNull(site.company().getPlanPriceId());
    }

    @Test
    @DisplayName("A failed event that Stripe sends again is done then, as the subscription is at that moment")
    void deliveredAgain() throws Exception {
        Site site = new Site();
        Sent event = updated(site, "past_due", IMPOSSIBLE);
        failed(event.outcome(), "database");
        when(stripeGateway.subscription(anyString())).thenThrow(down());
        failed(event.outcome(), "Stripe did not answer");
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
        reset(stripeGateway);
        has(site, "trialing", CORPORATE);
        processed(event.outcome());
        assertEquals(3, event.row().getAttempts());
        assertEquals(SubscriptionStatus.TRIALING, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());
    }

    // --- The panel ---

    @Test
    @DisplayName("The list of events: by status, newest first, with their company")
    void list() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        Sent done = updated(site, "active", GROWTH);
        done.outcome();
        pass(Duration.ofSeconds(1));
        Sent wrong = updated(site, "active", IMPOSSIBLE);
        wrong.outcome();
        JsonNode all = get(session, "/api/platform/stripe-events").json();
        assertEquals(Set.of("items", "page", "size", "total"), names(all));
        assertEquals(wrong.id, all.at("/items/0/eventId").asText());
        assertEquals(done.id, all.at("/items/1/eventId").asText());
        assertEquals(site.companyId, all.at("/items/0/companyId").asLong());
        assertEquals("Company " + site.number, all.at("/items/0/companyName").asText());
        assertEquals(Set.of("attempts", "companyId", "companyName", "createdAt", "customerId", "email", "error", "eventId", "id", "receivedAt", "status", "type"),
                names(all.at("/items/0")));
        JsonNode failed = get(session, "/api/platform/stripe-events?status=FAILED&size=1").json();
        assertEquals(wrong.id, failed.at("/items/0/eventId").asText());
        assertEquals(1, failed.get("items").size());
        assertEquals(done.id, get(session, "/api/platform/stripe-events?status=PROCESSED&size=1").json().at("/items/0/eventId").asText());
        refused(get(session, "/api/platform/stripe-events?status=other"), 400, "INVALID_REQUEST");
    }

    @Test
    @DisplayName("Trying an event again reads it from Stripe, does it and is audited; one that was done is not done again")
    void triedAgain() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        Sent event = updated(site, "past_due", IMPOSSIBLE).kept();
        long id = event.outcome().getId();
        has(site, "past_due", CORPORATE);
        Reply reply = retry(session, id);
        assertEquals(200, reply.status, reply.body());
        assertEquals("PROCESSED", reply.text("status"));
        assertEquals(2, reply.json().get("attempts").asInt());
        assertEquals(site.companyId, reply.json().get("companyId").asLong());
        assertEquals(SubscriptionStatus.PAST_DUE, site.company().getSubscriptionStatus());
        assertEquals("STRIPE_EVENT_RETRIED", owner.auditActions().get(0));
        assertEquals(event.id, owner.audit().get(0).getTarget());
        assertEquals(site.companyId, owner.audit().get(0).getCompanyId());
        refused(retry(session, id), 409, "NO_CHANGE");
        assertEquals(1, owner.auditActions().stream().filter("STRIPE_EVENT_RETRIED"::equals).count());
    }

    @Test
    @DisplayName("Trying again something that fails again says so, and that is audited too")
    void failsAgain() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        String subscription = unique("sub_");
        Sent event = subscriptionEvent("updated", subscription, unique("cus_"), "active", GROWTH, utcNow()).kept();
        long id = event.outcome().getId();
        has(subscription(subscription, "cus_nobody", "nobody@webhook.test", "active", GROWTH));
        Reply reply = retry(session, id);
        assertEquals(200, reply.status, reply.body());
        assertEquals("FAILED", reply.text("status"));
        assertTrue(reply.text("error").contains("No company has the Stripe customer"));
        assertEquals("STRIPE_EVENT_RETRIED", owner.auditActions().get(0));
        // Until it is over: then there is nothing to fail
        has(subscription(subscription, "cus_nobody", "nobody@webhook.test", "canceled", GROWTH));
        assertEquals("IGNORED", retry(session, id).text("status"));
    }

    @Test
    @DisplayName("Without Stripe an event cannot be tried again: nothing is changed or audited")
    void withoutStripe() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Sent event = subscriptionEvent("updated", unique("sub_"), unique("cus_"), "active", GROWTH, utcNow());
        long id = event.outcome().getId();
        when(stripeGateway.event(any())).thenThrow(down());
        Reply reply = retry(session, id);
        refused(reply, 502, "STRIPE_ERROR");
        assertFalse(reply.body().contains("sk_test"), reply.body());
        reset(stripeGateway);
        when(stripeGateway.event(any())).thenReturn(Optional.empty());
        refused(retry(session, id), 409, "EVENT_GONE");
        refused(retry(session, 999_999), 404, "NOT_FOUND");
        assertEquals(1, event.row().getAttempts());
        assertFalse(owner.auditActions().contains("STRIPE_EVENT_RETRIED"));
    }

    @Test
    @DisplayName("A checkout tried again after its subscription ended invites nobody")
    void endedCheckout() throws Exception {
        String session = newOwner().signIn();
        String email = unique("buyer") + "@webhook.test";
        Sent event = checkout(email, IMPOSSIBLE, unique("cus_"), unique("sub_")).kept();
        failed(event.outcome(), "database");
        Reply reply = retry(session, event.row().getId());
        assertEquals("IGNORED", reply.text("status"), reply.body());
        assertTrue(invitations(email).isEmpty());
        verify(emailService, never()).sendCompanyRegistrationInvite(anyString(), anyString());
    }
}
