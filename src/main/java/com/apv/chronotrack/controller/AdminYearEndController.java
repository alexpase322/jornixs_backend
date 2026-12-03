package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.Nec1099PdfRequest;
import com.apv.chronotrack.DTO.Nec1099ReportDto;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.Form1099PdfService;
import com.apv.chronotrack.service.Form1099Service;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Year-end statements for 1099 contractors. The W-2 for employees lives with the rest of the
 * W-2 payroll forms in {@link AdminPayrollController}.
 */
@RestController
@RequestMapping("/api/admin/year-end")
@RequiredArgsConstructor
public class AdminYearEndController {

    private final Form1099Service formService;
    private final Form1099PdfService pdfService;

    @GetMapping("/1099-nec")
    public ResponseEntity<Nec1099ReportDto> nec1099Report(@RequestParam int year, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(formService.report(admin, year));
    }

    /** A POST because the amounts confirmed on screen travel in the body; nothing is saved. */
    @PostMapping("/1099-nec/pdf")
    public ResponseEntity<byte[]> nec1099Pdf(@Valid @RequestBody Nec1099PdfRequest request, @AuthenticationPrincipal User admin) {
        String name = request.getWorkerId() != null
                ? "form-1099-nec-" + request.getYear() + "-" + request.getWorkerId() + ".pdf"
                : "forms-1099-nec-" + request.getYear() + ".pdf";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdfService.necPdf(admin, request));
    }
}
