package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderServiceOptionResponse;
import com.jobhub.entity.provider.ProviderServiceOption;
import com.jobhub.entity.provider.ServiceMediaValue;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.provider.ServiceProviderTypeAssignment;
import com.jobhub.repository.provider.ProviderServiceLanguageRepository;
import com.jobhub.repository.provider.ProviderServiceOptionRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.repository.provider.ServiceProviderTypeAssignmentRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProviderServiceOptionIconTest {

    @Mock private ServiceProviderTypeRepository typeRepository;
    @Mock private ServiceOptionRepository optionRepository;
    @Mock private ProviderServiceOptionRepository providerOptionRepository;
    @Mock private ProviderServiceLanguageRepository languageRepository;
    @Mock private ServiceProviderTypeAssignmentRepository assignmentRepository;
    @Mock private ProviderProfileService profileService;
    @Mock private ProviderServiceApprovalService approvalService;
    @Mock private ServiceCustomFieldService customFieldService;

    private ServiceOptionService service;

    @BeforeEach
    void setUp() {
        service = new ServiceOptionService(typeRepository, optionRepository,
                providerOptionRepository, languageRepository, assignmentRepository,
                profileService, approvalService, customFieldService);
        ServiceProvider provider = new ServiceProvider();
        provider.setServiceProviderId(5L);
        when(profileService.findByUserId(9L)).thenReturn(provider);
        ServiceProviderTypeAssignment assignment = new ServiceProviderTypeAssignment();
        assignment.setAssignmentId(30L);
        assignment.setServiceProviderId(5L);
        when(assignmentRepository.findByAssignmentIdAndServiceProviderId(30L, 5L))
                .thenReturn(Optional.of(assignment));
    }

    @Test
    void returnsOptionIconOrNullWithoutParentFallbackAndKeepsExistingFields() {
        ServiceOption withIcon = option(1L, "HOME_CARE",
                media("ICON", "service-icons/home-care.png",
                        "https://cdn.example/service-icons/home-care.png", "Home care"),
                media("COVER", "service-icons/cover.png", "https://cdn.example/cover.png", null));
        ServiceOption legacyHttp = option(2L, "HOSPITAL_CARE",
                media("ICON", "service-icons/hospital.png",
                        "http://cdn.example/service-icons/hospital.png", null));
        ServiceOption noIcon = option(3L, "OVERNIGHT_CARE",
                media("MAP_MARKER", "service-icons/pin.png", "https://cdn.example/pin.png", null));
        when(providerOptionRepository.findAllByAssignmentId(30L)).thenReturn(List.of(
                selected(101L, 1L, "APPROVED"), selected(102L, 2L, "PENDING"),
                selected(103L, 3L, "REJECTED")));
        when(optionRepository.findAllById(any())).thenReturn(List.of(withIcon, legacyHttp, noIcon));

        List<ProviderServiceOptionResponse> result = service.getProviderOptions(9L, 30L);

        assertThat(result).extracting(ProviderServiceOptionResponse::providerOptionId)
                .containsExactly(101L, 102L, 103L);
        assertThat(result).extracting(ProviderServiceOptionResponse::adminStatus)
                .containsExactly("APPROVED", "PENDING", "REJECTED");
        assertThat(result.get(0).icon().key()).isEqualTo("service-icons/home-care.png");
        assertThat(result.get(0).icon().url())
                .isEqualTo("https://cdn.example/service-icons/home-care.png");
        assertThat(result.get(0).icon().altText()).isEqualTo("Home care");
        assertThat(result.get(0).icon().displayOrder()).isZero();
        assertThat(result.get(1).icon().url())
                .isEqualTo("https://cdn.example/service-icons/hospital.png");
        assertThat(result.get(2).icon()).isNull();
    }

    private static ServiceOption option(Long id, String code, ServiceMediaValue... media) {
        ServiceOption option = new ServiceOption();
        option.setOptionId(id);
        option.setCode(code);
        option.setName(code);
        option.getMedia().addAll(List.of(media));
        return option;
    }

    private static ServiceMediaValue media(String type, String key, String url, String alt) {
        ServiceMediaValue value = new ServiceMediaValue();
        value.setMediaType(type);
        value.setObjectKey(key);
        value.setUrl(url);
        value.setAltText(alt);
        value.setDisplayOrder(0);
        return value;
    }

    private static ProviderServiceOption selected(Long providerOptionId, Long optionId, String status) {
        ProviderServiceOption item = new ProviderServiceOption();
        item.setProviderOptionId(providerOptionId);
        item.setAssignmentId(30L);
        item.setProviderId(5L);
        item.setOptionId(optionId);
        item.setProviderStatus("ACTIVE");
        item.setAdminStatus(status);
        item.setVerificationStatus(status);
        return item;
    }
}
