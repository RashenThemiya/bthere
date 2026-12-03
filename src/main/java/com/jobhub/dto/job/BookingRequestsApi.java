package com.jobhub.dto.job;

import com.jobhub.dto.customer.CustomerDiscoveryApi.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class BookingRequestsApi {
    private BookingRequestsApi() {}
    public record Create(@NotNull Long marketId, @NotNull @Valid CreateBookingRequest booking,
                         @Valid Point searchLocation,
                         @DecimalMin("0.1") @DecimalMax("500") BigDecimal radiusKm,
                         List<@NotNull @Pattern(regexp="SINHALA|ENGLISH|TAMIL") String> languages,
                         List<@NotNull Long> requiredSkillIds,
                         @Size(max=50) List<@NotNull @Valid ProviderFilter> providerFilters) {}
    /** Same shape as Create so the booking form can send its draft; providerId must be omitted. */
    public record Estimate(@NotNull Long marketId, @NotNull @Valid CreateBookingRequest booking,
                           @Valid Point searchLocation) {}
    public record Policy(boolean enabled, @Min(0) @Max(43200) int minimumNoticeMinutes,
                         @Min(15) @Max(600) int offerTimeoutSeconds,
                         @Min(30) @Max(900) int confirmationTimeoutSeconds,
                         @Min(60) @Max(3600) int matchingTimeoutSeconds,
                         @NotNull @DecimalMin("0.1") @DecimalMax("500") BigDecimal maximumRadiusKm,
                         @Min(1) @Max(100) Integer offerGroupSize) {
        public Policy(boolean enabled,int minimumNoticeMinutes,int offerTimeoutSeconds,
                      int confirmationTimeoutSeconds,int matchingTimeoutSeconds,BigDecimal maximumRadiusKm) {
            this(enabled,minimumNoticeMinutes,offerTimeoutSeconds,confirmationTimeoutSeconds,matchingTimeoutSeconds,maximumRadiusKm,null);
        }
    }
    public record View(Long requestId, String status, String selectionMode, Long offerId,
                       Long providerId, Instant offerExpiresAt, Instant confirmationExpiresAt,
                       Long jobId, String paymentStatus, BigDecimal expectedAmount, String currencyCode,
                       BigDecimal platformFeePercentage,BigDecimal platformFee,BigDecimal providerEarnings,
                       String settlementStatus,Long settlementOperationId,String paymentFundingMode,String paymentMethod,
                       Instant actualStartedAt,Instant actualFinishedAt,Instant completionConfirmedAt,
                       /* startDatetime/expectedEndDatetime: market-local booked times (requested pickup time for
                          rides without a start); *Utc: the same as UTC instants; marketTimezone: IANA zone. */
                       Long marketId,String marketTimezone,LocalDateTime startDatetime,LocalDateTime expectedEndDatetime,
                       Instant startDatetimeUtc,Instant expectedEndDatetimeUtc,
                       /* autoCancelAt: UTC time a CONFIRMED, unstarted booking will be cancelled automatically (null
                          otherwise); autoCancelHold: null, PROVIDER_ARRIVED or START_CODE_TRIED; cancellation: set
                          once CANCELLED. */
                       Instant autoCancelAt,String autoCancelHold,CancellationApi.CancellationSummary cancellation) {}
    public record Offer(Long offerId, Long requestId, String status, Instant expiresAt,
                        Long serviceTypeId, Long optionId, String deliveryMode,
                        LocalDateTime startDatetime, LocalDateTime expectedEndDatetime,
                        LocalDateTime requestedPickupTime, Long providerLocationId,
                        BigDecimal expectedAmount, String currencyCode,
                        CreateBookingRequest.RoutePoint pickup, CreateBookingRequest.RoutePoint destination,
                        CreateBookingRequest.MeetingPoint meetingPoint,
                        BigDecimal platformFeePercentage,BigDecimal platformFee,BigDecimal providerEarnings,
                        Long marketId,String marketTimezone,Instant startDatetimeUtc,Instant expectedEndDatetimeUtc,
                        Instant requestedPickupTimeUtc,
                        /** Caregiver CG_HOSPITAL_NAME answer; null when not answered or not applicable. */
                        String hospitalName) {}
    public record Confirm(@NotBlank @Pattern(regexp="VISA|MASTER") String cardMethod,
                          @NotBlank @Size(max=100) String firstName,
                          @NotBlank @Size(max=100) String lastName,
                          @NotBlank @Email @Size(max=255) String email,
                          @NotBlank @Size(max=30) String phone,
                          @NotBlank @Size(max=255) String address,
                          @NotBlank @Size(max=100) String city,
                          @NotBlank @Size(max=100) String country) {}
    public record Checkout(String actionUrl, Map<String,String> fields, String status) {}
    public record MockCard(@NotNull @Positive Long methodId) {}
    public record PaymentMethodChange(@NotBlank @Pattern(regexp="CARD|WALLET") String paymentMethod) {}
    public record PaymentDeadline(@NotNull Instant confirmationExpiresAt) {}
    public record PaymentWindow(Long requestId,String status,String paymentStatus,Instant confirmationExpiresAt,
                                Instant paymentDeadlineLimit,Instant paymentRetryStartedAt,boolean canPay,boolean canCancel,boolean canExtend,
                                String outcomeReason) {}
    public record Code(@NotBlank @Pattern(regexp="[0-9]{4}") String code) {}
    public record Codes(String purpose, String code, Instant expiresAt) {}
    public record Transition(boolean successful, String status) {}
}
