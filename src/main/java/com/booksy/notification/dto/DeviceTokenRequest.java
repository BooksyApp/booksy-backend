package com.booksy.notification.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** #305: body for {@code POST /api/notifications/device-tokens}. */
public record DeviceTokenRequest(
        @NotBlank(message = "token is required") String token,
        @Pattern(regexp = "IOS|ANDROID|WEB", message = "platform must be IOS, ANDROID or WEB") @NotBlank(message = "platform is required") String platform) {}
