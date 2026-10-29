package com.example.hr_management_backend.features.employees.dto.lifecycle;

import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InitiateResignationRequest {

    private LocalDate noticeStartDate;

    @Min(value = 0, message = "Notice duration days cannot be negative")
    @Builder.Default
    private Integer noticeDurationDays = 30;

    private String reason;
}
