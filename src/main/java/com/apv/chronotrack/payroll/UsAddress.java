package com.apv.chronotrack.payroll;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort split of a free-text US address into the parts the IRS forms ask for.
 * Accepts strings such as "123 Main St, Suite 4, Miami, FL 33101" or
 * "123 Main St, Miami, FL 33101, USA". When the text cannot be split, everything
 * is returned as the street line so nothing is lost.
 */
public record UsAddress(String street, String city, String state, String zip) {

    private static final Pattern FULL = Pattern.compile(
            "^(?:(.*),\\s*)?([^,]+),\\s*([A-Za-z]{2})\\.?\\s+(\\d{5}(?:-\\d{4})?)$");
    private static final Pattern CITY_STATE_ZIP = Pattern.compile(
            "^\\s*([^,]+),\\s*([A-Za-z]{2})\\.?\\s+(\\d{5}(?:-\\d{4})?)\\s*$");

    public static UsAddress parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new UsAddress("", "", "", "");
        }
        String text = raw.trim().replaceAll("\\s+", " ")
                .replaceAll("(?i),\\s*(USA|United States|United States of America|EE\\.? ?UU\\.?)\\.?$", "");
        Matcher m = FULL.matcher(text);
        if (m.matches()) {
            String street = m.group(1) != null ? m.group(1).trim() : "";
            return new UsAddress(street, m.group(2).trim(), m.group(3).toUpperCase(), m.group(4));
        }
        return new UsAddress(text, "", "", "");
    }

    /** Builds an address from a street line plus a "City, ST 12345" line, as collected on the W-4 and W-9. */
    public static UsAddress of(String street, String cityStateZip) {
        String streetLine = street != null ? street.trim() : "";
        if (cityStateZip != null) {
            Matcher m = CITY_STATE_ZIP.matcher(cityStateZip);
            if (m.matches()) {
                return new UsAddress(streetLine, m.group(1).trim(), m.group(2).toUpperCase(), m.group(3));
            }
        }
        return new UsAddress(streetLine, cityStateZip != null ? cityStateZip.trim() : "", "", "");
    }

    public String cityStateZip() {
        StringBuilder sb = new StringBuilder(city);
        if (!state.isEmpty()) {
            sb.append(sb.length() > 0 ? ", " : "").append(state);
        }
        if (!zip.isEmpty()) {
            sb.append(sb.length() > 0 ? " " : "").append(zip);
        }
        return sb.toString();
    }
}
