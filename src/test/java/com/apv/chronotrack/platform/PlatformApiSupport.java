package com.apv.chronotrack.platform;

import com.apv.chronotrack.ChronoTrackApplication;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.PlatformAdmin;
import com.apv.chronotrack.models.PlatformAudit;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.PlatformAdminRepository;
import com.apv.chronotrack.repository.PlatformAuditRepository;
import com.apv.chronotrack.repository.PlatformSessionRepository;
import com.apv.chronotrack.repository.RegistrationInvitationRepository;
import com.apv.chronotrack.repository.RoleRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.service.AuditService;
import com.apv.chronotrack.service.EmailService;
import com.apv.chronotrack.service.StripeGateway;
import com.apv.chronotrack.service.WorkWeekService;
import com.apv.chronotrack.utils.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The whole application over HTTP (both security chains, controllers, services) on an in-memory
 * database, with a clock the tests move. Each test makes its own owners ({@link #newOwner}) and
 * companies ({@link Site}); nothing is cleaned up, so ask about your own rows only.
 */
@SpringBootTest(classes = ChronoTrackApplication.class, properties = {
        "DB_URL=jdbc:h2:mem:platform;DB_CLOSE_DELAY=-1",
        "DB_USERNAME=sa",
        "DB_PASSWORD=",
        "SCHEMA=PUBLIC",
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=OFF",
        "security.jwt.secret=dGVzdC1vbmx5LXNpZ25pbmcta2V5LWZvci1qb3JuaXhzLTAxMjM0NTY3ODkwMTIzNDU2Nzg5",
        "security.jwt.ttlMillis=600000",
        "SPRING_MAIL_USERNAME=test",
        "SPRING_MAIL_PASSWORD=test",
        "frontend.base.url=https://www.example.test",
        "stripe.api.secret-key=sk_test_not_used",
        "stripe.webhook.secret=whsec_not_used",
        "cloudinary.cloud-name=test",
        "cloudinary.api-key=0",
        "cloudinary.api-secret=test",
        "platform.admin.emails= First.Owner@Example.test ,, not-an-email,second.owner@example.test"
})
@AutoConfigureMockMvc
@Import(PlatformApiSupport.Beans.class)
abstract class PlatformApiSupport {

    static final String PASSWORD = "Correct-Horse-1";
    static final String REASON = "Asked by the customer";
    private static final AtomicInteger NEXT = new AtomicInteger();

    static class TestClock extends Clock {
        volatile Instant now = Instant.parse("2026-11-09T13:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    @MockitoBean EmailService emailService;
    @MockitoBean AuditService auditService;
    @MockitoBean StripeGateway stripeGateway;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TestClock clock;
    @Autowired JwtService jwtService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired PlatformAdmins platformAdmins;
    @Autowired PlatformSecrets platformSecrets;
    @Autowired PlatformAdminRepository platformAdminRepository;
    @Autowired PlatformSessionRepository platformSessionRepository;
    @Autowired PlatformAuditRepository platformAuditRepository;
    @Autowired CompanyRepository companyRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired UserRepository userRepository;
    @Autowired RegistrationInvitationRepository invitationRepository;
    @Autowired WorkLocationRepository workLocationRepository;
    @Autowired UserWorkAssignmentRepository assignmentRepository;
    @Autowired TimeLogRepository timeLogRepository;
    @Autowired WorkWeekService workWeekService;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping handlerMapping;

    // --- Platform owners ---

    /** A platform owner with a password and an authenticator app. */
    class Owner {
        final String email;
        final byte[] secret;

        Owner(String email, byte[] secret) {
            this.email = email;
            this.secret = secret;
        }

        PlatformAdmin row() {
            return platformAdminRepository.findByEmail(email).orElseThrow();
        }

        String code() {
            return Totp.code(secret, Totp.stepAt(clock.now));
        }

        Reply login(String password) throws Exception {
            return call(null, HttpMethod.POST, "/api/platform/auth/login", Map.of("email", email, "password", password));
        }

        String challenge() throws Exception {
            Reply reply = login(PASSWORD);
            assertEquals(200, reply.status, reply.body());
            return reply.text("challenge");
        }

        Reply verify(String challenge, String code) throws Exception {
            return call(null, HttpMethod.POST, "/api/platform/auth/totp/verify", Map.of("challenge", challenge, "code", code));
        }

        /** Both steps. Returns the session token; a little time passes, so it can be done again. */
        String signIn() throws Exception {
            pass(Duration.ofSeconds(Totp.STEP_SECONDS));
            Reply reply = verify(challenge(), code());
            assertEquals(200, reply.status, reply.body());
            return reply.text("token");
        }

        /** Newest first. */
        List<PlatformAudit> audit() {
            return platformAuditRepository.findAll().stream()
                    .filter(entry -> entry.getAdminEmail().equals(email))
                    .sorted(Comparator.comparing(PlatformAudit::getId).reversed())
                    .toList();
        }

        List<String> auditActions() {
            return audit().stream().map(PlatformAudit::getAction).toList();
        }
    }

    Owner newOwner() {
        Owner owner = new Owner("owner" + NEXT.incrementAndGet() + "@example.test", Totp.newSecret());
        platformAdmins.emails.add(owner.email);
        platformAdmins.create(owner.email);
        PlatformAdmin row = owner.row();
        row.setPasswordHash(passwordEncoder.encode(PASSWORD));
        row.setTotpSecretEnc(platformSecrets.encrypt(owner.secret));
        row.setTotpConfirmedAt(utcNow());
        platformAdminRepository.save(row);
        return owner;
    }

    /** An owner who never signed in: in the settings, with no password yet. */
    Owner newOwnerWithoutPassword() {
        Owner owner = new Owner("owner" + NEXT.incrementAndGet() + "@example.test", new byte[0]);
        platformAdmins.emails.add(owner.email);
        platformAdmins.create(owner.email);
        return owner;
    }

    // --- Companies ---

    /** A paying company with an administrator, a worker and their workplace. */
    class Site {
        final int number = NEXT.incrementAndGet();
        final Long companyId;
        final User admin;
        final User worker;
        final WorkLocation workplace;

        Site() {
            Company created = new Company();
            created.setCompanyName("Company " + number);
            created.setEin("98-" + (1_000_000 + number));
            created.setTimeZone("America/New_York");
            created.setTimeZoneSince(LocalDateTime.parse("2026-01-01T00:00"));
            created.setSubscriptionPlan("Growth");
            created.setSubscriptionStatus(SubscriptionStatus.ACTIVE);
            created.setStripeCustomerId("cus_test_" + number + "_C123");
            created.setStripeSubscriptionId("sub_test_" + number + "_S123");
            companyId = companyRepository.save(created).getId();
            admin = user("admin", RoleName.ROLE_ADMINISTRADOR);
            worker = user("worker", RoleName.ROLE_TRABAJADOR);
            WorkLocation location = new WorkLocation();
            location.setCompany(created);
            location.setName("North " + number);
            location.setLatitude(25.0);
            location.setLongitude(-80.0);
            location.setGeofenceRadiusMeters(150.0);
            workplace = workLocationRepository.save(location);
            UserWorkLocationAssignment assignment = new UserWorkLocationAssignment();
            assignment.setUser(worker);
            assignment.setWorkLocation(workplace);
            assignment.setCurrent(true);
            assignmentRepository.save(assignment);
        }

        Company company() {
            return companyRepository.findById(companyId).orElseThrow();
        }

        void change(java.util.function.Consumer<Company> change) {
            Company company = company();
            change.accept(company);
            companyRepository.save(company);
        }

        User user(String name, RoleName role) {
            User user = new User();
            user.setEmail(name + number + "@company.test");
            user.setFullName(name + " " + number);
            user.setPasswordHash(passwordEncoder.encode(PASSWORD));
            user.setHourlyRate(new BigDecimal("20.00"));
            user.setRole(roleRepository.findByRoleName(role).orElseThrow());
            user.setWorkerType(WorkerType.CONTRACTOR_1099);
            user.setCompany(company());
            return userRepository.save(user);
        }

        /** Invited and not registered. */
        User invited(String name) {
            User user = user(name, RoleName.ROLE_TRABAJADOR);
            user.setFullName(null);
            user.setAccountActive(false);
            user.setPasswordHash("TEMPORAL_PASSWORD_PLACEHOLDER");
            user.setRegistrationToken("token-" + user.getEmail());
            user.setTokenExpiryDate(LocalDateTime.now().plusDays(1));
            return userRepository.save(user);
        }

        /** In the week it belongs to on the company's calendar. */
        TimeLog punch(User user, EventType type, LocalDateTime at, String source) {
            TimeLog log = new TimeLog();
            log.setUser(user);
            log.setWorkWeek(workWeekService.findOrCreateWeek(company(), CompanyTime.dayOf(company()).apply(at)));
            log.setEventType(type);
            log.setTimestamp(at);
            log.setSource(source);
            log.setWorkLocationName(workplace.getName());
            return timeLogRepository.save(log);
        }
    }

    User fresh(User user) {
        return userRepository.findById(user.getId()).orElseThrow();
    }

    /** How many statements this sends to the database. */
    long statements(Call call) throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        long before = statistics.getPrepareStatementCount();
        call.run();
        return statistics.getPrepareStatementCount() - before;
    }

    interface Call {
        void run() throws Exception;
    }

    // --- HTTP ---

    class Reply {
        final int status;
        final MockHttpServletResponse response;

        Reply(MockHttpServletResponse response) {
            this.status = response.getStatus();
            this.response = response;
        }

        String body() throws Exception {
            return response.getContentAsString(StandardCharsets.UTF_8);
        }

        JsonNode json() throws Exception {
            return objectMapper.readTree(body());
        }

        String text(String field) throws Exception {
            JsonNode value = json().get(field);
            return value == null || value.isNull() ? null : value.asText();
        }

        String code() throws Exception {
            return body().startsWith("{") ? text("code") : null;
        }
    }

    Reply send(MockHttpServletRequestBuilder request) throws Exception {
        return new Reply(mvc.perform(request).andReturn().getResponse());
    }

    /** @param token a platform session, a JWT of a company user or a view of a company; may be null */
    Reply call(String token, HttpMethod method, String path, Object body) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return send(request);
    }

    Reply get(String token, String path) throws Exception {
        return call(token, HttpMethod.GET, path, null);
    }

    Reply post(String token, String path, Object body) throws Exception {
        return call(token, HttpMethod.POST, path, body);
    }

    String jwt(User user) {
        return jwtService.generateToken(user);
    }

    static void refused(Reply reply, int status, String code) throws Exception {
        assertEquals(status, reply.status, reply.body());
        assertEquals(code, reply.code(), reply.body());
    }

    /** One of the application's endpoints, with numbers in place of the path variables. */
    record Endpoint(HttpMethod method, String path, String pattern) {
    }

    /** Every endpoint whose path starts like this, so that new ones are covered without being listed. */
    List<Endpoint> endpoints(String prefix) {
        return handlerMapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream()
                        .filter(pattern -> pattern.startsWith(prefix) && !pattern.contains("**"))
                        .flatMap(pattern -> methods(info).stream().map(method -> new Endpoint(HttpMethod.valueOf(method.name()),
                                pattern.replaceAll("\\{[^}]*}", "1"), pattern))))
                .sorted(Comparator.comparing(Endpoint::toString))
                .toList();
    }

    private static Set<RequestMethod> methods(RequestMappingInfo info) {
        Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
        return methods.isEmpty() ? Set.of(RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE) : methods;
    }

    // --- Time ---

    /** The clock never goes back: limits and sessions of earlier tests are over. */
    @BeforeEach
    void later() {
        pass(Duration.ofHours(12));
    }

    void pass(Duration duration) {
        clock.now = clock.now.plus(duration);
    }

    LocalDateTime utcNow() {
        return PlatformTime.now(clock);
    }
}
