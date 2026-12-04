package com.apv.chronotrack.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** On PostgreSQL itself it was tried by hand: nothing here starts one. */
class SubscriptionStatusConstraintTest {

    private static SubscriptionStatusConstraint on(DataSource dataSource) {
        return new SubscriptionStatusConstraint(new JdbcTemplate(dataSource), new DataSourceTransactionManager(dataSource), "PUBLIC");
    }

    @Test
    @DisplayName("A constraint refuses a status when it does not name it")
    void refusesSome() {
        assertTrue(SubscriptionStatusConstraint.refusesSome("CHECK (((subscription_status)::text = ANY ((ARRAY['ACTIVE'::character varying, "
                + "'CANCELED'::character varying, 'TRIAL'::character varying])::text[])))"));
        // 'ACTIVE' inside 'INACTIVE' is not 'ACTIVE'
        assertTrue(SubscriptionStatusConstraint.refusesSome("CHECK (subscription_status IN ('INACTIVE', 'CANCELED', 'PAST_DUE', 'TRIALING'))"));
        assertFalse(SubscriptionStatusConstraint.refusesSome("CHECK (((subscription_status)::text = ANY ((ARRAY['ACTIVE'::character varying, "
                + "'INACTIVE'::character varying, 'CANCELED'::character varying, 'PAST_DUE'::character varying, 'TRIALING'::character varying])::text[])))"));
    }

    @Test
    @DisplayName("Other databases are left alone")
    void otherDatabase() {
        DriverManagerDataSource h2 = new DriverManagerDataSource("jdbc:h2:mem:constraint;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(h2);
        jdbc.execute("CREATE TABLE companies (subscription_status VARCHAR(20), "
                + "CONSTRAINT companies_subscription_status_check CHECK (subscription_status IN ('ACTIVE')))");
        on(h2).afterSingletonsInstantiated();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints "
                + "WHERE constraint_name = 'COMPANIES_SUBSCRIPTION_STATUS_CHECK'", Integer.class));
    }

    @Test
    @DisplayName("Whatever fails, the server starts")
    void neverStops() throws SQLException {
        DataSource broken = mock(DataSource.class);
        when(broken.getConnection()).thenThrow(new SQLException("down"));
        assertDoesNotThrow(() -> on(broken).afterSingletonsInstantiated());
        DataSource odd = mock(DataSource.class);
        when(odd.getConnection()).thenReturn(mock(Connection.class));
        assertDoesNotThrow(() -> on(odd).afterSingletonsInstantiated());
    }
}
