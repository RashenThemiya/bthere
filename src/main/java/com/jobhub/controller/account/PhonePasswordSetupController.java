package com.jobhub.controller.account;

import com.jobhub.dto.account.AccountApi.PasswordChanged;
import com.jobhub.dto.auth.PhonePasswordSetupRequest;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.auth.PhonePasswordSetupService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/v1/me/password/setup")
@PreAuthorize("hasAnyRole('CUSTOMER','SERVICE_PROVIDER')")
public class PhonePasswordSetupController {
    private final PhonePasswordSetupService service;

    @PostMapping("/authorize")
    public com.jobhub.dto.auth.PhoneCredentialsApi.Authorization authorize(@AuthenticationPrincipal AuthenticatedUser user) {
        return service.authorize(user);
    }

    @PostMapping
    public PasswordChanged setup(@AuthenticationPrincipal AuthenticatedUser user,
                                 @Valid @RequestBody PhonePasswordSetupRequest request) {
        return service.setup(user, request);
    }
}
