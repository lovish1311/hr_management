package com.example.hr_management_backend.features.banners.repository;

import com.example.hr_management_backend.features.banners.model.BannerCommentReaction;
import com.example.hr_management_backend.features.banners.model.BannerReactionType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface BannerCommentReactionRepository extends JpaRepository<BannerCommentReaction, Long> {

    /**
     * Batch fetch all reactions for a collection of comment IDs to avoid N+1 queries.
     * Index-backed via idx_comment_reactions_comment_type.
     */
    List<BannerCommentReaction> findByCommentIdIn(Collection<Long> commentIds);

    /**
     * Finds single reaction entry for an employee on a comment.
     */
    Optional<BannerCommentReaction> findByCommentIdAndEmployeeIdAndReactionType(
            Long commentId, Long employeeId, BannerReactionType reactionType
    );

    @Modifying
    @Query(value = "INSERT INTO banner_comment_reactions (comment_id, employee_id, reaction_type, created_at) " +
            "VALUES (:commentId, :employeeId, :reactionType, NOW()) " +
            "ON CONFLICT (comment_id, employee_id, reaction_type) DO NOTHING", nativeQuery = true)
    int insertIgnore(
            @Param("commentId") Long commentId,
            @Param("employeeId") Long employeeId,
            @Param("reactionType") String reactionType
    );

    /**
     * Delete an employee's reaction on a comment.
     */
    @Modifying
    @Query("DELETE FROM BannerCommentReaction r WHERE r.commentId = :commentId AND r.employeeId = :employeeId AND r.reactionType = :reactionType")
    void deleteReaction(
            @Param("commentId") Long commentId,
            @Param("employeeId") Long employeeId,
            @Param("reactionType") BannerReactionType reactionType
    );

    /**
     * Purges all reactions for comments belonging to a list of IDs.
     */
    @Modifying
    @Query("DELETE FROM BannerCommentReaction r WHERE r.commentId IN :commentIds")
    void deleteByCommentIdIn(@Param("commentIds") Collection<Long> commentIds);
    @Modifying
    @Query("DELETE FROM BannerCommentReaction r WHERE r.commentId IN (SELECT c.id FROM BannerComment c WHERE c.bannerId IN :bannerIds)")
    void deleteByBannerIdIn(@Param("bannerIds") Collection<Long> bannerIds);
}
