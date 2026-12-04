package com.apv.chronotrack.scan;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.ScanDevice;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.utils.ScanTokens;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who can scan, with the real security filters. */
@ExtendWith(OutputCaptureExtension.class)
class ScanSecurityTest extends ScanApiSupport {

    private Site site;
    private Site other;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        site = new Site("America/New_York");
        other = new Site("America/Chicago");
        token = site.northToken;
    }

    private List<ScanDevice> devices(User user) {
        return deviceRepository.findAll().stream().filter(device -> device.getUser().getId().equals(user.getId())).toList();
    }

    @Test
    @DisplayName("Signing in sets a cookie only scripts of the server can read, kept only as a hash")
    void signInCookie() throws Exception {
        assertFalse(view(token, null).json().get("signedIn").asBoolean());
        Reply reply = trySignIn(token, site.worker.getEmail(), PASSWORD, null);
        assertEquals(200, reply.status);
        assertTrue(reply.json().get("signedIn").asBoolean());
        String cookie = reply.setCookie();
        for (String part : new String[]{"Path=/scan-api;", "HttpOnly", "Secure", "SameSite=Lax", "Max-Age=7776000"}) {
            assertTrue(cookie.contains(part), cookie);
        }
        assertFalse(cookie.contains("Domain"), cookie);
        assertEquals(43, reply.credential().length()); // 256 bits
        ScanDevice device = devices(site.worker).get(0);
        assertEquals(ScanTokens.sha256(reply.credential()), device.getTokenHash());
        assertNotEquals(reply.credential(), device.getTokenHash());
        assertEquals("iPhone (Safari)", device.getLabel());
        assertEquals(22, token.length()); // 128 bits
    }

    @Test
    @DisplayName("E-mail case and spaces typed on a phone do not matter")
    void emailAsTyped() throws Exception {
        assertEquals(200, trySignIn(token, " " + site.worker.getEmail().toUpperCase() + " ", PASSWORD, null).status);
    }

    @Test
    @DisplayName("Every failed sign-in looks the same")
    void constantFailure() throws Exception {
        User inactive = site.user("inactive", RoleName.ROLE_TRABAJADOR);
        inactive.setAccountActive(false);
        userRepository.save(inactive);
        Reply wrong = trySignIn(token, site.worker.getEmail(), "wrong", null);
        refused(wrong, 401, "BAD_LOGIN");
        for (Reply reply : List.of(
                trySignIn(token, "nobody@example.test", PASSWORD, null),
                trySignIn(token, inactive.getEmail(), PASSWORD, null),
                trySignIn(token, site.admin.getEmail(), PASSWORD, null),
                trySignIn(token, "", "", null),
                trySignIn(token, "x".repeat(300), "y".repeat(300), null),
                send(post(token + "/sign-in", null, Map.of())))) {
            assertEquals(401, reply.status);
            assertEquals(wrong.body(), reply.body());
            assertNull(reply.setCookie());
        }
        assertEquals(List.of(), devices(inactive));
        assertEquals(List.of(), devices(site.admin));
    }

    @Test
    @DisplayName("Ten failures per e-mail in 15 minutes, for e-mails that exist and for those that do not")
    void throttle() throws Exception {
        for (String email : new String[]{site.worker.getEmail(), "ghost" + site.number + "@example.test"}) {
            for (int i = 0; i < 10; i++) {
                refused(trySignIn(token, email, "wrong", null), 401, "BAD_LOGIN");
            }
            refused(trySignIn(token, email.toUpperCase(), "wrong", null), 429, "TOO_MANY_ATTEMPTS");
            refused(trySignIn(token, email, PASSWORD, null), 429, "TOO_MANY_ATTEMPTS");
        }
        // Another worker is not affected
        assertEquals(200, trySignIn(other.northToken, other.worker.getEmail(), PASSWORD, null).status);
        minutes(15);
        assertEquals(200, trySignIn(token, site.worker.getEmail(), PASSWORD, null).status);
    }

    @Test
    @DisplayName("Signing in well forgets the earlier failures")
    void throttleReset() throws Exception {
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 9; i++) {
                refused(trySignIn(token, site.worker.getEmail(), "wrong", null), 401, "BAD_LOGIN");
            }
            assertEquals(200, trySignIn(token, site.worker.getEmail(), PASSWORD, null).status);
        }
    }

    @Test
    @DisplayName("A worker of another company cannot use the sign")
    void otherCompany() throws Exception {
        refused(trySignIn(token, other.worker.getEmail(), PASSWORD, null), 403, "WRONG_COMPANY");
        String otherPhone = signIn(other.northToken, other.worker);
        Reply page = view(token, otherPhone);
        assertFalse(page.json().get("signedIn").asBoolean());
        assertNull(page.text("workerName"));
        refused(scan(token, otherPhone), 401, "NOT_LINKED");
        refused(punch(token, otherPhone, "CLOCK_IN"), 401, "NOT_LINKED");
        refused(fix(token, otherPhone, 1L, "FORGOT_CLOCK_IN"), 401, "NOT_LINKED");
        refused(location(token, otherPhone, 1L, "denied", true), 401, "NOT_LINKED");
        assertEquals(List.of(), site.logs(other.worker));
        recorded(scan(other.northToken, otherPhone), "INGRESO");
    }

    @Test
    @DisplayName("A phone that is not linked, or a made-up cookie, records nothing")
    void notLinked() throws Exception {
        for (String credential : new String[]{null, "", "short", "A".repeat(43), "'; drop table users; --"}) {
            refused(scan(token, credential), 401, "NOT_LINKED");
        }
        // A worker's normal session is not a linked phone
        Reply reply = send(post(token + "/scan", null, Map.of("scanId", newId()))
                .header("Authorization", "Bearer " + jwtService.generateToken(site.worker)));
        refused(reply, 401, "NOT_LINKED");
        assertEquals(List.of(), site.logs());
    }

    @Test
    @DisplayName("The phone's cookie opens nothing but scanning")
    void cookieOnlyScans() throws Exception {
        String phone = signIn(token, site.worker);
        for (String path : new String[]{"/api/worker/timelogs/today", "/api/profile", "/api/admin/workers"}) {
            assertEquals(403, send(MockMvcRequestBuilders.get(path).cookie(new Cookie("jx_scan", phone))).status, path);
        }
    }

    @Test
    @DisplayName("Unknown, malformed and replaced signs answer SIGN_NOT_FOUND")
    void unknownSigns() throws Exception {
        String phone = signIn(token, site.worker);
        for (String bad : new String[]{"nope", "A".repeat(22), "done"}) {
            refused(view(bad, phone), 404, "SIGN_NOT_FOUND");
            refused(scan(bad, phone), 404, "SIGN_NOT_FOUND");
            refused(trySignIn(bad, site.worker.getEmail(), PASSWORD, null), 404, "SIGN_NOT_FOUND");
        }
        Reply replaced = asUser(site.admin, HttpMethod.POST, "/api/admin/work-locations/" + site.north.getId() + "/sign/replace", null);
        assertEquals(200, replaced.status);
        String newToken = tokenIn(replaced);
        assertNotEquals(token, newToken);
        refused(view(token, phone), 404, "SIGN_NOT_FOUND");
        refused(scan(token, phone), 404, "SIGN_NOT_FOUND");
        recorded(scan(newToken, phone), "INGRESO"); // the phone stays linked
    }

    @Test
    @DisplayName("Deleting a workplace kills its sign")
    void deletedWorkplace() throws Exception {
        String phone = signIn(token, site.worker);
        assertEquals(204, asUser(site.admin, HttpMethod.DELETE, "/api/admin/work-locations/" + site.south.getId(), null).status);
        refused(view(site.southToken, phone), 404, "SIGN_NOT_FOUND");
        refused(scan(site.southToken, phone), 404, "SIGN_NOT_FOUND");
        assertTrue(signRepository.findByWorkLocationIdAndRevokedAtIsNullOrderByIdAsc(site.south.getId()).isEmpty());
    }

    @Test
    @DisplayName("Every POST needs the scan header, and other sites are still refused")
    void header() throws Exception {
        String phone = signIn(token, site.worker);
        for (String path : new String[]{token + "/sign-in", token + "/link", token + "/scan", token + "/punch", token + "/fix", token + "/location", "sign-out"}) {
            for (String value : new String[]{null, "0"}) {
                var request = MockMvcRequestBuilders.post("/api/scan/" + path).cookie(new Cookie("jx_scan", phone))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("scanId", newId())));
                if (value != null) {
                    request.header("X-Jornixs-Scan", value);
                }
                Reply reply = send(request);
                assertEquals(403, reply.status, path);
                assertEquals("no-store", reply.response.getHeader("Cache-Control"), path);
            }
        }
        assertEquals(List.of(), site.logs());
        assertTrue(view(token, phone).json().get("signedIn").asBoolean());

        assertEquals(403, send(post(token + "/scan", phone, Map.of("scanId", newId())).header("Origin", "https://evil.example")).status);
        // CORS was not widened: no browser may send the header from another origin
        Reply preflight = send(MockMvcRequestBuilders.options("/api/scan/" + token + "/scan").header("Origin", "http://localhost:4200")
                .header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "x-jornixs-scan"));
        assertEquals(403, preflight.status);
        assertEquals(List.of(), site.logs());
        // The website's own requests arrive through its proxy with its origin
        recorded(send(post(token + "/scan", phone, Map.of("scanId", newId(), "position", position(25.0, 5))).header("Origin", "https://www.jornixs.com")), "INGRESO");
    }

    @Test
    @DisplayName("Anything else under the scan path is a 404")
    void otherPaths() throws Exception {
        refused(send(post(token + "/nothing", null, Map.of())), 404, "NOT_FOUND");
        refused(send(MockMvcRequestBuilders.get("/api/scan/" + token + "/scan")), 404, "NOT_FOUND");
        assertEquals(403, send(MockMvcRequestBuilders.delete("/api/scan/" + token)).status);
        refused(send(post(token + "/scan", null, Map.of()).contentType(MediaType.TEXT_PLAIN)), 400, "INVALID_REQUEST");
    }

    @Test
    @DisplayName("A worker session links the phone; an administrator's, a bad one or another company's does not")
    void link() throws Exception {
        Reply linked = send(post(token + "/link", null, Map.of()).header("Authorization", "Bearer " + jwtService.generateToken(site.worker)));
        assertEquals(200, linked.status);
        assertTrue(linked.json().get("signedIn").asBoolean());
        recorded(scan(token, linked.credential()), "INGRESO");

        refused(send(post(token + "/link", null, Map.of())), 401, "NOT_LINKED");
        refused(send(post(token + "/link", null, Map.of()).header("Authorization", "Bearer nonsense")), 401, "NOT_LINKED");
        refused(send(post(token + "/link", null, Map.of()).header("Authorization", "Bearer " + jwtService.generateToken(site.admin))), 401, "NOT_LINKED");
        refused(send(post(token + "/link", null, Map.of()).header("Authorization", "Bearer " + jwtService.generateToken(other.worker))), 403, "WRONG_COMPANY");
        refused(send(post("nope/link", null, Map.of()).header("Authorization", "Bearer " + jwtService.generateToken(site.worker))), 404, "SIGN_NOT_FOUND");
    }

    private Reply link(String jwt, String oldCredential) throws Exception {
        return send(post(token + "/link", oldCredential, Map.of()).header("Authorization", "Bearer " + jwt));
    }

    @Test
    @DisplayName("After all phones are signed out a session from before cannot link one again; a later one can")
    void linkAfterSigningOutPhones() throws Exception {
        String session = jwtService.generateToken(site.worker);
        Reply linked = link(session, null);
        assertEquals(200, linked.status);
        assertEquals(204, asUser(site.admin, HttpMethod.DELETE, "/api/admin/workers/" + site.worker.getId() + "/phones", null).status);
        refused(scan(token, linked.credential()), 401, "NOT_LINKED");
        refused(link(session, linked.credential()), 401, "NOT_LINKED");
        assertEquals(0, site.logs().size());

        assertEquals(200, trySignIn(token, site.worker.getEmail(), PASSWORD, null).status);
        Thread.sleep(1100); // the issue time of a session has whole seconds
        assertEquals(200, link(jwtService.generateToken(site.worker), null).status);
    }

    @Test
    @DisplayName("A phone last used by someone else is not linked to the session left in it")
    void linkOnPhoneOfAnother() throws Exception {
        User friend = site.user("friend", RoleName.ROLE_TRABAJADOR);
        String phone = signIn(token, friend);
        asUser(site.admin, HttpMethod.DELETE, "/api/admin/workers/" + friend.getId() + "/phones", null);
        refused(link(jwtService.generateToken(site.worker), phone), 401, "NOT_LINKED");
        assertEquals(200, trySignIn(token, site.worker.getEmail(), PASSWORD, phone).status);
    }

    @Test
    @DisplayName("A deactivated worker's phone stops working, and an unpaid subscription does not matter")
    void inactiveWorker() throws Exception {
        String phone = signIn(token, site.worker);
        Company company = companyRepository.findById(site.company.getId()).orElseThrow();
        company.setSubscriptionStatus(SubscriptionStatus.CANCELED);
        companyRepository.save(company);
        recorded(scan(token, phone), "INGRESO");
        assertEquals(204, asUser(site.admin, HttpMethod.DELETE, "/api/admin/workers/" + site.worker.getId(), null).status);
        minutes(60);
        assertFalse(view(token, phone).json().get("signedIn").asBoolean());
        refused(punch(token, phone, "CLOCK_OUT"), 401, "NOT_LINKED");
        assertEquals(1, site.logs().size());
    }

    @Test
    @DisplayName("Resetting the password signs out every phone")
    void passwordReset() throws Exception {
        String first = signIn(token, site.worker);
        String second = signIn(token, site.worker);
        String session = jwtService.generateToken(site.worker);
        User worker = userRepository.findById(site.worker.getId()).orElseThrow();
        worker.setPasswordResetToken("reset-" + site.number);
        worker.setPasswordResetTokenExpiry(LocalDateTime.now().plusHours(1));
        userRepository.save(worker);
        Reply reset = asUser(null, HttpMethod.POST, "/api/auth/reset-password", Map.of("token", "reset-" + site.number, "newPassword", "Another-Horse-2"));
        assertEquals(200, reset.status, reset.body());
        refused(scan(token, first), 401, "NOT_LINKED");
        refused(scan(token, second), 401, "NOT_LINKED");
        refused(link(session, second), 401, "NOT_LINKED");
        refused(trySignIn(token, worker.getEmail(), PASSWORD, null), 401, "BAD_LOGIN");
        assertEquals(200, trySignIn(token, worker.getEmail(), "Another-Horse-2", null).status);
    }

    @Test
    @DisplayName("A phone is remembered 90 days from its last scan")
    void slidingLifetime() throws Exception {
        String phone = signIn(token, site.worker);
        pass(Duration.ofDays(89));
        Reply used = scan(token, phone);
        assertEquals(200, used.status);
        assertTrue(used.setCookie().startsWith("jx_scan=" + phone + ";") && used.setCookie().contains("Max-Age=7776000"), used.setCookie());
        pass(Duration.ofDays(89));
        assertEquals(200, scan(token, phone).status);
        pass(Duration.ofDays(90));
        refused(scan(token, phone), 401, "NOT_LINKED");
        assertFalse(view(token, phone).json().get("signedIn").asBoolean());
    }

    @Test
    @DisplayName("Signing out revokes this phone only and clears the cookie")
    void signOut() throws Exception {
        String phone = signIn(token, site.worker);
        String another = signIn(token, site.worker);
        Reply out = send(post("sign-out", phone, Map.of()));
        assertEquals(204, out.status);
        assertTrue(out.setCookie().startsWith("jx_scan=;") && out.setCookie().contains("Max-Age=0") && out.setCookie().contains("Path=/scan-api"), out.setCookie());
        refused(scan(token, phone), 401, "NOT_LINKED");
        recorded(scan(token, another), "INGRESO");
        assertEquals(204, send(MockMvcRequestBuilders.post("/api/scan/sign-out").header("X-Jornixs-Scan", "1")).status);
    }

    @Test
    @DisplayName("A second worker signing in on the same phone is flagged, and the first one is signed out of it")
    void sharedPhone() throws Exception {
        String phone = signIn(token, site.worker);
        User friend = site.user("friend", RoleName.ROLE_TRABAJADOR);
        Reply reply = trySignIn(token, friend.getEmail(), PASSWORD, phone);
        assertEquals(200, reply.status);
        TimeAlert alert = site.alerts(TimeAlert.SHARED_PHONE).get(0);
        assertEquals(friend.getId(), alert.getUser().getId());
        assertEquals("North " + site.number, alert.getWorkLocationName());
        assertTrue(alert.getDetail().contains(site.worker.getFullName()));
        assertNull(alert.getTimeLogId());
        refused(scan(token, phone), 401, "NOT_LINKED");

        // Back and forth on the same day: one open line per worker
        Reply back = trySignIn(token, site.worker.getEmail(), PASSWORD, reply.credential());
        trySignIn(token, friend.getEmail(), PASSWORD, back.credential());
        assertEquals(2, site.alerts(TimeAlert.SHARED_PHONE).size());

        Reply list = asUser(site.admin, HttpMethod.GET, "/api/admin/time-alerts", null);
        assertEquals("SHARED_PHONE", list.json().get(0).get("type").asText());
    }

    @Test
    @DisplayName("The same worker signing in again, or a worker of another company, is not a shared phone")
    void notSharedPhone() throws Exception {
        String phone = signIn(token, site.worker);
        Reply again = trySignIn(token, site.worker.getEmail(), PASSWORD, phone);
        trySignIn(other.northToken, other.worker.getEmail(), PASSWORD, again.credential());
        assertEquals(List.of(), site.alertTypes());
        assertEquals(List.of(), other.alertTypes());
    }

    @Test
    @DisplayName("Tokens and passwords are never written to the log")
    void nothingSecretInTheLog(CapturedOutput output) throws Exception {
        String phone = signIn(token, site.worker);
        scan(token, phone);
        scan(token, "A".repeat(43));
        trySignIn(token, site.worker.getEmail(), "not-the-password", null);
        send(post(token + "/nothing", phone, Map.of()));
        send(post(token + "/scan", phone, Map.of()).content("{oops"));
        punch(token, phone, "SOMETHING");
        asUser(site.admin, HttpMethod.POST, "/api/admin/work-locations/" + site.north.getId() + "/sign/replace", null);
        scan(token, phone);
        assertNotNull(output.getAll());
        for (String secret : new String[]{token, phone, ScanTokens.sha256(phone), "not-the-password", PASSWORD}) {
            assertFalse(output.getAll().contains(secret));
        }
    }
}
