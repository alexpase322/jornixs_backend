package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.AuditLog;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.Payment;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.WeeklyTimesheet;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.repository.AuditLogRepository;
import com.apv.chronotrack.repository.PaymentRepository;
import com.apv.chronotrack.repository.StripeEventRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.AuthenticationException;
import jakarta.mail.MessagingException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/** Health, test e-mail, checks of the data and the record of what was done. */
class PlatformSystemApiTest extends PlatformApiSupport {

    @Autowired AuditLogRepository auditLogRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired StripeEventRepository stripeEventRepository;
    @Autowired WeeklyTimesheetRepository timesheetRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    private JsonNode ok(String session, String path) throws Exception {
        Reply reply = get(session, path);
        assertEquals(200, reply.status, reply.body());
        return reply.json();
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    // --- Health ---

    @Test
    @DisplayName("Health says how the database, Stripe, the e-mail and the server are")
    void health() throws Exception {
        Site site = new Site();
        LocalDateTime punched = utcNow().minusMinutes(1);
        site.punch(site.worker, EventType.INGRESO, punched, TimeLog.SOURCE_BUTTON);
        site.punch(site.worker, EventType.SALIDA, utcNow().plusYears(1), TimeLog.SOURCE_BUTTON); // did not happen yet
        StripeEvent event = new StripeEvent();
        event.setEventId("evt_" + System.nanoTime());
        event.setType("customer.subscription.updated");
        event.setStatus(StripeEvent.PROCESSED);
        event.setReceivedAt(utcNow());
        event.setAttempts(1);
        stripeEventRepository.save(event);
        String session = newOwner().signIn();
        JsonNode health = ok(session, "/api/platform/health");
        assertEquals(List.of("database", "stripe", "mail", "serverTime", "jvmTimeZone", "startedAt", "memoryUsedMb", "memoryMaxMb",
                "lastStripeEventAt", "lastPunchAt"), fieldNames(health));
        assertTrue(health.get("database").get("ok").asBoolean());
        assertTrue(health.get("database").get("ms").asLong() >= 0);
        assertTrue(health.get("stripe").get("ok").asBoolean());
        assertTrue(health.get("stripe").get("error").isNull());
        assertTrue(health.get("mail").get("configured").asBoolean());
        assertEquals(utcNow(), LocalDateTime.parse(health.get("serverTime").asText()));
        assertTrue(health.get("memoryUsedMb").asLong() > 0);
        assertEquals(event.getReceivedAt(), LocalDateTime.parse(health.get("lastStripeEventAt").asText()));
        assertEquals(punched, LocalDateTime.parse(health.get("lastPunchAt").asText()));
        verify(stripeGateway).ping();
    }

    @Test
    @DisplayName("When Stripe fails the rest is still shown, and Stripe's message is not")
    void stripeDown() throws Exception {
        String session = newOwner().signIn();
        doThrow(new AuthenticationException("Invalid API Key provided: sk_live_****1234", "req", "code", 401)).when(stripeGateway).ping();
        Reply reply = get(session, "/api/platform/health");
        assertEquals(200, reply.status);
        assertFalse(reply.json().get("stripe").get("ok").asBoolean());
        assertEquals("Stripe does not accept our key.", reply.json().get("stripe").get("error").asText());
        assertFalse(reply.body().contains("sk_live"));
        assertTrue(reply.json().get("database").get("ok").asBoolean());

        doThrow(new ApiConnectionException("https://api.stripe.example timed out")).when(stripeGateway).ping();
        assertEquals("Stripe did not answer.", ok(session, "/api/platform/health").get("stripe").get("error").asText());
        doThrow(new IllegalStateException("anything")).when(stripeGateway).ping();
        assertEquals("Stripe did not answer.", ok(session, "/api/platform/health").get("stripe").get("error").asText());
    }

    @Test
    @DisplayName("The test e-mail goes only to the signed-in owner, whatever is asked")
    void testEmail() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        assertEquals(204, post(session, "/api/platform/health/test-email", Map.of("to", "other@example.test", "email", "other@example.test")).status);
        verify(emailService).sendTestEmail(owner.email);
        assertEquals("TEST_EMAIL_SENT", owner.auditActions().get(0));
    }

    @Test
    @DisplayName("When the mail server refuses, that is said without its message, and nothing is recorded")
    void testEmailFails() throws Exception {
        Owner owner = newOwner();
        String session = owner.signIn();
        List<String> before = owner.auditActions();
        doThrow(new MailSendException("535 user apikey secret-host")).when(emailService).sendTestEmail(owner.email);
        Reply reply = post(session, "/api/platform/health/test-email", Map.of());
        refused(reply, 502, "MAIL_ERROR");
        assertFalse(reply.body().contains("535"));
        doThrow(new MessagingException("x")).when(emailService).sendTestEmail(owner.email);
        refused(post(session, "/api/platform/health/test-email", Map.of()), 502, "MAIL_ERROR");
        assertEquals(before, owner.auditActions());
    }

    // --- Checks ---

    private JsonNode check(JsonNode checks, String code) {
        return StreamSupport.stream(checks.spliterator(), false).filter(check -> check.get("code").asText().equals(code)).findFirst().orElseThrow();
    }

    private List<String> details(JsonNode checks, String code, Site site) {
        return StreamSupport.stream(check(checks, code).get("rows").spliterator(), false)
                .filter(row -> row.get("companyId").asLong() == site.companyId).map(row -> row.get("detail").asText()).toList();
    }

    @Test
    @DisplayName("Every check is there, and finds what it looks for in the company that has it")
    void dataChecks() throws Exception {
        Site bad = new Site();
        Site good = new Site();
        bad.change(company -> {
            company.setCompanyName("! " + bad.number); // the first one by name
            company.setTimeZone(null);
            company.setSubscriptionPlan("Nothing we sell");
            company.setStripeSubscriptionId(null);
        });
        LocalDateTime opened = utcNow().minusHours(20).withSecond(0).withNano(0);
        TimeLog open = bad.punch(bad.worker, EventType.INGRESO, opened, TimeLog.SOURCE_BUTTON);
        good.punch(good.worker, EventType.INGRESO, utcNow().minusHours(2), TimeLog.SOURCE_BUTTON);
        WorkWeek week = open.getWorkWeek();
        jdbcTemplate.update("INSERT INTO work_weeks (company_id, start_date, end_date) VALUES (?, ?, ?)", bad.companyId, week.getStartDate(), week.getEndDate());
        for (int i = 0; i < 2; i++) {
            WeeklyTimesheet sheet = new WeeklyTimesheet();
            sheet.setUser(bad.worker);
            sheet.setWorkWeek(week);
            sheet.setStatus(TimesheetStatus.SUBMITTED);
            timesheetRepository.save(sheet);
            Payment payment = new Payment();
            payment.setStripeCustomerId(bad.company().getStripeCustomerId());
            payment.setStripeSessionId("in_check_" + bad.number);
            payment.setStatus("succeeded");
            payment.setAmount(49.0);
            payment.setCurrency("usd");
            paymentRepository.save(payment);
        }
        WorkLocation place = bad.workplace;
        // Saving an entity read before would delete what was added to it since
        jdbcTemplate.update("UPDATE work_locations SET latitude = 0, longitude = 0 WHERE id = ?", place.getId());
        jdbcTemplate.update("UPDATE users SET hourly_rate = NULL WHERE id = ?", bad.worker.getId());
        String session = newOwner().signIn();
        pass(PlatformCache.LIFETIME);
        JsonNode checks = ok(session, "/api/platform/data-checks");
        assertEquals(List.of("DUPLICATE_WEEKS", "DUPLICATE_TIMESHEETS", "OPEN_SHIFTS", "NO_TIME_ZONE", "NO_COORDINATES", "DUPLICATE_PAYMENTS",
                "NO_HOURLY_RATE", "OVER_PLAN", "NO_STRIPE"), checks.findValuesAsText("code"));
        assertEquals(List.of("code", "severity", "title", "explanation", "count", "rows"), fieldNames(checks.get(0)));
        assertEquals(List.of(week.getStartDate() + " to " + week.getEndDate() + ", 2 times"), details(checks, "DUPLICATE_WEEKS", bad));
        assertEquals(1, details(checks, "DUPLICATE_TIMESHEETS", bad).size());
        assertEquals(List.of(bad.worker.getFullName() + ", since " + opened.toString().replace('T', ' ').substring(0, 16) + " UTC, " + place.getName()),
                details(checks, "OPEN_SHIFTS", bad));
        assertEquals(List.of("1 punch"), details(checks, "NO_TIME_ZONE", bad));
        assertEquals(List.of(place.getName()), details(checks, "NO_COORDINATES", bad));
        assertEquals(List.of("in_check_" + bad.number + " (succeeded), 2 times"), details(checks, "DUPLICATE_PAYMENTS", bad));
        assertEquals(List.of(bad.worker.getFullName()), details(checks, "NO_HOURLY_RATE", bad));
        assertEquals(List.of("1 workers of 0, plan Nothing we sell"), details(checks, "OVER_PLAN", bad));
        assertEquals(List.of("No Stripe subscription"), details(checks, "NO_STRIPE", bad));
        for (JsonNode check : checks) {
            assertTrue(check.get("count").asLong() >= check.get("rows").size());
            assertEquals(List.of(), details(checks, check.get("code").asText(), good));
        }
        // Free access is enough
        bad.change(company -> company.setFreeAccessUntil(LocalDate.from(utcNow()).plusDays(2)));
        pass(PlatformCache.LIFETIME);
        assertEquals(List.of(), details(ok(session, "/api/platform/data-checks"), "NO_STRIPE", bad));
    }

    @Test
    @DisplayName("At most fifty rows of each check, and the count of all")
    void manyRows() throws Exception {
        Site site = new Site();
        List<WorkLocation> places = new ArrayList<>();
        for (int i = 0; i < 55; i++) {
            WorkLocation place = new WorkLocation();
            place.setCompany(site.company());
            place.setName("Place " + i);
            place.setGeofenceRadiusMeters(150.0);
            place.setLatitude(0.0);
            place.setLongitude(0.0);
            places.add(workLocationRepository.save(place));
        }
        JsonNode check = check(ok(newOwner().signIn(), "/api/platform/data-checks"), "NO_COORDINATES");
        assertEquals(50, check.get("rows").size());
        assertTrue(check.get("count").asLong() >= 55);
        workLocationRepository.deleteAll(places); // they would hide the ones of other tests
    }

    // --- Audit ---

    @Test
    @DisplayName("What was done in the panel: newest first, by company, by date and by page")
    void platformAudit() throws Exception {
        Site site = new Site();
        Site other = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        post(session, "/api/platform/companies/" + site.companyId + "/suspend", Map.of("reason", REASON));
        pass(Duration.ofDays(2));
        session = owner.signIn();
        post(session, "/api/platform/companies/" + site.companyId + "/reactivate", Map.of("reason", REASON));
        post(session, "/api/platform/companies/" + other.companyId + "/suspend", Map.of("reason", REASON));
        String path = "/api/platform/audit?source=PLATFORM&companyId=" + site.companyId;
        JsonNode audit = ok(session, path + "&page=0&size=25");
        assertEquals(List.of("items", "page", "size", "total"), fieldNames(audit));
        assertEquals(2, audit.get("total").asInt());
        assertEquals(List.of("COMPANY_REACTIVATED", "COMPANY_SUSPENDED"), audit.get("items").findValuesAsText("action"));
        JsonNode row = audit.get("items").get(0);
        assertEquals(List.of("id", "at", "actor", "action", "companyId", "companyName", "target", "reason", "details"), fieldNames(row));
        assertEquals(owner.email, row.get("actor").asText());
        assertEquals("Company " + site.number, row.get("companyName").asText());
        assertEquals(REASON, row.get("reason").asText());

        LocalDate today = utcNow().toLocalDate();
        assertEquals(List.of("COMPANY_REACTIVATED"), ok(session, path + "&from=" + today).get("items").findValuesAsText("action"));
        assertEquals(List.of("COMPANY_SUSPENDED"), ok(session, path + "&to=" + today.minusDays(1)).get("items").findValuesAsText("action"));
        assertEquals(2, ok(session, path + "&from=" + today.minusDays(2) + "&to=" + today).get("total").asInt());
        assertEquals(1, ok(session, path + "&from=" + today + "T00:00:00Z").get("total").asInt());
        JsonNode second = ok(session, path + "&page=1&size=1");
        assertEquals(2, second.get("total").asInt());
        assertEquals(List.of("COMPANY_SUSPENDED"), second.get("items").findValuesAsText("action"));
        assertTrue(ok(session, "/api/platform/audit").get("total").asInt() > 3); // the platform's, without filters
        assertEquals(100, ok(session, "/api/platform/audit?size=5000").get("size").asInt());

        for (String bad : List.of("source=OTHER", "from=yesterday", "to=2026-02-31", "from=2026-13-01", "page=x", "companyId=x")) {
            refused(get(session, "/api/platform/audit?" + bad), 400, "INVALID_REQUEST");
        }
    }

    @Test
    @DisplayName("What happened inside the companies, in UTC")
    void companyAudit() throws Exception {
        Site site = new Site();
        LocalDateTime at = utcNow().withNano(0);
        for (int i = 0; i < 2; i++) {
            AuditLog log = new AuditLog();
            log.setCompany(site.company());
            log.setUser(i == 0 ? site.admin : null);
            log.setAction(i == 0 ? "WORKER_UPDATED" : "SYSTEM_THING");
            log.setTargetEntity("User");
            log.setTargetEntityId(site.worker.getId());
            log.setDetails("Changed");
            log.setTimestamp(at);
            auditLogRepository.saveAndFlush(log);
            jdbcTemplate.update("UPDATE audit_logs SET timestamp = ? WHERE id = ?", PlatformTime.toServer(at.minusDays(i)), log.getId());
        }
        String session = newOwner().signIn();
        String path = "/api/platform/audit?source=COMPANY&companyId=" + site.companyId;
        JsonNode items = ok(session, path).get("items");
        assertEquals(List.of("WORKER_UPDATED", "SYSTEM_THING"), items.findValuesAsText("action"));
        assertEquals(at, LocalDateTime.parse(items.get(0).get("at").asText()));
        assertEquals(site.admin.getEmail(), items.get(0).get("actor").asText());
        assertTrue(items.get(1).get("actor").isNull());
        assertTrue(items.get(0).get("reason").isNull());
        assertEquals("Company " + site.number, items.get(0).get("companyName").asText());
        assertEquals(List.of("SYSTEM_THING"), ok(session, path + "&to=" + at.toLocalDate().minusDays(1)).get("items").findValuesAsText("action"));
        assertEquals(List.of("WORKER_UPDATED"), ok(session, path + "&from=" + at.toLocalDate()).get("items").findValuesAsText("action"));
        // The company's own screen does not have what the platform did, and the platform's has not this
        assertEquals(0, ok(session, "/api/platform/audit?companyId=" + site.companyId).get("total").asInt());
        assertNull(site.company().getSuspendedAt());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
    }

    @Test
    @DisplayName("A page of the record takes the same number of statements with more rows")
    void constantStatements() throws Exception {
        Site site = new Site();
        String session = newOwner().signIn();
        for (String source : List.of("PLATFORM", "COMPANY")) {
            String path = "/api/platform/audit?source=" + source + "&size=1";
            entry(site);
            entry(site);
            long one = statements(() -> ok(session, path));
            assertEquals(one, statements(() -> ok(session, path.replace("size=1", "size=2"))));
        }
    }

    private void entry(Site site) {
        AuditLog log = new AuditLog();
        log.setCompany(site.company());
        log.setUser(site.admin);
        log.setAction("ANYTHING");
        log.setTimestamp(utcNow());
        auditLogRepository.save(log);
    }
}
