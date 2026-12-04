package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.WorkplaceSignDto;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.ScanSignFileService;
import com.apv.chronotrack.service.ScanSignService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The scan sign of a workplace: its link, its QR code and the printable poster. */
@RestController
@RequestMapping("/api/admin/work-locations/{id}/sign")
@RequiredArgsConstructor
public class ScanSignController {

    private final ScanSignService signService;
    private final ScanSignFileService fileService;

    @GetMapping
    public ResponseEntity<WorkplaceSignDto> get(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(signService.get(admin, id));
    }

    @PostMapping
    public ResponseEntity<WorkplaceSignDto> create(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(signService.create(admin, id));
    }

    @PostMapping("/replace")
    public ResponseEntity<WorkplaceSignDto> replace(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(signService.replace(admin, id));
    }

    @GetMapping("/qr")
    public ResponseEntity<byte[]> qr(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .body(fileService.qrPng(signService.poster(admin, id).url()));
    }

    @GetMapping("/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable Long id, @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=scan-sign-" + id + ".pdf")
                .contentType(MediaType.APPLICATION_PDF)
                .body(fileService.posterPdf(signService.poster(admin, id)));
    }
}
