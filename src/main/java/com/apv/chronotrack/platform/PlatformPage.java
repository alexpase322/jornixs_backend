package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** One page of a list of the panel, and reading what its filters ask for. */
public record PlatformPage<T>(List<T> items, int page, int size, long total) {

    static final int DEFAULT_SIZE = 25;
    static final int MAX_SIZE = 100;
    private static final int MAX_PAGE = 1_000_000;
    private static final int LONGEST_SEARCH = 200;

    /** "No filter": a null cannot be compared in PostgreSQL without its type. */
    public static final LocalDateTime FIRST_DAY = LocalDateTime.of(1970, 1, 1, 0, 0);
    public static final LocalDateTime LAST_DAY = LocalDateTime.of(9999, 1, 1, 0, 0);
    public static final long ANY = -1L;

    static <S, T> PlatformPage<T> of(Page<S> found, Function<S, T> row) {
        return new PlatformPage<>(found.getContent().stream().map(row).toList(), found.getNumber(), found.getSize(), found.getTotalElements());
    }

    /** Never sorted: the order belongs to the query. */
    static PageRequest request(Integer page, Integer size) {
        return PageRequest.of(page == null ? 0 : Math.max(0, Math.min(page, MAX_PAGE)),
                size == null ? DEFAULT_SIZE : Math.max(1, Math.min(size, MAX_SIZE)));
    }

    static long idOrAny(Long id) {
        return id == null ? ANY : id;
    }

    /** Pattern for {@code LOWER(x) LIKE :q ESCAPE '!'}: the text is looked for as it is written. */
    static String contains(String text) {
        String typed = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        if (typed.length() > LONGEST_SEARCH) {
            throw invalid("The search is too long.");
        }
        return "%" + typed.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    /** First moment of a filter: a date, or a UTC date and time. */
    static LocalDateTime from(String text) {
        return isBlank(text) ? FIRST_DAY : isDate(text) ? day(text).atStartOfDay() : time(text);
    }

    /** First moment after a filter: the date itself is included. */
    static LocalDateTime to(String text) {
        return isBlank(text) ? LAST_DAY : isDate(text) ? day(text).plusDays(1).atStartOfDay() : time(text);
    }

    static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static boolean isDate(String text) {
        return text.length() == "yyyy-MM-dd".length();
    }

    private static LocalDate day(String text) {
        return time(text + "T00:00").toLocalDate();
    }

    private static LocalDateTime time(String text) {
        try {
            return within(LocalDateTime.parse(text.endsWith("Z") ? text.substring(0, text.length() - 1) : text));
        } catch (DateTimeException e) {
            throw invalid("The date is not valid.");
        }
    }

    /** Years the database can keep. */
    private static LocalDateTime within(LocalDateTime time) {
        return time.isBefore(FIRST_DAY) ? FIRST_DAY : time.isAfter(LAST_DAY) ? LAST_DAY : time;
    }
}
