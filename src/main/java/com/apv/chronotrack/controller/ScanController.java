package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.LoginRequest;
import com.apv.chronotrack.DTO.ScanPageDto;
import com.apv.chronotrack.DTO.ScanRequests;
import com.apv.chronotrack.DTO.ScanResultDto;
import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.service.ScanDeviceService;
import com.apv.chronotrack.service.ScanLoginService;
import com.apv.chronotrack.service.ScanService;
import com.apv.chronotrack.utils.JwtService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * Scanned signs. Public path: the worker is known by the phone's own cookie, which reaches the
 * browser through the website's /scan-api proxy and is good for nothing else.
 */
@RestController
@RequestMapping("/api/scan")
@RequiredArgsConstructor
public class ScanController {

    private static final String COOKIE = "jx_scan";
    private static final String COOKIE_PATH = "/scan-api";
    private static final String HEADER = "X-Jornixs-Scan";

    private final ScanService scanService;
    private final ScanDeviceService deviceService;
    private final ScanLoginService loginService;
    private final JwtService jwtService;

    /** Runs before every request here. Another site cannot send the header without a refused preflight. */
    @ModelAttribute
    public void prepare(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod()) && !"1".equals(request.getHeader(HEADER))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied.");
        }
    }

    @GetMapping("/{token}")
    public ScanPageDto view(@PathVariable String token, @CookieValue(name = COOKIE, required = false) String credential) {
        return scanService.view(token, credential);
    }

    @PostMapping("/{token}/sign-in")
    public ScanPageDto signIn(@PathVariable String token, @RequestBody LoginRequest login,
                              @CookieValue(name = COOKIE, required = false) String credential,
                              @RequestHeader(name = HttpHeaders.USER_AGENT, required = false) String userAgent,
                              HttpServletResponse response) {
        scanService.view(token, null); // an unknown sign is answered before the password is looked at
        User worker = loginService.authenticate(login.getEmail(), login.getPassword());
        return remember(scanService.link(token, worker.getId(), null, credential, label(userAgent)), response);
    }

    @PostMapping("/{token}/link")
    public ScanPageDto link(@PathVariable String token, @AuthenticationPrincipal User worker,
                            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                            @CookieValue(name = COOKIE, required = false) String credential,
                            @RequestHeader(name = HttpHeaders.USER_AGENT, required = false) String userAgent,
                            HttpServletResponse response) {
        if (worker == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "NOT_LINKED", "Sign in to record your time.");
        }
        // Authenticated, so the header has a valid token
        Instant sessionStart = jwtService.extractClaim(authorization.substring("Bearer ".length()), Claims::getIssuedAt).toInstant();
        return remember(scanService.link(token, worker.getId(), LocalDateTime.ofInstant(sessionStart, ZoneOffset.UTC),
                credential, label(userAgent)), response);
    }

    @PostMapping("/{token}/scan")
    public ScanResultDto scan(@PathVariable String token, @RequestBody ScanRequests.Scan request,
                              @CookieValue(name = COOKIE, required = false) String credential, HttpServletResponse response) {
        return answer(scanService.scan(token, credential, request), credential, response);
    }

    @PostMapping("/{token}/punch")
    public ScanResultDto punch(@PathVariable String token, @RequestBody ScanRequests.Punch request,
                               @CookieValue(name = COOKIE, required = false) String credential, HttpServletResponse response) {
        return answer(scanService.punch(token, credential, request), credential, response);
    }

    @PostMapping("/{token}/fix")
    public ScanResultDto fix(@PathVariable String token, @RequestBody ScanRequests.Fix request,
                             @CookieValue(name = COOKIE, required = false) String credential, HttpServletResponse response) {
        return answer(scanService.fix(token, credential, request), credential, response);
    }

    @PostMapping("/{token}/location")
    public ResponseEntity<Void> location(@PathVariable String token, @RequestBody ScanRequests.Location request,
                                         @CookieValue(name = COOKIE, required = false) String credential) {
        scanService.location(token, credential, request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/sign-out")
    public ResponseEntity<Void> signOut(@CookieValue(name = COOKIE, required = false) String credential, HttpServletResponse response) {
        deviceService.signOut(credential);
        setCookie(response, "", Duration.ZERO);
        return ResponseEntity.noContent().build();
    }

    /** Anything else here is not logged with its path, which has the sign's token. */
    @RequestMapping("/**")
    public void notFound() {
        throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found.");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    public ResponseEntity<Map<String, String>> badBody() {
        return ResponseEntity.badRequest().body(Map.of("message", "The request is not valid.", "code", "INVALID_REQUEST"));
    }

    private ScanPageDto remember(ScanService.Linked linked, HttpServletResponse response) {
        setCookie(response, linked.credential(), ScanDeviceService.LIFETIME);
        return linked.page();
    }

    private ScanResultDto answer(ScanService.Answer answer, String credential, HttpServletResponse response) {
        setCookie(response, credential, ScanDeviceService.LIFETIME); // renewed on each use
        if (answer.result() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "STATE_CHANGED", "Your time changed in the meantime. Scan the sign again.");
        }
        return answer.result();
    }

    private static void setCookie(HttpServletResponse response, String value, Duration maxAge) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build()
                .toString());
    }

    /** A name an administrator recognizes, such as "iPhone (Safari)". */
    static String label(String userAgent) {
        String agent = userAgent != null ? userAgent : "";
        String device = agent.contains("iPhone") ? "iPhone"
                : agent.contains("iPad") ? "iPad"
                : agent.contains("Android") ? "Android"
                : agent.contains("Windows") ? "Windows"
                : agent.contains("Macintosh") ? "Mac"
                : "Other device";
        String browser = agent.contains("Edg") ? "Edge"
                : agent.contains("SamsungBrowser") ? "Samsung Internet"
                : agent.contains("CriOS") || agent.contains("Chrome") ? "Chrome"
                : agent.contains("FxiOS") || agent.contains("Firefox") ? "Firefox"
                : agent.contains("Safari") ? "Safari"
                : null;
        return browser != null ? device + " (" + browser + ")" : device;
    }
}
