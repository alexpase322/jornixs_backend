package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAudit;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The platform owner looking at a company: reads its administrator's screens, and nothing else. */
class ViewAsApiTest extends PlatformApiSupport {

    private Reply open(String session, Long companyId, Object body) throws Exception {
        return post(session, "/api/platform/companies/" + companyId + "/view-as", body);
    }

    private String view(String session, Site site) throws Exception {
        Reply reply = open(session, site.companyId, Map.of("reason", REASON));
        assertEquals(200, reply.status, reply.body());
        return reply.text("token");
    }

    private static String normalized(String pattern) {
        return pattern.replaceAll("\\{[^}]*}", "{id}");
    }

    private static boolean signedOut(Reply reply) throws Exception {
        return reply.status == 403 && reply.body().isEmpty();
    }

    @Test
    @DisplayName("Opening a view says what it is, and is written down with its reason")
    void opens() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        Reply reply = open(session, site.companyId, Map.of("reason", "  " + REASON + " "));
        assertEquals(200, reply.status, reply.body());
        assertEquals(site.companyId, reply.json().get("companyId").asLong());
        assertEquals("Company " + site.number, reply.text("companyName"));
        assertEquals(site.admin.getFullName(), reply.text("adminName"));
        assertEquals(utcNow().plus(ViewAsService.LIFETIME), LocalDateTime.parse(reply.text("expiresAt")));
        PlatformAudit entry = owner.audit().get(0);
        assertEquals(PlatformAuditService.COMPANY_VIEWED, entry.getAction());
        assertEquals(site.companyId, entry.getCompanyId());
        assertEquals(REASON, entry.getReason());
        // Looking is not logging in
        assertNull(userRepository.findById(site.admin.getId()).orElseThrow().getLastLoginAt());
    }

    @Test
    @DisplayName("A reason, a company and an active administrator are needed")
    void needs() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        for (Object body : new Object[]{Map.of(), Map.of("reason", ""), Map.of("reason", "   "), Map.of("reason", "x".repeat(301))}) {
            refused(open(session, site.companyId, body), 400, "INVALID_REASON");
        }
        refused(open(session, 999_999L, Map.of("reason", REASON)), 404, "NOT_FOUND");
        site.admin.setAccountActive(false);
        userRepository.save(site.admin);
        refused(open(session, site.companyId, Map.of("reason", REASON)), 409, "NO_ADMIN");
        assertFalse(owner.auditActions().contains(PlatformAuditService.COMPANY_VIEWED));
    }

    @Test
    @DisplayName("The administrator's screens open, with that company's data and no other")
    void reads() throws Exception {
        Site site = new Site();
        Site other = new Site();
        String view = view(newOwner().signIn(), site);
        assertEquals(200, get(view, "/api/admin/dashboard-stats").status);
        JsonNode workers = get(view, "/api/admin/workers").json();
        assertTrue(workers.toString().contains(site.worker.getEmail()));
        assertFalse(workers.toString().contains(other.worker.getEmail()));
        assertEquals(200, get(view, "/api/admin/workers/" + site.worker.getId()).status);
        assertNotEquals(200, get(view, "/api/admin/workers/" + other.worker.getId()).status);
        for (String path : List.of("/api/admin/work-locations", "/api/admin/company", "/api/admin/company/time-zone", "/api/admin/lunch-policy",
                "/api/admin/time-alerts", "/api/admin/payroll/settings", "/api/admin/payroll/runs", "/api/admin/timesheets/submitted")) {
            Reply reply = get(view, path);
            assertEquals(200, reply.status, path + " " + reply.body());
        }
        // The administrator's own token is as it was
        assertEquals(200, get(jwt(site.admin), "/api/admin/workers").status);
    }

    @Test
    @DisplayName("Everything else of the whole application is refused, whatever the method")
    void readOnly() throws Exception {
        Site site = new Site();
        String view = view(newOwner().signIn(), site);
        Set<String> allowed = ViewAsService.ALLOWED.stream().map(ViewAsApiTest::normalized).collect(Collectors.toSet());
        Set<String> seen = new TreeSet<>();
        List<Endpoint> all = endpoints("/api/").stream().filter(endpoint -> !endpoint.path().startsWith("/api/platform/")).toList();
        assertTrue(all.size() > 80, "only " + all.size());
        for (Endpoint endpoint : all) {
            if (endpoint.method() == HttpMethod.GET && allowed.contains(normalized(endpoint.pattern()))) {
                seen.add(normalized(endpoint.pattern()));
                assertNotEquals("READ_ONLY", get(view, endpoint.path()).code(), endpoint.toString());
            } else {
                refused(call(view, endpoint.method(), endpoint.path(), Map.of()), 403, "READ_ONLY");
            }
            // Also with the methods nobody mapped
            for (HttpMethod method : List.of(HttpMethod.HEAD, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.PATCH, HttpMethod.OPTIONS)) {
                assertEquals(403, call(view, method, endpoint.path(), null).status, method + " " + endpoint.path());
            }
        }
        // The list has nothing that does not exist, such as an old path or one with a typing mistake
        assertEquals(new TreeSet<>(allowed), seen);
    }

    @Test
    @DisplayName("What the spec denies by name is refused")
    void denied() throws Exception {
        Site site = new Site();
        String view = view(newOwner().signIn(), site);
        String worker = "/api/admin/workers/" + site.worker.getId();
        String workplace = "/api/admin/work-locations/" + site.workplace.getId();
        for (String path : List.of(worker + "/w4/pdf", worker + "/w4/1/pdf", "/api/admin/payroll/forms/941/pdf", "/api/admin/payroll/forms/940/pdf",
                "/api/admin/payroll/forms/w2/pdf", "/api/admin/payroll/paystubs/1/pdf", "/api/admin/payroll/runs/1/paystubs/pdf",
                workplace + "/sign", workplace + "/sign/qr", workplace + "/sign/pdf",
                "/api/worker/timelogs", "/api/profile", "/api/payments/cancel-subscription", "/api/scan/x", "/api/auth/registration-info?token=x",
                "/api/admin/workers/", "/api/admin/workers//1", "/api/nothing")) {
            Reply reply = get(view, path);
            assertTrue(reply.status >= 400, path + " " + reply.status);
        }
        for (String path : List.of(worker + "/w4/pdf", "/api/admin/payroll/forms/941/pdf", "/api/admin/payroll/paystubs/1/pdf",
                "/api/admin/payroll/runs/1/paystubs/pdf", workplace + "/sign", workplace + "/sign/qr", workplace + "/sign/pdf")) {
            refused(get(view, path), 403, "READ_ONLY");
        }
    }

    @Test
    @DisplayName("EIN and Stripe ids are shown by their last four characters only; the administrator sees them whole")
    void masked() throws Exception {
        Site site = new Site();
        String view = view(newOwner().signIn(), site);
        JsonNode seen = get(view, "/api/admin/company").json();
        assertEquals("****" + site.company().getEin().substring(6), seen.get("ein").asText());
        assertEquals("****C123", seen.get("stripeCustomerId").asText());
        assertEquals("****S123", seen.get("stripeSubscriptionId").asText());
        JsonNode own = get(jwt(site.admin), "/api/admin/company").json();
        assertEquals(site.company().getEin(), own.get("ein").asText());
        assertEquals(site.company().getStripeCustomerId(), own.get("stripeCustomerId").asText());
        // And nowhere else
        for (String pattern : ViewAsService.ALLOWED) {
            Reply reply = get(view, pattern.replace("{id}", String.valueOf(site.worker.getId())));
            assertFalse(reply.body().contains(site.company().getEin()), pattern);
            assertFalse(reply.body().contains("cus_test_"), pattern);
            assertFalse(reply.body().contains("sub_test_"), pattern);
            assertFalse(reply.body().contains("passwordHash"), pattern);
        }
    }

    @Test
    @DisplayName("It ends with the platform session: signed out, closed from another place, or not used")
    void endsWithSession() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        String view = view(session, site);
        assertEquals(200, get(view, "/api/admin/workers").status);
        post(session, "/api/platform/auth/logout", null);
        assertTrue(signedOut(get(view, "/api/admin/workers")));

        session = owner.signIn();
        view = view(session, site);
        assertEquals(204, call(session, HttpMethod.DELETE, "/api/platform/auth/sessions/" + get(session, "/api/platform/auth/sessions").json().get(0).get("id").asLong(), null).status);
        assertTrue(signedOut(get(view, "/api/admin/workers")));

        session = owner.signIn();
        view = view(session, site);
        pass(Duration.ofMinutes(20));
        assertEquals(200, get(view, "/api/admin/workers").status); // looking does not keep the session open
        pass(Duration.ofMinutes(10));
        assertTrue(signedOut(get(view, "/api/admin/workers")));
        refused(get(session, "/api/platform/auth/me"), 401, "PLATFORM_SIGN_IN");
    }

    @Test
    @DisplayName("It ends when the owner is taken out of the settings, or the administrator is not one any more")
    void endsWithPeople() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String view = view(owner.signIn(), site);
        platformAdmins.emails.remove(owner.email);
        assertTrue(signedOut(get(view, "/api/admin/workers")));
        platformAdmins.emails.add(owner.email);
        assertEquals(200, get(view, "/api/admin/workers").status);
        site.admin.setAccountActive(false);
        userRepository.save(site.admin);
        assertTrue(signedOut(get(view, "/api/admin/workers")));
    }

    @Test
    @DisplayName("It never lasts longer than the platform session")
    void neverLonger() throws Exception {
        Site site = new Site();
        String session = newOwner().signIn();
        for (int i = 0; i < 23; i++) {
            pass(Duration.ofMinutes(20));
            assertEquals(200, get(session, "/api/platform/auth/me").status);
        }
        pass(Duration.ofMinutes(10)); // 7 h 50
        Reply reply = open(session, site.companyId, Map.of("reason", REASON));
        assertEquals(utcNow().plusMinutes(10), LocalDateTime.parse(reply.text("expiresAt")));
    }

    @Test
    @DisplayName("A token that says it is a view without a session behind it counts for nothing")
    void forgedClaims() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        owner.signIn();
        long sessionId = platformSessionRepository.findAll().stream().mapToLong(session -> session.getId()).max().orElseThrow();
        for (Map<String, Object> claims : List.<Map<String, Object>>of(
                Map.of(ViewAsService.SESSION_CLAIM, 999_999, ViewAsService.COMPANY_CLAIM, site.companyId),
                Map.of(ViewAsService.SESSION_CLAIM, sessionId, ViewAsService.COMPANY_CLAIM, site.companyId + 1),
                Map.of(ViewAsService.SESSION_CLAIM, sessionId),
                Map.of(ViewAsService.COMPANY_CLAIM, site.companyId),
                Map.of(ViewAsService.SESSION_CLAIM, "x", ViewAsService.COMPANY_CLAIM, "y"))) {
            assertTrue(signedOut(get(jwtService.generateToken(claims, site.admin, 60_000), "/api/admin/workers")), claims.toString());
        }
        // Nor one for a worker
        String worker = jwtService.generateToken(Map.of(ViewAsService.SESSION_CLAIM, sessionId, ViewAsService.COMPANY_CLAIM, site.companyId), site.worker, 60_000);
        assertTrue(signedOut(get(worker, "/api/worker/timelogs/today")));
    }

    @Test
    @DisplayName("A suspended company can be looked at")
    void suspendedCompany() throws Exception {
        Site site = new Site();
        site.change(company -> company.setSuspendedAt(utcNow()));
        String view = view(newOwner().signIn(), site);
        assertEquals(200, get(view, "/api/admin/workers").status);
        refused(get(jwt(site.admin), "/api/admin/workers"), 403, "COMPANY_SUSPENDED");
    }
}
