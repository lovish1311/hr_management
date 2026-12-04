package com.example.hr_management_backend.features.payroll.dto;

import jakarta.validation.constraints.DecimalMin;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SalaryStructureDto {
    private Long id;
    private Long employeeId;
    private String employeeName;
    private String employeeCode;
    private String department;
    private String designation;

    @DecimalMin(value = "0.00", message = "Basic pay cannot be negative")
    private BigDecimal basicPay;
    @DecimalMin(value = "0.00", message = "HRA cannot be negative")
    private BigDecimal hra;
    @DecimalMin(value = "0.00", message = "Conveyance allowance cannot be negative")
    private BigDecimal conveyanceAllowance;
    @DecimalMin(value = "0.00", message = "Medical allowance cannot be negative")
    private BigDecimal medicalAllowance;
    @DecimalMin(value = "0.00", message = "Special allowance cannot be negative")
    private BigDecimal specialAllowance;

    @DecimalMin(value = "0.00", message = "PF contribution cannot be negative")
    private BigDecimal pfContribution;
    @DecimalMin(value = "0.00", message = "ESI contribution cannot be negative")
    private BigDecimal esiContribution;
    @DecimalMin(value = "0.00", message = "Professional tax cannot be negative")
    private BigDecimal professionalTax;
    private String taxRegime;
    @DecimalMin(value = "0.00", message = "Declared 80C cannot be negative")
    private BigDecimal declared80C;
    @DecimalMin(value = "0.00", message = "Declared 80D cannot be negative")
    private BigDecimal declared80D;
    @DecimalMin(value = "0.00", message = "Monthly TDS override cannot be negative")
    private BigDecimal monthlyTdsOverride;

    private LocalDate effectiveDate;
    private Boolean isActive;

    private BigDecimal totalFixedGross;
    private BigDecimal totalStatutoryDeductions;
    private BigDecimal netCtc;
}
