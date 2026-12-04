package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.LunchPolicy;
import com.apv.chronotrack.models.PayFrequency;
import com.apv.chronotrack.models.Payment;
import com.apv.chronotrack.models.PayrollRun;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WeeklyTimesheet;
import com.apv.chronotrack.repository.LunchPolicyRepository;
import com.apv.chronotrack.repository.PaymentRepository;
import com.apv.chronotrack.repository.PayrollRunRepository;
import com.apv.chronotrack.repository.TimeAlertRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository;
import com.apv.chronotrack.service.PlanCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the panel shows of the companies: the list, and one of them. */
class PlatformCompaniesApiTest extends PlatformApiSupport {

    private static final String COMPANIES = "/api/platform/companies";
    private static final String GROWTH_MONTHLY = "price_1SIesCLfOYfy0olvCw9ZgZur";
    private static final String ENTREPRENEUR_YEARLY = "price_1SagiALfOYfy0olvfnnDY34o";

    @Autowired TimeAlertRepository alertRepository;
    @Autowired WeeklyTimesheetRepository timesheetRepository;
    @Autowired PayrollRunRepository payrollRunRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired LunchPolicyRepository lunchPolicyRepository;

    private static String path(Site site) {
        return COMPANIES + "/" + site.companyId;
    }

    private JsonNode row(String session, Site site) throws Exception {
        Reply reply = get(session, COMPANIES);
        assertEquals(200, reply.status, reply.body());
        return StreamSupport.stream(reply.json().spliterator(), false)
                .filter(row -> row.get("id").asLong() == site.companyId).findFirst().orElseThrow();
    }

    private JsonNode detail(String session, Site site) throws Exception {
        Reply reply = get(session, path(site));
        assertEquals(200, reply.status, reply.body());
        return reply.json();
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /** Wednesday at 22:00 UTC, which is the same day in every zone used here. */
    private LocalDateTime nextWednesday() {
        LocalDateTime wednesday = utcNow().toLocalDate().with(TemporalAdjusters.next(DayOfWeek.WEDNESDAY)).atTime(22, 0);
        pass(Duration.between(utcNow(), wednesday));
        return wednesday;
    }

    private void alert(Site site, LocalDateTime createdAt, LocalDateTime resolvedAt) {
        TimeAlert alert = new TimeAlert();
        alert.setCompany(site.company());
        alert.setUser(site.worker);
        alert.setType(TimeAlert.OUTSIDE_AREA);
        alert.setDate(createdAt.toLocalDate());
        alert.setCreatedAt(createdAt);
        alert.setResolvedAt(resolvedAt);
        alertRepository.save(alert);
    }

    private void payrollRun(Site site, LocalDate payDate) {
        PayrollRun run = new PayrollRun();
        run.setCompany(site.company());
        run.setPeriodStart(payDate.minusDays(13));
        run.setPeriodEnd(payDate.minusDays(7));
        run.setPayDate(payDate);
        run.setPayFrequency(PayFrequency.WEEKLY);
        payrollRunRepository.save(run);
    }

    private void payment(String customerId, String email, String invoice, String status, double amount, LocalDateTime paidAt) {
        Payment payment = new Payment();
        payment.setStripeCustomerId(customerId);
        payment.setCustomerEmail(email);
        payment.setStripeSessionId(invoice);
        payment.setStatus(status);
        payment.setAmount(amount);
        payment.setCurrency("usd");
        payment.setPaidAt(paidAt);
        paymentRepository.save(payment);
    }

    /** One of everything, so that nothing is skipped for being empty. */
    private void busy(Site site) {
        site.punch(site.worker, EventType.INGRESO, utcNow().minusHours(18), TimeLog.SOURCE_BUTTON);
        alert(site, utcNow().minusHours(1), null);
        payrollRun(site, LocalDate.of(2026, 10, 9));
        payment(site.company().getStripeCustomerId(), site.admin.getEmail(), "in_busy_" + site.number, "failed", 49, utcNow());
    }

    // --- List ---

    @Test
    @DisplayName("A row has the people, plan, workplaces, week, payroll, alerts and timesheets of its company")
    void listRow() throws Exception {
        LocalDateTime now = nextWednesday();
        String session = newOwner().signIn();
        Site site = new Site();
        site.change(company -> company.setPlanPriceId(GROWTH_MONTHLY));
        User second = site.user("second", RoleName.ROLE_TRABAJADOR);
        site.invited("invited");
        User gone = site.user("gone", RoleName.ROLE_TRABAJADOR);
        gone.setAccountActive(false);
        userRepository.save(gone);
        site.punch(site.worker, EventType.INGRESO, now.minusHours(3), TimeLog.SOURCE_BUTTON);
        site.punch(site.worker, EventType.SALIDA, now.minusHours(1), null); // from before there were sources
        site.punch(second, EventType.INGRESO, now.minusHours(2), TimeLog.SOURCE_SCAN);
        // Not punches of anybody: one the system made, one an administrator wrote, one that did not happen yet
        site.punch(second, EventType.SALIDA, now.minusMinutes(5), TimeLog.SOURCE_AUTO_CLOSE);
        site.punch(second, EventType.INGRESO, now.minusMinutes(4), TimeLog.SOURCE_CORRECTION);
        site.punch(second, EventType.SALIDA, now.plusHours(1), TimeLog.SOURCE_BUTTON);
        // Last week's
        site.punch(gone, EventType.INGRESO, now.minusDays(7), TimeLog.SOURCE_BUTTON);
        site.punch(gone, EventType.SALIDA, now.minusDays(7).plusHours(1), TimeLog.SOURCE_BUTTON);
        alert(site, now.minusHours(1), null);
        alert(site, now.minusHours(1), now);
        alert(site, now.plusHours(1), null); // not shown to the company until then
        payrollRun(site, LocalDate.of(2026, 10, 9));
        payrollRun(site, LocalDate.of(2026, 10, 16));
        for (TimesheetStatus status : List.of(TimesheetStatus.SUBMITTED, TimesheetStatus.APPROVED)) {
            WeeklyTimesheet sheet = new WeeklyTimesheet();
            sheet.setUser(site.worker);
            sheet.setWorkWeek(workWeekService.findOrCreateWeek(site.company(), LocalDate.of(2026, 10, 5).plusWeeks(status.ordinal())));
            sheet.setStatus(status);
            timesheetRepository.save(sheet);
        }

        JsonNode row = row(session, site);
        assertEquals("Company " + site.number, row.get("name").asText());
        assertEquals("Growth", row.get("plan").asText());
        assertEquals(GROWTH_MONTHLY, row.get("planPriceId").asText());
        assertEquals("ACTIVE", row.get("subscriptionStatus").asText());
        assertTrue(row.get("suspendedAt").isNull());
        assertTrue(row.get("freeAccessUntil").isNull());
        assertEquals("America/New_York", row.get("timeZone").asText());
        assertEquals(4, row.get("workersTotal").asInt());
        assertEquals(2, row.get("workersActive").asInt());
        assertEquals(1, row.get("workersInvited").asInt());
        assertEquals(50, row.get("workerLimit").asInt());
        assertEquals(1, row.get("administrators").asInt());
        assertEquals(1, row.get("workplaces").asInt());
        assertEquals(now.minusHours(1), LocalDateTime.parse(row.get("lastPunchAt").asText()));
        assertEquals(3, row.get("weekPunches").asInt());
        assertEquals(2, row.get("weekWorkers").asInt());
        assertEquals("2026-10-16", row.get("lastPayDate").asText());
        assertEquals(2, row.get("payrollRuns").asInt());
        assertEquals(1, row.get("openAlerts").asInt());
        assertEquals(1, row.get("pendingTimesheets").asInt());
        assertEquals(49.0, row.get("estimatedMonthly").asDouble());
    }

    @Test
    @DisplayName("This week is each company's own: on Monday in UTC it is still Sunday in Los Angeles")
    void weekOfEachCompany() throws Exception {
        LocalDateTime monday = utcNow().toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atTime(3, 0);
        pass(Duration.between(utcNow(), monday));
        String session = newOwner().signIn();
        Site angeles = new Site();
        angeles.change(company -> company.setTimeZone("America/Los_Angeles"));
        Site utc = new Site();
        utc.change(company -> company.setTimeZone(null));
        for (Site site : List.of(angeles, utc)) {
            site.punch(site.worker, EventType.INGRESO, monday.minusHours(20), TimeLog.SOURCE_BUTTON); // Sunday in both
            site.punch(site.worker, EventType.SALIDA, monday.minusHours(16), TimeLog.SOURCE_BUTTON);
            site.punch(site.worker, EventType.INGRESO, monday.minusHours(1), TimeLog.SOURCE_BUTTON); // Monday in UTC only
        }
        assertEquals(3, row(session, angeles).get("weekPunches").asInt());
        assertEquals(1, row(session, angeles).get("weekWorkers").asInt());
        assertEquals(1, row(session, utc).get("weekPunches").asInt());
    }

    @Test
    @DisplayName("Only a paying company with a price of the catalog has an estimate; a plan with no limit has none")
    void estimate() throws Exception {
        Site yearly = new Site();
        yearly.change(company -> {
            company.setPlanPriceId(ENTREPRENEUR_YEARLY);
            company.setSubscriptionStatus(SubscriptionStatus.PAST_DUE);
        });
        Site trial = new Site();
        trial.change(company -> {
            company.setPlanPriceId(GROWTH_MONTHLY);
            company.setSubscriptionStatus(SubscriptionStatus.TRIALING);
        });
        Site unknown = new Site();
        unknown.change(company -> company.setPlanPriceId("price_other"));
        Site free = new Site(); // active, and it pays nothing
        free.change(company -> {
            company.setPlanPriceId(GROWTH_MONTHLY);
            company.setStripeSubscriptionId(null);
        });
        Site unlimited = new Site();
        unlimited.change(company -> company.setSubscriptionPlan("Corporativo"));
        String session = newOwner().signIn();
        assertEquals(PlanCatalog.find(ENTREPRENEUR_YEARLY).orElseThrow().monthlyAmount().doubleValue(),
                row(session, yearly).get("estimatedMonthly").asDouble());
        for (Site site : List.of(trial, unknown, free, unlimited)) {
            assertTrue(row(session, site).get("estimatedMonthly").isNull());
        }
        assertTrue(row(session, unlimited).get("workerLimit").isNull());
    }

    @Test
    @DisplayName("The fields are the ones of the contract")
    void fields() throws Exception {
        Site site = new Site();
        String session = newOwner().signIn();
        List<String> contract = List.of("id", "name", "plan", "planPriceId", "subscriptionStatus", "suspendedAt", "freeAccessUntil", "createdAt",
                "timeZone", "workersTotal", "workersActive", "workersInvited", "workerLimit", "administrators", "workplaces", "lastPunchAt",
                "weekPunches", "weekWorkers", "lastPayDate", "payrollRuns", "openAlerts", "pendingTimesheets", "estimatedMonthly");
        assertEquals(contract, fieldNames(row(session, site)));
        JsonNode detail = detail(session, site);
        assertEquals(List.of("company", "administrators", "workplaces", "payrollRuns", "alerts", "hoursThisWeek", "notes", "payments", "audit"),
                fieldNames(detail));
        List<String> header = new ArrayList<>(contract);
        header.addAll(List.of("address", "phoneNumber", "einLast4", "suspendedReason", "stripeCustomerId", "stripeSubscriptionId", "logoUrl"));
        assertEquals(header.stream().sorted().toList(), fieldNames(detail.get("company")).stream().sorted().toList());
        assertEquals(List.of("id", "fullName", "email", "active", "createdAt", "lastLoginAt"), fieldNames(detail.get("administrators").get(0)));
        assertEquals(List.of("id", "name", "address", "workers"), fieldNames(detail.get("workplaces").get(0)));
        assertEquals(List.of("open", "staleShifts"), fieldNames(detail.get("alerts")));
    }

    @Test
    @DisplayName("The list, the overview and the checks take the same number of statements with more companies")
    void constantStatements() throws Exception {
        String session = newOwner().signIn();
        busy(new Site());
        for (String path : List.of(COMPANIES, "/api/platform/overview", "/api/platform/data-checks")) {
            long before = fresh(session, path);
            for (int i = 0; i < 4; i++) {
                busy(new Site());
            }
            long after = fresh(session, path);
            assertEquals(before, after, path);
            assertTrue(after >= 8 && after <= 30, path + ": " + after);
        }
    }

    /** Statements of a request that finds nothing kept. */
    private long fresh(String session, String path) throws Exception {
        pass(PlatformCache.LIFETIME.multipliedBy(3));
        get(session, "/api/platform/auth/me"); // says that the session was used, which is written once in a while
        return statements(() -> assertEquals(200, get(session, path).status));
    }

    @Test
    @DisplayName("One company takes the same number of statements with more people, shifts, payrolls and payments")
    void constantStatementsOfOne() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        busy(site);
        get(session, path(site));
        long before = statements(() -> detail(session, site));
        for (int i = 0; i < 4; i++) {
            User worker = site.user("more" + i, RoleName.ROLE_TRABAJADOR);
            site.user("boss" + i, RoleName.ROLE_ADMINISTRADOR);
            site.punch(worker, EventType.INGRESO, utcNow().minusHours(20 + i), TimeLog.SOURCE_BUTTON);
            payrollRun(site, LocalDate.of(2026, 9, 1 + i));
            payment(site.company().getStripeCustomerId(), null, "in_more_" + site.number + "_" + i, "succeeded", 49, utcNow());
        }
        assertEquals(before, statements(() -> detail(session, site)));
    }

    @Test
    @DisplayName("The list is kept for half a minute, and what is done in the panel shows at once")
    void cache() throws Exception {
        Site site = new Site();
        String session = newOwner().signIn();
        pass(PlatformCache.LIFETIME);
        assertEquals("Company " + site.number, row(session, site).get("name").asText());
        site.change(company -> company.setCompanyName("Changed outside " + site.number));
        assertEquals("Company " + site.number, row(session, site).get("name").asText());
        assertEquals("Changed outside " + site.number, detail(session, site).get("company").get("name").asText()); // never kept
        pass(PlatformCache.LIFETIME);
        assertEquals("Changed outside " + site.number, row(session, site).get("name").asText());

        long suspended = get(session, "/api/platform/overview").json().get("companies").get("suspended").asLong();
        assertEquals(204, post(session, path(site) + "/suspend", Map.of("reason", REASON)).status);
        assertFalse(row(session, site).get("suspendedAt").isNull());
        assertEquals(suspended + 1, get(session, "/api/platform/overview").json().get("companies").get("suspended").asLong());
        assertEquals(204, post(session, path(site) + "/reactivate", Map.of("reason", REASON)).status);
        assertTrue(row(session, site).get("suspendedAt").isNull());
    }

    // --- One company ---

    @Test
    @DisplayName("One company: administrators, workplaces, payrolls, alerts, notes, payments and what was done to it")
    void detailOfOne() throws Exception {
        Site site = new Site();
        Site other = new Site();
        site.change(company -> {
            company.setAddress("1 Example St");
            company.setPhoneNumber("305");
            company.setLogoUrl("https://example.test/logo.png");
        });
        User retired = site.user("retired", RoleName.ROLE_ADMINISTRADOR);
        retired.setAccountActive(false);
        userRepository.save(retired);
        payrollRun(site, LocalDate.of(2026, 10, 9));
        payrollRun(other, LocalDate.of(2026, 10, 10));
        User forgetful = site.user("forgetful", RoleName.ROLE_TRABAJADOR);
        LocalDateTime opened = utcNow().minusHours(17);
        site.punch(forgetful, EventType.INGRESO, opened, TimeLog.SOURCE_BUTTON);
        site.punch(forgetful, EventType.INICIO_ALMUERZO, opened.plusHours(4), TimeLog.SOURCE_BUTTON);
        site.punch(site.worker, EventType.INGRESO, utcNow().minusHours(15), TimeLog.SOURCE_BUTTON); // not yet
        alert(site, utcNow().minusHours(1), null);
        payment(site.company().getStripeCustomerId(), "billing@else.test", "in_a" + site.number, "succeeded", 49.0, utcNow().minusDays(2));
        payment(null, site.admin.getEmail().toUpperCase(), "in_b" + site.number, "succeeded", 48.999, utcNow().minusDays(40));
        payment(other.company().getStripeCustomerId(), site.admin.getEmail(), "in_c" + site.number, "succeeded", 5.0, utcNow().minusDays(1)); // the other's
        payment("cus_of_nobody", site.admin.getEmail(), "in_d" + site.number, "failed", 7.0, utcNow().minusDays(3));

        Owner owner = newOwner();
        String session = owner.signIn();
        post(session, path(site) + "/notes", Map.of("text", "  Called them  "));
        post(session, path(site) + "/suspend", Map.of("reason", REASON));
        JsonNode detail = detail(session, site);

        JsonNode company = detail.get("company");
        assertEquals(site.companyId, company.get("id").asLong());
        assertEquals("1 Example St", company.get("address").asText());
        assertEquals("305", company.get("phoneNumber").asText());
        assertEquals(site.company().getEin().substring(6), company.get("einLast4").asText());
        assertEquals(REASON, company.get("suspendedReason").asText());
        assertEquals(site.company().getStripeCustomerId(), company.get("stripeCustomerId").asText());
        assertEquals(site.company().getStripeSubscriptionId(), company.get("stripeSubscriptionId").asText());
        assertEquals("https://example.test/logo.png", company.get("logoUrl").asText());
        assertEquals(2, detail.get("administrators").size());
        for (JsonNode admin : detail.get("administrators")) {
            assertEquals(admin.get("email").asText().equals(site.admin.getEmail()), admin.get("active").asBoolean());
        }
        assertEquals(1, detail.get("workplaces").size());
        assertEquals(1, detail.get("workplaces").get(0).get("workers").asInt());
        assertEquals(1, detail.get("payrollRuns").size());
        assertEquals("2026-10-09", detail.get("payrollRuns").get(0).get("payDate").asText());
        assertEquals(2, detail.get("alerts").get("open").asInt());
        assertEquals(2, company.get("openAlerts").asInt());
        JsonNode stale = detail.get("alerts").get("staleShifts");
        assertEquals(1, stale.size(), stale.toString());
        assertEquals(forgetful.getFullName(), stale.get(0).get("workerName").asText());
        assertEquals(opened, LocalDateTime.parse(stale.get(0).get("since").asText()));
        assertEquals(site.workplace.getName(), stale.get(0).get("workplaceName").asText());
        assertEquals(1, detail.get("notes").size());
        assertEquals("Called them", detail.get("notes").get(0).get("text").asText());
        assertEquals(owner.email, detail.get("notes").get(0).get("adminEmail").asText());
        JsonNode payments = detail.get("payments");
        assertEquals(List.of("in_a" + site.number, "in_d" + site.number, "in_b" + site.number), payments.findValuesAsText("invoiceId"));
        assertEquals(49.0, payments.get(2).get("amount").asDouble());
        assertEquals("USD", payments.get(0).get("currency").asText());
        assertEquals(site.companyId, payments.get(2).get("companyId").asLong());
        assertEquals(List.of("COMPANY_SUSPENDED", "NOTE_ADDED"), detail.get("audit").findValuesAsText("action"));
        assertEquals(REASON, detail.get("audit").get(0).get("reason").asText());
        assertEquals(owner.email, detail.get("audit").get(0).get("actor").asText());

        JsonNode empty = detail(session, new Site());
        assertEquals(0, empty.get("payments").size());
        assertEquals(0.0, empty.get("hoursThisWeek").asDouble());
        refused(get(session, COMPANIES + "/999999999"), 404, "NOT_FOUND");
        refused(get(session, COMPANIES + "/abc"), 400, "INVALID_REQUEST");
    }

    @Test
    @DisplayName("Forgotten shifts are the ones the company itself is told about")
    void staleLikeTheCompany() throws Exception {
        Site site = new Site();
        LocalDateTime now = utcNow();
        User closed = site.user("closed", RoleName.ROLE_TRABAJADOR);
        site.punch(closed, EventType.INGRESO, now.minusHours(30), TimeLog.SOURCE_BUTTON);
        site.punch(closed, EventType.SALIDA, now.minusHours(20), TimeLog.SOURCE_BUTTON);
        User lunch = site.user("lunch", RoleName.ROLE_TRABAJADOR);
        site.punch(lunch, EventType.INGRESO, now.minusHours(18), TimeLog.SOURCE_BUTTON);
        site.punch(lunch, EventType.FINAL_ALMUERZO, now.minusHours(1), TimeLog.SOURCE_BUTTON);
        User noClockIn = site.user("noclockin", RoleName.ROLE_TRABAJADOR);
        site.punch(noClockIn, EventType.SALIDA, now.minusHours(50), TimeLog.SOURCE_BUTTON);
        site.punch(noClockIn, EventType.INICIO_ALMUERZO, now.minusHours(40), TimeLog.SOURCE_BUTTON);
        User again = site.user("again", RoleName.ROLE_TRABAJADOR);
        site.punch(again, EventType.INGRESO, now.minusHours(40), TimeLog.SOURCE_BUTTON);
        site.punch(again, EventType.INGRESO, now.minusHours(2), TimeLog.SOURCE_BUTTON);
        User left = site.user("left", RoleName.ROLE_TRABAJADOR);
        site.punch(left, EventType.INGRESO, now.minusHours(60), TimeLog.SOURCE_BUTTON);
        left.setAccountActive(false);
        userRepository.save(left);
        site.punch(site.admin, EventType.INGRESO, now.minusHours(60), TimeLog.SOURCE_BUTTON);

        JsonNode stale = detail(newOwner().signIn(), site).get("alerts").get("staleShifts");
        List<String> expected = List.of(noClockIn.getFullName(), lunch.getFullName());
        assertEquals(expected, stale.findValuesAsText("workerName"));
        Reply own = get(jwt(site.admin), "/api/admin/time-alerts");
        assertEquals(200, own.status, own.body());
        assertEquals(expected.stream().sorted().toList(), own.json().findValuesAsText("workerName").stream().sorted().toList(), own.body());
    }

    @Test
    @DisplayName("Hours of this week are counted as payroll does: with the lunch rule, without open shifts")
    void hoursThisWeek() throws Exception {
        LocalDateTime now = nextWednesday();
        Site site = new Site();
        LunchPolicy lunch = new LunchPolicy();
        lunch.setCompany(site.company());
        lunch.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        lunch.setLunchMinutes(30);
        lunch.setMinShiftMinutes(360);
        lunch.setCreatedAt(now);
        lunchPolicyRepository.save(lunch);
        User second = site.user("second", RoleName.ROLE_TRABAJADOR);
        site.punch(site.worker, EventType.INGRESO, now.minusHours(8), TimeLog.SOURCE_BUTTON);
        site.punch(site.worker, EventType.SALIDA, now, TimeLog.SOURCE_BUTTON); // 8 h less the lunch
        site.punch(second, EventType.INGRESO, now.minusHours(5), TimeLog.SOURCE_BUTTON);
        site.punch(second, EventType.SALIDA, now.minusMinutes(150), TimeLog.SOURCE_AUTO_CLOSE); // 2.5 h
        site.punch(second, EventType.INGRESO, now.minusHours(1), TimeLog.SOURCE_BUTTON); // open
        site.punch(second, EventType.INGRESO, now.minusDays(7), TimeLog.SOURCE_BUTTON); // last week
        site.punch(second, EventType.SALIDA, now.minusDays(7).plusHours(1), TimeLog.SOURCE_BUTTON);
        assertEquals(10.0, detail(newOwner().signIn(), site).get("hoursThisWeek").asDouble());
    }

    @Test
    @DisplayName("No answer has a whole EIN, a password, a token, a tax form or a rate")
    void nothingSensitive() throws Exception {
        Site site = new Site();
        site.admin.setPasswordResetToken("reset-secret-" + site.number);
        userRepository.save(site.admin);
        site.worker.setW9Data("{\"ssn\":\"111-22-3333\"}");
        site.worker.setW4Data("{\"ssn\":\"111-22-3333\"}");
        site.worker.setAddress("99 Private Rd");
        userRepository.save(site.worker);
        User invited = site.invited("invited");
        String session = newOwner().signIn();
        for (Reply reply : List.of(get(session, COMPANIES), get(session, path(site)), get(session, "/api/platform/overview"),
                get(session, "/api/platform/data-checks"), get(session, "/api/platform/audit"), get(session, "/api/platform/audit?source=COMPANY"),
                get(session, "/api/platform/health"), post(session, "/api/platform/users/search", Map.of("companyId", site.companyId)))) {
            assertEquals(200, reply.status, reply.body());
            for (String secret : List.of(site.company().getEin(), site.company().getEin().replace("-", ""), site.admin.getPasswordHash(), "$2a$",
                    "reset-secret", "111-22-3333", "99 Private Rd", invited.getRegistrationToken(), "passwordHash", "registrationToken", "w9Data",
                    "w4Data", "hourlyRate", "qrPin", "tokenHash")) {
                assertFalse(reply.body().contains(secret), secret);
            }
            assertTrue(reply.response.getHeader("Cache-Control").contains("no-store"), reply.response.getHeader("Cache-Control"));
        }
    }

    @Test
    @DisplayName("The plans of the catalog, with exactly these fields")
    void plans() throws Exception {
        JsonNode plans = get(newOwner().signIn(), "/api/platform/plans").json();
        assertEquals(PlanCatalog.all().size(), plans.size());
        assertEquals(List.of("priceId", "name", "interval", "amount", "workerLimit"), fieldNames(plans.get(0)));
        for (JsonNode plan : plans) {
            assertTrue(List.of("month", "year").contains(plan.get("interval").asText()));
            assertEquals(plan.get("name").asText().equals("Corporate"), plan.get("workerLimit").isNull(), plan.toString());
        }
    }
}
