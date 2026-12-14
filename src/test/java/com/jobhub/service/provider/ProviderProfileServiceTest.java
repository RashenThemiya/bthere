package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderProfileRequest;
import com.jobhub.dto.provider.ProviderProfileResponse;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.provider.ServiceProviderMarket;
import com.jobhub.entity.market.Market;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.ServiceProviderMarketRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProviderProfileServiceTest {
    @Mock private com.jobhub.repository.auth.UserRepository accountUsers;

    @Mock
    private ServiceProviderRepository serviceProviderRepository;

    @Mock
    private ServiceProviderMarketRepository providerMarketRepository;

    @Mock
    private MarketRepository marketRepository;
    @Mock private ProviderServiceApprovalService approvalService;
    @Mock private com.jobhub.repository.account.AccountDeletionRequestRepository deletionRequests;
    @Mock private com.jobhub.repository.job.JobRepository jobRepository;

    @org.mockito.Spy com.jobhub.service.upload.ProfilePhotoUrls photoUrls =
            new com.jobhub.service.upload.ProfilePhotoUrls("jobhube", "eu-north-1", "https://jobhube.s3.eu-north-1.amazonaws.com", "https://api.test");
    @InjectMocks
    private ProviderProfileService providerProfileService;

    @Test
    void createsProviderPendingVerification() {
        when(accountUsers.lockById(8L)).thenReturn(Optional.of(new com.jobhub.entity.auth.User()));
        ProviderProfileRequest request = new ProviderProfileRequest(
                "John",
                "Smith",
                "901234567V",
                null,
                LocalDate.of(1990, 1, 1),
                "MALE",
                null,
                "Experienced electrician",
                "AVAILABLE",
                1L
        );
        when(serviceProviderRepository.findByUserId(8L)).thenReturn(Optional.empty());
        when(serviceProviderRepository.save(any(ServiceProvider.class))).thenAnswer(invocation -> {
            ServiceProvider provider = invocation.getArgument(0);
            provider.setServiceProviderId(14L);
            return provider;
        });
        Market market = new Market();
        market.setStatus("ACTIVE");
        when(marketRepository.findById(1L)).thenReturn(Optional.of(market));
        ServiceProviderMarket providerMarket = new ServiceProviderMarket();
        providerMarket.setMarketId(1L);
        when(providerMarketRepository.findByServiceProviderIdAndStatus(14L, "ACTIVE"))
                .thenReturn(Optional.of(providerMarket));

        ProviderProfileResponse response = providerProfileService.upsert(8L, request);

        assertThat(response.serviceProviderId()).isEqualTo(14L);
        assertThat(response.verificationStatus()).isEqualTo("NOT_SUBMITTED");
        assertThat(response.averageRating()).isZero();
        assertThat(response.profileCompleted()).isTrue();
        assertThat(response.completedBookings()).isZero();
        assertThat(response.availabilityStatus()).isEqualTo("OFFLINE");
        org.mockito.Mockito.verify(approvalService).refreshProviderApprovals(14L);
    }

    @Test
    void profileCarriesCompletedBookingCount() {
        ServiceProvider provider = new ServiceProvider();
        provider.setServiceProviderId(14L);
        provider.setUserId(8L);
        when(serviceProviderRepository.findByUserId(8L)).thenReturn(Optional.of(provider));
        when(providerMarketRepository.findByServiceProviderIdAndStatus(14L, "ACTIVE")).thenReturn(Optional.empty());
        when(jobRepository.countCompletedForProvider(14L, ProviderProfileService.INACTIVE_ASSIGNMENTS)).thenReturn(37L);

        assertThat(providerProfileService.get(8L).completedBookings()).isEqualTo(37L);
    }
}
