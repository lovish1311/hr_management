package com.example.hr_management_backend.features.performance.service;

import com.example.hr_management_backend.core.exception.ResourceNotFoundException;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.performance.model.PerformanceReview;
import com.example.hr_management_backend.features.performance.repository.PerformanceReviewRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class PerformanceService {

    private final PerformanceReviewRepository performanceReviewRepository;
    private final EmployeeRepository employeeRepository;

    @Autowired
    public PerformanceService(PerformanceReviewRepository performanceReviewRepository,
                              EmployeeRepository employeeRepository) {
        this.performanceReviewRepository = performanceReviewRepository;
        this.employeeRepository = employeeRepository;
    }

    public PerformanceReview submitReview(PerformanceReview review) {
        if (review == null || review.getEmployeeId() == null) {
            throw new IllegalArgumentException("Target employeeId is required for a performance review.");
        }
        if (review.getReviewPeriod() == null || review.getReviewPeriod().isBlank()) {
            throw new IllegalArgumentException("Review period is required.");
        }
        if (review.getScore() < 1 || review.getScore() > 5) {
            throw new IllegalArgumentException("Performance review score must be between 1 and 5.");
        }

        Employee target = employeeRepository.findById(review.getEmployeeId())
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + review.getEmployeeId()));

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName())) {
            boolean isGlobalPrivileged = auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority())
                            || "ROLE_ADMIN".equals(a.getAuthority())
                            || "ROLE_HR".equals(a.getAuthority()));
            if (!isGlobalPrivileged) {
                String callerEmail = auth.getName();
                if (target.getEmail() != null && target.getEmail().equalsIgnoreCase(callerEmail)) {
                    throw new AccessDeniedException("Employees and managers cannot submit performance reviews for themselves.");
                }
                boolean isDirectManager = target.getManager() != null
                        && target.getManager().getEmail() != null
                        && target.getManager().getEmail().equalsIgnoreCase(callerEmail);
                if (!isDirectManager) {
                    throw new AccessDeniedException("Managers can only submit performance reviews for their direct reports.");
                }
            }
        }

        review.setId(null);
        return performanceReviewRepository.save(review);
    }

    public List<PerformanceReview> getReviewsForEmployee(Long employeeId) {
        return performanceReviewRepository.findByEmployeeId(employeeId);
    }
}
