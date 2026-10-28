package com.example.hr_management_backend.features.banners.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MilestoneEmployeeDto {

    private Long id;
    private String fullName;
    private String email;
    private String department;
    private String designation;
    private LocalDate dateOfBirth;
    private LocalDate joiningDate;

    private Boolean isBirthdayUpcoming;
    private Boolean isAnniversaryUpcoming;

    private Integer upcomingBirthdayDays; // 0 for today, 1 for tomorrow, etc.
    private Integer upcomingAnniversaryDays; // 0 for today, 1 for tomorrow, etc.

    private Integer anniversaryYears; // e.g. 1st, 2nd, 5th
    private String milestoneLabel; // e.g. "Rahul Sharma - 5th Work Anniversary (Tomorrow)"
    private String suggestedTitle;
    private String suggestedSubtitle;
    private String suggestedNotificationTitle;
    private String suggestedNotificationBody;
}
