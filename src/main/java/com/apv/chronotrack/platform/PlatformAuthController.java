package com.apv.chronotrack.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Signing in to the platform panel. The paths without a session are in {@link PlatformSecurityConfig}. */
@RestController
@RequestMapping("/api/platform/auth")
@RequiredArgsConstructor
public class PlatformAuthController {

    private final PlatformAuthService authService;

    // Never log these: they have secrets

    public record Login(String email, String password) {
    }

    public record Setup(String challenge) {
    }

    public record Verify(String challenge, String code) {
    }

    public record PasswordLink(String email) {
    }

    public record PasswordReset(String token, String newPassword) {
    }

    public record Code(String code) {
    }

    @PostMapping("/login")
    public PlatformAuthService.LoginAnswer login(@RequestBody Login body) {
        return authService.login(body.email(), body.password());
    }

    @PostMapping("/totp/setup")
    public PlatformAuthService.SetupAnswer setup(@RequestBody Setup body) {
        return authService.setup(body.challenge());
    }

    @PostMapping("/totp/verify")
    public PlatformAuthService.SignedIn verify(@RequestBody Verify body) {
        return authService.verify(body.challenge(), body.code());
    }

    @PostMapping("/password/request")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void requestPassword(@RequestBody PasswordLink body) {
        authService.requestPassword(body.email());
    }

    @PostMapping("/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@RequestBody PasswordReset body) {
        authService.resetPassword(body.token(), body.newPassword());
    }

    @GetMapping("/me")
    public PlatformAuthService.Me me(@AuthenticationPrincipal PlatformPrincipal owner) {
        return authService.me(owner);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal PlatformPrincipal owner) {
        authService.logout(owner);
    }

    @GetMapping("/sessions")
    public List<PlatformAuthService.SessionRow> sessions(@AuthenticationPrincipal PlatformPrincipal owner) {
        return authService.sessions(owner);
    }

    @DeleteMapping("/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void closeSession(@PathVariable long id, @AuthenticationPrincipal PlatformPrincipal owner) {
        authService.closeSession(owner, id);
    }

    @PostMapping("/recovery-codes")
    public PlatformAuthService.NewRecoveryCodes newRecoveryCodes(@RequestBody Code body, @AuthenticationPrincipal PlatformPrincipal owner) {
        return authService.newRecoveryCodes(owner, body.code());
    }

    @PostMapping("/totp/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetTotp(@RequestBody Code body, @AuthenticationPrincipal PlatformPrincipal owner) {
        authService.resetTotp(owner, body.code());
    }
}
