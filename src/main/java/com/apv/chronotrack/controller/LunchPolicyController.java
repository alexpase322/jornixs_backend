package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.LunchPolicyDto;
import com.apv.chronotrack.DTO.LunchSettingsDto;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.LunchPolicyService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The company's lunch rule. Administrators set it; workers can read the rule in force so the
 * hours on their timesheet are no surprise.
 */
@RestController
@RequiredArgsConstructor
public class LunchPolicyController {

    private final LunchPolicyService lunchPolicyService;

    @GetMapping("/api/admin/lunch-policy")
    public ResponseEntity<LunchSettingsDto> getSettings(@AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(lunchPolicyService.getSettings(admin));
    }

    @PostMapping("/api/admin/lunch-policy")
    public ResponseEntity<LunchSettingsDto> setPolicy(@Valid @RequestBody LunchPolicyDto request,
                                                      @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(lunchPolicyService.setPolicy(admin, request));
    }

    /** The rule in force today, or an empty body when the company has none. */
    @GetMapping("/api/worker/lunch-policy")
    public ResponseEntity<LunchPolicyDto> currentForWorker(@AuthenticationPrincipal User worker) {
        return ResponseEntity.ok(lunchPolicyService.getSettings(worker).getCurrent());
    }
}
