package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAdmin;
import com.apv.chronotrack.repository.PlatformAdminRepository;
import com.apv.chronotrack.service.PlanCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The small pieces: encryption, recovery codes, the visitor's address, the list of owners, the plans. */
class PlatformPrimitivesTest {

    private static final String KEY = "dGVzdC1vbmx5LXNpZ25pbmcta2V5LWZvci1qb3JuaXhzLTAxMjM0NTY3ODkwMTIzNDU2Nzg5";
    private static final String OTHER_KEY = "b3RoZXItb25seS1zaWduaW5nLWtleS1mb3Itam9ybml4cy0wMTIzNDU2Nzg5MDEyMzQ1Njc4OQ==";

    @Test
    @DisplayName("Secrets are encrypted differently each time, and only the same key reads them")
    void secrets() {
        PlatformSecrets secrets = new PlatformSecrets(KEY);
        byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        String encrypted = secrets.encrypt(secret);
        assertNotEquals(encrypted, secrets.encrypt(secret));
        assertFalse(encrypted.contains("1234567890"));
        assertArrayEquals(secret, secrets.decrypt(encrypted).orElseThrow());
        assertArrayEquals(secret, new PlatformSecrets(KEY).decrypt(encrypted).orElseThrow());
        assertTrue(new PlatformSecrets(OTHER_KEY).decrypt(encrypted).isEmpty());
        char first = encrypted.charAt(30) == 'A' ? 'B' : 'A';
        assertTrue(secrets.decrypt(encrypted.substring(0, 30) + first + encrypted.substring(31)).isEmpty());
        for (String bad : new String[]{"", "AAAA", "not base64!"}) {
            assertTrue(secrets.decrypt(bad).isEmpty(), bad);
        }
    }

    @Test
    @DisplayName("Ten different recovery codes, each good once, typed in any way")
    void recoveryCodes() {
        List<String> codes = RecoveryCodes.generate();
        assertEquals(RecoveryCodes.COUNT, new HashSet<>(codes).size());
        codes.forEach(code -> assertTrue(code.matches("([A-Z2-7]{4}-){3}[A-Z2-7]{4}"), code));
        String stored = RecoveryCodes.hashes(codes);
        codes.forEach(code -> assertFalse(stored.contains(code)));
        assertEquals(10, RecoveryCodes.left(stored));

        String left = RecoveryCodes.use(stored, " " + codes.get(3).toLowerCase().replace("-", " ") + " ").orElseThrow();
        assertEquals(9, RecoveryCodes.left(left));
        assertTrue(RecoveryCodes.use(left, codes.get(3)).isEmpty());
        for (String code : codes) {
            if (!code.equals(codes.get(3))) {
                left = RecoveryCodes.use(left, code).orElseThrow();
            }
        }
        assertEquals(0, RecoveryCodes.left(left));
        assertEquals(0, RecoveryCodes.left(null));
        for (String bad : new String[]{"", "-", "123456", "ABCD-EFGH-IJKL-MNOP"}) {
            assertEquals(Optional.empty(), RecoveryCodes.use(left, bad), bad);
            assertEquals(Optional.empty(), RecoveryCodes.use(null, bad), bad);
            assertEquals(Optional.empty(), RecoveryCodes.use(stored, bad), bad);
        }
    }

    private static String ip(String remote, String... forwarded) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        for (String header : forwarded) {
            request.addHeader("X-Forwarded-For", header);
        }
        return ClientIp.of(request);
    }

    @Test
    @DisplayName("The visitor's address is read from the end of X-Forwarded-For, and only addresses get through")
    void clientIp() {
        assertEquals("203.0.113.7", ip("203.0.113.7"));
        assertEquals("127.0.0.1", ip("127.0.0.1"));
        assertEquals("203.0.113.7", ip("10.0.0.5", "203.0.113.7, 10.1.2.3"));
        assertEquals("203.0.113.7, 198.51.100.9", ip("10.0.0.5", "203.0.113.7, 198.51.100.9"));
        // What a visitor invents comes first, so it is what is dropped
        assertEquals("203.0.113.7, 198.51.100.9", ip("10.0.0.5", "8.8.8.8, 203.0.113.7, 198.51.100.9"));
        assertEquals("203.0.113.7, 198.51.100.9", ip("10.0.0.5", "8.8.8.8", "203.0.113.7,198.51.100.9"));
        assertEquals("2001:db8::7", ip("fd00::1", "2001:db8::7"));
        assertEquals("203.0.113.7", ip("203.0.113.7", "unknown, <script>, 999.1.1.1, 1.2.3, localhost, example.com, a\nb, .1:2, 1.2.3.4:80, "));
        assertEquals("203.0.113.7", ip("203.0.113.7", "x".repeat(100_000)));
        assertNull(ip(""));
        assertNull(ip(null));
    }

    @Test
    @DisplayName("The owners come from the settings; nothing is created when there are none, and a problem does not stop the server")
    void owners() {
        PlatformAdminRepository repository = mock(PlatformAdminRepository.class);
        PlatformAdmins none = new PlatformAdmins("", repository, Clock.systemUTC());
        none.run();
        verify(repository, never()).save(any());
        assertFalse(none.isAllowed(""));

        when(repository.save(any(PlatformAdmin.class))).thenThrow(new IllegalStateException("no table"));
        PlatformAdmins two = new PlatformAdmins(" A@Example.test, b@example.test,, nonsense", repository, Clock.systemUTC());
        assertDoesNotThrow(() -> two.run());
        assertTrue(two.isAllowed("a@example.test"));
        assertTrue(two.isAllowed("b@example.test"));
        assertFalse(two.isAllowed("nonsense"));
    }

    @Test
    @DisplayName("The plans: ids, names, prices and limits, old Spanish names included")
    void plans() {
        assertEquals(6, PlanCatalog.all().size());
        PlanCatalog.Plan growth = PlanCatalog.find("price_1SagsQLfOYfy0olvhHkTYtn4").orElseThrow();
        assertEquals("Growth", growth.name());
        assertEquals(PlanCatalog.YEAR, growth.interval());
        assertEquals(new BigDecimal("380.00"), growth.amount());
        assertEquals(new BigDecimal("31.67"), growth.monthlyAmount());
        assertEquals(50, growth.workerLimit());
        assertEquals(new BigDecimal("19.00"), PlanCatalog.find("price_1SIeqOLfOYfy0olvCdtPv8oZ").orElseThrow().monthlyAmount());
        assertNull(PlanCatalog.find("price_1SIesyLfOYfy0olvhi1gFeFz").orElseThrow().workerLimit());
        assertNull(PlanCatalog.nameOf("price_unknown"));
        assertNull(PlanCatalog.nameOf(null));
        assertEquals(10, PlanCatalog.workerLimit("Emprendedor"));
        assertEquals(50, PlanCatalog.workerLimit("Crecimiento"));
        assertEquals(Integer.MAX_VALUE, PlanCatalog.workerLimit("Corporativo"));
        assertEquals(0, PlanCatalog.workerLimit("Gold"));
        assertEquals(0, PlanCatalog.workerLimit(null));
        // A name and the price ids it is sold with agree on the limit
        PlanCatalog.all().forEach(plan -> assertEquals(plan.workerLimit() == null ? Integer.MAX_VALUE : plan.workerLimit(),
                PlanCatalog.workerLimit(plan.name())));
    }
}
