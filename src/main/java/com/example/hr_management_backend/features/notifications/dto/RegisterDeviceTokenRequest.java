package com.example.hr_management_backend.features.notifications.dto;

import com.example.hr_management_backend.features.notifications.model.DeviceType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RegisterDeviceTokenRequest {

    @NotBlank(message = "FCM registration token cannot be blank")
    @Size(max = 512, message = "FCM registration token must not exceed 512 characters")
    private String token;

    @NotNull(message = "Device type must be specified (ANDROID, WEB, IOS)")
    private DeviceType deviceType;

    @Size(max = 100, message = "Device name must not exceed 100 characters")
    private String deviceName;
}
