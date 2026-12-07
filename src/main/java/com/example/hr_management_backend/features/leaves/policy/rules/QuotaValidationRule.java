package com.example.hr_management_backend.features.leaves.policy.rules;

import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.leaves.model.LeaveBalance;
import com.example.hr_management_backend.features.leaves.model.LeaveRequest;
import com.example.hr_management_backend.features.leaves.policy.LeavePolicyRule;
import com.example.hr_management_backend.features.leaves.repository.EmployeeLeaveQuotaRepository;
import com.example.hr_management_backend.features.leaves.repository.LeaveBalanceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class QuotaValidationRule implements LeavePolicyRule {

    private final EmployeeLeaveQuotaRepository employeeLeaveQuotaRepository;
    private final LeaveBalanceRepository leaveBalanceRepository;
    private final com.example.hr_management_backend.features.leaves.service.LeaveAccrualService leaveAccrualService;

    @Override
    public String getRuleName() {
        return "QuotaValidationRule";
    }

    @Override
    public int getOrder() {
        return 30;
    }

    @Override
    public void validate(LeaveRequest request, Employee employee) {
        String reqType = request.getLeaveType() != null ? request.getLeaveType().toUpperCase() : "CASUAL";
        com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical canonical =
                com.example.hr_management_backend.features.leaves.model.LeaveTypeCanonical.from(reqType);
        boolean isTimeBased = Boolean.TRUE.equals(request.getIsTimeBased()) || canonical.isTimeBased();

        if (isTimeBased) {
            return;
        }

        int year = request.getStartDate().getYear();
        double requestedDays = request.getTotalDays() != null ? request.getTotalDays() : 1.0;
        double remaining = 0.0;

        if (canonical.isUnpaid() || canonical.isWfh()) {
            return;
        }

        var specialQuota = employeeLeaveQuotaRepository.findByEmployeeIdAndYearAndLeaveType(request.getEmployeeId(), year, reqType);
        if (specialQuota.isPresent()) {
            remaining = specialQuota.get().getRemaining();
        } else if (isDynamicQuotaType(reqType)) {
            // Dynamic quota types require explicit HR/Admin grant in EmployeeLeaveQuota
            remaining = 0.0;
        } else {
            LeaveBalance balance = leaveBalanceRepository.findByEmployeeIdAndYear(request.getEmployeeId(), year)
                    .orElseGet(() -> {
                        LeaveBalance b = LeaveBalance.builder()
                                .employeeId(request.getEmployeeId())
                                .year(year)
                                .casualLeaveUsed(0.0)
                                .sickLeaveUsed(0.0)
                                .earnedLeaveUsed(0.0)
                                .workFromHomeQuota(0.0)
                                .workFromHomeUsed(0.0)
                                .restrictedHolidayUsed(0.0)
                                .carriedForwardLeaveQuota(0.0)
                                .carriedForwardLeaveUsed(0.0)
                                .carriedForwardExpiryDate(java.time.LocalDate.of(year, 3, 31))
                                .carriedForwardExpired(java.time.LocalDate.now().isAfter(java.time.LocalDate.of(year, 3, 31)))
                                .build();
                        leaveAccrualService.applyAccrualToBalance(b, employee, year, 2.0);
                        return b;
                    });

            remaining = switch (canonical) {
                case SICK -> balance.getSickLeaveRemaining();
                case EARNED -> {
                    if (employee != null && employee.isProbationActive()) {
                        throw new IllegalStateException("Earned Leave is strictly blocked during probation period.");
                    }
                    java.time.LocalDate expiryDate = balance.getEffectiveCarriedForwardExpiryDate();
                    if ((request.getStartDate() != null && request.getStartDate().isAfter(expiryDate))
                            || (request.getEndDate() != null && request.getEndDate().isAfter(expiryDate))) {
                        yield balance.getCurrentYearEarnedLeaveRemaining();
                    } else {
                        yield balance.getEarnedLeaveRemaining();
                    }
                }
                case RESTRICTED_HOLIDAY -> balance.getRestrictedHolidayRemaining();
                default -> balance.getCasualLeaveRemaining();
            };
        }

        if (requestedDays > remaining) {
            throw new IllegalStateException("Insufficient " + reqType + " leave balance. Available: " + Math.max(0.0, remaining) + " days.");
        }
    }

    private boolean isDynamicQuotaType(String type) {
        if (type == null) return false;
        String upper = type.toUpperCase().replaceAll("[\\s\\-_]+", "_").replaceAll("_LEAVE$", "");
        return upper.equals("COMP_OFF") || upper.equals("COMPOFF")
                || upper.equals("MATERNITY") || upper.equals("PATERNITY")
                || upper.equals("BEREAVEMENT") || upper.equals("BIRTHDAY");
    }
}
