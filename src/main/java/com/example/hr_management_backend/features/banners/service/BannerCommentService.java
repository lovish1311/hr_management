package com.example.hr_management_backend.features.banners.service;

import com.example.hr_management_backend.features.banners.dto.BannerCommentDto;
import com.example.hr_management_backend.features.banners.dto.BannerCommentThreadDto;
import com.example.hr_management_backend.features.banners.dto.CreateCommentRequest;
import com.example.hr_management_backend.features.banners.model.BannerReactionType;

public interface BannerCommentService {

    /**
     * Retrieves threaded comments for a banner, sorted according to the requested criteria,
     * with pinned comments floating to the top.
     *
     * @param bannerId          Banner ID
     * @param currentEmployeeId Authenticated employee ID (for resolving userReactions)
     * @param sortBy            LATEST, OLDEST, MOST_LIKED, MOST_REPLIED
     * @return Thread DTO containing total counts, preview replier names, and nested comment tree
     */
    BannerCommentThreadDto getThread(Long bannerId, Long currentEmployeeId, String sortBy);

    /**
     * Adds a top-level comment or a nested reply.
     */
    BannerCommentDto addComment(Long bannerId, CreateCommentRequest request, Long employeeId);

    /**
     * Toggles social emoji reaction on a comment (👍, ❤️, 🎉, etc.).
     */
    BannerCommentDto toggleReaction(Long commentId, BannerReactionType reactionType, Long employeeId, String action);

    /**
     * Toggles pinned status on a comment (Admin / HR / Author authority required).
     */
    BannerCommentDto togglePin(Long commentId, Long employeeId, String actorEmail);

    /**
     * Deletes a comment (tombstone pattern if child replies exist; hard delete otherwise).
     */
    void deleteComment(Long commentId, Long employeeId, String actorEmail);

    /**
     * Deletes a comment with explicit administrative privilege override.
     */
    void deleteComment(Long commentId, Long employeeId, String actorEmail, boolean isPrivileged);
}
