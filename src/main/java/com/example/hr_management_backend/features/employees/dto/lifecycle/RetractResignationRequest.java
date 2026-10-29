package com.example.hr_management_backend.features.employees.dto.lifecycle;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RetractResignationRequest {

    @NotBlank(message = "Reason for resignation retraction is required for audit logs")
    private String reason;
}
