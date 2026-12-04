package com.example.hr_management_backend.features.scribbil.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GuessSubmissionDto {
    private String roomCode;

    @NotBlank(message = "Guess cannot be blank")
    @Size(max = 100, message = "Guess must not exceed 100 characters")
    private String guess;
}
