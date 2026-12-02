package com.apv.chronotrack.models;

/** How often the company pays its W-2 employees. Periods per year follow IRS Pub. 15-T, Table 3. */
public enum PayFrequency {
    WEEKLY(52),
    BIWEEKLY(26),
    SEMIMONTHLY(24),
    MONTHLY(12);

    private final int periodsPerYear;

    PayFrequency(int periodsPerYear) {
        this.periodsPerYear = periodsPerYear;
    }

    public int getPeriodsPerYear() {
        return periodsPerYear;
    }
}
