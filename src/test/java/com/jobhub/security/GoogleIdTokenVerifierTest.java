package com.jobhub.security;

import com.jobhub.exception.ApiException;
import com.jobhub.exception.UnauthorizedException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleIdTokenVerifierTest {
    private static final String JWK_URI = "https://www.googleapis.com/oauth2/v3/certs";

    @Test
    void missingClientIdDisablesGoogleSignIn() {
        GoogleIdTokenVerifier verifier = new GoogleIdTokenVerifier("  ", JWK_URI);

        assertThatThrownBy(() -> verifier.verify("any-token"))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(error.getCode()).isEqualTo("GOOGLE_SIGN_IN_UNAVAILABLE");
                });
    }

    @Test
    void configuredClientIdDoesNotAcceptInvalidTokens() {
        GoogleIdTokenVerifier verifier = new GoogleIdTokenVerifier("client-id", JWK_URI);

        assertThatThrownBy(() -> verifier.verify("not-a-valid-jwt"))
                .isInstanceOf(UnauthorizedException.class);
    }
}
