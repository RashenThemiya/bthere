package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderOnboardingResponse;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.provider.ServiceProviderType;
import com.jobhub.entity.provider.ServiceProviderTypeAssignment;
import com.jobhub.repository.provider.ServiceProviderMarketRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.repository.provider.ServiceProviderTypeAssignmentRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class ProviderOnboardingService {

    private final ServiceProviderRepository providerRepository;
    private final ServiceProviderMarketRepository marketRepository;
    private final ServiceProviderTypeAssignmentRepository assignmentRepository;
    private final ServiceProviderTypeRepository typeRepository;
    private final ProviderCompletionCalculator calculator;

    @Transactional(readOnly = true)
    public ProviderOnboardingResponse get(Long userId) {
        ServiceProvider provider = providerRepository.findByUserId(userId).orElse(null);
        if (provider == null) {
            return new ProviderOnboardingResponse(false, false, false, false,
                    0, "COMPLETE_PROFILE", List.of());
        }
        var market = marketRepository.findByServiceProviderIdAndStatus(provider.getServiceProviderId(), "ACTIVE");
        boolean marketSelected = market.isPresent();
        Long activeMarketId = market.map(m -> m.getMarketId()).orElse(null);
        List<ServiceProviderTypeAssignment> assignments = assignmentRepository
                .findAllByServiceProviderId(provider.getServiceProviderId());
        Map<Long, ServiceProviderType> types = new HashMap<>();
        typeRepository.findAllById(assignments.stream()
                        .map(ServiceProviderTypeAssignment::getServiceProviderTypeId).toList())
                .forEach(type -> types.put(type.getServiceProviderTypeId(), type));
        Map<Long, String> names = new HashMap<>();
        types.forEach((id, type) -> names.put(id, type.getName()));

        List<ProviderOnboardingResponse.ServiceProgress> progress =
                calculator.calculate(provider, activeMarketId, assignments, types, names);
        boolean serviceSelected = !assignments.isEmpty();
        boolean requirementsEntered = !progress.isEmpty() && progress.stream().allMatch(item ->
                item.documentsCompleted() && item.skillsCompleted()
                        && item.certificatesCompleted() && item.educationCompleted()
                        && item.availabilityCompleted() && item.serviceAreasCompleted()
                        && item.optionsCompleted() && item.customRequirementsCompleted());
        boolean approved = !progress.isEmpty() && progress.stream()
                .allMatch(item -> "APPROVED".equals(item.verificationStatus()));

        String nextStep = !marketSelected ? "SELECT_MARKET"
                : !serviceSelected ? "SELECT_SERVICE"
                : !requirementsEntered ? "COMPLETE_SERVICE_REQUIREMENTS"
                : !approved ? "AWAIT_ADMIN_APPROVAL" : "COMPLETED";
        int percentage = !marketSelected ? 25 : !serviceSelected ? 50
                : !requirementsEntered ? 75 : approved ? 100 : 90;
        return new ProviderOnboardingResponse(true, marketSelected, serviceSelected,
                approved, percentage, nextStep, progress);
    }
}
