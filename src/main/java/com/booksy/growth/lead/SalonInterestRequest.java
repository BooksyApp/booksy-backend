package com.booksy.growth.lead;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Public "first 20 salons" form. {@code website} is the honeypot: humans leave it empty. */
public record SalonInterestRequest(
        @NotBlank(message = "Salon name is required") @Size(min = 2, max = 120, message = "Salon name must be 2-120 characters") String salonName,
        @NotBlank(message = "Contact name is required") @Size(max = 100, message = "At most 100 characters") String contactName,
        @NotBlank(message = "Phone is required") @Size(max = 30, message = "At most 30 characters") String phone,
        @NotBlank(message = "Email is required") @Email(message = "A valid email is required") @Size(max = 254, message = "At most 254 characters") String email,
        @NotBlank(message = "Address is required") @Size(max = 200, message = "At most 200 characters") String address,
        @Size(max = 120, message = "At most 120 characters") String instagram,
        @Pattern(regexp = "MORNING|AFTERNOON|EVENING|ANY", message = "Must be MORNING, AFTERNOON, EVENING or ANY") String preferredTime,
        @Size(max = 1000, message = "At most 1000 characters") String message,
        @Size(max = 64, message = "At most 64 characters") String source,
        String website,
        String locale) {
}
