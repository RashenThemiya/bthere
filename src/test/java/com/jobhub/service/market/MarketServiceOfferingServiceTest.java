package com.jobhub.service.market;

import com.jobhub.dto.market.UpdateJobRateRequest;
import com.jobhub.entity.job.JobRate;
import com.jobhub.entity.market.MarketServiceOffering;
import com.jobhub.repository.job.JobRateRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.market.MarketServiceOfferingRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MarketServiceOfferingServiceTest {

    @Mock private MarketServiceOfferingRepository offeringRepository;
    @Mock private MarketRepository marketRepository;
    @Mock private ServiceProviderTypeRepository typeRepository;
    @Mock private ServiceOptionRepository optionRepository;
    @Mock private JobRateRepository rateRepository;
    @Mock private AuditService auditService;
    @Mock private CombinationPricingRules pricingRules;

    @InjectMocks
    private MarketServiceOfferingService service;

    @Test void creatingRateThroughLinkedOfferingStoresOneSharedOptionRate() {
        var offering = offering(); offering.setServiceProviderTypeId(4L);
        var option = new com.jobhub.entity.provider.ServiceOption();
        option.setOptionId(44L); option.setServiceProviderTypeId(3L); option.setSchedulingModel("TIME_BASED");
        option.getServiceTypes().add(new com.jobhub.entity.provider.ServiceTypeOption(3L, 0, "ACTIVE"));
        option.getServiceTypes().add(new com.jobhub.entity.provider.ServiceTypeOption(4L, 0, "ACTIVE"));
        when(offeringRepository.findLockedById(7L)).thenReturn(Optional.of(offering));
        when(optionRepository.findByOptionIdAndServiceProviderTypeId(44L, 4L)).thenReturn(Optional.of(option));
        when(optionRepository.findLockedById(44L)).thenReturn(Optional.of(option));
        when(rateRepository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
            JobRate rate = i.getArgument(0); rate.setRateId(9L); return rate;
        });
        var response = service.addRate(1L, 7L, new com.jobhub.dto.market.CreateJobRateRequest(
                "HOURLY", 60, new BigDecimal("1000"), null, null, 44L,
                null, null, null, null, null, null, null));
        assertThat(response.serviceTypeId()).isEqualTo(3L);
        assertThat(response.optionId()).isEqualTo(44L);
        verify(optionRepository).findLockedById(44L);
    }

    @Test
    void updateIsACompleteReplacementAndNullOptionClearsExistingOption() {
        MarketServiceOffering offering = offering();
        JobRate rate = rate();
        rate.setPlatformFeePercentage(new BigDecimal("25"));
        when(offeringRepository.findLockedById(7L)).thenReturn(Optional.of(offering));
        when(rateRepository.findLockedById(9L)).thenReturn(Optional.of(rate));
        when(optionRepository.findLockedById(44L)).thenReturn(Optional.of(new com.jobhub.entity.provider.ServiceOption()));

        LocalDateTime effectiveFrom = LocalDateTime.of(2026, 11, 1, 0, 0);
        UpdateJobRateRequest request = new UpdateJobRateRequest(
                "fixed", null, new BigDecimal("3500.00"), effectiveFrom, null,
                null, null, null, null,
                null, null, null, null
        );

        service.updateRate(1L, 7L, 9L, request);

        assertThat(rate.getServiceOptionId()).isNull();
        assertThat(rate.getBillingType()).isEqualTo("FIXED");
        assertThat(rate.getRate()).isEqualByComparingTo("3500.00");
        assertThat(rate.getEffectiveFrom()).isEqualTo(effectiveFrom);
        assertThat(rate.getEffectiveTo()).isNull();
        assertThat(rate.getBaseFare()).isNull();
        assertThat(rate.getGeographicalAreaName()).isNull();
        assertThat(rate.getPlatformFeePercentage()).isNull();
        verify(rateRepository).save(rate);
    }

    @Test
    void updateValidatesEffectiveToAgainstRequiredEffectiveFrom() {
        MarketServiceOffering offering = offering();
        JobRate rate = rate();
        when(offeringRepository.findLockedById(7L)).thenReturn(Optional.of(offering));
        when(rateRepository.findLockedById(9L)).thenReturn(Optional.of(rate));
        when(optionRepository.findLockedById(44L)).thenReturn(Optional.of(new com.jobhub.entity.provider.ServiceOption()));

        UpdateJobRateRequest request = new UpdateJobRateRequest(
                "HOURLY", 60, new BigDecimal("1000"),
                LocalDateTime.of(2026, 11, 2, 0, 0),
                LocalDateTime.of(2026, 11, 1, 0, 0),
                null, null, null, null,
                null, null, null, null
        );

        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.updateRate(1L, 7L, 9L, request))
                .withMessage("Effective-to cannot be before effective-from");
    }

    private MarketServiceOffering offering() {
        MarketServiceOffering offering = new MarketServiceOffering();
        offering.setOfferingId(7L);
        offering.setMarketId(2L);
        offering.setServiceProviderTypeId(3L);
        offering.setCurrencyCode("LKR");
        return offering;
    }
    @Test void tieredHourlyRateNeedsTheFirstHourPriceAndRejectsRouteFields() {
        var offering = offering(); offering.setServiceProviderTypeId(3L);
        var option = new com.jobhub.entity.provider.ServiceOption();
        option.setOptionId(44L); option.setServiceProviderTypeId(3L); option.setSchedulingModel("TIME_BASED");
        when(offeringRepository.findLockedById(7L)).thenReturn(Optional.of(offering));
        when(optionRepository.findByOptionIdAndServiceProviderTypeId(44L, 3L)).thenReturn(Optional.of(option));
        when(optionRepository.findLockedById(44L)).thenReturn(Optional.of(option));
        when(rateRepository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
            JobRate rate = i.getArgument(0); rate.setRateId(9L); return rate;
        });

        var response = service.addRate(1L, 7L, new com.jobhub.dto.market.CreateJobRateRequest(
                "hourly_tiered", 60, new BigDecimal("150"), null, null, 44L,
                new BigDecimal("1500"), null, null, null, null, null, null));
        assertThat(response.billingType()).isEqualTo("HOURLY_TIERED");
        assertThat(response.baseFare()).isEqualByComparingTo("1500");
        assertThat(response.rate()).isEqualByComparingTo("150");

        assertThatIllegalArgumentException().isThrownBy(() -> service.addRate(1L, 7L,
                new com.jobhub.dto.market.CreateJobRateRequest("HOURLY_TIERED", 60, new BigDecimal("150"), null, null, 44L,
                        null, null, null, null, null, null, null))).withMessageContaining("baseFare");
        assertThatIllegalArgumentException().isThrownBy(() -> service.addRate(1L, 7L,
                new com.jobhub.dto.market.CreateJobRateRequest("HOURLY_TIERED", 60, new BigDecimal("150"), null, null, 44L,
                        new BigDecimal("1500"), new BigDecimal("10"), null, null, null, null, null)))
                .withMessageContaining("pricePerKm");
    }

    @Test void rateConfigurationStoresAndReturnsPercentageAndRejectsInvalidValues() {
        when(offeringRepository.findLockedById(7L)).thenReturn(Optional.of(offering()));
        when(rateRepository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
            JobRate value=i.getArgument(0);value.setRateId(9L);return value;
        });
        var request=new com.jobhub.dto.market.CreateJobRateRequest("FIXED",null,new BigDecimal("1000"),null,null,null,
                null,null,null,null,null,null,null,java.util.List.of(),new BigDecimal("8.25"));
        var response=service.addRate(1L,7L,request);
        assertThat(response.platformFeePercentage()).isEqualByComparingTo("8.25");
        var invalid=new com.jobhub.dto.market.CreateJobRateRequest("FIXED",null,new BigDecimal("1000"),null,null,null,
                null,null,null,null,null,null,null,java.util.List.of(),new BigDecimal("100.01"));
        assertThatIllegalArgumentException().isThrownBy(() -> service.addRate(1L,7L,invalid));
        verify(rateRepository,org.mockito.Mockito.times(1)).save(org.mockito.ArgumentMatchers.any());
    }

    private JobRate rate() {
        JobRate rate = new JobRate();
        rate.setRateId(9L);
        rate.setMarketId(2L);
        rate.setServiceProviderTypeId(3L);
        rate.setServiceOptionId(44L);
        rate.setCurrencyCode("LKR");
        rate.setBillingType("ROUTE_BASED");
        rate.setBaseFare(new BigDecimal("500"));
        rate.setPricePerKm(new BigDecimal("100"));
        rate.setMinimumFare(new BigDecimal("1000"));
        rate.setGeographicalAreaName("Old area");
        rate.setEffectiveFrom(LocalDateTime.of(2026, 1, 1, 0, 0));
        rate.setEffectiveTo(LocalDateTime.of(2026, 12, 31, 0, 0));
        rate.setStatus("ACTIVE");
        return rate;
    }
}
