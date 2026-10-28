package com.example.hr_management_backend.features.notifications.service;

import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.notifications.model.OutboxNotification;
import com.example.hr_management_backend.features.notifications.model.OutboxStatus;
import com.example.hr_management_backend.features.notifications.repository.OutboxNotificationRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxNotificationService {

    private final OutboxNotificationRepository outboxRepository;
    private final PushNotificationService pushNotificationService;
    private final EmployeeRepository employeeRepository;
    private final ObjectMapper objectMapper;

    /**
     * Enqueues a notification into the transactional outbox table for future scheduled execution.
     */
    @Transactional
    public OutboxNotification enqueueNotification(
            Long bannerId,
            Long targetEmployeeId,
            String targetDepartment,
            String title,
            String body,
            Map<String, String> data,
            LocalDateTime scheduledAt
    ) {
        String payloadJson = null;
        if (data != null && !data.isEmpty()) {
            try {
                payloadJson = objectMapper.writeValueAsString(data);
            } catch (Exception e) {
                log.warn("[OutboxNotificationService] Failed to serialize payload data: {}", e.getMessage());
            }
        }

        OutboxNotification notification = OutboxNotification.builder()
                .bannerId(bannerId)
                .targetEmployeeId(targetEmployeeId)
                .targetDepartment(targetDepartment)
                .title(title)
                .body(body)
                .payloadData(payloadJson)
                .status(OutboxStatus.PENDING)
                .scheduledAt(scheduledAt != null ? scheduledAt : LocalDateTime.now())
                .retryCount(0)
                .createdAt(LocalDateTime.now())
                .build();

        OutboxNotification saved = outboxRepository.save(notification);
        log.info("[OutboxNotificationService] Enqueued outbox notification id={}, bannerId={}, scheduledAt={}",
                saved.getId(), bannerId, saved.getScheduledAt());
        return saved;
    }

    /**
     * Periodically processes due notifications (status = PENDING and scheduledAt <= NOW).
     * Hardened against multi-instance race conditions via atomic status transition (PENDING -> PROCESSING).
     * External HTTP FCM push is executed outside any open database transaction.
     * Runs every 60 seconds with 10 second initial delay.
     */
    @Scheduled(fixedDelay = 60000, initialDelay = 10000)
    public void processDueNotifications() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime staleThreshold = now.minusMinutes(5);
        List<OutboxNotification> dueList = outboxRepository.findDueNotifications(
                OutboxStatus.PENDING,
                now,
                staleThreshold,
                PageRequest.of(0, 50)
        );

        if (dueList.isEmpty()) {
            return;
        }

        log.info("[OutboxNotificationService] Found {} candidate due outbox notifications for dispatch", dueList.size());

        for (OutboxNotification n : dueList) {
            // Atomic state transition: claim item so no other replica dispatches it
            int claimed = outboxRepository.transitionStatus(n.getId(), OutboxStatus.PROCESSING, OutboxStatus.PENDING);
            if (claimed == 0) {
                // Another replica or worker claimed this notification concurrently
                continue;
            }
            dispatchSingleOutboxNotification(n);
        }
    }

    public void dispatchSingleOutboxNotification(OutboxNotification n) {
        try {
            Map<String, String> data = new HashMap<>();
            if (n.getPayloadData() != null && !n.getPayloadData().isBlank()) {
                try {
                    data = objectMapper.readValue(n.getPayloadData(), new TypeReference<Map<String, String>>() {});
                } catch (Exception e) {
                    log.warn("[OutboxNotificationService] Error deserializing payload for id={}: {}", n.getId(), e.getMessage());
                }
            }

            if (n.getBannerId() != null) {
                data.put("bannerId", String.valueOf(n.getBannerId()));
                data.put("click_action", "FLUTTER_NOTIFICATION_CLICK");
                data.put("route", "/engage");
            }

            if (n.getTargetEmployeeId() != null) {
                pushNotificationService.sendToEmployee(n.getTargetEmployeeId(), n.getTitle(), n.getBody(), data);
            } else if (n.getTargetDepartment() != null && !n.getTargetDepartment().isBlank()) {
                List<Long> empIds = employeeRepository.findActiveEmployeeIdsByDepartment(
                        n.getTargetDepartment().trim(),
                        java.time.LocalDate.now()
                );
                if (!empIds.isEmpty()) {
                    pushNotificationService.sendToEmployees(empIds, n.getTitle(), n.getBody(), data);
                }
            } else {
                pushNotificationService.broadcastToAll(n.getTitle(), n.getBody(), data);
            }

            n.setStatus(OutboxStatus.SENT);
            n.setSentAt(LocalDateTime.now());
            n.setErrorMessage(null);
            outboxRepository.save(n);
            log.info("[OutboxNotificationService] Dispatched outbox notification id={}, bannerId={}", n.getId(), n.getBannerId());
        } catch (Exception ex) {
            log.error("[OutboxNotificationService] Error dispatching notification id={}: {}", n.getId(), ex.getMessage());
            int newRetry = (n.getRetryCount() != null ? n.getRetryCount() : 0) + 1;
            n.setRetryCount(newRetry);
            n.setErrorMessage(ex.getMessage() != null ? ex.getMessage().substring(0, Math.min(ex.getMessage().length(), 490)) : "Unknown error");
            if (newRetry >= 3) {
                n.setStatus(OutboxStatus.FAILED);
            } else {
                n.setStatus(OutboxStatus.PENDING); // Return to pending for next retry attempt
            }
            outboxRepository.save(n);
        }
    }

    @Transactional
    public void cancelPendingForBanner(Long bannerId) {
        if (bannerId == null) return;
        List<OutboxNotification> pending = outboxRepository.findByBannerId(bannerId);
        for (OutboxNotification n : pending) {
            if (n.getStatus() == OutboxStatus.PENDING || n.getStatus() == OutboxStatus.PROCESSING) {
                n.setStatus(OutboxStatus.FAILED);
                n.setErrorMessage("Cancelled because parent banner was modified or deleted");
                outboxRepository.save(n);
            }
        }
    }
}
