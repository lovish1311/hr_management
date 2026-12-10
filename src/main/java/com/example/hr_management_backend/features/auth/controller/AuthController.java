package com.example.hr_management_backend.features.auth.controller;

import com.example.hr_management_backend.features.auth.dto.LoginRequest;
import com.example.hr_management_backend.features.auth.dto.LoginResponse;
import com.example.hr_management_backend.features.auth.dto.RegisterRequest;
import com.example.hr_management_backend.features.auth.dto.UpdateRoleDto;
import com.example.hr_management_backend.features.auth.model.User;
import com.example.hr_management_backend.features.auth.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest loginRequest) {
        LoginResponse response = authService.login(loginRequest);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/register")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<LoginResponse> register(@Valid @RequestBody RegisterRequest registerRequest) {
        LoginResponse response = authService.register(registerRequest);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/me")
    public ResponseEntity<User> getCurrentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equalsIgnoreCase(String.valueOf(authentication.getPrincipal()))
                || "anonymousUser".equalsIgnoreCase(authentication.getName())) {
            return ResponseEntity.status(401).build();
        }
        User user = authService.getCurrentUser(authentication.getName());
        return ResponseEntity.ok(user);
    }

    @PatchMapping("/users/{userId}/role")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<User> updateUserRole(
            @PathVariable Long userId,
            @Valid @RequestBody UpdateRoleDto updateRoleDto) {
        User updated = authService.updateUserRole(userId, updateRoleDto.getRole());
        return ResponseEntity.ok(updated);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@RequestHeader(value = "Authorization", required = false) String token) {
        authService.logout(token);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<?> forgotPassword(@Valid @RequestBody com.example.hr_management_backend.features.auth.dto.ForgotPasswordRequest request) {
        authService.forgotPassword(request.getEmail());
        return ResponseEntity.ok(java.util.Map.of("message", "If an account exists for that email, a verification code has been dispatched."));
    }

    @PostMapping("/reset-password")
    public ResponseEntity<?> resetPassword(@Valid @RequestBody com.example.hr_management_backend.features.auth.dto.ResetPasswordRequest request) {
        authService.resetPassword(request.getEmail(), request.getToken(), request.getNewPassword());
        return ResponseEntity.ok(java.util.Map.of("message", "Password has been successfully updated."));
    }

    @PostMapping("/activate")
    public ResponseEntity<?> activateAccount(@Valid @RequestBody com.example.hr_management_backend.features.auth.dto.ActivateAccountRequest request) {
        String email = authService.activateAccount(request.getActivationKey(), request.getNewPassword());
        return ResponseEntity.ok(java.util.Map.of(
                "email", email,
                "message", "Account successfully activated! You may now sign in."
        ));
    }

    @GetMapping("/account-status")
    public ResponseEntity<com.example.hr_management_backend.features.auth.dto.AccountStatusResponse> getAccountStatus(
            @RequestParam String email) {
        return ResponseEntity.ok(authService.getAccountStatus(email));
    }
}

