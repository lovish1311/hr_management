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
    @Index(name = "idx_employee_status", columnList = "status"),
    @Index(name = "idx_employee_role", columnList = "role")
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

    private String phoneNumber;
    private String bankAccountNumber;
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
}

