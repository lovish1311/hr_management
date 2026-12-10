package com.example.hr_management_backend.features.employees.service;

import com.example.hr_management_backend.core.exception.ResourceNotFoundException;
import com.example.hr_management_backend.core.security.JwtUtils;
import com.example.hr_management_backend.features.auth.repository.UserActivationTokenRepository;
import com.example.hr_management_backend.features.auth.repository.UserRepository;
import com.example.hr_management_backend.features.auth.websocket.PermissionWebSocketSessionManager;
import com.example.hr_management_backend.features.employees.dto.EmployeeDetailDto;
import com.example.hr_management_backend.features.employees.dto.EmployeeSummaryDto;
import com.example.hr_management_backend.features.employees.dto.lifecycle.*;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.payroll.model.SalaryStructure;
import com.example.hr_management_backend.features.payroll.repository.SalaryStructureRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmployeeLifecycleServiceImpl implements EmployeeLifecycleService {

    private final EmployeeRepository employeeRepository;
    private final EmployeeService employeeService;
    private final UserRepository userRepository;
    private final UserActivationTokenRepository userActivationTokenRepository;
    private final JwtUtils jwtUtils;
    private final PermissionWebSocketSessionManager permissionWebSocketSessionManager;
    private final SalaryStructureRepository salaryStructureRepository;
    private final com.example.hr_management_backend.features.leaves.repository.LeaveBalanceRepository leaveBalanceRepository;
    private final com.example.hr_management_backend.features.leaves.repository.LeaveRequestRepository leaveRequestRepository;
    private final com.example.hr_management_backend.features.leaves.service.LeaveAccrualService leaveAccrualService;

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details", "leave_balances"}, allEntries = true)
    public EmployeeDetailDto confirmProbation(Long employeeId, ConfirmProbationRequest req, String actorEmail) {
        Employee employee = employeeRepository.findByIdForUpdate(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        if ("TERMINATED".equalsIgnoreCase(employee.getStatus()) || "INACTIVE".equalsIgnoreCase(employee.getStatus())) {
            throw new IllegalStateException("Cannot confirm probation for terminated or inactive employee: " + employee.getEmail());
        }

        // Update state
        employee.setIsProbation(false);
        if (!"NOTICE_PERIOD".equalsIgnoreCase(employee.getStatus())) {
            employee.setStatus("ACTIVE");
        }
        if (employee.getProbationEndDate() == null) {
            employee.setProbationEndDate(LocalDate.now());
        }

        // Financial Hook: Optional CTC revision upon confirmation
        if (req != null && req.getNewGrossSalary() != null && req.getNewGrossSalary().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal newGross = req.getNewGrossSalary();
            salaryStructureRepository.findByEmployeeIdAndIsActiveTrue(employeeId).ifPresent(old -> {
                old.setIsActive(false);
                salaryStructureRepository.save(old);
            });

            BigDecimal basic = newGross.multiply(BigDecimal.valueOf(0.50));
            BigDecimal hra = newGross.multiply(BigDecimal.valueOf(0.20));
            BigDecimal special = newGross.subtract(basic).subtract(hra);

            SalaryStructure newStructure = SalaryStructure.builder()
                    .employeeId(employeeId)
                    .basicPay(basic)
                    .hra(hra)
                    .conveyanceAllowance(BigDecimal.ZERO)
                    .medicalAllowance(BigDecimal.ZERO)
                    .specialAllowance(special)
                    .pfContribution(basic.multiply(BigDecimal.valueOf(0.12)))
                    .esiContribution(BigDecimal.ZERO)
                    .professionalTax(BigDecimal.valueOf(200.00))
                    .taxRegime("NEW")
                    .effectiveDate(LocalDate.now())
                    .isActive(true)
                    .build();
            salaryStructureRepository.save(newStructure);
            log.info("[Lifecycle] Activated revised post-probation CTC {} for employeeId={}", newGross, employeeId);
        }

        Employee saved = employeeRepository.save(employee);
        int currentYear = LocalDate.now().getYear();
        leaveBalanceRepository.findByEmployeeIdAndYearForUpdate(employeeId, currentYear).ifPresent(balance -> {
            if (balance.getEarnedLeaveQuota() == null || balance.getEarnedLeaveQuota() == 0.0) {
                int monthsWorked = leaveAccrualService.calculateAccrualMonthsWorked(saved.getJoiningDate(), currentYear);
                double unlockedEl = leaveAccrualService.calculateProratedQuota(
                        com.example.hr_management_backend.features.leaves.service.LeaveAccrualService.STANDARD_EARNED_LEAVE_QUOTA,
                        monthsWorked);
                balance.setEarnedLeaveQuota(unlockedEl);
                leaveBalanceRepository.save(balance);
                log.info("[Lifecycle] Unlocked Earned Leave quota ({}) for confirmed employeeId={} for year={}",
                        unlockedEl, employeeId, currentYear);
            }
        });
        log.info("[Lifecycle] Probation CONFIRMED for employeeId={} ({}) by actor={}. Notes: {}",
                employeeId, saved.getEmail(), actorEmail, req != null ? req.getNotes() : "N/A");

        return employeeService.getEmployeeDetail(employeeId);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public EmployeeDetailDto extendProbation(Long employeeId, ExtendProbationRequest req, String actorEmail) {
        Employee employee = employeeRepository.findByIdForUpdate(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        if ("TERMINATED".equalsIgnoreCase(employee.getStatus()) || "INACTIVE".equalsIgnoreCase(employee.getStatus())) {
            throw new IllegalStateException("Cannot extend probation for terminated or inactive employee: " + employee.getEmail());
        }

        int currentMonths = employee.getProbationDurationMonths() != null ? employee.getProbationDurationMonths() : 3;
        int extensionMonths = (req != null && req.getExtensionMonths() != null && req.getExtensionMonths() > 0)
                ? req.getExtensionMonths()
                : 1;

        int totalMonths = currentMonths + extensionMonths;
        // Statutory Ceiling Safeguard: Labor compliance forbids cumulative probation > 12 months
        if (totalMonths > 12) {
            throw new IllegalArgumentException(String.format(
                    "Statutory Limit Exceeded: Cumulative probation cannot exceed 12 months. Current: %d months, Extension requested: %d months.",
                    currentMonths, extensionMonths
            ));
        }

        LocalDate newEnd = (req != null && req.getNewEndDate() != null)
                ? req.getNewEndDate()
                : (employee.getProbationEndDate() != null
                        ? employee.getProbationEndDate().plusMonths(extensionMonths)
                        : LocalDate.now().plusMonths(extensionMonths));

        if (employee.getProbationStartDate() != null && newEnd.isAfter(employee.getProbationStartDate().plusMonths(12))) {
            throw new IllegalArgumentException("Probation end date cannot exceed 12 months from probation start date (" + employee.getProbationStartDate().plusMonths(12) + ").");
        }

        employee.setProbationDurationMonths(totalMonths);
        employee.setProbationEndDate(newEnd);
        employee.setIsProbation(true);
        employee.setStatus("PROBATION");

        Employee saved = employeeRepository.save(employee);
        log.info("[Lifecycle] Probation EXTENDED for employeeId={} ({}) by {} months to {} by actor={}. Reason: {}",
                employeeId, saved.getEmail(), extensionMonths, newEnd, actorEmail, req != null ? req.getReason() : "N/A");

        return employeeService.getEmployeeDetail(employeeId);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details", "user_authorities"}, allEntries = true)
    public EmployeeDetailDto relieveEmployee(Long employeeId, RelieveEmployeeRequest req, String actorEmail) {
        Employee employee = employeeRepository.findByIdForUpdate(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        if ("TERMINATED".equalsIgnoreCase(employee.getStatus())) {
            throw new IllegalStateException("Employee is already relieved and in TERMINATED state.");
        }

        // Orphaned Team Guard: Reassign reporting lines before relieving
        List<Employee> reportees = employeeRepository.findByManagerId(employeeId);
        if (!reportees.isEmpty()) {
            if (req == null || req.getNewManagerIdForReportees() == null) {
                throw new IllegalStateException(String.format(
                        "Manager Handover Required: Employee is assigned manager to %d active subordinate(s). Provide newManagerIdForReportees to reassign reporting hierarchy.",
                        reportees.size()
                ));
            }

            Long newMgrId = req.getNewManagerIdForReportees();
            if (newMgrId.equals(employeeId)) {
                throw new IllegalArgumentException("Cannot reassign reportees back to the departing manager.");
            }

            Employee newManager = employeeRepository.findById(newMgrId)
                    .orElseThrow(() -> new ResourceNotFoundException("New manager not found with id: " + newMgrId));

            if ("TERMINATED".equalsIgnoreCase(newManager.getStatus()) || "INACTIVE".equalsIgnoreCase(newManager.getStatus())) {
                throw new IllegalArgumentException("Target reassignment manager cannot be in TERMINATED or INACTIVE state.");
            }

            for (Employee r : reportees) {
                r.setManager(newManager);
            }
            employeeRepository.saveAll(reportees);

            // Reassign in-flight PENDING / CANCEL_REQUESTED leaves pointing to departing manager
            List<Long> reporteeIds = reportees.stream().map(Employee::getId).toList();
            var openLeaves = leaveRequestRepository.findOpenRequestsForManagerOrEmployees(employeeId, reporteeIds);
            if (!openLeaves.isEmpty()) {
                openLeaves.forEach(lr -> lr.setApprovedBy(newMgrId));
                leaveRequestRepository.saveAll(openLeaves);
            }
            log.info("[Lifecycle] Reassigned {} subordinates (and {} open leave requests) from departing manager {} to new manager {}",
                    reportees.size(), openLeaves.size(), employeeId, newMgrId);
        } else {
            // Even with zero direct subordinates, clear any stale open approvedBy references to departing manager
            var openLeaves = leaveRequestRepository.findOpenRequestsByApprovedBy(employeeId);
            if (!openLeaves.isEmpty()) {
                openLeaves.forEach(lr -> lr.setApprovedBy(null));
                leaveRequestRepository.saveAll(openLeaves);
            }
        }

        LocalDate effectiveDate = (req != null && req.getRelievingDate() != null)
                ? req.getRelievingDate()
                : LocalDate.now();

        employee.setIsProbation(false);
        employee.setRelievingDate(effectiveDate);
        if (employee.getNoticeEndDate() == null) {
            employee.setNoticeEndDate(effectiveDate);
        }

        if (effectiveDate.isAfter(LocalDate.now())) {
            // Future relieving date: keep employee on NOTICE_PERIOD until effectiveDate
            employee.setStatus("NOTICE_PERIOD");
            employee.setIsNoticePeriod(true);
        } else {
            employee.setStatus("TERMINATED");
            employee.setIsNoticePeriod(false);

            // Deactivate user credentials and terminate active sessions immediately
            if (employee.getEmail() != null && !employee.getEmail().isBlank()) {
                String cleanEmail = employee.getEmail().trim().toLowerCase();
                userRepository.findByEmail(cleanEmail).ifPresent(u -> {
                    u.setAccountStatus("DEACTIVATED");
                    u.setIsActivated(false);
                    userRepository.save(u);
                    userActivationTokenRepository.invalidateActiveTokensForUser(u.getId());
                    log.info("[Lifecycle] Deactivated user account for relieved employee {}", cleanEmail);
                });
                jwtUtils.revokeUserTokens(cleanEmail);
            }
        }

        try {
            permissionWebSocketSessionManager.sendPermissionUpdate(employee.getId(), Map.of(
                    "type", "ACCOUNT_DEACTIVATED",
                    "employeeId", employee.getId(),
                    "message", "Your employment has been concluded and account deactivated.",
                    "timestamp", System.currentTimeMillis()
            ));
        } catch (Exception e) {
            log.warn("[Lifecycle] Failed to dispatch WebSocket deactivation event: {}", e.getMessage());
        }

        Employee saved = employeeRepository.save(employee);
        log.info("[Lifecycle] Employee RELIEVED id={} ({}) effective {} by actor={}. Reason: {}",
                employeeId, saved.getEmail(), effectiveDate, actorEmail, req != null ? req.getReason() : "N/A");

        return employeeService.getEmployeeDetail(employeeId);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public EmployeeDetailDto initiateResignation(Long employeeId, InitiateResignationRequest req, String actorEmail) {
        Employee employee = employeeRepository.findByIdForUpdate(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        if ("TERMINATED".equalsIgnoreCase(employee.getStatus()) || "INACTIVE".equalsIgnoreCase(employee.getStatus())) {
            throw new IllegalStateException("Cannot initiate resignation for terminated or inactive employee: " + employee.getEmail());
        }

        LocalDate start = (req != null && req.getNoticeStartDate() != null) ? req.getNoticeStartDate() : LocalDate.now();
        int days = (req != null && req.getNoticeDurationDays() != null) ? req.getNoticeDurationDays() : 30;

        employee.setIsNoticePeriod(true);
        employee.setNoticeStartDate(start);
        employee.setNoticeDurationDays(days);
        employee.setNoticeEndDate(start.plusDays(days));
        employee.setRelievingDate(employee.getNoticeEndDate());
        employee.setStatus("NOTICE_PERIOD");

        Employee saved = employeeRepository.save(employee);
        log.info("[Lifecycle] Resignation INITIATED for id={} ({}) start={} days={} lwd={} by actor={}. Reason: {}",
                employeeId, saved.getEmail(), start, days, saved.getNoticeEndDate(), actorEmail,
                req != null ? req.getReason() : "N/A");

        return employeeService.getEmployeeDetail(employeeId);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public EmployeeDetailDto extendNotice(Long employeeId, ExtendNoticeRequest req, String actorEmail) {
        Employee employee = employeeRepository.findByIdForUpdate(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        if ("TERMINATED".equalsIgnoreCase(employee.getStatus()) || "INACTIVE".equalsIgnoreCase(employee.getStatus())) {
            throw new IllegalStateException("Cannot extend notice period for an already relieved or terminated employee.");
        }

        int currentDays = employee.getNoticeDurationDays() != null ? employee.getNoticeDurationDays() : 30;
        int extensionDays = (req != null && req.getExtensionDays() != null && req.getExtensionDays() > 0)
                ? req.getExtensionDays()
                : 15;

        int totalDays = currentDays + extensionDays;
        LocalDate newEnd = (req != null && req.getNewEndDate() != null)
                ? req.getNewEndDate()
                : (employee.getNoticeEndDate() != null
                        ? employee.getNoticeEndDate().plusDays(extensionDays)
                        : LocalDate.now().plusDays(extensionDays));

        employee.setNoticeDurationDays(totalDays);
        employee.setNoticeEndDate(newEnd);
        employee.setRelievingDate(newEnd);
        employee.setIsNoticePeriod(true);
        employee.setStatus("NOTICE_PERIOD");

        Employee saved = employeeRepository.save(employee);
        log.info("[Lifecycle] Notice period EXTENDED for employeeId={} ({}) by {} days to {} by actor={}. Reason: {}",
                employeeId, saved.getEmail(), extensionDays, newEnd, actorEmail, req != null ? req.getReason() : "N/A");

        return employeeService.getEmployeeDetail(employeeId);
    }

    @Override
    @Transactional
    @CacheEvict(value = {"employees", "employee_details", "user_authorities"}, allEntries = true)
    public EmployeeDetailDto retractResignation(Long employeeId, RetractResignationRequest req, String actorEmail) {
        Employee employee = employeeRepository.findByIdForUpdate(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        // Post-Mortem Guard: Resignation cannot be retracted once employee is already terminated/relieved or after LWD has passed
        if ("TERMINATED".equalsIgnoreCase(employee.getStatus()) || "INACTIVE".equalsIgnoreCase(employee.getStatus())) {
            throw new IllegalStateException("Post-Mortem Retraction Forbidden: Employee has already been relieved and employment terminated.");
        }

        if (employee.getNoticeEndDate() != null && LocalDate.now().isAfter(employee.getNoticeEndDate())) {
            throw new IllegalStateException("Last Working Day (" + employee.getNoticeEndDate() + ") has already passed. Resignation cannot be retracted post-LWD without formal re-hire.");
        }

        if (!Boolean.TRUE.equals(employee.getIsNoticePeriod()) && !"NOTICE_PERIOD".equalsIgnoreCase(employee.getStatus()) && !"NOTICE".equalsIgnoreCase(employee.getStatus())) {
            throw new IllegalStateException("Employee is not currently serving a notice period.");
        }

        employee.setIsNoticePeriod(false);
        employee.setNoticeStartDate(null);
        employee.setNoticeEndDate(null);
        employee.setNoticeDurationDays(null);
        employee.setRelievingDate(null);
        employee.setStatus(Boolean.TRUE.equals(employee.getIsProbation()) ? "PROBATION" : "ACTIVE");

        // Restore user account if needed
        if (employee.getEmail() != null) {
            userRepository.findByEmail(employee.getEmail().trim().toLowerCase()).ifPresent(u -> {
                if ("DEACTIVATED".equalsIgnoreCase(u.getAccountStatus())) {
                    u.setAccountStatus("ACTIVE");
                    u.setIsActivated(true);
                    userRepository.save(u);
                }
            });
        }

        Employee saved = employeeRepository.save(employee);
        log.info("[Lifecycle] Resignation RETRACTED for employeeId={} ({}) by actor={}. Status restored to ACTIVE. Reason: {}",
                employeeId, saved.getEmail(), actorEmail, req != null ? req.getReason() : "N/A");

        return employeeService.getEmployeeDetail(employeeId);
    }

    @Override
    @Transactional(readOnly = true)
    public LifecycleAuditSummaryDto getLifecycleAuditSummary() {
        LocalDate today = LocalDate.now();
        List<Employee> overdueProbations = employeeRepository.findOverdueProbations(today);
        List<Employee> overdueNotice = employeeRepository.findOverdueNoticePeriods(today);
        List<Employee> upcomingProbations = employeeRepository.findProbationsEndingSoon(today, today.plusDays(15));
        List<Employee> upcomingNotice = employeeRepository.findNoticeEndingSoon(today, today.plusDays(7));

        return LifecycleAuditSummaryDto.builder()
                .overdueProbationCount(overdueProbations.size())
                .overdueNoticeCount(overdueNotice.size())
                .upcomingProbationCount(upcomingProbations.size())
                .upcomingNoticeCount(upcomingNotice.size())
                .overdueProbations(overdueProbations.stream().map(e -> toSummary(e, today)).toList())
                .overdueNoticePeriods(overdueNotice.stream().map(e -> toSummary(e, today)).toList())
                .upcomingProbations(upcomingProbations.stream().map(e -> toSummary(e, today)).toList())
                .upcomingNoticePeriods(upcomingNotice.stream().map(e -> toSummary(e, today)).toList())
                .build();
    }

    private EmployeeSummaryDto toSummary(Employee e, LocalDate today) {
        return EmployeeSummaryDto.builder()
                .id(e.getId())
                .employeeCode(e.getEmployeeCode())
                .firstName(e.getFirstName())
                .lastName(e.getLastName())
                .email(e.getEmail())
                .department(e.getDepartment())
                .designation(e.getDesignation())
                .role(e.getRole())
                .status(e.getStatus())
                .isProbation(e.getIsProbation())
                .probationStartDate(e.getProbationStartDate())
                .probationDurationMonths(e.getProbationDurationMonths())
                .probationEndDate(e.getProbationEndDate())
                .isProbationActive(e.isProbationActive(today))
                .isProbationOverdue(e.isProbationOverdue(today))
                .isNoticePeriod(e.getIsNoticePeriod())
                .noticeStartDate(e.getNoticeStartDate())
                .noticeDurationDays(e.getNoticeDurationDays())
                .noticeEndDate(e.getNoticeEndDate())
                .isNoticePeriodActive(e.isNoticePeriodActive(today))
                .isNoticePeriodOverdue(e.isNoticePeriodOverdue(today))
                .profilePictureUrl(e.getProfilePictureUrl())
                .build();
    }

    private EmployeeSummaryDto toSummary(EmployeeDetailDto d) {
        return EmployeeSummaryDto.builder()
                .id(d.getId())
                .employeeCode(d.getEmployeeCode())
                .firstName(d.getFirstName())
                .lastName(d.getLastName())
                .email(d.getEmail())
                .department(d.getDepartment())
                .designation(d.getDesignation())
                .role(d.getRole())
                .roleFormatted(d.getRoleFormatted())
                .systemRole(d.getSystemRole())
                .status(d.getStatus())
                .statusFormatted(d.getStatusFormatted())
                .isProbation(d.getIsProbation())
                .probationStartDate(d.getProbationStartDate())
                .probationDurationMonths(d.getProbationDurationMonths())
                .probationEndDate(d.getProbationEndDate())
                .isProbationActive(d.getIsProbationActive())
                .isProbationOverdue(d.getIsProbationOverdue())
                .isNoticePeriod(d.getIsNoticePeriod())
                .noticeStartDate(d.getNoticeStartDate())
                .noticeDurationDays(d.getNoticeDurationDays())
                .noticeEndDate(d.getNoticeEndDate())
                .isNoticePeriodActive(d.getIsNoticePeriodActive())
                .isNoticePeriodOverdue(d.getIsNoticePeriodOverdue())
                .phoneNumber(d.getPhoneNumber())
                .joiningDate(d.getJoiningDate())
                .isAttendanceTracked(d.getIsAttendanceTracked())
                .departmentCategory(d.getDepartmentCategory())
                .managerId(d.getManagerId())
                .managerName(d.getManagerName())
                .profilePictureUrl(d.getProfilePictureUrl())
                .authorities(d.getAuthorities())
                .build();
    }
}
