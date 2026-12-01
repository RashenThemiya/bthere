package com.jobhub.controller.provider;

import com.jobhub.dto.job.ProviderBookingListApi;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.customer.ProviderBookingListService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Read-only booking recovery list; the owner comes from the SERVICE_PROVIDER token, never from the client. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/providers/me")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
public class ProviderBookingListController {
    private final ProviderBookingListService service;

    @GetMapping("/bookings")
    public ProviderBookingListApi.Page bookings(@AuthenticationPrincipal AuthenticatedUser user,
                                                @RequestParam(required = false) String scope,
                                                @RequestParam(required = false) List<String> status,
                                                @RequestParam(required = false) Integer limit,
                                                @RequestParam(required = false) String cursor,
                                                @RequestParam(required = false) String scheduledDate) {
        return service.list(user.id(), scope, status, limit, cursor, scheduledDate);
    }
}
