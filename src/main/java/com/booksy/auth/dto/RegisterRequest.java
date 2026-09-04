package com.booksy.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "First name is required")
        String firstName,

        @NotBlank(message = "Last name is required")
        String lastName,

        @NotBlank(message = "Email is required")
        @Email(message = "Email must be valid")
        String email,

        @NotBlank(message = "Password is required")
        @Size(min = 8, message = "Password must be at least 8 characters")
        String password,

        String phone,

        // #94: "BUSINESS_OWNER" or "CUSTOMER" — defaults to "BUSINESS_OWNER" if null.
        @Pattern(regexp = "CUSTOMER|BUSINESS_OWNER", message = "role must be CUSTOMER or BUSINESS_OWNER")
        String role,

        // #230: optional — names the business created for a BUSINESS_OWNER on sign-up.
        @Size(max = 255) String businessName
) {}
