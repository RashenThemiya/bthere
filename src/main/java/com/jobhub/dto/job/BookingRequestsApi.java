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
    /** Read-only startup snapshot of owned requests needing attention; eventCursor was read before the rows. */
    public record ActivePage(List<View> items, String nextCursor, Long eventCursor, Instant serverTime) {}
    /** Read-only batch readback of supplied ids; notFound holds ids that do not exist or are not owned. */
    public record Batch(List<View> items, List<Long> notFound, Long eventCursor, Instant serverTime) {}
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
                       Instant autoCancelAt,String autoCancelHold,CancellationApi.CancellationSummary cancellation,
                       /* extraAmount: what the customer added on retry (included in expectedAmount and providerEarnings). */
                       BigDecimal extraAmount,
                       /* extendsJobId: set when this request extends that booking (see Extend). */
                       Long extendsJobId,
                       /* paymentStartedAt: UTC time the last card checkout began; paymentReviewAt: while PAYMENT_PENDING,
                          when the booking is cancelled automatically (outcomeReason PAYMENT_TIMEOUT) if no outcome
                          arrives (null otherwise). */
                       Instant paymentStartedAt,Instant paymentReviewAt) {}

    /**
     * Extend a booking: hours more, starting at its current end. paymentMethod defaults to the booking's own.
     * Priced like a new booking; the same provider is rung first.
     */
    public record Extend(@NotNull @Min(1) @Max(24) Integer hours, @Pattern(regexp = "CARD|WALLET") String paymentMethod) {}

    /** Optional retry body: the total extra to offer this time (LKR). Omitted keeps the previous round's extra. */
    public record Retry(@DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal extraAmount) {}
    public record ExtraPayChoice(BigDecimal percentage, BigDecimal extraAmount, BigDecimal totalAmount) {}
    /** What the "add extra" screen shows for an unmatched request. Amounts in LKR. */
    public record ExtraPayOptions(Long requestId, boolean available, String currencyCode, BigDecimal baseAmount,
                                  BigDecimal currentExtraAmount, List<ExtraPayChoice> choices, boolean customAllowed,
                                  BigDecimal minimumExtraAmount, BigDecimal maximumExtraAmount) {}
    public record ExtraPaySettings(Long optionId, boolean enabled, List<BigDecimal> percentages, boolean customAllowed,
                                   BigDecimal maxPercentage) {}
    public record ExtraPaySettingsUpdate(@NotNull Boolean enabled,
                                         @NotNull @Size(min = 1, max = 5) List<@NotNull @DecimalMin("0.01") @DecimalMax("100.00")
                                                 @Digits(integer = 3, fraction = 2) BigDecimal> percentages,
                                         @NotNull Boolean customAllowed,
                                         @NotNull @DecimalMin("0.01") @DecimalMax("100.00") @Digits(integer = 3, fraction = 2)
                                         BigDecimal maxPercentage) {}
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
                        String hospitalName,
                        /** Set when the offer extends that booking of the same customer ("Extend +2 h"). */
                        Long extendsJobId,
                        /** Offer creation time (UTC, millisecond precision); unchanged by push retries. */
                        Instant offeredAt,
                        /** expiresAt minus offeredAt, rounded half-up to whole seconds; expiresAt stays authoritative. */
                        Long responseWindowSeconds,
                        /** Server clock when this response was built, for client clock-offset estimation. */
                        Instant serverTime) {}
    public record Confirm(@NotBlank @Pattern(regexp="VISA|MASTER") String cardMethod,
                          @NotBlank @Size(max=100) String firstName,
                          @NotBlank @Size(max=100) String lastName,
                          @NotBlank @Email @Size(max=255) String email,
                          @NotBlank @Size(max=30) String phone,
                          @NotBlank @Size(max=255) String address,
                          @NotBlank @Size(max=100) String city,
                          @NotBlank @Size(max=100) String country,
                          Boolean saveCard) {
        /** saveCard (Genie only, optional): keep the card on the customer's Genie profile after a successful payment. */
        public Confirm(String cardMethod,String firstName,String lastName,String email,String phone,String address,String city,String country) {
            this(cardMethod,firstName,lastName,email,phone,address,city,country,null);
        }
    }
    /** Pay with a card saved at Genie; cardId comes from GET /customers/me/saved-cards. */
    public record SavedCardPayment(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{1,64}") String cardId) {}
    /**
     * launchMode POST_FORM (PayHere): POST fields to actionUrl. REDIRECT (Genie): open actionUrl; the payment page
     * returns to returnUrl when done. Either way the booking is paid only when the server says so.
     */
    public record Checkout(String actionUrl, Map<String,String> fields, String status,
                           String provider, String launchMode, String returnUrl) {
        /** NONE: nothing to open (a saved card was charged); call payment/refresh for the outcome. */
        public static final String POST_FORM="POST_FORM", REDIRECT="REDIRECT", NONE="NONE";
        public Checkout(String actionUrl, Map<String,String> fields, String status) {
            this(actionUrl,fields,status,"PAYHERE",POST_FORM,null);
        }
    }
    public record MockCard(@NotNull @Positive Long methodId) {}
    public record PaymentMethodChange(@NotBlank @Pattern(regexp="CARD|WALLET") String paymentMethod) {}
    public record PaymentDeadline(@NotNull Instant confirmationExpiresAt) {}
    public record PaymentWindow(Long requestId,String status,String paymentStatus,Instant confirmationExpiresAt,
                                Instant paymentDeadlineLimit,Instant paymentRetryStartedAt,boolean canPay,boolean canCancel,boolean canExtend,
                                String outcomeReason,Instant paymentStartedAt,Instant paymentReviewAt) {}
    public record Code(@NotBlank @Pattern(regexp="[0-9]{4}") String code) {}
    public record Codes(String purpose, String code, Instant expiresAt) {}
    public record Transition(boolean successful, String status) {}
}
