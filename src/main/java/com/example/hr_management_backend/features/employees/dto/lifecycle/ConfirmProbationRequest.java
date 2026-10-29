package com.example.hr_management_backend.features.employees.dto.lifecycle;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ConfirmProbationRequest {
    /**
     * Optional revised CTC / Fixed Gross salary upon confirmation.
     * If provided, a new SalaryStructure version is automatically activated.
     */
    private BigDecimal newGrossSalary;

    /**
     * Optional appraisal / HR confirmation remarks.
     */
    private String notes;
}
