package com.apv.chronotrack.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** Every action answers the subscription as it is after it. */
@RestController
@RequestMapping("/api/platform/companies/{id}/subscription")
@RequiredArgsConstructor
public class PlatformSubscriptionController {

    private final PlatformSubscriptionService subscriptionService;

    public record NewPlan(String priceId, String reason) {
    }

    public record NewTrial(LocalDate until, String reason) {
    }

    public record Link(String subscriptionId, String reason) {
    }

    @GetMapping
    public PlatformSubscriptionService.View view(@PathVariable Long id) {
        return subscriptionService.view(id);
    }

    @PostMapping("/sync")
    public PlatformSubscriptionService.View sync(@PathVariable Long id, @AuthenticationPrincipal PlatformPrincipal owner) {
        return subscriptionService.sync(owner, id);
    }

    @PostMapping("/change-plan")
    public PlatformSubscriptionService.View changePlan(@PathVariable Long id, @RequestBody NewPlan body,
                                                       @AuthenticationPrincipal PlatformPrincipal owner) {
        return subscriptionService.changePlan(owner, id, body.priceId(), body.reason());
    }

    @PostMapping("/cancel")
    public PlatformSubscriptionService.View cancel(@PathVariable Long id, @RequestBody PlatformReason.Body body,
                                                   @AuthenticationPrincipal PlatformPrincipal owner) {
        return subscriptionService.cancel(owner, id, body.reason());
    }

    @PostMapping("/resume")
    public PlatformSubscriptionService.View resume(@PathVariable Long id, @RequestBody PlatformReason.Body body,
                                                   @AuthenticationPrincipal PlatformPrincipal owner) {
        return subscriptionService.resume(owner, id, body.reason());
    }

    @PostMapping("/extend-trial")
    public PlatformSubscriptionService.View extendTrial(@PathVariable Long id, @RequestBody NewTrial body,
                                                        @AuthenticationPrincipal PlatformPrincipal owner) {
        return subscriptionService.extendTrial(owner, id, body.until(), body.reason());
    }

    @PostMapping("/link")
    public PlatformSubscriptionService.View link(@PathVariable Long id, @RequestBody Link body, @AuthenticationPrincipal PlatformPrincipal owner) {
        return subscriptionService.link(owner, id, body.subscriptionId(), body.reason());
    }
}
