package com.booksy.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        // UX-5: optional for a customer (asked at the first booking); AuthService.register
        // still requires both for a BUSINESS_OWNER.
        @Size(max = 100, message = "First name is too long") String firstName,

        @Size(max = 100, message = "Last name is too long") String lastName,

        @NotBlank(message = "Email is required") @Email(message = "Email must be valid") String email,

        @NotBlank(message = "Password is required") @Size(min = 8, message = "Password must be at least 8 characters") String password,

        @Size(max = 40, message = "Phone is too long") String phone,

        // #94: "BUSINESS_OWNER" or "CUSTOMER" — defaults to "BUSINESS_OWNER" if null.
        @Pattern(regexp = "CUSTOMER|BUSINESS_OWNER", message = "role must be CUSTOMER or BUSINESS_OWNER") String role,

        // #230: optional — names the business created for a BUSINESS_OWNER on sign-up.
        @Size(max = 255) String businessName,

        // How the salon found booqi: referral | instagram | sales | search | other. Optional;
        // anything else is stored as "other".
        @Size(max = 40) String acquisitionSource,

        @Size(max = 255) String acquisitionDetail,

        // The referral code of the salon owner who invited this salon, if any.
        @Size(max = 40) String referralCode
) {
    /** The shape before acquisition tracking existed; keeps older callers and tests valid. */
    public RegisterRequest(String firstName, String lastName, String email, String password,
                           String phone, String role, String businessName) {
        this(firstName, lastName, email, password, phone, role, businessName, null, null, null);
    }
}
