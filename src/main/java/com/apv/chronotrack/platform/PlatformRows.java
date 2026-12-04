package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAudit;
import com.apv.chronotrack.repository.AuditLogRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;

/** Rows that more than one screen of the panel shows. */
public final class PlatformRows {

    private PlatformRows() {
    }

    public record PaymentRow(Long id, LocalDateTime date, BigDecimal amount, String currency, String status, String customerEmail,
                             String invoiceId, Long companyId, String companyName) {

        static PaymentRow of(PlatformPaymentQueries.Row payment, Optional<PlatformPayers.Payer> payer) {
            return new PaymentRow(payment.id(), payment.at(), money(payment.amount()), PlatformRows.currency(payment.currency()), payment.status(),
                    payment.customerEmail(), payment.invoiceId(), payer.map(PlatformPayers.Payer::companyId).orElse(null),
                    payer.map(PlatformPayers.Payer::companyName).orElse(null));
        }
    }

    public record AuditRow(Long id, LocalDateTime at, String actor, String action, Long companyId, String companyName, String target,
                           String reason, String details) {

        static AuditRow of(PlatformAudit entry) {
            return new AuditRow(entry.getId(), entry.getAt(), entry.getAdminEmail(), entry.getAction(), entry.getCompanyId(),
                    entry.getCompanyName(), entry.getTarget(), entry.getReason(), entry.getDetails());
        }

        static AuditRow of(AuditLogRepository.Row entry) {
            String target = entry.targetEntity() == null || entry.targetEntityId() == null ? entry.targetEntity()
                    : entry.targetEntity() + " #" + entry.targetEntityId();
            return new AuditRow(entry.id(), PlatformTime.fromServer(entry.timestamp()), entry.actor(), entry.action(), entry.companyId(),
                    entry.companyName(), target, null, entry.details());
        }
    }

    static BigDecimal money(Double amount) {
        return BigDecimal.valueOf(amount == null ? 0 : amount).setScale(2, RoundingMode.HALF_UP);
    }

    static String currency(String stored) {
        return stored == null ? "USD" : stored.toUpperCase(Locale.ROOT);
    }

    /** "COMPANY_SUSPENDED" as "Company suspended". */
    static String words(String code) {
        String text = code.toLowerCase(Locale.ROOT).replace('_', ' ');
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
