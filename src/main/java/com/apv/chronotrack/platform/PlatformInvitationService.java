package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.RegistrationInvitation;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.RegistrationInvitationRepository;
import com.apv.chronotrack.service.InvitationService;
import com.apv.chronotrack.service.PlanCatalog;
import com.apv.chronotrack.service.StripeErrors;
import com.apv.chronotrack.service.StripeGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Companies that were invited and have not registered, and who pays without having been invited. */
@Service
@RequiredArgsConstructor
public class PlatformInvitationService {

    /** How long an invitation lasts: tells when the old ones, which have no date, were sent. */
    private static final int DAYS = 7;

    private final RegistrationInvitationRepository invitationRepository;
    private final CompanyRepository companyRepository;
    private final PlatformUserQueries userQueries;
    private final InvitationService invitationService;
    private final StripeGateway stripeGateway;
    private final PlatformAuditService auditService;
    private final Clock clock;

    /** @param emailInUse somebody has this e-mail, so it cannot register */
    public record Row(Long id, String email, String planName, String priceId, LocalDateTime createdAt, LocalDateTime expiresAt, boolean expired,
                      boolean paid, LocalDate freeAccessUntil, boolean emailInUse) {
    }

    public record NewInvitation(String email, String priceId, LocalDate freeAccessUntil, String reason) {
    }

    public record Unlinked(String customerId, String email, String subscriptionId, String status, String planName, String priceId,
                           LocalDateTime createdAt) {
    }

    public record UnlinkedList(boolean available, String error, List<Unlinked> items) {
    }

    /** Newest first. The link itself is never shown. */
    @Transactional(readOnly = true)
    public List<Row> list() {
        LocalDateTime now = PlatformTime.now(clock);
        List<RegistrationInvitation> invitations = invitationRepository.findAll();
        Set<String> inUse = invitations.isEmpty() ? Set.of() // the list of a query cannot be empty
                : userQueries.emailsInUse(invitations.stream().map(invitation -> PlatformAdmins.normalize(invitation.getEmail())).toList());
        return invitations.stream().map(invitation -> row(invitation, now, inUse))
                .sorted(Comparator.comparing(Row::createdAt).thenComparing(Row::id).reversed()).toList();
    }

    private static Row row(RegistrationInvitation invitation, LocalDateTime now, Set<String> inUse) {
        LocalDateTime expires = PlatformTime.fromServer(invitation.getExpiryDate());
        LocalDateTime created = invitation.getCreatedAt() != null ? invitation.getCreatedAt() : expires.minusDays(DAYS);
        return new Row(invitation.getId(), invitation.getEmail(), PlanCatalog.nameOf(invitation.getPlanId()), invitation.getPlanId(),
                created, expires, expires.isBefore(now), isPaid(invitation), invitation.getFreeAccessUntil(),
                inUse.contains(PlatformAdmins.normalize(invitation.getEmail())));
    }

    private static boolean isPaid(RegistrationInvitation invitation) {
        return invitation.getStripeSubscriptionId() != null;
    }

    // --- Actions ---

    /** A company that does not pay for a while. */
    @Transactional
    public void invite(PlatformPrincipal owner, NewInvitation typed) {
        String why = PlatformReason.require(typed.reason());
        String email = PlatformUserService.requireEmail(typed.email());
        PlanCatalog.Plan plan = requirePlan(typed.priceId());
        PlatformCompanyService.requireFreeAccessDay(typed.freeAccessUntil(), PlatformTime.now(clock).toLocalDate());
        requireNotInUse(email);
        if (!invitationRepository.findByEmailForUpdate(email).isEmpty()) {
            throw alreadyInvited();
        }
        try {
            invitationService.createAndSendFreeInvitation(email, plan.priceId(), typed.freeAccessUntil());
        } catch (DataIntegrityViolationException e) {
            throw alreadyInvited(); // somebody else did it at the same time
        }
        auditService.record(owner.email(), PlatformAuditService.COMPANY_INVITED, null, email, why,
                plan.name() + ", free until " + typed.freeAccessUntil());
    }

    @Transactional
    public void resend(PlatformPrincipal owner, Long invitationId, String reason) {
        String why = PlatformReason.require(reason);
        RegistrationInvitation invitation = locked(invitationId);
        requireNotInUse(invitation.getEmail());
        invitationService.renewAndSend(invitation);
        auditService.record(owner.email(), PlatformAuditService.COMPANY_INVITATION_RESENT, null, invitation.getEmail(), why, null);
    }

    @Transactional
    public void cancel(PlatformPrincipal owner, Long invitationId, String reason) {
        String why = PlatformReason.require(reason);
        RegistrationInvitation invitation = locked(invitationId);
        if (isPaid(invitation)) {
            throw new ApiException(HttpStatus.CONFLICT, "PAID_INVITATION",
                    "They subscribed and pay for it, so they must be able to register. Their subscription is canceled in Stripe.");
        }
        invitationRepository.delete(invitation);
        auditService.record(owner.email(), PlatformAuditService.COMPANY_INVITATION_CANCELED, null, invitation.getEmail(), why,
                PlanCatalog.nameOf(invitation.getPlanId()) + ", free until " + invitation.getFreeAccessUntil());
    }

    // --- Paid without account ---

    /** Not in a transaction: Stripe may take seconds to answer. */
    public UnlinkedList unlinked() {
        List<StripeGateway.Subscription> running;
        try {
            running = StripeErrors.call(stripeGateway::runningSubscriptions);
        } catch (ApiException e) {
            return new UnlinkedList(false, e.getMessage(), List.of());
        }
        Set<String> known = new HashSet<>(companyRepository.findStripeCustomerIds());
        known.addAll(invitationRepository.findStripeCustomerIds());
        return new UnlinkedList(true, null, running.stream().filter(subscription -> !known.contains(subscription.customerId()))
                .sorted(Comparator.comparing(StripeGateway.Subscription::createdAt, Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                .map(subscription -> new Unlinked(subscription.customerId(), subscription.email(), subscription.id(), subscription.status(),
                        PlanCatalog.nameOf(subscription.priceId()), subscription.priceId(), subscription.createdAt())).toList());
    }

    /** The invitation they would have got when they subscribed. */
    @Transactional
    public void inviteUnlinked(PlatformPrincipal owner, String subscriptionId, String reason) {
        String why = PlatformReason.require(reason);
        String id = PlatformSubscriptionService.requireSubscriptionId(subscriptionId);
        StripeGateway.Subscription subscription = StripeErrors.call(() -> stripeGateway.subscription(id))
                .orElseThrow(PlatformSubscriptionService::notInStripe);
        if (!subscription.running()) {
            throw PlatformSubscriptionService.notRunning();
        }
        if (!companyRepository.findStripeLinks(subscription.customerId(), id).isEmpty()
                || invitationRepository.countByCustomer(subscription.customerId()) > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_LINKED", "This customer already has a company or an invitation.");
        }
        if (subscription.email() == null || subscription.email().isBlank()) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_EMAIL", "The customer has no e-mail in Stripe. Add it there first.");
        }
        if (PlanCatalog.find(subscription.priceId()).isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "UNKNOWN_PLAN",
                    "The price of this subscription is not one of the plans, so nobody could register with it.");
        }
        requireNotInUse(subscription.email());
        if (invitationRepository.findByEmailForUpdate(subscription.email()).stream().anyMatch(PlatformInvitationService::isPaid)) {
            throw alreadyInvited(); // with another subscription, which would be left without it
        }
        invitationService.createAndSendInvitation(subscription.email(), subscription.priceId(), subscription.customerId(), id);
        auditService.record(owner.email(), PlatformAuditService.COMPANY_INVITED, null, subscription.email(), why,
                PlanCatalog.nameOf(subscription.priceId()) + ", " + id);
    }

    static PlanCatalog.Plan requirePlan(String priceId) {
        return PlanCatalog.find(priceId)
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_PLAN", "Choose one of the plans."));
    }

    private void requireNotInUse(String email) {
        if (!userQueries.emailsInUse(List.of(PlatformAdmins.normalize(email))).isEmpty()) {
            throw PlatformUserService.emailInUse();
        }
    }

    /** Locked until the end: neither used nor paid meanwhile. */
    private RegistrationInvitation locked(Long invitationId) {
        return invitationRepository.findByIdForUpdate(invitationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Invitation not found."));
    }

    private static ApiException alreadyInvited() {
        return new ApiException(HttpStatus.CONFLICT, "ALREADY_INVITED", "This e-mail already has an invitation. Resend that one.");
    }
}
