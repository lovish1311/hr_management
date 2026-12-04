package com.example.hr_management_backend.features.notifications.repository;

import com.example.hr_management_backend.features.notifications.model.OutboxNotification;
import com.example.hr_management_backend.features.notifications.model.OutboxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface OutboxNotificationRepository extends JpaRepository<OutboxNotification, Long> {

    @Query("SELECT o FROM OutboxNotification o WHERE (o.status = :status OR (o.status = com.example.hr_management_backend.features.notifications.model.OutboxStatus.PROCESSING AND o.processingStartedAt < :staleThreshold)) AND o.scheduledAt <= :now ORDER BY o.scheduledAt ASC")
    List<OutboxNotification> findDueNotifications(
            @Param("status") OutboxStatus status,
            @Param("now") LocalDateTime now,
            @Param("staleThreshold") LocalDateTime staleThreshold,
            Pageable pageable
    );

    @Transactional
    @Modifying
    @Query("UPDATE OutboxNotification o SET o.status = :newStatus WHERE o.id = :id AND o.status = :expectedStatus")
    int transitionStatus(
            @Param("id") Long id,
            @Param("newStatus") OutboxStatus newStatus,
            @Param("expectedStatus") OutboxStatus expectedStatus
    );

    @Transactional
    @Modifying
    @Query("UPDATE OutboxNotification o SET o.status = com.example.hr_management_backend.features.notifications.model.OutboxStatus.PROCESSING, o.processingStartedAt = :now WHERE o.id = :id AND (o.status = com.example.hr_management_backend.features.notifications.model.OutboxStatus.PENDING OR (o.status = com.example.hr_management_backend.features.notifications.model.OutboxStatus.PROCESSING AND o.processingStartedAt < :staleThreshold))")
    int claimNotification(
            @Param("id") Long id,
            @Param("now") LocalDateTime now,
            @Param("staleThreshold") LocalDateTime staleThreshold
    );

    List<OutboxNotification> findByBannerId(Long bannerId);

    void deleteByBannerId(Long bannerId);

    @Modifying
    @Query("DELETE FROM OutboxNotification o WHERE o.bannerId IN :bannerIds")
    void deleteByBannerIdIn(@Param("bannerIds") java.util.Collection<Long> bannerIds);
}
