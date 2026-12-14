package com.jobhub.dto.auth;

import jakarta.validation.constraints.*;
import java.time.Instant;

public final class PhoneCredentialsApi {
    private PhoneCredentialsApi() {}
    public record Phone(@NotBlank @Pattern(regexp="^\\+[1-9][0-9]{7,14}$") String phoneNumber) {}
    public record Verify(@NotBlank @Pattern(regexp="^\\+[1-9][0-9]{7,14}$") String phoneNumber,
                         @NotBlank @Pattern(regexp="[0-9]{6}") String otp) {
        @Override public String toString() { return "Verify[REDACTED]"; }
    }
    public record Authorization(String authorizationToken,long expiresIn) {
        @Override public String toString() { return "Authorization[REDACTED]"; }
    }
    public record Reset(@NotBlank @Size(max=200) String authorizationToken,
                        @NotBlank @Size(min=10,max=72) String newPassword) {
        @Override public String toString() { return "Reset[REDACTED]"; }
    }
    public record ResetResult(Instant passwordChangedAt,int sessionsRevoked) {}
    public record Onboarding(boolean phoneVerified,boolean hasPassword,boolean profileCompleted,
                             boolean onboardingRequired,String nextStep) {}
}
