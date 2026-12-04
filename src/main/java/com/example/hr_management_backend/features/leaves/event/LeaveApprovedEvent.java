package com.example.hr_management_backend.features.leaves.event;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.LocalDate;

@Getter
@AllArgsConstructor
public class LeaveApprovedEvent {
    private final Long employeeId;
    private final LocalDate startDate;
    private final LocalDate endDate;
    private final Double totalDays;
    private final String leaveType;

    public LeaveApprovedEvent(Long employeeId, LocalDate startDate, LocalDate endDate, String leaveType) {
        this(employeeId, startDate, endDate, null, leaveType);
    }
}
