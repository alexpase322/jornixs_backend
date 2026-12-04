package com.apv.chronotrack.platform;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TotpTest {

    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("The test vectors of RFC 6238, appendix B (SHA-1)")
    void rfc6238() {
        Map<Long, String> vectors = Map.of(
                59L, "94287082",
                1111111109L, "07081804",
                1111111111L, "14050471",
                1234567890L, "89005924",
                2000000000L, "69279037",
                20000000000L, "65353130");
        vectors.forEach((seconds, expected) -> {
            long step = Totp.stepAt(Instant.ofEpochSecond(seconds));
            assertEquals(expected, Totp.code(RFC_SECRET, step, 8));
            assertEquals(expected.substring(2), Totp.code(RFC_SECRET, step));
        });
    }

    @Test
    @DisplayName("The test vectors of RFC 4648 (Base32), both ways")
    void base32() {
        Map.of("f", "MY", "fo", "MZXQ", "foo", "MZXW6", "foob", "MZXW6YQ", "fooba", "MZXW6YTB", "foobar", "MZXW6YTBOI")
                .forEach((text, encoded) -> {
                    assertEquals(encoded, Totp.toBase32(text.getBytes(StandardCharsets.US_ASCII)));
                    assertEquals(text, new String(Totp.fromBase32(encoded), StandardCharsets.US_ASCII));
                });
        for (int i = 0; i < 50; i++) {
            byte[] secret = Totp.newSecret();
            assertEquals(32, Totp.toBase32(secret).length());
            assertArrayEquals(secret, Totp.fromBase32(Totp.toBase32(secret)));
        }
        assertThrows(IllegalArgumentException.class, () -> Totp.fromBase32("MZX1"));
    }

    @Test
    @DisplayName("The step before and the one after are accepted, no others")
    void drift() {
        Instant now = Instant.ofEpochSecond(1_800_000_015);
        long step = Totp.stepAt(now);
        for (long offset = -3; offset <= 3; offset++) {
            OptionalLong accepted = Totp.accept(RFC_SECRET, Totp.code(RFC_SECRET, step + offset), now, null);
            assertEquals(Math.abs(offset) <= 1 ? OptionalLong.of(step + offset) : OptionalLong.empty(), accepted, "offset " + offset);
        }
        for (String bad : new String[]{"", "12345", "1234567", "abcdef", "00000a"}) {
            assertTrue(Totp.accept(RFC_SECRET, bad, now, null).isEmpty(), bad);
        }
    }

    @Test
    @DisplayName("A step is used once, and older ones are not accepted after it")
    void usedOnce() {
        Instant now = Instant.ofEpochSecond(1_800_000_015);
        long step = Totp.stepAt(now);
        assertTrue(Totp.accept(RFC_SECRET, Totp.code(RFC_SECRET, step), now, step).isEmpty());
        assertTrue(Totp.accept(RFC_SECRET, Totp.code(RFC_SECRET, step - 1), now, step).isEmpty());
        assertEquals(OptionalLong.of(step + 1), Totp.accept(RFC_SECRET, Totp.code(RFC_SECRET, step + 1), now, step));
    }

    @Test
    @DisplayName("The QR code says what authenticator apps read")
    void uri() {
        assertEquals("otpauth://totp/Jornixs%20Platform:owner%2Bx%40example.test?secret=" + Totp.toBase32(RFC_SECRET)
                + "&issuer=Jornixs%20Platform&algorithm=SHA1&digits=6&period=30", Totp.uri(RFC_SECRET, "owner+x@example.test"));
    }
}
