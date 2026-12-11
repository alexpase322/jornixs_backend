package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** An e-mail is the same in capitals or small letters, wherever it is typed. */
class EmailAnyCaseApiTest extends PlatformApiSupport {

    private Reply login(String email) throws Exception {
        return post(null, "/api/auth/login", Map.of("email", email, "password", PASSWORD));
    }

    private long usersWith(String email) {
        return userRepository.findAll().stream().filter(user -> user.getEmail().equalsIgnoreCase(email)).count();
    }

    @Test
    @DisplayName("Signs in with the e-mail in capitals, in small letters or with spaces around it")
    void loginAnyCase() throws Exception {
        Site site = new Site();
        String email = site.admin.getEmail();
        for (String typed : new String[] {email, email.toUpperCase(Locale.ROOT),
                Character.toUpperCase(email.charAt(0)) + email.substring(1), "  " + email + " "}) {
            Reply reply = login(typed);
            assertEquals(200, reply.status, typed + ": " + reply.body());
            // The session is of the person, whatever was typed
            assertEquals(200, get(reply.text("token"), "/api/admin/workers").status, typed);
        }
        Reply wrong = post(null, "/api/auth/login", Map.of("email", email.toUpperCase(Locale.ROOT), "password", "wrong"));
        assertNotEquals(200, wrong.status);
    }

    @Test
    @DisplayName("Someone saved with capitals before still signs in, with any case")
    void savedWithCapitals() throws Exception {
        Site site = new Site();
        User worker = site.user("Old.Worker", RoleName.ROLE_TRABAJADOR);
        assertTrue(worker.getEmail().startsWith("Old.Worker"));
        assertEquals(200, login(worker.getEmail()).status);
        Reply reply = login(worker.getEmail().toLowerCase(Locale.ROOT));
        assertEquals(200, reply.status, reply.body());
        assertEquals(200, get(reply.text("token"), "/api/worker/payroll/paystubs").status);
    }

    @Test
    @DisplayName("Two saved before that differ only in capitals: what is typed exactly wins, then the one in small letters")
    void twinsDifferingInCase() throws Exception {
        Site site = new Site();
        User old = site.user("Twin", RoleName.ROLE_TRABAJADOR);
        old.setAccountActive(false);
        userRepository.save(old);
        User twin = site.user("twin", RoleName.ROLE_TRABAJADOR);
        assertTrue(old.getId() < twin.getId());
        assertEquals(old.getId(), userRepository.findByEmail(old.getEmail()).orElseThrow().getId());
        assertEquals(twin.getId(), userRepository.findByEmail(twin.getEmail().toUpperCase(Locale.ROOT)).orElseThrow().getId());
        Reply reply = login(twin.getEmail().toUpperCase(Locale.ROOT));
        assertEquals(200, reply.status, reply.body());
    }

    @Test
    @DisplayName("An invitation is saved in small letters, and an e-mail in use is refused in any case")
    void inviteAnyCase() throws Exception {
        Site site = new Site();
        String admin = jwt(site.admin);
        Reply invited = post(admin, "/api/auth/invite", Map.of("email", "New.Person@Company.TEST", "hourlyRate", 20));
        assertEquals(200, invited.status, invited.body());
        assertEquals(1, userRepository.findAll().stream().filter(user -> "new.person@company.test".equals(user.getEmail())).count());
        verify(emailService).sendRegistrationInvite(eq("new.person@company.test"), anyString(), anyString());

        Reply again = post(admin, "/api/auth/invite", Map.of("email", "NEW.PERSON@company.test", "hourlyRate", 20));
        assertNotEquals(200, again.status, again.body());
        Reply worker = post(admin, "/api/auth/invite", Map.of("email", site.worker.getEmail().toUpperCase(Locale.ROOT), "hourlyRate", 20));
        assertNotEquals(200, worker.status, worker.body());
        assertEquals(1, usersWith("new.person@company.test"));
        assertEquals(1, usersWith(site.worker.getEmail()));
    }

    @Test
    @DisplayName("A forgotten password is found in any case, and the link goes to the saved address")
    void forgotPasswordAnyCase() throws Exception {
        Site site = new Site();
        Reply reply = post(null, "/api/auth/forgot-password", Map.of("email", site.worker.getEmail().toUpperCase(Locale.ROOT)));
        assertEquals(200, reply.status, reply.body());
        verify(emailService).sendPasswordResetEmail(eq(site.worker.getEmail()), anyString());
        verify(emailService, never()).sendPasswordResetEmail(eq(site.worker.getEmail().toUpperCase(Locale.ROOT)), anyString());
        assertTrue(fresh(site.worker).getPasswordResetToken() != null);
    }
}
