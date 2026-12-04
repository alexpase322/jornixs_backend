package com.apv.chronotrack.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/platform")
@RequiredArgsConstructor
public class PlatformBillingController {

    private final PlatformBillingService billingService;
    private final PlatformInvitationService invitationService;

    public record UnlinkedInvitation(String subscriptionId, String reason) {
    }

    // --- Invitations ---

    @GetMapping("/invitations")
    public List<PlatformInvitationService.Row> invitations() {
        return invitationService.list();
    }

    @PostMapping("/invitations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void invite(@RequestBody PlatformInvitationService.NewInvitation body, @AuthenticationPrincipal PlatformPrincipal owner) {
        invitationService.invite(owner, body);
    }

    @PostMapping("/invitations/{id}/resend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resendInvitation(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        invitationService.resend(owner, id, body.reason());
    }

    @PostMapping("/invitations/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelInvitation(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        invitationService.cancel(owner, id, body.reason());
    }

    // --- Paid without account ---

    @GetMapping("/stripe/unlinked")
    public PlatformInvitationService.UnlinkedList unlinked() {
        return invitationService.unlinked();
    }

    @PostMapping("/stripe/unlinked/invite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void inviteUnlinked(@RequestBody UnlinkedInvitation body, @AuthenticationPrincipal PlatformPrincipal owner) {
        invitationService.inviteUnlinked(owner, body.subscriptionId(), body.reason());
    }

    // --- Payments and events ---

    @GetMapping("/payments")
    public PlatformBillingService.Payments payments(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                                    @RequestParam(required = false) String status, @RequestParam(required = false) Long companyId,
                                                    @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return billingService.payments(from, to, status, companyId, page, size);
    }

    @GetMapping("/stripe-events")
    public PlatformPage<PlatformBillingService.EventRow> events(@RequestParam(required = false) String status,
                                                                @RequestParam(required = false) Integer page,
                                                                @RequestParam(required = false) Integer size) {
        return billingService.events(status, page, size);
    }

    @PostMapping("/stripe-events/{id}/retry")
    public PlatformBillingService.EventRow retryEvent(@PathVariable Long id, @AuthenticationPrincipal PlatformPrincipal owner) {
        return billingService.retry(owner, id);
    }
}
