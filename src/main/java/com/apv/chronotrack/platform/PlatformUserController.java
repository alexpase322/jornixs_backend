package com.apv.chronotrack.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/platform/users")
@RequiredArgsConstructor
public class PlatformUserController {

    private final PlatformUserService userService;

    public record NewEmail(String email, String reason) {
    }

    /** In the body, so that names and e-mails are not written in any access log. */
    @PostMapping("/search")
    public PlatformPage<PlatformUserService.Row> search(@RequestBody PlatformUserService.Search body) {
        return userService.search(body);
    }

    @PostMapping("/{id}/password-reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendPasswordReset(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        userService.sendPasswordReset(owner, id, body.reason());
    }

    @PostMapping("/{id}/activate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void activate(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        userService.activate(owner, id, body.reason());
    }

    @PostMapping("/{id}/deactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deactivate(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        userService.deactivate(owner, id, body.reason());
    }

    @PostMapping("/{id}/sign-out-phones")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signOutPhones(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        userService.signOutPhones(owner, id, body.reason());
    }

    @PostMapping("/{id}/resend-invitation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resendInvitation(@PathVariable Long id, @RequestBody PlatformReason.Body body, @AuthenticationPrincipal PlatformPrincipal owner) {
        userService.resendInvitation(owner, id, body.reason());
    }

    @PutMapping("/{id}/email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeEmail(@PathVariable Long id, @RequestBody NewEmail body, @AuthenticationPrincipal PlatformPrincipal owner) {
        userService.changeEmail(owner, id, body.email(), body.reason());
    }
}
