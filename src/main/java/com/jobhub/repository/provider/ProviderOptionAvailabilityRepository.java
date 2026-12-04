package com.jobhub.repository.provider;

import com.jobhub.entity.provider.ProviderOptionAvailability;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;

public interface ProviderOptionAvailabilityRepository extends JpaRepository<ProviderOptionAvailability, Long> {
    List<ProviderOptionAvailability> findAllByProviderOptionIdAndScheduleTypeOrderByIdAsc(Long providerOptionId, String scheduleType);
    boolean existsByProviderOptionIdAndScheduleTypeAndAvailableDate(Long providerOptionId, String scheduleType, LocalDate date);
    void deleteAllByProviderOptionIdAndScheduleType(Long providerOptionId, String scheduleType);
}
