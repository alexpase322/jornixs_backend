package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.PayAdjustmentDto;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.PayAdjustmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/** Other income and deductions for 1099 contractors, shown in the payroll reports. */
@RestController
@RequestMapping("/api/admin/pay-adjustments")
@RequiredArgsConstructor
public class AdminPayAdjustmentController {

    private final PayAdjustmentService adjustmentService;

    @GetMapping
    public ResponseEntity<List<PayAdjustmentDto>> list(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Long workerId,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(adjustmentService.list(admin, startDate, endDate, workerId));
    }

    @PostMapping
    public ResponseEntity<PayAdjustmentDto> create(@Valid @RequestBody PayAdjustmentDto request, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(adjustmentService.create(admin, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        adjustmentService.delete(admin, id);
        return ResponseEntity.noContent().build();
    }
}
