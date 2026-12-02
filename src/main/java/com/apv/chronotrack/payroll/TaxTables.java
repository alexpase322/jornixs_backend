package com.apv.chronotrack.payroll;

import com.apv.chronotrack.models.FilingStatus;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Federal payroll tax parameters, one entry per tax year.
 *
 * TO ADD A NEW YEAR: copy the year2026() method, update the numbers from that year's
 * IRS Publication 15-T ("Percentage Method Tables for Automated Payroll Systems") and
 * the SSA wage base announcement, and register it in the static block below.
 * Nothing else in the application needs to change.
 */
public final class TaxTables {

    /** One row of an annual percentage-method table: tax = baseTax + rate x (wage - over). */
    public record Bracket(BigDecimal over, BigDecimal baseTax, BigDecimal rate) {
    }

    public record Year(
            int year,
            BigDecimal socialSecurityRate,
            BigDecimal socialSecurityWageBase,
            BigDecimal medicareRate,
            BigDecimal additionalMedicareRate,
            BigDecimal additionalMedicareThreshold,
            BigDecimal futaRate,
            BigDecimal futaWageBase,
            /** Worksheet 1A line 1g when Step 2 is NOT checked: married filing jointly. */
            BigDecimal w4AdjustmentJoint,
            /** Worksheet 1A line 1g when Step 2 is NOT checked: every other filing status. */
            BigDecimal w4AdjustmentOther,
            Map<FilingStatus, List<Bracket>> standardSchedules,
            Map<FilingStatus, List<Bracket>> multipleJobsSchedules) {

        public List<Bracket> schedule(FilingStatus status, boolean multipleJobs) {
            return (multipleJobs ? multipleJobsSchedules : standardSchedules).get(status);
        }
    }

    private static final NavigableMap<Integer, Year> YEARS = new TreeMap<>();

    static {
        YEARS.put(2026, year2026());
    }

    private TaxTables() {
    }

    /**
     * Returns the tables for the given year. If that year has not been loaded yet, the most
     * recent earlier year is used (callers should check {@link #hasYear(int)} and warn the user).
     */
    public static Year forYear(int year) {
        Map.Entry<Integer, Year> entry = YEARS.floorEntry(year);
        if (entry == null) {
            entry = YEARS.firstEntry();
        }
        return entry.getValue();
    }

    public static boolean hasYear(int year) {
        return YEARS.containsKey(year);
    }

    public static int latestYear() {
        return YEARS.lastKey();
    }

    // Source: IRS Publication 15-T (2026), section 1, "2026 Percentage Method Tables for
    // Automated Payroll Systems"; SSA 2026 contribution and benefit base ($184,500).
    private static Year year2026() {
        Map<FilingStatus, List<Bracket>> standard = new EnumMap<>(FilingStatus.class);
        standard.put(FilingStatus.MARRIED_JOINTLY, List.of(
                b("0", "0.00", "0"),
                b("19300", "0.00", "0.10"),
                b("44100", "2480.00", "0.12"),
                b("120100", "11600.00", "0.22"),
                b("230700", "35932.00", "0.24"),
                b("422850", "82048.00", "0.32"),
                b("531750", "116896.00", "0.35"),
                b("788000", "206583.50", "0.37")));
        standard.put(FilingStatus.SINGLE_OR_MFS, List.of(
                b("0", "0.00", "0"),
                b("7500", "0.00", "0.10"),
                b("19900", "1240.00", "0.12"),
                b("57900", "5800.00", "0.22"),
                b("113200", "17966.00", "0.24"),
                b("209275", "41024.00", "0.32"),
                b("263725", "58448.00", "0.35"),
                b("648100", "192979.25", "0.37")));
        standard.put(FilingStatus.HEAD_OF_HOUSEHOLD, List.of(
                b("0", "0.00", "0"),
                b("15550", "0.00", "0.10"),
                b("33250", "1770.00", "0.12"),
                b("83000", "7740.00", "0.22"),
                b("121250", "16155.00", "0.24"),
                b("217300", "39207.00", "0.32"),
                b("271750", "56631.00", "0.35"),
                b("656150", "191171.00", "0.37")));

        Map<FilingStatus, List<Bracket>> multipleJobs = new EnumMap<>(FilingStatus.class);
        multipleJobs.put(FilingStatus.MARRIED_JOINTLY, List.of(
                b("0", "0.00", "0"),
                b("16100", "0.00", "0.10"),
                b("28500", "1240.00", "0.12"),
                b("66500", "5800.00", "0.22"),
                b("121800", "17966.00", "0.24"),
                b("217875", "41024.00", "0.32"),
                b("272325", "58448.00", "0.35"),
                b("400450", "103291.75", "0.37")));
        multipleJobs.put(FilingStatus.SINGLE_OR_MFS, List.of(
                b("0", "0.00", "0"),
                b("8050", "0.00", "0.10"),
                b("14250", "620.00", "0.12"),
                b("33250", "2900.00", "0.22"),
                b("60900", "8983.00", "0.24"),
                b("108938", "20512.00", "0.32"),
                b("136163", "29224.00", "0.35"),
                b("328350", "96489.63", "0.37")));
        multipleJobs.put(FilingStatus.HEAD_OF_HOUSEHOLD, List.of(
                b("0", "0.00", "0"),
                b("12075", "0.00", "0.10"),
                b("20925", "885.00", "0.12"),
                b("45800", "3870.00", "0.22"),
                b("64925", "8077.50", "0.24"),
                b("112950", "19603.50", "0.32"),
                b("140175", "28315.50", "0.35"),
                b("332375", "95585.50", "0.37")));

        return new Year(
                2026,
                new BigDecimal("0.062"),
                new BigDecimal("184500"),
                new BigDecimal("0.0145"),
                new BigDecimal("0.009"),
                new BigDecimal("200000"),
                new BigDecimal("0.006"),
                new BigDecimal("7000"),
                new BigDecimal("12900"),
                new BigDecimal("8600"),
                standard,
                multipleJobs);
    }

    private static Bracket b(String over, String baseTax, String rate) {
        return new Bracket(new BigDecimal(over), new BigDecimal(baseTax), new BigDecimal(rate));
    }
}
