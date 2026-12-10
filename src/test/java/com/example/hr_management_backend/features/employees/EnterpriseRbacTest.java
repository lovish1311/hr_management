package com.example.hr_management_backend.features.employees;

import com.example.hr_management_backend.core.security.CustomUserDetailsService;
import com.example.hr_management_backend.features.auth.model.User;
import com.example.hr_management_backend.features.auth.repository.UserRepository;
import com.example.hr_management_backend.features.employees.dto.ElevateEmployeeDto;
import com.example.hr_management_backend.features.employees.dto.EmployeeDetailDto;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeAuthorityRepository;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.employees.service.EmployeeService;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository;
import com.example.hr_management_backend.features.leaves.service.LeaveService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
public class EnterpriseRbacTest {

    @Autowired
    private EmployeeService employeeService;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private EmployeeAuthorityRepository employeeAuthorityRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CustomUserDetailsService userDetailsService;

    @Autowired
    private LeaveService leaveService;

    @Autowired
    private LeaveRequestRepository leaveRequestRepository;

    @Autowired
    private com.example.hr_management_backend.features.auth.service.AuthService authService;

    @Autowired
    private com.example.hr_management_backend.features.performance.service.PerformanceService performanceService;

    @Autowired
    private com.example.hr_management_backend.features.attendance.controller.AttendanceController attendanceController;

    private Employee employee1;
    private Employee employee2;

    @BeforeEach
    void setUp() {
        employee1 = employeeRepository.findByEmail("rbac1@company.com").orElseGet(() ->
                employeeRepository.save(Employee.builder()
                        .email("rbac1@company.com")
                        .firstName("Rbac")
                        .lastName("One")
                        .role("EMPLOYEE")
                        .employeeCode("RBAC01")
                        .build())
        );

        userRepository.findByEmail("rbac1@company.com").ifPresentOrElse(
                u -> {
                    u.setIsActivated(true);
                    u.setAccountStatus("ACTIVE");
                    userRepository.save(u);
                },
                () -> userRepository.save(User.builder()
                        .email("rbac1@company.com")
                        .password("pass123")
                        .role("ROLE_EMPLOYEE")
                        .employeeId(employee1.getId())
                        .isActivated(true)
                        .accountStatus("ACTIVE")
                        .build())
        );

        employee2 = employeeRepository.findByEmail("rbac2@company.com").orElseGet(() ->
                employeeRepository.save(Employee.builder()
                        .email("rbac2@company.com")
                        .firstName("Rbac")
                        .lastName("Two")
                        .role("EMPLOYEE")
                        .employeeCode("RBAC02")
                        .build())
        );

        userRepository.findByEmail("rbac2@company.com").ifPresentOrElse(
                u -> {
                    u.setIsActivated(true);
                    u.setAccountStatus("ACTIVE");
                    userRepository.save(u);
                },
                () -> userRepository.save(User.builder()
                        .email("rbac2@company.com")
                        .password("pass123")
                        .role("ROLE_EMPLOYEE")
                        .employeeId(employee2.getId())
                        .isActivated(true)
                        .accountStatus("ACTIVE")
                        .build())
        );
    }

    @Test
    @DisplayName("Super Admin can elevate employee to Manager with PAYROLL_MANAGE and LEAVE_APPROVE_ALL")
    void testElevateRoleAndAssignGranularAuthorities() {
        ElevateEmployeeDto dto = ElevateEmployeeDto.builder()
                .role("MANAGER")
                .authorities(List.of("PAYROLL_MANAGE", "LEAVE_APPROVE_ALL"))
                .build();

        EmployeeDetailDto updated = employeeService.elevateRoleAndPermissions(employee1.getId(), dto, "admin@company.com");

        assertEquals("MANAGER", updated.getRole());
        assertTrue(updated.getAuthorities().contains("PAYROLL_MANAGE"));
        assertTrue(updated.getAuthorities().contains("LEAVE_APPROVE_ALL"));

        // Verify repository direct queries
        assertTrue(employeeAuthorityRepository.existsByEmployeeIdAndAuthority(employee1.getId(), "PAYROLL_MANAGE"));
        assertTrue(employeeAuthorityRepository.existsByEmployeeIdAndAuthority(employee1.getId(), "LEAVE_APPROVE_ALL"));

        // Verify User entity sync
        User updatedUser = userRepository.findByEmail(employee1.getEmail()).orElseThrow();
        assertEquals("ROLE_MANAGER", updatedUser.getRole());

        // Verify Spring Security UserDetails loading
        UserDetails userDetails = userDetailsService.loadUserByUsername(employee1.getEmail());
        assertTrue(userDetails.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_MANAGER")));
        assertTrue(userDetails.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("PAYROLL_MANAGE")));
        assertTrue(userDetails.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("LEAVE_APPROVE_ALL")));
    }

    @Test
    @DisplayName("Employee granted LEAVE_APPROVE_ALL can approve another employee's leave")
    void testLeaveApproveAllCanApproveOther() {
        // Grant LEAVE_APPROVE_ALL to employee1
        employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder()
                        .role("EMPLOYEE")
                        .authorities(List.of("LEAVE_APPROVE_ALL"))
                        .build(),
                "admin@company.com"
        );

        // Employee2 applies for leave
        LeaveRequest leave = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(employee2.getId())
                .startDate(LocalDate.now().plusDays(2))
                .endDate(LocalDate.now().plusDays(3))
                .leaveType("CASUAL")
                .status("PENDING")
                .totalDays(2.0)
                .build());

        // Employee1 approves employee2's leave using LEAVE_APPROVE_ALL
        LeaveRequest updated = leaveService.updateStatus(leave.getId(), "APPROVED", null, employee1.getEmail());

        assertEquals("APPROVED", updated.getStatus());
        assertEquals(employee1.getId(), updated.getApprovedBy());
    }

    @Test
    @DisplayName("Employee with LEAVE_APPROVE_ALL strictly CANNOT approve their own leave")
    void testLeaveApproveAllCannotSelfApprove() {
        // Grant LEAVE_APPROVE_ALL to employee1
        employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder()
                        .role("MANAGER")
                        .authorities(List.of("LEAVE_APPROVE_ALL"))
                        .build(),
                "admin@company.com"
        );

        // Employee1 applies for leave
        LeaveRequest leave = leaveRequestRepository.save(LeaveRequest.builder()
                .employeeId(employee1.getId())
                .startDate(LocalDate.now().plusDays(4))
                .endDate(LocalDate.now().plusDays(5))
                .leaveType("CASUAL")
                .status("PENDING")
                .totalDays(2.0)
                .build());

        // Employee1 attempts to approve own leave -> must throw AccessDeniedException
        assertThrows(AccessDeniedException.class, () -> {
            leaveService.updateStatus(leave.getId(), "APPROVED", null, employee1.getEmail());
        });
    }

    @Test
    @DisplayName("Revoking authority removes it atomically from repository")
    void testRevokeAuthority() {
        // Assign both authorities
        employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder()
                        .role("MANAGER")
                        .authorities(List.of("PAYROLL_MANAGE", "LEAVE_APPROVE_ALL"))
                        .build(),
                "admin@company.com"
        );

        // Now update with only PAYROLL_MANAGE
        EmployeeDetailDto updated = employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder()
                        .role("MANAGER")
                        .authorities(List.of("PAYROLL_MANAGE"))
                        .build(),
                "admin@company.com"
        );

        assertTrue(updated.getAuthorities().contains("PAYROLL_MANAGE"));
        assertFalse(updated.getAuthorities().contains("LEAVE_APPROVE_ALL"));
        assertFalse(employeeAuthorityRepository.existsByEmployeeIdAndAuthority(employee1.getId(), "LEAVE_APPROVE_ALL"));
    }

    @Test
    @DisplayName("Super Admin can grant ADMIN alongside functional role MANAGER")
    void testSuperAdminPromotesEmployeeToAdminAlongsideFunctionalRole() {
        ElevateEmployeeDto dto = ElevateEmployeeDto.builder()
                .role("MANAGER")
                .systemRole("ADMIN")
                .authorities(List.of("PAYROLL_MANAGE"))
                .build();

        EmployeeDetailDto updated = employeeService.elevateRoleAndPermissions(employee1.getId(), dto, "admin@company.com");

        assertEquals("MANAGER", updated.getRole());
        assertEquals("ADMIN", updated.getSystemRole());

        // Verify User entity sync
        User user = userRepository.findByEmail(employee1.getEmail()).orElseThrow();
        assertEquals("ROLE_MANAGER", user.getRole());
        assertEquals("ADMIN", user.getSystemRole());

        // Verify UserDetails has both ROLE_MANAGER and ROLE_ADMIN
        UserDetails userDetails = userDetailsService.loadUserByUsername(employee1.getEmail());
        assertTrue(userDetails.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_MANAGER")));
        assertTrue(userDetails.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")));
    }

    @Test
    @DisplayName("Admin actor CANNOT modify another Admin's role or permissions")
    void testAdminCannotModifyAnotherAdmin() {
        // Super Admin makes both employee1 and employee2 ADMINs
        employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder().role("MANAGER").systemRole("ADMIN").build(),
                "admin@company.com"
        );
        employeeService.elevateRoleAndPermissions(
                employee2.getId(),
                ElevateEmployeeDto.builder().role("HR").systemRole("ADMIN").build(),
                "admin@company.com"
        );

        // Employee1 (Admin) attempts to change Employee2 (Admin) -> Must fail
        ElevateEmployeeDto attempt = ElevateEmployeeDto.builder().role("EMPLOYEE").build();
        assertThrows(AccessDeniedException.class, () -> {
            employeeService.elevateRoleAndPermissions(employee2.getId(), attempt, employee1.getEmail());
        });
    }

    @Test
    @DisplayName("Admin actor CAN grant Admin status to employee (co-leader pattern) but CANNOT demote or revoke Admin")
    void testAdminCanGrantAdminStatusToEmployeeButCannotDemoteAdmin() {
        // Super Admin makes employee1 an ADMIN
        employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder().role("MANAGER").systemRole("ADMIN").build(),
                "admin@company.com"
        );

        // 1. Employee1 (Admin) promotes employee2 (regular employee) to ADMIN -> Must SUCCEED (Co-Leader promotion)
        ElevateEmployeeDto promoteDto = ElevateEmployeeDto.builder().systemRole("ADMIN").build();
        EmployeeDetailDto promoted = employeeService.elevateRoleAndPermissions(employee2.getId(), promoteDto, employee1.getEmail());
        assertEquals("ADMIN", promoted.getSystemRole());

        // 2. Employee1 (Admin) attempts to demote or revoke Employee2 (now an Admin) to NONE -> Must FAIL
        ElevateEmployeeDto demoteDto = ElevateEmployeeDto.builder().systemRole("NONE").build();
        assertThrows(AccessDeniedException.class, () -> {
            employeeService.elevateRoleAndPermissions(employee2.getId(), demoteDto, employee1.getEmail());
        });

        // 3. Employee1 (Admin) attempts to assign Super Admin to employee2 -> Must FAIL
        ElevateEmployeeDto superAdminDto = ElevateEmployeeDto.builder().systemRole("SUPER_ADMIN").build();
        assertThrows(AccessDeniedException.class, () -> {
            employeeService.elevateRoleAndPermissions(employee2.getId(), superAdminDto, employee1.getEmail());
        });

        // 4. Super Admin can demote employee2 back to NONE -> Must SUCCEED
        EmployeeDetailDto demotedBySuperAdmin = employeeService.elevateRoleAndPermissions(
                employee2.getId(),
                ElevateEmployeeDto.builder().systemRole("NONE").build(),
                "admin@company.com"
        );
        assertEquals("NONE", demotedBySuperAdmin.getSystemRole());
    }

    @Test
    @DisplayName("Admin actor CANNOT modify Super Admin")
    void testAdminCannotModifySuperAdmin() {
        // Super Admin makes employee1 an ADMIN
        employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder().role("MANAGER").systemRole("ADMIN").build(),
                "admin@company.com"
        );

        Employee adminEmp = employeeRepository.findByEmail("admin@company.com").orElseGet(() ->
                employeeRepository.save(Employee.builder()
                        .email("admin@company.com")
                        .firstName("System")
                        .lastName("Admin")
                        .role("SUPER_ADMIN")
                        .systemRole("SUPER_ADMIN")
                        .employeeCode("EMP-001")
                        .build())
        );

        // Employee1 (Admin) attempts to demote Super Admin -> Must fail
        ElevateEmployeeDto attempt = ElevateEmployeeDto.builder().role("EMPLOYEE").systemRole("NONE").build();
        assertThrows(AccessDeniedException.class, () -> {
            employeeService.elevateRoleAndPermissions(adminEmp.getId(), attempt, employee1.getEmail());
        });
    }

    @Test
    @DisplayName("Admin actor CAN modify regular non-admin employee functional role and permissions")
    void testAdminCanModifyRegularEmployeeFunctionalRoleAndPermissions() {
        // Super Admin makes employee1 an ADMIN
        employeeService.elevateRoleAndPermissions(
                employee1.getId(),
                ElevateEmployeeDto.builder().role("MANAGER").systemRole("ADMIN").build(),
                "admin@company.com"
        );

        // Employee1 (Admin) updates employee2 (regular) functional role to MANAGER and grants PAYROLL_MANAGE
        ElevateEmployeeDto updateDto = ElevateEmployeeDto.builder()
                .role("MANAGER")
                .authorities(List.of("PAYROLL_MANAGE"))
                .build();

        EmployeeDetailDto result = employeeService.elevateRoleAndPermissions(employee2.getId(), updateDto, employee1.getEmail());

        assertEquals("MANAGER", result.getRole());
        assertEquals("NONE", result.getSystemRole());
        assertTrue(result.getAuthorities().contains("PAYROLL_MANAGE"));
    }

    @Test
    @DisplayName("Employee PII Masking: Unprivileged callers cannot view private personal data")
    void testEmployeePiiMaskingForUnprivilegedCaller() {
        employee2.setAddress("123 Secret Lane, Metropolis");
        employee2.setPhoneNumber("9876543210");
        employee2.setEmergencyContactName("Parent");
        employee2.setEmergencyContactPhone("9123456789");
        employee2.setDateOfBirth(LocalDate.of(1995, 5, 20));
        employeeRepository.save(employee2);

        // Scenario A: Unauthenticated/Regular peer caller -> PII is masked
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        com.example.hr_management_backend.core.security.UserPrincipal.builder()
                                .id(999L)
                                .email("peer@company.com")
                                .employeeId(employee1.getId())
                                .authorities(List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_EMPLOYEE")))
                                .build(),
                        null,
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_EMPLOYEE"))
                )
        );

        EmployeeDetailDto maskedDto = employeeService.getEmployeeDetail(employee2.getId());
        assertNull(maskedDto.getAddress(), "Peer should not see employee address");
        assertNull(maskedDto.getPhoneNumber(), "Peer should not see employee phone number");
        assertNull(maskedDto.getEmergencyContactName(), "Peer should not see emergency contact name");
        assertNull(maskedDto.getEmergencyContactPhone(), "Peer should not see emergency contact phone");
        assertNull(maskedDto.getDateOfBirth(), "Peer should not see date of birth");

        // Scenario B: Employee accessing own profile -> PII is fully visible
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        com.example.hr_management_backend.core.security.UserPrincipal.builder()
                                .id(employee2.getId())
                                .email(employee2.getEmail())
                                .employeeId(employee2.getId())
                                .authorities(List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_EMPLOYEE")))
                                .build(),
                        null,
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_EMPLOYEE"))
                )
        );

        EmployeeDetailDto selfDto = employeeService.getEmployeeDetail(employee2.getId());
        assertEquals("123 Secret Lane, Metropolis", selfDto.getAddress());
        assertEquals("9876543210", selfDto.getPhoneNumber());
        assertEquals("Parent", selfDto.getEmergencyContactName());
        assertEquals("9123456789", selfDto.getEmergencyContactPhone());
        assertEquals(LocalDate.of(1995, 5, 20), selfDto.getDateOfBirth());
    }

    @Test
    @DisplayName("Create employee: SUPER_ADMIN role assignment is strictly rejected")
    void testCreateEmployee_SuperAdminRole_Rejected() {
        var emp = com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("Hacker")
                .lastName("Root")
                .email("hacker.root@company.com")
                .role("SUPER_ADMIN")
                .build();

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            employeeService.createEmployee(emp);
        });
        assertTrue(ex.getMessage().contains("SUPER_ADMIN role cannot be assigned"));
    }

    @Test
    @DisplayName("Create employee: ADMIN role sets systemRole to ADMIN")
    void testCreateEmployee_AdminRole_SetsAdminSystemRole() {
        var emp = com.example.hr_management_backend.features.employees.model.Employee.builder()
                .employeeCode("EMP-ADMIN-01")
                .firstName("New")
                .lastName("Admin")
                .email("new.admin@company.com")
                .role("ADMIN")
                .build();

        var created = employeeService.createEmployee(emp);
        assertNotNull(created.getId());
        assertEquals("ADMIN", created.getRole());
        assertEquals("ADMIN", created.getSystemRole());

        // Clean up
        employeeRepository.delete(created);
    }

    @Test
    @DisplayName("Assign manager: Regular EMPLOYEE cannot be assigned as manager and is not auto-elevated")
    void testAssignManager_RegularEmployee_ThrowsIllegalArgumentException() {
        // employee2 is a regular EMPLOYEE
        employee2.setRole("EMPLOYEE");
        employee2.setSystemRole("NONE");
        employeeRepository.save(employee2);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            employeeService.assignManager(employee1.getId(), employee2.getId());
        });
        assertTrue(ex.getMessage().contains("Only employees with MANAGER, HR, or ADMIN roles can be assigned"));
        // Verify employee2 was NOT mutated/elevated
        var unchangedEmp2 = employeeRepository.findById(employee2.getId()).orElseThrow();
        assertEquals("EMPLOYEE", unchangedEmp2.getRole());
    }

    @Test
    @DisplayName("Assign manager: Self-assignment is rejected")
    void testAssignManager_SelfAssignment_ThrowsIllegalArgumentException() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            employeeService.assignManager(employee1.getId(), employee1.getId());
        });
        assertTrue(ex.getMessage().contains("cannot be assigned as their own manager"));
    }

    @Test
    @DisplayName("Assign manager: MANAGER role is accepted and null unassigns")
    void testAssignManager_ManagerRole_AcceptedAndUnassigned() {
        employee2.setRole("MANAGER");
        employeeRepository.save(employee2);

        var summary = employeeService.assignManager(employee1.getId(), employee2.getId());
        assertEquals(employee2.getId(), summary.getManagerId());

        // Now unassign
        var unassignedSummary = employeeService.assignManager(employee1.getId(), null);
        assertNull(unassignedSummary.getManagerId());
    }

    @Test
    @DisplayName("Regression: Partial update preserves biometric/tracking fields; demotion clears systemRole; PerformanceService & AttendanceController enforce authorization")
    void testSecurityAndPartialUpdateRegressions() {
        // 1. Partial update preserves omitted biometricName, lateArrivalAllowedUntil, and isAttendanceTracked=false
        employee1.setBiometricName("RBAC_BIO");
        employee1.setLateArrivalAllowedUntil(java.time.LocalTime.of(10, 45));
        employee1.setIsAttendanceTracked(false);
        employeeRepository.save(employee1);

        Employee partialUpdate = Employee.builder().phoneNumber("+91-9999999999").build();
        partialUpdate.setIsAttendanceTracked(null);
        Employee updated = employeeService.updateEmployee(employee1.getId(), partialUpdate);
        assertEquals("RBAC_BIO", updated.getBiometricName());
        assertEquals(java.time.LocalTime.of(10, 45), updated.getLateArrivalAllowedUntil());
        assertFalse(Boolean.TRUE.equals(updated.getIsAttendanceTracked()));

        // 2. Role demotion via AuthService.updateUserRole clears ADMIN systemRole cleanly
        User user1 = userRepository.findByEmail(employee1.getEmail()).orElseThrow();
        authService.updateUserRole(user1.getId(), "ADMIN");
        assertEquals("ADMIN", userRepository.findById(user1.getId()).orElseThrow().getSystemRole());
        authService.updateUserRole(user1.getId(), "EMPLOYEE");
        assertEquals("NONE", userRepository.findById(user1.getId()).orElseThrow().getSystemRole());
        assertEquals("NONE", employeeRepository.findById(employee1.getId()).orElseThrow().getSystemRole());

        // 3. PerformanceService rejects out-of-range score (outside 1..5)
        var badReview = new com.example.hr_management_backend.features.performance.model.PerformanceReview(
                null, employee1.getId(), "Q4-2026", 9, "Invalid score");
        assertThrows(IllegalArgumentException.class, () -> performanceService.submitReview(badReview));

        // 4. AttendanceController rejects manual check-in time override for regular EMPLOYEE
        var empAuth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                employee1.getEmail(), null, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_EMPLOYEE")));
        try {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(empAuth);
            assertThrows(AccessDeniedException.class, () ->
                    attendanceController.checkIn(employee1.getId(), java.time.LocalTime.of(9, 55), empAuth));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @DisplayName("Security Deep-Dive: Bank fields WRITE_ONLY, createEmployee ignores forged ID, peer PII masked, /me blocks anonymousUser")
    void testDeepSecurityHardeningBankFieldsPiiMaskingIdOverwriteAndAnonymousMe() throws Exception {
        // 1. Bank account / IFSC omitted from serialized Employee JSON
        Employee empWithBank = Employee.builder()
                .id(employee1.getId())
                .firstName("Bank")
                .lastName("Safe")
                .email("bank.safe@company.com")
                .bankAccountNumber("123456789012")
                .ifscCode("HDFC0001234")
                .build();
        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .writeValueAsString(empWithBank);
        assertFalse(json.contains("123456789012"), "bankAccountNumber must never serialize in JSON responses");
        assertFalse(json.contains("HDFC0001234"), "ifscCode must never serialize in JSON responses");

        // 2. Forged ID on createEmployee creates a brand-new row instead of overwriting existing employee
        String origEmail = employee1.getEmail();
        Employee forged = Employee.builder()
                .id(employee1.getId())
                .firstName("New")
                .lastName("Hire")
                .email("newhire." + java.util.UUID.randomUUID() + "@company.com")
                .role("EMPLOYEE")
                .build();
        Employee created = employeeService.createEmployee(forged);
        assertNotEquals(employee1.getId(), created.getId());
        assertEquals(origEmail, employeeRepository.findById(employee1.getId()).orElseThrow().getEmail());

        // 3. Regular EMPLOYEE viewing another employee's detail gets leaveBalance, authorities, and attendance waivers masked
        employee2.setLateArrivalAllowedUntil(java.time.LocalTime.of(11, 30));
        employeeRepository.save(employee2);
        var callerPrincipal = com.example.hr_management_backend.core.security.UserPrincipal.builder()
                .id(1L).email(employee1.getEmail()).employeeId(employee1.getId())
                .authorities(List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_EMPLOYEE")))
                .build();
        var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                callerPrincipal, null, callerPrincipal.getAuthorities());
        try {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
            EmployeeDetailDto peerView = employeeService.getEmployeeDetail(employee2.getId());
            assertNull(peerView.getLateArrivalAllowedUntil());
            assertNull(peerView.getLeaveBalance());
            assertNull(peerView.getAccountStatus());
            assertTrue(peerView.getAuthorities().isEmpty());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }

        // 4. AuthController /api/auth/me returns 401 (never 500) for Spring AnonymousAuthenticationToken
        var anonAuth = new org.springframework.security.authentication.AnonymousAuthenticationToken(
                "key", "anonymousUser", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ANONYMOUS")));
        try {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(anonAuth);
            var authController = new com.example.hr_management_backend.features.auth.controller.AuthController(authService);
            var resp = authController.getCurrentUser();
            assertEquals(401, resp.getStatusCode().value());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }
}
