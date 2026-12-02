package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.PayStubDto;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.PayrollPdfService;
import com.apv.chronotrack.service.PayrollService;
import com.apv.chronotrack.service.W4Service;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** What a W-2 employee can see and do about their own pay: pay stubs and Form W-4. */
@RestController
@RequestMapping("/api/worker/payroll")
@RequiredArgsConstructor
public class WorkerPayrollController {

    private final PayrollService payrollService;
    private final PayrollPdfService pdfService;
    private final W4Service w4Service;

    @GetMapping("/paystubs")
    public ResponseEntity<List<PayStubDto>> myPayStubs(@AuthenticationPrincipal User worker) {
        return ResponseEntity.ok(payrollService.listOwnStubs(worker));
    }

    @GetMapping("/paystubs/{stubId}/pdf")
    public ResponseEntity<byte[]> myPayStubPdf(@PathVariable Long stubId, @AuthenticationPrincipal User worker) {
        return pdf(pdfService.payStubPdf(worker, stubId), "pay-stub-" + stubId + ".pdf");
    }

    @GetMapping("/w4")
    public ResponseEntity<W4Data> myW4(@AuthenticationPrincipal User worker) {
        W4Data w4 = w4Service.getOwn(worker);
        return w4 != null ? ResponseEntity.ok(w4) : ResponseEntity.noContent().build();
    }

    @PutMapping("/w4")
    public ResponseEntity<W4Data> updateMyW4(@Valid @RequestBody W4Data request, @AuthenticationPrincipal User worker) {
        return ResponseEntity.ok(w4Service.updateOwn(worker, request));
    }

    @GetMapping("/w4/pdf")
    public ResponseEntity<byte[]> myW4Pdf(@AuthenticationPrincipal User worker) {
        return pdf(pdfService.ownW4Pdf(worker), "form-w4.pdf");
    }

    private static ResponseEntity<byte[]> pdf(byte[] content, String fileName) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + fileName)
                .contentType(MediaType.APPLICATION_PDF)
                .body(content);
    }
}
