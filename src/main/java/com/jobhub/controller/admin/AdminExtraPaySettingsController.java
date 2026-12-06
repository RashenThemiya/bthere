package com.jobhub.controller.admin;

import com.jobhub.dto.job.BookingRequestsApi.ExtraPaySettings;
import com.jobhub.dto.job.BookingRequestsApi.ExtraPaySettingsUpdate;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.customer.ExtraPayService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** "Add extra" choices shown to customers when a search finds no provider, per service option. */
@RestController @RequiredArgsConstructor
@RequestMapping("/api/v1/admin/service-options/{optionId}/extra-pay-settings")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminExtraPaySettingsController {
    private final ExtraPayService service;

    @GetMapping
    public ExtraPaySettings get(@PathVariable Long optionId) { return service.settings(optionId); }

    @PutMapping
    public ExtraPaySettings update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long optionId,
                                   @Valid @RequestBody ExtraPaySettingsUpdate input) {
        return service.update(user.id(), optionId, input);
    }
}
