package com.example.hr_management_backend.features.employees.service;

import com.example.hr_management_backend.core.exception.ResourceNotFoundException;
import com.example.hr_management_backend.core.utils.TextFormatter;
import com.example.hr_management_backend.features.auth.model.User;
import com.example.hr_management_backend.features.employees.dto.EmployeeDetailDto;
import com.example.hr_management_backend.features.employees.dto.EmployeeSummaryDto;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

import com.example.hr_management_backend.features.attendance.model.Attendance;
import com.example.hr_management_backend.features.attendance.repository.AttendanceRepository;
import com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository;
import com.example.hr_management_backend.features.leaves.repository.LeaveBalanceRepository;
import java.time.LocalDate;
import java.util.Optional;

import com.example.hr_management_backend.features.auth.repository.UserRepository;
import com.example.hr_management_backend.features.employees.dto.ElevateEmployeeDto;
import com.example.hr_management_backend.features.employees.model.EmployeeAuthority;
import com.example.hr_management_backend.features.employees.repository.EmployeeAuthorityRepository;
import java.time.LocalDateTime;

import com.example.hr_management_backend.features.auth.repository.UserActivationTokenRepository;
import com.example.hr_management_backend.features.email.service.EmailOutboxService;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmployeeServiceImpl implements EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final AttendanceRepository attendanceRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final EmployeeAuthorityRepository employeeAuthorityRepository;
    private final UserRepository userRepository;
    private final UserActivationTokenRepository userActivationTokenRepository;
    private final EmailOutboxService emailOutboxService;
    private final PasswordEncoder passwordEncoder;
    private final com.example.hr_management_backend.features.auth.websocket.PermissionWebSocketSessionManager permissionWebSocketSessionManager;
    private final com.example.hr_management_backend.core.security.JwtUtils jwtUtils;
    @org.springframework.beans.factory.annotation.Qualifier("dbExecutor")
    private final java.util.concurrent.Executor dbExecutor;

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

    private void sendActivationKeyForUser(User user, Employee employee) {
        // Invalidate any previously issued active activation tokens for this user
        userActivationTokenRepository.invalidateActiveTokensForUser(user.getId());

        byte[] randomBytes = new byte[32];
        new java.security.SecureRandom().nextBytes(randomBytes);
        String rawKey = java.util.HexFormat.of().formatHex(randomBytes).toUpperCase();
        String keyHash = sha256(rawKey);

        com.example.hr_management_backend.features.auth.model.UserActivationToken token =
                com.example.hr_management_backend.features.auth.model.UserActivationToken.builder()
                        .userId(user.getId())
                        .employeeId(employee.getId())
                        .activationKeyHash(keyHash)
                        .expiresAt(LocalDateTime.now().plusHours(72))
                        .used(false)
                        .build();

        userActivationTokenRepository.save(token);

        emailOutboxService.sendEmployeeActivationKey(
                employee.getEmail(),
                employee.getName(),
                rawKey,
                employee.getRole()
        );
        log.info("[Onboarding] Dispatched activation key to employeeId={}", employee.getId());
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public Employee createEmployee(Employee employee) {
        // Prevent client-supplied ID from overwriting an existing record
        employee.setId(null);
        String rawRole = employee.getRole() != null ? employee.getRole().trim().toUpperCase().replace("ROLE_", "") : "EMPLOYEE";
        String rawSystemRole = employee.getSystemRole() != null ? employee.getSystemRole().trim().toUpperCase().replace("ROLE_", "") : "NONE";

        if ("SUPER_ADMIN".equalsIgnoreCase(rawRole) || "SUPER_ADMIN".equalsIgnoreCase(rawSystemRole)) {
            throw new IllegalArgumentException("SUPER_ADMIN role cannot be assigned during employee creation. Permitted roles are EMPLOYEE, MANAGER, HR, or ADMIN.");
        }

        if ("ADMIN".equalsIgnoreCase(rawRole) || "ADMIN".equalsIgnoreCase(rawSystemRole)) {
            enforceAdminAssignmentPermission();
            if ("ADMIN".equalsIgnoreCase(rawRole)) {
                employee.setRole("ADMIN");
            }
            employee.setSystemRole("ADMIN");
        }

        if (employee.getEmployeeCode() == null || employee.getEmployeeCode().isBlank()) {
            try {
                Long nextSeq = employeeRepository.getNextEmployeeCodeSequence();
                employee.setEmployeeCode("EMP-" + nextSeq);
            } catch (Exception ex) {
                employee.setEmployeeCode("EMP-" + System.currentTimeMillis());
            }
        }
        if (employee.getJoiningDate() == null) {
            employee.setJoiningDate(LocalDate.now());
        }
        Employee saved = employeeRepository.save(employee);

        if (saved.getEmail() != null && !saved.getEmail().isBlank()) {
            String cleanEmail = saved.getEmail().trim().toLowerCase();
            try {
                User user = userRepository.findByEmail(cleanEmail).orElseGet(() -> {
                    String role = saved.getRole() != null ? saved.getRole() : "EMPLOYEE";
                    if (!role.startsWith("ROLE_")) {
                        role = "ROLE_" + role;
                    }
                    User newUser = User.builder()
                            .email(cleanEmail)
                            .password(passwordEncoder.encode("Init@" + System.currentTimeMillis()))
                            .role(role)
                            .systemRole(saved.getSystemRole() != null ? saved.getSystemRole() : "NONE")
                            .employeeId(saved.getId())
                            .isActivated(false)
                            .accountStatus("PENDING_ACTIVATION")
                            .build();
                    return userRepository.save(newUser);
                });

                sendActivationKeyForUser(user, saved);
            } catch (Exception ex) {
                log.warn("[Employee Creation] Failed to generate/email activation key for {}: {}", saved.getEmail(), ex.getMessage());
            }
        }

        return saved;
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details", "user_authorities"}, allEntries = true)
    public Employee updateEmployee(Long id, Employee employeeDetails) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + id));

        String previousStatus = employee.getStatus();
        String previousRole = employee.getRole();
        String oldEmail = employee.getEmail();
        String newEmail = employeeDetails.getEmail() != null ? employeeDetails.getEmail().trim().toLowerCase() : null;

        if (employeeDetails.getFirstName() != null) employee.setFirstName(employeeDetails.getFirstName());
        if (employeeDetails.getLastName() != null) employee.setLastName(employeeDetails.getLastName());
        if (newEmail != null && !newEmail.equalsIgnoreCase(oldEmail)) {
            employee.setEmail(newEmail);
            // Synchronize User table email to prevent user lockout
            userRepository.findByEmail(oldEmail != null ? oldEmail.trim().toLowerCase() : "").ifPresent(u -> {
                u.setEmail(newEmail);
                userRepository.save(u);
                log.info("[Employee Update] Synchronized user email from {} to {}", oldEmail, newEmail);
            });
            if (oldEmail != null) {
                jwtUtils.revokeUserTokens(oldEmail.trim().toLowerCase());
            }
        }
        if (employeeDetails.getDepartment() != null) employee.setDepartment(employeeDetails.getDepartment());
        if (employeeDetails.getDesignation() != null) employee.setDesignation(employeeDetails.getDesignation());
        if (employeeDetails.getRole() != null) {
            String normalizedTargetRole = employeeDetails.getRole().trim().toUpperCase().replace("ROLE_", "");
            String normalizedPrevRole = previousRole != null ? previousRole.trim().toUpperCase().replace("ROLE_", "") : "EMPLOYEE";
            if ("SUPER_ADMIN".equalsIgnoreCase(normalizedTargetRole) && !"SUPER_ADMIN".equalsIgnoreCase(normalizedPrevRole)) {
                throw new IllegalArgumentException("Cannot assign SUPER_ADMIN role via employee update.");
            }
            if ("ADMIN".equalsIgnoreCase(normalizedTargetRole) && !"ADMIN".equalsIgnoreCase(normalizedPrevRole)) {
                enforceAdminAssignmentPermission();
            }
            employee.setRole(normalizedTargetRole);
            if ("ADMIN".equalsIgnoreCase(normalizedTargetRole)) {
                employee.setSystemRole("ADMIN");
            } else if ("ADMIN".equalsIgnoreCase(employee.getSystemRole()) && employeeDetails.getSystemRole() == null) {
                employee.setSystemRole("NONE");
            }
            if (!normalizedTargetRole.equalsIgnoreCase(normalizedPrevRole) && employee.getEmail() != null) {
                String normalizedEmail = employee.getEmail().trim().toLowerCase();
                userRepository.findByEmail(normalizedEmail).ifPresent(u -> {
                    u.setRole("ROLE_" + normalizedTargetRole);
                    u.setSystemRole(employee.getSystemRole() != null ? employee.getSystemRole() : "NONE");
                    userRepository.save(u);
                });
                jwtUtils.revokeUserTokens(normalizedEmail);
            }
        }
        if (employeeDetails.getSystemRole() != null) {
            String normalizedTargetSysRole = employeeDetails.getSystemRole().trim().toUpperCase().replace("ROLE_", "");
            String prevSysRole = employee.getSystemRole() != null ? employee.getSystemRole().trim().toUpperCase().replace("ROLE_", "") : "NONE";
            if ("SUPER_ADMIN".equalsIgnoreCase(normalizedTargetSysRole) && !"SUPER_ADMIN".equalsIgnoreCase(prevSysRole)) {
                throw new IllegalArgumentException("Cannot assign SUPER_ADMIN role via employee update.");
            }
            if ("ADMIN".equalsIgnoreCase(normalizedTargetSysRole) && !"ADMIN".equalsIgnoreCase(prevSysRole)) {
                enforceAdminAssignmentPermission();
            }
            employee.setSystemRole(normalizedTargetSysRole);
            if (!normalizedTargetSysRole.equalsIgnoreCase(prevSysRole) && employee.getEmail() != null) {
                String normalizedEmail = employee.getEmail().trim().toLowerCase();
                userRepository.findByEmail(normalizedEmail).ifPresent(u -> {
                    u.setSystemRole(normalizedTargetSysRole);
                    userRepository.save(u);
                });
                jwtUtils.revokeUserTokens(normalizedEmail);
            }
        }
        if (employeeDetails.getPhoneNumber() != null) employee.setPhoneNumber(employeeDetails.getPhoneNumber());
        if (employeeDetails.getAddress() != null) employee.setAddress(employeeDetails.getAddress());
        if (employeeDetails.getEmergencyContactName() != null) employee.setEmergencyContactName(employeeDetails.getEmergencyContactName());
        if (employeeDetails.getEmergencyContactPhone() != null) employee.setEmergencyContactPhone(employeeDetails.getEmergencyContactPhone());
        if (employeeDetails.getEmploymentType() != null) employee.setEmploymentType(employeeDetails.getEmploymentType());
        if (employeeDetails.getStatus() != null) employee.setStatus(employeeDetails.getStatus());
        if (employeeDetails.getRelievingDate() != null) employee.setRelievingDate(employeeDetails.getRelievingDate());
        if ("TERMINATED".equalsIgnoreCase(employeeDetails.getStatus()) || "INACTIVE".equalsIgnoreCase(employeeDetails.getStatus())) {
            userRepository.findByEmail(employee.getEmail()).ifPresent(u -> {
                u.setAccountStatus("DEACTIVATED");
                userRepository.save(u);
                userActivationTokenRepository.invalidateActiveTokensForUser(u.getId());
                log.info("[Employee Update] Employee {} marked {}. Deactivated user account {}", employee.getId(), employeeDetails.getStatus(), u.getEmail());
            });
            if (employee.getEmail() != null) {
                jwtUtils.revokeUserTokens(employee.getEmail());
            }
            try {
                permissionWebSocketSessionManager.sendPermissionUpdate(employee.getId(), java.util.Map.of(
                        "type", "ACCOUNT_DEACTIVATED",
                        "employeeId", employee.getId(),
                        "message", "Your account has been deactivated by an administrator.",
                        "timestamp", System.currentTimeMillis()
                ));
            } catch (Exception e) {
                log.warn("Failed to dispatch deactivation WebSocket event for employeeId {}: {}", employee.getId(), e.getMessage());
            }
            detachManagerAndClearOpenApprovals(employee.getId());
        } else if ("ACTIVE".equalsIgnoreCase(employeeDetails.getStatus())) {
            userRepository.findByEmail(employee.getEmail()).ifPresent(u -> {
                if ("DEACTIVATED".equalsIgnoreCase(u.getAccountStatus())) {
                    u.setAccountStatus("ACTIVE");
                    userRepository.save(u);
                    log.info("[Employee Update] Employee {} marked ACTIVE. Restored user account status for {}", employee.getId(), u.getEmail());
                }
            });
        }

        // Re-hire reset safeguard: if re-activating a previously terminated employee, wipe old notice/exit dates
        if (("TERMINATED".equalsIgnoreCase(previousStatus) || "INACTIVE".equalsIgnoreCase(previousStatus))
                && "ACTIVE".equalsIgnoreCase(employeeDetails.getStatus())) {
            employee.setRelievingDate(null);
            employee.setNoticeStartDate(null);
            employee.setNoticeEndDate(null);
            employee.setIsNoticePeriod(false);
            log.info("[Employee Update] Re-hire reset: Cleared historical notice/relieving dates for re-activated employee {}", employee.getId());
        }

        if (employeeDetails.getIsProbation() != null) {
            employee.setIsProbation(employeeDetails.getIsProbation());
        }
        if (employeeDetails.getProbationStartDate() != null) {
            employee.setProbationStartDate(employeeDetails.getProbationStartDate());
        }
        if (employeeDetails.getProbationDurationMonths() != null) {
            employee.setProbationDurationMonths(employeeDetails.getProbationDurationMonths());
        }
        if (employeeDetails.getProbationEndDate() != null) {
            employee.setProbationEndDate(employeeDetails.getProbationEndDate());
        }

        if (employeeDetails.getIsNoticePeriod() != null) {
            employee.setIsNoticePeriod(employeeDetails.getIsNoticePeriod());
        }
        if (employeeDetails.getNoticeStartDate() != null) {
            employee.setNoticeStartDate(employeeDetails.getNoticeStartDate());
        }
        if (employeeDetails.getNoticeDurationDays() != null) {
            employee.setNoticeDurationDays(employeeDetails.getNoticeDurationDays());
        }
        if (employeeDetails.getNoticeEndDate() != null) {
            employee.setNoticeEndDate(employeeDetails.getNoticeEndDate());
        }

        if (employeeDetails.getBiometricName() != null) {
            employee.setBiometricName(employeeDetails.getBiometricName());
        }
        if (employeeDetails.getLateArrivalAllowedUntil() != null) {
            employee.setLateArrivalAllowedUntil(employeeDetails.getLateArrivalAllowedUntil());
        }
        if (employeeDetails.getEarlyOutAllowedAfter() != null) {
            employee.setEarlyOutAllowedAfter(employeeDetails.getEarlyOutAllowedAfter());
        }
        if (employeeDetails.getIsAttendanceTracked() != null) {
            employee.setIsAttendanceTracked(employeeDetails.getIsAttendanceTracked());
        }
        if (employeeDetails.getDepartmentCategory() != null) {
            employee.setDepartmentCategory(employeeDetails.getDepartmentCategory());
        }

        return employeeRepository.save(employee);
    }

    private void enforceAdminAssignmentPermission() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName())) {
            boolean isPrivilegedAdmin = auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()) || "ROLE_ADMIN".equals(a.getAuthority()));
            if (!isPrivilegedAdmin) {
                throw new org.springframework.security.access.AccessDeniedException(
                        "Only Admins or Super Admins can assign the ADMIN role.");
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(value = "employees")
    public List<EmployeeSummaryDto> getAllEmployeesSummary() {
        List<Employee> employees = employeeRepository.findByRoleNotIgnoreCase("SUPER_ADMIN");
        if (employees.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        List<Long> employeeIds = employees.stream().map(Employee::getId).toList();
        return mapEmployeesToSummaryDtos(employees, employeeIds);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<EmployeeSummaryDto> searchEmployees(String query, String department, int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("id").descending());
        Page<Employee> pageResult;

        if (query != null && !query.isBlank()) {
            pageResult = employeeRepository.searchEmployees(query, pageable);
        } else if (department != null && !department.isBlank()) {
            pageResult = employeeRepository.findByDepartmentAndRoleNotIgnoreCase(department, "SUPER_ADMIN", pageable);
        } else {
            pageResult = employeeRepository.findByRoleNotIgnoreCase("SUPER_ADMIN", pageable);
        }

        List<Employee> content = pageResult.getContent();
        if (content.isEmpty()) {
            return pageResult.map(e -> mapToSummaryDto(e, java.util.Collections.emptyList()));
        }
        List<Long> pageIds = content.stream().map(Employee::getId).toList();
        java.util.Map<Long, EmployeeSummaryDto> dtoById = mapEmployeesToSummaryDtos(content, pageIds).stream()
                .collect(Collectors.toMap(EmployeeSummaryDto::getId, d -> d));

        return pageResult.map(e -> dtoById.get(e.getId()));
    }

    private List<EmployeeSummaryDto> mapEmployeesToSummaryDtos(List<Employee> employees, List<Long> employeeIds) {
        LocalDate today = LocalDate.now();
        int currentYear = today.getYear();

        java.util.Map<Long, List<String>> authoritiesMap = employeeAuthorityRepository.findByEmployeeIdIn(employeeIds).stream()
                .collect(Collectors.groupingBy(
                        EmployeeAuthority::getEmployeeId,
                        Collectors.mapping(EmployeeAuthority::getAuthority, Collectors.toList())
                ));

        java.util.Set<Long> approvedLeaveEmpIds = new java.util.HashSet<>(
                leaveRequestRepository.findEmployeeIdsOnApprovedLeave(employeeIds, today)
        );

        java.util.Map<Long, Attendance> attendanceMap = attendanceRepository.findByEmployeeIdInAndDate(employeeIds, today).stream()
                .collect(Collectors.toMap(Attendance::getEmployeeId, a -> a, (a, b) -> a));

        java.util.Map<Long, Integer> leaveBalanceMap = leaveBalanceRepository.findByEmployeeIdInAndYear(employeeIds, currentYear).stream()
                .collect(Collectors.toMap(
                        com.example.hr_management_backend.features.leaves.model.LeaveBalance::getEmployeeId,
                        lb -> (int) (lb.getCasualLeaveRemaining() + lb.getSickLeaveRemaining() + lb.getEarnedLeaveRemaining()),
                        (a, b) -> a
                ));

        return employees.stream()
                .map(e -> mapToSummaryDto(
                        e,
                        authoritiesMap.getOrDefault(e.getId(), java.util.Collections.emptyList()),
                        approvedLeaveEmpIds,
                        attendanceMap,
                        leaveBalanceMap,
                        today
                ))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(value = "employee_details", key = "#id + '_' + (T(org.springframework.security.core.context.SecurityContextHolder).getContext().getAuthentication() != null ? T(org.springframework.security.core.context.SecurityContextHolder).getContext().getAuthentication().getName() : 'anon')")
    public EmployeeDetailDto getEmployeeDetail(Long id) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + id));
        return mapToDetailDto(employee);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public EmployeeSummaryDto assignManager(Long employeeId, Long managerId) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        if (managerId != null) {
            Employee manager = employeeRepository.findById(managerId)
                    .orElseThrow(() -> new ResourceNotFoundException("Manager not found with id: " + managerId));
            
            if (employeeId.equals(managerId)) {
                throw new IllegalArgumentException("An employee cannot be assigned as their own manager.");
            }
            validateEligibleManager(manager);
            employee.setManager(manager);
        } else {
            employee.setManager(null);
        }

        Employee saved = employeeRepository.save(employee);
        return mapToSummaryDto(saved);
    }

    private void validateEligibleManager(Employee manager) {
        String role = manager.getRole() != null ? manager.getRole().trim().toUpperCase().replace("ROLE_", "") : "";
        String systemRole = manager.getSystemRole() != null ? manager.getSystemRole().trim().toUpperCase().replace("ROLE_", "") : "";
        boolean isEligible = java.util.Set.of("ADMIN", "SUPER_ADMIN", "MANAGER", "HR").contains(role)
                || java.util.Set.of("ADMIN", "SUPER_ADMIN", "MANAGER", "HR").contains(systemRole);

        if (!isEligible) {
            throw new IllegalArgumentException("Only employees with MANAGER, HR, or ADMIN roles can be assigned as direct manager or leave approver. Regular employees cannot be approvers.");
        }
    }


    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public EmployeeDetailDto updatePermissions(Long employeeId, Boolean isAttendanceTracked, String lateArrivalAllowedUntil, String earlyOutAllowedAfter) {
        return updatePermissions(employeeId, isAttendanceTracked, lateArrivalAllowedUntil, earlyOutAllowedAfter, null);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public EmployeeDetailDto updatePermissions(Long employeeId, Boolean isAttendanceTracked, String lateArrivalAllowedUntil, String earlyOutAllowedAfter, Boolean hasTambolaAccess) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new RuntimeException("Employee not found with id: " + employeeId));

        if (isAttendanceTracked != null) {
            employee.setIsAttendanceTracked(isAttendanceTracked);
        }

        if (hasTambolaAccess != null) {
            employee.setHasTambolaAccess(hasTambolaAccess);
        }

        if (lateArrivalAllowedUntil != null) {
            if (lateArrivalAllowedUntil.isBlank() || "CLEAR".equalsIgnoreCase(lateArrivalAllowedUntil)) {
                employee.setLateArrivalAllowedUntil(null);
            } else {
                try {
                    String timeStr = lateArrivalAllowedUntil.trim();
                    if (timeStr.length() == 5) timeStr += ":00";
                    employee.setLateArrivalAllowedUntil(java.time.LocalTime.parse(timeStr));
                } catch (Exception e) {
                    log.warn("Could not parse lateArrivalAllowedUntil: {}", lateArrivalAllowedUntil);
                }
            }
        }

        if (earlyOutAllowedAfter != null) {
            if (earlyOutAllowedAfter.isBlank() || "CLEAR".equalsIgnoreCase(earlyOutAllowedAfter)) {
                employee.setEarlyOutAllowedAfter(null);
            } else {
                try {
                    String timeStr = earlyOutAllowedAfter.trim();
                    if (timeStr.length() == 5) timeStr += ":00";
                    employee.setEarlyOutAllowedAfter(java.time.LocalTime.parse(timeStr));
                } catch (Exception e) {
                    log.warn("Could not parse earlyOutAllowedAfter: {}", earlyOutAllowedAfter);
                }
            }
        }

        Employee saved = employeeRepository.save(employee);

        try {
            List<String> currentAuthorities = employeeAuthorityRepository.findAuthoritiesByEmployeeId(employeeId);
            permissionWebSocketSessionManager.sendPermissionUpdate(employeeId, java.util.Map.of(
                    "type", "PERMISSIONS_UPDATED",
                    "employeeId", employeeId,
                    "role", saved.getRole() != null ? saved.getRole() : "EMPLOYEE",
                    "systemRole", saved.getSystemRole() != null ? saved.getSystemRole() : "NONE",
                    "authorities", currentAuthorities,
                    "hasTambolaAccess", Boolean.TRUE.equals(saved.getHasTambolaAccess()),
                    "isAttendanceTracked", Boolean.TRUE.equals(saved.getIsAttendanceTracked()),
                    "timestamp", System.currentTimeMillis()
            ));
        } catch (Exception e) {
            log.warn("Failed to dispatch permission update WebSocket event for employeeId {}: {}", employeeId, e.getMessage());
        }

        return mapToDetailDto(saved);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details", "user_authorities"}, allEntries = true)
    public void deleteEmployee(Long id) {
        detachManagerAndClearOpenApprovals(id);
        employeeRepository.findById(id).ifPresent(emp -> {
            jwtUtils.revokeUserTokens(emp.getEmail());
            userRepository.findByEmail(emp.getEmail()).ifPresent(u -> {
                u.setAccountStatus("DEACTIVATED");
                userRepository.save(u);
                userActivationTokenRepository.invalidateActiveTokensForUser(u.getId());
            });
        });
        employeeAuthorityRepository.deleteByEmployeeId(id);
        employeeRepository.deleteById(id);
    }

    /**
     * Detaches direct subordinates and clears stale pending approver references so
     * deleting or deactivating a manager never fails FK checks or strands leave routing.
     */
    private void detachManagerAndClearOpenApprovals(Long managerId) {
        if (managerId == null) return;
        List<Employee> reportees = employeeRepository.findByManagerId(managerId);
        if (!reportees.isEmpty()) {
            reportees.forEach(r -> r.setManager(null));
            employeeRepository.saveAll(reportees);
            List<Long> reporteeIds = reportees.stream().map(Employee::getId).toList();
            var openLeaves = leaveRequestRepository.findOpenRequestsForManagerOrEmployees(managerId, reporteeIds);
            if (!openLeaves.isEmpty()) {
                openLeaves.forEach(lr -> lr.setApprovedBy(null));
                leaveRequestRepository.saveAll(openLeaves);
            }
            log.info("[Employee Manager Detach] Detached {} subordinates and cleared {} open approver refs for managerId={}",
                    reportees.size(), openLeaves.size(), managerId);
        } else {
            var openLeaves = leaveRequestRepository.findOpenRequestsByApprovedBy(managerId);
            if (!openLeaves.isEmpty()) {
                openLeaves.forEach(lr -> lr.setApprovedBy(null));
                leaveRequestRepository.saveAll(openLeaves);
            }
        }
    }

    private String computeTodayStatus(Employee employee) {
        if (Boolean.FALSE.equals(employee.getIsAttendanceTracked())) {
            return "EXEMPT";
        }
        LocalDate today = LocalDate.now();
        boolean isOnLeave = leaveRequestRepository.isEmployeeOnApprovedLeave(employee.getId(), today);
        if (isOnLeave) {
            return "ON_LEAVE";
        }
        Optional<Attendance> att = attendanceRepository.findByEmployeeIdAndDate(employee.getId(), today);
        if (att.isPresent()) {
            String s = att.get().getStatus();
            if ("PRESENT".equalsIgnoreCase(s) || "LATE".equalsIgnoreCase(s) || "ON_LEAVE".equalsIgnoreCase(s)) {
                return s.toUpperCase();
            }
            return "ABSENT";
        }
        return "ABSENT";
    }

    private int computeLeaveBalance(Long employeeId) {
        int currentYear = LocalDate.now().getYear();
        return leaveBalanceRepository.findByEmployeeIdAndYear(employeeId, currentYear)
                .map(lb -> (int) (lb.getCasualLeaveRemaining() + lb.getSickLeaveRemaining() + lb.getEarnedLeaveRemaining()))
                .orElse(14);
    }

    private EmployeeSummaryDto mapToSummaryDto(Employee employee, List<String> authorities) {
        LocalDate today = LocalDate.now();
        String todayStatus = computeTodayStatus(employee);
        int leaveBalance = computeLeaveBalance(employee.getId());
        return buildSummaryDto(employee, authorities, todayStatus, leaveBalance, today);
    }

    private EmployeeSummaryDto mapToSummaryDto(
            Employee employee,
            List<String> authorities,
            java.util.Set<Long> approvedLeaveEmpIds,
            java.util.Map<Long, Attendance> attendanceMap,
            java.util.Map<Long, Integer> leaveBalanceMap,
            LocalDate today) {
        String todayStatus;
        if (Boolean.FALSE.equals(employee.getIsAttendanceTracked())) {
            todayStatus = "EXEMPT";
        } else if (approvedLeaveEmpIds.contains(employee.getId())) {
            todayStatus = "ON_LEAVE";
        } else {
            Attendance att = attendanceMap.get(employee.getId());
            if (att != null) {
                String s = att.getStatus();
                if ("PRESENT".equalsIgnoreCase(s) || "LATE".equalsIgnoreCase(s) || "ON_LEAVE".equalsIgnoreCase(s)) {
                    todayStatus = s.toUpperCase();
                } else {
                    todayStatus = "ABSENT";
                }
            } else {
                todayStatus = "ABSENT";
            }
        }
        int leaveBalance = leaveBalanceMap.getOrDefault(employee.getId(), 14);
        return buildSummaryDto(employee, authorities, todayStatus, leaveBalance, today);
    }

    private EmployeeSummaryDto buildSummaryDto(
            Employee employee,
            List<String> authorities,
            String todayStatus,
            int leaveBalance,
            LocalDate today) {
        String managerName = null;
        Long managerId = null;
        if (employee.getManager() != null) {
            managerId = employee.getManager().getId();
            managerName = employee.getManager().getFirstName() + " " + employee.getManager().getLastName();
        }

        return EmployeeSummaryDto.builder()
                .id(employee.getId())
                .employeeCode(employee.getEmployeeCode())
                .firstName(employee.getFirstName())
                .lastName(employee.getLastName())
                .email(employee.getEmail())
                .department(employee.getDepartment())
                .designation(employee.getDesignation())
                .role(employee.getRole())
                .roleFormatted(TextFormatter.formatRole(employee.getRole()))
                .systemRole(employee.getSystemRole())
                .status(employee.getStatus())
                .statusFormatted(TextFormatter.formatStatus(employee.getStatus()))
                .isProbation(employee.getIsProbation())
                .probationStartDate(employee.getProbationStartDate())
                .probationDurationMonths(employee.getProbationDurationMonths())
                .probationEndDate(employee.getProbationEndDate())
                .isProbationActive(employee.isProbationActive(today))
                .isProbationOverdue(employee.isProbationOverdue(today))
                .isNoticePeriod(employee.getIsNoticePeriod())
                .noticeStartDate(employee.getNoticeStartDate())
                .noticeDurationDays(employee.getNoticeDurationDays())
                .noticeEndDate(employee.getNoticeEndDate())
                .isNoticePeriodActive(employee.isNoticePeriodActive(today))
                .isNoticePeriodOverdue(employee.isNoticePeriodOverdue(today))
                .phoneNumber(employee.getPhoneNumber())
                .joiningDate(employee.getJoiningDate())
                .isAttendanceTracked(employee.getIsAttendanceTracked() != null ? employee.getIsAttendanceTracked() : true)
                .departmentCategory(employee.getDepartmentCategory())
                .lateArrivalAllowedUntil(employee.getLateArrivalAllowedUntil())
                .earlyOutAllowedAfter(employee.getEarlyOutAllowedAfter())
                .managerId(managerId)
                .managerName(managerName)
                .todayAttendanceStatus(todayStatus)
                .todayAttendanceStatusFormatted(TextFormatter.formatStatus(todayStatus))
                .leaveBalance(leaveBalance)
                .profilePictureUrl(employee.getProfilePictureUrl())
                .authorities(authorities != null ? authorities : java.util.Collections.emptyList())
                .build();
    }

    private EmployeeSummaryDto mapToSummaryDto(Employee employee) {
        List<String> authorities = employeeAuthorityRepository.findAuthoritiesByEmployeeId(employee.getId());
        return mapToSummaryDto(employee, authorities);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details", "user_authorities"}, allEntries = true)
    public EmployeeDetailDto elevateRoleAndPermissions(Long employeeId, ElevateEmployeeDto dto, String actorEmail) {
        User actorUser = userRepository.findByEmail(actorEmail).orElse(null);
        boolean isActorSuperAdmin = "admin@company.com".equalsIgnoreCase(actorEmail) ||
                (actorUser != null && ("SUPER_ADMIN".equalsIgnoreCase(actorUser.getSystemRole()) ||
                                       "ROLE_SUPER_ADMIN".equalsIgnoreCase(actorUser.getRole()) ||
                                       "SUPER_ADMIN".equalsIgnoreCase(actorUser.getRole())));

        boolean isActorAdmin = isActorSuperAdmin ||
                (actorUser != null && ("ADMIN".equalsIgnoreCase(actorUser.getSystemRole()) ||
                                       "ROLE_ADMIN".equalsIgnoreCase(actorUser.getRole()) ||
                                       "ADMIN".equalsIgnoreCase(actorUser.getRole())));

        if (!isActorAdmin && !isActorSuperAdmin) {
            throw new org.springframework.security.access.AccessDeniedException("Access denied: only Administrators or Super Administrators can modify employee roles.");
        }

        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        boolean isTargetSuperAdmin = "SUPER_ADMIN".equalsIgnoreCase(employee.getSystemRole()) ||
                "SUPER_ADMIN".equalsIgnoreCase(employee.getRole()) ||
                "admin@company.com".equalsIgnoreCase(employee.getEmail());

        boolean isTargetAdmin = isTargetSuperAdmin || "ADMIN".equalsIgnoreCase(employee.getSystemRole());

        // 1. Guard against modifying or demoting Super Admin
        if (isTargetSuperAdmin) {
            if (!isActorSuperAdmin || "admin@company.com".equalsIgnoreCase(employee.getEmail())) {
                throw new org.springframework.security.access.AccessDeniedException("Super Administrator account cannot be modified or demoted.");
            }
        }

        // 2. Guard for regular Admin actor
        if (!isActorSuperAdmin) {
            // Admin cannot change another Admin's role or permissions, nor Super Admin's
            if (isTargetAdmin) {
                throw new org.springframework.security.access.AccessDeniedException("Admins cannot modify, demote, or revoke roles of other Admins or Super Admins. Only Super Admin has this privilege.");
            }
            // Admin cannot grant Super Admin access (only 1 single root Super Admin exists)
            if (dto.getSystemRole() != null && "SUPER_ADMIN".equalsIgnoreCase(dto.getSystemRole())) {
                throw new org.springframework.security.access.AccessDeniedException("Admins cannot assign the Super Admin role.");
            }
            if (dto.getRole() != null && "SUPER_ADMIN".equalsIgnoreCase(dto.getRole())) {
                throw new org.springframework.security.access.AccessDeniedException("Admins cannot assign the Super Admin role.");
            }
            // Co-Leader Rule: An Admin CAN promote a non-admin employee to ADMIN!
            // But an Admin cannot demote any Admin (blocked by isTargetAdmin check above).
        }

        // Apply functional role if provided
        if (dto.getRole() != null && !dto.getRole().isBlank()) {
            String newRole = dto.getRole().trim().toUpperCase().replace("ROLE_", "");
            if (!"SUPER_ADMIN".equalsIgnoreCase(newRole) && !"ADMIN".equalsIgnoreCase(newRole)) {
                employee.setRole(newRole);
            }
        }

        // Apply system role if provided
        if (dto.getSystemRole() != null && !dto.getSystemRole().isBlank()) {
            String newSystemRole = dto.getSystemRole().trim().toUpperCase().replace("ROLE_", "");
            if ("SUPER_ADMIN".equalsIgnoreCase(newSystemRole)) {
                if (isActorSuperAdmin) {
                    employee.setSystemRole("SUPER_ADMIN");
                } else {
                    throw new org.springframework.security.access.AccessDeniedException("Only Super Admin can assign the Super Admin role.");
                }
            } else if ("ADMIN".equalsIgnoreCase(newSystemRole)) {
                // Allowed for both Super Admin and Admin (Co-Leader promotion)
                employee.setSystemRole("ADMIN");
            } else if ("NONE".equalsIgnoreCase(newSystemRole)) {
                // Setting to NONE for an existing Admin is already blocked for regular admins by isTargetAdmin
                employee.setSystemRole("NONE");
            } else {
                employee.setSystemRole(newSystemRole);
            }
        }

        employeeRepository.save(employee);

        // Synchronize corresponding User entity if it exists
        userRepository.findByEmail(employee.getEmail()).ifPresent(user -> {
            if (dto.getRole() != null && !dto.getRole().isBlank()) {
                String newRole = dto.getRole().trim().toUpperCase().replace("ROLE_", "");
                if (!"SUPER_ADMIN".equalsIgnoreCase(newRole) && !"ADMIN".equalsIgnoreCase(newRole)) {
                    user.setRole("ROLE_" + newRole);
                }
            }
            if (dto.getSystemRole() != null && !dto.getSystemRole().isBlank()) {
                String newSystemRole = dto.getSystemRole().trim().toUpperCase().replace("ROLE_", "");
                if ("SUPER_ADMIN".equalsIgnoreCase(newSystemRole)) {
                    if (isActorSuperAdmin) {
                        user.setSystemRole("SUPER_ADMIN");
                    }
                } else {
                    user.setSystemRole(newSystemRole);
                }
            }
            userRepository.save(user);
        });

        // Atomically synchronize granular permissions in employee_authorities
        employeeAuthorityRepository.deleteByEmployeeId(employeeId);
        if (dto.getAuthorities() != null && !dto.getAuthorities().isEmpty()) {
            List<EmployeeAuthority> authoritiesToSave = dto.getAuthorities().stream()
                    .filter(auth -> auth != null && !auth.isBlank())
                    .map(auth -> EmployeeAuthority.builder()
                            .employeeId(employeeId)
                            .authority(auth.trim().toUpperCase())
                            .grantedBy(actorEmail)
                            .grantedAt(LocalDateTime.now())
                            .build())
                    .toList();
            employeeAuthorityRepository.saveAll(authoritiesToSave);
        }

        jwtUtils.revokeUserTokens(employee.getEmail());

        log.info("Elevated role/authorities for employeeId={} (email={}) by actor={}. FunctionalRole={}, SystemRole={}, authorities={}",
                employeeId, employee.getEmail(), actorEmail, employee.getRole(), employee.getSystemRole(), dto.getAuthorities());

        try {
            List<String> updatedAuthorities = employeeAuthorityRepository.findAuthoritiesByEmployeeId(employeeId);
            permissionWebSocketSessionManager.sendPermissionUpdate(employeeId, java.util.Map.of(
                    "type", "PERMISSIONS_UPDATED",
                    "employeeId", employeeId,
                    "role", employee.getRole() != null ? employee.getRole() : "EMPLOYEE",
                    "systemRole", employee.getSystemRole() != null ? employee.getSystemRole() : "NONE",
                    "authorities", updatedAuthorities,
                    "timestamp", System.currentTimeMillis()
            ));
        } catch (Exception e) {
            log.warn("Failed to dispatch elevation WebSocket event for employeeId {}: {}", employeeId, e.getMessage());
        }

        return mapToDetailDto(employee);
    }

    private EmployeeDetailDto mapToDetailDto(Employee employee) {
        String managerName = null;
        Long managerId = null;
        if (employee.getManager() != null) {
            managerId = employee.getManager().getId();
            managerName = employee.getManager().getFirstName() + " " + employee.getManager().getLastName();
        }

        List<String> authorities = employeeAuthorityRepository.findAuthoritiesByEmployeeId(employee.getId());
        String todayStatus = computeTodayStatus(employee);
        int leaveBalance = computeLeaveBalance(employee.getId());

        Boolean isActivated = null;
        String accountStatus = null;
        if (employee.getEmail() != null && !employee.getEmail().isBlank()) {
            var uOpt = userRepository.findByEmail(employee.getEmail().trim().toLowerCase());
            if (uOpt.isPresent()) {
                isActivated = uOpt.get().getIsActivated();
                accountStatus = uOpt.get().getAccountStatus();
            }
        }

        EmployeeDetailDto dto = EmployeeDetailDto.builder()
                .id(employee.getId())
                .employeeCode(employee.getEmployeeCode())
                .firstName(employee.getFirstName())
                .lastName(employee.getLastName())
                .email(employee.getEmail())
                .department(employee.getDepartment())
                .designation(employee.getDesignation())
                .role(employee.getRole())
                .roleFormatted(TextFormatter.formatRole(employee.getRole()))
                .systemRole(employee.getSystemRole())
                .joiningDate(employee.getJoiningDate())
                .relievingDate(employee.getRelievingDate())
                .employmentType(employee.getEmploymentType())
                .status(employee.getStatus())
                .statusFormatted(TextFormatter.formatStatus(employee.getStatus()))
                .isProbation(employee.getIsProbation())
                .probationStartDate(employee.getProbationStartDate())
                .probationDurationMonths(employee.getProbationDurationMonths())
                .probationEndDate(employee.getProbationEndDate())
                .isProbationActive(employee.isProbationActive(LocalDate.now()))
                .isProbationOverdue(employee.isProbationOverdue(LocalDate.now()))
                .isNoticePeriod(employee.getIsNoticePeriod())
                .noticeStartDate(employee.getNoticeStartDate())
                .noticeDurationDays(employee.getNoticeDurationDays())
                .noticeEndDate(employee.getNoticeEndDate())
                .isNoticePeriodActive(employee.isNoticePeriodActive(LocalDate.now()))
                .isNoticePeriodOverdue(employee.isNoticePeriodOverdue(LocalDate.now()))
                .phoneNumber(employee.getPhoneNumber())
                .dateOfBirth(employee.getDateOfBirth())
                .gender(employee.getGender())
                .address(employee.getAddress())
                .emergencyContactName(employee.getEmergencyContactName())
                .emergencyContactPhone(employee.getEmergencyContactPhone())
                .biometricName(employee.getBiometricName())
                .lateArrivalAllowedUntil(employee.getLateArrivalAllowedUntil())
                .earlyOutAllowedAfter(employee.getEarlyOutAllowedAfter())
                .isAttendanceTracked(employee.getIsAttendanceTracked() != null ? employee.getIsAttendanceTracked() : true)
                .departmentCategory(employee.getDepartmentCategory())
                .managerId(managerId)
                .managerName(managerName)
                .todayAttendanceStatus(todayStatus)
                .todayAttendanceStatusFormatted(TextFormatter.formatStatus(todayStatus))
                .leaveBalance(leaveBalance)
                .hasTambolaAccess(Boolean.TRUE.equals(employee.getHasTambolaAccess()))
                .isActivated(isActivated)
                .accountStatus(accountStatus)
                .accountStatusFormatted(TextFormatter.formatStatus(accountStatus))
                .profilePictureUrl(employee.getProfilePictureUrl())
                .authorities(authorities)
                .build();

        // ── PII MASKING DEFENSE-IN-DEPTH ──────────────────────────────────────────
        // Only SUPER_ADMIN, ADMIN, HR, direct manager (for operational fields), or the employee themselves see sensitive data.
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean hasHttpAuth = auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal());
        boolean isPrivilegedOrSelf = false;
        boolean isDirectManager = false;
        if (hasHttpAuth) {
            boolean hasPrivilege = auth.getAuthorities().stream().anyMatch(a ->
                    "ROLE_SUPER_ADMIN".equals(a.getAuthority())
                    || "ROLE_ADMIN".equals(a.getAuthority())
                    || "ROLE_HR".equals(a.getAuthority())
            );
            boolean isSelf = false;
            String callerEmail = null;
            Object principal = auth.getPrincipal();
            if (principal instanceof com.example.hr_management_backend.core.security.UserPrincipal up) {
                isSelf = up.getEmployeeId() != null && up.getEmployeeId().equals(employee.getId());
                callerEmail = up.getEmail();
                if (!isSelf && callerEmail != null && employee.getEmail() != null) {
                    isSelf = callerEmail.trim().equalsIgnoreCase(employee.getEmail().trim());
                }
            } else if (auth.getName() != null) {
                callerEmail = auth.getName();
                if (employee.getEmail() != null) {
                    isSelf = callerEmail.trim().equalsIgnoreCase(employee.getEmail().trim());
                }
            }
            if (callerEmail != null && employee.getManager() != null && employee.getManager().getEmail() != null) {
                isDirectManager = callerEmail.trim().equalsIgnoreCase(employee.getManager().getEmail().trim());
            }
            isPrivilegedOrSelf = hasPrivilege || isSelf;
        }

        if (!isPrivilegedOrSelf) {
            dto.setAddress(null);
            dto.setPhoneNumber(null);
            dto.setDateOfBirth(null);
            dto.setEmergencyContactName(null);
            dto.setEmergencyContactPhone(null);
            dto.setBiometricName(null);
            if (hasHttpAuth && !isDirectManager) {
                dto.setLateArrivalAllowedUntil(null);
                dto.setEarlyOutAllowedAfter(null);
                dto.setLeaveBalance(null);
                dto.setTodayAttendanceStatus(null);
                dto.setTodayAttendanceStatusFormatted(null);
                dto.setIsActivated(null);
                dto.setAccountStatus(null);
                dto.setAccountStatusFormatted(null);
                dto.setAuthorities(java.util.Collections.emptyList());
            }
        }

        return dto;
    }

    @Override
    @Transactional
    public void sendCredentials(Long employeeId) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        String cleanEmail = employee.getEmail() != null ? employee.getEmail().trim().toLowerCase() : "";
        User user = userRepository.findByEmail(cleanEmail).orElse(null);

        // Active Employee Guard: Do not re-issue activation keys if already active
        if (user != null && Boolean.TRUE.equals(user.getIsActivated()) && "ACTIVE".equalsIgnoreCase(user.getAccountStatus())) {
            throw new IllegalStateException("Employee account is already active! If they forgot their password, please use the Reset Password feature.");
        }

        if (user == null) {
            String role = employee.getRole() != null ? employee.getRole() : "EMPLOYEE";
            if (!role.startsWith("ROLE_")) {
                role = "ROLE_" + role;
            }
            user = User.builder()
                    .email(cleanEmail)
                    .password(passwordEncoder.encode("Init@" + System.currentTimeMillis()))
                    .role(role)
                    .systemRole(employee.getSystemRole() != null ? employee.getSystemRole() : "NONE")
                    .employeeId(employee.getId())
                    .isActivated(false)
                    .accountStatus("PENDING_ACTIVATION")
                    .build();
            user = userRepository.save(user);
        } else {
            user.setIsActivated(false);
            user.setAccountStatus("PENDING_ACTIVATION");
            user = userRepository.save(user);
        }

        sendActivationKeyForUser(user, employee);
    }
}

