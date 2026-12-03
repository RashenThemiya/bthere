package com.jobhub.controller.provider;

import com.jobhub.dto.customer.ContactChangeApi.*;
import com.jobhub.dto.customer.ProfileOverviewApi.Contacts;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.auth.ContactChangeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * The signed-in provider's account email / phone (the sign-in identifiers on the user account, not profile fields).
 * Same two-step flow as customers: step 1 sends a code to the new address, step 2 verifies it and only then saves.
 * See docs/PROVIDER_PERSONAL_INFO_API.md.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/providers/me/contacts")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
public class ProviderContactController {
    private final ContactChangeService service;

    @GetMapping
    public Contacts get(@AuthenticationPrincipal AuthenticatedUser user) {
        return service.contacts(user.id());
    }

    @PostMapping("/phone/otp")
    public CodeSent requestPhoneCode(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody PhoneCodeRequest in) {
        return service.requestPhoneCode(user.id(), in.phoneNumber());
    }

    @PostMapping("/phone/verify")
    public Contacts verifyPhone(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody PhoneVerifyRequest in) {
        return service.verifyPhone(user.id(), in);
    }

    @PostMapping("/email/otp")
    public CodeSent requestEmailCode(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody EmailCodeRequest in) {
        return service.requestEmailCode(user.id(), in.email());
    }

    @PostMapping("/email/verify")
    public Contacts verifyEmail(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody EmailVerifyRequest in) {
        return service.verifyEmail(user.id(), in);
    }
}
