package com.apv.chronotrack.platform;

import com.apv.chronotrack.auth.AuthService;
import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.RegistrationInvitationRepository;
import com.apv.chronotrack.service.PlanCatalog;
import com.apv.chronotrack.service.StripeErrors;
import com.apv.chronotrack.service.StripeGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The subscription of a company, as Stripe has it. Each action is one transaction: the company is
 * locked and the audit written before Stripe is told, so if any of that fails nothing is left half done.
 */
@Service
@RequiredArgsConstructor
public class PlatformSubscriptionService {

    private static final int INVOICES = 12;
    private static final int LONGEST_TRIAL_DAYS = 60;
    private static final String TRIALING = "trialing";
    private static final Pattern SUBSCRIPTION_ID = Pattern.compile("sub_[A-Za-z0-9_]{1,200}");
    private static final String NOT_IN_STRIPE = "Stripe has no subscription with that id.";

    private final CompanyRepository companyRepository;
    private final PlatformCompanyQueries queries;
    private final RegistrationInvitationRepository invitationRepository;
    private final AuthService authService;
    private final StripeGateway stripeGateway;
    private final PlatformAuditService auditService;
    private final TransactionTemplate transaction;
    private final Clock clock;

    /**
     * @param linked    the company has its ids of Stripe
     * @param available Stripe answered
     */
    public record View(boolean linked, boolean available, String error, String status, String planName, String priceId, String interval,
                       BigDecimal amount, String currency, LocalDateTime currentPeriodEnd, LocalDateTime trialEnd, boolean cancelAtPeriodEnd,
                       String dashboardUrl, List<StripeGateway.Invoice> invoices) {

        private static View notAvailable(boolean linked, String error, String dashboardUrl) {
            return new View(linked, false, error, null, null, null, null, null, null, null, null, false, dashboardUrl, List.of());
        }
    }

    /** Not in a transaction: Stripe may take seconds to answer. */
    public View view(Long companyId) {
        PlatformCompanyQueries.Base company = queries.companies(companyId, companyId).stream().findFirst()
                .orElseThrow(PlatformCompanyService::notFound);
        if (!company.linkedToStripe()) {
            return View.notAvailable(false, null, null);
        }
        String subscriptionId = company.stripeSubscriptionId();
        try {
            Optional<StripeGateway.Subscription> subscription = StripeErrors.call(() -> stripeGateway.subscription(subscriptionId));
            return subscription.isEmpty() ? View.notAvailable(true, NOT_IN_STRIPE, null)
                    : view(subscription.get(), StripeErrors.call(() -> stripeGateway.invoices(subscriptionId, INVOICES)), null);
        } catch (ApiException e) {
            return View.notAvailable(true, e.getMessage(), dashboardUrl(subscriptionId, true));
        }
    }

    /** After an action: what it did is shown even if the invoices cannot be read. */
    private View view(StripeGateway.Subscription subscription) {
        try {
            return view(subscription, StripeErrors.call(() -> stripeGateway.invoices(subscription.id(), INVOICES)), null);
        } catch (ApiException e) {
            return view(subscription, List.of(), "The invoices could not be read. " + e.getMessage());
        }
    }

    private static View view(StripeGateway.Subscription subscription, List<StripeGateway.Invoice> invoices, String error) {
        return new View(true, true, error, subscription.status(), PlanCatalog.nameOf(subscription.priceId()), subscription.priceId(),
                subscription.interval(), subscription.amount(), subscription.currency(), subscription.currentPeriodEnd(), subscription.trialEnd(),
                subscription.cancelAtPeriodEnd(), dashboardUrl(subscription.id(), subscription.liveMode()), invoices);
    }

    private static String dashboardUrl(String subscriptionId, boolean liveMode) {
        return "https://dashboard.stripe.com/" + (liveMode ? "" : "test/") + "subscriptions/" + subscriptionId;
    }

    // --- Actions ---

    /** Stripe is right. Nothing is changed there. */
    public View sync(PlatformPrincipal owner, Long companyId) {
        return act(companyId, company -> {
            StripeGateway.Subscription subscription = subscriptionOf(company);
            record(owner, PlatformAuditService.SUBSCRIPTION_SYNCED, company, null, stateChange(company, subscription));
            return subscription;
        });
    }

    public View changePlan(PlatformPrincipal owner, Long companyId, String priceId, String reason) {
        String why = PlatformReason.require(reason);
        PlanCatalog.Plan plan = PlatformInvitationService.requirePlan(priceId);
        return act(companyId, company -> {
            StripeGateway.Subscription before = runningSubscriptionOf(company);
            if (plan.priceId().equals(before.priceId())) {
                throw PlatformCompanyService.noChange("The subscription already has this plan.");
            }
            record(owner, PlatformAuditService.PLAN_CHANGED, company, why, describe(before.priceId()) + " -> " + describe(plan.priceId()));
            return StripeErrors.call(() -> stripeGateway.changePlan(before.id(), before.itemId(), plan.priceId()));
        });
    }

    /** It ends with its period. */
    public View cancel(PlatformPrincipal owner, Long companyId, String reason) {
        return setCancel(owner, companyId, reason, true);
    }

    /** Before it ends. */
    public View resume(PlatformPrincipal owner, Long companyId, String reason) {
        return setCancel(owner, companyId, reason, false);
    }

    private View setCancel(PlatformPrincipal owner, Long companyId, String reason, boolean cancel) {
        String why = PlatformReason.require(reason);
        return act(companyId, company -> {
            StripeGateway.Subscription before = runningSubscriptionOf(company);
            if (before.cancelAtPeriodEnd() == cancel) {
                throw PlatformCompanyService.noChange(cancel ? "The subscription already ends with its period." : "The subscription is not being canceled.");
            }
            record(owner, cancel ? PlatformAuditService.SUBSCRIPTION_CANCELED : PlatformAuditService.SUBSCRIPTION_RESUMED, company, why,
                    before.currentPeriodEnd() == null ? null : (cancel ? "It ends on " : "It was to end on ") + before.currentPeriodEnd().toLocalDate());
            return StripeErrors.call(() -> stripeGateway.setCancelAtPeriodEnd(before.id(), cancel));
        });
    }

    /** @param until the last day of the trial, UTC */
    public View extendTrial(PlatformPrincipal owner, Long companyId, LocalDate until, String reason) {
        String why = PlatformReason.require(reason);
        LocalDate today = PlatformTime.now(clock).toLocalDate();
        if (until == null || !until.isAfter(today) || until.isAfter(today.plusDays(LONGEST_TRIAL_DAYS))) {
            throw invalidDate("Choose a day after today, at most " + LONGEST_TRIAL_DAYS + " days from now.");
        }
        return act(companyId, company -> {
            StripeGateway.Subscription before = runningSubscriptionOf(company);
            if (!TRIALING.equals(before.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "NOT_TRIALING", "The subscription is not on trial.");
            }
            LocalDate ends = before.trialEnd() == null ? null : before.trialEnd().toLocalDate();
            if (ends != null && !until.isAfter(ends)) {
                throw invalidDate("The trial already lasts until " + ends + ". Choose a later day.");
            }
            record(owner, PlatformAuditService.TRIAL_EXTENDED, company, why, ends + " -> " + until);
            return StripeErrors.call(() -> stripeGateway.setTrialEnd(before.id(), until.atTime(LocalTime.of(23, 59, 59)).toInstant(ZoneOffset.UTC)));
        });
    }

    /** The company takes the plan and the status of that subscription. The one it had is not touched in Stripe. */
    public View link(PlatformPrincipal owner, Long companyId, String subscriptionId, String reason) {
        String why = PlatformReason.require(reason);
        String id = requireSubscriptionId(subscriptionId);
        return act(companyId, company -> {
            StripeGateway.Subscription subscription = StripeErrors.call(() -> stripeGateway.subscription(id))
                    .orElseThrow(PlatformSubscriptionService::notInStripe);
            companyRepository.findStripeLinks(subscription.customerId(), id).stream()
                    .filter(link -> !link.companyId().equals(companyId)).findFirst().ifPresent(link -> {
                        throw new ApiException(HttpStatus.CONFLICT, "SUBSCRIPTION_IN_USE",
                                "This subscription, or its customer in Stripe, is of " + link.companyName() + ".");
                    });
            if (id.equals(company.getStripeSubscriptionId()) && Objects.equals(subscription.customerId(), company.getStripeCustomerId())) {
                throw PlatformCompanyService.noChange("The company already has this subscription. Sync it instead.");
            }
            StringBuilder details = new StringBuilder(Objects.requireNonNullElse(company.getStripeSubscriptionId(), "None") + " -> " + id);
            details.append('\n').append(stateChange(company, subscription));
            // Nobody else may register with what this company has now
            for (RegistrationInvitation invitation : invitationRepository.findBySubscription(id)) {
                details.append("\nIts invitation to ").append(invitation.getEmail()).append(" was removed");
                invitationRepository.delete(invitation);
            }
            company.setStripeSubscriptionId(id);
            company.setStripeCustomerId(subscription.customerId());
            record(owner, PlatformAuditService.SUBSCRIPTION_LINKED, company, why, details.toString());
            return subscription;
        });
    }

    /** @param action answers what the subscription is after it */
    private View act(Long companyId, Function<Company, StripeGateway.Subscription> action) {
        StripeGateway.Subscription after = transaction.execute(status -> {
            // Locked until the end: an event of Stripe about this waits for it
            Company company = companyRepository.findByIdForUpdate(companyId).orElseThrow(PlatformCompanyService::notFound);
            StripeGateway.Subscription subscription = action.apply(company);
            authService.updateSubscriptionStatus(company, subscription.status(), subscription.priceId());
            return subscription;
        });
        return view(after);
    }

    private StripeGateway.Subscription subscriptionOf(Company company) {
        if (company.getStripeSubscriptionId() == null || company.getStripeCustomerId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_LINKED", "This company has no Stripe subscription linked.");
        }
        return StripeErrors.call(() -> stripeGateway.subscription(company.getStripeSubscriptionId()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_GATEWAY, "STRIPE_ERROR", NOT_IN_STRIPE));
    }

    private StripeGateway.Subscription runningSubscriptionOf(Company company) {
        StripeGateway.Subscription subscription = subscriptionOf(company);
        if (!subscription.running()) {
            throw notRunning();
        }
        return subscription;
    }

    static String requireSubscriptionId(String typed) {
        String id = typed == null ? "" : typed.trim();
        if (!SUBSCRIPTION_ID.matcher(id).matches()) {
            throw PlatformPage.invalid("Write the id of a subscription, like sub_1AbC.");
        }
        return id;
    }

    static ApiException notInStripe() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", NOT_IN_STRIPE);
    }

    static ApiException notRunning() {
        return new ApiException(HttpStatus.CONFLICT, "NOT_RUNNING", "The subscription is not running.");
    }

    private static ApiException invalidDate(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DATE", message);
    }

    private void record(PlatformPrincipal owner, String action, Company company, String reason, String details) {
        auditService.record(owner.email(), action, company, company.getStripeSubscriptionId(), reason, details);
    }

    private static String stateChange(Company company, StripeGateway.Subscription subscription) {
        return company.getSubscriptionStatus() + ", " + describe(company.getPlanPriceId()) + " -> "
                + subscription.status() + ", " + describe(subscription.priceId());
    }

    private static String describe(String priceId) {
        return PlanCatalog.find(priceId).map(plan -> plan.name() + " (" + plan.interval() + ")")
                .orElse(priceId == null ? "unknown plan" : "unknown plan " + priceId);
    }
}
