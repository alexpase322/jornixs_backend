package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAdmin;
import com.apv.chronotrack.models.PlatformAudit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Signing in to the platform panel, over HTTP. */
class PlatformAuthApiTest extends PlatformApiSupport {

    private static final String AUTH = "/api/platform/auth";
    private static final String NEW_PASSWORD = "Another-Battery-2";

    @Autowired TransactionTemplate transaction;

    private Reply request(String email) throws Exception {
        return post(null, AUTH + "/password/request", Map.of("email", email));
    }

    private Reply reset(String token, String password) throws Exception {
        return post(null, AUTH + "/password/reset", Map.of("token", token, "newPassword", password));
    }

    /** The last link sent to this owner. */
    private String mailedToken(Owner owner) {
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService, org.mockito.Mockito.atLeastOnce()).sendPlatformPasswordEmail(eq(owner.email), token.capture());
        return token.getValue();
    }

    // --- Starting ---

    @Test
    @DisplayName("The owners in the settings have a row with no password, and only they")
    void bootstrap() throws Exception {
        assertNull(platformAdminRepository.findByEmail("first.owner@example.test").orElseThrow().getPasswordHash());
        assertTrue(platformAdminRepository.findByEmail("second.owner@example.test").isPresent());
        assertTrue(platformAdminRepository.findByEmail("not-an-email").isEmpty());
        // No password: none is right, the empty one included
        for (String password : List.of("", "null", "x")) {
            refused(post(null, AUTH + "/login", Map.of("email", "first.owner@example.test", "password", password)), 401, "BAD_LOGIN");
        }
        refused(call(null, HttpMethod.POST, AUTH + "/login", Map.of("email", "first.owner@example.test")), 401, "BAD_LOGIN");
    }

    @Test
    @DisplayName("First access: mailed link, password, authenticator app, recovery codes shown once")
    void firstAccess() throws Exception {
        Owner owner = newOwnerWithoutPassword();
        assertEquals(204, request(" " + owner.email.toUpperCase() + " ").status);
        String link = mailedToken(owner);
        assertNotEquals(link, owner.row().getPasswordTokenHash());
        assertEquals(204, reset(link, PASSWORD).status);

        Reply login = owner.login(PASSWORD);
        assertEquals(200, login.status, login.body());
        assertTrue(login.json().get("setupRequired").asBoolean());
        assertNull(login.json().get("token"));
        String challenge = login.text("challenge");
        // A code before there is a secret
        refused(owner.verify(challenge, "000000"), 401, "BAD_CODE");

        Reply setup = post(null, AUTH + "/totp/setup", Map.of("challenge", challenge));
        assertEquals(200, setup.status, setup.body());
        byte[] secret = Totp.fromBase32(setup.text("secret"));
        assertEquals(20, secret.length);
        assertTrue(setup.text("otpauthUri").contains(setup.text("secret")));
        byte[] png = Base64.getDecoder().decode(setup.text("qrDataUri").substring("data:image/png;base64,".length()));
        assertArrayEquals(new byte[]{(byte) 0x89, 'P', 'N', 'G'}, java.util.Arrays.copyOf(png, 4));
        // Opening the screen again shows the same secret
        assertEquals(setup.text("secret"), post(null, AUTH + "/totp/setup", Map.of("challenge", challenge)).text("secret"));
        assertNull(owner.row().getTotpSecretEnc());

        String code = Totp.code(secret, Totp.stepAt(clock.now));
        Reply verified = owner.verify(challenge, code.substring(0, 3) + " " + code.substring(3));
        assertEquals(200, verified.status, verified.body());
        List<String> recoveryCodes = new ArrayList<>();
        verified.json().get("recoveryCodes").forEach(node -> recoveryCodes.add(node.asText()));
        assertEquals(10, new HashSet<>(recoveryCodes).size());
        assertEquals(owner.email, verified.text("email"));

        Reply me = get(verified.text("token"), AUTH + "/me");
        assertEquals(200, me.status);
        assertEquals(owner.email, me.text("email"));
        assertEquals(10, me.json().get("recoveryCodesLeft").asInt());
        assertEquals(verified.text("expiresAt"), me.text("expiresAt"));

        // Nothing of it is in the database as it is
        PlatformAdmin row = owner.row();
        assertFalse(row.getTotpSecretEnc().contains(setup.text("secret")));
        recoveryCodes.forEach(plain -> assertFalse(row.getRecoveryHashes().contains(plain)));
        assertNotEquals(PASSWORD, row.getPasswordHash());
        assertNotNull(row.getLastLoginAt());
        assertEquals(List.of("SIGNED_IN", "TOTP_SET_UP", "SIGN_IN_FAILED", "PASSWORD_CHANGED", "PASSWORD_LINK_REQUESTED"), owner.auditActions());
        // The same code and the same challenge are spent
        refused(owner.verify(challenge, code), 401, "CHALLENGE_EXPIRED");
        refused(post(null, AUTH + "/totp/setup", Map.of("challenge", challenge)), 401, "CHALLENGE_EXPIRED");
    }

    @Test
    @DisplayName("With the second step set up, the password does not show or replace the secret")
    void setupOnce() throws Exception {
        Owner owner = newOwner();
        refused(post(null, AUTH + "/totp/setup", Map.of("challenge", owner.challenge())), 409, "ALREADY_SET_UP");

        // Two sign-ins at once on the first day: the slower one cannot take over
        Owner first = newOwner();
        PlatformAdmin row = first.row();
        row.setTotpConfirmedAt(null);
        row.setTotpSecretEnc(null);
        platformAdminRepository.save(row);
        String mine = first.challenge();
        String other = first.challenge();
        byte[] secret = Totp.fromBase32(post(null, AUTH + "/totp/setup", Map.of("challenge", mine)).text("secret"));
        byte[] otherSecret = Totp.fromBase32(post(null, AUTH + "/totp/setup", Map.of("challenge", other)).text("secret"));
        assertEquals(200, first.verify(mine, Totp.code(secret, Totp.stepAt(clock.now))).status);
        refused(post(null, AUTH + "/totp/setup", Map.of("challenge", other)), 409, "ALREADY_SET_UP");
        refused(first.verify(other, Totp.code(otherSecret, Totp.stepAt(clock.now))), 401, "BAD_CODE");
    }

    // --- Both steps ---

    @Test
    @DisplayName("The password alone opens nothing; with the code there is a session")
    void signIn() throws Exception {
        Owner owner = newOwner();
        String challenge = owner.challenge();
        refused(get(challenge, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        Reply verified = owner.verify(challenge, owner.code());
        assertEquals(200, verified.status);
        assertTrue(verified.json().get("recoveryCodes") == null || verified.json().get("recoveryCodes").isNull());
        String token = verified.text("token");
        assertTrue(token.matches("[A-Za-z0-9_-]{43}"), token);
        assertTrue(platformSessionRepository.findAll().stream().noneMatch(session -> session.getTokenHash().equals(token)));
        assertEquals(200, get(token, AUTH + "/me").status);
        assertEquals(List.of("SIGNED_IN"), owner.auditActions());
    }

    @Test
    @DisplayName("A code is used once: the same one, or an older one, does not sign in again")
    void reusedCode() throws Exception {
        Owner owner = newOwner();
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        String previous = Totp.code(owner.secret, Totp.stepAt(clock.now) - 1);
        String code = owner.code();
        assertEquals(200, owner.verify(owner.challenge(), code).status);
        refused(owner.verify(owner.challenge(), code), 401, "BAD_CODE");
        refused(owner.verify(owner.challenge(), previous), 401, "BAD_CODE");
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        refused(owner.verify(owner.challenge(), code), 401, "BAD_CODE");
        assertEquals(200, owner.verify(owner.challenge(), owner.code()).status);
    }

    @Test
    @DisplayName("The same code sent at the same time on two sign-ins opens one session")
    void reusedCodeTogether() throws Exception {
        Owner owner = newOwner();
        String code = owner.code();
        List<String> challenges = List.of(owner.challenge(), owner.challenge(), owner.challenge(), owner.challenge());
        List<Callable<Integer>> tries = challenges.stream()
                .map(challenge -> (Callable<Integer>) () -> owner.verify(challenge, code).status).toList();
        ExecutorService pool = Executors.newFixedThreadPool(tries.size());
        try {
            int opened = 0;
            for (Future<Integer> answer : pool.invokeAll(tries)) {
                opened += answer.get() == 200 ? 1 : 0;
            }
            assertEquals(1, opened);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("The sign-in waits five minutes for its code")
    void challengeExpires() throws Exception {
        Owner owner = newOwner();
        String challenge = owner.challenge();
        pass(PlatformChallenges.LIFETIME.minusSeconds(1));
        refused(owner.verify(challenge, "000000"), 401, "BAD_CODE");
        pass(Duration.ofSeconds(1));
        refused(owner.verify(challenge, owner.code()), 401, "CHALLENGE_EXPIRED");
        refused(owner.verify("made-up", owner.code()), 401, "CHALLENGE_EXPIRED");
        refused(post(null, AUTH + "/totp/verify", Map.of()), 401, "CHALLENGE_EXPIRED");
        refused(post(null, AUTH + "/totp/setup", Map.of()), 401, "CHALLENGE_EXPIRED");
    }

    @Test
    @DisplayName("A recovery code signs in once")
    void recoveryCode() throws Exception {
        Owner owner = newOwner();
        List<String> codes = RecoveryCodes.generate();
        PlatformAdmin row = owner.row();
        row.setRecoveryHashes(RecoveryCodes.hashes(codes));
        platformAdminRepository.save(row);
        Reply reply = owner.verify(owner.challenge(), codes.get(0).toLowerCase());
        assertEquals(200, reply.status, reply.body());
        assertEquals(9, get(reply.text("token"), AUTH + "/me").json().get("recoveryCodesLeft").asInt());
        refused(owner.verify(owner.challenge(), codes.get(0)), 401, "BAD_CODE");
        assertEquals(List.of("SIGN_IN_FAILED", "SIGNED_IN_WITH_RECOVERY_CODE"), owner.auditActions());
    }

    @Test
    @DisplayName("New recovery codes need a code, and replace the old ones")
    void newRecoveryCodes() throws Exception {
        Owner owner = newOwner();
        List<String> old = RecoveryCodes.generate();
        PlatformAdmin row = owner.row();
        row.setRecoveryHashes(RecoveryCodes.hashes(old));
        platformAdminRepository.save(row);
        String token = owner.signIn();
        refused(post(token, AUTH + "/recovery-codes", Map.of("code", owner.code())), 401, "BAD_CODE"); // spent signing in
        refused(post(token, AUTH + "/recovery-codes", Map.of()), 401, "BAD_CODE");
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        Reply created = post(token, AUTH + "/recovery-codes", Map.of("code", owner.code()));
        assertEquals(200, created.status, created.body());
        assertEquals(10, created.json().get("recoveryCodes").size());
        refused(owner.verify(owner.challenge(), old.get(0)), 401, "BAD_CODE");
        assertEquals(200, owner.verify(owner.challenge(), created.json().get("recoveryCodes").get(0).asText()).status);
        // A stolen session does not get to try codes for ever (the good ones above started the count again)
        for (int i = 0; i < PlatformAuthService.MAX_FAILURES; i++) {
            refused(post(token, AUTH + "/recovery-codes", Map.of("code", "000000")), 401, "BAD_CODE");
        }
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        refused(post(token, AUTH + "/recovery-codes", Map.of("code", owner.code())), 429, "TOO_MANY_ATTEMPTS");
    }

    @Test
    @DisplayName("A lost authenticator is taken off with a recovery code or a code: all sessions end and the next sign-in sets one up")
    void resetTotp() throws Exception {
        Owner owner = newOwner();
        List<String> codes = RecoveryCodes.generate();
        PlatformAdmin row = owner.row();
        row.setRecoveryHashes(RecoveryCodes.hashes(codes));
        platformAdminRepository.save(row);
        Owner stranger = newOwner();
        String strangers = stranger.signIn();
        String token = owner.signIn();
        String other = owner.signIn();
        String waiting = owner.challenge();
        refused(post(null, AUTH + "/totp/reset", Map.of("code", codes.get(0))), 401, "PLATFORM_SIGN_IN");
        refused(post(token, AUTH + "/totp/reset", Map.of()), 401, "BAD_CODE");
        refused(post(token, AUTH + "/totp/reset", Map.of("code", owner.code())), 401, "BAD_CODE"); // spent signing in
        assertEquals(200, get(token, AUTH + "/me").status);
        assertNotNull(owner.row().getTotpConfirmedAt());

        Reply reply = post(token, AUTH + "/totp/reset", Map.of("code", codes.get(0)));
        assertEquals(204, reply.status, reply.body());
        PlatformAdmin cleared = owner.row();
        assertNull(cleared.getTotpSecretEnc());
        assertNull(cleared.getTotpConfirmedAt());
        assertNull(cleared.getTotpLastStep());
        assertNull(cleared.getRecoveryHashes());
        refused(get(token, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        refused(get(other, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        assertEquals(200, get(strangers, AUTH + "/me").status);
        assertNotNull(stranger.row().getTotpConfirmedAt());
        assertEquals("TOTP_RESET", owner.auditActions().get(0));
        // Nothing of the old one signs in any more
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        refused(owner.verify(waiting, owner.code()), 401, "BAD_CODE");
        refused(owner.verify(owner.challenge(), codes.get(1)), 401, "BAD_CODE");

        Reply login = owner.login(PASSWORD);
        assertTrue(login.json().get("setupRequired").asBoolean());
        String challenge = login.text("challenge");
        byte[] secret = Totp.fromBase32(post(null, AUTH + "/totp/setup", Map.of("challenge", challenge)).text("secret"));
        Reply verified = owner.verify(challenge, Totp.code(secret, Totp.stepAt(clock.now)));
        assertEquals(200, verified.status, verified.body());
        assertEquals(10, verified.json().get("recoveryCodes").size());

        // With the code of the app too
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        assertEquals(204, post(verified.text("token"), AUTH + "/totp/reset", Map.of("code", Totp.code(secret, Totp.stepAt(clock.now)))).status);
        assertNull(owner.row().getTotpConfirmedAt());
    }

    @Test
    @DisplayName("Taking off the authenticator has the limit of the recovery codes")
    void resetTotpLimit() throws Exception {
        Owner owner = newOwner();
        String token = owner.signIn();
        for (int i = 0; i < PlatformAuthService.MAX_FAILURES; i++) {
            refused(post(token, AUTH + (i % 2 == 0 ? "/totp/reset" : "/recovery-codes"), Map.of("code", "000000")), 401, "BAD_CODE");
        }
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        refused(post(token, AUTH + "/totp/reset", Map.of("code", owner.code())), 429, "TOO_MANY_ATTEMPTS");
        assertNotNull(owner.row().getTotpConfirmedAt());
        assertEquals("SIGN_IN_FAILED", owner.auditActions().get(0));
    }

    // --- Guessing ---

    @Test
    @DisplayName("An e-mail that exists and one that does not get the same answer")
    void sameAnswer() throws Exception {
        Owner owner = newOwner();
        Site site = new Site();
        String expected = owner.login("Wrong-Password-1").body();
        for (String email : List.of("nobody@example.test", "first.owner@example.test", site.admin.getEmail())) {
            Reply reply = post(null, AUTH + "/login", Map.of("email", email, "password", PASSWORD));
            refused(reply, 401, "BAD_LOGIN");
            assertEquals(expected, reply.body());
        }
        refused(post(null, AUTH + "/login", Map.of()), 401, "BAD_LOGIN");
        refused(post(null, AUTH + "/login", Map.of("email", owner.email, "password", "x".repeat(5_000))), 401, "BAD_LOGIN");
    }

    @Test
    @DisplayName("An e-mail of nobody is looked up too, like a real one")
    void sameLookup() throws Exception {
        for (int i = 0; i < PlatformAuthService.MAX_FAILURES; i++) {
            post(null, AUTH + "/login", Map.of("email", "lookup" + i + "@example.test", "password", "x"));
        }
        // Not audited any more
        assertEquals(1, statements(() -> post(null, AUTH + "/login", Map.of("email", "lookup@example.test", "password", "x"))));
        assertEquals(1, statements(() -> request("lookup@example.test")));
        assertEquals(204, request("look\0up@example.test").status);
    }

    @Test
    @DisplayName("Ten wrong passwords in fifteen minutes, known e-mail or not; then not even the right one")
    void brutePassword() throws Exception {
        Owner owner = newOwner();
        Owner other = newOwner();
        String unknown = "nobody-" + owner.email;
        for (int i = 0; i < PlatformAuthService.MAX_FAILURES; i++) {
            refused(owner.login("Wrong-Password-" + i), 401, "BAD_LOGIN");
            refused(post(null, AUTH + "/login", Map.of("email", unknown, "password", "x" + i)), 401, "BAD_LOGIN");
        }
        refused(owner.login(PASSWORD), 429, "TOO_MANY_ATTEMPTS");
        refused(post(null, AUTH + "/login", Map.of("email", "  " + owner.email.toUpperCase(), "password", PASSWORD)), 429, "TOO_MANY_ATTEMPTS");
        refused(post(null, AUTH + "/login", Map.of("email", unknown, "password", PASSWORD)), 429, "TOO_MANY_ATTEMPTS");
        assertEquals(200, other.login(PASSWORD).status);
        pass(PlatformAuthService.WINDOW.minusSeconds(1));
        refused(owner.login(PASSWORD), 429, "TOO_MANY_ATTEMPTS");
        pass(Duration.ofSeconds(1));
        assertEquals(200, owner.login(PASSWORD).status);
        assertEquals(10, owner.auditActions().stream().filter("SIGN_IN_FAILED"::equals).count());
    }

    @Test
    @DisplayName("A flood of made-up e-mails does not fill the audit, nor keep what was typed")
    void flood() throws Exception {
        long before = platformAuditRepository.count();
        for (int i = 0; i < 25; i++) {
            refused(post(null, AUTH + "/login", Map.of("email", "my-secret-" + i, "password", "x")), 401, "BAD_LOGIN");
        }
        assertEquals(before + 10, platformAuditRepository.count());
        assertTrue(platformAuditRepository.findAll().stream().noneMatch(entry -> entry.getAdminEmail().contains("my-secret")));
    }

    @Test
    @DisplayName("Five codes per sign-in, ten per owner: a known password does not let anyone guess the code")
    void bruteCode() throws Exception {
        Owner owner = newOwner();
        String challenge = owner.challenge();
        for (int i = 0; i < PlatformChallenges.MAX_CODES; i++) {
            refused(owner.verify(challenge, "00000" + i), 401, "BAD_CODE");
        }
        refused(owner.verify(challenge, owner.code()), 401, "CHALLENGE_EXPIRED");
        challenge = owner.challenge();
        for (int i = 0; i < PlatformChallenges.MAX_CODES; i++) {
            refused(owner.verify(challenge, "00000" + i), 401, "BAD_CODE");
        }
        // Signing in with the password again does not start the count of codes again
        refused(owner.verify(owner.challenge(), owner.code()), 429, "TOO_MANY_ATTEMPTS");
        pass(PlatformAuthService.WINDOW);
        assertEquals(200, owner.verify(owner.challenge(), owner.code()).status);
    }

    // --- Password link ---

    @Test
    @DisplayName("The link works once, for thirty minutes, and only the last one sent")
    void passwordLink() throws Exception {
        Owner owner = newOwner();
        request(owner.email);
        String first = mailedToken(owner);
        request(owner.email);
        String second = mailedToken(owner);
        refused(reset(first, NEW_PASSWORD), 400, "BAD_TOKEN");
        refused(reset("made-up", NEW_PASSWORD), 400, "BAD_TOKEN");
        refused(reset("", NEW_PASSWORD), 400, "BAD_TOKEN");
        refused(post(null, AUTH + "/password/reset", Map.of("newPassword", NEW_PASSWORD)), 400, "BAD_TOKEN");
        for (String bad : List.of("", "Short-Pass1", "é".repeat(40))) {
            refused(reset(second, bad), 400, "INVALID_PASSWORD");
        }
        assertEquals(204, reset(second, NEW_PASSWORD).status);
        refused(reset(second, PASSWORD), 400, "BAD_TOKEN");
        refused(owner.login(PASSWORD), 401, "BAD_LOGIN");
        assertEquals(200, owner.login(NEW_PASSWORD).status);

        request(owner.email);
        String late = mailedToken(owner);
        pass(PlatformAuthService.PASSWORD_LINK_LIFETIME);
        refused(reset(late, PASSWORD), 400, "BAD_TOKEN");
    }

    @Test
    @DisplayName("Asking for a link while the account is being changed does not undo the change")
    void requestWhileChanging() throws Exception {
        Owner owner = newOwner();
        String hash = passwordEncoder.encode(NEW_PASSWORD);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Reply> asked = transaction.execute(status -> {
                PlatformAdmin row = platformAdminRepository.findByIdForUpdate(owner.row().getId()).orElseThrow();
                Future<Reply> request = pool.submit(() -> request(owner.email));
                try {
                    Thread.sleep(500); // it reads the account meanwhile
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                row.setPasswordHash(hash);
                row.setTotpLastStep(123L);
                row.setRecoveryHashes("left");
                return request;
            });
            assertEquals(204, asked.get().status);
        } finally {
            pool.shutdownNow();
        }
        PlatformAdmin row = owner.row();
        assertEquals(hash, row.getPasswordHash());
        assertEquals(123L, row.getTotpLastStep());
        assertEquals("left", row.getRecoveryHashes());
        assertNotNull(row.getPasswordTokenHash());
    }

    @Test
    @DisplayName("A new password closes every session and sign-in, keeps the second step, and lets a locked-out owner in")
    void passwordResetCloses() throws Exception {
        Owner owner = newOwner();
        String one = owner.signIn();
        String two = owner.signIn();
        String challenge = owner.challenge();
        for (int i = 0; i < PlatformAuthService.MAX_FAILURES; i++) {
            owner.login("Wrong-Password-" + i);
        }
        request(owner.email);
        assertEquals(204, reset(mailedToken(owner), NEW_PASSWORD).status);
        refused(get(one, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        refused(get(two, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        pass(Duration.ofSeconds(Totp.STEP_SECONDS));
        refused(owner.verify(challenge, owner.code()), 401, "CHALLENGE_EXPIRED");
        Reply login = owner.login(NEW_PASSWORD);
        assertEquals(200, login.status);
        assertFalse(login.json().get("setupRequired").asBoolean());
    }

    @Test
    @DisplayName("Asking for a link answers the same for anyone, mails only the owners, and not without limit")
    void passwordRequest() throws Exception {
        Owner owner = newOwner();
        Site site = new Site();
        for (String email : List.of("nobody@example.test", site.admin.getEmail(), "", "x".repeat(2_000))) {
            Reply reply = request(email);
            assertEquals(204, reply.status);
            assertEquals("", reply.body());
        }
        assertEquals(204, post(null, AUTH + "/password/request", Map.of()).status);
        verify(emailService, never()).sendPlatformPasswordEmail(any(), any());
        for (int i = 0; i < 8; i++) {
            assertEquals(204, request(owner.email).status);
        }
        verify(emailService, times(5)).sendPlatformPasswordEmail(eq(owner.email), any());
    }

    @Test
    @DisplayName("Taken out of the settings: no link, no sign-in, not even with a link or a sign-in already started")
    void removedOwnerCannotSignIn() throws Exception {
        Owner owner = newOwner();
        request(owner.email);
        String link = mailedToken(owner);
        String challenge = owner.challenge();
        platformAdmins.emails.remove(owner.email);
        refused(reset(link, NEW_PASSWORD), 400, "BAD_TOKEN");
        refused(owner.verify(challenge, owner.code()), 401, "CHALLENGE_EXPIRED");
        refused(owner.login(PASSWORD), 401, "BAD_LOGIN");
        assertEquals(204, request(owner.email).status);
        verify(emailService, times(1)).sendPlatformPasswordEmail(eq(owner.email), any());
    }

    // --- Sessions ---

    @Test
    @DisplayName("A session ends after eight hours, however much it is used")
    void sessionExpires() throws Exception {
        Owner owner = newOwner();
        String token = owner.signIn();
        for (Duration used = Duration.ZERO; used.compareTo(Duration.ofMinutes(7 * 60 + 40)) < 0; used = used.plusMinutes(20)) {
            pass(Duration.ofMinutes(20));
            assertEquals(200, get(token, AUTH + "/me").status, "after " + used);
        }
        pass(Duration.ofMinutes(20).minusSeconds(1));
        assertEquals(200, get(token, AUTH + "/me").status);
        pass(Duration.ofSeconds(1));
        refused(get(token, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
    }

    @Test
    @DisplayName("A session ends after thirty minutes without use")
    void sessionIdle() throws Exception {
        Owner owner = newOwner();
        String token = owner.signIn();
        pass(PlatformSessionService.IDLE.minusSeconds(1));
        assertEquals(200, get(token, AUTH + "/me").status);
        pass(PlatformSessionService.IDLE.minusSeconds(1));
        assertEquals(200, get(token, AUTH + "/me").status);
        pass(PlatformSessionService.IDLE);
        refused(get(token, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        // And does not come back
        refused(get(token, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
    }

    @Test
    @DisplayName("Signing out ends this session and no other")
    void logout() throws Exception {
        Owner owner = newOwner();
        String token = owner.signIn();
        String other = owner.signIn();
        assertEquals(204, post(token, AUTH + "/logout", null).status);
        refused(get(token, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        refused(post(token, AUTH + "/logout", null), 401, "PLATFORM_SIGN_IN");
        assertEquals(200, get(other, AUTH + "/me").status);
        assertEquals("SIGNED_OUT", owner.auditActions().get(0));
    }

    @Test
    @DisplayName("An owner sees and closes their own sessions, not those of another owner")
    void sessions() throws Exception {
        Owner owner = newOwner();
        Owner stranger = newOwner();
        String token = owner.signIn();
        String other = owner.signIn();
        String strangers = stranger.signIn();
        Reply list = get(token, AUTH + "/sessions");
        assertEquals(2, list.json().size(), list.body());
        Long current = null;
        Long otherId = null;
        for (var row : list.json()) {
            if (row.get("current").asBoolean()) {
                current = row.get("id").asLong();
            } else {
                otherId = row.get("id").asLong();
            }
        }
        assertNotNull(current);
        assertNotNull(otherId);
        refused(call(strangers, HttpMethod.DELETE, AUTH + "/sessions/" + otherId, null), 404, "NOT_FOUND");
        assertEquals(204, call(token, HttpMethod.DELETE, AUTH + "/sessions/" + otherId, null).status);
        refused(get(other, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        refused(call(token, HttpMethod.DELETE, AUTH + "/sessions/" + otherId, null), 404, "NOT_FOUND");
        assertEquals(1, get(token, AUTH + "/sessions").json().size());
        assertEquals(1, get(strangers, AUTH + "/sessions").json().size());
    }

    @Test
    @DisplayName("Taken out of the settings: an open session ends at once")
    void removedOwnerSession() throws Exception {
        Owner owner = newOwner();
        String token = owner.signIn();
        platformAdmins.emails.remove(owner.email);
        refused(get(token, AUTH + "/me"), 401, "PLATFORM_SIGN_IN");
        platformAdmins.emails.add(owner.email);
        assertEquals(200, get(token, AUTH + "/me").status);
    }

    // --- Around it ---

    @Test
    @DisplayName("The audit has who, when and from where")
    void audit() throws Exception {
        Owner owner = newOwner();
        String challenge = owner.challenge();
        send(MockMvcRequestBuilders.post(AUTH + "/totp/verify")
                .header("X-Forwarded-For", "8.8.8.8, 203.0.113.7, 198.51.100.9")
                .header("User-Agent", "x".repeat(1_000))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("challenge", challenge, "code", owner.code()))));
        PlatformAudit entry = owner.audit().get(0);
        assertEquals("SIGNED_IN", entry.getAction());
        assertEquals("203.0.113.7, 198.51.100.9", entry.getIp());
        assertEquals(utcNow(), entry.getAt());
        assertNull(entry.getCompanyId());
    }

    @Test
    @DisplayName("Nothing is cached, and errors are JSON")
    void answers() throws Exception {
        Owner owner = newOwner();
        String token = owner.signIn();
        for (Reply reply : List.of(get(token, AUTH + "/me"), get(null, AUTH + "/me"), owner.login(PASSWORD), owner.login("wrong"))) {
            assertTrue(reply.response.getHeader("Cache-Control").contains("no-store"), reply.response.getHeaderNames().toString());
        }
        refused(get(token, "/api/platform/nothing-here"), 404, "NOT_FOUND");
        refused(call(token, HttpMethod.DELETE, AUTH + "/sessions/abc", null), 400, "INVALID_REQUEST");
        refused(send(MockMvcRequestBuilders.post(AUTH + "/login").contentType(MediaType.APPLICATION_JSON).content("{")), 400, "INVALID_REQUEST");
    }
}
