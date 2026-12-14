package com.jobhub.controller.provider;

import com.jobhub.dto.auth.PhoneCredentialsApi.Onboarding;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.provider.*;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/providers/me/auth-onboarding")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
public class ProviderAuthenticationOnboardingController {
    private final UserRepository users;
    private final ServiceProviderRepository providers;
    private final ServiceProviderMarketRepository assignments;
    private final MarketRepository markets;
    @GetMapping @Transactional(readOnly=true)
    public Onboarding get(@AuthenticationPrincipal AuthenticatedUser principal) {
        var user=users.findById(principal.id()).orElseThrow();
        boolean complete=providers.findByUserId(principal.id()).filter(p -> p.getFirstName()!=null && !p.getFirstName().isBlank()
                && p.getLastName()!=null && !p.getLastName().isBlank() && p.getDateOfBirth()!=null
                && p.getGender()!=null && !p.getGender().isBlank()).filter(p -> assignments.findByServiceProviderIdAndStatus(p.getServiceProviderId(),"ACTIVE")
                    .flatMap(a -> markets.findById(a.getMarketId())).filter(m -> "ACTIVE".equals(m.getStatus())).isPresent()).isPresent();
        boolean phone=user.isPhoneVerified() && user.getPhoneNumber()!=null,password=user.getPasswordHash()!=null;
        String step=!user.isProviderOnboardingRequired()?"READY":!phone?"VERIFY_PHONE":!password?"SET_PASSWORD":!complete?"COMPLETE_PROFILE":"READY";
        return new Onboarding(phone,password,complete,user.isProviderOnboardingRequired(),step);
    }
}
