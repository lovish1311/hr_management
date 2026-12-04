package com.example.hr_management_backend.features.payroll.dto;

import jakarta.validation.constraints.DecimalMin;
import lombok.*;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MonthlyPayrollInputDto {
    private Long id;
    private Long employeeId;
    private String employeeName;
    private String employeeCode;
    private String department;
    private BigDecimal fixedGross;

    private String payrollMonth;
    private Integer payrollYear;
    @DecimalMin(value = "0.0", message = "LOP days cannot be negative")
    private Double lopDays;
    @DecimalMin(value = "0.0", message = "Overtime hours cannot be negative")
    private Double overtimeHours;
    @DecimalMin(value = "0.00", message = "Ad-hoc bonus cannot be negative")
    private BigDecimal adHocBonus;
    @DecimalMin(value = "0.00", message = "Ad-hoc deduction cannot be negative")
    private BigDecimal adHocDeduction;
    @DecimalMin(value = "0.00", message = "Arrears amount cannot be negative")
    private BigDecimal arrearsAmount;
    private String taxRegime;
    @DecimalMin(value = "0.00", message = "Declared 80C cannot be negative")
    private BigDecimal declared80C;
    @DecimalMin(value = "0.00", message = "Declared 80D cannot be negative")
    private BigDecimal declared80D;
    private Boolean isLocked;
    private Boolean isExempt;
    private String notes;
}
