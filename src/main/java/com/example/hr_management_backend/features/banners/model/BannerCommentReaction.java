package com.example.hr_management_backend.features.banners.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(
    name = "banner_comment_reactions",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_comment_emp_reaction", columnNames = {"comment_id", "employee_id", "reaction_type"})
    },
    indexes = {
        @Index(name = "idx_comment_reactions_comment_type", columnList = "comment_id, reaction_type"),
        @Index(name = "idx_comment_reactions_emp_comment", columnList = "employee_id, comment_id")
    }
)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BannerCommentReaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "comment_id", nullable = false)
    private Long commentId;

    @Column(name = "employee_id", nullable = false)
    private Long employeeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "reaction_type", nullable = false, length = 32)
    private BannerReactionType reactionType;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
