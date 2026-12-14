package com.jobhub.service.auth;

import com.jobhub.dto.auth.*;
import com.jobhub.dto.account.AccountApi;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class AuthenticationLogRedactionTest {
    @Test void frameworkObjectLoggingCannotPrintPasswordsOtpsOrBearerGrants() {
        String secret="unique-sensitive-value";
        List<Object> bodies=List.of(new LoginRequest("provider",secret),
                new RegisterRequest("test@example.com",secret,RegistrationType.SERVICE_PROVIDER),
                new OtpVerifyRequest("+94771234567",secret,RegistrationType.SERVICE_PROVIDER),
                new EmailVerificationRequest("test@example.com",secret),
                new GoogleLoginRequest(secret,RegistrationType.SERVICE_PROVIDER),
                new RefreshTokenRequest(secret),new LoginResponse(secret,secret,"Bearer",900,null),
                new PhonePasswordSetupRequest(secret,secret),new PhoneCredentialsApi.Verify("+94771234567",secret),
                new PhoneCredentialsApi.Authorization(secret,300),new PhoneCredentialsApi.Reset(secret,secret),
                new AccountApi.PasswordChange(secret,secret,true));
        for(Object body:bodies) assertThat(body.toString()).doesNotContain(secret).contains("REDACTED");
    }
}
