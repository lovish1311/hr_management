package com.example.hr_management_backend.features.auth.service;

import com.example.hr_management_backend.core.security.JwtUtils;
import com.example.hr_management_backend.core.utils.TextFormatter;
import com.example.hr_management_backend.features.auth.dto.LoginRequest;
import com.example.hr_management_backend.features.auth.dto.LoginResponse;
import com.example.hr_management_backend.features.auth.dto.RegisterRequest;
import com.example.hr_management_backend.features.auth.model.User;
import com.example.hr_management_backend.features.auth.repository.UserRepository;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.auth.model.PasswordResetToken;
import com.example.hr_management_backend.features.auth.model.UserActivationToken;
import com.example.hr_management_backend.features.auth.repository.PasswordResetTokenRepository;
import com.example.hr_management_backend.features.auth.repository.UserActivationTokenRepository;
import com.example.hr_management_backend.features.email.service.EmailOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthServiceImpl implements AuthService {

    private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final com.example.hr_management_backend.features.employees.repository.EmployeeAuthorityRepository employeeAuthorityRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final UserActivationTokenRepository userActivationTokenRepository;
    private final EmailOutboxService emailOutboxService;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;

    static final long OTP_QUOTA_WINDOW_MS = 15 * 60 * 1000L;
    static final int OTP_QUOTA_MAX_REQUESTS = 5;

    // Rolling 15-minute cap on password-reset OTP generation per email; expires idle buckets automatically
    private final com.github.benmanes.caffeine.cache.Cache<String, java.util.Deque<Long>> otpRequestBuckets =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .expireAfterAccess(15, java.util.concurrent.TimeUnit.MINUTES)
                    .maximumSize(10_000)
                    .build();

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (Exception e) {
            throw new RuntimeException("Error computing SHA-256 hash", e);
        }
    }

    @Override
    public LoginResponse login(LoginRequest loginRequest) {
        String cleanEmail = loginRequest.getEmail() != null ? loginRequest.getEmail().trim().toLowerCase() : "";
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(
                        cleanEmail,
                        loginRequest.getPassword()
                )
        );

        SecurityContextHolder.getContext().setAuthentication(authentication);
        String jwt = jwtUtils.generateJwtToken(authentication);

        // FAST PATH: Zero duplicate DB queries - extract pre-loaded & verified identity directly from UserPrincipal
        Object principalObj = authentication.getPrincipal();
        Long userId = null;
        String userEmail = cleanEmail;
        String userRole = "EMPLOYEE";
        String systemRole = "NONE";
        Long employeeId = null;
        java.util.List<String> authorityList = new java.util.ArrayList<>();

        if (principalObj instanceof com.example.hr_management_backend.core.security.UserPrincipal principal) {
            userId = principal.getId();
            userEmail = principal.getEmail();
            userRole = principal.getRole();
            systemRole = principal.getSystemRole();
            employeeId = principal.getEmployeeId();
            authorityList = principal.getAuthorities() != null
                    ? principal.getAuthorities().stream().map(org.springframework.security.core.GrantedAuthority::getAuthority).toList()
                    : java.util.Collections.emptyList();
        } else {
            // Resilient fallback for test mocks or alternative authentication providers
            User user = userRepository.findByEmail(cleanEmail)
                    .orElseThrow(() -> new com.example.hr_management_backend.core.exception.ResourceNotFoundException("User not found: " + cleanEmail));
            userId = user.getId();
            userEmail = user.getEmail();
            userRole = user.getRole();
            systemRole = user.getSystemRole();
            employeeId = user.getEmployeeId();
            if (authentication.getAuthorities() != null) {
                authorityList = authentication.getAuthorities().stream().map(org.springframework.security.core.GrantedAuthority::getAuthority).toList();
            }
        }

        String designation = null;
        String department = null;
        String profilePictureUrl = null;
        String name = null;
        if (employeeId != null) {
            var empOpt = employeeRepository.findById(employeeId);
            if (empOpt.isPresent()) {
                designation = empOpt.get().getDesignation();
                department = empOpt.get().getDepartment();
                profilePictureUrl = empOpt.get().getProfilePictureUrl();
                name = empOpt.get().getName();
            }
        }

        return LoginResponse.builder()
                .token(jwt)
                .type("Bearer")
                .id(userId)
                .email(userEmail)
                .name(name)
                .userName(name)
                .role(userRole)
                .roleFormatted(TextFormatter.formatRole(userRole))
                .systemRole(systemRole != null ? systemRole : "NONE")
                .systemRoleFormatted(TextFormatter.formatRole(systemRole != null ? systemRole : "NONE"))
                .employeeId(employeeId)
                .designation(designation)
                .department(department)
                .profilePictureUrl(profilePictureUrl)
                .authorities(authorityList)
                .build();
    }

    @Override
    @Transactional
    public LoginResponse register(RegisterRequest registerRequest) {
        String cleanEmail = registerRequest.getEmail() != null ? registerRequest.getEmail().trim().toLowerCase() : "";
        if (userRepository.existsByEmail(cleanEmail)) {
            throw new RuntimeException("Error: Email is already registered!");
        }

        Long employeeId = null;
        if (registerRequest.getFirstName() != null && registerRequest.getLastName() != null) {
            Employee employee = new Employee();
            employee.setFirstName(registerRequest.getFirstName());
            employee.setLastName(registerRequest.getLastName());
            employee.setEmail(cleanEmail);
            employee.setDepartment(registerRequest.getDepartment() != null ? registerRequest.getDepartment() : "General");
            employee.setRole("EMPLOYEE");
            Employee savedEmployee = employeeRepository.save(employee);
            employeeId = savedEmployee.getId();
        }

        // Hardcode standard employee role for public registration to prevent privilege escalation
        String userRole = "ROLE_EMPLOYEE";

        User user = User.builder()
                .email(cleanEmail)
                .password(passwordEncoder.encode(registerRequest.getPassword()))
                .role(userRole)
                .systemRole("NONE")
                .employeeId(employeeId)
                .isActivated(true)
                .accountStatus("ACTIVE")
                .build();

        userRepository.save(user);

        LoginRequest loginRequest = new LoginRequest(cleanEmail, registerRequest.getPassword());
        return login(loginRequest);
    }

    @Override
    public User getCurrentUser(String email) {
        String cleanEmail = email != null ? email.trim().toLowerCase() : "";
        return userRepository.findByEmail(cleanEmail)
                .orElseThrow(() -> new RuntimeException("User not found: " + cleanEmail));
    }

    @Override
    @Transactional
    @org.springframework.cache.annotation.CacheEvict(value = {"employees", "employee_details", "user_authorities"}, allEntries = true)
    public User updateUserRole(Long userId, String newRole) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));

        String rawRole = newRole != null ? newRole.trim().toUpperCase().replace("ROLE_", "") : "";
        if (!java.util.Set.of("EMPLOYEE", "MANAGER", "HR", "ADMIN", "SUPER_ADMIN").contains(rawRole)) {
            throw new IllegalArgumentException("Unsupported role: " + newRole);
        }

        String formattedRole = "ROLE_" + rawRole;
        String resolvedSystemRole = "SUPER_ADMIN".equals(rawRole)
                ? "SUPER_ADMIN"
                : ("ADMIN".equals(rawRole) ? "ADMIN" : "NONE");

        user.setRole(formattedRole);
        user.setSystemRole(resolvedSystemRole);

        if (user.getEmployeeId() != null) {
            employeeRepository.findById(user.getEmployeeId()).ifPresent(emp -> {
                emp.setRole(rawRole);
                emp.setSystemRole(resolvedSystemRole);
                employeeRepository.save(emp);
            });
        }

        User saved = userRepository.save(user);
        jwtUtils.revokeUserTokens(user.getEmail());
        log.info("[Role Update] Updated role for user {} to {} (systemRole={}). Prior tokens revoked.", user.getEmail(), formattedRole, resolvedSystemRole);
        return saved;
    }

    @Override
    public void logout(String token) {
        if (token != null && token.startsWith("Bearer ")) {
            String jwt = token.substring(7).trim();
            try {
                io.jsonwebtoken.Claims claims = jwtUtils.parseAndValidateClaims(jwt);
                if (claims.getId() != null && !claims.getId().isBlank()) {
                    jwtUtils.revokeTokenById(claims.getId(), claims.getExpiration());
                } else {
                    jwtUtils.revokeUserTokens(claims.getSubject());
                }
            } catch (Exception ignored) {}
        }
        SecurityContextHolder.clearContext();
    }

    private boolean isOtpRateLimited(String cleanEmail) {
        return isOtpRateLimited(cleanEmail, System.currentTimeMillis());
    }

    boolean isOtpRateLimited(String cleanEmail, long nowMs) {
        java.util.Deque<Long> timestamps = otpRequestBuckets.get(cleanEmail, k -> new java.util.ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && nowMs - timestamps.peekFirst() > OTP_QUOTA_WINDOW_MS) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= OTP_QUOTA_MAX_REQUESTS) {
                return true;
            }
            timestamps.addLast(nowMs);
            return false;
        }
    }

    long otpBucketCount() {
        otpRequestBuckets.cleanUp();
        return otpRequestBuckets.estimatedSize();
    }

    @Override
    @Transactional
    public void forgotPassword(String email) {
        String cleanEmail = email != null ? email.trim().toLowerCase() : "";
        java.util.Optional<User> userOpt = userRepository.findByEmail(cleanEmail);
        if (userOpt.isEmpty()) {
            // Bank-grade Anti-Enumeration: Avoid leaking registered email existence to clients
            log.warn("[Password Reset] Request received for unregistered email: {}", cleanEmail);
            return;
        }

        User user = userOpt.get();
        if ("DEACTIVATED".equalsIgnoreCase(user.getAccountStatus())
                || "PENDING_ACTIVATION".equalsIgnoreCase(user.getAccountStatus())
                || !Boolean.TRUE.equals(user.getIsActivated())) {
            log.warn("[Password Reset] Request ignored for inactive or unactivated account: {}", cleanEmail);
            return;
        }

        // Anti-spam & Cooldown check: 60 seconds minimum between OTP requests, plus max 5 per 15 min
        var recentTokenOpt = passwordResetTokenRepository.findTopByEmailOrderByCreatedAtDesc(cleanEmail);
        if (recentTokenOpt.isPresent() && recentTokenOpt.get().getCreatedAt() != null
                && recentTokenOpt.get().getCreatedAt().isAfter(LocalDateTime.now().minusSeconds(60))) {
            log.warn("[Password Reset Cooldown] Request throttled for email: {} (requested within last 60 seconds)", cleanEmail);
            return; // Anti-enumeration: returns identically without alerting attacker
        }
        if (isOtpRateLimited(cleanEmail)) {
            log.warn("[Password Reset Security] Rolling 15-min OTP quota exceeded for email: {}", cleanEmail);
            return;
        }

        // Invalidate all previous unexpired tokens for this email to prevent token stacking
        passwordResetTokenRepository.invalidateActiveTokensForEmail(cleanEmail);

        String otp = String.format("%06d", new SecureRandom().nextInt(1_000_000));
        String tokenHash = sha256(otp);

        PasswordResetToken resetToken = PasswordResetToken.builder()
                .userId(user.getId())
                .email(cleanEmail)
                .tokenHash(tokenHash)
                .expiresAt(LocalDateTime.now().plusMinutes(15))
                .used(false)
                .attemptCount(0)
                .build();
        passwordResetTokenRepository.save(resetToken);

        String empName = employeeRepository.findByEmail(cleanEmail)
                .map(com.example.hr_management_backend.features.employees.model.Employee::getName)
                .orElse("Team Member");

        emailOutboxService.sendPasswordResetOtp(cleanEmail, empName, otp);
        log.info("[Password Reset] Dispatched OTP for user {}", cleanEmail);
    }

    @Override
    @Transactional(noRollbackFor = {IllegalArgumentException.class, IllegalStateException.class})
    @org.springframework.cache.annotation.CacheEvict(value = "user_authorities", allEntries = true)
    public void resetPassword(String email, String token, String newPassword) {
        String cleanEmail = email != null ? email.trim().toLowerCase() : "";
        String cleanToken = token != null ? token.trim() : "";
        String tokenHash = sha256(cleanToken);

        PasswordResetToken resetToken = passwordResetTokenRepository
                .findFirstByEmailAndUsedFalseAndExpiresAtAfterOrderByCreatedAtDesc(cleanEmail, LocalDateTime.now())
                .orElseThrow(() -> new IllegalArgumentException("Invalid or expired verification code. Please request a new code."));

        // Persist attempt count immediately in an isolated transaction so it is never rolled back
        passwordResetTokenRepository.incrementAttemptCount(resetToken.getId());
        int currentAttempts = (resetToken.getAttemptCount() != null ? resetToken.getAttemptCount() : 0) + 1;

        // Constant-time hash verification against timing attacks
        boolean isValidOtp = MessageDigest.isEqual(
                resetToken.getTokenHash().getBytes(StandardCharsets.UTF_8),
                tokenHash.getBytes(StandardCharsets.UTF_8)
        );

        if (!isValidOtp) {
            if (currentAttempts >= 5) {
                passwordResetTokenRepository.markTokenUsed(resetToken.getId());
                log.warn("[Password Reset Security] Max attempts exceeded for email: {}. Token invalidated.", cleanEmail);
                throw new IllegalArgumentException("Too many incorrect attempts. This verification code has been deactivated for security. Please request a new code.");
            }
            int remaining = 5 - currentAttempts;
            throw new IllegalArgumentException("Invalid verification code. " + remaining + " attempt(s) remaining.");
        }

        User user = userRepository.findById(resetToken.getUserId())
                .orElseThrow(() -> new com.example.hr_management_backend.core.exception.ResourceNotFoundException("User account not found"));

        user.setPassword(passwordEncoder.encode(newPassword));
        userRepository.save(user);

        passwordResetTokenRepository.markTokenUsed(resetToken.getId());
        passwordResetTokenRepository.invalidateActiveTokensForEmail(cleanEmail);
        jwtUtils.revokeUserTokens(cleanEmail);
        log.info("[Password Reset] Password reset successfully for user: {}. Revoked all existing sessions.", cleanEmail);
    }

    @Override
    @Transactional
    @org.springframework.cache.annotation.CacheEvict(value = "user_authorities", allEntries = true)
    public String activateAccount(String activationKey, String newPassword) {
        String cleanKey = activationKey != null ? activationKey.trim() : "";
        String keyHash = sha256(cleanKey);

        // Fetch latest token by hash to provide accurate client feedback (expired vs used vs invalid)
        UserActivationToken token = userActivationTokenRepository
                .findFirstByActivationKeyHashOrderByCreatedAtDesc(keyHash)
                .orElseThrow(() -> new IllegalArgumentException("Invalid activation key. Please check your credentials or contact HR."));

        if (Boolean.TRUE.equals(token.getUsed())) {
            throw new IllegalStateException("This activation key has already been used! If you already activated your account, please sign in.");
        }

        if (token.getExpiresAt() != null && token.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new IllegalArgumentException("This activation key has expired. Please ask HR to send a new activation key.");
        }

        User user = userRepository.findById(token.getUserId())
                .orElseThrow(() -> new com.example.hr_management_backend.core.exception.ResourceNotFoundException("User account not found"));

        if (Boolean.TRUE.equals(user.getIsActivated()) || "ACTIVE".equalsIgnoreCase(user.getAccountStatus())) {
            log.info("[Account Activation] Activation attempted on already-active user: {}", user.getEmail());
            throw new IllegalStateException("Your account has already been activated! Please sign in with your email and password.");
        }

        // Atomic conditional update to eliminate concurrency race conditions
        int updated = userActivationTokenRepository.markTokenUsedAtomically(token.getId(), LocalDateTime.now());
        if (updated == 0) {
            throw new IllegalStateException("This activation key is already being processed or has expired. Please try signing in.");
        }

        // Reload User after clearAutomatically = true detached previous entities
        User managedUser = userRepository.findById(token.getUserId())
                .orElseThrow(() -> new com.example.hr_management_backend.core.exception.ResourceNotFoundException("User account not found"));

        managedUser.setPassword(passwordEncoder.encode(newPassword));
        managedUser.setIsActivated(true);
        managedUser.setAccountStatus("ACTIVE");
        userRepository.save(managedUser);

        userActivationTokenRepository.invalidateActiveTokensForUser(managedUser.getId());

        log.info("[Account Activation] Account activated successfully for user: {}", managedUser.getEmail());
        return managedUser.getEmail();
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hr_management_backend.features.auth.dto.AccountStatusResponse getAccountStatus(String email) {
        String cleanEmail = email != null ? email.trim().toLowerCase() : "";
        User user = userRepository.findByEmail(cleanEmail).orElse(null);

        if (user == null) {
            return com.example.hr_management_backend.features.auth.dto.AccountStatusResponse.builder()
                    .email(cleanEmail)
                    .status("NOT_FOUND")
                    .isActivated(false)
                    .message("No account found for this email. Please contact HR.")
                    .build();
        }

        String firstName = "";
        Long empId = user.getEmployeeId();
        if (empId != null) {
            firstName = employeeRepository.findById(empId)
                    .map(Employee::getFirstName)
                    .orElse("");
        }

        if ("DEACTIVATED".equalsIgnoreCase(user.getAccountStatus())) {
            return com.example.hr_management_backend.features.auth.dto.AccountStatusResponse.builder()
                    .email(cleanEmail)
                    .status("DEACTIVATED")
                    .isActivated(user.getIsActivated())
                    .firstName(firstName)
                    .message("This account has been deactivated. Please contact HR.")
                    .build();
        }

        if ("PENDING_ACTIVATION".equalsIgnoreCase(user.getAccountStatus()) || Boolean.FALSE.equals(user.getIsActivated())) {
            return com.example.hr_management_backend.features.auth.dto.AccountStatusResponse.builder()
                    .email(cleanEmail)
                    .status("PENDING_ACTIVATION")
                    .isActivated(false)
                    .firstName(firstName)
                    .message("Account pending activation. Enter your activation key to set your password.")
                    .build();
        }

        return com.example.hr_management_backend.features.auth.dto.AccountStatusResponse.builder()
                .email(cleanEmail)
                .status("ACTIVE")
                .isActivated(true)
                .firstName(firstName)
                .message("Account is active.")
                .build();
    }
}

