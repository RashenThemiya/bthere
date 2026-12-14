package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderProfileRequest;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.ResourceNotFoundException;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProviderAvailabilityStatusTest {
    @Mock private com.jobhub.repository.auth.UserRepository accountUsers;
    @Mock private ServiceProviderRepository serviceProviderRepository;
    @Mock private ServiceProviderMarketRepository providerMarketRepository;
    @Mock private MarketRepository marketRepository;
    @Mock private ProviderServiceApprovalService approvalService;
    @Mock private com.jobhub.repository.account.AccountDeletionRequestRepository deletionRequests;
    @Mock private com.jobhub.repository.job.JobRepository jobRepository;
    @org.mockito.Spy com.jobhub.service.upload.ProfilePhotoUrls photoUrls =
            new com.jobhub.service.upload.ProfilePhotoUrls("jobhube", "eu-north-1", "https://jobhube.s3.eu-north-1.amazonaws.com", "https://api.test");
    @InjectMocks private ProviderProfileService service;

    @Test
    void updatesOnlyAvailabilityAndReturnsAccountStatus() {
        ServiceProvider provider = provider("ACTIVE", "OFFLINE");
        when(serviceProviderRepository.findByUserId(8L)).thenReturn(Optional.of(provider));
        when(serviceProviderRepository.save(any(ServiceProvider.class))).thenAnswer(i -> i.getArgument(0));

        var response = service.updateAvailability(8L, "available");

        assertThat(response.serviceProviderId()).isEqualTo(14L);
        assertThat(response.availabilityStatus()).isEqualTo("AVAILABLE");
        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(provider.getFirstName()).isEqualTo("John");
        assertThat(provider.getBio()).isEqualTo("Bio");
    }

    @Test
    void suspendedProviderCannotBecomeAvailableButCanGoOffline() {
        ServiceProvider provider = provider("SUSPENDED", "UNAVAILABLE");
        when(serviceProviderRepository.findByUserId(8L)).thenReturn(Optional.of(provider));

        assertThatThrownBy(() -> service.updateAvailability(8L, "AVAILABLE"))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Your provider account is suspended; contact support");
        verify(serviceProviderRepository, never()).save(any());

        when(serviceProviderRepository.save(any(ServiceProvider.class))).thenAnswer(i -> i.getArgument(0));
        var response = service.updateAvailability(8L, "OFFLINE");
        assertThat(response.availabilityStatus()).isEqualTo("OFFLINE");
        assertThat(response.status()).isEqualTo("SUSPENDED");
    }

    @Test
    void pendingAccountDeletionKeepsProviderUnavailable() {
        ServiceProvider provider = provider("ACTIVE", "UNAVAILABLE");
        when(serviceProviderRepository.findByUserId(8L)).thenReturn(Optional.of(provider));
        when(deletionRequests.existsByUserIdAndStatus(8L, "PENDING")).thenReturn(true);

        assertThatThrownBy(() -> service.updateAvailability(8L, "AVAILABLE"))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("ACCOUNT_DELETION_PENDING");
        assertThatThrownBy(() -> service.updateAvailability(8L, "OFFLINE"))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("ACCOUNT_DELETION_PENDING");
        verify(serviceProviderRepository, never()).save(any());

        when(serviceProviderRepository.save(any(ServiceProvider.class))).thenAnswer(i -> i.getArgument(0));
        assertThat(service.updateAvailability(8L, "UNAVAILABLE").availabilityStatus()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void rejectsUnknownStatusAndMissingProfile() {
        when(serviceProviderRepository.findByUserId(8L)).thenReturn(Optional.of(provider("ACTIVE", "OFFLINE")));
        assertThatThrownBy(() -> service.updateAvailability(8L, "BUSY")).isInstanceOf(IllegalArgumentException.class);
        when(serviceProviderRepository.findByUserId(9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateAvailability(9L, "OFFLINE")).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void savingTheFullProfileDoesNotLiftASuspension() {
        when(accountUsers.lockById(8L)).thenReturn(Optional.of(new com.jobhub.entity.auth.User()));
        ServiceProvider provider = provider("SUSPENDED", "UNAVAILABLE");
        when(serviceProviderRepository.findByUserId(8L)).thenReturn(Optional.of(provider));
        when(serviceProviderRepository.save(any(ServiceProvider.class))).thenAnswer(i -> i.getArgument(0));
        Market market = new Market(); market.setMarketId(1L); market.setStatus("ACTIVE");
        when(marketRepository.findById(1L)).thenReturn(Optional.of(market));

        var response = service.upsert(8L, new ProviderProfileRequest("John", "Smith", "901234567V", null,
                LocalDate.of(1990, 1, 1), "MALE", null, "Bio", "AVAILABLE", 1L));

        assertThat(response.status()).isEqualTo("SUSPENDED");
        assertThat(response.availabilityStatus()).isEqualTo("UNAVAILABLE");
    }

    private static ServiceProvider provider(String status, String availability) {
        ServiceProvider provider = new ServiceProvider();
        provider.setServiceProviderId(14L);
        provider.setUserId(8L);
        provider.setFirstName("John");
        provider.setBio("Bio");
        provider.setStatus(status);
        provider.setAvailabilityStatus(availability);
        return provider;
    }
}
