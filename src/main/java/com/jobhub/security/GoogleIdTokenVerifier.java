package com.jobhub.security;

import com.jobhub.exception.UnauthorizedException;
import com.jobhub.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Set;

@Service
public class GoogleIdTokenVerifier {

    private static final Set<String> ALLOWED_ISSUERS = Set.of(
            "https://accounts.google.com",
            "accounts.google.com"
    );

    private final JwtDecoder decoder;

    public GoogleIdTokenVerifier(
            @Value("${app.security.google.client-id}") String clientId,
            @Value("${app.security.google.jwk-set-uri}") String jwkSetUri
    ) {
        if (!StringUtils.hasText(clientId)) {
            this.decoder = null;
            return;
        }

        NimbusJwtDecoder nimbusDecoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        OAuth2TokenValidator<Jwt> issuerValidator = jwt ->
                ALLOWED_ISSUERS.contains(jwt.getIssuer() == null ? null : jwt.getIssuer().toString())
                        ? OAuth2TokenValidatorResult.success()
                        : failure("The Google token issuer is invalid");
        OAuth2TokenValidator<Jwt> audienceValidator = jwt ->
                jwt.getAudience().contains(clientId)
                        ? OAuth2TokenValidatorResult.success()
                        : failure("The Google token audience is invalid");

        nimbusDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(),
                issuerValidator,
                audienceValidator
        ));
        this.decoder = nimbusDecoder;
    }

    public GoogleIdentity verify(String idToken) {
        if (decoder == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_SIGN_IN_UNAVAILABLE",
                    "Google sign-in is not configured");
        }
        try {
            Jwt jwt = decoder.decode(idToken);
            String subject = jwt.getSubject();
            String email = jwt.getClaimAsString("email");
            Boolean emailVerified = jwt.getClaim("email_verified");

            if (!StringUtils.hasText(subject)
                    || !StringUtils.hasText(email)
                    || !Boolean.TRUE.equals(emailVerified)) {
                throw new UnauthorizedException("Google account email is not verified");
            }

            return new GoogleIdentity(subject, email, true);
        } catch (JwtException exception) {
            throw new UnauthorizedException("Invalid Google ID token");
        }
    }

    private OAuth2TokenValidatorResult failure(String description) {
        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error("invalid_token", description, null)
        );
    }
}
