package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlatformPageTest {

    @Test
    void aSearchIsLookedForAsItIsWritten() {
        assertEquals("%%", PlatformPage.contains(null));
        assertEquals("%%", PlatformPage.contains("  "));
        assertEquals("%ana%", PlatformPage.contains(" ANA "));
        assertEquals("%50!% a!_b!!%", PlatformPage.contains("50% a_b!"));
        assertThrows(ApiException.class, () -> PlatformPage.contains("x".repeat(201)));
    }

    @Test
    void datesIncludeTheirWholeDay() {
        assertEquals(LocalDateTime.parse("2026-12-03T00:00"), PlatformPage.from("2026-12-03"));
        assertEquals(LocalDateTime.parse("2026-12-04T00:00"), PlatformPage.to("2026-12-03"));
        assertEquals(LocalDateTime.parse("2026-12-03T10:30"), PlatformPage.from("2026-12-03T10:30:00Z"));
        assertEquals(LocalDateTime.parse("2026-12-03T10:30"), PlatformPage.to("2026-12-03T10:30"));
    }

    @Test
    void noDateIsEveryDayAndYearsAreLimited() {
        assertEquals(PlatformPage.FIRST_DAY, PlatformPage.from(null));
        assertEquals(PlatformPage.FIRST_DAY, PlatformPage.from(" "));
        assertEquals(PlatformPage.LAST_DAY, PlatformPage.to(""));
        assertEquals(PlatformPage.FIRST_DAY, PlatformPage.from("0001-01-01"));
        assertEquals(PlatformPage.LAST_DAY, PlatformPage.to("+999999999-12-31T00:00"));
    }

    @Test
    void otherTextsAreNotDates() {
        for (String text : List.of("yesterday", "2026-02-31", "2026-13-01", "03/12/2026", "2026-12-03T25:00", "Z", "'; DROP")) {
            assertThrows(ApiException.class, () -> PlatformPage.from(text), text);
            assertThrows(ApiException.class, () -> PlatformPage.to(text), text);
        }
    }

    @Test
    void pagesAreLimited() {
        assertEquals(25, PlatformPage.request(null, null).getPageSize());
        assertEquals(0, PlatformPage.request(-1, 10).getPageNumber());
        assertEquals(100, PlatformPage.request(0, 101).getPageSize());
        assertEquals(1, PlatformPage.request(0, 0).getPageSize());
        assertEquals(1_000_000, PlatformPage.request(Integer.MAX_VALUE, 100).getPageNumber());
    }
}
