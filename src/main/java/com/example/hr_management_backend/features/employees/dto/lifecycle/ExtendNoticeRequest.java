package com.example.hr_management_backend.features.employees.dto.lifecycle;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExtendNoticeRequest {

    @Min(value = 1, message = "Extension must be at least 1 day")
    @Max(value = 90, message = "Single notice extension cannot exceed 90 days")
    @Builder.Default
    private Integer extensionDays = 15;

    /**
     * Optional explicit new Last Working Day (LWD).
     */
    private LocalDate newEndDate;

    @NotBlank(message = "Reason for notice extension (e.g. project handover) is required")
    private String reason;
}
