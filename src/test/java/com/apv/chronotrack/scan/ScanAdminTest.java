package com.apv.chronotrack.scan;

import com.apv.chronotrack.models.Company;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Time zone, signs, alerts and phones, from the administrator's side. */
class ScanAdminTest extends ScanApiSupport {

    private Site site;
    private Site other;

    @BeforeEach
    void setUp() throws Exception {
        site = new Site("America/New_York");
        other = new Site("America/Chicago");
    }

    private static String signPath(Long workplaceId) {
        return "/api/admin/work-locations/" + workplaceId + "/sign";
    }

    @Test
    @DisplayName("Everything is for administrators only")
    void administratorsOnly() throws Exception {
        String sign = signPath(site.north.getId());
        List<Map.Entry<HttpMethod, String>> endpoints = List.of(
                Map.entry(HttpMethod.GET, "/api/admin/company/time-zone"),
                Map.entry(HttpMethod.PUT, "/api/admin/company/time-zone"),
                Map.entry(HttpMethod.GET, sign),
                Map.entry(HttpMethod.POST, sign),
                Map.entry(HttpMethod.POST, sign + "/replace"),
                Map.entry(HttpMethod.GET, sign + "/qr"),
                Map.entry(HttpMethod.GET, sign + "/pdf"),
                Map.entry(HttpMethod.GET, "/api/admin/time-alerts"),
                Map.entry(HttpMethod.POST, "/api/admin/time-alerts/1/resolve"),
                Map.entry(HttpMethod.GET, "/api/admin/workers/" + site.worker.getId() + "/phones"),
                Map.entry(HttpMethod.DELETE, "/api/admin/workers/" + site.worker.getId() + "/phones"));
        for (Map.Entry<HttpMethod, String> endpoint : endpoints) {
            Object body = endpoint.getKey() == HttpMethod.PUT ? Map.of("timeZone", "UTC") : null;
            assertEquals(403, asUser(site.worker, endpoint.getKey(), endpoint.getValue(), body).status, endpoint.toString());
            assertEquals(403, asUser(null, endpoint.getKey(), endpoint.getValue(), body).status, endpoint.toString());
        }
    }

    @Test
    @DisplayName("The time zone is validated, and the moment it started does not move")
    void timeZone() throws Exception {
        Site fresh = new Site(null);
        String path = "/api/admin/company/time-zone";
        Reply empty = asUser(fresh.admin, HttpMethod.GET, path, null);
        assertEquals("{\"timeZone\":null}", empty.body());

        for (String bad : new String[]{"Mars/Olympus", "", "+05:00", "EST5EDT; drop table companies"}) {
            Reply refused = asUser(fresh.admin, HttpMethod.PUT, path, Map.of("timeZone", bad));
            assertEquals(400, refused.status, bad);
            assertEquals("Unknown time zone.", refused.text("message"));
        }
        assertEquals("{\"timeZone\":\"America/New_York\"}", asUser(fresh.admin, HttpMethod.PUT, path, Map.of("timeZone", "America/New_York")).body());
        assertEquals("America/New_York", asUser(fresh.admin, HttpMethod.GET, path, null).text("timeZone"));
        LocalDateTime since = companyRepository.findById(fresh.company.getId()).map(Company::getTimeZoneSince).orElseThrow();
        assertEquals(LocalDateTime.parse("2026-11-09T13:00"), since);

        minutes(600);
        asUser(fresh.admin, HttpMethod.PUT, path, Map.of("timeZone", "America/Denver"));
        asUser(fresh.admin, HttpMethod.PUT, path, Collections.singletonMap("timeZone", null));
        asUser(fresh.admin, HttpMethod.PUT, path, Map.of("timeZone", "America/Chicago"));
        Company saved = companyRepository.findById(fresh.company.getId()).orElseThrow();
        assertEquals("America/Chicago", saved.getTimeZone());
        assertEquals(since, saved.getTimeZoneSince());
    }

    @Test
    @DisplayName("A sign needs a time zone, is created once and can be replaced")
    void signs() throws Exception {
        Site fresh = new Site(null);
        String path = signPath(fresh.north.getId());
        assertEquals("{\"url\":null,\"createdAt\":null,\"timeZone\":null}", asUser(fresh.admin, HttpMethod.GET, path, null).body());
        refused(asUser(fresh.admin, HttpMethod.POST, path, null), 400, "TIME_ZONE_REQUIRED");
        refused(asUser(fresh.admin, HttpMethod.POST, path + "/replace", null), 400, "TIME_ZONE_REQUIRED");
        assertEquals(404, asUser(fresh.admin, HttpMethod.GET, path + "/qr", null).status);
        assertEquals(404, asUser(fresh.admin, HttpMethod.GET, path + "/pdf", null).status);

        asUser(fresh.admin, HttpMethod.PUT, "/api/admin/company/time-zone", Map.of("timeZone", "America/New_York"));
        Reply created = asUser(fresh.admin, HttpMethod.POST, path, Map.of());
        assertTrue(created.text("url").matches("https://www\\.example\\.test/s/[A-Za-z0-9_-]{22}"), created.body());
        assertEquals("2026-11-09T13:00:00", created.text("createdAt"));
        assertEquals("America/New_York", created.text("timeZone"));
        minutes(5);
        assertEquals(created.body(), asUser(fresh.admin, HttpMethod.POST, path, Map.of()).body());
        assertEquals(created.body(), asUser(fresh.admin, HttpMethod.GET, path, null).body());

        Reply replaced = asUser(fresh.admin, HttpMethod.POST, path + "/replace", Map.of());
        assertFalse(replaced.text("url").equals(created.text("url")));
        assertEquals("2026-11-09T13:05:00", replaced.text("createdAt"));
        assertEquals(replaced.body(), asUser(fresh.admin, HttpMethod.GET, path, null).body());
        assertEquals(1, signRepository.findByWorkLocationIdAndRevokedAtIsNullOrderByIdAsc(fresh.north.getId()).size());
    }

    @Test
    @DisplayName("Another company's workplace, worker and alerts do not exist")
    void otherCompany() throws Exception {
        String sign = signPath(other.north.getId());
        assertEquals(404, asUser(site.admin, HttpMethod.GET, sign, null).status);
        assertEquals(404, asUser(site.admin, HttpMethod.POST, sign, null).status);
        assertEquals(404, asUser(site.admin, HttpMethod.POST, sign + "/replace", null).status);
        assertEquals(404, asUser(site.admin, HttpMethod.GET, sign + "/qr", null).status);
        assertEquals(404, asUser(site.admin, HttpMethod.GET, sign + "/pdf", null).status);
        String phone = signIn(other.northToken, other.worker);
        assertEquals(404, asUser(site.admin, HttpMethod.GET, "/api/admin/workers/" + other.worker.getId() + "/phones", null).status);
        assertEquals(404, asUser(site.admin, HttpMethod.DELETE, "/api/admin/workers/" + other.worker.getId() + "/phones", null).status);
        scan(other.northToken, phone);
        minutes(60);
        Long log = punch(other.northToken, phone, "START_LUNCH").number("timeLogId");
        location(other.northToken, phone, log, "denied", true);
        Long alert = other.alerts("NO_LOCATION").get(0).getId();
        assertEquals(404, asUser(site.admin, HttpMethod.POST, "/api/admin/time-alerts/" + alert + "/resolve", null).status);
        assertEquals("[]", asUser(site.admin, HttpMethod.GET, "/api/admin/time-alerts", null).body());
        assertEquals(1, other.alerts("NO_LOCATION").size());
    }

    @Test
    @DisplayName("The QR image reads back as the sign's link")
    void qr() throws Exception {
        Reply reply = asUser(site.admin, HttpMethod.GET, signPath(site.north.getId()) + "/qr", null);
        assertEquals(200, reply.status);
        assertEquals("image/png", reply.response.getContentType());
        assertEquals("https://www.example.test/s/" + site.northToken, decode(ImageIO.read(new ByteArrayInputStream(reply.response.getContentAsByteArray()))));
    }

    private static String decode(BufferedImage image) throws Exception {
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(
                new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels)))).getText();
    }

    @Test
    @DisplayName("The poster is one letter page with the names, the steps and the link, even with long names")
    void poster() throws Exception {
        for (boolean longNames : new boolean[]{false, true}) {
            if (longNames) {
                Company company = companyRepository.findById(site.company.getId()).orElseThrow();
                company.setCompanyName("Construcciones y Remodelaciones Núñez ".repeat(6));
                companyRepository.save(company);
                site.north.setName("Edificio Corporativo Peñón Norte ".repeat(7));
                workLocationRepository.save(site.north);
            }
            Reply reply = asUser(site.admin, HttpMethod.GET, signPath(site.north.getId()) + "/pdf", null);
            assertEquals(200, reply.status);
            assertEquals("application/pdf", reply.response.getContentType());
            assertTrue(reply.response.getHeader("Content-Disposition").startsWith("attachment; filename=scan-sign-"));
            PdfReader pdf = new PdfReader(reply.response.getContentAsByteArray());
            assertEquals(1, pdf.getNumberOfPages());
            assertEquals(612, pdf.getPageSize(1).getWidth());
            assertEquals(792, pdf.getPageSize(1).getHeight());
            String text = new PdfTextExtractor(pdf).getTextFromPage(1);
            Stream.of(longNames ? "Núñez" : "Company " + site.number, longNames ? "Peñón" : "North " + site.number,
                            "Scan to record your time", "1. ", "2. ", "3. ", "/s/" + site.northToken)
                    .forEach(expected -> assertTrue(text.contains(expected), expected + " in " + text));
        }
    }

    @Test
    @DisplayName("Alerts are listed newest first with what the screen needs, and leave the list when resolved")
    void alerts() throws Exception {
        String phone = signIn(site.northToken, site.worker);
        scan(site.northToken, phone);
        minutes(60);
        Long first = punch(site.northToken, phone, "START_LUNCH").number("timeLogId");
        location(site.northToken, phone, first, "denied", true);
        minutes(30);
        Long second = scan(site.northToken, phone).number("timeLogId");
        location(site.northToken, phone, second, "latitude", 30.0, "longitude", -80.0);

        Reply list = asUser(site.admin, HttpMethod.GET, "/api/admin/time-alerts", null);
        assertEquals(2, list.json().size());
        assertEquals("OUTSIDE_AREA", list.json().get(0).get("type").asText());
        var alert = list.json().get(1);
        assertEquals("NO_LOCATION", alert.get("type").asText());
        assertEquals(site.worker.getId(), alert.get("workerId").asLong());
        assertEquals("worker " + site.number, alert.get("workerName").asText());
        assertEquals("North " + site.number, alert.get("workplaceName").asText());
        assertEquals("2026-11-09", alert.get("date").asText());
        assertEquals("2026-11-09T14:00:00", alert.get("createdAt").asText());
        assertTrue(alert.get("resolvable").asBoolean());
        assertTrue(alert.get("detail").asText().contains("9:00 AM"));

        String resolve = "/api/admin/time-alerts/" + alert.get("id").asLong() + "/resolve";
        assertEquals(204, asUser(site.admin, HttpMethod.POST, resolve, Map.of()).status);
        assertEquals(204, asUser(site.admin, HttpMethod.POST, resolve, Map.of()).status);
        assertEquals(1, asUser(site.admin, HttpMethod.GET, "/api/admin/time-alerts", null).json().size());

        // Someone who never scans again
        now("2026-11-10T13:00");
        var open = asUser(site.admin, HttpMethod.GET, "/api/admin/time-alerts", null).json().get(0);
        assertEquals("MISSING_CLOCK_OUT", open.get("type").asText());
        assertTrue(open.get("id").isNull());
        assertFalse(open.get("resolvable").asBoolean());
    }

    @Test
    @DisplayName("Linked phones are listed and can all be signed out")
    void phones() throws Exception {
        String path = "/api/admin/workers/" + site.worker.getId() + "/phones";
        assertEquals("[]", asUser(site.admin, HttpMethod.GET, path, null).body());
        String first = signIn(site.northToken, site.worker);
        minutes(10);
        String second = signIn(site.northToken, site.worker);
        scan(site.northToken, second);
        minutes(10);
        punch(site.northToken, first, "START_LUNCH");

        Reply list = asUser(site.admin, HttpMethod.GET, path, null);
        assertEquals(2, list.json().size());
        var phone = list.json().get(1);
        assertEquals("iPhone (Safari)", phone.get("label").asText());
        assertEquals("2026-11-09T13:00:00", phone.get("createdAt").asText());
        assertEquals("2026-11-09T13:20:00", phone.get("lastUsedAt").asText());
        assertNull(phone.get("tokenHash"));

        assertEquals(204, asUser(site.admin, HttpMethod.DELETE, path, null).status);
        assertEquals("[]", asUser(site.admin, HttpMethod.GET, path, null).body());
        refused(scan(site.northToken, first), 401, "NOT_LINKED");
        refused(scan(site.northToken, second), 401, "NOT_LINKED");
    }
}
