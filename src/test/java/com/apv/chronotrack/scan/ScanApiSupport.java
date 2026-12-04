package com.apv.chronotrack.scan;

import com.apv.chronotrack.ChronoTrackApplication;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeAlert;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.RoleRepository;
import com.apv.chronotrack.repository.ScanDeviceRepository;
import com.apv.chronotrack.repository.ScanEventRepository;
import com.apv.chronotrack.repository.ScanSignRepository;
import com.apv.chronotrack.repository.TimeAlertRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.service.AuditService;
import com.apv.chronotrack.service.EmailService;
import com.apv.chronotrack.utils.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The whole application over HTTP (security, controllers, services) on an in-memory database,
 * with a clock the tests move. Each test has its own companies.
 */
@SpringBootTest(classes = ChronoTrackApplication.class, properties = {
        "DB_URL=jdbc:h2:mem:scan;DB_CLOSE_DELAY=-1",
        "DB_USERNAME=sa",
        "DB_PASSWORD=",
        "SCHEMA=PUBLIC",
        "spring.jpa.show-sql=false",
        "security.jwt.secret=dGVzdC1vbmx5LXNpZ25pbmcta2V5LWZvci1qb3JuaXhzLTAxMjM0NTY3ODkwMTIzNDU2Nzg5",
        "security.jwt.ttlMillis=600000",
        "SPRING_MAIL_USERNAME=test",
        "SPRING_MAIL_PASSWORD=test",
        "frontend.base.url=https://www.example.test",
        "stripe.api.secret-key=sk_test_not_used",
        "stripe.webhook.secret=whsec_not_used",
        "cloudinary.cloud-name=test",
        "cloudinary.api-key=0",
        "cloudinary.api-secret=test"
})
@AutoConfigureMockMvc
@Import(ScanApiSupport.Beans.class)
abstract class ScanApiSupport {

    static final String PASSWORD = "Correct-Horse-1";
    private static final AtomicInteger NEXT = new AtomicInteger();

    static class TestClock extends Clock {
        private volatile Instant now = Instant.parse("2026-11-09T13:00:00Z");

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

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired TestClock clock;
    @Autowired JwtService jwtService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired CompanyRepository companyRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired UserRepository userRepository;
    @Autowired WorkLocationRepository workLocationRepository;
    @Autowired UserWorkAssignmentRepository assignmentRepository;
    @Autowired TimeLogRepository timeLogRepository;
    @Autowired TimeAlertRepository alertRepository;
    @Autowired ScanSignRepository signRepository;
    @Autowired ScanDeviceRepository deviceRepository;
    @Autowired ScanEventRepository eventRepository;

    /** A company with an administrator, a worker assigned to the north workplace, and a sign in each. */
    class Site {
        final int number = NEXT.incrementAndGet();
        final Company company;
        final User admin;
        final User worker;
        final WorkLocation north;
        final WorkLocation south;
        String northToken;
        String southToken;

        Site(String timeZone) throws Exception {
            Company created = new Company();
            created.setCompanyName("Company " + number);
            created.setTimeZone(timeZone);
            created.setTimeZoneSince(timeZone != null ? LocalDateTime.parse("2026-10-01T00:00") : null);
            company = companyRepository.save(created);
            admin = user("admin", RoleName.ROLE_ADMINISTRADOR);
            worker = user("worker", RoleName.ROLE_TRABAJADOR);
            north = workplace("North", 25.0);
            south = workplace("South", 26.0);
            assign(worker, north);
            if (timeZone != null) {
                northToken = createSign(north);
                southToken = createSign(south);
            }
        }

        User user(String name, RoleName role) {
            User user = new User();
            user.setEmail(name + number + "@example.test");
            user.setFullName(name + " " + number);
            user.setPasswordHash(passwordEncoder.encode(PASSWORD));
            user.setHourlyRate(new BigDecimal("20.00"));
            user.setRole(roleRepository.findByRoleName(role).orElseThrow());
            user.setWorkerType(WorkerType.CONTRACTOR_1099);
            user.setCompany(company);
            return userRepository.save(user);
        }

        WorkLocation workplace(String name, double latitude) {
            WorkLocation location = new WorkLocation();
            location.setCompany(company);
            location.setName(name + " " + number);
            location.setLatitude(latitude);
            location.setLongitude(-80.0);
            location.setGeofenceRadiusMeters(150.0);
            return workLocationRepository.save(location);
        }

        void assign(User user, WorkLocation location) {
            UserWorkLocationAssignment assignment = new UserWorkLocationAssignment();
            assignment.setUser(user);
            assignment.setWorkLocation(location);
            assignment.setCurrent(true);
            assignmentRepository.save(assignment);
        }

        String createSign(WorkLocation location) throws Exception {
            Reply reply = asUser(admin, HttpMethod.POST, "/api/admin/work-locations/" + location.getId() + "/sign", null);
            assertEquals(200, reply.status, reply.body());
            return tokenIn(reply);
        }

        List<TimeLog> logs(User user) {
            return timeLogRepository.findAll().stream()
                    .filter(log -> log.getUser().getId().equals(user.getId()))
                    .sorted(Comparator.comparing(TimeLog::getTimestamp).thenComparing(TimeLog::getId))
                    .toList();
        }

        List<TimeLog> logs() {
            return logs(worker);
        }

        List<String> logTypes() {
            return logs().stream().map(log -> log.getEventType().name()).toList();
        }

        List<TimeAlert> alerts(String type) {
            return alertRepository.findOpen(company, LocalDateTime.ofInstant(clock.now, ZoneOffset.UTC)).stream().filter(alert -> alert.getType().equals(type)).toList();
        }

        List<String> alertTypes() {
            return alertRepository.findOpen(company, LocalDateTime.ofInstant(clock.now, ZoneOffset.UTC)).stream().map(TimeAlert::getType).sorted().toList();
        }

        /** Without the scans whose location the test did not send. */
        List<String> timeAlertTypes() {
            return alertTypes().stream().filter(type -> !type.equals(TimeAlert.NO_LOCATION)).toList();
        }
    }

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

        Long number(String field) throws Exception {
            JsonNode value = json().get(field);
            return value == null || value.isNull() ? null : value.asLong();
        }

        List<String> list(String field) throws Exception {
            List<String> values = new ArrayList<>();
            json().get(field).forEach(value -> values.add(value.asText()));
            return values;
        }

        String code() throws Exception {
            return text("code");
        }

        String setCookie() {
            return response.getHeader("Set-Cookie");
        }

        String credential() {
            return setCookie().replaceFirst("^jx_scan=([^;]*);.*$", "$1");
        }
    }

    @BeforeEach
    void startOfDay() {
        now("2026-11-09T13:00"); // Monday 8 a.m. in New York
    }

    void now(String utc) {
        clock.now = LocalDateTime.parse(utc).toInstant(ZoneOffset.UTC);
    }

    void pass(Duration duration) {
        clock.now = clock.now.plus(duration);
    }

    void minutes(long minutes) {
        pass(Duration.ofMinutes(minutes));
    }

    static String newId() {
        return UUID.randomUUID().toString();
    }

    static String tokenIn(ScanApiSupport.Reply reply) throws Exception {
        return reply.text("url").replace("https://www.example.test/s/", "");
    }

    Reply send(MockHttpServletRequestBuilder request) throws Exception {
        return new Reply(mvc.perform(request).andReturn().getResponse());
    }

    Reply asUser(User user, HttpMethod method, String path, Object body) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, path);
        if (user != null) {
            request.header("Authorization", "Bearer " + jwtService.generateToken(user));
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return send(request);
    }

    MockHttpServletRequestBuilder post(String path, String credential, Object body) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post("/api/scan/" + path)
                .header("X-Jornixs-Scan", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (credential != null) {
            request.cookie(new Cookie("jx_scan", credential));
        }
        return request;
    }

    Reply view(String token, String credential) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.get("/api/scan/" + token);
        if (credential != null) {
            request.cookie(new Cookie("jx_scan", credential));
        }
        return send(request);
    }

    Reply trySignIn(String token, String email, String password, String oldCredential) throws Exception {
        return send(post(token + "/sign-in", oldCredential, Map.of("email", email, "password", password))
                .header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Version/18.0 Mobile/15E148 Safari/604.1"));
    }

    /** Returns the phone's credential. */
    String signIn(String token, User user) throws Exception {
        Reply reply = trySignIn(token, user.getEmail(), PASSWORD, null);
        assertEquals(200, reply.status, reply.body());
        return reply.credential();
    }

    Reply scan(String token, String credential) throws Exception {
        return scan(token, credential, newId());
    }

    Reply scan(String token, String credential, String scanId) throws Exception {
        return scanFrom(token, credential, scanId, at(token));
    }

    Reply scanFrom(String token, String credential, String scanId, Object position) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scanId", scanId);
        body.put("position", position);
        return send(post(token + "/scan", credential, body));
    }

    static Map<String, Object> position(double latitude, double accuracy) {
        return Map.of("latitude", latitude, "longitude", -80.0, "accuracy", accuracy);
    }

    /** A phone standing in front of the sign. */
    private Map<String, Object> at(String token) {
        return signRepository.findByTokenAndRevokedAtIsNull(token)
                .flatMap(sign -> workLocationRepository.findById(sign.getWorkLocationId()))
                .map(workplace -> position(workplace.getLatitude(), 5))
                .orElse(null);
    }

    Reply punch(String token, String credential, String action) throws Exception {
        return punch(token, credential, action, newId());
    }

    Reply punch(String token, String credential, String action, String scanId) throws Exception {
        return punchFrom(token, credential, action, scanId, at(token));
    }

    Reply punchFrom(String token, String credential, String action, String scanId, Object position) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scanId", scanId);
        body.put("action", action);
        body.put("position", position);
        return send(post(token + "/punch", credential, body));
    }

    Reply fix(String token, String credential, Long timeLogId, String action) throws Exception {
        return send(post(token + "/fix", credential, Map.of("scanId", newId(), "timeLogId", timeLogId, "action", action)));
    }

    Reply location(String token, String credential, Long timeLogId, Object... pairs) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timeLogId", timeLogId);
        for (int i = 0; i < pairs.length; i += 2) {
            body.put((String) pairs[i], pairs[i + 1]);
        }
        return send(post(token + "/location", credential, body));
    }

    static void recorded(Reply reply, String eventType) throws Exception {
        assertEquals(200, reply.status, reply.body());
        assertEquals("RECORDED", reply.text("status"), reply.body());
        assertEquals(eventType, reply.text("eventType"), reply.body());
    }

    static void choose(Reply reply, String... choices) throws Exception {
        assertEquals(200, reply.status, reply.body());
        assertEquals("CHOOSE", reply.text("status"), reply.body());
        assertEquals(List.of(choices), reply.list("choices"));
        assertNull(reply.text("timeLogId"));
    }

    static void refused(Reply reply, int status, String code) throws Exception {
        assertEquals(status, reply.status, reply.body());
        assertEquals(code, reply.code());
    }
}
