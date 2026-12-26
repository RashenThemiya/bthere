package com.jobhub.controller.support;

import com.jobhub.dto.support.SupportApi.LegalAccept;
import com.jobhub.dto.support.SupportApi.LegalAcceptanceStatus;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.support.LegalAcceptanceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Terms / Privacy acceptance for the signed-in customer or provider. See docs/LEGAL_ACCEPTANCE_API.md. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/me/legal-acceptances")
@PreAuthorize("hasAnyRole('CUSTOMER','SERVICE_PROVIDER')")
public class LegalAcceptanceController {
    private final LegalAcceptanceService service;

    @GetMapping
    public LegalAcceptanceStatus status(@AuthenticationPrincipal AuthenticatedUser user,
                                        @RequestParam(required = false) String audience,
                                        @RequestParam(required = false) Long marketId,
                                        @RequestParam(required = false) String lang) {
        return service.status(user, audience, marketId, lang);
    }

    @PostMapping
    public LegalAcceptanceStatus accept(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody LegalAccept in,
                                        HttpServletRequest http) {
        return service.accept(user, in, http.getRemoteAddr(), http.getHeader("User-Agent"));
    }
}
