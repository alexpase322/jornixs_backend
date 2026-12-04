package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAudit;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.repository.AuditLogRepository;
import com.apv.chronotrack.repository.PlatformAuditRepository;
import com.apv.chronotrack.repository.RegistrationInvitationRepository;
import com.apv.chronotrack.repository.StripeEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** The first screen of the panel: figures of the whole platform, and what needs the owner. */
@Service
@RequiredArgsConstructor
public class PlatformOverviewService {

    private static final String CACHE_KEY = "overview";
    private static final int MONTHS = 12;
    private static final int RECENT = 20;
    private static final Duration SILENT_AFTER = Duration.ofDays(14);
    private static final Duration STILL_USED = Duration.ofDays(7);
    private static final Duration FAILED_PAYMENTS = Duration.ofDays(30);
    private static final Duration TRIAL = Duration.ofDays(14);
    private static final Duration TRIAL_WARNING = Duration.ofDays(3);
    /** What companies do is too much to show here, except this. */
    private static final List<String> COMPANY_ACTIONS = List.of("PAYROLL_FINALIZED", "PAYROLL_DELETED", "WORKER_INVITED");
    private static final BigDecimal NOTHING = new BigDecimal("0.00");
    private static final String USD = "USD";

    private final PlatformCompanies companies;
    private final PlatformCompanyQueries companyQueries;
    private final PlatformPaymentQueries paymentQueries;
    private final StripeEventRepository stripeEventRepository;
    private final RegistrationInvitationRepository invitationRepository;
    private final PlatformAuditRepository platformAuditRepository;
    private final AuditLogRepository auditLogRepository;
    private final PlatformCache cache;
    private final Clock clock;

    public record Companies(long total, long active, long trialing, long pastDue, long canceled, long inactive, long suspended, long freeAccess) {
    }

    public record People(long workers, long activeWorkers, long invitedWorkers, long administrators) {
    }

    public record Week(long punches, long workersPunching, long companiesPunching) {
    }

    /** @param failedThisMonth number of invoices; the amounts are USD */
    public record Money(BigDecimal estimatedMrr, long unknownPlan, BigDecimal paidThisMonth, BigDecimal paidLastMonth, long failedThisMonth) {
    }

    public record Signups(String month, long count) {
    }

    public record Revenue(String month, BigDecimal amount) {
    }

    public record Attention(String code, String severity, String title, String detail, Long companyId, String link) {
    }

    public record Recent(LocalDateTime at, String kind, String title, Long companyId, String companyName) {
    }

    public record Overview(Companies companies, People people, Week week, Money money, List<Signups> signups, List<Revenue> revenue,
                           List<Attention> attention, List<Recent> recent) {
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        return cache.get(CACHE_KEY, this::load);
    }

    private Overview load() {
        LocalDateTime now = PlatformTime.now(clock);
        List<PlatformCompanies.Snapshot> all = companies.all();
        List<PlatformCompanies.Row> rows = all.stream().map(PlatformCompanies.Snapshot::row).toList();
        PlatformPayers payers = new PlatformPayers(all.stream().map(PlatformCompanies.Snapshot::base).toList(), companyQueries.adminEmails());
        YearMonth thisMonth = YearMonth.from(now);
        YearMonth firstMonth = thisMonth.minusMonths(MONTHS - 1);
        List<PlatformPaymentQueries.Month> payments = paymentQueries.months(firstMonth.atDay(1).atStartOfDay());

        return new Overview(
                companyFigures(all),
                new People(sum(rows, PlatformCompanies.Row::workersTotal), sum(rows, PlatformCompanies.Row::workersActive),
                        sum(rows, PlatformCompanies.Row::workersInvited), sum(rows, PlatformCompanies.Row::administrators)),
                new Week(sum(rows, PlatformCompanies.Row::weekPunches), sum(rows, PlatformCompanies.Row::weekWorkers),
                        rows.stream().filter(row -> row.weekPunches() > 0).count()),
                money(all, payments, thisMonth),
                signups(rows, firstMonth),
                months(firstMonth).map(month -> new Revenue(month.toString(), paid(payments, month))).toList(),
                attention(all, payers, now),
                recent(rows, payers));
    }

    private static long sum(List<PlatformCompanies.Row> rows, ToLongFunction<PlatformCompanies.Row> figure) {
        return rows.stream().mapToLong(figure).sum();
    }

    private static Companies companyFigures(List<PlatformCompanies.Snapshot> all) {
        return new Companies(all.size(), count(all, SubscriptionStatus.ACTIVE), count(all, SubscriptionStatus.TRIALING),
                count(all, SubscriptionStatus.PAST_DUE), count(all, SubscriptionStatus.CANCELED),
                count(all, SubscriptionStatus.INACTIVE) + count(all, null),
                all.stream().filter(PlatformCompanies.Snapshot::suspended).count(),
                all.stream().filter(PlatformCompanies.Snapshot::freeAccess).count());
    }

    private static long count(List<PlatformCompanies.Snapshot> all, SubscriptionStatus status) {
        return all.stream().filter(company -> company.status() == status).count();
    }

    private static Stream<YearMonth> months(YearMonth first) {
        return IntStream.range(0, MONTHS).mapToObj(first::plusMonths);
    }

    private static List<Signups> signups(List<PlatformCompanies.Row> rows, YearMonth first) {
        return months(first).map(month -> new Signups(month.toString(),
                rows.stream().filter(row -> row.createdAt() != null && YearMonth.from(row.createdAt()).equals(month)).count())).toList();
    }

    // --- Money ---

    private static Money money(List<PlatformCompanies.Snapshot> all, List<PlatformPaymentQueries.Month> payments, YearMonth thisMonth) {
        BigDecimal mrr = all.stream().map(company -> company.row().estimatedMonthly()).filter(Objects::nonNull).reduce(NOTHING, BigDecimal::add);
        long unknownPlan = all.stream().filter(company -> company.base().paying() && company.row().estimatedMonthly() == null).count();
        long failed = payments.stream().filter(month -> "failed".equals(month.status()) && monthOf(month).equals(thisMonth))
                .mapToLong(PlatformPaymentQueries.Month::count).sum();
        return new Money(mrr, unknownPlan, paid(payments, thisMonth), paid(payments, thisMonth.minusMonths(1)), failed);
    }

    private static YearMonth monthOf(PlatformPaymentQueries.Month payments) {
        return YearMonth.of(payments.year(), payments.month());
    }

    /** Other currencies are not added up. */
    private static BigDecimal paid(List<PlatformPaymentQueries.Month> payments, YearMonth which) {
        return payments.stream()
                .filter(month -> "succeeded".equals(month.status()) && USD.equals(PlatformRows.currency(month.currency())) && monthOf(month).equals(which))
                .map(month -> PlatformRows.money(month.amount()))
                .reduce(NOTHING, BigDecimal::add);
    }

    // --- Needs attention ---

    private List<Attention> attention(List<PlatformCompanies.Snapshot> all, PlatformPayers payers, LocalDateTime now) {
        List<Attention> items = new ArrayList<>();
        long failedEvents = stripeEventRepository.countByStatus(StripeEvent.FAILED);
        if (failedEvents > 0) {
            items.add(new Attention("STRIPE_EVENTS_FAILED", "danger", plural(failedEvents, "Stripe event") + " failed",
                    "What Stripe told us was not done here. Open it, see why and try again.", null, "/platform/billing?tab=events"));
        }
        failedPayments(payers, now, items);
        each(all, items, company -> company.status() == SubscriptionStatus.PAST_DUE && !company.suspended(), company -> item(company,
                "PAST_DUE", "danger", "past due", "Stripe could not charge the subscription. " + (company.freeAccess()
                        ? "Free access keeps it open." : "Nobody in it can sign in until it is paid.")));
        each(all, items, PlatformOverviewService::noAdministrator, company -> item(company,
                "NO_ADMIN", "danger", "no administrator can sign in", company.row().administrators() == 0
                        ? "It has no active administrator." : "It has no Stripe subscription linked and no free access."));
        expiredInvitations(now, items);
        each(all, items, company -> canceledButUsed(company, now), company -> item(company,
                "CANCELED_IN_USE", "warning", "canceled, but still used", lastPunch(company)));
        each(all, items, company -> company.row().overPlan(), company -> item(company,
                "OVER_PLAN", "warning", "over its plan", plural(company.row().workersTotal(), "worker") + "; "
                        + (company.row().plan() == null ? "no plan" : "the plan " + company.row().plan()) + " allows " + company.row().workerLimit() + "."));
        trials(all, now, items);
        each(all, items, company -> silent(company, now), company -> item(company,
                "NO_PUNCHES", "info", "nobody has punched in 14 days", lastPunch(company)));
        each(all, items, PlatformCompanies.Snapshot::suspended, company -> item(company,
                "SUSPENDED", "info", "suspended", "Since " + company.base().suspendedAt().toLocalDate() + "."));
        return items;
    }

    private static void each(List<PlatformCompanies.Snapshot> all, List<Attention> items, Predicate<PlatformCompanies.Snapshot> which,
                             Function<PlatformCompanies.Snapshot, Attention> item) {
        all.stream().filter(which).map(item).forEach(items::add);
    }

    private static Attention item(PlatformCompanies.Snapshot company, String code, String severity, String what, String detail) {
        return new Attention(code, severity, company.row().name() + ": " + what, detail, company.row().id(), null);
    }

    private static String lastPunch(PlatformCompanies.Snapshot company) {
        LocalDateTime last = company.row().lastPunchAt();
        return last == null ? "Nobody has punched yet." : "The last punch was on " + last.toLocalDate() + ".";
    }

    /** Because of the account or because of Stripe ids that were never saved; a subscription that ended has its own item. */
    private static boolean noAdministrator(PlatformCompanies.Snapshot company) {
        boolean neverLinked = !company.open() && !company.base().linkedToStripe();
        return !company.suspended() && (company.row().administrators() == 0 || neverLinked);
    }

    private static boolean canceledButUsed(PlatformCompanies.Snapshot company, LocalDateTime now) {
        LocalDateTime last = company.row().lastPunchAt();
        return company.status() == SubscriptionStatus.CANCELED && !company.freeAccess() && last != null && last.isAfter(now.minus(STILL_USED));
    }

    private static boolean silent(PlatformCompanies.Snapshot company, LocalDateTime now) {
        LocalDateTime limit = now.minus(SILENT_AFTER);
        LocalDateTime created = company.row().createdAt();
        LocalDateTime last = company.row().lastPunchAt();
        return company.open() && !company.suspended() && (created == null || created.isBefore(limit)) && (last == null || last.isBefore(limit));
    }

    /** One item for each company, however many of its payments failed. */
    private void failedPayments(PlatformPayers payers, LocalDateTime now, List<Attention> items) {
        Map<Object, List<PlatformPaymentQueries.Row>> byPayer = new LinkedHashMap<>();
        for (PlatformPaymentQueries.Row payment : paymentQueries.failedNotPaid(now.minus(FAILED_PAYMENTS))) {
            Object key = payers.find(payment.stripeCustomerId(), payment.customerEmail())
                    .<Object>map(PlatformPayers.Payer::companyId).orElse(String.valueOf(payment.customerEmail()));
            byPayer.computeIfAbsent(key, first -> new ArrayList<>()).add(payment);
        }
        byPayer.values().forEach(payments -> {
            PlatformPaymentQueries.Row last = payments.get(0);
            Optional<PlatformPayers.Payer> payer = payers.find(last.stripeCustomerId(), last.customerEmail());
            String who = payer.map(PlatformPayers.Payer::companyName).orElse(last.customerEmail() == null ? "Unknown customer" : last.customerEmail());
            items.add(new Attention("PAYMENT_FAILED", "danger",
                    who + ": " + (payments.size() == 1 ? "a payment failed" : payments.size() + " payments failed"),
                    amount(last) + " on " + last.at().toLocalDate() + ", and not paid since.",
                    payer.map(PlatformPayers.Payer::companyId).orElse(null), payer.isPresent() ? null : "/platform/billing?tab=payments"));
        });
    }

    private void expiredInvitations(LocalDateTime now, List<Attention> items) {
        LocalDateTime stored = PlatformTime.toServer(now);
        long paid = invitationRepository.countExpiredPaid(stored);
        long free = invitationRepository.countByExpiryDateBefore(stored) - paid;
        if (paid > 0) {
            items.add(new Attention("INVITATIONS_EXPIRED", "danger", plural(paid, "paid invitation") + " expired",
                    "They subscribed and never registered: their link is not valid any more. Send it again.", null, "/platform/billing?tab=invitations"));
        }
        if (free > 0) {
            items.add(new Attention("INVITATIONS_EXPIRED", "warning", plural(free, "free invitation") + " expired",
                    "The link is not valid any more. Send it again, or cancel it.", null, "/platform/billing?tab=invitations"));
        }
    }

    /** Only with what is known here: Stripe is not asked, so an extended trial is not known. */
    private void trials(List<PlatformCompanies.Snapshot> all, LocalDateTime now, List<Attention> items) {
        Map<String, LocalDateTime> starts = new HashMap<>();
        paymentQueries.trialStarts(now.minus(TRIAL).minus(TRIAL)).forEach(start -> starts.put(start.stripeCustomerId(), start.date()));
        for (PlatformCompanies.Snapshot company : all) {
            LocalDateTime start = starts.getOrDefault(company.base().stripeCustomerId(), company.row().createdAt());
            if (company.status() != SubscriptionStatus.TRIALING || start == null) {
                continue;
            }
            LocalDateTime end = start.plus(TRIAL);
            if (!end.isBefore(now) && !end.isAfter(now.plus(TRIAL_WARNING))) {
                items.add(item(company, "TRIAL_ENDING", "info", "the trial ends soon",
                        "Around " + end.toLocalDate() + ". Its subscription has the exact date."));
            }
        }
    }

    private static String plural(long count, String what) {
        return count + " " + what + (count == 1 ? "" : "s");
    }

    private static String amount(PlatformPaymentQueries.Row payment) {
        String currency = PlatformRows.currency(payment.currency());
        String amount = PlatformRows.money(payment.amount()).toPlainString();
        return USD.equals(currency) ? "$" + amount : amount + " " + currency;
    }

    // --- Recent activity ---

    private List<Recent> recent(List<PlatformCompanies.Row> rows, PlatformPayers payers) {
        List<Recent> recent = new ArrayList<>();
        rows.stream().filter(row -> row.createdAt() != null)
                .forEach(row -> recent.add(new Recent(row.createdAt(), "COMPANY_REGISTERED", "New company", row.id(), row.name())));
        paymentQueries.latest(PageRequest.of(0, RECENT)).forEach(payment -> recent.add(recentPayment(payment, payers)));
        for (PlatformAudit entry : platformAuditRepository.findTop20ByCompanyIdIsNotNullOrderByAtDescIdDesc()) {
            recent.add(new Recent(entry.getAt(), "PLATFORM", PlatformRows.words(entry.getAction()) + " by " + entry.getAdminEmail(),
                    entry.getCompanyId(), entry.getCompanyName()));
        }
        for (AuditLogRepository.Row entry : auditLogRepository.latest(COMPANY_ACTIONS, PageRequest.of(0, RECENT))) {
            recent.add(new Recent(PlatformTime.fromServer(entry.timestamp()), "COMPANY", PlatformRows.words(entry.action()),
                    entry.companyId(), entry.companyName()));
        }
        return recent.stream().sorted(Comparator.comparing(Recent::at).reversed()).limit(RECENT).toList();
    }

    private static Recent recentPayment(PlatformPaymentQueries.Row payment, PlatformPayers payers) {
        Optional<PlatformPayers.Payer> payer = payers.find(payment.stripeCustomerId(), payment.customerEmail());
        boolean failed = "failed".equals(payment.status());
        boolean trial = "trial_started".equals(payment.status());
        String title = trial ? "Trial started" : amount(payment) + (failed ? " not paid" : " paid");
        // The company is shown next to it; a customer with no company is named here
        String from = payer.isPresent() || payment.customerEmail() == null ? "" : " (" + payment.customerEmail() + ")";
        return new Recent(payment.at(), trial ? "TRIAL_STARTED" : failed ? "PAYMENT_FAILED" : "PAYMENT", title + from,
                payer.map(PlatformPayers.Payer::companyId).orElse(null), payer.map(PlatformPayers.Payer::companyName).orElse(null));
    }
}
