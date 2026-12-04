package com.example.hr_management_backend.features.tambola.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CreateTambolaGameDto {
    @Size(max = 100, message = "Title must not exceed 100 characters")
    private String title;
    private Integer autoDrawIntervalSeconds; // null for manual draw, or >0 for auto
}
