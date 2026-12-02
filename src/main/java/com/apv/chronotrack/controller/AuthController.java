package com.apv.chronotrack.controller;

import com.apv.chronotrack.DTO.*;
import com.apv.chronotrack.auth.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    // Endpoint público para que el empleado complete su registro
    @PostMapping("/complete-registration")
    public ResponseEntity<AuthResponse> completeRegistration(@Valid @RequestBody RegistrationCompletionRequest request) {
        return ResponseEntity.ok(authService.completeRegistration(request));
    }

    // Public: lets the registration screen know whether to ask for a W-9 or a W-4
    @GetMapping("/registration-info")
    public ResponseEntity<RegistrationInfoDto> registrationInfo(@RequestParam String token) {
        return ResponseEntity.ok(authService.getRegistrationInfo(token));
    }

    // Endpoint público para el login
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    // Endpoint solo para administradores
    @PostMapping("/invite")
    public ResponseEntity<String> inviteUser(@Valid @RequestBody InviteRequest request) {
        authService.inviteUser(request);
        return ResponseEntity.ok("Invitation sent successfully.");
    }

    @PostMapping("/register-company")
    public ResponseEntity<AuthResponse> registerCompany(@Valid @RequestBody CompanyRegistrationRequest request) {
        return ResponseEntity.ok(authService.registerCompanyAndAdmin(request));
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<String> forgotPassword(@RequestBody Map<String, String> payload) {
        authService.requestPasswordReset(payload.get("email"));
        return ResponseEntity.ok("If the email exists in our system, a password reset link has been sent.");
    }

    @PostMapping("/reset-password")
    public ResponseEntity<String> resetPassword(@Valid @RequestBody PasswordResetRequest request) {
        authService.performPasswordReset(request.getToken(), request.getNewPassword());
        return ResponseEntity.ok("Password updated successfully.");
    }
}
