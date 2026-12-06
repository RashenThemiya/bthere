package com.jobhub.entity.job;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

@Entity @Table(name = "booking_request_policy") @Getter @Setter @NoArgsConstructor
public class BookingRequestPolicy {
    @Id private Long optionId;
    private boolean enabled;
    private int minimumNoticeMinutes = 120;
    private int offerTimeoutSeconds = 60;
    @Column(nullable=false) private int offerGroupSize = 20;
    private int confirmationTimeoutSeconds = 120;
    private int matchingTimeoutSeconds = 600;
    private BigDecimal maximumRadiusKm = new BigDecimal("50");
    /** "Add extra" offered to the customer after a search finds no provider (migration V003). */
    @Column(nullable=false) private boolean extraPayEnabled = true;
    /** Suggested extras as percentages of the booking price, comma separated, for example "5,10,20". */
    @Column(nullable=false, length=100) private String extraPayPercentages = "5,10,20";
    @Column(nullable=false) private boolean extraPayCustomAllowed = true;
    /** Largest extra the customer may add, as a percentage of the booking price. */
    @Column(nullable=false, precision=5, scale=2) private BigDecimal extraPayMaxPercentage = new BigDecimal("50.00");
}
