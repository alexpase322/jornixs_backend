package com.apv.chronotrack.utils;

import com.apv.chronotrack.models.SubscriptionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;

/**
 * A database made by the first version only lets companies be ACTIVE, CANCELED or TRIAL, and Hibernate
 * never changes a check that exists. It is dropped here, before the first request. The enum is the check.
 */
@Component
public class SubscriptionStatusConstraint implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionStatusConstraint.class);
    private static final String NAME = "companies_subscription_status_check";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final String table;

    private record Found(String table, String definition) {
    }

    public SubscriptionStatusConstraint(JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                                        @Value("${spring.jpa.properties.hibernate.default_schema:}") String schema) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.table = schema.isBlank() ? "companies" : schema + ".companies";
    }

    /** A problem here must not keep the whole application from starting. */
    @Override
    public void afterSingletonsInstantiated() {
        try {
            if ("PostgreSQL".equals(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName()))) {
                transaction.executeWithoutResult(status -> dropIfOld());
            }
        } catch (Exception e) {
            log.error("Could not check {}. See docs/sql/check-subscription-status-constraint.sql: {}", NAME, e.getMessage());
        }
    }

    private void dropIfOld() {
        jdbc.execute("SET LOCAL lock_timeout = '3s'");
        // to_regclass reads the name as SQL does, and regclass::text writes it quoted as SQL needs it
        jdbc.query("SELECT c.conrelid::regclass::text, pg_get_constraintdef(c.oid) FROM pg_constraint c "
                        + "WHERE c.conrelid = to_regclass(?) AND c.conname = ? AND c.contype = 'c'",
                (row, number) -> new Found(row.getString(1), row.getString(2)), table, NAME).forEach(found -> {
            if (refusesSome(found.definition())) {
                jdbc.execute("ALTER TABLE " + found.table() + " DROP CONSTRAINT IF EXISTS " + NAME);
                log.warn("Dropped {} of {}, which refused some statuses: {}", NAME, found.table(), found.definition());
            }
        });
    }

    static boolean refusesSome(String definition) {
        return !Arrays.stream(SubscriptionStatus.values()).allMatch(status -> definition.contains("'" + status.name() + "'"));
    }
}
