package com.apv.chronotrack.platform;

import com.apv.chronotrack.config.JwtAuthenticationFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The two doors: a company token opens nothing of the platform, and a platform session nothing of a company. */
class PlatformSecurityApiTest extends PlatformApiSupport {

    private static final Set<String> PUBLIC = Set.of(PlatformSecurityConfig.PUBLIC);

    @Autowired FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration;

    /** Every platform path that needs a session, with every method. */
    private List<Endpoint> platformEndpoints() {
        List<Endpoint> all = endpoints("/api/platform/").stream().filter(endpoint -> !PUBLIC.contains(endpoint.path())).toList();
        assertTrue(all.size() >= 6, all.toString());
        return all;
    }

    @Test
    @DisplayName("Without a session of the platform, every path of it is refused: no token, a company's or a made-up one")
    void closed() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        String view = post(session, "/api/platform/companies/" + site.companyId + "/view-as", Map.of("reason", REASON)).text("token");
        for (Endpoint endpoint : platformEndpoints()) {
            for (String token : new String[]{null, jwt(site.admin), jwt(site.worker), view, "x", "A".repeat(43), session + "x", session.toLowerCase()}) {
                Reply reply = call(token, endpoint.method(), endpoint.path(), Map.of());
                assertEquals(401, reply.status, endpoint + " with " + token);
                assertEquals("PLATFORM_SIGN_IN", reply.code(), endpoint.toString());
            }
        }
        // Nothing was done on the way
        assertEquals(200, get(session, "/api/platform/auth/me").status);
    }

    @Test
    @DisplayName("Paths nobody wrote, and the public ones with another method, are closed too")
    void closedByDefault() throws Exception {
        for (String path : List.of("/api/platform", "/api/platform/", "/api/platform/x", "/api/platform/auth", "/api/platform/auth/login/x",
                "/api/platform/auth/totp")) {
            assertTrue(Set.of(401, 403).contains(get(null, path).status), path);
            assertEquals(401, post(null, path, Map.of()).status, path);
        }
        for (String path : PUBLIC) {
            for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.HEAD)) {
                assertEquals(401, call(null, method, path, null).status, method + " " + path);
            }
        }
        // Spelled in other ways
        for (String path : List.of("/api/platform//auth/me", "/api/platform/./auth/me", "/api/platform/auth/me;x=1", "/API/platform/auth/me",
                "/api/x/../platform/auth/me", "/api/platform%2Fauth/me")) {
            assertFalse(send(MockMvcRequestBuilders.get(java.net.URI.create("http://localhost" + path))).status < 400, path);
        }
    }

    @Test
    @DisplayName("A platform session is refused by every path of the companies")
    void notForCompanies() throws Exception {
        String session = newOwner().signIn();
        List<Endpoint> all = new java.util.ArrayList<>();
        for (String prefix : List.of("/api/admin/", "/api/worker/", "/api/profile", "/api/reports", "/api/timesheets")) {
            List<Endpoint> found = endpoints(prefix);
            assertFalse(found.isEmpty(), prefix);
            all.addAll(found);
        }
        for (Endpoint endpoint : all) {
            assertEquals(403, call(session, endpoint.method(), endpoint.path(), Map.of()).status, endpoint.toString());
        }
        assertEquals(403, post(session, "/api/auth/invite", Map.of()).status);
        assertEquals(403, post(session, "/api/payments/cancel-subscription", Map.of()).status);
        assertEquals(403, post(session, "/api/payments/create-portal-session", Map.of()).status);
    }

    @Test
    @DisplayName("Only one 'Bearer' session is read: not a cookie, not a parameter")
    void onlyTheHeader() throws Exception {
        String session = newOwner().signIn();
        assertEquals(401, get(null, "/api/platform/auth/me?token=" + session + "&access_token=" + session).status);
        assertEquals(401, send(MockMvcRequestBuilders.get("/api/platform/auth/me").cookie(new jakarta.servlet.http.Cookie("token", session))).status);
        assertEquals(401, send(MockMvcRequestBuilders.get("/api/platform/auth/me").header("Authorization", session)).status);
        assertEquals(200, send(MockMvcRequestBuilders.get("/api/platform/auth/me").header("Authorization", "Bearer " + session)).status);
        assertNull(send(MockMvcRequestBuilders.get("/api/platform/auth/me").header("Authorization", "Bearer " + session)).response.getHeader("Set-Cookie"));
    }

    @Test
    @DisplayName("The same web sites as the rest of the application, and no others")
    void cors() throws Exception {
        Reply allowed = send(MockMvcRequestBuilders.options("/api/platform/auth/login")
                .header("Origin", "https://www.jornixs.com").header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "Authorization, Content-Type"));
        assertEquals(200, allowed.status);
        assertEquals("https://www.jornixs.com", allowed.response.getHeader("Access-Control-Allow-Origin"));
        Reply other = send(MockMvcRequestBuilders.options("/api/platform/auth/login")
                .header("Origin", "https://evil.test").header("Access-Control-Request-Method", "POST"));
        assertEquals(403, other.status);
    }

    @Test
    @DisplayName("The JWT filter runs in its own chain only")
    void jwtFilter() {
        assertFalse(jwtFilterRegistration.isEnabled());
    }
}
