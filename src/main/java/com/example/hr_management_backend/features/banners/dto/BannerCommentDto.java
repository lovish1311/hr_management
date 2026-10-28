package com.example.hr_management_backend.features.banners.dto;

import lombok.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BannerCommentDto {

    private Long id;
    private Long bannerId;
    private Long parentCommentId;
    private Long employeeId;
    private String authorName;
    private String authorEmail;
    private String authorDepartment;
    private String authorProfilePicture;
    private String content;

    private Boolean isPinned;
    private String pinnedBy;
    private LocalDateTime pinnedAt;

    private Boolean isDeleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Builder.Default
    private Map<String, Long> reactionCounts = new LinkedHashMap<>();

    @Builder.Default
    private Set<String> userReactions = new LinkedHashSet<>();

    private long totalReactions;

    private int replyCount;

    @Builder.Default
    private List<BannerCommentDto> replies = new ArrayList<>();
}
