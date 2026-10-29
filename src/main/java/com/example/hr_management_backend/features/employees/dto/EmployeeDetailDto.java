package com.example.hr_management_backend.features.employees.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EmployeeDetailDto {
    private Long id;
    private String employeeCode;
    private String firstName;
    private String lastName;
    private String email;
    private String department;
    private String designation;
    private String role;
    private String roleFormatted;
    private String systemRole;
    private LocalDate joiningDate;
    private LocalDate relievingDate;
    private String employmentType;
    private String status;
    private String statusFormatted;

    // --- Lifecycle State Machine Fields ---
    private Boolean isProbation;
    private LocalDate probationStartDate;
    private Integer probationDurationMonths;
    private LocalDate probationEndDate;
    private Boolean isProbationActive;
    private Boolean isProbationOverdue;

    private Boolean isNoticePeriod;
    private LocalDate noticeStartDate;
    private Integer noticeDurationDays;
    private LocalDate noticeEndDate;
    private Boolean isNoticePeriodActive;
    private Boolean isNoticePeriodOverdue;

    private String phoneNumber;
    private LocalDate dateOfBirth;
    private String gender;
    private String address;
    private String emergencyContactName;
    private String emergencyContactPhone;
    private String biometricName;
    private java.time.LocalTime lateArrivalAllowedUntil;
    private java.time.LocalTime earlyOutAllowedAfter;
    private Boolean isAttendanceTracked;
    private String departmentCategory;
    private Long managerId;
    private String managerName;
    private String todayAttendanceStatus; // e.g. PRESENT, LATE, ABSENT, ON_LEAVE, EXEMPT
    private String todayAttendanceStatusFormatted;
    private Integer leaveBalance;
    private Boolean hasTambolaAccess;
    private Boolean isActivated;
    private String accountStatus;
    private String accountStatusFormatted;
    private String profilePictureUrl;
    @Builder.Default
    private java.util.List<String> authorities = new java.util.ArrayList<>();
}
