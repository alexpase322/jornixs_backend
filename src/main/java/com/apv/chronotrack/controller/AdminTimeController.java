package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.LinkedPhoneDto;
import com.apv.chronotrack.DTO.TimeAlertDto;
import com.apv.chronotrack.DTO.TimeZoneDto;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.CompanyTimeZoneService;
import com.apv.chronotrack.service.ScanDeviceService;
import com.apv.chronotrack.service.TimeAlertService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Time records from the administrator's side: the time zone, what needs attention, and linked phones. */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminTimeController {

    private final CompanyTimeZoneService timeZoneService;
    private final TimeAlertService alertService;
    private final ScanDeviceService deviceService;

    @GetMapping("/company/time-zone")
    public ResponseEntity<TimeZoneDto> getTimeZone(@AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(timeZoneService.get(admin));
    }

    @PutMapping("/company/time-zone")
    public ResponseEntity<TimeZoneDto> setTimeZone(@RequestBody TimeZoneDto request, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(timeZoneService.set(admin, request));
    }

    @GetMapping("/time-alerts")
    public ResponseEntity<List<TimeAlertDto>> alerts(@AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(alertService.listOpen(admin));
    }

    @PostMapping("/time-alerts/{id}/resolve")
    public ResponseEntity<Void> resolve(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        alertService.resolve(admin, id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/workers/{id}/phones")
    public ResponseEntity<List<LinkedPhoneDto>> phones(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(deviceService.list(admin, id));
    }

    @DeleteMapping("/workers/{id}/phones")
    public ResponseEntity<Void> signOutPhones(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        deviceService.signOutAll(admin, id);
        return ResponseEntity.noContent().build();
    }
}
