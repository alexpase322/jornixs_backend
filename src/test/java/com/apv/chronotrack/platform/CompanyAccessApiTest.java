package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.NotificationSchedulerService;
import com.apv.chronotrack.service.PlanCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** What a suspension and free access change for a company, and what they do not. */
class CompanyAccessApiTest extends PlatformApiSupport {

    @Autowired NotificationSchedulerService scheduler;

    private Reply login(User user) throws Exception {
        return post(null, "/api/auth/login", Map.of("email", user.getEmail(), "password", PASSWORD));
    }

    private void suspend(Site site) {
        site.change(company -> {
            company.setSuspendedAt(utcNow());
            company.setSuspendedReason("Internal reason");
        });
    }

    // --- Suspension ---

    @Test
    @DisplayName("A suspended administrator does not log in, and is told why; the reason itself is not shown")
    void suspendedLogin() throws Exception {
        Site site = new Site();
        assertEquals(200, login(site.admin).status);
        suspend(site);
        Reply reply = login(site.admin);
        refused(reply, 403, "COMPANY_SUSPENDED");
        assertEquals("This account is suspended. Please contact Jornixs support.", reply.text("message"));
        assertFalse(reply.body().contains("Internal reason"));
        // A wrong password says nothing about the company
        Reply wrong = post(null, "/api/auth/login", Map.of("email", site.admin.getEmail(), "password", "wrong"));
        assertNotEquals("COMPANY_SUSPENDED", wrong.code());
        site.change(company -> company.setSuspendedAt(null));
        assertEquals(200, login(site.admin).status);
    }

    @Test
    @DisplayName("Suspended in the middle of a session: the administrator is refused everywhere, the worker clocks in and out")
    void suspendedMidSession() throws Exception {
        Site site = new Site();
        Site other = new Site();
        String admin = jwt(site.admin);
        String worker = jwt(site.worker);
        assertEquals(200, get(admin, "/api/admin/workers").status);
        suspend(site);

        for (String prefix : List.of("/api/admin/", "/api/reports", "/api/timesheets", "/api/worker/")) {
            for (Endpoint endpoint : endpoints(prefix)) {
                refused(call(admin, endpoint.method(), endpoint.path(), Map.of()), 403, "COMPANY_SUSPENDED");
            }
        }
        refused(post(admin, "/api/auth/invite", Map.of()), 403, "COMPANY_SUSPENDED");
        refused(post(admin, "/api/payments/cancel-subscription", Map.of()), 403, "COMPANY_SUSPENDED");
        // Readable by the web application of the company
        Reply fromBrowser = send(MockMvcRequestBuilders.get("/api/admin/workers").header("Authorization", "Bearer " + admin).header("Origin", "https://www.jornixs.com"));
        refused(fromBrowser, 403, "COMPANY_SUSPENDED");
        assertEquals("https://www.jornixs.com", fromBrowser.response.getHeader("Access-Control-Allow-Origin"));

        assertEquals(200, login(site.worker).status);
        Reply in = post(worker, "/api/worker/timelogs/clock-in", Map.of("latitude", 25.0, "longitude", -80.0));
        assertEquals(200, in.status, in.body());
        Reply out = post(worker, "/api/worker/timelogs/clock-out", null);
        assertEquals(200, out.status, out.body());
        assertEquals(List.of(EventType.INGRESO, EventType.SALIDA), timeLogRepository.findAll().stream()
                .filter(log -> log.getUser().getId().equals(site.worker.getId())).map(log -> log.getEventType()).toList());
        assertEquals(200, get(worker, "/api/worker/payroll/paystubs").status);
        // Other companies notice nothing
        assertEquals(200, get(jwt(other.admin), "/api/admin/workers").status);

        site.change(company -> company.setSuspendedAt(null));
        assertEquals(200, get(admin, "/api/admin/workers").status);
    }

    @Test
    @DisplayName("The worker of a suspended company scans the sign as before")
    void suspendedScan() throws Exception {
        Site site = new Site();
        Reply sign = post(jwt(site.admin), "/api/admin/work-locations/" + site.workplace.getId() + "/sign", null);
        assertEquals(200, sign.status, sign.body());
        String token = sign.text("url").replace("https://www.example.test/s/", "");
        suspend(site);
        Reply signIn = send(scan(token + "/sign-in", Map.of("email", site.worker.getEmail(), "password", PASSWORD)));
        assertEquals(200, signIn.status, signIn.body());
        String credential = signIn.response.getHeader("Set-Cookie").replaceFirst("^jx_scan=([^;]*);.*$", "$1");
        Reply punch = send(scan(token + "/scan", Map.of("scanId", UUID.randomUUID().toString(),
                // At the workplace: a clock-in by scan needs it
                "position", Map.of("latitude", site.workplace.getLatitude(), "longitude", site.workplace.getLongitude(), "accuracy", 5.0)))
                .cookie(new jakarta.servlet.http.Cookie("jx_scan", credential)));
        assertEquals(200, punch.status, punch.body());
        assertEquals("RECORDED", punch.text("status"), punch.body());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder scan(String path, Object body) throws Exception {
        return MockMvcRequestBuilders.post("/api/scan/" + path).header("X-Jornixs-Scan", "1")
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
    }

    @Test
    @DisplayName("Nobody registers as a worker of a suspended company")
    void suspendedRegistration() throws Exception {
        Site site = new Site();
        User invited = fresh(site.worker);
        invited.setAccountActive(false);
        invited.setRegistrationToken("invite-" + site.number);
        invited.setTokenExpiryDate(LocalDateTime.now().plusDays(1));
        userRepository.save(invited);
        String info = "/api/auth/registration-info?token=invite-" + site.number;
        assertEquals(200, get(null, info).status);
        suspend(site);
        refused(get(null, info), 403, "COMPANY_SUSPENDED");
        refused(send(MockMvcRequestBuilders.post("/api/auth/complete-registration").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("token", "invite-" + site.number, "password", PASSWORD, "fullName", "New Worker")))),
                403, "COMPANY_SUSPENDED");
        assertFalse(fresh(invited).isEnabled());
        assertEquals("invite-" + site.number, fresh(invited).getRegistrationToken());
    }

    @Test
    @DisplayName("A suspended company gets no scheduled e-mails; the others do")
    void suspendedScheduler() {
        Site site = new Site();
        Site other = new Site();
        suspend(site);
        scheduler.sendAdminSummaries();
        verify(emailService, atLeastOnce()).sendAdminWeeklySummary(argThat(user -> user.getId().equals(other.admin.getId())), any());
        verify(emailService, never()).sendAdminWeeklySummary(argThat(user -> user.getId().equals(site.admin.getId())), any());
    }

    // --- Free access ---

    @Test
    @DisplayName("With free access, both log in without a payment until the end of its last day where the company is")
    void freeAccess() throws Exception {
        Site site = new Site();
        site.change(company -> {
            company.setSubscriptionStatus(SubscriptionStatus.CANCELED);
            company.setStripeCustomerId(null);
            company.setStripeSubscriptionId(null);
        });
        assertNotEquals(200, login(site.admin).status);
        assertNotEquals(200, login(site.worker).status);

        // Not the server's day: 4 a.m. UTC is still the day before in New York
        while (clock.now.atZone(java.time.ZoneOffset.UTC).getHour() != 4) {
            pass(java.time.Duration.ofHours(1));
        }
        LocalDate serverDay = LocalDate.ofInstant(clock.now, java.time.ZoneOffset.UTC);
        LocalDate companyDay = LocalDate.ofInstant(clock.now, java.time.ZoneId.of("America/New_York"));
        assertEquals(serverDay.minusDays(1), companyDay);
        site.change(company -> company.setFreeAccessUntil(companyDay));
        assertEquals(200, login(site.admin).status);
        assertEquals(200, login(site.worker).status);
        pass(java.time.Duration.ofHours(2));
        assertNotEquals(200, login(site.admin).status);
        assertNotEquals(200, login(site.worker).status);
    }

    @Test
    @DisplayName("Free access does not open a suspended company, and its end changes nothing for one that pays")
    void freeAccessLimits() throws Exception {
        Site site = new Site();
        site.change(company -> company.setFreeAccessUntil(LocalDate.of(2000, 1, 1)));
        assertEquals(200, login(site.admin).status);
        site.change(company -> company.setFreeAccessUntil(LocalDate.of(2999, 1, 1)));
        suspend(site);
        refused(login(site.admin), 403, "COMPANY_SUSPENDED");
        assertEquals(200, login(site.worker).status);
    }

    @Test
    @DisplayName("A free invitation makes a free company; a paid one makes the company it made before")
    void registration() throws Exception {
        LocalDate until = LocalDate.of(2999, 1, 1);
        Company free = register(until);
        assertEquals(until, free.getFreeAccessUntil());
        assertEquals("Growth", free.getSubscriptionPlan());
        assertNull(free.getStripeSubscriptionId());
        User admin = userRepository.findByCompany(free).get(0);
        assertEquals(200, login(admin).status);

        Company paid = register(null);
        assertNull(paid.getFreeAccessUntil());
        assertNotNull(paid.getStripeSubscriptionId());
    }

    private Company register(LocalDate freeUntil) throws Exception {
        String id = UUID.randomUUID().toString();
        String ein = String.valueOf(Math.abs(id.hashCode()));
        RegistrationInvitation invitation = new RegistrationInvitation();
        invitation.setEmail("new-" + id + "@company.test");
        invitation.setToken(id);
        invitation.setExpiryDate(LocalDateTime.now().plusDays(1));
        invitation.setPlanId(PlanCatalog.all().stream().filter(plan -> plan.name().equals("Growth")).findFirst().orElseThrow().priceId());
        invitation.setFreeAccessUntil(freeUntil);
        if (freeUntil == null) {
            invitation.setStripeCustomerId("cus_" + id);
            invitation.setStripeSubscriptionId("sub_" + id);
        }
        invitationRepository.save(invitation);
        Map<String, Object> body = new HashMap<>(Map.of("token", id, "companyName", "New Company", "companyAddress", "1 Example Ave",
                "companyPhoneNumber", "305-555-0100", "ein", ein, "adminFullName", "New Admin", "adminEmail", invitation.getEmail(),
                "adminPassword", PASSWORD, "workLatitude", 25.0, "workLongitude", -80.0));
        body.put("geofenceRadiusMeters", 150.0);
        body.put("termsAccepted", true);
        Reply reply = call(null, HttpMethod.POST, "/api/auth/register-company", body);
        assertTrue(reply.status < 300, reply.status + " " + reply.body());
        return companyRepository.findByEin(ein).orElseThrow();
    }

    // --- Last sign-in ---

    @Test
    @DisplayName("A login is written down, a failed or refused one is not")
    void lastLogin() throws Exception {
        Site site = new Site();
        post(null, "/api/auth/login", Map.of("email", site.worker.getEmail(), "password", "wrong"));
        assertNull(fresh(site.worker).getLastLoginAt());
        assertEquals(200, login(site.worker).status);
        assertEquals(utcNow(), fresh(site.worker).getLastLoginAt());
        assertNull(fresh(site.admin).getLastLoginAt());
        suspend(site);
        login(site.admin);
        assertNull(fresh(site.admin).getLastLoginAt());
    }

    @Test
    @DisplayName("Companies and their people do not see any of it")
    void notShown() throws Exception {
        Site site = new Site();
        site.change(company -> company.setFreeAccessUntil(LocalDate.of(2999, 1, 1)));
        login(site.worker);
        for (String path : List.of("/api/admin/company", "/api/admin/workers", "/api/admin/workers/" + site.worker.getId())) {
            String body = get(jwt(site.admin), path).body();
            for (String name : List.of("suspended", "freeAccess", "lastLogin")) {
                assertFalse(body.contains(name), path + " " + name);
            }
        }
    }
}
