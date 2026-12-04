package com.jobhub.entity.provider;

import jakarta.persistence.*;
import lombok.*;
import java.time.*;

@Entity
@Table(name = "provider_option_availability", indexes = @Index(name = "idx_option_availability", columnList = "provider_option_id,schedule_type"))
@Getter @Setter @NoArgsConstructor
public class ProviderOptionAvailability {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false) private Long providerOptionId;
    @Column(nullable = false) private String scheduleType;
    @Enumerated(EnumType.STRING) private DayOfWeek dayOfWeek;
    private LocalTime startTime;
    private LocalTime endTime;
    private LocalDate availableDate;
    @Column(length = 500) private String reason;
}
