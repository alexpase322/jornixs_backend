package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.Form940Dto;
import com.apv.chronotrack.DTO.Form941Dto;
import com.apv.chronotrack.DTO.PayrollRunDto;
import com.apv.chronotrack.DTO.PayrollRunRequest;
import com.apv.chronotrack.DTO.PayrollSettingsDto;
import com.apv.chronotrack.DTO.W2ReportDto;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.PayrollFormsService;
import com.apv.chronotrack.service.PayrollPdfService;
import com.apv.chronotrack.service.PayrollService;
import com.apv.chronotrack.service.W4Service;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/** W-2 payroll for administrators: settings, payroll runs, pay stubs and tax forms. */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminPayrollController {

    private final PayrollService payrollService;
    private final PayrollFormsService formsService;
    private final PayrollPdfService pdfService;
    private final W4Service w4Service;

    // --- Settings ---

    @GetMapping("/payroll/settings")
    public ResponseEntity<PayrollSettingsDto> getSettings(@AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(payrollService.getSettings(admin));
    }

    @PutMapping("/payroll/settings")
    public ResponseEntity<PayrollSettingsDto> updateSettings(@Valid @RequestBody PayrollSettingsDto request,
                                                             @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(payrollService.updateSettings(admin, request));
    }

    // --- Payroll runs ---

    @PostMapping("/payroll/runs/preview")
    public ResponseEntity<PayrollRunDto> preview(@Valid @RequestBody PayrollRunRequest request,
                                                 @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(payrollService.preview(admin, request));
    }

    @PostMapping("/payroll/runs")
    public ResponseEntity<PayrollRunDto> finalizeRun(@Valid @RequestBody PayrollRunRequest request,
                                                     @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(payrollService.finalizeRun(admin, request));
    }

    @GetMapping("/payroll/runs")
    public ResponseEntity<List<PayrollRunDto>> listRuns(@AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(payrollService.listRuns(admin));
    }

    @GetMapping("/payroll/runs/{runId}")
    public ResponseEntity<PayrollRunDto> getRun(@PathVariable Long runId, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(payrollService.getRun(admin, runId));
    }

    @DeleteMapping("/payroll/runs/{runId}")
    public ResponseEntity<Void> deleteRun(@PathVariable Long runId, @AuthenticationPrincipal User admin) {
        payrollService.deleteRun(admin, runId);
        return ResponseEntity.noContent().build();
    }

    // --- Pay stubs ---

    @GetMapping("/payroll/runs/{runId}/paystubs/pdf")
    public ResponseEntity<byte[]> runPayStubs(@PathVariable Long runId, @AuthenticationPrincipal User admin) {
        return pdf(pdfService.runPayStubsPdf(admin, runId), "pay-stubs-" + runId + ".pdf");
    }

    @GetMapping("/payroll/paystubs/{stubId}/pdf")
    public ResponseEntity<byte[]> payStub(@PathVariable Long stubId, @AuthenticationPrincipal User admin) {
        return pdf(pdfService.payStubPdf(admin, stubId), "pay-stub-" + stubId + ".pdf");
    }

    // --- Form 941 (quarterly) ---

    @GetMapping("/payroll/forms/941")
    public ResponseEntity<Form941Dto> form941(@RequestParam int year, @RequestParam int quarter,
                                              @RequestParam(required = false) BigDecimal deposits,
                                              @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(formsService.form941(admin, year, quarter, deposits));
    }

    @GetMapping("/payroll/forms/941/pdf")
    public ResponseEntity<byte[]> form941Pdf(@RequestParam int year, @RequestParam int quarter,
                                             @RequestParam(required = false) BigDecimal deposits,
                                             @AuthenticationPrincipal User admin) {
        return pdf(pdfService.form941Pdf(admin, year, quarter, deposits), "form-941-" + year + "-Q" + quarter + ".pdf");
    }

    // --- Form 940 (annual FUTA) ---

    @GetMapping("/payroll/forms/940")
    public ResponseEntity<Form940Dto> form940(@RequestParam int year,
                                              @RequestParam(required = false) BigDecimal deposits,
                                              @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(formsService.form940(admin, year, deposits));
    }

    @GetMapping("/payroll/forms/940/pdf")
    public ResponseEntity<byte[]> form940Pdf(@RequestParam int year,
                                             @RequestParam(required = false) BigDecimal deposits,
                                             @AuthenticationPrincipal User admin) {
        return pdf(pdfService.form940Pdf(admin, year, deposits), "form-940-" + year + ".pdf");
    }

    // --- Forms W-2 / W-3 (annual) ---

    @GetMapping("/payroll/forms/w2")
    public ResponseEntity<W2ReportDto> w2Report(@RequestParam int year, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(formsService.w2Report(admin, year));
    }

    @GetMapping("/payroll/forms/w2/pdf")
    public ResponseEntity<byte[]> w2Pdf(@RequestParam int year,
                                        @RequestParam(required = false) Long workerId,
                                        @AuthenticationPrincipal User admin) {
        String name = workerId != null ? "form-w2-" + year + "-" + workerId + ".pdf" : "forms-w2-" + year + ".pdf";
        return pdf(pdfService.w2Pdf(admin, year, workerId), name);
    }

    @GetMapping("/payroll/forms/w3/pdf")
    public ResponseEntity<byte[]> w3Totals(@RequestParam int year, @AuthenticationPrincipal User admin) {
        return pdf(pdfService.w3TotalsPdf(admin, year), "w3-totals-" + year + ".pdf");
    }

    // --- Form W-4 of an employee ---

    @GetMapping("/workers/{workerId}/w4")
    public ResponseEntity<W4Data> getW4(@PathVariable Long workerId, @AuthenticationPrincipal User admin) {
        W4Data w4 = w4Service.getForWorker(workerId, admin);
        return w4 != null ? ResponseEntity.ok(w4) : ResponseEntity.noContent().build();
    }

    @PutMapping("/workers/{workerId}/w4")
    public ResponseEntity<W4Data> updateW4(@PathVariable Long workerId, @Valid @RequestBody W4Data request,
                                           @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(w4Service.updateForWorker(workerId, request, admin));
    }

    @GetMapping("/workers/{workerId}/w4/pdf")
    public ResponseEntity<byte[]> w4Pdf(@PathVariable Long workerId, @AuthenticationPrincipal User admin) {
        return pdf(pdfService.w4PdfForWorker(workerId, admin), "form-w4-" + workerId + ".pdf");
    }

    private static ResponseEntity<byte[]> pdf(byte[] content, String fileName) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + fileName)
                .contentType(MediaType.APPLICATION_PDF)
                .body(content);
    }
}
