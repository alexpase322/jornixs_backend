package com.apv.chronotrack.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/platform/companies/{id}/view-as")
@RequiredArgsConstructor
public class PlatformViewAsController {

    private final ViewAsService viewAsService;

    @PostMapping
    public ViewAsService.View open(@PathVariable Long id, @RequestBody PlatformReason.Body body,
                                   @AuthenticationPrincipal PlatformPrincipal owner) {
        return viewAsService.open(owner, id, body.reason());
    }
}
