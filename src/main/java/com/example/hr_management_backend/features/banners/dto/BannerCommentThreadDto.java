package com.example.hr_management_backend.features.banners.dto;

import lombok.*;

import java.util.ArrayList;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BannerCommentThreadDto {

    private Long bannerId;
    private int totalComments;

    @Builder.Default
    private List<String> replierNames = new ArrayList<>(); // First 3 distinct repliers for Teams collapsed pill

    private int otherReplierCount; // Count of remaining repliers beyond the first 3

    @Builder.Default
    private List<BannerCommentDto> comments = new ArrayList<>(); // Top-level comments with recursive nested replies
}
