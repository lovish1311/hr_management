package com.example.hr_management_backend.features.querybuilder.controller;

import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.querybuilder.dto.*;
import com.example.hr_management_backend.features.querybuilder.service.QueryExecutionService;
import com.example.hr_management_backend.features.querybuilder.service.QueryMetadataService;
import com.example.hr_management_backend.features.querybuilder.service.QueryTemplateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@RestController
@RequestMapping("/api/query-builder")
@RequiredArgsConstructor
@Slf4j
public class QueryBuilderController {

    private final QueryMetadataService metadataService;
    private final QueryExecutionService executionService;
    private final QueryTemplateService templateService;
    private final EmployeeRepository employeeRepository;

    @GetMapping("/metadata")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<MetadataCatalogDto> getMetadataCatalog(Authentication auth) {
        return ResponseEntity.ok(metadataService.getMetadataCatalog(canAccessPayroll(auth)));
    }

    @PostMapping("/preview")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<QueryPreviewResponseDto> previewQuery(@RequestBody QueryRequestDto request) {
        return ResponseEntity.ok(executionService.previewQuery(request));
    }

    @PostMapping("/count")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<QueryCountResponseDto> countQuery(@RequestBody QueryRequestDto request) {
        return ResponseEntity.ok(executionService.countQuery(request));
    }

    @PostMapping("/export")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<StreamingResponseBody> exportQuery(
            @RequestBody QueryRequestDto request,
            @RequestParam(defaultValue = "XLSX") String format) {

        String normalizedFormat = format != null ? format.trim().toUpperCase() : "XLSX";
        if (!"CSV".equals(normalizedFormat) && !"XLSX".equals(normalizedFormat)) {
            throw new IllegalArgumentException("Unsupported export format: " + format + ". Allowed formats: XLSX, CSV");
        }

        // Compile synchronously on the authenticated request thread before opening the response stream
        com.example.hr_management_backend.features.querybuilder.compiler.QueryCompiler.CompiledQuery compiled =
                executionService.compileExportQuery(request);

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        boolean isCsv = "CSV".equals(normalizedFormat);
        String extension = isCsv ? "csv" : "xlsx";
        String filename = String.format("TeamJoy_Report_%s.%s", timestamp, extension);

        MediaType mediaType = isCsv
                ? MediaType.parseMediaType("text/csv; charset=UTF-8")
                : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

        StreamingResponseBody stream = outputStream -> {
            try {
                executionService.writeExport(compiled, normalizedFormat, outputStream);
            } catch (Exception e) {
                log.error("Streaming report export failed: {}", e.getMessage(), e);
                throw new RuntimeException("Report export failed", e);
            }
        };

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(mediaType)
                .body(stream);
    }

    // --- Template Management Endpoints ---

    @GetMapping("/templates")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<List<QueryTemplateDto>> getTemplates(Authentication auth) {
        Long empId = resolveEmployeeId(auth);
        return ResponseEntity.ok(templateService.getAccessibleTemplates(empId, isAdminOrHr(auth)));
    }

    @GetMapping("/templates/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<QueryTemplateDto> getTemplateById(@PathVariable Long id, Authentication auth) {
        return ResponseEntity.ok(templateService.getTemplateById(id, resolveEmployeeId(auth), isAdminOrHr(auth)));
    }

    @PostMapping("/templates")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<QueryTemplateDto> createTemplate(
            @RequestBody QueryTemplateDto dto,
            Authentication auth) {
        Long empId = resolveEmployeeId(auth);
        return ResponseEntity.ok(templateService.createTemplate(dto, empId));
    }

    @PutMapping("/templates/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<QueryTemplateDto> updateTemplate(
            @PathVariable Long id,
            @RequestBody QueryTemplateDto dto,
            Authentication auth) {
        Long empId = resolveEmployeeId(auth);
        return ResponseEntity.ok(templateService.updateTemplate(id, dto, empId, isAdminOrHr(auth)));
    }

    @DeleteMapping("/templates/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR', 'MANAGER') or hasAuthority('PAYROLL_MANAGE')")
    public ResponseEntity<Void> deleteTemplate(@PathVariable Long id, Authentication auth) {
        templateService.deleteTemplate(id, resolveEmployeeId(auth), isAdminOrHr(auth));
        return ResponseEntity.noContent().build();
    }

    private boolean isAdminOrHr(Authentication auth) {
        if (auth == null) return false;
        return auth.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .anyMatch(a -> a.equals("ROLE_SUPER_ADMIN") || a.equals("ROLE_ADMIN") || a.equals("ROLE_HR"));
    }

    private boolean canAccessPayroll(Authentication auth) {
        if (auth == null) return false;
        return isAdminOrHr(auth) || auth.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .anyMatch(a -> a.equals("PAYROLL_MANAGE"));
    }

    private Long resolveEmployeeId(Authentication auth) {
        if (auth != null && auth.getName() != null && !auth.getName().equalsIgnoreCase("anonymousUser")) {
            return employeeRepository.findByEmail(auth.getName())
                    .map(Employee::getId)
                    .orElse(null);
        }
        return null;
    }
}
