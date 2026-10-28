package com.example.hr_management_backend.features.banners.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateCommentRequest {

    private Long parentCommentId; // null for top-level comment; populated for nested replies

    @NotBlank(message = "Comment content cannot be empty.")
    @Size(max = 2000, message = "Comment content cannot exceed 2000 characters.")
    private String content;
}
