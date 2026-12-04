package com.apv.chronotrack.platform;

import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Which company a payment or an event of Stripe is of: the one with that Stripe customer, else the
 * one with an administrator of that e-mail.
 */
public final class PlatformPayers {

    public record Payer(Long companyId, String companyName) {
    }

    private final Map<String, Payer> byCustomer = new HashMap<>();
    private final Map<String, Payer> byEmail = new HashMap<>();

    public PlatformPayers(Collection<PlatformCompanyQueries.Base> companies, Collection<PlatformCompanyQueries.AdminEmail> adminEmails) {
        Map<Long, Payer> byId = new HashMap<>();
        companies.forEach(company -> {
            Payer payer = new Payer(company.id(), company.name());
            byId.put(company.id(), payer);
            if (company.stripeCustomerId() != null) {
                byCustomer.putIfAbsent(company.stripeCustomerId(), payer);
            }
        });
        adminEmails.forEach(admin -> {
            if (byId.containsKey(admin.companyId())) {
                byEmail.putIfAbsent(admin.email(), byId.get(admin.companyId()));
            }
        });
    }

    public Optional<Payer> find(String stripeCustomerId, String email) {
        Payer payer = stripeCustomerId == null ? null : byCustomer.get(stripeCustomerId);
        if (payer == null && email != null) {
            payer = byEmail.get(email.toLowerCase(Locale.ROOT));
        }
        return Optional.ofNullable(payer);
    }
}
