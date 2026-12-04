package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.service.StripeGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.stripe.exception.AuthenticationException;
import com.stripe.exception.InvalidRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** What the owner does with a company's subscription: Stripe first, and nothing saved when it refuses. */
class PlatformSubscriptionApiTest extends StripeApiSupport {

    private static String path(Site site, String action) {
        return "/api/platform/companies/" + site.companyId + "/subscription" + (action.isEmpty() ? "" : "/" + action);
    }

    private Reply act(String session, Site site, String action, Object... body) throws Exception {
        Map<String, Object> fields = new HashMap<>();
        for (int i = 0; i < body.length; i += 2) {
            fields.put((String) body[i], body[i + 1]);
        }
        fields.putIfAbsent("reason", REASON);
        return post(session, path(site, action), fields);
    }

    private static JsonNode ok(Reply reply) throws Exception {
        assertEquals(200, reply.status, reply.body());
        return reply.json();
    }

    private void neverChanged() throws Exception {
        verify(stripeGateway, never()).changePlan(any(), any(), any());
        verify(stripeGateway, never()).setCancelAtPeriodEnd(any(), anyBoolean());
        verify(stripeGateway, never()).setTrialEnd(any(), any());
    }

    private String today(int daysLater) {
        return utcNow().toLocalDate().plusDays(daysLater).toString();
    }

    /** Every action of the panel that changes something at Stripe or here, as the panel would send it. */
    private Map<String, Object[]> actions() {
        return Map.of("sync", new Object[0], "change-plan", new Object[]{"priceId", CORPORATE}, "cancel", new Object[0],
                "resume", new Object[0], "extend-trial", new Object[]{"until", today(30)}, "link", new Object[]{"subscriptionId", "sub_other"});
    }

    // --- Reading ---

    @Test
    @DisplayName("The subscription as Stripe has it, with its last invoices")
    void view() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        StripeGateway.Subscription stripe = has(site, "trialing", GROWTH);
        when(stripeGateway.invoices(stripe.id(), 12)).thenReturn(List.of(
                new StripeGateway.Invoice("in_1", "A-1", utcNow(), new BigDecimal("49.00"), "USD", "paid", "https://invoice.stripe.test/1")));
        JsonNode view = ok(get(session, path(site, "")));
        assertEquals(Set.of("amount", "available", "cancelAtPeriodEnd", "currency", "currentPeriodEnd", "dashboardUrl", "error", "interval", "invoices",
                "linked", "planName", "priceId", "status", "trialEnd"), names(view));
        assertTrue(view.get("linked").asBoolean());
        assertTrue(view.get("available").asBoolean());
        assertEquals("trialing", view.get("status").asText());
        assertEquals("Growth", view.get("planName").asText());
        assertEquals(GROWTH, view.get("priceId").asText());
        assertEquals("https://dashboard.stripe.com/test/subscriptions/" + stripe.id(), view.get("dashboardUrl").asText());
        assertEquals(Set.of("amount", "currency", "date", "hostedUrl", "id", "number", "status"), names(view.at("/invoices/0")));
        refused(get(session, "/api/platform/companies/999999/subscription"), 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("A company without Stripe's ids is not linked, and Stripe is not asked")
    void notLinked() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        site.change(company -> company.setStripeSubscriptionId(null));
        JsonNode view = ok(get(session, path(site, "")));
        assertFalse(view.get("linked").asBoolean());
        assertFalse(view.get("available").asBoolean());
        assertTrue(view.get("error").isNull());
        for (String action : List.of("sync", "change-plan", "cancel", "resume", "extend-trial")) {
            refused(act(session, site, action, actions().get(action)), 409, "NOT_LINKED");
        }
        verifyNoInteractions(stripeGateway);
    }

    @Test
    @DisplayName("When Stripe does not answer, the screen says so and shows no part of the key")
    void stripeDown() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        when(stripeGateway.subscription(anyString())).thenThrow(down());
        Reply reply = get(session, path(site, ""));
        JsonNode view = ok(reply);
        assertTrue(view.get("linked").asBoolean());
        assertFalse(view.get("available").asBoolean());
        assertTrue(view.get("error").asText().startsWith("Stripe did not answer"));
        assertFalse(reply.body().contains("sk_test"));
        reset(stripeGateway);
        when(stripeGateway.subscription(anyString())).thenThrow(new AuthenticationException("Invalid API Key provided: sk_live_abc", null, null, 401));
        reply = get(session, path(site, ""));
        assertEquals("Stripe does not accept our key.", reply.text("error"));
        assertFalse(reply.body().contains("sk_live"));
        reset(stripeGateway);
        assertEquals("Stripe has no subscription with that id.", get(session, path(site, "")).text("error")); // deleted there
    }

    // --- Actions ---

    @Test
    @DisplayName("Sync copies Stripe's status and plan, changes nothing there, and is audited without a reason")
    void sync() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        has(site, "past_due", CORPORATE);
        JsonNode view = ok(call(session, HttpMethod.POST, path(site, "sync"), null));
        assertEquals("past_due", view.get("status").asText());
        assertEquals(SubscriptionStatus.PAST_DUE, site.company().getSubscriptionStatus());
        assertEquals("Corporate", site.company().getSubscriptionPlan());
        assertEquals(CORPORATE, site.company().getPlanPriceId());
        assertEquals("SUBSCRIPTION_SYNCED", owner.auditActions().get(0));
        assertEquals(site.companyId, owner.audit().get(0).getCompanyId());
        assertEquals(site.company().getStripeSubscriptionId(), owner.audit().get(0).getTarget());
        assertTrue(owner.audit().get(0).getDetails().endsWith("-> past_due, Corporate (month)"), owner.audit().get(0).getDetails());
        neverChanged();
    }

    @Test
    @DisplayName("Changing the plan: told to Stripe with the audit already written, then the company has it")
    void changePlan() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        StripeGateway.Subscription stripe = has(site, "active", GROWTH);
        AtomicReference<List<String>> auditedBefore = new AtomicReference<>();
        when(stripeGateway.changePlan(stripe.id(), stripe.itemId(), CORPORATE)).thenAnswer(call -> {
            auditedBefore.set(owner.auditActions()); // in the same transaction
            return subscription(stripe.id(), stripe.customerId(), stripe.email(), "active", CORPORATE);
        });
        JsonNode view = ok(act(session, site, "change-plan", "priceId", CORPORATE));
        assertEquals("Corporate", view.get("planName").asText());
        assertEquals("PLAN_CHANGED", auditedBefore.get().get(0));
        assertEquals("Corporate", site.company().getSubscriptionPlan());
        assertEquals(CORPORATE, site.company().getPlanPriceId());
        assertEquals(REASON, owner.audit().get(0).getReason());
        assertEquals("Growth (month) -> Corporate (month)", owner.audit().get(0).getDetails());
        refused(act(session, site, "change-plan", "priceId", GROWTH), 409, "NO_CHANGE");
        for (String unknown : new String[]{"price_other", "", null}) {
            refused(act(session, site, "change-plan", "priceId", unknown), 400, "UNKNOWN_PLAN");
        }
    }

    @Test
    @DisplayName("Cancel ends it with its period and resume takes that back")
    void cancelAndResume() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        StripeGateway.Subscription stripe = has(site, "active", GROWTH);
        refused(act(session, site, "resume"), 409, "NO_CHANGE");
        when(stripeGateway.setCancelAtPeriodEnd(stripe.id(), true)).thenReturn(ending(stripe, true));
        assertTrue(ok(act(session, site, "cancel")).get("cancelAtPeriodEnd").asBoolean());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus()); // until then
        assertEquals("SUBSCRIPTION_CANCELED", owner.auditActions().get(0));
        assertEquals("It ends on " + stripe.currentPeriodEnd().toLocalDate(), owner.audit().get(0).getDetails());

        has(ending(stripe, true));
        refused(act(session, site, "cancel"), 409, "NO_CHANGE");
        when(stripeGateway.setCancelAtPeriodEnd(stripe.id(), false)).thenReturn(stripe);
        assertFalse(ok(act(session, site, "resume")).get("cancelAtPeriodEnd").asBoolean());
        assertEquals("SUBSCRIPTION_RESUMED", owner.auditActions().get(0));
    }

    @Test
    @DisplayName("A trial is extended to the end of a later day, 60 days from now at most")
    void extendTrial() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        has(site, "active", GROWTH);
        refused(act(session, site, "extend-trial", "until", today(20)), 409, "NOT_TRIALING");
        StripeGateway.Subscription stripe = has(site, "trialing", GROWTH); // nine days more
        for (String until : new String[]{null, today(-1), today(0), today(61), today(9)}) {
            refused(act(session, site, "extend-trial", "until", until), 400, "INVALID_DATE");
        }
        assertEquals(400, act(session, site, "extend-trial", "until", "tomorrow").status);
        when(stripeGateway.setTrialEnd(any(), any())).thenReturn(stripe);
        ok(act(session, site, "extend-trial", "until", today(60)));
        verify(stripeGateway).setTrialEnd(stripe.id(), Instant.parse(today(60) + "T23:59:59Z"));
        assertEquals("TRIAL_EXTENDED", owner.auditActions().get(0));
        assertEquals(LocalDate.parse(today(9)) + " -> " + today(60), owner.audit().get(0).getDetails());
        assertEquals(SubscriptionStatus.TRIALING, site.company().getSubscriptionStatus());
    }

    @Test
    @DisplayName("Linking gives the company that subscription, its customer, its status and its plan")
    void link() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        String old = site.company().getStripeSubscriptionId();
        String id = unique("sub_free_");
        String invited = unique("invited") + "@link.test";
        invitation(invited, id);
        has(subscription(id, "cus_of_" + id, "p@company.test", "trialing", CORPORATE));
        JsonNode view = ok(act(session, site, "link", "subscriptionId", "  " + id + " "));
        assertTrue(view.get("linked").asBoolean());
        Company company = site.company();
        assertEquals(id, company.getStripeSubscriptionId());
        assertEquals("cus_of_" + id, company.getStripeCustomerId());
        assertEquals(SubscriptionStatus.TRIALING, company.getSubscriptionStatus());
        assertEquals("Corporate", company.getSubscriptionPlan());
        assertTrue(invitations(invited).isEmpty(), "Nobody else may register with it");
        assertEquals("SUBSCRIPTION_LINKED", owner.auditActions().get(0));
        assertTrue(owner.audit().get(0).getDetails().startsWith(old + " -> " + id), owner.audit().get(0).getDetails());
        assertTrue(owner.audit().get(0).getDetails().contains(invited));
        refused(act(session, site, "link", "subscriptionId", id), 409, "NO_CHANGE");
        neverChanged();
    }

    @Test
    @DisplayName("A subscription of another company, or of its customer, cannot be linked")
    void linkOfAnother() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        Site other = new Site();
        String old = site.company().getStripeSubscriptionId();
        has(other, "active", CORPORATE);
        Reply reply = act(session, site, "link", "subscriptionId", other.company().getStripeSubscriptionId());
        refused(reply, 409, "SUBSCRIPTION_IN_USE");
        assertTrue(reply.text("message").contains("Company " + other.number));
        String second = unique("sub_second_");
        has(subscription(second, other.company().getStripeCustomerId(), null, "active", CORPORATE));
        refused(act(session, site, "link", "subscriptionId", second), 409, "SUBSCRIPTION_IN_USE");
        refused(act(session, site, "link", "subscriptionId", unique("sub_none_")), 404, "NOT_FOUND");
        for (String wrong : new String[]{null, "", "cus_1", "sub_", "sub_1/../x", "sub_1?expand[]=customer", "sub_" + "x".repeat(300)}) {
            refused(act(session, site, "link", "subscriptionId", wrong), 400, "INVALID_REQUEST");
        }
        assertEquals(old, site.company().getStripeSubscriptionId());
        assertEquals("Growth", site.company().getSubscriptionPlan());
        assertEquals(List.of("SIGNED_IN"), owner.auditActions());
    }

    // --- Refusals ---

    @Test
    @DisplayName("A subscription that ended is not changed")
    void notRunning() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        has(site, "canceled", GROWTH);
        for (String action : List.of("change-plan", "cancel", "resume", "extend-trial")) {
            refused(act(session, site, action, actions().get(action)), 409, "NOT_RUNNING");
        }
        neverChanged();
    }

    @Test
    @DisplayName("Every action except sync needs a reason, and all of them an existing company")
    void reasons() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        for (Map.Entry<String, Object[]> action : actions().entrySet()) {
            refused(post(session, "/api/platform/companies/999999/subscription/" + action.getKey(), body(action.getValue(), REASON)), 404, "NOT_FOUND");
            if (action.getKey().equals("sync")) {
                continue;
            }
            for (String reason : new String[]{null, " ", "ab", "x".repeat(301)}) {
                refused(post(session, path(site, action.getKey()), body(action.getValue(), reason)), 400, "INVALID_REASON");
            }
        }
        verifyNoInteractions(stripeGateway);
    }

    private static Map<String, Object> body(Object[] fields, String reason) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < fields.length; i += 2) {
            body.put((String) fields[i], fields[i + 1]);
        }
        body.put("reason", reason);
        return body;
    }

    @Test
    @DisplayName("When Stripe fails, reading or changing, nothing is saved or audited")
    void stripeFails() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        site.change(company -> company.setSubscriptionStatus(SubscriptionStatus.PAST_DUE));
        List<String> before = owner.auditActions();

        when(stripeGateway.subscription(anyString())).thenThrow(down());
        for (Map.Entry<String, Object[]> action : actions().entrySet()) {
            refused(act(session, site, action.getKey(), action.getValue()), 502, "STRIPE_ERROR");
        }

        reset(stripeGateway);
        StripeGateway.Subscription stripe = has(site, "trialing", GROWTH);
        InvalidRequestException refusal = new InvalidRequestException("No such price", "price", null, "resource_missing", 400, null);
        when(stripeGateway.changePlan(any(), any(), any())).thenThrow(refusal);
        when(stripeGateway.setCancelAtPeriodEnd(any(), anyBoolean())).thenThrow(down());
        when(stripeGateway.setTrialEnd(any(), any())).thenThrow(down());
        Reply reply = act(session, site, "change-plan", "priceId", CORPORATE);
        refused(reply, 502, "STRIPE_ERROR");
        assertEquals("Stripe refused it: No such price", reply.text("message"));
        refused(act(session, site, "cancel"), 502, "STRIPE_ERROR");
        refused(act(session, site, "extend-trial", "until", today(30)), 502, "STRIPE_ERROR");
        has(ending(stripe, true));
        refused(act(session, site, "resume"), 502, "STRIPE_ERROR");

        assertEquals(SubscriptionStatus.PAST_DUE, site.company().getSubscriptionStatus());
        assertEquals("Growth", site.company().getSubscriptionPlan());
        assertNull(site.company().getPlanPriceId());
        assertEquals(before, owner.auditActions());
    }

    @Test
    @DisplayName("What was done stays done when only the invoices cannot be read afterwards")
    void invoicesFail() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        StripeGateway.Subscription stripe = has(site, "active", GROWTH);
        when(stripeGateway.setCancelAtPeriodEnd(stripe.id(), true)).thenReturn(ending(stripe, true));
        when(stripeGateway.invoices(anyString(), anyInt())).thenThrow(down());
        JsonNode view = ok(act(session, site, "cancel"));
        assertTrue(view.get("available").asBoolean());
        assertTrue(view.get("cancelAtPeriodEnd").asBoolean());
        assertTrue(view.get("error").asText().startsWith("The invoices could not be read."));
        assertEquals("SUBSCRIPTION_CANCELED", owner.auditActions().get(0));
    }

    @Test
    @DisplayName("A company's own people cannot touch any of it")
    void companyPeople() throws Exception {
        Site site = new Site();
        for (String action : actions().keySet()) {
            for (String token : Arrays.asList(null, jwt(site.admin), jwt(site.worker))) {
                refused(act(token, site, action, actions().get(action)), 401, "PLATFORM_SIGN_IN");
            }
        }
        verifyNoInteractions(stripeGateway);
    }
}
