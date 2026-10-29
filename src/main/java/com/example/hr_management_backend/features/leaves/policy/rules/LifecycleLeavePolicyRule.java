package com.example.hr_management_backend.features.leaves.policy.rules;

import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.policy.LeavePolicyRule;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

@Component
@Slf4j
public class LifecycleLeavePolicyRule implements LeavePolicyRule {

    @Override
    public String getRuleName() {
        return "LifecycleTemporalPolicyRule";
    }

    @Override
    public int getOrder() {
        return 10; // Execute early before quota deductions
    }

    @Override
    public void validate(LeaveRequest request, Employee employee) {
        if (employee == null || request == null) return;

        LocalDate today = LocalDate.now();

        // Rule 1: Earned Leave is blocked during actively ongoing probation
        if (employee.isProbationActive(today)) {
            String type = request.getLeaveType() != null ? request.getLeaveType().toUpperCase() : "";
            if ("EARNED".equals(type) || "EARNED_LEAVE".equals(type)) {
                throw new IllegalArgumentException(
                        "Earned Leave cannot be availed during active probation. Entitlement will unlock upon employment confirmation."
                );
            }
        }

        // Rule 2: During Notice Period, normal leaves are restricted to protect handover.
        // Loss of Pay (LOP) / Unpaid Leave is always permitted.
        // Administrative or HR approved direct leaves are allowed.
        if (employee.isNoticePeriodActive(today)) {
            String type = request.getLeaveType() != null ? request.getLeaveType().toUpperCase() : "";
            boolean isUnpaidOrLop = "LOSS_OF_PAY".equals(type) || "LOP".equals(type) || "UNPAID".equals(type);
            boolean isAppliedByHr = request.getRejectionReason() != null && request.getRejectionReason().toLowerCase().contains("applied directly by hr");

            if (!isUnpaidOrLop && !isAppliedByHr) {
                // If it is a partial day / short break, allow; block full days
                if (!Boolean.TRUE.equals(request.getIsTimeBased())) {
                    throw new IllegalArgumentException(
                            "Regular leaves (Casual, Sick, Earned) are locked during notice period handover. Only Loss of Pay / Unpaid leave is allowed unless granted directly by HR."
                    );
                }
            }
        }
    }
}
