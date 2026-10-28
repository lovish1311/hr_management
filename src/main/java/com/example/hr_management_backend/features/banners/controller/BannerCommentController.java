package com.example.hr_management_backend.features.banners.controller;

import com.example.hr_management_backend.core.security.UserPrincipal;
import com.example.hr_management_backend.features.banners.dto.BannerCommentDto;
import com.example.hr_management_backend.features.banners.dto.BannerCommentThreadDto;
import com.example.hr_management_backend.features.banners.dto.CreateCommentRequest;
import com.example.hr_management_backend.features.banners.model.BannerReactionType;
import com.example.hr_management_backend.features.banners.service.BannerCommentService;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequestMapping("/api/v1/banners")
@RequiredArgsConstructor
public class BannerCommentController {

    private final BannerCommentService bannerCommentService;
    private final EmployeeRepository employeeRepository;

    /**
     * Retrieves comment thread for a banner, with nested replies and sort options.
     * Accessible by any authenticated employee.
     */
    @GetMapping("/{bannerId}/comments")
    public ResponseEntity<BannerCommentThreadDto> getThread(
            @PathVariable Long bannerId,
            @RequestParam(required = false, defaultValue = "LATEST") String sortBy,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        Long employeeId = resolveEmployeeId(principal);
        BannerCommentThreadDto thread = bannerCommentService.getThread(bannerId, employeeId, sortBy);
        return ResponseEntity.ok(thread);
    }

    /**
     * Adds a top-level comment or a nested reply to a post.
     */
    @PostMapping("/{bannerId}/comments")
    public ResponseEntity<BannerCommentDto> addComment(
            @PathVariable Long bannerId,
            @Valid @RequestBody CreateCommentRequest request,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        Long employeeId = resolveEmployeeId(principal);
        if (employeeId == null) {
            throw new IllegalArgumentException("Authenticated employee identity is required to comment.");
        }
        BannerCommentDto created = bannerCommentService.addComment(bannerId, request, employeeId);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * Toggles micro-reaction on a comment.
     */
    @PostMapping("/comments/{commentId}/react")
    public ResponseEntity<BannerCommentDto> toggleReaction(
            @PathVariable Long commentId,
            @RequestParam BannerReactionType reactionType,
            @RequestParam(required = false, defaultValue = "TOGGLE") String action,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        Long employeeId = resolveEmployeeId(principal);
        if (employeeId == null) {
            throw new IllegalArgumentException("Authenticated employee identity is required to react.");
        }
        BannerCommentDto updated = bannerCommentService.toggleReaction(commentId, reactionType, employeeId, action);
        return ResponseEntity.ok(updated);
    }

    /**
     * Toggles pin status on a comment.
     * Restricted to Admins, HRs, or delegates with BANNER_MANAGE.
     */
    @PatchMapping("/comments/{commentId}/pin")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'HR') or hasAuthority('BANNER_MANAGE')")
    public ResponseEntity<BannerCommentDto> togglePin(
            @PathVariable Long commentId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        Long employeeId = resolveEmployeeId(principal);
        String actorEmail = principal != null ? principal.getEmail() : "system";
        BannerCommentDto pinned = bannerCommentService.togglePin(commentId, employeeId, actorEmail);
        return ResponseEntity.ok(pinned);
    }

    /**
     * Deletes a comment (tombstone pattern if replies exist; hard delete otherwise).
     * Allowed for comment owner or Admins/HRs.
     */
    @DeleteMapping("/comments/{commentId}")
    public ResponseEntity<Void> deleteComment(
            @PathVariable Long commentId,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        Long employeeId = resolveEmployeeId(principal);
        String actorEmail = principal != null ? principal.getEmail() : "system";
        boolean isPrivileged = principal != null && principal.getAuthorities() != null && principal.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")
                        || a.getAuthority().equals("ROLE_SUPER_ADMIN")
                        || a.getAuthority().equals("ROLE_HR")
                        || a.getAuthority().equals("BANNER_MANAGE"));
        bannerCommentService.deleteComment(commentId, employeeId, actorEmail, isPrivileged);
        return ResponseEntity.noContent().build();
    }

    private Long resolveEmployeeId(UserPrincipal principal) {
        if (principal == null) return null;
        if (principal.getEmployeeId() != null) return principal.getEmployeeId();
        if (principal.getEmail() != null) {
            return employeeRepository.findByEmail(principal.getEmail().trim().toLowerCase())
                    .map(Employee::getId)
                    .orElse(null);
        }
        return null;
    }
}
