package com.example.hr_management_backend.features.leaves.controller;

import com.example.hr_management_backend.features.leaves.model.LeaveBalance;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.service.LeaveService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Year;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/v1/leaves", "/api/leaves"})
@RequiredArgsConstructor
public class LeaveController {

    private final LeaveService leaveService;
    private final com.example.hr_management_backend.features.leaves.service.LeaveCarryoverService leaveCarryoverService;
    private final org.springframework.core.env.Environment environment;

    @PostMapping("/apply")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER', 'EMPLOYEE')")
    public ResponseEntity<LeaveRequest> applyForLeave(@RequestBody LeaveRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String email = auth.getName();
        return ResponseEntity.ok(leaveService.applyForLeave(request, email));
    }

    @GetMapping("/balance/{employeeId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER', 'EMPLOYEE')")
    public ResponseEntity<LeaveBalance> getLeaveBalance(
            @PathVariable Long employeeId,
            @RequestParam(required = false) Integer year) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        leaveService.validateOwnershipOrPrivilege(employeeId, auth != null ? auth.getName() : null);
        int activeYear = (year != null) ? year : Year.now().getValue();
        return ResponseEntity.ok()
                .header("Cache-Control", "no-cache, no-store, must-revalidate, max-age=0")
                .header("Pragma", "no-cache")
                .header("Expires", "0")
                .body(leaveService.getOrCreateLeaveBalance(employeeId, activeYear));
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER', 'EMPLOYEE')")
    public ResponseEntity<LeaveRequest> updateStatus(
            @PathVariable Long id,
            @RequestBody Map<String, String> body) {
        String status = body.get("status");
        String rejectionReason = body.get("rejectionReason");
        
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String actorEmail = auth != null ? auth.getName() : null;

        LeaveRequest updated = leaveService.updateStatus(id, status, rejectionReason, actorEmail);
        return ResponseEntity.ok(updated);
    }

    @PutMapping("/{id}/cancel")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER', 'EMPLOYEE')")
    public ResponseEntity<LeaveRequest> cancelLeaveRequest(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String actorEmail = (auth != null) ? auth.getName() : null;
        String reason = (body != null) ? body.get("reason") : null;

        // Fallback for non-authenticated test calls providing actorId
        if (actorEmail == null && body != null && body.containsKey("actorId")) {
            try {
                Long actorId = Long.parseLong(body.get("actorId"));
                return ResponseEntity.ok(leaveService.cancelLeaveRequest(id, actorId));
            } catch (Exception ignored) {}
        }

        return ResponseEntity.ok(leaveService.cancelLeaveRequest(id, actorEmail, reason));
    }

    @GetMapping("/employee/{employeeId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER', 'EMPLOYEE')")
    public ResponseEntity<List<LeaveRequest>> getLeavesByEmployee(@PathVariable Long employeeId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        leaveService.validateOwnershipOrPrivilege(employeeId, auth != null ? auth.getName() : null);
        return ResponseEntity.ok(leaveService.getLeavesByEmployee(employeeId));
    }

    @GetMapping("/pending/manager/{managerId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER')")
    public ResponseEntity<List<com.example.hr_management_backend.features.leaves.dto.LeaveRequestDto>> getPendingForManager(@PathVariable Long managerId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        leaveService.validateManagerAccess(managerId, auth != null ? auth.getName() : null);
        return ResponseEntity.ok(leaveService.getPendingForManager(managerId));
    }

    @GetMapping("/pending/all")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR') or hasAuthority('LEAVE_APPROVE_ALL')")
    public ResponseEntity<List<com.example.hr_management_backend.features.leaves.dto.LeaveRequestDto>> getAllPendingRequests() {
        return ResponseEntity.ok(leaveService.getAllPendingRequests());
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<List<LeaveRequest>> getAllLeaveRequests() {
        return ResponseEntity.ok(leaveService.getAllLeaveRequests());
    }

    @PostMapping("/admin/bulk-grant")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Map<String, String>> bulkGrantLeaves(@RequestBody Map<String, Object> body) {
        String leaveType = (String) body.getOrDefault("leaveType", "CASUAL");
        double grantDays = ((Number) body.getOrDefault("grantDays", 1)).doubleValue();
        List<?> rawExclusions = body.get("excludedEmployeeIds") instanceof List<?> list ? list : List.of();
        List<Long> excludedEmployeeIds = rawExclusions.stream()
                .filter(Number.class::isInstance)
                .map(n -> ((Number) n).longValue())
                .toList();

        leaveService.bulkGrantLeaves(leaveType, grantDays, excludedEmployeeIds);
        return ResponseEntity.ok(Map.of("message", "Bulk leave grant executed successfully."));
    }

    @PostMapping("/admin/apply-on-behalf")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<LeaveRequest> applyOnBehalfByHr(@RequestBody LeaveRequest request) {
        return ResponseEntity.ok(leaveService.applyOnBehalfByHr(request));
    }

    @PostMapping("/admin/adjust-balance")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<LeaveBalance> adjustEmployeeBalance(@RequestBody Map<String, Object> body) {
        Long employeeId = ((Number) body.get("employeeId")).longValue();
        String leaveType = (String) body.getOrDefault("leaveType", "CASUAL");
        double adjustmentDays = ((Number) body.getOrDefault("adjustmentDays", 0.0)).doubleValue();
        String reason = (String) body.getOrDefault("reason", "Administrative adjustment by HR");

        return ResponseEntity.ok(leaveService.adjustEmployeeBalance(employeeId, leaveType, adjustmentDays, reason));
    }

    @PutMapping("/{id}/withdraw")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<LeaveRequest> withdrawApprovedLeave(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String actorEmail = (auth != null) ? auth.getName() : null;
        if (actorEmail != null && !actorEmail.isBlank()) {
            return ResponseEntity.ok(leaveService.withdrawApprovedLeave(id, actorEmail));
        }
        Long actorId = null;
        if (body != null && body.containsKey("actorId")) {
            try {
                String rawId = body.get("actorId");
                if (rawId != null && !rawId.isBlank()) actorId = Long.parseLong(rawId);
            } catch (NumberFormatException ignored) {}
        }
        return ResponseEntity.ok(leaveService.withdrawApprovedLeave(id, actorId));
    }

    @DeleteMapping("/clear/all")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN')")
    public ResponseEntity<Map<String, String>> clearAllLeaveData() {
        rejectClearInProd();
        leaveService.clearAllLeaveData();
        return ResponseEntity.ok(Map.of("message", "All leave requests, permissions, short breaks, and balances cleared successfully across all employees."));
    }

    @DeleteMapping("/clear/employee/{employeeId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN')")
    public ResponseEntity<Map<String, String>> clearEmployeeLeaveData(@PathVariable Long employeeId) {
        rejectClearInProd();
        leaveService.clearEmployeeLeaveData(employeeId);
        return ResponseEntity.ok(Map.of("message", "All leave requests, permissions, short breaks, and balance reset successfully for employee ID " + employeeId));
    }

    private void rejectClearInProd() {
        if (environment.acceptsProfiles(org.springframework.core.env.Profiles.of("prod"))) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Clear-data endpoints are only available in debug/non-production mode.");
        }
    }

    @PostMapping("/admin/trigger-carryover")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Map<String, Object>> triggerYearEndCarryover(
            @RequestParam(required = false) Integer fromYear,
            @RequestParam(required = false) Integer toYear) {
        int targetToYear = (toYear != null) ? toYear : java.time.LocalDate.now().getYear();
        int targetFromYear = (fromYear != null) ? fromYear : targetToYear - 1;
        return ResponseEntity.ok(leaveCarryoverService.processYearEndCarryover(targetFromYear, targetToYear));
    }

    @PostMapping("/admin/trigger-expiry")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<Map<String, Object>> triggerCarriedForwardExpiry(
            @RequestParam(required = false) Integer year) {
        int targetYear = (year != null) ? year : java.time.LocalDate.now().getYear();
        return ResponseEntity.ok(leaveCarryoverService.processCarriedForwardExpiry(targetYear));
    }
}

