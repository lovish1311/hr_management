package com.example.hr_management_backend.features.employees.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;

@Entity
@Table(name = "employees", indexes = {
    @Index(name = "idx_employee_code", columnList = "employeeCode"),
    @Index(name = "idx_employee_dept", columnList = "department"),
    @Index(name = "idx_employee_manager", columnList = "manager_id"),
    @Index(name = "idx_employee_email", columnList = "email"),
    @Index(name = "idx_employee_role", columnList = "role"),
    @Index(name = "idx_employee_lifecycle", columnList = "status, is_probation, probation_end_date, is_notice_period, notice_end_date")
})
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Employee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String firstName;

    @Column(nullable = false)
    private String lastName;

    @Column(nullable = false, unique = true)
    private String email;

    private String department;

    private String designation;

    private String role; // e.g. EMPLOYEE, MANAGER, HR, SUPER_ADMIN

    @Builder.Default
    @Column(name = "system_role", nullable = false, columnDefinition = "VARCHAR(255) DEFAULT 'NONE'")
    private String systemRole = "NONE"; // NONE, ADMIN, SUPER_ADMIN

    @Column(unique = true)
    private String employeeCode;

    private LocalDate joiningDate;

    @Builder.Default
    private String employmentType = "FULL_TIME"; // FULL_TIME, PART_TIME, CONTRACT, INTERN

    @Builder.Default
    private String status = "ACTIVE"; // ACTIVE, PROBATION, ON_LEAVE, NOTICE_PERIOD, TERMINATED

    @Column(name = "relieving_date")
    private LocalDate relievingDate;

    // --- Temporal Probation & Notice Period Fields ---
    @Builder.Default
    @Column(name = "is_probation")
    private Boolean isProbation = false;

    @Column(name = "probation_start_date")
    private LocalDate probationStartDate;

    @Builder.Default
    @Column(name = "probation_duration_months")
    private Integer probationDurationMonths = 3;

    @Column(name = "probation_end_date")
    private LocalDate probationEndDate;

    @Builder.Default
    @Column(name = "is_notice_period")
    private Boolean isNoticePeriod = false;

    @Column(name = "notice_start_date")
    private LocalDate noticeStartDate;

    @Builder.Default
    @Column(name = "notice_duration_days")
    private Integer noticeDurationDays = 30;

    @Column(name = "notice_end_date")
    private LocalDate noticeEndDate;

    private String phoneNumber;

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String bankAccountNumber;

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String ifscCode;

    private LocalDate dateOfBirth;

    private String gender;

    private String address;

    private String emergencyContactName;

    private String emergencyContactPhone;

    private String biometricName; // Biometric machine alias (e.g. "AbhishekG", "ishu Saini", "Lovish")

    private java.time.LocalTime lateArrivalAllowedUntil; // HR Overpower Standing Exemption e.g. 12:00 PM

    private java.time.LocalTime earlyOutAllowedAfter; // HR Overpower Standing Exemption e.g. 05:00 PM

    @Builder.Default
    private Boolean isAttendanceTracked = true; // HR toggle to enable/disable attendance tracking

    @Builder.Default
    private Boolean isPayrollExempt = false; // HR toggle to exempt employee from payroll processing

    @Builder.Default
    @Column(name = "has_tambola_access")
    private Boolean hasTambolaAccess = false; // Admin grant for Tambola game management

    private String departmentCategory; // Engineering, Sales, Design, Marketing, General

    @Column(name = "profile_picture_url", length = 500)
    private String profilePictureUrl;

    @Column(name = "profile_picture_public_id", length = 150)
    private String profilePicturePublicId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "manager_id")
    private Employee manager; // Assigned manager or leave approver

    public String getName() {
        String first = firstName != null ? firstName.trim() : "";
        String last = lastName != null ? lastName.trim() : "";
        return (first + " " + last).trim();
    }

    @PrePersist
    @PreUpdate
    public void computeLifecycleDates() {
        if (Boolean.TRUE.equals(isProbation) && probationStartDate != null && probationEndDate == null) {
            int months = (probationDurationMonths != null && probationDurationMonths > 0) ? probationDurationMonths : 3;
            this.probationEndDate = probationStartDate.plusMonths(months);
        }
        if (Boolean.TRUE.equals(isNoticePeriod) && noticeStartDate != null && noticeEndDate == null) {
            int days = noticeDurationDays != null ? noticeDurationDays : 30;
            this.noticeEndDate = noticeStartDate.plusDays(days);
        }
    }

    public boolean isProbationActive(LocalDate today) {
        if (!Boolean.TRUE.equals(isProbation) && !"PROBATION".equalsIgnoreCase(status)) return false;
        if ("TERMINATED".equalsIgnoreCase(status) || "INACTIVE".equalsIgnoreCase(status)) return false;
        if (probationEndDate == null) return true;
        return !today.isAfter(probationEndDate);
    }

    public boolean isProbationOverdue(LocalDate today) {
        if (!Boolean.TRUE.equals(isProbation) && !"PROBATION".equalsIgnoreCase(status)) return false;
        if ("TERMINATED".equalsIgnoreCase(status) || "INACTIVE".equalsIgnoreCase(status)) return false;
        if (probationEndDate == null) return false;
        return today.isAfter(probationEndDate);
    }

    public boolean isNoticePeriodActive(LocalDate today) {
        if (!Boolean.TRUE.equals(isNoticePeriod) && !"NOTICE_PERIOD".equalsIgnoreCase(status) && !"NOTICE".equalsIgnoreCase(status)) return false;
        if ("TERMINATED".equalsIgnoreCase(status) || "INACTIVE".equalsIgnoreCase(status)) return false;
        if (noticeEndDate == null) return true;
        return !today.isAfter(noticeEndDate);
    }

    public boolean isNoticePeriodOverdue(LocalDate today) {
        if (!Boolean.TRUE.equals(isNoticePeriod) && !"NOTICE_PERIOD".equalsIgnoreCase(status) && !"NOTICE".equalsIgnoreCase(status)) return false;
        if ("TERMINATED".equalsIgnoreCase(status) || "INACTIVE".equalsIgnoreCase(status)) return false;
        if (noticeEndDate == null) return false;
        return today.isAfter(noticeEndDate);
    }

    public boolean isProbationActive() {
        return isProbationActive(LocalDate.now());
    }

    public boolean isProbationOverdue() {
        return isProbationOverdue(LocalDate.now());
    }

    public boolean isNoticePeriodActive() {
        return isNoticePeriodActive(LocalDate.now());
    }

    public boolean isNoticePeriodOverdue() {
        return isNoticePeriodOverdue(LocalDate.now());
    }
}

