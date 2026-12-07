package com.example.hr_management_backend.features.banners.repository;

import com.example.hr_management_backend.features.banners.model.Banner;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface BannerRepository extends JpaRepository<Banner, Long> {

    /**
     * Query active candidate banners that have not expired.
     * In-memory filtering will evaluate start_date and target_department
     * to eliminate stale cache delays and department cache collisions.
     */
    @Query("SELECT b FROM Banner b WHERE b.isActive = true AND b.expiryDate >= :now ORDER BY b.displayOrder ASC, b.createdAt DESC")
    List<Banner> findActiveCandidates(@Param("now") LocalDateTime now);

    /**
     * For Admin Management Console: retrieve all banners (active, scheduled, expired)
     */
    List<Banner> findAllByOrderByCreatedAtDesc();

    /**
     * Counts active banners overlapping a given window [windowStart, windowEnd] to enforce the concurrency limit.
     */
    long countByIsActiveTrueAndStartDateLessThanEqualAndExpiryDateGreaterThanEqual(LocalDateTime windowEnd, LocalDateTime windowStart);

    long countByIsActiveTrueAndStartDateLessThanEqualAndExpiryDateGreaterThanEqualAndIdNot(
            LocalDateTime windowEnd, LocalDateTime windowStart, Long excludeId);

    /**
     * Duplicate check for automated birthday and anniversary banners.
     */
    boolean existsByTargetEmployeeIdAndCelebrationTypeAndStartDateLessThanEqualAndExpiryDateGreaterThanEqual(
            Long targetEmployeeId,
            com.example.hr_management_backend.features.banners.model.CelebrationType celebrationType,
            LocalDateTime maxStart,
            LocalDateTime minExpiry
    );

    /**
     * Finds expired banners for automated cleanup.
     */
    List<Banner> findByExpiryDateBefore(LocalDateTime expiry);

    /**
     * Finds expired celebration banners for batch purging.
     */
    List<Banner> findByBannerTypeAndExpiryDateBefore(com.example.hr_management_backend.features.banners.model.BannerType bannerType, LocalDateTime expiry);

    @Query("SELECT b FROM Banner b WHERE b.bannerType = com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION " +
           "AND b.expiryDate < :expiry AND (b.createdByEmail = 'system.milestone@company.internal' OR (b.createdByEmail IS NULL AND b.createdById IS NULL))")
    List<Banner> findExpiredSystemCelebrations(@Param("expiry") LocalDateTime expiry);

    /**
     * Deletes expired celebration banners.
     */
    void deleteByExpiryDateBefore(LocalDateTime expiry);
}

