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
public class ExtendProbationRequest {

    @Min(value = 1, message = "Extension must be at least 1 month")
    @Max(value = 6, message = "Single probation extension cannot exceed 6 months")
    @Builder.Default
    private Integer extensionMonths = 1;

    /**
     * Optional explicit new probation end date. If omitted, calculated as currentEndDate + extensionMonths.
     */
    private LocalDate newEndDate;

    @NotBlank(message = "Reason for probation extension is required for audit compliance")
    private String reason;
}
