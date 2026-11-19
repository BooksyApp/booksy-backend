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

        // ENG-2: what the person agreed to on the form. Optional, additive: an older client
        // sends nothing and no consent is claimed on its behalf.
        @jakarta.validation.Valid Consent consent,

        // The one referral code: a friend's share link carried through sign-up. Optional; a
        // bad or self-used code is ignored rather than failing the registration.
        @Size(max = 40) String referralCode
) {
    public RegisterRequest(String firstName, String lastName, String email, String password, String phone,
                           String role, String businessName, Consent consent) {
        this(firstName, lastName, email, password, phone, role, businessName, consent, null);
    }

    /** The boxes ticked at sign-up and the wording version shown. */
    public record Consent(Boolean acceptTerms, String termsVersion, Boolean marketingOptIn, String source) {}

    public RegisterRequest(String firstName, String lastName, String email, String password, String phone,
                           String role, String businessName) {
        this(firstName, lastName, email, password, phone, role, businessName, null);
    }
}
