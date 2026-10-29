package com.example.hr_management_backend.features.employees.dto.lifecycle;

import com.example.hr_management_backend.features.employees.dto.EmployeeSummaryDto;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LifecycleAuditSummaryDto {

    private int overdueProbationCount;
    private int overdueNoticeCount;
    private int upcomingProbationCount;
    private int upcomingNoticeCount;

    @Builder.Default
    private List<EmployeeSummaryDto> overdueProbations = new ArrayList<>();

    @Builder.Default
    private List<EmployeeSummaryDto> overdueNoticePeriods = new ArrayList<>();

    @Builder.Default
    private List<EmployeeSummaryDto> upcomingProbations = new ArrayList<>();

    @Builder.Default
    private List<EmployeeSummaryDto> upcomingNoticePeriods = new ArrayList<>();
}
