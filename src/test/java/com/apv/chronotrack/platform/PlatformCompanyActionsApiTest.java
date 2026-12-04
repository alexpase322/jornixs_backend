package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PlatformAudit;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.repository.PlatformAuditRepository;
import com.apv.chronotrack.repository.PlatformNoteRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.hibernate.annotations.DynamicUpdate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/** What the owner does to a company, and that it is always recorded. */
class PlatformCompanyActionsApiTest extends PlatformApiSupport {

    private static final String COMPANIES = "/api/platform/companies";
    private static final String NOBODY = COMPANIES + "/999999999";

    @Autowired PlatformNoteRepository noteRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoSpyBean PlatformAuditRepository auditRows;

    private static String path(Site site) {
        return COMPANIES + "/" + site.companyId;
    }

    private JsonNode detail(String session, Site site) throws Exception {
        return get(session, path(site)).json();
    }

    private static Map<String, Object> body(Object... namesAndValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            body.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return body;
    }

    private static Map<String, Object> edit(String name, String address, String phone, String ein) {
        return body("companyName", name, "address", address, "phoneNumber", phone, "ein", ein, "reason", REASON);
    }

    private Reply put(String session, String path, Object body) throws Exception {
        return call(session, HttpMethod.PUT, path, body);
    }

    // --- Edit ---

    @Test
    @DisplayName("Editing saves what changed and records what it was; the EIN only by its end")
    void editCompany() throws Exception {
        Site site = new Site();
        site.change(company -> company.setAddress("Old address"));
        String oldEin = site.company().getEin();
        Owner owner = newOwner();
        String session = owner.signIn();
        assertEquals(204, put(session, path(site), edit(" New name ", "Old address", " 305 ", null)).status);
        assertEquals("New name", site.company().getCompanyName());
        assertEquals("305", site.company().getPhoneNumber());
        assertEquals(oldEin, site.company().getEin());
        PlatformAudit entry = owner.audit().get(0);
        assertEquals("COMPANY_EDITED", entry.getAction());
        assertEquals(site.companyId, entry.getCompanyId());
        assertEquals("New name", entry.getCompanyName());
        assertEquals(REASON, entry.getReason());
        assertEquals("Name: Company " + site.number + " -> New name\nPhone: (empty) -> 305", entry.getDetails());

        String digits = "77" + String.format("%07d", site.number);
        assertEquals(204, put(session, path(site), edit("New name", "Old address", "305", digits)).status);
        assertEquals("77-" + digits.substring(2), site.company().getEin());
        assertEquals("EIN: ending in " + oldEin.substring(6) + " -> ending in " + digits.substring(5), owner.audit().get(0).getDetails());

        // Nothing changed: nothing to record
        int entries = owner.audit().size();
        assertEquals(204, put(session, path(site), edit("New name", "Old address", "305", digits)).status);
        assertEquals(entries, owner.audit().size());
        // The rest of the company is as it was
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
        assertEquals("America/New_York", site.company().getTimeZone());
    }

    @Test
    @DisplayName("An EIN of another company is refused, with or without its hyphen; so is what is not an EIN")
    void einRefused() throws Exception {
        Site site = new Site();
        Site other = new Site();
        Site plain = new Site();
        plain.change(company -> company.setEin("55" + String.format("%07d", plain.number)));
        String session = newOwner().signIn();
        for (String ein : List.of(other.company().getEin(), other.company().getEin().replace("-", ""),
                plain.company().getEin(), "55-" + plain.company().getEin().substring(2))) {
            refused(put(session, path(site), edit("Name", "", "", ein)), 409, "EIN_IN_USE");
        }
        for (String ein : List.of("", "12-345678", "1234567890", "ab-cdefghi", "12-3456789'")) {
            refused(put(session, path(site), edit("Name", "", "", ein)), 400, "INVALID_EIN");
        }
        assertEquals("Company " + site.number, site.company().getCompanyName());
    }

    @Test
    @DisplayName("A company needs a name, and texts have to fit")
    void editRefused() throws Exception {
        Site site = new Site();
        String session = newOwner().signIn();
        String tooLong = "n".repeat(256);
        for (Map<String, Object> edit : List.of(edit("  ", "", "", null), edit(null, "", "", null), edit(tooLong, "", "", null),
                edit("Name", tooLong, "", null), edit("Name", "", tooLong, null))) {
            refused(put(session, path(site), edit), 400, "INVALID_REQUEST");
        }
        assertEquals("Company " + site.number, site.company().getCompanyName());
    }

    // --- Suspension and free access ---

    @Test
    @DisplayName("Suspending closes the company, reactivating opens it; each one once")
    void suspend() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        String admin = jwt(site.admin);
        assertEquals(200, get(admin, "/api/admin/workers").status);
        refused(post(session, path(site) + "/reactivate", Map.of("reason", REASON)), 409, "NO_CHANGE");

        assertEquals(204, post(session, path(site) + "/suspend", Map.of("reason", "  Unpaid  ")).status);
        assertEquals(utcNow(), site.company().getSuspendedAt());
        assertEquals("Unpaid", site.company().getSuspendedReason());
        assertEquals(SubscriptionStatus.ACTIVE, site.company().getSubscriptionStatus());
        refused(get(admin, "/api/admin/workers"), 403, "COMPANY_SUSPENDED");
        refused(post(session, path(site) + "/suspend", Map.of("reason", "Again")), 409, "NO_CHANGE");
        assertEquals("Unpaid", site.company().getSuspendedReason());

        assertEquals(204, post(session, path(site) + "/reactivate", Map.of("reason", "Paid")).status);
        assertNull(site.company().getSuspendedAt());
        assertNull(site.company().getSuspendedReason());
        assertEquals(200, get(admin, "/api/admin/workers").status);
        assertEquals(List.of("COMPANY_REACTIVATED", "COMPANY_SUSPENDED"), owner.auditActions().subList(0, 2));
        assertTrue(owner.audit().get(0).getDetails().endsWith(": Unpaid"));
    }

    @Test
    @DisplayName("A save of the company that started before does not undo the suspension")
    void suspensionSurvivesOtherSaves() throws Exception {
        assertTrue(Company.class.isAnnotationPresent(DynamicUpdate.class));
        Site site = new Site();
        String session = newOwner().signIn();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Company company = site.company(); // read before
            suspendElsewhere(session, site);
            company.setLogoUrl("https://example.test/new.png"); // written after
        });
        assertNotNull(site.company().getSuspendedAt());
        assertEquals("https://example.test/new.png", site.company().getLogoUrl());
    }

    /** In another thread, so in another transaction. */
    private void suspendElsewhere(String session, Site site) {
        int[] status = new int[1];
        Thread thread = new Thread(() -> {
            try {
                status[0] = post(session, path(site) + "/suspend", Map.of("reason", REASON)).status;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        assertEquals(204, status[0]);
    }

    @Test
    @DisplayName("Free access is given until a day of the company's calendar, changed and ended")
    void freeAccess() throws Exception {
        Site site = new Site();
        site.change(company -> {
            company.setTimeZone("Pacific/Auckland"); // where it may be tomorrow already
            company.setSubscriptionStatus(SubscriptionStatus.CANCELED);
        });
        Owner owner = newOwner();
        String session = owner.signIn();
        LocalDate today = CompanyTime.today(site.company(), clock);
        String path = path(site) + "/free-access";
        refused(put(session, path, body("until", null, "reason", REASON)), 409, "NO_CHANGE");
        refused(put(session, path, body("until", today.minusDays(1), "reason", REASON)), 400, "INVALID_DATE");
        refused(put(session, path, body("until", today.plusYears(5).plusDays(1), "reason", REASON)), 400, "INVALID_DATE");
        refused(put(session, path, body("until", "soon", "reason", REASON)), 400, "INVALID_REQUEST");
        Map<String, String> login = Map.of("email", site.admin.getEmail(), "password", PASSWORD);
        assertTrue(post(null, "/api/auth/login", login).status >= 400);

        assertEquals(204, put(session, path, body("until", today, "reason", REASON)).status);
        assertEquals(today, site.company().getFreeAccessUntil());
        assertEquals(200, post(null, "/api/auth/login", login).status);
        refused(put(session, path, body("until", today, "reason", REASON)), 409, "NO_CHANGE");
        assertEquals(204, put(session, path, body("until", today.plusDays(30), "reason", REASON)).status);
        assertEquals(today.plusDays(30).toString(), detail(session, site).get("company").get("freeAccessUntil").asText());
        assertEquals(204, put(session, path, body("until", null, "reason", "Over")).status);
        assertNull(site.company().getFreeAccessUntil());
        assertTrue(post(null, "/api/auth/login", login).status >= 400);
        assertEquals(List.of("FREE_ACCESS_ENDED", "FREE_ACCESS_SET", "FREE_ACCESS_SET"), owner.auditActions().subList(0, 3));
        assertEquals("Until " + today.plusDays(30) + " -> none", owner.audit().get(0).getDetails());
    }

    // --- Notes ---

    @Test
    @DisplayName("Notes need no reason, and what is recorded of them does not have their text")
    void notes() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        for (String text : new String[]{null, "", "   ", "n".repeat(2001)}) {
            refused(post(session, path(site) + "/notes", body("text", text)), 400, "INVALID_TEXT");
        }
        refused(post(session, NOBODY + "/notes", Map.of("text", "x")), 404, "NOT_FOUND");
        assertEquals(204, post(session, path(site) + "/notes", Map.of("text", "n".repeat(2000))).status);
        assertEquals(204, post(session, path(site) + "/notes", Map.of("text", "Second <b>")).status);
        JsonNode notes = detail(session, site).get("notes");
        assertEquals(2, notes.size());
        assertEquals("Second <b>", notes.get(0).get("text").asText());
        long id = notes.get(0).get("id").asLong();
        assertEquals(204, call(session, HttpMethod.DELETE, "/api/platform/notes/" + id, null).status);
        refused(call(session, HttpMethod.DELETE, "/api/platform/notes/" + id, null), 404, "NOT_FOUND");
        assertEquals(1, noteRepository.findByCompanyIdOrderByIdDesc(site.companyId).size());
        assertEquals(List.of("NOTE_DELETED", "NOTE_ADDED", "NOTE_ADDED"), owner.auditActions().subList(0, 3));
        assertEquals(site.companyId, owner.audit().get(0).getCompanyId());
        assertFalse(owner.audit().get(0).getDetails().contains("Second"));
    }

    // --- All of them ---

    private List<Object[]> changes(Site site, long userId) {
        List<Object[]> changes = new ArrayList<>(List.of(
                new Object[]{HttpMethod.PUT, path(site), edit("Other name", "", "", null)},
                new Object[]{HttpMethod.POST, path(site) + "/suspend", body("reason", REASON)},
                new Object[]{HttpMethod.PUT, path(site) + "/free-access", body("until", utcNow().toLocalDate().plusDays(40), "reason", REASON)}));
        for (String action : List.of("password-reset", "deactivate", "sign-out-phones")) {
            changes.add(new Object[]{HttpMethod.POST, "/api/platform/users/" + userId + "/" + action, body("reason", REASON)});
        }
        changes.add(new Object[]{HttpMethod.PUT, "/api/platform/users/" + userId + "/email",
                body("email", "moved" + site.number + "@example.test", "reason", REASON)});
        return changes;
    }

    @Test
    @DisplayName("Every change asks for a reason of 3 to 300 characters; without it nothing is done nor recorded")
    void reasons() throws Exception {
        Site site = new Site();
        Owner owner = newOwner();
        String session = owner.signIn();
        int entries = owner.audit().size();
        List<Object[]> changes = changes(site, site.worker.getId());
        changes.add(new Object[]{HttpMethod.POST, path(site) + "/reactivate", body()});
        for (String action : List.of("activate", "resend-invitation")) {
            changes.add(new Object[]{HttpMethod.POST, "/api/platform/users/" + site.worker.getId() + "/" + action, body()});
        }
        for (Object[] change : changes) {
            for (String reason : new String[]{null, "", "  a  ", "r".repeat(301)}) {
                @SuppressWarnings("unchecked") Map<String, Object> body = (Map<String, Object>) change[2];
                body.put("reason", reason);
                refused(call(session, (HttpMethod) change[0], (String) change[1], body), 400, "INVALID_REASON");
            }
            assertEquals(400, call(session, (HttpMethod) change[0], (String) change[1], null).status);
        }
        assertEquals(entries, owner.audit().size());
        assertEquals("Company " + site.number, site.company().getCompanyName());
        assertNull(site.company().getSuspendedAt());
        Mockito.verifyNoInteractions(emailService);
    }

    @Test
    @DisplayName("When it cannot be recorded it is not done: the record is part of the same transaction")
    void auditInTheSameTransaction() throws Exception {
        Site site = new Site();
        String session = newOwner().signIn();
        doThrow(new IllegalStateException("no record")).when(auditRows).save(any());
        for (Object[] change : changes(site, site.worker.getId())) {
            assertEquals(500, call(session, (HttpMethod) change[0], (String) change[1], change[2]).status, (String) change[1]);
        }
        assertEquals(500, post(session, path(site) + "/notes", Map.of("text", "Not kept")).status);
        Company company = site.company();
        assertEquals("Company " + site.number, company.getCompanyName());
        assertNull(company.getSuspendedAt());
        assertNull(company.getFreeAccessUntil());
        assertTrue(noteRepository.findByCompanyIdOrderByIdDesc(site.companyId).isEmpty());
        assertEquals(site.worker.getEmail(), fresh(site.worker).getEmail());
        assertTrue(fresh(site.worker).isAccountActive());
        assertNull(fresh(site.worker).getScanLinksValidFrom());
        assertNull(fresh(site.worker).getPasswordResetToken());
        Mockito.verify(emailService, Mockito.never()).sendEmailChangedNotice(any(), any(), any());
    }

    @Test
    @DisplayName("What does not exist is not found")
    void notFound() throws Exception {
        String session = newOwner().signIn();
        refused(put(session, NOBODY, edit("Name", "", "", null)), 404, "NOT_FOUND");
        refused(post(session, NOBODY + "/suspend", Map.of("reason", REASON)), 404, "NOT_FOUND");
        refused(post(session, NOBODY + "/reactivate", Map.of("reason", REASON)), 404, "NOT_FOUND");
        refused(put(session, NOBODY + "/free-access", body("until", null, "reason", REASON)), 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("A company's administrator cannot do any of it, not even to their own company")
    void notForCompanies() throws Exception {
        Site site = new Site();
        for (String token : List.of(jwt(site.admin), jwt(site.worker))) {
            for (Object[] change : changes(site, site.worker.getId())) {
                refused(call(token, (HttpMethod) change[0], (String) change[1], change[2]), 401, "PLATFORM_SIGN_IN");
            }
            for (String path : List.of(COMPANIES, path(site), "/api/platform/overview", "/api/platform/data-checks", "/api/platform/audit", "/api/platform/health")) {
                refused(get(token, path), 401, "PLATFORM_SIGN_IN");
            }
            refused(post(token, "/api/platform/users/search", Map.of()), 401, "PLATFORM_SIGN_IN");
        }
        assertEquals("Company " + site.number, site.company().getCompanyName());
    }
}
