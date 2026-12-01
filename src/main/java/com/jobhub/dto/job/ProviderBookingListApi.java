package com.jobhub.dto.job;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** GET /api/v1/providers/me/bookings: the signed-in provider's bookings, rebuilt from the server. */
public final class ProviderBookingListApi {
    private ProviderBookingListApi() {}

    public record Page(
            String scope,
            /** Echo of the scheduledDate filter (market-local YYYY-MM-DD); null when the list is not date-filtered. */
            LocalDate scheduledDate,
            List<Card> items,
            /** Pass as cursor for the next page; null when this is the last page. */
            String nextCursor,
            /**
             * Highest booking-event id for this user, read before the list. Poll
             * GET /providers/me/booking-events?after={eventCursor} from here; never replay from 0 on a fresh device.
             */
            long eventCursor,
            Instant serverTime) {}

    public record Card(
            Long jobId,
            /** Null only for legacy direct bookings that were not created through booking-requests. */
            Long requestId,
            /** Job status: AWAITING_PAYMENT, CONFIRMED, IN_PROGRESS, AWAITING_COMPLETION_CONFIRMATION, NO_SHOW_REVIEW, COMPLETED, CANCELLED, PENDING. */
            String status,
            /** Booking-request status (e.g. AWAITING_CUSTOMER_CONFIRMATION, PAYMENT_PENDING); null without a request. */
            String requestStatus,
            String paymentMethod,
            String paymentStatus,
            /** UTC deadline for the customer to pay an accepted, unpaid booking; null otherwise. */
            Instant paymentDeadlineAt,
            /** PRIMARY (assigned provider) or TEAM_MEMBER (active team provider). */
            String role,
            Long serviceTypeId,
            String serviceName,
            Long optionId,
            String optionName,
            /** Caregiver CG_HOSPITAL_NAME answer of this booking; null when not answered or not applicable. */
            String hospitalName,
            String deliveryMode,
            String schedulingModel,
            String fulfillmentModel,
            Long providerLocationId,
            String meetingPointName,
            BigDecimal latitude,
            BigDecimal longitude,
            String destinationAddress,
            BigDecimal destinationLatitude,
            BigDecimal destinationLongitude,
            String currencyCode,
            BigDecimal expectedAmount,
            BigDecimal platformFee,
            /** Booking net after the platform fee (whole booking; team bookings are split at settlement). */
            BigDecimal providerEarnings,
            Long marketId,
            String marketTimezone,
            /** Market-local start/end; use the *Utc fields for countdowns. */
            LocalDateTime startDatetime,
            LocalDateTime expectedEndDatetime,
            Instant startDatetimeUtc,
            Instant expectedEndDatetimeUtc,
            Instant actualStartedAt,
            Instant actualFinishedAt,
            Instant completionConfirmedAt) {}
}
