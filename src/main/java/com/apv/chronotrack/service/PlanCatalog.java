package com.apv.chronotrack.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** The plans Jornixs sells: Stripe price ids, names, prices in USD and worker limits. */
public final class PlanCatalog {

    public static final String MONTH = "month";
    public static final String YEAR = "year";

    /** @param workerLimit null when the plan has no limit */
    public record Plan(String priceId, String name, String interval, BigDecimal amount, Integer workerLimit) {

        /** What the plan brings in per month. */
        public BigDecimal monthlyAmount() {
            return YEAR.equals(interval) ? amount.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP) : amount;
        }
    }

    private static final Map<String, Plan> PLANS = new LinkedHashMap<>();

    static {
        // 1 to 10 workers
        add("price_1SIeqOLfOYfy0olvCdtPv8oZ", "Entrepreneur", MONTH, "19.00", 10);
        add("price_1SagiALfOYfy0olvfnnDY34o", "Entrepreneur", YEAR, "160.00", 10);
        // 11 to 50 workers
        add("price_1SIesCLfOYfy0olvCw9ZgZur", "Growth", MONTH, "49.00", 50);
        add("price_1SagsQLfOYfy0olvhHkTYtn4", "Growth", YEAR, "380.00", 50);
        // 51 workers or more
        add("price_1SIesyLfOYfy0olvhi1gFeFz", "Corporate", MONTH, "99.00", null);
        add("price_1SaguNLfOYfy0olvwJPuazCO", "Corporate", YEAR, "710.00", null);
    }

    private PlanCatalog() {
    }

    private static void add(String priceId, String name, String interval, String amount, Integer workerLimit) {
        PLANS.put(priceId, new Plan(priceId, name, interval, new BigDecimal(amount), workerLimit));
    }

    public static Collection<Plan> all() {
        return Collections.unmodifiableCollection(PLANS.values());
    }

    public static Optional<Plan> find(String priceId) {
        return Optional.ofNullable(PLANS.get(priceId));
    }

    /** Plan name for a Stripe price id, or null when the price id is not one of the known plans. */
    public static String nameOf(String priceId) {
        return find(priceId).map(Plan::name).orElse(null);
    }

    /** Workers a plan allows, by its name. Some old companies have the name in Spanish. */
    public static int workerLimit(String planName) {
        if (planName == null) {
            return 0;
        }
        return switch (planName) {
            case "Emprendedor", "Entrepreneur" -> 10;
            case "Crecimiento", "Growth" -> 50;
            case "Corporativo", "Corporate" -> Integer.MAX_VALUE;
            default -> 0; // an unknown plan allows no workers
        };
    }
}
