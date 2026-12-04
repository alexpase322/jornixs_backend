package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.Payment;
import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.service.StripeGateway;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Payments, invitations of companies, and who pays without an account. */
class PlatformBillingApiTest extends StripeApiSupport {

    private static final String INVITATIONS = "/api/platform/invitations";

    private Payment payment(String customerId, String email, String invoice, String status, double amount, String currency, LocalDateTime paidAt) {
        Payment payment = new Payment();
        payment.setStripeCustomerId(customerId);
        payment.setCustomerEmail(email);
        payment.setStripeSessionId(invoice);
        payment.setStatus(status);
        payment.setAmount(amount);
        payment.setCurrency(currency);
        payment.setPaidAt(paidAt);
        return paymentRepository.save(payment);
    }

    private static List<String> all(JsonNode items, String field) {
        List<String> values = new ArrayList<>();
        items.forEach(item -> values.add(item.get(field).asText()));
        return values;
    }

    private Map<String, Object> free(String email, String priceId, Object until) {
        Map<String, Object> body = new HashMap<>();
        body.put("email", email);
        body.put("priceId", priceId);
        body.put("freeAccessUntil", until);
        body.put("reason", REASON);
        return body;
    }

    private String day(int later) {
        return utcNow().toLocalDate().plusDays(later).toString();
    }

    private JsonNode row(String session, String email) throws Exception {
        for (JsonNode row : get(session, INVITATIONS).json()) {
            if (row.get("email").asText().equals(email)) {
                return row;
            }
        }
        return null;
    }

    private static Map<String, Object> reason(String reason) {
        Map<String, Object> body = new HashMap<>();
        body.put("reason", reason);
        return body;
    }

    // --- Payments ---

    @Test
    @DisplayName("Payments of a company: those of its customer, and old ones by the e-mail of its administrator; each with its totals")
    void payments() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        Site other = new Site();
        String customer = site.company().getStripeCustomerId();
        LocalDateTime now = utcNow();
        String n = "_" + site.number;
        payment(customer, "billing@else.test", "in_a" + n, "succeeded", 49, "usd", now.minusDays(1));
        payment(customer, "billing@else.test", "in_a" + n, "succeeded", 49, "USD", now.minusDays(2)); // told twice
        payment(null, site.admin.getEmail().toUpperCase(), "in_b" + n, "succeeded", 19, "USD", now.minusDays(3));
        payment(customer, null, "in_c" + n, "failed", 99, "USD", now.minusDays(4));
        payment(customer, null, "in_d" + n, "trial_started", 0, "USD", now.minusDays(5));
        payment(customer, null, "in_e" + n, "succeeded", 10, "eur", now.minusDays(6));
        payment(other.company().getStripeCustomerId(), site.admin.getEmail(), "in_f" + n, "succeeded", 500, "USD", now); // the other's

        String of = "/api/platform/payments?companyId=" + site.companyId;
        JsonNode all = get(session, of).json();
        assertEquals(Set.of("items", "page", "size", "total", "totals"), names(all));
        assertEquals(List.of("in_a" + n, "in_a" + n, "in_b" + n, "in_c" + n, "in_d" + n, "in_e" + n), all(all.get("items"), "invoiceId"));
        assertEquals(6, all.get("total").asInt());
        for (JsonNode item : all.get("items")) {
            assertEquals(site.companyId, item.get("companyId").asLong());
        }
        assertEquals(Set.of("amount", "companyId", "companyName", "currency", "customerEmail", "date", "id", "invoiceId", "status"), names(all.at("/items/0")));
        assertEquals(List.of("EUR", "USD"), all(all.get("totals"), "currency"));
        assertEquals(new BigDecimal("68.0"), all.at("/totals/1/succeeded").decimalValue().setScale(1));
        assertEquals(99, all.at("/totals/1/failed").asInt());
        assertEquals(10, all.at("/totals/0/succeeded").asInt());

        // The totals are of every page
        JsonNode page = get(session, of + "&size=2&page=1").json();
        assertEquals(List.of("in_b" + n, "in_c" + n), all(page.get("items"), "invoiceId"));
        assertEquals(all.get("totals"), page.get("totals"));
        JsonNode failed = get(session, of + "&status=failed").json();
        assertEquals(List.of("in_c" + n), all(failed.get("items"), "invoiceId"));
        assertEquals(0, failed.at("/totals/0/succeeded").asInt());
        assertEquals(List.of("in_b" + n, "in_c" + n), all(get(session, of + "&from=" + day(-4) + "&to=" + day(-3)).json().get("items"), "invoiceId"));
        assertEquals(List.of("in_d" + n), all(get(session, of + "&status=trial_started").json().get("items"), "invoiceId"));
        assertEquals(0, get(session, "/api/platform/payments?companyId=999999").json().get("total").asInt());
    }

    @Test
    @DisplayName("Without a company they are of everyone, also of who has no company; a wrong filter is refused")
    void everyonesPayments() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        String n = "_all_" + site.number;
        payment("cus_nobody", "nobody@else.test", "in_x" + n, "succeeded", 1, null, LocalDateTime.parse("1980-01-01T23:59:59"));
        payment(site.company().getStripeCustomerId(), null, "in_y" + n, "succeeded", 1, "USD", LocalDateTime.parse("1980-01-01T00:00"));
        JsonNode items = get(session, "/api/platform/payments?from=1980-01-01&to=1980-01-01").json().get("items");
        assertEquals(List.of("in_x" + n, "in_y" + n), all(items, "invoiceId"));
        assertTrue(items.get(0).get("companyId").isNull());
        assertEquals("USD", items.get(0).get("currency").asText());
        assertEquals("Company " + site.number, items.get(1).get("companyName").asText());
        for (String wrong : List.of("status=paid", "from=yesterday", "to=2026-13-01", "companyId=x")) {
            assertEquals(400, get(session, "/api/platform/payments?" + wrong).status, wrong);
        }
    }

    @Test
    @DisplayName("What Stripe tells is in the payments of the company")
    void fromTheWebhook() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        String invoice = unique("in_hook_");
        invoice("payment_succeeded", invoice, site.company().getStripeCustomerId(), "someone@else.test", 4900, utcNow()).outcome();
        JsonNode payments = get(session, "/api/platform/payments?companyId=" + site.companyId).json();
        assertEquals(List.of(invoice), all(payments.get("items"), "invoiceId"));
        assertEquals(49, payments.at("/totals/0/succeeded").asInt());
    }

    @Test
    @DisplayName("The list asks the database the same however many payments there are")
    void constantStatements() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        String path = "/api/platform/payments?companyId=" + site.companyId;
        payment(site.company().getStripeCustomerId(), null, "in_s" + site.number, "succeeded", 1, "USD", utcNow());
        get(session, path);
        long few = statements(() -> get(session, path));
        for (int i = 0; i < 20; i++) {
            payment(site.company().getStripeCustomerId(), null, "in_s" + site.number + "_" + i, "succeeded", 1, "USD", utcNow());
        }
        assertEquals(few, statements(() -> get(session, path)));
    }

    // --- Invitations ---

    @Test
    @DisplayName("Inviting a company that does not pay: the e-mail goes out, it is listed without its link, and it registers")
    void invite() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        String email = unique("free") + "@invite.test";
        Reply reply = post(session, INVITATIONS, free("  " + email.toUpperCase() + " ", CORPORATE, day(90)));
        assertEquals(204, reply.status, reply.body());
        RegistrationInvitation stored = invitations(email).get(0);
        assertEquals(email, stored.getEmail());
        assertEquals(LocalDate.parse(day(90)), stored.getFreeAccessUntil());
        assertNull(stored.getStripeSubscriptionId());
        verify(emailService).sendCompanyRegistrationInvite(email, stored.getToken());
        JsonNode row = row(session, email);
        assertEquals(Set.of("createdAt", "email", "emailInUse", "expired", "expiresAt", "freeAccessUntil", "id", "paid", "planName", "priceId"), names(row));
        assertEquals("Corporate", row.get("planName").asText());
        assertEquals(day(90), row.get("freeAccessUntil").asText());
        assertFalse(row.get("paid").asBoolean());
        assertFalse(row.get("emailInUse").asBoolean());
        assertFalse(get(session, INVITATIONS).body().contains(stored.getToken()));
        assertEquals("COMPANY_INVITED", owner.auditActions().get(0));
        assertEquals(email, owner.audit().get(0).getTarget());
        assertEquals("Corporate, free until " + day(90), owner.audit().get(0).getDetails());
        refused(post(session, INVITATIONS, free(email.toUpperCase(), CORPORATE, day(90))), 409, "ALREADY_INVITED");
    }

    @Test
    @DisplayName("An invitation that is not right is refused and sends nothing")
    void inviteRefused() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        String email = unique("free") + "@invite.test";
        for (String wrong : new String[]{null, "", "not-an-email", "a@b", "a b@c.test"}) {
            refused(post(session, INVITATIONS, free(wrong, GROWTH, day(1))), 400, "INVALID_EMAIL");
        }
        for (String wrong : new String[]{null, "", "price_other"}) {
            refused(post(session, INVITATIONS, free(email, wrong, day(1))), 400, "UNKNOWN_PLAN");
        }
        for (String wrong : new String[]{null, day(-1), "2999-01-01"}) {
            refused(post(session, INVITATIONS, free(email, GROWTH, wrong)), 400, "INVALID_DATE");
        }
        Map<String, Object> noReason = free(email, GROWTH, day(1));
        noReason.put("reason", " ");
        refused(post(session, INVITATIONS, noReason), 400, "INVALID_REASON");
        refused(post(session, INVITATIONS, free(site.worker.getEmail().toUpperCase(), GROWTH, day(1))), 409, "EMAIL_IN_USE");
        assertTrue(invitations(email).isEmpty());
        assertFalse(owner.auditActions().contains("COMPANY_INVITED"));
        verify(emailService, never()).sendCompanyRegistrationInvite(anyString(), anyString());
    }

    @Test
    @DisplayName("Resending gives a new link for seven days, and the old one stops working")
    void resend() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        String email = unique("paid") + "@invite.test";
        RegistrationInvitation old = invitation(email, unique("sub_"));
        old.setExpiryDate(LocalDateTime.now().minusYears(30));
        invitationRepository.save(old);
        assertTrue(row(session, email).get("expired").asBoolean());
        assertTrue(row(session, email).get("paid").asBoolean());
        assertEquals(204, post(session, INVITATIONS + "/" + old.getId() + "/resend", reason(REASON)).status);
        RegistrationInvitation now = invitations(email).get(0);
        assertNotEquals(old.getToken(), now.getToken());
        assertTrue(now.getExpiryDate().isAfter(LocalDateTime.now().plusDays(6)));
        assertEquals(old.getStripeSubscriptionId(), now.getStripeSubscriptionId());
        verify(emailService).sendCompanyRegistrationInvite(email, now.getToken());
        assertTrue(invitationRepository.findByToken(old.getToken()).isEmpty());
        assertEquals("COMPANY_INVITATION_RESENT", owner.auditActions().get(0));
        refused(post(session, INVITATIONS + "/" + old.getId() + "/resend", reason(null)), 400, "INVALID_REASON");
        refused(post(session, INVITATIONS + "/999999/resend", reason(REASON)), 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("An invitation whose e-mail somebody has is marked, and is not sent again")
    void emailInUse() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        RegistrationInvitation invitation = invitation(site.worker.getEmail(), null);
        assertTrue(row(session, site.worker.getEmail()).get("emailInUse").asBoolean());
        refused(post(session, INVITATIONS + "/" + invitation.getId() + "/resend", reason(REASON)), 409, "EMAIL_IN_USE");
        verify(emailService, never()).sendCompanyRegistrationInvite(anyString(), anyString());
    }

    @Test
    @DisplayName("A free invitation can be canceled; a paid one cannot")
    void cancel() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        String paidEmail = unique("paid") + "@invite.test";
        String freeEmail = unique("free") + "@invite.test";
        RegistrationInvitation paid = invitation(paidEmail, unique("sub_"));
        RegistrationInvitation free = invitation(freeEmail, null);
        refused(post(session, INVITATIONS + "/" + paid.getId() + "/cancel", reason(REASON)), 409, "PAID_INVITATION");
        assertEquals(1, invitations(paidEmail).size());
        assertFalse(owner.auditActions().contains("COMPANY_INVITATION_CANCELED"));
        refused(post(session, INVITATIONS + "/" + free.getId() + "/cancel", reason("")), 400, "INVALID_REASON");
        assertEquals(204, post(session, INVITATIONS + "/" + free.getId() + "/cancel", reason(REASON)).status);
        assertTrue(invitations(freeEmail).isEmpty());
        assertEquals("COMPANY_INVITATION_CANCELED", owner.auditActions().get(0));
        assertEquals(freeEmail, owner.audit().get(0).getTarget());
        refused(post(session, INVITATIONS + "/" + free.getId() + "/cancel", reason(REASON)), 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("Newest first, and an old one without a date by when it ends")
    void order() throws Exception {
        String session = newOwner().signIn();
        String first = unique("first") + "@order.test";
        String second = unique("second") + "@order.test";
        invitation(first, null);
        pass(Duration.ofMinutes(1));
        invitation(second, null);
        List<String> emails = all(get(session, INVITATIONS).json(), "email");
        assertTrue(emails.indexOf(second) < emails.indexOf(first), emails.toString());
    }

    // --- Registering with a paid invitation ---

    @Test
    @DisplayName("A company starts with the plan it pays and the status Stripe says, or active when Stripe does not answer")
    void registration() throws Exception {
        String trial = unique("sub_reg_");
        has(subscription(trial, trial.replace("sub_", "cus_"), null, "trialing", GROWTH));
        assertEquals(SubscriptionStatus.TRIALING, register(trial));
        when(stripeGateway.subscription(anyString())).thenThrow(down());
        assertEquals(SubscriptionStatus.ACTIVE, register(unique("sub_reg_")));
        doThrow(new IllegalStateException("unexpected")).when(stripeGateway).subscription(anyString());
        assertEquals(SubscriptionStatus.ACTIVE, register(unique("sub_reg_")));
    }

    private SubscriptionStatus register(String subscriptionId) throws Exception {
        String email = unique("new") + "@register.test";
        RegistrationInvitation invitation = invitation(email, subscriptionId);
        String ein = unique("7712");
        Map<String, Object> body = new HashMap<>(Map.of("token", invitation.getToken(), "companyName", "New Company", "companyAddress", "1 Example Ave",
                "companyPhoneNumber", "305-555-0100", "ein", ein, "adminFullName", "New Admin", "adminEmail", email,
                "adminPassword", PASSWORD, "workLatitude", 25.0, "workLongitude", -80.0));
        body.put("termsAccepted", true);
        body.put("geofenceRadiusMeters", 150.0);
        Reply reply = call(null, HttpMethod.POST, "/api/auth/register-company", body);
        assertTrue(reply.status < 300, reply.status + " " + reply.body());
        Company company = companyRepository.findByEin(ein).orElseThrow();
        assertEquals(GROWTH, company.getPlanPriceId());
        assertEquals(subscriptionId, company.getStripeSubscriptionId());
        return company.getSubscriptionStatus();
    }

    // --- Paid without account ---

    @Test
    @DisplayName("Who pays without a company or an invitation is listed, newest first")
    void unlinked() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        String invited = unique("sub_inv_");
        invitation(unique("inv") + "@unlinked.test", invited);
        String alone = unique("sub_alone_");
        StripeGateway.Subscription found = subscription(alone, "cus_" + alone, "payer@unlinked.test", "past_due", GROWTH);
        when(stripeGateway.runningSubscriptions()).thenReturn(List.of(
                subscription(site.company().getStripeSubscriptionId(), site.company().getStripeCustomerId(), null, "active", GROWTH),
                subscription("sub_second", site.company().getStripeCustomerId(), null, "active", GROWTH),
                subscription(invited, invited.replace("sub_", "cus_"), null, "active", GROWTH), found));
        JsonNode list = get(session, "/api/platform/stripe/unlinked").json();
        assertEquals(Set.of("available", "error", "items"), names(list));
        assertTrue(list.get("available").asBoolean());
        assertEquals(List.of(alone), all(list.get("items"), "subscriptionId"));
        assertEquals(Set.of("createdAt", "customerId", "email", "planName", "priceId", "status", "subscriptionId"), names(list.at("/items/0")));

        reset(stripeGateway);
        when(stripeGateway.runningSubscriptions()).thenThrow(down());
        Reply reply = get(session, "/api/platform/stripe/unlinked");
        assertEquals(200, reply.status);
        assertFalse(reply.json().get("available").asBoolean());
        assertEquals(0, reply.json().get("items").size());
        assertFalse(reply.body().contains("sk_test"));
    }

    private Reply inviteUnlinked(String session, String subscriptionId) throws Exception {
        Map<String, Object> body = reason(REASON);
        body.put("subscriptionId", subscriptionId);
        return post(session, "/api/platform/stripe/unlinked/invite", body);
    }

    @Test
    @DisplayName("Who pays without an account is invited with the plan Stripe says, once")
    void inviteUnlinked() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        String id = unique("sub_alone_");
        String email = unique("payer") + "@unlinked.test";
        invitation(email, null); // was invited for free before
        has(subscription(id, "cus_" + id, email, "active", CORPORATE));
        assertEquals(204, inviteUnlinked(session, id).status);
        RegistrationInvitation invitation = invitations(email).get(0);
        assertEquals(1, invitations(email).size());
        assertEquals(CORPORATE, invitation.getPlanId());
        assertEquals(id, invitation.getStripeSubscriptionId());
        assertEquals("cus_" + id, invitation.getStripeCustomerId());
        verify(emailService).sendCompanyRegistrationInvite(email, invitation.getToken());
        assertEquals("COMPANY_INVITED", owner.auditActions().get(0));
        assertEquals("Corporate, " + id, owner.audit().get(0).getDetails());
        refused(inviteUnlinked(session, id), 409, "ALREADY_LINKED");
    }

    @Test
    @DisplayName("Nobody is invited when there is a company, no e-mail, no plan, no subscription or no Stripe")
    void inviteUnlinkedRefused() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = new Site();
        has(site, "active", GROWTH);
        refused(inviteUnlinked(session, site.company().getStripeSubscriptionId()), 409, "ALREADY_LINKED");
        String id = unique("sub_alone_");
        refused(inviteUnlinked(session, id), 404, "NOT_FOUND");
        refused(inviteUnlinked(session, "cus_1"), 400, "INVALID_REQUEST");
        refused(post(session, "/api/platform/stripe/unlinked/invite", Map.of("subscriptionId", id)), 400, "INVALID_REASON");
        String customer = "cus_" + id;
        has(subscription(id, customer, "payer@unlinked.test", "canceled", GROWTH));
        refused(inviteUnlinked(session, id), 409, "NOT_RUNNING");
        has(subscription(id, customer, " ", "active", GROWTH));
        refused(inviteUnlinked(session, id), 409, "NO_EMAIL");
        has(subscription(id, customer, "payer@unlinked.test", "active", "price_other"));
        refused(inviteUnlinked(session, id), 409, "UNKNOWN_PLAN");
        has(subscription(id, customer, site.admin.getEmail().toUpperCase(), "active", GROWTH));
        refused(inviteUnlinked(session, id), 409, "EMAIL_IN_USE");
        String paid = unique("paid") + "@unlinked.test";
        invitation(paid, unique("sub_other_"));
        has(subscription(id, customer, paid, "active", GROWTH));
        refused(inviteUnlinked(session, id), 409, "ALREADY_INVITED");
        when(stripeGateway.subscription(anyString())).thenThrow(down());
        refused(inviteUnlinked(session, id), 502, "STRIPE_ERROR");
        assertFalse(owner.auditActions().contains("COMPANY_INVITED"));
        verify(emailService, never()).sendCompanyRegistrationInvite(anyString(), anyString());
    }
}
