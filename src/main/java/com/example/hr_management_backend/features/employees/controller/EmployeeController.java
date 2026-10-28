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
@CrossOrigin(origins = "*")
@RequiredArgsConstructor
public class EmployeeController {

    private final EmployeeService employeeService;

    @PostMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Employee> createEmployee(@RequestBody Employee employee) {
        return ResponseEntity.ok(employeeService.createEmployee(employee));
    }

    @GetMapping
    public ResponseEntity<List<EmployeeSummaryDto>> getAllEmployees() {
        return ResponseEntity.ok(employeeService.getAllEmployeesSummary());
    }

    @GetMapping("/search")
    public ResponseEntity<Page<EmployeeSummaryDto>> searchEmployees(
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String department,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(employeeService.searchEmployees(query, department, page, size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<EmployeeDetailDto> getEmployeeById(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(employeeService.getEmployeeDetail(id));
        } catch (RuntimeException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Employee> updateEmployee(@PathVariable Long id, @RequestBody Employee employeeDetails) {
        try {
            return ResponseEntity.ok(employeeService.updateEmployee(id, employeeDetails));
        } catch (RuntimeException e) {
            return ResponseEntity.notFound().build();
        }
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
        String actorEmail = (authentication != null && authentication.getName() != null)
                ? authentication.getName()
                : "admin@company.com";
        return ResponseEntity.ok(employeeService.elevateRoleAndPermissions(id, dto, actorEmail));
    }

    private final StarredPeerRepository starredPeerRepository;

    @GetMapping("/starred")
    public ResponseEntity<List<Long>> getStarredPeers(
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.example.hr_management_backend.core.security.UserPrincipal principal,
            @RequestParam(required = false) Long starrerId) {
        Long authenticatedEmpId = (principal != null && principal.getEmployeeId() != null)
                ? principal.getEmployeeId()
                : (starrerId != null ? starrerId : 1L);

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
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.example.hr_management_backend.core.security.UserPrincipal principal,
            @RequestParam(required = false) Long starrerId) {
        Long authenticatedEmpId = (principal != null && principal.getEmployeeId() != null)
                ? principal.getEmployeeId()
                : (starrerId != null ? starrerId : 1L);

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
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "public, max-age=604800, stale-while-revalidate=86400")
                .body(resource);
    }
}

