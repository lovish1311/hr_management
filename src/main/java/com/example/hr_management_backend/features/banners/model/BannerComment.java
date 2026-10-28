package com.example.hr_management_backend.features.banners.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(
    name = "banner_comments",
    indexes = {
        @Index(name = "idx_banner_comments_banner_parent", columnList = "banner_id, parent_comment_id, created_at"),
        @Index(name = "idx_banner_comments_pinned", columnList = "banner_id, is_pinned")
    }
)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BannerComment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "banner_id", nullable = false)
    private Long bannerId;

    @Column(name = "parent_comment_id")
    private Long parentCommentId; // null = top-level comment; non-null = reply to parent comment

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @Column(name = "author_name", nullable = false, length = 150)
    private String authorName;

    @Column(name = "author_email", length = 150)
    private String authorEmail;

    @Column(name = "author_department", length = 100)
    private String authorDepartment;

    @Column(name = "author_profile_picture", length = 500)
    private String authorProfilePicture;

    @Column(nullable = false, length = 2000)
    private String content;

    @Column(name = "is_pinned", nullable = false)
    @Builder.Default
    private Boolean isPinned = false;

    @Column(name = "pinned_by", length = 150)
    private String pinnedBy;

    @Column(name = "pinned_at")
    private LocalDateTime pinnedAt;

    @Column(name = "is_deleted", nullable = false)
    @Builder.Default
    private Boolean isDeleted = false; // Tombstone flag to preserve child reply trees

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (isPinned == null) {
            isPinned = false;
        }
        if (isDeleted == null) {
            isDeleted = false;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
