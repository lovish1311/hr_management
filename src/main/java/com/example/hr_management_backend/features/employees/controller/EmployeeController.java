package com.example.hr_management_backend.features.employees.controller;

import com.example.hr_management_backend.features.employees.dto.AssignManagerDto;
import com.example.hr_management_backend.features.employees.dto.EmployeeDetailDto;
import com.example.hr_management_backend.features.employees.dto.EmployeeSummaryDto;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.StarredPeerRepository;
import com.example.hr_management_backend.features.employees.service.EmployeeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping({"/api/v1/employees", "/api/employees"})
@RequiredArgsConstructor
public class EmployeeController {

    private final EmployeeService employeeService;

    @PostMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Employee> createEmployee(@RequestBody Employee employee) {
        return ResponseEntity.ok(employeeService.createEmployee(employee));
    }

    @GetMapping
    public ResponseEntity<List<EmployeeSummaryDto>> getAllEmployees(
            org.springframework.security.core.Authentication auth) {
        return ResponseEntity.ok(scopeSummariesForCaller(employeeService.getAllEmployeesSummary(), auth));
    }

    @GetMapping("/search")
    public ResponseEntity<Page<EmployeeSummaryDto>> searchEmployees(
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            org.springframework.security.core.Authentication auth) {
        Page<EmployeeSummaryDto> result = employeeService.searchEmployees(query, department, page, size);
        if (isDirectorySensitiveViewer(auth)) {
            return ResponseEntity.ok(result);
        }
        String callerEmail = auth != null ? auth.getName() : null;
        return ResponseEntity.ok(result.map(dto -> redactSummaryIfNeeded(dto, callerEmail)));
    }

    private boolean isDirectorySensitiveViewer(org.springframework.security.core.Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            return false;
        }
        return auth.getAuthorities().stream().anyMatch(a ->
                "ROLE_SUPER_ADMIN".equals(a.getAuthority())
                        || "ROLE_ADMIN".equals(a.getAuthority())
                        || "ROLE_HR".equals(a.getAuthority())
                        || "ROLE_MANAGER".equals(a.getAuthority()));
    }

    private List<EmployeeSummaryDto> scopeSummariesForCaller(
            List<EmployeeSummaryDto> list,
            org.springframework.security.core.Authentication auth) {
        if (list == null || list.isEmpty() || isDirectorySensitiveViewer(auth)) {
            return list;
        }
        String callerEmail = auth != null ? auth.getName() : null;
        return list.stream().map(dto -> redactSummaryIfNeeded(dto, callerEmail)).toList();
    }

    private EmployeeSummaryDto redactSummaryIfNeeded(EmployeeSummaryDto src, String callerEmail) {
        if (callerEmail != null && src.getEmail() != null && callerEmail.trim().equalsIgnoreCase(src.getEmail().trim())) {
            return src;
        }
        return EmployeeSummaryDto.builder()
                .id(src.getId())
                .employeeCode(src.getEmployeeCode())
                .firstName(src.getFirstName())
                .lastName(src.getLastName())
                .email(src.getEmail())
                .department(src.getDepartment())
                .designation(src.getDesignation())
                .role(src.getRole())
                .roleFormatted(src.getRoleFormatted())
                .systemRole(src.getSystemRole())
                .status(src.getStatus())
                .statusFormatted(src.getStatusFormatted())
                .joiningDate(src.getJoiningDate())
                .isAttendanceTracked(src.getIsAttendanceTracked())
                .departmentCategory(src.getDepartmentCategory())
                .managerId(src.getManagerId())
                .managerName(src.getManagerName())
                .profilePictureUrl(src.getProfilePictureUrl())
                .authorities(java.util.Collections.emptyList())
                .build();
    }

    @GetMapping("/{id}")
    public ResponseEntity<EmployeeDetailDto> getEmployeeById(@PathVariable Long id) {
        return ResponseEntity.ok(employeeService.getEmployeeDetail(id));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Employee> updateEmployee(@PathVariable Long id, @RequestBody Employee employeeDetails) {
        return ResponseEntity.ok(employeeService.updateEmployee(id, employeeDetails));
    }

    @PatchMapping("/{id}/manager")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeSummaryDto> assignManager(
            @PathVariable Long id,
            @Valid @RequestBody AssignManagerDto dto) {
        return ResponseEntity.ok(employeeService.assignManager(id, dto.getManagerId()));
    }

    @PatchMapping("/{id}/permissions")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeDetailDto> updatePermissions(
            @PathVariable Long id,
            @RequestBody com.example.hr_management_backend.features.employees.dto.UpdatePermissionsDto dto) {
        return ResponseEntity.ok(employeeService.updatePermissions(
                id,
                dto.getIsAttendanceTracked(),
                dto.getLateArrivalAllowedUntil(),
                dto.getEarlyOutAllowedAfter(),
                dto.getHasTambolaAccess()
        ));
    }

    @PutMapping("/{id}/elevate")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN')")
    public ResponseEntity<EmployeeDetailDto> elevateRoleAndPermissions(
            @PathVariable Long id,
            @Valid @RequestBody com.example.hr_management_backend.features.employees.dto.ElevateEmployeeDto dto,
            org.springframework.security.core.Authentication authentication) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            throw new org.springframework.security.access.AccessDeniedException("Authentication required");
        }
        String actorEmail = authentication.getName();
        return ResponseEntity.ok(employeeService.elevateRoleAndPermissions(id, dto, actorEmail));
    }

    private final StarredPeerRepository starredPeerRepository;

    @GetMapping("/starred")
    public ResponseEntity<List<Long>> getStarredPeers(
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.example.hr_management_backend.core.security.UserPrincipal principal) {
        if (principal == null || principal.getEmployeeId() == null) {
            throw new org.springframework.security.access.AccessDeniedException("Authenticated employee profile required");
        }
        Long authenticatedEmpId = principal.getEmployeeId();

        List<Long> starredIds = starredPeerRepository.findByStarrerEmployeeId(authenticatedEmpId)
                .stream()
                .map(com.example.hr_management_backend.features.employees.model.StarredPeer::getStarredEmployeeId)
                .toList();
        return ResponseEntity.ok(starredIds);
    }

    @PostMapping("/starred/{starredEmployeeId}")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<java.util.Map<String, Object>> toggleStarPeer(
            @PathVariable Long starredEmployeeId,
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.example.hr_management_backend.core.security.UserPrincipal principal) {
        if (principal == null || principal.getEmployeeId() == null) {
            throw new org.springframework.security.access.AccessDeniedException("Authenticated employee profile required");
        }
        Long authenticatedEmpId = principal.getEmployeeId();

        var existing = starredPeerRepository.findByStarrerEmployeeIdAndStarredEmployeeId(authenticatedEmpId, starredEmployeeId);
        boolean isStarred;
        if (existing.isPresent()) {
            starredPeerRepository.deleteByStarrerEmployeeIdAndStarredEmployeeId(authenticatedEmpId, starredEmployeeId);
            isStarred = false;
        } else {
            starredPeerRepository.save(com.example.hr_management_backend.features.employees.model.StarredPeer.builder()
                    .starrerEmployeeId(authenticatedEmpId)
                    .starredEmployeeId(starredEmployeeId)
                    .build());
            isStarred = true;
        }
        return ResponseEntity.ok(java.util.Map.of("starred", isStarred, "starredEmployeeId", starredEmployeeId));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Void> deleteEmployee(@PathVariable Long id) {
        employeeService.deleteEmployee(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/send-credentials")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<java.util.Map<String, String>> sendCredentials(@PathVariable Long id) {
        employeeService.sendCredentials(id);
        return ResponseEntity.ok(java.util.Map.of("message", "Credentials and activation key successfully dispatched."));
    }

    private final com.example.hr_management_backend.features.employees.service.AvatarStorageService avatarStorageService;

    /**
     * Self-service avatar upload.
     * Strictly binds to the authenticated employee ID from UserPrincipal (Zero IDOR risk).
     */
    @PostMapping(value = "/me/profile-picture", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<java.util.Map<String, String>> uploadOwnProfilePicture(
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.example.hr_management_backend.core.security.UserPrincipal principal) {
        if (principal == null || principal.getEmployeeId() == null) {
            throw new org.springframework.security.access.AccessDeniedException("No employee profile linked to current user.");
        }
        String secureUrl = avatarStorageService.uploadAvatar(principal.getEmployeeId(), file);
        return ResponseEntity.ok(java.util.Map.of("profilePictureUrl", secureUrl));
    }

    /**
     * Self-service avatar removal.
     */
    @DeleteMapping("/me/profile-picture")
    public ResponseEntity<Void> removeOwnProfilePicture(
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.example.hr_management_backend.core.security.UserPrincipal principal) {
        if (principal != null && principal.getEmployeeId() != null) {
            avatarStorageService.removeAvatar(principal.getEmployeeId());
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * Administrative avatar upload for HR / Admins.
     */
    @PostMapping(value = "/{id}/profile-picture", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<java.util.Map<String, String>> uploadEmployeeProfilePicture(
            @PathVariable Long id,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        String secureUrl = avatarStorageService.uploadAvatar(id, file);
        return ResponseEntity.ok(java.util.Map.of("profilePictureUrl", secureUrl));
    }

    /**
     * Serves local fallback avatar assets when Cloudinary CDN credentials are not provisioned.
     */
    @GetMapping("/avatars/{filename}")
    public ResponseEntity<org.springframework.core.io.Resource> getLocalAvatar(@PathVariable String filename) {
        org.springframework.core.io.Resource resource = avatarStorageService.loadAvatarAsResource(filename);
        String contentType = "image/webp";
        if (filename.endsWith(".png")) contentType = "image/png";
        else if (filename.endsWith(".jpg") || filename.endsWith(".jpeg")) contentType = "image/jpeg";

        return ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_TYPE, contentType)
                .header("X-Content-Type-Options", "nosniff")
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "public, max-age=604800, stale-while-revalidate=86400")
                .body(resource);
    }
}

