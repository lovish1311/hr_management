package com.example.hr_management_backend.features.banners.repository;

import com.example.hr_management_backend.features.banners.model.BannerComment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface BannerCommentRepository extends JpaRepository<BannerComment, Long> {

    /**
     * Retrieves all comments and replies for a given banner ordered chronologically.
     * Index-backed via idx_banner_comments_banner_parent.
     */
    List<BannerComment> findByBannerIdOrderByCreatedAtAsc(Long bannerId);

    /**
     * Checks if a parent comment has any existing replies (used for tombstone deletion).
     */
    boolean existsByParentCommentId(Long parentCommentId);

    /**
     * Counts visible (non-deleted) comments for a banner.
     */
    long countByBannerIdAndIsDeletedFalse(Long bannerId);

    /**
     * Purges all comments when a banner is permanently removed.
     */
    @Modifying
    @Query("DELETE FROM BannerComment c WHERE c.bannerId = :bannerId")
    void deleteByBannerId(@Param("bannerId") Long bannerId);

    @Modifying
    @Query("DELETE FROM BannerComment c WHERE c.bannerId IN :bannerIds")
    void deleteByBannerIdIn(@Param("bannerIds") java.util.Collection<Long> bannerIds);
}
