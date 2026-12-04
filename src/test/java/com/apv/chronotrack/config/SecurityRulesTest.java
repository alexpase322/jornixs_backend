package com.apv.chronotrack.config;

import com.apv.chronotrack.models.Role;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.platform.ViewAsService;
import com.apv.chronotrack.service.CompanyAccess;
import com.apv.chronotrack.utils.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.TestingAuthenticationProvider;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The real security rules and JWT filter in front of a stand-in controller. */
@SpringJUnitWebConfig(SecurityRulesTest.Config.class)
@TestPropertySource(properties = {
        "security.jwt.secret=dGVzdC1vbmx5LXNpZ25pbmcta2V5LWZvci1qb3JuaXhzLTAxMjM0NTY3ODkwMTIzNDU2Nzg5",
        "security.jwt.ttlMillis=60000"
})
class SecurityRulesTest {

    private static final User ADMIN = user("admin@example.com", RoleName.ROLE_ADMINISTRADOR, true);
    private static final User WORKER = user("worker@example.com", RoleName.ROLE_TRABAJADOR, true);
    private static final User FORMER = user("former@example.com", RoleName.ROLE_ADMINISTRADOR, false);

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class})
    static class Config {
        @Bean
        UserDetailsService users() {
            Map<String, User> users = Map.of(ADMIN.getEmail(), ADMIN, WORKER.getEmail(), WORKER, FORMER.getEmail(), FORMER);
            return email -> {
                if (!users.containsKey(email)) {
                    throw new UsernameNotFoundException("no user");
                }
                return users.get(email);
            };
        }

        @Bean
        AuthenticationProvider authenticationProvider() {
            return new TestingAuthenticationProvider();
        }

        @Bean
        CompanyAccess companyAccess() {
            return mock(CompanyAccess.class);
        }

        @Bean
        ViewAsService viewAsService() {
            return mock(ViewAsService.class);
        }

        @Bean
        StandIn standIn() {
            return new StandIn();
        }
    }

    @RestController
    static class StandIn {
        @RequestMapping("/api/**")
        String ok() {
            return "ok";
        }
    }

    @Autowired private WebApplicationContext context;
    @Autowired private JwtService jwtService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private int postStatus(String path, String bearer) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post(path);
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    @Test
    @DisplayName("Inviting workers and managing the subscription are for administrators only")
    void administratorOnly() throws Exception {
        for (String path : new String[]{"/api/auth/invite", "/api/payments/cancel-subscription", "/api/payments/create-portal-session"}) {
            assertEquals(403, postStatus(path, null), path);
            assertEquals(403, postStatus(path, jwtService.generateToken(WORKER)), path);
            assertEquals(200, postStatus(path, jwtService.generateToken(ADMIN)), path);
        }
        // The browser's preflight still goes through
        mvc.perform(options("/api/auth/invite").header("Origin", "http://localhost:4200")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,content-type")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Login, registration, checkout and webhooks stay public")
    void publicPaths() throws Exception {
        for (String path : new String[]{"/api/auth/login", "/api/auth/complete-registration", "/api/auth/register-company",
                "/api/auth/forgot-password", "/api/auth/reset-password", "/api/payments/create-checkout-session", "/api/webhooks/stripe"}) {
            assertEquals(200, postStatus(path, null), path);
        }
        mvc.perform(get("/api/payments/session/abc")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("This chain never opens the platform panel, whoever asks")
    void platformIsNotHere() throws Exception {
        for (String path : new String[]{"/api/platform", "/api/platform/auth/login", "/api/platform/companies"}) {
            assertEquals(403, postStatus(path, null), path);
            assertEquals(403, postStatus(path, jwtService.generateToken(ADMIN)), path);
            assertEquals(403, postStatus(path, jwtService.generateToken(WORKER)), path);
        }
    }

    @Test
    @DisplayName("A bad token, or one of an unknown or deactivated user, counts as not signed in instead of breaking the request")
    void badTokens() throws Exception {
        String unknown = jwtService.generateToken(user("gone@example.com", RoleName.ROLE_ADMINISTRADOR, true));
        String tampered = jwtService.generateToken(ADMIN) + "x";
        for (String token : new String[]{"", "nonsense", "a.b.c", tampered, unknown, jwtService.generateToken(FORMER)}) {
            assertEquals(200, postStatus("/api/auth/login", token), token);
            assertEquals(403, postStatus("/api/admin/workers", token), token);
        }
        assertEquals(200, postStatus("/api/admin/workers", jwtService.generateToken(ADMIN)));
        assertEquals(200, postStatus("/api/worker/timelogs/clock-out", jwtService.generateToken(WORKER)));
    }

    private static User user(String email, RoleName roleName, boolean active) {
        Role role = new Role();
        role.setRoleName(roleName);
        User user = new User();
        user.setEmail(email);
        user.setRole(role);
        user.setAccountActive(active);
        return user;
    }
}
