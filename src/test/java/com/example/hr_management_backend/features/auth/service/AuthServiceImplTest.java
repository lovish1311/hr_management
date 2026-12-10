package com.example.hr_management_backend.features.auth.service;

import com.example.hr_management_backend.core.security.JwtUtils;
import com.example.hr_management_backend.features.auth.dto.LoginRequest;
import com.example.hr_management_backend.features.auth.dto.LoginResponse;
import com.example.hr_management_backend.features.auth.dto.RegisterRequest;
import com.example.hr_management_backend.features.auth.model.User;
import com.example.hr_management_backend.features.auth.repository.UserRepository;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    @Mock
    private AuthenticationManager authenticationManager;

    @Mock
    private UserRepository userRepository;

    @Mock
    private EmployeeRepository employeeRepository;

    @Mock
    private com.example.hr_management_backend.features.employees.repository.EmployeeAuthorityRepository employeeAuthorityRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private com.example.hr_management_backend.features.auth.repository.PasswordResetTokenRepository passwordResetTokenRepository;

    @Mock
    private com.example.hr_management_backend.features.auth.repository.UserActivationTokenRepository userActivationTokenRepository;

    @Mock
    private com.example.hr_management_backend.features.email.service.EmailOutboxService emailOutboxService;

    @Mock
    private JwtUtils jwtUtils;

    @InjectMocks
    private AuthServiceImpl authService;

    private User sampleUser;

    @BeforeEach
    void setUp() {
        sampleUser = User.builder()
                .id(1L)
                .email("test@example.com")
                .password("encoded_pass")
                .role("EMPLOYEE")
                .employeeId(10L)
                .build();
        lenient().when(employeeAuthorityRepository.findAuthoritiesByEmployeeId(any())).thenReturn(java.util.Collections.emptyList());
    }

    @Test
    void login_Success() {
        LoginRequest request = new LoginRequest("test@example.com", "password");
        Authentication authentication = mock(Authentication.class);

        when(authenticationManager.authenticate(any(UsernamePasswordAuthenticationToken.class)))
                .thenReturn(authentication);
        when(jwtUtils.generateJwtToken(authentication)).thenReturn("mocked-jwt-token");
        when(userRepository.findByEmail("test@example.com")).thenReturn(Optional.of(sampleUser));

        LoginResponse response = authService.login(request);

        assertNotNull(response);
        assertEquals("mocked-jwt-token", response.getToken());
        assertEquals("test@example.com", response.getEmail());
        assertEquals("EMPLOYEE", response.getRole());
        assertEquals(10L, response.getEmployeeId());
    }

    @Test
    void register_Success() {
        RegisterRequest registerRequest = RegisterRequest.builder()
                .email("new@example.com")
                .password("password123")
                .firstName("John")
                .lastName("Doe")
                .department("IT")
                .role("DEVELOPER")
                .build();

        Employee createdEmployee = new Employee();
        createdEmployee.setId(20L);

        when(userRepository.existsByEmail("new@example.com")).thenReturn(false);
        when(employeeRepository.save(any(Employee.class))).thenReturn(createdEmployee);
        when(passwordEncoder.encode("password123")).thenReturn("encoded_pass");

        Authentication authentication = mock(Authentication.class);
        when(authenticationManager.authenticate(any(UsernamePasswordAuthenticationToken.class)))
                .thenReturn(authentication);
        when(jwtUtils.generateJwtToken(authentication)).thenReturn("mocked-jwt-token");
        when(userRepository.findByEmail("new@example.com")).thenReturn(Optional.of(sampleUser));

        LoginResponse response = authService.register(registerRequest);

        assertNotNull(response);
        verify(userRepository, times(1)).save(any(User.class));
    }

    @Test
    void register_DuplicateEmail_ThrowsException() {
        RegisterRequest registerRequest = RegisterRequest.builder()
                .email("test@example.com")
                .password("password")
                .build();

        when(userRepository.existsByEmail("test@example.com")).thenReturn(true);

        assertThrows(RuntimeException.class, () -> authService.register(registerRequest));
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void otpRateLimiter_AllowsFiveAndBlocksSixthWithinWindow() {
        long t0 = 1_000_000L;
        for (int i = 0; i < AuthServiceImpl.OTP_QUOTA_MAX_REQUESTS; i++) {
            assertFalse(authService.isOtpRateLimited("quota@example.com", t0 + i * 1_000L),
                    "Request #" + (i + 1) + " should be allowed");
        }
        assertTrue(authService.isOtpRateLimited("quota@example.com", t0 + 10_000L),
                "6th request within 15-min window must be blocked");
        // Separate email maintains independent quota
        assertFalse(authService.isOtpRateLimited("other@example.com", t0 + 10_000L));
    }

    @Test
    void otpRateLimiter_ResetsAfterWindowExpiry() {
        long t0 = 1_000_000L;
        for (int i = 0; i < AuthServiceImpl.OTP_QUOTA_MAX_REQUESTS; i++) {
            assertFalse(authService.isOtpRateLimited("expiry@example.com", t0 + i * 1_000L));
        }
        assertTrue(authService.isOtpRateLimited("expiry@example.com", t0 + AuthServiceImpl.OTP_QUOTA_WINDOW_MS));

        // 1ms past the 15-min rolling window for the first timestamp -> slot opens
        long afterExpiry = t0 + AuthServiceImpl.OTP_QUOTA_WINDOW_MS + 1L;
        assertFalse(authService.isOtpRateLimited("expiry@example.com", afterExpiry));
    }

    @Test
    void forgotPassword_CooldownDoesNotConsumeQuota_AndQuotaBlocksAfterFiveDispatches() {
        User activeUser = User.builder()
                .id(77L)
                .email("cooldown@example.com")
                .isActivated(true)
                .accountStatus("ACTIVE")
                .build();
        when(userRepository.findByEmail("cooldown@example.com")).thenReturn(Optional.of(activeUser));
        when(employeeRepository.findByEmail("cooldown@example.com")).thenReturn(Optional.empty());

        // 1. Recent token within 60s -> blocked by cooldown BEFORE consuming OTP quota
        var recentToken = com.example.hr_management_backend.features.auth.model.PasswordResetToken.builder()
                .email("cooldown@example.com")
                .createdAt(java.time.LocalDateTime.now().minusSeconds(10))
                .build();
        when(passwordResetTokenRepository.findTopByEmailOrderByCreatedAtDesc("cooldown@example.com"))
                .thenReturn(Optional.of(recentToken));

        authService.forgotPassword("cooldown@example.com");
        verify(passwordResetTokenRepository, never()).save(any());
        assertEquals(0L, authService.otpBucketCount(), "Cooldown-throttled request must not consume quota bucket");

        // 2. Cooldown elapsed (>60s) -> 5 dispatches succeed, 6th is blocked by rolling quota
        var expiredCooldownToken = com.example.hr_management_backend.features.auth.model.PasswordResetToken.builder()
                .email("cooldown@example.com")
                .createdAt(java.time.LocalDateTime.now().minusSeconds(65))
                .build();
        when(passwordResetTokenRepository.findTopByEmailOrderByCreatedAtDesc("cooldown@example.com"))
                .thenReturn(Optional.of(expiredCooldownToken));

        for (int i = 0; i < AuthServiceImpl.OTP_QUOTA_MAX_REQUESTS; i++) {
            authService.forgotPassword("cooldown@example.com");
        }
        authService.forgotPassword("cooldown@example.com"); // 6th call

        verify(passwordResetTokenRepository, times(AuthServiceImpl.OTP_QUOTA_MAX_REQUESTS)).save(any());
        verify(emailOutboxService, times(AuthServiceImpl.OTP_QUOTA_MAX_REQUESTS))
                .sendPasswordResetOtp(eq("cooldown@example.com"), anyString(), anyString());
    }
}
