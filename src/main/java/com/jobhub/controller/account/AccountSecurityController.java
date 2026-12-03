package com.jobhub.controller.account;

import com.jobhub.dto.account.AccountApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.account.AccountDeletionService;
import com.jobhub.service.account.AccountSecurityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Privacy & Security for the signed-in customer or provider. See docs/HELP_PRIVACY_SECURITY_API.md. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/me")
@PreAuthorize("hasAnyRole('CUSTOMER','SERVICE_PROVIDER')")
public class AccountSecurityController {
    private final AccountSecurityService security;
    private final AccountDeletionService deletion;

    @GetMapping("/security")
    public Security security(@AuthenticationPrincipal AuthenticatedUser user) {
        return security.security(user.id());
    }

    @PostMapping("/password")
    public PasswordChanged changePassword(@AuthenticationPrincipal AuthenticatedUser user,
                                          @Valid @RequestBody PasswordChange in, HttpServletRequest http) {
        return security.changePassword(user, in, http.getRemoteAddr(), http.getHeader("User-Agent"));
    }

    @GetMapping("/sessions")
    public Sessions sessions(@AuthenticationPrincipal AuthenticatedUser user) {
        return security.sessions(user);
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long sessionId) {
        security.revoke(user, sessionId);
    }

    @PostMapping("/sessions/revoke-others")
    public Revoked revokeOthers(@AuthenticationPrincipal AuthenticatedUser user) {
        return security.revokeOthers(user);
    }

    @GetMapping("/account-deletion")
    public Deletion deletionStatus(@AuthenticationPrincipal AuthenticatedUser user) {
        return deletion.status(user.id());
    }

    @PostMapping("/account-deletion")
    @ResponseStatus(HttpStatus.CREATED)
    public Deletion requestDeletion(@AuthenticationPrincipal AuthenticatedUser user,
                                    @Valid @RequestBody DeletionRequest in, HttpServletRequest http) {
        return deletion.request(user.id(), in, http.getRemoteAddr(), http.getHeader("User-Agent"));
    }

    @DeleteMapping("/account-deletion")
    public Deletion cancelDeletion(@AuthenticationPrincipal AuthenticatedUser user) {
        return deletion.cancel(user.id());
    }
}
