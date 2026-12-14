package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderProfileRequest;
import com.jobhub.dto.provider.ProviderProfileResponse;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.provider.ServiceProviderMarket;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.repository.provider.ServiceProviderMarketRepository;
import com.jobhub.repository.market.MarketRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class ProviderProfileService {

    private final ServiceProviderRepository serviceProviderRepository;

    private final com.jobhub.service.upload.ProfilePhotoUrls photoUrls;
    private final ServiceProviderMarketRepository providerMarketRepository;
    private final MarketRepository marketRepository;
    private final ProviderServiceApprovalService approvalService;
    private final com.jobhub.repository.account.AccountDeletionRequestRepository deletionRequests;
    private final com.jobhub.repository.job.JobRepository jobRepository;
    private final com.jobhub.repository.auth.UserRepository accountUsers;

    /** Team assignments in these states do not make the booking the provider's (same rule as the bookings list). */
    static final java.util.Set<String> INACTIVE_ASSIGNMENTS = java.util.Set.of("CANCELLED", "REMOVED", "DECLINED");

    @Transactional(readOnly = true)
    public ProviderProfileResponse get(Long userId) {
        return toResponse(findByUserId(userId));
    }

    @Transactional
    public ProviderProfileResponse upsert(Long userId, ProviderProfileRequest request) {
        var account=accountUsers.lockById(userId).orElseThrow(() -> new ResourceNotFoundException("User was not found"));
        if(account.isProviderOnboardingRequired() && (!account.isPhoneVerified() || account.getPasswordHash()==null))
            throw new com.jobhub.exception.ApiException(org.springframework.http.HttpStatus.FORBIDDEN,"PASSWORD_SETUP_REQUIRED",
                    "Verify your phone and set a password before creating the Provider profile");
        validateMarketId(request.marketId());

        ServiceProvider provider = serviceProviderRepository.findByUserId(userId)
                .orElseGet(() -> newProvider(userId));
        boolean initial=provider.getServiceProviderId()==null;
        provider.setFirstName(request.firstName().trim());
        provider.setLastName(request.lastName().trim());
        provider.setNicNumber(optional(request.nicNumber()));
        provider.setPassportNumber(optional(request.passportNumber()));
        provider.setDateOfBirth(request.dateOfBirth());
        provider.setGender(request.gender().trim());
        provider.setProfilePhoto(optional(request.profilePhoto()));
        provider.setBio(optional(request.bio()));
        // While account deletion is pending the provider stays UNAVAILABLE so matching skips them.
        if(initial) provider.setAvailabilityStatus("OFFLINE");
        if(deletionPending(userId)) provider.setAvailabilityStatus("UNAVAILABLE");
        // Only a new profile starts ACTIVE; saving the profile must not lift a suspension (admin reactivates).
        if (provider.getStatus() == null) provider.setStatus("ACTIVE");
        provider = serviceProviderRepository.save(provider);
        replaceMarket(provider.getServiceProviderId(), request.marketId());
        approvalService.refreshProviderApprovals(provider.getServiceProviderId());
        if(account.isProviderOnboardingRequired()) { account.setProviderOnboardingRequired(false); accountUsers.save(account); }
        return toResponse(provider);
    }

    /**
     * Updates only availabilityStatus. A provider whose account is not ACTIVE (e.g. SUSPENDED) may go
     * UNAVAILABLE or OFFLINE but cannot become AVAILABLE. Account (user) INACTIVE/SUSPENDED is rejected by auth.
     */
    @Transactional
    public com.jobhub.dto.provider.ProviderAvailabilityStatusApi.Response updateAvailability(
            Long userId, String availabilityStatus) {
        ServiceProvider provider = findByUserId(userId);
        String value = availabilityStatus.trim().toUpperCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("AVAILABLE", "UNAVAILABLE", "OFFLINE").contains(value)) {
            throw new IllegalArgumentException("Availability status must be AVAILABLE, UNAVAILABLE or OFFLINE");
        }
        if (!"UNAVAILABLE".equals(value) && deletionPending(userId)) {
            throw new com.jobhub.exception.ConflictException(
                    "Your account is scheduled for deletion; cancel the deletion request to take bookings again",
                    "ACCOUNT_DELETION_PENDING");
        }
        if ("AVAILABLE".equals(value) && !"ACTIVE".equals(provider.getStatus())) {
            if (com.jobhub.service.customer.PenaltyHold.STATUS.equals(provider.getStatus()))
                throw new com.jobhub.exception.ConflictException(
                        "You have unpaid penalties. Top up your wallet to pay them in full before taking new bookings",
                        "PENALTY_PAYMENT_HOLD");
            throw new com.jobhub.exception.ConflictException("SUSPENDED".equals(provider.getStatus())
                    ? "Your provider account is suspended; contact support"
                    : "Your provider account is not active");
        }
        provider.setAvailabilityStatus(value);
        provider = serviceProviderRepository.save(provider);
        return new com.jobhub.dto.provider.ProviderAvailabilityStatusApi.Response(
                provider.getServiceProviderId(), provider.getAvailabilityStatus(), provider.getStatus());
    }

    @Transactional
    public ProviderProfileResponse updateMarket(Long userId, Long marketId) {
        ServiceProvider provider = findByUserId(userId);
        validateMarketId(marketId);
        replaceMarket(provider.getServiceProviderId(), marketId);
        approvalService.refreshProviderApprovals(provider.getServiceProviderId());
        return toResponse(provider);
    }

    public ServiceProvider findByUserId(Long userId) {
        return serviceProviderRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Service provider profile has not been completed"
                ));
    }

    private ServiceProvider newProvider(Long userId) {
        ServiceProvider provider = new ServiceProvider();
        provider.setUserId(userId);
        provider.setVerificationStatus("NOT_SUBMITTED");
        provider.setAverageRating(BigDecimal.ZERO);
        provider.setTotalRatings(0);
        return provider;
    }

    private ProviderProfileResponse toResponse(ServiceProvider provider) {
        Long marketId = providerMarketRepository
                .findByServiceProviderIdAndStatus(
                        provider.getServiceProviderId(),
                        "ACTIVE"
                )
                .map(ServiceProviderMarket::getMarketId)
                .orElse(null);
        return new ProviderProfileResponse(
                provider.getServiceProviderId(),
                provider.getUserId(),
                provider.getFirstName(),
                provider.getLastName(),
                provider.getNicNumber(),
                provider.getPassportNumber(),
                provider.getDateOfBirth(),
                provider.getGender(),
                photoUrls.publicUrl(provider.getProfilePhoto()),
                provider.getBio(),
                provider.getVerificationStatus(),
                provider.getAvailabilityStatus(),
                provider.getStatus(),
                provider.getAverageRating(),
                provider.getTotalRatings(),
                marketId,
                marketId != null,
                provider.getServiceProviderId() == null ? 0
                        : jobRepository.countCompletedForProvider(provider.getServiceProviderId(), INACTIVE_ASSIGNMENTS)
        );
    }

    private void validateMarketId(Long marketId) {
        marketRepository.findById(marketId)
                .filter(market -> "ACTIVE".equals(market.getStatus()))
                .orElseThrow(() -> new IllegalArgumentException(
                        "Market is invalid or inactive"
                ));
    }

    private void replaceMarket(Long providerId, Long marketId) {
        providerMarketRepository.deleteAllByServiceProviderId(providerId);
        providerMarketRepository.flush();
        ServiceProviderMarket assignment = new ServiceProviderMarket();
        assignment.setServiceProviderId(providerId);
        assignment.setMarketId(marketId);
        assignment.setStatus("ACTIVE");
        providerMarketRepository.save(assignment);
    }

    private boolean deletionPending(Long userId) {
        return deletionRequests.existsByUserIdAndStatus(userId, "PENDING");
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String optional(String value) {
        return isBlank(value) ? null : value.trim();
    }
}
