package com.jobhub.controller.provider;

import com.jobhub.dto.provider.ProviderPersonalAddressApi.Request;
import com.jobhub.dto.provider.ProviderPersonalAddressApi.Response;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ProviderPersonalAddressService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** The provider's personal address. Does not change service areas, coverage or market. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/providers/me/personal-address")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
public class ProviderPersonalAddressController {
    private final ProviderPersonalAddressService service;

    @GetMapping
    public Response get(@AuthenticationPrincipal AuthenticatedUser user) {
        return service.get(user.id());
    }

    @PutMapping
    public Response replace(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody Request in) {
        return service.replace(user.id(), in);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@AuthenticationPrincipal AuthenticatedUser user) {
        service.clear(user.id());
    }
}
