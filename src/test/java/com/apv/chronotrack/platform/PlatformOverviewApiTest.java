package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.AuditLog;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.Payment;
import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.AuditLogRepository;
import com.apv.chronotrack.repository.PaymentRepository;
import com.apv.chronotrack.repository.StripeEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The first screen of the panel. Other tests share the database, so figures are compared before and after. */
class PlatformOverviewApiTest extends PlatformApiSupport {

    private static final String GROWTH_MONTHLY = "price_1SIesCLfOYfy0olvCw9ZgZur";

    @Autowired PaymentRepository paymentRepository;
    @Autowired StripeEventRepository stripeEventRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    /** In the middle of a month, so that days before are in it too. */
    @BeforeEach
    void middleOfTheMonth() {
        LocalDateTime middle = YearMonth.from(utcNow()).plusMonths(1).atDay(15).atTime(15, 0);
        pass(Duration.between(utcNow(), middle));
    }

    private JsonNode overview(String session) throws Exception {
        pass(PlatformCache.LIFETIME.multipliedBy(2));
        Reply reply = get(session, "/api/platform/overview");
        assertEquals(200, reply.status, reply.body());
        return reply.json();
    }

    private static Stream<JsonNode> each(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    private static List<JsonNode> attention(JsonNode overview, Site site) {
        return each(overview.get("attention")).filter(item -> item.get("companyId").asLong() == site.companyId).toList();
    }

    private static Set<String> codes(JsonNode overview, Site site) {
        Set<String> codes = new TreeSet<>();
        attention(overview, site).forEach(item -> codes.add(item.get("code").asText()));
        return codes;
    }

    private static JsonNode item(JsonNode overview, String code, String severity) {
        return each(overview.get("attention")).filter(item -> item.get("code").asText().equals(code) && item.get("severity").asText().equals(severity))
                .findFirst().orElse(null);
    }

    /** A company created today by the clock of the tests. */
    private Site site() {
        Site site = new Site();
        created(site, utcNow());
        return site;
    }

    /** It is stored by itself, with the real time. */
    private void created(Site site, LocalDateTime at) {
        jdbcTemplate.update("UPDATE companies SET created_at = ? WHERE id = ?", PlatformTime.toServer(at), site.companyId);
    }

    private Payment payment(Site site, String invoice, String status, double amount, String currency, LocalDateTime paidAt) {
        Payment payment = new Payment();
        payment.setStripeCustomerId(site == null ? null : site.company().getStripeCustomerId());
        payment.setStripeSessionId(invoice);
        payment.setStatus(status);
        payment.setAmount(amount);
        payment.setCurrency(currency);
        payment.setPaidAt(paidAt);
        return paymentRepository.save(payment);
    }

    private static double difference(JsonNode before, JsonNode after, String group, String figure) {
        return Math.round((after.get(group).get(figure).asDouble() - before.get(group).get(figure).asDouble()) * 100) / 100.0;
    }

    @Test
    @DisplayName("Companies, people, the week and the money are added up")
    void figures() throws Exception {
        String session = newOwner().signIn();
        JsonNode before = overview(session);
        LocalDateTime now = utcNow();
        Site growth = site();
        growth.change(company -> company.setPlanPriceId(GROWTH_MONTHLY));
        growth.invited("invited");
        User gone = growth.user("gone", RoleName.ROLE_TRABAJADOR);
        gone.setAccountActive(false);
        userRepository.save(gone);
        growth.punch(growth.worker, EventType.INGRESO, now.minusMinutes(3), TimeLog.SOURCE_BUTTON);
        growth.punch(growth.worker, EventType.SALIDA, now.minusMinutes(2), TimeLog.SOURCE_BUTTON);
        Site unknown = site();
        unknown.change(company -> company.setSubscriptionStatus(SubscriptionStatus.PAST_DUE));
        Site trial = site();
        trial.change(company -> company.setSubscriptionStatus(SubscriptionStatus.TRIALING));
        Site canceled = site();
        canceled.change(company -> {
            company.setSubscriptionStatus(SubscriptionStatus.CANCELED);
            company.setFreeAccessUntil(now.toLocalDate().plusDays(3));
        });
        Site none = site();
        none.change(company -> {
            company.setSubscriptionStatus(null);
            company.setSuspendedAt(now);
            company.setFreeAccessUntil(now.toLocalDate().minusDays(3)); // over
        });
        JsonNode after = overview(session);
        assertEquals(5, difference(before, after, "companies", "total"));
        assertEquals(1, difference(before, after, "companies", "active"));
        assertEquals(1, difference(before, after, "companies", "pastDue"));
        assertEquals(1, difference(before, after, "companies", "trialing"));
        assertEquals(1, difference(before, after, "companies", "canceled"));
        assertEquals(1, difference(before, after, "companies", "inactive"));
        assertEquals(1, difference(before, after, "companies", "suspended"));
        assertEquals(1, difference(before, after, "companies", "freeAccess"));
        assertEquals(7, difference(before, after, "people", "workers"));
        assertEquals(5, difference(before, after, "people", "activeWorkers"));
        assertEquals(1, difference(before, after, "people", "invitedWorkers"));
        assertEquals(5, difference(before, after, "people", "administrators"));
        assertEquals(2, difference(before, after, "week", "punches"));
        assertEquals(1, difference(before, after, "week", "workersPunching"));
        assertEquals(1, difference(before, after, "week", "companiesPunching"));
        assertEquals(49, difference(before, after, "money", "estimatedMrr"));
        assertEquals(1, difference(before, after, "money", "unknownPlan"));
        // The same as adding up the rows of the list
        double rows = each(get(session, "/api/platform/companies").json()).mapToDouble(row -> row.get("estimatedMonthly").asDouble(0)).sum();
        assertEquals(rows, after.get("money").get("estimatedMrr").asDouble(), 0.001);
    }

    @Test
    @DisplayName("Payments of each month, once each, in dollars, by the day they were paid")
    void money() throws Exception {
        String session = newOwner().signIn();
        Site site = site();
        LocalDateTime now = utcNow();
        YearMonth month = YearMonth.from(now);
        JsonNode before = overview(session);
        String id = "in_money_" + site.number;
        payment(site, id + "a", "succeeded", 49.10, "usd", now.minusDays(1));
        payment(site, id + "a", "succeeded", 49.10, "usd", now.minusDays(1)); // told twice
        payment(site, id + "b", "succeeded", 0.2, null, month.atDay(1).atStartOfDay()); // old rows have no currency
        payment(site, id + "c", "succeeded", 100, "eur", now.minusDays(1));
        payment(site, id + "d", "failed", 19, "usd", now.minusDays(1));
        payment(site, id + "e", "trial_started", 0, "usd", now.minusDays(1));
        payment(site, id + "f", "succeeded", 10, "usd", month.atDay(1).atStartOfDay().minusSeconds(1));
        payment(site, id + "g", "succeeded", 7, "usd", month.minusMonths(11).atDay(1).atStartOfDay());
        payment(site, id + "h", "succeeded", 9000, "usd", month.minusMonths(11).atDay(1).atStartOfDay().minusSeconds(1)); // too old
        JsonNode after = overview(session);
        assertEquals(49.3, difference(before, after, "money", "paidThisMonth"));
        assertEquals(10, difference(before, after, "money", "paidLastMonth"));
        assertEquals(1, difference(before, after, "money", "failedThisMonth"));
        assertEquals(12, after.get("revenue").size());
        assertEquals(month.minusMonths(11).toString(), after.get("revenue").get(0).get("month").asText());
        assertEquals(month.toString(), after.get("revenue").get(11).get("month").asText());
        assertEquals(7, after.get("revenue").get(0).get("amount").asDouble() - before.get("revenue").get(0).get("amount").asDouble(), 0.001);
        assertEquals(after.get("money").get("paidThisMonth").asDouble(), after.get("revenue").get(11).get("amount").asDouble(), 0.001);
        assertEquals(after.get("money").get("paidLastMonth").asDouble(), after.get("revenue").get(10).get("amount").asDouble(), 0.001);
    }

    @Test
    @DisplayName("New companies of each of the last twelve months")
    void signups() throws Exception {
        String session = newOwner().signIn();
        YearMonth month = YearMonth.from(utcNow());
        JsonNode before = overview(session);
        created(site(), utcNow().minusDays(2));
        created(site(), month.minusMonths(3).atDay(1).atStartOfDay().plusHours(6));
        created(site(), month.minusMonths(13).atDay(10).atStartOfDay());
        JsonNode after = overview(session);
        assertEquals(12, after.get("signups").size());
        assertEquals(month.toString(), after.get("signups").get(11).get("month").asText());
        for (int i : List.of(11, 8)) {
            assertEquals(1, after.get("signups").get(i).get("count").asLong() - before.get("signups").get(i).get("count").asLong(), "month " + i);
        }
    }

    @Test
    @DisplayName("A company that works needs no attention")
    void quiet() throws Exception {
        Site site = site();
        site.punch(site.worker, EventType.INGRESO, utcNow().minusHours(2), TimeLog.SOURCE_BUTTON);
        assertEquals(Set.of(), codes(overview(newOwner().signIn()), site));
    }

    @Test
    @DisplayName("Companies that need attention, and why")
    void companiesAttention() throws Exception {
        LocalDateTime now = utcNow();
        Site pastDue = site();
        pastDue.change(company -> company.setSubscriptionStatus(SubscriptionStatus.PAST_DUE));
        Site neverLinked = site();
        neverLinked.change(company -> company.setStripeCustomerId(null));
        Site noAdmin = site();
        noAdmin.admin.setAccountActive(false);
        userRepository.save(noAdmin.admin);
        noAdmin.punch(noAdmin.worker, EventType.INGRESO, now.minusHours(1), TimeLog.SOURCE_BUTTON);
        Site canceled = site();
        canceled.change(company -> company.setSubscriptionStatus(SubscriptionStatus.CANCELED));
        canceled.punch(canceled.worker, EventType.INGRESO, now.minusDays(6), TimeLog.SOURCE_BUTTON);
        canceled.punch(canceled.worker, EventType.SALIDA, now.minusDays(6).plusHours(1), TimeLog.SOURCE_BUTTON);
        Site canceledLongAgo = site();
        canceledLongAgo.change(company -> company.setSubscriptionStatus(SubscriptionStatus.CANCELED));
        canceledLongAgo.punch(canceledLongAgo.worker, EventType.INGRESO, now.minusDays(8), TimeLog.SOURCE_BUTTON);
        Site over = site();
        over.change(company -> company.setSubscriptionPlan("Nothing we sell"));
        over.punch(over.worker, EventType.INGRESO, now.minusHours(1), TimeLog.SOURCE_BUTTON);
        Site silent = site();
        created(silent, now.minusDays(30));
        silent.punch(silent.worker, EventType.INGRESO, now.minusDays(15), TimeLog.SOURCE_BUTTON);
        Site startedToday = site();
        created(startedToday, now.minusDays(1));
        Site suspended = site();
        created(suspended, now.minusDays(30));
        suspended.change(company -> {
            company.setSuspendedAt(now);
            company.setSubscriptionStatus(SubscriptionStatus.PAST_DUE);
        });
        JsonNode overview = overview(newOwner().signIn());
        assertEquals(Set.of("PAST_DUE"), codes(overview, pastDue));
        assertEquals(Set.of("NO_ADMIN"), codes(overview, neverLinked));
        assertEquals(Set.of("NO_ADMIN"), codes(overview, noAdmin));
        assertEquals(Set.of("CANCELED_IN_USE"), codes(overview, canceled));
        assertEquals(Set.of(), codes(overview, canceledLongAgo));
        assertEquals(Set.of("OVER_PLAN"), codes(overview, over));
        assertEquals(Set.of("NO_PUNCHES"), codes(overview, silent));
        assertEquals(Set.of(), codes(overview, startedToday));
        assertEquals(Set.of("SUSPENDED"), codes(overview, suspended));
        JsonNode item = attention(overview, pastDue).get(0);
        assertEquals("danger", item.get("severity").asText());
        assertTrue(item.get("title").asText().startsWith("Company " + pastDue.number));
        assertTrue(item.get("link").isNull());
        // Danger first, then warnings, then the rest
        List<String> order = overview.get("attention").findValuesAsText("severity");
        assertEquals(order.stream().sorted(Comparator.comparingInt(List.of("danger", "warning", "info")::indexOf)).toList(), order);
    }

    @Test
    @DisplayName("A trial that ends within three days, by when it started at Stripe or else here")
    void trials() throws Exception {
        LocalDateTime now = utcNow();
        Site ending = site();
        Site beginning = site();
        Site byPayment = site();
        for (Site site : List.of(ending, beginning, byPayment)) {
            site.change(company -> company.setSubscriptionStatus(SubscriptionStatus.TRIALING));
            site.punch(site.worker, EventType.INGRESO, now.minusHours(1), TimeLog.SOURCE_BUTTON);
        }
        created(ending, now.minusDays(12));
        created(beginning, now.minusDays(10));
        created(byPayment, now.minusDays(2));
        payment(byPayment, "cs_trial_" + byPayment.number, "trial_started", 0, "usd", now.minusDays(13));
        JsonNode overview = overview(newOwner().signIn());
        assertEquals(Set.of("TRIAL_ENDING"), codes(overview, ending));
        assertEquals(Set.of(), codes(overview, beginning));
        assertEquals(Set.of("TRIAL_ENDING"), codes(overview, byPayment));
    }

    @Test
    @DisplayName("Failed payments that were not paid since: one item for each company")
    void failedPayments() throws Exception {
        LocalDateTime now = utcNow();
        Site twice = site();
        payment(twice, "in_f1_" + twice.number, "failed", 49, "usd", now.minusDays(3));
        payment(twice, "in_f2_" + twice.number, "failed", 49, "usd", now.minusDays(1));
        Site paidLater = site();
        payment(paidLater, "in_f3_" + paidLater.number, "failed", 49, "usd", now.minusDays(3));
        payment(paidLater, "in_f3_" + paidLater.number, "succeeded", 49, "usd", now.minusDays(2));
        Site longAgo = site();
        payment(longAgo, "in_f4_" + longAgo.number, "failed", 49, "usd", now.minusDays(31));
        Payment nobody = payment(null, "in_f5_" + twice.number, "failed", 19, "usd", now.minusDays(1));
        nobody.setCustomerEmail("nobody" + twice.number + "@example.test");
        paymentRepository.save(nobody);
        JsonNode overview = overview(newOwner().signIn());
        assertEquals(Set.of("PAYMENT_FAILED"), codes(overview, twice));
        assertEquals(1, attention(overview, twice).size());
        assertTrue(attention(overview, twice).get(0).get("title").asText().contains("2 payments failed"));
        assertEquals("$49.00 on " + now.minusDays(1).toLocalDate() + ", and not paid since.", attention(overview, twice).get(0).get("detail").asText());
        assertEquals(Set.of(), codes(overview, paidLater));
        assertEquals(Set.of(), codes(overview, longAgo));
        JsonNode unknown = each(overview.get("attention")).filter(item -> item.get("title").asText().startsWith(nobody.getCustomerEmail())).findFirst().orElseThrow();
        assertTrue(unknown.get("companyId").isNull());
        assertEquals("/platform/billing?tab=payments", unknown.get("link").asText());
    }

    @Test
    @DisplayName("Stripe events that failed and invitations that expired")
    void platformAttention() throws Exception {
        String session = newOwner().signIn();
        StripeEvent event = new StripeEvent();
        event.setEventId("evt_" + System.nanoTime());
        event.setType("invoice.payment_succeeded");
        event.setStatus(StripeEvent.FAILED);
        event.setReceivedAt(utcNow());
        event.setAttempts(1);
        stripeEventRepository.save(event);
        invitation("paid", utcNow().minusHours(1), "sub_x");
        invitation("free", utcNow().minusHours(1), null);
        JsonNode overview = overview(session);
        assertEquals("/platform/billing?tab=events", item(overview, "STRIPE_EVENTS_FAILED", "danger").get("link").asText());
        assertEquals("/platform/billing?tab=invitations", item(overview, "INVITATIONS_EXPIRED", "danger").get("link").asText());
        assertEquals("/platform/billing?tab=invitations", item(overview, "INVITATIONS_EXPIRED", "warning").get("link").asText());

        event.setStatus(StripeEvent.PROCESSED);
        stripeEventRepository.save(event);
        JsonNode after = overview(session);
        long left = stripeEventRepository.countByStatus(StripeEvent.FAILED);
        assertEquals(left > 0, item(after, "STRIPE_EVENTS_FAILED", "danger") != null);
    }

    private void invitation(String name, LocalDateTime expires, String subscriptionId) {
        RegistrationInvitation invitation = new RegistrationInvitation();
        invitation.setEmail(name + System.nanoTime() + "@example.test");
        invitation.setToken(name + System.nanoTime());
        invitation.setExpiryDate(PlatformTime.toServer(expires));
        invitation.setPlanId(GROWTH_MONTHLY);
        invitation.setStripeSubscriptionId(subscriptionId);
        invitationRepository.save(invitation);
    }

    @Test
    @DisplayName("What happened last, newest first: at most twenty")
    void recent() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        Site site = site();
        LocalDateTime now = utcNow().plusMinutes(1);
        pass(Duration.between(utcNow(), now));
        post(session, "/api/platform/companies/" + site.companyId + "/suspend", Map.of("reason", REASON));
        created(site, now.minusSeconds(4));
        payment(site, "in_recent_" + site.number, "succeeded", 49, "usd", now.minusSeconds(1));
        payment(site, "in_recent2_" + site.number, "failed", 49, "usd", now.minusSeconds(2));
        payment(site, "cs_recent_" + site.number, "trial_started", 0, "usd", now.minusSeconds(3));
        for (String action : List.of("PAYROLL_FINALIZED", "USER_LOGIN")) {
            AuditLog log = new AuditLog();
            log.setCompany(site.company());
            log.setUser(site.admin);
            log.setAction(action);
            log.setTimestamp(PlatformTime.toServer(now.minusSeconds(5)));
            auditLogRepository.saveAndFlush(log);
            jdbcTemplate.update("UPDATE audit_logs SET timestamp = ? WHERE id = ?", PlatformTime.toServer(now.minusSeconds(5)), log.getId());
        }
        JsonNode recent = overview(session).get("recent");
        assertTrue(recent.size() <= 20);
        List<String> times = recent.findValuesAsText("at");
        assertEquals(times.stream().map(LocalDateTime::parse).sorted(Comparator.reverseOrder()).toList(), times.stream().map(LocalDateTime::parse).toList());
        List<JsonNode> own = each(recent).filter(item -> item.get("companyId").asLong() == site.companyId).toList();
        assertEquals(List.of("PLATFORM", "PAYMENT", "PAYMENT_FAILED", "TRIAL_STARTED", "COMPANY_REGISTERED", "COMPANY"),
                own.stream().map(item -> item.get("kind").asText()).toList());
        assertEquals("Company " + site.number, own.get(0).get("companyName").asText());
        assertEquals("$49.00 paid", own.get(1).get("title").asText());
        assertFalse(recent.toString().contains("Login"));
    }
}
