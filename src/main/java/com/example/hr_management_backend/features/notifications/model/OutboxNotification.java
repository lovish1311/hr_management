package com.example.hr_management_backend.features.notifications.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "outbox_notifications", indexes = {
    @Index(name = "idx_outbox_status_scheduled", columnList = "status, scheduledAt"),
    @Index(name = "idx_outbox_banner_id", columnList = "bannerId")
})
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OutboxNotification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long bannerId;

    private Long targetEmployeeId; // null = broadcast to all or target department

    private String targetDepartment; // null = all departments

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, length = 500)
    private String body;

    @Column(length = 1000)
    private String payloadData;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private OutboxStatus status = OutboxStatus.PENDING;

    @Column(nullable = false)
    private LocalDateTime scheduledAt;

    private LocalDateTime sentAt;

    private LocalDateTime processingStartedAt;

    @Builder.Default
    private Integer retryCount = 0;

    @Column(length = 500)
    private String errorMessage;

    @Builder.Default
    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
