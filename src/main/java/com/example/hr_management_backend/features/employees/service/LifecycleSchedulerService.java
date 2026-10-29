package com.example.hr_management_backend.features.employees.service;

import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.notifications.service.OutboxNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class LifecycleSchedulerService {

    private final EmployeeRepository employeeRepository;
    private final OutboxNotificationService outboxNotificationService;

    /**
     * Daily Proactive Lifecycle Audit:
     * Runs every morning at 08:00 AM server time.
     * Evaluates active employees whose probation end date or notice period LWD has elapsed.
     * Dispatches a single consolidated digest notification to prevent notification fatigue.
     */
    @Scheduled(cron = "0 0 8 * * ?")
    @Transactional(readOnly = true)
    public void runDailyLifecycleAudit() {
        LocalDate today = LocalDate.now();

        List<Employee> overdueProbations = employeeRepository.findOverdueProbations(today);
        List<Employee> overdueNotices = employeeRepository.findOverdueNoticePeriods(today);

        int probCount = overdueProbations.size();
        int noticeCount = overdueNotices.size();
        int totalOverdue = probCount + noticeCount;

        if (totalOverdue == 0) {
            log.info("[LifecycleSchedulerService] Daily Audit Clean: 0 overdue probations or notice periods on {}", today);
            return;
        }

        log.warn("[LifecycleSchedulerService] Daily Audit Alert: {} employee milestones requiring action today (Probations: {}, Notices: {})",
                totalOverdue, probCount, noticeCount);

        String title = String.format("Employee Lifecycle Action Required (%d Pending)", totalOverdue);
        StringBuilder body = new StringBuilder();
        if (probCount > 0) {
            body.append(String.format("%d employee(s) have passed their probation end date and require confirmation or extension. ", probCount));
        }
        if (noticeCount > 0) {
            body.append(String.format("%d employee(s) have passed their Last Working Day (LWD) and require offboarding/relieving.", noticeCount));
        }

        Map<String, String> payload = Map.of(
                "type", "LIFECYCLE_OVERDUE_DIGEST",
                "overdueProbationCount", String.valueOf(probCount),
                "overdueNoticeCount", String.valueOf(noticeCount),
                "auditDate", today.toString(),
                "route", "/employees"
        );

        // Fetch HR and Admin user IDs to deliver the single digest notification
        List<Employee> admins = employeeRepository.findByRoleNotIgnoreCase("EMPLOYEE");
        for (Employee admin : admins) {
            if ("SUPER_ADMIN".equalsIgnoreCase(admin.getRole()) || "ADMIN".equalsIgnoreCase(admin.getRole()) || "HR".equalsIgnoreCase(admin.getRole())) {
                outboxNotificationService.enqueueNotification(
                        null,
                        admin.getId(),
                        null,
                        title,
                        body.toString().trim(),
                        payload,
                        LocalDateTime.now()
                );
            }
        }

        log.info("[LifecycleSchedulerService] Enqueued consolidated lifecycle digest notification for {} admin/HR users", admins.size());
    }
}
