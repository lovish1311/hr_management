package com.example.hr_management_backend.features.employees.dto.lifecycle;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RelieveEmployeeRequest {

    /**
     * Effective relieving date. Defaults to LocalDate.now() if not provided.
     */
    private LocalDate relievingDate;

    /**
     * Optional reason / remarks for relieving.
     */
    private String reason;

    /**
     * Handover Reassignment Guard:
     * If the departing employee is an assigned manager to active subordinates,
     * this field specifies the new manager to whom reporting lines will be atomically transferred.
     */
    private Long newManagerIdForReportees;
}
