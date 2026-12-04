package com.apv.chronotrack.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/platform")
@RequiredArgsConstructor
public class PlatformSystemController {

    private final PlatformOverviewService overviewService;
    private final PlatformSystemService systemService;
    private final PlatformDataChecks dataChecks;

    @GetMapping("/overview")
    public PlatformOverviewService.Overview overview() {
        return overviewService.overview();
    }

    @GetMapping("/audit")
    public PlatformPage<PlatformRows.AuditRow> audit(@RequestParam(required = false) String source, @RequestParam(required = false) Long companyId,
                                                     @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                                     @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return systemService.audit(source, companyId, from, to, page, size);
    }

    @GetMapping("/health")
    public PlatformSystemService.Health health() {
        return systemService.health();
    }

    @PostMapping("/health/test-email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendTestEmail(@AuthenticationPrincipal PlatformPrincipal owner) {
        systemService.sendTestEmail(owner);
    }

    @GetMapping("/data-checks")
    public List<PlatformDataChecks.Check> dataChecks() {
        return dataChecks.run();
    }
}
