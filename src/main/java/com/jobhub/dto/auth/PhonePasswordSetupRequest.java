package com.jobhub.dto.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The account/phone identity is taken from the authenticated, recent phone-OTP session. */
public record PhonePasswordSetupRequest(
        @NotBlank @Size(max = 200) String authorizationToken,
        @NotBlank @Size(min = 10, max = 72) String newPassword
) {
    @Override public String toString() { return "PhonePasswordSetupRequest[REDACTED]"; }
}
