package com.example.hr_management_backend.features.employees.controller;

import com.example.hr_management_backend.features.employees.dto.EmployeeDetailDto;
import com.example.hr_management_backend.features.employees.dto.lifecycle.*;
import com.example.hr_management_backend.features.employees.service.EmployeeLifecycleService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/employees")
@RequiredArgsConstructor
@Slf4j
public class EmployeeLifecycleController {

    private final EmployeeLifecycleService lifecycleService;

    @PostMapping("/{id}/confirm-probation")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeDetailDto> confirmProbation(
            @PathVariable Long id,
            @RequestBody(required = false) ConfirmProbationRequest req,
            Authentication auth) {
        String actor = auth != null ? auth.getName() : "HR_ADMIN";
        return ResponseEntity.ok(lifecycleService.confirmProbation(id, req, actor));
    }

    @PostMapping("/{id}/extend-probation")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeDetailDto> extendProbation(
            @PathVariable Long id,
            @Valid @RequestBody ExtendProbationRequest req,
            Authentication auth) {
        String actor = auth != null ? auth.getName() : "HR_ADMIN";
        return ResponseEntity.ok(lifecycleService.extendProbation(id, req, actor));
    }

    @PostMapping("/{id}/relieve")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeDetailDto> relieveEmployee(
            @PathVariable Long id,
            @RequestBody(required = false) RelieveEmployeeRequest req,
            Authentication auth) {
        String actor = auth != null ? auth.getName() : "HR_ADMIN";
        return ResponseEntity.ok(lifecycleService.relieveEmployee(id, req, actor));
    }

    @PostMapping("/{id}/initiate-resignation")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeDetailDto> initiateResignation(
            @PathVariable Long id,
            @RequestBody(required = false) InitiateResignationRequest req,
            Authentication auth) {
        String actor = auth != null ? auth.getName() : "HR_ADMIN";
        return ResponseEntity.ok(lifecycleService.initiateResignation(id, req, actor));
    }

    @PostMapping("/{id}/extend-notice")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeDetailDto> extendNotice(
            @PathVariable Long id,
            @Valid @RequestBody ExtendNoticeRequest req,
            Authentication auth) {
        String actor = auth != null ? auth.getName() : "HR_ADMIN";
        return ResponseEntity.ok(lifecycleService.extendNotice(id, req, actor));
    }

    @PostMapping("/{id}/retract-resignation")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<EmployeeDetailDto> retractResignation(
            @PathVariable Long id,
            @RequestBody(required = false) RetractResignationRequest req,
            Authentication auth) {
        String actor = auth != null ? auth.getName() : "HR_ADMIN";
        return ResponseEntity.ok(lifecycleService.retractResignation(id, req, actor));
    }

    @GetMapping("/lifecycle/overdue-audit")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR')")
    public ResponseEntity<LifecycleAuditSummaryDto> getLifecycleAuditSummary() {
        return ResponseEntity.ok(lifecycleService.getLifecycleAuditSummary());
    }
}
