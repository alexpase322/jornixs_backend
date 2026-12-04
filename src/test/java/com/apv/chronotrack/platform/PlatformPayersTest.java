package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.SubscriptionStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PlatformPayersTest {

    private final PlatformPayers payers = new PlatformPayers(List.of(company(1L, "cus_1"), company(2L, null)), List.of(
            new PlatformCompanyQueries.AdminEmail(1L, "one@example.test"), new PlatformCompanyQueries.AdminEmail(2L, "two@example.test"),
            new PlatformCompanyQueries.AdminEmail(9L, "elsewhere@example.test")));

    private static PlatformCompanyQueries.Base company(Long id, String customerId) {
        return new PlatformCompanyQueries.Base(id, "Company " + id, null, null, SubscriptionStatus.ACTIVE, customerId, null, null, null, null, null, null);
    }

    private Optional<Long> find(String customerId, String email) {
        return payers.find(customerId, email).map(PlatformPayers.Payer::companyId);
    }

    @Test
    void theStripeCustomerComesBeforeTheEmail() {
        assertEquals(Optional.of(1L), find("cus_1", null));
        assertEquals(Optional.of(1L), find("cus_1", "two@example.test"));
    }

    @Test
    void theEmailOfAnAdministratorInAnyCase() {
        assertEquals(Optional.of(2L), find(null, "Two@Example.test"));
        assertEquals(Optional.of(2L), find("cus_of_nobody", "two@example.test"));
    }

    @Test
    void nobody() {
        assertEquals(Optional.empty(), find(null, null));
        assertEquals(Optional.empty(), find("cus_x", "nobody@example.test"));
        assertEquals(Optional.empty(), find(null, "elsewhere@example.test"));
    }
}
