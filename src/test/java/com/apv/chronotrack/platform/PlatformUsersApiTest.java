package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAudit;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.ScanDevice;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.repository.ScanDeviceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Finding people of every company, and what support does for them. */
class PlatformUsersApiTest extends PlatformApiSupport {

    private static final String USERS = "/api/platform/users";

    @Autowired ScanDeviceRepository deviceRepository;

    private static Map<String, Object> search(String q, Long companyId, String role, String status, Integer page, Integer size) {
        Map<String, Object> search = new HashMap<>();
        search.put("q", q);
        search.put("companyId", companyId);
        search.put("role", role);
        search.put("status", status);
        search.put("page", page);
        search.put("size", size);
        return search;
    }

    private JsonNode found(String session, Map<String, Object> search) throws Exception {
        Reply reply = post(session, USERS + "/search", search);
        assertEquals(200, reply.status, reply.body());
        return reply.json();
    }

    private List<String> emails(String session, String q, Long companyId, String role, String status) throws Exception {
        return found(session, search(q, companyId, role, status, 0, 100)).get("items").findValuesAsText("email");
    }

    private Reply act(String session, User user, String action) throws Exception {
        return post(session, USERS + "/" + user.getId() + "/" + action, Map.of("reason", REASON));
    }

    private Reply changeEmail(String session, User user, String email) throws Exception {
        return call(session, HttpMethod.PUT, USERS + "/" + user.getId() + "/email", Map.of("email", email, "reason", REASON));
    }

    private User deactivated(Site site, String name) {
        User user = site.user(name, RoleName.ROLE_TRABAJADOR);
        user.setAccountActive(false);
        return userRepository.save(user);
    }

    private ScanDevice phone(User user) {
        ScanDevice device = new ScanDevice();
        device.setUser(user);
        device.setTokenHash("hash-" + user.getId());
        device.setLabel("Phone");
        device.setCreatedAt(utcNow());
        device.setLastUsedAt(utcNow());
        device.setExpiresAt(utcNow().plusDays(90));
        return deviceRepository.save(device);
    }

    private static void recorded(Owner owner, String action, Site site, String target, String details) {
        PlatformAudit entry = owner.audit().get(0);
        assertEquals(action, entry.getAction());
        assertEquals(site.companyId, entry.getCompanyId());
        assertEquals(target, entry.getTarget());
        assertEquals(REASON, entry.getReason());
        assertEquals(details, entry.getDetails());
    }

    // --- Search ---

    @Test
    @DisplayName("People are found by name, e-mail or company, whatever the case, and by role and status")
    void searchPeople() throws Exception {
        Site site = new Site();
        Site other = new Site();
        site.change(company -> company.setCompanyName("Zebra Works " + site.number));
        User invited = site.invited("invited");
        User gone = deactivated(site, "gone");
        String session = newOwner().signIn();

        assertEquals(List.of(site.worker.getEmail()), emails(session, " WORKER " + site.number + " ", null, "ALL", "ALL"));
        assertEquals(List.of(site.worker.getEmail()), emails(session, site.worker.getEmail().toUpperCase(), null, null, null));
        assertEquals(4, emails(session, "zebra works " + site.number, null, "ALL", "ALL").size());
        assertEquals(4, emails(session, "", site.companyId, "ALL", "ALL").size());
        assertEquals(4, emails(session, null, site.companyId, null, null).size());
        assertEquals(List.of(site.admin.getEmail()), emails(session, "", site.companyId, "ADMIN", "ALL"));
        assertEquals(List.of(gone.getEmail(), invited.getEmail(), site.worker.getEmail()), emails(session, "", site.companyId, "WORKER", "ALL"));
        assertEquals(List.of(site.admin.getEmail(), site.worker.getEmail()), emails(session, "", site.companyId, "ALL", "ACTIVE"));
        assertEquals(List.of(invited.getEmail()), emails(session, "", site.companyId, "ALL", "INVITED"));
        assertEquals(List.of(gone.getEmail()), emails(session, "", site.companyId, "ALL", "DEACTIVATED"));
        assertEquals(List.of(), emails(session, other.worker.getEmail(), site.companyId, "ALL", "ALL"));

        JsonNode row = found(session, search(site.worker.getEmail(), null, "ALL", "ALL", 0, 25)).get("items").get(0);
        List<String> fields = new ArrayList<>();
        row.fieldNames().forEachRemaining(fields::add);
        assertEquals(List.of("id", "fullName", "email", "role", "status", "workerType", "createdAt", "lastLoginAt", "companyId", "companyName"), fields);
        assertEquals(site.worker.getId(), row.get("id").asLong());
        assertEquals("WORKER", row.get("role").asText());
        assertEquals("ACTIVE", row.get("status").asText());
        assertEquals(WorkerType.CONTRACTOR_1099.name(), row.get("workerType").asText());
        assertEquals(site.companyId, row.get("companyId").asLong());
        assertEquals("Zebra Works " + site.number, row.get("companyName").asText());
        JsonNode admin = found(session, search(site.admin.getEmail(), null, "ALL", "ALL", 0, 25)).get("items").get(0);
        assertEquals("ADMIN", admin.get("role").asText());
        assertTrue(admin.get("workerType").isNull());
    }

    @Test
    @DisplayName("Percent signs, underscores, exclamation marks and quotes are looked for as they are written")
    void searchEscaped() throws Exception {
        Site site = new Site();
        for (String name : List.of("100%", "a_b", "a!b", "o'neil", "a\\b")) {
            site.worker.setFullName(name + " of " + site.number);
            userRepository.save(site.worker);
            String session = newOwner().signIn();
            assertEquals(List.of(site.worker.getEmail()), emails(session, name, site.companyId, "ALL", "ALL"), name);
        }
        String session = newOwner().signIn();
        site.worker.setFullName("plain");
        userRepository.save(site.worker);
        for (String q : List.of("%", "_", "!", "pl%in", "pl_in", "' OR '1'='1", "\\")) {
            assertEquals(List.of(), emails(session, q, site.companyId, "ALL", "ALL"), q);
        }
    }

    @Test
    @DisplayName("Pages are counted, and their size is limited")
    void pages() throws Exception {
        Site site = new Site();
        site.user("another", RoleName.ROLE_TRABAJADOR);
        String session = newOwner().signIn();
        JsonNode second = found(session, search("", site.companyId, "ALL", "ALL", 1, 2));
        assertEquals(1, second.get("items").size());
        assertEquals(1, second.get("page").asInt());
        assertEquals(2, second.get("size").asInt());
        assertEquals(3, second.get("total").asInt());
        assertEquals(site.worker.getEmail(), second.get("items").get(0).get("email").asText());
        assertEquals(0, found(session, search("", site.companyId, "ALL", "ALL", 9, 2)).get("items").size());
        assertEquals(25, found(session, search("", site.companyId, null, null, null, null)).get("size").asInt());
        assertEquals(100, found(session, search("", null, "ALL", "ALL", 0, 100_000)).get("size").asInt());
        assertEquals(1, found(session, search("", null, "ALL", "ALL", -5, 0)).get("size").asInt());
        assertEquals(0, found(session, search("", null, "ALL", "ALL", -5, 0)).get("page").asInt());
        assertEquals(200, post(session, USERS + "/search", search("", null, "ALL", "ALL", Integer.MAX_VALUE, 100)).status);
        refused(post(session, USERS + "/search", search("", null, "BOSS", "ALL", 0, 25)), 400, "INVALID_REQUEST");
        refused(post(session, USERS + "/search", search("", null, "ALL", "SOME", 0, 25)), 400, "INVALID_REQUEST");
        refused(post(session, USERS + "/search", search("x".repeat(201), null, "ALL", "ALL", 0, 25)), 400, "INVALID_REQUEST");
        // Two statements: the page and the count
        long before = statements(() -> found(session, search("", site.companyId, "ALL", "ALL", 0, 2)));
        for (int i = 0; i < 4; i++) {
            site.user("more" + i, RoleName.ROLE_TRABAJADOR);
        }
        assertEquals(before, statements(() -> found(session, search("", site.companyId, "ALL", "ALL", 0, 5))));
    }

    // --- Actions ---

    @Test
    @DisplayName("A password link is sent to the person, and the panel never sees it")
    void passwordReset() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        Reply reply = act(session, site.admin, "password-reset");
        assertEquals(204, reply.status);
        assertEquals("", reply.body());
        String token = fresh(site.admin).getPasswordResetToken();
        verify(emailService).sendPasswordResetEmail(site.admin.getEmail(), token);
        recorded(owner, "PASSWORD_RESET_SENT", site, site.admin.getEmail(), null);
        refused(act(session, site.invited("invited"), "password-reset"), 409, "NOT_ACTIVE");
        refused(act(session, deactivated(site, "gone"), "password-reset"), 409, "NOT_ACTIVE");
    }

    @Test
    @DisplayName("Accounts are deactivated and activated; deactivated people cannot go on")
    void activation() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        String token = jwt(site.worker);
        refused(act(session, site.worker, "activate"), 409, "NO_CHANGE");
        assertEquals(204, act(session, site.worker, "deactivate").status);
        recorded(owner, "USER_DEACTIVATED", site, site.worker.getEmail(), null);
        assertFalse(fresh(site.worker).isAccountActive());
        assertTrue(get(token, "/api/worker/payroll/paystubs").status >= 400);
        refused(act(session, site.worker, "deactivate"), 409, "NO_CHANGE");
        assertEquals(204, act(session, site.worker, "activate").status);
        recorded(owner, "USER_ACTIVATED", site, site.worker.getEmail(), null);
        assertTrue(fresh(site.worker).isAccountActive());
    }

    @Test
    @DisplayName("Somebody invited is neither activated nor deactivated: the account does not exist yet")
    void invitedNotActivated() throws Exception {
        Site site = new Site();
        User invited = site.invited("invited");
        String session = newOwner().signIn();
        refused(act(session, invited, "activate"), 409, "NOT_REGISTERED");
        refused(act(session, invited, "deactivate"), 409, "NOT_REGISTERED");
        assertFalse(fresh(invited).isAccountActive());
        assertNotNull(fresh(invited).getRegistrationToken());
    }

    @Test
    @DisplayName("The last active administrator of a company is not deactivated")
    void lastAdministrator() throws Exception {
        Site site = new Site();
        String session = newOwner().signIn();
        refused(act(session, site.admin, "deactivate"), 409, "LAST_ADMIN");
        User second = site.user("second", RoleName.ROLE_ADMINISTRADOR);
        assertEquals(204, act(session, site.admin, "deactivate").status);
        refused(act(session, second, "deactivate"), 409, "LAST_ADMIN");
        assertTrue(fresh(second).isAccountActive());
        assertEquals(204, act(session, site.worker, "deactivate").status); // workers do not count
    }

    @Test
    @DisplayName("Phones linked to a worker stop working")
    void signOutPhones() throws Exception {
        Site site = new Site();
        ScanDevice device = phone(site.worker);
        Owner owner = newOwner();
        String session = owner.signIn();
        assertEquals(204, act(session, site.worker, "sign-out-phones").status);
        assertNotNull(deviceRepository.findById(device.getId()).orElseThrow().getRevokedAt());
        assertNotNull(fresh(site.worker).getScanLinksValidFrom());
        recorded(owner, "PHONES_SIGNED_OUT", site, site.worker.getEmail(), null);
        refused(act(session, site.admin, "sign-out-phones"), 409, "NOT_A_WORKER");
    }

    @Test
    @DisplayName("An invitation is sent again with another link, and the first one is worth nothing")
    void resendInvitation() throws Exception {
        Site site = new Site();
        User invited = site.invited("invited");
        String before = invited.getRegistrationToken();
        Owner owner = newOwner();
        String session = owner.signIn();
        assertEquals(204, act(session, invited, "resend-invitation").status);
        String token = fresh(invited).getRegistrationToken();
        assertNotEquals(before, token);
        assertTrue(fresh(invited).getTokenExpiryDate().isAfter(java.time.LocalDateTime.now().plusHours(23)));
        verify(emailService).sendRegistrationInvite(invited.getEmail(), token, "Company " + site.number);
        recorded(owner, "WORKER_INVITATION_RESENT", site, invited.getEmail(), null);
        refused(act(session, site.worker, "resend-invitation"), 409, "NOT_INVITED");
        refused(act(session, deactivated(site, "gone"), "resend-invitation"), 409, "NOT_INVITED");
        site.change(company -> company.setSuspendedAt(utcNow()));
        refused(act(session, invited, "resend-invitation"), 409, "SUSPENDED");
        assertEquals(token, fresh(invited).getRegistrationToken());
    }

    @Test
    @DisplayName("Changing an e-mail ends sessions, phones and reset links, and tells both addresses")
    void changesEmail() throws Exception {
        Site site = new Site();
        site.worker.setPasswordResetToken("reset-" + site.number);
        userRepository.save(site.worker);
        ScanDevice device = phone(site.worker);
        String before = site.worker.getEmail();
        String after = "new.address" + site.number + "@example.test";
        String token = jwt(site.worker);
        assertEquals(200, get(token, "/api/worker/payroll/paystubs").status);
        Owner owner = newOwner();
        String session = owner.signIn();
        assertEquals(204, changeEmail(session, site.worker, "  New.Address" + site.number + "@Example.TEST ").status);
        User changed = fresh(site.worker);
        assertEquals(after, changed.getEmail());
        assertNull(changed.getPasswordResetToken());
        assertNotNull(deviceRepository.findById(device.getId()).orElseThrow().getRevokedAt());
        assertTrue(get(token, "/api/worker/payroll/paystubs").status >= 400);
        verify(emailService).sendEmailChangedNotice(before, before, after);
        verify(emailService).sendEmailChangedNotice(after, before, after);
        verify(emailService, never()).sendRegistrationInvite(any(), any(), any());
        recorded(owner, "USER_EMAIL_CHANGED", site, after, before + " -> " + after);
        assertEquals(200, post(null, "/api/auth/login", Map.of("email", after, "password", PASSWORD)).status);
        refused(changeEmail(session, changed, after), 409, "NO_CHANGE");
    }

    @Test
    @DisplayName("Somebody invited gets the invitation at the new address, and the link sent before is worth nothing")
    void changesEmailOfInvited() throws Exception {
        Site site = new Site();
        User invited = site.invited("invited");
        String before = invited.getEmail();
        String oldToken = invited.getRegistrationToken();
        String after = "other" + site.number + "@example.test";
        assertEquals(204, changeEmail(newOwner().signIn(), invited, after).status);
        String token = fresh(invited).getRegistrationToken();
        assertNotEquals(oldToken, token);
        verify(emailService).sendRegistrationInvite(after, token, "Company " + site.number);
        verify(emailService).sendEmailChangedNotice(before, before, after);
        verify(emailService, never()).sendEmailChangedNotice(after, before, after);
        assertFalse(fresh(invited).isAccountActive());
    }

    @Test
    @DisplayName("Only the case of their own e-mail can be corrected")
    void changesCase() throws Exception {
        Site site = new Site();
        String lower = site.worker.getEmail();
        site.worker.setEmail(lower.toUpperCase());
        userRepository.save(site.worker);
        assertEquals(204, changeEmail(newOwner().signIn(), site.worker, lower).status);
        assertEquals(lower, fresh(site.worker).getEmail());
    }

    @Test
    @DisplayName("An open session does not become that of who gets the e-mail next")
    void sessionIsOfOnePerson() throws Exception {
        String session = newOwner().signIn();
        Site site = new Site();
        Site other = new Site();
        String old = jwt(site.worker);
        String address = site.worker.getEmail();
        assertEquals(204, changeEmail(session, site.worker, "moved" + site.number + "@company.test").status);
        assertEquals(204, changeEmail(session, other.admin, address).status);
        // Another company's administrator has the address now
        assertEquals(403, get(old, "/api/admin/workers").status);
        assertEquals(200, get(jwt(fresh(other.admin)), "/api/admin/workers").status);

        // Two workers whose e-mails are swapped
        User second = site.user("second", RoleName.ROLE_TRABAJADOR);
        String mine = jwt(fresh(site.worker));
        String moved = fresh(site.worker).getEmail();
        String seconds = second.getEmail();
        assertEquals(200, get(mine, "/api/worker/timelogs/today").status);
        assertEquals(204, changeEmail(session, site.worker, "tmp" + site.number + "@company.test").status);
        assertEquals(204, changeEmail(session, second, moved).status);
        assertEquals(204, changeEmail(session, site.worker, seconds).status);
        assertEquals(403, get(mine, "/api/worker/timelogs/today").status);
        assertEquals(200, get(jwt(fresh(second)), "/api/worker/timelogs/today").status);
    }

    @Test
    @DisplayName("Sessions from before they said whose they are go on")
    void oldSessions() throws Exception {
        Site site = new Site();
        String old = jwtService.generateToken(Map.of("authorities", List.of("ROLE_ADMINISTRADOR")), site.admin);
        assertEquals(200, get(old, "/api/admin/workers").status);
    }

    @Test
    @DisplayName("An e-mail in use, in any case, or that is not one is refused")
    void emailRefused() throws Exception {
        Site site = new Site();
        Site other = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        int entries = owner.audit().size();
        refused(changeEmail(session, site.worker, other.admin.getEmail()), 409, "EMAIL_IN_USE");
        refused(changeEmail(session, site.worker, other.admin.getEmail().toUpperCase()), 409, "EMAIL_IN_USE");
        for (String email : List.of("", "nobody", "a@b", "a b@example.test", "a@example.test,b@example.test", "a@example.test\r\nBcc: x@example.test",
                "<a@example.test>", "@example.test", "a@@example.test", "a@example..test", "x".repeat(250) + "@example.test")) {
            refused(changeEmail(session, site.worker, email), 400, "INVALID_EMAIL");
        }
        Map<String, Object> missing = new HashMap<>();
        missing.put("reason", REASON);
        refused(call(session, HttpMethod.PUT, USERS + "/" + site.worker.getId() + "/email", missing), 400, "INVALID_EMAIL");
        assertEquals(site.worker.getEmail(), fresh(site.worker).getEmail());
        assertEquals(entries, owner.audit().size());
        verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("Nobody with that id")
    void notFound() throws Exception {
        String session = newOwner().signIn();
        for (String action : List.of("password-reset", "activate", "deactivate", "sign-out-phones", "resend-invitation")) {
            refused(post(session, USERS + "/999999999/" + action, Map.of("reason", REASON)), 404, "NOT_FOUND");
        }
        refused(call(session, HttpMethod.PUT, USERS + "/999999999/email", Map.of("email", "a@example.test", "reason", REASON)), 404, "NOT_FOUND");
    }
}
